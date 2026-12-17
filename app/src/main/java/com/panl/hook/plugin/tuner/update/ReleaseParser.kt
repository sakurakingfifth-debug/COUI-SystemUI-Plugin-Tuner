package com.panl.hook.plugin.tuner.update

import org.json.JSONObject

/** 已通过来源、摘要、大小校验的 APK 资产；只有这种资产才允许进入 App 内下载。 */
internal data class ApkAsset(
    val name: String,
    val url: String,
    val sizeBytes: Long,
    /** 64 位小写十六进制 SHA-256（来自 GitHub API 的 digest 字段）。 */
    val sha256Hex: String
)

/**
 * `/releases/latest` 的解析结果。
 * [apk] 为 null 时 [apkUnavailableReason] 说明中文原因；两种情况都不影响展示版本与更新日志。
 */
internal data class ReleaseInfo(
    val tag: String,
    val body: String,
    val apk: ApkAsset?,
    val apkUnavailableReason: String?
)

internal sealed interface ReleaseCheck {
    data class Success(val release: ReleaseInfo) : ReleaseCheck
    data class Failure(val message: String) : ReleaseCheck
}

/**
 * 把 GitHub Releases API 返回的 JSON 变成受约束的 [ReleaseInfo]。
 *
 * 安全策略：
 *  - 只从 assets[] 中取资源，绝不访问其它链接；
 *  - 仅考虑名称以 `.apk` 结尾（大小写不敏感）的资产；
 *  - 多个 APK 时只接受可唯一确定的主安装包命名（COUI-SystemUI-Plugin-Tuner-<tag>.apk 等），
 *    否则视为歧义、拒绝自动下载（交用户去官方 releases 页手动选择）；
 *  - 资产必须 state=uploaded，browser_download_url 通过 [UpdatePolicy.validateDownloadUrl]；
 *  - digest 缺失/不是 `sha256:<64hex>` → 不产生 [ApkAsset]（严格不放行下载）；
 *  - size 必须为正且不超过 [UpdatePolicy.MAX_APK_BYTES]。
 */
internal object UpdateReleaseParser {
    private const val ASSET_NAME_PREFIX = "COUI-SystemUI-Plugin-Tuner"

    fun parse(responseBody: String): ReleaseCheck {
        val root = try {
            JSONObject(responseBody)
        } catch (e: Exception) {
            return ReleaseCheck.Failure("更新信息格式异常")
        }
        if (root.optBoolean("draft", false)) {
            return ReleaseCheck.Failure("发布信息仍为草稿，已忽略")
        }

        val tag = root.stringOrNull("tag_name")?.trim().orEmpty()
        val notes = root.stringOrNull("body").orEmpty()

        val assetsArray = root.optJSONArray("assets")
        val apkAssets = ArrayList<JSONObject>()
        if (assetsArray != null) {
            for (i in 0 until assetsArray.length()) {
                val asset = assetsArray.optJSONObject(i) ?: continue
                val name = asset.stringOrNull("name")?.trim().orEmpty()
                if (name.endsWith(".apk", ignoreCase = true)) apkAssets.add(asset)
            }
        }
        if (apkAssets.isEmpty()) {
            return ReleaseCheck.Success(
                ReleaseInfo(tag, notes, null, "该版本未附带 APK 安装包")
            )
        }

        val chosen = chooseApk(apkAssets, tag)
            ?: return ReleaseCheck.Success(
                ReleaseInfo(tag, notes, null, "该版本包含多个 APK 资产，无法自动判断应下载哪一个")
            )

        val name = chosen.stringOrNull("name")?.trim().orEmpty()
        val state = chosen.stringOrNull("state")
        if (state != "uploaded") {
            return blocked(tag, notes, "APK 资产尚未上传完成，已禁止自动下载")
        }

        val rawUrl = chosen.stringOrNull("browser_download_url")?.trim().orEmpty()
        val safeUrl = UpdatePolicy.validateDownloadUrl(rawUrl, tag, name)
            ?: return blocked(
                tag, notes,
                "APK 下载地址不是固定仓库 releases/download 下的 HTTPS 地址，已拒绝自动下载"
            )

        val rawDigest = chosen.stringOrNull("digest")?.trim()
        if (rawDigest.isNullOrEmpty()) {
            return blocked(tag, notes, "该 APK 未提供 SHA-256 摘要，已禁止自动下载")
        }
        val sha256 = UpdatePolicy.parseSha256Digest(rawDigest)
            ?: return blocked(tag, notes, "APK 的 SHA-256 摘要格式无效，已禁止自动下载")

        val size = chosen.optLong("size", -1L)
        if (size <= 0L) {
            return blocked(tag, notes, "APK 大小信息无效，已禁止自动下载")
        }
        if (size > UpdatePolicy.MAX_APK_BYTES) {
            return blocked(tag, notes, "APK 超过 200 MB 大小上限，已禁止自动下载")
        }

        return ReleaseCheck.Success(
            ReleaseInfo(tag, notes, ApkAsset(name, safeUrl, size, sha256), null)
        )
    }

    private fun blocked(tag: String, notes: String, reason: String): ReleaseCheck =
        ReleaseCheck.Success(ReleaseInfo(tag, notes, null, reason))

    /**
     * 只有一个 APK 时直接使用；否则优先选择与仓库/版本命名完全一致的主安装包。
     * 仍无法唯一确定则返回 null（要求用户手动选择，而不是“取第一个”）。
     */
    private fun chooseApk(apkAssets: List<JSONObject>, tag: String): JSONObject? {
        if (apkAssets.size == 1) return apkAssets[0]
        val tagNoV = if (tag.startsWith("v") || tag.startsWith("V")) tag.substring(1) else tag
        val preferredNames = listOf(
            "$ASSET_NAME_PREFIX-$tagNoV.apk",
            "$ASSET_NAME_PREFIX-$tag.apk",
            "$ASSET_NAME_PREFIX.apk"
        )
        for (wanted in preferredNames) {
            for (asset in apkAssets) {
                if (asset.stringOrNull("name")?.trim() == wanted) return asset
            }
        }
        return null
    }
}

private fun JSONObject.stringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else runCatching { getString(key) }.getOrNull()
