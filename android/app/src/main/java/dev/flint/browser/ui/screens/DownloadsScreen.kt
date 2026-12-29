package dev.flint.browser.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.ui.theme.TabletContentMaxWidth
import dev.flint.browser.web.DownloadCoordinator
import dev.flint.browser.web.DownloadItem
import dev.flint.browser.web.DownloadState
import dev.flint.browser.web.UrlUtils
import java.io.File

/**
 * Chromium/Brave-style Downloads screen: file-type icon badges, live
 * downloaded/total MB, speed & ETA, progress bars, and Open/Share/Pause/Retry/Remove.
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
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
                    start = 14.dp,
                    top = 12.dp,
                    end = 14.dp,
                    bottom = 16.dp + navBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
            Icons.Rounded.Download,
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "No downloads yet",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Downloaded files are saved to Downloads/Flint.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadCard(item: DownloadItem) {
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = iconForFileName(item.fileName),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = UrlUtils.displayHost(item.url),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (item.progress >= 0f && item.state == DownloadState.Downloading) {
                    Text(
                        text = "${(item.progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            if (item.state == DownloadState.Downloading || item.state == DownloadState.Paused) {
                Spacer(Modifier.height(10.dp))
                if (item.progress >= 0f) {
                    LinearProgressIndicator(
                        progress = { item.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                    )
                } else if (item.state == DownloadState.Downloading) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            val detailText = when (item.state) {
                DownloadState.Downloading -> DownloadCoordinator.formatProgressSubtitle(item)
                DownloadState.Paused -> {
                    val sz = if (item.totalBytes > 0) {
                        "${DownloadCoordinator.formatBytes(item.downloadedBytes)} / ${DownloadCoordinator.formatBytes(item.totalBytes)}"
                    } else DownloadCoordinator.formatBytes(item.downloadedBytes)
                    "Paused • $sz"
                }
                DownloadState.Completed -> {
                    val sz = if (item.totalBytes > 0) DownloadCoordinator.formatBytes(item.totalBytes)
                    else if (item.downloadedBytes > 0) DownloadCoordinator.formatBytes(item.downloadedBytes)
                    else null
                    if (sz != null) "$sz • Downloads/Flint" else "Completed • Downloads/Flint"
                }
                DownloadState.Cancelled -> "Cancelled"
                DownloadState.Failed -> "Failed"
            }

            Text(
                text = detailText,
                style = MaterialTheme.typography.labelMedium,
                color = item.state.stateColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            val active = item.state == DownloadState.Downloading ||
                item.state == DownloadState.Paused
            val canOpen = item.state == DownloadState.Completed &&
                (item.publicUri != null || item.localPath.isNotBlank())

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

private fun iconForFileName(name: String): ImageVector {
    return when (name.substringAfterLast('.', "").lowercase()) {
        "png", "jpg", "jpeg", "gif", "webp", "svg", "heic" -> Icons.Rounded.Image
        "mp4", "mkv", "webm", "mov", "avi" -> Icons.Rounded.VideoFile
        "mp3", "wav", "ogg", "flac", "m4a", "aac" -> Icons.Rounded.AudioFile
        "pdf", "doc", "docx", "txt", "md", "csv", "xls", "xlsx", "ppt" -> Icons.Rounded.Description
        "zip", "rar", "7z", "tar", "gz", "xz" -> Icons.Rounded.FolderZip
        "apk" -> Icons.Rounded.Android
        else -> Icons.AutoMirrored.Rounded.InsertDriveFile
    }
}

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

@Composable
private fun DownloadState.stateColor(): Color = when (this) {
    DownloadState.Downloading -> MaterialTheme.colorScheme.onSurface
    DownloadState.Paused -> MaterialTheme.colorScheme.onSurfaceVariant
    DownloadState.Completed -> MaterialTheme.colorScheme.onSurfaceVariant
    DownloadState.Cancelled -> MaterialTheme.colorScheme.onSurfaceVariant
    DownloadState.Failed -> MaterialTheme.colorScheme.error
}
