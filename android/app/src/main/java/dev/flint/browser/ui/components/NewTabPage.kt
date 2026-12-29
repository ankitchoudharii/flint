package dev.flint.browser.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.SolidColor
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

private data class TopSite(val label: String, val url: String)

private val StarterSites = listOf(
    TopSite("Google", "https://www.google.com"),
    TopSite("YouTube", "https://www.youtube.com"),
    TopSite("GitHub", "https://github.com"),
    TopSite("Wikipedia", "https://www.wikipedia.org"),
    TopSite("Reddit", "https://www.reddit.com"),
    TopSite("DuckDuckGo", "https://duckduckgo.com"),
)

/**
 * Minimal Apple-inspired Start Page: pure neutral canvas, clean squircle search
 * bar, and host-deduplicated Favorites tiles with zero visual clutter.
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
    var sites by remember { mutableStateOf(StarterSites) }
    val isTablet = rememberIsTablet()

    LaunchedEffect(refreshTrigger, isPrivate) {
        if (!isPrivate) {
            sites = withContext(Dispatchers.IO) { loadTopSites() }
        } else {
            sites = emptyList()
        }
    }

    fun submit() {
        val q = query.trim()
        if (q.isNotEmpty()) onNavigate(q)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = if (isTablet) 40.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(if (isTablet) 56.dp else 36.dp))

        if (isPrivate) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.VisibilityOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Private",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "History, session tabs, and site data are not saved after you close private tabs.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
            )
        } else {
            Text(
                text = "Flint",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
            )
        }

        Spacer(Modifier.height(20.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .height(48.dp)
                .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search or enter website",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = { submit() },
                            onSearch = { submit() },
                            onDone = { submit() },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { query = "" },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(28.dp))

        if (!isPrivate && sites.isNotEmpty()) {
            Text(
                text = "Favorites",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = TabletContentMaxWidth)
                    .padding(bottom = 12.dp),
            )
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = if (isTablet) 96.dp else 78.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(if (isTablet) 16.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier
                    .widthIn(max = TabletContentMaxWidth)
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                items(sites, key = { it.url }) { site ->
                    SiteTile(site = site, onClick = { onNavigate(site.url) })
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun SiteTile(site: TopSite, onClick: () -> Unit) {
    val letter = remember(site.label) {
        site.label.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: '#'
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = letter.toString(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = site.label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Deduplicate favorites by host (stripping `www.`) so repeated visits to the
 * same site collapse into one clean root tile instead of showing multiple search URLs.
 */
private fun loadTopSites(): List<TopSite> {
    val seenHosts = mutableSetOf<String>()
    val out = mutableListOf<TopSite>()

    runCatching {
        val json = runCatching { FlintCore.nativeGetBookmarks() }.getOrDefault("[]")
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url")
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
            val host = UrlUtils.displayHost(url).lowercase().removePrefix("www.")
            if (host.isBlank() || !seenHosts.add(host)) continue
            val label = o.optString("title").takeIf { it.isNotBlank() } ?: host
            out += TopSite(label = label, url = url)
            if (out.size >= TopSitesLimit) return out
        }
    }

    runCatching {
        val json = runCatching { FlintCore.nativeSearchHistory("", 80) }.getOrDefault("[]")
        val arr = JSONArray(json)
        val counts = LinkedHashMap<String, Int>()
        val lastVisited = HashMap<String, Long>()
        val rootUrlByHost = HashMap<String, String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val url = o.optString("url")
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
            val rawHost = UrlUtils.displayHost(url).lowercase()
            val cleanHost = rawHost.removePrefix("www.")
            if (cleanHost.isBlank() || seenHosts.contains(cleanHost)) continue
            counts[cleanHost] = (counts[cleanHost] ?: 0) + 1
            val at = o.optLong("visited_at", 0L)
            if (at > (lastVisited[cleanHost] ?: 0L)) {
                lastVisited[cleanHost] = at
                rootUrlByHost[cleanHost] = "https://$rawHost"
            }
        }
        for (host in counts.keys.sortedWith { a, b ->
            val byCount = counts.getValue(b).compareTo(counts.getValue(a))
            if (byCount != 0) byCount
            else (lastVisited[b] ?: 0L).compareTo(lastVisited[a] ?: 0L)
        }) {
            seenHosts.add(host)
            out += TopSite(label = host, url = rootUrlByHost[host] ?: "https://$host")
            if (out.size >= TopSitesLimit) return out
        }
    }

    return if (out.isEmpty()) StarterSites else out.take(TopSitesLimit)
}
