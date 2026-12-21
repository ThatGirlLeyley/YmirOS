package org.ymiros.thor;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;

/** Shows the AuroraOS bottom screen on the Thor lower display. */
final class BottomScreenPresentation extends Presentation {
    private ImageView imageView;
    private boolean stylusDown;

    BottomScreenPresentation(Context context, Display display) {
        super(context, display);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        imageView = new ImageView(getContext());
        imageView.setBackgroundColor(0xFF000000);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setOnTouchListener(this::handleTouch);
        setContentView(imageView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void setFrame(Bitmap bitmap) {
        if (imageView == null || bitmap == null) {
            return;
        }
        Drawable drawable = imageView.getDrawable();
        if (drawable instanceof BitmapDrawable
                && ((BitmapDrawable) drawable).getBitmap() == bitmap) {
            imageView.invalidate();
        } else {
            imageView.setImageBitmap(bitmap);
        }
    }

    private boolean handleTouch(View view, MotionEvent event) {
        float[] logical = viewToLogical(imageView, event.getX(), event.getY(),
                QemuLauncher.BOTTOM_WIDTH, QemuLauncher.BOTTOM_HEIGHT);
        if (logical == null) {
            return true;
        }
        int bx = clamp(Math.round(logical[0]), 0, QemuLauncher.BOTTOM_WIDTH - 1);
        int by = clamp(Math.round(logical[1]), 0, QemuLauncher.BOTTOM_HEIGHT - 1);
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

    private static float[] viewToLogical(ImageView view, float x, float y,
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

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }
}
