package com.panl.hook.plugin.tuner.feature;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import com.panl.hook.plugin.tuner.AppCtx;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 软件商店（com.heytap.market）原生“我的”页推荐区开关。
 *
 * 页面由 CardApiRecycleViewAdapter 动态下发，标题“在这里，继续探索”及下面的推荐应用
 * 都在同一个 mine_list_view 中。这里不篡改服务器数据/登录/下载逻辑，只在视图挂载后
 * 隐藏该推荐区的连续卡片；关闭开关会恢复原来的可见性并重新布局。
 */
public final class MarketHooks {
    private static final String TAG = "[FCT-Market] ";
    public static final String K_HIDE_EXPLORE = "fct_market_hide_explore";
    private static final int ID_MINE_LIST = 0x7f0907e8;
    private static final int ID_CARD_CONTAINER = 0x7f090227;
    private static final int ID_APP_ITEM = 0x7f090e66;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Activity, Boolean> ATTACHED = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> PENDING = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Integer> HIDDEN = Collections.synchronizedMap(new WeakHashMap<>());

    private MarketHooks() {}

    public static void install(ClassLoader cl) {
        try {
            XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!(p.thisObject instanceof Activity)) return;
                    Activity a = (Activity) p.thisObject;
                    if (a.getClass().getName().startsWith("com.heytap.market")) attach(a);
                }
            });
            XposedBridge.log(TAG + "hooks installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "install failed: " + t);
        }
    }

    private static void attach(final Activity activity) {
        try {
            if (ATTACHED.containsKey(activity)) { schedule(activity); return; }
            ATTACHED.put(activity, Boolean.TRUE);
            final View decor = activity.getWindow().getDecorView();
            decor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() { schedule(activity); }
            });
            decor.getViewTreeObserver().addOnScrollChangedListener(new ViewTreeObserver.OnScrollChangedListener() {
                @Override public void onScrollChanged() { schedule(activity); }
            });
            XposedBridge.log(TAG + "attached " + activity.getClass().getName());
            schedule(activity);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "attach failed: " + t);
        }
    }

    private static void schedule(final Activity activity) {
        final View decor;
        try { decor = activity.getWindow().getDecorView(); } catch (Throwable t) { return; }
        synchronized (PENDING) { if (PENDING.containsKey(decor)) return; PENDING.put(decor, Boolean.TRUE); }
        MAIN.postDelayed(() -> {
            synchronized (PENDING) { PENDING.remove(decor); }
            try { apply(activity, decor); } catch (Throwable t) { XposedBridge.log(TAG + "apply failed: " + t); }
        }, 32L);
    }

    private static boolean enabled(Context c) {
        try { return Settings.Global.getInt(c.getContentResolver(), K_HIDE_EXPLORE, 0) != 0; }
        catch (Throwable t) { return false; }
    }

    private static void apply(Activity activity, View decor) {
        boolean on = enabled(activity);
        int mineId = resolveId(activity, "mine_list_view", ID_MINE_LIST);
        int cardId = resolveId(activity, "card_container", ID_CARD_CONTAINER);
        int itemId = resolveId(activity, "v_app_item", ID_APP_ITEM);
        ViewGroup rv = findMineList(decor, mineId);
        Set<View> targets = Collections.newSetFromMap(new IdentityHashMap<>());
        if (on && rv != null) collectTargets(rv, targets, cardId, itemId);

        boolean changed = false;
        // 恢复不再属于推荐区的视图（关闭开关、列表回收复用、离开“我的”页）。
        synchronized (HIDDEN) {
            java.util.Iterator<Map.Entry<View, Integer>> it = HIDDEN.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<View, Integer> e = it.next();
                View v = e.getKey();
                if (!targets.contains(v)) {
                    try { v.setVisibility(e.getValue()); } catch (Throwable ignored) {}
                    it.remove();
                    changed = true;
                }
            }
            for (View v : targets) {
                if (!HIDDEN.containsKey(v)) {
                    HIDDEN.put(v, v.getVisibility());
                    v.setVisibility(View.GONE);
                    changed = true;
                }
            }
        }
        if (changed) {
            if (rv != null) rv.requestLayout();
            XposedBridge.log(TAG + "recommend region " + (on ? "hidden" : "restored")
                    + " targets=" + targets.size());
        }
    }

    private static int resolveId(Context c, String name, int fallback) {
        try {
            int id = c.getResources().getIdentifier(name, "id", c.getPackageName());
            return id != 0 ? id : fallback;
        } catch (Throwable t) { return fallback; }
    }

    private static ViewGroup findMineList(View v, int id) {
        if (v.getId() == id && v instanceof ViewGroup) return (ViewGroup) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ViewGroup found = findMineList(g.getChildAt(i), id);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void collectTargets(ViewGroup rv, Set<View> out, int cardId, int itemId) {
        int start = -1;
        for (int i = 0; i < rv.getChildCount(); i++) {
            if (hasText(rv.getChildAt(i), "在这里，继续探索")) { start = i; break; }
        }
        if (start < 0) return;
        for (int i = start; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (i == start) { out.add(child); continue; }
            if (child.findViewById(cardId) != null && child.findViewById(itemId) != null) {
                out.add(child);
            } else {
                break;
            }
        }
    }

    private static boolean hasText(View v, String text) {
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            if (cs != null && cs.toString().contains(text)) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (hasText(g.getChildAt(i), text)) return true;
        }
        return false;
    }
}
