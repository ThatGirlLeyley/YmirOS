package org.ymiros.thor;

import android.app.Activity;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * YmirOS screen for the AYN Thor.
 *
 * Shows the AuroraOS top screen on the main Thor display and the bottom screen
 * on the Thor lower display through a Presentation. QEMU runs headless and
 * writes both screens into a shared framebuffer file; the native renderer in
 * ScreenRenderer copies frames to the two Android Surfaces. Thor gamepad keys,
 * sticks and touchscreens map to the 3DS buttons, circle pad and stylus.
 */
public final class MainActivity extends Activity {
    private static final int MAX_OUTPUT_CHARS = 4000;
    private static final int REQUEST_PICK_SD = 1001;
    private static final float STICK_THRESHOLD = 0.4f;
    private static final float HAT_THRESHOLD = 0.5f;
    private static final float TRIGGER_THRESHOLD = 0.5f;

    private static final String[] CPAD_QCODES = {"i", "k", "j", "l"};
    private static final String[] CSTICK_QCODES = {"kp_8", "kp_2", "kp_4", "kp_6"};

    // D-pad state: bit 0 up, bit 1 down, bit 2 left, bit 3 right.
    private int dpadKeyMask;
    private int dpadHatMask;
    private int dpadApplied;

    private boolean zlKeyDown;
    private boolean zrKeyDown;
    private boolean zlAxisDown;
    private boolean zrAxisDown;
    private int triggerApplied;

    private final boolean[] cpad = new boolean[4];
    private final boolean[] cstick = new boolean[4];
    private final Set<String> heldKeys = new HashSet<>();

    private TextView status;
    private TextView launchSource;
    private Button startButton;
    private Button stopButton;
    private Button importSdButton;
    private TextView sdStatus;
    private View statusPanel;
    private LinearLayout screenContainer;
    private FrameLayout bottomFrame;
    private AspectSurfaceView topSurface;
    private AspectSurfaceView bottomSurface;
    private TextView fpsOverlay;

    private boolean importingSd;
    private boolean overlayVisible;
    private boolean overlayHasSample;
    private long overlayLastNanos;
    private long overlayLastTopPosted;
    private long overlayLastBottomPosted;

    private final StringBuilder output = new StringBuilder();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Choreographer choreographer;
    private boolean frameLoop;

    private ScreenRenderer topRenderer;
    private ScreenRenderer bottomRenderer;
    private StylusTouch topTouch;
    private StylusTouch bottomTouch;

    private DisplayManager displayManager;
    private BottomScreenPresentation presentation;
    private Display presentationDisplay;

    private volatile boolean running;
    private boolean screenVisible;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        status = findViewById(R.id.status);
        launchSource = findViewById(R.id.launch_source);
        startButton = findViewById(R.id.start_button);
        stopButton = findViewById(R.id.stop_button);
        importSdButton = findViewById(R.id.import_sd_button);
        sdStatus = findViewById(R.id.sd_status);
        statusPanel = findViewById(R.id.status_panel);
        screenContainer = findViewById(R.id.screen_container);
        bottomFrame = findViewById(R.id.bottom_frame);
        topSurface = findViewById(R.id.top_surface);
        bottomSurface = findViewById(R.id.bottom_surface);
        fpsOverlay = findViewById(R.id.fps_overlay);
        topSurface.setAspect(QemuLauncher.DISPLAY_WIDTH, QemuLauncher.TOP_HEIGHT);
        bottomSurface.setAspect(QemuLauncher.BOTTOM_WIDTH, QemuLauncher.BOTTOM_HEIGHT);

        String fbPath = QemuLauncher.framebufferPath(this);
        topRenderer = new ScreenRenderer(fbPath, 0);
        bottomRenderer = new ScreenRenderer(fbPath, 1);
        topTouch = new StylusTouch();
        bottomTouch = new StylusTouch();
        topSurface.setOnTouchListener(topTouch);
        bottomSurface.setOnTouchListener(bottomTouch);
        attachSurface(topSurface, topRenderer, topTouch);
        attachSurface(bottomSurface, bottomRenderer, bottomTouch);

        choreographer = Choreographer.getInstance();
        boolean bundled = QemuLauncher.isBundled(this);
        status.setText(bundled ? R.string.qemu_ready : R.string.qemu_missing);
        startButton.setEnabled(bundled);
        startButton.setOnClickListener(view -> startQemu());
        stopButton.setOnClickListener(view -> QemuLauncher.stop());
        importSdButton.setOnClickListener(view -> pickSdImage());
        refreshSdStatus();

        displayManager = getSystemService(DisplayManager.class);
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler);
        }

        showLaunchRequest();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (running) {
            startFrameLoop();
            updatePresentation();
        }
    }

    @Override
    protected void onStop() {
        stopFrameLoop();
        releaseAllInputs();
        dismissPresentation();
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!importingSd) {
            refreshSdStatus();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_SD || resultCode != RESULT_OK
                || data == null || data.getData() == null) {
            return;
        }
        importSdImage(data.getData());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showLaunchRequest();
    }

    @Override
    protected void onDestroy() {
        stopFrameLoop();
        if (displayManager != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        dismissPresentation();
        QemuLauncher.stop();
        topRenderer.reset();
        bottomRenderer.reset();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) {
            releaseAllInputs();
        }
    }

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
            updatePresentation();
        }

        @Override
        public void onDisplayRemoved(int displayId) {
            updatePresentation();
        }

        @Override
        public void onDisplayChanged(int displayId) {
            updatePresentation();
        }
    };

    private Uri firmwareUri() {
        Intent intent = getIntent();
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return null;
        }
        return intent.getData();
    }

    private void showLaunchRequest() {
        Uri uri = firmwareUri();
        if (uri != null) {
            launchSource.setText(getString(R.string.cocoon_request, uri.toString()));
        } else {
            launchSource.setText(R.string.no_firmware);
        }
    }

    private void startQemu() {
        if (QemuLauncher.isRunning()) {
            QemuLauncher.stop();
            return;
        }
        output.setLength(0);
        running = true;
        screenVisible = false;
        topRenderer.reset();
        bottomRenderer.reset();
        startButton.setEnabled(false);
        stopButton.setVisibility(View.VISIBLE);
        screenContainer.setVisibility(View.GONE);
        statusPanel.setVisibility(View.VISIBLE);
        status.setText(R.string.starting_qemu);
        startFrameLoop();
        final Uri uri = firmwareUri();
        new Thread(() -> {
            final String result = QemuLauncher.launch(this, uri,
                    text -> runOnUiThread(() -> appendOutput(text)));
            runOnUiThread(() -> onQemuStopped(result));
        }, "qemu-launch").start();
    }

    private void onQemuStopped(String result) {
        running = false;
        screenVisible = false;
        stopFrameLoop();
        releaseAllInputs();
        dismissPresentation();
        stopButton.setVisibility(View.GONE);
        overlayVisible = false;
        fpsOverlay.setVisibility(View.GONE);
        screenContainer.setVisibility(View.GONE);
        statusPanel.setVisibility(View.VISIBLE);
        startButton.setText(R.string.start_auroraos);
        startButton.setEnabled(QemuLauncher.isBundled(this));
        refreshSdStatus();
        if (result != null) {
            appendOutput("\n" + result);
        }
    }

    // --- SD image import ----------------------------------------------------

    private void refreshSdStatus() {
        File file = QemuLauncher.sdImageFile(this);
        if (file != null) {
            long mb = Math.max(1, (file.length() + 1048575L) / 1048576L);
            sdStatus.setText(getString(R.string.sd_ready, mb, file.getAbsolutePath()));
        } else {
            sdStatus.setText(getString(R.string.sd_missing, QemuLauncher.sdImagePath(this)));
        }
    }

    private void pickSdImage() {
        if (importingSd || QemuLauncher.isRunning()) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQUEST_PICK_SD);
        } catch (RuntimeException error) {
            String message = error.getMessage();
            sdStatus.setText(getString(R.string.sd_import_failed,
                    message == null ? error.toString() : message));
        }
    }

    private void importSdImage(Uri uri) {
        if (importingSd || QemuLauncher.isRunning()) {
            return;
        }
        importingSd = true;
        importSdButton.setEnabled(false);
        startButton.setEnabled(false);
        sdStatus.setText(R.string.sd_importing);
        new Thread(() -> {
            String failure = null;
            try {
                QemuLauncher.importSdImage(MainActivity.this, uri);
            } catch (Exception error) {
                failure = error.getMessage();
                if (failure == null) {
                    failure = error.toString();
                }
            }
            final String message = failure;
            runOnUiThread(() -> {
                importingSd = false;
                importSdButton.setEnabled(true);
                refreshSdStatus();
                if (message != null) {
                    sdStatus.setText(getString(R.string.sd_import_failed, message));
                }
                startButton.setEnabled(QemuLauncher.isBundled(this) && !running);
            });
        }, "sd-import").start();
    }

    private void appendOutput(String text) {
        output.append(text);
        if (output.length() > MAX_OUTPUT_CHARS) {
            output.delete(0, output.length() - MAX_OUTPUT_CHARS);
        }
        status.setText(output.toString().trim());
    }

    // --- Frames and screens -------------------------------------------------

    private void attachSurface(AspectSurfaceView view, ScreenRenderer renderer, StylusTouch touch) {
        view.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                renderer.attach(holder.getSurface());
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                renderer.attach(holder.getSurface());
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                renderer.detach(holder.getSurface());
                touch.release();
            }
        });
    }

    private void startFrameLoop() {
        if (frameLoop) {
            return;
        }
        frameLoop = true;
        choreographer.postFrameCallback(frameCallback);
    }

    private void stopFrameLoop() {
        frameLoop = false;
        choreographer.removeFrameCallback(frameCallback);
    }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) {
                return;
            }
            boolean valid = topRenderer.draw();
            if (bottomRenderer.draw()) {
                valid = true;
            }
            if (valid && !screenVisible) {
                screenVisible = true;
                statusPanel.setVisibility(View.GONE);
                screenContainer.setVisibility(View.VISIBLE);
                stopButton.setVisibility(View.VISIBLE);
                updatePresentation();
            }
            if (overlayVisible) {
                updateOverlay(frameTimeNanos);
            }
            if (frameLoop) {
                choreographer.postFrameCallback(this);
            }
        }
    };

    private void toggleOverlay() {
        overlayVisible = !overlayVisible;
        overlayHasSample = false;
        if (overlayVisible) {
            fpsOverlay.setText("");
            fpsOverlay.setVisibility(View.VISIBLE);
        } else {
            fpsOverlay.setVisibility(View.GONE);
        }
    }

    /** Shows frames posted to each screen per second and the QEMU frame counter. */
    private void updateOverlay(long frameTimeNanos) {
        long topPosted = topRenderer.posted();
        long bottomPosted = bottomRenderer.posted();
        long seq = topRenderer.sequence();
        if (!overlayHasSample || topPosted < overlayLastTopPosted
                || bottomPosted < overlayLastBottomPosted
                || frameTimeNanos < overlayLastNanos) {
            overlayHasSample = true;
            overlayLastNanos = frameTimeNanos;
            overlayLastTopPosted = topPosted;
            overlayLastBottomPosted = bottomPosted;
            fpsOverlay.setText(String.format(Locale.US,
                    getString(R.string.fps_overlay), 0f, 0f, seq));
            return;
        }
        long elapsed = frameTimeNanos - overlayLastNanos;
        if (elapsed < 1000000000L) {
            return;
        }
        float topFps = (topPosted - overlayLastTopPosted) * 1000000000f / elapsed;
        float bottomFps = (bottomPosted - overlayLastBottomPosted) * 1000000000f / elapsed;
        overlayLastNanos = frameTimeNanos;
        overlayLastTopPosted = topPosted;
        overlayLastBottomPosted = bottomPosted;
        fpsOverlay.setText(String.format(Locale.US,
                getString(R.string.fps_overlay), topFps, bottomFps, seq));
    }

    private int activityDisplayId() {
        Display display = getWindowManager().getDefaultDisplay();
        return display == null ? Display.DEFAULT_DISPLAY : display.getDisplayId();
    }

    private Display findBottomDisplay() {
        if (displayManager == null) {
            return null;
        }
        int myDisplayId = activityDisplayId();
        Display fallback = null;
        for (Display display : displayManager.getDisplays(
                DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (display.getDisplayId() == myDisplayId) {
                continue;
            }
            if ((display.getFlags() & Display.FLAG_PRESENTATION) != 0) {
                return display;
            }
            if (fallback == null) {
                fallback = display;
            }
        }
        return fallback;
    }

    private void updatePresentation() {
        if (!running || !screenVisible || isFinishing() || isDestroyed()) {
            dismissPresentation();
            return;
        }
        Display target = findBottomDisplay();
        if (target == null) {
            dismissPresentation();
            bottomFrame.setVisibility(View.VISIBLE);
            return;
        }
        bottomFrame.setVisibility(View.GONE);
        if (presentation != null && presentation.isShowing()
                && presentationDisplay != null
                && presentationDisplay.getDisplayId() == target.getDisplayId()) {
            return;
        }
        dismissPresentation();
        BottomScreenPresentation next = new BottomScreenPresentation(this, target, bottomRenderer);
        try {
            next.show();
        } catch (RuntimeException error) {
            bottomFrame.setVisibility(View.VISIBLE);
            return;
        }
        presentation = next;
        presentationDisplay = target;
    }

    private void dismissPresentation() {
        if (presentation != null) {
            try {
                presentation.dismiss();
            } catch (RuntimeException ignored) {
            }
            presentation = null;
            presentationDisplay = null;
        }
    }

    // --- Physical controls --------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (!running) {
            return super.dispatchKeyEvent(event);
        }
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return super.dispatchKeyEvent(event);
        }
        int keyCode = event.getKeyCode();
        boolean down = action == KeyEvent.ACTION_DOWN;
        if (keyCode == KeyEvent.KEYCODE_BUTTON_THUMBR || keyCode == KeyEvent.KEYCODE_F) {
            if (down && event.getRepeatCount() == 0) {
                toggleOverlay();
            }
            return true;
        }
        if (down && event.getRepeatCount() > 0) {
            if (isMappedKey(keyCode)) {
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        int bit = dpadBitForKey(keyCode);
        if (bit != 0) {
            dpadKeyMask = down ? dpadKeyMask | bit : dpadKeyMask & ~bit;
            applyDpad();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_L2) {
            zlKeyDown = down;
            applyTriggers();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
            zrKeyDown = down;
            applyTriggers();
            return true;
        }
        String qcode = keyToQcode(keyCode);
        if (qcode != null) {
            setKeyHeld(qcode, down);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (!running) {
            return super.dispatchGenericMotionEvent(event);
        }
        if (event.getAction() != MotionEvent.ACTION_MOVE) {
            return super.dispatchGenericMotionEvent(event);
        }
        int source = event.getSource();
        if ((source & InputDevice.SOURCE_JOYSTICK) == 0
                && (source & InputDevice.SOURCE_GAMEPAD) == 0) {
            return super.dispatchGenericMotionEvent(event);
        }
        float lx = event.getAxisValue(MotionEvent.AXIS_X);
        float ly = event.getAxisValue(MotionEvent.AXIS_Y);
        setStick(cpad, CPAD_QCODES, lx, ly);

        float rx = event.getAxisValue(MotionEvent.AXIS_Z);
        float ry = event.getAxisValue(MotionEvent.AXIS_RZ);
        setStick(cstick, CSTICK_QCODES, rx, ry);

        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
        float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        int hatMask = 0;
        if (hatY < -HAT_THRESHOLD) {
            hatMask |= 1;
        }
        if (hatY > HAT_THRESHOLD) {
            hatMask |= 2;
        }
        if (hatX < -HAT_THRESHOLD) {
            hatMask |= 4;
        }
        if (hatX > HAT_THRESHOLD) {
            hatMask |= 8;
        }
        if (hatMask != dpadHatMask) {
            dpadHatMask = hatMask;
            applyDpad();
        }

        boolean zl = event.getAxisValue(MotionEvent.AXIS_LTRIGGER) > TRIGGER_THRESHOLD;
        boolean zr = event.getAxisValue(MotionEvent.AXIS_RTRIGGER) > TRIGGER_THRESHOLD;
        if (zl != zlAxisDown || zr != zrAxisDown) {
            zlAxisDown = zl;
            zrAxisDown = zr;
            applyTriggers();
        }
        return true;
    }

    private void setKeyHeld(String qcode, boolean down) {
        if (down) {
            if (heldKeys.add(qcode)) {
                QemuLauncher.sendKey(qcode, true);
            }
        } else if (heldKeys.remove(qcode)) {
            QemuLauncher.sendKey(qcode, false);
        }
    }

    private void setStick(boolean[] state, String[] qcodes, float x, float y) {
        setStickDirection(state, qcodes, 0, y < -STICK_THRESHOLD);
        setStickDirection(state, qcodes, 1, y > STICK_THRESHOLD);
        setStickDirection(state, qcodes, 2, x < -STICK_THRESHOLD);
        setStickDirection(state, qcodes, 3, x > STICK_THRESHOLD);
    }

    private void setStickDirection(boolean[] state, String[] qcodes, int index, boolean pressed) {
        if (state[index] == pressed) {
            return;
        }
        state[index] = pressed;
        QemuLauncher.sendKey(qcodes[index], pressed);
    }

    private void applyDpad() {
        int combined = dpadKeyMask | dpadHatMask;
        int changed = combined ^ dpadApplied;
        if (changed == 0) {
            return;
        }
        if ((changed & 1) != 0) {
            QemuLauncher.sendKey("up", (combined & 1) != 0);
        }
        if ((changed & 2) != 0) {
            QemuLauncher.sendKey("down", (combined & 2) != 0);
        }
        if ((changed & 4) != 0) {
            QemuLauncher.sendKey("left", (combined & 4) != 0);
        }
        if ((changed & 8) != 0) {
            QemuLauncher.sendKey("right", (combined & 8) != 0);
        }
        dpadApplied = combined;
    }

    private void applyTriggers() {
        int combined = (zlKeyDown || zlAxisDown ? 1 : 0) | (zrKeyDown || zrAxisDown ? 2 : 0);
        int changed = combined ^ triggerApplied;
        if ((changed & 1) != 0) {
            QemuLauncher.sendKey("z", (combined & 1) != 0);
        }
        if ((changed & 2) != 0) {
            QemuLauncher.sendKey("n", (combined & 2) != 0);
        }
        triggerApplied = combined;
    }

    private void releaseAllInputs() {
        for (String qcode : new ArrayList<>(heldKeys)) {
            QemuLauncher.sendKey(qcode, false);
        }
        heldKeys.clear();
        dpadKeyMask = 0;
        dpadHatMask = 0;
        applyDpad();
        zlKeyDown = false;
        zrKeyDown = false;
        zlAxisDown = false;
        zrAxisDown = false;
        applyTriggers();
        for (int i = 0; i < cpad.length; i++) {
            setStickDirection(cpad, CPAD_QCODES, i, false);
            setStickDirection(cstick, CSTICK_QCODES, i, false);
        }
        if (topTouch != null) {
            topTouch.release();
        }
        if (bottomTouch != null) {
            bottomTouch.release();
        }
    }

    private static int dpadBitForKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                return 1;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return 2;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return 4;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return 8;
            default:
                return 0;
        }
    }

    private static boolean isMappedKey(int keyCode) {
        return dpadBitForKey(keyCode) != 0
                || keyCode == KeyEvent.KEYCODE_BUTTON_L2
                || keyCode == KeyEvent.KEYCODE_BUTTON_R2
                || keyToQcode(keyCode) != null;
    }

    private static String keyToQcode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:
                return "a";
            case KeyEvent.KEYCODE_BUTTON_B:
                return "s";
            case KeyEvent.KEYCODE_BUTTON_X:
                return "x";
            case KeyEvent.KEYCODE_BUTTON_Y:
                return "y";
            case KeyEvent.KEYCODE_BUTTON_L1:
                return "q";
            case KeyEvent.KEYCODE_BUTTON_R1:
                return "w";
            case KeyEvent.KEYCODE_BUTTON_START:
                return "ret";
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return "backspace";
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
                return "h";
            // Keyboard fallback, useful for a Bluetooth keyboard or an emulator.
            case KeyEvent.KEYCODE_A:
                return "a";
            case KeyEvent.KEYCODE_S:
                return "s";
            case KeyEvent.KEYCODE_X:
                return "x";
            case KeyEvent.KEYCODE_Y:
                return "y";
            case KeyEvent.KEYCODE_Q:
                return "q";
            case KeyEvent.KEYCODE_W:
                return "w";
            case KeyEvent.KEYCODE_Z:
                return "z";
            case KeyEvent.KEYCODE_N:
                return "n";
            case KeyEvent.KEYCODE_ENTER:
                return "ret";
            case KeyEvent.KEYCODE_DEL:
                return "backspace";
            default:
                return null;
        }
    }
}
