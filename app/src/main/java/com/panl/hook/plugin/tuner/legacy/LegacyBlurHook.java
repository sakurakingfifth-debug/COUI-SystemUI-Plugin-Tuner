package com.panl.hook.plugin.tuner.legacy;

import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 旧芯片专场：按需关闭 ColorOS 17 通知中心 / 控制中心的整窗平台高斯模糊。
 *
 * <p>ColorOS 17 把通知页和控制中心放在同一个 NotificationShade 窗口里，共用
 * {@code PlatformBlurManagerImpl.isUnsupportBlur()} 作为平台高斯模糊的总闸门。
 * 这里只在这一个方法上追加判断：没有开启旧芯片开关时直接保留原结果；
 * 开启后只对当前正在展示的那一页返回“不支持模糊”，由系统原逻辑自行暂停
 * {@code Blur.pauseWindowBlur()}。不修改壁纸、卡片内容或系统文件。</p>
 *
 * <p>开关每次从 Settings.Global 读取，缺省/读失败按关闭处理。两个键只在用户于
 * 「旧芯片专场」页面首次手动开启时才写入，之后正常记忆开/关状态。</p>
 */
public final class LegacyBlurHook {

    private static final String TAG = "FCT-LegacyBlur";
    private static final String CLS_PANEL =
            "com.oplus.systemui.separate.OplusSeparateNotificationAndQSExImpl";
    private static final String CLS_PLATFORM_BLUR =
            "com.oplus.systemui.panelanimation.platformblur.PlatformBlurManagerImpl";
    private static final String CLS_QS_HOST =
            "com.oplus.systemui.separate.OplusSeparateQSManager$SeparateQSHost";
    private static final String CLS_GAUSS_BLUR =
            "com.oplus.systemui.blur.GaussBlurUtils";
    private static final String CLS_FEATURE_OPTION =
            "com.oplusos.systemui.common.feature.NotificationFeatureOption";

    private static final int MODE_UNKNOWN = 0;
    private static final int MODE_NOTIFICATION = 1;
    private static final int MODE_CONTROL_CENTER = 2;

    private static volatile int sPanelMode = MODE_UNKNOWN;
    private static volatile boolean sInstalled;
    private static volatile Field sContextField;
    private static volatile boolean sContextFieldFailed;
    private static volatile Field sGaussDisabledField;
    private static volatile boolean sGaussFieldLookupFailed;
    private static volatile boolean sOriginalGaussDisabled;

    private static volatile long sCfgAt = -10000L;
    private static volatile Context sCfgContext;
    private static volatile boolean sDisableNotification;
    private static volatile boolean sDisableControlCenter;

    private static int sLogCount;
    private static int sLastDecision = Integer.MIN_VALUE;

    private LegacyBlurHook() {
    }

    public static void install(ClassLoader cl) {
        synchronized (LegacyBlurHook.class) {
            if (sInstalled) {
                return;
            }
        }
        int n = 0;
        n += hookFeatureOption(cl);
        n += hookPanelFractions(cl);
        n += hookQsManagerState(cl);
        n += hookGaussBlur(cl);
        n += hookPlatformBlur(cl);
        if (n > 0) {
            synchronized (LegacyBlurHook.class) {
                sInstalled = true;
            }
        }
        log("installed hooks=" + n);
    }

    /**
     * 记录当前展开的是通知页还是控制中心。
     * ColorOS 分开的通知/QS 动画分别通过这两个方法报告展开比例。
     */
    private static int hookPanelFractions(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Class.forName(CLS_PANEL, false, cl);
            Method notifyMethod = declared(c, "updateNotifyExpandFraction", float.class, boolean.class);
            if (notifyMethod != null) {
                XposedBridge.hookMethod(notifyMethod, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Float) {
                            onNotifyFraction((Float) param.args[0]);
                        }
                    }
                });
                n++;
            } else {
                log("updateNotifyExpandFraction not found");
            }
            Method qsMethod = declared(c, "updateQSExpandFraction",
                    float.class, float.class, float.class, boolean.class);
            if (qsMethod != null) {
                XposedBridge.hookMethod(qsMethod, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Float) {
                            onQsFraction((Float) param.args[0]);
                        }
                    }
                });
                n++;
            } else {
                log("updateQSExpandFraction not found");
            }
        } catch (Throwable t) {
            log("hookPanelFractions failed: " + t);
        }
        return n;
    }

    private static void onNotifyFraction(float fraction) {
        boolean showing = fraction > 0.01f;
        int old = sPanelMode;
        if (showing) {
            sPanelMode = MODE_NOTIFICATION;
        } else if (old == MODE_NOTIFICATION) {
            sPanelMode = MODE_UNKNOWN;
        }
        if (old != sPanelMode) {
            sCfgAt = -10000L;
            applyGaussField();
            log("panel " + modeName(old) + " -> " + modeName(sPanelMode)
                    + " notifyFraction=" + fraction);
        }
    }

    private static void onQsFraction(float fraction) {
        boolean showing = fraction > 0.01f;
        int old = sPanelMode;
        if (showing) {
            sPanelMode = MODE_CONTROL_CENTER;
        } else if (old == MODE_CONTROL_CENTER) {
            sPanelMode = MODE_UNKNOWN;
        }
        if (old != sPanelMode) {
            sCfgAt = -10000L;
            applyGaussField();
            log("panel " + modeName(old) + " -> " + modeName(sPanelMode)
                    + " qsFraction=" + fraction);
        }
    }

    /**
     * 控制中心的展开状态比窗口模糊恢复更早更新；用它提前识别当前页，避免等到
     * PlatformBlurManagerImpl 已经决定恢复模糊后才收到动画比例。
     */
    private static int hookQsManagerState(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> host = Class.forName(CLS_QS_HOST, false, cl);
            Method state = declared(host, "updateSeparateQSExpandState", boolean.class);
            if (state != null) {
                XposedBridge.hookMethod(state, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Boolean) {
                            onQsVisibility((Boolean) param.args[0]);
                        }
                    }
                });
                n++;
            } else {
                log("updateSeparateQSExpandState not found");
            }
            Method expansion = declared(host, "updateSeparateQSExpansion",
                    float.class, boolean.class, boolean.class, float.class);
            if (expansion != null) {
                XposedBridge.hookMethod(expansion, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Float) {
                            float f = (Float) param.args[0];
                            if (f > 0.01f) onQsFraction(f);
                        }
                    }
                });
                n++;
            }
        } catch (Throwable t) {
            log("hookQsManagerState failed: " + t);
        }
        return n;
    }

    private static void onQsVisibility(boolean visible) {
        int old = sPanelMode;
        if (visible) {
            sPanelMode = MODE_CONTROL_CENTER;
        } else if (old == MODE_CONTROL_CENTER) {
            sPanelMode = MODE_UNKNOWN;
        }
        if (old != sPanelMode) {
            sCfgAt = -10000L;
            applyGaussField();
            log("qsVisible=" + visible + " panel " + modeName(old) + " -> " + modeName(sPanelMode));
        }
    }

    /**
     * 一部分材质直接读取 NotificationFeatureOption.isGaussBlurDisabled 静态字段，
     * 不调用 GaussBlurUtils 方法。只在这些页展开且用户开启对应开关时把该字段置 true，
     * 离开面板恢复系统原值；不写盘、不修改系统 feature 数据库。
     */
    private static int hookFeatureOption(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Class.forName(CLS_FEATURE_OPTION, false, cl);
            Field f = c.getDeclaredField("isGaussBlurDisabled");
            f.setAccessible(true);
            sGaussDisabledField = f;
            try {
                sOriginalGaussDisabled = f.getBoolean(null);
            } catch (Throwable ignored) {
            }
            Method load = declared(c, "loadAppFeature", Context.class);
            if (load != null) {
                XposedBridge.hookMethod(load, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            sOriginalGaussDisabled = f.getBoolean(null);
                            applyGaussField();
                        } catch (Throwable t) {
                            log("loadAppFeature hook failed: " + t);
                        }
                    }
                });
                n++;
            }
        } catch (Throwable t) {
            sGaussFieldLookupFailed = true;
            log("feature field unavailable: " + t);
        }
        return n;
    }

    private static void applyGaussField() {
        Field f = sGaussDisabledField;
        if (f == null || sGaussFieldLookupFailed) {
            return;
        }
        try {
            boolean want = sOriginalGaussDisabled;
            int mode = sPanelMode;
            if (!want && mode != MODE_UNKNOWN) {
                Context ctx = applicationContext();
                if (ctx == null) {
                    return;
                }
                refreshFlags(ctx);
                if (mode == MODE_NOTIFICATION) {
                    want = sDisableNotification;
                } else if (mode == MODE_CONTROL_CENTER) {
                    want = sDisableControlCenter;
                }
            }
            boolean current = f.getBoolean(null);
            if (current != want) {
                f.setBoolean(null, want);
                log("gaussField override=" + want + " mode=" + modeName(mode));
            }
        } catch (Throwable t) {
            log("applyGaussField failed: " + t);
        }
    }

    /**
     * 不少通知卡片/控制中心材质在布局阶段直接询问 GaussBlurUtils；只拦
     * PlatformBlurManagerImpl 的最终判断会留下这些已创建的模糊层。
     * 这里按当前页同步同一判定，让它们一开始就走无高斯模糊分支。
     */
    private static int hookGaussBlur(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_GAUSS_BLUR, false, cl);
            Method m = declared(c, "isGaussBlurDisabled");
            if (m == null || m.getReturnType() != boolean.class) {
                log("GaussBlurUtils.isGaussBlurDisabled not found");
                return 0;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (Boolean.TRUE.equals(param.getResult())) {
                            return;
                        }
                        boolean suppressed = shouldSuppress(applicationContext());
                        if (suppressed) {
                            param.setResult(Boolean.TRUE);
                            reportDecision(sPanelMode, false, sDisableNotification,
                                    sDisableControlCenter, true);
                        }
                    } catch (Throwable t) {
                        log("GaussBlurUtils hook failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookGaussBlur failed: " + t);
            return 0;
        }
    }

    private static int hookPlatformBlur(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_PLATFORM_BLUR, false, cl);
            Method m = declared(c, "isUnsupportBlur");
            if (m == null || m.getReturnType() != boolean.class) {
                log("isUnsupportBlur not found");
                return 0;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        boolean original = Boolean.TRUE.equals(param.getResult());
                        if (original) {
                            return;
                        }
                        boolean suppress = shouldSuppress(contextOf(param.thisObject));
                        if (suppress) {
                            param.setResult(Boolean.TRUE);
                        }
                        reportDecision(sPanelMode, original, sDisableNotification,
                                sDisableControlCenter, suppress);
                    } catch (Throwable t) {
                        log("isUnsupportBlur hook failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookPlatformBlur failed: " + t);
            return 0;
        }
    }

    private static Context contextOf(Object manager) {
        if (manager == null) {
            return null;
        }
        Field f = sContextField;
        if (f == null && !sContextFieldFailed) {
            try {
                f = manager.getClass().getDeclaredField("context");
                f.setAccessible(true);
                sContextField = f;
            } catch (Throwable t) {
                sContextFieldFailed = true;
                log("context field unavailable: " + t);
                return null;
            }
        }
        if (f == null) {
            return null;
        }
        try {
            Object v = f.get(manager);
            return v instanceof Context ? (Context) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Context applicationContext() {
        Context ctx = sCfgContext;
        if (ctx != null) {
            return ctx;
        }
        try {
            ctx = AppCtx.current();
            if (ctx != null) {
                Context app = ctx.getApplicationContext();
                sCfgContext = app != null ? app : ctx;
                return sCfgContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 读取当前页与开关，并应用到所有高斯模糊消费者。 */
    private static boolean shouldSuppress(Context ctx) {
        if (ctx == null) {
            return false;
        }
        refreshFlags(ctx);
        boolean notif = sDisableNotification;
        boolean control = sDisableControlCenter;
        int mode = sPanelMode;
        if (mode == MODE_NOTIFICATION) {
            return notif;
        }
        if (mode == MODE_CONTROL_CENTER) {
            return control;
        }
        return false;
    }

    private static void refreshFlags(Context ctx) {
        long now = SystemClock.elapsedRealtime();
        if (ctx == sCfgContext && now - sCfgAt >= 0 && now - sCfgAt < 250L) {
            return;
        }
        boolean notif = false;
        boolean control = false;
        try {
            ContentResolver cr = ctx.getContentResolver();
            notif = Settings.Global.getInt(cr, Const.K_OLDCHIP_NOTIFICATION_BLUR_OFF, 0) != 0;
            control = Settings.Global.getInt(cr, Const.K_OLDCHIP_CONTROL_CENTER_BLUR_OFF, 0) != 0;
        } catch (Throwable t) {
            notif = false;
            control = false;
        }
        sDisableNotification = notif;
        sDisableControlCenter = control;
        sCfgContext = ctx;
        sCfgAt = now;
    }

    private static void reportDecision(int mode, boolean original, boolean notif,
                                       boolean control, boolean suppress) {
        int sig = (mode << 5) | (original ? 16 : 0) | (notif ? 8 : 0)
                | (control ? 4 : 0) | (suppress ? 2 : 0);
        if (sig == sLastDecision) {
            return;
        }
        sLastDecision = sig;
        log("decision mode=" + modeName(mode) + " original=" + original
                + " notificationOff=" + notif + " controlCenterOff=" + control
                + " suppress=" + suppress);
    }

    private static Method declared(Class<?> c, String name, Class<?>... types) {
        try {
            return c.getDeclaredMethod(name, types);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String modeName(int mode) {
        if (mode == MODE_NOTIFICATION) {
            return "notification";
        }
        if (mode == MODE_CONTROL_CENTER) {
            return "controlCenter";
        }
        return "unknown";
    }

    private static synchronized void log(String msg) {
        if (sLogCount >= 80) {
            return;
        }
        sLogCount++;
        XposedBridge.log(TAG + ": " + msg);
    }
}
