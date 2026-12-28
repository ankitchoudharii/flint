//! Public filter-list management: sources, size tiers, and ETag/304-cached
//! fetching with `reqwest` into the engine's cache directory.
//!
//! Ported in spirit from Gunwale's `filter_lists.rs`, adapted to Flint:
//!
//! - one gzip-compressed `lists/<id>.rules.gz` per list holds the sanitized
//!   rules (written atomically via temp file + rename),
//! - `lists/<id>.meta` holds the validator (`ETag` or `Last-Modified`), a
//!   SHA-256 of the stored content, and the last-check timestamp,
//! - a list that fails keeps its previous copy and is simply logged,
//! - lists are not re-fetched more often than [`THROTTLE_SECS`].
//!
//! All of this runs on the thread that calls
//! [`AdblockEngine::refresh_blocking`](super::AdblockEngine::refresh_blocking),
//! never on the request path.

use std::fmt::Write as _;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use super::rules;

/// How often a list is re-fetched at most, in seconds.
const THROTTLE_SECS: i64 = 6 * 3600;
/// The largest single list we accept (compressed on the wire is smaller).
/// (The minimum-rules sanity check lives with `rules::usable_rules`.)
const MAX_LIST_BYTES: usize = 8 * 1024 * 1024;

/// Selectable filter-list size tier. `Compact` is the smallest, `Full` the
/// largest; tiers are cumulative (a tier includes every list of the tiers
/// below it).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default)]
pub enum Tier {
    /// Peter Lowe's list only. Minimal memory, the highest-volume trackers.
    Compact,
    /// The default: ads + privacy lists.
    #[default]
    Balanced,
    /// Everything, including cookie-consent and annoyances lists.
    Full,
}

impl Tier {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Compact => "compact",
            Self::Balanced => "balanced",
            Self::Full => "full",
        }
    }

    pub fn from_name(name: &str) -> Option<Self> {
        match name.trim().to_ascii_lowercase().as_str() {
            "compact" => Some(Self::Compact),
            "balanced" | "standard" => Some(Self::Balanced),
            "full" => Some(Self::Full),
            _ => None,
        }
    }
}

/// One public filter list.
#[derive(Debug, Clone, Copy)]
pub struct Source {
    pub id: &'static str,
    pub name: &'static str,
    pub url: &'static str,
    /// Smallest tier that includes this list.
    pub tier: Tier,
}

pub const SOURCES: &[Source] = &[
    Source {
        id: "peter-lowe",
        name: "Peter Lowe's Ad and Tracking Server List",
        url: "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=0&mimetype=plaintext",
        tier: Tier::Compact,
    },
    Source {
        id: "easylist",
        name: "EasyList",
        url: "https://easylist.to/easylist/easylist.txt",
        tier: Tier::Balanced,
    },
    Source {
        id: "easyprivacy",
        name: "EasyPrivacy",
        url: "https://easylist.to/easylist/easyprivacy.txt",
        tier: Tier::Balanced,
    },
    Source {
        id: "ublock-filters",
        name: "uBlock filters",
        // The whole list; `uAssets/filters/filters.txt` is only part 1 of 11.
        url: "https://ublockorigin.github.io/uAssetsCDN/filters/filters.min.txt",
        tier: Tier::Balanced,
    },
    Source {
        id: "easylist-cookie",
        name: "EasyList Cookie",
        url: "https://secure.fanboy.co.nz/fanboy-cookiemonster.txt",
        tier: Tier::Full,
    },
    Source {
        id: "fanboy-annoyances",
        name: "Fanboy's Annoyances",
        url: "https://secure.fanboy.co.nz/fanboy-annoyance.txt",
        tier: Tier::Full,
    },
];

/// The lists of `tier` and every smaller tier.
pub fn sources_for(tier: Tier) -> impl Iterator<Item = &'static Source> {
    SOURCES.iter().filter(move |source| source.tier <= tier)
}

// ------------------------------------------------------------------ cache files

/// Directory holding the cached lists. `pub(crate)` for the engine.
pub(crate) fn lists_dir(cache_dir: &Path) -> PathBuf {
    cache_dir.join("lists")
}

fn rules_path(dir: &Path, id: &str) -> PathBuf {
    dir.join(format!("{id}.rules.gz"))
}

fn meta_path(dir: &Path, id: &str) -> PathBuf {
    dir.join(format!("{id}.meta"))
}

/// Sidecar metadata for one cached list.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct Meta {
    /// `ETag` or `Last-Modified` value of the last successful fetch.
    #[serde(default)]
    tag: String,
    /// SHA-256 (hex) of the stored rule text.
    #[serde(default)]
    sha256: String,
    /// Unix seconds of the last check (fetch attempt that got an answer).
    #[serde(default)]
    checked_at: i64,
}

fn read_meta(dir: &Path, id: &str) -> Meta {
    std::fs::read(meta_path(dir, id))
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default()
}

fn write_meta(dir: &Path, id: &str, meta: &Meta) -> std::io::Result<()> {
    let bytes = serde_json::to_vec(meta).unwrap_or_default();
    write_atomic(&meta_path(dir, id), &bytes)
}

static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

/// Write `data` to `path` atomically (temp file in the same directory, then
/// rename). Creates parent directories.
fn write_atomic(path: &Path, data: &[u8]) -> std::io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("list");
    let tmp = path.with_file_name(format!(".{name}.{seq}.tmp"));
    let result = (|| {
        std::fs::write(&tmp, data)?;
        std::fs::rename(&tmp, path)
    })();
    if result.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    result
}

fn gzip(data: &[u8]) -> std::io::Result<Vec<u8>> {
    let mut encoder = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
    std::io::Write::write_all(&mut encoder, data)?;
    encoder.finish()
}

fn gunzip_to_string(data: &[u8]) -> Option<String> {
    let mut decoder = flate2::read::GzDecoder::new(data);
    let mut text = String::new();
    std::io::Read::read_to_string(&mut decoder, &mut text).ok()?;
    Some(text)
}

/// Read the stored rules of one list, if present and intact.
fn read_cached_rules(dir: &Path, id: &str) -> Option<String> {
    let bytes = std::fs::read(rules_path(dir, id)).ok()?;
    gunzip_to_string(&bytes)
}

fn sha256_hex(data: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(data);
    let digest = hasher.finalize();
    let mut out = String::with_capacity(64);
    for byte in digest {
        let _ = write!(out, "{byte:02x}");
    }
    out
}

fn now_unix() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

/// Concatenate the cached rules of every list of `tier` (missing lists are
/// skipped). Used to (re)build the matcher without touching the network.
pub(crate) fn load_cached_lists(dir: &Path, tier: Tier) -> String {
    let mut out = String::new();
    for source in sources_for(tier) {
        if let Some(rules) = read_cached_rules(dir, source.id) {
            out.push_str(&rules);
            if !out.ends_with('\n') {
                out.push('\n');
            }
        }
    }
    out
}

// ------------------------------------------------------------------ fetching

/// What one refresh run accomplished, for logging.
#[derive(Debug, Default)]
pub(crate) struct RefreshSummary {
    pub updated: Vec<String>,
    pub unchanged: Vec<String>,
    pub missing: Vec<(String, String)>,
}

enum FetchStatus {
    Updated,
    Unchanged,
    Throttled,
}

/// Fetch (or revalidate) every list of `tier` into `cache_dir`, then return
/// the summary. Blocking: runs on the refresh thread only.
pub(crate) fn refresh_all(cache_dir: &Path, tier: Tier) -> crate::Result<RefreshSummary> {
    let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build()?;
    runtime.block_on(refresh_inner(cache_dir, tier))
}

async fn refresh_inner(cache_dir: &Path, tier: Tier) -> crate::Result<RefreshSummary> {
    let dir = lists_dir(cache_dir);
    let client = reqwest::Client::builder()
        .user_agent(format!(
            "flint-core/{} (Android; +https://github.com/flint-browser/flint)",
            env!("CARGO_PKG_VERSION")
        ))
        .connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(120))
        .redirect(reqwest::redirect::Policy::limited(3))
        .build()?;

    let mut summary = RefreshSummary::default();
    for source in sources_for(tier) {
        match fetch_one(&client, source, &dir).await {
            Ok(FetchStatus::Updated) => summary.updated.push(source.id.to_string()),
            Ok(FetchStatus::Unchanged) | Ok(FetchStatus::Throttled) => summary.unchanged.push(source.id.to_string()),
            Err(e) => {
                log::warn!("filter list {} ({}) didn't come: {e:#}", source.id, source.name);
                summary.missing.push((source.id.to_string(), format!("{e:#}")));
            }
        }
    }
    Ok(summary)
}

async fn fetch_one(client: &reqwest::Client, source: &Source, dir: &Path) -> crate::Result<FetchStatus> {
    let meta = read_meta(dir, source.id);
    let now = now_unix();

    // Throttle: don't hammer the servers on every refresh call.
    if meta.checked_at > 0 && now.saturating_sub(meta.checked_at) < THROTTLE_SECS {
        return Ok(FetchStatus::Throttled);
    }

    let cached = read_cached_rules(dir, source.id);

    let mut request = client.get(source.url);
    if !meta.tag.is_empty() {
        // ETags look like `"…"` or `W/"…"`; anything else we stored was a
        // `Last-Modified` date.
        request = if meta.tag.starts_with('"') || meta.tag.starts_with("W/") {
            request.header(reqwest::header::IF_NONE_MATCH, &meta.tag)
        } else {
            request.header(reqwest::header::IF_MODIFIED_SINCE, &meta.tag)
        };
    }

    let response = request.send().await?;
    let status = response.status();
    if status == reqwest::StatusCode::NOT_MODIFIED {
        write_meta(
            dir,
            source.id,
            &Meta {
                tag: meta.tag.clone(),
                sha256: meta.sha256.clone(),
                checked_at: now,
            },
        )?;
        return Ok(FetchStatus::Unchanged);
    }
    if !status.is_success() {
        anyhow::bail!("HTTP {}", status.as_u16());
    }

    let tag = header_tag(response.headers());
    let mut response = response;
    let mut bytes: Vec<u8> = Vec::new();
    while let Some(chunk) = response.chunk().await? {
        bytes.extend_from_slice(&chunk);
        if bytes.len() > MAX_LIST_BYTES {
            anyhow::bail!("list exceeds {MAX_LIST_BYTES} bytes");
        }
    }
    let text = String::from_utf8(bytes)?;
    let usable = rules::usable_rules(&text).ok_or_else(|| anyhow::anyhow!("response is not a filter list"))?;

    // A fragment served as if it were the whole list: keep the old copy.
    if let Some(ref old) = cached {
        if usable.len() * 4 < old.len() {
            anyhow::bail!("list shrank from {} to {} bytes", old.len(), usable.len());
        }
    }

    if cached.as_deref() == Some(usable.as_str()) {
        write_meta(
            dir,
            source.id,
            &Meta {
                tag,
                sha256: sha256_hex(usable.as_bytes()),
                checked_at: now,
            },
        )?;
        return Ok(FetchStatus::Unchanged);
    }

    let compressed = gzip(usable.as_bytes())?;
    write_atomic(&rules_path(dir, source.id), &compressed)?;
    write_meta(
        dir,
        source.id,
        &Meta {
            tag,
            sha256: sha256_hex(usable.as_bytes()),
            checked_at: now,
        },
    )?;
    Ok(FetchStatus::Updated)
}

/// The revalidation token to store: `ETag` if the server sends one, else
/// `Last-Modified`. Bounded and trimmed like Gunwale does.
fn header_tag(headers: &reqwest::header::HeaderMap) -> String {
    let bounded = |name: reqwest::header::HeaderName| {
        headers
            .get(name)
            .and_then(|v| v.to_str().ok())
            .map(str::trim)
            .filter(|v| !v.is_empty() && v.len() <= 256)
            .map(str::to_string)
    };
    bounded(reqwest::header::ETAG).or_else(|| bounded(reqwest::header::LAST_MODIFIED)).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gzip_roundtrip_and_atomic_cache_write() {
        let dir = std::env::temp_dir().join(format!("flint-lists-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);

        let rules = "! Title: test\n||example.com^\n||test.org^\n";
        let gz = gzip(rules.as_bytes()).unwrap();
        assert_eq!(gunzip_to_string(&gz).as_deref(), Some(rules));
        // The stored form must be smaller than the text for real lists.
        assert!(gz.len() < rules.len() * 2);

        write_atomic(&rules_path(&dir, "x"), &gz).unwrap();
        assert_eq!(read_cached_rules(&dir, "x").as_deref(), Some(rules));

        write_meta(
            &dir,
            "x",
            &Meta {
                tag: "\"abc123\"".to_string(),
                sha256: sha256_hex(rules.as_bytes()),
                checked_at: 42,
            },
        )
        .unwrap();
        let meta = read_meta(&dir, "x");
        assert_eq!(meta.tag, "\"abc123\"");
        assert_eq!(meta.checked_at, 42);
        assert_eq!(meta.sha256, sha256_hex(rules.as_bytes()));

        // load_cached_lists concatenates the known lists of a tier from disk;
        // unknown ids on disk are ignored.
        write_atomic(&rules_path(&dir, "peter-lowe"), &gzip(b"||pl.test^\n").unwrap()).unwrap();
        let compact = load_cached_lists(&dir, Tier::Compact);
        assert_eq!(compact, "||pl.test^\n");
        let balanced = load_cached_lists(&dir, Tier::Balanced);
        assert_eq!(balanced, "||pl.test^\n"); // only peter-lowe is cached of the balanced tier

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn tier_composition() {
        let compact: Vec<_> = sources_for(Tier::Compact).map(|s| s.id).collect();
        let balanced: Vec<_> = sources_for(Tier::Balanced).map(|s| s.id).collect();
        let full: Vec<_> = sources_for(Tier::Full).map(|s| s.id).collect();
        assert_eq!(compact, ["peter-lowe"]);
        assert_eq!(balanced, ["peter-lowe", "easylist", "easyprivacy", "ublock-filters"]);
        assert_eq!(full.len(), SOURCES.len());
        assert!(SOURCES.iter().all(|s| s.url.starts_with("https://")));
        assert_eq!(Tier::from_name("standard"), Some(Tier::Balanced));
        assert_eq!(Tier::from_name(" FULL "), Some(Tier::Full));
        assert_eq!(Tier::default(), Tier::Balanced);
    }
}
