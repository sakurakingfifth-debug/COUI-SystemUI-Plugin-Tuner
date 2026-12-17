package com.panl.pui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 设计给的搜索图标（Search_Normal_1.svg）。
 *
 * 和 PuiIcon.Search 的区别：这个镜片是 40% 低透明度的实心圆 + 实心手柄，
 * 视觉上更「厚」，在深色底上比纯描边款清楚。
 * 路径直接照抄 SVG，颜色留白，绘制时由 tint 决定。
 */
val PuiSearchNormal: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiSearchNormal",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        // 镜片：实心圆，40% 透明
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(11.5f, 21f)
            curveTo(16.7467f, 21f, 21f, 16.7467f, 21f, 11.5f)
            curveTo(21f, 6.25329f, 16.7467f, 2f, 11.5f, 2f)
            curveTo(6.25329f, 2f, 2f, 6.25329f, 2f, 11.5f)
            curveTo(2f, 16.7467f, 6.25329f, 21f, 11.5f, 21f)
            close()
        }
        // 手柄：实心
        path(fill = SolidColor(Color.White)) {
            moveTo(21.3005f, 22.0001f)
            curveTo(21.1205f, 22.0001f, 20.9405f, 21.9301f, 20.8105f, 21.8001f)
            lineTo(18.9505f, 19.9401f)
            curveTo(18.6805f, 19.6701f, 18.6805f, 19.2301f, 18.9505f, 18.9505f)
            curveTo(19.2205f, 18.6801f, 19.6605f, 18.6801f, 19.9405f, 18.9505f)
            lineTo(21.8005f, 20.8105f)
            curveTo(22.0705f, 21.0801f, 22.0705f, 21.5201f, 21.8005f, 21.8005f)
            curveTo(21.6605f, 21.9301f, 21.4805f, 22.0001f, 21.3005f, 22.0001f)
            close()
        }
    }.build()
}
