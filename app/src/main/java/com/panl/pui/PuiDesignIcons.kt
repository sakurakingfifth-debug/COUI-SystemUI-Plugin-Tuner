package com.panl.pui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 设计稿给的图标（Brush_4.svg / Drop.svg）。
 *
 * 和 [PuiIcon] 的差别：这些是「主形实心 + 辅助形 40%」的双层结构，
 * 描边画不出来，只能走矢量路径。fill 统一白色，绘制时由 tint 上色。
 */

/** 画笔 / 刷子。 */
val PuiBrush4: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiBrush4",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        // 刷头上半部：实心
        path(fill = SolidColor(Color.White)) {
            moveTo(15.5194f, 2.9f)
            curveTo(14.9194f, 2.3f, 14.0494f, 2f, 12.9294f, 2f)
            horizontalLineTo(7.34938f)
            curveTo(5.09938f, 2f, 3.85938f, 3.24f, 3.85938f, 5.49f)
            curveTo(3.85938f, 6.61f, 4.15938f, 7.48f, 4.75938f, 8.08f)
            curveTo(5.35938f, 8.68f, 6.22937f, 8.98f, 7.34938f, 8.98f)
            horizontalLineTo(12.9294f)
            curveTo(15.1794f, 8.98f, 16.4194f, 7.74f, 16.4194f, 5.49f)
            curveTo(16.4194f, 4.37f, 16.1194f, 3.5f, 15.5194f, 2.9f)
            close()
        }
        // 笔杆下端：40%
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(10.6001f, 15.02f)
            horizontalLineTo(9.67008f)
            curveTo(8.72008f, 15.02f, 7.58008f, 15.38f, 7.58008f, 17.11f)
            verticalLineTo(19.9f)
            curveTo(7.58008f, 21.63f, 8.72008f, 21.99f, 9.67008f, 21.99f)
            horizontalLineTo(10.6001f)
            curveTo(11.5501f, 21.99f, 12.6901f, 21.63f, 12.6901f, 19.9f)
            verticalLineTo(17.11f)
            curveTo(12.7001f, 15.39f, 11.5601f, 15.02f, 10.6001f, 15.02f)
            close()
        }
        // 笔身：40%
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(16.6492f, 4.79004f)
            horizontalLineTo(16.3692f)
            curveTo(16.3992f, 5.01004f, 16.4192f, 5.24004f, 16.4192f, 5.49004f)
            curveTo(16.4192f, 5.74004f, 16.3992f, 5.97004f, 16.3692f, 6.19004f)
            horizontalLineTo(16.6492f)
            curveTo(18.7392f, 6.19004f, 18.7392f, 6.47004f, 18.7392f, 8.28004f)
            verticalLineTo(10.14f)
            curveTo(18.7392f, 11.95f, 18.7392f, 12.23f, 16.6492f, 12.23f)
            horizontalLineTo(12.9292f)
            curveTo(9.93922f, 12.23f, 9.50922f, 13.65f, 9.44922f, 15.03f)
            curveTo(9.51922f, 15.03f, 9.59922f, 15.02f, 9.66922f, 15.02f)
            horizontalLineTo(10.5992f)
            curveTo(10.6792f, 15.02f, 10.7592f, 15.03f, 10.8492f, 15.03f)
            curveTo(10.8992f, 14.02f, 11.1892f, 13.62f, 12.9292f, 13.62f)
            horizontalLineTo(16.6492f)
            curveTo(19.8992f, 13.62f, 20.1392f, 12.3f, 20.1392f, 10.13f)
            verticalLineTo(8.28004f)
            curveTo(20.1392f, 6.11004f, 19.8992f, 4.79004f, 16.6492f, 4.79004f)
            close()
        }
    }.build()
}

/** 水滴 / 透明度。 */
val PuiDrop: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiDrop",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        // 左上那片：实心
        path(fill = SolidColor(Color.White)) {
            moveTo(16.5904f, 7.41f)
            lineTo(6.31044f, 17.69f)
            curveTo(5.83044f, 18.17f, 5.01044f, 18.06f, 4.72044f, 17.45f)
            curveTo(4.20044f, 16.38f, 3.90044f, 15.17f, 3.90044f, 13.9f)
            curveTo(3.88044f, 8.38f, 9.48044f, 3.66f, 11.3804f, 2.21f)
            curveTo(11.7504f, 1.93f, 12.2504f, 1.93f, 12.6104f, 2.21f)
            curveTo(13.4804f, 2.87f, 15.1104f, 4.24f, 16.6404f, 6.04f)
            curveTo(16.9804f, 6.44f, 16.9604f, 7.04f, 16.5904f, 7.41f)
            close()
        }
        // 右下那片：40%
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(20.1f, 13.91f)
            curveTo(20.1f, 18.37f, 16.47f, 22f, 12f, 22f)
            curveTo(10.21f, 22f, 8.53996f, 21.42f, 7.18996f, 20.42f)
            curveTo(6.69996f, 20.06f, 6.65996f, 19.34f, 7.08996f, 18.91f)
            lineTo(17.16f, 8.84002f)
            curveTo(17.63f, 8.37002f, 18.42f, 8.47002f, 18.74f, 9.05002f)
            curveTo(19.56f, 10.56f, 20.11f, 12.2f, 20.1f, 13.91f)
            close()
        }
    }.build()
}

/** 关于：徽章形信息图标（Information_2.svg） */
val PuiInformation: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiInformation",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(10.7509f, 2.45007f)
            curveTo(11.4509f, 1.86007f, 12.5809f, 1.86007f, 13.2609f, 2.45007f)
            lineTo(14.8409f, 3.80007f)
            curveTo(15.1409f, 4.05007f, 15.7109f, 4.26007f, 16.1109f, 4.26007f)
            horizontalLineTo(17.8109f)
            curveTo(18.8709f, 4.26007f, 19.7409f, 5.13007f, 19.7409f, 6.19007f)
            verticalLineTo(7.89007f)
            curveTo(19.7409f, 8.29007f, 19.9509f, 8.85007f, 20.2009f, 9.15007f)
            lineTo(21.5509f, 10.7301f)
            curveTo(22.1409f, 11.4301f, 22.1409f, 12.5601f, 21.5509f, 13.2401f)
            lineTo(20.2009f, 14.8201f)
            curveTo(19.9509f, 15.1201f, 19.7409f, 15.6801f, 19.7409f, 16.0801f)
            verticalLineTo(17.7801f)
            curveTo(19.7409f, 18.8401f, 18.8709f, 19.7101f, 17.8109f, 19.7101f)
            horizontalLineTo(16.1109f)
            curveTo(15.7109f, 19.7101f, 15.1509f, 19.9201f, 14.8509f, 20.1701f)
            lineTo(13.2709f, 21.5201f)
            curveTo(12.5709f, 22.1101f, 11.4409f, 22.1101f, 10.7609f, 21.5201f)
            lineTo(9.18086f, 20.1701f)
            curveTo(8.88086f, 19.9201f, 8.31086f, 19.7101f, 7.92086f, 19.7101f)
            horizontalLineTo(6.17086f)
            curveTo(5.11086f, 19.7101f, 4.24086f, 18.8401f, 4.24086f, 17.7801f)
            verticalLineTo(16.0701f)
            curveTo(4.24086f, 15.6801f, 4.04086f, 15.1101f, 3.79086f, 14.8201f)
            lineTo(2.44086f, 13.2301f)
            curveTo(1.86086f, 12.5401f, 1.86086f, 11.4201f, 2.44086f, 10.7301f)
            lineTo(3.79086f, 9.14007f)
            curveTo(4.04086f, 8.84007f, 4.24086f, 8.28007f, 4.24086f, 7.89007f)
            verticalLineTo(6.20007f)
            curveTo(4.24086f, 5.14007f, 5.11086f, 4.27007f, 6.17086f, 4.27007f)
            horizontalLineTo(7.90086f)
            curveTo(8.30086f, 4.27007f, 8.86086f, 4.06007f, 9.16086f, 3.81007f)
            lineTo(10.7509f, 2.45007f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(12.0f, 16.8701f)
            curveTo(11.45f, 16.8701f, 11.0f, 16.4201f, 11.0f, 15.8701f)
            curveTo(11.0f, 15.3201f, 11.44f, 14.8701f, 12.0f, 14.8701f)
            curveTo(12.55f, 14.8701f, 13.0f, 15.3201f, 13.0f, 15.8701f)
            curveTo(13.0f, 16.4201f, 12.56f, 16.8701f, 12.0f, 16.8701f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(12.0f, 13.7199f)
            curveTo(11.59f, 13.7199f, 11.25f, 13.3799f, 11.25f, 12.9699f)
            verticalLineTo(8.12988f)
            curveTo(11.25f, 7.71988f, 11.59f, 7.37988f, 12.0f, 7.37988f)
            curveTo(12.41f, 7.37988f, 12.75f, 7.71988f, 12.75f, 8.12988f)
            verticalLineTo(12.9599f)
            curveTo(12.75f, 13.3799f, 12.42f, 13.7199f, 12.0f, 13.7199f)
        }
    }.build()
}

/** 关于：徽章信息图标（Information (3).svg） */
val PuiInformation3: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiInformation3",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(10.7509f, 2.45007f)
            curveTo(11.4509f, 1.86007f, 12.5809f, 1.86007f, 13.2609f, 2.45007f)
            lineTo(14.8409f, 3.80007f)
            curveTo(15.1409f, 4.05007f, 15.7109f, 4.26007f, 16.1109f, 4.26007f)
            horizontalLineTo(17.8109f)
            curveTo(18.8709f, 4.26007f, 19.7409f, 5.13007f, 19.7409f, 6.19007f)
            verticalLineTo(7.89007f)
            curveTo(19.7409f, 8.29007f, 19.9509f, 8.85007f, 20.2009f, 9.15007f)
            lineTo(21.5509f, 10.7301f)
            curveTo(22.1409f, 11.4301f, 22.1409f, 12.5601f, 21.5509f, 13.2401f)
            lineTo(20.2009f, 14.8201f)
            curveTo(19.9509f, 15.1201f, 19.7409f, 15.6801f, 19.7409f, 16.0801f)
            verticalLineTo(17.7801f)
            curveTo(19.7409f, 18.8401f, 18.8709f, 19.7101f, 17.8109f, 19.7101f)
            horizontalLineTo(16.1109f)
            curveTo(15.7109f, 19.7101f, 15.1509f, 19.9201f, 14.8509f, 20.1701f)
            lineTo(13.2709f, 21.5201f)
            curveTo(12.5709f, 22.1101f, 11.4409f, 22.1101f, 10.7609f, 21.5201f)
            lineTo(9.18086f, 20.1701f)
            curveTo(8.88086f, 19.9201f, 8.31086f, 19.7101f, 7.92086f, 19.7101f)
            horizontalLineTo(6.17086f)
            curveTo(5.11086f, 19.7101f, 4.24086f, 18.8401f, 4.24086f, 17.7801f)
            verticalLineTo(16.0701f)
            curveTo(4.24086f, 15.6801f, 4.04086f, 15.1101f, 3.79086f, 14.8201f)
            lineTo(2.44086f, 13.2301f)
            curveTo(1.86086f, 12.5401f, 1.86086f, 11.4201f, 2.44086f, 10.7301f)
            lineTo(3.79086f, 9.14007f)
            curveTo(4.04086f, 8.84007f, 4.24086f, 8.28007f, 4.24086f, 7.89007f)
            verticalLineTo(6.20007f)
            curveTo(4.24086f, 5.14007f, 5.11086f, 4.27007f, 6.17086f, 4.27007f)
            horizontalLineTo(7.90086f)
            curveTo(8.30086f, 4.27007f, 8.86086f, 4.06007f, 9.16086f, 3.81007f)
            lineTo(10.7509f, 2.45007f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(12.0f, 16.8701f)
            curveTo(11.45f, 16.8701f, 11.0f, 16.4201f, 11.0f, 15.8701f)
            curveTo(11.0f, 15.3201f, 11.44f, 14.8701f, 12.0f, 14.8701f)
            curveTo(12.55f, 14.8701f, 13.0f, 15.3201f, 13.0f, 15.8701f)
            curveTo(13.0f, 16.4201f, 12.56f, 16.8701f, 12.0f, 16.8701f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(12.0f, 13.7199f)
            curveTo(11.59f, 13.7199f, 11.25f, 13.3799f, 11.25f, 12.9699f)
            verticalLineTo(8.12988f)
            curveTo(11.25f, 7.71988f, 11.59f, 7.37988f, 12.0f, 7.37988f)
            curveTo(12.41f, 7.37988f, 12.75f, 7.71988f, 12.75f, 8.12988f)
            verticalLineTo(12.9599f)
            curveTo(12.75f, 13.3799f, 12.42f, 13.7199f, 12.0f, 13.7199f)
        }
    }.build()
}

/** 设备：手机（Smartphone (2).svg） */
val PuiSmartphone: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiSmartphone",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.5f) {
            moveTo(12.0516f, 2.0f)
            curveTo(13.7318f, 1.99999f, 15.0627f, 1.99997f, 16.1043f, 2.14245f)
            curveTo(17.1762f, 2.28908f, 18.0438f, 2.59803f, 18.728f, 3.29418f)
            curveTo(19.4122f, 3.99033f, 19.7159f, 4.87308f, 19.86f, 5.9637f)
            curveTo(20.0f, 7.02342f, 20.0f, 8.37752f, 20.0f, 10.087f)
            verticalLineTo(10.0871f)
            verticalLineTo(13.913f)
            verticalLineTo(13.913f)
            curveTo(20.0f, 15.6225f, 20.0f, 16.9766f, 19.86f, 18.0363f)
            curveTo(19.7159f, 19.1269f, 19.4122f, 20.0097f, 18.728f, 20.7058f)
            curveTo(18.0438f, 21.402f, 17.1762f, 21.7109f, 16.1043f, 21.8575f)
            curveTo(15.0627f, 22.0f, 13.7318f, 22.0f, 12.0517f, 22.0f)
            horizontalLineTo(12.0516f)
            horizontalLineTo(11.9484f)
            horizontalLineTo(11.9483f)
            curveTo(10.2681f, 22.0f, 8.93729f, 22.0f, 7.89575f, 21.8575f)
            curveTo(6.82382f, 21.7109f, 5.95621f, 21.402f, 5.27199f, 20.7058f)
            curveTo(4.58778f, 20.0097f, 4.28413f, 19.1269f, 4.14001f, 18.0363f)
            curveTo(3.99998f, 16.9766f, 3.99999f, 15.6225f, 4.0f, 13.913f)
            verticalLineTo(13.9129f)
            verticalLineTo(10.087f)
            verticalLineTo(10.087f)
            curveTo(3.99999f, 8.3775f, 3.99998f, 7.02343f, 4.14001f, 5.9637f)
            curveTo(4.28413f, 4.87308f, 4.58778f, 3.99033f, 5.27199f, 3.29418f)
            curveTo(5.95621f, 2.59803f, 6.82382f, 2.28908f, 7.89575f, 2.14245f)
            curveTo(8.93731f, 1.99997f, 10.2682f, 1.99999f, 11.9484f, 2.0f)
            horizontalLineTo(11.9484f)
            horizontalLineTo(12.0516f)
            horizontalLineTo(12.0516f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(8.57129f, 18.5112f)
            curveTo(8.57129f, 18.1258f, 8.87829f, 17.8135f, 9.257f, 17.8135f)
            horizontalLineTo(14.7427f)
            curveTo(15.1214f, 17.8135f, 15.4284f, 18.1258f, 15.4284f, 18.5112f)
            curveTo(15.4284f, 18.8965f, 15.1214f, 19.2088f, 14.7427f, 19.2088f)
            horizontalLineTo(9.257f)
            curveTo(8.87829f, 19.2088f, 8.57129f, 18.8965f, 8.57129f, 18.5112f)
        }
    }.build()
}

/** 项目：代码块（Code_1 (2).svg） */
val PuiCode: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiCode",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(22.0f, 8.0f)
            verticalLineTo(16.19f)
            curveTo(22.0f, 19.83f, 19.83f, 22.0f, 16.19f, 22.0f)
            horizontalLineTo(7.81f)
            curveTo(4.17f, 22.0f, 2.0f, 19.83f, 2.0f, 16.19f)
            verticalLineTo(8.01f)
            lineTo(22.0f, 8.0f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(9.00094f, 17.7499f)
            curveTo(8.89094f, 17.7499f, 8.77094f, 17.7199f, 8.67094f, 17.6699f)
            curveTo(7.90094f, 17.2799f, 7.24094f, 16.6999f, 6.76094f, 15.9799f)
            curveTo(6.36094f, 15.3799f, 6.36094f, 14.6099f, 6.76094f, 14.0099f)
            curveTo(7.24094f, 13.2899f, 7.90094f, 12.7099f, 8.67094f, 12.3299f)
            curveTo(9.04094f, 12.1399f, 9.49094f, 12.2999f, 9.68094f, 12.6699f)
            curveTo(9.87094f, 13.0399f, 9.72094f, 13.4899f, 9.34094f, 13.6799f)
            curveTo(8.80094f, 13.9499f, 8.34094f, 14.3599f, 8.01094f, 14.8599f)
            curveTo(7.95094f, 14.9499f, 7.95094f, 15.0699f, 8.01094f, 15.1699f)
            curveTo(8.34094f, 15.6699f, 8.80094f, 16.0799f, 9.34094f, 16.3499f)
            curveTo(9.71094f, 16.5399f, 9.86094f, 16.9899f, 9.68094f, 17.3599f)
            curveTo(9.54094f, 17.5999f, 9.27094f, 17.7499f, 9.00094f, 17.7499f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(15.2092f, 17.7499f)
            curveTo(14.9292f, 17.7499f, 14.6692f, 17.5999f, 14.5392f, 17.3399f)
            curveTo(14.3492f, 16.9699f, 14.4992f, 16.5199f, 14.8792f, 16.3299f)
            curveTo(15.4192f, 16.0599f, 15.8792f, 15.6499f, 16.2092f, 15.1499f)
            curveTo(16.2692f, 15.0599f, 16.2692f, 14.9399f, 16.2092f, 14.8399f)
            curveTo(15.8792f, 14.3399f, 15.4192f, 13.9299f, 14.8792f, 13.6599f)
            curveTo(14.5092f, 13.4699f, 14.3592f, 13.0199f, 14.5392f, 12.6499f)
            curveTo(14.7292f, 12.2799f, 15.1792f, 12.1299f, 15.5492f, 12.3099f)
            curveTo(16.3192f, 12.6999f, 16.9792f, 13.2799f, 17.4592f, 13.9999f)
            curveTo(17.8592f, 14.5999f, 17.8592f, 15.3699f, 17.4592f, 15.9699f)
            curveTo(16.9792f, 16.6899f, 16.3192f, 17.2699f, 15.5492f, 17.6499f)
            curveTo(15.4292f, 17.7199f, 15.3192f, 17.7499f, 15.2092f, 17.7499f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(22.0f, 7.81f)
            verticalLineTo(8.0f)
            lineTo(2.0f, 8.01f)
            verticalLineTo(7.81f)
            curveTo(2.0f, 4.17f, 4.17f, 2.0f, 7.81f, 2.0f)
            horizontalLineTo(16.19f)
            curveTo(19.83f, 2.0f, 22.0f, 4.17f, 22.0f, 7.81f)
        }
    }.build()
}

/** 系统界面入口（Element_4.svg） */
val PuiElement4: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiElement4",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(21.5f, 10.9f)
            verticalLineTo(4.1f)
            curveTo(21.5f, 2.6f, 20.86f, 2.0f, 19.27f, 2.0f)
            horizontalLineTo(15.23f)
            curveTo(13.64f, 2.0f, 13.0f, 2.6f, 13.0f, 4.1f)
            verticalLineTo(10.9f)
            curveTo(13.0f, 12.4f, 13.64f, 13.0f, 15.23f, 13.0f)
            horizontalLineTo(19.27f)
            curveTo(20.86f, 13.0f, 21.5f, 12.4f, 21.5f, 10.9f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(11.0f, 13.1f)
            verticalLineTo(19.9f)
            curveTo(11.0f, 21.4f, 10.36f, 22.0f, 8.77f, 22.0f)
            horizontalLineTo(4.73f)
            curveTo(3.14f, 22.0f, 2.5f, 21.4f, 2.5f, 19.9f)
            verticalLineTo(13.1f)
            curveTo(2.5f, 11.6f, 3.14f, 11.0f, 4.73f, 11.0f)
            horizontalLineTo(8.77f)
            curveTo(10.36f, 11.0f, 11.0f, 11.6f, 11.0f, 13.1f)
        }
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(21.5f, 19.9f)
            verticalLineTo(17.1f)
            curveTo(21.5f, 15.6f, 20.86f, 15.0f, 19.27f, 15.0f)
            horizontalLineTo(15.23f)
            curveTo(13.64f, 15.0f, 13.0f, 15.6f, 13.0f, 17.1f)
            verticalLineTo(19.9f)
            curveTo(13.0f, 21.4f, 13.64f, 22.0f, 15.23f, 22.0f)
            horizontalLineTo(19.27f)
            curveTo(20.86f, 22.0f, 21.5f, 21.4f, 21.5f, 19.9f)
        }
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(11.0f, 6.9f)
            verticalLineTo(4.1f)
            curveTo(11.0f, 2.6f, 10.36f, 2.0f, 8.77f, 2.0f)
            horizontalLineTo(4.73f)
            curveTo(3.14f, 2.0f, 2.5f, 2.6f, 2.5f, 4.1f)
            verticalLineTo(6.9f)
            curveTo(2.5f, 8.4f, 3.14f, 9.0f, 4.73f, 9.0f)
            horizontalLineTo(8.77f)
            curveTo(10.36f, 9.0f, 11.0f, 8.4f, 11.0f, 6.9f)
        }
    }.build()
}

/** 相机入口（Camera_Minimalistic (2).svg） */
val PuiCameraMini: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiCameraMini",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.5f) {
            moveTo(9.77778f, 21.0f)
            horizontalLineTo(14.2222f)
            curveTo(17.3433f, 21.0f, 18.9038f, 21.0f, 20.0248f, 20.2777f)
            curveTo(20.51f, 19.965f, 20.9267f, 19.5632f, 21.251f, 19.0953f)
            curveTo(22.0f, 18.0143f, 22.0f, 16.5095f, 22.0f, 13.4999f)
            curveTo(22.0f, 10.4903f, 21.9998f, 8.9857f, 21.2508f, 7.90473f)
            curveTo(20.9266f, 7.43676f, 20.5099f, 7.03497f, 20.0246f, 6.72228f)
            curveTo(18.9036f, 6.0f, 17.3431f, 6.0f, 14.2221f, 6.0f)
            horizontalLineTo(9.77761f)
            curveTo(6.65659f, 6.0f, 5.09607f, 6.0f, 3.97508f, 6.72228f)
            curveTo(3.48979f, 7.03497f, 3.07312f, 7.43676f, 2.74886f, 7.90473f)
            curveTo(2.0f, 8.98547f, 2.0f, 10.4896f, 2.0f, 13.4979f)
            lineTo(2.0f, 13.4999f)
            curveTo(2.0f, 16.5095f, 2.0f, 18.0143f, 2.74902f, 19.0953f)
            curveTo(3.07328f, 19.5632f, 3.48995f, 19.965f, 3.97524f, 20.2777f)
            curveTo(5.09624f, 21.0f, 6.65675f, 21.0f, 9.77778f, 21.0f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(12.0f, 9.48242f)
            curveTo(14.3011f, 9.48242f, 16.1668f, 11.2811f, 16.167f, 13.5f)
            curveTo(16.167f, 15.719f, 14.3012f, 17.5186f, 12.0f, 17.5186f)
            curveTo(9.69889f, 17.5185f, 7.83301f, 15.719f, 7.83301f, 13.5f)
            curveTo(7.8332f, 11.2812f, 9.69901f, 9.48251f, 12.0f, 9.48242f)
            moveTo(12.0f, 11.0898f)
            curveTo(10.6195f, 11.0899f, 9.50019f, 12.1688f, 9.5f, 13.5f)
            curveTo(9.5f, 14.8314f, 10.6194f, 15.911f, 12.0f, 15.9111f)
            curveTo(13.3807f, 15.9111f, 14.5f, 14.8314f, 14.5f, 13.5f)
            curveTo(14.4998f, 12.1687f, 13.3806f, 11.0898f, 12.0f, 11.0898f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(18.667f, 9.48242f)
            curveTo(19.1272f, 9.48251f, 19.5f, 9.84238f, 19.5f, 10.2861f)
            curveTo(19.4999f, 10.7298f, 19.1271f, 11.0898f, 18.667f, 11.0898f)
            horizontalLineTo(18.1113f)
            lineTo(18.0264f, 11.085f)
            curveTo(17.6061f, 11.0439f, 17.2784f, 10.7022f, 17.2783f, 10.2861f)
            curveTo(17.2783f, 9.84233f, 17.6511f, 9.48242f, 18.1113f, 9.48242f)
            horizontalLineTo(18.667f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(15.0771f, 3.0f)
            curveTo(15.5868f, 3.00013f, 16.0f, 3.4478f, 16.0f, 4.0f)
            curveTo(16.0f, 4.5522f, 15.5868f, 4.99987f, 15.0771f, 5.0f)
            horizontalLineTo(8.92285f)
            curveTo(8.41315f, 4.99987f, 8.0f, 4.5522f, 8.0f, 4.0f)
            curveTo(8.0f, 3.4478f, 8.41315f, 3.00013f, 8.92285f, 3.0f)
            horizontalLineTo(15.0771f)
        }
    }.build()
}

/** 相册入口（Gallery (1).svg） */
val PuiGallery: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiGallery",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(22.0f, 7.81f)
            verticalLineTo(13.9f)
            lineTo(20.37f, 12.5f)
            curveTo(19.59f, 11.83f, 18.33f, 11.83f, 17.55f, 12.5f)
            lineTo(13.39f, 16.07f)
            curveTo(12.61f, 16.74f, 11.35f, 16.74f, 10.57f, 16.07f)
            lineTo(10.23f, 15.79f)
            curveTo(9.52f, 15.17f, 8.39f, 15.11f, 7.59f, 15.65f)
            lineTo(2.67f, 18.95f)
            lineTo(2.56f, 19.03f)
            curveTo(2.19f, 18.23f, 2.0f, 17.28f, 2.0f, 16.19f)
            verticalLineTo(7.81f)
            curveTo(2.0f, 4.17f, 4.17f, 2.0f, 7.81f, 2.0f)
            horizontalLineTo(16.19f)
            curveTo(19.83f, 2.0f, 22.0f, 4.17f, 22.0f, 7.81f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(8.99914f, 10.3801f)
            curveTo(10.3136f, 10.3801f, 11.3791f, 9.31456f, 11.3791f, 8.00012f)
            curveTo(11.3791f, 6.68568f, 10.3136f, 5.62012f, 8.99914f, 5.62012f)
            curveTo(7.6847f, 5.62012f, 6.61914f, 6.68568f, 6.61914f, 8.00012f)
            curveTo(6.61914f, 9.31456f, 7.6847f, 10.3801f, 8.99914f, 10.3801f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(22.0005f, 13.9001f)
            verticalLineTo(16.1901f)
            curveTo(22.0005f, 19.8301f, 19.8305f, 22.0001f, 16.1905f, 22.0001f)
            horizontalLineTo(7.81055f)
            curveTo(5.26055f, 22.0001f, 3.42055f, 20.9301f, 2.56055f, 19.0301f)
            lineTo(2.67055f, 18.9501f)
            lineTo(7.59055f, 15.6501f)
            curveTo(8.39055f, 15.1101f, 9.52055f, 15.1701f, 10.2305f, 15.7901f)
            lineTo(10.5705f, 16.0701f)
            curveTo(11.3505f, 16.7401f, 12.6105f, 16.7401f, 13.3905f, 16.0701f)
            lineTo(17.5505f, 12.5001f)
            curveTo(18.3305f, 11.8301f, 19.5905f, 11.8301f, 20.3705f, 12.5001f)
            lineTo(22.0005f, 13.9001f)
        }
    }.build()
}

/** 全面屏手势：竖向胶囊（Row_Vertical (2).svg） */
val PuiRowVertical: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiRowVertical",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(19.9f, 13.5f)
            horizontalLineTo(4.1f)
            curveTo(2.6f, 13.5f, 2.0f, 14.14f, 2.0f, 15.73f)
            verticalLineTo(19.77f)
            curveTo(2.0f, 21.36f, 2.6f, 22.0f, 4.1f, 22.0f)
            horizontalLineTo(19.9f)
            curveTo(21.4f, 22.0f, 22.0f, 21.36f, 22.0f, 19.77f)
            verticalLineTo(15.73f)
            curveTo(22.0f, 14.14f, 21.4f, 13.5f, 19.9f, 13.5f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(19.9f, 2.0f)
            horizontalLineTo(4.1f)
            curveTo(2.6f, 2.0f, 2.0f, 2.64f, 2.0f, 4.23f)
            verticalLineTo(8.27f)
            curveTo(2.0f, 9.86f, 2.6f, 10.5f, 4.1f, 10.5f)
            horizontalLineTo(19.9f)
            curveTo(21.4f, 10.5f, 22.0f, 9.86f, 22.0f, 8.27f)
            verticalLineTo(4.23f)
            curveTo(22.0f, 2.64f, 21.4f, 2.0f, 19.9f, 2.0f)
        }
    }.build()
}

/** 时长：时钟（Clock_1 (1).svg） */
val PuiClock: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiClock",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(12.0f, 22.0f)
            curveTo(17.5228f, 22.0f, 22.0f, 17.5228f, 22.0f, 12.0f)
            curveTo(22.0f, 6.47715f, 17.5228f, 2.0f, 12.0f, 2.0f)
            curveTo(6.47715f, 2.0f, 2.0f, 6.47715f, 2.0f, 12.0f)
            curveTo(2.0f, 17.5228f, 6.47715f, 22.0f, 12.0f, 22.0f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(15.7106f, 15.93f)
            curveTo(15.5806f, 15.93f, 15.4506f, 15.9f, 15.3306f, 15.82f)
            lineTo(12.2306f, 13.97f)
            curveTo(11.4606f, 13.51f, 10.8906f, 12.5f, 10.8906f, 11.61f)
            verticalLineTo(7.51001f)
            curveTo(10.8906f, 7.10001f, 11.2306f, 6.76001f, 11.6406f, 6.76001f)
            curveTo(12.0506f, 6.76001f, 12.3906f, 7.10001f, 12.3906f, 7.51001f)
            verticalLineTo(11.61f)
            curveTo(12.3906f, 11.97f, 12.6906f, 12.5f, 13.0006f, 12.68f)
            lineTo(16.1006f, 14.53f)
            curveTo(16.4606f, 14.74f, 16.5706f, 15.2f, 16.3606f, 15.56f)
            curveTo(16.2106f, 15.8f, 15.9606f, 15.93f, 15.7106f, 15.93f)
        }
    }.build()
}

/** 透明样式：台灯（Lamp_On.svg） */
val PuiLampOn: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiLampOn",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(19.2107f, 6.36001f)
            curveTo(18.1707f, 4.26001f, 16.1607f, 2.71001f, 13.8307f, 2.20001f)
            curveTo(11.3907f, 1.66001f, 8.8907f, 2.24001f, 6.9807f, 3.78001f)
            curveTo(5.0607f, 5.31001f, 3.9707f, 7.60001f, 3.9707f, 10.05f)
            curveTo(3.9707f, 12.64f, 5.5207f, 15.35f, 7.8607f, 16.92f)
            verticalLineTo(17.75f)
            curveTo(7.8507f, 18.03f, 7.8407f, 18.46f, 8.1807f, 18.81f)
            curveTo(8.5307f, 19.17f, 9.0507f, 19.21f, 9.4607f, 19.21f)
            horizontalLineTo(14.5907f)
            curveTo(15.1307f, 19.21f, 15.5407f, 19.06f, 15.8207f, 18.78f)
            curveTo(16.2007f, 18.39f, 16.1907f, 17.89f, 16.1807f, 17.62f)
            verticalLineTo(16.92f)
            curveTo(19.2807f, 14.83f, 21.2307f, 10.42f, 19.2107f, 6.36001f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(15.2592f, 21.9999f)
            curveTo(15.1992f, 21.9999f, 15.1292f, 21.9899f, 15.0692f, 21.9699f)
            curveTo(13.0592f, 21.3999f, 10.9492f, 21.3999f, 8.93918f, 21.9699f)
            curveTo(8.56918f, 22.0699f, 8.17918f, 21.8599f, 8.07918f, 21.4899f)
            curveTo(7.96918f, 21.1199f, 8.18918f, 20.7299f, 8.55918f, 20.6299f)
            curveTo(10.8192f, 19.9899f, 13.1992f, 19.9899f, 15.4592f, 20.6299f)
            curveTo(15.8292f, 20.7399f, 16.0492f, 21.1199f, 15.9392f, 21.4899f)
            curveTo(15.8392f, 21.7999f, 15.5592f, 21.9999f, 15.2592f, 21.9999f)
        }
    }.build()
}

/** 展开卡片底色：横向双条（Row_Vertical (3).svg） */
val PuiCardBg: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiCardBg",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(19.9f, 13.5f)
            horizontalLineTo(4.1f)
            curveTo(2.6f, 13.5f, 2.0f, 14.14f, 2.0f, 15.73f)
            verticalLineTo(19.77f)
            curveTo(2.0f, 21.36f, 2.6f, 22.0f, 4.1f, 22.0f)
            horizontalLineTo(19.9f)
            curveTo(21.4f, 22.0f, 22.0f, 21.36f, 22.0f, 19.77f)
            verticalLineTo(15.73f)
            curveTo(22.0f, 14.14f, 21.4f, 13.5f, 19.9f, 13.5f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(19.9f, 2.0f)
            horizontalLineTo(4.1f)
            curveTo(2.6f, 2.0f, 2.0f, 2.64f, 2.0f, 4.23f)
            verticalLineTo(8.27f)
            curveTo(2.0f, 9.86f, 2.6f, 10.5f, 4.1f, 10.5f)
            horizontalLineTo(19.9f)
            curveTo(21.4f, 10.5f, 22.0f, 9.86f, 22.0f, 8.27f)
            verticalLineTo(4.23f)
            curveTo(22.0f, 2.64f, 21.4f, 2.0f, 19.9f, 2.0f)
        }
    }.build()
}

/** 上下高度（Slider_Vertical.svg） */
val PuiSliderVertical: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiSliderVertical",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(18.9405f, 3.5f)
            horizontalLineTo(5.06055f)
            curveTo(4.65055f, 3.5f, 4.31055f, 3.16f, 4.31055f, 2.75f)
            curveTo(4.31055f, 2.34f, 4.65055f, 2.0f, 5.06055f, 2.0f)
            horizontalLineTo(18.9405f)
            curveTo(19.3505f, 2.0f, 19.6905f, 2.34f, 19.6905f, 2.75f)
            curveTo(19.6905f, 3.16f, 19.3505f, 3.5f, 18.9405f, 3.5f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(18.9405f, 22.0f)
            horizontalLineTo(5.06055f)
            curveTo(4.65055f, 22.0f, 4.31055f, 21.66f, 4.31055f, 21.25f)
            curveTo(4.31055f, 20.84f, 4.65055f, 20.5f, 5.06055f, 20.5f)
            horizontalLineTo(18.9405f)
            curveTo(19.3505f, 20.5f, 19.6905f, 20.84f, 19.6905f, 21.25f)
            curveTo(19.6905f, 21.66f, 19.3505f, 22.0f, 18.9405f, 22.0f)
        }
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(2.75f, 7.6001f)
            verticalLineTo(16.4001f)
            curveTo(2.75f, 18.0601f, 4.09f, 19.4001f, 5.75f, 19.4001f)
            horizontalLineTo(18.25f)
            curveTo(19.91f, 19.4001f, 21.25f, 18.0601f, 21.25f, 16.4001f)
            verticalLineTo(7.6001f)
            curveTo(21.25f, 5.9401f, 19.91f, 4.6001f, 18.25f, 4.6001f)
            horizontalLineTo(5.75f)
            curveTo(4.09f, 4.6001f, 2.75f, 5.9401f, 2.75f, 7.6001f)
        }
    }.build()
}

/** 左右宽度（Slider_Horizontal.svg） */
val PuiSliderHorizontal: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiSliderHorizontal",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(3.5f, 5.06006f)
            verticalLineTo(18.9401f)
            curveTo(3.5f, 19.3501f, 3.16f, 19.6901f, 2.75f, 19.6901f)
            curveTo(2.34f, 19.6901f, 2.0f, 19.3501f, 2.0f, 18.9401f)
            verticalLineTo(5.06006f)
            curveTo(2.0f, 4.65006f, 2.34f, 4.31006f, 2.75f, 4.31006f)
            curveTo(3.16f, 4.31006f, 3.5f, 4.65006f, 3.5f, 5.06006f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(22.0f, 5.06006f)
            verticalLineTo(18.9401f)
            curveTo(22.0f, 19.3501f, 21.66f, 19.6901f, 21.25f, 19.6901f)
            curveTo(20.84f, 19.6901f, 20.5f, 19.3501f, 20.5f, 18.9401f)
            verticalLineTo(5.06006f)
            curveTo(20.5f, 4.65006f, 20.84f, 4.31006f, 21.25f, 4.31006f)
            curveTo(21.66f, 4.31006f, 22.0f, 4.65006f, 22.0f, 5.06006f)
        }
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(7.59961f, 21.25f)
            horizontalLineTo(16.3996f)
            curveTo(18.0596f, 21.25f, 19.3996f, 19.91f, 19.3996f, 18.25f)
            verticalLineTo(5.75f)
            curveTo(19.3996f, 4.09f, 18.0596f, 2.75f, 16.3996f, 2.75f)
            horizontalLineTo(7.59961f)
            curveTo(5.93961f, 2.75f, 4.59961f, 4.09f, 4.59961f, 5.75f)
            verticalLineTo(18.25f)
            curveTo(4.59961f, 19.91f, 5.93961f, 21.25f, 7.59961f, 21.25f)
        }
    }.build()
}

/** 背景模糊（Blur (2).svg） */
val PuiBlur: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiBlur",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(12.6103f, 2.21f)
            curveTo(12.2503f, 1.93f, 11.7503f, 1.93f, 11.3903f, 2.21f)
            curveTo(9.49032f, 3.66f, 3.88028f, 8.39f, 3.91028f, 13.9f)
            curveTo(3.91028f, 18.36f, 7.54031f, 22.0f, 12.0103f, 22.0f)
            curveTo(16.4803f, 22.0f, 20.1103f, 18.37f, 20.1103f, 13.91f)
            curveTo(20.1203f, 8.48f, 14.5003f, 3.67f, 12.6103f, 2.21f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(20.09f, 14.2f)
            curveTo(20.07f, 14.81f, 19.98f, 15.41f, 19.82f, 15.99f)
            lineTo(12.75f, 19.43f)
            verticalLineTo(21.97f)
            curveTo(12.5f, 21.99f, 12.25f, 22.0f, 12.0f, 22.0f)
            curveTo(11.75f, 22.0f, 11.5f, 21.99f, 11.25f, 21.97f)
            verticalLineTo(2.31f)
            curveTo(11.3f, 2.27f, 11.34f, 2.24f, 11.38f, 2.21f)
            curveTo(11.75f, 1.93f, 12.25f, 1.93f, 12.61f, 2.21f)
            curveTo(12.65f, 2.24f, 12.7f, 2.28f, 12.75f, 2.32f)
            verticalLineTo(7.76f)
            lineTo(16.53f, 5.92f)
            curveTo(16.86f, 6.3f, 17.17f, 6.69f, 17.48f, 7.1f)
            curveTo(17.44f, 7.14f, 17.4f, 7.17f, 17.35f, 7.19f)
            lineTo(12.75f, 9.43f)
            verticalLineTo(12.76f)
            lineTo(19.04f, 9.7f)
            curveTo(19.05f, 9.7f, 19.05f, 9.69f, 19.06f, 9.69f)
            curveTo(19.28f, 10.14f, 19.47f, 10.6f, 19.62f, 11.08f)
            lineTo(12.75f, 14.43f)
            verticalLineTo(17.76f)
            lineTo(19.37f, 14.54f)
            lineTo(20.09f, 14.2f)
        }
    }.build()
}

/** 长滑返回手势（Kanban.svg） */
val PuiKanban: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiKanban",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(10.5f, 19.9f)
            verticalLineTo(4.1f)
            curveTo(10.5f, 2.6f, 9.86f, 2.0f, 8.27f, 2.0f)
            horizontalLineTo(4.23f)
            curveTo(2.64f, 2.0f, 2.0f, 2.6f, 2.0f, 4.1f)
            verticalLineTo(19.9f)
            curveTo(2.0f, 21.4f, 2.64f, 22.0f, 4.23f, 22.0f)
            horizontalLineTo(8.27f)
            curveTo(9.86f, 22.0f, 10.5f, 21.4f, 10.5f, 19.9f)
        }
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(22.0f, 12.9f)
            verticalLineTo(4.1f)
            curveTo(22.0f, 2.6f, 21.36f, 2.0f, 19.77f, 2.0f)
            horizontalLineTo(15.73f)
            curveTo(14.14f, 2.0f, 13.5f, 2.6f, 13.5f, 4.1f)
            verticalLineTo(12.9f)
            curveTo(13.5f, 14.4f, 14.14f, 15.0f, 15.73f, 15.0f)
            horizontalLineTo(19.77f)
            curveTo(21.36f, 15.0f, 22.0f, 14.4f, 22.0f, 12.9f)
        }
    }.build()
}

/** 选中态：圆形对勾（Check_Circle.svg） */
val PuiCheckCircle: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiCheckCircle",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.5f) {
            moveTo(22.0f, 12.0f)
            curveTo(22.0f, 17.5228f, 17.5228f, 22.0f, 12.0f, 22.0f)
            curveTo(6.47715f, 22.0f, 2.0f, 17.5228f, 2.0f, 12.0f)
            curveTo(2.0f, 6.47715f, 6.47715f, 2.0f, 12.0f, 2.0f)
            curveTo(17.5228f, 2.0f, 22.0f, 6.47715f, 22.0f, 12.0f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(16.0303f, 8.96967f)
            curveTo(16.3232f, 9.26256f, 16.3232f, 9.73744f, 16.0303f, 10.0303f)
            lineTo(11.0303f, 15.0303f)
            curveTo(10.7374f, 15.3232f, 10.2626f, 15.3232f, 9.96967f, 15.0303f)
            lineTo(7.96967f, 13.0303f)
            curveTo(7.67678f, 12.7374f, 7.67678f, 12.2626f, 7.96967f, 11.9697f)
            curveTo(8.26256f, 11.6768f, 8.73744f, 11.6768f, 9.03033f, 11.9697f)
            lineTo(10.5f, 13.4393f)
            lineTo(12.7348f, 11.2045f)
            lineTo(14.9697f, 8.96967f)
            curveTo(15.2626f, 8.67678f, 15.7374f, 8.67678f, 16.0303f, 8.96967f)
        }
    }.build()
}

/** 多语言（Language_Circle.svg） */
val PuiLanguageCircle: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiLanguageCircle",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(fill = SolidColor(Color.White), fillAlpha = 0.4f) {
            moveTo(12.0f, 22.0f)
            curveTo(17.5228f, 22.0f, 22.0f, 17.5228f, 22.0f, 12.0f)
            curveTo(22.0f, 6.47715f, 17.5228f, 2.0f, 12.0f, 2.0f)
            curveTo(6.47715f, 2.0f, 2.0f, 6.47715f, 2.0f, 12.0f)
            curveTo(2.0f, 17.5228f, 6.47715f, 22.0f, 12.0f, 22.0f)
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(17.0002f, 15.97f)
            curveTo(15.6902f, 15.97f, 14.4402f, 15.37f, 13.4402f, 14.26f)
            curveTo(14.4302f, 12.99f, 15.0702f, 11.42f, 15.2102f, 9.70004f)
            horizontalLineTo(16.9902f)
            curveTo(17.4002f, 9.70004f, 17.7402f, 9.36004f, 17.7402f, 8.95004f)
            curveTo(17.7402f, 8.54004f, 17.4002f, 8.20004f, 16.9902f, 8.20004f)
            horizontalLineTo(14.5602f)
            curveTo(14.5402f, 8.20004f, 14.5202f, 8.19003f, 14.5002f, 8.19003f)
            curveTo(14.4802f, 8.19003f, 14.4602f, 8.20004f, 14.4402f, 8.20004f)
            horizontalLineTo(12.7502f)
            verticalLineTo(7.27002f)
            curveTo(12.7502f, 6.86002f, 12.4102f, 6.52002f, 12.0002f, 6.52002f)
            curveTo(11.5902f, 6.52002f, 11.2502f, 6.86002f, 11.2502f, 7.27002f)
            verticalLineTo(8.20004f)
            horizontalLineTo(7.01025f)
            curveTo(6.60025f, 8.20004f, 6.26025f, 8.54004f, 6.26025f, 8.95004f)
            curveTo(6.26025f, 9.36004f, 6.60025f, 9.70004f, 7.01025f, 9.70004f)
            horizontalLineTo(12.0002f)
            horizontalLineTo(13.7003f)
            curveTo(13.3303f, 13.22f, 10.4702f, 15.97f, 6.99023f, 15.97f)
            curveTo(6.58023f, 15.97f, 6.24023f, 16.31f, 6.24023f, 16.72f)
            curveTo(6.24023f, 17.13f, 6.58023f, 17.47f, 6.99023f, 17.47f)
            curveTo(9.06023f, 17.47f, 10.9502f, 16.67f, 12.4002f, 15.36f)
            curveTo(13.6702f, 16.72f, 15.2802f, 17.47f, 16.9902f, 17.47f)
            curveTo(17.4002f, 17.47f, 17.7402f, 17.13f, 17.7402f, 16.72f)
            curveTo(17.7402f, 16.31f, 17.4102f, 15.97f, 17.0002f, 15.97f)
        }
    }.build()
}

val PuiHouse: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiHouse",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = addPathNodes("M22 22.75H2C1.59 22.75 1.25 22.41 1.25 22C1.25 21.59 1.59 21.25 2 21.25H22C22.41 21.25 22.75 21.59 22.75 22C22.75 22.41 22.41 22.75 22 22.75Z"),
            fill = SolidColor(Color.White)
        )
        addPath(
            pathData = addPathNodes("M20.9992 9.98017V22.0002H2.94922L2.99922 9.97016C2.99922 9.36016 3.27922 8.78022 3.76922 8.40022L10.7692 2.96021C11.4892 2.39021 12.5092 2.39021 13.2292 2.96021L14.5692 4.00019L18.9992 7.4402L20.2292 8.40022C20.7192 8.78022 20.9992 9.36017 20.9992 9.98017Z"),
            fill = SolidColor(Color.White), fillAlpha = 0.4f
        )
        addPath(
            pathData = addPathNodes("M13 17H11C10.17 17 9.5 17.67 9.5 18.5V22H14.5V18.5C14.5 17.67 13.83 17 13 17Z"),
            fill = SolidColor(Color.White)
        )
        addPath(
            pathData = addPathNodes("M9.5 13.75H7.5C6.95 13.75 6.5 13.3 6.5 12.75V11.25C6.5 10.7 6.95 10.25 7.5 10.25H9.5C10.05 10.25 10.5 10.7 10.5 11.25V12.75C10.5 13.3 10.05 13.75 9.5 13.75Z"),
            fill = SolidColor(Color.White)
        )
        addPath(
            pathData = addPathNodes("M16.5 13.75H14.5C13.95 13.75 13.5 13.3 13.5 12.75V11.25C13.5 10.7 13.95 10.25 14.5 10.25H16.5C17.05 10.25 17.5 10.7 17.5 11.25V12.75C17.5 13.3 17.05 13.75 16.5 13.75Z"),
            fill = SolidColor(Color.White)
        )
        addPath(
            pathData = addPathNodes("M19.0003 7.44L14.5703 4H17.9803C18.5303 4 18.9803 4.43999 18.9803 4.98999L19.0003 7.44Z"),
            fill = SolidColor(Color.White)
        )
    }.build()
}

val PuiThreeSquares: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiThreeSquares",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = addPathNodes("M12 17V19.38C12 21.25 11.25 22 9.37 22H4.62C2.75 22 2 21.25 2 19.38V14.63C2 12.75 2.75 12 4.62 12H7V14.37C7 16.25 7.75 17 9.62 17H12Z"),
            fill = SolidColor(Color.White), fillAlpha = 0.4f
        )
        addPath(
            pathData = addPathNodes("M17 12V14.37C17 16.25 16.25 17 14.37 17H9.62C7.75 17 7 16.25 7 14.37V9.62C7 7.75 7.75 7 9.62 7H12V9.37C12 11.25 12.75 12 14.62 12H17Z"),
            fill = SolidColor(Color.White), fillAlpha = 0.6f
        )
        addPath(
            pathData = addPathNodes("M22 4.62V9.37C22 11.25 21.25 12 19.37 12H14.62C12.75 12 12 11.25 12 9.37V4.62C12 2.75 12.75 2 14.62 2H19.37C21.25 2 22 2.75 22 4.62Z"),
            fill = SolidColor(Color.White)
        )
    }.build()
}

val PuiEqual: ImageVector by lazy {
    ImageVector.Builder(
        name = "PuiEqual",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = addPathNodes("M21 16.25H15C14.59 16.25 14.25 15.91 14.25 15.5C14.25 15.09 14.59 14.75 15 14.75H21C21.41 14.75 21.75 15.09 21.75 15.5C21.75 15.91 21.41 16.25 21 16.25Z"),
            fill = SolidColor(Color.White)
        )
        addPath(
            pathData = addPathNodes("M21 20.25H15C14.59 20.25 14.25 19.91 14.25 19.5C14.25 19.09 14.59 18.75 15 18.75H21C21.41 18.75 21.75 19.09 21.75 19.5C21.75 19.91 21.41 20.25 21 20.25Z"),
            fill = SolidColor(Color.White)
        )
        addPath(
            pathData = addPathNodes("M22 8.52V3.98C22 2.57 21.36 2 19.77 2H15.73C14.14 2 13.5 2.57 13.5 3.98V8.51C13.5 9.93 14.14 10.49 15.73 10.49H19.77C21.36 10.5 22 9.93 22 8.52Z"),
            fill = SolidColor(Color.White), fillAlpha = 0.4f
        )
        addPath(
            pathData = addPathNodes("M10.5 8.52V3.98C10.5 2.57 9.86 2 8.27 2H4.23C2.64 2 2 2.57 2 3.98V8.51C2 9.93 2.64 10.49 4.23 10.49H8.27C9.86 10.5 10.5 9.93 10.5 8.52Z"),
            fill = SolidColor(Color.White)
        )
        addPath(
            pathData = addPathNodes("M10.5 19.77V15.73C10.5 14.14 9.86 13.5 8.27 13.5H4.23C2.64 13.5 2 14.14 2 15.73V19.77C2 21.36 2.64 22 4.23 22H8.27C9.86 22 10.5 21.36 10.5 19.77Z"),
            fill = SolidColor(Color.White), fillAlpha = 0.4f
        )
    }.build()
}
