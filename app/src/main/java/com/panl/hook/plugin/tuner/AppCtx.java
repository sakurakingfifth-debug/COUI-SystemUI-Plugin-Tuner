package com.panl.hook.plugin.tuner;

import android.content.Context;

/**
 * 拿当前进程的 Application。
 *
 * 原本用 android.app.AndroidAppHelper（Xposed 提供的隐藏类），但它是 android.* 包，
 * 编译期 SDK 里没有。这里改成反射调用，运行期照样能拿到。
 */
public final class AppCtx {

    public static Context current() {
        try {
            Class<?> c = Class.forName("android.app.AndroidAppHelper");
            Object app = c.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private AppCtx() {
    }
}
