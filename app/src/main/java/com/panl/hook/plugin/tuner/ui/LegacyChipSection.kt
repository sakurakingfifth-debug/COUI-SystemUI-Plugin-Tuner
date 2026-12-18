package com.panl.hook.plugin.tuner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.Const
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.pui.PuiGroup
import com.panl.pui.PuiIcon
import com.panl.pui.PuiSwitchRow

/**
 * 旧芯片专场：七个独立的性能/材质/显示策略开关。
 *
 * 七个键都不参与 FirstRun 的批量写 0，也没有读取默认写入：
 * 在用户第一次手动开启前，Settings.Global 中没有对应键；
 * 第一次开启成功时开始保存 1，之后才按普通 0/1 开关记忆。读取失败或缺失均按关闭处理。
 */

/**
 * 第七项不是 Hook，而是直接切换 ColorOS 原有的两项视频增强安全设置：
 *   - osie_motion_fluency_switch（MEMC 动态插帧）
 *   - osie_video_display_switch（SDR2HDR 视频显示增强）
 * 在 QHD 1440p 的 ColorOS 17 上，只要其中任一项开启，OplusFeatureMEMC_PW 进入视频应用
 * 就向显示策略请求 60Hz（PRIORITY_MEMC），压过应用自己的 120Hz 请求。两项都为0后
 * 系统日志出现 bypass PW / requestMemcRefreshRate(open=false)，显示立即恢复120Hz。
 *
 * 开关开启 => 两项原系统设置写0 + 我们的记忆键最后写1；关闭 => 两项写回1 + 记忆键写0。
 * 先写系统值并逐项回读，全部成功后才写记忆键；任一步失败则恢复本次修改前的系统值，
 * 不把记忆键标成已开启。两项 OSIE 是全局视频增强，关闭的代价是对所有视频应用禁用，
 * 不只是 B 站。写入在 Prefs 的统一串行后台队列中执行，不阻塞UI。
 */
private fun writeVideoRefreshBypass(ctx: android.content.Context, want: Boolean,
                                    onResult: (Int) -> Unit) {
    Prefs.runSerializedAsync(ctx, Prefs.SerializedWrite { app ->
        val keys = arrayOf(
            Const.K_COLOROS_OSIE_MOTION_FLUENCY_SWITCH,
            Const.K_COLOROS_OSIE_VIDEO_DISPLAY_SWITCH
        )
        val previous = IntArray(keys.size) { i ->
            try {
                android.provider.Settings.Secure.getInt(app.contentResolver, keys[i])
            } catch (_: Throwable) {
                // 缺失时按 ColorOS 这两项的原厂默认1处理。
                1
            }
        }
        val target = if (want) 0 else 1
        var applied = 0
        var ok = true
        while (applied < keys.size) {
            if (!Prefs.putSecure(app, keys[applied], target)) {
                ok = false
                break
            }
            applied++
        }
        if (!ok) {
            for (i in 0 until applied) Prefs.putSecure(app, keys[i], previous[i])
            return@SerializedWrite Prefs.FAILED
        }
        // 记忆键最后写；失败则回滚两项系统值，UI settle 自动回弹。
        val r = Prefs.writeIntNow(app, Const.K_OLDCHIP_VIDEO_REFRESH_BYPASS, if (want) 1 else 0)
        if (r != Prefs.OK) {
            for (i in keys.indices) Prefs.putSecure(app, keys[i], previous[i])
        }
        r
    }) { r -> onResult(r) }
}

@Composable
internal fun LegacyChipSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val notificationToggle = remember {
        PrefToggleState(
            Prefs.getBool(ctx, Const.K_OLDCHIP_NOTIFICATION_BLUR_OFF, false)
        )
    }
    val controlCenterToggle = remember {
        PrefToggleState(
            Prefs.getBool(ctx, Const.K_OLDCHIP_CONTROL_CENTER_BLUR_OFF, false)
        )
    }
    val materialToggle = remember {
        PrefToggleState(
            Prefs.getBool(ctx, Const.K_OLDCHIP_MATERIAL_TINT_OFF, false)
        )
    }
    val lockWidgetsToggle = remember {
        PrefToggleState(
            Prefs.getBool(ctx, Const.K_OLDCHIP_LOCKSCREEN_WIDGET_BLUR_OFF, false)
        )
    }
    val assistantScreenToggle = remember {
        PrefToggleState(
            Prefs.getBool(ctx, Const.K_OLDCHIP_ASSISTANT_SCREEN_BLUR_OFF, false)
        )
    }
    val appDrawerToggle = remember {
        PrefToggleState(
            Prefs.getBool(ctx, Const.K_OLDCHIP_APP_DRAWER_BLUR_OFF, false)
        )
    }
    val videoRefreshToggle = remember {
        PrefToggleState(
            Prefs.getBool(ctx, Const.K_OLDCHIP_VIDEO_REFRESH_BYPASS, false)
        )
    }

    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = PuiIcon.Bell,
                title = stringResource(R.string.lbl_oldchip_notification_blur_off),
                subtitle = stringResource(R.string.sub_oldchip_notification_blur_off),
                checked = notificationToggle.checked,
                onChange = { want ->
                    val token = notificationToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_OLDCHIP_NOTIFICATION_BLUR_OFF,
                        if (want) 1 else 0
                    ) { result ->
                        if (notificationToggle.settle(token, want, result)) {
                            showSaveFailure(appCtx, result)
                        }
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = PuiIcon.Grid,
                title = stringResource(R.string.lbl_oldchip_control_center_blur_off),
                subtitle = stringResource(R.string.sub_oldchip_control_center_blur_off),
                checked = controlCenterToggle.checked,
                onChange = { want ->
                    val token = controlCenterToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_OLDCHIP_CONTROL_CENTER_BLUR_OFF,
                        if (want) 1 else 0
                    ) { result ->
                        if (controlCenterToggle.settle(token, want, result)) {
                            showSaveFailure(appCtx, result)
                        }
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = PuiIcon.Palette,
                title = stringResource(R.string.lbl_oldchip_material_tint_off),
                subtitle = stringResource(R.string.sub_oldchip_material_tint_off),
                checked = materialToggle.checked,
                onChange = { want ->
                    val token = materialToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_OLDCHIP_MATERIAL_TINT_OFF,
                        if (want) 1 else 0
                    ) { result ->
                        if (materialToggle.settle(token, want, result)) {
                            showSaveFailure(appCtx, result)
                        }
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = PuiIcon.Lock,
                title = stringResource(R.string.lbl_oldchip_lockscreen_widget_blur_off),
                subtitle = stringResource(R.string.sub_oldchip_lockscreen_widget_blur_off),
                checked = lockWidgetsToggle.checked,
                onChange = { want ->
                    val token = lockWidgetsToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_OLDCHIP_LOCKSCREEN_WIDGET_BLUR_OFF,
                        if (want) 1 else 0
                    ) { result ->
                        if (lockWidgetsToggle.settle(token, want, result)) {
                            showSaveFailure(appCtx, result)
                        }
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = PuiIcon.Home,
                title = stringResource(R.string.lbl_oldchip_assistant_screen_blur_off),
                subtitle = stringResource(R.string.sub_oldchip_assistant_screen_blur_off),
                checked = assistantScreenToggle.checked,
                onChange = { want ->
                    val token = assistantScreenToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_OLDCHIP_ASSISTANT_SCREEN_BLUR_OFF,
                        if (want) 1 else 0
                    ) { result ->
                        if (assistantScreenToggle.settle(token, want, result)) {
                            showSaveFailure(appCtx, result)
                        }
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = PuiIcon.Folder,
                title = stringResource(R.string.lbl_oldchip_app_drawer_blur_off),
                subtitle = stringResource(R.string.sub_oldchip_app_drawer_blur_off),
                checked = appDrawerToggle.checked,
                onChange = { want ->
                    val token = appDrawerToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_OLDCHIP_APP_DRAWER_BLUR_OFF,
                        if (want) 1 else 0
                    ) { result ->
                        if (appDrawerToggle.settle(token, want, result)) {
                            showSaveFailure(appCtx, result)
                        }
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = PuiIcon.Play,
                title = stringResource(R.string.lbl_oldchip_video_refresh_bypass),
                subtitle = stringResource(R.string.sub_oldchip_video_refresh_bypass),
                checked = videoRefreshToggle.checked,
                onChange = { want ->
                    val token = videoRefreshToggle.request(want)
                    writeVideoRefreshBypass(ctx, want) { result ->
                        if (videoRefreshToggle.settle(token, want, result)) {
                            showSaveFailure(appCtx, result)
                        }
                    }
                },
                showDivider = false
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.hint_oldchip_blur_switches),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
        )
    }
}
