package com.sakur.fluidcloud.zygisk;

import java.lang.reflect.Method;
import java.util.Arrays;

/** 一个 hooker 实例对应一个被 hook 的方法，backup 用于回调原方法。 */
public abstract class Hooker {

    /** before/after 返回它表示「继续走原方法」。 */
    protected static final Object PASS = new Object();

    Method backup;
    private boolean hasThis;

    /** 挂载一个 hook：拿回调方法 → 交给 LSPlant → 回填 backup。 */
    public static Method install(Method target, Hooker hooker) throws Exception {
        Method callback = Hooker.class.getMethod("callback", Object[].class);
        long before = Bridge.nativeEntryPoint(target);
        Method backup = Bridge.nativeHook(target, hooker, callback);
        long after = Bridge.nativeEntryPoint(target);
        Log.i("hook " + target.getDeclaringClass().getSimpleName() + "." + target.getName()
                + " entry " + Long.toHexString(before) + " -> " + Long.toHexString(after));
        hooker.bind(target, backup);
        try {
            Bridge.nativeDeoptimize(target);
        } catch (Throwable ignored) {
        }
        return backup;
    }

    final void bind(Method target, Method backup) {
        this.backup = backup;
        this.hasThis = !java.lang.reflect.Modifier.isStatic(target.getModifiers());
    }

    public final Object callback(Object[] args) {
        final Object self = hasThis && args.length > 0 ? args[0] : null;
        final int off = hasThis ? 1 : 0;
        try {
            Object r = before(self, args, off);
            if (r != PASS) {
                return r;
            }
            Object result = callOriginal(self, args, off);
            after(self, args, off, result);
            return result;
        } catch (Throwable t) {
            Log.e("hook callback failed: " + t);
            return null;
        }
    }

    protected Object before(Object self, Object[] args, int off) {
        return PASS;
    }

    protected void after(Object self, Object[] args, int off, Object result) {
    }

    /** 主动调用原方法（用于需要改写返回值的场景）。 */
    protected final Object callOriginal(Object self, Object[] args, int off) throws Throwable {
        return backup == null ? null : backup.invoke(self, tail(args, off));
    }

    private static Object[] tail(Object[] args, int off) {
        return off == 0 ? args : Arrays.copyOfRange(args, off, args.length);
    }
}
