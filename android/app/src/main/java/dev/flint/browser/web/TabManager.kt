package dev.flint.browser.web

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import dev.flint.browser.data.FlintSettings
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.jni.FlintCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Shell-level UI events forwarded from the active tab's WebView. */
interface TabUiEvents {
    fun onSslError(host: String, handler: SslErrorHandler)
    fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback)
    fun onExitFullscreen()
    fun onShowFileChooser(
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ): Boolean
    fun onContextMenu(linkUrl: String?, imageUrl: String?)
    fun onDownloadStarted(fileName: String, started: Boolean)
}

/**
 * Owns every open tab and its [FlintWebView] lifecycle: creation, selection,
 * navigation, sleep/wake (memory saver), private tabs, and session persistence.
 */
class TabManager(
    private val context: Context,
    var onChanged: (() -> Unit)? = null,
    var uiEvents: TabUiEvents? = null,
) {

    data class Tab(
        val id: Long,
        var url: String = "",
        var title: String = "",
        var pinned: Boolean = false,
        var isPrivate: Boolean = false,
        var lastUsedMs: Long = System.currentTimeMillis(),
        var scrollY: Int = 0,
        var isLoading: Boolean = false,
        var progress: Int = 0,
        var canGoBack: Boolean = false,
        var canGoForward: Boolean = false,
        var favicon: Bitmap? = null,
        var desktopMode: Boolean = false,
        var errorMessage: String? = null,
        /** True when the WebView has been destroyed to free RAM. */
        var isAsleep: Boolean = false,
        /** Saved WebView back/forward state preserved across sleep/wake. */
        var savedState: Bundle? = null,
        /** Live WebView; null while blank or asleep. Not part of tab identity. */
        var webView: FlintWebView? = null,
    ) {
        val isBlank: Boolean get() = url.isEmpty()
    }

    private val _tabs = mutableListOf<Tab>()
    val tabs: List<Tab> get() = _tabs

    var activeTabId: Long = -1L
        private set

    private var nextId = 1L
    private val memorySaver = MemorySaver(context)
    private val handler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val activeTab: Tab? get() = _tabs.firstOrNull { it.id == activeTabId }
    val activeWebView: FlintWebView? get() = activeTab?.webView

    private val sleepTick = object : Runnable {
        override fun run() {
            sleepColdTabs()
            handler.postDelayed(this, TICK_MS)
        }
    }

    init {
        handler.postDelayed(sleepTick, TICK_MS)
    }

    // ------------------------------------------------------------- tab lifecycle

    fun newTab(url: String? = null, activate: Boolean = true, isPrivate: Boolean = false): Tab {
        val tab = Tab(id = nextId++, isPrivate = isPrivate)
        _tabs.add(tab)
        if (activate) selectTab(tab.id)
        if (!url.isNullOrBlank()) navigate(url, tab.id)
        emit()
        return tab
    }

    fun closeTab(id: Long) {
        val idx = _tabs.indexOfFirst { it.id == id }
        if (idx < 0) return
        val tab = _tabs.removeAt(idx)
        val wasPrivate = tab.isPrivate
        tab.webView?.destroy()
        tab.webView = null
        tab.savedState = null

        if (wasPrivate && _tabs.none { it.isPrivate }) {
            // Best-effort cleanup when the last private tab is closed.
            android.webkit.WebStorage.getInstance().deleteAllData()
        }

        if (activeTabId == id) {
            val next = _tabs.getOrNull(idx.coerceAtMost(_tabs.lastIndex))
            activeTabId = next?.id ?: -1L
            next?.let { wake(it) }
        }
        // If nothing is left, keep one blank normal tab so the UI always has a surface.
        if (_tabs.isEmpty()) newTab(activate = true, isPrivate = false)
        emit()
    }

    fun togglePin(id: Long) {
        val tab = _tabs.firstOrNull { it.id == id } ?: return
        tab.pinned = !tab.pinned
        emit()
    }

    fun selectTab(id: Long) {
        if (activeTabId == id) return
        val previous = activeTab
        previous?.let {
            it.lastUsedMs = System.currentTimeMillis()
            it.webView?.setActiveState(false)
            if (!memorySaver.audioActive()) {
                it.webView?.onPause()
            }
        }
        activeTabId = id
        val tab = activeTab ?: return
        tab.lastUsedMs = System.currentTimeMillis()
        wake(tab)
        tab.webView?.onResume()
        tab.webView?.setActiveState(true)
        emit()
    }

    /** Ensure a live [FlintWebView] exists for [tab] without triggering a load. */
    private fun ensureWebView(tab: Tab): FlintWebView {
        tab.webView?.let { return it }
        val wv = FlintWebView(context, listenerFor(tab))
        tab.webView = wv
        tab.isAsleep = false
        wv.setActiveState(tab.id == activeTabId)
        if (tab.desktopMode) {
            wv.setDesktopMode(true, reload = false)
        }
        enforceAwakeCap()
        return wv
    }

    /** (Re)create the WebView for a tab if it doesn't have one, and resume it. */
    private fun wake(tab: Tab) {
        if (tab.webView != null) return
        if (tab.isBlank) return // blank tabs show the Compose new-tab page, no WebView
        val wv = ensureWebView(tab)
        val saved = tab.savedState
        if (saved != null) {
            tab.savedState = null
            wv.restoreState(saved)
        } else {
            wv.navigate(tab.url, SettingsRepository.searchTemplate())
        }
    }

    /** Destroy a tab's WebView to free its renderer, stashing scroll + navigation state. */
    private fun sleep(tab: Tab) {
        val wv = tab.webView ?: return
        tab.scrollY = wv.scrollY
        wv.stopLoading()
        val bundle = Bundle()
        if (wv.saveState(bundle) != null) {
            tab.savedState = bundle
        }
        wv.destroy()
        tab.webView = null
        tab.isAsleep = true
    }

    /**
     * Cap the number of live WebView renderers in RAM by sleeping the least-recently-used
     * non-active, non-pinned tabs whenever awake count exceeds [MAX_AWAKE_TABS].
     */
    private fun enforceAwakeCap() {
        var awakeCount = _tabs.count { it.webView != null }
        if (awakeCount <= MAX_AWAKE_TABS) return
        val candidates = _tabs
            .filter { it.webView != null && it.id != activeTabId && !it.pinned }
            .sortedBy { it.lastUsedMs }
        for (candidate in candidates) {
            if (awakeCount <= MAX_AWAKE_TABS) break
            sleep(candidate)
            awakeCount--
        }
    }

    private fun sleepColdTabs() {
        memorySaver.sleepAfterMs = SettingsRepository.settings.value.memorySleepAfterMs
        val now = System.currentTimeMillis()
        for (tab in _tabs) {
            if (tab.id == activeTabId || tab.pinned || tab.isBlank) continue
            if (memorySaver.shouldSleep(tab.lastUsedMs, isActive = false, nowMs = now)) {
                sleep(tab)
            }
        }
    }

    /** Sleep every non-active, non-pinned tab now (e.g. when the app is backgrounded). */
    fun sleepAllInactive() {
        var sleptAny = false
        for (tab in _tabs) {
            if (tab.id == activeTabId || tab.pinned || tab.isBlank || tab.webView == null) continue
            sleep(tab)
            sleptAny = true
        }
        if (sleptAny) emit()
    }

    fun onAppBackgrounded() {
        saveSession()
        if (!memorySaver.audioActive()) {
            activeWebView?.onPause()
        }
        activeWebView?.setActiveState(false)
        sleepAllInactive()
    }

    fun onAppForegrounded() {
        activeWebView?.onResume()
        activeWebView?.setActiveState(true)
    }

    fun trimMemory(aggressive: Boolean) {
        sleepAllInactive()
        if (aggressive) {
            activeWebView?.clearCache(false)
        }
    }

    fun applySiteZoomToMatchingTabs(host: String) {
        val normalized = host.trim().lowercase()
        if (normalized.isEmpty()) return
        for (tab in _tabs) {
            val wv = tab.webView ?: continue
            if (wv.siteShieldDomain?.trim()?.lowercase() == normalized) {
                wv.applySiteZoom()
            }
        }
    }

    fun applySettingsToAll(settings: FlintSettings) {
        memorySaver.sleepAfterMs = settings.memorySleepAfterMs
        for (tab in _tabs) {
            tab.webView?.applySettings(settings)
        }
    }

    // ------------------------------------------------------------- navigation

    fun navigate(rawInput: String, tabId: Long = activeTabId) {
        val tab = _tabs.firstOrNull { it.id == tabId } ?: return
        val searchTemplate = SettingsRepository.searchTemplate()
        val resolved = UrlUtils.resolve(rawInput, searchTemplate)
        if (resolved.isBlank()) return
        tab.url = resolved
        tab.title = "" // reset until the new page reports its title
        tab.favicon = null
        tab.errorMessage = null
        tab.savedState = null
        tab.isLoading = true
        tab.progress = 10
        val wv = ensureWebView(tab)
        wv.navigate(resolved, searchTemplate)
        emit()
    }

    fun goBack() { activeTab?.webView?.goBack() }
    fun goForward() { activeTab?.webView?.goForward() }

    fun reload() {
        val tab = activeTab ?: return
        tab.errorMessage = null
        if (tab.webView == null && !tab.isBlank) {
            wake(tab)
        } else {
            tab.webView?.reload()
        }
        emit()
    }

    fun stopLoading() { activeTab?.webView?.stopLoading() }

    fun toggleDesktopMode() {
        val tab = activeTab ?: return
        tab.desktopMode = !tab.desktopMode
        activeWebView?.setDesktopMode(tab.desktopMode)
        emit()
    }

    fun goHome() {
        val tab = activeTab ?: return
        tab.webView?.destroy()
        tab.webView = null
        tab.savedState = null
        tab.url = ""
        tab.title = ""
        tab.favicon = null
        tab.errorMessage = null
        tab.isLoading = false
        tab.progress = 0
        tab.canGoBack = false
        tab.canGoForward = false
        tab.isAsleep = false
        emit()
    }

    fun closeAllTabs(privateOnly: Boolean = false) {
        val toClose = if (privateOnly) _tabs.filter { it.isPrivate } else _tabs.toList()
        for (tab in toClose) {
            tab.webView?.destroy()
            tab.webView = null
            tab.savedState = null
            _tabs.remove(tab)
        }
        if (_tabs.none { it.isPrivate }) {
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
        if (_tabs.isEmpty()) {
            activeTabId = -1L
            newTab(activate = true, isPrivate = false)
        } else if (_tabs.none { it.id == activeTabId }) {
            val next = _tabs.last()
            activeTabId = next.id
            wake(next)
        }
        emit()
    }

    fun setSleepAfter(ms: Long) { memorySaver.sleepAfterMs = ms }

    // ------------------------------------------------------------- per-tab listener

    private fun listenerFor(tab: Tab) = object : FlintWebViewListener {
        override fun onProgress(progress: Int) {
            if (tab.progress == progress) return
            tab.progress = progress
            tab.isLoading = progress < 100
            emit()
        }

        override fun onPageStarted(url: String?) {
            tab.isLoading = true
            tab.errorMessage = null
            url?.let { tab.url = it }
            emit()
        }

        override fun onPageFinished(url: String?) {
            tab.isLoading = false
            tab.progress = 100
            val titleSnapshot = tab.title
            url?.let {
                tab.url = it
                if (!tab.isPrivate) {
                    ioScope.launch {
                        runCatching { FlintCore.nativeAddHistory(it, titleSnapshot) }
                    }
                }
            }
            tab.canGoBack = tab.webView?.canGoBack() ?: false
            tab.canGoForward = tab.webView?.canGoForward() ?: false
            // Restore scroll position after a wake-from-sleep reload.
            if (tab.scrollY > 0) {
                tab.webView?.post { tab.webView?.scrollTo(0, tab.scrollY); tab.scrollY = 0 }
            }
            emit()
        }

        override fun onReceivedTitle(title: String?) {
            tab.title = title.orEmpty()
            emit()
        }

        override fun onUrlChanged(url: String?) {
            url?.let { tab.url = it }
            emit()
        }

        override fun onPageError(description: String) {
            Log.w(TAG, "page error in tab ${tab.id}: $description")
            tab.isLoading = false
            tab.errorMessage = description
            emit()
        }

        override fun onFavicon(bitmap: Bitmap?) {
            if (bitmap != null) {
                tab.favicon = if (bitmap.width > MAX_FAVICON_PX || bitmap.height > MAX_FAVICON_PX) {
                    runCatching { Bitmap.createScaledBitmap(bitmap, MAX_FAVICON_PX, MAX_FAVICON_PX, true) }
                        .getOrDefault(bitmap)
                } else {
                    bitmap
                }
                emit()
            }
        }

        override fun onSslError(host: String, handler: SslErrorHandler) {
            uiEvents?.onSslError(host, handler) ?: handler.cancel()
        }

        override fun onRenderProcessGone() {
            Log.w(TAG, "renderer process gone in tab ${tab.id}, recovering")
            tab.webView?.destroy()
            tab.webView = null
            tab.isLoading = false
            if (tab.id == activeTabId && !tab.isBlank) {
                wake(tab)
            }
            emit()
        }

        override fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
            uiEvents?.onEnterFullscreen(view, callback)
        }

        override fun onExitFullscreen() {
            uiEvents?.onExitFullscreen()
        }

        override fun onShowFileChooser(
            callback: ValueCallback<Array<Uri>>,
            params: WebChromeClient.FileChooserParams,
        ): Boolean = uiEvents?.onShowFileChooser(callback, params) ?: false

        override fun onOpenNewTab(url: String) {
            newTab(url = url, activate = true, isPrivate = tab.isPrivate)
        }

        override fun onContextMenu(linkUrl: String?, imageUrl: String?) {
            uiEvents?.onContextMenu(linkUrl, imageUrl)
        }

        override fun onDownloadStarted(fileName: String, started: Boolean) {
            uiEvents?.onDownloadStarted(fileName, started)
        }
    }

    // ------------------------------------------------------------- session

    fun saveSession() {
        val arr = JSONArray()
        for (tab in _tabs) {
            if (tab.isPrivate) continue
            arr.put(
                JSONObject().apply {
                    put("url", tab.url)
                    put("title", tab.title)
                    put("pinned", tab.pinned)
                    put("active", tab.id == activeTabId)
                    put("scrollY", tab.scrollY)
                },
            )
        }
        val payload = arr.toString()
        ioScope.launch {
            runCatching { FlintCore.nativeSaveSession(payload) }
        }
    }

    fun restoreSession(): Boolean {
        val json = runCatching { FlintCore.nativeLoadSession() }.getOrNull() ?: return false
        if (json == "null") return false
        return runCatching {
            val arr = JSONArray(json)
            _tabs.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val tab = Tab(
                    id = nextId++,
                    url = o.optString("url"),
                    title = o.optString("title"),
                    pinned = o.optBoolean("pinned"),
                    scrollY = o.optInt("scrollY"),
                )
                _tabs.add(tab)
                if (o.optBoolean("active")) activeTabId = tab.id
            }
            if (activeTabId == -1L) activeTabId = _tabs.firstOrNull()?.id ?: -1L
            activeTab?.let { wake(it) }
            _tabs.isNotEmpty()
        }.getOrDefault(false)
    }

    fun destroy() {
        handler.removeCallbacks(sleepTick)
        ioScope.cancel()
        for (tab in _tabs) {
            tab.webView?.destroy()
            tab.webView = null
            tab.savedState = null
        }
        _tabs.clear()
    }

    private fun emit() = onChanged?.invoke()

    private companion object {
        const val TAG = "TabManager"
        const val TICK_MS = 30_000L
        const val MAX_AWAKE_TABS = 3
        const val MAX_FAVICON_PX = 64
    }
}
