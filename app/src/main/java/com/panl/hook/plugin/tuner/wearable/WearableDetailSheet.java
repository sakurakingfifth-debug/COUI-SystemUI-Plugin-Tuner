package com.panl.hook.plugin.tuner.wearable;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.panl.hook.plugin.tuner.AppCtx;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.List;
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
    private static final int CARD_BG = 0xFFFFFFFF;
    private static Dialog sDialog;
    private static ClassLoader sAppLoader;

    private WearableDetailSheet() {
    }

    /** 记录设备空间自己的 ClassLoader，供反射实例化其内置的原生 COUI BottomSheetDialog。 */
    public static void attachClassLoader(ClassLoader appLoader) {
        sAppLoader = appLoader;
    }

    /** 由设备空间进程里的桥接钩子调用，所有视图都在当前 MyDevices 前台 Activity 上。 */
    public static boolean show(Context host, String rawName, int battery) {
        return show(host, rawName, battery, null);
    }

    /** onDismissed 仅用于控制中心的透明宿主：原生退出动画结束后关闭该宿主，不留下空窗口。 */
    public static boolean show(Context host, String rawName, int battery, Runnable onDismissed) {
        try {
            // 控制中心透明宿主在配置变化后就地重建面板，必须继续使用原宿主 Activity；
            // 其他入口传入的是 Application/设备空间 Context，仍按前台 Activity 查找。
            Activity activity = host instanceof Activity ? (Activity) host : findForegroundActivity();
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
                WatchFaceCardBridge.setListener(null);
                try { sDialog.dismiss(); } catch (Throwable ignored) {}
                sDialog = null;
            }
            // 直接实例化设备空间进程内置的 OPPO COUI 原生底部面板。它的呼出/退出、
            // 遮罩淡变、位移动画与弹性回弹由 com.coui.appcompat.panel.COUIBottomSheetDialog
            // 自己完成，模块不绘制任何过渡帧，也不自定义窗口动画。
            Dialog dialog = createNativeCouiDialog(activity);
            if (dialog == null) {
                XposedBridge.log(TAG + "in-place sheet: native COUI dialog unavailable");
                return false;
            }
            dialog.setCanceledOnTouchOutside(true);
            dialog.setCancelable(true);
            String title = displayName(rawName);
            View content = buildContent(activity, activity, module, title, watch, battery, dialog);
            dialog.setContentView(content);
            // 与原生 COUIBottomSheetDialogFragment 相同的初始化：按 dialog fragment 的
            // 全宽贴底形态显示，并使用系统面板背景/遮罩与弹簧动效；仅作为点击呼出的面板。
            invokeOptional(dialog, "setShowInDialogFragment", true);
            invokeOptional(dialog, "setCouiPanelEdgeToEdgeEnable", true);
            invokeOptional(dialog, "setBackgroundBlur", true);
            invokeOptional(dialog, "setDraggable", false);
            invokeOptional(dialog, "setCanPullUp", false);
            dialog.setOnDismissListener(d -> {
                if (sDialog == d) {
                    sDialog = null;
                    WatchFaceCardBridge.setListener(null);
                }
                if (onDismissed != null) {
                    try { onDismissed.run(); } catch (Throwable t) {
                        XposedBridge.log(TAG + "sheet onDismiss failed: " + t);
                    }
                }
            });
            dialog.show();
            sDialog = dialog;
            return true;
        } catch (Throwable t) {
            WatchFaceCardBridge.setListener(null);
            XposedBridge.log(TAG + "in-place sheet failed: " + t);
            return false;
        }
    }

    /**
     * 原生宿主自行处理旋转（configChanges 包含 orientation/screenSize），不会重建 Activity。
     * 横竖屏的卡片结构不同，因此静默移除按旧方向构建的对话框，再用同一宿主与最新的
     * Configuration 重建；旧对话框已经消费过一次性的宿主结束回调，替换时不能触发它。
     */
    public static boolean rebuildForConfiguration(Context host, String rawName, int battery,
                                                  Runnable onDismissed) {
        Dialog old = sDialog;
        if (old != null) {
            sDialog = null;
            WatchFaceCardBridge.setListener(null);
            try {
                old.setOnDismissListener(null);
                old.dismiss();
            } catch (Throwable t) {
                XposedBridge.log(TAG + "replace sheet dialog failed: " + t);
            }
        }
        return show(host, rawName, battery, onDismissed);
    }

    private static Dialog createNativeCouiDialog(Activity activity) {
        try {
            ClassLoader loader = sAppLoader != null ? sAppLoader : activity.getClassLoader();
            Class<?> cls = Class.forName("com.coui.appcompat.panel.COUIBottomSheetDialog", false, loader);
            Resources res = activity.getResources();
            int style = res.getIdentifier("DefaultBottomSheetDialog", "style", activity.getPackageName());
            java.lang.reflect.Constructor<?> ctor = cls.getConstructor(
                    Context.class, int.class, float.class, float.class);
            // 与原生 COUIBottomSheetDialogFragment.onCreateDialog 完全相同的构造参数。
            Object instance = ctor.newInstance(activity, style, Float.MIN_VALUE, Float.MIN_VALUE);
            return instance instanceof Dialog ? (Dialog) instance : null;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "native COUI dialog creation failed: " + t);
            return null;
        }
    }

    private static void invokeOptional(Dialog dialog, String name, Object... args) {
        try {
            for (java.lang.reflect.Method method : dialog.getClass().getMethods()) {
                if (!method.getName().equals(name) || method.getParameterTypes().length != args.length) continue;
                method.invoke(dialog, args);
                return;
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "native COUI dialog " + name + " unavailable: " + t);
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
        Typeface semibold = oppoSans(module, 600);
        Typeface bold = oppoSans(module, 700);
        Configuration config = ctx.getResources().getConfiguration();
        if (config.orientation == Configuration.ORIENTATION_LANDSCAPE
                || config.screenWidthDp > config.screenHeightDp) {
            return buildLandscapeContent(activity, ctx, title, watch, battery, dialog, bold, semibold);
        }
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setGravity(Gravity.TOP);
        sheet.setClickable(true);
        // 背景、圆角与顶部拖拽区全部由外层原生 COUIBottomSheetDialog 绘制。
        // 这里不能再画第二层圆角底色，否则原生面板上沿会露出一圈灰色“双层背景”。
        // 底部只留手势导航条安全距离，不再保留旧版脚注和一大片空白。
        sheet.setPadding(dp(d, 16), dp(d, 16), dp(d, 16), dp(d, 24));
        // 与同机原生底部详情同高；COUI 原生 BottomSheet 按内容高度从底部弹入。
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
            // 与图标、分隔线和“已连接”共用同一视觉中线；缺省顶部对齐会让数字上浮约6px。
            level.setGravity(Gravity.CENTER_VERTICAL);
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
        // 真实工作模式：由 OHealth 设备页的原厂状态实时同步，全智能/长续航使用不同语义色。
        WatchModeBadge modeBadge = new WatchModeBadge(ctx, d, bold);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 24));
        modeLp.leftMargin = dp(d, 10);
        info.addView(modeBadge.view, modeLp);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 24));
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
        // watch_render.png 自带透明边距：225dp 高的视口内，表带顶部约缩进3.1dp、
        // 底部约缩进3.9dp。上边距17dp + 透明3.1dp ≈ 可见留白20dp。
        artLp.topMargin = dp(d, 17);
        sheet.addView(art, artLp);

        // “我的表盘”：直接复用 OHealth 已同步的真实预览图，点击即通过其原厂 BLE 通道切换。
        WatchFacesPanel faces = new WatchFacesPanel(activity, ctx, dialog, d, bold, semibold, art, watch, modeBadge, false);
        LinearLayout.LayoutParams facesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 白色表盘卡片距主图视口16dp，扣除表带底部约3.9dp透明边距，可见留白约19.9dp，
        // 与上方可见留白20.1dp对齐；不再让表带顶部贴着状态胶囊、底部贴着手表盘卡片。
        facesLp.topMargin = dp(d, 16);
        sheet.addView(faces.root, facesLp);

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

        return sheet;
    }

    /**
     * 横屏的原生 COUI 对话框是居中的宽卡片（本机实测可用约539×281dp），竖屏那套
     * 纵向堆叠需要约624dp高，会被原生容器截断。横屏改为紧凑四层：
     * ① 关闭 + 大标题 + 更多同一行；② 电量/连接/模式状态行；
     * ③ 左手表主图 + 右“我的表盘”白色卡片；④ 底部整行“手表设置”。
     * 总高约271dp，所有功能仍在首屏，不滚动、不截断。
     */
    private static View buildLandscapeContent(Activity activity, Context ctx, String title,
                                              Bitmap watch, int battery, Dialog dialog,
                                              Typeface bold, Typeface semibold) {
        final float d = ctx.getResources().getDisplayMetrics().density;
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setGravity(Gravity.TOP);
        sheet.setClickable(true);
        // 横屏可用宽度约539dp：左右各26dp留白，比竖屏内容边距宽10dp，呼吸感更足。
        sheet.setPadding(dp(d, 26), dp(d, 9), dp(d, 26), dp(d, 11));

        // 第一行：关闭药丸、设备名、更多按钮共用一条横线。
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView close = new TextView(ctx);
        close.setText("关闭");
        close.setTextColor(INK);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        close.setTypeface(bold);
        close.setGravity(Gravity.CENTER);
        close.setIncludeFontPadding(false);
        close.setBackground(rippleButton(d, 17, 0xFFFAFAFA));
        close.setContentDescription("关闭");
        close.setOnClickListener(v -> dialog.dismiss());
        header.addView(close, new LinearLayout.LayoutParams(dp(d, 58), dp(d, 34)));

        TextView name = new TextView(ctx);
        name.setText(title);
        name.setTextColor(INK);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25);
        name.setTypeface(bold);
        name.setIncludeFontPadding(false);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        nameLp.leftMargin = dp(d, 12);
        nameLp.rightMargin = dp(d, 6);
        header.addView(name, nameLp);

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
        header.addView(moreWrap, new LinearLayout.LayoutParams(dp(d, 34), dp(d, 34)));
        sheet.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 34)));

        // 第二行：真实电量、连接状态、原厂工作模式；保持竖屏时的相同视觉中线。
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
            level.setText(String.valueOf(battery));
            level.setTextColor(INK);
            level.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            level.setTypeface(bold);
            level.setIncludeFontPadding(false);
            level.setGravity(Gravity.CENTER_VERTICAL);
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
        WatchModeBadge modeBadge = new WatchModeBadge(ctx, d, bold);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 24));
        modeLp.leftMargin = dp(d, 10);
        info.addView(modeBadge.view, modeLp);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 24));
        infoLp.topMargin = dp(d, 3);
        infoLp.leftMargin = dp(d, 2);
        sheet.addView(info, infoLp);

        // 第三行：左侧真实产品大图，右侧可横滑的真实表盘选择卡片。
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);
        ImageView art = new ImageView(ctx);
        art.setImageBitmap(watch);
        art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        art.setContentDescription(title + " 产品图");
        // 展示高度132dp时图本身受高度限制约110dp宽；容器收窄到130dp，把宽度让给右侧表盘卡片。
        body.addView(art, new LinearLayout.LayoutParams(dp(d, 130), dp(d, 132)));

        WatchFacesPanel faces = new WatchFacesPanel(activity, ctx, dialog, d, bold, semibold,
                art, watch, modeBadge, true);
        LinearLayout.LayoutParams facesLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        facesLp.leftMargin = dp(d, 10);
        body.addView(faces.root, facesLp);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 132));
        bodyLp.topMargin = dp(d, 6);
        sheet.addView(body, bodyLp);

        // 第四行：设置入口。横屏不再占用一整条“通用设置”标题，卡片本身已足够明确。
        LinearLayout action = new LinearLayout(ctx);
        action.setOrientation(LinearLayout.HORIZONTAL);
        action.setGravity(Gravity.CENTER_VERTICAL);
        action.setBackground(insetRippleCard(d, 20, CARD_BG, 16));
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
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 20.7f)));
        TextView actionSub = new TextView(ctx);
        actionSub.setText("管理表盘、通知与健康数据");
        actionSub.setTextColor(SECONDARY);
        actionSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f);
        actionSub.setTypeface(semibold);
        actionSub.setIncludeFontPadding(false);
        actionSub.setGravity(Gravity.CENTER_VERTICAL);
        texts.addView(actionSub, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 17.2f)));
        action.addView(texts, new LinearLayout.LayoutParams(0, dp(d, 37.9f), 1f));
        ChevronView chevron = new ChevronView(ctx);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        action.addView(chevron, new LinearLayout.LayoutParams(dp(d, 22), dp(d, 30)));
        LinearLayout.LayoutParams actionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 46));
        actionLp.topMargin = dp(d, 6);
        actionLp.leftMargin = -dp(d, 16);
        actionLp.rightMargin = -dp(d, 16);
        sheet.addView(action, actionLp);
        return sheet;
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

    private static boolean isNightMode(Context context) {
        return (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static final class WatchModeBadge {
        private final float d;
        private final TextView view;

        WatchModeBadge(Context ctx, float density, Typeface bold) {
            this.d = density;
            view = new TextView(ctx);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            view.setTypeface(bold);
            view.setIncludeFontPadding(false);
            view.setSingleLine(true);
            view.setGravity(Gravity.CENTER);
            view.setPadding(dp(d, 9), 0, dp(d, 9), 0);
            view.setVisibility(View.GONE);
        }

        void render() {
            String mode = WatchFaceCardBridge.workMode();
            if (mode == null || mode.isEmpty()) {
                view.setVisibility(View.GONE);
                return;
            }
            int bg;
            int fg;
            if (mode.contains("长续航")) {
                bg = 0xFFFFEED2;
                fg = 0xFF925100;
            } else if (mode.contains("轻智能")) {
                bg = 0xFFE9F0FF;
                fg = 0xFF2559A8;
            } else {
                bg = 0xFFE1F6E9;
                fg = 0xFF0B7740;
            }
            GradientDrawable pill = new GradientDrawable();
            pill.setShape(GradientDrawable.RECTANGLE);
            pill.setColor(bg);
            pill.setCornerRadius(dp(d, 12));
            view.setBackground(pill);
            view.setTextColor(fg);
            view.setText(mode);
            view.setContentDescription("手表工作模式：" + mode);
            view.setVisibility(View.VISIBLE);
        }
    }

    private static final class WatchFacesPanel {
        private final Context ctx;
        private final Activity activity;
        private final Dialog dialog;
        private final float d;
        private final ImageView art;
        private final Bitmap baseWatch;
        private final WatchModeBadge modeBadge;
        private final boolean compact;
        private final int itemDp;
        private Bitmap composedFrom;
        private final LinearLayout root;
        private final LinearLayout row;
        private final HorizontalScrollView scroller;
        private final TextView placeholder;
        private final TextView link;

        WatchFacesPanel(Activity activity, Context ctx, Dialog dialog, float d,
                        Typeface bold, Typeface semibold, ImageView heroView, Bitmap watchRender,
                        WatchModeBadge badge, boolean compact) {
            this.activity = activity;
            this.ctx = ctx;
            this.dialog = dialog;
            this.d = d;
            this.art = heroView;
            this.baseWatch = watchRender;
            this.modeBadge = badge;
            this.compact = compact;
            this.itemDp = compact ? 58 : 66;
            int headerDp = compact ? 24 : 27;
            int paddingH = compact ? 12 : 14;
            int paddingTop = compact ? 8 : 10;
            int paddingBottom = compact ? 8 : 12;
            root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable card = new GradientDrawable();
            card.setShape(GradientDrawable.RECTANGLE);
            card.setColor(CARD_BG);
            card.setCornerRadius(dp(d, compact ? 18 : 20));
            root.setBackground(card);
            root.setPadding(dp(d, paddingH), dp(d, paddingTop), dp(d, paddingH), dp(d, paddingBottom));

            LinearLayout header = new LinearLayout(ctx);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = new TextView(ctx);
            title.setText("我的表盘");
            title.setTextColor(INK);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 15 : 16);
            title.setTypeface(bold);
            title.setIncludeFontPadding(false);
            title.setGravity(Gravity.CENTER_VERTICAL);
            header.addView(title, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, headerDp)));
            View spacer = new View(ctx);
            header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            link = new TextView(ctx);
            link.setText("表盘中心 ›");
            // 链接使用自管深色前景，避免自动深色化把原来的中灰压成暗底低对比灰。
            link.setForceDarkAllowed(false);
            link.setTextColor(0xFF666666);
            link.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 12.5f : 13);
            link.setTypeface(semibold);
            link.setIncludeFontPadding(false);
            link.setGravity(Gravity.CENTER_VERTICAL);
            link.setPadding(dp(d, 8), 0, 0, 0);
            link.setClickable(true);
            link.setFocusable(true);
            header.addView(link, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, headerDp)));
            root.addView(header, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(d, headerDp)));

            scroller = new HorizontalScrollView(ctx);
            scroller.setHorizontalScrollBarEnabled(false);
            scroller.setVerticalScrollBarEnabled(false);
            scroller.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            scroller.setClipToPadding(false);
            row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            scroller.addView(row, new HorizontalScrollView.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams scrollerLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(d, itemDp));
            scrollerLp.topMargin = dp(d, compact ? 4 : 8);
            root.addView(scroller, scrollerLp);

            placeholder = new TextView(ctx);
            placeholder.setTextColor(SECONDARY);
            placeholder.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 12.3f : 12.8f);
            placeholder.setTypeface(semibold);
            placeholder.setIncludeFontPadding(false);
            placeholder.setGravity(Gravity.CENTER_VERTICAL);
            placeholder.setSingleLine(true);
            placeholder.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams phLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(d, itemDp));
            phLp.topMargin = dp(d, compact ? 4 : 8);
            root.addView(placeholder, phLp);

            link.setOnClickListener(v -> {
                if (WatchFaceCardBridge.pendingId() != null) return;
                if (!WatchFaceCardBridge.items().isEmpty()
                        && !WatchFaceCardBridge.isUsingCachedData()) {
                    WatchFaceCardBridge.openCenter(ctx);
                    dialog.dismiss();
                } else {
                    openOHealth(activity, dialog);
                }
            });

            WatchFaceCardBridge.setListener(this::render);
            render();
            WatchFaceCardBridge.requestRefresh(ctx);
            // 卡片保持打开时轻量询问 OHealth 当前模式；模式变化由原厂设备页更新事件推送，
            // 这里同时提供轮询兜底，关闭面板后自动停止，不再发送任何请求。
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    if (dialog.isShowing()) {
                        WatchFaceCardBridge.requestModeRefresh(ctx);
                        new Handler(Looper.getMainLooper()).postDelayed(this, 1800L);
                    }
                }
            }, 1100L);
        }

        void render() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                root.post(this::render);
                return;
            }
            updateHero();
            modeBadge.render();
            List<WatchFaceCardBridge.Item> items = WatchFaceCardBridge.items();
            boolean loading = WatchFaceCardBridge.isLoading();
            String pending = WatchFaceCardBridge.pendingId();
            boolean cached = WatchFaceCardBridge.isUsingCachedData();
            boolean night = isNightMode(ctx);
            int linkColor = night ? 0xFFE8E8E8 : 0xFF666666;
            int mutedLinkColor = night ? 0xFFBDBDBD : 0xFF999999;

            if (pending != null) {
                link.setText("正在切换…");
                link.setTextColor(mutedLinkColor);
                link.setClickable(false);
            } else if (items.isEmpty() && loading) {
                link.setText("读取中…");
                link.setTextColor(mutedLinkColor);
                link.setClickable(false);
            } else if (!items.isEmpty()) {
                link.setText(cached ? "打开 OHealth ›" : "表盘中心 ›");
                link.setTextColor(linkColor);
                link.setClickable(true);
            } else {
                link.setText("打开 OHealth ›");
                link.setTextColor(linkColor);
                link.setClickable(true);
            }

            if (items.isEmpty()) {
                scroller.setVisibility(View.GONE);
                placeholder.setVisibility(View.VISIBLE);
                if (loading) {
                    placeholder.setText("正在读取我的表盘…");
                } else {
                    String error = WatchFaceCardBridge.lastError();
                    if (error == null || error.isEmpty()) {
                        error = WatchFaceCardBridge.loadedOnce() ? "暂无可用表盘" : "表盘列表暂不可用";
                    }
                    placeholder.setText(error);
                }
                return;
            }

            scroller.setVisibility(View.VISIBLE);
            placeholder.setVisibility(View.GONE);
            row.removeAllViews();
            for (int i = 0; i < items.size(); i++) {
                final WatchFaceCardBridge.Item item = items.get(i);
                boolean selected = item.current;
                boolean switchingThis = pending != null && pending.equals(item.id);
                FrameLayout tile = new FrameLayout(ctx);
                // 表盘缩略图直径比选中环内径小4dp（两侧各留2dp空白），形成同心圆层次。
                // 不用父容器 padding，否则后加的上层绿圈也会被内缩；改为只给表盘 ImageView 留边距。
                int inset = dp(d, 4);
                ImageView face = new ImageView(ctx);
                face.setImageBitmap(item.thumbnail);
                face.setScaleType(ImageView.ScaleType.FIT_CENTER);
                face.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                FrameLayout.LayoutParams faceLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                faceLp.setMargins(inset, inset, inset, inset);
                tile.addView(face, faceLp);
                // 缩略图保留原厂透明圆外区域；选择环画在外圈满尺寸的透明层上，
                // 圆环与圆形表盘之间露出卡片底色间隙，暗色模式下不再出现白色方块。
                if (selected || switchingThis) {
                    FaceSelectionRingView outline = new FaceSelectionRingView(
                            ctx, dp(d, 2), selected ? 0xFF19C15B
                                    : night ? 0xFFC2C2C2 : 0xFF9A9A9A);
                    tile.addView(outline, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
                tile.setClickable(true);
                tile.setFocusable(true);
                tile.setContentDescription(item.name + (selected
                        ? (cached ? "，当前表盘，来自上次同步" : "，当前表盘")
                        : switchingThis ? "，正在切换"
                        : cached ? "，上次同步的表盘，切换需要 OHealth" : "，点击切换表盘"));
                if (!selected && pending == null) {
                    tile.setOnClickListener(v -> WatchFaceCardBridge.switchTo(ctx, item));
                }
                if (switchingThis) tile.setAlpha(0.55f);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(d, itemDp), dp(d, itemDp));
                if (i > 0) lp.leftMargin = dp(d, compact ? 7 : 8);
                row.addView(tile, lp);
            }
        }

        /**
         * 大图不是固定展示默认橙色表盘：OHealth 提供的当前表盘 RGBA 预览被原尺寸缩放、
         * 透明 Alpha 叠加到官方手表外壳渲染的屏幕区域（源图672×806，屏幕圆心336,388，
         * 直径422）。与 OHealth 设备页切换后同步更新主图的效果一致。
         */
        private void updateHero() {
            Bitmap face = WatchFaceCardBridge.currentFace();
            if (face == composedFrom) return;
            composedFrom = face;
            if (face == null || baseWatch == null || art == null) {
                if (art != null && baseWatch != null) art.setImageBitmap(baseWatch);
                return;
            }
            try {
                int bw = baseWatch.getWidth();
                int bh = baseWatch.getHeight();
                Bitmap composed = baseWatch.copy(Bitmap.Config.ARGB_8888, true);
                if (composed == null) {
                    art.setImageBitmap(baseWatch);
                    return;
                }
                Canvas canvas = new Canvas(composed);
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                float diameter = 422f * (bw / 672f);
                float left = (bw - diameter) / 2f;
                float top = 388f * (bh / 806f) - diameter / 2f;
                canvas.drawBitmap(face, null,
                        new RectF(left, top, left + diameter, top + diameter), paint);
                art.setImageBitmap(composed);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "live watch hero failed: " + t);
                art.setImageBitmap(baseWatch);
            }
        }
    }

    private static final class DotsView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DotsView(Context context) {
            super(context);
            // 自绘 Canvas 不参与原生文字/图标的反色策略，按主题显式取色并退出自动深色化；
            // 否则原来的深色三个点会被深色背景吞没（暗色界面几乎看不见“更多”按钮）。
            setForceDarkAllowed(false);
            paint.setColor(isNightMode(context) ? 0xFFF2F2F2 : INK);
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
        /** 箭头整体（路径与描边）缩至原尺寸的60%，即缩小40%；视图占位不变以保持右侧对齐。 */
        private static final float GLYPH_SCALE = 0.60f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ChevronView(Context context) {
            super(context);
            // 自绘箭头在深色卡片上使用更亮的次级前景，保持与主文字、卡片的清晰层次。
            setForceDarkAllowed(false);
            paint.setColor(isNightMode(context) ? 0xFFC8C8C8 : 0xFF9B9B9B);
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
            canvas.save();
            canvas.scale(GLYPH_SCALE, GLYPH_SCALE, w * 0.5f, h * 0.5f);
            canvas.drawPath(p, paint);
            canvas.restore();
        }
    }

    /** 当前表盘的选择环：与缩略图同心、外径铺满选项、中间留白，避免预览遮住斜向圆弧。 */
    private static final class FaceSelectionRingView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        FaceSelectionRingView(Context context, float strokePx, int color) {
            super(context);
            setForceDarkAllowed(false);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(strokePx);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float stroke = paint.getStrokeWidth();
            float radius = Math.min(getWidth(), getHeight()) * 0.5f - stroke * 0.5f;
            canvas.drawCircle(getWidth() * 0.5f, getHeight() * 0.5f, radius, paint);
        }
    }
}
