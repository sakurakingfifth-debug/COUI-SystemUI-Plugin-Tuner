package com.sakur.fluidcloud.zygisk;

import java.lang.reflect.Method;

/**
 * LSPlant 的 hooker 只要求一个 {@code Object callback(Object[] args)}。
 * 约定：实例方法 args[0] 是 this，之后是形参（静态方法没有 this）。
 */
public final class Bridge {

    public static native boolean nativeInit();

    public static native Method nativeHook(Method target, Object hooker, Method callback);

    /** 钩完之后强制去优化，避免目标已被 AOT/JIT 编译导致钩子不生效。 */
    public static native boolean nativeDeoptimize(Method target);

    /** 读取方法的 quick 入口地址，仅用于排查钩子是否真的写进去了。 */
    public static native long nativeEntryPoint(Method target);

    /** 全局去优化：让已 AOT/JIT 的调用方重新走方法入口，钩子才会被调用。 */
    public static native boolean nativeDeoptimizeAll();
}
