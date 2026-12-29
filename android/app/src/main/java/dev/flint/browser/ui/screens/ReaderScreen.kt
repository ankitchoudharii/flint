package dev.flint.browser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.flint.browser.web.ReaderArticle
import dev.flint.browser.web.UrlUtils

/** The text sizes A- / A+ cycle through, small → large. */
private val READER_FONT_SIZES = listOf(15.sp, 17.sp, 19.sp, 22.sp, 26.sp)

/** Longest comfortable measure for prose; narrower screens just fill up. */
private val READER_MAX_WIDTH = 720.dp

/**
 * Distraction-free reading view for an extracted [ReaderArticle]: title,
 * source host, and the prose itself in a serif face at an adjustable size —
 * nothing else. The top bar mirrors [HistoryScreen]'s (status-bar inset +
 * `AutoMirrored.Filled.ArrowBack`); colors come from MaterialTheme, so dark
 * mode is handled for free.
 */
@Composable
fun ReaderScreen(
    article: ReaderArticle,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Start one step above the smallest so A- has somewhere to go.
    var sizeIndex by remember { mutableStateOf(2) }
    val fontSize = READER_FONT_SIZES[sizeIndex]
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // ---- top bar: back + title + text-size controls -------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = article.title.ifBlank { UrlUtils.displayHost(article.url) },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { sizeIndex = (sizeIndex - 1).coerceAtLeast(0) },
                enabled = sizeIndex > 0,
            ) {
                Text("A-", style = MaterialTheme.typography.titleSmall)
            }
            IconButton(
                onClick = { sizeIndex = (sizeIndex + 1).coerceAtMost(READER_FONT_SIZES.lastIndex) },
                enabled = sizeIndex < READER_FONT_SIZES.lastIndex,
            ) {
                Text("A+", style = MaterialTheme.typography.titleMedium)
            }
        }

        // ---- the reading column -------------------------------------------
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.widthIn(max = READER_MAX_WIDTH)) {
                if (article.title.isNotBlank()) {
                    Text(
                        text = article.title,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = FontFamily.Serif,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = UrlUtils.displayHost(article.url),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Spacer(Modifier.height(20.dp))
                }
                Text(
                    text = article.markdownOrText,
                    fontSize = fontSize,
                    // Generous leading — the single biggest readability win.
                    lineHeight = (fontSize.value * 1.6f).sp,
                    fontFamily = FontFamily.Serif,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                // Breathing room past the last line so the scroll feels calm.
                Spacer(Modifier.height(48.dp))
            }
        }
    }
}