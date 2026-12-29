# Chromecast Screen Share

[![tests](https://github.com/VladBurda/ScreenSharingforMiBox4/actions/workflows/tests.yml/badge.svg)](https://github.com/VladBurda/ScreenSharingforMiBox4/actions/workflows/tests.yml)

Share the whole Windows screen, with sound, to a TV over Wi-Fi. Click the taskbar button
to start and click it again to stop. Nothing has to be installed on the TV box, because
the program uses the Chromecast (Google Cast) receiver that is already built into it.

**Setup guide: [English](docs/setup.md) · [Українською](docs/setup.uk.md)**

> Status: early version. A Mi Box 4 has accepted the stream in a first test. Smooth
> playback and sound on a real TV are still being checked.

## Supported devices

The program is made for any device with Google Cast, also called Chromecast built-in:

- **Xiaomi:** Mi Box 4 and Mi Box S, Xiaomi TV Box S, Mi TV Stick
- **Google:** Chromecast, Chromecast with Google TV, Google TV Streamer
- **NVIDIA:** Shield TV
- **TVs with Android TV or Google TV:** many models by Sony, Philips, TCL, Hisense and others

Only the Mi Box 4 has been tried so far. Reports about other devices are welcome.

It does not work with devices without Google Cast, such as Apple TV. Some Xiaomi boxes made
for the Chinese market lack it too. A quick check: if YouTube on your phone offers the
device in its Cast menu, it should work here.

## Quick start

You need Windows 10 or 11 and [Python 3.11+](https://www.python.org/downloads/).

```powershell
git clone https://github.com/VladBurda/ScreenSharingforMiBox4.git
cd ScreenSharingforMiBox4
powershell -ExecutionPolicy Bypass -File scripts\install.ps1
```

Then start **Chromecast Screen Share** from the desktop. The [setup guide](docs/setup.md)
covers the firewall, the taskbar button and what to do when something does not work.

## Use

| Action | Result |
| --- | --- |
| Click the taskbar button | Starts sharing |
| Click it again, or click the tray icon | Stops or resumes sharing |
| Press Back or Home on the TV remote | Stops sharing |
| Right-click the tray icon | Everything in one menu: start or stop, TV box, screen, sound, exit |

With several monitors the main one is shared until you choose another. A change made while
sharing reconnects the TV box, which takes a few seconds.

The tray icon is grey when idle, orange while connecting and red while sharing.

Expect a delay of several seconds. Picture and sound are delayed together, so films and
presentations work well and games do not.

## How it works

```mermaid
flowchart LR
    Screen --> ffmpeg
    Sound[System sound] --> Feeder[Audio feeder] --> ffmpeg
    ffmpeg -->|H.264 + AAC, HLS| Server[HTTP server]
    Server -->|Wi-Fi| Box[TV box]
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

`%LOCALAPPDATA%\ChromecastScreenShare\settings.json` is created when you change something in
the menu. You can also create it yourself with only the fields you need:

| Field | Default | Meaning |
| --- | --- | --- |
| `device` | `""` | Name of the TV box. Needed only when there are several |
| `host` | `""` | IP address of the TV box, if the search does not find it |
| `fps` | `30` | Frames per second |
| `max_height` | `1080` | Larger screens are scaled down to this height |
| `bitrate_kbps` | `8000` | Lower it if the picture stutters |
| `monitor` | `""` | Display to share, as listed by `chromecast-share screens`. Empty means the main one |
| `segment_seconds` | `1.0` | Length of one piece of video. `0.5` lowers the delay a little |
| `live_delay` | `0` | Experimental: seconds the TV stays behind the newest piece. `0` lets the TV decide |
| `audio` | `true` | Share the system sound |
| `mute_pc` | `true` | Silence the PC while the TV plays its sound |
| `audio_offset_ms` | `0` | Raise it if the sound is ahead of the picture |

## Development

```
pip install -e .[dev]
pytest
```

## Licence

[MIT](LICENSE). Chromecast and Google Cast are trademarks of Google LLC. This project is not
affiliated with Google.
