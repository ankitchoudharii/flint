//! Ad & tracker blocking engine.
//!
//! A compact, allocation-light matcher for EasyList/EasyPrivacy-style
//! network filters, plus public filter-list management with ETag/304 caching.
//! Ported in spirit from Gunwale's `adblock.rs` + `filter_lists.rs`; see the
//! [`rules`] and [`lists`] submodules for the details.
//!
//! The hot path ([`AdblockEngine::should_block`]) runs on every request the
//! WebView makes: it never touches the network or the disk, takes only read
//! locks, and does no heap allocation on the common path. Public lists are
//! fetched and the matcher rebuilt in [`AdblockEngine::refresh_blocking`],
//! which the JNI layer already runs on a background thread.

mod lists;
mod rules;

pub use lists::Tier;

use std::borrow::Cow;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

use parking_lot::RwLock;

use rules::Matcher;

/// What kind of resource a request is for. Mirrors the enum the Kotlin shell sends.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ResourceType {
    MainFrame,
    Script,
    Image,
    Stylesheet,
    Font,
    Media,
    Xhr,
    Other,
}

impl ResourceType {
    pub fn from_jni(v: i32) -> Self {
        match v {
            0 => Self::MainFrame,
            1 => Self::Script,
            2 => Self::Image,
            3 => Self::Stylesheet,
            4 => Self::Font,
            5 => Self::Media,
            6 => Self::Xhr,
            _ => Self::Other,
        }
    }

    pub fn to_jni(self) -> i32 {
        match self {
            Self::MainFrame => 0,
            Self::Script => 1,
            Self::Image => 2,
            Self::Stylesheet => 3,
            Self::Font => 4,
            Self::Media => 5,
            Self::Xhr => 6,
            Self::Other => 7,
        }
    }
}

/// A small, conservative seed list so the blocker does something out of the
/// box, before the first successful refresh. Parsed like any other list.
const SEED_RULES: &str = "\
||doubleclick.net^
||googleadservices.com^
||googlesyndication.com^
||googletagmanager.com^
||googletagservices.com^
||adservice.google.com^
||pagead2.googlesyndication.com^
||googleads.g.doubleclick.net^
||connect.facebook.net^
||analytics.google.com^
||google-analytics.com^
||scorecardresearch.com^
||amazon-adsystem.com^
||adsystem.amazon.com^
||criteo.com^
||criteo.net^
||taboola.com^
||outbrain.com^
||moatads.com^
||adsrvr.org^
||adnxs.com^
||rubiconproject.com^
||pubmatic.com^
||openx.net^
||casalemedia.com^
";

/// Maximum size retained from user-supplied custom rules (256 KiB, as in
/// Gunwale).
const MAX_CUSTOM_RULES_BYTES: usize = 256 * 1024;

/// The part of the engine that the request path reads. Wrapped in an `Arc`
/// so tier changes can rebuild the matcher on a background thread.
struct Shared {
    matcher: RwLock<Matcher>,
}

pub struct AdblockEngine {
    cache_dir: PathBuf,
    blocked: AtomicU64,
    shared: Arc<Shared>,
    site_shields: RwLock<HashMap<String, bool>>,
    /// Accumulated custom-rule text (clamped to [`MAX_CUSTOM_RULES_BYTES`]),
    /// kept so a rebuild after a list refresh re-applies it.
    custom_rules: RwLock<String>,
    tier: RwLock<Tier>,
}

impl AdblockEngine {
    pub fn new(cache_dir: PathBuf) -> Self {
        let tier = read_tier_file(&cache_dir).unwrap_or_default();
        let mut matcher = Matcher::new();
        matcher.add_text(SEED_RULES);
        // Cached lists are NOT loaded here: `refresh_blocking` (called by the
        // shell at startup, on a background thread) rebuilds the matcher from
        // the disk cache right away, keeping app start fast.
        Self {
            cache_dir,
            blocked: AtomicU64::new(0),
            shared: Arc::new(Shared { matcher: RwLock::new(matcher) }),
            site_shields: RwLock::new(HashMap::new()),
            custom_rules: RwLock::new(String::new()),
            tier: RwLock::new(tier),
        }
    }

    /// True when the request for `url` (of type `ty`) should be blocked.
    ///
    /// Checks `site_shields` against both the page origin (when provided) and
    /// the request host so turning Shields Down on a site allows all third-party
    /// resources on that site.
    pub fn should_block(&self, url: &str, ty: ResourceType) -> bool {
        self.should_block_for_page(url, None, ty)
    }

    pub fn should_block_for_page(
        &self,
        url: &str,
        page_domain: Option<&str>,
        ty: ResourceType,
    ) -> bool {
        if ty == ResourceType::MainFrame {
            return false;
        }
        let Some(host) = Self::extract_host(url) else {
            return false;
        };

        let page = page_domain.map(normalize_site).filter(|s| !s.is_empty());
        {
            let shields = self.site_shields.read();
            if let Some(ref p) = page {
                if let Some(enabled) = best_shield(&shields, p) {
                    if !enabled {
                        return false;
                    }
                }
            }
            if let Some(enabled) = best_shield(&shields, &host) {
                if !enabled {
                    return false;
                }
            }
        }

        let matcher = self.shared.matcher.read();
        let blocked = matcher.decide(&host, url, page.as_deref(), ty);
        if blocked {
            self.blocked.fetch_add(1, Ordering::Relaxed);
        }
        blocked
    }

    pub fn is_site_shield_enabled(&self, domain: &str) -> bool {
        let site = normalize_site(domain);
        if site.is_empty() {
            return true;
        }
        let shields = self.site_shields.read();
        best_shield(&shields, &site).unwrap_or(true)
    }

    pub fn blocked_count(&self) -> u64 {
        self.blocked.load(Ordering::Relaxed)
    }

    pub fn reset_blocked_count(&self) {
        self.blocked.store(0, Ordering::Relaxed);
    }

    /// Per-site shield override. `domain` is normalized (lowercased, scheme/
    /// port/path stripped, trailing dot removed).
    pub fn set_site_shield(&self, domain: &str, enabled: bool) {
        let site = normalize_site(domain);
        if site.is_empty() {
            return;
        }
        self.site_shields.write().insert(site, enabled);
    }

    /// Add user custom rules (ABP syntax, same as the public lists). Rules
    /// are compiled immediately; the text is kept (clamped to 256 KiB) so
    /// later list refreshes re-apply them.
    pub fn add_custom_rules(&self, rules: &str) {
        let mut stored = self.custom_rules.write();
        if stored.len() >= MAX_CUSTOM_RULES_BYTES {
            return;
        }
        let room = MAX_CUSTOM_RULES_BYTES - stored.len();
        let mut take = rules;
        if take.len() > room {
            let mut end = room;
            while !take.is_char_boundary(end) {
                end -= 1;
            }
            take = &take[..end];
        }
        if take.trim().is_empty() {
            return;
        }
        stored.push_str(take);
        drop(stored);
        self.shared.matcher.write().add_text(take);
    }

    /// Fetch + parse the configured public filter lists (ETag/304 cached in
    /// `cache_dir`), then rebuild the matcher from seed + cached lists +
    /// custom rules. Blocking network I/O — the JNI layer calls this on a
    /// background thread. Individual list failures are logged, not fatal.
    pub fn refresh_blocking(&self) -> crate::Result<()> {
        let tier = *self.tier.read();
        let summary = lists::refresh_all(&self.cache_dir, tier)?;
        log::info!(
            "adblock refresh ({}): {} updated, {} unchanged, {} missing",
            tier.as_str(),
            summary.updated.len(),
            summary.unchanged.len(),
            summary.missing.len()
        );
        self.rebuild(tier);
        Ok(())
    }

    /// The active list tier.
    pub fn tier(&self) -> Tier {
        *self.tier.read()
    }

    /// Change the list tier (persisted in the cache dir). The matcher is
    /// rebuilt from whatever lists are cached, on a background thread; the
    /// next [`refresh_blocking`](Self::refresh_blocking) fetches the new
    /// tier's lists.
    pub fn set_tier(&self, tier: Tier) {
        *self.tier.write() = tier;
        let _ = std::fs::create_dir_all(&self.cache_dir);
        let _ = std::fs::write(self.cache_dir.join("tier.txt"), tier.as_str());
        let shared = Arc::clone(&self.shared);
        let cache_dir = self.cache_dir.clone();
        let custom = self.custom_rules.read().clone();
        std::thread::spawn(move || {
            let cached = lists::load_cached_lists(&lists::lists_dir(&cache_dir), tier);
            let mut matcher = Matcher::new();
            matcher.add_text(SEED_RULES);
            matcher.add_text(&cached);
            matcher.add_text(&custom);
            log::info!("adblock tier {tier:?}: rebuilt with {} rules", matcher.len());
            *shared.matcher.write() = matcher;
        });
    }

    /// Total number of compiled rules (plain-host fast sets included).
    pub fn rule_count(&self) -> usize {
        self.shared.matcher.read().len()
    }

    pub fn cache_dir(&self) -> &PathBuf {
        &self.cache_dir
    }

    /// Rebuild the matcher from seed + cached lists + custom rules.
    fn rebuild(&self, tier: Tier) {
        let cached = lists::load_cached_lists(&lists::lists_dir(&self.cache_dir), tier);
        let custom = self.custom_rules.read().clone();
        let mut matcher = Matcher::new();
        matcher.add_text(SEED_RULES);
        matcher.add_text(&cached);
        matcher.add_text(&custom);
        let count = matcher.len();
        *self.shared.matcher.write() = matcher;
        log::info!("adblock matcher rebuilt: {count} rules");
    }

    /// Zero-allocation host of a request URL, lowercased when needed.
    fn extract_host(url: &str) -> Option<Cow<'_, str>> {
        let host = rules::http_host_slice(url)?;
        if host.bytes().all(|b| !b.is_ascii_uppercase()) {
            Some(Cow::Borrowed(host))
        } else {
            Some(Cow::Owned(host.to_ascii_lowercase()))
        }
    }
}

/// The enabled flag of the most specific shield override that applies to
/// `host`, or `None` when the user has no override for it.
fn best_shield(shields: &HashMap<String, bool>, host: &str) -> Option<bool> {
    let mut best: Option<(&String, &bool)> = None;
    for (site, enabled) in shields {
        if host_matches_site(host, site) {
            match best {
                None => best = Some((site, enabled)),
                Some((best_site, _)) if site.len() > best_site.len() => best = Some((site, enabled)),
                _ => {}
            }
        }
    }
    best.map(|(_, enabled)| *enabled)
}

/// Whether `host` (lowercased) is `site` or a subdomain of it, respecting
/// label boundaries (`ads.example.com` matches `example.com` but not
/// `notexample.com`).
fn host_matches_site(host: &str, site: &str) -> bool {
    host == site
        || (host.len() > site.len()
            && host.as_bytes()[host.len() - site.len() - 1] == b'.'
            && host.ends_with(site))
}

/// Normalize a shield domain from the shell: lowercase, strip scheme, path,
/// port, trailing dot and a leading `*.`.
fn normalize_site(domain: &str) -> String {
    let mut d = domain.trim().to_ascii_lowercase();
    if let Some(i) = d.find("://") {
        d = d[i + 3..].to_string();
    }
    if let Some(i) = d.find(['/', '?', '#']) {
        d.truncate(i);
    }
    if !d.starts_with('[') {
        if let Some(i) = d.find(':') {
            d.truncate(i);
        }
    }
    d = d.trim_end_matches('.').to_string();
    if let Some(stripped) = d.strip_prefix("*.") {
        d = stripped.to_string();
    }
    d
}

fn read_tier_file(cache_dir: &Path) -> Option<Tier> {
    let text = std::fs::read_to_string(cache_dir.join("tier.txt")).ok()?;
    Tier::from_name(&text)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_engine(tag: &str) -> (AdblockEngine, PathBuf) {
        let dir = std::env::temp_dir().join(format!("flint-adblock-test-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        (AdblockEngine::new(dir.clone()), dir)
    }

    #[test]
    fn shield_normalization_and_matching() {
        assert_eq!(normalize_site("HTTPS://Example.COM:8080/path"), "example.com");
        assert_eq!(normalize_site("*.foo.bar"), "foo.bar");
        assert_eq!(normalize_site("example.com."), "example.com");
        assert!(host_matches_site("ads.example.com", "example.com"));
        assert!(host_matches_site("example.com", "example.com"));
        assert!(!host_matches_site("notexample.com", "example.com"));
        assert!(!host_matches_site("example.com.evil.net", "example.com"));
    }

    #[test]
    fn engine_blocks_seed_counts_and_respects_shields() {
        let (engine, dir) = temp_engine("engine");
        // Seed list blocks out of the box, with counting.
        assert!(engine.should_block("https://doubleclick.net/ad.js", ResourceType::Script));
        assert!(engine.should_block("https://x.googleads.g.doubleclick.net/y", ResourceType::Image));
        assert_eq!(engine.blocked_count(), 2);
        assert!(!engine.should_block("https://example.com/", ResourceType::Script));
        engine.reset_blocked_count();
        assert_eq!(engine.blocked_count(), 0);

        // Shield off for a site allows everything from it (and its subdomains).
        engine.set_site_shield("doubleclick.net", false);
        assert!(!engine.should_block("https://doubleclick.net/ad.js", ResourceType::Script));
        assert!(!engine.should_block("https://sub.doubleclick.net/x", ResourceType::Image));
        assert_eq!(engine.blocked_count(), 0);

        // Shield back on: blocking resumes; a more specific override wins.
        engine.set_site_shield("doubleclick.net", true);
        assert!(engine.should_block("https://doubleclick.net/ad.js", ResourceType::Script));
        engine.set_site_shield("doubleclick.net", false);
        engine.set_site_shield("sub.doubleclick.net", true);
        assert!(engine.should_block("https://sub.doubleclick.net/x", ResourceType::Script));
        assert!(!engine.should_block("https://other.doubleclick.net/x", ResourceType::Script));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn custom_rules_block_and_whitelist() {
        let (engine, dir) = temp_engine("custom");
        engine.add_custom_rules("! my rules\n||mycustom.test^\n@@||ok.mycustom.test^\n");
        assert!(engine.should_block("https://mycustom.test/a.png", ResourceType::Image));
        assert!(engine.should_block("https://deep.mycustom.test/a.png", ResourceType::Image));
        // The exception whitelists the host and its subdomains.
        assert!(!engine.should_block("https://ok.mycustom.test/a.png", ResourceType::Image));
        assert!(!engine.should_block("https://x.ok.mycustom.test/a.png", ResourceType::Image));
        // Custom rules survive a rebuild concept: they are stored as text.
        assert!(engine.custom_rules.read().contains("mycustom.test"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn tier_persistence() {
        let (engine, dir) = temp_engine("tier");
        assert_eq!(engine.tier(), Tier::Balanced);
        engine.set_tier(Tier::Full);
        assert_eq!(engine.tier(), Tier::Full);
        let text = std::fs::read_to_string(dir.join("tier.txt")).unwrap();
        assert_eq!(text, "full");
        // A fresh engine over the same dir reads the tier back.
        let engine2 = AdblockEngine::new(dir.clone());
        assert_eq!(engine2.tier(), Tier::Full);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
