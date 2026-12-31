"""Fast painted-shape detector (ported from ZeroDive's shapes.py).

Finds colored circles, boxes, and shapes painted on canvases, custom UIs, and games in a few
milliseconds using pure NumPy — no external scripts or extra model calls.
"""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np

NAMES = ("", "red", "orange", "yellow", "green", "cyan", "blue", "purple", "pink", "brown", "black", "gray")
CODES = {name: n for n, name in enumerate(NAMES) if name} | {
    "grey": NAMES.index("gray"),
    "violet": NAMES.index("purple"),
    "magenta": NAMES.index("pink"),
}
STEP = 3


@dataclass
class PaintedShape:
    color: str
    kind: str                    # circle, box, or shape
    grid_x: int                  # center on 0-999 screen grid
    grid_y: int
    width_px: int
    height_px: int

    @property
    def label(self) -> str:
        return f"{self.color} {self.kind} at ({self.grid_x}, {self.grid_y}) [{self.width_px}x{self.height_px}px]"


def _colours(img: np.ndarray) -> np.ndarray:
    part = img.astype(np.int16)
    r, g, b = part[..., 0], part[..., 1], part[..., 2]
    high = np.maximum(np.maximum(r, g), b)
    low = np.minimum(np.minimum(r, g), b)
    spread = high - low
    safe = np.maximum(spread, 1).astype(np.float32)
    hue = np.where(
        high == r,
        ((g - b) / safe) % 6,
        np.where(high == g, (b - r) / safe + 2, (r - g) / safe + 4),
    ) * 60
    out = np.zeros(high.shape, np.uint8)
    vivid = (spread > 0.35 * high) & (high > 70)
    for name, start, end in (
        ("red", 0, 15), ("orange", 15, 44), ("yellow", 44, 70), ("green", 70, 165),
        ("cyan", 165, 198), ("blue", 198, 255), ("purple", 255, 295), ("pink", 295, 345), ("red", 345, 361),
    ):
        out[vivid & (hue >= start) & (hue < end)] = CODES[name]
    out[(out == CODES["orange"]) & (high < 175)] = CODES["brown"]
    out[(out == CODES["red"]) & (spread < 0.62 * high) & (high > 200)] = CODES["pink"]
    grey = (spread <= 0.15 * np.maximum(high, 1)) | (high <= 45)
    out[grey & (high < 60)] = CODES["black"]
    out[grey & (high >= 100) & (high < 190)] = CODES["gray"]
    return out


def _spots(codes: np.ndarray) -> list[tuple[int, int, int, int, int, int, int, int]]:
    rows, wide = codes.shape
    flat = np.zeros((rows, wide + 1), np.uint8)
    flat[:, :wide] = codes
    line = flat.ravel()
    starts = np.concatenate(([0], np.nonzero(np.diff(line))[0] + 1))
    ends = np.concatenate((starts[1:], [len(line)]))
    kinds = line[starts]
    keep = (kinds > 0) & (ends - starts >= 2)
    starts, ends, kinds = starts[keep], ends[keep], kinds[keep]
    if len(starts) > 20_000:
        return []
    row = starts // (wide + 1)
    left = (starts - row * (wide + 1)).tolist()
    right = (ends - row * (wide + 1)).tolist()
    row_list, kinds_list = row.tolist(), kinds.tolist()
    parent = list(range(len(row_list)))

    def root(n: int) -> int:
        while parent[n] != n:
            parent[n] = parent[parent[n]]
            n = parent[n]
        return n

    above: list[int] = []
    at = 0
    while at < len(row_list):
        y, first = row_list[at], at
        while at < len(row_list) and row_list[at] == y:
            at += 1
        now = range(first, at)
        if above and row_list[above[0]] == y - 1:
            i = 0
            for n in now:
                while i < len(above) and right[above[i]] <= left[n]:
                    i += 1
                k = i
                while k < len(above) and left[above[k]] < right[n]:
                    if kinds_list[above[k]] == kinds_list[n]:
                        parent[root(n)] = root(above[k])
                    k += 1
        above = list(now)

    found: dict[int, list[int]] = {}
    for n in range(len(row_list)):
        size = right[n] - left[n]
        box = found.setdefault(
            root(n),
            [kinds_list[n], left[n], row_list[n], right[n], row_list[n] + 1, 0, 0, 0],
        )
        box[1] = min(box[1], left[n])
        box[3] = max(box[3], right[n])
        box[4] = row_list[n] + 1
        box[5] += size
        box[6] += size * (left[n] + right[n] - 1) // 2
        box[7] += size * row_list[n]
    return [tuple(x) for x in found.values()]


def detect_shapes(img: np.ndarray, color: str = "", limit: int = 35) -> list[PaintedShape]:
    """Detect painted shapes in an RGB numpy array and return 0-999 grid coordinates."""
    if img.ndim != 3 or img.shape[2] < 3:
        return []
    img_h, img_w = img.shape[:2]
    codes = _colours(img[::STEP, ::STEP, :3])
    want = (color or "").strip().lower()
    if want:
        if want not in CODES:
            return []
        codes[codes != CODES[want]] = 0
    high, wide = codes.shape
    out: list[PaintedShape] = []
    for code, l, t, r, b, pixels, xs, ys in _spots(codes):
        w, h = r - l, b - t
        if min(w, h) * STEP < 14 or w > 0.55 * wide or h > 0.55 * high:
            continue
        full = pixels / (w * h)
        if full < 0.45:
            continue
        alike = 0.8 < w / h < 1.25
        kind = "circle" if alike and 0.66 < full < 0.88 else "box" if full >= 0.88 else "shape"
        if kind == "shape":
            cx, cy = xs * STEP / max(pixels, 1), ys * STEP / max(pixels, 1)
        else:
            cx, cy = (l + r) * STEP / 2.0, (t + b) * STEP / 2.0
        gx = min(max(round(cx * 1000 / max(img_w, 1)), 0), 999)
        gy = min(max(round(cy * 1000 / max(img_h, 1)), 0), 999)
        out.append(PaintedShape(NAMES[code], kind, gx, gy, w * STEP, h * STEP))
    out.sort(key=lambda s: (s.grid_y, s.grid_x))
    return out[:limit]
