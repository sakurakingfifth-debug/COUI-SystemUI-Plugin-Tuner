package com.panl.pui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/*
 * 底部导航图标（设计稿 Layer.svg / Setting_2.svg）。
 * 多段 alpha 的图形用 fillAlpha 保留层次，颜色由 Icon(tint = ...) 决定。
 */

/** 功能：三层叠片（Layer.svg） */
val PuiLayer: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiLayer",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(19.3697f, 4.89012f)
            lineTo(13.5097f, 2.28012f)
            curveTo(12.6497f, 1.90012f, 11.3497f, 1.90012f, 10.4897f, 2.28012f)
            lineTo(4.62969f, 4.89012f)
            curveTo(3.14969f, 5.55012f, 2.92969f, 6.45012f, 2.92969f, 6.93012f)
            curveTo(2.92969f, 7.41012f, 3.14969f, 8.31012f, 4.62969f, 8.97012f)
            lineTo(10.4897f, 11.5801f)
            curveTo(10.9197f, 11.7701f, 11.4597f, 11.8701f, 11.9997f, 11.8701f)
            curveTo(12.5397f, 11.8701f, 13.0797f, 11.7701f, 13.5097f, 11.5801f)
            lineTo(19.3697f, 8.97012f)
            curveTo(20.8497f, 8.31012f, 21.0697f, 7.41012f, 21.0697f, 6.93012f)
            curveTo(21.0697f, 6.45012f, 20.8597f, 5.55012f, 19.3697f, 4.89012f)
        }
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(12.0003f, 17.04f)
            curveTo(11.6203f, 17.04f, 11.2403f, 16.96f, 10.8903f, 16.81f)
            lineTo(4.15031f, 13.81f)
            curveTo(3.12031f, 13.35f, 2.32031f, 12.12f, 2.32031f, 10.99f)
            curveTo(2.32031f, 10.58f, 2.65031f, 10.25f, 3.06031f, 10.25f)
            curveTo(3.47031f, 10.25f, 3.80031f, 10.58f, 3.80031f, 10.99f)
            curveTo(3.80031f, 11.53f, 4.25031f, 12.23f, 4.75031f, 12.45f)
            lineTo(11.4903f, 15.45f)
            curveTo(11.8103f, 15.59f, 12.1803f, 15.59f, 12.5003f, 15.45f)
            lineTo(19.2403f, 12.45f)
            curveTo(19.7403f, 12.23f, 20.1903f, 11.54f, 20.1903f, 10.99f)
            curveTo(20.1903f, 10.58f, 20.5203f, 10.25f, 20.9303f, 10.25f)
            curveTo(21.3403f, 10.25f, 21.6703f, 10.58f, 21.6703f, 10.99f)
            curveTo(21.6703f, 12.11f, 20.8703f, 13.35f, 19.8403f, 13.81f)
            lineTo(13.1003f, 16.81f)
            curveTo(12.7603f, 16.96f, 12.3803f, 17.04f, 12.0003f, 17.04f)
        }
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(12.0003f, 22.0f)
            curveTo(11.6203f, 22.0f, 11.2403f, 21.92f, 10.8903f, 21.77f)
            lineTo(4.15031f, 18.77f)
            curveTo(3.04031f, 18.28f, 2.32031f, 17.17f, 2.32031f, 15.95f)
            curveTo(2.32031f, 15.54f, 2.65031f, 15.21f, 3.06031f, 15.21f)
            curveTo(3.47031f, 15.21f, 3.80031f, 15.54f, 3.80031f, 15.95f)
            curveTo(3.80031f, 16.58f, 4.17031f, 17.15f, 4.75031f, 17.41f)
            lineTo(11.4903f, 20.41f)
            curveTo(11.8103f, 20.55f, 12.1803f, 20.55f, 12.5003f, 20.41f)
            lineTo(19.2403f, 17.41f)
            curveTo(19.8103f, 17.16f, 20.1903f, 16.58f, 20.1903f, 15.95f)
            curveTo(20.1903f, 15.54f, 20.5203f, 15.21f, 20.9303f, 15.21f)
            curveTo(21.3403f, 15.21f, 21.6703f, 15.54f, 21.6703f, 15.95f)
            curveTo(21.6703f, 17.17f, 20.9503f, 18.27f, 19.8403f, 18.77f)
            lineTo(13.1003f, 21.77f)
            curveTo(12.7603f, 21.92f, 12.3803f, 22.0f, 12.0003f, 22.0f)
        }
    }.build()
}

/** 设置：齿轮 + 中心圆（Setting_2.svg） */
val PuiSetting2: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiSetting2",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(2.0f, 12.8799f)
            verticalLineTo(11.1199f)
            curveTo(2.0f, 10.0799f, 2.85f, 9.21994f, 3.9f, 9.21994f)
            curveTo(5.71f, 9.21994f, 6.45f, 7.93994f, 5.54f, 6.36994f)
            curveTo(5.02f, 5.46994f, 5.33f, 4.29994f, 6.24f, 3.77994f)
            lineTo(7.97f, 2.78994f)
            curveTo(8.76f, 2.31994f, 9.78f, 2.59994f, 10.25f, 3.38994f)
            lineTo(10.36f, 3.57994f)
            curveTo(11.26f, 5.14994f, 12.74f, 5.14994f, 13.65f, 3.57994f)
            lineTo(13.76f, 3.38994f)
            curveTo(14.23f, 2.59994f, 15.25f, 2.31994f, 16.04f, 2.78994f)
            lineTo(17.77f, 3.77994f)
            curveTo(18.68f, 4.29994f, 18.99f, 5.46994f, 18.47f, 6.36994f)
            curveTo(17.56f, 7.93994f, 18.3f, 9.21994f, 20.11f, 9.21994f)
            curveTo(21.15f, 9.21994f, 22.01f, 10.0699f, 22.01f, 11.1199f)
            verticalLineTo(12.8799f)
            curveTo(22.01f, 13.9199f, 21.16f, 14.7799f, 20.11f, 14.7799f)
            curveTo(18.3f, 14.7799f, 17.56f, 16.0599f, 18.47f, 17.6299f)
            curveTo(18.99f, 18.5399f, 18.68f, 19.6999f, 17.77f, 20.2199f)
            lineTo(16.04f, 21.2099f)
            curveTo(15.25f, 21.6799f, 14.23f, 21.3999f, 13.76f, 20.6099f)
            lineTo(13.65f, 20.4199f)
            curveTo(12.75f, 18.8499f, 11.27f, 18.8499f, 10.36f, 20.4199f)
            lineTo(10.25f, 20.6099f)
            curveTo(9.78f, 21.3999f, 8.76f, 21.6799f, 7.97f, 21.2099f)
            lineTo(6.24f, 20.2199f)
            curveTo(5.33f, 19.6999f, 5.02f, 18.5299f, 5.54f, 17.6299f)
            curveTo(6.45f, 16.0599f, 5.71f, 14.7799f, 3.9f, 14.7799f)
            curveTo(2.85f, 14.7799f, 2.0f, 13.9199f, 2.0f, 12.8799f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(12.0f, 15.25f)
            curveTo(13.7949f, 15.25f, 15.25f, 13.7949f, 15.25f, 12.0f)
            curveTo(15.25f, 10.2051f, 13.7949f, 8.75f, 12.0f, 8.75f)
            curveTo(10.2051f, 8.75f, 8.75f, 10.2051f, 8.75f, 12.0f)
            curveTo(8.75f, 13.7949f, 10.2051f, 15.25f, 12.0f, 15.25f)
        }
    }.build()
}
