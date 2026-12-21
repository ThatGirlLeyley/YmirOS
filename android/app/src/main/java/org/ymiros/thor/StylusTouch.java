package org.ymiros.thor;

import android.view.MotionEvent;
import android.view.View;

/** Sends Thor touches to the 3DS stylus at the same relative point. */
final class StylusTouch implements View.OnTouchListener {
    private boolean stylusDown;

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        int width = view.getWidth();
        int height = view.getHeight();
        if (width <= 0 || height <= 0) {
            return true;
        }
        int bx = clamp(Math.round(event.getX() / width * QemuLauncher.BOTTOM_WIDTH),
                0, QemuLauncher.BOTTOM_WIDTH - 1);
        int by = clamp(Math.round(event.getY() / height * QemuLauncher.BOTTOM_HEIGHT),
                0, QemuLauncher.BOTTOM_HEIGHT - 1);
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

    void release() {
        if (stylusDown) {
            QemuLauncher.stylusUp();
            stylusDown = false;
        }
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
