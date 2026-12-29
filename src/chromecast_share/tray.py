"""The tray icon. Launching the program starts sharing; launching it again stops."""

from __future__ import annotations

import logging
import threading

import pystray
from PIL import Image, ImageDraw

from . import single
from .cast import list_devices
from .config import Settings, app_dir
from .monitors import choose_monitor, list_monitors
from .session import Session, State

log = logging.getLogger(__name__)

COLORS = {State.IDLE: "#8a8f98", State.STARTING: "#f0a020", State.LIVE: "#e5383b"}


def draw_icon(state: State, size: int = 64) -> Image.Image:
    image = Image.new("RGBA", (size, size))
    draw = ImageDraw.Draw(image)
    unit = size / 64
    box = [4 * unit, 10 * unit, 60 * unit, 46 * unit]
    draw.rounded_rectangle(box, radius=6 * unit, fill=COLORS[state])
    draw.polygon(
        [(26 * unit, 19 * unit), (26 * unit, 37 * unit), (42 * unit, 28 * unit)], fill="white"
    )
    draw.rounded_rectangle(
        [20 * unit, 51 * unit, 44 * unit, 56 * unit], radius=2 * unit, fill=COLORS[state]
    )
    return image


class TrayApp:
    def __init__(self) -> None:
        self.settings = Settings.load()
        self.session = Session(self._changed)
        self.devices: list[str] = [self.settings.device] if self.settings.device else []
        self.icon = pystray.Icon(
            "chromecast-share", draw_icon(State.IDLE), "Chromecast Screen Share", self._menu()
        )

    def _menu(self) -> pystray.Menu:
        item, menu = pystray.MenuItem, pystray.Menu
        return menu(
            item(
                lambda _: "Share the screen" if self.session.state is State.IDLE else "Stop",
                lambda: self.toggle(),
                default=True,
            ),
            item("TV box", menu(self._device_items)),
            item("Screen", menu(self._monitor_items)),
            item(
                "Share sound", lambda: self._toggle_audio(), checked=lambda _: self.settings.audio
            ),
            item(
                "Mute this PC while sharing",
                lambda: self._toggle_mute(),
                checked=lambda _: self.settings.mute_pc,
                enabled=lambda _: self.settings.audio,
            ),
            menu.SEPARATOR,
            item("Exit", lambda: self.quit()),
        )

    def _device_items(self):
        for name in self.devices:
            yield pystray.MenuItem(
                name,
                lambda _icon, item: self._select(item.text),
                checked=lambda item: item.text == self.settings.device,
                radio=True,
            )
        yield pystray.MenuItem("Search again", lambda: self._search_async())

    def _monitor_items(self):
        monitors = list_monitors()
        current = choose_monitor(monitors, self.settings.monitor)
        for monitor in monitors:
            yield pystray.MenuItem(
                monitor.label,
                self._monitor_action(monitor.id),
                checked=lambda _, chosen=monitor == current: chosen,
                radio=True,
            )

    def _monitor_action(self, monitor_id: str):
        def select() -> None:
            self.settings.monitor = monitor_id
            self._apply()

        return select

    def _apply(self) -> None:
        """Save the settings and, while sharing, reconnect with them."""
        self.settings.save()
        self.icon.update_menu()
        threading.Thread(
            target=self.session.restart, args=(self.settings,), name="restart", daemon=True
        ).start()

    def toggle(self) -> None:
        self.session.toggle(self.settings)

    def _toggle_audio(self) -> None:
        self.settings.audio = not self.settings.audio
        self._apply()

    def _toggle_mute(self) -> None:
        self.settings.mute_pc = not self.settings.mute_pc
        self._apply()

    def _select(self, name: str) -> None:
        self.settings.device = name
        self._apply()

    def _search_async(self) -> None:
        threading.Thread(target=self._search, name="search", daemon=True).start()

    def _search(self) -> None:
        try:
            self.devices = sorted(d.name for d in list_devices(self.settings.host))
        except Exception:
            log.exception("Search failed")
            self.devices = []
        self.icon.update_menu()
        if not self.devices:
            self._notify("No TV box was found in this network.")

    def _notify(self, message: str) -> None:
        try:
            self.icon.notify(message[:250], "Chromecast Screen Share")
        except Exception:  # a missing notification must never stop the stream
            log.exception("Notification failed")

    def _changed(self, state: State, message: str) -> None:
        self.icon.icon = draw_icon(state)
        self.icon.title = f"Chromecast Screen Share: {message or state.value}"[:127]
        self.icon.update_menu()
        if message and state is not State.STARTING:
            self._notify(message)
        if state is State.IDLE and "choose one" in message:
            self._search_async()

    def quit(self) -> None:
        self.session.stop(wait=True)
        self.icon.stop()

    def run(self) -> None:
        def ready(icon) -> None:
            icon.visible = True
            self.toggle()

        self.icon.run(setup=ready)


def main() -> None:
    app_dir().mkdir(parents=True, exist_ok=True)
    logging.basicConfig(
        filename=app_dir() / "chromecast-share.log",
        filemode="w",
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    if single.send_toggle():
        return
    app = TrayApp()
    listener = single.listen(app.toggle)
    try:
        app.run()
    finally:
        listener.close()


if __name__ == "__main__":
    main()
