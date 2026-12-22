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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.pui.PuiGroup
import com.panl.pui.PuiSwitchRow

/** 从 AodRestore 合并的特性恢复开关；首次默认关闭，只有用户手动点开后才写入并记忆。 */
@Composable
internal fun FeatureCompletionSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val aod = remember { PrefToggleState(Prefs.getInt(ctx, "fct_feature_aod", 0) != 0) }
    val texture = remember { PrefToggleState(Prefs.getInt(ctx, "fct_feature_texture", 0) != 0) }
    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = ImageVector.vectorResource(R.drawable.ic_oldchip_cpu_charge),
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
                vector = ImageVector.vectorResource(R.drawable.ic_oldchip_cpu_charge),
                title = stringResource(R.string.lbl_feature_texture),
                subtitle = stringResource(R.string.sub_feature_texture),
                checked = texture.checked,
                onChange = { want ->
                    val token = texture.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_feature_texture", if (want) 1 else 0) { r ->
                        if (texture.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = false
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.feature_restart_tip),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
    }
}
