//! The known tracking-query-parameter list and the matcher that consults it.
//!
//! Ported from Gunwale's `privacy.rs`, then widened with the classic Google
//! Analytics families, the ad-network click IDs in everyday use, and prefix
//! matching for the whole `utm_*` / `__utm*` families. Keys are matched
//! case-insensitively and after percent-decoding, so `%66bclid` is caught too.

use std::borrow::Cow;

/// Exact-match tracking query parameters (all lowercase; keys are lowercased
/// before matching).
const TRACKING_PARAMS: &[&str] = &[
    // Meta / Facebook
    "fbclid",
    "fb_ref",
    // Google ads & analytics
    "gclid",
    "dclid",
    "gclsrc",
    "gbraid",
    "wbraid",
    "_ga",
    "ga_source",
    "ga_medium",
    "ga_campaign",
    "ga_term",
    "ga_content",
    "ga_cid",
    "_gl", // Google cross-domain linker
    // Microsoft / Bing
    "msclkid",
    // Twitter / X
    "twclid",
    // TikTok
    "ttclid",
    // Instagram
    "igshid",
    "igsh",
    // Mailchimp
    "mc_cid",
    "mc_eid",
    // HubSpot
    "_hsenc",
    "_hsmi",
    "hsa_accelerator",
    // YouTube / Spotify shared-item id
    "si",
    // Yandex
    "yclid",
    // Marketing-automation suites (Marketo, Oracle Eloqua, Vero, Salesforce)
    "mkt_tok",
    "oly_enc_id",
    "oly_anon_id",
    "vero_id",
    "vero_conv",
    "sfmc_id",
    // Adobe / SAS / analytics suites
    "s_cid",
    "sc_cid",
    "s_kwcid",
    // Affiliate networks & identity graphs
    "spm",
    "wickedid",
    "epik",
    "rb_clickid",
    "irclickid",
    "irgwc",
    "ircam",
    "cjevent",
    "awc",
    "sharedid",
    // Openstat
    "_openstat",
    // Facebook container (GDPR) params
    "guccounter",
    "guce_referrer",
    "guce_referrer_sig",
    // Bloomberg
    "_bta_tid",
    "_bta_c",
    // ATinternet / Atlas
    "at_medium",
    "at_campaign",
    "at_social",
    // Generic referrer params (Flint baseline + Gunwale)
    "ref_src",
    "ref_url",
    "ref_",
    "ref",
    "refurl",
    "whatsapp_content",
];

/// Prefixes matched against the lowercased key, covering whole parameter
/// families (current and future ones alike).
const TRACKING_PREFIXES: &[&str] = &[
    "utm_",  // every UTM campaign param: utm_source, utm_medium, ...
    "__utm", // the classic ga.js cookie family: __utma, __utmz, __utmb, ...
];

/// True when `key` (any casing, possibly percent-encoded) names a known
/// tracking parameter.
pub fn is_tracking_param(key: &str) -> bool {
    let lower = key.to_ascii_lowercase();
    TRACKING_PREFIXES.iter().any(|p| lower.starts_with(p)) || TRACKING_PARAMS.contains(&lower.as_str())
}

/// Percent-decode `raw` lossily. Query keys are sometimes percent-encoded
/// (`%66bclid` for `fbclid`); the matcher has to see through that. A stray
/// `%` that is not part of a valid escape survives untouched.
pub fn percent_decode_lossy(raw: &str) -> Cow<'_, str> {
    if !raw.contains('%') {
        return Cow::Borrowed(raw);
    }
    let bytes = raw.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push(h << 4 | l);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    Cow::Owned(String::from_utf8_lossy(&out).into_owned())
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matching_is_case_insensitive_and_family_wide() {
        assert!(is_tracking_param("utm_source"));
        assert!(is_tracking_param("UTM_Campaign"));
        assert!(is_tracking_param("utm_custom_tag"));
        assert!(is_tracking_param("__utma"));
        assert!(is_tracking_param("__UTMZ"));
        assert!(is_tracking_param("FBCLID"));
        assert!(is_tracking_param("gclid"));
        assert!(is_tracking_param("dclid"));
        assert!(is_tracking_param("msclkid"));
        assert!(is_tracking_param("twclid"));
        assert!(is_tracking_param("igshid"));
        assert!(is_tracking_param("mc_cid"));
        assert!(is_tracking_param("mc_eid"));
        assert!(is_tracking_param("_ga"));
        assert!(is_tracking_param("spm"));

        // Functional parameters survive.
        assert!(!is_tracking_param("id"));
        assert!(!is_tracking_param("q"));
        assert!(!is_tracking_param("page"));
        assert!(!is_tracking_param("bare"));
        // The prefix is `utm_`, so a bare `utm` is left alone.
        assert!(!is_tracking_param("utm"));
        assert!(!is_tracking_param("campaign"));
        assert!(!is_tracking_param("medium"));
    }

    #[test]
    fn percent_decode_handles_plain_encoded_and_stray_input() {
        assert_eq!(percent_decode_lossy("fbclid"), "fbclid");
        assert_eq!(percent_decode_lossy("%66bclid"), "fbclid");
        assert_eq!(percent_decode_lossy("a%20b"), "a b");
        assert_eq!(percent_decode_lossy("%41%42%43"), "ABC");
        // A stray `%` that is not a valid escape survives.
        assert_eq!(percent_decode_lossy("100%"), "100%");
        assert_eq!(percent_decode_lossy("%zz"), "%zz");
        assert_eq!(percent_decode_lossy("a%2"), "a%2");
    }
}
