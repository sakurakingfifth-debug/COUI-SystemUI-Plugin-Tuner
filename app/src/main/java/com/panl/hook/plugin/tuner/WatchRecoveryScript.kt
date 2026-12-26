package com.panl.hook.plugin.tuner

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import java.util.concurrent.Executors

/**
 * 把“临时 root 恢复后补回已连接手表的卡片/磁贴”装成 service.d 脚本。
 *
 * 临时 root 丢失时模块没有注入任何系统进程，App 也不能常驻保证及时触发；而 root 重新可用时
 * KernelSU 会执行持久化的 service.d。脚本只在桥接开关仍开启且系统蓝牙报告手表已连接时工作，
 * 由 root 结束旧的 SystemUI/MyDevices 并让它们带着 LSPosed 注入重启；模块随后通过原厂
 * DevicesManager 重扫一次 eBadge 缓存。脚本自身不创建/伪造任何手表或连接。
 */
object WatchRecoveryScript {
    private const val PATH = "/data/adb/service.d/80fct_watch_recovery.sh"
    private const val STATUS_KEY = "fct_watch_refresh_status"
    private val EXECUTOR = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fct-watch-recovery-script").apply { isDaemon = true }
    }
    private val REFRESH_EXECUTOR = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fct-watch-manual-refresh").apply { isDaemon = true }
    }
    private val MAIN = Handler(Looper.getMainLooper())

    private fun installCommand(app: Context): String {
        val body = app.assets.open("watch_recovery.sh").use { it.readBytes() }
        val b64 = Base64.encodeToString(body, Base64.NO_WRAP)
        return "mkdir -p /data/adb/service.d && echo $b64 | base64 -d > ${PATH}.tmp" +
                " && chmod 755 ${PATH}.tmp && mv -f ${PATH}.tmp $PATH"
    }

    fun sync(ctx: Context, enable: Boolean) {
        val app = ctx.applicationContext
        EXECUTOR.execute {
            try {
                val cmd = if (enable) installCommand(app) else {
                    "rm -f $PATH ${PATH}.tmp; rm -rf /data/local/tmp/fct_watch_recovery"
                }
                runCatching { Prefs.su(cmd) }
            } catch (ignored: Throwable) {
            }
        }
    }

    /**
     * “手动刷新”按钮：先确保最新脚本已安装，再以 --refresh + 本次唯一 token 启动同一个后台恢复流程。
     * 脚本把 busy / no_lspd / disabled / no_watch / done 等状态写入 Global 设置，App 只轮询自己 token
     * 对应的结果，不读设备数据库也不直接杀进程。回调在调用方主线程执行。
     */
    fun refreshNow(ctx: Context, callback: (String) -> Unit) {
        val app = ctx.applicationContext
        REFRESH_EXECUTOR.execute {
            var status = "timeout"
            try {
                val enabled = Prefs.getInt(app, Const.K_DEVICE_SPACE_WATCH_BRIDGE, 0) != 0
                if (!enabled) {
                    status = "disabled"
                } else {
                    var rc = Prefs.su(installCommand(app))
                    if (rc != 0) {
                        Thread.sleep(350)
                        rc = Prefs.su(installCommand(app))
                    }
                    if (rc != 0) {
                        status = "no_root"
                    } else {
                        val token = System.currentTimeMillis().toString()
                        val cmd = "rm -f /data/local/tmp/fct_watch_recovery/result; " +
                                "sh $PATH --refresh $token"
                        if (Prefs.su(cmd) != 0) {
                            status = "no_root"
                        } else {
                            val deadline = SystemClock.uptimeMillis() + 40_000L
                            while (SystemClock.uptimeMillis() < deadline) {
                                val value = Settings.Global.getString(
                                    app.contentResolver, STATUS_KEY
                                )
                                if (value != null && value.startsWith("$token:")) {
                                    val code = value.substring(token.length + 1)
                                    if (code != "started" && code != "restarting") {
                                        status = code
                                        break
                                    }
                                }
                                Thread.sleep(300L)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                status = "failed"
            }
            val result = status
            MAIN.post { callback(result) }
        }
    }
}
