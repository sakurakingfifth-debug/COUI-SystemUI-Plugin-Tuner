package com.panl.hook.plugin.tuner.launcher;

import android.content.Context;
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
 *   平铺模式翻页时，RecentsView 的 computeScroll 结算会调
 *     xdb.g(context, 68, 65L, true)   // OPlus VibrationUtils
 *   堆叠模式的卡片切换走的是 OplusStackTaskView.onTouch，没有这一步，所以没振动。
 *
 * 这里 hook OplusStackTaskView.onTouch(View, MotionEvent)：
 *   按下记起点，抬起/取消时如果水平位移够大、且明显大于垂直位移、且不是长按，
 *   就用和平铺完全一样的参数（效果 68 / 65ms / 走线性马达）震一下。
 *
 * 开关：Settings.Global 的 fct_stack_haptic（默认 1 开，0 关）。
 */
public final class LauncherStackHaptic {

    private static final String TAG = "StackHaptic";
    private static final String CLS_STACK_VIEW = "com.android.quickstep.views.OplusStackTaskView";
    /** OPlus 的 VibrationUtils（混淆名，跟着 17.6.3 走；dex 里是 Lxdb;，Java 类名就是 xdb） */
    private static final String CLS_VIB_UTIL = "xdb";

    /** 平铺翻页用的效果与时长 */
    private static final int EFFECT_ID = 68;
    private static final long DURATION_MS = 65L;

    private static final String K_ON = "fct_stack_haptic";

    private static float sDownX, sDownY;
    private static long sDownAt;
    private static long sLastVibrate;
    private static long sCfgAt = -100000L;
    private static boolean sOn = true;

    private static Method sVibG;
    private static boolean sVibMissed;
    private static boolean sLogged;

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
            sDownAt = e.getEventTime();
            return;
        }
        if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) {
            return;
        }
        if (!enabled(v.getContext())) {
            return;
        }
        float dx = e.getX() - sDownX;
        float dy = e.getY() - sDownY;
        long dur = e.getEventTime() - sDownAt;
        float density = v.getResources().getDisplayMetrics().density;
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
        if (!sVibMissed) {
            try {
                if (sVibG == null) {
                    ClassLoader cl = v.getClass().getClassLoader();
                    Class<?> util = null;
                    Throwable last = null;
                    for (String name : new String[]{CLS_VIB_UTIL, "Lxdb;", "com.oplus.os.VibrationUtils"}) {
                        try {
                            util = Class.forName(name, false, cl);
                            if (util != null) {
                                break;
                            }
                        } catch (Throwable t) {
                            last = t;
                        }
                    }
                    if (util == null) {
                        throw last != null ? last : new ClassNotFoundException("xdb");
                    }
                    sVibG = util.getDeclaredMethod("g", Context.class, int.class, long.class, boolean.class);
                    sVibG.setAccessible(true);
                }
                sVibG.invoke(null, ctx, EFFECT_ID, DURATION_MS, true);
                if (!sLogged) {
                    sLogged = true;
                    XposedBridge.log(TAG + ": stack swipe haptic fired (effect " + EFFECT_ID + ")");
                }
                return;
            } catch (Throwable t) {
                sVibMissed = true;
                XposedBridge.log(TAG + ": VibrationUtils 不可用，退回 performHapticFeedback — " + t);
            }
        }
        // 兜底：和 RecentsView.performHapticFeedback(1, 1) 同样的调用
        v.performHapticFeedback(1, 1);
    }
}
