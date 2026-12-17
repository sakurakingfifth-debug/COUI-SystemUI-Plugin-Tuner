package com.panl.pui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * 自绘模糊背景：把 Activity 内容抓成 Bitmap，铺满弹窗底层再模糊。
 * ColorOS 上普通应用弹窗拿不到系统跨窗口模糊，所以自己画。
 */
@Composable
fun PuiBlurredBackdrop(radiusDp: Int = 24, dim: Float = 0.45f) {
    val context = LocalContext.current
    val bitmap = remember(context) {
        try {
            val activity = context as? Activity ?: return@remember null
            val decor = activity.window.decorView
            if (decor.width <= 0 || decor.height <= 0) return@remember null
            // 先缩到一半再模糊：省内存，观感几乎一致
            val scale = 0.5f
            val w = (decor.width * scale).toInt().coerceAtLeast(1)
            val h = (decor.height * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(scale, scale)
            decor.draw(canvas)
            bmp
        } catch (_: Throwable) {
            null
        }
    } ?: return

    Box(Modifier.fillMaxSize()) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .fillMaxSize()
                .blur(radiusDp.dp)
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
    }
}
