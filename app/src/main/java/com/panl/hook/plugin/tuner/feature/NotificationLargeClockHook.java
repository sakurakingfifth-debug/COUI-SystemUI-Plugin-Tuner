package com.panl.hook.plugin.tuner.feature;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.icu.util.ChineseCalendar;
import android.text.Editable;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Surface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Calendar;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import immo.controlcentre.ControlCentreModule;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 原生通知中心的大时钟版式：保留原生字体、字重、颜色和材质，只改变版式。
 *
 * <p>51.68：竖屏下拉时不再先显示原生小号页脚时间，而是把实时玻璃大钟放在 SystemUI 根层直接
 * 接替桌面大钟的位置（实测同尺寸、仅低56px）。51.71 起纵向过渡改用 ColorOS 普通通知的
 * 呼出/退出语言：预热窗口内保持不可见，实时 backdrop 有效后随普通通知一样柔和淡入，
 * 同时从约0.9倍轻量放大到1并上提56px，不再把大钟单独缩成小图标；收起时沿原生收起进度
 * 连续淡出、轻微缩小并回落，让桌面原生大号玻璃钟接续。布局让位/日期归中采用独立平滑曲线。
 * 51.72 横向切页改用从真实玻璃画面提取的透明字形快照，挂在原生通知页内跟随分页器，
 * 并同步 COUI 渐进动画施加在通知行上的剩余位移，松手后的弹簧也由同一组原生值驱动。
 * 整组大钟像参考视频一样随通知页横移、被邻页自然遮挡和裁切，落稳后交还实时玻璃层。
 * 横屏、锁屏、息屏和控制中心独占页面时恢复系统原生时钟与布局。</p>
 *
 * <p>日期移到屏幕中轴并下放到时钟上方；运营商/状态图标行通过它未被系统动画的父容器
 * 下移；通知栈使用自己的 ConstraintLayout 参数改高度和 topMargin，让完整视口位于时钟
 * 下方。这里刻意不写 {@code translationY} 到头部控件或通知栈：ColorOS 每帧会动画这两个
 * 属性，定时抢回会造成整体闪烁。所有改动都可还原，且通过 ContentObserver 即时开关，
 * 不需要重启 SystemUI。锁屏时临时还原原生样式，解锁后自动应用。</p>
 */
public final class NotificationLargeClockHook {
    public static final String K_LARGE_CLOCK = "fct_cc_large_clock";
    public static final String K_LARGE_CLOCK_OPEN_CLOCK = "fct_cc_large_clock_open_clock";
    /** 从屏幕顶部向下允许上滑查看更多通知的比例：0=原厂，100=全屏。缺省按100%。 */
    public static final String K_SWIPE_MORE_RANGE = "fct_cc_swipe_more_range";
    /** “上滑查看更多通知”总开关；键缺失时按旧版行为兼容（范围大于0即视为开启）。 */
    public static final String K_SWIPE_MORE_ENABLED = "fct_cc_swipe_more";
    public static final int DEF_SWIPE_MORE_RANGE = 100;
    private static final String OLD_KEY = "fct_cc_glass_clock";
    private static final String TAG = "[FCT-LargeClock] ";
    /** 系统时钟应用的优先包名；ColorOS 为本机 com.coloros.alarmclock。 */
    private static final String[] CLOCK_PACKAGES = {
            "com.coloros.alarmclock", "com.oplus.alarmclock",
            "com.coloros.deskclock", "com.android.deskclock", "com.google.android.deskclock"
    };
    private static final View.OnClickListener CLOCK_TAP_LISTENER = new View.OnClickListener() {
        @Override public void onClick(View v) {
            launchSystemClock(v.getContext());
        }
    };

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
    /** 参考时钟 App 时钟日期行样式：月日、周几、农历日期，18sp。 */
    private static final float DATE_TEXT_SIZE_SP = 18f;
    private static final float DATE_MIN_TEXT_SIZE_SP = 14f;
    /** 与时钟 App 世界时钟主表盘完全一致的星期文案（周一在前，周日最后）。 */
    private static final String[] CLOCK_WEEKDAYS_SIMPLIFIED = {
            "周一", "周二", "周三", "周四", "周五", "周六", "周日"
    };
    private static final String[] CLOCK_WEEKDAYS_TRADITIONAL = {
            "週一", "週二", "週三", "週四", "週五", "週六", "週日"
    };
    /** 与时钟 App LunarHelper 相同的农历月、日写法（仅中文环境追加）。 */
    private static final String[] CLOCK_LUNAR_MONTHS = {
            "正月", "二月", "三月", "四月", "五月", "六月",
            "七月", "八月", "九月", "十月", "冬月", "腊月"
    };
    private static final String[] CLOCK_LUNAR_DAYS = {
            "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
            "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
            "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
    };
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
    private static final Map<TextView, Boolean> DATE_WATCHED =
            Collections.synchronizedMap(new WeakHashMap<TextView, Boolean>());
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
     * 下拉时叠层在这56px处等待实时画面有效后，像普通通知一样淡入、从约0.9倍轻量放大并上提到位；
     * 收起时沿原路淡出、轻缩并回落，再由这个同尺寸的桌面原生大钟接续。
     */
    private static final float DESKTOP_CLOCK_OFFSET_Y = 56f;
    /** 上提途中极轻的收缩再回弹（最多2.2%），给玻璃一点呼吸感，不做夸张弹跳。 */
    private static final float GLASS_LIFT_BREATH = 0.022f;
    /** 不可见/预热阶段使用的极小 alpha：backdrop 尚未有效的首帧不能用可见透明度。 */
    private static final float GLASS_WARM_ALPHA = 0.002f;
    /** 手势开始后的实时 backdrop 预热窗口；期间节点不上屏，仅推进几何，绝不露出无效黑底。 */
    private static final long GLASS_REVEAL_MS = 140L;
    /** 预热完成后的通知风格淡入、轻量放大与上提时长；不再等原生展开先到位后整张跳出。 */
    private static final long GLASS_GROW_MS = 220L;
    /** 非横向分页（例如纵向离开控制中心）回到通知页后，从收缩态平滑恢复的时长。 */
    private static final long HORIZONTAL_RETURN_MS = 160L;
    /** 无法读取原生动画状态时，页面 getter 归零后保留快照的定时兜底。 */
    private static final long SNAPSHOT_HANDOFF_MS = 500L;
    /** 横向落稳后短暂保留最近一帧字形快照，供紧接着的往返手势复用；过期后后台刷新。 */
    private static final long SNAPSHOT_REUSE_MS = 2000L;
    private static final long SNAPSHOT_RETRY_MS = 1000L;
    /** 稳定态去抖：实时层刚恢复时先让它完成新 backdrop 绘制，再抓取横向快照。 */
    private static final long SNAPSHOT_SETTLE_MS = 48L;
    /** 实时层重新着色后需连续稳定渲染数个显示帧，过早抓图会得到偏亮、失去通透折射的材质。 */
    private static final long LIVE_MATERIAL_SETTLE_MS = 220L;
    /** 无快照返程时，控制中心完全滑出后再等数帧，让系统先呈现完整的通知页再露出实时玻璃。 */
    private static final long MISSING_HANDOFF_SETTLE_MS = 120L;
    /**
     * 控制中心纵向下拉会同时把通知页的 simple_qs_footer 拉到屏幕下方；松手后由原生弹簧回位。
     * 实测位移约340px，回落到80px以内时状态行已归顶、列表也位于时钟下方，此时才允许玻璃淡入。
     */
    private static final float VERTICAL_SETTLE_SPRING_PX = 80f;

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
                            ensureDateWatcher(tv);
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
            NotificationSwipeMore.install(cl);
            XposedBridge.log(TAG + "hook installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "install failed: " + t);
        }
    }

    public static boolean enabled(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), K_LARGE_CLOCK, 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 仅在大时钟已启用时读取“点击打开时钟”子开关。 */
    private static boolean clockTapEnabled(Context c) {
        try {
            return enabled(c) && Settings.Global.getInt(
                    c.getContentResolver(), K_LARGE_CLOCK_OPEN_CLOCK, 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 读取滑杆保存的范围（0..100），缺失或异常时使用100%。 */
    private static int rawSwipeMoreRange(Context c) {
        try {
            return Math.max(0, Math.min(100, Settings.Global.getInt(
                    c.getContentResolver(), K_SWIPE_MORE_RANGE, DEF_SWIPE_MORE_RANGE)));
        } catch (Throwable ignored) {
            return DEF_SWIPE_MORE_RANGE;
        }
    }

    /**
     * “上滑查看更多通知”总开关是否开启。总开关键尚未写入时沿用旧版语义：
     * 范围大于0视为开启，范围为0视为关闭，升级后不改变原有行为。
     */
    public static boolean swipeMoreEnabled(Context c) {
        int range = rawSwipeMoreRange(c);
        try {
            return Settings.Global.getInt(c.getContentResolver(), K_SWIPE_MORE_ENABLED,
                    range > 0 ? 1 : 0) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 读取生效的上滑查看更多通知范围；总开关关闭或范围为0时返回0（保持原厂行为）。 */
    public static int swipeMoreRange(Context c) {
        int range = rawSwipeMoreRange(c);
        if (range <= 0) return 0;
        try {
            return Settings.Global.getInt(c.getContentResolver(), K_SWIPE_MORE_ENABLED,
                    range > 0 ? 1 : 0) != 0 ? range : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 当前手指起点是否在从屏幕顶部向下覆盖 range% 的区域内；100%即整屏。 */
    public static boolean coversSwipeMoreY(Context c, float rawY, int range) {
        if (range <= 0) return false;
        if (range >= 100) return true;
        float bottom = c.getResources().getDisplayMetrics().heightPixels * (range / 100f);
        return rawY >= 0f && rawY <= bottom;
    }

    /**
     * 从大时钟区域起手上滑时，把纵向位移交给原生 NotificationStackScrollLayout 的 ownScrollY。
     * 只在还有更下方通知时可滚动；到达底部后的下一次上滑仍走原厂收起。只接受纵向位移，
     * 不改变通知行、点击、横向分页和时钟点击的原有事件路径。
     */
    private static boolean scrollNotificationsBy(Saved s, float deltaY) {
        return scrollNotificationList(s.scroller, deltaY);
    }

    /** 将一次纵向拖动位移应用到原生 NotificationStackScrollLayout，返回本次是否实际移动。 */
    public static boolean scrollNotificationList(View scroller, float deltaY) {
        if (scroller == null || Math.abs(deltaY) < 0.5f) {
            logSwipeDebug("skip scroller=" + (scroller != null) + " dy=" + deltaY);
            return false;
        }
        try {
            int current = (Integer) XposedHelpers.callMethod(scroller, "getOwnScrollY");
            int range = (Integer) XposedHelpers.callMethod(scroller, "getScrollRange");
            if (range <= 0) {
                logSwipeDebug("skip range=" + range + " current=" + current);
                return false;
            }
            int target = Math.max(0, Math.min(range, current + Math.round(deltaY)));
            if (target == current) {
                logSwipeDebug("limit current=" + current + " range=" + range + " dy=" + deltaY);
                return false;
            }
            XposedHelpers.callMethod(scroller, "setOwnScrollY", target);
            logSwipeDebug("scroll " + current + "->" + target + "/" + range + " dy=" + deltaY);
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + " clock swipe scroll failed: " + t);
            return false;
        }
    }

    private static long sLastSwipeLog;

    /** 只在手势诊断时限频记录，避免拖动每帧刷日志。 */
    private static void logSwipeDebug(String message) {
        long now = SystemClock.uptimeMillis();
        if (now - sLastSwipeLog < 120L) return;
        sLastSwipeLog = now;
        XposedBridge.log(TAG + " swipe " + message);
    }

    /** 真实跳转由系统时钟包的首个可启动 Activity 完成，并先收起通知/控制中心面板。 */
    private static void launchSystemClock(Context context) {
        if (context == null || !clockTapEnabled(context)) return;
        collapsePanels(context);
        try {
            PackageManager pm = context.getPackageManager();
            Intent launch = null;
            for (String pkg : CLOCK_PACKAGES) {
                launch = pm.getLaunchIntentForPackage(pkg);
                if (launch != null) break;
            }
            if (launch == null) {
                XposedBridge.log(TAG + " clock tap: no system clock activity found");
                return;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            context.startActivity(launch);
            XposedBridge.log(TAG + " clock tap launched " + launch.getComponent());
        } catch (Throwable t) {
            XposedBridge.log(TAG + " clock tap launch failed: " + t);
        }
    }

    private static void collapsePanels(Context context) {
        try {
            Object statusBar = context.getSystemService("statusbar");
            if (statusBar != null) {
                statusBar.getClass().getMethod("collapsePanels").invoke(statusBar);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " clock tap collapse fallback: " + t);
        }
    }

    public static boolean isKeyguardLocked(Context c) {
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
            app.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(K_LARGE_CLOCK_OPEN_CLOCK), false, observer);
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
        // 透明宿主的横竖屏切换会改变后台 SystemUI 的配置，而大时钟 Keeper 仍会定时调用。
        // 此时通知页处于 INVISIBLE/GONE，绝不能在后台按隐藏态的临时尺寸排版；等用户真正
        // 拉下通知栏、视图可见后，再由 Keeper 正常测量并应用。
        // 不能看 source.isShown()：原生小号时间正是由本模块主动隐藏的。改看所属窗口的根视图。
        if (!source.isAttachedToWindow() || source.getWindowVisibility() != View.VISIBLE
                || !source.getRootView().isShown()) return;
        if (source.getWidth() <= 0 || source.getHeight() <= 0) return;
        Saved s = SAVED.get(source);
        if (s == null) {
            s = new Saved(source);
            SAVED.put(source, s);
        }
        if (ensureOverlay(source, s) == null) return;
        syncOverlay(source, s);
        // 控制中心已真正遮住通知页时冻结通知页版式，不能把它的头部/列表偏移误用于磁贴页；
        // 但在横向分页手势中两页同时可见，叠层仍需保留在原位由滑入页自然遮盖，绝不能退回小钟。
        boolean controlCenterMasking = ControlCentreModule.isControlCenterVisible()
                && ControlCentreModule.isControlCenterMaskingNotification();
        boolean detailShowing = ControlCentreModule.isDetailPageVisible();
        if (!controlCenterMasking && !detailShowing) {
            syncNotificationSettingsButton(source, s);
            syncLayoutShifts(source, s);
        }
        // 启用后始终隐藏系统原生小号时间（不改它的字号/缩放/材质），避免下拉或退出时闪出
        // “先小后大”的另一套样式；玻璃大号字是否已建立可显示画面完全由 syncNativeMotion 把关。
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
        if (s.overlay != null && s.overlay.getParent() == s.overlayLayer
                && s.overlayLayer != null && s.overlayLayer.getParent() == host
                && s.snapshotView != null && s.snapshotView.getParent() == s.snapshotHost
                && s.clockTapTarget != null && s.clockTapTarget.getParent() == s.snapshotHost) return host;
        if (s.clockTapTarget != null && s.clockTapTarget.getParent() instanceof ViewGroup) {
            ((ViewGroup) s.clockTapTarget.getParent()).removeView(s.clockTapTarget);
        }
        s.clockTapTarget = null;
        if (s.snapshotView != null && s.snapshotView.getParent() instanceof ViewGroup) {
            ((ViewGroup) s.snapshotView.getParent()).removeView(s.snapshotView);
        }
        s.snapshotView = null;
        s.snapshotHost = null;
        if (s.horizontalSnapshot != null) s.horizontalSnapshot.recycle();
        s.horizontalSnapshot = null;
        s.snapshotCapturePending = false;
        s.snapshotRetryAt = 0L;
        s.snapshotFailureLogged = false;
        s.snapshotClockText = null;
        s.snapshotCacheUntil = Long.MAX_VALUE;
        s.snapshotWasActive = false;
        s.snapshotHoldUntil = 0L;
        if (s.overlayLayer != null && s.overlayLayer.getParent() instanceof ViewGroup) {
            ((ViewGroup) s.overlayLayer.getParent()).removeView(s.overlayLayer);
        } else if (s.overlay != null && s.overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) s.overlay.getParent()).removeView(s.overlay);
        }
        s.overlay = null;
        s.overlayLayer = null;
        // 实时玻璃节点固定在透明包装层的局部位置。实测直接给带实时backdrop的节点设较大的
        // 负translationX，RenderThread只绘制到屏幕左缘就冻结；横向手势改由下面的普通
        // ImageView透明字形快照承载位移，实时层仅在稳定态显示。
        FrameLayout movingLayer = new FrameLayout(source.getContext());
        movingLayer.setClipChildren(false);
        movingLayer.setClipToPadding(false);
        movingLayer.setClickable(false);
        movingLayer.setFocusable(false);
        movingLayer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        movingLayer.setTranslationZ(1000f);
        // 入场轻缩放只改外层容器，内部实时玻璃节点和固定字形模板保持原尺寸。
        // 绕数字视觉中心缩放，避免绕整屏中心导致时钟位置漂移。
        movingLayer.setPivotX(source.getResources().getDisplayMetrics().widthPixels * 0.5f);
        movingLayer.setPivotY(OVERLAY_TOP_PX + GlassClockView.glyphPivotY());
        ((ViewGroup) host).addView(movingLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ImageView snapshot = new ImageView(source.getContext());
        snapshot.setScaleType(ImageView.ScaleType.FIT_XY);
        snapshot.setClickable(false);
        snapshot.setFocusable(false);
        snapshot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        snapshot.setVisibility(View.GONE);
        snapshot.setTranslationZ(1001f);
        FrameLayout.LayoutParams snapshotLp = new FrameLayout.LayoutParams(
                GlassClockView.layoutWidth(), GlassClockView.layoutHeight());
        snapshotLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        snapshotLp.topMargin = OVERLAY_TOP_PX;
        // 快照是静态透明位图，挂到原生通知页内部后，系统的分页拖动与边缘裁切会直接作用在
        // 它和通知卡片上；松手后的第二层渐进回弹由 notificationContentTranslationX 同步。
        View snapshotHost = findAncestor(source, "notification_panel");
        if (!(snapshotHost instanceof ViewGroup)) snapshotHost = host;
        ((ViewGroup) snapshotHost).addView(snapshot, snapshotLp);
        s.snapshotHost = snapshotHost;
        s.snapshotInNativePage = snapshotHost != host;
        s.nativeHorizontalAnimation = null;
        s.nativeProgressiveHelper = null;
        s.progressiveReadFailed = false;
        s.snapshotView = snapshot;
        // 透明点击目标与快照同挂原生通知页，继承原生页面平移；按钮自身按 touch slop
        // 区分原地点击与拖动。它只在开关开启且玻璃完整显示时 VISIBLE，其余时刻 GONE。
        View tapTarget = new View(source.getContext());
        tapTarget.setBackgroundColor(0);
        tapTarget.setClickable(true);
        tapTarget.setFocusable(false);
        tapTarget.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tapTarget.setContentDescription("点击打开系统时钟");
        tapTarget.setOnClickListener(CLOCK_TAP_LISTENER);
        final int touchSlop = ViewConfiguration.get(source.getContext()).getScaledTouchSlop();
        tapTarget.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private float lastScrollY;
            private boolean dragged;
            private boolean scrollActive;
            private boolean swipeMoreCandidate;
            private boolean dismissRequested;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        lastScrollY = downY;
                        dragged = false;
                        scrollActive = false;
                        dismissRequested = false;
                        swipeMoreCandidate = coversSwipeMoreY(
                                v.getContext(), downY, swipeMoreRange(v.getContext()));
                        logSwipeDebug("down rawY=" + downY + " range="
                                + swipeMoreRange(v.getContext()) + " candidate=" + swipeMoreCandidate
                                + " target=" + v.getWidth() + "x" + v.getHeight());
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dx = Math.abs(event.getRawX() - downX);
                        float dy = event.getRawY() - downY;
                        if (!dragged && (dx > touchSlop || Math.abs(dy) > touchSlop)) {
                            dragged = true;
                            v.setPressed(false);
                        }
                        // 明显上滑且起点在自定义范围：还有更多通知时驱动原生列表滚动；
                        // 列表已经到底则保留原厂“上滑收起”，不会把用户困在通知页里。
                        if (!scrollActive && !dismissRequested && dy < -touchSlop * 2f && -dy > dx) {
                            if (swipeMoreCandidate && scrollNotificationsBy(s, downY - event.getRawY())) {
                                scrollActive = true;
                                lastScrollY = event.getRawY();
                            } else {
                                dismissRequested = true;
                                collapsePanels(v.getContext());
                            }
                        }
                        if (scrollActive) {
                            float scrollDy = lastScrollY - event.getRawY();
                            lastScrollY = event.getRawY();
                            scrollNotificationsBy(s, scrollDy);
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                        // 位移超过系统 touch slop 的是一段拖动（纵向收起、回弹等），
                        // 不让它落成 click；只有真正原地点击才由 View.performClick 打开时钟。
                        boolean wasDrag = dragged || scrollActive;
                        dragged = false;
                        scrollActive = false;
                        return wasDrag;
                    case MotionEvent.ACTION_CANCEL:
                        dragged = false;
                        scrollActive = false;
                        dismissRequested = false;
                        return false;
                    default:
                        return false;
                }
            }
        });
        tapTarget.setVisibility(View.GONE);
        tapTarget.setTranslationZ(1002f);
        FrameLayout.LayoutParams tapLp = new FrameLayout.LayoutParams(
                GlassClockView.layoutWidth(), GlassClockView.layoutHeight());
        tapLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tapLp.topMargin = OVERLAY_TOP_PX;
        ((ViewGroup) snapshotHost).addView(tapTarget, tapLp);
        s.clockTapTarget = tapTarget;
        GlassClockView big = new GlassClockView(source.getContext());
        big.setClockText(source.getText());
        // 根层的其它通知/面板子视图可能带 elevation；抬高层级确保玻璃大钟始终盖在通知卡片上方，
        // 否则下滑途中卡片会从大字中间透出。不可点击、无触摸，收起时只剩极低透明度的预热帧。
        big.setScaleX(OVERLAY_SCALE_X);
        big.setScaleY(OVERLAY_SCALE_Y);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                GlassClockView.layoutWidth(), GlassClockView.layoutHeight());
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.topMargin = OVERLAY_TOP_PX;
        movingLayer.addView(big, lp);
        s.overlay = big;
        s.overlayLayer = movingLayer;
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

    /**
     * 返回0时节点仅以极小预热alpha隐藏；返回1表示预热窗口已结束、实时 backdrop 已连续有效，
     * 此时可以由presence驱动普通通知风格的View alpha淡入淡出，不再把无效首帧或黑色底图显示出来。
     */
    private static float glassOverlayWeight(Saved s) {
        // 预热期间clockGrow恒为0；有效后允许visibleWeight=1，再由glassPresence平滑改变alpha。
        if (s == null || s.clockGrow <= 0.0001f) return 0f;
        return 1f;
    }

    /** 0=完全原生位置，1=完全大号样式布局；驱动日期、状态行和通知列表的平滑让位。 */
    private static float glassEase(Saved s) {
        float t = s == null ? 0f : s.glassMix;
        return smoothStep(t / 0.74f);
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
     * 透明点击目标挂在原生通知页内部，只有开关开启且玻璃实时层已完整显示时才 VISIBLE；
     * 其余时刻立即 GONE，绝不在收起、锁屏或控制中心磁贴上留下热区。
     */
    private static void syncClockTapTarget(Saved s, boolean ready) {
        View target = s.clockTapTarget;
        if (target == null) return;
        boolean tap = clockTapEnabled(target.getContext());
        boolean swipeRange = swipeMoreRange(target.getContext()) > 0;
        int visibility = ready && (tap || swipeRange) ? View.VISIBLE : View.GONE;
        if (target.getVisibility() != visibility) target.setVisibility(visibility);
        if (visibility == View.VISIBLE) {
            target.setContentDescription(tap ? "点击打开系统时钟" : "上滑查看更多通知");
        }
    }

    /**
     * 每帧绘制前推进玻璃大钟的显隐。开启期间系统原生小号页脚时间始终隐藏，下拉/退出时直接
     * 保持桌面的大号玻璃时钟视觉，绝不闪出小号白字。玻璃层挂在 SystemUI 根层，只按原生展开
     * 进度做通知风格的淡入淡出、约0.9↔1的轻微缩放、上提与轻微呼吸。预热窗口内始终隐藏，
     * 实时backdrop有效后才允许可见alpha。横屏、锁屏或控制中心则立即恢复系统原生样式与布局。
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
        float previousProgress = s.lastProgress;
        if (progress < s.lastProgress - 0.002f) s.retreating = true;
        else if (progress > s.lastProgress + 0.002f) s.retreating = false;
        s.lastProgress = progress;
        long now = SystemClock.uptimeMillis();
        long elapsed = s.lastFrameTime == 0L ? 0L : Math.max(0L, now - s.lastFrameTime);
        s.lastFrameTime = now;
        if (progress <= 0.0001f) {
            s.reveal = 0f;
            s.revealStart = 0L;
            s.clockGrow = 0f;
        } else if (s.revealStart == 0L) {
            s.revealStart = now;
            s.reveal = 0f;
        } else if (s.reveal < 1f) {
            s.reveal = clamp01(s.reveal + elapsed / (float) GLASS_REVEAL_MS);
        }
        if (s.reveal >= 1f) {
            if (s.retreating) {
                // 收起时直接复用原生进度驱动淡出、轻缩与回落，与普通通知页面同一拍。
                if (s.clockGrow > 0f) s.clockGrow = Math.min(s.clockGrow, progress);
            } else {
                // 预热完成后按自己的缓起时钟淡入/轻量放大，不跟随已经冲到1的原生进度。
                s.clockGrow = Math.min(progress,
                        clamp01(s.clockGrow + elapsed / (float) GLASS_GROW_MS));
            }
        }
        // 横向切页位移：模块读数可用时沿用原厂分页位移 + 渐进弹簧；模块读数不可用（自定义
        // 控制中心未启用/字段不匹配的机型）时，回退为读取原生通知时钟在屏幕上的真实 X 位移
        // （同时包含整页平移与第二层弹簧，不依赖分页器内部字段）。回退带死区与锁存，避免
        // 纵向下拉/收起时页面缩放带来的几像素 X 抖动被误判成横滑。
        int[] loc = s.tmpLoc != null ? s.tmpLoc : (s.tmpLoc = new int[2]);
        source.getLocationOnScreen(loc);
        float screenX = loc[0];
        int screenW = source.getResources().getDisplayMetrics().widthPixels;
        float moduleDx = ControlCentreModule.notificationPageTranslationX();
        if (Float.isNaN(s.pageRestX)) {
            s.pageRestX = screenX - (Math.abs(moduleDx) > 0.5f ? moduleDx : 0f);
        }
        float nativeDx = screenX - s.pageRestX;
        float deadzone = Math.max(20f, screenW * 0.02f);
        if (Math.abs(nativeDx) > deadzone) s.nativeHorizontal = true;
        else if (Math.abs(nativeDx) <= 1.5f) s.nativeHorizontal = false;
        boolean moduleActive = Math.abs(moduleDx) > 0.5f;
        boolean nativePrimary = !moduleActive && s.nativeHorizontal && Math.abs(nativeDx) > 1.5f;
        float panelDx = nativePrimary ? nativeDx : (moduleActive ? moduleDx : 0f);
        // 52.54：只有通知页整页真正离开屏幕（横向位移接近整屏）才压掉玻璃叠层。旧阈值 0.72
        // 会在慢速横滑/停在半途时让仍可见的大钟突然消失；现在全程跟随页面平移滑出屏幕。
        boolean pageOffScreen = screenW > 0 && Math.abs(panelDx) >= screenW - 2f;
        // 原生视图兜底：兄弟页（控制中心页）占满屏停稳=覆盖；alpha/scale 下降=上角下拉纵向淡出。
        int nativeSibling = nativeSiblingState(s.snapshotHost, screenW);
        boolean nativeCovered = nativeSibling == 1;
        boolean nativeVFade = nativeSibling == 2;
        View movingLayer = s.overlayLayer != null ? s.overlayLayer : big;
        if (movingLayer.getScrollX() != 0) movingLayer.scrollTo(0, 0);
        boolean controlCenterVisible = ControlCentreModule.isControlCenterVisible();
        boolean controlCenterMasking = controlCenterVisible
                && ControlCentreModule.isControlCenterMaskingNotification();
        // 任意磁贴二级页都会把原生磁贴网格隐藏，此时 ControlCenterVisible 会变 false，
        // 但根窗口仍在屏幕上。必须单独以详情页的真实可见性挂起大时钟，否则它会重新出现
        // 并盖在蓝牙/WLAN/互传等详情内容上；关闭详情返回磁贴页后仍由上面两项决定显隐。
        boolean detailShowing = ControlCentreModule.isDetailPageVisible();
        // 52.20：从控制中心上角按钮纵向下拉时，原生控制中心根页只做 alpha 1→0、scale 1→0.85
        // 淡出，之后仍保持可见直到松手，但 alpha 在淡出首帧就低于 0.999。旧遮挡只看
        // isControlCenterMaskingNotification()，会立刻把根层玻璃钟画到尚未退场的磁贴/按钮上；
        // 页内通知头部也还在跟随下拉位移，继续与固定位置的大时钟重叠。纵向淡出全程压住
        // 大时钟并保持其入场量为0；控制中心退出后还要等通知页弹簧回落到布局就绪，再由现有
        // 220ms入场曲线淡入到位，避免淡入的半透明时钟仍压在下移的状态行和图标上。
        // 模块状态不可用时由原生兄弟页检测（nativeVFade / nativeCovered）承担同样的遮挡。
        boolean verticalFade = ControlCentreModule.isControlCenterFadingVertically() || nativeVFade;
        if (nativeCovered || nativeVFade) s.awaitingVerticalSettle = true;
        float settleSpring = footerSpring(source);
        if (verticalFade) s.awaitingVerticalSettle = true;
        boolean verticalSettleHold = s.awaitingVerticalSettle
                && Math.abs(settleSpring) > VERTICAL_SETTLE_SPRING_PX;
        if (!verticalFade && !verticalSettleHold) s.awaitingVerticalSettle = false;
        boolean overlaySuppressed = controlCenterMasking || verticalFade || verticalSettleHold
                || detailShowing || pageOffScreen || nativeCovered;
        if (verticalFade || verticalSettleHold) s.clockGrow = 0f;
        float contentTx = 0f;
        if (!nativePrimary && s.snapshotHost != null && (s.snapshotWasActive || moduleActive)) {
            contentTx = notificationContentTranslationX(s);
        }
        // 原生屏幕位移已经包含第二层弹簧，实时层不再重复叠加 contentTx。
        float liveContentTx = nativePrimary ? 0f : contentTx;
        float horizontalOffset = panelDx + liveContentTx;
        boolean horizontalMove = Math.abs(horizontalOffset) > 0.5f
                && !controlCenterMasking && !verticalFade && !verticalSettleHold
                && !pageOffScreen && !nativeCovered;
        s.horizontalPresence = horizontalMove;
        // 通知页稳定停在前台时刷新原生基准 X，旋转/分辨率变化或控件重建后自动重校。
        if (!horizontalMove && !overlaySuppressed && !s.snapshotWasActive && !s.retreating
                && progress >= 0.999f && s.reveal >= 1f && s.clockGrow >= 0.999f) {
            s.pageRestX = screenX;
        }
        if (horizontalMove) {
            // 横向滑回通知页（包括从桌面直接打开控制中心后再滑回来）时，通知页本身就是
            // 展开态：不能等原生 footer 进度/入场曲线从 0 慢慢淡入，否则大钟晚出现、
            // 日期也会跟着进度在页面里错位滑动。横向期间直接按完整展开态处理。
            s.reveal = 1f;
            s.clockGrow = 1f;
            s.retreating = false;
        }
        // reveal参与布局让位系数；clockGrow单独驱动玻璃体的淡入淡出、轻微缩放与位移。
        s.glassMix = horizontalMove ? 1f : progress * s.reveal;
        float overlayWeight = glassOverlayWeight(s);
        float layoutWeight = glassEase(s);
        float liftWeight = smoothStep(s.clockGrow / 0.86f);
        float arc = (float) Math.sin(Math.PI * liftWeight);
        float verticalScale = 1f - GLASS_LIFT_BREATH * arc;
        float lift = DESKTOP_CLOCK_OFFSET_Y * (1f - liftWeight);
        // 日期若在横滑途中才首次绑定/恢复，立即按当前展开态应用，避免原生小号日期晚出现。
        TextView horizontalDate = sDate == null ? null : sDate.get();
        if (horizontalMove && horizontalDate != null) {
            DateSaved horizontalSaved = DATE_SAVED.get(horizontalDate);
            if (horizontalSaved == null || !horizontalSaved.hasTarget
                    || horizontalSaved.layoutWidth != horizontalDate.getWidth()
                    || horizontalSaved.layoutLeft != horizontalDate.getLeft()
                    || horizontalSaved.layoutStaticX != layoutXInRoot(horizontalDate)) {
                applyDate(horizontalDate);
            }
        }
        boolean snapshotShowing = false;
        boolean liveHorizontalSupported = big.supportsHorizontalLiveMotion();
        boolean liveHorizontalShowing = false;
        // 横向手势中源时钟保持展开；开始纵向收回时让出，恢复原有玻璃淡出/回落。
        boolean withdrawNow = s.retreating && progress < previousProgress - 0.001f
                && progress < 0.985f && !horizontalMove;
        // 即使快照尚不可用也要锁存横向阶段，避免实时层以未平移的位置留在屏幕上。
        if (!s.snapshotWasActive && horizontalMove && s.snapshotView != null) {
            s.snapshotWasActive = true;
            s.snapshotHoldUntil = now + SNAPSHOT_HANDOFF_MS;
        }
        if (s.snapshotWasActive && s.snapshotView != null) {
            if (withdrawNow) {
                discardHorizontalSnapshot(s);
            } else if (liveHorizontalSupported) {
                // 实时节点先平移到屏幕边缘，剩余位移由着色器内字形坐标继续承载；节点始终
                // 完整留在屏内，着色器按字形当前屏幕像素读取实时背景，因此全程持续动态取色。
                // 原PixelCopy快照保留作旧系统/异常时的兼容回退，不再参与正常显示。
                if (horizontalMove || controlCenterVisible) {
                    s.snapshotHoldUntil = now + SNAPSHOT_HANDOFF_MS;
                }
                Boolean liveNativeRunning = notificationAnimationRunning(s);
                liveHorizontalShowing = horizontalMove || controlCenterVisible
                        || (liveNativeRunning != null ? liveNativeRunning.booleanValue()
                        : now < s.snapshotHoldUntil);
                if (liveHorizontalShowing) {
                    float liveDx = panelDx + liveContentTx;
                    float travelLimit = big.horizontalTravelLimit();
                    float nodeTx = Math.max(-travelLimit, Math.min(travelLimit, liveDx));
                    big.setTranslationX(nodeTx);
                    big.setHorizontalLiveMotion(true, liveDx - nodeTx);
                    if (s.snapshotView.getVisibility() != View.GONE) {
                        s.snapshotView.setVisibility(View.GONE);
                    }
                } else {
                    releaseHorizontalSnapshot(s, now);
                    big.setTranslationX(0f);
                }
            } else if (s.horizontalSnapshot != null) {
                // getter提前归零或控制中心页已占满时仍保持快照。真正落稳由 COUI
                // 动画的 isRunning 决定；只有原生状态不可读取时才使用定时兜底。
                if (horizontalMove || controlCenterVisible) {
                    s.snapshotHoldUntil = now + SNAPSHOT_HANDOFF_MS;
                }
                Boolean nativeRunning = notificationAnimationRunning(s);
                snapshotShowing = horizontalMove || controlCenterVisible
                        || (nativeRunning != null ? nativeRunning.booleanValue()
                        : now < s.snapshotHoldUntil);
                if (snapshotShowing) {
                    if (s.snapshotInNativePage) {
                        if (s.snapshotView.getTranslationX() != contentTx) {
                            s.snapshotView.setTranslationX(contentTx);
                        }
                    } else if (s.snapshotView.getTranslationX() != panelDx) {
                        s.snapshotView.setTranslationX(panelDx);
                    }
                    if (s.snapshotView.getVisibility() != View.VISIBLE) {
                        s.snapshotView.setVisibility(View.VISIBLE);
                    }
                } else {
                    // 落稳交回实时层，但短暂保留最近快照，供用户立即再横滑时直接复用。
                    releaseHorizontalSnapshot(s, now);
                }
            } else {
                // 快照首次抓取尚未完成或刚失败：允许原生继续收尾，但实时层保持隐藏，
                // 绝不在控制中心磁贴上留下一个固定的大钟。抓取成功后会立刻接管。
                Boolean nativeRunning = notificationAnimationRunning(s);
                boolean moving;
                if (nativeRunning != null) {
                    // 从桌面直接进控制中心再首次返回通知页时还没有快照。原生分页落稳后
                    // nativeRunning 仍会为通知行的第二层弹簧保持 true 近一秒，但通知页本身
                    // 已完整回到前景；继续据此隐藏实时层只会长时间露出壁纸里的淡影。
                    // 以页面几何位置和控制中心是否仍占屏幕为准，不在控制中心根页残留时交还
                    // 实时层，由 GlassClockView 重建 backdrop；若仍可见或正在滑走则继续隐藏。
                    boolean ccStillCovering = controlCenterMasking
                            || (controlCenterVisible && ControlCentreModule.isControlCenterForeground())
                            || ControlCentreModule.isControlCenterOnScreen();
                    moving = horizontalMove || ccStillCovering;
                } else {
                    if (horizontalMove || controlCenterVisible) {
                        s.snapshotHoldUntil = now + SNAPSHOT_HANDOFF_MS;
                    }
                    moving = horizontalMove || controlCenterVisible || now < s.snapshotHoldUntil;
                }
                if (!moving) {
                    if (s.missingHandoffSince == 0L) s.missingHandoffSince = now;
                    if (now - s.missingHandoffSince >= MISSING_HANDOFF_SETTLE_MS) {
                        s.snapshotWasActive = false;
                        s.snapshotHoldUntil = 0L;
                        s.snapshotStableSince = 0L;
                    }
                } else {
                    s.missingHandoffSince = 0L;
                }
            }
        }
        if (!s.snapshotWasActive && (withdrawNow || progress < 0.5f)) {
            discardHorizontalSnapshot(s);
        }
        long horizontalDt = s.horizontalLastTime == 0L ? 0L
                : Math.max(0L, now - s.horizontalLastTime);
        if (horizontalMove) {
            s.horizontalExit = 0f;
            s.horizontalActive = true;
        } else if (controlCenterMasking) {
            // 控制中心独占时停显；纵向离开时由160ms恢复可见。
            s.horizontalActive = false;
            s.horizontalExit = 1f;
        } else if (s.horizontalActive) {
            // 已沿真实位移回到原位并对齐通知页；结束横向几何，不再额外等待Keeper。
            s.horizontalActive = false;
            s.horizontalExit = 0f;
        } else if (s.horizontalExit > 0f) {
            // 纵向离开控制中心等非横向路径没有 panelDx 可跟，用短时可见恢复兜底。
            s.horizontalExit = clamp01(s.horizontalExit
                    - horizontalDt / (float) HORIZONTAL_RETURN_MS);
        }
        s.horizontalLastTime = now;
        float horizontalRetire = smoothStep(s.horizontalExit);
        // 普通通知呼出/退出时只做很轻的0.9↔1缩放；不把大钟独立缩成小图标。
        // 缩放只作用于外层容器：字形模板和实时材质保持不动，避免每帧在主线程重录
        // 1052x900 位图、做 CPU 盒式模糊并反复重建 RenderEffect。
        float glassPresence = smoothStep(s.clockGrow);
        float verticalGlyph = 0.9f + 0.1f * glassPresence;
        if (s.overlayLayer != null) {
            if (s.overlayLayer.getScaleX() != verticalGlyph) s.overlayLayer.setScaleX(verticalGlyph);
            if (s.overlayLayer.getScaleY() != verticalGlyph) s.overlayLayer.setScaleY(verticalGlyph);
        }
        float scale = verticalScale;
        float visibleWeight = (overlaySuppressed || horizontalRetire >= 0.999f)
                ? 0f : overlayWeight;
        boolean liveHorizontalOwned = s.snapshotWasActive && liveHorizontalSupported && liveHorizontalShowing;
        if (snapshotShowing || (s.snapshotWasActive && s.horizontalSnapshot == null
                && !liveHorizontalSupported)) {
            visibleWeight = 0f;
        }
        boolean liveSuppressed = snapshotShowing || (!liveHorizontalOwned && visibleWeight <= 0f);
        if (liveSuppressed) {
            s.liveLayerSuspended = true;
        } else if (s.liveLayerSuspended && !liveHorizontalOwned) {
            s.liveLayerSuspended = false;
            s.liveResumedAt = now;
            big.refreshLiveBackdrop();
        }
        if (big.getScaleX() != scale) big.setScaleX(scale);
        if (big.getScaleY() != scale) big.setScaleY(scale);
        if (big.getTranslationY() != lift) big.setTranslationY(lift);
        // 预热阶段alpha固定0.002；预热有效后由普通通知风格的presence控制View alpha淡入淡出。
        float drawAlpha = Math.max(GLASS_WARM_ALPHA, visibleWeight * glassPresence);
        if (big.getAlpha() != drawAlpha) big.setAlpha(drawAlpha);
        if (source.getAlpha() != 0f) source.setAlpha(0f);
        if (source.getVisibility() != View.INVISIBLE) source.setVisibility(View.INVISIBLE);
        boolean clockTapReady = drawAlpha >= 0.99f && visibleWeight >= 0.99f
                && glassPresence >= 0.99f;
        syncClockTapTarget(s, clockTapReady);
        if (!overlaySuppressed) {
            syncHeaderMotion(source, s);
            syncScrollerMotion(s, layoutWeight);
        }
        boolean fallbackRecovering = !horizontalMove && !overlaySuppressed
                && !s.horizontalActive && s.horizontalExit > 0f;
        // 纵向遮挡（控制中心上角下拉等）解除后从入场量0重新走220ms淡入，不能等Keeper一跳到位。
        boolean growPending = !overlaySuppressed && !detailShowing && !horizontalMove
                && s.reveal >= 1f && !s.retreating && progress > 0.001f && s.clockGrow < 1f;
        boolean animating = !detailShowing && (visibleWeight > 0f || (progress > 0f && s.reveal < 1f)
                || fallbackRecovering || growPending);
        boolean verticalAnimating = !detailShowing && s.reveal >= 1f && s.clockGrow > 0f
                && (s.clockGrow < 1f || (s.retreating && progress > 0f));
        if (fallbackRecovering || verticalAnimating || growPending) postMotionTick(source, s);
        big.setLiveInvalidation(animating);
        if (animating || !s.backdropWarmed) {
            s.backdropWarmed = true;
            big.postInvalidateOnAnimation();
        }
        // 控制中心根页已经完全离屏、通知页本身也已落稳即可取图。不能继续等
        // isControlCenterVisible()：它会滞后到原生分页收尾才变 false，若用户首次返回后
        // 很快再次拖动，窗口会被错过，横向阶段没有快照可显示，只剩背景里的桌面图标。
        // 同时必须等实时层新 RenderEffect 连续呈现稳定材质，避免把刚恢复时的偏亮、
        // 不通透过渡帧固化进快照；220ms后保留48ms去抖，首轮抓取约在实时层恢复后
        // 270ms完成，仍早于首次快速再次拖动。
        boolean snapshotStable = s.reveal >= 1f && s.clockGrow >= 0.999f && !s.retreating
                && progress >= 0.999f && Math.abs(panelDx) <= 0.5f
                && (s.liveResumedAt == 0L || now - s.liveResumedAt >= LIVE_MATERIAL_SETTLE_MS)
                && !ControlCentreModule.isControlCenterOnScreen();
        boolean snapshotTextChanged = s.horizontalSnapshot != null && s.snapshotClockText != null
                && !s.snapshotClockText.contentEquals(source.getText());
        boolean snapshotNeedsCapture = s.horizontalSnapshot == null
                || now >= s.snapshotCacheUntil || snapshotTextChanged;
        if (snapshotStable && !s.snapshotWasActive && snapshotNeedsCapture && s.snapshotView != null) {
            if (s.snapshotStableSince == 0L) s.snapshotStableSince = now;
            if (now - s.snapshotStableSince >= SNAPSHOT_SETTLE_MS) {
                requestHorizontalSnapshot(s, source.getText().toString());
            }
        } else if (!snapshotStable || s.snapshotWasActive || !snapshotNeedsCapture) {
            s.snapshotStableSince = 0L;
        }
    }

    /** 兼容回退：仅当实时横滑不可用时，抓取稳定态画面作为横向翻页的透明字形快照。 */
    private static void requestHorizontalSnapshot(final Saved s, final String clockText) {
        if (s.snapshotCapturePending || SystemClock.uptimeMillis() < s.snapshotRetryAt
                || s.snapshotWasActive || s.overlay == null) return;
        s.snapshotCapturePending = true;
        final int w = GlassClockView.layoutWidth();
        final int h = GlassClockView.layoutHeight();
        final Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Object attachInfo = readHiddenField(s.overlay, "mAttachInfo");
            Object rootImpl = readHiddenField(attachInfo, "mViewRootImpl");
            Surface surface = (Surface) readHiddenField(rootImpl, "mSurface");
            if (surface == null || !surface.isValid()) throw new IllegalStateException("window surface unavailable");
            int[] loc = new int[2];
            s.overlay.getLocationOnScreen(loc);
            Rect srcRect = new Rect(loc[0], loc[1], loc[0] + w, loc[1] + h);
            PixelCopy.request(surface, srcRect, bitmap,
                    new PixelCopy.OnPixelCopyFinishedListener() {
                        @Override public void onPixelCopyFinished(int result) {
                            s.snapshotCapturePending = false;
                            if (result == PixelCopy.SUCCESS && s.overlay != null && s.snapshotView != null) {
                                Bitmap old = s.horizontalSnapshot;
                                if (s.snapshotWasActive && old != null) {
                                    // 手势恰好在异步抓取期间开始：继续用已缓存的快照，过期的目标图丢弃。
                                    bitmap.recycle();
                                    return;
                                }
                                s.overlay.applyGlyphAlpha(bitmap);
                                s.horizontalSnapshot = bitmap;
                                s.snapshotView.setImageBitmap(bitmap);
                                s.snapshotClockText = clockText;
                                s.snapshotCacheUntil = Long.MAX_VALUE;
                                s.snapshotFailureLogged = false;
                                if (old != null && old != bitmap) old.recycle();
                            } else {
                                bitmap.recycle();
                                retryHorizontalSnapshot(s);
                                if (!s.snapshotFailureLogged) {
                                    s.snapshotFailureLogged = true;
                                    XposedBridge.log(TAG + "horizontal snapshot unavailable: result=" + result);
                                }
                            }
                        }
                    }, MAIN);
        } catch (Throwable error) {
            bitmap.recycle();
            retryHorizontalSnapshot(s);
            if (!s.snapshotFailureLogged) {
                s.snapshotFailureLogged = true;
                XposedBridge.log(TAG + "horizontal snapshot request failed: " + error);
            }
        }
    }

    /** 旋转、解锁或 SystemUI 刚换绑窗口时 Surface 可能瞬时无效；保留稳定态重试，不永久放弃横滑跟随。 */
    private static void retryHorizontalSnapshot(Saved s) {
        s.snapshotCapturePending = false;
        s.snapshotRetryAt = SystemClock.uptimeMillis() + SNAPSHOT_RETRY_MS;
    }

    private static Object readHiddenField(Object target, String name) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    /**
     * 定位 ColorOS 原生横向分页的渐进动画。它负责松手后继续平移通知行等参与者；
     * 快照只读取它的实时位移/运行状态，不注册、不修改任何原生动画参与者。
     */
    private static boolean resolveNativeHorizontalAnimation(Saved s) throws Exception {
        if (s.nativeHorizontalAnimation == null) {
            if (!(s.snapshotHost.getParent() instanceof View)) return false;
            Object pager = s.snapshotHost.getParent();
            Object handler = readHiddenField(pager, "touchHandler");
            Object controller = readHiddenField(handler, "this$0");
            Object slid = readHiddenField(controller, "slidSwitchAnimation");
            s.nativeHorizontalAnimation = slid.getClass()
                    .getMethod("getHorizontalTranslationValue").invoke(slid);
        }
        if (s.nativeProgressiveHelper == null) {
            Object progressive = readHiddenField(s.nativeHorizontalAnimation, "progressiveController");
            Object helper = readHiddenField(progressive, "progressiveHelper");
            if (helper != null) s.nativeProgressiveHelper = helper;
        }
        return s.nativeProgressiveHelper != null;
    }

    /** 返回原生回弹是否仍在运行；null 表示状态不可读取，由定时兜底接管交接。 */
    private static Boolean notificationAnimationRunning(Saved s) {
        if (!s.snapshotInNativePage) return null;
        try {
            if (s.nativeHorizontalAnimation == null) resolveNativeHorizontalAnimation(s);
            if (s.nativeHorizontalAnimation == null) return null;
            Object running = s.nativeHorizontalAnimation.getClass()
                    .getMethod("isRunning").invoke(s.nativeHorizontalAnimation);
            return running instanceof Boolean ? (Boolean) running : null;
        } catch (Throwable error) {
            if (!s.progressiveReadFailed) {
                s.progressiveReadFailed = true;
                XposedBridge.log(TAG + "native horizontal animation state unavailable: " + error);
            }
            return null;
        }
    }

    /**
     * ColorOS 横向分页有两层位移：分页器先平移整页，松手时立刻把页面归位，再把尚未走完的
     * 总位移交给 COUI ProgressiveAnimHelper，继续对通知行等内容做弹簧回弹。挂在通知页的
     * 静态快照只会继承第一层，因此这里只读同一个原生动画当前施加在通知行上的第二层位移。
     * 拖动中两层位移相加，大钟与卡片同速；松手交接后读到的是同一组原生弹簧的实时剩余位移。
     */
    private static float notificationContentTranslationX(Saved s) {
        try {
            if (!resolveNativeHorizontalAnimation(s)) return 0f;
            Object participants = readHiddenField(s.nativeProgressiveHelper, "participants");
            Object active = readHiddenField(participants, "activeViews");
            if (!(active instanceof Iterable)) return 0f;
            float rowSum = 0f;
            int rowCount = 0;
            float stackSum = 0f;
            int stackCount = 0;
            for (Object item : (Iterable<?>) active) {
                if (!(item instanceof View)) continue;
                View view = (View) item;
                if (view.getParent() != s.scroller) continue;
                float tx = view.getTranslationX();
                if ("ExpandableNotificationRow".equals(view.getClass().getSimpleName())) {
                    rowSum += tx;
                    rowCount++;
                } else {
                    stackSum += tx;
                    stackCount++;
                }
            }
            if (rowCount > 0) return rowSum / rowCount;
            if (stackCount > 0) return stackSum / stackCount;
            return 0f;
        } catch (Throwable error) {
            if (!s.progressiveReadFailed) {
                s.progressiveReadFailed = true;
                XposedBridge.log(TAG + "native horizontal participant read failed: " + error);
            }
            return 0f;
        }
    }

    /** 横向落稳后只交还实时层并保留最近位图，紧接着再滑动时可以零等待复用。 */
    private static void releaseHorizontalSnapshot(Saved s, long now) {
        s.snapshotWasActive = false;
        s.snapshotStableSince = 0L;
        s.snapshotHoldUntil = 0L;
        s.missingHandoffSince = 0L;
        s.snapshotCacheUntil = now + SNAPSHOT_REUSE_MS;
        if (s.overlay != null) {
            s.overlay.setHorizontalLiveMotion(false, 0f);
            s.overlay.setTranslationX(0f);
        }
        if (s.snapshotView != null) {
            s.snapshotView.setVisibility(View.GONE);
        }
    }

    private static void discardHorizontalSnapshot(Saved s) {
        s.snapshotWasActive = false;
        s.snapshotStableSince = 0L;
        s.snapshotHoldUntil = 0L;
        s.missingHandoffSince = 0L;
        s.snapshotCacheUntil = Long.MAX_VALUE;
        s.snapshotClockText = null;
        if (s.overlay != null) {
            s.overlay.setHorizontalLiveMotion(false, 0f);
            s.overlay.setTranslationX(0f);
        }
        if (s.snapshotView != null) {
            s.snapshotView.setVisibility(View.GONE);
            s.snapshotView.setImageDrawable(null);
        }
        if (s.horizontalSnapshot != null) {
            s.horizontalSnapshot.recycle();
            s.horizontalSnapshot = null;
        }
    }

    /** 字形生长、垂直收回或横向恢复要有自己的逐帧时钟，不能等系统下一次遍历或250ms Keeper。 */
    private static void postMotionTick(final TextView source, final Saved s) {
        if (s.motionTickScheduled || s.overlay == null) return;
        s.motionTickScheduled = true;
        s.overlay.postOnAnimation(new Runnable() {
            @Override public void run() {
                s.motionTickScheduled = false;
                if (s.overlay == null || s.overlay.getParent() == null) return;
                try {
                    syncNativeMotion(source, s);
                } catch (Throwable ignored) {
                }
            }
        });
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
            // 面板在收起、后台旋转或转场中会报告错误的临时高度（例如隐藏态1104px或
            // 全屏高度）。只有通知页已真正可见且展开动画到位后才记录不可变的布局基准；
            // 否则后续按 LIST_DOWN_PX 下移会把列表高度算成负数，通知行全部消失。
            if (!source.getRootView().isShown()) return;
            if (sc.getHeight() <= 0 || sc.getHeight() >= screenHeight - 20) return;
            s.scroller = sc;
            s.scrollerBaseHeight = sc.getHeight();
            s.scrollerBaseTopMargin = ((ViewGroup.MarginLayoutParams) lp).topMargin;
            s.scrollerOriginalLpHeight = lp.height;
            s.notificationMaskEffect = createNotificationMaskEffect();
            XposedBridge.log(TAG + "notification list baseline " + s.scrollerBaseHeight
                    + "px margin=" + s.scrollerBaseTopMargin + " progress=" + openProgress(source));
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

    /**
     * 原生视图兜底：检查通知页在分页器里的兄弟页（控制中心页）状态。
     * 返回 1=兄弟页占满屏并停稳（覆盖通知页）；2=兄弟页仍在屏内但 alpha/scale 正在下降
     * （从控制中心上角按钮纵向下拉时的原生纵向淡出）；0=无兄弟页占屏（通知页正常/横向滑动中）。
     * 不依赖控制中心模块的开关状态或反射字段，模块未接管/字段改名时也能正确遮挡大时钟。
     */
    private static int nativeSiblingState(View page, int screenW) {
        try {
            if (page == null || screenW <= 0 || !(page.getParent() instanceof ViewGroup)) return 0;
            ViewGroup pager = (ViewGroup) page.getParent();
            for (int i = 0; i < pager.getChildCount(); i++) {
                View sibling = pager.getChildAt(i);
                if (sibling == page || !sibling.isShown() || sibling.getVisibility() != View.VISIBLE) continue;
                if (Math.abs(sibling.getTranslationX()) > 0.5f) continue;
                if (sibling.getWidth() < screenW * 0.9f) continue;
                if (sibling.getAlpha() <= 0.01f) continue;
                if (sibling.getAlpha() < 0.999f || sibling.getScaleX() < 0.999f || sibling.getScaleY() < 0.999f) {
                    return 2;
                }
                return 1;
            }
        } catch (Throwable ignored) {
        }
        return 0;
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
            ViewGroup parent = s.overlayLayer != null ? s.overlayLayer
                    : s.overlay.getParent() instanceof ViewGroup ? (ViewGroup) s.overlay.getParent() : null;
            if (parent != null) parent.removeView(s.overlay);
            s.overlay = null;
        }
        if (s.overlayLayer != null && s.overlayLayer.getParent() instanceof ViewGroup) {
            ((ViewGroup) s.overlayLayer.getParent()).removeView(s.overlayLayer);
        }
        s.overlayLayer = null;
        if (s.clockTapTarget != null && s.clockTapTarget.getParent() instanceof ViewGroup) {
            ((ViewGroup) s.clockTapTarget.getParent()).removeView(s.clockTapTarget);
        }
        s.clockTapTarget = null;
        if (s.snapshotView != null && s.snapshotView.getParent() instanceof ViewGroup) {
            ((ViewGroup) s.snapshotView.getParent()).removeView(s.snapshotView);
        }
        s.snapshotView = null;
        s.snapshotHost = null;
        s.snapshotInNativePage = false;
        s.nativeHorizontalAnimation = null;
        s.nativeProgressiveHelper = null;
        if (s.horizontalSnapshot != null) s.horizontalSnapshot.recycle();
        s.horizontalSnapshot = null;
        tv.setVisibility(s.visibility);
        tv.setAlpha(s.alpha);
        tv.requestLayout();
        tv.invalidate();
    }

    private static void applyDate(TextView date) {
        if (date.getWidth() <= 0 || date.getHeight() <= 0) return;
        TextView source = sClock == null ? null : sClock.get();
        float progress = source == null ? 1f : openProgress(source);
        Saved state = source == null ? null : SAVED.get(source);
        boolean horizontalPresence = state != null && state.horizontalPresence;
        DateSaved d = DATE_SAVED.get(date);
        if (d == null) {
            d = new DateSaved(date, horizontalPresence);
            DATE_SAVED.put(date, d);
        }
        ensureDateWatcher(date);
        formatDateText(date, d);
        // 仅在展开稳定时量取居中目标；过渡中父容器带弹簧位移，不能把瞬时位置当基准。
        // 控制中心页可见时父页面正在平移/淡出，更不能用当时位置重算固定坐标。
        if (!d.hasTarget && ControlCentreModule.isControlCenterVisible() && !horizontalPresence) return;
        int layoutWidth = date.getWidth();
        int layoutLeft = date.getLeft();
        int layoutX = layoutXInRoot(date);
        boolean layoutChanged = layoutWidth != d.layoutWidth || layoutLeft != d.layoutLeft
                || layoutX != d.layoutStaticX;
        if (!d.hasTarget || (horizontalPresence && layoutChanged)
                || (!horizontalPresence && !ControlCentreModule.isControlCenterVisible()
                && progress >= 0.999f && Math.abs(footerSpring(source)) < 0.5f)) {
            // 用相对父布局的 left 计算居中目标，不受页面 translationX、第二层弹簧和
            // 原生临时 translationX 影响；横滑途中首次应用或收尾重算都不会把日期钉回
            // 屏幕中央，也不会把原生临时位移误当成基准。
            float baseCenterX = layoutX + layoutWidth * 0.5f;
            float screenCenter = date.getResources().getDisplayMetrics().widthPixels * 0.5f;
            d.targetTx = d.baseTranslationX + screenCenter - baseCenterX;
            d.targetTy = d.baseTranslationY + DATE_DOWN_PX;
            d.layoutWidth = layoutWidth;
            d.layoutLeft = layoutLeft;
            d.layoutStaticX = layoutX;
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
        Saved state = SAVED.get(source);
        boolean horizontalPresence = state != null && state.horizontalPresence;
        float mix = horizontalPresence ? 1f : openProgress(source) * weight;
        float tx = d.baseTranslationX + (d.targetTx - d.baseTranslationX) * mix;
        float ty = d.baseTranslationY + (d.targetTy - d.baseTranslationY) * mix;
        ty -= footerSpring(source) * weight;
        if (date.getTranslationX() != tx) date.setTranslationX(tx);
        if (date.getTranslationY() != ty) date.setTranslationY(ty);
    }

    private static void restoreDate(TextView date) {
        DateSaved d = DATE_SAVED.remove(date);
        if (d == null) return;
        try {
            CharSequence cs = date.getText();
            String current = cs == null ? "" : cs.toString();
            String raw = current.equals(d.formattedText) ? d.rawText : current;
            d.settingText = true;
            try {
                if (!current.equals(raw)) date.setText(raw);
                if (Math.abs(date.getTextSize() - d.originalTextSize) > 0.5f) {
                    date.setTextSize(TypedValue.COMPLEX_UNIT_PX, d.originalTextSize);
                }
            } finally {
                d.settingText = false;
            }
        } catch (Throwable ignored) {
        }
        date.setTranslationX(d.baseTranslationX);
        date.setTranslationY(d.baseTranslationY);
        if (date.getAlpha() != d.baseAlpha) date.setAlpha(d.baseAlpha);
    }

    /** 沿父链累加布局 left，得到不受任何 translation/动画驱动的静态屏幕 x。 */
    private static int layoutXInRoot(View view) {
        int x = 0;
        View cur = view;
        while (cur != null) {
            x += cur.getLeft();
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return x;
    }

    /** 原生日期每分钟更新时会在 afterTextChanged 里同步重排，避免时区前缀被覆盖。 */
    private static void ensureDateWatcher(final TextView date) {
        synchronized (DATE_WATCHED) {
            if (DATE_WATCHED.containsKey(date)) return;
            DATE_WATCHED.put(date, Boolean.TRUE);
        }
        date.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                onDateTextChanged(date);
            }
        });
    }

    private static void onDateTextChanged(final TextView date) {
        try {
            if (sDate == null || sDate.get() != date) return;
            Context ctx = date.getContext();
            if (!enabled(ctx) || isClockHidden(ctx)) return;
            DateSaved d = DATE_SAVED.get(date);
            if (d == null || d.settingText) return;
            if (!formatDateText(date, d)) return;
            date.post(new Runnable() {
                @Override public void run() {
                    if (sDate != null && sDate.get() == date) applyDate(date);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 复刻时钟 App 时钟的日期行（TimeInfoBuilder.d 的日期/星期/农历）：
     * 中文环境为 DateFormat “MMMd日” + 两个空格 + 周几 + 两个空格 + 农历月日，
     * 即“12月27日  周日  冬月十九”；其它语言为本地化 “EEEMMMd”。
     * 字号放大并在可用宽度内自适应，颜色、字体、字重、居中和动画仍沿用原生日期视图。
     */
    private static boolean formatDateText(TextView date, DateSaved d) {
        if (d.settingText) return false;
        CharSequence cs = date.getText();
        String current = cs == null ? "" : cs.toString();
        String raw = !d.formattedText.isEmpty() && current.equals(d.formattedText)
                ? d.rawText : current;
        if (raw.isEmpty()) return false;
        String target = clockDateLine(date.getContext());
        if (target == null || target.trim().isEmpty()) return false;
        DisplayMetrics dm = date.getResources().getDisplayMetrics();
        float basePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                DATE_TEXT_SIZE_SP, dm);
        float minPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                DATE_MIN_TEXT_SIZE_SP, dm);
        float textPx = basePx;
        TextPaint measure = new TextPaint(date.getPaint());
        measure.setTextSize(basePx);
        float measured = measure.measureText(target);
        float available = dm.widthPixels
                - 2f * Math.max(24f * dm.density, dm.widthPixels * 0.06f);
        if (available > 0f && measured > available) {
            textPx = Math.max(minPx, basePx * available / measured);
        }
        boolean textChanged = !target.equals(current);
        boolean sizeChanged = Math.abs(date.getTextSize() - textPx) > 0.5f;
        d.rawText = raw;
        d.formattedText = target;
        if (!textChanged && !sizeChanged) return false;
        d.settingText = true;
        try {
            if (sizeChanged) date.setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx);
            if (textChanged) date.setText(target);
        } finally {
            d.settingText = false;
        }
        d.hasTarget = false;
        return true;
    }

    /** 时钟 App 使用应用资源当前 Locale；SystemUI 中取当前生效配置的首选 Locale。 */
    private static Locale appLocale(Context context) {
        try {
            Configuration config = context.getResources().getConfiguration();
            if (config != null && config.getLocales() != null
                    && !config.getLocales().isEmpty()) {
                return config.getLocales().get(0);
            }
        } catch (Throwable ignored) {
        }
        return Locale.getDefault();
    }

    private static boolean isTraditionalChinese(Locale locale) {
        String script = locale.getScript();
        if (script != null && !script.isEmpty()) {
            return "Hant".equalsIgnoreCase(script);
        }
        String country = locale.getCountry();
        return "TW".equalsIgnoreCase(country) || "HK".equalsIgnoreCase(country)
                || "MO".equalsIgnoreCase(country);
    }

    /**
     * 时钟 App 时钟日期行原文。中文：DateFormat “MMMd日” + 两个空格 + 周几 + 两个空格 + 农历；
     * 其它语言：本地化 “EEEMMMd”（如英文 “Sun, Dec 27”），并替换中文逗号。
     */
    private static String clockDateLine(Context context) {
        Calendar calendar = Calendar.getInstance();
        Locale locale = appLocale(context);
        String dateText = "";
        try {
            String language = locale.getLanguage();
            if (language != null && language.endsWith("zh")) {
                CharSequence datePart = DateFormat.format("MMMd日", calendar);
                String[] weekdays = isTraditionalChinese(locale)
                        ? CLOCK_WEEKDAYS_TRADITIONAL : CLOCK_WEEKDAYS_SIMPLIFIED;
                int index = (calendar.get(Calendar.DAY_OF_WEEK) + 5) % 7;
                dateText = datePart + "  " + weekdays[index];
                String lunar = lunarDateText(calendar, locale);
                if (!lunar.isEmpty()) dateText = dateText + "  " + lunar;
            } else {
                String pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(),
                        "EEEMMMd");
                dateText = DateFormat.format(pattern, calendar).toString().trim();
            }
        } catch (Throwable ignored) {
        }
        dateText = dateText.replace("，", " ");
        return dateText;
    }

    /** 当前公历日期的农历月日，如“冬月十九”；闰月为“闰X月”，与时钟 App 的写法一致。 */
    private static String lunarDateText(Calendar calendar, Locale locale) {
        try {
            ChineseCalendar lunar = new ChineseCalendar(
                    android.icu.util.TimeZone.getTimeZone(calendar.getTimeZone().getID()), locale);
            lunar.setTimeInMillis(calendar.getTimeInMillis());
            int month = lunar.get(android.icu.util.Calendar.MONTH);
            int day = lunar.get(android.icu.util.Calendar.DAY_OF_MONTH);
            boolean leap = lunar.get(android.icu.util.Calendar.IS_LEAP_MONTH) != 0;
            if (month < 0 || month >= CLOCK_LUNAR_MONTHS.length
                    || day < 1 || day > CLOCK_LUNAR_DAYS.length) {
                return "";
            }
            return (leap ? "闰" : "") + CLOCK_LUNAR_MONTHS[month] + CLOCK_LUNAR_DAYS[day - 1];
        } catch (Throwable ignored) {
            return "";
        }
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
        final float originalTextSize;
        String rawText = "";
        String formattedText = "";
        boolean settingText;
        float targetTx, targetTy;
        int layoutWidth, layoutLeft, layoutStaticX;
        boolean hasTarget;
        boolean hiddenForControlCenter;
        DateSaved(TextView tv, boolean horizontalPresence) {
            // 原生日期在静止态的 translationX 为 0；控制中心/横滑途中读取到的非零值
            // 只是临时动画位移，不能记录成基准。
            baseTranslationX = 0f;
            if (horizontalPresence) {
                // 横滑途中首次绑定日期时，原生可能正把临时 translationX 施加在日期上；
                // 不能把它记录成基准位移，否则会永久偏移居中目标。
                baseTranslationY = 0f;
                baseAlpha = 1f;
            } else {
                baseTranslationY = tv.getTranslationY();
                baseAlpha = tv.getAlpha();
            }
            originalTextSize = tv.getTextSize();
        }
    }

    private static final class Saved {
        final int visibility;
        final float alpha;
        GlassClockView overlay;
        FrameLayout overlayLayer;
        View clockTapTarget;
        ImageView snapshotView;
        View snapshotHost;
        Object nativeHorizontalAnimation;
        Object nativeProgressiveHelper;
        boolean progressiveReadFailed;
        Bitmap horizontalSnapshot;
        boolean snapshotCapturePending;
        boolean snapshotFailureLogged;
        long snapshotRetryAt;
        String snapshotClockText;
        long snapshotCacheUntil = Long.MAX_VALUE;
        boolean snapshotWasActive;
        long missingHandoffSince;
        boolean snapshotInNativePage;
        long snapshotHoldUntil;
        long snapshotStableSince;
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
        /** 原生展开进度(0→1)*reveal，驱动日期、状态行、通知列表的让位与回位。 */
        float glassMix;
        float lastProgress;
        boolean retreating;
        boolean backdropWarmed;
        boolean liveLayerSuspended;
        long liveResumedAt;
        boolean horizontalActive;
        float horizontalExit;
        long horizontalLastTime;
        float pageRestX = Float.NaN;
        int[] tmpLoc;
        boolean nativeHorizontal;
        boolean horizontalPresence;
        boolean awaitingVerticalSettle;
        boolean motionTickScheduled;
        long lastFrameTime;
        long revealStart;
        float reveal;
        /** 纵向presence量：预热后0→1淡入、轻缩并上提；收起时随原生进度1→0淡出回落。 */
        float clockGrow;
        Saved(TextView tv) {
            visibility = tv.getVisibility();
            alpha = tv.getAlpha();
        }
    }
}
