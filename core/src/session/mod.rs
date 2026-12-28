//! Tab / session save & restore.
//!
//! The Kotlin shell serializes the open-tab list to JSON and hands it over; we
//! persist it atomically (write-temp → rename) so a crash mid-write can't corrupt
//! the last session. Baseline stores a single `session.json` in the data dir.
//!
//! [`save`] / [`load`] stay the raw JSON pass-through the JNI calls — the
//! shell owns the wire format it serialises. On top of them lives the typed
//! model ([`SessionState`], [`TabState`], see [`model`]) with a schema
//! version and a migration path: [`save_state`] / [`load_state`] for
//! engine-side use, and the helpers on [`SessionState`] for serialising.

mod model;

pub use model::{SessionState, TabState, SESSION_SCHEMA_VERSION};

use std::path::{Path, PathBuf};

use crate::state::Engine;

fn session_path() -> crate::Result<PathBuf> {
    let dir = Engine::data_dir().ok_or_else(|| anyhow::anyhow!("engine not initialized"))?;
    Ok(dir.join("session.json"))
}

/// Write `bytes` to `path` atomically: a temp file first, then rename, so a
/// crash mid-write leaves the previous session intact.
fn write_atomic(path: &Path, bytes: &[u8]) -> crate::Result<()> {
    let tmp = path.with_extension("json.tmp");
    std::fs::write(&tmp, bytes)?;
    std::fs::rename(&tmp, path)?;
    Ok(())
}

/// Persist the session JSON atomically.
pub fn save(json: &str) -> crate::Result<()> {
    write_atomic(&session_path()?, json.as_bytes())
}

/// Load the last persisted session, or `Ok("null")` when there isn't one.
pub fn load() -> crate::Result<String> {
    let path = session_path()?;
    match std::fs::read_to_string(&path) {
        Ok(s) => Ok(s),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok("null".to_string()),
        Err(e) => Err(e.into()),
    }
}

/// Typed counterpart of [`save`]: stamp the schema version and the save time
/// on a *copy*, serialise, persist atomically. The caller's `state` is not
/// touched.
pub fn save_state(state: &SessionState) -> crate::Result<()> {
    let mut stamped = state.clone();
    stamped.version = SESSION_SCHEMA_VERSION;
    stamped.saved_at_ms = now_ms();
    let json = stamped.to_json()?;
    write_atomic(&session_path()?, json.as_bytes())
}

/// Typed counterpart of [`load`]: read the file and migrate it to the current
/// schema. `Ok(None)` when no session exists; an error when the file holds
/// something this build cannot read (a corrupted file, or a session written
/// by a *newer* schema version).
pub fn load_state() -> crate::Result<Option<SessionState>> {
    let path = session_path()?;
    match std::fs::read_to_string(&path) {
        Ok(s) if s.trim().is_empty() || s.trim() == "null" => Ok(None),
        Ok(s) => Ok(Some(SessionState::from_json(&s)?)),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e.into()),
    }
}

/// Wall-clock milliseconds, saturating to `0` outside the chrono range.
fn now_ms() -> u64 {
    u64::try_from(chrono::Utc::now().timestamp_millis()).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn atomic_write_replaces_the_whole_file_and_leaves_no_temp() {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .subsec_nanos();
        let dir = std::env::temp_dir().join(format!("flint-session-test-{}-{nanos}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("session.json");

        write_atomic(&path, b"first").unwrap();
        assert_eq!(std::fs::read_to_string(&path).unwrap(), "first");
        // A second write replaces the file whole; the temp is renamed away.
        write_atomic(&path, b"second").unwrap();
        assert_eq!(std::fs::read_to_string(&path).unwrap(), "second");
        assert!(!path.with_extension("json.tmp").exists());

        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn session_path_needs_an_initialized_engine() {
        // Whatever the engine state is, session_path either yields the data
        // dir's session.json or a clear error — never a panic.
        match session_path() {
            Ok(path) => assert_eq!(path.file_name().unwrap(), "session.json"),
            Err(e) => assert!(e.to_string().contains("engine not initialized"), "{e:#}"),
        }
    }
}