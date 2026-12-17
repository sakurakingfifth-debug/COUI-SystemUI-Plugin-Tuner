package com.revo.livephoto6s.hook;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.RectF;
import android.widget.FrameLayout;

/**
 * 把子 View 的绘制（含它自己的模糊背景）裁成圆角。
 *
 * 系统给的 BackgroundBlurDrawable 是单独一层，View 的 clipToOutline 对它不一定生效，
 * 所以这里在父容器上 clipPath 一刀，保证胶囊四角是圆的而不是直角。
 */
public final class RoundedClipLayout extends FrameLayout {

    private android.graphics.drawable.Drawable backdrop;

    /** 系统模糊图层交给我们画，这样能按圆角裁 */
    public void setBackdrop(android.graphics.drawable.Drawable d) {
        this.backdrop = d;
        invalidate();
    }

    private final Path path = new Path();
    private final RectF rect = new RectF();
    private float radiusPx;

    public RoundedClipLayout(Context context, float radiusPx) {
        super(context);
        this.radiusPx = radiusPx;
        setWillNotDraw(false);
    }

    public void setRadius(float radiusPx) {
        this.radiusPx = radiusPx;
        invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int save = canvas.save();
        rect.set(0, 0, getWidth(), getHeight());
        path.reset();
        path.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW);
        canvas.clipPath(path);
        if (backdrop != null) {
            backdrop.setBounds(0, 0, getWidth(), getHeight());
            backdrop.draw(canvas);
        }
        super.dispatchDraw(canvas);
        canvas.restoreToCount(save);
    }

    @Override
    public void draw(Canvas canvas) {
        int save = canvas.save();
        rect.set(0, 0, getWidth(), getHeight());
        path.reset();
        path.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW);
        canvas.clipPath(path);
        if (backdrop != null) {
            backdrop.setBounds(0, 0, getWidth(), getHeight());
            backdrop.draw(canvas);
        }
        super.draw(canvas);
        canvas.restoreToCount(save);
    }
}
