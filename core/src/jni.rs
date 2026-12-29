//! The JNI boundary.
//!
//! Every `extern "system"` function here maps 1:1 to an `external fun` in
//! `dev.flint.browser.jni.FlintCore` on the Kotlin side. Nothing in this file
//! contains browser logic — it only marshals strings/numbers across the boundary
//! and delegates to the engine modules. Keep it thin.
//!
//! Conventions (jni 0.21):
//! - every entry point carries `<'local>` and takes `mut env: JNIEnv<'local>`;
//! - object returns are raw pointers (`jstring`, …) obtained via `.into_raw()`,
//!   because lifetime-checked `JString`/`JObjectArray` can't cross the FFI boundary.

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jdouble, jint, jlong, jstring};
use jni::JNIEnv;

use crate::adblock::{ResourceType, Tier};
use crate::privacy::{PrivacyLevel, PrivacyPolicy};
use crate::state::Engine;
use crate::{memory, privacy, session};

/// Convert a Java string to a Rust `String` (empty on null / non-string).
fn s(env: &mut JNIEnv<'_>, s: JString<'_>) -> String {
    env.get_string(&s).map(String::from).unwrap_or_default()
}

/// Build a fresh Java string from a Rust `String` and hand back the raw pointer.
fn to_jstring(env: &mut JNIEnv<'_>, text: String) -> jstring {
    env.new_string(text).expect("new_string").into_raw()
}

// ---------------------------------------------------------------- lifecycle

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeInit<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    data_dir: JString<'local>,
) -> jboolean {
    let dir = s(&mut env, data_dir);
    match Engine::init(std::path::Path::new(&dir)) {
        Ok(()) => 1,
        Err(e) => {
            log::error!("flint init failed: {e:#}");
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeShutdown<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    Engine::shutdown();
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeBuildInfo<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    to_jstring(&mut env, crate::build_info().to_string())
}

// ------------------------------------------------------------------ adblock

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeAdblockRefresh<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    match Engine::adblock() {
        Some(engine) => {
            std::thread::spawn(move || {
                if let Err(e) = engine.refresh_blocking() {
                    log::warn!("filter list refresh failed: {e:#}");
                }
            });
            1
        }
        None => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeShouldBlock<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    resource_type: jint,
) -> jboolean {
    let Some(engine) = Engine::adblock() else {
        return 0;
    };
    let url = s(&mut env, url);
    let ty = ResourceType::from_jni(resource_type);
    if engine.should_block(&url, ty) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeShouldBlockForPage<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    page_domain: JString<'local>,
    resource_type: jint,
) -> jboolean {
    let Some(engine) = Engine::adblock() else {
        return 0;
    };
    let url = s(&mut env, url);
    let page = s(&mut env, page_domain);
    let ty = ResourceType::from_jni(resource_type);
    let page_opt = if page.is_empty() { None } else { Some(page.as_str()) };
    if engine.should_block_for_page(&url, page_opt, ty) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeBlockedCount<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jint {
    Engine::adblock().map(|e| e.blocked_count() as jint).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeResetBlockedCount<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    if let Some(e) = Engine::adblock() {
        e.reset_blocked_count();
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeSetSiteShield<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    domain: JString<'local>,
    enabled: jboolean,
) {
    if let Some(e) = Engine::adblock() {
        e.set_site_shield(&s(&mut env, domain), enabled != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeGetSiteShield<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    domain: JString<'local>,
) -> jboolean {
    let Some(e) = Engine::adblock() else {
        return 1;
    };
    if e.is_site_shield_enabled(&s(&mut env, domain)) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeSetAdblockTier<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    tier: jint,
) {
    if let Some(e) = Engine::adblock() {
        let t = match tier {
            0 => Tier::Compact,
            2 => Tier::Full,
            _ => Tier::Balanced,
        };
        e.set_tier(t);
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeAddCustomRules<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    rules: JString<'local>,
) {
    if let Some(e) = Engine::adblock() {
        e.add_custom_rules(&s(&mut env, rules));
    }
}

// ------------------------------------------------------------------ privacy

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeStripTrackingParams<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
) -> jstring {
    let url = s(&mut env, url);
    to_jstring(&mut env, privacy::strip_tracking_params(&url))
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeShouldUpgradeToHttps<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
) -> jboolean {
    let url = s(&mut env, url);
    if Engine::privacy().should_upgrade_to_https(&url) {
        1
    } else {
        0
    }
}

/// Returns a JSON object of header name → value, e.g. `{"Sec-GPC":"1","DNT":"1"}`.
#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeRequestHeaders<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    is_third_party: jboolean,
) -> jstring {
    let url = s(&mut env, url);
    let pairs = privacy::request_headers(&Engine::privacy(), &url, is_third_party != 0);
    let map: serde_json::Map<String, serde_json::Value> = pairs
        .into_iter()
        .map(|p| (p.key, serde_json::Value::String(p.value)))
        .collect();
    to_jstring(&mut env, serde_json::Value::Object(map).to_string())
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeSetPrivacyLevel<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    level: jint,
) {
    let prev = Engine::privacy();
    let mut next = PrivacyPolicy::with_level(PrivacyLevel::from_jni(level));
    next.send_dnt = prev.send_dnt;
    next.send_gpc = prev.send_gpc;
    Engine::set_privacy(next);
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeSetSendDoNotTrack<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    enabled: jboolean,
) {
    let mut p = Engine::privacy();
    let on = enabled != 0;
    p.send_dnt = on;
    p.send_gpc = on;
    Engine::set_privacy(p);
}

// ---------------------------------------------------------------- downloader

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadStart<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    file_name: JString<'local>,
) -> jlong {
    let Some(reg) = Engine::downloader() else {
        return -1;
    };
    let url = s(&mut env, url);
    let name = s(&mut env, file_name);
    reg.start(&url, &name).map(|id| id as jlong).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadStartWithCookie<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    file_name: JString<'local>,
    cookie: JString<'local>,
) -> jlong {
    let Some(reg) = Engine::downloader() else {
        return -1;
    };
    let url = s(&mut env, url);
    let name = s(&mut env, file_name);
    let cookie = s(&mut env, cookie);
    let cookie_opt = if cookie.trim().is_empty() {
        None
    } else {
        Some(cookie.as_str())
    };
    reg.start_with_cookie(&url, &name, cookie_opt)
        .map(|id| id as jlong)
        .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadPause<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) {
    if let Some(reg) = Engine::downloader() {
        reg.pause(id as u64);
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadResume<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) {
    if let Some(reg) = Engine::downloader() {
        reg.resume(id as u64);
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadCancel<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) {
    if let Some(reg) = Engine::downloader() {
        reg.cancel(id as u64);
    }
}

/// Returns progress 0.0..=1.0, or -1.0 when unknown.
#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadProgress<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) -> jdouble {
    Engine::downloader()
        .and_then(|reg| reg.progress(id as u64))
        .map(|p| p as jdouble)
        .unwrap_or(-1.0)
}

/// Engine state for a download: 0 Running, 1 Paused, 2 Completed, 3 Cancelled,
/// 4 Failed, -1 unknown. Authoritative — it closes the "chunked downloads never
/// report completion" gap that progress-only inference left open.
#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadState<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) -> jint {
    use crate::downloader::DownloadState;
    match Engine::downloader().and_then(|reg| reg.state(id as u64)) {
        Some(DownloadState::Running) => 0,
        Some(DownloadState::Paused) => 1,
        Some(DownloadState::Completed) => 2,
        Some(DownloadState::Cancelled) => 3,
        Some(DownloadState::Failed) => 4,
        None => -1,
    }
}

/// Absolute path of a download's final file, or "" when unknown / not finished.
#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadPath<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) -> jstring {
    let path = Engine::downloader()
        .and_then(|reg| reg.path(id as u64))
        .map(|p| p.to_string_lossy().into_owned())
        .unwrap_or_default();
    to_jstring(&mut env, path)
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadBytes<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) -> jlong {
    Engine::downloader()
        .and_then(|reg| reg.byte_counts(id as u64))
        .map(|(done, _)| done as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeDownloadTotalBytes<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    id: jlong,
) -> jlong {
    Engine::downloader()
        .and_then(|reg| reg.byte_counts(id as u64))
        .map(|(_, total)| total as jlong)
        .unwrap_or(0)
}

// ------------------------------------------------------------------- storage

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeAddBookmark<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    title: JString<'local>,
) -> jboolean {
    let Some(db) = Engine::db() else { return 0 };
    let (url, title) = (s(&mut env, url), s(&mut env, title));
    db.add_bookmark(&url, &title).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeRemoveBookmark<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
) -> jboolean {
    let Some(db) = Engine::db() else { return 0 };
    db.remove_bookmark(&s(&mut env, url)).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeGetBookmarks<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let json = Engine::db()
        .and_then(|db| db.bookmarks_json().ok())
        .unwrap_or_else(|| "[]".into());
    to_jstring(&mut env, json)
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeAddHistory<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    title: JString<'local>,
) {
    if let Some(db) = Engine::db() {
        let _ = db.add_history(&s(&mut env, url), &s(&mut env, title));
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeSearchHistory<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    query: JString<'local>,
    limit: jint,
) -> jstring {
    let json = Engine::db()
        .and_then(|db| db.search_history_json(&s(&mut env, query), limit as i64).ok())
        .unwrap_or_else(|| "[]".into());
    to_jstring(&mut env, json)
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeClearHistory<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    if let Some(db) = Engine::db() {
        let _ = db.clear_history();
    }
}

// ------------------------------------------------------------------- session

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeSaveSession<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    json: JString<'local>,
) -> jboolean {
    match session::save(&s(&mut env, json)) {
        Ok(()) => 1,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeLoadSession<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let json = session::load().unwrap_or_else(|_| "null".into());
    to_jstring(&mut env, json)
}

// -------------------------------------------------------------------- memory

#[no_mangle]
pub extern "system" fn Java_dev_flint_browser_jni_FlintCore_nativeShouldSleepTab<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    last_used_ms: jlong,
    is_playing_audio: jboolean,
    is_active: jboolean,
    sleep_after_ms: jlong,
    now_ms: jlong,
) -> jboolean {
    let decision = memory::should_sleep(
        last_used_ms as u64,
        is_playing_audio != 0,
        is_active != 0,
        sleep_after_ms as u64,
        now_ms as u64,
    );
    if decision {
        1
    } else {
        0
    }
}