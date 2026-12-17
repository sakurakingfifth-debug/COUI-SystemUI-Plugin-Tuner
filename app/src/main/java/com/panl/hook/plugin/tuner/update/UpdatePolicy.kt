package com.panl.hook.plugin.tuner.update

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * 在线更新的信任边界：固定仓库、允许的下载地址/跳转主机、大小与超时上限。
 *
 * 这些约束与 UI 解耦，下载器与发布信息解析器共用，避免出现“界面检查过但下载走另一套地址”的缺口。
 */
internal object UpdatePolicy {
    const val REPO = "sakurakingfifth-debug/COUI-SystemUI-Plugin-Tuner"
    const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_URL = "https://github.com/$REPO/releases"

    /** 资产下载地址只接受该仓库 releases/download 路径（原始路径，不做任何归一化）。 */
    const val DOWNLOAD_PATH_PREFIX = "/$REPO/releases/download/"

    /** 单个 APK 的大小上限：200 MiB（同时受 API 的 size 与流式计数约束）。 */
    const val MAX_APK_BYTES: Long = 200L * 1024L * 1024L

    /** GitHub API 响应最多读取 1,048,576 个字符，避免异常响应耗尽内存。 */
    const val MAX_API_CHARS: Int = 1024 * 1024

    const val MAX_REDIRECTS: Int = 5
    const val CONNECT_TIMEOUT_MS: Int = 10_000
    const val READ_TIMEOUT_MS: Int = 15_000
    const val USER_AGENT: String = "COUI-Tuner-OTA"

    private val SHA256_DIGEST = Regex("^sha256:([0-9a-fA-F]{64})$")

    /** 解析 GitHub release asset 的 `digest` 字段；只接受 `sha256:<64hex>`，其余（含缺失）返回 null。 */
    fun parseSha256Digest(raw: String?): String? =
        SHA256_DIGEST.matchEntire(raw?.trim().orEmpty())?.groupValues?.get(1)?.lowercase()

    /**
     * 校验发布信息里的 APK 下载地址，通过时返回规范化的 ASCII 形式，否则返回 null。
     *
     * 要求（全部满足）：
     *  - 绝对 https 地址，主机必须恰为 github.com，端口为默认或 443；
     *  - 不允许 userinfo / query / fragment；
     *  - 原始路径必须严格为 `/<repo>/releases/download/<tag>/<assetName>`；
     *  - tag 与 assetName 必须与 API 字段（解码后）完全一致，且 assetName 以 .apk 结尾；
     *  - 拒绝 `.`、`..`、空段、反斜杠、`%2f`/`%5c`/`%2e`/`%00` 等可绕过路径边界的写法。
     */
    fun validateDownloadUrl(raw: String, tag: String, assetName: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 2048) return null
        if (!assetName.endsWith(".apk", ignoreCase = true) || assetName.isEmpty()) return null
        val expectedTag = tag.trim()
        if (expectedTag.isEmpty()) return null

        val uri = try {
            URI(text)
        } catch (e: Exception) {
            return null
        }
        if (!uri.isAbsolute || uri.isOpaque) return null
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        if (!"github.com".equals(uri.host, ignoreCase = true)) return null
        if (uri.rawUserInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null

        val path = uri.rawPath ?: return null
        if (!path.startsWith(DOWNLOAD_PATH_PREFIX)) return null
        val rest = path.substring(DOWNLOAD_PATH_PREFIX.length)
        val segments = rest.split('/')
        if (segments.size != 2) return null

        for (segment in segments) {
            if (segment.isEmpty() || segment.length > 256) return null
            if (segment == "." || segment == "..") return null
            if (segment.indexOf('\\') >= 0) return null
            val lower = segment.lowercase()
            if (lower.contains("%2f") || lower.contains("%5c") || lower.contains("%2e") || lower.contains("%00")) {
                return null
            }
        }

        val decodedTag = decodePathSegment(segments[0]) ?: return null
        val decodedName = decodePathSegment(segments[1]) ?: return null
        if (decodedTag != expectedTag) return null
        if (decodedName != assetName) return null

        return uri.toASCIIString()
    }

    /**
     * 下载重定向目标是否可接受：必须仍为 https，且主机是 GitHub 自有域名
     * （github.com 或 githubusercontent.com 及其子域）。路径/查询不限制，
     * 因为 GitHub 会把 release 资产 302 到带签名参数的 CDN 地址；
     * 资产内容的真实性由 API `digest` 的 SHA-256 校验兜底。
     */
    fun isAllowedRedirectTarget(raw: String): Boolean {
        val uri = try {
            URI(raw)
        } catch (e: Exception) {
            return false
        }
        if (!uri.isAbsolute || uri.isOpaque) return false
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (uri.rawUserInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase() ?: return false
        return host == "github.com" ||
            host == "githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    private fun decodePathSegment(segment: String): String? {
        return try {
            // URLDecoder 会把 '+' 当作空格；在路径段里 '+' 是字面量，先转义再解码。
            val decoded = URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            if (decoded.indexOf('/') >= 0 || decoded.indexOf('\\') >= 0 || decoded.indexOf('\u0000') >= 0) {
                null
            } else {
                decoded
            }
        } catch (e: Exception) {
            null
        }
    }
}
