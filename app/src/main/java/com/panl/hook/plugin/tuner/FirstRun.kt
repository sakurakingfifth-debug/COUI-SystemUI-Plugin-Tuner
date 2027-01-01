package com.panl.hook.plugin.tuner

import android.content.Context
import android.provider.Settings

/**
 * 首次安装：把所有功能开关的“缺失默认值”补成「关」，再落 `fct_first_run_done=1`。
 *
 * 和旧实现相比：
 *  - 只补 Settings.Global 里还不存在的键：不覆盖用户已经保存过的选择，上次失败后重试也安全。
 *  - 覆盖全部开关类设置（13 个），不再遗漏 cc / 振感 / 桌面等沿用 hook 端不安全默认值的键。
 *  - 默认值批量写入必须全部回读成功，才单独写 done 标记；任何失败都不落标记，下次启动重试。
 *  - 「读已有键 → 找缺失 → 批量补 0 → 写 done → 回调」整段放进 Prefs 的写入串行线程，
 *    不会和用户刚点的 ON 写入竞态（旧写法先在主线程扫 missing，排队后可能把用户的 ON 又补回 0）。
 */
object FirstRun {

    private const val FLAG = "fct_first_run_done"

    /** 所有“开关”类设置：缺失时默认关（0）。 */
    private val SWITCHES = listOf(
        Const.K_ENABLED,
        "fct_nav_on",
        "backstyle_pill_blur_on",
        "backstyle_pill_sidebar",
        "fct_desktop_on",
        Const.K_DESKTOP_ICON_ALIGN,
        "fct_pop_camera",
        "fct_pop_gallery",
        "fct_cc_enabled",
        "fct_cc_free",
        "fct_keep_density",
        "fct_haptic_on",
        "fct_stack_haptic",
        Const.K_APP_BUBBLE_GESTURE,
        Const.K_APP_BUBBLE_BLUR,
        Const.K_APP_SMALLWINDOW_GESTURE,
        Const.K_APP_BUBBLE_ICON_PACK,
        Const.K_CAMERA_PALETTE
    )

    /** 旧入口：后台执行、不阻塞 UI，不关心结果。 */
    fun apply(ctx: Context) {
        applyAsync(ctx, null)
    }

    /**
     * 异步执行首次默认值初始化（结果在主线程回调）：
     *   OK = 默认值（以及 done 标记）已确认落盘；其余为失败码，下次启动会重试。
     *
     * 读取已有键时只有「null / 空字符串」算缺失；任何读取异常都整体失败、本次一个键都不写，
     * 绝不把“读不到”误当成“缺失”去补 0。
     */
    fun applyAsync(ctx: Context, onResult: ((Int) -> Unit)? = null) {
        Prefs.runSerializedAsync(ctx, Prefs.SerializedWrite { app ->
            if (Prefs.getBool(app, FLAG, false)) {
                Prefs.OK
            } else {
                val missing = ArrayList<String>(SWITCHES.size)
                var readFailed = false
                for (k in SWITCHES) {
                    try {
                        val cur = Settings.Global.getString(app.contentResolver, k)
                        if (cur == null || cur.isEmpty()) missing.add(k)
                    } catch (_: Throwable) {
                        readFailed = true
                        break
                    }
                }
                if (readFailed) {
                    // 读异常：整体失败、不写任何键（包括 done），下次启动重试
                    Prefs.FAILED
                } else {
                    val r = if (missing.isEmpty()) {
                        Prefs.OK
                    } else {
                        // 在同一串行任务里直接写（不再入队），全部回读才 OK
                        Prefs.writeIntsNow(app, missing.toTypedArray(), IntArray(missing.size))
                    }
                    // 只在默认值全部确认落盘后，才在同一个串行任务里单独写 done 标记
                    if (r == Prefs.OK) Prefs.writeIntNow(app, FLAG, 1) else r
                }
            }
        }) { r -> onResult?.invoke(r) }
    }
}
