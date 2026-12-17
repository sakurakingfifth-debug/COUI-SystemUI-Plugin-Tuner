package de.robv.android.xposed;

public final class XposedHelpers {

    public static Class<?> findClass(String className, ClassLoader classLoader) {
        return null;
    }

    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader classLoader,
                                                         String methodName,
                                                         Object... parameterTypesAndCallback) {
        return null;
    }

    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName,
                                                         Object... parameterTypesAndCallback) {
        return null;
    }

    public static Object getObjectField(Object obj, String fieldName) {
        return null;
    }

    public static void setIntField(Object obj, String fieldName, int value) {
    }

    public static Object callMethod(Object obj, String methodName, Object... args) {
        return null;
    }

    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) {
        return null;
    }

    public static boolean getBooleanField(Object obj, String fieldName) {
        return false;
    }

    public static void setFloatField(Object obj, String fieldName, float value) {
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
    }

    public static void setBooleanField(Object obj, String fieldName, boolean value) {
    }

    public static java.lang.reflect.Method findMethodExact(
            Class<?> clazz, String methodName, Object... parameterTypes) {
        return null;
    }

    public static java.lang.reflect.Method findMethodExact(
            String className, ClassLoader classLoader, String methodName, Object... parameterTypes) {
        return null;
    }

    public static XC_MethodHook.Unhook findAndHookConstructor(
            String className, ClassLoader classLoader, Object... parameterTypesAndCallback) {
        return null;
    }

    public static XC_MethodHook.Unhook findAndHookConstructor(
            Class<?> clazz, Object... parameterTypesAndCallback) {
        return null;
    }

    public static int getIntField(Object obj, String fieldName) {
        return 0;
    }

    public static long getLongField(Object obj, String fieldName) {
        return 0L;
    }

    public static float getFloatField(Object obj, String fieldName) {
        return 0f;
    }
}
