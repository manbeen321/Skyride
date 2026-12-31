"""Real-time 24 kHz PCM audio playback for Gemini Live's built-in spoken voices.

Gemini Live streams 24,000 Hz 16-bit signed little-endian mono PCM chunks in
`server_content.model_turn.parts[].inline_data.data`. This player writes them
to the Windows default speaker on a daemon thread and supports instant barge-in
(`clear()`) whenever the user speaks or presses Esc.
"""

from __future__ import annotations

import queue
import threading
from typing import Any

OUTPUT_SAMPLE_RATE = 24000

GEMINI_VOICES: tuple[tuple[str, str], ...] = (
    ("Aoede", "Warm & bright"),
    ("Puck", "Upbeat & lively"),
    ("Charon", "Deep & steady"),
    ("Kore", "Crisp & firm"),
    ("Fenrir", "Bold & energetic"),
    ("Leda", "Youthful & clear"),
    ("Orus", "Calm & composed"),
    ("Zephyr", "Breezy & friendly"),
)
GEMINI_VOICE_NAMES: tuple[str, ...] = tuple(v[0] for v in GEMINI_VOICES)


class LiveSpeaker:
    """Thread-safe streaming PCM player for Gemini Live audio output."""

    def __init__(self, enabled: bool = True, sample_rate: int = OUTPUT_SAMPLE_RATE,
                 stream_factory: Any = None) -> None:
        self._enabled = bool(enabled)
        self._sample_rate = sample_rate
        self._stream_factory = stream_factory
        self._queue: queue.Queue[bytes | None] = queue.Queue(maxsize=400)
        self._closed = False
        self._generation = 0
        self._lock = threading.Lock()
        self._thread = threading.Thread(target=self._run, daemon=True, name="Skyride speaker")
        self._thread.start()

    @property
    def enabled(self) -> bool:
        return self._enabled

    def set_enabled(self, on: bool) -> None:
        self._enabled = bool(on)
        if not self._enabled:
            self.clear()

    def feed(self, pcm: bytes) -> None:
        """Queue a raw 24 kHz 16-bit mono PCM chunk for playback."""
        if not self._enabled or self._closed or not pcm:
            return
        try:
            self._queue.put_nowait(bytes(pcm))
        except queue.Full:
            # Drop oldest chunk under extreme backpressure so audio never lags behind live speech.
            try:
                self._queue.get_nowait()
                self._queue.put_nowait(bytes(pcm))
            except queue.Empty:
                pass

    def clear(self) -> None:
        """Instant barge-in: drop all queued audio so Skyride stops speaking immediately."""
        with self._lock:
            self._generation += 1
        while True:
            try:
                item = self._queue.get_nowait()
                if item is None:
                    self._queue.put_nowait(None)
                    return
            except queue.Empty:
                return

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        self.clear()
        try:
            self._queue.put_nowait(None)
        except queue.Full:
            pass

    def _open_stream(self):
        if self._stream_factory is not None:
            return self._stream_factory(self._sample_rate)
        import sounddevice as sd

        stream = sd.RawOutputStream(
            samplerate=self._sample_rate,
            channels=1,
            dtype="int16",
            blocksize=1200,
        )
        stream.start()
        return stream

    def _run(self) -> None:
        stream = None
        idle_ticks = 0
        try:
            while True:
                try:
                    chunk = self._queue.get(timeout=0.15)
                except queue.Empty:
                    if stream is not None:
                        idle_ticks += 1
                        if idle_ticks >= 20:  # Close audio device after ~3s of silence
                            self._close_stream(stream)
                            stream = None
                            idle_ticks = 0
                    continue
                if chunk is None:
                    return
                if not self._enabled:
                    continue
                idle_ticks = 0
                if stream is None:
                    try:
                        stream = self._open_stream()
                    except Exception:  # noqa: BLE001
                        continue
                # Write in small ~50ms slices so barge-in clear() cuts off speech almost instantly.
                gen = self._generation
                step = 2400  # 1200 samples * 2 bytes = 50ms at 24kHz
                for off in range(0, len(chunk), step):
                    if not self._enabled or self._closed or self._generation != gen:
                        break
                    try:
                        stream.write(chunk[off:off + step])
                    except Exception:  # noqa: BLE001
                        self._close_stream(stream)
                        stream = None
                        break
        finally:
            self._close_stream(stream)

    @staticmethod
    def _close_stream(stream) -> None:
        if stream is None:
            return
        try:
            stream.stop()
        except Exception:  # noqa: BLE001
            pass
        try:
            stream.close()
        except Exception:  # noqa: BLE001
            pass
