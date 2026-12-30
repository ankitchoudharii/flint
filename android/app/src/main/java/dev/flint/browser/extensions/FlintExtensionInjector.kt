package dev.flint.browser.extensions

import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * Injects matching Chrome extension content scripts / CSS and userscripts into [WebView],
 * providing a scoped `chrome.storage.local`, `chrome.runtime`, and `GM_*` polyfill bridge.
 */
object FlintExtensionInjector {

    const val BRIDGE_NAME = "__flintExt"

    class JsBridge {
        @JavascriptInterface
        fun get(extId: String, key: String): String? =
            ExtensionRepository.getStorageValue(extId, key)

        @JavascriptInterface
        fun set(extId: String, key: String, value: String) {
            ExtensionRepository.setStorageValue(extId, key, value)
        }

        @JavascriptInterface
        fun remove(extId: String, key: String) {
            ExtensionRepository.removeStorageValue(extId, key)
        }
    }

    fun inject(webView: WebView, url: String?, runAt: RunAt) {
        if (url.isNullOrBlank()) return
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) return
        if (!ExtensionRepository.hasEnabledExtensions()) return

        val injections = ExtensionRepository.injectionsForUrl(url, runAt)
        if (injections.isEmpty()) return

        for (inj in injections) {
            for (css in inj.cssContents) {
                val quotedCss = JSONObject.quote(css)
                val cssScript = """
                    (function(){
                        try {
                            var inject = function() {
                                var target = document.head || document.documentElement;
                                if (!target) return false;
                                var s = document.createElement('style');
                                s.setAttribute('data-flint-ext', ${JSONObject.quote(inj.extensionId)});
                                s.textContent = $quotedCss;
                                target.appendChild(s);
                                return true;
                            };
                            if (!inject()) {
                                document.addEventListener('DOMContentLoaded', inject, { once: true });
                            }
                        } catch(e) {}
                    })();
                """.trimIndent()
                webView.evaluateJavascript(cssScript, null)
            }

            if (inj.jsContents.isNotEmpty()) {
                val combinedJs = inj.jsContents.joinToString("\n;\n")
                val wrapped = wrapWithPolyfill(inj.extensionId, inj.extensionName, combinedJs)
                webView.evaluateJavascript(wrapped, null)
            }
        }
    }

    private fun wrapWithPolyfill(extId: String, extName: String, userCode: String): String {
        val quotedId = JSONObject.quote(extId)
        val quotedName = JSONObject.quote(extName)
        return """
            (function() {
                var __extId = $quotedId;
                var __bridge = window.$BRIDGE_NAME;
                var GM_getValue = function(k, def) {
                    try {
                        if (!__bridge) return def;
                        var raw = __bridge.get(__extId, String(k));
                        return raw === null || raw === undefined ? def : JSON.parse(raw);
                    } catch (e) { return def; }
                };
                var GM_setValue = function(k, v) {
                    try { if (__bridge) __bridge.set(__extId, String(k), JSON.stringify(v === undefined ? null : v)); } catch (e) {}
                };
                var GM_deleteValue = function(k) {
                    try { if (__bridge) __bridge.remove(__extId, String(k)); } catch (e) {}
                };
                var GM_addStyle = function(css) {
                    try {
                        var s = document.createElement('style');
                        s.textContent = css;
                        (document.head || document.documentElement).appendChild(s);
                        return s;
                    } catch (e) { return null; }
                };
                var GM_info = { script: { name: $quotedName } };
                var GM = {
                    getValue: function(k, def) { return Promise.resolve(GM_getValue(k, def)); },
                    setValue: function(k, v) { GM_setValue(k, v); return Promise.resolve(); },
                    deleteValue: function(k) { GM_deleteValue(k); return Promise.resolve(); },
                    addStyle: GM_addStyle,
                    info: GM_info
                };
                var localStore = {
                    get: function(keys, cb) {
                        var out = {};
                        try {
                            if (typeof keys === 'string') {
                                var v = GM_getValue(keys, undefined);
                                if (v !== undefined) out[keys] = v;
                            } else if (Array.isArray(keys)) {
                                for (var i = 0; i < keys.length; i++) {
                                    var v2 = GM_getValue(keys[i], undefined);
                                    if (v2 !== undefined) out[keys[i]] = v2;
                                }
                            } else if (keys && typeof keys === 'object') {
                                for (var k in keys) {
                                    if (Object.prototype.hasOwnProperty.call(keys, k)) {
                                        out[k] = GM_getValue(k, keys[k]);
                                    }
                                }
                            }
                        } catch (e) {}
                        if (typeof cb === 'function') cb(out);
                        return Promise.resolve(out);
                    },
                    set: function(items, cb) {
                        try {
                            if (items && typeof items === 'object') {
                                for (var k in items) {
                                    if (Object.prototype.hasOwnProperty.call(items, k)) {
                                        GM_setValue(k, items[k]);
                                    }
                                }
                            }
                        } catch (e) {}
                        if (typeof cb === 'function') cb();
                        return Promise.resolve();
                    },
                    remove: function(keys, cb) {
                        try {
                            var arr = Array.isArray(keys) ? keys : [keys];
                            for (var i = 0; i < arr.length; i++) GM_deleteValue(arr[i]);
                        } catch (e) {}
                        if (typeof cb === 'function') cb();
                        return Promise.resolve();
                    }
                };
                var __noopListener = { addListener: function() {}, removeListener: function() {}, hasListener: function() { return false; } };
                var chrome = Object.assign({}, window.chrome || {});
                chrome.runtime = {
                    id: __extId,
                    getURL: function(path) { return path || ''; },
                    getManifest: function() { return { name: $quotedName }; },
                    sendMessage: function() { return Promise.resolve(); },
                    onMessage: __noopListener
                };
                chrome.extension = { getURL: chrome.runtime.getURL };
                chrome.storage = { local: localStore, sync: localStore, session: localStore, onChanged: __noopListener };
                chrome.i18n = {
                    getMessage: function() { return ''; },
                    getUILanguage: function() { return navigator.language || 'en'; }
                };
                try {
                    $userCode
                } catch (err) {
                    console.warn('[Flint Extension ' + $quotedName + ']', err);
                }
            })();
        """.trimIndent()
    }
}
