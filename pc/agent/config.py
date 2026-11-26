"""Citește setările din config.yaml (cu valori implicite sigure)."""
from __future__ import annotations

import copy
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]

DEFAULTS = {
    "adb_path": "",                 # gol = caută automat
    "server": {"host": "127.0.0.1", "port": 8765, "open_browser": True},
    "stream": {"fps": 8, "max_side": 720, "quality": 70},
    "agent": {
        "change_threshold": 0.004,  # ce parte din ecran trebuie să se schimbe ca acțiunea să „conteze”
        "stuck_after_steps": 12,    # pași fără schimbare => „m-am blocat”
        "stop_on_objective": False, # oprește AI-ul când atinge obiectivul (în afara AUTO PLAY)
    },
    "vlm": {"api_key": "", "model": "claude-haiku-5-5", "image_max_side": 1024},
}


def _merge(base: dict, extra: dict) -> dict:
    out = copy.deepcopy(base)
    for k, v in (extra or {}).items():
        if isinstance(v, dict) and isinstance(out.get(k), dict):
            out[k] = _merge(out[k], v)
        else:
            out[k] = v
    return out


def load_config(path: str | Path | None = None) -> dict:
    p = Path(path) if path else ROOT / "config.yaml"
    raw = {}
    if p.exists():
        raw = yaml.safe_load(p.read_text(encoding="utf-8")) or {}
    return _merge(DEFAULTS, raw)
