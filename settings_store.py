"""Saves what you choose in Skyride.

- Choices (Live model, Gemini voice, speak replies, talk keys...) go to settings.json.
- API keys go to .env (local only, ignored by git) and into the running process immediately.

Both files live in the project folder when run from source, or %LOCALAPPDATA%\\Skyride when installed.
"""

from __future__ import annotations

import json
import os
from pathlib import Path

from config import Config
from paths import DATA

SETTINGS_FILE = DATA / "settings.json"
GEMINI_KEY = "GEMINI_API_KEY"
ENV_FILE = DATA / ".env"


def apply_user_settings(cfg: Config, path: Path = SETTINGS_FILE) -> None:
    if not path.exists():
        return
    data = json.loads(path.read_text(encoding="utf-8") or "{}")
    agent = data.get("agent", {})
    for field in ("live_model", "auto_fallback", "confirm", "hide_from_capture", "visual_grid"):
        if field in agent and agent[field] not in (None, ""):
            setattr(cfg.agent, field, agent[field])
    voice = data.get("voice", {})
    for field in ("talk", "hold_keys", "input_device", "speak_replies", "voice_name"):
        if field in voice and voice[field] is not None:
            setattr(cfg.voice, field, voice[field])


def save_user_settings(cfg: Config, path: Path = SETTINGS_FILE) -> None:
    data = {
        "agent": {
            "live_model": cfg.agent.live_model,
            "auto_fallback": cfg.agent.auto_fallback,
            "confirm": cfg.agent.confirm,
            "hide_from_capture": cfg.agent.hide_from_capture,
            "visual_grid": cfg.agent.visual_grid,
        },
        "voice": {
            "talk": cfg.voice.talk,
            "hold_keys": cfg.voice.hold_keys,
            "input_device": cfg.voice.input_device,
            "speak_replies": cfg.voice.speak_replies,
            "voice_name": cfg.voice.voice_name,
        },
    }
    path.write_text(json.dumps(data, indent=2), encoding="utf-8")


def load_keys(path: Path = ENV_FILE) -> None:
    """Load .env into the environment; values in .env win over empty system ones."""
    from dotenv import dotenv_values

    if path.exists():
        for k, v in dotenv_values(path).items():
            if v:
                os.environ[k] = v


def get_key(name: str) -> str:
    return os.environ.get(name, "").strip()


def save_keys(keys: dict[str, str], path: Path = ENV_FILE) -> None:
    from dotenv import set_key, unset_key

    path.touch(exist_ok=True)
    for name, value in keys.items():
        value = value.strip()
        if value:
            set_key(str(path), name, value, quote_mode="never")
            os.environ[name] = value
        else:
            unset_key(str(path), name, quote_mode="never")
            os.environ.pop(name, None)
