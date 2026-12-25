package com.panl.hook.plugin.tuner

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.itgsa.animation.sharedview.ViewAnimationConfig
import com.itgsa.animation.sharedview.ViewAnimationManager
import com.itgsa.animation.sharedview.ViewAnimationType
import com.panl.hook.plugin.tuner.ui.ControlCentreSection
import com.panl.hook.plugin.tuner.ui.FeatureCompletionSection
import com.panl.hook.plugin.tuner.ui.GallerySection
import com.panl.hook.plugin.tuner.ui.HapticSection
import com.panl.hook.plugin.tuner.ui.HomeSection
import com.panl.hook.plugin.tuner.ui.LangSection
import com.panl.hook.plugin.tuner.ui.LegacyChipSection
import com.panl.hook.plugin.tuner.ui.NavSection
import com.panl.hook.plugin.tuner.ui.PopSection
import com.panl.hook.plugin.tuner.ui.SubPageHeader
import com.panl.hook.plugin.tuner.ui.SystemSoftwareTrimSection
import com.panl.hook.plugin.tuner.ui.SoftwareStoreSection
import com.panl.hook.plugin.tuner.ui.XiaobuAssistantSection
import com.panl.hook.plugin.tuner.ui.captureBounds
import com.panl.hook.plugin.tuner.ui.DesktopSection
import com.panl.pui.PuiGroup
import com.panl.pui.PuiIcon
import com.panl.pui.PuiListRow
import com.panl.pui.PuiNavContentPadding
import com.panl.pui.PuiTheme
import com.panl.pui.puiProgressiveTopBlur
import com.panl.hook.plugin.tuner.ui.MiscSection
import com.panl.pui.rememberStatusBarHeight

/**
 * 子页容器：系统界面 / 流体云 / 全面屏手势 / 控制中心 / 相机 共用。
 *
 * 用独立 Activity 而不是 Compose 内部路由，是因为「设置 → 关于」那套一镜到底
 * 是 SharedViewKit 的 Activity 级转场，只有 startActivity + ActivityOptions 才能复现，
 * 在 Compose 里仿写始终对不上。
 */
class SubPageActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val page = intent.getStringExtra(EXTRA_PAGE) ?: PAGE_SYSUI
        setContent {
            PuiTheme {
                SubPageBody(
                    page = page,
                    onBack = { backWithAnimation() },
                    onOpen = { target, rect -> openChild(target, rect) }
                )
            }
        }
    }

    /** 进下一层：同样走一镜到底，起点是刚点的那一行。 */
    private fun openChild(target: String, rect: Rect?) {
        if (rect == null) {
            startActivity(android.content.Intent(this, SubPageActivity::class.java)
                .putExtra(EXTRA_PAGE, target))
            return
        }
        SharedViewNav.open(
            this,
            SubPageActivity::class.java,
            rect,
            18f * resources.displayMetrics.density
        ) { putExtra(EXTRA_PAGE, target) }
    }

    private fun backWithAnimation() {
        try {
            val cfg = ViewAnimationConfig().setBackAnimType(ViewAnimationType.VIEW_ANIM_FADE_OUT)
            ViewAnimationManager.overrideViewAnimationTransition(this, cfg.toBundle())
        } catch (t: Throwable) {
            // 设备不支持就用系统默认
        }
        finish()
    }

    companion object {
        const val EXTRA_PAGE = "page"
        const val PAGE_SYSUI = "sysui"
        const val PAGE_FLUID = "fluid"
        const val PAGE_GESTURE = "gesture"
        const val PAGE_CC = "cc"
        const val PAGE_CAMERA = "camera"
        const val PAGE_GALLERY = "gallery"
        const val PAGE_DESKTOP = "desktop"
        const val PAGE_MISC = "misc"
        const val PAGE_LANG = "lang"
        const val PAGE_HAPTIC = "haptic"
    const val PAGE_LEGACY = "legacy"
    const val PAGE_FEATURE = "feature"
    const val PAGE_SYSTEM_TRIM = "system_trim"
    const val PAGE_MARKET_CLEAN = "market_clean"
    const val PAGE_XIAOBU_CLEAN = "xiaobu_clean"
    }
}

@Composable
private fun SubPageBody(
    page: String,
    onBack: () -> Unit,
    onOpen: (String, Rect?) -> Unit
) {
    val statusH = rememberStatusBarHeight()
    val title = when (page) {
        SubPageActivity.PAGE_FLUID -> stringResource(R.string.entry_fluid)
        SubPageActivity.PAGE_GESTURE -> stringResource(R.string.entry_gesture)
        SubPageActivity.PAGE_CC -> stringResource(R.string.entry_cc)
        SubPageActivity.PAGE_CAMERA -> stringResource(R.string.entry_camera)
        SubPageActivity.PAGE_GALLERY -> stringResource(R.string.entry_gallery)
        SubPageActivity.PAGE_DESKTOP -> stringResource(R.string.entry_desktop)
        SubPageActivity.PAGE_MISC -> stringResource(R.string.entry_misc)
        SubPageActivity.PAGE_LANG -> stringResource(R.string.entry_lang)
        SubPageActivity.PAGE_HAPTIC -> stringResource(R.string.entry_haptic)
            SubPageActivity.PAGE_LEGACY -> stringResource(R.string.entry_oldchip)
            SubPageActivity.PAGE_FEATURE -> stringResource(R.string.entry_feature_completion)
            SubPageActivity.PAGE_SYSTEM_TRIM -> stringResource(R.string.entry_system_software_trim)
            SubPageActivity.PAGE_MARKET_CLEAN -> stringResource(R.string.entry_software_store)
            SubPageActivity.PAGE_XIAOBU_CLEAN -> stringResource(R.string.entry_xiaobu_assistant)
        else -> stringResource(R.string.entry_sysui)
    }
    BackHandler { onBack() }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .puiProgressiveTopBlur(height = statusH + 6.dp),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = statusH + 20.dp,
            bottom = PuiNavContentPadding
        )
    ) {
        item { SubPageHeader(title, onBack) }

        // 状态提示放在标题下方，跟着内容一起滚。
        // 多语言这类页面跟 hook 无关；旧芯片专场与特性补全保持简洁，不显示作用域横幅。
        if (page != SubPageActivity.PAGE_LANG
            && page != SubPageActivity.PAGE_LEGACY
            && page != SubPageActivity.PAGE_FEATURE
            && page != SubPageActivity.PAGE_SYSTEM_TRIM
            && page != SubPageActivity.PAGE_MARKET_CLEAN) {
            item { com.panl.hook.plugin.tuner.ui.ScopeBanner(page, inline = true) }
        }
        when (page) {
            SubPageActivity.PAGE_SYSUI -> item {
                Spacer(Modifier.height(6.dp))
                SysUiEntries(onOpen)
            }
            SubPageActivity.PAGE_FLUID -> item {
                Spacer(Modifier.height(6.dp))
                HomeSection()
            }
            SubPageActivity.PAGE_GESTURE -> item {
                Spacer(Modifier.height(6.dp))
                NavSection()
            }
            SubPageActivity.PAGE_CC -> item {
                Spacer(Modifier.height(6.dp))
                ControlCentreSection()
            }
            SubPageActivity.PAGE_DESKTOP -> item {
                Spacer(Modifier.height(6.dp))
                DesktopSection()
            }
            SubPageActivity.PAGE_MISC -> item {
                Spacer(Modifier.height(6.dp))
                MiscSection()
            }
            SubPageActivity.PAGE_GALLERY -> item {
                Spacer(Modifier.height(6.dp))
                GallerySection()
            }
            SubPageActivity.PAGE_LANG -> item {
                Spacer(Modifier.height(6.dp))
                LangSection()
            }
            SubPageActivity.PAGE_HAPTIC -> item {
                Spacer(Modifier.height(6.dp))
                HapticSection()
            }
            SubPageActivity.PAGE_LEGACY -> item {
                Spacer(Modifier.height(6.dp))
                LegacyChipSection()
            }
            SubPageActivity.PAGE_FEATURE -> item {
                Spacer(Modifier.height(6.dp))
                FeatureCompletionSection()
            }
            SubPageActivity.PAGE_SYSTEM_TRIM -> item {
                Spacer(Modifier.height(6.dp))
                SystemSoftwareTrimSection(onOpen)
            }
            SubPageActivity.PAGE_MARKET_CLEAN -> item {
                Spacer(Modifier.height(6.dp))
                SoftwareStoreSection()
            }
            SubPageActivity.PAGE_XIAOBU_CLEAN -> item {
                Spacer(Modifier.height(6.dp))
                XiaobuAssistantSection()
            }
            else -> item {
                Spacer(Modifier.height(4.dp))
                PopSection()
            }
        }
    }
}

/** 系统界面的三个入口（再往下一层还是新开一个 SubPageActivity）。 */
@Composable
private fun SysUiEntries(onOpen: (String, Rect?) -> Unit) {
    var fluidRect by remember { mutableStateOf<Rect?>(null) }
    var gestureRect by remember { mutableStateOf<Rect?>(null) }
    var ccRect by remember { mutableStateOf<Rect?>(null) }
    PuiGroup(title = null) {
        PuiListRow(
            icon = null,
            vector = com.panl.pui.PuiBrush4,
            title = stringResource(R.string.entry_fluid),
            subtitle = stringResource(R.string.sub_entry_fluid),
            showDivider = true,
            showChevron = true,
            modifier = Modifier.captureBounds { fluidRect = it },
            onClick = { onOpen(SubPageActivity.PAGE_FLUID, fluidRect) }
        )
        PuiListRow(
            icon = null,
            vector = com.panl.pui.PuiRowVertical,
            title = stringResource(R.string.entry_gesture),
            subtitle = stringResource(R.string.sub_entry_gesture),
            showDivider = true,
            showChevron = true,
            modifier = Modifier.captureBounds { gestureRect = it },
            onClick = { onOpen(SubPageActivity.PAGE_GESTURE, gestureRect) }
        )
        PuiListRow(
            icon = PuiIcon.Grid,
            title = stringResource(R.string.entry_cc),
            subtitle = stringResource(R.string.sub_entry_cc),
            showDivider = false,
            showChevron = true,
            modifier = Modifier.captureBounds { ccRect = it },
            onClick = { onOpen(SubPageActivity.PAGE_CC, ccRect) }
        )
    }
}
