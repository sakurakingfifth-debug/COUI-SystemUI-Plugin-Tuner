package com.revo.livephoto6s.hook;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 相机 EV 胶囊的官方外观（参数取自 ExposureBar.kt / ExposureBarDefaults）：
 * 非模糊填充 #141414 + 0.67dp 的 #1AFFFFFF 描边。
 * 背景模糊可用时由 OplusBlur 顶上去，这层只留描边。
 */
public final class TintOverlay extends Drawable {

    /** bottom_menu_container_border_width = 0.67dp */
    private static final float BORDER_DP = 1.4f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float radius;
    private boolean drawFill = true;
    private boolean drawBorder = true;

    public TintOverlay(Context ctx, float radiusPx, boolean fillLayer) {
        this(ctx, radiusPx);
        drawFill = fillLayer;
        drawBorder = !fillLayer;
    }

    public TintOverlay(Context ctx, float radiusPx) {
        this.radius = radiusPx;
        fill.setColor(0xFF141414);                       // color_bottom_menu_bg_color_no_blur
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Math.max(1f, BORDER_DP * ctx.getResources().getDisplayMetrics().density));
        border.setColor(0xFFFFFFFF);                     // color_white_with_10_percent_transparency
    }

    /** 系统模糊铺上之后就不再画实心底，只留描边 */
    public void setFillVisible(boolean visible) {
        drawFill = visible;
        invalidateSelf();
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) {
            return;
        }
        rect.set(b);
        rect.inset(border.getStrokeWidth() / 2f, border.getStrokeWidth() / 2f);
        if (drawFill) {
            canvas.drawRoundRect(rect, radius, radius, fill);
        }
        if (drawBorder) {
            // iOS 风格的「折射」描边：左上偏亮、中间几乎无、右下再亮一点
            border.setShader(new LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    new int[]{0x9EFFFFFF, 0x4DFFFFFF, 0x14FFFFFF, 0x3DFFFFFF, 0x7AFFFFFF},
                    new float[]{0f, 0.18f, 0.5f, 0.8f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, border);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        fill.setAlpha(alpha);
        border.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fill.setColorFilter(colorFilter);
        border.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
