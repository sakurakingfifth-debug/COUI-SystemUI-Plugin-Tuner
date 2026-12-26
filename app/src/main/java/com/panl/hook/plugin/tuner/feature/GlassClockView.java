package com.panl.hook.plugin.tuner.feature;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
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
 * 因而颜色随背景在呈现帧更新，而不是由 CPU 定时截图。节点只保存固定全尺寸的灰度字形
 * 模板，仅在挂载或分钟变化时重建；纵向入场的轻微缩放由外层 View 变换承担，不再逐帧
 * 重录字体、做 CPU 盒式模糊和重建 RenderEffect。</p>
 */
public final class GlassClockView extends FrameLayout {
    private static final String TAG = "[FCT-GlassClock] ";
    private static final String MODULE_PACKAGE = "com.panl.hook.plugin.tuner";
    private static final String DIGIT_ASSET = "fonts/oppo_sans_flex_digits.ttf";
    private static final String LIVE_SHADER_ASSET = "clock_glass/clock_live_backdrop.agsl";
    private static final int VIEW_W = 1052;
    private static final int VIEW_H = 900;
    /** 节点最多横移到屏幕边缘，剩余位移交给着色器；这样 RenderEffect 始终完整位于屏内。 */
    private final int mHorizontalTravelLimit;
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
    /** 横滑时仅保留字形实际占据的窄矩形，避免不透明背景填充遮挡正在进入的相邻页面。 */
    private static final int LIVE_GLYPH_CLIP_LEFT = 24;
    private static final int LIVE_GLYPH_CLIP_RIGHT = 1028;

    private static volatile boolean sInitialized;
    private static volatile RuntimeShader sLiveShader;
    private static volatile RenderEffect sLiveEffect;
    private static volatile Typeface sTypeface;

    private final TextView[] mGlyphs = new TextView[5];
    /** 保留当前送入 RuntimeShader 的字形模板强引用。 */
    private Bitmap mGlyphMask;
    /** 送入原厂着色器 u_BlurClockTex 的柔化字形距离场，用于产生边缘折射与高光。 */
    private Bitmap mGlyphBlurMask;
    private boolean mGlyphMasksDirty = true;
    private boolean mBackdropActive;
    private boolean mHorizontalLive;
    private float mAppliedHorizontalOffset = Float.NaN;
    /** 通知栏下拉/收起时主动逐帧推进；完全收起后只保留一次预热绘制，不再空转 GPU。 */
    private boolean mLiveInvalidation = true;

    public GlassClockView(Context context) {
        super(context);
        int screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        mHorizontalTravelLimit = Math.max(0, (Math.max(VIEW_W, screenWidth) - VIEW_W) / 2);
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
    /** 固定全尺寸字形模板的视觉中心，供外层容器绕数字中心做入场轻缩放。 */
    public static float glyphPivotX() { return VIEW_W * 0.5f; }
    public static float glyphPivotY() { return DIGIT_Y + DIGIT_HEIGHT * 0.5f; }
    public int horizontalTravelLimit() { return mHorizontalTravelLimit; }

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
        if (mGlyphMasksDirty || mGlyphMask == null || mGlyphBlurMask == null) {
            rebuildGlyphMasks("resume");
        } else {
            // 字形模板没有变化，只刷新实时 backdrop 绑定。原先这里重录整张1052x900位图、
            // 再做三次CPU盒式模糊，但下次展开前模板早已就绪，这些工作完全是重复的。
            long started = SystemClock.uptimeMillis();
            try {
                RuntimeShader shader = sLiveShader;
                if (shader == null) throw new IllegalStateException("live shader unavailable");
                RenderEffect fresh = createLiveBackdropEffect(shader);
                if (!setBackdropEffect(this, fresh)) throw new IllegalStateException("backdrop apply failed");
                sLiveEffect = fresh;
                XposedBridge.log(TAG + "live backdrop rebound in "
                        + (SystemClock.uptimeMillis() - started) + "ms");
            } catch (Throwable t) {
                XposedBridge.log(TAG + "live backdrop rebind failed: " + t);
                rebuildGlyphMasks("resume");
            }
        }
        postInvalidateOnAnimation();
    }

    /** 是否可用同一实时 backdrop 节点在屏幕内平移字形，替代冻结的透明位图。 */
    public boolean supportsHorizontalLiveMotion() {
        return mBackdropActive && sLiveShader != null;
    }

    /**
     * 横滑时节点最多平移到屏幕边缘，超出部分通过着色器字形坐标继续移动。RenderEffect
     * 始终完整位于屏内，颜色和折射样本也仍按字形当前所在的屏幕位置读取实时 backdrop。
     */
    public void setHorizontalLiveMotion(boolean active, float offsetX) {
        RuntimeShader shader = sLiveShader;
        if (!mBackdropActive || shader == null) return;
        if (Float.isNaN(offsetX) || Float.isInfinite(offsetX)) offsetX = 0f;
        boolean modeChanged = mHorizontalLive != active;
        mHorizontalLive = active;
        float applied = active ? offsetX : 0f;
        boolean offsetChanged = Float.isNaN(mAppliedHorizontalOffset)
                || Math.abs(applied - mAppliedHorizontalOffset) > 0.5f;
        if (offsetChanged) {
            mAppliedHorizontalOffset = applied;
            shader.setFloatUniform("u_LiveHorizontalOffset", applied);
            try {
                // RuntimeShader.setFloatUniform 后，RenderThread 中已绑定的RenderEffect不会主动
                // 重新获取新坐标；重新创建并绑定效果才会在下一帧按新的字形位置采样实时背景。
                RenderEffect fresh = createLiveBackdropEffect(shader);
                if (setBackdropEffect(this, fresh)) sLiveEffect = fresh;
            } catch (Throwable t) {
                XposedBridge.log(TAG + " live horizontal effect update failed: " + t);
            }
        }
        if (modeChanged || offsetChanged) {
            int dx = Math.round(applied);
            setClipBounds(active
                    ? new Rect(LIVE_GLYPH_CLIP_LEFT + dx, LIVE_GLYPH_CLIP_TOP,
                            LIVE_GLYPH_CLIP_RIGHT + dx, VIEW_H)
                    : new Rect(0, LIVE_GLYPH_CLIP_TOP, VIEW_W, VIEW_H));
        }
        postInvalidateOnAnimation();
        if (!active && mGlyphMasksDirty && getWidth() > 0) rebuildGlyphMasks("minute");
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
            if (mBackdropActive && !mHorizontalLive && getWidth() > 0) rebuildGlyphMasks("minute");
        }
    }

    /**
     * 兼容回退：把稳定态窗口快照裁成仅含玻璃字形的透明位图，供实时横滑不可用时由普通
     * ImageView承载。其颜色是抓取瞬间的静态结果，正常路径已改用实时着色器内位移。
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
            live.setFloatUniform("u_LiveHorizontalOffset", 0f);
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
            for (int i = 0; i < 5; i++) {
                TextView g = mGlyphs[i];
                canvas.save();
                canvas.translate(g.getLeft(), g.getTop());
                g.draw(canvas);
                canvas.restore();
            }
            RuntimeShader shader = sLiveShader;
            BitmapShader sharp = new BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            setLinearFilter(sharp);
            Bitmap blurredMask = buildBlurredGlyphMask(mask);
            BitmapShader soft = new BitmapShader(blurredMask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix softScale = new Matrix();
            softScale.setScale(VIEW_W / (float) blurredMask.getWidth(),
                    VIEW_H / (float) blurredMask.getHeight());
            soft.setLocalMatrix(softScale);
            setLinearFilter(soft);
            shader.setInputShader("u_ClockTex", sharp);
            shader.setInputShader("u_BlurClockTex", soft);
            RenderEffect fresh = createLiveBackdropEffect(shader);
            if (!setBackdropEffect(this, fresh)) throw new IllegalStateException("backdrop apply failed");
            sLiveEffect = fresh;
            mGlyphMask = mask;
            mGlyphBlurMask = blurredMask;
            mGlyphMasksDirty = false;
            XposedBridge.log(TAG + "glyph template rebuilt (" + reason
                    + ") in " + (SystemClock.uptimeMillis() - started) + "ms");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "backdrop glyph template failed: " + t);
        }
    }

    /**
     * 原厂用 Blur(10,10) 对字形掩码生成 u_BlurClockTex，着色器再从其 alpha 计算 SDF 梯度，
     * 驱动边缘折射、色散与高光。这里在 1/4 分辨率做三重方框模糊，再交给 BitmapShader
     * 的局部矩阵在线性过滤时放大，得到同等宽度的柔化距离场；仅用于 GPU 着色器输入，
     * 不作为颜色来源，也无需每次缩放重建整张 1052x900 位图。
     */
    private static Bitmap buildBlurredGlyphMask(Bitmap sharp) {
        int sw = Math.max(1, Math.round(VIEW_W / 4f));
        int sh = Math.max(1, Math.round(VIEW_H / 4f));
        Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        Canvas c = new Canvas(small);
        c.drawBitmap(sharp, new Rect(0, 0, VIEW_W, VIEW_H), new Rect(0, 0, sw, sh), paint);
        blurMask(small, 2);
        return small;
    }

    private static void blurMask(Bitmap bitmap, int radius) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int count = w * h;
        int[] pixels = new int[count];
        int[] alpha = new int[count];
        int[] scratch = new int[count];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        // 着色器只读取 u_BlurClockTex.a 来计算 SDF 梯度，因此只需柔化 alpha 场。
        for (int i = 0; i < count; i++) alpha[i] = pixels[i] >>> 24;
        for (int pass = 0; pass < 3; pass++) {
            boxBlurHorizontal(alpha, scratch, w, h, radius);
            boxBlurVertical(scratch, alpha, w, h, radius);
        }
        for (int i = 0; i < count; i++) {
            int a = alpha[i];
            pixels[i] = (a << 24) | (a << 16) | (a << 8) | a;
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    private static void boxBlurHorizontal(int[] in, int[] out, int w, int h, int r) {
        int div = 2 * r + 1;
        int[] lut = new int[256 * div];
        for (int i = 0; i < lut.length; i++) lut[i] = i / div;
        for (int y = 0; y < h; y++) {
            int base = y * w, sum = 0;
            for (int i = -r; i <= r; i++) {
                sum += in[base + Math.max(0, Math.min(w - 1, i))];
            }
            for (int x = 0; x < w; x++) {
                out[base + x] = lut[sum];
                int a = in[base + Math.max(0, Math.min(w - 1, x - r))];
                int b = in[base + Math.max(0, Math.min(w - 1, x + r + 1))];
                sum += b - a;
            }
        }
    }

    private static void boxBlurVertical(int[] in, int[] out, int w, int h, int r) {
        int div = 2 * r + 1;
        int[] lut = new int[256 * div];
        for (int i = 0; i < lut.length; i++) lut[i] = i / div;
        for (int x = 0; x < w; x++) {
            int sum = 0;
            for (int i = -r; i <= r; i++) {
                sum += in[Math.max(0, Math.min(h - 1, i)) * w + x];
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = lut[sum];
                int a = in[Math.max(0, Math.min(h - 1, y - r)) * w + x];
                int b = in[Math.max(0, Math.min(h - 1, y + r + 1)) * w + x];
                sum += b - a;
            }
        }
    }

    private static void setLinearFilter(BitmapShader shader) {
        try {
            // setFilterMode 声明在 BitmapShader（而非基类 Shader）上；方法存在时必须真正启用，
            // 否则 1/4 分辨率 SDF 在放大后会出现原图没有的条纹/锯齿。
            Method m = BitmapShader.class.getMethod("setFilterMode", int.class);
            m.invoke(shader, 2); // FILTER_MODE_LINEAR
        } catch (Throwable t) {
            XposedBridge.log(TAG + "bitmap linear filter unavailable: " + t);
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
            RuntimeShader shader = sLiveShader;
            if (shader != null) {
                mHorizontalLive = false;
                mAppliedHorizontalOffset = 0f;
                shader.setFloatUniform("u_LiveHorizontalOffset", 0f);
            }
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
        mHorizontalLive = false;
        mAppliedHorizontalOffset = Float.NaN;
        super.onDetachedFromWindow();
    }
}
