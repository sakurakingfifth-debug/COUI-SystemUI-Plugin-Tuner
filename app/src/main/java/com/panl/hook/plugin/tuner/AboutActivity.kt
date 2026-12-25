package com.panl.hook.plugin.tuner

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.panl.pui.PuiGroup
import com.panl.pui.PuiIcon
import com.panl.pui.PuiListRow
import com.panl.pui.PuiNavContentPadding
import com.panl.pui.PuiPageTitle
import com.panl.pui.PuiTheme
import com.panl.pui.rememberNavigationBarHeight
import com.panl.pui.rememberStatusBarHeight
import com.itgsa.animation.sharedview.ViewAnimationManager
import com.itgsa.animation.sharedview.ViewAnimationType

/**
 * 关于页：首页那张卡片点开后的落点。
 *
 * 打开的动画是一镜到底（SharedViewKit），返回时如果原卡片已经不可见，
 * 就退化成淡出，避免缩回一个错误的位置。
 */
class AboutActivity : ComponentActivity() {

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        setContent {
            PuiTheme {
                AboutScreen(onBack = { backWithAnimation() })
            }
        }
    }

    private fun backWithAnimation() {
        try {
            val cfg = com.itgsa.animation.sharedview.ViewAnimationConfig()
                .setBackAnimType(ViewAnimationType.VIEW_ANIM_FADE_OUT)
            ViewAnimationManager.overrideViewAnimationTransition(this, cfg.toBundle())
        } catch (t: Throwable) {
            // 设备不支持或参数不认识：直接退，系统会用自己的转场
        }
        finish()
    }
}

private const val REPO_URL = "https://github.com/sakurakingfifth-debug/COUI-SystemUI-Plugin-Tuner"

@Composable
private fun AboutScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    androidx.activity.compose.BackHandler { onBack() }
    val statusH = rememberStatusBarHeight()
    val navH = rememberNavigationBarHeight()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = statusH + 20.dp,
            bottom = PuiNavContentPadding + navH
        )
    ) {
        item { PuiPageTitle(stringResource(R.string.about_title)) }

        item {
            PuiGroup(title = null) {
                PuiListRow(
                    icon = null,
                    vector = com.panl.pui.PuiInformation3,
                    title = stringResource(R.string.about_version),
                    subtitle = "v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
                    showDivider = true
                )
                PuiListRow(
                    icon = null,
                    vector = com.panl.pui.PuiSmartphone,
                    title = stringResource(R.string.about_device),
                    subtitle = Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE,
                    showDivider = true
                )
                PuiListRow(
                    icon = null,
                    vector = com.panl.pui.PuiCode,
                    title = stringResource(R.string.about_repo),
                    subtitle = stringResource(R.string.about_repo_sub),
                    showDivider = false,
                    showChevron = true,
                    onClick = {
                        try {
                            ctx.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(REPO_URL)
                                )
                            )
                        } catch (t: Throwable) {
                            // 没有浏览器就退化成复制链接
                            val cm = ctx.getSystemService(
                                android.content.Context.CLIPBOARD_SERVICE
                            ) as android.content.ClipboardManager
                            cm.setPrimaryClip(
                                android.content.ClipData.newPlainText("repo", REPO_URL)
                            )
                            android.widget.Toast.makeText(
                                ctx, R.string.about_repo_copied, android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            }
        }

        item {
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.about_oppo_font_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}
