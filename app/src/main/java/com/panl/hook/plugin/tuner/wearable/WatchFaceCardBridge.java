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

import com.panl.hook.plugin.tuner.AppCtx;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.ref.WeakReference;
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
    private static final int THUMB_PX = 180;
    private static final int REQUEST_TIMEOUT_MS = 3200;
    private static final int SWITCH_TIMEOUT_MS = 12000;

    private static final AtomicInteger LOGS = new AtomicInteger();

    /** OHealth 进程：最近一次绑定表盘适配器，用来读取原始顺序及设备 MAC。 */
    private static ClassLoader sHostLoader;
    private static WeakReference<Object> sAdapter = new WeakReference<>(null);
    private static boolean sServerInstalled;
    private static boolean sServerReceiverRegistered;
    private static boolean sClientInstalled;
    private static boolean sClientReceiverRegistered;

    /** MyDevices 进程：给当前面板的快照和切换状态。 */
    private static volatile List<Item> sItems = Collections.emptyList();
    private static volatile boolean sLoading;
    private static volatile boolean sLoadedOnce;
    private static volatile String sLastError;
    private static volatile String sPendingId;
    /** 当前表盘原始 RGBA 预览（466×466）；只更新卡片主图，不用于列表缩略图。 */
    private static volatile Bitmap sCurrentFace;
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

        Item(String id, String name, int styleIndex, boolean current, Bitmap thumbnail) {
            this.id = id;
            this.name = name == null || name.isEmpty() ? "手表表盘" : name;
            this.styleIndex = styleIndex;
            this.current = current;
            this.thumbnail = thumbnail;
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

    public static Bitmap currentFace() {
        return sCurrentFace;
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
                        sLastError = error;
                        log("list error: " + error);
                        notifyListener();
                        return;
                    }
                    ArrayList<Item> parsed = parseListResponse(intent);
                    Bitmap hero = decodeHero(intent.getByteArrayExtra(EX_HERO));
                    if (hero != null) sCurrentFace = hero;
                    sItems = Collections.unmodifiableList(parsed);
                    sLoading = false;
                    sLoadedOnce = true;
                    sLastError = null;
                    log("list received count=" + parsed.size());
                    notifyListener();
                } else if (ACTION_SWITCH_RESULT.equals(action)) {
                    String id = intent.getStringExtra(EX_ID);
                    if (id == null || !id.equals(sPendingId)) return;
                    boolean ok = intent.getBooleanExtra(EX_OK, false);
                    String message = intent.getStringExtra(EX_MESSAGE);
                    sPendingId = null;
                    int gen = sSwitchGeneration;
                    if (ok) {
                        Bitmap hero = decodeHero(intent.getByteArrayExtra(EX_HERO));
                        if (hero != null) sCurrentFace = hero;
                        List<Item> updated = new ArrayList<>();
                        for (Item old : sItems) {
                            Item copy = old; // Item.current is only mutated below on the main thread.
                            copy.current = old.id.equals(id);
                            updated.add(copy);
                        }
                        sItems = Collections.unmodifiableList(updated);
                        log("switch success id=" + id);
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
                sLastError = "表盘数据解析失败";
                log("client receive failed: " + t);
                notifyListener();
            }
        }
    };

    /** 面板打开时请求一次真实表盘列表；已有缓存会先显示，再静默刷新。 */
    public static void requestRefresh(Context context) {
        try {
            ensureClientReceiver(context);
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
                    sLastError = "表盘服务未连接，请启用 OHealth 作用域";
                    log("list request timed out rid=" + rid);
                    notifyListener();
                }
            }, REQUEST_TIMEOUT_MS);
        } catch (Throwable t) {
            sLoading = false;
            sLastError = "表盘服务不可用";
            log("request failed: " + t);
            notifyListener();
        }
    }

    public static void switchTo(Context context, Item item) {
        if (item == null || item.current || sPendingId != null) return;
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
            Bitmap bm = BitmapFactory.decodeByteArray(data, offset, len);
            offset += len;
            if (bm == null) continue;
            out.add(new Item(ids[i], names != null && i < names.length ? names[i] : "",
                    styles != null && i < styles.length ? styles[i] : 0,
                    current != null && i < current.length && current[i], bm));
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

    private static synchronized void ensureServerReceiver(Context context) {
        if (sServerReceiverRegistered || context == null) return;
        Context app = context.getApplicationContext();
        // Application.attach 时机传入的是尚未绑定 Application 的 base Context，必须使用
        // param.thisObject（Application 自己）注册，getApplicationContext() 此时还是 null。
        if (app == null) app = context;
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_REQUEST);
        filter.addAction(ACTION_SWITCH);
        filter.addAction(ACTION_OPEN_CENTER);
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
        app.sendBroadcast(out);
        int cur = 0;
        for (boolean b : current) if (b) cur++;
        log("list reply count=" + n + " current=" + cur + " bytes=" + total
                + " hero=" + (hero == null ? 0 : hero.length));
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
