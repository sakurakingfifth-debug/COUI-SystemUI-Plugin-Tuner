package com.panl.hook.plugin.tuner.legacy;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import java.lang.ref.WeakReference;
import java.util.concurrent.CopyOnWriteArrayList;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 系统桌面（OplusLauncher）应用抽屉静态壁纸背景。
 *
 * 实机 ColorOS 17 的抽屉背景由 defpackage.ur7（日志名 OplusStaticBlurView）承载：
 * 它实现 fs0，接收壁纸模糊服务生成的 Bitmap 对（onBlurBitmapChanged），经 rr7/sr7
 * 异步回调设置 BitmapDrawable 背景并加主题前景色；展开抽屉时由过渡控制器调整 alpha。
 * 本 Hook 仅在第六键开启时丢弃这些动态模糊位图下发，把 ur7 的背景换成与通知/控制中心、
 * 负一屏相同的 StaticWallpaperDrawable；不触碰应用列表、图标、搜索、滚动或过渡 alpha。
 * 默认关闭/键缺失/未开启完全走系统原样。已接管进程内关闭时保留静态，重启桌面或手机恢复。
 */
public final class LauncherDrawerBackgroundHook {
    private static final String TAG = "FCT-DrawerBg: ";
    private static boolean sInstalled;
    private static volatile boolean sEnabled;
    private static volatile boolean sAppliedThisProcess;
    private static volatile Context sApp;
    private static boolean sObserved;
    private static final CopyOnWriteArrayList<WeakReference<View>> sBlurViews = new CopyOnWriteArrayList<>();

    private LauncherDrawerBackgroundHook() {
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + msg);
    }

    private static Context appContext() {
        Context ctx = sApp;
        if (ctx != null) return ctx;
        try {
            Context c = AppCtx.current();
            if (c != null) {
                Context app = c.getApplicationContext();
                sApp = app != null ? app : c;
                return sApp;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean refresh(Context context) {
        if (context == null) return false;
        try {
            Context app = context.getApplicationContext();
            if (app != null) sApp = app;
            boolean on = Settings.Global.getInt(context.getContentResolver(),
                    Const.K_OLDCHIP_APP_DRAWER_BLUR_OFF, 0) != 0;
            sEnabled = on;
            if (on) StaticWallpaperBackground.start(context);
            return on;
        } catch (Throwable t) {
            sEnabled = false;
            return false;
        }
    }

    private static void observe(final Context context) {
        if (sObserved || context == null) return;
        sObserved = true;
        try {
            context.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Const.K_OLDCHIP_APP_DRAWER_BLUR_OFF),
                    false, new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange, Uri uri) {
                            boolean on = refresh(context);
                            log("flag changed -> " + on + " applied=" + sAppliedThisProcess);
                            if (on) applyAll();
                        }
                    });
        } catch (Throwable t) {
            sObserved = false;
            log("observe flag failed: " + t);
        }
    }

    private static void attach(Context context) {
        if (context == null) return;
        observe(context);
        refresh(context);
        if (sEnabled) {
            sAppliedThisProcess = true;
            applyAll();
        }
    }

    /**
     * 进程内一旦接管就保留静态背景直到桌面/手机重启；新进程读到0时 applied=false，
     * 所有 Hook 都直接放行系统原逻辑。
     */
    private static boolean useStatic() {
        boolean on = refresh(appContext());
        if (on) {
            sAppliedThisProcess = true;
            return true;
        }
        return sAppliedThisProcess;
    }

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        try {
            // 小缓存每次生成完时，主线程通知我们提前准备1440×3168显示缓存。
            StaticWallpaperBackground.addCacheListener(LauncherDrawerBackgroundHook::onStaticCacheReady);
            Context early = appContext();
            if (early != null) attach(early);
            XposedBridge.hookAllMethods(android.app.Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        attach((Context) param.thisObject);
                    } catch (Throwable t) {
                        log("Application.onCreate hook failed: " + t);
                    }
                }
            });

            // R8 混淆名 ur7；运行时类为 defpackage.ur7 / 日志名 OplusStaticBlurView。
            Class<?> staticBlurView = Class.forName("ur7", false, cl);
            XposedBridge.hookAllConstructors(staticBlurView, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof View)) return;
                        View v = (View) param.thisObject;
                        remember(v);
                        if (useStatic()) applyStatic(v);
                    } catch (Throwable t) {
                        log("ur7 constructor hook failed: " + t);
                    }
                }
            });
            XposedBridge.hookAllMethods(staticBlurView, "onBlurBitmapChanged", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof View)) return;
                        final View v = (View) param.thisObject;
                        remember(v);
                        if (!useStatic()) return;
                        // 不再执行 rr7/sr7 原动态位图应用。壁纸服务回调可能在后台线程，
                        // 原实现自己post到主线程；我们的View替换也必须回主线程执行。
                        param.setResult(null);
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            applyStatic(v);
                        } else {
                            new Handler(Looper.getMainLooper()).post(() -> applyStatic(v));
                        }
                    } catch (Throwable t) {
                        log("onBlurBitmapChanged intercept failed: " + t);
                    }
                }
            });
            log("installed drawer hooks enabled=" + sEnabled);
        } catch (Throwable t) {
            log("install failed: " + t);
        }
    }

    private static void remember(View v) {
        for (WeakReference<View> ref : sBlurViews) {
            if (ref.get() == v) return;
        }
        sBlurViews.add(new WeakReference<>(v));
    }

    private static void applyAll() {
        if (!sEnabled) return;
        for (WeakReference<View> ref : sBlurViews) {
            View v = ref.get();
            if (v != null) applyStatic(v);
        }
    }

    private static void applyStatic(View v) {
        if (v.getBackground() instanceof StaticWallpaperDrawable) return;
        // 原 rr7 会给 ur7 加一个主题前景色遮罩；我们的静态图已经压暗到69.3%，无需叠加。
        try {
            v.setForeground(null);
        } catch (Throwable ignored) {
        }
        StaticWallpaperDrawable bg = new StaticWallpaperDrawable();
        v.setBackground(bg);
        prepareForView(bg, v);
        log("OplusStaticBlurView -> StaticWallpaperDrawable size=" + v.getWidth() + "x" + v.getHeight());
    }

    /**
     * ur7 在桌面待机时宽高还是0；不能等第一次展开布局才派生显示缓存。
     * 此时用进程窗口/屏幕的物理分辨率预派生，布局后若实际bounds不同再按实际尺寸重建。
     */
    private static void prepareForView(StaticWallpaperDrawable bg, View v) {
        int w = v.getWidth();
        int h = v.getHeight();
        if (w <= 0 || h <= 0) {
            Context app = sApp;
            if (app != null) {
                android.util.DisplayMetrics dm = app.getResources().getDisplayMetrics();
                w = dm.widthPixels;
                h = dm.heightPixels;
            }
        }
        bg.prepare(w, h);
    }

    private static void onStaticCacheReady() {
        if (!sEnabled && !sAppliedThisProcess) return;
        for (WeakReference<View> ref : sBlurViews) {
            View v = ref.get();
            if (v != null && v.getBackground() instanceof StaticWallpaperDrawable) {
                prepareForView((StaticWallpaperDrawable) v.getBackground(), v);
            }
        }
    }

    /**
     * 抽屉优化：不复用120×264小缓存做每帧整屏双线性放大。
     * 小缓存生成后，在后台线程一次性放大成与全屏背景View同尺寸的显示位图（默认
     * 1440×3168，ARGB_8888约17.4MiB），并在主线程发布。之后滚动期间 Drawable.draw
     * 只做零分配的1:1不透明位图直绘；不再每帧缩放/滤波、save/clip或new对象。
     * 小缓存仍是唯一算法源，壁纸广播重建小缓存后会自动派生新的显示位图。
     */
    private static final class StaticWallpaperDrawable extends Drawable {
        private static final Paint DRAW_OPAQUE = new Paint();
        private final Rect mBounds = new Rect();
        private volatile DisplayBitmap mDisplay;
        private Bitmap mRequestedSource;
        private int mRequestedWidth;
        private int mRequestedHeight;
        private boolean mRequested;

        @Override
        protected void onBoundsChange(Rect bounds) {
            if (bounds == null) return;
            mBounds.set(bounds);
            prepare(bounds.width(), bounds.height());
        }

        void prepare(int width, int height) {
            Bitmap base = StaticWallpaperBackground.currentBitmap();
            if (width <= 0 || height <= 0 || base == null || base.isRecycled()) return;
            DisplayBitmap cur = mDisplay;
            if (cur != null && cur.source == base && cur.width == width && cur.height == height) return;
            synchronized (this) {
                if (mRequested && mRequestedSource == base
                        && mRequestedWidth == width && mRequestedHeight == height) return;
                mRequestedSource = base;
                mRequestedWidth = width;
                mRequestedHeight = height;
                mRequested = true;
            }
            final Bitmap src = base;
            StaticWallpaperBackground.postBackground(() -> buildDisplay(this, src, width, height));
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = mBounds;
            Bitmap base = StaticWallpaperBackground.currentBitmap();
            if (base != null && !base.isRecycled()) {
                DisplayBitmap d = mDisplay;
                if (d != null && d.width == bounds.width() && d.height == bounds.height()) {
                    // 热路径：缓存大小和位置不变时不分配任何对象，也不调用getBounds()/new WeakReference。
                    int save = canvas.save();
                    canvas.translate(bounds.left, bounds.top);
                    canvas.drawBitmap(d.bitmap, d.sourceRect, d.destRect, DRAW_OPAQUE);
                    canvas.restoreToCount(save);
                    if (d.source != base) prepare(bounds.width(), bounds.height());
                    return;
                }
                // 显示缓存首次构建/壁纸切换期间：先用小缓存低分辨率兜底，绝不阻塞主线程。
                if (!StaticWallpaperBackground.draw(canvas, bounds, this)) {
                    canvas.drawColor(0xFF1E1E1E);
                }
                prepare(bounds.width(), bounds.height());
                return;
            }
            if (!StaticWallpaperBackground.draw(canvas, bounds, this)) {
                canvas.drawColor(0xFF1E1E1E);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    private static final class DisplayBitmap {
        final Bitmap bitmap;
        final Bitmap source;
        final int width;
        final int height;
        final Rect sourceRect;
        final RectF destRect;

        DisplayBitmap(Bitmap bitmap, Bitmap source, int width, int height) {
            this.bitmap = bitmap;
            this.source = source;
            this.width = width;
            this.height = height;
            this.sourceRect = new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
            this.destRect = new RectF(0, 0, width, height);
        }
    }

    private static void buildDisplay(final StaticWallpaperDrawable owner, Bitmap base,
                                     int width, int height) {
        long started = SystemClock.elapsedRealtime();
        Bitmap out = null;
        try {
            out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint upscale = new Paint(Paint.FILTER_BITMAP_FLAG);
            int bw = base.getWidth();
            int bh = base.getHeight();
            float scale = Math.max(width / (float) bw, height / (float) bh);
            float dw = bw * scale;
            float dh = bh * scale;
            float left = (width - dw) * 0.5f;
            float top = (height - dh) * 0.5f;
            Rect fullSource = new Rect(0, 0, bw, bh);
            c.drawBitmap(base, fullSource, new RectF(left, top, left + dw, top + dh), upscale);
            out.setHasAlpha(false);
        } catch (Throwable t) {
            log("display cache build failed: " + t);
            out = null;
        }
        final Bitmap built = out;
        final long elapsed = SystemClock.elapsedRealtime() - started;
        StaticWallpaperBackground.postMain(() -> {
            if (built == null) {
                synchronized (owner) {
                    if (owner.mRequestedSource == base) owner.mRequested = false;
                }
                return;
            }
            DisplayBitmap d = new DisplayBitmap(built, base, width, height);
            owner.mDisplay = d;
            synchronized (owner) {
                if (owner.mRequestedSource == base
                        && owner.mRequestedWidth == width && owner.mRequestedHeight == height) {
                    owner.mRequested = false;
                }
            }
            owner.invalidateSelf();
            log("display cache prepared " + width + "x" + height
                    + " bytes=" + built.getAllocationByteCount() + " buildMs=" + elapsed
                    + " source=" + base.getWidth() + "x" + base.getHeight());
        });
    }
}
