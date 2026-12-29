package dev.flint.browser.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.UrlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

private data class BookmarkEntry(val title: String, val url: String)

/**
 * A slim strip of chips giving one-tap access to the saved bookmarks, meant to
 * sit under the address bar. Reads straight from the Rust store (same JSON
 * contract the bookmarks screen uses). Renders nothing while the list is
 * empty — including before the first load — so it occupies no space when
 * unused, and re-reads whenever it re-enters composition so newly-added
 * bookmarks show up without the caller doing anything.
 */
@Composable
fun BookmarksBar(
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    refreshTrigger: Int = 0,
) {
    var bookmarks by remember { mutableStateOf<List<BookmarkEntry>>(emptyList()) }

    LaunchedEffect(refreshTrigger) {
        bookmarks = withContext(Dispatchers.IO) { loadBookmarks() }
    }

    if (bookmarks.isEmpty()) return

    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(bookmarks, key = { it.url }) { entry ->
            BookmarkChip(
                entry = entry,
                onOpen = { onOpen(entry.url) },
            )
        }
    }
}

@Composable
private fun BookmarkChip(
    entry: BookmarkEntry,
    onOpen: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .widthIn(max = 180.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onOpen),
    ) {
        Text(
            text = entry.title.ifBlank { UrlUtils.displayHost(entry.url) },
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/** Bookmarks in the store's order (newest-first); empty on any failure. */
private fun loadBookmarks(): List<BookmarkEntry> = runCatching {
    val raw = runCatching { FlintCore.nativeGetBookmarks() }.getOrDefault("[]")
    val arr = JSONArray(raw)
    buildList {
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url")
            if (url.isBlank()) continue
            add(BookmarkEntry(title = o.optString("title"), url = url))
        }
    }
}.getOrDefault(emptyList())