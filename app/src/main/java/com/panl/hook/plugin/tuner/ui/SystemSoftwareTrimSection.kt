package com.panl.hook.plugin.tuner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import android.graphics.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.hook.plugin.tuner.feature.MarketHooks
import com.panl.pui.PuiGroup
import com.panl.pui.PuiListRow
import com.panl.pui.PuiSwitchRow

/** 系统软件精简：软件商店推荐区清理、首页精简及国家地区切换解锁。 */
@Composable
internal fun SystemSoftwareTrimSection(onOpen: (String, Rect?) -> Unit) {
    var storeRect by remember { androidx.compose.runtime.mutableStateOf<Rect?>(null) }
    val icon = ImageVector.vectorResource(R.drawable.ic_oldchip_grid_eraser)
    Column {
        PuiGroup(title = null) {
            PuiListRow(
                icon = null,
                vector = icon,
                title = stringResource(R.string.entry_software_store),
                subtitle = stringResource(R.string.sub_entry_software_store),
                showDivider = false,
                showChevron = true,
                modifier = Modifier.captureBounds { storeRect = it },
                onClick = { onOpen("market_clean", storeRect) }
            )
        }
    }
}

@Composable
internal fun SoftwareStoreSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val hideExplore = remember {
        PrefToggleState(Prefs.getInt(ctx, MarketHooks.K_HIDE_EXPLORE, 0) != 0)
    }
    val hideUpdate = remember {
        PrefToggleState(Prefs.getInt(ctx, MarketHooks.K_HIDE_UPDATE, 0) != 0)
    }
    val hideDownload = remember {
        PrefToggleState(Prefs.getInt(ctx, MarketHooks.K_HIDE_DOWNLOAD, 0) != 0)
    }
    val hideHome = remember {
        PrefToggleState(Prefs.getInt(ctx, MarketHooks.K_HIDE_HOME, 0) != 0)
    }
    val allowRegion = remember {
        PrefToggleState(Prefs.getInt(ctx, MarketHooks.K_ALLOW_REGION, 0) != 0)
    }
    val icon = ImageVector.vectorResource(R.drawable.ic_oldchip_grid_eraser)
    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = icon,
                title = stringResource(R.string.lbl_market_hide_explore),
                subtitle = stringResource(R.string.sub_market_hide_explore),
                checked = hideExplore.checked,
                onChange = { want ->
                    val token = hideExplore.request(want)
                    Prefs.putGlobalAsync(
                        ctx, MarketHooks.K_HIDE_EXPLORE, if (want) 1 else 0
                    ) { result ->
                        if (hideExplore.settle(token, want, result)) showSaveFailure(appCtx, result)
                        else if (result == Prefs.OK) MarketHooks.reloadHostAsync()
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = icon,
                title = stringResource(R.string.lbl_market_hide_update),
                subtitle = stringResource(R.string.sub_market_hide_update),
                checked = hideUpdate.checked,
                onChange = { want ->
                    val token = hideUpdate.request(want)
                    Prefs.putGlobalAsync(
                        ctx, MarketHooks.K_HIDE_UPDATE, if (want) 1 else 0
                    ) { result ->
                        if (hideUpdate.settle(token, want, result)) showSaveFailure(appCtx, result)
                        else if (result == Prefs.OK) MarketHooks.reloadHostAsync()
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = icon,
                title = stringResource(R.string.lbl_market_hide_download),
                subtitle = stringResource(R.string.sub_market_hide_download),
                checked = hideDownload.checked,
                onChange = { want ->
                    val token = hideDownload.request(want)
                    Prefs.putGlobalAsync(
                        ctx, MarketHooks.K_HIDE_DOWNLOAD, if (want) 1 else 0
                    ) { result ->
                        if (hideDownload.settle(token, want, result)) showSaveFailure(appCtx, result)
                        else if (result == Prefs.OK) MarketHooks.reloadHostAsync()
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = icon,
                title = stringResource(R.string.lbl_market_hide_home),
                subtitle = stringResource(R.string.sub_market_hide_home),
                checked = hideHome.checked,
                onChange = { want ->
                    val token = hideHome.request(want)
                    Prefs.putGlobalAsync(
                        ctx, MarketHooks.K_HIDE_HOME, if (want) 1 else 0
                    ) { result ->
                        if (hideHome.settle(token, want, result)) showSaveFailure(appCtx, result)
                        else if (result == Prefs.OK) MarketHooks.reloadHostAsync()
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = icon,
                title = stringResource(R.string.lbl_market_allow_region),
                subtitle = stringResource(R.string.sub_market_allow_region),
                checked = allowRegion.checked,
                onChange = { want ->
                    val token = allowRegion.request(want)
                    Prefs.putGlobalAsync(
                        ctx, MarketHooks.K_ALLOW_REGION, if (want) 1 else 0
                    ) { result ->
                        if (allowRegion.settle(token, want, result)) showSaveFailure(appCtx, result)
                        else if (result == Prefs.OK) MarketHooks.reloadHostAsync()
                    }
                },
                showDivider = false
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.market_hide_tip),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
    }
}
