package com.panl.hook.plugin.tuner.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把已通过 SHA-256 校验的缓存 APK 交给系统安装器。
 *
 * 本对象只使用 `Intent.ACTION_VIEW` + FileProvider content URI 拉起系统包安装器，
 * 由用户在系统界面再次确认；不调用 PackageInstaller 静默会话，也不申请安装权限自动授权。
 * “安装未知应用”是否允许完全由用户/系统决定。
 */
internal object UpdateInstaller {
    const val APK_MIME = "application/vnd.android.package-archive"

    /** 必须与 AndroidManifest.xml 中 provider 的 authorities 一致：`${applicationId}.fileprovider`。 */
    fun authority(context: Context): String = context.packageName + ".fileprovider"

    /** 安装包是否声明了 REQUEST_INSTALL_PACKAGES（未声明时打开“安装未知应用”页也无意义）。 */
    fun declaresInstallPermission(context: Context): Boolean = runCatching {
        // REQUEST_INSTALL_PACKAGES 是 app-op 型特殊权限：允许“安装未知应用”之前
        // checkPermission() 会返回 DENIED，即使已正确写入 Manifest。这里检查清单声明，
        // 是否已获用户授权则由 canRequestPackageInstalls() 单独判断并引导到系统设置。
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        info.requestedPermissions?.contains(android.Manifest.permission.REQUEST_INSTALL_PACKAGES) == true
    }.getOrDefault(false)

    /** 用户是否已允许本应用“安装未知应用”。 */
    fun canRequestInstall(context: Context): Boolean = runCatching {
        context.packageManager.canRequestPackageInstalls()
    }.getOrDefault(false)

    /**
     * 打开本应用的“安装未知应用”授权页；系统无该页面时退回应用详情页。
     * @return 是否成功发起跳转（用户授权结果未知，需返回后重新检查）。
     */
    fun openUnknownSourcesSettings(context: Context): Boolean {
        val packageUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        )
        for (intent in candidates) {
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return false
    }

    /**
     * 通过 FileProvider 生成 content:// 链接并拉起系统安装器（用户仍需确认）。
     * 前置条件：调用方已确认 [canRequestInstall] 为 true。
     *
     * @return null 表示已成功发起；否则为可直接展示的中文失败原因。
     */
    fun openInstaller(context: Context, file: File): String? {
        if (!file.isFile || file.length() <= 0L) {
            return "已校验的安装包不存在，请重新下载"
        }
        val canonical = try {
            file.canonicalFile
        } catch (e: Exception) {
            return "安装包路径异常，已拒绝交给系统安装器"
        }
        val expectedDir = try {
            File(context.applicationContext.cacheDir, UpdateStore.UPDATES_DIR).canonicalFile
        } catch (e: Exception) {
            return "无法定位更新缓存目录，已拒绝交给系统安装器"
        }
        if (canonical.parentFile != expectedDir) {
            return "安装包路径不在更新缓存目录内，已拒绝共享"
        }

        val authority = authority(context)
        // FileProvider 未在 Manifest 声明时提前给出明确提示，而不是抛异常崩溃。
        val provider = context.packageManager.resolveContentProvider(authority, 0)
        if (provider == null) {
            return "当前版本未配置更新文件共享组件（FileProvider），无法调起系统安装器；请点「发布页」手动下载"
        }

        val contentUri = try {
            FileProvider.getUriForFile(context, authority, canonical)
        } catch (e: Exception) {
            return "无法生成安装包访问链接，无法调起系统安装器；请点「发布页」手动下载"
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // 同时放在 ClipData 中，兼容部分只从 ClipData 读取 URI 授权的系统安装器。
            clipData = ClipData.newRawUri("update", contentUri)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            null
        } catch (e: ActivityNotFoundException) {
            "未找到可用的系统安装器；请点「发布页」手动下载"
        } catch (e: SecurityException) {
            "系统拒绝调起安装器，请确认「安装未知应用」权限后重试，或点「发布页」手动下载"
        } catch (e: Exception) {
            "无法调起系统安装器，请点「发布页」手动下载"
        }
    }

    /** 打开发布页（官方 releases 列表），供用户手动查看/下载；不直接触发 APK 下载。 */
    fun openReleasesPage(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(UpdatePolicy.RELEASES_URL))
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
