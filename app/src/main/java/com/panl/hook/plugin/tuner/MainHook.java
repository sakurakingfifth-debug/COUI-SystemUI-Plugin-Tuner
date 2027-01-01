package com.panl.hook.plugin.tuner;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * ColorOS 流体云卡片外观调节。
 *
 * 只用 XposedBridge.hookMethod + 原生反射，不依赖 XposedHelpers
 * （LSPosed 2.x 把 findAndHookMethod 的返回值从 void 改成了 Unhook，二进制不兼容）。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String PKG = "com.android.systemui";
    /** ColorOS 把流体云的展开卡片放在插件进程里画，同一套钩子要跟着进去 */
    private static final String PKG_PLUGINS = "com.oplus.systemui.plugins";
    private static final String VER = "2.09";

    private static final String C_HELPER = "com.oplus.systemui.notification.lockscreen.capsule.CapsuleBackgroundHelper";
    private static final String C_SCRIM = "com.oplus.systemui.notification.lockscreen.capsule.CapsuleScrimView";
    private static final String C_CAPSULE_ITEM = "com.oplus.systemui.notification.lockscreen.capsule.CapsuleItemView";
    private static final String C_BLUR_MGR = "com.oplus.systemui.notification.blur.ViewBlurManager";
    private static final String C_CARD_TYPE = C_BLUR_MGR + "$CardType";
    private static final String C_BLUR_MODE = "com.oplus.systemui.notification.row.material.NotificationBlurMode";
    private static final String C_BLUR_CFG = "com.oplusos.systemui.common.blurability.BlurConfig";
    private static final String C_MIX_SHADER = "com.oplusos.systemui.common.blurability.MixColorWithShader";
    private static final String C_MIX_SINGLE = "com.oplusos.systemui.common.blurability.BlurMixConfig$BlurMixSingleWithShader";
    private static final String C_MIX_MULTI = "com.oplusos.systemui.common.blurability.BlurMixConfig$BlurMixMultiWithShader";
    private static final String C_CUSTOM_ROW = "com.oplus.systemui.notification.row.NotificationBackgroundCustomRowHandler";
    private static final String C_CUSTOM_ROW_VIEW = "com.oplus.systemui.statusbar.notification.customcard.OplusCustomRow";
    private static final String C_ROW_PROVIDER = "com.oplus.systemui.notification.row.NotificationMenuRowProviderKt";

    private static final Map<Object, Boolean> CAPSULE_CFG =
            Collections.synchronizedMap(new WeakHashMap<Object, Boolean>());
    private static final Map<Object, Integer> TINT_VER =
            Collections.synchronizedMap(new WeakHashMap<Object, Integer>());
    /** CapsuleBackgroundHelper → 已经应用过的设置版本号（用来做免重启热更新） */
    private static final Map<Object, Integer> APPLIED_VER =
            Collections.synchronizedMap(new WeakHashMap<Object, Integer>());
    /** BlurConfig → 第一次见到的原厂混色（top/bottom），避免热更新时 alpha 叠乘 */
    private static final Map<Object, int[]> STOCK_MIX =
            Collections.synchronizedMap(new WeakHashMap<Object, int[]>());
    private static ClassLoader sCl;
    private static final Map<String, Integer> LOGN = new HashMap<String, Integer>();

    private static Constructor<?> sMixShaderCtor;
    private static Constructor<?> sMixSingleCtor;
    private static boolean sGradientHooked;
    private static Constructor<?> sMixMultiCtor;
    private static Object sMixCache;
    private static int sMixKey = Integer.MIN_VALUE;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        // 无条件日志：用来判断模块有没有被注入到该进程（尤其是 system_server）
        de.robv.android.xposed.XposedBridge.log("MainHook entered: " + lp.packageName);

        if (lp == null || lp.packageName == null) {
            return;
        }
        // 特性补全（从 AodRestore 1.3 合并）：息屏、主题壁纸与质感视效宿主。
        if ("com.oplus.aod".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.feature.FeatureRestore.hookAod(lp.classLoader);
            return;
        }
        if ("com.oplus.wallpapers".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.feature.FeatureRestore.hookWallpapers(lp.classLoader);
            return;
        }
        if ("com.oplus.uxdesign".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.feature.FeatureRestore.hookUxDesign(lp.classLoader);
            return;
        }
        // 特性补全：解除三方应用暗色白名单（设置进程负责列表展示与写入 open_app/click_app）。
        if ("com.android.settings".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.feature.DarkModeWhitelistHook.installSettings(lp.classLoader);
            return;
        }
        if ("com.heytap.market".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.feature.MarketHooks.install(lp.classLoader);
            return;
        }
        if ("com.heytap.mydevices".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.wearable.DeviceSpaceWatchBridge.install(lp.classLoader);
            return;
        }
        // OHealth：为手表详情卡片提供真实的“我的表盘”列表和原厂切换通道。
        if ("com.heytap.health.international".equals(lp.packageName)) {
            if (lp.processName == null || !lp.processName.contains(":")) {
                com.panl.hook.plugin.tuner.wearable.WatchFaceCardBridge.installOHealth(lp.classLoader);
            }
            return;
        }
        // POP 实况照片（来自 X10PM-POP）：相机 / 相册两个进程
        if (com.revo.livephoto6s.hook.HookConfig.PKG_CAMERA.equals(lp.packageName)
                || com.revo.livephoto6s.hook.HookConfig.PKG_GALLERY.equals(lp.packageName)) {
            com.revo.livephoto6s.hook.PopHook.install(lp);
            return;
        }
        // 系统桌面（全景虚拟屏）：system_server 与多窗口进程
        if ("android".equals(lp.packageName) || "system".equals(lp.packageName)) {
            // system_server 里读不到 App 的 SharedPreferences（SELinux），
            // Prefs.enabled() 会恒为 false，导致 hook 一个都装不上。
            // 这里改为无条件安装，开关只影响 UI 显示。
            boolean en = false;
            try {
                en = com.panl.hook.plugin.tuner.panorama.Prefs.enabled();
            } catch (Throwable ignored) {
            }
            de.robv.android.xposed.XposedBridge.log(
                    "MainHook: system branch, prefs.enabled=" + en + " -> install hooks anyway");
            // 本 boot 的 system_server 心跳：ScopeGate 用它区分“已验证就绪”和“无法确认”。
            // 后台有界重试，拿不到 Context/写失败都静默，绝不阻塞 system_server 启动。
            writeSystemServerHeartbeat();
            com.panl.hook.plugin.tuner.panorama.SystemServerHooks.install(lp.classLoader);
            try {
                com.panl.hook.plugin.tuner.haptic.HapticHooks.install(lp.classLoader);
            } catch (Throwable t) {
                de.robv.android.xposed.XposedBridge.log("MainHook: HapticHooks install failed — " + t);
            }
            try {
                com.panl.hook.plugin.tuner.feature.DarkModeWhitelistHook.installSystemServer(lp.classLoader);
            } catch (Throwable t) {
                de.robv.android.xposed.XposedBridge.log("MainHook: DarkModeWhitelistHook install failed — " + t);
            }
            // 四指气泡手势开启时，强制所有（包括非可调整大小）应用可进入气泡窗口。
            try {
                com.panl.hook.plugin.tuner.feature.AppBubbleGestureHook.installSystemServer(lp.classLoader);
            } catch (Throwable t) {
                de.robv.android.xposed.XposedBridge.log("MainHook: AppBubbleGesture system hook failed — " + t);
            }
            return;
        }
        if ("com.oplus.pscanvas".equals(lp.packageName)) {
            // 同 system_server：容器进程里 Prefs.enabled() 读不到设置会返回 false，
            // 之前因此从未安装容器 hook，导致 3 面板算不出布局。
            boolean en = false;
            try {
                en = com.panl.hook.plugin.tuner.panorama.Prefs.enabled();
            } catch (Throwable ignored) {
            }
            de.robv.android.xposed.XposedBridge.log(
                    "MainHook: psc anvas, prefs.enabled=" + en + " -> install container hooks");
            com.panl.hook.plugin.tuner.panorama.ContainerHooks.install(lp.classLoader);
            return;
        }
        // 系统桌面：堆叠模式左右滑补振动
        if ("com.android.launcher".equals(lp.packageName)) {
            try {
                com.panl.hook.plugin.tuner.launcher.LauncherStackHaptic.install(lp.classLoader);
                com.panl.hook.plugin.tuner.launcher.LauncherIconAlignment.install(lp.classLoader);
                com.panl.hook.plugin.tuner.legacy.LauncherDrawerBackgroundHook.install(lp.classLoader);
                com.panl.hook.plugin.tuner.launcher.LauncherAppTiltAnim.install(lp.classLoader);
                // 桌面设备卡片点击原先直接启动 eBadge；仅将桥接手表的详情跳转改道到原生面板。
                com.panl.hook.plugin.tuner.wearable.DeviceSpaceWatchBridge.installLaunchRouting();
            } catch (Throwable t) {
                de.robv.android.xposed.XposedBridge.log("MainHook: LauncherStackHaptic failed — " + t);
            }
            return;
        }
        if ("com.oplus.keyguard.style.widgets".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.legacy.LegacyBlurHook.installKeyguardWidgets(lp.classLoader);
            return;
        }
        if ("com.coloros.assistantscreen".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.legacy.AssistantScreenBackgroundHook.install(lp.classLoader);
            // 桌面搜索/速览中的设备快捷卡片由速览进程承载点击，同样只接管桥接手表的详情启动。
            com.panl.hook.plugin.tuner.wearable.DeviceSpaceWatchBridge.installLaunchRouting();
            return;
        }
        if ("com.oplus.keyguard.clock.base".equals(lp.packageName)) {
            com.panl.hook.plugin.tuner.legacy.LegacyBlurHook.installKeyguardBottomShortcuts(lp.classLoader);
            return;
        }
        if (!PKG.equals(lp.packageName) && !PKG_PLUGINS.equals(lp.packageName)) {
            return;
        }
        // 第一行就留痕：日志里没有这一行 = 模块压根没被注入（作用域/启用状态问题），
        // 有这一行但 installed 0/11 = 类名或方法签名对不上。
        XposedBridge.log("[FCT] enter " + lp.packageName + " ver=" + VER
                + " proc=" + lp.processName);
        FctLog.log("enter " + lp.packageName + " proc=" + lp.processName);
        try {
            ClassLoader cl = lp.classLoader;
            sCl = cl;
            int ok = 0;
            ok += hookAppCtx() ? 1 : 0;
            ok += hookCtor(cl) ? 1 : 0;
            ok += hookScrim(cl) ? 1 : 0;
            ok += hookBlurProxy(cl) ? 1 : 0;
            ok += hookBlurRadius(cl) ? 1 : 0;
            ok += hookScrimView(cl) ? 1 : 0;
            ok += hookFallbackColor(cl) ? 1 : 0;
            ok += hookDimEffect(cl) ? 1 : 0;
            ok += hookDraw(cl) ? 1 : 0;
            ok += hookMix(cl) ? 1 : 0;
            ok += hookCustomRowView(cl) ? 1 : 0;
            ok += hookMetaBall(cl) ? 1 : 0;
            ok += hookMaterialColor(cl) ? 1 : 0;
            // 侧滑返回胶囊：整套从 BackStyleMod 6.5 移植（自带 Oplus / AOSP 两条路）
            BackStyleHook.install(lp);
            // 旧芯片专场：仅在 SystemUI 主进程按页关闭通知/控制中心的平台高斯模糊。
            if (PKG.equals(lp.packageName)) {
                com.panl.hook.plugin.tuner.legacy.LegacyBlurHook.install(cl);
                com.panl.hook.plugin.tuner.feature.FeatureRestore.hookSystemUi(cl);
                com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.install(cl);
                // 四指收拢/张开切换 Android 17 应用气泡模式（默认关闭，开关在「功能 → 手势」）。
                try {
                    com.panl.hook.plugin.tuner.feature.AppBubbleGestureHook.install(cl);
                } catch (Throwable t) {
                    XposedBridge.log("[FCT-BubbleGesture] install failed: " + t);
                }
                // 控制中心内嵌设备空间的手表磁贴：只在 SystemUI 进程中把桥接手表交给设备空间。
                try {
                    com.panl.hook.plugin.tuner.wearable.DeviceSpaceWatchBridge.installControlCentre(cl);
                } catch (Throwable t) {
                    XposedBridge.log("[FCT-WatchBridge] control-centre install failed: " + t);
                }
            }
            int ccFlag = -1;
            try {
                android.content.Context c0 = AppCtx.current();
                if (c0 != null) {
                    ccFlag = android.provider.Settings.Global.getInt(
                            c0.getContentResolver(), "fct_cc_enabled", 0);
                }
            } catch (Throwable ignore) {
            }
            XposedBridge.log("[FCT] v15 installed " + ok + "/13 + build8.3 cc=" + ccFlag);
            // 控制中心磁贴拖拽/缩放（从 Yamada 合并过来），挂在同一个 SystemUI 进程里
            XposedBridge.log("[FCT] cc begin build8.3");
            try {
                android.content.Context app = AppCtx.current();
                immo.controlcentre.ControlCentreModule.install(lp.classLoader, app);
                XposedBridge.log("[FCT] cc done");
            } catch (Throwable t) {
                XposedBridge.log("[FCT] cc failed: " + android.util.Log.getStackTraceString(t));
            }
        } catch (Throwable t) {
            XposedBridge.log("[FCT] fatal in handleLoadPackage");
            XposedBridge.log(t);
        }
    }

    /**
     * 在 system_server 进程里写一次 fct_hb_sys 心跳（秒级时间戳）。
     * 只用于 ScopeGate 判断本 boot 是否装载过 system_server 侧 Hook；后台守护线程 + 最多 30 秒重试
     * （60×500ms），putLong 返回 false 也继续在预算内重试；任何失败都静默、不阻塞启动。
     * 不改变下面 panorama/haptic 的无条件安装流程。
     */
    private static void writeSystemServerHeartbeat() {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    for (int i = 0; i < 60; i++) {
                        try {
                            android.content.Context c = systemServerContext();
                            if (c != null) {
                                boolean ok = android.provider.Settings.Global.putLong(
                                        c.getContentResolver(), ScopeGate.HB_SYS,
                                        System.currentTimeMillis() / 1000L);
                                if (ok) return;   // 返回 false：本轮不成功，sleep 后继续在预算内重试
                            }
                        } catch (Throwable ignored) {
                        }
                        try {
                            Thread.sleep(500L);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            }, "fct-hb-sys");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    /** system_server 里拿一个可写 Settings.Global 的 Context。 */
    private static android.content.Context systemServerContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object th = at.getMethod("currentActivityThread").invoke(null);
            if (th != null) {
                Object c = at.getMethod("getSystemContext").invoke(th);
                if (c instanceof android.content.Context) return (android.content.Context) c;
            }
        } catch (Throwable ignored) {
        }
        try {
            return AppCtx.current();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /* ------------------------- 反射工具 ------------------------- */

    private static Class<?> cls(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method method(Class<?> c, String name, Class<?>... types) {
        Class<?> k = c;
        while (k != null) {
            try {
                Method m = k.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
                k = k.getSuperclass();
            }
        }
        return null;
    }

    private static Object field(Object o, String name) {
        if (o == null) {
            return null;
        }
        Class<?> k = o.getClass();
        while (k != null) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                k = k.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Object call(Object o, String name) {
        if (o == null) {
            return null;
        }
        try {
            Method m = method(o.getClass(), name);
            return (m == null) ? null : m.invoke(o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void hook(Method m, XC_MethodHook cb) {
        if (m != null) {
            XposedBridge.hookMethod(m, cb);
        }
    }

    private static void dlog(String tag, String msg) {
        synchronized (LOGN) {
            Integer n = LOGN.get(tag);
            int v = (n == null) ? 0 : n;
            if (v >= 12) {
                return;
            }
            LOGN.put(tag, v + 1);
        }
        XposedBridge.log("[FCT] " + tag + " " + msg);
    }

    /* ------------------------- 1. Context ------------------------- */

    /** 最早拿 Context 的时机：Application.attach 在 SystemUI 初始化之前。 */
    /**
     * 点开胶囊后那张大卡片的底色来自 com.oplus.systemui.plugins 的渐变资源
     * （card_background_gradient_middle_color 默认 #ff000000），
     * 之前只缩放 scrim 的 alpha，改不到它，所以卡片看起来还是不透明。
     * 这里拦 Resources.getColor，把这三个渐变色的 alpha 也按透明度缩放。
     */
    private boolean hookPluginGradient() {
        try {
            Context ctx = Remote.context();
            if (ctx == null) {
                XposedBridge.log("[FCT] gradient: no ctx yet");
                return false;
            }
            Resources plugin = ctx.createPackageContext(
                    "com.oplus.systemui.plugins", 0).getResources();
            String[] capsuleNames = {
                    "capsule_background_color",
                    "capsule_stroke_default_color",
                    "capsule_moon_dark_color",
                    "capsule_moon_light_color",
                    "lockscreen_capsule_background_color_immersive",
            };
            String[] cardNames = {
                    "card_background_gradient_middle_color",
                    "card_background_gradient_top_color",
                    "card_background_gradient_bottom_color",
                    "card_background_gradient_middle_color_c3",
                    "card_background_gradient_top_color_c3",
                    "card_background_gradient_bottom_color_c3",
                    "card_background_blend_color",
                    "card_background_blend_color_old",
                    "card_background_mix_color",
                    "card_background_color_above_blur",
                    "card_background_color_no_blur",
                    "card_background_color_no_blur_C3",
                    "notification_card_low_gaussian_mixed_color_top_layer",
                    "notification_card_low_gaussian_mixed_color_bottom_layer",
            };
            // 同一个资源名在两个 APK 里的 id 不一样：绘制代码在 SystemUI.apk 里读的是它自己的 id，
            // 只解析插件那份表就会出现"改的是另一个资源"，颜色自然不生效。两边都收。
            Resources sys = ctx.getResources();
            final int[] capsuleIds = mergeIds(sys, plugin, capsuleNames);
            final int[] cardIds = mergeIds(sys, plugin, cardNames);
            StringBuilder sb = new StringBuilder();
            sb.append("capsule=").append(joinIds(capsuleIds));
            sb.append(" card=").append(joinIds(cardIds));
            XposedBridge.log("[FCT] gradient ids " + sb);

            XC_MethodHook cb = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.args.length == 0 || !(p.args[0] instanceof Integer)) {
                        return;
                    }
                    int id = (Integer) p.args[0];
                    boolean capsule = contains(capsuleIds, id);
                    boolean hit = capsule || contains(cardIds, id);
                    if (!hit) {
                        return;
                    }
                    Object out = p.getResult();
                    if (!(out instanceof Integer)) {
                        return;
                    }
                    Remote r = Remote.get();
                    if (!r.enabled) {
                        return;
                    }
                    int c = (Integer) out;
                    float f = capsule ? r.opacity : r.cardBg;
                    // 倍率 1.0 = 原厂：一个字节都别改，省得四舍五入出差一两个 alpha
                    if (f >= 0.999f) {
                        return;
                    }
                    int a = Math.round(android.graphics.Color.alpha(c) * f);
                    p.setResult((clampAlpha(a) << 24) | (c & 0xFFFFFF));
                    dlog("grad", (capsule ? "capsule" : "card") + " " + Integer.toHexString(id)
                            + " a=" + android.graphics.Color.alpha(c) + "->" + a + " f=" + f);
                }
            };
            int n = 0;
            for (Method m : Resources.class.getDeclaredMethods()) {
                if (!"getColor".equals(m.getName())) {
                    continue;
                }
                Class<?>[] t = m.getParameterTypes();
                if (t.length >= 1 && t[0] == int.class) {
                    XposedBridge.hookMethod(m, cb);
                    n++;
                }
            }

            // 有些控件拿的是 ColorStateList（XML/主题色走的是这条，不会经过 getColor）：
            // 胶囊颜色按透明度缩放、展开卡片底色按 cardBg 缩放，逐颜色保留各自的原始 alpha 比例。
            XC_MethodHook csl = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.args.length == 0 || !(p.args[0] instanceof Integer)) {
                        return;
                    }
                    int id = (Integer) p.args[0];
                    boolean isCapsule = contains(capsuleIds, id);
                    boolean isCard = !isCapsule && contains(cardIds, id);
                    if (!isCapsule && !isCard) {
                        return;
                    }
                    Object out = p.getResult();
                    if (!(out instanceof android.content.res.ColorStateList)) {
                        return;
                    }
                    Remote r = Remote.get();
                    if (!r.enabled) {
                        return;
                    }
                    float f = isCapsule ? r.opacity : r.cardBg;
                    if (f >= 0.999f) {
                        return;
                    }
                    p.setResult(scaleColorStateList((android.content.res.ColorStateList) out, f));
                    dlog("grad", (isCapsule ? "capsule" : "card") + "-csl " + Integer.toHexString(id)
                            + " f=" + f);
                }
            };
            for (Method m : Resources.class.getDeclaredMethods()) {
                if (!"getColorStateList".equals(m.getName())) {
                    continue;
                }
                Class<?>[] t = m.getParameterTypes();
                if (t.length >= 1 && t[0] == int.class) {
                    XposedBridge.hookMethod(m, csl);
                    n++;
                }
            }
            return n > 0;
        } catch (Throwable t) {
            XposedBridge.log("[FCT] plugin gradient: " + t);
            return false;
        }
    }

    /**
     * 同名资源在 SystemUI.apk 与插件 APK 里 id 不同，而且两边的表里经常同时存在同名颜色：
     * 绘制代码在 SystemUI 进程里可能读 SystemUI 自己的 id，也可能通过插件 Resources 读插件 id。
     * 这里把两边的 id 都收进来（之前只在 SystemUI 找不到时才用插件 id，会漏掉插件侧那一份，
     * 在 ColorOS 17.0.1 等资源表有差异的机型上表现为颜色/底色修改不生效）。
     */
    private static int[] mergeIds(Resources sys, Resources plugin, String[] names) {
        java.util.LinkedHashSet<Integer> out = new java.util.LinkedHashSet<>();
        for (String name : names) {
            int sid = (sys == null) ? 0 : sys.getIdentifier(name, "color", "com.android.systemui");
            if (sid != 0) out.add(sid);
            int pid = (plugin == null) ? 0 : plugin.getIdentifier(name, "color", "com.oplus.systemui.plugins");
            if (pid != 0) out.add(pid);
        }
        int[] ids = new int[out.size()];
        int i = 0;
        for (int v : out) ids[i++] = v;
        return ids;
    }

    /** 按倍率缩放 ColorStateList 里每个颜色的 alpha，保留各状态原有 alpha 比例。 */
    private static android.content.res.ColorStateList scaleColorStateList(
            android.content.res.ColorStateList src, float f) {
        try {
            // getColors/getStates/构造器在 SDK 桩里不可见，走反射；失败则退回 withAlpha
            int[] colors = null;
            int[][] states = null;
            try {
                colors = (int[]) android.content.res.ColorStateList.class
                        .getMethod("getColors").invoke(src);
                states = (int[][]) android.content.res.ColorStateList.class
                        .getMethod("getStates").invoke(src);
            } catch (Throwable ignored) {
            }
            if (colors == null || states == null) {
                return src.withAlpha(Math.round(255 * f));
            }
            int[] out = new int[colors.length];
            for (int i = 0; i < colors.length; i++) {
                int c = colors[i];
                int a = Math.round(android.graphics.Color.alpha(c) * f);
                out[i] = (clampAlpha(a) << 24) | (c & 0xFFFFFF);
            }
            java.lang.reflect.Constructor<android.content.res.ColorStateList> ctor =
                    android.content.res.ColorStateList.class.getConstructor(int[][].class, int[].class);
            return ctor.newInstance(states, out);
        } catch (Throwable t) {
            try {
                return src.withAlpha(Math.round(255 * f));
            } catch (Throwable ignored) {
                return src;
            }
        }
    }

    private static boolean contains(int[] ids, int id) {
        for (int v : ids) {
            if (v == id) return true;
        }
        return false;
    }

    private static String joinIds(int[] ids) {
        StringBuilder sb = new StringBuilder();
        for (int v : ids) {
            if (sb.length() > 0) sb.append(',');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    private boolean hookAppCtx() {
        try {
            Class<?> app = Class.forName("android.app.Application");
            Method m = method(app, "attach", Context.class);
            if (m == null) {
                XposedBridge.log("[FCT] no Application.attach");
                return false;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    Object c = (p.args.length > 0) ? p.args[0] : null;
                    if (c instanceof Context) {
                        Remote.attachContext((Context) c);
                        XposedBridge.log("[FCT] app ctx attached");
                        if (!sGradientHooked) {
                            sGradientHooked = hookPluginGradient();
                            XposedBridge.log("[FCT] gradient hooked=" + sGradientHooked);
                        }
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            XposedBridge.log("[FCT] app hook: " + t);
            return false;
        }
    }

    private boolean hookCtor(ClassLoader cl) {
        Class<?> h = cls(C_HELPER, cl);
        if (h == null) {
            XposedBridge.log("[FCT] no " + C_HELPER);
            return false;
        }
        try {
            Constructor<?> c = h.getDeclaredConstructor(Context.class);
            c.setAccessible(true);
            XposedBridge.hookMethod(c, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    Object ctx = field(p.thisObject, "context");
                    if (ctx instanceof Context) {
                        Remote.attachContext((Context) ctx);
                        dlog("ctx", "attached");
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            XposedBridge.log("[FCT] ctor: " + t);
            return false;
        }
    }

    /* ------------------------- 2. 压暗 ------------------------- */

    private boolean hookScrim(ClassLoader cl) {
        Class<?> h = cls(C_HELPER, cl);
        Method m = (h == null) ? null : method(h, "setScrimAlpha", float.class);
        if (m == null) {
            XposedBridge.log("[FCT] no setScrimAlpha");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r)) {
                    return;
                }
                p.args[0] = ((Float) p.args[0]) * r.opacity;
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r)) {
                    return;
                }
                try {
                    Object drawable = call(p.thisObject, "getBlurDrawable");
                    if (drawable == null) {
                        dlog("scrim", "no drawable");
                        return;
                    }
                    Object paint = field(p.thisObject, "scrimPaint");
                    Method ga = (paint == null) ? null : method(paint.getClass(), "getAlpha");
                    int alpha = (ga == null) ? 0 : (Integer) ga.invoke(paint);
                    if (r.color == 0) {
                        // 原厂色：只调 alpha，颜色交回系统
                        Method gm = method(drawable.getClass(), "getMetaColor", new Class<?>[0]);
                        if (gm == null) {
                            return;
                        }
                        int cur = 0;
                        Object v = gm.invoke(drawable);
                        if (v instanceof Integer) {
                            cur = (Integer) v;
                        }
                        Method sm0 = method(drawable.getClass(), "setMetaColor", int.class);
                        if (sm0 != null) {
                            sm0.invoke(drawable, (alpha << 24) | (cur & 0xFFFFFF));
                        }
                        dlog("scrim", "a=" + alpha + " stock rgb=" + Integer.toHexString(cur & 0xFFFFFF));
                        return;
                    }
                    int rgb = r.color & 0xFFFFFF;
                    Method sm = method(drawable.getClass(), "setMetaColor", int.class);
                    if (sm != null) {
                        sm.invoke(drawable, (alpha << 24) | rgb);
                    }
                    dlog("scrim", "a=" + alpha + " rgb=" + Integer.toHexString(rgb));
                } catch (Throwable t) {
                    dlog("scrim", "err " + t);
                }
            }
        });
        return true;
    }

    /* ------------------------- 3. 模糊半径 ------------------------- */

    private boolean hookBlurProxy(ClassLoader cl) {
        Class<?> h = cls(C_HELPER, cl);
        Method m = (h == null) ? null : method(h, "requireBlurProxyForView", View.class);
        if (m == null) {
            XposedBridge.log("[FCT] no requireBlurProxyForView");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Object proxy = p.getResult();
                Object cfg = call(proxy, "getBlurConfig");
                if (cfg != null) {
                    CAPSULE_CFG.put(cfg, Boolean.TRUE);
                    dlog("proxy", "cfg " + cfg.getClass().getSimpleName());
                }
            }
        });
        return true;
    }

    private boolean hookBlurRadius(ClassLoader cl) {
        Class<?> c = cls(C_BLUR_CFG, cl);
        Method m = (c == null) ? null : method(c, "getBlurRadius");
        if (m == null) {
            XposedBridge.log("[FCT] no getBlurRadius");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || r.blurScale == 1f) {
                    return;
                }
                if (!isTargetBlurCfg(p.thisObject)) {
                    return;
                }
                Object res = p.getResult();
                if (!(res instanceof Integer)) {
                    return;
                }
                int base = (Integer) res;
                int out = Math.max(0, Math.round(base * r.blurScale));
                p.setResult(out);
                dlog("blur", base + " -> " + out);
            }
        });
        return true;
    }

    /* ------------------------- 4. scrim drawable ------------------------- */

    private boolean hookScrimView(ClassLoader cl) {
        Class<?> c = cls(C_SCRIM, cl);
        Method m = (c == null) ? null : method(c, "setScrimAlpha", float.class);
        if (m == null) {
            XposedBridge.log("[FCT] no CapsuleScrimView.setScrimAlpha");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r)) {
                    return;
                }
                p.args[0] = ((Float) p.args[0]) * r.opacity;
                applyScrimTint(p.thisObject, r);
            }
        });
        return true;
    }

    private static void applyScrimTint(Object view, Remote r) {
        if (r.color == 0) {
            return;
        }
        try {
            Integer done = TINT_VER.get(view);
            if (done != null && done == r.version) {
                return;
            }
            Object d = field(view, "drawable");
            if (d instanceof Drawable) {
                Drawable dw = (Drawable) d;
                dw.mutate();
                dw.setTint(0xFF000000 | (r.color & 0xFFFFFF));
                dlog("tint", Integer.toHexString(r.color));
            }
            TINT_VER.put(view, r.version);
        } catch (Throwable ignored) {
        }
    }

    /* ------------- 4.5 无模糊兜底底色 + ColorMatrix 调暗（v2.05 新增） ------------- */

    /**
     * 关高斯模糊 / 超级省电 / 第三方主题时，drawCapsuleBg() 不走 blur drawable，
     * 而是直接 canvas.drawColor(getBackgroundColor())，底色是资源
     * capsule_background_color #FFD9DADB（沉浸态 #66808080）—— 这条路之前没被接管。
     */
    private boolean hookFallbackColor(ClassLoader cl) {
        Class<?> h = cls(C_HELPER, cl);
        Method m = (h == null) ? null : method(h, "getBackgroundColor");
        if (m == null) {
            XposedBridge.log("[FCT] no getBackgroundColor");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r)) {
                    return;
                }
                Object res = p.getResult();
                if (!(res instanceof Integer)) {
                    return;
                }
                int c = (Integer) res;
                int a = (c >>> 24) & 0xFF;
                int out = (clampAlpha(Math.round(a * r.opacity)) << 24) | (c & 0xFFFFFF);
                p.setResult(out);
                dlog("fallback", "a=" + a + " -> " + ((out >>> 24) & 0xFF));
            }
        });
        return true;
    }

    /**
     * 有模糊时 CapsuleItemView.setScrimAlpha 走的是 setDimEffect()：
     * 一个 ColorMatrix RenderEffect 整体压暗（CAPSULE_ITEM_FORCE_BACKGROUND base 40），
     * 完全不经过 scrimPaint。不接这条，透明度拉到 0 也会留一层固定暗度。
     */
    private boolean hookDimEffect(ClassLoader cl) {
        Class<?> c = cls(C_CAPSULE_ITEM, cl);
        Method m = (c == null) ? null : method(c, "setDimEffect", float.class);
        if (m == null) {
            XposedBridge.log("[FCT] no setDimEffect");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r)) {
                    return;
                }
                float v = (Float) p.args[0];
                p.args[0] = v * r.opacity;
                dlog("dim", v + " -> " + (v * r.opacity));
            }
        });
        return true;
    }

    private static int clampAlpha(int a) {
        return a < 0 ? 0 : (a > 255 ? 255 : a);
    }

    /* ------------------- 4.6 免重启热更新（按设置版本号重建混色） ------------------- */

    /**
     * 混色是 BlurConfig 创建时烘焙进去的，改完参数不重建的话要等系统界面重启才生效。
     * drawCapsuleBg 每次绘制都会走，在这里比对版本号做一次性重建。
     *
     * 注意：重建时不能用「当前配置」的颜色当原厂色 —— 那已经是上一次缩放过的结果，
     * 连续改两次会叠乘。所以第一次见到这个 config 时把原厂色存进 STOCK_MIX。
     */
    private boolean hookDraw(ClassLoader cl) {
        Class<?> h = cls(C_HELPER, cl);
        Method m = (h == null) ? null : method(h, "drawCapsuleBg", View.class, android.graphics.Canvas.class);
        if (m == null) {
            XposedBridge.log("[FCT] no drawCapsuleBg");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r)) {
                    return;
                }
                Integer done = APPLIED_VER.get(p.thisObject);
                if (done != null && done == r.version) {
                    return;
                }
                try {
                    Object proxy = field(p.thisObject, "viewBlurProxy");
                    Object cfg = call(proxy, "getBlurConfig");
                    if (cfg == null) {
                        return;
                    }
                    Object orig = call(cfg, "getPlatformMixConfig");
                    int[] stock = STOCK_MIX.get(cfg);
                    if (stock == null) {
                        stock = readColors(orig);
                        if (stock == null) {
                            return;
                        }
                        STOCK_MIX.put(cfg, stock);
                    }
                    Object mix = buildMix(sCl, r, orig, stock);
                    Method set = methodByArity(cfg.getClass(), "setPlatformMixConfig", 1);
                    if (set == null) {
                        return;
                    }
                    set.invoke(cfg, mix);
                    // 先记版本号再 apply：万一 apply 抛异常，也不会每帧重试
                    APPLIED_VER.put(p.thisObject, r.version);
                    call(proxy, "applyBlurConfig");
                    dlog("live", "apply ver=" + r.version + " op=" + r.opacity);
                } catch (Throwable t) {
                    dlog("live", "err " + t);
                }
            }
        });
        return true;
    }

    private static Method methodByArity(Class<?> c, String name, int n) {
        Class<?> k = c;
        while (k != null) {
            for (Method mm : k.getDeclaredMethods()) {
                if (mm.getName().equals(name) && mm.getParameterTypes().length == n) {
                    mm.setAccessible(true);
                    return mm;
                }
            }
            k = k.getSuperclass();
        }
        return null;
    }

    /* ------------------------- 5. 模糊混色 ------------------------- */

    private boolean hookMix(ClassLoader cl) {
        Class<?> mgr = cls(C_BLUR_MGR, cl);
        Class<?> ct = cls(C_CARD_TYPE, cl);
        Class<?> bm = cls(C_BLUR_MODE, cl);
        if (mgr == null || ct == null || bm == null) {
            XposedBridge.log("[FCT] mix classes missing mgr=" + (mgr == null)
                    + " ct=" + (ct == null) + " bm=" + (bm == null));
            return false;
        }
        Method m = method(mgr, "getMixConfig", ct, bm);
        if (m == null) {
            XposedBridge.log("[FCT] no getMixConfig");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r)) {
                    return;
                }
                Object type = (p.args.length > 0) ? p.args[0] : null;
                if (type == null) {
                    return;
                }
                String name = String.valueOf(type);
                if (!"CAPSULE".equals(name)) {
                    return;
                }
                if (r.color == 0 && r.opacity == 1f) {
                    return;
                }
                try {
                    p.setResult(buildMix(cl, r, p.getResult()));
                    dlog("mix", name + " rgb=" + Integer.toHexString(r.color & 0xFFFFFF)
                            + " op=" + r.opacity);
                } catch (Throwable t) {
                    dlog("mix", "err " + t);
                }
            }
        });
        return true;
    }

    /**
     * ColorOS 新的取色走 MaterialColorManager（胶囊底色不再只从资源表拿）。
     * 它返回非 0 时会直接盖过 capsule_background_color，所以这里也要按透明度缩放。
     */
    private boolean hookMaterialColor(ClassLoader cl) {
        Class<?> c = cls("com.oplus.systemui.notification.color.MaterialColorManager", cl);
        Method m = (c == null) ? null : method(c, "getCurrentCapsuleMaterialColor");
        if (m == null) {
            XposedBridge.log("[FCT] no getCurrentCapsuleMaterialColor");
            return false;
        }
        hook(m, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || r.opacity >= .999f) {
                    return;
                }
                Object out = p.getResult();
                if (!(out instanceof Integer)) {
                    return;
                }
                int c = (Integer) out;
                if (c == 0) {
                    return;
                }
                int a = Math.round(android.graphics.Color.alpha(c) * r.opacity);
                p.setResult((clampAlpha(a) << 24) | (c & 0xFFFFFF));
            }
        });
        return true;
    }

    /* ------------------------- 6. 自定义通知卡片（第三方流体云） ------------------------- */

    private boolean hookCustomRow(ClassLoader cl) {
        Class<?> c = cls(C_CUSTOM_ROW, cl);
        if (c == null) {
            XposedBridge.log("[FCT] no CustomRowHandler");
            return false;
        }
        Method upd = null;
        Method content = null;
        for (Method mm : c.getDeclaredMethods()) {
            if (mm.getName().equals("updateDrawableMetaColor")) {
                upd = mm;
            } else if (mm.getName().equals("getContentBgColor")) {
                content = mm;
            }
        }
        if (content != null) {
            content.setAccessible(true);
            hook(content, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    Remote r = Remote.get();
                    if (!r.enabled || isStock(r) || !r.matchNormalCard) {
                        return;
                    }
                    p.setResult("#00000000");
                    dlog("custom", "content cleared");
                }
            });
        }
        if (upd == null) {
            XposedBridge.log("[FCT] no updateDrawableMetaColor");
            return content != null;
        }
        upd.setAccessible(true);
        hook(upd, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r) || !r.matchNormalCard) {
                    return;
                }
                Object d = (p.args.length > 2) ? p.args[2] : null;
                if (d == null) {
                    return;
                }
                try {
                    Method sm = method(d.getClass(), "setMetaColor", int.class);
                    if (sm != null) {
                        sm.invoke(d, 0);
                        dlog("custom", "cleared");
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        return true;
    }

    private static String hex(int a, int rgb) {
        String s = Integer.toHexString(a);
        if (s.length() < 2) {
            s = "0" + s;
        }
        String c = Integer.toHexString(rgb);
        while (c.length() < 6) {
            c = "0" + c;
        }
        return (s + c).toUpperCase();
    }

    /**
     * 直接挂卡片视图的 setEntry，绕开系统「gradientBgColor 没变就跳过」的判断，
     * 每次绑定都重新上色，静态卡片也能立刻生效。
     */
    private boolean hookCustomRowView(ClassLoader cl) {
        Class<?> c = cls(C_CUSTOM_ROW_VIEW, cl);
        if (c == null) {
            XposedBridge.log("[FCT] no OplusCustomRow");
            return false;
        }
        Method setEntry = null;
        for (Method mm : c.getDeclaredMethods()) {
            if (mm.getName().equals("setEntry") && mm.getParameterTypes().length == 1) {
                setEntry = mm;
            }
        }
        if (setEntry == null) {
            XposedBridge.log("[FCT] no OplusCustomRow.setEntry");
            return false;
        }
        setEntry.setAccessible(true);
        hook(setEntry, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Remote r = Remote.get();
                if (!r.enabled || isStock(r) || !r.matchNormalCard) {
                    return;
                }
                try {
                    Object bg = field(p.thisObject, "mBackgroundNormal");
                    Object ext = call(bg, "getExt");
                    Object proxy = call(ext, "getViewBlurProxy");
                    Object drawable = callInt(proxy, "getBlurDrawable", 0);
                    Object meta = staticCall(cl, C_ROW_PROVIDER, "tryGetMetaBallBlurDrawable", drawable);
                    if (meta == null) {
                        return;
                    }
                    Method sm = method(meta.getClass(), "setMetaColor", int.class);
                    if (sm != null) {
                        sm.invoke(meta, 0);
                        dlog("row", "cleared");
                    }
                } catch (Throwable t) {
                    dlog("row", "err " + t);
                }
            }
        });
        return true;
    }

    private static Object callInt(Object o, String name, int arg) {
        if (o == null) {
            return null;
        }
        Class<?> k = o.getClass();
        while (k != null) {
            for (Method mm : k.getDeclaredMethods()) {
                Class<?>[] pt = mm.getParameterTypes();
                if (mm.getName().equals(name) && pt.length == 1 && pt[0] == int.class) {
                    try {
                        mm.setAccessible(true);
                        return mm.invoke(o, arg);
                    } catch (Throwable t) {
                        return null;
                    }
                }
            }
            k = k.getSuperclass();
        }
        return null;
    }

    private static Object staticCall(ClassLoader cl, String clsName, String name, Object arg) {
        Class<?> c = cls(clsName, cl);
        if (c == null) {
            return null;
        }
        for (Method mm : c.getDeclaredMethods()) {
            if (mm.getName().equals(name) && mm.getParameterTypes().length == 1) {
                try {
                    mm.setAccessible(true);
                    return mm.invoke(null, arg);
                } catch (Throwable t) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * 只拦「卡片背景处理器」这条链：调用栈里必须出现 NotificationBackgroundCustomRowHandler。
     * 刻意不认 OplusCustomRow —— 流体云胶囊本身也在用它，上一版就是被这个宽泛类名误伤的。
     */
    private boolean hookMetaBall(ClassLoader cl) {
        Class<?> c = cls("com.oplus.posteffect.drawable.MetaBallBlurDrawable", cl);
        if (c == null) {
            XposedBridge.log("[FCT] no MetaBallBlurDrawable");
            return false;
        }
        boolean ok = false;
        Method m1 = method(c, "setMetaColor", int.class);
        if (m1 != null) {
            hook(m1, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!fromCardHandler()) {
                        return;
                    }
                    p.args[0] = 0;
                    dlog("meta", "setMetaColor cleared");
                }
            });
            ok = true;
        }
        Method m2 = null;
        for (Method mm : c.getDeclaredMethods()) {
            if (mm.getName().equals("setGradientColors") && mm.getParameterTypes().length == 2) {
                m2 = mm;
            }
        }
        if (m2 != null) {
            m2.setAccessible(true);
            hook(m2, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!fromCardHandler()) {
                        return;
                    }
                    p.args[1] = new int[]{0};
                    dlog("meta", "setGradientColors cleared");
                }
            });
            ok = true;
        }
        return ok;
    }

    /**
     * 原厂状态：不染色 + 不透明度 100% + 展开卡片底色 100%，此时模块不该动任何东西。
     * 之前漏判了 cardBg：只调「展开卡片底色」时会被当成原厂状态，胶囊/卡片相关的
     * scrim、混色、实时重建等 hook 全部提前 return，表现就是滑杆不生效。
     */
    private static boolean isStock(Remote r) {
        return r.color == 0 && r.opacity >= 0.999f && r.cardBg >= 0.999f;
    }

    private static boolean fromCardHandler() {
        Remote r = Remote.get();
        if (!r.enabled || isStock(r) || !r.matchNormalCard) {
            return false;
        }
        StackTraceElement[] st = new Throwable().getStackTrace();
        int n = Math.min(st.length, 30);
        for (int i = 0; i < n; i++) {
            String cn = st[i].getClassName();
            if (cn.contains("apsule")) {
                return false;
            }
            if (cn.contains("NotificationBackgroundCustomRowHandler")) {
                return true;
            }
        }
        return false;
    }

    private static String customCaller() {
        StackTraceElement[] st = new Throwable().getStackTrace();
        int n = Math.min(st.length, 28);
        String caller = null;
        for (int i = 0; i < n; i++) {
            String cn = st[i].getClassName();
            if (cn.contains("apsule")) {
                return null;
            }
            if (cn.contains("customcard.OplusCustomRow")
                    || cn.contains("NotificationBackgroundCustomRowHandler")) {
                caller = cn;
            }
        }
        return caller;
    }

    private static boolean isTargetBlurCfg(Object cfg) {
        if (CAPSULE_CFG.containsKey(cfg)) {
            return true;
        }
        Object ct = field(cfg, "cardType");
        if (ct instanceof Integer) {
            int v = (Integer) ct;
            return v == 1 || v == 2;
        }
        return false;
    }

    private static Object buildMix(ClassLoader cl, Remote r, Object orig) throws Exception {
        return buildMix(cl, r, orig, readColors(orig));
    }

    private static Object buildMix(ClassLoader cl, Remote r, Object orig, int[] oc) throws Exception {
        int origTop = (oc == null) ? 0x59595959 : oc[0];
        int origBot = (oc == null) ? 0x404D4D4D : oc[1];

        // 原厂色时沿用系统自己的颜色，只把 alpha 按透明度缩放；选了颜色就换成那个色
        int stockTop = (origTop >>> 24) & 0xFF;
        int stockBot = (origBot >>> 24) & 0xFF;
        int aTop = Math.round(stockTop * r.opacity);
        int aBot = Math.round(stockBot * r.opacity);
        int rgb = (r.color == 0) ? (origTop & 0xFFFFFF) : (r.color & 0xFFFFFF);
        int top = (Math.min(255, Math.max(0, aTop)) << 24) | rgb;
        int bot = (Math.min(255, Math.max(0, aBot)) << 24) | rgb;

        int key = top * 31 + bot;
        if (sMixCache != null && sMixKey == key) {
            return sMixCache;
        }
        ensureMixCtors(cl);
        Object fg = sMixShaderCtor.newInstance(5, top, 3, bot);
        Object bg = sMixShaderCtor.newInstance(5, top, 3, bot);
        Object out;
        if (orig != null && orig.getClass().getName().contains("Multi")) {
            float mirror = 1f;
            Object mv = field(orig, "mirrorScale");
            if (mv instanceof Float) {
                mirror = (Float) mv;
            }
            boolean alpha = false;
            Object av = field(orig, "alphaWithBlurAmount");
            if (av instanceof Boolean) {
                alpha = (Boolean) av;
            }
            int ph = 0;
            Object pv = field(orig, "placeHolderColor");
            if (pv instanceof Integer) {
                ph = (Integer) pv;
            }
            out = sMixMultiCtor.newInstance(fg, bg, mirror, alpha, ph);
        } else {
            out = sMixSingleCtor.newInstance(fg);
        }
        sMixCache = out;
        sMixKey = key;
        return out;
    }

    private static int[] readColors(Object cfg) {
        if (cfg == null) {
            return null;
        }
        Object inner = field(cfg, "backgroundShaderParam");
        if (inner == null) {
            inner = field(cfg, "mixColor");
        }
        if (inner == null) {
            inner = field(cfg, "foregroundShaderParam");
        }
        if (inner == null) {
            return null;
        }
        Object t = field(inner, "topLayerColor");
        Object b = field(inner, "bottomLayerColor");
        if (t instanceof Integer && b instanceof Integer) {
            return new int[]{(Integer) t, (Integer) b};
        }
        return null;
    }

    /* ------------------------- 13. 侧滑返回箭头（来自 BackStyleMod） ------------------------- */

    /**
     * BackPanel 的 onDraw 里，背景高度固定成 64dp、两个圆角都取"短边的一半"，
     * 侧滑返回的那个大弧形就变成竖向小胶囊。宽度仍由系统的跟手动画控制。
     */
    private boolean hookBackPanel(ClassLoader cl) {
        try {
            Class<?> c = cls("com.android.systemui.navigationbar.gestural.BackPanel", cl);
            if (c == null) {
                XposedBridge.log("[FCT] no BackPanel");
                return false;
            }
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (!"onDraw".equals(m.getName())) {
                    continue;
                }
                hook(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        Remote r = Remote.get();
                        if (!r.enabled || !r.backCapsule) {
                            return;
                        }
                        try {
                            Object w = field(p.thisObject, "backgroundWidth");
                            Object h = field(p.thisObject, "backgroundHeight");
                            if (w == null || h == null) {
                                return;
                            }
                            float density = ((View) p.thisObject)
                                    .getResources().getDisplayMetrics().density;
                            float height = 64f * density;
                            setFloat(h, "pos", height);
                            float r2 = Math.min(getFloat(w, "pos"), height) / 2f;
                            if (r2 <= 0f) {
                                return;
                            }
                            setFloat(field(p.thisObject, "backgroundEdgeCornerRadius"), "pos", r2);
                            setFloat(field(p.thisObject, "backgroundFarCornerRadius"), "pos", r2);
                        } catch (Throwable t) {
                            dlog("back", "err " + t);
                        }
                    }
                });
                n++;
            }
            return n > 0;
        } catch (Throwable t) {
            XposedBridge.log("[FCT] back panel: " + t);
            return false;
        }
    }

    private static float getFloat(Object o, String name) {
        Object v = field(o, name);
        return (v instanceof Float) ? (Float) v : 0f;
    }

    private static void setFloat(Object o, String name, float v) {
        if (o == null) {
            return;
        }
        Class<?> k = o.getClass();
        while (k != null) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                f.setFloat(o, v);
                return;
            } catch (NoSuchFieldException e) {
                k = k.getSuperclass();
            } catch (Throwable t) {
                return;
            }
        }
    }

    private static void ensureMixCtors(ClassLoader cl) throws Exception {
        if (sMixShaderCtor != null) {
            return;
        }
        Class<?> sc = cls(C_MIX_SHADER, cl);
        if (sc == null) {
            throw new IllegalStateException("no MixColorWithShader");
        }
        sMixShaderCtor = sc.getDeclaredConstructor(int.class, int.class, int.class, int.class);
        sMixShaderCtor.setAccessible(true);

        Class<?> si = cls(C_MIX_SINGLE, cl);
        if (si == null) {
            throw new IllegalStateException("no BlurMixSingleWithShader");
        }
        sMixSingleCtor = si.getDeclaredConstructor(sc);
        sMixSingleCtor.setAccessible(true);

        Class<?> mu = cls(C_MIX_MULTI, cl);
        if (mu != null) {
            sMixMultiCtor = mu.getDeclaredConstructor(sc, sc, float.class, boolean.class, int.class);
            sMixMultiCtor.setAccessible(true);
        }
    }
}
