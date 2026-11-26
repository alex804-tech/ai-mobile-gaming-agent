"""Inima AI-ului: bucla OBSERVĂ → DECIDE → ACȚIONEAZĂ → ÎNVAȚĂ.

Două fire de execuție (thread-uri) lucrează în paralel:
  1. FrameGrabber: capturează continuu ecranul (LIVE SCREEN + ochii AI-ului)
     și verifică ce aplicație e deschisă (GAME DETECTION).
  2. Agentul: ia cea mai nouă imagine, decide (meniu → watchdog → strategie),
     execută acțiunea, măsoară rezultatul și îl dă strategiei ca să învețe.
"""
from __future__ import annotations

import os
import random
import threading
import time

import numpy as np

from ..brain import strategies  # noqa: F401  (înregistrează strategiile)
from ..brain.actions import Action, Decision
from ..brain.menu import MenuNavigator
from ..brain.strategy_base import STRATEGIES, GameContext, Observation
from ..device.base import Device, DeviceError
from ..games.registry import GameProfile, GameRegistry
from ..memory.store import DATA_DIR, GameMemory, SessionStore
from ..vision.screen import frame_diff, is_black, to_jpeg
from .hub import StateHub


class FrameGrabber(threading.Thread):
    def __init__(self, device: Device, hub: StateHub, cfg: dict, on_package=None, max_fps: float = 20):
        super().__init__(daemon=True, name="FrameGrabber")
        self.device, self.hub, self.cfg = device, hub, cfg
        self.on_package = on_package
        self.max_fps = max_fps
        self.cond = threading.Condition()
        self.frame: np.ndarray | None = None
        self.ts = 0.0
        self.package: str | None = None
        self.error = ""
        self._stop = threading.Event()
        self.capture_ms = 0.0

    def stop(self):
        self._stop.set()

    def run(self):
        last_stream = last_pkg = 0.0
        black_warned = False
        fails = 0
        while not self._stop.is_set():
            t0 = time.time()
            try:
                frame = self.device.screenshot()
                fails = 0
                self.error = ""
            except DeviceError as e:
                fails += 1
                self.error = str(e)
                if fails in (1, 10):
                    self.hub.think(f"Nu pot captura ecranul: {e}", "error")
                time.sleep(min(5, 0.5 * fails))
                continue
            self.capture_ms = (time.time() - t0) * 1000
            with self.cond:
                self.frame, self.ts = frame, t0
                self.cond.notify_all()
            now = time.time()
            s = self.cfg["stream"]
            if now - last_stream >= 1 / max(1, s["fps"]):
                last_stream = now
                self.hub.set_frame(to_jpeg(frame, s["max_side"], s["quality"]), (frame.shape[1], frame.shape[0]))
            if not black_warned and is_black(frame):
                black_warned = True
                self.hub.think("Ecranul pare complet negru. Unele aplicații blochează capturile "
                               "(protecție FLAG_SECURE) sau ecranul telefonului e stins.", "warn")
            if now - last_pkg >= 2.0:
                last_pkg = now
                try:
                    pkg = self.device.foreground_package()
                    if pkg != self.package:
                        self.package = pkg
                        if self.on_package:
                            self.on_package(pkg)
                except DeviceError:
                    pass
            spare = 1 / self.max_fps - (time.time() - t0)
            if spare > 0:
                time.sleep(spare)

    def refresh_package(self) -> str | None:
        """Verifică ACUM ce aplicație e deschisă (nu așteaptă verificarea periodică)."""
        try:
            pkg = self.device.foreground_package()
        except DeviceError:
            return self.package
        if pkg != self.package:
            self.package = pkg
            if self.on_package:
                self.on_package(pkg)
        return pkg

    def wait_fresh(self, after: float, timeout: float = 8.0):
        """Așteaptă o imagine capturată DUPĂ momentul `after` (ca să vedem efectul acțiunii)."""
        end = time.time() + timeout
        with self.cond:
            while self.ts <= after or self.frame is None:
                left = end - time.time()
                if left <= 0 or self._stop.is_set():
                    return None
                self.cond.wait(left)
            return self.frame, self.ts


class AgentController:
    def __init__(self, config: dict, registry: GameRegistry | None = None,
                 store: SessionStore | None = None, data_dir=DATA_DIR):
        self.cfg = config
        self.registry = registry or GameRegistry()
        self.data_dir = data_dir
        self.store = store or SessionStore(os.path.join(data_dir, "agent.db"))
        self.hub = StateHub()
        self.device: Device | None = None
        self.grabber: FrameGrabber | None = None
        self.thread: threading.Thread | None = None
        self.stop_event = threading.Event()
        self.autoplay = False
        self.lock = threading.Lock()

    # ------------------------------------------------------------------ conectare
    def list_devices(self) -> dict:
        devices = [{"serial": "demo", "name": "Telefon simulat (Demo)", "state": "device"}]
        error = ""
        try:
            from ..device.adb_device import list_adb_devices
            for d in list_adb_devices(self.cfg.get("adb_path") or None):
                devices.append({"serial": d["serial"], "name": d["model"] or d["serial"], "state": d["state"]})
        except DeviceError as e:
            error = str(e)
        return {"devices": devices, "error": error}

    def connect(self, serial: str = "demo") -> dict:
        self.disconnect()
        if serial == "demo":
            from ..device.fake_device import FakeDevice
            dev: Device = FakeDevice()
            max_fps = 20
        else:
            from ..device.adb_device import AdbDevice
            dev = AdbDevice(serial or None, self.cfg.get("adb_path") or None)
            max_fps = 30  # ADB e oricum mai lent; luăm cât de repede poate
        self.device = dev
        self.grabber = FrameGrabber(dev, self.hub, self.cfg, on_package=self._on_package, max_fps=max_fps)
        self.grabber.start()
        self.hub.update(status="conectat", device=dev.info(), error="")
        self.hub.think(f"Conectat la {dev.name}.", "ok")
        return dev.info()

    def disconnect(self):
        self.stop()
        if self.grabber:
            self.grabber.stop()
            self.grabber.join(timeout=3)
        self.grabber, self.device = None, None
        self.hub.update(status="deconectat", device=None)

    def _on_package(self, pkg):
        prof = self.registry.detect(pkg)
        known = prof.id in self.registry.profiles and prof.id != "generic"
        self.hub.replace("detection", {
            "package": pkg, "game_id": prof.id, "game_name": prof.name, "known_profile": known,
            "strategy": prof.strategy,
        })

    # ------------------------------------------------------------------ comenzi
    @property
    def running(self) -> bool:
        return bool(self.thread and self.thread.is_alive())

    def resolve_strategy(self, name: str) -> str:
        if name in ("auto", "", None):
            has_key = bool(os.environ.get("ANTHROPIC_API_KEY") or self.cfg["vlm"].get("api_key"))
            return "vlm" if has_key else "explorer"
        if name not in STRATEGIES:
            raise ValueError(f"Strategie necunoscută: {name}")
        return name

    def start(self, game_id: str | None = None, strategy: str | None = None, autoplay: bool | None = None) -> dict:
        with self.lock:
            if not self.device:
                raise RuntimeError("Conectează întâi un telefon (sau Demo).")
            if self.running:
                return {"ok": True, "already": True}
            if autoplay is not None:
                self.autoplay = autoplay
            if game_id:
                profile = self.registry.get(game_id)
                if not profile:
                    raise ValueError(f"Joc necunoscut: {game_id}")
            else:
                profile = self.registry.detect(self.grabber.package if self.grabber else None)
            strat = self.resolve_strategy(strategy or profile.strategy)
            self.stop_event.clear()
            self.thread = threading.Thread(target=self._run_safe, args=(profile, strat), daemon=True, name="Agent")
            self.hub.update(running=True, autoplay=self.autoplay, status="rulează")
            self.thread.start()
            return {"ok": True, "game": profile.id, "strategy": strat}

    def stop(self):
        self.stop_event.set()
        if self.thread and self.thread is not threading.current_thread():
            self.thread.join(timeout=15)
        self.hub.update(running=False, status="conectat" if self.device else "deconectat")

    def set_autoplay(self, enabled: bool):
        self.autoplay = bool(enabled)
        self.hub.update(autoplay=self.autoplay)
        self.hub.think("AUTO PLAY " + ("PORNIT: deschid jocul, repet nivelurile, revin după reclame."
                                       if enabled else "OPRIT: joc doar ce e pe ecran."), "info")

    def manual(self, kind: str, nx: float = 0, ny: float = 0, key: str = "BACK"):
        """Comandă manuală din interfață (test): coordonate normalizate 0..1."""
        if not self.device:
            raise RuntimeError("Niciun telefon conectat")
        w, h = self.hub.frame_size
        if kind == "tap":
            x, y = int(nx * (w - 1)), int(ny * (h - 1))
            self.device.tap(x, y)
            self.hub.think(f"[manual] Atingere la ({x}, {y})", "manual")
        elif kind == "key":
            self.device.key(key)
            self.hub.think(f"[manual] Tasta {key}", "manual")

    # ------------------------------------------------------------------ bucla AI
    def _run_safe(self, profile: GameProfile, strat_name: str):
        try:
            self._run(profile, strat_name)
        except Exception as e:  # nu lăsăm AI-ul să moară în tăcere
            self.hub.think(f"Eroare neașteptată: {type(e).__name__}: {e}", "error")
        finally:
            self.hub.update(running=False, status="conectat" if self.device else "deconectat")

    def _run(self, profile: GameProfile, strat_name: str):
        dev, grab, hub, acfg = self.device, self.grabber, self.hub, self.cfg["agent"]
        memory = GameMemory(profile.id, self.data_dir)
        ctx = GameContext(profile.id, profile.name, profile.package, profile.objective, profile.hints)
        try:
            strategy = STRATEGIES[strat_name](ctx, memory, profile.params, self.cfg)
        except Exception as e:
            hub.think(f"Nu pot porni strategia „{strat_name}”: {e}", "error")
            return
        menu = None
        if profile.menu_folder:
            menu = MenuNavigator(profile.menu_folder, profile.menu.get("buttons") or None,
                                 float(profile.menu.get("threshold", 0.85)))
        session = self.store.start(profile.id, strat_name)
        totals = self.store.totals(profile.id)
        hub.replace("strategy", strategy.summary())
        hub.think(f"START: joc „{profile.name}”, strategie „{strategy.title}”"
                  + (", AUTO PLAY" if self.autoplay else "") + ".", "ok")

        # AUTO PLAY: deschidem jocul dacă nu e deja pe ecran
        if self.autoplay and profile.package and grab.package not in profile.packages:
            hub.think(f"Deschid jocul {profile.package}…", "action")
            dev.launch_app(profile.package)
            time.sleep(2.5)

        st = {"steps": 0, "actions": 0, "acted_steps": 0, "effective": 0, "games_played": 0, "wins": 0,
              "best_score": 0, "score": None, "lives": None, "level": None, "started": time.time()}
        debug = getattr(dev, "debug_state", None)
        prev_dbg = debug() if debug else None
        no_change = out_of_game = errors = 0
        last_log = 0.0
        last_reason = ""
        thr = float(acfg["change_threshold"])
        stuck_limit = profile.stuck_after_steps if profile.stuck_after_steps is not None else int(acfg["stuck_after_steps"])
        current = grab.wait_fresh(after=time.time() - 0.001)

        while not self.stop_event.is_set():
            if current is None:
                current = grab.wait_fresh(after=time.time() - 0.001)
                continue
            frame, ts = current
            pkg = grab.package
            obs = Observation(frame, ts, pkg, st["steps"])
            st["steps"] += 1

            # ---------- 1. DECIZIE ----------
            decision: Decision | None = None
            outside = bool(profile.package and pkg and pkg not in profile.packages)
            if outside:  # confirmăm (informația periodică poate fi veche de 1-2 secunde)
                pkg = grab.refresh_package()
                outside = bool(pkg and pkg not in profile.packages)
            if outside:
                out_of_game += 1
                if not self.autoplay:
                    if out_of_game == 1:
                        hub.think(f"Jocul nu mai e pe ecran ({pkg}). Aștept să revii în joc.", "warn")
                    time.sleep(1)
                    current = grab.wait_fresh(after=time.time())
                    continue
                if out_of_game % 3 == 0:
                    decision = Decision([Action("launch", package=profile.package), Action.wait(2000)],
                                        reasoning=f"Sunt în afara jocului ({pkg}). Redeschid jocul.", source="watchdog")
                else:
                    decision = Decision([Action.press("BACK"), Action.wait(800)],
                                        reasoning=f"Am ieșit din joc ({pkg}) — probabil o reclamă. Apăs BACK.",
                                        source="watchdog")
            else:
                out_of_game = 0
                if menu:
                    decision = menu.check(obs)
                if decision is None and stuck_limit and no_change >= stuck_limit:
                    w, h = obs.width, obs.height
                    decision = Decision(
                        [random.choice([Action.tap(w * random.uniform(.2, .8), h * random.uniform(.3, .85)),
                                        Action.swipe(w * .5, h * .7, w * .5, h * .3, 250)])],
                        reasoning=f"Ecranul nu s-a schimbat de {no_change} pași — încerc ceva diferit.",
                        source="anti-blocare")
                    no_change = 0
                if decision is None:
                    try:
                        decision = strategy.decide(obs)
                        errors = 0
                    except Exception as e:
                        errors += 1
                        hub.think(f"Strategia a dat eroare: {type(e).__name__}: {e}", "error")
                        if errors >= 5:
                            hub.think("Prea multe erori la rând — opresc AI-ul.", "error")
                            break
                        time.sleep(2)
                        current = grab.wait_fresh(after=time.time())
                        continue

            # ---------- 2. AFIȘARE GÂNDIRE ----------
            now = time.time()
            important = decision.source != strategy.name or strat_name == "vlm"
            if important or (now - last_log > 0.7 and decision.reasoning != last_reason):
                hub.think(decision.reasoning, "decision", source=decision.source,
                          actions=[a.describe() for a in decision.actions],
                          game_state=decision.game_state, confidence=round(decision.confidence, 2))
                last_log, last_reason = now, decision.reasoning

            # ---------- 3. ACȚIUNE ----------
            try:
                for a in decision.actions:
                    if self.stop_event.is_set():
                        break
                    a.execute(dev)
                    if a.type != "wait":
                        st["actions"] += 1
            except DeviceError as e:
                hub.think(f"Acțiunea a eșuat: {e}", "error")
                time.sleep(1)
            if decision.source == "watchdog":
                grab.refresh_package()
            act_ts = time.time()
            time.sleep(profile.step_delay_ms / 1000)

            # ---------- 4. REZULTAT + ÎNVĂȚARE ----------
            nxt = grab.wait_fresh(after=act_ts)
            if nxt is None:
                current = None
                continue
            change = frame_diff(frame, nxt[0])
            only_wait = all(a.type == "wait" for a in decision.actions)
            reward = 1.0 if change > thr else 0.0
            dbg = debug() if debug else None
            if dbg and prev_dbg:  # scor real disponibil (simulator; pe telefon real: OCR, în versiunile următoare)
                d_score = dbg["score"] - prev_dbg["score"] if dbg["level"] == prev_dbg["level"] else 0
                d_lives = min(0, dbg["lives"] - prev_dbg["lives"]) if dbg["screen"] == prev_dbg["screen"] else 0
                if prev_dbg["screen"] == "playing":
                    reward = max(-1.0, min(1.0, d_score + 2 * d_lives)) if (d_score or d_lives) else reward * 0.1
                if prev_dbg["screen"] == "playing" and dbg["screen"] in ("gameover", "victory"):
                    st["games_played"] += 1
                    if dbg["screen"] == "victory":
                        st["wins"] += 1
                        hub.think(f"🏆 Nivelul {dbg['level']} câștigat (scor {dbg['score']})!", "ok")
                    else:
                        hub.think(f"Game over la scorul {dbg['score']}. Reîncerc.", "warn")
                st.update(score=dbg["score"], lives=dbg["lives"], level=dbg["level"])
                st["best_score"] = max(st["best_score"], dbg["score"])
                prev_dbg = dbg
            elif decision.extra.get("menu_button") in ("retry", "next"):
                st["games_played"] += 1
                st["wins"] += decision.extra["menu_button"] == "next"
            if profile.package and grab.package and grab.package not in profile.packages and not outside:
                reward = -1.0  # acțiunea ne-a scos din joc (reclamă, magazin...)
            if not outside and decision.source == strategy.name:
                strategy.feedback(obs, decision, Observation(nxt[0], nxt[1], grab.package, st["steps"]), reward)
            if not only_wait:
                st["acted_steps"] += 1
                if change > thr:
                    st["effective"] += 1
                    no_change = 0
                else:
                    no_change += 1

            # ---------- 5. STATISTICI ----------
            if st["steps"] % 5 == 0 or decision.source != strategy.name:
                self._publish_stats(st, totals, grab)
                hub.replace("strategy", strategy.summary())
            if st["steps"] % 50 == 0:
                self.store.update(session, steps=st["steps"], actions=st["actions"], effective=st["effective"],
                                  best_score=st["best_score"], games_played=st["games_played"], wins=st["wins"])
            if st["wins"] and not self.autoplay and acfg.get("stop_on_objective"):
                hub.think("Obiectiv atins — opresc AI-ul.", "ok")
                break
            current = nxt

        strategy.stop()
        self._publish_stats(st, totals, grab)
        self.store.update(session, steps=st["steps"], actions=st["actions"], effective=st["effective"],
                          best_score=st["best_score"], games_played=st["games_played"], wins=st["wins"],
                          ended=time.time(), result="oprit")
        hub.replace("strategy", strategy.summary())
        hub.think(f"STOP. {st['actions']} acțiuni, {st['games_played']} partide, {st['wins']} victorii.", "ok")

    def _publish_stats(self, st, totals, grab):
        run = max(1e-6, time.time() - st["started"])
        acted = max(1, st["acted_steps"])
        self.hub.replace("stats", {
            "runtime_s": int(run), "steps": st["steps"], "actions": st["actions"],
            "actions_per_min": round(st["actions"] * 60 / run, 1),
            "effective_pct": round(100 * st["effective"] / acted, 1),
            "score": st["score"], "best_score": st["best_score"], "lives": st["lives"], "level": st["level"],
            "games_played": st["games_played"], "wins": st["wins"],
            "capture_ms": round(grab.capture_ms, 1) if grab else None,
            "all_time_sessions": totals["sessions"] + 1,
            "all_time_best": max(totals["best_score"] or 0, st["best_score"]),
        })
