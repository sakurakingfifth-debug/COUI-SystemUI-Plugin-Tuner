package com.sakur.fluidcloud.zygisk;

import android.app.Application;
import android.content.Context;

import java.lang.reflect.Method;

/** Zygisk 模式入口：等 Application.attach 拿到宿主 ClassLoader，再挂 SystemUI 的钩子。 */
public final class Entry {

    private static final String CAPSULE =
            "com.oplus.systemui.notification.lockscreen.capsule.CapsuleBackgroundHelper";

    private static boolean installed;

    private Entry() {
    }

    public static void install() {
        Log.i("payload install");
        if (!Bridge.nativeInit()) {
            Log.e("lsplant init failed");
            return;
        }
        // 诊断：Handler.dispatchMessage 不可能被内联，用来确认入口重定向真的生效
        try {
            Method dispatch = android.os.Handler.class.getDeclaredMethod(
                    "dispatchMessage", android.os.Message.class);
            Hooker.install(dispatch, new Hooker() {
                private boolean once;

                @Override
                protected Object before(Object self, Object[] args, int off) {
                    if (!once) {
                        once = true;
                        Log.i("engine ok: dispatchMessage hooked");
                    }
                    return PASS;
                }
            });
        } catch (Throwable t) {
            Log.e("engine probe failed: " + t);
        }

        // 不依赖 hook 取宿主 ClassLoader：轮询 ActivityThread.mBoundApplication.info.mClassLoader。
        // 进程刚起来时它是 null，等 bindApplication 之后才可用。
        new Thread(() -> {
            Log.i("loader thread start");
            try {
            for (int i = 0; i < 400 && !installed; i++) {
                try {
                    Class<?> at = Class.forName("android.app.ActivityThread");
                    Method current = at.getDeclaredMethod("currentActivityThread");
                    Object thread = current.invoke(null);
                    if (thread != null) {
                        java.lang.reflect.Field ba = at.getDeclaredField("mBoundApplication");
                        ba.setAccessible(true);
                        Object bindData = ba.get(thread);
                        if (bindData != null) {
                            java.lang.reflect.Field info =
                                    bindData.getClass().getDeclaredField("info");
                            info.setAccessible(true);
                            Object loadedApk = info.get(bindData);
                            if (loadedApk != null) {
                                java.lang.reflect.Field clField =
                                        loadedApk.getClass().getDeclaredField("mClassLoader");
                                clField.setAccessible(true);
                                ClassLoader cl = (ClassLoader) clField.get(loadedApk);
                                if (cl != null) {
                                    Log.i("polled loader=" + cl);
                                    installCapsule(cl);
                                    return;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return;
                }
            }
            Log.e("poll loader timeout");
            } catch (Throwable t) {
                Log.e("loader thread died: " + t);
            }
        }, "fct-loader").start();
        Log.i("loader thread launched");

        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            Hooker.install(attach, new Hooker() {
                @Override
                protected void after(Object self, Object[] args, int off, Object result) {
                    if (installed) {
                        return;
                    }
                    Object c = args[off];
                    if (!(c instanceof Context)) {
                        return;
                    }
                    Context ctx = (Context) c;
                    Cfg.attach(ctx);
                    installCapsule(ctx.getClassLoader());
                }
            });
            Log.i("Application.attach hooked");

        } catch (Throwable t) {
            Log.e("hook attach failed: " + t);
        }
    }

    private static void installCapsule(ClassLoader cl) {
        try {
            Class<?> helper = Class.forName(CAPSULE, false, cl);

            Method scrim = helper.getDeclaredMethod("setScrimAlpha", float.class);
            scrim.setAccessible(true);
            Hooker.install(scrim, new Hooker() {
                private boolean once;

                @Override
                protected Object before(Object self, Object[] args, int off) {
                    if (!once) {
                        once = true;
                        Log.i("scrim hook fired");
                    }
                    Cfg.refresh();
                    if (!Cfg.active()) {
                        return PASS;
                    }
                    float v = (Float) args[off];
                    args[off] = v * Cfg.opacity();
                    return PASS;
                }
            });

            Method bg = helper.getDeclaredMethod("getBackgroundColor");
            bg.setAccessible(true);
            Hooker.install(bg, new Hooker() {
                @Override
                protected Object before(Object self, Object[] args, int off) {
                    Cfg.refresh();
                    if (!Cfg.active()) {
                        return PASS;
                    }
                    try {
                        Object r = callOriginal(self, args, off);
                        if (!(r instanceof Integer)) {
                            return PASS;
                        }
                        int c = (Integer) r;
                        int a = (c >>> 24) & 0xFF;
                        return (Cfg.clampAlpha(Math.round(a * Cfg.opacity())) << 24) | (c & 0xFFFFFF);
                    } catch (Throwable t) {
                        return PASS;
                    }
                }
            });

            installed = true;
            Log.i("capsule hooks installed");
        } catch (Throwable t) {
            Log.e("install capsule hooks failed: " + t);
        }
    }
}
