package dev.flint.browser.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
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
            subtitle = "Used for address bar searches",
            currentValue = settings.searchEngineId,
            options = listOf(
                "duckduckgo" to "DuckDuckGo",
                "startpage" to "Startpage",
                "brave" to "Brave Search",
                "ecosia" to "Ecosia",
                "google" to "Google",
            ),
            icon = Icons.Rounded.Search,
            iconTint = Color(0xFF0A84FF),
            onSelect = { id -> SettingsRepository.update { it.copy(searchEngineId = id) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Omnibox suggestions",
            subtitle = "Show history and bookmark matches while typing",
            checked = settings.searchSuggestions,
            icon = Icons.Rounded.AutoAwesome,
            iconTint = Color(0xFFAF52DE),
            onChange = { v -> SettingsRepository.update { it.copy(searchSuggestions = v) } },
        )
    }
}
