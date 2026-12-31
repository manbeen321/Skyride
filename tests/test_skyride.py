"""Unit tests for Skyride 2.0:
- Gemini Live spoken voice playback & instant barge-in interruption (LiveSpeaker)
- Auto-detected Gemini Live model discovery & friendly quota/model errors (live_models)
- Universal world skills, persistent user-learned skills & secret blocking (skills_store)
- ZeroDive-ported SessionRecall, painted-shape detector, and duplicate-button neighbor labels
- Live freehand drawing (draw_stroke, draw_shape, hold_mouse), zoom_in, click_by_name, point_at
- Limitless config defaults (max_steps=0, session_idle_minutes=0) & multi-monitor Observation origin
"""

from __future__ import annotations

import time
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import pytest
from PIL import Image

import live_models
import skills_store
from config import load_config
from control.pointer import interpolate_stroke, shape_points
from control.vision import annotate_frame, zoom_jpeg
from desktop.shapes import detect_shapes
from desktop.tools import Toolbox, resolve_home_path
from desktop.uia import Element, annotate_neighbors, find_best_element
from recall_memory import SessionRecall
from schema import Observation
from ui.cursor_ring import CursorRing
from ui.webui import WebUI
from voice.live_speaker import GEMINI_VOICE_NAMES, GEMINI_VOICES, LiveSpeaker


class FakeStream:
    def __init__(self, written: list[bytes]) -> None:
        self.written = written
        self.started = False
        self.closed = False

    def start(self) -> None:
        self.started = True

    def write(self, data: bytes) -> None:
        self.written.append(bytes(data))

    def stop(self) -> None:
        pass

    def close(self) -> None:
        self.closed = True


def test_live_speaker_plays_pcm_and_supports_barge_in():
    written: list[bytes] = []
    spk = LiveSpeaker(enabled=True, stream_factory=lambda sr: FakeStream(written))
    try:
        chunk = b"\x01\x02" * 600
        spk.feed(chunk)
        deadline = time.monotonic() + 2.0
        while not written and time.monotonic() < deadline:
            time.sleep(0.02)
        assert b"".join(written) == chunk
        spk.set_enabled(False)
        before = len(written)
        spk.feed(b"\x03\x04" * 200)
        time.sleep(0.05)
        assert len(written) == before
        spk.clear()
    finally:
        spk.close()
    assert len(GEMINI_VOICES) == 8
    assert {"Aoede", "Puck", "Charon", "Kore", "Fenrir", "Leda", "Orus", "Zephyr"} == set(GEMINI_VOICE_NAMES)


def test_live_models_pagination_filtering_and_error_helpers(monkeypatch):
    pages = [
        {
            "models": [
                {"name": "models/gemini-2.5-pro", "displayName": "Gemini 2.5 Pro",
                 "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-live-2.5-flash-preview", "displayName": "Gemini Live 2.5 Flash Preview",
                 "supportedGenerationMethods": ["bidiGenerateContent"]},
            ],
            "nextPageToken": "page2",
        },
        {
            "models": [
                {"name": "models/gemini-live-1", "displayName": "Gemini Live 1",
                 "supportedGenerationMethods": ["bidiGenerateContent"]},
                {"name": "models/gemini-2.5-flash-native-audio-preview",
                 "displayName": "Gemini 2.5 Flash Native Audio",
                 "supportedGenerationMethods": ["generateContent"]},
            ],
        },
    ]
    calls = []

    class Resp:
        status_code = 200

        def __init__(self, payload):
            self._payload = payload

        def json(self):
            return self._payload

    def fake_get(url, headers=None, params=None, timeout=None):
        calls.append((url, headers, params))
        idx = 1 if params and params.get("pageToken") == "page2" else 0
        return Resp(pages[idx])

    monkeypatch.setattr(live_models.requests, "get", fake_get)
    models = live_models.list_live_models("AIzaTestKey1234567890")
    ids = [m["id"] for m in models]
    assert "gemini-2.5-pro" not in ids
    assert set(ids) == {
        "gemini-live-1",
        "gemini-live-2.5-flash-preview",
        "gemini-2.5-flash-native-audio-preview",
    }
    assert len(calls) == 2

    assert live_models.is_fallback_worthy("1011 (internal error) You exceeded your current quota")
    assert live_models.is_fallback_worthy("1008 model not found")
    assert not live_models.is_fallback_worthy("network timeout")
    assert "quota" in live_models.friendly_error("1011 quota exceeded", "gemini-live-1").lower()


def test_webui_detect_models_returns_clean_dict(monkeypatch):
    monkeypatch.setattr(
        "ui.webui.list_live_models",
        lambda key: [{"id": "gemini-live-1", "display_name": "Gemini Live 1", "description": "Live"}],
    )
    ui = WebUI.__new__(WebUI)
    res = ui.detect_models("AIzaFakeKey")
    assert res == {
        "ok": True,
        "models": [{"id": "gemini-live-1", "display_name": "Gemini Live 1", "description": "Live"}],
        "error": "",
    }


def test_limitless_defaults_and_multimonitor_origin():
    cfg = load_config("config.yaml")
    assert cfg.agent.max_steps == 0
    assert cfg.agent.session_idle_minutes == 0
    assert cfg.agent.visual_grid is True
    assert cfg.agent.screenshot_max_width == 1600

    obs = Observation(Image.new("RGB", (800, 450)), screen_width=1600, screen_height=900,
                      origin_x=1920, origin_y=100)
    assert obs.to_screen(400, 225) == (2720, 550)


def test_world_and_user_learned_skills_with_secret_protection(tmp_path):
    store = tmp_path / "skills.json"
    assert len(skills_store.BUILTIN_SKILLS) >= 8

    # Drawing app automatically recalls built-in drawing skill
    hint = skills_store.format_skills_hint(app_name="mspaint", request="draw a house", path=store)
    assert "Live Drawing" in hint and "draw_stroke" in hint

    # Learn a custom live skill and recall it with priority
    saved = skills_store.learn_skill(
        "My YouTube Workflow",
        "Always switch quality to 1080p using the gear icon.",
        apps="chrome",
        tags="youtube, video",
        path=store,
    )
    assert saved.name == "My YouTube Workflow"
    matched = skills_store.relevant_skills(app_name="chrome", request="youtube video", path=store)
    assert matched[0].name == "My YouTube Workflow"

    # Secret protection blocks storing API keys/passwords in skills
    with pytest.raises(ValueError):
        skills_store.learn_skill("Bad", "My password is 12345", path=store)

    assert skills_store.forget_skill("My YouTube Workflow", path=store) is True
    assert skills_store.forget_skill("My YouTube Workflow", path=store) is False


def test_session_recall_memory():
    mem = SessionRecall()
    mem.add("Invoice #4821 - Chrome", ["Customer: Bilal Khan", "Order ID: ORD-99214", "Total: $420"])
    mem.add("Gmail", ["Reply to Bilal about shipment"])
    hits = mem.find("ORD-99214")
    assert len(hits) == 1 and "ORD-99214" in hits[0][1]


def test_neighbor_disambiguation_and_click_by_name():
    els = [
        Element(1, "text", "Oat Milk", "", (10, 100, 120, 130)),
        Element(2, "button", "Add to cart", "", (140, 100, 240, 130)),
        Element(3, "text", "Green Tea", "", (10, 200, 120, 230)),
        Element(4, "button", "Add to cart", "", (140, 200, 240, 230)),
    ]
    annotate_neighbors(els)
    assert "Oat Milk" in els[1].near
    assert "Green Tea" in els[3].near
    picked = find_best_element(els, "Add to cart", near="Green Tea")
    assert picked is not None and picked.id == 4

    clicked = []
    pg = SimpleNamespace(FailSafeException=RuntimeError, click=lambda x, y: clicked.append((x, y)))
    tb = Toolbox(pg=pg, type_text=lambda s: None)
    tb.elements = {e.id: e for e in els}
    out = tb.run("click_by_name", {"name": "Add to cart", "near": "Green Tea"})
    assert out.ok and "Green Tea" in out.text
    assert clicked == [(190, 215)]


def test_live_drawing_strokes_shapes_zoom_and_painted_shape_detection():
    # Create a canvas image with a bright red square in the center
    arr = np.full((300, 400, 3), 255, dtype=np.uint8)
    arr[100:180, 150:250] = (230, 30, 30)
    obs = Observation(Image.fromarray(arr), screen_width=1600, screen_height=1200)

    # ZeroDive painted shape detector finds the red box near (500, 467)
    shapes = detect_shapes(arr, color="red")
    assert len(shapes) == 1 and shapes[0].color == "red"
    assert 450 <= shapes[0].grid_x <= 550 and 420 <= shapes[0].grid_y <= 520

    # Vision overlay & zoom_in work cleanly
    ann = annotate_frame(obs, cursor_xy=(800, 600), show_grid=True)
    assert ann.size == (400, 300)
    zjpg, bounds = zoom_jpeg(obs, 500, 467, span=240)
    assert len(zjpg) > 500 and bounds[0] < 500 < bounds[2]

    # Live drawing tools draw smooth strokes and geometric shapes without touching OS input
    drawn = []
    zoomed_frames = []
    pg = SimpleNamespace(FailSafeException=RuntimeError)
    tb = Toolbox(
        pg=pg,
        type_text=lambda s: None,
        on_zoom_frame=zoomed_frames.append,
        stroke=lambda pts, smooth=True, speed="fast": (drawn.append((len(pts), smooth, speed)), len(pts))[1],
        hold_mouse=lambda action, x, y, button="left": drawn.append((action, x, y, button)),
    )
    tb.shot = obs

    r1 = tb.run("draw_stroke", {"points": [[100, 100], [300, 200], [500, 150]], "smooth": True})
    assert r1.ok and drawn[0][0] == 3 and drawn[0][1] is True

    r2 = tb.run("draw_shape", {"shape": "star", "x": 500, "y": 500, "width": 200, "height": 200})
    assert r2.ok and "star" in r2.text

    r3 = tb.run("zoom_in", {"x": 500, "y": 467})
    assert r3.ok and len(zoomed_frames) == 1

    r4 = tb.run("find_shapes", {"color": "red"})
    assert r4.ok and "red" in r4.text

    assert len(interpolate_stroke([(0, 0), (50, 50), (100, 0)], smooth=True)) > 10
    assert len(shape_points("heart", 500, 500, 200, 200)) > 20


def test_point_at_and_cursor_ring_pin():
    pinned: list[tuple[int, int]] = []
    pg = SimpleNamespace(FailSafeException=RuntimeError)
    tb = Toolbox(pg=pg, type_text=lambda s: None, on_pin=lambda x, y: pinned.append((x, y)))
    tb.elements = {7: Element(7, "button", "Send", "", (100, 200, 180, 240))}
    out = tb.run("point_at", {"id": 7})
    assert out.ok and "Send" in out.text
    assert pinned == [(140, 220)]

    ring = CursorRing(scale=1.0)
    assert not ring.pinned
    ring.pin(140, 220, duration=1.0)
    assert ring.pinned and ring.wanted


def test_home_sandboxed_file_tools_and_system_info(tmp_path, monkeypatch):
    fake_home = tmp_path / "home"
    fake_home.mkdir()
    outside = tmp_path / "secret.txt"
    outside.write_text("nope", encoding="utf-8")
    monkeypatch.setattr(Path, "home", classmethod(lambda cls: fake_home))

    pg = SimpleNamespace(FailSafeException=RuntimeError)
    tb = Toolbox(pg=pg, type_text=lambda s: None)

    saved = tb.run("save_file", {"path": "Desktop/hello.txt", "content": "Hello Skyride!"})
    assert saved.ok
    assert (fake_home / "Desktop" / "hello.txt").read_text(encoding="utf-8") == "Hello Skyride!"

    listed = tb.run("list_files", {"folder": "Desktop"})
    assert listed.ok and "hello.txt" in listed.text

    found = tb.run("find_files", {"query": "hello"})
    assert found.ok and "hello.txt" in found.text

    read = tb.run("read_file", {"path": "Desktop/hello.txt"})
    assert read.ok and "Hello Skyride!" in read.text

    escaped = tb.run("read_file", {"path": str(outside)})
    assert not escaped.ok and "Access denied" in escaped.text
    with pytest.raises(PermissionError):
        resolve_home_path("../secret.txt")

    info = tb.run("system_info", {})
    assert info.ok and "OS:" in info.text and "Disk:" in info.text
