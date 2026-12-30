package dev.flint.browser

import android.app.Application
import android.util.Log
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.extensions.ExtensionRepository
import dev.flint.browser.jni.FlintCore
import dev.flint.browser.web.DownloadCoordinator
import java.io.File

/**
 * Boots the Rust engine before any Activity runs: loads `libflint_core.so` and
 * points it at a private data directory. Doing this here (rather than lazily in
 * an Activity) guarantees the engine is ready the first time a WebView asks the
 * adblocker about a request.
 */
class FlintApp : Application() {

    override fun onCreate() {
        super.onCreate()
        DownloadCoordinator.init(this)

        val dataDir = File(filesDir, "flint").absolutePath
        val ok = runCatching { FlintCore.nativeInit(dataDir) }
            .onFailure { Log.e(TAG, "engine init threw", it) }
            .getOrDefault(false)

        if (ok) {
            Log.i(TAG, "Flint engine ready: ${runCatching { FlintCore.nativeBuildInfo() }.getOrDefault("?")}")
            // Warm the filter lists in the background; blocking is a no-op if it fails.
            runCatching { FlintCore.nativeAdblockRefresh() }
        } else {
            Log.e(TAG, "Flint engine FAILED to init — adblocking will be inert")
        }

        // Load user settings (theme, privacy, search, …) and mirror engine-owned
        // fields into Rust. Must run after nativeInit so the privacy level lands.
        runCatching { SettingsRepository.init(this) }
            .onFailure { Log.e(TAG, "settings init failed", it) }

        runCatching { ExtensionRepository.init(this) }
            .onFailure { Log.e(TAG, "extensions init failed", it) }
    }

    override fun onTerminate() {
        // Only invoked in some test harnesses; real processes are killed by the OS.
        runCatching { FlintCore.nativeShutdown() }
        super.onTerminate()
    }

    private companion object {
        const val TAG = "FlintApp"
    }
}