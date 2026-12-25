package immo.controlcentre;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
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
    private String lastAlignment;
    private View lastNativeRow;
    /** 仅记录由本模块隐藏的原生设备卡，数据恢复为可用时据此还原，不碰原生自己隐藏的卡。 */
    private final IdentityHashMap<View, String> hiddenUnavailable = new IdentityHashMap<>();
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
            alignNativeRow();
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

    /**
     * 原生插件按自己的横向分页间距排四个圆卡：本机是宽217、步长266，整行到1015px；
     * 自定义网格同一行只有990px（4列，每列216px，列距42px，步长258px），所以第四张
     * 会越过TileView右边界并被父容器裁掉25px。这里不重画、不改面板内部任何布局代码，
     * 在官方 row_layout 的直接子卡上贴合当前网格的4列：竖屏单元216px时横向217→216；
     * 横屏4列半行单元200px时自然217×216等比缩到200×200。左右/上下都居中贴列，
     * 电量环保持正圆，大小与同一行的其它1×1磁贴一致。
     * 每400ms复核（也覆盖原生重建新panel后的新子卡），数据变化/重排后自动重新贴合。
     */
    private void alignNativeRow() {
        try {
            FrameLayout host = hostView;
            if (host == null || cachedPlugin == null || panelField == null) return;
            Object current = panelField.get(cachedPlugin);
            if (!(current instanceof View) || ((View) current).getParent() != host) return;
            android.view.ViewGroup recycler = findRecycler((View) current);
            if (recycler == null || recycler.getChildCount() == 0) return;
            View rowView = recycler.getChildAt(0);
            if (!(rowView instanceof android.view.ViewGroup)) return;
            android.view.ViewGroup row = (android.view.ViewGroup) rowView;
            if (row != lastNativeRow) {
                lastNativeRow = row;
                hiddenUnavailable.clear();
            }
            // 原生“设备空间”可能保留上次配对但当前已不可用的设备（卡片副标题“未发现”）。
            // 名称、连接态和发现逻辑仍全部由原生插件决定；这里只在该原生卡为不可用态时
            // 把它从自定义网格隐藏，并记住所有权。若原生稍后把它更新为可用/已连接，恢复显示。
            boolean visibilityChanged = false;
            for (int i = 0; i < row.getChildCount(); i++) {
                View card = row.getChildAt(i);
                boolean hiddenByUs = hiddenUnavailable.containsKey(card);
                if (card.getVisibility() != View.VISIBLE && !hiddenByUs) continue;
                String unavailable = unavailableCardText(card);
                if (unavailable != null) {
                    if (!hiddenByUs) {
                        hiddenUnavailable.put(card, unavailable);
                        Log.i(ControlCentreModule.TAG, "DeviceSpace hiding unavailable native card: "
                                + unavailable);
                    }
                    if (card.getVisibility() != View.GONE) {
                        card.setVisibility(View.GONE);
                        visibilityChanged = true;
                    }
                } else if (hiddenByUs) {
                    hiddenUnavailable.remove(card);
                    if (card.getVisibility() == View.GONE) {
                        card.setVisibility(View.VISIBLE);
                        visibilityChanged = true;
                        Log.i(ControlCentreModule.TAG,
                                "DeviceSpace showing native card again: it is available");
                    }
                }
            }
            // 原生可能重建行或回收卡片；清掉已不在本行内的所有权记录。
            if (!hiddenUnavailable.isEmpty()) {
                java.util.Iterator<View> iterator = hiddenUnavailable.keySet().iterator();
                while (iterator.hasNext()) {
                    if (iterator.next().getParent() != row) iterator.remove();
                }
            }
            if (visibilityChanged) {
                row.requestLayout();
                recycler.requestLayout();
                host.requestLayout();
                return;
            }
            java.util.ArrayList<View> cards = new java.util.ArrayList<>();
            int repaired = 0;
            for (int i = 0; i < row.getChildCount(); i++) {
                View card = row.getChildAt(i);
                if (card.getVisibility() != View.VISIBLE) continue;
                if (card.getWidth() <= 0 && card.getHeight() > 0) {
                    // ColorOS 插件有时把已填充的 SquareDeviceCardView 留在入场动画的起始宽度0px，
                    // 原生行因此只剩空壳、旧对齐也因无法取比例而跳过。卡片的自然高度就是其方形边长；
                    // 这里只把错误的0宽恢复为正方形固有宽度，随后由下面既有四列归一化缩放到网格单元。
                    android.view.ViewGroup.LayoutParams lp = card.getLayoutParams();
                    if (lp != null && lp.width <= 0) {
                        lp.width = card.getHeight();
                        card.setLayoutParams(lp);
                        repaired++;
                    }
                } else if (card.getWidth() > 0) {
                    cards.add(card);
                }
            }
            if (repaired > 0) {
                Log.i(ControlCentreModule.TAG, "DeviceSpace repaired zero-width native cards count="
                        + repaired + " natural=" + row.getChildAt(0).getHeight() + " host="
                        + host.getWidth() + "x" + host.getHeight());
                row.requestLayout();
                recycler.requestLayout();
                host.requestLayout();
                return;
            }
            if (cards.isEmpty()) return;
            cards.sort(java.util.Comparator.comparingInt(View::getLeft));
            int hostWidth = host.getWidth();
            int hostHeight = host.getHeight();
            if (hostWidth <= 0 || hostHeight <= 0) return;
            int gap = Math.round(12f * context.getResources().getDisplayMetrics().density);
            int cell = (hostWidth - gap * 3) / 4;
            if (cell <= 0) return;
            int pitch = cell + gap;
            StringBuilder signature = new StringBuilder("host=").append(hostWidth).append(" cell=").append(cell);
            for (int i = 0; i < cards.size() && i < 4; i++) {
                View card = cards.get(i);
                int naturalLeft = card.getLeft();
                int naturalWidth = card.getWidth();
                int naturalTop = card.getTop();
                int naturalHeight = card.getHeight();
                if (naturalHeight <= 0) continue;
                int targetLeft = i * pitch;
                card.setPivotX(0f);
                card.setPivotY(0f);
                card.setScaleX(cell / (float) naturalWidth);
                card.setScaleY(cell / (float) naturalHeight);
                card.setTranslationX(targetLeft - naturalLeft);
                card.setTranslationY((hostHeight - cell) / 2f - naturalTop);
                signature.append(" [").append(i).append(':').append(naturalLeft).append('+')
                        .append(naturalWidth).append('x').append(naturalHeight).append("->")
                        .append(targetLeft).append('+').append(cell).append(']');
            }
            String sig = signature.toString();
            if (!sig.equals(lastAlignment)) {
                lastAlignment = sig;
                Log.i(ControlCentreModule.TAG, "DeviceSpace aligned " + sig);
            }
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "DeviceSpace alignment failed", error);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "DeviceSpace alignment reflection failed", error);
        }
    }

    /**
     * 只读取原生卡片自己的 TextView / 无障碍描述。不可用态命中后整张原生卡隐藏，
     * 不改文字、不点按、不发广播，也不把设备从未配对列表里删除。
     */
    private static String unavailableCardText(View card) {
        StringBuilder all = new StringBuilder();
        collectCardText(card, all);
        String text = all.toString().trim();
        if (text.isEmpty()) return null;
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (text.contains("未发现") || text.contains("未找到") || lower.contains("not found")) {
            return text.length() <= 160 ? text : text.substring(0, 160);
        }
        return null;
    }

    private static void collectCardText(View view, StringBuilder out) {
        CharSequence description = view.getContentDescription();
        if (description != null && description.length() > 0) {
            out.append(description).append(' ');
        }
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) out.append(text).append(' ');
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectCardText(group.getChildAt(i), out);
            }
        }
    }


    private android.view.ViewGroup findRecycler(View view) {
        if (view.getClass().getName().endsWith("COUIRecyclerView")) {
            return (android.view.ViewGroup) view;
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.view.ViewGroup found = findRecycler(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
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
