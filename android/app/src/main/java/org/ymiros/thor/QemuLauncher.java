package org.ymiros.thor;

import android.app.Activity;
import android.content.ContentResolver;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Starts the bundled QEMU binary on the AYN Thor.
 *
 * The Android QEMU build is shipped as jniLibs/arm64-v8a/libymir_qemu.so, so
 * Android extracts it to nativeLibraryDir. The app can then run that file.
 */
final class QemuLauncher {
    private static final String LIBRARY_NAME = "ymir_qemu";
    private static final String FIRMWARE_NAME = "Aurora.firm";
    private static final String SD_IMAGE_NAME = "aurora-sd.img";

    interface Listener {
        void onOutput(String text);
    }

    private static Process process;

    private QemuLauncher() {
    }

    static File binaryFile(Activity activity) {
        String libraryDir = activity.getApplicationInfo().nativeLibraryDir;
        if (libraryDir == null) {
            return null;
        }
        return new File(libraryDir, "lib" + LIBRARY_NAME + ".so");
    }

    static boolean isBundled(Activity activity) {
        File binary = binaryFile(activity);
        return binary != null && binary.isFile();
    }

    static boolean isRunning() {
        Process current = process;
        return current != null && current.isAlive();
    }

    static void stop() {
        Process current = process;
        if (current != null) {
            current.destroy();
        }
    }

    /**
     * Folder where the app looks for aurora-sd.img. It also shows this path
     * when the file is missing.
     */
    static String sdImagePath(Activity activity) {
        File external = activity.getExternalFilesDir(null);
        File dir = external != null ? external : activity.getFilesDir();
        return new File(dir, SD_IMAGE_NAME).getAbsolutePath();
    }

    private static File sdImageFile(Activity activity) {
        File external = activity.getExternalFilesDir(null);
        if (external != null) {
            File file = new File(external, SD_IMAGE_NAME);
            if (file.isFile()) {
                return file;
            }
        }
        File file = new File(activity.getFilesDir(), SD_IMAGE_NAME);
        if (file.isFile()) {
            return file;
        }
        return null;
    }

    /**
     * Runs QEMU with the firmware and SD image, and sends its output lines to
     * the listener. Call this off the main thread. Returns a final status
     * text, or null when nothing was started.
     */
    static String launch(Activity activity, Uri firmwareUri, Listener listener) {
        File binary = binaryFile(activity);
        if (binary == null || !binary.isFile()) {
            return "QEMU is not bundled in this APK.";
        }
        if (firmwareUri == null) {
            return "No firmware. Open YmirOS from Cocoon with Aurora.firm.";
        }
        File sdImage = sdImageFile(activity);
        if (sdImage == null) {
            return "SD image not found.\nCopy aurora-sd.img to:\n"
                    + sdImagePath(activity);
        }
        Process current = null;
        try {
            File firmware = new File(activity.getCacheDir(), FIRMWARE_NAME);
            copyFirmware(activity, firmwareUri, firmware);

            List<String> command = new ArrayList<>();
            command.add(binary.getAbsolutePath());
            command.add("-M");
            command.add("nintendo3ds");
            command.add("-accel");
            command.add("tcg,thread=multi");
            command.add("-kernel");
            command.add(firmware.getAbsolutePath());
            command.add("-drive");
            command.add("file=" + sdImage.getAbsolutePath() + ",if=sd,format=raw");
            command.add("-display");
            command.add("none");
            command.add("-monitor");
            command.add("none");
            command.add("-serial");
            command.add("none");

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            current = builder.start();
            process = current;

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (listener != null) {
                        listener.onOutput(line + "\n");
                    }
                }
            }
            int code = current.waitFor();
            return "QEMU exited with code " + code + ".";
        } catch (Exception error) {
            if (current != null) {
                current.destroy();
            }
            String message = error.getMessage();
            return "Could not start QEMU: " + (message == null ? error.toString() : message);
        } finally {
            if (process == current) {
                process = null;
            }
        }
    }

    private static void copyFirmware(Activity activity, Uri uri, File target) throws Exception {
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            File source = new File(uri.getPath());
            if (source.isFile()) {
                try (InputStream in = new FileInputStream(source)) {
                    copyStream(in, target);
                }
                return;
            }
        }
        ContentResolver resolver = activity.getContentResolver();
        InputStream in = resolver.openInputStream(uri);
        if (in == null) {
            throw new Exception("cannot open firmware: " + uri);
        }
        try (in) {
            copyStream(in, target);
        }
    }

    private static void copyStream(InputStream in, File target) throws Exception {
        try (OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) > 0) {
                out.write(buffer, 0, count);
            }
        }
    }
}
