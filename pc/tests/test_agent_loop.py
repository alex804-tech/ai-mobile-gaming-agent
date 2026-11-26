"""Test complet: AI-ul joacă singur pe telefonul simulat."""
import time

from agent.config import load_config
from agent.core.agent_loop import AgentController


def _controller(tmp_path):
    c = AgentController(load_config(), data_dir=str(tmp_path))
    c.connect("demo")
    time.sleep(0.3)
    return c


def test_autoplay_opens_game_and_scores(tmp_path):
    c = _controller(tmp_path)
    assert c.grabber.package == "com.android.launcher"
    c.set_autoplay(True)
    c.start(game_id="demo_target")
    time.sleep(12)
    st = c.device.debug_state()
    c.stop()
    assert c.device.app == "com.demo.targetgame"     # a deschis singur jocul
    assert st["score"] >= 5 or st["level"] > 1          # a jucat și a făcut puncte
    stats = c.hub.snapshot()["data"]["stats"]
    assert stats["actions"] > 5
    assert c.store.history("demo_target")[0]["actions"] > 5
    c.disconnect()


def test_watchdog_returns_to_game(tmp_path):
    c = _controller(tmp_path)
    c.set_autoplay(True)
    c.start(game_id="demo_target")
    time.sleep(3)
    c.device.open_ad()                               # apare o reclamă peste joc
    assert c.device.app == "com.ads.fullscreen"
    time.sleep(8)
    app = c.device.app
    c.stop()
    assert app == "com.demo.targetgame"
    thoughts = " ".join(t["text"] for t in c.hub.snapshot()["thoughts"])
    assert "reclamă" in thoughts
    c.disconnect()


def test_detection_and_auto_strategy(tmp_path, monkeypatch):
    monkeypatch.delenv("ANTHROPIC_API_KEY", raising=False)
    c = _controller(tmp_path)
    assert c.resolve_strategy("auto") == "explorer"
    c.device.launch_app("com.demo.targetgame")
    time.sleep(2.5)
    det = c.hub.snapshot()["data"]["detection"]
    assert det["game_id"] == "demo_target" and det["known_profile"]
    c.disconnect()
