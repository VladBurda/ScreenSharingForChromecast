"""Finding the box and telling it what to play, over the Google Cast protocol."""

from __future__ import annotations

import logging
import time
from dataclasses import dataclass

import pychromecast
from pychromecast.error import PyChromecastError, UnsupportedNamespace

log = logging.getLogger(__name__)

HLS_MIME = "application/x-mpegURL"


class CastError(RuntimeError):
    pass


@dataclass(frozen=True)
class Device:
    name: str
    model: str
    host: str


def _discover(settings_host: str = ""):
    return pychromecast.get_chromecasts(
        tries=2, timeout=10, known_hosts=[settings_host] if settings_host else None
    )


def list_devices(host: str = "") -> list[Device]:
    casts, browser = _discover(host)
    browser.stop_discovery()
    return [Device(c.name or "?", c.model_name, c.cast_info.host) for c in casts]


def choose(casts: list, name: str):
    """Pick the box called `name`, or the only one there is."""
    if not casts:
        raise CastError(
            "No TV box was found. Check that it is on and in the same network as this PC."
        )
    if name:
        for cast in casts:
            if (cast.name or "").casefold() == name.casefold():
                return cast
        found = ", ".join(sorted(c.name or "?" for c in casts))
        raise CastError(f'"{name}" was not found. Available: {found}.')
    if len(casts) > 1:
        found = ", ".join(sorted(c.name or "?" for c in casts))
        raise CastError(f"Several devices were found, choose one: {found}.")
    return casts[0]


def load(media, url: str, segment_type: str, attempts: int = 3, pause: float = 2) -> None:
    """Start the player on the TV box and hand it the stream.

    A box that is just waking up can report the player as running before the player
    accepts commands. The request then fails, and works a moment later.

    The stream is live, but a Mi Box 4 plays it better when it is announced as BUFFERED and
    without a title: as LIVE with a title, MPEG-TS had no sound and twice the delay.
    """
    formats = {}
    if segment_type == "fmp4":
        formats = {"hlsSegmentFormat": "fmp4", "hlsVideoSegmentFormat": "fmp4"}
    for attempt in range(1, attempts + 1):
        try:
            media.play_media(url, HLS_MIME, stream_type="BUFFERED", media_info=formats)
            media.block_until_active(timeout=20)
            return
        except UnsupportedNamespace:
            if attempt == attempts:
                raise
            log.info("The player on the TV box is not ready yet, trying again")
            time.sleep(pause)


class Receiver:
    """A connected Cast device."""

    def __init__(self, name: str = "", host: str = ""):
        casts, self._browser = _discover(host)
        try:
            self._cast = choose(casts, name)
            self._cast.wait(timeout=15)
        except CastError:
            self._browser.stop_discovery()
            raise
        except PyChromecastError as err:
            self._browser.stop_discovery()
            raise CastError(f"The TV box did not answer: {err}") from err
        self.name = self._cast.name or "TV box"
        self.host = self._cast.cast_info.host
        self._session_id: int | None = None

    def play(self, url: str, segment_type: str) -> None:
        media = self._cast.media_controller
        previous = self._session_id  # still reported for a moment after a change of stream
        try:
            load(media, url, segment_type)
        except PyChromecastError as err:
            raise CastError(f"The TV box refused the stream: {err}") from err
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            status = media.status
            if previous is not None and status.media_session_id == previous:
                time.sleep(0.25)
                continue
            if status.player_state in ("PLAYING", "BUFFERING", "PAUSED"):
                self._session_id = status.media_session_id
                return
            if status.player_state == "IDLE" and status.idle_reason == "ERROR":
                break
            time.sleep(0.25)
        raise CastError(
            "The TV box did not start the stream. Try again. If it keeps happening, "
            "check that Windows Firewall allows Python."
        )

    def still_playing(self) -> bool:
        """False once somebody stops the stream with the remote or opens another app."""
        status = self._cast.media_controller.status
        if status.media_session_id not in (None, self._session_id):
            return False
        return status.player_state != "IDLE" and self._cast.app_id is not None

    def close(self, quit_app: bool = True) -> None:
        try:
            if quit_app:
                self._cast.quit_app(timeout=5)
        except PyChromecastError as err:
            log.warning("Could not close the player on the TV box: %s", err)
        finally:
            self._cast.disconnect(timeout=5)
            self._browser.stop_discovery()
