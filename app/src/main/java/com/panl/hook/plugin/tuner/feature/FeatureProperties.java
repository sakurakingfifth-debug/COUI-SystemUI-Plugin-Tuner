package com.panl.hook.plugin.tuner.feature;

import android.content.Context;
import android.provider.Settings;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/** 特性补全里的动态系统属性：使用 Magisk resetprop 立即生效，并在开机后恢复用户明确开启过的项目。 */
public final class FeatureProperties {
    private FeatureProperties() {}
    public static final String VOLUME = "ro.oplus.display.disable.volume_blur";
    public static final String ANIM = "persist.sys.oplus.anim_level";
    public static final String GAUSSIAN = "ro.oplus.gaussianlevel";
    public static final String K_VOLUME = "fct_feature_volume_blur";
    public static final String K_ANIM_ON = "fct_feature_anim_enabled";
    public static final String K_ANIM_LEVEL = "fct_feature_anim_level";
    public static final String K_GAUSS_ON = "fct_feature_gaussian_enabled";
    public static final String K_GAUSS_LEVEL = "fct_feature_gaussian_level";

    /** 后台执行，不阻塞UI；返回是否得到退出码0。 */
    public static boolean setProperty(String name, String value) {
        // Magisk 在这台 ColorOS 上只暴露 /product/bin/su 与 /debug_ramdisk/su，
        // App 进程的 PATH/命名空间看不到 /system/bin/su；逐个使用真实存在的绝对路径。
        for (String su : new String[]{"/product/bin/su", "/debug_ramdisk/su", "/system/bin/su"}) {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{su, "-c",
                        "/product/bin/resetprop -n -p " + name + " " + value});
                int code = p.waitFor();
                Log.i("FCT-Feature", "resetprop " + name + "=" + value + " exit=" + code + " via " + su);
                if (code == 0) return true;
            } catch (Throwable t) {
                Log.w("FCT-Feature", "resetprop failed via " + su + ": " + name, t);
            }
        }
        return false;
    }

    public static void applyAsync(final String name, final String value) {
        new Thread(() -> setProperty(name, value), "FCT-Prop-" + name).start();
    }

    private static int getInt(Context c, String key, int def) {
        try { return Settings.Global.getInt(c.getContentResolver(), key, def); } catch (Throwable t) { return def; }
    }

    /** 只在用户点开过相应开关（Global键存在且为开启）时写回，首次安装绝不碰系统属性。 */
    public static void restore(Context c) {
        List<String[]> commands = new ArrayList<>();
        int vol = getInt(c, K_VOLUME, -1);
        if (vol == 0 || vol == 1) commands.add(new String[]{VOLUME, String.valueOf(vol)});
        if (getInt(c, K_ANIM_ON, 0) != 0) {
            int level = Math.max(1, Math.min(4, getInt(c, K_ANIM_LEVEL, 1)));
            commands.add(new String[]{ANIM, String.valueOf(level)});
        }
        if (getInt(c, K_GAUSS_ON, 0) != 0) {
            int level = Math.max(1, Math.min(3, getInt(c, K_GAUSS_LEVEL, 3)));
            commands.add(new String[]{GAUSSIAN, String.valueOf(level)});
        }
        for (String[] item : commands) setProperty(item[0], item[1]);
    }
}
