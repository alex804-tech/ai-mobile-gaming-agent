"""Testează comenzile ADB fără telefon (simulăm programul adb)."""
import subprocess

import cv2
import numpy as np
import pytest

from agent.device import adb_device
from agent.device.adb_device import AdbDevice, list_adb_devices, parse_foreground
from agent.device.base import DeviceError


class FakeRun:
    def __init__(self):
        self.calls = []
        ok, png = cv2.imencode(".png", np.full((20, 10, 3), 128, np.uint8))
        self.png = png.tobytes()

    def __call__(self, cmd, **kw):
        self.calls.append(cmd)
        out = b""
        if cmd[1:3] == ["devices", "-l"]:
            out = (b"List of devices attached\nR58M123 device usb:1 product:a51 model:SM_A515F device:a51\n"
                   b"emulator-5554 unauthorized\n\n")
        elif "screencap" in cmd:
            out = self.png
        elif "getprop" in " ".join(cmd):
            out = b"SM-A515F\n"
        elif "pm list packages" in " ".join(cmd):
            out = b"package:com.kiloo.subwaysurf\npackage:com.supercell.clashroyale\n"
        elif "dumpsys window" in " ".join(cmd):
            out = b"  mCurrentFocus=Window{a1b2 u0 com.kiloo.subwaysurf/com.kiloo.subwaysurf.RRAndroidPluginActivity}\n"
        return subprocess.CompletedProcess(cmd, 0, out, b"")


@pytest.fixture
def fake(monkeypatch):
    f = FakeRun()
    monkeypatch.setattr(adb_device.subprocess, "run", f)
    monkeypatch.setattr(adb_device, "find_adb", lambda *_: "adb")
    return f


def test_list_devices(fake):
    d = list_adb_devices()
    assert d[0] == {"serial": "R58M123", "state": "device", "model": "SM_A515F"}
    assert d[1]["state"] == "unauthorized"


def test_commands(fake):
    dev = AdbDevice()
    assert dev.serial == "R58M123" and dev.name == "SM-A515F"
    dev.tap(100, 200)
    dev.swipe(1, 2, 3, 4, 250)
    dev.long_press(5, 6, 900)
    dev.key("BACK")
    dev.launch_app("com.x.y")
    shell = [" ".join(c[3:]) for c in fake.calls if len(c) > 3 and c[3] == "shell"]
    assert "shell input tap 100 200" in shell
    assert "shell input swipe 1 2 3 4 250" in shell
    assert "shell input swipe 5 6 5 6 900" in shell
    assert "shell input keyevent 4" in shell
    assert any("monkey -p com.x.y" in s for s in shell)


def test_screenshot_and_apps(fake):
    dev = AdbDevice()
    img = dev.screenshot()
    assert img.shape == (20, 10, 3)
    assert dev.foreground_package() == "com.kiloo.subwaysurf"
    assert dev.installed_packages() == ["com.kiloo.subwaysurf", "com.supercell.clashroyale"]


def test_parse_foreground_variants():
    assert parse_foreground("  mResumedActivity: ActivityRecord{4f u0 com.game.a/.Main t12}") == "com.game.a"
    assert parse_foreground("topResumedActivity=ActivityRecord{1 u0 com.b.c/com.b.c.UnityPlayerActivity t3}") == "com.b.c"
    assert parse_foreground("mCurrentFocus=null") is None


def test_error_is_reported(monkeypatch):
    monkeypatch.setattr(adb_device, "find_adb", lambda *_: "adb")
    monkeypatch.setattr(adb_device.subprocess, "run",
                        lambda cmd, **kw: subprocess.CompletedProcess(cmd, 1, b"", b"error: no devices/emulators found"))
    with pytest.raises(DeviceError, match="no devices"):
        list_adb_devices()
