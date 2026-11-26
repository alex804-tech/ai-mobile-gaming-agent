"""Strategia COLOR TARGET — pentru jocuri de reflex de tip „atinge obiectul”.

Rapidă (doar OpenCV, ~milisecunde): caută obiecte de culoarea „bună”, le
evită pe cele de culoarea „rea” și le atinge. Culorile se configurează în
profilul jocului (fișierul .yaml), deci aceeași strategie merge pe multe
jocuri de tip „tap the target / whack-a-mole / bubble”.
"""
from __future__ import annotations

from ...vision.screen import find_color_blobs
from ..actions import Action, Decision
from ..strategy_base import Observation, Strategy, register_strategy


@register_strategy
class ColorTargetStrategy(Strategy):
    name = "color_target"
    title = "Color Target (reflex rapid)"
    description = ("Atinge obiectele de culoarea-țintă și le evită pe cele periculoase. "
                   "Culorile se setează în profilul jocului.")

    def __init__(self, *a, **kw):
        super().__init__(*a, **kw)
        p = self.params
        self.target = p.get("target", [[[45, 100, 120], [80, 255, 255]]])
        self.avoid = p.get("avoid", [])
        self.min_area = int(p.get("min_area", 800))
        self.top_ignore = float(p.get("top_ignore", 0.12))
        self.margin = int(p.get("avoid_margin", 30))
        self.idle_ms = int(p.get("idle_wait_ms", 80))
        st = self.memory.get_state(self.name)
        self.hits = st.get("hits", 0)
        self.tries = st.get("tries", 0)
        self._pending = False

    def decide(self, obs: Observation) -> Decision:
        targets = find_color_blobs(obs.frame, self.target, self.min_area, self.top_ignore)
        dangers = find_color_blobs(obs.frame, self.avoid, self.min_area, self.top_ignore) if self.avoid else []

        def safe(t):
            for d in dangers:
                x, y, w, h = d["bbox"]
                if x - self.margin <= t["x"] <= x + w + self.margin and y - self.margin <= t["y"] <= y + h + self.margin:
                    return False
            return True

        good = [t for t in targets if safe(t)]
        if not good:
            self._pending = False
            why = "Nicio țintă sigură pe ecran" + (f" ({len(dangers)} pericole evitate)" if dangers else "")
            return Decision([Action.wait(self.idle_ms)], reasoning=why + " — aștept.",
                            source=self.name, confidence=0.4,
                            game_state=f"{len(targets)} ținte, {len(dangers)} pericole")
        # atingem toate țintele sigure într-o singură decizie (mai rapid)
        good = good[: int(self.params.get("max_taps", 3))]
        self._pending = True
        rate = f", precizie {self.hits / self.tries:.0%}" if self.tries else ""
        return Decision(
            actions=[Action.tap(t["x"], t["y"]) for t in good],
            reasoning=(f"Văd {len(targets)} ținte și {len(dangers)} pericole. "
                       f"Ating {len(good)} ținte sigure{rate}."),
            source=self.name, confidence=0.85,
            game_state=f"{len(targets)} ținte, {len(dangers)} pericole",
        )

    def feedback(self, obs, decision, new_obs, reward):
        if self._pending:
            self.tries += 1
            if reward > 0:
                self.hits += 1
        self._pending = False

    def stop(self):
        self.memory.set_state(self.name, {"hits": self.hits, "tries": self.tries})
        super().stop()

    def summary(self):
        s = super().summary()
        if self.tries:
            s["learned"] = f"Precizie istorică: {self.hits}/{self.tries} ({self.hits / self.tries:.0%})"
        return s
