package dev.flint.browser.ui.components

import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flint.browser.web.FlintWebView
import kotlinx.coroutines.delay

/** How long we wait after the last keystroke before kicking off the search. */
private const val FIND_DEBOUNCE_MS = 250L

/**
 * A slim "Find in page" bar: a query field, previous/next match buttons, and a
 * close button. As the query changes (debounced), the active [FlintWebView]
 * highlights matches via [android.webkit.WebView.findAllAsync]; the arrows step
 * through them with [android.webkit.WebView.findNext]. Closing clears the
 * highlights.
 *
 * Note: [android.webkit.WebView] exposes no `findPrev` — stepping backwards is
 * [android.webkit.WebView.findNext] with `forward = false`, which is exactly how
 * the platform's own find action mode walks up the page.
 *
 * [webView] may be null (a blank or asleep tab): the bar still renders, but its
 * actions are no-ops. When the page reports matches, a total count is shown.
 */
@Composable
fun FindBar(
    webView: FlintWebView?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    // Total matches the page last reported; null until a search has produced one.
    var matchCount by remember { mutableStateOf<Int?>(null) }
    val focusRequester = remember { FocusRequester() }

    // Focus the field as soon as the bar appears so the user can type right away.
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // Debounced search: every keystroke restarts the timer, and only the query that
    // survives the debounce window reaches the WebView. A blank query clears any
    // existing highlights.
    LaunchedEffect(query, webView) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            webView?.clearMatches()
            matchCount = null
            return@LaunchedEffect
        }
        delay(FIND_DEBOUNCE_MS)
        if (query.trim() == trimmed) { // drop stale results if the query moved on
            webView?.findAllAsync(trimmed)
        }
    }

    // Track the page's match count while this bar owns the WebView. The listener is
    // attached for as long as the bar is composed and detached on dispose, so we
    // never leave a dangling callback on a WebView another screen might reuse.
    DisposableEffect(webView) {
        val listener = object : WebView.FindListener {
            override fun onFindResultReceived(
                activeMatchOrdinal: Int,
                numberOfMatches: Int,
                isDoneCounting: Boolean,
            ) {
                // Skip partial "0 found so far" ticks so a page with matches never
                // flashes a misleading "No matches"; the final count always lands.
                if (numberOfMatches > 0 || isDoneCounting) {
                    matchCount = numberOfMatches
                }
            }
        }
        webView?.setFindListener(listener)
        onDispose { webView?.setFindListener(null) }
    }

    // android.webkit.WebView has no findPrev(); stepping backwards is findNext(false).
    fun step(forward: Boolean) {
        webView?.findNext(forward)
    }

    fun close() {
        webView?.clearMatches()
        matchCount = null
        onClose()
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                singleLine = true,
                placeholder = { Text("Find in page", style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { step(true) },
                    onGo = { step(true) },
                ),
                shape = MaterialTheme.shapes.extraSmall,
            )

            val countText = matchCount?.let { count ->
                if (count == 0) "No matches" else count.toString()
            }
            if (countText != null) {
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(onClick = { step(false) }) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Previous match")
            }
            IconButton(onClick = { step(true) }) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Next match")
            }
            IconButton(onClick = { close() }) {
                Icon(Icons.Filled.Close, contentDescription = "Close find bar")
            }
        }
    }
}