package com.panl.hook.plugin.tuner;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.io.InputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 设置通过 Settings.Global 传递。
 * SystemUI 读 Settings.Global 不需要任何权限，也不受 Android 11 包可见性限制
 * （ContentProvider 那条路会被 "Unknown authority" 挡掉）。
 *
 * 写入约定（Issue #1：开关“点了又弹回去 / 没保存”）：
 *  1. 每一次写入都回读确认（int / float / 批量全部键）；回读不一致一律算失败，绝不静默吞掉。
 *  2. 直接写失败 / 无 WRITE_SECURE_SETTINGS 时走 root 兜底（settings put global），root 也回读。
 *  3. su 命令硬超时 {@link #SU_TIMEOUT_MS}，stdout/stderr 合并后由守护线程排空；超时 destroy→destroyForcibly。
 *     超时/无法启动后 20s 内不再走 root（退避），避免快速拖动时每次都在超时上卡满 3s。
 *  4. 写入统一在单条后台线程串行执行，保证同一键“最后提交的值最后落盘”；
 *     补权限用另一条独立线程，绝不占住写入线程，更不占 UI 线程。
 *  5. 异步 API 可带 {@link ResultCallback}（主线程回调）：带回调的写逐个执行、逐个回调；
 *     不带回调的单键写（滑杆拖动）同 key 合并，只保证最后值落盘。
 *  6. 批量写不是跨键事务：按给出的键顺序逐键写 + 回读，任一键没写成即停（不再动后面的键），
 *     调用方把“开关”键放最后，失败回滚开关时不会与系统里的实际状态相反。su 超时/非 0 退出后
 *     也会再回读一次，值其实已经落盘就返回 OK。
 */
public final class Prefs {

    public static final int OK = 0;
    /** 没有 WRITE_SECURE_SETTINGS，且 root 兜底也没写成 */
    public static final int NO_PERMISSION = 1;
    /** 有权限 / root 已执行，但系统拒绝或回读不一致 */
    public static final int FAILED = 2;
    /** root 兜底命令超过 {@link #SU_TIMEOUT_MS} 仍未结束：已强杀并放弃本次写入 */
    public static final int TIMEOUT = 3;

    /** 异步写入结果回调。所有回调都在主线程触发（调用方不用再切线程）。 */
    public interface ResultCallback {
        void onResult(int result);
    }

    /** 后台补权限尝试结束后的回调（主线程）。 */
    public interface PermissionCallback {
        void onResult(boolean granted);
    }

    /** 单次 su 命令的硬超时：到点 destroy → destroyForcibly，绝不无限等。 */
    public static final long SU_TIMEOUT_MS = 3000L;
    /** su 超时 / 无法启动后的退避时长：这段时间内不再走 root 兜底。 */
    private static final long ROOT_BACKOFF_MS = 20_000L;
    /** pm grant 之后等待权限位生效的上限。 */
    private static final long GRANT_SETTLE_MS = 1600L;
    /** root 写完后的回读重试（Settings 落盘偶尔有极短延迟）。 */
    private static final int VERIFY_RETRIES = 5;
    private static final long VERIFY_GAP_MS = 80L;

    private static final String PERM = android.Manifest.permission.WRITE_SECURE_SETTINGS;

    /** execSuLocked 的内部返回值：无法启动/被中断。 */
    private static final int SU_ERROR = -1;
    /** execSuLocked 的内部返回值：超时已被强杀。 */
    private static final int SU_TIMEOUT = -2;

    /** root 兜底内部结果：成功。 */
    private static final int R_OK = 0;
    /** root 执行了但回读不一致。 */
    private static final int R_FAILED = 1;
    /** root 超时（已强杀）。 */
    private static final int R_TIMEOUT = 2;
    /** root 不可用：退避中 / su 起不来 / 非 0 退出。 */
    private static final int R_UNAVAILABLE = 3;

    private Prefs() {
    }

    // ==================== 读取 ====================

    public static int getInt(Context c, String key, int def) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static boolean getBool(Context c, String key, boolean def) {
        return getInt(c, key, def ? 1 : 0) != 0;
    }

    public static long getGlobalLong(Context c, String key, long def) {
        try {
            return Settings.Global.getLong(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static float getGlobalFloat(Context c, String key, float def) {
        try {
            return Settings.Global.getFloat(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    public static int getSecure(Context c, String key, int def) {
        try {
            return Settings.Secure.getInt(c.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 给 Toast 用的失败提示文案资源 id；OK 返回 0。 */
    public static int messageRes(int result) {
        if (result == OK) {
            return 0;
        }
        if (result == NO_PERMISSION) {
            return R.string.save_no_perm;
        }
        // FAILED / TIMEOUT 以及未知结果：统一提示“保存失败”
        return R.string.save_failed;
    }

    // ==================== 线程池 ====================

    /** 所有 Settings 写入串行执行，保证同一键的提交顺序 = 落盘顺序。 */
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fct-prefs-writer");
        t.setDaemon(true);
        return t;
    });

    /** 补权限单独一条线程：即使 su 授权卡住，也不会堵住用户写入，更不堵 UI。 */
    private static final ExecutorService GRANT = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fct-prefs-grant");
        t.setDaemon(true);
        return t;
    });

    private static final ReentrantLock SU_LOCK = new ReentrantLock();
    private static final AtomicLong ROOT_BLOCKED_UNTIL = new AtomicLong(0L);

    /** 每进程只自动补一次权限（和旧 grantOnce 语义一致）。 */
    private static volatile boolean sGrantTried = false;

    /** 补权限线程是否正在执行一次授权尝试（含锁外 settle 轮询）；写入线程据此等待权限位生效。 */
    private static final AtomicBoolean GRANT_IN_FLIGHT = new AtomicBoolean(false);

    private static Context appOf(Context c) {
        if (c == null) {
            return null;
        }
        Context app = c.getApplicationContext();
        return app != null ? app : c;
    }

    // ==================== 权限 ====================

    public static boolean hasPermission(Context c) {
        try {
            return c.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean rootInBackoff() {
        long until = ROOT_BLOCKED_UNTIL.get();
        return until != 0L && System.nanoTime() < until;
    }

    private static void blockRoot() {
        ROOT_BLOCKED_UNTIL.set(System.nanoTime() + ROOT_BACKOFF_MS * 1_000_000L);
    }

    /** 拿 su 串行锁，最多等 waitMs；拿不到就放弃（不排队无限等）。 */
    private static boolean lockSu(long waitMs) {
        try {
            return SU_LOCK.tryLock(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * 用 root 补一次 WRITE_SECURE_SETTINGS（同步、有界）。只允许后台线程调用。
     * 注意：pm grant 按 UID 记录，卸载重装后必然丢失，所以每次启动都可重试。
     *
     * @return 权限是否已生效；无 root / 被拒绝 / 超时返回 false（不会无限等）。
     */
    public static boolean grantViaRoot(Context c) {
        if (hasPermission(c)) {
            return true;
        }
        if (rootInBackoff()) {
            return false;
        }
        if (!lockSu(SU_TIMEOUT_MS)) {
            // 别的 su 正在进行（可能是用户刚点的 root 写入）：不重复弹授权，等权限位短时间
            return awaitPermission(c, GRANT_SETTLE_MS);
        }
        int rc = SU_ERROR;
        try {
            if (hasPermission(c)) {
                return true;
            }
            if (rootInBackoff()) {
                return false;
            }
            String pkg = c.getPackageName();
            String cmd = "pm grant " + pkg + " " + PERM
                    + " 2>/dev/null || /system/bin/pm grant " + pkg + " " + PERM;
            rc = execSuLocked(cmd, SU_TIMEOUT_MS);
            if (rc == SU_TIMEOUT || rc == SU_ERROR) {
                blockRoot();
                return false;
            }
        } finally {
            SU_LOCK.unlock();
        }
        // 权限变更不是同步生效的：settle 轮询放在锁外，避免占着 SU_LOCK 让用户的写入等锁超时误报 TIMEOUT。
        if (rc != 0) {
            return hasPermission(c);
        }
        return awaitPermission(c, GRANT_SETTLE_MS);
    }

    /** 在 waitMs 内等待 WRITE_SECURE_SETTINGS 生效（后台线程用）。 */
    private static boolean awaitPermission(Context c, long waitMs) {
        long deadline = System.nanoTime() + waitMs * 1_000_000L;
        while (true) {
            if (hasPermission(c)) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            sleep(80L);
        }
    }

    /** 后台补一次权限（启动时调用），别阻塞界面。 */
    public static void ensurePermissionAsync(final Context ctx) {
        ensurePermissionAsync(ctx, null);
    }

    /**
     * 后台补一次权限（每进程只自动试一次，带超时）；完成（无论成败）后在主线程回调。
     * 调用方可在回调里再启动 FirstRun 等后续步骤，避免启动时两条线程同时弹 su 授权。
     */
    public static void ensurePermissionAsync(final Context ctx, final PermissionCallback cb) {
        final Context app = appOf(ctx);
        if (app == null) {
            deliverPermission(cb, false);
            return;
        }
        GRANT.execute(() -> {
            boolean granted = hasPermission(app);
            if (!granted && !sGrantTried) {
                sGrantTried = true;
                GRANT_IN_FLIGHT.set(true);
                try {
                    granted = grantViaRoot(app);
                } catch (Throwable t) {
                    granted = false;
                } finally {
                    GRANT_IN_FLIGHT.set(false);
                }
            }
            deliverPermission(cb, granted || hasPermission(app));
        });
    }

    // ==================== 同步写入核心（只允许后台线程调用） ====================

    /**
     * 直接逐键写 int 并回读确认（不碰 su）。按调用方给的顺序写：某一键没落盘就停手，
     * 不再写后面的键——批写里把“开关”键放最后，失败时开关保持原状态，UI 回滚才不会和实际相反。
     */
    private static boolean directInts(Context c, String[] keys, int[] vals) {
        try {
            ContentResolver cr = c.getContentResolver();
            for (int i = 0; i < keys.length; i++) {
                Settings.Global.putInt(cr, keys[i], vals[i]);
                if (getInt(c, keys[i], Integer.MIN_VALUE) != vals[i]) {
                    return false;
                }
            }
            try {
                Settings.Global.putInt(cr, Const.K_VER, getInt(c, Const.K_VER, 0) + 1);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean directFloat(Context c, String key, float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return false;
        }
        try {
            ContentResolver cr = c.getContentResolver();
            Settings.Global.putFloat(cr, key, v);
            boolean ok = floatMatches(c, key, v);
            if (ok) {
                try {
                    Settings.Global.putInt(cr, Const.K_VER, getInt(c, Const.K_VER, 0) + 1);
                } catch (Throwable ignored) {
                }
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean intsMatch(Context c, String[] keys, int[] vals) {
        for (int i = 0; i < keys.length; i++) {
            if (getInt(c, keys[i], Integer.MIN_VALUE) != vals[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean floatMatches(Context c, String key, float v) {
        try {
            return Float.compare(
                    Settings.Global.getFloat(c.getContentResolver(), key, Float.NaN), v) == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 补权限线程刚执行完 pm grant、权限位还没生效时，等它生效并直接写（最多 waitMs）。
     * 用于写入线程和补权限线程抢 SU_LOCK 的竞态，避免把“马上就好”误报成 TIMEOUT。
     */
    private static boolean waitDirectInts(Context c, String[] keys, int[] vals, long waitMs) {
        long deadline = System.nanoTime() + waitMs * 1_000_000L;
        while (true) {
            if (hasPermission(c) && directInts(c, keys, vals)) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            sleep(80L);
        }
    }

    private static boolean waitDirectFloat(Context c, String key, float v, long waitMs) {
        long deadline = System.nanoTime() + waitMs * 1_000_000L;
        while (true) {
            if (hasPermission(c) && directFloat(c, key, v)) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            sleep(80L);
        }
    }

    /** root 兜底写一批 int（回读重试）；返回 R_*。调用前已确认直接写失败。 */
    private static int rootInts(Context c, String[] keys, int[] vals) {
        if (rootInBackoff()) {
            return R_UNAVAILABLE;
        }
        if (!lockSu(SU_TIMEOUT_MS)) {
            // 锁在补权限线程手里（它可能刚好授权完成）：先重读权限试直接写，不急着报 TIMEOUT。
            if (directInts(c, keys, vals)) {
                return R_OK;
            }
            if (GRANT_IN_FLIGHT.get()
                    && waitDirectInts(c, keys, vals, GRANT_SETTLE_MS)) {
                return R_OK;
            }
            if (hasPermission(c) && directInts(c, keys, vals)) {
                return R_OK;
            }
            return rootInBackoff() ? R_UNAVAILABLE : R_TIMEOUT;
        }
        try {
            // 等锁期间补权限可能已完成（或刚完成正在生效）：先重读权限试直接写，省一次 su。
            if (directInts(c, keys, vals)) {
                return R_OK;
            }
            if (GRANT_IN_FLIGHT.get()
                    && waitDirectInts(c, keys, vals, GRANT_SETTLE_MS)) {
                return R_OK;
            }
            if (hasPermission(c) && directInts(c, keys, vals)) {
                return R_OK;
            }
            if (rootInBackoff()) {
                return R_UNAVAILABLE;
            }
            int ver = getInt(c, Const.K_VER, 0) + 1;
            StringBuilder cmd = new StringBuilder();
            for (int i = 0; i < keys.length; i++) {
                if (i > 0) {
                    cmd.append(" && ");
                }
                cmd.append("settings put global ").append(keys[i]).append(' ').append(vals[i]);
            }
            // 用 && 串联：前面任一键写失败就停，不再动后面的键（开关键由调用方放在最后）。
            cmd.append(" && settings put global ").append(Const.K_VER).append(' ').append(ver);
            int rc = execSuLocked(cmd.toString(), SU_TIMEOUT_MS);
            if (rc == SU_TIMEOUT) {
                blockRoot();
            } else if (rc == SU_ERROR) {
                blockRoot();
            }
            // 不管 su 返回什么，都回读确认实际落盘状态：超时/被强杀时命令可能已经执行完。
            boolean landed = false;
            for (int i = 0; i < VERIFY_RETRIES; i++) {
                if (intsMatch(c, keys, vals)) {
                    landed = true;
                    break;
                }
                sleep(VERIFY_GAP_MS);
            }
            if (landed) {
                return R_OK;
            }
            if (rc == SU_TIMEOUT) {
                return R_TIMEOUT;
            }
            if (rc == SU_ERROR) {
                return R_UNAVAILABLE;
            }
            return rc == 0 ? R_FAILED : R_UNAVAILABLE;
        } finally {
            SU_LOCK.unlock();
        }
    }

    /** root 兜底写一个 float；返回 R_*。 */
    private static int rootFloat(Context c, String key, float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return R_FAILED;
        }
        if (rootInBackoff()) {
            return R_UNAVAILABLE;
        }
        if (!lockSu(SU_TIMEOUT_MS)) {
            if (directFloat(c, key, v)) {
                return R_OK;
            }
            if (GRANT_IN_FLIGHT.get()
                    && waitDirectFloat(c, key, v, GRANT_SETTLE_MS)) {
                return R_OK;
            }
            if (hasPermission(c) && directFloat(c, key, v)) {
                return R_OK;
            }
            return rootInBackoff() ? R_UNAVAILABLE : R_TIMEOUT;
        }
        try {
            if (directFloat(c, key, v)) {
                return R_OK;
            }
            if (GRANT_IN_FLIGHT.get()
                    && waitDirectFloat(c, key, v, GRANT_SETTLE_MS)) {
                return R_OK;
            }
            if (hasPermission(c) && directFloat(c, key, v)) {
                return R_OK;
            }
            if (rootInBackoff()) {
                return R_UNAVAILABLE;
            }
            int ver = getInt(c, Const.K_VER, 0) + 1;
            String cmd = "settings put global " + key + " " + Float.toString(v)
                    + " && settings put global " + Const.K_VER + " " + ver;
            int rc = execSuLocked(cmd, SU_TIMEOUT_MS);
            if (rc == SU_TIMEOUT) {
                blockRoot();
            } else if (rc == SU_ERROR) {
                blockRoot();
            }
            boolean landed = false;
            for (int i = 0; i < VERIFY_RETRIES; i++) {
                if (floatMatches(c, key, v)) {
                    landed = true;
                    break;
                }
                sleep(VERIFY_GAP_MS);
            }
            if (landed) {
                return R_OK;
            }
            if (rc == SU_TIMEOUT) {
                return R_TIMEOUT;
            }
            if (rc == SU_ERROR) {
                return R_UNAVAILABLE;
            }
            return rc == 0 ? R_FAILED : R_UNAVAILABLE;
        } finally {
            SU_LOCK.unlock();
        }
    }

    /** 同步写一批 int 并回读；返回 OK / NO_PERMISSION / FAILED / TIMEOUT。 */
    private static int writeInts(Context c, String[] keys, int[] vals) {
        if (directInts(c, keys, vals)) {
            return OK;
        }
        int r = rootInts(c, keys, vals);
        if (r == R_OK) {
            return OK;
        }
        if (r == R_TIMEOUT) {
            return TIMEOUT;
        }
        if (r == R_FAILED) {
            return FAILED;
        }
        return hasPermission(c) ? FAILED : NO_PERMISSION;
    }

    /** 同步写一个 float 并回读；返回 OK / NO_PERMISSION / FAILED / TIMEOUT。 */
    private static int writeFloat(Context c, String key, float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            return FAILED;
        }
        if (directFloat(c, key, v)) {
            return OK;
        }
        int r = rootFloat(c, key, v);
        if (r == R_OK) {
            return OK;
        }
        if (r == R_TIMEOUT) {
            return TIMEOUT;
        }
        if (r == R_FAILED) {
            return FAILED;
        }
        return hasPermission(c) ? FAILED : NO_PERMISSION;
    }

    /**
     * 透明样式一整套设置（主开关 + 3 个滑杆）同步写入并全部回读。
     * 返回 OK / NO_PERMISSION / FAILED / TIMEOUT。只允许后台线程调用！
     */
    public static int write(Context c, int opacity, int blur, int color, int cardBg, boolean enabled) {
        // 顺序有讲究：开关键放最后。前面的值任一项没写成时不会写到 K_ENABLED，
        // 这样 UI 失败回滚后与系统里的实际开关状态一致。
        return writeInts(c,
                new String[]{Const.K_OPACITY, Const.K_BLUR, Const.K_COLOR, Const.K_CARD_BG, Const.K_ENABLED},
                new int[]{opacity, blur, color, cardBg, enabled ? 1 : 0});
    }

    /** 只做直接写入、不碰 su —— 给 onPause 的同步 flush 用，毫秒级。 */
    public static boolean writeQuiet(Context c, int opacity, int blur, int color, int cardBg, boolean enabled) {
        return directInts(c,
                new String[]{Const.K_OPACITY, Const.K_BLUR, Const.K_COLOR, Const.K_CARD_BG, Const.K_ENABLED},
                new int[]{opacity, blur, color, cardBg, enabled ? 1 : 0});
    }

    /**
     * 同步写一个 Global int 并回读；没权限时用 root 兜底（有超时）。
     * 只允许后台线程调用！UI 线程请用 {@link #putGlobalAsync(Context, String, int, ResultCallback)}。
     */
    public static boolean putGlobal(Context c, String key, int v) {
        return writeInts(c, new String[]{key}, new int[]{v}) == OK;
    }

    /** 同步写一个 Global float 并回读；失败走 root 兜底（有超时）。只允许后台线程调用！ */
    public static boolean putGlobalFloat(Context c, String key, float v) {
        return writeFloat(c, key, v) == OK;
    }

    public static boolean putGlobalLong(Context c, String key, long v) {
        try {
            Settings.Global.putLong(c.getContentResolver(), key, v);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 导航方式（navigation_mode）这类 Secure 键。 */
    public static boolean putSecure(Context c, String key, int v) {
        try {
            Settings.Secure.putInt(c.getContentResolver(), key, v);
            return getSecure(c, key, Integer.MIN_VALUE) == v;
        } catch (Throwable t) {
            return false;
        }
    }

    // ==================== 异步写入 ====================

    private static void runResult(ResultCallback cb, int result) {
        try {
            cb.onResult(result);
        } catch (Throwable ignored) {
        }
    }

    /** 回调统一切到主线程（已经在主线程就直接调）。 */
    private static void deliver(final ResultCallback cb, final int result) {
        if (cb == null) {
            return;
        }
        Looper main = Looper.getMainLooper();
        if (main == null || Looper.myLooper() == main) {
            runResult(cb, result);
            return;
        }
        new Handler(main).post(() -> runResult(cb, result));
    }

    private static void deliverPermission(final PermissionCallback cb, final boolean granted) {
        if (cb == null) {
            return;
        }
        Looper main = Looper.getMainLooper();
        if (main == null || Looper.myLooper() == main) {
            try {
                cb.onResult(granted);
            } catch (Throwable ignored) {
            }
            return;
        }
        new Handler(main).post(() -> {
            try {
                cb.onResult(granted);
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * 主开关 + 三个滑杆的写入（旧签名，无回调）。不占 UI 线程。
     * 每次调用都单独落盘并全部回读，结果可通过带回调重载获得。
     */
    public static void writeAsync(final Context ctx, final int opacity, final int blur,
                                  final int color, final int cardBg, final boolean enabled) {
        writeAsync(ctx, opacity, blur, color, cardBg, enabled, null);
    }

    /**
     * 主开关 + 三个滑杆的写入，带回调（主线程）。
     * 每次调用都逐个执行、不合并；只有全部 5 个键回读一致才回调 OK。
     */
    public static void writeAsync(final Context ctx, final int opacity, final int blur,
                                  final int color, final int cardBg, final boolean enabled,
                                  final ResultCallback cb) {
        final Context app = appOf(ctx);
        if (app == null) {
            deliver(cb, FAILED);
            return;
        }
        WRITER.execute(() -> {
            int r = write(app, opacity, blur, color, cardBg, enabled);
            deliver(cb, r);
        });
    }

    // ==================== 串行任务（读-判-写原子化） ====================

    /** 在 Prefs 写入线程里执行的“读-判-写”任务；返回结果码，由 runSerializedAsync 在主线程回调。 */
    public interface SerializedWrite {
        int run(Context app);
    }

    /**
     * 把一段“读现有值 → 判断 → 写入”的任务排进与所有设置写入相同的串行队列，
     * 任务返回的结果码在主线程回调。任务执行时不会插进别的已排队写入（例如用户刚点的开关）。
     *
     * 注意：任务体里只能调用 {@link #writeIntNow} / {@link #writeIntsNow} 这类“已在队列内”的同步写，
     * 严禁再调用任何 *Async 方法，否则会排到自己后面造成顺序错误。
     */
    public static void runSerializedAsync(final Context ctx, final SerializedWrite task,
                                          final ResultCallback cb) {
        final Context app = appOf(ctx);
        if (app == null || task == null) {
            deliver(cb, FAILED);
            return;
        }
        WRITER.execute(() -> {
            int r;
            try {
                r = task.run(app);
            } catch (Throwable t) {
                r = FAILED;
            }
            deliver(cb, r);
        });
    }

    /**
     * 仅供 {@link #runSerializedAsync} 的任务体内部调用：同步写一个 int 并回读（不再入队）。
     * 从其它线程直接调用会绕过 WRITER 的串行保证，且可能阻塞调用线程最多约 3s——不要这么用。
     */
    public static int writeIntNow(Context c, String key, int v) {
        return writeInts(c, new String[]{key}, new int[]{v});
    }

    /**
     * 仅供 {@link #runSerializedAsync} 的任务体内部调用：同步批量写 int 并逐个回读（不再入队）。
     * 从其它线程直接调用会绕过 WRITER 的串行保证——不要这么用。
     */
    public static int writeIntsNow(Context c, String[] keys, int[] values) {
        if (keys == null || values == null || keys.length == 0 || keys.length != values.length) {
            return FAILED;
        }
        return writeInts(c, keys.clone(), values.clone());
    }

    /** 单键异步写入的“最新值”槽：同一 key 的多次无回调写入合并成最后值。 */
    private static final class KeyJob {
        boolean isFloat;
        int intValue;
        float floatValue;
        long gen;
        long doneGen;
        boolean scheduled;
    }

    private static final ConcurrentHashMap<String, KeyJob> PENDING_KEYS = new ConcurrentHashMap<>();

    /**
     * 不带回调的单键写入：同一 key 若上一次还没写就合并，只落最后提交的值。
     * 用于滑杆拖动这种高频写入；每次落盘仍然带回读校验与 root 兜底。
     */
    private static void enqueueKey(final Context ctx, final String key, final boolean isFloat,
                                   final int iv, final float fv) {
        final Context app = appOf(ctx);
        if (app == null || key == null) {
            return;
        }
        KeyJob job = PENDING_KEYS.computeIfAbsent(key, k -> new KeyJob());
        boolean submit = false;
        synchronized (job) {
            job.isFloat = isFloat;
            if (isFloat) {
                job.floatValue = fv;
            } else {
                job.intValue = iv;
            }
            job.gen++;
            if (!job.scheduled) {
                job.scheduled = true;
                submit = true;
            }
        }
        if (submit) {
            WRITER.execute(() -> runKeyJob(app, key, job));
        }
    }

    private static void runKeyJob(Context app, String key, KeyJob job) {
        long gen;
        boolean isFloat;
        int iv;
        float fv;
        synchronized (job) {
            gen = job.gen;
            isFloat = job.isFloat;
            iv = job.intValue;
            fv = job.floatValue;
        }
        if (isFloat) {
            writeFloat(app, key, fv);
        } else {
            writeInts(app, new String[]{key}, new int[]{iv});
        }
        // 写的过程中如果又来了更新的值：重新排到队尾再写一轮（保证提交顺序）。
        boolean more;
        synchronized (job) {
            job.doneGen = gen;
            more = job.gen != job.doneGen;
            if (!more) {
                job.scheduled = false;
            }
        }
        if (more) {
            WRITER.execute(() -> runKeyJob(app, key, job));
        }
    }

    /** 异步写一个 Global int 并回读（无回调，可与同 key 的未开始写合并）。 */
    public static void putGlobalAsync(final Context ctx, final String key, final int v) {
        putGlobalAsync(ctx, key, v, null);
    }

    /**
     * 异步写一个 Global int 并回读，结果在主线程回调。
     * 带回调时每次调用都单独按提交顺序执行（不与其它写入合并）。
     */
    public static void putGlobalAsync(final Context ctx, final String key, final int v,
                                      final ResultCallback cb) {
        if (cb == null) {
            enqueueKey(ctx, key, false, v, 0f);
            return;
        }
        final Context app = appOf(ctx);
        if (app == null || key == null) {
            deliver(cb, FAILED);
            return;
        }
        WRITER.execute(() -> deliver(cb, writeInts(app, new String[]{key}, new int[]{v})));
    }

    /** 异步写一个 Global float 并回读（无回调，滑杆用：同 key 合并到最新值）。 */
    public static void putGlobalFloatAsync(final Context ctx, final String key, final float v) {
        putGlobalFloatAsync(ctx, key, v, null);
    }

    /**
     * 异步写一个 Global float 并回读（回读不一致算失败，失败走 root 兜底），结果在主线程回调。
     * 带回调时每次调用都单独按提交顺序执行。
     */
    public static void putGlobalFloatAsync(final Context ctx, final String key, final float v,
                                          final ResultCallback cb) {
        if (cb == null) {
            enqueueKey(ctx, key, true, 0, v);
            return;
        }
        final Context app = appOf(ctx);
        if (app == null || key == null) {
            deliver(cb, FAILED);
            return;
        }
        WRITER.execute(() -> deliver(cb, writeFloat(app, key, v)));
    }

    /**
     * 后台批量写多个 Global int 并逐个回读；全部一致才 OK。结果在主线程回调。
     * 用于 FirstRun 默认值、振感总开关连带滑杆值这类“一起成立”的写入。
     */
    public static void putGlobalIntsAsync(final Context ctx, final String[] keys, final int[] values,
                                          final ResultCallback cb) {
        final Context app = appOf(ctx);
        if (app == null || keys == null || values == null || keys.length == 0
                || keys.length != values.length) {
            deliver(cb, FAILED);
            return;
        }
        final String[] k = keys.clone();
        final int[] v = values.clone();
        WRITER.execute(() -> deliver(cb, writeInts(app, k, v)));
    }

    // ==================== su 执行 ====================

    /**
     * 执行一条 su 命令（调用前必须持有 SU_LOCK）。
     * stdout/stderr 合并后由守护线程持续排空，避免管道写满把子进程卡死；
     * 超时则 destroy → destroyForcibly，返回 SU_TIMEOUT。绝不无限 waitFor。
     */
    private static int execSuLocked(String cmd, long timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process proc = p;
            Thread drain = new Thread(() -> {
                try (InputStream in = proc.getInputStream()) {
                    byte[] buf = new byte[2048];
                    while (in.read(buf) >= 0) {
                        // 丢弃输出，只负责排空管道
                    }
                } catch (Throwable ignored) {
                }
            }, "fct-su-drain");
            drain.setDaemon(true);
            drain.start();
            try {
                p.getOutputStream().close(); // 不需要 stdin，关掉避免 su 等待输入
            } catch (Throwable ignored) {
            }
            boolean finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroy();
                try {
                    if (!p.waitFor(300L, TimeUnit.MILLISECONDS)) {
                        p.destroyForcibly();
                        p.waitFor(300L, TimeUnit.MILLISECONDS);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    p.destroyForcibly();
                }
                try {
                    drain.join(300L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return SU_TIMEOUT;
            }
            try {
                drain.join(300L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return p.exitValue();
        } catch (Throwable t) {
            if (t instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (p != null) {
                try {
                    p.destroyForcibly();
                } catch (Throwable ignored) {
                }
            }
            return SU_ERROR;
        }
    }

    /**
     * 需要 root 的 shell 命令（导航模式切 overlay 等）。同步、有超时（3s 强杀），只允许后台线程调用。
     *
     * @return 退出码；-1 = 无法启动/被中断；-2 = 超时已强杀。
     */
    public static int su(String cmd) {
        if (!lockSu(SU_TIMEOUT_MS)) {
            return SU_ERROR;
        }
        try {
            return execSuLocked(cmd, SU_TIMEOUT_MS);
        } finally {
            SU_LOCK.unlock();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
        }
    }
}
