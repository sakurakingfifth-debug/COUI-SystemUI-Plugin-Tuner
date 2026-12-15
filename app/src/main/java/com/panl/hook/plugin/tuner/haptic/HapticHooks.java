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
    private static final String CLS_HAL_WRAPPER = "com.android.server.vibrator.OplusVibratorHalWrapper";
    private static final String CLS_CONDUCTOR_EXT =
            "com.android.server.vibrator.VibrationStepConductorExtImpl";
    private static final String CLS_PREBAKED = "android.os.vibrator.OplusPrebakedSegment";
    private static final int MAX_INTENSITY = 2400;
    private static volatile boolean sLoggedVmax;
    private static volatile boolean sLoggedRatio;
    private static volatile boolean sLoggedIntensity;
    private static volatile boolean sLoggedWave;

    private HapticHooks() {
    }

    public static void install(ClassLoader cl) {
        int n = 0;
        n += hookCurrentIntensity(cl);
        n += hookScaleFactor(cl);
        n += hookVmax(cl);
        n += hookAmplitudeRatio(cl);
        n += hookWaveformId(cl);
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
                                if (!sLoggedIntensity) {
                                    sLoggedIntensity = true;
                                    XposedBridge.log(TAG + ": intensity usage=" + usage
                                            + " -> " + HapticPrefs.intensityFor(usage));
                                }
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

    /**
     * 方案 C（实验）：把下发给马达 HAL 的 vmax 整体放大。
     *
     * 振幅在 VibrationEffect.scale 里被 constrain 到 1.0（255），增益超过 100% 也顶不上去，
     * 真正能突破上限的是 HAL 的 setVmax 参数 —— 预置效果的 changeAmplitude 会按
     *   amplitude * 2400 -> linearMotorVibratorSetVmax(int)
     * 下发。所有路径（预置效果 / Settings 强度 / 键盘）最终都汇到
     * OplusVibratorHalWrapper.linearMotorVibratorSetVmax(int)，这里统一乘一个倍率。
     * 是否接受超过 2400 由 HAL/驱动决定，无效或者被 clamp 时不会报错，只是没效果。
     */
    private static int hookVmax(ClassLoader cl) {
        try {
            Class<?> cls = findClass(cl, CLS_HAL_WRAPPER);
            if (cls == null) {
                XposedBridge.log(TAG + ": " + CLS_HAL_WRAPPER + " not found");
                return 0;
            }
            XposedHelpers.findAndHookMethod(cls, "linearMotorVibratorSetVmax", int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!HapticPrefs.enabled()) {
                                    return;
                                }
                                float boost = HapticPrefs.vmaxBoost();
                                if (boost <= 1f) {
                                    return;
                                }
                                int v = (Integer) param.args[0];
                                if (v <= 0) {
                                    return;
                                }
                                int nv = Math.round(v * boost);
                                if (nv != v) {
                                    param.args[0] = nv;
                                    if (!sLoggedVmax) {
                                        sLoggedVmax = true;
                                        XposedBridge.log(TAG + ": vmax boost " + v + " -> " + nv);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook linearMotorVibratorSetVmax failed — " + t);
            return 0;
        }
    }


    /**
     * 真正让「预置效果」变强的入口：
     *   PerformOplusPrebakedStep.play():
     *     strength = (int)(OplusPrebakedSegment.getEffectStrength() * conductor.getVibrationAmplitudeRatio());
     *     if (!mIsOriginVibrator) vibrator.linearMotorVibratorOn(waveformId, strength, rtp);
     *     else                    vibrator.performExtPrebaked(waveformId, duration, strength, ...);
     *
     * 另一条老路（amplitude * 2400 -> setVmax）只在某些 step 里用，本机 17:48 的
     * dumpsys 显示播放的是 OplusPrebakedSegment，且 vmax 钩子一次都没被调到，
     * 说明走的是 linearMotorVibratorOn —— 它直接吃 strength（0..2400），
     * 所以把 getVibrationAmplitudeRatio() 的返回值放大即可把 strength 一起放大。
     * 上游该方法把自身字段夹在 [0,1]，但我们是在 after 里改返回值，不受它夹。
     */
    private static int hookAmplitudeRatio(ClassLoader cl) {
        try {
            Class<?> cls = findClass(cl, CLS_CONDUCTOR_EXT);
            if (cls == null) {
                XposedBridge.log(TAG + ": " + CLS_CONDUCTOR_EXT + " not found");
                return 0;
            }
            XposedHelpers.findAndHookMethod(cls, "getVibrationAmplitudeRatio",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!HapticPrefs.enabled()) {
                                    return;
                                }
                                float boost = HapticPrefs.vmaxBoost();
                                Object r = param.getResult();
                                if (!(r instanceof Float)) {
                                    return;
                                }
                                float f = (Float) r;
                                if (!sLoggedRatio) {
                                    sLoggedRatio = true;
                                    XposedBridge.log(TAG + ": ratio " + f + " boost=" + boost
                                            + " enabled=" + HapticPrefs.enabled());
                                }
                                if (boost <= 1f) {
                                    return;
                                }
                                float nf = f * boost;
                                if (nf > 4f) {
                                    nf = 4f;
                                }
                                param.setResult(nf);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook getVibrationAmplitudeRatio failed — " + t);
            return 0;
        }
    }


    /**
     * 波形加强：把「短促的触摸/键盘类预置效果」换成指定 ID 的波形。
     *
     * PerformOplusPrebakedStep.play() 里用的是 OplusPrebakedSegment.getRealWaveformId()，
     * 它只是 mWaveformId（>=65536 时减掉 65536），所以在 after 里直接换返回值即可。
     * 只在「总开关 + 波形开关」都打开、波形 ID > 0、原始 ID > 0、
     * 且该段时长 <= 阈值时才替换，长波形（通知/铃声）不受影响。
     */
    private static int hookWaveformId(ClassLoader cl) {
        try {
            Class<?> cls = findClass(cl, CLS_PREBAKED);
            if (cls == null) {
                XposedBridge.log(TAG + ": " + CLS_PREBAKED + " not found");
                return 0;
            }
            XposedHelpers.findAndHookMethod(cls, "getRealWaveformId",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!HapticPrefs.waveEnabled()) {
                                    return;
                                }
                                Object r = param.getResult();
                                if (!(r instanceof Integer)) {
                                    return;
                                }
                                int id = (Integer) r;
                                int target = HapticPrefs.waveId();
                                if (id <= 0 || target <= 0 || id == target) {
                                    return;
                                }
                                long dur = (Long) XposedHelpers.callMethod(param.thisObject, "getDuration");
                                if (dur > HapticPrefs.waveMaxMs()) {
                                    return;
                                }
                                int usage = (Integer) XposedHelpers.callMethod(param.thisObject, "getDefaultUsage");
                                param.setResult(target);
                                if (!sLoggedWave) {
                                    sLoggedWave = true;
                                    XposedBridge.log(TAG + ": wave " + id + " -> " + target
                                            + " (dur=" + dur + "ms, usage=" + usage + ")");
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hook getRealWaveformId failed — " + t);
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
