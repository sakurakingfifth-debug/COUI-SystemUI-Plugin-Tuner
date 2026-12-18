package com.panl.hook.plugin.tuner.legacy;

import android.content.ContentResolver;
import android.content.Context;
import android.app.KeyguardManager;
import android.graphics.Paint;
import android.os.SystemClock;
import android.provider.Settings;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 旧芯片专场：按需关闭 ColorOS 17 通知中心 / 控制中心的整窗平台高斯模糊与材质着色。
 *
 * <p>ColorOS 17 把通知页和控制中心放在同一个 NotificationShade 窗口里，共用
 * {@code PlatformBlurManagerImpl.isUnsupportBlur()} 作为平台高斯模糊的总闸门。
 * 这里只在这一个方法上追加判断：没有开启旧芯片开关时直接保留原结果；
 * 开启后只对当前正在展示的那一页返回“不支持模糊”，由系统原逻辑自行暂停
 * {@code Blur.pauseWindowBlur()}。不修改壁纸、卡片内容或系统文件。</p>
 *
 * <p>前两个开关按当前页控制整窗平台模糊；第三个开关关闭通知卡片/控制中心磁贴与
 * 滑块的逐组件模糊及取色材质，改用不透明中性灰底。材质样式在 SystemUI 启动时
 * 缓存，因此第三个开关切换后需重启 SystemUI 或手机生效。开关每次从 Settings.Global
 * 读取，缺省/读失败按关闭处理。三个键只在用户于「旧芯片专场」页面首次手动开启时
 * 才写入，之后正常记忆开/关状态。</p>
 */
public final class LegacyBlurHook {

    private static final String TAG = "FCT-LegacyBlur";
    private static final String CLS_PANEL =
            "com.oplus.systemui.separate.OplusSeparateNotificationAndQSExImpl";
    private static final String CLS_PLATFORM_BLUR =
            "com.oplus.systemui.panelanimation.platformblur.PlatformBlurManagerImpl";
    private static final String CLS_QS_HOST =
            "com.oplus.systemui.separate.OplusSeparateQSManager$SeparateQSHost";
    private static final String CLS_GAUSS_BLUR =
            "com.oplus.systemui.blur.GaussBlurUtils";
    private static final String CLS_FEATURE_OPTION =
            "com.oplusos.systemui.common.feature.NotificationFeatureOption";
    private static final String CLS_MATERIAL_COLOR_EX =
            "com.oplus.systemui.notification.row.material.NotificationMaterialColorExImpl";
    private static final String CLS_MIX_COLOR_TILE =
            "com.oplus.systemui.qs.base.res.drawable.MixColorTileDrawable";
    private static final String CLS_AUTO_BLUR_DRAWABLE =
            "com.oplusos.systemui.common.blurability.drawable.AutoBlurDrawable";

    private static final int MODE_UNKNOWN = 0;
    private static final int MODE_NOTIFICATION = 1;
    private static final int MODE_CONTROL_CENTER = 2;

    private static volatile int sPanelMode = MODE_UNKNOWN;
    private static volatile boolean sInstalled;
    private static volatile Field sContextField;
    private static volatile boolean sContextFieldFailed;
    private static volatile Field sGaussDisabledField;
    private static volatile boolean sGaussFieldLookupFailed;
    private static volatile boolean sOriginalGaussDisabled;

    private static volatile long sCfgAt = -10000L;
    private static volatile Context sCfgContext;
    private static volatile boolean sDisableNotification;
    private static volatile boolean sDisableControlCenter;
    private static volatile boolean sDisableMaterialTint;
    private static volatile boolean sDisableLockWidgetBlur;
    private static boolean sStaticBackgroundPreloadRequested;

    private static int sLogCount;
    private static int sLastDecision = Integer.MIN_VALUE;

    private LegacyBlurHook() {
    }

    /** 锁屏卡片对应的纯色：暖棕/鼠尾草绿，与原本的壁纸取色明度相近但不再实时采样。 */
    private static final int LOCK_CARD_WARM = 0xFF6B5A48;
    private static final int LOCK_CARD_GREEN_1 = 0xFF4F7F6F;
    private static final int LOCK_CARD_GREEN_2 = 0xFF4B7C6B;
    private static final int LOCK_CARD_WARM_2 = 0xFF6B5A48;
    private static final int LOCK_TORCH_SOLID = 0xFF3D4A48;
    private static final int LOCK_CAMERA_SOLID = 0xFF3F7767;

    private static boolean sWidgetsHookInstalled;
    private static boolean sBottomShortcutsHookInstalled;

    private static boolean isBlurBackground(android.view.View view) {
        android.graphics.drawable.Drawable bg = view.getBackground();
        return bg != null && "com.oplus.posteffect.BlurDrawable".equals(bg.getClass().getName());
    }

    private static android.graphics.drawable.Drawable solidDrawable(int color, float radiusPx, boolean oval) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(oval ? android.graphics.drawable.GradientDrawable.OVAL
                : android.graphics.drawable.GradientDrawable.RECTANGLE);
        g.setColor(color);
        if (!oval) g.setCornerRadius(radiusPx);
        return g;
    }

    /**
     * 锁屏时钟下的四个小组件由 KeyguardStyleWidget 承载，卡片根视图是 HAPJS 的
     * org.hapjs.card.support.d，背景为 com.oplus.posteffect.BlurDrawable（实时取景）。
     * 新开关开启时在该卡片绘制前换成圆角纯色，文字、图标、点击和日期/步数内容保持。
     * 用每个卡片在屏幕上的槽位选择原本对应的暖棕/绿色纯色；不改壁纸与其它锁屏元素。
     */
    public static void installKeyguardWidgets(ClassLoader cl) {
        if (sWidgetsHookInstalled) return;
        sWidgetsHookInstalled = true;
        try {
            Class<?> instant = Class.forName(
                    "com.oplus.keyguard.style.widgets.container.view.InstantCardView", false, cl);
            Method draw = declared(instant, "draw", android.graphics.Canvas.class);
            if (draw == null) {
                log("lockscreen widgets draw not found");
                return;
            }
            XposedBridge.hookMethod(draw, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!isLockWidgetBlurOff(applicationContext())) return;
                        replaceLockWidgetCardBackgrounds((android.view.View) param.thisObject);
                    } catch (Throwable t) {
                        log("lockscreen widget solid background failed: " + t);
                    }
                }
            });
            log("lockscreen widget hooks installed");
        } catch (Throwable t) {
            log("installKeyguardWidgets failed: " + t);
        }
    }

    private static void replaceLockWidgetCardBackgrounds(android.view.View root) {
        if (!(root instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup group = (android.view.ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            android.view.View child = group.getChildAt(i);
            if ("org.hapjs.card.support.d".equals(child.getClass().getName())
                    && isBlurBackground(child)) {
                int[] loc = new int[2];
                child.getLocationOnScreen(loc);
                int screenWidth = Math.max(1, child.getResources().getDisplayMetrics().widthPixels);
                int slot = Math.max(0, Math.min(3, loc[0] * 4 / screenWidth));
                int color;
                if (slot == 0) color = LOCK_CARD_WARM;
                else if (slot == 1) color = LOCK_CARD_GREEN_1;
                else if (slot == 2) color = LOCK_CARD_GREEN_2;
                else color = LOCK_CARD_WARM_2;
                float radius = 16.0f * child.getResources().getDisplayMetrics().density;
                child.setBackground(solidDrawable(color, radius, false));
                log("lockscreen widget card -> solid slot=" + slot
                        + " color=#" + Integer.toHexString(color));
            } else if (child instanceof android.view.ViewGroup) {
                replaceLockWidgetCardBackgrounds(child);
            }
        }
    }

    /**
     * 锁屏底部手电筒/相机快捷按钮由 KeyguardClockBase 的 OplusLaunchableImageView
     * 绘制，其 background 同样是 com.oplus.posteffect.BlurDrawable。仅处理
     * BottomAffordanceContainer 的两个直属图标，开启新开关后换成深灰/深绿纯色圆。
     */
    public static void installKeyguardBottomShortcuts(ClassLoader cl) {
        if (sBottomShortcutsHookInstalled) return;
        sBottomShortcutsHookInstalled = true;
        try {
            Class<?> launch = Class.forName(
                    "com.oplus.keyguard.ui.base.widget.OplusLaunchableImageView", false, cl);
            Method onDraw = declared(launch, "onDraw", android.graphics.Canvas.class);
            if (onDraw == null) {
                log("lockscreen shortcut onDraw not found");
                return;
            }
            XposedBridge.hookMethod(onDraw, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!isLockWidgetBlurOff(applicationContext())) return;
                        android.view.View v = (android.view.View) param.thisObject;
                        android.view.ViewParent parent = v.getParent();
                        if (parent == null || !"com.oplus.keyguard.ui.base.view.BottomAffordanceContainer"
                                .equals(parent.getClass().getName()) || !isBlurBackground(v)) {
                            return;
                        }
                        int[] loc = new int[2];
                        v.getLocationOnScreen(loc);
                        int screenWidth = Math.max(1, v.getResources().getDisplayMetrics().widthPixels);
                        boolean left = loc[0] < screenWidth / 2;
                        int color = left ? LOCK_TORCH_SOLID : LOCK_CAMERA_SOLID;
                        v.setBackground(solidDrawable(color, 0.0f, true));
                        log("lockscreen shortcut -> solid " + (left ? "left" : "right")
                                + " color=#" + Integer.toHexString(color));
                    } catch (Throwable t) {
                        log("lockscreen shortcut solid background failed: " + t);
                    }
                }
            });
            log("lockscreen shortcut hooks installed");
        } catch (Throwable t) {
            log("installKeyguardBottomShortcuts failed: " + t);
        }
    }

    public static void install(ClassLoader cl) {
        synchronized (LegacyBlurHook.class) {
            if (sInstalled) {
                return;
            }
        }
        int n = 0;
        n += hookFeatureOption(cl);
        n += hookPanelFractions(cl);
        n += hookQsManagerState(cl);
        n += hookLockscreenReset(cl);
        n += hookCarrierTextColor();
        n += hookGaussBlur(cl);
        n += hookMaterialColorSupport(cl);
        n += hookNotificationBlurType(cl);
        n += hookMixColorTile(cl);
        n += hookAutoBlurDrawable(cl);
        n += hookScrimFallback(cl);
        n += hookPlatformBlur(cl);
        if (n > 0) {
            synchronized (LegacyBlurHook.class) {
                sInstalled = true;
            }
        }
        log("installed hooks=" + n);
        try {
            // 通知/控制中心的静态壁纸底：启动后只在后台预渲染一次，展开时直接画 Bitmap。
            StaticWallpaperBackground.start(applicationContext());
        } catch (Throwable t) {
            log("static wallpaper pre-render start failed: " + t);
        }
    }

    /**
     * 记录当前展开的是通知页还是控制中心。
     * ColorOS 分开的通知/QS 动画分别通过这两个方法报告展开比例。
     */
    private static int hookPanelFractions(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Class.forName(CLS_PANEL, false, cl);
            Method notifyMethod = declared(c, "updateNotifyExpandFraction", float.class, boolean.class);
            if (notifyMethod != null) {
                XposedBridge.hookMethod(notifyMethod, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Float) {
                            onNotifyFraction((Float) param.args[0]);
                        }
                    }
                });
                n++;
            } else {
                log("updateNotifyExpandFraction not found");
            }
            Method qsMethod = declared(c, "updateQSExpandFraction",
                    float.class, float.class, float.class, boolean.class);
            if (qsMethod != null) {
                XposedBridge.hookMethod(qsMethod, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Float) {
                            onQsFraction((Float) param.args[0]);
                        }
                    }
                });
                n++;
            } else {
                log("updateQSExpandFraction not found");
            }
        } catch (Throwable t) {
            log("hookPanelFractions failed: " + t);
        }
        return n;
    }

    private static void onNotifyFraction(float fraction) {
        if (resetIfKeyguardLocked()) return;
        boolean showing = fraction > 0.01f;
        int old = sPanelMode;
        if (showing) {
            sPanelMode = MODE_NOTIFICATION;
        } else if (old == MODE_NOTIFICATION) {
            sPanelMode = MODE_UNKNOWN;
        }
        if (old != sPanelMode) {
            sCfgAt = -10000L;
            applyGaussField();
            log("panel " + modeName(old) + " -> " + modeName(sPanelMode)
                    + " notifyFraction=" + fraction);
        }
    }

    private static void onQsFraction(float fraction) {
        if (resetIfKeyguardLocked()) return;
        boolean showing = fraction > 0.01f;
        int old = sPanelMode;
        if (showing) {
            sPanelMode = MODE_CONTROL_CENTER;
        } else if (old == MODE_CONTROL_CENTER) {
            sPanelMode = MODE_UNKNOWN;
        }
        if (old != sPanelMode) {
            sCfgAt = -10000L;
            applyGaussField();
            log("panel " + modeName(old) + " -> " + modeName(sPanelMode)
                    + " qsFraction=" + fraction);
        }
    }

    /**
     * 控制中心的展开状态比窗口模糊恢复更早更新；用它提前识别当前页，避免等到
     * PlatformBlurManagerImpl 已经决定恢复模糊后才收到动画比例。
     */
    private static int hookQsManagerState(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> host = Class.forName(CLS_QS_HOST, false, cl);
            Method state = declared(host, "updateSeparateQSExpandState", boolean.class);
            if (state != null) {
                XposedBridge.hookMethod(state, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Boolean) {
                            onQsVisibility((Boolean) param.args[0]);
                        }
                    }
                });
                n++;
            } else {
                log("updateSeparateQSExpandState not found");
            }
            Method expansion = declared(host, "updateSeparateQSExpansion",
                    float.class, boolean.class, boolean.class, float.class);
            if (expansion != null) {
                XposedBridge.hookMethod(expansion, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Float) {
                            float f = (Float) param.args[0];
                            if (f > 0.01f) onQsFraction(f);
                        }
                    }
                });
                n++;
            }
        } catch (Throwable t) {
            log("hookQsManagerState failed: " + t);
        }
        return n;
    }

    private static void onQsVisibility(boolean visible) {
        if (resetIfKeyguardLocked()) return;
        int old = sPanelMode;
        if (visible) {
            sPanelMode = MODE_CONTROL_CENTER;
        } else if (old == MODE_CONTROL_CENTER) {
            sPanelMode = MODE_UNKNOWN;
        }
        if (old != sPanelMode) {
            sCfgAt = -10000L;
            applyGaussField();
            log("qsVisible=" + visible + " panel " + modeName(old) + " -> " + modeName(sPanelMode));
        }
    }

    private static volatile KeyguardManager sKeyguardManager;

    /** 锁屏/AOD 是系统高斯与壁纸的主场，旧芯片开关只允许干预解锁后的通知页/控制中心。 */
    private static boolean isKeyguardLocked(Context ctx) {
        if (ctx == null) return false;
        try {
            KeyguardManager km = sKeyguardManager;
            if (km == null) {
                km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
                sKeyguardManager = km;
            }
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 面板展开后直接熄屏/锁屏时，动画比例回调可能不再归零。这里把页面状态复位，
     * 恢复系统原始高斯字段；返回 true 表示当前是锁屏，调用方不得再记录页面状态。
     */
    private static boolean resetIfKeyguardLocked() {
        Context ctx = applicationContext();
        if (ctx == null || !isKeyguardLocked(ctx)) return false;
        int old = sPanelMode;
        sPanelMode = MODE_UNKNOWN;
        sCfgAt = -10000L;
        applyGaussField();
        if (old != MODE_UNKNOWN) {
            log("lockscreen: reset panel " + modeName(old) + " -> unknown");
        }
        return true;
    }

    /**
     * 有些离开面板的路径（熄屏、锁屏、AOD）不会调用面板比例回调。ScrimController
     * 每次进入锁屏/更新高斯状态都会走 handleGaussBlur；在它读取高斯字段前先复位，
     * 确保前两项/第三项都不会把解锁后的面板状态带到锁屏壁纸。
     */
    private static int hookLockscreenReset(ClassLoader cl) {
        try {
            Class<?> sc = Class.forName(
                    "com.oplus.systemui.statusbar.phone.ScrimControllerExImp", false, cl);
            Class<?> state = Class.forName(
                    "com.android.systemui.statusbar.phone.ScrimState", false, cl);
            Method m = declared(sc, "handleGaussBlur", state, boolean.class, float.class);
            if (m == null) {
                log("handleGaussBlur not found for lockscreen guard");
                return 0;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        resetIfKeyguardLocked();
                    } catch (Throwable t) {
                        log("lockscreen reset failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookLockscreenReset failed: " + t);
            return 0;
        }
    }

    /**
     * 一部分材质直接读取 NotificationFeatureOption.isGaussBlurDisabled 静态字段，
     * 不调用 GaussBlurUtils 方法。只在这些页展开且用户开启对应开关时把该字段置 true，
     * 离开面板恢复系统原值；不写盘、不修改系统 feature 数据库。
     */
    private static int hookFeatureOption(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> c = Class.forName(CLS_FEATURE_OPTION, false, cl);
            Field f = c.getDeclaredField("isGaussBlurDisabled");
            f.setAccessible(true);
            sGaussDisabledField = f;
            try {
                sOriginalGaussDisabled = f.getBoolean(null);
            } catch (Throwable ignored) {
            }
            Method load = declared(c, "loadAppFeature", Context.class);
            if (load != null) {
                XposedBridge.hookMethod(load, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            sOriginalGaussDisabled = f.getBoolean(null);
                            applyGaussField();
                        } catch (Throwable t) {
                            log("loadAppFeature hook failed: " + t);
                        }
                    }
                });
                n++;
            }
        } catch (Throwable t) {
            sGaussFieldLookupFailed = true;
            log("feature field unavailable: " + t);
        }
        return n;
    }

    private static void applyGaussField() {
        Field f = sGaussDisabledField;
        if (f == null || sGaussFieldLookupFailed) {
            return;
        }
        try {
            boolean want = sOriginalGaussDisabled;
            int mode = sPanelMode;
            if (!want) {
                Context ctx = applicationContext();
                if (ctx == null) {
                    return;
                }
                refreshFlags(ctx);
                // 第三项材质开关不再常驻修改这个全局字段：它也被锁屏/前景 Scrim 读取，
                // 常驻 true 会把锁屏高斯与壁纸一起压掉。通知卡的逐卡片模糊改由
                // hookNotificationBlurType 在 ViewBlurManager 处精确处理。
                if (isKeyguardLocked(ctx)) {
                    want = sOriginalGaussDisabled;
                } else if (mode == MODE_NOTIFICATION) {
                    want = sDisableNotification;
                } else if (mode == MODE_CONTROL_CENTER) {
                    want = sDisableControlCenter;
                }
            }
            boolean current = f.getBoolean(null);
            if (current != want) {
                f.setBoolean(null, want);
                log("gaussField override=" + want + " mode=" + modeName(mode));
            }
        } catch (Throwable t) {
            log("applyGaussField failed: " + t);
        }
    }

    /**
     * 不少通知卡片/控制中心材质在布局阶段直接询问 GaussBlurUtils；只拦
     * PlatformBlurManagerImpl 的最终判断会留下这些已创建的模糊层。
     * 这里按当前页同步同一判定，让它们一开始就走无高斯模糊分支。
     */
    private static int hookGaussBlur(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_GAUSS_BLUR, false, cl);
            Method m = declared(c, "isGaussBlurDisabled");
            if (m == null || m.getReturnType() != boolean.class) {
                log("GaussBlurUtils.isGaussBlurDisabled not found");
                return 0;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (Boolean.TRUE.equals(param.getResult())) {
                            return;
                        }
                        boolean suppressed = shouldSuppress(applicationContext());
                        if (suppressed) {
                            param.setResult(Boolean.TRUE);
                            reportDecision(sPanelMode, false, sDisableNotification,
                                    sDisableControlCenter, true);
                        }
                    } catch (Throwable t) {
                        log("GaussBlurUtils hook failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookGaussBlur failed: " + t);
            return 0;
        }
    }

    private static volatile Object sBlurTypeNon;
    private static volatile boolean sBlurTypeLookupFailed;
    private static volatile ClassLoader sHostClassLoader;

    /**
     * 第三项不再常驻把全局 isGaussBlurDisabled 置 true（锁屏 Scrim/壁纸也读它）。
     * 通知卡片自己的逐卡片高斯在 ViewBlurManager.decideBlurType 里单独关掉：
     * 只把返回类型降为 BlurTypeNon，不碰锁屏 Scrim、壁纸或控制中心其它 drawable。
     * 该开关本身要求重启 SystemUI，因此 Hook 安装后新建的卡片代理都会走此分支。
     */
    private static int hookNotificationBlurType(ClassLoader cl) {
        try {
            sHostClassLoader = cl;
            Class<?> vm = Class.forName(
                    "com.oplus.systemui.notification.blur.ViewBlurManager", false, cl);
            Method decide = vm.getDeclaredMethod("decideBlurType");
            XposedBridge.hookMethod(decide, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!isMaterialTintOff(applicationContext())) return;
                        Object non = blurTypeNon();
                        if (non != null) param.setResult(non);
                    } catch (Throwable t) {
                        log("notification blur type guard failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookNotificationBlurType failed: " + t);
            return 0;
        }
    }

    private static Object blurTypeNon() {
        Object value = sBlurTypeNon;
        if (value != null || sBlurTypeLookupFailed) return value;
        try {
            Class<?> c = Class.forName(
                    "com.oplusos.systemui.common.blurability.ViewBlurProxy$BlurType$BlurTypeNon",
                    false, sHostClassLoader);
            Field f = c.getDeclaredField("INSTANCE");
            f.setAccessible(true);
            value = f.get(null);
            sBlurTypeNon = value;
            return value;
        } catch (Throwable t) {
            sBlurTypeLookupFailed = true;
            log("BlurTypeNon unavailable: " + t);
            return null;
        }
    }

    private static int hookPlatformBlur(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_PLATFORM_BLUR, false, cl);
            Method m = declared(c, "isUnsupportBlur");
            if (m == null || m.getReturnType() != boolean.class) {
                log("isUnsupportBlur not found");
                return 0;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        boolean original = Boolean.TRUE.equals(param.getResult());
                        if (original) {
                            return;
                        }
                        boolean suppress = shouldSuppress(contextOf(param.thisObject));
                        if (suppress) {
                            param.setResult(Boolean.TRUE);
                        }
                        reportDecision(sPanelMode, original, sDisableNotification,
                                sDisableControlCenter, suppress);
                    } catch (Throwable t) {
                        log("isUnsupportBlur hook failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookPlatformBlur failed: " + t);
            return 0;
        }
    }

    /**
     * 通知卡片的半透明取色材质由 NotificationMaterialColorExImpl.isSupported 决定；
     * 关闭时让它返回 false，系统会把 MaterialColorMode 降为 NORMAL_DARK/NORMAL_LIGHT，
     * BlurMode 降为 NO_BLUR_*，卡片恢复普通纯色。该判定在启动/主题变化时也会被调用，
     * 因此不依赖当前页是否已经打开。
     */
    private static int hookMaterialColorSupport(ClassLoader cl) {
        int n = 0;
        try {
            Class<?> outer = Class.forName(CLS_MATERIAL_COLOR_EX, false, cl);
            n += hookIsSupported(outer);
            try {
                Class<?> companion = Class.forName(CLS_MATERIAL_COLOR_EX + "$Companion", false, cl);
                n += hookIsSupported(companion);
            } catch (Throwable t) {
                log("material companion unavailable: " + t);
            }
        } catch (Throwable t) {
            log("hookMaterialColorSupport failed: " + t);
        }
        return n;
    }

    private static int hookIsSupported(Class<?> c) {
        Method m = declared(c, "isSupported", Context.class);
        if (m == null || m.getReturnType() != boolean.class) {
            return 0;
        }
        XposedBridge.hookMethod(m, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    boolean original = Boolean.TRUE.equals(param.getResult());
                    Context ctx = null;
                    if (param.args != null) {
                        for (Object arg : param.args) {
                            if (arg instanceof Context) {
                                ctx = (Context) arg;
                                break;
                            }
                        }
                    }
                    if (ctx == null) ctx = applicationContext();
                    if (original && isMaterialTintOff(ctx)) {
                        param.setResult(Boolean.FALSE);
                        applyGaussField();
                        reportMaterialDecision(ctx, true);
                    }
                } catch (Throwable t) {
                    log("material isSupported hook failed: " + t);
                }
            }
        });
        return 1;
    }

    private static Paint sFlatTilePaint;

    /**
     * 控制中心磁贴不经过 NotificationMaterialColorExImpl，而是 MixColorTileDrawable
     * 直接用 ViewBlurProxy(BLUR_TYPE_PLATFORM_STATIC) 绘制逐磁贴的实时模糊/材质渐变。
     * 材质着色开关打开时完全跳过这个实时绘制，改用不透明的中性纯色重绘同一圆角路径：
     * 未开启磁贴为深灰，已开启磁贴为浅灰，保留图标/文字原有的深浅对比和点击状态。
     * 每次 draw 实时读开关，所以开启/关闭不需要重启 SystemUI。
     */
    private static int hookMixColorTile(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_MIX_COLOR_TILE, false, cl);
            Method draw = declared(c, "draw", android.graphics.Canvas.class);
            if (draw == null) return 0;
            XposedBridge.hookMethod(draw, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        // 第三项未开启时必须完全放行系统原绘制。下面 flatTileColor()
                        // 不读取开关；此前漏了本守卫，导致安装模块后即使所有旧芯片键
                        // 都缺失/为0，MixColorTileDrawable 仍被无条件替换成不透明纯灰。
                        if (!isMaterialTintOff(applicationContext())
                                || isKeyguardLocked(applicationContext())
                                || param.args == null || param.args.length < 1
                                || !(param.args[0] instanceof android.graphics.Canvas)) {
                            return;
                        }
                        android.graphics.Canvas canvas = (android.graphics.Canvas) param.args[0];
                        Object pathObj = XposedHelpers.callMethod(param.thisObject, "getPath");
                        if (!(pathObj instanceof android.graphics.Path)) {
                            return;
                        }
                        int color = flatTileColor(param.thisObject);
                        int alpha = (color >>> 24) & 0xff;
                        try {
                            Object drawableAlpha = XposedHelpers.callMethod(param.thisObject, "getAlpha");
                            if (drawableAlpha instanceof Integer) {
                                alpha = alpha * ((Integer) drawableAlpha) / 255;
                            }
                        } catch (Throwable ignored) {
                        }
                        if (alpha <= 0) {
                            param.setResult(null);
                            return;
                        }
                        Paint paint = sFlatTilePaint;
                        if (paint == null) {
                            paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
                            paint.setStyle(Paint.Style.FILL);
                            sFlatTilePaint = paint;
                        }
                        paint.setColor((alpha << 24) | (color & 0x00ffffff));
                        canvas.drawPath((android.graphics.Path) pathObj, paint);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("flat tile draw failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookMixColorTile failed: " + t);
            return 0;
        }
    }

    /**
     * 不读取壁纸或实时模糊像素：仅依据系统当前材质配置的明暗档位选不透明中性色。
     * 开启项系统原本使用浅色材质（topLayerColor 亮度高），未开启项使用深色。
     */
    private static int flatTileColor(Object drawable) {
        int topColor = 0;
        try {
            Object triple = XposedHelpers.getObjectField(drawable, "currentConfig");
            Object config = XposedHelpers.callMethod(triple, "getFirst");
            topColor = foregroundTopColor(config);
        } catch (Throwable ignored) {
        }
        return neutralColor(topColor);
    }

    private static int foregroundTopColor(Object blurMixConfig) {
        try {
            Object foreground = XposedHelpers.callMethod(blurMixConfig, "getForegroundShaderParam");
            Object top = XposedHelpers.callMethod(foreground, "getTopLayerColor");
            if (top instanceof Integer) return (Integer) top;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static int neutralColor(int topColor) {
        int r = (topColor >>> 16) & 0xff;
        int g = (topColor >>> 8) & 0xff;
        int b = topColor & 0xff;
        int luminance = (r * 299 + g * 587 + b * 114) / 1000;
        // 未激活材质在暗/亮主题下可能是 0x5A404040 或 0x80404040（alpha 不同但
        // RGB 都是深灰），不能按 alpha 判断；只有真正高亮的激活材质才用浅灰底。
        boolean light = luminance >= 150;
        return light ? 0xFFE2E2E2 : 0xFF2B2B2B;
    }

    private static int sCarrierTextId;
    private static boolean sCarrierLookupFailed;

    /**
     * 亮色主题的“无网络/运营商”小字原本是深色；材质关闭后底色改为高对比深灰，
     * 该副标题会变成深字配深底。仅对这个 qs_carrier_text 视图在开关开启时改用
     * 次级浅灰，主时钟、状态栏和其它页面完全不碰。
     */
    private static int hookCarrierTextColor() {
        try {
            XposedBridge.hookAllMethods(android.widget.TextView.class, "setTextColor",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof android.widget.TextView)) return;
                                android.widget.TextView tv = (android.widget.TextView) param.thisObject;
                                if (!isCarrierView(tv) || !isMaterialTintOff(applicationContext())) {
                                    return;
                                }
                                if (param.args != null && param.args.length == 1
                                        && param.args[0] instanceof Integer) {
                                    param.args[0] = 0xFFD4D4D4;
                                } else if (param.args != null && param.args.length == 1) {
                                    // setTextColor(ColorStateList)：跳回 int 重载并设置次级浅灰。
                                    param.setResult(null);
                                    tv.setTextColor(0xFFD4D4D4);
                                }
                            } catch (Throwable t) {
                                log("carrier color hook failed: " + t);
                            }
                        }
                    });
            return 1;
        } catch (Throwable t) {
            log("hookCarrierTextColor failed: " + t);
            return 0;
        }
    }

    private static boolean isCarrierView(android.view.View view) {
        if (view == null || view.getId() == 0) return false;
        if (sCarrierTextId == 0 && !sCarrierLookupFailed) {
            try {
                Context ctx = applicationContext();
                if (ctx == null) return false;
                sCarrierTextId = ctx.getResources().getIdentifier(
                        "qs_carrier_text", "id", "com.android.systemui");
                if (sCarrierTextId == 0) {
                    sCarrierLookupFailed = true;
                    return false;
                }
            } catch (Throwable t) {
                sCarrierLookupFailed = true;
                return false;
            }
        }
        return view.getId() == sCarrierTextId;
    }

    /**
     * 亮度/音量滑块直接创建 AutoBlurDrawable + ViewBlurProxy，不经过 MixColorTileDrawable。
     * 开关打开时在同一个 bounds/圆角内画不透明纯色：深色轨道用深灰，已填充/激活部分用浅灰；
     * 系统原有的进度裁剪、图标和文案仍由 seekbar 视图自己绘制。
     */
    /**
     * ColorOS 呼出/收起通知和控制中心时，ScrimControllerExImp.showBehindScrim(f) 把
     * QS 展开比例 f 同时传给 ViewBlurProxy.setBlurAmount(f)。原动态背景把 f 乘到
     * blurAlpha/半径上，所以从0逐渐显现，底层应用和面板一起完成过渡。
     * 静态背景必须沿用这个透明度；之前固定画255会使第一帧就整屏盖住原页面，
     * 看起来像瞬间切换、没有呼出动画。仍按 Drawable 自身 alpha 相乘，锁屏等其它状态不受影响。
     */
    private static int scrimBlurAlpha(android.graphics.drawable.Drawable d, Object proxy) {
        float amount = 1.0f;
        try {
            if (proxy != null) {
                Object v = XposedHelpers.callMethod(proxy, "getBlurAmount");
                if (v instanceof Number) amount = ((Number) v).floatValue();
            }
        } catch (Throwable ignored) {
            // 反射偶发失败时退回完整绘制，至少不改变已开启功能的稳定态外观。
        }
        if (Float.isNaN(amount) || Float.isInfinite(amount)) amount = 1.0f;
        amount = Math.max(0.0f, Math.min(1.0f, amount));
        int drawableAlpha = d == null ? 255 : d.getAlpha();
        if (drawableAlpha <= 0) return 0;
        return Math.round(amount * Math.min(255, drawableAlpha));
    }

    private static int hookAutoBlurDrawable(ClassLoader cl) {
        try {
            Class<?> c = Class.forName(CLS_AUTO_BLUR_DRAWABLE, false, cl);
            Method draw = declared(c, "draw", android.graphics.Canvas.class);
            if (draw == null) return 0;
            XposedBridge.hookMethod(draw, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!isMaterialTintOff(applicationContext())
                                || isKeyguardLocked(applicationContext())
                                || param.args == null || param.args.length < 1
                                || !(param.args[0] instanceof android.graphics.Canvas)
                                || !(param.thisObject instanceof android.graphics.drawable.Drawable)) {
                            return;
                        }
                        android.graphics.drawable.Drawable d =
                                (android.graphics.drawable.Drawable) param.thisObject;
                        android.graphics.Rect bounds = d.getBounds();
                        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
                            return;
                        }
                        Object proxy = XposedHelpers.callMethod(param.thisObject, "getViewBlurProxy");
                        Object owner = XposedHelpers.callMethod(proxy, "getView");
                        String ownerClass = owner == null ? "" : owner.getClass().getName();
                        if (ownerClass.equals("com.android.systemui.scrim.ScrimView")) {
                            // 第三项（或当前页对应的第一/第二项）覆盖这一页时，跳过系统
                            // AutoBlurDrawable 的实时背景，只画提前压暗+高斯的静态壁纸缓存。
                            // 锁屏必须原样 return（外层已有 keyguard 门禁），不碰壁纸/Scrim。
                            if (isPanelBackgroundReplaced(applicationContext())) {
                                Object scrimName = null;
                                try {
                                    scrimName = XposedHelpers.getObjectField(owner, "mScrimName");
                                } catch (Throwable ignored) {
                                }
                                if ("front_scrim".equals(scrimName)) {
                                    // behind_scrim 已画过同一张完全不透明的静态图；front_scrim
                                    // 若再铺一遍只是整屏重复填充。直接跳过这次动态 overlay，
                                    // 动画时每帧少一次 1440×3168 的位图采样/混合。
                                    param.setResult(null);
                                    return;
                                }
                                if (scrimName != null && !"behind_scrim".equals(scrimName)) {
                                    return;
                                }
                                Context bgCtx = applicationContext();
                                if (bgCtx != null) StaticWallpaperBackground.start(bgCtx);
                                int alpha = scrimBlurAlpha(d, proxy);
                                boolean drewBitmap = StaticWallpaperBackground.draw(
                                        (android.graphics.Canvas) param.args[0], bounds, d, alpha);
                                if (!drewBitmap) {
                                    Paint paint = sFlatTilePaint;
                                    if (paint == null) {
                                        paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
                                        paint.setStyle(Paint.Style.FILL);
                                        sFlatTilePaint = paint;
                                    }
                                    paint.setColor(0xFF1E1E1E);
                                    paint.setAlpha(alpha);
                                    ((android.graphics.Canvas) param.args[0]).drawRect(bounds, paint);
                                }
                                param.setResult(null);
                            }
                            return;
                        }
                        // 其它 AutoBlurDrawable（滑块、三个特殊小磁贴）仍只由第三项接管。
                        if (!isMaterialTintOff(applicationContext())) {
                            return;
                        }
                        boolean seekBar = ownerClass.contains("SeekBar");
                        // 还有三个没有走 MixColorTileDrawable 的旧式小磁贴，直接在
                        // ConstraintLayout 上挂 248×248 的 AutoBlurDrawable；只接纳这种
                        // 磁贴尺寸，绝不动 ScrimView 等全屏底面。
                        boolean smallTile = ownerClass.equals("androidx.constraintlayout.widget.ConstraintLayout")
                                && bounds.width() <= 400 && bounds.height() <= 400;
                        if (!seekBar && !smallTile) {
                            return;
                        }
                        Object config = XposedHelpers.callMethod(proxy, "getBlurConfig");
                        Object mix = XposedHelpers.callMethod(config, "getPlatformMixConfig");
                        int color = neutralColor(foregroundTopColor(mix));
                        int alpha = ((color >>> 24) & 0xff) * d.getAlpha() / 255;
                        if (alpha <= 0) {
                            param.setResult(null);
                            return;
                        }
                        float radius = Math.min(bounds.width(), bounds.height()) / 2.0f;
                        try {
                            Object radiusObj = XposedHelpers.callMethod(config, "getCornerRadius");
                            if (radiusObj instanceof Number) {
                                float configured = ((Number) radiusObj).floatValue();
                                if (configured > 0.0f) radius = configured;
                            }
                        } catch (Throwable ignored) {
                        }
                        Paint paint = sFlatTilePaint;
                        if (paint == null) {
                            paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
                            paint.setStyle(Paint.Style.FILL);
                            sFlatTilePaint = paint;
                        }
                        paint.setColor((alpha << 24) | (color & 0x00ffffff));
                        ((android.graphics.Canvas) param.args[0]).drawRoundRect(
                                new android.graphics.RectF(bounds), radius, radius, paint);
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("flat seekbar draw failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookAutoBlurDrawable failed: " + t);
            return 0;
        }
    }

    /**
     * 只开第一项（通知）或第二项（控制中心）、未开第三项材质总开关时，系统会先因
     * 平台模糊被禁用而把 ScrimView 换成普通回退绘制，不再调用 AutoBlurDrawable。
     * 这条路径在 ScrimView.onDraw 处直接画同一张静态壁纸缓存；只有当前展开页被
     * 对应旧芯片项接管且第三项未开时才介入，其它 Scrim 渐变/锁屏仍由原逻辑绘制。
     */
    private static int hookScrimFallback(ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.android.systemui.scrim.ScrimView", false, cl);
            Method onDraw = declared(c, "onDraw", android.graphics.Canvas.class);
            if (onDraw == null) {
                log("ScrimView.onDraw not found");
                return 0;
            }
            XposedBridge.hookMethod(onDraw, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Context ctx = applicationContext();
                        if (ctx == null || !isPageFallbackStaticOnly(ctx)
                                || param.args == null || param.args.length < 1
                                || !(param.args[0] instanceof android.graphics.Canvas)
                                || !(param.thisObject instanceof android.view.View)) {
                            return;
                        }
                        android.view.View v = (android.view.View) param.thisObject;
                        int w = v.getWidth();
                        int h = v.getHeight();
                        if (w <= 0 || h <= 0) return;
                        // 只替换原本走 AutoBlurDrawable 的 behind_scrim/front_scrim。
                        // notifications_scrim 的 NotificationBarDrawable 是状态栏/内容上方的
                        // 渐变遮罩，必须保留；把它也盖成整张静态图会抹掉部分磁贴的材质层。
                        Object dr = XposedHelpers.getObjectField(v, "mDrawable");
                        if (dr == null || !dr.getClass().getName().endsWith(".AutoBlurDrawable")) {
                            return;
                        }
                        Object scrimName = XposedHelpers.getObjectField(v, "mScrimName");
                        if ("front_scrim".equals(scrimName)) {
                            // 同 AutoBlurDrawable 路径：底图只在 behind_scrim 画一次，
                            // 上方原本的动态覆层直接跳过，不重复铺整屏位图。
                            param.setResult(null);
                            return;
                        }
                        if (!"behind_scrim".equals(scrimName)) return;
                        StaticWallpaperBackground.start(ctx);
                        android.graphics.drawable.Drawable drawable =
                                (android.graphics.drawable.Drawable) dr;
                        Object proxy = null;
                        try {
                            proxy = XposedHelpers.callMethod(drawable, "getViewBlurProxy");
                        } catch (Throwable ignored) {
                        }
                        int alpha = scrimBlurAlpha(drawable, proxy);
                        boolean drawn = StaticWallpaperBackground.draw(
                                (android.graphics.Canvas) param.args[0],
                                new android.graphics.Rect(0, 0, w, h), null, alpha);
                        if (drawn) {
                            // 跳过系统普通回退 Scrim 的绘制，避免在静态壁纸上再叠一层浅灰。
                            param.setResult(null);
                        }
                    } catch (Throwable t) {
                        log("static fallback scrim draw failed: " + t);
                    }
                }
            });
            return 1;
        } catch (Throwable t) {
            log("hookScrimFallback failed: " + t);
            return 0;
        }
    }

    private static boolean isPageFallbackStaticOnly(Context ctx) {
        refreshFlags(ctx);
        if (sDisableMaterialTint || isKeyguardLocked(ctx)) return false;
        if (sPanelMode == MODE_NOTIFICATION) return sDisableNotification;
        if (sPanelMode == MODE_CONTROL_CENTER) return sDisableControlCenter;
        return false;
    }

    /**
     * 通知/控制中心的整页背景是否由旧芯片选项接管：
     * 第一项只管通知页，第二项只管控制中心页，第三项材质总开关覆盖两页。
     * 离开对应展开页或锁屏时均返回 false，继续走系统原绘制。
     */
    private static boolean isPanelBackgroundReplaced(Context ctx) {
        if (ctx == null) return false;
        refreshFlags(ctx);
        if (isKeyguardLocked(ctx)) return false;
        if (sDisableMaterialTint) return sPanelMode != MODE_UNKNOWN;
        if (sPanelMode == MODE_NOTIFICATION) return sDisableNotification;
        if (sPanelMode == MODE_CONTROL_CENTER) return sDisableControlCenter;
        return false;
    }

    private static boolean isMaterialTintOff(Context ctx) {
        if (ctx == null) {
            return false;
        }
        refreshFlags(ctx);
        return sDisableMaterialTint;
    }

    private static void reportMaterialDecision(Context ctx, boolean disabled) {
        int sig = 64 | (disabled ? 1 : 0);
        if (sig == sLastDecision) return;
        sLastDecision = sig;
        log("materialColorSupport original=true disabled=" + disabled + " ctx=" + (ctx != null));
    }

    private static Context contextOf(Object manager) {
        if (manager == null) {
            return null;
        }
        Field f = sContextField;
        if (f == null && !sContextFieldFailed) {
            try {
                f = manager.getClass().getDeclaredField("context");
                f.setAccessible(true);
                sContextField = f;
            } catch (Throwable t) {
                sContextFieldFailed = true;
                log("context field unavailable: " + t);
                return null;
            }
        }
        if (f == null) {
            return null;
        }
        try {
            Object v = f.get(manager);
            return v instanceof Context ? (Context) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Context applicationContext() {
        Context ctx = sCfgContext;
        if (ctx != null) {
            return ctx;
        }
        try {
            ctx = AppCtx.current();
            if (ctx != null) {
                Context app = ctx.getApplicationContext();
                sCfgContext = app != null ? app : ctx;
                return sCfgContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 读取当前页与开关，并应用到所有高斯模糊消费者。 */
    private static boolean shouldSuppress(Context ctx) {
        if (ctx == null) {
            return false;
        }
        refreshFlags(ctx);
        if (isKeyguardLocked(ctx)) {
            return false;
        }
        boolean notif = sDisableNotification;
        boolean control = sDisableControlCenter;
        int mode = sPanelMode;
        if (sDisableMaterialTint && mode != MODE_UNKNOWN) {
            return true;
        }
        if (mode == MODE_NOTIFICATION) {
            return notif;
        }
        if (mode == MODE_CONTROL_CENTER) {
            return control;
        }
        return false;
    }

    private static void refreshFlags(Context ctx) {
        long now = SystemClock.elapsedRealtime();
        if (ctx == sCfgContext && now - sCfgAt >= 0 && now - sCfgAt < 250L) {
            return;
        }
        boolean notif = false;
        boolean control = false;
        try {
            ContentResolver cr = ctx.getContentResolver();
            notif = Settings.Global.getInt(cr, Const.K_OLDCHIP_NOTIFICATION_BLUR_OFF, 0) != 0;
            control = Settings.Global.getInt(cr, Const.K_OLDCHIP_CONTROL_CENTER_BLUR_OFF, 0) != 0;
            boolean material = Settings.Global.getInt(cr, Const.K_OLDCHIP_MATERIAL_TINT_OFF, 0) != 0;
            sDisableMaterialTint = material;
            boolean lockWidgets = Settings.Global.getInt(
                    cr, Const.K_OLDCHIP_LOCKSCREEN_WIDGET_BLUR_OFF, 0) != 0;
            sDisableLockWidgetBlur = lockWidgets;
        } catch (Throwable t) {
            notif = false;
            control = false;
            sDisableMaterialTint = false;
            sDisableLockWidgetBlur = false;
        }
        sDisableNotification = notif;
        sDisableControlCenter = control;
        sCfgContext = ctx;
        sCfgAt = now;
        // install() 时 SystemUI Application Context 尚未就绪；这里第一次拿到可用 Context
        // 就立刻让后台线程预渲染静态壁纸。之后用户展开通知/控制中心只命中现成缓存，
        // 不再在首次展开动画期间读壁纸、做高斯或分配位图。
        if (!sStaticBackgroundPreloadRequested) {
            sStaticBackgroundPreloadRequested = true;
            StaticWallpaperBackground.start(ctx);
        }
    }

    private static boolean isLockWidgetBlurOff(Context ctx) {
        if (ctx == null) return false;
        refreshFlags(ctx);
        return sDisableLockWidgetBlur;
    }

    private static void reportDecision(int mode, boolean original, boolean notif,
                                       boolean control, boolean suppress) {
        int sig = (mode << 5) | (original ? 16 : 0) | (notif ? 8 : 0)
                | (control ? 4 : 0) | (suppress ? 2 : 0);
        if (sig == sLastDecision) {
            return;
        }
        sLastDecision = sig;
        log("decision mode=" + modeName(mode) + " original=" + original
                + " notificationOff=" + notif + " controlCenterOff=" + control
                + " suppress=" + suppress);
    }

    private static Method declared(Class<?> c, String name, Class<?>... types) {
        try {
            return c.getDeclaredMethod(name, types);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String modeName(int mode) {
        if (mode == MODE_NOTIFICATION) {
            return "notification";
        }
        if (mode == MODE_CONTROL_CENTER) {
            return "controlCenter";
        }
        return "unknown";
    }

    private static synchronized void log(String msg) {
        if (sLogCount >= 80) {
            return;
        }
        sLogCount++;
        XposedBridge.log(TAG + ": " + msg);
    }
}
