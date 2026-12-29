"""User settings, stored as JSON so that they survive restarts."""

from __future__ import annotations

import json
import os
from dataclasses import asdict, dataclass, fields
from pathlib import Path


def app_dir() -> Path:
    base = os.environ.get("LOCALAPPDATA")
    root = Path(base) if base else Path.home() / ".local" / "share"
    return root / "ChromecastScreenShare"


@dataclass
class Settings:
    device: str = ""  # friendly name of the last used TV box; empty means "the only one found"
    host: str = ""  # IP address of the box, for networks where discovery is blocked
    fps: int = 30
    max_height: int = 1080
    bitrate_kbps: int = 8000
    monitor: str = ""  # Windows name of the display to share; empty means the main one
    segment_seconds: float = 0.5  # length of one piece of video
    segment_type: str = "fmp4"  # or "ts", for devices that cannot play fMP4
    audio: bool = True
    mute_pc: bool = True  # silence the PC while the TV plays its sound
    audio_offset_ms: int = 0  # positive values play the sound later

    @classmethod
    def load(cls, path: Path | None = None) -> Settings:
        path = path or app_dir() / "settings.json"
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return cls()
        if not isinstance(raw, dict):
            return cls()
        if "live_delay" in raw:
            # Early 0.2 builds wrote every value, which would pin their old defaults.
            raw.pop("segment_seconds", None)
        known = {f.name: type(f.default) for f in fields(cls)}
        # In a hand-edited file "1" is a fine way to write 1.0.
        raw = {
            k: float(v) if known.get(k) is float and type(v) is int else v for k, v in raw.items()
        }
        # A value of a wrong type falls back to the default for that field.
        return cls(**{k: v for k, v in raw.items() if k in known and type(v) is known[k]})

    def save(self, path: Path | None = None) -> None:
        path = path or app_dir() / "settings.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        # Only what the user changed, so that better defaults in a new version take effect.
        defaults = asdict(Settings())
        changed = {k: v for k, v in asdict(self).items() if v != defaults[k]}
        path.write_text(json.dumps(changed, indent=2, ensure_ascii=False), encoding="utf-8")
