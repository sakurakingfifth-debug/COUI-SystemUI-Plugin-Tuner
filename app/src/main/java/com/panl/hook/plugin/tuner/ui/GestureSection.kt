package com.panl.hook.plugin.tuner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.Const
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.pui.PuiGroup
import com.panl.pui.PuiSwitchRow

/**
 * 手势页：
 *  - 四指手势切换 Android 17 应用气泡模式（开启时强制所有应用支持气泡）
 *  - 气泡模式背景模糊
 *  - 四指手势切换 ColorOS 小窗（与气泡模式二选一，开启任一个会自动关闭另一个）
 * 设置写入 Settings.Global，由 SystemUI（和 system_server 的强制支持钩子）读取。
 */
@Composable
internal fun GestureSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val bubbleToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, Const.K_APP_BUBBLE_GESTURE, false))
    }
    val blurToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, Const.K_APP_BUBBLE_BLUR, false))
    }
    val iconPackToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, Const.K_APP_BUBBLE_ICON_PACK, false))
    }
    val smallToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, Const.K_APP_SMALLWINDOW_GESTURE, false))
    }

    Column {
        PuiGroup(title = stringResource(R.string.grp_gesture_bubble)) {
            PuiSwitchRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_gesture_mode_bubble),
                title = stringResource(R.string.gesture_bubble_on),
                subtitle = stringResource(R.string.gesture_bubble_on_sub),
                checked = bubbleToggle.checked,
                showDivider = true,
                onChange = { want ->
                    val token = bubbleToggle.request(want)
                    if (want) {
                        // 与 ColorOS 小窗二选一：先写关闭小窗，再把气泡开关键放最后
                        val otherToken = if (smallToggle.checked) smallToggle.request(false) else -1
                        Prefs.putGlobalIntsAsync(
                            ctx,
                            arrayOf(Const.K_APP_SMALLWINDOW_GESTURE, Const.K_APP_BUBBLE_GESTURE),
                            intArrayOf(0, 1)
                        ) { r ->
                            if (r == Prefs.OK) {
                                bubbleToggle.settle(token, true, Prefs.OK)
                                if (otherToken >= 0) smallToggle.settle(otherToken, false, Prefs.OK)
                            } else {
                                if (bubbleToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                                if (otherToken >= 0) {
                                    smallToggle.settle(otherToken, false, Prefs.OK)
                                    smallToggle.settle(
                                        otherToken,
                                        Prefs.getBool(ctx, Const.K_APP_SMALLWINDOW_GESTURE, false),
                                        Prefs.OK
                                    )
                                }
                            }
                        }
                    } else {
                        Prefs.putGlobalAsync(ctx, Const.K_APP_BUBBLE_GESTURE, 0) { r ->
                            if (bubbleToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                        }
                    }
                }
            )
            PuiSwitchRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_gesture_mode_blur),
                title = stringResource(R.string.gesture_bubble_blur_on),
                subtitle = stringResource(R.string.gesture_bubble_blur_on_sub),
                checked = blurToggle.checked,
                showDivider = true,
                onChange = { want ->
                    val token = blurToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_APP_BUBBLE_BLUR,
                        if (want) 1 else 0
                    ) { r ->
                        if (blurToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                }
            )
            PuiSwitchRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_gesture_mode_iconpack),
                title = stringResource(R.string.gesture_bubble_icon_pack_on),
                subtitle = stringResource(R.string.gesture_bubble_icon_pack_on_sub),
                checked = iconPackToggle.checked,
                showDivider = true,
                onChange = { want ->
                    val token = iconPackToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_APP_BUBBLE_ICON_PACK,
                        if (want) 1 else 0
                    ) { r ->
                        if (iconPackToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                }
            )
            PuiSwitchRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_gesture_mode_smallwindow),
                title = stringResource(R.string.gesture_smallwindow_on),
                subtitle = stringResource(R.string.gesture_smallwindow_on_sub),
                checked = smallToggle.checked,
                showDivider = false,
                onChange = { want ->
                    val token = smallToggle.request(want)
                    if (want) {
                        // 与气泡模式二选一：先写关闭气泡，再把小窗开关键放最后
                        val otherToken = if (bubbleToggle.checked) bubbleToggle.request(false) else -1
                        Prefs.putGlobalIntsAsync(
                            ctx,
                            arrayOf(Const.K_APP_BUBBLE_GESTURE, Const.K_APP_SMALLWINDOW_GESTURE),
                            intArrayOf(0, 1)
                        ) { r ->
                            if (r == Prefs.OK) {
                                smallToggle.settle(token, true, Prefs.OK)
                                if (otherToken >= 0) bubbleToggle.settle(otherToken, false, Prefs.OK)
                            } else {
                                if (smallToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                                if (otherToken >= 0) {
                                    bubbleToggle.settle(otherToken, false, Prefs.OK)
                                    bubbleToggle.settle(
                                        otherToken,
                                        Prefs.getBool(ctx, Const.K_APP_BUBBLE_GESTURE, false),
                                        Prefs.OK
                                    )
                                }
                            }
                        }
                    } else {
                        Prefs.putGlobalAsync(ctx, Const.K_APP_SMALLWINDOW_GESTURE, 0) { r ->
                            if (smallToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                        }
                    }
                }
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}
