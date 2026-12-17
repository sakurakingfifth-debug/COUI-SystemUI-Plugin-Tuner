package immo.controlcentre;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.text.TextUtils;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class MediaTileLayout extends FrameLayout {
    private static final int COVER = 0, OUTPUT = 1, TITLE = 2, ARTIST = 3, IDLE = 4;
    private static final int LOADING = 5, PREVIOUS = 6, PLAY = 7, NEXT = 8;
    private static final int WIDE_ARTWORK_LIGHT_ALPHA = 108;

    static final class Api {
        private final Constructor<?> constructor;
        private final Field left, top;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> type = loader.loadClass("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams");
            constructor = type.getConstructor(int.class, int.class);
            left = type.getField("leftToLeft");
            top = type.getField("topToTop");
        }

        ViewGroup.MarginLayoutParams createParams() throws ReflectiveOperationException {
            ViewGroup.MarginLayoutParams params =
                    (ViewGroup.MarginLayoutParams) constructor.newInstance(1, 1);
            left.setInt(params, 0);
            top.setInt(params, 0);
            return params;
        }
    }

    final View player;
    private final Api api;
    private final Supplier<View> createLarge;
    private final Drawable artworkLight;
    private View large;
    private TileLayout.Span span;
    private final View[] elements;
    private final Map<View, ViewGroup.LayoutParams> stock = new IdentityHashMap<>();
    private final Map<View, ViewGroup.MarginLayoutParams> custom = new IdentityHashMap<>();
    private MediaResizeGeometry geometry;
    private int unit, pitch, lastWidth, lastHeight;
    private boolean resizing, measuringStock, stockApplied = true, triedLarge;
    private boolean showingStockLarge;
    private float lastLargeAlpha = -1;
    private int artworkLightAlpha = 255;
    private final boolean[] hidden;

    MediaTileLayout(Context context, Api api, View player, TileLayout.Span span, Drawable artworkLight,
                    Supplier<View> createLarge) {
        super(context);
        this.api = api;
        this.player = player;
        this.span = span;
        this.createLarge = createLarge;
        this.artworkLight = artworkLight;
        elements = findElements(player);
        hidden = new boolean[elements.length];
        for (View child : elements) {
            if (child != null) stock.put(child, child.getLayoutParams());
        }
        addView(player, new LayoutParams(-1, -1));
        updateTitleFade();
    }

    void setSpan(TileLayout.Span next) {
        if (span.equals(next)) return;
        span = next;
        updateTitleFade();
        invalidateArrangement();
    }

    private void updateTitleFade() {
        if (!(elements[TITLE] instanceof TextView title)) return;
        boolean fade = span.equals(TileLayout.Span.WIDE);
        title.setSingleLine(true);
        title.setEllipsize(fade ? null : TextUtils.TruncateAt.END);
        title.setHorizontalFadingEdgeEnabled(fade);
        if (fade) title.setFadingEdgeLength(dp(12));
    }

    private void ensureLarge() {
        if (triedLarge) return;
        triedLarge = true;
        View view = createLarge.get();
        if (view == null) return;
        large = view;
        large.setVisibility(INVISIBLE);
        addView(large, new LayoutParams(-1, -1));
        geometry = null;
    }

    View visiblePlayer() {
        return large != null && span.equals(TileLayout.Span.FULL_LARGE) ? large : player;
    }

    boolean excludesFromLaunch(View view) {
        if (resizing) return false;
        for (int i = 0; i < elements.length; i++) {
            if (elements[i] == view) return hidden[i];
        }
        return false;
    }

    void forEachElement(Consumer<View> action) {
        for (View element : elements) {
            if (element != null) action.accept(element);
        }
    }

    void setGridMetrics(int unit, int pitch) {
        if (this.unit == unit && this.pitch == pitch) return;
        this.unit = unit;
        this.pitch = pitch;
        geometry = null;
        lastWidth = lastHeight = 0;
    }

    void setResizing(boolean resizing) {
        if (this.resizing == resizing) return;
        this.resizing = resizing;
        invalidateArrangement();
    }

    private void invalidateArrangement() {
        lastWidth = lastHeight = 0;
        requestLayout();
    }

    boolean usesCustomLayout() { return !measuringStock && (resizing || !span.equals(TileLayout.Span.LARGE)); }
    boolean isHorizontal() { return span.rows() == 1 && span.columns() > 1; }

    private static View[] findElements(View player) {
        String[] ids = {
                "oplus_media_cover_image", "oplus_media_output_switch_btn", "oplus_media_panel_title",
                "oplus_media_panel_text", "oplus_media_panel_defaulttip", "oplus_dot_animation",
                "oplus_media_panel_action_pre", "oplus_media_panel_action_play_or_pause", "oplus_media_panel_action_next",
        };
        View[] views = new View[ids.length];
        for (int i = 0; i < ids.length; i++) views[i] = find(player, ids[i]);
        return views;
    }

    private static View find(View player, String name) {
        int id = player.getResources().getIdentifier(name, "id", "com.android.systemui");
        return player.findViewById(id);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        updateArtworkLight(width, height);
        if (span.equals(TileLayout.Span.FULL_LARGE) || (resizing && width > unit + pitch && height > unit)) {
            ensureLarge();
        }
        boolean showStockLarge = !resizing && large != null && span.equals(TileLayout.Span.FULL_LARGE);
        float largeAlpha = showStockLarge ? 1 : resizing && large != null && pitch > 0
                ? largeTransition(width, height) : 0;
        if (showStockLarge != showingStockLarge || largeAlpha != lastLargeAlpha) {
            showingStockLarge = showStockLarge;
            lastLargeAlpha = largeAlpha;
            player.setVisibility(showStockLarge ? GONE : VISIBLE);
            player.setAlpha(1 - largeAlpha);
            if (large != null) {
                large.setVisibility(largeAlpha > 0 ? VISIBLE : INVISIBLE);
                large.setAlpha(largeAlpha);
                large.setImportantForAccessibility(showStockLarge ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                        : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
        }
        if (showStockLarge) {
            lastWidth = lastHeight = 0;
        } else if (!usesCustomLayout()) {
            restoreStockLayout();
        } else if (width > 0 && height > 0 && pitch > 0 && (width != lastWidth || height != lastHeight)) {
            lastWidth = width;
            lastHeight = height;
            try {
                if (geometry == null) geometry = buildGeometry();
                arrange(width, height);
            } catch (ReflectiveOperationException error) {
                android.util.Log.w(ControlCentreModule.TAG, "Unable to place media controls", error);
            }
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private void updateArtworkLight(int width, int height) {
        if (artworkLight == null) return;
        float wideFraction = span.equals(TileLayout.Span.FULL_WIDE) ? 1 : 0;
        if (resizing && pitch > 0) {
            float horizontal = Math.max(0, Math.min(1, (width - unit - pitch) / (2f * pitch)));
            float compact = Math.max(0, Math.min(1, (unit + pitch - height) / (float) pitch));
            wideFraction = horizontal * compact;
        }
        applyArtworkLightAlpha(255 - Math.round((255 - WIDE_ARTWORK_LIGHT_ALPHA) * wideFraction));
    }

    void restoreArtworkLight() {
        applyArtworkLightAlpha(255);
    }

    private void applyArtworkLightAlpha(int alpha) {
        if (artworkLight == null || artworkLightAlpha == alpha) return;
        artworkLightAlpha = alpha;
        artworkLight.setAlpha(alpha);
    }

    private float largeTransition(int width, int height) {
        float x = Math.max(0, Math.min(1, (width - unit - 2f * pitch) / pitch));
        float y = Math.max(0, Math.min(1, (height - unit - .45f * pitch) / (.55f * pitch)));
        float fraction = x * y;
        return fraction * fraction * (3 - 2 * fraction);
    }

    private void restoreStockLayout() {
        if (stockApplied) return;
        stock.forEach((child, params) -> {
            child.setLayoutParams(params);
            child.setTransitionAlpha(1);
        });
        java.util.Arrays.fill(hidden, false);
        stockApplied = true;
    }

    private MediaResizeGeometry buildGeometry() {
        MediaResizeGeometry.Bounds[][] layouts = new MediaResizeGeometry.Bounds[TileLayout.SIZES.size()][];
        for (int i = 0; i < layouts.length; i++) {
            TileLayout.Span size = TileLayout.SIZES.get(i);
            int width = unit + (size.columns() - 1) * pitch;
            int height = unit + (size.rows() - 1) * pitch;
            layouts[i] = size.equals(TileLayout.Span.FULL_LARGE) && large != null
                    ? measureStock(large, findElements(large), width, height)
                    : size.equals(TileLayout.Span.LARGE) ? measureStock(player, elements, width, height)
                    : size.columns() == TileLayout.COLUMNS ? wide(width, height, size.rows() == 2)
                    : compact(width, height, size);
        }
        return new MediaResizeGeometry(layouts, unit, pitch);
    }

    private MediaResizeGeometry.Bounds[] measureStock(View view, View[] children, int width, int height) {
        if (view == player) restoreStockLayout();
        int[] visibility = new int[children.length];
        measuringStock = view == player;
        try {
            for (int i = 0; i < children.length; i++) {
                View child = children[i];
                if (child == null) continue;
                visibility[i] = child.getVisibility();
                if (visibility[i] == GONE) child.setVisibility(INVISIBLE);
            }
            view.forceLayout();
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            view.layout(0, 0, width, height);
            MediaResizeGeometry.Bounds[] result = new MediaResizeGeometry.Bounds[children.length];
            for (int i = 0; i < children.length; i++) {
                View child = children[i];
                if (child != null && child.getWidth() > 0 && child.getHeight() > 0) {
                    result[i] = bounds(child.getLeft(), child.getTop(), child.getWidth(), child.getHeight());
                }
            }
            return result;
        } finally {
            for (int i = 0; i < children.length; i++) {
                if (visibility[i] == GONE) children[i].setVisibility(GONE);
            }
            measuringStock = false;
            view.forceLayout();
        }
    }

    private MediaResizeGeometry.Bounds[] compact(int width, int height, TileLayout.Span size) {
        MediaResizeGeometry.Bounds[] result = new MediaResizeGeometry.Bounds[elements.length];
        boolean horizontal = size.equals(TileLayout.Span.WIDE);
        int edge = Math.min(dp(9), width / 10);
        int coverSize = Math.max(1, Math.min(dp(horizontal ? 43 : 48), Math.min(width, height) - 2 * edge));
        int textLine = dp(18);
        int coverX = horizontal ? edge : (width - coverSize) / 2;
        int coverY = (height - coverSize) / 2;
        result[COVER] = bounds(coverX, coverY, coverSize, coverSize);
        if (horizontal) {
            int start = coverSize + 2 * edge;
            int trackWidth = Math.max(1, width - start - edge);
            int button = Math.max(1, Math.min(dp(29), trackWidth / 3));
            int textTop = Math.max(0, (height - textLine - button) / 2);
            result[TITLE] = result[IDLE] = bounds(start, textTop, trackWidth, textLine);
            int lineY = textTop + textLine;
            int spacing = Math.max(0, Math.min(dp(5), (trackWidth - 3 * button) / 2));
            int glyphInset = Math.round(button * .14f);
            for (int i = 0; i < 3; i++) {
                result[PREVIOUS + i] = bounds(start - glyphInset + i * (button + spacing), lineY, button, button);
            }
            result[LOADING] = result[PLAY];
        }
        return result;
    }

    private MediaResizeGeometry.Bounds[] wide(int width, int height, boolean tall) {
        MediaResizeGeometry.Bounds[] result = new MediaResizeGeometry.Bounds[elements.length];
        int edge = Math.min(dp(14), width / 24);
        int coverSize = Math.min(dp(tall ? 54 : 42), Math.min(height - 2 * edge, width / 5));
        int outputSize = Math.min(dp(28), width / 10);
        int textLine = dp(19);
        int titleLeft = tall ? edge : edge * 2 + coverSize;
        int right = width - edge - outputSize;
        int textWidth = tall ? width / 2 + dp(20) : (right - titleLeft) * 44 / 100;
        int trackLeft = tall ? 0 : titleLeft + textWidth + dp(4);
        int trackRight = tall ? width : right - dp(4);
        int trackWidth = Math.max(3, trackRight - trackLeft);
        int buttonSize = Math.min(dp(34), trackWidth / 3);
        int spacing = Math.min(dp(tall ? 45 : 37), (trackWidth - buttonSize) / 2);
        int controlsLeft = (trackLeft + trackRight - buttonSize) / 2 - spacing;
        int controlsTop = tall ? Math.max(0, height - edge - buttonSize)
                : Math.max(0, (height - buttonSize) / 2);
        int titleTop = tall ? edge + coverSize + dp(7)
                : Math.max(0, height / 2 - textLine);

        result[COVER] = bounds(edge, tall ? edge : (height - coverSize) / 2, coverSize, coverSize);
        result[TITLE] = bounds(titleLeft, titleTop, Math.max(1, textWidth), textLine);
        result[ARTIST] = bounds(titleLeft, titleTop + textLine, Math.max(1, textWidth), textLine);
        result[IDLE] = bounds(titleLeft, tall ? titleTop : (height - textLine) / 2,
                Math.max(1, textWidth), textLine);
        result[OUTPUT] = bounds(right, tall ? edge : (height - outputSize) / 2,
                outputSize, outputSize);
        for (int i = 0; i < 3; i++) {
            result[PREVIOUS + i] = bounds(controlsLeft + i * spacing, controlsTop, buttonSize, buttonSize);
        }
        result[LOADING] = result[PLAY];
        return result;
    }

    private static MediaResizeGeometry.Bounds bounds(int left, int top, int width, int height) {
        return new MediaResizeGeometry.Bounds(left, top, width, height);
    }

    private void arrange(int width, int height) throws ReflectiveOperationException {
        stockApplied = false;
        MediaResizeGeometry.Frame artwork = geometry.frame(COVER, width, height);
        int clearance = dp(4);
        for (int i = 0; i < elements.length; i++) {
            View child = elements[i];
            if (child == null) continue;
            MediaResizeGeometry.Frame frame = i == COVER ? artwork : geometry.frame(i, width, height);
            hidden[i] = frame == null;
            if (frame == null) {
                place(child, width, 0, 1, 1);
                child.setTransitionAlpha(resizing ? 0 : 1);
            } else {
                place(child, frame.left(), frame.top(), frame.width(), frame.height());
                float visibility = resizing && i != COVER && artwork != null
                        ? frame.visibilityOutside(artwork, clearance) : 1;
                child.setTransitionAlpha(resizing ? frame.alpha() * visibility : 1);
            }
        }
    }

    private void place(View child, int x, int y, int width, int height) throws ReflectiveOperationException {
        ViewGroup.MarginLayoutParams params = custom.get(child);
        if (params == null) {
            params = api.createParams();
            custom.put(child, params);
        }
        if (child.getLayoutParams() == params && params.width == width && params.height == height
                && params.leftMargin == x && params.topMargin == y) return;
        params.width = width;
        params.height = height;
        params.leftMargin = x;
        params.topMargin = y;
        child.setLayoutParams(params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
