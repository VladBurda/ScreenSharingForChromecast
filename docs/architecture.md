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
4. Launch the default receiver and load the master playlist as `application/x-mpegURL`, with
   the stream type `BUFFERED`, no title, and `hlsSegmentFormat` and `hlsVideoSegmentFormat`
   set to `fmp4`.

Stream format: fMP4 segments of half a second, each starting with a key frame, H.264 without
B-frames at up to 1080p, and stereo AAC at 48 kHz. The master playlist names both codecs, and
the media playlist reaches back 20 seconds, further than the TV box lags behind.

These choices come from tests on a Mi Box 4, one run each. The delay is estimated from the
position that the box reports:

| Segments | Announced as | Delay | Sound |
| --- | --- | --- | --- |
| MPEG-TS | `LIVE`, with title | 9.9 s | no |
| MPEG-TS | `BUFFERED`, no title | 6.1 s | yes |
| fMP4 | `LIVE`, no title | 4.7 s | yes |
| fMP4 | `BUFFERED`, no title | 4.6 s | yes |

## Mobile versions

The contract above carries over. The Python code does not run in a mobile app, so capture
and the user interface have to be written natively.

| Part | Android, in `android/` | iOS, in `ios/` |
| --- | --- | --- |
| Screen | `ScreenCapture.kt`: `MediaProjection` | `ScreenCapture.swift`: ScreenCaptureKit |
| Sound | `SoundCapture.kt`: playback capture | `ScreenCapture.swift`: ScreenCaptureKit |
| Encoding | `MediaCodec` | `VideoEncoder.swift`, `SoundEncoder.swift`: VideoToolbox and AVFAudio |
| Finding and controlling the box | `TvPlayer.kt`: Google Cast SDK | `TvFinder.swift`, `TvPlayer.swift`: Google Cast SDK |
| HLS files and HTTP server | the `stream` module | the `ScreenStream` package |

On both systems the segments are written by our own code and stay in memory, so no ffmpeg is
needed. Both send a new picture only when the screen changes, so `FramePainter.kt` and
`ScreenFeed.swift` repeat the last one 30 times per second. Otherwise a still screen would stop
the stream.

iOS 27 is the oldest supported version, because it is the first one in which an app can capture
the whole screen by itself. Before that, the capture had to run in a separate broadcast
extension with tight memory limits, a way that Apple has since deprecated.
