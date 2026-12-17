package com.panl.hook.plugin.tuner.panorama;

import android.content.Context;
import android.provider.Settings;

/**
 * 保住开发者选项里的「最小宽度」。
 *
 * 思路：系统重启后会把 display_density_forced 清成 0，于是又回到默认 DPI。
 * 这里在开机时留一份副本，发现被清空就写回去，等于"改过的 DPI 不会再被还原"。
 */
public final class DensityKeeper {

    private static final String KEY_DENSITY = "display_density_forced";
    private static final String KEY_BACKUP = "fct_dpi_saved";
    public static final String KEY_SWITCH = "fct_keep_density";

    private DensityKeeper() {
    }

    private static android.content.ContentResolver CR;

    /** system_server 里拿到 Context 后绑一次，供 hook 读取开关与备份值。 */
    public static void bind(android.content.Context ctx) {
        try {
            if (CR == null && ctx != null) {
                CR = ctx.getContentResolver();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 系统要取强制密度时插一手：开关打开且"被清成了 0"就返回备份值。
     * 这样密度在系统内部就固化了，不依赖 App 执行命令。
     */
    public static int hookDensity(int original) {
        try {
            if (CR == null) return original;
            if (Settings.Global.getFloat(CR, KEY_SWITCH, 0f) <= 0.5f) return original;
            int saved = Settings.Secure.getInt(CR, KEY_BACKUP, 0);
            if (original <= 0 && saved > 0) return saved;
        } catch (Throwable ignored) {
        }
        return original;
    }

    /** 用 root 让密度立刻生效，避免只改设置不生效。 */
    private static void applyByShell(int dpi) {
        try {
            // 必须用绝对路径：App 进程的 PATH 里没有 /system/bin，
            // 直接写 "wm" 会 not found，看起来像"没生效"。
            String sh = "/system/bin/cmd window density " + dpi;
            Runtime.getRuntime().exec(new String[]{"su", "-c", sh});
        } catch (Throwable ignored) {
        }
    }

    public static void apply(Context ctx) {
        try {
            boolean on = Settings.Global.getFloat(ctx.getContentResolver(), KEY_SWITCH, 0f) > 0.5f;
            int cur = Settings.Secure.getInt(ctx.getContentResolver(), KEY_DENSITY, 0);
            int saved = Settings.Secure.getInt(ctx.getContentResolver(), KEY_BACKUP, 0);

            if (cur > 0) {
                // 用户当前设了值，留档
                if (cur != saved) {
                    Settings.Secure.putInt(ctx.getContentResolver(), KEY_BACKUP, cur);
                }
                return;
            }
            if (on && saved > 0) {
                // 被系统清掉了，恢复。
                // 只写 Secure 不够：开机时系统已经按默认值算过一轮，
                // 必须再触发一次生效（wm density 会同时改 override 与 Secure）。
                Settings.Secure.putInt(ctx.getContentResolver(), KEY_DENSITY, saved);
                applyByShell(saved);
            }
        } catch (Throwable ignored) {
        }
    }
}
