package com.panl.hook.plugin.tuner.feature;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;

import de.robv.android.xposed.XposedBridge;

/**
 * ColorOS 桌面“时钟插件”液态玻璃数字的实时场景版。
 *
 * <p>字形、排布和玻璃光学来自原厂 KeyguardPersonalityClocks.apk：数字可变字体
 * （wght=600、opsz=1010、HGHT=381、310.75px、tnum），五个 TextView 位于
 * 1052x900 容器的 x=58/267/476/557/766、y=182，字符框227x660（冒号99x660），
 * 用 B3/E6/99/CC/FF 灰度编码不同位数。原厂 AGSL 及本机实抓的96个 uniform 保持生效，
 * 只把颜色来源从壁纸位图改为实时 backdrop。</p>
 *
 * <p><b>实时取色：</b>不再读取壁纸、不截屏。Android 17 的
 * {@code View.setBackdropRenderEffect} 让 RenderThread 在节点身后直接取得实时合成
 * 画面；GPU Kawase 模糊后作为玻璃的 u_LiveBackdrop。可见时每次绘制预约显示帧，
 * 因而颜色随背景在呈现帧更新，而不是由 CPU 定时截图。节点只保存当前时刻的灰度字形
 * 模板；分钟变化或纵向入场/退场的轻微缩放变化时才重建。</p>
 */
public final class GlassClockView extends FrameLayout {
    private static final String TAG = "[FCT-GlassClock] ";
    private static final String MODULE_PACKAGE = "com.panl.hook.plugin.tuner";
    private static final String DIGIT_ASSET = "fonts/oppo_sans_flex_digits.ttf";
    private static final String LIVE_SHADER_ASSET = "clock_glass/clock_live_backdrop.agsl";
    private static final int VIEW_W = 1052;
    private static final int VIEW_H = 900;
    private static final int[] DIGIT_X = {58, 267, 476, 557, 766};
    private static final int[] DIGIT_WIDTH = {227, 227, 99, 227, 227};
    private static final int DIGIT_Y = 182;
    private static final int DIGIT_HEIGHT = 660;
    private static final float DIGIT_TEXT_PX = 310.75f;
    private static final String DIGIT_VARIATION = "'wght' 600, 'opsz' 1010, 'HGHT' 381";
    private static final int[] DIGIT_MASK_COLORS = {
            0xFFB3B3B3, 0xFFE6E6E6, 0xFF999999, 0xFFCCCCCC, 0xFFFFFFFF
    };
    /** Kawase GPU 模糊半径（像素）；比全尺寸高斯便宜，能与通知栏原生压暗后的背景衔接。 */
    private static final float LIVE_BACKDROP_BLUR = 32f;
    /**
     * 原生日期位于本视图局部 y≈25–75（屏幕 y≈215–265）。实时 backdrop 的模糊底图会铺满
     * 整个 RenderNode 矩形；把本视图反光层从局部 y=120（屏幕 y=310）开始裁剪，让日期区域
     * 完全由原生视图正常绘制，保持锐利；大号玻璃数字实际笔画从局部 y≈190 才开始，不受影响。
     */
    private static final int LIVE_GLYPH_CLIP_TOP = 120;

    private static volatile boolean sInitialized;
    private static volatile RuntimeShader sLiveShader;
    private static volatile RenderEffect sLiveEffect;
    private static volatile Typeface sTypeface;

    private final TextView[] mGlyphs = new TextView[5];
    /** 保留当前送入 RuntimeShader 的字形模板强引用。 */
    private Bitmap mGlyphMask;
    private boolean mGlyphMasksDirty = true;
    /**
     * 纵向入场/退场时只轻微改变字形模板内的缩放（约0.9↔1），不缩放带实时 backdrop RenderEffect
     * 的 View。实测直接 setScaleX/Y会让 RenderEffect 仍按原尺寸输出并被较小图层裁掉下半截，
     * 只剩局部笔画；模板内缩放则保持节点尺寸不变，整组数字的真实玻璃效果轻微同步缩放。
     */
    private float mGlyphScale = 1f;
    private boolean mBackdropActive;
    /** 通知栏下拉/收起时主动逐帧推进；完全收起后只保留一次预热绘制，不再空转 GPU。 */
    private boolean mLiveInvalidation = true;

    public GlassClockView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (int i = 0; i < 5; i++) {
            TextView g = new TextView(context);
            g.setIncludeFontPadding(true);
            g.setGravity(Gravity.TOP | Gravity.START);
            g.setSingleLine(true);
            g.setClickable(false);
            g.setFocusable(false);
            g.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            g.setTextColor(DIGIT_MASK_COLORS[i]);
            LayoutParams lp = new LayoutParams(DIGIT_WIDTH[i], DIGIT_HEIGHT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = DIGIT_X[i];
            lp.topMargin = DIGIT_Y;
            addView(g, lp);
            mGlyphs[i] = g;
        }
    }

    public static int layoutWidth() { return VIEW_W; }
    public static int layoutHeight() { return VIEW_H; }

    /** 由通知栏动画状态控制是否逐帧刷新实时 backdrop。 */
    public void setLiveInvalidation(boolean enabled) {
        if (mLiveInvalidation == enabled) return;
        mLiveInvalidation = enabled;
        if (enabled && getAlpha() > 0f) postInvalidateOnAnimation();
    }

    /**
     * 实时层被控制中心或横向快照遮住后重新露出时，申请一份全新的 backdrop RenderEffect。
     * 仅恢复 View alpha/继续 invalidate 时，RenderThread 可能继续复用遮挡前的淡态输出；
     * 重新绑定效果会立即按当前完整背景着色，不等下一次分钟字形重建。
     */
    public void refreshLiveBackdrop() {
        if (!mBackdropActive || getWidth() <= 0) return;
        rebuildGlyphMasks("resume");
        postInvalidateOnAnimation();
    }

    /** 缩放实时玻璃字形本身；0表示不绘制任何字形，仍保留节点的预热帧。 */
    public void setGlyphScale(float scale) {
        scale = Math.max(0f, Math.min(1f, scale));
        if (Math.abs(scale - mGlyphScale) < 0.0005f) return;
        mGlyphScale = scale;
        if (mBackdropActive && getWidth() > 0) rebuildGlyphMasks("motion");
    }

    /** 同步原生分钟文本；五个真实 TextView 同时充当字形模板。 */
    public void setClockText(CharSequence time) {
        if (time == null || time.length() != 5) return;
        boolean changed = false;
        for (int i = 0; i < 5; i++) {
            CharSequence one = time.subSequence(i, i + 1);
            if (!mGlyphs[i].getText().toString().equals(one.toString())) {
                mGlyphs[i].setText(one);
                changed = true;
            }
        }
        if (changed) {
            mGlyphMasksDirty = true;
            if (mBackdropActive && getWidth() > 0) rebuildGlyphMasks("minute");
        }
    }

    /**
     * 把稳定态窗口快照裁成仅含玻璃字形的透明位图：像素颜色保留 RenderThread 已合成的玻璃结果，
     * alpha 使用当前字形模板覆盖率，字形外的旧背景全部去掉。横滑时标准ImageView带着它平移，
     * 不会出现实时RenderEffect节点越界冻结，也不会拖动一块不透明的矩形底图。
     */
    public void applyGlyphAlpha(Bitmap snapshot) {
        Bitmap mask = mGlyphMask;
        if (mask == null || snapshot == null || snapshot.getWidth() != VIEW_W
                || snapshot.getHeight() != VIEW_H || mask.getWidth() != VIEW_W
                || mask.getHeight() != VIEW_H) return;
        int count = VIEW_W * VIEW_H;
        int[] coverage = new int[count];
        int[] pixels = new int[count];
        mask.getPixels(coverage, 0, VIEW_W, 0, 0, VIEW_W, VIEW_H);
        snapshot.getPixels(pixels, 0, VIEW_W, 0, 0, VIEW_W, VIEW_H);
        for (int i = 0; i < count; i++) {
            int alpha = coverage[i] >>> 24;
            pixels[i] = alpha == 0 ? 0 : (pixels[i] & 0x00FFFFFF) | (alpha << 24);
        }
        snapshot.setHasAlpha(true);
        snapshot.setPixels(pixels, 0, VIEW_W, 0, 0, VIEW_W, VIEW_H);
    }

    private static synchronized void initialize(Context host) {
        if (sInitialized) return;
        sInitialized = true;
        try {
            Context module = host.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
            sTypeface = new Typeface.Builder(module.getAssets(), DIGIT_ASSET)
                    .setWeight(600)
                    .setItalic(false)
                    .setFontVariationSettings(DIGIT_VARIATION)
                    .build();
            if (sTypeface == null) throw new IllegalStateException("digit typeface unavailable");

            RuntimeShader live = new RuntimeShader(readText(module, LIVE_SHADER_ASSET));
            int count = 0;
            for (String line : readText(module, "clock_glass/uniforms.txt").split("\n")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                String[] parts = line.split("\\s+");
                float[] values = new float[parts.length - 1];
                for (int i = 1; i < parts.length; i++) values[i - 1] = Float.parseFloat(parts[i]);
                setUniform(live, parts[0], values);
                count++;
            }
            if (count < 90) throw new IllegalStateException("uniform set incomplete: " + count);
            Bitmap placeholder = Bitmap.createBitmap(VIEW_W, VIEW_H, Bitmap.Config.ARGB_8888);
            BitmapShader placeholderShader = new BitmapShader(placeholder,
                    Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            setLinearFilter(placeholderShader);
            live.setInputShader("u_ClockTex", placeholderShader);
            live.setInputShader("u_BlurClockTex", placeholderShader);
            RenderEffect liveEffect = createLiveBackdropEffect(live);
            sLiveShader = live;
            sLiveEffect = liveEffect;
            XposedBridge.log(TAG + "live liquid-glass engine ready: " + count + " original uniforms, "
                    + "1052x900, u_LiveBackdrop = RenderThread backdrop");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "live backdrop unavailable, using white glyph fallback: " + t);
        }
    }

    private static String readText(Context module, String name) throws Exception {
        try (InputStream in = module.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static void setUniform(RuntimeShader shader, String name, float[] v) {
        switch (v.length) {
            case 1: shader.setFloatUniform(name, v[0]); break;
            case 2: shader.setFloatUniform(name, v[0], v[1]); break;
            case 3: shader.setFloatUniform(name, v[0], v[1], v[2]); break;
            case 4: shader.setFloatUniform(name, v[0], v[1], v[2], v[3]); break;
            default: throw new IllegalArgumentException("bad uniform size " + name + "=" + v.length);
        }
    }

    /** Android 17 的 View.setBackdropRenderEffect：对节点身后的实时合成内容生效。 */
    private static boolean setBackdropEffect(View view, RenderEffect effect) {
        try {
            Method m = View.class.getMethod("setBackdropRenderEffect", RenderEffect.class);
            m.invoke(view, effect);
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "setBackdropRenderEffect failed: " + t);
            return false;
        }
    }

    /** RuntimeShader 消费 GPU 模糊后的实时 backdrop；不产生任何 CPU 截图或位图色彩采样。 */
    private static RenderEffect createLiveBackdropEffect(RuntimeShader shader) throws Exception {
        RenderEffect shaderEffect = RenderEffect.createRuntimeShaderEffect(shader, "u_LiveBackdrop");
        Method kawase = RenderEffect.class.getDeclaredMethod("createKawaseBlurEffect", float.class);
        kawase.setAccessible(true);
        Object result = kawase.invoke(null, LIVE_BACKDROP_BLUR);
        if (!(result instanceof RenderEffect)) throw new IllegalStateException("Kawase blur unavailable");
        RenderEffect chain = RenderEffect.createChainEffect(shaderEffect, (RenderEffect) result);
        if (chain == null) throw new IllegalStateException("backdrop chain returned null");
        return chain;
    }

    /**
     * 把五个真实 TextView 当前时刻的字形按原坐标（或手势过渡时的等比缩放坐标）录制为
     * 灰度/覆盖率位图，绑定到实时着色器的 u_ClockTex / u_BlurClockTex 静态输入。只在挂载、
     * 分钟变化或过渡缩放变化时生成，不参与逐帧背景采样。
     */
    private void rebuildGlyphMasks(String reason) {
        if (!mBackdropActive || sLiveShader == null) return;
        long started = SystemClock.uptimeMillis();
        try {
            Bitmap mask = Bitmap.createBitmap(VIEW_W, VIEW_H, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(mask);
            if (mGlyphScale > 0.0001f) {
                canvas.save();
                float pivotX = VIEW_W * 0.5f;
                float pivotY = DIGIT_Y + DIGIT_HEIGHT * 0.5f;
                canvas.translate(pivotX, pivotY);
                canvas.scale(mGlyphScale, mGlyphScale);
                canvas.translate(-pivotX, -pivotY);
                for (int i = 0; i < 5; i++) {
                    TextView g = mGlyphs[i];
                    canvas.save();
                    canvas.translate(g.getLeft(), g.getTop());
                    g.draw(canvas);
                    canvas.restore();
                }
                canvas.restore();
            }
            RuntimeShader shader = sLiveShader;
            BitmapShader sharp = new BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            setLinearFilter(sharp);
            shader.setInputShader("u_ClockTex", sharp);
            shader.setInputShader("u_BlurClockTex", sharp);
            RenderEffect fresh = createLiveBackdropEffect(shader);
            if (!setBackdropEffect(this, fresh)) throw new IllegalStateException("backdrop apply failed");
            sLiveEffect = fresh;
            mGlyphMask = mask;
            mGlyphMasksDirty = false;
            XposedBridge.log(TAG + "glyph template rebuilt (" + reason + "): scale=" + mGlyphScale
                    + " in " + (SystemClock.uptimeMillis() - started) + "ms");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "backdrop glyph template failed: " + t);
        }
    }

    private static void setLinearFilter(BitmapShader shader) {
        try {
            Method m = Shader.class.getMethod("setFilterMode", int.class);
            m.invoke(shader, 2); // FILTER_MODE_LINEAR
        } catch (Throwable ignored) {
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (mBackdropActive && mGlyphMasksDirty && getWidth() > 0) rebuildGlyphMasks("layout");
    }

    /**
     * 实时模式不把灰度模板当普通内容画出来；只提交 backdrop RenderEffect。
     * 手势驱动的可见阶段由通知栏 Hook 打开 mLiveInvalidation，本次绘制预约下一显示帧，
     * 让 RenderThread 每帧重新着玻璃并采样最新背景；收起时关闭逐帧刷新，只留 Hook 安排的
     * 极小预热帧，控制中心独占页/锁屏时完全停止，不空转 GPU。
     */
    @Override protected void dispatchDraw(Canvas canvas) {
        if (!mBackdropActive) {
            super.dispatchDraw(canvas);
            return;
        }
        if (mLiveInvalidation && getAlpha() > 0f && isAttachedToWindow()) postInvalidateOnAnimation();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        initialize(getContext());
        boolean live = sLiveShader != null && sLiveEffect != null;
        for (int i = 0; i < 5; i++) {
            TextView g = mGlyphs[i];
            if (sTypeface != null) {
                g.setTypeface(sTypeface);
                g.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, DIGIT_TEXT_PX);
                g.setFontFeatureSettings("tnum");
            }
            g.setTextColor(live ? DIGIT_MASK_COLORS[i] : 0xFFFFFFFF);
            // 实时路径仅把 TextView 当离屏字形模板；屏幕只保留 backdrop RenderEffect 输出。
            if (live) g.setVisibility(View.INVISIBLE);
        }
        mBackdropActive = false;
        if (live) {
            mBackdropActive = setBackdropEffect(this, sLiveEffect);
            if (mBackdropActive) {
                setClipBounds(new Rect(0, LIVE_GLYPH_CLIP_TOP, VIEW_W, VIEW_H));
                mGlyphMasksDirty = true;
                if (getWidth() > 0) rebuildGlyphMasks("reattach");
            }
        }
    }

    @Override protected void onDetachedFromWindow() {
        if (mBackdropActive) {
            setBackdropEffect(this, null);
            setClipBounds(null);
            mBackdropActive = false;
        }
        super.onDetachedFromWindow();
    }
}
