"""Silences the PC's own output while the TV plays the sound (Windows only)."""

from __future__ import annotations

import ctypes
from ctypes import POINTER, byref, c_int, c_uint32, c_void_p

from .com import RELEASE, Guid, call

_ENUMERATOR_CLASS = Guid.parse("bcde0395-e52f-467c-8e3d-c4579291692e")  # MMDeviceEnumerator
_ENUMERATOR = Guid.parse("a95664d2-9614-4f35-a746-de8db63617e6")  # IMMDeviceEnumerator
_ENDPOINT_VOLUME = Guid.parse("5cdf2c82-841e-4546-9722-0cf74078229a")  # IAudioEndpointVolume
# Positions in the COM method tables.
_GET_DEFAULT_ENDPOINT, _ACTIVATE, _SET_MUTE, _GET_MUTE = 4, 3, 14, 15
_CLSCTX_ALL, _APARTMENT_THREADED = 23, 2


def _check(result: int) -> None:
    if result < 0:
        raise OSError(f"Windows audio error {result & 0xFFFFFFFF:#010x}")


class OutputMute:
    """Mutes the default output device. Create, use and close it on one thread."""

    def __init__(self) -> None:
        self._ole = ctypes.WinDLL("ole32")
        self._initialised = self._ole.CoInitializeEx(None, _APARTMENT_THREADED) >= 0
        self._volume = c_void_p()
        self._changed = False
        try:
            self._open()
        except OSError:
            self.close()
            raise

    def _open(self) -> None:
        enumerator, device = c_void_p(), c_void_p()
        create = self._ole.CoCreateInstance
        create.restype = ctypes.c_long
        _check(
            create(
                byref(_ENUMERATOR_CLASS), None, _CLSCTX_ALL, byref(_ENUMERATOR), byref(enumerator)
            )
        )
        try:
            out = (POINTER(c_void_p), byref(device))
            # 0, 0: playback devices, the one used for ordinary sounds
            _check(call(enumerator, _GET_DEFAULT_ENDPOINT, (c_int, 0), (c_int, 0), out))
            out = (POINTER(c_void_p), byref(self._volume))
            iid = (POINTER(Guid), byref(_ENDPOINT_VOLUME))
            _check(call(device, _ACTIVATE, iid, (c_uint32, _CLSCTX_ALL), (c_void_p, None), out))
        finally:
            if device:
                call(device, RELEASE)
            call(enumerator, RELEASE)

    @property
    def muted(self) -> bool:
        value = c_int()
        _check(call(self._volume, _GET_MUTE, (POINTER(c_int), byref(value))))
        return bool(value.value)

    def _set(self, muted: bool) -> None:
        _check(call(self._volume, _SET_MUTE, (c_int, int(muted)), (c_void_p, None)))

    def mute(self) -> None:
        if not self.muted:  # somebody who muted the PC on purpose keeps it muted
            self._set(True)
            self._changed = True

    def close(self) -> None:
        """Undo mute() and let go of the device."""
        try:
            if self._changed:
                self._set(False)
                self._changed = False
        finally:
            if self._volume:
                call(self._volume, RELEASE)
                self._volume = c_void_p()
            if self._initialised:
                self._ole.CoUninitialize()
                self._initialised = False
