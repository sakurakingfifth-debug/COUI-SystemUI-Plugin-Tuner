package com.panl.hook.plugin.tuner.feature;

import android.app.WallpaperManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.ParcelFileDescriptor;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import de.robv.android.xposed.XposedBridge;

/**
 * ColorOS 桌面“时钟插件”大号数字的 1:1 移植视图。
 *
 * 依据原厂 KeyguardPersonalityClocks.apk 反编译与本机运行参数：
 *  - 字体为 APK 内 fonts/tunable/OPPOSans4.0.ttf（18,880字节数字可变字体），
 *    实际可见实例为 wght=600、opsz=1010、HGHT=381，textSize=310.75px，feature=tnum；
 *  - 五个字符按原厂1052x900画布坐标排布：x=58/267/476/557/766，y=182，字符框
 *    227x660（冒号99x660），基线218px；TextView的灰色不是最终颜色，而是供着色器
 *    区分四个数字位与冒号的灰度标记：B3/E6/99/CC/FF；
 *  - 原厂把 RenderEffect 挂在 clock_time_view_mount（整个时间容器）上，使用 AGSL
 *    液态玻璃着色器：u_ClockTex/u_BlurClockTex来自容器绘制结果，form/toWallpaperTexture
 *    为壁纸缩略图，通过折射、色散、描边、内阴影和辉光合成，alpha仍是字形覆盖率。
 *
 * 这里完整复用原厂字体、原厂AGSL、字符布局、灰度分类、分辨率和从实机着色器抓到的
 * 全部96个uniform值，只把宿主从桌面时钟容器换到通知栏叠加层。
 */
public final class GlassClockView extends FrameLayout {
    private static final String TAG = "[FCT-GlassClock] ";
    private static final String MODULE_PACKAGE = "com.panl.hook.plugin.tuner";
    private static final String DIGIT_ASSET = "fonts/oppo_sans_flex_digits.ttf";
    private static final String SHADER_ASSET = "clock_glass/clock_liquid_glass.agsl";
    private static final String UNIFORMS_ASSET = "clock_glass/uniforms.txt";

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

    private static volatile boolean sInitialized;
    private static volatile RenderEffect sEffect;
    private static volatile RuntimeShader sShader;
    private static volatile Typeface sTypeface;
    private static volatile Context sHostContext;
    private static volatile WeakReference<GlassClockView> sActiveView;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object REFRESH_LOCK = new Object();
    private static volatile boolean sRefreshing;
    /** 壁纸切换广播：与系统静态背景一样，SystemUI 进程内动态注册即可收到。 */
    private static final BroadcastReceiver WALLPAPER_CHANGED = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            refreshWallpaperAsync();
        }
    };
    private final TextView[] mGlyphs = new TextView[5];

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

    /** 同步原生时钟文本；着色器输入始终是“时十位、时个位、冒号、分十位、分个位”五格。 */
    public void setClockText(CharSequence time) {
        if (time == null || time.length() != 5) return;
        for (int i = 0; i < 5; i++) {
            CharSequence one = time.subSequence(i, i + 1);
            if (!mGlyphs[i].getText().toString().equals(one.toString())) mGlyphs[i].setText(one);
        }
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

            RuntimeShader shader = new RuntimeShader(readText(module, SHADER_ASSET));
            int count = 0;
            for (String line : readText(module, UNIFORMS_ASSET).split("\n")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                String[] parts = line.split("\\s+");
                float[] values = new float[parts.length - 1];
                for (int i = 1; i < parts.length; i++) values[i - 1] = Float.parseFloat(parts[i]);
                setUniform(shader, parts[0], values);
                count++;
            }
            if (count < 90) throw new IllegalStateException("uniform set incomplete: " + count);

            // 原厂着色器输入为当前桌面壁纸的318x693重度模糊缩略图；按同一规格从
            // WallpaperManager 的 FLAG_SYSTEM 壁纸动态生成，跟随用户更换壁纸。
            Bitmap wallpaper = loadWallpaperTexture(host);
            if (wallpaper == null) throw new IllegalStateException("wallpaper texture unavailable");
            applyWallpaperTextures(shader, wallpaper);

            RenderEffect blur = RenderEffect.createBlurEffect(10f, 10f, Shader.TileMode.CLAMP);
            RenderEffect effect = createMultiInputEffect(shader, blur);
            if (effect == null) throw new IllegalStateException("runtime shader effect unavailable");
            sEffect = effect;
            sShader = shader;
            sHostContext = host.getApplicationContext() != null ? host.getApplicationContext() : host;
            try {
                sHostContext.registerReceiver(WALLPAPER_CHANGED, new IntentFilter(Intent.ACTION_WALLPAPER_CHANGED));
            } catch (Throwable t) {
                XposedBridge.log(TAG + "wallpaper receiver unavailable: " + t);
            }
            XposedBridge.log(TAG + "original desktop glass engine ready: " + count + " uniforms, "
                    + VIEW_W + "x" + VIEW_H + ", " + DIGIT_VARIATION);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "init failed: " + t);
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

    private static final int WALLPAPER_W = 318;
    private static final int WALLPAPER_H = 693;
    private static final int WALLPAPER_BLUR_RADIUS = 24;

    /**
     * 复现 ColorOS 液态玻璃的壁纸采样输入：读取 FLAG_SYSTEM 当前桌面壁纸，缩为
     * 318x693，再做三次可分离盒式卷积（等效高斯σ≈24），与原厂进程内抓到的纹理逐像素近似。
     * 纹理只用于给玻璃数字内部提供随壁纸变化的折射颜色，不修改系统壁纸或背景。
     */
    private static Bitmap loadWallpaperTexture(Context host) {
        Bitmap source = null;
        ParcelFileDescriptor pfd = null;
        try {
            WallpaperManager wm = WallpaperManager.getInstance(host);
            try {
                pfd = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM);
                if (pfd != null) {
                    BitmapFactory.Options opt = new BitmapFactory.Options();
                    opt.inSampleSize = 4;
                    opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    opt.inScaled = false;
                    source = BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, opt);
                }
            } finally {
                if (pfd != null) try { pfd.close(); } catch (Throwable ignored) {}
            }
            if (source == null) {
                Drawable d = wm.getDrawable(WallpaperManager.FLAG_SYSTEM);
                if (d instanceof android.graphics.drawable.BitmapDrawable
                        && ((android.graphics.drawable.BitmapDrawable) d).getBitmap() != null) {
                    source = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
                }
            }
            if (source == null) return null;
            int sw = source.getWidth(), sh = source.getHeight();
            if (sw <= 0 || sh <= 0) return null;
            Bitmap low = Bitmap.createBitmap(WALLPAPER_W, WALLPAPER_H, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(low);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            canvas.drawBitmap(source, new Rect(0, 0, sw, sh), new RectF(0, 0, WALLPAPER_W, WALLPAPER_H), p);
            int[] px = new int[WALLPAPER_W * WALLPAPER_H];
            low.getPixels(px, 0, WALLPAPER_W, 0, 0, WALLPAPER_W, WALLPAPER_H);
            low.recycle();
            for (int pass = 0; pass < 3; pass++) {
                boxBlurRgb(px, WALLPAPER_W, WALLPAPER_H, WALLPAPER_BLUR_RADIUS);
            }
            Bitmap result = Bitmap.createBitmap(px, WALLPAPER_W, WALLPAPER_H, Bitmap.Config.ARGB_8888);
            XposedBridge.log(TAG + "wallpaper texture generated dynamically " + sw + "x" + sh
                    + " -> " + WALLPAPER_W + "x" + WALLPAPER_H + " blur=" + WALLPAPER_BLUR_RADIUS);
            return result;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "dynamic wallpaper unavailable: " + t);
            return null;
        }
    }

    /**
     * 换壁纸/主题后重新取色：壁纸读取与高斯模糊在后台线程完成，再回主线程更新两个壁纸输入
     * shader并让活动时钟重绘。RuntimeShader与RenderEffect不重建，已展开的通知栏无需收起。
     */
    private static void refreshWallpaperAsync() {
        final Context ctx = sHostContext;
        if (ctx == null || sShader == null || sEffect == null) return;
        synchronized (REFRESH_LOCK) {
            if (sRefreshing) return;
            sRefreshing = true;
        }
        Thread worker = new Thread(() -> {
            try {
                // 广播到达时个别主题引擎尚未完成落盘，留一个极短缓冲再读新壁纸。
                try { Thread.sleep(180L); } catch (InterruptedException ignored) {}
                final Bitmap fresh = loadWallpaperTexture(ctx);
                if (fresh != null) {
                    MAIN.post(() -> {
                        try {
                            RuntimeShader shader = sShader;
                            if (shader != null) {
                                applyWallpaperTextures(shader, fresh);
                                WeakReference<GlassClockView> ref = sActiveView;
                                GlassClockView view = ref == null ? null : ref.get();
                                if (view != null) view.invalidate();
                                XposedBridge.log(TAG + "clock colors refreshed from current wallpaper");
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + "wallpaper refresh apply failed: " + t);
                        } finally {
                            sRefreshing = false;
                        }
                    });
                } else {
                    sRefreshing = false;
                }
            } catch (Throwable t) {
                sRefreshing = false;
                XposedBridge.log(TAG + "wallpaper refresh failed: " + t);
            }
        }, "FCT-GlassWallpaper");
        worker.start();
    }

    private static void applyWallpaperTextures(RuntimeShader shader, Bitmap wallpaper) {
        Matrix matrix = new Matrix();
        matrix.setValues(new float[]{4f, 0f, -110f, 0f, 4f, -246f, 0f, 0f, 1f});
        BitmapShader form = new BitmapShader(wallpaper, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR);
        BitmapShader to = new BitmapShader(wallpaper, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR);
        form.setLocalMatrix(matrix);
        to.setLocalMatrix(matrix);
        setLinearFilter(form);
        setLinearFilter(to);
        shader.setInputShader("formWallpaperTexture", form);
        shader.setInputShader("toWallpaperTexture", to);
    }

    /** 原地把壁纸大幅模糊后作为玻璃折射底图；用三次盒式卷积在设备上快速生成。 */
    private static void boxBlurRgb(int[] px, int w, int h, int r) {
        int[] tmp = new int[px.length];
        int win = r * 2 + 1;
        // 水平方向
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int c = px[row + Math.max(0, Math.min(w - 1, k))];
                sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255;
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = 0xFF000000 | ((sr / win) << 16) | ((sg / win) << 8) | (sb / win);
                int outC = px[row + Math.max(0, Math.min(w - 1, x - r))];
                int inC = px[row + Math.max(0, Math.min(w - 1, x + r + 1))];
                sr += ((inC >> 16) & 255) - ((outC >> 16) & 255);
                sg += ((inC >> 8) & 255) - ((outC >> 8) & 255);
                sb += (inC & 255) - (outC & 255);
            }
        }
        // 垂直方向，写回px
        for (int x = 0; x < w; x++) {
            int sr = 0, sg = 0, sb = 0;
            for (int k = -r; k <= r; k++) {
                int c = tmp[Math.max(0, Math.min(h - 1, k)) * w + x];
                sr += (c >> 16) & 255; sg += (c >> 8) & 255; sb += c & 255;
            }
            for (int y = 0; y < h; y++) {
                px[y * w + x] = 0xFF000000 | ((sr / win) << 16) | ((sg / win) << 8) | (sb / win);
                int outC = tmp[Math.max(0, Math.min(h - 1, y - r)) * w + x];
                int inC = tmp[Math.max(0, Math.min(h - 1, y + r + 1)) * w + x];
                sr += ((inC >> 16) & 255) - ((outC >> 16) & 255);
                sg += ((inC >> 8) & 255) - ((outC >> 8) & 255);
                sb += (inC & 255) - (outC & 255);
            }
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

    private static void setLinearFilter(BitmapShader shader) {
        try {
            Method m = Shader.class.getMethod("setFilterMode", int.class);
            m.invoke(shader, 2); // FILTER_MODE_LINEAR，与反编译的原厂 es0.i() 一致。
        } catch (Throwable ignored) {
        }
    }

    /**
     * 原厂 GlassEffectBuilder 在本机动画级别<3时使用 Blur(content) 作为 u_BlurClockTex
     * 生成折射SDF，content本身为 u_ClockTex；单输入公开API无法提供两个输入，因此沿用
     * 原厂的隐藏重载和完全相同的实参。
     */
    private static RenderEffect createMultiInputEffect(RuntimeShader shader, RenderEffect blur) {
        try {
            Method m;
            try {
                m = RenderEffect.class.getDeclaredMethod("createRuntimeShaderEffect",
                        RuntimeShader.class, String[].class, RenderEffect[].class, Float.TYPE);
            } catch (NoSuchMethodException e) {
                m = RenderEffect.class.getDeclaredMethod("createRuntimeShaderEffect",
                        RuntimeShader.class, String[].class, RenderEffect[].class);
            }
            m.setAccessible(true);
            String[] names = {"u_BlurClockTex", "u_ClockTex"};
            RenderEffect[] inputs = {blur, null};
            float edge = Math.max(Math.max(10f, 10f), Math.max(VIEW_W, VIEW_H) * 0.5f * 0.111111164f) + 1f;
            Object result = m.getParameterTypes().length == 4
                    ? m.invoke(null, shader, names, inputs, edge)
                    : m.invoke(null, shader, names, inputs);
            return result instanceof RenderEffect ? (RenderEffect) result : null;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "multi-input RenderEffect unavailable: " + t);
            return null;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        boolean alreadyInitialized = sInitialized;
        initialize(getContext());
        sActiveView = new WeakReference<>(this);
        // 停用期间可能换过壁纸/主题：新挂载的时钟主动复核一次当前背景色。
        if (alreadyInitialized && sEffect != null) refreshWallpaperAsync();
        for (int i = 0; i < 5; i++) {
            TextView g = mGlyphs[i];
            if (sTypeface != null) {
                g.setTypeface(sTypeface);
                g.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, DIGIT_TEXT_PX);
                g.setFontFeatureSettings("tnum");
            }
            // 正常路径：字体色是着色器的灰度分类标记；着色器不可用时回退为纯白字体。
            g.setTextColor(sEffect != null ? DIGIT_MASK_COLORS[i] : 0xFFFFFFFF);
        }
        if (sEffect != null) setRenderEffect(sEffect);
    }

    @Override protected void onDetachedFromWindow() {
        try { setRenderEffect(null); } catch (Throwable ignored) {}
        super.onDetachedFromWindow();
    }
}
