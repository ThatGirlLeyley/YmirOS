package org.ymiros.thor;

import android.view.Surface;

/** Native renderer for one AuroraOS screen on a Thor display. */
final class ScreenRenderer {
    static {
        System.loadLibrary("ymir_display");
    }

    private static native long nativeCreate(String path, int which);

    private static native void nativeAttach(long handle, Surface surface);

    private static native void nativeDetach(long handle);

    private static native boolean nativeDraw(long handle);

    private static native long nativeSeq(long handle);

    private static native long nativePosted(long handle);

    private static native void nativeRelease(long handle);

    private final String path;
    private final int which;
    private long handle;
    private Surface surface;

    ScreenRenderer(String path, int which) {
        this.path = path;
        this.which = which;
    }

    void attach(Surface newSurface) {
        if (newSurface == null || !newSurface.isValid()) {
            return;
        }
        if (newSurface == surface && handle != 0) {
            return;
        }
        surface = newSurface;
        ensureOpen();
        if (handle != 0) {
            nativeAttach(handle, newSurface);
        }
    }

    void detach(Surface oldSurface) {
        if (oldSurface == null || oldSurface != surface) {
            return;
        }
        surface = null;
        if (handle != 0) {
            nativeDetach(handle);
        }
    }

    /** Returns true when a valid frame from QEMU is present. */
    boolean draw() {
        ensureOpen();
        return handle != 0 && nativeDraw(handle);
    }

    /** Frame counter from the QEMU shared framebuffer header. */
    long sequence() {
        ensureOpen();
        return handle != 0 ? nativeSeq(handle) : 0;
    }

    /** Number of frames copied and posted to the Surface since start. */
    long posted() {
        ensureOpen();
        return handle != 0 ? nativePosted(handle) : 0;
    }

    /** Drops the current mapping so the next draw opens the new file. */
    void reset() {
        if (handle != 0) {
            nativeRelease(handle);
            handle = 0;
        }
    }

    private void ensureOpen() {
        if (handle != 0) {
            return;
        }
        handle = nativeCreate(path, which);
        if (handle != 0 && surface != null && surface.isValid()) {
            nativeAttach(handle, surface);
        }
    }
}
