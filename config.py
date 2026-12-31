"""Loads config.yaml into typed settings for Skyride."""

from __future__ import annotations

from dataclasses import dataclass, fields
from pathlib import Path
from typing import Any

import yaml

from voice.live_speaker import GEMINI_VOICE_NAMES

CONFIRM_MODES = ("risky", "all", "never")
TALK_MODES = ("hold", "hands_free")


@dataclass
class AgentConfig:
    live_model: str = "gemini-live-2.5-flash-preview"  # auto-detected or user-chosen Gemini Live model
    auto_fallback: bool = True                         # try next detected Live model on quota/model error
    max_steps: int = 0                                 # 0 = unlimited steps per task (never expires)
    confirm: str = "risky"                             # risky | all | never
    hide_from_capture: bool = True                     # hide Skyride's windows from screenshots
    visual_grid: bool = True                           # live cursor marker + 0-999 precision grid on custom/canvas apps
    screenshot_max_width: int = 1600
    takeover_threshold_px: int = 0                     # > 0: moving your mouse pauses it; 0 = never
    double_esc_seconds: float = 0.6                    # two Esc presses within this = end session
    activation_hotkey: str = "<ctrl>+<alt>+<space>"    # pynput format; hands-free only
    session_idle_minutes: float = 0                    # 0 = never expire a live session on idle
    save_logs: bool = True
    runs_dir: str = "runs"

    def __post_init__(self) -> None:
        if self.confirm not in CONFIRM_MODES:
            raise ValueError(f"agent.confirm must be one of {CONFIRM_MODES}")


@dataclass
class VoiceConfig:
    enabled: bool = True
    speak_replies: bool = True           # play Gemini Live's native spoken voice over speakers
    voice_name: str = "Aoede"            # Gemini Live prebuilt voice (Aoede, Puck, Charon, Kore, Fenrir, Leda, Orus, Zephyr)
    talk: str = "hold"                   # hold = hold hold_keys to talk | hands_free = mic open in a session
    hold_keys: str = "ctrl+alt"
    input_device: str = ""               # microphone name; empty = Windows default
    sample_rate: int = 16000

    def __post_init__(self) -> None:
        if self.talk not in TALK_MODES:
            raise ValueError(f"voice.talk must be one of {TALK_MODES}")
        if self.voice_name not in GEMINI_VOICE_NAMES:
            self.voice_name = GEMINI_VOICE_NAMES[0]


@dataclass
class Config:
    agent: AgentConfig
    voice: VoiceConfig


def _section(cls, raw: dict[str, Any] | None, name: str, path: Path):
    raw = raw or {}
    valid = {f.name for f in fields(cls)}
    unknown = set(raw) - valid
    if unknown:
        raise ValueError(f"Unknown {name} settings in {path}: {sorted(unknown)}")
    return cls(**raw)


def load_config(path: str | Path = "config.yaml") -> Config:
    path = Path(path)
    raw: dict[str, Any] = {}
    if path.exists():
        raw = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    return Config(
        agent=_section(AgentConfig, raw.get("agent"), "agent", path),
        voice=_section(VoiceConfig, raw.get("voice"), "voice", path),
    )
