package com.panl.hook.plugin.tuner.legacy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.app.WallpaperManager;

import java.lang.ref.WeakReference;
import java.util.concurrent.CopyOnWriteArrayList;

import de.robv.android.xposed.XposedBridge;

/**
 * 旧芯片专场通知/控制中心的静态背景。
 *
 * 从 WallpaperManager 读取当前「桌面」壁纸，缩到很低的分辨率后先压暗，再做一次真正的
 * 可分离高斯卷积，结果缓存为不可变 Bitmap。之后每帧只做一次 bilinear 位图绘制，
 * 不再调用 RenderEffect/BlurDrawable/平台实时模糊。耗时只发生在首次生成或壁纸变化时，
 * 生成在后台线程完成，不占用 UI 线程和每一帧的 GPU 模糊。
 */
final class StaticWallpaperBackground {
    private static final String LOG_TAG = "FCT-LegacyBlur: ";
    /**
     * 缓存宽度。做完大半径高斯后只剩低频亮度渐变，120×264 已足够平滑；
     * 相比 240×528 缓存小 4 倍、CPU 一次卷积约省 8 倍，每次绘制只采样一张约124KB的图。
     */
    private static final int CACHE_WIDTH = 120;
    /** 相对 1440 宽屏幕拟合的约 210px 高斯模糊；缩到 CACHE_WIDTH 后 σ≈17.5。 */
    private static final float FULL_WIDTH_BLUR_SIGMA = 210.0f;
    private static final float REFERENCE_WIDTH = 1440.0f;
    /** 先压暗到 69.3%，颜色拟合自用户给出的暗绿色静态背景参考图。 */
    private static final int DARKEN_PER_MILLE = 693;
    private static final long RETRY_DELAY_MS = 30_000L;

    private static final Object LOCK = new Object();
    private static Context sApp;
    private static HandlerThread sWorkerThread;
    private static Handler sWorker;
    private static Handler sMain;
    private static volatile Bitmap sBitmap;
    private static int sGeneration;
    private static boolean sBuilding;
    private static long sNotBefore;
    private static final CopyOnWriteArrayList<Runnable> sReadyListeners = new CopyOnWriteArrayList<>();
    private static WeakReference<Drawable> sLastScrim = new WeakReference<>(null);
    // 只开双线性放大；不在每帧做抖动/透明混合，后面把缓存 Bitmap 标记为不含 alpha。
    private static final Paint DRAW_PAINT = new Paint(Paint.FILTER_BITMAP_FLAG);
    // 面板呼出/收起时沿用 ColorOS 自己的 blurAmount 透明度；仅在过渡帧使用，稳定后走不透明 DRAW_PAINT。
    private static final Paint DRAW_ALPHA_PAINT = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final RectF DRAW_DST = new RectF();

    private StaticWallpaperBackground() {
    }

    private static final BroadcastReceiver WALLPAPER_RECEIVER = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            invalidate("wallpaper changed");
        }
    };

    static void log(String message) {
        XposedBridge.log(LOG_TAG + message);
    }

    /** 在 SystemUI 主进程初始化时调用；不会在调用线程读取或处理壁纸。 */
    static void start(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        synchronized (LOCK) {
            if (sApp == app && sWorker != null) return;
            sApp = app;
            sMain = new Handler(Looper.getMainLooper());
            sWorkerThread = new HandlerThread("FCT-StaticWallpaper", Process.THREAD_PRIORITY_BACKGROUND);
            sWorkerThread.start();
            sWorker = new Handler(sWorkerThread.getLooper());
            try {
                IntentFilter filter = new IntentFilter(Intent.ACTION_WALLPAPER_CHANGED);
                app.registerReceiver(WALLPAPER_RECEIVER, filter);
            } catch (Throwable t) {
                log("staticWallpaper register receiver failed: " + t);
            }
        }
        schedule("startup", true);
    }

    static void invalidate(String reason) {
        schedule(reason, true);
    }

    /** 当前已发布的小缓存；可能为 null（尚未生成）。仅用于读取，不可修改或 recycle。 */
    static Bitmap currentBitmap() {
        return sBitmap;
    }

    /** 在已有的后台壁纸线程上排队做一次性的派生工作（例如桌面抽屉预放大缓存）。 */
    static void postBackground(Runnable work) {
        Handler worker;
        synchronized (LOCK) {
            worker = sWorker;
        }
        if (worker != null && work != null) worker.post(work);
    }

    static void postMain(Runnable work) {
        Handler main = sMain;
        if (main != null && work != null) main.post(work);
    }

    /**
     * 新静态小缓存发布时在主线程通知。调用方可在回调里准备显示分辨率派生缓存，
     * 避免把放大工作留到抽屉第一帧/滚动帧。若已有缓存，立即投递一次。
     */
    static void addCacheListener(Runnable listener) {
        if (listener == null) return;
        sReadyListeners.addIfAbsent(listener);
        if (sBitmap != null) postMain(listener);
    }

    private static void schedule(final String reason, boolean clearOld) {
        final int generation;
        final Context app;
        synchronized (LOCK) {
            if (sWorker == null) return;
            long now = SystemClock.elapsedRealtime();
            if (!clearOld && (sBuilding || now < sNotBefore)) return;
            generation = ++sGeneration;
            sBuilding = true;
            sNotBefore = 0L;
            if (clearOld) {
                sBitmap = null;
                sWorker.removeCallbacksAndMessages(null);
            }
            app = sApp;
        }
        sWorker.post(() -> generate(generation, reason, app));
    }

    private static void generate(int generation, String reason, Context app) {
        long started = SystemClock.elapsedRealtime();
        Bitmap result = null;
        String sourceInfo = "";
        try {
            RenderResult r = render(app);
            result = r.bitmap;
            sourceInfo = r.sourceInfo;
        } catch (Throwable t) {
            log("staticWallpaper pre-render failed: " + t);
        }
        long elapsed = SystemClock.elapsedRealtime() - started;
        boolean accepted = false;
        synchronized (LOCK) {
            if (generation != sGeneration) {
                // 生成期间壁纸又变化：丢弃旧结果，不覆盖新一代缓存。
            } else {
                sBuilding = false;
                if (result != null) {
                    sBitmap = result;
                    sNotBefore = 0L;
                    accepted = true;
                } else {
                    sNotBefore = SystemClock.elapsedRealtime() + RETRY_DELAY_MS;
                }
            }
        }
        if (result != null && !accepted) {
            result.recycle();
            return;
        }
        if (accepted) {
            log("staticWallpaper cached " + result.getWidth() + "x" + result.getHeight()
                    + " source=" + sourceInfo + " darkenPermille=" + DARKEN_PER_MILLE
                    + " sigmaCache=" + (CACHE_WIDTH * FULL_WIDTH_BLUR_SIGMA / REFERENCE_WIDTH)
                    + " bytes=" + result.getAllocationByteCount() + " renderMs=" + elapsed
                    + " reason=" + reason);
            Handler main = sMain;
            if (main != null) {
                main.post(() -> {
                    Drawable d = sLastScrim.get();
                    if (d != null) {
                        try {
                            d.invalidateSelf();
                        } catch (Throwable ignored) {
                        }
                    }
                    for (Runnable listener : sReadyListeners) {
                        try {
                            listener.run();
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        }
    }

    /**
     * 给 ScrimView 背景使用。缓存未就绪时返回 false，调用方先画深灰兜底；
     * 同时只触发一次后台生成，绝不在绘制线程做高斯。
     */
    static boolean draw(Canvas canvas, Rect bounds, Drawable owner) {
        return draw(canvas, bounds, owner, 255);
    }

    /**
     * 按系统动画当前的不透明度绘制同一张静态壁纸。
     * 通知/控制中心原背景通过 ViewBlurProxy.blurAmount 在0..1间变化完成遮罩过渡；
     * 替换成静态位图后必须继续使用该透明度，否则第一帧就整屏不透明会遮住底层应用，
     * 表现为下滑时旧页面瞬间消失、没有呼出过渡。alpha=255 时仍走原来的不透明热路径。
     */
    static boolean draw(Canvas canvas, Rect bounds, Drawable owner, int alpha) {
        if (canvas == null || bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
            return false;
        }
        // 原实现在每帧 new WeakReference，抽屉滚动这类连续重绘会持续制造对象。
        // 只有 owner 真正变化时才替换；仍只保留一个弱引用，不阻碍旧 Drawable 回收。
        if (owner != null) {
            Drawable old = sLastScrim.get();
            if (old != owner) sLastScrim = new WeakReference<>(owner);
        }
        Bitmap b = sBitmap;
        if (b == null || b.isRecycled()) {
            schedule("first draw / retry", false);
            return false;
        }
        alpha = Math.max(0, Math.min(255, alpha));
        if (alpha == 0) return true;
        float scale = Math.max(bounds.width() / (float) b.getWidth(),
                bounds.height() / (float) b.getHeight());
        float dw = b.getWidth() * scale;
        float dh = b.getHeight() * scale;
        float left = bounds.left + (bounds.width() - dw) * 0.5f;
        float top = bounds.top + (bounds.height() - dh) * 0.5f;
        int save = canvas.save();
        canvas.clipRect(bounds);
        DRAW_DST.set(left, top, left + dw, top + dh);
        Paint paint = DRAW_PAINT;
        if (alpha < 255) {
            DRAW_ALPHA_PAINT.setAlpha(alpha);
            paint = DRAW_ALPHA_PAINT;
        }
        canvas.drawBitmap(b, null, DRAW_DST, paint);
        canvas.restoreToCount(save);
        return true;
    }

    private static final class RenderResult {
        final Bitmap bitmap;
        final String sourceInfo;

        RenderResult(Bitmap bitmap, String sourceInfo) {
            this.bitmap = bitmap;
            this.sourceInfo = sourceInfo;
        }
    }

    private static RenderResult render(Context app) throws Exception {
        WallpaperManager wm = WallpaperManager.getInstance(app);
        Bitmap source = null;
        String from = "";
        ParcelFileDescriptor pfd = null;
        try {
            pfd = wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM);
            if (pfd != null) {
                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = 4;
                opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
                opt.inScaled = false;
                source = BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, opt);
                from = "file";
            }
        } catch (Throwable t) {
            log("staticWallpaper wallpaper file unavailable: " + t);
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (source == null) {
            try {
                Drawable d = wm.getDrawable(WallpaperManager.FLAG_SYSTEM);
                if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                    Bitmap original = ((BitmapDrawable) d).getBitmap();
                    source = original.copy(Bitmap.Config.ARGB_8888, false);
                    from = "drawable";
                } else if (d != null) {
                    int w = Math.max(1, d.getIntrinsicWidth());
                    int h = Math.max(1, d.getIntrinsicHeight());
                    Bitmap tmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(tmp);
                    c.drawColor(Color.BLACK);
                    d.setBounds(0, 0, w, h);
                    d.draw(c);
                    source = tmp;
                    from = "drawable-render";
                }
            } catch (Throwable t) {
                log("staticWallpaper drawable fallback failed: " + t);
            }
        }
        if (source == null) throw new IllegalStateException("current system wallpaper unavailable");
        int sourceW = source.getWidth();
        int sourceH = source.getHeight();
        if (sourceW <= 0 || sourceH <= 0) throw new IllegalStateException("empty wallpaper bitmap");
        int outW = CACHE_WIDTH;
        int outH = Math.max(1, Math.round(outW * (float) sourceH / sourceW));

        // 1) 读取当前桌面壁纸，先以 bilinear 抽样到缓存尺寸；2) 暗化（线性乘 0.693）。
        Bitmap low = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas lowCanvas = new Canvas(low);
        lowCanvas.drawColor(Color.BLACK);
        Paint scalePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        lowCanvas.drawBitmap(source, new Rect(0, 0, sourceW, sourceH),
                new RectF(0, 0, outW, outH), scalePaint);
        int[] pixels = new int[outW * outH];
        low.getPixels(pixels, 0, outW, 0, 0, outW, outH);
        low.recycle();
        source.recycle();
        for (int i = 0; i < pixels.length; i++) {
            int c = pixels[i];
            int r = (((c >>> 16) & 0xff) * DARKEN_PER_MILLE + 500) / 1000;
            int g = (((c >>> 8) & 0xff) * DARKEN_PER_MILLE + 500) / 1000;
            int b = ((c & 0xff) * DARKEN_PER_MILLE + 500) / 1000;
            pixels[i] = 0xff000000 | (r << 16) | (g << 8) | b;
        }

        // 3) 真正的静态高斯：在低分辨率图上做两遍可分离卷积（不是 BlurDrawable/RenderEffect）。
        float sigma = outW * FULL_WIDTH_BLUR_SIGMA / REFERENCE_WIDTH;
        int radius = Math.max(1, (int) Math.ceil(sigma * 3.0f));
        int taps = radius * 2 + 1;
        float[] kernel = new float[taps];
        double sum = 0.0;
        for (int k = -radius; k <= radius; k++) {
            double v = Math.exp(-(k * k) / (2.0 * sigma * sigma));
            kernel[k + radius] = (float) v;
            sum += v;
        }
        for (int i = 0; i < taps; i++) kernel[i] /= (float) sum;

        int[] horizontal = new int[pixels.length];
        for (int y = 0; y < outH; y++) {
            int row = y * outW;
            for (int x = 0; x < outW; x++) {
                float r = 0.0f, g = 0.0f, b = 0.0f;
                for (int k = -radius; k <= radius; k++) {
                    int sx = x + k;
                    if (sx < 0) sx = 0;
                    else if (sx >= outW) sx = outW - 1;
                    int c = pixels[row + sx];
                    float weight = kernel[k + radius];
                    r += ((c >>> 16) & 0xff) * weight;
                    g += ((c >>> 8) & 0xff) * weight;
                    b += (c & 0xff) * weight;
                }
                horizontal[row + x] = 0xff000000 | (clampByte(r) << 16) | (clampByte(g) << 8) | clampByte(b);
            }
        }
        for (int y = 0; y < outH; y++) {
            for (int x = 0; x < outW; x++) {
                float r = 0.0f, g = 0.0f, b = 0.0f;
                for (int k = -radius; k <= radius; k++) {
                    int sy = y + k;
                    if (sy < 0) sy = 0;
                    else if (sy >= outH) sy = outH - 1;
                    int c = horizontal[sy * outW + x];
                    float weight = kernel[k + radius];
                    r += ((c >>> 16) & 0xff) * weight;
                    g += ((c >>> 8) & 0xff) * weight;
                    b += (c & 0xff) * weight;
                }
                pixels[y * outW + x] = 0xff000000 | (clampByte(r) << 16) | (clampByte(g) << 8) | clampByte(b);
            }
        }
        Bitmap out = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888);
        // 所有像素由 opaque wallpaper 计算得到；告诉 HWUI 不必为每帧做 alpha blending。
        out.setHasAlpha(false);
        return new RenderResult(out, from + ":" + sourceW + "x" + sourceH + " sigmaFull=" + FULL_WIDTH_BLUR_SIGMA + " radiusCache=" + radius);
    }

    private static int clampByte(float v) {
        int i = Math.round(v);
        if (i < 0) return 0;
        if (i > 255) return 255;
        return i;
    }
}
