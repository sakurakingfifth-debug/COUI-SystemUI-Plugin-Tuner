package com.panl.pui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 半径与半边长之比 → 超椭圆指数，抄自 Impeller 的 RoundSuperellipse 查表
 * （`round_superellipse_param.cc`，FlClash 的 `_octantFits` 也是这张表）。
 *
 * 关键一条：比值 2.0（半径 = 半边长，也就是胶囊）对应 **n = 2**，即正圆。
 * 之前把 n 固定成 3.6，胶囊两端就成了「方头」—— 和 FlClash 完全不一样就出在这。
 */
private val RATIO_TO_N = floatArrayOf(
    2.0f, 2.0000f,
    2.1f, 2.1835f,
    2.2f, 2.3389f,
    2.3f, 2.4866f,
    2.4f, 2.6223f,
    2.5f, 2.7515f,
    3.0f, 3.3630f,
    3.5f, 4.0865f,
    4.0f, 4.8548f,
    4.5f, 5.6295f,
    5.0f, 6.4302f
)

/** 按「半边长 / 半径」取指数；比值越大越方（半径相对越小）。 */
fun superellipseExponent(halfSide: Float, radius: Float): Float {
    if (radius <= 0.01f) return 2f
    val ratio = (halfSide / radius).coerceIn(2f, 5f)
    var i = 0
    while (i < RATIO_TO_N.size - 4 && ratio > RATIO_TO_N[i + 2]) i += 2
    val r0 = RATIO_TO_N[i]
    val n0 = RATIO_TO_N[i + 1]
    val r1 = RATIO_TO_N[i + 2]
    val n1 = RATIO_TO_N[i + 3]
    val t = if (r1 - r0 <= 0f) 0f else (ratio - r0) / (r1 - r0)
    return n0 + (n1 - n0) * t
}

/** 兼容旧调用：给一个「偏方」的默认值，仅在没有尺寸信息时使用。 */
const val PUI_SQUIRCLE_N = 3.6f

/**
 * 超椭圆（squircle / 连续曲率）矩形。
 *
 * 普通圆角是四分之一圆，曲率在「直边 ↔ 圆弧」的接缝处突变，所以看着像贴上去的一个角；
 * 超椭圆把角做成 |x/r|^n + |y/r|^n = 1 的一段，曲率连续变化 —— 就是 iOS 那种「转得很顺」
 * 的角。n = 2 退化成普通圆角，n 越大越方。
 *
 * FlClash 用的是 Impeller 的 RoundSuperellipse（按半径比查表定 n 再算八分弧），
 * 这里直接用参数方程采样，视觉一致、代码短得多。
 */
@Immutable
class PuiSuperellipseShape(
    private val radius: Dp = 24.dp,
    /** null = 按「半边长 / 半径」自动取（胶囊会自动变成正圆角）。 */
    private val exponent: Float? = null
) : Shape {

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val r = with(density) { radius.toPx() }
            .coerceAtMost(min(size.width, size.height) / 2f)
        if (r <= 0f) return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
        val n = exponent ?: superellipseExponent(min(size.width, size.height) / 2f, r)
        return Outline.Generic(
            superellipsePath(Rect(0f, 0f, size.width, size.height), r, n)
        )
    }

    override fun toString(): String = "PuiSuperellipseShape(radius=$radius, n=$exponent)"
}

/**
 * 生成一块超椭圆圆角矩形（顺时针相邻、逆时针遍历，填充不受影响）。
 *
 * 每角采样 [steps] 段折线。段数不能少：metaball 的「模糊 + alpha 阈值」会把
 * 折线的棱角放大成一圈小波浪（10 段时肉眼可见），48 段后残差 < 0.05px 才干净。
 */
fun superellipsePath(
    rect: Rect,
    radius: Float,
    exponent: Float? = null,
    steps: Int = 48
): Path {
    val r = radius.coerceIn(0f, min(rect.width, rect.height) / 2f)
    val path = Path()
    if (r <= 0f) {
        path.addRect(rect)
        return path
    }
    val n = exponent ?: superellipseExponent(min(rect.width, rect.height) / 2f, r)
    val e = 2f / n
    val l = rect.left
    val t = rect.top
    val rr = rect.right
    val b = rect.bottom

    /**
     * 一段角：圆心 (cx, cy)，sx/sy 指象限方向，φ 从 [from] 到 [to]。
     * 点 = (cx - sx·r·cos^e φ, cy - sy·r·sin^e φ)；φ=0 落在水平切点，φ=π/2 落在垂直切点。
     */
    fun arc(cx: Float, cy: Float, sx: Float, sy: Float, from: Float, to: Float, move: Boolean) {
        for (i in 0..steps) {
            val phi = from + (to - from) * i / steps
            val c = cos(phi).coerceAtLeast(0f).pow(e)
            val s = sin(phi).coerceAtLeast(0f).pow(e)
            val x = cx - sx * r * c
            val y = cy - sy * r * s
            if (move && i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
    }

    val halfPi = PI.toFloat() / 2f
    // 半径等于半高/半宽时（胶囊），两段弧在边上直接相接，中间的直线段长度为零。
    // 这时再 lineTo 会沿原路折返，描出来的路径就带一条「回勾」——必须跳过。
    val hasVertical = rect.height - r * 2f > 0.01f
    val hasHorizontal = rect.width - r * 2f > 0.01f

    // 左上：从上边切点走到左边切点
    arc(l + r, t + r, 1f, 1f, halfPi, 0f, move = true)
    if (hasVertical) path.lineTo(l, b - r)
    // 左下
    arc(l + r, b - r, 1f, -1f, 0f, halfPi, move = false)
    if (hasHorizontal) path.lineTo(rr - r, b)
    // 右下
    arc(rr - r, b - r, -1f, -1f, halfPi, 0f, move = false)
    if (hasVertical) path.lineTo(rr, t + r)
    // 右上
    arc(rr - r, t + r, -1f, 1f, 0f, halfPi, move = false)
    path.close()
    return path
}

/** 在 DrawScope 里直接画一块超椭圆圆角矩形（胶囊形只要把 radius 传成半高）。 */
fun DrawScope.drawSuperellipse(
    rect: Rect,
    radius: Float,
    color: Color,
    exponent: Float? = null,
    steps: Int = 48
) {
    drawPath(superellipsePath(rect, radius, exponent, steps), color)
}
