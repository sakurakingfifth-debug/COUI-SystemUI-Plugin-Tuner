package com.sakur.fluidcloud.zygisk;

import android.content.Context;
import android.provider.Settings;

/** Zygisk 模式下没有 App 进程帮忙写配置，直接读 Settings.Global。 */
public final class Cfg {

    private static Context ctx;
    private static long lastRead;
    private static boolean enabled = true;
    private static float opacity = 1f;
    private static int version;

    private Cfg() {
    }

    static void attach(Context c) {
        ctx = c;
    }

    static boolean active() {
        return enabled && !(opacity >= 0.999f && version == 0);
    }

    static float opacity() {
        return opacity;
    }

    static int version() {
        return version;
    }

    static void refresh() {
        long now = System.currentTimeMillis();
        if (now - lastRead < 600 && lastRead != 0) {
            return;
        }
        lastRead = now;
        Context c = ctx;
        if (c == null) {
            return;
        }
        try {
            enabled = Settings.Global.getInt(c.getContentResolver(), "fct_enabled", 1) != 0;
            int op = Settings.Global.getInt(c.getContentResolver(), "fct_opacity", 100);
            opacity = Math.max(0f, Math.min(1f, op / 100f));
            version = Settings.Global.getInt(c.getContentResolver(), "fct_ver", 0);
        } catch (Throwable ignored) {
        }
    }

    static int clampAlpha(int a) {
        return a < 0 ? 0 : (a > 255 ? 255 : a);
    }
}
