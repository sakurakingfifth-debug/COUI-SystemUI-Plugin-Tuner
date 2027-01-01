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
 * 手势页：四指收拢 / 张开切换 Android 17 应用气泡模式，以及气泡模式背景模糊。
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

    Column {
        PuiGroup(title = stringResource(R.string.grp_gesture_bubble)) {
            PuiSwitchRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_gesture_bubble),
                title = stringResource(R.string.gesture_bubble_on),
                subtitle = stringResource(R.string.gesture_bubble_on_sub),
                checked = bubbleToggle.checked,
                showDivider = true,
                onChange = { want ->
                    val token = bubbleToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        Const.K_APP_BUBBLE_GESTURE,
                        if (want) 1 else 0
                    ) { r ->
                        if (bubbleToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                }
            )
            PuiSwitchRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_gesture_bubble),
                title = stringResource(R.string.gesture_bubble_blur_on),
                subtitle = stringResource(R.string.gesture_bubble_blur_on_sub),
                checked = blurToggle.checked,
                showDivider = false,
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
        }
        Spacer(Modifier.height(12.dp))
    }
}
