package dev.flint.browser.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.VisibilityOff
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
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

private const val SUGGESTION_DEBOUNCE_MS = 140L
private const val MAX_SUGGESTIONS = 8
private const val HISTORY_FETCH_LIMIT = 40

private enum class SuggestionKind { HISTORY, BOOKMARK, SEARCH }

private data class Suggestion(
    val url: String,
    val title: String?,
    val kind: SuggestionKind,
)

/**
 * Apple/Chromium-inspired rounded address bar.
 * - Unfocused: renders crisp annotated URL (`domain` in primary text + `/path?query` in muted text) with ellipsis.
 * - Focused: activates `BasicTextField` with the full URL selected and debounced local suggestions.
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
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var fieldWidth by remember { mutableStateOf<Dp?>(null) }
    var fieldHeightPx by remember { mutableIntStateOf(0) }

    // Keep text synced when not editing.
    LaunchedEffect(activeUrl, activeTabId, isBlank, focused) {
        if (!focused) {
            text = TextFieldValue(if (isBlank) "" else activeUrl)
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

    BackHandler(enabled = showSuggestions || focused) {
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
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = if (focused) 1.dp else 0.5.dp,
                color = if (focused) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
            ),
            tonalElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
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
                            isPrivate && (isBlank || focused) -> Icons.Rounded.VisibilityOff
                            isBlank || focused -> Icons.Rounded.Search
                            isHttps -> Icons.Rounded.Lock
                            else -> Icons.Rounded.LockOpen
                        },
                        contentDescription = when {
                            isPrivate -> "Private tab"
                            isBlank || focused -> "Search"
                            isHttps -> "Secure connection"
                            else -> "Connection not secure"
                        },
                        tint = when {
                            isBlank || focused -> MaterialTheme.colorScheme.onSurfaceVariant
                            isHttps -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(enabled = !focused) {
                            focusRequester.requestFocus()
                        },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    // Always mount BasicTextField so FocusRequester works instantly on tap.
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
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
                            color = if (focused) MaterialTheme.colorScheme.onSurface
                            else androidx.compose.ui.graphics.Color.Transparent,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = { navigate(text.text) },
                            onSearch = { navigate(text.text) },
                            onDone = { navigate(text.text) },
                        ),
                    )

                    if (!focused) {
                        if (isBlank) {
                            Text(
                                text = "Search or enter website",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            val display = remember(activeUrl) { UrlUtils.displayUrl(activeUrl) }
                            val host = remember(activeUrl) { UrlUtils.displayHost(activeUrl) }
                            val annotated = remember(display, host) {
                                buildAnnotatedString {
                                    val hostIdx = if (host.isNotBlank()) display.indexOf(host) else -1
                                    if (hostIdx >= 0) {
                                        if (hostIdx > 0) {
                                            withStyle(SpanStyle(color = androidx.compose.ui.graphics.Color.Unspecified)) {
                                                append(display.substring(0, hostIdx))
                                            }
                                        }
                                        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) {
                                            append(host)
                                        }
                                        val restStart = hostIdx + host.length
                                        if (restStart < display.length) {
                                            withStyle(SpanStyle(color = androidx.compose.ui.graphics.Color.Unspecified.copy(alpha = 0.62f))) {
                                                append(display.substring(restStart))
                                            }
                                        }
                                    } else {
                                        append(display)
                                    }
                                }
                            }
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else if (text.text.isEmpty()) {
                        Text(
                            text = "Search or enter website",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (focused && text.text.isNotEmpty()) {
                    IconButton(
                        onClick = { text = TextFieldValue("") },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Close,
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
                            imageVector = if (isBookmarked) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                            contentDescription = if (isBookmarked) "Remove bookmark" else "Add bookmark",
                            tint = if (isBookmarked) MaterialTheme.colorScheme.onSurface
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
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                    tonalElevation = 2.dp,
                    shadowElevation = 10.dp,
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
                                } else null,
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
        SuggestionKind.HISTORY -> Icons.Rounded.History
        SuggestionKind.BOOKMARK -> Icons.Rounded.Bookmark
        SuggestionKind.SEARCH -> Icons.Rounded.Search
    }
    val kindLabel = when (suggestion.kind) {
        SuggestionKind.HISTORY -> "History"
        SuggestionKind.BOOKMARK -> "Bookmark"
        SuggestionKind.SEARCH -> "Search"
    }
    val primary = suggestion.title?.takeIf { it.isNotBlank() }
        ?: UrlUtils.displayUrl(suggestion.url)
    val secondary = when (suggestion.kind) {
        SuggestionKind.SEARCH -> kindLabel
        else -> UrlUtils.displayUrl(suggestion.url)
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
                    imageVector = Icons.Rounded.NorthWest,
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
