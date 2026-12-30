package dev.flint.browser.web

import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.coroutines.resume

enum class MediaKind { VIDEO, AUDIO }

data class DetectedMedia(
    val url: String,
    val title: String,
    val kind: MediaKind,
)

/**
 * Lightweight, on-demand Quetta-style media sniffer.
 * Runs a single zero-overhead JS inspection only when the user opens
 * the Media & Video sheet — no background polling or extra memory cost.
 */
object MediaSniffer {

    private const val SNIFFER_SCRIPT = """
        (function() {
            var seen = {};
            var out = [];
            function add(url, title, kind) {
                if (!url || typeof url !== 'string') return;
                url = url.trim();
                if (!url || url.startsWith('blob:') || url.startsWith('data:')) return;
                if (seen[url]) return;
                seen[url] = true;
                out.push({ url: url, title: (title || '').trim(), kind: kind });
            }
            var pageTitle = document.title || 'Media';
            document.querySelectorAll('video').forEach(function(v, i) {
                var label = v.getAttribute('title') || v.getAttribute('aria-label') || (pageTitle + ' (Video ' + (i + 1) + ')');
                add(v.currentSrc || v.src, label, 'VIDEO');
                v.querySelectorAll('source').forEach(function(s) {
                    add(s.src, label, 'VIDEO');
                });
            });
            document.querySelectorAll('audio').forEach(function(a, i) {
                var label = a.getAttribute('title') || a.getAttribute('aria-label') || (pageTitle + ' (Audio ' + (i + 1) + ')');
                add(a.currentSrc || a.src, label, 'AUDIO');
                a.querySelectorAll('source').forEach(function(s) {
                    add(s.src, label, 'AUDIO');
                });
            });
            document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]').forEach(function(m) {
                add(m.content, pageTitle, 'VIDEO');
            });
            var mediaExt = /\.(mp4|webm|mkv|m4v|mov|mp3|m4a|ogg|wav|flac)(\?|#|$)/i;
            document.querySelectorAll('a[href]').forEach(function(a) {
                var href = a.href || '';
                if (mediaExt.test(href)) {
                    var isAudio = /\.(mp3|m4a|ogg|wav|flac)(\?|#|$)/i.test(href);
                    add(href, a.textContent || pageTitle, isAudio ? 'AUDIO' : 'VIDEO');
                }
            });
            return JSON.stringify(out.slice(0, 24));
        })();
    """

    suspend fun extract(webView: WebView): List<DetectedMedia> = withContext(Dispatchers.Main) {
        val raw = suspendCancellableCoroutine<String?> { cont ->
            webView.evaluateJavascript(SNIFFER_SCRIPT) { value ->
                if (!cont.isActive) return@evaluateJavascript
                cont.resume(value)
            }
        } ?: return@withContext emptyList()

        val unquoted = unquoteJsJson(raw) ?: return@withContext emptyList()
        runCatching {
            val arr = JSONArray(unquoted)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    if (url.isBlank()) continue
                    val kind = if (obj.optString("kind") == "AUDIO") MediaKind.AUDIO else MediaKind.VIDEO
                    val title = obj.optString("title").ifBlank { DownloadCoordinator.fileNameFromUrl(url) }
                    add(DetectedMedia(url = url, title = title, kind = kind))
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun unquoteJsJson(raw: String): String? {
        if (raw == "null" || raw.isBlank()) return null
        return if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length >= 2) {
            org.json.JSONTokener(raw).nextValue() as? String
        } else {
            raw
        }
    }
}
