package com.panl.hook.plugin.tuner.update

import java.math.BigInteger

/**
 * 纯 Kotlin 的版本号解析与比较（不依赖 Android，便于单独审阅/测试）。
 *
 * 支持：
 *  - 可选 `v` / `V` 前缀；
 *  - 1..4 段十进制数字，缺少的尾段按 0 补齐（1.2 == 1.2.0 == 1.2.0.0）；
 *  - 可选 SemVer 风格预发布后缀 `-...` 与构建元数据 `+...`。
 *
 * 比较规则（与 SemVer 2.0 的优先级一致）：
 *  - 数字主版本逐段按数值比较（100.0 > 41.1，不会退化成字符串字典序）；
 *  - 同一数字主版本下，正式版 > 预发布版；
 *  - 预发布标识以 `.` 分段：纯数字标识按数值比较，数字标识 < 非数字标识，
 *    非数字标识按 ASCII 字典序比较，前面都相同时标识更多者更大；
 *  - `+` 后的构建元数据不参与优先级比较。
 *
 * 任何不满足上述格式的输入都返回 null，由调用方按“版本异常不提示更新”处理；
 * 不会抛异常，也不会回退到字符串比较。
 */
internal class AppVersion(
    val core: List<BigInteger>,
    /** null 表示正式版；非 null 时至少有一个标识。 */
    val preRelease: List<String>?
) : Comparable<AppVersion> {

    private fun coreSegment(index: Int): BigInteger = core.getOrElse(index) { BigInteger.ZERO }

    override fun compareTo(other: AppVersion): Int {
        for (i in 0 until MAX_CORE_SEGMENTS) {
            val diff = coreSegment(i).compareTo(other.coreSegment(i))
            if (diff != 0) return diff
        }
        val a = preRelease
        val b = other.preRelease
        if (a == null && b == null) return 0
        if (a == null) return 1 // 正式版 > 预发布版
        if (b == null) return -1
        val shared = minOf(a.size, b.size)
        for (i in 0 until shared) {
            val x = a[i]
            val y = b[i]
            val xNumeric = x.all { it in '0'..'9' }
            val yNumeric = y.all { it in '0'..'9' }
            val diff = when {
                xNumeric && yNumeric -> BigInteger(x).compareTo(BigInteger(y))
                xNumeric -> -1 // 数字标识的优先级低于字母数字标识
                yNumeric -> 1
                else -> x.compareTo(y)
            }
            if (diff != 0) return diff
        }
        return a.size.compareTo(b.size)
    }

    companion object {
        const val MAX_CORE_SEGMENTS = 4
    }
}

internal object UpdateVersion {
    private const val MAX_LENGTH = 128
    private const val MAX_SEGMENT_DIGITS = 20
    private const val MAX_SUFFIX_IDENTIFIER_LENGTH = 64

    private val PATTERN = Regex(
        "^[vV]?(\\d+(?:\\.\\d+){0,3})(?:-([0-9A-Za-z.-]+))?(?:\\+([0-9A-Za-z.-]+))?$"
    )

    /** 解析版本号；不合法（含空值、超长、超过 4 段、非法字符）时返回 null。 */
    fun parse(raw: String?): AppVersion? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > MAX_LENGTH) return null
        val groups = PATTERN.matchEntire(text)?.groupValues ?: return null

        val core = ArrayList<BigInteger>(AppVersion.MAX_CORE_SEGMENTS)
        for (part in groups[1].split('.')) {
            if (part.isEmpty() || part.length > MAX_SEGMENT_DIGITS) return null
            core.add(part.toBigIntegerOrNull() ?: return null)
        }

        val preRelease: List<String>? = if (groups[2].isEmpty()) {
            null
        } else {
            val ids = groups[2].split('.')
            if (ids.any { it.isEmpty() || it.length > MAX_SUFFIX_IDENTIFIER_LENGTH }) return null
            ids
        }

        if (groups[3].isNotEmpty()) {
            val buildIds = groups[3].split('.')
            if (buildIds.any { it.isEmpty() || it.length > MAX_SUFFIX_IDENTIFIER_LENGTH }) return null
        }

        return AppVersion(core, preRelease)
    }

    /** 仅当两端都能解析且 candidate 严格大于 current 时返回 true；任何异常都返回 false（不提示更新）。 */
    fun isNewer(candidate: String?, current: String?): Boolean {
        val remote = parse(candidate) ?: return false
        val local = parse(current) ?: return false
        return remote > local
    }
}
