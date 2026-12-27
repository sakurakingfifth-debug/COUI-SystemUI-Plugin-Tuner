package immo.controlcentre;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PanelSession implements ViewTreeObserver.OnPreDrawListener {
    static final class Api {
        private static final String QS = "com.oplus.systemui.plugins.qs.";
        private static final String CUSTOM = QS + "customize.";
        final Class<?> controller, tileViewModel;
        final Field root, stub, tilePanel, personal, other, indicator, personalComponent, otherComponent;
        final Field mountLeft, mountRight, mountTop;
        final Constructor<?> mountLayout;
        final Field viewModel, editing, adding, disabled, tracking, closing;
        final Method fullyExpanded, fullyCollapsed;
        final Method normalState, personalTiles, otherTiles, data, spec, tile, sendIntent;
        final Method specialMode, flowValue;
        final Object specialModeProvider;
        final Constructor<?> removeIntent;
        final Object targetPersonal, targetOther;
        final NativeTile.Api tileApi;
        final NativeWidgets.Api widgets;
        final ResizeSpring.Api resize;
        final PanelAnimation animation;
        final NativeReflow reflow;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            controller = loader.loadClass(QS + "OplusQSRootViewComponent");
            root = ControlCentreModule.field(controller.getSuperclass(), "mView");
            stub = ControlCentreModule.field(controller, "stub");
            tilePanel = ControlCentreModule.field(controller, "panelContainer");
            Class<?> mountParams = loader.loadClass("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams");
            mountLayout = mountParams.getConstructor(int.class, int.class);
            mountLeft = mountParams.getField("leftToLeft");
            mountRight = mountParams.getField("rightToRight");
            mountTop = mountParams.getField("topToTop");
            personal = ControlCentreModule.field(controller, "personalContainerView");
            other = ControlCentreModule.field(controller, "otherTilesContainerView");
            indicator = ControlCentreModule.field(controller, "pageIndicatorParent");
            personalComponent = ControlCentreModule.field(controller, "qsPersonalComponent");
            otherComponent = ControlCentreModule.field(controller, "qsOtherTilesComponent");
            viewModel = ControlCentreModule.field(personalComponent.getType(), "editViewModel");
            editing = ControlCentreModule.field(controller, "isEditMode");
            adding = ControlCentreModule.field(controller, "isAddingMode");
            disabled = ControlCentreModule.field(controller, "qsDisabled");
            tracking = ControlCentreModule.field(controller, "isTracking");
            closing = ControlCentreModule.field(controller, "isClosing");
            fullyExpanded = controller.getMethod("isFullyExpanded");
            fullyCollapsed = controller.getMethod("isFullyCollapsed");
            normalState = viewModel.getType().getDeclaredMethod("getNormalState");
            personalTiles = normalState.getReturnType().getDeclaredMethod("getAllPersonalTiles");
            otherTiles = normalState.getReturnType().getDeclaredMethod("getOtherAddedTiles");

            Class<?> grid = loader.loadClass("com.oplusos.systemui.common.viewholder.GridData");
            data = grid.getDeclaredMethod("getData");
            tileViewModel = loader.loadClass(CUSTOM + "view.viewholder.TileViewModel");
            spec = tileViewModel.getDeclaredMethod("getSpec");
            tile = tileViewModel.getDeclaredMethod("getQsTile");
            Class<?> target = loader.loadClass(CUSTOM + "viewmodel.IntentTarget");
            Class<?> intent = loader.loadClass(CUSTOM + "viewmodel.TileEditIntent");
            removeIntent = loader.loadClass(intent.getName() + "$RemoveOneTileIntent")
                    .getDeclaredConstructor(grid);
            sendIntent = viewModel.getType().getDeclaredMethod("sendIntent", intent, target);
            targetPersonal = target.getField("PERSONAL_LIST").get(null);
            targetOther = target.getField("OTHER_LIST").get(null);

            Class<?> special = loader.loadClass(QS + "OplusQSSpecialModeProvider");
            Object companion = special.getField("Companion").get(null);
            specialModeProvider = companion.getClass().getMethod("getInstance").invoke(companion);
            specialMode = special.getMethod("getSuperPowerSaveMode");
            flowValue = specialMode.getReturnType().getMethod("getValue");
            tileApi = new NativeTile.Api(loader);
            widgets = new NativeWidgets.Api(loader, viewModel.getType(), stub.getType());
            resize = new ResizeSpring.Api(loader);
            animation = new PanelAnimation(loader, controller, personalComponent.getType(), otherComponent.getType());
            reflow = new NativeReflow(loader, personalComponent.getType());
        }
    }

    private record Entry(TileSource source, Object data, Object target) {}

    private final Api api;
    private final Object controller, model, stub, personalMotion, otherMotion;
    private final FrameLayout root;
    private final ViewGroup tilePanel;
    private final View personal, other, indicator;
    private final TileGrid.Pager scroll;
    private final TileGrid grid;
    private final NativeWidgets.SliderPair sliderPair;
    private final GridPreferences preferences;
    private final SharedPreferences settings;
    private final KeyguardManager keyguard;
    private final Rect box = new Rect();
    private final ViewTreeObserver observer;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener;
    private final Runnable applySettings = this::loadSetting;
    private final ViewGroup.MarginLayoutParams mountParams;
    private final int swipeOverflowTag;
    private Map<String, Entry> entries = Map.of();
    private Object lastState;
    private final Set<Class<?>> skippedTileTypes = new HashSet<>();
    private boolean active;
    private boolean closed;
    private boolean enabled;
    private boolean deviceSpaceEnabled = true;
    private float openingCascade = 1;
    private boolean animationBound;
    /**
     * 当前这轮纵向手势是面板已展开后的向下越界回弹（或随后从该越界状态回位）。
     * 原生这里只做非等比的行位移；用户设置的“展开级联”只能用于真正开合动画，
     * 不能把回弹位移差继续按百分比放大，否则松手时整组磁贴会被额外拉扯、收紧。
     */
    private boolean overscrollPose;
    private boolean swipeBound;
    private boolean verticalActive;
    private final List<PanelAnimation.RowPose> nativeRows = new ArrayList<>();
    private int normalTop;
    private int originalPersonalAccessibility, originalOtherAccessibility;
    private int personalVisibility, otherVisibility, indicatorVisibility;
    /**
     * ColorOS 横屏额外把常用磁贴复制到 other_tiles_land_left_container 作为底部快捷行。
     * 自定义网格已包含这些磁贴并在横屏重新排成 8×4；不隐藏原厂快捷行就会叠在第四行上。
     * 只在横屏且自定义网格激活时隐藏；横屏内停用时恢复原值，转回竖屏则收离原厂布局。
     */
    private View landscapeOtherTiles;
    private int landscapeOtherVisibility;
    private boolean landscapeOtherHidden;
    /** 横屏底部快捷行自带一套原生页码点；自定义 Pager 自己绘制页码点，二者只保留后者。 */
    private View landscapeIndicator;
    private int landscapeIndicatorVisibility;
    private boolean landscapeIndicatorHidden;
    /** 原厂「设备空间」行高度：保留它，网格让出顶部这么多空间 */
    private boolean originalClipChildren;
    private boolean originalClipPadding, nativeHorizontalSwipe;

    PanelSession(Api api, Object controller, FrameLayout root, SharedPreferences settings)
            throws ReflectiveOperationException {
        this.api = api;
        this.controller = controller;
        this.root = root;
        stub = api.stub.get(controller);
        Object personalController = api.personalComponent.get(controller);
        personalMotion = api.animation.personalDelegate.get(personalController);
        otherMotion = api.animation.otherDelegate.get(api.otherComponent.get(controller));
        tilePanel = (ViewGroup) api.tilePanel.get(controller);
        personal = (View) api.personal.get(controller);
        other = (View) api.other.get(controller);
        swipeOverflowTag = other.getResources().getIdentifier(PanelAnimation.SWIPE_OVERFLOW_TAG,
                "id", "com.android.systemui");
        indicator = (View) api.indicator.get(controller);
        model = api.viewModel.get(personalController);
        Context context = root.getContext();
        sliderPair = NativeWidgets.SliderPair.create(api.widgets, other.getContext(), model);
        keyguard = context.getSystemService(KeyguardManager.class);
        Context storage = context.createDeviceProtectedStorageContext();
        this.settings = settings;
        preferences = new GridPreferences(storage.getSharedPreferences(
                "immo.controlcentre.systemui", Context.MODE_PRIVATE));
        grid = new TileGrid(context, preferences, this::remove, api.resize, api.reflow,
                api.reflow.animator(personalController));
        scroll = new TileGrid.Pager(context);
        scroll.setId(View.generateViewId());
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        mountParams = (ViewGroup.MarginLayoutParams) api.mountLayout.newInstance(0, 0);
        api.mountLeft.setInt(mountParams, 0);
        api.mountRight.setInt(mountParams, 0);
        api.mountTop.setInt(mountParams, 0);
        settingsListener = (preferences, key) -> {
            if (key == null || immo.compat.GlobalPrefs.ENABLED.equals(key)
                    || immo.compat.GlobalPrefs.CASCADE.equals(key)
                    || immo.compat.GlobalPrefs.FREE.equals(key)) {
                root.post(applySettings);
            }
        };
        settings.registerOnSharedPreferenceChangeListener(settingsListener);
        observer = root.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        loadSetting();
    }

    private void loadSetting() {
        if (closed) return;
        try {
            enabled = settings.getBoolean(immo.compat.GlobalPrefs.ENABLED, false);
            openingCascade = Math.max(0, Math.min(200, settings.getInt(immo.compat.GlobalPrefs.CASCADE, 100))) / 100f;
            grid.setFreePositions(settings.getBoolean(immo.compat.GlobalPrefs.FREE, false));
            deviceSpaceEnabled = settings.getBoolean(immo.compat.GlobalPrefs.DEVICE_SPACE, true);
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to read the grid setting", error);
        }
        if (!enabled) deactivate();
        root.invalidate();
    }

    @Override public boolean onPreDraw() {
        if (closed) return true;
        try {
            boolean eligible = enabled && !keyguard.isDeviceLocked()
                    && !api.disabled.getBoolean(controller)
                    && !Boolean.TRUE.equals(api.flowValue.invoke(api.specialMode.invoke(api.specialModeProvider)));
            if (!eligible) {
                deactivate();
                return true;
            }
            Object state = api.normalState.invoke(model);
            if (state != lastState) {
                readTiles(state);
                lastState = state;
            }
            if (!grid.hasTiles() || (sliderPair != null && sliderPair.failed())) {
                deactivate();
                return true;
            }

            boolean editing = api.editing.getBoolean(controller);
            boolean adding = api.adding.getBoolean(controller);
            boolean resting = (boolean) api.fullyExpanded.invoke(controller)
                    && !api.tracking.getBoolean(controller) && !api.closing.getBoolean(controller);
            boolean horizontalSwipe = nativeHorizontalSwipe
                    || swipeOverflowTag != 0 && Boolean.TRUE.equals(other.getTag(swipeOverflowTag));
            scroll.setHorizontalSwipe(horizontalSwipe);
            int panelTop = topWithinRoot(tilePanel);
            int top = Math.min(topWithinRoot(personal), topWithinRoot(other)) - panelTop;
            if (resting && !editing && top > 0) normalTop = top;
            if (normalTop > 0) top = normalTop;
            int bottom = Math.min(tilePanel.getHeight() - tilePanel.getPaddingBottom(),
                    root.getHeight() - panelTop - dp(28));
            if (top < 0 || bottom - top < dp(80)) {
                if (!horizontalSwipe) deactivate();
                return true;
            }
            int width = Math.min(root.getWidth() - 2 * dp(32),
                    tilePanel.getWidth() - tilePanel.getPaddingLeft() - tilePanel.getPaddingRight());
            if (width <= 0) return true;
            int topMargin = Math.max(0, top - tilePanel.getPaddingTop());
            if (mountParams.topMargin != topMargin || mountParams.height != bottom - top
                    || mountParams.width != width) {
                Log.i(ControlCentreModule.TAG, "grid geometry orientation="
                        + root.getResources().getConfiguration().orientation
                        + " root=" + root.getWidth() + "x" + root.getHeight()
                        + " tilePanel=" + tilePanel.getWidth() + "x" + tilePanel.getHeight()
                        + " top=" + top + " bottom=" + bottom + " width=" + width
                        + " rowsPerPage=" + TileLayout.rowsPerPage);
                mountParams.topMargin = topMargin;
                mountParams.height = bottom - top;
                mountParams.width = width;
                if (active) scroll.setLayoutParams(mountParams);
            }
            scroll.setCatalogOpen(adding);
            grid.setEditing(editing && !adding);
            activate();
            grid.setListening(root.isShown() && tilePanel.isShown());
            if (root.isShown()) mirrorVerticalRows(editing, resting);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(ControlCentreModule.TAG, "Switching back to the stock panel", error);
            close();
        }
        return true;
    }

    private int topWithinRoot(View view) {
        box.set(0, 0, view.getWidth(), view.getHeight());
        root.offsetDescendantRectToMyCoords(view, box);
        return box.top;
    }

    private int dp(int value) {
        return Math.round(root.getResources().getDisplayMetrics().density * value);
    }

    boolean hasSwipeTargets(Object owner) {
        return owner == controller && active && enabled;
    }

    /** 供大时钟 Hook 判断当前显示的是否为控制中心页；通知中心页不会命中。 */
    boolean isControlCenterVisible() {
        return active && enabled && root.isShown() && tilePanel.isShown();
    }

    /**
     * 控制中心页不仅仅是“可见”，还必须已经是 OplusPanelViewPager 中唯一显示的子页。
     * 手势切换期间两页可能同时保持可见/绘制，此时通知页的版式必须继续有效；
     * 等通知页子视图真正隐藏、只剩控制中心页时才撤销头部让位，避免切换中提前跳动。
     */
    boolean isControlCenterForeground() {
        if (!isControlCenterVisible() || root.getVisibility() != View.VISIBLE) return false;
        View parent = root.getParent() instanceof View ? (View) root.getParent() : null;
        if (!(parent instanceof ViewGroup)) return true;
        ViewGroup pager = (ViewGroup) parent;
        for (int i = 0; i < pager.getChildCount(); i++) {
            View sibling = pager.getChildAt(i);
            if (sibling != root && sibling.getVisibility() == View.VISIBLE) return false;
        }
        return true;
    }

    /**
     * 控制中心是否仍真正遮住通知页。返回通知页有两条系统动画：
     * ① 纵向返回：控制中心根页保持显示但 alpha 从 1 降到 0，通知页在下方显现；
     * ② 横向右滑：两页 alpha 都是 1，控制中心根页 translationX 向正方向滑出，通知页从左侧滑入。
     * 两种情况下都应立即把通知页的大时钟/日期交还系统过渡，不能等控制中心根页彻底隐藏。
     */
    boolean isControlCenterMaskingNotification() {
        if (!isControlCenterVisible() || root.getVisibility() != View.VISIBLE) return false;
        if (root.getAlpha() < 0.999f || root.getTranslationX() > 0.5f) return false;
        // 左右滑动的横向过渡中通知页本身仍完全不透明，只是随分页器平移；此时控制中心没有盖住它，
        // 大时钟与日期应跟着通知页滑入/滑出，不能一滑动就被透明化。
        View notificationPage = notificationPage();
        return notificationPage == null || notificationPage.getVisibility() != View.VISIBLE
                || notificationPage.getAlpha() < 0.999f;
    }

    /**
     * 控制中心是否正在纵向淡出。ColorOS 从磁贴页返回通知页时只缩小/淡化根页，
     * alpha 很早便低于 0.999 而仍保持可见；横向分页则保持根页尺寸和 alpha 不变。
     */
    boolean isControlCenterFadingVertically() {
        if (!isControlCenterVisible() || root.getVisibility() != View.VISIBLE
                || root.getTranslationX() > 0.5f) return false;
        return root.getAlpha() < 0.999f || root.getScaleX() < 0.999f;
    }

    /** 控制中心根页是否仍有像素留在屏幕内，包含横向滑出/滑入的过渡阶段。 */
    boolean isControlCenterOnScreen() {
        if (!active || !enabled || !root.isShown() || root.getVisibility() != View.VISIBLE
                || root.getAlpha() <= 0.001f) return false;
        Rect visible = new Rect();
        return root.getGlobalVisibleRect(visible) && visible.width() > 0 && visible.height() > 0;
    }

    private View notificationPage() {
        if (!(root.getParent() instanceof ViewGroup)) return null;
        ViewGroup pager = (ViewGroup) root.getParent();
        for (int i = 0; i < pager.getChildCount(); i++) {
            View child = pager.getChildAt(i);
            if (child != root) return child;
        }
        return null;
    }

    /** 横向切页时通知页当前的 translationX；日期叠加它即可与大时钟使用同一段页面位移。 */
    float notificationPageTranslationX() {
        View page = notificationPage();
        return page == null ? 0f : page.getTranslationX();
    }

    Object controller() { return controller; }

    boolean wantsGridSwipe(Object owner, MotionEvent event) {
        return (owner == root || owner instanceof ViewGroup parent && isUnder(parent)) && wantsGridSwipe(event);
    }

    boolean wantsGridSwipe(MotionEvent event) {
        return active && scroll.wantsPageSwipe(event);
    }

    void setNativeHorizontalSwipe(boolean activeSwipe) {
        nativeHorizontalSwipe = activeSwipe;
        scroll.setHorizontalSwipe(activeSwipe);
    }

    void resetPageWhenCollapsed() throws ReflectiveOperationException {
        if (active && !root.isShown() && (boolean) api.fullyCollapsed.invoke(controller)) {
            scroll.resetPosition();
        }
    }

    private boolean isUnder(ViewGroup ancestor) {
        for (var parent = root.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == ancestor) return true;
        }
        return false;
    }

    PanelAnimation.SwipeTargets horizontalTargets() {
        PanelAnimation.SwipeTargets targets = grid.horizontalTargets(scroll.currentPage(), id -> {
                    Entry entry = entries.get(id);
                    return entry != null && entry.target() == api.targetOther;
                });
        if (!swipeBound && !targets.all().isEmpty()) {
            swipeBound = true;
            Log.i(ControlCentreModule.TAG, "Native horizontal swipe bound to " + targets.all().size()
                    + " tiles with " + targets.trailing().size() + " lower edge targets");
        }
        return targets;
    }

    boolean isStockTile(View view) {
        if (view == personal || view == other) return true;
        for (android.view.ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == personal || parent == other) return true;
            if (parent == root) return false;
        }
        return false;
    }

    private void mirrorVerticalRows(boolean editing, boolean expanded) throws ReflectiveOperationException {
        if (editing) {
            settleVerticalRows();
            return;
        }
        PanelAnimation animation = api.animation;
        Object animator = animation.animator.invoke(controller);
        Object chain = animation.elementsChain.invoke(animator);
        boolean draggingPastEnd = animation.draggingPastEnd.getBoolean(chain);
        if (draggingPastEnd) overscrollPose = true;
        // The native overscroll spring can still hold the rows while the rebound chain is idle.
        boolean atRest = expanded && !draggingPastEnd
                && !(boolean) animation.fractionRunning.invoke(animator)
                && (boolean) animation.isIdle.invoke(animation.springSystem.get(chain));
        if (atRest && !verticalActive) return;
        nativeRows.clear();
        atRest &= readNativeRows(personalMotion, animator, atRest);
        atRest &= readNativeRows(otherMotion, animator, atRest);
        float cascade = overscrollPose || api.closing.getBoolean(controller) ? 1f : openingCascade;
        if (atRest) {
            settleVerticalRows();
            return;
        }
        verticalActive = true;
        scroll.setPivotX(scroll.getWidth() / 2f);
        scroll.setPivotY(personal.getPivotY());
        scroll.setScaleX(personal.getScaleX());
        scroll.setScaleY(personal.getScaleY());
        scroll.setTranslationY(personal.getTranslationY());
        grid.mirrorVerticalRows(nativeRows, cascade);
        scroll.onVerticalPoseChanged();
        if (!animationBound && !nativeRows.isEmpty()) {
            animationBound = true;
            Log.i(ControlCentreModule.TAG, "Native vertical row poses bound to grid");
        }
    }

    private boolean readNativeRows(Object component, Object animator, boolean checkAtRest)
            throws ReflectiveOperationException {
        PanelAnimation animation = api.animation;
        int count = (int) animation.rowCount.invoke(component);
        boolean atRest = true;
        for (int i = 0; i < count; i++) {
            View row = (View) animation.rowView.invoke(component, i);
            nativeRows.add(PanelAnimation.RowPose.read(row));
            if (checkAtRest && row != null && (boolean) animation.isAnimating.invoke(animator, row)) {
                atRest = false;
                checkAtRest = false;
            }
        }
        return atRest;
    }

    private void settleVerticalRows() {
        overscrollPose = false;
        if (!verticalActive) return;
        verticalActive = false;
        scroll.setScaleX(1);
        scroll.setScaleY(1);
        scroll.setTranslationY(0);
        grid.settleVerticalRows();
        scroll.onVerticalPoseChanged();
    }

    private void activate() {
        if (!active) {
            originalPersonalAccessibility = personal.getImportantForAccessibility();
            originalOtherAccessibility = other.getImportantForAccessibility();
            personalVisibility = personal.getVisibility();
            otherVisibility = other.getVisibility();
            indicatorVisibility = indicator.getVisibility();
            originalClipChildren = tilePanel.getClipChildren();
            originalClipPadding = tilePanel.getClipToPadding();
            tilePanel.setClipChildren(false);
            tilePanel.setClipToPadding(false);
            tilePanel.addView(scroll, mountParams);
            active = true;
            personal.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            other.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            Log.i(ControlCentreModule.TAG, "Unified tiles mounted in the native panel");
        }
        personalVisibility = hideStock(personal, personalVisibility);
        otherVisibility = hideStock(other, otherVisibility);
        indicatorVisibility = hideStock(indicator, indicatorVisibility);
        syncLandscapeOtherTiles();
    }




    private int hideStock(View stock, int original) {
        int visibility = stock.getVisibility();
        if (visibility == View.VISIBLE) stock.setVisibility(View.INVISIBLE);
        return visibility == View.INVISIBLE ? original : visibility;
    }

    /** 横屏时收起原厂底部快捷磁贴行；竖屏及停用/退出时绝不改动它。 */
    private void syncLandscapeOtherTiles() {
        boolean landscape = root.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (!landscape) {
            restoreLandscapeOtherTiles();
            return;
        }
        if (landscapeOtherTiles != null && landscapeOtherTiles.getParent() == null) {
            landscapeOtherTiles = null;
            landscapeOtherHidden = false;
        }
        if (landscapeOtherTiles == null) {
            int id = other.getResources().getIdentifier(
                    "other_tiles_land_left_container", "id", "com.android.systemui");
            if (id == 0) return;
            landscapeOtherTiles = root.findViewById(id);
            if (landscapeOtherTiles == null) return;
            landscapeOtherVisibility = landscapeOtherTiles.getVisibility();
            landscapeOtherHidden = true;
        }
        if (landscapeOtherTiles.getVisibility() == View.VISIBLE) {
            // 数据晚到或面板重建时原厂可能稍后才把快捷行显示出来；此刻的 VISIBLE 才是停用时该还原的状态。
            landscapeOtherVisibility = View.VISIBLE;
            landscapeOtherTiles.setVisibility(View.INVISIBLE);
        }
        if (landscapeIndicator != null && landscapeIndicator.getParent() == null) {
            landscapeIndicator = null;
            landscapeIndicatorHidden = false;
        }
        if (landscapeIndicator == null) {
            int id = other.getResources().getIdentifier(
                    "qs_page_indicator", "id", "com.android.systemui");
            if (id != 0) landscapeIndicator = root.findViewById(id);
            if (landscapeIndicator != null) {
                landscapeIndicatorVisibility = landscapeIndicator.getVisibility();
                landscapeIndicatorHidden = true;
            }
        }
        if (landscapeIndicator != null && landscapeIndicator.getVisibility() == View.VISIBLE) {
            landscapeIndicatorVisibility = View.VISIBLE;
            landscapeIndicator.setVisibility(View.INVISIBLE);
        }
    }

    private void restoreLandscapeOtherTiles() {
        // 转回竖屏时原厂本就不会显示这两个横屏附加控件，收为 GONE，避免把空的
        // 横屏快捷容器留在竖屏无障碍树里；仅在本轮仍处于横屏（停用/退出）时还原原值。
        boolean stillLandscape = root.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (landscapeOtherTiles != null && landscapeOtherHidden) {
            int current = landscapeOtherTiles.getVisibility();
            if (stillLandscape) {
                if (current == View.INVISIBLE) {
                    landscapeOtherTiles.setVisibility(landscapeOtherVisibility);
                }
            } else if (current != View.GONE) {
                landscapeOtherTiles.setVisibility(View.GONE);
            }
        }
        landscapeOtherTiles = null;
        landscapeOtherHidden = false;
        if (landscapeIndicator != null && landscapeIndicatorHidden) {
            int current = landscapeIndicator.getVisibility();
            if (stillLandscape) {
                if (current == View.INVISIBLE) {
                    landscapeIndicator.setVisibility(landscapeIndicatorVisibility);
                }
            } else if (current != View.GONE) {
                landscapeIndicator.setVisibility(View.GONE);
            }
        }
        landscapeIndicator = null;
        landscapeIndicatorHidden = false;
    }

    private void deactivate() {
        settleVerticalRows();
        scroll.setHorizontalSwipe(false);
        if (!active) return;
        active = false;
        swipeBound = false;
        nativeHorizontalSwipe = false;
        tilePanel.removeView(scroll);
        tilePanel.setClipChildren(originalClipChildren);
        tilePanel.setClipToPadding(originalClipPadding);
        personal.setImportantForAccessibility(originalPersonalAccessibility);
        other.setImportantForAccessibility(originalOtherAccessibility);
        personal.setVisibility(personalVisibility);
        other.setVisibility(otherVisibility);
        indicator.setVisibility(indicatorVisibility);
        restoreLandscapeOtherTiles();
        grid.resetHorizontalTargets();
        grid.setListening(false);
    }

    void close() {
        if (closed) return;
        closed = true;
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        settings.unregisterOnSharedPreferenceChangeListener(settingsListener);
        root.removeCallbacks(applySettings);
        deactivate();
        scroll.resetPosition();
        grid.dispose();
    }

    private void readTiles(Object state) throws ReflectiveOperationException {
        Map<String, Entry> next = new LinkedHashMap<>();
        readEntries(state, next);
        List<TileSource> sources = new ArrayList<>();
        next.values().forEach(entry -> sources.add(entry.source()));
        List<TileSource> previous = new ArrayList<>();
        entries.values().forEach(entry -> previous.add(entry.source()));
        if (!sources.equals(previous)) grid.submit(sources);
        entries = next;
    }

    private void readEntries(Object state, Map<String, Entry> result) throws ReflectiveOperationException {
        // 独立QS把设备空间作为原生 QsPanelPlugin(innerFake_device)提供，不在下面两个
        // TileViewModel列表中。插件已连接时把真正的原生面板作为首个 widget 纳入网格；
        // id沿用系统 spec，后续布局保存/位置恢复与其它widget一致。
        Entry oldDevice = entries.get(DeviceSpaceSource.ID);
        TileSource deviceSpace = oldDevice != null && oldDevice.source() instanceof DeviceSpaceSource
                ? oldDevice.source() : new DeviceSpaceSource(other.getContext());
        if (deviceSpaceEnabled) {
            result.put(DeviceSpaceSource.ID, new Entry(deviceSpace, null, api.targetOther));
        }
        addTiles(result, (List<?>) api.personalTiles.invoke(state), api.targetPersonal);
        addTiles(result, (List<?>) api.otherTiles.invoke(state), api.targetOther);
    }

    private void addTiles(Map<String, Entry> result, List<?> values, Object target)
            throws ReflectiveOperationException {
        Context context = other.getContext();
        for (Object value : values) {
            Object data = api.data.invoke(value);
            if (data == null) continue;
            if (api.tileViewModel.isInstance(data)) {
                String id = (String) api.spec.invoke(data);
                Object tile = api.tile.invoke(data);
                Entry old = entries.get(id);
                TileSource source = old != null && old.source() instanceof NativeTile nativeTile
                        && nativeTile.wraps(tile) ? old.source() : new NativeTile(api.tileApi, id, context, tile);
                result.put(id, new Entry(source, value, target));
            } else if (data.getClass().getSimpleName().equals("MediaViewModel")) {
                String id = SystemControls.MEDIA_SPEC;
                TileSource media = entries.containsKey(id) ? entries.get(id).source()
                        : new NativeWidgets.Media(api.widgets, api.tileApi, stub, context);
                result.put(id, new Entry(media, value, target));
            } else if (data.getClass().getSimpleName().equals("BrightnessVolumeViewModel")) {
                for (boolean brightness : new boolean[]{true, false}) {
                    String id = SystemControls.SLIDER_SPEC + (brightness ? "/brightness" : "/volume");
                    TileSource slider = entries.containsKey(id) ? entries.get(id).source()
                            : new NativeWidgets.Slider(api.widgets, context, model, brightness, sliderPair);
                    result.put(id, new Entry(slider, value, target));
                }
            } else if (skippedTileTypes.add(data.getClass())) {
                Log.i(ControlCentreModule.TAG, "Skipping unsupported tile data: " + data.getClass().getName());
            }
        }
    }

    private void remove(String id) {
        Entry entry = entries.get(id);
        if (entry == null || !entry.source().removable() || !active) return;
        if (DeviceSpaceSource.ID.equals(id)) {
            // 设备空间是系统插件，没有对应的 TileViewModel/GridData，无法走原生 RemoveOneTileIntent。
            // 这里只从自定义网格中隐藏它；原生设置和插件实例保持不动，模块设置里可重新打开。
            deviceSpaceEnabled = false;
            settings.edit().putBoolean(immo.compat.GlobalPrefs.DEVICE_SPACE, false).apply();
            lastState = null;
            grid.compact();
            root.invalidate();
            return;
        }
        try {
            if (api.editing.getBoolean(controller) && !api.adding.getBoolean(controller)) {
                api.sendIntent.invoke(model, api.removeIntent.newInstance(entry.data()), entry.target());
                // 删掉后让剩下的磁贴往前走，别留空位
                grid.compact();
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to remove a tile", error);
        }
    }
}
