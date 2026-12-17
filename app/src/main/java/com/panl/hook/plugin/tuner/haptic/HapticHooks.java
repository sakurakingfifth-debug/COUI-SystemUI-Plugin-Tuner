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
 * 我们只在 VibrationSettings.getCurrentIntensity(int) 一处下钩，把返回值换成
 * 按场景配置好的强度 —— 实现「触摸 / 通知 / 铃声」三段独立强度，不用改系统设置库。
 *
 * 钩子在 system_server 里安装，见 MainHook 的 android/system 分支。
 */
public final class HapticHooks {

    private static final String TAG = "HapticHooks";
    private static final String CLS_SETTINGS = "com.android.server.vibrator.VibrationSettings";
    private static final String CLS_PREBAKED = "android.os.vibrator.OplusPrebakedSegment";
    private static final int MAX_INTENSITY = 2400;
    private static int sLogDur;

    private HapticHooks() {
    }

    public static void install(ClassLoader cl) {
        int n = hookCurrentIntensity(cl);
        n += hookPrebakedDuration(cl);
        XposedBridge.log(TAG + ": installed " + n + " hook(s)");
    }

    /**
     * 触摸振动时长：把「触摸类 usage 的短促预置振动」的时长换成用户设置的值。
     *
     * PerformOplusPrebakedStep.play() 里：
     *   long dur = segment.getDuration();
     *   if (dur != 0) { linearMotorVibratorOn(...); handleVibratorOnResult(dur); }
     * 也就是说 duration 决定这一下振动持续多久（dur=0 时整段跳过、不震）。
     * 只覆盖原时长 > 0 且 <= 200ms 的段，长振动（长按/通知等）不受影响。
     */
    private static int hookPrebakedDuration(ClassLoader cl) {
        try {
            Class<?> cls = findClass(cl, CLS_PREBAKED);
            if (cls == null) {
                XposedBridge.log(TAG + ": " + CLS_PREBAKED + " not found");
                return 0;
            }
            XposedHelpers.findAndHookMethod(cls, "getDuration", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int ms = HapticPrefs.touchDurationMs();
                        if (ms < 0) {
                            return;
                        }
                        Object r = param.getResult();
                        if (!(r instanceof Long)) {
                            return;
                        }
                        long orig = (Long) r;
                        if (orig <= 0 || orig > 200) {
                            return;
                        }
                        int usage = (Integer) XposedHelpers.callMethod(param.thisObject, "getDefaultUsage");
                        if (!isTouchUsage(usage)) {
                            return;
                        }
                        if (sLogDur < 8) {
                            sLogDur++;
                            XposedBridge.log(TAG + ": touch duration usage=" + usage
                                    + " " + orig + "ms -> " + ms + "ms");
                        }
                        param.setResult((long) ms);
                    } catch (Throwable ignored) {
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook getDuration failed — " + t);
            return 0;
        }
    }

    private static boolean isTouchUsage(int usage) {
        switch (usage) {
            case 18:    // TOUCH
            case 50:    // MEDIA
            case 34:    // PHYSICAL_EMULATION
            case 66:    // HARDWARE_FEEDBACK
            case 82:    // IME
                return true;
            default:
                return false;
        }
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
}
