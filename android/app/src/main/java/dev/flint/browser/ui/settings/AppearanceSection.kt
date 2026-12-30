package dev.flint.browser.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.data.ThemeMode
import dev.flint.browser.data.ToolbarPosition
import dev.flint.browser.ui.icons.FlintIcons

/**
 * Appearance: theme, Material You dynamic colour, dark web content, address-bar
 * position, tab strip, bookmarks bar, and text zoom.
 */
@Composable
fun AppearanceSection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()

    SettingsSection("Theme & Display") {
        SettingChoice(
            title = "Theme",
            subtitle = "Choose light, dark, or match system",
            currentValue = settings.themeMode,
            options = ThemeMode.entries.map { it to it.label() },
            icon = FlintIcons.Contrast,
            iconTint = AppleIconColors.Indigo,
            onSelect = { mode -> SettingsRepository.update { it.copy(themeMode = mode) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Dynamic colour",
            subtitle = "Tint Flint with your wallpaper palette",
            checked = settings.dynamicColor,
            icon = FlintIcons.Palette,
            iconTint = AppleIconColors.Purple,
            onChange = { v -> SettingsRepository.update { it.copy(dynamicColor = v) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Dark web content",
            subtitle = "Force dark mode on websites without a dark theme",
            checked = settings.darkWebContent,
            icon = FlintIcons.DarkMode,
            iconTint = AppleIconColors.Blue,
            onChange = { v -> SettingsRepository.update { it.copy(darkWebContent = v) } },
        )
    }

    SettingsSection("Layout & Bars") {
        SettingChoice(
            title = "Address bar position",
            subtitle = "Bottom is easier one-handed on phones",
            currentValue = settings.toolbarPosition,
            options = ToolbarPosition.entries.map { it to it.label() },
            icon = FlintIcons.ViewDay,
            iconTint = AppleIconColors.Blue,
            onSelect = { pos -> SettingsRepository.update { it.copy(toolbarPosition = pos) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Tab strip on top",
            subtitle = "Show browser tabs along the top of the screen",
            checked = settings.showTabStrip,
            icon = FlintIcons.Tab,
            iconTint = AppleIconColors.Green,
            onChange = { v -> SettingsRepository.update { it.copy(showTabStrip = v) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Bookmarks bar",
            subtitle = "Quick-access bookmarks strip under the toolbar",
            checked = settings.showBookmarksBar,
            icon = FlintIcons.Bookmarks,
            iconTint = AppleIconColors.Orange,
            onChange = { v -> SettingsRepository.update { it.copy(showBookmarksBar = v) } },
        )
        SettingsDivider()
        SettingSlider(
            title = "Text zoom",
            subtitle = "Scale page text without zooming the layout",
            value = settings.textZoomPercent.toFloat(),
            valueRange = 50f..200f,
            valueLabel = { "${it.toInt()}%" },
            icon = FlintIcons.FormatSize,
            iconTint = AppleIconColors.Gray,
            onChange = { v -> SettingsRepository.update { it.copy(textZoomPercent = v.toInt()) } },
        )
    }
}

private fun ThemeMode.label(): String = when (this) {
    ThemeMode.SYSTEM -> "System"
    ThemeMode.LIGHT -> "Light"
    ThemeMode.DARK -> "Dark"
}

private fun ToolbarPosition.label(): String = when (this) {
    ToolbarPosition.TOP -> "Top"
    ToolbarPosition.BOTTOM -> "Bottom"
}
