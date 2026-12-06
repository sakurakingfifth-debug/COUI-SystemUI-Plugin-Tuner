package com.panl.hook.plugin.tuner

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panl.pui.PuiTheme
import com.panl.pui.rememberStatusBarHeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class UpdateActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        setContent { PuiTheme { OtaScreen(onBack = { finish() }) } }
    }
}

private const val REPO = "sakurakingfifth-debug/COUI-SystemUI-Plugin-Tuner"
private const val API = "https://api.github.com/repos/$REPO/releases/latest"
private const val RELEASES = "https://github.com/$REPO/releases"

private data class Rel(val tag: String, val body: String, val apk: String?)

private fun fetchLatest(): Rel? = runCatching {
    val c = (URL(API).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 8000
        setRequestProperty("Accept", "application/vnd.github+json")
    }
    val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    var apk: String? = null
    val arr = o.optJSONArray("assets")
    if (arr != null) for (i in 0 until arr.length()) {
        val a = arr.getJSONObject(i)
        if (a.optString("name").endsWith(".apk")) { apk = a.optString("browser_download_url"); break }
    }
    Rel(o.optString("tag_name"), o.optString("body"), apk)
}.getOrNull()

private fun v(s: String) = s.trim().removePrefix("v").removePrefix("V")

@Composable
private fun OtaScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val statusH = rememberStatusBarHeight()
    BackHandler { onBack() }

    // 用 App 自己的名字，不做任何翻译
    val appName = remember {
        runCatching {
            ctx.applicationInfo.loadLabel(ctx.packageManager).toString()
        }.getOrDefault("COUI")
    }
    val local = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "-" }
            .getOrDefault("-")
    }
    var rel by remember { mutableStateOf<Rel?>(null) }
    var loading by remember { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(tick) {
        loading = true
        rel = withContext(Dispatchers.IO) { fetchLatest() }
        loading = false
    }

    val latest = rel?.tag?.ifBlank { "-" } ?: "-"
    val hasNew = rel != null && v(latest) > v(local)
    val status = when {
        loading -> "检查中…"
        rel == null -> "获取失败"
        hasNew -> "有新版本"
        else -> "已是最新"
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(scheme.surface)
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Spacer(Modifier.height(8.dp))

        // 顶栏
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "‹",
                fontSize = 30.sp,
                color = scheme.onSurface,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { onBack() }
                    .padding(horizontal = 10.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "软件更新",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface
            )
        }

        Spacer(Modifier.height(18.dp))

        // 横幅
        Box(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1B1235), Color(0xFF3B2B6B), Color(0xFF6D5AC0))
                    )
                )
        ) {
            Text(
                appName,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(20.dp)
            )
        }

        Spacer(Modifier.height(16.dp))

        // 版本信息
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(scheme.surfaceContainerLowest)
                .padding(horizontal = 20.dp, vertical = 6.dp)
        ) {
            InfoRow("当前版本", local, true)
            InfoRow("最新版本", if (loading) "…" else latest, true)
            InfoRow("状态", status, false, highlight = hasNew)
        }

        Spacer(Modifier.height(16.dp))

        // 日志
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(scheme.surfaceContainerLowest)
                .padding(20.dp)
        ) {
            Text(
                "当前版本日志",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface
            )
            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    loading -> "正在获取…"
                    rel == null -> "没能连上 GitHub，点下方「检查更新」重试"
                    rel!!.body.isBlank() -> "该版本没有填写更新说明"
                    else -> rel!!.body
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(32.dp))

        // 三个圆钮
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            RoundAction("检查更新", R.drawable.ic_refresh, primary = true) { tick++ }
            RoundAction("下载更新", R.drawable.ic_download, primary = false, enabled = hasNew) {
                val url = rel?.apk
                if (url != null) ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
            RoundAction("GitHub", R.drawable.ic_github, primary = false) {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES)))
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun InfoRow(label: String, value: String, divider: Boolean, highlight: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface
            )
            Spacer(Modifier.weight(1f))
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = if (highlight) scheme.primary else scheme.onSurfaceVariant
            )
        }
        if (divider) Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(scheme.outlineVariant.copy(alpha = 0.4f))
        )
    }
}

@Composable
private fun RoundAction(
    label: String,
    iconRes: Int,
    primary: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        primary -> scheme.primary
        else -> scheme.surfaceContainerHigh
    }
    val fg = if (primary) scheme.onPrimary else scheme.onSurfaceVariant
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(if (enabled) bg else bg.copy(alpha = 0.45f))
                .clickable(enabled = enabled) { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Image(
                imageVector = ImageVector.vectorResource(iconRes),
                contentDescription = label,
                colorFilter = ColorFilter.tint(if (enabled) fg else fg.copy(alpha = 0.4f)),
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
    }
}
