"""Strategia EXPLORER — merge pe ORICE joc, fără internet și fără cheie API.

Cum gândește:
 1. Recunoaște ecranul curent după „amprenta vizuală” (meniu, nivel, pauză...).
 2. Găsește pe ecran zonele care arată a butoane / obiecte.
 3. Alege ce să atingă după ce a învățat până acum: preferă acțiunile care
    au dat rezultate (au schimbat ecranul / au crescut scorul), dar mai
    încearcă și lucruri noi (algoritmul UCB, folosit în învățarea prin
    recompensă).
 4. Ține minte totul în memoria jocului => devine mai bun de la o sesiune la alta.

E o strategie de explorare: bună pentru meniuri, jocuri simple de tip „tap”,
idle/clicker și ca rezervă. Pentru jocuri de reflex se folosesc plugin-uri
dedicate, iar pentru înțelegere „umană” strategia VLM.
"""
from __future__ import annotations

import math
import random

from ...vision.screen import dhash, find_ui_candidates, hamming
from ..actions import Action, Decision
from ..strategy_base import Observation, Strategy, register_strategy

GRID_X, GRID_Y = 8, 14
SWIPES = {"swipe_sus": (0.5, 0.7, 0.5, 0.3), "swipe_jos": (0.5, 0.3, 0.5, 0.7),
          "swipe_stanga": (0.8, 0.5, 0.2, 0.5), "swipe_dreapta": (0.2, 0.5, 0.8, 0.5)}


@register_strategy
class ExplorerStrategy(Strategy):
    name = "explorer"
    title = "Explorer (învățare prin încercare)"
    description = ("Recunoaște ecranele, găsește butoanele și învață ce acțiuni funcționează "
                   "(recompensă = progres pe ecran). Merge offline, pe orice joc.")

    MAX_SCREENS = 300

    def __init__(self, *a, **kw):
        super().__init__(*a, **kw)
        st = self.memory.get_state(self.name)
        self.screens: list[dict] = st.get("screens", [])   # [{h: str, seen: int, cells: {key: [n, total]}}]
        self.c = float(self.params.get("exploration", 0.8))
        self.swipe_weight = float(self.params.get("swipe_weight", 0.3))
        self.rng = random.Random()
        self._last: tuple[int, str] | None = None

    def _screen_index(self, h: int) -> int:
        best, best_d = -1, 99
        for i, s in enumerate(self.screens):
            d = hamming(h, int(s["h"]))
            if d < best_d:
                best, best_d = i, d
        if best >= 0 and best_d <= 6:
            return best
        if len(self.screens) >= self.MAX_SCREENS:  # uităm ecranul cel mai rar văzut
            self.screens.sort(key=lambda s: -s["seen"])
            self.screens.pop()
        self.screens.append({"h": str(h), "seen": 0, "cells": {}})
        return len(self.screens) - 1

    def decide(self, obs: Observation) -> Decision:
        w, h = obs.width, obs.height
        idx = self._screen_index(dhash(obs.frame))
        screen = self.screens[idx]
        screen["seen"] += 1

        options: dict[str, tuple[Action, str]] = {}
        for c in find_ui_candidates(obs.frame):
            key = f"{min(GRID_X - 1, c['x'] * GRID_X // w)},{min(GRID_Y - 1, c['y'] * GRID_Y // h)}"
            if key not in options:
                options[key] = (Action.tap(c["x"], c["y"]), f"element {c['source']} {c['w']}x{c['h']}")
        if len(options) < 3:  # ecran fără butoane clare => încercăm o grilă
            for _ in range(6):
                gx, gy = self.rng.randrange(GRID_X), self.rng.randrange(2, GRID_Y)
                x, y = int((gx + 0.5) * w / GRID_X), int((gy + 0.5) * h / GRID_Y)
                options.setdefault(f"{gx},{gy}", (Action.tap(x, y), "zonă din grilă"))
        if self.swipe_weight > 0:
            for k, (a, b, c2, d) in SWIPES.items():
                options[k] = (Action.swipe(a * w, b * h, c2 * w, d * h, 250), "gest de swipe")

        total_n = sum(v[0] for v in screen["cells"].values()) + 1
        best_key, best_val = None, -1e9
        for key, _ in options.items():
            n, tot = screen["cells"].get(key, [0, 0.0])
            mean = tot / n if n else 0.5
            if key.startswith("swipe"):
                mean *= self.swipe_weight / 0.3 if n == 0 else 1
            val = mean + self.c * math.sqrt(math.log(total_n + 1) / (n + 1)) + self.rng.random() * 1e-3
            if val > best_val:
                best_key, best_val = key, val
        action, why = options[best_key]
        n, tot = screen["cells"].get(best_key, [0, 0.0])
        self._last = (idx, best_key)
        history = (f"încercat de {n} ori, recompensă medie {tot / n:.2f}" if n
                   else "neîncercat încă — explorez")
        return Decision(
            actions=[action], source=self.name, confidence=min(0.95, 0.3 + 0.05 * n),
            reasoning=(f"Ecranul #{idx + 1} (văzut de {screen['seen']} ori, {len(options)} opțiuni). "
                       f"Aleg {why}: {history}."),
            game_state=f"ecran #{idx + 1}",
        )

    def feedback(self, obs, decision, new_obs, reward):
        if not self._last:
            return
        idx, key = self._last
        if idx < len(self.screens):
            cell = self.screens[idx]["cells"].setdefault(key, [0, 0.0])
            cell[0] += 1
            cell[1] += float(reward)
        self._last = None

    def stop(self):
        self.memory.set_state(self.name, {"screens": self.screens})
        super().stop()

    def summary(self):
        s = super().summary()
        known = sum(len(x["cells"]) for x in self.screens)
        s["learned"] = f"{len(self.screens)} ecrane cunoscute, {known} acțiuni evaluate"
        return s
