"""Panoul de stare partajat între AI (care rulează în fundal) și interfața grafică."""
from __future__ import annotations

import threading
import time
from collections import deque


class StateHub:
    def __init__(self):
        self.lock = threading.Lock()
        self.frame_jpeg: bytes | None = None
        self.frame_seq = 0
        self.frame_size = (0, 0)       # (lățime, înălțime) a ecranului real al telefonului
        self.thoughts: deque[dict] = deque(maxlen=300)
        self.thought_seq = 0
        self.data: dict = {
            "status": "deconectat", "running": False, "autoplay": False, "device": None,
            "detection": {}, "strategy": {}, "stats": {}, "error": "",
        }
        self.data_seq = 0

    def set_frame(self, jpeg: bytes, size: tuple[int, int]) -> None:
        with self.lock:
            self.frame_jpeg, self.frame_size = jpeg, size
            self.frame_seq += 1

    def think(self, text: str, kind: str = "info", **extra) -> None:
        with self.lock:
            self.thought_seq += 1
            self.thoughts.append({"id": self.thought_seq, "t": time.time(), "kind": kind, "text": text, **extra})

    def update(self, **fields) -> None:
        with self.lock:
            for k, v in fields.items():
                if isinstance(v, dict) and isinstance(self.data.get(k), dict) and k != "device":
                    self.data[k] = {**self.data[k], **v}
                else:
                    self.data[k] = v
            self.data_seq += 1

    def replace(self, key: str, value) -> None:
        with self.lock:
            self.data[key] = value
            self.data_seq += 1

    def snapshot(self, since_thought: int = 0) -> dict:
        with self.lock:
            return {"data": dict(self.data), "data_seq": self.data_seq, "frame_seq": self.frame_seq,
                    "frame_size": self.frame_size,
                    "thoughts": [t for t in self.thoughts if t["id"] > since_thought]}
