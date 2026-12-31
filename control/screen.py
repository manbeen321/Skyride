"""Grabs the primary monitor and downscales it for the model."""

from __future__ import annotations

from PIL import Image

from schema import Observation


def downscale(image: Image.Image, max_width: int) -> Image.Image:
    if image.width <= max_width:
        return image
    height = round(image.height * max_width / image.width)
    return image.resize((max_width, height), Image.LANCZOS)


class ScreenCapture:
    def __init__(self, max_width: int = 1600) -> None:
        import mss

        self.max_width = max_width
        self._sct = mss.mss()

    def _grab_with_origin(self) -> tuple[Image.Image, int, int]:
        # monitors[1] is the primary monitor; preserve its virtual-screen origin for accurate clicks.
        mon = self._sct.monitors[1]
        raw = self._sct.grab(mon)
        img = Image.frombytes("RGB", raw.size, raw.bgra, "raw", "BGRX")
        return img, int(mon.get("left", 0)), int(mon.get("top", 0))

    def _grab(self) -> Image.Image:
        img, _, _ = self._grab_with_origin()
        return img

    def capture(self) -> Observation:
        full, ox, oy = self._grab_with_origin()
        return self._observe(full, ox, oy)

    def _observe(self, full: Image.Image, origin_x: int = 0, origin_y: int = 0) -> Observation:
        return Observation(
            image=downscale(full, self.max_width),
            screen_width=full.width,
            screen_height=full.height,
            origin_x=origin_x,
            origin_y=origin_y,
        )
