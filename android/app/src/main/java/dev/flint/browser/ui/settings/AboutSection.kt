package dev.flint.browser.ui.settings

import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Info
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * About: app version and engine summary.
 */
@Composable
fun AboutSection() {
    val context = LocalContext.current
    val versionLabel = remember(context) {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "Version ${info.versionName ?: "0.7.0"} ($code)"
        }.getOrDefault("Version 0.7.0")
    }

    SettingsSection("About") {
        SettingAction(
            title = "Flint Browser",
            subtitle = versionLabel,
            icon = Icons.Rounded.Info,
            iconTint = Color(0xFF0A84FF),
            onClick = {},
        )
        SettingsDivider()
        SettingAction(
            title = "Engine",
            subtitle = "Android WebView + Rust flint-core (adblock, privacy, downloader, storage)",
            icon = Icons.Rounded.Bolt,
            iconTint = Color(0xFFFF9F0A),
            onClick = {},
        )
    }
}
