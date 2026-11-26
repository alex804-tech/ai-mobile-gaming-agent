"""Un telefon SIMULAT, cu un mini-joc inclus („Prinde ținta”).

De ce există: ca să poți testa tot AI-ul (ecran live, decizii, statistici,
interfață) fără telefon, și ca să putem rula teste automate.

Jocul: apar cercuri VERZI (bune) și pătrate ROȘII (rele).
  - atingi un cerc verde  -> +1 punct
  - atingi un pătrat roșu -> pierzi o viață
  - un cerc verde dispare neatins -> pierzi o viață
  - 3 vieți pierdute -> GAME OVER (buton RETRY)
  - 30 de puncte -> VICTORY (buton NEXT => nivelul următor, mai rapid)
"""
from __future__ import annotations

import random
import threading
import time

import cv2
import numpy as np

from .base import Device

W, H = 720, 1280
DEMO_PACKAGE = "com.demo.targetgame"
LAUNCHER_PACKAGE = "com.android.launcher"
AD_PACKAGE = "com.ads.fullscreen"
WIN_SCORE = 30

# Culori BGR
BG_HOME = (60, 40, 30)
BG_GAME = (70, 45, 25)
GREEN = (80, 200, 60)
RED = (50, 50, 220)
WHITE = (240, 240, 240)
YELLOW = (40, 200, 240)

ICON_RECT = (80, 200, 230, 350)          # x1, y1, x2, y2 — iconița jocului pe ecranul principal
PLAY_RECT = (210, 760, 510, 880)          # butonul PLAY / RETRY / NEXT


def _inside(x, y, rect):
    x1, y1, x2, y2 = rect
    return x1 <= x <= x2 and y1 <= y <= y2


class FakeDevice(Device):
    def __init__(self, seed: int | None = None):
        self.serial = "demo"
        self.name = "Telefon simulat (Demo)"
        self.rng = random.Random(seed)
        self.lock = threading.Lock()
        self.app = LAUNCHER_PACKAGE
        self.screen = "home"          # home | menu | playing | gameover | victory
        self.level = 1
        self._reset_round()
        self.total_taps = 0

    # ---------- logica jocului ----------
    def _reset_round(self):
        self.score = 0
        self.lives = 3
        self.objects: list[dict] = []   # {kind, x, y, r, born, ttl}
        self.next_spawn = time.monotonic()

    def _update(self):
        now = time.monotonic()
        if self.screen != "playing":
            return
        speed = 1.0 + 0.25 * (self.level - 1)
        # obiecte expirate
        alive = []
        for o in self.objects:
            if now - o["born"] > o["ttl"]:
                if o["kind"] == "good":
                    self.lives -= 1
            else:
                alive.append(o)
        self.objects = alive
        # obiecte noi
        if now >= self.next_spawn and len(self.objects) < 4:
            kind = "bad" if self.rng.random() < 0.35 else "good"
            r = self.rng.randint(45, 70)
            for _ in range(20):  # căutăm un loc liber
                x = self.rng.randint(r + 10, W - r - 10)
                y = self.rng.randint(260 + r, H - r - 60)
                if all((x - o["x"]) ** 2 + (y - o["y"]) ** 2 > (r + o["r"] + 20) ** 2 for o in self.objects):
                    self.objects.append({"kind": kind, "x": x, "y": y, "r": r, "born": now,
                                         "ttl": self.rng.uniform(2.5, 4.0) / speed})
                    break
            self.next_spawn = now + self.rng.uniform(0.5, 1.1) / speed
        if self.lives <= 0:
            self.screen = "gameover"
        elif self.score >= WIN_SCORE:
            self.screen = "victory"

    # ---------- desenare ----------
    def _render(self) -> np.ndarray:
        img = np.zeros((H, W, 3), np.uint8)
        font = cv2.FONT_HERSHEY_SIMPLEX
        cv2.rectangle(img, (0, 0), (W, 50), (20, 20, 20), -1)
        cv2.putText(img, "12:00", (20, 35), font, 0.8, WHITE, 2)
        if self.app == LAUNCHER_PACKAGE:
            img[50:] = BG_HOME
            x1, y1, x2, y2 = ICON_RECT
            cv2.rectangle(img, (x1, y1), (x2, y2), (30, 140, 255), -1)
            cv2.circle(img, ((x1 + x2) // 2, (y1 + y2) // 2), 45, GREEN, -1)
            cv2.putText(img, "Prinde tinta", (x1 - 10, y2 + 40), font, 0.75, WHITE, 2)
            for i, label in enumerate(["Setari", "Galerie"]):
                bx = 300 + i * 190
                cv2.rectangle(img, (bx, y1), (bx + 150, y2), (120, 120, 120), -1)
                cv2.putText(img, label, (bx + 5, y2 + 40), font, 0.75, WHITE, 2)
            return img

        if self.app == AD_PACKAGE:
            img[50:] = (200, 200, 200)
            cv2.putText(img, "RECLAMA", (180, 600), font, 2.2, (60, 60, 60), 6)
            cv2.putText(img, "X", (650, 110), font, 1.4, (60, 60, 60), 3)
            return img
        img[50:] = BG_GAME
        if self.screen == "menu":
            cv2.putText(img, "PRINDE TINTA", (120, 400), font, 2.0, YELLOW, 5)
            cv2.putText(img, f"Nivel {self.level}", (270, 500), font, 1.2, WHITE, 3)
            self._button(img, "PLAY", GREEN)
        elif self.screen == "playing":
            cv2.putText(img, f"Scor: {self.score}/{WIN_SCORE}", (20, 120), font, 1.2, WHITE, 3)
            cv2.putText(img, f"Vieti: {self.lives}", (480, 120), font, 1.2, WHITE, 3)
            cv2.putText(img, f"Nivel {self.level}", (20, 190), font, 1.0, YELLOW, 2)
            for o in self.objects:
                if o["kind"] == "good":
                    cv2.circle(img, (o["x"], o["y"]), o["r"], GREEN, -1)
                    cv2.circle(img, (o["x"], o["y"]), o["r"] // 3, WHITE, -1)
                else:
                    r = o["r"]
                    cv2.rectangle(img, (o["x"] - r, o["y"] - r), (o["x"] + r, o["y"] + r), RED, -1)
        elif self.screen == "gameover":
            cv2.putText(img, "GAME OVER", (150, 450), font, 2.2, RED, 6)
            cv2.putText(img, f"Scor: {self.score}", (260, 560), font, 1.4, WHITE, 3)
            self._button(img, "RETRY", (200, 140, 40))
        elif self.screen == "victory":
            cv2.putText(img, "VICTORY!", (170, 450), font, 2.4, YELLOW, 6)
            cv2.putText(img, f"Nivel {self.level} terminat", (170, 560), font, 1.2, WHITE, 3)
            self._button(img, "NEXT", GREEN)
        return img

    @staticmethod
    def _button(img, label, color):
        x1, y1, x2, y2 = PLAY_RECT
        cv2.rectangle(img, (x1, y1), (x2, y2), color, -1)
        cv2.rectangle(img, (x1, y1), (x2, y2), WHITE, 3)
        size = cv2.getTextSize(label, cv2.FONT_HERSHEY_SIMPLEX, 1.6, 4)[0]
        cv2.putText(img, label, ((x1 + x2 - size[0]) // 2, (y1 + y2 + size[1]) // 2),
                    cv2.FONT_HERSHEY_SIMPLEX, 1.6, WHITE, 4)

    # ---------- interfața Device ----------
    def screenshot(self) -> np.ndarray:
        with self.lock:
            self._update()
            return self._render()

    def tap(self, x: int, y: int) -> None:
        with self.lock:
            self._update()
            self.total_taps += 1
            if self.app == AD_PACKAGE:
                if x > 600 and y < 160:  # butonul X al reclamei
                    self.app = DEMO_PACKAGE
                return
            if self.app == LAUNCHER_PACKAGE:
                if _inside(x, y, ICON_RECT):
                    self.app, self.screen = DEMO_PACKAGE, "menu"
                return
            if self.screen in ("menu", "gameover", "victory") and _inside(x, y, PLAY_RECT):
                if self.screen == "victory":
                    self.level += 1
                self._reset_round()
                self.screen = "playing"
                return
            if self.screen == "playing":
                for o in list(self.objects):
                    if (x - o["x"]) ** 2 + (y - o["y"]) ** 2 <= (o["r"] + 8) ** 2 or (
                        o["kind"] == "bad" and abs(x - o["x"]) <= o["r"] and abs(y - o["y"]) <= o["r"]
                    ):
                        self.objects.remove(o)
                        if o["kind"] == "good":
                            self.score += 1
                        else:
                            self.lives -= 1
                        break
                self._update()

    def swipe(self, x1, y1, x2, y2, duration_ms=300) -> None:
        if abs(x1 - x2) < 15 and abs(y1 - y2) < 15:
            self.tap(x1, y1)  # apăsare lungă = atingere în jocul demo

    def key(self, keycode: str) -> None:
        with self.lock:
            k = keycode.upper()
            if k == "HOME":
                self.app, self.screen = LAUNCHER_PACKAGE, "home"
            elif k == "BACK":
                if self.app == AD_PACKAGE:
                    self.app = DEMO_PACKAGE
                elif self.screen in ("playing", "gameover", "victory"):
                    self.screen = "menu"
                elif self.screen == "menu":
                    self.app, self.screen = LAUNCHER_PACKAGE, "home"

    def launch_app(self, package: str) -> None:
        with self.lock:
            if package == DEMO_PACKAGE:
                self.app = DEMO_PACKAGE
                if self.screen == "home":
                    self.screen = "menu"

    def stop_app(self, package: str) -> None:
        with self.lock:
            if package == DEMO_PACKAGE:
                self.app, self.screen = LAUNCHER_PACKAGE, "home"
                self.level = 1
                self._reset_round()

    def foreground_package(self) -> str | None:
        return self.app

    def installed_packages(self) -> list[str]:
        return [DEMO_PACKAGE]

    def open_ad(self) -> None:
        """Simulează o reclamă pe tot ecranul (o altă aplicație deschisă peste joc)."""
        with self.lock:
            self.app = AD_PACKAGE

    def debug_state(self) -> dict:
        """Doar pentru simulator: scorul „adevărat” (pe telefon real îl vom citi cu OCR)."""
        with self.lock:
            return {"screen": self.screen, "score": self.score, "lives": self.lives, "level": self.level}

    def info(self) -> dict:
        return {"serial": self.serial, "name": self.name, "type": "demo"}
