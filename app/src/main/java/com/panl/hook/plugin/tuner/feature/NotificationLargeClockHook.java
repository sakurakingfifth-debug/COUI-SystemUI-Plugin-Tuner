package com.panl.hook.plugin.tuner.feature;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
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
 * <p>开启后在通知面板 {@code qs_frame} 内增加一个独立的大号时间 TextView，使用官方内嵌的
 * OPPO Sans 4.0、颜色沿用原生 {@code qs_footer_clock} 的白色并同步其分钟文本。原生时间只隐藏、
 * 着色器与材质不着色。ColorOS 仍在逐帧驱动原生时间的缩放/平移与页脚弹簧位移；独立大时钟
 * 在绘制前读取这些原生动画量并映射为自己的缩放、淡入淡出、平移和回弹，因此展开/退出跟手。</p>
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

    /**
     * 约 925×660 px 的居中大时钟：接近桌面“时钟插件”的 935×660 px 实测数字区，
     * 也符合样图中横跨屏幕的大号时间。字库使用随模块内嵌的官方 OPPO Sans 4.0
     * 可变字体（Light / wght 300），颜色仍取原生时间的白色；不引入玻璃、着色或阴影。
     */
    private static final float OVERLAY_TEXT_PX = 260f;
    private static final float OVERLAY_SCALE_X = 1.75f;
    private static final float OVERLAY_SCALE_Y = 3.38f;
    /** ColorOS 17 展开通知中心的原生时钟 scale；收起时为 1，展开时弹簧稳定在 2.8。 */
    private static final float NATIVE_OPEN_SCALE = 2.8f;
    private static final int OPPO_SANS_WEIGHT = 300;
    private static final String OPPO_SANS_ASSET = "fonts/oppo_sans_4_0_vf.ttf";
    private static final String MODULE_PACKAGE = "com.panl.hook.plugin.tuner";
    /** qs_frame 位于 x=56、宽1160；MATCH_PARENT+居中重力使文字自然居于屏幕中轴。 */
    private static final int OVERLAY_TOP_PX = 553;
    /** 日期在原原生坐标基础上居中并下移。 */
    private static final int DATE_DOWN_PX = 120;
    /** 移动 OplusQuickStatusBarHeader 的父容器，把运营商/状态图标行放到时钟下方。 */
    private static final int INFO_DOWN_PX = 720;
    /** 通知栈顶部让位；其高度同步缩短，底部仍落在原来的 y=2604。 */
    private static final int LIST_DOWN_PX = 737;
    /**
     * 通知顶部渐变淡出区（屏幕坐标，PLG110 实测）：大时钟可见笔画最低约 y=1026、
     * 状态行最低约 y=1111，正常首张通知顶部约 y=1210。取 1118–1208 作为 90px 渐隐带，
     * 完全展开时首行 alpha=1，上移时连续淡出，到 y=1118 已透明，不会碰到时钟或状态行。
     */
    private static final float NOTIFICATION_FADE_BOTTOM_PX = 1118f;
    private static final float NOTIFICATION_FADE_TOP_PX = 1208f;
    /** 向上拖动时淡出值只减不增；只有向下回落超过该距离才允许恢复亮度，过滤原生缩放的微幅回弹。 */
    private static final float FADE_RECOVERY_HYSTERESIS_PX = 3f;

    private static final Map<TextView, Saved> SAVED =
            Collections.synchronizedMap(new WeakHashMap<TextView, Saved>());
    private static final Map<TextView, DateSaved> DATE_SAVED =
            Collections.synchronizedMap(new WeakHashMap<TextView, DateSaved>());
    /** 正在顶部过渡带内淡出的通知行；只在 factor<1 时暂管其 alpha，离开过渡带即还原。 */
    private static final Map<View, FadeState> ROW_FADES = new WeakHashMap<>();
    private static volatile WeakReference<TextView> sClock;
    private static volatile WeakReference<TextView> sDate;
    private static volatile ContentObserver sObserver;
    private static volatile Typeface sClockTypeface;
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

    private static final Runnable KEEPER = new Runnable() {
        @Override public void run() {
            TextView tv = sClock == null ? null : sClock.get();
            if (tv == null) return;
            Context c = tv.getContext();
            if (!enabled(c)) return;
            try {
                if (isClockHidden(c)) {
                    restore(tv);
                    TextView date = sDate == null ? null : sDate.get();
                    if (date != null) restoreDate(date);
                } else {
                    apply(tv);
                    TextView date = sDate == null ? null : sDate.get();
                    if (date != null) applyDate(date);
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

    /** 大时钟只在屏幕点亮且锁屏已解除时允许存在；关屏/锁屏/解锁过渡中的任一时段都立即隐藏。 */
    private static boolean isClockHidden(Context c) {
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

    /**
     * 通知页向右过渡到控制中心的初期，控制中心页已开始显现，但原生时钟 scale 仍可能在 2.8 附近。
     * 自定义大时钟与日期属于通知页的叠加/改写层，不能跟着这段过渡留在控制中心上。
     * 一旦控制中心页可见就同步透明化；返回通知页后由正常绘制路径恢复各自的原生 alpha。
     */
    private static void hideClockLayerOnControlCenter(TextView source) {
        Saved s = SAVED.get(source);
        if (s != null && s.overlay != null && s.overlay.getAlpha() != 0f) s.overlay.setAlpha(0f);
        TextView date = sDate == null ? null : sDate.get();
        DateSaved d = date == null ? null : DATE_SAVED.get(date);
        if (d != null) {
            d.hiddenForControlCenter = true;
            if (date.getAlpha() != 0f) date.setAlpha(0f);
        }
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

    /**
     * 从模块 APK 的 assets 读取官方 OPPO Sans 4.0 可变字体，并用 wght=300 的 Light 实例。
     * SystemUI 的 Context 属于宿主，必须 createPackageContext 后才能打开模块自己的 AssetManager。
     * 字体文件按许可要求原样内嵌，不做子集化、改名或任何修改。
     */
    private static Typeface oppoSansTypeface(Context hostContext) {
        Typeface tf = sClockTypeface;
        if (tf != null) return tf;
        synchronized (NotificationLargeClockHook.class) {
            if (sClockTypeface != null) return sClockTypeface;
            try {
                Context module = hostContext.createPackageContext(
                        MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
                Typeface built = new Typeface.Builder(module.getAssets(), OPPO_SANS_ASSET)
                        .setWeight(OPPO_SANS_WEIGHT)
                        .setItalic(false)
                        .build();
                if (built == null) throw new IllegalStateException("Typeface.Builder returned null");
                sClockTypeface = built;
                return built;
            } catch (Throwable t) {
                XposedBridge.log(TAG + "OPPO Sans 4.0 load failed: " + t);
                return null;
            }
        }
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
            if (tv != null) {
                if (on && !locked) apply(tv);
                else restore(tv);
            }
            TextView date = sDate == null ? null : sDate.get();
            if (date != null) {
                if (on && !locked) applyDate(date);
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
        // 控制中心页一旦可见，绝不能再调用 syncLayoutShifts：切页动画中两套头部会改变可见性，
        // 若此时重新量取会把动画中的 translationY 误存为 base，并把控制中心原生头部也加上
        // +720 的时钟让位。这里只同步通知页已有叠层；等控制中心成为唯一前台页后把头部落回。
        if (ControlCentreModule.isControlCenterVisible()) {
            boolean masking = ControlCentreModule.isControlCenterMaskingNotification();
            if (masking) hideClockLayerOnControlCenter(source);
            Saved current = SAVED.get(source);
            if (masking && ControlCentreModule.isControlCenterForeground()) {
                resetHeaderShift(current);
                return;
            }
            // 仍在切页动画中：通知页的头部继续按原基准避让大时钟。进入时控制中心仍在遮蔽通知页，
            // 大时钟/日期透明化；返回时根页正在淡出或向右滑出，立即恢复叠层与日期让其随通知页过渡。
            // 两种情况都不触碰布局基准，也不在控制中心上创建新偏移。
            if (current != null) syncNativeMotion(source, current);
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
        // 隐藏原生时间，不修改它的字号、缩放、颜色或材质；系统动画即使重设属性也无虚影。
        if (source.getVisibility() != View.INVISIBLE) source.setVisibility(View.INVISIBLE);
        if (source.getAlpha() != 0f) source.setAlpha(0f);
        syncLayoutShifts(source, s);
        syncNativeMotion(source, s);
    }

    /** 叠加层放在通知面板自己的 FrameLayout，而非 SystemUI 根窗口，避免盖到桌面/锁屏。 */
    private static View ensureOverlay(TextView source, Saved s) {
        View host = findAncestor(source, "qs_frame");
        if (host == null || !(host instanceof ViewGroup)) return null;
        if (s.overlay != null && s.overlay.getParent() == host) return host;
        if (s.overlay != null) {
            ViewGroup oldParent = (ViewGroup) s.overlay.getParent();
            if (oldParent != null) oldParent.removeView(s.overlay);
            s.overlay = null;
        }
        TextView big = new TextView(source.getContext());
        big.setText(source.getText());
        big.setTextColor(source.getCurrentTextColor());
        Typeface oppo = oppoSansTypeface(source.getContext());
        big.setTypeface(oppo != null ? oppo : source.getTypeface());
        big.setPaintFlags((source.getPaintFlags() & (Paint.FAKE_BOLD_TEXT_FLAG | Paint.STRIKE_THRU_TEXT_FLAG)));
        big.setIncludeFontPadding(false);
        big.setGravity(Gravity.CENTER);
        big.setSingleLine(true);
        big.setClickable(false);
        big.setFocusable(false);
        big.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        big.setTextSize(TypedValue.COMPLEX_UNIT_PX, OVERLAY_TEXT_PX);
        big.setScaleX(OVERLAY_SCALE_X);
        big.setScaleY(OVERLAY_SCALE_Y);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.topMargin = OVERLAY_TOP_PX;
        ((ViewGroup) host).addView(big, lp);
        s.overlay = big;
        s.motionListener = new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                try {
                    syncNativeMotion(source, s);
                    syncDateMotion();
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
        TextView big = s.overlay;
        if (big == null) return;
        CharSequence now = source.getText();
        if (now != null && !now.toString().equals(big.getText().toString())) big.setText(now);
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

    /** 让运营商/状态图标行始终停在时钟下沿之外，不随大页脚的向下弹簧过冲进入通知卡片。 */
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
        float desired = s.headerBaseY + INFO_DOWN_PX - lift;
        if (target.getTranslationY() != desired) target.setTranslationY(desired);
    }

    private static void resetHeaderShift(Saved s) {
        View target = s == null ? null : s.headerShiftTarget;
        if (target != null && target.getTranslationY() != s.headerBaseY) {
            target.setTranslationY(s.headerBaseY);
        }
    }

    /**
     * 在每帧绘制前镜像 ColorOS 的原生过渡：源时钟 scale 1→2.8、translationY -87→0，
     * 页脚父容器 translationY -127→0 以及展开时的弹簧回弹。叠加层没有加入原生动画体系，
     * 但跟随这些公开 View 属性即可与系统逐帧同步，无需额外属性动画或定时器抢写。
     * 缩放用相对比例（以展开态2.8为1）保持大时钟的版式尺寸，并把缩小过程映射为淡出。
     */
    private static void syncNativeMotion(TextView source, Saved s) {
        TextView big = s.overlay;
        if (big == null) return;
        // 绘制前的最后一道同步闸门：即使广播尚未送达，锁屏/息屏的同一帧也先把大时钟透明化。
        if (isClockHidden(source.getContext())) {
            if (big.getAlpha() != 0f) big.setAlpha(0f);
            return;
        }
        float fraction = clamp01(source.getScaleX() / NATIVE_OPEN_SCALE);
        float progress = openProgress(source);
        View host = big.getParent() instanceof View ? (View) big.getParent() : null;
        float tx = 0f, ty = 0f;
        View v = source;
        while (v != null && v != host) {
            // 镜像原生缩放、源时钟位移、容器滑入；唯独不跟随 simple_qs_footer 的向下过冲，
            // 否则大时钟会短暂压到下方通知卡片。缩小/淡入/上移进入仍完整保留。
            if (!isResource(v, "simple_qs_footer")) {
                tx += v.getTranslationX();
                ty += v.getTranslationY();
            }
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        float sx = OVERLAY_SCALE_X * fraction;
        float sy = OVERLAY_SCALE_Y * fraction;
        if (big.getScaleX() != sx) big.setScaleX(sx);
        if (big.getScaleY() != sy) big.setScaleY(sy);
        if (big.getTranslationX() != tx) big.setTranslationX(tx);
        if (big.getTranslationY() != ty) big.setTranslationY(ty);
        // 返回通知页时控制中心根页会先淡出（alpha<1）或横向右滑（translationX>0），此时必须立即恢复
        // 叠层透明度，让大时钟跟随通知页的淡入/滑动过渡；若只等根页彻底隐藏才恢复，会延迟出现且无动画。
        boolean maskedByControlCenter = ControlCentreModule.isControlCenterMaskingNotification();
        float bigAlpha = maskedByControlCenter ? 0f : progress;
        if (big.getAlpha() != bigAlpha) big.setAlpha(bigAlpha);
        syncHeaderMotion(source, s);
        syncNotificationFade(s);
    }

    /**
     * 通知列表上提/收起时，ColorOS 会把通知行的局部 translationY 减小，并把整个
     * NotificationStackScrollLayout 缩放（实测约 0.9）；行因此越过正常列表顶部，进入大时钟区域。
     * 不做硬裁切：每帧按每张通知的浮点变换解析实际屏幕顶部，计算渐变淡出因子，越靠近时钟下沿越透明，
     * 在接触大时钟前连续降为 0。只用普通 alpha 且仅在过渡带内临时管理该行，并为每行保存进入
     * 过渡带前的原生 alpha；不再写 transitionAlpha，避免与系统过渡属性争抢。向上拖动期间淡出因子
     * 只减不增，并带向下恢复滞后量，消除原生缩放微幅回弹导致的闪烁。顶部原有模糊渐变层完全保留。
     */
    private static void syncNotificationFade(Saved s) {
        if (s == null || !(s.scroller instanceof ViewGroup)) return;
        ViewGroup rows = (ViewGroup) s.scroller;
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            if (row.getVisibility() != View.VISIBLE) continue;
            float top = notificationRowTopOnScreen(rows, row);
            float target;
            if (top >= NOTIFICATION_FADE_TOP_PX) {
                target = 1f;
            } else if (top <= NOTIFICATION_FADE_BOTTOM_PX) {
                target = 0f;
            } else {
                // smoothstep：远离时钟时保持实体，靠近下沿时平滑加速淡出到透明。
                float t = (top - NOTIFICATION_FADE_BOTTOM_PX)
                        / (NOTIFICATION_FADE_TOP_PX - NOTIFICATION_FADE_BOTTOM_PX);
                target = t * t * (3f - 2f * t);
            }
            FadeState state = ROW_FADES.get(row);
            if (state == null) {
                if (target >= 0.9999f) continue;
                state = new FadeState(row.getAlpha(), top, target);
                ROW_FADES.put(row, state);
                row.setAlpha(state.alpha());
            } else {
                if (target <= state.factor) {
                    // 继续上提：淡出只能单向减小，过滤原生缩放带来的微幅回弹。
                    state.factor = target;
                    state.minTop = Math.min(state.minTop, top);
                } else if (top >= state.minTop + FADE_RECOVERY_HYSTERESIS_PX) {
                    // 只有确实向下回落超过滞后量才允许重新变亮，避免抖动被放大成闪烁。
                    state.factor = target;
                    state.minTop = top;
                }
                if (state.factor >= 0.9999f && target >= 0.9999f) {
                    row.setAlpha(state.baseAlpha);
                    ROW_FADES.remove(row);
                    state = null;
                } else {
                    float alpha = state.alpha();
                    if (row.getAlpha() != alpha) row.setAlpha(alpha);
                }
            }
        }
    }

    /**
     * 用浮点属性解析通知行的实际屏幕顶部，不能用 getLocationInWindow：后者返回整数像素，
     * 拖动时缩放中心附近的亚像素位移会被四舍五入成来回 +/-1px 甚至数像素的跳变，
     * 经 smoothstep 放大后表现为通知卡片淡出时闪烁。
     * 行的变换：top + translationY + pivotY*(1-scaleY)；再叠加父列表绕自身 pivot 的缩放、
     * 滚动量，以及祖先的 translationY。全部使用原始 float，随拖动单调平滑变化。
     */
    private static float notificationRowTopOnScreen(View scroller, View row) {
        float rowTop = row.getTop() + row.getTranslationY()
                + row.getPivotY() * (1f - row.getScaleY());
        float top = scroller.getTop() + scroller.getTranslationY()
                + scroller.getPivotY() * (1f - scroller.getScaleY())
                + scroller.getScaleY() * (rowTop - scroller.getScrollY());
        View parent = scroller.getParent() instanceof View ? (View) scroller.getParent() : null;
        while (parent != null) {
            top += parent.getTranslationY();
            parent = parent.getParent() instanceof View ? (View) parent.getParent() : null;
        }
        return top;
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
            float desired = s.headerBaseY + INFO_DOWN_PX;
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
        }
        if (s.scroller != null) {
            ViewGroup.LayoutParams lp = s.scroller.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                int wantedHeight = s.scrollerBaseHeight - LIST_DOWN_PX;
                int wantedMargin = s.scrollerBaseTopMargin + LIST_DOWN_PX;
                if (lp.height != wantedHeight || mlp.topMargin != wantedMargin) {
                    lp.height = wantedHeight;
                    mlp.topMargin = wantedMargin;
                    s.scroller.setLayoutParams(lp);
                }
            }
            syncNotificationFade(s);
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
            if (s.scroller instanceof ViewGroup) {
                restoreNotificationFades();
            }
        }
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
        float progress = openProgress(source);
        float tx = d.baseTranslationX + (d.targetTx - d.baseTranslationX) * progress;
        float ty = d.baseTranslationY + (d.targetTy - d.baseTranslationY) * progress;
        ty -= footerSpring(source);
        if (ControlCentreModule.isControlCenterVisible()) {
            // 日期是独立定位层，不像大时钟那样天然位于通知页里。横向切页时通知页只是平移，
            // 这里叠加同一个通知页 translationX，让日期与大时钟共用同一段页面位移：返回时
            // 一起从左侧滑入，进入控制中心时一起向左滑出，落地后偏移归零、自然回到居中位置。
            tx += ControlCentreModule.notificationPageTranslationX();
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

    private static void restoreNotificationFades() {
        if (ROW_FADES.isEmpty()) return;
        for (Map.Entry<View, FadeState> entry : ROW_FADES.entrySet()) {
            entry.getKey().setAlpha(entry.getValue().baseAlpha);
        }
        ROW_FADES.clear();
    }

    private static final class FadeState {
        final float baseAlpha;
        float minTop;
        float factor;
        FadeState(float baseAlpha, float top, float factor) {
            this.baseAlpha = baseAlpha;
            this.minTop = top;
            this.factor = factor;
        }
        float alpha() {
            return baseAlpha * factor;
        }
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
        TextView overlay;
        ViewTreeObserver.OnPreDrawListener motionListener;
        View header;
        View headerShiftTarget;
        float headerBaseY;
        View scroller;
        int scrollerBaseHeight;
        int scrollerBaseTopMargin;
        int scrollerOriginalLpHeight;
        Saved(TextView tv) {
            visibility = tv.getVisibility();
            alpha = tv.getAlpha();
        }
    }
}
