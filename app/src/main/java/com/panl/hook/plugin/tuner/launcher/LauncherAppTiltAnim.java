package com.panl.hook.plugin.tuner.launcher;

import android.app.Application;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.provider.Settings;
import android.view.SurfaceControl;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 系统桌面 App 打开/退出动画：在 ColorOS 原生卡片缩放动画的基础上叠加 3D 透视倾斜。
 * 原生动画通过 o79.a 每帧算好卡片矩阵后立即由 k79.run 应用到任务 leash（oma.setMatrix 只支持仿射，
 * 透视项会被 SurfaceControl.setMatrix 丢掉），所以这里在 k79.run 之后用隐藏的 4x4 变换接口
 * （SurfaceControl.Transaction.setTransformationMatrix4x4）把原厂「缩放+位移」与透视倾斜合成一个
 * 真 3D 矩阵：卡片由图标缩放展开/收回时，远侧后仰、顶部更近，随卡片放大平滑回正。
 * 开关关闭或非目标转场时完全走原厂动画。
 */
public final class LauncherAppTiltAnim {
    private static final String TAG = "[FCT-AppTilt] ";
    private static final String[] TYPES = {
            "LAUNCH_FROM_HOME", "SWIPE_TO_HOME", "REMOTE_CLOSE_TO_HOME", "PREDICTIVE_BACK_TO_HOME"
    };
    /**
     * 倾斜收尾阈值：卡片 scale ≥ 此值后透视已连续回正到 0，同时恢复原厂超椭圆圆角
     * （其 220 半径专为贴合屏幕圆角调校，普通圆形圆角在末段会露出屏幕圆角外的壁纸）。
     */
    private static final float TILT_END_SCALE = 0.98f;
    /** 52.57：末段圆角预先从圆形(weight 2.0)平滑过渡到原厂超椭圆圆角，避免归位瞬间跳变。 */
    private static final float CORNER_MORPH_START_SCALE = 0.92f;

    private static volatile Context sApp;
    private static volatile boolean sEnabled;
    /** 倾斜强度倍率（0–2.0），来自设置项百分比 / 100 */
    private static volatile float sStrengthK = 1f;
    private static volatile long sCheckedAt;
    private static volatile int sScreenW;
    /** 桌面开/关 App 动画进行中的时间窗（含原厂 0.9 缩放尾段与 FIV 浮层生命周期） */
    private static volatile long sAnimActiveUntil;
    /** 打开动画期间临时压暗异步图标图层（IconSurface）的调用范围标记 */
    private static final ThreadLocal<SurfaceControl> TL_HIDE_ICON = new ThreadLocal<>();
    private static final AtomicInteger sLogs = new AtomicInteger();
    private static final AtomicInteger sErrLogs = new AtomicInteger();
    private static final AtomicInteger sFivLogs = new AtomicInteger();
    private static final AtomicInteger sIconLogs = new AtomicInteger();
    private static final AtomicInteger sFrameLogs = new AtomicInteger();
    private static boolean sInstalled;
    private static ClassLoader sCl;
    private static final ThreadLocal<Spec> TL = new ThreadLocal<>();

    private static final class Spec {
        String type;
        float scale;
        final Rect crop = new Rect();
    }

    private LauncherAppTiltAnim() {}

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        sCl = cl;
        try {
            Context early = appContext();
            if (early != null) attach(early);
            XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.thisObject instanceof Context) attach((Context) param.thisObject);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            log("app context hook failed: " + t);
        }
        boolean okO79 = false, okK79 = false, okOma = false, okDrag = false, okFiv = false, okStart = false, okIcon = false;
        try {
            okO79 = hookO79(cl);
        } catch (Throwable t) {
            log("hookO79 failed: " + t);
        }
        try {
            okK79 = hookK79(cl);
        } catch (Throwable t) {
            log("hookK79 failed: " + t);
        }
        try {
            okOma = hookOmaRadius(cl);
        } catch (Throwable t) {
            log("hookOmaRadius failed: " + t);
        }
        try {
            okDrag = hookDragLayerScale();
        } catch (Throwable t) {
            log("hookDragLayerScale failed: " + t);
        }
        try {
            okFiv = hookFloatingIcon(cl);
        } catch (Throwable t) {
            log("hookFloatingIcon failed: " + t);
        }
        try {
            okStart = hookTransitionStart(cl);
        } catch (Throwable t) {
            log("hookTransitionStart failed: " + t);
        }
        try {
            okIcon = hookIconSurface(cl);
        } catch (Throwable t) {
            log("hookIconSurface failed: " + t);
        }
        log("installed o79=" + okO79 + " k79=" + okK79 + " omaRadius=" + okOma
                + " drag=" + okDrag + " fiv=" + okFiv + " start=" + okStart + " icon=" + okIcon);
    }

    private static void markAnimActive(long durationMs) {
        long until = android.os.SystemClock.uptimeMillis() + durationMs;
        if (until > sAnimActiveUntil) sAnimActiveUntil = until;
    }

    private static boolean hookTransitionStart(ClassLoader cl) throws Exception {
        Class<?> helper = Class.forName("com.android.launcher3.anim.OplusLauncherAppTransitionHelper", false, cl);
        boolean hooked = false;
        for (final Method m : helper.getDeclaredMethods()) {
            String name = m.getName();
            if (!name.equals("startAppLaunchWindowAnim") && !name.equals("startAppCloseWindowAnim")) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (isOn()) markAnimActive(620L);
                }
            });
            hooked = true;
        }
        return hooked;
    }

    /**
     * 背景不再缩放：原厂在 开/关 App 时把 OplusDragLayer 从 1.0 缩到 0.9（关闭时再 0.9→1），
     * 参考视频里背景是原地虚化不缩放；这里在动画时间窗内把 OplusDragLayer 的缩放钉回 1.0。
     */
    private static boolean hookDragLayerScale() {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now > sAnimActiveUntil) return;
                    Object self = p.thisObject;
                    if (self == null) return;
                    if (!self.getClass().getName().equals("com.android.launcher3.OplusDragLayer")) return;
                    if (!isOn()) return;
                    p.args[0] = 1.0f;
                } catch (Throwable ignored) {}
            }
        };
        XposedBridge.hookAllMethods(android.view.View.class, "setScaleX", hook);
        XposedBridge.hookAllMethods(android.view.View.class, "setScaleY", hook);
        return true;
    }

    /**
     * 关闭打开 App 时的浮空图标过渡（冷启动白底卡片上叠着放大图标/图标从 Dock 飞入）：
     * 跳过打开动画的 FloatingIconViewContainer.begin(..., isOpenAnim=true)，卡片直接自图标位置展开；
     * 关闭动画仍保留图标落回 Dock 的过渡。
     */
    private static boolean hookFloatingIcon(ClassLoader cl) throws Exception {
        Class<?> c = Class.forName("com.android.launcher3.views.FloatingIconViewContainer", false, cl);
        for (final Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("begin") || m.getParameterCount() != 3) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        boolean openAnim = p.args[2] instanceof Boolean && (Boolean) p.args[2];
                        if (!openAnim || !isOn()) return;
                        p.setResult(null);
                        if (sFivLogs.incrementAndGet() <= 6) log("skip FIV floating icon on open");
                    } catch (Throwable t) {
                        err("FIC.begin", t);
                    }
                }
            });
            return true;
        }
        return false;
    }

    /**
     * 关闭打开动画的异步图标浮层（IconSurface，Dock/桌面图标走 OplusBubbleTextView 异步路径时，
     * 会在任务卡片上方额外画一层放大的应用图标）。只在打开动画自己的调用里把该图层 alpha 压成 0：
     *  - IconSurfaceSession.c(..., isOpen=true, ...)：首次显示该图层；
     *  - rp4.f(...)（IconLayerUpdater，字段 a=isOpenAnim）：打开动画逐帧更新。
     * 用 ThreadLocal 限定在当次调用内生效，关闭动画复用同一 SurfaceControl 时不再受影响。
     */
    private static boolean hookIconSurface(ClassLoader cl) throws Exception {
        final Class<?> session = Class.forName("com.android.launcher3.anim.iconsurfacemanager.api.IconSurfaceSession", false, cl);
        final Class<?> omaC = load(cl, "oma");
        final Class<?> rp4c = load(cl, "rp4");
        final Class<?> n79c = load(cl, "n79");
        final Field fOpen = field(rp4c, "a");
        boolean okC = false;
        for (final Method m : session.getDeclaredMethods()) {
            if (!m.getName().equals("c") || m.getParameterCount() != 8) continue;
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
            if (m.getParameterTypes()[6] != SurfaceControl.class) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!(p.args[2] instanceof Boolean) || !(Boolean) p.args[2]) return;
                        if (!isOn()) return;
                        Object sc = p.args[6];
                        if (!(sc instanceof SurfaceControl)) return;
                        TL_HIDE_ICON.set((SurfaceControl) sc);
                        if (sIconLogs.incrementAndGet() <= 4) log("hide open icon layer (show)");
                    } catch (Throwable t) {
                        err("IconSurfaceSession.c", t);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    TL_HIDE_ICON.remove();
                }
            });
            okC = true;
            break;
        }
        boolean okUpd = false;
        for (final Method m : rp4c.getDeclaredMethods()) {
            if (!m.getName().equals("f") || m.getParameterCount() != 8) continue;
            if (m.getParameterTypes()[0] != n79c) continue;
            if (m.getParameterTypes()[3] != SurfaceControl.class) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!isOn()) return;
                        if (!fOpen.getBoolean(p.thisObject)) return;
                        Object sc = p.args[3];
                        if (!(sc instanceof SurfaceControl)) return;
                        TL_HIDE_ICON.set((SurfaceControl) sc);
                        if (sFrameLogs.incrementAndGet() <= 3) log("hide open icon layer (frame)");
                    } catch (Throwable t) {
                        err("rp4.f", t);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    TL_HIDE_ICON.remove();
                }
            });
            okUpd = true;
            break;
        }
        boolean okB = false;
        final Field fSc = field(omaC, "a");
        for (final Method m : omaC.getDeclaredMethods()) {
            if (!m.getName().equals("b") || m.getParameterCount() != 1 || m.getParameterTypes()[0] != float.class) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        SurfaceControl hide = TL_HIDE_ICON.get();
                        if (hide == null) return;
                        if (fSc.get(p.thisObject) == hide) p.args[0] = 0f;
                    } catch (Throwable ignored) {}
                }
            });
            okB = true;
            break;
        }
        return okC && okUpd && okB;
    }

    private static Class<?> load(ClassLoader cl, String name) throws ClassNotFoundException {
        try {
            return Class.forName(name, false, cl);
        } catch (ClassNotFoundException e) {
            return Class.forName("defpackage." + name, false, cl);
        }
    }

    private static Field field(Class<?> c, String name) {
        Class<?> k = c;
        while (k != null) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                k = k.getSuperclass();
            }
        }
        throw new IllegalStateException("no field " + name + " in " + c);
    }

    /** o79.a(n79, fb9[], int, pma, x2c, RectF, boolean, RectF, fb9)：每帧生成卡片矩形/矩阵并立即 apply。 */
    private static boolean hookO79(ClassLoader cl) throws Exception {
        final Class<?> c = load(cl, "o79");
        final Class<?> n79c = load(cl, "n79");
        final Field fCrop = field(c, "c");
        final Field fType = field(c, "e");
        final Field fScale = field(n79c, "a");
        for (final Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("a") || m.getParameterCount() != 9) continue;
            if (m.getParameterTypes()[0] != n79c) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (!isOn()) {
                            TL.remove();
                            return;
                        }
                        Object n79 = p.args[0];
                        if (n79 == null) {
                            TL.remove();
                            return;
                        }
                        Object self = p.thisObject;
                        Object typeObj = fType.get(self);
                        String type = typeObj instanceof Enum ? ((Enum<?>) typeObj).name() : String.valueOf(typeObj);
                        if (!isTargetType(type)) {
                            TL.remove();
                            return;
                        }
                        float scale = fScale.getFloat(n79);
                        Rect crop = (Rect) fCrop.get(self);
                        if (crop == null || crop.isEmpty() || scale <= 0f) {
                            TL.remove();
                            return;
                        }
                        markAnimActive(420L);
                        // 52.58：打开应用时系统预启动的截图浮层（LauncherThumbSurface）在快速上滑回桌面时
                        // 可能尚未释放；本模块只倾斜应用窗口，会把这张未倾斜的截图卡露在背后形成重影。
                        // 关闭类动画开始时直接释放该预启动缩略图，只保留应用窗口本体。
                        if (sStrengthK > 0f && isCloseType(type)) releasePrestartThumb();
                        Spec s = new Spec();
                        s.type = type;
                        s.scale = scale;
                        s.crop.set(crop);
                        TL.set(s);
                    } catch (Throwable t) {
                        TL.remove();
                        err("o79.a before", t);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    TL.remove();
                }
            });
            return true;
        }
        return false;
    }

    /** k79.run()：原厂把 2D 仿射矩阵/位置写进 pma 事务之后，替换为带透视的 4x4 变换。 */
    private static boolean hookK79(ClassLoader cl) throws Exception {
        final Class<?> c = load(cl, "k79");
        final Class<?> o79c = load(cl, "o79");
        final Field fTarget = field(c, "c");
        final Field fPma = field(c, "r");
        final Field fO79 = field(c, "q");
        final Field fMatrix = field(o79c, "d");
        for (final Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("run") || m.getParameterCount() != 0) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Spec s = TL.get();
                        if (s == null) return;
                        Object k79 = p.thisObject;
                        Object fb9 = fTarget.get(k79);
                        Object pma = fPma.get(k79);
                        Object o79 = fO79.get(k79);
                        if (fb9 == null || pma == null || o79 == null) return;
                        Object leashObj = field(fb9.getClass(), "d").get(fb9);
                        Object txnObj = field(pma.getClass(), "a").get(pma);
                        Object matrixObj = fMatrix.get(o79);
                        if (!(leashObj instanceof SurfaceControl) || !(txnObj instanceof SurfaceControl.Transaction)
                                || !(matrixObj instanceof Matrix)) return;
                        Matrix tilted = tiltMatrix((Matrix) matrixObj, s);
                        if (tilted == null) return;
                        float[] v = new float[9];
                        tilted.getValues(v);
                        float[] m16 = {
                                v[0], v[1], 0f, v[2],
                                v[3], v[4], 0f, v[5],
                                0f, 0f, 1f, 0f,
                                v[6], v[7], 0f, v[8]
                        };
                        SurfaceControl sc = (SurfaceControl) leashObj;
                        SurfaceControl.Transaction txn = (SurfaceControl.Transaction) txnObj;
                        // 把原厂 2D 缩放/位移归零，统一由 4x4 承担（否则会被叠加两次）
                        setIdentity2d(txn, sc);
                        txn.setPosition(sc, 0f, 0f);
                        setTransformMatrix4x4(txn, sc, m16);
                    } catch (Throwable t) {
                        err("k79 after", t);
                    }
                }
            });
            return true;
        }
        return false;
    }

    private static Method sSet4x4, sSetMatrix2d, sSetCornerRadius, sSetCornerRadiusExt;
    private static boolean sSet4x4Tried;

    private static void resolveTxMethods() {
        if (sSet4x4Tried) return;
        sSet4x4Tried = true;
        for (Method m : SurfaceControl.Transaction.class.getMethods()) {
            if (m.getName().equals("setTransformationMatrix4x4") && m.getParameterCount() == 2) {
                m.setAccessible(true);
                sSet4x4 = m;
            } else if (m.getName().equals("setMatrix") && m.getParameterCount() == 5
                    && m.getParameterTypes()[0] == SurfaceControl.class) {
                m.setAccessible(true);
                sSetMatrix2d = m;
            } else if (m.getName().equals("setCornerRadius") && m.getParameterCount() == 2
                    && m.getParameterTypes()[0] == SurfaceControl.class && m.getParameterTypes()[1] == float.class) {
                m.setAccessible(true);
                sSetCornerRadius = m;
            } else if (m.getName().equals("setCornerRadiusExt") && m.getParameterCount() == 4
                    && m.getParameterTypes()[0] == SurfaceControl.class
                    && m.getParameterTypes()[1] == float.class
                    && m.getParameterTypes()[2] == float.class
                    && m.getParameterTypes()[3] == int.class) {
                m.setAccessible(true);
                sSetCornerRadiusExt = m;
            }
        }
        log("4x4=" + (sSet4x4 != null) + " matrix2d=" + (sSetMatrix2d != null)
                + " corner=" + (sSetCornerRadius != null) + " cornerExt=" + (sSetCornerRadiusExt != null));
    }

    private static void setCornerRadiusLegacy(SurfaceControl.Transaction txn, SurfaceControl sc, float r) throws Exception {
        resolveTxMethods();
        if (sSetCornerRadius != null) sSetCornerRadius.invoke(txn, sc, r);
    }

    private static void setTransformMatrix4x4(SurfaceControl.Transaction txn, SurfaceControl sc, float[] m16)
            throws Exception {
        resolveTxMethods();
        if (sSet4x4 != null) sSet4x4.invoke(txn, sc, m16);
    }

    private static void setIdentity2d(SurfaceControl.Transaction txn, SurfaceControl sc) throws Exception {
        resolveTxMethods();
        if (sSetMatrix2d != null) sSetMatrix2d.invoke(txn, sc, 1f, 0f, 0f, 1f);
    }

    /**
     * 圆角：原厂 oma.f 走 setSmoothCornerRadius(setCornerRadiusExt) 超椭圆圆角，和 4x4 透视叠加时
     * 圆角蒙版与透视后的卡片错位，底角会出现「台阶/切割」；改用普通 setCornerRadius 圆形圆角，
     * 4x4 透视下轮廓干净无缝。半径仍按卡片 scale 同比例缩放以贴合屏幕观感。
     */
    private static boolean hookOmaRadius(final ClassLoader cl) throws Exception {
        final Class<?> c = load(cl, "oma");
        final Class<?> pmaC = load(cl, "pma");
        final Field fSc = field(c, "a");
        final Field fPma = field(c, "b");
        final Field fTxn = field(pmaC, "a");
        for (final Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("f") || m.getParameterCount() != 3) continue;
            if (m.getParameterTypes()[0] != float.class) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        Spec s = TL.get();
                        if (s == null || s.scale <= 0f) return;
                        // 无透视（强度 0 或末段已回正）时走原厂超椭圆圆角，透视阶段用圆形圆角
                        if (sStrengthK <= 0f || s.scale >= TILT_END_SCALE) return;
                        float stockRadius = (float) p.args[0];
                        float radius = stockRadius * Math.min(1f, s.scale);
                        resolveTxMethods();
                        // 52.57：末段在透视归零前把圆形圆角(weight 2.0)平滑过渡到原厂超椭圆
                        // 圆角(radius=args[0], weight=args[1], type=1)，与原厂 oma.f 参数连续衔接，
                        // 避免 scale 到 0.98 时圆角半径和形状突然跳变。
                        boolean nativeSmooth = p.args.length >= 3 && p.args[2] instanceof Number
                                && ((Number) p.args[2]).intValue() == 2;
                        boolean useExt = nativeSmooth && sSetCornerRadiusExt != null;
                        float smoothWeight = 2.0f;
                        if (useExt) {
                            float nativeWeight = ((Number) p.args[1]).floatValue();
                            if (s.scale > CORNER_MORPH_START_SCALE) {
                                float t = (s.scale - CORNER_MORPH_START_SCALE)
                                        / (TILT_END_SCALE - CORNER_MORPH_START_SCALE);
                                t = Math.max(0f, Math.min(1f, t));
                                t = t * t * (3f - 2f * t);
                                radius += (stockRadius - radius) * t;
                                smoothWeight = 2.0f + (nativeWeight - 2.0f) * t;
                            }
                        } else if (sSetCornerRadius == null) {
                            p.args[0] = radius;
                            return;
                        }
                        p.setResult(null);
                        SurfaceControl sc = (SurfaceControl) fSc.get(p.thisObject);
                        Object pma = fPma.get(p.thisObject);
                        SurfaceControl.Transaction txn = (SurfaceControl.Transaction) fTxn.get(pma);
                        if (useExt) {
                            try {
                                // 与 oma.f 的 i==2 分支相同：setSmoothCornerRadius(sc, radius, weight, 1)
                                sSetCornerRadiusExt.invoke(txn, sc, radius, smoothWeight, 1);
                            } catch (Throwable t) {
                                setCornerRadiusLegacy(txn, sc, radius);
                            }
                        } else {
                            setCornerRadiusLegacy(txn, sc, radius);
                        }
                    } catch (Throwable t) {
                        err("oma.f", t);
                    }
                }
            });
            return true;
        }
        return false;
    }

    private static Matrix tiltMatrix(Matrix stock, Spec s) {
        float[] mv = new float[9];
        stock.getValues(mv);
        RectF card = new RectF(s.crop);
        stock.mapRect(card);
        if (card.width() < 8f || card.height() < 8f) return null;
        // 原生启动 scale≈0.175、关闭末端 scale≈0.12：映射为 1→0 的倾斜强度。
        // 倾斜随 scale 连续减小到 TILT_END_SCALE 时正好归零（不是硬截断，不会出现底部瞬间外扩）；
        // 之后完全回到原厂仿射矩阵（4x4 透视行为 0，单应矩阵退化为单位矩阵）。
        float k = sStrengthK;
        float tilt = 0f;
        if (k > 0f && s.scale < TILT_END_SCALE) {
            tilt = Math.min(1.06f, (TILT_END_SCALE - s.scale) / (TILT_END_SCALE - 0.20f));
        }
        int screenW = screenWidth();
        if (screenW <= 0) screenW = 1272;
        float side = (screenW * 0.5f - card.centerX()) / (screenW * 0.40f);
        side = Math.max(-1f, Math.min(1f, side));
        // 顶部更近（宽）、底部后仰收窄：与参考视频一致，也让卡片底边不会提前盖住底部导航条。
        // w = 1 + z/D，RotX 正角让顶部(y<0)的 z<0（更近、放大），底部 z>0（更远、收窄）。
        float kt = tilt * k;
        float thetaX = (float) Math.toRadians(16.0f * kt);
        float phiY = (float) Math.toRadians(-9.0f * kt * side);
        float psiZ = (float) Math.toRadians(2.2f * kt * side);
        float distance = screenW * 0.62f;
        float[] h = homography(card.centerX(), card.centerY(), thetaX, phiY, psiZ, distance);
        Matrix tiltM = new Matrix();
        tiltM.setValues(h);
        Matrix out = new Matrix(stock);
        out.postConcat(tiltM);
        if (sLogs.get() < 16) {
            int id = sLogs.incrementAndGet();
            log("#" + id + " " + s.type + " scale=" + round(s.scale) + " tilt=" + round(tilt)
                    + " k=" + round(k)
                    + " card=" + (int) card.left + "," + (int) card.top + "," + (int) card.right + "," + (int) card.bottom
                    + " side=" + round(side) + " h=" + round(h[1]) + "/" + round(h[7]) + "/" + round(h[8]));
        }
        return out;
    }

    /**
     * 以 pivot(cx,cy) 为中心的透视单应矩阵（3x3 行主序，可直接给 android.graphics.Matrix.setValues）：
     * 先绕 X/Y/Z 旋转，再按 w = 1 + z/D 投影；离观察者更远的点 w 更大、画面更小。
     */
    private static float[] homography(float cx, float cy, float rx, float ry, float rz, float d) {
        float sx = (float) Math.sin(rx), cxr = (float) Math.cos(rx);
        float sy = (float) Math.sin(ry), cyr = (float) Math.cos(ry);
        float sz = (float) Math.sin(rz), cz = (float) Math.cos(rz);
        float[] mx = {1, 0, 0, 0, cxr, -sx, 0, sx, cxr};
        float[] my = {cyr, 0, sy, 0, 1, 0, -sy, 0, cyr};
        float[] mz = {cz, -sz, 0, sz, cz, 0, 0, 0, 1};
        float[] r = mul(mul(mz, my), mx);
        float[] b = {
                r[0], r[1], 0,
                r[3], r[4], 0,
                r[6] / d, r[7] / d, 1
        };
        float[] t1 = {1, 0, -cx, 0, 1, -cy, 0, 0, 1};
        float[] t2 = {1, 0, cx, 0, 1, cy, 0, 0, 1};
        return mul(mul(t2, b), t1);
    }

    private static float[] mul(float[] a, float[] b) {
        float[] o = new float[9];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                o[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j];
            }
        }
        return o;
    }

    private static boolean isTargetType(String type) {
        for (String t : TYPES) if (t.equals(type)) return true;
        return false;
    }

    private static boolean isCloseType(String type) {
        return "SWIPE_TO_HOME".equals(type) || "REMOTE_CLOSE_TO_HOME".equals(type)
                || "PREDICTIVE_BACK_TO_HOME".equals(type);
    }

    private static Method sThumbGetter, sThumbRelease;
    private static boolean sThumbTried;

    /** 释放系统预启动3.0生成的 LauncherThumbSurface；没有则空操作。 */
    private static void releasePrestartThumb() {
        if (!sThumbTried) {
            sThumbTried = true;
            try {
                Class<?> c = Class.forName(
                        "com.android.launcher3.anim.ThumbSurfaceControlUtils", false, sCl);
                sThumbGetter = c.getMethod("getSAppThumbSurfaceControl");
                sThumbRelease = c.getMethod("forceReleaseThumbSurfaceIfNeeded");
                sThumbRelease.setAccessible(true);
            } catch (Throwable ignored) {
            }
        }
        if (sThumbGetter == null || sThumbRelease == null) return;
        try {
            if (sThumbGetter.invoke(null) != null) sThumbRelease.invoke(null);
        } catch (Throwable ignored) {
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
        } catch (Throwable ignored) {}
        return null;
    }

    private static void attach(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (app != null) sApp = app;
        refresh();
    }

    private static boolean isOn() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - sCheckedAt > 400L) refresh();
        return sEnabled;
    }

    private static void refresh() {
        sCheckedAt = android.os.SystemClock.uptimeMillis();
        Context ctx = appContext();
        if (ctx == null) return;
        try {
            sEnabled = Settings.Global.getInt(ctx.getContentResolver(), Const.K_DESKTOP_APP_TILT, 0) != 0;
        } catch (Throwable ignored) {
            sEnabled = false;
        }
        try {
            int pct = Settings.Global.getInt(ctx.getContentResolver(), Const.K_DESKTOP_APP_TILT_STRENGTH, 100);
            if (pct < 0) pct = 0;
            else if (pct > 200) pct = 200;
            sStrengthK = pct / 100f;
        } catch (Throwable ignored) {
            sStrengthK = 1f;
        }
    }

    private static int screenWidth() {
        int w = sScreenW;
        if (w > 0) return w;
        try {
            Context ctx = appContext();
            if (ctx != null) {
                w = ctx.getResources().getDisplayMetrics().widthPixels;
                sScreenW = w;
            }
        } catch (Throwable ignored) {}
        return w;
    }

    private static String round(float v) {
        return String.valueOf(Math.round(v * 100f) / 100f);
    }

    private static void err(String where, Throwable t) {
        if (sErrLogs.incrementAndGet() <= 5) log(where + " err: " + t);
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + msg);
    }
}
