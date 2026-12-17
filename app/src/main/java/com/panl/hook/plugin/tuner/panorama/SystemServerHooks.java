package com.panl.hook.plugin.tuner.panorama;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * system_server side.
 *
 * ColorOS keeps two panorama branches:
 *
 *   tablet / unfolded fold -> isPanoramaWorkBranchExcludeSmallDevice() == true  -> 3 windows
 *   phone / folded         -> isPanoramaWorkBranchForSmallDevice()    == true  -> 2 windows
 *
 * and FlexibleWindowUtils.getMaxFlexibleTaskNum() hard-caps the phone branch at 2:
 *
 *   if (isPanoramaWorkBranchForLowRamTablet || isSmallDeviceMultiFlexibleEnabled()) return 2;
 *   return getMaxWinNum();
 *
 * So a phone has to be pushed onto the "large device" branch, not the small-device one.
 */
public final class SystemServerHooks {

    private static final String UTIL = "com.android.server.wm.OplusPanoramaWorkBranchUtil";
    private static final String WM_UTILS = "com.android.server.wm.FlexibleWindowUtils";

    private SystemServerHooks() {
    }


    private static int sLastWant = Integer.MIN_VALUE;

    /**
     * 运行时门控：交给 Prefs.enabled()（1 秒短缓存、初始 false、Context 不可用/读失败一律 false）。
     * 每次 Hook 回调都会调用；关闭时调用方必须直接 return，保留原结果、不写静态字段。
     */
    private static boolean on() {
        boolean on;
        try {
            on = Prefs.enabled();
        } catch (Throwable t) {
            on = false;
        }
        syncMiniWindowField(on);
        if (!on && !TASKS.isEmpty()) {
            TASKS.clear();
        }
        return on;
    }

    /** 带 Hook 上下文的门控：先从参数/this 对象里补一次 Context 获取机会，再判开关。 */
    private static boolean on(XC_MethodHook.MethodHookParam param) {
        if (param != null) {
            try {
                Prefs.capture(param.args);
                Prefs.captureFrom(param.thisObject);
            } catch (Throwable ignored) {
            }
        }
        return on();
    }

    /** 装一个「运行时看开关」的布尔覆盖，关掉开关时立刻失效，不需要重启。 */
    private static int hookFlag(Class<?> c, String name, final boolean value) {
        if (c == null) {
            return 0;
        }
        int n = 0;
        for (Method m : Reflect.methodsNamed(c, name)) {
            if (m.getReturnType() != boolean.class || m.getParameterTypes().length != 0) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        param.setResult(value);
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook " + name + " failed", t);
            }
        }
        return n;
    }

    /**
     * 只读的 Context 捕获钩子：SystemServer 启动各阶段把 mSystemContext 交给 Prefs。
     * 不改变 SystemServer 的任何行为；拿不到就保持 fail-closed，由后续回调参数继续尝试。
     */
    private static void installContextCapture(ClassLoader cl) {
        Class<?> ss = Reflect.findClass(cl, "com.android.server.SystemServer");
        if (ss == null) {
            return;
        }
        int n = 0;
        for (Method m : ss.getDeclaredMethods()) {
            String name = m.getName();
            if (!"createSystemContext".equals(name)
                    && !"startBootstrapServices".equals(name)
                    && !"startCoreServices".equals(name)
                    && !"startOtherServices".equals(name)) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Prefs.captureFromNow(param.thisObject);
                        } catch (Throwable ignored) {
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Prefs.captureFromNow(param.thisObject);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            } catch (Throwable ignored) {
            }
        }
        if (n > 0) {
            Log.i("context capture hooks=" + n);
        }
    }

    public static void install(ClassLoader cl) {
        installContextCapture(cl);
        // 保住开发者选项里的最小宽度（重启不被还原）
        // 注意：不要在这里应用 DensityKeeper（DPI 覆盖）。
        // system_server 里改 density 会让 CanvasCalculateLayoutRect 算出的矩形超出屏幕
        // （实测 1272×2772 的屏算出 2579×4188 的 rect），随后 "unknown align result"，
        // 三分屏卡住并退回单窗口。DPI 只在 UI 进程生效即可。
        Class<?> util = Reflect.findClass(cl, UTIL);
        if (util == null) {
            Log.e("OplusPanoramaWorkBranchUtil not found", new Throwable("missing"));
            return;
        }

        int n = 0;

        // 恢复 TRUE：置 FALSE 会让全景分支整体失效（功能全灭）。
        // 副作用是 SystemUI 可能按平板布局下拉，那个问题另行处理。
        n += hookFlag(util, "hasTabletPanoramaWorkFeature", true);
        n += hookFlag(util, "hasPanoramaWorkFeature", true);
        n += hookFlag(util, "isPanoramaWorkBranchEnable", true);
        n += hookFlag(util, "isPanoramaWorkBranchExcludeSmallDevice", true);

        // ... and keep the phone/foldable branch off, otherwise the 2-window cap kicks in.
        n += hookFlag(util, "hasFoldPanoramaWorkFeature", false);
        n += hookFlag(util, "isFoldPanoramaWorkEnable", false);
        n += hookFlag(util, "isPanoramaWorkBranchForSmallDevice", false);

        for (Method m : Reflect.methodsNamed(util, "isPanoramaForcedDisable")) {
            if (m.getReturnType() == boolean.class) {
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!on(param)) {
                                return;
                            }
                            param.setResult(Boolean.FALSE);
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    Log.e("hook isPanoramaForcedDisable failed", t);
                }
            }
        }

        Log.i("panorama branch hooks=" + n + " (tablet branch forced)");

        hookWindowLimit(cl);
    }

    /**
     * 密度固化：DisplayManagerService 取强制密度时，若已被系统清成 0，
     * 就返回用户备份过的值。比 App 执行 wm 命令可靠——不依赖 App 被拉起、也不依赖 root 命令。
     */
    private static void hookDensity(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Class.forName("com.android.server.display.DisplayManagerService", false, cl);
            for (java.lang.reflect.Method m : Reflect.methodsNamed(c, "getForcedDisplayDensityForUserLocked")) {
                if (m.getReturnType() != int.class) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!on(param)) {
                                return;
                            }
                            int v = (int) param.getResult();
                            int fixed = DensityKeeper.hookDensity(v);
                            if (fixed != v) param.setResult(fixed);
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    Log.e("hook density failed", t);
                }
            }
        } catch (Throwable t) {
            Log.e("hookDensity: class not found", t);
        }
        Log.i("density hooks=" + n);
    }

    /** Lift the hard two-task ceiling so WindowManager keeps three flexible tasks alive. */
    private static void hookWindowLimit(ClassLoader cl) {
        Class<?> wm = Reflect.findClass(cl, WM_UTILS);
        if (wm == null) {
            Log.e("FlexibleWindowUtils not found", new Throwable("missing"));
            return;
        }
        int n = 0;

        for (Method m : Reflect.methodsNamed(wm, "getMaxFlexibleTaskNum")) {
            if (m.getReturnType() != int.class) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        Log.i("getMaxFlexibleTaskNum -> " + param.getResult());
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook getMaxFlexibleTaskNum failed", t);
            }
        }

        // The small-device branch is what caps the count at 2; keep it off.
        n += Reflect.hookByName(wm, "isSmallDeviceMultiFlexibleEnabled", null, Boolean.FALSE);

        Log.i("window limit hooks=" + n);

        hookLayoutPolicy(cl);
        hookZoomWindow(cl);
        hookTaskLayoutPolicy(cl);
        hookMultiWindowTrace(cl);
        hookTaskCapture(cl);
        hookMultiZoomWhitelist(cl);
        hookMiniWindowFeature(cl);
        hookHideZoomWindow(cl);
        hookMaxWinNum(cl);
        hookZoomSupport(cl);
    }

    /**
     * The actual 3-pane maths runs inside system_server (FlexibleWindowManagerService ->
     * CanvasCalculateLayoutRect). It picks Phone/Tablet policy from these two predicates, and a
     * phone aspect ratio lands on the 2-pane policy, which is why the third rect came back empty.
     */
    /**
     * FlexibleWindowManagerService.getTaskLayoutPolicy() picks the policy from the mIsTabletDevice
     * FIELD (captured in the constructor), not from isTabletDevice(), so the earlier hook never
     * reached it and phones kept computing pane bounds with PhoneCanvasTaskLayoutPolicy. That policy
     * gives every pane the same bounds, which is why small windows stack on one spot. Tablets use
     * TabletCanvasTaskLayoutPolicy, whose per-pane bounds differ - hand the tablet policy over.
     */
    private static void hookTaskLayoutPolicy(ClassLoader cl) {
        Class<?> fwms = Reflect.findClass(cl, "com.android.server.wm.FlexibleWindowManagerService");
        if (fwms == null) {
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(fwms, "getTaskLayoutPolicy")) {
            if (m.getParameterTypes().length != 1 || m.getReturnType() == void.class) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        try {
                            java.lang.reflect.Field f = param.thisObject.getClass()
                                    .getDeclaredField("mTabletCanvasLayoutPolicy");
                            f.setAccessible(true);
                            Object tablet = f.get(param.thisObject);
                            if (tablet != null) {
                                param.setResult(tablet);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook getTaskLayoutPolicy failed", t);
            }
        }
        Log.i("task layout policy hooks=" + n);
    }

    /** Trace how many panes the canvas asks to convert into small windows, and each outcome. */
    private static void hookMultiWindowTrace(ClassLoader cl) {
        Class<?> ftc = Reflect.findClass(cl, "com.android.server.wm.FlexibleTaskController");
        if (ftc == null) {
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(ftc, "toggleMultiFlexibleWindowFromCanvas")) {
            if (m.getParameterTypes().length < 2) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        try {
                            Object ids = param.args[0];
                            Object bounds = param.args[1];
                            int len = ids instanceof int[] ? ((int[]) ids).length : -1;
                            int blen = bounds instanceof java.util.List ? ((java.util.List<?>) bounds).size() : -1;
                            Log.i("toggleMulti ids=" + len + " bounds=" + blen
                                    + " " + java.util.Arrays.toString((int[]) ids));
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook toggleMulti failed", t);
            }
        }
        for (java.lang.reflect.Method m : Reflect.methodsNamed(ftc, "finishDragAnimationAndStartFlexibleTask")) {
            if (m.getParameterTypes().length < 1) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        Log.i("finishDrag taskId=" + param.args[0]
                                + " rect=" + param.args[1] + " scale=" + param.args[3]);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        // type==5 hides the task surface (alpha 0) and relies on an animation to
                        // bring it back; only the focused pane gets that animation, so the rest stay
                        // invisible. Force them visible again using the Task captured earlier.
                        try {
                            if (!(param.args[0] instanceof Integer)) {
                                return;
                            }
                            int taskId = (Integer) param.args[0];
                            Object task = TASKS.get(taskId);
                            if (task == null) {
                                return;
                            }
                            Object sc = task.getClass().getMethod("getSurfaceControl").invoke(task);
                            if (sc == null) {
                                return;
                            }
                            Class<?> txnCls = Class.forName("android.view.SurfaceControl$Transaction");
                            Object txn = txnCls.getConstructor().newInstance();
                            txnCls.getMethod("setAlpha",
                                    Class.forName("android.view.SurfaceControl"), float.class)
                                    .invoke(txn, sc, 1.0f);
                            txnCls.getMethod("apply").invoke(txn);
                            Log.i("restored alpha taskId=" + taskId);
                        } catch (Throwable t) {
                            Log.e("restore alpha failed", t);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook finishDrag failed", t);
            }
        }
        for (java.lang.reflect.Method m : Reflect.methodsNamed(ftc, "resetFlexibleTaskToFullScreen")) {
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        StackTraceElement[] st = new Throwable().getStackTrace();
                        StackTraceElement[] full = new Throwable().getStackTrace();
                        // The interfering module randomises its class names each boot and fakes the
                        // package (android.graphics / android.util), so match the hook frame instead.
                        for (StackTraceElement e : full) {
                            String cn = e.getClassName();
                            if (cn.contains("XC_MethodHook") || cn.contains("XposedBridge")) {
                                param.setResult(null);
                                Log.i("blocked external reset via " + cn);
                                return;
                            }
                        }
                        StringBuilder sb = new StringBuilder("resetToFullScreen stack:");
                        for (int i = 1; i < Math.min(st.length, 7); i++) {
                            sb.append(" | ").append(st[i].getClassName())
                              .append('#').append(st[i].getMethodName());
                        }
                        Log.i(sb.toString());
                    }
                });
                n++;
            } catch (Throwable ignored) {
            }
        }
        for (java.lang.reflect.Method m : Reflect.methodsNamed(ftc, "onRecentClicked")) {
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        Log.i("onRecentClicked called");
                    }
                });
                n++;
            } catch (Throwable ignored) {
            }
        }
        Log.i("multi window trace hooks=" + n);
    }

    /**
     * The real cap for how many small windows can coexist is getMaxWinNum(scenario), not
     * getMaxFlexibleTaskNum (that one governs canvas panes). LuckyTool hooks exactly this.
     */
    private static void hookMaxWinNum(ClassLoader cl) {
        Class<?> fwms = Reflect.findClass(cl, "com.android.server.wm.FlexibleWindowManagerService");
        if (fwms == null) {
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(fwms, "getMaxWinNum")) {
            if (m.getReturnType() != int.class || m.getParameterTypes().length != 1) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        // 每次调用都重新判开关；Context 不可用/读失败一律不改写原结果。
                        if (!on(param)) {
                            return;
                        }
                        Boolean floatOn = Prefs.readBool("float");
                        if (floatOn == null || !floatOn) {
                            return;
                        }
                        Integer wantObj = Prefs.readInt("num", Prefs.DEF_NUM);
                        if (wantObj == null) {
                            return;
                        }
                        int want = wantObj;
                        Object r = param.getResult();
                        param.setResult(want);
                        if (want != sLastWant) {   // 只在变化时打，否则每秒上千行
                            sLastWant = want;
                            Log.i("getMaxWinNum scenario=" + param.args[0]
                                    + " " + r + " -> " + want);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook getMaxWinNum failed", t);
            }
        }
        Log.i("max win num hooks=" + n);
    }

    /** isSupportZoomMode / isSupportFlexibleWindow gate per-package floating-window support. */
    private static void hookZoomSupport(ClassLoader cl) {
        int n = 0;
        Class<?> cfg = Reflect.findClass(cl, "com.android.server.wm.OplusZoomWindowConfig");
        if (cfg != null) {
            for (java.lang.reflect.Method m : Reflect.methodsNamed(cfg, "isSupportZoomMode")) {
                if (m.getReturnType() != boolean.class) {
                    continue;
                }
                try {
                    de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!on(param)) {
                                return;
                            }
                            param.setResult(Boolean.TRUE);
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    Log.e("hook isSupportZoomMode failed", t);
                }
            }
        }
        Class<?> fwu = Reflect.findClass(cl, "com.android.server.wm.FlexibleWindowUtils");
        if (fwu != null) {
            for (java.lang.reflect.Method m : Reflect.methodsNamed(fwu, "isSupportFlexibleWindow")) {
                Class<?>[] ps = m.getParameterTypes();
                if (m.getReturnType() != boolean.class || ps.length != 2
                        || ps[0] != String.class || ps[1] != String.class) {
                    continue;
                }
                try {
                    de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!on(param)) {
                                return;
                            }
                            param.setResult(Boolean.TRUE);
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    Log.e("hook isSupportFlexibleWindow failed", t);
                }
            }
        }
        Log.i("zoom support hooks=" + n);
    }

    /**
     * hideZoomWindow(12) is the "swipe up" path - it collapses every small window. Opening a second
     * small window goes through it on this device, which is what made the previous one disappear.
     */
    private static void hookHideZoomWindow(ClassLoader cl) {
        Class<?> ftc = Reflect.findClass(cl, "com.android.server.wm.FlexibleTaskController");
        if (ftc == null) {
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(ftc, "hideZoomWindow")) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || ps[0] != int.class) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        if (param.args[0] instanceof Integer && (Integer) param.args[0] == 12) {
                            param.setResult(null);
                            Log.i("blocked hideZoomWindow 12");
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook hideZoomWindow failed", t);
            }
        }
        Log.i("hide zoom window hooks=" + n);
    }

    /**
     * FlexibleTaskController.sIsMiniSwitchToFullscreen = hasFeature(
     *   "oplus.software.mini_window_switch_to_fullscreen")
     * makes a new small window push the previous one back to fullscreen. Turn the feature off,
     * and clear the already-initialised static field only while the gate is on; restore it when off.
    */
    private static volatile java.lang.reflect.Field sMiniField;
    /** 0=未处理, 1=已把原 true 改为 false（可恢复）, 2=原值已 false, 3=读取/改写失败, 4=正在读取, 5=正在恢复。 */
    private static final java.util.concurrent.atomic.AtomicInteger sMiniState =
            new java.util.concurrent.atomic.AtomicInteger(0);
    /**
     * 记录 FlexibleTaskController.<clinit> 期间 mini_window_switch_to_fullscreen 的原始
     * hasFeature 返回 true、却被门控开启时的 Hook 改成 false（仅原始 true 才置位）。
     * 此时静态字段初始化为 false 属于门控影响，关闭门控时应恢复 true；原厂 false 不会置位。
     */
    private static volatile boolean sMiniClinitForced;
    private static boolean sMiniErrLogged;

    /**
     * 按门控同步 FlexibleTaskController.sIsMiniSwitchToFullscreen：
     *  开：首次需要时读取原值；原本 true 或“<clinit> 中原厂 true 被门控改成 false”都记为 state=1，
     *      关闭时可恢复 true；原厂本来就是 false 则记 state=2，关闭时绝不误改 true。
     *  关：只在 state=1（当前 false 由本门控造成）时写回 true；其余情况完全不碰静态字段。
     *
     * 类初始化时序：若 getBoolean 触发 FlexibleTaskController.<clinit>，其中对
     * mini_window_switch_to_fullscreen 的 hasFeature 调用会被本 Hook 在门控开启时改成 false
     * （同时置 sMiniClinitForced，仅原厂返回 true 才置位）。此路径下读到的 false 不是原厂值，
     * 所以下面 !orig 分支会把它记成 1 而不是 2，关闭门控时恢复 true。
     */
    private static void syncMiniWindowField(boolean on) {
        java.lang.reflect.Field f = sMiniField;
        if (f == null) {
            return;
        }
        if (on) {
            // 不持锁做类初始化读取：读取可能触发 FlexibleTaskController 的 <clinit>，
            // 其 hasFeature 回调会重入本方法，CAS 失败后直接返回即可，不会死锁。
            if (!sMiniState.compareAndSet(0, 4)) {
                return;
            }
            boolean orig;
            try {
                orig = f.getBoolean(null);
            } catch (Throwable t) {
                sMiniState.set(3);
                if (!sMiniErrLogged) {
                    sMiniErrLogged = true;
                    Log.e("read sIsMiniSwitchToFullscreen failed", t);
                }
                return;
            }
            if (!orig) {
                if (sMiniClinitForced) {
                    // 字段 false 是 <clinit> 中被门控 Hook 从真改成假的结果，属于可恢复的门控影响。
                    sMiniState.set(1);
                    Log.i("sIsMiniSwitchToFullscreen gate-induced false tracked");
                } else {
                    sMiniState.set(2);
                }
                return;
            }
            try {
                f.setBoolean(null, false);
                sMiniState.set(1);
                Log.i("sIsMiniSwitchToFullscreen cleared");
            } catch (Throwable t) {
                sMiniState.set(3);
                if (!sMiniErrLogged) {
                    sMiniErrLogged = true;
                    Log.e("clear sIsMiniSwitchToFullscreen failed", t);
                }
            }
        } else {
            if (!sMiniState.compareAndSet(1, 5)) {
                return;
            }
            try {
                f.setBoolean(null, true);
                sMiniState.set(0);
                Log.i("sIsMiniSwitchToFullscreen restored");
            } catch (Throwable t) {
                sMiniState.set(1);
                if (!sMiniErrLogged) {
                    sMiniErrLogged = true;
                    Log.e("restore sIsMiniSwitchToFullscreen failed", t);
                }
            }
        }
    }

    /** 当前 hasFeature 调用是否位于 FlexibleTaskController 的静态初始化（<clinit>）中。 */
    private static boolean inFlexibleTaskControllerClinit() {
        try {
            for (StackTraceElement e : new Throwable().getStackTrace()) {
                if ("<clinit>".equals(e.getMethodName())
                        && e.getClassName() != null
                        && e.getClassName().endsWith("FlexibleTaskController")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void hookMiniWindowFeature(ClassLoader cl) {
        int n = 0;
        Class<?> fcm = Reflect.findClass(cl, "com.oplus.content.OplusFeatureConfigManager",
                "com.oplus.content.OplusFeatureConfigManagerInternal");
        if (fcm != null) {
            for (java.lang.reflect.Method m : Reflect.methodsNamed(fcm, "hasFeature")) {
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length != 1 || ps[0] != String.class || m.getReturnType() != boolean.class) {
                    continue;
                }
                try {
                    de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            // 保留原来的 Context 捕获机会；非 mini_window 查询不触发 sync/门控副作用。
                            try {
                                Prefs.capture(param.args);
                                Prefs.captureFrom(param.thisObject);
                            } catch (Throwable ignored) {
                            }
                            Object a = param.args[0];
                            if (!(a instanceof String)
                                    || !((String) a).contains("mini_window_switch_to_fullscreen")) {
                                return;
                            }
                            boolean originalTrue = Boolean.TRUE.equals(param.getResult());
                            if (!on(param)) {
                                return;
                            }
                            if (!originalTrue) {
                                return;
                            }
                            if (inFlexibleTaskControllerClinit()) {
                                // 原厂返回 true，而这个 false 会写进 sIsMiniSwitchToFullscreen 的
                                // 初始化值：记录为“门控影响”，关闭门控时由 sync 恢复 true。
                                // 原厂返回 false 时不会走到这里，因此关闭时不会把 false 误改 true。
                                sMiniClinitForced = true;
                                // on(param) 里的 sync 若已在 <clinit> 中读到默认 false 并记 state=2，
                                // 这里改成 state=1（当前 false 可恢复为 true）。
                                sMiniState.compareAndSet(2, 1);
                            }
                            param.setResult(Boolean.FALSE);
                        }
                    });
                    n++;
                } catch (Throwable t) {
                    Log.e("hook feature failed", t);
                }
            }
        }
        Class<?> ftc = Reflect.findClass(cl, "com.android.server.wm.FlexibleTaskController");
        if (ftc != null) {
            try {
                java.lang.reflect.Field f = ftc.getDeclaredField("sIsMiniSwitchToFullscreen");
                f.setAccessible(true);
                sMiniField = f;
            } catch (Throwable t) {
                Log.e("resolve sIsMiniSwitchToFullscreen failed", t);
            }
        }
        // 不在安装阶段无条件写静态字段：开关打开才按需同步；关闭时会恢复原值（见 syncMiniWindowField）。
        syncMiniWindowField(on());
        Log.i("mini window feature hooks=" + n);
    }

    /**
     * isZoomSupportMultiWindow() only whitelists packages from getLocalSupportMultiWindowPkgList();
     * anything else is limited to a single small window (opening a second one collapses the first).
     * Let every package through.
     */
    private static void hookMultiZoomWhitelist(ClassLoader cl) {
        Class<?> svc = Reflect.findClass(cl, "com.android.server.wm.OplusZoomWindowManagerService");
        if (svc == null) {
            Log.e("OplusZoomWindowManagerService not found", new Throwable("missing"));
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(svc, "isZoomSupportMultiWindow")) {
            if (m.getReturnType() != boolean.class) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        if (Boolean.FALSE.equals(param.getResult())) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook multi zoom whitelist failed", t);
            }
        }
        Log.i("multi zoom whitelist hooks=" + n);
    }

    private static final java.util.Map<Integer, Object> TASKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Remember Task instances so the alpha restore can find them without anyTaskForId(). */
    private static void hookTaskCapture(ClassLoader cl) {
        Class<?> ftc = Reflect.findClass(cl, "com.android.server.wm.FlexibleWindowManagerService",
                "com.android.server.wm.FlexibleTaskController");
        if (ftc == null) {
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(ftc, "finishSplitDragAnimationAndStartFlexible")) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length < 1 || !ps[0].getName().endsWith("Task")) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!on(param)) {
                            return;
                        }
                        try {
                            Object task = param.args[0];
                            if (task == null) {
                                return;
                            }
                            Object id = field(task, "mTaskId");
                            if (id instanceof Integer) {
                                TASKS.put((Integer) id, task);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook finishSplit failed", t);
            }
        }
        Log.i("task capture hooks=" + n);
    }

    private static Object field(Object target, String name) throws Exception {
        Class<?> c = target.getClass();
        while (c != null && c != Object.class) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    /** Zoom-window (small window) switch is a cloud-config flag, off on phones. */
    private static void hookZoomWindow(ClassLoader cl) {
        Class<?> cfg = Reflect.findClass(cl, "com.android.server.wm.OplusZoomWindowConfig");
        if (cfg == null) {
            Log.e("OplusZoomWindowConfig not found", new Throwable("missing"));
            return;
        }
        int n = Reflect.hookByName(cfg, "isZoomWindowEnabled", null, Boolean.TRUE);
        Log.i("system_server zoom window hooks=" + n);
    }

    private static void hookLayoutPolicy(ClassLoader cl) {
        Class<?> cclr = Reflect.findClass(cl, "com.oplus.flexiblewindow.CanvasCalculateLayoutRect");
        if (cclr == null) {
            Log.e("CanvasCalculateLayoutRect not found in system_server", new Throwable("missing"));
            return;
        }
        int n = 0;
        n += Reflect.hookByName(cclr, "isTabletDevice", null, Boolean.TRUE);
        n += Reflect.hookByName(cclr, "isPhoneDisplay", android.content.Context.class, Boolean.FALSE);
        n += Reflect.forcePortraitThreeSplit(cl);
        // same reason: rewriting the final rects breaks enlarge/zoom.
        // fixTaskDataBounds flattens every TaskData rect to the same value, which destroys the
        // per-pane position and makes all small windows stack on one spot. Disabled.
        Log.i("system_server layout policy hooks=" + n);
    }
}
