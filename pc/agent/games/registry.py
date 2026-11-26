"""Registrul de jocuri: fiecare joc are un fișier .yaml în `agent/games/profiles/`.

Ca să adaugi un joc nou, copiezi `_template.yaml`, schimbi numele pachetului
și alegi strategia. AI-ul îl va recunoaște automat când jocul e deschis.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path

import yaml

PROFILES_DIR = Path(__file__).resolve().parent / "profiles"


SYSTEM_HINTS = ("launcher", "systemui", "com.android.settings", "packageinstaller", "permissioncontroller",
                "com.android.vending", "com.google.android.gms", "nexuslauncher", "com.sec.android.app.launcher",
                "com.miui.home", "com.huawei.android.launcher", "com.oppo.launcher")


def is_system_app(package: str) -> bool:
    """Ecranul principal, setările, magazinul etc. — nu sunt jocuri."""
    return any(h in package for h in SYSTEM_HINTS)


@dataclass
class GameProfile:
    id: str
    name: str
    packages: list[str] = field(default_factory=list)
    strategy: str = "auto"
    params: dict = field(default_factory=dict)
    objective: str = ""
    hints: list[str] = field(default_factory=list)
    menu: dict = field(default_factory=dict)
    step_delay_ms: int = 500
    stuck_after_steps: int | None = None   # None = valoarea din config; 0 = dezactivat
    folder: Path = PROFILES_DIR

    @property
    def package(self) -> str | None:
        return self.packages[0] if self.packages else None

    @property
    def menu_folder(self) -> Path | None:
        t = self.menu.get("templates")
        return (self.folder / t) if t else None

    def to_dict(self) -> dict:
        return {"id": self.id, "name": self.name, "packages": self.packages, "strategy": self.strategy,
                "objective": self.objective, "hints": self.hints}


class GameRegistry:
    def __init__(self, folder: Path = PROFILES_DIR):
        self.folder = Path(folder)
        self.reload()

    def reload(self) -> None:
        self.profiles: dict[str, GameProfile] = {}
        for p in sorted(self.folder.glob("*.yaml")):
            if p.name.startswith("_"):
                continue  # șabloane
            raw = yaml.safe_load(p.read_text(encoding="utf-8")) or {}
            raw.setdefault("id", p.stem)
            raw.setdefault("name", p.stem)
            known = GameProfile.__dataclass_fields__.keys()
            prof = GameProfile(**{k: v for k, v in raw.items() if k in known and k != "folder"}, folder=self.folder)
            self.profiles[prof.id] = prof
        if "generic" not in self.profiles:
            self.profiles["generic"] = GameProfile(id="generic", name="Joc necunoscut")

    def get(self, game_id: str) -> GameProfile | None:
        return self.profiles.get(game_id)

    def detect(self, package: str | None) -> GameProfile:
        """Găsește profilul după aplicația deschisă; altfel profil generic."""
        if package and is_system_app(package):
            package = None
        if package:
            for prof in self.profiles.values():
                if package in prof.packages:
                    return prof
        g = self.profiles["generic"]
        if not package:
            return g
        # profil generic „personalizat” pentru jocul necunoscut => memorie separată per joc
        return GameProfile(id=package, name=package, packages=[package], strategy=g.strategy,
                           params=dict(g.params), objective=g.objective, hints=list(g.hints),
                           step_delay_ms=g.step_delay_ms, folder=self.folder)

    def list(self) -> list[dict]:
        return [p.to_dict() for p in self.profiles.values()]
