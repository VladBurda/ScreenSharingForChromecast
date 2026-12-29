"""A small HTTP server that hands the HLS files to the TV box."""

from __future__ import annotations

import re
import secrets
import socket
import threading
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

CONTENT_TYPES = {".m3u8": "application/x-mpegURL", ".ts": "video/mp2t"}
_FILE_NAME = re.compile(r"[A-Za-z0-9]+\.(m3u8|ts)")


def local_ip_for(host: str) -> str:
    """The address of this PC on the network that leads to `host`."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.connect((host, 9))  # UDP: picks a route, sends nothing
        return sock.getsockname()[0]


def with_live_delay(playlist: bytes, seconds: float) -> bytes:
    """Ask the player to stay `seconds` behind the newest segment.

    Players otherwise keep three target durations of distance, and a target duration
    cannot be shorter than one second. ffmpeg has no option for either tag.
    """
    head, newline, rest = playlist.partition(b"\n")
    if head.strip() != b"#EXTM3U":
        return playlist
    tags = (
        f"#EXT-X-SERVER-CONTROL:HOLD-BACK={seconds:.3f}\n"
        f"#EXT-X-START:TIME-OFFSET=-{seconds:.3f},PRECISE=YES\n"
    )
    return head + newline + tags.encode() + rest


class StreamServer:
    """Serves one directory under a random path.

    The screen is visible to whoever can read the stream, so the URL contains a
    secret that is new for every session and only goes to the chosen box.
    """

    def __init__(self, directory: Path, bind: str, live_delay: float = 0.0):
        self.token = secrets.token_urlsafe(16)
        prefix = f"/{self.token}/"

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"
            timeout = 30

            def _respond(self, send_body: bool) -> None:
                path = self.path.split("?", 1)[0]
                name = path.removeprefix(prefix)
                body = None
                if path.startswith(prefix) and _FILE_NAME.fullmatch(name):
                    try:
                        body = (directory / name).read_bytes()
                        if live_delay > 0 and name.endswith(".m3u8"):
                            body = with_live_delay(body, live_delay)
                    except OSError:
                        pass
                self.send_response(HTTPStatus.OK if body is not None else HTTPStatus.NOT_FOUND)
                # The Cast receiver is a web page and may read the stream only with CORS.
                self.send_header("Access-Control-Allow-Origin", "*")
                self.send_header("Content-Length", str(len(body or b"")))
                if body is not None:
                    self.send_header("Content-Type", CONTENT_TYPES[Path(name).suffix])
                    self.send_header("Cache-Control", "no-store")
                self.end_headers()
                if send_body and body:
                    self.wfile.write(body)

            def do_GET(self) -> None:
                self._respond(send_body=True)

            def do_HEAD(self) -> None:
                self._respond(send_body=False)

            def do_OPTIONS(self) -> None:
                self.send_response(HTTPStatus.NO_CONTENT)
                self.send_header("Access-Control-Allow-Origin", "*")
                self.send_header("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
                self.send_header("Access-Control-Allow-Headers", "*")
                self.end_headers()

            def log_message(self, *args) -> None:
                pass  # request lines contain the token

        class Server(ThreadingHTTPServer):
            daemon_threads = True

            def handle_error(self, request, client_address) -> None:
                pass  # the box drops connections all the time; nothing to report

        self._server = Server((bind, 0), Handler)
        self._bind = bind
        self._thread = threading.Thread(
            target=self._server.serve_forever, name="hls-server", daemon=True
        )

    def url(self, name: str) -> str:
        return f"http://{self._bind}:{self._server.server_port}/{self.token}/{name}"

    def start(self) -> None:
        self._thread.start()

    def stop(self) -> None:
        if self._thread.is_alive():
            self._server.shutdown()
        self._server.server_close()
