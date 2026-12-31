"""Precision visual aids rendered onto screenshots sent to Gemini Live:
- Live pointer crosshair so Gemini Live always sees the exact real cursor position.
- Subtle 0-999 coordinate ruler + faint grid ticks on canvas/custom apps for exact click_at and draw_stroke.
- High-magnification zoom_frame() crop with preserved 0-999 screen coordinates for hitting tiny icons/links.
"""

from __future__ import annotations

import io
from PIL import Image, ImageDraw

from schema import Observation


def annotate_frame(obs: Observation, cursor_xy: tuple[int, int] | None = None,
                   show_grid: bool = False) -> Image.Image:
    """Return a lightly annotated copy of obs.image for razor-sharp visual grounding."""
    im = obs.image.convert("RGB").copy()
    draw = ImageDraw.Draw(im)
    w, h = im.size

    if show_grid:
        # Subtle 100-unit 0-999 coordinate ruler along edges + light guide ticks
        for step in range(100, 1000, 100):
            x = round(step * w / 1000)
            y = round(step * h / 1000)
            # Faint thin dashed-feel edge ticks & subtle cross dots at intersections
            draw.line([(x, 0), (x, 14)], fill=(0, 210, 255), width=1)
            draw.line([(x, h - 14), (x, h)], fill=(0, 210, 255), width=1)
            draw.line([(0, y), (14, y)], fill=(0, 210, 255), width=1)
            draw.line([(w - 14, y), (w, y)], fill=(0, 210, 255), width=1)
            # Compact dark pill behind coordinate labels so they stay legible on any background
            lbl = str(step)
            draw.rectangle([x - 12, 2, x + 12, 14], fill=(12, 16, 24))
            draw.text((x - 10, 2), lbl, fill=(110, 225, 255))
            draw.rectangle([2, y - 6, 26, y + 6], fill=(12, 16, 24))
            draw.text((4, y - 6), lbl, fill=(110, 225, 255))
        # Tiny subtle intersection dots every 200 units across the canvas
        for gx in range(200, 1000, 200):
            for gy in range(200, 1000, 200):
                px, py = round(gx * w / 1000), round(gy * h / 1000)
                draw.rectangle([px - 1, py - 1, px + 1, py + 1], fill=(0, 200, 255))

    if cursor_xy is not None:
        sx, sy = cursor_xy
        rel_x = sx - obs.origin_x
        rel_y = sy - obs.origin_y
        if 0 <= rel_x < obs.screen_width and 0 <= rel_y < obs.screen_height:
            px = round(rel_x * w / max(obs.screen_width, 1))
            py = round(rel_y * h / max(obs.screen_height, 1))
            r = 8
            draw.ellipse([px - r, py - r, px + r, py + r], outline=(255, 64, 96), width=2)
            draw.line([(px - 13, py), (px - 4, py)], fill=(255, 64, 96), width=2)
            draw.line([(px + 4, py), (px + 13, py)], fill=(255, 64, 96), width=2)
            draw.line([(px, py - 13), (px, py - 4)], fill=(255, 64, 96), width=2)
            draw.line([(px, py + 4), (px, py + 13)], fill=(255, 64, 96), width=2)

    return im


def frame_jpeg(obs: Observation, cursor_xy: tuple[int, int] | None = None,
               show_grid: bool = False, quality: int = 80) -> bytes:
    """Encode an optionally annotated screenshot to JPEG."""
    im = annotate_frame(obs, cursor_xy=cursor_xy, show_grid=show_grid) if (cursor_xy or show_grid) else obs.image.convert("RGB")
    buf = io.BytesIO()
    im.save(buf, format="JPEG", quality=quality)
    return buf.getvalue()


def zoom_jpeg(obs: Observation, grid_x: int, grid_y: int, span: int = 240,
              quality: int = 88) -> tuple[bytes, tuple[int, int, int, int]]:
    """Crop a magnified view around (grid_x, grid_y) on the 0-999 grid with exact 0-999 tick labels.

    Returns (jpeg_bytes, (left_grid, top_grid, right_grid, bottom_grid)).
    """
    half = max(60, min(int(span), 500)) // 2
    gx = min(max(int(grid_x), 0), 999)
    gy = min(max(int(grid_y), 0), 999)
    gl = max(0, gx - half)
    gt = max(0, gy - half)
    gr = min(1000, gl + 2 * half)
    gb = min(1000, gt + 2 * half)
    gl = max(0, gr - 2 * half)
    gt = max(0, gb - 2 * half)

    w, h = obs.image.size
    x1, y1 = round(gl * w / 1000), round(gt * h / 1000)
    x2, y2 = max(x1 + 8, round(gr * w / 1000)), max(y1 + 8, round(gb * h / 1000))
    crop = obs.image.convert("RGB").crop((x1, y1, x2, y2))

    # Upscale nicely so small text/icons are crystal clear
    target_w = 1000
    target_h = max(200, round(crop.height * target_w / max(crop.width, 1)))
    zoomed = crop.resize((target_w, target_h), Image.LANCZOS)
    draw = ImageDraw.Draw(zoomed)

    # Draw 5x5 precision 0-999 coordinate grid showing the REAL full-screen 0-999 numbers
    for i in range(1, 5):
        xg = round(gl + (gr - gl) * i / 5)
        yg = round(gt + (gb - gt) * i / 5)
        px = round(target_w * i / 5)
        py = round(target_h * i / 5)
        draw.line([(px, 0), (px, target_h)], fill=(0, 210, 255), width=1)
        draw.line([(0, py), (target_w, py)], fill=(0, 210, 255), width=1)
        draw.rectangle([px - 14, 2, px + 14, 15], fill=(12, 16, 24))
        draw.text((px - 11, 2), str(xg), fill=(110, 225, 255))
        draw.rectangle([2, py - 7, 30, py + 7], fill=(12, 16, 24))
        draw.text((4, py - 6), str(yg), fill=(110, 225, 255))

    buf = io.BytesIO()
    zoomed.save(buf, format="JPEG", quality=quality)
    return buf.getvalue(), (gl, gt, gr, gb)
