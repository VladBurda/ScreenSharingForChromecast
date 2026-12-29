# Android app

[Українською](android.uk.md)

Shows the whole phone screen, with sound, on the TV. Nothing is installed on the TV box.

> Status: early version. Screen and sound capture are tested on Android emulators. A real
> phone together with a TV box has not been tried yet.

You need Android 10 or newer with Google Play services, and a phone in the same network as
the TV box.

## Install

1. Get `app-debug.apk`, or [build it](#build).
2. Open the file on the phone. Android asks whether this source may install apps: allow it.
   Play Protect may warn that it does not know the app.

## Share the screen

1. Open **Chromecast Screen Share** and tap **Share the screen**.
2. The first time, allow the recording of sound and notifications, and choose the TV box.
   Android has only one permission for all sound, so it mentions the microphone. The app
   captures what other apps play and never uses the microphone.
3. Confirm Android's question about sharing the screen. Android asks this every time, and no
   app can skip it.

The TV shows the picture after a few seconds and stays several seconds behind. To stop, use
the button in the app or in the notification, or press Back on the TV remote.

**Quick start:** open the quick settings panel, tap the pencil and add **Share to TV**. From
then on, one tap there and one confirmation start sharing with the last TV box.

## Good to know

- Everything on the screen is visible on the TV, including notifications and messages.
- Some apps forbid the capture of their picture or sound. Films in Netflix stay black, for
  example. Phone calls are never captured.
- **Mute this phone while sharing** sets the media volume to zero until sharing ends.
- The screen stays on while sharing, because newer Android versions end the capture when the
  phone is locked.
- The stream is plain HTTP under a random address inside your network, so share only in
  networks that you trust.

## When something does not work

| Problem | What to try |
| --- | --- |
| The TV box is not in the list | Check that both are in the same Wi-Fi network, not a guest one. Turn off VPN |
| The TV box did not play the picture | Turn off VPN and try again |
| No sound on the TV | Check that **Share sound** is on and the permission was granted. Try another app, and turn off **Mute this phone** |
| The picture stutters | Use 5 GHz Wi-Fi |

## Build

With JDK 17 or newer and the Android SDK:

```
cd android
./gradlew :app:assembleDebug
```

The result is `android/app/build/outputs/apk/debug/app-debug.apk`.

| Module | Content | Tests |
| --- | --- | --- |
| `stream` | fMP4 segments, HLS playlist, HTTP server. Plain Kotlin | `./gradlew :stream:test`, needs ffmpeg |
| `app` | Capture, encoders, Cast and user interface | `.github/scripts/android-capture-test.sh`, needs an emulator |
