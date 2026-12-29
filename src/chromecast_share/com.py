"""Just enough COM to call a few Windows interfaces with ctypes."""

from __future__ import annotations

import ctypes
import uuid

RELEASE = 2  # position of IUnknown::Release in every method table


class Guid(ctypes.Structure):
    _fields_ = [
        ("a", ctypes.c_uint32),
        ("b", ctypes.c_uint16),
        ("c", ctypes.c_uint16),
        ("d", ctypes.c_ubyte * 8),
    ]

    @classmethod
    def parse(cls, text: str) -> Guid:
        return cls.from_buffer_copy(uuid.UUID(text).bytes_le)


def call(obj: ctypes.c_void_p, index: int, *args: tuple) -> int:
    """Call COM method number `index`; `args` are (type, value) pairs."""
    table = ctypes.cast(obj, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents
    types = [t for t, _ in args]
    method = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, *types)(table[index])
    return method(obj, *(v for _, v in args))
