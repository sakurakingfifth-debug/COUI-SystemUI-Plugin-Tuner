package com.panl.hook.plugin.tuner

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 作用域状态判定。
 *
 * 只有两类可核实的证据：
 *  1. 心跳：SystemUI 的 fct_hb_sui 由 BackStyleHook 写入；system_server 的 fct_hb_sys
 *     由 MainHook 在 android/system 分支写入。心跳只在进程装载 hook 时写一次，不是周期性的，
 *     因此用「是否写于本 boot」而不是「最近 15 分钟」判断。心跳写于本 boot → READY。
 *  2. 有 root 时在 LSPosed 配置库里 grep 包名：只能说明包名在库里"出现过"，不区分是否勾选、
 *     也不证明当前进程真的加载了模块；所以它**不能**把状态升级成 READY。明确 grep 不到时
 *     记为 NOT_SCOPED，其余（包括 grep 到了）都是 UNKNOWN。
 *
 * 没有 root / su 被拒 / 没有心跳时是 UNKNOWN：这不是"未生效"的结论，**仍然允许用户配置**。
 * 旧版 systemUi/systemServer/pkg 三个恒 true 的布尔 gate 已删除；UI 不再用布尔值禁用开关，
 * 只用 [stateFor] 显示诚实的 ScopeBanner 提示。
 */
object ScopeGate {

    const val HB_SUI = "fct_hb_sui"
    const val HB_SYS = "fct_hb_sys"

    private const val FRESH_MS = 15 * 60 * 1000L
    private const val CACHE_MS = 60 * 1000L

    /**
     * 状态含义：
     *  READY         已验证：本 boot 内对应进程装载过模块并写过心跳。
     *  UNKNOWN       无法验证（无 root、su 被拒、无心跳、或只有"库里出现过"的弱证据）。
     *                可配置，仅提示用户确认作用域/重启对应应用。
     *  NOT_SCOPED    有 root 且明确查到 LSPosed 库里没有该包名（弱证据；UI 也不应据此禁用开关）。
     *  NOT_ENABLED / NOT_OPTIMIZED / NEED_REBOOT
     *                保留旧值；其中 NEED_REBOOT 表示 SystemUI 已勾选但本 boot 没收到它的心跳。
     */
    enum class State { READY, UNKNOWN, NOT_ENABLED, NOT_SCOPED, NOT_OPTIMIZED, NEED_REBOOT }

    /** 心跳是否是最近 15 分钟内的（仅作实时性参考；心跳只在装载时写一次）。 */
    fun fresh(ctx: Context, key: String): Boolean {
        val at = Prefs.getGlobalLong(ctx, key, 0L)
        if (at <= 0L) return false
        val now = System.currentTimeMillis()
        // 心跳存的是秒
        return now - at * 1000L in 0..FRESH_MS
    }

    /**
     * 本 boot 内该心跳是否被写过。
     *
     * 心跳是一次性的（进程装载 hook 时写），不能用 15 分钟窗口判断失效：SystemUI 开机后
     * 一直运行，15 分钟后心跳仍是这个 boot 里加载过模块的证据。用
     * 「开机墙上时间 = 当前时间 - elapsedRealtime」换算，留 5 秒误差；未来时间戳不认。
     */
    fun aliveThisBoot(ctx: Context, key: String): Boolean {
        val at = Prefs.getGlobalLong(ctx, key, 0L)
        if (at <= 0L) return false
        val nowMs = System.currentTimeMillis()
        val hbMs = at * 1000L
        if (hbMs > nowMs + 60_000L) return false
        val bootWallMs = nowMs - SystemClock.elapsedRealtime()
        return hbMs >= bootWallMs - 5_000L
    }

    /**
     * root 在 LSPosed 配置库里找包名（只判"出现过"，不区分勾选状态）。
     * null = 判断不了（没 root / su 被拒），不要据此报"未勾选"。
     * 结果只缓存 60 秒，避免用户改完作用域后提示长期停留在错误状态。
     *
     * 注意：本函数会同步等待子进程，最坏约 1 秒；调用方（如 ScopeBanner）必须放到后台线程，
     * 不能在 Compose/主线程直接调用。
     */
    fun pkgScoped(ctx: Context, pkg: String): Boolean? {
        val now = System.currentTimeMillis()
        synchronized(cache) {
            val c = cache[pkg]
            if (c != null && now - c.second < CACHE_MS) return c.first
        }
        val ok = queryPkgScoped(pkg)
        if (ok != null) {
            synchronized(cache) { cache[pkg] = Pair(ok, System.currentTimeMillis()) }
        }
        return ok
    }

    /**
     * 执行 `su -c "grep -a -c '$pkg' <固定库路径>"`，最多等 800ms。
     * - ProcessBuilder + redirectErrorStream(true)，输出在独立守护线程里排空，避免管道写满卡住子进程；
     * - 超时 destroyForcibly()、关流、回收并返回 null；任何失败/超时都不缓存（下次可重试）；
     * - pkg 只来自 stateFor 的固定映射，不拼接用户输入。
     */
    private fun queryPkgScoped(pkg: String): Boolean? {
        var proc: Process? = null
        var reader: Thread? = null
        try {
            val p = ProcessBuilder(
                "su", "-c", "grep -a -c '$pkg' /data/adb/lspd/config/modules_config.db"
            ).redirectErrorStream(true).start()
            proc = p
            val out = AtomicReference("")
            val t = Thread {
                try {
                    p.inputStream.bufferedReader().use { br ->
                        out.set(br.readText().trim())
                    }
                } catch (ignored: Throwable) {
                }
            }
            t.name = "fct-scope-grep"
            t.isDaemon = true
            t.start()
            reader = t
            if (!p.waitFor(800L, TimeUnit.MILLISECONDS)) {
                return null   // finally 里 destroyForcibly + 关流 + 回收
            }
            try {
                t.join(200L)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
            // 读线程未在预算内把完整输出读完：不能把空串当 count=0，返回 null 且不缓存。
            if (t.isAlive) return null
            val count = out.get().toIntOrNull() ?: return null
            // grep -c：有匹配 exit 0（输出 >0）；无匹配 exit 1（输出恰好 0）。
            // 其它退出码（如 2=文件/权限错误）、与输出不一致、解析失败都当“不知道”。
            return when (p.exitValue()) {
                0 -> if (count > 0) true else null
                1 -> if (count == 0) false else null
                else -> null
            }
        } catch (ignored: Throwable) {
            return null
        } finally {
            try {
                proc?.destroyForcibly()
            } catch (ignored: Throwable) {
            }
            try {
                proc?.inputStream?.close()
            } catch (ignored: Throwable) {
            }
            try {
                proc?.errorStream?.close()
            } catch (ignored: Throwable) {
            }
            try {
                proc?.outputStream?.close()
            } catch (ignored: Throwable) {
            }
            try {
                proc?.waitFor(200L, TimeUnit.MILLISECONDS)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (ignored: Throwable) {
            }
            try {
                reader?.join(200L)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    /**
     * 某个页面当前真实可确认的状态。UI 应只用它决定显示哪条提示，不要用它禁用开关：
     * 只有 READY 已验证；UNKNOWN 也可配置；相机/相册没有心跳，最多只能到 UNKNOWN。
     */
    fun stateFor(ctx: Context, page: String): State {
        return when (page) {
            "camera" -> {
                // 相机进程写不了 Settings.Global，没有心跳；root 的 grep 只是弱证据。
                if (pkgScoped(ctx, "com.oplus.camera") == false) State.NOT_SCOPED else State.UNKNOWN
            }
            "gallery" -> {
                if (pkgScoped(ctx, "com.coloros.gallery3d") == false) State.NOT_SCOPED else State.UNKNOWN
            }
            "desktop" -> {
                // 没有 system_server 心跳就不可能 READY：直接 UNKNOWN，不再无谓起 su。
                if (!aliveThisBoot(ctx, HB_SYS)) {
                    State.UNKNOWN
                } else {
                    // 心跳活时桌面 READY 还需要 psc 包在 LSPosed 库里（root 弱证据），才查 pkg。
                    when (pkgScoped(ctx, "com.oplus.pscanvas")) {
                        true -> State.READY
                        false -> State.NOT_SCOPED
                        else -> State.UNKNOWN
                    }
                }
            }
            // system_server 侧页面（杂项 DPI / 振感）。没有可靠包名可查，只认心跳。
            "misc", "haptic", "sysserver" -> {
                if (aliveThisBoot(ctx, HB_SYS)) State.READY else State.UNKNOWN
            }
            // 其余都是 SystemUI（sysui / fluid / gesture / cc）。
            else -> {
                // 本 boot 心跳活已是充分证据：直接 READY，不再起 su/grep。
                if (aliveThisBoot(ctx, HB_SUI)) {
                    State.READY
                } else {
                    val scoped = pkgScoped(ctx, "com.android.systemui")
                    when {
                        scoped == false -> State.NOT_SCOPED
                        scoped == true -> State.NEED_REBOOT
                        else -> State.UNKNOWN
                    }
                }
            }
        }
    }

    /** 是否"已验证就绪"。仅为方便调用；UI 不要拿它禁用开关，否则无 root 用户会被锁死。 */
    fun isReady(ctx: Context, page: String): Boolean = stateFor(ctx, page) == State.READY

    /** 是否允许用户配置。只有 root 明确确认未勾选作用域才返回 false；检测不到一律放行。 */
    fun canConfigure(ctx: Context, page: String): Boolean = stateFor(ctx, page) != State.NOT_SCOPED

    /** (是否在 LSPosed 库里出现过, 查询时刻 ms)。null 不缓存，下次可重试。 */
    private val cache = HashMap<String, Pair<Boolean, Long>>()
}
