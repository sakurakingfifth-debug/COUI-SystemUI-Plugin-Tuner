package com.panl.hook.plugin.tuner.panorama;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 系统桌面（全景虚拟屏）的开关与窗口数，走 Settings.Global，
 * system_server / pscanvas 读它不需要任何权限。
 *
 * 门控约定：
 *  - {@code fct_desktop_on} 必须真实读取；拿不到 Context/ContentResolver 或读取出错，
 *    一律按关闭处理（fail-closed），不覆盖被 Hook 方法的原结果。
 *  - 结果只做 1 秒短缓存，过期后重读；初始值为 false，不会缓存一个无法恢复的 true。
 *  - 读取失败不覆盖上一次成功读取的值；失败后的短退避期间直接返回 false，
 *    不会拿旧缓存（哪怕旧值是 true）继续改写系统状态。
 */
public final class Prefs {

    static final String K_ON = "fct_desktop_on";
    static final String K_NUM = "fct_desktop_num";
    static final int DEF_NUM = 3;

    /** 开关短缓存 TTL：窗口热路径每秒只需读一两次 Settings，关掉后最迟约 1 秒失效。 */
    private static final long TTL_MS = 1000L;
    /** 读取失败后的短暂退避：失败期间每个调用都返回 false，同时避免每次热回调都做昂贵探测。 */
    private static final long FAIL_BACKOFF_MS = 500L;

    private static final Object LOCK = new Object();

    private static volatile Context sContext;
    private static volatile ContentResolver sResolver;
    private static volatile long sNextScanAt;

    private static boolean sHasRead;
    private static boolean sCachedOn;
    private static long sReadAt;
    private static volatile long sFailUntil = Long.MIN_VALUE;

    private Prefs() {
    }

    /**
     * 记住 Hook 回调里遇到的 Context。system_server 的早期阶段可能还拿不到
     * ActivityThread/ServiceManager，回调参数里的 Context 是最可靠的来源之一。
     */
    static void bind(Context ctx) {
        if (ctx == null || sResolver != null) return;
        Context app = ctx;
        try {
            Context a = ctx.getApplicationContext();
            if (a != null) app = a;
        } catch (Throwable ignored) {
        }
        try {
            ContentResolver cr = app.getContentResolver();
            if (cr != null) {
                sContext = app;
                sResolver = cr;
                // 新的 Context 来源可用后立即允许重读，不用等之前的失败退避结束。
                sFailUntil = Long.MIN_VALUE;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 从 Hook 参数里捕获 Context（只存引用，不改被 Hook 方法的任何行为）。 */
    static void capture(Object[] args) {
        if (args == null) return;
        for (Object a : args) {
            if (a instanceof Context) {
                bind((Context) a);
                return;
            }
        }
    }

    /**
     * 从被 Hook 对象（如 WindowManagerService / FlexibleWindowManagerService）的字段里找 Context。
     * 仅在尚未拿到 resolver 时做，并限频，避免在热路径上反复反射。
     */
    static void captureFrom(Object target) {
        if (sResolver != null || target == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now < sNextScanAt) return;
        sNextScanAt = now + 1000L;
        scanContextFields(target);
    }

    /** 显式调用（如 SystemServer 启动阶段），不做限频。 */
    static void captureFromNow(Object target) {
        if (sResolver != null || target == null) return;
        scanContextFields(target);
    }

    private static void scanContextFields(Object target) {
        try {
            for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (!Context.class.isAssignableFrom(f.getType())) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(target);
                        if (v instanceof Context) {
                            bind((Context) v);
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 只读已有 Context，不在 system_server 里调用 ActivityThread.systemMain() 新建 ActivityThread：
     *  1) ActivityThread.currentActivityThread().getSystemContext()/getApplication()
     *     —— SystemServer.createSystemContext() 之后可用；
     *  2) AppGlobals.getInitialApplication() / ActivityThread.currentApplication()；
     *  3) ServiceManager 中 window/activity 等本地 Binder 对象上的 Context 字段（若可取得）。
     * 全部失败返回 null，由 enabled() 按关闭处理。
     */
    private static Context findContext() {
        Context c = fromActivityThread();
        if (c == null) c = fromAppGlobals();
        if (c == null) c = fromService("window");
        if (c == null) c = fromService("activity");
        if (c == null) c = fromService("activity_task");
        if (c != null) bind(c);
        return c;
    }

    private static Context fromActivityThread() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            try {
                Object ctx = at.getMethod("getSystemContext").invoke(thread);
                if (ctx instanceof Context) return (Context) ctx;
            } catch (Throwable ignored) {
            }
            try {
                Object ctx = at.getMethod("getApplication").invoke(thread);
                if (ctx instanceof Context) return (Context) ctx;
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Context fromAppGlobals() {
        try {
            Class<?> ag = Class.forName("android.app.AppGlobals");
            Object app = ag.getMethod("getInitialApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Context fromService(String name) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getMethod("getService", String.class);
            Object binder = get.invoke(null, name);
            if (binder == null) return null;
            for (Class<?> c = binder.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (!Context.class.isAssignableFrom(f.getType())) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(binder);
                        if (v instanceof Context) return (Context) v;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ContentResolver resolver() {
        ContentResolver cr = sResolver;
        if (cr != null) return cr;
        Context ctx = sContext;
        if (ctx == null) ctx = findContext();
        if (ctx == null) return null;
        try {
            cr = ctx.getContentResolver();
        } catch (Throwable t) {
            cr = null;
        }
        if (cr != null) {
            sContext = ctx;
            sResolver = cr;
        }
        return cr;
    }

    /**
     * 当前是否允许全景窗口改写。初始 false；每次最多缓存 1 秒。
     * 读不到设置/取值异常一律 false，且不覆盖上次成功读取的缓存值（也不会返回过期的 true）。
     */
    public static boolean enabled() {
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            if (now >= sFailUntil) {
                if (sHasRead) {
                    long age = now - sReadAt;
                    if (age >= 0 && age < TTL_MS) return sCachedOn;
                }
                ContentResolver cr = resolver();
                if (cr == null) {
                    sFailUntil = now + FAIL_BACKOFF_MS;
                    return false;
                }
                try {
                    boolean on = Settings.Global.getInt(cr, K_ON, 0) != 0;
                    sCachedOn = on;
                    sReadAt = now;
                    sHasRead = true;
                    return on;
                } catch (Throwable t) {
                    // 失败：保留 sCachedOn/sReadAt 作为“上次成功值”，但绝不把它当本次结果返回。
                    // 也保留 resolver，避免每个带 Context 参数的回调都重新 bind 后绕过退避。
                    sFailUntil = now + FAIL_BACKOFF_MS;
                    return false;
                }
            }
            return false;
        }
    }

    static boolean getBool(String key, boolean def) {
        Boolean v = readBool(key);
        return v == null ? def : v;
    }

    static int getInt(String key, int def) {
        Integer v = readInt(key, def);
        return v == null ? def : v;
    }

    /** 可空读取：null 表示 Context 不可用或读取失败，调用方必须保持原结果。 */
    static Boolean readBool(String key) {
        ContentResolver cr = resolver();
        if (cr == null) return null;
        try {
            if ("float".equals(key)) {
                return Settings.Global.getInt(cr, "fct_desktop_float", 1) != 0;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 可空读取：null 表示 Context 不可用或读取失败，调用方必须保持原结果。 */
    static Integer readInt(String key, int def) {
        ContentResolver cr = resolver();
        if (cr == null) return null;
        try {
            if ("num".equals(key)) return Settings.Global.getInt(cr, K_NUM, def);
            return null;
        } catch (Throwable t) {
            return null;
        }
    }
}
