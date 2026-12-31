"""Real Windows SendInput mouse driver: ultra-fast dragging, smooth freehand drawing strokes,
geometric shape drawing, and mouse-button hold/release.

Using SendInput (instead of pyautogui SetCursorPos) works in Paint, Excalidraw, Figma, Photoshop,
Blender, web canvases, and games that require genuine hardware-style pointer motion.
"""

from __future__ import annotations

import ctypes
import ctypes.wintypes as wt
import math
import time
from typing import Iterable

MOVE, LEFT_DOWN, LEFT_UP, RIGHT_DOWN, RIGHT_UP, VIRTUAL_DESK, ABSOLUTE = (
    0x1, 0x2, 0x4, 0x8, 0x10, 0x4000, 0x8000
)
NUDGE = 6


class _Mouse(ctypes.Structure):
    _fields_ = [("dx", wt.LONG), ("dy", wt.LONG), ("data", wt.DWORD), ("flags", wt.DWORD),
                ("time", wt.DWORD), ("extra", ctypes.c_size_t)]


class _Input(ctypes.Structure):
    _fields_ = [("type", wt.DWORD), ("mouse", _Mouse)]


def absolute(x: int, y: int, desk: tuple[int, int, int, int]) -> tuple[int, int]:
    """Screen pixel -> SendInput's 0-65535 range over the whole desktop (left, top, width, height)."""
    left, top, w, h = desk
    return ((x - left) * 65536 + 32768) // w, ((y - top) * 65536 + 32768) // h


def _send(flags: int, x: int = 0, y: int = 0) -> None:
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    if flags & MOVE:
        desk = tuple(user32.GetSystemMetrics(n) for n in (76, 77, 78, 79))
        x, y = absolute(x, y, desk)
        flags |= ABSOLUTE | VIRTUAL_DESK
    event = _Input(0, _Mouse(x, y, 0, flags, 0, 0))
    if user32.SendInput(1, ctypes.byref(event), ctypes.sizeof(_Input)) != 1:
        raise OSError("Windows blocked the mouse input (the app may be running as administrator).")


def path(x1: int, y1: int, x2: int, y2: int, steps: int) -> list[tuple[int, int]]:
    """Points along the way: a small nudge first, then evenly to the end."""
    far = max(abs(x2 - x1), abs(y2 - y1), 1)
    k = min(1.0, NUDGE / far)
    points = [(round(x1 + (x2 - x1) * k), round(y1 + (y2 - y1) * k))]
    points += [(round(x1 + (x2 - x1) * i / steps), round(y1 + (y2 - y1) * i / steps))
               for i in range(1, steps + 1) if i / steps > k]
    return points if points[-1] == (x2, y2) else points + [(x2, y2)]


def drag(x1: int, y1: int, x2: int, y2: int, seconds: float = 0.22, pause: float = 0.05,
         steps: int = 24) -> None:
    """Fast, reliable mouse drag using SendInput."""
    _send(MOVE, x1, y1)
    time.sleep(pause / 2)
    _send(LEFT_DOWN)
    try:
        time.sleep(pause)
        for x, y in path(x1, y1, x2, y2, steps):
            _send(MOVE, x, y)
            time.sleep(seconds / steps)
        time.sleep(pause / 2)
        _send(MOVE, x2, y2)
    finally:
        _send(LEFT_UP)


def interpolate_stroke(points: Iterable[tuple[int, int]], smooth: bool = True,
                       spacing_px: float = 4.0) -> list[tuple[int, int]]:
    """Convert control waypoints into a dense, silky-smooth pixel path for live drawing."""
    pts = [(int(x), int(y)) for x, y in points]
    if len(pts) < 2:
        return pts

    if smooth and len(pts) >= 3:
        # Catmull-Rom spline interpolation for natural hand-drawn curves
        dense: list[tuple[int, int]] = []
        padded = [pts[0]] + pts + [pts[-1]]
        for i in range(1, len(padded) - 2):
            p0, p1, p2, p3 = padded[i - 1], padded[i], padded[i + 1], padded[i + 2]
            dist = math.hypot(p2[0] - p1[0], p2[1] - p1[1])
            segs = max(2, int(dist / max(spacing_px, 1.5)))
            for s in range(segs):
                t = s / segs
                t2, t3 = t * t, t * t * t
                x = 0.5 * ((2 * p1[0]) + (-p0[0] + p2[0]) * t
                           + (2 * p0[0] - 5 * p1[0] + 4 * p2[0] - p3[0]) * t2
                           + (-p0[0] + 3 * p1[0] - 3 * p2[0] + p3[0]) * t3)
                y = 0.5 * ((2 * p1[1]) + (-p0[1] + p2[1]) * t
                           + (2 * p0[1] - 5 * p1[1] + 4 * p2[1] - p3[1]) * t2
                           + (-p0[1] + 3 * p1[1] - 3 * p2[1] + p3[1]) * t3)
                pt = (round(x), round(y))
                if not dense or pt != dense[-1]:
                    dense.append(pt)
        if dense[-1] != pts[-1]:
            dense.append(pts[-1])
        return dense

    dense = [pts[0]]
    for (x1, y1), (x2, y2) in zip(pts, pts[1:]):
        dist = math.hypot(x2 - x1, y2 - y1)
        segs = max(1, int(dist / max(spacing_px, 1.5)))
        for s in range(1, segs + 1):
            pt = (round(x1 + (x2 - x1) * s / segs), round(y1 + (y2 - y1) * s / segs))
            if pt != dense[-1]:
                dense.append(pt)
    return dense


def stroke(points: Iterable[tuple[int, int]], smooth: bool = True, speed: str = "fast",
           button: str = "left") -> int:
    """Draw a continuous live stroke through screen-pixel points. Returns number of samples drawn."""
    dense = interpolate_stroke(points, smooth=smooth)
    if not dense:
        return 0
    down_flag = RIGHT_DOWN if button == "right" else LEFT_DOWN
    up_flag = RIGHT_UP if button == "right" else LEFT_UP
    delay = {"fast": 0.0025, "normal": 0.005, "slow": 0.01}.get(speed, 0.003)

    x0, y0 = dense[0]
    _send(MOVE, x0, y0)
    time.sleep(0.025)
    _send(down_flag)
    try:
        time.sleep(0.02)
        for x, y in dense[1:]:
            _send(MOVE, x, y)
            if delay > 0:
                time.sleep(delay)
        time.sleep(0.015)
    finally:
        _send(up_flag)
    return len(dense)


def shape_points(shape: str, cx: float, cy: float, width: float, height: float,
                 rotation_deg: float = 0.0, sides: int = 5) -> list[tuple[float, float]]:
    """Generate normalized 0-999 coordinates for a clean geometric or artistic shape."""
    kind = (shape or "circle").strip().lower()
    rx, ry = max(width / 2.0, 2.0), max(height / 2.0, 2.0)
    rot = math.radians(rotation_deg)
    cr, sr = math.cos(rot), math.sin(rot)

    def place(dx: float, dy: float) -> tuple[float, float]:
        return cx + dx * cr - dy * sr, cy + dx * sr + dy * cr

    if kind in ("circle", "ellipse", "oval"):
        n = 48
        return [place(rx * math.cos(2 * math.pi * i / n), ry * math.sin(2 * math.pi * i / n))
                for i in range(n + 1)]
    if kind in ("rectangle", "rect", "box", "square"):
        corners = [(-rx, -ry), (rx, -ry), (rx, ry), (-rx, ry), (-rx, -ry)]
        return [place(dx, dy) for dx, dy in corners]
    if kind == "triangle":
        corners = [(0, -ry), (rx, ry), (-rx, ry), (0, -ry)]
        return [place(dx, dy) for dx, dy in corners]
    if kind == "diamond":
        corners = [(0, -ry), (rx, 0), (0, ry), (-rx, 0), (0, -ry)]
        return [place(dx, dy) for dx, dy in corners]
    if kind == "star":
        n = max(3, min(int(sides or 5), 12))
        pts = []
        for i in range(2 * n + 1):
            ang = -math.pi / 2 + i * math.pi / n
            scale = 1.0 if i % 2 == 0 else 0.42
            pts.append(place(rx * scale * math.cos(ang), ry * scale * math.sin(ang)))
        return pts
    if kind == "heart":
        n = 48
        pts = []
        for i in range(n + 1):
            t = 2 * math.pi * i / n
            hx = 16 * (math.sin(t) ** 3)
            hy = -(13 * math.cos(t) - 5 * math.cos(2 * t) - 2 * math.cos(3 * t) - math.cos(4 * t))
            pts.append(place(hx / 16.0 * rx, hy / 15.0 * ry))
        return pts
    if kind == "spiral":
        n = 60
        turns = 3.0
        pts = []
        for i in range(n + 1):
            f = i / n
            ang = turns * 2 * math.pi * f
            pts.append(place(rx * f * math.cos(ang), ry * f * math.sin(ang)))
        return pts
    if kind == "arrow":
        corners = [(-rx, 0), (rx, 0), (rx * 0.45, -ry * 0.65), (rx, 0), (rx * 0.45, ry * 0.65)]
        return [place(dx, dy) for dx, dy in corners]
    if kind == "polygon":
        n = max(3, min(int(sides or 6), 16))
        return [place(rx * math.cos(-math.pi / 2 + 2 * math.pi * i / n),
                      ry * math.sin(-math.pi / 2 + 2 * math.pi * i / n))
                for i in range(n + 1)]
    # line
    return [place(-rx, 0), place(rx, 0)]


def hold_mouse(action: str, x: int | None = None, y: int | None = None, button: str = "left") -> None:
    """Press-and-hold or release a mouse button at an optional screen pixel."""
    if x is not None and y is not None:
        _send(MOVE, int(x), int(y))
        time.sleep(0.015)
    act = (action or "down").strip().lower()
    if button == "right":
        _send(RIGHT_DOWN if act == "down" else RIGHT_UP)
    else:
        _send(LEFT_DOWN if act == "down" else LEFT_UP)
