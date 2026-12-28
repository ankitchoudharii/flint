package dev.flint.browser.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.TabManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Immutable snapshot of what the UI needs to draw. */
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
)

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
        _uiState.value = BrowserUiState(
            tabs = tm.tabs.map {
                TabSummary(it.id, it.url, it.title, it.isBlank, it.pinned, it.isLoading)
            },
            activeTabId = tm.activeTabId,
            activeUrl = active?.url.orEmpty(),
            activeTitle = active?.title.orEmpty(),
            activeIsBlank = active?.isBlank ?: true,
            isLoading = active?.isLoading ?: false,
            progress = active?.progress ?: 0,
            canGoBack = active?.canGoBack ?: false,
            canGoForward = active?.canGoForward ?: false,
            blockedCount = runCatching { FlintCore.nativeBlockedCount() }.getOrDefault(0),
            showTabs = _uiState.value.showTabs,
        )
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
    }
    fun goBack() = tabManager.goBack()
    fun goForward() = tabManager.goForward()
    fun reload() = tabManager.reload()
    fun stopLoading() = tabManager.stopLoading()
    fun toggleTabs() { _uiState.value = _uiState.value.copy(showTabs = !_uiState.value.showTabs) }
    fun hideTabs() { _uiState.value = _uiState.value.copy(showTabs = false) }
    fun saveSession() = tabManager.saveSession()

    override fun onCleared() {
        tabManager.saveSession()
        tabManager.destroy()
        super.onCleared()
    }
}