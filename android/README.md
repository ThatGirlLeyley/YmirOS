# YmirOS Android app

This folder holds the minimal Android app for the AYN Thor.

It has:
- one activity, `org.ymiros.thor.MainActivity`, that shows status and any
  firmware request from Cocoon;
- `QemuLauncher`, which runs the bundled QEMU binary with the firmware URI
  from Cocoon and an `aurora-sd.img` image, and shows QEMU's text output;
- a launcher entry so Android and Cocoon see YmirOS as an installed app.

QEMU runs with `-display none`, so AuroraOS draws no picture on the Thor yet.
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
-drive file=<aurora-sd.img>,if=sd,format=raw -display none -monitor none
-serial none
```

QEMU's text output and exit code show on the status line. Press Stop QEMU to
end it.

## Cocoon

Import `../cocoon/ymiros-auroraos.json` as a custom platform in Cocoon.
Point the platform at the folder with `Aurora.firm` and choose YmirOS as the
player. Cocoon then starts `org.ymiros.thor/.MainActivity` with the firmware
URI.

Cocoon also shows YmirOS in the app drawer because of the normal launcher
entry.

## Next steps

1. Show the AuroraOS screens on both Thor screens.
2. Map the Thor controls and touchscreen.
