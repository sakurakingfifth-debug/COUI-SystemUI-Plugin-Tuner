package com.revo.livephoto6s.hook;

import de.robv.android.xposed.XposedBridge;

/** 统一日志出口：adb logcat -s LivePhoto6s */
public final class XLog {

    public static final String TAG = "LivePhoto6s";

    public static void i(String msg) {
        log(TAG + " | " + msg, null);
    }

    public static void w(String msg) {
        log(TAG + " | W | " + msg, null);
    }

    public static void e(String msg, Throwable t) {
        log(TAG + " | E | " + msg, t);
    }

    /** 模块自己的 UI 进程里没有 XposedBridge，这里必须兜住，不能因为日志把功能带崩 */
    private static void log(String msg, Throwable t) {
        try {
            XposedBridge.log(msg);
            if (t != null) {
                XposedBridge.log(t);
            }
        } catch (Throwable ignore) {
            if (t != null) {
                android.util.Log.e(TAG, msg, t);
            } else {
                android.util.Log.i(TAG, msg);
            }
        }
    }

    private XLog() {
    }
}
