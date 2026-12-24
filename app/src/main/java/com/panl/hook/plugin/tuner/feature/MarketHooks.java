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

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 软件商店（com.heytap.market）推荐区精简。
 *
 * 四个独立隐藏开关分别对应“我的”“应用更新”“下载管理”和首页“精品随心选”：
 * 绘制前同步隐藏卡片，同时阻断推荐/广告专用接口及第三方广告回传网络；正常商店
 * API、更新检查、后续首页栏目与下载等请求放行。关闭开关后恢复原页面并允许联网。
 */
public final class MarketHooks {
    private static final String TAG = "[FCT-Market] ";
    public static final String K_HIDE_EXPLORE = "fct_market_hide_explore";
    public static final String K_HIDE_UPDATE = "fct_market_hide_update_recommend";
    public static final String K_HIDE_DOWNLOAD = "fct_market_hide_download_recommend";
    public static final String K_HIDE_HOME = "fct_market_hide_home_picks";
    public static final String K_ALLOW_REGION = "fct_market_allow_region";
    private static final int ID_MINE_LIST = 0x7f0907e8;
    private static final int ID_CARD_CONTAINER = 0x7f090227;
    private static final int ID_APP_ITEM = 0x7f090e66;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Activity, Boolean> ATTACHED = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Boolean> PENDING = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, Hidden> HIDDEN = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ViewGroup, HomeSection> HOME_SECTIONS = new WeakHashMap<>();
    private static final Set<String> BLOCKED_LOGGED = Collections.synchronizedSet(new java.util.HashSet<>());
    private static final java.util.concurrent.atomic.AtomicBoolean ABORT_FALLBACK_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** 当前线程系统 HttpURLConnection 调用链上的广告目标；由实际发包前的 Socket 守卫拒绝。 */
    private static final ThreadLocal<String> SYSTEM_AD_TARGET = new ThreadLocal<>();
    private static volatile Context sAppContext;
    /** 推荐/广告 SDK 域名；只在这些隐藏开关生效时拦截，不影响商店 API、更新与下载。 */
    private static final String[] AD_SUFFIXES = {
            "ads.heytapmobi.com", "ads.oppomobile.com", "aiclk.com", "bohaiadx.com",
            "gdt.qq.com", "yybaddsp.3g.qq.com", "wn.pos.baidu.com", "als.baidu.com",
            "uc-track-gl.heytapmobi.com", "client-uc.heytapmobi.com",
            "adanxing.com", "byteurl.cn"
    };
    private static final class Hidden {
        final int visibility; final ViewGroup owner;
        boolean collapsed;
        int height, topMargin, bottomMargin;
        Hidden(int visibility, ViewGroup owner) { this.visibility = visibility; this.owner = owner; }
    }
    /** 首页第一段“精品随心选”的适配器位置范围：[next, end)，end=-1 表示边界尚未滚入视野。 */
    private static final class HomeSection {
        int start = -1, next = -1, end = -1;
        boolean kicked;
        boolean pinnedTop;
        long kickAt;
    }

    private MarketHooks() {}

    public static void install(ClassLoader cl) {
        try {
            sAppContext = AppCtx.current();
            XposedBridge.hookAllMethods(Activity.class, "onResume", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (!(p.thisObject instanceof Activity)) return;
                    Activity a = (Activity) p.thisObject;
                    if (a.getClass().getName().startsWith("com.heytap.market")) attach(a);
                }
            });
            hookNetwork(cl);
            hookRegionSwitch(cl);
            XposedBridge.log(TAG + "hooks installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "install failed: " + t);
        }
    }

    /**
     * 解除软件商店的国家/地区切换限制（仅 K_ALLOW_REGION=1 时生效）。
     *
     * 第一层在 MSP SDK 的目标地区资格检查：原逻辑只在“账号/SIM/LBS/IP/系统地区”
     * 推导出的推荐列表包含目标时才返回 code=0，否则选择页直接跳失败提示。
     * 第二层在软件商店 RegionRiskRepo 的风险控制判定：服务端 riskPass!=1 时阻止切换。
     * 两层都只替换内存中的判定结果，不伪造账号、定位或运营商数据；地区落盘、刷新与
     * 重启仍走软件商店原始流程。
     */
    private static void hookRegionSwitch(final ClassLoader cl) {
        try {
            Class<?> eligibility = Class.forName("com.heytap.mspsdk.regionv3.impl.g", false, cl);
            java.lang.reflect.Method checkTarget = null;
            for (java.lang.reflect.Method m : eligibility.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                        && m.getParameterCount() == 1 && m.getParameterTypes()[0] == String.class
                        && m.getReturnType().getName().equals("com.heytap.mspsdk.regionv3.c")) {
                    checkTarget = m;
                    break;
                }
            }
            if (checkTarget == null) throw new NoSuchMethodException("region eligibility method");
            final java.lang.reflect.Constructor<?> resultCtor =
                    Class.forName("com.heytap.mspsdk.regionv3.c", false, cl)
                            .getDeclaredConstructor(int.class, String.class, java.util.HashMap.class);
            resultCtor.setAccessible(true);
            XposedBridge.hookMethod(checkTarget, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Context c = ensureContext();
                    if (c == null || !enabled(c, K_ALLOW_REGION)) return;
                    try {
                        p.setResult(resultCtor.newInstance(0, "allowed by COUI region switch",
                                new java.util.HashMap<String, String>()));
                        logRegionUnlockOnce("eligibility", String.valueOf(p.args[0]));
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "region eligibility override failed: " + t);
                    }
                }
            });

            Class<?> riskRepo = Class.forName("com.heytap.market.overseastravel.RegionRiskRepo", false, cl);
            java.lang.reflect.Method parseRisk = null;
            for (java.lang.reflect.Method m : riskRepo.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                        && m.getReturnType().getName().equals("a.a.a.rie")) {
                    parseRisk = m;
                    break;
                }
            }
            if (parseRisk == null) throw new NoSuchMethodException("region risk verdict method");
            Class<?> allowedClass = Class.forName("a.a.a.rie$c", false, cl);
            java.lang.reflect.Field allowedField = null;
            for (java.lang.reflect.Field f : allowedClass.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        && f.getType().getName().equals("a.a.a.rie$c")) {
                    allowedField = f;
                    break;
                }
            }
            if (allowedField == null) throw new NoSuchFieldException("region risk allowed singleton");
            allowedField.setAccessible(true);
            final Object riskAllowed = allowedField.get(null);
            XposedBridge.hookMethod(parseRisk, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Context c = ensureContext();
                    if (c == null || !enabled(c, K_ALLOW_REGION)) return;
                    Object verdict = p.getResult();
                    if (verdict == null || !verdict.getClass().getName().equals("a.a.a.rie$c")) {
                        p.setResult(riskAllowed);
                        logRegionUnlockOnce("risk", "");
                    }
                }
            });
            XposedBridge.log(TAG + "region switch hooks installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "region switch hooks failed: " + t);
        }
    }

    private static final Set<String> REGION_UNLOCK_LOGGED =
            Collections.synchronizedSet(new java.util.HashSet<>());
    private static void logRegionUnlockOnce(String layer, String detail) {
        if (!REGION_UNLOCK_LOGGED.add(layer)) return;
        XposedBridge.log(TAG + "region switch restriction bypassed layer=" + layer
                + (detail.length() > 0 ? " target=" + detail : ""));
    }

    private static void hookNetwork(ClassLoader cl) {
        try {
            hookSystemHttpConnection();
            hookSocketConnect();
            // OkHttp 可能使用自带 DNS/连接池，绕过 Java InetAddress。直接在最终发起
            // HTTP 请求的真实 OkHttp Call 上检查 URL。OkHttp 被 R8 混淆，类名随软件
            // 商店版本变化：26.10 为 e8e，26.13.2 为 hvd；内部方法名是不可打印字符，
            // 因此通过无参且返回 okhttp3.p（Response）的方法签名定位。
            hookOkHttpCall(cl, "主应用 OkHttp", "a.a.a.hvd", "okhttp3.p",
                    "okhttp3.n", "okhttp3.j");
            hookOkHttpCall(cl, "主应用 OkHttp 旧版", "a.a.a.e8e", "okhttp3.o",
                    "okhttp3.m", "okhttp3.j");
            // OPPO 广告/浏览器 SDK 内置了另一套 NearMe OkHttp，UI 的遥测钩子看不到它。
            hookOkHttpCall(cl, "NearMe OkHttp", "com.nearme.okhttp3.p",
                    "com.nearme.okhttp3.r", "com.nearme.okhttp3.q", "com.nearme.okhttp3.l");
            XposedBridge.log(TAG + "ad network filter installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "network hook failed: " + t);
        }
    }

    private static void hookOkHttpCall(ClassLoader cl, final String label, String className,
                                       final String responseType, final String requestType,
                                       final String urlType) {
        try {
            Class<?> realCall = Class.forName(className, false, cl);
            java.lang.reflect.Method target = null;
            for (java.lang.reflect.Method m : realCall.getDeclaredMethods()) {
                // execute() 也返回 Response，但异步 enqueue 直接走内部 response 方法，
                // 因此跳过 execute / 编译器桥接方法，只挂钩真正发请求的共用内部方法。
                if (m.getParameterCount() == 0 && m.getReturnType().getName().equals(responseType)
                        && !m.getName().equals("execute") && !m.isSynthetic()) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                XposedBridge.log(TAG + "http stack " + label + " has no response method");
                return;
            }
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                    RequestTarget target = requestTarget(p.thisObject, requestType, urlType);
                    if (target == null) return;
                    Context c = ensureContext();
                    if (c == null) return;
                    boolean block = shouldBlockHost(target.host) || shouldBlockApi(c, target);
                    if (!block) return;
                    if (BLOCKED_LOGGED.add(target.url))
                        XposedBridge.log(TAG + "blocked ad HTTP host=" + target.host
                                + " url=" + target.url);
                    abortWith(p, new java.io.IOException(
                            "Blocked by COUI Market ad cleaner: " + target.host));
                }
            });
            XposedBridge.log(TAG + "http hook installed [" + label + "] " + className);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "http stack " + label + " unavailable: " + t);
        }
    }

    /**
     * 让原方法以指定异常结束。不能直接在 beforeHookedMethod 里 throw：LSPosed 会
     * 将其视为 hooker 异常并继续执行原方法。运行时 MethodHookParam 若有 setThrowable
     * 就设置；没有时退回 setResult(null)，两套 OkHttp 的内部 response 方法收到 null
     * 后都会按请求失败结束。
     */
    private static void abortWith(XC_MethodHook.MethodHookParam p, Throwable t) {
        try {
            java.lang.reflect.Method setter = p.getClass().getMethod("setThrowable", Throwable.class);
            setter.setAccessible(true);
            setter.invoke(p, t);
            return;
        } catch (Throwable ignored) {}
        p.setResult(null);
        if (ABORT_FALLBACK_LOGGED.compareAndSet(false, true))
            XposedBridge.log(TAG + "MethodHookParam.setThrowable unavailable; using null response");
    }

    private static Context ensureContext() {
        Context c = sAppContext;
        if (c == null) {
            c = AppCtx.current();
            if (c != null) sAppContext = c;
        }
        return c;
    }

    /**
     * 广告 SDK（com.opos.cmn.func.mixnet / com.opos.acs.fuxi）实际使用 Android 系统内置
     * 的 HttpURLConnection 实现；它不经过应用内 OkHttp，而且会直接 connect。这里在
     * execute/connect 入口把广告目标记到当前线程，由下方 Socket 守卫跳过真正的建连。
     */
    private static void hookSystemHttpConnection() {
        try {
            Class<?> impl = Class.forName("com.android.okhttp.internal.huc.HttpURLConnectionImpl");
            XC_MethodHook guard = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                    if (!(p.thisObject instanceof java.net.HttpURLConnection)) return;
                    java.net.HttpURLConnection conn = (java.net.HttpURLConnection) p.thisObject;
                    java.net.URL url = conn.getURL();
                    if (url == null) return;
                    Context c = ensureContext();
                    if (c == null) return;
                    String host = url.getHost().toLowerCase(Locale.ROOT);
                    boolean block = shouldBlockHost(host);
                    if (block) {
                        SYSTEM_AD_TARGET.set(host);
                        if (BLOCKED_LOGGED.add("system:" + host))
                            XposedBridge.log(TAG + "blocked ad system HTTP host=" + host);
                    } else {
                        SYSTEM_AD_TARGET.remove();
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    SYSTEM_AD_TARGET.remove();
                }
            };
            // execute(boolean) 是 getInputStream/getOutputStream/connect 的共同入口；
            // connect 同时挂钩，防止任何实现路径或版本差异漏过。
            XposedBridge.hookAllMethods(impl, "execute", guard);
            XposedBridge.hookAllMethods(impl, "connect", guard);
            XposedBridge.log(TAG + "system HttpURLConnection filter installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "system HTTP hook failed: " + t);
        }
    }

    /** 实际发包前拒绝系统 HttpURLConnection 调用链上的广告目标。 */
    private static void hookSocketConnect() {
        try {
            XposedBridge.hookAllMethods(java.net.Socket.class, "connect", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) throws Throwable {
                    String adTarget = SYSTEM_AD_TARGET.get();
                    if (adTarget != null && shouldBlockHost(adTarget)) {
                        if (BLOCKED_LOGGED.add("socket:" + adTarget))
                            XposedBridge.log(TAG + "blocked ad socket host=" + adTarget);
                        // setResult 跳过原方法，避免真正进入 native connect；不能直接抛异常，
                        // LSPosed 会将其视为 hooker 异常并继续执行原方法。
                        p.setResult(null);
                        return;
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "socket diagnostic failed: " + t);
        }
    }

    private static final class RequestTarget {
        final String host, path, query, url;
        RequestTarget(String host, String path, String query, String url) {
            this.host = host; this.path = path; this.query = query; this.url = url;
        }
    }

    /** 推荐内容专用接口；只在该内容对应的隐藏开关开启时停止请求，正常商店接口放行。 */
    private static boolean shouldBlockApi(Context c, RequestTarget t) {
        if (!t.host.startsWith("api-") || !t.host.endsWith(".store.heytapmobi.com")) return false;
        if ("/card/store/v4/user/related/display".equals(t.path))
            return enabled(c, K_HIDE_EXPLORE);
        if ("/card/store/v4/recommend/hot".equals(t.path)) {
            // 实测：应用更新页 source=1&type=2；下载管理页（及原下载更多美好）type=1。
            String type = queryParam(t.query, "type");
            if ("2".equals(type)) return enabled(c, K_HIDE_UPDATE);
            return enabled(c, K_HIDE_DOWNLOAD);
        }
        if ("/card/store/v1/installed/ad".equals(t.path))
            return enabled(c, K_HIDE_DOWNLOAD);
        if ("/card/store/v5/floor".equals(t.path))
            return enabled(c, K_HIDE_HOME);
        return false;
    }

    private static String queryParam(String query, String name) {
        if (query == null || query.length() == 0) return null;
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) return part.substring(eq + 1);
        }
        return null;
    }

    /** 从当前版本 OkHttp 的 RealCall / Request / HttpUrl 读取目标，不依赖请求体内容。 */
    private static RequestTarget requestTarget(Object call, String requestType, String urlType) {
        try {
            Object request = null;
            for (Class<?> c = call.getClass(); c != null && request == null; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.getType().getName().equals(requestType)) {
                        f.setAccessible(true);
                        request = f.get(call);
                        if (request != null) break;
                    }
                }
            }
            if (request == null) return null;
            Object httpUrl = null;
            for (java.lang.reflect.Field f : request.getClass().getDeclaredFields()) {
                if (f.getType().getName().equals(urlType)) {
                    f.setAccessible(true);
                    httpUrl = f.get(request);
                    if (httpUrl != null) break;
                }
            }
            if (httpUrl == null) return null;
            String full = String.valueOf(httpUrl);
            java.net.URI uri = new java.net.URI(full);
            String host = uri.getHost();
            if (host == null) return null;
            String path = uri.getRawPath();
            // 只记录协议、主机和路径；不记录可能携带会话参数的查询串。
            String safe = uri.getScheme() + "://" + host + (path == null ? "" : path);
            return new RequestTarget(host.toLowerCase(Locale.ROOT),
                    path == null ? "" : path, uri.getRawQuery(), safe);
        } catch (Throwable ignored) { return null; }
    }

    private static boolean shouldBlockHost(String host) {
        Context c = sAppContext;
        if (c == null) return false;
        if (!enabled(c, K_HIDE_EXPLORE) && !enabled(c, K_HIDE_UPDATE)
                && !enabled(c, K_HIDE_DOWNLOAD) && !enabled(c, K_HIDE_HOME))
            return false;
        for (String suffix : AD_SUFFIXES) {
            if (host.equals(suffix) || host.endsWith("." + suffix)) return true;
        }
        return false;
    }

    /** 设置切换后清掉软件商店旧连接；由模块 UI 在保存成功后调用，避免复用已建立的广告长连接。 */
    public static void reloadHostAsync() {
        new Thread(() -> {
            for (String su : new String[]{"/product/bin/su", "/debug_ramdisk/su", "/system/bin/su"}) {
                try {
                    Process p = Runtime.getRuntime().exec(new String[]{su, "-c", "am force-stop com.heytap.market"});
                    if (p.waitFor() == 0) return;
                } catch (Throwable ignored) {}
            }
        }, "FCT-Market-Reload").start();
    }

    private static void attach(final Activity activity) {
        try {
            sAppContext = activity.getApplicationContext();
            if (ATTACHED.containsKey(activity)) { schedule(activity); return; }
            ATTACHED.put(activity, Boolean.TRUE);
            final View decor = activity.getWindow().getDecorView();
            // 必须在第一帧提交前隐藏，不能等 OnGlobalLayout 后再 postDelayed：
            // 那时原始推荐区已经画出一帧，用户会看到“先闪出再消失”。
            decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    try {
                        return !apply(activity, decor);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "preDraw apply failed: " + t);
                        return true;
                    }
                }
            });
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

    private static boolean enabled(Context c, String key) {
        try { return Settings.Global.getInt(c.getContentResolver(), key, 0) != 0; }
        catch (Throwable t) { return false; }
    }

    private static boolean apply(Activity activity, View decor) {
        boolean exploreOn = enabled(activity, K_HIDE_EXPLORE);
        boolean updateOn = enabled(activity, K_HIDE_UPDATE);
        boolean downloadOn = enabled(activity, K_HIDE_DOWNLOAD);
        boolean homeOn = enabled(activity, K_HIDE_HOME);
        boolean isDownloadPage = activity.getClass().getName()
                .endsWith("appmanage.core.download.downloadmgr.DownloadManageActivity");
        int mineId = resolveId(activity, "mine_list_view", ID_MINE_LIST);
        int updateId = resolveId(activity, "update_list", 0);
        int cardId = resolveId(activity, "card_container", ID_CARD_CONTAINER);
        int itemId = resolveId(activity, "v_app_item", ID_APP_ITEM);
        int cardContentId = resolveId(activity, "ll_card_content", 0);
        int homeListId = resolveId(activity, "stage_inner_listview", 0);
        ViewGroup mineRv = findMineList(decor, mineId);
        ViewGroup updateRv = updateId == 0 ? null : findMineList(decor, updateId);
        List<ViewGroup> homeRvs = new ArrayList<>();
        collectHomeLists(decor, homeListId, homeRvs);
        IdentityHashMap<View, ViewGroup> targets = new IdentityHashMap<>();
        if (exploreOn && mineRv != null) collectMineTargets(mineRv, targets, cardId, itemId);
        if (updateOn && updateRv != null && !isDownloadPage)
            collectUpdateTargets(updateRv, targets, cardId, itemId, cardContentId);
        if (downloadOn && updateRv != null && isDownloadPage)
            collectDownloadTargets(updateRv, targets, cardId, itemId);
        if (homeOn) {
            for (ViewGroup homeRv : homeRvs) {
                if (homeRv.getChildCount() > 0) collectHomeTargets(homeRv, targets, cardId, itemId);
            }
        } else {
            synchronized (HOME_SECTIONS) {
                for (ViewGroup homeRv : homeRvs) HOME_SECTIONS.remove(homeRv);
            }
        }

        boolean changed = false;
        // 恢复不再属于推荐区的视图（关闭开关、列表回收复用、离开“我的”页）。
        synchronized (HIDDEN) {
            java.util.Iterator<Map.Entry<View, Hidden>> it = HIDDEN.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<View, Hidden> e = it.next();
                View v = e.getKey();
                Hidden h = e.getValue();
                if ((h.owner == mineRv || h.owner == updateRv || homeRvs.contains(h.owner))
                        && !targets.containsKey(v)) {
                    try { restoreHidden(v, h); } catch (Throwable ignored) {}
                    it.remove();
                    changed = true;
                }
            }
            for (Map.Entry<View, ViewGroup> t : targets.entrySet()) {
                if (!HIDDEN.containsKey(t.getKey())) {
                    View v = t.getKey();
                    Hidden h = new Hidden(v.getVisibility(), t.getValue());
                    if (homeRvs.contains(t.getValue())) collapseHidden(v, h);
                    HIDDEN.put(v, h);
                    v.setVisibility(View.GONE);
                    changed = true;
                }
            }
        }
        if (changed) {
            if (mineRv != null) mineRv.requestLayout();
            if (updateRv != null) updateRv.requestLayout();
            for (ViewGroup homeRv : homeRvs) homeRv.requestLayout();
            XposedBridge.log(TAG + "recommend region " + (!targets.isEmpty() ? "hidden" : "restored")
                    + " explore=" + exploreOn + " update=" + updateOn + " download=" + downloadOn
                    + " homePicks=" + homeOn
                    + " targets=" + targets.size());
        }
        return changed;
    }

    private static void collapseHidden(View v, Hidden h) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) return;
        h.collapsed = true;
        h.height = lp.height;
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            h.topMargin = mlp.topMargin;
            h.bottomMargin = mlp.bottomMargin;
            mlp.topMargin = 0;
            mlp.bottomMargin = 0;
        }
        lp.height = 0;
        v.setLayoutParams(lp);
    }

    private static void restoreHidden(View v, Hidden h) {
        if (h.collapsed) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null) {
                lp.height = h.height;
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    mlp.topMargin = h.topMargin;
                    mlp.bottomMargin = h.bottomMargin;
                }
                v.setLayoutParams(lp);
            }
        }
        v.setVisibility(h.visibility);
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

    private static void collectHomeLists(View v, int id, List<ViewGroup> out) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            if (g.getId() == id || g.getClass().getName().contains("RecyclerView")) out.add(g);
            for (int i = 0; i < g.getChildCount(); i++) collectHomeLists(g.getChildAt(i), id, out);
        }
    }

    private static void collectMineTargets(ViewGroup rv, IdentityHashMap<View, ViewGroup> out, int cardId, int itemId) {
        int start = -1;
        for (int i = 0; i < rv.getChildCount(); i++) {
            if (hasText(rv.getChildAt(i), "在这里，继续探索")) { start = i; break; }
        }
        if (start < 0) return;
        for (int i = start; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (i == start) { out.put(child, rv); continue; }
            if (child.findViewById(cardId) != null && child.findViewById(itemId) != null) {
                out.put(child, rv);
            } else {
                break;
            }
        }
    }

    /** “应用更新”页：标题、红果推荐卡及后续带 card_container/v_app_item 的广告项。 */
    private static void collectUpdateTargets(ViewGroup rv, IdentityHashMap<View, ViewGroup> out,
                                              int cardId, int itemId, int cardContentId) {
        if (cardContentId == 0) return;
        int start = -1;
        for (int i = 0; i < rv.getChildCount(); i++) {
            if (rv.getChildAt(i).findViewById(cardContentId) != null) { start = i; break; }
        }
        if (start < 0) return;
        for (int i = start; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (i == start) { out.put(child, rv); continue; }
            boolean isAppCard = child.findViewById(cardId) != null && child.findViewById(itemId) != null;
            if (isAppCard) out.put(child, rv);
            else break;
        }
    }

    /** “下载管理”页的“下载更多美好”推荐流。与更新页复用 update_list ID，按 Activity 区分。 */
    private static void collectDownloadTargets(ViewGroup rv, IdentityHashMap<View, ViewGroup> out,
                                                int cardId, int itemId) {
        int start = -1;
        for (int i = 0; i < rv.getChildCount(); i++) {
            if (hasText(rv.getChildAt(i), "下载更多美好")) { start = i; break; }
        }
        if (start < 0) return;
        for (int i = start; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (i == start) { out.put(child, rv); continue; }
            if (child.findViewById(cardId) != null && child.findViewById(itemId) != null)
                out.put(child, rv);
            else break;
        }
    }

    /**
     * 首页首屏只有前一段“精品随心选”：标题带在第一个普通应用卡片上，随后连续普通
     * 应用卡片直至第一条非普通卡片（“为你精选”等运营卡）为止。RecyclerView 会回收
     * 不可见项，因此按适配器位置学习并记住本段范围；之后即使标题已滚出屏幕，该范围
     * 内的回收项仍隐藏，范围外复用的旧 View 会由 HIDDEN 恢复循环还原。
     */
    private static void collectHomeTargets(ViewGroup rv, IdentityHashMap<View, ViewGroup> out,
                                           int cardId, int itemId) {
        synchronized (HOME_SECTIONS) {
            HomeSection section = HOME_SECTIONS.get(rv);
            if (section == null) {
                if (!hasText(rv, "精品随心选")) return;
                section = new HomeSection();
                HOME_SECTIONS.put(rv, section);
            }
            int titlePosition = -1;
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                if (hasText(child, "精品随心选")) {
                    titlePosition = adapterPosition(child);
                    if (titlePosition >= 0) break;
                }
            }
            if (titlePosition >= 0 && section.start != titlePosition) {
                section.start = titlePosition;
                section.next = titlePosition;
                section.end = -1;
            }
            if (section.start < 0) return;

            if (section.end < 0) {
                while (section.next >= 0) {
                    View child = homeChildAtPosition(rv, section.next);
                    if (child == null) break;
                    if (!isPlainHomeAppCard(child, cardId, itemId)) {
                        section.end = section.next;
                        break;
                    }
                    section.next++;
                }
            }
            int end = section.end >= 0 ? section.end : section.next;
            boolean added = false;
            boolean afterAttached = false;
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                int position = adapterPosition(child);
                if (position >= section.start && position < end) {
                    out.put(child, rv);
                    added = true;
                }
                if (section.end >= 0 && position >= section.end) afterAttached = true;
            }
            if (added && !section.kicked) {
                section.kicked = true;
                section.kickAt = android.os.SystemClock.uptimeMillis();
                final ViewGroup list = rv;
                rv.postDelayed(() -> kickHomeLoad(list), 120L);
            }
            if (section.end >= 0 && section.kicked && !section.pinnedTop && afterAttached
                    && android.os.SystemClock.uptimeMillis() - section.kickAt > 150L) {
                section.pinnedTop = true;
                scrollHomeToPosition(rv, 0);
            }
        }
    }

    /** 首屏被拦截后主动滚动一次，触发商店按原分页流程加载 start=10 之后的首页内容。 */
    private static void kickHomeLoad(ViewGroup rv) {
        try {
            rv.scrollBy(0, Math.max(600, rv.getHeight() / 2));
        } catch (Throwable ignored) {}
    }

    private static void scrollHomeToPosition(ViewGroup rv, int position) {
        try {
            rv.getClass().getMethod("scrollToPosition", int.class)
                    .invoke(rv, Math.max(0, position));
        } catch (Throwable ignored) {}
    }

    private static int adapterPosition(View child) {
        try {
            Object parent = child.getParent();
            if (parent == null) return -1;
            java.lang.reflect.Method method = Class
                    .forName("androidx.recyclerview.widget.RecyclerView", false,
                            parent.getClass().getClassLoader())
                    .getMethod("getChildAdapterPosition", View.class);
            return (Integer) method.invoke(parent, child);
        } catch (Throwable ignored) { return -1; }
    }

    private static View homeChildAtPosition(ViewGroup rv, int position) {
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (adapterPosition(child) == position) return child;
        }
        return null;
    }

    private static boolean isPlainHomeAppCard(View child, int cardId, int itemId) {
        if (!(child instanceof ViewGroup) || cardId == 0 || itemId == 0) return false;
        ViewGroup wrapper = (ViewGroup) child;
        if (wrapper.getChildCount() != 1) return false;
        View card = wrapper.getChildAt(0);
        return card.getId() == cardId && card.findViewById(itemId) != null;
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
