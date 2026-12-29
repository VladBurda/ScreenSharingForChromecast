import json
from types import SimpleNamespace

import pytest
from pychromecast.error import UnsupportedNamespace

from chromecast_share import single
from chromecast_share.audio import Timeline
from chromecast_share.cast import CastError, choose, load
from chromecast_share.config import Settings
from chromecast_share.encoder import build_command, capture_args
from chromecast_share.monitors import Monitor, choose_monitor


def frames(value: int, count: int) -> bytes:
    return value.to_bytes(2, "little") * count


def test_timeline_fills_silence_before_late_sound():
    t = Timeline(rate=1000, channels=1)
    t.push(frames(7, 10), elapsed=0.5)
    out = t.pull(0.5)
    assert out == bytes(490 * 2) + frames(7, 10)


def test_timeline_ignores_jitter():
    t = Timeline(rate=1000, channels=1)
    for i, jitter in enumerate([0, 0.02, -0.02, 0.03, 0]):
        t.push(frames(1, 100), elapsed=(i + 1) * 0.1 + jitter)
    assert t.pull(0.5) == frames(1, 500)


def test_timeline_length_always_matches_the_clock():
    t = Timeline(rate=48000, channels=2)
    total = len(t.pull(0.25))
    t.push(bytes(4 * 480), elapsed=0.3)
    total += len(t.pull(1.0))
    assert total == 48000 * 4
    assert t.pull(0.9) == b""


def test_timeline_drops_surplus_when_card_runs_fast():
    t = Timeline(rate=1000, channels=1)
    t.push(frames(1, 200), elapsed=0.2)
    t.push(frames(2, 50), elapsed=0.15)
    assert len(t._data) == 200 * 2


def cast(name):
    return SimpleNamespace(name=name)


def test_choose():
    a, b = cast("Living room"), cast("Bedroom")
    assert choose([a], "") is a
    assert choose([a, b], "bedroom") is b
    for casts, name in ([], ""), ([a, b], ""), ([a], "Kitchen"):
        with pytest.raises(CastError):
            choose(casts, name)


def test_settings_round_trip_and_bad_values(tmp_path):
    path = tmp_path / "s.json"
    Settings(device="Вітальня", fps=25).save(path)
    assert Settings.load(path) == Settings(device="Вітальня", fps=25)
    path.write_text(json.dumps({"fps": "fast", "audio": False, "unknown": 1}))
    assert Settings.load(path) == Settings(audio=False)
    path.write_text("[]")
    assert Settings.load(path) == Settings()


def test_second_launch_toggles_first():
    calls = []
    server = single.listen(lambda: calls.append(1), port=0)
    port = server.getsockname()[1]
    try:
        assert single.send_toggle(port)
        with pytest.raises(OSError):
            single.listen(lambda: None, port=port)
    finally:
        server.close()
    assert calls == [1]


def test_monitor_choice_reaches_both_capture_methods():
    main = Monitor(r"\\.\DISPLAY2", 0, 0, 2560, 1440, 1)
    left = Monitor(r"\\.\DISPLAY1", -1920, 0, 1920, 1080, 0)
    both = [left, main]
    assert choose_monitor(both, "") is main
    assert choose_monitor(both, left.id) is left
    assert choose_monitor(both, "unplugged") is main
    assert choose_monitor([], "") is None
    assert "output_idx=1:" in capture_args("ddagrab", Settings(), main)[-1]
    gdi = capture_args("gdigrab", Settings(), left)
    assert gdi[gdi.index("-offset_x") + 1] == "-1920"
    assert gdi[gdi.index("-video_size") + 1] == "1920x1080"


def test_whole_numbers_are_accepted_for_fractions(tmp_path):
    path = tmp_path / "s.json"
    path.write_text('{"segment_seconds": 2, "fps": 24}')
    assert Settings.load(path) == Settings(segment_seconds=2.0, fps=24)


@pytest.mark.parametrize("failures, works", [(0, True), (2, True), (3, False)])
def test_load_retries_while_the_player_wakes_up(failures, works):
    calls = []

    def play_media(url, *_args, **_kwargs):
        calls.append(url)
        if len(calls) <= failures:
            raise UnsupportedNamespace("not ready")

    media = SimpleNamespace(play_media=play_media, block_until_active=lambda timeout: None)
    if works:
        load(media, "http://x", "fmp4", pause=0)
        assert len(calls) == failures + 1
    else:
        with pytest.raises(UnsupportedNamespace):
            load(media, "http://x", "fmp4", pause=0)


@pytest.mark.parametrize("seconds", [0.5, 1.0, 2.0])
def test_playlist_reaches_back_further_than_the_delay_of_the_tv(tmp_path, seconds):
    settings = Settings(segment_seconds=seconds)
    cmd = build_command("ffmpeg", "test", "libx264", settings, tmp_path, None)
    assert int(cmd[cmd.index("-hls_list_size") + 1]) * seconds >= 20


def test_settings_of_early_builds_do_not_pin_old_defaults(tmp_path):
    path = tmp_path / "s.json"
    path.write_text('{"segment_seconds": 1.0, "live_delay": 0.0, "audio": false}')
    assert Settings.load(path) == Settings(audio=False)
