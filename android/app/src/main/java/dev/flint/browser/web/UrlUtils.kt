package dev.flint.browser.web

import android.net.Uri

/**
 * Address-bar input interpretation: is this a URL or a search? Plus scheme
 * normalization. Shared by the omnibox and [FlintWebView.navigate].
 */
object UrlUtils {

    const val DEFAULT_SEARCH_TEMPLATE = "https://duckduckgo.com/?q=%s"

    private val SCHEME_RE = Regex("^[a-zA-Z][a-zA-Z0-9+.\\-]*://.*")
    private val HOST_RE =
        Regex("^(localhost|(?:[a-zA-Z0-9](?:[a-zA-Z0-9\\-]*[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,})(:\\d+)?([/?#].*)?$")

    /** Internal/special schemes we hand straight to the WebView. */
    fun isSpecial(scheme: String): Boolean =
        scheme in setOf("about", "data", "file", "javascript", "content", "android-res", "flint")

    fun schemeOf(url: String): String =
        SCHEME_RE.find(url)?.value?.substringBefore("://") ?: ""

    /** True when the text should be treated as an address rather than a query. */
    fun isUrlLike(input: String): Boolean {
        val t = input.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return false
        if (SCHEME_RE.matches(t)) return true
        return HOST_RE.matches(t)
    }

    /** Prepend https:// when the user typed a bare host. */
    fun normalize(input: String): String {
        val t = input.trim()
        return if (SCHEME_RE.matches(t) || isSpecial(schemeOf(t))) t else "https://$t"
    }

    /**
     * Resolve raw omnibox input to a loadable URL: a URL stays a URL (normalized),
     * anything else becomes a query against [searchTemplate].
     */
    fun resolve(input: String, searchTemplate: String = DEFAULT_SEARCH_TEMPLATE): String {
        val t = input.trim()
        return if (isUrlLike(t)) normalize(t) else search(t, searchTemplate)
    }

    fun search(query: String, template: String = DEFAULT_SEARCH_TEMPLATE): String =
        template.replace("%s", Uri.encode(query))

    /** Best-effort display host, or the whole URL when there isn't one. */
    fun displayHost(url: String): String {
        val t = url.trim()
        if (t.startsWith("flint://") || t.startsWith("about:")) return t
        return runCatching { Uri.parse(normalize(t)).host }.getOrNull() ?: t
    }
}