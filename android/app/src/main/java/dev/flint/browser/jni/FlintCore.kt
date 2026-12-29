package dev.flint.browser.jni

/**
 * Kotlin side of the JNI boundary. Every `external fun` here maps 1:1 to a
 * `Java_dev_flint_browser_jni_FlintCore_<name>` symbol in `libflint_core.so`
 * (see `core/src/jni.rs`). Signatures must stay in lockstep with the Rust side.
 *
 * The library is loaded once, when this object is first touched.
 */
object FlintCore {

    init {
        System.loadLibrary("flint_core")
    }

    // ---- lifecycle -------------------------------------------------------

    /** Point the engine at its data dir. Returns true on success. Call once. */
    @JvmStatic external fun nativeInit(dataDir: String): Boolean

    @JvmStatic external fun nativeShutdown()

    @JvmStatic external fun nativeBuildInfo(): String

    // ---- adblock ---------------------------------------------------------

    /** Kick a background refresh of the public filter lists. */
    @JvmStatic external fun nativeAdblockRefresh(): Boolean

    /**
     * Hot path: called from `shouldInterceptRequest` for every subresource.
     * `resourceType` mirrors `adblock::ResourceType::to_jni()` (0 main frame …).
     */
    @JvmStatic external fun nativeShouldBlock(url: String, resourceType: Int): Boolean
    @JvmStatic external fun nativeShouldBlockForPage(url: String, pageDomain: String, resourceType: Int): Boolean

    @JvmStatic external fun nativeBlockedCount(): Int
    @JvmStatic external fun nativeResetBlockedCount()
    @JvmStatic external fun nativeSetSiteShield(domain: String, enabled: Boolean)
    @JvmStatic external fun nativeGetSiteShield(domain: String): Boolean
    @JvmStatic external fun nativeSetAdblockTier(tier: Int)
    @JvmStatic external fun nativeAddCustomRules(rules: String)

    // ---- privacy ---------------------------------------------------------

    @JvmStatic external fun nativeStripTrackingParams(url: String): String

    @JvmStatic external fun nativeShouldUpgradeToHttps(url: String): Boolean

    /** Returns a JSON object of header name → value for a main-frame request. */
    @JvmStatic external fun nativeRequestHeaders(url: String, isThirdParty: Boolean): String

    /** 0 = Standard, 1 = Strict, 2 = Custom, 3 = Balanced. */
    @JvmStatic external fun nativeSetPrivacyLevel(level: Int)
    @JvmStatic external fun nativeSetSendDoNotTrack(enabled: Boolean)

    // ---- downloader ------------------------------------------------------

    /** Starts a download; returns a task id, or -1 on failure. */
    @JvmStatic external fun nativeDownloadStart(url: String, fileName: String): Long
    @JvmStatic external fun nativeDownloadStartWithCookie(url: String, fileName: String, cookie: String): Long

    @JvmStatic external fun nativeDownloadPause(id: Long)
    @JvmStatic external fun nativeDownloadResume(id: Long)
    @JvmStatic external fun nativeDownloadCancel(id: Long)

    /** 0.0..=1.0, or -1.0 when unknown. */
    @JvmStatic external fun nativeDownloadProgress(id: Long): Double

    /** Engine state: 0 Running, 1 Paused, 2 Completed, 3 Cancelled, 4 Failed, -1 unknown. */
    @JvmStatic external fun nativeDownloadState(id: Long): Int

    /** Absolute path of the completed download's file, or "" when unknown. */
    @JvmStatic external fun nativeDownloadPath(id: Long): String
    @JvmStatic external fun nativeDownloadBytes(id: Long): Long
    @JvmStatic external fun nativeDownloadTotalBytes(id: Long): Long

    // ---- storage ---------------------------------------------------------

    @JvmStatic external fun nativeAddBookmark(url: String, title: String): Boolean
    @JvmStatic external fun nativeRemoveBookmark(url: String): Boolean

    /** JSON array of `{url,title,added_at}`. */
    @JvmStatic external fun nativeGetBookmarks(): String

    @JvmStatic external fun nativeAddHistory(url: String, title: String)

    /** JSON array of `{url,title,visited_at}`. */
    @JvmStatic external fun nativeSearchHistory(query: String, limit: Int): String

    @JvmStatic external fun nativeClearHistory()

    // ---- session ---------------------------------------------------------

    @JvmStatic external fun nativeSaveSession(json: String): Boolean

    /** JSON (or `null`), owned by the caller to parse. */
    @JvmStatic external fun nativeLoadSession(): String

    // ---- memory ----------------------------------------------------------

    @JvmStatic
    external fun nativeShouldSleepTab(
        lastUsedMs: Long,
        isPlayingAudio: Boolean,
        isActive: Boolean,
        sleepAfterMs: Long,
        nowMs: Long,
    ): Boolean
}