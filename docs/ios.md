# iPhone and iPad app

[Українською](ios.uk.md)

Shows the whole iPhone screen, with sound, on the TV. Nothing is installed on the TV box.

> Status: early version. The stream is tested on a Mac and the app starts in the simulator.
> Capture on a real iPhone together with a TV box has not been tried yet.

You need iOS 27, which runs on iPhone 11 and newer, and a phone in the same network as the TV
box.

## Install from Windows

The app is not in the App Store. A free Apple ID is enough, but Apple then lets the app run for
7 days only. After that, install it again in the same way. The settings stay.

1. Get `ChromecastScreenShare.ipa`: open the newest green run of the
   [ios workflow](https://github.com/VladBurda/ScreenSharingForChromecast/actions/workflows/ios.yml),
   download **ipa** and unzip it once. You have to be signed in to GitHub.
2. Install [Sideloadly](https://sideloadly.io), and iTunes and iCloud from the links on that
   page. The versions from the Microsoft Store do not work with it.
3. Connect the iPhone with a cable, unlock it and tap **Trust**.
4. Drag the `.ipa` file into Sideloadly, enter your Apple ID and click **Start**. Sideloadly is
   not made by Apple or by this project. If you prefer not to give it your main Apple ID, create
   a separate one.
5. On the iPhone, turn on **Settings → Privacy & Security → Developer Mode** and restart.
6. In **Settings → General → VPN & Device Management**, tap your Apple ID and trust it.

## Share the screen

1. Open **Screen Share**. The first time, allow access to the local network. Without it the app
   cannot find the TV box.
2. Choose the TV box and tap **Share the screen**.
3. Confirm the system's question. iOS asks this every time, and no app can skip it.

You can now open any other app. The TV shows the picture after a few seconds and stays several
seconds behind. To stop, use the button in the app or iOS's own recording indicator, or press
Back on the TV remote.

**Quick start:** the Shortcuts app has the action **Show the screen on the TV**. Put it on the
home screen, or on the Action button in **Settings → Action Button**.

## Good to know

- Everything on the screen is visible on the TV, including notifications and messages.
- iOS ends the capture when the screen locks. For long pauses, set **Settings → Display &
  Brightness → Auto-Lock** to **Never** for the time being.
- Some apps forbid the capture of their picture or sound. Films in Netflix stay black, for
  example. Calls are sent without sound.
- The iPhone keeps playing the sound itself.
- The stream is plain HTTP under a random address inside your network, so share only in
  networks that you trust.

## When something does not work

| Problem | What to try |
| --- | --- |
| The TV box is not in the list | Check that both are in the same Wi-Fi network, not a guest one, and that local network access is allowed. Turn off VPN |
| The TV box did not play the picture | Turn off VPN and try again |
| The app no longer opens | The 7 days are over. Install it again |
| The picture stutters | Use 5 GHz Wi-Fi |

## Build

On a Mac with Xcode 27 and [XcodeGen](https://github.com/yonaskolb/XcodeGen):

```
cd ios
xcodegen generate
open ChromecastShare.xcodeproj
```

| Folder | Content | Tests |
| --- | --- | --- |
| `ScreenStream` | Encoders, fMP4 segments, HLS playlist, HTTP server | `swift test --package-path ScreenStream`, needs ffmpeg |
| `App` | Capture, Cast and user interface | The workflow starts it in the simulator |
