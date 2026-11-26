import time

from fastapi.testclient import TestClient

from agent.config import load_config
from agent.core.agent_loop import AgentController
from agent.web.server import create_app


def test_full_api_flow(tmp_path):
    c = AgentController(load_config(), data_dir=str(tmp_path))
    client = TestClient(create_app(c))
    assert "START AI" in client.get("/").text
    devs = client.get("/api/devices").json()
    assert devs["devices"][0]["serial"] == "demo"
    assert client.post("/api/start", json={}).status_code == 400   # neconectat => eroare clară
    assert client.post("/api/connect", json={"serial": "demo"}).json()["type"] == "demo"
    names = {s["name"] for s in client.get("/api/strategies").json()}
    assert {"explorer", "vlm", "color_target"} <= names
    assert any(p["id"] == "demo_target" for p in client.get("/api/games").json()["profiles"])
    time.sleep(0.5)
    with client.websocket_connect("/ws") as ws:
        got = {}
        for _ in range(10):
            got.update(ws.receive_json())
            if "frame" in got and "data" in got:
                break
        assert got["data"]["device"]["type"] == "demo" and len(got["frame"]) > 1000
    client.post("/api/manual", json={"kind": "tap", "x": 0.21, "y": 0.21})  # iconița jocului
    time.sleep(0.3)
    assert c.device.app == "com.demo.targetgame"
    client.post("/api/autoplay", json={"enabled": True})
    r = client.post("/api/start", json={"game_id": "demo_target"}).json()
    assert r["strategy"] == "color_target"
    time.sleep(4)
    assert client.get("/api/state").json()["data"]["running"] is True
    client.post("/api/stop", json={})
    assert client.get("/api/state").json()["data"]["running"] is False
    c.disconnect()
