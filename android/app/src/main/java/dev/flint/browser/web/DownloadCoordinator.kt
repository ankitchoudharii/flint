package dev.flint.browser.web

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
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

/** What the shell should show for a download. */
enum class DownloadState {
    Downloading,
    Paused,
    Completed,
    Cancelled,
    Failed,
}

/**
 * One tracked download. Immutable — the coordinator swaps whole items in and
 * out of the list, so the UI can key and diff on it safely.
 */
data class DownloadItem(
    val id: Long,
    val url: String,
    val fileName: String,
    val state: DownloadState = DownloadState.Downloading,
    /** 0.0..1.0, or negative while the engine has no total size for the task. */
    val progress: Float = -1f,
    /** Wall-clock ms of the last observed progress change; drives stall detection. */
    val lastChangeMs: Long = System.currentTimeMillis(),
    /** Absolute path of the finished file (engine storage), set once Completed. */
    val localPath: String = "",
    /** Public MediaStore content:// URI in Downloads/, set once exported. */
    val publicUri: Uri? = null,
)

private val DownloadState.isTerminal: Boolean
    get() = this == DownloadState.Completed ||
        this == DownloadState.Cancelled ||
        this == DownloadState.Failed

/**
 * Session registry of engine downloads. Automatically polls while any download
 * is active (even when DownloadsScreen is closed) and exports completed files
 * to Android's public Downloads/ folder via MediaStore.
 */
object DownloadCoordinator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var appContext: Context? = null
    private val lock = Any()
    private val downloads = mutableListOf<DownloadItem>()
    private var localSyntheticId = -1000L

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private var pollJob: Job? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Ask the engine to download [url], saved as [fileName], forwarding WebView
     * [cookie] when available. Also handles `data:` URIs directly.
     */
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
        synchronized(lock) {
            downloads.add(0, DownloadItem(id = id, url = url, fileName = fileName))
            _items.value = downloads.toList()
        }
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
                    exportBytesToDownloads(ctx, suggestedName, mime, bytes)
                }.getOrNull()
            }
            update(id) { item ->
                if (exported != null) {
                    item.copy(state = DownloadState.Completed, progress = 1f, publicUri = exported)
                } else {
                    item.copy(state = DownloadState.Failed)
                }
            }
        }
        return id
    }

    fun pause(id: Long) {
        if (id < 0L) return
        runCatching { FlintCore.nativeDownloadPause(id) }
        update(id) { item ->
            if (item.state == DownloadState.Downloading) item.copy(state = DownloadState.Paused) else null
        }
    }

    fun resume(id: Long) {
        if (id < 0L) return
        runCatching { FlintCore.nativeDownloadResume(id) }
        update(id) { item ->
            if (item.state == DownloadState.Paused) {
                item.copy(state = DownloadState.Downloading, lastChangeMs = System.currentTimeMillis())
            } else {
                null
            }
        }
        beginPolling()
    }

    fun cancel(id: Long) {
        if (id >= 0L) runCatching { FlintCore.nativeDownloadCancel(id) }
        update(id) { item ->
            if (item.state.isTerminal) null else item.copy(state = DownloadState.Cancelled)
        }
    }

    fun retry(id: Long) {
        val existing = synchronized(lock) { downloads.firstOrNull { it.id == id } } ?: return
        remove(id)
        start(existing.url, existing.fileName)
    }

    fun remove(id: Long) {
        synchronized(lock) {
            downloads.removeAll { it.id == id }
            _items.value = downloads.toList()
        }
    }

    fun clearCompleted() {
        synchronized(lock) {
            downloads.removeAll { it.state.isTerminal }
            _items.value = downloads.toList()
        }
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
            }
        }
    }

    fun stopPolling() {
        // Keep polling while downloads are actively running so completion & MediaStore export succeed.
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
                val next = when (engineState) {
                    2 -> item.copy(
                        state = DownloadState.Completed,
                        progress = 1f,
                        localPath = downloadedPath(item.id),
                    )
                    3 -> item.copy(state = DownloadState.Cancelled)
                    4 -> item.copy(state = DownloadState.Failed)
                    1 -> if (item.state == DownloadState.Downloading) item.copy(state = DownloadState.Paused) else null
                    else -> when {
                        p >= 1.0 -> item.copy(
                            state = DownloadState.Completed,
                            progress = 1f,
                            localPath = downloadedPath(item.id),
                        )
                        item.state == DownloadState.Paused -> null
                        p < 0.0 -> null
                        p.toFloat() != item.progress ->
                            item.copy(progress = p.toFloat(), lastChangeMs = now)
                        now - item.lastChangeMs > STALL_TIMEOUT_MS ->
                            item.copy(state = DownloadState.Failed)
                        else -> null
                    }
                }
                if (next != null) {
                    downloads[i] = next
                    changed = true
                    if (next.state == DownloadState.Completed && next.localPath.isNotBlank()) {
                        newlyCompleted += next
                    }
                }
            }
            if (changed) _items.value = downloads.toList()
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
            if (uri != null) {
                update(item.id) { it.copy(publicUri = uri) }
            }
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

    private fun update(id: Long, transform: (DownloadItem) -> DownloadItem?) {
        synchronized(lock) {
            val idx = downloads.indexOfFirst { it.id == id }
            if (idx < 0) return
            val next = transform(downloads[idx]) ?: return
            downloads[idx] = next
            _items.value = downloads.toList()
        }
    }

    private const val POLL_INTERVAL_MS = 450L
    private const val STALL_TIMEOUT_MS = 90_000L
}
