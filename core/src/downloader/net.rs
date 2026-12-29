//! HTTP plumbing shared by the single-stream and multi-part paths: client
//! construction, manual redirect following, a tiny same-origin cookie jar, and
//! `Range` / `Content-Range` parsing.
//!
//! Port of Gunwale's `call_following_redirects` / `apply_common_headers` /
//! `open_download` to async `reqwest`.

use std::collections::HashMap;
use std::time::Duration;

use anyhow::{bail, Context, Result};
use parking_lot::Mutex;
use reqwest::header;
use reqwest::{Client, RequestBuilder, Response};
use url::Url;

use super::control::DownloadControl;

/// Maximum manual redirect hops (CDN chains can be long, browsers allow ~20).
const MAX_REDIRECTS: usize = 10;

// Cookie jar bounds: a download never needs more, and the jar must stay small.
const MAX_COOKIE_ORIGINS: usize = 32;
const MAX_COOKIES_PER_ORIGIN: usize = 32;

pub(crate) fn build_client() -> Result<Client> {
    Client::builder()
        .user_agent(concat!(
            "Mozilla/5.0 (Linux; Android 14) Flint/",
            env!("CARGO_PKG_VERSION")
        ))
        // Redirects are followed manually (see `fetch`): CDN hops carry signed
        // URLs, and every worker has to re-issue the same Range header and
        // cookies on each hop.
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(15))
        // Per read, reset after every successful chunk: catches a stalled
        // server without ever cutting off a download that makes progress.
        .read_timeout(Duration::from_secs(60))
        // Byte-range math needs the raw bytes: transparent gzip/brotli decoding
        // would shift every offset and corrupt the file.
        .no_gzip()
        .no_brotli()
        .build()
        .context("failed to build HTTP client")
}

/// The answer to the first request, which already brings the file from its
/// first byte. `answer` is `Some` when the server answered with the file
/// itself, so worker 0 (or the single stream) can start reading right away.
pub(crate) struct Opened {
    pub(crate) final_url: String,
    pub(crate) total: Option<u64>,
    pub(crate) supports_range: bool,
    pub(crate) answer: Option<Response>,
}

/// Ask for the file at once, from its first byte on: the answer tells the size
/// and whether the server sends parts, so no probe round trip is needed.
///
/// A server that rejects the `Range` header itself (405/416/501) or answers a
/// `206` that does not start at byte 0 (a poisoned cache) is asked once more,
/// plainly, before the download is declared impossible.
pub(crate) async fn fetch_opened(
    client: &Client,
    jar: &CookieJar,
    control: &DownloadControl,
    url: &str,
) -> Result<Opened> {
    let mut range: Option<&str> = Some("bytes=0-");
    loop {
        let (final_url, resp) = fetch(client, jar, control, url, range).await?;
        let status = resp.status().as_u16();
        if status == 206 && continues_at(&resp, 0, None) {
            return Ok(Opened {
                final_url,
                total: content_range_total(&resp),
                supports_range: true,
                answer: Some(resp),
            });
        }
        if status == 200 {
            return Ok(Opened {
                final_url,
                total: parse_content_length(&resp),
                supports_range: accepts_ranges(&resp),
                answer: Some(resp),
            });
        }
        if range.is_some()
            && (matches!(status, 405 | 416 | 501) || (status == 206 && !continues_at(&resp, 0, None)))
        {
            // The server rejected the Range header (or answered a part from the
            // wrong place): ask plainly once more.
            range = None;
            continue;
        }
        bail!("HTTP status {status}");
    }
}

/// GET `url`, following up to [`MAX_REDIRECTS`] redirects manually.
///
/// Every hop carries the `Range` header (307/308 keep the method and range;
/// 302/303 re-issue the GET with it, which is what CDNs expect) and the stored
/// cookies — but only to the origin that stored them, so a session cookie is
/// never leaked to a CDN host (the isolation Gunwale enforces with
/// `same_origin`). Returns the final URL and the response.
pub(crate) async fn fetch(
    client: &Client,
    jar: &CookieJar,
    control: &DownloadControl,
    url: &str,
    range: Option<&str>,
) -> Result<(String, Response)> {
    let mut current = url.to_string();
    for _ in 0..=MAX_REDIRECTS {
        if control.is_cancelled() {
            bail!("cancelled");
        }
        let base = Url::parse(&current).context("invalid URL")?;
        let mut req = client.get(base.as_str());
        req = jar.attach(&base, req);
        req = req.header(header::ACCEPT_ENCODING, "identity");
        if let Some(range) = range {
            req = req.header(header::RANGE, range);
        }
        let resp = tokio::select! {
            res = req.send() => res.context("request failed")?,
            // A connect or header wait against a silent server must not hold a
            // cancel hostage until the socket timeout expires.
            _ = control.cancelled() => bail!("cancelled"),
        };
        jar.harvest(&base, &resp);
        if resp.status().is_redirection() {
            let Some(location) = resp
                .headers()
                .get(header::LOCATION)
                .and_then(|v| v.to_str().ok())
                .map(str::trim)
                .filter(|s| !s.is_empty())
            else {
                // A redirect without a target: hand the answer back as-is.
                return Ok((current, resp));
            };
            let next = base.join(location).context("invalid redirect target")?;
            if !matches!(next.scheme(), "http" | "https") {
                bail!("refusing redirect to `{}` scheme", next.scheme());
            }
            current = next.to_string();
            continue;
        }
        return Ok((current, resp));
    }
    bail!("too many redirects (more than {MAX_REDIRECTS})")
}

/// A tiny same-origin cookie jar for downloads.
///
/// The public API cannot receive cookies from the shell, so the engine keeps
/// what `Set-Cookie` hands it during redirects and the final answer, and plays
/// it back only to the origin that set it. Attributes (`Domain`, `Path`,
/// `Expires`, …) are deliberately ignored: strict origin matching is the safe
/// default and matches how the rest of the engine treats third parties.
#[derive(Default)]
pub(crate) struct CookieJar {
    inner: Mutex<HashMap<String, Vec<(String, String)>>>,
}

impl CookieJar {
    /// Pre-seed cookies from an HTTP `Cookie:` header string (e.g. from WebView).
    pub(crate) fn seed_header(&self, target: &Url, cookie_header: &str) {
        let mut parsed: Vec<(String, String)> = Vec::new();
        for pair in cookie_header.split(';') {
            let Some((name, val)) = pair.split_once('=') else { continue };
            let (name, val) = (name.trim(), val.trim());
            if name.is_empty() || name.chars().any(|c| c.is_control()) || val.chars().any(|c| c.is_control()) {
                continue;
            }
            parsed.push((name.to_string(), val.to_string()));
        }
        if parsed.is_empty() {
            return;
        }
        let key = origin_key(target);
        let mut jar = self.inner.lock();
        if jar.len() >= MAX_COOKIE_ORIGINS && !jar.contains_key(&key) {
            jar.clear();
        }
        let entry = jar.entry(key).or_default();
        for (name, val) in parsed {
            match entry.iter_mut().find(|(n, _)| *n == name) {
                Some(slot) => slot.1 = val,
                None => entry.push((name, val)),
            }
        }
        if entry.len() > MAX_COOKIES_PER_ORIGIN {
            let excess = entry.len() - MAX_COOKIES_PER_ORIGIN;
            entry.drain(..excess);
        }
    }

    /// Add the stored cookies of `target`'s origin to `req`, if any.
    fn attach(&self, target: &Url, req: RequestBuilder) -> RequestBuilder {
        let jar = self.inner.lock();
        let Some(cookies) = jar.get(&origin_key(target)) else {
            return req;
        };
        if cookies.is_empty() {
            return req;
        }
        let value = cookies
            .iter()
            .map(|(name, val)| format!("{name}={val}"))
            .collect::<Vec<_>>()
            .join("; ");
        req.header(header::COOKIE, value)
    }

    /// Store every `Set-Cookie` of `resp` under the origin of `source`.
    fn harvest(&self, source: &Url, resp: &Response) {
        let mut parsed: Vec<(String, String)> = Vec::new();
        for value in resp.headers().get_all(header::SET_COOKIE) {
            let Ok(text) = value.to_str() else { continue };
            // Only the `name=value` pair matters; attributes are ignored.
            let Some(pair) = text.split(';').next() else { continue };
            let Some((name, val)) = pair.split_once('=') else { continue };
            let (name, val) = (name.trim(), val.trim());
            if name.is_empty() || val.is_empty() {
                continue;
            }
            if name.chars().any(|c| c.is_control()) || val.chars().any(|c| c.is_control()) {
                continue;
            }
            parsed.push((name.to_string(), val.to_string()));
        }
        if parsed.is_empty() {
            return;
        }
        let key = origin_key(source);
        let mut jar = self.inner.lock();
        if jar.len() >= MAX_COOKIE_ORIGINS && !jar.contains_key(&key) {
            // Bound the memory: drop everything rather than grow without limit.
            jar.clear();
        }
        let entry = jar.entry(key).or_default();
        for (name, val) in parsed {
            match entry.iter_mut().find(|(n, _)| *n == name) {
                Some(slot) => slot.1 = val,
                None => entry.push((name, val)),
            }
        }
        if entry.len() > MAX_COOKIES_PER_ORIGIN {
            let excess = entry.len() - MAX_COOKIES_PER_ORIGIN;
            entry.drain(..excess);
        }
    }
}

fn origin_key(url: &Url) -> String {
    format!(
        "{}://{}:{}",
        url.scheme(),
        url.host_str().unwrap_or_default(),
        url.port_or_known_default().unwrap_or(0),
    )
}

pub(crate) fn parse_content_length(resp: &Response) -> Option<u64> {
    resp.headers()
        .get(header::CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse().ok())
}

/// Total file size from a `Content-Range: bytes 0-99/1000` header (`*` unknown).
pub(crate) fn content_range_total(resp: &Response) -> Option<u64> {
    resp.headers()
        .get(header::CONTENT_RANGE)
        .and_then(|v| v.to_str().ok())
        .and_then(parse_range_total)
}

fn parse_range_total(value: &str) -> Option<u64> {
    let (_, total) = value.split_once('/')?;
    let total = total.trim();
    if total == "*" {
        return None;
    }
    total.parse().ok()
}

/// First byte and file size (when known) of the part a `206` answer carries.
pub(crate) fn parse_content_range(value: &str) -> Option<(u64, Option<u64>)> {
    let range = value.trim().strip_prefix("bytes")?;
    let start = range.split_once('-')?.0.trim().parse().ok()?;
    Some((start, parse_range_total(range)))
}

/// Whether a `206` answer really starts at `offset` of the file being
/// downloaded. Anything else (a cache that returns another part, a file
/// replaced by one of another size, no `Content-Range` at all) would corrupt
/// the file in silence.
pub(crate) fn continues_at(resp: &Response, offset: u64, total: Option<u64>) -> bool {
    resp.headers()
        .get(header::CONTENT_RANGE)
        .and_then(|v| v.to_str().ok())
        .and_then(parse_content_range)
        .is_some_and(|(start, size)| {
            start == offset && size.is_none_or(|size| total.is_none_or(|total| size == total))
        })
}

/// Whether the server announced byte-range support.
pub(crate) fn accepts_ranges(resp: &Response) -> bool {
    resp.headers()
        .get(header::ACCEPT_RANGES)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.to_ascii_lowercase().contains("bytes"))
}

/// Whether the answer announces a chunked body (no `Content-Length`, but a
/// well-defined end). Used by the single stream to tell a finished file from a
/// connection that hung up early.
pub(crate) fn is_chunked(resp: &Response) -> bool {
    resp.headers().contains_key(header::TRANSFER_ENCODING)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn content_range_is_read_whole() {
        assert_eq!(parse_content_range("bytes 100-199/1000"), Some((100, Some(1000))));
        assert_eq!(parse_content_range("bytes 0-0/*"), Some((0, None)));
        assert_eq!(parse_content_range("bytes */1000"), None);
        assert_eq!(parse_content_range("items 0-1/2"), None);
        assert_eq!(parse_content_range(""), None);
    }

    #[test]
    fn range_total_parses_or_rejects() {
        assert_eq!(parse_range_total("bytes 0-99/12345"), Some(12345));
        assert_eq!(parse_range_total("bytes 0-99/*"), None);
        assert_eq!(parse_range_total("no-slash"), None);
    }

    #[test]
    fn origin_keys_match_scheme_host_and_port() {
        let a = Url::parse("https://example.com:443/a").unwrap();
        let b = Url::parse("https://example.com/b").unwrap();
        let c = Url::parse("https://cdn.example.net/b").unwrap();
        let d = Url::parse("http://example.com:8080/b").unwrap();
        assert_eq!(origin_key(&a), origin_key(&b), "default port is implicit");
        assert_ne!(origin_key(&a), origin_key(&c), "different host");
        assert_ne!(origin_key(&b), origin_key(&d), "different scheme/port");
    }
}