package com.panl.hook.plugin.tuner

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.panl.pui.PuiTheme
import java.net.URL

/** 制作者页：两位作者的 GitHub 头像与主页。 */
class CreditsActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        setContent {
            PuiTheme {
                CreditsScreen(onBack = { finish() })
            }
        }
    }
}

private data class Author(val role: String, val name: String, val user: String)

private val AUTHORS = listOf(
    Author("主作者", "天伞桜", "sakurakingfifth-debug"),
    Author("协作者", "immorgue", "immorgue")
)

@Composable
private fun CreditsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val statusH = com.panl.pui.rememberStatusBarHeight()
    androidx.compose.foundation.lazy.LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.surface),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = statusH + 20.dp,
            bottom = 40.dp
        )
    ) {
        item { com.panl.pui.PuiPageTitle("制作者") }

        item {
        Column {
        val main = AUTHORS.filter { it.role == "主作者" }
        val others = AUTHORS.filter { it.role != "主作者" }
        main.forEach { a -> AuthorCard(a) { open(ctx, a) } }
        Spacer(Modifier.height(20.dp))
        SectionLabel("协作者")
        others.forEach { a -> AuthorCard(a) { open(ctx, a) } }
        }
        }
    }
}

private fun open(ctx: android.content.Context, a: Author) {
    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${a.user}")))
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 10.dp)
    )
}

@Composable
private fun AuthorCard(a: Author, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(a.user) {
        // 必须切到 IO：LaunchedEffect 默认跑在主线程，直接联网会 NetworkOnMainThreadException
        bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                URL("https://avatars.githubusercontent.com/${a.user}?size=160")
                    .openStream().use(BitmapFactory::decodeStream)
            }.getOrNull()
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .background(scheme.surfaceContainerLowest)
            .clickable { onClick() }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val b = bmp
        if (b != null) {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
            )
        } else {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(scheme.surfaceVariant)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(verticalArrangement = Arrangement.Center) {
            Text(
                a.name,
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface
            )
            Text(
                "github.com/${a.user}",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant
            )
        }
    }
}
