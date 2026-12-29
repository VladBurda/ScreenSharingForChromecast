"""The displays of this PC and how each capture method addresses them (Windows only).

ffmpeg's ddagrab takes the DXGI output number on the first graphics card, which is not
the number shown in Windows settings. DXGI itself is asked, so that the right display
is captured, including on laptops where a second card drives an external monitor.
"""

from __future__ import annotations

import ctypes
import logging
import sys
from dataclasses import dataclass

from .com import RELEASE, Guid, call

log = logging.getLogger(__name__)


@dataclass(frozen=True)
class Monitor:
    id: str  # Windows device name, such as \\.\DISPLAY1
    x: int
    y: int
    width: int
    height: int
    output: int | None  # DXGI output on the first graphics card, None on any other card

    @property
    def primary(self) -> bool:
        return self.x == 0 and self.y == 0  # Windows puts the main display at the origin

    @property
    def label(self) -> str:
        number = self.id.rpartition("DISPLAY")[2] or self.id
        main = ", main" if self.primary else ""
        return f"Screen {number} ({self.width}x{self.height}{main})"


def choose_monitor(monitors: list[Monitor], wanted: str) -> Monitor | None:
    """The display called `wanted`; the main one when it is unset or unplugged."""
    for monitor in monitors:
        if wanted and monitor.id == wanted:
            return monitor
    return next((m for m in monitors if m.primary), monitors[0] if monitors else None)


def list_monitors() -> list[Monitor]:
    if sys.platform != "win32":
        return []
    user32 = ctypes.windll.user32
    # Without this Windows reports scaled sizes instead of real pixels.
    set_context = user32.SetThreadDpiAwarenessContext
    set_context.restype = ctypes.c_void_p
    set_context.argtypes = [ctypes.c_void_p]
    previous = set_context(ctypes.c_void_p(-4))  # per monitor, version 2
    try:
        return sorted(_dxgi_monitors(), key=lambda m: (not m.primary, m.id))
    except OSError:
        log.exception("Could not list the displays")
        return []
    finally:
        if previous:
            set_context(previous)


class _OutputDesc(ctypes.Structure):
    _fields_ = [
        ("name", ctypes.c_wchar * 32),
        ("left", ctypes.c_int32),
        ("top", ctypes.c_int32),
        ("right", ctypes.c_int32),
        ("bottom", ctypes.c_int32),
        ("attached", ctypes.c_int32),
        ("rotation", ctypes.c_uint32),
        ("handle", ctypes.c_void_p),
    ]


_FACTORY1 = Guid.parse("770aae78-f26f-4dba-a829-253c83d1b387")  # IDXGIFactory1
# Positions in the COM method tables.
_ENUM_OUTPUTS, _GET_DESC, _ENUM_ADAPTERS1 = 7, 7, 12


def _children(parent: ctypes.c_void_p, method: int):
    """Yield what a DXGI Enum... method returns, releasing each object afterwards."""
    index = 0
    while True:
        child = ctypes.c_void_p()
        out = (ctypes.POINTER(ctypes.c_void_p), ctypes.byref(child))
        if call(parent, method, (ctypes.c_uint, index), out) < 0:
            return  # DXGI_ERROR_NOT_FOUND: past the last one
        try:
            yield index, child
        finally:
            call(child, RELEASE)
        index += 1


def _dxgi_monitors() -> list[Monitor]:
    factory = ctypes.c_void_p()
    # OleDLL turns a failed call into OSError.
    ctypes.OleDLL("dxgi").CreateDXGIFactory1(ctypes.byref(_FACTORY1), ctypes.byref(factory))
    found = []
    try:
        for card, adapter in _children(factory, _ENUM_ADAPTERS1):
            for number, output in _children(adapter, _ENUM_OUTPUTS):
                desc = _OutputDesc()
                ref = (ctypes.POINTER(_OutputDesc), ctypes.byref(desc))
                if call(output, _GET_DESC, ref) < 0 or not desc.attached:
                    continue
                found.append(
                    Monitor(
                        desc.name,
                        desc.left,
                        desc.top,
                        desc.right - desc.left,
                        desc.bottom - desc.top,
                        number if card == 0 else None,
                    )
                )
    finally:
        call(factory, RELEASE)
    return found
