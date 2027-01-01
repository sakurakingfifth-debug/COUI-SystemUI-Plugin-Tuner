package com.panl.hook.plugin.tuner.ui

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.vectorResource
import com.panl.hook.plugin.tuner.AboutActivity
import com.panl.hook.plugin.tuner.Const
import com.panl.hook.plugin.tuner.Haptics
import com.panl.hook.plugin.tuner.Prefs
import com.panl.hook.plugin.tuner.R
import com.panl.hook.plugin.tuner.SharedViewNav
import com.panl.hook.plugin.tuner.SubPageActivity
import com.panl.pui.PuiBrush4
import com.panl.pui.PuiDrop
import com.panl.pui.PuiGroup
import com.panl.pui.PuiIcon
import com.panl.pui.PuiNavContentPadding
import com.panl.pui.PuiPageTitle
import com.panl.pui.PuiProgressDialog
import com.panl.pui.PuiSearchBar
import com.panl.pui.PuiSegmentedControl
import com.panl.pui.PuiSliderRow
import com.panl.pui.PuiSwitchRow
import com.panl.pui.rememberStatusBarHeight
import kotlin.math.roundToInt

private const val K_ALPHA = "backstyle_pill_alpha"
private const val K_HEIGHT = "backstyle_pill_height"
private const val K_WIDTH = "backstyle_pill_width"
private const val K_BLUR_ON = "backstyle_pill_blur_on"
private const val K_BLUR = "backstyle_pill_blur"
private const val K_SIDEBAR = "backstyle_pill_sidebar"
private const val K_SIDEBAR_MS = "backstyle_pill_sidebar_ms"
private const val K_POP_CAMERA = "fct_pop_camera"
private const val K_POP_GALLERY = "fct_pop_gallery"
private const val K_POP_MS = "fct_pop_ms"
private const val K_GAL_SEC = "fct_gallery_sec"
private const val K_GAL_DETAIL_CARD = "fct_gallery_detail_card"
private const val K_GAL_DETAIL_BLUR = "fct_gallery_detail_blur"
private const val K_GAL_DETAIL_BLUR_LEVEL = "fct_gallery_detail_blur_level"
private const val K_GAL_DETAIL_BLUR_TRANSPARENCY = "fct_gallery_detail_blur_transparency"

/** 单个设置开关的待确认状态：先展示用户意图，落盘失败时回到最近一次确认值。 */
internal class PrefToggleState(initial: Boolean) {
    var checked by mutableStateOf(initial)
    private var confirmed = initial
    private var generation = 0

    fun request(value: Boolean): Int {
        checked = value
        return ++generation
    }

    fun isLatest(token: Int): Boolean = token == generation

    /** 返回 true 表示本次是最后一次意图且保存失败，调用方应提示并已自动回滚。 */
    fun settle(token: Int, value: Boolean, result: Int): Boolean {
        if (result == Prefs.OK) {
            confirmed = value
            return false
        }
        if (token != generation) return false
        checked = confirmed
        return true
    }
}

internal fun showSaveFailure(appCtx: Context, result: Int) {
    Toast.makeText(appCtx, Prefs.messageRes(result), Toast.LENGTH_SHORT).show()
}

/**
 * 功能页：原来三个页面（透明样式 / 返回胶囊 / 实况照片）合并成一页，
 * 顶部用分段控件切换，搜索仍然跨三组生效。
 */
@Composable
fun FeaturesScreen() {
    val ctx = LocalContext.current
    val act = ctx as? android.app.Activity
    // 子页现在都是独立 Activity，进去用 SharedViewKit 的一镜到底（和「关于」同一套）
    FeatureLanding(onOpen = { target, rect ->
        if (act == null) return@FeatureLanding
        if (rect != null) {
            SharedViewNav.open(act, SubPageActivity::class.java, rect, 18f * ctx.resources.displayMetrics.density) {
                putExtra(SubPageActivity.EXTRA_PAGE, target)
            }
        } else {
            // 搜索结果没有「点的是哪一行」这个信息，直接开，不做转场
            act.startActivity(
                android.content.Intent(act, SubPageActivity::class.java)
                    .putExtra(SubPageActivity.EXTRA_PAGE, target)
            )
        }
    })
}

/* ---------------- 分类入口 ---------------- */

@Composable
private fun FeatureLanding(onOpen: (String, android.graphics.Rect?) -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    val statusH = rememberStatusBarHeight()

    data class Entry(val route: String, val title: String, val keys: String)

    val index = remember(ctx) {
        listOf(
            Entry("fluid", ctx.getString(R.string.lbl_transparent), "transparent glass"),
            Entry("fluid", ctx.getString(R.string.lbl_transparency), "opacity alpha"),
            Entry("fluid", ctx.getString(R.string.lbl_card_bg), "card background color"),
            Entry("gesture", ctx.getString(R.string.lbl_pill_alpha), "pill opacity"),
            Entry("gesture", ctx.getString(R.string.lbl_pill_height), "height size"),
            Entry("gesture", ctx.getString(R.string.lbl_pill_width), "width size"),
            Entry("gesture", ctx.getString(R.string.lbl_blur_on), "blur"),
            Entry("gesture", ctx.getString(R.string.lbl_blur_depth), "blur radius depth"),
            Entry("gesture", ctx.getString(R.string.lbl_sidebar), "sidebar gesture"),
            Entry("gesture", ctx.getString(R.string.lbl_sidebar_ms), "duration ms"),
            Entry("gesture", ctx.getString(R.string.lbl_back_capsule), "back gesture capsule"),
            Entry("camera", ctx.getString(R.string.lbl_pop_camera), "camera pop"),
            Entry("camera", ctx.getString(R.string.lbl_pop_gallery), "gallery album"),
            Entry("camera", ctx.getString(R.string.lbl_pop_ms), "live duration ms"),
            Entry("camera", ctx.getString(R.string.lbl_camera_palette), "master palette camera 调色盘 大师模式 实验"),
            Entry("gallery", ctx.getString(R.string.lbl_pop_gallery), "gallery album export"),
            Entry("haptic", ctx.getString(R.string.entry_haptic), "vibration haptic motor 振感 振动 强度"),
            Entry("gesture_more", ctx.getString(R.string.entry_gesture_more), "gesture four finger bubble 手势 四指 气泡 收拢 张开"),
            Entry("legacy", ctx.getString(R.string.entry_oldchip), "oldchip legacy performance blur 旧芯片 专场 模糊 性能"),
            Entry("feature", ctx.getString(R.string.entry_feature_completion), "feature aod texture 特性补全 全景 息屏 灵感 质感 视效 模糊 暗色 白名单 dark whitelist"),
            Entry("system_trim", ctx.getString(R.string.entry_system_software_trim), "system app trim clean 系统软件精简 精简 系统应用 软件商店"),
            Entry("market_clean", ctx.getString(R.string.entry_software_store), "market store software 软件商店 推荐 广告 探索"),
            Entry("legacy", ctx.getString(R.string.lbl_oldchip_notification_blur_off), "blur notification oldchip 旧芯片 通知界面 模糊"),
            Entry("legacy", ctx.getString(R.string.lbl_oldchip_control_center_blur_off), "blur control center oldchip 旧芯片 控制中心 模糊")
        )
    }
    val hits = remember(query, index) {
        if (query.isBlank()) emptyList()
        else {
            val q = query.trim()
            index.filter {
                it.title.contains(q, ignoreCase = true) || it.keys.contains(q, ignoreCase = true)
            }
        }
    }
    var sysuiRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var cameraRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var galleryRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var desktopRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var hapticRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var gestureMoreRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var legacyRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var featureRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var trimRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var miscRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    val sysuiLabel = stringResource(R.string.entry_sysui)
    val cameraLabel = stringResource(R.string.entry_camera)
    val galleryLabel = stringResource(R.string.entry_gallery)
    val desktopLabel = stringResource(R.string.entry_desktop)
    val fluidLabel = stringResource(R.string.entry_fluid)
    val gestureLabel = stringResource(R.string.entry_gesture)
    val featuresLabel = stringResource(R.string.nav_features)
    val legacyLabel = stringResource(R.string.entry_oldchip)
    val featureLabel = stringResource(R.string.entry_feature_completion)
    val trimLabel = stringResource(R.string.entry_system_software_trim)
    val storeLabel = stringResource(R.string.entry_software_store)
    fun groupOf(route: String): String = when (route) {
        "fluid", "gesture" -> sysuiLabel
        "gallery" -> galleryLabel
        "desktop" -> desktopLabel
        "haptic", "gesture_more" -> featuresLabel
        "legacy" -> legacyLabel
        "feature" -> featureLabel
        "system_trim" -> trimLabel
        "market_clean" -> storeLabel
        else -> cameraLabel
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = statusH + 20.dp,
            bottom = PuiNavContentPadding
        )
    ) {
        item { PuiPageTitle(stringResource(R.string.nav_features)) }

        item {
            PuiSearchBar(
                query = query,
                onQueryChange = { query = it },
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp),
                placeholder = stringResource(R.string.search_hint)
            )
        }

        if (query.isNotBlank()) {
            item {
                Spacer(Modifier.height(16.dp))
                if (hits.isEmpty()) {
                    Text(
                        stringResource(R.string.search_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, top = 8.dp)
                    )
                } else {
                    PuiGroup(title = stringResource(R.string.search_result)) {
                        hits.forEachIndexed { i, e ->
                            com.panl.pui.PuiListRow(
                                icon = PuiIcon.Search,
                                title = e.title,
                                subtitle = stringResource(R.string.search_in, groupOf(e.route)),
                                showDivider = i != hits.lastIndex,
                                showChevron = true,
                                modifier = Modifier.captureBounds { /* 搜索结果不追起点 */ },
                                onClick = { onOpen(e.route, null) }
                            )
                        }
                    }
                }
            }
        } else {
            item {
                Spacer(Modifier.height(16.dp))
                PuiGroup(title = null) {
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.pui.PuiElement4,
                        title = sysuiLabel,
                        subtitle = stringResource(R.string.sub_entry_sysui),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { sysuiRect = it },
                        onClick = { onOpen("sysui", sysuiRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.pui.PuiCameraMini,
                        title = cameraLabel,
                        subtitle = stringResource(R.string.sub_entry_camera),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { cameraRect = it },
                        onClick = { onOpen("camera", cameraRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.pui.PuiGallery,
                        title = galleryLabel,
                        subtitle = stringResource(R.string.sub_entry_gallery),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { galleryRect = it },
                        onClick = { onOpen("gallery", galleryRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.pui.PuiHouse,
                        title = desktopLabel,
                        subtitle = stringResource(R.string.sub_entry_desktop),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { desktopRect = it },
                        onClick = { onOpen("desktop", desktopRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_haptic_vibration),
                        title = stringResource(R.string.entry_haptic),
                        subtitle = stringResource(R.string.sub_entry_haptic),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { hapticRect = it },
                        onClick = { onOpen("haptic", hapticRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_gesture_bubble),
                        title = stringResource(R.string.entry_gesture_more),
                        subtitle = stringResource(R.string.sub_entry_gesture_more),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { gestureMoreRect = it },
                        onClick = { onOpen("gesture_more", gestureMoreRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_oldchip_cpu_charge),
                        title = legacyLabel,
                        subtitle = stringResource(R.string.sub_entry_oldchip),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { legacyRect = it },
                        onClick = { onOpen("legacy", legacyRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(R.drawable.ic_feature_award),
                        title = stringResource(R.string.entry_feature_completion),
                        subtitle = stringResource(R.string.sub_entry_feature_completion),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { featureRect = it },
                        onClick = { onOpen("feature", featureRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.pui.PuiBrush4,
                        title = stringResource(R.string.entry_system_software_trim),
                        subtitle = stringResource(R.string.sub_entry_system_software_trim),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { trimRect = it },
                        onClick = { onOpen("system_trim", trimRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.hook.plugin.tuner.ui.BoxIcon,
                        title = stringResource(R.string.entry_misc),
                        subtitle = stringResource(R.string.sub_entry_misc),
                        showDivider = false,
                        showChevron = true,
                        modifier = Modifier.captureBounds { miscRect = it },
                        onClick = { onOpen("misc", miscRect) }
                    )
                }
            }
        }
    }
}

/* ---------------- 系统界面：再分两个入口 ---------------- */

/** 子页顶部：左箭头 + 大标题。 */
@Composable
internal fun SubPageHeader(title: String, onBack: () -> Unit) {
    androidx.compose.foundation.layout.Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .clickable(onClick = onBack),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            com.panl.pui.PuiIconView(
                PuiIcon.ChevronRight,
                Modifier
                    .size(21.dp)
                    .graphicsLayer { scaleX = -1f }
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/* ---------------- 透明样式 ---------------- */

@Composable
internal fun HomeSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val enabledToggle = remember { PrefToggleState(Prefs.getBool(ctx, Const.K_ENABLED, false)) }
    var transparency by remember {
        mutableIntStateOf(
            (100 - Prefs.getInt(ctx, Const.K_OPACITY, Const.DEF_OPACITY)).coerceIn(0, 100)
        )
    }
    var cardT by remember {
        mutableIntStateOf(
            (100 - Prefs.getInt(ctx, Const.K_CARD_BG, Const.DEF_CARD_BG)).coerceIn(0, 100)
        )
    }

    fun persist() {
        val on = enabledToggle.checked
        Prefs.writeAsync(
            ctx,
            if (on) 100 - transparency else Const.DEF_OPACITY,
            Const.DEF_BLUR,
            Const.DEF_COLOR,
            if (on) 100 - cardT else Const.DEF_CARD_BG,
            on
        )
    }

    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiLampOn,
                title = stringResource(R.string.lbl_transparent),
                subtitle = stringResource(R.string.sub_transparent),
                checked = enabledToggle.checked,
                onChange = { want ->
                    val token = enabledToggle.request(want)
                    Prefs.writeAsync(
                        ctx,
                        if (want) 100 - transparency else Const.DEF_OPACITY,
                        Const.DEF_BLUR,
                        Const.DEF_COLOR,
                        if (want) 100 - cardT else Const.DEF_CARD_BG,
                        want
                    ) { r ->
                        if (enabledToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = PuiIcon.SliderVertical,
                vector = PuiDrop,
                label = stringResource(R.string.lbl_transparency),
                value = transparency,
                enabled = enabledToggle.checked,
                min = 0,
                max = 100,
                suffix = "%",
                step = 1,
                showDivider = true
            ) {
                transparency = it
                Haptics.edgeIf(it, 0, 100)
                persist()
            }
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiCardBg,
                label = stringResource(R.string.lbl_card_bg),
                value = cardT,
                enabled = enabledToggle.checked,
                min = 0,
                max = 100,
                suffix = "%",
                step = 1,
                showDivider = false
            ) {
                cardT = it
                Haptics.edgeIf(it, 0, 100)
                persist()
            }
        }
    }
}

/* ---------------- 返回胶囊 ---------------- */

@Composable
internal fun NavSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val masterToggle = remember { PrefToggleState(Prefs.getGlobalFloat(ctx, "fct_nav_on", 0f) > 0.5f) }
    var alpha by remember {
        mutableIntStateOf(Prefs.getGlobalFloat(ctx, K_ALPHA, 100f).roundToInt().coerceIn(0, 100))
    }
    var heightPct by remember {
        mutableIntStateOf(
            (Prefs.getGlobalFloat(ctx, K_HEIGHT, 3.6f) * 100).roundToInt().coerceIn(150, 700)
        )
    }
    var widthPct by remember {
        mutableIntStateOf(
            (Prefs.getGlobalFloat(ctx, K_WIDTH, 0.68f) * 100).roundToInt().coerceIn(30, 120)
        )
    }
    val blurToggle = remember { PrefToggleState(Prefs.getGlobalFloat(ctx, K_BLUR_ON, 0f) > 0.5f) }
    var blur by remember {
        mutableIntStateOf(Prefs.getGlobalFloat(ctx, K_BLUR, 30f).roundToInt().coerceIn(30, 80))
    }
    val sidebarToggle = remember { PrefToggleState(Prefs.getGlobalFloat(ctx, K_SIDEBAR, 0f) > 0.5f) }
    var sidebarMs by remember {
        mutableIntStateOf(
            Prefs.getGlobalFloat(ctx, K_SIDEBAR_MS, 5000f).roundToInt().coerceIn(0, 15000)
        )
    }

    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_nav_master),
                subtitle = stringResource(R.string.sub_nav_master),
                checked = masterToggle.checked,
                onChange = { want ->
                    val token = masterToggle.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_nav_on", if (want) 1 else 0) { r ->
                        if (masterToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = false
            )
        }
        Spacer(Modifier.height(20.dp))
        PuiGroup(title = stringResource(R.string.grp_capsule)) {
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiLampOn,
                label = stringResource(R.string.lbl_pill_alpha),
                value = alpha,
                enabled = masterToggle.checked,
                min = 0,
                max = 100,
                suffix = "%",
                step = 1,
                showDivider = false
            ) {
                alpha = it
                Haptics.edgeIf(it, 0, 100)
                Prefs.putGlobalFloatAsync(ctx, K_ALPHA, it.toFloat())
            }
        }

        Spacer(Modifier.height(20.dp))
        PuiGroup(title = stringResource(R.string.grp_size)) {
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiSliderVertical,
                label = stringResource(R.string.lbl_pill_height),
                value = heightPct,
                enabled = masterToggle.checked,
                min = 150,
                max = 700,
                suffix = "%",
                step = 5,
                showDivider = true
            ) {
                heightPct = it
                Haptics.edgeIf(it, 150, 700)
                Prefs.putGlobalFloatAsync(ctx, K_HEIGHT, it / 100f)
            }
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiSliderHorizontal,
                label = stringResource(R.string.lbl_pill_width),
                value = widthPct,
                enabled = masterToggle.checked,
                min = 30,
                max = 120,
                suffix = "%",
                step = 1,
                showDivider = false
            ) {
                widthPct = it
                Haptics.edgeIf(it, 30, 120)
                Prefs.putGlobalFloatAsync(ctx, K_WIDTH, it / 100f)
            }
        }

        Spacer(Modifier.height(20.dp))
        PuiGroup(title = stringResource(R.string.grp_pill_blur)) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiBlur,
                title = stringResource(R.string.lbl_blur_on),
                subtitle = stringResource(R.string.desc_blur_on),
                checked = blurToggle.checked,
                enabled = masterToggle.checked,
                onChange = { want ->
                    val token = blurToggle.request(want)
                    Prefs.putGlobalFloatAsync(ctx, K_BLUR_ON, if (want) 1f else 0f) { r ->
                        if (blurToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                label = stringResource(R.string.lbl_blur_depth),
                value = blur,
                enabled = masterToggle.checked && blurToggle.checked,
                min = 30,
                max = 80,
                suffix = "px",
                step = 1,
                showDivider = false
            ) {
                blur = it
                Haptics.edgeIf(it, 30, 80)
                Prefs.putGlobalFloatAsync(ctx, K_BLUR, it.toFloat())
            }
        }

        Spacer(Modifier.height(20.dp))
        PuiGroup(title = stringResource(R.string.grp_gesture)) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiKanban,
                title = stringResource(R.string.lbl_sidebar),
                subtitle = stringResource(R.string.desc_sidebar),
                checked = sidebarToggle.checked,
                enabled = masterToggle.checked,
                onChange = { want ->
                    val token = sidebarToggle.request(want)
                    Prefs.putGlobalFloatAsync(ctx, K_SIDEBAR, if (want) 1f else 0f) { r ->
                        if (sidebarToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                label = stringResource(R.string.lbl_sidebar_ms),
                value = sidebarMs,
                enabled = sidebarToggle.checked,
                min = 0,
                max = 15000,
                suffix = "ms",
                step = 50,
                showDivider = false
            ) {
                sidebarMs = it
                Haptics.edgeIf(it, 0, 15000)
                Prefs.putGlobalFloatAsync(ctx, K_SIDEBAR_MS, it.toFloat())
            }
        }
    }
}

/* ---------------- 实况照片 ---------------- */

@Composable
internal fun PopSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val cameraToggle = remember { PrefToggleState(Prefs.getBool(ctx, K_POP_CAMERA, false)) }
    val paletteToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, Const.K_CAMERA_PALETTE, Const.DEF_CAMERA_PALETTE != 0))
    }
    // 滑块用 0.1 秒为单位（5 = 0.5s，300 = 30s）
    var tenths by remember {
        // 旧值可能不是 0.5 的整数倍（比如 17.9），进页面时先吸附一次
        mutableIntStateOf((((Prefs.getInt(ctx, K_POP_MS, 6000) / 100) + 2) / 5 * 5).coerceIn(5, 300))
    }

    Column {
        // 应用范围 + 时长合并成一张卡（和「系统桌面」一致）
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiCameraMini,
                title = stringResource(R.string.lbl_pop_camera),
                subtitle = stringResource(R.string.sub_pop_camera),
                checked = cameraToggle.checked,
                onChange = { want ->
                    val token = cameraToggle.request(want)
                    Prefs.putGlobalAsync(ctx, K_POP_CAMERA, if (want) 1 else 0) { r ->
                        if (cameraToggle.settle(token, want, r)) {
                            showSaveFailure(appCtx, r)
                        } else if (want && cameraToggle.isLatest(token)) {
                            Toast.makeText(ctx, R.string.camera_restart_needed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiClock,
                label = stringResource(R.string.lbl_pop_ms),
                value = tenths,
                enabled = cameraToggle.checked,
                min = 5,
                max = 300,
                step = 5,
                suffix = "s",
                showDivider = false,
                format = { String.format(java.util.Locale.ROOT, "%.1f 秒", it / 10f) }
            ) {
                tenths = it
                Haptics.edgeIf(it, 5, 300)
                // 钩子读的是毫秒，这里换算后再写
                Prefs.putGlobalAsync(ctx, K_POP_MS, it * 100)
            }
        }
        Spacer(Modifier.height(20.dp))
        PuiGroup(title = stringResource(R.string.grp_camera_experiment)) {
            PuiSwitchRow(
                icon = null,
                vector = PuiBrush4,
                title = stringResource(R.string.lbl_camera_palette),
                subtitle = stringResource(R.string.sub_camera_palette),
                checked = paletteToggle.checked,
                onChange = { want ->
                    val token = paletteToggle.request(want)
                    Prefs.putGlobalAsync(ctx, Const.K_CAMERA_PALETTE, if (want) 1 else 0) { r ->
                        if (paletteToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = false
            )
        }
    }
}

/* ---------------- 设置 ---------------- */

@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val statusH = rememberStatusBarHeight()
    val act = ctx as? android.app.Activity
    var langRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    val reoptimizeTargets = remember(ctx) {
        scopeCompilePackages(ctx).joinToString("、") { scopeAppLabel(it) }
    }
    // 子页都是独立 Activity，进「多语言」走和「关于」同一套转场
    val openPage: (String, android.graphics.Rect?) -> Unit = { page, rect ->
        if (act != null) {
            if (rect != null) {
                SharedViewNav.open(
                    act, SubPageActivity::class.java, rect,
                    18f * ctx.resources.displayMetrics.density
                ) { putExtra(SubPageActivity.EXTRA_PAGE, page) }
            } else {
                act.startActivity(
                    android.content.Intent(act, SubPageActivity::class.java)
                        .putExtra(SubPageActivity.EXTRA_PAGE, page)
                )
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = statusH + 20.dp,
            bottom = PuiNavContentPadding
        )
    ) {
        item { PuiPageTitle(stringResource(R.string.nav_settings)) }

        item {
            Spacer(Modifier.height(20.dp))
            var aboutRect by remember { mutableStateOf(Rect.Zero) }
            val density = LocalDensity.current
            Box(
                Modifier.onGloballyPositioned { coords -> aboutRect = coords.boundsInWindow() }
            ) {
                PuiGroup(title = null) {
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.pui.PuiLanguageCircle,
                        title = stringResource(R.string.entry_lang),
                        subtitle = com.panl.hook.plugin.tuner.ui.LANG_OPTIONS.firstOrNull {
                            it.tag != null && it.tag.equals(
                                com.panl.hook.plugin.tuner.ui.currentLangTag(ctx), ignoreCase = true
                            )
                        }?.label ?: stringResource(R.string.lang_follow),
                        showDivider = true,
                        showChevron = true,
                        modifier = Modifier.captureBounds { langRect = it },
                        onClick = { openPage("lang", langRect) }
                    )
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = com.panl.pui.PuiInformation,
                        title = stringResource(R.string.lbl_about),
                        subtitle = stringResource(R.string.sub_about),
                        showChevron = true,
                        showDivider = false,
                        onClick = {
                            val act = ctx as? Activity
                            if (act != null) {
                                val r = 16f * density.density
                                val rect = android.graphics.Rect(
                                    aboutRect.left.toInt(),
                                    aboutRect.top.toInt(),
                                    aboutRect.right.toInt(),
                                    aboutRect.bottom.toInt()
                                )
                                SharedViewNav.open(act, AboutActivity::class.java, rect, r)
                            }
                        }
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(20.dp))
            var creditsRect by remember { mutableStateOf(Rect.Zero) }
            val creditDensity = LocalDensity.current
            Box(
                Modifier.onGloballyPositioned { coords -> creditsRect = coords.boundsInWindow() }
            ) {
            PuiGroup(title = null) {
                com.panl.pui.PuiListRow(
                    icon = null,
                    vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(
                        com.panl.hook.plugin.tuner.R.drawable.ic_coffee
                    ),
                    title = stringResource(R.string.lbl_credits),
                    subtitle = stringResource(R.string.sub_credits),
                    showChevron = true,
                    showDivider = false,
                    onClick = {
                        val act = ctx as? Activity
                        if (act != null) {
                            val r = 16f * creditDensity.density
                            SharedViewNav.open(
                                act,
                                com.panl.hook.plugin.tuner.CreditsActivity::class.java,
                                android.graphics.Rect(
                                    creditsRect.left.toInt(),
                                    creditsRect.top.toInt(),
                                    creditsRect.right.toInt(),
                                    creditsRect.bottom.toInt()
                                ),
                                r
                            )
                        }
                    }
                )
            }
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            var updateRect by remember { mutableStateOf(Rect.Zero) }
            val updateDensity = LocalDensity.current
            Box(
                Modifier.onGloballyPositioned { coords -> updateRect = coords.boundsInWindow() }
            ) {
                PuiGroup(title = null) {
                    com.panl.pui.PuiListRow(
                        icon = null,
                        vector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(
                        com.panl.hook.plugin.tuner.R.drawable.ic_arrow_up
                    ),
                        title = stringResource(R.string.lbl_update),
                        subtitle = stringResource(R.string.sub_update),
                        showChevron = true,
                        showDivider = false,
                        onClick = {
                            val act = ctx as? Activity
                            if (act != null) {
                                SharedViewNav.open(
                                    act,
                                    com.panl.hook.plugin.tuner.UpdateActivity::class.java,
                                    android.graphics.Rect(
                                        updateRect.left.toInt(),
                                        updateRect.top.toInt(),
                                        updateRect.right.toInt(),
                                        updateRect.bottom.toInt()
                                    ),
                                    16f * updateDensity.density
                                )
                            }
                        }
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(20.dp))
            var confirmReopt by remember { mutableStateOf(false) }
            var reoptRunning by remember { mutableStateOf(false) }
            var reoptProgress by remember { mutableStateOf(0f) }
            var reoptStage by remember { mutableStateOf("") }
            var confirmReset by remember { mutableStateOf(false) }
            var confirmSoft by remember { mutableStateOf(false) }
            var confirmReboot by remember { mutableStateOf(false) }
            if (confirmSoft) {
                com.panl.pui.PuiDialog(
                    title = stringResource(R.string.soft_reboot_title),
                    text = stringResource(R.string.soft_reboot_msg),
                    onDismiss = { confirmSoft = false },
                    confirmText = stringResource(R.string.confirm),
                    dismissText = stringResource(R.string.cancel),
                    onConfirm = { suExec("stop; sleep 1; start") }
                )
            }
            if (confirmReboot) {
                com.panl.pui.PuiDialog(
                    title = stringResource(R.string.reboot_title),
                    text = stringResource(R.string.reboot_msg),
                    onDismiss = { confirmReboot = false },
                    confirmText = stringResource(R.string.confirm),
                    dismissText = stringResource(R.string.cancel),
                    onConfirm = { suExec("svc power reboot") }
                )
            }
            if (confirmReopt) {
                com.panl.pui.PuiDialog(
                    title = stringResource(R.string.reoptimize_confirm_title),
                    text = stringResource(R.string.reoptimize_confirm_msg, reoptimizeTargets),
                    onDismiss = { confirmReopt = false },
                    confirmText = stringResource(R.string.confirm),
                    dismissText = stringResource(R.string.cancel),
                    onConfirm = {
                        reoptProgress = 0f
                        reoptStage = "准备重新优化…"
                        reoptRunning = true
                        reoptimizeScopes(
                            ctx,
                            onProgress = { progress, stage ->
                                reoptProgress = progress
                                reoptStage = stage
                            },
                            onFinished = { reoptRunning = false }
                        )
                    }
                )
            }
            if (reoptRunning) {
                PuiProgressDialog(
                    title = stringResource(R.string.reoptimizing),
                    text = reoptStage,
                    progress = reoptProgress
                )
            }
            if (confirmReset) {
                com.panl.pui.PuiDialog(
                    title = stringResource(R.string.reset_confirm_title),
                    text = stringResource(R.string.reset_confirm_msg),
                    onDismiss = { confirmReset = false },
                    confirmText = stringResource(R.string.confirm),
                    dismissText = stringResource(R.string.cancel),
                    onConfirm = {
                        Haptics.play(Haptics.Kind.HEAVY)
                        Prefs.writeAsync(
                            ctx, Const.DEF_OPACITY, Const.DEF_BLUR,
                            Const.DEF_COLOR, Const.DEF_CARD_BG, false
                        )
                    }
                )
            }
            PuiGroup(title = null) {
                Spacer(Modifier.height(14.dp))

                androidx.compose.material3.FilledTonalButton(
                    onClick = { confirmReset = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.btn_reset))
                }
                Spacer(Modifier.height(4.dp))
                androidx.compose.material3.Button(
                    onClick = { confirmReopt = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.btn_reoptimize))
                }
                Spacer(Modifier.height(4.dp))
                androidx.compose.material3.FilledTonalButton(
                    onClick = { confirmSoft = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                        containerColor = androidx.compose.ui.graphics.Color(0xFF5C4416),
                        contentColor = androidx.compose.ui.graphics.Color(0xFFFFC46B)
                    )
                ) {
                    Text(stringResource(R.string.btn_soft_reboot))
                }
                Spacer(Modifier.height(4.dp))
                androidx.compose.material3.FilledTonalButton(
                    onClick = { confirmReboot = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                        containerColor = androidx.compose.ui.graphics.Color(0xFF5A1F22),
                        contentColor = androidx.compose.ui.graphics.Color(0xFFFF9B9B)
                    )
                ) {
                    Text(stringResource(R.string.btn_reboot))
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/**
 * 等价于 LSPosed 里对每个作用域应用点「重新优化」：
 * 先 force-stop，再用 speed 模式重编译（LSPosed 会在 dexopt 时把模块重新织入），
 * 最后让进程自然重启。
 */
/** 用 root 执行一条命令（软重启 / 整机重启）。 */
internal fun suExec(cmd: String) {
    Thread {
        runCatching { Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)) }
    }.start()
}

internal fun reoptimizeScopes(
    ctx: android.content.Context,
    onProgress: (Float, String) -> Unit,
    onFinished: () -> Unit
) {
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    Thread {
        var ok = false
        val compilePackages = scopeCompilePackages(ctx)
        val restartPackages = scopedRestartPackages(ctx)
        val totalSteps = compilePackages.size + restartPackages.size
        var step = 0
        fun report(stage: String) {
            val progress = step.toFloat() / totalSteps
            main.post { onProgress(progress, stage) }
        }
        report("准备重新优化…")
        // 「android」= system_server，全景虚拟屏的 hook 就装在这里；
        // 不重新编译它，LSPosed 不会把模块织进去，功能表现为完全没效果
        for ((index, pkg) in compilePackages.withIndex()) {
            report("正在编译 ${scopeAppLabel(pkg)}（${index + 1}/${compilePackages.size}）…")
            try {
                Runtime.getRuntime()
                    .exec(arrayOf("su", "-c", "cmd package compile -m speed -f $pkg"))
                    .waitFor()
                ok = true
            } catch (_: Throwable) {
            }
            step++
            report("已完成 ${scopeAppLabel(pkg)}（${index + 1}/${compilePackages.size}）")
        }
        if (ok) {
            for ((index, pkg) in restartPackages.withIndex()) {
                report("正在重启 ${scopeAppLabel(pkg)}（${index + 1}/${restartPackages.size}）…")
                try {
                    Runtime.getRuntime().exec(arrayOf("su", "-c", "killall $pkg")).waitFor()
                } catch (_: Throwable) {
                }
                step++
                report("已重启 ${scopeAppLabel(pkg)}（${index + 1}/${restartPackages.size}）")
            }
        }
        val done = ok
        main.post {
            onProgress(1f, if (done) "重新优化完成" else "未获得 root 权限，优化失败")
        }
        main.postDelayed({
            android.widget.Toast.makeText(
                ctx, if (done) R.string.reoptimized else R.string.no_root,
                android.widget.Toast.LENGTH_SHORT
            ).show()
            onFinished()
        }, 450L)
    }.start()
}

/**
 * 推荐作用域的唯一数据源是 arrays.xml 的 xposed_scope。优化流程直接读取它，
 * 以后增删作用域时无需再同步一份容易遗漏的包名清单。
 */
private fun scopedPackages(ctx: android.content.Context): List<String> =
    ctx.resources.getStringArray(R.array.xposed_scope)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

/** 需要停止并按需重新拉起的应用；system_server（android）不能杀，只编译。 */
private fun scopedRestartPackages(ctx: android.content.Context): List<String> =
    scopedPackages(ctx).filter { it != "android" }

/** 编译时保留系统框架第一项的原有顺序，它必须排在其它作用域应用之前。 */
private fun scopeCompilePackages(ctx: android.content.Context): List<String> =
    listOf("android") + scopedRestartPackages(ctx)

/** 进度与确认弹窗共用的应用名称，避免包名清单和用户看到的文案各维护一份。 */
internal fun scopeAppLabel(pkg: String): String = when (pkg) {
    "android" -> "系统框架"
    "com.android.systemui" -> "系统界面"
    "com.oplus.systemui.plugins" -> "SystemUIPlugin"
    "com.oplus.camera" -> "相机"
    "com.coloros.gallery3d" -> "相册"
    "com.oplus.pscanvas" -> "多窗口"
    "com.android.launcher" -> "系统桌面"
    "com.coloros.assistantscreen" -> "速览/负一屏"
    "com.oplus.aod" -> "息屏"
    "com.oplus.wallpapers" -> "壁纸"
    "com.oplus.uxdesign" -> "壁纸与个性化"
    "com.heytap.market" -> "软件商店"
    "com.heytap.mydevices" -> "设备空间"
    "com.heytap.health.international" -> "健康（OHealth）"
    "com.android.settings" -> "设置"
    else -> pkg
}

/** 停止作用域内所有应用的进程（system_server 不在列，避免软重启）。 */
internal fun restartSystemUi(ctx: android.content.Context) {
    android.widget.Toast.makeText(ctx, R.string.restarting, android.widget.Toast.LENGTH_SHORT).show()
    Thread {
        var ok = false
        for (pkg in scopedRestartPackages(ctx)) {
            for (c in listOf(
                "killall $pkg",
                "pkill -f $pkg",
                "kill \$(pidof $pkg)"
            )) {
                try {
                    val p = Runtime.getRuntime().exec(arrayOf("su", "-c", c))
                    if (p.waitFor() == 0) {
                        ok = true
                        break
                    }
                } catch (_: Throwable) {
                }
            }
        }
        val done = ok
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                ctx, if (done) R.string.restarted else R.string.no_root,
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }.start()
}

/* ---------------- 控制中心 ---------------- */

@Composable
internal fun ControlCentreSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val ccOnToggle = remember { PrefToggleState(Prefs.getInt(ctx, "fct_cc_enabled", 0) != 0) }
    var ccCascade by remember {
        mutableIntStateOf(Prefs.getInt(ctx, "fct_cc_cascade", 100).coerceIn(0, 200))
    }
    val ccSwipeMoreRaw = remember {
        Prefs.getInt(
            ctx,
            com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_SWIPE_MORE_RANGE,
            com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.DEF_SWIPE_MORE_RANGE
        ).coerceIn(0, 100)
    }
    var ccSwipeMoreRange by remember { mutableIntStateOf(ccSwipeMoreRaw) }
    val ccFreeToggle = remember { PrefToggleState(Prefs.getInt(ctx, "fct_cc_free", 0) != 0) }
    val ccDeviceSpaceToggle = remember { PrefToggleState(Prefs.getInt(ctx, "fct_cc_device_space", 1) != 0) }
    val largeClockToggle = remember {
        PrefToggleState(Prefs.getInt(ctx, com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_LARGE_CLOCK, 0) != 0)
    }
    val clockTapToggle = remember {
        PrefToggleState(Prefs.getInt(ctx, com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_LARGE_CLOCK_OPEN_CLOCK, 0) != 0)
    }
    val swipeMoreToggle = remember {
        PrefToggleState(Prefs.getInt(
            ctx,
            com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_SWIPE_MORE_ENABLED,
            if (ccSwipeMoreRaw > 0) 1 else 0
        ) != 0)
    }
    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = PuiIcon.Element,
                title = stringResource(R.string.lbl_cc_enable),
                subtitle = stringResource(R.string.sub_cc_enable),
                checked = ccOnToggle.checked,
                onChange = { want ->
                    val token = ccOnToggle.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_cc_enabled", if (want) 1 else 0) { r ->
                        if (ccOnToggle.settle(token, want, r)) {
                            showSaveFailure(appCtx, r)
                        } else if (ccOnToggle.isLatest(token)) {
                            Toast.makeText(
                                ctx,
                                if (want) R.string.cc_need_restart else R.string.cc_done,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                label = stringResource(R.string.lbl_cc_cascade),
                value = ccCascade,
                enabled = ccOnToggle.checked,
                min = 0,
                max = 200,
                suffix = "%",
                step = 5,
                showDivider = true
            ) {
                ccCascade = it
                Haptics.edgeIf(it, 0, 200)
                Prefs.putGlobalAsync(ctx, "fct_cc_cascade", it)
            }
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_cc_free),
                subtitle = stringResource(R.string.sub_cc_free),
                checked = ccFreeToggle.checked,
                onChange = { want ->
                    val token = ccFreeToggle.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_cc_free", if (want) 1 else 0) { r ->
                        if (ccFreeToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true,
                enabled = ccOnToggle.checked
            )
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_cc_device_space),
                subtitle = stringResource(R.string.sub_cc_device_space),
                checked = ccDeviceSpaceToggle.checked,
                onChange = { want ->
                    val token = ccDeviceSpaceToggle.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_cc_device_space", if (want) 1 else 0) { r ->
                        if (ccDeviceSpaceToggle.settle(token, want, r)) {
                            showSaveFailure(appCtx, r)
                        } else if (ccDeviceSpaceToggle.isLatest(token) && want) {
                            Toast.makeText(ctx, R.string.cc_need_restart, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                showDivider = true,
                enabled = ccOnToggle.checked
            )
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_cc_glass_clock),
                subtitle = stringResource(R.string.sub_cc_glass_clock),
                checked = largeClockToggle.checked,
                onChange = { want ->
                    val token = largeClockToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_LARGE_CLOCK,
                        if (want) 1 else 0
                    ) { r ->
                        if (largeClockToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true,
                enabled = true
            )
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_cc_clock_click),
                subtitle = stringResource(R.string.sub_cc_clock_click),
                checked = clockTapToggle.checked,
                onChange = { want ->
                    val token = clockTapToggle.request(want)
                    Prefs.putGlobalAsync(
                        ctx,
                        com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_LARGE_CLOCK_OPEN_CLOCK,
                        if (want) 1 else 0
                    ) { r ->
                        if (clockTapToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true,
                enabled = largeClockToggle.checked
            )
            PuiSwitchRow(
                icon = null,
                title = stringResource(R.string.lbl_cc_swipe_more),
                subtitle = stringResource(R.string.sub_cc_swipe_more),
                checked = swipeMoreToggle.checked,
                onChange = { want ->
                    val token = swipeMoreToggle.request(want)
                    val previousRange = ccSwipeMoreRange
                    val bumpRange = want && previousRange == 0
                    if (bumpRange) {
                        val targetRange =
                            com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.DEF_SWIPE_MORE_RANGE
                        ccSwipeMoreRange = targetRange
                        // 范围为 0 时打开总开关，默认给到 100% 全屏，避免开了却没有效果。
                        // 范围键先写、总开关键后写：整批回读成功才算开启成功。
                        Prefs.putGlobalIntsAsync(
                            ctx,
                            arrayOf(
                                com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_SWIPE_MORE_RANGE,
                                com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_SWIPE_MORE_ENABLED
                            ),
                            intArrayOf(targetRange, 1)
                        ) { r ->
                            if (r != Prefs.OK && swipeMoreToggle.isLatest(token)) {
                                val actual = Prefs.getInt(
                                    ctx,
                                    com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_SWIPE_MORE_RANGE,
                                    0
                                ).coerceIn(0, 100)
                                ccSwipeMoreRange = actual
                            }
                            if (swipeMoreToggle.settle(token, want, r)) {
                                showSaveFailure(appCtx, r)
                            }
                        }
                    } else {
                        Prefs.putGlobalAsync(
                            ctx,
                            com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_SWIPE_MORE_ENABLED,
                            if (want) 1 else 0
                        ) { r ->
                            if (swipeMoreToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                        }
                    }
                },
                showDivider = true,
                enabled = largeClockToggle.checked
            )
            PuiSliderRow(
                icon = null,
                label = stringResource(R.string.lbl_cc_swipe_more_range),
                value = ccSwipeMoreRange,
                enabled = largeClockToggle.checked && swipeMoreToggle.checked,
                min = 0,
                max = 100,
                suffix = "%",
                step = 5,
                showDivider = false
            ) { value ->
                ccSwipeMoreRange = value
                Haptics.edgeIf(value, 0, 100)
                Prefs.putGlobalAsync(
                    ctx,
                    com.panl.hook.plugin.tuner.feature.NotificationLargeClockHook.K_SWIPE_MORE_RANGE,
                    value
                )
            }
        }

    }
}

/* ---------------- 相册 ---------------- */

@Composable
internal fun GallerySection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val masterToggle = remember { PrefToggleState(Prefs.getBool(ctx, K_POP_GALLERY, false)) }
    val detailCardToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, K_GAL_DETAIL_CARD, false))
    }
    val detailBlurToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, K_GAL_DETAIL_BLUR, false))
    }
    var blurLevel by remember {
        mutableIntStateOf(
            ((Prefs.getInt(ctx, K_GAL_DETAIL_BLUR_LEVEL, 80) + 2) / 5 * 5).coerceIn(0, 100)
        )
    }
    var blurTransparency by remember {
        mutableIntStateOf(
            ((Prefs.getInt(ctx, K_GAL_DETAIL_BLUR_TRANSPARENCY, 20) + 2) / 5 * 5).coerceIn(0, 100)
        )
    }
    var sec by remember {
        mutableIntStateOf(Prefs.getInt(ctx, K_GAL_SEC, 60).coerceIn(3, 60))
    }
    Column {
        PuiGroup(title = stringResource(R.string.grp_gallery_detail)) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiGallery,
                title = stringResource(R.string.lbl_gallery_detail_card),
                subtitle = stringResource(R.string.sub_gallery_detail_card),
                checked = detailCardToggle.checked,
                onChange = { want ->
                    val token = detailCardToggle.request(want)
                    Prefs.putGlobalAsync(ctx, K_GAL_DETAIL_CARD, if (want) 1 else 0) { r ->
                        if (detailCardToggle.settle(token, want, r)) {
                            showSaveFailure(appCtx, r)
                        } else if (want && detailCardToggle.isLatest(token)) {
                            Toast.makeText(ctx, R.string.gallery_restart_needed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiGallery,
                title = stringResource(R.string.lbl_gallery_detail_blur),
                subtitle = stringResource(R.string.sub_gallery_detail_blur),
                checked = detailBlurToggle.checked,
                onChange = { want ->
                    val token = detailBlurToggle.request(want)
                    Prefs.putGlobalAsync(ctx, K_GAL_DETAIL_BLUR, if (want) 1 else 0) { r ->
                        if (detailBlurToggle.settle(token, want, r)) {
                            showSaveFailure(appCtx, r)
                        } else if (want && detailBlurToggle.isLatest(token)) {
                            Toast.makeText(ctx, R.string.gallery_restart_needed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiGallery,
                label = stringResource(R.string.lbl_gallery_detail_blur_level),
                value = blurLevel,
                enabled = detailBlurToggle.checked,
                min = 0,
                max = 100,
                suffix = "%",
                step = 5,
                showDivider = true,
                format = { "$it%" }
            ) {
                blurLevel = it
                Haptics.edgeIf(it, 0, 100)
                Prefs.putGlobalAsync(ctx, K_GAL_DETAIL_BLUR_LEVEL, it)
            }
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiGallery,
                label = stringResource(R.string.lbl_gallery_detail_blur_transparency),
                value = blurTransparency,
                enabled = detailBlurToggle.checked,
                min = 0,
                max = 100,
                suffix = "%",
                step = 5,
                showDivider = false,
                format = { "$it%" }
            ) {
                blurTransparency = it
                Haptics.edgeIf(it, 0, 100)
                Prefs.putGlobalAsync(ctx, K_GAL_DETAIL_BLUR_TRANSPARENCY, it)
            }
        }

        Spacer(Modifier.height(20.dp))
        PuiGroup(title = stringResource(R.string.grp_scope)) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiGallery,
                title = stringResource(R.string.lbl_gallery_master),
                subtitle = stringResource(R.string.sub_gallery_master),
                checked = masterToggle.checked,
                onChange = { want ->
                    val token = masterToggle.request(want)
                    Prefs.putGlobalAsync(ctx, K_POP_GALLERY, if (want) 1 else 0) { r ->
                        if (masterToggle.settle(token, want, r)) {
                            showSaveFailure(appCtx, r)
                        } else if (want && masterToggle.isLatest(token)) {
                            Toast.makeText(ctx, R.string.gallery_restart_needed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                showDivider = false
            )
        }

        Spacer(Modifier.height(20.dp))
        PuiGroup(title = stringResource(R.string.grp_pop_duration)) {
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiClock,
                label = stringResource(R.string.lbl_gallery_sec),
                value = sec,
                enabled = masterToggle.checked,
                min = 3,
                max = 60,
                suffix = "s",
                step = 1,
                showDivider = false
            ) {
                sec = it
                Haptics.edgeIf(it, 3, 60)
                Prefs.putGlobalAsync(ctx, K_GAL_SEC, it)
            }
        }
    }
}


/* ---------------- 杂项 ---------------- */

@Composable
internal fun MiscSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val keepDpiToggle = remember {
        PrefToggleState(Prefs.getGlobalFloat(ctx, "fct_keep_density", 0f) > 0.5f)
    }
    val dm = ctx.resources.displayMetrics
    val widthPx = dm.widthPixels
    val curDp = (widthPx * 160f / dm.densityDpi).toInt()
    var showDpi by remember { mutableStateOf(false) }
    var dpiText by remember { mutableStateOf(curDp.toString()) }

    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.hook.plugin.tuner.ui.LockWidthIcon,
                title = "锁定最小宽度",
                subtitle = "关闭选项后即可恢复系统默认最小宽度",
                checked = keepDpiToggle.checked,
                onChange = { want ->
                    val token = keepDpiToggle.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_keep_density", if (want) 1 else 0) { r ->
                        val failedLatest = keepDpiToggle.settle(token, want, r)
                        if (failedLatest) {
                            showSaveFailure(appCtx, r)
                        } else if (r == Prefs.OK) {
                            // 只有设置真正落盘后才安装/移除开机脚本；回调按提交顺序执行。
                            com.panl.hook.plugin.tuner.DensityScript.sync(ctx, want)
                        }
                    }
                },
                showDivider = true
            )
            com.panl.pui.PuiListRow(
                icon = null,
                vector = com.panl.hook.plugin.tuner.ui.DpiEditIcon,
                title = "DPI 大小调节",
                subtitle = "$curDp dp",
                showChevron = true,
                showDivider = false,
                onClick = {
                    dpiText = curDp.toString()
                    showDpi = true
                }
            )
        }
    }

    if (showDpi) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showDpi = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
          androidx.compose.foundation.layout.Box(
              Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp, vertical = 30.dp),
              contentAlignment = Alignment.BottomCenter
          ) {
           Column(
                Modifier
                    .fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(32.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 20.dp, vertical = 24.dp)
            ) {
                Text(
                    "最小宽度",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Spacer(Modifier.height(26.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = dpiText,
                        onValueChange = { v -> if (v.length <= 4 && v.all { it.isDigit() }) dpiText = v },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.headlineSmall.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold
                        ),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(
                            MaterialTheme.colorScheme.primary
                        ),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { dpiText = "" },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("✕", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.5.dp)
                        .background(androidx.compose.ui.graphics.Color(0xFF8FA85F))
                )
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DpiDialogButton("取消", Modifier.weight(1f)) { showDpi = false }
                    DpiDialogButton("保存", Modifier.weight(1f)) {
                        val n = dpiText.toIntOrNull()
                        if (n != null && n in 200..1200) {
                            val dpi = (widthPx * 160f / n).toInt()
                            // 先释放旧的 override，再设新值；顺手更新备份，开机脚本才对得上
                            suExec(
                                "/system/bin/cmd window density reset; " +
                                    "/system/bin/cmd window density $dpi; " +
                                    "settings put secure fct_dpi_saved $dpi"
                            )
                        }
                        showDpi = false
                    }
                }
            }
           }
        }
    }
}

@Composable
private fun DpiDialogButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .height(44.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/* ---------------- 系统桌面（全景虚拟屏） ---------------- */

@Composable
internal fun DesktopSection() {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val onToggle = remember { PrefToggleState(Prefs.getBool(ctx, "fct_desktop_on", false)) }
    val iconAlignToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, Const.K_DESKTOP_ICON_ALIGN, false))
    }
    val appAnimToggle = remember {
        PrefToggleState(Prefs.getBool(ctx, Const.K_DESKTOP_APP_TILT, false))
    }
    var appAnimStrength by remember {
        mutableIntStateOf(Prefs.getInt(ctx, Const.K_DESKTOP_APP_TILT_STRENGTH, 100).coerceIn(0, 200))
    }
    var num by remember { mutableIntStateOf(Prefs.getInt(ctx, "fct_desktop_num", 3)) }

    Column {
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiThreeSquares,
                title = stringResource(R.string.desktop_enable),
                subtitle = stringResource(R.string.desktop_enable_sub),
                checked = onToggle.checked,
                onChange = { want ->
                    val token = onToggle.request(want)
                    Prefs.putGlobalAsync(ctx, "fct_desktop_on", if (want) 1 else 0) { r ->
                        if (onToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiEqual,
                label = stringResource(R.string.desktop_windows),
                value = num,
                enabled = onToggle.checked,
                min = 2,
                max = 5,
                suffix = " 个",
                step = 1,
                showDivider = false
            ) {
                num = it
                Prefs.putGlobalAsync(ctx, "fct_desktop_num", it)
            }
        }
        Spacer(Modifier.height(20.dp))
        PuiGroup(title = null) {
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiKanban,
                title = stringResource(R.string.desktop_icon_align),
                subtitle = stringResource(R.string.desktop_icon_align_sub),
                checked = iconAlignToggle.checked,
                onChange = { want ->
                    val token = iconAlignToggle.request(want)
                    Prefs.putGlobalAsync(ctx, Const.K_DESKTOP_ICON_ALIGN, if (want) 1 else 0) { r ->
                        if (iconAlignToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSwitchRow(
                icon = null,
                vector = com.panl.pui.PuiThreeSquares,
                title = stringResource(R.string.desktop_app_anim),
                subtitle = stringResource(R.string.desktop_app_anim_sub),
                checked = appAnimToggle.checked,
                onChange = { want ->
                    val token = appAnimToggle.request(want)
                    Prefs.putGlobalAsync(ctx, Const.K_DESKTOP_APP_TILT, if (want) 1 else 0) { r ->
                        if (appAnimToggle.settle(token, want, r)) showSaveFailure(appCtx, r)
                    }
                },
                showDivider = true
            )
            PuiSliderRow(
                icon = null,
                vector = com.panl.pui.PuiSliderHorizontal,
                label = stringResource(R.string.desktop_app_anim_strength),
                value = appAnimStrength,
                enabled = appAnimToggle.checked,
                min = 0,
                max = 200,
                suffix = "%",
                step = 5,
                showDivider = false
            ) {
                appAnimStrength = it
                Haptics.edgeIf(it, 0, 200)
                Prefs.putGlobalAsync(ctx, Const.K_DESKTOP_APP_TILT_STRENGTH, it)
            }
            Spacer(Modifier.height(4.dp))
            androidx.compose.material3.FilledTonalButton(
                onClick = {
                    appAnimStrength = 100
                    Prefs.putGlobalAsync(ctx, Const.K_DESKTOP_APP_TILT_STRENGTH, 100)
                },
                enabled = appAnimToggle.checked && appAnimStrength != 100,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(stringResource(R.string.btn_reset))
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
