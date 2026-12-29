package immo.controlcentre;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.os.Handler;
import android.os.Looper;
import android.os.VibratorManager;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class NativeTile implements TileSource {
    private static final String RINGER_MODE = "ringermode";

    static final class Api {
        final Class<?> callback, toggleState;
        final Method addCallback, removeCallback, getState, getLabel, listening;
        final Method click, longClick, secondaryClick, fromView, iconDrawable, toggleCircle;
        final Constructor<?> iconView, compactView, wideView, largeView;
        private final RingerViews ringer;
        final Method spanSize, init, setStateImmediately, onStateChanged, onRecycle;
        final Method tileIcon, iconImage, transitionDrawable, pathProvider, setPathProvider, invalidatePath;
        final Method mediaValue, mediaRadius, buildMaterial, backgroundView, backgroundLayer, themeLayer;
        final Object mediaOutline, mediaBackground, mediaTheme;
        final Object expandableFactory;
        final Object spans;
        final Field label, importantLabel, secondary, stateDescription, vendorDescription, state, icon, iconSupplier;
        final Field tint, toggleable, dualTarget, handlesSecondaryClick, handlesLongClick, wideLabels, largeLabels;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            String name = "com.android.systemui.plugins.qs.QSTile";
            Class<?> tile = loader.loadClass(name);
            Class<?> tileState = loader.loadClass(name + "$State");
            Class<?> expandable = loader.loadClass("com.android.systemui.animation.Expandable");
            callback = loader.loadClass(name + "$Callback");
            toggleState = loader.loadClass(name + "$BooleanState");
            addCallback = tile.getMethod("addCallback", callback);
            removeCallback = tile.getMethod("removeCallback", callback);
            getState = tile.getMethod("getState");
            getLabel = tile.getMethod("getTileLabel");
            listening = tile.getMethod("setListening", Object.class, boolean.class);
            click = tile.getMethod("click", expandable);
            longClick = tile.getMethod("longClick", expandable);
            secondaryClick = tile.getMethod("secondaryClick", expandable);
            expandableFactory = expandable.getField("Companion").get(null);
            fromView = expandableFactory.getClass().getMethod("fromView", View.class);
            iconDrawable = loader.loadClass(name + "$Icon").getMethod("getDrawable", Context.class);
            label = tileState.getField("label");
            importantLabel = tileState.getField("importantLabel");
            secondary = tileState.getField("secondaryLabel");
            stateDescription = tileState.getField("stateDescription");
            vendorDescription = tileState.getField("labelDesc");
            state = tileState.getField("state");
            icon = tileState.getField("icon");
            iconSupplier = tileState.getField("iconSupplier");
            tint = tileState.getField("colorfulConfig");
            toggleable = tileState.getField("toggleable");
            dualTarget = tileState.getField("dualTarget");
            handlesSecondaryClick = tileState.getField("handlesSecondaryClick");
            handlesLongClick = tileState.getField("handlesLongClick");

            String ui = "com.oplus.systemui.plugins.qs.customize.view.tile.";
            Class<?> span = loader.loadClass("com.oplusos.systemui.common.model.SpanSize");
            Class<?> spanCache = loader.loadClass("com.oplusos.systemui.common.model.SpanCache");
            spans = spanCache.getField("INSTANCE").get(null);
            spanSize = spanCache.getMethod("spanSize", int.class, int.class);
            Class<?> base = loader.loadClass(ui + "OplusQSResizeableTileView");
            // ColorOS 的白色图标圆盘：原生2×1/2×2里只有这个子View负责主点击（开/关）。
            toggleCircle = base.getMethod("getLeftView");
            Class<?> iconType = loader.loadClass("com.android.systemui.plugins.qs.QSIconView");
            Class<?> labelType = loader.loadClass(ui + "QsLabelView");
            Class<?> iconClass = loader.loadClass(ui + "OplusQSIconView");
            iconView = iconClass.getConstructor(Context.class, span, boolean.class);
            tileIcon = base.getMethod("getIconView");
            iconImage = iconClass.getMethod("getIconView");
            compactView = loader.loadClass(base.getName() + "OneXOne").getConstructor(Context.class, iconType, labelType);
            Class<?> wide = loader.loadClass(base.getName() + "TwoXOne");
            wideView = wide.getConstructor(Context.class, iconType, labelType);
            wideLabels = ControlCentreModule.field(wide, "labelContainer");
            Class<?> large = loader.loadClass(base.getName() + "TwoXTwo");
            largeView = large.getConstructor(Context.class, iconType, labelType);
            largeLabels = ControlCentreModule.field(large, "labelContainer");
            RingerViews threeStage = null;
            try {
                Class<?> modeIcon = loader.loadClass(ui + "OplusQSThreeStageIconView");
                Class<?> modeView = loader.loadClass(ui + "OplusQSResizeableThreeStageView");
                Class<?> modeLayout = loader.loadClass(ui + "OplusQSThreeStageLayout");
                threeStage = new RingerViews(modeIcon.getConstructor(Context.class),
                        modeView.getConstructor(Context.class, iconType, labelType),
                        modeIcon.getMethod("getIconView"), modeLayout.getMethod("setTranslationXAndScale"));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.d(ControlCentreModule.TAG, "Native three-stage ringer view is unavailable", unavailable);
            }
            ringer = threeStage;
            transitionDrawable = base.getMethod("getTransitionDrawable");
            Class<?> outline = loader.loadClass("com.oplusos.systemui.common.outline.CornerOutlineProvider");
            Class<?> background = transitionDrawable.getReturnType();
            pathProvider = background.getMethod("getPathProvider");
            setPathProvider = background.getMethod("setPathProvider", outline);
            invalidatePath = background.getMethod("invalidatePath");
            mediaRadius = outline.getMethod("getCornerRadius", Drawable.class);
            Class<?> pool = loader.loadClass("com.oplus.systemui.qs.base.res.SepQSResPool");
            Object resources = pool.getField("INSTANCE").get(null);
            Method outlineFlow = pool.getMethod("getMediaPanelOutline");
            mediaValue = outlineFlow.getReturnType().getMethod("getValue");
            mediaOutline = outlineFlow.invoke(resources);
            mediaBackground = pool.getMethod("getMediaPanelDrawable").invoke(resources);
            mediaTheme = pool.getMethod("getMediaPanelThemeDrawable").invoke(resources);
            Class<?> builder = loader.loadClass("com.oplus.systemui.qs.base.res.model.QSDrawableBuilder");
            buildMaterial = resolveMaterialBuilder(builder);
            backgroundView = base.getMethod("getBg");
            backgroundLayer = base.getMethod("getBgDrawable");
            themeLayer = base.getMethod("getThemeDrawable");
            init = base.getMethod("init", tile);
            setStateImmediately = base.getMethod("setStateImmediately", tileState);
            onStateChanged = base.getMethod("onStateChanged", tileState);
            onRecycle = base.getMethod("onRecycle");
        }

        private static Method resolveMaterialBuilder(Class<?> builder) throws NoSuchMethodException {
            try {
                return builder.getMethod("build", View.class, boolean.class, Integer.class);
            } catch (NoSuchMethodException unavailable) {
                return builder.getMethod("build", View.class, boolean.class);
            }
        }

        Drawable material(Object builder, View host, boolean background) throws ReflectiveOperationException {
            return (Drawable) (buildMaterial.getParameterCount() == 3
                    ? buildMaterial.invoke(builder, host, background, null)
                    : buildMaterial.invoke(builder, host, background));
        }

        View createTemplate(Context context, TileLayout.Span span) throws ReflectiveOperationException {
            boolean compact = span.equals(TileLayout.Span.SMALL);
            Constructor<?> layout = compact ? compactView : span.rows() == 1 ? wideView : largeView;
            Object stockSize = spanSize.invoke(spans, compact ? 1 : 2, span.rows());
            Object icon = iconView.newInstance(context, stockSize, !compact);
            View view = (View) layout.newInstance(context, icon, null);
            if (!compact) {
                Field labels = span.rows() == 2 ? largeLabels : wideLabels;
                ((View) labels.get(view)).setAlpha(0f);
            }
            return view;
        }

        View resizeContent(View view) {
            try {
                Object icon = tileIcon.invoke(view);
                Method image = ringer != null && ringer.tile().getDeclaringClass().isInstance(view)
                        ? ringer.image() : iconImage;
                return (View) image.invoke(icon);
            } catch (ReflectiveOperationException | IllegalArgumentException error) {
                Log.w(ControlCentreModule.TAG, "Unable to find the native tile icon", error);
                return null;
            }
        }
    }

    private record RingerViews(Constructor<?> icon, Constructor<?> tile, Method image, Method positionIndicator) {
        View create(Context context) throws ReflectiveOperationException {
            Object iconView = icon.newInstance(context);
            View view = (View) tile.newInstance(context, iconView, null);
            View segments = (View) image.invoke(iconView);
            // ColorOS normally lays out this selector once at its final width.
            segments.addOnLayoutChangeListener((child, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                if (r - l == oldR - oldL) return;
                try {
                    positionIndicator.invoke(child);
                } catch (ReflectiveOperationException error) {
                    Log.w(ControlCentreModule.TAG, "Unable to position the ringer selector", error);
                }
            });
            return view;
        }
    }

    private final Api api;
    private final String id;
    private final Context context;
    private final Object tile;
    private final boolean threeStageRinger;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Consumer<State> observer;
    private Object callback;
    private record MediaMaterial(Object base, Object theme, Drawable baseLayer, Drawable themeLayer) {}
    private final Map<View, MediaMaterial> squareMaterials = new IdentityHashMap<>();
    private int generation;

    NativeTile(Api api, String id, Context context, Object tile) {
        this.api = api;
        this.id = id;
        this.context = context;
        this.tile = tile;
        VibratorManager vibration = RINGER_MODE.equals(id) && api.ringer != null
                ? context.getSystemService(VibratorManager.class) : null;
        threeStageRinger = vibration != null && vibration.getDefaultVibrator().hasVibrator();
    }

    boolean wraps(Object candidate) { return tile == candidate; }
    @Override public String id() { return id; }
    @Override public TileLayout.Span allowedSize(TileLayout.Span span) {
        return span.equals(TileLayout.Span.TALL) ? TileLayout.Span.SMALL
                : TileSource.super.allowedSize(span);
    }
    /**
     * ColorOS 原生可缩放磁贴只有 1×1 / 2×1 / 2×2 三种模板，没有 1×2 竖卡。
     * 之前这里沿用默认的 SMALL/WIDE/TALL/LARGE：拖手柄向下时弹簧会吸附到 TALL，
     * 用 2×2 的原生模板（巨型图标圆盘）硬塞进 1×2 画布；松手后又因 allowedSize
     * 把 TALL 折回 SMALL，于是出现巨幅白色圆盘溢出盖住相邻磁贴、且大小没变。
     * 缩放档位必须和 allowedSize 保持一致，不提供 TALL。
     */
    @Override public List<TileLayout.Span> resizeSizes() {
        return List.of(TileLayout.Span.SMALL, TileLayout.Span.WIDE, TileLayout.Span.LARGE);
    }
    @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
    @Override public View resizeContent(View view) { return api.resizeContent(view); }
    View toggleCircle(View renderer) {
        try {
            return (View) api.toggleCircle.invoke(renderer);
        } catch (ReflectiveOperationException | RuntimeException error) {
            return null;
        }
    }

    boolean isThreeStageRinger() { return threeStageRinger; }

    boolean isThreeStageView(View view) {
        return threeStageRinger && api.ringer.tile().getDeclaringClass().isInstance(view);
    }

    View resizeBadge(View renderer) {
        try {
            return (View) api.tileIcon.invoke(renderer);
        } catch (ReflectiveOperationException | IllegalArgumentException error) {
            return null;
        }
    }

    float updateSquareMaterial(View renderer, float fallbackRadius) {
        try {
            Object outline = api.mediaValue.invoke(api.mediaOutline);
            Object base = api.mediaValue.invoke(api.mediaBackground);
            Object theme = api.mediaValue.invoke(api.mediaTheme);
            Drawable drawable = (Drawable) api.transitionDrawable.invoke(renderer);
            DrawableWrapper bg = (DrawableWrapper) api.backgroundLayer.invoke(renderer);
            DrawableWrapper fg = (DrawableWrapper) api.themeLayer.invoke(renderer);
            MediaMaterial material = squareMaterials.get(renderer);
            if (material == null || material.base() != base || material.theme() != theme
                    || bg.getDrawable() != material.baseLayer() || fg.getDrawable() != material.themeLayer()) {
                View host = (View) api.backgroundView.invoke(renderer);
                Drawable nextBase = api.material(base, host, true);
                Drawable nextTheme = api.material(theme, host, false);
                if (nextBase != null) {
                    bg.setDrawable(nextBase);
                    fg.setDrawable(nextTheme);
                    squareMaterials.put(renderer, new MediaMaterial(base, theme, nextBase, nextTheme));
                }
            }
            if (api.pathProvider.invoke(drawable) != outline) {
                api.setPathProvider.invoke(drawable, outline);
                api.invalidatePath.invoke(drawable);
                renderer.invalidate();
            }
            return (float) api.mediaRadius.invoke(outline, drawable);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to update the square tile material", error);
            return fallbackRadius;
        }
    }

    @Override public View createView(TileLayout.Span span) {
        try {
            View view;
            if (threeStageRinger && span.equals(TileLayout.Span.WIDE)) {
                view = api.ringer.create(context);
            } else {
                view = api.createTemplate(context, span);
            }
            api.init.invoke(view, tile);
            Object state = api.getState.invoke(tile);
            if (state != null) api.setStateImmediately.invoke(view, state);
            return view;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to create the stock tile view", error);
            return null;
        }
    }

    @Override public void updateView(View view) {
        try {
            Object state = api.getState.invoke(tile);
            if (state != null) api.onStateChanged.invoke(view, state);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to update the stock tile view", error);
        } finally {
            // 大磁贴状态更新（如蓝牙从“已连接”变为仅“开”）会重算原生背景轮廓，偶尔把
            // 已铺成 2×2/2×1 方卡的 MixColorTileDrawable 还原成 1×1 圆形路径，界面上表现为
            // 蓝牙大卡变成大圆。只对已由 TileView.onLayout 登记为方卡的 renderer 重新应用
            // 媒体大卡同一圆角轮廓；小圆磁贴不在此集合里，不受影响。
            if (squareMaterials.containsKey(view)) {
                updateSquareMaterial(view, 0f);
                view.post(() -> {
                    if (!squareMaterials.containsKey(view)) return;
                    updateSquareMaterial(view, 0f);
                    view.invalidate();
                });
            }
        }
    }

    @Override public void releaseView(View view) {
        squareMaterials.remove(view);
        try {
            api.onRecycle.invoke(view);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to release the stock tile view", error);
        }
    }

    @Override public void start(Consumer<State> consumer) {
        observer = consumer;
        int token = ++generation;
        callback = Proxy.newProxyInstance(api.callback.getClassLoader(), new Class<?>[]{api.callback},
                (proxy, method, args) -> switch (method.getName()) {
                    case "onStateChanged" -> {
                        main.post(() -> update(token));
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "ControlCentre tile state listener";
                    default -> null;
                });
        try {
            api.addCallback.invoke(tile, callback);
            api.listening.invoke(tile, this, true);
            update(token);
        } catch (ReflectiveOperationException | RuntimeException error) {
            stop();
            Log.w(ControlCentreModule.TAG, "Unable to observe tile state", error);
        }
    }

    @Override public void stop() {
        ++generation;
        observer = null;
        if (callback == null) return;
        try {
            api.removeCallback.invoke(tile, callback);
        } catch (ReflectiveOperationException error) {
            Log.w(ControlCentreModule.TAG, "Unable to remove tile callback", error);
        } finally {
            callback = null;
            try {
                api.listening.invoke(tile, this, false);
            } catch (ReflectiveOperationException error) {
                Log.w(ControlCentreModule.TAG, "Unable to stop tile listening", error);
            }
        }
    }

    private void update(int token) {
        if (token != generation || observer == null) return;
        try {
            Object state = api.getState.invoke(tile);
            if (state == null) return;
            CharSequence label = (CharSequence) api.importantLabel.get(state);
            if (TextUtils.isEmpty(label)) label = (CharSequence) api.label.get(state);
            if (TextUtils.isEmpty(label)) label = (CharSequence) api.getLabel.invoke(tile);
            CharSequence status = (CharSequence) api.secondary.get(state);
            if (TextUtils.isEmpty(status)) status = (CharSequence) api.vendorDescription.get(state);
            if (TextUtils.isEmpty(status)) status = (CharSequence) api.stateDescription.get(state);
            int value = api.state.getInt(state);
            if (TextUtils.isEmpty(status)
                    && (value == 0 || api.toggleable.getBoolean(state) || api.toggleState.isInstance(state))) {
                status = switch (value) {
                    case 0 -> localized(context, "Unavailable", "Недоступно");
                    case 2, 101 -> localized(context, "On", "Вкл.");
                    default -> localized(context, "Off", "Выкл.");
                };
            }
            Object icon = api.icon.get(state);
            Supplier<?> supplier = (Supplier<?>) api.iconSupplier.get(state);
            if (supplier != null) {
                Object dynamic = supplier.get();
                if (dynamic != null) icon = dynamic;
            }
            Drawable drawable = icon == null ? null : (Drawable) api.iconDrawable.invoke(icon, context);
            if (drawable != null) {
                Drawable.ConstantState original = drawable.getConstantState();
                if (original != null) drawable = original.newDrawable(context.getResources());
                drawable = drawable.mutate();
            }
            observer.accept(new State(label, status, drawable, "•", api.tint.getInt(state), value,
                    api.dualTarget.getBoolean(state) || api.handlesSecondaryClick.getBoolean(state),
                    api.handlesLongClick.getBoolean(state)));
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to read tile state", error);
        }
    }

    @Override public void click(View view) { invoke(api.click, view); }
    @Override public void longClick(View view) { invoke(api.longClick, view); }
    /**
     * ColorOS 原生 OplusQSResizeableTileView 的二级点击固定调用 tile.secondaryClick(null)；
     * 传非空 Expandable 给某些磁贴（如蓝牙 inline detail）会带上启动动画锚点并顺带触发
     * 开关状态，违背“点主体只打开二级页、不切换磁贴”。保留 view==null 的原生调用语义。
     */
    @Override public void secondaryClick(View view) {
        try {
            Object expandable = view == null ? null
                    : api.fromView.invoke(api.expandableFactory, view);
            api.secondaryClick.invoke(tile, expandable);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "System tile secondary action failed", error);
        }
    }

    private void invoke(Method action, View view) {
        try {
            action.invoke(tile, api.fromView.invoke(api.expandableFactory, view));
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "System tile action failed", error);
        }
    }

    static String localized(Context context, String english, String russian) {
        return context.getResources().getConfiguration().getLocales().get(0).getLanguage().equals("ru")
                ? russian : english;
    }
}
