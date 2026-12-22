# YmirOS Android app

This folder holds the Android app for the AYN Thor.

It has:
- one activity, `org.ymiros.thor.MainActivity`, that shows the AuroraOS top
  screen on the main display, accepts a firmware request from Cocoon, imports
  the SD image, and runs the bundled QEMU binary;
- `QemuLauncher`, which runs QEMU with the firmware URI from Cocoon and an
  `aurora-sd.img` image;
- `QemuMonitor`, a small QMP client for the QEMU monitor socket, used for
  gamepad keys and stylus events;
- `ScreenRenderer` and `src/main/jni/ymir_display.c`, the native display path
  that copies frames from a shared framebuffer file into the two Android
  Surfaces;
- `BottomScreenPresentation`, which shows the AuroraOS bottom screen on the
  Thor lower display;
- a launcher entry so Android and Cocoon see YmirOS as an installed app.

QEMU runs with `-display none` and writes both screens into a shared
framebuffer file named by the `YMIR_FB_PATH` environment variable
(`<cache>/fb.bin`). The machine patch publishes a new frame on every 60 Hz 3DS
VBlank. The app asks the native renderer for a frame on each display refresh,
so it follows the panel refresh rate: the Thor top screen runs at 120 Hz, and
the 120 Hz draw loop shows each 60 Hz guest frame twice. The native copy runs
only when the frame counter changes, so it does up to 60 copies a second
instead of the old QMP screen dump path at about 11 frames a second. The QMP
monitor is still used for input events only.

When no second display is attached, the app shows both screens stacked on the
main display.

The app was not tested on a Thor here.

## Build

Needs JDK 17, Android SDK 34, and the Android NDK r27.3.13750724 for QEMU and
for the native display library. Gradle builds the native display library with
`ndk-build` from `app/src/main/jni/Android.mk`.

1. Build QEMU for Android `arm64-v8a`:

   ```sh
   bash scripts/build-android-qemu.sh
   ```

2. Copy the QEMU binary into the app as a native library:

   ```sh
   mkdir -p android/app/src/main/jniLibs/arm64-v8a
   cp build/android-qemu/out/qemu-system-arm \
     android/app/src/main/jniLibs/arm64-v8a/libymir_qemu.so
   ```

3. Build the debug APK. Open `android/` in Android Studio, or run:

   ```sh
   cd android
   ./gradlew assembleDebug
   ```

   On Windows, run `gradlew.bat assembleDebug`. The debug APK is written to
   `app/build/outputs/apk/debug/app-debug.apk`.

The app ships QEMU as a native library (`libymir_qemu.so`) so Android extracts
it to the app's native library folder, where the app can run it. The build
keeps only `arm64-v8a`. The APK also holds `libymir_display.so`, the small
native display library.

## Run

The app needs `aurora-sd.img` (see `scripts/make-sd.sh`). To add it without
`adb`:

1. Copy `aurora-sd.img` to the Thor, for example to the Downloads folder.
2. Open YmirOS on the Thor and tap Import SD image.
3. Pick `aurora-sd.img` in the Android file picker. The app copies the file
   into its own files folder as `aurora-sd.img`.

When the image is missing, the app shows these steps and the folder it uses.
The import replaces an old image. Stop QEMU before you import.

You can also push the file with `adb`:

```sh
adb push aurora-sd.img /sdcard/Android/data/org.ymiros.thor/files/aurora-sd.img
```

Start AuroraOS
from Cocoon with `Aurora.firm`, or press Start AuroraOS after Cocoon sent a
firmware request. QEMU uses these arguments:

```
-M nintendo3ds -accel tcg,thread=multi -kernel <Aurora.firm>
-drive file=<aurora-sd.img>,if=sd,format=raw -display none
-qmp unix:<cache>/qmp.sock,server=on,wait=off -serial none
```

QEMU also gets `YMIR_FB_PATH=<cache>/fb.bin` in its environment. Press Stop
QEMU to end it. The Stop QEMU button is at the top left of the top screen
while QEMU runs.

## Shared framebuffer format

The file `<cache>/fb.bin` starts with a 64-byte header of 32-bit words:

| Offset | Value |
|--------|-------|
| 0 | magic `0x42464d59` ("YMFB") |
| 4 | version 1 |
| 8, 12 | top screen width 400, height 240 |
| 16, 20 | bottom screen width 320, height 240 |
| 24 | frame counter, +1 on every new frame |
| 28..63 | reserved, zero |

After the header comes the top screen (400x240) and then the bottom screen
(320x240), each as RGBA8888 bytes in memory order R, G, B, A. QEMU bumps the
frame counter after it writes a frame. The renderer copies a frame only when
the counter changes, and checks the counter again after the copy.

## Screens

- Top screen: 400x240 pixels from the 400x480 QEMU console, rows 0 to 239.
  It shows on the main Thor display in landscape.
- Bottom screen: 320x240 pixels from the QEMU console, columns 40 to 359 and
  rows 240 to 479. It shows on the Thor lower display through a
  `Presentation` window.
- Touch on the bottom screen goes to the 3DS stylus at the same point.
- Touch on the top screen also goes to the 3DS stylus, at the same relative
  point on the bottom screen.
- When no second display is attached, both screens show stacked on the main
  display.

## Controls

| Thor control | 3DS control |
|--------------|-------------|
| A, B, X, Y | A, B, X, Y |
| L1, R1 | L, R |
| L2, R2 (key or analog axis) | ZL, ZR |
| Start | START |
| Select | SELECT |
| D-pad (keys or hat axis) | D-pad |
| Left stick | Circle pad |
| Right stick | C-stick (New 3DS mode only) |
| L3 (left stick press) | HOME |
| R3 (right stick press) or F key | Toggle the FPS overlay |
| Touch screens | Stylus |

A keyboard also works for testing: A, S, X, Y, Q, W, Z, N, Enter, Delete, and
the arrow keys map to the same 3DS controls. R3 (or the F key) toggles a
small overlay in the top right corner. It shows frames posted to the top
screen and to the bottom screen per second, plus the QEMU frame counter, for
example `top 59.8 fps  bottom 59.8 fps  frame 1234`. The counter is word 24
of the shared framebuffer header. The volume keys and the Android Back
button are not mapped to 3DS controls. Back leaves the app and stops QEMU.

## Overlay

Press R3 (or F) while QEMU runs. A small black label appears in the top right
corner of the app window. It shows three numbers:

- top: frames copied and posted to the top screen in the last second;
- bottom: frames copied and posted to the bottom screen in the last second;
- frame: the frame counter from the QEMU shared framebuffer header.

The label updates once a second and stays hidden while it is off. It hides
again when QEMU stops.

## Cocoon

Import `../cocoon/ymiros-auroraos.json` as a custom platform in Cocoon.
Point the platform at the folder with `Aurora.firm` and choose YmirOS as the
player. Cocoon then starts `org.ymiros.thor/.MainActivity` with the firmware
URI.

Cocoon also shows YmirOS in the app drawer because of the normal launcher
entry.

## Limits

- Frames are copied on the CPU into the two Android Surfaces. The guest
  publishes frames at the 3DS 60 Hz VBlank, so the target is up to 60 new
  frames a second on both screens. The 120 Hz top panel refreshes at its own
  rate and shows each new frame twice. The real rate depends on the guest and
  on QEMU.
- Audio is not connected.
- The app was not tested on a Thor or an Android emulator here. Check the two
  screens, the Presentation window, the frame rate, and each control on a real
  Thor.
- The PC scripts do not set `YMIR_FB_PATH`, so the PC QEMU build still uses
  `-display none` with `aurora_run.py` screenshots as before.
