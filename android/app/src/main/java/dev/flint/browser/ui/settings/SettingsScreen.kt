package dev.flint.browser.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import dev.flint.browser.ui.icons.FlintIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.flint.browser.extensions.ExtensionRepository
import dev.flint.browser.ui.theme.TabletContentMaxWidth
import dev.flint.browser.ui.theme.rememberIsTablet

private enum class SettingsCategory(
    val title: String,
    val icon: ImageVector,
    val iconTint: Color,
    val keywords: String,
) {
    ALL(
        title = "All settings",
        icon = FlintIcons.Tune,
        iconTint = AppleIconColors.Gray,
        keywords = "",
    ),
    APPEARANCE(
        title = "Appearance",
        icon = FlintIcons.Palette,
        iconTint = AppleIconColors.Indigo,
        keywords = "theme dark light dynamic color wallpaper address bar bottom top tab strip bookmarks bar text zoom",
    ),
    SEARCH(
        title = "Search",
        icon = FlintIcons.Search,
        iconTint = AppleIconColors.Blue,
        keywords = "search engine duckduckgo startpage brave ecosia google omnibox suggestions",
    ),
    PRIVACY(
        title = "Privacy & Shield",
        icon = FlintIcons.Shield,
        iconTint = AppleIconColors.Green,
        keywords = "privacy shield adblock ad block filter https cookies do not track dnt clear history cache",
    ),
    DOWNLOADS_MEMORY(
        title = "Downloads & Memory",
        icon = FlintIcons.Memory,
        iconTint = AppleIconColors.Orange,
        keywords = "downloads save ask memory saver sleep inactive tabs ram",
    ),
    EXTENSIONS(
        title = "Extensions",
        icon = FlintIcons.Extension,
        iconTint = AppleIconColors.Teal,
        keywords = "extensions chrome crx zip userscript tampermonkey scripts manifest",
    ),
    ABOUT(
        title = "About",
        icon = FlintIcons.Info,
        iconTint = AppleIconColors.Purple,
        keywords = "about version engine rust webview flint",
    ),
}

/**
 * Modern browser Settings page:
 * - On phones: clean grouped-card stack with live search.
 * - On tablets: two-pane Master-Detail layout (category rail + grouped-card detail pane).
 */
@Composable
fun SettingsScreen(
    openExtensions: Boolean = false,
    onOpenUrl: ((String) -> Unit)? = null,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val isTablet = rememberIsTablet()
    var selectedCategory by remember(openExtensions) {
        mutableStateOf(if (openExtensions) SettingsCategory.EXTENSIONS else SettingsCategory.APPEARANCE)
    }
    var searchQuery by remember(openExtensions) {
        mutableStateOf(if (openExtensions && !isTablet) "extensions" else "")
    }

    val matchingCategories = remember(searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            null
        } else {
            SettingsCategory.entries.filter {
                it != SettingsCategory.ALL &&
                    (it.title.lowercase().contains(q) || it.keywords.contains(q))
            }
        }
    }

    if (isTablet) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            // ---- Left Master Sidebar ----
            Column(
                modifier = Modifier
                    .width(280.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    IconButton(onClick = onBack) {
                        Icon(FlintIcons.Back, contentDescription = "Back")
                    }
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }

                SettingsSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )

                Spacer(Modifier.height(10.dp))

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SettingsCategory.entries.forEach { category ->
                        val active = searchQuery.isBlank() && selectedCategory == category
                        Surface(
                            color = if (active) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    searchQuery = ""
                                    selectedCategory = category
                                },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                SettingIconBadge(icon = category.icon, tint = category.iconTint)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = category.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            VerticalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            )

            // ---- Right Detail Pane ----
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = TabletContentMaxWidth)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 16.dp),
                ) {
                    if (matchingCategories != null) {
                        if (matchingCategories.isEmpty()) {
                            EmptySearchState(searchQuery)
                        } else {
                            matchingCategories.forEach { RenderCategory(it, onOpenUrl) }
                        }
                    } else if (selectedCategory == SettingsCategory.ALL) {
                        AppearanceSection()
                        SearchSection()
                        PrivacySection()
                        DownloadsSection()
                        ExtensionsSection(
                            onOpenChromeStore = onOpenUrl?.let { open ->
                                { open(ExtensionRepository.CHROME_WEB_STORE_URL) }
                            },
                        )
                        AboutSection()
                    } else {
                        RenderCategory(selectedCategory, onOpenUrl)
                    }
                    Spacer(Modifier.height(32.dp))
                }
            }
        }
    } else {
        // ---- Phone Single-Pane Layout ----
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(FlintIcons.Back, contentDescription = "Back")
                    }
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                SettingsSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
            }

            Column(
                modifier = Modifier
                    .widthIn(max = TabletContentMaxWidth)
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp),
            ) {
                if (matchingCategories != null) {
                    if (matchingCategories.isEmpty()) {
                        EmptySearchState(searchQuery)
                    } else {
                        matchingCategories.forEach { RenderCategory(it, onOpenUrl) }
                    }
                } else {
                    AppearanceSection()
                    SearchSection()
                    PrivacySection()
                    DownloadsSection()
                    ExtensionsSection(
                        onOpenChromeStore = onOpenUrl?.let { open ->
                            { open(ExtensionRepository.CHROME_WEB_STORE_URL) }
                        },
                    )
                    AboutSection()
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
private fun RenderCategory(
    category: SettingsCategory,
    onOpenUrl: ((String) -> Unit)? = null,
) {
    when (category) {
        SettingsCategory.ALL -> {}
        SettingsCategory.APPEARANCE -> AppearanceSection()
        SettingsCategory.SEARCH -> SearchSection()
        SettingsCategory.PRIVACY -> PrivacySection()
        SettingsCategory.DOWNLOADS_MEMORY -> DownloadsSection()
        SettingsCategory.EXTENSIONS -> ExtensionsSection(
            onOpenChromeStore = onOpenUrl?.let { open ->
                { open(ExtensionRepository.CHROME_WEB_STORE_URL) }
            },
        )
        SettingsCategory.ABOUT -> AboutSection()
    }
}

@Composable
private fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Icon(
                FlintIcons.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search settings…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    FlintIcons.Close,
                    contentDescription = "Clear search",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { onQueryChange("") },
                )
            }
        }
    }
}

@Composable
private fun EmptySearchState(query: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "No settings match \"$query\"",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Try searching for theme, adblock, search, or memory.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
