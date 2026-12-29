package com.panl.hook.plugin.tuner.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.Const
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.hook.plugin.tuner.WatchRecoveryScript
import com.panl.hook.plugin.tuner.feature.DarkModeWhitelistHook
import com.panl.hook.plugin.tuner.feature.FeatureProperties
import com.panl.pui.PuiGroup
import com.panl.pui.PuiButton
import com.panl.pui.PuiButtonStyle
import com.panl.pui.PuiSliderRow
import com.panl.pui.PuiSwitchRow

/** 从 AodRestore 合并的特性恢复开关；所有开关首次默认关闭，手动操作后才写入并记忆。 */
@Composable
internal fun FeatureCompletionSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val aod = remember { PrefToggleState(Prefs.getInt(ctx, "fct_feature_aod", 0) != 0) }
    val texture = remember { PrefToggleState(Prefs.getInt(ctx, "fct_feature_texture", 0) != 0) }
    val darkWhitelist = remember { PrefToggleState(Prefs.getInt(ctx, DarkModeWhitelistHook.K_ON, 0) != 0) }
    val volume = remember { PrefToggleState(Prefs.getInt(ctx, FeatureProperties.K_VOLUME, 0) != 0) }
    val animOn = remember { PrefToggleState(Prefs.getInt(ctx, FeatureProperties.K_ANIM_ON, 0) != 0) }
    var animLevel by remember {
        mutableIntStateOf(Prefs.getInt(ctx, FeatureProperties.K_ANIM_LEVEL, 1).coerceIn(1, 4))
    }
    val gaussOn = remember { PrefToggleState(Prefs.getInt(ctx, FeatureProperties.K_GAUSS_ON, 0) != 0) }
    val watchBridge = remember {
        PrefToggleState(Prefs.getInt(ctx, Const.K_DEVICE_SPACE_WATCH_BRIDGE, 0) != 0)
    }
    var watchRefreshing by remember { mutableStateOf(false) }
    var gaussLevel by remember {
        mutableIntStateOf(Prefs.getInt(ctx, FeatureProperties.K_GAUSS_LEVEL, 3).coerceIn(1, 3))
    }
    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = ImageVector.vectorResource(R.drawable.ic_feature_award),
                title = stringResource(R.string.lbl_feature_aod),
                subtitle = stringResource(R.string.sub_feature_aod),
                checked = aod.checked,
                onChange = { want ->
                    val token = aod.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_feature_aod", if (want) 1 else 0) { r ->
                        if (aod.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = ImageVector.vectorResource(R.drawable.ic_feature_award),
                title = stringResource(R.string.lbl_feature_texture),
                subtitle = stringResource(R.string.sub_feature_texture),
                checked = texture.checked,
                onChange = { want ->
                    val token = texture.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_feature_texture", if (want) 1 else 0) { r ->
                        if (texture.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = ImageVector.vectorResource(R.drawable.ic_feature_award),
                title = stringResource(R.string.lbl_feature_dark_whitelist),
                subtitle = stringResource(R.string.sub_feature_dark_whitelist),
                checked = darkWhitelist.checked,
                onChange = { want ->
                    val token = darkWhitelist.request(want)
                    Prefs.putGlobalAsync(ctx, DarkModeWhitelistHook.K_ON, if (want) 1 else 0) { r ->
                        if (darkWhitelist.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = false
            )
        }
        Spacer(Modifier.height(12.dp))
        PuiGroup(title = "系统显示参数") {
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_feature_volume_blur),
                subtitle = "",
                checked = volume.checked,
                onChange = { want ->
                    val token = volume.request(want)
                    Prefs.putGlobalAsync(ctx, FeatureProperties.K_VOLUME, if (want) 1 else 0) { r ->
                        if (volume.settle(token, want, r)) showSaveFailure(appCtx, r)
                        else if (r == Prefs.OK) FeatureProperties.applyAsync(
                            FeatureProperties.VOLUME, if (want) "1" else "0"
                        )
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_feature_anim_custom),
                subtitle = stringResource(R.string.sub_feature_anim_custom),
                checked = animOn.checked,
                onChange = { want ->
                    val token = animOn.request(want)
                    Prefs.putGlobalAsync(ctx, FeatureProperties.K_ANIM_ON, if (want) 1 else 0) { r ->
                        if (animOn.settle(token, want, r)) showSaveFailure(appCtx, r)
                        else if (r == Prefs.OK && want) FeatureProperties.applyAsync(
                            FeatureProperties.ANIM, animLevel.toString()
                        )
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                label = stringResource(R.string.lbl_feature_anim_level),
                value = animLevel,
                enabled = animOn.checked,
                min = 1, max = 4, step = 1, suffix = "级", showDivider = true
            ) { value ->
                animLevel = value
                Prefs.putGlobalAsync(ctx, FeatureProperties.K_ANIM_LEVEL, value) { r ->
                    if (r == Prefs.OK && animOn.checked) FeatureProperties.applyAsync(
                        FeatureProperties.ANIM, value.toString()
                    )
                }
            }
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_feature_gauss_custom),
                subtitle = stringResource(R.string.sub_feature_gauss_custom),
                checked = gaussOn.checked,
                onChange = { want ->
                    val token = gaussOn.request(want)
                    Prefs.putGlobalAsync(ctx, FeatureProperties.K_GAUSS_ON, if (want) 1 else 0) { r ->
                        if (gaussOn.settle(token, want, r)) showSaveFailure(appCtx, r)
                        else if (r == Prefs.OK && want) FeatureProperties.applyAsync(
                            FeatureProperties.GAUSSIAN, gaussLevel.toString()
                        )
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                label = stringResource(R.string.lbl_feature_gauss_level),
                value = gaussLevel,
                enabled = gaussOn.checked,
                min = 1, max = 3, step = 1, suffix = "级", showDivider = false
            ) { value ->
                gaussLevel = value
                Prefs.putGlobalAsync(ctx, FeatureProperties.K_GAUSS_LEVEL, value) { r ->
                    if (r == Prefs.OK && gaussOn.checked) FeatureProperties.applyAsync(
                        FeatureProperties.GAUSSIAN, value.toString()
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        PuiGroup(title = "设备空间") {
            PuiSwitchRow(
                icon = null,
                title = "识别国际版 OHealth 穿戴设备",
                subtitle = "让设备空间显示已与手机配对的一加、OPPO、realme 手表或手环。",
                checked = watchBridge.checked,
                onChange = { want ->
                    val token = watchBridge.request(want)
                    Prefs.putGlobalAsync(ctx, Const.K_DEVICE_SPACE_WATCH_BRIDGE, if (want) 1 else 0) { r ->
                        if (watchBridge.settle(token, want, r)) showSaveFailure(appCtx, r)
                        else if (r == Prefs.OK) WatchRecoveryScript.sync(appCtx, want)
                    }
                },
                showDivider = false
            )
            PuiButton(
                text = if (watchRefreshing) "正在刷新…" else "手动刷新",
                onClick = {
                    watchRefreshing = true
                    WatchRecoveryScript.refreshNow(appCtx) { status ->
                        watchRefreshing = false
                        val message = when (status) {
                            "done" -> "刷新完成，已重新扫描手表"
                            "no_watch" -> "未检测到已连接的欧加手表或手环"
                            "disabled" -> "请先开启识别国际版穿戴设备"
                            "no_root" -> "未获得 Root 权限，无法刷新"
                            "no_lspd" -> "LSPosed 尚未就绪，请稍后重试"
                            "busy" -> "正在刷新，请稍候"
                            "timeout" -> "刷新超时，请查看设备空间是否恢复"
                            else -> "刷新失败，请稍后重试"
                        }
                        Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                style = PuiButtonStyle.Tonal,
                enabled = watchBridge.checked && !watchRefreshing
            )
            Spacer(Modifier.height(14.dp))
        }
    }
}
