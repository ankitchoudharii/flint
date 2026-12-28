package dev.flint.browser.web

import android.net.Uri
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
)

private val DownloadState.isTerminal: Boolean
    get() = this == DownloadState.Completed ||
        this == DownloadState.Cancelled ||
        this == DownloadState.Failed

/**
 * Session registry of engine downloads: the single place the shell asks
 * [FlintCore] to start/pause/resume/cancel a download, and the observable list
 * the UI renders. Downloads live only as long as the app process (no DB yet);
 * the engine keeps the task table for the whole session too.
 *
 * The engine exposes progress but **not** task state over JNI, so states are
 * inferred:
 * * `Completed` once progress reaches 1.0 (every byte has arrived).
 * * `Paused` / `Cancelled` from user actions, mirroring the engine's own
 *   guards (pause only applies to running tasks, cancel never overwrites a
 *   terminal state).
 * * `Failed` when a download with a *known* size sits at the same progress for
 *   [STALL_TIMEOUT_MS]: the engine's read timeout is 60 s per chunk, so a
 *   frozen ratio that long has already errored out there.
 * * Downloads whose total size is unknown (chunked responses) report -1.0
 *   forever — completion is not detectable for them without a JNI state
 *   getter, so they stay `Downloading` with an indeterminate bar. That is the
 *   one visible wart; a `nativeDownloadState(id)` would fix it.
 *
 * All state moves happen under [lock] and are published to [items] as an
 * immutable snapshot, so [start] may be called from any thread (a JNI callback
 * today, a menu click tomorrow) while the UI collects on the main thread.
 */
object DownloadCoordinator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val lock = Any()
    private val downloads = mutableListOf<DownloadItem>()

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())

    /** Every download started this session, oldest first. Collect from the UI. */
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private var pollJob: Job? = null

    // ---- actions ------------------------------------------------------------

    /**
     * Ask the engine to download `url`, saved as `fileName` (sanitized
     * engine-side; see [fileNameFromUrl] for a sensible default). Returns the
     * task id, or **-1** when the engine refused — invalid URL, non-http(s)
     * scheme, or engine not up. Refusals are *not* tracked; the caller can
     * surface them (toast/snackbar).
     */
    fun start(url: String, fileName: String): Long {
        val id = runCatching { FlintCore.nativeDownloadStart(url, fileName) }.getOrDefault(-1L)
        if (id < 0L) return id
        synchronized(lock) {
            downloads += DownloadItem(id = id, url = url, fileName = fileName)
            _items.value = downloads.toList()
        }
        return id
    }

    /** Pause a running download; a no-op for anything else (mirrors the engine). */
    fun pause(id: Long) {
        runCatching { FlintCore.nativeDownloadPause(id) }
        update(id) { item ->
            if (item.state == DownloadState.Downloading) {
                item.copy(state = DownloadState.Paused)
            } else {
                null
            }
        }
    }

    /** Resume a paused download; a no-op for anything else (mirrors the engine). */
    fun resume(id: Long) {
        runCatching { FlintCore.nativeDownloadResume(id) }
        update(id) { item ->
            if (item.state == DownloadState.Paused) {
                // Restart the stall clock: parked workers may take a moment to wake.
                item.copy(state = DownloadState.Downloading, lastChangeMs = System.currentTimeMillis())
            } else {
                null
            }
        }
    }

    /**
     * Cancel for good. Terminal downloads keep their terminal state, exactly
     * like the engine (a cancel that races completion never rewrites history).
     */
    fun cancel(id: Long) {
        runCatching { FlintCore.nativeDownloadCancel(id) }
        update(id) { item ->
            if (item.state.isTerminal) null else item.copy(state = DownloadState.Cancelled)
        }
    }

    /** Raw engine progress for `id`: 0.0..1.0, or -1.0 when unknown. */
    fun progressOf(id: Long): Double =
        runCatching { FlintCore.nativeDownloadProgress(id) }.getOrDefault(-1.0)

    /** Absolute path of a finished download's file, or "" when unavailable. */
    private fun downloadedPath(id: Long): String =
        runCatching { FlintCore.nativeDownloadPath(id) }.getOrDefault("")

    /**
     * Best-effort file name for [url]: the last path segment, minus query and
     * fragment, percent-decoded when it decodes cleanly, or "download" when the
     * URL has no usable segment. The engine sanitizes the name again anyway.
     */
    fun fileNameFromUrl(url: String): String {
        val raw = url.substringBefore('?').substringBefore('#').substringAfterLast('/').trim()
        val decoded = runCatching { Uri.decode(raw) }.getOrDefault(raw)
        return decoded.ifEmpty { "download" }
    }

    // ---- polling ------------------------------------------------------------

    /**
     * Begin refreshing in-flight downloads roughly every [POLL_INTERVAL_MS]
     * until [stopPolling]. Idempotent — every composition of the downloads
     * screen may call it. The loop runs on the main dispatcher; the JNI reads
     * it performs are lock+atomic only, in line with the other main-thread
     * engine calls in this codebase.
     */
    fun beginPolling() {
        synchronized(lock) {
            if (pollJob?.isActive == true) return
            pollJob = scope.launch {
                while (isActive) {
                    refreshProgress()
                    delay(POLL_INTERVAL_MS)
                }
            }
        }
    }

    /** Stop the polling loop; safe to call when nothing is polling. */
    fun stopPolling() {
        synchronized(lock) {
            pollJob?.cancel()
            pollJob = null
        }
    }

    // ---- internals ----------------------------------------------------------

    /**
     * One polling tick over every non-terminal item:
     * * progress ≥ 1.0 → `Completed` (covers the pause/completion race too);
     * * paused items are frozen by user intent — nothing to learn until resumed;
     * * progress < 0 → the engine has no size for this task (yet or ever):
     *   leave it indeterminate rather than guess;
     * * a changed ratio updates progress and restarts the stall clock;
     * * an unchanged ratio older than [STALL_TIMEOUT_MS] → `Failed`.
     */
    private fun refreshProgress() {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            var changed = false
            for (i in downloads.indices) {
                val item = downloads[i]
                if (item.state.isTerminal) continue
                // Engine state codes: 0 Running, 1 Paused, 2 Completed, 3 Cancelled,
                // 4 Failed, -1 unknown. The engine's state is authoritative — it
                // completes chunked downloads that have no total size to infer from.
                val engineState = runCatching { FlintCore.nativeDownloadState(item.id) }.getOrDefault(-1)
                val p = progressOf(item.id)
                val next = when (engineState) {
                    2 -> item.copy(state = DownloadState.Completed, progress = 1f, localPath = downloadedPath(item.id))
                    3 -> item.copy(state = DownloadState.Cancelled)
                    4 -> item.copy(state = DownloadState.Failed)
                    1 -> if (item.state == DownloadState.Downloading) item.copy(state = DownloadState.Paused) else null
                    else -> when {
                        p >= 1.0 -> item.copy(state = DownloadState.Completed, progress = 1f, localPath = downloadedPath(item.id))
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
                }
            }
            if (changed) _items.value = downloads.toList()
        }
    }

    /** Apply [transform] to the item [id]; a null result leaves the list alone. */
    private fun update(id: Long, transform: (DownloadItem) -> DownloadItem?) {
        synchronized(lock) {
            val idx = downloads.indexOfFirst { it.id == id }
            if (idx < 0) return
            val next = transform(downloads[idx]) ?: return
            downloads[idx] = next
            _items.value = downloads.toList()
        }
    }

    private const val POLL_INTERVAL_MS = 500L

    /**
     * How long a download may sit at the same *known* progress before the
     * engine is considered to have failed it. The engine's own read timeout is
     * 60 s per chunk (a live download always moves inside that window), so a
     * frozen ratio this long has already errored out there.
     */
    private const val STALL_TIMEOUT_MS = 90_000L
}