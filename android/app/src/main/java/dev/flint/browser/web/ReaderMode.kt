package dev.flint.browser.web

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * The readable content of a page, as pulled by [ReaderMode.extract].
 * [markdownOrText] is plain text for now — the v1 heuristic only lifts prose;
 * the name leaves room for a markdown-faithful extractor later.
 */
data class ReaderArticle(
    val url: String,
    val title: String,
    val markdownOrText: String,
)

/**
 * Reader mode extraction: runs a self-contained readability heuristic as
 * JavaScript in the page and bridges the result back as a [ReaderArticle].
 *
 * The heuristic (deliberately simple, no external libraries):
 *  1. prefer semantic containers (`<article>`, `<main>`, `[role=main]`, …),
 *  2. otherwise score `div`/`section` blocks by text density — long text,
 *     rich punctuation, many paragraphs, and mostly *not* links,
 *  3. fall back to the whole `<body>` with navigation/chrome stripped.
 *
 * The WebView call must happen on the main thread, so [extract] hops there
 * itself and is safe to call from any dispatcher. It is bounded by
 * [EXTRACT_TIMEOUT_MS]: a page whose renderer never answers the script (or
 * that navigates away mid-extract) can't hang the caller. A null result means
 * "no readable article" — timeout, JS failure, or too little text.
 */
object ReaderMode {

    private const val TAG = "ReaderMode"

    /** Hard ceiling so a wedged renderer can't keep the caller suspended. */
    private const val EXTRACT_TIMEOUT_MS = 8_000L

    /** Reader view is for prose, not entire sites — cap pathological pages. */
    private const val MAX_TEXT_LENGTH = 200_000

    /** Below this the page has nothing worth reading; treat as "no article". */
    private const val MIN_TEXT_LENGTH = 40

    /**
     * Extract the readable article from [webView]'s current page. Resumes with
     * null when there is no usable content (or extraction failed/timed out).
     */
    suspend fun extract(webView: FlintWebView): ReaderArticle? =
        withContext(Dispatchers.Main) {
            withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    webView.evaluateJavascript(READER_SCRIPT) { value ->
                        // The callback may land after the timeout cancelled us.
                        if (!cont.isActive) return@evaluateJavascript
                        cont.resume(parse(value, webView.url))
                    }
                }
            }?.also {
                Log.d(TAG, "extracted ${it.markdownOrText.length} chars from ${it.url}")
            }
        }

    /**
     * Decode the JSON object the injected script returns. The script wraps
     * everything in try/catch and reports `{ok:false, error}` on any failure,
     * so anything unexpected here just means "no article".
     */
    private fun parse(raw: String?, pageUrl: String?): ReaderArticle? {
        if (raw.isNullOrBlank()) return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (!obj.optBoolean("ok", false)) return null
        val text = obj.optString("text").take(MAX_TEXT_LENGTH).trim()
        if (text.length < MIN_TEXT_LENGTH) return null
        return ReaderArticle(
            url = obj.optString("url").ifBlank { pageUrl.orEmpty() },
            title = obj.optString("title").trim(),
            markdownOrText = text,
        )
    }

    /**
     * The extraction script: one IIFE that always evaluates to a JSON object
     * (`{ok:true,url,title,text}` or `{ok:false,error}`) and never throws.
     * Kept dependency-free and defensive — `innerText` falls back to
     * `textContent`, every query is null-checked, and the block scan is
     * bounded so huge DOMs can't stall the page.
     */
    private val READER_SCRIPT = """
        (function () {
          function fail(reason) { return { ok: false, error: String(reason) }; }
          try {
            var d = document;
            if (!d || !d.body) return fail("no body");
            var url = d.URL || (d.location && d.location.href) || "";
            var h1 = d.querySelector("h1");
            var title = (d.title || (h1 && h1.textContent) || "").trim();

            // Everything that is never part of the prose itself.
            var SKIP = "script,style,noscript,iframe,svg,canvas,nav,aside," +
                       "header,footer,form,button,input,select,textarea";

            // Text of an element with page chrome and non-prose removed.
            function cleanText(el) {
              var clone = el.cloneNode(true);
              var junk = clone.querySelectorAll(SKIP);
              for (var i = 0; i < junk.length; i++) {
                if (junk[i].parentNode) junk[i].parentNode.removeChild(junk[i]);
              }
              var t = clone.innerText || clone.textContent || "";
              return t.replace(/[ \t\u00a0]+/g, " ").trim();
            }

            // Higher = more likely to be the main content: long, punctuation-
            // rich, paragraph-heavy, and mostly *not* links.
            function score(el) {
              var text = el.innerText || "";
              var len = text.length;
              if (len < 120) return 0;
              var links = el.querySelectorAll("a");
              var linkLen = 0;
              for (var i = 0; i < links.length; i++) {
                linkLen += (links[i].innerText || "").length;
              }
              var punctuation = (text.match(/[,.;:!?]/g) || []).length;
              var paragraphs = el.querySelectorAll("p").length;
              return len * (1 - linkLen / len) + punctuation * 8 + paragraphs * 25;
            }

            var pool = [];
            var SEMANTIC = ["article", "main", "[role=main]", ".post", ".article",
                            ".entry", ".entry-content", ".post-content", "#content"];
            for (var s = 0; s < SEMANTIC.length; s++) {
              var found = d.querySelectorAll(SEMANTIC[s]);
              for (var j = 0; j < found.length; j++) pool.push(found[j]);
            }
            // Bounded scan of generic containers: only those with real
            // paragraph structure are candidates.
            var blocks = d.querySelectorAll("div,section");
            var scanned = 0;
            for (var b = 0; b < blocks.length && scanned < 1500; b++, scanned++) {
              if (blocks[b].querySelectorAll("p").length >= 3) pool.push(blocks[b]);
            }

            var best = null;
            var bestScore = 0;
            for (var i2 = 0; i2 < pool.length; i2++) {
              var sc = score(pool[i2]);
              if (sc > bestScore) { bestScore = sc; best = pool[i2]; }
            }

            var text = null;
            if (best && bestScore >= 250) text = cleanText(best);
            if (!text || text.length < 80) text = cleanText(d.body);
            if (!text || text.length < 40) return fail("no readable text");

            text = text.replace(/\n{3,}/g, "\n\n").trim();
            return { ok: true, url: url, title: title, text: text };
          } catch (e) {
            return fail((e && e.message) || e);
        }
        })()
    """.trimIndent()
}