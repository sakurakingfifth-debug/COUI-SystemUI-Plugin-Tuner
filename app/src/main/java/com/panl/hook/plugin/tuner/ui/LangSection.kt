package com.panl.hook.plugin.tuner.ui

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.panl.hook.plugin.tuner.R
import com.panl.pui.PuiGroup
import com.panl.pui.PuiIcon
import com.panl.pui.PuiListRow

/**
 * 应用内语言。走系统提供的 per-app language（API 33+）：
 * 写进 LocaleManager 后由系统负责持久化和重建界面，不用自己维护 attachBaseContext。
 *
 * 语言名用各自的写法（endonym），不翻译——这是各系统的通行做法，
 * 免得用户切到看不懂的语言后找不到怎么切回来。
 */
data class LangOption(val tag: String?, val label: String)

val LANG_OPTIONS = listOf(
    LangOption(null, "跟随系统语言"),
    LangOption("zh-Hans", "简体中文"),
    LangOption("zh-Hant-HK", "繁體中文（香港）"),
    LangOption("zh-Hant-TW", "繁體中文（台灣）"),
    LangOption("yue-Hans-CN", "粵語（中國）"),
    LangOption("yue-Hant-HK", "粵語（香港）"),
    LangOption("en", "English"),
    LangOption("ja", "日本語"),
    LangOption("ko", "한국어"),
    LangOption("de", "Deutsch"),
    LangOption("nl", "Nederlands"),
    LangOption("sv", "Svenska"),
    LangOption("da", "Dansk"),
    LangOption("nb", "Norsk"),
    LangOption("fr", "Français"),
    LangOption("es", "Español"),
    LangOption("it", "Italiano"),
    LangOption("pt", "Português"),
    LangOption("ru", "Русский"),
    LangOption("pl", "Polski"),
    LangOption("uk", "Українська"),
    LangOption("cs", "Čeština"),
    LangOption("hi", "हिन्दी"),
    LangOption("vi", "Tiếng Việt"),
    LangOption("th", "ไทย"),
    LangOption("in", "Bahasa Indonesia"),
    LangOption("km", "ខ្មែរ"),
    LangOption("my", "မြန်မာ"),
    LangOption("fil", "Filipino")
)

/** 当前生效的语言标签；null 表示跟随系统。 */
fun currentLangTag(ctx: Context): String? {
    val lm = ctx.getSystemService(LocaleManager::class.java) ?: return null
    val list = lm.applicationLocales
    if (list.isEmpty) return null
    return list[0]?.toLanguageTag()
}

private fun sameLang(a: String?, b: String?): Boolean {
    if (a == null || b == null) return a == b
    // 系统可能把 zh-Hans 归一成 zh-Hans-CN 之类，这里只比较语言 + 文字 + 地区里有值的部分
    val x = a.lowercase().replace('_', '-').split('-')
    val y = b.lowercase().replace('_', '-').split('-')
    if (x[0] != y[0]) return false
    val xs = x.drop(1).filter { it.length == 4 }.firstOrNull()
    val ys = y.drop(1).filter { it.length == 4 }.firstOrNull()
    if (xs != null && ys != null && xs != ys) return false
    val xr = x.lastOrNull()?.takeIf { it.length == 2 }
    val yr = y.lastOrNull()?.takeIf { it.length == 2 }
    return xr == null || yr == null || xr == yr
}

fun applyLang(ctx: Context, tag: String?) {
    val lm = ctx.getSystemService(LocaleManager::class.java) ?: return
    val target =
        if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    if (lm.applicationLocales == target) return
    lm.applicationLocales = target
    // 部分 ROM 收到 per-app locale 变化后不会自动重建界面（实测 PLG110 就是），
    // 结果就是「点了简体，界面还是繁体、勾还在原来那项」。这里直接自己重建。
    (ctx as? android.app.Activity)?.recreate()
}

@Composable
internal fun LangSection() {
    val ctx = LocalContext.current
    val current = currentLangTag(ctx)
    val followLabel = stringResource(R.string.lang_follow)
    Column {
        PuiGroup(title = null) {
            LANG_OPTIONS.forEachIndexed { i, opt ->
                val selected = if (opt.tag == null) current == null else sameLang(current, opt.tag)
                PuiListRow(
                    icon = null,
                    title = if (opt.tag == null) followLabel else opt.label,
                    showDivider = i != LANG_OPTIONS.lastIndex,
                    showChevron = false,
                    trailing = if (selected) {
                        {
                            androidx.compose.material3.Icon(
                                imageVector = com.panl.pui.PuiCheckCircle,
                                contentDescription = null,
                                tint = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    } else null,
                    onClick = { applyLang(ctx, opt.tag) }
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        androidx.compose.material3.Text(
            text = stringResource(R.string.lang_hint),
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
    }
}
