package com.revo.livephoto6s.hook;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 相机里的「实况时长」条 —— 用**独立窗口**承载。
 *
 * 为什么不再挂在相机的 DecorView 上：背景模糊是系统合成层，挂在别人的 window 里时
 * 只能按矩形图层裁剪，四角永远是直角。改成自己的 WindowManager 窗口后，模糊走
 * {@code FLAG_BLUR_BEHIND} + {@code setBlurBehindRadius()}，由窗口自己负责合成，
 * 圆角、透明度、跟随背景都由系统保证。
 *
 * 材质：暖色渐变 + 顶部高光（TintOverlay）；拿不到窗口模糊时退回 COUI 材质（截帧）。
 * 动效：COUI Dialog 的资源参数（入场 250ms cubic-bezier(.3,0,.1,1) / 退场 150ms (.3,0,1,1)）。
 */
public final class LivePhotoPanel {

    // 不自动关闭：只能通过再次点实况图标、或点刻度条以外区域关闭

    static final String STATE_PREFS = "livephoto6s_state";
    static final String STATE_MS = "ms";
    static final String STATE_REV = "rev";

    private static View sRoot;
    private static WindowManager sWm;
    private static WindowManager.LayoutParams sParams;
    private static TextView sValueText;
    private static RulerView sRuler;
    private static Activity sActivity;
    private static boolean sVisible;
    private static boolean sDirty;
    /** 刚被"点外部"关掉的时刻：紧接着图标那一下 onClick 不要再把它打开 */
    private static long sHiddenAt;

    private static final Handler sHandler = new Handler(Looper.getMainLooper());


    static boolean isVisible() {
        return sVisible;
    }

    public static boolean toggleFromContext(Context ctx) {
        Activity a = activityOf(ctx);
        if (a == null) {
            return false;
        }
        if (sVisible) {
            hide();
            return true;
        }
        return show(a);
    }

    public static boolean toggle(View anchor) {
        if (sVisible) {
            hide();
            return true;
        }
        Activity a = activityOf(anchor.getContext());
        if (a == null) {
            a = activityOf(anchor.getRootView().getContext());
        }
        if (a == null) {
            XLog.w("toggle: no activity from view " + anchor);
            return false;
        }
        return show(a);
    }

    private static boolean show(Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return false;
        }
        if (!HookConfig.cameraEnabled()) {
            return false;   // 设置里关掉「实况拍摄」就不唤出进度条
        }
        if (System.currentTimeMillis() - sHiddenAt < 300) {
            return false;   // 同一手势刚关掉，别又弹回来
        }
        try {
            sActivity = activity;
            Context ctx = activity;
            float d = ctx.getResources().getDisplayMetrics().density;

            WindowManager wm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                return false;
            }

            final float radius = dp(ctx, 32f);
            final FrameLayout root = new FrameLayout(ctx);
            FrameLayout pill = new FrameLayout(ctx);

            // 顶部小标题：和官方「曝光调整」同一个位置与材质
            android.widget.TextView chip = new android.widget.TextView(ctx);
            // 相机进程里拿不到模块的 R，直接按系统语言选字面量
            chip.setText("en".equals(java.util.Locale.getDefault().getLanguage()) ? "Live time" : "实况时间");
            chip.setTextColor(0xFFF2F2F2);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            chip.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            chip.setGravity(Gravity.CENTER);
            float chipRadius = dp(ctx, 6.5f);
            android.graphics.drawable.GradientDrawable chipBg = new android.graphics.drawable.GradientDrawable();
            chipBg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            chipBg.setCornerRadius(chipRadius);
            chipBg.setColor(0xFF2B2B2B);
            chip.setBackground(chipBg);
            chip.setPadding(dp(ctx, 11), dp(ctx, 5), dp(ctx, 11), dp(ctx, 5));
            FrameLayout.LayoutParams chipLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            root.addView(chip, chipLp);
            // 底色画在 background（否则会盖住文字/刻度），描边画在 foreground
            final TintOverlay tint = new TintOverlay(ctx, radius, true);
            pill.setBackground(tint);
            

            // 数值
            sValueText = new TextView(ctx);
            sValueText.setTextColor(0xFFFFFFFF);
            sValueText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            sValueText.setGravity(Gravity.CENTER);
            sValueText.setTypeface(sValueText.getTypeface(), android.graphics.Typeface.BOLD);
            FrameLayout.LayoutParams valueLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            valueLp.topMargin = dp(ctx, 6);
            pill.addView(sValueText, valueLp);

            // 刻度
            sRuler = new RulerView(ctx);
            FrameLayout.LayoutParams rulerLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 24), Gravity.BOTTOM);
            rulerLp.leftMargin = dp(ctx, 20);
            rulerLp.rightMargin = dp(ctx, 16);
            rulerLp.bottomMargin = dp(ctx, 5);
            pill.addView(sRuler, rulerLp);

            // 边缘高光。横屏时胶囊正好铺满 root（没有标题占位），用 60dp/2 的半径就能贴合，
            // 会跟着内容一起转，看起来就是竖条的高光边
            final boolean isLandscapeNow =
                    ctx.getResources().getConfiguration().orientation
                            == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
            final float rimR = isLandscapeNow ? dp(ctx, 30) : radius;
            final int bleed = dp(ctx, RimView.BLEED_DP);
            FrameLayout.LayoutParams glowLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            glowLp.setMargins(-bleed, -bleed, -bleed, -bleed);
            pill.addView(new RimView(ctx, rimR + bleed, true), glowLp);
            pill.addView(new RimView(ctx, rimR, false), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            float current = HookConfig.targetMs() / 1000f;
            sRuler.setValue(current, false);
            updateValueText(current);
            sRuler.setOnValueChanged((value, fromUser) -> {
                updateValueText(value);
                if (fromUser) {
                    HookConfig.setRuntimeMs(Math.round(value * 1000f));
                    sDirty = true;
                }
            });

            // 窗口：贴底部控制区上方，左右各留 16dp

            ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
            int screenW = decor.getWidth() > 0
                    ? decor.getWidth() : ctx.getResources().getDisplayMetrics().widthPixels;
            int screenH = decor.getHeight() > 0
                    ? decor.getHeight() : ctx.getResources().getDisplayMetrics().heightPixels;
            int height = dp(ctx, 60);
            int chipBlock = dp(ctx, 28) + dp(ctx, 6);  // 标题 + 间距
            int marginBottom = Math.max(dp(ctx, 90), bottomMargin(ctx, decor, screenH));
            boolean landscape = screenW > screenH;
            if (landscape) {
                // 横屏：相机底部控制区在下方，条子仍保持竖屏那种横向样式，只是按横屏屏高重新定位
                marginBottom = dp(ctx, 120);
            }

            final boolean landscapeOrientation = screenW > screenH;
            // 条子长度永远按「屏幕短边」算：横屏时 short side = 屏高，否则会溢出屏幕
            final int barW = Math.min(screenW, screenH) - dp(ctx, 32);
            // 横屏没有标题（也隐藏了），厚度只留胶囊本身，和竖屏一致
            final int barH = height + (screenW > screenH ? 0 : chipBlock);

            // 外层 container 承担窗口尺寸；横屏时把 barW×barH 的内容整体转 -90°（官方横屏就是竖条贴右）
            final FrameLayout container = new FrameLayout(ctx);
            container.addView(root, new FrameLayout.LayoutParams(barW, barH));
            if (landscapeOrientation) {
                // 横屏：整条逆时针转 90° 变成右侧竖条（对齐官方）；标题在竖条里没有对应位置，隐藏
                root.setPivotX(0f);
                root.setPivotY(0f);
                root.setRotation(-90f);
                root.setTranslationY(barW);
                root.getChildAt(0).setVisibility(View.GONE);
            }

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.width = landscapeOrientation ? barH : barW;
            lp.height = landscapeOrientation ? barW : barH;
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = landscapeOrientation ? (screenW - barH - dp(ctx, 200)) : dp(ctx, 16);
            // 和官方对齐：胶囊底边与底部控制区之间留 36dp（实测官方 127px @3.5x）
            lp.y = landscapeOrientation
                    ? (screenH - barW) / 2          // 竖屏样式转 90° 后垂直居中
                    : screenH - marginBottom - height - dp(ctx, 8) - chipBlock;
            try {
                int rot = activity.getDisplay() != null ? activity.getDisplay().getRotation() : -1;
                android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                if (activity.getDisplay() != null) activity.getDisplay().getRealMetrics(dm);
                XLog.i("geom rot=" + rot + " decor=" + decor.getWidth() + "x" + decor.getHeight()
                        + " real=" + dm.widthPixels + "x" + dm.heightPixels
                        + " lp=" + lp.width + "x" + lp.height + " y=" + lp.y);
            } catch (Throwable ignore) {
            }
            lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL;
            lp.token = decor.getWindowToken();
            lp.format = PixelFormat.TRANSLUCENT;
            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            boolean blur = OplusBlur.isSupported(activity.getClassLoader());
            if (blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // ViewRootManager 只有在窗口允许模糊时才给 drawable；这里把窗口模糊半径压到 1，
                // 真正生效的是 setBlurRadius(80dp)，避免整块宿主窗口被糊
                lp.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
                lp.setBlurBehindRadius(1);
            }

            // 点窗口外收起（ACTION_OUTSIDE 派发给窗口根 View，这里必须是 container）
            final long shownAt = System.currentTimeMillis();
            container.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_OUTSIDE) {
                    // 打开面板那一下的残留事件别立刻关掉
                    if (System.currentTimeMillis() - shownAt > 350) {
                        hide();
                    }
                    return true;
                }
                return false;
            });

            // 先抓一帧（此时面板还没上窗，不会把自己拍进去），再上窗
            sWm = wm;
            sParams = lp;
            sRoot = container;
            sVisible = true;
            sDirty = false;

            final boolean liveBlur = blur;
            if (liveBlur || landscapeOrientation) {
                // 横屏不走截帧材质：直接吃 TintOverlay 的 #141414 实心填充（官方的非模糊态）
                showWindow(activity, wm, container, root, pill, lp, liveBlur, tint);
            } else {
                final Material material = new Material(pill, ctx, radius);
                final Rect barRect = new Rect(lp.x, lp.y, lp.x + lp.width, lp.y + lp.height);
                Capture.preview(activity, barRect, bmp -> {
                    if (!sVisible) {
                        return;
                    }
                    if (bmp != null) {
                        material.apply(bmp);
                    }
                    showWindow(activity, wm, container, root, pill, lp, false, tint);
                });
            }

            registerRotation(activity);
            XLog.i("panel shown (window), value=" + current + "s blur=" + blur + " h=" + height + " y=" + lp.y);
            return true;
        } catch (Throwable t) {
            XLog.e("panel show failed", t);
            sVisible = false;
            sRoot = null;
            return false;
        }
    }

    private static void showWindow(final Activity activity, WindowManager wm, final FrameLayout container,
                                   final FrameLayout root, FrameLayout pill, WindowManager.LayoutParams lp,
                                   boolean liveBlur, final TintOverlay tint) {
        try {
            // 官方 EvPanelAnimator：0→1 中心缩放 + 弹簧
            container.setAlpha(0f);
            container.setScaleX(0f);
            container.setScaleY(0f);
            FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 60), Gravity.BOTTOM);
            root.addView(pill, pillLp);
            wm.addView(container, lp);
            animatePanel(container, true, null);

            // 标题跟官方一样：延迟 150ms 淡入 180ms，停留 3s 后淡出（总共约 4s）
            final android.view.View chipView = root.getChildAt(0);
            if (chipView != null) {
                chipView.setAlpha(0f);
                chipView.postDelayed(() -> {
                    chipView.animate().alpha(1f).setDuration(180).withEndAction(() ->
                            chipView.postDelayed(() -> chipView.animate().alpha(0f).setDuration(180).start(), 3000)
                    ).start();
                }, 150);
            }

            if (liveBlur) {
                // ViewRootManager 要等窗口真正 attach 且布局完成，drawable 才不为 null
                container.post(() -> {
                    // 横屏内容被旋转了 90°，模糊要挂在**未旋转的 container** 上，
                    // 否则 RenderNode 在旋转后的坐标系里采样，拿到的是错位画面。
                    final boolean vertical = container.getWidth() < container.getHeight();
                    final android.view.View target = vertical ? container : pill;
                    final float r = vertical
                            ? container.getWidth() / 2f
                            : (pill.getHeight() > 0 ? pill.getHeight() / 2f : dp(activity, 32));
                    android.graphics.drawable.Drawable blur = OplusBlur.create(
                            target, activity.getClassLoader(), dp(activity, 80), r,
                            new float[]{0.14f, 0.14f, 0.14f, 0.80f},
                            new float[]{0.15f, 0.15f, 0.15f, 0.15f});
                    if (blur != null) {
                        target.setBackground(blur);
                        tint.setFillVisible(false);
                        // 模糊之上压一层深色：系统的 blur color 对最终明度影响很小，
                        // 用子 View 叠加才能稳定压到官方的深度
                        android.view.View scrim = new android.view.View(activity);
                        android.graphics.drawable.GradientDrawable sd = new android.graphics.drawable.GradientDrawable();
                        sd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
                        sd.setCornerRadius(vertical ? container.getWidth() / 2f : dp(activity, 32));
                        sd.setColor(0x8A101010);   // 54%：继续往 48%（用户判定过亮那档）靠
                        scrim.setBackground(sd);
                        ((android.view.ViewGroup) target).addView(scrim, 0,
                                new FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT));
                    }
                });
            }
        } catch (Throwable t) {
            XLog.e("add window failed", t);
            sVisible = false;
            sRoot = null;
        }
    }

    /** 材质：模糊帧 + 暖色渐变 */
    private static final class Material {
        private final FrameLayout pill;
        private final Context ctx;
        private final float radius;
        private CouiMaterialDrawable drawable;

        Material(FrameLayout pill, Context ctx, float radius) {
            this.pill = pill;
            this.ctx = ctx;
            this.radius = radius;
        }

        void apply(android.graphics.Bitmap bmp) {
            try {
                drawable = new CouiMaterialDrawable(radius);
                if (bmp != null) {
                    drawable.setBlurBitmap(bmp);
                }
                pill.setBackground(drawable);
            } catch (Throwable t) {
                XLog.w("material apply failed: " + t);
            }
        }
    }

    static void hide() {
        if (!sVisible) {
            return;
        }
        sHiddenAt = System.currentTimeMillis();
        sVisible = false;
        unregisterRotation();
        final View root = sRoot;
        sRoot = null;
        sRuler = null;
        sValueText = null;

        if (sDirty) {
            sDirty = false;
            persist(HookConfig.targetMs());
        }
        if (root != null) {
            animatePanel(root, false, () -> {
                try {
                    if (sWm != null) {
                        sWm.removeView(root);
                    }
                } catch (Throwable ignore) {
                }
            });
        }
        XLog.i("panel hidden, applied=" + HookConfig.targetMs() + "ms");
    }

    /** 纯色圆角填充，用来给模糊压暗 */
    private static android.graphics.drawable.Drawable roundedFill(float radiusPx, int color) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setCornerRadius(radiusPx);
        g.setColor(color);
        return g;
    }

    /** 官方 EvPanelAnimator 的移植：0↔1 中心缩放，透明度跟随，450ms 阻尼弹簧 */
    private static void animatePanel(final View v, final boolean showing, final Runnable endAction) {
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(
                showing ? 0f : 1f, showing ? 1f : 0f);
        a.setDuration(450);
        a.setInterpolator(new SpringInterpolator());
        a.addUpdateListener(an -> {
            float p = Math.max(0f, (Float) an.getAnimatedValue());
            v.setScaleX(p);
            v.setScaleY(p);
            v.setAlpha(Math.min(1f, p));
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (endAction != null) {
                    endAction.run();
                }
            }
        });
        a.start();
    }

    /** 直接照抄 EvPanelAnimator.SpringInterpolator：阻尼比 0.8、固有周期 0.35s */
    private static final class SpringInterpolator implements android.view.animation.Interpolator {
        private static final double DAMPING_RATIO = 0.8;
        private static final double NATURAL_FREQUENCY = 2.0 * Math.PI / 0.35;
        private static final double DECAY = DAMPING_RATIO * NATURAL_FREQUENCY;
        private static final double DAMPED_FREQUENCY =
                NATURAL_FREQUENCY * Math.sqrt(1.0 - DAMPING_RATIO * DAMPING_RATIO);

        @Override
        public float getInterpolation(float fraction) {
            if (fraction <= 0f || fraction >= 1f) {
                return fraction;
            }
            double time = fraction * 450 / 1000.0;
            double phase = DAMPED_FREQUENCY * time;
            return (float) (1.0 - Math.exp(-DECAY * time)
                    * (Math.cos(phase) + DECAY / DAMPED_FREQUENCY * Math.sin(phase)));
        }
    }

    private static void updateValueText(float value) {
        if (sValueText == null) {
            return;
        }
        sValueText.setText(String.format(Locale.US, "%.1f", value));
    }

    private static android.content.ComponentCallbacks sCfg;

    /** 旋转时重建窗口：面板固定为横向样式，但位置要按新的屏高重算 */
    private static void registerRotation(final Activity activity) {
        unregisterRotation();
        sCfg = new android.content.ComponentCallbacks() {
            @Override
            public void onConfigurationChanged(android.content.res.Configuration newConfig) {
                if (!sVisible) {
                    return;
                }
                final Activity a = sActivity;
                hide();
                if (a != null) {
                    a.getWindow().getDecorView().postDelayed(() -> {
                        sHiddenAt = 0;
                        show(a);
                    }, 120);
                }
            }

            @Override
            public void onLowMemory() {
            }
        };
        activity.getApplicationContext().registerComponentCallbacks(sCfg);
    }

    private static void unregisterRotation() {
        if (sCfg != null && sActivity != null) {
            try {
                sActivity.getApplicationContext().unregisterComponentCallbacks(sCfg);
            } catch (Throwable ignore) {
            }
        }
        sCfg = null;
    }

    private static void persist(long ms) {
        Context ctx = sActivity;
        if (ctx == null) {
            return;
        }
        try {
            ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(STATE_MS, (int) ms)
                    .putLong(STATE_REV, HookConfig.configRev())
                    .apply();
            XLog.i("persisted " + ms + "ms (rev=" + HookConfig.configRev() + ")");
        } catch (Throwable t) {
            XLog.e("persist failed", t);
        }
    }

    private static int bottomMargin(Context ctx, ViewGroup decor, int screenH) {
        try {
            int id = ctx.getResources().getIdentifier(
                    "control_panel_button_layout", "id", HookConfig.PKG_CAMERA);
            if (id != 0) {
                View control = decor.findViewById(id);
                if (control != null && control.getHeight() > 0) {
                    int[] loc = new int[2];
                    control.getLocationOnScreen(loc);
                    int[] decorLoc = new int[2];
                    decor.getLocationOnScreen(decorLoc);
                    int margin = screenH - (loc[1] - decorLoc[1]);
                    if (margin > 0 && margin < screenH) {
                        return margin;
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return (int) (screenH * 0.26f);
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    static Activity activityOf(Context ctx) {
        Context c = ctx;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) {
                return (Activity) c;
            }
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private LivePhotoPanel() {
    }
}
