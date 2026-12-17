package com.panl.hook.plugin.tuner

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panl.hook.plugin.tuner.update.ReleaseCheck
import com.panl.hook.plugin.tuner.update.ReleaseInfo
import com.panl.hook.plugin.tuner.update.UpdateDownloader
import com.panl.hook.plugin.tuner.update.UpdateException
import com.panl.hook.plugin.tuner.update.UpdateInstaller
import com.panl.hook.plugin.tuner.update.UpdatePolicy
import com.panl.hook.plugin.tuner.update.UpdateRepository
import com.panl.hook.plugin.tuner.update.UpdateStore
import com.panl.hook.plugin.tuner.update.UpdateVersion
import com.panl.pui.PuiTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class UpdateActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        setContent { PuiTheme { OtaScreen(onBack = { finish() }) } }
    }
}

/** 下载/安装阶段。只有 [Verified] 状态才会出现「安装更新」入口。 */
private sealed interface OtaPhase {
    data object Idle : OtaPhase
    data class Downloading(val received: Long, val total: Long) : OtaPhase
    data class Verified(val file: File, val sha256Hex: String) : OtaPhase
    data class Failed(val message: String) : OtaPhase
}

@Composable
private fun OtaScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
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
    val appContext = remember { ctx.applicationContext }
    val downloader = remember { UpdateDownloader(appContext.cacheDir) }
    val scope = rememberCoroutineScope()

    var rel by remember { mutableStateOf<ReleaseInfo?>(null) }
    var checkError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var tick by remember { mutableStateOf(0) }
    var phase by remember { mutableStateOf<OtaPhase>(OtaPhase.Idle) }
    var installNotice by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    // 只清理上次中断留下的 pending-*.tmp；不删除已验证的最终文件，避免干扰可能正在读取它的系统安装器。
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { UpdateStore.cleanupStaleTemp(appContext.cacheDir) }
    }

    LaunchedEffect(tick) {
        // 重新检查时取消旧下载并清空本次会话的校验/安装状态。
        downloadJob?.cancel()
        downloadJob = null
        phase = OtaPhase.Idle
        installNotice = null
        checkError = null
        rel = null
        loading = true
        when (val result = withContext(Dispatchers.IO) { UpdateRepository.fetchLatest() }) {
            is ReleaseCheck.Success -> rel = result.release
            is ReleaseCheck.Failure -> checkError = result.message
        }
        loading = false
    }

    val localVersion = remember(local) { UpdateVersion.parse(local) }
    val remoteVersion = remember(rel) { rel?.let { UpdateVersion.parse(it.tag) } }
    val latest = rel?.tag?.trim()?.ifBlank { "-" } ?: "-"
    // 只有两端版本号都能解析且远端严格更大时才提示更新；任何解析异常都不提示。
    val hasNew = localVersion != null && remoteVersion != null && remoteVersion > localVersion
    val status = when {
        loading -> "检查中…"
        rel == null -> "获取失败"
        remoteVersion == null -> "版本号无法识别"
        localVersion == null -> "当前版本号无法识别"
        hasNew -> "有新版本"
        else -> "已是最新"
    }

    val apk = rel?.apk
    val issue = rel?.apkUnavailableReason
    val current = phase
    val downloading = current as? OtaPhase.Downloading
    val verified = current as? OtaPhase.Verified
    val failed = current as? OtaPhase.Failed

    val actionLabel = when {
        verified != null -> "安装更新"
        downloading != null -> "下载中"
        failed != null -> "重试下载"
        else -> "下载更新"
    }
    val actionEnabled = when {
        loading || !hasNew -> false
        verified != null -> true
        downloading != null -> false
        apk != null -> true
        else -> false
    }

    fun beginDownload() {
        val target = apk ?: return
        val currentRel = rel ?: return
        if (!hasNew || phase is OtaPhase.Downloading) return
        installNotice = null
        phase = OtaPhase.Downloading(0L, target.sizeBytes)
        downloadJob = scope.launch {
            try {
                val file = downloader.download(currentRel.tag, target) { received, total ->
                    // 进度回调来自 IO 线程，切回主线程再写 Compose 状态。
                    withContext(Dispatchers.Main.immediate) {
                        if (phase is OtaPhase.Downloading) {
                            phase = OtaPhase.Downloading(received, total)
                        }
                    }
                }
                phase = OtaPhase.Verified(file, target.sha256Hex)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UpdateException) {
                phase = OtaPhase.Failed(e.message ?: "下载失败，请稍后重试")
            } catch (e: Exception) {
                phase = OtaPhase.Failed("下载失败，请稍后重试")
            }
        }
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

        // 更新操作说明 / 下载进度 / 校验结果
        if (!loading && rel != null && hasNew) {
            Spacer(Modifier.height(16.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(scheme.surfaceContainerLowest)
                    .padding(20.dp)
            ) {
                val target = apk
                when {
                    target == null -> {
                        Text(
                            "已禁止自动下载",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.error
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "${issue ?: "没有可自动校验的 APK 安装包"}。\n请点击下方「发布页」，前往 GitHub 官方 Releases 页面手动选择并下载安装包。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant
                        )
                    }

                    downloading != null -> {
                        val fraction = (downloading.received.toDouble() / target.sizeBytes.toDouble())
                            .coerceIn(0.0, 1.0).toFloat()
                        val percent = (fraction * 100).toInt()
                        Text(
                            "正在下载并校验",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "${target.name} · ${formatBytes(target.sizeBytes)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        ProgressBar(fraction)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "${formatBytes(downloading.received)} / ${formatBytes(target.sizeBytes)}（$percent%）\n下载同时计算 SHA-256；校验通过前不会提供安装入口。",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }

                    verified != null -> {
                        Text(
                            "SHA-256 校验通过",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.primary
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "${target.name} 已下载并通过摘要校验。点击下方「安装更新」后，由系统安装器校验 APK 签名并再次向你确认；本应用不会静默安装。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "SHA-256：${verified.sha256Hex}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = scheme.onSurfaceVariant
                        )
                        if (installNotice != null) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                installNotice.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurface
                            )
                        }
                    }

                    failed != null -> {
                        Text(
                            "下载未完成",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.error
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            failed.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurface
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "临时文件已清理。可点「下载更新」重试，或点「发布页」手动下载。",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    }

                    else -> {
                        Text(
                            "App 内下载并校验",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "${target.name}（${formatBytes(target.sizeBytes)}）\n将从 GitHub 官方发布页下载并实时计算 SHA-256，仅在校验通过后才提供安装入口。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 版本号异常说明：不提示更新、不提供下载
        if (!loading && rel != null && (remoteVersion == null || localVersion == null)) {
            Spacer(Modifier.height(16.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(scheme.surfaceContainerLowest)
                    .padding(20.dp)
            ) {
                Text(
                    "已禁用更新提示",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.error
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (localVersion == null) {
                        "当前版本号「$local」无法识别，不能安全地比较版本；请点「发布页」手动查看。"
                    } else {
                        "发布版本号「$latest」无法识别，不能安全地比较版本；请点「发布页」手动查看。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant
                )
            }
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
                    rel == null -> checkError ?: "没能连上 GitHub，点下方「检查更新」重试"
                    rel?.body.isNullOrBlank() -> "该版本没有填写更新说明"
                    else -> rel?.body.orEmpty()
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
            RoundAction(actionLabel, R.drawable.ic_download, primary = false, enabled = actionEnabled) {
                when (val p = phase) {
                    is OtaPhase.Verified -> {
                        installNotice = null
                        when {
                            !UpdateInstaller.declaresInstallPermission(ctx) -> {
                                installNotice = "当前版本未声明安装权限（REQUEST_INSTALL_PACKAGES），无法调起系统安装器；请点「发布页」手动下载安装。"
                            }

                            !UpdateInstaller.canRequestInstall(ctx) -> {
                                installNotice = if (UpdateInstaller.openUnknownSourcesSettings(ctx)) {
                                    "请先在系统设置中允许本应用「安装未知应用」，返回后再点「安装更新」。"
                                } else {
                                    "无法打开「安装未知应用」设置页，请手动在系统设置中允许后重试。"
                                }
                            }

                            else -> {
                                installNotice = UpdateInstaller.openInstaller(ctx, p.file)
                                    ?: "已调起系统安装器，请在系统界面确认安装。"
                            }
                        }
                    }

                    is OtaPhase.Downloading -> Unit
                    else -> beginDownload()
                }
            }
            RoundAction("发布页", R.drawable.ic_github, primary = false) {
                UpdateInstaller.openReleasesPage(ctx)
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun ProgressBar(progress: Float) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(scheme.surfaceContainerHigh)
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(6.dp)
                .background(scheme.primary)
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.ROOT, "%.1f KB", kb)
    return String.format(Locale.ROOT, "%.1f MB", kb / 1024.0)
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
