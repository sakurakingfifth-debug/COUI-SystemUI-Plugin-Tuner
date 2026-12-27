package immo.controlcentre;

import android.content.Context;
import android.graphics.Outline;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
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
    private ViewTreeObserver cardShapeObserver;
    private int rectangleEntranceIconId = -1;
    private int noDeviceSpaceIconId = -1;
    private static final ViewOutlineProvider CIRCLE_OUTLINE = new ViewOutlineProvider() {
        @Override public void getOutline(View view, Outline outline) {
            int width = view.getWidth();
            int height = view.getHeight();
            if (width <= 0 || height <= 0) return;
            int diameter = Math.min(width, height);
            int left = (width - diameter) / 2;
            int top = (height - diameter) / 2;
            outline.setOval(left, top, left + diameter, top + diameter);
        }
    };
    private final ViewTreeObserver.OnPreDrawListener cardShapeGuard =
            new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    // 新绑定/重建时原生会恢复宽卡和圆角矩形描边；绘制前先纠正，
                    // 若改了布局则跳过本帧，等系统按方形重新测量后再绘制。
                    return !normalizeCardsBeforeDraw();
                }
            };
    private int attachAttempts;
    private String lastAlignment;
    /** 外层 TileView 当前的列宽（1×2/1×3/1×4）；原生插件自身始终保持4列内部排版。 */
    private TileLayout.Span currentSpan = TileLayout.Span.FULL_WIDE;
    /** 实测可见原生设备卡数量，决定设备空间需要的最小列数（不用卡片状态筛选）。 */
    private int requiredColumns = 4;
    private boolean countKnown;
    private int lastObservedCount = -1;
    private int stableCountTicks;
    /** resizeView改列数后、外层host尚未按新外框宽度完成布局的短暂窗口。 */
    private long hostResizePendingSince;
    private static final State SPACE_STATE =
            new State("设备空间", "", null, "", 0xff2f80ed, 2, false, false);
    private final Runnable ensureAttached = new Runnable() {
        @Override public void run() {
            // 注意：部分 ColorOS 版本 onPreDraw 时 root.isShown() 为 false，grid不会调用
            // source.start()，因此不能把 observer!=null 当作运行条件；宿主创建即启动看门狗。
            if (hostView == null || cachedPlugin == null) return;
            ensureCardShapeGuard();
            Object panel = null;
            try { panel = panelField.get(cachedPlugin); }
            catch (ReflectiveOperationException | RuntimeException ignored) {}
            // 插件是进程单例。系统随后可能在原生宿主重建并替换 _devicesPanel；此时旧宿主里
            // 仍有已废弃的壳，只看 host.getChildCount 会误判。必须比较插件当前真正的面板实例。
            boolean live = false;
            if (panel instanceof View) {
                View panelView = (View) panel;
                if (panelView.getParent() == hostView) {
                    int removed = pruneStalePanels(hostView, panelView);
                    if (removed > 0) {
                        Log.i(ControlCentreModule.TAG,
                                "DeviceSpace removed stale native panels=" + removed);
                    }
                    // 进入锁屏/息屏或面板收起时宿主会暂时脱离窗口，连同其唯一子面板一起。
                    // 这并不表示插件被别的宿主偷走；若此时仍要求 panel.isAttachedToWindow，
                    // 看门狗会把同一面板反复挂载到尚未重新附着的宿主。宿主重新附着时子视图
                    // 会自动恢复附着，只有宿主已附着而当前面板仍失联才需要重挂。
                    live = panelView.isAttachedToWindow() || !hostView.isAttachedToWindow();
                }
            }
            if (!live && attachAttempts < 35) {
                attachAttempts++;
                // 原生插件只上报自己的4×1面板尺寸；外框缩为1×3/1×2时仍以4×1挂载并保留
                // 内部排版，由 alignNativeRow 把真实卡片摆进较窄的外框。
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
        if (proposed == null || proposed.columns() < 2) return TileLayout.Span.WIDE;
        int min = countKnown ? Math.max(2, requiredColumns) : 2;
        int columns = Math.max(min, Math.min(4, proposed.columns()));
        return columns == 4 ? TileLayout.Span.FULL_WIDE
                : columns == 3 ? TileLayout.Span.WIDE3 : TileLayout.Span.WIDE;
    }
    @Override public List<TileLayout.Span> resizeSizes() {
        int min = countKnown ? Math.max(2, requiredColumns) : 2;
        java.util.ArrayList<TileLayout.Span> sizes = new java.util.ArrayList<>();
        // 由贴合卡数的宽度逐级拉长，点按手柄依次为 2→3→4→2（或 3→4→3）。
        for (int columns = min; columns <= 4; columns++) {
            sizes.add(columns == 4 ? TileLayout.Span.FULL_WIDE
                    : columns == 3 ? TileLayout.Span.WIDE3 : TileLayout.Span.WIDE);
        }
        return sizes;
    }
    @Override public TileLayout.Span preferredSize(TileLayout.Span current) {
        if (!countKnown) return current;
        int columns = Math.max(2, Math.min(4, requiredColumns));
        return columns == 4 ? TileLayout.Span.FULL_WIDE
                : columns == 3 ? TileLayout.Span.WIDE3 : TileLayout.Span.WIDE;
    }
    @Override public boolean removable() { return false; }
    @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
    @Override public boolean reuseViewOnResize() { return true; }

    @Override public void start(Consumer<State> observer) {
        this.observer = observer;
        // 状态只用于外层无障碍/编辑态占位；真实设备信息由原生插件绘制和更新。
        observer.accept(SPACE_STATE);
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
        currentSpan = allowedSize(span);
        Object plugin = resolvePlugin();
        if (plugin == null || setNewSize == null) {
            Log.w(ControlCentreModule.TAG, "Device-space plugin is not connected yet");
            return null;
        }
        try {
            FrameLayout host = new FrameLayout(context);
            // 不能裁剪外框：原生卡片的测量高度是186px，由 alignNativeRow 等比映射到
            // 216/200px的标准1×1后才完整显示。外框本身已只占可见列数，所有真实卡片
            // 都会被摆进这几列内，无需靠裁剪隐藏任何卡片（裁剪会切掉圆形卡底部）。
            host.setClipChildren(false);
            host.setClipToPadding(false);
            // 独立通知/控制中心使用 separate 面板；确保原插件只向这一个宿主挂载。
            hostView = host;
            // 旋转会先改变外层TileView宽度，原生卡片仍保留旧方向的缩放和位移。
            // 外框尺寸一变就按已经完成的实际布局重新贴合，不等下一次400ms看门狗。
            host.addOnLayoutChangeListener((v, left, top, right, bottom,
                    oldLeft, oldTop, oldRight, oldBottom) -> {
                if (right - left == oldRight - oldLeft && bottom - top == oldBottom - oldTop) return;
                hostResizePendingSince = 0L;
                lastAlignment = null;
                alignNativeRow();
            });
            attachPlugin(host, TileLayout.Span.FULL_WIDE);
            attachAttempts = 0;
            ensureCardShapeGuard();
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
            Object current = panelField.get(plugin);
            if (current instanceof View && ((View) current).getParent() == host) {
                int removed = pruneStalePanels(host, (View) current);
                if (removed > 0) {
                    Log.i(ControlCentreModule.TAG,
                            "DeviceSpace removed stale native panels=" + removed);
                }
            }
            Object sizes = plugin.getClass().getMethod("getAllValidSize").invoke(plugin);
            Log.i(ControlCentreModule.TAG, "Device-space native panel attached span="
                    + span.columns() + "x" + span.rows() + " children=" + host.getChildCount()
                    + " attempt=" + attachAttempts + " validSizes=" + sizes);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to attach native device-space panel", error);
        }
    }

    /**
     * 设备空间宿主是专用容器，只能保留插件当前这一套面板。ColorOS 的 onCreateView
     * 会新建并追加自己的根布局，但只通知旧 _devicesPanel onDestroy，不会从原宿主移除；
     * 插件被原生宿主重新创建后再抢回时，若直接再次挂载就会让新旧两套设备卡一起绘制。
     */
    private static int pruneStalePanels(FrameLayout host, View current) {
        int removed = 0;
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            if (host.getChildAt(i) != current) {
                host.removeViewAt(i);
                removed++;
            }
        }
        return removed;
    }

    /**
     * 原生插件按自己的横向分页间距排四个卡位；自定义网格必须把真实设备卡贴齐标准1×1
     * 单元（竖屏216px、列距42px、步长258px；横屏200px）。这里不重画、不改面板内部布局，
     * 只在实际可见的 row_layout 直接子卡上等比映射：实机自然186×186的方卡放大到216×216
     * 或200×200，左右/上下都居中贴列，使电量环保持正圆、与同一行其它1×1磁贴一致。
     * 外层TileView的列宽另由上方 visible cards → requiredColumns/preferredSize 决定，
     * 所以3张卡时只占1×3、2张卡时只占1×2，未连接设备仍保留并计入，不靠裁剪隐藏。
     * 原生宽卡（RectangleDeviceCardView / RectangleEntranceCardView / NoDeviceEntranceCardView）
     * 原生占两列，这里强制收成与高度同宽的一列，隐藏文字并把电量环/图标居中，再对卡片做
     * 圆形裁切；这样所有设备空间子卡都以真正的圆形1×1显示，圆环和图标不会被横向压扁。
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
            java.util.ArrayList<View> cards = new java.util.ArrayList<>();
            int repaired = 0;
            boolean restyled = false;
            for (int i = 0; i < row.getChildCount(); i++) {
                View card = row.getChildAt(i);
                if (card.getVisibility() != View.VISIBLE) continue;
                if (normalizeCardShape(card)) restyled = true;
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
                    if (isRectangleCard(card) && card.getHeight() > 0
                            && card.getWidth() > card.getHeight()) {
                        // 原生矩形卡占两列：必须按高度收回正方形占位，不能再靠 scaleX/scaleY
                        // 非等比压进1×1，否则电量环和图标会被压成椭圆。
                        android.view.ViewGroup.LayoutParams lp = card.getLayoutParams();
                        if (lp != null && lp.width > card.getHeight()) {
                            lp.width = card.getHeight();
                            card.setLayoutParams(lp);
                            repaired++;
                        }
                    }
                    cards.add(card);
                }
            }
            if (restyled || repaired > 0) {
                if (restyled) {
                    Log.i(ControlCentreModule.TAG,
                            "DeviceSpace normalized native cards to circular 1x1");
                }
                if (repaired > 0) {
                    Log.i(ControlCentreModule.TAG, "DeviceSpace repaired native card width count="
                            + repaired + " natural=" + row.getChildAt(0).getHeight() + " host="
                            + host.getWidth() + "x" + host.getHeight());
                }
                row.requestLayout();
                recycler.requestLayout();
                host.requestLayout();
                return;
            }
            if (cards.isEmpty()) return;
            cards.sort(java.util.Comparator.comparingInt(View::getLeft));
            int observed = cards.size();
            if (observed == lastObservedCount) stableCountTicks++;
            else {
                lastObservedCount = observed;
                stableCountTicks = 1;
            }
            int needed = Math.max(2, Math.min(4, observed));
            // 等待连续两次看门狗观察到同一数量，避开插件重建/设备数据分批到达的中间态。
            if (stableCountTicks >= 2 && (!countKnown || needed != requiredColumns)) {
                countKnown = true;
                requiredColumns = needed;
                Log.i(ControlCentreModule.TAG, "Device-space visible cards=" + observed
                        + " -> adaptive span 1x" + needed);
                if (observer != null) observer.accept(SPACE_STATE);
                return;
            }
            if (!countKnown) return;
            int hostWidth = host.getWidth();
            int hostHeight = host.getHeight();
            if (hostWidth <= 0 || hostHeight <= 0) return;
            if (hostResizePendingSince != 0L) {
                if (SystemClock.uptimeMillis() - hostResizePendingSince < 200L) return;
                hostResizePendingSince = 0L;
            }
            int columns = Math.max(1, Math.min(4, currentSpan.columns()));
            int gap = Math.round(12f * context.getResources().getDisplayMetrics().density);
            int cell = (hostWidth - gap * (columns - 1)) / columns;
            if (cell <= 0) return;
            int pitch = cell + gap;
            StringBuilder signature = new StringBuilder("host=").append(hostWidth)
                    .append(" span=1x").append(columns).append(" cell=").append(cell);
            for (int i = 0; i < cards.size() && i < columns; i++) {
                View card = cards.get(i);
                int naturalLeft = card.getLeft();
                int naturalWidth = card.getWidth();
                int naturalTop = card.getTop();
                int naturalHeight = card.getHeight();
                if (naturalHeight <= 0) continue;
                int targetLeft = i * pitch;
                card.setPivotX(0f);
                card.setPivotY(0f);
                // 不按容器宽度二次压缩：卡片始终映射到与标准1×1磁贴相同的 cell×cell。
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

    private boolean isRectangleCard(View card) {
        String name = card.getClass().getName();
        return name.endsWith(".RectangleDeviceCardView")
                || name.endsWith(".RectangleEntranceCardView")
                || name.endsWith(".NoDeviceEntranceCardView");
    }

    /**
     * 原生矩形设备/入口卡面仍保留设备名、状态和横向电量条。自定义网格强制每张子卡
     * 只占1×1后，只保留居中的圆形电量环/主图标，其余兄弟内容透明隐藏；外层卡统一
     * 套圆形描边裁切。文字隐藏只改 alpha，不触发布局，也不会被插件绑定状态时恢复。
     */
    private boolean normalizeCardShape(View card) {
        boolean changed = false;
        String name = card.getClass().getName();
        View icon = null;
        if (name.endsWith(".RectangleDeviceCardView")) {
            icon = findChildByClassSuffix(card, "BatteryCircularProgressLayout");
        } else if (name.endsWith(".RectangleEntranceCardView")) {
            icon = findDeviceCardIcon(card, "rectangle_entrance_icon");
        } else if (name.endsWith(".NoDeviceEntranceCardView")) {
            icon = findDeviceCardIcon(card, "no_device_space_icon");
        }
        if (icon != null) {
            if (icon.getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) icon.getParent();
                for (int i = 0; i < parent.getChildCount(); i++) {
                    View child = parent.getChildAt(i);
                    if (child != icon && child.getAlpha() != 0f) {
                        child.setAlpha(0f);
                        changed = true;
                    }
                }
            }
            if (centerInParent(icon)) changed = true;
        }
        if (card.getOutlineProvider() != CIRCLE_OUTLINE) {
            card.setOutlineProvider(CIRCLE_OUTLINE);
        }
        if (!card.getClipToOutline()) card.setClipToOutline(true);
        return changed;
    }

    private View findDeviceCardIcon(View card, String resourceName) {
        int id;
        if ("rectangle_entrance_icon".equals(resourceName)) {
            if (rectangleEntranceIconId < 0) {
                rectangleEntranceIconId = context.getResources()
                        .getIdentifier(resourceName, "id", "com.android.systemui");
            }
            id = rectangleEntranceIconId;
        } else {
            if (noDeviceSpaceIconId < 0) {
                noDeviceSpaceIconId = context.getResources()
                        .getIdentifier(resourceName, "id", "com.android.systemui");
            }
            id = noDeviceSpaceIconId;
        }
        if (id != 0) {
            View found = card.findViewById(id);
            if (found != null) return found;
        }
        // 资源名不可用时，原生入口布局中深度优先的第一个 ImageView 就是主图标。
        return findFirstImageView(card);
    }

    private static View findFirstImageView(View view) {
        if (view instanceof android.widget.ImageView) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findFirstImageView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean centerInParent(View icon) {
        android.view.ViewGroup.LayoutParams lp = icon.getLayoutParams();
        if (lp == null) return false;
        try {
            Field horizontal = lp.getClass().getField("horizontalBias");
            Field vertical = lp.getClass().getField("verticalBias");
            boolean changed = false;
            if (horizontal.getFloat(lp) != 0.5f) {
                horizontal.setFloat(lp, 0.5f);
                changed = true;
            }
            if (vertical.getFloat(lp) != 0.5f) {
                vertical.setFloat(lp, 0.5f);
                changed = true;
            }
            if (changed) icon.setLayoutParams(lp);
            return changed;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private void ensureCardShapeGuard() {
        FrameLayout host = hostView;
        if (host == null) return;
        ViewTreeObserver observer = host.getViewTreeObserver();
        if (!observer.isAlive() || observer == cardShapeObserver) return;
        if (cardShapeObserver != null && cardShapeObserver.isAlive()) {
            cardShapeObserver.removeOnPreDrawListener(cardShapeGuard);
        }
        observer.addOnPreDrawListener(cardShapeGuard);
        cardShapeObserver = observer;
    }

    private boolean normalizeCardsBeforeDraw() {
        try {
            FrameLayout host = hostView;
            if (host == null || cachedPlugin == null || panelField == null) return false;
            Object current = panelField.get(cachedPlugin);
            if (!(current instanceof View) || ((View) current).getParent() != host) return false;
            ViewGroup recycler = findRecycler((View) current);
            if (recycler == null || recycler.getChildCount() == 0) return false;
            View rowView = recycler.getChildAt(0);
            if (!(rowView instanceof ViewGroup)) return false;
            ViewGroup row = (ViewGroup) rowView;
            boolean changed = false;
            for (int i = 0; i < row.getChildCount(); i++) {
                View card = row.getChildAt(i);
                if (card.getVisibility() != View.VISIBLE) continue;
                if (normalizeCardShape(card)) changed = true;
                if (isRectangleCard(card) && card.getHeight() > 0
                        && card.getWidth() > card.getHeight()) {
                    ViewGroup.LayoutParams lp = card.getLayoutParams();
                    if (lp != null && lp.width > card.getHeight()) {
                        lp.width = card.getHeight();
                        card.setLayoutParams(lp);
                        changed = true;
                    }
                }
            }
            if (changed) {
                row.requestLayout();
                recycler.requestLayout();
                host.requestLayout();
            }
            return changed;
        } catch (ReflectiveOperationException | RuntimeException error) {
            return false;
        }
    }

    private static View findChildByClassSuffix(View view, String suffix) {
        if (view.getClass().getName().endsWith(suffix)) return view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findChildByClassSuffix(group.getChildAt(i), suffix);
                if (found != null) return found;
            }
        }
        return null;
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
        TileLayout.Span next = allowedSize(span);
        if (next.equals(currentSpan)) return;
        currentSpan = next;
        lastAlignment = null;
        hostResizePendingSince = SystemClock.uptimeMillis();
        // 不调用原生 setNewSize：ColorOS 的 SysUiPluginService 只上报4×1有效尺寸，盲传
        // 3×1/2×1可能被拒绝或触发原生重新测量。保持原生内部4列、原始216px方卡尺寸，
        // 仅让外层 TileView 变成1×3/1×2，由 alignNativeRow 把卡片重新映射到标准单元并排位。
        Log.i(ControlCentreModule.TAG, "Device-space adaptive outer span -> 1x" + next.columns());
        if (view != null) view.requestLayout();
        if (hostView != null) {
            hostView.requestLayout();
            main.removeCallbacks(ensureAttached);
            main.postDelayed(ensureAttached, 80L);
        }
    }

    // Host本身由该源持有到下次创建；插件是进程级单例，销毁动作由插件下一次 onCreateView负责。
    @Override public void updateView(View view) {}
    @Override public void releaseView(View view) {
        if (view != hostView) return;
        if (cardShapeObserver != null && cardShapeObserver.isAlive()) {
            cardShapeObserver.removeOnPreDrawListener(cardShapeGuard);
        }
        cardShapeObserver = null;
    }
}
