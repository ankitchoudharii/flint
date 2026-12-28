# Flint architecture

## The shape of it

Flint is two halves that talk over JNI:

```
┌─────────────────────────────────────────────┐
│  Kotlin / Compose shell  (android/)          │
│  MainActivity → BrowserScreen → TabManager   │
│  FlintWebView (system WebView)               │
│  FlintCore  ← external fun declarations      │
└───────────────────┬─────────────────────────┘
                    │  JNI  (libflint_core.so)
┌───────────────────▼─────────────────────────┐
│  Rust engine  (core/, cdylib)                │
│  jni.rs → state::Engine →                    │
│    adblock · downloader · privacy ·          │
│    storage · session · memory                │
└─────────────────────────────────────────────┘
```

The split is deliberate. **Everything bound to the Android UI or the WebView
lifecycle lives in Kotlin** (Activity, WebView, tab view attachment, notifications).
**Everything that is pure logic lives in Rust** (rule matching, downloading,
privacy policy, SQLite, session, memory-saver decisions). The Rust half never
touches an Android type; the Kotlin half never implements engine logic.

## The JNI contract

`core/src/jni.rs` and `android/.../jni/FlintCore.kt` are two halves of one
contract. Every `extern "system" fn Java_dev_flint_browser_jni_FlintCore_<name>`
in Rust has a matching `external fun <name>` in Kotlin, with matching parameter
and return types. Rules when changing either side:

- Rust `extern` fns take `<'local>` + `mut env: JNIEnv<'local>` and return **raw
  pointers** (`jstring`, …) via `.into_raw()` — lifetime-carrying `JString`
  cannot cross the boundary.
- Strings cross as `jstring` → Rust `String` (via `JavaStr: Into<String>`).
- Structured data (bookmarks, headers, session) crosses as **JSON strings**,
  parsed on whichever side needs it. The Kotlin side uses the platform `org.json`.
- `state::Engine` is the single process-wide holder, initialised once by
  `FlintApp` via `nativeInit(dataDir)`.

## Memory saver — the headline

The promise is low RAM. The mechanism:

1. `TabManager` owns one `FlintWebView` per non-blank tab.
2. A ticker (every 30s) asks the Rust `memory::should_sleep` policy which
   background tabs are idle past the threshold.
3. Sleeping a tab **destroys its WebView** (`WebView.destroy()`), freeing the
   renderer process, after stashing `scrollY`. The tab keeps its URL/title.
4. Selecting a slept tab recreates the WebView and reloads, restoring scroll.
5. Active, pinned, and audio-playing tabs are never slept. Because WebView
   exposes no per-tab audio state, `MemorySaver` uses the system-wide
   `AudioManager.isMusicActive` flag: if any audio plays, nothing sleeps.

This is why the Compose UI hosts WebViews in a swappable `FrameLayout`
(`WebViewContainer`) rather than one `AndroidView` per tab — WebViews outlive
the composition and are attached/detached, never owned by it.

## Adblock path

`FlintWebView.shouldInterceptRequest` runs on a background thread for every
subresource. It maps the request to a `ResourceType`, calls
`nativeShouldBlock(url, type)` into the Rust matcher, and returns an empty
`WebResourceResponse` to block or `null` to allow. The matcher keeps a host
fast-path (HashSet) plus full rule parsing; list fetching happens only in
`refresh_blocking` (never on the hot path).

## Privacy path

`FlintWebView.navigate` is the single entry point for sending the user somewhere:
normalize → strip tracking params → attempt HTTPS upgrade (remembering the
original for fallback on `onReceivedError`) → attach main-frame headers (GPC/DNT/
referrer) → `loadUrl`. Third-party cookies are blocked at the `CookieManager`.

## Build pipeline

CI (`.github/workflows/build.yml`) builds the `.so` with `cargo-ndk` into
`jniLibs/arm64-v8a/`, then runs Gradle. Gradle never invokes cargo — the two
builds are decoupled so the Android build stays free of NDK-environment coupling.
R8/minify is intentionally off until a device smoke-test confirms the app runs.

## Adding a JNI function (checklist)

1. Add the Rust logic in the relevant `core/src/<module>/`.
2. Add an `extern "system" fn Java_dev_flint_browser_jni_FlintCore_<name>` in
   `core/src/jni.rs` (raw-pointer return, `<'local>`).
3. Add the matching `external fun <name>` in `FlintCore.kt`.
4. Call it from the shell. Keep JSON shapes stable — the other side parses them.