package immo.controlcentre;

import android.content.Context;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RenderEffect;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.view.animation.DecelerateInterpolator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class TileGrid extends ViewGroup {
    private static final int LANDSCAPE_COLUMNS = 8;
    private static final int LANDSCAPE_ROWS_PER_PAGE = 4;
    /** 800dp 级大屏在横屏会进入更窄的居中面板，此时改用 6×3 避免 8×4 把单元压得过小。 */
    private static final int CONSTRAINED_LANDSCAPE_COLUMNS = 6;
    private static final int CONSTRAINED_LANDSCAPE_ROWS_PER_PAGE = 3;
    private static final Typeface LABEL_FONT = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final int RESIZE_ACTION = View.generateViewId();
    private static final int REMOVE_ACTION = View.generateViewId();
    private static final String SHOW_LABELS = "qs_show_tile_name";
    /** 1x1 磁贴显示名称时，底部文字带高度（dp） */
    private static final float LABEL_BAND_DP = 17f;
    private static final long DROP_DWELL_MS = 90;
    private static final long EDGE_PAGE_DELAY_MS = 420;
    private static final float HOVER_RADIUS = .34f;
    private static final float PREVIEW_RELEASE_RADIUS = .49f;
    private final Map<String, TileView> tiles = new LinkedHashMap<>();
    private final GridPreferences preferences;
    private final Consumer<String> remove;
    private final ResizeSpring.Api springApi;
    private final NativeReflow reflow;
    private final Object itemAnimator;
    private final Runnable finishResize = this::finishResize;
    private final Runnable turnDragPage = this::turnDragPage;
    private final Runnable previewOccupiedDrop = this::previewOccupiedDrop;
    private final Runnable settleDragMagnet = this::settleDragMagnet;
    private final List<TileView> views = new ArrayList<>();
    private final List<TileLayout.Cell> occupied = new ArrayList<>();
    private final Paint emptyCell = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF moveFrame = new RectF();
    private final RenderEffect[] dragBlur = new RenderEffect[9];
    private final Set<TileLayout.Cell> manuallyPlaced = new HashSet<>();
    private final boolean[] joinedRows = new boolean[TileLayout.MAX_SAVED_ROWS];
    private final int gap;
    private final int resizeOvertravel;
    private final int touchSlop;
    private final RectF resizeStart = new RectF();
    private final RectF dragStart = new RectF();
    private final Map<TileLayout.Span, List<TileLayout.Cell>> resizeChoices = new LinkedHashMap<>();
    private boolean editing;
    private boolean listening;
    /** 横屏时用同一批磁贴重新排成8列，不改/不回写竖屏保存的4列坐标。 */
    private boolean orientationReady;
    private boolean landscapeMode;
    private int landscapeColumns = LANDSCAPE_COLUMNS;
    private int landscapeRowsPerPage = LANDSCAPE_ROWS_PER_PAGE;
    /** 方向切换时先隐藏并等待窗口旋转稳定，避免把新方向网格画进旧旋转画布。 */
    private boolean orientationSettlePending;
    private boolean pendingLandscape;
    private int pendingColumns = LANDSCAPE_COLUMNS;
    private int pendingRows = LANDSCAPE_ROWS_PER_PAGE;
    private final Runnable settleOrientationChange = () -> {
        if (!orientationSettlePending) return;
        orientationSettlePending = false;
        if (pendingLandscape) enterLandscape(pendingColumns, pendingRows);
        else enterPortrait();
        setAlpha(1f);
        requestLayout();
        invalidate();
    };
    private final Map<String, TileLayout.Cell> portraitCells = new LinkedHashMap<>();
    /** 下一轮提交时忽略已存位置，按顺序重新紧凑排列（删磁贴后补位用） */
    private boolean compactNext;
    private int lastCount;
    /** 磁贴自由位置：打开后不自动补位，拖到哪就停在哪 */
    private boolean freePositions;
    /** 系统「显示快捷开关名称」（Settings.Secure.qs_show_tile_name） */
    private boolean showLabels;
    private ContentObserver labelsObserver;
    private boolean animateLayout;
    private int unit;
    private int pageStep, gridLeft, pageCount = 1;
    private int nativeSwipePage = -1;
    private int contentRows;
    private TileView gesture;
    private int pointer = -1;
    private float downX, downY;
    /** 编辑态当前选中的磁贴：只有它显示右侧缩放把手 */
    private TileView selected;
    /** 长按后才允许拖动磁贴，避免一按就动 */
    private boolean armed;
    private final Runnable armDrag = new Runnable() {
        @Override public void run() {
            if (gesture == null) return;
            armed = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }
    };
    private float dragDx, dragDy;
    private float dragSpeed, lastFingerX, lastFingerY;
    private long lastFingerTime, lastFingerMotion;
    private int dragPageDirection;
    private float hoverDx, hoverDy;
    private boolean resizing, resizeMoved, removing, moving;
    private boolean settling;
    private TileLayout.Span snap;
    private int minWidth, minHeight, maxWidth, maxHeight;
    private TileLayout.Cell dropCell;
    private TileLayout.Cell hoverCell;
    private List<TileLayout.Cell> previewLayout;
    private List<TileLayout.Cell> resizeTargetLayout;
    private FullWidthResize lastFullWidthResize;
    private ResizeSpring spring;
    /** 从目录新加磁贴后，等本次布局算出页码再滚到该页。 */
    private TileView pendingReveal;

    private record FullWidthResize(TileView tile, TileLayout.Span previousSize,
                                   List<TileLayout.Cell> before, List<TileLayout.Cell> after) {}

    TileGrid(Context context, GridPreferences preferences, Consumer<String> remove,
             ResizeSpring.Api springApi, NativeReflow reflow, Object itemAnimator) {
        super(context);
        this.preferences = preferences;
        this.remove = remove;
        this.springApi = springApi;
        this.reflow = reflow;
        this.itemAnimator = itemAnimator;
        gap = dp(12);
        resizeOvertravel = dp(12);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        for (int i = 1; i < dragBlur.length; i++) {
            float radius = i * .5f * getResources().getDisplayMetrics().density;
            dragBlur[i] = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL);
        }
        setWillNotDraw(false);
        emptyCell.setStyle(Paint.Style.STROKE);
        emptyCell.setStrokeWidth(dp(1));
        setClipChildren(false);
        setClipToPadding(false);
        setPadding(dp(8), dp(6), dp(8), dp(12));
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        showLabels = readShowLabels();
        TileLayout.COLUMNS = 4;
        TileLayout.rowsPerPage = portraitRowsPerPage();
        labelsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) { refreshShowLabels(); }
        };
        context.getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(SHOW_LABELS), false, labelsObserver);
    }

    void submit(List<TileSource> sources) {
        Map<String, TileSource> incoming = new LinkedHashMap<>();
        for (TileSource source : sources) incoming.put(source.id(), source);
        if (!new ArrayList<>(tiles.keySet()).equals(new ArrayList<>(incoming.keySet()))) {
            cancelGesture();
        }
        for (String id : List.copyOf(tiles.keySet())) {
            TileView old = tiles.get(id);
            if (incoming.get(id) != old.source) {
                if (old == gesture) cancelGesture();
                old.stop();
                old.cancelMotion();
                old.releaseNativeView();
                removeView(old);
                tiles.remove(id);
            }
        }
        List<TileView> added = new ArrayList<>();
        for (TileSource source : sources) {
            if (tiles.containsKey(source.id())) continue;
            TileView view = new TileView(source);
            tiles.put(source.id(), view);
            addView(view);
            added.add(view);
            if (listening) view.start();
        }
        views.clear();
        for (String id : preferences.legacyOrder()) {
            TileView view = tiles.get(id);
            if (view != null && !views.contains(view)) views.add(view);
        }
        for (TileSource source : sources) {
            TileView view = tiles.get(source.id());
            if (!views.contains(view)) views.add(view);
        }
        views.sort(java.util.Comparator.comparing(view -> view.cell == null));
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        // 磁贴数量变少（删掉了一个）或显式要求时，忽略已存位置重新紧凑排列
        boolean compact = !freePositions && (compactNext || views.size() < lastCount);
        compactNext = false;
        lastCount = views.size();
        for (TileView view : views) {
            TileLayout.Span requestedSpan = view.cell == null ? view.initialSize : view.cell.span();
            // 每次都经来源约束校正。设备空间只允许4×1；即使旧会话缓存/布局恢复给了它
            // 别的尺寸，也会被拉回单行整宽，避免原生四张设备卡塞进小格后互相挤压裁切。
            TileLayout.Span normalizedSpan = view.source.allowedSize(requestedSpan);
            sizes.add(normalizedSpan);
            // compact 时全部置空：restore 会按顺序从左上角依次排，空位自然被补上
            positions.add(compact ? null
                    : (view.cell == null ? preferences.position(view.source.id()) : view.cell.position()));
        }
        List<TileLayout.Cell> restored = TileLayout.restore(sizes, positions);
        for (int i = 0; i < views.size(); i++) views.get(i).cell = restored.get(i);
        if (views.isEmpty()) occupied.clear();
        else saveLayout();
        // 从「点击开关添加」目录新加的磁贴通常落在末尾的新页。若不切到那一页，
        // 目录关闭后仍停留在第一页，用户会以为没加上或找不到删除入口。
        if (!added.isEmpty() && getParent() instanceof Pager pager && pager.catalogOpen) {
            pendingReveal = added.get(added.size() - 1);
        }
        requestLayout();
    }

    void setFreePositions(boolean free) {
        freePositions = free;
    }

    /** 让下一次提交把所有磁贴按顺序重新紧凑排列，空位会被后面的补上。 */
    void compact() {
        compactNext = true;
    }

    void setListening(boolean enabled) {
        if (listening == enabled) return;
        listening = enabled;
        if (!enabled) cancelGesture();
        for (TileView view : tiles.values()) {
            if (enabled) view.start(); else view.stop();
        }
    }

    /** 系统「显示快捷开关名称」开关，开着时 1x1 磁贴也要显示名字。 */
    boolean showLabels() { return showLabels; }

    private boolean readShowLabels() {
        try {
            return Settings.Secure.getInt(getContext().getContentResolver(), SHOW_LABELS, 1) != 0;
        } catch (RuntimeException error) {
            return true;
        }
    }

    private void refreshShowLabels() {
        boolean enabled = readShowLabels();
        if (enabled == showLabels) return;
        showLabels = enabled;
        // 每页 8 行 ↔ 7 行：磁贴的 (列,行) 不动，只是分页边界变了，
        // 所以用户原来的排列不会被打乱，也不会写回 preferences
        TileLayout.rowsPerPage = landscapeMode ? landscapeRowsPerPage : portraitRowsPerPage();
        for (TileView view : tiles.values()) {
            view.caption.invalidate();
        }
        // 横向间距跟着开关变，要重新排版
        requestLayout();
        invalidate();
    }

    void setEditing(boolean enabled) {
        if (editing == enabled) return;
        cancelGesture();
        editing = enabled;
        if (!enabled) selected = null;
        for (TileView view : tiles.values()) {
            if (!enabled) view.cancelMotion();
            view.updateAccessibility();
            boolean on = enabled && view == selected;
            view.grip.setVisibility(on ? VISIBLE : INVISIBLE);
            view.selection.setVisibility(on ? VISIBLE : INVISIBLE);
            view.removeHandle.setVisibility(enabled && view.source.removable() ? VISIBLE : GONE);
            view.material.invalidate();
            view.caption.invalidate();
            view.invalidate();
        }
        requestLayout();
        invalidate();
    }

    private boolean isEditing() { return editing; }

    boolean hasTiles() {
        return !views.isEmpty();
    }

    void dispose() {
        removeCallbacks(settleOrientationChange);
        orientationSettlePending = false;
        setListening(false);
        if (labelsObserver != null) {
            getContext().getContentResolver().unregisterContentObserver(labelsObserver);
            labelsObserver = null;
        }
        for (TileView view : views) {
            view.cancelMotion();
            view.pageContent.animate().cancel();
            view.releaseNativeView();
            // ColorOS can hold the native animation target until its next swipe.
            view.verticalContent.removeAllViews();
            view.pageContent.removeView(view.verticalContent);
        }
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        boolean landscape = width > height;
        // 部分 800dp 宽的大屏机型（如 PLQ110，2800×1272/560dpi）在横屏仍由系统
        // 给一个居中的窄 Panel；若按整屏宽度假定8列×4行，单元会从约200px缩到约118px，
        // 原生磁贴内容和外框便相互挤压重叠。只对明显窄于根窗口的横屏容器改用6×3，
        // 常规全面屏横屏（约2548×1055px）仍保持8×4。
        int rootWidth = getRootView().getWidth();
        boolean constrained = landscape && rootWidth > 0 && width * 4 < rootWidth * 3;
        int wantedColumns = constrained ? CONSTRAINED_LANDSCAPE_COLUMNS : LANDSCAPE_COLUMNS;
        int wantedRows = constrained ? CONSTRAINED_LANDSCAPE_ROWS_PER_PAGE : LANDSCAPE_ROWS_PER_PAGE;
        if (!orientationReady) {
            orientationReady = true;
            if (landscape) enterLandscape(wantedColumns, wantedRows); else enterPortrait();
        } else if (landscape != landscapeMode || orientationSettlePending) {
            // 旋转动画期间 SystemUI 会先以新宽高测量旧窗口，随后才完成显示旋转。
            // 若此时立刻重排，会看到一整块横屏网格侧着挤进旧画布的瞬间。先隐藏自定义层，
            // 每次尺寸变化都重置260ms的稳定计时；窗口稳定后一次性重排并恢复显示。
            if (!orientationSettlePending) {
                orientationSettlePending = true;
                setAlpha(0f);
            }
            pendingLandscape = landscape;
            pendingColumns = wantedColumns;
            pendingRows = wantedRows;
            removeCallbacks(settleOrientationChange);
            postDelayed(settleOrientationChange, 260L);
        } else if (landscape && (TileLayout.COLUMNS != wantedColumns || TileLayout.rowsPerPage != wantedRows)) {
            enterLandscape(wantedColumns, wantedRows);
        }
        int panelWidth = getParent() instanceof Pager pager ? pager.panelWidth() : width;
        // Cover the full distance a trailing row can move into either outside gutter.
        int pageGap = (int) Math.ceil(Pager.maximumPageLag(width)) + Math.max(0, panelWidth - width) + dp(4);
        pageStep = Math.max(1, width + pageGap);
        int across = (width - getPaddingLeft() - getPaddingRight() - columnGap() * (TileLayout.COLUMNS - 1)) / TileLayout.COLUMNS;
        int rowsPerPage = TileLayout.rowsPerPage;
        int down = (height - getPaddingTop() - getPaddingBottom() - Pager.indicatorSpace(this)
                - rowGap() * (rowsPerPage - 1)) / rowsPerPage;
        unit = Math.max(1, Math.min(across, down));
        gridLeft = (width - spanPixelsX(TileLayout.COLUMNS)) / 2;
        int rows = 0;
        Arrays.fill(joinedRows, false);
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            TileLayout.Cell cell = previewLayout == null ? view.cell : previewLayout.get(i);
            int x = cellLeft(cell);
            int y = cellTop(cell);
            int w = spanPixelsX(cell.span().columns());
            int h = spanPixelsY(cell.span().rows());
            view.destination.set(x, y, x + w, y + h);
            if (view != gesture) {
                view.syncRenderer(cell.span());
                view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
            rows = Math.max(rows, cell.row() + cell.span().rows());
            if (cell.span().rows() == 2) joinedRows[cell.row()] = true;
        }
        contentRows = rows;
        int savedRows = Math.max(rows, TileLayout.bottomRow(occupied));
        int visibleRows = editing ? Math.min(TileLayout.MAX_SAVED_ROWS, savedRows + 1) : savedRows;
        pageCount = Math.max(1, (visibleRows + TileLayout.rowsPerPage - 1) / TileLayout.rowsPerPage);
        setMeasuredDimension(pageOffset(pageCount - 1) + width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (TileView view : views) {
            if (view != gesture) view.place(view.destination, animateLayout);
        }
        animateLayout = false;
        if (pendingReveal != null) {
            TileView reveal = pendingReveal;
            pendingReveal = null;
            if (reveal.cell != null && getParent() instanceof Pager pager) {
                pager.showPage(Math.min(reveal.cell.page(), pageCount - 1), true);
            }
        }
    }

    private void saveLayout() {
        Map<String, TileLayout.Cell> saved = new LinkedHashMap<>();
        Set<String> manual = new HashSet<>();
        occupied.clear();
        manuallyPlaced.clear();
        for (TileView view : views) {
            occupied.add(view.cell);
            String id = view.source.id();
            saved.put(id, view.cell);
            if (view.manuallyPlaced) {
                manuallyPlaced.add(view.cell);
                manual.add(id);
            }
        }
        if (!landscapeMode) preferences.saveLayout(saved, manual);
    }

    private int portraitRowsPerPage() { return showLabels ? 7 : TileLayout.ROWS_PER_PAGE; }

    /**
     * 横屏可用区域更宽更矮：16:9横屏使用8列×4行，让单格由竖屏约1/4宽变成1/8宽，
     * 单元尺寸由宽度约束改为高度约束（本机200px，和原生横屏圆卡同一量级）。
     * 按竖屏视觉顺序（先行后列）重新紧凑排布；特别保留设备空间为4列，避免原生四卡
     * 被强行拉成8列。拖动/缩放后的横屏排布仅当前横屏会话有效，竖屏原排列不覆盖。
     */
    private void enterLandscape(int columns, int rows) {
        if (!landscapeMode) {
            portraitCells.clear();
            for (TileView view : views) portraitCells.put(view.source.id(), view.cell);
        }
        landscapeMode = true;
        landscapeColumns = columns;
        landscapeRowsPerPage = rows;
        TileLayout.COLUMNS = columns;
        TileLayout.rowsPerPage = rows;
        cancelGesture();
        List<TileView> ordered = new ArrayList<>(views);
        ordered.sort(java.util.Comparator
                .comparingInt((TileView view) -> view.cell == null ? Integer.MAX_VALUE : view.cell.row())
                .thenComparingInt(view -> view.cell == null ? Integer.MAX_VALUE : view.cell.column()));
        List<TileLayout.Span> spans = new ArrayList<>();
        List<TileLayout.Position> none = new ArrayList<>();
        for (TileView view : ordered) {
            TileLayout.Span original = view.source.allowedSize(
                    view.cell == null ? view.initialSize : view.cell.span());
            spans.add(original);
            none.add(null);
        }
        List<TileLayout.Cell> packed = TileLayout.restore(spans, none);
        for (int i = 0; i < ordered.size(); i++) ordered.get(i).cell = packed.get(i);
        rebuildOccupied();
        animateLayout = false;
    }

    private void enterPortrait() {
        landscapeMode = false;
        TileLayout.COLUMNS = 4;
        TileLayout.rowsPerPage = portraitRowsPerPage();
        cancelGesture();
        boolean changed = false;
        for (TileView view : views) {
            TileLayout.Cell saved = portraitCells.get(view.source.id());
            if (saved != null && !saved.equals(view.cell)) {
                view.cell = saved;
                changed = true;
            }
        }
        rebuildOccupied();
        if (changed) invalidate();
    }

    private void rebuildOccupied() {
        occupied.clear();
        for (TileView view : views) if (view.cell != null) occupied.add(view.cell);
    }

    private int pitch() { return unit + rowGap(); }
    /**
     * 显示名称时把**横向**间距加宽：名字比圆圈宽，挨着格子边会挤在一起。
     * 纵向不动 —— 格子大小由纵向空间决定，动纵向就会把磁贴压小。
     */
    private int columnGap() { return gap; }
    /** 竖向间距：有字模式每页 7 行，把多出来的高度给行间距，名字才不挤 */
    private int rowGap() { return showLabels ? dp(20) : gap; }
    private int pitchX() { return unit + columnGap(); }
    private int pageOffset(int page) { return page * pageStep; }
    private int cellLeft(TileLayout.Cell cell) { return pageOffset(cell.page()) + gridLeft + cell.column() * pitchX(); }
    private int cellTop(TileLayout.Cell cell) { return getPaddingTop() + cell.pageRow() * pitch(); }
    private int spanPixelsX(int span) { return span * pitchX() - columnGap(); }
    private int spanPixelsY(int span) { return span * pitch() - rowGap(); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private float sp(float value) { return value * getResources().getDisplayMetrics().scaledDensity; }

    PanelAnimation.SwipeTargets horizontalTargets(int page, Predicate<String> inLowerPanel) {
        List<TileView> visible = new ArrayList<>();
        for (TileView view : views) {
            if (view.cell.page() == page && view.isAttachedToWindow()
                    && view.getWidth() > 0 && view.getHeight() > 0
                    && view.getVisibility() == VISIBLE) visible.add(view);
        }
        visible.sort(Comparator.comparingInt(TileView::getTop).thenComparingInt(TileView::getLeft));
        List<View> all = new ArrayList<>(visible.size());
        List<View> trailing = new ArrayList<>();
        for (TileView view : visible) {
            all.add(view.verticalContent);
            if (inLowerPanel.test(view.source.id())) trailing.add(view.verticalContent);
        }
        return new PanelAnimation.SwipeTargets(all, trailing);
    }

    void resetHorizontalTargets() {
        for (TileView view : views) view.verticalContent.setTranslationX(0);
    }

    private void showOnlyNativeSwipePage(int page) {
        if (nativeSwipePage == page) return;
        nativeSwipePage = page;
        invalidate();
    }

    private final Paint selectPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF selectRect = new RectF();
    private final Path selectInner = new Path();
    private final Path selectTab = new Path();
    private final Path selectOutline = new Path();
    private final RectF selectInnerRect = new RectF();

    @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        return (nativeSwipePage < 0 || ((TileView) child).cell.page() == nativeSwipePage)
                && super.drawChild(canvas, child, drawingTime);
    }

    /**
     * 选中态（对齐设计稿）：沿磁贴外轮廓一圈细白线，右缘中部再鼓起一个把手。
     *
     * 大卡片（媒体卡、天气卡等）的圆角是 ColorOS 的「连续圆角」（squircle），
     * 用普通圆弧画会在 45° 方向比卡片窄一截、看着没贴住，所以这里按超椭圆采样。
     * 圆形/胶囊形磁贴（圆角半径接近短边一半）仍用正圆，避免走样。
     *
     * 把手不能画成独立的胶囊 —— 磁贴右端是圆弧，胶囊的平直左缘会离圆弧留下一条缝。
     * 所以先按「凸出磁贴外、左端深深伸进磁贴里」画一个圆角块，再用内缩一圈的路径把
     * 磁贴内部裁掉：把手左边界因此正好落在磁贴边缘上，和描边连成同一条线。
     */
    private void drawSelection(Canvas canvas, View layer, TileView view) {
        // 显示名称时磁贴本体被缩小并顶到上方，描边要跟着缩小后的形状走
        float scale = view.materialScale;
        float w = layer.getWidth() * scale, h = layer.getHeight() * scale;
        float left = (layer.getWidth() - w) / 2f;
        float sw = dp(1.25f);
        float r = Math.max(dp(2), view.shapeCorner * scale);
        float half = Math.min(w, h) / 2f;
        // 大卡片用连续圆角；圆形/胶囊磁贴用正圆
        boolean squircle = r < half * .84f;
        float rr = Math.min(r, half);

        // 1) 外轮廓描边（整条线落在磁贴内侧）
        selectPaint.setStyle(Paint.Style.STROKE);
        selectPaint.setStrokeWidth(sw);
        selectPaint.setColor(0xFFFFFFFF);
        selectRect.set(left + sw / 2f, sw / 2f, left + w - sw / 2f, h - sw / 2f);
        if (squircle) {
            buildSquircle(selectOutline, selectRect, rr);
            canvas.drawPath(selectOutline, selectPaint);
        } else {
            canvas.drawRoundRect(selectRect, rr, rr, selectPaint);
        }

        // 2) 右缘把手
        float bulge = dp(8.8f);
        float hh = Math.min(dp(13.2f), h * .3f);
        float cy = h / 2f;
        float tabR = dp(10), tabL = dp(4);
        selectTab.reset();
        selectTab.addRoundRect(left + w - dp(16), cy - hh, left + w + bulge, cy + hh,
                new float[]{tabL, tabL, tabR, tabR, tabR, tabR, tabL, tabL}, Path.Direction.CW);

        // 3) 裁掉磁贴内部，把手左缘就贴着磁贴边缘
        selectInner.reset();
        float ir = Math.max(0, rr - sw);
        if (squircle) {
            selectInnerRect.set(left + sw, sw, left + w - sw, h - sw);
            buildSquircle(selectInner, selectInnerRect, Math.max(0, rr - sw * .5f));
        } else {
            selectInner.addRoundRect(left + sw, sw, left + w - sw, h - sw, ir, ir, Path.Direction.CW);
        }

        int save = canvas.save();
        canvas.clipOutPath(selectInner);
        selectPaint.setStyle(Paint.Style.FILL);
        canvas.drawPath(selectTab, selectPaint);
        canvas.restoreToCount(save);
    }

    /**
     * ColorOS 连续圆角：四分之一圆角用 |x|^4 + |y|^4 = 1 采样。
     * 和正圆相比，45° 方向能外扩约 19%，正好补上卡片鼓出来的那一段。
     */
    private void buildSquircle(Path path, RectF box, float radius) {
        path.reset();
        float l = box.left, t = box.top, r = box.right, b = box.bottom;
        float cr = Math.min(radius, Math.min(r - l, b - t) / 2f);
        if (cr <= 0) {
            path.addRect(box, Path.Direction.CW);
            return;
        }
        final int steps = 12;
        final double exponent = .5;   // 2/4，指数 4 的超椭圆
        path.moveTo(l + cr, t);
        path.lineTo(r - cr, t);
        for (int i = 1; i <= steps; i++) {
            double a = Math.PI / 2 * i / steps;
            path.lineTo((float) (r - cr + cr * Math.pow(Math.sin(a), exponent)),
                    (float) (t + cr - cr * Math.pow(Math.cos(a), exponent)));
        }
        for (int i = 1; i <= steps; i++) {
            double a = Math.PI / 2 * i / steps;
            path.lineTo((float) (r - cr + cr * Math.pow(Math.cos(a), exponent)),
                    (float) (b - cr + cr * Math.pow(Math.sin(a), exponent)));
        }
        for (int i = 1; i <= steps; i++) {
            double a = Math.PI / 2 * i / steps;
            path.lineTo((float) (l + cr - cr * Math.pow(Math.sin(a), exponent)),
                    (float) (b - cr + cr * Math.pow(Math.cos(a), exponent)));
        }
        for (int i = 1; i <= steps; i++) {
            double a = Math.PI / 2 * i / steps;
            path.lineTo((float) (l + cr - cr * Math.pow(Math.cos(a), exponent)),
                    (float) (t + cr - cr * Math.pow(Math.sin(a), exponent)));
        }
        path.close();
    }

    private void updatePageAccessibility(int page) {
        for (TileView view : views) {
            int importance = view.cell.page() == page
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS;
            if (view.getImportantForAccessibility() != importance) view.setImportantForAccessibility(importance);
        }
    }

    private void applyPageLag(float lag) {
        for (TileView view : views) {
            float row = view.cell.pageRow() / (float) (TileLayout.rowsPerPage - 1);
            view.pageContent.setTranslationX(lag * (.35f + .65f * row));
        }
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return gesture != null;
        if (gesture != null) cancelGesture();
        if (!editing) return false;
        TileView view = at(event.getX(), event.getY());
        if (view == null) return false;
        gesture = view;
        view.cancelMotion();
        downX = event.getX();
        downY = event.getY();
        lastFingerX = event.getRawX();
        lastFingerY = event.getRawY();
        lastFingerTime = lastFingerMotion = event.getEventTime();
        dragSpeed = 0;
        pointer = event.getPointerId(0);
        float x = downX - view.getLeft();
        float y = downY - view.getTop();
        if (!view.grip.hit(x, y)) select(view);
        resizing = view == selected && view.grip.hit(x, y);
        removing = view.source.removable() && Math.hypot(x - dp(10), y - dp(10)) <= dp(15);
        armed = false;
        removeCallbacks(armDrag);
        // 拖动前必须先长按（缩放把手和删除按钮不受影响）
        if (!resizing && !removing) {
            postDelayed(armDrag, android.view.ViewConfiguration.get(getContext()).getLongPressTimeout());
        }
        resizeStart.set(view.getLeft(), view.getTop(), view.getRight(), view.getBottom());
        dragStart.set(resizeStart);
        snap = view.cell.span();
        lockGesture(true);
        if (resizing || removing) {
            view.setTranslationZ(dp(8));
        }
        view.invalidate();
        if (resizing) {
            view.grip.setDragging(true);
            minWidth = maxWidth = spanPixelsX(snap.columns());
            minHeight = maxHeight = spanPixelsY(snap.rows());
            List<float[]> stops = new ArrayList<>();
            for (TileLayout.Span size : view.source.resizeSizes()) {
                if (!fits(view, size)) continue;
                // 缩放档位必须是来源真正允许的尺寸。原生系统磁贴不支持 1×2（allowedSize 会把
                // TALL 折回 SMALL），如果这里仍把 TALL 加进弹簧档位，拖动时会进入 1×2 预览，
                // 松手又被折回原尺寸，轻则回弹、重则 2×2 模板的图标圆盘被放大溢出。
                if (!size.equals(view.source.allowedSize(size))) continue;
                List<TileLayout.Cell> layout = size.equals(snap) ? occupied : resizePlacement(view, size);
                if (layout == null) continue;
                int width = spanPixelsX(size.columns()), height = spanPixelsY(size.rows());
                minWidth = Math.min(minWidth, width);
                maxWidth = Math.max(maxWidth, width);
                minHeight = Math.min(minHeight, height);
                maxHeight = Math.max(maxHeight, height);
                resizeChoices.put(size, layout);
                stops.add(new float[]{width, height});
            }
            spring = springApi.begin(resizeStart.width(), resizeStart.height(), stops, resizeOvertravel,
                    (w, h) -> drawResizeFrame(view, w, h), () -> post(finishResize), event);
        }
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        TileView view = gesture;
        if (view == null) return false;
        int action = event.getActionMasked();
        int index = event.findPointerIndex(pointer);
        if (action == MotionEvent.ACTION_CANCEL && resizing && resizeMoved && !settling) {
            snap = view.cell.span();
            resizeTargetLayout = null;
            setPreview(null);
            if (settleResize(event)) return true;
        }
        if (action == MotionEvent.ACTION_CANCEL || index == -1
                || (action == MotionEvent.ACTION_POINTER_UP
                && event.getPointerId(event.getActionIndex()) == pointer)) {
            cancelGesture();
            return true;
        }
        float x = event.getX(index), y = event.getY(index);
        float dx = x - downX, dy = y - downY;
        boolean dragged = Math.hypot(dx, dy) > touchSlop;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!resizing && !removing) updateDragSpeed(event);
            if (resizing) {
                resizeMoved |= dragged;
                updateSizeTarget(view, dx, dy);
                float travelX = resistedTravel(dx, resizeStart.width(), spanPixelsX(snap.columns()));
                float travelY = resistedTravel(dy, resizeStart.height(), spanPixelsY(snap.rows()));
                if (spring == null || !spring.follow(event, travelX - dx, travelY - dy)) {
                    drawDirectResizeFrame(view, travelX, travelY);
                }
            } else if (!removing && !moving && !armed && dragged) {
                // 先滑动了但还没长按：取消长按计时，本次手势不移动
                removeCallbacks(armDrag);
            } else if (!removing && (moving || (armed && dragged))) {
                if (!moving) {
                    view.setTranslationZ(dp(8));
                    view.animateDragScale(1.08f);
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
                moving = true;
                dragDx = dx;
                dragDy = dy;
                moveDragTile(view);
                scheduleDragPage(x);
            }
        } else if (action == MotionEvent.ACTION_UP) {
            if (resizing && (dragged || resizeMoved)) {
                updateSizeTarget(view, dx, dy);
                TileLayout.Span allowed = view.source.allowedSize(snap);
                if (!snap.equals(allowed)) {
                    snap = allowed;
                    resizeTargetLayout = resizePlacement(view, allowed);
                    setPreview(null);
                }
                if (settleResize(event)) return true;
            } else if (resizing) {
                cycleSize(view);
            } else if (removing && !dragged) {
                remove.accept(view.source.id());
            } else if (moving) {
                commitDrop(view, dx, dy);
            }
            removeCallbacks(armDrag);
            armed = false;
            cancelGesture();
        }
        return true;
    }

    private boolean settleResize(MotionEvent event) {
        settling = true;
        pointer = -1;
        if (spring == null || !spring.settle(event, spanPixelsX(snap.columns()), spanPixelsY(snap.rows()))) {
            return false;
        }
        lockGesture(false);
        postDelayed(finishResize, 850);
        return true;
    }

    private void lockGesture(boolean lock) {
        if (getParent() instanceof Pager pager) pager.setEditorGestureLocked(lock);
    }

    private TileView at(float x, float y) {
        for (TileView view : views) {
            if (view.grip.hit(x - view.getLeft(), y - view.getTop())) return view;
        }
        for (TileView view : views) {
            if (x >= view.getLeft() && x < view.getRight()
                    && y >= view.getTop() && y < view.getBottom()) return view;
        }
        return null;
    }

    private void updateSizeTarget(TileView view, float dx, float dy) {
        TileLayout.Span origin = view.cell.span();
        float columns = origin.columns() + dx / pitchX(), rows = origin.rows() + dy / pitch();
        if (view.source instanceof NativeWidgets.Media) {
            columns = Math.max(1, Math.min(TileLayout.COLUMNS, columns));
            rows = Math.max(1, Math.min(2, rows));
        }
        TileLayout.Span requested = TileLayout.resizeDetent(snap, resizeChoices.keySet(), columns, rows);
        if (!requested.equals(snap)) {
            resizeTargetLayout = requested.equals(origin) ? null : resizeChoices.get(requested);
            snap = requested;
            if (requested.equals(view.source.allowedSize(requested))) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private void drawDirectResizeFrame(TileView view, float dx, float dy) {
        drawResizeFrame(view, resistedSize(resizeStart.width() + dx, minWidth, maxWidth),
                resistedSize(resizeStart.height() + dy, minHeight, maxHeight));
    }

    private float resistedTravel(float delta, float originalSize, float detentSize) {
        float selected = detentSize - originalSize;
        float stretch = (delta - selected) * .22f;
        return selected + Math.max(-dp(10), Math.min(dp(10), stretch));
    }

    private float resistedSize(float size, int min, int max) {
        float bound = Math.max(min, Math.min(max, size));
        float excess = size - bound;
        return bound + resizeOvertravel * excess / (resizeOvertravel + Math.abs(excess));
    }

    private void drawResizeFrame(TileView view, float width, float height) {
        if (gesture != view || !Float.isFinite(width) || !Float.isFinite(height)) return;
        width = Math.max(minWidth - resizeOvertravel, Math.min(maxWidth + resizeOvertravel, width));
        height = Math.max(minHeight - resizeOvertravel, Math.min(maxHeight + resizeOvertravel, height));
        float targetWidth = spanPixelsX(snap.columns()), targetHeight = spanPixelsY(snap.rows());
        boolean vacated = (targetWidth >= resizeStart.width() || width <= targetWidth + gap / 2f)
                && (targetHeight >= resizeStart.height() || height <= targetHeight + gap / 2f);
        setPreview(vacated ? resizeTargetLayout : null);
        float widthProgress = (width - unit) / pitchX();
        float heightProgress = (height - unit) / pitch();
        float widthPhase = widthProgress <= 1 ? widthProgress : (widthProgress - 1) / 2;
        float blur = Math.max(transitionPeak(widthPhase), transitionPeak(heightProgress));
        if (view.source instanceof NativeWidgets.Slider && view.nativeView != null) {
            view.source.resizeView(view.nativeView, snap);
        }
        view.blendResize(widthProgress, heightProgress, Math.round(blur * (dragBlur.length - 1)));
        moveFrame.set(resizeStart.left, resizeStart.top, resizeStart.left + width, resizeStart.top + height);
        view.place(moveFrame, false);
        view.placeActiveBadge();
    }

    private static float transitionPeak(float progress) {
        float distance = 1 - 2 * clampedProgress(progress);
        return 1 - distance * distance;
    }

    private static float clampedProgress(float progress) {
        return Math.max(0, Math.min(1, progress));
    }

    private static float blendProgress(float progress) {
        float value = clampedProgress(progress);
        return value * value * (3 - 2 * value);
    }

    private boolean fits(TileView view, TileLayout.Span size) {
        return TileLayout.isWithinGrid(view.cell.resize(size));
    }

    private TileLayout.Cell findDrop(TileView view, float dx, float dy) {
        int page = getParent() instanceof Pager pager ? pager.currentPage() : view.cell.page();
        float x = (dragStart.left + dx - pageOffset(page) - gridLeft) / pitchX();
        float y = (dragStart.top + dy - getPaddingTop()) / pitch();
        int lastColumn = TileLayout.COLUMNS - view.cell.span().columns();
        int lastRow = TileLayout.rowsPerPage - view.cell.span().rows();
        if (x < -.85f || x > lastColumn + .85f || y < -.75f || y > lastRow + .75f) return null;
        int column = Math.max(0, Math.min(lastColumn, Math.round(x)));
        int row = page * TileLayout.rowsPerPage + Math.max(0, Math.min(lastRow, Math.round(y)));
        TileLayout.Cell candidate = new TileLayout.Cell(new TileLayout.Position(column, row), view.cell.span());
        return TileLayout.isWithinGrid(candidate) ? candidate : null;
    }

    private void moveDragTile(TileView view) {
        TileLayout.Cell target = findDrop(view, dragDx, dragDy);
        placeDraggedTile(view, target);
        removeCallbacks(settleDragMagnet);
        if (target != null && dragSpeed > .002f) postOnAnimation(settleDragMagnet);
        if (previewLayout != null) {
            if (nearDrop(hoverCell, dragDx, dragDy, PREVIEW_RELEASE_RADIUS)) return;
            setPreview(null);
            hoverCell = null;
        }
        dropCell = null;
        if (target == null || target.equals(view.cell)) {
            clearDropHover();
        } else if (TileLayout.isFree(target, occupied, view.cell)) {
            clearDropHover();
            dropCell = target;
        } else if (!nearDrop(target, dragDx, dragDy, HOVER_RADIUS)) {
            clearDropHover();
        } else if (!Objects.equals(target, hoverCell)
                || Math.hypot(dragDx - hoverDx, dragDy - hoverDy) > dp(9)) {
            removeCallbacks(previewOccupiedDrop);
            hoverDx = dragDx;
            hoverDy = dragDy;
            hoverCell = target;
            postDelayed(previewOccupiedDrop, DROP_DWELL_MS);
        }
        invalidate();
    }

    private void updateDragSpeed(MotionEvent event) {
        long elapsed = event.getEventTime() - lastFingerTime;
        if (elapsed <= 0) return;
        float x = event.getRawX(), y = event.getRawY();
        float speed = (float) Math.hypot(x - lastFingerX, y - lastFingerY) / (pitch() * elapsed);
        if (speed > .0001f) lastFingerMotion = event.getEventTime();
        dragSpeed += (speed - dragSpeed) * Math.min(1, elapsed / 32f);
        lastFingerX = x;
        lastFingerY = y;
        lastFingerTime = event.getEventTime();
    }

    private void settleDragMagnet() {
        if (!moving || gesture == null) return;
        TileLayout.Cell target = findDrop(gesture, dragDx, dragDy);
        if (target == null) return;
        placeDraggedTile(gesture, target);
        if (SystemClock.uptimeMillis() - lastFingerMotion < 140) postOnAnimation(settleDragMagnet);
    }

    private void placeDraggedTile(TileView view, TileLayout.Cell target) {
        moveFrame.set(dragStart);
        moveFrame.offset(dragDx, dragDy);
        if (target != null) {
            float x = cellLeft(target) - moveFrame.left;
            float y = cellTop(target) - moveFrame.top;
            float distance = (float) Math.hypot(x, y) / pitch();
            float speed = dragSpeed * (1 - clampedProgress((SystemClock.uptimeMillis() - lastFingerMotion - 25) / 100f));
            float slow = 1 - blendProgress((speed - .0012f) / .0038f);
            float pull = slow * (1 - blendProgress((distance - .12f) / .43f));
            moveFrame.offset(x * pull, y * pull);
        }
        view.place(moveFrame, false);
    }

    private void clearDropHover() {
        removeCallbacks(previewOccupiedDrop);
        hoverCell = null;
    }

    private boolean nearDrop(TileLayout.Cell target, float dx, float dy, float radius) {
        float x = cellLeft(target);
        float y = cellTop(target);
        return Math.hypot(dragStart.left + dx - x, dragStart.top + dy - y) <= pitch() * radius;
    }

    private void previewOccupiedDrop() {
        if (!moving || gesture == null || hoverCell == null || !nearDrop(hoverCell, dragDx, dragDy, HOVER_RADIUS)) return;
        List<TileLayout.Cell> displaced = TileLayout.afterMove(occupied, gesture.cell, hoverCell);
        if (displaced == null) return;
        dropCell = hoverCell;
        setPreview(displaced);
        invalidate();
    }

    private void setPreview(List<TileLayout.Cell> cells) {
        if (previewLayout == cells) return;
        previewLayout = cells;
        animateLayout = true;
        requestLayout();
    }

    private void commitDrop(TileView view, float dx, float dy) {
        de.robv.android.xposed.XposedBridge.log("[FCT] drop " + view.source.id()
                + " dx=" + (int) dx + " dy=" + (int) dy);
        TileLayout.Cell target = findDrop(view, dx, dy);
        if (target == null || target.equals(view.cell)) return;
        if (TileLayout.isFree(target, occupied, view.cell)) {
            view.cell = target;
        } else {
            List<TileLayout.Cell> placement = target.equals(dropCell) && previewLayout != null
                    ? previewLayout : TileLayout.afterMove(occupied, view.cell, target);
            if (placement == null) return;
            for (int i = 0; i < views.size(); i++) views.get(i).cell = placement.get(i);
        }
        view.manuallyPlaced = true;
        compactCells();
    }

    /** 拖放/缩放之后按视觉顺序重新紧凑排列，避免留下空洞。 */
    private void compactCells() {
        if (freePositions) {
            saveLayout();
            return;
        }
        List<TileView> ordered = new ArrayList<>(views);
        ordered.sort((a, b) -> {
            TileLayout.Cell ca = a.cell, cb = b.cell;
            if (ca == null || cb == null) return 0;
            int ay = ca.position().row(), by = cb.position().row();
            return ay != by ? Integer.compare(ay, by)
                    : Integer.compare(ca.position().column(), cb.position().column());
        });
        List<TileLayout.Span> spans = new ArrayList<>(ordered.size());
        List<TileLayout.Position> none = new ArrayList<>(ordered.size());
        for (TileView view : ordered) {
            spans.add(view.cell == null ? view.initialSize : view.cell.span());
            none.add(null);
        }
        List<TileLayout.Cell> packed = TileLayout.restore(spans, none);
        de.robv.android.xposed.XposedBridge.log("[FCT] compact n=" + ordered.size()
                + " ok=" + (packed != null));
        if (packed == null) return;
        for (int i = 0; i < ordered.size(); i++) ordered.get(i).cell = packed.get(i);
        saveLayout();
        animateLayout = true;
        requestLayout();
    }

    private void scheduleDragPage(float x) {
        if (!(getParent() instanceof Pager pager)) return;
        float viewportX = x - pager.getScrollX();
        int direction = viewportX < dp(32) ? -1 : viewportX > pager.getWidth() - dp(32) ? 1 : 0;
        if (direction == dragPageDirection) return;
        removeCallbacks(turnDragPage);
        dragPageDirection = direction;
        if (direction != 0) postDelayed(turnDragPage, EDGE_PAGE_DELAY_MS);
    }

    private void turnDragPage() {
        if (!moving || gesture == null || !(getParent() instanceof Pager pager)) return;
        int previous = pager.getScrollX();
        if (!pager.showPage(pager.currentPage() + dragPageDirection, false)) return;
        dragDx += pager.getScrollX() - previous;
        clearDropHover();
        setPreview(null);
        moveDragTile(gesture);
    }

    private void finishResize() {
        if (settling) cancelGesture();
    }

    /** 编辑态点选磁贴：只有选中的那个露出缩放把手，避免满屏把手误触。 */
    private void select(TileView view) {
        if (selected == view) return;
        TileView previous = selected;
        selected = view;
        if (previous != null) {
            previous.grip.setVisibility(INVISIBLE);
            previous.selection.setVisibility(INVISIBLE);
        }
        if (editing && view != null) {
            view.grip.setVisibility(VISIBLE);
            view.selection.setVisibility(VISIBLE);
        }
        invalidate();
    }

    private void cancelGesture() {
        if (gesture == null) return;
        TileView view = gesture;
        removeCallbacks(finishResize);
        removeCallbacks(armDrag);
        armed = false;
        removeCallbacks(turnDragPage);
        dragPageDirection = 0;
        removeCallbacks(previewOccupiedDrop);
        removeCallbacks(settleDragMagnet);
        if (settling) changeSize(view, snap);
        if (spring != null) {
            spring.close();
            spring = null;
        }
        view.grip.setDragging(false);
        if (resizing) view.finishResizeVisual();
        if (moving) view.animateDragScale(1f);
        view.setTranslationZ(0);
        gesture = null;
        pointer = -1;
        moving = resizing = resizeMoved = removing = settling = false;
        previewLayout = null;
        resizeTargetLayout = null;
        resizeChoices.clear();
        hoverCell = null;
        dropCell = null;
        animateLayout = true;
        lockGesture(false);
        view.invalidate();
        invalidate();
        requestLayout();
    }

    private List<TileLayout.Cell> resizePlacement(TileView view, TileLayout.Span size) {
        if (lastFullWidthResize != null && lastFullWidthResize.tile() == view
                && lastFullWidthResize.previousSize().equals(size) && lastFullWidthResize.after().equals(occupied)) {
            return lastFullWidthResize.before();
        }
        return TileLayout.afterResize(occupied, view.cell, size, manuallyPlaced);
    }

    private boolean changeSize(TileView view, TileLayout.Span size) {
        previewLayout = null;
        TileLayout.Span previousSize = view.cell.span();
        if (size.equals(previousSize) || !fits(view, size)) return false;
        List<TileLayout.Cell> resized = resizePlacement(view, size);
        de.robv.android.xposed.XposedBridge.log("[FCT] resize " + view.source.id()
                + " " + previousSize.columns() + "x" + previousSize.rows()
                + " -> " + size.columns() + "x" + size.rows()
                + " ok=" + (resized != null));
        if (resized == null) return false;
        lastFullWidthResize = size.columns() == TileLayout.COLUMNS && previousSize.columns() == TileLayout.COLUMNS
                ? new FullWidthResize(view, previousSize, List.copyOf(occupied), resized) : null;
        for (int i = 0; i < views.size(); i++) views.get(i).cell = resized.get(i);
        saveLayout();
        animateLayout = true;
        requestLayout();
        return true;
    }

    private void cycleSize(TileView view) {
        List<TileLayout.Span> sizes = view.source.resizeSizes();
        for (int i = 1; i < sizes.size(); i++) {
            TileLayout.Span next = sizes.get((sizes.indexOf(view.cell.span()) + i) % sizes.size());
            if (next.equals(view.source.allowedSize(next)) && changeSize(view, next)) return;
        }
    }

    void mirrorVerticalRows(List<PanelAnimation.RowPose> nativeRows, float cascade) {
        PanelAnimation.RowPose firstPose = PanelAnimation.RowPose.REST;
        for (PanelAnimation.RowPose candidate : nativeRows) {
            if (candidate != null) {
                firstPose = candidate;
                break;
            }
        }
        PanelAnimation.RowPose pose = firstPose;
        float previousBottom = Float.NEGATIVE_INFINITY;
        for (int first = 0; first < contentRows; ) {
            int pageRow = first % TileLayout.rowsPerPage;
            if (pageRow == 0) {
                previousBottom = Float.NEGATIVE_INFINITY;
                pose = firstPose;
            }
            int end = first + 1;
            while (end < contentRows && joinedRows[end - 1]) end++;
            if (!nativeRows.isEmpty()) {
                PanelAnimation.RowPose candidate = nativeRows.get(Math.min(pageRow, nativeRows.size() - 1));
                if (candidate != null) pose = candidate;
            }
            PanelAnimation.RowPose rowPose = pose.withCascade(firstPose, cascade);
            float bandTop = getPaddingTop() + pageRow * pitch();
            float pivot = clampedProgress(rowPose.pivot()) * unit;
            float proposedTop = bandTop + rowPose.offset() + pivot * (1 - rowPose.scale());
            // A tile spanning two rows makes both rows share a single native motion target.
            float clearance = Math.max(0, previousBottom - proposedTop);
            for (TileView view : views) {
                if (view.cell.row() >= first && view.cell.row() < end) {
                    view.mirrorVerticalPose(rowPose, bandTop + pivot - view.getTop(), clearance);
                }
            }
            previousBottom = proposedTop + clearance + spanPixelsY(end - first) * rowPose.scale();
            first = end;
        }
    }

    void settleVerticalRows() {
        for (TileView view : views) {
            view.mirrorVerticalPose(PanelAnimation.RowPose.REST, view.getHeight() / 2f, 0);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!editing) return;
        Rect clip = canvas.getClipBounds();
        int firstPage = nativeSwipePage >= 0 ? nativeSwipePage : Math.max(0, clip.left / pageStep);
        int lastPage = nativeSwipePage >= 0 ? nativeSwipePage
                : Math.min(pageCount - 1, Math.max(0, clip.right - 1) / pageStep);
        List<TileLayout.Cell> placements = previewLayout == null ? occupied : previewLayout;
        for (int page = firstPage; page <= lastPage; page++) {
            int rowStart = page * TileLayout.rowsPerPage;
            for (int row = rowStart; row < rowStart + TileLayout.rowsPerPage; row++) {
                for (int col = 0; col < TileLayout.COLUMNS; col++) {
                    TileLayout.Cell cell = new TileLayout.Cell(new TileLayout.Position(col, row), TileLayout.Span.SMALL);
                    if (TileLayout.isFree(cell, placements, null)) drawCell(canvas, cell, 0x32dee7ef);
                }
            }
        }
        if (dropCell != null) drawCell(canvas, dropCell, 0xc3b7ddfa);
    }

    private void drawCell(Canvas canvas, TileLayout.Cell cell, int color) {
        float x = cellLeft(cell);
        float y = cellTop(cell);
        float inset = dp(2);
        float left = x + inset;
        float top = y + inset;
        float right = x + spanPixelsX(cell.span().columns()) - inset;
        float bottom = y + spanPixelsY(cell.span().rows()) - inset;
        // 空白格画成圆，和磁贴本身保持一致（原来是 dp(18) 的圆角方）
        float radius = Math.min(right - left, bottom - top) / 2f;
        emptyCell.setColor(color);
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, emptyCell);
    }

    private String localized(String english, String russian) {
        return getResources().getConfiguration().getLocales().get(0).getLanguage().equals("ru")
                ? russian : english;
    }

    static final class Pager extends FrameLayout {
        private final int slop;
        private final Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable followPage = this::followPage;
        private final Runnable fadeIndicator = this::fadeIndicator;
        private float downX, downY;
        private long downTime = -1;
        private boolean paging, catalogOpen, shadeSwipe, editorGestureLocked, nativeGesture;
        private boolean draggableControl, controlGestureLocked;
        private int page, startScroll, laidOutPageStep;
        private ValueAnimator settle;
        private ValueAnimator indicatorFade;
        private float indicatorAlpha, delayedScroll;
        private long previousPageFrame;

        Pager(Context context) {
            super(context);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
            setClipChildren(false);
            setClipToPadding(false);
            setClickable(true);
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
        }

        private TileGrid grid() { return (TileGrid) getChildAt(0); }

        private static float maximumPageLag(int width) { return width * .16f; }

        private int panelWidth() {
            return getParent() instanceof View panel ? panel.getWidth() : getMeasuredWidth();
        }

        static int indicatorSpace(View view) {
            return Math.round(18 * view.getResources().getDisplayMetrics().density);
        }

        int currentPage() { return page; }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
            grid().measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            TileGrid grid = grid();
            grid.layout(0, 0, grid.getMeasuredWidth(), grid.getMeasuredHeight());
            if (laidOutPageStep != grid.pageStep || page >= grid.pageCount) {
                laidOutPageStep = grid.pageStep;
                showPage(Math.min(page, grid.pageCount - 1), false);
            }
            else grid.updatePageAccessibility(page);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (catalogOpen) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                if (settle != null && settle.isRunning()) showPage(page, false);
                downX = event.getRawX();
                downY = event.getRawY();
                downTime = event.getDownTime();
                startScroll = getScrollX();
                paging = false;
                nativeGesture = false;
                editorGestureLocked = false;
                controlGestureLocked = false;
                TileView tile = grid().at(event.getX() + getScrollX(), event.getY());
                draggableControl = !grid().editing && tile != null
                        && (tile.source instanceof NativeWidgets.Slider
                        || tile.source instanceof NativeWidgets.Media && tile.cell.span().rows() > 1);
                resetPageLag();
            }
            boolean handled = super.dispatchTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                downTime = -1;
                editorGestureLocked = false;
                controlGestureLocked = false;
            }
            return handled;
        }

        @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
            // Regular tile descendants can request a lock before the swipe axis is known.
            if (editorGestureLocked || paging || disallow && !draggableControl) return;
            controlGestureLocked = disallow;
            super.requestDisallowInterceptTouchEvent(disallow);
        }

        private void setEditorGestureLocked(boolean lock) {
            editorGestureLocked = lock;
            if (!paging && getParent() != null) getParent().requestDisallowInterceptTouchEvent(lock);
        }

        boolean wantsPageSwipe(MotionEvent event) {
            if (catalogOpen || downTime != event.getDownTime() || event.getActionMasked() != MotionEvent.ACTION_MOVE
                    || event.getPointerCount() != 1) return false;
            if (paging || editorGestureLocked || controlGestureLocked) return true;
            if (nativeGesture) return false;
            float x = event.getRawX() - downX;
            float y = event.getRawY() - downY;
            if (Math.max(Math.abs(x), Math.abs(y)) <= slop) return false;
            if (Math.abs(x) > Math.abs(y) && (x < 0 ? page + 1 < grid().pageCount : page > 0)) return true;
            nativeGesture = true;
            return false;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (editorGestureLocked || controlGestureLocked || !wantsPageSwipe(event)) return false;
            paging = true;
            movePage(event);
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> {
                    if (!paging && !editorGestureLocked && !controlGestureLocked && wantsPageSwipe(event)) {
                        paging = true;
                    }
                    if (paging) movePage(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (paging) {
                        float travel = downX - event.getRawX();
                        int next = event.getActionMasked() == MotionEvent.ACTION_UP
                                && Math.abs(travel) > Math.max(slop * 2, getWidth() * .18f)
                                ? page + (travel > 0 ? 1 : -1) : page;
                        paging = false;
                        showPage(Math.max(0, Math.min(grid().pageCount - 1, next)), true);
                    }
                }
            }
            return true;
        }

        private void movePage(MotionEvent event) {
            int x = startScroll + Math.round(downX - event.getRawX());
            trackPageScroll(Math.max(0, Math.min(grid().pageOffset(grid().pageCount - 1), x)));
            revealIndicator();
        }

        boolean showPage(int next, boolean animate) {
            if (next < 0 || next >= grid().pageCount) return false;
            if (settle != null) settle.cancel();
            page = next;
            grid().updatePageAccessibility(next);
            int target = grid().pageOffset(next);
            if (!animate || target == getScrollX()) {
                scrollTo(target, 0);
                resetPageLag();
                invalidate();
                return true;
            }
            settle = ValueAnimator.ofInt(getScrollX(), target);
            settle.setDuration(235);
            settle.setInterpolator(new DecelerateInterpolator());
            settle.addUpdateListener(frame -> {
                trackPageScroll((int) frame.getAnimatedValue());
            });
            settle.start();
            revealIndicator();
            return true;
        }

        private void trackPageScroll(int x) {
            scrollTo(x, 0);
            if (previousPageFrame == 0) {
                previousPageFrame = SystemClock.uptimeMillis();
                postOnAnimation(followPage);
            }
            updatePageVisibility();
            invalidate();
        }

        private void followPage() {
            long now = SystemClock.uptimeMillis();
            long delta = Math.max(1, Math.min(32, now - previousPageFrame));
            previousPageFrame = now;
            float target = getScrollX();
            delayedScroll += (target - delayedScroll) * (1 - (float) Math.exp(-delta / 55f));
            float lag = target - delayedScroll;
            if (Math.abs(lag) < .5f && !paging && (settle == null || !settle.isRunning())) {
                resetPageLag();
                return;
            }
            float max = maximumPageLag(getWidth());
            grid().applyPageLag(Math.max(-max, Math.min(max, lag)));
            postOnAnimation(followPage);
        }

        private void resetPageLag() {
            removeCallbacks(followPage);
            delayedScroll = getScrollX();
            previousPageFrame = 0;
            grid().applyPageLag(0);
            updatePageVisibility();
        }

        private void revealIndicator() {
            removeCallbacks(fadeIndicator);
            if (indicatorFade != null) indicatorFade.cancel();
            indicatorAlpha = 1;
            postDelayed(fadeIndicator, 850);
            invalidate();
        }

        private void fadeIndicator() {
            indicatorFade = ValueAnimator.ofFloat(indicatorAlpha, 0);
            indicatorFade.setDuration(180);
            indicatorFade.addUpdateListener(frame -> {
                indicatorAlpha = (float) frame.getAnimatedValue();
                invalidate();
            });
            indicatorFade.start();
        }

        void onVerticalPoseChanged() {
            if (indicatorAlpha > 0) invalidate();
        }

        void resetPosition() {
            downTime = -1;
            paging = false;
            controlGestureLocked = false;
            editorGestureLocked = false;
            removeCallbacks(fadeIndicator);
            if (indicatorFade != null) indicatorFade.cancel();
            indicatorAlpha = 0;
            showPage(0, false);
        }

        void setCatalogOpen(boolean open) {
            if (catalogOpen == open) return;
            catalogOpen = open;
            if (open) showPage(page, false);
            downTime = -1;
            paging = false;
            controlGestureLocked = false;
            editorGestureLocked = false;
            setImportantForAccessibility(open ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            invalidate();
        }

        void setHorizontalSwipe(boolean active) {
            if (shadeSwipe == active) return;
            shadeSwipe = active;
            updatePageVisibility();
            invalidate();
        }

        private boolean pageInMotion() {
            return paging || previousPageFrame != 0 || settle != null && settle.isRunning();
        }

        private void updatePageVisibility() {
            grid().showOnlyNativeSwipePage(shadeSwipe && !pageInMotion() ? page : -1);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int save = canvas.save();
            int left = getScrollX();
            int right = left + getWidth();
            boolean moving = pageInMotion();
            if (shadeSwipe && !moving) {
                left -= getRootView().getWidth();
                right += getRootView().getWidth();
            } else if (moving) {
                left -= getLeft();
                right += Math.max(0, panelWidth() - getRight());
            }
            canvas.clipRect(left, 0, right, getHeight());
            super.dispatchDraw(canvas);
            int pages = grid().pageCount;
            if (pages > 1 && !catalogOpen && getWidth() > 0) {
                float step = Math.min(indicatorSpace(this) * .46f, getWidth() / (float) pages);
                float progress = getScrollX() / (float) grid().pageStep;
                // 固定在页容器底部居中，避免最后一页/编辑空行变化时页码跳到网格中间。
                float start = getScrollX() + (getWidth() - step * (pages - 1)) / 2;
                float y = getHeight() - indicatorSpace(this);
                // 页码始终可见（和多页原生控制中心一致）；滑动时临时提亮，编辑态更清晰，
                // 方便找到后面的磁贴并点左上角删除。
                float visibility = Math.max(indicatorAlpha, grid().isEditing() ? .9f : .55f);
                for (int i = 0; i < pages; i++) {
                    float selected = 1 - clampedProgress(Math.abs(progress - i));
                    int alpha = Math.round((96 + (238 - 96) * selected) * visibility);
                    dots.setColor((alpha << 24) | 0xffffff);
                    canvas.drawCircle(start + step * i, y, Math.min(step * .26f, indicatorSpace(this) * .14f), dots);
                }
            }
            canvas.restoreToCount(save);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setScrollable(grid().pageCount > 1);
            if (page > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
            if (page + 1 < grid().pageCount) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return showPage(page + 1, true);
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return showPage(page - 1, true);
            return super.performAccessibilityAction(action, arguments);
        }
    }

    private final class TileView extends FrameLayout {
        final TileSource source;
        final RectF destination = new RectF();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final RectF surface = new RectF();
        final TileLayout.Span initialSize;
        final FrameLayout pageContent, verticalContent;
        final FrameLayout material;
        final View caption, removeHandle;
        final ResizeGrip grip;
        /** 选中态描边层（铺满磁贴，画在最上面） */
        final View selection;
        /** 当前形状的圆角半径，选中描边要用 */
        float shapeCorner;
        final View[] renderers = new View[TileLayout.SIZES.size()];
        final View[] rendererContent = new View[renderers.length];
        final View[] rendererBadges = new View[renderers.length];
        final Rect badgeBounds = new Rect();
        final boolean[] rendererTried = new boolean[renderers.length];
        TileLayout.Cell cell;
        TileSource.State state;
        /** 1x1 显示名称时底部留出的文字带高度 */
        float labelBand;
        /** 磁贴本体（背景+图标）相对格子的缩放，显示名称时 <1 */
        float materialScale = 1;
        Object motion;
        int blurStep;
        int morphGlyphVisibility;
        boolean observing, manuallyPlaced, blending, activeMorph;
        float widthBlend, heightBlend, fullWidthBlend;
        float morphGlyphX, morphGlyphY, morphGlyphSize;
        View nativeView;
        TileLayout.Span renderedSpan;
        /** 本次按压抬起时的本地坐标；仅在真实触摸产生 click 时用于区分圆盘/主体。 */
        float clickUpX, clickUpY;
        boolean clickUpValid;

        TileView(TileSource source) {
            super(TileGrid.this.getContext());
            this.source = source;
            initialSize = source.allowedSize(preferences.size(source.id(), source.defaultSize()));
            manuallyPlaced = preferences.manuallyPlaced(source.id());
            setClipChildren(false);
            setClipToPadding(false);
            verticalContent = new FrameLayout(getContext());
            verticalContent.setClipChildren(false);
            pageContent = new FrameLayout(getContext());
            pageContent.setClipChildren(false);
            pageContent.addView(verticalContent, new FrameLayout.LayoutParams(-1, -1));
            addView(pageContent, new FrameLayout.LayoutParams(-1, -1));
            material = new FrameLayout(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    if (nativeView == null) drawFallback(canvas);
                }
            };
            material.setWillNotDraw(false);
            verticalContent.addView(material, new FrameLayout.LayoutParams(-1, -1));
            caption = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawMaterialContent(canvas);
                }
            };
            caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(caption, new FrameLayout.LayoutParams(-1, -1));
            grip = new ResizeGrip(getContext());
            // 新格子一律先隐藏把手，等用户点选后再显示
            grip.setVisibility(INVISIBLE);
            // 跨在右边缘上：View 宽 24dp，右移 12dp 让胶囊一半露在磁贴外面
            FrameLayout.LayoutParams gripParams = new FrameLayout.LayoutParams(dp(24), dp(46),
                    Gravity.CENTER_VERTICAL | Gravity.RIGHT);
            gripParams.rightMargin = -dp(12);
            verticalContent.setClipChildren(false);
            verticalContent.setClipToPadding(false);
            setClipChildren(false);
            verticalContent.addView(grip, gripParams);
            selection = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawSelection(canvas, this, TileView.this);
                }
            };
            selection.setVisibility(INVISIBLE);
            selection.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(selection, new FrameLayout.LayoutParams(-1, -1));
            removeHandle = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawRemoveHandle(canvas);
                }
            };
            removeHandle.setWillNotDraw(false);
            removeHandle.setVisibility(editing && source.removable() ? VISIBLE : GONE);
            removeHandle.setTranslationZ(dp(1));
            removeHandle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(removeHandle, new FrameLayout.LayoutParams(-1, -1));
            setFocusable(true);
            setOnClickListener(v -> {
                if (!editing && state != null && state.state() != 0) source.click(v);
            });
            setOnLongClickListener(v -> {
                if (editing || state == null || !state.longClick()) return false;
                source.longClick(v);
                return true;
            });
            updateAccessibility();
        }

        void syncRenderer(TileLayout.Span next) {
            if (next.equals(renderedSpan) && !blending) return;
            endActiveMorph();
            if (source.reuseViewOnResize() && nativeView != null) {
                source.resizeView(nativeView, next);
                renderedSpan = next;
                blending = false;
                updateAccessibility();
                return;
            }
            int slot = TileLayout.SIZES.indexOf(next);
            View replacement = obtainRenderer(slot);
            for (int i = 0; i < renderers.length; i++) {
                if (i != slot) releaseRenderer(i);
            }
            renderedSpan = next;
            nativeView = replacement;
            if (nativeView != null) nativeView.setAlpha(1);
            blending = false;
            updateAccessibility();
            material.invalidate();
            caption.invalidate();
        }

        private View obtainRenderer(int slot) {
            if (rendererTried[slot]) return renderers[slot];
            rendererTried[slot] = true;
            View renderer = source.createView(TileLayout.SIZES.get(slot));
            if (renderer != null) {
                renderers[slot] = renderer;
                rendererContent[slot] = source.resizeContent(renderer);
                if (source instanceof NativeTile tile) rendererBadges[slot] = tile.resizeBadge(renderer);
                if (blurStep != 0 && rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(dragBlur[blurStep]);
                }
                renderer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                material.addView(renderer, new FrameLayout.LayoutParams(-1, -1));
            }
            return renderer;
        }

        void releaseNativeView() {
            endActiveMorph();
            for (int i = 0; i < renderers.length; i++) releaseRenderer(i);
            nativeView = null;
            renderedSpan = null;
        }

        private void releaseRenderer(int slot) {
            View renderer = renderers[slot];
            if (renderer != null) {
                if (rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(null);
                    rendererContent[slot] = null;
                }
                material.removeView(renderer);
                source.releaseView(renderer);
                renderers[slot] = null;
                rendererBadges[slot] = null;
            }
            rendererTried[slot] = false;
        }

        void blendResize(float width, float height, int blur) {
            if (nativeView instanceof MediaTileLayout media) {
                media.setResizing(true);
                return;
            }
            blending = true;
            widthBlend = blendProgress(width);
            heightBlend = blendProgress(height);
            fullWidthBlend = source instanceof NativeWidgets.Media ? blendProgress((width - 1) / 2) : 0;
            if (!activeMorph && nativeView != null && source instanceof NativeTile tile && !tile.isThreeStageRinger()
                    && state != null && state.state() == 2) {
                View compact = obtainRenderer(0);
                if (compact != null) {
                    activeMorph = true;
                    compact.setLayoutParams(new FrameLayout.LayoutParams(unit, unit, Gravity.TOP | Gravity.LEFT));
                    compact.setPivotX(0);
                    compact.setPivotY(0);
                    View glyph = rendererContent[0];
                    if (glyph != null) {
                        morphGlyphVisibility = glyph.getVisibility();
                        glyph.setRenderEffect(null);
                        glyph.setVisibility(INVISIBLE);
                    }
                }
            }
            if (nativeView != null && !source.reuseViewOnResize()) {
                for (int i = 0; i < renderers.length; i++) {
                    TileLayout.Span span = TileLayout.SIZES.get(i);
                    // 只给来源真正允许的尺寸建渲染器；比如原生磁贴不支持 1×2/4×1，
                    // 设备空间专用的 3×1 也不应被其它磁贴拿来交叉淡化。
                    float alpha = span.equals(source.allowedSize(span)) ? renderWeight(span) : 0;
                    View renderer = alpha > .005f ? obtainRenderer(i) : renderers[i];
                    if (renderer != null) renderer.setAlpha(activeMorph && i == 0 ? 1 : alpha);
                    if (activeMorph && i != 0 && rendererBadges[i] != null) rendererBadges[i].setAlpha(0);
                }
                if (activeMorph && material.getChildAt(material.getChildCount() - 1) != renderers[0]) {
                    renderers[0].bringToFront();
                }
            }
            setResizeBlur(blur);
            material.invalidate();
            caption.invalidate();
        }

        /**
         * 原生系统磁贴没有 1×2 竖卡模板（见 NativeTile.allowedSize）：形变时不能用 TALL 这一档，
         * 否则 1×1 白圆盘会被 activeMorph 按 TALL 渲染器（其实是 2×2 模板）的图标圆盘放大。
         */
        private boolean noTallMorph() {
            return source instanceof NativeTile
                    && !TileLayout.Span.TALL.equals(source.allowedSize(TileLayout.Span.TALL));
        }

        private float renderWeight(TileLayout.Span span) {
            // 3×1 只有设备空间使用，走 reuseViewOnResize 单视图路径，不参与多渲染器交叉淡化。
            // 之前 columns=3 落进 default 分支，被当成 1 列尺寸拿到和 1×1 相同的权重 1：
            // 任意磁贴缩放时都会多建一个 3×1 原生渲染器，activeMorph 再把 1×1 的白色图标圆盘
            // 按它的圆盘中心/大小放大到 1.68 倍并偏移，就是用户看到的巨幅白圆盖住旁边磁贴。
            if (span.columns() == 3) return 0;
            if (noTallMorph()) {
                // 只保留 1×1 / 2×1 / 2×2 三档，权重和恒为 1：宽度还只有一列时全部算 1×1，
                // 宽度到两列后再按高度在 2×1 与 2×2 之间过渡。
                if (span.equals(TileLayout.Span.SMALL)) return 1 - widthBlend;
                if (span.equals(TileLayout.Span.WIDE)) return widthBlend * (1 - heightBlend);
                if (span.equals(TileLayout.Span.LARGE)) return widthBlend * heightBlend;
                if (span.equals(TileLayout.Span.TALL)) return 0;
            }
            float x = switch (span.columns()) {
                case 4 -> fullWidthBlend;
                case 2 -> widthBlend - fullWidthBlend;
                default -> 1 - widthBlend;
            };
            float y = span.rows() == 2 ? heightBlend : 1 - heightBlend;
            return x * y;
        }

        void placeActiveBadge() {
            if (!activeMorph) return;
            float compactWeight = renderWeight(TileLayout.Span.SMALL);
            float width = Math.min(unit, getWidth()) * compactWeight;
            float height = Math.min(unit, getHeight()) * compactWeight;
            float centerX = width / 2, centerY = height / 2;
            View glyph = rendererContent[0];
            float glyphSize = glyph == null ? 0 : glyph.getWidth() * compactWeight;
            for (int slot = 1; slot < rendererBadges.length; slot++) {
                TileLayout.Span span = TileLayout.SIZES.get(slot);
                float weight = renderWeight(span);
                if (weight == 0) continue;
                float diameter = unit * .67f;
                float x = dp(15) + diameter / 2f;
                float y = span.rows() == 1 ? unit / 2f : x;
                View badge = rendererBadges[slot];
                if (badge != null && badge.getWidth() > 0) {
                    badge.getDrawingRect(badgeBounds);
                    material.offsetDescendantRectToMyCoords(badge, badgeBounds);
                    diameter = Math.min(badgeBounds.width(), badgeBounds.height());
                    x = badgeBounds.exactCenterX();
                    y = badgeBounds.exactCenterY()
                            - (span.rows() == 1 ? (getHeight() - unit) / 2f : 0);
                }
                centerX += x * weight;
                centerY += y * weight;
                width += diameter * weight;
                height += diameter * weight;
                View targetGlyph = rendererContent[slot];
                glyphSize += weight * (targetGlyph != null && targetGlyph.getWidth() > 0
                        ? targetGlyph.getWidth() : diameter * .54f);
            }
            View compact = renderers[0];
            float xScale = width / unit, yScale = height / unit;
            compact.setScaleX(xScale);
            compact.setScaleY(yScale);
            compact.setTranslationX(centerX - width / 2);
            compact.setTranslationY(centerY - height / 2);
            morphGlyphX = centerX;
            morphGlyphY = centerY;
            morphGlyphSize = glyphSize;
            caption.invalidate();
        }

        private void endActiveMorph() {
            if (!activeMorph) return;
            activeMorph = false;
            View compact = renderers[0];
            compact.setTranslationX(0);
            compact.setTranslationY(0);
            compact.setScaleX(1);
            compact.setScaleY(1);
            compact.resetPivot();
            compact.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            if (rendererContent[0] != null) {
                rendererContent[0].setVisibility(morphGlyphVisibility);
            }
            for (int i = 1; i < rendererBadges.length; i++) {
                if (rendererBadges[i] != null) rendererBadges[i].setAlpha(1);
            }
        }

        void finishResizeVisual() {
            if (nativeView instanceof MediaTileLayout media) media.setResizing(false);
            if (source instanceof NativeWidgets.Slider && nativeView != null) source.resizeView(nativeView, cell.span());
            setResizeBlur(0);
            syncRenderer(cell.span());
            material.invalidate();
            caption.invalidate();
        }

        private void setResizeBlur(int step) {
            if (blurStep == step) return;
            blurStep = step;
            caption.setRenderEffect(dragBlur[step]);
            for (int i = 0; i < rendererContent.length; i++) {
                View content = rendererContent[i];
                if (content != null && !(activeMorph && i == 0)) content.setRenderEffect(dragBlur[step]);
            }
        }

        /**
         * 有二级页面的原生磁贴放大到2×1/2×2后，整张卡片由本 TileView 统一命中：
         * 只有原生白色圆形图标盘（OplusQSResizeableTileView.getLeftView()）的圆形范围
         * 走主点击开/关；其余非圆形区域走 secondaryClick 打开系统二级页面。
         * 1×1仍完全交给 ColorOS 原生触摸；编辑态/长按/拖动保持原行为。
         */
        boolean wantsSplitClick() {
            return !editing && nativeView != null && source instanceof NativeTile
                    && state != null && state.secondary() && renderedSpan != null
                    && (renderedSpan.equals(TileLayout.Span.WIDE)
                    || renderedSpan.equals(TileLayout.Span.LARGE));
        }

        boolean usesNativeTouch() {
            return nativeView != null && source.nativeTouch(renderedSpan)
                    && !wantsSplitClick()
                    && !(source instanceof NativeTile && renderedSpan.equals(TileLayout.Span.LARGE));
        }

        /** 用当前真实渲染出的 left_view 边界做圆形命中，适配不同密度/圆盘尺寸/布局偏移。 */
        private boolean isInsideToggleCircle(float x, float y) {
            if (!(source instanceof NativeTile tile) || nativeView == null) return false;
            View circle = tile.toggleCircle(nativeView);
            if (circle == null || circle.getVisibility() != VISIBLE) return false;
            Rect bounds = new Rect();
            circle.getDrawingRect(bounds);
            try {
                material.offsetDescendantRectToMyCoords(circle, bounds);
            } catch (RuntimeException notAttached) {
                return false;
            }
            if (bounds.width() <= 0 || bounds.height() <= 0) return false;
            float dx = (x - bounds.exactCenterX()) / (bounds.width() * .5f);
            float dy = (y - bounds.exactCenterY()) / (bounds.height() * .5f);
            return dx * dx + dy * dy <= 1.0f;
        }

        void updateAccessibility() {
            boolean wrapped = !editing && usesNativeTouch();
            setImportantForAccessibility(wrapped ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_YES);
            if (nativeView != null) nativeView.setImportantForAccessibility(wrapped
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            return !usesNativeTouch() || super.onInterceptTouchEvent(event);
        }

        void start() {
            if (observing) return;
            observing = true;
            source.start(next -> {
                if (!observing) return;
                state = next;
                for (View renderer : renderers) {
                    if (renderer != null) source.updateView(renderer);
                }
                setContentDescription(next.label());
                setStateDescription(next.status());
                material.invalidate();
                caption.invalidate();
                // Content-driven widgets (device space) may fit fewer/more grid columns when
                // their populated card count changes. Defer so the source callback never
                // mutates the occupied layout while a state broadcast is still in flight.
                if (cell != null) {
                    TileLayout.Span preferred = source.preferredSize(cell.span());
                    if (preferred != null && !preferred.equals(cell.span())
                            && preferred.equals(source.allowedSize(preferred))) {
                        post(() -> {
                            if (!observing || cell == null) return;
                            TileLayout.Span wanted = source.preferredSize(cell.span());
                            if (wanted != null && !wanted.equals(cell.span())
                                    && wanted.equals(source.allowedSize(wanted))) {
                                changeSize(TileView.this, wanted);
                            }
                        });
                    }
                }
            });
        }

        void stop() {
            if (!observing) return;
            observing = false;
            source.stop();
        }

        void place(RectF target, boolean animate) {
            if (animate && !isLaidOut()) animate = false;
            if (target == destination && !animate && isLaidOut() && !isLayoutRequested() && getLeft() == target.left
                    && getTop() == target.top && getRight() == target.right && getBottom() == target.bottom) return;
            float x = getX(), y = getY();
            cancelMotion();
            layoutAt(target.left, target.top, target.right, target.bottom);
            if (animate && (Math.abs(x - target.left) > 1 || Math.abs(y - target.top) > 1)) {
                motion = reflow.move(itemAnimator, this, x - target.left, y - target.top);
            }
        }

        void cancelMotion() {
            if (motion != null) {
                reflow.cancel(motion);
                motion = null;
                setTranslationX(0);
                setTranslationY(0);
            }
        }

        void animateDragScale(float scale) {
            pageContent.animate().scaleX(scale).scaleY(scale).setDuration(140).start();
        }

        private void layoutAt(float left, float top, float right, float bottom) {
            int x = Math.round(left), y = Math.round(top);
            int r = Math.round(right), b = Math.round(bottom);
            if (isLayoutRequested() || getMeasuredWidth() != r - x || getMeasuredHeight() != b - y) {
                measure(MeasureSpec.makeMeasureSpec(r - x, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(b - y, MeasureSpec.EXACTLY));
            }
            layout(x, y, r, b);
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            if (nativeView instanceof MediaTileLayout media) {
                media.setGridMetrics(unit, pitch());
            } else if (nativeView != null && source.reuseViewOnResize()) {
                // The native slider resolves its corner radius during measurement.
                float widthProgress = clampedProgress((MeasureSpec.getSize(widthSpec) - unit) / (float) pitchX());
                source.updateShape(nativeView, widthProgress);
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            float widthProgress = clampedProgress((getWidth() - unit) / (float) pitchX());
            float heightProgress = clampedProgress((getHeight() - unit) / (float) pitch());
            float corner = Math.min(getWidth(), getHeight())
                    * (.5f - .28f * Math.min(widthProgress, heightProgress));
            if (source instanceof NativeTile tile) {
                float round = Math.min(getWidth(), getHeight()) / 2f;
                float radius = corner;
                for (int i = 0; i < renderers.length; i++) {
                    if (renderers[i] != null && TileLayout.SIZES.get(i).rows() == 2) {
                        radius = tile.updateSquareMaterial(renderers[i], radius);
                    }
                }
                corner = round + (radius - round) * Math.min(widthProgress, heightProgress);
            } else if (source instanceof NativeWidgets.Media media && nativeView != null) {
                corner = media.cornerRadius(nativeView, corner);
            }
            shapeCorner = Math.max(dp(2), corner);
            grip.followCorner(shapeCorner);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            boolean split = wantsSplitClick();
            int action = event.getActionMasked();
            if (split) {
                if (action == MotionEvent.ACTION_DOWN) {
                    clickUpValid = false;
                } else if (action == MotionEvent.ACTION_UP) {
                    clickUpX = event.getX();
                    clickUpY = event.getY();
                    clickUpValid = true;
                } else if (action == MotionEvent.ACTION_CANCEL) {
                    clickUpValid = false;
                }
            }
            // 其它原生控件保留既有 2×1 右半区打开二级页的兜底；原生磁贴的大卡由 performClick 统一判定。
            if (!split && !editing && state != null && state.secondary() && cell.span().equals(TileLayout.Span.WIDE)
                    && action == MotionEvent.ACTION_UP
                    && event.getX() >= getWidth() * .52f && isPressed()) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.onTouchEvent(cancel);
                cancel.recycle();
                source.secondaryClick(this);
                return true;
            }
            return super.onTouchEvent(event);
        }

        /**
         * 在 View 已确认“这是一次有效点击”（非拖动、非长按、非编辑）后分流。
         * 圆盘内调用 super.performClick()，沿用原 OnClickListener 的 source.click() 开/关；
         * 圆盘外直接调用 source.secondaryClick()，不触发主 OnClick，所以不会顺带切换开关。
         */
        @Override public boolean performClick() {
            if (clickUpValid) {
                float x = clickUpX, y = clickUpY;
                clickUpValid = false;
                if (wantsSplitClick()) {
                    boolean inside = isInsideToggleCircle(x, y);
                    Log.d(ControlCentreModule.TAG, "tile split id=" + source.id()
                            + " span=" + renderedSpan.columns() + "x" + renderedSpan.rows()
                            + " secondary=" + (state != null && state.secondary())
                            + " point=(" + Math.round(x) + "," + Math.round(y) + ")"
                            + " circleHit=" + inside + " action=" + (inside ? "toggle" : "secondary"));
                    if (!inside) {
                        // 与原生 resizeable tile 的二级点击一致传 null；系统 inline detail 的
                        // turnOnSwitchWhenAttach 还会在页面附着时自动开启蓝牙/WLAN，只对这一
                        // 次主体开页做一次性抑制，确保非圆盘区域绝不改变开关状态。
                        ControlCentreModule.armBodyDetailNoAutoEnable(source.id());
                        source.secondaryClick(null);
                        return true;
                    }
                }
            }
            return super.performClick();
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(editing ? View.class.getName() : android.widget.Button.class.getName());
            if (editing) {
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(RESIZE_ACTION,
                        localized("Change size", "Изменить размер")));
                if (source.removable()) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REMOVE_ACTION,
                            localized("Remove", "Удалить")));
                }
            }
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (editing && action == RESIZE_ACTION) {
                cycleSize(this);
                return true;
            }
            if (editing && action == REMOVE_ACTION && source.removable()) {
                remove.accept(source.id());
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        private void drawFallback(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            float radius = Math.min(w, h) * (.49f - .17f * Math.min(
                    Math.max(0, (w - unit) / pitchX()), Math.max(0, (h - unit) / pitch())));
            boolean compact = state != null && w < unit + gap * 1.7f && h < unit + gap * 1.7f;
            boolean active = state != null && (state.state() == 2 || state.state() == 101);
            surface.set(0.7f, 0.7f, w - .7f, h - .7f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(active ? (compact ? 0xfff2f6ff : 0xb632547d) : 0x7b243447);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(editing ? 0x88e4eeff : 0x40e4eeff);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        void mirrorVerticalPose(PanelAnimation.RowPose pose, float pivot, float clearance) {
            verticalContent.setPivotX(getWidth() / 2f);
            verticalContent.setPivotY(pivot);
            verticalContent.setScaleX(pose.scale());
            verticalContent.setScaleY(pose.scale());
            verticalContent.setTranslationY(pose.offset() + clearance);
            verticalContent.setTransitionAlpha(pose.alpha());
        }

        private void drawMaterialContent(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w == 0 || h == 0 || state == null || renderedSpan == null) return;
            if (nativeView == null) {
                boolean compact = w < unit + gap * 1.7f && h < unit + gap * 1.7f;
                drawIcon(canvas, w, h, compact, state.state() == 2 || state.state() == 101);
                drawCaptions(canvas, w, h);
            } else if (source instanceof NativeTile tile) {
                float captionAlpha = 1;
                if (blending && tile.isThreeStageView(renderers[TileLayout.SIZES.indexOf(TileLayout.Span.WIDE)])) {
                    captionAlpha -= renderWeight(TileLayout.Span.WIDE);
                } else if (!blending && tile.isThreeStageView(nativeView)) {
                    captionAlpha = 0;
                }
                drawCaptions(canvas, w, h, captionAlpha);
                if (activeMorph) drawMorphGlyph(canvas);
            } else if (!source.reuseViewOnResize()) {
                float customAlpha = blending ? 1 - renderWeight(TileLayout.Span.LARGE)
                        - renderWeight(TileLayout.Span.FULL_WIDE) - renderWeight(TileLayout.Span.FULL_LARGE)
                        : usesNativeTouch() ? 0 : 1;
                if (customAlpha > .005f) {
                    int layer = customAlpha < 1
                            ? canvas.saveLayerAlpha(0, 0, w, h, Math.round(255 * customAlpha))
                            : canvas.save();
                    drawIcon(canvas, w, h, renderedSpan.equals(TileLayout.Span.SMALL), false);
                    drawCaptions(canvas, w, h);
                    canvas.restoreToCount(layer);
                }
            }
        }

        private void drawMorphGlyph(Canvas canvas) {
            View glyph = rendererContent[0];
            if (glyph == null || morphGlyphSize <= 0 || glyph.getWidth() == 0) return;
            float scale = morphGlyphSize / glyph.getWidth();
            int save = canvas.save();
            canvas.translate(morphGlyphX - morphGlyphSize / 2,
                    morphGlyphY - glyph.getHeight() * scale / 2);
            canvas.scale(scale, scale);
            glyph.draw(canvas);
            canvas.restoreToCount(save);
        }

        private void drawCaptions(Canvas canvas, float w, float h) {
            drawCaptions(canvas, w, h, 1);
        }

        private void drawCaptions(Canvas canvas, float w, float h, float alphaMultiplier) {
            float wide = blending ? widthBlend : renderedSpan.columns() == 2 ? 1 : 0;
            float tall = blending ? (noTallMorph() ? widthBlend * heightBlend : heightBlend)
                    : renderedSpan.rows() == 2 ? 1 : 0;
            float visible = (1 - (1 - tall) * (1 - wide)) * alphaMultiplier;
            if (visible < .005f) {
                // 1x1 磁贴：系统「显示快捷开关名称」开着时，图标下方居中显示名字
                drawCompactLabel(canvas, w, h, alphaMultiplier);
                return;
            }
            float start = Math.min(dp(65), w * .46f);
            float left = start + (dp(14) - start) * tall;
            float middle = h / 2 - dp(3);
            float baseline = middle + (h - dp(34) - middle) * tall;
            float maxWidth = w - left - dp(12);
            int alpha = Math.round(255 * visible) << 24;
            drawText(canvas, state.label(), left, baseline, maxWidth, sp(14),
                    alpha | 0xf5f5f5, LABEL_FONT);
            drawText(canvas, state.status(), left, baseline + dp(17), maxWidth, sp(12),
                    (Math.round(255 * visible * .8f) << 24) | 0xe9edf2,
                    Typeface.DEFAULT);
        }

        private void drawCompactLabel(Canvas canvas, float w, float h, float alphaMultiplier) {
            if (!showLabels() || renderedSpan == null) return;
            if (renderedSpan.columns() != 1 || renderedSpan.rows() != 1) return;
            if (alphaMultiplier < .005f) return;
            CharSequence label = state.label();
            if (TextUtils.isEmpty(label)) return;
            text.setColor((Math.round(255 * Math.min(1f, alphaMultiplier)) << 24) | 0xf0f4f8);
            text.setTextSize(sp(9.5f));
            text.setTypeface(LABEL_FONT);
            text.setTextAlign(Paint.Align.CENTER);
            // 名字画在磁贴**下面**的空隙里，磁贴本身保持原大小；文字尽量用满格子宽度
            float maxWidth = Math.max(0, w - dp(2));
            if (maxWidth <= 0) return;
            CharSequence line = TextUtils.ellipsize(label, text, maxWidth, TextUtils.TruncateAt.END);
            canvas.drawText(line, 0, line.length(), w / 2f, h + rowGap() * .55f, text);
        }

        private void drawIcon(Canvas canvas, float w, float h, boolean compact, boolean active) {
            float iconSize = Math.min(unit * .37f, dp(36));
            float horizontal = Math.max(0, Math.min(1, (w - unit) / pitchX()));
            float vertical = Math.max(0, Math.min(1, (h - unit) / pitch()));
            float effectiveHeight = h * materialScale;
            float ix = w / 2 + (dp(27) - w / 2) * horizontal;
            float iy = effectiveHeight / 2 + (dp(28) - effectiveHeight / 2) * vertical;
            int iconColor = active && compact ? state.tint() : Color.WHITE;
            if (state.state() == 0) iconColor = 0xff99a3ae;
            if (state.icon() != null) {
                state.icon().setTint(iconColor);
                state.icon().setBounds(Math.round(ix - iconSize / 2), Math.round(iy - iconSize / 2),
                        Math.round(ix + iconSize / 2), Math.round(iy + iconSize / 2));
                state.icon().draw(canvas);
            } else {
                text.setColor(iconColor);
                text.setTextSize(iconSize);
                text.setTypeface(Typeface.DEFAULT);
                text.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(state.glyph(), ix, iy - (text.ascent() + text.descent()) / 2, text);
            }
        }

        private void drawText(Canvas canvas, CharSequence content, float left, float baseline, float maxWidth,
                              float size, int color, Typeface font) {
            if (TextUtils.isEmpty(content) || maxWidth <= 0) return;
            text.setColor(color);
            text.setTextSize(size);
            text.setTypeface(font);
            text.setTextAlign(Paint.Align.LEFT);
            CharSequence line = TextUtils.ellipsize(content, text, maxWidth, TextUtils.TruncateAt.END);
            canvas.drawText(line, 0, line.length(), left, baseline, text);
        }

        private void drawRemoveHandle(Canvas canvas) {
            if (!source.removable()) return;
            paint.setColor(0xffe6edf9);
            canvas.drawCircle(dp(10), dp(10), dp(9), paint);
            paint.setColor(0xff304258);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(dp(6), dp(10), dp(14), dp(10), paint);
        }
    }
}
