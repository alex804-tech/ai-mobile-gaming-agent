"""Verificare pas cu pas: e totul instalat și conectat corect?

    python check_setup.py

Trimite-mi rezultatul dacă ceva apare cu ✗.
"""
from __future__ import annotations

import importlib
import os
import sys
import time

OK, BAD, INFO = "✓", "✗", "•"
problems = 0


def say(sym, msg):
    global problems
    if sym == BAD:
        problems += 1
    print(f"  {sym} {msg}")


def main():
    print("\n=== 1. Python ===")
    v = sys.version_info
    say(OK if v >= (3, 10) else BAD, f"Python {v.major}.{v.minor}.{v.micro}" + ("" if v >= (3, 10) else " — ai nevoie de 3.10 sau mai nou"))

    print("\n=== 2. Biblioteci ===")
    for mod, pkg in [("cv2", "opencv-python"), ("numpy", "numpy"), ("fastapi", "fastapi"),
                     ("uvicorn", "uvicorn"), ("yaml", "pyyaml"), ("anthropic", "anthropic (opțional)")]:
        try:
            importlib.import_module(mod)
            say(OK, pkg)
        except ImportError:
            say(INFO if "opțional" in pkg else BAD, f"{pkg} lipsește → pip install -r requirements.txt")

    print("\n=== 3. ADB (legătura cu telefonul) ===")
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from agent.config import load_config
    from agent.device.adb_device import AdbDevice, find_adb, list_adb_devices
    from agent.device.base import DeviceError
    cfg = load_config()
    try:
        adb = find_adb(cfg.get("adb_path") or None)
        say(OK, f"adb găsit: {adb}")
    except DeviceError as e:
        say(BAD, str(e))
        return finish()

    print("\n=== 4. Telefon ===")
    try:
        devs = list_adb_devices(adb)
    except DeviceError as e:
        say(BAD, str(e))
        return finish()
    if not devs:
        say(BAD, "Niciun telefon. Verifică: cablu de DATE (nu doar încărcare), USB debugging pornit, "
                 "mod USB „Transfer fișiere”.")
        return finish()
    for d in devs:
        state = {"device": "pregătit", "unauthorized": "NEAUTORIZAT — acceptă pe telefon „Permiteți depanarea USB?”",
                 "offline": "offline — scoate și reintrodu cablul"}.get(d["state"], d["state"])
        say(OK if d["state"] == "device" else BAD, f"{d['model'] or d['serial']} ({d['serial']}): {state}")
    ready = [d for d in devs if d["state"] == "device"]
    if not ready:
        return finish()

    dev = AdbDevice(ready[0]["serial"], adb)
    print(f"\n=== 5. Test pe {dev.name} ===")
    try:
        t = time.time()
        img = dev.screenshot()
        ms = (time.time() - t) * 1000
        say(OK, f"Captură de ecran: {img.shape[1]}x{img.shape[0]} în {ms:.0f} ms")
        import cv2
        cv2.imwrite("test_screenshot.png", img)
        say(INFO, "Am salvat captura în test_screenshot.png — deschide-o să verifici.")
        if img.mean() < 8:
            say(INFO, "Captura e neagră: deblochează ecranul telefonului.")
    except DeviceError as e:
        say(BAD, f"Captura a eșuat: {e}")
    try:
        say(OK, f"Aplicația deschisă acum: {dev.foreground_package()}")
    except DeviceError as e:
        say(BAD, f"Nu pot citi aplicația deschisă: {e}")
    try:
        pk = dev.installed_packages()
        say(OK, f"{len(pk)} aplicații instalate de tine (ex: {', '.join(pk[:3])}…)")
    except DeviceError as e:
        say(BAD, str(e))
    try:
        w, h = img.shape[1], img.shape[0]
        dev.swipe(w // 2, h // 2, w // 2, h // 2 + 1, 50)  # atingere inofensivă (practic pe loc)
        say(OK, "Comanda de atingere a fost acceptată.")
    except DeviceError as e:
        msg = str(e)
        if "INJECT_EVENTS" in msg or "SecurityException" in msg:
            say(BAD, "Telefonul blochează atingerile. Pe Xiaomi/Redmi/POCO activează și "
                     "„USB debugging (Security settings)” în Opțiuni dezvoltator.")
        else:
            say(BAD, f"Atingerea a eșuat: {msg}")
    finish()


def finish():
    print("\n" + ("=== Totul e în regulă! Pornește cu:  python main.py ===" if problems == 0
                  else f"=== {problems} problemă(e). Trimite-mi textul de mai sus și le rezolvăm. ===") + "\n")


if __name__ == "__main__":
    main()
