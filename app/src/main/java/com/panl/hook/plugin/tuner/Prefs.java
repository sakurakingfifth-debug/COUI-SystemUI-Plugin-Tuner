package com.panl.hook.plugin.tuner;

import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * 设置通过 Settings.Global 传递。
 * SystemUI 读 Settings.Global 不需要任何权限，也不受 Android 11 包可见性限制
 * （ContentProvider 那条路会被 "Unknown authority" 挡掉）。
 *
 * v2.08 起写入改为「写后回读校验」，失败会分三种结果返回给上层：
 *   OK / NO_PERMISSION / FAILED —— 不再静默吞掉，避免「界面显示已改、其实没存」。
 */
public final class Prefs {

    public static final int OK = 0;
    /** 没有 WRITE_SECURE_SETTINGS，且 root 授权也没成功 */
    public static final int NO_PERMISSION = 1;
    /** 有权限但系统仍拒绝 / 回读不一致 */
    public static final int FAILED = 2;

    private static final String PERM = android.Manifest.permission.WRITE_SECURE_SETTINGS;

    private Prefs() {
    }

    public static int getInt(Context c, String key, int def) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static boolean getBool(Context c, String key, boolean def) {
        return getInt(c, key, def ? 1 : 0) != 0;
    }

    public static boolean hasPermission(Context c) {
        try {
            return c.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 用 root 授一次 WRITE_SECURE_SETTINGS。
     * 注意：pm grant 按 UID 记录，卸载重装后必然丢失，所以每次都能重试。
     */
    public static boolean grantViaRoot(Context c) {
        if (hasPermission(c)) {
            return true;
        }
        String pkg = c.getPackageName();
        String[] cmds = {
                "pm grant " + pkg + " " + PERM,
                "/system/bin/pm grant " + pkg + " " + PERM,
        };
        for (String cmd : cmds) {
            runSu(cmd);
            // 权限变更不是同步生效的，轮询一小会儿
            for (int i = 0; i < 8; i++) {
                if (hasPermission(c)) {
                    return true;
                }
                sleep(150);
            }
        }
        return false;
    }

    /** 返回 OK / NO_PERMISSION / FAILED。 */
    public static int write(Context c, int opacity, int blur, int color, int cardBg, boolean enabled) {
        if (put(c, opacity, blur, color, cardBg, enabled)) {
            return OK;
        }
        // 第二次：先补权限再写（只补一次，别在滑杆拖动里反复开 su）
        if (grantOnce(c) && put(c, opacity, blur, color, cardBg, enabled)) {
            return OK;
        }
        // 第三次：让 root 直接写，绕开应用自身的权限位
        if (rootPut(c, opacity, blur, color, cardBg, enabled) && verify(c, opacity)) {
            return OK;
        }
        return hasPermission(c) ? FAILED : NO_PERMISSION;
    }

    // ==================== 异步写入 ====================
    //
    // 滑杆拖动时 onChange 每跨一格就调一次写设置。Settings.Global 是同步 binder，
    // 一次要 6 写 + 6 读；没权限时还会去开 root 补权限（几百毫秒到 1 秒）。
    // 放在 UI 线程上拖一下就卡死，所以这里统一丢到单线程池，并按 70ms 合并中间值。

    private static final java.util.concurrent.ExecutorService IO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "fct-prefs");
                t.setDaemon(true);
                return t;
            });

    private static final java.util.concurrent.atomic.AtomicReference<int[]> PENDING =
            new java.util.concurrent.atomic.AtomicReference<>();
    private static final java.util.concurrent.atomic.AtomicBoolean SCHEDULED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.Map<String, Float> PENDING_F =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicBoolean SCHEDULED_F =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static final java.util.Map<String, Integer> PENDING_I =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicBoolean SCHEDULED_I =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static volatile boolean sGrantTried = false;

    /** 补权限只做一次：失败也别在拖动里反复尝试。 */
    private static boolean grantOnce(Context c) {
        if (sGrantTried) {
            return hasPermission(c);
        }
        sGrantTried = true;
        return grantViaRoot(c);
    }

    /** 主开关 + 三个滑杆的合并写入，绝不占 UI 线程。 */
    public static void writeAsync(final Context ctx, final int opacity, final int blur,
                                  final int color, final int cardBg, final boolean enabled) {
        final Context app = ctx.getApplicationContext();
        PENDING.set(new int[]{opacity, blur, color, cardBg, enabled ? 1 : 0});
        if (!SCHEDULED.compareAndSet(false, true)) {
            return;
        }
        IO.execute(() -> {
            try {
                Thread.sleep(70);
            } catch (InterruptedException ignored) {
            }
            SCHEDULED.set(false);
            int[] v = PENDING.getAndSet(null);
            if (v == null) {
                return;
            }
            int r = write(app, v[0], v[1], v[2], v[3], v[4] == 1);
            try {
                android.provider.Settings.Global.putString(app.getContentResolver(), "fct_dbg",
                        "r=" + r + " v=" + java.util.Arrays.toString(v)
                                + " perm=" + hasPermission(app));
            } catch (Throwable ignored) {
            }
        });
    }

    public static void putGlobalFloatAsync(final Context ctx, final String key, final float v) {
        final Context app = ctx.getApplicationContext();
        // 不做合并去抖：之前用 PENDING 合并 + 定时刷新，快速拖动后
        // 最后一次值常常留在 map 里没落盘，表现为"退出页面就丢"。
        IO.execute(() -> {
            try {
                Settings.Global.putFloat(app.getContentResolver(), key, v);
                Settings.Global.putInt(app.getContentResolver(), Const.K_VER,
                        getInt(app, Const.K_VER, 0) + 1);
            } catch (Throwable ignored) {
            }
        });
    }

    public static void putGlobalAsync(final Context ctx, final String key, final int v) {
        final Context app = ctx.getApplicationContext();
        // 同 putGlobalFloatAsync：不合并、不去抖，直接写，避免最后一次改动丢失
        IO.execute(() -> {
            boolean ok = false;
            try {
                Settings.Global.putInt(app.getContentResolver(), key, v);
                ok = getInt(app, key, Integer.MIN_VALUE) == v;
            } catch (Throwable ignored) {
            }
            if (!ok) {
                // 没权限时走 root 兜底（设置写不进去是之前滑杆不生效的根因之一）
                putGlobal(app, key, v);
            }
            try {
                Settings.Global.putInt(app.getContentResolver(), Const.K_VER,
                        getInt(app, Const.K_VER, 0) + 1);
            } catch (Throwable ignored) {
            }
        });
    }

    /** 后台补一次权限（启动时调用），别阻塞界面。 */
    public static void ensurePermissionAsync(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            if (!hasPermission(app)) {
                grantOnce(app);
            }
        });
    }

    /** 只做一次直接写入，不碰 su —— 给 onPause 的同步 flush 用，毫秒级。 */
    public static boolean writeQuiet(Context c, int opacity, int blur, int color, int cardBg, boolean enabled) {
        return put(c, opacity, blur, color, cardBg, enabled);
    }

    /** 写一个额外的 Global 键，并把版本号 +1 让模块立刻重读。没权限时用 root 兜底。 */
    public static boolean putGlobal(Context c, String key, int v) {
        boolean ok = false;
        try {
            Settings.Global.putInt(c.getContentResolver(), key, v);
            ok = getInt(c, key, Integer.MIN_VALUE) == v;
        } catch (Throwable ignored) {
        }
        if (!ok) {
            try {
                if (runSu("settings put global " + key + " " + v) == 0) {
                    sleep(120);
                    ok = getInt(c, key, Integer.MIN_VALUE) == v;
                }
            } catch (Throwable ignored) {
            }
        }
        if (ok) {
            try {
                Settings.Global.putInt(c.getContentResolver(), Const.K_VER, getInt(c, Const.K_VER, 0) + 1);
            } catch (Throwable ignored) {
            }
        }
        return ok;
    }

    /** 返回胶囊那套设置是 float，单独走一条。 */
    public static long getGlobalLong(Context c, String key, long def) {
        try {
            return Settings.Global.getLong(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static float getGlobalFloat(Context c, String key, float def) {
        try {
            return Settings.Global.getFloat(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static boolean putGlobalLong(Context c, String key, long v) {
        try {
            Settings.Global.putLong(c.getContentResolver(), key, v);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean putGlobalFloat(Context c, String key, float v) {
        try {
            Settings.Global.putFloat(c.getContentResolver(), key, v);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static int getSecure(Context c, String key, int def) {
        try {
            return Settings.Secure.getInt(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 导航方式（navigation_mode）这类 Secure 键。 */
    public static boolean putSecure(Context c, String key, int v) {
        try {
            Settings.Secure.putInt(c.getContentResolver(), key, v);
            return getSecure(c, key, Integer.MIN_VALUE) == v;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean put(Context c, int opacity, int blur, int color, int cardBg, boolean enabled) {
        try {
            int v = getInt(c, Const.K_VER, 0) + 1;
            Settings.Global.putInt(c.getContentResolver(), Const.K_ENABLED, enabled ? 1 : 0);
            Settings.Global.putInt(c.getContentResolver(), Const.K_OPACITY, opacity);
            Settings.Global.putInt(c.getContentResolver(), Const.K_BLUR, blur);
            Settings.Global.putInt(c.getContentResolver(), Const.K_COLOR, color);
            Settings.Global.putInt(c.getContentResolver(), Const.K_CARD_BG, cardBg);
            Settings.Global.putInt(c.getContentResolver(), Const.K_VER, v);
            return verify(c, opacity);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * ColorOS 上曾出现「put 不抛异常但值没落地」的情况，
     * 所以一律回读确认，读不回来就算失败。
     */
    private static boolean verify(Context c, int opacity) {
        return getInt(c, Const.K_OPACITY, Integer.MIN_VALUE) == opacity;
    }

    private static boolean rootPut(Context c, int opacity, int blur, int color, int cardBg, boolean enabled) {
        int v = getInt(c, Const.K_VER, 0) + 1;
        String cmd = "settings put global " + Const.K_ENABLED + " " + (enabled ? 1 : 0) + "; "
                + "settings put global " + Const.K_OPACITY + " " + opacity + "; "
                + "settings put global " + Const.K_BLUR + " " + blur + "; "
                + "settings put global " + Const.K_COLOR + " " + color + "; "
                + "settings put global " + Const.K_CARD_BG + " " + cardBg + "; "
                + "settings put global " + Const.K_VER + " " + v;
        return runSu(cmd) == 0;
    }

    /** 需要 root 的 shell 命令（导航模式切 overlay 用）。 */
    public static int su(String cmd) {
        return runSu(cmd);
    }

    private static int runSu(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            return p.waitFor();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (Throwable ignored) {
        }
    }
}
