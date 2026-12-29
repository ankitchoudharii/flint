package dev.flint.browser.web

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import dev.flint.browser.jni.FlintCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class DownloadState {
    Downloading,
    Paused,
    Completed,
    Cancelled,
    Failed,
}

data class DownloadItem(
    val id: Long,
    val url: String,
    val fileName: String,
    val state: DownloadState = DownloadState.Downloading,
    val progress: Float = -1f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val startedAtMs: Long = System.currentTimeMillis(),
    val lastChangeMs: Long = System.currentTimeMillis(),
    val localPath: String = "",
    val publicUri: Uri? = null,
)

private val DownloadState.isTerminal: Boolean
    get() = this == DownloadState.Completed ||
        this == DownloadState.Cancelled ||
        this == DownloadState.Failed

/**
 * Session registry of engine downloads with live byte/speed tracking,
 * Android progress/completion notifications, and MediaStore Downloads/Flint export.
 */
object DownloadCoordinator {

    const val CHANNEL_ID = "flint_downloads"
    private const val POLL_INTERVAL_MS = 450L
    private const val STALL_TIMEOUT_MS = 90_000L
    private const val NOTIF_THROTTLE_MS = 650L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var appContext: Context? = null
    private val lock = Any()
    private val downloads = mutableListOf<DownloadItem>()
    private val lastNotifMs = HashMap<Long, Long>()
    private var localSyntheticId = -1000L

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private var pollJob: Job? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        ensureChannel(ctx)
    }

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "File download progress and completion notifications"
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun start(url: String, fileName: String, cookie: String? = null): Long {
        if (url.startsWith("data:", ignoreCase = true)) {
            return startDataUriDownload(url, fileName)
        }
        val id = runCatching {
            if (!cookie.isNullOrBlank()) {
                FlintCore.nativeDownloadStartWithCookie(url, fileName, cookie)
            } else {
                FlintCore.nativeDownloadStart(url, fileName)
            }
        }.getOrDefault(-1L)
        if (id < 0L) return id
        val item = DownloadItem(id = id, url = url, fileName = fileName)
        synchronized(lock) {
            downloads.add(0, item)
            _items.value = downloads.toList()
        }
        appContext?.let { DownloadForegroundService.start(it, fileName) }
        postNotification(item, force = true)
        beginPolling()
        return id
    }

    private fun startDataUriDownload(dataUrl: String, suggestedName: String): Long {
        val ctx = appContext ?: return -1L
        val id = synchronized(lock) {
            val next = localSyntheticId--
            downloads.add(0, DownloadItem(id = next, url = dataUrl.take(120), fileName = suggestedName))
            _items.value = downloads.toList()
            next
        }
        scope.launch {
            var size = 0L
            val exported = withContext(Dispatchers.IO) {
                runCatching {
                    val comma = dataUrl.indexOf(',')
                    if (comma < 0) return@runCatching null
                    val meta = dataUrl.substring(5, comma)
                    val payload = dataUrl.substring(comma + 1)
                    val mime = meta.substringBefore(';').ifBlank { "application/octet-stream" }
                    val bytes = if (meta.contains(";base64", ignoreCase = true)) {
                        Base64.decode(payload, Base64.DEFAULT)
                    } else {
                        Uri.decode(payload).toByteArray()
                    }
                    size = bytes.size.toLong()
                    exportBytesToDownloads(ctx, suggestedName, mime, bytes)
                }.getOrNull()
            }
            update(id) { item ->
                val updated = if (exported != null) {
                    item.copy(
                        state = DownloadState.Completed,
                        progress = 1f,
                        downloadedBytes = size,
                        totalBytes = size,
                        publicUri = exported,
                    )
                } else {
                    item.copy(state = DownloadState.Failed)
                }
                postNotification(updated, force = true)
                updated
            }
        }
        return id
    }

    fun pause(id: Long) {
        if (id < 0L) return
        runCatching { FlintCore.nativeDownloadPause(id) }
        update(id) { item ->
            if (item.state == DownloadState.Downloading) {
                val paused = item.copy(state = DownloadState.Paused, speedBytesPerSec = 0L)
                postNotification(paused, force = true)
                paused
            } else null
        }
    }

    fun resume(id: Long) {
        if (id < 0L) return
        runCatching { FlintCore.nativeDownloadResume(id) }
        update(id) { item ->
            if (item.state == DownloadState.Paused) {
                item.copy(state = DownloadState.Downloading, lastChangeMs = System.currentTimeMillis())
            } else null
        }
        beginPolling()
    }

    fun cancel(id: Long) {
        if (id >= 0L) runCatching { FlintCore.nativeDownloadCancel(id) }
        update(id) { item ->
            if (item.state.isTerminal) null
            else {
                cancelNotification(id)
                item.copy(state = DownloadState.Cancelled, speedBytesPerSec = 0L)
            }
        }
    }

    fun retry(id: Long) {
        val existing = synchronized(lock) { downloads.firstOrNull { it.id == id } } ?: return
        remove(id)
        start(existing.url, existing.fileName)
    }

    fun remove(id: Long) {
        cancelNotification(id)
        synchronized(lock) {
            downloads.removeAll { it.id == id }
            _items.value = downloads.toList()
        }
    }

    fun clearCompleted() {
        val toClear = synchronized(lock) {
            val ids = downloads.filter { it.state.isTerminal }.map { it.id }
            downloads.removeAll { it.state.isTerminal }
            _items.value = downloads.toList()
            ids
        }
        toClear.forEach { cancelNotification(it) }
    }

    fun progressOf(id: Long): Double =
        runCatching { FlintCore.nativeDownloadProgress(id) }.getOrDefault(-1.0)

    private fun downloadedPath(id: Long): String =
        runCatching { FlintCore.nativeDownloadPath(id) }.getOrDefault("")

    fun fileNameFromUrl(url: String): String {
        val raw = url.substringBefore('?').substringBefore('#').substringAfterLast('/').trim()
        val decoded = runCatching { Uri.decode(raw) }.getOrDefault(raw)
        return decoded.ifEmpty { "download" }
    }

    // ---- polling ------------------------------------------------------------

    fun beginPolling() {
        synchronized(lock) {
            if (pollJob?.isActive == true) return
            pollJob = scope.launch {
                while (isActive) {
                    val anyActive = refreshProgress()
                    if (!anyActive) break
                    delay(POLL_INTERVAL_MS)
                }
                synchronized(lock) { pollJob = null }
                appContext?.let { DownloadForegroundService.stop(it) }
            }
        }
    }

    fun stopPolling() {
        val hasRunning = synchronized(lock) { downloads.any { it.state == DownloadState.Downloading } }
        if (!hasRunning) {
            synchronized(lock) {
                pollJob?.cancel()
                pollJob = null
            }
        }
    }

    // ---- internals ----------------------------------------------------------

    private fun refreshProgress(): Boolean {
        val now = System.currentTimeMillis()
        val newlyCompleted = mutableListOf<DownloadItem>()
        val notifUpdates = mutableListOf<Pair<DownloadItem, Boolean>>()
        var anyActive = false

        synchronized(lock) {
            var changed = false
            for (i in downloads.indices) {
                val item = downloads[i]
                if (item.state.isTerminal) continue
                if (item.state == DownloadState.Downloading) anyActive = true
                if (item.id < 0L) continue

                val engineState = runCatching { FlintCore.nativeDownloadState(item.id) }.getOrDefault(-1)
                val p = progressOf(item.id)
                val doneBytes = runCatching { FlintCore.nativeDownloadBytes(item.id) }.getOrDefault(item.downloadedBytes)
                val totalBytes = runCatching { FlintCore.nativeDownloadTotalBytes(item.id) }.getOrDefault(item.totalBytes)

                val elapsedMs = (now - item.lastChangeMs).coerceAtLeast(1L)
                val deltaBytes = (doneBytes - item.downloadedBytes).coerceAtLeast(0L)
                val instantSpeed = if (deltaBytes > 0) (deltaBytes * 1000L) / elapsedMs else item.speedBytesPerSec
                val smoothSpeed = if (item.speedBytesPerSec == 0L) instantSpeed
                else ((item.speedBytesPerSec * 3L) + instantSpeed) / 4L

                val next = when (engineState) {
                    2 -> item.copy(
                        state = DownloadState.Completed,
                        progress = 1f,
                        downloadedBytes = if (totalBytes > 0) totalBytes else doneBytes,
                        totalBytes = if (totalBytes > 0) totalBytes else doneBytes,
                        speedBytesPerSec = 0L,
                        localPath = downloadedPath(item.id),
                    )
                    3 -> item.copy(state = DownloadState.Cancelled, speedBytesPerSec = 0L)
                    4 -> item.copy(state = DownloadState.Failed, speedBytesPerSec = 0L)
                    1 -> if (item.state == DownloadState.Downloading) item.copy(state = DownloadState.Paused, speedBytesPerSec = 0L) else null
                    else -> when {
                        p >= 1.0 -> item.copy(
                            state = DownloadState.Completed,
                            progress = 1f,
                            downloadedBytes = if (totalBytes > 0) totalBytes else doneBytes,
                            totalBytes = if (totalBytes > 0) totalBytes else doneBytes,
                            speedBytesPerSec = 0L,
                            localPath = downloadedPath(item.id),
                        )
                        item.state == DownloadState.Paused -> null
                        doneBytes != item.downloadedBytes || (p >= 0.0 && p.toFloat() != item.progress) ->
                            item.copy(
                                progress = if (p >= 0.0) p.toFloat() else -1f,
                                downloadedBytes = doneBytes,
                                totalBytes = totalBytes,
                                speedBytesPerSec = smoothSpeed,
                                lastChangeMs = now,
                            )
                        now - item.lastChangeMs > STALL_TIMEOUT_MS ->
                            item.copy(state = DownloadState.Failed, speedBytesPerSec = 0L)
                        else -> null
                    }
                }
                if (next != null) {
                    downloads[i] = next
                    changed = true
                    if (next.state == DownloadState.Completed && next.localPath.isNotBlank()) {
                        newlyCompleted += next
                    } else {
                        notifUpdates += next to next.state.isTerminal
                    }
                }
            }
            if (changed) _items.value = downloads.toList()
        }
        for ((item, force) in notifUpdates) {
            postNotification(item, force = force)
        }
        for (completed in newlyCompleted) {
            exportCompletedFile(completed)
        }
        return anyActive
    }

    private fun exportCompletedFile(item: DownloadItem) {
        val ctx = appContext ?: return
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(item.localPath)
                    if (!file.exists()) return@runCatching null
                    val ext = item.fileName.substringAfterLast('.', "").lowercase()
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        ?: "application/octet-stream"
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, item.fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Flint")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = ctx.contentResolver
                    val destUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return@runCatching null
                    resolver.openOutputStream(destUri)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(destUri, values, null, null)
                    destUri
                }.getOrNull()
            }
            val finalItem = if (uri != null) {
                updateAndGet(item.id) { it.copy(publicUri = uri) } ?: item.copy(publicUri = uri)
            } else {
                item
            }
            postNotification(finalItem, force = true)
        }
    }

    private fun exportBytesToDownloads(
        ctx: Context,
        fileName: String,
        mime: String,
        bytes: ByteArray,
    ): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Flint")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val destUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(destUri)?.use { it.write(bytes) }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(destUri, values, null, null)
        return destUri
    }

    private fun postNotification(item: DownloadItem, force: Boolean) {
        val ctx = appContext ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - (lastNotifMs[item.id] ?: 0L) < NOTIF_THROTTLE_MS) return
        lastNotifMs[item.id] = now

        val notifId = (item.id.hashCode() and 0x7FFFFFFF) + 1000
        val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(item.fileName)
            .setOnlyAlertOnce(true)

        when (item.state) {
            DownloadState.Downloading -> {
                builder.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setOngoing(true)
                    .setContentText(formatProgressSubtitle(item))
                if (item.progress >= 0f) {
                    builder.setProgress(100, (item.progress * 100).toInt().coerceIn(0, 100), false)
                } else {
                    builder.setProgress(0, 0, true)
                }
            }
            DownloadState.Paused -> {
                builder.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setOngoing(false)
                    .setContentText("Paused • ${formatBytes(item.downloadedBytes)}")
            }
            DownloadState.Completed -> {
                val sizeLabel = if (item.totalBytes > 0) formatBytes(item.totalBytes)
                else if (item.downloadedBytes > 0) formatBytes(item.downloadedBytes)
                else "Saved to Downloads/Flint"
                builder.setOngoing(false)
                    .setAutoCancel(true)
                    .setProgress(0, 0, false)
                    .setContentText("Download complete • $sizeLabel")
                openPendingIntent(ctx, item)?.let { builder.setContentIntent(it) }
            }
            DownloadState.Failed -> {
                builder.setOngoing(false)
                    .setAutoCancel(true)
                    .setProgress(0, 0, false)
                    .setContentText("Download failed")
            }
            DownloadState.Cancelled -> {
                cancelNotification(item.id)
                return
            }
        }

        runCatching { NotificationManagerCompat.from(ctx).notify(notifId, builder.build()) }
    }

    private fun cancelNotification(id: Long) {
        val ctx = appContext ?: return
        val notifId = (id.hashCode() and 0x7FFFFFFF) + 1000
        runCatching { NotificationManagerCompat.from(ctx).cancel(notifId) }
    }

    private fun openPendingIntent(ctx: Context, item: DownloadItem): PendingIntent? {
        val uri = item.publicUri ?: run {
            if (item.localPath.isBlank()) return null
            val file = File(item.localPath)
            if (!file.exists()) return null
            runCatching {
                FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            }.getOrNull() ?: return null
        }
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull() ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            ctx,
            item.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun update(id: Long, transform: (DownloadItem) -> DownloadItem?) {
        updateAndGet(id, transform)
    }

    private fun updateAndGet(id: Long, transform: (DownloadItem) -> DownloadItem?): DownloadItem? {
        synchronized(lock) {
            val idx = downloads.indexOfFirst { it.id == id }
            if (idx < 0) return null
            val next = transform(downloads[idx]) ?: return null
            downloads[idx] = next
            _items.value = downloads.toList()
            return next
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatSpeed(bytesPerSec: Long): String =
        if (bytesPerSec <= 0L) "" else "${formatBytes(bytesPerSec)}/s"

    fun formatProgressSubtitle(item: DownloadItem): String {
        val parts = mutableListOf<String>()
        if (item.totalBytes > 0L) {
            parts += "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}"
        } else if (item.downloadedBytes > 0L) {
            parts += formatBytes(item.downloadedBytes)
        }
        if (item.speedBytesPerSec > 0L) {
            parts += formatSpeed(item.speedBytesPerSec)
            if (item.totalBytes > item.downloadedBytes) {
                val secs = (item.totalBytes - item.downloadedBytes) / item.speedBytesPerSec
                parts += when {
                    secs < 60 -> "${secs}s left"
                    secs < 3600 -> "${secs / 60}m left"
                    else -> "${secs / 3600}h left"
                }
            }
        }
        return if (parts.isEmpty()) "Starting…" else parts.joinToString(" • ")
    }
}
