package org.ymiros.thor;

import android.app.Presentation;
import android.content.Context;
import android.os.Bundle;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

/** Shows the AuroraOS bottom screen on the Thor lower display. */
final class BottomScreenPresentation extends Presentation {
    private final ScreenRenderer renderer;
    private final StylusTouch touch = new StylusTouch();
    private AspectSurfaceView surfaceView;

    BottomScreenPresentation(Context context, Display display, ScreenRenderer renderer) {
        super(context, display);
        this.renderer = renderer;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FrameLayout root = new FrameLayout(getContext());
        root.setBackgroundColor(0xFF000000);
        surfaceView = new AspectSurfaceView(getContext());
        surfaceView.setAspect(QemuLauncher.BOTTOM_WIDTH, QemuLauncher.BOTTOM_HEIGHT);
        surfaceView.setOnTouchListener(touch);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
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
        setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onStop() {
        if (surfaceView != null) {
            renderer.detach(surfaceView.getHolder().getSurface());
        }
        touch.release();
        super.onStop();
    }
}
