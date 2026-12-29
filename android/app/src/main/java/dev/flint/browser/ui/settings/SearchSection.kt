package dev.flint.browser.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository

/**
 * Search: default search engine and omnibox suggestions toggle.
 */
@Composable
fun SearchSection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()

    SettingsSection("Search") {
        SettingChoice(
            title = "Search engine",
            subtitle = null,
            currentValue = settings.searchEngineId,
            options = listOf(
                "duckduckgo" to "DuckDuckGo",
                "startpage" to "Startpage",
                "brave" to "Brave Search",
                "ecosia" to "Ecosia",
                "google" to "Google",
            ),
            onSelect = { id -> SettingsRepository.update { it.copy(searchEngineId = id) } },
        )
        SettingToggle(
            title = "Search suggestions",
            subtitle = "Show history and bookmark matches while typing in the address bar",
            checked = settings.searchSuggestions,
            onChange = { v -> SettingsRepository.update { it.copy(searchSuggestions = v) } },
        )
    }
}
