package dev.flint.browser.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.jni.FlintCore
import org.json.JSONObject
import java.io.ByteArrayInputStream

/** Callbacks the browser shell observes off a [FlintWebView]. */
interface FlintWebViewListener {
    fun onProgress(progress: Int)
    fun onPageStarted(url: String?)
    fun onPageFinished(url: String?)
    fun onReceivedTitle(title: String?)
    fun onUrlChanged(url: String?)
    fun onPageError(description: String)
    fun onFavicon(bitmap: Bitmap?) {}
}

/**
 * A configured [WebView] wired into the Rust engine:
 *
 *  - every subresource request runs through `nativeShouldBlock` (adblock),
 *  - navigation is privacy-processed (HTTPS upgrade + tracking-param strip),
 *  - main-frame requests carry GPC / DNT / referrer headers.
 *
 * It owns no tab state itself — [TabManager] does — so a WebView can be detached,
 * put to sleep, or destroyed without losing the tab.
 */
@SuppressLint("SetJavaScriptEnabled")
class FlintWebView(
    context: Context,
    private val listener: FlintWebViewListener? = null,
) : WebView(context) {

    /** Original http:// URL kept while we attempt its https:// upgrade. */
    private var pendingFallbackUrl: String? = null

    var siteShieldDomain: String? = null
        private set

    private lateinit var mobileUserAgent: String

    init {
        configure()
        webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                val url = request.url.toString()
                // Let special schemes (about:, data:, file:) and non-http through.
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    return false
                }
                navigate(url)
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val url = request.url.toString()
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    return null // data:, about:, blob: … — not our concern
                }
                val type = resourceTypeFor(request)
                val blocked = runCatching { FlintCore.nativeShouldBlock(url, type) }.getOrDefault(false)
                return if (blocked) emptyResponse() else null
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                listener?.onPageStarted(url)
                listener?.onFavicon(favicon)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                pendingFallbackUrl = null
                listener?.onPageFinished(url)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                listener?.onUrlChanged(url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                // Only the main frame matters for navigation errors.
                if (request.isForMainFrame) {
                    val failed = request.url.toString()
                    val fallback = pendingFallbackUrl
                    if (fallback != null && failed == pendingFallbackHttpsFor(fallback)) {
                        // The https upgrade failed (site is http-only) — retry plain http.
                        pendingFallbackUrl = null
                        view.loadUrl(fallback, buildHeaders(fallback))
                        return
                    }
                    listener?.onPageError(error.description?.toString() ?: "Page failed to load")
                }
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                listener?.onProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                listener?.onReceivedTitle(title)
            }
        }

        // A site handing us a file we can't render: let the Rust engine download
        // it and the Downloads screen track it, instead of the WebView fumbling it.
        setDownloadListener { url, _, _, _, _ ->
            val id = DownloadCoordinator.start(url, DownloadCoordinator.fileNameFromUrl(url))
            if (id < 0L) android.util.Log.w("FlintWebView", "download refused: $url")
        }
    }

    private fun configure() {
        val appSettings = SettingsRepository.settings.value
        mobileUserAgent = settings.userAgentString.orEmpty()
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            textZoom = appSettings.textZoomPercent
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            allowContentAccess = false
            allowFileAccess = false
            // Keep the page readable in dark mode without forcing colors everywhere unless enabled.
            isAlgorithmicDarkeningAllowed = appSettings.darkWebContent
        }
        isVerticalScrollBarEnabled = true
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(this@FlintWebView, !appSettings.blockThirdPartyCookies)
            flush()
        }
    }

    /**
     * Privacy-aware navigation: normalize, strip tracking params, attempt HTTPS,
     * attach main-frame headers, then load. This is the single entry point the
     * shell uses to send the user somewhere.
     */
    fun navigate(rawInput: String, searchTemplate: String = UrlUtils.DEFAULT_SEARCH_TEMPLATE) {
        var url = UrlUtils.resolve(rawInput, searchTemplate)

        // Tracking-parameter stripping (privacy engine decides what counts).
        url = runCatching { FlintCore.nativeStripTrackingParams(url) }.getOrDefault(url)

        // HTTPS upgrade, remembering the original so we can fall back on failure.
        pendingFallbackUrl = null
        if (runCatching { FlintCore.nativeShouldUpgradeToHttps(url) }.getOrDefault(false)) {
            val upgraded = url.replaceFirst("http://", "https://")
            if (upgraded != url) {
                pendingFallbackUrl = url
                url = upgraded
            }
        }

        siteShieldDomain = runCatching { android.net.Uri.parse(url).host }.getOrNull()
        loadUrl(url, buildHeaders(url))
    }

    /** Switch between desktop and mobile user-agent strings and optionally reload. */
    fun setDesktopMode(enabled: Boolean, reload: Boolean = true) {
        settings.userAgentString = if (enabled) DESKTOP_USER_AGENT else mobileUserAgent
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        if (reload) reload()
    }

    /** Reload bypassing the HTTPS-upgrade path (used for the http fallback). */
    private fun pendingFallbackHttpsFor(originalHttp: String): String =
        originalHttp.replaceFirst("http://", "https://")

    private fun buildHeaders(url: String): Map<String, String> {
        val headers = HashMap<String, String>()
        runCatching {
            val json = FlintCore.nativeRequestHeaders(url, isThirdParty = false)
            val obj = JSONObject(json)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headers[k] = obj.optString(k, "")
            }
        }
        return headers
    }

    /** Map a request to the engine's `ResourceType` JNI codes. */
    private fun resourceTypeFor(request: WebResourceRequest): Int {
        if (request.isForMainFrame) return 0
        val path = request.url.path.orEmpty().lowercase()
        return when {
            path.endsWith(".js") || path.endsWith(".mjs") -> 1
            path.endsWith(".css") -> 3
            path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".svg") ||
                path.endsWith(".bmp") || path.endsWith(".ico") || path.endsWith(".avif") -> 2
            path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".ttf") ||
                path.endsWith(".otf") || path.endsWith(".eot") -> 4
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mp3") ||
                path.endsWith(".ogg") || path.endsWith(".wav") || path.endsWith(".m4a") ||
                path.endsWith(".mov") || path.endsWith(".mkv") -> 5
            else -> 7
        }
    }

    /** An empty 200 response — the resource "loads" as nothing, i.e. blocked. */
    private fun emptyResponse(): WebResourceResponse =
        WebResourceResponse(
            "application/octet-stream",
            "utf-8",
            ByteArrayInputStream(ByteArray(0)),
        )

    companion object {
        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}