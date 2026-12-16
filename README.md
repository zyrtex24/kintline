# Kintline

**A strip for the broken edge.** Some phones end up with a permanent coloured line down the screen
(a failed display column, often after heat or a bad update). Kintline moves the whole Android
screen over so it starts just past the line. The narrow part on the other side becomes a black
strip with a clock, battery, your notifications and quick buttons.

```
┌──┬┬─────────────────┐
│20││                 │   strip    the line    the whole OS, moved over
│54││   your apps,    │   ─────    ────────    ─────────────────────────
│  ││   unchanged     │   clock      ││        home screen, apps, lock
│ ‹││                 │   buttons    ││        screen, keyboard: all of
│ ○││                 │   messages   ││        it lives right of the line
│ ⏻││                 │
└──┴┴─────────────────┘
```
<p align="center">
  <img src="docs/media/kintline.svg" alt="kintline" width="560">
</p>


- Works on the **whole OS**: home screen, apps, lock screen, notifications, keyboard.
- **Left, right, top or bottom** edge, and one line or several lines side by side.
- Taps line up exactly, and back swipes from the far edge still work.
- Strip background: **black, your pictures, or a vertical video** (cropped to fit, plays on wake).
- Keyboard **Compact** (stays beside the strip) or **Full** (screen widens while you type).
- **Safe by design.** Hold the power symbol on the strip to turn it off. The screen comes back by
  itself if Kintline stops, crashes or the phone shuts down.
- **No data collection**, no network use, no ads, no third-party libraries.

Package: `com.poelys.kintline` · Android 11 (API 30) or newer · Licence: Apache 2.0

---

## Setup

### 1. Install

Install the APK from Actions (login to github first) and open **Kintline**.

### 2. Start the engine (root required)

This fork of Kintline **requires** Root. The engine uses privileged Android display and input APIs, and
connects to the app through a local abstract Unix-domain socket. USB debugging, wireless debugging or
ADB will **not** work due to SELinux enforcements.

1. Make sure your device is rooted and has a root manager such as Magisk or KernelSU installed.
2. Tap **GET ROOT ACCESS** to request root, If nothing happens, either your phone is not rooted
   or you need to manually allow it from your manager app.
3. Tap **START**. The engine starts and the app's status changes to **ENGINE ON**.
4. Flip the **ENABLE SIDEBAR** toggle, the Calibration screen opens on first launch, once calibrated it starts without
   needing another calibration.

### 3. (Re)Calibrate

Tap **Recalibrate** (or **Calibrate** if first time). The screen goes back to its normal size and shows two markers:

1. Pick the edge your line is near: **Left**, **Right**, **Top** or **Bottom**.
2. Drag the **white** marker onto the **first** column of the line and the **orange** marker onto
   the **last** one. For a single thin line, put both on it. For several lines next to each other,
   put white on the first line and orange on the last.
3. Use **−** and **+** to move a marker one pixel at a time until it sits exactly on the line.
4. Tap **Save**.

Everything between the screen edge and the orange marker becomes the strip, and the OS starts on
the very next pixel.

### 4. Make it yours (optional, recommended)

- **Notifications and messages:** Turn it on and allow notification access. App icons and the latest message appear on the strip. Tap an icon to show its message; tap the message to open the app, opens the notification page if possible, fallback to app home page if not.
- **Buttons:** Back, Home, Recent apps, Notifications, Quick settings, Screenshot, Flashlight,
  Play/pause, Volume, Lock screen.
- **Media Controls:** Control music playback without opening notification panel or the player app.
- **Background:** Pictures or vertical videos, cropped to the strip. *Darken* keeps text readable,
  and *Part shown* picks which slice of the picture or video you see.
- **Keyboard:** Compact or Full.
- **Colors:** Six built-in presets, HEX color code & HSL sliders for custom colors, and 12 custom preset slots to save your custom colors. Green matches most lines.
- *And more...*

---

## Turning it off and staying safe

| What you want | How |
|---|---|
| Turn the strip off now | Hold the **power symbol** at the end of the strip for about a second |
| Turn it off from the app | The **ENABLE SIDEBAR** switch |
| Stop the engine completely | App → **STOP** |
| Restore the screen if sidebar isn't visible but screen is narrowed | Use **STOP** in Kintline; the engine runs its recovery journal, if the engine is off, start it and stop again. |

Kintline restores the normal screen by itself:

- when you turn it off (animated),
- when the engine stops for any reason, including a crash or being killed. A small guardian
  script runs right after the engine exits and undoes every change it made,
- when the phone shuts down or reboots,
- the next time you start the engine, if anything was ever left behind.

The engine changes only three things, all undone as above:

- the display size (`wm size`),
- where the picture is drawn on the panel,
- the width of the back-swipe area on the edge away from the strip.

It does not touch system files, needs no unlocking (if using temproot exploits), and an uninstall leaves nothing behind.

If the phone loses power while the strip is on, it may boot with the screen narrowed and centred.
Open Kintline and start the engine; its recovery journal restores the display state. The
app warns you if it detects that the screen is still narrowed.

---

## Heat and battery

The line on many of these screens came from heat, so Kintline is built to stay cool:

- The strip is **mostly black**. On OLED, black pixels are switched off and draw no power.
  Pictures and videos start darkened.
- The strip is redrawn only when something changes (the minute, a notification, a tap). Nothing
  is redrawn while the screen is off.
- Videos use the **hardware decoder** and play **once each time the screen turns on**, then stop.
  Looping is opt-in.
- **Heat guard.** If Android reports the phone getting warm, Kintline stops videos and the
  message rotation until it cools down.
- The engine waits on touch events and checks the screen state a few times a second, less often
  while the screen is off. It does no constant drawing.

---

## Privacy

Kintline collects **nothing**: no accounts, analytics, crash reporting, ads or tracking, and no
cloud backup (backup is turned off). Notifications are shown on the strip and held in memory only.
Pictures and videos are copied into Kintline's own folder on the phone.

The app does not request `INTERNET` permission. The app and engine communicate through a local
abstract Unix-domain socket; no network server or localhost TCP connection is opened. This
connection requires the engine to run with root privileges. See [PRIVACY.md](PRIVACY.md).

---

## How it works

Root is required for the privileged display and input operations. Kintline is split in two:

- **The engine** (`app/src/main/java/com/poelys/kintline/engine`) runs as root via `app_process`,
  from a copy of the APK. It:
  - sets the display's logical size to *screen minus strip* (`wm size`);
  - sets the display projection in SurfaceFlinger so the OS is drawn 1:1 next to the line instead
    of centred. Input is mapped through the same transform, so taps land exactly;
  - draws the strip on its own top-level layer, plus an optional child layer for video;
  - reads the touchscreen (read-only) to handle the strip's taps. It also replays the few gestures
    that start in the band Android's touch filter would drop, which keeps the far edge usable;
  - widens Android's back-swipe zone on the far edge to make up for that band;
  - writes an undo file before each change, which the guardian script runs when the engine exits.
- **The app** (`app/src/main/java/com/poelys/kintline/app`) handles settings, calibration and
  drawing the strip's content (clock, notifications, buttons). It sends the picture to the engine
  through the local abstract Unix-domain socket.

`shared/` holds the config file format and the small wire protocol both sides use.

---

## Troubleshooting

- **"Engine not running"** after a restart: check that root access is still granted to Kintline,
  then tap **Start with Root**. Automatic startup also requires **Strip on** and a saved calibration.
- **Taps are a little off:** calibrate again and check the markers with − and +.
- **Back swipe from the far edge:** Kintline widens the back zone on that edge automatically.
  If it still feels hard, raise *Settings → Display → Navigation bar → Back sensitivity*.
- **Strip looks wrong after changing screen resolution:** it rescales automatically. If not,
  turn the strip off and on.
- **Engine log:** `adb shell cat /data/local/tmp/kintline-engine.log`.

Tested on a Galaxy S23 Ultra (One UI, Android 17) & Moto Edge 50 Fusion (Hello UI, Android 15). Other phones with gestural navigation should
work. Reports and fixes are welcome.

## Licence

Apache License 2.0. See [LICENSE](LICENSE).
