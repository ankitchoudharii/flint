package dev.flint.browser.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield

/**
 * The address bar. Shows the active tab's host, becomes editable on tap, and sends
 * whatever is typed to [onNavigate] (which runs it through URL-vs-search resolution
 * and the privacy engine). The shield on the left reflects how many requests the
 * adblocker has blocked on this page.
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

    // Mirror the active tab's URL into the field whenever we're not editing.
    LaunchedEffect(activeUrl, activeTabId, isBlank) {
        if (!focused) {
            text = if (isBlank) "" else activeUrl
        }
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
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focused = it.isFocused },
            singleLine = true,
            placeholder = { Text("Search or type URL", style = MaterialTheme.typography.bodyMedium) },
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(
                onGo = { onNavigate(text) },
                onSearch = { onNavigate(text) },
                onDone = { onNavigate(text) },
            ),
            shape = MaterialTheme.shapes.extraSmall,
        )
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