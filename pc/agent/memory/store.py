"""Memoria AI-ului: ce a învățat despre fiecare joc + istoricul sesiunilor.

- data/agent.db              -> baza SQLite cu toate sesiunile (statistici)
- data/games/<joc>/memory.json -> „caietul” fiecărui joc: lecții învățate,
                                  valorile învățate de strategia Explorer etc.
"""
from __future__ import annotations

import json
import re
import sqlite3
import threading
import time
from pathlib import Path

DATA_DIR = Path(__file__).resolve().parents[2] / "data"


def _safe(name: str) -> str:
    return re.sub(r"[^\w.-]", "_", name)[:80] or "unknown"


class GameMemory:
    """Caietul unui joc. Se salvează pe disc, deci învățarea rămâne între sesiuni."""

    MAX_NOTES = 60

    def __init__(self, game_id: str, data_dir: Path = DATA_DIR):
        self.path = Path(data_dir) / "games" / _safe(game_id) / "memory.json"
        self.lock = threading.Lock()
        self.data: dict = {"notes": [], "strategies": {}}
        if self.path.exists():
            try:
                self.data.update(json.loads(self.path.read_text(encoding="utf-8")))
            except (json.JSONDecodeError, OSError):
                pass  # fișier stricat => pornim de la zero

    # lecții în cuvinte (folosite de AI-ul multimodal)
    def add_note(self, note: str) -> bool:
        note = " ".join(note.split())[:300]
        if not note:
            return False
        with self.lock:
            low = note.lower()
            if any(low == n.lower() for n in self.data["notes"]):
                return False
            self.data["notes"].append(note)
            self.data["notes"] = self.data["notes"][-self.MAX_NOTES:]
        return True

    @property
    def notes(self) -> list[str]:
        return list(self.data["notes"])

    # starea internă a unei strategii (ex: tabelul învățat de Explorer)
    def get_state(self, strategy: str) -> dict:
        return self.data["strategies"].get(strategy, {})

    def set_state(self, strategy: str, state: dict) -> None:
        with self.lock:
            self.data["strategies"][strategy] = state

    def save(self) -> None:
        with self.lock:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".tmp")
            tmp.write_text(json.dumps(self.data, ensure_ascii=False, indent=1), encoding="utf-8")
            tmp.replace(self.path)


class SessionStore:
    def __init__(self, db_path: Path | None = None):
        self.db_path = Path(db_path or DATA_DIR / "agent.db")
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.lock = threading.Lock()
        with self._conn() as c:
            c.execute("""CREATE TABLE IF NOT EXISTS sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                game TEXT, strategy TEXT, started REAL, ended REAL,
                steps INTEGER DEFAULT 0, actions INTEGER DEFAULT 0,
                effective INTEGER DEFAULT 0, best_score INTEGER,
                games_played INTEGER DEFAULT 0, wins INTEGER DEFAULT 0, result TEXT)""")

    def _conn(self):
        return sqlite3.connect(self.db_path, timeout=5)

    def start(self, game: str, strategy: str) -> int:
        with self.lock, self._conn() as c:
            cur = c.execute("INSERT INTO sessions (game, strategy, started) VALUES (?,?,?)",
                            (game, strategy, time.time()))
            return int(cur.lastrowid)

    def update(self, session_id: int, **fields) -> None:
        allowed = {"steps", "actions", "effective", "best_score", "games_played", "wins", "result", "ended"}
        fields = {k: v for k, v in fields.items() if k in allowed}
        if not fields:
            return
        sets = ", ".join(f"{k}=?" for k in fields)
        with self.lock, self._conn() as c:
            c.execute(f"UPDATE sessions SET {sets} WHERE id=?", (*fields.values(), session_id))

    def history(self, game: str | None = None, limit: int = 20) -> list[dict]:
        q = "SELECT * FROM sessions"
        args: tuple = ()
        if game:
            q += " WHERE game=?"
            args = (game,)
        q += " ORDER BY id DESC LIMIT ?"
        with self.lock, self._conn() as c:
            c.row_factory = sqlite3.Row
            return [dict(r) for r in c.execute(q, (*args, limit))]

    def totals(self, game: str) -> dict:
        with self.lock, self._conn() as c:
            r = c.execute("""SELECT COUNT(*), COALESCE(SUM(actions),0), COALESCE(MAX(best_score),0),
                             COALESCE(SUM(games_played),0), COALESCE(SUM(wins),0)
                             FROM sessions WHERE game=?""", (game,)).fetchone()
        return {"sessions": r[0], "actions": r[1], "best_score": r[2], "games_played": r[3], "wins": r[4]}
