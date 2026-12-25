package ru.miacomsoft.cv60.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.SurfaceView;

/**
 * SurfaceView that always presents the camera's 2:1 equirectangular frame
 * without stretching.
 */
public final class AspectRatioSurfaceView extends SurfaceView {
    private static final float ASPECT_RATIO = 2.0f;

    public AspectRatioSurfaceView(Context context) {
        super(context);
    }

    public AspectRatioSurfaceView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int widthSize = MeasureSpec.getSize(widthMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);

        int measuredWidth;
        int measuredHeight;
        if (widthMode == MeasureSpec.UNSPECIFIED && heightMode == MeasureSpec.UNSPECIFIED) {
            measuredWidth = 1280;
            measuredHeight = 640;
        } else if (widthMode == MeasureSpec.UNSPECIFIED) {
            measuredHeight = heightSize;
            measuredWidth = Math.round(heightSize * ASPECT_RATIO);
        } else if (heightMode == MeasureSpec.UNSPECIFIED) {
            measuredWidth = widthSize;
            measuredHeight = Math.round(widthSize / ASPECT_RATIO);
        } else if (widthSize / ASPECT_RATIO <= heightSize) {
            measuredWidth = widthSize;
            measuredHeight = Math.round(widthSize / ASPECT_RATIO);
        } else {
            measuredHeight = heightSize;
            measuredWidth = Math.round(heightSize * ASPECT_RATIO);
        }
        setMeasuredDimension(Math.max(1, measuredWidth), Math.max(1, measuredHeight));
    }
}
