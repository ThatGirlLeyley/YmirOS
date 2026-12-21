# YmirOS Android skeleton

This folder holds the minimal Android project for the AYN Thor.

It has:
- one activity, `org.ymiros.thor.MainActivity`, that shows status and any
  firmware request from Cocoon;
- a `QemuLauncher` hook that will start QEMU later;
- a launcher entry so Android and Cocoon see YmirOS as an installed app.

It does not contain QEMU yet. It was not built or tested on a Thor here.

## Build

Needs JDK 17, Android SDK 34, and Gradle 8.7 or newer. Open `android/` in
Android Studio, or run:

```sh
cd android
gradle assembleDebug
```

## Cocoon

Import `../cocoon/ymiros-auroraos.json` as a custom platform in Cocoon.
Point the platform at the folder with `Aurora.firm` and choose YmirOS as the
player. Cocoon then starts `org.ymiros.thor/.MainActivity` with the firmware
URI.

Cocoon also shows YmirOS in the app drawer because of the normal launcher
entry.

## Next steps

1. Build QEMU for Android `arm64-v8a` with the Android NDK.
2. Add a JNI wrapper as `jniLibs/arm64-v8a/libymir_qemu.so`.
3. Start QEMU from `QemuLauncher` and show the AuroraOS screens on both Thor
   screens.
4. Map the Thor controls and touchscreen.
