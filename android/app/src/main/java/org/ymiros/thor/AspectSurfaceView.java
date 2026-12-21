package org.ymiros.thor;

import android.content.Context;
import android.util.AttributeSet;
import android.view.SurfaceView;

/** SurfaceView that keeps a fixed pixel aspect ratio inside its parent. */
public final class AspectSurfaceView extends SurfaceView {
    private int aspectWidth = 1;
    private int aspectHeight = 1;

    public AspectSurfaceView(Context context) {
        super(context);
    }

    public AspectSurfaceView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public AspectSurfaceView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setAspect(int width, int height) {
        if (width > 0 && height > 0) {
            aspectWidth = width;
            aspectHeight = height;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int maxWidth = MeasureSpec.getSize(widthMeasureSpec);
        int maxHeight = MeasureSpec.getSize(heightMeasureSpec);
        if (maxWidth <= 0 || maxHeight <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        float scale = Math.min((float) maxWidth / aspectWidth,
                (float) maxHeight / aspectHeight);
        int width = Math.round(aspectWidth * scale);
        int height = Math.round(aspectHeight * scale);
        setMeasuredDimension(Math.max(1, width), Math.max(1, height));
    }
}
