"""Controlul unui telefon Android REAL prin ADB (Android Debug Bridge).

Cum funcționează:
    PC  --(cablu USB sau Wi-Fi)-->  serviciul „adbd” de pe telefon
    - captura de ecran:  adb exec-out screencap -p      (imagine PNG)
    - atingere:          adb shell input tap X Y
    - swipe:             adb shell input swipe X1 Y1 X2 Y2 DURATA
    - deschidere joc:    adb shell monkey -p PACHET 1

Nu e nevoie de root și nici de vreo aplicație instalată pe telefon.
Trebuie doar „USB debugging” activat în Opțiunile pentru dezvoltatori.
"""
from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

import cv2
import numpy as np

from .base import Device, DeviceError

PROJECT_ROOT = Path(__file__).resolve().parents[2]

# Pe Windows ascundem fereastra neagră de consolă care apare la fiecare comandă.
_NO_WINDOW = 0x08000000 if sys.platform == "win32" else 0


def find_adb(configured: str | None = None) -> str:
    """Caută programul adb: în config, în folderul proiectului, apoi în PATH."""
    exe = "adb.exe" if sys.platform == "win32" else "adb"
    candidates: list[Path] = []
    if configured:
        candidates.append(Path(configured).expanduser())
    candidates += [
        PROJECT_ROOT / "platform-tools" / exe,
        Path.home() / "platform-tools" / exe,
    ]
    if os.environ.get("ANDROID_HOME"):
        candidates.append(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / exe)
    if sys.platform == "win32" and os.environ.get("LOCALAPPDATA"):
        candidates.append(Path(os.environ["LOCALAPPDATA"]) / "Android" / "Sdk" / "platform-tools" / exe)
    for c in candidates:
        if c.is_file():
            return str(c)
    found = shutil.which("adb")
    if found:
        return found
    raise DeviceError(
        "Nu găsesc programul 'adb'. Descarcă „SDK Platform-Tools” de la Google și "
        "dezarhivează folderul 'platform-tools' în folderul proiectului (vezi README)."
    )


def _run(cmd: list[str], timeout: float = 10, binary: bool = False):
    try:
        res = subprocess.run(cmd, capture_output=True, timeout=timeout, creationflags=_NO_WINDOW)
    except subprocess.TimeoutExpired as e:
        raise DeviceError(f"Comanda a durat prea mult: {' '.join(cmd[-3:])}") from e
    except FileNotFoundError as e:
        raise DeviceError(f"Nu pot porni {cmd[0]}") from e
    if res.returncode != 0:
        err = res.stderr.decode(errors="replace").strip()
        raise DeviceError(f"ADB a returnat eroare: {err or res.returncode}")
    return res.stdout if binary else res.stdout.decode(errors="replace")


def list_adb_devices(adb_path: str | None = None) -> list[dict]:
    """Lista telefoanelor conectate. Ex: [{'serial': 'R58M...', 'state': 'device', 'model': 'SM_A515F'}]"""
    adb = find_adb(adb_path)
    out = _run([adb, "devices", "-l"], timeout=15)
    devices = []
    for line in out.splitlines()[1:]:
        line = line.strip()
        if not line or line.startswith("*"):
            continue
        parts = line.split()
        serial, state = parts[0], parts[1] if len(parts) > 1 else "unknown"
        extras = dict(p.split(":", 1) for p in parts[2:] if ":" in p)
        devices.append({"serial": serial, "state": state, "model": extras.get("model", "")})
    return devices


KEYCODES = {
    "BACK": 4, "HOME": 3, "ENTER": 66, "APP_SWITCH": 187, "MENU": 82,
    "VOLUME_UP": 24, "VOLUME_DOWN": 25, "SPACE": 62, "DEL": 67,
    "DPAD_UP": 19, "DPAD_DOWN": 20, "DPAD_LEFT": 21, "DPAD_RIGHT": 22,
}

_PKG_RE = re.compile(r"\b([a-zA-Z][\w]*(?:\.[\w]+)+)/[\w.$]+")


def parse_foreground(dumpsys_output: str) -> str | None:
    """Extrage pachetul aplicației din ieșirea comenzii 'dumpsys'."""
    keys = ("mCurrentFocus", "mFocusedApp", "topResumedActivity", "mResumedActivity", "ResumedActivity")
    for key in keys:
        for line in dumpsys_output.splitlines():
            if key in line:
                m = _PKG_RE.search(line)
                if m:
                    return m.group(1)
    return None


class AdbDevice(Device):
    def __init__(self, serial: str | None = None, adb_path: str | None = None):
        self.adb = find_adb(adb_path)
        if serial is None:
            ready = [d for d in list_adb_devices(self.adb) if d["state"] == "device"]
            if not ready:
                raise DeviceError(
                    "Niciun telefon conectat. Verifică cablul, USB debugging și "
                    "acceptă pe telefon mesajul „Permiteți depanarea USB?”."
                )
            serial = ready[0]["serial"]
        self.serial = serial
        try:
            model = self.shell("getprop ro.product.model").strip()
        except DeviceError:
            model = ""
        self.name = model or serial

    # ---------- comenzi de bază ----------
    def _cmd(self, *args: str) -> list[str]:
        return [self.adb, "-s", self.serial, *args]

    def shell(self, command: str, timeout: float = 10) -> str:
        return _run(self._cmd("shell", command), timeout=timeout)

    # ---------- ecran ----------
    def screenshot(self) -> np.ndarray:
        data = _run(self._cmd("exec-out", "screencap", "-p"), timeout=10, binary=True)
        if not data.startswith(b"\x89PNG"):
            # Unele telefoane vechi transformă \n în \r\n — reparăm.
            data = data.replace(b"\r\n", b"\n")
        img = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)
        if img is None:
            raise DeviceError("Captura de ecran nu a putut fi citită.")
        return img

    # ---------- atingeri ----------
    def tap(self, x: int, y: int) -> None:
        self.shell(f"input tap {int(x)} {int(y)}")

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> None:
        self.shell(f"input swipe {int(x1)} {int(y1)} {int(x2)} {int(y2)} {int(duration_ms)}",
                   timeout=10 + duration_ms / 1000)

    def key(self, keycode: str) -> None:
        code = KEYCODES.get(keycode.upper(), keycode)
        self.shell(f"input keyevent {code}")

    def text(self, value: str) -> None:
        safe = re.sub(r"([\\\"'`$&|;<>()*?!#~])", r"\\\1", value).replace(" ", "%s")
        self.shell(f"input text {safe}")

    # ---------- aplicații ----------
    def launch_app(self, package: str) -> None:
        self.shell(f"monkey -p {package} -c android.intent.category.LAUNCHER 1")

    def stop_app(self, package: str) -> None:
        self.shell(f"am force-stop {package}")

    def foreground_package(self) -> str | None:
        out = self.shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'; true")
        pkg = parse_foreground(out)
        if pkg is None:
            out = self.shell("dumpsys activity activities | grep -E 'ResumedActivity'; true")
            pkg = parse_foreground(out)
        return pkg

    def installed_packages(self) -> list[str]:
        out = self.shell("pm list packages -3")  # -3 = doar aplicațiile instalate de utilizator
        return sorted(l.split(":", 1)[1].strip() for l in out.splitlines() if l.startswith("package:"))

    def info(self) -> dict:
        return {"serial": self.serial, "name": self.name, "type": "adb"}
