package dev.flint.browser.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ChromeReaderMode
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.data.ToolbarPosition
import dev.flint.browser.ui.components.BookmarksBar
import dev.flint.browser.ui.components.FindBar
import dev.flint.browser.ui.components.NewTabPage
import dev.flint.browser.ui.components.Omnibox
import dev.flint.browser.ui.components.SiteShieldSheet
import dev.flint.browser.ui.components.TabGrid
import dev.flint.browser.ui.components.TabletTabStrip
import dev.flint.browser.ui.components.WebViewContainer
import dev.flint.browser.ui.screens.BookmarksScreen
import dev.flint.browser.ui.screens.DownloadsScreen
import dev.flint.browser.ui.screens.HistoryScreen
import dev.flint.browser.ui.screens.ReaderScreen
import dev.flint.browser.ui.settings.SettingsScreen
import dev.flint.browser.ui.theme.rememberIsTablet
import dev.flint.browser.web.ReaderArticle
import dev.flint.browser.web.ReaderMode
import kotlinx.coroutines.launch

/**
 * Brave/Chrome-inspired adaptive browser UI for phones (top or bottom toolbar)
 * and tablets (tab strip + unified top toolbar).
 */
@Composable
fun BrowserScreen(viewModel: BrowserViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val bookmarksVersion by viewModel.bookmarksVersion.collectAsStateWithLifecycle()
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()
    val isTablet = rememberIsTablet()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showSettings by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showReader by remember { mutableStateOf(false) }
    var showShieldSheet by remember { mutableStateOf(false) }
    var readerArticle by remember { mutableStateOf<ReaderArticle?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val useBottomToolbar = !isTablet && settings.toolbarPosition == ToolbarPosition.BOTTOM

    BackHandler(
        enabled = showShieldSheet || showSettings || showReader || showBookmarks || showHistory || showDownloads || showFind || state.showTabs || state.canGoBack,
    ) {
        when {
            showShieldSheet -> showShieldSheet = false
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

    val notify: (String) -> Unit = { msg ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    val toggleBookmark: () -> Unit = {
        val added = viewModel.toggleBookmarkCurrentPage()
        notify(if (added) "Bookmark added" else "Bookmark removed")
    }

    val shareCurrentPage: () -> Unit = {
        if (!state.activeIsBlank && state.activeUrl.isNotBlank()) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, state.activeTitle.ifBlank { state.activeUrl })
                putExtra(Intent.EXTRA_TEXT, state.activeUrl)
            }
            runCatching {
                context.startActivity(Intent.createChooser(intent, "Share link"))
            }
        }
    }

    val copyCurrentLink: () -> Unit = {
        if (!state.activeIsBlank && state.activeUrl.isNotBlank()) {
            clipboard.setText(AnnotatedString(state.activeUrl))
            notify("Link copied")
        }
    }

    val toggleDesktop: () -> Unit = {
        viewModel.toggleDesktopMode()
        notify(if (!state.activeDesktopMode) "Desktop site enabled" else "Mobile site enabled")
    }

    val openReaderMode: () -> Unit = {
        val wv = viewModel.tabManager.activeWebView
        if (wv != null) {
            scope.launch {
                val article = ReaderMode.extract(wv)
                if (article != null) {
                    readerArticle = article
                    showReader = true
                } else {
                    notify("Reader mode unavailable on this page")
                }
            }
        }
    }

    val animatedProgress by animateFloatAsState(
        targetValue = (state.progress.coerceIn(0, 100)) / 100f,
        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
        label = "pageProgress",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ---- Top chrome (Tablet unified chrome OR Phone top toolbar) ----
            if (isTablet) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                ) {
                    Column(modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
                        TabletTabStrip(
                            tabs = state.tabs,
                            activeTabId = state.activeTabId,
                            onSelect = { viewModel.selectTab(it) },
                            onClose = { viewModel.closeTab(it) },
                            onNewTab = { viewModel.newTab() },
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            IconButton(
                                onClick = { viewModel.goBack() },
                                enabled = state.canGoBack,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                            IconButton(
                                onClick = { viewModel.goForward() },
                                enabled = state.canGoForward,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                            }
                            IconButton(
                                onClick = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                enabled = !state.activeIsBlank,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    if (state.isLoading) Icons.Filled.Close else Icons.Filled.Refresh,
                                    contentDescription = if (state.isLoading) "Stop" else "Reload",
                                )
                            }
                            IconButton(
                                onClick = { viewModel.goHome() },
                                enabled = !state.activeIsBlank,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(Icons.Filled.Home, contentDescription = "Home")
                            }
                            Spacer(Modifier.size(4.dp))
                            Omnibox(
                                activeUrl = state.activeUrl,
                                activeTabId = state.activeTabId,
                                isBlank = state.activeIsBlank,
                                blockedCount = state.blockedCount,
                                searchSuggestionsEnabled = settings.searchSuggestions,
                                isBookmarked = state.isCurrentBookmarked,
                                onNavigate = { viewModel.navigate(it) },
                                onShieldClick = { if (!state.activeIsBlank) showShieldSheet = true },
                                onToggleBookmark = toggleBookmark,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.size(4.dp))
                            IconButton(
                                onClick = shareCurrentPage,
                                enabled = !state.activeIsBlank,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(Icons.Filled.Share, contentDescription = "Share")
                            }
                            IconButton(
                                onClick = { viewModel.toggleTabs() },
                                modifier = Modifier.size(38.dp),
                            ) {
                                TabCountIcon(count = state.tabs.size)
                            }
                            BrowserOverflowMenu(
                                expanded = menuExpanded,
                                onExpandChange = { menuExpanded = it },
                                isBlank = state.activeIsBlank,
                                isLoading = state.isLoading,
                                canGoForward = state.canGoForward,
                                isBookmarked = state.isCurrentBookmarked,
                                desktopMode = state.activeDesktopMode,
                                onForward = { viewModel.goForward() },
                                onReloadOrStop = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                onBookmarkPage = toggleBookmark,
                                onShare = shareCurrentPage,
                                onNewTab = { viewModel.newTab() },
                                onFindInPage = { showFind = true },
                                onReaderMode = openReaderMode,
                                onToggleDesktopMode = toggleDesktop,
                                onOpenBookmarks = { showBookmarks = true },
                                onOpenHistory = { showHistory = true },
                                onOpenDownloads = { showDownloads = true },
                                onOpenSettings = { showSettings = true },
                            )
                        }
                    }
                }
            } else if (!useBottomToolbar) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.statusBars)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!state.activeIsBlank) {
                            IconButton(
                                onClick = { viewModel.goHome() },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(Icons.Filled.Home, contentDescription = "Home")
                            }
                        }
                        Omnibox(
                            activeUrl = state.activeUrl,
                            activeTabId = state.activeTabId,
                            isBlank = state.activeIsBlank,
                            blockedCount = state.blockedCount,
                            searchSuggestionsEnabled = settings.searchSuggestions,
                            isBookmarked = state.isCurrentBookmarked,
                            onNavigate = { viewModel.navigate(it) },
                            onShieldClick = { if (!state.activeIsBlank) showShieldSheet = true },
                            onToggleBookmark = toggleBookmark,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp),
                        )
                        IconButton(
                            onClick = { viewModel.toggleTabs() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            TabCountIcon(count = state.tabs.size)
                        }
                        BrowserOverflowMenu(
                            expanded = menuExpanded,
                            onExpandChange = { menuExpanded = it },
                            isBlank = state.activeIsBlank,
                            isLoading = state.isLoading,
                            canGoForward = state.canGoForward,
                            isBookmarked = state.isCurrentBookmarked,
                            desktopMode = state.activeDesktopMode,
                            onForward = { viewModel.goForward() },
                            onReloadOrStop = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                            onBookmarkPage = toggleBookmark,
                            onShare = shareCurrentPage,
                            onNewTab = { viewModel.newTab() },
                            onFindInPage = { showFind = true },
                            onReaderMode = openReaderMode,
                            onToggleDesktopMode = toggleDesktop,
                            onOpenBookmarks = { showBookmarks = true },
                            onOpenHistory = { showHistory = true },
                            onOpenDownloads = { showDownloads = true },
                            onOpenSettings = { showSettings = true },
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .windowInsetsPadding(WindowInsets.statusBars),
                )
            }

            if (!useBottomToolbar) {
                AnimatedVisibility(
                    visible = settings.showBookmarksBar,
                    enter = expandVertically(tween(180)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
                ) {
                    BookmarksBar(
                        onOpen = { viewModel.navigate(it) },
                        refreshTrigger = bookmarksVersion,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface),
                    )
                }

                AnimatedVisibility(
                    visible = showFind && !state.activeIsBlank,
                    enter = expandVertically(tween(180)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
                ) {
                    FindBar(
                        webView = viewModel.tabManager.activeWebView,
                        onClose = { showFind = false },
                    )
                }

                AnimatedVisibility(
                    visible = state.isLoading,
                    enter = fadeIn(tween(100)),
                    exit = fadeOut(tween(220)),
                ) {
                    LinearProgressIndicator(
                        progress = { animatedProgress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ---- Middle: page or new-tab, with tab grid overlay ------------
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(
                        if (isTablet) Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                        else Modifier,
                    ),
            ) {
                if (state.activeIsBlank) {
                    NewTabPage(
                        onNavigate = { viewModel.navigate(it) },
                        blockedCount = state.blockedCount,
                        onOpenBookmarks = { showBookmarks = true },
                        onOpenHistory = { showHistory = true },
                        onOpenDownloads = { showDownloads = true },
                        onOpenSettings = { showSettings = true },
                        refreshTrigger = bookmarksVersion,
                    )
                } else {
                    WebViewContainer(
                        tabManager = viewModel.tabManager,
                        activeTabId = state.activeTabId,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = state.showTabs,
                    enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180)),
                    exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.96f, animationSpec = tween(140)),
                ) {
                    TabGrid(
                        tabs = state.tabs,
                        activeTabId = state.activeTabId,
                        onSelect = { viewModel.selectTab(it); viewModel.hideTabs() },
                        onClose = { viewModel.closeTab(it) },
                        onNewTab = { viewModel.newTab(); viewModel.hideTabs() },
                        onCloseAll = { viewModel.closeAllTabs(); viewModel.hideTabs() },
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    )
                }
            }

            // ---- Bottom chrome (Phone only) --------------------------------
            if (!isTablet) {
                if (useBottomToolbar) {
                    AnimatedVisibility(
                        visible = state.isLoading,
                        enter = fadeIn(tween(100)),
                        exit = fadeOut(tween(220)),
                    ) {
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    AnimatedVisibility(
                        visible = showFind && !state.activeIsBlank,
                        enter = expandVertically(tween(180)) + fadeIn(tween(180)),
                        exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
                    ) {
                        FindBar(
                            webView = viewModel.tabManager.activeWebView,
                            onClose = { showFind = false },
                        )
                    }

                    AnimatedVisibility(
                        visible = settings.showBookmarksBar,
                        enter = expandVertically(tween(180)) + fadeIn(tween(180)),
                        exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
                    ) {
                        BookmarksBar(
                            onOpen = { viewModel.navigate(it) },
                            refreshTrigger = bookmarksVersion,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface),
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp,
                ) {
                    Column(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        if (useBottomToolbar) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Omnibox(
                                    activeUrl = state.activeUrl,
                                    activeTabId = state.activeTabId,
                                    isBlank = state.activeIsBlank,
                                    blockedCount = state.blockedCount,
                                    searchSuggestionsEnabled = settings.searchSuggestions,
                                    isBookmarked = state.isCurrentBookmarked,
                                    onNavigate = { viewModel.navigate(it) },
                                    onShieldClick = { if (!state.activeIsBlank) showShieldSheet = true },
                                    onToggleBookmark = toggleBookmark,
                                    popupAbove = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 4.dp),
                                )
                                IconButton(
                                    onClick = { viewModel.toggleTabs() },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    TabCountIcon(count = state.tabs.size)
                                }
                                BrowserOverflowMenu(
                                    expanded = menuExpanded,
                                    onExpandChange = { menuExpanded = it },
                                    isBlank = state.activeIsBlank,
                                    isLoading = state.isLoading,
                                    canGoForward = state.canGoForward,
                                    isBookmarked = state.isCurrentBookmarked,
                                    desktopMode = state.activeDesktopMode,
                                    onForward = { viewModel.goForward() },
                                    onReloadOrStop = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                    onBookmarkPage = toggleBookmark,
                                    onShare = shareCurrentPage,
                                    onNewTab = { viewModel.newTab() },
                                    onFindInPage = { showFind = true },
                                    onReaderMode = openReaderMode,
                                    onToggleDesktopMode = toggleDesktop,
                                    onOpenBookmarks = { showBookmarks = true },
                                    onOpenHistory = { showHistory = true },
                                    onOpenDownloads = { showDownloads = true },
                                    onOpenSettings = { showSettings = true },
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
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
                            IconButton(onClick = { viewModel.goHome() }, enabled = !state.activeIsBlank) {
                                Icon(Icons.Filled.Home, contentDescription = "Home")
                            }
                            IconButton(
                                onClick = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                enabled = !state.activeIsBlank,
                            ) {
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
                }
            }
        }

        // ---- Snackbar host for instant action feedback ---------------------
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = if (isTablet) 16.dp else 64.dp),
        )

        // ---- Site Shield & Info sheet --------------------------------------
        if (showShieldSheet && !state.activeIsBlank) {
            SiteShieldSheet(
                url = state.activeUrl,
                blockedCount = state.blockedCount,
                desktopMode = state.activeDesktopMode,
                onToggleDesktopMode = toggleDesktop,
                onCopyLink = {
                    copyCurrentLink()
                    showShieldSheet = false
                },
                onShare = {
                    showShieldSheet = false
                    shareCurrentPage()
                },
                onDismiss = { showShieldSheet = false },
            )
        }

        // ---- Full-screen library layers with crisp transitions -------------
        val layerEnter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 16 }
        val layerExit = fadeOut(tween(140)) + slideOutVertically(tween(150)) { it / 16 }

        AnimatedVisibility(visible = showBookmarks, enter = layerEnter, exit = layerExit) {
            BookmarksScreen(
                onOpen = { viewModel.navigate(it); showBookmarks = false },
                onRemove = { viewModel.notifyBookmarksChanged() },
                onBack = { showBookmarks = false },
            )
        }
        AnimatedVisibility(visible = showHistory, enter = layerEnter, exit = layerExit) {
            HistoryScreen(
                onOpen = { viewModel.navigate(it); showHistory = false },
                onBack = { showHistory = false },
            )
        }
        AnimatedVisibility(visible = showDownloads, enter = layerEnter, exit = layerExit) {
            DownloadsScreen(onBack = { showDownloads = false })
        }
        AnimatedVisibility(visible = showReader && readerArticle != null, enter = layerEnter, exit = layerExit) {
            readerArticle?.let { article ->
                ReaderScreen(article = article, onBack = { showReader = false })
            }
        }
        AnimatedVisibility(visible = showSettings, enter = layerEnter, exit = layerExit) {
            SettingsScreen(onBack = { showSettings = false })
        }
    }
}

@Composable
private fun BrowserOverflowMenu(
    expanded: Boolean,
    onExpandChange: (Boolean) -> Unit,
    isBlank: Boolean,
    isLoading: Boolean,
    canGoForward: Boolean,
    isBookmarked: Boolean,
    desktopMode: Boolean,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onBookmarkPage: () -> Unit,
    onShare: () -> Unit,
    onNewTab: () -> Unit,
    onFindInPage: () -> Unit,
    onReaderMode: () -> Unit,
    onToggleDesktopMode: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Box {
        IconButton(
            onClick = { onExpandChange(true) },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More options")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandChange(false) },
            modifier = Modifier.widthIn(min = 220.dp),
        ) {
            // Chrome/Brave-style top horizontal action strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onExpandChange(false); onForward() },
                    enabled = canGoForward,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                }
                IconButton(
                    onClick = { onExpandChange(false); onBookmarkPage() },
                    enabled = !isBlank,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        if (isBookmarked) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark page",
                        tint = if (isBookmarked) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
                IconButton(
                    onClick = { onExpandChange(false); onShare() },
                    enabled = !isBlank,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = "Share")
                }
                IconButton(
                    onClick = { onExpandChange(false); onReloadOrStop() },
                    enabled = !isBlank,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        if (isLoading) Icons.Filled.Close else Icons.Filled.Refresh,
                        contentDescription = if (isLoading) "Stop" else "Reload",
                    )
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("New tab") },
                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                onClick = { onExpandChange(false); onNewTab() },
            )
            DropdownMenuItem(
                text = { Text("Bookmarks") },
                leadingIcon = { Icon(Icons.Filled.Bookmarks, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenBookmarks() },
            )
            DropdownMenuItem(
                text = { Text("History") },
                leadingIcon = { Icon(Icons.Filled.History, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenHistory() },
            )
            DropdownMenuItem(
                text = { Text("Downloads") },
                leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenDownloads() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Find in page") },
                leadingIcon = { Icon(Icons.Filled.FindInPage, contentDescription = null) },
                enabled = !isBlank,
                onClick = { onExpandChange(false); onFindInPage() },
            )
            DropdownMenuItem(
                text = { Text("Reader mode") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.ChromeReaderMode, contentDescription = null) },
                enabled = !isBlank,
                onClick = { onExpandChange(false); onReaderMode() },
            )
            DropdownMenuItem(
                text = { Text("Desktop site") },
                leadingIcon = { Icon(Icons.Filled.DesktopWindows, contentDescription = null) },
                trailingIcon = if (desktopMode) {
                    { Icon(Icons.Filled.Check, contentDescription = "Enabled", tint = MaterialTheme.colorScheme.primary) }
                } else null,
                enabled = !isBlank,
                onClick = { onExpandChange(false); onToggleDesktopMode() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Settings") },
                leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenSettings() },
            )
        }
    }
}

/** Chrome/Brave-style rounded square tab counter icon. */
@Composable
private fun TabCountIcon(count: Int) {
    val label = if (count > 99) ":D" else count.toString()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(20.dp)
            .border(
                width = 1.8.dp,
                color = MaterialTheme.colorScheme.onSurface,
                shape = RoundedCornerShape(5.dp),
            ),
    ) {
        Text(
            text = label,
            fontSize = if (count > 9) 10.sp else 11.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            lineHeight = 11.sp,
        )
    }
}
