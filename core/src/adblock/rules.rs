//! EasyList / EasyPrivacy network-filter parsing and matching.
//!
//! Ported in spirit from Gunwale's `adblock.rs`, but with a self-contained
//! compact matcher (Flint does not depend on the `adblock` crate). Supported
//! subset of the ABP filter syntax used by the public lists:
//!
//! - domain anchors `||example.com^`, pipe anchors `|` (left/right),
//!   wildcards `*`, separator `^`,
//! - type options `$script`, `$image`, `$stylesheet`, `$font`, `$media`,
//!   `$xmlhttprequest`, `$document`, plus `$third-party` / `$first-party`
//!   (acknowledged but not enforced — `should_block` has no page origin),
//! - exception (whitelist) rules `@@…`, comments `!…`, `[Adblock Plus 2.0]`
//!   header lines,
//! - uBlock `!#if` / `!#else` / `!#endif` environment directives,
//! - `$badfilter` cancelling a plain `||host^` rule.
//!
//! Cosmetic (`##`), script-injection (`#%#`) and redirect/`removeparam`
//! rules are dropped: Flint only does network blocking.
//!
//! # Matching model
//!
//! Three tiers, cheapest first, all allocation-free on the request path:
//!
//! 1. **Plain hosts** — rules that are exactly `||host^` (or `@@||host^`)
//!    live in `HashSet`s of lowercased domains. A request host is tested
//!    label-by-label against the set (at most ~7 hash lookups, no allocs).
//! 2. **Host-anchored rules** — everything with a `||host` anchor or a
//!    literal `scheme://host` prefix is indexed by host; only the suffixes
//!    of the request host are probed.
//! 3. **Hostless rules** — path/pattern rules with no host constraint,
//!    scanned linearly with a type-mask check and a longest-literal
//!    `contains` prefilter before any globbing.
//!
//! Whitelist wins: if any exception rule matches, the request is allowed
//! regardless of block rules (ABP/uBlock semantics).

use std::collections::{HashMap, HashSet};

use super::ResourceType;

// ------------------------------------------------------------------ resource types

const TY_DOCUMENT: u16 = 1 << 0;
const TY_SCRIPT: u16 = 1 << 1;
const TY_IMAGE: u16 = 1 << 2;
const TY_STYLESHEET: u16 = 1 << 3;
const TY_FONT: u16 = 1 << 4;
const TY_MEDIA: u16 = 1 << 5;
const TY_XHR: u16 = 1 << 6;
const TY_OTHER: u16 = 1 << 7;

fn type_bit(ty: ResourceType) -> u16 {
    match ty {
        ResourceType::MainFrame => TY_DOCUMENT,
        ResourceType::Script => TY_SCRIPT,
        ResourceType::Image => TY_IMAGE,
        ResourceType::Stylesheet => TY_STYLESHEET,
        ResourceType::Font => TY_FONT,
        ResourceType::Media => TY_MEDIA,
        ResourceType::Xhr => TY_XHR,
        ResourceType::Other => TY_OTHER,
    }
}

// ------------------------------------------------------------------ host extraction

/// Zero-allocation host extractor for `http(s)://`, `ws(s)://` URLs.
/// Strips userinfo, port, path/query/fragment and trailing dots without
/// calling `Url::parse`. Ported from Gunwale's `http_host_slice`.
pub(crate) fn http_host_slice(raw: &str) -> Option<&str> {
    let after_scheme = strip_http_scheme(raw.trim())?;
    let bytes = after_scheme.as_bytes();
    let (mut start, mut end) = (0, bytes.len());
    let mut colon = None;
    let mut colons = 0;
    let mut has_space = false;
    for (i, &b) in bytes.iter().enumerate() {
        match b {
            b'/' | b'?' | b'#' | b'\\' => {
                end = i;
                break;
            }
            b'@' => (start, colon, colons, has_space) = (i + 1, None, 0, false),
            b':' => (colon, colons) = (Some(i), colons + 1),
            0..=b' ' | 0x7f => has_space = true,
            _ => {}
        }
    }
    if start == end || has_space {
        return None;
    }
    if bytes[start] == b'[' {
        return ipv6_host(&after_scheme[start..end]);
    }
    if colons > 1 {
        return None;
    }
    let host_end = colon.unwrap_or(end);
    if colon.is_some_and(|c| !bytes[c + 1..end].iter().all(u8::is_ascii_digit)) {
        return None;
    }
    let host = after_scheme[start..host_end].trim_end_matches('.');
    (!host.is_empty()).then_some(host)
}

fn strip_http_scheme(raw: &str) -> Option<&str> {
    let b = raw.as_bytes();
    if b.len() >= 8 && b[..8].eq_ignore_ascii_case(b"https://") {
        Some(&raw[8..])
    } else if b.len() >= 7 && b[..7].eq_ignore_ascii_case(b"http://") {
        Some(&raw[7..])
    } else if b.len() >= 6 && b[..6].eq_ignore_ascii_case(b"wss://") {
        Some(&raw[6..])
    } else if b.len() >= 5 && b[..5].eq_ignore_ascii_case(b"ws://") {
        Some(&raw[5..])
    } else {
        None
    }
}

/// `[::1]` out of `[::1]:8080`.
fn ipv6_host(host_port: &str) -> Option<&str> {
    let close = host_port.find(']')?;
    if close <= 1 {
        return None;
    }
    let rest = &host_port[close + 1..];
    if !rest.is_empty() && !rest.strip_prefix(':')?.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    Some(&host_port[..=close])
}

/// Characters that `^` (the ABP separator) matches, plus end-of-string.
fn is_separator(b: u8) -> bool {
    matches!(
        b,
        b' ' | b'\t' | b'\r' | b'\n' | b'"' | b'\'' | b'<' | b'>' | b'{' | b'}' | b'/' | b'?' | b':' | b';' | b'=' | b'`'
            | b'#'
    )
}

// ------------------------------------------------------------------ parsing

/// Party constraint for `$third-party` / `$first-party` options.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Party {
    Any,
    ThirdParty,
    FirstParty,
}

/// One compiled network filter.
pub(crate) struct Rule {
    /// Pattern after anchor stripping. For `||` rules this still contains
    /// the host part; `rest_start` says where the host part ends.
    body: String,
    /// Normalized (lowercased, `*.`-stripped) host of a `||` rule. Doubles
    /// as the by-host index key.
    anchor_host: Option<String>,
    /// Index key for rules without a `||` anchor but a literal
    /// `scheme://host` prefix at the very start of the pattern.
    index_host: Option<String>,
    /// `body[..rest_start]` is the host part (only meaningful with `anchor_host`).
    rest_start: u32,
    left_anchor: bool,
    right_anchor: bool,
    /// 0 = any resource type; otherwise the allowed type bits.
    ty_mask: u16,
    /// Excluded resource type bits (from `~script`, `~image`, etc.).
    neg_ty_mask: u16,
    party: Party,
    /// Page domains where this rule applies (`$domain=a.com|b.com`). Empty = any.
    include_domains: Vec<String>,
    /// Page domains excluded from this rule (`$domain=~a.com`).
    exclude_domains: Vec<String>,
    is_exception: bool,
    /// Longest literal run (>= 4 chars) of the matchable pattern part, for a
    /// cheap `contains` prefilter. Empty when there is none.
    literal: String,
}

impl Rule {
    fn matches_context(&self, host: &str, page_host: Option<&str>, bit: u16) -> bool {
        if self.ty_mask != 0 && self.ty_mask & bit == 0 {
            return false;
        }
        if self.neg_ty_mask & bit != 0 {
            return false;
        }
        match self.party {
            Party::Any => {}
            Party::ThirdParty => {
                if let Some(page) = page_host {
                    if !is_third_party(host, page) {
                        return false;
                    }
                }
            }
            Party::FirstParty => {
                let Some(page) = page_host else {
                    return false;
                };
                if is_third_party(host, page) {
                    return false;
                }
            }
        }
        if !self.include_domains.is_empty() {
            let Some(page) = page_host else {
                return false;
            };
            if !self.include_domains.iter().any(|d| host_matches_domain(page, d)) {
                return false;
            }
        }
        if !self.exclude_domains.is_empty() {
            if let Some(page) = page_host {
                if self.exclude_domains.iter().any(|d| host_matches_domain(page, d)) {
                    return false;
                }
            }
        }
        true
    }
}

fn host_matches_domain(host: &str, domain: &str) -> bool {
    host == domain
        || (host.len() > domain.len()
            && host.ends_with(domain)
            && host.as_bytes()[host.len() - domain.len() - 1] == b'.')
}

fn registrable_domain(host: &str) -> &str {
    if host.starts_with('[') || host.bytes().all(|b| b.is_ascii_digit() || b == b'.') {
        return host;
    }
    let bytes = host.as_bytes();
    let mut dots = [0usize; 3];
    let mut count = 0usize;
    for (i, &b) in bytes.iter().enumerate().rev() {
        if b == b'.' {
            if count < 3 {
                dots[count] = i;
            }
            count += 1;
            if count == 3 {
                break;
            }
        }
    }
    if count < 2 {
        return host;
    }
    let last_two = &host[dots[1] + 1..];
    let is_two_part_tld = matches!(
        last_two,
        "co.uk"
            | "org.uk"
            | "ac.uk"
            | "gov.uk"
            | "co.in"
            | "net.in"
            | "org.in"
            | "firm.in"
            | "gen.in"
            | "ind.in"
            | "com.au"
            | "net.au"
            | "org.au"
            | "co.jp"
            | "ne.jp"
            | "or.jp"
            | "com.br"
            | "com.mx"
            | "com.tr"
            | "co.nz"
            | "co.za"
            | "com.sg"
            | "com.hk"
    );
    if is_two_part_tld {
        if count >= 3 {
            &host[dots[2] + 1..]
        } else {
            host
        }
    } else {
        &host[dots[1] + 1..]
    }
}

fn is_third_party(req_host: &str, page_host: &str) -> bool {
    registrable_domain(req_host) != registrable_domain(page_host)
}

/// Result of parsing one list line.
enum Parsed {
    Rule(Box<Rule>),
    /// A plain `||host^` domain for the fast sets.
    Plain { host: String, exception: bool },
    /// `$badfilter` cancelling a plain `||host^` entry.
    Cancel(String),
}

/// Lines that can never apply to network requests: comments, header lines,
/// cosmetic selectors, scriptlets.
fn is_skippable(line: &str) -> bool {
    line.is_empty()
        || line.starts_with('!')
        || line.starts_with('[')
        || line.starts_with('#')
        || line.contains("##")
        || line.contains("#%#")
        || line.contains("#?#")
        || line.contains("#@#")
        || line.contains("#+#")
        || line.contains("#-#")
        || line.contains("#$#")
}

/// The environment macros that describe this browser: the Android WebView is
/// Chromium-based and mobile. Everything else a list may test (`ext_ublock`,
/// `env_safari`, `cap_user_stylesheet`, …) is *not* us, so `!#if !ext_ublock`
/// correctly keeps rules for non-uBlock browsers.
const OUR_ENVS: [&str; 2] = ["env_chromium", "env_mobile"];

/// Whether a `!#if` condition selects rules for this browser.
fn is_ours_condition(condition: &str) -> bool {
    condition.split("||").any(|clause| {
        clause.split("&&").all(|part| {
            let p = part.trim();
            match p.strip_prefix('!') {
                Some(name) => !OUR_ENVS.contains(&name.trim()),
                None => OUR_ENVS.contains(&p),
            }
        })
    })
}

fn parse_line(line: &str) -> Option<Parsed> {
    let line = line.trim();
    if is_skippable(line) {
        return None;
    }
    let (is_exception, pat) = match line.strip_prefix("@@") {
        Some(rest) => (true, rest),
        None => (false, line),
    };
    if pat.is_empty() {
        return None;
    }

    // Regex rules (`/regex/` or `/regex/$options`) are not supported — drop
    // them before splitting `$` options so a `$` inside a regex (like
    // `/$.min.js|$script,3p` or `/foo$/$script`) is never misparsed as an
    // option separator leaving `pat = "/"`.
    if pat.starts_with("/$") || (pat.starts_with('/') && pat.contains("$/")) {
        return None;
    }

    // Options: the first `$` starts the option list (ABP behaviour).
    let mut had_options = false;
    let mut badfilter = false;
    let mut drop_rule = false;
    let mut ty_mask = 0u16;
    let mut neg_ty_mask = 0u16;
    let mut saw_type_option = false;
    let mut saw_all_option = false;
    let mut party = Party::Any;
    let mut include_domains: Vec<String> = Vec::new();
    let mut exclude_domains: Vec<String> = Vec::new();
    let (pat, opts) = match pat.split_once('$') {
        Some((p, o)) => {
            had_options = true;
            (p, o)
        }
        None => (pat, ""),
    };
    if !opts.is_empty() {
        for opt in opts.split(',') {
            let o = opt.trim();
            if o.is_empty() {
                continue;
            }
            let lower = o.to_ascii_lowercase();
            if let Some(dom_list) = lower.strip_prefix("domain=").or_else(|| lower.strip_prefix("from=")) {
                for raw_dom in dom_list.split('|') {
                    let d = raw_dom.trim();
                    if d.is_empty() {
                        continue;
                    }
                    // Regex or wildcard domain specs aren't supported — drop the rule
                    // instead of letting it turn into a global block.
                    if d.contains('*') || d.contains('/') {
                        drop_rule = true;
                        break;
                    }
                    if let Some(ex) = d.strip_prefix('~') {
                        let ex = ex.trim_end_matches('.');
                        if !ex.is_empty() {
                            exclude_domains.push(ex.to_string());
                        }
                    } else {
                        let inc = d.trim_end_matches('.');
                        if !inc.is_empty() {
                            include_domains.push(inc.to_string());
                        }
                    }
                }
                continue;
            }
            if lower.starts_with("redirect=")
                || lower.starts_with("redirect-rule=")
                || lower.starts_with("rewrite=")
                || lower.starts_with("removeparam=")
                || lower.starts_with("csp=")
                || lower.starts_with("style=")
                || lower.starts_with("header=")
                || lower.starts_with("replace=")
                || lower.starts_with("uritransform=")
                || lower.starts_with("jsonprune=")
                || lower.starts_with("xmlprune=")
            {
                drop_rule = true;
                continue;
            }
            match lower.as_str() {
                "script" => {
                    saw_type_option = true;
                    ty_mask |= TY_SCRIPT;
                }
                "image" => {
                    saw_type_option = true;
                    ty_mask |= TY_IMAGE;
                }
                "stylesheet" => {
                    saw_type_option = true;
                    ty_mask |= TY_STYLESHEET;
                }
                "font" => {
                    saw_type_option = true;
                    ty_mask |= TY_FONT;
                }
                "media" => {
                    saw_type_option = true;
                    ty_mask |= TY_MEDIA;
                }
                "xmlhttprequest" | "xhr" => {
                    saw_type_option = true;
                    ty_mask |= TY_XHR;
                }
                "document" | "doc" => {
                    saw_type_option = true;
                    ty_mask |= TY_DOCUMENT;
                }
                "other" => {
                    saw_type_option = true;
                    ty_mask |= TY_OTHER;
                }
                "~script" => neg_ty_mask |= TY_SCRIPT,
                "~image" => neg_ty_mask |= TY_IMAGE,
                "~stylesheet" => neg_ty_mask |= TY_STYLESHEET,
                "~font" => neg_ty_mask |= TY_FONT,
                "~media" => neg_ty_mask |= TY_MEDIA,
                "~xmlhttprequest" | "~xhr" => neg_ty_mask |= TY_XHR,
                "~document" | "~doc" => neg_ty_mask |= TY_DOCUMENT,
                "~other" => neg_ty_mask |= TY_OTHER,
                // Types we don't distinguish in `ResourceType`: record that a type
                // filter was present so `$subdocument`-only or `$ping`-only rules
                // don't fall back to `ty_mask == 0` (matching all types).
                "subdocument" | "frame" | "object" | "object-subrequest" | "ping" | "beacon"
                | "websocket" | "webrtc" => {
                    saw_type_option = true;
                }
                "~subdocument" | "~frame" | "~object" | "~object-subrequest" | "~ping"
                | "~beacon" | "~websocket" | "~webrtc" => {}
                "all" => saw_all_option = true,
                "third-party" | "3p" | "~first-party" | "~1p" => {
                    if party == Party::FirstParty {
                        drop_rule = true;
                    } else {
                        party = Party::ThirdParty;
                    }
                }
                "first-party" | "1p" | "~third-party" | "~3p" => {
                    if party == Party::ThirdParty {
                        drop_rule = true;
                    } else {
                        party = Party::FirstParty;
                    }
                }
                "badfilter" => badfilter = true,
                // Non-network or cosmetic-only options: drop the rule so it
                // never turns into a network block or network whitelist.
                "redirect" | "removeparam" | "style" | "csp" | "override" | "popup"
                | "popunder" | "elemhide" | "ehide" | "generichide" | "ghide"
                | "specifichide" | "shide" | "inline-script" | "inline-font" => {
                    drop_rule = true;
                }
                // `important`, `match-case`, unknown benign flags.
                _ => {}
            }
        }
    }
    if saw_type_option && ty_mask == 0 && !saw_all_option {
        drop_rule = true;
    }
    if drop_rule || pat.is_empty() {
        return None;
    }

    // Anchors.
    let mut body = pat;
    let mut left_anchor = false;
    let mut domain_anchor = false;
    if let Some(rest) = body.strip_prefix("||") {
        body = rest;
        domain_anchor = true;
    } else if let Some(rest) = body.strip_prefix('|') {
        left_anchor = true;
        body = rest;
    }
    let mut right_anchor = false;
    if let Some(rest) = body.strip_suffix('|') {
        right_anchor = true;
        body = rest;
    }
    if body.is_empty() || body.bytes().all(|c| c == b'*') {
        return None;
    }

    // `||host` anchor: split the host part off the pattern body.
    let mut anchor_host: Option<String> = None;
    let mut rest_start = 0usize;
    let mut wildcard_host = false;
    if domain_anchor {
        let end = body
            .find(['^', '/', '?', '#'])
            .unwrap_or(body.len());
        let raw_host = &body[..end];
        if raw_host.is_empty() {
            return None;
        }
        let (normalized, wild) = match raw_host.strip_prefix("*.") {
            Some(stripped) => (stripped, true),
            None => (raw_host, false),
        };
        let normalized = normalized.to_ascii_lowercase();
        if normalized.is_empty() {
            return None;
        }
        wildcard_host = wild;
        anchor_host = Some(normalized);
        rest_start = end;
    }

    // `$badfilter` only makes sense against a plain `||host^` rule.
    if badfilter {
        let single_option = opts.split(',').filter(|o| !o.trim().is_empty()).count() == 1;
        let plain_shape = anchor_host.is_some()
            && body.len() == rest_start + 1
            && body.as_bytes()[rest_start] == b'^'
            && !wildcard_host;
        return if single_option && plain_shape {
            Some(Parsed::Cancel(anchor_host.expect("checked above")))
        } else {
            None
        };
    }

    // Plain `||host^` (or `@@||host^`) with no options at all: fast sets.
    if !had_options && !wildcard_host {
        let plain_shape = body.len() == rest_start + 1 && body.as_bytes()[rest_start] == b'^';
        if plain_shape {
            if let Some(host) = anchor_host {
                return Some(Parsed::Plain {
                    host,
                    exception: is_exception,
                });
            }
        }
    }

    // Index key for literal `scheme://host` prefixes of non-`||` rules.
    let index_host = anchor_host.clone().or_else(|| {
        if !left_anchor {
            return None;
        }
        let sep = body.find("://")?;
        if sep == 0 || !body[..sep].bytes().all(|c| c.is_ascii_alphanumeric() || c == b'+' || c == b'-' || c == b'.') {
            return None;
        }
        let rest = &body[sep + 3..];
        let h_end = rest
            .find(['/', '^', '?', '#', ':'])
            .unwrap_or(rest.len());
        let h = rest[..h_end].to_ascii_lowercase();
        (!h.is_empty()).then_some(h)
    });

    // Literal prefilter: longest run of non-special chars in the part of the
    // pattern that is actually globbed.
    let literal_src: &str = if domain_anchor { &body[rest_start..] } else { body };
    let literal = longest_literal(literal_src);

    // Drop regex rules (`/regex/` or `/regex/$options`) and overly broad
    // hostless patterns (like bare `/` with < 3 literal non-separator chars).
    if !domain_anchor && !left_anchor && body.starts_with('/') && body.ends_with('/') && body.len() >= 2 {
        if body.bytes().any(|b| matches!(b, b'\\' | b'(' | b')' | b'[' | b']' | b'{' | b'}' | b'+' | b'^' | b'$')) {
            return None;
        }
    }
    if anchor_host.is_none() && index_host.is_none() {
        let sig_chars = body.bytes().filter(|&b| b != b'*' && b != b'^' && !is_separator(b)).count();
        if sig_chars < 3 {
            return None;
        }
    }

    Some(Parsed::Rule(Box::new(Rule {
        body: body.to_string(),
        anchor_host,
        index_host,
        rest_start: rest_start as u32,
        left_anchor,
        right_anchor,
        ty_mask,
        neg_ty_mask,
        party,
        include_domains,
        exclude_domains,
        is_exception,
        literal,
    })))
}

/// Longest run of chars that are neither `*` nor `^`, kept only when >= 4
/// chars (shorter ones filter nothing worth the check).
fn longest_literal(s: &str) -> String {
    let mut best = (0usize, 0usize);
    let mut start: Option<usize> = None;
    for (i, c) in s.bytes().enumerate() {
        if c == b'*' || c == b'^' {
            if let Some(st) = start.take() {
                if i - st > best.1 - best.0 {
                    best = (st, i);
                }
            }
        } else if start.is_none() {
            start = Some(i);
        }
    }
    if let Some(st) = start {
        if s.len() - st > best.1 - best.0 {
            best = (st, s.len());
        }
    }
    if best.1 - best.0 >= 4 {
        s[best.0..best.1].to_string()
    } else {
        String::new()
    }
}

// ------------------------------------------------------------------ glob matching

/// Glob match of a pattern (bytes) against `url[ui..]`, starting at `pi` in
/// the pattern. Handles `*`, `^` and literal chars. `right_anchor` requires
/// the match to end exactly at the end of `url`.
fn glob(pat: &[u8], url: &[u8], pi: usize, mut ui: usize, right_anchor: bool) -> bool {
    let mut pi = pi;
    loop {
        if pi == pat.len() {
            return !right_anchor || ui == url.len();
        }
        match pat[pi] {
            b'*' => {
                pi += 1;
                if pi == pat.len() {
                    // Trailing `*` consumes everything, anchors included.
                    return true;
                }
                let next = pat[pi];
                let skip = !matches!(next, b'*' | b'^');
                let mut k = ui;
                while k <= url.len() {
                    if skip {
                        match url[k..].iter().position(|&b| b == next) {
                            Some(p) => k += p,
                            None => return false,
                        }
                    }
                    if glob(pat, url, pi, k, right_anchor) {
                        return true;
                    }
                    k += 1;
                }
                return false;
            }
            b'^' => {
                pi += 1;
                if ui == url.len() {
                    continue; // `^` also matches end of string
                }
                if !is_separator(url[ui]) {
                    return false;
                }
                ui += 1;
            }
            c => {
                if ui == url.len() || url[ui] != c {
                    return false;
                }
                pi += 1;
                ui += 1;
            }
        }
    }
}

/// Match a `||host…` rule against a full URL: the URL must be `scheme://`
/// followed by a host equal to (or a subdomain of) `host_pat`; the pattern
/// remainder is globbed against what follows the authority.
fn domain_matches(url: &str, host_pat: &str, rest: &str, right_anchor: bool) -> bool {
    let Some(sep) = url.find("://") else {
        return false;
    };
    let scheme = &url[..sep];
    if scheme.is_empty()
        || !scheme
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'+' || b == b'-' || b == b'.')
    {
        return false;
    }
    let d = sep + 3;
    let tail = &url[d..];
    let auth_end = tail.find(['/', '?', '#']).unwrap_or(tail.len());
    let auth = &tail[..auth_end];
    if auth.is_empty() {
        return false;
    }
    let matched = if host_pat.contains(':') {
        // Pattern pins a port: compare the whole authority.
        auth.eq_ignore_ascii_case(host_pat)
    } else {
        let hostname = match auth.find(':') {
            Some(i) if !auth.starts_with('[') && auth[i + 1..].bytes().all(|b| b.is_ascii_digit()) => &auth[..i],
            _ => auth,
        };
        hostname.eq_ignore_ascii_case(host_pat)
            || (hostname.len() > host_pat.len()
                && hostname.as_bytes()[hostname.len() - host_pat.len() - 1] == b'.'
                && hostname[hostname.len() - host_pat.len()..].eq_ignore_ascii_case(host_pat))
    };
    if !matched {
        return false;
    }
    if rest.is_empty() {
        return true;
    }
    glob(rest.as_bytes(), &url.as_bytes()[d + auth_end..], 0, 0, right_anchor)
}

impl Rule {
    fn matches(&self, url: &str) -> bool {
        if !self.literal.is_empty() && !url.contains(self.literal.as_str()) {
            return false;
        }
        let body = self.body.as_bytes();
        if let Some(host) = &self.anchor_host {
            let rest = &self.body[self.rest_start as usize..];
            return domain_matches(url, host, rest, self.right_anchor);
        }
        if self.left_anchor {
            return glob(body, url.as_bytes(), 0, 0, self.right_anchor);
        }
        // Unanchored: the pattern may start anywhere in the URL. When the
        // pattern opens with a literal char, only probe positions where that
        // char occurs; otherwise probe every position (rare).
        let ub = url.as_bytes();
        match body.first() {
            Some(&c) if !matches!(c, b'*' | b'^') => {
                let mut i = 0;
                while let Some(p) = ub[i..].iter().position(|&b| b == c) {
                    if glob(body, ub, 0, i + p, self.right_anchor) {
                        return true;
                    }
                    i += p + 1;
                }
                false
            }
            _ => (0..=ub.len()).any(|s| glob(body, ub, 0, s, self.right_anchor)),
        }
    }
}

// ------------------------------------------------------------------ URL trie

/// A byte trie over the literal fragments of hostless rules. Every rule in
/// the trie can only match a URL that *contains* its literal, so one walk of
/// the URL collects all candidate rules — turning the linear hostless scan
/// (tens of thousands of `contains` checks per request) into a walk of a few
/// hundred steps that usually finds nothing.
///
/// Nodes live in one arena; `children` is kept sorted so lookups are binary
/// searches. Terminal nodes point into the flat `term_rules` list.
#[derive(Default)]
struct UrlTrie {
    nodes: Vec<TrieNode>,
    term_rules: Vec<u32>,
}

#[derive(Default)]
struct TrieNode {
    /// `(byte, node index)`, sorted by byte.
    children: Vec<(u8, u32)>,
    /// Range in [`UrlTrie::term_rules`] of the rules whose literal ends
    /// here; `term_len == 0` means not a terminal.
    term_start: u32,
    term_len: u32,
}

impl UrlTrie {
    fn new() -> Self {
        Self { nodes: vec![TrieNode::default()], term_rules: Vec::new() }
    }

    fn insert(&mut self, literal: &str, rule: u32) {
        let mut node = 0u32;
        for &b in literal.as_bytes() {
            let found = match self.nodes[node as usize].children.binary_search_by_key(&b, |&(c, _)| c) {
                Ok(pos) => Some(self.nodes[node as usize].children[pos].1),
                Err(_) => None,
            };
            match found {
                Some(child) => node = child,
                None => {
                    let pos = self.nodes[node as usize]
                        .children
                        .partition_point(|&(c, _)| c < b);
                    let child = self.nodes.len() as u32;
                    self.nodes.push(TrieNode::default());
                    self.nodes[node as usize].children.insert(pos, (b, child));
                    node = child;
                }
            }
        }
        let n = &mut self.nodes[node as usize];
        if n.term_len == 0 {
            n.term_start = self.term_rules.len() as u32;
            n.term_len = 1;
        } else {
            n.term_len += 1;
        }
        self.term_rules.push(rule);
    }

    /// Collect the rules whose literal occurs anywhere in `url`. Duplicates
    /// are possible (a literal occurring twice) and harmless: verification is
    /// idempotent.
    fn walk(&self, url: &str, out: &mut Vec<u32>) {
        let ub = url.as_bytes();
        for start in 0..ub.len() {
            let mut node = 0u32;
            let mut i = start;
            while i < ub.len() {
                let children = &self.nodes[node as usize].children;
                let Ok(pos) = children.binary_search_by_key(&ub[i], |&(c, _)| c) else {
                    break;
                };
                node = children[pos].1;
                i += 1;
                let n = &self.nodes[node as usize];
                if n.term_len > 0 {
                    let from = n.term_start as usize;
                    out.extend_from_slice(&self.term_rules[from..from + n.term_len as usize]);
                }
            }
        }
    }
}

// ------------------------------------------------------------------ matcher

/// The compiled rule database. Cheap to read (the whole struct is behind a
/// single `RwLock` read guard on the request path), rebuilt wholesale on
/// list refresh.
pub(crate) struct Matcher {
    rules: Vec<Rule>,
    /// Domains of plain `||host^` rules (block everything from the domain
    /// and its subdomains).
    plain_block: HashSet<String>,
    /// Domains of plain `@@||host^` exception rules (whitelist wins).
    plain_allow: HashSet<String>,
    /// Host-anchored rules (both kinds), keyed by the anchored host.
    by_host: HashMap<String, Vec<u32>>,
    /// Hostless rules *with* a literal, indexed for URL walks.
    trie: UrlTrie,
    /// Hostless rules without a usable literal (wildcard-heavy patterns);
    /// scanned linearly. Expected to stay small.
    hostless_blocks: Vec<u32>,
    hostless_exceptions: Vec<u32>,
}

impl Default for Matcher {
    fn default() -> Self {
        Self::new()
    }
}

impl Matcher {
    pub(crate) fn new() -> Self {
        Self {
            rules: Vec::new(),
            plain_block: HashSet::new(),
            plain_allow: HashSet::new(),
            by_host: HashMap::new(),
            trie: UrlTrie::new(),
            hostless_blocks: Vec::new(),
            hostless_exceptions: Vec::new(),
        }
    }

    /// Total number of rules in all tiers (plain domains count as rules).
    pub(crate) fn len(&self) -> usize {
        self.rules.len() + self.plain_block.len() + self.plain_allow.len()
    }

    /// Parse a whole filter list (or custom-rule blob) and merge it in.
    /// Handles `!#if` / `!#else` / `!#endif` environment directives.
    pub(crate) fn add_text(&mut self, text: &str) {
        let mut cond: Vec<bool> = Vec::new();
        for line in text.lines() {
            let t = line.trim();
            if let Some(what) = t.strip_prefix("!#") {
                if let Some(c) = what.strip_prefix("if ") {
                    cond.push(cond.iter().all(|&x| x) && is_ours_condition(c));
                } else if what.starts_with("else") {
                    if let Some(last) = cond.last_mut() {
                        *last = !*last;
                    }
                } else if what.starts_with("endif") {
                    cond.pop();
                }
                continue;
            }
            if cond.iter().any(|&c| !c) {
                continue;
            }
            if let Some(parsed) = parse_line(t) {
                self.insert(parsed);
            }
        }
    }

    fn insert(&mut self, parsed: Parsed) {
        match parsed {
            Parsed::Plain { host, exception } => {
                if exception {
                    self.plain_allow.insert(host);
                } else {
                    // A plain block rule is fully represented by the set;
                    // exceptions (plain or indexed) are checked first in
                    // `decide`, so a host may sit in both sets.
                    self.plain_block.insert(host);
                }
            }
            Parsed::Cancel(host) => {
                self.plain_block.remove(&host);
            }
            Parsed::Rule(rule) => {
                let idx = self.rules.len() as u32;
                let key = rule.anchor_host.clone().or_else(|| rule.index_host.clone());
                if let Some(host) = key {
                    self.by_host.entry(host).or_default().push(idx);
                } else if rule.literal.len() >= 4 {
                    // Hostless rule with a literal: index it for URL walks.
                    self.trie.insert(&rule.literal, idx);
                } else if rule.is_exception {
                    self.hostless_exceptions.push(idx);
                } else {
                    self.hostless_blocks.push(idx);
                }
                self.rules.push(*rule);
            }
        }
    }

    /// The hot path: decide whether `url` (whose host is `host`, lowercased
    /// and dot-trimmed) should be blocked for a request of type `ty` on `page_host`.
    ///
    /// No network, no disk, no locks. Allocation-free unless the URL
    /// actually contains a rule literal (one small candidate `Vec` then).
    pub(crate) fn decide(
        &self,
        host: &str,
        url: &str,
        page_host: Option<&str>,
        ty: ResourceType,
    ) -> bool {
        let bit = type_bit(ty);
        let mut plain_hit = false;
        let mut block_matched = false;

        // 1) Host tiers: plain domain sets and host-anchored rules.
        let mut start = 0usize;
        loop {
            let suffix = &host[start..];
            // Whitelist first: an optionless `@@||host^` covers the host and
            // all its subdomains, and exceptions always win.
            if self.plain_allow.contains(suffix) {
                return false;
            }
            if self.plain_block.contains(suffix) {
                plain_hit = true;
            }
            if let Some(ids) = self.by_host.get(suffix) {
                for &idx in ids {
                    let r = &self.rules[idx as usize];
                    if !r.matches_context(host, page_host, bit) {
                        continue;
                    }
                    if !r.matches(url) {
                        continue;
                    }
                    if r.is_exception {
                        return false;
                    }
                    block_matched = true;
                }
            }
            match host[start..].find('.') {
                Some(i) => start += i + 1,
                None => break,
            }
        }

        // 2) Hostless rules with literals: one trie walk collects every rule
        //    whose literal occurs in the URL (usually none).
        let mut candidates: Vec<u32> = Vec::new();
        self.trie.walk(url, &mut candidates);

        // 3) All exceptions before any block verdict (whitelist wins).
        for &idx in &candidates {
            let r = &self.rules[idx as usize];
            if !r.is_exception || !r.matches_context(host, page_host, bit) {
                continue;
            }
            if r.matches(url) {
                return false;
            }
        }
        for &idx in &self.hostless_exceptions {
            let r = &self.rules[idx as usize];
            if !r.matches_context(host, page_host, bit) {
                continue;
            }
            if r.matches(url) {
                return false;
            }
        }

        if block_matched {
            return true;
        }
        // 4) Block verdicts: trie candidates, then literal-less hostless
        //    patterns, then the plain-domain fast hit.
        for &idx in &candidates {
            let r = &self.rules[idx as usize];
            if r.is_exception || !r.matches_context(host, page_host, bit) {
                continue;
            }
            if r.matches(url) {
                return true;
            }
        }
        for &idx in &self.hostless_blocks {
            let r = &self.rules[idx as usize];
            if !r.matches_context(host, page_host, bit) {
                continue;
            }
            if r.matches(url) {
                return true;
            }
        }
        plain_hit
    }
}

// ------------------------------------------------------------------ list sanitising

/// Minimum number of rules for a download to count as a filter list.
const MIN_RULES: usize = 100;

/// Keep only what this engine can apply: network rules, no comments, no
/// headers, no cosmetic/scriptlet rules, honouring `!#if` directives.
/// `None` when the text does not look like a filter list at all.
/// Ported from Gunwale's `filter_lists.rs::usable_rules`.
pub(crate) fn usable_rules(text: &str) -> Option<String> {
    let text = text.trim_start_matches('\u{feff}').trim_start();
    if text.starts_with(['<', '{']) {
        return None;
    }
    let mut rules = String::with_capacity(text.len());
    let mut count = 0;
    let mut cond: Vec<bool> = Vec::new();
    for line in text.lines().map(str::trim) {
        if let Some(what) = line.strip_prefix("!#") {
            if let Some(c) = what.strip_prefix("if ") {
                cond.push(cond.iter().all(|&x| x) && is_ours_condition(c));
            } else if what.starts_with("else") {
                if let Some(last) = cond.last_mut() {
                    *last = !*last;
                }
            } else if what.starts_with("endif") {
                cond.pop();
            }
            continue;
        }
        if cond.iter().any(|&c| !c) {
            continue;
        }
        if !is_skippable(line) {
            rules.push_str(line);
            rules.push('\n');
            count += 1;
        }
    }
    (count >= MIN_RULES).then_some(rules)
}

// ------------------------------------------------------------------ tests

#[cfg(test)]
mod tests {
    use super::*;

    fn build(text: &str) -> Matcher {
        let mut m = Matcher::new();
        m.add_text(text);
        m
    }

    fn blocks(m: &Matcher, url: &str, ty: ResourceType) -> bool {
        let host = http_host_slice(url).expect("host");
        let host = host.to_ascii_lowercase();
        m.decide(&host, url, None, ty)
    }

    fn blocks_on(m: &Matcher, url: &str, page: &str, ty: ResourceType) -> bool {
        let host = http_host_slice(url).expect("host");
        let host = host.to_ascii_lowercase();
        let page = page.to_ascii_lowercase();
        m.decide(&host, url, Some(&page), ty)
    }

    #[test]
    fn plain_domain_blocks_host_and_subdomains() {
        let m = build("||doubleclick.net^\n");
        assert!(blocks(&m, "http://doubleclick.net/x.js", ResourceType::Script));
        assert!(blocks(&m, "https://googleads.g.doubleclick.net/x", ResourceType::Image));
        assert!(!blocks(&m, "https://notdoubleclick.net/", ResourceType::Script));
        assert!(!blocks(&m, "https://example.com/", ResourceType::Script));
        // Top-level navigation to the domain is blocked too (the shell decides
        // whether to ask; rules have no type option here).
        assert!(blocks(&m, "https://doubleclick.net/", ResourceType::MainFrame));
    }

    #[test]
    fn exception_wins_over_plain_block() {
        let m = build("||example.com^\n@@||ads.example.com^\n");
        assert!(blocks(&m, "http://www.example.com/a.png", ResourceType::Image));
        assert!(!blocks(&m, "http://ads.example.com/a.png", ResourceType::Image));
    }

    #[test]
    fn typed_options_only_match_their_type() {
        let m = build("||cdnTracker.com^$script\n");
        assert!(blocks(&m, "https://cdnTracker.com/t.js", ResourceType::Script));
        assert!(!blocks(&m, "https://cdnTracker.com/t.png", ResourceType::Image));
        assert!(!blocks(&m, "https://cdnTracker.com/t.css", ResourceType::Stylesheet));

        let m = build("||imgHost.com^$image\n");
        assert!(blocks(&m, "https://imgHost.com/a.png", ResourceType::Image));
        assert!(!blocks(&m, "https://imgHost.com/a.js", ResourceType::Script));
    }

    #[test]
    fn third_party_and_first_party_options_are_enforced() {
        let m = build("||analytics.test^$third-party\n||local.test^$first-party\n");
        // Without a page origin, $third-party still matches.
        assert!(blocks(&m, "https://analytics.test/x.js", ResourceType::Script));
        // On a first-party page (same registrable domain), $third-party does NOT block.
        assert!(!blocks_on(&m, "https://cdn.analytics.test/x.js", "www.analytics.test", ResourceType::Script));
        // On a different site, $third-party DOES block.
        assert!(blocks_on(&m, "https://cdn.analytics.test/x.js", "www.zomato.com", ResourceType::Script));
        // $first-party only blocks on same-site pages.
        assert!(blocks_on(&m, "https://api.local.test/x.js", "www.local.test", ResourceType::Script));
        assert!(!blocks_on(&m, "https://api.local.test/x.js", "www.zomato.com", ResourceType::Script));
    }

    #[test]
    fn domain_option_scopes_rules_to_matching_pages() {
        let m = build(
            "||cloudfront.net^$third-party,domain=badsite.com|other.co.in\n\
             ||tracker.test^$domain=~trusted.com\n\
             /*.css$domain=badsite.com\n",
        );
        // On zomato.com, cloudfront.net and *.css are NOT blocked!
        assert!(!blocks_on(&m, "https://d123.cloudfront.net/app.css", "www.zomato.com", ResourceType::Stylesheet));
        assert!(!blocks_on(&m, "https://b.zmtcdn.com/main.css", "www.zomato.com", ResourceType::Stylesheet));
        // On badsite.com and sub.other.co.in, they ARE blocked.
        assert!(blocks_on(&m, "https://d123.cloudfront.net/app.js", "www.badsite.com", ResourceType::Script));
        assert!(blocks_on(&m, "https://d123.cloudfront.net/app.js", "sub.other.co.in", ResourceType::Script));
        assert!(blocks_on(&m, "https://example.com/main.css", "badsite.com", ResourceType::Stylesheet));
        // Domain exclusion (~trusted.com).
        assert!(!blocks_on(&m, "https://tracker.test/t.js", "app.trusted.com", ResourceType::Script));
        assert!(blocks_on(&m, "https://tracker.test/t.js", "www.zomato.com", ResourceType::Script));
    }

    #[test]
    fn unsupported_and_negated_options_do_not_overblock() {
        let m = build(
            "||cdn.test^$popup\n\
             ||assets.test^$subdocument\n\
             ||script.test^$script,redirect=noopjs\n\
             ||nostyle.test^$~stylesheet,~image\n",
        );
        // $popup, $subdocument-only, and $redirect=... are dropped.
        assert!(!blocks_on(&m, "https://cdn.test/app.css", "www.zomato.com", ResourceType::Stylesheet));
        assert!(!blocks_on(&m, "https://assets.test/app.js", "www.zomato.com", ResourceType::Script));
        assert!(!blocks_on(&m, "https://script.test/app.js", "www.zomato.com", ResourceType::Script));
        // Negated types exclude stylesheet and image, but still block script.
        assert!(!blocks_on(&m, "https://nostyle.test/a.css", "www.zomato.com", ResourceType::Stylesheet));
        assert!(!blocks_on(&m, "https://nostyle.test/a.png", "www.zomato.com", ResourceType::Image));
        assert!(blocks_on(&m, "https://nostyle.test/a.js", "www.zomato.com", ResourceType::Script));
    }

    #[test]
    fn wildcard_caret_and_pipe() {
        let m = build("/ads/banner*.gif^$image\n");
        assert!(blocks(&m, "https://any.site/x/ads/banner_top.gif", ResourceType::Image));
        assert!(blocks(&m, "https://any.site/ads/banner728x90.gif?v=2", ResourceType::Image));
        assert!(!blocks(&m, "https://any.site/ads/banner.txt", ResourceType::Image));

        let m = build("|http://tracker.io/collect|\n");
        assert!(blocks(&m, "http://tracker.io/collect", ResourceType::Xhr));
        assert!(!blocks(&m, "http://tracker.io/collect/x", ResourceType::Xhr));
        assert!(!blocks(&m, "https://tracker.io/collect", ResourceType::Xhr));

        let m = build("||example.com^*/ads/*\n");
        assert!(blocks(&m, "https://example.com/page/ads/unit.js", ResourceType::Script));
        assert!(!blocks(&m, "https://example.com/page/other.js", ResourceType::Script));
    }

    #[test]
    fn subdomain_anchoring_respects_label_boundaries() {
        let m = build("||secure.example.co.uk^$third-party\n");
        assert!(blocks(&m, "https://cdn.secure.example.co.uk/a.js", ResourceType::Script));
        assert!(!blocks(&m, "https://notsecure.example.co.uk/a.js", ResourceType::Script));
        assert!(!blocks(&m, "https://secure.example.com/a.js", ResourceType::Script));
    }

    #[test]
    fn comments_headers_and_cosmetics_are_skipped() {
        let m = build(
            "! comment\n[Adblock Plus 2.0]\n[options]\n||a.test^\nexample.com###banner\ngoogle.com##+js(set)\n||b.test^$script,third-party\n",
        );
        assert!(blocks(&m, "http://a.test/x", ResourceType::Other));
        assert!(blocks(&m, "http://b.test/x", ResourceType::Script));
        assert_eq!(m.len(), 2);
    }

    #[test]
    fn ublock_if_directives() {
        let text = "!#if env_chromium\n||keep.test^\n!#else\n||drop.test^\n!#endif\n!#if !ext_ublock\n||also-keep.test^\n!#endif\n!#if ext_ublock\n||never.test^\n!#endif\n||tail.test^\n";
        let m = build(text);
        assert!(blocks(&m, "http://keep.test/", ResourceType::Other));
        assert!(!blocks(&m, "http://drop.test/", ResourceType::Other));
        assert!(blocks(&m, "http://also-keep.test/", ResourceType::Other));
        assert!(!blocks(&m, "http://never.test/", ResourceType::Other));
        assert!(blocks(&m, "http://tail.test/", ResourceType::Other));
    }

    #[test]
    fn badfilter_cancels_plain_rule() {
        let mut m = build("||cancelled.test^\n||kept.test^\n");
        assert!(blocks(&m, "http://cancelled.test/x", ResourceType::Other));
        m.add_text("||cancelled.test^$badfilter\n");
        assert!(!blocks(&m, "http://cancelled.test/x", ResourceType::Other));
        assert!(blocks(&m, "http://kept.test/x", ResourceType::Other));
    }

    #[test]
    fn hostless_pattern_rules() {
        let m = build("/pixel/track.php$xhr\n@@/pixel/track-ok.php\n");
        assert!(blocks(&m, "https://site.example/pixel/track.php?id=1", ResourceType::Xhr));
        assert!(!blocks(&m, "https://site.example/pixel/track.php?id=1", ResourceType::Image));
        assert!(!blocks(&m, "https://other.example/pixel/track-ok.php", ResourceType::Xhr));
    }

    #[test]
    fn plain_block_with_path_exception() {
        // The most important real-world interaction: a plain `||host^` block
        // with a host-anchored, type-scoped exception carved out of it.
        let m = build(
            "||googlesyndication.com^\n@@||pagead2.googlesyndication.com/pagead/js/adsbygoogle.js$script\n",
        );
        assert!(blocks(&m, "https://pagead2.googlesyndication.com/pagead/js/other.js", ResourceType::Script));
        assert!(!blocks(&m, "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", ResourceType::Script));
        // The exception is script-only: the same URL as an image is still blocked.
        assert!(blocks(&m, "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", ResourceType::Image));
    }

    #[test]
    fn document_option_matches_main_frame_only() {
        let m = build("||popup-ads.test^$document\n");
        assert!(blocks(&m, "https://popup-ads.test/", ResourceType::MainFrame));
        assert!(!blocks(&m, "https://popup-ads.test/x.js", ResourceType::Script));
    }

    #[test]
    fn host_extraction() {
        assert_eq!(http_host_slice("https://Example.COM/path?q=1"), Some("Example.COM"));
        assert_eq!(http_host_slice("http://user:pass@host.test:8080/x"), Some("host.test"));
        assert_eq!(http_host_slice("https://[::1]:8080/x"), Some("[::1]"));
        assert_eq!(http_host_slice("not-a-url"), None);
        assert_eq!(http_host_slice("data:text/plain,hi"), None);
    }

    /// Rough throughput sanity check for the hot path (not part of `cargo test`):
    /// run with `cargo test -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn throughput_sanity() {
        let mut text = String::new();
        for i in 0..100_000 {
            text.push_str(&format!("||host{}.tracker{}.net^\n", i, i % 97));
        }
        for i in 0..30_000 {
            text.push_str(&format!("/path{i}/script.js$script,third-party\n"));
            text.push_str(&format!("||cdn{}.example{}.com^*/ads/*$image\n", i % 500, i % 997));
        }
        let t = std::time::Instant::now();
        let m = build(&text);
        let parse = t.elapsed();

        let t = std::time::Instant::now();
        let mut blocked = 0u64;
        for i in 0..100_000u32 {
            let host = format!("host{}.tracker{}.net", i, i % 97);
            let url = format!("http://{host}/x.js");
            if m.decide(&host, &url, None, ResourceType::Script) {
                blocked += 1;
            }
        }
        let hot = t.elapsed();
        println!("parse: {parse:?} ({} rules), 100k blocked decisions: {hot:?} ({blocked} blocked)", m.len());
        assert_eq!(blocked, 100_000);

        // Clean requests: no plain hit, no anchor hit — only the hostless scan.
        let t = std::time::Instant::now();
        let mut clean_blocked = 0u64;
        for i in 0..100_000u32 {
            let host = format!("clean{}.site", i % 1000);
            let url = format!("https://{host}/page");
            if m.decide(&host, &url, None, ResourceType::Script) {
                clean_blocked += 1;
            }
        }
        let clean = t.elapsed();
        println!("100k clean decisions: {clean:?} ({clean_blocked} blocked)");
        assert_eq!(clean_blocked, 0);
    }

    #[test]
    fn usable_rules_filters_junk() {
        let filler: String = (0..120).map(|n| format!("||ad{n}.test^\n")).collect();
        let text = format!("\u{feff}! Title: x\r\n\r\n[Adblock Plus 2.0]\n{filler}example.com##.ad\n||js.test^$script\n");
        let usable = usable_rules(&text).expect("usable");
        assert!(usable.contains("||ad0.test^"));
        assert!(!usable.contains("##.ad"));
        assert!(usable.contains("||js.test^$script"));
        assert!(usable_rules("<html>not a list</html>").is_none());
        assert!(usable_rules("short\n").is_none());
    }

    #[test]
    fn regex_and_trivial_hostless_rules_are_dropped() {
        let m = build(
            "/$.min.js|$script,3p\n\
             /^https?:\\/\\/.*\\/$/$script,3p\n\
             /\\.(js|css)$/$script,3p\n\
             ||doubleclick.net^\n\
             /ads/banner.gif$image\n",
        );
        // Legitimate third-party CDN CSS/JS/images must never be blocked by misparsed regexes.
        assert!(!blocks_on(&m, "https://b.zmtcdn.com/data/o2_assets/a.png", "www.zomato.com", ResourceType::Image));
        assert!(!blocks_on(&m, "https://cdn.example.com/app.css", "www.zomato.com", ResourceType::Stylesheet));
        assert!(!blocks_on(&m, "https://cdn.example.com/app.js", "www.zomato.com", ResourceType::Script));
        // Real ad rules still block.
        assert!(blocks_on(&m, "https://doubleclick.net/ad.js", "www.zomato.com", ResourceType::Script));
        assert!(blocks_on(&m, "https://cdn.example.com/ads/banner.gif", "www.zomato.com", ResourceType::Image));
    }
}
