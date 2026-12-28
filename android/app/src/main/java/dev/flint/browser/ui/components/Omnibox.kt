package dev.flint.browser.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.UrlUtils
import kotlinx.coroutines.delay
import org.json.JSONArray

/** How long we wait after the last keystroke before querying the data sources. */
private const val SUGGESTION_DEBOUNCE_MS = 200L

/** Hard cap on the number of history/bookmark rows shown. */
private const val MAX_SUGGESTIONS = 8

/** Rows requested from the history table per keystroke (cheap local SQLite read). */
private const val HISTORY_FETCH_LIMIT = 40

private enum class SuggestionKind { HISTORY, BOOKMARK, SEARCH }

private data class Suggestion(
    val url: String,
    val title: String?,
    val kind: SuggestionKind,
)

/**
 * The address bar. Shows the active tab's host, becomes editable on tap, and sends
 * whatever is typed to [onNavigate] (which runs it through URL-vs-search resolution
 * and the privacy engine). The shield on the left reflects how many requests the
 * adblocker has blocked on this page.
 *
 * While focused and non-empty, a popup of suggestions appears below the field:
 * matches from local history and bookmarks, plus a "search for …" row when the
 * input doesn't look like a URL. The popup dismisses on navigate, on back, or when
 * the field loses focus.
 */
@Composable
fun Omnibox(
    activeUrl: String,
    activeTabId: Long,
    isBlank: Boolean,
    blockedCount: Int,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by remember { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<List<Suggestion>>(emptyList()) }
    var showSuggestions by remember { mutableStateOf(false) }

    // Geometry of the field container so the popup lines up directly beneath it.
    val density = LocalDensity.current
    var fieldWidth by remember { mutableStateOf<Dp?>(null) }
    var fieldHeightPx by remember { mutableStateOf(0) }

    // Mirror the active tab's URL into the field whenever we're not editing.
    LaunchedEffect(activeUrl, activeTabId, isBlank) {
        if (!focused) {
            text = if (isBlank) "" else activeUrl
        }
    }

    // Debounced suggestion lookup: every edit restarts the timer, and only the
    // query that survives the debounce window hits the JNI data sources. The read
    // is a small local SQLite query, so running it on the caller's dispatcher is fine.
    LaunchedEffect(text, focused) {
        val query = text.trim()
        if (!focused || query.isEmpty()) {
            suggestions = emptyList()
            showSuggestions = false
            return@LaunchedEffect
        }
        delay(SUGGESTION_DEBOUNCE_MS)
        if (text.trim() == query) { // ignore stale results if text changed while waiting
            suggestions = buildSuggestions(query)
            showSuggestions = suggestions.isNotEmpty()
        }
    }

    // Back dismisses the suggestion popup before anything else handles it.
    BackHandler(enabled = showSuggestions) { showSuggestions = false }

    fun navigate(target: String) {
        showSuggestions = false
        onNavigate(target)
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = if (blockedCount > 0) Icons.Filled.Shield else Icons.Filled.Lock,
            contentDescription = if (blockedCount > 0) "$blockedCount blocked" else "Connection",
            tint = if (blockedCount > 0) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .onGloballyPositioned { coords ->
                    fieldWidth = with(density) { coords.size.width.toDp() }
                    fieldHeightPx = coords.size.height
                },
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        focused = it.isFocused
                        if (!it.isFocused) showSuggestions = false
                    },
                singleLine = true,
                placeholder = { Text("Search or type URL", style = MaterialTheme.typography.bodyMedium) },
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(
                    onGo = { navigate(text) },
                    onSearch = { navigate(text) },
                    onDone = { navigate(text) },
                ),
                shape = MaterialTheme.shapes.extraSmall,
            )
            if (showSuggestions && suggestions.isNotEmpty()) {
                // A plain (non-focusable) popup: it overlays the page below the
                // address bar, keeps the text field focused (so row taps register),
                // and is not clipped by the toolbar row. Dismissal is handled by the
                // BackHandler above, by focus loss, and by navigating away.
                Popup(
                    alignment = Alignment.TopStart,
                    offset = IntOffset(0, fieldHeightPx),
                    onDismissRequest = { showSuggestions = false },
                ) {
                    Surface(
                        modifier = Modifier.width(fieldWidth ?: Dp.Unspecified),
                        shape = MaterialTheme.shapes.extraSmall,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 3.dp,
                        shadowElevation = 6.dp,
                    ) {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            suggestions.forEach { suggestion ->
                                SuggestionRow(suggestion = suggestion) {
                                    navigate(suggestion.url)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (blockedCount > 0) {
            Text(
                text = blockedCount.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
    }
}

@Composable
private fun SuggestionRow(suggestion: Suggestion, onClick: () -> Unit) {
    val icon = when (suggestion.kind) {
        SuggestionKind.HISTORY -> Icons.Filled.History
        SuggestionKind.BOOKMARK -> Icons.Filled.Bookmark
        SuggestionKind.SEARCH -> Icons.Filled.Search
    }
    val kindLabel = when (suggestion.kind) {
        SuggestionKind.HISTORY -> "History"
        SuggestionKind.BOOKMARK -> "Bookmark"
        SuggestionKind.SEARCH -> "Web search"
    }
    val primary = suggestion.title?.takeIf { it.isNotBlank() }
        ?: UrlUtils.displayHost(suggestion.url)
    val secondary = when (suggestion.kind) {
        SuggestionKind.SEARCH -> kindLabel
        else -> UrlUtils.displayHost(suggestion.url)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = kindLabel,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = primary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = secondary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Builds the suggestion list for [query]: case-insensitive substring matches from
 * local history first, then bookmarks (prefix matches ranked ahead of the rest),
 * capped at [MAX_SUGGESTIONS], plus a "search for …" row when the query isn't a URL.
 */
private fun buildSuggestions(query: String): List<Suggestion> {
    val q = query.lowercase()
    val matches = mutableListOf<Suggestion>()
    val seen = mutableSetOf<String>()

    fun absorb(json: String?, kind: SuggestionKind) {
        if (json.isNullOrBlank()) return
        runCatching {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val url = obj.optString("url").takeIf { it.isNotBlank() } ?: continue
                val title = obj.optString("title").takeIf { it.isNotBlank() }
                val matchesQuery = url.contains(q, ignoreCase = true) ||
                    (title != null && title.contains(q, ignoreCase = true))
                if (!matchesQuery) continue
                if (!seen.add(url.lowercase())) continue
                matches += Suggestion(url = url, title = title, kind = kind)
                if (matches.size >= MAX_SUGGESTIONS) return@runCatching
            }
        }
    }

    absorb(FlintCore.nativeSearchHistory(query, HISTORY_FETCH_LIMIT), SuggestionKind.HISTORY)
    absorb(FlintCore.nativeGetBookmarks(), SuggestionKind.BOOKMARK)

    // Stable sort: prefix matches first, history-before-bookmark order preserved
    // within each rank.
    matches.sortBy { suggestion ->
        val startsWith = suggestion.url.lowercase().startsWith(q) ||
            (suggestion.title?.lowercase()?.startsWith(q) == true)
        if (startsWith) 0 else 1
    }

    val result = matches.take(MAX_SUGGESTIONS).toMutableList()
    if (!UrlUtils.isUrlLike(query)) {
        result += Suggestion(
            url = UrlUtils.search(query),
            title = "Search for \"$query\"",
            kind = SuggestionKind.SEARCH,
        )
    }
    return result
}