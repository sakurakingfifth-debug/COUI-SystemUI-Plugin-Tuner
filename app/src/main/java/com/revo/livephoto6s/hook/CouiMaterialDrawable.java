package com.revo.livephoto6s.hook;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;

/**
 * COUI-Kit 材质的 View 移植版（凝光视效的「亮度混色 + Overlay」两层合成）。
 *
 * 着色器逐行照搬 `CouiMaterial.kt` 的 AGSL：先按 mix 色做 luminosity 混合，
 * 再按 blend 色做 Overlay（或 ColorDodge）混合。底色是相机预览被 PixelCopy 抓下来、
 * 缩小再放大得到的模糊帧，等价于 COUI 的 backdrop + BlurEffect 链。
 *
 * 配色取自 COUI 的 `CouiDialogDefaults.material(dark = true)`：
 *   mix = #8C777777  blend = #B2292929  blendMode = Overlay
 * 颜色 / 模式与库保持一致，所以观感和 ColorOS 17 的弹窗是同一套。
 *
 * API 33 以下没有 RuntimeShader，退化为半透明深色（仍然是圆角胶囊）。
 */
public final class CouiMaterialDrawable extends Drawable {

    private static final String AGSL =
            "float lum(float3 c) { return dot(c, float3(0.3, 0.59, 0.11)); }\n" +
            "float3 luminosity(float3 source, float3 destination) {\n" +
            "  float dl = lum(destination); float sl = lum(source);\n" +
            "  float3 color = destination + (sl - dl);\n" +
            "  float mn = min(min(color.x, color.y), color.z);\n" +
            "  float mx = max(max(color.x, color.y), color.z);\n" +
            "  if (mn < 0.0) return sl + ((color - sl) * sl) / (sl - mn);\n" +
            "  else if (mx > 1.0) return sl + ((color - sl) * (1.0 - sl)) / (mx - sl);\n" +
            "  return color;\n" +
            "}\n" +
            "float ov(float s, float d) {\n" +
            "  return d < 0.5 ? 2.0 * s * d : 1.0 - 2.0 * (1.0 - s) * (1.0 - d);\n" +
            "}\n" +
            "float3 ov3(float3 s, float3 d) { return float3(ov(s.x, d.x), ov(s.y, d.y), ov(s.z, d.z)); }\n" +
            "uniform shader content;\n" +
            "uniform float4 uMixColor;\n" +
            "uniform float4 uBlendColor;\n" +
            "uniform float uColorDodge;\n" +
            "half4 main(float2 c) {\n" +
            "  half4 color = content.eval(c);\n" +
            "  float3 lumColor = luminosity(uMixColor.rgb, color.rgb);\n" +
            "  color.rgb = mix(color.rgb, lumColor, uMixColor.a);\n" +
            "  if (uColorDodge < 0.5) {\n" +
            "    float3 blendColor = ov3(uBlendColor.rgb, color.rgb);\n" +
            "    color.rgb = mix(color.rgb, blendColor, uBlendColor.a);\n" +
            "  } else {\n" +
            "    color.rgb = mix(color.rgb, color.rgb / (1.0 - uBlendColor.rgb), uBlendColor.a);\n" +
            "  }\n" +
            "  return color;\n" +
            "}\n";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Matrix matrix = new Matrix();
    private final float radiusPx;

    private RuntimeShader shader;
    private BitmapShader contentShader;
    private Bitmap blur;

    public CouiMaterialDrawable(float radiusPx) {
        this.radiusPx = radiusPx;
        paint.setColor(0xE01A1A1E);   // 还没抓到帧时的兜底色
        paint.setFilterBitmap(true);
        paint.setDither(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                shader = new RuntimeShader(AGSL);
                // CouiDialogDefaults.material(dark = true)
                shader.setFloatUniform("uMixColor", 0x77 / 255f, 0x77 / 255f, 0x77 / 255f, 0x8C / 255f);
                shader.setFloatUniform("uBlendColor", 0x29 / 255f, 0x29 / 255f, 0x29 / 255f, 0xB2 / 255f);
                shader.setFloatUniform("uColorDodge", 0f);
                XLog.i("coui material shader ready");
            } catch (Throwable t) {
                shader = null;
                XLog.w("RuntimeShader unavailable: " + t);
            }
        }
    }

    /** 把相机预览的模糊帧喂进来，之后每次绘制都走 COUI 的材质管线 */
    public void setBlurBitmap(Bitmap bitmap) {
        this.blur = bitmap;
        if (bitmap == null || shader == null) {
            return;
        }
        contentShader = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        // 位图铺满整个胶囊
        matrix.reset();
        Rect b = getBounds();
        if (b.width() > 0 && b.height() > 0) {
            matrix.setScale(b.width() / (float) bitmap.getWidth(),
                    b.height() / (float) bitmap.getHeight());
            contentShader.setLocalMatrix(matrix);
        }
        shader.setInputShader("content", contentShader);
        paint.setShader(shader);
        invalidateSelf();
    }

    private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) {
            return;
        }
        rect.set(b);
        // 先铺底色：抓帧失败或抓到透明内容时也不会变成全透明
        paint.setShader(null);
        paint.setColor(0xB3251B12);
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint);

        if (contentShader != null) {
            matrix.reset();
            matrix.setScale(b.width() / (float) blur.getWidth(),
                    b.height() / (float) blur.getHeight());
            contentShader.setLocalMatrix(matrix);
            paint.setShader(contentShader);
            paint.setAlpha(255);
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint);
        }

        // 暖色玻璃：上深下浅 + 顶部高光
        tintPaint.setShader(new LinearGradient(0, b.top, 0, b.bottom,
                new int[]{0x4D301F10, 0x33553518, 0x262E1D10},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radiusPx, radiusPx, tintPaint);
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        if (contentShader != null) {
            matrix.reset();
            matrix.setScale(bounds.width() / (float) blur.getWidth(),
                    bounds.height() / (float) blur.getHeight());
            contentShader.setLocalMatrix(matrix);
            invalidateSelf();
        }
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
