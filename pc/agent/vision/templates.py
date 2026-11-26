"""Recunoașterea butoanelor după imagine (template matching).

Pui o poză decupată a butonului (ex: „play.png”) în folderul jocului și
AI-ul îl va găsi pe ecran, chiar dacă telefonul are altă rezoluție
(căutăm la mai multe scări).
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

import cv2
import numpy as np

from .screen import resize_max

WORK_SIDE = 640  # lucrăm pe imagini micșorate => rapid


@dataclass
class TemplateMatch:
    name: str
    x: int
    y: int
    score: float


class TemplateLibrary:
    def __init__(self, folder: str | Path | None, reference_height: int = 1280):
        """reference_height = înălțimea ecranului pe care au fost decupate pozele."""
        self.templates: dict[str, np.ndarray] = {}
        self.reference_height = reference_height
        if folder and Path(folder).is_dir():
            for p in sorted(Path(folder).glob("*.png")):
                img = cv2.imread(str(p), cv2.IMREAD_GRAYSCALE)
                if img is not None:
                    self.templates[p.stem] = img

    def __len__(self):
        return len(self.templates)

    def find(self, frame: np.ndarray, threshold: float = 0.85,
             names: list[str] | None = None) -> TemplateMatch | None:
        if not self.templates:
            return None
        small = resize_max(frame, WORK_SIDE)
        gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
        to_orig = frame.shape[0] / small.shape[0]
        base = small.shape[0] / self.reference_height
        best: TemplateMatch | None = None
        for name, tpl in self.templates.items():
            if names and name not in names:
                continue
            for factor in (0.8, 0.9, 1.0, 1.1, 1.25):
                s = base * factor
                t = cv2.resize(tpl, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
                if t.shape[0] < 8 or t.shape[1] < 8 or t.shape[0] > gray.shape[0] or t.shape[1] > gray.shape[1]:
                    continue
                res = cv2.matchTemplate(gray, t, cv2.TM_CCOEFF_NORMED)
                _, val, _, loc = cv2.minMaxLoc(res)
                if val >= threshold and (best is None or val > best.score):
                    cx = (loc[0] + t.shape[1] / 2) * to_orig
                    cy = (loc[1] + t.shape[0] / 2) * to_orig
                    best = TemplateMatch(name, int(cx), int(cy), float(val))
        return best
