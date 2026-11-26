"""Pornește AI Mobile Gaming Agent.

    python main.py            -> deschide interfața în browser
    python main.py --port 9000
"""
from __future__ import annotations

import argparse
import threading
import webbrowser

import uvicorn

from agent.config import load_config
from agent.core.agent_loop import AgentController
from agent.web.server import create_app


def main():
    ap = argparse.ArgumentParser(description="AI Mobile Gaming Agent")
    ap.add_argument("--config", default=None, help="calea către config.yaml")
    ap.add_argument("--port", type=int, default=None)
    ap.add_argument("--no-browser", action="store_true")
    args = ap.parse_args()

    cfg = load_config(args.config)
    host = cfg["server"]["host"]
    port = args.port or cfg["server"]["port"]
    controller = AgentController(cfg)
    app = create_app(controller)

    url = f"http://{host}:{port}"
    print(f"\n  AI Mobile Gaming Agent rulează la: {url}\n  (Ctrl+C pentru oprire)\n")
    if cfg["server"].get("open_browser", True) and not args.no_browser:
        threading.Timer(1.2, lambda: webbrowser.open(url)).start()
    try:
        uvicorn.run(app, host=host, port=port, log_level="warning")
    finally:
        controller.disconnect()


if __name__ == "__main__":
    main()
