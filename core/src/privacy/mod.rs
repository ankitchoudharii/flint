//! Privacy profiles, tracking-parameter stripping, and request-header policy.
//!
//! Ported from Gunwale's `privacy.rs`, adapted to what a Rust core driving
//! Android's system WebView can actually enforce:
//!
//! - **Profiles** — [`PrivacyLevel::Standard`], [`PrivacyLevel::Strict`],
//!   [`PrivacyLevel::Custom`] (plus [`PrivacyLevel::Balanced`], the engine
//!   default) with per-level defaults, mirroring Gunwale's presets.
//! - **Per-site exceptions** — `allow_http` (HTTPS-Only bypass) and
//!   `allow_tracking_params`, held in a process-global store
//!   ([`set_site_exception`] & co.) so they survive profile switches. See the
//!   `exceptions` submodule.
//! - **Tracking-parameter stripping** — a much larger list than the old
//!   baseline: the whole `utm_*` and `__utm*` families plus ~60 exact ad-network
//!   click IDs (`fbclid`, `gclid`, `dclid`, `msclkid`, `twclid`, `ttclid`,
//!   `igshid`, `mc_cid`, `mc_eid`, `_ga`, `spm`, ...). Non-tracking parameters
//!   keep their exact original encoding and the fragment is untouched. See the
//!   `trackers` submodule.
//! - **HTTPS-Only mode** — [`PrivacyPolicy::should_upgrade_to_https`] and the
//!   richer [`PrivacyPolicy::https_upgrade_target`], with local-network and
//!   per-site `allow_http` exemptions.
//! - **Request headers** — Global Privacy Control (`Sec-GPC: 1`), `DNT: 1`,
//!   `Upgrade-Insecure-Requests: 1`, and a `Referrer-Policy` that tightens to
//!   `same-origin` for third-party requests under `Strict`. See
//!   [`request_headers`].
//!
//! ## Deliberately not ported (system-WebView limits)
//!
//! Gunwale's JavaScript shields — canvas/audio/hardware/WebGL/WebGPU
//! fingerprinting resistance, WebRTC IP masking, hardware-sensor blocking,
//! beacon/ping stripping, and the clipboard/geolocation permission guards —
//! have no hook in Android's system WebView: this core cannot inject page
//! scripts, and those APIs either do not exist in WebView at all (WebRTC,
//! sensors) or belong to the OS permission system. They are therefore absent
//! here rather than silently ignored. Third-party cookie blocking is *not* a
//! header either: the shell must apply [`PrivacyPolicy::block_third_party_cookies`]
//! via `CookieManager.setAcceptThirdPartyCookies`.

mod exceptions;
mod trackers;

pub use exceptions::{
    all_site_exceptions, clear_site_exception, extract_host, is_local_host, is_local_ip,
    normalize_host, set_site_exception, site_exception, site_exception_count, MAX_SITE_EXCEPTIONS,
    SiteException,
};

/// A single HTTP header to attach to a request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HeaderPair {
    pub key: String,
    pub value: String,
}

impl HeaderPair {
    pub fn new(key: impl Into<String>, value: impl Into<String>) -> Self {
        Self {
            key: key.into(),
            value: value.into(),
        }
    }
}

/// Broad privacy posture. Mapped from the JNI int the Kotlin shell sends.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum PrivacyLevel {
    Standard,
    Strict,
    Custom,
    #[default]
    Balanced,
}

impl PrivacyLevel {
    pub fn from_jni(v: i32) -> Self {
        match v {
            0 => Self::Standard,
            1 => Self::Strict,
            2 => Self::Custom,
            _ => Self::Balanced,
        }
    }

    /// The inverse of [`from_jni`], for the settings UI.
    pub fn to_jni(self) -> i32 {
        match self {
            Self::Standard => 0,
            Self::Strict => 1,
            Self::Custom => 2,
            Self::Balanced => 3,
        }
    }
}

/// The engine's full privacy posture.
///
/// Every field is a plain scalar so [`PrivacyPolicy::standard`] stays a
/// `const fn` (the global engine state initialises a `static` with it); that is
/// also why per-site exceptions live in the global store in [`exceptions`]
/// instead of in this struct.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PrivacyPolicy {
    pub level: PrivacyLevel,
    /// HTTPS-Only mode: upgrade `http://` navigations to `https://`.
    pub upgrade_https: bool,
    /// Signalled to the shell, which applies it via `CookieManager`.
    pub block_third_party_cookies: bool,
    /// Mirror of the stripping switch for the settings UI; the engine-side
    /// stripping itself is [`strip_tracking_params`] (free function, used
    /// directly by the JNI layer) or [`PrivacyPolicy::strip_tracking_params_for`]
    /// (policy-gated).
    pub strip_tracking_params: bool,
    pub send_gpc: bool,
    pub send_dnt: bool,
    /// Send an explicit `Referrer-Policy` header rather than leaving the
    /// WebView default in place.
    pub strict_referrer: bool,
}

impl Default for PrivacyPolicy {
    fn default() -> Self {
        Self::standard()
    }
}

impl PrivacyPolicy {
    /// `const` so the global engine state can initialise it in a `static`.
    pub const fn standard() -> Self {
        Self {
            level: PrivacyLevel::Standard,
            upgrade_https: true,
            block_third_party_cookies: true,
            strip_tracking_params: true,
            send_gpc: true,
            send_dnt: true,
            strict_referrer: true,
        }
    }

    /// Apply a preset profile. `Standard` and `Balanced` share the everyday
    /// defaults above; `Strict` turns every toggle the core can enforce up;
    /// `Custom` starts from the same defaults and lets the shell flip
    /// individual toggles from there (the fields are `pub`). Per-site
    /// exceptions live in the global store and are unaffected by profile
    /// changes — Gunwale's `apply_profile` preserves them the same way.
    pub fn with_level(level: PrivacyLevel) -> Self {
        let mut p = Self::standard();
        p.level = level;
        match level {
            PrivacyLevel::Standard | PrivacyLevel::Balanced => {}
            PrivacyLevel::Strict => {
                // Maximum built-in hardening across every core-enforceable
                // toggle (Gunwale's `strict()` presets the JS shields too;
                // those are not portable to the system WebView).
                p.send_gpc = true;
                p.send_dnt = true;
                p.block_third_party_cookies = true;
                p.strict_referrer = true;
            }
            PrivacyLevel::Custom => {}
        }
        p
    }

    /// True when HTTPS-Only mode should rewrite `url` from `http://` to
    /// `https://`. Local-network hosts and per-site `allow_http` exceptions
    /// are exempt; see [`https_upgrade_target`](Self::https_upgrade_target)
    /// for the rewritten URL.
    pub fn should_upgrade_to_https(&self, url: &str) -> bool {
        self.https_upgrade_target(url).is_some()
    }

    /// If HTTPS-Only mode should upgrade `url` from `http://` to `https://`,
    /// return the upgraded URL; otherwise `None`.
    ///
    /// Already-HTTPS and non-HTTP(S) URLs, local-network hosts, and hosts with
    /// a per-site `allow_http` exception are all left alone. The shell keeps
    /// its own temporary "continue over HTTP" session allowlist on top of this
    /// (Gunwale passes one in as `temp_allowed_hosts`).
    pub fn https_upgrade_target(&self, url: &str) -> Option<String> {
        if !self.upgrade_https {
            return None;
        }
        let mut parsed = url::Url::parse(url).ok()?;
        if parsed.scheme() != "http" {
            return None;
        }
        let host = parsed.host_str()?;
        if is_local_host(host) {
            return None;
        }
        if site_exception(host).allow_http {
            return None;
        }
        parsed.set_scheme("https").ok()?;
        Some(parsed.into())
    }

    /// True when plain HTTP is acceptable for `url_or_host` under the current
    /// HTTPS-Only setting — local hosts and per-site `allow_http` exceptions
    /// included. The shell uses this to decide whether an HTTPS-Only failure
    /// needs an interstitial or can just load.
    pub fn is_http_allowed(&self, url_or_host: &str) -> bool {
        if !self.upgrade_https {
            return true;
        }
        let Some(host) = extract_host(url_or_host) else {
            // Not a recognisable host: let the engine decide, as it always has.
            return true;
        };
        is_local_host(&host) || site_exception(&host).allow_http
    }

    /// [`strip_tracking_params`] gated on this policy's switch, so a policy
    /// with `strip_tracking_params = false` never rewrites URLs.
    pub fn strip_tracking_params_for(&self, url: &str) -> String {
        if !self.strip_tracking_params {
            return url.to_string();
        }
        strip_tracking_params(url)
    }
}

/// Compile-time guard: `standard()` must stay const-constructible because
/// `state::ENGINE` initialises a `static` with it. If this line ever fails to
/// compile, a non-const field was added to [`PrivacyPolicy`].
const _: PrivacyPolicy = PrivacyPolicy::standard();

/// Remove tracking parameters from an `http(s)` URL, preserving everything else.
///
/// Functional query parameters keep their exact original encoding (no
/// re-encoding round-trip), and the fragment is untouched. Non-HTTP(S) schemes
/// (`flint://`, `about:`, `file:`), URLs with nothing to strip, and
/// unparseable strings are returned unchanged. Hosts carrying a per-site
/// `allow_tracking_params` exception are exempt.
///
/// This free function is what the JNI layer calls directly; it does not see a
/// policy. Gate it on [`PrivacyPolicy::strip_tracking_params`] via
/// [`PrivacyPolicy::strip_tracking_params_for`] where a policy is at hand.
pub fn strip_tracking_params(url: &str) -> String {
    let Ok(mut parsed) = url::Url::parse(url) else {
        return url.to_string();
    };
    if !matches!(parsed.scheme(), "http" | "https") {
        return url.to_string();
    }
    let Some(raw_query) = parsed.query() else {
        return url.to_string();
    };
    if parsed
        .host_str()
        .is_some_and(|host| site_exception(host).allow_tracking_params)
    {
        return url.to_string();
    }

    // Rebuild the query from the raw segments so kept parameters keep their
    // exact original bytes (`+` stays `+`, `%20` stays `%20`, ...).
    let mut kept: Vec<&str> = Vec::new();
    let mut changed = false;

    for segment in raw_query.split('&') {
        if segment.is_empty() {
            continue;
        }
        let raw_key = segment.split_once('=').map_or(segment, |(k, _)| k);
        let decoded_key = trackers::percent_decode_lossy(raw_key);
        if trackers::is_tracking_param(&decoded_key) {
            changed = true;
        } else {
            kept.push(segment);
        }
    }

    if !changed {
        return url.to_string();
    }

    if kept.is_empty() {
        parsed.set_query(None);
    } else {
        parsed.set_query(Some(&kept.join("&")));
    }
    parsed.into()
}

/// Headers to attach to a main-frame request.
///
/// - `Sec-GPC: 1` and `DNT: 1` when the policy asks for them.
/// - `Upgrade-Insecure-Requests: 1` under HTTPS-Only mode, so servers learn
///   the browser prefers HTTPS even on requests that are not upgraded.
/// - `Referrer-Policy`: `strict-origin-when-cross-origin` by default,
///   tightened to `same-origin` for third-party requests under `Strict`, or
///   `no-referrer-when-downgrade` when [`PrivacyPolicy::strict_referrer`] is
///   off.
///
/// Third-party cookie blocking is *not* a header (the old baseline's
/// `Sec-Fetch-Site: same-site` was spoofed fetch metadata and is gone): the
/// shell applies [`PrivacyPolicy::block_third_party_cookies`] via
/// `CookieManager.setAcceptThirdPartyCookies`.
pub fn request_headers(policy: &PrivacyPolicy, _url: &str, is_third_party: bool) -> Vec<HeaderPair> {
    let mut headers = Vec::with_capacity(4);
    if policy.send_gpc {
        headers.push(HeaderPair::new("Sec-GPC", "1"));
    }
    if policy.send_dnt {
        headers.push(HeaderPair::new("DNT", "1"));
    }
    if policy.upgrade_https {
        headers.push(HeaderPair::new("Upgrade-Insecure-Requests", "1"));
    }
    let referrer_policy = if is_third_party && policy.level == PrivacyLevel::Strict {
        "same-origin"
    } else if policy.strict_referrer {
        "strict-origin-when-cross-origin"
    } else {
        "no-referrer-when-downgrade"
    };
    headers.push(HeaderPair::new("Referrer-Policy", referrer_policy));
    headers
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::{Mutex, MutexGuard};

    /// The exception store is process-global; serialise every test that
    /// mutates it so they cannot interfere.
    static STORE_LOCK: Mutex<()> = Mutex::new(());

    fn store_guard() -> MutexGuard<'static, ()> {
        STORE_LOCK.lock().unwrap_or_else(|e| e.into_inner())
    }

    // ---------------------------------------------------------------- policy

    #[test]
    fn standard_is_const_default_and_balanced_matches_it() {
        // The `const _` assertion at module scope already proves constness;
        // here we pin the runtime values.
        let s = PrivacyPolicy::standard();
        assert_eq!(s.level, PrivacyLevel::Standard);
        assert!(s.upgrade_https);
        assert!(s.block_third_party_cookies);
        assert!(s.strip_tracking_params);
        assert!(s.send_gpc);
        assert!(s.send_dnt);
        assert!(s.strict_referrer);
        assert_eq!(PrivacyPolicy::default(), s);
        // Balanced carries the same toggles as Standard; only the level label
        // differs (`with_level` always stamps the requested level).
        let balanced = PrivacyPolicy::with_level(PrivacyLevel::Balanced);
        assert_eq!(balanced.level, PrivacyLevel::Balanced);
        let toggles = |p: &PrivacyPolicy| {
            (
                p.upgrade_https,
                p.block_third_party_cookies,
                p.strip_tracking_params,
                p.send_gpc,
                p.send_dnt,
                p.strict_referrer,
            )
        };
        assert_eq!(toggles(&balanced), toggles(&s));
        assert_eq!(PrivacyPolicy::with_level(PrivacyLevel::Standard), s);
    }

    #[test]
    fn with_level_applies_presets_and_jni_mapping_round_trips() {
        let strict = PrivacyPolicy::with_level(PrivacyLevel::Strict);
        assert_eq!(strict.level, PrivacyLevel::Strict);
        assert!(strict.send_gpc && strict.send_dnt);
        assert!(strict.block_third_party_cookies);
        assert!(strict.strict_referrer);
        assert!(strict.upgrade_https && strict.strip_tracking_params);

        let custom = PrivacyPolicy::with_level(PrivacyLevel::Custom);
        assert_eq!(custom.level, PrivacyLevel::Custom);

        for level in [
            PrivacyLevel::Standard,
            PrivacyLevel::Strict,
            PrivacyLevel::Custom,
            PrivacyLevel::Balanced,
        ] {
            assert_eq!(PrivacyLevel::from_jni(level.to_jni()), level);
        }
        assert_eq!(PrivacyLevel::from_jni(0), PrivacyLevel::Standard);
        assert_eq!(PrivacyLevel::from_jni(1), PrivacyLevel::Strict);
        assert_eq!(PrivacyLevel::from_jni(2), PrivacyLevel::Custom);
        assert_eq!(PrivacyLevel::from_jni(9), PrivacyLevel::Balanced);
        assert_eq!(PrivacyLevel::default(), PrivacyLevel::Balanced);
    }

    #[test]
    fn header_pair_new_stores_key_and_value() {
        let p = HeaderPair::new("Sec-GPC", "1");
        assert_eq!(p.key, "Sec-GPC");
        assert_eq!(p.value, "1");
    }

    // -------------------------------------------------------------- headers

    #[test]
    fn request_headers_carry_gpc_dnt_uir_and_referrer_policy() {
        let std = PrivacyPolicy::with_level(PrivacyLevel::Standard);
        let h = request_headers(&std, "https://example.com/", false);
        assert!(h.contains(&HeaderPair::new("Sec-GPC", "1")));
        assert!(h.contains(&HeaderPair::new("DNT", "1")));
        assert!(h.contains(&HeaderPair::new("Upgrade-Insecure-Requests", "1")));
        assert_eq!(
            h.iter().find(|p| p.key == "Referrer-Policy").map(|p| p.value.as_str()),
            Some("strict-origin-when-cross-origin")
        );
        // No spoofed fetch metadata any more.
        assert!(!h.iter().any(|p| p.key == "Sec-Fetch-Site"));
    }

    #[test]
    fn strict_tightens_third_party_referrer_only() {
        let strict = PrivacyPolicy::with_level(PrivacyLevel::Strict);
        let third = request_headers(&strict, "https://ads.example/pixel.js", true);
        assert_eq!(
            third.iter().find(|p| p.key == "Referrer-Policy").map(|p| p.value.as_str()),
            Some("same-origin")
        );
        let first = request_headers(&strict, "https://example.com/", false);
        assert_eq!(
            first.iter().find(|p| p.key == "Referrer-Policy").map(|p| p.value.as_str()),
            Some("strict-origin-when-cross-origin")
        );
    }

    #[test]
    fn header_toggles_are_respected() {
        let quiet = PrivacyPolicy {
            send_gpc: false,
            send_dnt: false,
            upgrade_https: false,
            strict_referrer: false,
            ..PrivacyPolicy::standard()
        };
        let h = request_headers(&quiet, "https://example.com/", true);
        assert!(!h.iter().any(|p| p.key == "Sec-GPC"));
        assert!(!h.iter().any(|p| p.key == "DNT"));
        assert!(!h.iter().any(|p| p.key == "Upgrade-Insecure-Requests"));
        assert_eq!(
            h.iter().find(|p| p.key == "Referrer-Policy").map(|p| p.value.as_str()),
            Some("no-referrer-when-downgrade")
        );
    }

    // ------------------------------------------------------------- stripping

    #[test]
    fn strip_removes_trackers_and_preserves_functional_parts() {
        assert_eq!(
            strip_tracking_params(
                "https://example.com/article?id=42&utm_source=hn&UTM_MEDIUM=social&fbclid=abc&q=hello%20world#comments"
            ),
            "https://example.com/article?id=42&q=hello%20world#comments"
        );
        assert_eq!(
            strip_tracking_params("https://youtu.be/dQw4w9WgXcQ?si=tracker123&t=45"),
            "https://youtu.be/dQw4w9WgXcQ?t=45"
        );
        assert_eq!(
            strip_tracking_params("https://example.com/page?utm_campaign=spring&gclid=1&gbraid=2&wbraid=3&dclid=4"),
            "https://example.com/page"
        );
        // Fragment kept, no trailing `?`.
        assert_eq!(
            strip_tracking_params("https://example.com/post?mc_cid=1&mc_eid=2&guccounter=1&guce_referrer=a#top"),
            "https://example.com/post#top"
        );
        // The whole Gunwale list is stripped case-insensitively.
        let all_trackers = "https://example.com/p?keep=1&msclkid=1&igshid=1&igsh=1&_hsenc=1&_hsmi=1\
            &yclid=1&twclid=1&ttclid=1&mkt_tok=1&oly_enc_id=1&oly_anon_id=1&vero_id=1&vero_conv=1\
            &s_cid=1&spm=1&ref_src=1&ref_url=1&wickedid=1&epik=1&sc_cid=1&_openstat=1&rb_clickid=1\
            &guce_referrer_sig=1&utm_custom_tag=1&bare";
        assert_eq!(strip_tracking_params(all_trackers), "https://example.com/p?keep=1&bare");
    }

    #[test]
    fn strip_handles_families_encoded_keys_and_odd_queries() {
        // Whole families via prefix.
        assert_eq!(
            strip_tracking_params("https://example.com/?utm_a=1&utm_b=2&page=3"),
            "https://example.com/?page=3"
        );
        assert_eq!(
            strip_tracking_params("https://example.com/?__utma=x&__utmz=y&id=7"),
            "https://example.com/?id=7"
        );
        // Classic GA and modern GA params.
        assert_eq!(
            strip_tracking_params("https://example.com/?_ga=2.1&ga_source=newsletter&id=9"),
            "https://example.com/?id=9"
        );
        // Percent-encoded tracking keys are still recognised.
        assert_eq!(
            strip_tracking_params("https://example.com/p?%66bclid=1&keep=2"),
            "https://example.com/p?keep=2"
        );
        // Kept values keep their exact encoding; `+` is not turned into `%2B`.
        assert_eq!(
            strip_tracking_params("https://example.com/s?q=a+b&utm_source=x"),
            "https://example.com/s?q=a+b"
        );
        // Case-insensitive matching; empty query leaves a bare `/`.
        assert_eq!(
            strip_tracking_params("https://example.com/?FBCLID=1&GCLID=2&MC_EID=3"),
            "https://example.com/"
        );
        // A tracking key with no `=` still counts.
        assert_eq!(
            strip_tracking_params("https://example.com/?utm_source&keep=1"),
            "https://example.com/?keep=1"
        );
    }

    #[test]
    fn strip_leaves_clean_and_non_http_urls_untouched() {
        let clean = "https://example.com/search?q=rust%20lang&page=2#results";
        assert_eq!(strip_tracking_params(clean), clean);
        assert_eq!(strip_tracking_params("flint://settings?utm_source=test"), "flint://settings?utm_source=test");
        assert_eq!(strip_tracking_params("about:blank"), "about:blank");
        assert_eq!(
            strip_tracking_params("file:///tmp/index.html?utm_source=x"),
            "file:///tmp/index.html?utm_source=x"
        );
        assert_eq!(strip_tracking_params("not a url"), "not a url");
        // No query at all.
        assert_eq!(
            strip_tracking_params("https://example.com/path#frag"),
            "https://example.com/path#frag"
        );
    }

    #[test]
    fn strip_honours_per_site_exception_and_policy_gate() {
        let _g = store_guard();
        let url = "https://legacy.example/?utm_source=x&id=1";
        assert_eq!(strip_tracking_params(url), "https://legacy.example/?id=1");

        assert!(set_site_exception(
            "legacy.example",
            SiteException {
                allow_tracking_params: true,
                ..SiteException::default()
            }
        ));
        // The exception survives `www.` / case differences: the URL comes back
        // byte-for-byte unchanged, tracking params included.
        assert_eq!(
            strip_tracking_params("https://www.LEGACY.example/?utm_source=x&id=1"),
            "https://www.LEGACY.example/?utm_source=x&id=1"
        );
        clear_site_exception("legacy.example");
        assert_eq!(strip_tracking_params(url), "https://legacy.example/?id=1");

        // Policy gate.
        let off = PrivacyPolicy {
            strip_tracking_params: false,
            ..PrivacyPolicy::standard()
        };
        assert_eq!(off.strip_tracking_params_for(url), url);
        let on = PrivacyPolicy::standard();
        assert_eq!(on.strip_tracking_params_for(url), "https://legacy.example/?id=1");
    }

    // ----------------------------------------------------------- HTTPS-Only

    #[test]
    fn https_upgrade_rules_handle_public_local_and_exceptions() {
        let _g = store_guard();
        let policy = PrivacyPolicy::standard();

        // Off -> never upgrades.
        let off = PrivacyPolicy {
            upgrade_https: false,
            ..PrivacyPolicy::standard()
        };
        assert!(!off.should_upgrade_to_https("http://example.com/a"));
        assert!(off.is_http_allowed("http://example.com/a"));

        // Already HTTPS or non-HTTP -> never upgrades.
        assert!(!policy.should_upgrade_to_https("https://example.com/a"));
        assert!(!policy.should_upgrade_to_https("flint://settings"));
        assert!(!policy.should_upgrade_to_https("about:blank"));

        // Public HTTP upgrades cleanly (scheme matched case-insensitively,
        // unlike the old `starts_with("http://")` baseline).
        assert_eq!(
            policy.https_upgrade_target("http://example.com/path?x=1#sec").as_deref(),
            Some("https://example.com/path?x=1#sec")
        );
        assert_eq!(
            policy.https_upgrade_target("http://8.8.8.8/test").as_deref(),
            Some("https://8.8.8.8/test")
        );
        assert!(policy.should_upgrade_to_https("http://example.com"));

        // Local hosts are always bypassed.
        for local in [
            "http://localhost:3000/api",
            "http://app.localhost/dev",
            "http://127.0.0.1:8080/",
            "http://[::1]:8080/",
            "http://192.168.1.25/admin",
            "http://10.0.0.5/status",
            "http://172.16.0.10/dashboard",
            "http://printer.local/",
            "http://[::ffff:192.168.0.1]/",
        ] {
            assert!(!policy.should_upgrade_to_https(local), "{local} must not upgrade");
            assert!(policy.is_http_allowed(local), "{local} must be allowed");
        }

        // Permanent per-site exception bypasses (normalising `www.`).
        assert!(set_site_exception(
            "www.intranet.example.net",
            SiteException {
                allow_http: true,
                ..SiteException::default()
            }
        ));
        assert!(!policy.should_upgrade_to_https("http://www.intranet.example.net/"));
        assert!(policy.is_http_allowed("intranet.example.net"));
        assert!(policy.is_http_allowed("http://intranet.example.net/x"));
        clear_site_exception("intranet.example.net");
        assert!(policy.should_upgrade_to_https("http://www.intranet.example.net/"));
    }

    // ---------------------------------------------------------- exceptions

    #[test]
    fn exception_store_sets_gets_and_clears() {
        let _g = store_guard();
        let ex = SiteException {
            allow_http: true,
            allow_tracking_params: true,
        };
        assert!(set_site_exception("store.example", ex));
        // Lookups normalise case and `www.`.
        assert_eq!(site_exception("WWW.Store.EXAMPLE"), ex);
        assert_eq!(site_exception("store.example."), ex);
        assert!(site_exception("unknown.example").is_empty());
        assert!(site_exception("not a host!").is_empty());

        // An empty exception removes the entry.
        assert!(set_site_exception("store.example", SiteException::default()));
        assert!(site_exception("store.example").is_empty());

        // Invalid hosts are rejected.
        assert!(!set_site_exception("", ex));
        assert!(!set_site_exception("bad host", ex));
    }

    #[test]
    fn exception_store_is_capped_and_exportable() {
        let _g = store_guard();
        clear_all_exceptions();
        for i in 0..(MAX_SITE_EXCEPTIONS + 50) {
            let host = format!("site{i}.example");
            let accepted = set_site_exception(
                &host,
                SiteException {
                    allow_http: true,
                    ..SiteException::default()
                },
            );
            if i < MAX_SITE_EXCEPTIONS {
                assert!(accepted, "{host} should be accepted");
            } else {
                assert!(!accepted, "{host} should be rejected past the cap");
            }
        }
        assert_eq!(site_exception_count(), MAX_SITE_EXCEPTIONS);
        let all = all_site_exceptions();
        assert_eq!(all.len(), MAX_SITE_EXCEPTIONS);
        assert!(all.iter().all(|(_, ex)| ex.allow_http));
        clear_all_exceptions();
        assert_eq!(site_exception_count(), 0);
    }

    fn clear_all_exceptions() {
        for (host, _) in all_site_exceptions() {
            clear_site_exception(&host);
        }
    }
}
