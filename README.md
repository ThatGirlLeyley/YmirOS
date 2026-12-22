# YmirOS

YmirOS is an emulator project. It runs **AuroraOS** on a PC with QEMU, so you can
test AuroraOS without a Nintendo 3DS.

YmirOS is based on:

- the `nintendo3ds` machine from [ios3ds](https://github.com/devilAPI/ios3ds)
- QEMU 10.2.4 (`qemu-system-arm`)
- AuroraOS Beta 9 v0.1.8-Pulsar release files

This repository holds the local YmirOS patches, a run script, SD image helper,
and proof screenshots. It does not copy the ios3ds or QEMU sources; the setup
script clones them and applies the patches. It also has a minimal Android app
skeleton for the AYN Thor.

## Goal: the AYN Thor

YmirOS will be an emulator of sorts for the AYN Thor, a dual-screen Android
handheld. On the Thor, the plan is to use Cocoon as the home launcher. Cocoon
is an Android frontend for handhelds where you pick the emulator for each game.
YmirOS will sit inside Cocoon next to the other emulators. You pick YmirOS in
Cocoon, and it starts AuroraOS on the two screens with the Thor's controls.

Today YmirOS runs AuroraOS Beta 9 v0.1.8-Pulsar in QEMU on a PC and was tested
with Tetris. The Android app in `android/` builds an APK with QEMU and has code
to show AuroraOS on both Thor screens through a native shared-framebuffer
renderer and map the Thor controls and touchscreens. The app was not tested on
a Thor here. Audio is not done.

## Current status

| Area | Status |
|------|--------|
| Boot menu (Start / Power / Settings) | Works. Press A on Start. |
| First-boot wizard (language, network, details, account, personal) | Works. Use D-pad, A, START. |
| Home Menu | Works. Shows app tiles from `SD:/Aurora/Apps`. |
| Launching an app (tested with `Games/Tetris.BIN`) | Works. |
| Game input (D-pad left/right, A rotate, Up drop) | Works. |
| Touchscreen | QEMU has a stylus model (ADC touch panel). The Android app maps Thor touches to it. Not tested on a Thor here. |
| Bottom screen in an app that draws only the top | Keeps the last launcher card ("Launch app / Loading..."), same as the documented AuroraOS behavior. |
| AYN Thor Android app | Debug APK builds for arm64-v8a with QEMU as `libymir_qemu.so` and the native display renderer as `libymir_display.so`. QEMU publishes both screens to a shared framebuffer on every 60 Hz 3DS VBlank; the app copies them to the top screen and to the lower screen through a Presentation. The draw loop follows the panel refresh rate (the Thor top screen is 120 Hz), so the 120 Hz top panel shows each 60 Hz guest frame twice. The app also maps the Thor gamepad and touchscreens, and imports `aurora-sd.img` with the Android file picker. Not tested on a Thor here. |

Key map used by the QEMU monitor `sendkey`: `a` = A, `s` = B, `x` = X,
`y` = Y, `q` = L, `w` = R, `ret` = START, `backspace` = SELECT, `left` /
`right` / `up` / `down` = D-pad.

## How the emulator runs AuroraOS

AuroraOS starts from `Aurora.firm`, which shows its own boot menu. Selecting
Start loads `AURORAOS.BIN` and `assets.pak` from the FAT32 SD image.

The screen stayed on "Almost ready..." without the local patches. The cause:

- AuroraOS draws into FCRAM back buffers and posts a GPU present to its ARM11
  GPU service through the shared block at `0x233C0000`.
- Before drawing, it probes vertical blank sync through the GIC pending bit
  (`GICD_ISPENDR`) for IRQ 42/43, without enabling or targeting those IRQs.
- QEMU's ARM11 MPCore GIC model did not set the pending bit for a disabled or
  untargeted interrupt. The probe timed out, and the ARM9 spin limit expired
  before the ARM11 probe finished. The later present command was acknowledged
  but never executed, so VRAM stayed on the loader frame.

The patches fix this and add the Android display path:

- `patches/ios3ds-nintendo3ds.patch`:
  - `tmio_load_read_block`: sets `STAT0_DATAEND` when the last block enters the
    FIFO, so AuroraOS's CMD6 reply does not hang the SD driver.
  - `ctr_vblank`: pulses the PDC interrupt line to the GIC once per frame, so
    the pending bit can be cleared and seen again.
  - Shared framebuffer: when the `YMIR_FB_PATH` environment variable is set,
    the machine writes the top 400x240 and bottom 320x240 screens as RGBA8888
    into that file on every 60 Hz VBlank and bumps a frame counter. The PC
    scripts do not set this variable, so PC behavior does not change.
- `patches/qemu-arm_gic.patch`:
  - `gic_set_irq_11mpcore`: a raised input line sets the pending bit even when
    the IRQ is disabled or has no CPU target.

## Files

- `patches/ios3ds-nintendo3ds.patch` - changes to the ios3ds machine model.
- `patches/qemu-arm_gic.patch` - change to QEMU's ARM11 MPCore GIC model.
- `aurora_run.py` - starts QEMU headless, sends keys, takes PNG screenshots.
- `scripts/setup.sh` - clones ios3ds + QEMU, applies the patches, builds.
- `scripts/make-sd.sh` - builds the FAT32 `aurora-sd.img` image.
- `screenshots/` - proof images from the QEMU runs (resized to half size).
- `android/` - Android app for the AYN Thor.
- `cocoon/ymiros-auroraos.json` - Cocoon custom platform that lists YmirOS as a
  player.

## Build

Needs a Linux host with git, gcc, ninja, meson, python3, pkg-config, and the
usual QEMU build packages (glib2, pixman, zlib, libslirp dependencies). The
ios3ds build script lets QEMU fetch or use a local slirp.

```sh
bash scripts/setup.sh
```

This creates `ios3ds/`, builds `ios3ds/build/qemu/b/qemu-system-arm`, applies
the YmirOS patches, and rebuilds. If you built QEMU with a local sysroot, set
`YMIR_SYSROOT_LIB` to its library folder when you run `aurora_run.py`.

## Firmware and SD image

Download the AuroraOS Beta 9 v0.1.8 release files. Put `Aurora.firm` in
`aurora/` and put `AURORAOS.BIN` and `assets.pak` in a firmware folder. Then:

```sh
sudo apt install dosfstools mtools   # Debian/Ubuntu
bash scripts/make-sd.sh /path/to/firmware ./aurora-sd.img
```

Small FAT32 images can also be handled with `mcopy` without root. To add the
sample game, pass `Games/Tetris.BIN` from the AuroraOS source tree:

```sh
bash scripts/make-sd.sh /path/to/firmware ./aurora-sd.img /path/to/AuroraOS/Games/Tetris.BIN
```

## Run

```sh
# boot to the boot menu and press A (Start) at 10 s, take a screenshot at 19 s
python3 aurora_run.py --out out --time 21 --keys "10:a" --shots "12,19"

# boot, launch Tetris at 17 s, move left and drop, then take screenshots
python3 aurora_run.py --out out --time 30 \
  --keys "10:a,17:a,23:left,26:up" --shots "16,25,28"
```

Useful options: `--qemu`, `--firm`, `--sd`, `--time`, `--keys`, `--shots`,
`--hmp`, `--trace`. Screenshots are saved as `out/screen_<time>s.png`.

## AYN Thor app

The `android/` folder holds an Android project for the AYN Thor. It accepts a
firmware request from Cocoon and runs the bundled QEMU binary with the
firmware and `aurora-sd.img` from `QemuLauncher`. QEMU runs with
`-display none`, a QMP monitor on a local socket for input, and a shared
framebuffer file in the app cache. Every VBlank, QEMU writes the top 400x240
screen and the bottom 320x240 screen into that file. The app's native display
library (`libymir_display.so`) maps the file and copies frames into the top
screen on the main display and into the bottom screen on the Thor lower
display through a Presentation. The draw loop follows the panel refresh rate:
the Thor top screen runs at 120 Hz, and the native copy runs once per new
60 Hz guest frame. With no lower display, the app shows both screens stacked
on the main display. R3 (or the F key) toggles a small overlay that shows the
frames posted to the top screen and to the bottom screen per second, plus
the QEMU frame counter.

The Thor gamepad maps to the 3DS buttons, D-pad, ZL/ZR, START, SELECT and the
circle pad. The left stick moves the circle pad, the right stick moves the
C-stick, and L3 is HOME. Touches on the bottom screen go to the 3DS stylus.
Touches on the top screen go to the stylus at the same relative point on the
bottom screen. The app was not tested on a Thor here. See
[android/README.md](android/README.md) for the full control table, the shared
framebuffer format, and limits.

To add the SD image without `adb`, copy `aurora-sd.img` to the Thor, open
YmirOS, tap Import SD image, and pick the file in the Android file picker.
The app copies it into its files folder. When the image is missing, the app
shows these steps and the folder it uses. You can also push the file:

```sh
adb push aurora-sd.img /sdcard/Android/data/org.ymiros.thor/files/aurora-sd.img
```

Cocoon: import `cocoon/ymiros-auroraos.json` as a custom platform, point it at
the folder with `Aurora.firm`, and choose YmirOS as the player. Cocoon starts
`org.ymiros.thor/.MainActivity` with the firmware URI. YmirOS also shows in the
app drawer because it has a normal launcher entry.

Build needs JDK 17, Android SDK 34, and the Android NDK 27.3.13750724 for QEMU
and the native display library. First build QEMU and copy the binary into the
app as a native library:

```sh
bash scripts/build-android-qemu.sh
mkdir -p android/app/src/main/jniLibs/arm64-v8a
cp build/android-qemu/out/qemu-system-arm \
  android/app/src/main/jniLibs/arm64-v8a/libymir_qemu.so
```

Then build the APK. The project includes the Gradle wrapper (Gradle 8.7), so
you do not need Gradle or Android Studio. Open `android/` in Android Studio,
or run:

```sh
cd android
./gradlew assembleDebug
```

On Windows, run `gradlew.bat assembleDebug`. The debug APK is written to
`app/build/outputs/apk/debug/app-debug.apk`.

## License

The project follows the ios3ds license: GNU GPL v3 (see `LICENSE`). The QEMU
changes in `patches/qemu-arm_gic.patch` are for QEMU, which is GPL-2.0-or-later.
AuroraOS and ios3ds remain the work of their authors.
