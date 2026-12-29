package dev.flint.browser.ui.settings

import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.jni.FlintCore

/**
 * Privacy & security: privacy preset, ad-block filter tier, HTTPS-only,
 * third-party cookie blocking, Do Not Track, and clearing browsing data.
 */
@Composable
fun PrivacySection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }

    SettingsSection("Privacy & security") {
        SettingChoice(
            title = "Privacy level",
            subtitle = "Controls tracker stripping, header hardening, and referrer policy",
            currentValue = settings.privacyLevel,
            options = listOf(
                3 to "Balanced",
                1 to "Strict",
                0 to "Standard",
                2 to "Custom",
            ),
            onSelect = { level -> SettingsRepository.update { it.copy(privacyLevel = level) } },
        )
        SettingChoice(
            title = "Ad-block filter lists",
            subtitle = "More lists block more trackers at a slight memory cost",
            currentValue = settings.adBlockTier,
            options = listOf(
                0 to "Compact",
                1 to "Balanced",
                2 to "Full",
            ),
            onSelect = { tier -> SettingsRepository.update { it.copy(adBlockTier = tier) } },
        )
        SettingToggle(
            title = "HTTPS-Only mode",
            subtitle = "Upgrade HTTP navigations to HTTPS when supported",
            checked = settings.httpsOnly,
            onChange = { v -> SettingsRepository.update { it.copy(httpsOnly = v) } },
        )
        SettingToggle(
            title = "Block third-party cookies",
            subtitle = "Prevent cross-site tracking cookies in WebView",
            checked = settings.blockThirdPartyCookies,
            onChange = { v -> SettingsRepository.update { it.copy(blockThirdPartyCookies = v) } },
        )
        SettingToggle(
            title = "Send Do Not Track",
            subtitle = "Attach DNT and Global Privacy Control headers",
            checked = settings.sendDoNotTrack,
            onChange = { v -> SettingsRepository.update { it.copy(sendDoNotTrack = v) } },
        )
        SettingAction(
            title = "Clear browsing data",
            subtitle = "Delete browsing history from local storage",
            icon = Icons.Filled.DeleteOutline,
            danger = true,
            onClick = { confirmClear = true },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear browsing data?") },
            text = { Text("This removes your saved browsing history. Bookmarks and downloads are kept.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        runCatching { FlintCore.nativeClearHistory() }
                        runCatching {
                            CookieManager.getInstance().removeAllCookies(null)
                            WebStorage.getInstance().deleteAllData()
                        }
                        confirmClear = false
                    },
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
}
