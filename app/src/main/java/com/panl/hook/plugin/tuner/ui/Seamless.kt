package com.panl.hook.plugin.tuner.ui

import android.graphics.Rect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * 页面切换的「一镜到底」过渡。
 *
 * 给 [origin] 时，新页面会从被点击的那一行（窗口坐标）长出到全屏：
 * 缩放 + 位移 + 圆角从 18dp 收到 0，观感和「设置 → 关于」那套 SharedViewKit 转场一致。
 * 不给 [origin]（比如返回、底部导航）就退化成 fade-through：旧页快速淡出，新页再淡入。
 *
 * @param depth 层级函数，越大表示越深；用于决定滑入方向（进深向上、返回向下）。
 * @param slide false 时不做位移动画。
 */
@Composable
fun <T> SeamlessSwitch(
    target: T,
    depth: (T) -> Int,
    modifier: Modifier = Modifier,
    origin: Rect? = null,
    slide: Boolean = true,
    content: @Composable (T) -> Unit
) {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val screenW = with(density) { configuration.screenWidthDp.dp.toPx() }
    val screenH = with(density) { configuration.screenHeightDp.dp.toPx() }

    AnimatedContent(
        targetState = target,
        modifier = modifier,
        transitionSpec = {
            val forward = depth(targetState) > depth(initialState)
            val dir = if (forward) 1 else -1
            val exitDuration = 90
            val enterDelay = 70
            val enterDuration = 260
            val enter = fadeIn(tween(180, delayMillis = enterDelay)) +
                scaleIn(
                    animationSpec = tween(enterDuration, easing = FastOutSlowInEasing,
                        delayMillis = enterDelay),
                    initialScale = 0.975f
                ) +
                (if (slide) {
                    slideInVertically(
                        animationSpec = tween(enterDuration, easing = FastOutSlowInEasing,
                            delayMillis = enterDelay)
                    ) { height -> dir * (height / 26) }
                } else {
                    fadeIn(tween(enterDuration, delayMillis = enterDelay))
                })
            val exit = fadeOut(tween(exitDuration)) +
                scaleOut(
                    animationSpec = tween(exitDuration, easing = FastOutSlowInEasing),
                    targetScale = 0.99f
                )
            (enter togetherWith exit).using(SizeTransform(clip = false))
        },
        label = "seamless"
    ) { state ->
        val incoming = state == target && origin != null
        // 0 = 停在起点那一行，1 = 铺满全屏
        val p by transition.animateFloat(
            transitionSpec = { tween(300, easing = FastOutSlowInEasing) }
        ) { s -> if (s == target) 1f else 0f }

        Box(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape((18f * (1f - p)).dp))
                .graphicsLayer {
                    if (incoming) {
                        val r = origin
                        if (r != null && p < 1f) {
                            // 用等比缩放 + 位移把页面「从那一行长出来」。
                            // 不能按行的宽高各算一个 scale：列表行几乎是全宽、很矮，
                            // 按比例缩会把整页压成一条横带（实测就是这个效果）。
                            val s = 0.82f
                            val sc = s + (1f - s) * p
                            scaleX = sc
                            scaleY = sc
                            translationX = (r.centerX() - screenW / 2f) * (1f - p)
                            translationY = (r.centerY() - screenH / 2f) * (1f - p)
                        }
                        alpha = 0.30f + 0.70f * p
                    }
                }
        ) {
            content(state)
        }
    }
}

/** 便捷修饰符：把当前区域窗口坐标写进回调。 */
fun Modifier.captureBounds(onChange: (Rect) -> Unit): Modifier =
    this.onGloballyPositioned { coords ->
        val b = coords.boundsInWindow()
        onChange(Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
    }
