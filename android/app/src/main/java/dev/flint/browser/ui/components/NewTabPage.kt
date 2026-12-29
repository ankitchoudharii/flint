package dev.flint.browser.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.UrlUtils
import org.json.JSONArray

private const val TopSitesLimit = 12

/** One tile in the top-sites grid. */
private data class TopSite(val url: String)

/**
 * Chrome/Brave-style new tab page: a prominent rounded search pill up top, and a
 * responsive grid of the user's most-visited sites below it — bookmarks first,
 * then frequently-seen history (repeat visits rank higher). Everything is read
 * locally from the Rust store over JNI; any hiccup degrades to an empty grid,
 * never a crash. Letter avatars stand in for favicons (not exposed over JNI yet).
 */
@Composable
fun NewTabPage(
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    // null = still loading (show nothing), empty list = loaded but no sites yet.
    var sites by remember { mutableStateOf<List<TopSite>?>(null) }

    LaunchedEffect(Unit) {
        sites = loadTopSites()
    }

    fun submit() {
        val q = query.trim()
        if (q.isNotEmpty()) onNavigate(q)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(48.dp))

        Text(
            text = "Flint",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.primary,
        )

        Spacer(Modifier.height(24.dp))

        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            placeholder = {
                Text(
                    text = "Search or type URL",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            leadingIcon = {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Clear search",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(percent = 50),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(
                onGo = { submit() },
                onSearch = { submit() },
                onDone = { submit() },
            ),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                cursorColor = MaterialTheme.colorScheme.primary,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )

        Spacer(Modifier.height(28.dp))

        val current = sites
        if (current == null) {
            // Still loading — keep the page calm, show nothing yet.
            Spacer(Modifier.weight(1f))
        } else if (current.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Sites you visit often will show up here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 96.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                items(current, key = { it.url }) { site ->
                    SiteTile(site = site, onClick = { onNavigate(site.url) })
                }
            }
        }
    }
}

/** A single top-site tile: letter avatar in a tinted circle, host beneath. */
@Composable
private fun SiteTile(site: TopSite, onClick: () -> Unit) {
    val host = remember(site.url) { UrlUtils.displayHost(site.url).removePrefix("www.") }
    val letter = remember(host) { host.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: '#' }
    val avatarColor = remember(host) { avatarColorFor(host) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(56.dp)
                .background(avatarColor, CircleShape),
        ) {
            Text(
                text = letter.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = host,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
        )
    }
}

// Calm, slightly muted avatar hues — readable with white lettering in both themes.
private val AvatarPalette = listOf(
    Color(0xFFB45309), // ember
    Color(0xFF4A6FA5), // dusty blue
    Color(0xFF5B8C5A), // moss
    Color(0xFF8E6BAF), // plum
    Color(0xFFC2607F), // rose
    Color(0xFF3E7C7B), // teal
    Color(0xFF6D5B4B), // umber
    Color(0xFF546E7A), // slate
)

/** Deterministic avatar color for a host (stable across launches and themes). */
private fun avatarColorFor(host: String): Color {
    val h = host.hashCode()
    return AvatarPalette[((h % AvatarPalette.size) + AvatarPalette.size) % AvatarPalette.size]
}

/**
 * Bookmarks (newest first) + frequently-seen history (repeat visits rank higher,
 * ties broken by most recent visit), deduped by URL, capped at [TopSitesLimit].
 * Every JNI read is wrapped in runCatching: a failure yields an empty list.
 */
private fun loadTopSites(): List<TopSite> {
    val seen = mutableSetOf<String>()
    val out = mutableListOf<TopSite>()

    // Bookmarks first — an explicit save outranks mere traffic.
    runCatching {
        val json = runCatching { FlintCore.nativeGetBookmarks() }.getOrDefault("[]")
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val url = arr.getJSONObject(i).optString("url")
            if (url.isBlank() || !seen.add(url)) continue
            out += TopSite(url)
            if (out.size >= TopSitesLimit) return out
        }
    }

    // Then history, ranked by visit count (repeats ≈ frequent) with recency as tiebreak.
    runCatching {
        val json = runCatching { FlintCore.nativeSearchHistory("", 40) }.getOrDefault("[]")
        val arr = JSONArray(json)
        val counts = LinkedHashMap<String, Int>()
        val lastVisited = HashMap<String, Long>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url")
            if (url.isBlank() || !seen.add(url)) continue
            counts[url] = (counts[url] ?: 0) + 1
            val at = o.optLong("visited_at", 0L)
            if (at > (lastVisited[url] ?: 0L)) lastVisited[url] = at
        }
        for (url in counts.keys.sortedWith { a, b ->
            val byCount = counts.getValue(b).compareTo(counts.getValue(a))
            if (byCount != 0) byCount
            else (lastVisited[b] ?: 0L).compareTo(lastVisited[a] ?: 0L)
        }) {
            out += TopSite(url)
            if (out.size >= TopSitesLimit) return out
        }
    }

    return out.take(TopSitesLimit)
}
