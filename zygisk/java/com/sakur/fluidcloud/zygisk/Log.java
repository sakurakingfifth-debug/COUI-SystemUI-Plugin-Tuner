package com.sakur.fluidcloud.zygisk;

public final class Log {
    private static final String TAG = "FCT-Z";

    private Log() {
    }

    public static void i(String msg) {
        android.util.Log.i(TAG, msg);
    }

    public static void e(String msg) {
        android.util.Log.e(TAG, msg);
    }
}
