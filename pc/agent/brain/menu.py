"""Navigatorul de meniuri: apasă automat butoane cunoscute (PLAY, RETRY, NEXT...).

Lucrează ÎNAINTEA strategiei: dacă pe ecran e un buton pe care îl
recunoaște din pozele jocului, îl apasă direct (rapid, fără să „gândească”).
"""
from __future__ import annotations

import time

from ..vision.templates import TemplateLibrary
from .actions import Action, Decision
from .strategy_base import Observation


class MenuNavigator:
    def __init__(self, folder, buttons: list[str] | None = None, threshold: float = 0.85,
                 reference_height: int = 1280, cooldown_s: float = 1.5):
        self.lib = TemplateLibrary(folder, reference_height)
        self.buttons = buttons or None
        self.threshold = threshold
        self.cooldown_s = cooldown_s
        self._last: dict[str, float] = {}

    @property
    def active(self) -> bool:
        return len(self.lib) > 0

    def check(self, obs: Observation) -> Decision | None:
        if not self.active:
            return None
        m = self.lib.find(obs.frame, self.threshold, self.buttons)
        if not m:
            return None
        now = time.monotonic()
        if now - self._last.get(m.name, 0) < self.cooldown_s:
            return None  # tocmai l-am apăsat; lăsăm jocul să reacționeze
        self._last[m.name] = now
        return Decision([Action.tap(m.x, m.y)], source="meniu", confidence=m.score,
                        reasoning=f"Recunosc butonul „{m.name.upper()}” (potrivire {m.score:.0%}) — îl apăs.",
                        game_state=f"meniu: {m.name}", extra={"menu_button": m.name})
