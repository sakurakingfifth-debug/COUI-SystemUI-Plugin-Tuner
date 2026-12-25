package com.panl.hook.plugin.tuner.feature;

import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 原生通知中心的大时钟样式：保留原生字体、字重、颜色和材质，只改变版式。
 *
 * <p>开启后把原生左上角 qs_footer_clock 等比放大到约 2.65 倍并水平居中，日期同样居中，
 * 同步增高上方容器为运营商/通知列表让位。关闭时还原全部 LayoutParams、字号、重力、
 * 平移及原始高度。不需要重启 SystemUI：ContentObserver 监听设置变化后实时应用或还原。</p>
 */
public final class NotificationLargeClockHook {
    public static final String K_LARGE_CLOCK = "fct_cc_large_clock";
    private static final String OLD_KEY = "fct_cc_glass_clock";
    private static final String TAG = "[FCT-LargeClock] ";
    /**
     * 参考桌面“时钟插件”实测：数字区约 935×660 px（宽高比约 1.42）。
     * 原生粗体时间约 318×114 px，因此水平放 2.95 倍、垂直放 5.6 倍，
     * 得到约 938×638 px 的大时钟。
     */
    private static final float SCALE_X = 2.95f;
    private static final float SCALE_Y = 5.6f;
    private static final Map<TextView, Saved> SAVED =
            Collections.synchronizedMap(new WeakHashMap<TextView, Saved>());
    private static volatile WeakReference<TextView> sClock;
    private static volatile WeakReference<TextView> sDate;
    private static final Map<TextView, DateSaved> DATE_SAVED =
            Collections.synchronizedMap(new WeakHashMap<TextView, DateSaved>());
    private static volatile ContentObserver sObserver;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable KEEPER = new Runnable() {
        @Override public void run() {
            TextView tv = sClock == null ? null : sClock.get();
            if (tv == null) return;
            if (enabled(tv.getContext())) {
                apply(tv);
                MAIN.postDelayed(this, 160L);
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
                            if (enabled(tv.getContext())) applyDate(tv);
                            else restoreDate(tv);
                        } else if ("qs_footer_clock".equals(name)) {
                            sClock = new WeakReference<>(tv);
                            ensureObserver(tv.getContext());
                            if (enabled(tv.getContext())) apply(tv);
                            else restore(tv);
                        }
                        tv.post(NotificationLargeClockHook::refresh);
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

    /** 监听设置本身，UI 写入成功后由当前 SystemUI 进程直接重排，不需要杀进程。 */
    private static void ensureObserver(Context context) {
        if (sObserver != null) return;
        synchronized (NotificationLargeClockHook.class) {
            if (sObserver != null) return;
            Context app = context.getApplicationContext();
            final Handler main = new Handler(Looper.getMainLooper());
            ContentObserver observer = new ContentObserver(main) {
                @Override public void onChange(boolean selfChange, Uri uri) {
                    refresh();
                }
                @Override public void onChange(boolean selfChange) {
                    refresh();
                }
            };
            app.getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor(K_LARGE_CLOCK), false, observer);
            // 清理旧版试验开关，避免遗留键值影响后续判断。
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
            if (tv != null) { if (on) apply(tv); else restore(tv); }
            TextView date = sDate == null ? null : sDate.get();
            if (date != null) { if (on) applyDate(date); else restoreDate(date); }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "refresh failed: " + t);
        }
    }

    private static void apply(TextView tv) {
        Saved s = SAVED.get(tv);
        if (tv.getHeight() <= 0 || tv.getWidth() <= 0) {
            tv.postDelayed(NotificationLargeClockHook::refresh, 100L);
            return;
        }
        if (s == null || s.height <= 0) {
            s = new Saved(tv);
            SAVED.put(tv, s);
        }
        // 不改字号本身：恢复系统自动字号，再对原生白字整体做矢量式视图缩放，材质完全不变。
        tv.setAutoSizeTextTypeWithDefaults(s.autoSizeType);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, s.textSize);
        tv.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        tv.setSingleLine(true);
        tv.setPivotX(tv.getWidth() * 0.5f);
        tv.setPivotY(0f);
        tv.setScaleX(SCALE_X);
        tv.setScaleY(SCALE_Y);
        // 原生时间是左对齐的宽 TextView；仅移动绘制位置使其在屏幕中轴居中，不改布局槽位与点击区域。
        float clockCenter = tv.getLeft() + tv.getWidth() * 0.5f;
        float screenCenter = tv.getResources().getDisplayMetrics().widthPixels * 0.5f;
        tv.setTranslationX(s.translationX + (screenCenter - clockCenter));
        ViewGroup.LayoutParams lp = tv.getLayoutParams();
        if (lp != null) lp.height = Math.round(s.height * SCALE_Y);
        int extra = Math.max(0, Math.round(s.height * (SCALE_Y - 1f)));
        if (s.growth.isEmpty()) growParent(tv, s, extra);
        tv.requestLayout();
        tv.invalidate();
        MAIN.removeCallbacks(KEEPER);
        MAIN.postDelayed(KEEPER, 160L);
    }

    /** 时钟变大后需要把上方按钮区、头部与通知栈的实际测量高度一起增加，通知卡片随之下移。 */
    private static void growParent(View clock, Saved saved, int extra) {
        View child = clock;
        for (int depth = 0; depth < 5 && child.getParent() instanceof View; depth++) {
            View parent = (View) child.getParent();
            ViewGroup.LayoutParams plp = parent.getLayoutParams();
            if (plp == null || parent.getHeight() <= 0) break;
            Growth g = new Growth(parent, plp.height, parent.getHeight());
            saved.growth.add(g);
            plp.height = g.originalLpHeight >= 0
                    ? g.originalLpHeight + extra : g.measuredHeight + extra;
            parent.requestLayout();
            child = parent;
        }
    }

    private static void restore(TextView tv) {
        MAIN.removeCallbacks(KEEPER);
        Saved s = SAVED.remove(tv);
        if (s == null) return;
        tv.setScaleX(s.scaleX);
        tv.setScaleY(s.scaleY);
        tv.setPivotX(s.pivotX);
        tv.setPivotY(s.pivotY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, s.textSize);
        tv.setAutoSizeTextTypeWithDefaults(s.autoSizeType);
        tv.setGravity(s.gravity);
        tv.setSingleLine(s.singleLine);
        tv.setTranslationX(s.translationX);
        ViewGroup.LayoutParams lp = tv.getLayoutParams();
        if (lp != null) lp.height = s.lpHeight;
        for (Growth g : s.growth) {
            ViewGroup.LayoutParams plp = g.view.getLayoutParams();
            if (plp != null) plp.height = g.originalLpHeight;
            g.view.requestLayout();
        }
        tv.requestLayout();
        tv.invalidate();
    }

    private static void applyDate(TextView date) {
        DateSaved d = DATE_SAVED.get(date);
        if (d == null) {
            d = new DateSaved(date);
            DATE_SAVED.put(date, d);
        }
        date.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        float center = date.getLeft() + date.getWidth() * 0.5f;
        float screenCenter = date.getResources().getDisplayMetrics().widthPixels * 0.5f;
        date.setTranslationX(d.translationX + (screenCenter - center));
        date.invalidate();
    }

    private static void restoreDate(TextView date) {
        DateSaved d = DATE_SAVED.remove(date);
        if (d == null) return;
        date.setGravity(d.gravity);
        date.setTranslationX(d.translationX);
        date.invalidate();
    }

    private static final class DateSaved {
        final int gravity;
        final float translationX;
        DateSaved(TextView tv) {
            gravity = tv.getGravity();
            translationX = tv.getTranslationX();
        }
    }

    private static final class Growth {
        final View view;
        final int originalLpHeight, measuredHeight;
        Growth(View view, int originalLpHeight, int measuredHeight) {
            this.view = view;
            this.originalLpHeight = originalLpHeight;
            this.measuredHeight = measuredHeight;
        }
    }

    private static final class Saved {
        final float textSize;
        final float scaleX, scaleY, pivotX, pivotY;
        final int gravity, lpHeight, height, autoSizeType;
        final boolean singleLine;
        final float translationX;
        final List<Growth> growth = new ArrayList<>();
        Saved(TextView tv) {
            textSize = tv.getTextSize();
            scaleX = tv.getScaleX();
            scaleY = tv.getScaleY();
            pivotX = tv.getPivotX();
            pivotY = tv.getPivotY();
            gravity = tv.getGravity();
            autoSizeType = tv.getAutoSizeTextType();
            singleLine = tv.isSingleLine();
            translationX = tv.getTranslationX();
            height = tv.getHeight();
            ViewGroup.LayoutParams lp = tv.getLayoutParams();
            lpHeight = lp == null ? -2 : lp.height;
        }
    }
}
