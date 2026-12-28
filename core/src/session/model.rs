//! Typed session model: the shape Flint persists in `session.json`.
//!
//! The JNI layer keeps [`super::save`] / [`super::load`] as a raw JSON
//! pass-through (the Kotlin shell owns the exact wire format it serialises).
//! This module adds the *typed* view of the same file — [`SessionState`] and
//! [`TabState`] — with serde helpers and a versioned migration path, so the
//! engine can read, repair and re-save sessions without guessing field by
//! field.
//!
//! Modelled on Gunwale's `tabs.rs` tab model, flattened for a
//! serialise/deserialise boundary: the lifecycle is two booleans
//! (`is_active` / `is_sleeping`) rather than an enum, and every field is
//! `#[serde(default)]`, so one missing or unreadable value only costs itself.

use anyhow::Context as _;
use serde::{Deserialize, Serialize};

/// The schema version this build writes. Bump it when the shape changes and
/// add the matching step to [`migrate`].
pub const SESSION_SCHEMA_VERSION: u32 = 1;

/// One tab as it crosses the save/restore boundary.
///
/// Mirrors the parts of Gunwale's `Tab` that survive a restart: identity,
/// position in the strip, lifecycle flags, last use, and what the shell needs
/// to put the page back the way the person left it (scroll, zoom, favicon).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct TabState {
    /// Stable id for the life of the session; `0` means "legacy record with
    /// no id" and [`SessionState::normalize`] assigns one.
    pub id: u64,
    /// The page's address; the only thing a sleeping tab must keep.
    pub url: String,
    pub title: String,
    /// Position in the tab strip; [`SessionState::normalize`] recomputes it.
    pub index: usize,
    /// The tab that was on screen when the session was saved.
    pub is_active: bool,
    pub is_pinned: bool,
    /// Private-browsing tabs are persisted separately (or not at all) by the
    /// shell; the flag travels so a restored session can tell.
    pub is_private: bool,
    /// The shell destroyed the WebView to free memory; only url/title survive.
    pub is_sleeping: bool,
    /// Wall-clock milliseconds of the last use (drives the memory policy).
    pub last_used_ms: u64,
    /// Scroll offset saved when the tab went to sleep, restored on wake.
    pub scroll_x: f64,
    pub scroll_y: f64,
    /// Opaque favicon cache key the shell can pre-warm with; `None` = fetch.
    pub favicon_hint: Option<String>,
    /// Page zoom, 1.0 = 100%.
    pub zoom: f64,
}

impl Default for TabState {
    fn default() -> Self {
        Self {
            id: 0,
            url: String::new(),
            title: String::new(),
            index: 0,
            is_active: false,
            is_pinned: false,
            is_private: false,
            is_sleeping: false,
            last_used_ms: 0,
            scroll_x: 0.0,
            scroll_y: 0.0,
            favicon_hint: None,
            zoom: 1.0,
        }
    }
}

impl TabState {
    /// A minimal record: id, address, title; everything else defaults.
    pub fn new(id: u64, url: impl Into<String>, title: impl Into<String>) -> Self {
        Self {
            id,
            url: url.into(),
            title: title.into(),
            ..Self::default()
        }
    }
}

/// The whole session: a version envelope, the tab list, and which tab was on
/// screen.
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct SessionState {
    /// Schema version of this payload; always [`SESSION_SCHEMA_VERSION`] on
    /// write. Older payloads are upgraded by [`migrate`] on read.
    pub version: u32,
    /// Wall-clock milliseconds of the last save; `0` = unknown. Stamped by
    /// [`super::save_state`].
    pub saved_at_ms: u64,
    /// The tab that was on screen; `None` = no session or every tab closed.
    pub active_tab_id: Option<u64>,
    pub tabs: Vec<TabState>,
}

impl SessionState {
    /// Build a session from `tabs`, stamping the current schema version and
    /// naming the active tab (the one flagged `is_active`, else the first).
    /// The flags are reconciled with the named tab; ids and indices are left
    /// alone — call [`Self::normalize`] when they may be broken.
    pub fn new(mut tabs: Vec<TabState>) -> Self {
        let active_tab_id = tabs
            .iter()
            .find(|t| t.is_active)
            .or_else(|| tabs.first())
            .map(|t| t.id);
        for tab in &mut tabs {
            tab.is_active = Some(tab.id) == active_tab_id;
        }
        Self {
            version: SESSION_SCHEMA_VERSION,
            saved_at_ms: 0,
            active_tab_id,
            tabs,
        }
    }

    /// The tab that was on screen, if it is still in the list.
    pub fn active_tab(&self) -> Option<&TabState> {
        self.tabs.iter().find(|t| Some(t.id) == self.active_tab_id)
    }

    /// Serialise with the current schema version.
    pub fn to_json(&self) -> crate::Result<String> {
        serde_json::to_string(self).context("could not serialise the session")
    }

    /// Parse any persisted payload, migrating older schema versions first.
    /// Errors on payloads from a *newer* schema (we refuse to guess) and on
    /// anything that is not a session object or the legacy bare tab array.
    pub fn from_json(json: &str) -> crate::Result<Self> {
        let value: serde_json::Value =
            serde_json::from_str(json).context("session JSON is not valid")?;
        let value = migrate(value)?;
        serde_json::from_value(value).context("session JSON does not match the current schema")
    }

    /// Repair a session that came from an older format or a hand-edited file:
    ///
    /// - give every tab a unique non-zero id,
    /// - recompute each tab's `index` from its position,
    /// - keep at most one active tab, matching `active_tab_id` (falling back
    ///   to the first `is_active` flag, then to the first tab).
    pub fn normalize(&mut self) {
        // Unique, non-zero ids: keep what is there, reissue zeros and dupes.
        let mut next = self.tabs.iter().map(|t| t.id).max().unwrap_or(0).saturating_add(1);
        let mut seen = std::collections::HashSet::new();
        for tab in &mut self.tabs {
            if tab.id == 0 || !seen.insert(tab.id) {
                tab.id = next;
                next = next.saturating_add(1);
            }
        }
        // At most one active tab, and `active_tab_id` agrees with the flags.
        if self.tabs.is_empty() {
            self.active_tab_id = None;
        } else {
            let known = |id: Option<u64>| {
                id.is_some_and(|id| self.tabs.iter().any(|t| t.id == id))
            };
            if !known(self.active_tab_id) {
                self.active_tab_id = self
                    .tabs
                    .iter()
                    .find(|t| t.is_active)
                    .or_else(|| self.tabs.first())
                    .map(|t| t.id);
            }
            let active = self.active_tab_id;
            for tab in &mut self.tabs {
                tab.is_active = Some(tab.id) == active;
            }
        }
        // Index is the position in the strip.
        for (i, tab) in self.tabs.iter_mut().enumerate() {
            tab.index = i;
        }
    }
}

/// Bring a parsed payload up to [`SESSION_SCHEMA_VERSION`].
///
/// - A bare JSON **array** is the legacy v0 envelope (tabs, no wrapper): it
///   gets wrapped and its `isActive` flag becomes `activeTabId`.
/// - An **object** without a version number (or with `0`) is v0: the version
///   is stamped and the active tab derived; serde defaults fill the rest.
/// - An object at the current version passes through untouched.
/// - A *newer* version is refused — we will not guess at a future format.
///
/// Future format changes: bump [`SESSION_SCHEMA_VERSION`] and add a `version
/// => { ... }` arm to the loop below that upgrades one step and increments.
fn migrate(value: serde_json::Value) -> crate::Result<serde_json::Value> {
    let mut obj = match value {
        serde_json::Value::Object(obj) => obj,
        // Legacy v0 written as a bare array of tabs, no envelope at all.
        serde_json::Value::Array(items) => {
            let mut map = serde_json::Map::new();
            map.insert("version".into(), serde_json::json!(0u8));
            map.insert("tabs".into(), serde_json::Value::Array(items));
            map
        }
        serde_json::Value::Null => anyhow::bail!("the session file holds no session"),
        other => anyhow::bail!("unexpected session JSON: {other}"),
    };

    let current = u64::from(SESSION_SCHEMA_VERSION);
    let mut version = obj
        .get("version")
        .and_then(serde_json::Value::as_u64)
        .unwrap_or(0);
    if version > current {
        anyhow::bail!(
            "session schema v{version} is newer than this build (v{current}); \
             update the browser to restore this session"
        );
    }
    while version < current {
        match version {
            // v0 → v1: the envelope had no version number. Derive the active
            // tab from the flags so a restore knows what to show; serde
            // defaults fill whatever else is missing.
            0 => {
                if obj.get("activeTabId").is_none() {
                    let pos = obj
                        .get("tabs")
                        .and_then(serde_json::Value::as_array)
                        .into_iter()
                        .flatten()
                        .position(|t| {
                            t.get("isActive").and_then(serde_json::Value::as_bool) == Some(true)
                        });
                    if let Some(pos) = pos {
                        let id = obj["tabs"][pos].get("id").and_then(serde_json::Value::as_u64);
                        if let Some(id) = id {
                            obj.insert("activeTabId".into(), serde_json::json!(id));
                        }
                    }
                }
                version = 1;
            }
            // Future steps go here: 1 => { /* upgrade to v2 */ version = 2; }
            _ => anyhow::bail!("no migration path from session schema v{version}"),
        }
        obj.insert("version".into(), serde_json::json!(version));
    }
    Ok(serde_json::Value::Object(obj))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tab_state_round_trips_camel_case() {
        let tab = TabState {
            id: 7,
            url: "https://example.test/".into(),
            title: "Example".into(),
            index: 2,
            is_active: true,
            is_pinned: true,
            is_private: false,
            is_sleeping: true,
            last_used_ms: 1234,
            scroll_x: 0.0,
            scroll_y: 480.5,
            favicon_hint: Some("fav-42".into()),
            zoom: 1.25,
        };
        let json = serde_json::to_string(&tab).unwrap();
        assert!(json.contains("\"lastUsedMs\":1234"), "{json}");
        assert!(json.contains("\"isPinned\":true"), "{json}");
        assert!(json.contains("\"faviconHint\":\"fav-42\""), "{json}");
        assert!(json.contains("\"scrollY\":480.5"), "{json}");
        let back: TabState = serde_json::from_str(&json).unwrap();
        assert_eq!(back, tab);
    }

    #[test]
    fn missing_fields_fall_back_to_defaults() {
        let tab: TabState = serde_json::from_str(r#"{"id":1,"url":"https://a.test/"}"#).unwrap();
        assert_eq!(tab.title, "");
        assert!(!tab.is_active);
        assert!(!tab.is_sleeping);
        assert_eq!(tab.zoom, 1.0, "a missing zoom means 100%, not 0%");
        assert_eq!(tab.favicon_hint, None);
        assert_eq!(tab.last_used_ms, 0);
    }

    #[test]
    fn tab_state_new_only_fills_identity() {
        let tab = TabState::new(3, "https://b.test/", "B");
        assert_eq!((tab.id, tab.url.as_str(), tab.title.as_str()), (3, "https://b.test/", "B"));
        assert_eq!(tab.zoom, 1.0);
    }

    #[test]
    fn session_round_trip_keeps_version_tabs_and_active() {
        let state = SessionState::new(vec![
            TabState::new(1, "https://a.test/", "A"),
            TabState {
                is_active: true,
                last_used_ms: 99,
                scroll_y: 120.0,
                ..TabState::new(2, "https://b.test/", "B")
            },
        ]);
        assert_eq!(state.version, SESSION_SCHEMA_VERSION);
        assert_eq!(state.active_tab_id, Some(2));
        let json = state.to_json().unwrap();
        let back = SessionState::from_json(&json).unwrap();
        assert_eq!(back, state);
        assert_eq!(back.active_tab().unwrap().url, "https://b.test/");
    }

    #[test]
    fn new_names_the_first_tab_active_when_none_is_flagged() {
        let state = SessionState::new(vec![
            TabState::new(1, "https://a.test/", "A"),
            TabState::new(2, "https://b.test/", "B"),
        ]);
        assert_eq!(state.active_tab_id, Some(1));
        assert!(state.tabs[0].is_active);
        assert!(!state.tabs[1].is_active);
        assert_eq!(SessionState::new(vec![]).active_tab_id, None);
    }

    #[test]
    fn legacy_bare_array_migrates_to_the_envelope() {
        let json = concat!(
            r#"[{"id":1,"url":"https://a.test/"},"#,
            r#"{"id":2,"url":"https://b.test/","isActive":true}]"#,
        );
        let state = SessionState::from_json(json).unwrap();
        assert_eq!(state.version, SESSION_SCHEMA_VERSION);
        assert_eq!(state.tabs.len(), 2);
        assert_eq!(state.tabs[0].url, "https://a.test/");
        assert_eq!(state.active_tab_id, Some(2), "the isActive flag names the active tab");
        // An empty array is a session with no tabs.
        let empty = SessionState::from_json("[]").unwrap();
        assert_eq!(empty.tabs.len(), 0);
        assert_eq!(empty.active_tab_id, None);
    }

    #[test]
    fn unversioned_object_migrates_and_unknown_fields_are_ignored() {
        let state = SessionState::from_json(
            r#"{"tabs":[{"id":1,"url":"https://a.test/"}],"somethingElseFromAShell":true}"#,
        )
        .unwrap();
        assert_eq!(state.version, SESSION_SCHEMA_VERSION);
        assert_eq!(state.tabs[0].url, "https://a.test/");
        assert_eq!(state.active_tab_id, None, "no isActive flag, no active tab");
    }

    #[test]
    fn current_version_passes_through_and_newer_is_refused() {
        let json = r#"{"version":1,"tabs":[],"activeTabId":null}"#;
        assert!(SessionState::from_json(json).unwrap().tabs.is_empty());
        let future = r#"{"version":99,"tabs":[]}"#;
        let err = SessionState::from_json(future).unwrap_err().to_string();
        assert!(err.contains("v99"), "{err}");
    }

    #[test]
    fn garbage_is_not_a_session() {
        assert!(SessionState::from_json("null").is_err());
        assert!(SessionState::from_json("42").is_err());
        assert!(SessionState::from_json("not json").is_err());
        assert!(SessionState::from_json(r#"{"version":1,"tabs":"nope"}"#).is_err());
    }

    #[test]
    fn normalize_fixes_ids_indices_and_the_single_active_tab() {
        let mut state = SessionState {
            version: SESSION_SCHEMA_VERSION,
            saved_at_ms: 0,
            active_tab_id: None,
            tabs: vec![
                TabState {
                    is_active: true,
                    ..TabState::new(0, "https://a.test/", "A")
                },
                TabState::new(0, "https://b.test/", "B"),
                TabState {
                    is_active: true,
                    ..TabState::new(5, "https://c.test/", "C")
                },
            ],
        };
        state.normalize();
        let ids: Vec<u64> = state.tabs.iter().map(|t| t.id).collect();
        assert!(ids.iter().all(|&id| id != 0), "no id left unassigned: {ids:?}");
        let mut sorted = ids.clone();
        sorted.sort_unstable();
        sorted.dedup();
        assert_eq!(sorted.len(), ids.len(), "ids are unique: {ids:?}");
        assert_eq!(ids[2], 5, "the usable id is kept");
        assert_eq!(state.active_tab_id, Some(ids[0]), "the first flagged tab wins");
        assert_eq!(
            state.tabs.iter().filter(|t| t.is_active).count(),
            1,
            "exactly one active tab"
        );
        assert_eq!(
            state.tabs.iter().map(|t| t.index).collect::<Vec<_>>(),
            (0..3).collect::<Vec<_>>(),
            "index is the position"
        );
    }

    #[test]
    fn normalize_keeps_a_named_active_tab_over_the_flags() {
        let mut state = SessionState::new(vec![
            TabState {
                is_active: true,
                ..TabState::new(1, "https://a.test/", "A")
            },
            TabState::new(2, "https://b.test/", "B"),
        ]);
        state.active_tab_id = Some(2);
        state.normalize();
        assert_eq!(state.active_tab().unwrap().url, "https://b.test/");
        assert!(!state.tabs[0].is_active);
        // A dangling active id falls back to the flags — which now point at
        // the tab the last normalize named.
        state.active_tab_id = Some(999);
        state.normalize();
        assert_eq!(state.active_tab_id, Some(2));
        // With a dangling id and no flags, it falls back to the first tab.
        state.active_tab_id = Some(999);
        state.tabs.iter_mut().for_each(|t| t.is_active = false);
        state.normalize();
        assert_eq!(state.active_tab_id, Some(1));
        assert!(state.tabs[0].is_active);
    }

    #[test]
    fn normalize_empties_an_empty_session() {
        let mut state = SessionState {
            version: SESSION_SCHEMA_VERSION,
            saved_at_ms: 7,
            active_tab_id: Some(3),
            tabs: vec![],
        };
        state.normalize();
        assert_eq!(state.active_tab_id, None);
        assert_eq!(state.saved_at_ms, 7, "normalize touches identity, not metadata");
    }
}