# YmirOS Android app

This folder holds the minimal Android app for the AYN Thor.

It has:
- one activity, `org.ymiros.thor.MainActivity`, that shows status and any
  firmware request from Cocoon;
- `QemuLauncher`, which runs the bundled QEMU binary with `-version` and shows
  the output;
- a launcher entry so Android and Cocoon see YmirOS as an installed app.

The app does not start AuroraOS yet. It was not tested on a Thor here.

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

## Cocoon

Import `../cocoon/ymiros-auroraos.json` as a custom platform in Cocoon.
Point the platform at the folder with `Aurora.firm` and choose YmirOS as the
player. Cocoon then starts `org.ymiros.thor/.MainActivity` with the firmware
URI.

Cocoon also shows YmirOS in the app drawer because of the normal launcher
entry.

## Next steps

1. Pass the firmware URI and SD image to QEMU so AuroraOS starts.
2. Show the AuroraOS screens on both Thor screens.
3. Map the Thor controls and touchscreen.
