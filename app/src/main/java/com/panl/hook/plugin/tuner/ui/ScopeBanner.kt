package com.panl.hook.plugin.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.ScopeGate
import com.panl.pui.rememberStatusBarHeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 顶部提示条：作用域未勾选 / 未优化 / 需要重启。 */
@Composable
fun ScopeBanner(page: String, inline: Boolean = false) {
    val ctx = LocalContext.current
    val statusH = rememberStatusBarHeight()
    // 状态探测可能调用有界 su（非主线程），避免在 Compose 组合阶段卡住 UI。
    var state by remember(page) { mutableStateOf<ScopeGate.State?>(null) }
    LaunchedEffect(page) {
        state = withContext(Dispatchers.IO) { ScopeGate.stateFor(ctx.applicationContext, page) }
    }
    val current = state
    if (current == null || current == ScopeGate.State.READY) return

    val (title, detail, tint) = when (current) {
        ScopeGate.State.NOT_SCOPED -> Triple(
            "作用域未勾选",
            "到 LSPosed 里把本模块勾选到对应应用，然后重启手机",
            Color(0xFFB3261E)
        )
        ScopeGate.State.NOT_ENABLED -> Triple(
            "模块未启用",
            "LSPosed → 本模块 → 打开「启用模块」，并确认作用域已勾选后重启/软重启手机",
            Color(0xFFB3261E)
        )
        ScopeGate.State.NOT_OPTIMIZED -> Triple(
            "作用域未优化",
            "在设置页点「重新优化作用域」，完成后重启/软重启手机",
            Color(0xFFA15C00)
        )
        ScopeGate.State.UNKNOWN -> Triple(
            "无法确认作用域状态",
            "未取得 root 或心跳，仍可先配置功能；若开启后不生效，请在 LSPosed 中确认已勾选本模块并重启对应应用/手机",
            Color(0xFFA15C00)
        )
        else -> Triple(
            "APP 未重启",
            "作用域已就绪，重启/软重启一次后本页功能才会真正生效",
            Color(0xFFA15C00)
        )
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = if (inline) 0.dp else 16.dp,
                end = if (inline) 0.dp else 16.dp,
                top = if (inline) 4.dp else statusH + 8.dp,
                bottom = 12.dp
            )
            .clip(RoundedCornerShape(16.dp))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        androidx.compose.foundation.Image(
            imageVector = androidx.compose.ui.graphics.vector.ImageVector.vectorResource(
                com.panl.hook.plugin.tuner.R.drawable.ic_info
            ),
            contentDescription = null,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint),
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(10.dp))
        androidx.compose.foundation.layout.Column {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = tint
            )
            Spacer(Modifier.height(2.dp))
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
