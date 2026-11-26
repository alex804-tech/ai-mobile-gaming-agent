"""Interfața comună pentru orice „telefon” controlat de AI.

Orice dispozitiv (telefon real prin ADB, telefon simulat, mai târziu
emulator sau aplicație Android proprie) implementează aceleași metode.
Restul proiectului vorbește DOAR cu această interfață, așa că putem
schimba modul de conectare fără să atingem AI-ul.
"""
from __future__ import annotations

from abc import ABC, abstractmethod

import numpy as np


class DeviceError(RuntimeError):
    """Eroare de comunicare cu telefonul (cablu scos, ADB oprit etc.)."""


class Device(ABC):
    serial: str = ""
    name: str = ""

    # ---------- ecran ----------
    @abstractmethod
    def screenshot(self) -> np.ndarray:
        """Returnează imaginea ecranului ca matrice BGR (format OpenCV)."""

    # ---------- atingeri ----------
    @abstractmethod
    def tap(self, x: int, y: int) -> None: ...

    @abstractmethod
    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> None: ...

    def long_press(self, x: int, y: int, duration_ms: int = 800) -> None:
        # Pe Android, un „swipe” pe loc = apăsare lungă.
        self.swipe(x, y, x, y, duration_ms)

    @abstractmethod
    def key(self, keycode: str) -> None:
        """Apasă o tastă de sistem: 'BACK', 'HOME', 'ENTER' etc."""

    def text(self, value: str) -> None:  # opțional
        raise NotImplementedError

    # ---------- aplicații ----------
    @abstractmethod
    def launch_app(self, package: str) -> None: ...

    @abstractmethod
    def stop_app(self, package: str) -> None: ...

    @abstractmethod
    def foreground_package(self) -> str | None:
        """Pachetul aplicației afișate acum (ex: 'com.kiloo.subwaysurf')."""

    @abstractmethod
    def installed_packages(self) -> list[str]: ...

    def info(self) -> dict:
        return {"serial": self.serial, "name": self.name}
