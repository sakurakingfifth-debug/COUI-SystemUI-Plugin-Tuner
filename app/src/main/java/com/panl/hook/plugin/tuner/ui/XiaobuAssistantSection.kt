package com.panl.hook.plugin.tuner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.hook.plugin.tuner.feature.XiaobuAssistantHooks
import com.panl.pui.PuiGroup
import com.panl.pui.PuiSwitchRow

/** 小布助手的年度报告推荐卡片精简。 */
@Composable
internal fun XiaobuAssistantSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val hideAnnual = remember {
        PrefToggleState(Prefs.getInt(ctx, XiaobuAssistantHooks.K_HIDE_ANNUAL_REPORT, 0) != 0)
    }
    val icon = ImageVector.vectorResource(R.drawable.ic_oldchip_grid_eraser)
    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = icon,
                title = stringResource(R.string.lbl_xiaobu_hide_annual_report),
                subtitle = stringResource(R.string.sub_xiaobu_hide_annual_report),
                checked = hideAnnual.checked,
                onChange = { want ->
                    val token = hideAnnual.request(want)
                    Prefs.putGlobalAsync(
                        ctx, XiaobuAssistantHooks.K_HIDE_ANNUAL_REPORT, if (want) 1 else 0
                    ) { result ->
                        if (hideAnnual.settle(token, want, result)) showSaveFailure(appCtx, result)
                        else if (result == Prefs.OK) XiaobuAssistantHooks.reloadHostAsync()
                    }
                },
                showDivider = false
            )
        }
    }
}
