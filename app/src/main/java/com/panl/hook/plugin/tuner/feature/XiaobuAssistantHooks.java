package com.panl.hook.plugin.tuner.feature;

import android.content.Context;
import android.provider.Settings;
import android.view.View;
import android.view.ViewParent;

import com.panl.hook.plugin.tuner.AppCtx;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 小布助手（com.heytap.speechassist）年度报告推荐卡片精简。
 *
 * <p>严格匹配“小布年度报告 / 默契‘布’止一点”，只去掉这一种运营推荐：
 * 语音浮层在 NewCuiStartRecommendView.setData 消费数据前过滤；首页 NowNext 卡片在
 * NowCardIconTextView.setContent 真正渲染文本前隐藏该卡片及外层容器，避免首帧闪现。
 * 普通问小布建议、待办、资讯日报与其它 Now 卡片不动。</p>
 *
 * <p>目标应用 13.5.2 的用户态进程。开关关闭时不替换任何数据、不隐藏视图；UI 保存后
 * 通过 root 强停小布助手，重新打开即恢复原始数据并重新加载模块。</p>
 */
public final class XiaobuAssistantHooks {
    private static final String TAG = "[FCT-Xiaobu] ";
    public static final String K_HIDE_ANNUAL_REPORT = "fct_xiaobu_hide_annual_report";
    private static final String PKG = "com.heytap.speechassist";
    private static final String NOW_CARD_TEXT = "com.oplus.nownext.now.childcard.nowcard.NowCardIconTextView";
    private static final String RECOMMEND_VIEW = "com.heytap.speechassist.cui.recommend.NewCuiStartRecommendView";
    private static final String ID_NOW_CARD_CONTAINER = "now_card_container";

    private static volatile Context sAppContext;
    private static final Map<View, Integer> HIDDEN_NOW_ROOTS =
            Collections.synchronizedMap(new WeakHashMap<View, Integer>());
    private static final Map<View, Integer> HIDDEN_RECOMMEND_VIEWS =
            Collections.synchronizedMap(new WeakHashMap<View, Integer>());
    private static final Set<String> LOGGED = Collections.synchronizedSet(new HashSet<String>());

    private XiaobuAssistantHooks() {
    }

    public static void install(ClassLoader cl) {
        sAppContext = AppCtx.current();
        boolean recommend = hookRecommendations(cl);
        boolean nowCard = hookNowCardText(cl);
        XposedBridge.log(TAG + "hooks installed recommend=" + recommend
                + " nowCard=" + nowCard);
    }

    /** 设置切换后清掉旧进程内的推荐数据；由模块 UI 在保存成功后调用。 */
    public static void reloadHostAsync() {
        new Thread(() -> {
            for (String su : new String[]{"/product/bin/su", "/debug_ramdisk/su", "/system/bin/su"}) {
                try {
                    Process p = Runtime.getRuntime().exec(
                            new String[]{su, "-c", "am force-stop " + PKG});
                    if (p.waitFor() == 0) return;
                } catch (Throwable ignored) {
                }
            }
        }, "FCT-Xiaobu-Reload").start();
    }

    /**
     * 语音浮层底部的提问推荐。setData 同时负责测高和创建所有条目，所以必须在原方法
     * 消费列表前过滤，不能等视图创建后只设 GONE（否则仍留空白高度和小圆点）。
     */
    private static boolean hookRecommendations(ClassLoader cl) {
        try {
            Class<?> cls = Class.forName(RECOMMEND_VIEW, false, cl);
            Method target = null;
            for (Method m : cls.getDeclaredMethods()) {
                if (!m.getName().equals("setData") || m.getParameterCount() != 1) continue;
                if (List.class.isAssignableFrom(m.getParameterTypes()[0])) {
                    target = m;
                    break;
                }
            }
            if (target == null) throw new NoSuchMethodException(RECOMMEND_VIEW + ".setData(List)");
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        View host = p.thisObject instanceof View ? (View) p.thisObject : null;
                        if (!(p.args[0] instanceof List)) return;
                        Context context = ensureContext(host);
                        if (!enabled(context)) {
                            if (host != null) restore(host, HIDDEN_RECOMMEND_VIEWS);
                            return;
                        }
                        List<?> source = (List<?>) p.args[0];
                        if (source.isEmpty()) return;
                        ArrayList<Object> kept = new ArrayList<>(source.size());
                        int removed = 0;
                        for (Object item : source) {
                            if (isAnnualReportRecommendation(item)) removed++;
                            else kept.add(item);
                        }
                        if (removed == 0) return;
                        p.args[0] = kept;
                        if (host != null) {
                            if (kept.isEmpty()) hide(host, HIDDEN_RECOMMEND_VIEWS);
                            else restore(host, HIDDEN_RECOMMEND_VIEWS);
                        }
                        logOnce("recommend-filtered", TAG + "annual report recommendations removed="
                                + removed + "/" + source.size() + " kept=" + kept.size());
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "recommend filter failed: " + t);
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "recommend hook unavailable: " + t);
            return false;
        }
    }

    private static boolean isAnnualReportRecommendation(Object item) {
        if (item == null) return false;
        for (String name : new String[]{"query", "subTitle", "title", "displayText", "displayQuery"}) {
            try {
                Field field = item.getClass().getField(name);
                Object value = field.get(item);
                if (value instanceof CharSequence && isAnnualReport((CharSequence) value)) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /**
     * 兜底：如果某版本把 now card 从另一路径塞进 NowCardIconTextView，就在 setContent
     * 真正渲染文本前隐藏该卡片；匹配在 before 阶段完成，避免首帧先显示年度报告。
     */
    private static boolean hookNowCardText(ClassLoader cl) {
        try {
            Class<?> cls = Class.forName(NOW_CARD_TEXT, false, cl);
            Method target = null;
            for (Method m : cls.getDeclaredMethods()) {
                if (!m.getName().equals("setContent") || m.getParameterCount() != 4) continue;
                if (m.getParameterTypes()[0] == String.class && View.class.isAssignableFrom(m.getParameterTypes()[1])) {
                    target = m;
                    break;
                }
            }
            if (target == null) throw new NoSuchMethodException(NOW_CARD_TEXT + ".setContent");
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        View root = p.args[1] instanceof View ? (View) p.args[1] : null;
                        if (root == null || !(p.args[0] instanceof CharSequence)) return;
                        Context context = ensureContext(root);
                        if (!enabled(context)) {
                            restore(root, HIDDEN_NOW_ROOTS);
                            return;
                        }
                        if (isAnnualReport((CharSequence) p.args[0])) {
                            hide(root, HIDDEN_NOW_ROOTS);
                            View container = findAncestorById(root, ID_NOW_CARD_CONTAINER);
                            if (container != null) hide(container, HIDDEN_NOW_ROOTS);
                            logOnce("view-fallback", TAG + "annual report now card hidden by content fallback");
                        } else {
                            restore(root, HIDDEN_NOW_ROOTS);
                            // 年度页可能已经轮出；视图兜底隐藏的整块容器要恢复，避免其它 Now 卡被带走。
                            restoreAll(HIDDEN_NOW_ROOTS);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "now card fallback failed: " + t);
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "now card fallback unavailable: " + t);
            return false;
        }
    }

    private static View findAncestorById(View from, String entryName) {
        try {
            int id = from.getResources().getIdentifier(entryName, "id", PKG);
            if (id == 0) return null;
            ViewParent parent = from.getParent();
            for (int depth = 0; parent instanceof View && depth < 24; depth++) {
                View v = (View) parent;
                if (v.getId() == id) return v;
                parent = v.getParent();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void hide(View view, Map<View, Integer> records) {
        if (view == null) return;
        synchronized (records) {
            if (!records.containsKey(view)) records.put(view, view.getVisibility());
        }
        if (view.getVisibility() != View.GONE) view.setVisibility(View.GONE);
    }

    private static void restore(View view, Map<View, Integer> records) {
        if (view == null) return;
        Integer previous;
        synchronized (records) {
            previous = records.remove(view);
        }
        if (previous != null && view.getVisibility() == View.GONE) {
            view.setVisibility(previous.intValue());
        }
    }

    private static void restoreAll(Map<View, Integer> records) {
        ArrayList<Map.Entry<View, Integer>> snapshot;
        synchronized (records) {
            snapshot = new ArrayList<>(records.entrySet());
            records.clear();
        }
        for (Map.Entry<View, Integer> entry : snapshot) {
            View v = entry.getKey();
            if (v != null && v.getVisibility() == View.GONE) {
                v.setVisibility(entry.getValue().intValue());
            }
        }
    }

    /**
     * 只保留对判断有意义的字母、数字和汉字，同时解开 JSON 的 Unicode 转义。这样
     * “你的 2026 小布年度报告已生成\n默契“布”止一点>”与横幅标题/副标题都能命中，
     * 而不依赖换行、空格、引号或末尾箭头。
     */
    static boolean isAnnualReport(CharSequence raw) {
        if (raw == null) return false;
        String decoded = decodeUnicodeEscapes(raw.toString());
        StringBuilder normalized = new StringBuilder(decoded.length());
        for (int i = 0; i < decoded.length(); ) {
            int cp = decoded.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) normalized.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        String s = normalized.toString();
        return s.contains("小布年度报告") || s.contains("默契布止一点");
    }

    private static String decodeUnicodeEscapes(String s) {
        if (s.indexOf("\\u") < 0) return s;
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 5 < s.length() && s.charAt(i + 1) == 'u') {
                int value = 0;
                boolean ok = true;
                for (int j = i + 2; j <= i + 5; j++) {
                    int digit = Character.digit(s.charAt(j), 16);
                    if (digit < 0) {
                        ok = false;
                        break;
                    }
                    value = (value << 4) | digit;
                }
                if (ok) {
                    out.append((char) value);
                    i += 5;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }

    private static Context ensureContext(View view) {
        Context c = sAppContext;
        if (c == null && view != null) {
            try {
                c = view.getContext().getApplicationContext();
            } catch (Throwable ignored) {
            }
            if (c != null) sAppContext = c;
        }
        if (c == null) {
            c = AppCtx.current();
            if (c != null) sAppContext = c;
        }
        return c;
    }

    private static boolean enabled(Context c) {
        if (c == null) return false;
        try {
            return Settings.Global.getInt(c.getContentResolver(), K_HIDE_ANNUAL_REPORT, 0) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void logOnce(String key, String message) {
        if (LOGGED.add(key)) XposedBridge.log(message);
    }
}
