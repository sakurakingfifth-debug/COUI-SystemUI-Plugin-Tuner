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

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 最近任务「堆叠」模式左右滑时补上振动。
 *
 * 现状（系统桌面 17.6.3）：
 *   平铺模式翻页时，RecentsView.computeScroll 结算会调 xdb.g(context, 68, 65L, true)，
 *   但这条路最终走的是 OPlus 自己的 LinearmotorVibrator / linearmotor 服务，实测
 *   在 Android 17 上发不出可感知的振动（服务端 vibrate 是空实现，或 effect 映射不到波形）。
 *   堆叠模式的卡片切换走 OplusStackTaskView.onTouch，本来就没有任何振动。
 *
 * 所以这里 hook OplusStackTaskView.onTouch(View, MotionEvent)，判定为一次明确的左右滑动后，
 * 直接用标准 Vibrator API 振一下：OneShot 40ms、默认振幅、usage=TOUCH（会跟随系统的触摸强度设置）。
 *
 * 开关：Settings.Global 的 fct_stack_haptic（默认 1 开，0 关）。
 */
public final class LauncherStackHaptic {

    private static final String TAG = "StackHaptic";
    private static final String CLS_STACK_VIEW = "com.android.quickstep.views.OplusStackTaskView";
    /** 每次滑动震动的时长（毫秒） */
    private static final long DURATION_MS = 40L;

    private static final String K_ON = "fct_stack_haptic";

    private static float sDownX, sDownY, sDownRawX, sDownRawY;
    private static long sDownAt;
    private static int sDbg;
    private static long sLastVibrate;
    private static long sCfgAt = -100000L;
    private static boolean sOn = true;

    private static boolean sLogged;
    private static boolean sLoggedNoVibrator;

    private LauncherStackHaptic() {
    }

    public static void install(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_STACK_VIEW, false, cl);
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
            XposedBridge.log(TAG + ": hooked " + CLS_STACK_VIEW + ".onTouch");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": install failed — " + t);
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
        // 用屏幕坐标：堆叠模式下卡片会跟着手指平移，本地 getX() 相对卡片几乎不变，
        // 用 getX() 差值判断会一直是 0，永远不触发。
        float dx = e.getRawX() - sDownRawX;
        float dy = e.getRawY() - sDownRawY;
        float ldx = e.getX() - sDownX;
        float ldy = e.getY() - sDownY;
        long dur = e.getEventTime() - sDownAt;
        float density = v.getResources().getDisplayMetrics().density;
        if (sDbg < 20) {
            sDbg++;
            XposedBridge.log(TAG + ": up rawDx=" + (int) dx + " rawDy=" + (int) dy
                    + " localDx=" + (int) ldx + " localDy=" + (int) ldy + " dur=" + dur);
        }
        if (!enabled(v.getContext())) {
            return;
        }
        // 至少滑过 24dp，水平明显占优，且不是长按
        if (Math.abs(dx) < 24f * density || Math.abs(dx) < Math.abs(dy) * 1.5f || dur > 1200L) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastVibrate < 200L) {
            return;
        }
        sLastVibrate = now;
        vibrate(v);
    }

    private static boolean enabled(Context ctx) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sCfgAt < 1000L) {
            return sOn;
        }
        sCfgAt = now;
        try {
            sOn = Settings.Global.getInt(ctx.getContentResolver(), K_ON, 1) != 0;
        } catch (Throwable ignored) {
        }
        return sOn;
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
                if (!sLoggedNoVibrator) {
                    sLoggedNoVibrator = true;
                    XposedBridge.log(TAG + ": no vibrator available");
                }
                return;
            }
            VibrationEffect effect = VibrationEffect.createOneShot(DURATION_MS,
                    VibrationEffect.DEFAULT_AMPLITUDE);
            VibrationAttributes attrs = new VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build();
            vib.vibrate(effect, attrs);
            if (!sLogged) {
                sLogged = true;
                XposedBridge.log(TAG + ": stack swipe haptic fired (one-shot " + DURATION_MS + "ms, USAGE_TOUCH)");
            }
        } catch (Throwable t) {
            try {
                v.performHapticFeedback(1, 1);
            } catch (Throwable ignored) {
            }
            if (!sLogged) {
                sLogged = true;
                XposedBridge.log(TAG + ": vibrate failed — " + t);
            }
        }
    }
}
