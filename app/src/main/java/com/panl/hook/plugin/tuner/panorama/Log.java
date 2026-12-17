package com.panl.hook.plugin.tuner.panorama;

import de.robv.android.xposed.XposedBridge;

/** 系统桌面（全景虚拟屏）相关 hook 的日志。 */
final class Log {
    private static final String TAG = "Panorama";

    static void i(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }

    static void e(String msg, Throwable t) {
        XposedBridge.log(TAG + ": " + msg + " | " + t);
        XposedBridge.log(t);
    }

    private Log() {
    }
}
