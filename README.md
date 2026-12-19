# Air Pen

**Turn your Galaxy's S Pen into an air mouse.** Hold the pen button and wave the pen to move a cursor across the screen, press to tap, flick to swipe. It works across the whole phone, including TikTok, Instagram, Pinterest, YouTube and the browser.

<p>
  <img src="docs/screen-setup.png" width="260" alt="Setup screen">
  <img src="docs/screen-settings.png" width="260" alt="Settings screen">
</p>

## Which phones

Air Pen needs an S Pen **with Bluetooth** (the pen that supports Samsung's *Air actions*):

| Works | Doesn't work |
|---|---|
| Galaxy S22 Ultra, S23 Ultra, S24 Ultra | Galaxy S25 Ultra, S26 Ultra and newer (Samsung removed Bluetooth from the pen) |
| Galaxy Note10 / Note10+, Note20 / Note20 Ultra | Galaxy S21 Ultra (its pen has no Bluetooth) |
| Galaxy Tab S with a Bluetooth S Pen | Non-Samsung phones |

Tested on a Galaxy S23 Ultra with Android 17.

## Controls

| Pen | What happens |
|---|---|
| Short press | Tap where the cursor is |
| Hold and move | Move the cursor (🔵 cursor mode) |
| Hold still for ~0.6 s | Switch between cursor mode and 🩷 scroll mode (the phone vibrates) |
| Hold, flick, release | Swipe in that direction (scroll mode). Flick up = next video |
| Put the pen in the slot | The cursor hides until you take the pen out |

## Install

1. Download `airpen.apk` from [Releases](../../releases) and open it. Android will ask you to allow installing apps from your browser or file manager.
2. Open **Air Pen** and follow the three setup steps:
   1. **Bluetooth access**, so the app can receive the pen's motion.
   2. **Accessibility service**: find **Air Pen Cursor** and turn it on. If the switch is greyed out, go to *Settings → Apps → Air Pen → ⋮ → Allow restricted settings* and try again.
   3. **S Pen**: take the pen out of the slot.
3. **Turn off Samsung's pen gestures** so they don't fire together with Air Pen. Tap *Open S Pen settings* in the app, tap the words **Air actions** (keep its switch **on**, otherwise the pen disconnects), then set **Press and hold Pen button** and every **Anywhere action** to *None*.

If swipes go the wrong way, run **Swipe calibration** in the app: 3 flicks in each direction, about 30 seconds.

## Known limitations

- **Notification shade:** Samsung closes the shade whenever the pen button is pressed, and an app can't prevent that. Use your finger there.
- The pen only sends motion **while its button is held**, which is a limit of the pen itself. That's why moving the cursor means hold and move.
- Motion arrives over Bluetooth about 25 times a second, so the cursor is smoothed and trails the pen slightly. The *Smoothness* slider trades smoothness for lag.

## How it works

The S Pen streams its motion to Samsung's system service over Bluetooth LE. Air Pen opens its own connection to the already-paired pen and listens to the same notifications. Each packet is `[0xF0, n, (0x0F, dx:int16, dy:int16, seq) × n]`, and a separate packet reports the button state. The app is an accessibility service that:

- draws the cursor as an overlay and moves it once per screen frame towards the target position, which gives smoothing and mouse-like acceleration;
- performs taps and swipes with `dispatchGesture`;
- picks the swipe direction from the **end** of the flick (the "snap"), because a flick starts with a wind-up in the opposite direction;
- hides itself when Samsung broadcasts that the pen went back into the slot.

Air Pen doesn't read the screen content, needs no internet permission and collects no data.

## Build from source

You need JDK 17 and the Android SDK (`build-tools;36.0.0`, `platforms;android-36`). Gradle isn't needed:

```bash
./build.sh                      # → airpen.apk, signed with a local debug key
adb install -r airpen.apk
RELEASE=1 ./build.sh            # release build, signed with ~/airpen-release.jks (asks for the password)
```

`build.sh` runs `aapt2 → javac → d8 → zipalign → apksigner` and takes a few seconds.

## License

[MIT](LICENSE). Not affiliated with or endorsed by Samsung. *Galaxy* and *S Pen* are trademarks of Samsung Electronics.
