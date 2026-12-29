package dev.flint.browser.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository

/**
 * Downloads & tabs: download prompt preference and background tab sleep timeout.
 */
@Composable
fun DownloadsSection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()

    SettingsSection("Downloads & tabs") {
        SettingToggle(
            title = "Ask where to save files",
            subtitle = "Prompt before starting a download",
            checked = settings.askWhereToSave,
            onChange = { v -> SettingsRepository.update { it.copy(askWhereToSave = v) } },
        )
        SettingChoice(
            title = "Sleep inactive tabs",
            subtitle = "Free memory by putting background tabs to sleep",
            currentValue = settings.memorySleepAfterMs,
            options = listOf(
                0L to "Never",
                60_000L to "1 minute",
                300_000L to "5 minutes",
                900_000L to "15 minutes",
                1_800_000L to "30 minutes",
            ),
            onSelect = { ms -> SettingsRepository.update { it.copy(memorySleepAfterMs = ms) } },
        )
    }
}
