import json
from types import SimpleNamespace

from agent.brain import strategies  # noqa: F401
from agent.brain.strategy_base import STRATEGIES, GameContext, Observation
from agent.brain.strategies.vlm import parse_vlm_reply
from agent.device.fake_device import DEMO_PACKAGE, FakeDevice
from agent.memory.store import GameMemory


def _obs():
    d = FakeDevice(seed=1)
    d.launch_app(DEMO_PACKAGE)
    f = d.screenshot()
    return Observation(f, 0, DEMO_PACKAGE)


def test_parse_vlm_reply_scales_and_filters():
    txt = 'bla {"game_state":"meniu","thinking":"apăs PLAY","actions":[{"type":"tap","x":500,"y":640},' \
          '{"type":"key","key":"POWER"},{"type":"swipe","x":0,"y":1000,"x2":1000,"y2":0}],"lesson":""} bla'
    data, acts = parse_vlm_reply(txt, 720, 1280)
    assert data["game_state"] == "meniu"
    assert [a.type for a in acts] == ["tap", "swipe"]          # POWER e refuzat
    assert (acts[0].x, acts[0].y) == (359, 818)


class FakeClient:
    def __init__(self, reply):
        self.reply = reply
        self.sent = None
        self.messages = SimpleNamespace(create=self.create)

    def create(self, **kw):
        self.sent = kw
        return SimpleNamespace(content=[SimpleNamespace(text=json.dumps(self.reply))])


def test_vlm_strategy_learns_lessons(tmp_path):
    mem = GameMemory("g", tmp_path)
    reply = {"game_state": "meniu principal", "thinking": "Butonul PLAY e verde, îl apăs.",
             "strategy": "Pornesc jocul", "actions": [{"type": "tap", "x": 500, "y": 640}],
             "lesson": "Butonul verde PLAY pornește partida.", "confidence": 0.9}
    client = FakeClient(reply)
    s = STRATEGIES["vlm"](GameContext("g", "Joc", None, "Câștigă"), mem, {}, {"vlm": {}}, client=client)
    d = s.decide(_obs())
    assert d.actions[0].type == "tap" and d.confidence == 0.9
    assert mem.notes == ["Butonul verde PLAY pornește partida."]
    # lecția e salvată pe disc și trimisă data viitoare
    s.feedback(None, d, None, 1.0)
    s.decide(_obs())
    text = client.sent["messages"][0]["content"][1]["text"]
    assert "Butonul verde PLAY" in text and "screen changed" in text
    assert GameMemory("g", tmp_path).notes == mem.notes


def test_explorer_learns_and_persists(tmp_path):
    mem = GameMemory("g", tmp_path)
    ctx = GameContext("g", "Joc", None)
    s = STRATEGIES["explorer"](ctx, mem, {}, {})
    obs = _obs()
    for _ in range(10):
        d = s.decide(obs)
        s.feedback(obs, d, obs, 1.0 if d.actions[0].type == "tap" and 760 <= d.actions[0].y <= 880 else 0.0)
    s.stop()
    s2 = STRATEGIES["explorer"](ctx, GameMemory("g", tmp_path), {}, {})
    assert len(s2.screens) == 1 and sum(c[0] for c in s2.screens[0]["cells"].values()) == 10


def test_color_target_waits_when_nothing():
    s = STRATEGIES["color_target"](GameContext("g", "Joc", None), GameMemory("x", "/tmp/_t"),
                                   {"target": [[[90, 250, 250], [91, 255, 255]]]}, {})
    d = s.decide(_obs())
    assert d.actions[0].type == "wait"
