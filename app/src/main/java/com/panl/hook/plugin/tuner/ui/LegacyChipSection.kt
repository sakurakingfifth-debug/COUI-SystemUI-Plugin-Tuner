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
 * 旧芯片专场：六个独立的性能/材质开关。
 *
 * 六个键都不参与 FirstRun 的批量写 0，也没有读取默认写入：
 * 在用户第一次手动开启前，Settings.Global 中没有对应键；
 * 第一次开启成功时开始保存 1，之后才按普通 0/1 开关记忆。读取失败或缺失均按关闭处理。
 */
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
