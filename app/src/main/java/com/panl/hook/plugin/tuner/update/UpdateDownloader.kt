package com.panl.hook.plugin.tuner.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** 更新流程中面向用户的可预期失败；message 始终为中文，可直接展示。 */
internal class UpdateException(message: String) : Exception(message)

/** 更新包缓存目录/文件命名。目录必须与 res/xml/update_paths.xml 的 cache-path 保持一致。 */
internal object UpdateStore {
    const val UPDATES_DIR = "updates"
    private const val TEMP_PREFIX = "pending-"
    private const val TEMP_SUFFIX = ".tmp"
    const val FINAL_NAME = "update.apk"

    /**
     * 启动时清理上次中断留下的临时文件（pending-*.tmp）。
     * 只处理超过 1 小时的旧临时文件，避免误删同一进程中另一个更新页实例仍在写入的临时文件。
     * 不删除已验证的最终文件：它可能正被系统安装器通过 FileProvider 读取；
     * 且其是否可信始终由本次会话重新下载并校验的结果决定，绝不凭文件名复用。
     */
    fun cleanupStaleTemp(cacheDir: File) {
        val dir = File(cacheDir, UPDATES_DIR)
        val files = dir.listFiles() ?: return
        val cutoff = System.currentTimeMillis() - STALE_TEMP_AGE_MS
        for (file in files) {
            if (file.isFile && file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX) &&
                file.lastModified() < cutoff
            ) {
                runCatching { file.delete() }
            }
        }
    }

    private const val STALE_TEMP_AGE_MS = 60L * 60L * 1000L

    fun newTempFile(updatesDir: File): File =
        File(updatesDir, "$TEMP_PREFIX${UUID.randomUUID()}$TEMP_SUFFIX")
}

/**
 * 应用内 APK 下载器。
 *
 * 安全属性：
 *  - 只连接 [UpdatePolicy.validateDownloadUrl] 认可的固定仓库 HTTPS 地址；重定向最多
 *    [UpdatePolicy.MAX_REDIRECTS] 次，且每一跳都必须仍是 GitHub 自有域名 + HTTPS
 *    （不发送 Authorization/Cookie，避免凭据外泄）；
 *  - 强制 `Accept-Encoding: identity`，按原始字节边写边算 SHA-256；
 *  - 同时以 API `size`、HTTP Content-Length（若有）与 200 MiB 上限约束长度，
 *    API size 与实际收到的字节数必须完全相等；
 *  - 只有摘要匹配后才在同一 cache 目录内用 `ATOMIC_MOVE` 改名为最终文件；
 *  - 任何失败/取消都会在 finally 删除本次下载的临时文件。
 *
 * 边界：摘要来自 GitHub API 的 `digest` 字段（HTTPS 传输、GitHub 账号控制）。
 * 本类保证“落盘字节 == API 声明的摘要”；不验证 APK 自身签名证书，APK 签名是否与已装应用
 * 一致由系统安装器在用户确认安装时校验。
 */
internal class UpdateDownloader(cacheDir: File) {
    private val updatesDir = File(cacheDir, UpdateStore.UPDATES_DIR)
    private val finalFile = File(updatesDir, UpdateStore.FINAL_NAME)

    /**
     * 下载并校验 [asset]。必须在协程中调用；阻塞 IO 在 [Dispatchers.IO] 执行。
     *
     * @param onProgress 进度回调（在 IO 线程调用，可能很频繁，调用方负责切回主线程）。
     * @return 校验通过并原子落盘的最终 APK 文件（位于 `<cacheDir>/updates/update.apk`）。
     * @throws UpdateException 面向用户的中文失败原因；取消时抛出 CancellationException。
     */
    suspend fun download(
        tag: String,
        asset: ApkAsset,
        onProgress: suspend (received: Long, total: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val expectedSha256 = asset.sha256Hex
        val expectedSize = asset.sizeBytes

        if (expectedSha256.length != 64 || expectedSha256.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            throw UpdateException("SHA-256 摘要无效，已拒绝下载")
        }
        if (expectedSize <= 0L || expectedSize > UpdatePolicy.MAX_APK_BYTES) {
            throw UpdateException("安装包大小超出允许范围，已拒绝下载")
        }
        // 下载前重新跑一遍地址策略（不只信任解析阶段的结果）。
        val startUrl = UpdatePolicy.validateDownloadUrl(asset.url, tag, asset.name)
            ?: throw UpdateException("下载地址不受信任，已拒绝下载")

        if ((!updatesDir.isDirectory && !updatesDir.mkdirs()) || !updatesDir.canWrite()) {
            throw UpdateException("无法创建或写入更新缓存目录，请检查存储空间")
        }
        // 新一次下载开始前丢弃旧安装包；避免本次失败后仍残留可被误当作“已验证”的旧文件。
        runCatching { finalFile.delete() }

        // 每次下载使用独立临时文件，避免旧协程取消时的清理误删新一次下载的临时文件。
        val tempFile = UpdateStore.newTempFile(updatesDir)
        var connection: HttpURLConnection? = null
        var input: InputStream? = null
        var output: FileOutputStream? = null
        var completed = false
        try {
            val conn = openFollowingRedirects(startUrl)
            connection = conn
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw UpdateException(downloadHttpError(code))

            val contentLength = conn.contentLengthLong
            if (contentLength > UpdatePolicy.MAX_APK_BYTES) {
                throw UpdateException("服务器声明的文件大小超过大小上限，已中止下载")
            }
            if (contentLength >= 0L && contentLength != expectedSize) {
                throw UpdateException("服务器返回的文件大小与发布信息不一致，已中止下载")
            }

            val digest = MessageDigest.getInstance("SHA-256")
            val source = conn.inputStream
            input = source
            val sink = FileOutputStream(tempFile)
            output = sink

            val buffer = ByteArray(64 * 1024)
            var received = 0L
            var lastReported = 0L
            onProgress(0L, expectedSize)
            while (true) {
                ensureActive()
                val n = source.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                received += n
                if (received > expectedSize) {
                    throw UpdateException("下载内容超过发布信息声明的大小，已中止下载")
                }
                sink.write(buffer, 0, n)
                digest.update(buffer, 0, n)
                val now = System.nanoTime()
                if (received == expectedSize || now - lastReported >= 120_000_000L) {
                    lastReported = now
                    onProgress(received, expectedSize)
                }
            }
            sink.flush()
            sink.fd.sync()
            runCatching { sink.close() }
            output = null
            runCatching { source.close() }
            input = null
            runCatching { conn.disconnect() }
            connection = null

            if (received != expectedSize) {
                throw UpdateException("下载不完整：只收到 $received / $expectedSize 字节，已删除临时文件")
            }
            onProgress(received, expectedSize)

            // 边下边算出的摘要与 API 给出的 SHA-256 常量时间比较；不匹配时绝不改名/不暴露安装入口。
            val actualHex = digest.digest().toHex()
            val matches = MessageDigest.isEqual(
                actualHex.toByteArray(Charsets.US_ASCII),
                expectedSha256.toByteArray(Charsets.US_ASCII)
            )
            if (!matches) {
                throw UpdateException("SHA-256 校验失败：下载文件与官方摘要不一致，可能已损坏或被篡改，已删除临时文件")
            }

            try {
                Files.move(
                    tempFile.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (e: AtomicMoveNotSupportedException) {
                throw UpdateException("当前缓存存储不支持原子写入，已取消保存")
            } catch (e: IOException) {
                throw UpdateException("保存安装包失败（存储空间不足或缓存不可写），已删除临时文件")
            }
            if (!finalFile.isFile || finalFile.length() != expectedSize) {
                runCatching { finalFile.delete() }
                throw UpdateException("保存后的安装包不完整，已删除")
            }
            completed = true
            finalFile
        } catch (e: UpdateException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw UpdateException("下载超时：连接或读取超时，请检查网络后重试")
        } catch (e: IOException) {
            throw UpdateException("下载中断：网络异常或缓存写入失败，临时文件已删除")
        } catch (e: SecurityException) {
            throw UpdateException("系统拒绝写入更新缓存，已取消下载")
        } finally {
            runCatching { output?.close() }
            runCatching { input?.close() }
            runCatching { connection?.disconnect() }
            if (!completed) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    /**
     * 发起 GET 并手动处理重定向。
     * 第一跳是已校验的固定仓库地址；后续每一跳都必须通过 [UpdatePolicy.isAllowedRedirectTarget]。
     */
    private fun openFollowingRedirects(startUrl: String): HttpURLConnection {
        var current = startUrl
        var hops = 0
        while (true) {
            val conn = (URL(current).openConnection() as? HttpURLConnection)
                ?: throw UpdateException("下载地址协议不受支持，已拒绝下载")
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = UpdatePolicy.CONNECT_TIMEOUT_MS
                conn.readTimeout = UpdatePolicy.READ_TIMEOUT_MS
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/octet-stream")
                conn.setRequestProperty("User-Agent", UpdatePolicy.USER_AGENT)
                conn.setRequestProperty("Accept-Encoding", "identity")

                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) {
                        throw UpdateException("下载服务器返回了无效的跳转地址，已中止")
                    }
                    hops += 1
                    if (hops > UpdatePolicy.MAX_REDIRECTS) {
                        throw UpdateException("下载跳转次数过多，已中止")
                    }
                    val next = try {
                        URI(current).resolve(location.trim()).toASCIIString()
                    } catch (e: Exception) {
                        throw UpdateException("下载地址跳转无效，已中止")
                    }
                    if (!UpdatePolicy.isAllowedRedirectTarget(next)) {
                        throw UpdateException("下载地址跳转到了不受信任的主机或非 HTTPS 地址，已中止")
                    }
                    current = next
                    continue
                }
                return conn
            } catch (e: Throwable) {
                runCatching { conn.disconnect() }
                throw e
            }
        }
    }

    private fun downloadHttpError(code: Int): String = when {
        code == 403 || code == 429 -> "下载请求被拒绝或过于频繁（HTTP $code），请稍后重试"
        code == 404 -> "安装包不存在或已被移除（HTTP 404）"
        code in 500..599 -> "下载服务器暂时不可用（HTTP $code），请稍后重试"
        else -> "下载服务器返回异常状态（HTTP $code）"
    }

    private companion object {
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

private fun ByteArray.toHex(): String {
    val chars = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        out.append(chars[v ushr 4])
        out.append(chars[v and 0x0F])
    }
    return out.toString()
}
