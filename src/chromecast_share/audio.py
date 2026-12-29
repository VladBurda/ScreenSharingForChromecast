"""System sound: capture (Windows only) and a feeder that keeps it on the clock.

WASAPI loopback delivers nothing at all while the PC is silent. Sent to the encoder
as is, the sound would get shorter than the picture and drift away from it. `Timeline`
places every chunk by its arrival time and fills the gaps with silence.
"""

from __future__ import annotations

import logging
import socket
import threading
import time
from collections.abc import Callable
from typing import Protocol

from .volume import OutputMute

log = logging.getLogger(__name__)

SAMPLE_BYTES = 2  # signed 16-bit


class Timeline:
    """Audio frames addressed by their position since the start of the stream."""

    GAP_SECONDS = 0.05  # smaller differences are normal delivery jitter

    def __init__(self, rate: int, channels: int):
        self.rate = rate
        self.frame_bytes = channels * SAMPLE_BYTES
        self._data = bytearray()
        self._read = 0  # position of the first frame in _data
        self._lock = threading.Lock()

    @property
    def _end(self) -> int:
        return self._read + len(self._data) // self.frame_bytes

    def push(self, chunk: bytes, elapsed: float) -> None:
        """Add a chunk whose last frame was captured `elapsed` seconds after the start."""
        frames = len(chunk) // self.frame_bytes
        start = int(elapsed * self.rate) - frames
        tolerance = int(self.GAP_SECONDS * self.rate)
        with self._lock:
            offset = start - self._end
            if offset > tolerance:
                self._data += bytes(offset * self.frame_bytes)
            elif offset < -tolerance:
                # The sound card runs ahead of the system clock; drop the surplus.
                skip = min(-offset, frames)
                chunk = chunk[skip * self.frame_bytes :]
            self._data += chunk

    def pull(self, until: float) -> bytes:
        """Return everything up to `until` seconds, padded with silence where needed."""
        with self._lock:
            count = int(until * self.rate) - self._read
            if count <= 0:
                return b""
            size = count * self.frame_bytes
            out = bytes(self._data[:size])
            del self._data[:size]
            self._read += count
            return out + bytes(size - len(out))


class AudioSource(Protocol):
    rate: int
    channels: int

    def start(self, on_chunk) -> None: ...

    def stop(self) -> None: ...


class LoopbackSource:
    """What the default Windows output device is playing."""

    def __init__(self, mute_output: bool = False) -> None:
        self._mute_output = mute_output
        self._mute: OutputMute | None = None
        import pyaudiowpatch as pyaudio

        self._pyaudio = pyaudio
        self._pa = pyaudio.PyAudio()
        try:
            self._device = self._pa.get_default_wasapi_loopback()
        except Exception:
            self._pa.terminate()
            raise
        self.rate = int(self._device["defaultSampleRate"])
        self.channels = int(self._device["maxInputChannels"])
        self._stream = None

    def start(self, on_chunk) -> None:
        def callback(data, _frames, _time_info, _status):
            on_chunk(data)
            return None, self._pyaudio.paContinue

        self._stream = self._pa.open(
            format=self._pyaudio.paInt16,
            channels=self.channels,
            rate=self.rate,
            input=True,
            input_device_index=self._device["index"],
            frames_per_buffer=self.rate // 100,
            stream_callback=callback,
        )
        if self._mute_output:
            try:
                self._mute = OutputMute()
                self._mute.mute()
            except OSError as err:
                log.warning("The PC keeps playing the sound too: %s", err)

    def stop(self) -> None:
        if self._mute is not None:
            try:
                self._mute.close()
            except OSError as err:
                log.warning("Could not switch the sound of the PC back on: %s", err)
            self._mute = None
        if self._stream is not None:
            self._stream.close()
            self._stream = None
        self._pa.terminate()


class AudioFeeder:
    """Serves one AudioSource to ffmpeg over a loopback TCP connection.

    The source is created, started and stopped on the feeder thread. WASAPI objects
    belong to the thread that made them, and opening a stream from another one fails.

    ffmpeg opens its inputs in order, so it connects here only after screen capture
    is running. Starting the clock at that moment lines the sound up with the picture.
    """

    LATENCY = 0.1  # seconds a chunk may arrive late before silence takes its place

    def __init__(self, create_source: Callable[[], AudioSource]):
        self._create_source = create_source
        self._opened = threading.Event()
        self._error: Exception | None = None
        self.rate = self.channels = 0  # known once start() has returned
        self._listener = socket.create_server(("127.0.0.1", 0))
        self._listener.settimeout(0.5)
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, name="audio-feeder", daemon=True)

    @property
    def url(self) -> str:
        return f"tcp://127.0.0.1:{self._listener.getsockname()[1]}"

    def start(self) -> None:
        """Open the source. Raises whatever the source raised."""
        self._thread.start()
        if not self._opened.wait(timeout=10):
            raise TimeoutError("the sound device did not answer")
        if self._error:
            raise self._error

    def stop(self) -> None:
        self._stop.set()
        if self._thread.is_alive():
            self._thread.join(timeout=5)
        self._listener.close()

    def _accept(self) -> socket.socket | None:
        while not self._stop.is_set():
            try:
                return self._listener.accept()[0]
            except TimeoutError:
                continue
        return None

    def _run(self) -> None:
        try:
            source = self._create_source()
            self.rate, self.channels = source.rate, source.channels
        except Exception as err:
            self._error = err
            return
        finally:
            self._opened.set()
        try:
            self._serve(source)
        finally:
            try:
                source.stop()
            except Exception:
                log.exception("Sound capture did not stop cleanly")

    def _serve(self, source: AudioSource) -> None:
        try:
            conn = self._accept()
            if conn is None:
                return
            with conn:
                conn.settimeout(5)
                timeline = Timeline(source.rate, source.channels)
                started = time.monotonic()
                try:
                    source.start(lambda chunk: timeline.push(chunk, time.monotonic() - started))
                except Exception:
                    # Keep sending silence: a stream without sound beats no stream.
                    log.exception("Sound capture failed to start")
                while not self._stop.wait(0.01):
                    data = timeline.pull(time.monotonic() - started - self.LATENCY)
                    if data:
                        conn.sendall(data)
        except OSError as err:
            if not self._stop.is_set():
                log.info("Sound connection closed: %s", err)
