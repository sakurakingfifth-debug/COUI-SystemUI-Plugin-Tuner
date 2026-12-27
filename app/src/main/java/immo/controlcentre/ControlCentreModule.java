package immo.controlcentre;

import android.util.Log;

import de.robv.android.xposed.XposedBridge;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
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
     * 当前可见的页面是否是自定义控制中心。大时钟 Hook 用它把自己的通知中心版式限定在通知页，
     * 避免头部下移等偏移串到控制中心磁贴页。
     */
    public static boolean isControlCenterVisible() {
        ControlCentreModule module = sInstance;
        if (module == null) return false;
        try {
            for (PanelSession session : module.sessions.values()) {
                if (session != null && session.isControlCenterVisible()) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    /** 控制中心页是否已成为面板容器中唯一显示的前台页。 */
    public static boolean isControlCenterForeground() {
        ControlCentreModule module = sInstance;
        if (module == null) return false;
        try {
            for (PanelSession session : module.sessions.values()) {
                if (session != null && session.isControlCenterForeground()) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    /** 控制中心是否仍真正遮住通知页（尚未开始淡出或横向滑出返回通知页）。 */
    public static boolean isControlCenterMaskingNotification() {
        ControlCentreModule module = sInstance;
        if (module == null) return false;
        try {
            for (PanelSession session : module.sessions.values()) {
                if (session != null && session.isControlCenterMaskingNotification()) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    /** 控制中心根页是否正在纵向缩小/淡出，用于避免大时钟提前叠到退场控件上。 */
    public static boolean isControlCenterFadingVertically() {
        ControlCentreModule module = sInstance;
        if (module == null) return false;
        try {
            for (PanelSession session : module.sessions.values()) {
                if (session != null && session.isControlCenterFadingVertically()) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    /** 控制中心是否仍占屏幕任一部分，用于无快照返程时避免实时时钟叠到尚未完全滑出的磁贴上。 */
    public static boolean isControlCenterOnScreen() {
        ControlCentreModule module = sInstance;
        if (module == null) return false;
        try {
            for (PanelSession session : module.sessions.values()) {
                if (session != null && session.isControlCenterOnScreen()) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    /** 通知页当前的横向位移；大时钟天然继承它，独立定位的日期也叠加同一值以同步滑入/滑出。 */
    public static float notificationPageTranslationX() {
        ControlCentreModule module = sInstance;
        if (module == null) return 0f;
        try {
            for (PanelSession session : module.sessions.values()) {
                if (session != null) return session.notificationPageTranslationX();
            }
        } catch (RuntimeException ignored) {
        }
        return 0f;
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

    /**
     * 44.6：蓝牙/WLAN/热点等原生二级面板沿用旧版分离高度（396dp/348dp），竖屏高度偏矮、
     * 部分条目被底部“更多设置”遮住；横屏原生宽度仅360dp。OplusQSDetail.updateLayoutFrame
     * 是原生设置 mDetailFrame LayoutParams 的统一出口，在其后按当前方向覆盖尺寸：
     *   竖屏：宽度保持系统大卡1104px，高度对齐原生媒体展开卡（屏幕高-224dp≈1988px）；
     *   横屏：宽度对齐原生媒体dialog资源580dp≈2030px，高度保持系统可用高（屏高-48dp）。
     * 同步 mAdapterVerticalHeight/LandscapeHeight，避免 ADAPTIVE 的延迟 Runnable 把高度改回旧值。
     */
    private static void installDetailSizeOverride(ClassLoader loader) {
        try {
            Class<?> detail = loader.loadClass("com.oplus.systemui.qs.detail.OplusQSDetail");
            Class<?> dialogHeight = loader.loadClass(
                    "com.oplus.systemui.common.dialog.OplusQSDetailDialogProvider$DialogHeight");
            Method update = detail.getDeclaredMethod("updateLayoutFrame", dialogHeight);
            Field frameField = detail.getDeclaredField("mDetailFrame");
            Field verticalField = detail.getDeclaredField("mAdapterVerticalHeight");
            Field landscapeField = detail.getDeclaredField("mAdapterLandscapeHeight");
            Field wrapField = detail.getDeclaredField("mChangeTypeAndWrapHeight");
            frameField.setAccessible(true);
            verticalField.setAccessible(true);
            landscapeField.setAccessible(true);
            wrapField.setAccessible(true);
            XposedBridge.hookMethod(update, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object self = param.thisObject;
                        Object frameValue = frameField.get(self);
                        if (!(frameValue instanceof View frame)) return;
                        trackDetailVisibility(frame);
                        if (!adjustableTilesEnabled(frame)) return;
                        android.view.ViewGroup.LayoutParams raw = frame.getLayoutParams();
                        if (!(raw instanceof android.widget.LinearLayout.LayoutParams lp)) return;
                        int[] target = detailSizeTarget(frame);
                        lp.width = target[0];
                        lp.height = target[1];
                        // 横屏原代码仅清左/右margin；竖屏保留原生24dp左右margin，宽与父内容宽度吻合。
                        verticalField.setInt(self, target[1]);
                        landscapeField.setInt(self, target[1]);
                        wrapField.setBoolean(self, false);
                        frame.setLayoutParams(lp);
                        XposedBridge.log("[ControlCentreGrid] detail size override "
                                + (target[2] == 1 ? "landscape " : "portrait ") + target[0] + "x" + target[1]);
                    } catch (Throwable error) {
                        XposedBridge.log("[ControlCentreGrid] detail size override failed: " + error);
                    }
                }
            });
            XposedBridge.log("[ControlCentreGrid] detail size override installed");
        } catch (Throwable error) {
            XposedBridge.log("[ControlCentreGrid] detail size override unavailable: " + error);
        }
    }

    /** @return {width, height, landscape(0/1)} in physical pixels for the current orientation. */
    private static int[] detailSizeTarget(View anyView) {
        android.util.DisplayMetrics dm = anyView.getResources().getDisplayMetrics();
        boolean land = anyView.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        if (land) {
            return new int[]{Math.min(dm.widthPixels - Math.round(20f * dm.density),
                    Math.round(580f * dm.density)),
                    dm.heightPixels - Math.round(48f * dm.density), 1};
        }
        return new int[]{dm.widthPixels - Math.round(48f * dm.density),
                dm.heightPixels - Math.round(224f * dm.density), 0};
    }

    private static void resizeViewDialogDetail(View frame) {
        if (frame == null || !frame.isShown()) return;
        // 二级面板尺寸优化只服务于可调整磁贴网格。关闭该功能时必须让ColorOS走原生
        // ViewDialog 尺寸/内容；否则原版面板被强制拉到1104×1988（横屏2030×1104），
        // 原生头尾和列表会超出自身容器，出现空白半透明大卡、标题/按钮消失或内容被裁。
        if (!adjustableTilesEnabled(frame)) return;
        if (isInterconnectDetail(frame)) return;
        android.view.ViewGroup.LayoutParams raw = frame.getLayoutParams();
        if (!(raw instanceof android.view.ViewGroup.MarginLayoutParams)) return;
        int[] target = detailSizeTarget(frame);
        if (raw.width == target[0] && raw.height == target[1]) return;
        raw.width = target[0];
        raw.height = target[1];
        frame.setLayoutParams(raw);
        XposedBridge.log("[ControlCentreGrid] ViewDialog detail resized "
                + (target[2] == 1 ? "landscape " : "portrait ") + target[0] + "x" + target[1]
                + " id=0x" + Integer.toHexString(frame.getId()));
    }

    /** OPPO互传详情使用独立的内容/动画，保持系统默认尺寸，其余详情继续用放大布局。 */
    private static boolean isInterconnectDetail(View frame) {
        // 互传把原生内容放在 SurfaceView(RemoteViews/内嵌Surface)里；蓝牙、WLAN、
        // 热点等普通详情是本地TextView/列表，没有SurfaceView。标题文本不在View树中，
        // 所以必须按内容载体区分，不能等文本扫描。
        int inlineId = frame.getResources().getIdentifier(
                "sysui_inline_surfaceview", "id", "com.android.systemui");
        boolean bySurface = inlineId != 0 && containsViewId(frame, inlineId);
        // 两类详情底层都用内嵌Surface；区别是互传把整页交给Surface承载，View树里
        // 除底栏“更多设置”外没有本地文字；蓝牙/WLAN等有标题、设备名、状态等多项本地TextView。
        return bySurface && countTextViews(frame) <= 3;
    }

    private static int countTextViews(View view) {
        int n = view instanceof android.widget.TextView ? 1 : 0;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) n += countTextViews(g.getChildAt(i));
        }
        return n;
    }

    private static boolean containsViewId(View view, int id) {
        if (view instanceof android.view.SurfaceView && view.getId() == id) return true;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (containsViewId(group.getChildAt(i), id)) return true;
        }
        return false;
    }

    private static boolean containsText(View view, String first, String second) {
        if (view instanceof android.widget.TextView) {
            CharSequence text = ((android.widget.TextView) view).getText();
            if (text != null) {
                String value = text.toString();
                if (value.contains(first) || second != null && value.contains(second)) return true;
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), first, second)) return true;
            }
        }
        return false;
    }

    private static boolean adjustableTilesEnabled(View anyView) {
        try {
            return android.provider.Settings.Global.getInt(anyView.getContext().getContentResolver(),
                    "fct_cc_enabled", 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final WeakHashMap<View, Boolean> sDetailSizeWatchers = new WeakHashMap<>();
    /** 当前可能承载磁贴二级页的视图；是否正在显示以其真实附着/可见状态为准，不依赖固定时长。 */
    private static final WeakHashMap<View, Boolean> sDetailVisibilityCandidates = new WeakHashMap<>();
    private static volatile boolean sLastReportedDetailVisible;

    private static void trackDetailVisibility(View candidate) {
        if (candidate == null) return;
        synchronized (sDetailVisibilityCandidates) {
            sDetailVisibilityCandidates.put(candidate, Boolean.TRUE);
        }
    }

    /**
     * 是否有任意磁贴二级页正在显示。ColorOS 17 的蓝牙、WLAN、互传等使用 ViewDialog，
     * 其余旧式磁贴详情走 OplusQSDetail；两个入口的容器视图都会登记到这里。只读取视图树
     * 的真实可见性，详情打开动画第一帧即生效，关闭/移除后立即解除，不用固定延时猜测。
     */
    public static boolean isDetailPageVisible() {
        boolean visible = false;
        synchronized (sDetailVisibilityCandidates) {
            for (View candidate : sDetailVisibilityCandidates.keySet()) {
                if (candidate != null && candidate.isAttachedToWindow() && candidate.isShown()
                        && candidate.getWindowVisibility() == View.VISIBLE) {
                    visible = true;
                    break;
                }
            }
        }
        if (visible != sLastReportedDetailVisible) {
            sLastReportedDetailVisible = visible;
            XposedBridge.log("[ControlCentreGrid] tile detail visible=" + visible);
        }
        return visible;
    }

    /**
     * ColorOS 17 的蓝牙/WLAN/热点使用新的 ViewDialog：detail_container是普通LinearLayout，
     * 不再调用旧OplusQSDetail.updateLayoutFrame。ViewDialogContentBinder.bind会绑定每次显示的
     * 内容视图；在其视图树预绘制阶段查找detail_container并按方向覆盖尺寸，下一帧原生重排，
     * 内容区weight自动填充新增高度，标题/底部按钮仍由原生布局管理。
     */
    private static void watchViewDialogContent(View observed) {
        if (observed == null) return;
        trackDetailVisibility(observed);
        synchronized (sDetailSizeWatchers) {
            if (sDetailSizeWatchers.containsKey(observed)) return;
            sDetailSizeWatchers.put(observed, Boolean.TRUE);
        }
        observed.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                try {
                    View root = observed.getRootView();
                    if (root != null) resizeViewDialogDetail(root.findViewById(0x7f0a0413));
                } catch (Throwable error) {
                    XposedBridge.log("[ControlCentreGrid] ViewDialog resize failed: " + error);
                }
                return true;
            }
        });
    }

    private static void installViewDialogSizeWatcher(ClassLoader loader) {
        try {
            Method[] containerMethods = loader.loadClass(
                    "com.oplus.systemui.viewdialog.ui.binder.ViewDialogContainerBinder")
                    .getDeclaredMethods();
            Method[] contentMethods = loader.loadClass(
                    "com.oplus.systemui.viewdialog.ui.binder.ViewDialogContentBinder")
                    .getDeclaredMethods();
            int attached = 0;
            for (Method candidate : containerMethods) {
                if (!"bind".equals(candidate.getName()) || candidate.getParameterTypes().length == 0
                        || !View.class.isAssignableFrom(candidate.getParameterTypes()[0])) continue;
                XposedBridge.hookMethod(candidate, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args[0] instanceof View) watchViewDialogContent((View) param.args[0]);
                    }
                });
                attached++;
            }
            for (Method candidate : contentMethods) {
                if (!"bind".equals(candidate.getName()) || candidate.getParameterTypes().length == 0
                        || !View.class.isAssignableFrom(candidate.getParameterTypes()[0])) continue;
                XposedBridge.hookMethod(candidate, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args[0] instanceof View) watchViewDialogContent((View) param.args[0]);
                    }
                });
                attached++;
            }
            XposedBridge.log("[ControlCentreGrid] ViewDialog size watcher installed on " + attached + " bind methods");
        } catch (Throwable error) {
            XposedBridge.log("[ControlCentreGrid] ViewDialog size watcher unavailable: " + error);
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
            installDetailSizeOverride(loader);
            installViewDialogSizeWatcher(loader);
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
