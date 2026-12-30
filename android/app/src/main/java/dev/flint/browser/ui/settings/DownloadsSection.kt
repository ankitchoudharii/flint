package dev.flint.browser.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository

/**
 * Downloads & memory: download prompt preference and background tab sleep timeout.
 */
@Composable
fun DownloadsSection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()

    SettingsSection("Downloads & Memory") {
        SettingToggle(
            title = "Ask where to save files",
            subtitle = "Prompt before starting a download",
            checked = settings.askWhereToSave,
            icon = Icons.Rounded.FolderOpen,
            iconTint = Color(0xFF0A84FF),
            onChange = { v -> SettingsRepository.update { it.copy(askWhereToSave = v) } },
        )
        SettingsDivider()
        SettingChoice(
            title = "Memory Saver (sleep tabs)",
            subtitle = "Reclaim RAM by suspending inactive background tabs",
            currentValue = settings.memorySleepAfterMs,
            options = listOf(
                0L to "Never",
                60_000L to "1 minute",
                300_000L to "5 minutes",
                900_000L to "15 minutes",
                1_800_000L to "30 minutes",
            ),
            icon = Icons.Rounded.Memory,
            iconTint = Color(0xFF30D158),
            onSelect = { ms -> SettingsRepository.update { it.copy(memorySleepAfterMs = ms) } },
        )
    }
}
