package com.panl.pui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/*
 * 页面悬浮栏（底部悬浮 Tab 栏）：整条 NavBar 触摸时像 iOS 一样弹跳，上下左右都会被手指拉伸。
 *
 * 结构（两层，都在同一条 NavBar 上）：
 *   ① 模糊层：「页面图层自带原生 RenderEffect 模糊 + 跟随 NavBar 的胶囊蒙版」（见 NavBackdrop），
 *      蒙版随 NavBar 一起平移 / 拉伸 / 压扁，所以被拉出来的地方同样有模糊；
 *   ② 玻璃层：填色跟随主题明暗（亮 #B3FFFFFF / 暗 #B3000000）+ 一道很淡的顶部高光 + 细描边。
 *      填色的 alpha 决定模糊的可见度：0xFF 会把 ① 完全遮住（渲染照常，肉眼看不到）；
 *      当前 0xB3，模糊清晰可见；想更隐蔽就调大 alpha，不用改别的地方。
 *   没有选中背景（showLens = false），选中状态由文字 / 图标颜色表达。
 *
 * 弹跳（整条 NavBar）：
 *  - 按下：整体轻微放大（1.05），并朝按下的位置（左右、上下）「顶」一下，再弹簧回弹；
 *  - 拖动：远端固定、近端跟着手指走；手指拖到 NavBar 之外越远、拖得越快，拉得越长；
 *          横向最多 MAX_PULL_X（9%），纵向最多 MAX_PULL_Y（17.5%）；
 *          横向拉长时纵向略压扁，纵向拉长时横向略收窄；
 *  - 松手：两个方向各自带着当前速度回弹，过冲到另一侧再晃几下，最后回正（点按同理）；
 *  - 越过 Tab 分界有触感反馈；标签反向缩放，文字 / 图标不随 NavBar 变形；
 *  - 外部切换页面（滑动 Pager 等）时，当前 Tab 文字颜色平滑跟过去。
 *
 * 弹簧参数取自 PUI 示例 APK 里的两组回弹弹簧（反编译常量）：
 *   阻尼 0.45 / 刚度 246.74（响应 0.4s）、阻尼 0.40 / 刚度 157.91（响应 0.5s）；另有不回弹的 1.0 / 322.27。
 *
 * 接入（NavBar 必须和「页面内容」是兄弟，不能放在它里面）：
 *
 *     val backdrop = rememberNavBackdrop()
 *     Box(Modifier.fillMaxSize()) {
 *         HorizontalPager(
 *             modifier = Modifier.fillMaxSize()
 *                 .navBackdropSource(backdrop)      // 录位置（放最外层）
 *                 .puiProgressiveTopBlur(blurH, backdrop = backdrop),
 *             ...
 *         )
 *         PuiFloatingNavBar(..., backdrop = backdrop, modifier = Modifier.align(BottomCenter))
 *     }
 *   不传 backdrop 时没有模糊，退化为一层半透明 surface 色，以免背后内容直接透出来。
 *
 * 跨平台说明：
 *  - 蒙版与 RenderEffect 是 Android 专有的，放在 androidMain 的 actual 里；
 *    桌面 / Android 13 以下 [PuiPlatformSupportsBlur] = false，玻璃填色自动调高到接近不透明，
 *    观感仍然成立（只是没有「透过毛玻璃」的效果）。
 *  - 触感用 [rememberTickHaptic]（CLOCK_TICK），和库里的滑块刻度一致。
 */

/** 悬浮栏尺寸：页面底部留白和预览都用它，必须和 PuiFloatingNavBar 的默认值一致。 */
object PuiBarMetrics {
    /** 2 个 Tab 时的整条宽度（88 × 2 + 6 × 2）。 */
    val width = 204.dp
    /**
     * 栏高 / 格宽。按 FlClash 截图和我们的截图「同尺度对照」定的：
     * 两边 tab 间距几乎一样（236px 对 245px），而它的栏高只有 162px、图标 68px，
     * 我们是 255px / 90px —— 所以它其实是又宽又扁的一条，不是加高。
     * 折到 88dp 的格宽上：栏高 ≈ 60dp、图标 ≈ 25dp、标签 ≈ 11sp。
     */
    val height = 62.dp
    val itemWidth = 88.dp
    val bottomMargin = 14.dp
    /**
     * 左右内边距。胶囊比格子宽 4dp，居中后自身还占掉 2dp，
     * 胶囊比格子宽 16dp，居中后每侧多出 8dp，所以取 13dp —— 四周留白统一 5dp。
     * （之前取 15dp 是左右 7dp、上下 5dp，端头会露出一条不均匀的月牙缝）
     * FlClash 的胶囊相对栏体约内缩 7%（62dp 的栏 ≈ 4.3dp），5dp 视觉上一致。
     */
    val padding = 13.dp

    /** 选中胶囊的高度：比栏体矮一档，上下各留 9dp（实测约 0.71×栏高）。 */
    /** 胶囊高度：上下各留 5dp（原来 3dp，比 FlClash 更满）。 */
    val pillHeight = height - 10.dp

    /**
     * 栏体圆角。[height] 的一半是胶囊；这里取比它小一档的圆角矩形，
     * 视觉上更接近 FlClash 那种「docked」的栏（见 barShape 注释）。
     */
    /** 栏体圆角：正胶囊（= 高度的一半）。对照图上它两端就是半圆。 */
    val cornerRadius = 31.dp

    fun widthFor(count: Int): Dp = itemWidth * count + padding * 2
}

/** 选中背景的基准透明度：lensAlpha 只是它的倍率，最终压在 0.05 上下，像一块低调的高亮。 */
/** 平滑阶跃，metaball 的三个形状都靠它分配「质量」。 */
private fun smooth01(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** NavBar 左右 / 上下回弹：阻尼 0.45，响应 0.4s（会过冲到另一侧再回正）。 */
private val BarBounceSpring = spring<Float>(dampingRatio = 0.45f, stiffness = 246.74f)

/** NavBar 按下放大 / 松手回正：阻尼 0.40，响应 0.5s。 */
private val BarPressSpring = spring<Float>(dampingRatio = 0.40f, stiffness = 157.91f)

/** 选中背景 / 文字颜色：不回弹。阻尼 1.0，响应 0.35s。 */
private val SettleSpring = spring<Float>(dampingRatio = 1f, stiffness = 322.27f)
private val SettleColorSpring = spring<Color>(dampingRatio = 1f, stiffness = 322.27f)

/** 拖动时 NavBar 的拉伸比例上限：横向 18%，纵向 35%（NavBar 较矮，纵向给得更大）。 */
private const val MAX_PULL_X = 0.09f
private const val MAX_PULL_Y = 0.175f

/** 按下时的整体放大倍数。 */
private const val PRESS_SCALE = 1.05f

/**
 * 玻璃本体的填色：亮色 `#B3FFFFFF` / 暗色 `#B3000000`。
 *
 * alpha = `0xB3`（179/255 ≈ 70%），剩下约 30% 让下面那层原生高斯模糊透出来。
 * alpha 就是「模糊可见度」的总开关：调到 `0xFF` 就完全遮住，调到 `0xF0` 模糊只隐约可见。
 */
private val GLASS_FILL_LIGHT = Color(0xB3FFFFFF)
private val GLASS_FILL_DARK = Color(0xB3000000)

/** 平台不支持模糊时的填色：几乎不透明（98%），避免背后文字直接透出来显脏。 */
private val GLASS_FILL_LIGHT_OPAQUE = Color(0xFAFFFFFF)
private val GLASS_FILL_DARK_OPAQUE = Color(0xFA000000)

/**
 * 底部投影：只在**下沿**铺，上 / 左 / 右都不铺。
 *
 * 亮色用淡灰（黑）、暗色用淡白（白），叠在页面上自然成为对应的浅色。
 *
 * 三个参数共同决定「多小、多柔」：
 *  - [BOTTOM_SHADOW_HEIGHT]：总下沉量。越小越贴边、沿圆角绕得越低；
 *  - [BOTTOM_SHADOW_LAYERS]：同形状逐层下沉再叠加，每层都是硬边，
 *    叠起来后靠近栏体处累积最浓、往外递减 —— 这是用纯绘制模拟高斯发散；
 *  - [BOTTOM_SHADOW_EDGE_FADE]：两端淡出比例，让阴影在碰到左右边缘之前就消失，
 *    否则胶囊的圆角会把阴影「带」到左右两侧，看起来像描边。
 */
/**
 * 纯色方案（不做毛玻璃）：
 *  - 暗色：NavBar #FF252527，胶囊 #FF333335
 *  - 亮色：NavBar #FFFCF8F9，胶囊 #FFEFEDF0
 */
private val NAV_FILL_DARK = Color(0xFF252527)
private val NAV_FILL_LIGHT = Color(0xFFFCF8F9)
private val PILL_FILL_DARK = Color(0xFF333335)
private val PILL_FILL_LIGHT = Color(0xFFEFEDF0)

private val BOTTOM_SHADOW_LIGHT = Color.Black
private val BOTTOM_SHADOW_DARK = Color.White
private val BOTTOM_SHADOW_HEIGHT = 3.dp
private const val BOTTOM_SHADOW_LAYERS = 4
private const val BOTTOM_SHADOW_EDGE_FADE = 0.14f

/** 每层透明度：叠加 4 层后，靠近栏体处约为 0.11（亮）/ 0.12（暗）。 */
private const val BOTTOM_SHADOW_ALPHA_LIGHT = 0.0275f
private const val BOTTOM_SHADOW_ALPHA_DARK = 0.0325f

// ───────────────────────── 模糊背景源 ─────────────────────────

/**
 * NavBar 毛玻璃的共享状态。
 *
 * 页面内容那一层（pager）自己带一个 RenderEffect —— 系统原生高斯模糊 + 胶囊蒙版，
 * 蒙版跟着 NavBar 的位置 / 拉伸 / 压扁走，所以只有 NavBar 后面那一块是糊的，其余部分保持清晰。
 * NavBar 把自己的几何信息写进这里，pager 的 graphicsLayer 读它。
 *
 * 这里只放**跨平台的状态**；真正的蒙版位图与 RenderEffect 组合在 Android 的 actual 里
 * （[maskCache] 就是给那边缓存 Bitmap 用的槽位）。
 */
class NavBackdrop internal constructor(
    /** 原生高斯模糊半径（px）。可改：改它会让 pager 图层失效并重新渲染。 */
    blurPx: Float
) {
    internal var blurPx by mutableStateOf(blurPx)

    /** 页面内容区左上角在根坐标系中的位置。 */
    internal var origin by mutableStateOf(Offset.Zero)

    /** NavBar（未变形）左上角在根坐标系中的位置。 */
    internal var barOrigin by mutableStateOf(Offset.Zero)
    internal var barSize by mutableStateOf(IntSize.Zero)

    /** NavBar 的弹跳状态；pager 的 graphicsLayer 读 .value，所以拉伸动画的每一帧都会刷新蒙版。 */
    internal var pullX by mutableStateOf<Animatable<Float, AnimationVector1D>?>(null)
    internal var pullY by mutableStateOf<Animatable<Float, AnimationVector1D>?>(null)
    internal var press by mutableStateOf<Animatable<Float, AnimationVector1D>?>(null)

    /**
     * 真正生效的缩放与位移（已经被父容器边界钳过）。
     *
     * 模糊蒙版必须用这一组，不能自己按 pullX/pullY 重算 —— 重算出来的是「没钳制的值」，
     * 钳制之后蒙版就和栏体错位，模糊会从端头漏出去。
     */
    internal var effScaleX by mutableStateOf(1f)
    internal var effScaleY by mutableStateOf(1f)
    internal var effShiftX by mutableStateOf(0f)
    internal var effShiftY by mutableStateOf(0f)

    /** 平台侧的蒙版缓存（Android 存 Bitmap），桌面恒为 null。 */
    internal var maskCache: Any? = null
}

/** 创建毛玻璃源。[blurRadius] 是系统原生高斯模糊的半径。 */
@Composable
fun rememberNavBackdrop(blurRadius: Dp = 24.dp): NavBackdrop {
    val density = LocalDensity.current
    val px = with(density) { blurRadius.toPx() }
    return remember(px) { NavBackdrop(px) }
}

/** 套在「NavBar 后面的页面内容」上：只负责报告内容区位置，NavBar 不能放在它里面。 */
fun Modifier.navBackdropSource(backdrop: NavBackdrop): Modifier =
    this.onGloballyPositioned { backdrop.origin = it.positionInRoot() }

// ───────────────────────── 变形公式 ─────────────────────────
// pullX / pullY 带符号：正 = 向右 / 向下拉伸，负 = 向左 / 向上拉伸；弹簧过冲时会自然晃到另一侧。

internal fun barScaleX(px: Float, py: Float, press: Float) =
    (1f + abs(px)) * (1f - abs(py) * 0.15f) * press

internal fun barScaleY(px: Float, py: Float, press: Float) =
    (1f + abs(py)) * (1f - abs(px) * 0.25f) * press

// ───────────────────────── NavBar ─────────────────────────

@Composable
fun PuiFloatingNavBar(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** 页面内容的模糊源；不传就没有模糊，退化为一层半透明底色。半径在 rememberNavBackdrop 里设。 */
    backdrop: NavBackdrop? = null,
    /** 默认关闭：NavBar 只有一层玻璃，没有选中背景。 */
    showLens: Boolean = false,
    itemWidth: Dp = PuiBarMetrics.itemWidth,
    barHeight: Dp = PuiBarMetrics.height,
    /** 每个 Tab 的图标；不传就按索引兜底。 */
    icons: List<PuiIcon> = emptyList(),
    /**
     * 自定义图标槽：传了就不用 [icons]。
     * 给的是 (下标, 当前着色)，调用方可以塞 ImageVector / 矢量资源，不再受 [PuiIcon] 枚举限制。
     */
    iconContent: (@Composable (index: Int, tint: Color) -> Unit)? = null,
    /**
     * 玻璃底色不透明度倍率，0f = 全透明、1f = 预设值。
     * 只作用于填充色，模糊和描边 / 投影不受影响。
     */
    glassAlpha: Float = 1f,
) {
    require(items.isNotEmpty()) { "items 不能为空" }
    val n = items.size
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val tick = rememberTickHaptic()

    val padding = PuiBarMetrics.padding
    val itemW = with(density) { itemWidth.toPx() }
    val padPx = with(density) { padding.toPx() }
    val maxSlot = itemW * (n - 1)

    // 整条 NavBar 的弹跳
    val pullX = remember { Animatable(0f) }
    val pullY = remember { Animatable(0f) }
    val press = remember { Animatable(1f) }
    // 可选的选中背景位置（showLens 才用）
    val lens = remember { Animatable(selectedIndex.coerceIn(0, n - 1) * itemW) }
    /** 本次移动的起点槽位（px）；0 表示从左边第一格滚过来。 */
    var lensFrom by remember { mutableStateOf(lens.value) }
    /** 0 = 刚起步（源格还没缩）、1 = 已到位（目标格铺满）。一条曲线驱动三块形状。 */
    val lensTravel = remember { Animatable(1f) }
    /**
     * 只有在「流动中」才套 metaball。
     *
     * 静止时三块形状合成一块，没有需要熔接的东西，却要付「模糊 + alpha 阈值」的代价 ——
     * 而阈值会把矢量曲线的抗锯齿量化成折线，胶囊边缘因此出现一圈细小的棱。
     * 用 derivedStateOf 让这个开关只在跨过阈值时触发一次重组。
     */
    val gooOn by remember { derivedStateOf { lensTravel.value < 0.999f } }

    /** 按下进度：0 静止、1 完全按下。胶囊和图标都按它放大（弹簧，松手回弹）。 */
    val pressP = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var hoverIndex by remember { mutableIntStateOf(selectedIndex.coerceIn(0, n - 1)) }
    /**
     * 拖拽锚点（px，槽位坐标）：按下的那一刻选中的 tab 中心。
     *
     * 拖拽时胶囊从锚点一直拉伸到手指 —— 像一根被拽长的液体胶囊；
     * 松手后回到 -1，胶囊恢复成普通尺寸并由 SettleSpring 归位。
     */
    var dragAnchor by remember { mutableFloatStateOf(-1f) }
    // NavBar（未变形的外层）左上角在根坐标系中的位置
    var barOrigin by remember { mutableStateOf(Offset.Zero) }
    /** 父容器可用宽度（px）：拉伸时缩放/位移都不能超过它，否则栏体会被屏幕边缘切掉。 */
    var hostWidth by remember { mutableIntStateOf(0) }

    // 把弹跳状态交给 backdrop：pager 图层里的模糊蒙版要跟着 NavBar 一起拉伸
    SideEffect {
        backdrop?.pullX = pullX
        backdrop?.pullY = pullY
        backdrop?.press = press
    }

    // 触点光效
    var glowPos by remember { mutableStateOf(Offset.Zero) }
    var touching by remember { mutableStateOf(false) }
    val glowAlpha by animateFloatAsState(
        // 纯色方案：不再画触点白光（它是一片 30% 白，会破坏纯色）
        targetValue = 0f,
        animationSpec = tween(durationMillis = if (touching) 140 else 260),
        label = "navGlow",
    )

    // 选中背景的透明度：按下时略微变亮（它不放大、不回弹，只负责跟手和落位）
    // 只是倍率：常态 1，按下略微变亮（底色浓度在绘制处定）
    val lensBoost by animateFloatAsState(
        targetValue = if (touching) 1.45f else 1f,
        animationSpec = tween(durationMillis = if (touching) 120 else 240),
        label = "lensBoost",
    )

    // pointerInput 的 key 只有 (n, itemW)，手势块只在首次组合时创建一次，
    // 直接读 selectedIndex / onSelect 会一直是旧值（滑到第 2 页后点第 1 个 Tab 不切页）。
    // 一律用 rememberUpdatedState 保证读到最新。
    val currentSelected by rememberUpdatedState(selectedIndex)
    val currentOnSelect by rememberUpdatedState(onSelect)

    // 外部切换页面：整块「流」到新 Tab —— 源格缩成一团、珠子滚过去、目标格再撑开，
    // 途中靠 metaball 阈值把三块熔在一起（长出脖子）。一条 lensTravel 曲线全驱动。
    LaunchedEffect(selectedIndex, itemW) {
        if (dragging) return@LaunchedEffect
        val target = selectedIndex.coerceIn(0, n - 1)
        hoverIndex = target
        if (!showLens) return@LaunchedEffect
        val to = target * itemW
        if (abs(lens.value - to) < 1f) return@LaunchedEffect
        lensFrom = lens.value
        lens.snapTo(to)
        lensTravel.snapTo(0f)
        lensTravel.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = 380f))
    }

    /** 手指 x → 所在槽位左边缘（夹在首尾之间）。 */
    fun slotLeft(x: Float) = (x - padPx - itemW / 2f).coerceIn(0f, maxSlot)

    fun nearest(x: Float): Int = ((x + itemW / 2f) / itemW).toInt().coerceIn(0, n - 1)

    // 栏体形状：原来是 RoundedCornerShape(percent = 50)（纯胶囊），
    // 现在改成固定半径的圆角矩形 —— 两端还是圆的，但不再像一颗药丸。
    // 栏体形状：超椭圆（连续曲率），不是普通圆角矩形
    val shape: Shape = PuiSuperellipseShape(PuiBarMetrics.cornerRadius)

    // 透镜几何（px）。每帧只变中心与强度，尺寸/圆角是常量，先在组合期算好
    // —— puiLensRefraction 的 lambda 不在 Density 作用域里，调不了 toPx()
    val lensPlateH = with(density) { PuiBarMetrics.pillHeight.toPx() }
    val lensPlateW = with(density) { itemWidth.toPx() }
    val lensPlateTop = with(density) { (barHeight - PuiBarMetrics.pillHeight).toPx() / 2f }
    val lensRadius = lensPlateH / 2f
    val colors = MaterialTheme.colorScheme
    // 跟随**主题**明暗（不是系统明暗）：演示页里可以在 App 内切深浅
    val dark = colors.background.luminance() < 0.5f
    // 纯色方案：不做毛玻璃、不留透明度。
    // 暗色 NavBar #FF252527 / 胶囊 #FF333335；亮色 NavBar #FFFCF8F9 / 胶囊 #FFEFEDF0
    val glassFill = if (dark) NAV_FILL_DARK else NAV_FILL_LIGHT
    val pillFill = if (dark) PILL_FILL_DARK else PILL_FILL_LIGHT
    // 纯色方案下不再描边（描边本身带透明度，会出现「一圈半透明亮边」）
    val glassEdge = Color.Transparent
    // 底部投影：亮色淡灰、暗色淡白
    val bottomShadow = if (dark) BOTTOM_SHADOW_DARK else BOTTOM_SHADOW_LIGHT
    val bottomShadowAlpha = if (dark) BOTTOM_SHADOW_ALPHA_DARK else BOTTOM_SHADOW_ALPHA_LIGHT

    // 外层：只负责收手势、报位置，本身不变形（手势坐标稳定，拉伸不会把触摸区一起拉走）
    Box(
        modifier
            .width(itemWidth * n + padding * 2)
            .height(barHeight)
            // 量一下父容器给了多少宽度（含对齐方式），供下面的拉伸钳制用
            .layout { measurable, constraints ->
                hostWidth = constraints.maxWidth
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .onGloballyPositioned {
                barOrigin = it.positionInRoot()
                backdrop?.barOrigin = barOrigin
                backdrop?.barSize = it.size
            }
            .pointerInput(n, itemW) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val halfW = w / 2f
                    val halfH = h / 2f
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    dragging = true

                    /** 手指位置 + 速度 → NavBar 的横向拉伸量（带符号）。 */
                    fun pullXFor(x: Float, vx: Float): Float {
                        val base = ((x - halfW) / halfW).coerceIn(-2f, 2f) * 0.07f
                        val vel = (vx / 8000f).coerceIn(-1f, 1f) * 0.05f
                        return (base + vel).coerceIn(-MAX_PULL_X, MAX_PULL_X)
                    }

                    /** 手指位置 + 速度 → NavBar 的纵向拉伸量；手指在 NavBar 之外越远拉得越长。 */
                    fun pullYFor(y: Float, vy: Float): Float {
                        val base = ((y - halfH) / halfH).coerceIn(-5f, 5f) * 0.06f
                        val vel = (vy / 8000f).coerceIn(-1f, 1f) * 0.05f
                        return (base + vel).coerceIn(-MAX_PULL_Y, MAX_PULL_Y)
                    }

                    // 按下：整体放大一点，并朝按下的位置顶一下。
                    // 记住按下位置 —— 松手时用它判目标索引，不依赖任何动画进度（快速点按也准）。
                    var lastX = down.position.x
                    touching = true
                    glowPos = down.position
                    hoverIndex = nearest(slotLeft(lastX))
                    if (showLens) dragAnchor = currentSelected.coerceIn(0, n - 1) * itemW
                    scope.launch { press.animateTo(PRESS_SCALE, BarPressSpring) }
                    scope.launch { pressP.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 620f)) }
                    scope.launch { pullX.animateTo(pullXFor(lastX, 0f), BarBounceSpring) }
                    scope.launch { pullY.animateTo(pullYFor(down.position.y, 0f), BarBounceSpring) }
                    if (showLens) scope.launch { lensFrom = slotLeft(lastX); lensTravel.snapTo(1f); lens.animateTo(slotLeft(lastX), SettleSpring) }

                    var lastPX = pullX.value
                    var lastPY = pullY.value
                    var lastT = down.uptimeMillis
                    var velX = 0f
                    var velY = 0f

                    drag(down.id) { change ->
                        lastX = change.position.x
                        touching = true
                        glowPos = change.position
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val v = tracker.calculateVelocity()
                        // 低通：NavBar 略带滞后地被拉着走，有橡皮筋的粘滞感
                        val nx = lastPX + (pullXFor(change.position.x, v.x) - lastPX) * 0.4f
                        val ny = lastPY + (pullYFor(change.position.y, v.y) - lastPY) * 0.4f
                        val dt = (change.uptimeMillis - lastT).coerceAtLeast(1L) / 1000f
                        velX = (nx - lastPX) / dt
                        velY = (ny - lastPY) / dt
                        lastPX = nx
                        lastPY = ny
                        lastT = change.uptimeMillis
                        val lx = slotLeft(lastX)
                        scope.launch {
                            pullX.snapTo(nx)
                            pullY.snapTo(ny)
                            if (showLens) {
                                lensFrom = lx
                                lensTravel.snapTo(1f)
                                lens.snapTo(lx)
                            }
                        }
                        val idx = nearest(lx)
                        if (idx != hoverIndex) {
                            hoverIndex = idx
                            tick()
                        }
                        change.consume()
                    }

                    // 松手：两个方向各自带着当前速度回弹（过冲到另一侧再晃回正）
                    touching = false
                    val releaseV = tracker.calculateVelocity().x
                    val idx = nearest(slotLeft(lastX) + releaseV * 0.08f)
                    hoverIndex = idx
                    dragging = false
                    dragAnchor = -1f
                    scope.launch { press.animateTo(1f, BarPressSpring) }
                    scope.launch { pressP.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 480f)) }
                    scope.launch { pullX.animateTo(0f, BarBounceSpring, initialVelocity = velX) }
                    scope.launch { pullY.animateTo(0f, BarBounceSpring, initialVelocity = velY) }
                    if (showLens) scope.launch { lensFrom = idx * itemW; lensTravel.snapTo(1f); lens.animateTo(idx * itemW, SettleSpring) }
                    if (idx != currentSelected) currentOnSelect(idx)
                }
            }
    ) {
        // 内层：整条 NavBar（毛玻璃 + 标签）一起变形。模糊画在这一层里面，所以拉伸出去的部分同样有模糊。
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val px = pullX.value
                    val py = pullY.value
                    // 横向放大不能超过「父容器宽度 / 栏体宽度」，否则整条栏比屏幕还宽，
                    // 两端必然被切掉（原来的 MAX_PULL_X = 0.18 就会这样）
                    val rawX = barScaleX(px, py, press.value)
                    val maxScaleX =
                        if (hostWidth > 0) hostWidth.toFloat() / size.width else rawX
                    scaleX = rawX.coerceAtMost(maxScaleX)
                    scaleY = barScaleY(px, py, press.value)
                    // 位移再按「放大后剩下的余量」钳一次：远端固定、近端跟手，但不出屏
                    val maxShift = ((hostWidth - size.width * scaleX) / 2f).coerceAtLeast(0f)
                    translationX = (px * size.width / 2f).coerceIn(-maxShift, maxShift)
                    translationY = py * size.height / 2f
                    // 把生效值交给模糊蒙版（它按这一组算形状，才和栏体严丝合缝）
                    backdrop?.let {
                        it.effScaleX = scaleX
                        it.effScaleY = scaleY
                        it.effShiftX = translationX
                        it.effShiftY = translationY
                    }
                }
                // 底部投影：把同一个胶囊逐层向下平移、叠着画在背后，露出来的月牙就是「只有底部的阴影」。
                // 不能用 Modifier.shadow —— 它是四周均匀扩散的，做不到「上左右不加」。
                //
                // 柔化靠两层手段叠加：
                //  ① 多层不同下沉量叠加 —— 靠近栏体处被覆盖最多次、最浓，往外递减；
                //  ② 每层再套一道左右淡出的横向渐变 —— 阴影在碰到左右边缘前就没了，
                //     否则胶囊圆角会把阴影「带」到两侧，看着像描边。
                // 位置放在 clip 之前，所以这一层不被胶囊裁掉（否则往下多出来的部分会被切平）。
                .drawBehind {
                    // 深色模式不画：那里「阴影」是白色 3.25%，在黑底上不成立，
                    // 反而在栏体下方显出一道发亮的幽灵轮廓
                    if (dark) return@drawBehind
                    val spread = BOTTOM_SHADOW_HEIGHT.toPx()
                    // 跟着栏体圆角走；写成 min 是为了高度被压得很扁时不出圆角 > 半高
                    val r = min(PuiBarMetrics.cornerRadius.toPx(), size.height / 2f)
                    val step = spread / BOTTOM_SHADOW_LAYERS
                    val solid = bottomShadow.copy(alpha = bottomShadowAlpha)
                    val clear = bottomShadow.copy(alpha = 0f)
                    for (i in 1..BOTTOM_SHADOW_LAYERS) {
                        val d = step * i
                        val capsule = Path().apply {
                            addRoundRect(
                                RoundRect(
                                    rect = Rect(0f, d, size.width, size.height + d),
                                    radiusX = r,
                                    radiusY = r,
                                )
                            )
                        }
                        drawPath(
                            capsule,
                            Brush.horizontalGradient(
                                0f to clear,
                                BOTTOM_SHADOW_EDGE_FADE to solid,
                                (1f - BOTTOM_SHADOW_EDGE_FADE) to solid,
                                1f to clear,
                                startX = 0f,
                                endX = size.width,
                            )
                        )
                    }
                }
                // 注意：这里不再 clip —— 按下时选中胶囊要能略微溢出栏体，
                // 裁剪只加在玻璃本体那一层（见下）。
                // 透镜折射先摘掉：它和 metaball 各建一层离屏，嵌套 RenderEffect
                // 在动画帧里会留上一帧的残影（旧胶囊和新胶囊同时出现）。
                // 视觉收益只有 3% 放大，代价却是残影 + 边缘重采样，不值。
        ) {
            // 模糊不在这里画：pager 的图层自带「NavBar 形状蒙版 + 原生模糊」，
            // 透过下面半透明的玻璃本体显出来。

            // 玻璃本体：填色 + 一道很淡的顶部高光 + 细描边
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(shape)
                    // 纯色底，不加高光渐变、不加描边（两者都带透明度）
                    .background(glassFill, shape)
            )

            // 第二层：选中胶囊
            if (showLens) {
                // 胶囊：纯色、不透明（暗 #FF333335 / 亮 #FFEFEDF0），盖过栏体但低于图标层
                val pillSolid = pillFill
                // 画布要比栏体高：绘制和带 alpha 的图层都会被节点尺寸裁掉，
                // 想让胶囊画到栏体外面，这一层必须更大。父容器会把超高的子元素居中，
                // 所以这里**不加 offset**（加了就会上移两次）。
                val over = 40.dp
                // 宽也要放开：只加高的话左右溢出仍会被裁掉（父容器会把超尺寸的子元素居中）
                val overW = itemWidth * n + PuiBarMetrics.padding * 2 + over * 2
                Box(
                    Modifier
                        .requiredSize(overW, barHeight + over * 2)
                        // 保持完全不透明：胶囊是「实色块」而不是半透明叠色
                        .graphicsLayer { alpha = 1f }
                ) {
                    // 注意：这里**不要**裁切。按住时胶囊要长成一颗完整的、比栏体更大的胶囊
                    // （上下都要溢出去），裁到栏体轮廓就变成了「切边」。
                    Box(Modifier.fillMaxSize()) {
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .then(
                                if (gooOn) Modifier.puiMetaball(blur = 2.5.dp, alphaBoost = 34f)
                                else Modifier
                            )
                    ) {
                        // 一块「托盘」几乎铺满栏高，两端全圆（FlClash 的选中块就是这样）
                        // 按下时纵向涨得比横向多：胶囊会「立起来」、略微溢出栏体上下边
                        val pp = pressP.value
                        val oy = over.toPx()
                        val ox = over.toPx()
                        // 按压缩放对「点按」和「拖拽」都生效：胶囊全程都是放大后的尺寸
                        val plateH = PuiBarMetrics.pillHeight.toPx() * (1f + 0.45f * pp)
                        val top = oy + (size.height - oy * 2f - plateH) / 2f
                        // 两端半圆：FlClash 的选中态就是一颗完整胶囊（不是方圆形）
                        val r = plateH / 2f
                        val beadR0 = plateH / 2f
                        val slot = itemW
                        // 画布原点在栏体左边缘，而 lens/lensFrom 是槽位坐标（0 = 第一格），
                        // 差一个内边距
                        val pad = PuiBarMetrics.padding.toPx()
                        val p = lensTravel.value.coerceIn(0f, 1f)
                        // 照 FlClash 的实测：胶囊**不缩成球**，它是一条宽胶囊整体滑过去，
                        // 起点则留下一个水滴慢慢缩没 —— 这才是那个「液体」的观感。
                        val pillW = (slot + 16.dp.toPx()) * (1f + 0.12f * pp)
                        val fromC = ox + lensFrom + pad + slot / 2f
                        val toC = ox + lens.value + pad + slot / 2f
                        // 胶囊始终是一颗恒定大小的胶囊，中心直接跟着手指（toC）走。
                        // 参考视频里拖动时它并没有被拉长，只是整体平移。
                        val pillC = if (dragAnchor >= 0f) toC else fromC + (toC - fromC) * p
                        val pillSpan = pillW

                        // 端头补边：既要「拖到端头时盖住栏体的圆头」，又不能「按格子跳变导致突然变长」，
                        // 所以外扩量按**连续位置**算 —— 胶囊边离栏体端头越近，补得越多；
                        // 停在中间时补 0，完全不影响长度。
                        // 水平外扩必须等于垂直外扩：(plateH - barH)/2。
                        // 相等时胶囊端头的圆心正好和栏体端头的圆心重合，缝隙变成均匀的一圈，
                        // 也就是「左右间距 == 上下间距」；不等就会一边宽一边窄。
                        val overhangV = 0f
                        val bleedRange = 22.dp.toPx()
                        val barL = ox
                        val barR = ox + size.width - ox * 2f

                        fun plate(centerX: Float, w: Float, index: Int) {
                            if (w > 0.5f) {
                                // 超椭圆胶囊：两端也是连续曲率，和栏体同一套角
                                val rawL = centerX - w / 2f
                                val rawR = centerX + w / 2f
                                // 直接求解：按住时让胶囊外缘正好落在「距栏体边界 overhangV」处，
                                // 与上下留白用同一个值 —— 这样端头的间距才是均匀的一圈。
                                val fadeL = 1f - smooth01((rawL - barL) / bleedRange)
                                val fadeR = 1f - smooth01((barR - rawR) / bleedRange)
                                // 需要补的量 = 当前左边界 − 目标左边界（目标 = 栏体边界外 overhangV）
                                val bl = (rawL - (barL - overhangV)).coerceAtLeast(0f) * pressP.value * fadeL
                                // 右侧是左侧的镜像：目标右边界 = 栏体右边界外 overhangV
                                val br = ((barR + overhangV) - rawR).coerceAtLeast(0f) * pressP.value * fadeR
                                drawSuperellipse(
                                    rect = Rect(rawL - bl, top, rawR + br, top + plateH),
                                    radius = r,
                                    color = pillSolid
                                )
                            }
                        }
                        val srcIndex = (lensFrom / slot).roundToInt().coerceIn(0, n - 1)
                        val dstIndex = (lens.value / slot).roundToInt().coerceIn(0, n - 1)
                        // 整体滑动：宽度不变，只有中心在动（端头外扩按「更近的那一格」算）
                        plate(pillC, pillSpan, 0)

                        // 起点留下的水滴：起步时和胶囊连在一起，胶囊走开后它缩小消失。
                        // 半径峰值约 0.3×托盘高，和视频里那滴水的比例接近。
                        val dropCurve = sin((PI * (p / 0.7f).coerceIn(0f, 1f)).toFloat())
                        // 直径约为托盘的 0.38 倍，位置略低于托盘中心 —— 视频里那滴水挂在图标下缘
                        val dropR = beadR0 * 0.38f * dropCurve * (1f - smooth01((p - 0.45f) / 0.55f))
                        if (dropR > 0.5f) {
                            drawCircle(pillSolid, dropR, Offset(fromC, top + r + plateH * 0.16f))
                        }
                    }
                    }
                }
            }

            // 触点光效：画在玻璃之上、标签之下。位置要从「外层坐标」反算回内层局部坐标，
            // 否则 NavBar 一拉伸光斑就跟着跑偏。
            if (glowAlpha > 0.01f) {
                // 光斑半径 76dp，比栏体本身还大；整条栏体为了「胶囊可溢出」已经不再裁切，
                // 所以这里必须自己 clip 一次，否则光会漏到栏体外面（盖到上面的卡片上）
                Canvas(Modifier.fillMaxSize().clip(shape)) {
                    val px = pullX.value
                    val py = pullY.value
                    val sx = barScaleX(px, py, press.value)
                    val sy = barScaleY(px, py, press.value)
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val tx = px * size.width / 2f
                    val ty = py * size.height / 2f
                    val local = Offset(
                        cx + (glowPos.x - cx - tx) / sx,
                        cy + (glowPos.y - cy - ty) / sy
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = glowAlpha),
                                Color.White.copy(alpha = glowAlpha * 0.45f),
                                Color.White.copy(alpha = 0f)
                            ),
                            center = local,
                            radius = 76.dp.toPx()
                        ),
                        radius = 76.dp.toPx(),
                        center = local
                    )
                }
            }

            // 标签：反向缩放，文字 / 图标不随 NavBar 变形
            Row(
                Modifier
                    // 只加左右：padding 是四边的，写成 .padding(padding) 会把内容区
                    // 上下也各压掉 14dp，标签直接被裁掉一半
                    .padding(horizontal = padding)
                    .graphicsLayer {
                        scaleX = 1f / barScaleX(pullX.value, pullY.value, press.value)
                        scaleY = 1f / barScaleY(pullX.value, pullY.value, press.value)
                    }
            ) {
                items.forEachIndexed { i, label ->
                    val color by animateColorAsState(
                        if (i == hoverIndex) colors.primary else colors.onSurface.copy(alpha = 0.72f),
                        animationSpec = SettleColorSpring,
                        label = "navLabel$i",
                    )
                    Column(
                        Modifier
                            .width(itemWidth)
                            .fillMaxHeight()
                            // 按下项图标轻微放大（和胶囊同步，读 pressP 不触发重组）
                            .graphicsLayer {
                                if (i == hoverIndex) {
                                    val sc = 1f + 0.10f * pressP.value
                                    scaleX = sc
                                    scaleY = sc
                                }
                            }
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                selected = i == hoverIndex
                                onClick {
                                    currentOnSelect(i)
                                    true
                                }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        // ColorOS 17 风格：图标在上、文字在下
                        if (iconContent != null) {
                            iconContent(i, color)
                        } else {
                            PuiIconView(
                                icon = icons.getOrElse(i) {
                                    if (i == 0) PuiIcon.Element else PuiIcon.Brush
                                },
                                tint = color,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = label,
                            color = color,
                            // 行高裁到字号的 1.05 倍并 Trim.Both：
                            // 默认行框含字体上下留白，文字视觉上会偏上，导致胶囊的
                            // 上留白比下留白小一截
                            style = TextStyle(
                                fontSize = 11.sp,
                                lineHeight = 11.5.sp,
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                                lineHeightStyle = LineHeightStyle(
                                    alignment = LineHeightStyle.Alignment.Center,
                                    trim = LineHeightStyle.Trim.Both
                                )
                            )
                        )
                    }
                }
            }
        }
    }
}

/** 顶部模糊带高度 = 状态栏高度 + [extra]。 */
@Composable
fun rememberPuiTopBlurHeight(extra: Dp = 112.dp): Dp = rememberStatusBarHeight() + extra

/**
 * 底部渐隐遮罩：[PuiTopFade] 的镜像 —— 从完全透明渐变到 [color]，贴在底部。
 *
 * 用来让滚动内容在底部操作区（圆形按钮那一排）之前自然淡出，
 * 而不是在某个硬边上被切断。
 */
@Composable
fun BoxScope.PuiBottomFade(
    height: Dp,
    color: Color = MaterialTheme.colorScheme.surface,
    bottomAlpha: Float = 0.92f
) {
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.verticalGradient(
                    listOf(color.copy(alpha = 0f), color.copy(alpha = bottomAlpha))
                )
            )
    )
}

/**
 * 顶部渐隐遮罩：从 [color]（默认 surface）的 [topAlpha] 渐变到完全透明，与模糊区域等高。
 * 放在页面根 Box 里、滚动内容**之后**、导航栏**之前**。
 *
 * 参数与原版 `PuiTopBlur.kt` 保持一致：surface + 0.69。
 */
@Composable
fun BoxScope.PuiTopFade(
    height: Dp,
    color: Color = MaterialTheme.colorScheme.surface,
    // 原来 0.69：一层近乎实色的遮罩，把下面的「渐进模糊」整个盖住了 ——
    // 看起来就像模糊不起作用。压到 0.30，让模糊本身成为主要视觉，遮罩只负责收边。
    topAlpha: Float = 0.30f
) {
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.verticalGradient(
                    listOf(color.copy(alpha = topAlpha), color.copy(alpha = 0f))
                )
            )
    )
}

/** 页面底部留白：让内容能滚出导航栏的遮挡。 */
val PuiNavContentPadding: Dp = 116.dp
