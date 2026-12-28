# Flint

A calm, lightweight browser for **Android 14+**, built the way [Gunwale](https://github.com/Hansolox80/gunwale) is built for the desktop: a small Rust engine on top of the system web view, wrapped in a fast native UI, with **no telemetry, no account, no bloat**.

The whole point is RAM and speed. Flint uses the WebView that already ships with Android, keeps a hard cap on awake tabs, and **destroys the WebView of any tab that has been idle** — stashing its URL and scroll position and recreating it when you come back. Five tabs should stay in the low hundreds of megabytes where Chrome sits in the four figures.

> **Status:** early. The engine and shell are in place; this is a sideload-and-iterate project, not a Play Store release. There is no Play Store involvement by design — Flint is a signed APK you install yourself.

## What it is

- **Engine:** Rust (`core/`), compiled to `libflint_core.so` for `arm64-v8a` via `cargo-ndk`.
- **Shell:** Kotlin + Jetpack Compose (Material 3), a single Activity, the system WebView.
- **Target:** `minSdk 34` (Android 14) / `targetSdk 35` (Android 15), `arm64-v8a` only.
- **Distribution:** a signed APK built by GitHub Actions. No Play Store, no update daemon, no analytics.

## Features (v0.1)

- Tabs with a **memory saver** — idle tabs are slept (WebView destroyed), warm tabs stay instant.
- **Ad & tracker blocking** in Rust, wired into `shouldInterceptRequest`; per-site shield + blocked counter.
- **Privacy engine** — tracking-parameter stripping, HTTPS upgrade with fallback, GPC / DNT / referrer headers, third-party cookie blocking.
- Bookmarks, history, downloads (resume), private-by-isolation data dir, local search-engine picker.
- Material 3, dark/light, edge-to-edge, predictive back.

## Project layout

```
core/                  Rust engine (cdylib loaded over JNI)
  src/
    jni.rs             the JNI boundary — 1:1 with FlintCore.kt
    state.rs           process-wide engine (adblock, db, downloader, privacy)
    adblock/           rule parser + matcher + public filter lists
    downloader/        multi-connection ranged downloads
    privacy/           profiles, param stripping, header policy
    storage/           SQLite (bookmarks, history, downloads, stats)
    session/           tab/session save & restore
    memory/            memory-saver policy
android/               Gradle project (Kotlin + Compose shell)
  app/src/main/java/dev/flint/browser/
    FlintApp.kt        boots the engine
    MainActivity.kt    single Activity
    jni/FlintCore.kt   external fun declarations
    web/               FlintWebView, TabManager, MemorySaver, UrlUtils
    ui/                Compose screens + components
.github/workflows/     build.yml — produces the signed arm64 APK
```

## Building

### Via GitHub Actions (recommended)

Push to `main` (or run the workflow manually). The **Build APK** workflow:

1. installs the Rust `aarch64-linux-android` target + `cargo-ndk`,
2. builds `libflint_core.so` into `jniLibs/arm64-v8a/`,
3. runs `gradle :app:assembleRelease`,
4. uploads `flint-v<version>-arm64.apk` as an artifact.

Download the artifact from the run summary. If the `FLINT_KEYSTORE_BASE64` repository secret is set, the APK is signed with your key; otherwise it is debug-signed (still installable).

### Locally

You need the Android SDK, JDK 17, Rust with the `aarch64-linux-android` target, and `cargo-ndk`:

```sh
# 1. build the engine into jniLibs
cargo ndk -t arm64-v8a -o android/app/src/main/jniLibs build --release --lib flint_core

# 2. build the APK
cd android
gradle :app:assembleRelease     # or : app:assembleDebug
```

Or use the Gradle task that wraps step 1: `gradle :app:rustCore`.

### Installing on a device

```sh
adb install -r flint-v0.1.0-arm64.apk
```

## Signing

Generate a keystore once and add it to the repo as a secret so CI can sign:

```sh
keytool -genkeypair -v -keystore flint.jks -alias flint -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 flint.jks   # -> paste into GitHub secret FLINT_KEYSTORE_BASE64
```

Also set `FLINT_STORE_PASSWORD`, `FLINT_KEY_ALIAS`, `FLINT_KEY_PASSWORD`. Locally, put a `keystore.properties` in `android/` with `FLINT_KEYSTORE=…`, `FLINT_STORE_PASSWORD=…`, `FLINT_KEY_ALIAS=…`, `FLINT_KEY_PASSWORD=…`.

## Privacy stance

Flint makes the network requests a browser must make and nothing else. It asks for `INTERNET`, `ACCESS_NETWORK_STATE`, and `POST_NOTIFICATIONS` — that's the entire permission list. There is no crash reporter, no analytics, no "recommended articles", no account. Your bookmarks, history, and downloads live in a local SQLite file and never leave the device.

## Attribution & license

Flint ports ideas and substantial logic from **Gunwale** by Hansolox80 and contributors, used under its **MIT license**. See `NOTICE`. Flint itself is released under the MIT License.

Gunwale → https://github.com/Hansolox80/gunwale