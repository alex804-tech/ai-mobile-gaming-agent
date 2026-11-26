"""Strategia VLM — un model AI multimodal (Claude) „privește” ecranul și decide.

Asta e partea care face AI-ul GENERAL: înțelege meniuri, texte, reguli și
jocuri pe care nu le-a mai văzut, fără să fie programat special pentru ele.

 - Trimite captura de ecran + istoricul ultimelor acțiuni + lecțiile învățate.
 - Primește înapoi: ce se întâmplă în joc, raționamentul, 1-3 acțiuni.
 - Când descoperă o regulă nouă a jocului, o scrie în memoria jocului
   („lesson”) și o va folosi în toate sesiunile viitoare => învață din experiență.

Necesită o cheie API Anthropic (variabila ANTHROPIC_API_KEY sau config.yaml).
Viteză: ~1-3 secunde pe decizie => potrivită pentru jocuri de strategie,
puzzle, cărți, idle, RPG pe ture, meniuri. Nu pentru reflexe rapide.
"""
from __future__ import annotations

import base64
import json
import os
import re
from collections import deque

from ...vision.screen import to_jpeg
from ..actions import Action, Decision
from ..strategy_base import Observation, Strategy, register_strategy

SYSTEM_PROMPT = """You are an autonomous agent playing a mobile game on an Android phone.
Each turn you get a screenshot of the phone. Coordinates are NORMALIZED:
x from 0 (left edge) to 1000 (right edge), y from 0 (top edge) to 1000 (bottom edge).

Your job: understand the game, make progress toward the objective, learn its mechanics,
and avoid repeating actions that did not work (see the history: "screen unchanged" usually
means the tap missed or did nothing).

Hard rules:
- NEVER buy anything, never tap price buttons, "Buy", "Purchase", "Install", "Subscribe",
  or anything that spends real money. Never grant permissions or log in.
- Close ads and pop-ups with their X / Close / Skip button, or use the BACK key.
- Prefer free rewards, "Play", "Continue", "Next", "Retry" when they help progress.

Reply with ONLY one JSON object, no other text:
{
  "game_state": "what is on screen now (short)",
  "thinking": "your reasoning, 1-3 sentences",
  "strategy": "your current overall plan for this game (short)",
  "actions": [ 1 to 3 actions, executed in order ],
  "lesson": "a NEW general rule you just learned about this game, or empty string",
  "confidence": 0.0-1.0
}
Action formats:
 {"type":"tap","x":500,"y":800}
 {"type":"swipe","x":500,"y":700,"x2":500,"y2":300,"duration_ms":250}
 {"type":"long_press","x":500,"y":500,"duration_ms":1000}
 {"type":"key","key":"BACK"}
 {"type":"wait","duration_ms":1000}
Write game_state, thinking, strategy and lesson in ROMANIAN."""


def parse_vlm_reply(text: str, width: int, height: int) -> tuple[dict, list[Action]]:
    """Transformă răspunsul modelului în acțiuni reale (pixeli). Tolerant la greșeli."""
    m = re.search(r"\{.*\}", text, re.S)
    if not m:
        raise ValueError("Răspunsul AI nu conține JSON")
    data = json.loads(m.group(0))

    def px(v, size):
        return int(max(0, min(1000, float(v))) * (size - 1) / 1000)

    actions: list[Action] = []
    for a in (data.get("actions") or [])[:3]:
        t = a.get("type")
        try:
            if t == "tap":
                actions.append(Action.tap(px(a["x"], width), px(a["y"], height)))
            elif t == "swipe":
                actions.append(Action.swipe(px(a["x"], width), px(a["y"], height),
                                            px(a["x2"], width), px(a["y2"], height),
                                            int(a.get("duration_ms", 300))))
            elif t == "long_press":
                actions.append(Action.long_press(px(a["x"], width), px(a["y"], height),
                                                 int(a.get("duration_ms", 800))))
            elif t == "key" and str(a.get("key", "")).upper() in ("BACK", "ENTER", "HOME"):
                actions.append(Action.press(str(a["key"]).upper()))
            elif t == "wait":
                actions.append(Action.wait(min(5000, int(a.get("duration_ms", 1000)))))
        except (KeyError, TypeError, ValueError):
            continue
    if not actions:
        actions = [Action.wait(500)]
    return data, actions


@register_strategy
class VLMStrategy(Strategy):
    name = "vlm"
    title = "VLM (Claude vede ecranul)"
    description = ("Un model AI multimodal privește ecranul, înțelege jocul, decide și își notează "
                   "lecțiile învățate. Merge pe aproape orice joc lent / pe ture. Necesită cheie API.")
    needs_api_key = True

    def __init__(self, *a, client=None, **kw):
        super().__init__(*a, **kw)
        cfg = self.config.get("vlm", {})
        self.model = self.params.get("model") or cfg.get("model", "claude-haiku-5-5")
        self.max_side = int(cfg.get("image_max_side", 1024))
        self.history: deque[str] = deque(maxlen=8)
        self.current_plan = ""
        self._last_desc = ""
        if client is not None:
            self.client = client
        else:
            key = os.environ.get("ANTHROPIC_API_KEY") or cfg.get("api_key")
            if not key:
                raise RuntimeError("Strategia VLM are nevoie de o cheie API Anthropic "
                                   "(ANTHROPIC_API_KEY sau vlm.api_key în config.yaml).")
            import anthropic  # importat doar când e nevoie
            self.client = anthropic.Anthropic(api_key=key)

    def _user_text(self) -> str:
        parts = [f"Game: {self.ctx.game_name}"]
        if self.ctx.objective:
            parts.append(f"Objective: {self.ctx.objective}")
        if self.ctx.hints:
            parts.append("Known hints:\n- " + "\n- ".join(self.ctx.hints))
        notes = self.memory.notes[-20:]
        if notes:
            parts.append("Lessons you learned in previous sessions:\n- " + "\n- ".join(notes))
        if self.current_plan:
            parts.append(f"Your current plan: {self.current_plan}")
        if self.history:
            parts.append("Recent history (oldest first):\n- " + "\n- ".join(self.history))
        parts.append("Decide the next actions.")
        return "\n\n".join(parts)

    def decide(self, obs: Observation) -> Decision:
        img_b64 = base64.b64encode(to_jpeg(obs.frame, self.max_side, 80)).decode()
        resp = self.client.messages.create(
            model=self.model,
            max_tokens=700,
            system=SYSTEM_PROMPT,
            messages=[{"role": "user", "content": [
                {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": img_b64}},
                {"type": "text", "text": self._user_text()},
            ]}],
        )
        text = "".join(getattr(b, "text", "") for b in resp.content)
        try:
            data, actions = parse_vlm_reply(text, obs.width, obs.height)
        except (ValueError, json.JSONDecodeError):
            return Decision([Action.wait(500)], reasoning="Răspuns AI invalid, reîncerc.",
                            source=self.name, confidence=0.1)
        if data.get("strategy"):
            self.current_plan = str(data["strategy"])[:300]
        lesson = str(data.get("lesson") or "").strip()
        if lesson and self.memory.add_note(lesson):
            self.memory.save()
        self._last_desc = "; ".join(a.describe() for a in actions)
        return Decision(actions=actions, reasoning=str(data.get("thinking", ""))[:600],
                        source=self.name, confidence=float(data.get("confidence", 0.5) or 0.5),
                        game_state=str(data.get("game_state", ""))[:200],
                        extra={"strategy": self.current_plan, "lesson": lesson})

    def feedback(self, obs, decision, new_obs, reward):
        result = "screen changed" if reward > 0 else ("went worse" if reward < 0 else "screen unchanged")
        self.history.append(f"{self._last_desc} -> {result}")

    def summary(self):
        s = super().summary()
        s["plan"] = self.current_plan
        s["model"] = self.model
        return s
