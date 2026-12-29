package dev.flint.browser.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.flint.browser.ui.TabSummary
import dev.flint.browser.ui.theme.TabletGridMaxWidth
import dev.flint.browser.ui.theme.rememberIsTablet
import dev.flint.browser.web.UrlUtils

/**
 * Full-screen tab switcher. Each tab is a Chrome/Brave-style card with a tinted
 * header bar (letter avatar, title, close button) and a body showing host,
 * URL snippet, and status chip. Sleeping tabs are shown the same as warm ones —
 * selecting one simply recreates its WebView.
 */
@Composable
fun TabGrid(
    tabs: List<TabSummary>,
    activeTabId: Long,
    onSelect: (Long) -> Unit,
    onClose: (Long) -> Unit,
    onNewTab: (Boolean) -> Unit,
    onCloseAll: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val isTablet = rememberIsTablet()
    val activeIsPrivate = tabs.firstOrNull { it.id == activeTabId }?.isPrivate ?: false
    var showPrivate by remember(activeIsPrivate) { mutableStateOf(activeIsPrivate) }
    var confirmCloseAll by remember { mutableStateOf(false) }

    val visibleTabs = remember(tabs, showPrivate) {
        tabs.filter { it.isPrivate == showPrivate }
    }
    val normalCount = remember(tabs) { tabs.count { !it.isPrivate } }
    val privateCount = remember(tabs) { tabs.count { it.isPrivate } }

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = TabletGridMaxWidth)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !showPrivate,
                    onClick = { showPrivate = false },
                    label = { Text("Tabs ($normalCount)") },
                )
                FilterChip(
                    selected = showPrivate,
                    onClick = { showPrivate = true },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.VisibilityOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text("Private ($privateCount)") },
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TextButton(
                    onClick = { confirmCloseAll = true },
                    enabled = visibleTabs.isNotEmpty(),
                ) {
                    Text("Close all")
                }
                Button(
                    onClick = { onNewTab(showPrivate) },
                    colors = if (showPrivate) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (showPrivate) "Private" else "New tab")
                }
            }
        }

        if (confirmCloseAll) {
            AlertDialog(
                onDismissRequest = { confirmCloseAll = false },
                title = { Text(if (showPrivate) "Close all private tabs?" else "Close all tabs?") },
                text = {
                    Text(
                        if (showPrivate) "All private tabs and their temporary site data will be cleared."
                        else "All open tabs will be closed and a new blank tab opened.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmCloseAll = false
                            onCloseAll(showPrivate)
                        },
                    ) { Text("Close all") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmCloseAll = false }) { Text("Cancel") }
                },
            )
        }

        if (visibleTabs.isEmpty()) {
            Box(
                modifier = Modifier
                    .widthIn(max = TabletGridMaxWidth)
                    .fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = if (showPrivate) Icons.Filled.VisibilityOff else Icons.Filled.Add,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = if (showPrivate) "No private tabs open" else "No tabs open",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { onNewTab(showPrivate) }) {
                        Text(if (showPrivate) "Open private tab" else "New tab")
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = if (isTablet) 200.dp else 160.dp),
                contentPadding = PaddingValues(if (isTablet) 16.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(if (isTablet) 16.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (isTablet) 16.dp else 12.dp),
                modifier = Modifier
                    .widthIn(max = TabletGridMaxWidth)
                    .fillMaxSize(),
            ) {
                items(visibleTabs, key = { it.id }) { tab ->
                    TabCard(
                        tab = tab,
                        isActive = tab.id == activeTabId,
                        isTablet = isTablet,
                        onSelect = { onSelect(tab.id) },
                        onClose = { onClose(tab.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TabCard(
    tab: TabSummary,
    isActive: Boolean,
    isTablet: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    val host = remember(tab.url, tab.isBlank) {
        if (tab.isBlank) "New tab" else UrlUtils.displayHost(tab.url).removePrefix("www.")
    }
    val title = remember(tab.title, host) { tab.title.ifBlank { host } }
    val avatarLetter = remember(host, tab.isBlank) {
        if (tab.isBlank) 'F' else host.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: '#'
    }
    val avatarColor = remember(host, tab.isBlank) {
        if (tab.isBlank) Color(0xFF4A6FA5) else tabAvatarColorFor(host)
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        border = if (isActive) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isTablet) 168.dp else 152.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onSelect),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Card top header bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isActive) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            ) {
                if (tab.favicon != null) {
                    Image(
                        bitmap = tab.favicon.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .size(22.dp)
                            .clip(RoundedCornerShape(6.dp)),
                    )
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(22.dp)
                            .background(avatarColor, CircleShape),
                    ) {
                        Text(
                            text = avatarLetter.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isActive) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Close tab",
                        tint = if (isActive) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Card body
            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Column {
                    Text(
                        text = host,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (tab.isBlank) "about:blank" else tab.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Surface(
                    color = if (tab.isLoading) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    shape = RoundedCornerShape(percent = 50),
                ) {
                    Text(
                        text = when {
                            tab.isLoading -> "Loading…"
                            tab.isPrivate -> "Private"
                            else -> "Tab"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (tab.isLoading) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

private val TabAvatarPalette = listOf(
    Color(0xFFB45309),
    Color(0xFF4A6FA5),
    Color(0xFF5B8C5A),
    Color(0xFF8E6BAF),
    Color(0xFFC2607F),
    Color(0xFF3E7C7B),
    Color(0xFF6D5B4B),
    Color(0xFF546E7A),
)

private fun tabAvatarColorFor(host: String): Color {
    val h = host.hashCode()
    return TabAvatarPalette[((h % TabAvatarPalette.size) + TabAvatarPalette.size) % TabAvatarPalette.size]
}