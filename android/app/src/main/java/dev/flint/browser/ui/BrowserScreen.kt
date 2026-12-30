package dev.flint.browser.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.flint.browser.ui.icons.FlintIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.data.ToolbarPosition
import dev.flint.browser.extensions.ExtensionRepository
import dev.flint.browser.web.DownloadCoordinator
import dev.flint.browser.ui.components.BookmarksBar
import dev.flint.browser.ui.components.FindBar
import dev.flint.browser.ui.components.MediaDownloaderPopup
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
import dev.flint.browser.web.DetectedMedia
import dev.flint.browser.web.MediaSniffer
import dev.flint.browser.web.ReaderArticle
import dev.flint.browser.web.ReaderMode
import dev.flint.browser.web.UrlUtils
import kotlinx.coroutines.launch

/**
 * Brave/Chrome-inspired adaptive browser UI for phones (top or bottom toolbar)
 * and tablets (tab strip + unified top toolbar).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(viewModel: BrowserViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val bookmarksVersion by viewModel.bookmarksVersion.collectAsStateWithLifecycle()
    val sslChallenge by viewModel.sslChallenge.collectAsStateWithLifecycle()
    val contextMenuTarget by viewModel.contextMenuTarget.collectAsStateWithLifecycle()
    val fullscreenSession by viewModel.fullscreenSession.collectAsStateWithLifecycle()
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()
    val siteZooms by SettingsRepository.siteZooms.collectAsStateWithLifecycle()
    val activeHost = remember(state.activeUrl) {
        runCatching { Uri.parse(state.activeUrl).host?.trim()?.lowercase() }.getOrNull().orEmpty()
    }
    val currentSiteZoom = if (activeHost.isNotBlank()) {
        siteZooms[activeHost] ?: settings.textZoomPercent
    } else {
        settings.textZoomPercent
    }
    val hasCustomSiteZoom = activeHost.isNotBlank() && siteZooms.containsKey(activeHost)
    val isTablet = rememberIsTablet()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }

    // Apply live-changeable settings (zoom, dark content, cookies, sleep timeout) to all open tabs.
    LaunchedEffect(settings) {
        viewModel.applySettings(settings)
    }

    // Wire <input type="file"> chooser for WebView.
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        pendingFileCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        pendingFileCallback = null
    }
    DisposableEffect(viewModel, fileChooserLauncher) {
        viewModel.fileChooserLauncher = { callback, params ->
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = callback
            val types = params.acceptTypes?.filter { it.isNotBlank() }?.toTypedArray()
            runCatching {
                fileChooserLauncher.launch(if (types.isNullOrEmpty()) arrayOf("*/*") else types)
                true
            }.getOrElse {
                pendingFileCallback = null
                false
            }
        }
        onDispose { viewModel.fileChooserLauncher = null }
    }

    var showSettings by remember { mutableStateOf(false) }
    var openExtensionsSettings by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showReader by remember { mutableStateOf(false) }
    var showShieldSheet by remember { mutableStateOf(false) }
    var showMediaSheet by remember { mutableStateOf(false) }
    var detectedMedia by remember { mutableStateOf<List<DetectedMedia>>(emptyList()) }
    var privateUnlocked by remember { mutableStateOf(false) }
    var pendingPrivateAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var readerArticle by remember { mutableStateOf<ReaderArticle?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val deviceAuthLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            privateUnlocked = true
            pendingPrivateAction?.invoke()
        }
        pendingPrivateAction = null
    }

    val runWithPrivateAuth: (() -> Unit) -> Unit = { action ->
        if (!settings.lockPrivateTabs || privateUnlocked) {
            action()
        } else {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            @Suppress("DEPRECATION")
            val intent = if (km?.isDeviceSecure == true) {
                km.createConfirmDeviceCredentialIntent(
                    "Unlock Private Tabs",
                    "Verify your identity to access private browsing",
                )
            } else null
            if (intent != null) {
                pendingPrivateAction = action
                deviceAuthLauncher.launch(intent)
            } else {
                action()
            }
        }
    }

    val useBottomToolbar = !isTablet && settings.toolbarPosition == ToolbarPosition.BOTTOM

    BackHandler(
        enabled = fullscreenSession != null || sslChallenge != null || contextMenuTarget != null ||
            showShieldSheet || showMediaSheet || showSettings || showReader || showBookmarks || showHistory ||
            showDownloads || showFind || state.showTabs || state.canGoBack,
    ) {
        when {
            fullscreenSession != null -> viewModel.exitFullscreen()
            sslChallenge != null -> viewModel.resolveSslChallenge(proceed = false)
            contextMenuTarget != null -> viewModel.dismissContextMenu()
            showShieldSheet -> showShieldSheet = false
            showMediaSheet -> showMediaSheet = false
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

    DisposableEffect(viewModel) {
        viewModel.onDownloadFeedback = { msg -> notify(msg) }
        onDispose { viewModel.onDownloadFeedback = null }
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

    val openMediaSniffer: () -> Unit = {
        val wv = viewModel.tabManager.activeWebView
        if (wv != null) {
            scope.launch {
                detectedMedia = MediaSniffer.extract(wv)
                showMediaSheet = true
            }
        }
    }

    val toggleDarkWeb: () -> Unit = {
        val next = !settings.darkWebContent
        SettingsRepository.update { it.copy(darkWebContent = next) }
        notify(if (next) "Dark web content enabled" else "Dark web content disabled")
    }

    val animatedProgress by animateFloatAsState(
        targetValue = (state.progress.coerceIn(0, 100)) / 100f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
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
                                Icon(FlintIcons.Back, contentDescription = "Back")
                            }
                            IconButton(
                                onClick = { viewModel.goForward() },
                                enabled = state.canGoForward,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(FlintIcons.Forward, contentDescription = "Forward")
                            }
                            IconButton(
                                onClick = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                enabled = !state.activeIsBlank,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    if (state.isLoading) FlintIcons.Close else FlintIcons.Refresh,
                                    contentDescription = if (state.isLoading) "Stop" else "Reload",
                                )
                            }
                            IconButton(
                                onClick = { viewModel.goHome() },
                                enabled = !state.activeIsBlank,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(FlintIcons.Home, contentDescription = "Home")
                            }
                            Spacer(Modifier.size(4.dp))
                            Omnibox(
                                activeUrl = state.activeUrl,
                                activeTabId = state.activeTabId,
                                isBlank = state.activeIsBlank,
                                isPrivate = state.activeIsPrivate,
                                searchSuggestionsEnabled = settings.searchSuggestions,
                                searchTemplate = UrlUtils.searchTemplateFor(settings.searchEngineId),
                                isBookmarked = state.isCurrentBookmarked,
                                onNavigate = { viewModel.navigate(it) },
                                onSiteInfoClick = { if (!state.activeIsBlank) showShieldSheet = true },
                                onToggleBookmark = toggleBookmark,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.size(4.dp))
                            IconButton(
                                onClick = { viewModel.newTab() },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(FlintIcons.Add, contentDescription = "New tab")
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
                                darkWebContent = settings.darkWebContent,
                                activeHost = activeHost,
                                siteZoomPercent = currentSiteZoom,
                                hasCustomSiteZoom = hasCustomSiteZoom,
                                onSiteZoomChange = { pct ->
                                    if (activeHost.isNotBlank()) viewModel.setSiteZoom(activeHost, pct)
                                },
                                onForward = { viewModel.goForward() },
                                onReloadOrStop = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                onBookmarkPage = toggleBookmark,
                                onNewTab = { viewModel.newTab() },
                                onNewPrivateTab = { runWithPrivateAuth { viewModel.newPrivateTab() } },
                                onFindInPage = { showFind = true },
                                onReaderMode = openReaderMode,
                                onMediaSniffer = openMediaSniffer,
                                onToggleDesktopMode = toggleDesktop,
                                onToggleDarkWeb = toggleDarkWeb,
                                onOpenBookmarks = { showBookmarks = true },
                                onOpenHistory = { showHistory = true },
                                onOpenDownloads = { showDownloads = true },
                                onOpenExtensions = { openExtensionsSettings = true; showSettings = true },
                                onOpenSettings = { openExtensionsSettings = false; showSettings = true },
                            )
                        }
                    }
                }
            } else if (!useBottomToolbar) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (settings.showTabStrip) MaterialTheme.colorScheme.surfaceContainerHighest
                                else MaterialTheme.colorScheme.surface,
                            )
                            .windowInsetsPadding(WindowInsets.statusBars),
                    ) {
                        if (settings.showTabStrip) {
                            TabletTabStrip(
                                tabs = state.tabs,
                                activeTabId = state.activeTabId,
                                onSelect = { viewModel.selectTab(it) },
                                onClose = { viewModel.closeTab(it) },
                                onNewTab = { viewModel.newTab() },
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                        if (!state.activeIsBlank) {
                            IconButton(
                                onClick = { viewModel.goHome() },
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(FlintIcons.Home, contentDescription = "Home")
                            }
                        }
                        Omnibox(
                            activeUrl = state.activeUrl,
                            activeTabId = state.activeTabId,
                            isBlank = state.activeIsBlank,
                            isPrivate = state.activeIsPrivate,
                            searchSuggestionsEnabled = settings.searchSuggestions,
                            searchTemplate = UrlUtils.searchTemplateFor(settings.searchEngineId),
                            isBookmarked = state.isCurrentBookmarked,
                            onNavigate = { viewModel.navigate(it) },
                            onSiteInfoClick = { if (!state.activeIsBlank) showShieldSheet = true },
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
                            darkWebContent = settings.darkWebContent,
                            activeHost = activeHost,
                            siteZoomPercent = currentSiteZoom,
                            hasCustomSiteZoom = hasCustomSiteZoom,
                            onSiteZoomChange = { pct ->
                                if (activeHost.isNotBlank()) viewModel.setSiteZoom(activeHost, pct)
                            },
                            onForward = { viewModel.goForward() },
                            onReloadOrStop = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                            onBookmarkPage = toggleBookmark,
                            onNewTab = { viewModel.newTab() },
                            onNewPrivateTab = { runWithPrivateAuth { viewModel.newPrivateTab() } },
                            onFindInPage = { showFind = true },
                            onReaderMode = openReaderMode,
                            onMediaSniffer = openMediaSniffer,
                            onToggleDesktopMode = toggleDesktop,
                            onToggleDarkWeb = toggleDarkWeb,
                            onOpenBookmarks = { showBookmarks = true },
                            onOpenHistory = { showHistory = true },
                            onOpenDownloads = { showDownloads = true },
                            onOpenExtensions = { openExtensionsSettings = true; showSettings = true },
                            onOpenSettings = { openExtensionsSettings = false; showSettings = true },
                        )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (settings.showTabStrip) MaterialTheme.colorScheme.surfaceContainerHighest
                            else MaterialTheme.colorScheme.surface,
                        )
                        .windowInsetsPadding(WindowInsets.statusBars),
                ) {
                    if (settings.showTabStrip) {
                        TabletTabStrip(
                            tabs = state.tabs,
                            activeTabId = state.activeTabId,
                            onSelect = { viewModel.selectTab(it) },
                            onClose = { viewModel.closeTab(it) },
                            onNewTab = { viewModel.newTab() },
                        )
                    }
                }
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
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                    )
                }
            }

            // ---- Chrome Web Store 1-tap install banner --------------------
            val chromeStoreId = remember(state.activeUrl, state.activeIsBlank) {
                if (state.activeIsBlank) null else ExtensionRepository.extractChromeStoreId(state.activeUrl)
            }
            val installedExtensions by ExtensionRepository.extensions.collectAsStateWithLifecycle()
            val isStoreExtInstalled = remember(chromeStoreId, installedExtensions) {
                chromeStoreId != null && installedExtensions.any { it.storeId.equals(chromeStoreId, ignoreCase = true) }
            }
            var installingStoreExt by remember { mutableStateOf(false) }

            AnimatedVisibility(
                visible = chromeStoreId != null && !state.showTabs,
                enter = expandVertically(tween(180)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(150)) + fadeOut(tween(150)),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = FlintIcons.Extension,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = if (isStoreExtInstalled) "Extension installed in Flint" else "Chrome Web Store extension",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        androidx.compose.material3.Button(
                            onClick = {
                                val id = chromeStoreId ?: return@Button
                                if (installingStoreExt) return@Button
                                installingStoreExt = true
                                scope.launch {
                                    val res = ExtensionRepository.installFromChromeWebStore(id)
                                    installingStoreExt = false
                                    val msg = res.fold(
                                        onSuccess = { ext ->
                                            if (ext.contentScripts.isEmpty()) {
                                                "Installed \"${ext.name}\" (0 content rules — popup/background-only)"
                                            } else {
                                                "Installed \"${ext.name}\" (${ext.contentScripts.size} rule(s))"
                                            }
                                        },
                                        onFailure = { err ->
                                            err.message ?: "Failed to install extension"
                                        },
                                    )
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            enabled = !installingStoreExt,
                        ) {
                            Text(
                                when {
                                    installingStoreExt -> "Installing..."
                                    isStoreExtInstalled -> "Reinstall"
                                    else -> "Add to Flint"
                                },
                            )
                        }
                    }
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
                        isPrivate = state.activeIsPrivate,
                        onOpenBookmarks = { showBookmarks = true },
                        onOpenHistory = { showHistory = true },
                        onOpenDownloads = { showDownloads = true },
                        onOpenSettings = { openExtensionsSettings = false; showSettings = true },
                        refreshTrigger = bookmarksVersion,
                    )
                } else {
                    PullToRefreshBox(
                        isRefreshing = state.isLoading && state.progress < 30,
                        onRefresh = { viewModel.reload() },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        WebViewContainer(
                            tabManager = viewModel.tabManager,
                            activeTabId = state.activeTabId,
                            modifier = Modifier.fillMaxSize(),
                        )
                        val err = state.activeError
                        if (err != null) {
                            PageErrorOverlay(
                                url = state.activeUrl,
                                description = err,
                                onRetry = { viewModel.reload() },
                                onGoHome = { viewModel.goHome() },
                            )
                        }
                    }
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
                        onNewTab = { isPriv -> viewModel.newTab(isPrivate = isPriv); viewModel.hideTabs() },
                        onCloseAll = { privOnly -> viewModel.closeAllTabs(privOnly); viewModel.hideTabs() },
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
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.5.dp),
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
                                    isPrivate = state.activeIsPrivate,
                                    searchSuggestionsEnabled = settings.searchSuggestions,
                                    searchTemplate = UrlUtils.searchTemplateFor(settings.searchEngineId),
                                    isBookmarked = state.isCurrentBookmarked,
                                    onNavigate = { viewModel.navigate(it) },
                                    onSiteInfoClick = { if (!state.activeIsBlank) showShieldSheet = true },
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
                                    darkWebContent = settings.darkWebContent,
                                    activeHost = activeHost,
                                    siteZoomPercent = currentSiteZoom,
                                    hasCustomSiteZoom = hasCustomSiteZoom,
                                    onSiteZoomChange = { pct ->
                                        if (activeHost.isNotBlank()) viewModel.setSiteZoom(activeHost, pct)
                                    },
                                    onForward = { viewModel.goForward() },
                                    onReloadOrStop = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                    onBookmarkPage = toggleBookmark,
                                    onNewTab = { viewModel.newTab() },
                                    onNewPrivateTab = { runWithPrivateAuth { viewModel.newPrivateTab() } },
                                    onFindInPage = { showFind = true },
                                    onReaderMode = openReaderMode,
                                    onMediaSniffer = openMediaSniffer,
                                    onToggleDesktopMode = toggleDesktop,
                                    onToggleDarkWeb = toggleDarkWeb,
                                    onOpenBookmarks = { showBookmarks = true },
                                    onOpenHistory = { showHistory = true },
                                    onOpenDownloads = { showDownloads = true },
                                    onOpenExtensions = { openExtensionsSettings = true; showSettings = true },
                                    onOpenSettings = { openExtensionsSettings = false; showSettings = true },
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
                                Icon(FlintIcons.Back, contentDescription = "Back")
                            }
                            IconButton(onClick = { viewModel.goForward() }, enabled = state.canGoForward) {
                                Icon(FlintIcons.Forward, contentDescription = "Forward")
                            }
                            IconButton(onClick = { viewModel.goHome() }, enabled = !state.activeIsBlank) {
                                Icon(FlintIcons.Home, contentDescription = "Home")
                            }
                            IconButton(
                                onClick = { if (state.isLoading) viewModel.stopLoading() else viewModel.reload() },
                                enabled = !state.activeIsBlank,
                            ) {
                                Icon(
                                    if (state.isLoading) FlintIcons.Close else FlintIcons.Refresh,
                                    contentDescription = if (state.isLoading) "Stop" else "Reload",
                                )
                            }
                            IconButton(onClick = { viewModel.newTab() }) {
                                Icon(FlintIcons.Add, contentDescription = "New tab")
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
                httpsOnly = settings.httpsOnly,
                blockThirdPartyCookies = settings.blockThirdPartyCookies,
                onToggleDesktopMode = toggleDesktop,
                onShieldsToggled = { viewModel.reload() },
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

        // ---- SSL Certificate Warning ---------------------------------------
        sslChallenge?.let { challenge ->
            AlertDialog(
                onDismissRequest = { viewModel.resolveSslChallenge(proceed = false) },
                icon = { Icon(FlintIcons.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                title = { Text("Your connection is not private") },
                text = {
                    Text("Attackers might be trying to steal your information from ${challenge.host}. Proceed only if you trust this site.")
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.resolveSslChallenge(proceed = true) }) {
                        Text("Proceed anyway", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    Button(onClick = { viewModel.resolveSslChallenge(proceed = false) }) {
                        Text("Back to safety")
                    }
                },
            )
        }

        // ---- Long-press Link / Image Context Menu --------------------------
        contextMenuTarget?.let { target ->
            val primaryUrl = target.linkUrl ?: target.imageUrl.orEmpty()
            AlertDialog(
                onDismissRequest = { viewModel.dismissContextMenu() },
                title = {
                    Text(
                        text = UrlUtils.displayHost(primaryUrl).ifBlank { "Link options" },
                        maxLines = 1,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (target.linkUrl != null) {
                            TextButton(
                                onClick = {
                                    viewModel.newTab(url = target.linkUrl, isPrivate = state.activeIsPrivate)
                                    viewModel.dismissContextMenu()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Open in new tab", modifier = Modifier.fillMaxWidth()) }
                            TextButton(
                                onClick = {
                                    viewModel.newPrivateTab(url = target.linkUrl)
                                    viewModel.dismissContextMenu()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Open in private tab", modifier = Modifier.fillMaxWidth()) }
                            TextButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(target.linkUrl))
                                    notify("Link copied")
                                    viewModel.dismissContextMenu()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Copy link address", modifier = Modifier.fillMaxWidth()) }
                        }
                        val downloadable = target.imageUrl ?: target.linkUrl
                        if (downloadable != null) {
                            TextButton(
                                onClick = {
                                    val name = DownloadCoordinator.fileNameFromUrl(downloadable)
                                    DownloadCoordinator.start(downloadable, name)
                                    notify("Download started")
                                    viewModel.dismissContextMenu()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    if (target.imageUrl != null) "Save image" else "Download link",
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.dismissContextMenu() }) { Text("Close") }
                },
            )
        }

        // ---- Fullscreen Video Overlay --------------------------------------
        fullscreenSession?.let { fs ->
            AndroidView(
                factory = {
                    (fs.view.parent as? ViewGroup)?.removeView(fs.view)
                    fs.view
                },
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            )
        }

        // ---- Full-screen library layers with smooth iOS-style push transitions
        val layerEnter = fadeIn(tween(220, easing = FastOutSlowInEasing)) +
            slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { it / 5 }
        val layerExit = fadeOut(tween(180)) +
            slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 5 }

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
        if (isTablet) {
            AnimatedVisibility(
                visible = showDownloads,
                enter = fadeIn(tween(180)) + scaleIn(
                    initialScale = 0.94f,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                ),
                exit = fadeOut(tween(150)) + scaleOut(
                    targetScale = 0.96f,
                    animationSpec = tween(150),
                ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.42f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { showDownloads = false },
                        )
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 24.dp,
                        border = BorderStroke(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier
                            .widthIn(max = 580.dp)
                            .fillMaxWidth(0.86f)
                            .heightIn(min = 380.dp, max = 660.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        DownloadsScreen(
                            onBack = { showDownloads = false },
                            isPopup = true,
                        )
                    }
                }
            }
        } else {
            AnimatedVisibility(visible = showDownloads, enter = layerEnter, exit = layerExit) {
                DownloadsScreen(onBack = { showDownloads = false })
            }
        }
        AnimatedVisibility(visible = showReader && readerArticle != null, enter = layerEnter, exit = layerExit) {
            readerArticle?.let { article ->
                ReaderScreen(article = article, onBack = { showReader = false })
            }
        }
        AnimatedVisibility(
            visible = showMediaSheet,
            enter = fadeIn(tween(180)) + scaleIn(
                initialScale = 0.94f,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
            ),
            exit = fadeOut(tween(150)) + scaleOut(
                targetScale = 0.96f,
                animationSpec = tween(150),
            ),
        ) {
            MediaDownloaderPopup(
                media = detectedMedia,
                onDownload = { item ->
                    val name = DownloadCoordinator.fileNameFromUrl(item.url)
                    val cookie = runCatching { CookieManager.getInstance().getCookie(item.url) }.getOrNull()
                    DownloadCoordinator.start(item.url, name, cookie)
                    showMediaSheet = false
                    notify("Downloading $name")
                },
                onCopyUrl = { url ->
                    clipboard.setText(AnnotatedString(url))
                    notify("Media URL copied")
                },
                onDismiss = { showMediaSheet = false },
            )
        }

        AnimatedVisibility(visible = showSettings, enter = layerEnter, exit = layerExit) {
            SettingsScreen(
                openExtensions = openExtensionsSettings,
                onOpenUrl = { url ->
                    showSettings = false
                    viewModel.newTab(url)
                },
                onBack = { showSettings = false },
            )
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
    darkWebContent: Boolean,
    activeHost: String,
    siteZoomPercent: Int,
    hasCustomSiteZoom: Boolean,
    onSiteZoomChange: (Int?) -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onBookmarkPage: () -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onFindInPage: () -> Unit,
    onReaderMode: () -> Unit,
    onMediaSniffer: () -> Unit,
    onToggleDesktopMode: () -> Unit,
    onToggleDarkWeb: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenExtensions: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Box {
        IconButton(
            onClick = { onExpandChange(true) },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(FlintIcons.MoreHoriz, contentDescription = "More options")
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandChange(false) },
            shape = RoundedCornerShape(18.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.widthIn(min = 224.dp),
        ) {
            // Chrome/Quetta-style top horizontal quick-action strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    IconButton(
                        onClick = { onExpandChange(false); onForward() },
                        enabled = canGoForward,
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                    ) {
                        Icon(FlintIcons.Forward, contentDescription = "Forward", modifier = Modifier.size(19.dp))
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    IconButton(
                        onClick = { onExpandChange(false); onBookmarkPage() },
                        enabled = !isBlank,
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                    ) {
                        Icon(
                            if (isBookmarked) FlintIcons.Star else FlintIcons.StarOutline,
                            contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark page",
                            tint = if (isBookmarked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    IconButton(
                        onClick = { onExpandChange(false); onNewTab() },
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                    ) {
                        Icon(FlintIcons.Add, contentDescription = "New tab", modifier = Modifier.size(19.dp))
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    IconButton(
                        onClick = { onExpandChange(false); onReloadOrStop() },
                        enabled = !isBlank,
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                    ) {
                        Icon(
                            if (isLoading) FlintIcons.Close else FlintIcons.Refresh,
                            contentDescription = if (isLoading) "Stop" else "Reload",
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("New tab") },
                leadingIcon = { Icon(FlintIcons.Add, contentDescription = null) },
                onClick = { onExpandChange(false); onNewTab() },
            )
            DropdownMenuItem(
                text = { Text("New private tab") },
                leadingIcon = { Icon(FlintIcons.VisibilityOff, contentDescription = null) },
                onClick = { onExpandChange(false); onNewPrivateTab() },
            )
            DropdownMenuItem(
                text = { Text("Bookmarks") },
                leadingIcon = { Icon(FlintIcons.Bookmarks, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenBookmarks() },
            )
            DropdownMenuItem(
                text = { Text("History") },
                leadingIcon = { Icon(FlintIcons.History, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenHistory() },
            )
            DropdownMenuItem(
                text = { Text("Downloads") },
                leadingIcon = { Icon(FlintIcons.Download, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenDownloads() },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Find in page") },
                leadingIcon = { Icon(FlintIcons.FindInPage, contentDescription = null) },
                enabled = !isBlank,
                onClick = { onExpandChange(false); onFindInPage() },
            )
            DropdownMenuItem(
                text = { Text("Reader mode") },
                leadingIcon = { Icon(FlintIcons.ReaderMode, contentDescription = null) },
                enabled = !isBlank,
                onClick = { onExpandChange(false); onReaderMode() },
            )
            DropdownMenuItem(
                text = { Text("Media & Video") },
                leadingIcon = { Icon(FlintIcons.VideoLibrary, contentDescription = null) },
                enabled = !isBlank,
                onClick = { onExpandChange(false); onMediaSniffer() },
            )
            DropdownMenuItem(
                text = { Text("Desktop site") },
                leadingIcon = { Icon(FlintIcons.DesktopWindows, contentDescription = null) },
                trailingIcon = if (desktopMode) {
                    { Icon(FlintIcons.Check, contentDescription = "Enabled", tint = MaterialTheme.colorScheme.primary) }
                } else null,
                enabled = !isBlank,
                onClick = { onExpandChange(false); onToggleDesktopMode() },
            )
            DropdownMenuItem(
                text = { Text("Dark web") },
                leadingIcon = { Icon(FlintIcons.DarkMode, contentDescription = null) },
                trailingIcon = if (darkWebContent) {
                    { Icon(FlintIcons.Check, contentDescription = "Enabled", tint = MaterialTheme.colorScheme.primary) }
                } else null,
                onClick = { onExpandChange(false); onToggleDarkWeb() },
            )
            if (!isBlank && activeHost.isNotBlank()) {
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = FlintIcons.ZoomIn,
                            contentDescription = null,
                            tint = if (hasCustomSiteZoom) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Column {
                            Text(
                                text = "Site zoom",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = activeHost.removePrefix("www."),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(
                            onClick = { onSiteZoomChange((siteZoomPercent - 10).coerceAtLeast(50)) },
                            enabled = siteZoomPercent > 50,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(FlintIcons.Remove, contentDescription = "Zoom out", modifier = Modifier.size(18.dp))
                        }
                        Surface(
                            color = if (hasCustomSiteZoom) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = hasCustomSiteZoom) { onSiteZoomChange(null) },
                        ) {
                            Text(
                                text = "${siteZoomPercent}%",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (hasCustomSiteZoom) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        IconButton(
                            onClick = { onSiteZoomChange((siteZoomPercent + 10).coerceAtMost(250)) },
                            enabled = siteZoomPercent < 250,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(FlintIcons.Add, contentDescription = "Zoom in", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Extensions") },
                leadingIcon = { Icon(FlintIcons.Extension, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenExtensions() },
            )
            DropdownMenuItem(
                text = { Text("Settings") },
                leadingIcon = { Icon(FlintIcons.Settings, contentDescription = null) },
                onClick = { onExpandChange(false); onOpenSettings() },
            )
        }
    }
}

/** Brave-style error page overlay when main-frame navigation fails. */
@Composable
private fun PageErrorOverlay(
    url: String,
    description: String,
    onRetry: () -> Unit,
    onGoHome: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = FlintIcons.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.size(16.dp))
        Text(
            text = "This site can’t be reached",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = "${UrlUtils.displayHost(url).ifBlank { url }} — $description",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onGoHome) { Text("Home") }
            Button(onClick = onRetry) { Text("Retry") }
        }
    }
}

/** Brave-style Shields button with signature orange shield and blocked-count badge. */
@Composable
private fun BraveShieldsButton(
    blockedCount: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Icon(
            imageVector = FlintIcons.Shield,
            contentDescription = if (blockedCount > 0) "Shields ($blockedCount blocked)" else "Flint Shields",
            tint = if (enabled) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(21.dp),
        )
        if (enabled && blockedCount > 0) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-2).dp, y = 4.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(50))
                    .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
                    .padding(horizontal = 3.5.dp, vertical = 0.5.dp),
            ) {
                Text(
                    text = if (blockedCount > 99) "99+" else blockedCount.toString(),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    lineHeight = 9.sp,
                )
            }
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
