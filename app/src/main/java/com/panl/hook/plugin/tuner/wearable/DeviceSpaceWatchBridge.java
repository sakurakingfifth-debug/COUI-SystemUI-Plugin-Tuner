package com.panl.hook.plugin.tuner.wearable;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.app.Activity;
import android.content.Context;
import android.content.ContentProviderClient;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.Configuration;
import android.app.Instrumentation;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 设备空间（com.heytap.mydevices）识别非中国大陆 OHealth 已配对的欧加手表/手环。
 *
 * ColorOS 17 的 Device Space 是 domesticRelease。其 ConfigurationManager 只识别
 * com.heytap.health 的 oplus.devicecards.provider；国际版 OHealth 的包名是
 * com.heytap.health.international，没有这个 provider/协议，所以即使蓝牙已经和
 * OnePlus Watch 3 配对、OHealth 页面也在线显示，添加设备时仍只会打开 OHealth 首页，
 * 设备空间列表不会出现手表。
 *
 * 本 Hook 不修改 OHealth、不模拟配对，也不碰云端：设备空间已有的通用蓝牙卡片通道
 * （com.oplus.ebadge.WatchProvider）会在扫描时返回 JSON 卡片的 device_data 字符串。
 * 当独立开关开启时，这里只把“已与手机蓝牙配对、名称属于欧加系手表/手环”的设备补进该
 * 扫描结果，按 Device Space 的 WATCH 卡片模型生成独立记录（设备ID取哈希、不重复）。
 * 佩戴数据、通知、表盘、固件等仍完全由原版 OHealth 管理；本 Hook 仅让系统设备空间
 * 能看到并管理这张卡片。开关关闭或没有匹配的已配对手表时，原结果不变。
 */
public final class DeviceSpaceWatchBridge {
    private static final String TAG = "[FCT-WatchBridge] ";
    private static final String E_BADGE_URI = "com.oplus.ebadge.WatchProvider";
    /** 自定义图标资源标记；由 DeviceIconConverter.q 钩子映射到模块内真实手表外观图。 */
    private static final int WATCH_ICON_ID = 0x7f0f4242;
    private static boolean sInstalled;
    private static boolean sControlCentreInstalled;
    private static boolean sLaunchRoutingInstalled;
    private static boolean sDeviceManagerRefreshInstalled;
    private static final AtomicBoolean sAutoRefreshStarted = new AtomicBoolean();
    /** 桌面即时卡片点击手表时发出的原厂 eBadge 详情 Intent。 */
    private static final String E_BADGE_PACKAGE = "com.oplus.ebadge";
    private static final String ACTION_DEVICE_DETAILED_PANEL =
            "com.oplus.mydevices.ACTION_DEVICE_DETAILED_PANEL";
    private static final String BRIDGED_ID_PREFIX = "fct-intl-watch:";
    /** 仅用于从控制中心启动设备空间的一次性指令，普通打开设备空间不会携带。 */
    private static final String EXTRA_SHOW_WATCH_SHEET_ONCE =
            "com.panl.hook.plugin.tuner.extra.SHOW_BRIDGED_WATCH_SHEET_ONCE";
    private static final String EXTRA_WATCH_SHEET_DEVICE_ID =
            "com.panl.hook.plugin.tuner.extra.BRIDGED_WATCH_SHEET_DEVICE_ID";
    /** MyDevices 自带的透明 Activity，原生蓝牙插件面板也用它承载 COUI BottomSheet。 */
    private static final String SHEET_HOST_CLASS =
            "com.oplus.mydevices.deviceui.devicetypes.SelectDeviceTypeActivity";
    /** 当前进程里由本模块创建、只承载等待中面板的透明宿主。extra 消费后仍要按宿主生命周期处理。 */
    private static final Set<Activity> sTransparentSheetHosts =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Activity, Boolean>()));
    /** 透明宿主当前正在显示的手表与重建代次；旋转时据此在新方向重建同一张面板。 */
    private static final Map<Activity, SheetSession> sSheetSessions =
            Collections.synchronizedMap(new WeakHashMap<Activity, SheetSession>());
    private static final AtomicInteger sLogs = new AtomicInteger();

    private static final class SheetSession {
        final String name;
        final int battery;
        int generation;

        SheetSession(String name, int battery) {
            this.name = name;
            this.battery = battery;
        }
    }

    private DeviceSpaceWatchBridge() {
    }

    private static void log(String s) {
        if (sLogs.incrementAndGet() <= 40) XposedBridge.log(TAG + s);
    }

    /**
     * 仅安装到 SystemUI 主进程。控制中心的设备空间磁贴通过 DevicePlugin 的点击处理器
     * 启动 ebadge；桥接手表没有 ebadge 配对会话，最终会报“设备连接异常”。这里只替换
     * 真正执行点击 Runnable 的任务，保留原始的处理输入法/解锁/收起控制中心流程。
     */
    public static boolean installControlCentre(ClassLoader cl) {
        if (sControlCentreInstalled) return true;
        try {
            Class<?> clickRunnable = Class.forName(
                    "com.oplus.deviceplugin.sdk.ui.adapter.g$$ExternalSyntheticLambda0", false, cl);
            Method run = null;
            for (Method m : clickRunnable.getDeclaredMethods()) {
                if (m.getName().equals("run") && m.getParameterTypes().length == 0) {
                    run = m;
                    break;
                }
            }
            if (run == null) {
                XposedBridge.log(TAG + "control-centre click runnable not found");
                return false;
            }
            XposedBridge.hookMethod(run, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object device = XposedHelpers.getObjectField(param.thisObject, "f$0");
                        if (device == null) return;
                        // 非手表磁贴完全不扫描蓝牙，直接走系统原逻辑（例如 Enco 原生详情）。
                        Object type = XposedHelpers.callMethod(device, "getDeviceType");
                        if (!"WATCH".equals(String.valueOf(type))) return;
                        Object id = XposedHelpers.callMethod(device, "getDeviceId");
                        if (!(id instanceof String)) return;
                        Context ctx = AppCtx.current();
                        if (ctx == null) {
                            log("control-centre: context unavailable");
                            return;
                        }
                        if (routeControlCentreClick(ctx, (String) id)) param.setResult(null);
                    } catch (Throwable t) {
                        log("control-centre watch route failed: " + t);
                    }
                }
            });
            sControlCentreInstalled = true;
            log("hooked control-centre watch click runnable=1");
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "control-centre hook unavailable: " + t);
            return false;
        }
    }

    /** 只接管与真实已配对欧加手表哈希相等的点击；返回 true 表示已替换 ebadge。 */
    private static boolean routeControlCentreClick(Context ctx, String deviceId) {
        for (JSONObject watch : pairedOplusWearables(ctx)) {
            if (!deviceId.equals(watch.optString("mDeviceId"))) continue;
            try {
                ctx.startActivity(watchSheetHostIntent(deviceId));
            } catch (Throwable t) {
                log("control-centre: start sheet host failed: " + t);
                return false;
            }
            log("control-centre watch tile routed id=" + deviceId);
            return true;
        }
        return false;
    }

    private static Intent watchSheetHostIntent(String deviceId) {
        Intent open = new Intent("com.oplus.mydevices.ACTION_SELECT_DEVICE_TYPE_ACTIVITY");
        open.setComponent(new ComponentName("com.heytap.mydevices", SHEET_HOST_CLASS));
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        open.putExtra(EXTRA_SHOW_WATCH_SHEET_ONCE, true);
        open.putExtra(EXTRA_WATCH_SHEET_DEVICE_ID, deviceId);
        return open;
    }

    /**
     * 桌面快捷卡片不是普通 AppWidget，而是桌面进程内的即时卡片运行时。点击“查看设备”时
     * 运行时直接通过 Instrumentation 启动 com.oplus.ebadge.DeviceDetailsActivity，根本不
     * 经过 MyDevices 进程，所以设备空间/控制中心里的几次接管都覆盖不到它。
     *
     * 在桌面进程（以及 MyDevices 自身）的执行边界识别该原厂 Intent：只放行目标是 eBadge
     * 设备详情、动作是原厂详情，并且 device_id 正好等于本模块按卡片 MAC 加盐计算的哈希。
     * 替换为同样的透明宿主启动，让 MyDevices 弹出原生手表详情；其他耳机、原生 eBadge
     * 设备及没有命中哈希的点击一律保持原样。
     */
    public static void installLaunchRouting() {
        if (sLaunchRoutingInstalled) return;
        sLaunchRoutingInstalled = true;
        int hooks = 0;
        try {
            for (final Method m : Instrumentation.class.getDeclaredMethods()) {
                if (!"execStartActivity".equals(m.getName())) continue;
                Class<?>[] types = m.getParameterTypes();
                int intentArg = -1;
                for (int i = 0; i < types.length; i++) {
                    if (types[i] == Intent.class) {
                        intentArg = i;
                        break;
                    }
                }
                if (intentArg < 0) continue;
                final int idx = intentArg;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object value = param.args[idx];
                            if (!(value instanceof Intent)) return;
                            String clickedId = bridgedDesktopWatchId((Intent) value);
                            if (clickedId == null) return;
                            Context ctx = null;
                            for (Object arg : param.args) {
                                if (arg instanceof Context) {
                                    ctx = (Context) arg;
                                    break;
                                }
                            }
                            if (ctx == null) ctx = AppCtx.current();
                            if (ctx == null) {
                                log("desktop watch: context unavailable");
                                return;
                            }
                            // 桌面进程没有 BLUETOOTH_CONNECT，不能在这里扫已配对设备；
                            // 由 Intent 自带的 MAC 复算桥接哈希即可精确识别，不依赖蓝牙权限。
                            // 开关与真实配对仍在 MyDevices 弹出面板前再次校验。
                            if (!enabled(ctx)) return;
                            param.args[idx] = watchSheetHostIntent(clickedId);
                            log("desktop watch routed to native sheet id=" + clickedId);
                        } catch (Throwable t) {
                            log("desktop watch launch route failed: " + t);
                        }
                    }
                });
                hooks++;
            }
            log("hooked watch-detail launch routing overloads=" + hooks);
        } catch (Throwable t) {
            log("watch-detail launch hook unavailable: " + t);
        }
    }

    /** 返回桥接桌面卡片携带的手表 device_id；任何不是 eBadge 手表详情的 Intent 都返回 null。 */
    private static String bridgedDesktopWatchId(Intent intent) {
        if (intent == null || !ACTION_DEVICE_DETAILED_PANEL.equals(intent.getAction())) return null;
        ComponentName target = intent.getComponent();
        String targetPackage = target != null ? target.getPackageName() : intent.getPackage();
        if (!E_BADGE_PACKAGE.equals(targetPackage)) return null;
        String type = intent.getStringExtra("device_type");
        if (type != null && !"watch".equalsIgnoreCase(type)) return null;
        String id = intent.getStringExtra("device_id");
        String mac = intent.getStringExtra("device_mac_info");
        if (id == null || mac == null) return null;
        try {
            String expected = md5Hex(BRIDGED_ID_PREFIX + mac.trim().toUpperCase(Locale.ROOT));
            return expected.equalsIgnoreCase(id) ? id : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        installLaunchRouting();
        WearableDetailSheet.attachClassLoader(cl);
        WatchFaceCardBridge.installClient();
        hookTransparentSheetHost(cl);
        installDeviceManagerRefresh(cl);
        try {
            // aa.zo 的方法被 ART/R8 内联，直接 hook 其方法体不会命中；改挂它必经的
            // framework Binder 边界 ContentProviderClient.query（系统类不会被内联）。
            Method queryMethod = null;
            for (Method m : ContentProviderClient.class.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("query") && p.length == 5 && p[0] == Uri.class
                        && p[1] == String[].class && p[2] == String.class
                        && p[3] == String[].class && p[4] == String.class
                        && Cursor.class.isAssignableFrom(m.getReturnType())) {
                    queryMethod = m;
                    break;
                }
            }
            if (queryMethod != null) {
                XposedBridge.hookMethod(queryMethod, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Uri uri = (Uri) param.args[0];
                            if (uri == null || !uri.toString().contains(E_BADGE_URI)) return;
                            Object oldObj = param.getResult();
                            if (!(oldObj instanceof Cursor)) return;
                            List<JSONObject> watches = pairedOplusWearables();
                            if (watches.isEmpty()) return;
                            Cursor old = (Cursor) oldObj;
                            MatrixCursor out = new MatrixCursor(new String[]{"device_data"});
                            int col = old.getColumnIndex("device_data");
                            String selection = (String) param.args[2];
                            boolean byId = selection != null && !selection.isEmpty();
                            String wanted = byId && param.args[3] instanceof String[]
                                    && ((String[]) param.args[3]).length > 0 ? ((String[]) param.args[3])[0] : "";
                            if (byId) {
                                for (JSONObject j : watches) if (wanted.equals(j.optString("mDeviceId"))) {
                                    old.close(); out.addRow(new Object[]{j.toString()});
                                    param.setResult(out); log("returned watch by id"); return;
                                }
                            }
                            if (col >= 0 && old.moveToFirst()) {
                                do { out.addRow(new Object[]{old.getString(col)}); } while (old.moveToNext());
                            }
                            if (!byId) for (JSONObject j : watches) out.addRow(new Object[]{j.toString()});
                            old.close();
                            param.setResult(out);
                            log("injected watches=" + watches.size() + " rows=" + out.getCount());
                        } catch (Throwable t) { log("provider client hook failed: " + t); }
                    }
                });
                log("hooked ContentProviderClient.query");
            } else log("ContentProviderClient.query not found");
            // 设备空间 UI 实际点击入口（R8 名 aa.a10，源码名 QuickAppCardUiActionImpl）：
            // jumpDeviceDetail 把请求交给设备的 IDeviceController，桥接手表会交给没有
            // OHealth 会话的 ebadge 控制器。仅在 ID 等于桥接手表时留在设备空间，弹出
            // 原生样式底部详情面板；用户只在面板内主动点“手表设置”才进入 OHealth。
            try {
                Class<?> quick = Class.forName("aa.a10", false, cl);
                int quickHooks = 0;
                for (Method qm : quick.getDeclaredMethods()) {
                    Class<?>[] qp = qm.getParameterTypes();
                    if (qm.getName().equals("jumpDeviceDetail") && qp.length == 1 && qp[0] == String.class) {
                        XposedBridge.hookMethod(qm, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    String clickedId = (String) param.args[0];
                                    for (JSONObject watch : pairedOplusWearables()) {
                                        if (!String.valueOf(watch.optString("mDeviceId")).equals(clickedId)) continue;
                                        Context ctx = AppCtx.current();
                                        if (ctx == null) {
                                            Object at = Class.forName("android.app.ActivityThread")
                                                    .getMethod("currentActivityThread").invoke(null);
                                            Object app = at.getClass().getMethod("getApplication").invoke(at);
                                            if (app instanceof Context) ctx = (Context) app;
                                        }
                                        if (ctx == null) { log("click OHealth: context unavailable"); return; }
                                        int level = batteryLevelOf(watch);
                                        boolean shown = WearableDetailSheet.show(ctx,
                                                watch.optString("mDeviceName"), level);
                                        param.setResult(new Bundle());
                                        if (!shown) {
                                            // 面板异常时保持旧版可用路径，避免点击无响应。
                                            ctx.startActivity(oHealthDeviceIntent());
                                            log("in-place sheet unavailable; fallback OHealth id=" + clickedId);
                                        } else {
                                            log("click opened in-place watch sheet id=" + clickedId + " battery=" + level);
                                        }
                                        return;
                                    }
                                } catch (Throwable t) { log("click watch sheet failed: " + t); }
                            }
                        });
                        quickHooks++;
                    }
                }
                log("hooked quick-card jumpDeviceDetail=" + quickHooks);
            } catch (Throwable t) { log("quick-card hook unavailable: " + t); }
            // 卡片图片：设备空间用 DeviceIconConverter.q(资源ID,提供者包,文件) 从提供者
            // APK 提取图标。桥接卡片写入专用资源标记，仅在该标记出现时把模块 assets 中
            // 由 OHealth 真实手表页面提取的产品外观交给原生图标缓存，不替换其他设备图标。
            try {
                Class<?> iconConverter = Class.forName(
                        "com.heytap.mydevices.core.converter.product.DeviceIconConverter", false, cl);
                int iconHooks = 0;
                for (Method cm : iconConverter.getDeclaredMethods()) {
                    Class<?>[] cp = cm.getParameterTypes();
                    if (cm.getName().equals("q") && cp.length == 3 && cp[0] == int.class
                            && cp[1] == String.class && cp[2] == java.io.File.class) {
                        XposedBridge.hookMethod(cm, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam param) {
                                int iconId = (Integer) param.args[0];
                                if (iconId != WATCH_ICON_ID) return;
                                try {
                                    java.io.File dest = (java.io.File) param.args[2];
                                    boolean ok = WearableDetailSheet.writeWatchArt(AppCtx.current(), dest);
                                    param.setResult(ok);
                                    log("watch card art hooked id=" + iconId + " ok=" + ok
                                            + " provider=" + param.args[1]);
                                } catch (Throwable t) { log("watch card art hook failed: " + t); }
                            }
                        });
                        iconHooks++;
                    }
                }
                log("hooked watch card artwork converter=" + iconHooks);
            } catch (Throwable t) { log("watch artwork hook unavailable: " + t); }
            Class<?> query = Class.forName("aa.zo", false, cl);
            boolean all = false;
            boolean one = false;
            boolean raw = false;
            for (Method m : query.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                // R8 可能把 queryAllDevices 内联进调用者；真正读取 Provider 的公共方法是
                // a(Uri-string, selection, selectionArgs)，在它返回的 device_data 列表上追加。
                if (m.getName().equals("a") && p.length == 3
                        && p[0] == String.class && p[1] == String.class && p[2] == String[].class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                String uri = String.valueOf(param.args[0]);
                                if (!uri.contains(E_BADGE_URI)) return;
                                List<JSONObject> watches = pairedOplusWearables();
                                if (watches.isEmpty()) return;
                                List<String> joined = new ArrayList<>();
                                Object old = param.getResult();
                                if (old instanceof List) for (Object o : (List<?>) old) if (o != null) joined.add(String.valueOf(o));
                                String wanted = param.args[1] == null ? null
                                        : (param.args[2] instanceof String[] && ((String[]) param.args[2]).length > 0
                                        ? ((String[]) param.args[2])[0] : "");
                                if (wanted == null) {
                                    for (JSONObject j : watches) { String s = j.toString(); if (!joined.contains(s)) joined.add(s); }
                                } else {
                                    for (JSONObject j : watches) if (wanted.equals(j.optString("mDeviceId"))) { joined.clear(); joined.add(j.toString()); }
                                }
                                param.setResult(joined);
                                log("raw injected watches=" + watches.size() + " total=" + joined.size());
                            } catch (Throwable t) { log("raw query failed: " + t); }
                        }
                    });
                    raw = true;
                }
                if (m.getName().equals("queryAllDevices") && p.length == 1
                        && p[0] == String.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                String uri = String.valueOf(param.args[0]);
                                if (!uri.contains(E_BADGE_URI)) return;
                                List<JSONObject> watches = pairedOplusWearables();
                                if (watches.isEmpty()) return;
                                List<String> joined = new ArrayList<>();
                                Object old = param.getResult();
                                if (old instanceof List) {
                                    for (Object o : (List<?>) old) if (o != null) joined.add(String.valueOf(o));
                                }
                                for (JSONObject j : watches) {
                                    String raw = j.toString();
                                    if (!joined.contains(raw)) joined.add(raw);
                                }
                                param.setResult(joined);
                                log("injected " + watches.size() + " watch card(s), total=" + joined.size());
                            } catch (Throwable t) {
                                log("queryAllDevices failed: " + t);
                            }
                        }
                    });
                    all = true;
                }
                if (m.getName().equals("queryDeviceById") && p.length == 2
                        && p[0] == String.class && p[1] == String.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.getResult() instanceof String
                                        && !((String) param.getResult()).isEmpty()) return;
                                String uri = String.valueOf(param.args[0]);
                                if (!uri.contains(E_BADGE_URI)) return;
                                String id = String.valueOf(param.args[1]);
                                for (JSONObject j : pairedOplusWearables()) {
                                    if (id.equals(j.optString("mDeviceId")))
                                        param.setResult(j.toString());
                                }
                            } catch (Throwable t) {
                                log("queryDeviceById failed: " + t);
                            }
                        }
                    });
                    one = true;
                }
            }
            log("installed all=" + all + " byId=" + one + " raw=" + raw);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "install failed: " + t);
        }
    }

    /**
     * 设备空间会把扫描结果长期留在自己的本地缓存里，单纯重启进程后仍直接显示旧的卡片列表，
     * 不会重新询问 eBadge Provider。临时 root 恢复后桥接 Hook 虽然已经装载，但手表仍会被
     * 旧缓存遮住。这里在设备空间进程启动并创建自己的 DevicesManager 后，仅在桥接开关打开、
     * 且确有已连接的欧加穿戴设备时，请求它按原厂流程重新扫描 eBadge；不直接改它的数据库或内存缓存。
     */
    private static void installDeviceManagerRefresh(ClassLoader cl) {
        if (sDeviceManagerRefreshInstalled) return;
        sDeviceManagerRefreshInstalled = true;
        try {
            Class<?> managerClass = Class.forName(
                    "com.heytap.mydevices.core.device.DevicesManager", false, cl);
            XposedBridge.hookAllConstructors(managerClass, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    final Object manager = param.thisObject;
                    log("DevicesManager ready; schedule native rescan");
                    if (!sAutoRefreshStarted.compareAndSet(false, true)) return;
                    scheduleNativeRescan(manager, 0);
                }
            });
            log("hooked DevicesManager constructor");
        } catch (Throwable t) {
            log("DevicesManager refresh unavailable: " + t);
        }
    }

    private static void scheduleNativeRescan(final Object manager, final int attempt) {
        if (attempt > 4) return;
        long delay = attempt == 0 ? 2200L : 3500L;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                Context ctx = AppCtx.current();
                if (ctx == null || !enabled(ctx)) return;
                if (!hasConnectedOplusWearable(ctx)) {
                    log("native rescan waiting: no connected wearable");
                    scheduleNativeRescan(manager, attempt + 1);
                    return;
                }
                Method scan = manager.getClass().getMethod(
                        "scanDeviceApp", String.class, boolean.class);
                resetLaunchScanLimiter(manager.getClass().getClassLoader());
                scan.invoke(manager, E_BADGE_PACKAGE, true);
                log("native rescan requested ebadge");
            } catch (Throwable t) {
                log("native rescan failed attempt=" + attempt + " " + t);
                scheduleNativeRescan(manager, attempt + 1);
            }
        }, delay);
    }

    /**
     * 原厂用 aa.yo 的 24 小时启动扫描限频拦住短时间内的重复扫描（缓存里的旧结果也因此长期不刷新）。
     * 这里仅在自动补回流程中调用它自己的 clearHasScanDeviceApp(pkg)，清除该包的本次限频标记，
     * 让紧接着的 scanDeviceApp 真正走原厂扫描；不改设备库，不重启 Bluetooth，也不改其他包的标记。
     */
    private static void resetLaunchScanLimiter(ClassLoader cl) {
        try {
            Class<?> limiterClass = Class.forName("aa.yo", false, cl);
            Object limiter = limiterClass.getDeclaredConstructor().newInstance();
            limiterClass.getMethod("b", String.class).invoke(limiter, E_BADGE_PACKAGE);
            log("launch scan limiter cleared for ebadge");
        } catch (Throwable t) {
            log("launch scan limiter reset failed: " + t);
        }
    }

    /** 自动补回只针对系统蓝牙当前确实已连接的欧加手表/手环；仅已配对但离线时不触发重扫。 */
    private static boolean hasConnectedOplusWearable(Context ctx) {
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter == null || !adapter.isEnabled()) return false;
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return false;
            for (BluetoothDevice d : bonded) {
                String name = null;
                try { name = d.getName(); } catch (Throwable ignored) {}
                if (!isOplusWearableName(name)) continue;
                if (bluetoothDeviceConnected(d)) return true;
            }
        } catch (Throwable t) {
            log("connected wearable check failed: " + t);
        }
        return false;
    }

    /** BluetoothDevice.isConnected() 是隐藏 API，由 Xposed 进程反射；不可用时退回真实电量缓存判断。 */
    private static boolean bluetoothDeviceConnected(BluetoothDevice device) {
        try {
            Method isConnected = BluetoothDevice.class.getDeclaredMethod("isConnected");
            isConnected.setAccessible(true);
            Object value = isConnected.invoke(device);
            if (value instanceof Boolean) return (Boolean) value;
        } catch (Throwable ignored) {
        }
        return systemBatteryLevel(device) >= 0;
    }

    /**
     * 复用设备空间自带的透明主题 Activity（原生蓝牙详情面板的宿主）承载同一张 COUI 面板。
     * 只接管带一次性 extra 的启动：跳过该 Activity 原本的设备类型选择页面，只执行父类的
     * FragmentActivity 生命周期，使窗口保持透明、上一屏保持原样；面板退出时关闭这个透明宿主。
     * 普通打开设备类型选择、设备空间或蓝牙面板完全不携带 extra，原逻辑不受影响。
     */
    private static void hookTransparentSheetHost(ClassLoader cl) {
        try {
            Class<?> host = Class.forName(SHEET_HOST_CLASS, false, cl);
            int hooks = 0;
            for (final Method m : host.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("onCreate") && p.length == 1 && p[0] == Bundle.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            Activity activity = (Activity) param.thisObject;
                            if (!hasSheetLaunch(activity)) return;
                            sTransparentSheetHosts.add(activity);
                            try {
                                invokeParentLifecycle(activity, "onCreate", p, param.args);
                                param.setResult(null);
                                log("transparent sheet host created");
                            } catch (Throwable t) {
                                log("transparent sheet host create failed: " + t);
                            }
                        }
                    });
                    hooks++;
                } else if (m.getName().equals("onResume") && p.length == 0) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            Activity activity = (Activity) param.thisObject;
                            if (!sTransparentSheetHosts.contains(activity)) return;
                            try {
                                invokeParentLifecycle(activity, "onResume", p, param.args);
                                param.setResult(null);
                                if (hasSheetLaunch(activity)) consumeSheetLaunch(activity, activity.getIntent());
                            } catch (Throwable t) {
                                log("transparent sheet host resume failed: " + t);
                            }
                        }
                    });
                    hooks++;
                } else if (m.getName().equals("onConfigurationChanged") && p.length == 1
                        && p[0] == Configuration.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            Activity activity = (Activity) param.thisObject;
                            if (!sTransparentSheetHosts.contains(activity)) return;
                            // 原实现会在这时创建它自己的设备选择 Fragment；透明宿主从未执行
                            // 原 onCreate，绝不能放回原 onConfigurationChanged，否则会弹出
                            // “选择设备类型”并把正常手表面板和系统通知界面带乱。
                            param.setResult(null);
                            try {
                                invokeParentLifecycle(activity, "onConfigurationChanged", p, param.args);
                            } catch (Throwable t) {
                                log("transparent host config parent failed: " + t);
                            }
                            try {
                                SheetSession session = sSheetSessions.get(activity);
                                if (session == null || activity.isFinishing() || activity.isDestroyed()) return;
                                session.generation++;
                                int orientation = ((Configuration) param.args[0]).orientation;
                                log("transparent watch host configChanged orientation=" + orientation);
                                boolean rebuilt = WearableDetailSheet.rebuildForConfiguration(
                                        activity, session.name, session.battery, activity::finish);
                                if (rebuilt) {
                                    log("transparent watch sheet rebuilt orientation=" + orientation);
                                } else {
                                    log("transparent watch sheet rebuild pending orientation=" + orientation);
                                    showWatchSheetWhenReady(activity, session, 0, session.generation);
                                }
                            } catch (Throwable t) {
                                log("transparent host config rebuild failed: " + t);
                                try { activity.finish(); } catch (Throwable ignored) {}
                            }
                        }
                    });
                    hooks++;
                } else if (m.getName().equals("onDestroy") && p.length == 0) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            Activity activity = (Activity) param.thisObject;
                            if (!sTransparentSheetHosts.remove(activity)) return;
                            sSheetSessions.remove(activity);
                            try {
                                // 原类 onDestroy 会回收其设备选择流程；本次根本没有启动该流程，只走父类清理。
                                invokeParentLifecycle(activity, "onDestroy", p, param.args);
                                param.setResult(null);
                            } catch (Throwable t) {
                                log("transparent sheet host destroy failed: " + t);
                            }
                        }
                    });
                    hooks++;
                }
            }
            log("hooked transparent sheet host=" + hooks);
        } catch (Throwable t) {
            log("transparent sheet host unavailable: " + t);
        }
    }

    private static boolean hasSheetLaunch(Activity activity) {
        try {
            Intent intent = activity.getIntent();
            return intent != null && intent.getBooleanExtra(EXTRA_SHOW_WATCH_SHEET_ONCE, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 以 invokespecial 语义调用宿主父类的生命周期，绕开设备类型选择页自己的初始化与回收逻辑。
     * 不能用 Method.invoke：反射仍按虚分派回到被 Hook 的子类，会再次进入本钩子并递归。
     */
    private static void invokeParentLifecycle(Activity activity, String name, Class<?>[] types, Object[] args)
            throws Throwable {
        Class<?> declaring = activity.getClass().getSuperclass();
        while (declaring != null) {
            try {
                declaring.getDeclaredMethod(name, types);
                break;
            } catch (NoSuchMethodException ignored) {
                declaring = declaring.getSuperclass();
            }
        }
        if (declaring == null) throw new NoSuchMethodException(name);
        // findSpecial 要求 lookup 对 specialCaller（实际子类）有私有访问权限。
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(activity.getClass(), MethodHandles.lookup());
        MethodHandle parent = lookup.findSpecial(declaring, name, MethodType.methodType(void.class, types),
                activity.getClass());
        Object[] call = new Object[args.length + 1];
        call[0] = activity;
        System.arraycopy(args, 0, call, 1, args.length);
        parent.invokeWithArguments(call);
    }

    private static void consumeSheetLaunch(Activity activity, Intent intent) {
        try {
            if (intent == null || !intent.getBooleanExtra(EXTRA_SHOW_WATCH_SHEET_ONCE, false)) return;
            String wantedId = intent.getStringExtra(EXTRA_WATCH_SHEET_DEVICE_ID);
            intent.removeExtra(EXTRA_SHOW_WATCH_SHEET_ONCE);
            intent.removeExtra(EXTRA_WATCH_SHEET_DEVICE_ID);
            JSONObject target = null;
            for (JSONObject watch : pairedOplusWearables(activity)) {
                if (wantedId == null || wantedId.equals(watch.optString("mDeviceId"))) {
                    target = watch;
                    break;
                }
            }
            if (target == null) {
                log("control-centre launch: bridged watch no longer available");
                return;
            }
            final String name = target.optString("mDeviceName");
            final int battery = batteryLevelOf(target);
            SheetSession session = new SheetSession(name, battery);
            sSheetSessions.put(activity, session);
            log("control-centre transparent host ready; showing sheet");
            final int generation = session.generation;
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> showWatchSheetWhenReady(activity, session, 0, generation), 100L);
        } catch (Throwable t) {
            log("control-centre launch consume failed: " + t);
        }
    }

    private static void showWatchSheetWhenReady(Activity activity, SheetSession session,
                                                int attempt, int generation) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            // 旋转会递增代次并立即重建；旧方向尚未执行的重试必须作废，不能重复弹窗。
            if (session.generation != generation || sSheetSessions.get(activity) != session) return;
            boolean shown = WearableDetailSheet.show(
                    activity, session.name, session.battery, activity::finish);
            if (shown) {
                log("control-centre one-shot sheet shown battery=" + session.battery
                        + " attempt=" + attempt + " generation=" + generation);
                return;
            }
            if (attempt < 40) {
                new Handler(Looper.getMainLooper()).postDelayed(
                        () -> showWatchSheetWhenReady(activity, session, attempt + 1, generation), 100L);
            } else {
                log("control-centre one-shot sheet unavailable after retries");
                // 备用退路：面板确实无法创建时关闭透明宿主，绝不把用户困在空窗口里。
                try { activity.finish(); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            log("control-centre show failed: " + t);
            try { activity.finish(); } catch (Throwable ignored) {}
        }
    }

    private static boolean enabled(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    Const.K_DEVICE_SPACE_WATCH_BRIDGE, 0) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static Intent oHealthDeviceIntent() {
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(
                "healthap://app/path=100?extra_launch_type=7&tab=3"));
        open.setComponent(new ComponentName("com.heytap.health.international",
                "com.heytap.health.router.RouterActivity"));
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return open;
    }

    private static int batteryLevelOf(JSONObject card) {
        try {
            JSONArray list = card.optJSONArray("mBatteryInfoList");
            if (list != null && list.length() > 0) return list.getJSONObject(0).optInt("value", -1);
        } catch (Throwable ignored) {}
        return -1;
    }

    /** 欧加系穿戴的蓝牙名称（不依赖地区/账号），排除手机、耳机、配件。 */
    private static boolean isOplusWearableName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        boolean brand = n.contains("oneplus") || n.contains("oppo") || n.contains("realme");
        boolean kind = n.contains("watch") || n.contains("band") || n.contains("wear")
                || n.contains("手表") || n.contains("手环");
        return brand && kind;
    }

    private static List<JSONObject> pairedOplusWearables() {
        return pairedOplusWearables(null);
    }

    private static List<JSONObject> pairedOplusWearables(Context suppliedContext) {
        List<JSONObject> out = new ArrayList<>();
        try {
            Context ctx = suppliedContext != null ? suppliedContext : AppCtx.current();
            if (ctx == null) {
                try {
                    Object at = Class.forName("android.app.ActivityThread")
                            .getMethod("currentActivityThread").invoke(null);
                    Object app = at == null ? null : at.getClass()
                            .getMethod("getApplication").invoke(at);
                    if (app instanceof Context) ctx = (Context) app;
                } catch (Throwable ignored) {}
            }
            if (ctx == null) { log("context unavailable"); return out; }
            if (!enabled(ctx)) { return out; }
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter == null || !adapter.isEnabled()) return out;
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return out;
            long now = System.currentTimeMillis();
            for (BluetoothDevice d : bonded) {
                String name = null;
                String mac = null;
                try { name = d.getName(); } catch (Throwable ignored) {}
                try { mac = d.getAddress(); } catch (Throwable ignored) {}
                if (mac == null || !isOplusWearableName(name)) continue;
                log("matched bonded wearable name=" + name);
                int battery = systemBatteryLevel(d);
                log("card battery for " + name + " = " + battery);
                out.add(buildCard(name.trim(), mac.toUpperCase(Locale.ROOT), now, battery));
            }
        } catch (SecurityException e) {
            log("Bluetooth permission unavailable: " + e.getMessage());
        } catch (Throwable t) {
            log("bonded scan failed: " + t);
        }
        return out;
    }

    /**
     * 克隆设备空间原生通用蓝牙卡片（EBadgeProvider 返回的 DeviceModel JSON）的字段集合，
     * 仅改为 WATCH 类型及该手表的名称/MAC/哈希ID；有真实系统电量时按原生 BatteryInfo
     * 填入，无读数时留空不估算。连接/通知/表盘操作仍由 OHealth 原厂入口负责。
     */
    private static JSONObject buildCard(String name, String mac, long now, int batteryLevel) throws Exception {
        String id = md5Hex(BRIDGED_ID_PREFIX + mac);
        JSONObject j = new JSONObject();
        j.put("autoSwitch", false);
        JSONArray batteryInfo = new JSONArray();
        if (batteryLevel >= 0 && batteryLevel <= 100) {
            // 与设备空间原生 DeviceModel 相同的 BatteryInfo 结构；SINGLE 表示手表整体电量。
            // 电量来自系统 BluetoothDevice.getBatteryLevel()（OHealth/系统蓝牙维护的真实值）。
            // 该读取在本机 ColorOS 上不返回充电状态，因此不伪造充电图标，charge=false。
            batteryInfo.put(new JSONObject().put("batteryType", "SINGLE")
                    .put("charge", false).put("value", batteryLevel));
        }
        j.put("mBatteryInfoList", batteryInfo);
        j.put("cardStyle", 0);
        j.put("connectProtocol", 2);
        JSONObject conn = new JSONObject();
        conn.put("connectState", "CONNECTED");
        conn.put("coordinationState", "DEFAULT");
        conn.put("lastConnectTime", now);
        conn.put("lastDisconnectTime", now);
        j.put("connection", conn);
        // 设备空间的 CardsManager 按白名单产品型号取卡片模板，不能用蓝牙显示名。
        // OWW242 是产品白名单中的 OnePlus Watch 3（产品ID sAm2，支持 watch 卡片）。
        String n = name.toLowerCase(Locale.ROOT);
        String model = n.contains("oneplus") && n.contains("watch 3") ? "OWW242"
                : n.contains("oneplus") && n.contains("watch 2") ? "OWW221"
                : n.contains("oneplus") && n.contains("watch 2r") ? "OWW231" : "OWW242";
        j.put("data", new JSONObject().put("model", model).toString());
        j.put("mDeviceId", id);
        j.put("feature", 0);
        j.put("iconUrl", "");
        j.put("isActive", false);
        j.put("isSupportNoiseCanceling", false);
        j.put("linkageVersion", 0);
        // 复用设备空间原生 RemoteCards 的 deepLinks 动作结构。缺少它时卡片只能显示；
        // 点击会去查并不存在的 RemoteCards 绑定并提示重新配对。国际版手表由 OHealth
        // 持有真实会话，点击直接交还原厂设备页即可，不伪造任何蓝牙/健康操作。
        JSONObject action = new JSONObject();
        action.put("intentExtraList", new JSONArray());
        action.put("mDeepLinksUrl", "healthap://app/path=100?extra_launch_type=7&tab=3");
        action.put("mDeviceId", mac);
        action.put("mMenuActionType", "deepLinks");
        action.put("mMenuIconId", 2131231736);
        action.put("mMenuIconIdDark", -1);
        action.put("mMenuIconUrl", "");
        action.put("mMenuIntentAction", "");
        action.put("mMenuIntentClass", "");
        action.put("mMenuIntentHaveExtra", 0);
        action.put("mMenuIntentPackage", "com.heytap.health.international");
        action.put("mMenuName", "");
        j.put("mActionMenuList", new JSONArray().put(action));
        j.put("mAuthority", E_BADGE_URI);
        // 原生旧字段布局：可显示设备为 [0]，真正的数值由 mBatteryInfoList 的 value 提供。
        j.put("mBatteryList", batteryLevel >= 0 && batteryLevel <= 100
                ? new JSONArray().put(0) : new JSONArray());
        j.put("mConnectState", "CONNECTED");
        j.put("mConnectTime", 0);
        j.put("mDeviceIcon", WATCH_ICON_ID);
        j.put("mIsSupportAudioConnect", false);
        j.put("mIsSupportMultiConnect", false);
        j.put("mPriority", 0);
        j.put("mMacAddress", mac);
        j.put("modelId", model);
        j.put("mDeviceName", name);
        j.put("shortcuts", new JSONArray());
        j.put("status", 0);
        j.put("switchMenuList", new JSONArray());
        j.put("timestamp", 0);
        j.put("mDeviceType", "WATCH");
        j.put("versionCode", 1);
        j.put("videoUrl", "");
        return j;
    }

    /** 读取系统蓝牙缓存的真实设备电量；不发起连接、不干扰 OHealth 的配对/数据通道。 */
    private static int systemBatteryLevel(BluetoothDevice device) {
        try {
            Method gbl = BluetoothDevice.class.getDeclaredMethod("getBatteryLevel");
            gbl.setAccessible(true);
            Object value = gbl.invoke(device);
            return value instanceof Integer ? (Integer) value : -1;
        } catch (Throwable t) {
            log("system battery level unavailable: " + t);
            return -1;
        }
    }

    private static String md5Hex(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return b.toString();
    }
}
