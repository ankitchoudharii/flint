package dev.flint.browser.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.flint.browser.data.FlintSettings
import dev.flint.browser.data.SettingsRepository
import dev.flint.browser.extensions.FlintExtensionInjector
import dev.flint.browser.extensions.RunAt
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
    fun onSslError(host: String, handler: SslErrorHandler) { handler.cancel() }
    fun onRenderProcessGone() {}
    fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {}
    fun onExitFullscreen() {}
    fun onShowFileChooser(
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ): Boolean = false
    fun onOpenNewTab(url: String) {}
    fun onContextMenu(linkUrl: String?, imageUrl: String?) {}
    fun onDownloadStarted(fileName: String, started: Boolean) {}
}

/**
 * A configured [WebView] wired into the Rust engine:
 *
 *  - every subresource request runs through `nativeShouldBlockForPage` (adblock),
 *  - navigation is privacy-processed (HTTPS upgrade + tracking-param strip),
 *  - main-frame requests carry GPC / DNT / referrer headers,
 *  - supports favicons, fullscreen video, SSL interstitials, file uploads,
 *    render-process crash recovery, and long-press context menus.
 */
@SuppressLint("SetJavaScriptEnabled")
class FlintWebView(
    context: Context,
    private val listener: FlintWebViewListener? = null,
) : WebView(context) {

    /** Original http:// URL kept while we attempt its https:// upgrade. */
    private var pendingFallbackUrl: String? = null

    @Volatile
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
                // Never hijack subframes (iframes) or HTTP redirects — let WebView handle them natively.
                if (!request.isForMainFrame || request.isRedirect) {
                    return false
                }
                val url = request.url.toString()
                val scheme = UrlUtils.schemeOf(url)
                if (UrlUtils.isSpecial(scheme)) {
                    return false
                }
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    // External app scheme (intent://, mailto:, tel:, etc.): hand off safely.
                    runCatching {
                        val intent = if (url.startsWith("intent://", ignoreCase = true)) {
                            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                        } else {
                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        }
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }
                    return true
                }
                // Only intercept main-frame GET requests if privacy rewriting actually changes the URL.
                if (!request.method.equals("GET", ignoreCase = true)) {
                    return false
                }
                val rewritten = rewriteUrlForPrivacy(url)
                if (rewritten != url) {
                    navigate(rewritten)
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val scheme = request.url.scheme ?: return null
                if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
                    return null // data:, about:, blob: … — not our concern
                }
                val url = request.url.toString()
                val type = resourceTypeFor(request)
                val pageDomain = siteShieldDomain.orEmpty()
                val blocked = runCatching {
                    FlintCore.nativeShouldBlockForPage(url, pageDomain, type)
                }.getOrDefault(false)
                return if (blocked) emptyResponse() else null
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (url != null && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
                    val host = runCatching { Uri.parse(url).host }.getOrNull()
                    if (host != siteShieldDomain) {
                        siteShieldDomain = host
                        applySiteZoom()
                    }
                }
                listener?.onPageStarted(url)
                if (favicon != null) listener?.onFavicon(favicon)
                FlintExtensionInjector.inject(view, url, RunAt.DOCUMENT_START)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                pendingFallbackUrl = null
                FlintExtensionInjector.inject(view, url, RunAt.DOCUMENT_END)
                FlintExtensionInjector.inject(view, url, RunAt.DOCUMENT_IDLE)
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

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError,
            ) {
                val host = runCatching { Uri.parse(error.url).host }.getOrNull()
                    ?: siteShieldDomain
                    ?: "this site"
                listener?.onSslError(host, handler) ?: handler.cancel()
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                listener?.onRenderProcessGone()
                return true
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                listener?.onProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                listener?.onReceivedTitle(title)
            }

            override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                listener?.onFavicon(icon)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view != null && callback != null) {
                    listener?.onEnterFullscreen(view, callback)
                }
            }

            override fun onHideCustomView() {
                listener?.onExitFullscreen()
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                if (filePathCallback == null || fileChooserParams == null) return false
                return listener?.onShowFileChooser(filePathCallback, fileChooserParams) ?: false
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request ?: return
                val protectedMedia = request.resources.filter {
                    it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                }.toTypedArray()
                if (protectedMedia.isNotEmpty()) {
                    request.grant(protectedMedia)
                } else {
                    request.deny()
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: android.webkit.GeolocationPermissions.Callback?,
            ) {
                callback?.invoke(origin, true, false)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?,
            ): Boolean {
                val url = view?.hitTestResult?.extra
                if (!url.isNullOrBlank()) {
                    listener?.onOpenNewTab(url)
                    return true
                }
                return false
            }
        }

        setOnLongClickListener {
            val hit = hitTestResult
            when (hit.type) {
                HitTestResult.SRC_ANCHOR_TYPE -> {
                    listener?.onContextMenu(linkUrl = hit.extra, imageUrl = null)
                    true
                }
                HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    listener?.onContextMenu(linkUrl = hit.extra, imageUrl = hit.extra)
                    true
                }
                HitTestResult.IMAGE_TYPE -> {
                    listener?.onContextMenu(linkUrl = null, imageUrl = hit.extra)
                    true
                }
                else -> false
            }
        }

        // A site handing us a file we can't render: let the Rust engine download
        // it with WebView cookies and export it to Downloads/Flint/.
        setDownloadListener { url, _, contentDisposition, mimetype, _ ->
            val guessed = URLUtil.guessFileName(url, contentDisposition, mimetype)
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            val id = DownloadCoordinator.start(url, guessed, cookie)
            listener?.onDownloadStarted(guessed, id >= 0L)
            if (id < 0L) android.util.Log.w("FlintWebView", "download refused: $url")
        }
    }

    private fun configure() {
        val appSettings = SettingsRepository.settings.value
        mobileUserAgent = settings.userAgentString.orEmpty()
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            offscreenPreRaster = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            allowContentAccess = false
            allowFileAccess = false
        }
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, true)
        addJavascriptInterface(FlintExtensionInjector.JsBridge(), FlintExtensionInjector.BRIDGE_NAME)

        CookieManager.getInstance().setAcceptCookie(true)
        applySettings(appSettings)
    }

    /** Apply live-changeable settings (zoom, dark content, 3rd-party cookies) to this WebView. */
    fun applySettings(appSettings: FlintSettings) {
        setBackgroundColor(
            if (appSettings.darkWebContent) android.graphics.Color.rgb(18, 18, 18)
            else android.graphics.Color.WHITE,
        )
        settings.textZoom = SettingsRepository.effectiveZoomFor(siteShieldDomain)
        settings.isAlgorithmicDarkeningAllowed = appSettings.darkWebContent
        CookieManager.getInstance().setAcceptThirdPartyCookies(
            this@FlintWebView,
            !appSettings.blockThirdPartyCookies,
        )
    }

    /** Re-apply the effective zoom (per-site override or global default) immediately. */
    fun applySiteZoom() {
        settings.textZoom = SettingsRepository.effectiveZoomFor(siteShieldDomain)
    }

    /**
     * Adjust renderer priority and offscreen pre-rastering when a tab becomes active/inactive
     * so background tabs consume less CPU, GPU tile memory, and RAM.
     */
    fun setActiveState(active: Boolean) {
        setRendererPriorityPolicy(
            if (active) RENDERER_PRIORITY_IMPORTANT else RENDERER_PRIORITY_WAIVED,
            true,
        )
        settings.offscreenPreRaster = active
    }

    /**
     * Privacy-aware navigation: normalize, strip tracking params, attempt HTTPS,
     * attach main-frame headers, then load. This is the single entry point the
     * shell uses to send the user somewhere.
     */
    fun navigate(
        rawInput: String,
        searchTemplate: String = SettingsRepository.searchTemplate(),
    ) {
        val resolved = UrlUtils.resolve(rawInput, searchTemplate)
        if (resolved.isBlank()) return

        // Tracking-parameter stripping (privacy engine decides what counts).
        var url = runCatching { FlintCore.nativeStripTrackingParams(resolved) }.getOrDefault(resolved)

        // HTTPS upgrade, remembering the original so we can fall back on failure.
        pendingFallbackUrl = null
        val httpsOnly = SettingsRepository.settings.value.httpsOnly
        if (httpsOnly && runCatching { FlintCore.nativeShouldUpgradeToHttps(url) }.getOrDefault(false)) {
            val upgraded = url.replaceFirst(HTTP_SCHEME_RE, "https://")
            if (upgraded != url) {
                pendingFallbackUrl = url
                url = upgraded
            }
        }

        siteShieldDomain = runCatching { Uri.parse(url).host }.getOrNull()
        applySiteZoom()
        loadUrl(url, buildHeaders(url))
    }

    private fun rewriteUrlForPrivacy(url: String): String {
        var out = runCatching { FlintCore.nativeStripTrackingParams(url) }.getOrDefault(url)
        val httpsOnly = SettingsRepository.settings.value.httpsOnly
        if (httpsOnly && runCatching { FlintCore.nativeShouldUpgradeToHttps(out) }.getOrDefault(false)) {
            out = out.replaceFirst(HTTP_SCHEME_RE, "https://")
        }
        return out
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
        originalHttp.replaceFirst(HTTP_SCHEME_RE, "https://")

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

    /** Map a request to the engine's `ResourceType` JNI codes without allocating. */
    private fun resourceTypeFor(request: WebResourceRequest): Int {
        if (request.isForMainFrame) return 0
        val path = request.url.path ?: return 7
        val dot = path.lastIndexOf('.')
        if (dot < 0 || dot >= path.length - 1) return 7
        val ext = path.substring(dot + 1)
        return when {
            ext.equals("js", true) || ext.equals("mjs", true) -> 1
            ext.equals("css", true) -> 3
            ext.equals("png", true) || ext.equals("jpg", true) || ext.equals("jpeg", true) ||
                ext.equals("gif", true) || ext.equals("webp", true) || ext.equals("svg", true) ||
                ext.equals("bmp", true) || ext.equals("ico", true) || ext.equals("avif", true) -> 2
            ext.equals("woff", true) || ext.equals("woff2", true) || ext.equals("ttf", true) ||
                ext.equals("otf", true) || ext.equals("eot", true) -> 4
            ext.equals("mp4", true) || ext.equals("webm", true) || ext.equals("mp3", true) ||
                ext.equals("ogg", true) || ext.equals("wav", true) || ext.equals("m4a", true) ||
                ext.equals("mov", true) || ext.equals("mkv", true) -> 5
            else -> 7
        }
    }

    /** An empty 200 response — the resource "loads" as nothing, i.e. blocked. */
    private fun emptyResponse(): WebResourceResponse =
        WebResourceResponse(
            "application/octet-stream",
            "utf-8",
            ByteArrayInputStream(EMPTY_BYTES),
        )

    companion object {
        private val EMPTY_BYTES = ByteArray(0)
        private val HTTP_SCHEME_RE = Regex("^http://", RegexOption.IGNORE_CASE)
        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
