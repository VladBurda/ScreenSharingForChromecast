import json
from types import SimpleNamespace

import pytest

from miboxcast import single
from miboxcast.audio import Timeline
from miboxcast.cast import CastError, choose
from miboxcast.config import Settings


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
