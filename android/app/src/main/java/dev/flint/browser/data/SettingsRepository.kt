package dev.flint.browser.data

import android.content.Context
import android.content.SharedPreferences
import dev.flint.browser.jni.FlintCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Light / dark / follow the system. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Where the omnibox lives — Chrome/Brave let you pick for one-handed reach. */
enum class ToolbarPosition { TOP, BOTTOM }

/**
 * Every user-tunable in one immutable snapshot. The UI observes [SettingsRepository.settings]
 * and recomposes when any field changes; [SettingsRepository.update] is the only write path.
 *
 * Two kinds of setting live here:
 *  - **UI prefs** (theme, toolbar position, font…) — applied directly by Compose consumers.
 *  - **Engine prefs** (privacy level, ad-block tier, sleep threshold…) — pushed to the Rust
 *    engine over JNI, or to the WebView/TabManager by their consumers.
 */
data class FlintSettings(
    // ---- Appearance ----
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val darkWebContent: Boolean = false,
    val toolbarPosition: ToolbarPosition = ToolbarPosition.TOP,
    val showTabStrip: Boolean = true,
    val showBookmarksBar: Boolean = true,
    val textZoomPercent: Int = 100,
    val pageZoomPercent: Int = 100,
    // ---- Search ----
    val searchEngineId: String = "duckduckgo",
    val searchSuggestions: Boolean = true,
    // ---- Privacy & security ----
    /** JNI privacy codes: 0 Standard, 1 Strict, 2 Custom, 3 Balanced. */
    val privacyLevel: Int = 3,
    val httpsOnly: Boolean = true,
    val blockThirdPartyCookies: Boolean = true,
    /** 0 Compact, 1 Balanced, 2 Full filter lists. */
    val adBlockTier: Int = 1,
    val sendDoNotTrack: Boolean = true,
    val lockPrivateTabs: Boolean = false,
    // ---- Tabs & memory ----
    val memorySleepAfterMs: Long = 300_000L,
    // ---- Downloads ----
    val askWhereToSave: Boolean = false,
)

/**
 * Source of truth for user settings. Backed by SharedPreferences (instant, no JNI round-trip),
 * surfaced as a [StateFlow] so Compose recomposes on change, and mirrored into the Rust engine
 * for the settings the engine owns.
 *
 * Call [init] once from `Application.onCreate` before any UI reads [settings].
 */
object SettingsRepository {

    private const val PREFS_NAME = "flint_settings"

    private var prefs: SharedPreferences? = null

    private val _settings = MutableStateFlow(FlintSettings())
    val settings: StateFlow<FlintSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        val loaded = load(p)
        _settings.value = loaded
        applyToEngine(loaded)
    }

    /** The single write path: transform, persist, and mirror engine-owned fields. */
    fun update(transform: (FlintSettings) -> FlintSettings) {
        _settings.update { current ->
            val next = transform(current)
            prefs?.let { save(it, next) }
            applyToEngine(next)
            next
        }
    }

    /** Resolved search URL template for the currently selected search engine. */
    fun searchTemplate(): String =
        dev.flint.browser.web.UrlUtils.searchTemplateFor(settings.value.searchEngineId)

    // ---- engine mirroring -------------------------------------------------

    private fun applyToEngine(s: FlintSettings) {
        runCatching { FlintCore.nativeSetPrivacyLevel(s.privacyLevel) }
        runCatching { FlintCore.nativeSetAdblockTier(s.adBlockTier) }
        runCatching { FlintCore.nativeSetSendDoNotTrack(s.sendDoNotTrack) }
    }

    // ---- persistence ------------------------------------------------------

    private fun load(p: SharedPreferences): FlintSettings {
        val d = FlintSettings()
        return d.copy(
            themeMode = enumOr(p.getString("themeMode", null), d.themeMode),
            dynamicColor = p.getBoolean("dynamicColor", d.dynamicColor),
            darkWebContent = p.getBoolean("darkWebContent", d.darkWebContent),
            toolbarPosition = enumOr(p.getString("toolbarPosition", null), d.toolbarPosition),
            showTabStrip = p.getBoolean("showTabStrip", d.showTabStrip),
            showBookmarksBar = p.getBoolean("showBookmarksBar", d.showBookmarksBar),
            textZoomPercent = p.getInt("textZoomPercent", d.textZoomPercent).coerceIn(50, 300),
            pageZoomPercent = p.getInt("pageZoomPercent", d.pageZoomPercent).coerceIn(25, 500),
            searchEngineId = p.getString("searchEngineId", d.searchEngineId) ?: d.searchEngineId,
            searchSuggestions = p.getBoolean("searchSuggestions", d.searchSuggestions),
            privacyLevel = p.getInt("privacyLevel", d.privacyLevel).coerceIn(0, 3),
            httpsOnly = p.getBoolean("httpsOnly", d.httpsOnly),
            blockThirdPartyCookies = p.getBoolean("blockThirdPartyCookies", d.blockThirdPartyCookies),
            adBlockTier = p.getInt("adBlockTier", d.adBlockTier).coerceIn(0, 2),
            sendDoNotTrack = p.getBoolean("sendDoNotTrack", d.sendDoNotTrack),
            lockPrivateTabs = p.getBoolean("lockPrivateTabs", d.lockPrivateTabs),
            memorySleepAfterMs = p.getLong("memorySleepAfterMs", d.memorySleepAfterMs),
            askWhereToSave = p.getBoolean("askWhereToSave", d.askWhereToSave),
        )
    }

    private fun save(p: SharedPreferences, s: FlintSettings) {
        p.edit()
            .putString("themeMode", s.themeMode.name)
            .putBoolean("dynamicColor", s.dynamicColor)
            .putBoolean("darkWebContent", s.darkWebContent)
            .putString("toolbarPosition", s.toolbarPosition.name)
            .putBoolean("showTabStrip", s.showTabStrip)
            .putBoolean("showBookmarksBar", s.showBookmarksBar)
            .putInt("textZoomPercent", s.textZoomPercent)
            .putInt("pageZoomPercent", s.pageZoomPercent)
            .putString("searchEngineId", s.searchEngineId)
            .putBoolean("searchSuggestions", s.searchSuggestions)
            .putInt("privacyLevel", s.privacyLevel)
            .putBoolean("httpsOnly", s.httpsOnly)
            .putBoolean("blockThirdPartyCookies", s.blockThirdPartyCookies)
            .putInt("adBlockTier", s.adBlockTier)
            .putBoolean("sendDoNotTrack", s.sendDoNotTrack)
            .putBoolean("lockPrivateTabs", s.lockPrivateTabs)
            .putLong("memorySleepAfterMs", s.memorySleepAfterMs)
            .putBoolean("askWhereToSave", s.askWhereToSave)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(raw: String?, default: T): T =
        raw?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default
}