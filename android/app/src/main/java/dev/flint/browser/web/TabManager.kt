package dev.flint.browser.web

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.flint.browser.jni.FlintCore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Owns every open tab and its [FlintWebView] lifecycle: creation, selection,
 * navigation, sleep/wake (memory saver), and session persistence.
 *
 * The Compose shell reads [tabs] / [activeTabId] / [activeWebView] and calls the
 * action methods; [onChanged] fires whenever observable state moves so the UI can
 * recompose. Each WebView gets a per-tab [FlintWebViewListener] so callbacks know
 * which tab they belong to.
 */
class TabManager(
    private val context: Context,
    var onChanged: (() -> Unit)? = null,
) {

    data class Tab(
        val id: Long,
        var url: String = "",
        var title: String = "",
        var pinned: Boolean = false,
        var lastUsedMs: Long = System.currentTimeMillis(),
        var scrollY: Int = 0,
        var isLoading: Boolean = false,
        var progress: Int = 0,
        var canGoBack: Boolean = false,
        var canGoForward: Boolean = false,
        var favicon: Bitmap? = null,
        var desktopMode: Boolean = false,
        /** True when the WebView has been destroyed to free RAM. */
        var isAsleep: Boolean = false,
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

    fun newTab(url: String? = null, activate: Boolean = true): Tab {
        val tab = Tab(id = nextId++)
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
        tab.webView?.destroy()
        tab.webView = null

        if (activeTabId == id) {
            val next = _tabs.getOrNull(idx.coerceAtMost(_tabs.lastIndex))
            activeTabId = next?.id ?: -1L
            next?.let { wake(it) }
        }
        // If nothing is left, keep one blank tab so the UI always has a surface.
        if (_tabs.isEmpty()) newTab(activate = true)
        emit()
    }

    fun selectTab(id: Long) {
        if (activeTabId == id) return
        activeTab?.let { it.lastUsedMs = System.currentTimeMillis() }
        activeTabId = id
        val tab = activeTab ?: return
        tab.lastUsedMs = System.currentTimeMillis()
        wake(tab)
        emit()
    }

    /** (Re)create the WebView for a tab if it doesn't have one, and resume it. */
    private fun wake(tab: Tab) {
        if (tab.webView != null) return
        if (tab.isBlank) return // blank tabs show the Compose new-tab page, no WebView
        val wv = FlintWebView(context, listenerFor(tab))
        tab.webView = wv
        tab.isAsleep = false
        if (tab.desktopMode) {
            wv.setDesktopMode(true, reload = false)
        }
        wv.navigate(tab.url)
    }

    /** Destroy a tab's WebView to free its renderer, stashing scroll position. */
    private fun sleep(tab: Tab) {
        val wv = tab.webView ?: return
        tab.scrollY = wv.scrollY
        wv.destroy()
        tab.webView = null
        tab.isAsleep = true
    }

    private fun sleepColdTabs() {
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
        for (tab in _tabs) {
            if (tab.id == activeTabId || tab.pinned || tab.isBlank) continue
            sleep(tab)
        }
        emit()
    }

    // ------------------------------------------------------------- navigation

    fun navigate(url: String, tabId: Long = activeTabId) {
        val tab = _tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.webView == null) wake(tab)
        tab.url = url
        tab.title = "" // reset until the new page reports its title
        tab.webView?.navigate(url)
        emit()
    }

    fun goBack() { activeTab?.webView?.goBack() }
    fun goForward() { activeTab?.webView?.goForward() }
    fun reload() { activeTab?.webView?.reload() }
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
        tab.url = ""
        tab.title = ""
        tab.isLoading = false
        tab.progress = 0
        tab.canGoBack = false
        tab.canGoForward = false
        tab.isAsleep = false
        emit()
    }

    fun closeAllTabs() {
        for (tab in _tabs) {
            tab.webView?.destroy()
            tab.webView = null
        }
        _tabs.clear()
        activeTabId = -1L
        newTab(activate = true)
        emit()
    }

    fun setSleepAfter(ms: Long) { memorySaver.sleepAfterMs = ms }

    // ------------------------------------------------------------- per-tab listener

    private fun listenerFor(tab: Tab) = object : FlintWebViewListener {
        override fun onProgress(progress: Int) {
            tab.progress = progress
            tab.isLoading = progress < 100
            emit()
        }

        override fun onPageStarted(url: String?) {
            tab.isLoading = true
            url?.let { tab.url = it }
            emit()
        }

        override fun onPageFinished(url: String?) {
            tab.isLoading = false
            tab.progress = 100
            url?.let {
                tab.url = it
                FlintCore.nativeAddHistory(it, tab.title)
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
            emit()
        }

        override fun onFavicon(bitmap: Bitmap?) {
            if (bitmap != null) tab.favicon = bitmap
        }
    }

    // ------------------------------------------------------------- session

    fun saveSession() {
        val arr = JSONArray()
        for (tab in _tabs) {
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
        runCatching { FlintCore.nativeSaveSession(arr.toString()) }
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
        for (tab in _tabs) {
            tab.webView?.destroy()
            tab.webView = null
        }
        _tabs.clear()
    }

    private fun emit() = onChanged?.invoke()

    private companion object {
        const val TAG = "TabManager"
        const val TICK_MS = 30_000L
    }
}