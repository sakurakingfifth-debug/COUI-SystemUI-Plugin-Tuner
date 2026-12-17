package com.panl.hook.plugin.tuner.launcher;

import android.content.Context;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 最近任务「堆叠」模式左右滑时补上振动（按 17.3.12 社区补丁的思路，用 hook 实现）。
 *
 * 平铺模式的翻页振动在 OplusRecentsViewImpl.computeScrollHelper（17.6.3 里混淆成 xp7.K0）：
 *   ... 页面中心变化、处于 OVERVIEW、且 y0()(即 needVibrateWhenScroll) 为 true 时
 *   -> xdb.g(context, 68, 65L, true)
 *
 * 但堆叠模式的 delegate（qea = StackRecentsViewDelegate）把 y0() 写死成 return false，
 * 所以堆叠模式永远不震。社区补丁是把 needVibrateWhenScroll() 的调用换成：
 *     |mScroller.getCurrVelocity()| > mFastFlingVelocity
 *
 * 这里 hook qea.y0() 的 after，把返回值改成上面的速度判定。
 * 字段：qea.c -> xp7(RecentsView)；xp7 继承的 F -> OverScroller(mScroller)；
 *       Lb49.t1 -> mFastFlingVelocity。取不到时退回原来的 onTouch + 标准 Vibrator 方案。
 *
 * 开关：Settings.Global 的 fct_stack_haptic（默认 0 关，1 开）。
 */
public final class LauncherStackHaptic {

    private static final String TAG = "StackHaptic";
    /** 混淆名（系统桌面 17.6.3） */
    private static final String CLS_STACK_DELEGATE = "qea";
    private static final String CLS_OVER_SCROLLER = "com.android.launcher3.util.OverScroller";
    /** OPlus VibrationUtils（Java 类名 xdb），平铺会调 xdb.g(ctx, 68, 65, true) */
    private static final String CLS_VIB_UTIL = "xdb";
    /** 兜底方案用到的 View */
    private static final String CLS_TOUCH_VIEW = "com.android.quickstep.views.OplusStackTaskView";

    private static final String K_ON = "fct_stack_haptic";

    private static boolean sLogged, sLoggedFail;
    private static int sLogY0, sLogXdb, sLogFired;
    /** y0 放行的时间戳（uptimeMillis），xdb.g 钩子据此识别「这是堆叠滑动触发的振动」 */
    private static volatile long sAllowedAt;
    /** 堆叠滑动振动时长默认值（ms），可在「振动」页的「滑动振动时长」滑杆里改，0 表示不震 */
    private static final int STACK_VIBRATE_MS_DEFAULT = 95;
    private static final String K_MS = "fct_stack_ms";
    private static long sCfgAt = -100000L;
    private static boolean sOn = false;

    private LauncherStackHaptic() {
    }

    public static void install(ClassLoader cl) {
        if (!hookStackVibrateGate(cl)) {
            XposedBridge.log(TAG + ": y0 gate hook unavailable, fallback to onTouch");
            hookOnTouchFallback(cl);
            return;
        }
        hookVibrateDispatch(cl);
    }

    /**
     * 平铺/堆叠共用的振动出口 xdb.g(Context, effectType, durationMs, useLinear)：
     * 当它是被我们放行的堆叠滑动触发时（y0 刚返回 true 几十毫秒内，且 effectType=68/65ms），
     * 跳过原实现，改用更猛的一发：OneShot 95ms + 振幅 255 + usage=TOUCH。
     */
    private static void hookVibrateDispatch(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_VIB_UTIL, false, cl);
            Method target = null;
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] ps = m.getParameterTypes();
                if (m.getName().equals("g") && ps.length == 4
                        && ps[0] == Context.class && ps[1] == int.class
                        && ps[2] == long.class && ps[3] == boolean.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                XposedBridge.log(TAG + ": xdb.g(Context,int,long,boolean) not found");
                return;
            }
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        long age = android.os.SystemClock.uptimeMillis() - sAllowedAt;
                        int type = (Integer) param.args[1];
                        long dur = (Long) param.args[2];
                        Context ctx = (Context) param.args[0];
                        if (sLogXdb < 12) {
                            sLogXdb++;
                            XposedBridge.log(TAG + ": xdb.g type=" + type + " dur=" + dur
                                    + " age=" + age + " enabled=" + enabled(ctx));
                        }
                        if (age > 500L) {
                            return;
                        }
                        if (!enabled(ctx)) {
                            return;
                        }
                        param.setResult(null);   // 跳过原实现
                        vibrateStack(ctx);
                    } catch (Throwable t) {
                        if (!sLoggedFail) {
                            sLoggedFail = true;
                            XposedBridge.log(TAG + ": xdb.g hook error — " + t);
                        }
                    }
                }
            });
            XposedBridge.log(TAG + ": hooked xdb.g (stack vibrate boost)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hookVibrateDispatch failed — " + t);
        }
    }

    private static void vibrateStack(Context ctx) {
        try {
            int ms = STACK_VIBRATE_MS_DEFAULT;
            try {
                ms = Settings.Global.getInt(ctx.getContentResolver(), K_MS, STACK_VIBRATE_MS_DEFAULT);
            } catch (Throwable ignored) {
            }
            if (ms < 0) {
                ms = 0;
            }
            if (ms > 100) {
                ms = 100;
            }
            if (ms == 0) {
                if (sLogFired < 5) {
                    sLogFired++;
                    XposedBridge.log(TAG + ": stack haptic skipped (ms=0)");
                }
                return;
            }
            Vibrator vib = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) {
                    vib = vm.getDefaultVibrator();
                }
            }
            if (vib == null) {
                vib = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vib == null || !vib.hasVibrator()) {
                return;
            }
            vib.vibrate(VibrationEffect.createOneShot(ms, 255),
                    new VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build());
            if (sLogFired < 12) {
                sLogFired++;
                XposedBridge.log(TAG + ": stack haptic fired (one-shot " + ms + "ms amp=255) #" + sLogFired);
            }
        } catch (Throwable t) {
            if (!sLoggedFail) {
                sLoggedFail = true;
                XposedBridge.log(TAG + ": stack vibrate failed — " + t);
            }
        }
    }

    /**
     * 社区补丁：把 StackRecentsViewDelegate.y0() 从恒 false 改成
     * |scroller.getCurrVelocity()| > mFastFlingVelocity。
     */
    private static boolean hookStackVibrateGate(ClassLoader cl) {
        try {
            Class<?> del = Class.forName(CLS_STACK_DELEGATE, false, cl);
            Method target = null;
            for (Method m : del.getDeclaredMethods()) {
                if (m.getName().equals("y0") && m.getParameterTypes().length == 0
                        && m.getReturnType() == boolean.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                XposedBridge.log(TAG + ": qea.y0() not found");
                return false;
            }
            final Field fDelegate = findField(del, "c");
            if (fDelegate == null) {
                XposedBridge.log(TAG + ": qea.c not found");
                return false;
            }
            final Class<?> scrollerCls = Class.forName(CLS_OVER_SCROLLER, false, cl);
            final Method getCurrVelocity = scrollerCls.getMethod("getCurrVelocity");
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object delegate = param.thisObject;
                        Object recents = fDelegate.get(delegate);
                        if (!(recents instanceof View)) {
                            return;
                        }
                        if (!enabled(((View) recents).getContext())) {
                            return;
                        }
                        Field fScroller = findFieldByType(recents.getClass(), scrollerCls);
                        Field fFast = findField(recents.getClass(), "t1");
                        if (fScroller == null || fFast == null) {
                            return;
                        }
                        Object scroller = fScroller.get(recents);
                        if (scroller == null) {
                            return;
                        }
                        float curr = (Float) getCurrVelocity.invoke(scroller);
                        float fast = fFast.getFloat(recents);
                        boolean cond = Math.abs(curr) > fast;
                        if (cond) {
                            sAllowedAt = android.os.SystemClock.uptimeMillis();
                        }
                        if (sLogY0 < 30) {
                            sLogY0++;
                            XposedBridge.log(TAG + ": y0 currVelocity=" + (int) curr
                                    + " fastFling=" + (int) fast + " -> " + cond);
                        }
                        param.setResult(cond);
                    } catch (Throwable t) {
                        if (!sLoggedFail) {
                            sLoggedFail = true;
                            XposedBridge.log(TAG + ": y0 hook error — " + t);
                        }
                    }
                }
            });
            XposedBridge.log(TAG + ": hooked " + CLS_STACK_DELEGATE + ".y0() (stack vibrate gate)");
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hookStackVibrateGate failed — " + t);
            return false;
        }
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Field findFieldByType(Class<?> c, Class<?> type) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (f.getType() == type) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        return null;
    }

    private static boolean enabled(Context ctx) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sCfgAt < 1000L) {
            return sOn;
        }
        sCfgAt = now;
        try {
            sOn = Settings.Global.getInt(ctx.getContentResolver(), K_ON, 0) != 0;
        } catch (Throwable ignored) {
        }
        return sOn;
    }

    /* ======================= 兜底：直接 hook 卡片 onTouch ======================= */

    private static float sDownX, sDownY, sDownRawX, sDownRawY;
    private static long sDownAt, sLastVibrate;
    private static int sDbg;

    private static void hookOnTouchFallback(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_TOUCH_VIEW, false, cl);
            Method target = null;
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] ps = m.getParameterTypes();
                if (m.getName().equals("onTouch") && ps.length == 2
                        && ps[0] == View.class && ps[1] == MotionEvent.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                XposedBridge.log(TAG + ": onTouch(View, MotionEvent) not found");
                return;
            }
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        onTouch((View) param.thisObject, (MotionEvent) param.args[1]);
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + ": hooked " + CLS_TOUCH_VIEW + ".onTouch (fallback)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install fallback failed — " + t);
        }
    }

    private static void onTouch(View v, MotionEvent e) {
        if (e == null || v == null) {
            return;
        }
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            sDownX = e.getX();
            sDownY = e.getY();
            sDownRawX = e.getRawX();
            sDownRawY = e.getRawY();
            sDownAt = e.getEventTime();
            return;
        }
        if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) {
            return;
        }
        float dx = e.getRawX() - sDownRawX;
        float dy = e.getRawY() - sDownRawY;
        long dur = e.getEventTime() - sDownAt;
        float density = v.getResources().getDisplayMetrics().density;
        if (Math.abs(dx) < 24f * density || Math.abs(dx) < Math.abs(dy) * 1.5f || dur > 1200L) {
            return;
        }
        if (!enabled(v.getContext())) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastVibrate < 200L) {
            return;
        }
        sLastVibrate = now;
        vibrate(v);
    }

    private static void vibrate(View v) {
        Context ctx = v.getContext();
        try {
            Vibrator vib = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                if (vm != null) {
                    vib = vm.getDefaultVibrator();
                }
            }
            if (vib == null) {
                vib = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vib == null || !vib.hasVibrator()) {
                return;
            }
            vib.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE),
                    new VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build());
            if (!sLogged) {
                sLogged = true;
                XposedBridge.log(TAG + ": fallback haptic fired (one-shot 40ms)");
            }
        } catch (Throwable t) {
            if (!sLogged) {
                sLogged = true;
                XposedBridge.log(TAG + ": fallback vibrate failed — " + t);
            }
        }
    }
}
