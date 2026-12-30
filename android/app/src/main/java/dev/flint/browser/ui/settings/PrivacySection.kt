package dev.flint.browser.ui.settings

import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Https
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.jni.FlintCore

/**
 * Privacy & Shield: privacy preset, ad-block filter tier, HTTPS-only,
 * third-party cookie blocking, Do Not Track, and selective browsing data clearing.
 */
@Composable
fun PrivacySection() {
    val settings by SettingsRepository.settings.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    var clearHistory by remember { mutableStateOf(true) }
    var clearCookies by remember { mutableStateOf(true) }
    var clearSiteData by remember { mutableStateOf(true) }

    SettingsSection("Flint Shield") {
        SettingChoice(
            title = "Privacy level",
            subtitle = "Tracker stripping, header hardening, and referrer policy",
            currentValue = settings.privacyLevel,
            options = listOf(
                3 to "Balanced",
                1 to "Strict",
                0 to "Standard",
                2 to "Custom",
            ),
            icon = Icons.Rounded.Shield,
            iconTint = Color(0xFF0A84FF),
            onSelect = { level -> SettingsRepository.update { it.copy(privacyLevel = level) } },
        )
        SettingsDivider()
        SettingChoice(
            title = "Ad-block filter lists",
            subtitle = "More lists block more ads at a slight memory cost",
            currentValue = settings.adBlockTier,
            options = listOf(
                0 to "Compact",
                1 to "Balanced",
                2 to "Full",
            ),
            icon = Icons.Rounded.Block,
            iconTint = Color(0xFFFF3B30),
            onSelect = { tier -> SettingsRepository.update { it.copy(adBlockTier = tier) } },
        )
    }

    SettingsSection("Connections & Data") {
        SettingToggle(
            title = "HTTPS-Only mode",
            subtitle = "Upgrade HTTP navigations to encrypted HTTPS",
            checked = settings.httpsOnly,
            icon = Icons.Rounded.Https,
            iconTint = Color(0xFF30D158),
            onChange = { v -> SettingsRepository.update { it.copy(httpsOnly = v) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Block third-party cookies",
            subtitle = "Prevent cross-site tracking cookies in WebView",
            checked = settings.blockThirdPartyCookies,
            icon = Icons.Rounded.Cookie,
            iconTint = Color(0xFFFF9F0A),
            onChange = { v -> SettingsRepository.update { it.copy(blockThirdPartyCookies = v) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Send Do Not Track",
            subtitle = "Attach DNT and Global Privacy Control headers",
            checked = settings.sendDoNotTrack,
            icon = Icons.Rounded.PrivacyTip,
            iconTint = Color(0xFF5E5CE6),
            onChange = { v -> SettingsRepository.update { it.copy(sendDoNotTrack = v) } },
        )
        SettingsDivider()
        SettingToggle(
            title = "Lock private tabs",
            subtitle = "Require device PIN or biometrics when opening Private mode",
            checked = settings.lockPrivateTabs,
            icon = Icons.Rounded.Lock,
            iconTint = Color(0xFFAF52DE),
            onChange = { v -> SettingsRepository.update { it.copy(lockPrivateTabs = v) } },
        )
        SettingsDivider()
        SettingAction(
            title = "Clear browsing data",
            subtitle = "History, cookies, and cached site storage",
            icon = Icons.Rounded.DeleteOutline,
            danger = true,
            onClick = { confirmClear = true },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            shape = RoundedCornerShape(22.dp),
            title = { Text("Clear browsing data") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Bookmarks and downloaded files are always kept.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    ClearOptionRow(
                        label = "Browsing history",
                        checked = clearHistory,
                        onToggle = { clearHistory = it },
                    )
                    ClearOptionRow(
                        label = "Cookies",
                        checked = clearCookies,
                        onToggle = { clearCookies = it },
                    )
                    ClearOptionRow(
                        label = "Site storage & cache",
                        checked = clearSiteData,
                        onToggle = { clearSiteData = it },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = clearHistory || clearCookies || clearSiteData,
                    onClick = {
                        if (clearHistory) runCatching { FlintCore.nativeClearHistory() }
                        if (clearCookies) runCatching { CookieManager.getInstance().removeAllCookies(null) }
                        if (clearSiteData) runCatching { WebStorage.getInstance().deleteAllData() }
                        confirmClear = false
                    },
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ClearOptionRow(
    label: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onToggle)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
