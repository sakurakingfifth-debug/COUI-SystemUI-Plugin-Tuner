package immo.controlcentre;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.PowerManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class MediaSeekbarAppearance {
    private static final int SEEK_GLOW_HEIGHT_DP = 76;
    static final class IntentBar {
        final Constructor<?> constructor;
        final Field model, observerPanel, progressPlaying, supportLight, artworkColor, editing;
        final Method attachHandlers, thumbOffset, material, theme, moveType, lightColor, colors, playback;
        final Object playing, paused;

        IntentBar(Class<?> large, Class<?> observer, Class<?> progress) throws ReflectiveOperationException {
            ClassLoader loader = large.getClassLoader();
            Class<?> type = loader.loadClass("com.coui.appcompat.seekbar.COUIIntentSeekBar");
            Class<?> state = loader.loadClass("com.coui.appcompat.seekbar.PlaybackState");
            constructor = type.getConstructor(Context.class);
            thumbOffset = type.getMethod("setThumbOffset", int.class);
            material = type.getMethod("setUseMaterialEffect", int.class);
            theme = type.getMethod("setFollowSystemTheme", boolean.class);
            moveType = type.getMethod("setMoveType", int.class);
            lightColor = type.getMethod("setConicLightColor", int.class);
            colors = type.getMethod("setSeekBarColors", ColorStateList.class, ColorStateList.class, ColorStateList.class);
            playback = type.getMethod("setPlaybackState", state);
            playing = state.getField("PLAYING").get(null);
            paused = state.getField("PAUSED").get(null);
            model = ControlCentreModule.field(large, "seekBarViewModel");
            observerPanel = ControlCentreModule.field(observer, "oplusQsMediaPanelView");
            progressPlaying = ControlCentreModule.field(progress, "playing");
            supportLight = ControlCentreModule.field(large.getSuperclass(), "isSupportLightEffect");
            artworkColor = ControlCentreModule.field(large.getSuperclass(), "primaryColor80");
            editing = ControlCentreModule.field(large.getSuperclass(), "isEditMode");
            Method attach = null;
            for (Method method : model.getType().getMethods()) {
                if (method.getName().equals("attachTouchSeekBarHandlers") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isAssignableFrom(type)) {
                    attach = method;
                    break;
                }
            }
            if (attach == null) throw new NoSuchMethodException("attachTouchSeekBarHandlers");
            attachHandlers = attach;
        }
    }

    static final class Controls {
        final Field topToTop, topToBottom, bottomToBottom, bottomToTop, startToStart, endToEnd, chainStyle;

        Controls(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> params = loader.loadClass("androidx.constraintlayout.widget.ConstraintLayout$LayoutParams");
            topToTop = params.getField("topToTop");
            topToBottom = params.getField("topToBottom");
            bottomToBottom = params.getField("bottomToBottom");
            bottomToTop = params.getField("bottomToTop");
            startToStart = params.getField("startToStart");
            endToEnd = params.getField("endToEnd");
            chainStyle = params.getField("horizontalChainStyle");
        }
    }

    private final View panel, row;
    private final ProgressBar stock;
    private final View[] buttons;
    private ProgressBar intent;
    private FrameLayout seekSlot;
    private boolean clipChildren, clipPadding, clipPanelChildren;
    private int stockVisibility;
    private float rowTranslationZ;
    private Object attachedModel;
    private boolean playing;
    private final int trackColor;
    private int fillColor, displayedLight;

    MediaSeekbarAppearance(View panel, ProgressBar stock) {
        this.panel = panel;
        this.stock = stock;
        row = find(panel, "ll_container");
        buttons = new View[]{find(panel, "oplus_media_panel_action_pre"),
                find(panel, "oplus_media_panel_action_play_or_pause"), find(panel, "oplus_media_panel_action_next")};
        styleTime(find(panel, "oplus_media_panel_container_time"), Gravity.START);
        styleTime(find(panel, "oplus_media_panel_container_all_time"), Gravity.END);
        if (row instanceof LinearLayout line) {
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setBaselineAligned(false);
        }
        int divider = panel.getResources().getIdentifier("couiColorDivider", "attr", "com.android.systemui");
        TypedValue value = new TypedValue();
        trackColor = panel.getContext().getTheme().resolveAttribute(divider, value, true)
                && value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT
                ? value.data : 0x33ffffff;
        fillColor = 0xffffffff;
    }

    void useIntentBar(IntentBar api) throws ReflectiveOperationException {
        if (!(stock.getParent() instanceof LinearLayout line)) return;
        ProgressBar candidate = (ProgressBar) api.constructor.newInstance(stock.getContext());
        api.thumbOffset.invoke(candidate, 0);
        candidate.setContentDescription(stock.getContentDescription());
        api.theme.invoke(candidate, false);
        api.moveType.invoke(candidate, 1);
        int index = line.indexOfChild(stock);
        ViewGroup.LayoutParams slot = stock.getLayoutParams();
        FrameLayout container = new FrameLayout(stock.getContext());
        container.setClipChildren(false);
        container.setClipToPadding(false);
        // The OEM progress observer writes to the original typed field. Leave that view in
        // the hierarchy and give the visible IntentSeekBar the same native seek model.
        intent = candidate;
        try {
            attachModel(api);
            updateColors(api, null);
            syncProgress(api);
        } catch (ReflectiveOperationException | RuntimeException error) {
            intent = null;
            throw error;
        }
        stockVisibility = stock.getVisibility();
        clipChildren = line.getClipChildren();
        clipPadding = line.getClipToPadding();
        rowTranslationZ = line.getTranslationZ();
        if (line.getParent() instanceof ViewGroup parent) {
            clipPanelChildren = parent.getClipChildren();
            parent.setClipChildren(false);
        }
        line.setClipChildren(false);
        line.setClipToPadding(false);
        line.setTranslationZ(rowTranslationZ + 1);
        line.removeViewAt(index);
        container.addView(stock, new FrameLayout.LayoutParams(-1, -1));
        stock.setVisibility(View.GONE);
        int glowHeight = Math.round(SEEK_GLOW_HEIGHT_DP * stock.getResources().getDisplayMetrics().density);
        // Keep the original row and hit area. The native shader uses the taller child
        // so its falloff can draw outside that slot while staying centered on the track.
        container.addView(candidate, new FrameLayout.LayoutParams(-1,
                Math.max(slot.height, glowHeight), Gravity.CENTER));
        line.addView(container, index, slot);
        seekSlot = container;
    }

    void releaseIntentBar() {
        if (seekSlot == null || !(seekSlot.getParent() instanceof LinearLayout line)) return;
        int index = line.indexOfChild(seekSlot);
        ViewGroup.LayoutParams params = seekSlot.getLayoutParams();
        line.removeViewAt(index);
        seekSlot.removeView(stock);
        stock.setVisibility(stockVisibility);
        line.addView(stock, index, params);
        if (line.getParent() instanceof ViewGroup parent) parent.setClipChildren(clipPanelChildren);
        line.setClipChildren(clipChildren);
        line.setClipToPadding(clipPadding);
        line.setTranslationZ(rowTranslationZ);
        intent = null;
        seekSlot = null;
        attachedModel = null;
    }

    View animationBar() {
        return intent != null ? intent : stock;
    }

    void attachModel(IntentBar api) throws ReflectiveOperationException {
        if (intent == null) return;
        Object model = api.model.get(panel);
        if (model != null && model != attachedModel) {
            api.attachHandlers.invoke(model, intent);
            attachedModel = model;
        }
    }

    void syncProgress(IntentBar api) throws ReflectiveOperationException {
        if (intent == null) return;
        boolean enabled = stock.isEnabled() && !api.editing.getBoolean(panel);
        intent.setEnabled(enabled);
        intent.setClickable(enabled);
        intent.setFocusable(enabled);
        if (intent.getMax() != stock.getMax()) intent.setMax(stock.getMax());
        if (intent.getProgress() != stock.getProgress()) intent.setProgress(stock.getProgress());
    }

    void setPlaying(IntentBar api, boolean next) throws ReflectiveOperationException {
        if (intent == null || playing == next) return;
        playing = next;
        api.playback.invoke(intent, next ? api.playing : api.paused);
    }

    void updateColors(IntentBar api, ColorStateList stockColors) throws ReflectiveOperationException {
        if (intent == null) return;
        PowerManager power = panel.getContext().getSystemService(PowerManager.class);
        boolean useLight = api.supportLight.getBoolean(panel) && (power == null || !power.isPowerSaveMode());
        fillColor = stockColors == null ? fillColor : stockColors.getDefaultColor();
        api.material.invoke(intent, useLight ? 1 : 0);
        if (useLight) updateArtworkLight(api);
        api.colors.invoke(intent, ColorStateList.valueOf(trackColor), useLight ? null : ColorStateList.valueOf(fillColor), null);
    }

    void updateArtworkLight(IntentBar api) throws ReflectiveOperationException {
        if (intent == null) return;
        int light = api.artworkColor.getInt(panel);
        if (light == 0) light = fillColor;
        if (displayedLight != light) {
            api.lightColor.invoke(intent, light);
            displayedLight = light;
        }
    }

    void layoutControls(Controls api) throws ReflectiveOperationException {
        if (row == null || !(row.getLayoutParams() instanceof ViewGroup.MarginLayoutParams line)) return;
        float density = panel.getResources().getDisplayMetrics().density;
        int gap = Math.round(density * 20);
        int minSize = Math.round(density * 28);
        int rowGap = Math.round(density * 6);
        if (api.bottomToTop.getInt(line) != -1) {
            api.bottomToTop.setInt(line, -1);
            line.topMargin = rowGap;
            row.setLayoutParams(line);
        }
        int centerOfTrack = Math.max(0, line.height) / 2;
        for (int i = 0; i < buttons.length; i++) {
            View button = buttons[i];
            if (button == null || button.getParent() != row.getParent()
                    || !(button.getLayoutParams() instanceof ViewGroup.MarginLayoutParams params)) continue;
            boolean first = i == 0, last = i == buttons.length - 1;
            int start = first ? 0 : gap;
            if (api.topToTop.getInt(params) == row.getId() && params.topMargin == centerOfTrack
                    && params.bottomMargin == 0 && params.getMarginStart() == start && params.getMarginEnd() == 0
                    && params.width >= minSize && params.height >= minSize) continue;
            api.topToTop.setInt(params, row.getId());
            api.topToBottom.setInt(params, -1);
            api.bottomToTop.setInt(params, -1);
            api.bottomToBottom.setInt(params, 0);
            if (first) {
                api.startToStart.setInt(params, 0);
                api.chainStyle.setInt(params, 2);
            }
            if (last) api.endToEnd.setInt(params, 0);
            params.topMargin = centerOfTrack;
            params.bottomMargin = 0;
            params.setMarginStart(start);
            params.setMarginEnd(0);
            params.width = Math.max(params.width, minSize);
            params.height = Math.max(params.height, minSize);
            button.setLayoutParams(params);
        }
    }

    private void styleTime(View view, int alignment) {
        if (!(view instanceof TextView text)) return;
        text.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        text.setLetterSpacing(0);
        text.setFontFeatureSettings("tnum");
        text.setIncludeFontPadding(false);
        text.setGravity(alignment | Gravity.CENTER_VERTICAL);
    }

    static View find(View panel, String name) {
        int id = panel.getResources().getIdentifier(name, "id", "com.android.systemui");
        return panel.findViewById(id);
    }
}
