package com.panl.hook.plugin.tuner.wearable;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.panl.hook.plugin.tuner.AppCtx;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Map;

import de.robv.android.xposed.XposedBridge;

/**
 * 设备空间内的国际版手表详情面板。
 *
 * 卡片点击不再直接离开设备空间：在设备空间 Activity 上显示与原生设备详情相同布局语言的
 * 底部面板（20% 遮罩、浅色圆角面板、真实产品图、名称/电量、白色设置入口）。
 * 只有用户点面板里的“手表设置”才打开国际版 OHealth，不伪造原生 ebadge 会话、
 * 不提供虚假的断开/控制操作。
 */
public final class WearableDetailSheet {
    public static final String MODULE_PACKAGE = "com.panl.hook.plugin.tuner";
    private static final String ASSET_WATCH = "watch_render.png";
    private static final String TAG = "[FCT-WatchBridge] ";
    private static final int INK = 0xFF111111;
    private static final int SECONDARY = 0xFF747474;
    private static final int SHEET_BG = 0xFFF0F0F0;
    private static final int CARD_BG = 0xFFFFFFFF;
    private static Dialog sDialog;

    private WearableDetailSheet() {
    }

    /** 由设备空间进程里的桥接钩子调用，所有视图都在当前 MyDevices 前台 Activity 上。 */
    public static boolean show(Context host, String rawName, int battery) {
        try {
            Activity activity = findForegroundActivity();
            if (activity == null) {
                XposedBridge.log(TAG + "in-place sheet: no foreground Activity");
                return false;
            }
            Context module = host.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
            Bitmap watch = loadWatchBitmap(module);
            if (watch == null) {
                XposedBridge.log(TAG + "in-place sheet: watch artwork unavailable");
                return false;
            }
            if (sDialog != null) {
                try { sDialog.dismiss(); } catch (Throwable ignored) {}
                sDialog = null;
            }
            Dialog dialog = new Dialog(activity);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(true);
            String title = displayName(rawName);
            View content = buildContent(activity, activity, module, title, watch, battery, dialog);
            // 透明全屏窗口 + 底部子视图：面板背景一直铺到手势导航栏下方，和原生详情一致。
            FrameLayout root = new FrameLayout(activity);
            root.setBackgroundColor(Color.TRANSPARENT);
            root.setOnClickListener(v -> dialog.dismiss());
            // Dialog 的内容坐标从状态栏下方开始；补上状态栏高度，使面板可见上沿落在
            // 与原生详情相同的屏幕 y（本机 674px），而不是被状态栏整体推低。
            int sheetHeight = Math.round(599.3f * activity.getResources().getDisplayMetrics().density)
                    + statusBarHeight(activity);
            root.addView(content, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sheetHeight, Gravity.BOTTOM));
            dialog.setContentView(root, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            dialog.setOnDismissListener(d -> { if (sDialog == d) sDialog = null; });
            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
                window.setDimAmount(0.20f);
                window.setGravity(Gravity.BOTTOM);
                if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false);
                window.setStatusBarColor(Color.TRANSPARENT);
                window.setNavigationBarColor(Color.TRANSPARENT);
            }
            dialog.show();
            sDialog = dialog;
            if (window != null) {
                android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.width = metrics.widthPixels;
                lp.height = metrics.heightPixels;
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.x = 0;
                lp.y = 0;
                lp.dimAmount = 0.20f;
                window.setAttributes(lp);
                window.setLayout(metrics.widthPixels, metrics.heightPixels);
            }
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "in-place sheet failed: " + t);
            return false;
        }
    }

    /**
     * DeviceIconConverter.q 从提供者 APK 提取整数资源图标并写到缓存文件；桥接卡片用专用
     * 标记 ID，由此把模块携带的 OHealth 真实手表外观图交给设备空间自己的图标缓存流程。
     */
    public static boolean writeWatchArt(Context host, File destination) {
        File tmp = new File(destination.getParentFile(), destination.getName() + ".fct.tmp");
        try {
            File parent = destination.getParentFile();
            if (parent != null) parent.mkdirs();
            Context module = host.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
            try (InputStream in = module.getAssets().open(ASSET_WATCH);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.getFD().sync();
            }
            if (destination.exists()) destination.delete();
            if (!tmp.renameTo(destination)) {
                try (InputStream in = module.getAssets().open(ASSET_WATCH);
                     FileOutputStream out = new FileOutputStream(destination)) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                tmp.delete();
            }
            XposedBridge.log(TAG + "watch art cached bytes=" + destination.length());
            return destination.isFile() && destination.length() > 0;
        } catch (Throwable t) {
            tmp.delete();
            XposedBridge.log(TAG + "watch art cache failed: " + t);
            return false;
        }
    }

    private static Bitmap loadWatchBitmap(Context module) {
        try (InputStream in = module.getAssets().open(ASSET_WATCH)) {
            return BitmapFactory.decodeStream(in);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "load watch art failed: " + t);
            return null;
        }
    }

    private static String displayName(String raw) {
        String n = raw == null ? "" : raw.trim();
        String lower = n.toLowerCase();
        if (lower.startsWith("oneplus watch 3")) return "OnePlus Watch 3";
        if (lower.startsWith("oneplus watch 2r")) return "OnePlus Watch 2R";
        if (lower.startsWith("oneplus watch 2")) return "OnePlus Watch 2";
        // 去掉蓝牙广播常见的四位尾部标识（如 01R0），保留真实型号名称。
        return n.replaceFirst("\\s+[0-9A-Za-z]{4}$", "");
    }

    private static Activity findForegroundActivity() {
        try {
            if (Looper.myLooper() != Looper.getMainLooper()) return null;
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            Field activities = at.getDeclaredField("mActivities");
            activities.setAccessible(true);
            Object value = activities.get(thread);
            if (!(value instanceof Map)) return null;
            Activity fallback = null;
            for (Object record : ((Map<?, ?>) value).values()) {
                if (record == null) continue;
                Field af = record.getClass().getDeclaredField("activity");
                af.setAccessible(true);
                Object a = af.get(record);
                if (!(a instanceof Activity)) continue;
                Activity activity = (Activity) a;
                if (activity.isFinishing() || activity.isDestroyed()) continue;
                if (activity.getWindow() == null || !activity.getWindow().getDecorView().isShown()) continue;
                if (activity.hasWindowFocus()) return activity;
                if (fallback == null) fallback = activity;
            }
            return fallback;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "find foreground Activity failed: " + t);
            return null;
        }
    }

    private static View buildContent(Activity activity, Context ctx, Context module, String title,
                                     Bitmap watch, int battery, Dialog dialog) {
        final float d = ctx.getResources().getDisplayMetrics().density;
        // 原生设备详情使用 OPPO Sans 4.0；模块已携带其可变字体，按原生字重实例化。
        Typeface regular = oppoSans(module, 400);
        Typeface semibold = oppoSans(module, 600);
        Typeface bold = oppoSans(module, 700);
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setGravity(Gravity.TOP);
        sheet.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(SHEET_BG);
        float radius = dp(d, 27);
        bg.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        sheet.setBackground(bg);
        sheet.setClipToOutline(true);
        sheet.setPadding(dp(d, 16), dp(d, 16), dp(d, 16), dp(d, 83));
        // 与同机原生底部详情同高：底边固定在屏幕底部，面板上沿落在约 193dp。
        sheet.setMinimumHeight(dp(d, 599.3f));

        // 顶部：原生同款左侧“关闭”药丸与右侧圆形更多按钮。
        FrameLayout header = new FrameLayout(ctx);
        sheet.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 40)));
        TextView close = new TextView(ctx);
        close.setText("关闭");
        close.setTextColor(INK);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        close.setTypeface(bold);
        close.setGravity(Gravity.CENTER);
        close.setIncludeFontPadding(false);
        close.setBackground(rippleButton(d, 24, 0xFFFAFAFA));
        close.setContentDescription("关闭");
        close.setOnClickListener(v -> dialog.dismiss());
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(dp(d, 60), dp(d, 40));
        closeLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        header.addView(close, closeLp);

        FrameLayout moreWrap = new FrameLayout(ctx);
        moreWrap.setBackground(ovalButton(d, 0xFFFAFAFA));
        moreWrap.setClickable(true);
        moreWrap.setFocusable(true);
        moreWrap.setContentDescription("在 OHealth 中打开");
        DotsView dots = new DotsView(ctx);
        dots.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        moreWrap.addView(dots, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        moreWrap.setOnClickListener(v -> openOHealth(activity, dialog));
        FrameLayout.LayoutParams moreLp = new FrameLayout.LayoutParams(dp(d, 40), dp(d, 40));
        moreLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        header.addView(moreWrap, moreLp);

        // 设备名称：大号粗体，与原生耳机详情一致。
        TextView name = new TextView(ctx);
        name.setText(title);
        name.setTextColor(INK);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        name.setTypeface(bold);
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.setIncludeFontPadding(false);
        name.setMaxLines(1);
        name.setMaxWidth(dp(d, 331f));
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 37.45f));
        nameLp.topMargin = dp(d, 22);
        sheet.addView(name, nameLp);

        // 电量与连接状态：真实系统蓝牙读数。
        LinearLayout info = new LinearLayout(ctx);
        info.setOrientation(LinearLayout.HORIZONTAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        if (battery >= 0 && battery <= 100) {
            View nativeBattery = nativeSystemBattery(ctx, battery);
            if (nativeBattery != null) {
                nativeBattery.setContentDescription("手表电量 " + battery + "%");
                info.addView(nativeBattery, new LinearLayout.LayoutParams(dp(d, 23), dp(d, 12)));
            }
            TextView level = new TextView(ctx);
            // 系统设备详情同样只显示数值，不追加百分号。
            level.setText(String.valueOf(battery));
            level.setTextColor(INK);
            level.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            level.setTypeface(bold);
            level.setIncludeFontPadding(false);
            LinearLayout.LayoutParams levelLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 18.5f));
            levelLp.leftMargin = dp(d, 3);
            info.addView(level, levelLp);
            View divider = new View(ctx);
            divider.setBackgroundColor(0xFFB7B7B7);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(d, 1.2f), dp(d, 17));
            dlp.leftMargin = dp(d, 13);
            dlp.rightMargin = dp(d, 12);
            info.addView(divider, dlp);
        }
        View dot = new View(ctx);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(0xFF19C15B);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(d, 9), dp(d, 9));
        dotLp.rightMargin = dp(d, 7);
        info.addView(dot, dotLp);
        TextView status = new TextView(ctx);
        status.setText("已连接");
        status.setTextColor(INK);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setTypeface(bold);
        status.setIncludeFontPadding(false);
        status.setGravity(Gravity.CENTER_VERTICAL);
        info.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 18.5f)));
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 18.5f));
        infoLp.topMargin = dp(d, 1.7f);
        infoLp.leftMargin = dp(d, 2);
        sheet.addView(info, infoLp);

        // 真实手表外观图：取自本机 OHealth 设备页的 OnePlus Watch 3 渲染，透明底。
        ImageView art = new ImageView(ctx);
        art.setImageBitmap(watch);
        art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        art.setContentDescription(title + " 产品图");
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 225));
        artLp.topMargin = dp(d, 1);
        sheet.addView(art, artLp);

        // 下方白色设置入口：卡片自身只展开面板，用户主动点这里才进入 OHealth。
        TextView group = new TextView(ctx);
        group.setText("通用设置");
        group.setTextColor(0xFF6B6B6B);
        group.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        group.setTypeface(bold);
        group.setIncludeFontPadding(false);
        group.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 16.3f));
        groupLp.topMargin = dp(d, 12);
        groupLp.leftMargin = dp(d, 16);
        sheet.addView(group, groupLp);

        LinearLayout action = new LinearLayout(ctx);
        action.setOrientation(LinearLayout.HORIZONTAL);
        action.setGravity(Gravity.CENTER_VERTICAL);
        action.setBackground(insetRippleCard(d, 20, CARD_BG, 16));
        // setBackground 会把内缩背景的 16dp padding 写回 View；随后覆盖为原生文字内边距。
        action.setPadding(dp(d, 32), 0, dp(d, 20), 0);
        action.setClickable(true);
        action.setFocusable(true);
        action.setContentDescription("手表设置，管理表盘、通知与健康数据，在 OHealth 中打开");
        action.setOnClickListener(v -> openOHealth(activity, dialog));
        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        TextView actionTitle = new TextView(ctx);
        actionTitle.setText("手表设置");
        actionTitle.setTextColor(INK);
        actionTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        actionTitle.setTypeface(bold);
        actionTitle.setIncludeFontPadding(false);
        actionTitle.setGravity(Gravity.CENTER_VERTICAL);
        texts.addView(actionTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 21.7f)));
        TextView actionSub = new TextView(ctx);
        actionSub.setText("管理表盘、通知与健康数据");
        actionSub.setTextColor(SECONDARY);
        actionSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.6f);
        actionSub.setTypeface(semibold);
        actionSub.setIncludeFontPadding(false);
        actionSub.setGravity(Gravity.CENTER_VERTICAL);
        texts.addView(actionSub, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 17.7f)));
        action.addView(texts, new LinearLayout.LayoutParams(0, dp(d, 39.45f), 1f));
        ChevronView chevron = new ChevronView(ctx);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        action.addView(chevron, new LinearLayout.LayoutParams(dp(d, 22), dp(d, 32)));
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionLp.topMargin = dp(d, 8);
        actionLp.height = dp(d, 63.45f);
        // 原生整行点击区从屏幕左缘到右缘；抵消面板统一的 16dp 横向内容留白。
        actionLp.leftMargin = -dp(d, 16);
        actionLp.rightMargin = -dp(d, 16);
        sheet.addView(action, actionLp);

        TextView footnote = new TextView(ctx);
        footnote.setText("手表连接与健康数据由 OHealth 管理");
        footnote.setTextColor(0xFF808080);
        footnote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        footnote.setTypeface(regular);
        footnote.setIncludeFontPadding(false);
        footnote.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.topMargin = dp(d, 30);
        sheet.addView(footnote, footLp);
        // 显式底部留白撑起面板总高，使上沿固定在同机原生详情的 y=674px。
        View bottomSpace = new View(ctx);
        bottomSpace.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sheet.addView(bottomSpace, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 41)));
        return sheet;
    }

    private static int statusBarHeight(Context context) {
        try {
            int id = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
            return id > 0 ? context.getResources().getDimensionPixelSize(id) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void openOHealth(Activity activity, Dialog dialog) {
        try {
            Intent open = DeviceSpaceWatchBridge.oHealthDeviceIntent();
            activity.startActivity(open);
            dialog.dismiss();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "open OHealth from sheet failed: " + t);
        }
    }

    /**
     * 直接复用同机系统设备详情（com.oplus.melody）的原生电池素材，不在模块内绘制电池形状：
     * 原生 horizontal ProgressBar 使用 melody_ui_pop_battery_progressbar_progress_drawable
     * 作为黑色填充进度层、melody_ui_battery_style_default_frame（23×12dp 矢量）作为描边，
     * 由框架按真实百分比裁切。与系统同样的 OPPO Sans 文本一起只显示数值，不额外加 %。
     */
    private static View nativeSystemBattery(Context host, int battery) {
        try {
            Context melody = host.createPackageContext("com.oplus.melody", Context.CONTEXT_IGNORE_SECURITY);
            Resources res = melody.getResources();
            int progressId = res.getIdentifier("melody_ui_pop_battery_progressbar_progress_drawable",
                    "drawable", "com.oplus.melody");
            int frameId = res.getIdentifier("melody_ui_battery_style_default_frame",
                    "drawable", "com.oplus.melody");
            if (progressId == 0 || frameId == 0) {
                XposedBridge.log(TAG + "native battery resources missing: progress=" + progressId
                        + " frame=" + frameId);
                return null;
            }
            Drawable fill = res.getDrawable(progressId, melody.getTheme());
            Drawable frame = res.getDrawable(frameId, melody.getTheme());
            ProgressBar bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
            bar.setProgressDrawable(fill);
            bar.setForeground(frame);
            bar.setMax(100);
            bar.setProgress(Math.max(0, Math.min(100, battery)));
            bar.setProgressTintList(ColorStateList.valueOf(INK));
            bar.setForegroundTintList(ColorStateList.valueOf(INK));
            bar.setIndeterminate(false);
            return bar;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "native battery resources unavailable: " + t);
            return null;
        }
    }

    private static Typeface oppoSans(Context module, int weight) {
        try {
            Typeface.Builder builder = new Typeface.Builder(
                    module.getAssets(), "fonts/oppo_sans_4_0_vf.ttf");
            builder.setWeight(weight);
            // 可变字体必须显式指定 wght 轴；仅 setWeight 在本机只返回默认 Regular 字形。
            builder.setFontVariationSettings("'wght' " + weight);
            builder.setItalic(false);
            return builder.build();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "OPPO Sans weight " + weight + " failed: " + t);
            return Typeface.create("sans-serif",
                    weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private static Drawable rippleButton(float d, float radiusDp, int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(color);
        float r = dp(d, radiusDp);
        bg.setCornerRadius(r);
        return new RippleDrawable(ColorStateList.valueOf(0x24111111), bg, null);
    }

    /** 原生尺寸的整行可点击卡片：点击区铺满屏幕宽，白色胶囊背景左右各内缩 16dp。 */
    private static Drawable insetRippleCard(float d, float radiusDp, int color, float insetDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(color);
        bg.setCornerRadius(dp(d, radiusDp));
        InsetDrawable inset = new InsetDrawable(bg, dp(d, insetDp), 0, dp(d, insetDp), 0);
        return new RippleDrawable(ColorStateList.valueOf(0x24111111), inset, null);
    }

    private static Drawable ovalButton(float d, int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        return new RippleDrawable(ColorStateList.valueOf(0x24111111), bg, null);
    }

    private static int dp(float density, float value) {
        return Math.round(value * density);
    }

    private static final class DotsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DotsView(Context context) {
            super(context);
            paint.setColor(INK);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float radius = dp(d, 1.75f);
            float gap = dp(d, 7.1f);
            canvas.drawCircle(cx, cy - gap, radius, paint);
            canvas.drawCircle(cx, cy, radius, paint);
            canvas.drawCircle(cx, cy + gap, radius, paint);
        }
    }

    private static final class ChevronView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ChevronView(Context context) {
            super(context);
            paint.setColor(0xFF9B9B9B);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.7f * context.getResources().getDisplayMetrics().density);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(w * 0.34f, h * 0.22f);
            p.lineTo(w * 0.67f, h * 0.50f);
            p.lineTo(w * 0.34f, h * 0.78f);
            canvas.drawPath(p, paint);
        }
    }
}
