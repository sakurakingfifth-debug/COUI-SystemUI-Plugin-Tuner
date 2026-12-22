package com.panl.hook.plugin.tuner.feature;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** 从 AodRestore 1.3 合并：恢复被动画等级/面板能力探测隐藏的息屏与质感视效特性。 */
public final class FeatureRestore {
    private FeatureRestore() {}
    private static final String TAG = "[FCT-Feature] ";
    public static final String K_AOD = "fct_feature_aod";
    public static final String K_TEXTURE = "fct_feature_texture";
    private static final String KEY_PANORAMIC = "oplus_keyguard_panoramic_aod_support";
    private static final String KEY_WORKSHOP = "oplus_keyguard_workshop_aod_support";
    private static final String KEY_ALL_DAY = "oplus_keyguard_panoramic_aod_all_day_support";
    private static volatile boolean sAodSettingsWritten, sSystemUiSettingsWritten;

    private static void log(String s) { XposedBridge.log(TAG + s); }
    private static boolean enabled(Context c, String key) {
        if (c == null) return true;
        try { return Settings.Global.getInt(c.getContentResolver(), key, 0) != 0; }
        catch (Throwable t) { return false; }
    }
    private static Context app() {
        try { return com.panl.hook.plugin.tuner.AppCtx.current(); } catch (Throwable t) { return null; }
    }

    /* ---------------- com.oplus.aod ---------------- */
    public static void hookAod(ClassLoader cl) {
        if (!enabled(app(), K_AOD)) return;
        try {
            Class<?> c = XposedHelpers.findClass("com.oplus.aod.util.CommonUtils", cl);
            hookStaticBoolean(c, "isSupportFullAod", true);
            hookStaticBoolean(c, "isSupportInspirationAod", true);
            hookStaticBoolean(c, "isSupportFullOrInspirationAod", true);
            hookStaticBoolean(c, "isInspirationFeatureAod", true);
            hookStaticBoolean(c, "isOnlySupportInspirationAod", false);
        } catch (Throwable t) { log("AOD CommonUtils hook skipped: " + t); }
        try {
            Class<?> c = XposedHelpers.findClass("com.oplus.aod.util.SettingsUtils", cl);
            XposedBridge.hookAllMethods(c, "getKeyAodAllDaySupportSettings", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (enabled(app(), K_AOD)) p.setResult(1);
                }
            });
        } catch (Throwable t) { log("AOD all-day hook skipped: " + t); }
        try {
            XposedBridge.hookAllMethods(Settings.Secure.class, "getInt", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled(app(), K_AOD) || p.args.length < 2) return;
                        String k = (String) p.args[1];
                        if (KEY_PANORAMIC.equals(k) || KEY_WORKSHOP.equals(k) || KEY_ALL_DAY.equals(k)) p.setResult(1);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) { log("AOD Secure fallback skipped: " + t); }
        log("AOD hooks installed");
    }
    private static void hookStaticBoolean(Class<?> c, String name, final boolean value) {
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name) || m.getReturnType() != boolean.class || m.getParameterCount() != 1) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args.length == 1 && p.args[0] instanceof Context && enabled((Context) p.args[0], K_AOD)) {
                            ensureAod((Context) p.args[0]);
                            p.setResult(value);
                        }
                    } catch (Throwable ignored) {}
                }
            });
        }
    }
    private static void ensureAod(Context c) {
        if (sAodSettingsWritten) return;
        synchronized (FeatureRestore.class) {
            if (sAodSettingsWritten) return;
            sAodSettingsWritten = true;
            for (String k : new String[]{KEY_PANORAMIC, KEY_WORKSHOP, KEY_ALL_DAY}) {
                try { Settings.Secure.putInt(c.getContentResolver(), k, 1); } catch (Throwable ignored) {}
            }
        }
    }

    /* ---------------- com.android.systemui ---------------- */
    private static final String[] SYSTEMUI_BOOL_FIELDS = {
            "isSupportSmoothTransition", "isSupportPanoramic", "isSupportPanoramicAllDay",
            "isSupportPanoramicByPanelFeature", "isSupportPanoramicAllDayByPanelFeature"};
    public static void hookSystemUi(ClassLoader cl) {
        if (!enabled(app(), K_AOD)) return;
        try {
            Class<?> stc = XposedHelpers.findClass("com.oplus.systemui.aod.display.SmoothTransitionController", cl);
            XC_MethodHook force = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try { forceState(p.thisObject); } catch (Throwable ignored) {}
                }
            };
            try { XposedHelpers.findAndHookMethod(stc, "initSmoothTransitionState", force); } catch (Throwable ignored) {}
            for (Method m : stc.getDeclaredMethods()) if (m.getName().equals("init")) XposedBridge.hookMethod(m, force);
            for (String setter : new String[]{"setPanoramicStatusForApplication", "setWorkshopStatusForApplication", "setPanoramicSupportAllDayForApplication"}) {
                XposedBridge.hookAllMethods(stc, setter, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        if (enabled(app(), K_AOD) && p.args.length > 0 && p.args[0] instanceof Boolean) p.args[0] = Boolean.TRUE;
                    }
                });
            }
            log("SystemUI AOD hooks installed");
        } catch (Throwable t) { log("SystemUI AOD hooks skipped: " + t); }
    }
    private static void forceState(Object instance) {
        if (instance == null) return;
        Context c = app();
        if (!enabled(c, K_AOD)) return;
        for (String f : SYSTEMUI_BOOL_FIELDS) { try { XposedHelpers.setBooleanField(instance, f, true); } catch (Throwable ignored) {} }
        try { Object v = XposedHelpers.getObjectField(instance, "mContext"); if (v instanceof Context) c = (Context) v; } catch (Throwable ignored) {}
        if (c != null && !sSystemUiSettingsWritten) {
            synchronized (FeatureRestore.class) {
                if (!sSystemUiSettingsWritten) {
                    sSystemUiSettingsWritten = true;
                    for (String k : new String[]{KEY_PANORAMIC, KEY_WORKSHOP, KEY_ALL_DAY}) {
                        try { Settings.Secure.putInt(c.getContentResolver(), k, 1); } catch (Throwable ignored) {}
                    }
                }
            }
        }
    }

    /* ---------------- com.oplus.wallpapers ---------------- */
    public static void hookWallpapers(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass("com.oplus.wallpapers.rely.utils.DeviceInfoUtilsKt", cl);
            XposedBridge.hookAllMethods(c, "b", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (!enabled(app(), K_TEXTURE) || !fromTextureGate()) return;
                    p.setResult(2);
                }
            });
            log("Wallpapers texture entry hook installed");
        } catch (Throwable t) { log("Wallpapers hook skipped: " + t); }
    }
    private static boolean fromTextureGate() {
        for (StackTraceElement e : new Throwable().getStackTrace())
            if (e.getClassName().endsWith("MoreNewPersonalViewModel") || e.getClassName().endsWith("WallpapersSearchIndexablesProvider")) return true;
        return false;
    }

    /* ---------------- com.oplus.uxdesign ---------------- */
    public static void hookUxDesign(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass("com.oplus.uxdesign.common.v0", cl);
            XposedBridge.hookAllMethods(c, "b", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (enabled(app(), K_TEXTURE)) p.setResult(1);
                }
            });
            XposedBridge.hookAllMethods(c, "d", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (enabled(app(), K_TEXTURE)) p.setResult(1);
                }
            });
            XposedBridge.hookAllMethods(c, "c", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (enabled(app(), K_TEXTURE)) p.setResult(false);
                }
            });
            log("UXDesign texture hooks installed");
        } catch (Throwable t) { log("UXDesign hook skipped: " + t); }
    }
}
