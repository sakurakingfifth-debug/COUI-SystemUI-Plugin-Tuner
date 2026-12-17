package com.panl.hook.plugin.tuner

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.view.View
import com.itgsa.animation.sharedview.ViewAnimationConfig
import com.itgsa.animation.sharedview.ViewAnimationListener
import com.itgsa.animation.sharedview.ViewAnimationManager

/**
 * 一镜到底（SharedViewKit）的接入点。
 *
 * 我们是单 Activity + Compose，没有可当作「源 View」的控件实例，
 * 所以走 KIT 的 Bitmap 源重载：点卡片时把窗口画一份、裁出卡片那块当缩略图，
 * bounds 用 Compose 的 boundsInWindow，两者坐标系一致。
 *
 * 设备不支持（isViewAnimationSupported() == 0）时一律普通 startActivity，
 * 不做任何降级动画的实验性尝试。
 */
object SharedViewNav {

    fun open(
        activity: Activity,
        target: Class<*>,
        rect: Rect,
        radiusPx: Float,
        configure: Intent.() -> Unit = {}
    ) {
        val intent = Intent(activity, target).apply(configure)
        val supported = try {
            ViewAnimationManager.isViewAnimationSupported()
        } catch (t: Throwable) {
            0
        }
        if (supported <= 0) {
            activity.startActivity(intent)
            return
        }
        val thumb = capture(activity.window.decorView, rect)
        if (thumb == null) {
            activity.startActivity(intent)
            return
        }
        val options = try {
            // color 是过渡期间铺在「源矩形」上的占位色。
            // 不传时引擎按黑色画，于是浅色主题下会在卡片位置闪出一条黑带
            //（深色主题下则是白色）。这里直接用页面背景色，让它和背景融为一体。
            val bg = androidx.core.content.ContextCompat.getColor(activity, R.color.bg)
            val config = ViewAnimationConfig().setRadius(radiusPx).setColor(bg)
            ViewAnimationManager.makeViewAnimationOptions(
                thumb, rect, radiusPx, config.toBundle(), NOOP
            )
        } catch (t: Throwable) {
            null
        }
        if (options != null) {
            activity.startActivity(intent, options.toBundle())
        } else {
            activity.startActivity(intent)
        }
    }

    /** 把窗口画进 Bitmap 再按 rect 裁下来；失败返回 null，走普通跳转。 */
    private fun capture(root: View, rect: Rect): Bitmap? {
        return try {
            val w = root.width
            val h = root.height
            if (w <= 0 || h <= 0 || rect.isEmpty) {
                return null
            }
            val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(full))
            val l = rect.left.coerceIn(0, w - 1)
            val t = rect.top.coerceIn(0, h - 1)
            val r = rect.right.coerceIn(l + 1, w)
            val b = rect.bottom.coerceIn(t + 1, h)
            val out = Bitmap.createBitmap(full, l, t, r - l, b - t)
            if (out !== full) {
                full.recycle()
            }
            out
        } catch (t: Throwable) {
            null
        }
    }

    private val NOOP = object : ViewAnimationListener {
        override fun onAnimationStart(animMode: Int) {}
        override fun onAnimationEnd(animMode: Int) {}
        override fun onAnimationCancel(animMode: Int) {}
    }
}
