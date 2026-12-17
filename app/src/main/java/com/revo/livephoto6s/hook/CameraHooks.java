package com.revo.livephoto6s.hook;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;

import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 相机侧（com.oplus.camera）。
 *
 * 逆向结论：3s/6s 由 ROM 侧相机特性配置下发，APK 内没有任何机型硬编码。
 *   dh.c2.<init> -> dh.x1.I3()/J3() -> CameraConfig.n()/m()/w()
 *     -> CameraConfig.y() -> OCS FeatureApi / CameraUnit vendor tag
 *
 * 所以只改 CameraConfig 的读取结果：w() 是收口，n()/m() 是直调入口，
 * 三个一起 Hook 才能既覆盖「请求时长」，也覆盖「停止录制定时器」。
 */
final class CameraHooks {

    private static final String CLS_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String CLS_SYSTEM_PROP = "android.os.SystemProperties";

    private static final ThreadLocal<Boolean> IN_PROBE = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static final AtomicBoolean PROBED = new AtomicBoolean(false);

    static void install(ClassLoader cl) {
        // PopHook 已经在安装期门控过一次；这里再兜一层，防止别处直接调用时绕过开关。
        // 安装期用宽松版：拿不到 Context 时先挂回调；每个回调走严格版 cameraEnabled()，
        // 读不到 1 一律直通原结果（见本文件各 before/after 钩子）。
        if (!HookConfig.cameraEnabledForInstall()) {
            XLog.i("camera hooks skipped: disabled by fct_pop_camera=0");
            return;
        }
        try {
            installImpl(cl);
        } catch (Throwable t) {
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            XLog.w("install failed: " + sw.toString());
        }
    }

    /**
     * 删掉以前留下的 POP 配置目录（pop_port），避免相机沿用旧配置把旧 POP 模式建出来。
     * 由 PopHook 在功能开关门外调用：与 fct_pop_camera 无关，关闭相机功能也照常清一次。
     */
    static void cleanupPopArtifacts() {
        try {
            android.content.Context ctx = com.panl.hook.plugin.tuner.AppCtx.current();
            if (ctx == null) {
                return;
            }
            java.io.File dir = new java.io.File(ctx.getFilesDir(), "pop_port");
            if (dir.exists()) {
                deleteTree(dir);
                XLog.i("pop artifacts cleaned: " + dir);
            }
        } catch (Throwable t) {
            XLog.w("cleanup pop artifacts failed: " + t);
        }
    }

    private static void deleteTree(java.io.File f) {
        if (f.isDirectory()) {
            java.io.File[] kids = f.listFiles();
            if (kids != null) {
                for (java.io.File k : kids) {
                    deleteTree(k);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static void installImpl(ClassLoader cl) {
        int ok = 0;
        // ① 实况时长上限：只改配置读取的返回值，机型无关
        if (hookW(cl)) ok++;
        if (hookN(cl)) ok++;
        if (hookM(cl)) ok++;
        if (hookProp(cl)) ok++;

        // ② 相机内的实况刻度条（点实况图标弹出时长面板）
        if (hookLivePhotoButton(cl)) ok++;
        hookPanelDismiss(cl);
        hookRestoreState(cl);
        hookActivity(cl);

        // 大师调色盘入口（MasterPaletteHook）是独立开关，不归 fct_pop_camera 管；
        // 由 PopHook 通过 installPalette() 单独安装，安装失败也不能影响这里的旧相机逻辑。
        // 旧 POP 实验的遗留清理改由 PopHook 在开关门外调用 cleanupPopArtifacts()。

        XLog.i(ok == 0
                ? "camera: NO hook installed"
                : "camera: " + ok + " hook(s) installed, target=" + HookConfig.targetMs() + "ms");
    }

    /**
     * 大师模式调色盘入口的 Hook（独立开关 fct_camera_palette_entry，默认关）。
     * 不放在 installImpl 里、不受 fct_pop_camera 影响；由 PopHook 相机分支始终调用一次。
     * MasterPaletteHook 自己在所有呈现/点击路径实时读开关，关闭时只挂钩不改相机行为。
     * 初始化失败只记日志：不能影响旧相机逻辑（调用方随后还会安装/已经安装了 CameraHooks）。
     */
    static void installPalette(ClassLoader cl) {
        try {
            MasterPaletteHook.install(cl);
        } catch (Throwable t) {
            XLog.w("master palette hook failed: " + t);
        }
    }

    /**
     * 复古相机（POP 相机）开关：CommonUtil.isSupportRetroCamera() 返回 false 时，
     * 模式轮里不会出现胶片/CCD/鱼眼这些模式，这里直接改成 true。
     */
    private static void diagAppend(String line) {
        try {
            java.io.FileWriter w = new java.io.FileWriter("/sdcard/pop_diag.txt", true);
            w.write(line + "\n");
            w.close();
        } catch (Throwable ignore) {
        }
    }

    /** 把 SDK 类的可见性写文件，绕过 logcat 抓不到的问题 */
    private static void diagSdk(ClassLoader cl) {
        StringBuilder sb = new StringBuilder();
        sb.append("loader=").append(cl).append('\n');
        for (String n : new String[]{
                "com.oplus.ocs.camera.ipusdk.IPULog",
                "com.oplus.ocs.camera.ipusdk.processunit.BaseProcessUnitSDK",
                "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsUtils"}) {
            try {
                Class<?> c = XposedHelpers.findClass(n, cl);
                sb.append("OK   ").append(n).append(" -> ")
                        .append(c.getClassLoader()).append('\n');
            } catch (Throwable t) {
                sb.append("FAIL ").append(n).append(" -> ").append(t).append('\n');
            }
        }
        try {
            java.io.File f = new java.io.File("/sdcard/pop_diag.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(sb.toString());
            w.close();
        } catch (Throwable ignore) {
        }
        XLog.i("diag: " + sb);
    }

    private static volatile boolean sSdkHooked = false;

    /**
     * IPU SDK 在 /product/framework/com.oplus.camera.unit.sdk.jar 里，
     * 由独立 ClassLoader 加载，用应用自己的 loader 钩不到。
     * 这里兜 ClassLoader.loadClass，等它第一次加载 ipusdk 类时再挂钩子。
     */
    private static void hookSdkClassLoader() {
        XC_MethodHook cb = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Object n = p.args != null && p.args.length > 0 ? p.args[0] : null;
                if (!(n instanceof String) || sSdkHooked) {
                    return;
                }
                String name = (String) n;
                if (!name.startsWith("com.oplus.ocs.camera.ipusdk")) {
                    return;
                }
                ClassLoader loader = p.thisObject instanceof ClassLoader
                        ? (ClassLoader) p.thisObject : null;
                sSdkHooked = true;
                XLog.i("ipusdk loader caught: " + loader + " via " + name);
                installSdkHooks(loader);
            }
        };
        try {
            XposedHelpers.findAndHookMethod(ClassLoader.class, "loadClass", String.class, cb);
            XposedHelpers.findAndHookMethod(ClassLoader.class, "loadClass", String.class, boolean.class, cb);
            XLog.i("ClassLoader watch armed");
        } catch (Throwable t) {
            XLog.w("hook ClassLoader skipped: " + t);
        }
    }

    /** 在 SDK 自己的 loader 上装：filter_open 强制 true + 调用栈诊断 */
    private static void installSdkHooks(ClassLoader loader) {
        try {
            Class<?> base = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.ipusdk.processunit.BaseProcessUnitSDK", loader);
            java.util.ArrayList<Class<?>> targets = new java.util.ArrayList<>();
            targets.add(base);
            for (Class<?> inner : base.getDeclaredClasses()) {
                targets.add(inner);
            }
            int n = 0;
            for (Class<?> target : targets) {
                for (java.lang.reflect.Method m : target.getDeclaredMethods()) {
                    if (!"setProcessParameter".equals(m.getName()) || m.getParameterTypes().length != 2) {
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                Object k = p.args[0];
                                Object name = XposedHelpers.callMethod(k, "getKeyName");
                                if (!"filter_open".equals(name)) {
                                    return;
                                }
                                if (readKnob("no_force_filter") == null) {
                                    p.args[1] = Boolean.TRUE;
                                }
                                if (readKnob("diag_log") != null) {
                                    StringBuilder sb = new StringBuilder("filter_open(" + p.args[1] + ") from:");
                                    StackTraceElement[] st = new Throwable().getStackTrace();
                                    for (int i = 1; i < st.length && i < 9; i++) {
                                        sb.append("\n  ").append(st[i].getClassName())
                                                .append('.').append(st[i].getMethodName());
                                    }
                                    XLog.i(sb.toString());
                                }
                            } catch (Throwable ignore) {
                            }
                        }
                    });
                    n++;
                }
            }
            XLog.i("sdk hooks installed: " + n);
        } catch (Throwable t) {
            XLog.w("installSdkHooks failed: " + t);
        }
    }

    /** 记住当前 Activity，用于把悬浮条的点击转发进相机窗口 */
    private static void hookActivity(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(android.app.Activity.class, "onPause",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (!HookConfig.cameraEnabled()) return;
                            PopOverlay.onActivityPaused();
                        }
                    });
            XposedHelpers.findAndHookMethod(android.app.Activity.class, "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (!HookConfig.cameraEnabled()) {
                                // 驻留进程里刚把开关关掉：收起我们自己残留的刻度条，再放行。
                                try {
                                    if (LivePhotoPanel.isVisible()) LivePhotoPanel.hide();
                                } catch (Throwable ignore) {
                                }
                                return;
                            }
                            if (p.thisObject instanceof android.app.Activity) {
                                PopOverlay.onActivityResumed((android.app.Activity) p.thisObject);
                            }
                        }
                    });
            XLog.i("activity hook armed");
        } catch (Throwable t) {
            XLog.w("hook Activity skipped: " + t);
        }
    }

    /** 点滤镜胶囊时把标签抓下来（View 是系统类，需要系统框架作用域） */
    private static void hookChipClick(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(android.view.View.class, "performClick",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (readKnob("chip_debug") == null) {
                                return;
                            }
                            try {
                                Object v = p.thisObject;
                                String cls = v.getClass().getName();
                                String text = null;
                                CharSequence desc = null;
                                try {
                                    text = (String) XposedHelpers.callMethod(v, "getText");
                                } catch (Throwable ignore) {
                                }
                                try {
                                    desc = ((android.view.View) v).getContentDescription();
                                } catch (Throwable ignore) {
                                }
                                diagAppend("click " + cls + " text=" + text + " desc=" + desc);
                            } catch (Throwable ignore) {
                            }
                        }
                    });
            diagAppend("chip click hook armed");
        } catch (Throwable t) {
            diagAppend("chip click hook FAILED: " + t);
        }
    }

    /** 在读取侧强制 filter_open=true（写入侧被内联时用这招） */
    private static void forceFilterOpenOnRead(ClassLoader cl) {
        try {
            Class<?> base = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.ipusdk.processunit.BaseProcessUnitSDK", cl);
            java.util.ArrayList<Class<?>> targets = new java.util.ArrayList<>();
            targets.add(base);
            for (Class<?> inner : base.getDeclaredClasses()) {
                targets.add(inner);
            }
            int n = 0;
            for (Class<?> target : targets) {
                for (java.lang.reflect.Method m : target.getDeclaredMethods()) {
                    if (!"getProcessValue".equals(m.getName()) || m.getParameterTypes().length != 1) {
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (readKnob("no_force_filter") != null) {
                                return;
                            }
                            try {
                                Object k = p.args[0];
                                Object name = XposedHelpers.callMethod(k, "getKeyName");
                                if ("filter_open".equals(name)) {
                                    p.setResult(Boolean.TRUE);
                                    if (sFilterReadLogged.compareAndSet(false, true)) {
                                        diagAppend("getProcessValue(filter_open) forced true");
                                    }
                                }
                            } catch (Throwable ignore) {
                            }
                        }
                    });
                    n++;
                }
            }
            diagAppend("forceFilterOpenOnRead hooked=" + n);
        } catch (Throwable t) {
            diagAppend("forceFilterOpenOnRead FAILED: " + t);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean sFilterReadLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 旋钮 diag_log：把 IPULog 里 filter_open 的调用栈打出来，定位真正写入的地方 */
    private static void hookIpuLogDiag(ClassLoader cl) {
        try {
            Class<?> log = XposedHelpers.findClass("com.oplus.ocs.camera.ipusdk.IPULog", cl);
            for (java.lang.reflect.Method m : log.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length != 2 || pt[0] != String.class || pt[1] != String.class) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (readKnob("diag_log") == null) {
                            return;
                        }
                        Object msg = p.args[1];
                        if (msg instanceof String && ((String) msg).contains("filter_open")) {
                            StringBuilder sb = new StringBuilder("filter_open caller: ");
                            StackTraceElement[] st = new Throwable().getStackTrace();
                            for (int i = 0; i < st.length && i < 10; i++) {
                                sb.append("\n    ").append(st[i].getClassName())
                                        .append('.').append(st[i].getMethodName())
                                        .append(':').append(st[i].getLineNumber());
                            }
                            XLog.i(sb.toString());
                        }
                    }
                });
            }
            XLog.i("IPULog diag armed");
        } catch (Throwable t) {
            XLog.w("hook IPULog skipped: " + t);
        }
    }

    /** 旋钮 force_filter：CameraRequestTag 一构造就把 mbFilterOpen 置 true（防克隆丢标志） */
    private static void forceTagFilterOpen(ClassLoader cl) {
        try {
            Class<?> tag = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.common.util.CameraRequestTag", cl);
            for (java.lang.reflect.Constructor<?> c : tag.getDeclaredConstructors()) {
                XposedBridge.hookMethod(c, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        if (readKnob("force_filter") == null) {
                            return;
                        }
                        try {
                            XposedHelpers.setBooleanField(p.thisObject, "mbFilterOpen", true);
                        } catch (Throwable ignore) {
                        }
                    }
                });
            }
            XLog.i("CameraRequestTag filter flag forced");
        } catch (Throwable t) {
            XLog.w("hook CameraRequestTag skipped: " + t);
        }
    }

    /** 旋钮 force_filter：APS meta 里 filter_open 一律写 1（最后一道闸） */
    private static void forceMetaFilterOpen(ClassLoader cl) {
        try {
            Class<?> meta = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ImageCategory$MetaItemInfo", cl);
            for (java.lang.reflect.Method m : meta.getDeclaredMethods()) {
                if (!"setParameter".equals(m.getName()) || m.getParameterTypes().length != 2) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (readKnob("force_filter") == null) {
                            return;
                        }
                        try {
                            Object k = p.args[0];
                            Object name = XposedHelpers.callMethod(k, "getName");
                            if ("filter_open".equals(name)) {
                                p.args[1] = Integer.valueOf(1);
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                });
                XLog.i("meta filter_open forced");
            }
        } catch (Throwable t) {
            XLog.w("hook MetaItemInfo skipped: " + t);
        }
    }

    /** 旋钮 force_filter：把 APS 滤镜处理单元的 filter_open 从 false 掀成 true，验证成片不带滤镜 */
    private static void forceFilterOpen(ClassLoader cl) {
        try {
            Class<?> base = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.ipusdk.processunit.BaseProcessUnitSDK", cl);
            java.util.ArrayList<Class<?>> targets = new java.util.ArrayList<>();
            targets.add(base);
            for (Class<?> inner : base.getDeclaredClasses()) {
                targets.add(inner);
            }
            int n = 0;
            for (Class<?> target : targets)
            for (java.lang.reflect.Method m : target.getDeclaredMethods()) {
                if (!"setProcessParameter".equals(m.getName()) || m.getParameterTypes().length != 2) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (readKnob("force_filter") == null) {
                            return;
                        }
                        try {
                            Object k = p.args[0];
                            Object name = XposedHelpers.callMethod(k, "getKeyName");
                            if ("filter_open".equals(name) && Boolean.FALSE.equals(p.args[1])) {
                                p.args[1] = Boolean.TRUE;
                                diagAppend("filter_open flipped true");
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                });
                n++;
            }
            XLog.i("force filter_open hook armed (" + n + ")");
            diagAppend("forceFilterOpen hooked=" + n);
        } catch (Throwable t) {
            XLog.w("hook setProcessParameter skipped: " + t);
            diagAppend("forceFilterOpen FAILED: " + t);
        }
    }

    /**
     * 出片不带滤镜的根因：IPU 滤镜单元读
     * com.oplus.feature.retro.camera.support / com.oplus.feature.soft.light.filter.support
     * 都是 false，导致 "polaroid_sdr.mslut,RETRO_FILTER_SOFT" 没被拆开，
     * 直接把 RETRO_FILTER_SOFT 当文件名去开 LUT → 失败 → 成片跳过滤镜。
     */
    private static void hookRetroVendorTag(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsUtils", cl);
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (!"getVendorTagConfig".equals(m.getName()) || m.getParameterTypes().length != 1
                        || m.getParameterTypes()[0] != String.class) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (readKnob("no_vendor_retro") != null) {
                            return;
                        }
                        Object a = p.args[0];
                        if ("com.oplus.feature.retro.camera.support".equals(a)
                                || "com.oplus.feature.soft.light.filter.support".equals(a)) {
                            p.setResult("true");
                        }
                    }
                });
                XLog.i("retro vendor tag forced true");
                break;
            }
            XLog.w("ApsUtils.getVendorTagConfig not found");
        } catch (Throwable t) {
            XLog.w("hook ApsUtils skipped: " + t);
        }
        // 直接兜 SDK 的配置判断（滤镜单元真正读的是这里）
        try {
            Class<?> cu = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.ipusdk.processunit.filter.list.CommonUtil", cl);
            for (java.lang.reflect.Method m : cu.getDeclaredMethods()) {
                if (!"getConfigBooleanValue".equals(m.getName())) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (readKnob("no_vendor_retro") != null) {
                            return;
                        }
                        Object a = p.args[0];
                        if ("com.oplus.feature.retro.camera.support".equals(a)
                                || "com.oplus.feature.soft.light.filter.support".equals(a)) {
                            p.setResult(Boolean.TRUE);
                        }
                    }
                });
            }
            XLog.i("filter CommonUtil config forced true");
        } catch (Throwable t) {
            XLog.w("hook filter CommonUtil skipped: " + t);
        }
    }

    private static boolean hookRetroCamera(ClassLoader cl) {
        boolean ok = false;
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.camera.common.utils.CommonUtil", cl,
                    "isSupportRetroCamera",
                    XC_MethodReplacement.returnConstant(Boolean.TRUE));
            XLog.i("retro camera force-enabled");
            ok = true;
        } catch (Throwable t) {
            XLog.w("hook isSupportRetroCamera skipped: " + t);
        }
        // 滤镜条（Inst 胶片/CCD/流光）依赖 isSupportRetroMode，本机默认 false
        for (String m : new String[]{"isSupportRetroMode", "isSupportRetroFilter", "isSupportRetroCameraFilter"}) {
            try {
                Class<?> c = XposedHelpers.findClass("com.oplus.camera.common.utils.CommonUtil", cl);
                java.lang.reflect.Method mm = null;
                for (java.lang.reflect.Method x : c.getDeclaredMethods()) {
                    if (x.getName().equals(m) && x.getParameterTypes().length == 0
                            && x.getReturnType() == boolean.class) {
                        mm = x;
                        break;
                    }
                }
                if (mm == null) {
                    XLog.w("no " + m + "() on CommonUtil");
                    continue;
                }
                XposedBridge.hookMethod(mm, XC_MethodReplacement.returnConstant(Boolean.TRUE));
                XLog.i(m + " -> true");
                ok = true;
            } catch (Throwable t) {
                XLog.w("hook " + m + " skipped: " + t);
            }
        }
        return ok;
    }

    /**
     * 相机的功能位查询：getSupportFunction(String)。
     * 凡是 key 里带 film / retro 的，一律放行并打日志，用来找出胶片模式的开关名。
     */
    private static final java.util.HashSet<String> sSeenKeys = new java.util.HashSet<>();

    /**
     * 相机的特性表来自 /odm/etc/camera/camera_unit_feature_config.protobuf，
     * Reno17Pro 里多一条 com.oplus.camera.feature.retro_camera（POP 模式），
     * 我们机型没有 → hasConfigFeature() 返回 false，UI 直接不显示。
     * 这里在配置适配层把它补回来。
     */
    private static void hookFeatureConfig(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.config.FeatureConfigureAdapter", cl,
                    "hasConfigFeature", String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object a0 = p.args != null && p.args.length > 0 ? p.args[0] : null;
                            if (!(a0 instanceof String)) {
                                return;
                            }
                            String k = (String) a0;
                            String lower = k.toLowerCase(java.util.Locale.ROOT);
                            boolean force = lower.contains("retro")
                                    || lower.contains("ai_composition")
                                    || lower.contains("ai.composition")
                                    || lower.contains("ai_hint")
                                    || lower.contains("ai.hint")
                                    || lower.contains("inspiration")
                                    || lower.contains("ai_scene_portrait_hint")
                                    || lower.contains("ai_scene_ultrawide_hint");
                            if (force) {
                                if (!Boolean.TRUE.equals(p.getResult())) {
                                    XLog.i("featureConfig " + k + " -> true");
                                }
                                p.setResult(Boolean.TRUE);
                            }
                        }
                    });
            XLog.i("hasConfigFeature hooked");
        } catch (Throwable t) {
            XLog.w("hook hasConfigFeature skipped: " + t);
        }

        // HAL 能力表：把 retro_camera_mode（POP）补进每路摄像头的支持列表。
        // 结构：Map<cameraId, ArrayList<String>>，例如 rear_main -> [photo_mode, video_mode, ...]
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.CameraUnitClient", cl,
                    "getAllSupportCameraMode", new XC_MethodHook() {
                        @Override
                        @SuppressWarnings("unchecked")
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object r = p.getResult();
                            if (!(r instanceof java.util.Map)) {
                                return;
                            }
                            java.util.Map<Object, Object> m = (java.util.Map<Object, Object>) r;
                            for (java.util.Map.Entry<Object, Object> e : m.entrySet()) {
                                Object key = e.getKey();
                                Object val = e.getValue();
                                if (!(key instanceof String) || !(val instanceof java.util.List)) {
                                    continue;
                                }
                                String cam = (String) key;
                                if (!RETRO_CAMERAS.contains(cam)) {
                                    continue;
                                }
                                java.util.List<Object> list = (java.util.List<Object>) val;
                                if (!list.contains(RETRO_MODE)) {
                                    list.add(RETRO_MODE);
                                    if (!sModePatched.contains(cam)) {
                                        sModePatched.add(cam);
                                        XLog.i("modeList " + cam + " += " + RETRO_MODE);
                                    }
                                }
                            }
                        }
                    });
            XLog.i("getAllSupportCameraMode patched");
        } catch (Throwable t) {
            XLog.w("hook getAllSupportCameraMode skipped: " + t);
        }
    }

    /**
     * 合并配置后，某些模式的 featureOperationMode 查不到 → 返回 null，
     * 上层 new HashMap<>(null) 直接 NPE（protobufParserThread 崩溃）。
     * 这里兜住：null 时给空 Map。
     */
    private static void hookFeatureOperationMode(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.info.CameraConfigHelper", cl,
                    "getFeatureOperationMode", new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            try {
                                return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                            } catch (Throwable t) {
                                // 配置里出现新模式、但 feature_operation_mode 尚未初始化时，
                                // 原实现 new HashMap(null) 会 NPE，这里兜成空表让解析继续
                                if (!sFomLogged) {
                                    sFomLogged = true;
                                    XLog.w("getFeatureOperationMode null-guard hit: " + t);
                                }
                                return new java.util.HashMap<String, Object>();
                            }
                        }
                    });
            XLog.i("getFeatureOperationMode null-guarded");
        } catch (Throwable t) {
            XLog.w("hook getFeatureOperationMode skipped: " + t);
        }
    }

    private static volatile boolean sFomLogged = false;

    /** 底栏是 RecyclerView，先把所有 setAdapter 的类名 + itemCount 打出来 */
    private static void probeRecyclerAdapters(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "androidx.recyclerview.widget.RecyclerView", cl, "setAdapter",
                    "androidx.recyclerview.widget.RecyclerView$Adapter", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object a = p.args != null && p.args.length > 0 ? p.args[0] : null;
                            if (a == null) {
                                return;
                            }
                            String cn = a.getClass().getName();
                            int n = -1;
                            try {
                                n = (Integer) XposedHelpers.callMethod(a, "getItemCount");
                            } catch (Throwable ignore) {
                            }
                            if (n > 0 && sAdapters.add(cn)) {
                                XLog.i("adapter " + cn + " itemCount=" + n);
                            }
                        }
                    });
            XLog.i("RecyclerView.setAdapter probed");
        } catch (Throwable t) {
            XLog.w("probe setAdapter skipped: " + t);
        }
    }

    private static final java.util.HashSet<String> sAdapters = new java.util.HashSet<>();

    private static volatile long sPopAt = 0L;
    private static volatile boolean sPopOn = false;

    private static boolean popEnabled() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sPopAt <= 800L) {
            return sPopOn;
        }
        sPopAt = now;
        sPopOn = popEnabledRaw();
        return sPopOn;
    }

    private static boolean popEnabledRaw() {
        try {
            // 直接用固定路径，避免启动早期 currentApplication() 还是 null 导致注入被跳过
            if (new java.io.File("/data/user/0/com.oplus.camera/files/pop_port/pop_enable").exists()) {
                return true;
            }
        } catch (Throwable ignore) {
        }
        try {
            android.content.Context ctx = com.panl.hook.plugin.tuner.AppCtx.current();
            if (ctx == null) {
                return false;
            }
            return new java.io.File(ctx.getFilesDir(), "pop_port/pop_enable").exists();
        } catch (Throwable t) {
            return false;
        }
    }

    /** mp.k(Context,int,int) 是模式项，打印第一次构造的调用栈 → 找到模式列表的构建者 */
    private static void probeModeItemCtor(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookConstructor("mp.k", cl,
                    android.content.Context.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (!sCtorLogged.compareAndSet(false, true)) {
                                return;
                            }
                            StringBuilder sb = new StringBuilder("modeItem ctor args=");
                            for (Object o : p.args) {
                                sb.append(o instanceof android.content.Context ? "ctx" : String.valueOf(o)).append(',');
                            }
                            StackTraceElement[] st = new Throwable().getStackTrace();
                            sb.append(" stack:");
                            for (int i = 1; i < Math.min(st.length, 9); i++) {
                                sb.append(" <").append(st[i].getClassName()).append('.')
                                        .append(st[i].getMethodName()).append('>');
                            }
                            XLog.i(sb.toString());
                        }
                    });
        } catch (Throwable t) {
            XLog.w("probe mp.k ctor skipped: " + t);
        }
    }

    /**
     * 模式面板的清单来自 mp.h.p("position_mode_panel") 返回的 List<fa.a>。
     * fa.a 的字段 f 是模式 ID（yp.i.g(42) == "retroCamera"），这里在返回前补一条。
     */
    private static void injectRetroMode(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("mp.h", cl, "p",
                    String.class, boolean.class, boolean.class, new XC_MethodHook() {
                        @Override
                        @SuppressWarnings("unchecked")
                        protected void afterHookedMethod(MethodHookParam p) {
                                if (!popEnabled()) {
                                return;
                            }
                            // 特性表没就位就别注入：宁可不显示 POP，也别让人点进一个卡死的模式
                            if (!featureTableReady() && !featureAssetPresent()) {
                                if (sNoFeatLogged.compareAndSet(false, true)) {
                                    XLog.w("POP mode not injected: feature table missing");
                                }
                                return;
                            }
                            Object k0 = p.args != null && p.args.length > 0 ? p.args[0] : null;
                            if (k0 instanceof String && sKeys.add((String) k0)) {
                                Object r0 = p.getResult();
                                XLog.i("modeKey " + k0 + " size="
                                        + (r0 instanceof java.util.List ? ((java.util.List<?>) r0).size() : -1));
                            }
                            boolean headline = "position_headline".equals(p.args[0]);
                            if (!headline && !"position_mode_panel".equals(p.args[0])) {
                                return;
                            }
                            Object r = p.getResult();
                            if (!(r instanceof java.util.ArrayList)) {
                                return;
                            }
                            java.util.ArrayList<Object> list = (java.util.ArrayList<Object>) r;
                            int maxPos = 0;
                            for (Object o : list) {
                                try {
                                    Object id = XposedHelpers.getObjectField(o, "f");
                                    Object pos = XposedHelpers.getObjectField(o, "e");
                                    if (id instanceof Integer && ((Integer) id) == RETRO_ID) {
                                        return; // 已经有了
                                    }
                                    if (pos instanceof Integer) {
                                        maxPos = Math.max(maxPos, (Integer) pos);
                                    }
                                } catch (Throwable ignore) {
                                }
                            }
                            try {
                                if (list.isEmpty()) {
                                    return;
                                }
                                Class<?> fa = list.get(0).getClass();   // 就是 fa.a，直接从实际元素上取
                                java.lang.reflect.Constructor<?> ctor = null;
                                for (java.lang.reflect.Constructor<?> c : fa.getDeclaredConstructors()) {
                                    Class<?>[] pt = c.getParameterTypes();
                                    if (pt.length == 6 && pt[0] == String.class && pt[1] == boolean.class
                                            && pt[2] == String.class && pt[3] == int.class
                                            && pt[4] == int.class && pt[5] == boolean.class) {
                                        ctor = c;
                                        break;
                                    }
                                }
                                if (ctor == null) {
                                    return;
                                }
                                ctor.setAccessible(true);
                                Object item = ctor.newInstance(
                                        "retroCamera", true, "position_mode_panel", maxPos + 1, RETRO_ID, false);
                                list.add(item);
                                if (sRetroLogged.add(k0)) {
                                    XLog.i("retroCamera(42) injected into " + k0 + ", size=" + list.size());
                                }
                            } catch (Throwable t) {
                                if (sRetroLogged.add("err" + p.args[0])) {
                                    XLog.w("inject retro failed (" + p.args[0] + "): " + t);
                                }
                            }
                        }
                    });
            XLog.i("retro mode injector armed");
        } catch (Throwable t) {
            XLog.w("hook mp.h.p skipped: " + t);
        }
    }

    private static final java.util.HashSet<String> sKeys = new java.util.HashSet<>();

    /**
     * 模式工厂 cm.i3.a 的 retroCamera 分支：
     *   if (CameraConfig.getConfigBooleanValue("com.oplus.feature.retro.camera.support"))
     *       new RetroCameraMode(...)
     * 条件不满足就直接 break，l3 为 null → 回落到其它模式（我们看到的"变录像"）。
     * 这里把这个开关打开。
     */
    private static void unlockRetroCameraMode(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.camera.configure.CameraConfig", cl,
                    "getConfigBooleanValue", String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (popEnabled() && RETRO_SUPPORT_KEY.equals(p.args[0])) {
                                if (!Boolean.TRUE.equals(p.getResult()) && sRetroSupportLogged.compareAndSet(false, true)) {
                                    XLog.i("retro support " + p.getResult() + " -> true");
                                }
                                p.setResult(Boolean.TRUE);
                            }
                        }
                    });
            XLog.i("retro support switch armed");
        } catch (Throwable t) {
            XLog.w("hook CameraConfig.getConfigBooleanValue skipped: " + t);
        }
    }

    /**
     * RetroCameraMode 只对 rear_sat 这一个 surface 覆盖成 "retro_camera_case"，
     * 而我们机型的 HAL（libocamera_feature.so → CustMvgOzTuning）没有这个 usecase 的
     * OZ 参数表：getCustMvgOzPhysicInfo 返回空 vector，随后 format2Configuration4Sensor
     * 解引用空指针 → camerahalserver SIGSEGV → 相机闪退。
     *
     * 这里把 rear_sat 的 usecase 改回普通照片的 "sat_photo_case"（与 PhotoMode 一致），
     * HAL 视角就是一次普通拍照会话；retro 的成像仍由应用侧 CombineLut 完成。
     */
    private static java.io.File stagedConfig() {
        return new java.io.File("/data/user/0/com.oplus.camera/files/pop_port/camera_unit_config");
    }

    /** 暂存的配置里是否已经有 retro_camera_case */
    private static boolean configHasRetroCase() {
        try {
            java.io.File f = stagedConfig();
            if (!f.exists()) {
                return false;
            }
            byte[] buf = new byte[(int) Math.min(f.length(), 200000)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(buf);
            in.close();
            return n > 0 && new String(buf, 0, n, "UTF-8").contains("retro_camera_case");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 首次运行时自动生成 pop_port/camera_unit_config：
     * 以本机 /odm 的配置为底，补一条 retro_camera_case（单摄 YUV 流）。
     * 多摄 SAT 的 capture_yuv 会让 POP 出片色度错位（竖条纹花屏），单摄流已验证正常。
     */
    /** 把 assets/reno_feature.pb 释放到 pop_port：滤镜条和出片正确都依赖这份特性表 */
    static void provisionFeatureTable() {
        try {
            java.io.File dir = new java.io.File("/data/user/0/com.oplus.camera/files/pop_port");
            java.io.File dst = new java.io.File(dir, "camera_unit_feature_config.protobuf");
            if (dst.exists() && dst.length() > 1000) {
                return;
            }
            java.io.InputStream in = null;
            java.util.zip.ZipFile zf = null;
            // 当前进程是相机，取不到模块的 assets，必须按包名拿到模块 APK 再解压
            android.content.Context ctx = com.panl.hook.plugin.tuner.AppCtx.current();
            String apkPath = null;
            if (ctx != null) {
                try {
                    apkPath = ctx.getPackageManager()
                            .getApplicationInfo("com.panl.camera.hook", 0).sourceDir;
                } catch (Throwable ignore) {
                }
            }
            if (apkPath == null) {
                java.io.File f = findSelfApk();
                if (f != null) {
                    apkPath = f.getAbsolutePath();
                }
            }
            if (apkPath != null) {
                try {
                    zf = new java.util.zip.ZipFile(apkPath);
                    java.util.zip.ZipEntry ze = zf.getEntry("assets/reno_feature.pb");
                    if (ze != null) {
                        in = zf.getInputStream(ze);
                    }
                } catch (Throwable t) {
                    XLog.w("open module apk failed: " + t);
                }
            }
            if (in == null) {
                XLog.w("feature table asset not found");
                return;
            }
            java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.close();
            in.close();
            if (zf != null) {
                try {
                    zf.close();
                } catch (Throwable ignore) {
                }
            }
            XLog.i("feature table provisioned -> " + dst + " (" + dst.length() + ")");
        } catch (Throwable t) {
            XLog.w("provision feature table failed: " + t);
        }
    }

    /** 在 /data/app 里找模块自己的 APK（不需要 Context） */
    private static java.io.File findSelfApk() {
        try {
            java.io.File base = new java.io.File("/data/app");
            java.io.File[] dirs = base.listFiles();
            if (dirs == null) {
                return null;
            }
            for (java.io.File d : dirs) {
                if (d == null || !d.isDirectory()) {
                    continue;
                }
                java.io.File[] subs = d.listFiles();
                if (subs == null) {
                    continue;
                }
                for (java.io.File sub : subs) {
                    if (sub != null && sub.getName().startsWith("com.panl.camera.hook")) {
                        java.io.File apk = new java.io.File(sub, "base.apk");
                        if (apk.exists()) {
                            return apk;
                        }
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    /** 把 assets/lut/*.bin 释放到 pop_port/lut（相机进程拿不到模块资源，走 zip 读） */
    static void provisionLuts() {
        try {
            java.io.File dir = new java.io.File("/data/user/0/com.oplus.camera/files/pop_port/lut");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            String apkPath = null;
            android.content.Context ctx = com.panl.hook.plugin.tuner.AppCtx.current();
            if (ctx != null) {
                try {
                    apkPath = ctx.getPackageManager()
                            .getApplicationInfo("com.panl.camera.hook", 0).sourceDir;
                } catch (Throwable ignore) {
                }
            }
            if (apkPath == null) {
                return;
            }
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apkPath);
            for (String name : new String[]{"pop_base.bin", "Polaroid_normal.bin",
                    "ccd_promist_neutral.bin", "glow_sdr_gen_0_1.bin", "fuji-nc.bin"}) {
                java.io.File dst = new java.io.File(dir, name);
                if (dst.exists() && dst.length() > 1000) {
                    continue;
                }
                java.util.zip.ZipEntry ze = zf.getEntry("assets/lut/" + name);
                if (ze == null) {
                    continue;
                }
                java.io.InputStream in = zf.getInputStream(ze);
                java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.close();
                in.close();
            }
            zf.close();
            XLog.i("luts provisioned -> " + dir);
        } catch (Throwable t) {
            XLog.w("provisionLuts failed: " + t);
        }
    }

    static void provisionConfig() {
        try {
            java.io.File staged = stagedConfig();
            if (configHasRetroCase()) {
                return;
            }
            java.io.File stock = new java.io.File("/odm/etc/camera/config/camera_unit_config");
            if (!stock.exists()) {
                XLog.w("provision: stock config missing");
                return;
            }
            byte[] buf = new byte[(int) stock.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(stock);
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n <= 0) break;
                off += n;
            }
            in.close();
            org.json.JSONObject o = new org.json.JSONObject(new String(buf, 0, off, "UTF-8"));
            org.json.JSONObject ui = o.optJSONObject("usecase_info");
            if (ui == null) {
                return;
            }
            org.json.JSONArray src = ui.optJSONArray("sat_photo_case");
            if (src == null) {
                return;
            }
            ui.put("retro_camera_case", new org.json.JSONArray(src.toString()));
            org.json.JSONObject mom = o.optJSONObject("mode_operation_mode");
            if (mom != null) {
                mom.put("retro_camera_mode", "8001");
            }
            // 注意：不要再往 mode_type_list / feature_operation_mode 里塞 retro——
            // 那会让应用同时开 3 颗 sensor，MTK HAL 的 SensorControlPolicy 会因为
            // 其中一颗没有 3A crop 直接 abort（Unavailable CropRegion ... 3ACrop nan）。
            java.io.FileOutputStream out = new java.io.FileOutputStream(staged);
            out.write(o.toString().getBytes("UTF-8"));
            out.close();
            XLog.i("provision: staged config with retro_camera_case -> " + staged);
        } catch (Throwable t) {
            XLog.w("provision failed: " + t);
        }
    }

    /** 读 pop_port 下的调试旋钮文件，返回去掉首尾空白后的首行；不存在返回 null */
    /**
     * 旋钮缓存：createRequestTag 这类每帧都会走的钩子里会读 force_filter / no_force_live，
     * 原来每次都是 exists() + open/read/close，120Hz 预览下就是每帧三次文件 IO，
     * 相机直接卡死。这里按 800ms 缓存一次，旋钮本来就是用户手动放的，延迟无感知。
     */
    private static volatile long sKnobAt = 0L;
    private static final java.util.HashMap<String, String> sKnobCache = new java.util.HashMap<>();

    static String readKnob(String name) {
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (sKnobCache) {
            if (now - sKnobAt > 800L) {
                sKnobCache.clear();
                sKnobAt = now;
            }
            if (sKnobCache.containsKey(name)) {
                return sKnobCache.get(name);
            }
        }
        String v = readKnobRaw(name);
        synchronized (sKnobCache) {
            sKnobCache.put(name, v);
        }
        return v;
    }

    private static String readKnobRaw(String name) {
        try {
            java.io.File f = new java.io.File("/data/user/0/com.oplus.camera/files/pop_port/" + name);
            if (!f.exists()) {
                return null;
            }
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            String line = r.readLine();
            r.close();
            if (line == null) {
                return null;
            }
            line = line.trim();
            return line.isEmpty() ? null : line;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void forceRetroUsecase(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.mode.RetroCameraMode", cl,
                    "getSurfaceUseCase", String.class, boolean.class, Float.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (!popEnabled()) {
                                return;
                            }
                            Object k = p.args != null && p.args.length > 0 ? p.args[0] : null;
                            if ("rear_sat".equals(k)) {
                                if (readKnob("keep_usecase") != null) {
                                    return; // 完全按 Reno 配置走（retro 不自带 usecase，等同照片）
                                }
                                String forced = readKnob("force_usecase");
                                if (forced == null) {
                                    // 默认走单摄 YUV 的 retro_camera_case（多摄 SAT 流会让应用侧色度错位）
                                    forced = "sat_photo_case";
                                }
                                p.setResult(forced);
                                if (sUsecaseLogged.compareAndSet(false, true)) {
                                    XLog.i("retro usecase: rear_sat -> sat_photo_none_yuv_case");
                                }
                            }
                        }
                    });
            XLog.i("retro usecase override armed");
            // 探针：记录照片模式下 rear_sat 真实用的 usecase 名
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.mode.PhotoMode", cl,
                    "getSurfaceUseCase", String.class, boolean.class, Float.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object k = p.args != null && p.args.length > 0 ? p.args[0] : null;
                            if ("rear_sat".equals(k)) {
                                String key = String.valueOf(p.getResult());
                                if (sPhotoUsecase.add(key)) {
                                    XLog.i("photo mode rear_sat usecase = " + key);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            XLog.w("hook RetroCameraMode.getSurfaceUseCase skipped: " + t);
        }
    }

    /** RetroCameraMode.onConfigure 末尾把 apsRequestTag.mModeName 改成 retro_camera_mode，这里改回 photo_mode */
    private static void forceRetroModeName(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.mode.RetroCameraMode", cl, "onConfigure",
                    XposedHelpers.findClass("com.oplus.ocs.camera.producer.device.CameraSessionEntity", cl),
                    XposedHelpers.findClass("com.oplus.ocs.camera.common.parameter.SdkCameraDeviceConfig", cl),
                    String.class,
                    XposedHelpers.findClass("com.oplus.ocs.camera.common.util.ApsRequestTag", cl),
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (!popEnabled()) {
                                return;
                            }
                            try {
                                Object tag = p.args[3];
                                Object cur = XposedHelpers.getObjectField(tag, "mModeName");
                                XposedHelpers.setObjectField(tag, "mModeName", "photo_mode");
                                if (sModeNameLogged.compareAndSet(false, true)) {
                                    XLog.i("retro aps modeName " + cur + " -> photo_mode");
                                }
                            } catch (Throwable t) {
                                if (sModeNameLogged.compareAndSet(false, true)) {
                                    XLog.w("set modeName failed: " + t);
                                }
                            }
                        }
                    });
            XLog.i("retro aps modeName override armed");
        } catch (Throwable t) {
            XLog.w("hook RetroCameraMode.onConfigure skipped: " + t);
        }
    }

    /** 旋钮 ratio_one：getSurfaceSizeRatio 一律返回 1.0（照片模式的 4:3 预览也是 1） */
    private static void forceRetroSizeRatio(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.mode.RetroCameraMode", cl,
                    "getSurfaceSizeRatio", int.class, int.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (!popEnabled()) {
                                return;
                            }
                            int w = (Integer) p.args[0];
                            int h = (Integer) p.args[1];
                            if (readKnob("ratio_one") != null) {
                                p.setResult(1.0d);
                            } else if (readKnob("ratio_wh") != null) {
                                p.setResult((double) (h != 0 ? w / h : 1));
                            } else {
                                return; // 保持原生 1.333/1.777/1.0
                            }
                            if (sRatioLogged.compareAndSet(false, true)) {
                                XLog.i("retro sizeRatio " + w + "x" + h + " overridden");
                            }
                        }
                    });
            XLog.i("retro sizeRatio knob armed");
        } catch (Throwable t) {
            XLog.w("hook RetroCameraMode.getSurfaceSizeRatio skipped: " + t);
        }
    }

    private static void forceRetroNoSensorSizes(ClassLoader cl) {
        try {
            final java.lang.reflect.Method photoImpl = XposedHelpers.findMethodExact(
                    "com.oplus.ocs.camera.producer.mode.PhotoMode", cl,
                    "getCaptureSizeArrayByCameraType", String.class, int.class);
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.mode.RetroCameraMode", cl,
                    "getCaptureSizeArrayByCameraType", String.class, int.class,
                    new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            // 和照片模式完全一致的尺寸选择（retro 原来的 1.3333 会挑到另一档尺寸）
                            try {
                                return photoImpl.invoke(p.thisObject, p.args);
                            } catch (Throwable t) {
                                return null;
                            }
                        }
                    });
            XLog.i("retro sensorSizes -> PhotoMode impl");
        } catch (Throwable t) {
            XLog.w("hook getCaptureSizeArrayByCameraType skipped: " + t);
        }
    }

    private static void clearRetroRequestFlags(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.mode.RetroCameraMode", cl, "createRequestTag",
                    String.class, Object.class, android.os.Handler.class, String.class,
                    XposedHelpers.findClass("com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder", cl),
                    XposedHelpers.findClass("com.oplus.ocs.camera.ProducerConsumerInterfaceContract$ConsumerInterface", cl),
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            if (!popEnabled() || p.getResult() == null) {
                                return;
                            }
                            sRetroTick = android.os.SystemClock.elapsedRealtime();
                            try {
                                XposedHelpers.setBooleanField(p.getResult(), "mbSensorSizesLocked", false);
                                XposedHelpers.setBooleanField(p.getResult(), "mbCropEnable", false);
                                XposedHelpers.setObjectField(p.getResult(), "mSensorSizes", null);
                                // 旋钮 force_filter：强制把拍摄端的滤镜开关打开
                                if (readKnob("force_filter") != null) {
                                    XposedHelpers.setBooleanField(p.getResult(), "mbFilterOpen", true);
                                }
                                // 旋钮 force_live：POP 下强制拍实况（拿视频给静态帧做调色参考）
                                if (readKnob("no_force_live") == null) {
                                    try {
                                        XposedHelpers.setBooleanField(p.getResult(), "mbIsLivePhotoOn", true);
                                    } catch (Throwable ignore) {
                                    }
                                }
                                if (sReqFlagLogged.compareAndSet(false, true)) {
                                    XLog.i("retro request flags cleared");
                                }
                            } catch (Throwable t) {
                                if (sReqFlagLogged.compareAndSet(false, true)) {
                                    XLog.w("clear request flags failed: " + t);
                                }
                            }
                        }
                    });
            XLog.i("retro request flags hook armed (knob-cache v2)");
        } catch (Throwable t) {
            XLog.w("hook RetroCameraMode.createRequestTag skipped: " + t);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean sReqFlagLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** gq.w = RetroCameraUIContainer：mc() 里对某个子 View 调 getParent()，POP 滤镜栏没建出来时为 null → 按快门 NPE */
    private static void guardRetroUiContainer(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("gq.w", cl, "mc",
                    new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            try {
                                return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                            } catch (Throwable t) {
                                if (popEnabled() && sRetroUiLogged.compareAndSet(false, true)) {
                                    XLog.w("RetroCameraUIContainer.mc guarded: " + t);
                                }
                                return 0;
                            }
                        }
                    });
            XLog.i("retro ui container guarded");
        } catch (Throwable t) {
            XLog.w("hook gq.w.mc skipped: " + t);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean sRetroUiLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static void probeRequestTag(ClassLoader cl) {
        String[] modes = {"com.oplus.ocs.camera.producer.mode.PhotoMode",
                          "com.oplus.ocs.camera.producer.mode.RetroCameraMode"};
        for (final String cls : modes) {
            try {
                Class<?> c = XposedHelpers.findClass(cls, cl);
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (!"createRequestTag".equals(m.getName())) {
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object tag = p.getResult();
                            if (tag == null) {
                                return;
                            }
                            try {
                                Object sizes = XposedHelpers.getObjectField(tag, "mSensorSizes");
                                int n = (sizes instanceof Object[]) ? ((Object[]) sizes).length : -1;
                                String line = (cls.endsWith("RetroCameraMode") ? "RETRO" : "PHOTO")
                                        + " tag: type=" + XposedHelpers.getObjectField(tag, "mCameraType")
                                        + " ratio=" + XposedHelpers.getIntField(tag, "mSizeRatioType")
                                        + " locked=" + XposedHelpers.getBooleanField(tag, "mbSensorSizesLocked")
                                        + " crop=" + XposedHelpers.getBooleanField(tag, "mbCropEnable")
                                        + " sizes=" + n;
                                if (sTagSig.add(line)) {
                                    XLog.i(line);
                                }
                                // 一次性 dump 整个 tag 的字段（找 POP 与照片的差异）
                                String dumpKey = cls.endsWith("RetroCameraMode") ? "RETRO-DUMP" : "PHOTO-DUMP";
                                if (sTagSig.add(dumpKey)) {
                                    StringBuilder db = new StringBuilder(dumpKey).append(": ");
                                    for (Class<?> k = tag.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                                        for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                                            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                                                continue;
                                            }
                                            Class<?> ft = f.getType();
                                            if (!ft.isPrimitive() && ft != String.class) {
                                                continue;
                                            }
                                            try {
                                                f.setAccessible(true);
                                                db.append(f.getName()).append('=').append(f.get(tag)).append(' ');
                                            } catch (Throwable ignore) {
                                            }
                                        }
                                    }
                                    XLog.i(db.toString());
                                }
                            } catch (Throwable t) {
                                XLog.w("probe tag failed: " + t);
                            }
                        }
                    });
                }
            } catch (Throwable t) {
                XLog.w("probe " + cls + " skipped: " + t);
            }
        }
        XLog.i("request tag probe armed");
    }

    private static final java.util.HashSet<String> sTagSig = new java.util.HashSet<>();

    /** PhotoMode / PortraitMode 等普通模式每次建请求都刷新 sOtherTick */
    private static void hookOtherModes(ClassLoader cl) {
        String[] modes = {
                "com.oplus.ocs.camera.producer.mode.PhotoMode",
                "com.oplus.ocs.camera.producer.mode.PortraitMode",
                "com.oplus.ocs.camera.producer.mode.VideoMode",
        };
        int hooked = 0;
        for (String name : modes) {
            try {
                Class<?> c = XposedHelpers.findClass(name, cl);
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (!"createRequestTag".equals(m.getName())) {
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            sOtherTick = android.os.SystemClock.elapsedRealtime();
                        }
                    });
                    hooked++;
                }
            } catch (Throwable ignore) {
            }
        }
        XLog.i("other mode ticks hooked=" + hooked);
    }

    private static void forceRetroGetModeName(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.oplus.ocs.camera.producer.mode.RetroCameraMode", cl, "getModeName",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            // 默认伪装成 photo_mode：MTK HAL 在 retro_camera_mode 下会因为
                            // SensorControlPolicy 的 3A crop NaN 直接 abort（相机闪退）
                            if (popEnabled() && readKnob("native_modename") == null) {
                                p.setResult("photo_mode");
                            }
                        }
                    });
            XLog.i("retro getModeName -> photo_mode (probe)");
        } catch (Throwable t) {
            XLog.w("hook RetroCameraMode.getModeName skipped: " + t);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean sModeNameLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.concurrent.atomic.AtomicBoolean sRatioLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.HashSet<String> sPhotoUsecase = new java.util.HashSet<>();

    private static final java.util.concurrent.atomic.AtomicBoolean sUsecaseLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Lut3dDataManager 里 retroCamera 分支：this.L.init(lmt, odt, c0, ...)，
     * c0 = /odm/etc/camera/basictone/setting_Retro（本机不存在）。
     * 这里把第三个参数换成相机私有目录下的暂存副本。
     */
    private static void redirectRetroLut(ClassLoader cl) {
        try {
            Class<?> helper = XposedHelpers.findClass("com.oplus.ocs.camera.CombineLutHelper", cl);
            for (java.lang.reflect.Method m : helper.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (!"init".equals(m.getName()) || pt.length < 3
                        || pt[0] != String.class || pt[1] != String.class || pt[2] != String.class) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!popEnabled()) {
                            return;
                        }
                        try {
                            // 只改 retro 那一次调用（原路径就是 /odm/.../setting_Retro），
                            // 否则照片/人像等模式也会被塞进 retro 的 ini → 全模式花屏
                            // 探针：把每次 init 的全部参数打出来，比较照片模式与 POP 的差异
                            StringBuilder sb = new StringBuilder();
                            for (Object a : p.args) {
                                sb.append(a instanceof String ? ("\"" + a + "\"") : String.valueOf(a)).append(" | ");
                            }
                            String sig = sb.toString();
                            if (sLutSig.add(sig)) {
                                XLog.i("lutInit: " + sig);
                            }
                            String orig = p.args[2] instanceof String ? (String) p.args[2] : "";
                            if (!orig.contains("setting_Retro")) {
                                return;
                            }
                            // 调试开关：pop_port/no_lut 存在时不重定向，让 CombineLut 读不到 ini
                            android.content.Context c0 = com.panl.hook.plugin.tuner.AppCtx.current();
                            if (c0 != null && new java.io.File(c0.getFilesDir(), "pop_port/no_lut").exists()) {
                                if (sNoLutLogged.compareAndSet(false, true)) {
                                    XLog.i("retro lut disabled by no_lut");
                                }
                                return;
                            }
                            // 本机没有 basictone/setting_Retro 这套 LUT（Reno 的 ini 与我们的 lmt/odt
                            // 不匹配，出片是绿/品红花屏），这里直接复用本机正常照片的 setting。
                            java.io.File retroIni = new java.io.File(
                                    "/data/user/0/com.oplus.camera/files/pop_port/setting_Retro");
                            boolean useRetroIni = readKnob("use_retro_ini") != null
                                    && new java.io.File(retroIni, "SimTool_Master.ini").exists();
                            p.args[2] = useRetroIni ? retroIni.getAbsolutePath()
                                    : "/odm/etc/camera/basictone/setting";
                            // emCamMode: retro=0 走的是老代码路径（条纹花屏），照片=2 走 V2 路径，
                            // 这里强制跟照片一致；palette 路径也按照片补上
                            if (p.args.length >= 6) {
                                p.args[4] = 2;
                                p.args[5] = "/odm/etc/camera/basictone/palette";
                                if (sLutLogged.compareAndSet(false, true)) {
                                    XLog.i("retro camMode 0 -> 2, palette restored");
                                }
                            }

                            if (sLutLogged.compareAndSet(false, true)) {
                                XLog.i("retro lut " + orig + " -> " + p.args[2]);
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                });
            }
            XLog.i("retro lut redirect armed");
        } catch (Throwable t) {
            XLog.w("hook CombineLutHelper.init skipped: " + t);
        }
    }

    private static final java.util.HashSet<String> sLutSig = new java.util.HashSet<>();

    private static final java.util.concurrent.atomic.AtomicBoolean sNoLutLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.concurrent.atomic.AtomicBoolean sLutLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** feature.zoom.ui.p1.run() 里调 zi.v.l(int)，POP 时目标为 null → NPE */
    private static void guardZoomRunnable(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("com.oplus.camera.feature.zoom.ui.p1", cl, "run",
                    new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam p) {
                            try {
                                return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
                            } catch (Throwable t) {
                                if (popEnabled() && sZoomLogged.compareAndSet(false, true)) {
                                    XLog.w("zoom runnable guarded: " + t);
                                }
                                return null;
                            }
                        }
                    });
            XLog.i("zoom runnable guarded");
        } catch (Throwable t) {
            XLog.w("hook zoom.ui.p1.run skipped: " + t);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean sZoomLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final String RETRO_SUPPORT_KEY = "com.oplus.feature.retro.camera.support";
    private static final java.util.concurrent.atomic.AtomicBoolean sRetroSupportLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final int RETRO_ID = 42;
    private static final java.util.HashSet<Object> sRetroLogged = new java.util.HashSet<>();

    private static final java.util.concurrent.atomic.AtomicBoolean sCtorLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 底栏 Adapter：打印 itemCount，并在第一次设置时把内部 List 里的字符串 dump 出来 */
    private static void probeModeAdapter(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "androidx.recyclerview.widget.RecyclerView", cl, "setAdapter",
                    "androidx.recyclerview.widget.RecyclerView$Adapter", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            Object a = p.args != null && p.args.length > 0 ? p.args[0] : null;
                            if (a == null) {
                                return;
                            }
                            String cn = a.getClass().getName();
                            int n = -1;
                            try {
                                n = (Integer) XposedHelpers.callMethod(a, "getItemCount");
                            } catch (Throwable ignore) {
                            }
                            if (n <= 0 || !sAdapters.add(cn)) {
                                return;
                            }
                            XLog.i("adapter " + cn + " itemCount=" + n + " fields=" + dumpAdapter(a));
                            dumpModeItems(a);
                        }
                    });
        } catch (Throwable t) {
            XLog.w("probe adapter skipped: " + t);
        }
    }

    /** 把 List<mp.k> 里每项的 id/name 打出来，用于建立 ID → 模式名 映射 */
    private static void dumpModeItems(Object a) {
        Class<?> c = a.getClass();
        while (c != null && c != Object.class) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(a);
                    if (!(v instanceof java.util.List)) {
                        continue;
                    }
                    java.util.List<?> list = (java.util.List<?>) v;
                    if (list.isEmpty() || list.get(0) == null
                            || !list.get(0).getClass().getName().startsWith("mp.")) {
                        continue;
                    }
                    StringBuilder sb = new StringBuilder("modeItems(" + list.size() + "):");
                    for (Object o : list) {
                        sb.append(' ').append(oneItem(o)).append(',');
                    }
                    XLog.i(sb.toString());
                    return;
                } catch (Throwable ignore) {
                }
            }
            c = c.getSuperclass();
        }
    }

    private static String oneItem(Object o) {
        StringBuilder sb = new StringBuilder();
        Class<?> c = o.getClass();
        while (c != null && c != Object.class) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v instanceof String || v instanceof Integer) {
                        if (sb.length() > 0) {
                            sb.append('/');
                        }
                        sb.append(f.getName()).append('=').append(v);
                    }
                } catch (Throwable ignore) {
                }
            }
            c = c.getSuperclass();
        }
        return sb.toString();
    }

    /** 浅层反射：把 adapter 里的 List/Map 中能读到的字符串拼出来 */
    private static String dumpAdapter(Object a) {
        StringBuilder sb = new StringBuilder();
        try {
            Class<?> c = a.getClass();
            while (c != null && c != Object.class && sb.length() < 900) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(a);
                        if (v instanceof java.util.List) {
                            sb.append('[').append(f.getName()).append('=');
                            int k = 0;
                            for (Object o : (java.util.List<?>) v) {
                                if (k++ >= 20) {
                                    break;
                                }
                                sb.append(o).append(' ');
                            }
                            sb.append("] ");
                        }
                    } catch (Throwable ignore) {
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignore) {
        }
        return sb.toString();
    }

    /**
     * 相机在应用进程里用 FileInputStream 读 /odm/etc/camera/config/camera_unit_config，
     * 所以可以在 Java 层把它重定向到相机自己的私有目录 —— 不需要 root、不需要挂载。
     * 只有存在 pop_enable 标记时才重定向，避免默认就把相机搞坏。
     */
    private static volatile java.io.File sPopDir = null;

    /** pop_port 目录只解析一次，避免在文件构造钩子里反复 getFilesDir().new File()。 */
    private static java.io.File popDir(android.content.Context ctx) {
        java.io.File d = sPopDir;
        if (d == null) {
            d = new java.io.File(ctx.getFilesDir(), "pop_port");
            sPopDir = d;
        }
        return d;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean sNoFeatLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicBoolean sHalfLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * 特性表是 POP 能不能真正跑起来的前提：它会打开 retro 的相机 unit。
     * 模块里没带 assets/reno_feature.pb、设备上也没有原 POP 模块时，provision 一定会失败，
     * 这时候再往模式栏塞 POP，只会让用户点进一个半套配置的模式（黑屏 + 极度卡顿）。
     */
    private static volatile int sAssetState = 0; // 0=未查 1=有 2=没有

    /** 模块包里是否带了特性表资源（带了就说明 provision 能成功，可以放心注入 POP）。 */
    private static boolean featureAssetPresent() {
        if (sAssetState != 0) {
            return sAssetState == 1;
        }
        boolean ok = false;
        try {
            String apk = null;
            android.content.Context ctx = com.panl.hook.plugin.tuner.AppCtx.current();
            if (ctx != null) {
                try {
                    apk = ctx.getPackageManager()
                            .getApplicationInfo("com.panl.camera.hook", 0).sourceDir;
                } catch (Throwable ignore) {
                }
            }
            if (apk == null) {
                java.io.File self = findSelfApk();
                if (self != null) {
                    apk = self.getAbsolutePath();
                }
            }
            if (apk != null) {
                java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apk);
                ok = zf.getEntry("assets/reno_feature.pb") != null;
                zf.close();
            }
        } catch (Throwable ignore) {
        }
        sAssetState = ok ? 1 : 2;
        return ok;
    }

    private static boolean featureTableReady() {
        try {
            java.io.File f = new java.io.File(
                    "/data/user/0/com.oplus.camera/files/pop_port/camera_unit_feature_config.protobuf");
            return f.exists() && f.length() > 1000L;
        } catch (Throwable t) {
            return false;
        }
    }

    private static volatile long sReadyAt = 0L;
    private static volatile boolean sReadyCfg = false;
    private static volatile boolean sReadyFeat = false;

    private static void hookConfigRedirect(ClassLoader cl) {
        final String[] seen = new String[1];
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                Object a0 = p.args != null && p.args.length > 0 ? p.args[0] : null;
                // 这是 FileInputStream 的构造钩子，相机进程里每一次开文件都会走这里。
                // 所以先用最便宜的方式判断，别一上来就 getAbsolutePath()（会分配字符串）。
                String raw = a0 instanceof java.io.File
                        ? ((java.io.File) a0).getPath() : (a0 instanceof String ? (String) a0 : null);
                if (raw == null) {
                    return;
                }
                boolean isFeature = raw.endsWith("/camera_unit_feature_config.protobuf");
                if (!isFeature && !raw.endsWith("/camera_unit_config")) {
                    return;
                }
                String path = raw;
                if (seen[0] == null) {
                    seen[0] = path;
                    XLog.i("config read: " + path);
                }
                try {
                    android.content.Context ctx = com.panl.hook.plugin.tuner.AppCtx.current();
                    if (ctx == null) {
                        return;
                    }
                    // 这里已经有真实 Context：先保证特性表已释放到 pop_port
                    if (sFeatureProvisioned.compareAndSet(false, true)) {
                        provisionFeatureTable();
                        provisionLuts();
                        if (readKnob("no_overlay") == null) {
                            PopOverlay.start(ctx);
                        }
                    }
                    java.io.File dir = popDir(ctx);
                    // 特性表和 unit_config 都必须替换，否则 POP 预览会黑屏/卡死。
                    // 「灵感推荐/灵感构图」缺失的问题改用特性开关 hook 补，不动这里的替换。
                    // 每次开文件都 stat 两次太贵（相机启动时会开成百上千个文件），改成 1s 缓存。
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - sReadyAt > 1000L) {
                        sReadyAt = now;
                        sReadyCfg = new java.io.File(dir, "pop_enable").exists()
                                && new java.io.File(dir, "camera_unit_config").exists();
                        sReadyFeat = new java.io.File(dir, "pop_enable").exists()
                                && new java.io.File(dir, "camera_unit_feature_config.protobuf").exists();
                    }
                    // 必须成对替换：只换 unit_config 不换 feature 表，相机会拿着两套不匹配的
                    // 配置反复重试，预览直接卡死。宁可都不换（POP 退化成普通照片），也不能半套。
                    if (!sReadyCfg || !sReadyFeat) {
                        if (sHalfLogged.compareAndSet(false, true)) {
                            XLog.w("pop config skipped: cfg=" + sReadyCfg + " feat=" + sReadyFeat);
                        }
                        return;
                    }
                    java.io.File staged = new java.io.File(dir,
                            isFeature ? "camera_unit_feature_config.protobuf" : "camera_unit_config");
                    if (a0 instanceof java.io.File) {
                        p.args[0] = staged;
                    } else {
                        p.args[0] = staged.getAbsolutePath();
                    }
                    if (isFeature && sFeatLogged.compareAndSet(false, true)) {
                        XLog.i("feature table redirected -> " + staged);
                    }
                    if (!isFeature && sCfgLogged.compareAndSet(false, true)) {
                        XLog.i("config redirected -> " + staged);
                    }
                } catch (Throwable ignore) {
                }
            }
        };
        try {
            XposedHelpers.findAndHookConstructor(java.io.FileInputStream.class, String.class, hook);
            XposedHelpers.findAndHookConstructor(java.io.FileInputStream.class, java.io.File.class, hook);
            XLog.i("config redirect armed");
        } catch (Throwable t) {
            XLog.w("hook FileInputStream skipped: " + t);
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean sFeatureProvisioned =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.concurrent.atomic.AtomicBoolean sFeatLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.concurrent.atomic.AtomicBoolean sCfgLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final String RETRO_MODE = "retro_camera_mode";

    /** 用「谁最近一次构造拍摄请求」来判断当前模式：POP vs 普通模式 */
    public static volatile long sRetroTick = 0;
    public static volatile long sOtherTick = 0;

    /** POP 模式下 RetroCameraMode 的请求会持续刷新 sRetroTick；3 秒内没有就认为不在 POP */
    public static boolean inRetroMode() {
        long now = android.os.SystemClock.elapsedRealtime();
        return sRetroTick > 0 && now - sRetroTick < 10000;
    }
    private static final java.util.HashSet<String> RETRO_CAMERAS = new java.util.HashSet<>(
            java.util.Arrays.asList("rear_main", "rear_wide", "rear_tele", "front_main", "rear_sat"));
    private static final java.util.HashSet<String> sModePatched = new java.util.HashSet<>();

    private static void hookFilmFunctions(ClassLoader cl) {
        String[] owners = {
                "hp.o0",                      // 接口 hp.a 的实现类，绝大多数查询走这里
                "com.oplus.camera.module.a"
        };
        for (String owner : owners) {
            try {
                XposedHelpers.findAndHookMethod(owner, cl, "getSupportFunction",
                        String.class, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam p) {
                                Object a0 = p.args != null && p.args.length > 0 ? p.args[0] : null;
                                if (!(a0 instanceof String)) {
                                    return;
                                }
                                String k = (String) a0;
                                String lower = k.toLowerCase(java.util.Locale.ROOT);
                                if (lower.contains("film") || lower.contains("retro")
                                        || lower.contains("ccd") || lower.contains("fisheye")) {
                                    XLog.i("func " + k + " was " + p.getResult() + " -> true");
                                    p.setResult(Boolean.TRUE);
                                } else if (sSeenKeys.add(k)) {
                                    // 只记第一次，避免刷屏；用来反查相机到底在问哪些能力位
                                    XLog.i("key " + k + "=" + p.getResult());
                                }
                            }
                        });
                XLog.i("getSupportFunction hooked on " + owner);
            } catch (Throwable t) {
                XLog.w("getSupportFunction hook skipped (" + owner + "): " + t);
            }
        }
    }

    /** C1：String w(String key, boolean) —— 所有配置读取的最终收口 */
    private static boolean hookW(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_CONFIG, cl, "w", String.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (IN_PROBE.get()) {
                                return;
                            }
                            String key = (String) p.args[0];
                            if (!HookConfig.isCameraMaxKey(key)) {
                                return;
                            }
                            // 运行时门控：驻留相机进程里关掉 fct_pop_camera 后立即放行原结果。
                            if (!HookConfig.cameraEnabled()) {
                                return;
                            }
                            if (PROBED.compareAndSet(false, true)) {
                                XLog.i("probe key=" + key + " original=" + probe(p)
                                        + " -> " + HookConfig.targetMs());
                            }
                            p.setResult(String.valueOf(HookConfig.targetMs()));
                        }
                    });
            return true;
        } catch (Throwable t) {
            XLog.e("hook CameraConfig.w failed", t);
            return false;
        }
    }

    /** C2：int n(String key) —— J3() 与录制停止定时器的常用入口 */
    private static boolean hookN(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_CONFIG, cl, "n", String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (IN_PROBE.get()) {
                                return;
                            }
                            if (HookConfig.isCameraMaxKey((String) p.args[0])
                                    && HookConfig.cameraEnabled()) {
                                p.setResult((int) HookConfig.targetMs());
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            XLog.e("hook CameraConfig.n failed", t);
            return false;
        }
    }

    /** C3：int m(int def, String key) —— highPixel / 6G 分支走这个重载 */
    private static boolean hookM(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_CONFIG, cl, "m", int.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (IN_PROBE.get()) {
                                return;
                            }
                            if (HookConfig.isCameraMaxKey((String) p.args[1])
                                    && HookConfig.cameraEnabled()) {
                                p.setResult((int) HookConfig.targetMs());
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            XLog.e("hook CameraConfig.m failed", t);
            return false;
        }
    }

    /**
     * C4：SystemProperties.getLong(persist.camera.livephoto.durationMax)
     *
     * 这条属性只影响 dh.x1.J3() 的请求时长/预录比例，不覆盖停止定时器，
     * 单独打开并不能让成片到 6s；留着是为了 CameraConfig Hook 失效时还有一层，
     * 同时让「属性诊断」这条路保持可用。
     */
    private static boolean hookProp(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_SYSTEM_PROP, cl, "getLong",
                    String.class, long.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (!HookConfig.CAM_PROP_MAX.equals(p.args[0])) {
                                return;
                            }
                            if (!HookConfig.cameraEnabled()) {
                                return;
                            }
                            p.setResult(HookConfig.targetMs());
                        }
                    });
            return true;
        } catch (Throwable t) {
            XLog.w("hook SystemProperties.getLong skipped: " + t);
            return false;
        }
    }

    /* ==================== 实况图标的交互改造 ==================== */

    /** com.oplus.camera:id/live_photo，运行时解析，避免写死资源 id */
    private static int sLivePhotoId = -1;

    /** 相机原本的点击回调（开 / 关实况），长按时仍然用它 */
    private static volatile View.OnClickListener sOriginalClick;

    private static boolean isLivePhotoView(View v) {
        if (sLivePhotoId == -1) {
            try {
                sLivePhotoId = v.getContext().getResources()
                        .getIdentifier("live_photo", "id", HookConfig.PKG_CAMERA);
                XLog.i("live_photo id=" + sLivePhotoId);
            } catch (Throwable t) {
                sLivePhotoId = 0;
            }
        }
        return sLivePhotoId > 0 && v.getId() == sLivePhotoId;
    }

    /** 把系统相机原有的 onClickListener 换成我们的：点一下开面板，长按才走原逻辑 */
    private static boolean hookLivePhotoButton(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(View.class, "setOnClickListener",
                    View.OnClickListener.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                View v = (View) p.thisObject;
                                if (!isLivePhotoView(v)) {
                                    return;
                                }
                                // 运行时门控：关掉后不再接管实况按钮的点击监听，原厂监听保留。
                                if (!HookConfig.cameraEnabled()) {
                                    return;
                                }
                                View.OnClickListener orig = (View.OnClickListener) p.args[0];
                                if (orig == null || orig instanceof PanelClickListener) {
                                    return;
                                }
                                sOriginalClick = orig;
                                p.args[0] = new PanelClickListener();
                                // 长按 = 原来的开关实况
                                v.setLongClickable(true);
                                v.setOnLongClickListener(x -> {
                                    View.OnClickListener o = sOriginalClick;
                                    if (o != null) {
                                        o.onClick(x);
                                    }
                                    return true;
                                });
                                XLog.i("live_photo click replaced");
                            } catch (Throwable t) {
                                XLog.e("replace live_photo click failed", t);
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            XLog.e("hook View.setOnClickListener failed", t);
            return false;
        }
    }

    /** 兜底：万一相机没用 setOnClickListener，就从 performClick 上截 */
    private static void hookPanelDismiss(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("android.app.Activity", cl, "onBackPressed",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (LivePhotoPanel.isVisible()) {
                                LivePhotoPanel.hide();
                                p.setResult(null);
                            }
                        }
                    });
        } catch (Throwable t) {
            XLog.w("hook onBackPressed skipped: " + t);
        }
        // onPause 不再收起面板：相机会因为自动对焦/重组频繁 pause，导致刻度条"自己消失"
        try {
            XposedHelpers.findAndHookMethod(View.class, "performClick", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (sOriginalClick != null) {
                        return;   // 已经由 listener 接管，避免重复触发
                    }
                    try {
                        View v = (View) p.thisObject;
                        if (!isLivePhotoView(v)) {
                            return;
                        }
                        if (!HookConfig.cameraEnabled()) {
                            return;
                        }
                        if (LivePhotoPanel.toggle(v)) {
                            p.setResult(Boolean.TRUE);
                        }
                    } catch (Throwable t) {
                        XLog.e("performClick intercept failed", t);
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w("hook View.performClick skipped: " + t);
        }
    }

    /** 相机进程里没有模块的 prefs，滑杆结果存在相机自己的 prefs；进相机时读回来 */
    private static boolean sStateRestored;

    private static void hookRestoreState(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onCreate", Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            if (sStateRestored) {
                                return;
                            }
                            try {
                                Activity a = (Activity) p.thisObject;
                                if (a == null || !HookConfig.PKG_CAMERA.equals(a.getPackageName())) {
                                    return;
                                }
                                // 运行时门控：关闭状态下不恢复滑杆时长、不写相机状态。
                                if (!HookConfig.cameraEnabled()) {
                                    return;
                                }
                                sStateRestored = true;
                                SharedPreferences sp = a.getSharedPreferences(
                                        LivePhotoPanel.STATE_PREFS, Context.MODE_PRIVATE);
                                long rev = sp.getLong(LivePhotoPanel.STATE_REV, -1L);
                                int ms = sp.getInt(LivePhotoPanel.STATE_MS, -1);
                                if (rev == HookConfig.configRev()
                                        && ms >= HookConfig.MIN_MS && ms <= HookConfig.MAX_MS) {
                                    HookConfig.setRuntimeMs(ms);
                                    XLog.i("restored " + ms + "ms from camera state");
                                } else {
                                    XLog.i("config rev " + rev + " -> " + HookConfig.configRev()
                                            + ", adopt module value " + HookConfig.targetMs() + "ms");
                                    sp.edit()
                                            .putLong(LivePhotoPanel.STATE_REV, HookConfig.configRev())
                                            .putInt(LivePhotoPanel.STATE_MS, (int) HookConfig.targetMs())
                                            .apply();
                                }
                            } catch (Throwable t) {
                                XLog.e("restore state failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XLog.w("hook Activity.onCreate skipped: " + t);
        }
    }

    private static final class PanelClickListener implements View.OnClickListener {
        @Override
        public void onClick(View v) {
            try {
                // 运行时门控：驻留进程里关掉开关后，已接管的监听退回原厂监听，
                // 让相机自己处理实况开关（不再弹刻度条）。
                if (!HookConfig.cameraEnabled()) {
                    View.OnClickListener o = sOriginalClick;
                    if (o != null) {
                        o.onClick(v);
                    }
                    return;
                }
                // 实况关着的时候不呼出刻度条：这一下交给原逻辑，只负责把实况打开
                if (LivePhotoPanel.isVisible() == false && isLiveOff(v)) {
                    if (sOriginalClick != null) {
                        sOriginalClick.onClick(v);
                    }
                    return;
                }
                if (!LivePhotoPanel.toggle(v)) {
                    View.OnClickListener o = sOriginalClick;
                    if (o != null) {
                        o.onClick(v);
                    }
                }
            } catch (Throwable t) {
                XLog.e("panel click failed", t);
            }
        }
    }

    /** 从无障碍描述判断实况是否处于关闭态（相机给的是「实况照片已开启/已关闭」） */
    private static boolean isLiveOff(View v) {
        try {
            CharSequence cd = v.getContentDescription();
            if (cd == null) {
                return false;
            }
            String s = cd.toString();
            String lower = s.toLowerCase(java.util.Locale.ROOT);
            return s.contains("关闭") || lower.contains("off") || lower.contains("disabled");
        } catch (Throwable t) {
            return false;
        }
    }

    private static Object probe(XC_MethodHook.MethodHookParam p) {
        IN_PROBE.set(Boolean.TRUE);
        try {
            return XposedBridge.invokeOriginalMethod(p.method, p.thisObject, p.args);
        } catch (Throwable t) {
            return "probe-failed:" + t.getClass().getSimpleName();
        } finally {
            IN_PROBE.set(Boolean.FALSE);
        }
    }

    private CameraHooks() {
    }
}
