# Architecture

| Module | Job | Depends on |
| --- | --- | --- |
| `encoder.py` | Captures the screen and writes H.264/AAC HLS with ffmpeg | Windows |
| `monitors.py` | Lists the displays | Windows |
| `audio.py` | Captures system sound and keeps it on the clock | Windows |
| `volume.py`, `com.py` | Silence the PC while the TV plays | Windows |
| `server.py` | Serves the HLS files | nothing |
| `cast.py` | Finds the box and tells it what to play | pychromecast |
| `session.py` | Runs the parts in order and cleans up | the modules above |
| `tray.py`, `single.py`, `cli.py` | User interface | Windows shell |

## The contract with the box

The box runs Google's Default Media Receiver, so there is no code of ours on it. Any
sender, on any platform, has to do the same four things:

1. Find `_googlecast._tcp` services with mDNS.
2. Serve a live HLS playlist over HTTP on the local network. Every response needs
   `Access-Control-Allow-Origin`, because the receiver is a web page.
3. Have at least three segments ready before asking the box to play.
4. Launch the default receiver and load the playlist as `application/x-mpegURL` with the
   stream type `LIVE`.

Stream format: MPEG-TS segments of half a second, each starting with a key frame, H.264 without
B-frames at up to 1080p, and stereo AAC at 48 kHz.

## Mobile versions

The contract above carries over. The Python code does not run in a mobile app, so capture
and the user interface have to be written natively.

| Part | Android | iOS |
| --- | --- | --- |
| Screen | `MediaProjection` | ReplayKit broadcast extension |
| Encoding | `MediaCodec` | VideoToolbox |
| Finding and controlling the box | Google Cast SDK | Google Cast SDK |
| HLS files and HTTP server | same behaviour as `server.py` | same behaviour as `server.py` |

iOS is the harder one, because screen capture runs in a separate extension process with
tight memory limits.
