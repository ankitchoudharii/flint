package dev.flint.browser

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.ui.BrowserScreen
import dev.flint.browser.ui.BrowserViewModel
import dev.flint.browser.ui.theme.FlintTheme

/**
 * Single Activity that hosts the whole browser. Links opened from other apps arrive
 * as [Intent.ACTION_VIEW]; because the launch mode is `singleTask` they land here via
 * [onNewIntent] and are loaded into the current tab.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: BrowserViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleViewIntent(intent)
        setContent {
            val settings by SettingsRepository.settings.collectAsStateWithLifecycle()
            FlintTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
            ) {
                // Back handling (go back in page history, else exit) lives in
                // BrowserScreen, which already collects the UI state.
                BrowserScreen(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val url = intent.dataString ?: return
        viewModel.navigate(url)
    }

    override fun onStop() {
        super.onStop()
        // Persist tabs so a killed process can restore them; the memory-saver ticker
        // keeps sleeping cold tabs while we're in the background.
        viewModel.saveSession()
    }
}