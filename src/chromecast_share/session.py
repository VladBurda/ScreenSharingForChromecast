"""One screen sharing session: capture, serve, cast, and clean up afterwards."""

from __future__ import annotations

import logging
import tempfile
import threading
import time
from collections.abc import Callable
from dataclasses import replace
from enum import Enum
from pathlib import Path

from .audio import AudioFeeder, AudioSource, LoopbackSource
from .cast import Receiver
from .config import Settings, app_dir
from .encoder import (
    MASTER,
    Encoder,
    EncoderError,
    build_command,
    find_ffmpeg,
    pick_capture,
    pick_encoder,
)
from .monitors import choose_monitor, list_monitors
from .server import StreamServer, local_ip_for

log = logging.getLogger(__name__)


class State(Enum):
    IDLE = "Ready"
    STARTING = "Connecting"
    LIVE = "Sharing the screen"


class Stream:
    """Capture, encoder and HTTP server. Knows nothing about Cast."""

    READY_SEGMENTS = 3

    def __init__(self, settings: Settings, bind: str, capture: str | None = None, source=None):
        self._cleanup: list[Callable[[], None]] = []
        try:
            self._start(settings, bind, capture, source)
        except BaseException:
            self.stop()
            raise

    def _start(self, settings: Settings, bind: str, capture: str | None, source) -> None:
        ffmpeg = find_ffmpeg()
        monitor = choose_monitor(list_monitors(), settings.monitor)
        capture = capture or pick_capture(ffmpeg, settings, monitor)
        encoder = pick_encoder(ffmpeg, settings)
        log.info("Capture: %s, encoder: %s, %s", capture, encoder, monitor)

        temp = tempfile.TemporaryDirectory(prefix="chromecast-share-", ignore_cleanup_errors=True)
        self._cleanup.append(temp.cleanup)
        out_dir = Path(temp.name)

        feeder = None
        if settings.audio:
            feeder = self._open_sound(
                source or (lambda: LoopbackSource(mute_output=settings.mute_pc))
            )

        app_dir().mkdir(parents=True, exist_ok=True)
        cmd = build_command(ffmpeg, capture, encoder, settings, out_dir, feeder, monitor)
        self.encoder = Encoder(cmd, out_dir, app_dir() / "ffmpeg.log")
        self._cleanup.append(self.encoder.stop)

        self._server = StreamServer(out_dir, bind)
        self._cleanup.append(self._server.stop)
        self._server.start()
        self.url = self._server.url(MASTER)

    def _open_sound(self, create_source: Callable[[], AudioSource]) -> AudioFeeder | None:
        feeder = AudioFeeder(create_source)
        try:
            feeder.start()
        except Exception as err:  # no sound device, or a driver without loopback
            feeder.stop()
            log.warning("Sharing without sound: %s", err)
            return None
        self._cleanup.append(feeder.stop)
        log.info("Sound: %d Hz, %d channels", feeder.rate, feeder.channels)
        return feeder

    def wait_ready(self, cancelled: threading.Event, timeout: float = 30) -> bool:
        """Wait for enough segments. Returns False when cancelled."""
        deadline = time.monotonic() + timeout
        while self.encoder.segments_ready() < self.READY_SEGMENTS:
            if cancelled.wait(0.1):
                return False
            if not self.encoder.running or time.monotonic() > deadline:
                raise EncoderError(f"Screen capture did not start. {self.encoder.log_tail()}")
        return True

    def stop(self) -> None:
        while self._cleanup:
            step = self._cleanup.pop()
            try:
                step()
            except Exception:
                log.exception("Cleanup step failed")


class Session:
    """Starts and stops sharing in the background and reports state changes."""

    def __init__(self, on_change: Callable[[State, str], None]):
        self._on_change = on_change
        self._stop = threading.Event()
        self._reload = threading.Event()
        self._settings = Settings()
        self._thread: threading.Thread | None = None
        self._lock = threading.Lock()
        self.state = State.IDLE

    def _set(self, state: State, message: str = "") -> None:
        self.state = state
        log.info("%s %s", state.name, message)
        self._on_change(state, message)

    def start(self, settings: Settings) -> None:
        with self._lock:
            if self._thread and self._thread.is_alive():
                return
            self._stop.clear()
            self._reload.clear()
            self._settings = replace(settings)  # later changes arrive through restart()
            self.state = State.STARTING
            self._thread = threading.Thread(target=self._run, name="session", daemon=True)
            self._thread.start()

    def stop(self, wait: bool = False) -> None:
        self._stop.set()
        thread = self._thread
        if wait and thread:
            thread.join(timeout=20)

    def toggle(self, settings: Settings) -> None:
        if self.state is State.IDLE:
            self.start(settings)
        else:
            self.stop()

    def restart(self, settings: Settings) -> None:
        """Apply changed settings to a running session. Does nothing when idle."""
        if self.state is State.IDLE:
            return
        if (settings.device, settings.host) == (self._settings.device, self._settings.host):
            # Same TV box: keep its player open and only swap the stream.
            self._settings = replace(settings)
            self._reload.set()
        else:
            self.stop(wait=True)
            self.start(settings)

    def wait(self, timeout: float | None = None) -> bool:
        """Block until the session ends. Returns True when it has."""
        if self._thread:
            self._thread.join(timeout)
            return not self._thread.is_alive()
        return True

    def _run(self) -> None:
        message = ""
        receiver = stream = None
        remote_stop = False
        try:
            self._set(State.STARTING, "Looking for the TV box")
            receiver = Receiver(self._settings.device, self._settings.host)
            while not self._stop.is_set():
                self._reload.clear()
                stream = Stream(self._settings, local_ip_for(receiver.host))
                if not stream.wait_ready(self._stop):
                    return
                receiver.play(stream.url, self._settings.segment_type)
                self._set(State.LIVE, f"Sharing to {receiver.name}")
                if not self._watch(stream, receiver):
                    remote_stop = True
                    message = "Stopped on the TV"
                    return
                if self._reload.is_set() and not self._stop.is_set():
                    self._set(State.STARTING, "Applying the change")
                    # The old stream goes first: it owns the sound device and the mute.
                    stream.stop()
        except Exception as err:
            log.exception("Session failed")
            message = str(err) or type(err).__name__
        finally:
            if receiver:
                receiver.close(quit_app=not remote_stop)
            if stream:
                stream.stop()
            self._set(State.IDLE, message)

    def _watch(self, stream: Stream, receiver: Receiver) -> bool:
        """Block while sharing goes on. Returns False when it was ended on the TV."""
        while not self._stop.wait(0.5) and not self._reload.is_set():
            if not stream.encoder.running:
                raise EncoderError(f"Screen capture stopped. {stream.encoder.log_tail()}")
            if not receiver.still_playing():
                return False
        return True
