package dev.flint.browser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.ui.components.BookmarksBar
import dev.flint.browser.ui.components.FindBar
import dev.flint.browser.ui.components.NewTabPage
import dev.flint.browser.ui.components.Omnibox
import dev.flint.browser.ui.components.TabGrid
import dev.flint.browser.ui.components.WebViewContainer
import dev.flint.browser.ui.screens.BookmarksScreen
import dev.flint.browser.ui.screens.DownloadsScreen
import dev.flint.browser.ui.screens.HistoryScreen
import dev.flint.browser.ui.screens.ReaderScreen
import dev.flint.browser.ui.settings.SettingsScreen
import dev.flint.browser.web.ReaderArticle
import dev.flint.browser.web.ReaderMode
import kotlinx.coroutines.launch

/**
 * The whole browser UI: an address bar up top, the active page (or the new-tab
 * page) in the middle, navigation keys at the bottom. The tab switcher lives in
 * the content area; Bookmarks / History / Downloads render as full-screen layers
 * over everything; Settings is a bottom sheet. State flows in from
 * [BrowserViewModel]; actions flow out.
 */
@Composable
fun BrowserScreen(viewModel: BrowserViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()
    var showSettings by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showReader by remember { mutableStateOf(false) }
    var readerArticle by remember { mutableStateOf<ReaderArticle?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Back closes the topmost layer first, then steps page history, else exits.
    BackHandler(
        enabled = showSettings || showReader || showBookmarks || showHistory || showDownloads || showFind || state.showTabs || state.canGoBack,
    ) {
        when {
            showSettings -> showSettings = false
            showReader -> showReader = false
            showBookmarks -> showBookmarks = false
            showHistory -> showHistory = false
            showDownloads -> showDownloads = false
            showFind -> {
                viewModel.tabManager.activeWebView?.clearMatches()
                showFind = false
            }
            state.showTabs -> viewModel.hideTabs()
            state.canGoBack -> viewModel.goBack()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ---- top: address bar + tab counter + menu ---------------------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Omnibox(
                    activeUrl = state.activeUrl,
                    activeTabId = state.activeTabId,
                    isBlank = state.activeIsBlank,
                    blockedCount = state.blockedCount,
                    onNavigate = { viewModel.navigate(it) },
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { viewModel.toggleTabs() }) {
                    BadgedTabIcon(count = state.tabs.size)
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Filled.Menu, contentDescription = "Menu")
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Bookmark page") },
                            onClick = { menuExpanded = false; viewModel.bookmarkCurrentPage() },
                        )
                        DropdownMenuItem(
                            text = { Text("Find in page") },
                            enabled = !state.activeIsBlank,
                            onClick = { menuExpanded = false; showFind = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Reader mode") },
                            enabled = !state.activeIsBlank,
                            onClick = {
                                menuExpanded = false
                                val wv = viewModel.tabManager.activeWebView
                                if (wv != null) {
                                    scope.launch {
                                        val article = ReaderMode.extract(wv)
                                        if (article != null) {
                                            readerArticle = article
                                            showReader = true
                                        }
                                    }
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Bookmarks") },
                            onClick = { menuExpanded = false; showBookmarks = true },
                        )
                        DropdownMenuItem(
                            text = { Text("History") },
                            onClick = { menuExpanded = false; showHistory = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Downloads") },
                            onClick = { menuExpanded = false; showDownloads = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Settings") },
                            onClick = { menuExpanded = false; showSettings = true },
                        )
                    }
                }
            }

            // Quick-access bookmarks bar; renders nothing when there are none.
            if (settings.showBookmarksBar) {
                BookmarksBar(
                    onOpen = { viewModel.navigate(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface),
                )
            }

            if (showFind && !state.activeIsBlank) {
                FindBar(
                    webView = viewModel.tabManager.activeWebView,
                    onClose = { showFind = false },
                )
            }

            if (state.isLoading) {
                LinearProgressIndicator(
                    progress = { state.progress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // ---- middle: page or new-tab, with tab grid overlay ------------
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.activeIsBlank) {
                    NewTabPage(onNavigate = { viewModel.navigate(it) })
                } else {
                    WebViewContainer(
                        tabManager = viewModel.tabManager,
                        activeTabId = state.activeTabId,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (state.showTabs) {
                    TabGrid(
                        tabs = state.tabs,
                        activeTabId = state.activeTabId,
                        onSelect = { viewModel.selectTab(it); viewModel.hideTabs() },
                        onClose = { viewModel.closeTab(it) },
                        onNewTab = { viewModel.newTab(); viewModel.hideTabs() },
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    )
                }
            }

            // ---- bottom: navigation keys -----------------------------------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                IconButton(onClick = { viewModel.goBack() }, enabled = state.canGoBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                IconButton(onClick = { viewModel.goForward() }, enabled = state.canGoForward) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                }
                IconButton(onClick = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() }) {
                    Icon(
                        if (state.isLoading) Icons.Filled.Close else Icons.Filled.Refresh,
                        contentDescription = if (state.isLoading) "Stop" else "Reload",
                )
                }
                IconButton(onClick = { viewModel.newTab() }) {
                    Icon(Icons.Filled.Add, contentDescription = "New tab")
                }
            }
        }

        // ---- full-screen library layers ------------------------------------
        if (showBookmarks) {
            BookmarksScreen(
                onOpen = { viewModel.navigate(it); showBookmarks = false },
                onRemove = { /* the screen removes from the store itself */ },
                onBack = { showBookmarks = false },
            )
        }
        if (showHistory) {
            HistoryScreen(
                onOpen = { viewModel.navigate(it); showHistory = false },
                onBack = { showHistory = false },
            )
        }
        if (showDownloads) {
            DownloadsScreen(onBack = { showDownloads = false })
        }
        if (showReader) {
            readerArticle?.let { article ->
                ReaderScreen(article = article, onBack = { showReader = false })
            }
        }
        if (showSettings) {
            SettingsScreen(onBack = { showSettings = false })
        }
    }
}

@Composable
private fun BadgedTabIcon(count: Int) {
    Box {
        Icon(Icons.Filled.Tab, contentDescription = "Tabs ($count)")
        if (count > 0) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.extraSmall)
                    .padding(horizontal = 4.dp),
            )
        }
    }
}