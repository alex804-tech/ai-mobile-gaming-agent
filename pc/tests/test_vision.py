import time

import cv2

from agent.device.fake_device import DEMO_PACKAGE, FakeDevice
from agent.games.registry import GameRegistry
from agent.vision.screen import dhash, find_color_blobs, find_ui_candidates, frame_diff, hamming
from agent.vision.templates import TemplateLibrary


def _menu():
    d = FakeDevice(seed=3)
    d.launch_app(DEMO_PACKAGE)
    return d, d.screenshot()


def test_diff_and_hash():
    d, menu = _menu()
    assert frame_diff(menu, menu) == 0
    d.tap(360, 820)  # PLAY
    game = d.screenshot()
    assert frame_diff(menu, game) > 0.01
    assert hamming(dhash(menu), dhash(menu.copy())) == 0
    assert hamming(dhash(menu), dhash(game)) > 6


def test_color_blobs_find_targets():
    d = FakeDevice(seed=5)
    d.launch_app(DEMO_PACKAGE)
    d.tap(360, 820)
    deadline = time.time() + 5
    while time.time() < deadline:
        frame = d.screenshot()
        goods = [o for o in d.objects if o["kind"] == "good"]
        if goods:
            break
        time.sleep(0.1)
    prof = GameRegistry().get("demo_target")
    blobs = find_color_blobs(frame, prof.params["target"], 1500, 0.16)
    assert blobs, "ar trebui să găsească cel puțin un cerc verde"
    o = goods[0]
    assert any(abs(b["x"] - o["x"]) < 10 and abs(b["y"] - o["y"]) < 10 for b in blobs)


def test_ui_candidates_find_play_button():
    _, menu = _menu()
    c = find_ui_candidates(menu)
    assert any(210 <= x["x"] <= 510 and 760 <= x["y"] <= 880 for x in c)


def test_template_multiscale():
    prof = GameRegistry().get("demo_target")
    lib = TemplateLibrary(prof.menu_folder)
    assert len(lib) == 3
    _, menu = _menu()
    big = cv2.resize(menu, (1080, 1920))  # alt telefon, altă rezoluție
    m = lib.find(big)
    assert m and m.name == "play"
    assert abs(m.x - 540) < 30 and abs(m.y - 1230) < 30
