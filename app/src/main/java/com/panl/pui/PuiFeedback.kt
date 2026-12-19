package com.panl.pui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt

/*
 * 反馈层：对话框 + 轻提示。
 *
 * 都是自己画的，不用 M3 的 AlertDialog / Snackbar —— 那两套的圆角（28dp）、
 * 按钮排布（右对齐文字按钮）和 PUI 的「20dp 卡片 + 46dp 实心按钮」不一致。
 */

/**
 * PUI 对话框：28dp 圆角白卡、标题 + 说明 + 底部按钮。
 *
 * 按钮排布是「次要动作在左、主要动作在右」，两个都撑满半宽，
 * 和设置页里的按钮保持同一套尺寸语言。
 */
@Composable
fun PuiDialog(
    title: String,
    text: String,
    onDismiss: () -> Unit,
    confirmText: String = "确定",
    dismissText: String = "取消",
    danger: Boolean = false,
    onConfirm: () -> Unit = {}
) {
    val scheme = MaterialTheme.colorScheme
    androidx.compose.runtime.DisposableEffect(Unit) {
        PuiDialogBlurState.open = true
        onDispose { PuiDialogBlurState.open = false }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        PuiDialogBlur()
        // 全屏透明层：点空白处关闭；卡片自身吃掉点击，避免误关
        androidx.compose.foundation.layout.Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = androidx.compose.runtime.remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    },
                    indication = null
                ) { onDismiss() },
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            Column(
            Modifier
                .widthIn(max = 320.dp)
                .clip(MaterialTheme.shapes.extraLarge)
                .background(scheme.surfaceContainerLowest)
                .clickable(
                    interactionSource = androidx.compose.runtime.remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    },
                    indication = null
                ) { }
                .padding(22.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))
            // 和设置页里那两张卡片按钮对齐：上下叠加、都撑满宽度，
            // 次要动作在上（浅底），主操作在下（实心，取主题色）
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PuiButton(
                    dismissText,
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    style = PuiButtonStyle.Tonal
                )
                PuiButton(
                    confirmText,
                    onClick = { onConfirm(); onDismiss() },
                    modifier = Modifier.fillMaxWidth(),
                    style = if (danger) PuiButtonStyle.Danger else PuiButtonStyle.Filled
                )
            }
            }
        }
    }
}

/**
 * 轻提示：深色胶囊 + 白字，贴在导航栏上方。
 *
 * 没有 Snackbar 的「动作按钮」，PUI 的反馈是**说完就消失**，
 * 需要动作的场景一律用对话框。
 */
@Composable
fun PuiToast(text: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(CircleShape)
            .background(if (scheme.onSurface.luminanceSafe() > 0.5f) Color(0xFF2A2F2C) else scheme.onSurface)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PuiIconView(
            PuiIcon.Check,
            Modifier.size(16.dp),
            tint = if (scheme.onSurface.luminanceSafe() > 0.5f) Color.White else scheme.surface
        )
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (scheme.onSurface.luminanceSafe() > 0.5f) Color.White else scheme.surface,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * 不可误触关闭的进度对话框：用于作用域重新优化这类可能需要数十秒到数分钟的操作。
 * progress 为 0f..1f 的确定进度；显示实际百分比、当前编译/重启的进程和进度条。
 */
@Composable
fun PuiProgressDialog(title: String, text: String, progress: Float) {
    val scheme = MaterialTheme.colorScheme
    val safeProgress = progress.coerceIn(0f, 1f)
    androidx.compose.runtime.DisposableEffect(Unit) {
        PuiDialogBlurState.open = true
        onDispose { PuiDialogBlurState.open = false }
    }
    Dialog(
        onDismissRequest = { },
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        PuiDialogBlur()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .widthIn(max = 320.dp)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .background(scheme.surfaceContainerLowest)
                    .padding(22.dp)
            ) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = scheme.onSurface)
                Spacer(Modifier.height(8.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                Spacer(Modifier.height(18.dp))
                LinearProgressIndicator(
                    progress = { safeProgress },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(MaterialTheme.shapes.small),
                    color = scheme.primary,
                    trackColor = scheme.surfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "${(safeProgress * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

private fun Color.luminanceSafe(): Float = 0.299f * red + 0.587f * green + 0.114f * blue
