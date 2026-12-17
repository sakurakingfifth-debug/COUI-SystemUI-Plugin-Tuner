package de.robv.android.xposed;

import java.lang.reflect.Member;

public final class XposedBridge {

    public static void log(String text) {
    }

    public static void log(Throwable t) {
    }

    public static XC_MethodHook.Unhook hookMethod(Member method, XC_MethodHook callback) {
        return null;
    }

    public static java.util.Set<XC_MethodHook.Unhook> hookAllMethods(
            Class<?> clazz, String methodName, XC_MethodHook callback) {
        return null;
    }

    public static java.util.Set<XC_MethodHook.Unhook> hookAllConstructors(
            Class<?> clazz, XC_MethodHook callback) {
        return null;
    }

    public static Object invokeOriginalMethod(java.lang.reflect.Member method, Object thisObject, Object[] args)
            throws Throwable {
        return null;
    }
}
