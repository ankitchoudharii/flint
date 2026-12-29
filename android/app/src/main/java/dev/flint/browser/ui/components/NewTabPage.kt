package dev.flint.browser.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.ui.theme.TabletContentMaxWidth
import dev.flint.browser.ui.theme.rememberIsTablet
import dev.flint.browser.web.UrlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

private const val TopSitesLimit = 12

/** One tile in the top-sites grid. */
private data class TopSite(val url: String)

/**
 * Chrome/Brave-style new tab page: a Brave-style Flint Shields stats card,
 * prominent rounded search pill, quick-action library pills, and a responsive
 * grid of the user's most-visited sites below — bookmarks first, then
 * frequently-seen history (repeat visits rank higher). Everything is read
 * locally from the Rust store over JNI; any hiccup degrades to an empty grid,
 * never a crash. Letter avatars stand in for favicons (not exposed over JNI yet).
 */
@Composable
fun NewTabPage(
    onNavigate: (String) -> Unit,
    blockedCount: Int = 0,
    isPrivate: Boolean = false,
    onOpenBookmarks: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
    refreshTrigger: Int = 0,
) {
    var query by remember { mutableStateOf("") }
    // null = still loading (show nothing), empty list = loaded but no sites yet.
    var sites by remember { mutableStateOf<List<TopSite>?>(null) }
    val isTablet = rememberIsTablet()

    LaunchedEffect(refreshTrigger) {
        sites = withContext(Dispatchers.IO) { loadTopSites() }
    }

    fun submit() {
        val q = query.trim()
        if (q.isNotEmpty()) onNavigate(q)
    }

    val bgBrush = Brush.verticalGradient(
        colors = if (isPrivate) {
            listOf(
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
                MaterialTheme.colorScheme.background,
            )
        } else {
            listOf(
                MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.05f),
                MaterialTheme.colorScheme.background,
            )
        },
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .background(bgBrush)
            .padding(horizontal = if (isTablet) 32.dp else 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(if (isTablet) 40.dp else 20.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .background(
                        if (isPrivate) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                        RoundedCornerShape(10.dp),
                    ),
            ) {
                Icon(
                    imageVector = if (isPrivate) Icons.Filled.VisibilityOff else Icons.Filled.Shield,
                    contentDescription = null,
                    tint = if (isPrivate) MaterialTheme.colorScheme.onSecondary else MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = if (isPrivate) "Private Tab" else "Flint",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        Spacer(Modifier.height(16.dp))

        if (isPrivate) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp),
            ) {
                Text(
                    text = "You've gone private. Flint won't save your browsing history, session tabs, or site storage after you close all private tabs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            ShieldsStatsCard(blockedCount = blockedCount)
        }

        Spacer(Modifier.height(16.dp))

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

        Spacer(Modifier.height(16.dp))

        QuickActionsRow(
            onOpenBookmarks = onOpenBookmarks,
            onOpenHistory = onOpenHistory,
            onOpenDownloads = onOpenDownloads,
            onOpenSettings = onOpenSettings,
            isTablet = isTablet,
        )

        Spacer(Modifier.height(20.dp))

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
                columns = GridCells.Adaptive(minSize = if (isTablet) 112.dp else 92.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(if (isTablet) 16.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier
                    .widthIn(max = TabletContentMaxWidth)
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

/** Brave-style Privacy Stats card showing blocked count, estimated data saved, and time saved. */
@Composable
private fun ShieldsStatsCard(blockedCount: Int) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 640.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Flint Privacy Stats",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(percent = 50),
                ) {
                    Text(
                        text = "Shields Up",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                StatMetricColumn(
                    value = blockedCount.toString(),
                    label = "Trackers & ads",
                    highlight = true,
                    modifier = Modifier.weight(1f),
                )
                StatMetricColumn(
                    value = formatDataSaved(blockedCount),
                    label = "Est. data saved",
                    highlight = false,
                    modifier = Modifier.weight(1f),
                )
                StatMetricColumn(
                    value = formatTimeSaved(blockedCount),
                    label = "Est. time saved",
                    highlight = false,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun StatMetricColumn(
    value: String,
    label: String,
    highlight: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatDataSaved(blockedCount: Int): String {
    val kb = blockedCount * 48L
    return when {
        kb < 1024 -> "${kb} KB"
        kb < 1024 * 1024 -> String.format("%.1f MB", kb / 1024f)
        else -> String.format("%.2f GB", kb / (1024f * 1024f))
    }
}

private fun formatTimeSaved(blockedCount: Int): String {
    val secs = (blockedCount * 50L) / 1000L
    return when {
        secs < 60 -> "${secs}s"
        secs < 3600 -> "${secs / 60}m"
        else -> "${secs / 3600}h"
    }
}

/** 1-tap tonal icon-pill row for jumping straight to browser library screens. */
@Composable
private fun QuickActionsRow(
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
    isTablet: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 640.dp),
        horizontalArrangement = Arrangement.spacedBy(if (isTablet) 12.dp else 8.dp),
    ) {
        QuickActionPill(
            icon = Icons.Filled.Bookmark,
            label = "Bookmarks",
            onClick = onOpenBookmarks,
            modifier = Modifier.weight(1f),
        )
        QuickActionPill(
            icon = Icons.Filled.History,
            label = "History",
            onClick = onOpenHistory,
            modifier = Modifier.weight(1f),
        )
        QuickActionPill(
            icon = Icons.Filled.Download,
            label = "Downloads",
            onClick = onOpenDownloads,
            modifier = Modifier.weight(1f),
        )
        QuickActionPill(
            icon = Icons.Filled.Settings,
            label = "Settings",
            onClick = onOpenSettings,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QuickActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** A single top-site tile: letter avatar in a rounded square, host beneath. */
@Composable
private fun SiteTile(site: TopSite, onClick: () -> Unit) {
    val host = remember(site.url) { UrlUtils.displayHost(site.url).removePrefix("www.") }
    val letter = remember(host) { host.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: '#' }
    val avatarColor = remember(host) { avatarColorFor(host) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(56.dp)
                .background(avatarColor, RoundedCornerShape(16.dp)),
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
