package com.panl.hook.plugin.tuner.panorama;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Small reflection helpers so the module does not depend on XposedHelpers and can survive
 * class/method renames between ColorOS releases.
 */
final class Reflect {

    private Reflect() {
    }

    interface HookBody {
        void after(XC_MethodHook.MethodHookParam param) throws Throwable;
    }

    interface BeforeBody {
        void before(XC_MethodHook.MethodHookParam param) throws Throwable;
    }

    /**
     * 所有由 Reflect 生成的改写型回调统一走这里：每次执行都读 fct_desktop_on
     * （Prefs 内部 1 秒短缓存；初始 false；Context 不可用/读失败一律 false）。
     * 返回 false 时回调必须直接 return，保留原方法结果/原参数，不写任何静态字段。
     */
    static boolean gate(XC_MethodHook.MethodHookParam param) {
        try {
            if (param != null) {
                Prefs.capture(param.args);
                Prefs.captureFrom(param.thisObject);
            }
            return Prefs.enabled();
        } catch (Throwable t) {
            return false;
        }
    }

    static Class<?> findClass(ClassLoader cl, String... names) {
        for (String name : names) {
            try {
                return Class.forName(name, false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Hook every declared method with this name whose first parameter matches, whatever the return type. */
    static int hookByName(Class<?> clazz, String name, Class<?> firstParam, final Object result) {
        if (clazz == null) {
            return 0;
        }
        int count = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (!m.getName().equals(name) || Modifier.isAbstract(m.getModifiers())) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            if (firstParam != null) {
                if (ps.length < 1 || !firstParam.isAssignableFrom(ps[0])) {
                    continue;
                }
            } else if (ps.length != 0) {
                continue;
            }
            if (m.getReturnType() != boolean.class) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!gate(param)) {
                            return;
                        }
                        param.setResult(result);
                    }
                });
                count++;
            } catch (Throwable t) {
                Log.e("hook " + name + " failed", t);
            }
        }
        return count;
    }

    /** Hook by exact name + parameter list, forcing a boolean result. */
    static boolean hookBool(Class<?> clazz, String name, Object result, Class<?>... params) {
        if (clazz == null) {
            return false;
        }
        try {
            Method m = clazz.getDeclaredMethod(name, params);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!gate(param)) {
                        return;
                    }
                    param.setResult(result);
                }
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Hook a method and let the callback rewrite the result. */
    static boolean hookAfter(Class<?> clazz, String name, HookBody body, Class<?>... params) {
        if (clazz == null) {
            return false;
        }
        try {
            Method m = params == null || params.length == 0
                    ? clazz.getDeclaredMethod(name)
                    : clazz.getDeclaredMethod(name, params);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (!gate(param)) {
                        return;
                    }
                    body.after(param);
                }
            });
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        if (clazz == null) {
            return null;
        }
        try {
            return clazz.getDeclaredMethod(name, params);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** All declared methods with the given name (any signature). */
    static List<Method> methodsNamed(Class<?> clazz, String name) {
        List<Method> out = new ArrayList<>();
        if (clazz == null) {
            return out;
        }
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.getName().equals(name)) {
                out.add(m);
            }
        }
        return out;
    }

    static boolean isStaticBool(Method m) {
        return m.getReturnType() == boolean.class && Modifier.isStatic(m.getModifiers());
    }

    /**
     * Force the 3-pane layout direction to 4 on portrait screens.
     *
     * TabletCanvasCalculateLayoutRectPolicy.computeLayoutOrientation() decides between:
     *   3 = three columns, 4 = 1 top + 2 bottom, 5 = 2 top + 1 bottom, 6/7 = two columns
     * On a portrait phone with three portrait apps it returns 7 (two stacked left + one right),
     * which needs ~3850px of width for a 1272px screen and gets scaled down into a tiny canvas.
     * 4 lays out full-width on top and two side-by-side below, which exactly fills a phone.
     */
    static int forcePortraitThreeSplit(ClassLoader cl) {
        Class<?> tablet = findClass(cl,
                "com.oplus.flexiblewindow.TabletCanvasCalculateLayoutRectPolicy",
                "com.oplus.flexiblewindow.DefaultCanvasCalculateLayoutRectPolicy");
        if (tablet == null) {
            return 0;
        }
        int n = 0;
        for (Method m : methodsNamed(tablet, "computeLayoutOrientation")) {
            if (m.getReturnType() != int.class || m.getParameterTypes().length != 4) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!gate(param)) {
                            return;
                        }
                        try {
                            Object listObj = param.args[0];
                            Object ctxObj = param.args[3];
                            if (!(listObj instanceof java.util.List) || !(ctxObj instanceof android.content.Context)) {
                                return;
                            }
                            if (((java.util.List<?>) listObj).size() != 3) {
                                return;
                            }
                            android.content.res.Configuration cfg =
                                    ((android.content.Context) ctxObj).getResources().getConfiguration();
                            if (cfg.screenHeightDp > cfg.screenWidthDp) {
                                param.setResult(4);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook computeLayoutOrientation failed", t);
            }
        }
        return n;
    }

    /**
     * Recompute the 3-pane rects for direction 4 ("one on top, two below").
     *
     * The stock code derives the top pane's width from the widths of pane 1 and 2, which on a phone
     * are both full-screen (1272) instead of half, producing a 2579px-wide canvas that then has to
     * be scaled down - the "wrong proportions / big black bars" symptom. Here we lay it out from
     * the pane's own rect so the canvas is exactly screen width.
     */
    static int fixPortraitThreeSplitRects(ClassLoader cl) {
        Class<?> cclr = findClass(cl, "com.oplus.flexiblewindow.CanvasCalculateLayoutRect");
        if (cclr == null) {
            return 0;
        }
        int n = 0;
        for (Method m : methodsNamed(cclr, "getCanvasLayoutRect")) {
            if (!java.util.List.class.isAssignableFrom(m.getReturnType())
                    || m.getParameterTypes().length != 4) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!gate(param)) {
                            return;
                        }
                        try {
                            Object resObj = param.getResult();
                            if (!(resObj instanceof java.util.List)) {
                                return;
                            }
                            int size = ((java.util.List<?>) resObj).size();
                            if (size != 2 && size != 3) {
                                return;
                            }
                            android.util.DisplayMetrics dm = android.content.res.Resources
                                    .getSystem().getDisplayMetrics();
                            int w = dm.widthPixels;
                            int gap = (int) (10 * dm.density);
                            int availH = dm.heightPixels - gap;
                            int h = (availH - gap) / 2;
                            int half = (w - gap) / 2;
                            if (w <= 0 || h <= 0) {
                                return;
                            }
                            java.util.List<android.graphics.Rect> out = new java.util.ArrayList<>();
                            if (size == 2) {
                                out.add(new android.graphics.Rect(0, 0, w, h));
                                out.add(new android.graphics.Rect(0, h + gap, w, h + gap + h));
                            } else {
                                out.add(new android.graphics.Rect(0, 0, w, h));
                                out.add(new android.graphics.Rect(0, h + gap, half, h + gap + h));
                                out.add(new android.graphics.Rect(half + gap, h + gap, w, h + gap + h));
                            }
                            param.setResult(out);
                        } catch (Throwable t) {
                            Log.e("rewrite three-pane rects failed", t);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook threeSplitLayout failed", t);
            }
        }
        return n;
    }

    /**
     * The container (pscanvas) does its own layout pass - FlexibleWindowUtil.a2() for two panes and
     * Z1() for three - and that result is what the panes are actually rendered with. The system-side
     * rects alone are not enough: the container kept laying panes out at 2381px tall on a 2772px
     * screen, so each pane got a canvas bigger than its viewport and showed black bars.
     *
     * Methods are matched by signature so obfuscated names (a2/Z1) do not matter.
     */
    static int fixContainerLayoutRects(ClassLoader cl) {
        Class<?> fwu = findClass(cl, "com.oplus.pscanvas.canvasmode.canvas.util.FlexibleWindowUtil");
        if (fwu == null) {
            return 0;
        }
        int n = 0;
        for (Method m : fwu.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())
                    || !java.util.List.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            final boolean twoPane = ps.length == 4
                    && ps[0] == android.content.Context.class
                    && java.util.List.class.isAssignableFrom(ps[1])
                    && ps[2] == int.class
                    && ps[3] == float.class;
            final boolean threePane = ps.length == 3
                    && java.util.List.class.isAssignableFrom(ps[0])
                    && ps[1] == int.class
                    && ps[2] == float.class;
            if (!twoPane && !threePane) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!gate(param)) {
                            return;
                        }
                        try {
                            Object src = param.args[twoPane ? 1 : 0];
                            if (!(src instanceof java.util.List)) {
                                return;
                            }
                            int size = ((java.util.List<?>) src).size();
                            if ((twoPane && size != 2) || (threePane && size != 3)) {
                                return;
                            }
                            android.util.DisplayMetrics dm = android.content.res.Resources
                                    .getSystem().getDisplayMetrics();
                            int w = dm.widthPixels;
                            int gap = (int) (10 * dm.density);
                            int avail = dm.heightPixels - gap;
                            int h = (avail - gap) / 2;
                            int half = (w - gap) / 2;
                            if (w <= 0 || h <= 0) {
                                return;
                            }
                            java.util.List<android.graphics.Rect> out = new java.util.ArrayList<>();
                            if (twoPane) {
                                out.add(new android.graphics.Rect(0, 0, w, h));
                                out.add(new android.graphics.Rect(0, h + gap, w, h + gap + h));
                            } else {
                                out.add(new android.graphics.Rect(0, 0, w, h));
                                out.add(new android.graphics.Rect(0, h + gap, half, h + gap + h));
                                out.add(new android.graphics.Rect(half + gap, h + gap, w, h + gap + h));
                            }
                            param.setResult(out);
                        } catch (Throwable t) {
                            Log.e("container layout rewrite failed", t);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook container layout failed", t);
            }
        }
        if (n > 0) {
            Log.i("container layout hooks=" + n);
        }
        return n;
    }

    /**
     * The pane bounds come from TaskData.maxRect (2381px on this 2772px screen). The container then
     * fits a 2381-tall surface into a 1351-tall card by scaling it down, which is why apps looked
     * shrunken with black bars and hit targets drifted. Shrink rect/maxRect/fillInRect to the real
     * pane size so the surface is created at the right size in the first place.
     */
    static int fixTaskDataBounds(ClassLoader cl) {
        Class<?> cclr = findClass(cl, "com.oplus.flexiblewindow.CanvasCalculateLayoutRect");
        if (cclr == null) {
            return 0;
        }
        int n = 0;
        for (Method m : methodsNamed(cclr, "getTaskDataList")) {
            if (!java.util.List.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!gate(param)) {
                            return;
                        }
                        try {
                            Object res = param.getResult();
                            if (!(res instanceof java.util.List)) {
                                return;
                            }
                            java.util.List<?> list = (java.util.List<?>) res;
                            if (list.size() < 2 || list.size() > 3) {
                                return;
                            }
                            android.util.DisplayMetrics dm = android.content.res.Resources
                                    .getSystem().getDisplayMetrics();
                            int w = dm.widthPixels;
                            int gap = (int) (10 * dm.density);
                            int h = (dm.heightPixels - 2 * gap) / 2;
                            if (w <= 0 || h <= 0) {
                                return;
                            }
                            for (Object td : list) {
                                setRectField(td, "rect", w, h);
                                setRectField(td, "maxRect", w, h);
                                setRectField(td, "fillInRect", w, h);
                                setRectField(td, "predictRect", w, h);
                                setRectField(td, "predictMaxRect", w, h);
                            }
                        } catch (Throwable t) {
                            Log.e("fixTaskDataBounds failed", t);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook getTaskDataList failed", t);
            }
        }
        if (n > 0) {
            Log.i("taskData bounds hooks=" + n);
        }
        return n;
    }

    /**
     * When the 3-pane canvas shrinks into small windows, every pane is launched with the same rect
     * (they are all full-screen in the canvas), so the small windows land exactly on top of each
     * other and it looks like only one survived. Offset them so all of them are visible.
     */
    static int staggerSmallWindows(ClassLoader cl) {
        Class<?> fwu = findClass(cl, "com.oplus.pscanvas.canvasmode.canvas.util.FlexibleWindowUtil");
        if (fwu == null) {
            return 0;
        }
        int n = 0;
        for (Method m : methodsNamed(fwu, "A0")) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 4 || ps[0] != int[].class
                    || !java.util.List.class.isAssignableFrom(ps[1])
                    || ps[2] != float[].class
                    || ps[3] != android.os.Bundle.class) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!gate(param)) {
                            return;
                        }
                        try {
                            if (!(param.args[1] instanceof java.util.List)) {
                                return;
                            }
                            java.util.List<?> rects = (java.util.List<?>) param.args[1];
                            if (rects.size() < 2) {
                                return;
                            }
                            int off = (int) (36 * android.content.res.Resources.getSystem()
                                    .getDisplayMetrics().density);
                            for (int i = 0; i < rects.size(); i++) {
                                Object o = rects.get(i);
                                if (!(o instanceof android.graphics.Rect)) {
                                    continue;
                                }
                                android.graphics.Rect r = new android.graphics.Rect((android.graphics.Rect) o);
                                r.offset(i * off, i * off);
                                ((java.util.List) rects).set(i, r);
                            }
                        } catch (Throwable t) {
                            Log.e("stagger small windows failed", t);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook A0 failed", t);
            }
        }
        if (n > 0) {
            Log.i("small window stagger hooks=" + n);
        }
        return n;
    }

    private static void setRectField(Object target, String name, int w, int h) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, new android.graphics.Rect(0, 0, w, h));
        } catch (Throwable ignored) {
        }
    }
}
