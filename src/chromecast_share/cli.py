"""Command line entry point, mostly for setup and troubleshooting."""

from __future__ import annotations

import argparse
import logging
import threading

from .cast import list_devices
from .config import Settings
from .monitors import list_monitors
from .session import Session, State, Stream


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="chromecast-share", description=__doc__)
    parser.add_argument("-v", "--verbose", action="store_true")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("devices", help="list the TV boxes in this network")
    share = commands.add_parser("share", help="share the screen until Ctrl+C")
    share.add_argument("--device", help="name of the TV box")
    share.add_argument("--no-audio", action="store_true")
    commands.add_parser("screens", help="list the displays of this PC")
    commands.add_parser("check", help="test screen and sound capture without a TV box")
    args = parser.parse_args(argv)

    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.INFO)
    settings = Settings.load()

    if args.command == "devices":
        devices = list_devices(settings.host)
        for device in devices:
            print(f"{device.name}  ({device.model}, {device.host})")
        if not devices:
            print("Nothing found. Is the TV box on and in the same network?")
        return 0 if devices else 1

    if args.command == "screens":
        for monitor in list_monitors():
            print(f"{monitor.id}  {monitor.label}")
        return 0

    if args.command == "check":
        stream = Stream(settings, "127.0.0.1")
        try:
            stream.wait_ready(threading.Event())
        finally:
            stream.stop()
        print("Screen capture works.")
        return 0

    if args.device:
        settings.device = args.device
    if args.no_audio:
        settings.audio = False
    last = [""]

    def report(state: State, message: str) -> None:
        last[0] = message
        print(message or state.value, flush=True)

    session = Session(report)
    session.start(settings)
    try:
        while not session.wait(0.5):  # short waits keep Ctrl+C working on Windows
            pass
    except KeyboardInterrupt:
        session.stop(wait=True)
        return 0
    return 0 if last[0] == "Stopped on the TV" else 1
