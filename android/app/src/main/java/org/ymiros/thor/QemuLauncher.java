package org.ymiros.thor;

import android.app.Activity;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Starts the bundled QEMU binary on the AYN Thor.
 *
 * The Android QEMU build is shipped as jniLibs/arm64-v8a/libymir_qemu.so, so
 * Android extracts it to nativeLibraryDir. The app can then run that file.
 */
final class QemuLauncher {
    private static final String LIBRARY_NAME = "ymir_qemu";
    private static final long TIMEOUT_SECONDS = 20;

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

    /**
     * Runs QEMU with -version and returns the text to show.
     *
     * Call this off the main thread. Returns null if QEMU is not bundled.
     * firmwareUri is not used yet; the next step is to pass it to QEMU.
     */
    static String launch(Activity activity, Uri firmwareUri) {
        File binary = binaryFile(activity);
        if (binary == null || !binary.isFile()) {
            return null;
        }
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(binary.getAbsolutePath(), "-version");
            builder.redirectErrorStream(true);
            process = builder.start();
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "QEMU did not finish in " + TIMEOUT_SECONDS + " seconds.";
            }
            String output = readOutput(process.getInputStream()).trim();
            int code = process.exitValue();
            if (output.isEmpty()) {
                return "QEMU exit code: " + code;
            }
            return "QEMU exit code: " + code + "\n" + output;
        } catch (Exception error) {
            if (process != null) {
                process.destroy();
            }
            String message = error.getMessage();
            return "Could not start QEMU: " + (message == null ? error.toString() : message);
        }
    }

    private static String readOutput(InputStream stream) throws Exception {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line).append('\n');
            }
        }
        return text.toString();
    }
}
