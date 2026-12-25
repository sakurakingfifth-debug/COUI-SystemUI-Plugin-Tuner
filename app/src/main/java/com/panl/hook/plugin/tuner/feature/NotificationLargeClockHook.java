package com.panl.hook.plugin.tuner.feature;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import immo.controlcentre.ControlCentreModule;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 原生通知中心的大时钟版式：保留原生字体、字重、颜色和材质，只改变版式。
 *
 * <p>51.68：竖屏下拉时不再先显示原生小号页脚时间，而是把实时玻璃大钟放在 SystemUI 根层直接
 * 接替桌面大钟的位置（实测同尺寸、仅低56px），随后随手势缓缓上提56px到位，行程中只有轻微
 * 呼吸收缩并保持不透明；布局让位/日期归中采用独立的平滑曲线，形成克制分层动效。退出沿原路
 * 落回桌面钟位置才淡出。叠层不跟随拖动容器的缩放/裁剪，横向切页时跟随通知页位移并保留同一
 * 实例。横屏、锁屏、息屏和控制中心独占页面时恢复系统原生时钟与布局。</p>
 *
 * <p>日期移到屏幕中轴并下放到时钟上方；运营商/状态图标行通过它未被系统动画的父容器
 * 下移；通知栈使用自己的 ConstraintLayout 参数改高度和 topMargin，让完整视口位于时钟
 * 下方。这里刻意不写 {@code translationY} 到头部控件或通知栈：ColorOS 每帧会动画这两个
 * 属性，定时抢回会造成整体闪烁。所有改动都可还原，且通过 ContentObserver 即时开关，
 * 不需要重启 SystemUI。锁屏时临时还原原生样式，解锁后自动应用。</p>
 */
public final class NotificationLargeClockHook {
    public static final String K_LARGE_CLOCK = "fct_cc_large_clock";
    private static final String OLD_KEY = "fct_cc_glass_clock";
    private static final String TAG = "[FCT-LargeClock] ";

    /** 展开稳定态的基准缩放；手势中会叠加极小的呼吸收缩，最终回到1。 */
    private static final float OVERLAY_SCALE_X = 1f;
    private static final float OVERLAY_SCALE_Y = 1f;
    /** ColorOS 17 展开通知中心的原生时钟 scale；收起时为 1，展开时弹簧稳定在 2.8。 */
    private static final float NATIVE_OPEN_SCALE = 2.8f;
    /**
     * 展开稳定态顶部位置：根层水平居中1052px容器，即屏幕 x=110（与桌面时钟插件同x），顶部190px，
     * 使可见数字落在通知页大时钟区域（约 y=380–1025）。手势首尾在这个基础上向下偏移56px，
     * 与原生桌面大钟完全重合，再上提到本位。
     */
    private static final int OVERLAY_TOP_PX = 190;
    /** 日期在原原生坐标基础上居中并下移。 */
    private static final int DATE_DOWN_PX = 120;
    /**
     * 移动 OplusQuickStatusBarHeader 的父容器（header_container），把运营商/状态图标行放到页面顶部。
     * 展开稳定时原生 header 顶部在屏幕 y≈325；位移 -257px 后整行视图落在 y≈68–159，实机可见的
     * 文字/图标像素约 y≈91–133。它居中于顶部留白与日期之间：距屏幕顶端约91px，距日期可见顶部
     * (y≈221)约88px，左右可见留白约88/93px；日期(y≈216–265)、大时钟和通知列表位置均保持原值。
     */
    private static final int INFO_SHIFT_Y_PX = -257;
    /** 通知栈顶部让位；其高度同步缩短，底部仍落在原来的 y=2604。 */
    private static final int LIST_DOWN_PX = 737;
    /**
     * 通知滚动层的固定 GPU 渐隐遮罩（局部坐标，px）：正常首行顶部约 y=473，大时钟可见笔画
     * 最低约屏幕 y=1026（对应列表局部 y≈289），状态行最低约 y=1111（局部≈374）。
     * 在局部 y=380–470 之间平滑淡出，470 以上保持完全不透明；由绘制层统一遮罩所有子视图，
     * 不修改任何通知行属性、不改变布局和触摸。
     */
    private static final String NOTIFICATION_MASK_SHADER =
            "uniform shader content;\n"
            + "half4 main(float2 coord) {\n"
            + "    half4 c = content.eval(coord);\n"
            + "    float t = clamp((coord.y - 380.0) / 90.0, 0.0, 1.0);\n"
            + "    t = t * t * (3.0 - 2.0 * t);\n"
            + "    return c * half(t);\n"
            + "}\n";

    private static final Map<TextView, Saved> SAVED =
            Collections.synchronizedMap(new WeakHashMap<TextView, Saved>());
    private static final Map<TextView, DateSaved> DATE_SAVED =
            Collections.synchronizedMap(new WeakHashMap<TextView, DateSaved>());
    private static volatile WeakReference<TextView> sClock;
    private static volatile WeakReference<TextView> sDate;
    private static volatile ContentObserver sObserver;
    /** 屏幕已关闭/正在进入锁屏；置位后所有绘制入口都先停掉大时钟，直到真正解锁。 */
    private static volatile boolean sScreenSuppressed;
    private static final BroadcastReceiver POWER_RECEIVER = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                sScreenSuppressed = true;
                hideImmediately();
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                // 只在系统确认用户已真正解锁后解除抑制；SCREEN_ON 本身可能仍停在锁屏/AOD。
                sScreenSuppressed = false;
                wakeKeeper();
            }
        }
    };
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /**
     * 实测桌面原生大号玻璃时钟与通知栏稳定叠层同尺寸、同水平位置，仅垂直低56px。
     * 下拉开始时叠层先在这56px处与桌面钟无缝接管，再随展开缓缓上提到位；退出沿原路落回。
     */
    private static final float DESKTOP_CLOCK_OFFSET_Y = 56f;
    /** 上提途中极轻的收缩再回弹（最多2.2%），给玻璃一点呼吸感，不做夸张弹跳。 */
    private static final float GLASS_LIFT_BREATH = 0.022f;
    /** 完全收起时极小预热透明度：让实时 backdrop 在下次手势前已就绪，避免首帧黑块。 */
    private static final float GLASS_WARM_ALPHA = 0.002f;
    /** 手势开始后的首段缓起时长：给实时 backdrop 连续预热数帧，并让整组动画有柔和入场。 */
    private static final long GLASS_REVEAL_MS = 140L;

    private static final Runnable KEEPER = new Runnable() {
        @Override public void run() {
            TextView tv = sClock == null ? null : sClock.get();
            if (tv == null) return;
            Context c = tv.getContext();
            if (!enabled(c)) return;
            try {
                TextView date = sDate == null ? null : sDate.get();
                if (!isClockHidden(c)) {
                    apply(tv);
                    if (date != null) applyDate(date);
                } else {
                    restore(tv);
                    if (date != null) restoreDate(date);
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + "keeper failed: " + t);
            } finally {
                // 先移除自己可能残留的回调，再排下一次；绝不叠加定时器，异常也不让同步停止。
                MAIN.removeCallbacks(this);
                if (enabled(c)) MAIN.postDelayed(this, 250L);
            }
        }
    };

    private NotificationLargeClockHook() {
    }

    public static void install(ClassLoader cl) {
        try {
            XposedBridge.hookAllMethods(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof TextView)) return;
                    TextView tv = (TextView) param.thisObject;
                    try {
                        if (tv.getId() == View.NO_ID) return;
                        String name = tv.getResources().getResourceEntryName(tv.getId());
                        if ("oplus_date".equals(name)) {
                            sDate = new WeakReference<>(tv);
                            ensureObserver(tv.getContext());
                            tv.post(NotificationLargeClockHook::refresh);
                        } else if ("qs_footer_clock".equals(name)) {
                            TextView old = sClock == null ? null : sClock.get();
                            if (old != null && old != tv) restore(old);
                            sClock = new WeakReference<>(tv);
                            ensureObserver(tv.getContext());
                            tv.post(NotificationLargeClockHook::refresh);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.log(TAG + "hook installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "install failed: " + t);
        }
    }

    private static boolean enabled(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), K_LARGE_CLOCK, 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isKeyguardLocked(Context c) {
        try {
            KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isInteractive(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isLandscape(Context c) {
        try {
            return c != null && c.getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 大时钟只在竖屏、屏幕点亮且锁屏已解除时允许存在；横屏始终使用系统原生时间样式。 */
    private static boolean isClockHidden(Context c) {
        if (isLandscape(c)) return true;
        boolean interactive = isInteractive(c);
        boolean keyguard = isKeyguardLocked(c);
        if (sScreenSuppressed) {
            if (interactive && !keyguard) {
                // 兜底：并非所有解锁路径都会把 USER_PRESENT 送到 SystemUI；只有系统同时确认
                // 屏幕已可交互且 Keyguard 真正解除，才允许恢复大时钟，避免在锁屏过渡中误显示。
                sScreenSuppressed = false;
            } else {
                return true;
            }
        }
        return !interactive || keyguard;
    }

    /** 屏幕关闭广播到达时同步还原，绝不等待 250ms Keeper；包含移除叠加层、恢复头部/列表/日期。 */
    private static void hideImmediately() {
        try {
            TextView tv = sClock == null ? null : sClock.get();
            if (tv != null) restore(tv);
            TextView date = sDate == null ? null : sDate.get();
            if (date != null) restoreDate(date);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hide failed: " + t);
        }
    }

    private static void wakeKeeper() {
        TextView tv = sClock == null ? null : sClock.get();
        if (tv == null) return;
        Context c = tv.getContext();
        if (!enabled(c) || isClockHidden(c)) return;
        MAIN.removeCallbacks(KEEPER);
        MAIN.post(KEEPER);
    }

    /** 监听开关；写入后由当前 SystemUI 进程直接重排，不杀进程、不重启系统界面。 */
    private static void ensureObserver(Context context) {
        if (sObserver != null) return;
        synchronized (NotificationLargeClockHook.class) {
            if (sObserver != null) return;
            Context app = context.getApplicationContext();
            ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange, Uri uri) { refresh(); }
                @Override public void onChange(boolean selfChange) { refresh(); }
            };
            app.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(K_LARGE_CLOCK), false, observer);
            try {
                IntentFilter filter = new IntentFilter();
                filter.addAction(Intent.ACTION_SCREEN_OFF);
                filter.addAction(Intent.ACTION_USER_PRESENT);
                app.registerReceiver(POWER_RECEIVER, filter, null, MAIN, Context.RECEIVER_NOT_EXPORTED);
            } catch (Throwable t) {
                XposedBridge.log(TAG + "power receiver failed: " + t);
            }
            // 清理旧版试验键，避免遗留值影响判断。
            try { Settings.Global.putInt(app.getContentResolver(), OLD_KEY, 0); } catch (Throwable ignored) {}
            sObserver = observer;
        }
    }

    private static void refresh() {
        TextView tv = sClock == null ? null : sClock.get();
        try {
            Context c = tv != null ? tv.getContext()
                    : (sDate == null ? null : sDate.get() == null ? null : sDate.get().getContext());
            if (c == null) return;
            boolean on = enabled(c);
            boolean locked = isClockHidden(c);
            MAIN.removeCallbacks(KEEPER);
            if (on && tv != null) MAIN.postDelayed(KEEPER, 250L);
            boolean active = on && !locked && tv != null;
            if (tv != null) {
                if (active) apply(tv);
                else restore(tv);
            }
            TextView date = sDate == null ? null : sDate.get();
            if (date != null) {
                if (active) applyDate(date);
                else restoreDate(date);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "refresh failed: " + t);
        }
    }

    private static void apply(TextView source) {
        Context ctx = source.getContext();
        if (isClockHidden(ctx)) {
            restore(source);
            TextView date = sDate == null ? null : sDate.get();
            if (date != null) restoreDate(date);
            return;
        }
        if (source.getWidth() <= 0 || source.getHeight() <= 0) return;
        Saved s = SAVED.get(source);
        if (s == null) {
            s = new Saved(source);
            SAVED.put(source, s);
        }
        if (ensureOverlay(source, s) == null) return;
        syncOverlay(source, s);
        // 控制中心已真正遮住通知页时冻结通知页版式，不能把它的头部/列表偏移误用于磁贴页；
        // 但在横向分页手势中两页同时可见，叠层仍需保留并跟随通知页位移，绝不能退回小钟。
        boolean controlCenterMasking = ControlCentreModule.isControlCenterVisible()
                && ControlCentreModule.isControlCenterMaskingNotification();
        if (!controlCenterMasking) {
            syncNotificationSettingsButton(source, s);
            syncLayoutShifts(source, s);
        }
        // 启用后始终隐藏系统原生小号时间（不改它的字号/缩放/材质），避免下拉或退出时闪出
        // “先小后大”的另一套样式；玻璃大号字由 syncNativeMotion 只在整个通知页稳定后淡入。
        syncNativeMotion(source, s);
    }

    /**
     * 去掉通知页右上角原生的“打开通知与控制中心”圆形入口（settings_button）。只处理当前
     * 通知页自己的可见按钮并记住原始可见性；GONE 同时移除点击和焦点，不留透明热区。
     * 不删视图、不改布局参数，停用、锁屏还原或换绑时恢复；每帧绘制前同步，避免展开时闪回。
     */
    private static void syncNotificationSettingsButton(TextView source, Saved s) {
        View button = s.settingsButton;
        if (button == null) {
            View panel = findAncestor(source, "notification_panel");
            if (panel == null) return;
            button = findShownById(panel, resId(source, "settings_button"));
            if (button == null) return;
            s.settingsButton = button;
            s.settingsButtonVisibility = button.getVisibility();
        }
        if (button.getVisibility() != View.GONE) button.setVisibility(View.GONE);
    }

    /** 叠加层放在通知面板自己的 FrameLayout，而非 SystemUI 根窗口，避免盖到桌面/锁屏。 */
    private static View ensureOverlay(TextView source, Saved s) {
        // 放在 SystemUI 根层而不是 qs_frame：拖动时 qs_frame 及其动画子层高度/裁剪区还会变化，
        // 固定在根层的叠层只跟手势进度做透明度与轻微放大，不会被通知容器的底边截去半张钟。
        View host = source.getRootView();
        if (!(host instanceof ViewGroup)) return null;
        if (s.overlay != null && s.overlay.getParent() == host) return host;
        if (s.overlay != null) {
            ViewGroup oldParent = (ViewGroup) s.overlay.getParent();
            if (oldParent != null) oldParent.removeView(s.overlay);
            s.overlay = null;
        }
        GlassClockView big = new GlassClockView(source.getContext());
        big.setClockText(source.getText());
        // 根层的其它通知/面板子视图可能带 elevation；抬高层级确保玻璃大钟始终盖在通知卡片上方，
        // 否则下滑途中卡片会从大字中间透出。不可点击、无触摸，收起时只剩极低透明度的预热帧。
        big.setTranslationZ(1000f);
        big.setScaleX(OVERLAY_SCALE_X);
        big.setScaleY(OVERLAY_SCALE_Y);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                GlassClockView.layoutWidth(), GlassClockView.layoutHeight());
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.topMargin = OVERLAY_TOP_PX;
        ((ViewGroup) host).addView(big, lp);
        s.overlay = big;
        s.motionListener = new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                try {
                    syncNativeMotion(source, s);
                    syncDateMotion();
                    syncNotificationSettingsButton(source, s);
                } catch (Throwable ignored) {
                }
                return true;
            }
        };
        big.getViewTreeObserver().addOnPreDrawListener(s.motionListener);
        syncNativeMotion(source, s);
        return host;
    }

    private static void syncOverlay(TextView source, Saved s) {
        if (s.overlay == null) return;
        CharSequence now = source.getText();
        if (now != null) s.overlay.setClockText(now);
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value) || value < 0f) return 0f;
        if (value > 1f) return 1f;
        return value;
    }

    /** 0=完全收起，1=完全展开。ColorOS 把原生时钟从 scale 1 弹到 2.8，这里用其作为统一进度。 */
    private static float openProgress(TextView source) {
        float fraction = clamp01(source.getScaleX() / NATIVE_OPEN_SCALE);
        float closed = 1f / NATIVE_OPEN_SCALE;
        return clamp01((fraction - closed) / (1f - closed));
    }

    private static boolean isResource(View v, String name) {
        if (v == null || v.getId() == View.NO_ID) return false;
        try {
            return name.equals(v.getResources().getResourceEntryName(v.getId()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * simple_qs_footer 是 ColorOS 的弹簧容器：进入时会先向下过冲最多约 375px 再回弹。
     * 原生小号页头适合这段回弹，但巨大的叠加时钟若照搬，会在过冲阶段压到已经显示的通知卡片上。
     * 这里只读取它的位移用于抵消，不修改系统自身动画。
     */
    private static float footerSpring(TextView source) {
        View p = source == null ? null : source.getParent() instanceof View ? (View) source.getParent() : null;
        while (p != null) {
            if (isResource(p, "simple_qs_footer")) return p.getTranslationY();
            p = p.getParent() instanceof View ? (View) p.getParent() : null;
        }
        return 0f;
    }

    private static float smoothStep(float t) {
        t = clamp01(t);
        return t * t * (3f - 2f * t);
    }

    /** 下拉由缓起系数柔和显现，随后保持完整不透明；退出落回桌面钟原位后才淡出。 */
    private static float glassOverlayWeight(Saved s) {
        float t = s == null ? 0f : s.glassMix;
        float reveal = s == null ? 0f : smoothStep(s.reveal);
        // 展开初期由140ms缓起系数负责淡入；成形后直到退出末尾落回桌面原位都保持不透明，
        // 只在离桌面位置不到0.2px的最后2.5%行程淡出，避免半透明时把下方通知/图标透出来。
        return smoothStep(t / 0.025f) * reveal;
    }

    /** 0=完全原生位置，1=完全大号样式布局；驱动日期、状态行和通知列表的平滑让位。 */
    private static float glassEase(Saved s) {
        float t = s == null ? 0f : s.glassMix;
        return smoothStep(t / 0.74f);
    }

    /** 0=桌面大钟原位（低56px），1=通知栏稳定位置；比布局让位略慢，形成分层跟随。 */
    private static float glassLiftWeight(Saved s) {
        float t = s == null ? 0f : s.glassMix;
        return smoothStep(t / 0.86f);
    }

    /**
     * 让运营商/状态图标行稳定停在页面顶部，抵消 simple_qs_footer 展开弹簧与收起位移；
     * 只改 header_container 的 translationY，不触碰行内文字、图标或其它控件。
     */
    private static void syncHeaderMotion(TextView source, Saved s) {
        if (s.headerShiftTarget == null) return;
        // 控制中心与通知中心共用头部资源；进入控制中心磁贴页时必须撤回时钟版式的额外平移，
        // 让“无网络覆盖”/状态图标回到原生顶部位置，不能压在蓝牙、媒体等磁贴标题上。
        if (ControlCentreModule.isControlCenterForeground()) {
            resetHeaderShift(s);
            return;
        }
        View target = s.headerShiftTarget;
        float lift = 0f;
        View p = target.getParent() instanceof View ? (View) target.getParent() : null;
        for (int depth = 0; p != null && depth < 8; depth++) {
            if (isResource(p, "qs_frame")) break;
            lift += p.getTranslationY();
            p = p.getParent() instanceof View ? (View) p.getParent() : null;
        }
        float weight = glassEase(s);
        float desired = s.headerBaseY + (INFO_SHIFT_Y_PX - lift) * weight;
        if (target.getTranslationY() != desired) target.setTranslationY(desired);
    }

    private static void resetHeaderShift(Saved s) {
        View target = s == null ? null : s.headerShiftTarget;
        if (target != null && target.getTranslationY() != s.headerBaseY) {
            target.setTranslationY(s.headerBaseY);
        }
    }

    /**
     * 每帧绘制前推进玻璃大钟的显隐。开启期间系统原生小号页脚时间始终隐藏，下拉/退出时直接
     * 保持桌面的大号玻璃时钟视觉，绝不闪出小号白字。玻璃层挂在 SystemUI 根层，只按原生展开
     * 进度做透明度与轻微放大，不镜像会被拖动容器裁切的缩放/位移，因此下拉时直接就是完整大钟，
     * 退出时沿同一曲线淡出回到桌面大钟。横屏、锁屏或控制中心则立即恢复系统原生样式与布局。
     */
    private static void syncNativeMotion(TextView source, Saved s) {
        GlassClockView big = s.overlay;
        if (big == null) return;
        if (isClockHidden(source.getContext())) {
            restore(source);
            TextView date = sDate == null ? null : sDate.get();
            if (date != null) restoreDate(date);
            return;
        }
        // 直接连续读取原生展开进度，手势每移动一帧整组动画就前进/后退一帧：
        // 玻璃大字先在桌面大钟原位显现，再上提56px到位；状态行/日期/通知列表以不同斜率让位。
        float progress = openProgress(source);
        long now = SystemClock.uptimeMillis();
        long elapsed = s.lastFrameTime == 0L ? 0L : Math.max(0L, now - s.lastFrameTime);
        s.lastFrameTime = now;
        if (progress <= 0.0001f) {
            s.reveal = 0f;
            s.revealStart = 0L;
        } else if (s.revealStart == 0L) {
            s.revealStart = now;
            s.reveal = 0f;
        } else if (s.reveal < 1f) {
            s.reveal = clamp01(s.reveal + elapsed / (float) GLASS_REVEAL_MS);
        }
        // 缓起系数只作用于首段入场；退出时保持1，沿同一条几何曲线直接落回桌面钟原位。
        s.glassMix = progress * s.reveal;
        float overlayWeight = glassOverlayWeight(s);
        float layoutWeight = glassEase(s);
        float liftWeight = glassLiftWeight(s);
        float arc = (float) Math.sin(Math.PI * liftWeight);
        float scale = 1f - GLASS_LIFT_BREATH * arc;
        float lift = DESKTOP_CLOCK_OFFSET_Y * (1f - liftWeight);
        boolean controlCenterVisible = ControlCentreModule.isControlCenterVisible();
        boolean controlCenterMasking = controlCenterVisible
                && ControlCentreModule.isControlCenterMaskingNotification();
        float pageTx = controlCenterVisible ? ControlCentreModule.notificationPageTranslationX() : 0f;
        float visibleWeight = controlCenterMasking ? 0f : overlayWeight;
        if (big.getScaleX() != scale) big.setScaleX(scale);
        if (big.getScaleY() != scale) big.setScaleY(scale);
        if (big.getTranslationX() != pageTx) big.setTranslationX(pageTx);
        if (big.getTranslationY() != lift) big.setTranslationY(lift);
        // 收起时保留极小预热透明度，backdrop 在手势前就已完成首帧采样；实际可见度由曲线控制。
        float drawAlpha = Math.max(visibleWeight, GLASS_WARM_ALPHA);
        if (big.getAlpha() != drawAlpha) big.setAlpha(drawAlpha);
        if (source.getAlpha() != 0f) source.setAlpha(0f);
        if (source.getVisibility() != View.INVISIBLE) source.setVisibility(View.INVISIBLE);
        if (!controlCenterMasking) {
            syncHeaderMotion(source, s);
            syncScrollerMotion(s, layoutWeight);
        }
        boolean animating = visibleWeight > 0f || (progress > 0f && s.reveal < 1f);
        big.setLiveInvalidation(animating);
        if (animating || !s.backdropWarmed) {
            s.backdropWarmed = true;
            big.postInvalidateOnAnimation();
        }
    }

    /**
     * 通知子系统的头部和 NSSL 都带系统自有的 translationY 动画，直接写会在每个动画帧被覆盖。
     * 这里改为调整布局本身：头部的父容器平移；NSSL 在父 ConstraintLayout 中改高度和 topMargin。
     * 所有位置均可由原生布局稳定保持，Keeper 只是同步分钟文本与状态，不参与抢位置。
     */
    private static void syncLayoutShifts(TextView source, Saved s) {
        View root = source.getRootView();
        // 控制中心与通知中心各有一套相同 id 的头部；必须选当前真正 isShown 的那一套。
        // root.findViewById 会命中先出现的隐藏控制中心分支，手势展开后会漏移运营商/状态行。
        View clockContainer = findShownById(root, resId(source, "qs_clock_container"));
        View header = clockContainer == null ? null : clockContainer.getParent() instanceof View
                ? (View) clockContainer.getParent() : null;
        View headerTarget = header == null ? null : header.getParent() instanceof View
                ? (View) header.getParent() : header;
        if (headerTarget != null && headerTarget != s.headerShiftTarget) {
            // 面板重新创建/换绑父容器时重新取目标，避免把平移写在已经脱离的旧容器上。
            if (s.headerShiftTarget != null) s.headerShiftTarget.setTranslationY(s.headerBaseY);
            s.header = header;
            s.headerShiftTarget = headerTarget;
            s.headerBaseY = headerTarget.getTranslationY();
        }
        if (s.headerShiftTarget != null) {
            float desired = s.headerBaseY + INFO_SHIFT_Y_PX * glassEase(s);
            if (s.headerShiftTarget.getTranslationY() != desired) s.headerShiftTarget.setTranslationY(desired);
        }

        if (s.scroller == null) {
            View sc = root.findViewById(resId(source, "notification_stack_scroller"));
            if (sc == null) return;
            ViewGroup.LayoutParams lp = sc.getLayoutParams();
            if (!(lp instanceof ViewGroup.MarginLayoutParams)) return;
            int screenHeight = source.getResources().getDisplayMetrics().heightPixels;
            // 面板在收起/转场中会临时报告全屏高度；等打开后的真实视口高度稳定再改布局。
            if (sc.getHeight() <= 0 || sc.getHeight() >= screenHeight - 20) return;
            s.scroller = sc;
            s.scrollerBaseHeight = sc.getHeight();
            s.scrollerBaseTopMargin = ((ViewGroup.MarginLayoutParams) lp).topMargin;
            s.scrollerOriginalLpHeight = lp.height;
            s.notificationMaskEffect = createNotificationMaskEffect();
        }
        syncScrollerMotion(s, glassEase(s));
    }

    /**
     * 通知列表的让位布局也随交叉过渡逐帧变化：原生位置→大时钟下方，退出时反向回位。
     * 顶部渐隐遮罩只在大号样式完全到位时启用，原生阶段绝不改变通知列表的绘制。
     */
    private static void syncScrollerMotion(Saved s, float weight) {
        if (s.scroller == null) return;
        ViewGroup.LayoutParams lp = s.scroller.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            int down = Math.round(LIST_DOWN_PX * weight);
            int wantedHeight = s.scrollerBaseHeight - down;
            int wantedMargin = s.scrollerBaseTopMargin + down;
            if (lp.height != wantedHeight || mlp.topMargin != wantedMargin) {
                lp.height = wantedHeight;
                mlp.topMargin = wantedMargin;
                s.scroller.setLayoutParams(lp);
            }
        }
        if (weight >= 0.999f) {
            if (!s.maskApplied && s.notificationMaskEffect != null) {
                s.scroller.setRenderEffect(s.notificationMaskEffect);
                s.maskApplied = true;
            }
        } else if (s.maskApplied) {
            s.scroller.setRenderEffect(null);
            s.maskApplied = false;
        }
    }

    private static View findShownById(View root, int id) {
        if (id == View.NO_ID) return null;
        if (root.getId() == id && root.isShown()) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findShownById(group.getChildAt(i), id);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static RenderEffect createNotificationMaskEffect() {
        try {
            RuntimeShader shader = new RuntimeShader(NOTIFICATION_MASK_SHADER);
            return RenderEffect.createRuntimeShaderEffect(shader, "content");
        } catch (Throwable error) {
            XposedBridge.log(TAG + " notification mask unavailable: " + error);
            return null;
        }
    }

    private static void restore(TextView tv) {
        Saved s = SAVED.remove(tv);
        if (s == null) return;
        if (s.headerShiftTarget != null) s.headerShiftTarget.setTranslationY(s.headerBaseY);
        if (s.scroller != null) {
            ViewGroup.LayoutParams lp = s.scroller.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                lp.height = s.scrollerOriginalLpHeight;
                ((ViewGroup.MarginLayoutParams) lp).topMargin = s.scrollerBaseTopMargin;
                s.scroller.setLayoutParams(lp);
            }
            s.scroller.setRenderEffect(null);
        }
        if (s.settingsButton != null) s.settingsButton.setVisibility(s.settingsButtonVisibility);
        if (s.overlay != null) {
            if (s.motionListener != null) {
                ViewTreeObserver observer = s.overlay.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnPreDrawListener(s.motionListener);
                s.motionListener = null;
            }
            ViewGroup parent = (ViewGroup) s.overlay.getParent();
            if (parent != null) parent.removeView(s.overlay);
            s.overlay = null;
        }
        tv.setVisibility(s.visibility);
        tv.setAlpha(s.alpha);
        tv.requestLayout();
        tv.invalidate();
    }

    private static void applyDate(TextView date) {
        if (date.getWidth() <= 0 || date.getHeight() <= 0) return;
        DateSaved d = DATE_SAVED.get(date);
        if (d == null) {
            d = new DateSaved(date);
            DATE_SAVED.put(date, d);
        }
        TextView source = sClock == null ? null : sClock.get();
        float progress = source == null ? 1f : openProgress(source);
        // 仅在展开稳定时量取居中目标；过渡中父容器带弹簧位移，不能把瞬时位置当基准。
        // 控制中心页可见时父页面正在平移/淡出，更不能用当时位置重算固定坐标。
        if (!d.hasTarget && ControlCentreModule.isControlCenterVisible()) return;
        if (!d.hasTarget || (!ControlCentreModule.isControlCenterVisible()
                && progress >= 0.999f && Math.abs(footerSpring(source)) < 0.5f)) {
            int[] loc = new int[2];
            date.getLocationInWindow(loc);
            float currentTx = date.getTranslationX();
            float baseCenterX = loc[0] + date.getWidth() * 0.5f - currentTx;
            float screenCenter = date.getResources().getDisplayMetrics().widthPixels * 0.5f;
            d.targetTx = d.baseTranslationX + screenCenter - baseCenterX;
            d.targetTy = d.baseTranslationY + DATE_DOWN_PX;
            d.hasTarget = true;
        }
        syncDateMotion();
    }

    /** 日期跟着大时钟从原生紧凑位置滑到居中位，再随收起反向淡出；不中断 ColorOS 的进入/退出。 */
    private static void syncDateMotion() {
        TextView source = sClock == null ? null : sClock.get();
        TextView date = sDate == null ? null : sDate.get();
        if (source == null || date == null) return;
        if (isClockHidden(source.getContext())) return;
        DateSaved d = DATE_SAVED.get(date);
        if (d == null || !d.hasTarget) return;
        // 控制中心真正遮住通知页（静止在控制中心、纵向进入控制中心、遮罩淡出）时隐藏日期。
        // 横向切页时通知页仍完全不透明、只是平移，日期应保持可见。
        if (ControlCentreModule.isControlCenterMaskingNotification()) {
            d.hiddenForControlCenter = true;
            if (date.getAlpha() != 0f) date.setAlpha(0f);
            return;
        }
        if (d.hiddenForControlCenter) {
            date.setAlpha(d.baseAlpha);
            d.hiddenForControlCenter = false;
        }
        float weight = glassEase(SAVED.get(source));
        float mix = openProgress(source) * weight;
        float tx = d.baseTranslationX + (d.targetTx - d.baseTranslationX) * mix;
        float ty = d.baseTranslationY + (d.targetTy - d.baseTranslationY) * mix;
        ty -= footerSpring(source) * weight;
        if (ControlCentreModule.isControlCenterVisible()) {
            // 日期是独立定位层，不像大时钟那样天然位于通知页里。横向切页时通知页只是平移，
            // 这里叠加同一个通知页 translationX，让日期与大时钟共用同一段页面位移：返回时
            // 一起从左侧滑入，进入控制中心时一起向左滑出，落地后偏移归零、自然回到居中位置。
            tx += ControlCentreModule.notificationPageTranslationX() * weight;
        }
        if (date.getTranslationX() != tx) date.setTranslationX(tx);
        if (date.getTranslationY() != ty) date.setTranslationY(ty);
    }

    private static void restoreDate(TextView date) {
        DateSaved d = DATE_SAVED.remove(date);
        if (d == null) return;
        date.setTranslationX(d.baseTranslationX);
        date.setTranslationY(d.baseTranslationY);
        if (date.getAlpha() != d.baseAlpha) date.setAlpha(d.baseAlpha);
    }

    private static View findAncestor(View view, String resourceName) {
        View parent = view.getParent() instanceof View ? (View) view.getParent() : null;
        while (parent != null) {
            if (parent.getId() != View.NO_ID) {
                try {
                    if (resourceName.equals(parent.getResources().getResourceEntryName(parent.getId()))) {
                        return parent;
                    }
                } catch (Throwable ignored) {
                }
            }
            parent = parent.getParent() instanceof View ? (View) parent.getParent() : null;
        }
        return null;
    }

    private static int resId(View view, String name) {
        return view.getResources().getIdentifier(name, "id", "com.android.systemui");
    }

    private static final class DateSaved {
        final float baseTranslationX, baseTranslationY, baseAlpha;
        float targetTx, targetTy;
        boolean hasTarget;
        boolean hiddenForControlCenter;
        DateSaved(TextView tv) {
            baseTranslationX = tv.getTranslationX();
            baseTranslationY = tv.getTranslationY();
            baseAlpha = tv.getAlpha();
        }
    }

    private static final class Saved {
        final int visibility;
        final float alpha;
        GlassClockView overlay;
        ViewTreeObserver.OnPreDrawListener motionListener;
        View header;
        View headerShiftTarget;
        float headerBaseY;
        View scroller;
        int scrollerBaseHeight;
        int scrollerBaseTopMargin;
        int scrollerOriginalLpHeight;
        RenderEffect notificationMaskEffect;
        boolean maskApplied;
        View settingsButton;
        int settingsButtonVisibility;
        /** 原生展开进度（0收起→1展开），直接驱动玻璃大钟透明度、轻微放大及布局让位。 */
        float glassMix;
        boolean backdropWarmed;
        long lastFrameTime;
        long revealStart;
        float reveal;
        Saved(TextView tv) {
            visibility = tv.getVisibility();
            alpha = tv.getAlpha();
        }
    }
}
