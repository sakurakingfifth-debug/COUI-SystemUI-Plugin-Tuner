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

    private static volatile Context sApp;
    private static volatile boolean sEnabled;
    private static volatile long sCheckedAt;
    private static volatile int sScreenW;
    private static final AtomicInteger sLogs = new AtomicInteger();
    private static final AtomicInteger sErrLogs = new AtomicInteger();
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
        boolean okO79 = false, okK79 = false, okOma = false;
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
        log("installed o79=" + okO79 + " k79=" + okK79 + " omaRadius=" + okOma);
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

    private static Method sSet4x4, sSetMatrix2d;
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
            }
        }
        log("4x4=" + (sSet4x4 != null) + " matrix2d=" + (sSetMatrix2d != null));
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

    /** oma.f(radius, weight, version)：4x4 路径下原厂 2D scale 归零，圆角按卡片 scale 同比例缩放以贴合屏幕观感。 */
    private static boolean hookOmaRadius(ClassLoader cl) throws Exception {
        final Class<?> c = load(cl, "oma");
        for (final Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals("f") || m.getParameterCount() != 3) continue;
            if (m.getParameterTypes()[0] != float.class) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        Spec s = TL.get();
                        if (s == null || s.scale <= 0f) return;
                        float radius = (Float) p.args[0];
                        p.args[0] = radius * Math.min(1f, s.scale);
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
        float small = 1f - Math.min(1f, Math.max(0f, s.scale));
        // 原生启动 scale≈0.175、关闭末端 scale≈0.12：映射为 1→0 的倾斜强度
        float tilt = Math.min(1.06f, small / 0.80f);
        if (tilt <= 0.025f) {
            // 动画收尾（卡片已铺满）仍走同一 4x4 通道写入原厂矩阵（等价恒等），避免残留上一帧透视
            return new Matrix(stock);
        }
        int screenW = screenWidth();
        if (screenW <= 0) screenW = 1272;
        float side = (screenW * 0.5f - card.centerX()) / (screenW * 0.40f);
        side = Math.max(-1f, Math.min(1f, side));
        // 顶部更近（宽）、底部后仰收窄：与参考视频一致，也让卡片底边不会提前盖住底部导航条。
        // w = 1 + z/D，RotX 正角让顶部(y<0)的 z<0（更近、放大），底部 z>0（更远、收窄）。
        float thetaX = (float) Math.toRadians(16.0f * tilt);
        float phiY = (float) Math.toRadians(-9.0f * tilt * side);
        float psiZ = (float) Math.toRadians(2.2f * tilt * side);
        float distance = screenW * 0.62f;
        float[] h = homography(card.centerX(), card.centerY(), thetaX, phiY, psiZ, distance);
        Matrix tiltM = new Matrix();
        tiltM.setValues(h);
        Matrix out = new Matrix(stock);
        out.postConcat(tiltM);
        if (sLogs.get() < 16) {
            int id = sLogs.incrementAndGet();
            log("#" + id + " " + s.type + " scale=" + round(s.scale) + " tilt=" + round(tilt)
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
