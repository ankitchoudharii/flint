package dev.flint.browser.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.UrlUtils
import org.json.JSONArray

private data class Recent(val title: String, val url: String)

/**
 * The blank-tab surface: a search box plus the user's most recent bookmarks and
 * history, all read locally from the Rust store. No feed, no cards, no noise.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTabPage(
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var recents by remember { mutableStateOf<List<Recent>>(emptyList()) }

    LaunchedEffect(Unit) {
        recents = loadRecents()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(
            text = "Flint",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.primary,
        )

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search or type URL") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { if (query.isNotBlank()) onNavigate(query) },
                onGo = { if (query.isNotBlank()) onNavigate(query) },
            ),
        )

        Button(onClick = { if (query.isNotBlank()) onNavigate(query) }) {
            Text("Go")
        }

        if (recents.isNotEmpty()) {
            Text(
                text = "Recent",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                recents.forEach { recent ->
                    TextButton(onClick = { onNavigate(recent.url) }) {
                        Text(
                            text = recent.title.ifBlank { UrlUtils.displayHost(recent.url) },
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Bookmarks + recent history, deduped by URL, newest first, capped. */
private fun loadRecents(): List<Recent> {
    val seen = mutableSetOf<String>()
    val out = mutableListOf<Recent>()

    fun absorb(json: String, titleKey: String) {
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url")
                if (url.isBlank() || !seen.add(url)) continue
                out += Recent(o.optString(titleKey), url)
            }
        }
    }

    absorb(runCatching { FlintCore.nativeGetBookmarks() }.getOrDefault("[]"), "title")
    absorb(runCatching { FlintCore.nativeSearchHistory("", 30) }.getOrDefault("[]"), "title")
    return out.take(18)
}