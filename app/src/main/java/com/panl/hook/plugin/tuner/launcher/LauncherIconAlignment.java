package com.panl.hook.plugin.tuner.launcher;

import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 有字桌面：让大尺寸 Fancy 图标和大文件夹沿用无字桌面的留白。
 *
 * ColorOS 17.6.3 在无字桌面把大尺寸图标的可见边界放在单元格内缩 40px 的位置：
 * 2×1 横向大图标长边为 500px，2×2 文件夹为 500×500。有字桌面把底部 81px 留给标签后，
 * SizeSpacingConfig / IconUtils / OplusPreviewBackground 改用剩余高度，横向宽边被放大到
 * 528px；普通 1×1 图标仍按 (290-210)/2=40px 居中，于是横向大图标和文件夹左右各探出
 * 14px，与普通图标、左侧 1×2 竖条图标的列边界不齐（原厂右缘 x609，标准为 x595）。
 *
 * 本 Hook 只在“有字模式 + 用户开启独立开关 + 竖屏”时生效，不修改字体、标签、1×1 图标、
 * Dock、卡片或可调整磁贴。横向 2 列的 Fancy 图标只把宽度收回到 500px，高度保持原生，
 * 因而完全不动其基线、标签与垂直布局；1×2 竖条图标本来就已在标准列内居中，保持原样。
 * 2×2 文件夹背景收回 500×500：横向以列居中，纵向保留原生底边（贴近标签），多出的
 * 28px 从顶部收回；文件夹预览由原生布局规则按新尺寸重新排布，仍保持对称留白。
 *
 * 不改变 IconUtils.getIconBoundsWhenMorphed 或 Fancy 位图缓存：原厂仍按 528px 生成资源，
 * 仅在本次设置的 Drawable.bounds、命中矩形、拖拽/按压边界里把横向宽边收到 500px。这样
 * 关闭开关后缓存图片无需重建就逐像素恢复原样。文件夹背景、预览排布和触摸区域共用
 * OplusPreviewBackground 的 mPreviewSize/mIconsRect，这里同时修正这组数据。开关变化时
 * 通过原生 setIcon 刷新已存在的大图标 Drawable bounds，
 * 并让文件夹重新执行原生 setup，因此不必重启桌面。
 */
public final class LauncherIconAlignment {
    private static final String TAG = "[FCT-IconAlign] ";
    private static final String CLS_BUBBLE = "com.android.launcher3.BubbleTextView";
    private static final String CLS_PREVIEW_BG = "com.android.launcher3.folder.OplusPreviewBackground";
    private static final String CLS_GROUP_VIEW = "com.android.launcher3.stack.view.IGroupView";
    private static final String CLS_FOLDER = "com.android.launcher3.folder.FlexibleFolderIcon";

    private static boolean sInstalled;
    private static volatile Context sApp;
    private static volatile boolean sEnabled;
    private static boolean sObserved;
    private static ClassLoader sCl;

    /** 只保存弱引用，绝不把桌面 Activity / View 常驻在进程里。 */
    private static final List<WeakReference<View>> sBigIcons = new ArrayList<>();
    private static final Map<Object, FolderState> sFolders =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final AtomicInteger sBoundsLogs = new AtomicInteger();
    private static final AtomicInteger sNarrowLogs = new AtomicInteger();
    private static final AtomicInteger sFolderLogs = new AtomicInteger();
    private static final AtomicInteger sFolderDiagLogs = new AtomicInteger();
    private static final AtomicInteger sErrors = new AtomicInteger();

    private LauncherIconAlignment() {
    }

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        sCl = cl;
        try {
            Context early = appContext();
            if (early != null) attach(early);
            XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof Context) attach((Context) param.thisObject);
                    } catch (Throwable t) {
                        error("Application.onCreate", t);
                    }
                }
            });
        } catch (Throwable t) {
            error("observe install", t);
        }
        try {
            hookBubbleBounds(cl);
        } catch (Throwable t) {
            error("updateIconBounds install", t);
        }
        try {
            hookFolderBackground(cl);
        } catch (Throwable t) {
            error("updateOffsetXAndY install", t);
        }
        log("installed; enabled=" + sEnabled + " app=" + (sApp != null));
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + msg);
    }

    private static void error(String where, Throwable t) {
        if (sErrors.incrementAndGet() <= 8) {
            log(where + " failed: " + t);
        }
    }

    private static Context appContext() {
        Context ctx = sApp;
        if (ctx != null) return ctx;
        try {
            Context c = AppCtx.current();
            if (c != null) {
                Context app = c.getApplicationContext();
                if (app != null) sApp = app;
                return app != null ? app : c;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean readFlag(Context ctx) {
        if (ctx == null) return false;
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_DESKTOP_ICON_ALIGN, 0) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 每次读取真实设置值，不把旧缓存当作门控。设置已由用户开启、而进程早于
     * ContentObserver 建立时就创建好的对象，也由下一次 Hook 直接按新值处理。
     */
    private static boolean isOn() {
        return readFlag(appContext());
    }

    private static void attach(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app != null) sApp = app;
        if (sObserved) return;
        sObserved = true;
        final Context c = sApp != null ? sApp : context;
        sEnabled = readFlag(c);
        try {
            c.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(Const.K_DESKTOP_ICON_ALIGN), false,
                    new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange, Uri uri) {
                            onSettingMayHaveChanged(c);
                        }

                        @Override
                        public void onChange(boolean selfChange) {
                            onSettingMayHaveChanged(c);
                        }
                    });
            log("observer registered; initial=" + sEnabled);
        } catch (Throwable t) {
            sObserved = false;
            error("registerContentObserver", t);
        }
    }

    private static void onSettingMayHaveChanged(Context context) {
        boolean now = readFlag(context);
        if (now == sEnabled) return;
        sEnabled = now;
        log("flag changed -> " + now + "; refreshing tracked desktop icons");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshTracked();
        } else {
            new Handler(Looper.getMainLooper()).post(LauncherIconAlignment::refreshTracked);
        }
    }

    private static Field findField(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(c.getName() + "." + name);
    }

    private static Method findMethod(Class<?> c, String name, Class<?>... params)
            throws NoSuchMethodException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(c.getName() + "." + name);
    }

    private static Method findZeroArgMethod(Class<?> c, String name) throws NoSuchMethodException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(c.getName() + "." + name);
    }

    private static Object zeroArg(Object target, String name) throws Exception {
        if (target == null) return null;
        return findZeroArgMethod(target.getClass(), name).invoke(target);
    }

    private static int zeroInt(Object target, String name) {
        try {
            Object v = zeroArg(target, name);
            return v instanceof Number ? ((Number) v).intValue() : -1;
        } catch (Throwable t) {
            // 例如 OplusBubbleTextView 在切换动画/预加载时 tag 可能是 ArrayList 而非
            // ItemInfoWithIcon；此时按“不适用于本 Hook”处理，不打印错误、不干扰原厂。
            return -1;
        }
    }

    private static boolean zeroBool(Object target, String name) throws Exception {
        Object v = zeroArg(target, name);
        return v instanceof Boolean && (Boolean) v;
    }

    /** 读取当前 DeviceProfile 的 SizeSpacingConfig；任意字段不符按未适配处理。 */
    private static Object spacingConfig(Object profile) {
        if (profile == null) return null;
        try {
            return findField(profile.getClass(), "mWidgetSizeConfig").get(profile);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class LabelGeometry {
        int cellWidth;
        int cellHeight;
        int bubbleIconSize;
        int inset;
        int largeSide;
        int topPadding;
        int bottomPadding;
        int textHeight;
        boolean landscape;
        boolean labeled;
    }

    /**
     * 仅竖屏有字桌面满足：SizeSpacingConfig 同时有正文字高度、正底部标签留白，
     * 且底留白足以容纳标签。无字桌面底部留白为 0（或很小），直接返回 null/未适配。
     */
    private static LabelGeometry geometry(Object profile) {
        return geometryFromConfig(spacingConfig(profile));
    }

    private static LabelGeometry geometryFromConfig(Object cfg) {
        if (cfg == null) return null;
        try {
            LabelGeometry g = new LabelGeometry();
            g.cellWidth = Math.round(((Number) zeroArg(cfg, "getCellWidth")).floatValue());
            g.cellHeight = Math.round(((Number) zeroArg(cfg, "getCellHeight")).floatValue());
            g.bubbleIconSize = zeroInt(cfg, "getBubbleIconSize");
            g.topPadding = zeroInt(cfg, "getMBgPaddingTop");
            g.bottomPadding = zeroInt(cfg, "getMBgPaddingBottom");
            g.textHeight = zeroInt(cfg, "getMTextViewHeight");
            g.landscape = zeroBool(cfg, "getMIsLandscape");
            g.inset = Math.round((g.cellWidth - g.bubbleIconSize) / 2f);
            g.largeSide = g.cellWidth * 2 - g.inset * 2;
            // 有字桌面：cellHeight318 > cellWidth290，标签底留白81 > 顶部27 且 > 水平40。
            // 无字桌面：全为290、40、40，此时不参与任何改写（即使开关保持开启）。
            g.labeled = g.textHeight > 0 && g.bottomPadding > g.topPadding
                    && g.bottomPadding > g.inset;
            if (g.cellWidth <= 0 || g.bubbleIconSize <= 0 || g.inset <= 0
                    || g.largeSide <= g.bubbleIconSize || g.cellHeight <= 0) {
                return null;
            }
            return g;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean activeGeometry(LabelGeometry g) {
        return g != null && g.labeled && !g.landscape;
    }

    // ---------------------------------------------------------------------
    // 1) Fancy / morph 大图标的绘制与命中矩形
    // ---------------------------------------------------------------------

    private static void hookBubbleBounds(ClassLoader cl) throws Exception {
        Class<?> bubble = Class.forName(CLS_BUBBLE, false, cl);
        Method target = findMethod(bubble, "updateIconBounds", Drawable.class);
        XposedBridge.hookMethod(target, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!(param.thisObject instanceof View)) return;
                    View v = (View) param.thisObject;
                    Object tag = v.getTag();
                    if (tag == null) return;
                    int sx = zeroInt(tag, "getSpanX");
                    int sy = zeroInt(tag, "getSpanY");
                    if (!((sx == 1 && sy == 2) || (sx == 2 && sy == 1)
                            || (sx == 2 && sy == 2))) return;
                    rememberBigIcon(v);
                    Drawable d = param.args[0] instanceof Drawable
                            ? (Drawable) param.args[0] : null;
                    boolean narrowLog = false;
                    if (d != null && sx == 2) {
                        LabelGeometry g = geometryForView(v);
                        narrowLog = isOn() && sNarrowLogs.incrementAndGet() <= 20;
                        if (narrowLog) {
                            log("narrow start span=" + sx + "x" + sy + " geo="
                                    + (activeGeometry(g) ? "active" : "inactive")
                                    + " intrinsic=" + d.getIntrinsicWidth() + "x"
                                    + d.getIntrinsicHeight() + " bounds="
                                    + d.getBounds().toShortString());
                        }
                        if (isOn() && activeGeometry(g)) {
                            Rect b = d.getBounds();
                            if (b.width() > g.largeSide) {
                                // 只收窄横向 bounds；不重建位图、不改高度或 top，因此
                                // 文字基线、纵向位置、圆角高度以及关闭后的原厂缓存
                                // 全部保持原样。TextView 随后会用新宽度重新水平居中。
                                d.setBounds(b.left, b.top, b.left + g.largeSide, b.bottom);
                                if (narrowLog) {
                                    log("narrow done targetWidth=" + g.largeSide + " bounds="
                                            + d.getBounds().toShortString());
                                }
                            }
                        }
                    }
                    if (sBoundsLogs.incrementAndGet() <= 12 && d != null) {
                        Rect b = d.getBounds();
                        log("bubble bounds span=" + sx + "x" + sy + " drawable="
                                + d.getClass().getName() + " intrinsic=" + d.getIntrinsicWidth()
                                + "x" + d.getIntrinsicHeight() + " bounds=" + b.toShortString()
                                + " view=" + v.getWidth() + "x" + v.getHeight()
                                + " padding=" + v.getPaddingLeft() + "," + v.getPaddingTop()
                                + "," + v.getPaddingRight() + "," + v.getPaddingBottom()
                                + " enabled=" + isOn());
                    }
                } catch (Throwable t) {
                    error("updateIconBounds after", t);
                }
            }
        });
        // 命中框/按压波纹从 getIconBounds(int,Rect) 独立计算（默认按原生528宽居中），
        // 同步左右各收回14px，避免视觉边缘与可点区域错位。
        Method hit = findMethod(bubble, "getIconBounds", int.class, Rect.class);
        XposedBridge.hookMethod(hit, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!isOn() || !(param.thisObject instanceof View)) return;
                    View v = (View) param.thisObject;
                    if (!narrowHorizontalRect(v, param.args[1])) return;
                } catch (Throwable t) {
                    error("getIconBounds hit after", t);
                }
            }
        });
        // getItemIconBounds 被按压/拖拽视觉与部分桌面效果直接使用；返回的是该方法新建
        // 的 Rect，可在 after 内同步收窄水平边界，垂直不动。
        Method itemBounds = findMethod(bubble, "getItemIconBounds");
        XposedBridge.hookMethod(itemBounds, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!isOn() || !(param.thisObject instanceof View)) return;
                    View v = (View) param.thisObject;
                    if (!narrowHorizontalRect(v, param.getResult())) return;
                } catch (Throwable t) {
                    error("getItemIconBounds after", t);
                }
            }
        });
        log("hooked BubbleTextView.updateIconBounds");
    }

    private static LabelGeometry geometryForView(View v) {
        try {
            Object activity = fieldOf(v, "mActivity");
            return geometry(zeroArg(activity, "getDeviceProfile"));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 对横向占2列的 BubbleTextView 返回矩形按 columns 中心收窄；高度/Y不变。 */
    private static boolean narrowHorizontalRect(View v, Object rectObj) throws Exception {
        if (!(rectObj instanceof Rect)) return false;
        Object tag = v.getTag();
        if (tag == null) return false;
        if (zeroInt(tag, "getSpanX") != 2) return false;
        LabelGeometry g = geometryForView(v);
        if (!activeGeometry(g)) return false;
        Rect r = (Rect) rectObj;
        int diff = r.width() - g.largeSide;
        if (diff <= 0) return false;
        if ((diff & 1) != 0) diff++;
        r.left += diff / 2;
        r.right -= diff / 2;
        return true;
    }

    private static void rememberBigIcon(View v) {
        synchronized (sBigIcons) {
            for (WeakReference<View> ref : sBigIcons) {
                if (ref.get() == v) return;
            }
            sBigIcons.add(new WeakReference<>(v));
        }
    }

    // ---------------------------------------------------------------------
    // 2) 2×2 大文件夹：背景、预览排布、手势区域
    // ---------------------------------------------------------------------

    /** 一个文件夹的原始（原生有字几何）数据；ON 时每次 setup 先取原生值再覆盖。 */
    private static final class FolderState {
        final WeakReference<View> view;
        int baseX;
        int baseY;
        int previewX;
        int previewY;
        float bgL, bgT, bgR, bgB;
        float iconsL, iconsT, iconsR, iconsB;

        FolderState(View v) {
            view = new WeakReference<>(v);
        }
    }

    private static void hookFolderBackground(ClassLoader cl) throws Exception {
        Class<?> bgClass = Class.forName(CLS_PREVIEW_BG, false, cl);
        Method target = findMethod(bgClass, "updateOffsetXAndY", View.class,
                int.class, int.class, int.class, int.class);
        XposedBridge.hookMethod(target, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object bg = param.thisObject;
                    if (!(param.args[0] instanceof View)) return;
                    View view = (View) param.args[0];
                    if (!isFlexibleFolder(view)) return;
                    int sx = ((Number) param.args[3]).intValue();
                    int sy = ((Number) param.args[4]).intValue();
                    if (sx != 2 || sy != 2) return;

                    FolderState st = captureFolder(bg, view);
                    synchronized (sFolders) {
                        sFolders.put(bg, st);
                    }
                    if (sFolderLogs.incrementAndGet() <= 8) {
                        log("folder native cell=" + param.args[1] + "x" + param.args[2]
                                + " span=" + sx + "x" + sy + " base=" + st.baseX + "," + st.baseY
                                + " preview=" + st.previewX + "x" + st.previewY
                                + " bgRect=" + st.bgL + "," + st.bgT + "," + st.bgR + "," + st.bgB
                                + " iconsRect=" + st.iconsL + "," + st.iconsT + ","
                                + st.iconsR + "," + st.iconsB + " enabled=" + isOn());
                    }
                    if (!isOn()) return;
                    LabelGeometry g = geometryFromConfig(fieldOf(bg, "mSpacingConfig"));
                    if (sFolderDiagLogs.incrementAndGet() <= 12) {
                        log("folder active diag config=" + (fieldOf(bg, "mSpacingConfig") != null)
                                + " geometry=" + (g == null ? "null"
                                : "cell=" + g.cellWidth + "x" + g.cellHeight
                                + " bubble=" + g.bubbleIconSize + " inset=" + g.inset
                                + " side=" + g.largeSide + " labeled=" + g.labeled
                                + " landscape=" + g.landscape));
                    }
                    if (!activeGeometry(g)) return;
                    applyAligned(bg, st, g);
                    if (sFolderDiagLogs.get() <= 12) {
                        log("folder aligned -> base=" + intField(bg, "basePreviewOffsetX") + ","
                                + intField(bg, "basePreviewOffsetY")
                                + " size=" + intField(bg, "mPreviewSizeX") + "x"
                                + intField(bg, "mPreviewSizeY"));
                    }
                } catch (Throwable t) {
                    error("updateOffsetXAndY after", t);
                }
            }
        });
        log("hooked OplusPreviewBackground.updateOffsetXAndY");
    }

    private static Object fieldOf(Object target, String name) {
        try {
            return findField(target.getClass(), name).get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isFlexibleFolder(View v) {
        for (Class<?> k = v.getClass(); k != null; k = k.getSuperclass()) {
            if (CLS_FOLDER.equals(k.getName())) return true;
        }
        return false;
    }

    private static int intField(Object o, String name) throws Exception {
        return ((Number) findField(o.getClass(), name).get(o)).intValue();
    }

    private static void putField(Object o, String name, Object value) throws Exception {
        findField(o.getClass(), name).set(o, value);
    }

    private static RectF readRect(Object owner, String name) throws Exception {
        Object value = findField(owner.getClass(), name).get(owner);
        return value instanceof RectF ? new RectF((RectF) value) : new RectF();
    }

    /** 捕获原生几何；这是 ON 后计算目标与 OFF 后恢复的唯一依据。 */
    private static FolderState captureFolder(Object bg, View view) throws Exception {
        FolderState st = new FolderState(view);
        st.baseX = intField(bg, "basePreviewOffsetX");
        st.baseY = intField(bg, "basePreviewOffsetY");
        st.previewX = intField(bg, "mPreviewSizeX");
        st.previewY = intField(bg, "mPreviewSizeY");
        RectF b = readRect(bg, "mBgPaddingRect");
        RectF i = readRect(bg, "mIconsRect");
        st.bgL = b.left;
        st.bgT = b.top;
        st.bgR = b.right;
        st.bgB = b.bottom;
        st.iconsL = i.left;
        st.iconsT = i.top;
        st.iconsR = i.right;
        st.iconsB = i.bottom;
        return st;
    }

    /**
     * 与无字桌面相同的水平内缩，且保留有字桌面原生底部边界：
     * 新顶部 = 原生底边 - 500。这样长轴为 500，底部仍止于标签区上方的原位置。
     */
    private static void applyAligned(Object bg, FolderState st, LabelGeometry g) throws Exception {
        int side = g.largeSide;
        int insetX = g.inset;
        int top = st.baseY + st.previewY - side;
        if (top < 0) top = 0;
        putField(bg, "basePreviewOffsetX", insetX);
        putField(bg, "basePreviewOffsetY", top);
        putField(bg, "mPreviewSizeX", side);
        putField(bg, "mPreviewSizeY", side);
        RectF padding = (RectF) findField(bg.getClass(), "mBgPaddingRect").get(bg);
        padding.set(insetX, top, insetX, st.bgB);
        RectF icons = (RectF) findField(bg.getClass(), "mIconsRect").get(bg);
        icons.set(insetX, top, insetX + side, top + side);
    }

    private static void restoreNative(Object bg, FolderState st) throws Exception {
        putField(bg, "basePreviewOffsetX", st.baseX);
        putField(bg, "basePreviewOffsetY", st.baseY);
        putField(bg, "mPreviewSizeX", st.previewX);
        putField(bg, "mPreviewSizeY", st.previewY);
        RectF padding = (RectF) findField(bg.getClass(), "mBgPaddingRect").get(bg);
        padding.set(st.bgL, st.bgT, st.bgR, st.bgB);
        RectF icons = (RectF) findField(bg.getClass(), "mIconsRect").get(bg);
        icons.set(st.iconsL, st.iconsT, st.iconsR, st.iconsB);
    }

    // ---------------------------------------------------------------------
    // 3) 开关热切换：刷新已有 View，不要求冷启/重启桌面
    // ---------------------------------------------------------------------

    private static void refreshTracked() {
        boolean on = sEnabled;
        List<View> icons = new ArrayList<>();
        synchronized (sBigIcons) {
            Iterator<WeakReference<View>> it = sBigIcons.iterator();
            while (it.hasNext()) {
                View v = it.next().get();
                if (v == null) {
                    it.remove();
                } else {
                    icons.add(v);
                }
            }
        }
        for (View v : icons) {
            try {
                // 重新走原生 setIcon：内部先 updateIconBounds（按当前开关取得原生/对齐后的
                // 宽高），随后 setCompoundDrawables 重建 TextView 的 compound drawable
                // 布局缓存，使长条图标在新宽度下重新水平居中。
                findMethod(CLS_BUBBLE_CLASS(), "setIcon", Drawable.class)
                        .invoke(v, zeroArg(v, "getIcon"));
                // 已测量过的 TextView 在重新 setIcon 后仅 requestLayout 可能沿用旧的
                // compound drawable 布局缓存（缓存键含 Drawable intrinsic 宽度，而位图
                // 仍是原厂528px）。按现有单元格尺寸同步重测/重排一次，让它采用 after
                // Hook 写入的500px bounds；视图位置、大小、标签均由原生 onMeasure/onLayout
                // 重新得到，不改 LayoutParams。冷启动首次创建时不需此步。
                v.requestLayout();
                v.forceLayout();
                v.measure(android.view.View.MeasureSpec.makeMeasureSpec(
                                v.getWidth(), android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(
                                v.getHeight(), android.view.View.MeasureSpec.EXACTLY));
                v.layout(v.getLeft(), v.getTop(), v.getRight(), v.getBottom());
                v.invalidate();
            } catch (Throwable t) {
                error("refresh bubble", t);
            }
        }
        List<Map.Entry<Object, FolderState>> refs = new ArrayList<>();
        synchronized (sFolders) {
            for (Map.Entry<Object, FolderState> e : sFolders.entrySet()) {
                if (e.getValue().view.get() != null) refs.add(e);
            }
        }
        for (Map.Entry<Object, FolderState> e : refs) {
            Object bg = e.getKey();
            FolderState st = e.getValue();
            View v = st.view.get();
            if (v == null) continue;
            try {
                if (!on) restoreNative(bg, st);
                // OFF 先恢复原生字段再 setBackground；ON 直接让原生 setup 重新计算并覆盖。
                findMethod(bg.getClass(), "setBackground", Class.forName(CLS_GROUP_VIEW, false, sCl))
                        .invoke(bg, v);
                Object manager = fieldOf(v, "mPreviewItemManager");
                if (manager != null) {
                    Method force = findZeroArgMethod(manager.getClass(),
                            "forceRecomputePreviewDrawingParams");
                    force.invoke(manager);
                }
                v.requestLayout();
                v.invalidate();
            } catch (Throwable t) {
                error("refresh folder", t);
            }
        }
        log("refresh done: bubbles=" + icons.size() + " folders=" + refs.size() + " on=" + on);
    }

    private static Class<?> CLS_BUBBLE_CLASS() throws ClassNotFoundException {
        return Class.forName(CLS_BUBBLE, false, sCl);
    }
}
