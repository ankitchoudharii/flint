package dev.flint.browser.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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

private enum class DownloadFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    MEDIA("Media"),
    DOCS("Docs"),
    APPS("Apps & Zip"),
}

/**
 * Modern browser Downloads manager:
 * - On phones: clean full-screen sheet.
 * - On tablets ([isPopup] = true): rendered inside a floating pop-up dialog card
 *   rather than taking over the entire screen.
 * Includes category filter chips, live search, tinted file-type badges,
 * live progress/speed/ETA, and compact Open/Share/Pause/Retry/Remove actions.
 */
@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    isPopup: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val items by DownloadCoordinator.items.collectAsStateWithLifecycle()
    var selectedFilter by remember { mutableStateOf(DownloadFilter.ALL) }
    var searchVisible by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        DownloadCoordinator.beginPolling()
        onDispose { DownloadCoordinator.stopPolling() }
    }

    BackHandler { onBack() }

    val filteredItems = remember(items, selectedFilter, query) {
        val q = query.trim().lowercase()
        items.filter { item ->
            val matchesFilter = when (selectedFilter) {
                DownloadFilter.ALL -> true
                DownloadFilter.ACTIVE ->
                    item.state == DownloadState.Downloading || item.state == DownloadState.Paused
                DownloadFilter.MEDIA -> fileCategory(item.fileName) == FileCategory.MEDIA
                DownloadFilter.DOCS -> fileCategory(item.fileName) == FileCategory.DOCS
                DownloadFilter.APPS -> fileCategory(item.fileName) == FileCategory.APPS
            }
            val matchesQuery = q.isEmpty() ||
                item.fileName.lowercase().contains(q) ||
                item.url.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    val activeCount = remember(items) {
        items.count { it.state == DownloadState.Downloading || it.state == DownloadState.Paused }
    }
    val hasFinished = remember(items) {
        items.any { it.state != DownloadState.Downloading && it.state != DownloadState.Paused }
    }

    Column(
        modifier = modifier
            .then(if (isPopup) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
            .background(MaterialTheme.colorScheme.background),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // ---- Header ----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (!isPopup) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier)
                .background(MaterialTheme.colorScheme.surface)
                .padding(
                    start = if (isPopup) 18.dp else 4.dp,
                    end = 8.dp,
                    top = if (isPopup) 12.dp else 6.dp,
                    bottom = if (isPopup) 10.dp else 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!isPopup) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.size(34.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
            }

            Column(modifier = Modifier.weight(1f).padding(start = if (isPopup) 0.dp else 6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Downloads",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (activeCount > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            shape = CircleShape,
                        ) {
                            Text(
                                text = "$activeCount active",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            if (items.isNotEmpty()) {
                IconButton(
                    onClick = {
                        searchVisible = !searchVisible
                        if (!searchVisible) query = ""
                    },
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        if (searchVisible) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = if (searchVisible) "Close search" else "Search downloads",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (hasFinished) {
                TextButton(onClick = { DownloadCoordinator.clearCompleted() }) {
                    Text("Clear done")
                }
            }

            if (isPopup) {
                IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close downloads")
                }
            }
        }

        // ---- Collapsible Search Bar ----
        AnimatedVisibility(visible = searchVisible && items.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .widthIn(max = TabletContentMaxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                "Search files or sites…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Clear",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { query = "" },
                        )
                    }
                }
            }
        }

        // ---- Category Filter Chips ----
        if (items.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .widthIn(max = TabletContentMaxWidth)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(DownloadFilter.entries) { filter ->
                    val selected = filter == selectedFilter
                    FilterChip(
                        selected = selected,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter.label) },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    )
                }
            }
        }

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            thickness = 0.5.dp,
        )

        // ---- Content ----
        if (items.isEmpty()) {
            EmptyState(
                title = "No downloads yet",
                subtitle = "Files you download are saved to Downloads/Flint.",
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else if (filteredItems.isEmpty()) {
            EmptyState(
                title = "No matching downloads",
                subtitle = "Try a different filter or search term.",
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            val navBottom = if (isPopup) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = TabletContentMaxWidth)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    top = 12.dp,
                    end = 16.dp,
                    bottom = 16.dp + navBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(filteredItems, key = { it.id }) { item ->
                    DownloadCard(item)
                }
            }
        }
    }
}

@Composable
private fun EmptyState(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(30.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DownloadCard(item: DownloadItem) {
    val context = LocalContext.current
    val style = badgeStyleForFileName(item.fileName)
    val active = item.state == DownloadState.Downloading || item.state == DownloadState.Paused
    val canOpen = item.state == DownloadState.Completed &&
        (item.publicUri != null || item.localPath.isNotBlank())

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (canOpen) Modifier.clickable { openOrShare(context, item.publicUri, item.localPath, share = false) }
                else Modifier,
            )
            .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Surface(
                    color = style.containerColor,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(42.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = style.icon,
                            contentDescription = null,
                            tint = style.iconTint,
                            modifier = Modifier.size(21.dp),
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
                            val host = UrlUtils.displayHost(item.url)
                            listOfNotNull(sz, host.takeIf { it.isNotBlank() }).joinToString(" • ")
                        }
                        DownloadState.Cancelled -> "Cancelled • ${UrlUtils.displayHost(item.url)}"
                        DownloadState.Failed -> "Failed • ${UrlUtils.displayHost(item.url)}"
                    }
                    Text(
                        text = detailText,
                        style = MaterialTheme.typography.bodySmall,
                        color = item.state.stateColor(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (item.progress >= 0f && item.state == DownloadState.Downloading) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = "${(item.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (active) {
                Spacer(Modifier.height(10.dp))
                if (item.progress >= 0f) {
                    LinearProgressIndicator(
                        progress = { item.progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                    )
                } else if (item.state == DownloadState.Downloading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canOpen) {
                    ActionPill(
                        label = "Open",
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        onClick = { openOrShare(context, item.publicUri, item.localPath, share = false) },
                    )
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        onClick = { openOrShare(context, item.publicUri, item.localPath, share = true) },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Share,
                            contentDescription = "Share",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (item.state == DownloadState.Failed || item.state == DownloadState.Cancelled) {
                    ActionPill(
                        label = "Retry",
                        icon = Icons.Rounded.Refresh,
                        onClick = { DownloadCoordinator.retry(item.id) },
                    )
                    Spacer(Modifier.width(6.dp))
                }
                if (active) {
                    ActionPill(
                        label = if (item.state == DownloadState.Downloading) "Pause" else "Resume",
                        icon = if (item.state == DownloadState.Downloading) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        onClick = {
                            if (item.state == DownloadState.Downloading) {
                                DownloadCoordinator.pause(item.id)
                            } else {
                                DownloadCoordinator.resume(item.id)
                            }
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        onClick = { DownloadCoordinator.cancel(item.id) },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Cancel",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                } else {
                    IconButton(
                        onClick = { DownloadCoordinator.remove(item.id) },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "Remove",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private enum class FileCategory { MEDIA, DOCS, APPS, OTHER }

private fun fileCategory(name: String): FileCategory = when (name.substringAfterLast('.', "").lowercase()) {
    "png", "jpg", "jpeg", "gif", "webp", "svg", "heic",
    "mp4", "mkv", "webm", "mov", "avi",
    "mp3", "wav", "ogg", "flac", "m4a", "aac" -> FileCategory.MEDIA
    "pdf", "doc", "docx", "txt", "md", "csv", "xls", "xlsx", "ppt", "epub" -> FileCategory.DOCS
    "apk", "zip", "rar", "7z", "tar", "gz", "xz" -> FileCategory.APPS
    else -> FileCategory.OTHER
}

private data class FileBadgeStyle(
    val icon: ImageVector,
    val containerColor: Color,
    val iconTint: Color,
)

@Composable
private fun badgeStyleForFileName(name: String): FileBadgeStyle {
    return when (name.substringAfterLast('.', "").lowercase()) {
        "png", "jpg", "jpeg", "gif", "webp", "svg", "heic" -> FileBadgeStyle(
            Icons.Rounded.Image,
            Color(0xFF5E5CE6).copy(alpha = 0.14f),
            Color(0xFF5E5CE6),
        )
        "mp4", "mkv", "webm", "mov", "avi" -> FileBadgeStyle(
            Icons.Rounded.VideoFile,
            Color(0xFFAF52DE).copy(alpha = 0.14f),
            Color(0xFFAF52DE),
        )
        "mp3", "wav", "ogg", "flac", "m4a", "aac" -> FileBadgeStyle(
            Icons.Rounded.AudioFile,
            Color(0xFFFF2D55).copy(alpha = 0.14f),
            Color(0xFFFF2D55),
        )
        "pdf", "doc", "docx", "txt", "md", "csv", "xls", "xlsx", "ppt", "epub" -> FileBadgeStyle(
            Icons.Rounded.Description,
            Color(0xFF0A84FF).copy(alpha = 0.14f),
            Color(0xFF0A84FF),
        )
        "zip", "rar", "7z", "tar", "gz", "xz" -> FileBadgeStyle(
            Icons.Rounded.FolderZip,
            Color(0xFFFF9F0A).copy(alpha = 0.14f),
            Color(0xFFD97706),
        )
        "apk" -> FileBadgeStyle(
            Icons.Rounded.Android,
            Color(0xFF30D158).copy(alpha = 0.14f),
            Color(0xFF16A34A),
        )
        else -> FileBadgeStyle(
            Icons.AutoMirrored.Rounded.InsertDriveFile,
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurface,
        )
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
