"""End to end without a TV box: a real ffmpeg, a real HTTP server, and decoded output."""

import math
import re
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request

import pytest

from chromecast_share import session as session_module
from chromecast_share.config import Settings
from chromecast_share.encoder import find_ffmpeg
from chromecast_share.monitors import list_monitors
from chromecast_share.session import Session, State, Stream


class Tone:
    """A sound source that beeps, then goes silent and delivers nothing, like WASAPI."""

    rate, channels = 48000, 2

    def __init__(self):
        self._stop = threading.Event()
        self._owner = threading.get_ident()

    def start(self, on_chunk):
        # Windows refuses to open a loopback stream from any other thread.
        assert threading.get_ident() == self._owner

        def run():
            chunk = b"".join(
                struct.pack("<hh", *[int(12000 * math.sin(i * 2 * math.pi / 48))] * 2)
                for i in range(480)
            )
            begin, n = time.monotonic(), 0
            while not self._stop.is_set():
                if n % 100 < 50:
                    on_chunk(chunk)
                n += 1
                time.sleep(max(0, begin + n * 0.01 - time.monotonic()))

        threading.Thread(target=run, daemon=True).start()

    def stop(self):
        self._stop.set()


@pytest.fixture(autouse=True)
def private_app_dir(tmp_path, monkeypatch):
    monkeypatch.setenv("LOCALAPPDATA", str(tmp_path / "app"))


def get(url):
    with urllib.request.urlopen(url, timeout=5) as response:
        return response.read(), response.headers


@pytest.mark.parametrize("segment_type", ["ts", "fmp4"])
def test_stream_has_picture_and_sound_of_equal_length(tmp_path, caplog, segment_type):
    settings = Settings(segment_type=segment_type)
    stream = Stream(settings, "127.0.0.1", capture="test", source=Tone)
    try:
        assert stream.wait_ready(threading.Event())
        master, headers = get(stream.url)
        assert headers["Access-Control-Allow-Origin"] == "*"
        # Without the codec names a player has to guess whether there is sound.
        assert re.search(r'CODECS="avc1\.\w+,mp4a\.40\.2"', master.decode())
        base = stream.url.rsplit("/", 1)[0]
        body = get(f"{base}/live.m3u8")[0].decode()
        assert "#EXT-X-ENDLIST" not in body
        names = re.findall(r"seg\d+\.\w+", body)
        assert len(names) >= 3
        if segment_type == "fmp4":
            names.insert(0, "init.mp4")
        media = tmp_path / "joined"
        media.write_bytes(b"".join(get(f"{base}/{name}")[0] for name in names))

        for bad in (f"{base}/../secret.ts", stream.url.replace(base[-22:], "x" * 22)):
            with pytest.raises(urllib.error.HTTPError):
                get(bad)
    finally:
        stream.stop()
    with pytest.raises(OSError):
        get(stream.url)
    assert "Sound capture failed" not in caplog.text

    def decode(kind, *filters):
        cmd = [find_ffmpeg(), "-i", str(media), "-map", f"0:{kind}", *filters, "-f", "null", "-"]
        return subprocess.run(cmd, capture_output=True, text=True, check=True).stderr

    def seconds(kind):
        h, m, s = re.findall(r"time=(\d+):(\d+):([\d.]+)", decode(kind))[-1]
        return int(h) * 3600 + int(m) * 60 + float(s)

    # The stream counts as ready at three segments, less a frame or two of rounding.
    assert seconds("v") >= 3 * settings.segment_seconds - 0.1
    assert abs(seconds("v") - seconds("a")) < 0.3
    loudest = re.search(r"max_volume: ([-\d.]+) dB", decode("a", "-af", "volumedetect"))
    assert float(loudest[1]) > -20


class FakeReceiver:
    instances: list = []

    def __init__(self, name, host):
        self.name, self.host = name, "127.0.0.1"
        self.playing, self.url, self.closed = True, None, None
        self.urls = []
        FakeReceiver.instances.append(self)

    def play(self, url, segment_type):
        assert get(url)[0].startswith(b"#EXTM3U")
        self.url = url
        self.urls.append(url)

    def still_playing(self):
        return self.playing

    def close(self, quit_app=True):
        self.closed = quit_app


@pytest.mark.parametrize("stopped_on_tv", [False, True])
def test_session_life_cycle(monkeypatch, stopped_on_tv):
    monkeypatch.setattr(session_module, "Receiver", FakeReceiver)
    monkeypatch.setattr(session_module, "pick_capture", lambda *_: "test")
    live = threading.Event()
    seen = []

    def changed(state, message):
        seen.append(state)
        if state is State.LIVE:
            live.set()

    session = Session(changed)
    session.toggle(Settings(device="Box", audio=False))
    assert live.wait(40), seen
    receiver = FakeReceiver.instances[-1]
    if stopped_on_tv:
        receiver.playing = False
    else:
        session.toggle(Settings())
    assert session.wait(20)
    assert seen[-1] is State.IDLE
    # An app that somebody opened with the remote must not be closed.
    assert receiver.closed is (not stopped_on_tv)
    with pytest.raises(OSError):
        get(receiver.url)


@pytest.mark.skipif(sys.platform != "win32", reason="needs a Windows desktop")
def test_real_screen_capture():
    monitors = list_monitors()
    assert monitors and monitors[0].primary and monitors[0].width > 0
    stream = Stream(Settings(audio=False), "127.0.0.1")
    try:
        assert stream.wait_ready(threading.Event())
    finally:
        stream.stop()


def test_missing_sound_device_does_not_stop_the_picture():
    def no_device():
        raise OSError("no device")

    stream = Stream(Settings(), "127.0.0.1", capture="test", source=no_device)
    try:
        assert stream.wait_ready(threading.Event())
    finally:
        stream.stop()


def test_changed_setting_swaps_the_stream_and_keeps_the_player(monkeypatch):
    monkeypatch.setattr(session_module, "Receiver", FakeReceiver)
    monkeypatch.setattr(session_module, "pick_capture", lambda *_: "test")
    live = threading.Semaphore(0)
    session = Session(lambda state, _: live.release() if state is State.LIVE else None)
    settings = Settings(audio=False)
    before = len(FakeReceiver.instances)
    session.start(settings)
    assert live.acquire(timeout=40)
    settings.fps = 24  # the tray changes its own object, then asks for a restart
    session.restart(settings)
    assert live.acquire(timeout=40)
    receiver = FakeReceiver.instances[-1]
    session.stop(wait=True)
    assert len(FakeReceiver.instances) == before + 1
    assert len(set(receiver.urls)) == 2
    with pytest.raises(OSError):
        get(receiver.urls[0])
