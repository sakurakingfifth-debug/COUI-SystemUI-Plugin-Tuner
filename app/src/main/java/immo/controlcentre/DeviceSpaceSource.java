package immo.controlcentre;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;

/**
 * ColorOS 独立控制中心的「设备空间」是 QsPanelPlugin(innerFake_device)，不属于普通
 * personal/other TileViewModel。自定义网格必须把它作为原生 widget 找回，否则开启可调整磁贴后
 * 它虽仍在原生“点击开关添加”目录中，面板里的设备卡片却全部消失。
 *
 * 这里直接驱动系统已经连接、已注入 IHostAbility 的同一个插件实例：onCreateView 把真正的
 * 设备空间面板（原生设备卡片/电量环/点击事件全部由插件自己负责）挂到自定义 TileView 中。
 */
final class DeviceSpaceSource implements TileSource {
    static final String ID = "innerFake_device";
    private static final String PLUGIN_SPAN = "com.android.systemui.plugins.qs.SpanSizeInPlugin";

    private final Context context;
    private Consumer<State> observer;
    private Object cachedPlugin;
    private Object size2x1;
    private Method setListening;
    private Method setNewSize;
    private Method setQsExpansion;
    private Field panelField;
    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout hostView;
    private int attachAttempts;
    private final Runnable ensureAttached = new Runnable() {
        @Override public void run() {
            // 注意：部分 ColorOS 版本 onPreDraw 时 root.isShown() 为 false，grid不会调用
            // source.start()，因此不能把 observer!=null 当作运行条件；宿主创建即启动看门狗。
            if (hostView == null || cachedPlugin == null) return;
            Object panel = null;
            try { panel = panelField.get(cachedPlugin); }
            catch (ReflectiveOperationException | RuntimeException ignored) {}
            // 插件是进程单例。系统随后可能在原生宿主重建并替换 _devicesPanel；此时旧宿主里
            // 仍有已废弃的壳，只看 host.getChildCount 会误判。必须比较插件当前真正的面板实例。
            boolean live = panel instanceof View && ((View) panel).getParent() == hostView
                    && ((View) panel).isAttachedToWindow();
            if (!live && attachAttempts < 35) {
                attachAttempts++;
                attachPlugin(hostView, TileLayout.Span.FULL_WIDE);
            }
            if (attachAttempts < 35) main.postDelayed(this, 400L);
        }
    };

    DeviceSpaceSource(Context context) {
        this.context = context;
    }

    @Override public String id() { return ID; }
    @Override public TileLayout.Span defaultSize() { return TileLayout.Span.FULL_WIDE; }
    @Override public TileLayout.Span allowedSize(TileLayout.Span proposed) {
        return TileLayout.Span.FULL_WIDE;
    }
    @Override public List<TileLayout.Span> resizeSizes() {
        return List.of(TileLayout.Span.FULL_WIDE);
    }
    @Override public boolean removable() { return false; }
    @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
    @Override public boolean reuseViewOnResize() { return true; }

    @Override public void start(Consumer<State> observer) {
        this.observer = observer;
        // 状态只用于外层无障碍/编辑态占位；真实设备信息由原生插件绘制和更新。
        observer.accept(new State("设备空间", "", null, "", 0xff2f80ed, 2, false, false));
        Object plugin = resolvePlugin();
        if (plugin != null && setListening != null) {
            try { setListening.invoke(plugin, true); }
            catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to start device-space plugin listening", error);
            }
        }
        if (hostView != null) {
            main.removeCallbacks(ensureAttached);
            main.postDelayed(ensureAttached, 400L);
        }
    }

    @Override public void stop() {
        observer = null;
        main.removeCallbacks(ensureAttached);
        Object plugin = cachedPlugin;
        if (plugin != null && setListening != null) {
            try { setListening.invoke(plugin, false); }
            catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to stop device-space plugin listening", error);
            }
        }
    }

    private Object resolvePlugin() {
        Object current = ControlCentreModule.deviceSpacePlugin();
        if (current == null) return cachedPlugin;
        if (current != cachedPlugin) {
            try {
                Class<?> pluginClass = current.getClass();
                setListening = pluginClass.getMethod("setListening", boolean.class);
                setNewSize = pluginClass.getMethod("setNewSize",
                        pluginClass.getClassLoader().loadClass(PLUGIN_SPAN));
                setQsExpansion = pluginClass.getMethod("setQsExpansion", float.class);
                panelField = pluginClass.getDeclaredField("_devicesPanel");
                panelField.setAccessible(true);
                Class<?> spanClass = pluginClass.getClassLoader().loadClass(PLUGIN_SPAN);
                Constructor<?> constructor = spanClass.getConstructor(int.class, int.class);
                size2x1 = constructor.newInstance(2, 1);
                cachedPlugin = current;
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Device-space plugin contract unavailable", error);
            }
        }
        return cachedPlugin;
    }

    @Override public View createView(TileLayout.Span span) {
        Object plugin = resolvePlugin();
        if (plugin == null || setNewSize == null) {
            Log.w(ControlCentreModule.TAG, "Device-space plugin is not connected yet");
            return null;
        }
        try {
            FrameLayout host = new FrameLayout(context);
            host.setClipChildren(false);
            host.setClipToPadding(false);
            // 独立通知/控制中心使用 separate 面板；确保原插件只向这一个宿主挂载。
            hostView = host;
            attachPlugin(host, span);
            attachAttempts = 0;
            main.removeCallbacks(ensureAttached);
            main.postDelayed(ensureAttached, 400L);
            return host;
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to create native device-space panel", error);
            return null;
        }
    }

    private void attachPlugin(FrameLayout host, TileLayout.Span span) {
        try {
            Object plugin = cachedPlugin;
            if (plugin == null) return;
            Class<?> spanClass = plugin.getClass().getClassLoader().loadClass(PLUGIN_SPAN);
            Object size = spanClass.getConstructor(int.class, int.class)
                    .newInstance(span.columns(), span.rows());
            Bundle extras = new Bundle();
            // ColorOS 独立 QS 的原生调用：span4×1 + device_mode_key=1（separate 面板）。
            // 传0会落入旧 classic 面板，不仅外观不同也无法接收独立面板的数据。
            extras.putInt("device_mode_key", 1);
            Method onCreateView = plugin.getClass().getMethod("onCreateView",
                    android.view.ViewGroup.class, spanClass, Bundle.class);
            onCreateView.invoke(plugin, host, size, extras);
            if (setQsExpansion != null) setQsExpansion.invoke(plugin, 1.0f);
            Object sizes = plugin.getClass().getMethod("getAllValidSize").invoke(plugin);
            Log.i(ControlCentreModule.TAG, "Device-space native panel attached span="
                    + span.columns() + "x" + span.rows() + " children=" + host.getChildCount()
                    + " attempt=" + attachAttempts + " validSizes=" + sizes);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to attach native device-space panel", error);
        }
    }

    @Override public void resizeView(View view, TileLayout.Span span) {
        Object plugin = resolvePlugin();
        if (plugin == null || setNewSize == null) return;
        try {
            Class<?> spanClass = plugin.getClass().getClassLoader().loadClass(PLUGIN_SPAN);
            Object size = spanClass.getConstructor(int.class, int.class)
                    .newInstance(span.columns(), span.rows());
            setNewSize.invoke(plugin, size);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to resize native device-space panel", error);
        }
    }

    // Host本身由该源持有到下次创建；插件是进程级单例，销毁动作由插件下一次 onCreateView负责。
    @Override public void updateView(View view) {}
    @Override public void releaseView(View view) {}
}
