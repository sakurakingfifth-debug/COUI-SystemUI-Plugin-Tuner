package com.panl.hook.plugin.tuner.wearable;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import com.panl.hook.plugin.tuner.AppCtx;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 原生手表详情卡片里的“我的表盘”桥。
 *
 * 表盘列表、当前选中项和切换命令都只存在于国际版 OHealth 主进程里。模块在 OHealth
 * 进程中注册一个仅接收本模块显式广播的导出接收器，把 OHealth 已经同步到手机的真实缩略图
 * 和当前状态回应给 MyDevices 的卡片；切换时仍走 OHealth 自己的 BLE 消息发送器
 * (WfMessageEventHelper / mop.w)，不直接操作蓝牙，不伪造表盘、不联网下载。
 *
 * 另一侧在 MyDevices 进程（已经承载手表详情面板）接收回应并通知卡片重绘。两个进程之间只传
 * 数据，不共享 ClassLoader 或对象。
 */
public final class WatchFaceCardBridge {
    private static final String TAG = "[FCT-WatchFace] ";
    public static final String OHEALTH_PACKAGE = "com.heytap.health.international";
    private static final String MYDEVICES_PACKAGE = "com.heytap.mydevices";
    private static final String ACTION_REQUEST =
            "com.panl.hook.plugin.tuner.action.WATCH_FACE_LIST_REQUEST";
    private static final String ACTION_RESPONSE =
            "com.panl.hook.plugin.tuner.action.WATCH_FACE_LIST_RESPONSE";
    private static final String ACTION_SWITCH =
            "com.panl.hook.plugin.tuner.action.WATCH_FACE_SWITCH_REQUEST";
    private static final String ACTION_SWITCH_RESULT =
            "com.panl.hook.plugin.tuner.action.WATCH_FACE_SWITCH_RESULT";
    private static final String ACTION_OPEN_CENTER =
            "com.panl.hook.plugin.tuner.action.WATCH_FACE_OPEN_CENTER";
    private static final String ACTION_MODE_REQUEST =
            "com.panl.hook.plugin.tuner.action.WATCH_MODE_REQUEST";
    private static final String ACTION_MODE_RESULT =
            "com.panl.hook.plugin.tuner.action.WATCH_MODE_RESULT";

    private static final String EX_DATA = "fct_watchface_data";
    private static final String EX_REQUEST = "fct_watchface_request";
    private static final String EX_IDS = "fct_watchface_ids";
    private static final String EX_NAMES = "fct_watchface_names";
    private static final String EX_STYLES = "fct_watchface_styles";
    private static final String EX_CURRENT = "fct_watchface_current";
    private static final String EX_LENS = "fct_watchface_lens";
    private static final String EX_ID = "fct_watchface_id";
    private static final String EX_OK = "fct_watchface_ok";
    private static final String EX_MESSAGE = "fct_watchface_message";
    private static final String EX_ERROR = "fct_watchface_error";
    private static final String EX_HERO = "fct_watchface_current_preview_png";
    private static final String EX_MODE = "fct_watch_work_mode";
    private static final int THUMB_PX = 180;
    private static final int REQUEST_TIMEOUT_MS = 3200;
    private static final int SWITCH_TIMEOUT_MS = 12000;

    private static final AtomicInteger LOGS = new AtomicInteger();

    /** OHealth 进程：最近一次绑定表盘适配器，用来读取原始顺序及设备 MAC。 */
    private static ClassLoader sHostLoader;
    private static WeakReference<Object> sAdapter = new WeakReference<>(null);
    private static WeakReference<Object> sInfoItem = new WeakReference<>(null);
    private static boolean sServerInstalled;
    private static boolean sServerReceiverRegistered;
    private static volatile Context sServerApp;
    /** OHealth 原生设备页状态文本对应的实时工作模式；由原厂 J1(UserDeviceInfo) 更新。 */
    private static volatile String sWorkModeText;
    private static boolean sClientInstalled;
    private static boolean sClientReceiverRegistered;

    /** MyDevices 进程：给当前面板的快照和切换状态。 */
    private static final Object CACHE_LOCK = new Object();
    private static volatile List<Item> sItems = Collections.emptyList();
    private static volatile boolean sLoading;
    private static volatile boolean sLoadedOnce;
    private static volatile String sLastError;
    private static volatile String sPendingId;
    /** MyDevices 卡片显示的当前手表模式。 */
    private static volatile String sWorkMode;
    /** 当前表盘原始 RGBA 预览（466×466）；只更新卡片主图，不用于列表缩略图。 */
    private static volatile Bitmap sCurrentFace;
    /** 当前表盘原始 PNG，和列表一起写入 MyDevices 私有快照，供 OHealth 不在时恢复主图。 */
    private static volatile byte[] sHeroBytes;
    private static volatile boolean sCacheOnly;
    private static boolean sCacheLoadAttempted;
    private static volatile int sActiveRequest = -1;
    private static volatile int sSwitchGeneration;
    private static volatile Listener sListener;
    private static final AtomicInteger SEQ = new AtomicInteger(1);

    private WatchFaceCardBridge() {
    }

    public static final class Item {
        public final String id;
        public final String name;
        public final int styleIndex;
        public boolean current;
        public final Bitmap thumbnail;
        /** OHealth 回传的 180×180 JPEG 字节；缓存直接复用原图，不再次有损压缩。 */
        final byte[] thumbnailBytes;

        Item(String id, String name, int styleIndex, boolean current, Bitmap thumbnail,
             byte[] thumbnailBytes) {
            this.id = id;
            this.name = name == null || name.isEmpty() ? "手表表盘" : name;
            this.styleIndex = styleIndex;
            this.current = current;
            this.thumbnail = thumbnail;
            this.thumbnailBytes = thumbnailBytes;
        }
    }

    public interface Listener {
        void onWatchFacesChanged();
    }

    private static void log(String s) {
        if (LOGS.incrementAndGet() <= 90) XposedBridge.log(TAG + s);
    }

    public static List<Item> items() {
        return sItems;
    }

    public static boolean isLoading() {
        return sLoading;
    }

    public static boolean loadedOnce() {
        return sLoadedOnce;
    }

    public static String lastError() {
        return sLastError;
    }

    public static String pendingId() {
        return sPendingId;
    }

    /** 列表是否来自 MyDevices 的磁盘快照，且当前尚未收到 OHealth 的实时回应。 */
    public static boolean isUsingCachedData() {
        return sCacheOnly && !sItems.isEmpty();
    }

    public static Bitmap currentFace() {
        return sCurrentFace;
    }

    public static String workMode() {
        return sWorkMode;
    }

    public static void setListener(Listener listener) {
        sListener = listener;
    }

    private static void notifyListener() {
        final Listener l = sListener;
        if (l == null) return;
        new Handler(Looper.getMainLooper()).post(l::onWatchFacesChanged);
    }

    // ---------------------------------------------------------------------------------------
    // MyDevices process: client side.
    // ---------------------------------------------------------------------------------------

    public static void installClient() {
        if (sClientInstalled) return;
        sClientInstalled = true;
        log("client installed");
    }

    private static synchronized void ensureClientReceiver(Context context) {
        if (sClientReceiverRegistered || context == null) return;
        Context app = context.getApplicationContext();
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_RESPONSE);
        filter.addAction(ACTION_SWITCH_RESULT);
        filter.addAction(ACTION_MODE_RESULT);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(sClientReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            app.registerReceiver(sClientReceiver, filter);
        }
        sClientReceiverRegistered = true;
        log("client receiver registered");
    }

    private static final BroadcastReceiver sClientReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            try {
                if (intent == null) return;
                String action = intent.getAction();
                if (ACTION_RESPONSE.equals(action)) {
                    int rid = intent.getIntExtra(EX_REQUEST, -1);
                    if (rid != sActiveRequest) return;
                    sActiveRequest = -1;
                    String error = intent.getStringExtra(EX_ERROR);
                    if (error != null && !error.isEmpty()) {
                        sLoading = false;
                        if (!sItems.isEmpty()) {
                            sCacheOnly = true;
                            sLastError = null;
                            log("list error (" + error + "), showing snapshot count=" + sItems.size());
                        } else {
                            sLastError = error;
                            log("list error: " + error);
                        }
                        notifyListener();
                        return;
                    }
                    ArrayList<Item> parsed = parseListResponse(intent);
                    byte[] heroBytes = intent.getByteArrayExtra(EX_HERO);
                    Bitmap hero = decodeHero(heroBytes);
                    // 以本次实时回应为准；原图缺失/损坏时退回产品外壳底图，不沿用旧表盘大图。
                    sCurrentFace = hero;
                    sHeroBytes = hero != null ? heroBytes : null;
                    if (intent.hasExtra(EX_MODE)) {
                        sWorkMode = normalizeMode(intent.getStringExtra(EX_MODE));
                    }
                    sItems = Collections.unmodifiableList(parsed);
                    sLoading = false;
                    sLoadedOnce = true;
                    sLastError = null;
                    sCacheOnly = false;
                    log("list received count=" + parsed.size());
                    if (!parsed.isEmpty()) {
                        boolean saved = WatchFaceCache.save(context, parsed, sHeroBytes);
                        log("snapshot saved ok=" + saved + " count=" + parsed.size());
                    }
                    notifyListener();
                } else if (ACTION_MODE_RESULT.equals(action)) {
                    String mode = normalizeMode(intent.getStringExtra(EX_MODE));
                    if (!intent.hasExtra(EX_MODE)) return;
                    if (mode == null ? sWorkMode != null : !mode.equals(sWorkMode)) {
                        sWorkMode = mode;
                        log("work mode updated " + (mode == null ? "(none)" : mode));
                        notifyListener();
                    }
                } else if (ACTION_SWITCH_RESULT.equals(action)) {
                    String id = intent.getStringExtra(EX_ID);
                    if (id == null || !id.equals(sPendingId)) return;
                    boolean ok = intent.getBooleanExtra(EX_OK, false);
                    String message = intent.getStringExtra(EX_MESSAGE);
                    sPendingId = null;
                    int gen = sSwitchGeneration;
                    if (ok) {
                        byte[] heroBytes = intent.getByteArrayExtra(EX_HERO);
                        Bitmap hero = decodeHero(heroBytes);
                        sCurrentFace = hero;
                        sHeroBytes = hero != null ? heroBytes : null;
                        List<Item> updated = new ArrayList<>();
                        for (Item old : sItems) {
                            Item copy = old; // Item.current is only mutated below on the main thread.
                            copy.current = old.id.equals(id);
                            updated.add(copy);
                        }
                        sItems = Collections.unmodifiableList(updated);
                        sCacheOnly = false;
                        boolean saved = WatchFaceCache.save(context, sItems, sHeroBytes);
                        log("switch success id=" + id + " snapshot saved=" + saved);
                    } else {
                        log("switch failed id=" + id + " message=" + message);
                    }
                    notifyListener();
                    final String toast = message != null && !message.isEmpty()
                            ? message : (ok ? "表盘已切换" : "表盘切换失败，请确认手表已连接");
                    try {
                        android.widget.Toast.makeText(context, toast, android.widget.Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {}
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        if (sSwitchGeneration == gen) notifyListener();
                    }, 2300L);
                }
            } catch (Throwable t) {
                sLoading = false;
                if (!sItems.isEmpty()) {
                    sCacheOnly = true;
                    sLastError = null;
                    log("client receive failed, showing snapshot count=" + sItems.size() + ": " + t);
                } else {
                    sLastError = "表盘数据解析失败";
                    log("client receive failed: " + t);
                }
                notifyListener();
            }
        }
    };

    /**
     * 首次进入卡片时从 MyDevices 私有目录恢复最近一次真实快照。只尝试一次，之后由实时回应
     * 覆盖；调用发生在主线程，文件通常不足 1MB，读取和解码均为本地操作，不唤醒 OHealth。
     */
    private static boolean ensureCacheLoaded(Context context) {
        if (sCacheLoadAttempted) return !sItems.isEmpty();
        synchronized (CACHE_LOCK) {
            if (sCacheLoadAttempted) return !sItems.isEmpty();
            sCacheLoadAttempted = true;
            WatchFaceCache.Snapshot snapshot = WatchFaceCache.load(context);
            if (snapshot == null || snapshot.items.isEmpty()) {
                log("no watch-face snapshot on disk");
                return !sItems.isEmpty();
            }
            if (sItems.isEmpty()) {
                sItems = snapshot.items;
                sCurrentFace = snapshot.hero;
                sHeroBytes = snapshot.heroBytes;
                sLoadedOnce = true;
                sLastError = null;
                sCacheOnly = true;
                log("snapshot loaded count=" + snapshot.items.size()
                        + " hero=" + (snapshot.hero == null ? 0 : 1)
                        + " ageMs=" + Math.max(0L, System.currentTimeMillis() - snapshot.savedAt));
            }
            return !sItems.isEmpty();
        }
    }

    /** 面板打开时先恢复本地真实快照，再向 OHealth 请求一次实时列表；OHealth 不在时保留缓存。 */
    public static void requestRefresh(Context context) {
        try {
            ensureClientReceiver(context);
            ensureCacheLoaded(context);
            int rid = SEQ.incrementAndGet();
            sActiveRequest = rid;
            sLoading = true;
            sLastError = null;
            notifyListener();
            Intent request = new Intent(ACTION_REQUEST);
            request.setPackage(OHEALTH_PACKAGE);
            request.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            request.putExtra(EX_REQUEST, rid);
            context.getApplicationContext().sendBroadcast(request);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (sActiveRequest == rid && sLoading) {
                    sActiveRequest = -1;
                    sLoading = false;
                    if (!sItems.isEmpty()) {
                        sCacheOnly = true;
                        sLastError = null;
                        log("list request timed out rid=" + rid + "; showing snapshot count="
                                + sItems.size());
                    } else {
                        sLastError = "表盘服务未连接，请打开 OHealth 同步一次";
                        log("list request timed out rid=" + rid);
                    }
                    notifyListener();
                }
            }, REQUEST_TIMEOUT_MS);
        } catch (Throwable t) {
            sLoading = false;
            if (!sItems.isEmpty()) {
                sCacheOnly = true;
                sLastError = null;
                log("request failed, showing snapshot count=" + sItems.size() + ": " + t);
            } else {
                sLastError = "表盘服务不可用";
                log("request failed: " + t);
            }
            notifyListener();
        }
    }

    public static void switchTo(Context context, Item item) {
        if (item == null || item.current || sPendingId != null) return;
        if (isUsingCachedData()) {
            log("switch deferred: OHealth unavailable, showing snapshot");
            try {
                android.widget.Toast.makeText(context, "请先打开 OHealth 后再切换表盘",
                        android.widget.Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {}
            return;
        }
        try {
            ensureClientReceiver(context);
            sPendingId = item.id;
            int gen = ++sSwitchGeneration;
            notifyListener();
            Intent request = new Intent(ACTION_SWITCH);
            request.setPackage(OHEALTH_PACKAGE);
            request.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            request.putExtra(EX_ID, item.id);
            request.putExtra(EX_STYLES, item.styleIndex);
            context.getApplicationContext().sendBroadcast(request);
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (gen == sSwitchGeneration && item.id.equals(sPendingId)) {
                    sPendingId = null;
                    log("switch timed out id=" + item.id);
                    try {
                        android.widget.Toast.makeText(context, "切换超时，请确认手表已连接",
                                android.widget.Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {}
                    notifyListener();
                }
            }, SWITCH_TIMEOUT_MS);
        } catch (Throwable t) {
            sPendingId = null;
            log("switch request failed: " + t);
            notifyListener();
        }
    }

    /** 让 OHealth 进程打开自己的原生表盘中心；不可用时由面板回退到 OHealth 设备页。 */
    public static void openCenter(Context context) {
        try {
            Intent request = new Intent(ACTION_OPEN_CENTER);
            request.setPackage(OHEALTH_PACKAGE);
            request.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            context.getApplicationContext().sendBroadcast(request);
        } catch (Throwable t) {
            log("open center request failed: " + t);
        }
    }

    /** 面板可见期间轻量轮询真实模式，不重新读取/解码表盘列表。 */
    public static void requestModeRefresh(Context context) {
        try {
            ensureClientReceiver(context);
            Intent request = new Intent(ACTION_MODE_REQUEST);
            request.setPackage(OHEALTH_PACKAGE);
            request.setFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            context.getApplicationContext().sendBroadcast(request);
        } catch (Throwable ignored) {}
    }

    private static ArrayList<Item> parseListResponse(Intent intent) {
        ArrayList<Item> out = new ArrayList<>();
        String[] ids = intent.getStringArrayExtra(EX_IDS);
        String[] names = intent.getStringArrayExtra(EX_NAMES);
        int[] styles = intent.getIntArrayExtra(EX_STYLES);
        boolean[] current = intent.getBooleanArrayExtra(EX_CURRENT);
        int[] lens = intent.getIntArrayExtra(EX_LENS);
        byte[] data = intent.getByteArrayExtra(EX_DATA);
        if (ids == null || data == null || lens == null) return out;
        int offset = 0;
        for (int i = 0; i < ids.length; i++) {
            int len = i < lens.length ? lens[i] : 0;
            if (len <= 0 || offset + len > data.length) break;
            byte[] thumbnailBytes = java.util.Arrays.copyOfRange(data, offset, offset + len);
            Bitmap bm = BitmapFactory.decodeByteArray(thumbnailBytes, 0, len);
            offset += len;
            if (bm == null) continue;
            out.add(new Item(ids[i], names != null && i < names.length ? names[i] : "",
                    styles != null && i < styles.length ? styles[i] : 0,
                    current != null && i < current.length && current[i], bm, thumbnailBytes));
        }
        return out;
    }

    private static Bitmap decodeHero(byte[] png) {
        if (png == null || png.length == 0) return null;
        try {
            return BitmapFactory.decodeByteArray(png, 0, png.length);
        } catch (Throwable t) {
            log("hero preview decode failed: " + t);
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------
    // OHealth process: server side.
    // ---------------------------------------------------------------------------------------

    public static void installOHealth(ClassLoader cl) {
        if (sServerInstalled) return;
        sServerInstalled = true;
        sHostLoader = cl;
        log("server installing in OHealth");
        hookNativeModeHeader(cl);
        try {
            Context app = AppCtx.current();
            if (app != null) ensureServerReceiver(app);
            else {
                XposedHelpers.findAndHookMethod(android.app.Application.class, "attach",
                        Context.class, new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam param) {
                                if (param.thisObject instanceof Context) {
                                    ensureServerReceiver((Context) param.thisObject);
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            log("server app hook failed: " + t);
        }
        try {
            Class<?> adapter = Class.forName(
                    "com.heytap.health.device.tab.watchface.WatchFaceAdapter", false, cl);
            XposedBridge.hookAllConstructors(adapter, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    sAdapter = new WeakReference<>(param.thisObject);
                }
            });
            for (Method method : adapter.getDeclaredMethods()) {
                if (method.getName().equals("onBindViewHolder")
                        && method.getParameterTypes().length == 2) {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            sAdapter = new WeakReference<>(param.thisObject);
                            try {
                                Object holder = param.args[0];
                                View view = (View) XposedHelpers.getObjectField(holder, "itemView");
                                if (view != null) ensureServerReceiver(view.getContext());
                            } catch (Throwable t) {
                                log("server receiver context unavailable: " + t);
                            }
                        }
                    });
                }
            }
            log("server adapter hook installed");
        } catch (Throwable t) {
            log("server adapter hook unavailable: " + t);
        }
    }

    /**
     * OHealth 设备页自己用 DeviceInfoItem.J1(UserDeviceInfo) 把“全智能模式 / 长续航模式 /
     * 轻智能模式”写到 mTvStatue。直接旁听这一原厂更新，不猜测字段；若页面尚未加载过，
     * currentWorkMode 再用同一个 UserDeviceInfo.connectionState 按 OHealth 的分类兜底。
     */
    private static void hookNativeModeHeader(ClassLoader cl) {
        try {
            Class<?> info = Class.forName(
                    "com.heytap.health.device.tab.itemview.wearable.DeviceInfoItem", false, cl);
            for (Method m : info.getDeclaredMethods()) {
                Class<?>[] types = m.getParameterTypes();
                if (!m.getName().equals("J1") || types.length != 1
                        || !types[0].getName().endsWith("UserDeviceInfo")) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            sInfoItem = new WeakReference<>(param.thisObject);
                            captureNativeWorkMode(param.thisObject, param.args[0]);
                        } catch (Throwable t) {
                            log("capture work mode failed: " + t);
                        }
                    }
                });
                log("mode header hook installed");
                return;
            }
            log("mode header method unavailable");
        } catch (Throwable t) {
            log("mode header hook unavailable: " + t);
        }
    }

    private static void captureNativeWorkMode(Object item, Object device) {
        if (!matchesTrackedWatch(device)) return;
        String raw = readNativeStatusText(item);
        if (raw == null) return;
        String mode = normalizeMode(raw);
        if (mode == null) {
            String low = raw.toLowerCase(java.util.Locale.ROOT);
            if (raw.contains("未连接") || raw.contains("已断开") || low.contains("disconnected")) {
                if (sWorkModeText != null) {
                    sWorkModeText = null;
                    publishWorkMode("");
                }
            }
            return;
        }
        if (mode.equals(sWorkModeText)) return;
        sWorkModeText = mode;
        log("native header work mode=" + raw + " -> " + mode);
        publishWorkMode(mode);
    }

    /**
     * 设备页字段名经过 R8 混淆/JADX 重命名，不能按 Java 源码里的 mTvStatue 查找。
     * J1 返回时遍历该 Item 自己的 TextView 实例，取内容正好是模式标签或断开状态的那一个。
     */
    private static String readNativeStatusText(Object item) {
        if (item == null) return null;
        for (Class<?> c = item.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!TextView.class.isAssignableFrom(f.getType())) continue;
                try {
                    f.setAccessible(true);
                    Object value = f.get(item);
                    if (!(value instanceof TextView)) continue;
                    String raw = String.valueOf(((TextView) value).getText());
                    String low = raw.toLowerCase(java.util.Locale.ROOT);
                    if (normalizeMode(raw) != null || raw.contains("未连接") || raw.contains("已断开")
                            || low.contains("disconnected")) {
                        return raw;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static boolean matchesTrackedWatch(Object device) {
        if (device == null) return false;
        Object adapter = sAdapter.get();
        if (adapter == null) return true;
        try {
            Object target = XposedHelpers.getObjectField(adapter, "o");
            if (target == null) return true;
            String a = strOrEmpty(XposedHelpers.callMethod(target, "getMac"));
            String b = strOrEmpty(XposedHelpers.callMethod(device, "getMac"));
            return a.isEmpty() || b.isEmpty() || a.equalsIgnoreCase(b);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 把 OHealth 的本地化显示文本归一为卡片使用的三种稳定模式标签。 */
    private static String normalizeMode(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        String low = s.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("全智能") || low.equals("smart mode")) return "全智能模式";
        if (s.contains("长续航") || low.contains("long battery") || low.contains("long endurance")) {
            return "长续航模式";
        }
        if (s.contains("轻智能") || low.equals("power saver") || low.contains("light smart")) {
            return "轻智能模式";
        }
        return null;
    }

    private static String connectionFallbackMode(ClassLoader cl) {
        try {
            Object adapter = sAdapter.get();
            if (adapter == null) return null;
            Object device = XposedHelpers.getObjectField(adapter, "o");
            if (device == null) return null;
            Object stateObj = XposedHelpers.callMethod(device, "getConnectionState");
            if (!(stateObj instanceof Integer)) return null;
            int state = (Integer) stateObj;
            Class<?> udi = Class.forName(
                    "com.heytap.health.devicemanager.processor.bean.UserDeviceInfo", false, cl);
            boolean bt = Boolean.TRUE.equals(XposedHelpers.callStaticMethod(udi, "isConnectedBT", state));
            boolean ble = Boolean.TRUE.equals(XposedHelpers.callStaticMethod(udi, "isConnectedBLE", state));
            if (bt) return "全智能模式";
            if (ble) return "长续航模式";
        } catch (Throwable ignored) {}
        return null;
    }

    private static String currentWorkMode(ClassLoader cl) {
        if (sWorkModeText != null) return sWorkModeText;
        try {
            Object item = sInfoItem.get();
            if (item != null) {
                String mode = normalizeMode(readNativeStatusText(item));
                if (mode != null) {
                    sWorkModeText = mode;
                    return mode;
                }
            }
        } catch (Throwable ignored) {}
        return cl == null ? null : connectionFallbackMode(cl);
    }

    private static void publishWorkMode(String mode) {
        Context app = sServerApp;
        if (app == null || mode == null) return;
        try {
            Intent out = new Intent(ACTION_MODE_RESULT);
            out.setPackage(MYDEVICES_PACKAGE);
            out.putExtra(EX_MODE, mode);
            app.sendBroadcast(out);
        } catch (Throwable t) {
            log("mode publish failed: " + t);
        }
    }

    private static void sendWorkMode(Context app) {
        String mode = currentWorkMode(sHostLoader);
        try {
            Intent out = new Intent(ACTION_MODE_RESULT);
            out.setPackage(MYDEVICES_PACKAGE);
            out.putExtra(EX_MODE, mode == null ? "" : mode);
            app.sendBroadcast(out);
        } catch (Throwable t) {
            log("mode reply failed: " + t);
        }
    }

    private static synchronized void ensureServerReceiver(Context context) {
        if (sServerReceiverRegistered || context == null) return;
        Context app = context.getApplicationContext();
        // Application.attach 时机传入的是尚未绑定 Application 的 base Context，必须使用
        // param.thisObject（Application 自己）注册，getApplicationContext() 此时还是 null。
        if (app == null) app = context;
        sServerApp = app;
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_REQUEST);
        filter.addAction(ACTION_SWITCH);
        filter.addAction(ACTION_OPEN_CENTER);
        filter.addAction(ACTION_MODE_REQUEST);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(sServerReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            app.registerReceiver(sServerReceiver, filter);
        }
        sServerReceiverRegistered = true;
        log("server receiver registered");
    }

    private static final BroadcastReceiver sServerReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (context == null || intent == null) return;
            final String action = intent.getAction();
            final PendingResult pending = goAsync();
            if (ACTION_OPEN_CENTER.equals(action)) {
                new Handler(Looper.getMainLooper()).post(() -> {
                    try { openNativeCenter(context); } catch (Throwable t) { log("open center failed: " + t); }
                    pending.finish();
                });
                return;
            }
            final Context app = context.getApplicationContext();
            if (ACTION_MODE_REQUEST.equals(action)) {
                new Thread(() -> {
                    try { sendWorkMode(app); } finally { pending.finish(); }
                }, "FCT-WatchMode").start();
                return;
            }
            final int rid = intent.getIntExtra(EX_REQUEST, 0);
            final String id = intent.getStringExtra(EX_ID);
            final int style = intent.getIntExtra(EX_STYLES, 0);
            new Thread(() -> {
                try {
                    if (ACTION_REQUEST.equals(action)) {
                        replyList(app, rid);
                    } else if (ACTION_SWITCH.equals(action)) {
                        performSwitch(app, id, style);
                    }
                } catch (Throwable t) {
                    log("server " + action + " failed: " + t);
                    if (ACTION_REQUEST.equals(action)) sendListError(app, rid, "表盘服务读取失败");
                    else sendSwitchResult(app, id, false, "表盘切换请求失败", null);
                } finally {
                    pending.finish();
                }
            }, "FCT-WatchFaceBridge").start();
        }
    };

    private static final class BeanState {
        String id;
        String name;
        String preview;
        int style;
        boolean current;
    }

    private static final class ReadyItem {
        String id;
        String name;
        int style;
        boolean current;
        byte[] thumbnail;
        String sourcePath;
    }

    /** 读取 OHealth 自己的数据管理器；同一份 Bean 列表同时提供当前选中标志和备用来源。 */
    private static Map<String, BeanState> dataManagerState(ClassLoader cl) {
        Map<String, BeanState> out = new HashMap<>();
        try {
            Class<?> snpCls = Class.forName("com.oplus.aiunit.vision.snp", false, cl);
            Object snp = XposedHelpers.callStaticMethod(snpCls, "l");
            if (snp == null) return out;
            Object dm = XposedHelpers.callMethod(snp, "g");
            if (dm == null) return out;
            Object raw = XposedHelpers.callMethod(dm, "k");
            if (!(raw instanceof List)) return out;
            for (Object bean : new ArrayList<>((List<?>) raw)) {
                try {
                    BeanState s = new BeanState();
                    s.id = String.valueOf(XposedHelpers.callMethod(bean, "getWfUnique"));
                    s.name = strOrEmpty(XposedHelpers.callMethod(bean, "getWfName"));
                    s.preview = strOrEmpty(XposedHelpers.callMethod(bean, "getCurrentPreviewUrl"));
                    s.style = intOf(XposedHelpers.callMethod(bean, "getCurrentStyleIndex"), 0);
                    s.current = Boolean.TRUE.equals(XposedHelpers.callMethod(bean, "isCurrent"));
                    if (!s.id.isEmpty() && !"null".equals(s.id)) out.put(s.id, s);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            log("data manager unavailable: " + t);
        }
        return out;
    }

    private static String adapterDeviceMac() {
        try {
            Object adapter = sAdapter.get();
            if (adapter == null) return "";
            Object device = XposedHelpers.getObjectField(adapter, "o");
            if (device == null) return "";
            return strOrEmpty(XposedHelpers.callMethod(device, "getMac"));
        } catch (Throwable t) {
            return "";
        }
    }

    private static List<ReadyItem> collectReady(ClassLoader cl) {
        Map<String, BeanState> dm = dataManagerState(cl);
        List<ReadyItem> out = new ArrayList<>();
        Object adapter = sAdapter.get();
        List<?> wrappers = null;
        if (adapter != null) {
            try {
                Object raw = XposedHelpers.getObjectField(adapter, "j");
                if (raw instanceof List) wrappers = new ArrayList<>((List<?>) raw);
            } catch (Throwable t) {
                log("adapter list unavailable: " + t);
            }
        }
        if (wrappers != null && !wrappers.isEmpty()) {
            for (Object wrapper : wrappers) {
                try {
                    Object simple = XposedHelpers.callMethod(wrapper, "e");
                    if (simple == null) continue;
                    String id = strOrEmpty(XposedHelpers.callMethod(simple, "e"));
                    String preview = strOrEmpty(XposedHelpers.callMethod(simple, "a"));
                    if (id.isEmpty() || "url_more".equals(id) || "url_more".equals(preview)) continue;
                    BeanState state = dm.get(id);
                    byte[] thumb = readThumbnail(preview, state == null ? null : state.preview);
                    if (thumb == null) continue;
                    ReadyItem r = new ReadyItem();
                    r.id = id;
                    r.name = state != null && !state.name.isEmpty() ? state.name : "手表表盘";
                    r.style = state != null ? state.style : 0;
                    r.current = state != null && state.current;
                    r.thumbnail = thumb;
                    r.sourcePath = resolvePreviewFile(preview, state == null ? null : state.preview).getAbsolutePath();
                    out.add(r);
                } catch (Throwable t) {
                    log("adapter item failed: " + t);
                }
            }
        }
        if (out.isEmpty()) {
            // 设备页还没打开过时，直接用数据管理器里已同步的表盘集合；仍是 OHealth 的真实数据。
            for (BeanState state : dm.values()) {
                byte[] thumb = readThumbnail(state.preview, null);
                if (thumb == null) continue;
                ReadyItem r = new ReadyItem();
                r.id = state.id;
                r.name = state.name.isEmpty() ? "手表表盘" : state.name;
                r.style = state.style;
                r.current = state.current;
                r.thumbnail = thumb;
                File source = resolvePreviewFile(state.preview, null);
                if (source != null) r.sourcePath = source.getAbsolutePath();
                out.add(r);
            }
        }
        return out;
    }

    private static byte[] readThumbnail(String preferred, String fallbackPath) {
        try {
            File f = resolvePreviewFile(preferred, fallbackPath);
            if (f == null) return null;
            Bitmap source = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (source == null) return null;
            Bitmap scaled = Bitmap.createScaledBitmap(source, THUMB_PX, THUMB_PX, true);
            Bitmap flattened = Bitmap.createBitmap(THUMB_PX, THUMB_PX, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(flattened);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(scaled, 0, 0, null);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            flattened.compress(Bitmap.CompressFormat.JPEG, 86, bytes);
            if (scaled != source) scaled.recycle();
            flattened.recycle();
            source.recycle();
            return bytes.toByteArray();
        } catch (Throwable t) {
            log("thumbnail failed: " + t);
            return null;
        }
    }

    private static File resolvePreviewFile(String preferred, String fallbackPath) {
        try {
            File f = preferred == null ? null : new File(preferred);
            if (f == null || !f.isFile()) f = fallbackPath == null ? null : new File(fallbackPath);
            return f != null && f.isFile() ? f : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 原样读取 OHealth 的高分辨率 RGBA PNG，保留圆形透明边缘供卡片主图叠加。 */
    private static byte[] readFileBytes(File file) {
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > 800_000) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off != buf.length) return null;
            return buf;
        } catch (Throwable t) {
            log("hero preview read failed: " + t);
            return null;
        }
    }

    private static void replyList(Context app, int rid) {
        ClassLoader cl = sHostLoader;
        if (cl == null) {
            sendListError(app, rid, "OHealth 桥未就绪");
            return;
        }
        List<ReadyItem> ready = collectReady(cl);
        if (ready.isEmpty()) {
            sendListError(app, rid, "未读取到表盘，请先打开一次 OHealth 设备页");
            return;
        }
        int n = ready.size();
        String mode = currentWorkMode(cl);
        String[] ids = new String[n];
        String[] names = new String[n];
        int[] styles = new int[n];
        boolean[] current = new boolean[n];
        int[] lens = new int[n];
        int total = 0;
        byte[] hero = null;
        for (int i = 0; i < n; i++) {
            ReadyItem r = ready.get(i);
            ids[i] = r.id;
            names[i] = r.name;
            styles[i] = r.style;
            current[i] = r.current;
            lens[i] = r.thumbnail.length;
            total += lens[i];
            if (r.current && r.sourcePath != null) hero = readFileBytes(new File(r.sourcePath));
        }
        if (total > 780_000) {
            log("payload too large bytes=" + total);
            sendListError(app, rid, "表盘缩略图过大");
            return;
        }
        byte[] blob = new byte[total];
        int pos = 0;
        for (ReadyItem r : ready) {
            System.arraycopy(r.thumbnail, 0, blob, pos, r.thumbnail.length);
            pos += r.thumbnail.length;
        }
        Intent out = new Intent(ACTION_RESPONSE);
        out.setPackage(MYDEVICES_PACKAGE);
        out.putExtra(EX_REQUEST, rid);
        out.putExtra(EX_IDS, ids);
        out.putExtra(EX_NAMES, names);
        out.putExtra(EX_STYLES, styles);
        out.putExtra(EX_CURRENT, current);
        out.putExtra(EX_LENS, lens);
        out.putExtra(EX_DATA, blob);
        if (hero != null) out.putExtra(EX_HERO, hero);
        out.putExtra(EX_MODE, mode == null ? "" : mode);
        app.sendBroadcast(out);
        int cur = 0;
        for (boolean b : current) if (b) cur++;
        log("list reply count=" + n + " current=" + cur + " bytes=" + total
                + " hero=" + (hero == null ? 0 : hero.length) + " mode=" + mode);
    }

    private static void sendListError(Context app, int rid, String message) {
        Intent out = new Intent(ACTION_RESPONSE);
        out.setPackage(MYDEVICES_PACKAGE);
        out.putExtra(EX_REQUEST, rid);
        out.putExtra(EX_ERROR, message);
        app.sendBroadcast(out);
        log("list error reply " + message);
    }

    private static void performSwitch(Context app, String id, int style) {
        ClassLoader cl = sHostLoader;
        if (cl == null || id == null || id.isEmpty()) {
            sendSwitchResult(app, id, false, "表盘服务未就绪", null);
            return;
        }
        try {
            // 确认请求的是 OHealth 当前真实列表中的表盘，而不是任意 ID。
            Map<String, BeanState> dm = dataManagerState(cl);
            Object adapter = sAdapter.get();
            boolean found = dm.containsKey(id);
            if (!found && adapter != null) {
                try {
                    List<?> wrappers = (List<?>) XposedHelpers.getObjectField(adapter, "j");
                    for (Object wrapper : wrappers) {
                        Object simple = XposedHelpers.callMethod(wrapper, "e");
                        if (simple != null && id.equals(String.valueOf(XposedHelpers.callMethod(simple, "e")))) {
                            found = true; break;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (!found) {
                sendSwitchResult(app, id, false, "未找到该表盘，请刷新后重试", null);
                return;
            }
            Class<?> mop = Class.forName("com.oplus.aiunit.vision.mop", false, cl);
            Method apply = mop.getDeclaredMethod("w", String.class, int.class);
            apply.setAccessible(true);
            Object observable = apply.invoke(null, id, style);
            if (observable == null) {
                sendSwitchResult(app, id, false, "表盘切换不可用", null);
                return;
            }
            Class<?> consumer = Class.forName("com.oplus.aiunit.vision.a04", false, cl);
            AtomicBoolean done = new AtomicBoolean(false);
            InvocationHandler success = (proxy, method, args) -> {
                if (method.getName().equals("accept")) {
                    boolean ok = args != null && args.length == 1 && Boolean.TRUE.equals(args[0]);
                    if (done.compareAndSet(false, true)) {
                        log("native apply callback id=" + id + " ok=" + ok);
                        byte[] hero = null;
                        if (ok) {
                            BeanState state = dataManagerState(cl).get(id);
                            if (state != null) {
                                hero = readFileBytes(resolvePreviewFile(state.preview, null));
                            }
                        }
                        sendSwitchResult(app, id, ok, ok ? "表盘已切换" : "手表未确认切换", hero);
                    }
                }
                return defaultInvocation(proxy, method, args);
            };
            InvocationHandler failure = (proxy, method, args) -> {
                if (method.getName().equals("accept")) {
                    if (done.compareAndSet(false, true)) {
                        log("native apply error id=" + id + " error=" + (args != null && args.length > 0 ? args[0] : ""));
                        sendSwitchResult(app, id, false, "切换失败，请确认手表已连接", null);
                    }
                }
                return defaultInvocation(proxy, method, args);
            };
            Object onNext = Proxy.newProxyInstance(consumer.getClassLoader(), new Class<?>[]{consumer}, success);
            Object onError = Proxy.newProxyInstance(consumer.getClassLoader(), new Class<?>[]{consumer}, failure);
            Method subscribe = observable.getClass().getMethod("b", consumer, consumer);
            subscribe.setAccessible(true);
            subscribe.invoke(observable, onNext, onError);
            log("native apply sent id=" + id + " style=" + style);
        } catch (Throwable t) {
            log("performSwitch failed: " + t);
            sendSwitchResult(app, id, false, "切换失败，请确认手表已连接", null);
        }
    }

    private static Object defaultInvocation(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "toString": return "FCT-WatchFace-Observer";
            case "hashCode": return System.identityHashCode(proxy);
            case "equals": return args != null && args.length == 1 && proxy == args[0];
            default: return null;
        }
    }

    private static void sendSwitchResult(Context app, String id, boolean ok, String message, byte[] hero) {
        Intent out = new Intent(ACTION_SWITCH_RESULT);
        out.setPackage(MYDEVICES_PACKAGE);
        out.putExtra(EX_ID, id);
        out.putExtra(EX_OK, ok);
        out.putExtra(EX_MESSAGE, message);
        if (hero != null && hero.length > 0) out.putExtra(EX_HERO, hero);
        app.sendBroadcast(out);
        log("switch result reply id=" + id + " ok=" + ok + " hero=" + (hero == null ? 0 : hero.length));
    }

    private static void openNativeCenter(Context app) throws Exception {
        String mac = "";
        String bleMac = "";
        try {
            Object adapter = sAdapter.get();
            if (adapter != null) {
                Object device = XposedHelpers.getObjectField(adapter, "o");
                if (device != null) {
                    mac = strOrEmpty(XposedHelpers.callMethod(device, "getMac"));
                    bleMac = strOrEmpty(XposedHelpers.callMethod(device, "getBleMac"));
                }
            }
        } catch (Throwable ignored) {}
        if (mac.isEmpty()) {
            try {
                Class<?> snpCls = Class.forName("com.oplus.aiunit.vision.snp", false, sHostLoader);
                Object snp = XposedHelpers.callStaticMethod(snpCls, "l");
                Object dm = snp == null ? null : XposedHelpers.callMethod(snp, "g");
                Object info = dm == null ? null : XposedHelpers.callMethod(dm, "h");
                if (info != null) mac = strOrEmpty(XposedHelpers.callMethod(info, "getDeviceMac"));
                if (bleMac.isEmpty()) bleMac = mac;
            } catch (Throwable t) {
                log("native center device unavailable: " + t);
            }
        }
        if (mac.isEmpty()) return;
        Class<?> cy5 = Class.forName("com.oplus.aiunit.vision.cy5", false, sHostLoader);
        Object info = cy5.getConstructor(String.class, String.class, int.class, String.class)
                .newInstance(mac, bleMac, 0, "");
        Class<?> vwn = Class.forName("com.oplus.aiunit.vision.vwn", false, sHostLoader);
        Object jump = vwn.getDeclaredConstructor().newInstance();
        Method go = vwn.getMethod("a", Context.class, cy5);
        go.setAccessible(true);
        go.invoke(jump, app, info);
        log("opened native watch-face center");
    }

    private static String strOrEmpty(Object value) {
        if (value == null) return "";
        String s = String.valueOf(value);
        return "null".equals(s) ? "" : s;
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }
}
