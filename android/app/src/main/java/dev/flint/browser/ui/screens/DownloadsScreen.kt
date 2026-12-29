package dev.flint.browser.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.ui.theme.TabletContentMaxWidth
import dev.flint.browser.web.DownloadCoordinator
import dev.flint.browser.web.DownloadItem
import dev.flint.browser.web.DownloadState
import dev.flint.browser.web.UrlUtils
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File

/**
 * Downloads for this app session: one card per download with live progress,
 * pause/resume/cancel, and a share placeholder for finished files. Engine
 * polling starts when the screen enters composition and stops when it leaves.
 */
@Composable
fun DownloadsScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val items by DownloadCoordinator.items.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        DownloadCoordinator.beginPolling()
        onDispose { DownloadCoordinator.stopPolling() }
    }

    BackHandler { onBack() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // ---- top bar ----------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = "Downloads",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            if (items.any { it.state != DownloadState.Downloading && it.state != DownloadState.Paused }) {
                TextButton(onClick = { DownloadCoordinator.clearCompleted() }) {
                    Text("Clear done")
                }
            }
        }

        // ---- list or empty state ----------------------------------------------
        if (items.isEmpty()) {
            EmptyState(modifier = Modifier.weight(1f).fillMaxWidth())
        } else {
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = TabletContentMaxWidth)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    top = 12.dp,
                    end = 12.dp,
                    bottom = 12.dp + navBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items, key = { it.id }) { item ->
                    DownloadCard(item)
                }
            }
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Filled.Download,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "No downloads",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Files you download will show up here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadCard(item: DownloadItem) {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                text = item.fileName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = UrlUtils.displayHost(item.url),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(10.dp))

            // Determinate once the engine knows a size; indeterminate only
            // while actually fetching; nothing once the item is parked or done.
            when {
                item.progress >= 0f -> LinearProgressIndicator(
                    progress = { item.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                item.state == DownloadState.Downloading -> LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.state.label(),
                    style = MaterialTheme.typography.labelMedium,
                    color = item.state.stateColor(),
                    modifier = Modifier.weight(1f),
                )
                if (item.progress >= 0f) {
                    Text(
                        text = "${(item.progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val active = item.state == DownloadState.Downloading ||
                item.state == DownloadState.Paused
            val canOpen = item.state == DownloadState.Completed &&
                (item.publicUri != null || item.localPath.isNotBlank())
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (canOpen) {
                    TextButton(onClick = { openOrShare(context, item.publicUri, item.localPath, share = false) }) {
                        Text("Open")
                    }
                    TextButton(onClick = { openOrShare(context, item.publicUri, item.localPath, share = true) }) {
                        Text("Share")
                    }
                }
                if (item.state == DownloadState.Failed || item.state == DownloadState.Cancelled) {
                    TextButton(onClick = { DownloadCoordinator.retry(item.id) }) {
                        Text("Retry")
                    }
                }
                if (active) {
                    TextButton(
                        onClick = {
                            if (item.state == DownloadState.Downloading) {
                                DownloadCoordinator.pause(item.id)
                            } else {
                                DownloadCoordinator.resume(item.id)
                            }
                        },
                    ) {
                        Text(if (item.state == DownloadState.Downloading) "Pause" else "Resume")
                    }
                    TextButton(onClick = { DownloadCoordinator.cancel(item.id) }) {
                        Text("Cancel")
                    }
                } else {
                    TextButton(onClick = { DownloadCoordinator.remove(item.id) }) {
                        Text("Remove")
                    }
                }
            }
        }
    }
}

/**
 * Hand a finished file to another app through the FileProvider the manifest
 * already declares. `localPath` points into the engine's download dir, which the
 * provider's `files-path` root covers, so the file is served as a content:// URI
 * with a read grant — no raw file:// exposure, no broad storage permission.
 */
private fun openOrShare(context: Context, publicUri: Uri?, path: String, share: Boolean) {
    val uri = publicUri ?: run {
        if (path.isBlank()) return
        val file = File(path)
        if (!file.exists()) return
        runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return
    }
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "*/*"
    val intent = if (share) {
        Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    runCatching {
        context.startActivity(
            Intent.createChooser(intent, if (share) "Share file" else "Open file"),
        )
    }
}

private fun DownloadState.label(): String = when (this) {
    DownloadState.Downloading -> "Downloading"
    DownloadState.Paused -> "Paused"
    DownloadState.Completed -> "Completed"
    DownloadState.Cancelled -> "Cancelled"
    DownloadState.Failed -> "Failed"
}

@Composable
private fun DownloadState.stateColor(): Color = when (this) {
    DownloadState.Downloading -> MaterialTheme.colorScheme.primary
    DownloadState.Paused -> MaterialTheme.colorScheme.onSurfaceVariant
    DownloadState.Completed -> MaterialTheme.colorScheme.primary
    DownloadState.Cancelled -> MaterialTheme.colorScheme.onSurfaceVariant
    DownloadState.Failed -> MaterialTheme.colorScheme.error
}