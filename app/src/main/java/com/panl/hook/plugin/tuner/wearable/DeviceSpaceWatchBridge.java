package com.panl.hook.plugin.tuner.wearable;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.ContentProviderClient;
import android.content.ComponentName;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

import com.panl.hook.plugin.tuner.AppCtx;
import com.panl.hook.plugin.tuner.Const;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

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
    private static final AtomicInteger sLogs = new AtomicInteger();

    private DeviceSpaceWatchBridge() {
    }

    private static void log(String s) {
        if (sLogs.incrementAndGet() <= 40) XposedBridge.log(TAG + s);
    }

    public static void install(ClassLoader cl) {
        if (sInstalled) return;
        sInstalled = true;
        WearableDetailSheet.attachClassLoader(cl);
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
        List<JSONObject> out = new ArrayList<>();
        try {
            Context ctx = AppCtx.current();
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
        String id = md5Hex("fct-intl-watch:" + mac);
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
