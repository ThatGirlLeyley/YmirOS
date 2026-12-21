package org.ymiros.thor;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * YmirOS screen for the AYN Thor.
 *
 * Shows the AuroraOS top screen on the main Thor display and the bottom screen
 * on the Thor lower display through a Presentation. QEMU runs headless; the
 * launcher takes frames over QMP and shows them here. Thor gamepad keys, sticks
 * and both touchscreens are mapped to the 3DS buttons, circle pad and stylus.
 */
public final class MainActivity extends Activity {
    private static final int MAX_OUTPUT_CHARS = 4000;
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
    private ImageView screenView;
    private LinearLayout statusPanel;

    private final StringBuilder output = new StringBuilder();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object frameLock = new Object();
    private int[] pendingFrame;
    private boolean framePosted;

    private Bitmap fullBitmap;
    private Bitmap topBitmap;
    private Bitmap bottomBitmap;
    private final int[] bottomScratch = new int[QemuLauncher.BOTTOM_WIDTH * QemuLauncher.BOTTOM_HEIGHT];

    private DisplayManager displayManager;
    private BottomScreenPresentation presentation;
    private Display presentationDisplay;

    private volatile boolean running;
    private boolean stylusDown;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        status = findViewById(R.id.status);
        launchSource = findViewById(R.id.launch_source);
        startButton = findViewById(R.id.start_button);
        stopButton = findViewById(R.id.stop_button);
        screenView = findViewById(R.id.screen_view);
        statusPanel = findViewById(R.id.status_panel);

        boolean bundled = QemuLauncher.isBundled(this);
        status.setText(bundled ? R.string.qemu_ready : R.string.qemu_missing);
        startButton.setEnabled(bundled);
        startButton.setOnClickListener(view -> startQemu());
        stopButton.setOnClickListener(view -> QemuLauncher.stop());
        screenView.setOnTouchListener(this::handleScreenTouch);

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
            updatePresentation();
        }
    }

    @Override
    protected void onStop() {
        dismissPresentation();
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showLaunchRequest();
    }

    @Override
    protected void onDestroy() {
        if (displayManager != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        dismissPresentation();
        QemuLauncher.stop();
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
        startButton.setEnabled(false);
        stopButton.setVisibility(View.VISIBLE);
        screenView.setVisibility(View.GONE);
        statusPanel.setVisibility(View.VISIBLE);
        status.setText(R.string.starting_qemu);
        final Uri uri = firmwareUri();
        new Thread(() -> {
            final String result = QemuLauncher.launch(this, uri, new QemuLauncher.Listener() {
                @Override
                public void onOutput(String text) {
                    runOnUiThread(() -> appendOutput(text));
                }

                @Override
                public void onFrame(int[] pixels, int width, int height) {
                    offerFrame(pixels);
                }
            });
            runOnUiThread(() -> onQemuStopped(result));
        }, "qemu-launch").start();
    }

    private void onQemuStopped(String result) {
        running = false;
        stylusDown = false;
        dismissPresentation();
        stopButton.setVisibility(View.GONE);
        screenView.setVisibility(View.GONE);
        statusPanel.setVisibility(View.VISIBLE);
        startButton.setText(R.string.start_auroraos);
        startButton.setEnabled(QemuLauncher.isBundled(this));
        if (result != null) {
            appendOutput("\n" + result);
        }
    }

    private void appendOutput(String text) {
        output.append(text);
        if (output.length() > MAX_OUTPUT_CHARS) {
            output.delete(0, output.length() - MAX_OUTPUT_CHARS);
        }
        status.setText(output.toString().trim());
    }

    // --- Frames and screens -------------------------------------------------

    private void offerFrame(int[] pixels) {
        synchronized (frameLock) {
            pendingFrame = pixels;
            if (framePosted) {
                return;
            }
            framePosted = true;
        }
        mainHandler.post(this::renderFrame);
    }

    private void renderFrame() {
        int[] pixels;
        synchronized (frameLock) {
            pixels = pendingFrame;
            pendingFrame = null;
            framePosted = false;
        }
        if (pixels == null || !running) {
            return;
        }
        if (fullBitmap == null) {
            fullBitmap = Bitmap.createBitmap(QemuLauncher.DISPLAY_WIDTH,
                    QemuLauncher.DISPLAY_HEIGHT, Bitmap.Config.ARGB_8888);
            topBitmap = Bitmap.createBitmap(QemuLauncher.DISPLAY_WIDTH,
                    QemuLauncher.TOP_HEIGHT, Bitmap.Config.ARGB_8888);
            bottomBitmap = Bitmap.createBitmap(QemuLauncher.BOTTOM_WIDTH,
                    QemuLauncher.BOTTOM_HEIGHT, Bitmap.Config.ARGB_8888);
        }
        fullBitmap.setPixels(pixels, 0, QemuLauncher.DISPLAY_WIDTH,
                0, 0, QemuLauncher.DISPLAY_WIDTH, QemuLauncher.DISPLAY_HEIGHT);
        topBitmap.setPixels(pixels, 0, QemuLauncher.DISPLAY_WIDTH,
                0, 0, QemuLauncher.DISPLAY_WIDTH, QemuLauncher.TOP_HEIGHT);
        for (int y = 0; y < QemuLauncher.BOTTOM_HEIGHT; y++) {
            System.arraycopy(pixels,
                    (QemuLauncher.TOP_HEIGHT + y) * QemuLauncher.DISPLAY_WIDTH + QemuLauncher.BOTTOM_X,
                    bottomScratch, y * QemuLauncher.BOTTOM_WIDTH, QemuLauncher.BOTTOM_WIDTH);
        }
        bottomBitmap.setPixels(bottomScratch, 0, QemuLauncher.BOTTOM_WIDTH,
                0, 0, QemuLauncher.BOTTOM_WIDTH, QemuLauncher.BOTTOM_HEIGHT);

        boolean firstFrame = statusPanel.getVisibility() == View.VISIBLE;
        if (firstFrame) {
            statusPanel.setVisibility(View.GONE);
            screenView.setVisibility(View.VISIBLE);
            stopButton.setVisibility(View.VISIBLE);
        }
        if (firstFrame || presentation == null || !presentation.isShowing()) {
            updatePresentation();
        }
        if (presentation != null) {
            showBitmap(screenView, topBitmap);
            presentation.setFrame(bottomBitmap);
        } else {
            showBitmap(screenView, fullBitmap);
        }
    }

    static void showBitmap(ImageView view, Bitmap bitmap) {
        if (view == null || bitmap == null) {
            return;
        }
        Drawable drawable = view.getDrawable();
        if (drawable instanceof BitmapDrawable
                && ((BitmapDrawable) drawable).getBitmap() == bitmap) {
            view.invalidate();
        } else {
            view.setImageBitmap(bitmap);
        }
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
        if (!running || isFinishing() || isDestroyed()) {
            dismissPresentation();
            return;
        }
        Display target = findBottomDisplay();
        if (target == null) {
            dismissPresentation();
            if (screenView != null && fullBitmap != null) {
                showBitmap(screenView, fullBitmap);
            }
            return;
        }
        if (presentation != null && presentation.isShowing()
                && presentationDisplay != null
                && presentationDisplay.getDisplayId() == target.getDisplayId()) {
            return;
        }
        dismissPresentation();
        BottomScreenPresentation next = new BottomScreenPresentation(this, target);
        try {
            next.show();
        } catch (RuntimeException error) {
            return;
        }
        presentation = next;
        presentationDisplay = target;
        if (bottomBitmap != null) {
            presentation.setFrame(bottomBitmap);
        }
        if (topBitmap != null) {
            showBitmap(screenView, topBitmap);
        }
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

    // --- Touchscreen (stylus) ----------------------------------------------

    private boolean handleScreenTouch(View view, MotionEvent event) {
        ImageView image = (ImageView) view;
        int contentWidth = QemuLauncher.DISPLAY_WIDTH;
        int contentHeight = presentation != null
                ? QemuLauncher.TOP_HEIGHT : QemuLauncher.DISPLAY_HEIGHT;
        float[] logical = viewToLogical(image, event.getX(), event.getY(),
                contentWidth, contentHeight);
        if (logical == null) {
            return true;
        }
        int lx = clamp(Math.round(logical[0]), 0, contentWidth - 1);
        int ly = clamp(Math.round(logical[1]), 0, contentHeight - 1);
        int bx;
        int by;
        if (presentation != null) {
            // Top screen touch maps to the same relative point on the bottom screen.
            bx = lx * QemuLauncher.BOTTOM_WIDTH / QemuLauncher.DISPLAY_WIDTH;
            by = ly;
        } else if (ly < QemuLauncher.TOP_HEIGHT) {
            bx = lx * QemuLauncher.BOTTOM_WIDTH / QemuLauncher.DISPLAY_WIDTH;
            by = ly;
        } else {
            bx = lx - QemuLauncher.BOTTOM_X;
            by = ly - QemuLauncher.TOP_HEIGHT;
        }
        bx = clamp(bx, 0, QemuLauncher.BOTTOM_WIDTH - 1);
        by = clamp(by, 0, QemuLauncher.BOTTOM_HEIGHT - 1);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stylusDown = true;
                QemuLauncher.stylusDown(bx, by);
                break;
            case MotionEvent.ACTION_MOVE:
                if (stylusDown) {
                    QemuLauncher.stylusMove(bx, by);
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (stylusDown) {
                    QemuLauncher.stylusUp();
                    stylusDown = false;
                }
                break;
            default:
                break;
        }
        return true;
    }

    /**
     * Maps a view touch point to logical content pixels for a FIT_CENTER image.
     */
    static float[] viewToLogical(ImageView view, float x, float y,
                                 int contentWidth, int contentHeight) {
        int viewWidth = view.getWidth();
        int viewHeight = view.getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return null;
        }
        float scale = Math.min((float) viewWidth / contentWidth,
                (float) viewHeight / contentHeight);
        float shownWidth = contentWidth * scale;
        float shownHeight = contentHeight * scale;
        float left = (viewWidth - shownWidth) / 2f;
        float top = (viewHeight - shownHeight) / 2f;
        return new float[]{(x - left) / scale, (y - top) / scale};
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
        if (stylusDown) {
            QemuLauncher.stylusUp();
            stylusDown = false;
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

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
