package com.panl.hook.plugin.tuner.panorama;

import android.content.Context;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Hooks for com.oplus.pscanvas (多窗口 / 全景虚拟屏容器).
 *
 * The container decides "can I host a third app" in two places:
 *   com.oplus.pscanvas.canvasmode.canvas.util.FlexibleWindowUtil.M0(Context)
 *   i2.s.I()  -> "am I a tablet"
 * plus a size gate i2.s.x(Context) -> "am I a mid-size screen (phone)" that disables the
 * three-window layout on phones.
 */
public final class ContainerHooks {

    private static final String FEATURE_TABLET = "oplus.hardware.type.tablet";
    private static final String FEATURE_PANORAMA = "oplus.software.wms.panorama_work_station";
    private static final String FEATURE_FOLD = "oplus.hardware.type.fold";
    private static final String FEATURE_FLIP = "oplus.software.fold_remap_display_disabled";

    private ContainerHooks() {
    }

    public static void install(ClassLoader cl) {
        hookFeatureManager(cl);
        hookFlexibleWindowUtil(cl);
        hookDeviceType(cl);
        hookLayoutPolicy(cl);
        // The container lays a pane out at maxRect (2381px) when "useMax" is set, which is bigger
        // than the visible half-screen card, so the surface is scaled down and leaves black bars.
        // Clearing useMax makes it lay out at the real rect; maxRect is still kept, so "enlarge
        // window" can still grow the pane.
        hookUseMax(cl);
        hookZoomWindow(cl);
        hookMediumScreen(cl);
        hookSmallWindowGeometry(cl);
        // staggerSmallWindows mutates A0 rect list and broke small-window launch; keep off.
        // disabled: flattens per-pane rects, breaks small-window positions.
    }

    /**
     * com.oplus.flexiblewindow.CanvasCalculateLayoutRect picks a layout policy:
     *   isTabletDevice()  -> TabletCanvasCalculateLayoutRectPolicy  (3 panes)
     *   isPhoneDisplay()  -> PhoneCanvasCalculateLayoutRectPolicy   (2 panes only)
     * DEVICE_TYPE is a static final captured at class-init, so force the predicate directly.
     */
    private static void hookLayoutPolicy(ClassLoader cl) {
        Class<?> cclr = Reflect.findClass(cl, "com.oplus.flexiblewindow.CanvasCalculateLayoutRect");
        if (cclr == null) {
            Log.e("CanvasCalculateLayoutRect not found", new Throwable("missing"));
            return;
        }
        int n = 0;
        n += Reflect.hookByName(cclr, "isTabletDevice", null, Boolean.TRUE);
        // isPhoneDisplay() is aspect-ratio based and short-circuits straight into the 2-pane
        // policy in several branches, so it has to report "not a phone" as well.
        n += Reflect.hookByName(cclr, "isPhoneDisplay", android.content.Context.class, Boolean.FALSE);
        n += Reflect.forcePortraitThreeSplit(cl);
        Log.i("layout policy hooks=" + n);
    }

    /**
     * CanvasGestureManager.T() forwards touch events to the ScaleGestureDetector only when
     * !i2.s.x(context) - i.e. on "large" screens. A phone reports x()==true, so multi-finger
     * scale gestures (the 5-finger shrink-to-small-window) never reach the detector at all.
     */
    private static void hookMediumScreen(ClassLoader cl) {
        Class<?> s = Reflect.findClass(cl, "i2.s", "h2.s", "j2.s", "k2.s", "l2.s", "m2.s", "n2.s");
        if (s == null) {
            return;
        }
        int n = Reflect.hookByName(s, "x", android.content.Context.class, Boolean.FALSE);
        Log.i("medium-screen hook=" + n);
    }

    /**
     * f2.x.Q() bails out with "zoom window disabled" when FlexibleWindowUtil.e1() is false, and
     * e1() reflects into OplusZoomWindowConfig.isZoomWindowEnabled() which comes from the cloud
     * config - off on phones. Without it the 5-finger "shrink to small window" gesture never
     * initialises.
     */
    /**
     * f2.x.S(bundles) walks the panes and copies the system-supplied geometry into each small
     * window. Every bundle carries the SAME VisualBounds/LaunchBounds, so all small windows stack
     * on one spot. Offset them by the loop index here (it is a plain 0..n-1 counter, unlike
     * f13753E.indexOf(a) which resolved to 0 for every pane).
     */
    private static void hookSmallWindowGeometry(ClassLoader cl) {
        Class<?> cls = Reflect.findClass(cl, "f2.x");
        if (cls == null) {
            Log.e("f2.x not found", new Throwable("missing"));
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(cls, "S")) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || !java.util.List.class.isAssignableFrom(ps[0])) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!Reflect.gate(param)) {
                            return;
                        }
                        try {
                            if (!(param.args[0] instanceof java.util.List)) {
                                return;
                            }
                            java.util.List<?> list = (java.util.List<?>) param.args[0];
                            for (int i = 0; i < list.size(); i++) {
                                Object o = list.get(i);
                                if (o instanceof android.os.Bundle) {
                                    shift((android.os.Bundle) o, "androidx.flexible.VisualBounds", i);
                                    shift((android.os.Bundle) o, "androidx.flexible.LaunchBounds", i);
                                }
                            }
                        } catch (Throwable t) {
                            Log.e("shift small window failed", t);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook f2.x.S failed", t);
            }
        }
        Log.i("small window geometry hooks=" + n);
    }

    /**
     * Place the small windows in a triangle (top-left / top-right / bottom-left) instead of a
     * diagonal stack. When they sit close together the system groups them into one collapsible
     * pile; spreading them to distinct corners keeps them apart.
     */
    private static void shift(android.os.Bundle b, String key, int idx) {
        android.os.Parcelable p = b.getParcelable(key);
        if (!(p instanceof android.graphics.Rect)) {
            return;
        }
        android.graphics.Rect r = new android.graphics.Rect((android.graphics.Rect) p);
        android.util.DisplayMetrics dm = android.content.res.Resources.getSystem()
                .getDisplayMetrics();
        int sw = (int) (dm.widthPixels * 0.46f);
        int sh = (int) (sw * ((float) r.height() / Math.max(1, r.width())));
        int margin = (int) (16 * dm.density);
        int top = (int) (dm.heightPixels * 0.12f);
        int bottomTop = dm.heightPixels - sh - (int) (dm.heightPixels * 0.12f);
        switch (idx % 3) {
            case 0:
                r.set(margin, top, margin + sw, top + sh);
                break;
            case 1:
                r.set(dm.widthPixels - sw - margin, top,
                        dm.widthPixels - margin, top + sh);
                break;
            default:
                r.set(margin, bottomTop, margin + sw, bottomTop + sh);
                break;
        }
        b.putParcelable(key, r);
    }

    private static void hookZoomWindow(ClassLoader cl) {
        int n = 0;
        Class<?> fwu = Reflect.findClass(cl, "com.oplus.pscanvas.canvasmode.canvas.util.FlexibleWindowUtil");
        if (fwu != null) {
            n += Reflect.hookByName(fwu, "e1", android.content.Context.class, Boolean.TRUE);
        }
        Log.i("zoom window hooks=" + n);
    }

    private static void hookUseMax(ClassLoader cl) {
        Class<?> fwu = Reflect.findClass(cl, "com.oplus.pscanvas.canvasmode.canvas.util.FlexibleWindowUtil");
        if (fwu == null) {
            return;
        }
        int n = 0;
        for (java.lang.reflect.Method m : Reflect.methodsNamed(fwu, "R0")) {
            if (m.getReturnType() != boolean[].class || m.getParameterTypes().length != 2) {
                continue;
            }
            try {
                de.robv.android.xposed.XposedBridge.hookMethod(m, new de.robv.android.xposed.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!Reflect.gate(param)) {
                            return;
                        }
                        try {
                            Object src = param.args[0];
                            if (src instanceof java.util.List) {
                                param.setResult(new boolean[((java.util.List<?>) src).size()]);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                Log.e("hook R0 failed", t);
            }
        }
        if (n > 0) {
            Log.i("useMax hooks=" + n);
        }
    }

    /** Make the container believe this is a tablet that ships the panorama workstation feature. */
    private static void hookFeatureManager(ClassLoader cl) {
        Class<?> fcm = Reflect.findClass(cl,
                "com.oplus.content.OplusFeatureConfigManager",
                "com.oplus.content.OplusFeatureConfigManagerInternal");
        if (fcm == null) {
            Log.e("OplusFeatureConfigManager not found", new Throwable("missing"));
            return;
        }
        int hooked = 0;
        for (Method m : Reflect.methodsNamed(fcm, "hasFeature")) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || ps[0] != String.class || m.getReturnType() != boolean.class) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!Reflect.gate(param)) {
                            return;
                        }
                        Object arg = param.args[0];
                        if (!(arg instanceof String)) {
                            return;
                        }
                        String key = (String) arg;
                        if (FEATURE_TABLET.equals(key) || FEATURE_PANORAMA.equals(key)) {
                            param.setResult(Boolean.TRUE);
                        } else if (FEATURE_FOLD.equals(key) || FEATURE_FLIP.equals(key)) {
                            // Keep fold/flip off so we land on the tablet layout branch, not the flip one.
                            param.setResult(Boolean.FALSE);
                        }
                    }
                });
                hooked++;
            } catch (Throwable t) {
                Log.e("hook hasFeature failed", t);
            }
        }
        Log.i("feature manager hooked methods=" + hooked);
    }

    /** Hard override of the panorama gate. */
    private static void hookFlexibleWindowUtil(ClassLoader cl) {
        Class<?> util = Reflect.findClass(cl,
                "com.oplus.pscanvas.canvasmode.canvas.util.FlexibleWindowUtil");
        if (util == null) {
            Log.e("FlexibleWindowUtil not found", new Throwable("missing"));
            return;
        }
        Method m0 = Reflect.findMethod(util, "M0", Context.class);
        if (m0 == null) {
            // ColorOS 17 renamed it to O0; try the nearby obfuscation slots as well.
            for (String name : new String[]{"O0", "N0", "P0", "L0", "Q0"}) {
                m0 = Reflect.findMethod(util, name, Context.class);
                if (m0 != null) {
                    break;
                }
            }
        }
        if (m0 == null) {
            // Fall back to any single-argument boolean method that takes a Context.
            m0 = null;
            for (Method m : Reflect.methodsNamed(util, "M0")) {
                Class<?>[] ps = m.getParameterTypes();
                if (m.getReturnType() == boolean.class && ps.length == 1 && ps[0] == Context.class) {
                    m0 = m;
                    break;
                }
            }
        }
        if (m0 != null) {
            final Method target = m0;
            try {
                XposedBridge.hookMethod(target, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!Reflect.gate(param)) {
                            return;
                        }
                        param.setResult(Boolean.TRUE);
                    }
                });
                Log.i("M0 hooked");
            } catch (Throwable t) {
                Log.e("hook M0 failed", t);
            }
        } else {
            Log.e("M0 not found", new Throwable("missing"));
        }
    }

    /**
     * i2.s is the device-form helper (obfuscated package name, stable across ColorOS 15/16 builds
     * of this APK). I() = tablet, q() = fold, p() = flip, x(c) = mid-size screen, u(c) = wide.
     */
    private static void hookDeviceType(ClassLoader cl) {
        Class<?> s = Reflect.findClass(cl, "i2.s");
        if (s == null) {
            // Try a couple of alternate obfuscation buckets seen in other builds.
            s = Reflect.findClass(cl, "j2.s", "h2.s", "k2.s", "l2.s", "m2.s", "n2.s");
        }
        if (s == null) {
            s = scanDeviceTypeHelper(cl);
        }
        if (s == null) {
            Log.e("device type helper (i2.s) not found", new Throwable("missing"));
            return;
        }

        int n = 0;
        n += Reflect.hookByName(s, "I", null, Boolean.TRUE);   // isTablet
        n += Reflect.hookByName(s, "q", null, Boolean.TRUE);   // isFold (helps on foldables)

        // NOTE: leave x(Context)/u(Context)/e(Context) untouched. They describe the real screen
        // size and drive pane layout; faking them makes the container lay panes out for a tablet
        // and draw a scaled-down canvas with big black bars on a phone.

        Log.i("device type hooks applied=" + n + " class=" + s.getName());
    }

    /**
     * Fallback for builds where the device-form helper landed in a different obfuscated bucket.
     * It always lives at "&lt;letter&gt;&lt;digit&gt;.s" and always exposes static I()Z plus x(Context)Z.
     */
    private static Class<?> scanDeviceTypeHelper(ClassLoader cl) {
        for (char c = 'a'; c <= 'z'; c++) {
            for (int i = 0; i <= 3; i++) {
                String name = c + String.valueOf(i) + ".s";
                try {
                    Class<?> k = Class.forName(name, false, cl);
                    if (Reflect.findMethod(k, "I") != null
                            && Reflect.findMethod(k, "x", Context.class) != null) {
                        Log.i("device type helper discovered via scan: " + name);
                        return k;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }
}
