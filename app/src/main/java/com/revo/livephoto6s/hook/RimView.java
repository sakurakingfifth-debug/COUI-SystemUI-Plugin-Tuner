package com.revo.livephoto6s.hook;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;

/**
 * 卡片边缘的折射高光。
 *
 * 两个关键点（都是照官方观察出来的）：
 * 1. 光从**左上**来：左侧亮、右侧暗（水平方向不对称），竖直方向顶边亮、中间无、底边次亮。
 * 2. 光会**渗出卡片边界**一点：所以描边画在一个比卡片更大的离屏图层上，
 *    再用 RenderEffect 做 1.6px 高斯，最后合成 —— 边界不是刀切，而是向外发虚。
 */
final class RimView extends View {

    /** 向外扩展的余量，给模糊留空间 */
    static final float BLEED_DP = 6f;

    private static final float[] SOFT_WIDTHS_DP = {1.4f, 2.8f};
    private static final int[] SOFT_ALPHAS = {0x18, 0x08};
    private static final float[] CORE_WIDTHS_DP = {0.5f, 1.2f, 2.0f};
    private static final int[] CORE_ALPHAS = {0x30, 0x2A, 0x10};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float radiusPx;
    private final float density;
    private final boolean soft;

    /**
     * @param soft true = 外渗的柔光层（带模糊、更宽更淡）；false = 边缘上那条清晰的高光线
     */
    RimView(Context ctx, float radiusPx, boolean soft) {
        super(ctx);
        this.radiusPx = radiusPx;
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.soft = soft;
        paint.setStyle(Paint.Style.STROKE);
        if (soft && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setLayerType(LAYER_TYPE_HARDWARE, null);
            float r = 1.6f * density;
            setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final float w = getWidth();
        final float h = getHeight();
        final float bleed = soft ? BLEED_DP * density : 0f;
        if (w <= bleed * 2 || h <= bleed * 2) {
            return;
        }

        // 竖直：顶亮 → 中间无 → 底次亮
        Shader vertical = new LinearGradient(0, bleed, 0, h - bleed,
                new int[]{0xFFFFFFFF, 0xC7FFFFFF, 0x00FFFFFF, 0x2EFFFFFF, 0x66FFFFFF},
                new float[]{0f, 0.10f, 0.5f, 0.88f, 1f}, Shader.TileMode.CLAMP);
        // 水平：左上打光 → 左侧亮、右侧暗
        Shader light = new LinearGradient(bleed, 0, w - bleed, 0,
                new int[]{0xFFFFFFFF, 0xC0FFFFFF, 0x66FFFFFF},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);

        final float[] widths = soft ? SOFT_WIDTHS_DP : CORE_WIDTHS_DP;
        final int[] alphas = soft ? SOFT_ALPHAS : CORE_ALPHAS;
        for (int i = 0; i < widths.length; i++) {
            float sw = widths[i] * density;
            float half = sw / 2f;
            rect.set(bleed + half, bleed + half, w - bleed - half, h - bleed - half);
            paint.setStrokeWidth(sw);
            paint.setAlpha(alphas[i]);
            paint.setShader(new ComposeShader(vertical, light, PorterDuff.Mode.MULTIPLY));
            float rr = Math.max(0f, radiusPx - half);
            canvas.drawRoundRect(rect, rr, rr, paint);
        }
        paint.setAlpha(255);
    }
}
