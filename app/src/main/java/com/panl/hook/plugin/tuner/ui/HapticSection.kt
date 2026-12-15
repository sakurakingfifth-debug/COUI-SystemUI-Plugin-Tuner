package com.panl.hook.plugin.tuner.ui

import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.pui.PuiGroup
import com.panl.pui.PuiSliderRow
import com.panl.pui.PuiSwitchRow

private const val K_ON = "fct_haptic_on"
private const val K_TOUCH = "fct_haptic_touch"
private const val K_NOTIFY = "fct_haptic_notify"
private const val K_RING = "fct_haptic_ring"
private const val K_STACK = "fct_stack_haptic"
private const val K_STACK_MS = "fct_stack_ms"
private const val K_TOUCH_MS = "fct_touch_ms"

/**
 * 振感增强：触摸 / 通知 / 铃声 三段独立强度（0..2400，对应 ColorOS 的 stepless 强度）。
 *
 * 数值全部写进 Settings.Global，由 system_server 里的 HapticHooks 读取。
 * 首次打开时滑杆初始值取系统当前设置，避免一开开关就把强度顶满。
 */
@Composable
internal fun HapticSection() {
    val ctx = LocalContext.current
    val cr = ctx.contentResolver

    fun sysInt(key: String, def: Int): Int = try {
        Settings.System.getInt(cr, key, def)
    } catch (t: Throwable) {
        def
    }

    var on by remember { mutableStateOf(Prefs.getBool(ctx, K_ON, false)) }
    var touch by remember {
        mutableIntStateOf(Prefs.getInt(ctx, K_TOUCH, sysInt("touch_stepless_vibration_intensity", 2000)))
    }
    var notify by remember {
        mutableIntStateOf(
            Prefs.getInt(ctx, K_NOTIFY, sysInt("notification_stepless_vibration_intensity", 1800))
        )
    }
    var ring by remember {
        mutableIntStateOf(Prefs.getInt(ctx, K_RING, sysInt("ring_stepless_vibration_intensity", 2400)))
    }
    var stackOn by remember { mutableStateOf(Prefs.getBool(ctx, K_STACK, true)) }
    var stackMs by remember { mutableIntStateOf(Prefs.getInt(ctx, K_STACK_MS, 95)) }
    var touchMs by remember { mutableIntStateOf(Prefs.getInt(ctx, K_TOUCH_MS, 45)) }

    Column {
        PuiGroup(title = stringResource(R.string.grp_haptic)) {
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.haptic_master),
                subtitle = stringResource(R.string.haptic_master_sub),
                checked = on,
                showDivider = true,
                onChange = {
                    on = it
                    Prefs.putGlobal(ctx, K_ON, if (it) 1 else 0)
                    if (it) {
                        // 打开时把当前滑杆值一起落盘，system_server 里立刻能读到
                        Prefs.putGlobal(ctx, K_TOUCH, touch)
                        Prefs.putGlobal(ctx, K_NOTIFY, notify)
                        Prefs.putGlobal(ctx, K_RING, ring)
                        Prefs.putGlobal(ctx, K_TOUCH_MS, touchMs)
                    }
                }
            )
            PuiSliderRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_haptic_touch),
                label = stringResource(R.string.haptic_touch),
                value = touch,
                enabled = on,
                min = 0,
                max = 2400,
                step = 50,
                suffix = "",
                showDivider = true
            ) {
                touch = it
                Prefs.putGlobalAsync(ctx, K_TOUCH, it)
            }
            PuiSliderRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_haptic_touch),
                label = stringResource(R.string.haptic_touch_ms),
                value = touchMs,
                enabled = on,
                min = 0,
                max = 100,
                step = 5,
                suffix = " ms",
                showDivider = true
            ) {
                touchMs = it
                Prefs.putGlobalAsync(ctx, K_TOUCH_MS, it)
            }
            PuiSliderRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_haptic_notify),
                label = stringResource(R.string.haptic_notify),
                value = notify,
                enabled = on,
                min = 0,
                max = 2400,
                step = 50,
                suffix = "",
                showDivider = true
            ) {
                notify = it
                Prefs.putGlobalAsync(ctx, K_NOTIFY, it)
            }
            PuiSliderRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_haptic_ring),
                label = stringResource(R.string.haptic_ring),
                value = ring,
                enabled = on,
                min = 0,
                max = 2400,
                step = 50,
                suffix = "",
                showDivider = false
            ) {
                ring = it
                Prefs.putGlobalAsync(ctx, K_RING, it)
            }
        }
        Spacer(Modifier.height(12.dp))
        PuiGroup(title = stringResource(R.string.grp_stack)) {
            PuiSwitchRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_haptic_stack),
                title = stringResource(R.string.haptic_stack_on),
                subtitle = "",
                checked = stackOn,
                showDivider = true,
                onChange = {
                    stackOn = it
                    Prefs.putGlobal(ctx, K_STACK, if (it) 1 else 0)
                }
            )
            PuiSliderRow(
                icon = null,
                vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_haptic_stack),
                label = stringResource(R.string.haptic_stack_ms),
                value = stackMs,
                enabled = stackOn,
                min = 0,
                max = 100,
                step = 5,
                suffix = " ms",
                showDivider = false
            ) {
                stackMs = it
                Prefs.putGlobalAsync(ctx, K_STACK_MS, it)
            }
        }
    }
}
