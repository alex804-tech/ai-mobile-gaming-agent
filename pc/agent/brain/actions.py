"""Acțiunile pe care AI-ul le poate face pe telefon + „decizia” care le conține."""
from __future__ import annotations

import time
from dataclasses import dataclass, field

from ..device.base import Device

ACTION_TYPES = ("tap", "swipe", "long_press", "key", "wait", "launch", "text")


@dataclass
class Action:
    type: str
    x: int = 0
    y: int = 0
    x2: int = 0
    y2: int = 0
    duration_ms: int = 300
    key: str = ""
    text: str = ""
    package: str = ""

    def __post_init__(self):
        if self.type not in ACTION_TYPES:
            raise ValueError(f"Acțiune necunoscută: {self.type}")

    # constructori scurți
    @classmethod
    def tap(cls, x, y):
        return cls("tap", int(x), int(y))

    @classmethod
    def swipe(cls, x, y, x2, y2, duration_ms=300):
        return cls("swipe", int(x), int(y), int(x2), int(y2), int(duration_ms))

    @classmethod
    def long_press(cls, x, y, duration_ms=800):
        return cls("long_press", int(x), int(y), duration_ms=int(duration_ms))

    @classmethod
    def press(cls, key):
        return cls("key", key=key)

    @classmethod
    def wait(cls, ms):
        return cls("wait", duration_ms=int(ms))

    def execute(self, device: Device) -> None:
        t = self.type
        if t == "tap":
            device.tap(self.x, self.y)
        elif t == "swipe":
            device.swipe(self.x, self.y, self.x2, self.y2, self.duration_ms)
        elif t == "long_press":
            device.long_press(self.x, self.y, self.duration_ms)
        elif t == "key":
            device.key(self.key)
        elif t == "wait":
            time.sleep(self.duration_ms / 1000)
        elif t == "launch":
            device.launch_app(self.package)
        elif t == "text":
            device.text(self.text)

    def describe(self) -> str:
        t = self.type
        if t == "tap":
            return f"Atinge ({self.x}, {self.y})"
        if t == "swipe":
            return f"Swipe ({self.x},{self.y}) → ({self.x2},{self.y2})"
        if t == "long_press":
            return f"Ține apăsat ({self.x}, {self.y}) {self.duration_ms} ms"
        if t == "key":
            return f"Tasta {self.key}"
        if t == "wait":
            return f"Așteaptă {self.duration_ms} ms"
        if t == "launch":
            return f"Deschide {self.package}"
        return f"Scrie „{self.text}”"

    def to_dict(self) -> dict:
        return {k: v for k, v in self.__dict__.items() if v not in (0, "", None) or k == "type"}


@dataclass
class Decision:
    actions: list[Action]
    reasoning: str = ""
    source: str = ""                 # ce componentă a decis (strategie / meniu / watchdog)
    confidence: float = 0.5
    game_state: str = ""             # descrierea situației din joc (opțional)
    extra: dict = field(default_factory=dict)
