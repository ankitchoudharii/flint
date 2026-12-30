package dev.flint.browser.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import dev.flint.browser.data.FlintSettings
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.TabManager
import dev.flint.browser.web.TabUiEvents
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

data class SslChallenge(
    val host: String,
    val handler: SslErrorHandler,
)

data class ContextMenuTarget(
    val linkUrl: String?,
    val imageUrl: String?,
)

data class FullscreenSession(
    val view: View,
    val callback: WebChromeClient.CustomViewCallback,
)

/** Immutable snapshot of what the UI needs to draw. */
@Immutable
data class BrowserUiState(
    val tabs: List<TabSummary> = emptyList(),
    val activeTabId: Long = -1L,
    val activeUrl: String = "",
    val activeTitle: String = "",
    val activeIsBlank: Boolean = true,
    val activeIsPrivate: Boolean = false,
    val activeError: String? = null,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val blockedCount: Int = 0,
    val showTabs: Boolean = false,
    val activeDesktopMode: Boolean = false,
    val isCurrentBookmarked: Boolean = false,
)

@Immutable
data class TabSummary(
    val id: Long,
    val url: String,
    val title: String,
    val isBlank: Boolean,
    val pinned: Boolean,
    val isPrivate: Boolean,
    val isLoading: Boolean,
    val favicon: Bitmap? = null,
)

/**
 * Owns [TabManager] for the lifetime of the browser UI and projects its state
 * into [BrowserUiState]. Caches bookmarked URLs in memory so progress ticks
 * never allocate or parse JSON on the main thread.
 */
class BrowserViewModel(app: Application) : AndroidViewModel(app) {

    val tabManager = TabManager(app)

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private val _bookmarksVersion = MutableStateFlow(0)
    val bookmarksVersion: StateFlow<Int> = _bookmarksVersion.asStateFlow()

    private val _sslChallenge = MutableStateFlow<SslChallenge?>(null)
    val sslChallenge: StateFlow<SslChallenge?> = _sslChallenge.asStateFlow()

    private val _contextMenuTarget = MutableStateFlow<ContextMenuTarget?>(null)
    val contextMenuTarget: StateFlow<ContextMenuTarget?> = _contextMenuTarget.asStateFlow()

    private val _fullscreenSession = MutableStateFlow<FullscreenSession?>(null)
    val fullscreenSession: StateFlow<FullscreenSession?> = _fullscreenSession.asStateFlow()

    var onDownloadFeedback: ((String) -> Unit)? = null
    var fileChooserLauncher: ((ValueCallback<Array<Uri>>, WebChromeClient.FileChooserParams) -> Boolean)? = null

    @Volatile
    private var bookmarkedUrls: Set<String> = emptySet()

    init {
        refreshBookmarkCache()
        tabManager.onChanged = { publish() }
        tabManager.uiEvents = object : TabUiEvents {
            override fun onSslError(host: String, handler: SslErrorHandler) {
                _sslChallenge.value = SslChallenge(host, handler)
            }

            override fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
                _fullscreenSession.value = FullscreenSession(view, callback)
            }

            override fun onExitFullscreen() {
                _fullscreenSession.value = null
            }

            override fun onShowFileChooser(
                callback: ValueCallback<Array<Uri>>,
                params: WebChromeClient.FileChooserParams,
            ): Boolean = fileChooserLauncher?.invoke(callback, params) ?: false

            override fun onContextMenu(linkUrl: String?, imageUrl: String?) {
                _contextMenuTarget.value = ContextMenuTarget(linkUrl, imageUrl)
            }

            override fun onDownloadStarted(fileName: String, started: Boolean) {
                onDownloadFeedback?.invoke(
                    if (started) "Downloading $fileName…" else "Could not download $fileName",
                )
            }
        }

        if (!tabManager.restoreSession()) {
            tabManager.newTab()
        } else {
            publish()
        }
    }

    private fun refreshBookmarkCache() {
        bookmarkedUrls = runCatching {
            val arr = JSONArray(FlintCore.nativeGetBookmarks())
            buildSet(arr.length()) {
                for (i in 0 until arr.length()) {
                    val u = arr.getJSONObject(i).optString("url")
                    if (u.isNotBlank()) add(u)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun publish() {
        val tm = tabManager
        val active = tm.activeTab
        val activeUrl = active?.url.orEmpty()
        _uiState.value = BrowserUiState(
            tabs = tm.tabs.map {
                TabSummary(
                    id = it.id,
                    url = it.url,
                    title = it.title,
                    isBlank = it.isBlank,
                    pinned = it.pinned,
                    isPrivate = it.isPrivate,
                    isLoading = it.isLoading,
                    favicon = it.favicon,
                )
            },
            activeTabId = tm.activeTabId,
            activeUrl = activeUrl,
            activeTitle = active?.title.orEmpty(),
            activeIsBlank = active?.isBlank ?: true,
            activeIsPrivate = active?.isPrivate ?: false,
            activeError = active?.errorMessage,
            isLoading = active?.isLoading ?: false,
            progress = active?.progress ?: 0,
            canGoBack = active?.canGoBack ?: false,
            canGoForward = active?.canGoForward ?: false,
            blockedCount = runCatching { FlintCore.nativeBlockedCount() }.getOrDefault(0),
            showTabs = _uiState.value.showTabs,
            activeDesktopMode = active?.desktopMode ?: false,
            isCurrentBookmarked = activeUrl.isNotBlank() && bookmarkedUrls.contains(activeUrl),
        )
    }

    // ---- actions the UI calls ------------------------------------------------

    fun newTab(url: String? = null, isPrivate: Boolean = false) =
        tabManager.newTab(url = url, isPrivate = isPrivate)

    fun newPrivateTab(url: String? = null) =
        tabManager.newTab(url = url, isPrivate = true)

    fun closeTab(id: Long) = tabManager.closeTab(id)
    fun togglePin(id: Long) = tabManager.togglePin(id)
    fun selectTab(id: Long) = tabManager.selectTab(id)
    fun navigate(url: String) = tabManager.navigate(url)
    fun applySettings(settings: FlintSettings) = tabManager.applySettingsToAll(settings)

    /** Bookmark the active tab's page (idempotent — the store upserts by url). */
    fun bookmarkCurrentPage() {
        val tab = tabManager.activeTab ?: return
        if (tab.isBlank) return
        runCatching { FlintCore.nativeAddBookmark(tab.url, tab.title) }
        notifyBookmarksChanged()
        publish()
    }

    /** Toggle bookmark state for the active tab's page; returns the new bookmarked state. */
    fun toggleBookmarkCurrentPage(): Boolean {
        val tab = tabManager.activeTab ?: return false
        if (tab.isBlank) return false
        val currentlyBookmarked = bookmarkedUrls.contains(tab.url)
        runCatching {
            if (currentlyBookmarked) {
                FlintCore.nativeRemoveBookmark(tab.url)
            } else {
                FlintCore.nativeAddBookmark(tab.url, tab.title)
            }
        }
        notifyBookmarksChanged()
        publish()
        return !currentlyBookmarked
    }

    fun notifyBookmarksChanged() {
        refreshBookmarkCache()
        _bookmarksVersion.value = _bookmarksVersion.value + 1
    }

    fun goBack() = tabManager.goBack()
    fun goForward() = tabManager.goForward()
    fun reload() = tabManager.reload()
    fun stopLoading() = tabManager.stopLoading()
    fun toggleDesktopMode() = tabManager.toggleDesktopMode()
    fun goHome() = tabManager.goHome()
    fun closeAllTabs(privateOnly: Boolean = false) = tabManager.closeAllTabs(privateOnly)
    fun toggleTabs() { _uiState.value = _uiState.value.copy(showTabs = !_uiState.value.showTabs) }
    fun hideTabs() { _uiState.value = _uiState.value.copy(showTabs = false) }
    fun saveSession() = tabManager.saveSession()
    fun onAppBackgrounded() = tabManager.onAppBackgrounded()
    fun onAppForegrounded() = tabManager.onAppForegrounded()
    fun trimMemory(aggressive: Boolean) = tabManager.trimMemory(aggressive)

    fun setSiteZoom(host: String, percent: Int?) {
        SettingsRepository.setSiteZoom(host, percent)
        tabManager.applySiteZoomToMatchingTabs(host)
    }

    fun resolveSslChallenge(proceed: Boolean) {
        val challenge = _sslChallenge.value ?: return
        _sslChallenge.value = null
        if (proceed) challenge.handler.proceed() else challenge.handler.cancel()
    }

    fun dismissContextMenu() { _contextMenuTarget.value = null }

    fun exitFullscreen() {
        _fullscreenSession.value?.callback?.onCustomViewHidden()
        _fullscreenSession.value = null
    }

    override fun onCleared() {
        tabManager.saveSession()
        tabManager.destroy()
        super.onCleared()
    }
}
