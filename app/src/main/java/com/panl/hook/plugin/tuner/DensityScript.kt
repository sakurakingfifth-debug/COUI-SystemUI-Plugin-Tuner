package com.panl.hook.plugin.tuner

import android.content.Context
import android.util.Base64
import java.util.concurrent.Executors

/**
 * 把"开机恢复 DPI"做成 Magisk 开机脚本，彻底摆脱 App 是否在后台的限制。
 *
 * 位置：/data/adb/service.d/31fct_dpi.sh（Magisk 开机会以 root 执行）
 * 逻辑：等 sys.boot_completed，然后把 fct_dpi_saved 重新应用一次。
 */
object DensityScript {

    private const val PATH = "/data/adb/service.d/31fct_dpi.sh"
    /** 串行执行 root 操作，保证快速切换时开机脚本的最终状态与最后一次成功写入一致。 */
    private val EXECUTOR = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fct-density-script").apply { isDaemon = true }
    }

    private val BODY = """
        #!/system/bin/sh
        # 由 App 生成：开机把用户改过的最小宽度写回去
        until [ "${'$'}(getprop sys.boot_completed)" = "1" ]; do sleep 1; done
        sleep 3
        ON=${'$'}(settings get global fct_keep_density)
        [ "${'$'}ON" = "1" ] || exit 0
        DPI=${'$'}(settings get secure fct_dpi_saved)
        case "${'$'}DPI" in ""|null|0) exit 0 ;; esac
        /system/bin/cmd window density ${'$'}DPI
    """.trimIndent() + "\n"

    fun sync(ctx: Context, enable: Boolean) {
        val b64 = Base64.encodeToString(BODY.toByteArray(), Base64.NO_WRAP)
        val cmd = if (enable) {
            "mkdir -p /data/adb/service.d; echo $b64 | base64 -d > $PATH; chmod 755 $PATH"
        } else {
            // 关掉时要连"强制密度"一起释放，否则用户改不回默认值
            "rm -f $PATH; /system/bin/cmd window density reset"
        }
        EXECUTOR.execute {
            // Prefs.su 自带 3s 超时、输出排空与串行锁；不在 UI 线程等待。
            runCatching { Prefs.su(cmd) }
        }
    }
}
