"""Serverul interfeței grafice (se deschide în browser: http://127.0.0.1:8765)."""
from __future__ import annotations

import asyncio
import base64
from pathlib import Path

from fastapi import FastAPI, HTTPException, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from ..brain.strategy_base import STRATEGIES
from ..core.agent_loop import AgentController
from ..device.base import DeviceError

STATIC = Path(__file__).resolve().parent / "static"


class ConnectReq(BaseModel):
    serial: str = "demo"


class StartReq(BaseModel):
    game_id: str | None = None
    strategy: str | None = None
    autoplay: bool | None = None


class ToggleReq(BaseModel):
    enabled: bool


class ManualReq(BaseModel):
    kind: str = "tap"
    x: float = 0
    y: float = 0
    key: str = "BACK"


def create_app(controller: AgentController) -> FastAPI:
    app = FastAPI(title="AI Mobile Gaming Agent")
    app.mount("/static", StaticFiles(directory=STATIC), name="static")
    c = controller

    def guard(fn, *a, **kw):
        try:
            return fn(*a, **kw)
        except (DeviceError, RuntimeError, ValueError) as e:
            raise HTTPException(400, str(e)) from e

    @app.get("/")
    def index():
        return FileResponse(STATIC / "index.html")

    @app.get("/api/devices")
    def devices():
        return c.list_devices()

    @app.post("/api/connect")
    def connect(req: ConnectReq):
        return guard(c.connect, req.serial)

    @app.post("/api/disconnect")
    def disconnect():
        c.disconnect()
        return {"ok": True}

    @app.get("/api/games")
    def games():
        installed = []
        if c.device:
            try:
                installed = c.device.installed_packages()
            except DeviceError:
                pass
        return {"profiles": c.registry.list(), "installed": installed}

    @app.get("/api/strategies")
    def strategies():
        return [{"name": s.name, "title": s.title, "description": s.description, "needs_api_key": s.needs_api_key}
                for s in STRATEGIES.values()]

    @app.post("/api/start")
    def start(req: StartReq):
        return guard(c.start, req.game_id or None, req.strategy or None, req.autoplay)

    @app.post("/api/stop")
    def stop():
        c.stop()
        return {"ok": True}

    @app.post("/api/autoplay")
    def autoplay(req: ToggleReq):
        c.set_autoplay(req.enabled)
        return {"ok": True, "autoplay": c.autoplay}

    @app.post("/api/manual")
    def manual(req: ManualReq):
        guard(c.manual, req.kind, req.x, req.y, req.key)
        return {"ok": True}

    @app.get("/api/history")
    def history(game: str | None = None):
        return c.store.history(game)

    @app.get("/api/state")
    def state():
        return c.hub.snapshot()

    @app.websocket("/ws")
    async def ws(sock: WebSocket):
        """Trimite continuu: imaginea ecranului, gândurile AI-ului, statistici."""
        await sock.accept()
        last_frame = last_data = last_thought = -1
        try:
            while True:
                snap = c.hub.snapshot(max(0, last_thought))
                msg: dict = {}
                if snap["data_seq"] != last_data:
                    msg["data"] = snap["data"]
                    last_data = snap["data_seq"]
                if snap["thoughts"]:
                    msg["thoughts"] = snap["thoughts"][-60:]
                    last_thought = snap["thoughts"][-1]["id"]
                if snap["frame_seq"] != last_frame and c.hub.frame_jpeg:
                    msg["frame"] = base64.b64encode(c.hub.frame_jpeg).decode()
                    msg["frame_size"] = snap["frame_size"]
                    last_frame = snap["frame_seq"]
                if msg:
                    await sock.send_json(msg)
                await asyncio.sleep(0.06)
        except (WebSocketDisconnect, RuntimeError):
            return

    return app
