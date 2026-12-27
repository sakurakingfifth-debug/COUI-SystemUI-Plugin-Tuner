package com.revo.livephoto6s.hook;

import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 相册侧（com.coloros.gallery3d），功能入口：视频编辑 -> 导出为实况照片。
 *
 * 逆向结论：
 *   eeh.b() = (OliveSaveSpec.b() ? 6 : 3) * 1000        <-- 旧版硬上限
 *   相册17.40.4重构为 x7l：b() 返回硬上限，a()/c()/d()/e() 在上下限内做归一化，
 *   界面预览与导出任务都从 b() 取最终上限，因此替换 b() 仍是拉长时长的关键。
 *   OliveSaveSpec.b() = 旧版 fxb.c(...)，17.40.4 改为 moe.c(4, key, false)
 *   EditorActivity.onClick:
 *       maxSec = 旧版 fxb.d(...)，17.40.4 改为 moe.d("video_editor_olive_save_max_duration", 0)
 *       limit  = (maxSec * 1000 + 100) * 1000 ns         <-- 导出前校验，超限直接拦
 *
 * 只放开 eeh.b() 会被 EditorActivity 拦下，只放开 max_duration 又拖不到 6s，
 * 所以两处必须一起改。
 */
final class GalleryHooks {

    private static final String CLS_OLIVE_SPEC = "com.oplus.gallery.basebiz.olive.util.OliveSaveSpec";
    /** 混淆名会随相册版本变：17.40.4 起时长工具是 x7l，配置读取器是 moe。 */
    private static final String[] CLS_DURATION = {
            "com.oplus.aiunit.vision.x7l",
            "com.oplus.aiunit.vision.eeh", "com.oplus.aiunit.vision.bjk"};
    private static final String[] CLS_CONFIG = {
            "com.oplus.aiunit.vision.moe",
            "com.oplus.aiunit.vision.fxb", "com.oplus.aiunit.vision.r7e"};

    private static final ThreadLocal<Boolean> IN_PROBE = new ThreadLocal<Boolean>() {
        @Override
        protected Boolean initialValue() {
            return Boolean.FALSE;
        }
    };

    private static final AtomicBoolean PROBED = new AtomicBoolean(false);

    static void install(ClassLoader cl, String apkPath) {
        int ok = 0;
        if (hookDynamicFlag(cl)) ok++;
        if (hookMaxDurationMs(cl)) ok++;
        if (hookMaxDurationSec(cl)) ok++;
        if (hookFlagReader(cl)) ok++;
        GalleryDetailBlur.install(cl);
        // 安装发生在 Application 之前，那时读不到设置；等 attach 完再重读一次
        try {
            XposedHelpers.findAndHookMethod(android.app.Application.class, "attach",
                    android.content.Context.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam p) {
                            HookConfig.reload();
                        }
                    });
        } catch (Throwable t) {
            XLog.w("hook Application.attach failed: " + t);
        }
        XLog.i(ok == 0
                ? "gallery: NO hook installed"
                : "gallery: " + ok + " hook(s) installed, target=" + HookConfig.gallerySeconds() + "s");
    }

    /** G1：boolean OliveSaveSpec.b() —— 6s 总开关 */
    private static boolean hookDynamicFlag(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_OLIVE_SPEC, cl, "b", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!HookConfig.galleryEnabled()) return;
                    p.setResult(Boolean.TRUE);
                }
            });
            return true;
        } catch (Throwable t) {
            XLog.e("hook OliveSaveSpec.b failed", t);
            return false;
        }
    }

    /** G2：long eeh.b() —— 硬上限（3000 / 6000） */
    private static boolean hookMaxDurationMs(ClassLoader cl) {
        for (final String cls : CLS_DURATION) {
            try {
                XposedHelpers.findAndHookMethod(cls, cl, "b", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (IN_PROBE.get() || !HookConfig.galleryEnabled()) {
                            return;
                        }
                        if (PROBED.compareAndSet(false, true)) {
                            XLog.i("probe " + cls + ".b() original=" + probe(p)
                                    + " -> " + HookConfig.galleryTargetMs());
                        }
                        p.setResult(HookConfig.galleryTargetMs());
                    }
                });
                XLog.i("duration class = " + cls);
                return true;
            } catch (Throwable t) {
                XLog.w("duration class " + cls + " miss: " + t);
            }
        }
        XLog.e("hook maxDuration failed", new Throwable("no candidate class"));
        return false;
    }

    /** G3：int fxb.d(String key, int def) —— 文案 + 导出前校验 */
    private static boolean hookMaxDurationSec(ClassLoader cl) {
        for (final String cls : CLS_CONFIG) {
            try {
                XposedHelpers.findAndHookMethod(cls, cl, "d", String.class, int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam p) {
                                // 先判 key 再实时读开关：galleryEnabled() 现在是现场读
                                // Settings.Global，不该给无关配置项增加 binder 开销。
                                if (!HookConfig.GAL_MAX_SEC.equals(p.args[0])) return;
                                if (!HookConfig.galleryEnabled()) return;
                                p.setResult(HookConfig.gallerySeconds());
                            }
                        });
                XLog.i("config class = " + cls);
                return true;
            } catch (Throwable t) {
                XLog.w("config class " + cls + " miss: " + t);
            }
        }
        XLog.e("hook fxb.d failed", new Throwable("no candidate class"));
        return false;
    }

    /** G4：boolean fxb.c(int flag, String key, boolean def) —— OliveSaveSpec.b() 的底层兜底 */
    private static boolean hookFlagReader(ClassLoader cl) {
        for (final String cls : CLS_CONFIG) {
            try {
                XposedHelpers.findAndHookMethod(cls, cl, "c",
                        int.class, String.class, boolean.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam p) {
                                Object rawKey = p.args[1];
                                if (!(rawKey instanceof String)) return;
                                String key = (String) rawKey;
                                if (HookConfig.GAL_FLAG_DYNAMIC.equals(key)) {
                                    if (!HookConfig.galleryEnabled()) return;
                                    p.setResult(Boolean.TRUE);
                                    return;
                                }
                                if (!HookConfig.GAL_DETAIL_FLAG.equals(key)) return;
                                if (!HookConfig.galleryDetailCardEnabled()) return;
                                // 关闭新页内详情页，使用旧的圆角底部详情卡片。
                                p.setResult(Boolean.FALSE);
                            }
                        });
                return true;
            } catch (Throwable t) {
                XLog.w("flag reader " + cls + " miss: " + t);
            }
        }
        XLog.e("hook fxb.c failed", new Throwable("no candidate class"));
        return false;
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

    private GalleryHooks() {
    }
}
