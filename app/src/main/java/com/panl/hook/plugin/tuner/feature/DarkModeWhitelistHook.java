package com.panl.hook.plugin.tuner.feature;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 特性补全：解除「三方应用暗色（体验版）」的暗色白名单。
 *
 * <p>ColorOS 默认只把云端管理清单（sys_dark_mode_third_app_managed.xml）里、且未被标记为
 * “原生已支持暗色”的应用放进 设置 → 显示与亮度 → 暗色模式设置 → 三方应用暗色（体验版）。
 * 设置进程只负责展示与写 open_app/click_app；应用能否真正被强制暗色由 system_server 的
 * OplusDarkModeServiceManager 下发 OplusDarkModeData（isRusApp / mOpenByUser 等）决定。
 *
 * <p>因此本功能分两处 hook，且全部在调用时动态读取开关 fct_feature_dark_whitelist（默认 0）：
 * <ul>
 *   <li>com.android.settings：DarkModeFileUtils.getAppMap() 返回的清单里补上所有有桌面入口的应用，
 *       并把原清单中 curType/oldType=1（会被隐藏）的条目恢复为可切换；</li>
 *   <li>system_server：OplusDarkModeServiceManager 对任意已开启（在 open_app 中）的应用返回
 *       合成的 RUS 数据，使框架的 OplusDarkModeManager 像对待白名单应用一样给它强制暗色；
 *       关闭开关后完全回到原厂逻辑。</li>
 * </ul>
 */
public final class DarkModeWhitelistHook {
    private DarkModeWhitelistHook() {}

    /** 特性补全里的开关（Settings.Global）：0 关闭（默认），1 开启。 */
    public static final String K_ON = "fct_feature_dark_whitelist";

    private static final String TAG = "[FCT-DarkAll] ";
    private static final String SETTINGS_CLS = "com.oplus.settings.feature.display.darkmode.utils.DarkModeFileUtils";
    private static final String ENTITY_CLS = SETTINGS_CLS + "$AppEntity";
    private static final String SERVER_CLS = "com.android.server.OplusDarkModeServiceManager";
    private static final String DATA_CLS = "com.oplus.darkmode.OplusDarkModeData";
    private static final String KEY_DATA = "dark_mode_list";
    private static final String KEY_OPEN_APP = "DarkMode_open_app";
    private static final String KEY_DARK_STATE = "dark_mode_state";
    private static final String SYSTEMUI = "com.android.systemui";

    // system_server 侧缓存（避免每次 relayout 都走一遍 SettingsProvider / 反射）
    private static volatile boolean sOn;
    private static volatile long sOnAt = -100000L;
    private static volatile Set<String> sSysOpen = new HashSet<>();
    private static volatile long sOpenAt = -100000L;
    private static volatile Class<?> sDataCls;
    private static volatile Constructor<?> sDataCtor;
    private static volatile long sLastLogAt;
    private static volatile String sLastLogMsg;
    private static volatile int sApplied;

    // OplusSettingsProvider 补全清单（不依赖设置作用域）
    private static final String MANAGED_REL = "/darkmode/sys_dark_mode_third_app_managed.xml";
    private static final Pattern P_TAG = Pattern.compile("<p\\b[^>]*>");
    private static final Pattern A_ATTR = Pattern.compile("\\battr=\"([^\"]+)\"");
    private static final Pattern A_CUR = Pattern.compile("\\bcurType=\"([^\"]+)\"");
    private static final Pattern A_OLD = Pattern.compile("\\boldType=\"([^\"]+)\"");
    private static volatile String sManagedCache;
    private static volatile String sManagedCacheKey;
    private static volatile long sManagedCacheAt = -100000L;
    private static volatile int sProviderHits;

    private static void log(String s) {
        try { XposedBridge.log(TAG + s); } catch (Throwable ignored) {}
    }

    /** 限频日志：同一消息 15 秒内只打一次，避免 relayout 刷屏。 */
    private static void logLimited(String s) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (s.equals(sLastLogMsg) && now - sLastLogAt < 15000L) return;
        sLastLogMsg = s;
        sLastLogAt = now;
        log(s);
    }

    /* ==================== Settings 进程（com.android.settings） ==================== */

    public static void installSettings(final ClassLoader cl) {
        try {
            final Class<?> entityCls = XposedHelpers.findClass(ENTITY_CLS, cl);
            final Constructor<?> ctor = entityCls.getDeclaredConstructor(long.class, int.class, int.class, int.class);
            final Method setVer = entityCls.getDeclaredMethod("setVersionCodes", long.class);
            final Method setOld = entityCls.getDeclaredMethod("setOldType", int.class);
            final Method setCur = entityCls.getDeclaredMethod("setCurType", int.class);
            final Method setRec = entityCls.getDeclaredMethod("setRecommendApp", int.class);
            XposedHelpers.findAndHookMethod(SETTINGS_CLS, cl, "getAppMap", Context.class, Map.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length < 2) return;
                        if (!(p.args[0] instanceof Context) || !(p.args[1] instanceof Map)) return;
                        Context ctx = (Context) p.args[0];
                        Map map = (Map) p.args[1];
                        if (Settings.Global.getInt(ctx.getContentResolver(), K_ON, 0) == 0) return;

                        int normalized = 0;
                        int added = 0;
                        Set<String> launchable = launchablePackages(ctx);

                        // 1) 原白名单里被 curType/oldType=1 “隐藏”的条目恢复为普通可切换应用，
                        //    同时清掉 isRec，避免打开页面时被自动勾选。
                        for (Object key : new ArrayList(map.keySet())) {
                            Object ent = map.get(key);
                            String pkg = String.valueOf(key);
                            launchable.remove(pkg);
                            if (ent == null || !entityCls.isInstance(ent)) continue;
                            int cur = intOf(field(ent, "curType"));
                            int old = intOf(field(ent, "oldType"));
                            if (cur == 1 || old == 1) {
                                setVer.invoke(ent, Long.valueOf(0L));
                                setOld.invoke(ent, Integer.valueOf(0));
                                setCur.invoke(ent, Integer.valueOf(0));
                                setRec.invoke(ent, Integer.valueOf(0));
                                normalized++;
                            }
                        }

                        // 2) 其余所有带桌面入口的应用全部加入清单（进入“其他应用”分组）。
                        for (String pkg : launchable) {
                            if (pkg == null || pkg.isEmpty() || map.containsKey(pkg)) continue;
                            map.put(pkg, ctor.newInstance(Long.valueOf(0L), Integer.valueOf(0),
                                    Integer.valueOf(0), Integer.valueOf(0)));
                            added++;
                        }
                        logLimited("settings map normalized=" + normalized + " added=" + added + " total=" + map.size());
                    } catch (Throwable t) {
                        logLimited("settings getAppMap failed: " + t);
                    }
                }
            });
            log("settings hooks installed");
        } catch (Throwable t) {
            log("settings hooks skipped: " + t);
        }
    }

    private static Set<String> launchablePackages(Context ctx) {
        Set<String> out = new HashSet<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(intent, 0);
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        out.add(ri.activityInfo.packageName);
                    }
                }
            }
        } catch (Throwable t) {
            logLimited("query launcher activities failed: " + t);
        }
        return out;
    }

    /* ==================== system_server（android） ==================== */

    public static void installSystemServer(final ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(SERVER_CLS, cl);
            int n = 0;

            // 1) 查询单个应用的暗色数据（SessionExtImpl.hookrelayout 每次 relayout 都会调用，
            //    应用进程自己的 getDarkModeData 回退也会通过 binder 走到这里）。
            XposedBridge.hookAllMethods(cls, "getDarkModeDataEntity", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled()) return;
                        if (p.args == null || p.args.length < 1 || !(p.args[0] instanceof String)) return;
                        String pkg = (String) p.args[0];
                        if (pkg.isEmpty()) return;
                        Object orig = p.getResult();
                        if (!needsSynthetic(orig)) return;
                        boolean night = orig != null ? boolOf(field(orig, "isNightMode")) : nightState();
                        boolean open = openApps(p.thisObject).contains(pkg);
                        p.setResult(makeData(cl, pkg, night, open));
                        markApplied();
                    } catch (Throwable t) {
                        logLimited("getDarkModeDataEntity failed: " + t);
                    }
                }
            });
            n++;

            // 2) 供 SystemUI 等在进程绑定时拿到全部应用的数据；把已开启的额外应用补进去。
            XposedBridge.hookAllMethods(cls, "getAllDarkModeDataEntity", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled()) return;
                        Object res = p.getResult();
                        ArrayList<Object> out = new ArrayList<>();
                        Set<String> have = new HashSet<>();
                        if (res instanceof List) {
                            for (Object o : (List<?>) res) {
                                if (o == null) continue;
                                out.add(o);
                                Object name = field(o, "mPackageName");
                                if (name instanceof String) have.add((String) name);
                            }
                        }
                        boolean night = nightState();
                        for (String pkg : openApps(p.thisObject)) {
                            if (pkg == null || pkg.isEmpty() || SYSTEMUI.equals(pkg) || have.contains(pkg)) continue;
                            out.add(makeData(cl, pkg, night, true));
                        }
                        p.setResult(out);
                    } catch (Throwable t) {
                        logLimited("getAllDarkModeDataEntity failed: " + t);
                    }
                }
            });
            n++;

            // 3) 是否属于“暗色数据清单里的应用”（SystemUI 用来判断导航栏颜色等）。
            XposedBridge.hookAllMethods(cls, "isAppInDarkModeDataEntity", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled()) return;
                        if (Boolean.TRUE.equals(p.getResult())) return;
                        if (p.args == null || p.args.length < 1 || !(p.args[0] instanceof String)) return;
                        if (openApps(p.thisObject).contains((String) p.args[0])) p.setResult(Boolean.TRUE);
                    } catch (Throwable t) {
                        logLimited("isAppInDarkModeDataEntity failed: " + t);
                    }
                }
            });
            n++;

            // 4) PhoneWindowManager 等系统侧判断某应用是否被系统强制暗色。
            XposedBridge.hookAllMethods(cls, "isForceDarkBySystem", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled()) return;
                        if (Boolean.TRUE.equals(p.getResult())) return;
                        if (p.args == null || p.args.length < 1 || !(p.args[0] instanceof String)) return;
                        if (openApps(p.thisObject).contains((String) p.args[0])) p.setResult(Boolean.TRUE);
                    } catch (Throwable t) {
                        logLimited("isForceDarkBySystem failed: " + t);
                    }
                }
            });
            n++;

            // 5) 进程绑定时把合成的暗色数据塞进 dark_mode_list（仅对已开启的额外应用，
            //    未开启的应用保持原样，避免 sRusData 里多出无关包名影响导航栏判断）。
            XposedBridge.hookAllMethods(cls, "preBindApplication", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (!enabled()) return;
                        if (p.args == null || p.args.length < 2) return;
                        if (!(p.args[0] instanceof String) || !(p.args[1] instanceof Bundle)) return;
                        String pkg = (String) p.args[0];
                        Bundle bundle = (Bundle) p.args[1];
                        if (pkg.isEmpty() || SYSTEMUI.equals(pkg)) return;
                        if (!openApps(p.thisObject).contains(pkg)) return;
                        ArrayList<?> existing = bundle.getParcelableArrayList(KEY_DATA);
                        boolean keep = false;
                        if (existing != null) {
                            for (Object o : existing) {
                                if (o == null) continue;
                                Object name = field(o, "mPackageName");
                                if (pkg.equals(name) && !needsSynthetic(o)) { keep = true; break; }
                            }
                        }
                        if (keep) return;
                        ArrayList<Object> list = new ArrayList<>();
                        list.add(makeData(cl, pkg, nightState(), true));
                        putParcelableList(bundle, list);
                    } catch (Throwable t) {
                        logLimited("preBindApplication failed: " + t);
                    }
                }
            });
            n++;

            // 6) 设置进程不在 LSPosed 作用域时的兜底：OplusSettingsProvider 运行在 system_server，
            //    Settings 通过 content://OplusSettings/darkmode/sys_dark_mode_third_app_managed.xml
            //    读取白名单。开启开关后给设置进程返回「补全后的 XML」，未 hook 设置进程也能列出所有应用。
            try {
                Class<?> prov = XposedHelpers.findClass("com.android.server.oplus.OplusSettingsProvider", cl);
                XposedBridge.hookAllMethods(prov, "openFile", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        try {
                            if (!enabled()) return;
                            if (p.args == null || p.args.length < 2) return;
                            if (!(p.args[0] instanceof Uri) || !(p.args[1] instanceof String)) return;
                            Uri uri = (Uri) p.args[0];
                            String mode = (String) p.args[1];
                            if (mode == null || mode.indexOf('r') < 0 || mode.indexOf('w') >= 0) return;
                            String path = uri.getPath();
                            if (path == null || !path.endsWith(MANAGED_REL)) return;
                            Context ctx = null;
                            try {
                                if (p.thisObject instanceof ContentProvider) {
                                    ctx = ((ContentProvider) p.thisObject).getContext();
                                }
                            } catch (Throwable ignored) {}
                            if (ctx == null) return;
                            ParcelFileDescriptor fd = buildManagedXmlFd(ctx, uri, path);
                            if (fd != null) p.setResult(fd);
                        } catch (Throwable t) {
                            logLimited("openFile hook failed: " + t);
                        }
                    }
                });
                n++;
            } catch (Throwable t) {
                logLimited("provider hook skipped: " + t);
            }

            log("server hooks installed " + n + "/6");
        } catch (Throwable t) {
            log("server hooks skipped: " + t);
        }
    }

    /**
     * 读取 /data/oplus/os[/userId]/darkmode/sys_dark_mode_third_app_managed.xml，追加所有带桌面入口的
     * 应用（以及原 XML 中被 curType/oldType=1 隐藏的同名覆盖条目），写入 system_server 可读的临时文件，
     * 返回只读 ParcelFileDescriptor 交给设置进程解析。
     */
    private static ParcelFileDescriptor buildManagedXmlFd(Context ctx, Uri uri, String path) throws Exception {
        int userId = 0;
        try {
            String uidStr = uri.getQueryParameter("ParamsUserId");
            if (uidStr != null) userId = Integer.parseInt(uidStr.trim());
        } catch (Throwable ignored) {}
        String base = "/data/oplus/os" + (userId > 0 ? "/" + userId : "");
        File orig = new File(base + path);
        if (!orig.isFile()) return null;

        long now = android.os.SystemClock.elapsedRealtime();
        String key = userId + ":" + orig.lastModified() + ":" + orig.length();
        String xml = sManagedCache;
        if (xml == null || !key.equals(sManagedCacheKey) || now - sManagedCacheAt > 2000L) {
            String original = new String(Files.readAllBytes(orig.toPath()), "UTF-8");
            xml = augmentManagedXml(ctx, original);
            sManagedCache = xml;
            sManagedCacheKey = key;
            sManagedCacheAt = now;
        }

        File dir = new File("/data/system");
        File out = new File(dir, "fct_dark_managed_" + userId + ".xml");
        File tmp = new File(dir, "fct_dark_managed_" + userId + ".xml.tmp");
        synchronized (DarkModeWhitelistHook.class) {
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(xml.getBytes("UTF-8"));
                fos.flush();
            } finally {
                try { fos.close(); } catch (Throwable ignored) {}
            }
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) {
                FileOutputStream fos2 = new FileOutputStream(out);
                try { fos2.write(xml.getBytes("UTF-8")); } finally {
                    try { fos2.close(); } catch (Throwable ignored) {}
                }
                tmp.delete();
            }
            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY);
            int hits = sProviderHits + 1;
            sProviderHits = hits;
            if (hits == 1 || hits % 20 == 0) {
                log("provider serving augmented dark list #" + hits + " user=" + userId);
            }
            return pfd;
        }
    }

    /** 原清单 + 缺失/被隐藏的桌面应用条目；正常白名单条目（含推荐标记）原样保留。 */
    private static String augmentManagedXml(Context ctx, String original) {
        if (original == null) return "";
        Set<String> healthy = new HashSet<>();
        Matcher m = P_TAG.matcher(original);
        while (m.find()) {
            String tag = m.group();
            Matcher a = A_ATTR.matcher(tag);
            if (!a.find()) continue;
            String pkg = a.group(1);
            boolean hidden = false;
            Matcher c = A_CUR.matcher(tag);
            if (c.find() && "1".equals(c.group(1).trim())) hidden = true;
            Matcher o = A_OLD.matcher(tag);
            if (o.find() && "1".equals(o.group(1).trim())) hidden = true;
            if (!hidden) healthy.add(pkg);
        }
        StringBuilder add = new StringBuilder();
        int n = 0;
        for (String pkg : launchablePackages(ctx)) {
            if (pkg == null || pkg.isEmpty() || healthy.contains(pkg)) continue;
            add.append("\t<p attr=\"").append(pkg).append("\"/>\n");
            n++;
        }
        if (n == 0) return original;
        int idx = original.lastIndexOf("</filter-conf>");
        String inject = add.toString();
        if (idx >= 0) return original.substring(0, idx) + inject + original.substring(idx);
        return original + "\n" + inject;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void putParcelableList(Bundle bundle, ArrayList list) {
        bundle.putParcelableArrayList(KEY_DATA, list);
    }

    private static void markApplied() {
        int n = sApplied + 1;
        sApplied = n;
        if (n == 1) logLimited("synthetic dark data active");
    }

    /** 原数据缺失、不是 RUS 应用，或当前/旧版本被标记为 type=1（原生支持暗色而隐藏）时需要接管。 */
    private static boolean needsSynthetic(Object data) {
        if (data == null) return true;
        if (!boolOf(field(data, "isRusApp"))) return true;
        int cur = intOf(field(data, "mCurType"));
        int old = intOf(field(data, "mOldType"));
        return cur == 1 || old == 1;
    }

    private static Object makeData(ClassLoader cl, String pkg, boolean night, boolean open) throws Exception {
        Constructor<?> ctor = sDataCtor;
        if (ctor == null) {
            Class<?> c = sDataCls;
            if (c == null) {
                c = XposedHelpers.findClass(DATA_CLS, cl);
                sDataCls = c;
            }
            ctor = c.getDeclaredConstructor(String.class);
            sDataCtor = ctor;
        }
        Object d = ctor.newInstance(pkg);
        setField(d, "isRusApp", Boolean.TRUE);
        setField(d, "isNightMode", Boolean.valueOf(night));
        setField(d, "mAlreadyClickByUser", Boolean.TRUE);
        setField(d, "mOpenByUser", Boolean.valueOf(open));
        setField(d, "mIsRecommend", Integer.valueOf(0));
        setField(d, "mOldType", Integer.valueOf(0));
        setField(d, "mCurType", Integer.valueOf(0));
        setField(d, "mVersionCode", Long.valueOf(-1L));
        return d;
    }

    private static ContentResolver resolver() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object th = at.getMethod("currentActivityThread").invoke(null);
            if (th == null) th = at.getMethod("systemMain").invoke(null);
            Context ctx = (Context) at.getMethod("getSystemContext").invoke(th);
            return ctx != null ? ctx.getContentResolver() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean enabled() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sOnAt < 250L) return sOn;
        boolean v = false;
        try {
            ContentResolver cr = resolver();
            if (cr != null) v = Settings.Global.getInt(cr, K_ON, 0) != 0;
        } catch (Throwable ignored) {}
        sOn = v;
        sOnAt = now;
        return v;
    }

    private static boolean nightState() {
        try {
            ContentResolver cr = resolver();
            return cr != null && "1".equals(Settings.Global.getString(cr, KEY_DARK_STATE));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 已通过“三方应用暗色”开关开启的包名集合：合并 system_server 内存集合与 Settings.System。 */
    private static Set<String> openApps(Object svc) {
        Set<String> out = new HashSet<>();
        if (svc != null) {
            try {
                Object f = field(svc, "mOpenApp");
                if (f instanceof Collection) {
                    for (Object o : (Collection<?>) f) {
                        if (o instanceof String) out.add((String) o);
                    }
                }
            } catch (Throwable ignored) {}
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sOpenAt > 250L) {
            Set<String> parsed = new HashSet<>();
            try {
                ContentResolver cr = resolver();
                if (cr != null) {
                    String v = Settings.System.getString(cr, KEY_OPEN_APP);
                    if (v != null) {
                        for (String s : v.split(",")) {
                            s = s.trim();
                            if (!s.isEmpty()) parsed.add(s);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            sSysOpen = parsed;
            sOpenAt = now;
        }
        out.addAll(sSysOpen);
        return out;
    }

    /* ==================== 反射工具 ==================== */

    private static Object field(Object target, String name) {
        if (target == null) return null;
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static void setField(Object target, String name, Object value) {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                throw new IllegalStateException("set " + name + " failed: " + t);
            }
        }
        throw new IllegalStateException("field not found: " + name);
    }

    private static boolean boolOf(Object o) {
        return o instanceof Boolean && ((Boolean) o).booleanValue();
    }

    private static int intOf(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }
}
