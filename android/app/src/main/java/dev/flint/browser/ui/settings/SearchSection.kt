package dev.flint.browser.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.ui.icons.FlintIcons

/**
 * Search: default search engine and omnibox suggestions toggle.
 */
@Composable
fun SearchSection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()

    SettingsSection("Search") {
        SettingChoice(
            title = "Search engine",
            subtitle = "Used for address bar searches",
            currentValue = settings.searchEngineId,
            options = listOf(
                "duckduckgo" to "DuckDuckGo",
                "startpage" to "Startpage",
                "brave" to "Brave Search",
                "ecosia" to "Ecosia",
                "google" to "Google",
            ),
            icon = FlintIcons.Search,
            iconTint = AppleIconColors.Blue,
            onSelect = { id -> SettingsRepository.update { it.copy(searchEngineId = id) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Omnibox suggestions",
            subtitle = "Show history and bookmark matches while typing",
            checked = settings.searchSuggestions,
            icon = FlintIcons.AutoAwesome,
            iconTint = AppleIconColors.Purple,
            onChange = { v -> SettingsRepository.update { it.copy(searchSuggestions = v) } },
        )
    }
}
