package com.panl.hook.plugin.tuner

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.panl.pui.puiRealtimeBlur
import com.panl.hook.plugin.tuner.ui.FeaturesScreen
import com.panl.hook.plugin.tuner.ui.SettingsScreen
import com.panl.pui.PuiBarMetrics
import com.panl.pui.PuiFloatingNavBar
import com.panl.pui.PuiHaptics
import com.panl.pui.PuiIcon
import com.panl.pui.PuiTheme
import com.panl.pui.PuiTopFade
import com.panl.pui.navBackdropSource
import com.panl.pui.puiProgressiveTopBlur
import com.panl.pui.rememberNavBackdrop
import com.panl.pui.rememberNavigationBarHeight
import com.panl.pui.rememberPuiTopBlurHeight

// 走字符串资源，切语言时才能跟着变
private val NAV_LABEL_RES = listOf(R.string.nav_features, R.string.nav_settings)
private val NAV_ICONS = listOf(PuiIcon.Home, PuiIcon.Element)
private val NAV_VECTORS = listOf(com.panl.pui.PuiLayer, com.panl.pui.PuiSetting2)

private var appliedLangAtCreate: String? = UNSET

private const val UNSET = "<unset>"

class MainActivity : ComponentActivity() {

    override fun onResume() {
        super.onResume()
        // 语言可能在子页里改过；回到这里时资源还是旧的，重建一次
        val now = com.panl.hook.plugin.tuner.ui.currentLangTag(this)
        if (appliedLangAtCreate != UNSET && now != appliedLangAtCreate) {
            appliedLangAtCreate = now
            recreate()
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // 写入权限与首次默认值（都不占 UI 线程）：
        // 1) 每次重装后 WRITE_SECURE_SETTINGS 会被重置为拒绝，写设置会失败（表现为开关点了又弹回去）。
        //    启动时在后台尝试用 root 补一次：只试一次、单次 su 3s 硬超时、失败 20s 内不再走 root；
        //    补权限在独立线程，不会堵住设置写入。
        // 2) 权限尝试结束后再跑 FirstRun（避免启动时两条线程同时弹 su 授权）。
        //    首次安装只把「缺失」的开关补 0，全部回读成功才写 fct_first_run_done；
        //    失败不落标记、下次启动重试。初始化失败时明确提示用户，不再静默。
        val appCtx = applicationContext
        Prefs.ensurePermissionAsync(this) {
            // 已开启穿戴桥接的旧版本升级后没有 root 脚本，打开模块时补装/同步一次。
            WatchRecoveryScript.sync(
                appCtx,
                Prefs.getInt(appCtx, Const.K_DEVICE_SPACE_WATCH_BRIDGE, 0) != 0
            )
            com.panl.hook.plugin.tuner.FirstRun.applyAsync(this) { r ->
                if (r != Prefs.OK) {
                    Toast.makeText(appCtx, Prefs.messageRes(r), Toast.LENGTH_LONG).show()
                }
            }
        }
        // 打开 App 时把当前 DPI 留档（供开机恢复）
        runCatching { com.panl.hook.plugin.tuner.panorama.DensityKeeper.apply(this) }
        appliedLangAtCreate = com.panl.hook.plugin.tuner.ui.currentLangTag(this)
        enableEdgeToEdge()
        // 4D 振感：先探测线性马达支持的振动原语，再把 PUI 的触感接到它上面
        Haptics.init(this)
        PuiHaptics.engine = { type ->
            val kind = when (type) {
                PuiHaptics.TICK -> Haptics.Kind.TICK
                PuiHaptics.SELECT -> Haptics.Kind.SELECT
                PuiHaptics.TOGGLE_ON -> Haptics.Kind.TOGGLE_ON
                PuiHaptics.TOGGLE_OFF -> Haptics.Kind.TOGGLE_OFF
                PuiHaptics.CONFIRM -> Haptics.Kind.CONFIRM
                PuiHaptics.HEAVY -> Haptics.Kind.HEAVY
                else -> null
            }
            kind != null && Haptics.play(kind)
        }
        setContent {
            PuiTheme {
                val blur by androidx.compose.animation.core.animateFloatAsState(
                    targetValue = if (com.panl.pui.PuiDialogBlurState.open) 1f else 0f,
                    animationSpec = androidx.compose.animation.core.tween(180),
                    label = "dialog-blur"
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .puiRealtimeBlur({ blur }, 10.dp)
                ) {
                    App()
                }
            }
        }
    }
}

@Composable
private fun App() {
    var page by remember { mutableIntStateOf(0) }
    BackHandler(enabled = page != 0) { page = 0 }

    val backdrop = rememberNavBackdrop()
    val navBarH = rememberNavigationBarHeight()
    val blurH = rememberPuiTopBlurHeight(extra = 6.dp)

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val itemWidth = minOf(
            PuiBarMetrics.itemWidth,
            (maxWidth - 24.dp * 2 - PuiBarMetrics.padding * 2) / NAV_LABEL_RES.size
        )

        Box(
            Modifier
                .fillMaxSize()
                .navBackdropSource(backdrop)
                .puiProgressiveTopBlur(
                    height = blurH,
                    maxRadius = 28.dp,
                    backdrop = backdrop
                )
        ) {
            com.panl.hook.plugin.tuner.ui.SeamlessSwitch(
                target = page,
                depth = { 0 },
                slide = false,
                modifier = androidx.compose.ui.Modifier.fillMaxSize()
            ) { p ->
                when (p) {
                    0 -> FeaturesScreen()
                    else -> SettingsScreen()
                }
            }
        }

        PuiTopFade(blurH)

        PuiFloatingNavBar(
            items = NAV_LABEL_RES.map { stringResource(it) },
            selectedIndex = page,
            onSelect = { i ->
                // 真的切页才震，点当前页不响
                if (i != page) {
                    PuiHaptics.fire(PuiHaptics.SELECT)
                }
                page = i
            },
            // 和 PUIDemo 一致：选中项带托盘高亮（透镜）
            showLens = true,
            backdrop = null,
            iconContent = { index, tint ->
                androidx.compose.foundation.Image(
                    imageVector = NAV_VECTORS[index.coerceIn(0, NAV_VECTORS.lastIndex)],
                    contentDescription = null,
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint),
                    modifier = Modifier.size(24.dp)
                )
            },
            itemWidth = itemWidth,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = PuiBarMetrics.bottomMargin + navBarH)
        )
    }
}
