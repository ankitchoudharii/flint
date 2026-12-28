package dev.flint.browser.web

import android.content.Context
import android.media.AudioManager
import dev.flint.browser.jni.FlintCore

/**
 * Decides which background tabs may be put to sleep, delegating the actual policy
 * to the Rust engine ([FlintCore.nativeShouldSleepTab] → `memory::should_sleep`).
 *
 * "Sleeping" a tab means [TabManager] destroys its [FlintWebView] (freeing the
 * renderer's RAM) after stashing the URL + scroll position; selecting the tab
 * again recreates the WebView and reloads. Tabs that are active, pinned, or
 * playing audio are never slept.
 */
class MemorySaver(private val context: Context) {

    @Volatile
    var sleepAfterMs: Long = DEFAULT_SLEEP_AFTER_MS

    /**
     * Global "is any audio playing" signal. WebView exposes no per-tab audio state
     * on the public SDK, so we use the system-wide flag: if music is playing, we
     * don't sleep *any* tab, which protects a background-music tab from being killed.
     */
    fun audioActive(): Boolean = runCatching {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        @Suppress("DEPRECATION")
        am.isMusicActive
    }.getOrDefault(false)

    fun shouldSleep(lastUsedMs: Long, isActive: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean =
        FlintCore.nativeShouldSleepTab(
            lastUsedMs,
            audioActive(),
            isActive,
            sleepAfterMs,
            nowMs,
        )

    companion object {
        const val DEFAULT_SLEEP_AFTER_MS = 5 * 60 * 1000L // 5 minutes
    }
}