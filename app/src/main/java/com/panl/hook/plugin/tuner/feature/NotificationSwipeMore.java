package com.panl.hook.plugin.tuner.feature;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

import immo.controlcentre.ControlCentreModule;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 52.18 “上滑查看更多通知范围”的全屏手势扩展。
 *
 * <p>原生通知面板只有从少数已接受的起点向上拖才会滚动通知列表；在其它区域会被上层手势
 * 判为收起，或由通知行消费而错过纵向拖动。这里在 NotificationShadeWindowView 的
 * dispatchTouchEvent 入口旁听整个通知窗口：按下时先放行原点击链路；只有起点落在自定义范围、
 * 仍有下方通知，并且已确认是明显向上纵向拖动后，才给原目标补一个 CANCEL、接管本次手势，
 * 把位移写入原生 NotificationStackScrollLayout.ownScrollY。单击、长按、通知按钮、时钟点击、
 * 横向分页及列表到底后的原厂收起都不会被替换。</p>
 */
public final class NotificationSwipeMore {
    private static final String TAG = "[FCT-SwipeMore] ";
    private static final String SHADE_ROOT = "com.android.systemui.shade.NotificationShadeWindowView";
    private static boolean sInstalled;
    private static boolean sTracking;
    private static boolean sClaimed;
    private static boolean sInjectingCancel;
    private static View sScroller;
    private static float sDownX;
    private static float sDownY;
    private static float sLastY;
    private static int sRangePercent;
    private static boolean sLoggedClaim;

    private NotificationSwipeMore() {
    }

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        try {
            Class<?> root = Class.forName(SHADE_ROOT, false, cl);
            XposedBridge.hookMethod(root.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class),
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            beforeDispatch((View) param.thisObject,
                                    (MotionEvent) param.args[0], param);
                        }
                    });
            XposedBridge.log(TAG + "installed on shade root");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "install failed: " + t);
        }
    }

    private static void reset() {
        sTracking = false;
        sClaimed = false;
        sScroller = null;
        sLoggedClaim = false;
    }

    /** 在通知窗口里找原生通知栈；只在 ACTION_DOWN 时执行一次。 */
    private static View findScroller(View view) {
        if (view == null) return null;
        if (view.getClass().getName().endsWith("NotificationStackScrollLayout")) return view;
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = findScroller(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    private static boolean hasMore(View scroller) {
        try {
            int current = (Integer) XposedHelpers.callMethod(scroller, "getOwnScrollY");
            int range = (Integer) XposedHelpers.callMethod(scroller, "getScrollRange");
            return range > 0 && current < range;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean canOwn(View scroller, float rawY, int range) {
        Context context = scroller.getContext();
        if (range <= 0 || !NotificationLargeClockHook.enabled(context)
                || NotificationLargeClockHook.isKeyguardLocked(context)
                || ControlCentreModule.isControlCenterVisible()
                || !NotificationLargeClockHook.coversSwipeMoreY(context, rawY, range)) return false;
        try {
            Object expanded = XposedHelpers.callMethod(scroller, "getIsExpanded");
            if (!(expanded instanceof Boolean) || !((Boolean) expanded)) return false;
        } catch (Throwable ignored) {
            return false;
        }
        return hasMore(scroller);
    }

    private static boolean isUpwardDrag(View view, MotionEvent event) {
        float dx = event.getRawX() - sDownX;
        float dy = event.getRawY() - sDownY;
        int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        return dy < -slop && -dy > Math.abs(dx);
    }

    private static void logClaim(String path) {
        if (sLoggedClaim) return;
        sLoggedClaim = true;
        try {
            int current = (Integer) XposedHelpers.callMethod(sScroller, "getOwnScrollY");
            int range = (Integer) XposedHelpers.callMethod(sScroller, "getScrollRange");
            XposedBridge.log(TAG + "claim path=" + path + " startY=" + sDownY
                    + " rangePercent=" + sRangePercent + " scroll=" + current + "/" + range);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把原目标已经收到的 DOWN 终结为 CANCEL，避免接管后按钮/通知行/时钟目标保持按下态。
     * invokeOriginalMethod 绕过本 Hook，并借 sInjectingCancel 防止取消事件再次进入接管逻辑。
     */
    private static void cancelOriginalGesture(XC_MethodHook.MethodHookParam param, MotionEvent source) {
        sInjectingCancel = true;
        MotionEvent cancel = null;
        try {
            cancel = MotionEvent.obtain(source);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            XposedBridge.invokeOriginalMethod(param.method, param.thisObject, new Object[]{cancel});
        } catch (Throwable t) {
            XposedBridge.log(TAG + "cancel original gesture failed: " + t);
        } finally {
            if (cancel != null) cancel.recycle();
            sInjectingCancel = false;
        }
    }

    private static void beforeDispatch(View view, MotionEvent event,
                                       XC_MethodHook.MethodHookParam param) {
        if (sInjectingCancel) return;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            View scroller = findScroller(view);
            if (scroller == null) return;
            int range = NotificationLargeClockHook.swipeMoreRange(view.getContext());
            if (!canOwn(scroller, event.getRawY(), range)) return;
            sScroller = scroller;
            sRangePercent = range;
            sTracking = true;
            sDownX = event.getRawX();
            sDownY = event.getRawY();
            sLastY = sDownY;
            return;
        }
        if (!sTracking) return;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!sClaimed && isUpwardDrag(view, event) && hasMore(sScroller)) {
                sClaimed = true;
                sLastY = sDownY;
                logClaim("shade-root");
                cancelOriginalGesture(param, event);
            }
            if (sClaimed) {
                float scrollDy = sLastY - event.getRawY();
                sLastY = event.getRawY();
                NotificationLargeClockHook.scrollNotificationList(sScroller, scrollDy);
                param.setResult(true);
            }
            return;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (sClaimed) param.setResult(true);
            reset();
        }
    }
}
