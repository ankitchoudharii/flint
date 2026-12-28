//! Per-site privacy exceptions, host normalisation, and local-network detection.
//!
//! Ported from Gunwale's `privacy.rs` (exceptions + host normalisation) and
//! `navigation.rs` (`is_local_host`).
//!
//! Exceptions live in a process-global store rather than inside
//! [`crate::privacy::PrivacyPolicy`]: the policy must stay const-constructible
//! for the engine's global `static` (see `state::ENGINE`), and a heap-allocated
//! map cannot be built in a `const fn`. A global store also means per-site
//! choices survive profile switches, mirroring Gunwale, where `apply_profile`
//! deliberately preserves `site_exceptions`.

use std::collections::BTreeMap;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::sync::LazyLock;

use parking_lot::RwLock;
use url::Url;

/// Maximum number of per-site exceptions the store keeps (same cap Gunwale
/// uses for its paused-site list).
pub const MAX_SITE_EXCEPTIONS: usize = 1_000;

/// Per-site overrides that relax individual protections on one host.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct SiteException {
    /// HTTPS-Only mode does not upgrade this host from `http://` to `https://`.
    pub allow_http: bool,
    /// Tracking-parameter stripping is disabled on this host.
    pub allow_tracking_params: bool,
}

impl SiteException {
    /// True when no override is set (entry can be pruned from the store).
    pub fn is_empty(&self) -> bool {
        !self.allow_http && !self.allow_tracking_params
    }
}

/// The global per-site exception store, keyed by normalised host.
static SITE_EXCEPTIONS: LazyLock<RwLock<BTreeMap<String, SiteException>>> =
    LazyLock::new(Default::default);

/// Normalise a host key: trim, strip trailing dots, lowercase, strip a leading
/// `www.` prefix, and validate hostname characters and length.
///
/// Returns `None` for anything that is not plausibly a host (empty, too long,
/// or holding characters that cannot appear in one).
pub fn normalize_host(host: &str) -> Option<String> {
    let trimmed = host.trim().trim_end_matches('.').to_ascii_lowercase();
    let normalized = trimmed.strip_prefix("www.").unwrap_or(&trimmed);
    if normalized.is_empty()
        || normalized.len() > 253
        || normalized.starts_with('.')
        || !normalized
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | ':' | '[' | ']'))
    {
        return None;
    }
    Some(normalized.to_string())
}

/// Accepts either a full URL or a bare host name; returns the normalised host.
pub fn extract_host(url_or_host: &str) -> Option<String> {
    if let Ok(parsed) = Url::parse(url_or_host) {
        return parsed.host_str().and_then(normalize_host);
    }
    normalize_host(url_or_host)
}

/// Set the per-site exception for `host`; an empty `ex` clears the entry.
///
/// Returns `false` when the host cannot be normalised or the store is full.
pub fn set_site_exception(host: &str, ex: SiteException) -> bool {
    let Some(key) = normalize_host(host) else {
        return false;
    };
    let mut map = SITE_EXCEPTIONS.write();
    if ex.is_empty() {
        map.remove(&key);
        return true;
    }
    if map.contains_key(&key) || map.len() < MAX_SITE_EXCEPTIONS {
        map.insert(key, ex);
        true
    } else {
        false
    }
}

/// Remove the exception for `host` (a no-op when there is none).
pub fn clear_site_exception(host: &str) {
    let Some(key) = normalize_host(host) else {
        return;
    };
    SITE_EXCEPTIONS.write().remove(&key);
}

/// The effective exception for `host` (normalising `www.` and case); empty when
/// nothing is stored for it.
pub fn site_exception(host: &str) -> SiteException {
    let Some(key) = normalize_host(host) else {
        return SiteException::default();
    };
    SITE_EXCEPTIONS.read().get(&key).copied().unwrap_or_default()
}

/// Snapshot of every stored exception, for the shield UI / JNI export.
pub fn all_site_exceptions() -> Vec<(String, SiteException)> {
    SITE_EXCEPTIONS
        .read()
        .iter()
        .map(|(host, ex)| (host.clone(), *ex))
        .collect()
}

/// How many exceptions are currently stored.
pub fn site_exception_count() -> usize {
    SITE_EXCEPTIONS.read().len()
}

// ------------------------------------------------------------- local network

/// `localhost`, loopback, private and link-local addresses keep `http://`.
pub fn is_local_host(host: &str) -> bool {
    let h = host.trim_matches(['[', ']']).to_ascii_lowercase();
    // `localhost.` is the same name, written to its end.
    let h = h.strip_suffix('.').unwrap_or(&h);
    if h == "localhost" || h.ends_with(".localhost") || h.ends_with(".local") {
        return true;
    }
    h.parse().is_ok_and(is_local_ip)
}

/// Whether an address belongs to this computer or its own network, and not to
/// the Internet.
pub fn is_local_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_local_v4(v4),
        IpAddr::V6(v6) => inner_v4(v6).map_or_else(|| is_local_v6(v6), is_local_v4),
    }
}

fn is_local_v4(ip: Ipv4Addr) -> bool {
    let [a, b, ..] = ip.octets();
    // 0.x, 100.64.x to 100.127.x (shared by the customers of a provider, and
    // by VPNs), and all from 224 on: multicast, reserved and broadcast.
    ip.is_loopback()
        || ip.is_private()
        || ip.is_link_local()
        || a == 0
        || (a == 100 && b & 0xc0 == 64)
        || a >= 224
}

fn is_local_v6(ip: Ipv6Addr) -> bool {
    let first = ip.segments()[0];
    // This computer, unique local, link and site local, multicast, and a
    // translator of the own network.
    ip.is_loopback()
        || ip.is_unspecified()
        || (first & 0xfe00) == 0xfc00
        || (first & 0xff80) == 0xfe80
        || (first & 0xff00) == 0xff00
        || ip.segments()[..3] == [0x64, 0xff9b, 1]
}

/// The older address that a newer one only wraps: `::ffff:127.0.0.1`,
/// `::127.0.0.1`, the one of a translator (`64:ff9b::7f00:1`) and of 6to4
/// (`2002:7f00:1::`).
fn inner_v4(ip: Ipv6Addr) -> Option<Ipv4Addr> {
    let from = |high: u16, low: u16| Ipv4Addr::from((u32::from(high) << 16) | u32::from(low));
    match ip.segments() {
        [0, 0, 0, 0, 0, 0, 0, 0 | 1] => None,
        [0, 0, 0, 0, 0, 0 | 0xffff, high, low] | [0x64, 0xff9b, 0, 0, 0, 0, high, low]
        | [0x2002, high, low, ..] => Some(from(high, low)),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_host_canonicalises_and_validates() {
        assert_eq!(normalize_host("WWW.Shop.Example."), Some("shop.example".into()));
        assert_eq!(normalize_host("  Example.COM  "), Some("example.com".into()));
        assert_eq!(normalize_host("sub.domain.org"), Some("sub.domain.org".into()));
        assert_eq!(normalize_host(""), None);
        assert_eq!(normalize_host("   "), None);
        assert_eq!(normalize_host("bad host"), None);
        assert_eq!(normalize_host(".leading-dot.example"), None);
        assert_eq!(normalize_host(&"a".repeat(254)), None);
    }

    #[test]
    fn extract_host_takes_urls_or_bare_hosts() {
        assert_eq!(extract_host("https://www.News.Org/story?x=1"), Some("news.org".into()));
        assert_eq!(extract_host("News.Org."), Some("news.org".into()));
        assert_eq!(extract_host("http://127.0.0.1:8080/x"), Some("127.0.0.1".into()));
        assert_eq!(extract_host("not a url"), None);
    }

    #[test]
    fn local_host_detection_covers_names_and_embedded_v4() {
        for local in [
            "localhost",
            "LocalHost.",
            "app.localhost",
            "printer.local",
            "127.0.0.1",
            "::1",
            "192.168.1.5",
            "10.1.2.3",
            "172.16.5.4",
            "169.254.1.1",
            "100.64.1.1",
            "0.0.0.0",
            "224.0.0.1",
            "::ffff:127.0.0.1",
            "64:ff9b::127.0.0.1",
            "2002:c0a8:1::",
            "fc00::1",
            "fe80::1",
        ] {
            assert!(is_local_host(local), "{local} must be local");
        }
        for public in [
            "example.com",
            "8.8.8.8",
            "100.128.0.1",  // just outside the CGNAT range
            "172.32.0.1",   // just outside the private range
            "1.1.1.1",
            "2001:4860:4860::8888",
        ] {
            assert!(!is_local_host(public), "{public} must not be local");
        }
    }
}
