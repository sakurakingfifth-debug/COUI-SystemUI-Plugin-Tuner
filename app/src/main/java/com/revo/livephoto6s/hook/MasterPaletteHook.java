package com.revo.livephoto6s.hook;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.RelativeLayout;

import java.lang.ref.WeakReference;

import com.panl.hook.plugin.tuner.Const;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 大师模式（相机内部模式名 "professional"）的「调色盘」入口。
 *
 * 现状（相机 7.013.72）：
 *   - 右侧按钮是 `mp.q0` 里的 MenuRightButton（字段 o，app:id/camera_menu_right_enter_button）。
 *   - 照片 / 人像 / 视频模式：图标是 filter_palette(0x7f080521)，点击走 ie.c0.t(3,...)，
 *     打开调色盘面板（e0 的 palette_menu_root）。
 *   - 大师模式：同一按钮被换成 master_effect_menu_icon(0x7f080777)，点击（xe.p.G3）会先
 *     tf.x.Z4(false) 收起滤镜/调色盘，再 xe.p.W3 打开「大师效果」面板
 *     （Pg("pref_master_effect_menu")），没有调色盘入口。
 *
 * 做法：检测到右侧按钮被设置成 master_effect_menu_icon 后，在它左侧（同一父容器，按
 * RelativeLayout 规则 LEFT_OF）加一个 ImageView 调色盘按钮；点击时调用
 * `tf.x.Z4(true)`（FilterPresenter 显示滤镜/调色盘面板；其内部按 key_support_palette 进入 palette 模式）。
 *
 * 开关：Settings.Global 的 fct_camera_palette_entry（默认 0 关，1 开）。
 * 调试日志 tag：MasterPalette。
 */
final class MasterPaletteHook {

    private static final String TAG = "MasterPalette";

    private static final String CLS_EFFECT_CONTAINER = "mp.q0";
    private static final String CLS_FILTER_PRESENTER = "tf.x";
    private static final String CLS_CAPTURE_PARAM_PRESENTER = "xe.p";
    private static final String CLS_FACE_BEAUTY_UI = "ie.c0";
    private static final String CLS_FILTER_MENU_VIEW = "com.oplus.camera.feature.filter.view.e0";
    private static final String CLS_MENU_RIGHT_BUTTON = "com.oplus.camera.ui.effectcontainer.MenuRightButton";
    private static final String CLS_ROTATE_ANIM_VIEW = "com.oplus.camera.coui.view.RotateAnimationView";

    /** res/drawable/master_effect_menu_icon（大师效果按钮图标，旧版/部分分支） */
    private static final int RES_MASTER_EFFECT_ICON = 0x7f080777;
    /** res/drawable/effect_style_entry_icon（本机 7.013.72 大师模式实测使用的右侧按钮图标） */
    private static final int RES_EFFECT_STYLE_ICON = 0x7f08049e;
    /** res/drawable/filter_palette（调色盘入口图标） */
    private static final int RES_FILTER_PALETTE = 0x7f080521;

    private static WeakReference<Object> sFilterPresenter = new WeakReference<Object>(null);
    private static WeakReference<Object> sEffectContainer = new WeakReference<Object>(null);
    private static WeakReference<Object> sFaceBeautyUi = new WeakReference<Object>(null);
    private static final java.util.ArrayList<View> sHiddenChrome = new java.util.ArrayList<View>();
    /** 与 sHiddenChrome 一一对应：记录隐藏前的原可见性，关闭调色盘时原样恢复。 */
    private static final java.util.ArrayList<Integer> sHiddenVisibility = new java.util.ArrayList<Integer>();
    private static volatile boolean sPaletteOpen = false;
    private static volatile long sBackClosedAt = -100000L;
    private static Object sBackCallback;
    private static WeakReference<android.app.Activity> sBackActivity =
            new WeakReference<android.app.Activity>(null);
    /** openPalette 发起后的一小段时间内，把 f4() 强制 true、x6("professional") 改成 "common" */
    private static volatile long sPaletteBypassAt = -100000L;
    private static WeakReference<ImageView> sPaletteBtn = new WeakReference<ImageView>(null);
    private static WeakReference<View> sRightBtn = new WeakReference<View>(null);

    private static int sLogAttach, sLogClick;
    private static int sLogDh, sLogSetImg, sLogRotL, sLogX9;
    private static int sLogZ4, sLogX6, sLogF4, sLogG3, sLogW3, sLogT, sLogPg, sLogL6;

    private MasterPaletteHook() {
    }

    static void install(ClassLoader cl) {
        hookActivityBack(cl);
        hookEffectContainer(cl);
        hookIconSetters(cl);
        hookFilterPresenter(cl);
        hookFilterMenuView(cl);
        hookCaptureParamPresenter(cl);
        hookFaceBeautyUi(cl);
        hookRightButtonVisibility(cl);
    }

    /** 相机 Activity 返回键：调色盘打开时只关调色盘，不让相机退到桌面。 */
    private static void hookActivityBack(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass("com.oplus.camera.Camera", cl);
            // 返回键在 onKeyUp(KEYCODE_BACK) 里被处理：调色盘打开时直接消费掉，不进后面的
            // super.onKeyUp / onBackPressed，否则相机也会一起退到后台。
            XposedHelpers.findAndHookMethod(c, "onKeyUp", int.class,
                    android.view.KeyEvent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int key = (Integer) param.args[0];
                                if (key == android.view.KeyEvent.KEYCODE_BACK && sPaletteOpen) {
                                    XposedBridge.log(TAG + ": onKeyUp BACK consumed");
                                    param.setResult(Boolean.TRUE);
                                    closePaletteFromBack();
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": onKeyUp hook error: " + t);
                            }
                        }
                    });
            try {
                XposedHelpers.findAndHookMethod(c, "onPause", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sPaletteOpen) {
                            try {
                                StackTraceElement[] st = new Throwable().getStackTrace();
                                StringBuilder sb = new StringBuilder("onPause while paletteOpen:");
                                for (int i = 0; i < Math.min(st.length, 14); i++) {
                                    sb.append("\n  ").append(st[i]);
                                }
                                XposedBridge.log(TAG + sb);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
            // 从 COUI 开关页切回相机时，立即按最新设置显示或隐藏入口。
            try {
                XposedHelpers.findAndHookMethod(c, "onResume", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        syncPaletteEntry();
                    }
                });
            } catch (Throwable ignored) {
            }
            // 兜底：某些路径直接调 onBackPressed
            XposedHelpers.findAndHookMethod(c, "onBackPressed", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        long now = android.os.SystemClock.uptimeMillis();
                        if (sPaletteOpen) {
                            XposedBridge.log(TAG + ": onBackPressed intercepted");
                            param.setResult(null);
                            closePaletteFromBack();
                            sBackClosedAt = now;
                        } else if (now - sBackClosedAt < 400L) {
                            param.setResult(null);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": back hook error: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w(TAG + ": hookActivityBack failed: " + t);
        }
    }

    private static android.app.Activity findActivity(android.content.Context ctx) {
        try {
            android.content.Context c = ctx;
            while (c instanceof android.content.ContextWrapper) {
                if (c instanceof android.app.Activity) {
                    return (android.app.Activity) c;
                }
                c = ((android.content.ContextWrapper) c).getBaseContext();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 注册系统返回回调（API 33+）：调色盘打开时优先拦截返回，只关调色盘。 */
    private static void registerBackCallback(View anyView) {
        try {
            if (Build.VERSION.SDK_INT < 33) {
                return;
            }
            unregisterBackCallback();
            android.app.Activity act = null;
            try {
                act = (android.app.Activity) anyView.getContext();
            } catch (Throwable ignored) {
            }
            if (!(act instanceof android.app.Activity)) {
                act = findActivity(anyView.getContext());
            }
            if (act == null) {
                XposedBridge.log(TAG + ": registerBackCallback: activity not found");
                return;
            }
            final android.app.Activity fa = act;
            android.window.OnBackInvokedCallback cb = new android.window.OnBackInvokedCallback() {
                @Override
                public void onBackInvoked() {
                    try {
                        XposedBridge.log(TAG + ": OnBackInvoked -> close palette");
                        closePaletteFromBack();
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": OnBackInvoked error: " + t);
                    }
                }
            };
            act.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb);
            sBackCallback = cb;
            sBackActivity = new WeakReference<android.app.Activity>(fa);
            XposedBridge.log(TAG + ": OnBackInvokedCallback registered");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": registerBackCallback failed: " + t);
        }
    }

    private static void unregisterBackCallback() {
        try {
            Object cb = sBackCallback;
            android.app.Activity act = sBackActivity.get();
            if (cb != null && act != null) {
                act.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                        (android.window.OnBackInvokedCallback) cb);
            }
        } catch (Throwable ignored) {
        }
        sBackCallback = null;
        sBackActivity = new WeakReference<android.app.Activity>(null);
    }

    private static void closePaletteFromBack() {
        if (!sPaletteOpen) {
            return;
        }
        sPaletteOpen = false;
        XposedBridge.log(TAG + ": back pressed -> close palette only");
        try {
            Object q0 = sEffectContainer.get();
            if (q0 != null) {
                XposedHelpers.callMethod(q0, "L6", "pref_palette_filter_menu", true, true);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": L6 failed: " + t);
        }
        try {
            Object e0 = getFilterMenuView();
            if (e0 != null) {
                XposedHelpers.callMethod(e0, "r3", new Runnable() {
                    @Override
                    public void run() {
                    }
                }, true);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": r3 failed: " + t);
        }
        restoreChrome("back");
    }

    private static Object getFilterMenuView() {
        try {
            Object fp = sFilterPresenter.get();
            if (fp == null) {
                return null;
            }
            Object vfl = XposedHelpers.getObjectField(fp, "I");
            return XposedHelpers.callMethod(vfl, "c");
        } catch (Throwable t) {
            return null;
        }
    }

    /* ============================================================ hooks */

    /** mp.q0：Dh/x9 设置右侧按钮图标；Pg/L6 展开收起菜单；a7 设置按钮点击监听。 */
    private static void hookEffectContainer(ClassLoader cl) {
        try {
            final Class<?> c = XposedHelpers.findClass(CLS_EFFECT_CONTAINER, cl);
            XposedHelpers.findAndHookMethod(c, "Dh", int.class, boolean.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int res = (Integer) param.args[0];
                        if (sLogDh < 60) {
                            sLogDh++;
                            XposedBridge.log(TAG + ": Dh res=0x" + Integer.toHexString(res));
                        }
                        sEffectContainer = new WeakReference<Object>(param.thisObject);
                        View right = rightOf(param.thisObject);
                        if (isMasterEffectIcon(res)) {
                            ensureForRight(right, "Dh");
                        } else {
                            onNonMasterIcon(right);
                        }
                    } catch (Throwable t) {
                        logOnce("Dh hook error: " + t);
                    }
                }
            });
            XposedHelpers.findAndHookMethod(c, "x9", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        int res = (Integer) param.args[0];
                        if (sLogX9 < 60) {
                            sLogX9++;
                            XposedBridge.log(TAG + ": x9 res=0x" + Integer.toHexString(res));
                        }
                        sEffectContainer = new WeakReference<Object>(param.thisObject);
                        if (isMasterEffectIcon(res)) {
                            ensureForRight(rightOf(param.thisObject), "x9");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedHelpers.findAndHookMethod(c, "Pg", String.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sLogPg < 30) {
                        sLogPg++;
                        XposedBridge.log(TAG + ": Pg key=" + param.args[0]);
                    }
                }
            });
            XposedHelpers.findAndHookMethod(c, "L6", String.class, boolean.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sLogL6 < 30) {
                                sLogL6++;
                                XposedBridge.log(TAG + ": L6 key=" + param.args[0]);
                            }
                        }
                    });
            XposedHelpers.findAndHookMethod(c, "a7", View.OnClickListener.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object l = param.args[0];
                        String ln = l == null ? "null" : l.getClass().getName();
                        if (sLogPg < 30) {
                            sLogPg++;
                            XposedBridge.log(TAG + ": a7 listener=" + ln);
                        }
                        // x3.u(this, 3) 点击后调用 xe.p.G3() —— 大师效果按钮的监听
                        if (ln.endsWith("x3.u")) {
                            sEffectContainer = new WeakReference<Object>(param.thisObject);
                            ensureForRight(rightOf(param.thisObject), "a7:x3.u");
                        } else if (ln.endsWith("ie.c0$d") || ln.endsWith("ie.c0$e")) {
                            // 照片/人像/视频模式：调色盘图标按钮的监听
                            onNonMasterIcon(rightOf(param.thisObject));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w(TAG + ": hookEffectContainer failed: " + t);
        }
    }

    /**
     * 其它可能设置按钮图标的入口：
     *   - MenuRightButton.setImageResource(int)
     *   - RotateAnimationView.L(int, boolean)（MenuRightButton 继承来的图标设置方法，Dh 内部实际调它）
     */
    private static void hookIconSetters(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_MENU_RIGHT_BUTTON, cl);
            XposedHelpers.findAndHookMethod(c, "setImageResource", int.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof View)) {
                            return;
                        }
                        View v = (View) param.thisObject;
                        int res = (Integer) param.args[0];
                        if (sLogSetImg < 60) {
                            sLogSetImg++;
                            XposedBridge.log(TAG + ": MenuRightButton.setImageResource res=0x"
                                    + Integer.toHexString(res) + " id=" + idName(v));
                        }
                        if (isMasterEffectIcon(res)) {
                            ensureForRight(v, "setImageResource");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w(TAG + ": hook MenuRightButton.setImageResource failed: " + t);
        }
        try {
            Class<?> c = XposedHelpers.findClass(CLS_ROTATE_ANIM_VIEW, cl);
            XposedHelpers.findAndHookMethod(c, "L", int.class, boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.thisObject instanceof View)) {
                            return;
                        }
                        View v = (View) param.thisObject;
                        int res = (Integer) param.args[0];
                        if (sLogRotL < 60) {
                            sLogRotL++;
                            XposedBridge.log(TAG + ": RotateAnimationView.L res=0x"
                                    + Integer.toHexString(res) + " cls="
                                    + v.getClass().getSimpleName() + " id=" + idName(v));
                        }
                        if (isMasterEffectIcon(res)) {
                            ensureForRight(v, "RotateAnimationView.L");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w(TAG + ": hook RotateAnimationView.L failed: " + t);
        }
    }

    /** tf.x（FilterPresenter）：构造时记下实例；Z4(boolean) 显示/收起调色盘面板。 */
    private static void hookFilterPresenter(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_FILTER_PRESENTER, cl);
            XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    sFilterPresenter = new WeakReference<Object>(param.thisObject);
                    XposedBridge.log(TAG + ": tf.x captured @" + System.identityHashCode(param.thisObject));
                }
            });
            try {
                XposedHelpers.findAndHookMethod(c, "f4", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (android.os.SystemClock.uptimeMillis() - sPaletteBypassAt < 1500L) {
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
            try {
                XposedHelpers.findAndHookMethod(c, "Y2", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        restoreChrome("tf.x.Y2");
                    }
                });
            } catch (Throwable ignored) {
            }
            XposedHelpers.findAndHookMethod(c, "Z4", boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    sFilterPresenter = new WeakReference<Object>(param.thisObject);
                    if (sLogZ4 < 40) {
                        sLogZ4++;
                        XposedBridge.log(TAG + ": tf.x.Z4(" + param.args[0] + ") @"
                                + System.identityHashCode(param.thisObject));
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w(TAG + ": hookFilterPresenter failed: " + t);
        }
    }

    /** e0.x6(String,boolean)：FilterEffectMenu 显示面板。 */
    private static void hookFilterMenuView(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_FILTER_MENU_VIEW, cl);
            try {
                XposedHelpers.findAndHookMethod(c, "r3", Runnable.class, boolean.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        restoreChrome("e0.r3");
                    }
                });
            } catch (Throwable ignored) {
            }
            XposedHelpers.findAndHookMethod(c, "x6", String.class, boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        boolean inWindow = android.os.SystemClock.uptimeMillis() - sPaletteBypassAt < 1500L;
                        if (inWindow && "professional".equals(param.args[0])) {
                            param.args[0] = "common";
                        }
                    } catch (Throwable ignored) {
                    }
                    if (sLogX6 < 40) {
                        sLogX6++;
                        XposedBridge.log(TAG + ": e0.x6(" + param.args[0] + "," + param.args[1] + ")");
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w(TAG + ": hookFilterMenuView failed: " + t);
        }
    }

    /** xe.p：f4 配置右侧按钮；G3 大师效果按钮点击；W3 打开大师效果面板。 */
    private static void hookCaptureParamPresenter(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_CAPTURE_PARAM_PRESENTER, cl);
            XposedHelpers.findAndHookMethod(c, "G3", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sLogG3 < 20) {
                        sLogG3++;
                        XposedBridge.log(TAG + ": xe.p.G3 (master effect clicked)");
                    }
                }
            });
            XposedHelpers.findAndHookMethod(c, "W3", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sLogW3 < 20) {
                        sLogW3++;
                        XposedBridge.log(TAG + ": xe.p.W3 (openBasicEffectMenu)");
                    }
                }
            });
            try {
                Class<?> b0 = XposedHelpers.findClass("com.oplus.camera.util.b0", cl);
                XposedHelpers.findAndHookMethod(c, "f4", b0, boolean.class, boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (sLogF4 < 40) {
                                    sLogF4++;
                                    XposedBridge.log(TAG + ": xe.p.f4(" + param.args[1] + ","
                                            + param.args[2] + ")");
                                }
                            }
                        });
            } catch (Throwable t) {
                XLog.w(TAG + ": hook xe.p.f4 failed: " + t);
            }
        } catch (Throwable t) {
            XLog.w(TAG + ": hookCaptureParamPresenter failed: " + t);
        }
    }

    /** ie.c0.t(int,...)：照片/人像模式下右侧按钮点击后的菜单打开。 */
    private static void hookFaceBeautyUi(ClassLoader cl) {
        try {
            final Class<?> c = XposedHelpers.findClass(CLS_FACE_BEAUTY_UI, cl);
            XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    sFaceBeautyUi = new WeakReference<Object>(param.thisObject);
                    XposedBridge.log(TAG + ": ie.c0 captured @" + System.identityHashCode(param.thisObject));
                }
            });
            XposedHelpers.findAndHookMethod(c, "t", int.class, boolean.class, boolean.class,
                    boolean.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sLogT < 30) {
                                sLogT++;
                                XposedBridge.log(TAG + ": ie.c0.t what=" + param.args[0]);
                            }
                        }
                    });
        } catch (Throwable t) {
            XLog.w(TAG + ": hookFaceBeautyUi failed: " + t);
        }
    }

    /** 右侧「大师效果」按钮隐显时，让调色盘入口跟着一起隐显。 */
    private static void hookRightButtonVisibility(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(CLS_MENU_RIGHT_BUTTON, cl);
            XposedHelpers.findAndHookMethod(c, "setVisibility", int.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        View right = sRightBtn.get();
                        if (right != null && right == param.thisObject) {
                            ImageView pb = sPaletteBtn.get();
                            if (pb != null) {
                                int vis = (Integer) param.args[0];
                                if (vis == View.VISIBLE && !enabled(right.getContext())) {
                                    vis = View.GONE;
                                }
                                pb.setVisibility(vis == View.VISIBLE ? View.VISIBLE : View.GONE);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            XLog.w(TAG + ": hookRightButtonVisibility failed: " + t);
        }
    }

    /* ======================================================== UI 注入 */

    private static boolean isMasterEffectIcon(int res) {
        return res == RES_MASTER_EFFECT_ICON || res == RES_EFFECT_STYLE_ICON;
    }

    private static View rightOf(Object container) {
        try {
            Object o = XposedHelpers.getObjectField(container, "o");
            return o instanceof View ? (View) o : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String idName(View v) {
        try {
            int id = v.getId();
            if (id == View.NO_ID) {
                return "NO_ID";
            }
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "0x" + Integer.toHexString(v.getId());
        }
    }

    private static void onNonMasterIcon(View right) {
        try {
            View tracked = sRightBtn.get();
            if (tracked != null && right != null && tracked == right) {
                hidePaletteButton();
            } else if (right == null) {
                hidePaletteButton();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean enabled(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_CAMERA_PALETTE, Const.DEF_CAMERA_PALETTE) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 设置页改开关后，相机回到前台时同步已有入口；关闭时顺带收起打开的调色盘。 */
    private static void syncPaletteEntry() {
        try {
            View right = sRightBtn.get();
            if (right == null || !right.isAttachedToWindow()) {
                if (sPaletteOpen) {
                    closePaletteFromBack();
                } else if (!sHiddenChrome.isEmpty()) {
                    restoreChrome("sync");
                }
                hidePaletteButton();
                return;
            }
            if (enabled(right.getContext())) {
                ensureForRight(right, "onResume");
            } else {
                if (sPaletteOpen) {
                    closePaletteFromBack();
                } else if (!sHiddenChrome.isEmpty()) {
                    restoreChrome("sync");
                }
                hidePaletteButton();
            }
        } catch (Throwable t) {
            logOnce("syncPaletteEntry error: " + t);
        }
    }

    private static void ensureForRight(final View right, String source) {
        try {
            if (right == null) {
                return;
            }
            sRightBtn = new WeakReference<View>(right);
            if (!enabled(right.getContext())) {
                hidePaletteButton();
                return;
            }
            ImageView old = sPaletteBtn.get();
            if (old != null && old.getParent() == right.getParent() && right.getParent() != null) {
                old.setVisibility(right.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
                return;
            }
            right.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        attachPaletteButton(right);
                    } catch (Throwable t) {
                        logOnce("attach failed: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            logOnce("ensureForRight error: " + t);
        }
    }

    private static void attachPaletteButton(final View right) {
        Context ctx = right.getContext();
        if (!enabled(ctx)) {
            hidePaletteButton();
            return;
        }
        ViewParent vp = right.getParent();
        if (!(vp instanceof ViewGroup)) {
            logOnce("attach: right button has no ViewGroup parent ("
                    + (vp == null ? "null" : vp.getClass().getName()) + ")");
            return;
        }
        ViewGroup parent = (ViewGroup) vp;
        ImageView old = sPaletteBtn.get();
        if (old != null && old.getParent() == parent) {
            old.setVisibility(right.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
            return;
        }
        ImageView btn = new ImageView(ctx);
        btn.setId(View.generateViewId());

        int res = RES_FILTER_PALETTE;
        try {
            int id = ctx.getResources().getIdentifier("filter_palette", "drawable", ctx.getPackageName());
            if (id != 0) {
                res = id;
            }
        } catch (Throwable ignored) {
        }
        btn.setImageResource(res);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        try {
            android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
            pill.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            pill.setColor(0x66000000);
            btn.setBackground(pill);
        } catch (Throwable ignored) {
        }
        try {
            int pad = (int) (4f * ctx.getResources().getDisplayMetrics().density + 0.5f);
            btn.setPadding(pad, pad, pad, pad);
        } catch (Throwable ignored) {
        }
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setContentDescription("调色盘");
        btn.setAlpha(right.getAlpha());

        ViewGroup.LayoutParams rlp = right.getLayoutParams();
        int w = rlp != null ? rlp.width : ViewGroup.LayoutParams.WRAP_CONTENT;
        int h = rlp != null ? rlp.height : ViewGroup.LayoutParams.WRAP_CONTENT;
        int rid = right.getId();
        if (rid == View.NO_ID) {
            rid = View.generateViewId();
            right.setId(rid);
        }
        ViewGroup.LayoutParams lp;
        float density = ctx.getResources().getDisplayMetrics().density;
        int gap = (int) (6f * density + 0.5f);
        if (rlp instanceof RelativeLayout.LayoutParams) {
            RelativeLayout.LayoutParams src = (RelativeLayout.LayoutParams) rlp;
            RelativeLayout.LayoutParams nlp = new RelativeLayout.LayoutParams(w, h);
            // 竖排在右侧「大师效果」按钮正上方（同右边缘、同尺寸），和照片模式右侧竖排图标一致
            nlp.bottomMargin = gap;
            nlp.addRule(RelativeLayout.ABOVE, rid);
            nlp.addRule(RelativeLayout.ALIGN_PARENT_END, RelativeLayout.TRUE);
            nlp.setMarginEnd(src.getMarginEnd());
            lp = nlp;
        } else if (rlp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams src = (ViewGroup.MarginLayoutParams) rlp;
            ViewGroup.MarginLayoutParams nlp = new ViewGroup.MarginLayoutParams(w, h);
            nlp.topMargin = src.topMargin;
            nlp.bottomMargin = src.bottomMargin;
            lp = nlp;
        } else {
            lp = new ViewGroup.LayoutParams(w, h);
        }

        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!enabled(v.getContext())) {
                    hidePaletteButton();
                    return;
                }
                openPalette(v);
            }
        });
        parent.addView(btn, lp);
        sPaletteBtn = new WeakReference<ImageView>(btn);
        sLogAttach++;
        XposedBridge.log(TAG + ": palette entry attached (#" + sLogAttach
                + ", parent=" + parent.getClass().getSimpleName()
                + ", right=" + idName(right) + ", res=0x" + Integer.toHexString(res) + ")");
    }

    private static void hidePaletteButton() {
        try {
            ImageView btn = sPaletteBtn.get();
            if (btn != null && btn.getVisibility() != View.GONE) {
                btn.setVisibility(View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    /* ======================================================= 打开调色盘 */

    private static void openPalette(View v) {
        if (!enabled(v.getContext())) {
            hidePaletteButton();
            return;
        }
        sLogClick++;
        XposedBridge.log(TAG + ": palette entry clicked (#" + sLogClick + ")");
        try {
            sPaletteBypassAt = android.os.SystemClock.uptimeMillis();
            // 先按照片模式的做法调一次 ie.c0.t(3)：它会做界面切换（隐藏快门/模式栏等）并触发
            // tf.x.Z4(false)；期间 hook 会把 tf.x.f4() 强制为 true、把 e0.x6 的
            // "professional" 换成 "common"，以便走调色盘显示分支而不是专业模式隐藏分支。
            Object fb = sFaceBeautyUi.get();
            if (fb != null) {
                try {
                    XposedHelpers.callMethod(fb, "t", 3, true, true, false);
                    XposedBridge.log(TAG + ": ie.c0.t(3) invoked");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": ie.c0.t(3) failed: " + t);
                }
            } else {
                XposedBridge.log(TAG + ": ie.c0 not captured");
            }
            // 再直接调一次 e0，保证调色盘面板一定显示（即使 t(3) 在专业模式下提前返回）
            Object fp = sFilterPresenter.get();
            if (fp == null) {
                XposedBridge.log(TAG + ": filter presenter (tf.x) not captured");
                return;
            }
            Object e0 = null;
            try {
                Object vfl = XposedHelpers.getObjectField(fp, "I"); // vf/l
                e0 = XposedHelpers.callMethod(vfl, "c");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": get e0 via tf.x.I.c failed: " + t);
            }
            // x6(mode) 内部：mode=="professional" 且 effect.style.support 为 true 时
            // 会主动隐藏调色盘面板（C/L setVisibility(8)）。传 "common" 走普通照片分支，
            // 即可显示 palette_menu_root / palette_value_panel。
            if (e0 != null) {
                XposedHelpers.callMethod(e0, "setPaletteMode", true);
                XposedHelpers.callMethod(e0, "x6", "common", false);
                XposedBridge.log(TAG + ": e0.setPaletteMode(true) + x6(common,false) invoked");
            } else {
                XposedBridge.log(TAG + ": e0 not available");
            }
            Object q0 = sEffectContainer.get();
            if (q0 != null) {
                XposedHelpers.callMethod(q0, "Pg", "pref_palette_filter_menu");
                XposedBridge.log(TAG + ": q0.Pg(pref_palette_filter_menu) invoked");
            }
            // 大师模式的顶端参数条(闪光/EV/JPG)、底部控制区(变焦/快门/AutoPro/模式栏/右侧按钮)
            // 不会随调色盘自动隐藏，这里手动隐藏，退出调色盘时由 e0.r3 / tf.x.Y2 恢复。
            hideMasterChrome(v);
            sPaletteOpen = true;
            registerBackCallback(v);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": openPalette failed: " + t);
            XposedBridge.log(t);
        }
    }

    private static void hideMasterChrome(View anyView) {
        try {
            View root = anyView.getRootView();
            if (root == null) {
                return;
            }
            String pkg = anyView.getContext().getPackageName();
            for (String name : new String[]{"zoom_seek_bar_container", "oplus_setting_bar",
                    "control_panel_layout", "camera_menu_left_enter_button",
                    "camera_menu_right_enter_button", "professional_mode_histogram",
                    "camera_screen_hint_panel"}) {
                int id = anyView.getResources().getIdentifier(name, "id", pkg);
                if (id == 0) {
                    XposedBridge.log(TAG + ": hide " + name + " id not found");
                    continue;
                }
                View v = root.findViewById(id);
                if (v != null && v.getVisibility() != View.GONE) {
                    int originalVisibility = v.getVisibility();
                    v.setVisibility(View.GONE);
                    if (!sHiddenChrome.contains(v)) {
                        sHiddenChrome.add(v);
                        sHiddenVisibility.add(originalVisibility);
                    }
                    XposedBridge.log(TAG + ": hidden " + name);
                }
            }
            ImageView pb = sPaletteBtn.get();
            if (pb != null && pb.getVisibility() != View.GONE) {
                pb.setVisibility(View.GONE);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": hideMasterChrome failed: " + t);
        }
    }

    private static void restoreChrome(String from) {
        try {
            boolean wasOpen = sPaletteOpen;
            sPaletteOpen = false;
            unregisterBackCallback();
            boolean hadHidden = !sHiddenChrome.isEmpty();
            for (int i = 0; i < sHiddenChrome.size(); i++) {
                View v = sHiddenChrome.get(i);
                if (v != null) {
                    int original = i < sHiddenVisibility.size()
                            ? sHiddenVisibility.get(i) : View.VISIBLE;
                    v.setVisibility(original);
                }
            }
            sHiddenChrome.clear();
            sHiddenVisibility.clear();
            ImageView pb = sPaletteBtn.get();
            if (pb != null) {
                View right = sRightBtn.get();
                if (right != null && right.isAttachedToWindow()
                        && right.getVisibility() == View.VISIBLE && enabled(right.getContext())) {
                    pb.setVisibility(View.VISIBLE);
                } else {
                    pb.setVisibility(View.GONE);
                }
            }
            if (wasOpen || hadHidden) {
                XposedBridge.log(TAG + ": chrome restored (" + from + ")");
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": restoreChrome failed: " + t);
        }
    }

    private static void logOnce(String msg) {
        if (sLogAttach < 100) {
            sLogAttach++;
            XposedBridge.log(TAG + ": " + msg);
        }
    }
}
