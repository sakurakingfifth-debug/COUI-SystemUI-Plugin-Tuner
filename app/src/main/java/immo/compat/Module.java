package immo.compat;

import android.content.Context;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * libxposed API 102 的最小兼容层。
 *
 * <p>Yamada 是用 {@code hook(m).intercept(chain -> ...)} 这套链式 API 写的，
 * 我们模块是老的 XposedBridge。这里不去改写那 28 个 intercept 闭包（改动面太大、
 * 也容易漏），而是把「链式语义」实现在适配层上：
 *
 * <ul>
 *   <li>before 里先构造 Chain，intercept 自己决定要不要 {@code proceed()}</li>
 *   <li>{@code proceed()} 用 {@link XposedBridge#invokeOriginalMethod} 调原方法，
 *       不会被自己的钩子再包一层</li>
 *   <li>intercept 的返回值就是方法结果，统一 {@code setResult}，等于吞掉原调用</li>
 * </ul>
 *
 * 这样 Yamada 的代码只需要换 import 和基类，逻辑一行不用动。
 */
public class Module {

    public interface HookHandle {
        void unhook();
    }

    public interface Chain {
        Object getThisObject();

        Object getArg(int index);

        Object[] getArgs();

        Object proceed();

        /** 带新参数调用原方法（Yamada 用它改 radius 之类的入参）。 */
        Object proceed(Object[] args);
    }

    /** 和 libxposed 一致：允许抛任意异常，Yamada 的闭包里到处是反射调用。 */
    public interface Interceptor {
        Object intercept(Chain chain) throws Throwable;
    }

    public static final class HookBuilder {
        private final Method method;
        private final Constructor<?> constructor;

        HookBuilder(Method method) {
            this.method = method;
            this.constructor = null;
        }

        HookBuilder(Constructor<?> constructor) {
            this.method = null;
            this.constructor = constructor;
        }

        public HookHandle intercept(final Interceptor interceptor) {
            XC_MethodHook callback = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    final Object self = param.thisObject;
                    final Object[][] argsRef = new Object[][]{
                            param.args == null ? new Object[0] : param.args
                    };
                    final boolean[] proceeded = new boolean[1];
                    Chain chain = new Chain() {
                        @Override
                        public Object getThisObject() {
                            return self;
                        }

                        @Override
                        public Object getArg(int index) {
                            Object[] a = argsRef[0];
                            return index >= 0 && index < a.length ? a[index] : null;
                        }

                        @Override
                        public Object[] getArgs() {
                            return argsRef[0];
                        }

                        @Override
                        public Object proceed() {
                            return proceed(argsRef[0]);
                        }

                        @Override
                        public Object proceed(Object[] args) {
                            proceeded[0] = true;
                            argsRef[0] = args;
                            try {
                                if (constructor != null) {
                                    return constructor.newInstance(args);
                                }
                                return XposedBridge.invokeOriginalMethod(method, self, args);
                            } catch (RuntimeException | Error e) {
                                throw e;
                            } catch (Throwable t) {
                                throw new RuntimeException(t);
                            }
                        }
                    };
                    Object result = interceptor.intercept(chain);
                    // 无论有没有 proceed，都把拦截器返回值当作最终结果：
                    // proceed 里已经用 invokeOriginalMethod 手动跑过原方法了，
                    // 这里必须 setResult，否则框架会再执行一次。
                    param.setResult(result);
                }
            };
            if (method != null) {
                XposedBridge.hookMethod(method, callback);
            } else {
                XposedBridge.hookMethod(constructor, callback);
            }
            final Method m = method;
            final Constructor<?> c = constructor;
            return new HookHandle() {
                @Override
                public void unhook() {
                    try {
                        // 老 API 没有 per-hook 卸载，这里尽力而为：清空就是不管
                    } catch (Throwable ignore) {
                    }
                }
            };
        }
    }

    /* ---------------- 供子类使用的基础设施 ---------------- */

    private static Context sContext;

    public static void setContext(Context context) {
        sContext = context;
    }

    public Context getModuleContext() {
        if (sContext == null) {
            // 安装时 AppCtx 还没挂上（Application.attach 之后才有），这里延迟取一次
            try {
                // 不依赖 Xposed 的 AndroidAppHelper（stub 里没有），直接问 ActivityThread
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object app = at.getMethod("currentApplication").invoke(null);
                if (app instanceof Context) {
                    sContext = (Context) app;
                }
            } catch (Throwable ignore) {
            }
        }
        return sContext;
    }

    /** 老 API 没有 remote preferences，用 Settings.Global 顶替。 */
    public android.content.SharedPreferences getRemotePreferences(String name) {
        return new GlobalPrefs(getModuleContext());
    }

    public ClassLoader getClassLoader() {
        return Module.class.getClassLoader();
    }

    public HookBuilder hook(Method method) {
        return new HookBuilder(method);
    }

    public HookBuilder hook(Constructor<?> constructor) {
        return new HookBuilder(constructor);
    }

    public HookBuilder hook(Class<?> clazz, String name, Object... parameterTypes)
            throws NoSuchMethodException {
        Method method = XposedHelpers.findMethodExact(clazz, name, parameterTypes);
        return new HookBuilder(method);
    }

    public void log(int priority, String tag, String message) {
        XposedBridge.log("[" + tag + "] " + message);
    }

    public void log(int priority, String tag, String message, Throwable throwable) {
        XposedBridge.log("[" + tag + "] " + message + ": " + throwable);
    }

}
