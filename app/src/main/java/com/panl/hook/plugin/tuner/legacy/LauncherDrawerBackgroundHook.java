package com.panl.hook.plugin.tuner.legacy;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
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
                        View v = (View) param.thisObject;
                        remember(v);
                        if (!useStatic()) return;
                        // 不再执行 rr7/sr7 原动态位图应用；清掉主题前景遮罩并装静态壁纸。
                        applyStatic(v);
                        param.setResult(null);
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
        v.setBackground(new StaticWallpaperDrawable());
        log("OplusStaticBlurView -> StaticWallpaperDrawable size=" + v.getWidth() + "x" + v.getHeight());
    }

    /** 自有 Drawable，只直接绘制同一份120×264静态缓存；未就绪短暂画深灰占位。 */
    private static final class StaticWallpaperDrawable extends Drawable {
        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect bounds = getBounds();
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
}
