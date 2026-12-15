package com.panl.hook.plugin.tuner.haptic;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 振感增强（system_server 进程内）。
 *
 * 颜色系统把「场景强度」存成 0..2400 的整数，最后统一在：
 *   VibrationSettingsExtImpl.updateSettings()
 *     -> VibrationSettings.mCurrentVibrationIntensities(usage -> 强度)
 *   VibrationScaler.scale(effect, usage)
 *     -> VibrationScaler.getScaleFactor(usage, external)
 *        -> VibrationSettings.getCurrentIntensity(usage)   // 0..2400
 *        -> VibrationConfig.getVibrationScaleFactor(强度, levelFactor) -> 振幅倍率
 *
 * 我们在两处下钩：
 *   1) VibrationSettings.getCurrentIntensity(int) 的返回值换成我们按场景配置的强度
 *      —— 实现「触摸/通知/铃声」三段独立强度，不用改系统设置库；
 *   2) VibrationScaler.getScaleFactor(int, boolean) 返回值再乘一个全局增益
 *      —— 把按强度算出来的振幅倍率整体抬高（振幅本身封顶 1.0，封顶后不再增长）。
 *
 * 两个钩子都只在 system_server 里安装，见 MainHook 的 android/system 分支。
 */
public final class HapticHooks {

    private static final String TAG = "HapticHooks";
    private static final String CLS_SETTINGS = "com.android.server.vibrator.VibrationSettings";
    private static final String CLS_SCALER = "com.android.server.vibrator.VibrationScaler";
    private static final int MAX_INTENSITY = 2400;

    private HapticHooks() {
    }

    public static void install(ClassLoader cl) {
        int n = 0;
        n += hookCurrentIntensity(cl);
        n += hookScaleFactor(cl);
        XposedBridge.log(TAG + ": installed " + n + " hook(s)");
    }

    private static Class<?> findClass(ClassLoader cl, String name) {
        try {
            return XposedHelpers.findClass(name, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 场景强度：改 VibrationSettings.getCurrentIntensity(usage) 的返回值。 */
    private static int hookCurrentIntensity(ClassLoader cl) {
        try {
            Class<?> cls = findClass(cl, CLS_SETTINGS);
            if (cls == null) {
                XposedBridge.log(TAG + ": " + CLS_SETTINGS + " not found");
                return 0;
            }
            XposedHelpers.findAndHookMethod(cls, "getCurrentIntensity", int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!HapticPrefs.enabled()) {
                                    return;
                                }
                                int usage = (Integer) param.args[0];
                                int v = HapticPrefs.intensityFor(usage);
                                if (v >= 0) {
                                    param.setResult(Math.max(0, Math.min(MAX_INTENSITY, v)));
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook getCurrentIntensity failed — " + t);
            return 0;
        }
    }

    /** 全局增益：把振幅倍率再乘一个系数（100% 为原样，最高 200%）。 */
    private static int hookScaleFactor(ClassLoader cl) {
        try {
            Class<?> cls = findClass(cl, CLS_SCALER);
            if (cls == null) {
                XposedBridge.log(TAG + ": " + CLS_SCALER + " not found");
                return 0;
            }
            XposedHelpers.findAndHookMethod(cls, "getScaleFactor", int.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                float gain = HapticPrefs.gain();
                                if (gain == 1f) {
                                    return;
                                }
                                Object r = param.getResult();
                                if (r instanceof Float) {
                                    float f = (Float) r * gain;
                                    if (f > 4f) {
                                        f = 4f;   // 防止异常放大
                                    }
                                    param.setResult(f);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook getScaleFactor failed — " + t);
            return 0;
        }
    }
}
