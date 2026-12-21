package org.ymiros.thor;

import android.app.Activity;
import android.net.Uri;

import java.io.File;

/**
 * Placeholder for the future QEMU bridge on the AYN Thor.
 *
 * When the Android QEMU build exists, ship its JNI wrapper as
 * libymir_qemu.so in jniLibs/arm64-v8a and start it from launch().
 */
final class QemuLauncher {
    private static final String LIBRARY_NAME = "ymir_qemu";

    private QemuLauncher() {
    }

    static boolean isBundled(Activity activity) {
        String libraryDir = activity.getApplicationInfo().nativeLibraryDir;
        if (libraryDir == null) {
            return false;
        }
        return new File(libraryDir, "lib" + LIBRARY_NAME + ".so").isFile();
    }

    static boolean launch(Activity activity, Uri firmwareUri) {
        if (!isBundled(activity)) {
            return false;
        }
        // TODO: load libymir_qemu.so and start qemu-system-arm with the
        // firmware URI and the AuroraOS SD image.
        return false;
    }
}
