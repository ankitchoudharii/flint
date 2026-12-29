package dev.flint.browser.ui.components

import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flint.browser.ui.theme.rememberIsTablet
import dev.flint.browser.web.FlintWebView
import kotlinx.coroutines.delay

/** How long we wait after the last keystroke before kicking off the search. */
private const val FIND_DEBOUNCE_MS = 220L

/**
 * Compact "Find in page" bar: a query field, match count, previous/next match
 * buttons, and a close button. Constrained to a comfortable width on tablets.
 */
@Composable
fun FindBar(
    webView: FlintWebView?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var matchCount by remember { mutableStateOf<Int?>(null) }
    var activeOrdinal by remember { mutableStateOf(0) }
    val focusRequester = remember { FocusRequester() }
    val isTablet = rememberIsTablet()

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    LaunchedEffect(query, webView) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            webView?.clearMatches()
            matchCount = null
            return@LaunchedEffect
        }
        delay(FIND_DEBOUNCE_MS)
        if (query.trim() == trimmed) {
            webView?.findAllAsync(trimmed)
        }
    }

    DisposableEffect(webView) {
        val listener = object : WebView.FindListener {
            override fun onFindResultReceived(
                activeMatchOrdinal: Int,
                numberOfMatches: Int,
                isDoneCounting: Boolean,
            ) {
                if (numberOfMatches > 0 || isDoneCounting) {
                    activeOrdinal = activeMatchOrdinal
                    matchCount = numberOfMatches
                }
            }
        }
        webView?.setFindListener(listener)
        onDispose { webView?.setFindListener(null) }
    }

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
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = if (isTablet) Alignment.CenterEnd else Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .then(if (isTablet) Modifier.widthIn(max = 520.dp) else Modifier.fillMaxWidth())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Find in page",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = { step(true) },
                                    onGo = { step(true) },
                                ),
                            )
                        }
                    }
                }

                val countText = matchCount?.let { count ->
                    if (count == 0) "No matches" else "${activeOrdinal + 1}/$count"
                }
                if (countText != null) {
                    Text(
                        text = countText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                IconButton(onClick = { step(false) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Previous match")
                }
                IconButton(onClick = { step(true) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Next match")
                }
                IconButton(onClick = { close() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Close find bar")
                }
            }
        }
    }
}
