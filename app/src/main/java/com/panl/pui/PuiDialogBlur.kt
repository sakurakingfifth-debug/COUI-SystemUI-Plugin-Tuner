package com.panl.pui

import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * 给当前弹窗的窗口加背景模糊（默认 10dp）。
 * 必须在 Dialog 的内容里调用一次；依赖系统「窗口模糊」能力（ColorOS 13+ 默认开启）。
 */
@Composable
fun PuiDialogBlur(radiusDp: Float = 10f) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val view = LocalView.current
    LaunchedEffect(view) {
        try {
            // Compose 的 Dialog 内容外面还套了 DialogLayout，往上找到持有窗口的那一层
            var parent: android.view.ViewParent? = view.parent
            var window: android.view.Window? = null
            while (parent != null) {
                if (parent is DialogWindowProvider) {
                    window = parent.window
                    break
                }
                parent = (parent as? android.view.View)?.parent
            }
            if (window == null) return@LaunchedEffect
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            val px = (radiusDp * view.resources.displayMetrics.density).toInt()
            window.setBackgroundBlurRadius(px)
        } catch (_: Throwable) {
        }
    }
}
