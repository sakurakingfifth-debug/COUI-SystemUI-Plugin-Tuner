package com.panl.hook.plugin.tuner.feature;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.graphics.drawable.Drawable;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 四指手势切换 Android 17 AOSP 应用气泡（App Bubbles）：
 *  - 四指收拢：把当前应用任务转为气泡并展开
 *  - 四指张开：把当前展开的气泡恢复为全屏
 * 开启后同时：
 *  - 强制所有应用（包括非可调整大小应用）支持气泡模式（system_server 放开气泡根任务的 reparent 限制）
 *  - 按需在气泡展开时给气泡窗口背后加模糊
 *
 * SystemUI 进程持有 OPLUS_COMPONENT_SAFE（监听全局触摸）并运行 WMShell（直接持有 BubbleController）；
 * system_server 进程只安装强制支持气泡所需的 WM 钩子。
 */
public final class AppBubbleGestureHook {

    private static final String TAG = "FCT-BubbleGesture";
    private static final String BUBBLE_CONTROLLER = "com.android.wm.shell.bubbles.BubbleController";
    private static final String OPLUS_EX_SERVICE = "OPLUSExService";
    private static final String CB_DESCRIPTOR = "android.os.IOplusExInputCallBack";
    private static final String BUBBLE_CLASS = "com.android.wm.shell.bubbles.Bubble";
    private static final int BLUR_RADIUS_PX = 150;

    private static final int FINGERS = 4;
    // 以四指质心为圆心的均方根半径相对变化判定收拢 / 张开
    private static final float PINCH_RATIO = 0.68f;
    private static final float SPREAD_RATIO = 1.45f;
    private static final float MIN_PINCH_DELTA_PX = 46f;
    private static final float MIN_SPREAD_DELTA_PX = 56f;
    // 起点半径太小时容易把普通抖动当成张开
    private static final float MIN_PINCH_BASE_PX = 55f;

    private static final Object LOCK = new Object();
    private static final Object REG_LOCK = new Object();
    private static final ThreadLocal<Boolean> TL_WOC = new ThreadLocal<>();

    private static boolean sInstalled;
    private static Handler sHandler;
    private static Object sController;
    private static Object sCallbackProxy;
    private static Binder sCallbackBinder;
    private static boolean sRegistered;
    private static ContentObserver sBlurObserver;

    private static boolean sTracking;
    private static boolean sConsumed;
    private static float sMinRadius;
    private static float sMaxRadius;

    // SystemUI 侧设置缓存（间隔 350ms 重新读取）
    private static long sCheckedAt;
    private static boolean sBubbleOn;
    private static boolean sSmallOn;
    private static long sBlurCheckedAt;
    private static boolean sBlurEnabled;
    private static long sIconPackCheckedAt;
    private static boolean sIconPackEnabled;
    private static boolean sIconPackErrLogged;
    private static boolean sLoggedNoService;
    private static boolean sInputErrLogged;
    private static ClassLoader sHostCl;
    private static Method sFlexibleCheckMethod;
    private static boolean sFlexLogged;

    // system_server 侧设置缓存
    private static long sSysCheckedAt;
    private static boolean sSysEnabled;
    private static Context sSysCtx;

    private AppBubbleGestureHook() {
    }

    // ==================== SystemUI 安装 ====================

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        String proc = currentProcessName();
        if (proc != null && !"com.android.systemui".equals(proc)) {
            return;
        }
        sInstalled = true;
        sHostCl = cl;
        ensureHandler();
        boolean controllerHooked = false;
        try {
            Class<?> bc = null;
            try {
                bc = Class.forName(BUBBLE_CONTROLLER, false, cl);
            } catch (Throwable ignored) {
            }
            if (bc == null) {
                log("BubbleController class not found");
            } else {
                XposedBridge.hookAllConstructors(bc, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sController = param.thisObject;
                        log("BubbleController captured");
                        registerBlurObserver(param.thisObject);
                    }
                });
                controllerHooked = true;
            }
        } catch (Throwable t) {
            log("hook BubbleController failed: " + t);
        }
        boolean forceHooked = hookForceAll(cl);
        boolean blurHooked = hookBubbleBlur(cl);
        boolean iconPackHooked = hookBubbleIconPack(cl);
        log("installed controller=" + controllerHooked + " force=" + forceHooked
                + " blur=" + blurHooked + " iconPack=" + iconPackHooked);
        ensureInputMonitor(0);
    }

    private static String currentProcessName() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object name = at.getMethod("currentProcessName").invoke(null);
            if (name instanceof String) return (String) name;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Handler ensureHandler() {
        if (sHandler == null) {
            try {
                Looper main = Looper.getMainLooper();
                if (main != null) sHandler = new Handler(main);
            } catch (Throwable ignored) {
            }
        }
        return sHandler;
    }

    /**
     * 强制所有应用支持气泡：
     *  - DefaultBubblePolicyHelper.isValidToBubble 默认按 supportsMultiWindow 判断，非可调整大小
     *    应用会被立刻折叠；开启时一律放行。
     *  - BubbleResizabilityChecker 仅在通知/便签气泡路径上做可调整大小检查，一并放行。
     */
    private static boolean hookForceAll(ClassLoader cl) {
        boolean ok = false;
        try {
            Class<?> policy = null;
            try {
                policy = Class.forName("com.android.wm.shell.bubbles.util.DefaultBubblePolicyHelper", false, cl);
            } catch (Throwable ignored) {
            }
            if (policy != null) {
                XposedBridge.hookAllMethods(policy, "isValidToBubble", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (isBubbleOn()) param.setResult(Boolean.TRUE);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                ok = true;
            }
        } catch (Throwable t) {
            log("force policy hook failed: " + t);
        }
        try {
            Class<?> checker = null;
            try {
                checker = Class.forName("com.android.wm.shell.bubbles.BubbleResizabilityChecker", false, cl);
            } catch (Throwable ignored) {
            }
            if (checker != null) {
                XposedBridge.hookAllMethods(checker, "isResizableActivity", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (isBubbleOn()) param.setResult(Boolean.TRUE);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                ok = true;
            }
        } catch (Throwable t) {
            log("force checker hook failed: " + t);
        }
        return ok;
    }

    // ==================== 气泡背景模糊 ====================

    private static boolean hookBubbleBlur(ClassLoader cl) {
        boolean ok = false;
        try {
            Class<?> bc = null;
            try {
                bc = Class.forName(BUBBLE_CONTROLLER, false, cl);
            } catch (Throwable ignored) {
            }
            if (bc != null) {
                XposedBridge.hookAllMethods(bc, "addToWindowManagerMaybe", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        scheduleBubbleBlur();
                    }
                });
                ok = true;
            }
        } catch (Throwable t) {
            log("blur window hook failed: " + t);
        }
        try {
            Class<?> data = Class.forName("com.android.wm.shell.bubbles.BubbleData", false, cl);
            XposedBridge.hookAllMethods(data, "setExpandedInternal", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleBubbleBlur();
                }
            });
            ok = true;
        } catch (Throwable t) {
            log("blur data hook failed: " + t);
        }
        // 气泡视图实际展开/收起时刷新模糊；最小化悬浮气泡时 data.isExpanded 仍可能为 true，不能只看数据层。
        try {
            Class<?> stack = Class.forName("com.android.wm.shell.bubbles.BubbleStackView", false, cl);
            XC_MethodHook refresh = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleBubbleBlur();
                }
            };
            XposedBridge.hookAllMethods(stack, "expand", refresh);
            XposedBridge.hookAllMethods(stack, "animateCollapse", refresh);
            ok = true;
        } catch (Throwable t) {
            log("blur stack hook failed: " + t);
        }
        try {
            Class<?> bar = Class.forName("com.android.wm.shell.bubbles.bar.BubbleBarLayerView", false, cl);
            XC_MethodHook refresh = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleBubbleBlur();
                }
            };
            XposedBridge.hookAllMethods(bar, "prepareExpandedView", refresh);
            XposedBridge.hookAllMethods(bar, "collapse", refresh);
            ok = true;
        } catch (Throwable t) {
            log("blur bar hook failed: " + t);
        }
        try {
            Class<?> expanded = Class.forName("com.android.wm.shell.bubbles.BubbleExpandedView", false, cl);
            XposedBridge.hookAllMethods(expanded, "setContentVisibility", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleBubbleBlur();
                }
            });
            ok = true;
        } catch (Throwable t) {
            log("blur expanded hook failed: " + t);
        }
        try {
            Class<?> barExpanded = Class.forName("com.android.wm.shell.bubbles.bar.BubbleBarExpandedView", false, cl);
            XposedBridge.hookAllMethods(barExpanded, "setContentVisibility", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    scheduleBubbleBlur();
                }
            });
            ok = true;
        } catch (Throwable t) {
            log("blur bar expanded hook failed: " + t);
        }
        return ok;
    }

    /**
     * 气泡顶部图标跟随系统桌面图标包样式：
     * PackageManagerBubbleAppInfoProvider.resolveAppInfo 默认用 Icon.createWithResource 加载原始图标，
     * 绕过 Oplus 主题图标引擎；这里在开关开启时改用 applicationInfo.loadUnbadgedIcon() 得到的主题图标。
     */
    private static boolean hookBubbleIconPack(ClassLoader cl) {
        try {
            Class<?> provider = Class.forName(
                    "com.android.wm.shell.bubbles.appinfo.PackageManagerBubbleAppInfoProvider", false, cl);
            Class<?> infoCls = Class.forName(
                    "com.android.wm.shell.bubbles.appinfo.BubbleAppInfo", false, cl);
            final java.lang.reflect.Constructor<?> ctor = infoCls.getConstructor(
                    String.class, Drawable.class, Drawable.class, android.os.UserHandle.class);
            XposedBridge.hookAllMethods(provider, "resolveAppInfo", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!isIconPackOn()) return;
                    try {
                        Object info = param.getResult();
                        if (info == null) return;
                        Object badge = call(info, "getBadgeIcon", new Class<?>[0]);
                        if (!(badge instanceof Drawable)) return;
                        Object name = callQuiet(info, "getAppName", new Class<?>[0]);
                        Object user = callQuiet(info, "getUser", new Class<?>[0]);
                        if (!(user instanceof android.os.UserHandle)) return;
                        Object replaced = ctor.newInstance(
                                name instanceof String ? name : null,
                                badge, badge, user);
                        param.setResult(replaced);
                    } catch (Throwable t) {
                        if (!sIconPackErrLogged) {
                            sIconPackErrLogged = true;
                            log("bubble icon pack replace failed: " + t);
                        }
                    }
                }
            });
            log("icon pack hook installed");
            return true;
        } catch (Throwable t) {
            log("icon pack hook failed: " + t);
            return false;
        }
    }

    private static void registerBlurObserver(Object controller) {
        if (sBlurObserver != null) return;
        try {
            Object ctxObj = getField(controller, "mContext");
            if (!(ctxObj instanceof Context)) return;
            ContentObserver observer = new ContentObserver(ensureHandler()) {
                @Override
                public void onChange(boolean selfChange) {
                    sBlurCheckedAt = 0L;
                    scheduleBubbleBlur();
                }
            };
            ((Context) ctxObj).getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Const.K_APP_BUBBLE_BLUR), false, observer);
            sBlurObserver = observer;
        } catch (Throwable t) {
            log("blur observer failed: " + t);
        }
    }

    private static void scheduleBubbleBlur() {
        Object controller = sController;
        if (controller == null) return;
        Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    applyBubbleBlur();
                } catch (Throwable t) {
                    log("applyBubbleBlur failed: " + t);
                }
            }
        };
        try {
            Object exec = call(controller, "getMainExecutor", new Class<?>[0]);
            if (exec instanceof java.util.concurrent.Executor) {
                ((java.util.concurrent.Executor) exec).execute(task);
                return;
            }
        } catch (Throwable ignored) {
        }
        Handler h = ensureHandler();
        if (h != null) h.post(task);
    }

    /** 在 WMShell main 线程调用：气泡展开且开关开启时给气泡层窗口设置背景模糊。 */
    private static void applyBubbleBlur() {
        Object controller = sController;
        if (controller == null) return;
        Object layer = getField(controller, "mLayerView");
        boolean layerExp = false;
        try {
            layerExp = layer != null && callBool(layer, "isExpanded", new Class<?>[0]);
        } catch (Throwable ignored) {
        }
        Object stack = getField(controller, "mStackView");
        boolean stackExp = false;
        try {
            stackExp = stack != null && callBool(stack, "isExpanded", new Class<?>[0]);
        } catch (Throwable ignored) {
        }
        // 最小化/收起到悬浮气泡时 data.isExpanded 可能仍为 true，BubbleStackView.mIsExpanded 也可能残留 true，
        // 真正的展开状态要看展开内容是否可见。
        boolean stackContentVisible = false;
        if (stackExp) {
            Object eb = getField(stack, "mExpandedBubble");
            Object ev = eb != null ? callQuiet(eb, "getExpandedView", new Class<?>[0]) : null;
            if (ev != null) {
                try {
                    stackContentVisible = callBool(ev, "getContentVisibility", new Class<?>[0]);
                } catch (Throwable ignored) {
                }
            }
        }
        boolean expanded = layerExp || (stackExp && stackContentVisible);
        boolean want = expanded && isBlurOn();
        Object paramsObj = getField(controller, "mWmLayoutParams");
        if (!(paramsObj instanceof WindowManager.LayoutParams)) return;
        Object viewObj = getField(controller, "mLayerView");
        if (viewObj == null) viewObj = getField(controller, "mStackView");
        if (!(viewObj instanceof View)) return;
        WindowManager.LayoutParams params = (WindowManager.LayoutParams) paramsObj;
        int radius = want ? BLUR_RADIUS_PX : 0;
        boolean hasFlag = (params.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0;
        if (hasFlag == want && params.getBlurBehindRadius() == radius) return;
        if (want) {
            params.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
        } else {
            params.flags &= ~WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
        }
        params.setBlurBehindRadius(radius);
        try {
            Object wm = getField(controller, "mWindowManager");
            if (wm instanceof WindowManager) {
                ((WindowManager) wm).updateViewLayout((View) viewObj, params);
            }
            log("bubble blur radius=" + radius);
        } catch (Throwable t) {
            log("bubble blur update failed: " + t);
        }
    }

    // ==================== 全局输入监听 ====================

    private static void ensureInputMonitor(int attempt) {
        synchronized (REG_LOCK) {
            if (sRegistered) return;
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                IBinder binder = (IBinder) sm.getMethod("getService", String.class)
                        .invoke(null, OPLUS_EX_SERVICE);
                if (binder == null) {
                    if (!sLoggedNoService) {
                        sLoggedNoService = true;
                        log("OPLUSExService unavailable, retrying");
                    }
                    scheduleRetry(attempt);
                    return;
                }
                Class<?> cbIface = Class.forName("android.os.IOplusExInputCallBack");
                Class<?> svcIface = Class.forName("android.os.IOplusExService");
                Class<?> stub = Class.forName("android.os.IOplusExService$Stub");
                Object svc = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
                if (svc == null) {
                    scheduleRetry(attempt);
                    return;
                }
                if (sCallbackProxy == null) {
                    sCallbackBinder = new InputCallback();
                    sCallbackProxy = Proxy.newProxyInstance(
                            cbIface.getClassLoader(),
                            new Class<?>[]{cbIface},
                            new InvocationHandler() {
                                @Override
                                public Object invoke(Object proxy, Method method, Object[] args) {
                                    String name = method.getName();
                                    if ("asBinder".equals(name)) return sCallbackBinder;
                                    if ("onInputEvent".equals(name)) {
                                        if (args != null && args.length == 1 && args[0] instanceof InputEvent) {
                                            onGlobalInputEvent((InputEvent) args[0]);
                                        }
                                        return null;
                                    }
                                    if ("toString".equals(name)) return "FctBubbleGestureCallback";
                                    if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                                    if ("equals".equals(name)) return args != null && args.length == 1 && proxy == args[0];
                                    return null;
                                }
                            });
                }
                Method reg = svcIface.getMethod("registerInputEvent", cbIface);
                Object ret = reg.invoke(svc, sCallbackProxy);
                boolean ok = ret instanceof Boolean && (Boolean) ret;
                sRegistered = ok;
                log("input monitor register=" + ok);
                if (!ok) scheduleRetry(attempt);
            } catch (Throwable t) {
                log("input monitor register failed: " + t);
                scheduleRetry(attempt);
            }
        }
    }

    private static void scheduleRetry(int attempt) {
        Handler h = ensureHandler();
        if (h == null || attempt >= 12) {
            if (attempt >= 12) log("input monitor give up after retries");
            return;
        }
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                ensureInputMonitor(attempt + 1);
            }
        }, 2000L);
    }

    private static final class InputCallback extends Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == 1) {
                try {
                    data.enforceInterface(CB_DESCRIPTOR);
                    if (data.readInt() != 0) {
                        InputEvent event = InputEvent.CREATOR.createFromParcel(data);
                        onGlobalInputEvent(event);
                    }
                } catch (Throwable t) {
                    if (!sInputErrLogged) {
                        sInputErrLogged = true;
                        log("onTransact err: " + t);
                    }
                }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    }

    /** 同时刷新气泡 / 小窗两个手势开关；两个都开时气泡优先，保证二选一。 */
    private static void refreshModes() {
        long now = SystemClock.uptimeMillis();
        if (sCheckedAt != 0L && now - sCheckedAt < 350L) return;
        sCheckedAt = now;
        Context ctx = AppCtx.current();
        if (ctx == null) {
            sBubbleOn = false;
            sSmallOn = false;
            return;
        }
        try {
            sBubbleOn = Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_APP_BUBBLE_GESTURE, 0) != 0;
        } catch (Throwable t) {
            sBubbleOn = false;
        }
        try {
            sSmallOn = Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_APP_SMALLWINDOW_GESTURE, 0) != 0;
        } catch (Throwable t) {
            sSmallOn = false;
        }
        if (sBubbleOn) sSmallOn = false;
    }

    private static boolean isBubbleOn() {
        refreshModes();
        return sBubbleOn;
    }

    private static boolean isSmallOn() {
        refreshModes();
        return sSmallOn;
    }

    private static boolean isAnyModeOn() {
        refreshModes();
        return sBubbleOn || sSmallOn;
    }

    private static boolean isBlurOn() {
        long now = SystemClock.uptimeMillis();
        if (sBlurCheckedAt != 0L && now - sBlurCheckedAt < 350L) return sBlurEnabled;
        Context ctx = AppCtx.current();
        if (ctx == null) return false;
        sBlurCheckedAt = now;
        try {
            sBlurEnabled = Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_APP_BUBBLE_BLUR, 0) != 0;
        } catch (Throwable t) {
            sBlurEnabled = false;
        }
        return sBlurEnabled;
    }

    private static boolean isIconPackOn() {
        long now = SystemClock.uptimeMillis();
        if (sIconPackCheckedAt != 0L && now - sIconPackCheckedAt < 350L) return sIconPackEnabled;
        Context ctx = AppCtx.current();
        if (ctx == null) return false;
        sIconPackCheckedAt = now;
        try {
            sIconPackEnabled = Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_APP_BUBBLE_ICON_PACK, 0) != 0;
        } catch (Throwable t) {
            sIconPackEnabled = false;
        }
        return sIconPackEnabled;
    }

    private static void onGlobalInputEvent(InputEvent event) {
        if (!(event instanceof MotionEvent)) return;
        MotionEvent me = (MotionEvent) event;
        int action = me.getActionMasked();
        int count = me.getPointerCount();
        if (count != FINGERS) {
            synchronized (LOCK) {
                sTracking = false;
                sConsumed = false;
            }
            return;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (!isAnyModeOn()) {
                synchronized (LOCK) {
                    sTracking = false;
                    sConsumed = false;
                }
                return;
            }
            float r = radius(me);
            synchronized (LOCK) {
                sTracking = true;
                sConsumed = false;
                sMinRadius = r;
                sMaxRadius = r;
            }
            return;
        }
        if (action != MotionEvent.ACTION_MOVE) {
            synchronized (LOCK) {
                sTracking = false;
            }
            return;
        }
        if (!isAnyModeOn()) {
            synchronized (LOCK) {
                sTracking = false;
            }
            return;
        }
        float r = radius(me);
        int trigger = 0;
        synchronized (LOCK) {
            if (!sTracking) {
                sTracking = true;
                sConsumed = false;
                sMinRadius = r;
                sMaxRadius = r;
                return;
            }
            if (sConsumed) return;
            if (r > sMaxRadius) sMaxRadius = r;
            if (r < sMinRadius) sMinRadius = r;
            if (sMaxRadius >= MIN_PINCH_BASE_PX
                    && r <= sMaxRadius * PINCH_RATIO
                    && (sMaxRadius - r) >= MIN_PINCH_DELTA_PX) {
                sConsumed = true;
                trigger = 1;
            } else if (r >= sMinRadius * SPREAD_RATIO
                    && (r - sMinRadius) >= MIN_SPREAD_DELTA_PX) {
                sConsumed = true;
                trigger = 2;
            }
        }
        if (trigger == 1) {
            dispatch(1);
        } else if (trigger == 2) {
            dispatch(2);
        }
    }

    private static float radius(MotionEvent me) {
        float cx = 0f, cy = 0f;
        for (int i = 0; i < FINGERS; i++) {
            cx += me.getX(i);
            cy += me.getY(i);
        }
        cx /= FINGERS;
        cy /= FINGERS;
        float sum = 0f;
        for (int i = 0; i < FINGERS; i++) {
            float dx = me.getX(i) - cx;
            float dy = me.getY(i) - cy;
            sum += dx * dx + dy * dy;
        }
        return (float) Math.sqrt(sum / FINGERS);
    }

    private static void dispatch(final int action) {
        final Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    if (isSmallOn()) {
                        if (action == 1) enterSmallWindow();
                        else exitSmallWindow();
                    } else {
                        if (action == 1) enterBubble();
                        else exitBubble();
                    }
                } catch (Throwable t) {
                    log("gesture action failed: " + t);
                }
            }
        };
        Object controller = sController;
        if (controller != null) {
            try {
                Object exec = call(controller, "getMainExecutor", new Class<?>[0]);
                if (exec instanceof java.util.concurrent.Executor) {
                    ((java.util.concurrent.Executor) exec).execute(task);
                    return;
                }
            } catch (Throwable t) {
                log("dispatch executor failed: " + t);
            }
        }
        Handler h = ensureHandler();
        if (h != null) h.post(task);
    }

    // ==================== 进入气泡 ====================

    private static void enterBubble() {
        Object controller = sController;
        if (controller == null) {
            log("pinch: BubbleController not ready");
            return;
        }
        Context ctx = AppCtx.current();
        if (ctx == null || !isInteractiveAndUnlocked(ctx)) return;
        Object data = getField(controller, "mBubbleData");
        Object organizer = getField(controller, "mTaskOrganizer");
        if (data == null || organizer == null) return;
        if (isBubbleUiExpanded(controller, data)) {
            log("pinch: bubble already expanded, skip");
            return;
        }
        ActivityManager.RunningTaskInfo task = findFocusedTask(organizer);
        if (task == null) {
            log("pinch: no focused task");
            return;
        }
        int mode = windowingMode(task);
        int type = activityType(task);
        if ((mode != 1 && mode != 5) || type != 1) {
            log("pinch: skip mode=" + mode + " type=" + type);
            return;
        }
        String pkg = packageOf(task);
        if (pkg == null || pkg.isEmpty() || isExcludedPackage(pkg)) {
            log("pinch: skip pkg=" + pkg);
            return;
        }
        try {
            int taskId = XposedHelpers.getIntField(task, "taskId");
            if (callBool(data, "hasAnyBubbleWithTaskId", new Class<?>[]{int.class}, taskId)
                    || isFocusedTaskFlaggedBubble(task)) {
                log("pinch: already bubble pkg=" + pkg);
                return;
            }
        } catch (Throwable ignored) {
        }
        if (!patchTaskIntent(ctx, task)) {
            log("pinch: task has no launch intent pkg=" + pkg);
            return;
        }
        try {
            Method m = null;
            for (Method x : controller.getClass().getMethods()) {
                if ("expandStackAndSelectBubble".equals(x.getName())
                        && x.getParameterCount() == 2
                        && x.getParameterTypes()[0].getName()
                        .equals("android.app.ActivityManager$RunningTaskInfo")) {
                    m = x;
                    break;
                }
            }
            if (m == null) {
                log("pinch: expandStackAndSelectBubble not found");
                return;
            }
            m.invoke(controller, task, null);
            log("pinch -> bubble " + pkg);
        } catch (Throwable t) {
            log("pinch failed: " + t);
        }
    }

    private static boolean isInteractiveAndUnlocked(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return false;
            KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) return false;
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static boolean isExcludedPackage(String pkg) {
        return "com.android.launcher".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.android.keyguard".equals(pkg)
                || "com.oplus.pscanvas".equals(pkg);
    }

    private static boolean isFocusedTaskFlaggedBubble(ActivityManager.RunningTaskInfo task) {
        try {
            return XposedHelpers.getBooleanField(task, "isAppBubble");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static ActivityManager.RunningTaskInfo findFocusedTask(Object organizer) {
        List<?> orgTasks = null;
        try {
            Object listObj = call(organizer, "getRunningTasks", new Class<?>[]{int.class}, 0);
            if (listObj instanceof List) {
                orgTasks = (List<?>) listObj;
                for (Object o : orgTasks) {
                    if (!(o instanceof ActivityManager.RunningTaskInfo)) continue;
                    ActivityManager.RunningTaskInfo t = (ActivityManager.RunningTaskInfo) o;
                    if (isFocused(t)) return t;
                }
            }
        } catch (Throwable t) {
            log("organizer tasks failed: " + t);
        }
        try {
            Class<?> atmCls = Class.forName("android.app.ActivityTaskManager");
            Object atm = atmCls.getMethod("getInstance").invoke(null);
            Method getTasks = atmCls.getMethod("getTasks", int.class, boolean.class);
            Object listObj = getTasks.invoke(atm, 1, false);
            if (listObj instanceof List) {
                for (Object o : (List<?>) listObj) {
                    if (!(o instanceof ActivityManager.RunningTaskInfo)) continue;
                    ActivityManager.RunningTaskInfo top = (ActivityManager.RunningTaskInfo) o;
                    if (orgTasks != null) {
                        try {
                            int id = XposedHelpers.getIntField(top, "taskId");
                            for (Object x : orgTasks) {
                                if (x instanceof ActivityManager.RunningTaskInfo
                                        && XposedHelpers.getIntField(x, "taskId") == id) {
                                    return (ActivityManager.RunningTaskInfo) x;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    return top;
                }
            }
        } catch (Throwable t) {
            log("atm top task failed: " + t);
        }
        return null;
    }

    private static boolean isFocused(Object task) {
        try {
            return XposedHelpers.getBooleanField(task, "isFocused");
        } catch (Throwable ignored) {
        }
        try {
            Object v = call(task, "isFocused", new Class<?>[0]);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int windowingMode(Object task) {
        try {
            Object v = call(task, "getWindowingMode", new Class<?>[0]);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        try {
            return XposedHelpers.getIntField(task, "windowingMode");
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static int activityType(Object task) {
        try {
            Object v = call(task, "getActivityType", new Class<?>[0]);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        try {
            return XposedHelpers.getIntField(task, "activityType");
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static String packageOf(ActivityManager.RunningTaskInfo task) {
        ComponentName cn = componentField(task, "topActivity");
        if (cn == null) cn = componentField(task, "baseActivity");
        if (cn != null) return cn.getPackageName();
        Object intent = fieldOrNull(task, "baseIntent");
        if (intent instanceof Intent) {
            Intent i = (Intent) intent;
            if (i.getComponent() != null) return i.getComponent().getPackageName();
            return i.getPackage();
        }
        return null;
    }

    private static ComponentName componentField(Object obj, String name) {
        Object v = fieldOrNull(obj, name);
        return v instanceof ComponentName ? (ComponentName) v : null;
    }

    private static Object fieldOrNull(Object obj, String name) {
        try {
            return XposedHelpers.getObjectField(obj, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 极端情况下 RunningTaskInfo 可能缺 baseIntent/baseActivity，用当前包名补齐供 Bubble 构造使用。 */
    private static boolean patchTaskIntent(Context ctx, ActivityManager.RunningTaskInfo task) {
        try {
            ComponentName top = componentField(task, "topActivity");
            if (componentField(task, "baseActivity") == null && top != null) {
                setField(task, "baseActivity", top);
            }
            if (fieldOrNull(task, "baseIntent") == null) {
                ComponentName base = componentField(task, "baseActivity");
                if (base != null) {
                    Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(base.getPackageName());
                    if (launch == null) launch = ctx.getPackageManager().getLeanbackLaunchIntentForPackage(base.getPackageName());
                    if (launch != null) {
                        launch.setComponent(base);
                        setField(task, "baseIntent", launch);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fieldOrNull(task, "baseActivity") != null && fieldOrNull(task, "baseIntent") != null;
    }

    private static void setField(Object obj, String name, Object value) throws Exception {
        Class<?> c = obj.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(obj, value);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    // ==================== 退出气泡 ====================

    private static void exitBubble() {
        Object controller = sController;
        if (controller == null) {
            log("spread: BubbleController not ready");
            return;
        }
        Context ctx = AppCtx.current();
        if (ctx == null || !isInteractiveAndUnlocked(ctx)) return;
        Object data = getField(controller, "mBubbleData");
        if (data == null) return;
        if (!isBubbleUiExpanded(controller, data)) {
            log("spread: no expanded bubble, skip");
            return;
        }
        Object bubble = callQuiet(data, "getSelectedBubble", new Class<?>[0]);
        if (!isBubble(bubble)) {
            bubble = null;
            try {
                Object listObj = call(data, "getBubbles", new Class<?>[0]);
                if (listObj instanceof List) {
                    List<?> list = (List<?>) listObj;
                    if (!list.isEmpty() && isBubble(list.get(0))) bubble = list.get(0);
                }
            } catch (Throwable ignored) {
            }
        }
        if (bubble == null) {
            log("spread: no bubble object");
            return;
        }
        String key = null;
        try {
            Object k = call(bubble, "getKey", new Class<?>[0]);
            if (k instanceof String) key = (String) k;
        } catch (Throwable ignored) {
        }
        try {
            Object taskView = call(bubble, "getTaskView", new Class<?>[0]);
            if (taskView != null) {
                Object taskController = call(taskView, "getController", new Class<?>[0]);
                Object token = taskController != null
                        ? call(taskController, "getTaskToken", new Class<?>[0]) : null;
                if (token != null) {
                    call(taskView, "moveToFullscreen", new Class<?>[0]);
                    log("spread -> fullscreen key=" + key);
                    return;
                }
            }
        } catch (Throwable t) {
            log("spread moveToFullscreen failed: " + t);
        }
        // 极端兜底：气泡未挂载 TaskView 时直接以全屏方式拉起它的 Intent
        try {
            Object intentObj = call(bubble, "getIntent", new Class<?>[0]);
            if (intentObj instanceof Intent) {
                Intent i = new Intent((Intent) intentObj);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                ctx.startActivity(i);
                log("spread -> startActivity fallback key=" + key);
            } else {
                log("spread: bubble has no task view or intent key=" + key);
            }
        } catch (Throwable t) {
            log("spread fallback failed: " + t);
        }
    }

    private static boolean isBubbleUiExpanded(Object controller, Object data) {
        try {
            if (callBool(data, "isExpanded", new Class<?>[0])) return true;
        } catch (Throwable ignored) {
        }
        Object layer = getField(controller, "mLayerView");
        if (layer != null) {
            try {
                if (callBool(layer, "isExpanded", new Class<?>[0])) return true;
            } catch (Throwable ignored) {
            }
        }
        Object stack = getField(controller, "mStackView");
        if (stack != null) {
            try {
                if (callBool(stack, "isExpanded", new Class<?>[0])) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static boolean isBubble(Object obj) {
        return obj != null && BUBBLE_CLASS.equals(obj.getClass().getName());
    }

    // ==================== ColorOS 小窗（FlexibleWindow） ====================

    private static final int SMALL_RETRY_MAX = 5;
    private static final long SMALL_RETRY_DELAY_MS = 300L;

    private static void enterSmallWindow() {
        enterSmallWindowAttempt(0);
    }

    private static void enterSmallWindowAttempt(int attempt) {
        if (attempt > 0 && !isSmallOn()) return;
        Object controller = sController;
        if (controller == null) {
            if (attempt == 0) log("small pinch: controller not ready");
            return;
        }
        Context ctx = AppCtx.current();
        if (ctx == null || !isInteractiveAndUnlocked(ctx)) return;
        Object organizer = getField(controller, "mTaskOrganizer");
        ActivityManager.RunningTaskInfo task = findFocusedTask(organizer);
        if (task == null) {
            if (attempt == 0) log("small pinch: no focused task");
            return;
        }
        if (isFlexibleTask(task)) {
            if (attempt == 0) log("small pinch: already smallwindow, skip");
            return;
        }
        int mode = windowingMode(task);
        int type = activityType(task);
        if (mode != 1 || type != 1) {
            if (attempt == 0) log("small pinch: skip mode=" + mode + " type=" + type);
            return;
        }
        String pkg = packageOf(task);
        if (pkg == null || pkg.isEmpty() || isExcludedPackage(pkg)) {
            if (attempt == 0) log("small pinch: skip pkg=" + pkg);
            return;
        }
        int taskId;
        try {
            taskId = XposedHelpers.getIntField(task, "taskId");
        } catch (Throwable t) {
            log("small pinch failed: " + t);
            return;
        }
        boolean ok;
        try {
            ok = toggleFlexibleWindow(taskId);
        } catch (Throwable t) {
            log("small pinch failed: " + t);
            return;
        }
        if (ok) {
            log("small pinch -> smallwindow " + pkg + " task=" + taskId
                    + (attempt > 0 ? " retry=" + attempt : ""));
        } else if (attempt < SMALL_RETRY_MAX) {
            scheduleSmallRetry(false, attempt + 1);
        } else {
            log("small pinch -> failed " + pkg + " task=" + taskId);
        }
    }

    private static void exitSmallWindow() {
        exitSmallWindowAttempt(0);
    }

    private static void exitSmallWindowAttempt(int attempt) {
        if (attempt > 0 && !isSmallOn()) return;
        Object controller = sController;
        if (controller == null) {
            if (attempt == 0) log("small spread: controller not ready");
            return;
        }
        Context ctx = AppCtx.current();
        if (ctx == null || !isInteractiveAndUnlocked(ctx)) return;
        Object organizer = getField(controller, "mTaskOrganizer");
        ActivityManager.RunningTaskInfo task = findFlexibleTask(organizer);
        if (task == null) {
            if (attempt == 0) log("small spread: no smallwindow task, skip");
            return;
        }
        String pkg = packageOf(task);
        int taskId;
        try {
            taskId = XposedHelpers.getIntField(task, "taskId");
        } catch (Throwable t) {
            log("small spread failed: " + t);
            return;
        }
        boolean ok;
        try {
            ok = toggleFlexibleWindow(taskId);
        } catch (Throwable t) {
            log("small spread failed: " + t);
            return;
        }
        if (ok) {
            log("small spread -> fullscreen " + pkg + " task=" + taskId
                    + (attempt > 0 ? " retry=" + attempt : ""));
        } else if (attempt < SMALL_RETRY_MAX) {
            scheduleSmallRetry(true, attempt + 1);
        } else {
            log("small spread -> failed " + pkg + " task=" + taskId);
        }
    }

    private static void scheduleSmallRetry(final boolean exit, final int attempt) {
        Handler h = ensureHandler();
        if (h == null) return;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    if (exit) exitSmallWindowAttempt(attempt);
                    else enterSmallWindowAttempt(attempt);
                } catch (Throwable t) {
                    log("small retry failed: " + t);
                }
            }
        }, SMALL_RETRY_DELAY_MS);
    }

    private static ActivityManager.RunningTaskInfo findFlexibleTask(Object organizer) {
        if (organizer == null) return null;
        try {
            Object listObj = call(organizer, "getRunningTasks", new Class<?>[]{int.class}, 0);
            if (listObj instanceof List) {
                ActivityManager.RunningTaskInfo fallback = null;
                for (Object o : (List<?>) listObj) {
                    if (!(o instanceof ActivityManager.RunningTaskInfo)) continue;
                    ActivityManager.RunningTaskInfo t = (ActivityManager.RunningTaskInfo) o;
                    if (isFlexibleTask(t)) {
                        if (isFocused(t)) return t;
                        if (fallback == null) fallback = t;
                    }
                }
                return fallback;
            }
        } catch (Throwable t) {
            log("organizer flexible tasks failed: " + t);
        }
        return null;
    }

    private static boolean isFlexibleTask(ActivityManager.RunningTaskInfo task) {
        if (task == null) return false;
        try {
            Method m = sFlexibleCheckMethod;
            if (m == null) {
                Class<?> cls = findClass("com.oplus.flexibletask.utils.FlexibleUtils", sHostCl);
                if (cls == null) {
                    if (!sFlexLogged) {
                        sFlexLogged = true;
                        log("FlexibleUtils not found");
                    }
                    return false;
                }
                m = cls.getMethod("isFlexibleTaskAndHasCaption", ActivityManager.RunningTaskInfo.class);
                sFlexibleCheckMethod = m;
            }
            Object r = m.invoke(null, task);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable t) {
            if (!sFlexLogged) {
                sFlexLogged = true;
                log("isFlexibleTask failed: " + t);
            }
            return false;
        }
    }

    private static boolean toggleFlexibleWindow(int taskId) throws Exception {
        Class<?> cls = findClass("com.oplus.flexiblewindow.FlexibleWindowManager", sHostCl);
        if (cls == null) throw new ClassNotFoundException("FlexibleWindowManager");
        Object inst = cls.getMethod("getInstance").invoke(null);
        Method m = cls.getMethod("toggleFlexibleWindow", android.app.Activity.class,
                int.class, boolean.class, boolean.class);
        Object r = m.invoke(inst, null, taskId, true, false);
        return r instanceof Boolean && (Boolean) r;
    }

    // ==================== system_server 安装：强制所有应用可进气泡 ====================

    public static void installSystemServer(ClassLoader cl) {
        String proc = currentProcessName();
        if (proc != null && !"system".equals(proc) && !"android".equals(proc)) {
            return;
        }
        try {
            Class<?> woc = findClass("com.android.server.wm.WindowOrganizerController", cl);
            if (woc == null) {
                logSys("WindowOrganizerController not found");
                return;
            }
            XC_MethodHook flagHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (isSysForceOn()) TL_WOC.set(Boolean.TRUE);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    TL_WOC.remove();
                }
            };
            int n = 0;
            for (Method m : woc.getDeclaredMethods()) {
                if ("sanitizeAndApplyHierarchyOpForTask".equals(m.getName())) {
                    XposedBridge.hookMethod(m, flagHook);
                    n++;
                }
            }
            Class<?> tf = findClass("com.android.server.wm.TaskFragment", cl);
            if (tf == null) {
                logSys("TaskFragment not found");
                return;
            }
            XposedBridge.hookAllMethods(tf, "supportsMultiWindowInDisplayArea", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (r instanceof Boolean && (Boolean) r) return;
                        if (Boolean.TRUE.equals(TL_WOC.get()) && isSysForceOn()) {
                            param.setResult(Boolean.TRUE);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            logSys("installed woc=" + n + " tf=1");
        } catch (Throwable t) {
            logSys("install failed: " + t);
        }
    }

    private static Class<?> findClass(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
        }
        try {
            return Class.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isSysForceOn() {
        long now = SystemClock.uptimeMillis();
        if (sSysCheckedAt != 0L && now - sSysCheckedAt < 400L) return sSysEnabled;
        sSysCheckedAt = now;
        try {
            Context ctx = systemServerContext();
            if (ctx == null) {
                sSysEnabled = false;
                return false;
            }
            sSysEnabled = Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_APP_BUBBLE_GESTURE, 0) != 0;
        } catch (Throwable t) {
            sSysEnabled = false;
        }
        return sSysEnabled;
    }

    private static Context systemServerContext() {
        if (sSysCtx == null) {
            try {
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object th = at.getMethod("currentActivityThread").invoke(null);
                if (th != null) {
                    Object c = at.getMethod("getSystemContext").invoke(th);
                    if (c instanceof Context) sSysCtx = (Context) c;
                }
            } catch (Throwable ignored) {
            }
            if (sSysCtx == null) {
                try {
                    Context c = AppCtx.current();
                    if (c != null) sSysCtx = c;
                } catch (Throwable ignored) {
                }
            }
        }
        return sSysCtx;
    }

    // ==================== 反射工具 ====================

    private static Object getField(Object obj, String name) {
        if (obj == null) return null;
        try {
            return XposedHelpers.getObjectField(obj, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>[] types) throws NoSuchMethodException {
        try {
            return cls.getMethod(name, types);
        } catch (NoSuchMethodException ignored) {
        }
        for (Method m : cls.getMethods()) {
            if (!m.getName().equals(name)) continue;
            Class<?>[] p = m.getParameterTypes();
            if (p.length != types.length) continue;
            boolean ok = true;
            for (int i = 0; i < p.length; i++) {
                if (types[i] != null && p[i] != types[i] && !p[i].isAssignableFrom(types[i])) {
                    ok = false;
                    break;
                }
            }
            if (ok) return m;
        }
        throw new NoSuchMethodException(cls.getName() + "#" + name);
    }

    private static Object call(Object obj, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = findMethod(obj.getClass(), name, types);
        m.setAccessible(true);
        return m.invoke(obj, args);
    }

    private static Object callQuiet(Object obj, String name, Class<?>[] types, Object... args) {
        try {
            return call(obj, name, types, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean callBool(Object obj, String name, Class<?>[] types, Object... args) throws Exception {
        Object v = call(obj, name, types, args);
        return v instanceof Boolean && (Boolean) v;
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + " " + msg);
    }

    private static void logSys(String msg) {
        XposedBridge.log(TAG + "-sys " + msg);
    }
}
