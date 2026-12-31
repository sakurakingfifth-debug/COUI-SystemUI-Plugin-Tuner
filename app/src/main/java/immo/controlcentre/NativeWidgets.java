package immo.controlcentre;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.media.session.MediaController;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.util.Log;
import immo.compat.Module.HookHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

final class NativeWidgets {
    static final class Api {
        private final Constructor<?> brightness, volume, mediaSize;
        private final GroupedSliderApi groupedSliders;
        private final Method created, deformation, inner, setListening;
        private final Method bindMedia, createMedia, recycleMedia;
        private final Method setSliderRadius, sliderIcon, sliderSeekBar, sliderSizeChanged;
        private final Method sliderBgRadius, sliderBgWeight, sliderPadding, sliderUpdateRadius;
        private final Method poolGlobalTheme, poolHighlightDefault, qsColorGlobalTheme;
        private final HorizontalSliderMaterial sliderMaterial;
        private final Method normalMediaLayout, mediaArtworkLighting, mediaBackground, mediaLaunchBounds, mediaLaunchGhost;
        private final Method inflateView, finishMediaInflation;
        private final Method mediaAnimationFrame, mediaDebugEnabled, seekTimeSize, setAnimationSeekbar;
        private final Method largeMediaLayout, largeAnimationBar, seekProgressChanged, initSeekModel, bindSeekProgress,
                editSeekMode, setSeekColors, refreshArtworkLight;
        private final Field mediaAnimationSource, artworkLight;
        private final Constructor<?> mediaActionButton, mediaPlaybackButton;
        private final ThreadLocal<Boolean> inflatingLargePlayer = new ThreadLocal<>();
        private final ThreadLocal<Boolean> drawingYamadaAnimation = new ThreadLocal<>();
        private final MediaTileLayout.Api mediaLayout;
        private final MediaSeekbarAppearance.Controls largeControls;
        private final MediaSeekbarAppearance.IntentBar intentBar;
        private final Map<View, WeakReference<MediaTileLayout>> mediaLayouts = new WeakHashMap<>();
        private final Map<View, WeakReference<MediaTileLayout>> launchElements = new WeakHashMap<>();
        private final Map<View, MediaSeekbarAppearance> largeAppearances = new WeakHashMap<>();
        private final Map<View, Float> sliderWidths = new WeakHashMap<>();

        Api(ClassLoader loader, Class<?> model, Class<?> stub) throws ReflectiveOperationException {
            String holder = "com.oplus.systemui.plugins.qs.customize.view.viewholder.";
            Class<?> base = loader.loadClass(holder + "BaseEditableViewHolder");
            Constructor<?> separateBrightness = null, separateVolume = null;
            GroupedSliderApi grouped = null;
            try {
                separateBrightness = loader.loadClass(holder + "EditableBrightnessViewHolder")
                        .getConstructor(Context.class, ViewGroup.class, model);
                separateVolume = loader.loadClass(holder + "EditableVolumeViewHolder")
                        .getConstructor(Context.class, ViewGroup.class, model);
            } catch (ClassNotFoundException | NoSuchMethodException separateUnavailable) {
                grouped = new GroupedSliderApi(loader, holder, base, model);
            }
            brightness = separateBrightness;
            volume = separateVolume;
            groupedSliders = grouped;
            created = base.getMethod("onViewCreated");
            deformation = base.getMethod("getDeformationContainer");
            inner = deformation.getReturnType().getMethod("getCurrInnerView");
            setListening = base.getMethod("setListening", boolean.class);
            bindMedia = stub.getMethod("bindQSElement", String.class, Context.class);
            Class<?> span = loader.loadClass("com.android.systemui.plugins.qs.SpanSizeInPlugin");
            mediaSize = span.getConstructor(int.class, int.class);
            createMedia = bindMedia.getReturnType().getMethod("createView", span, boolean.class, boolean.class);
            recycleMedia = bindMedia.getReturnType().getMethod("recycle", span, View.class);
            Class<?> slider = loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout");
            setSliderRadius = slider.getMethod("setCornerRadius", float.class);
            sliderIcon = slider.getMethod("getToggleView");
            sliderSeekBar = slider.getMethod("getSlider");
            sliderSizeChanged = publicMethod(slider, "onSizeChanged",
                    int.class, int.class, int.class, int.class);
            Class<?> seekBar = sliderSeekBar.getReturnType();
            sliderBgRadius = publicMethod(seekBar, "setBackgroundRadius", float.class);
            sliderBgWeight = publicMethod(seekBar, "setBackgroundRoundCornerWeight", float.class);
            sliderPadding = publicMethod(seekBar, "setPaddingVertical", float.class);
            sliderUpdateRadius = publicMethod(seekBar, "updateBaseMixColorDrawableRadius", float.class);
            poolGlobalTheme = optionalPublicMethod(loader, "com.oplus.systemui.qs.base.res.BaseQSResPool",
                    "globalThemeApplied");
            poolHighlightDefault = optionalPublicMethod(loader, "com.oplus.systemui.qs.base.res.StdQSResPool",
                    "isHighlightDefaultShape");
            qsColorGlobalTheme = optionalPublicMethod(loader, "com.oplus.systemui.qs.base.util.QsColorUtil",
                    "isGlobalThemeApplied", Context.class);
            sliderMaterial = HorizontalSliderMaterial.resolve(loader);
            Class<?> normalMedia = loader.loadClass("com.oplus.systemui.qs.media.OplusQsNormalMediaPanelView");
            normalMediaLayout = normalMedia.getDeclaredMethod("updateCapsuleLayout");
            mediaBackground = normalMedia.getMethod("getTransitionDrawable");
            Field light;
            try {
                light = ControlCentreModule.field(mediaBackground.getReturnType(), "mediaLightDrawable");
            } catch (NoSuchFieldException unavailable) {
                light = null;
            }
            artworkLight = light;
            Method lighting;
            try {
                lighting = normalMedia.getSuperclass().getDeclaredMethod("updateMultiLightForCurrentTrack",
                        loader.loadClass("com.android.systemui.media.controls.shared.model.MediaData"));
            } catch (NoSuchMethodException unavailable) {
                lighting = null;
            }
            mediaArtworkLighting = lighting;
            Class<?> animator = loader.loadClass("com.android.systemui.animation.OplusMediaPanelAnimator");
            Class<?> panelState = loader.loadClass(animator.getName() + "$MediaPanelState");
            Class<?> transitionState = loader.loadClass("com.android.systemui.animation.TransitionAnimator$State");
            mediaLaunchBounds = animator.getDeclaredMethod("calculateLocValue$default",
                    animator, View.class, panelState, int.class);
            mediaLaunchGhost = animator.getDeclaredMethod("viewAddGhostView",
                    View.class, boolean.class, View.class, transitionState, transitionState);
            inflateView = LayoutInflater.class.getDeclaredMethod("createViewFromTag",
                    View.class, String.class, Context.class, AttributeSet.class, boolean.class);
            finishMediaInflation = normalMedia.getSuperclass().getDeclaredMethod("onFinishInflate");
            setAnimationSeekbar = optionalMethod(normalMedia.getSuperclass(), "setCouiSeekBarView", View.class);
            largeAnimationBar = optionalMethod(normalMedia.getSuperclass(), "getCouiSeekBar");
            refreshArtworkLight = optionalMethod(normalMedia.getSuperclass(), "access$refreshMultiLightEffect",
                    normalMedia.getSuperclass(), boolean.class, String.class);
            Class<?> largeMedia = loader.loadClass("com.oplus.systemui.qs.media.SepQsLargeMediaPanelView");
            seekTimeSize = largeMedia.getDeclaredMethod("setSeekTimeTextSize", int.class);
            largeMediaLayout = largeMedia.getDeclaredMethod("updateCapsuleLayout");
            largeControls = new MediaSeekbarAppearance.Controls(loader);
            MediaSeekbarAppearance.IntentBar bar = null;
            Method seekObserverUpdate = null, modelInit = null, progressBind = null, seekEdit = null, seekColors = null;
            try {
                Class<?> observer = loader.loadClass("com.oplus.systemui.qs.media.OplusQsMediaPanelViewSeekBarObserver");
                String seekModel = "com.android.systemui.media.controls.ui.viewmodel.SeekBarViewModel";
                Class<?> progress = loader.loadClass(seekModel + "$Progress");
                seekObserverUpdate = observer.getDeclaredMethod("onChanged", progress);
                modelInit = largeMedia.getDeclaredMethod("initSeekBarParams", loader.loadClass(seekModel + "$Factory"));
                progressBind = largeMedia.getDeclaredMethod("bindMediaProgress", MediaController.class);
                seekEdit = largeMedia.getDeclaredMethod("editModeChange", boolean.class);
                seekColors = largeMedia.getDeclaredMethod("setSeekBarColor", ColorStateList.class);
                bar = new MediaSeekbarAppearance.IntentBar(largeMedia, observer, progress);
            } catch (ReflectiveOperationException unavailable) {
                Log.d(ControlCentreModule.TAG, "Native detailed media seekbar is unavailable: " + unavailable);
            }
            intentBar = bar;
            seekProgressChanged = seekObserverUpdate;
            initSeekModel = modelInit;
            bindSeekProgress = progressBind;
            editSeekMode = seekEdit;
            setSeekColors = seekColors;
            mediaAnimationFrame = optionalMethod(animator, "expand", float.class);
            mediaAnimationSource = ControlCentreModule.field(animator, "mediaSimpleViewProvider");
            mediaDebugEnabled = loader.loadClass("com.oplusos.systemui.common.util.LogUtil")
                    .getDeclaredMethod("getNormalDebug");
            mediaActionButton = loader.loadClass("com.oplus.systemui.qs.media.OplusLottieButton")
                    .getConstructor(Context.class, AttributeSet.class);
            mediaPlaybackButton = loader.loadClass("com.oplus.systemui.qs.media.OplusQsPlayPauseButton")
                    .getConstructor(Context.class, AttributeSet.class);
            mediaLayout = new MediaTileLayout.Api(loader);
        }

        void install(ControlCentreModule module, List<HookHandle> hooks) {
            installHorizontalSliderHooks(module, hooks);
            hooks.add(module.hook(setSliderRadius).intercept(chain -> {
                View layout = (View) chain.getThisObject();
                Float widthProgress = sliderWidths.get(layout);
                if (widthProgress != null && widthProgress != 0f) {
                    float stockRadius = (float) chain.getArg(0);
                    return chain.proceed(new Object[]{stockRadius * (1f - .21f * widthProgress)});
                }
                // 52.53：原生亮度/音量胶囊在“显示大小”调小后，圆角按当前 density 换算 dp，
                // 而滑块尺寸仍按初始 density 固定，导致圆角比例改变。默认胶囊样式下按实际
                // 宽度的一半固定圆角，与标准显示大小保持一致。
                float pill = pillCornerRadius(layout);
                if (pill > 0f) {
                    Object result = chain.proceed(new Object[]{pill});
                    pinPillCorner(layout, pill);
                    return result;
                }
                return chain.proceed();
            }));
            if (sliderSizeChanged != null) {
                hooks.add(module.hook(sliderSizeChanged).intercept(chain -> {
                    Object result = chain.proceed();
                    if (chain.getThisObject() instanceof View layout) {
                        float pill = pillCornerRadius(layout);
                        if (pill > 0f) setSliderRadius.invoke(layout, pill);
                    }
                    return result;
                }));
            }
            hooks.add(module.hook(normalMediaLayout).intercept(chain -> {
                MediaTileLayout layout = layoutOf(chain.getThisObject());
                return layout != null && layout.usesCustomLayout() ? null : chain.proceed();
            }));
            if (mediaArtworkLighting != null) {
                hooks.add(module.hook(mediaArtworkLighting).intercept(chain -> {
                    MediaTileLayout layout = layoutOf(chain.getThisObject());
                    return layout != null && layout.isHorizontal() ? null : chain.proceed();
                }));
            }
            hooks.add(module.hook(mediaLaunchBounds).intercept(chain ->
                    excludesFromLaunch(chain.getArg(1)) ? null : chain.proceed()));
            hooks.add(module.hook(mediaLaunchGhost).intercept(chain ->
                    excludesFromLaunch(chain.getArg(0)) || excludesFromLaunch(chain.getArg(2)) ? null : chain.proceed()));
            hooks.add(module.hook(inflateView).intercept(chain -> {
                if (!Boolean.TRUE.equals(inflatingLargePlayer.get()) || !"ImageButton".equals(chain.getArg(1))) {
                    return chain.proceed();
                }
                Context context = (Context) chain.getArg(2);
                AttributeSet attrs = (AttributeSet) chain.getArg(3);
                int id = attrs.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0);
                if (id == 0) return chain.proceed();
                return switch (context.getResources().getResourceEntryName(id)) {
                    case "oplus_media_panel_action_pre", "oplus_media_panel_action_next" ->
                            mediaActionButton.newInstance(context, attrs);
                    case "oplus_media_panel_action_play_or_pause" -> mediaPlaybackButton.newInstance(context, attrs);
                    default -> chain.proceed();
                };
            }));
            hooks.add(module.hook(finishMediaInflation).intercept(chain -> {
                if (Boolean.TRUE.equals(inflatingLargePlayer.get()) && chain.getThisObject() instanceof ViewGroup panel) {
                    addMissingMediaPlaceholders(panel);
                }
                return chain.proceed();
            }));
            hooks.add(module.hook(seekTimeSize).intercept(chain -> {
                if (!(chain.getThisObject() instanceof View view) || !largeAppearances.containsKey(view)) {
                    return chain.proceed();
                }
                int size = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11,
                        view.getResources().getDisplayMetrics()));
                return chain.proceed(new Object[]{size});
            }));
            hooks.add(module.hook(largeMediaLayout).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.layoutControls(largeControls);
                return result;
            }));
            if (largeAnimationBar != null) {
                hooks.add(module.hook(largeAnimationBar).intercept(chain -> {
                    var appearance = largeAppearances.get(chain.getThisObject());
                    return appearance == null ? chain.proceed() : appearance.animationBar();
                }));
            }
            if (intentBar != null) installIntentBarHooks(module, hooks);
            if (mediaAnimationFrame != null) {
                hooks.add(module.hook(mediaAnimationFrame).intercept(chain -> {
                    Object source = mediaAnimationSource.get(chain.getThisObject());
                    if (layoutOf(source) == null && !largeAppearances.containsKey(source)) return chain.proceed();
                    drawingYamadaAnimation.set(true);
                    try {
                        return chain.proceed();
                    } finally {
                        drawingYamadaAnimation.remove();
                    }
                }));
                hooks.add(module.hook(mediaDebugEnabled).intercept(chain ->
                        Boolean.TRUE.equals(drawingYamadaAnimation.get()) ? false : chain.proceed()));
            }
        }

        private float pillCornerRadius(View layout) {
            String name = layout.getClass().getName();
            boolean plugin = "com.oplus.systemui.plugins.qs.widget.OplusQsToggleSliderLayout".equals(name);
            boolean stock = "com.oplus.systemui.qs.widget.OplusQsToggleSliderLayout".equals(name);
            if (!plugin && !stock) return -1f;
            if (layout.getParent() instanceof SliderFrame) return -1f;
            try {
                if (poolGlobalTheme != null && Boolean.TRUE.equals(poolGlobalTheme.invoke(null))) return -1f;
                if (qsColorGlobalTheme != null
                        && Boolean.TRUE.equals(qsColorGlobalTheme.invoke(null, layout.getContext()))) {
                    return -1f;
                }
                if (stock && poolHighlightDefault != null
                        && !Boolean.TRUE.equals(poolHighlightDefault.invoke(null))) {
                    return -1f;
                }
            } catch (Throwable ignored) {
                return -1f;
            }
            int width = layout.getWidth() > 0 ? layout.getWidth() : layout.getMeasuredWidth();
            return width > 0 ? width / 2f : -1f;
        }

        private void pinPillCorner(View layout, float radius) {
            try {
                Object slider = sliderSeekBar.invoke(layout);
                if (slider == null) return;
                if (sliderBgRadius != null) sliderBgRadius.invoke(slider, radius);
                if (sliderBgWeight != null) sliderBgWeight.invoke(slider, 1.0f);
                if (sliderPadding != null) sliderPadding.invoke(slider, radius);
                if (sliderUpdateRadius != null) sliderUpdateRadius.invoke(slider, radius);
            } catch (Throwable error) {
                Log.w(ControlCentreModule.TAG, "Unable to pin slider corner radius", error);
            }
        }

        private void installHorizontalSliderHooks(ControlCentreModule module, List<HookHandle> hooks) {
            ClassLoader loader = setSliderRadius.getDeclaringClass().getClassLoader();
            try {
                Class<?> mirror = loader.loadClass(
                        "com.oplus.systemui.statusbar.policy.OplusQsBrightnessSliderMirrorController");
                Method show = mirror.getMethod("showMirror", View.class);
                hooks.add(module.hook(show).intercept(chain ->
                        horizontalSlider(chain.getArg(0)) ? null : chain.proceed()));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.w(ControlCentreModule.TAG, "Horizontal brightness mirror adapter unavailable", unavailable);
            }
            try {
                Class<?> manager = loader.loadClass("com.oplus.systemui.qs.slider.OplusQsSliderDetailAnimationManager");
                Class<?> onReady = loader.loadClass("kotlin.jvm.functions.Function0");
                Class<?> callback = loader.loadClass(
                        "com.oplusos.systemui.common.viewdialog.model.ViewDialogAnimationManager$AnimationCallBack");
                Method show = manager.getDeclaredMethod("showDetailFromView", View.class, int.class, onReady, callback);
                Method hide = manager.getDeclaredMethod("hideDetailToView", View.class, String.class, int.class);
                hooks.add(module.hook(show).intercept(chain -> horizontalSlider(chain.getArg(0))
                        ? chain.proceed(new Object[]{null, chain.getArg(1), chain.getArg(2), chain.getArg(3)})
                        : chain.proceed()));
                hooks.add(module.hook(hide).intercept(chain -> horizontalSlider(chain.getArg(0))
                        ? chain.proceed(new Object[]{null, chain.getArg(1), chain.getArg(2)})
                        : chain.proceed()));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.w(ControlCentreModule.TAG, "Horizontal slider detail adapter unavailable", unavailable);
            }
        }

        private static boolean horizontalSlider(Object candidate) {
            return candidate instanceof View slider && slider.getParent() instanceof SliderFrame frame
                    && frame.horizontal;
        }

        private void installIntentBarHooks(ControlCentreModule module, List<HookHandle> hooks) {
            hooks.add(module.hook(seekProgressChanged).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(intentBar.observerPanel.get(chain.getThisObject()));
                if (appearance != null) {
                    appearance.setPlaying(intentBar, intentBar.progressPlaying.getBoolean(chain.getArg(0)));
                    appearance.syncProgress(intentBar);
                }
                return result;
            }));
            hooks.add(module.hook(initSeekModel).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) {
                    appearance.attachModel(intentBar);
                    appearance.syncProgress(intentBar);
                }
                return result;
            }));
            hooks.add(module.hook(bindSeekProgress).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.syncProgress(intentBar);
                return result;
            }));
            hooks.add(module.hook(editSeekMode).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.syncProgress(intentBar);
                return result;
            }));
            hooks.add(module.hook(setSeekColors).intercept(chain -> {
                Object result = chain.proceed();
                var appearance = largeAppearances.get(chain.getThisObject());
                if (appearance != null) appearance.updateColors(intentBar, (ColorStateList) chain.getArg(0));
                return result;
            }));
            if (refreshArtworkLight != null) {
                hooks.add(module.hook(refreshArtworkLight).intercept(chain -> {
                    Object result = chain.proceed();
                    var appearance = largeAppearances.get(chain.getArg(0));
                    if (appearance != null) appearance.updateArtworkLight(intentBar);
                    return result;
                }));
            }
        }

        private static Method optionalMethod(Class<?> owner, String name, Class<?>... parameters) {
            try {
                return owner.getDeclaredMethod(name, parameters);
            } catch (NoSuchMethodException unavailable) {
                return null;
            }
        }

        private static Method publicMethod(Class<?> owner, String name, Class<?>... parameters) {
            try {
                return owner.getMethod(name, parameters);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        private static Method optionalPublicMethod(ClassLoader loader, String owner, String name,
                Class<?>... parameters) {
            try {
                return publicMethod(loader.loadClass(owner), name, parameters);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        private void addMissingMediaPlaceholders(ViewGroup panel) {
            for (String name : new String[]{"oplus_media_blur_overlay_placeholder", "oplus_media_volume_seekbar_placeholder",
                    "oplus_media_container_seekbar_placeholder", "oplus_media_container_couiseekbar_placeholder",
                    "oplus_media_favorite_placeholder", "oplus_media_lyric_placeholder", "oplus_media_output_placeholder"}) {
                int id = panel.getResources().getIdentifier(name, "id", "com.android.systemui");
                if (id == 0 || panel.findViewById(id) != null) continue;
                View placeholder = new View(panel.getContext());
                placeholder.setId(id);
                placeholder.setVisibility(View.GONE);
                panel.addView(placeholder, 0, 0);
            }
        }

        private boolean excludesFromLaunch(Object element) {
            var reference = launchElements.get(element);
            var layout = reference == null ? null : reference.get();
            return layout != null && layout.excludesFromLaunch((View) element);
        }

        private MediaTileLayout layoutOf(Object player) {
            var reference = mediaLayouts.get(player);
            return reference == null ? null : reference.get();
        }

        private Drawable artworkLightOf(View player) throws ReflectiveOperationException {
            if (artworkLight == null) return null;
            Object light = artworkLight.get(mediaBackground.invoke(player));
            return light instanceof Drawable drawable ? drawable : null;
        }
    }

    private record GroupedSliderApi(Constructor<?> holder, Method clearRadiusListener, Class<?> sliderType) {
        GroupedSliderApi(ClassLoader loader, String prefix, Class<?> base, Class<?> model)
                throws ReflectiveOperationException {
            this(resolveHolder(loader, prefix, base, model),
                    loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout")
                            .getMethod("setOnRadiusUpdateListener", loader.loadClass("kotlin.jvm.functions.Function2")),
                    loader.loadClass("com.oplus.systemui.plugins.qs.widget.OplusQsToggleSliderLayout"));
        }

        private static Constructor<?> resolveHolder(ClassLoader loader, String prefix, Class<?> base, Class<?> model)
                throws ReflectiveOperationException {
            return loader.loadClass(prefix + "EditableBrightnessVolumeViewHolder").asSubclass(base)
                    .getConstructor(Context.class, ViewGroup.class, model);
        }
    }

    static final class SliderPair {
        private final Api api;
        private final Context context;
        private final Object model;
        private Object holder;
        private View brightness, volume;
        private int users;
        private boolean brightnessListening, volumeListening, listening;
        private boolean failed;

        static SliderPair create(Api api, Context context, Object model) {
            return api.groupedSliders == null ? null : new SliderPair(api, context, model);
        }

        private SliderPair(Api api, Context context, Object model) {
            this.api = api;
            this.context = context;
            this.model = model;
        }

        boolean failed() { return failed; }

        View acquire(boolean bright) throws ReflectiveOperationException {
            if (holder == null) {
                GroupedSliderApi grouped = api.groupedSliders;
                Object newHolder = grouped.holder().newInstance(context, new FrameLayout(context), model);
                View container = (View) api.inner.invoke(api.deformation.invoke(newHolder));
                if (container == null) throw new IllegalStateException("Missing ColorOS slider container");
                View newBrightness = findSlider(container, grouped, "brightness_slider");
                View newVolume = findSlider(container, grouped, "qs_volume_slider_layout");
                api.created.invoke(newHolder);
                // The original callback adjusts the outline around both sliders in their old container.
                grouped.clearRadiusListener().invoke(newBrightness, (Object) null);
                ((ViewGroup) newBrightness.getParent()).removeView(newBrightness);
                ((ViewGroup) newVolume.getParent()).removeView(newVolume);
                holder = newHolder;
                brightness = newBrightness;
                volume = newVolume;
            }
            users++;
            return bright ? brightness : volume;
        }

        private static View findSlider(View container, GroupedSliderApi api, String name) {
            int id = container.getResources().getIdentifier(name, "id", "com.android.systemui");
            View slider = id == 0 ? null : container.findViewById(id);
            if (!api.sliderType().isInstance(slider) || !(slider.getParent() instanceof ViewGroup)) {
                throw new IllegalStateException("Missing ColorOS slider " + name);
            }
            return slider;
        }

        void setListening(boolean bright, boolean enabled) throws ReflectiveOperationException {
            if (bright) brightnessListening = enabled;
            else volumeListening = enabled;
            boolean next = brightnessListening || volumeListening;
            if (listening == next) return;
            api.setListening.invoke(holder, next);
            listening = next;
        }

        void release() {
            if (--users != 0) return;
            holder = null;
            brightness = volume = null;
            listening = false;
        }
    }

    static final class Slider implements TileSource {
        private final Api api;
        private final Context context;
        private final Object model;
        private final boolean brightness;
        private final SliderPair pair;
        private Object holder;
        private boolean acquiredFromPair;
        private boolean listening;

        Slider(Api api, Context context, Object model, boolean brightness, SliderPair pair) {
            this.api = api;
            this.context = context;
            this.model = model;
            this.brightness = brightness;
            this.pair = pair;
        }

        @Override public String id() {
            return SystemControls.SLIDER_SPEC + (brightness ? "/brightness" : "/volume");
        }
        @Override public TileLayout.Span defaultSize() { return TileLayout.Span.TALL; }
        @Override public TileLayout.Span allowedSize(TileLayout.Span proposed) {
            if (proposed.columns() < 2) return TileLayout.Span.TALL;
            return proposed.rows() == 1 ? TileLayout.Span.WIDE : TileLayout.Span.LARGE;
        }
        @Override public List<TileLayout.Span> resizeSizes() {
            return List.of(TileLayout.Span.TALL, TileLayout.Span.LARGE, TileLayout.Span.WIDE);
        }
        @Override public boolean removable() { return false; }
        @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
        @Override public boolean reuseViewOnResize() { return true; }

        @Override public View resizeContent(View view) {
            return ((SliderFrame) view).icon;
        }

        private View wrap(View view, TileLayout.Span span) throws ReflectiveOperationException {
            return new SliderFrame(view, (View) api.sliderIcon.invoke(view),
                    (ProgressBar) api.sliderSeekBar.invoke(view), api.sliderMaterial, span);
        }

        @Override public void updateShape(View view, float widthProgress) {
            SliderFrame frame = (SliderFrame) view;
            api.sliderWidths.put(frame.slider, frame.horizontal ? 0f : widthProgress);
        }

        @Override public void resizeView(View view, TileLayout.Span span) {
            ((SliderFrame) view).setHorizontal(span.equals(TileLayout.Span.WIDE));
        }

        @Override public View createView(TileLayout.Span span) {
            if (pair != null && pair.failed()) return null;
            try {
                if (pair != null) {
                    View view = pair.acquire(brightness);
                    acquiredFromPair = true;
                    updateListening();
                    return wrap(view, span);
                }
                Constructor<?> constructor = brightness ? api.brightness : api.volume;
                holder = constructor.newInstance(context, new FrameLayout(context), model);
                api.created.invoke(holder);
                Object frame = api.deformation.invoke(holder);
                View view = (View) api.inner.invoke(frame);
                if (view == null) return null;
                if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
                updateListening();
                return wrap(view, span);
            } catch (ReflectiveOperationException | RuntimeException error) {
                if (pair != null) pair.failed = true;
                Log.w(ControlCentreModule.TAG, "Unable to initialize the native slider", error);
                return null;
            }
        }

        @Override public void start(Consumer<State> observer) {
            listening = true;
            String label = brightness ? NativeTile.localized(context, "Brightness", "Яркость")
                    : NativeTile.localized(context, "Volume", "Громкость");
            observer.accept(new State(label, "", null, brightness ? "☀︎" : "◖))",
                    0xff434b55, 1, false, false));
            updateListening();
        }

        @Override public void stop() {
            listening = false;
            updateListening();
        }

        @Override public void releaseView(View view) {
            stop();
            SliderFrame frame = (SliderFrame) view;
            frame.setHorizontal(false);
            frame.removeView(frame.slider);
            api.sliderWidths.remove(frame.slider);
            holder = null;
            if (acquiredFromPair) {
                pair.release();
                acquiredFromPair = false;
            }
        }

        private void updateListening() {
            try {
                if (acquiredFromPair) pair.setListening(brightness, listening);
                else if (holder != null) api.setListening.invoke(holder, listening);
            } catch (ReflectiveOperationException error) {
                Log.w(ControlCentreModule.TAG, "Unable to change native slider listening", error);
            }
        }
    }

    private record HorizontalSliderMaterial(Object manager, Method background, Method fill, Method stroke) {
        static HorizontalSliderMaterial resolve(ClassLoader loader) {
            try {
                Class<?> type = loader.loadClass("com.oplus.systemui.qs.base.util.QsSeekBarBlurManager");
                Class<?> layout = loader.loadClass("com.oplus.systemui.qs.base.seek.OplusQsBaseToggleSliderLayout");
                Class<?>[] shape = {View.class, Rect.class, float.class, float.class,
                        boolean.class, boolean.class, float.class};
                Object manager = type.getField("INSTANCE").get(null);
                Method stroke = layout.getMethod("isSupportStroke");
                try {
                    return new HorizontalSliderMaterial(manager, type.getMethod("getSeekBarBackground", shape),
                            type.getMethod("getSeekBarActiveDrawable", shape), stroke);
                } catch (NoSuchMethodException legacy) {
                    return new HorizontalSliderMaterial(manager,
                            type.getMethod("getSeekBarBackground", View.class, Rect.class,
                                    float.class, float.class, boolean.class),
                            type.getMethod("getSeekBarActiveDrawable", View.class), stroke);
                }
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                Log.w(ControlCentreModule.TAG, "Horizontal slider material unavailable", unavailable);
                return null;
            }
        }

        Drawable create(Method method, SliderFrame host, Rect bounds, float radius)
                throws ReflectiveOperationException {
            if (method.getParameterCount() == 1) return (Drawable) method.invoke(manager, host);
            Object withStroke = stroke.invoke(host.slider);
            if (method.getParameterCount() == 5) {
                return (Drawable) method.invoke(manager, host, bounds, radius, 0f, withStroke);
            }
            return (Drawable) method.invoke(manager, host, bounds, radius, 0f,
                    withStroke, false, 1f);
        }
    }

    private static final class SliderFrame extends ViewGroup {
        private final View slider, icon;
        private final ProgressBar progress;
        private final HorizontalSliderMaterial material;
        private final Matrix touchTransform = new Matrix();
        private final Rect trackBounds = new Rect();
        private final Path trackShape = new Path();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Drawable track, fill;
        private boolean materialFailed;
        private boolean horizontal;

        SliderFrame(View slider, View icon, ProgressBar progress, HorizontalSliderMaterial material,
                TileLayout.Span span) {
            super(slider.getContext());
            this.slider = slider;
            this.icon = icon;
            this.progress = progress;
            this.material = material;
            setClipChildren(false);
            setClipToPadding(false);
            addView(slider, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            setHorizontal(span.equals(TileLayout.Span.WIDE));
        }

        void setHorizontal(boolean horizontal) {
            if (this.horizontal == horizontal) return;
            this.horizontal = horizontal;
            if (!horizontal) releaseMaterial();
            requestLayout();
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
            slider.measure(horizontal ? heightSpec : widthSpec, horizontal ? widthSpec : heightSpec);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int width = slider.getMeasuredWidth(), height = slider.getMeasuredHeight();
            int x = (getWidth() - width) / 2, y = (getHeight() - height) / 2;
            slider.layout(x, y, x + width, y + height);
            if (horizontal) {
                // Translate the input axis only. Native drawing and blur stay in screen coordinates.
                touchTransform.setRotate(-90);
                touchTransform.postTranslate(0, getWidth());
                trackBounds.set(0, 0, getWidth(), getHeight());
                trackShape.reset();
                float radius = getHeight() / 2f;
                trackShape.addRoundRect(0, 0, getWidth(), getHeight(), radius, radius, Path.Direction.CW);
            }
            if (changed) releaseMaterial();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            if (!horizontal) {
                super.dispatchDraw(canvas);
                return;
            }
            if (trackBounds.isEmpty()) return;
            ensureMaterial();
            float fraction = progress == null ? 0 : (progress.getProgress() - progress.getMin())
                    / (float) Math.max(1, progress.getMax() - progress.getMin());
            float filled = getWidth() * Math.max(0, Math.min(1, fraction));
            float radius = getHeight() / 2f;
            if (track != null) {
                track.draw(canvas);
            } else {
                paint.setColor(0x663b414a);
                canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
            }
            if (filled > 0) {
                int save = canvas.save();
                canvas.clipRect(0, 0, filled, getHeight());
                canvas.clipPath(trackShape);
                if (fill != null) {
                    fill.draw(canvas);
                } else {
                    paint.setColor(0xfff4f6fb);
                    canvas.drawRect(0, 0, filled, getHeight(), paint);
                }
                canvas.restoreToCount(save);
            }
            if (icon != null && icon.getWidth() > 0 && icon.getHeight() > 0) {
                int save = canvas.save();
                float left = radius - icon.getWidth() / 2f;
                float top = radius - icon.getHeight() / 2f;
                canvas.translate(left, top);
                icon.draw(canvas);
                canvas.restoreToCount(save);
            }
        }

        private void ensureMaterial() {
            if (material == null || materialFailed || track != null || !isAttachedToWindow()) return;
            try {
                track = material.create(material.background(), this, trackBounds, getHeight() / 2f);
                fill = material.create(material.fill(), this, trackBounds, getHeight() / 2f);
                for (Drawable layer : new Drawable[]{track, fill}) {
                    if (layer == null) continue;
                    layer.setCallback(this);
                    layer.setBounds(trackBounds);
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                materialFailed = true;
                releaseMaterial();
                Log.w(ControlCentreModule.TAG, "Unable to draw horizontal slider material", unavailable);
            }
        }

        private void releaseMaterial() {
            for (Drawable layer : new Drawable[]{track, fill}) {
                if (layer == null) continue;
                layer.setVisible(false, false);
                unscheduleDrawable(layer);
                layer.setCallback(null);
            }
            track = fill = null;
        }

        @Override protected boolean verifyDrawable(Drawable drawable) {
            return drawable == track || drawable == fill || super.verifyDrawable(drawable);
        }

        @Override public void onDescendantInvalidated(View child, View target) {
            super.onDescendantInvalidated(child, target);
            if (horizontal) invalidate();
        }

        @Override protected void onDetachedFromWindow() {
            releaseMaterial();
            super.onDetachedFromWindow();
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (!horizontal) return super.dispatchTouchEvent(event);
            MotionEvent nativeEvent = MotionEvent.obtain(event);
            boolean handled;
            try {
                nativeEvent.transform(touchTransform);
                handled = slider.dispatchTouchEvent(nativeEvent);
            } finally {
                nativeEvent.recycle();
            }
            int action = event.getActionMasked();
            if (getParent() != null) {
                if (handled && action == MotionEvent.ACTION_DOWN) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
            invalidate();
            return handled;
        }
    }

    static final class Media extends SystemControls.Media {
        private final Api api;
        private final NativeTile.Api templates;
        private final Object stub;
        private final Context context;
        private record Player(Object element, Object size, View view) {}
        private final Map<View, Player> players = new IdentityHashMap<>();
        private final Map<View, Player> largePlayers = new IdentityHashMap<>();
        private Consumer<State> fallbackObserver;
        private boolean failedToCreatePlayer;

        Media(Api api, NativeTile.Api templates, Object stub, Context context) {
            super(context);
            this.api = api;
            this.templates = templates;
            this.stub = stub;
            this.context = context;
        }

        @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
        @Override public boolean reuseViewOnResize() { return true; }

        @Override public void start(Consumer<State> observer) {
            fallbackObserver = observer;
            if (failedToCreatePlayer) super.start(observer);
        }

        @Override public void stop() {
            if (failedToCreatePlayer) super.stop();
            fallbackObserver = null;
        }

        @Override public void resizeView(View view, TileLayout.Span span) {
            ((MediaTileLayout) view).setSpan(span);
        }

        float cornerRadius(View view, float fallback) {
            try {
                Object drawable = api.mediaBackground.invoke(((MediaTileLayout) view).visiblePlayer());
                Object path = templates.pathProvider.invoke(drawable);
                return (float) templates.mediaRadius.invoke(path, drawable);
            } catch (ReflectiveOperationException | RuntimeException error) {
                return fallback;
            }
        }

        @Override public View createView(TileLayout.Span span) {
            try {
                Object media = api.bindMedia.invoke(stub, "media", context);
                Object size = api.mediaSize.newInstance(1, 2);
                View nativeView = (View) api.createMedia.invoke(media, size, true, true);
                if (nativeView == null || nativeView.getParent() != null) return useFallback();
                MediaTileLayout view = new MediaTileLayout(context, api.mediaLayout, nativeView, span,
                        api.artworkLightOf(nativeView),
                        () -> createLargePlayer(media, nativeView));
                var reference = new WeakReference<>(view);
                api.mediaLayouts.put(nativeView, reference);
                view.forEachElement(element -> api.launchElements.put(element, reference));
                players.put(view, new Player(media, size, nativeView));
                if (failedToCreatePlayer) {
                    if (fallbackObserver != null) super.stop();
                    failedToCreatePlayer = false;
                }
                return view;
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to initialize the native media panel", error);
                return useFallback();
            }
        }

        private View useFallback() {
            if (!failedToCreatePlayer && fallbackObserver != null) super.start(fallbackObserver);
            failedToCreatePlayer = true;
            return null;
        }

        private View createLargePlayer(Object media, View normal) {
            api.inflatingLargePlayer.set(true);
            try {
                Object size = api.mediaSize.newInstance(4, 2);
                View view = (View) api.createMedia.invoke(media, size, true, true);
                if (view == null || view == normal || view.getParent() != null) return null;
                if (MediaSeekbarAppearance.find(view, "oplus_media_panel_container_progress") instanceof ProgressBar seekbar) {
                    var appearance = new MediaSeekbarAppearance(view, seekbar);
                    api.largeAppearances.put(view, appearance);
                    if (api.intentBar != null) {
                        try {
                            appearance.useIntentBar(api.intentBar);
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            Log.w(ControlCentreModule.TAG, "Unable to initialize the native detailed media seekbar", unavailable);
                        }
                    }
                    appearance.layoutControls(api.largeControls);
                    if (api.setAnimationSeekbar != null) api.setAnimationSeekbar.invoke(view, appearance.animationBar());
                }
                largePlayers.put(normal, new Player(media, size, view));
                return view;
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to initialize the native large media panel", error);
                return null;
            } finally {
                api.inflatingLargePlayer.remove();
            }
        }

        @Override public void releaseView(View view) {
            try {
                Player player = players.remove(view);
                if (player != null) {
                    MediaTileLayout layout = (MediaTileLayout) view;
                    layout.forEachElement(api.launchElements::remove);
                    layout.restoreArtworkLight();
                    api.mediaLayouts.remove(player.view());
                    Player large = largePlayers.remove(player.view());
                    if (large != null) {
                        var appearance = api.largeAppearances.remove(large.view());
                        if (appearance != null) {
                            appearance.releaseIntentBar();
                            if (api.setAnimationSeekbar != null) {
                                api.setAnimationSeekbar.invoke(large.view(), appearance.animationBar());
                            }
                        }
                        api.recycleMedia.invoke(large.element(), large.size(), large.view());
                    }
                    api.recycleMedia.invoke(player.element(), player.size(), player.view());
                }
            } catch (ReflectiveOperationException error) {
                Log.w(ControlCentreModule.TAG, "Unable to release the native media panel", error);
            }
        }
    }
}
