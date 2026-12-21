# YmirOS Android app

This folder holds the Android app for the AYN Thor.

It has:
- one activity, `org.ymiros.thor.MainActivity`, that shows the AuroraOS top
  screen on the main display, accepts a firmware request from Cocoon, and runs
  the bundled QEMU binary;
- `QemuLauncher`, which runs QEMU with the firmware URI from Cocoon and an
  `aurora-sd.img` image;
- `QemuMonitor`, a small QMP client for the QEMU monitor socket;
- `BottomScreenPresentation`, which shows the AuroraOS bottom screen on the
  Thor lower display;
- a launcher entry so Android and Cocoon see YmirOS as an installed app.

QEMU runs with `-display none` and a QMP monitor on a local socket. The app
asks QEMU for screen dumps about 11 times a second and shows the top 400x240
part on the top screen and the bottom 320x240 part on the bottom screen. When
no second display is attached, the app shows both screens stacked on the main
display. If the lower screen is missing, the app also shows QEMU text output
on the status line.

The app was not tested on a Thor here.

## Build

Needs JDK 17, Android SDK 34, and the Android NDK r27 or newer for QEMU.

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
keeps only `arm64-v8a`.

## Run

Copy `aurora-sd.img` (see `scripts/make-sd.sh`) to the app's external files
folder on the Thor. With `adb`:

```sh
adb push aurora-sd.img /sdcard/Android/data/org.ymiros.thor/files/aurora-sd.img
```

If the image is missing, the app shows the path it expects. Start AuroraOS
from Cocoon with `Aurora.firm`, or press Start AuroraOS after Cocoon sent a
firmware request. QEMU uses these arguments:

```
-M nintendo3ds -accel tcg,thread=multi -kernel <Aurora.firm>
-drive file=<aurora-sd.img>,if=sd,format=raw -display none
-qmp unix:<cache>/qmp.sock,server=on,wait=off -serial none
```

Press Stop QEMU to end it. The Stop QEMU button is at the top left of the top
screen while QEMU runs.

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
  display. A touch in the top half maps like a top screen touch. A touch in
  the bottom half maps to the bottom panel.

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
| Touch screens | Stylus |

A keyboard also works for testing: A, S, X, Y, Q, W, Z, N, Enter, Delete, and
the arrow keys map to the same 3DS controls. R3, the volume keys, and the
Android Back button are not mapped to 3DS controls. Back leaves the app and
stops QEMU.

## Cocoon

Import `../cocoon/ymiros-auroraos.json` as a custom platform in Cocoon.
Point the platform at the folder with `Aurora.firm` and choose YmirOS as the
player. Cocoon then starts `org.ymiros.thor/.MainActivity` with the firmware
URI.

Cocoon also shows YmirOS in the app drawer because of the normal launcher
entry.

## Limits

- The frame path uses QMP `screendump` files, so the frame rate is about 11
  frames a second, not 60.
- Audio is not connected.
- The app was not tested on a Thor or an Android emulator here. Check the two
  screens, the Presentation window, and each control on a real Thor.
