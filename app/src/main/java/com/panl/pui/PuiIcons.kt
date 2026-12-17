package com.panl.pui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * PUI 图标：Iconsax Duotone Filled 语言的手绘路径。
 *
 * 构造规则（加新图标必须遵守，否则整屏图标会「花」）：
 *  - 纯实心色块，**不用描边勾轮廓**（这一点和 outline 风格是本质区别）；
 *  - 两层同色：主形 100%（main），辅助形 45%（sub）—— Iconsax duotone 就是深浅两块；
 *  - 圆角给得比较足，边缘柔和；
 *  - 24×24 网格，元素留 4%–6% 安全边距。
 *
 * 颜色默认取壁纸动态主色（[LocalWallpaperAccent]），跟着壁纸变。
 * 需要「挖洞」（同心圆环、月牙、托盘）时用 EvenOdd 填充，不要用描边。
 */

enum class PuiIcon {
    // —— 原始 11 个（PadTaskbarMod 里逐个对齐截图还原的） ——
    /** 尺寸 / 布局：左侧高条 + 右侧上下两个方块 */
    Element,

    /** 其他 / 更多：油漆桶 + 刷子 */
    Brush,

    /** 任务栏高度：浅色竖条 + 上下实心箭头 */
    Height,

    /** 图标大小：浅色外框 + 内部实心方块 */
    IconSize,

    /** 触控区：同心圆盘 */
    Touch,

    /** Dock 圆角：内外两层胶囊 */
    Round,

    /** 强制任务栏：手机机身 + 底部任务栏条 */
    Phone,

    /** 两块圆角方块 + 中间通高竖条 */
    Split,

    /** 竖向滑轨：浅色轨道 + 上下两条实心横轨 */
    SliderVertical,

    /** Dock 光效：同心光晕 + 中心高光 */
    Glow,

    /** 已选中：浅色外圆 + 实心内圆 */
    Selected,

    // —— 扩充的通用图标 ——
    Home, Search, Bell, Star, Heart, Palette,
    Grid, List, Folder, Image, Play, Download,
    Share, Lock, User, Clock, Sun, Moon,
    Check, Plus, Close, ChevronRight, Info, Warning,
    Trash, Filter, More
}

/** 24dp 图标，默认取壁纸主色；[tint] 可覆盖。 */
@Composable
fun PuiIconView(icon: PuiIcon, modifier: Modifier = Modifier, tint: Color? = null) {
    val wallpaper = LocalWallpaperAccent.current
    val color = tint
        ?: wallpaper.takeIf { it != Color.Unspecified }
        ?: MaterialTheme.colorScheme.primary
    Canvas(modifier.size(24.dp)) { drawPuiIcon(icon, color) }
}

private fun DrawScope.drawPuiIcon(icon: PuiIcon, color: Color) {
    val s = size.minDimension
    val main = color                        // 主形：实心
    val sub = color.copy(alpha = 0.45f)     // 辅助形：同色 45%

    fun p(x: Float, y: Float) = Offset(s * x, s * y)

    /** 圆角矩形色块。 */
    fun rr(l: Float, t: Float, r: Float, b: Float, rad: Float, c: Color) = drawRoundRect(
        color = c,
        topLeft = p(l, t),
        size = Size(s * (r - l), s * (b - t)),
        cornerRadius = CornerRadius(s * rad, s * rad)
    )

    /** 圆盘。 */
    fun disc(cx: Float, cy: Float, rad: Float, c: Color) = drawCircle(c, s * rad, p(cx, cy))

    /** 圆环（EvenOdd 挖洞，不是描边）。 */
    fun ring(cx: Float, cy: Float, rOut: Float, rIn: Float, c: Color) {
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            addOval(Rect(s * (cx - rOut), s * (cy - rOut), s * (cx + rOut), s * (cy + rOut)))
            addOval(Rect(s * (cx - rIn), s * (cy - rIn), s * (cx + rIn), s * (cy + rIn)))
        }
        drawPath(path, c)
    }

    /** 圆头粗线。 */
    fun bar(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, c: Color) =
        drawLine(c, p(x1, y1), p(x2, y2), strokeWidth = s * w, cap = StrokeCap.Round)

    /** 三角形（实心）。 */
    fun tri(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float, c: Color) {
        drawPath(
            Path().apply {
                moveTo(s * x1, s * y1)
                lineTo(s * x2, s * y2)
                lineTo(s * x3, s * y3)
                close()
            }, c
        )
    }

    /** 圆弧描边（给锁扣、表盘这类必须用弧的地方）。 */
    fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float, w: Float, c: Color) =
        drawArc(
            color = c,
            startAngle = start,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = p(cx - r, cy - r),
            size = Size(s * 2 * r, s * 2 * r),
            style = Stroke(width = s * w, cap = StrokeCap.Round)
        )

    /** 自定义路径。 */
    fun path(c: Color, build: Path.() -> Unit) = drawPath(Path().apply(build), c)

    /** 正多角星。 */
    fun star(cx: Float, cy: Float, rOut: Float, rIn: Float, c: Color) {
        val path = Path()
        val points = 5
        for (i in 0 until points * 2) {
            val r = if (i % 2 == 0) rOut else rIn
            val a = -PI / 2 + i * PI / points
            val x = s * (cx + (r * cos(a)).toFloat())
            val y = s * (cy + (r * sin(a)).toFloat())
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(path, c)
    }

    when (icon) {
        // ---------------- 原始 11 个 ----------------

        PuiIcon.Element -> {
            rr(0.104f, 0.083f, 0.458f, 0.917f, 0.10f, main)
            rr(0.542f, 0.083f, 0.896f, 0.458f, 0.10f, sub)
            rr(0.542f, 0.542f, 0.896f, 0.917f, 0.10f, sub)
        }

        // 油漆桶 + 刷子：按 brush-2.svg 的四条路径逐点还原（原始坐标 ÷24）
        PuiIcon.Brush -> {
            val body = Path().apply {
                moveTo(s * 0.8404f, s * 0.2208f)
                lineTo(s * 0.8204f, s * 0.5838f)
                cubicTo(s * 0.8179f, s * 0.5833f, s * 0.8154f, s * 0.5833f, s * 0.8125f, s * 0.5833f)
                lineTo(s * 0.1875f, s * 0.5833f)
                cubicTo(s * 0.1846f, s * 0.5833f, s * 0.1821f, s * 0.5833f, s * 0.1796f, s * 0.5838f)
                lineTo(s * 0.1596f, s * 0.2208f)
                cubicTo(s * 0.1521f, s * 0.1471f, s * 0.2100f, s * 0.0833f, s * 0.2838f, s * 0.0833f)
                lineTo(s * 0.7163f, s * 0.0833f)
                cubicTo(s * 0.7900f, s * 0.0833f, s * 0.8479f, s * 0.1471f, s * 0.8404f, s * 0.2208f)
                close()
            }
            drawPath(body, sub)

            rr(0.3017f, 0.0833f, 0.3642f, 0.3229f, 0.03125f, main)
            rr(0.4688f, 0.0833f, 0.5313f, 0.1979f, 0.03125f, main)

            val rim = Path().apply {
                moveTo(s * 0.3958f, s * 0.8125f)
                lineTo(s * 0.3958f, s * 0.7500f)
                lineTo(s * 0.1875f, s * 0.7500f)
                cubicTo(s * 0.1646f, s * 0.7500f, s * 0.1438f, s * 0.7408f, s * 0.1288f, s * 0.7254f)
                cubicTo(s * 0.1133f, s * 0.7104f, s * 0.1042f, s * 0.6896f, s * 0.1042f, s * 0.6667f)
                cubicTo(s * 0.1042f, s * 0.6238f, s * 0.1375f, s * 0.5879f, s * 0.1796f, s * 0.5838f)
                cubicTo(s * 0.1821f, s * 0.5833f, s * 0.1846f, s * 0.5833f, s * 0.1875f, s * 0.5833f)
                lineTo(s * 0.8125f, s * 0.5833f)
                cubicTo(s * 0.8154f, s * 0.5833f, s * 0.8179f, s * 0.5833f, s * 0.8204f, s * 0.5838f)
                cubicTo(s * 0.8404f, s * 0.5854f, s * 0.8579f, s * 0.5942f, s * 0.8713f, s * 0.6079f)
                cubicTo(s * 0.8883f, s * 0.6246f, s * 0.8975f, s * 0.6483f, s * 0.8954f, s * 0.6742f)
                cubicTo(s * 0.8917f, s * 0.7179f, s * 0.8521f, s * 0.7500f, s * 0.8079f, s * 0.7500f)
                lineTo(s * 0.6042f, s * 0.7500f)
                lineTo(s * 0.6042f, s * 0.8125f)
                cubicTo(s * 0.6042f, s * 0.8700f, s * 0.5575f, s * 0.9167f, s * 0.5000f, s * 0.9167f)
                cubicTo(s * 0.4425f, s * 0.9167f, s * 0.3958f, s * 0.8700f, s * 0.3958f, s * 0.8125f)
                close()
            }
            drawPath(rim, main)
        }

        // 并排两支箭头：左实心上、右浅色下
        PuiIcon.Height -> {
            rr(0.29f, 0.30f, 0.41f, 0.72f, 0.06f, main)
            tri(0.35f, 0.10f, 0.51f, 0.36f, 0.19f, 0.36f, main)
            rr(0.59f, 0.28f, 0.71f, 0.70f, 0.06f, sub)
            tri(0.65f, 0.90f, 0.49f, 0.64f, 0.81f, 0.64f, sub)
        }

        PuiIcon.IconSize -> {
            rr(0.04f, 0.04f, 0.96f, 0.96f, 0.24f, sub)
            rr(0.30f, 0.30f, 0.70f, 0.70f, 0.10f, main)
        }

        // 同心三层：外环 + 触点 + 淡光晕
        //
        // 原实现是「实心盘 → 45% 盘 → 实心盘」，后画的 45% 盘叠在不透明实心盘上
        // 合成出来还是实色，三层根本看不出来（渲染出来是一个纯色圆）。
        // 这里改成 EvenOdd 圆环，才真的能看出「触点 / 目标」。
        PuiIcon.Touch -> {
            disc(0.50f, 0.50f, 0.46f, color.copy(alpha = 0.12f))
            ring(0.50f, 0.50f, 0.44f, 0.30f, main)
            disc(0.50f, 0.50f, 0.14f, main)
        }

        PuiIcon.Round -> {
            rr(0.02f, 0.22f, 0.98f, 0.78f, 0.28f, sub)
            rr(0.16f, 0.34f, 0.84f, 0.66f, 0.16f, main)
        }

        PuiIcon.Phone -> {
            rr(0.167f, 0.083f, 0.833f, 0.917f, 0.080f, sub)
            rr(0.417f, 0.198f, 0.583f, 0.260f, 0.031f, main)
            disc(0.500f, 0.731f, 0.073f, main)
        }

        PuiIcon.Split -> {
            rr(0.59375f, 0.08333f, 0.65625f, 0.91667f, 0.03125f, main)
            drawPath(
                Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = Rect(s * 0.08333f, s * 0.16667f, s * 0.50000f, s * 0.83333f),
                            topLeft = CornerRadius(s * 0.16667f),
                            bottomLeft = CornerRadius(s * 0.16667f),
                        )
                    )
                }, sub
            )
            drawPath(
                Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = Rect(s * 0.62500f, s * 0.16667f, s * 0.91667f, s * 0.83333f),
                            topRight = CornerRadius(s * 0.16667f),
                            bottomRight = CornerRadius(s * 0.16667f),
                        )
                    )
                }, sub
            )
            rr(0.26042f, 0.32292f, 0.32292f, 0.67708f, 0.03125f, main)
        }

        PuiIcon.SliderVertical -> {
            rr(0.115f, 0.192f, 0.885f, 0.808f, 0.125f, sub)
            rr(0.180f, 0.083f, 0.820f, 0.146f, 0.031f, main)
            rr(0.180f, 0.854f, 0.820f, 0.917f, 0.031f, main)
        }

        PuiIcon.Glow -> {
            disc(0.50f, 0.50f, 0.46f, color.copy(alpha = 0.12f))
            rr(0.455f, 0.02f, 0.545f, 0.17f, 0.045f, sub)
            rr(0.455f, 0.83f, 0.545f, 0.98f, 0.045f, sub)
            rr(0.02f, 0.455f, 0.17f, 0.545f, 0.045f, sub)
            rr(0.83f, 0.455f, 0.98f, 0.545f, 0.045f, sub)
            disc(0.50f, 0.50f, 0.23f, main)
        }

        PuiIcon.Selected -> {
            disc(0.50f, 0.50f, 0.46f, sub)
            disc(0.50f, 0.50f, 0.24f, main)
        }

        // ---------------- 扩充图标 ----------------

        // 房子：屋顶实心三角 + 浅色墙体 + 实心门
        PuiIcon.Home -> {
            rr(0.19f, 0.40f, 0.81f, 0.90f, 0.10f, sub)
            tri(0.50f, 0.06f, 0.03f, 0.52f, 0.97f, 0.52f, main)
            rr(0.42f, 0.62f, 0.58f, 0.90f, 0.04f, main)
        }

        // 放大镜：圆环 + 圆头手柄
        PuiIcon.Search -> {
            ring(0.42f, 0.42f, 0.32f, 0.19f, main)
            bar(0.60f, 0.60f, 0.86f, 0.86f, 0.13f, main)
        }

        // 铃铛：钟形实心 + 浅色钟身 + 实心铃舌
        PuiIcon.Bell -> {
            path(sub) {
                moveTo(s * 0.50f, s * 0.07f)
                cubicTo(s * 0.72f, s * 0.07f, s * 0.80f, s * 0.24f, s * 0.80f, s * 0.44f)
                lineTo(s * 0.80f, s * 0.62f)
                lineTo(s * 0.90f, s * 0.72f)
                lineTo(s * 0.10f, s * 0.72f)
                lineTo(s * 0.20f, s * 0.62f)
                lineTo(s * 0.20f, s * 0.44f)
                cubicTo(s * 0.20f, s * 0.24f, s * 0.28f, s * 0.07f, s * 0.50f, s * 0.07f)
                close()
            }
            disc(0.50f, 0.83f, 0.085f, main)
            disc(0.50f, 0.07f, 0.055f, main)
        }

        // 五角星
        PuiIcon.Star -> star(0.50f, 0.53f, 0.46f, 0.19f, main)

        // 心形
        PuiIcon.Heart -> path(main) {
            moveTo(s * 0.50f, s * 0.87f)
            cubicTo(s * 0.41f, s * 0.78f, s * 0.07f, s * 0.58f, s * 0.07f, s * 0.34f)
            cubicTo(s * 0.07f, s * 0.17f, s * 0.21f, s * 0.09f, s * 0.34f, s * 0.09f)
            cubicTo(s * 0.42f, s * 0.09f, s * 0.47f, s * 0.13f, s * 0.50f, s * 0.18f)
            cubicTo(s * 0.53f, s * 0.13f, s * 0.58f, s * 0.09f, s * 0.66f, s * 0.09f)
            cubicTo(s * 0.79f, s * 0.09f, s * 0.93f, s * 0.17f, s * 0.93f, s * 0.34f)
            cubicTo(s * 0.93f, s * 0.58f, s * 0.59f, s * 0.78f, s * 0.50f, s * 0.87f)
            close()
        }

        // 调色盘：浅色盘身 + 三个颜料点 + 拇指孔
        PuiIcon.Palette -> {
            disc(0.50f, 0.50f, 0.44f, sub)
            disc(0.33f, 0.33f, 0.070f, main)
            disc(0.56f, 0.27f, 0.070f, main)
            disc(0.72f, 0.46f, 0.070f, main)
            disc(0.41f, 0.69f, 0.095f, main)
        }

        // 四宫格
        PuiIcon.Grid -> {
            rr(0.08f, 0.08f, 0.44f, 0.44f, 0.10f, main)
            rr(0.56f, 0.08f, 0.92f, 0.44f, 0.10f, sub)
            rr(0.08f, 0.56f, 0.44f, 0.92f, 0.10f, sub)
            rr(0.56f, 0.56f, 0.92f, 0.92f, 0.10f, main)
        }

        // 列表：圆点 + 横条
        PuiIcon.List -> {
            for (i in 0..2) {
                val y = 0.22f + i * 0.28f
                disc(0.14f, y, 0.065f, main)
                bar(0.33f, y, 0.90f, y, 0.10f, sub)
            }
        }

        // 文件夹：实心标签 + 浅色袋身
        PuiIcon.Folder -> {
            rr(0.08f, 0.30f, 0.92f, 0.84f, 0.10f, sub)
            rr(0.08f, 0.20f, 0.46f, 0.36f, 0.055f, main)
        }

        // 图片：浅色画框 + 实心山 + 太阳
        PuiIcon.Image -> {
            rr(0.06f, 0.14f, 0.94f, 0.86f, 0.14f, sub)
            tri(0.24f, 0.74f, 0.48f, 0.42f, 0.72f, 0.74f, main)
            disc(0.68f, 0.35f, 0.070f, main)
        }

        // 播放：浅色圆 + 实心三角
        PuiIcon.Play -> {
            disc(0.50f, 0.50f, 0.44f, sub)
            tri(0.42f, 0.29f, 0.42f, 0.71f, 0.76f, 0.50f, main)
        }

        // 下载：实心箭头 + 浅色托盘
        PuiIcon.Download -> {
            bar(0.50f, 0.10f, 0.50f, 0.52f, 0.12f, main)
            tri(0.50f, 0.76f, 0.27f, 0.49f, 0.73f, 0.49f, main)
            rr(0.14f, 0.82f, 0.86f, 0.90f, 0.04f, sub)
        }

        // 分享：三个节点 + 两条连线
        PuiIcon.Share -> {
            bar(0.35f, 0.45f, 0.67f, 0.27f, 0.065f, sub)
            bar(0.35f, 0.55f, 0.67f, 0.73f, 0.065f, sub)
            disc(0.76f, 0.22f, 0.115f, main)
            disc(0.76f, 0.78f, 0.115f, main)
            disc(0.26f, 0.50f, 0.115f, main)
        }

        // 锁：浅色锁体 + 实心锁扣 + 实心锁孔
        PuiIcon.Lock -> {
            arc(0.50f, 0.44f, 0.235f, 180f, 180f, 0.11f, main)
            rr(0.17f, 0.44f, 0.83f, 0.90f, 0.12f, sub)
            disc(0.50f, 0.63f, 0.070f, main)
            bar(0.50f, 0.63f, 0.50f, 0.76f, 0.055f, main)
        }

        // 用户：实心头像 + 浅色肩部
        PuiIcon.User -> {
            disc(0.50f, 0.33f, 0.19f, main)
            path(sub) {
                moveTo(s * 0.14f, s * 0.92f)
                lineTo(s * 0.14f, s * 0.82f)
                cubicTo(s * 0.14f, s * 0.67f, s * 0.29f, s * 0.58f, s * 0.50f, s * 0.58f)
                cubicTo(s * 0.71f, s * 0.58f, s * 0.86f, s * 0.67f, s * 0.86f, s * 0.82f)
                lineTo(s * 0.86f, s * 0.92f)
                close()
            }
        }

        // 时钟：浅色表盘 + 实心指针
        PuiIcon.Clock -> {
            ring(0.50f, 0.50f, 0.44f, 0.345f, sub)
            bar(0.50f, 0.50f, 0.50f, 0.26f, 0.075f, main)
            bar(0.50f, 0.50f, 0.67f, 0.60f, 0.075f, main)
        }

        // 太阳：实心圆 + 八道光线
        PuiIcon.Sun -> {
            disc(0.50f, 0.50f, 0.225f, main)
            for (i in 0 until 8) {
                val a = i * PI / 4
                val c = cos(a).toFloat()
                val sn = sin(a).toFloat()
                bar(0.50f + c * 0.33f, 0.50f + sn * 0.33f, 0.50f + c * 0.46f, 0.50f + sn * 0.46f, 0.075f, sub)
            }
        }

        // 月牙：外圆减内圆（EvenOdd）
        PuiIcon.Moon -> {
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                addOval(Rect(s * 0.08f, s * 0.08f, s * 0.92f, s * 0.92f))
                addOval(Rect(s * 0.40f, s * 0.00f, s * 1.10f, s * 0.70f))
            }
            drawPath(path, main)
        }

        // 对勾：浅色圆 + 实心勾
        PuiIcon.Check -> {
            disc(0.50f, 0.50f, 0.44f, sub)
            drawPath(
                Path().apply {
                    moveTo(s * 0.28f, s * 0.52f)
                    lineTo(s * 0.43f, s * 0.68f)
                    lineTo(s * 0.73f, s * 0.33f)
                },
                main,
                style = Stroke(width = s * 0.115f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        PuiIcon.Plus -> {
            bar(0.50f, 0.15f, 0.50f, 0.85f, 0.13f, main)
            bar(0.15f, 0.50f, 0.85f, 0.50f, 0.13f, main)
        }

        PuiIcon.Close -> {
            bar(0.21f, 0.21f, 0.79f, 0.79f, 0.13f, main)
            bar(0.79f, 0.21f, 0.21f, 0.79f, 0.13f, main)
        }

        PuiIcon.ChevronRight -> {
            bar(0.38f, 0.22f, 0.66f, 0.50f, 0.12f, main)
            bar(0.66f, 0.50f, 0.38f, 0.78f, 0.12f, main)
        }

        // 信息：浅色圆 + 实心 i
        PuiIcon.Info -> {
            disc(0.50f, 0.50f, 0.44f, sub)
            disc(0.50f, 0.28f, 0.065f, main)
            bar(0.50f, 0.42f, 0.50f, 0.74f, 0.10f, main)
        }

        // 警告：浅色三角 + 实心叹号
        //
        // 同样不能用「实心三角 + 45% 叹号」—— 45% 叠在实色三角上等于实色，叹号会消失。
        PuiIcon.Warning -> {
            tri(0.50f, 0.07f, 0.04f, 0.90f, 0.96f, 0.90f, sub)
            bar(0.50f, 0.36f, 0.50f, 0.60f, 0.10f, main)
            disc(0.50f, 0.75f, 0.055f, main)
        }

        // 垃圾桶：实心盖 + 浅色桶身 + 实心竖纹
        PuiIcon.Trash -> {
            rr(0.37f, 0.08f, 0.63f, 0.18f, 0.04f, main)
            rr(0.10f, 0.18f, 0.90f, 0.27f, 0.045f, main)
            rr(0.20f, 0.31f, 0.80f, 0.92f, 0.08f, sub)
            bar(0.40f, 0.44f, 0.40f, 0.78f, 0.06f, main)
            bar(0.60f, 0.44f, 0.60f, 0.78f, 0.06f, main)
        }

        // 筛选：三条递减横条
        PuiIcon.Filter -> {
            rr(0.09f, 0.25f, 0.91f, 0.34f, 0.045f, main)
            rr(0.21f, 0.45f, 0.79f, 0.54f, 0.045f, sub)
            rr(0.34f, 0.65f, 0.66f, 0.74f, 0.045f, main)
        }

        // 更多：三个圆点
        PuiIcon.More -> {
            disc(0.20f, 0.50f, 0.085f, main)
            disc(0.50f, 0.50f, 0.085f, main)
            disc(0.80f, 0.50f, 0.085f, sub)
        }
    }
}
