package com.revo.livephoto6s.hook;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 横向刻度尺：中间固定一根橙色指示线，刻度在下面滑动。
 *
 * 取值 3.0–6.0 秒，步进 0.1 秒（31 格）。两端到头就停住，不会越界。
 * 松手时吸附到最近的整数格，并给一次 CLOCK_TICK 触感（和相机里 EV 滑杆的手感一致）。
 */
public final class RulerView extends View {

    public static final float MIN = 0.5f;
    public static final float MAX = 30.0f;
    public static final float STEP = 0.5f;   // 每一格 0.5 秒

    public interface OnValueChanged {
        void onValueChanged(float value, boolean fromUser);
    }

    private final Paint minorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint majorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final float pxPerStep;
    private final float tickMinorH;
    private final float tickMajorH;
    private final float indicatorH;
    private final float maxScrollPx;

    private float scrollPx;
    private float lastX;
    private boolean dragging;
    private boolean hapticEnabled = true;
    private int lastStep = -1;
    private ValueAnimator animator;
    /** 按住时中心指示线会拉长，松手弹回 —— 相机刻度条的这个手感来自 PathInterpolator(0.5, 0, 0.3, 1) */
    private float indicatorScale = 1f;
    private ValueAnimator stretchAnimator;
    private static final android.view.animation.Interpolator COUI =
            new android.view.animation.PathInterpolator(0.5f, 0f, 0.3f, 1f);
    private OnValueChanged listener;

    public RulerView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;
        pxPerStep = 49f * d;   // 每 0.5s 一格，条内可见约 7 格，其余靠拖动滚动
        tickMinorH = 9f * d;
        tickMajorH = 13f * d;
        indicatorH = 15f * d;
        maxScrollPx = (MAX - MIN) / STEP * pxPerStep;

        minorPaint.setColor(0x4DFFFFFF);
        minorPaint.setStrokeWidth(1.2f * d);
        minorPaint.setStrokeCap(Paint.Cap.ROUND);

        majorPaint.setColor(0x66FFFFFF);
        majorPaint.setStrokeWidth(1.6f * d);
        majorPaint.setStrokeCap(Paint.Cap.ROUND);

        indicatorPaint.setColor(0xFFFB822A);
        indicatorPaint.setStrokeWidth(2.4f * d);
        indicatorPaint.setStrokeCap(Paint.Cap.ROUND);

        setValue(MAX, false);
    }

    public void setOnValueChanged(OnValueChanged l) {
        this.listener = l;
    }

    public float getValue() {
        return MIN + (scrollPx / pxPerStep) * STEP;
    }

    public void setValue(float value, boolean fromUser) {
        float v = Math.max(MIN, Math.min(MAX, value));
        v = Math.round(v / STEP) * STEP;   // 对齐到 0.5 格，指针正好落在刻度上
        float scroll = (v - MIN) / STEP * pxPerStep;
        applyScroll(scroll, fromUser);
    }

    private void applyScroll(float scroll, boolean fromUser) {
        float clamped = Math.max(0f, Math.min(maxScrollPx, scroll));
        scrollPx = clamped;
        int step = Math.round(clamped / pxPerStep);
        if (step != lastStep) {
            if (lastStep != -1 && hapticEnabled && fromUser) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            lastStep = step;
        }
        invalidate();
        if (listener != null) {
            listener.onValueChanged(getValue(), fromUser);
        }
    }

    private void animateTo(float target) {
        if (animator != null) {
            animator.cancel();
        }
        animator = ValueAnimator.ofFloat(scrollPx, target);
        animator.setDuration(160);
        animator.setInterpolator(new DecelerateInterpolator());
        hapticEnabled = false;
        animator.addUpdateListener(a -> applyScroll((float) a.getAnimatedValue(), true));
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                hapticEnabled = true;
            }
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        if (w <= 0) {
            return;
        }
        float cx = w / 2f;
        float cy = getHeight() / 2f;

        // 主刻度每 0.5s 一根；中间再插 4 根细刻度（0.1s 一根）纯装饰，不参与吸附
        final int sub = 5;
        int mainCount = Math.round((MAX - MIN) / STEP) + 1;   // 3.0 .. 6.0 → 7 根
        int total = (mainCount - 1) * sub;
        float unit = pxPerStep / sub;
        for (int i = 0; i <= total; i++) {
            float x = cx + i * unit - scrollPx;
            if (x < -10 || x > w + 10) {
                continue;
            }
            boolean major = (i % sub == 0);
            float h = major ? tickMajorH : tickMinorH * 0.62f;
            canvas.drawLine(x, cy - h / 2f, x, cy + h / 2f, major ? majorPaint : minorPaint);
        }

        float ih = indicatorH * indicatorScale;
        canvas.drawLine(cx, cy - ih / 2f, cx, cy + ih / 2f, indicatorPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (animator != null) {
                    animator.cancel();
                    hapticEnabled = true;
                }
                lastX = e.getX();
                dragging = true;
                stretchTo(1.45f, 140);
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging) {
                    return true;
                }
                float dx = lastX - e.getX();
                lastX = e.getX();
                applyScroll(scrollPx + dx, true);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) {
                    return true;
                }
                dragging = false;
                stretchTo(1f, 220);
                // 吸附到最近的刻度（含端点）
                animateTo(Math.round(scrollPx / pxPerStep) * pxPerStep);
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    private void stretchTo(float target, long duration) {
        if (stretchAnimator != null) {
            stretchAnimator.cancel();
        }
        stretchAnimator = ValueAnimator.ofFloat(indicatorScale, target);
        stretchAnimator.setDuration(duration);
        stretchAnimator.setInterpolator(COUI);
        stretchAnimator.addUpdateListener(a -> {
            indicatorScale = (float) a.getAnimatedValue();
            invalidate();
        });
        stretchAnimator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        if (stretchAnimator != null) {
            stretchAnimator.cancel();
            stretchAnimator = null;
        }
        super.onDetachedFromWindow();
    }
}
