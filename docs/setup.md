# Setup guide

[Українською](setup.uk.md)

## 1. Prepare the network

1. Turn on the TV and the TV box.
2. Connect the box and the PC to the **same network**. One may use a cable and the other
   Wi-Fi, as long as both use the same router. Guest networks often block this.
3. Open YouTube on a phone in that network and tap the Cast icon. If the TV box is listed,
   it has Chromecast built in and you can go on.

## 2. Install the program

1. Install [Python 3.11 or newer](https://www.python.org/downloads/).
2. Get the program: press **Code → Download ZIP** on GitHub and unpack it, or run
   `git clone https://github.com/VladBurda/ScreenSharingForChromecast.git`.
3. Open the folder in File Explorer, type `powershell` in the address bar and press Enter.
4. Run:

   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\install.ps1
   ```

A **Chromecast Screen Share** shortcut appears on the desktop and in the Start menu. Keep the
folder, because the program runs from it.

## 3. Share the screen

1. Double-click the shortcut.
2. If Windows Firewall asks about network access, **allow it**. Without it the TV box
   cannot fetch the picture.
3. The icon near the clock turns orange while connecting and red when the screen is on
   the TV.

To stop, start the shortcut again or click the icon near the clock.

## 4. Make it one click

Right-click the shortcut and choose **Pin to taskbar**. In Windows 11 this is under
**Show more options**. The button now starts and stops sharing.

## 5. Choose the screen, TV box and sound

Right-click the icon near the clock. If you do not see it, press the **^** arrow first.

- **TV box:** press *Search again*, then pick yours. Needed only when there are several.
- **Screen:** which monitor to share.
- **Share sound:** turn it off to send only the picture.
- **Mute this PC while sharing:** on by default, because the PC would play the same sound a few
  seconds before the TV. The sound comes back when sharing stops.

## If something does not work

| Problem | What to try |
| --- | --- |
| No TV box was found | Check that both devices are in the same network. Turn off the VPN. Restart the box |
| The TV box did not start the stream | Allow Python in Windows Firewall. If your home network is marked *Public*, set it to *Private*: Settings → Network & internet → your network |
| The picture stutters | Use 5 GHz Wi-Fi or a cable, or lower `bitrate_kbps` in the [settings](../README.md#settings) |
| No sound on the TV | Check that *Share sound* is on. After changing the sound device, stop and start again |
| The wrong monitor is shown | Choose another one under *Screen* |

These commands, run in the program folder, show what is wrong:

```powershell
.venv\Scripts\chromecast-share devices   # which TV boxes are visible
.venv\Scripts\chromecast-share screens   # which monitors can be shared
.venv\Scripts\chromecast-share check     # does screen capture work on this PC
```

Logs are in `%LOCALAPPDATA%\ChromecastScreenShare`.
