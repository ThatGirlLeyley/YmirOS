package org.ymiros.thor;

import android.app.Activity;
import android.content.ContentResolver;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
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
 *
 * QEMU runs headless. It writes both screens into a shared framebuffer file
 * named by YMIR_FB_PATH, and the app reads key and stylus events back through
 * a QMP monitor on a local socket.
 */
final class QemuLauncher {
    static final int DISPLAY_WIDTH = 400;
    static final int DISPLAY_HEIGHT = 480;
    static final int TOP_HEIGHT = 240;
    static final int BOTTOM_X = 40;
    static final int BOTTOM_WIDTH = 320;
    static final int BOTTOM_HEIGHT = 240;

    private static final String LIBRARY_NAME = "ymir_qemu";
    private static final String FIRMWARE_NAME = "Aurora.firm";
    private static final String SD_IMAGE_NAME = "aurora-sd.img";
    private static final String QMP_SOCKET_NAME = "qmp.sock";
    private static final String FRAMEBUFFER_NAME = "fb.bin";

    interface Listener {
        void onOutput(String text);

        default void onFrame(int[] pixels, int width, int height) {
        }
    }

    private static volatile Process process;
    private static volatile QemuMonitor monitor;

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
        return new File(sdImageDir(activity), SD_IMAGE_NAME).getAbsolutePath();
    }

    private static File sdImageDir(Activity activity) {
        File external = activity.getExternalFilesDir(null);
        return external != null ? external : activity.getFilesDir();
    }

    /** Shared framebuffer file that QEMU writes on every VBlank. */
    static String framebufferPath(Activity activity) {
        return new File(activity.getCacheDir(), FRAMEBUFFER_NAME).getAbsolutePath();
    }

    static File sdImageFile(Activity activity) {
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
     * Runs QEMU with the firmware and SD image and sends its output lines to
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
            return "SD image not found.\nTap Import SD image in the app, or copy"
                    + " aurora-sd.img to:\n" + sdImagePath(activity);
        }
        File socketFile = new File(activity.getCacheDir(), QMP_SOCKET_NAME);
        File framebufferFile = new File(activity.getCacheDir(), FRAMEBUFFER_NAME);
        deleteFile(socketFile);
        deleteFile(framebufferFile);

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
            command.add("-qmp");
            command.add("unix:" + socketFile.getAbsolutePath() + ",server=on,wait=off");
            command.add("-serial");
            command.add("none");

            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            builder.environment().put("YMIR_FB_PATH", framebufferFile.getAbsolutePath());
            current = builder.start();
            process = current;

            QemuMonitor qmp = connectMonitor(current, listener, socketFile);
            if (qmp != null) {
                monitor = qmp;
            }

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
            QemuMonitor qmp = monitor;
            monitor = null;
            if (qmp != null) {
                qmp.close();
            }
            deleteFile(socketFile);
        }
    }

    private static QemuMonitor connectMonitor(Process current, Listener listener,
                                               File socketFile) {
        long deadline = System.currentTimeMillis() + 20000;
        while (System.currentTimeMillis() < deadline && current.isAlive()) {
            if (socketFile.exists()) {
                try {
                    return QemuMonitor.connect(socketFile.getAbsolutePath());
                } catch (IOException error) {
                    sleepQuietly(100);
                }
            } else {
                sleepQuietly(50);
            }
        }
        if (listener != null) {
            listener.onOutput("Control link failed: QEMU monitor did not open.\n");
        }
        return null;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static void deleteFile(File file) {
        if (file != null && file.exists()) {
            // The result does not matter; a stale socket or frame is harmless.
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    // --- Input events via QMP input-send-event -----------------------------

    static void sendKey(String qcode, boolean down) {
        QemuMonitor qmp = monitor;
        if (qmp == null) {
            return;
        }
        try {
            JSONObject key = new JSONObject();
            key.put("type", "qcode");
            key.put("data", qcode);
            JSONObject data = new JSONObject();
            data.put("key", key);
            data.put("down", down);
            JSONObject event = new JSONObject();
            event.put("type", "key");
            event.put("data", data);
            sendEvents(qmp, new JSONArray().put(event));
        } catch (JSONException ignored) {
        }
    }

    /** Stylus down at a pixel of the 320x240 bottom panel. */
    static void stylusDown(int bottomX, int bottomY) {
        QemuMonitor qmp = monitor;
        if (qmp == null) {
            return;
        }
        try {
            JSONArray events = new JSONArray();
            events.put(absEvent("x", absXForBottom(bottomX)));
            events.put(absEvent("y", absYForBottom(bottomY)));
            events.put(buttonEvent(true));
            sendEvents(qmp, events);
        } catch (JSONException ignored) {
        }
    }

    /** Stylus move on the bottom panel. */
    static void stylusMove(int bottomX, int bottomY) {
        QemuMonitor qmp = monitor;
        if (qmp == null) {
            return;
        }
        try {
            JSONArray events = new JSONArray();
            events.put(absEvent("x", absXForBottom(bottomX)));
            events.put(absEvent("y", absYForBottom(bottomY)));
            sendEvents(qmp, events);
        } catch (JSONException ignored) {
        }
    }

    static void stylusUp() {
        QemuMonitor qmp = monitor;
        if (qmp == null) {
            return;
        }
        try {
            JSONArray events = new JSONArray();
            events.put(buttonEvent(false));
            sendEvents(qmp, events);
        } catch (JSONException ignored) {
        }
    }

    private static int absXForBottom(int bottomX) {
        int x = BOTTOM_X + clamp(bottomX, 0, BOTTOM_WIDTH - 1);
        return (x * 32768 + DISPLAY_WIDTH - 1) / DISPLAY_WIDTH;
    }

    private static int absYForBottom(int bottomY) {
        int y = TOP_HEIGHT + clamp(bottomY, 0, BOTTOM_HEIGHT - 1);
        return (y * 32768 + DISPLAY_HEIGHT - 1) / DISPLAY_HEIGHT;
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static JSONObject absEvent(String axis, int value) throws JSONException {
        JSONObject data = new JSONObject();
        data.put("axis", axis);
        data.put("value", clamp(value, 0, 32767));
        JSONObject event = new JSONObject();
        event.put("type", "abs");
        event.put("data", data);
        return event;
    }

    private static JSONObject buttonEvent(boolean down) throws JSONException {
        JSONObject data = new JSONObject();
        data.put("button", "left");
        data.put("down", down);
        JSONObject event = new JSONObject();
        event.put("type", "btn");
        event.put("data", data);
        return event;
    }

    private static void sendEvents(QemuMonitor qmp, JSONArray events) {
        try {
            JSONObject arguments = new JSONObject();
            arguments.put("events", events);
            qmp.send("input-send-event", arguments);
        } catch (JSONException ignored) {
        }
    }

    // --- SD image import ----------------------------------------------------

    /** Copies the picked file over the app's aurora-sd.img. Run off the main thread. */
    static void importSdImage(Activity activity, Uri uri) throws IOException {
        File dir = sdImageDir(activity);
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create folder " + dir.getAbsolutePath());
        }
        File target = new File(dir, SD_IMAGE_NAME);
        File temp = new File(dir, SD_IMAGE_NAME + ".part");
        InputStream in = null;
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            File source = new File(uri.getPath());
            if (source.isFile()) {
                in = new FileInputStream(source);
            }
        }
        if (in == null) {
            ContentResolver resolver = activity.getContentResolver();
            in = resolver.openInputStream(uri);
        }
        if (in == null) {
            throw new IOException("cannot open " + uri);
        }
        final InputStream input = in;
        try (InputStream source = input; OutputStream out = new FileOutputStream(temp)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = source.read(buffer)) > 0) {
                out.write(buffer, 0, count);
            }
        } catch (IOException error) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            throw error;
        }
        if (!temp.renameTo(target)) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            if (!temp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
                throw new IOException("cannot replace " + target.getAbsolutePath());
            }
        }
    }

    // --- Firmware copy ------------------------------------------------------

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
