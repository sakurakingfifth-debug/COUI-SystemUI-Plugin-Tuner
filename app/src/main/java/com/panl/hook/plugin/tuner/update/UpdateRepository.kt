package com.panl.hook.plugin.tuner.update

import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * 读取固定仓库的 `/releases/latest`。
 *
 * 约束：
 *  - 不跟随任何重定向（固定 endpoint，不因 301 被引导到别的仓库/主机）；
 *  - 设置连接/读取超时与响应大小上限；
 *  - 非 200 时返回具体中文原因（含限流提示），不解析错误页；
 *  - 所有异常都转成 [ReleaseCheck.Failure]，由 UI 显示“获取失败”，绝不提示更新。
 */
internal object UpdateRepository {
    fun fetchLatest(): ReleaseCheck {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(UpdatePolicy.API_URL).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = UpdatePolicy.CONNECT_TIMEOUT_MS
                readTimeout = UpdatePolicy.READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("User-Agent", UpdatePolicy.USER_AGENT)
                // 明确要求不压缩：限制响应大小与字节计数都按原始内容计算。
                setRequestProperty("Accept-Encoding", "identity")
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                return ReleaseCheck.Failure(apiHttpError(code))
            }
            val text = InputStreamReader(connection.inputStream, Charsets.UTF_8).use { reader ->
                readLimited(reader, UpdatePolicy.MAX_API_CHARS)
            } ?: return ReleaseCheck.Failure("GitHub 返回的更新信息过大，已中止解析")
            return UpdateReleaseParser.parse(text)
        } catch (e: SocketTimeoutException) {
            return ReleaseCheck.Failure("连接 GitHub 超时，请检查网络后重试")
        } catch (e: IOException) {
            return ReleaseCheck.Failure("无法连接 GitHub，请检查网络后重试")
        } catch (e: Exception) {
            return ReleaseCheck.Failure("检查更新失败，请稍后重试")
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    /** 最多读取 [limit] 个字符；超过时返回 null（调用方负责关闭 reader）。 */
    private fun readLimited(reader: Reader, limit: Int): String? {
        val out = StringBuilder()
        val buffer = CharArray(8192)
        var total = 0
        while (true) {
            val n = reader.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            total += n
            if (total > limit) return null
            out.append(buffer, 0, n)
        }
        return out.toString()
    }

    private fun apiHttpError(code: Int): String = when {
        code == 403 || code == 429 ->
            "GitHub API 请求受限（HTTP $code），请稍后重试或点「发布页」手动查看"
        code == 404 -> "未找到可用的正式发布版本（HTTP 404）"
        code in 300..399 -> "GitHub API 返回了重定向（HTTP $code），已拒绝跟随"
        code in 500..599 -> "GitHub 服务暂时不可用（HTTP $code），请稍后重试"
        else -> "GitHub API 返回异常状态（HTTP $code）"
    }
}
