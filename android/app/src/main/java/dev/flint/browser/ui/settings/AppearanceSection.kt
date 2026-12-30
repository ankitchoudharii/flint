package dev.flint.browser.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.ViewDay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.data.ThemeMode
import dev.flint.browser.data.ToolbarPosition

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
            icon = Icons.Rounded.Contrast,
            iconTint = Color(0xFF5E5CE6),
            onSelect = { mode -> SettingsRepository.update { it.copy(themeMode = mode) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Dynamic colour",
            subtitle = "Tint Flint with your wallpaper palette",
            checked = settings.dynamicColor,
            icon = Icons.Rounded.Palette,
            iconTint = Color(0xFFAF52DE),
            onChange = { v -> SettingsRepository.update { it.copy(dynamicColor = v) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Dark web content",
            subtitle = "Force dark mode on websites without a dark theme",
            checked = settings.darkWebContent,
            icon = Icons.Rounded.DarkMode,
            iconTint = Color(0xFF0A84FF),
            onChange = { v -> SettingsRepository.update { it.copy(darkWebContent = v) } },
        )
    }

    SettingsSection("Layout & Bars") {
        SettingChoice(
            title = "Address bar position",
            subtitle = "Bottom is easier one-handed on phones",
            currentValue = settings.toolbarPosition,
            options = ToolbarPosition.entries.map { it to it.label() },
            icon = Icons.Rounded.ViewDay,
            iconTint = Color(0xFF0A84FF),
            onSelect = { pos -> SettingsRepository.update { it.copy(toolbarPosition = pos) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Tab strip on top",
            subtitle = "Show browser tabs along the top of the screen",
            checked = settings.showTabStrip,
            icon = Icons.Rounded.Tab,
            iconTint = Color(0xFF30D158),
            onChange = { v -> SettingsRepository.update { it.copy(showTabStrip = v) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Bookmarks bar",
            subtitle = "Quick-access bookmarks strip under the toolbar",
            checked = settings.showBookmarksBar,
            icon = Icons.Rounded.Bookmarks,
            iconTint = Color(0xFFFF9F0A),
            onChange = { v -> SettingsRepository.update { it.copy(showBookmarksBar = v) } },
        )
        SettingsDivider()
        SettingSlider(
            title = "Text zoom",
            subtitle = "Scale page text without zooming the layout",
            value = settings.textZoomPercent.toFloat(),
            valueRange = 50f..200f,
            valueLabel = { "${it.toInt()}%" },
            icon = Icons.Rounded.FormatSize,
            iconTint = Color(0xFF64748B),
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
