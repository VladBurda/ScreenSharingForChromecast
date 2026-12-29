# MiBoxCast

[![tests](https://github.com/VladBurda/ScreenSharingforMiBox4/actions/workflows/tests.yml/badge.svg)](https://github.com/VladBurda/ScreenSharingforMiBox4/actions/workflows/tests.yml)

Share the whole Windows screen, with sound, to a Mi Box over Wi-Fi. Click the taskbar
button to start and click it again to stop. Nothing has to be installed on the box,
because the program uses the Google Cast receiver that is built into Android TV.

> Status: early version. Capture, encoding and streaming are covered by automated tests.
> Playback on a real Mi Box 4 has not been confirmed yet.

## Requirements

- Windows 10 or 11 and [Python 3.11+](https://www.python.org/downloads/)
- A TV box with Google Cast (Chromecast built-in), in the same network as the PC

Some Mi Box models made for the Chinese market have no Google Cast. If your phone offers
the box in the Cast menu of YouTube, it will work here too.

## Install

```powershell
git clone https://github.com/VladBurda/ScreenSharingforMiBox4.git
cd ScreenSharingforMiBox4
powershell -ExecutionPolicy Bypass -File scripts\install.ps1
```

This creates a **MiBoxCast** shortcut on the desktop and in the Start menu. To get the
one-click button, right-click the shortcut and choose **Pin to taskbar**.

On the first start Windows Firewall asks about network access. Allow **private networks**,
otherwise the box cannot fetch the picture.

## Use

| Action | Result |
| --- | --- |
| Click the taskbar button | Starts sharing |
| Click it again, or click the tray icon | Stops or resumes sharing |
| Press Back or Home on the TV remote | Stops sharing |
| Right-click the tray icon | Choose the box, switch sound off, exit |

The tray icon is grey when idle, orange while connecting and red while sharing.

Expect a delay of several seconds. Picture and sound are delayed together, so films and
presentations work well and games do not.

## How it works

```mermaid
flowchart LR
    Screen --> ffmpeg
    Sound[System sound] --> Feeder[Audio feeder] --> ffmpeg
    ffmpeg -->|H.264 + AAC, HLS| Server[HTTP server]
    Server -->|Wi-Fi| Box[Mi Box]
    Cast[Cast client] -->|play this URL| Box
```

- **Screen:** Desktop Duplication, with GDI capture as a fallback.
- **Encoding:** the first of NVENC, Quick Sync, AMF and x264 that works on the PC.
- **Sound:** WASAPI loopback. Windows sends no data while nothing is playing, so the feeder
  fills the gaps with silence to keep sound and picture together.
- **Privacy:** the stream stays in the local network, under a random address that changes
  every session. It is plain HTTP, so use it only in networks you trust.

[docs/architecture.md](docs/architecture.md) describes the modules and what an Android or
iOS version can reuse.

## Settings

`%LOCALAPPDATA%\MiBoxCast\settings.json` is created when you change something in the menu.
You can also create it yourself with only the fields you need:

| Field | Default | Meaning |
| --- | --- | --- |
| `device` | `""` | Name of the box. Needed only when there are several |
| `host` | `""` | IP address of the box, if the search does not find it |
| `fps` | `30` | Frames per second |
| `max_height` | `1080` | Larger screens are scaled down to this height |
| `bitrate_kbps` | `8000` | Lower it if the picture stutters |
| `monitor` | `0` | Which display to share |
| `audio` | `true` | Share the system sound |
| `audio_offset_ms` | `0` | Raise it if the sound is ahead of the picture |

## Troubleshooting

```powershell
.venv\Scripts\miboxcast devices   # which boxes are visible
.venv\Scripts\miboxcast check     # does capture work on this PC
.venv\Scripts\miboxcast -v share  # share from the console with a detailed log
```

Logs are in `%LOCALAPPDATA%\MiBoxCast`. If you change the default sound device while
sharing, stop and start again.

## Development

```
pip install -e .[dev]
pytest
```

## Licence

[MIT](LICENSE)
