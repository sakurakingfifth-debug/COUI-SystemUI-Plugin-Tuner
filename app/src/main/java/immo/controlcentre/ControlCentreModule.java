package immo.controlcentre;

import android.util.Log;

import de.robv.android.xposed.XposedBridge;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import immo.compat.Module.HookHandle;
import immo.compat.Module;
import de.robv.android.xposed.XC_MethodHook;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

public final class ControlCentreModule extends Module {
    static final String TAG = "ControlCentreGrid";
    private static final String HOST = "com.android.systemui";
    private final WeakHashMap<FrameLayout, PanelSession> sessions = new WeakHashMap<>();
    private ClassLoader panelLoader;
    private volatile boolean retiring;

    private static ControlCentreModule sInstance;
    private static volatile Object sDeviceSpacePlugin;

    static Object deviceSpacePlugin() {
        return sDeviceSpacePlugin;
    }

    /**
     * 独立通知/控制中心模式把「设备空间」作为 QsPanelPlugin 注入（innerFake_device），
     * 它不在 personal/other 的 TileViewModel 列表里，所以旧自定义网格从未看见这张卡片。
     * 捕获已经注入 hostAbility 的系统插件实例，让 TileGrid 里的设备空间源复用真正的原生面板。
     */
    private static void installDeviceSpacePluginCapture(ClassLoader loader) {
        try {
            Class<?> scanner = loader.loadClass("com.oplus.systemui.separate.OplusPanelPluginScanner");
            Method connected = null;
            for (Method candidate : scanner.getDeclaredMethods()) {
                if (candidate.getName().equals("onPluginConnected")
                        && candidate.getParameterTypes().length == 2) {
                    connected = candidate;
                    break;
                }
            }
            if (connected == null) {
                XposedBridge.log("[ControlCentreGrid] device-space plugin callback not found");
                return;
            }
            XposedBridge.hookMethod(connected, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object plugin = param.args[0];
                        Object spec = plugin.getClass().getMethod("getSpec").invoke(plugin);
                        if ("innerFake_device".equals(spec)) {
                            sDeviceSpacePlugin = plugin;
                            XposedBridge.log("[ControlCentreGrid] device-space plugin captured: " + plugin);
                        }
                    } catch (Throwable error) {
                        XposedBridge.log("[ControlCentreGrid] device-space plugin capture failed: " + error);
                    }
                }
            });
        } catch (Throwable error) {
            XposedBridge.log("[ControlCentreGrid] device-space plugin capture unavailable: " + error);
        }
    }
    /**
     * 系统二级页的 DetailAdapter.turnOnSwitchWhenAttach() 可能固定返回 true（实测蓝牙、WLAN），
     * 从关闭态打开页面时系统会顺手开启开关。自定义大磁贴的主体点击必须只开页、不改状态；
     * 只对紧接着产生的一次页面附着做一次性抑制，圆盘主点击和原生小磁贴入口完全不变。
     */
    private static volatile long sSuppressDetailAutoEnableUntil;
    private static final long DETAIL_BODY_AUTO_ENABLE_GUARD_MS = 3000L;

    static void armBodyDetailNoAutoEnable(String tileId) {
        sSuppressDetailAutoEnableUntil =
                SystemClock.elapsedRealtime() + DETAIL_BODY_AUTO_ENABLE_GUARD_MS;
    }

    private static boolean consumeBodyDetailNoAutoEnable() {
        long until = sSuppressDetailAutoEnableUntil;
        if (until == 0L) return false;
        sSuppressDetailAutoEnableUntil = 0L;
        if (SystemClock.elapsedRealtime() > until) return false;
        XposedBridge.log("[ControlCentreGrid] body click opened detail: skip turnOnSwitchWhenAttach");
        return true;
    }

    private static void installDetailAutoEnableGuard(ClassLoader loader) {
        try {
            Class<?> header = loader.loadClass(
                    "com.oplus.systemui.qs.detail.viewmodel.QSDetailHeaderViewModel");
            Method turnOn = header.getMethod("turnOnSwitchWhenAttach");
            XposedBridge.hookMethod(turnOn, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.getResult())
                            && consumeBodyDetailNoAutoEnable()) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            });
            XposedBridge.log("[ControlCentreGrid] detail auto-enable guard installed");
        } catch (Throwable error) {
            XposedBridge.log("[ControlCentreGrid] detail auto-enable guard unavailable: " + error);
        }
    }

    /** 供主模块在 SystemUI 进程里调用。重复调用是安全的（只装一次）。 */
    public static synchronized void install(ClassLoader loader, android.content.Context context) {
        if (sInstance != null) {
            return;
        }
        ControlCentreModule module = new ControlCentreModule();
        if (context != null) {
            Module.setContext(context);
        }
        try {
            module.installPanel(loader);
            sInstance = module;
        } catch (Throwable t) {
            XposedBridge.log("[ControlCentreGrid] install failed: " + t);
        }
    }

    private static <T> T onMain(Callable<T> work) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return work.call();
        FutureTask<T> task = new FutureTask<>(work);
        if (!new Handler(Looper.getMainLooper()).post(task)) {
            throw new IllegalStateException("SystemUI main thread is unavailable");
        }
        return task.get();
    }

    private PanelSession.Api installPanel(ClassLoader loader) {
        panelLoader = loader;
        List<HookHandle> hooks = new ArrayList<>();
        String stage = "resolving ColorOS classes and members";
        try {
            PanelSession.Api api = new PanelSession.Api(loader);
            installDetailAutoEnableGuard(loader);
            installDeviceSpacePluginCapture(loader);
            Method attach = api.controller.getDeclaredMethod("onViewAttached");
            Method detach = api.controller.getDeclaredMethod("onViewDetached");
            Method expand = api.controller.getDeclaredMethod("updatePanelExpanded", boolean.class);
            stage = "registering animation hooks";
            api.animation.install(this, this::swipeSession, hooks);
            api.widgets.install(this, hooks);
            stage = "registering page gesture hooks";
            installGridPaging(loader, hooks);
            stage = "registering editor and panel lifecycle hooks";
            hooks.add(hook(attach).intercept(chain -> {
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                return result;
            }));
            hooks.add(hook(expand).intercept(chain -> {
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                try {
                    PanelSession session = sessions.get(api.root.get(chain.getThisObject()));
                    if (session != null && !(boolean) chain.getArg(0)) session.resetPageWhenCollapsed();
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.WARN, TAG, "Unable to reset the grid page", error);
                }
                return result;
            }));
            hooks.add(hook(detach).intercept(chain -> {
                try {
                    FrameLayout root = (FrameLayout) api.root.get(chain.getThisObject());
                    PanelSession session = sessions.remove(root);
                    if (session != null) session.close();
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.WARN, TAG, "Unable to detach grid", error);
                }
                return chain.proceed();
            }));
            log(Log.INFO, TAG, "Control centre hooks installed");
            return api;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            for (int i = hooks.size() - 1; i >= 0; i--) hooks.get(i).unhook();
            String message = "Unsupported control centre contract while " + stage;
            // LSPosed's tagged summary and logcat's exception can be collected separately.
            log(Log.WARN, TAG, message + ": " + error);
            Log.w(TAG, message, error);
            return null;
        }
    }

    private void installGridPaging(ClassLoader loader, List<HookHandle> hooks) throws ReflectiveOperationException {
        for (String name : new String[]{"com.oplus.systemui.plugins.qs.OplusQSRootView",
                "com.oplus.systemui.separate.OplusPanelViewPager"}) {
            Method intercept = loader.loadClass(name).getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hooks.add(hook(intercept).intercept(chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                for (PanelSession session : sessions.values()) {
                    if (session.wantsGridSwipe(chain.getThisObject(), event)) return false;
                }
                return chain.proceed();
            }));
        }
        try {
            Class<?> handler = loader.loadClass(
                    "com.oplus.systemui.separate.OplusPanelViewPagerController$TouchHandler");
            Method intercept = handler.getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hooks.add(hook(intercept).intercept(chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                // The pager also invokes this handler directly when routing to the QS page.
                for (PanelSession session : sessions.values()) {
                    if (session.wantsGridSwipe(event)) return false;
                }
                return chain.proceed();
            }));
        } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
            // Older pagers route through the view interceptors above.
        }
    }

    private void ensureSession(PanelSession.Api api, Object controller) {
        if (retiring) return;
        try {
            FrameLayout root = (FrameLayout) api.root.get(controller);
            if (root.isAttachedToWindow() && !sessions.containsKey(root)) {
                sessions.put(root, new PanelSession(api, controller, root,
                        getRemotePreferences("panel_settings")));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.WARN, TAG, "Unable to attach grid", error);
        }
    }

    private PanelSession swipeSession(Object owner) {
        for (PanelSession session : sessions.values()) {
            if (session.hasSwipeTargets(owner)) return session;
        }
        return null;
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
