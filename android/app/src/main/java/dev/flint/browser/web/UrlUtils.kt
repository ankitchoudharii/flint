package dev.flint.browser.web

import android.net.Uri

/**
 * Address-bar input interpretation: is this a URL or a search? Plus scheme
 * normalization and search-engine template lookup. Shared by the omnibox,
 * [TabManager], and [FlintWebView.navigate].
 */
object UrlUtils {

    const val DEFAULT_SEARCH_TEMPLATE = "https://duckduckgo.com/?q=%s"

    private val SEARCH_TEMPLATES = mapOf(
        "brave" to "https://search.brave.com/search?q=%s",
        "duckduckgo" to "https://duckduckgo.com/?q=%s",
        "startpage" to "https://www.startpage.com/sp/search?query=%s",
        "ecosia" to "https://www.ecosia.org/search?q=%s",
        "google" to "https://www.google.com/search?q=%s",
    )

    private val SCHEME_RE = Regex("^[a-zA-Z][a-zA-Z0-9+.\\-]*://.*")
    private val SPECIAL_NO_SLASH_RE =
        Regex("^(about|data|javascript|blob|mailto|tel):.*", RegexOption.IGNORE_CASE)
    private val HOST_RE = Regex(
        "^(localhost|(?:[a-zA-Z0-9](?:[a-zA-Z0-9\\-]*[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,})(:\\d+)?([/?#].*)?$",
        RegexOption.IGNORE_CASE,
    )
    private val IPV4_RE =
        Regex("^(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(:\\d+)?([/?#].*)?$")
    private val IPV6_RE =
        Regex("^\\[[0-9a-fA-F:]+\\](:\\d+)?([/?#].*)?$")

    fun searchTemplateFor(engineId: String): String =
        SEARCH_TEMPLATES[engineId.lowercase()] ?: DEFAULT_SEARCH_TEMPLATE

    /** Internal/special schemes we hand straight to the WebView. */
    fun isSpecial(scheme: String): Boolean =
        scheme.lowercase() in setOf("about", "data", "file", "javascript", "content", "android-res", "flint", "blob")

    fun schemeOf(url: String): String {
        val t = url.trim()
        if (SCHEME_RE.matches(t)) return t.substringBefore("://").lowercase()
        if (SPECIAL_NO_SLASH_RE.matches(t)) return t.substringBefore(":").lowercase()
        return ""
    }

    /** True when the text should be treated as an address rather than a query. */
    fun isUrlLike(input: String): Boolean {
        val t = input.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return false
        if (SCHEME_RE.matches(t) || SPECIAL_NO_SLASH_RE.matches(t)) return true
        return HOST_RE.matches(t) || IPV4_RE.matches(t) || IPV6_RE.matches(t)
    }

    /** Prepend https:// (or http:// for local/IP hosts) when the user typed a bare host. */
    fun normalize(input: String): String {
        val t = input.trim()
        if (SCHEME_RE.matches(t)) {
            val scheme = t.substringBefore("://")
            val rest = t.substringAfter("://")
            return "${scheme.lowercase()}://$rest"
        }
        if (SPECIAL_NO_SLASH_RE.matches(t)) return t
        val lower = t.lowercase()
        val useHttp = lower.startsWith("localhost") || IPV4_RE.matches(t) || IPV6_RE.matches(t)
        return if (useHttp) "http://$t" else "https://$t"
    }

    /**
     * Resolve raw omnibox input to a loadable URL: a URL stays a URL (normalized),
     * anything else becomes a query against [searchTemplate].
     */
    fun resolve(input: String, searchTemplate: String = DEFAULT_SEARCH_TEMPLATE): String {
        val t = input.trim()
        if (t.isEmpty()) return ""
        return if (isUrlLike(t)) normalize(t) else search(t, searchTemplate)
    }

    fun search(query: String, template: String = DEFAULT_SEARCH_TEMPLATE): String =
        template.replace("%s", Uri.encode(query))

    /** Best-effort display host, or the whole URL when there isn't one. */
    fun displayHost(url: String): String {
        val t = url.trim()
        if (t.isEmpty()) return ""
        if (t.startsWith("flint://") || t.startsWith("about:")) return t
        if (t.startsWith("data:") || t.startsWith("javascript:")) return t.take(48)
        return runCatching { Uri.parse(normalize(t)).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: t
    }

    /**
     * Chromium/Brave-style omnibox display URL: keeps domain + path + query
     * (e.g. `google.com/search?q=flint`), stripping `https://` and bare root `/`.
     */
    fun displayUrl(url: String): String {
        val t = url.trim()
        if (t.isEmpty()) return ""
        if (t.startsWith("flint://") || t.startsWith("about:")) return t
        if (t.startsWith("data:") || t.startsWith("javascript:")) return t.take(64)
        val withoutHttps = if (t.startsWith("https://", ignoreCase = true)) {
            t.substring(8)
        } else {
            t
        }
        val slashIdx = withoutHttps.indexOf('/')
        return if (slashIdx >= 0 && slashIdx == withoutHttps.length - 1) {
            withoutHttps.substring(0, slashIdx)
        } else {
            withoutHttps
        }
    }
}
