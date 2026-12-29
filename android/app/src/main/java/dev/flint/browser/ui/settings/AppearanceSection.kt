package dev.flint.browser.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.data.ThemeMode
import dev.flint.browser.data.ToolbarPosition

/**
 * Appearance: theme, Material You dynamic colour, dark web content, address-bar
 * position, bookmarks bar, and text zoom. Every row writes straight through to
 * [SettingsRepository], so changes apply live (the theme re-composes at the root).
 */
@Composable
fun AppearanceSection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()

    SettingsSection("Appearance") {
        SettingChoice(
            title = "Theme",
            subtitle = null,
            currentValue = settings.themeMode,
            options = ThemeMode.entries.map { it to it.label() },
            onSelect = { mode -> SettingsRepository.update { it.copy(themeMode = mode) } },
        )
        SettingToggle(
            title = "Dynamic colour",
            subtitle = "Material You — tint Flint with your wallpaper",
            checked = settings.dynamicColor,
            onChange = { v -> SettingsRepository.update { it.copy(dynamicColor = v) } },
        )
        SettingToggle(
            title = "Dark web content",
            subtitle = "Force a dark theme on sites without one (may look odd on some pages)",
            checked = settings.darkWebContent,
            onChange = { v -> SettingsRepository.update { it.copy(darkWebContent = v) } },
        )

        SettingChoice(
            title = "Address bar position",
            subtitle = "Bottom is easier one-handed on big phones",
            currentValue = settings.toolbarPosition,
            options = ToolbarPosition.entries.map { it to it.label() },
            onSelect = { pos -> SettingsRepository.update { it.copy(toolbarPosition = pos) } },
        )
        SettingToggle(
            title = "Tab strip on top",
            subtitle = "Show Chromium-style tabs at the top of the screen",
            checked = settings.showTabStrip,
            onChange = { v -> SettingsRepository.update { it.copy(showTabStrip = v) } },
        )
        SettingToggle(
            title = "Bookmarks bar",
            subtitle = "Show your bookmarks under the address bar",
            checked = settings.showBookmarksBar,
            onChange = { v -> SettingsRepository.update { it.copy(showBookmarksBar = v) } },
        )

        SettingSlider(
            title = "Text zoom",
            subtitle = "Make page text larger without zooming the layout",
            value = settings.textZoomPercent.toFloat(),
            valueRange = 50f..200f,
            valueLabel = { "${it.toInt()}%" },
            onChange = { v -> SettingsRepository.update { it.copy(textZoomPercent = v.toInt()) } },
        )
    }
}

private fun ThemeMode.label(): String = when (this) {
    ThemeMode.SYSTEM -> "System default"
    ThemeMode.LIGHT -> "Light"
    ThemeMode.DARK -> "Dark"
}

private fun ToolbarPosition.label(): String = when (this) {
    ToolbarPosition.TOP -> "Top"
    ToolbarPosition.BOTTOM -> "Bottom"
}