package dev.flint.browser.ui

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.TabManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/** Immutable snapshot of what the UI needs to draw. */
@Immutable
data class BrowserUiState(
    val tabs: List<TabSummary> = emptyList(),
    val activeTabId: Long = -1L,
    val activeUrl: String = "",
    val activeTitle: String = "",
    val activeIsBlank: Boolean = true,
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
    val isLoading: Boolean,
)

/**
 * Owns the [TabManager] for the lifetime of the browser UI and projects its state
 * into a [BrowserUiState] the Compose layer can collect. The live [android.webkit.WebView]
 * is deliberately *not* part of the state — the UI fetches it from [tabManager]
 * and keys the embedding container on [BrowserUiState.activeTabId].
 */
class BrowserViewModel(app: Application) : AndroidViewModel(app) {

    val tabManager = TabManager(app)

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private val _bookmarksVersion = MutableStateFlow(0)
    val bookmarksVersion: StateFlow<Int> = _bookmarksVersion.asStateFlow()

    init {
        tabManager.onChanged = { publish() }
        // Restore a previous session if we have one; otherwise open a blank tab.
        if (!tabManager.restoreSession()) {
            tabManager.newTab()
        } else {
            publish()
        }
    }

    private fun publish() {
        val tm = tabManager
        val active = tm.activeTab
        val activeUrl = active?.url.orEmpty()
        _uiState.value = BrowserUiState(
            tabs = tm.tabs.map {
                TabSummary(it.id, it.url, it.title, it.isBlank, it.pinned, it.isLoading)
            },
            activeTabId = tm.activeTabId,
            activeUrl = activeUrl,
            activeTitle = active?.title.orEmpty(),
            activeIsBlank = active?.isBlank ?: true,
            isLoading = active?.isLoading ?: false,
            progress = active?.progress ?: 0,
            canGoBack = active?.canGoBack ?: false,
            canGoForward = active?.canGoForward ?: false,
            blockedCount = runCatching { FlintCore.nativeBlockedCount() }.getOrDefault(0),
            showTabs = _uiState.value.showTabs,
            activeDesktopMode = active?.desktopMode ?: false,
            isCurrentBookmarked = isUrlBookmarked(activeUrl),
        )
    }

    private fun isUrlBookmarked(url: String): Boolean {
        if (url.isBlank()) return false
        return runCatching {
            val arr = JSONArray(FlintCore.nativeGetBookmarks())
            for (i in 0 until arr.length()) {
                if (arr.getJSONObject(i).optString("url") == url) return true
            }
            false
        }.getOrDefault(false)
    }

    // ---- actions the UI calls ------------------------------------------------

    fun newTab(url: String? = null) = tabManager.newTab(url)
    fun closeTab(id: Long) = tabManager.closeTab(id)
    fun selectTab(id: Long) = tabManager.selectTab(id)
    fun navigate(url: String) = tabManager.navigate(url)

    /** Bookmark the active tab's page (idempotent — the store upserts by url). */
    fun bookmarkCurrentPage() {
        val tab = tabManager.activeTab ?: return
        if (tab.isBlank) return
        FlintCore.nativeAddBookmark(tab.url, tab.title)
        notifyBookmarksChanged()
        publish()
    }

    /** Toggle bookmark state for the active tab's page; returns the new bookmarked state. */
    fun toggleBookmarkCurrentPage(): Boolean {
        val tab = tabManager.activeTab ?: return false
        if (tab.isBlank) return false
        val currentlyBookmarked = isUrlBookmarked(tab.url)
        if (currentlyBookmarked) {
            FlintCore.nativeRemoveBookmark(tab.url)
        } else {
            FlintCore.nativeAddBookmark(tab.url, tab.title)
        }
        notifyBookmarksChanged()
        publish()
        return !currentlyBookmarked
    }

    fun notifyBookmarksChanged() {
        _bookmarksVersion.value = _bookmarksVersion.value + 1
    }
    fun goBack() = tabManager.goBack()
    fun goForward() = tabManager.goForward()
    fun reload() = tabManager.reload()
    fun stopLoading() = tabManager.stopLoading()
    fun toggleDesktopMode() = tabManager.toggleDesktopMode()
    fun goHome() = tabManager.goHome()
    fun closeAllTabs() = tabManager.closeAllTabs()
    fun toggleTabs() { _uiState.value = _uiState.value.copy(showTabs = !_uiState.value.showTabs) }
    fun hideTabs() { _uiState.value = _uiState.value.copy(showTabs = false) }
    fun saveSession() = tabManager.saveSession()

    override fun onCleared() {
        tabManager.saveSession()
        tabManager.destroy()
        super.onCleared()
    }
}