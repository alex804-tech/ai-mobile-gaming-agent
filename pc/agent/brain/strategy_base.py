"""Baza pentru toate strategiile de joc.

O strategie primește ce vede AI-ul (Observation) și întoarce o decizie
(Decision). După ce acțiunea e făcută, primește rezultatul (feedback) ca să
învețe. Ca să adaugi o strategie nouă: creezi un fișier în
`agent/brain/strategies/`, scrii o clasă care moștenește `Strategy` și pui
deasupra `@register_strategy`. Gata — apare automat în interfață.
"""
from __future__ import annotations

import time
from dataclasses import dataclass, field

import numpy as np

from ..memory.store import GameMemory
from .actions import Decision


@dataclass
class Observation:
    frame: np.ndarray          # imaginea ecranului (BGR)
    ts: float                  # momentul capturii
    package: str | None        # aplicația din prim-plan
    step: int = 0

    @property
    def width(self) -> int:
        return self.frame.shape[1]

    @property
    def height(self) -> int:
        return self.frame.shape[0]


@dataclass
class GameContext:
    game_id: str
    game_name: str
    package: str | None
    objective: str = ""
    hints: list[str] = field(default_factory=list)


STRATEGIES: dict[str, type["Strategy"]] = {}


def register_strategy(cls):
    STRATEGIES[cls.name] = cls
    return cls


class Strategy:
    name = "base"
    title = "Strategie de bază"
    description = ""
    needs_api_key = False

    def __init__(self, ctx: GameContext, memory: GameMemory, params: dict | None = None, config: dict | None = None):
        self.ctx = ctx
        self.memory = memory
        self.params = params or {}
        self.config = config or {}
        self.started = time.time()

    def decide(self, obs: Observation) -> Decision:
        raise NotImplementedError

    def feedback(self, obs: Observation, decision: Decision, new_obs: Observation, reward: float) -> None:
        """Rezultatul ultimei decizii. reward > 0 = bine, < 0 = rău."""

    def stop(self) -> None:
        """Salvează ce a învățat."""
        self.memory.save()

    def summary(self) -> dict:
        """Ce afișăm în panoul GAME STRATEGY."""
        return {"name": self.name, "title": self.title, "description": self.description,
                "notes": self.memory.notes[-10:]}
