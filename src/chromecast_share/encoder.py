"""Screen capture and H.264/HLS encoding, all done by one ffmpeg process."""

from __future__ import annotations

import logging
import math
import os
import shutil
import subprocess
import sys
from pathlib import Path

from .audio import AudioFeeder
from .config import Settings
from .monitors import Monitor

log = logging.getLogger(__name__)

PLAYLIST = "live.m3u8"  # lists the segments
MASTER = "master.m3u8"  # names the codecs, so that the player knows there is sound

# A TV box plays several seconds behind. If the playlist reached back less than that, the
# player would fall off its end, stall, jump forward and show its controls each time.
WINDOW_SECONDS = 20

# Tried in order. The hardware encoders keep the CPU free; libx264 always works.
ENCODERS: dict[str, list[str]] = {
    "h264_nvenc": ["-preset", "p4", "-tune", "ll", "-rc", "cbr"],
    "h264_qsv": ["-preset", "veryfast"],
    "h264_amf": ["-usage", "lowlatency", "-rc", "cbr"],
    "libx264": ["-preset", "veryfast", "-tune", "zerolatency", "-sc_threshold", "0"],
}


class EncoderError(RuntimeError):
    pass


def find_ffmpeg() -> str:
    override = os.environ.get("CHROMECAST_SHARE_FFMPEG")
    if override:
        return override
    try:
        import imageio_ffmpeg

        return imageio_ffmpeg.get_ffmpeg_exe()
    except (ImportError, RuntimeError):
        pass
    found = shutil.which("ffmpeg")
    if found:
        return found
    raise EncoderError("ffmpeg was not found. Reinstall the program or add ffmpeg to PATH.")


def _no_window() -> int:
    return getattr(subprocess, "CREATE_NO_WINDOW", 0)


def capture_args(kind: str, settings: Settings, monitor: Monitor | None = None) -> list[str]:
    """ffmpeg input options for one way of capturing `monitor`."""
    fps = settings.fps
    if kind == "ddagrab":  # Desktop Duplication: fast, needs a GPU session
        output = monitor.output if monitor else 0
        source = f"ddagrab=output_idx={output}:framerate={fps},hwdownload,format=bgra"
        return ["-f", "lavfi", "-i", source]
    if kind == "gdigrab":  # slower, works everywhere
        area = []
        if monitor:  # otherwise all displays end up in one wide picture
            area += ["-offset_x", str(monitor.x), "-offset_y", str(monitor.y)]
            area += ["-video_size", f"{monitor.width}x{monitor.height}"]
        return ["-f", "gdigrab", "-framerate", str(fps), *area, "-i", "desktop"]
    if kind == "test":  # moving test pattern, for machines without a screen
        return ["-re", "-f", "lavfi", "-i", f"testsrc2=size=1280x720:rate={fps}"]
    raise ValueError(f"unknown capture kind: {kind}")


def video_args(encoder: str, settings: Settings) -> list[str]:
    rate = f"{settings.bitrate_kbps}k"
    gop = str(max(1, round(settings.fps * settings.segment_seconds)))
    # Never enlarge, and keep both sides even because H.264 4:2:0 requires it.
    scale = f"scale=-2:'trunc(min({settings.max_height},ih)/2)*2',format=yuv420p"
    return [
        "-vf", scale,
        "-c:v", encoder, *ENCODERS[encoder],
        "-b:v", rate, "-maxrate", rate, "-bufsize", rate,
        "-r", str(settings.fps), "-g", gop, "-bf", "0",
    ]  # fmt: skip


def build_command(
    ffmpeg: str,
    capture: str,
    encoder: str,
    settings: Settings,
    out_dir: Path,
    feeder: AudioFeeder | None,
    monitor: Monitor | None = None,
) -> list[str]:
    cmd = [ffmpeg, "-hide_banner", "-loglevel", "warning", "-nostdin", "-y"]
    cmd += ["-thread_queue_size", "64", *capture_args(capture, settings, monitor)]
    if feeder:
        cmd += [
            "-itsoffset", f"{settings.audio_offset_ms / 1000:.3f}",
            "-thread_queue_size", "1024",
            "-probesize", "32", "-analyzeduration", "0",
            "-f", "s16le", "-ar", str(feeder.rate), "-ac", str(feeder.channels),
            "-i", feeder.url,
            "-map", "0:v", "-map", "1:a",
        ]  # fmt: skip
    cmd += video_args(encoder, settings)
    if feeder:
        cmd += ["-c:a", "aac", "-b:a", "160k", "-ac", "2", "-ar", "48000"]
    # ffmpeg looks for "/" to find the folder of the init file, also on Windows.
    folder = out_dir.as_posix()
    if settings.segment_type == "fmp4":
        segments = ["-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4"]
        segments += ["-hls_segment_filename", f"{folder}/seg%06d.m4s"]
    else:
        segments = ["-hls_segment_filename", f"{folder}/seg%06d.ts"]
    cmd += [
        "-f", "hls",
        "-hls_time", str(settings.segment_seconds),
        "-hls_list_size", str(math.ceil(WINDOW_SECONDS / settings.segment_seconds)),
        "-hls_delete_threshold", "6",
        # temp_file: a segment gets its final name only when it is complete.
        "-hls_flags", "delete_segments+independent_segments+omit_endlist+temp_file",
        "-master_pl_name", MASTER,
        *segments,
        f"{folder}/{PLAYLIST}",
    ]  # fmt: skip
    return cmd


def _works(cmd: list[str]) -> bool:
    try:
        result = subprocess.run(
            cmd, check=False, stdin=subprocess.DEVNULL, capture_output=True, timeout=20,
            creationflags=_no_window(),
        )  # fmt: skip
    except (OSError, subprocess.TimeoutExpired):
        return False
    if result.returncode:
        log.debug("Probe failed: %s", result.stderr.decode(errors="replace")[-400:])
    return result.returncode == 0


def pick_encoder(ffmpeg: str, settings: Settings) -> str:
    """Return the first encoder that really encodes on this machine.

    `ffmpeg -encoders` lists what was compiled in, not what the hardware can do.
    """
    source = ["-f", "lavfi", "-i", f"testsrc2=size=1280x720:rate={settings.fps}"]
    for name in ENCODERS:
        cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", *source, *video_args(name, settings)]
        if _works([*cmd, "-frames:v", "10", "-f", "null", "-"]):
            return name
    raise EncoderError("No working H.264 encoder was found.")


def pick_capture(ffmpeg: str, settings: Settings, monitor: Monitor | None) -> str:
    if sys.platform != "win32":
        raise EncoderError("Screen capture is implemented for Windows only.")
    # Desktop Duplication reaches only the displays of the first graphics card.
    reachable = monitor is None or monitor.output is not None
    for kind in ("ddagrab", "gdigrab") if reachable else ("gdigrab",):
        source = capture_args(kind, settings, monitor)
        cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", *source]
        if _works([*cmd, "-frames:v", "2", "-f", "null", "-"]):
            return kind
    raise EncoderError("Windows did not allow the screen to be captured.")


class Encoder:
    """A running ffmpeg process that writes an HLS stream into `out_dir`."""

    def __init__(self, cmd: list[str], out_dir: Path, log_path: Path):
        self.playlist = out_dir / PLAYLIST
        self.log_path = log_path
        log.debug("Running %s", cmd)
        with open(log_path, "wb") as log_file:
            self._process = subprocess.Popen(
                cmd, stdin=subprocess.DEVNULL, stdout=log_file, stderr=log_file,
                creationflags=_no_window(),
            )  # fmt: skip

    @property
    def running(self) -> bool:
        return self._process.poll() is None

    def segments_ready(self) -> int:
        try:
            return self.playlist.read_text(encoding="utf-8").count("#EXTINF")
        except OSError:
            return 0

    def log_tail(self) -> str:
        try:
            text = self.log_path.read_text(encoding="utf-8", errors="replace").strip()
        except OSError:
            return ""
        return "\n".join(text.splitlines()[-5:])

    def stop(self) -> None:
        if self.running:
            self._process.terminate()
        try:
            self._process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self._process.kill()
            self._process.wait()
