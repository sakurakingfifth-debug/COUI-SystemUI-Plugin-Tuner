package com.panl.hook.plugin.tuner.ui

import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.pui.PuiEqual
import com.panl.pui.PuiGroup
import com.panl.pui.PuiSliderRow
import com.panl.pui.PuiSwitchRow

private const val K_ON = "fct_haptic_on"
private const val K_TOUCH = "fct_haptic_touch"
private const val K_NOTIFY = "fct_haptic_notify"
private const val K_RING = "fct_haptic_ring"
private const val K_GAIN = "fct_haptic_gain"
private const val K_VMAX = "fct_haptic_vmax"
private const val K_WAVE_ON = "fct_haptic_wave_on"
private const val K_WAVE_ID = "fct_haptic_wave_id"
private const val K_WAVE_MAX = "fct_haptic_wave_max"

/**
 * 振感增强：
 *   - 触摸 / 通知 / 铃声 三段独立强度（0..2400，对应 ColorOS 的 stepless 强度）
 *   - 全局增益（100%..200%），乘在按强度算出的振幅倍率上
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
    var gain by remember { mutableIntStateOf(Prefs.getInt(ctx, K_GAIN, 100)) }
    var vmax by remember { mutableIntStateOf(Prefs.getInt(ctx, K_VMAX, 100)) }
    var waveOn by remember { mutableStateOf(Prefs.getBool(ctx, K_WAVE_ON, false)) }
    var waveId by remember { mutableIntStateOf(Prefs.getInt(ctx, K_WAVE_ID, 309)) }
    var waveMax by remember { mutableIntStateOf(Prefs.getInt(ctx, K_WAVE_MAX, 150)) }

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
                        Prefs.putGlobal(ctx, K_GAIN, gain)
                        Prefs.putGlobal(ctx, K_VMAX, vmax)
                        Prefs.putGlobal(ctx, K_WAVE_ON, if (waveOn) 1 else 0)
                        Prefs.putGlobal(ctx, K_WAVE_ID, waveId)
                        Prefs.putGlobal(ctx, K_WAVE_MAX, waveMax)
                    }
                }
            )
            PuiSliderRow(
                icon = null,
                vector = PuiEqual,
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
                vector = PuiEqual,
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
                vector = PuiEqual,
                label = stringResource(R.string.haptic_ring),
                value = ring,
                enabled = on,
                min = 0,
                max = 2400,
                step = 50,
                suffix = "",
                showDivider = true
            ) {
                ring = it
                Prefs.putGlobalAsync(ctx, K_RING, it)
            }
            PuiSliderRow(
                icon = null,
                vector = PuiEqual,
                label = stringResource(R.string.haptic_vmax),
                value = vmax,
                enabled = on,
                min = 100,
                max = 150,
                step = 5,
                suffix = "%",
                showDivider = true
            ) {
                vmax = it
                Prefs.putGlobalAsync(ctx, K_VMAX, it)
            }
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.haptic_wave_on),
                subtitle = stringResource(R.string.haptic_wave_on_sub),
                checked = waveOn,
                enabled = on,
                showDivider = true,
                onChange = {
                    waveOn = it
                    Prefs.putGlobal(ctx, K_WAVE_ON, if (it) 1 else 0)
                }
            )
            PuiSliderRow(
                icon = null,
                vector = PuiEqual,
                label = stringResource(R.string.haptic_wave_id),
                value = waveId,
                enabled = on && waveOn,
                min = 1,
                max = 500,
                step = 1,
                suffix = "",
                showDivider = true
            ) {
                waveId = it
                Prefs.putGlobalAsync(ctx, K_WAVE_ID, it)
            }
            PuiSliderRow(
                icon = null,
                vector = PuiEqual,
                label = stringResource(R.string.haptic_wave_max),
                value = waveMax,
                enabled = on && waveOn,
                min = 30,
                max = 400,
                step = 10,
                suffix = " ms",
                showDivider = true
            ) {
                waveMax = it
                Prefs.putGlobalAsync(ctx, K_WAVE_MAX, it)
            }
            PuiSliderRow(
                icon = null,
                vector = PuiEqual,
                label = stringResource(R.string.haptic_gain),
                value = gain,
                enabled = on,
                min = 100,
                max = 200,
                step = 5,
                suffix = "%",
                showDivider = false
            ) {
                gain = it
                Prefs.putGlobalAsync(ctx, K_GAIN, it)
            }
        }
        Spacer(Modifier.height(12.dp))
        PuiGroup(title = null) {
            androidx.compose.material3.Text(
                text = stringResource(R.string.haptic_hint),
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
    }
}
