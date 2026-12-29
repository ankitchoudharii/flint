package dev.flint.browser.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.UrlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** How long we wait after the last keystroke before querying the data sources. */
private const val SUGGESTION_DEBOUNCE_MS = 160L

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
 * Compact pill-shaped address bar. Shows the active tab's URL, becomes editable on tap,
 * and sends whatever is typed to [onNavigate]. Runs suggestion queries off the main thread
 * and opens the suggestions popup above or below depending on [popupAbove].
 */
@Composable
fun Omnibox(
    activeUrl: String,
    activeTabId: Long,
    isBlank: Boolean,
    isPrivate: Boolean = false,
    searchSuggestionsEnabled: Boolean,
    searchTemplate: String = UrlUtils.DEFAULT_SEARCH_TEMPLATE,
    isBookmarked: Boolean = false,
    onNavigate: (String) -> Unit,
    onSiteInfoClick: () -> Unit = {},
    onToggleBookmark: () -> Unit = {},
    modifier: Modifier = Modifier,
    popupAbove: Boolean = false,
) {
    var text by remember { mutableStateOf(TextFieldValue()) }
    var focused by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<List<Suggestion>>(emptyList()) }
    var showSuggestions by remember { mutableStateOf(false) }

    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var fieldWidth by remember { mutableStateOf<Dp?>(null) }
    var fieldHeightPx by remember { mutableIntStateOf(0) }

    // Mirror the active tab's display host into the field whenever we're not editing.
    LaunchedEffect(activeUrl, activeTabId, isBlank, focused) {
        if (!focused) {
            val display = if (isBlank) "" else UrlUtils.displayHost(activeUrl)
            text = TextFieldValue(display)
        }
    }

    // Debounced suggestion lookup off the main thread.
    LaunchedEffect(text.text, focused, searchSuggestionsEnabled) {
        val query = text.text.trim()
        if (!focused || !searchSuggestionsEnabled || query.isEmpty()) {
            suggestions = emptyList()
            showSuggestions = false
            return@LaunchedEffect
        }
        delay(SUGGESTION_DEBOUNCE_MS)
        if (text.text.trim() == query) {
            val loaded = withContext(Dispatchers.IO) { buildSuggestions(query, searchTemplate) }
            if (text.text.trim() == query && focused) {
                suggestions = loaded
                showSuggestions = loaded.isNotEmpty()
            }
        }
    }

    BackHandler(enabled = showSuggestions) {
        showSuggestions = false
        focusManager.clearFocus()
    }

    fun navigate(target: String) {
        showSuggestions = false
        focusManager.clearFocus()
        keyboardController?.hide()
        onNavigate(target)
    }

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            val w = with(density) { coords.size.width.toDp() }
            if (fieldWidth != w) fieldWidth = w
            if (fieldHeightPx != coords.size.height) fieldHeightPx = coords.size.height
        },
    ) {
        val isHttps = activeUrl.startsWith("https://", ignoreCase = true)
        Surface(
            shape = RoundedCornerShape(50),
            color = if (isPrivate) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.surfaceContainerHighest,
            border = BorderStroke(
                width = if (focused) 1.5.dp else 1.dp,
                color = when {
                    focused && isPrivate -> MaterialTheme.colorScheme.secondary
                    focused -> MaterialTheme.colorScheme.primary
                    isPrivate -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                    else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                },
            ),
            tonalElevation = if (focused) 2.dp else 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(enabled = !isBlank && !focused, onClick = onSiteInfoClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when {
                            isPrivate && (isBlank || focused) -> Icons.Filled.VisibilityOff
                            isBlank || focused -> Icons.Filled.Search
                            isHttps -> Icons.Filled.Lock
                            else -> Icons.Filled.LockOpen
                        },
                        contentDescription = when {
                            isPrivate -> "Private tab"
                            isBlank || focused -> "Search"
                            isHttps -> "Secure connection"
                            else -> "Connection not secure"
                        },
                        tint = when {
                            isPrivate -> MaterialTheme.colorScheme.secondary
                            isBlank || focused -> MaterialTheme.colorScheme.onSurfaceVariant
                            isHttps -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }

                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (text.text.isEmpty()) {
                        Text(
                            text = "Search or type URL",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged {
                                val newlyFocused = it.isFocused
                                if (newlyFocused && !focused) {
                                    text = if (isBlank) {
                                        TextFieldValue("")
                                    } else {
                                        TextFieldValue(activeUrl, TextRange(0, activeUrl.length))
                                    }
                                } else if (!newlyFocused) {
                                    showSuggestions = false
                                }
                                focused = newlyFocused
                            },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = { navigate(text.text) },
                            onSearch = { navigate(text.text) },
                            onDone = { navigate(text.text) },
                        ),
                    )
                }

                if (focused && text.text.isNotEmpty()) {
                    IconButton(
                        onClick = { text = TextFieldValue("") },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Clear",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else if (!focused && !isBlank) {
                    IconButton(
                        onClick = onToggleBookmark,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Filled.Star else Icons.Filled.StarBorder,
                            contentDescription = if (isBookmarked) "Remove bookmark" else "Add bookmark",
                            tint = if (isBookmarked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (showSuggestions && suggestions.isNotEmpty()) {
            Popup(
                alignment = if (popupAbove) Alignment.BottomStart else Alignment.TopStart,
                offset = IntOffset(0, if (popupAbove) -fieldHeightPx - 8 else fieldHeightPx + 8),
                onDismissRequest = { showSuggestions = false },
            ) {
                Surface(
                    modifier = Modifier.width(fieldWidth ?: Dp.Unspecified),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 4.dp,
                    shadowElevation = 8.dp,
                ) {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                    ) {
                        items(
                            items = suggestions,
                            key = { "${it.kind.name}:${it.url}" },
                        ) { suggestion ->
                            SuggestionRow(
                                suggestion = suggestion,
                                onClick = { navigate(suggestion.url) },
                                onFill = if (suggestion.kind != SuggestionKind.SEARCH) {
                                    {
                                        text = TextFieldValue(
                                            suggestion.url,
                                            selection = TextRange(suggestion.url.length),
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(
    suggestion: Suggestion,
    onClick: () -> Unit,
    onFill: (() -> Unit)? = null,
) {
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
            .padding(horizontal = 14.dp, vertical = 10.dp),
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
        if (onFill != null) {
            IconButton(
                onClick = onFill,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.NorthWest,
                    contentDescription = "Fill URL",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun buildSuggestions(query: String, searchTemplate: String): List<Suggestion> {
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

    matches.sortBy { suggestion ->
        val startsWith = suggestion.url.lowercase().startsWith(q) ||
            (suggestion.title?.lowercase()?.startsWith(q) == true)
        if (startsWith) 0 else 1
    }

    val result = matches.take(MAX_SUGGESTIONS).toMutableList()
    if (!UrlUtils.isUrlLike(query)) {
        result += Suggestion(
            url = UrlUtils.search(query, searchTemplate),
            title = "Search for \"$query\"",
            kind = SuggestionKind.SEARCH,
        )
    }
    return result
}
