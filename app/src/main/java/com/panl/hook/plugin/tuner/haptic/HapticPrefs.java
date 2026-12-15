package com.panl.hook.plugin.tuner.haptic;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.net.Uri;
import android.provider.Settings;

/**
 * 振感增强的开关/数值。全部走 Settings.Global，App 用 WRITE_SECURE_SETTINGS 写，
 * system_server 里的 hook 直接读，不需要跨进程通信。
 *
 * 键：
 *   fct_haptic_on      0/1 总开关（默认 0）
 *   fct_haptic_touch   触摸场景强度 0..2400（-1 表示不改，不覆盖系统值）
 *   fct_haptic_notify  通知场景强度 0..2400
 *   fct_haptic_ring    铃声/闹钟场景强度 0..2400
 *   fct_haptic_gain    全局增益百分比 100..200（默认 100）
 *   fct_haptic_vmax    马达上限（setVmax）放大百分比 100..150（默认 100，实验性）
 */
public final class HapticPrefs {

    public static final String K_ON = "fct_haptic_on";
    public static final String K_TOUCH = "fct_haptic_touch";
    public static final String K_NOTIFY = "fct_haptic_notify";
    public static final String K_RING = "fct_haptic_ring";
    public static final String K_GAIN = "fct_haptic_gain";
    public static final String K_VMAX = "fct_haptic_vmax";

    /** VibrationAttributes.Usage 的取值（AOSP 固定常量） */
    public static final int USAGE_RINGTONE = 33;
    public static final int USAGE_ALARM = 17;
    public static final int USAGE_NOTIFICATION = 49;
    public static final int USAGE_COMMUNICATION_REQUEST = 65;
    public static final int USAGE_TOUCH = 18;
    public static final int USAGE_MEDIA = 50;
    public static final int USAGE_PHYSICAL_EMULATION = 34;
    public static final int USAGE_HARDWARE_FEEDBACK = 66;
    /** OPlus：输入法键盘（82 也在 touch 组里被一起覆盖） */
    public static final int USAGE_IME = 82;

    private static final long TTL_MS = 1000L;
    private static long sAt = -100000L;
    private static boolean sOn;
    private static int sTouch = -1, sNotify = -1, sRing = -1, sGain = 100, sVmax = 100;

    private HapticPrefs() {
    }

    private static ContentResolver cr() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentActivityThread").invoke(null);
            if (app == null) {
                app = at.getMethod("systemMain").invoke(null);
            }
            android.content.Context ctx =
                    (android.content.Context) at.getMethod("getSystemContext").invoke(app);
            return ctx.getContentResolver();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void refresh() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sAt < TTL_MS) {
            return;
        }
        sAt = now;
        ContentResolver cr = cr();
        if (cr == null) {
            return;
        }
        try {
            sOn = Settings.Global.getInt(cr, K_ON, 0) != 0;
            sTouch = Settings.Global.getInt(cr, K_TOUCH, -1);
            sNotify = Settings.Global.getInt(cr, K_NOTIFY, -1);
            sRing = Settings.Global.getInt(cr, K_RING, -1);
            sGain = Settings.Global.getInt(cr, K_GAIN, 100);
            sVmax = Settings.Global.getInt(cr, K_VMAX, 100);
        } catch (Throwable ignored) {
        }
    }

    public static boolean enabled() {
        refresh();
        return sOn;
    }

    /** 返回 -1 表示该 usage 不在覆盖范围 / 没配置，保持系统原值。 */
    public static int intensityFor(int usage) {
        refresh();
        if (!sOn) {
            return -1;
        }
        switch (usage) {
            case USAGE_TOUCH:
            case USAGE_MEDIA:
            case USAGE_PHYSICAL_EMULATION:
            case USAGE_HARDWARE_FEEDBACK:
            case USAGE_IME:
                return sTouch;
            case USAGE_NOTIFICATION:
            case USAGE_COMMUNICATION_REQUEST:
                return sNotify;
            case USAGE_RINGTONE:
            case USAGE_ALARM:
                return sRing;
            default:
                return -1;
        }
    }

    /** 增益倍率，1.0 表示原样。 */
    public static float gain() {
        refresh();
        if (!sOn) {
            return 1f;
        }
        int g = sGain;
        if (g < 100) {
            g = 100;
        }
        if (g > 200) {
            g = 200;
        }
        return g / 100f;
    }

    /** 马达上限放大倍率：1.0 为原样，最高 1.5。开关关闭时恒为 1.0。 */
    public static float vmaxBoost() {
        refresh();
        if (!sOn) {
            return 1f;
        }
        int v = sVmax;
        if (v < 100) {
            v = 100;
        }
        if (v > 150) {
            v = 150;
        }
        return v / 100f;
    }
}
