"""One running copy. A second launch passes its request to the first and exits.

This is what makes the pinned taskbar button a switch: click to share, click to stop.
"""

from __future__ import annotations

import socket
import threading
from collections.abc import Callable

PORT = 47654  # loopback only
_TOGGLE = b"chromecast_share toggle\n"


def send_toggle(port: int = PORT) -> bool:
    """Ask the running copy to switch. Returns False when there is none."""
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=1) as sock:
            sock.sendall(_TOGGLE)
            return sock.recv(2) == b"ok"
    except OSError:
        return False


def listen(on_toggle: Callable[[], None], port: int = PORT) -> socket.socket:
    """Become the running copy. Raises OSError when the port is taken."""
    # Windows lets two sockets share a port with SO_REUSEADDR, so it is not used here.
    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        server.bind(("127.0.0.1", port))
        server.listen()
    except OSError:
        server.close()
        raise

    def serve() -> None:
        while True:
            try:
                conn, _ = server.accept()
            except OSError:
                return  # closed
            with conn:
                try:
                    conn.settimeout(1)
                    if conn.recv(64) == _TOGGLE:
                        conn.sendall(b"ok")
                        on_toggle()
                except OSError:
                    pass

    threading.Thread(target=serve, name="single-instance", daemon=True).start()
    return server
