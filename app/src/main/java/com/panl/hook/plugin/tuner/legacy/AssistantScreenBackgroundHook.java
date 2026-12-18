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

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 负一屏（ColorOS「速览」com.coloros.assistantscreen）静态壁纸背景。
 *
 * 实机 ColorOS 17 的速览窗口由 mv.o 承载，rv.k 选择 rv.h（WallpaperBlur）作为整屏背景。
 * rv.h 通过 mv.h 管理两张全屏 View，并由壁纸服务持续下发已模糊的 BitmapDrawable，
 * 在切换/滚动时做透明度和位图切换。本 Hook 只在第五项开关开启时：
 *   - 跳过 rv.h 的壁纸订阅与动态下发交换，不再请求/绘制壁纸服务下发的模糊图；
 *   - 把 mv.h 的全屏背景 View 换成 StaticWallpaperDrawable，复用与通知/控制中心完全相同
 *     的当前桌面壁纸——压暗到69.3%、静态高斯、120×264缓存，直接双线性绘制；
 *   - 隐藏 mv.h 的第三个加载遮罩 View f()：它由主题色设置背景、alpha=f*0.4，
 *     亮色是黑色、暗色是白色；原逻辑由 rv.h.f() 调 mv.h.i() 淡出，但本 Hook 替换
 *     rv.h.f() 时会跳过它。不隐藏会在暗色静态底上叠40%白色而发灰，亮色则叠黑色；
 *     静态底已就绪无需这层动态壁纸加载遮罩；
 *   - 保留 rv.h/rv.k 之外的卡片、点击、列表、滚动和窗口进出透明度动画。
 * 默认关闭、键缺失、未开启时完全不介入，原速览动态背景保持原样。
 */
public final class AssistantScreenBackgroundHook {
    private static final String TAG = "FCT-AssistantBg: ";
    private static boolean sInstalled;
    private static volatile boolean sEnabled;
    private static volatile boolean sAppliedThisProcess;
    private static volatile Context sApp;
    private static boolean sObserved;

    private AssistantScreenBackgroundHook() {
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

    /** 读取第五键；缺失/0/异常一律关闭且不启动任何预渲染。 */
    private static boolean refresh(Context context) {
        if (context == null) return false;
        try {
            Context app = context.getApplicationContext();
            if (app != null) sApp = app;
            boolean on = Settings.Global.getInt(context.getContentResolver(),
                    Const.K_OLDCHIP_ASSISTANT_SCREEN_BLUR_OFF, 0) != 0;
            sEnabled = on;
            if (on) {
                // 开关为1：首次启动后立刻在独立后台线程预渲染；若进程在设置切换时还活着，
                // ContentObserver 也会在用户打开负一屏之前触发这里，避免首次展开才计算。
                StaticWallpaperBackground.start(context);
            }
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
            final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    boolean on = refresh(context);
                    log("flag changed -> " + on);
                }
            };
            context.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Const.K_OLDCHIP_ASSISTANT_SCREEN_BLUR_OFF),
                    false, observer);
        } catch (Throwable t) {
            sObserved = false;
            log("observe flag failed: " + t);
        }
    }

    private static void attach(Context context) {
        if (context == null) return;
        observe(context);
        refresh(context);
    }

    /**
     * 进程内一旦接管过背景，关闭开关后保留当前静态图直到速览进程/手机重启。
     * 这样开关从1→0不会在已运行进程里留下半初始化的占位背景；新进程读到0时
     * sAppliedThisProcess=false，完全不安装替换，走系统原动态壁纸。
     */
    private static boolean useStatic() {
        boolean on = refresh(appContext());
        if (on) sAppliedThisProcess = true;
        return sAppliedThisProcess;
    }

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        try {
            Context early = appContext();
            if (early != null) attach(early);
            // 进程若在模块回调时还没有 Application，则在 Application.onCreate 后补挂观察者
            // 并预渲染（仅在第五键已经是1时）。默认关闭时这段不产生任何壁纸读取/CPU工作。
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

            Class<?> mvH = Class.forName("mv.h", false, cl);
            Class<?> rvH = Class.forName("rv.h", false, cl);

            // mv.h 构造完成后即接管它的两个全屏背景 View（仅在开关为1时）。
            XposedBridge.hookAllConstructors(mvH, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!useStatic()) return;
                    applyStatic(param.thisObject);
                }
            });

            // rv.h.b()：原实现开始订阅壁纸服务并接收动态模糊位图；开启时整体跳过，只确保静态背景。
            XposedBridge.hookAllMethods(rvH, "b", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!useStatic()) return;
                        Object mv = XposedHelpers.getObjectField(param.thisObject, "b");
                        applyStatic(mv);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("rv.h.b intercept failed: " + t);
                    }
                }
            });

            // rv.h.f()：原实现把背景切到 statement/default 图；开启时保留静态背景。
            XposedBridge.hookAllMethods(rvH, "f", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!useStatic()) return;
                        Object mv = XposedHelpers.getObjectField(param.thisObject, "b");
                        applyStatic(mv);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("rv.h.f intercept failed: " + t);
                    }
                }
            });

            // 任何仍到达 mv.h 的动态壁纸下发：开启时丢弃，不让它覆盖静态图或走原跨图动画。
            XposedBridge.hookAllMethods(mvH, "a", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length != 1
                            || !(param.args[0] instanceof Drawable)) {
                        return;
                    }
                    try {
                        if (!useStatic()) return;
                        // 不调用原方法，也不 recycle 来源动态位图（由系统原回调持有/回收）。
                        applyStatic(param.thisObject);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("mv.h.a intercept failed: " + t);
                    }
                }
            });

            // 关闭时绝不能拦；开启时原 k() 会建立 RxWallpaperChangeMonitor 订阅。
            XposedBridge.hookAllMethods(mvH, "k", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!useStatic()) return;
                        applyStatic(param.thisObject);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("mv.h.k intercept failed: " + t);
                    }
                }
            });

            // 原 b() 可能把背景恢复成占位图；开启时改为确保静态图，保留原占位/引导逻辑跳过。
            XposedBridge.hookAllMethods(mvH, "b", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!useStatic()) return;
                        applyStatic(param.thisObject);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("mv.h.b intercept failed: " + t);
                    }
                }
            });
            log("installed assistant background hooks enabled=" + sEnabled);
        } catch (Throwable t) {
            log("install failed: " + t);
        }
    }

    /** 将 mv.h 的 d()/e() 两张背景 View 设置为同一个静态壁纸绘制器（各自独立 Drawable）。 */
    private static void applyStatic(Object mvH) {
        try {
            Object d = XposedHelpers.callMethod(mvH, "d");
            Object e = XposedHelpers.callMethod(mvH, "e");
            installDrawable(d);
            installDrawable(e);
            hideLoadingOverlay(mvH);
        } catch (Throwable t) {
            log("applyStatic failed: " + t);
        }
    }

    /**
     * 静态接管时移除 mv.h 的第三张全屏加载遮罩 f()。
     *
     * Android 资源 setting_login_default_icon_color：日间 #ff000000、夜间 #ffffffff。
     * 原构造把它当 background、alpha=0；mv.h.m(progress) 会把它调到 progress*0.4。
     * 原 rv.h.f()（statement view 显示）会调 mv.h.i() 在250ms内把 alpha 淡到0并隐藏；
     * 我们拦截 rv.h.f() 后这段不会执行，于是它永久以40%叠在静态背景上：
     *   - 亮色叠40%黑，之前看起来较深只是因为遮罩恰好压暗；
     *   - 暗色叠40%白，暗绿静态壁纸被抬到约RGB(110,115,107)，明显发灰、异常。
     * 仅当该 View 已加入 mv.o（getParent()!=null）时隐藏，避免误碰未挂载对象；
     * setVisibility(GONE) 后 mv.h.m() 的 "if (f.getVisibility()==0)" 不再改它。
     */
    private static void hideLoadingOverlay(Object mvH) {
        try {
            Object fObj = XposedHelpers.callMethod(mvH, "f");
            if (!(fObj instanceof android.view.View)) return;
            android.view.View loading = (android.view.View) fObj;
            if (loading.getParent() == null) return;
            int vis = loading.getVisibility();
            float alpha = loading.getAlpha();
            if (vis == android.view.View.GONE && alpha == 0.0f) return;
            Object bg = loading.getBackground();
            loading.setVisibility(android.view.View.GONE);
            loading.setAlpha(0.0f);
            log("loading overlay hidden visibility=" + vis + " alpha=" + alpha
                    + " bg=" + (bg == null ? "null" : bg.getClass().getName()));
        } catch (Throwable t) {
            log("hideLoadingOverlay failed: " + t);
        }
    }

    private static void installDrawable(Object viewObj) {
        if (!(viewObj instanceof android.view.View)) return;
        android.view.View v = (android.view.View) viewObj;
        if (!(v.getBackground() instanceof StaticWallpaperDrawable)) {
            v.setBackground(new StaticWallpaperDrawable());
            log("background view -> StaticWallpaperDrawable " + v.getClass().getName()
                    + " " + v.getWidth() + "x" + v.getHeight());
        }
    }

    /**
     * 自有 Drawable，只做普通静态位图绘制。它不暴露 BitmapDrawable，避免原 mv.h 的
     * 跨图回收逻辑误回收共享缓存；缓存未就绪时画深灰占位，后台生成完由
     * StaticWallpaperBackground 通过 invalidateSelf 自动刷新成静态壁纸。
     */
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
