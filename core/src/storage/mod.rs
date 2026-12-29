//! SQLite-backed local store: bookmarks (with folders), history (with FTS5
//! full-text search), downloads, per-site zoom, favicons and local statistics.
//!
//! Ported from Gunwale's `storage.rs` (schema v5) down to what a lightweight
//! Android browser needs, and adapted to Flint's `Database` API: one
//! [`Connection`] behind a [`Mutex`], every method returning [`crate::Result`],
//! list queries returning JSON strings for the JNI layer.
//!
//! Everything is local-only: no telemetry, no network, nothing leaves the
//! device. The schema is migration-friendly — see [`schema`] — and WAL mode is
//! kept throughout.
//!
//! History search uses an FTS5 index (`history_fts`, external-content over
//! `history`) when the SQLite build has FTS5 — the `bundled` feature of
//! `rusqlite` does — and transparently falls back to escaped `LIKE` when it
//! does not or when a query fails.

mod downloads;
mod schema;
mod stats;

#[cfg(test)]
mod tests;

use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, MutexGuard};

use rusqlite::{params, Connection, OptionalExtension};
use serde::Serialize;

pub use downloads::{DownloadRow, DownloadState, MAX_DOWNLOADS};
pub use schema::SCHEMA_VERSION;
pub use stats::{DailyStatRow, DomainCountRow};

pub struct Database {
    conn: Mutex<Connection>,
    /// Whether the FTS5 index is usable (probed at open time).
    fts5: AtomicBool,
}

#[derive(Serialize)]
pub struct BookmarkRow {
    pub url: String,
    pub title: String,
    pub added_at: i64,
    /// Folder the bookmark is filed in; `None` when unfiled. (Added on top of
    /// the baseline `url`/`title`/`added_at` contract.)
    pub folder_id: Option<i64>,
}

#[derive(Serialize)]
pub struct HistoryRow {
    pub url: String,
    pub title: String,
    pub visited_at: i64,
}

#[derive(Serialize)]
pub struct BookmarkFolderRow {
    pub id: i64,
    pub name: String,
    pub parent_id: Option<i64>,
    pub position: i64,
    pub is_toolbar: bool,
}

#[derive(Serialize)]
pub struct ZoomRow {
    pub host: String,
    pub level: f64,
}

impl Database {
    pub fn open(path: &Path) -> crate::Result<Self> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let conn = Connection::open(path)?;
        // WAL: readers never block the writer; NORMAL sync is safe with WAL.
        // Foreign keys power folder cascade/SET NULL. The memory pragmas keep
        // SQLite lean on a phone (file-backed temp tables, ~256 KB cache, no
        // mmap); secure_delete overwrites freed pages so cleared data cannot
        // be read back from the file.
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA synchronous = NORMAL;
             PRAGMA foreign_keys = ON;
             PRAGMA temp_store = FILE;
             PRAGMA cache_size = -256;
             PRAGMA mmap_size = 0;
             PRAGMA secure_delete = ON;",
        )?;
        let fts5 = schema::fts5_available(&conn);
        schema::migrate(&conn, fts5)?;
        Ok(Self {
            conn: Mutex::new(conn),
            fts5: AtomicBool::new(fts5),
        })
    }

    /// Lock the connection. A panic that happened while the lock was held
    /// poisons it; the connection itself is still usable, and unwrapping here
    /// would turn every later call into a panic across the JNI boundary.
    fn conn(&self) -> MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn now() -> i64 {
        chrono::Utc::now().timestamp()
    }

    /// Current `PRAGMA user_version` (diagnostics).
    pub fn schema_version(&self) -> crate::Result<i32> {
        let conn = self.conn();
        Ok(conn.pragma_query_value(None, "user_version", |r| r.get(0))?)
    }

    /// Release unused SQLite heap buffers back to the allocator.
    pub fn shrink_memory(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute_batch("PRAGMA shrink_memory;")?;
        Ok(())
    }

    // ------------------------------------------------------------- bookmarks

    pub fn add_bookmark(&self, url: &str, title: &str) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute(
            "INSERT INTO bookmarks(url, title, added_at) VALUES(?1, ?2, ?3)
             ON CONFLICT(url) DO UPDATE SET title = excluded.title",
            params![url, title, Self::now()],
        )?;
        Ok(())
    }

    /// Like [`Self::add_bookmark`], but files the bookmark in `folder_id`
    /// (`None` leaves any existing folder alone). An empty title never
    /// overwrites a stored one.
    pub fn add_bookmark_in_folder(&self, url: &str, title: &str, folder_id: Option<i64>) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute(
            "INSERT INTO bookmarks(url, title, added_at, folder_id) VALUES(?1, ?2, ?3, ?4)
             ON CONFLICT(url) DO UPDATE SET
                 title = CASE WHEN excluded.title <> '' THEN excluded.title ELSE bookmarks.title END,
                 folder_id = COALESCE(excluded.folder_id, bookmarks.folder_id)",
            params![url, title, Self::now(), folder_id],
        )?;
        Ok(())
    }

    pub fn remove_bookmark(&self, url: &str) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM bookmarks WHERE url = ?1", params![url])?;
        Ok(())
    }

    pub fn is_bookmarked(&self, url: &str) -> crate::Result<bool> {
        let conn = self.conn();
        let mut stmt = conn.prepare("SELECT 1 FROM bookmarks WHERE url = ?1")?;
        let found = stmt.exists(params![url])?;
        Ok(found)
    }

    /// `[{url, title, added_at, folder_id}]`, newest first.
    pub fn bookmarks_json(&self) -> crate::Result<String> {
        let conn = self.conn();
        let mut stmt =
            conn.prepare("SELECT url, title, added_at, folder_id FROM bookmarks ORDER BY added_at DESC")?;
        let rows = stmt
            .query_map([], |r| {
                Ok(BookmarkRow {
                    url: r.get(0)?,
                    title: r.get(1)?,
                    added_at: r.get(2)?,
                    folder_id: r.get(3)?,
                })
            })?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    /// File an existing bookmark in `folder_id` (`None` = unfiled).
    pub fn move_bookmark_to_folder(&self, url: &str, folder_id: Option<i64>) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("UPDATE bookmarks SET folder_id = ?2 WHERE url = ?1", params![url, folder_id])?;
        Ok(())
    }

    /// Create a folder and return its id. `parent_id` nests it (folders may be
    /// nested arbitrarily deep); `is_toolbar` marks it for the bookmarks bar.
    pub fn create_bookmark_folder(&self, name: &str, parent_id: Option<i64>, is_toolbar: bool) -> crate::Result<i64> {
        let name = name.trim();
        if name.is_empty() {
            anyhow::bail!("bookmark folder name must not be empty");
        }
        let conn = self.conn();
        let position: i64 = conn.query_row(
            "SELECT COALESCE(MAX(position), 0) + 1 FROM bookmark_folders WHERE parent_id IS ?1",
            params![parent_id],
            |r| r.get(0),
        )?;
        conn.execute(
            "INSERT INTO bookmark_folders(name, parent_id, position, is_toolbar) VALUES(?1, ?2, ?3, ?4)",
            params![name, parent_id, position, i64::from(is_toolbar)],
        )?;
        Ok(conn.last_insert_rowid())
    }

    pub fn rename_bookmark_folder(&self, id: i64, name: &str) -> crate::Result<()> {
        let name = name.trim();
        if name.is_empty() {
            anyhow::bail!("bookmark folder name must not be empty");
        }
        let conn = self.conn();
        conn.execute("UPDATE bookmark_folders SET name = ?2 WHERE id = ?1", params![id, name])?;
        Ok(())
    }

    /// Delete a folder: child folders cascade, bookmarks inside become unfiled
    /// (folder_id = NULL) rather than disappearing.
    pub fn delete_bookmark_folder(&self, id: i64) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM bookmark_folders WHERE id = ?1", params![id])?;
        Ok(())
    }

    /// `[{id, name, parent_id, position, is_toolbar}]`, roots first.
    pub fn bookmark_folders_json(&self) -> crate::Result<String> {
        let conn = self.conn();
        let mut stmt = conn.prepare(
            "SELECT id, name, parent_id, position, is_toolbar FROM bookmark_folders
             ORDER BY parent_id IS NOT NULL ASC, parent_id ASC, position ASC, id ASC",
        )?;
        let rows = stmt
            .query_map([], |r| {
                Ok(BookmarkFolderRow {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    parent_id: r.get(2)?,
                    position: r.get(3)?,
                    is_toolbar: r.get::<_, i64>(4)? != 0,
                })
            })?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    /// Delete every bookmark and folder.
    pub fn clear_bookmarks(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute_batch("DELETE FROM bookmarks; DELETE FROM bookmark_folders;")?;
        Ok(())
    }

    // --------------------------------------------------------------- history

    pub fn add_history(&self, url: &str, title: &str) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute(
            "INSERT INTO history(url, title, visited_at) VALUES(?1, ?2, ?3)",
            params![url, title, Self::now()],
        )?;
        Ok(())
    }

    /// `[{url, title, visited_at}]`, newest first.
    ///
    /// Uses the FTS5 index when available (each word becomes a prefix query,
    /// words are ANDed), and falls back to escaped `LIKE` when FTS5 is missing
    /// or a query fails. An empty query returns the most recent rows.
    pub fn search_history_json(&self, query: &str, limit: i64) -> crate::Result<String> {
        let query = query.trim();
        if self.fts5.load(Ordering::Relaxed) && !query.is_empty() {
            let pattern = fts_query(query);
            if !pattern.is_empty() {
                match self.search_history_fts(&pattern, limit) {
                    Ok(json) => return Ok(json),
                    Err(e) => log::warn!("history FTS search failed ({e}); falling back to LIKE"),
                }
            }
        }
        self.search_history_like(query, limit)
    }

    fn search_history_fts(&self, pattern: &str, limit: i64) -> crate::Result<String> {
        let conn = self.conn();
        // MATCH stays inside a pure FTS query; the join back to `history`
        // happens on the rowid (primary key), which the index stores.
        let mut stmt = conn.prepare(
            "SELECT h.url, h.title, h.visited_at
             FROM history h
             WHERE h.id IN (SELECT rowid FROM history_fts WHERE history_fts MATCH ?1)
             ORDER BY h.visited_at DESC
             LIMIT ?2",
        )?;
        let rows = stmt
            .query_map(params![pattern, limit], |r| {
                Ok(HistoryRow {
                    url: r.get(0)?,
                    title: r.get(1)?,
                    visited_at: r.get(2)?,
                })
            })?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    fn search_history_like(&self, query: &str, limit: i64) -> crate::Result<String> {
        let conn = self.conn();
        let pattern = like_pattern(query);
        let mut stmt = conn.prepare(
            "SELECT url, title, visited_at FROM history
             WHERE url LIKE ?1 ESCAPE '\\' OR title LIKE ?1 ESCAPE '\\'
             ORDER BY visited_at DESC LIMIT ?2",
        )?;
        let rows = stmt
            .query_map(params![pattern, limit], |r| {
                Ok(HistoryRow {
                    url: r.get(0)?,
                    title: r.get(1)?,
                    visited_at: r.get(2)?,
                })
            })?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    pub fn clear_history(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM history", [])?;
        Ok(())
    }

    /// Delete every visit of one address.
    pub fn delete_history_url(&self, url: &str) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM history WHERE url = ?1", params![url])?;
        Ok(())
    }

    pub fn history_count(&self) -> crate::Result<i64> {
        let conn = self.conn();
        Ok(conn.query_row("SELECT COUNT(*) FROM history", [], |r| r.get(0))?)
    }

    /// Keep at most `keep` visits, dropping the oldest first. Returns how many
    /// rows were removed.
    pub fn prune_history(&self, keep: i64) -> crate::Result<i64> {
        if keep < 0 {
            anyhow::bail!("history keep count must not be negative");
        }
        let conn = self.conn();
        let count: i64 = conn.query_row("SELECT COUNT(*) FROM history", [], |r| r.get(0))?;
        let excess = count - keep;
        if excess <= 0 {
            return Ok(0);
        }
        let removed = conn.execute(
            "DELETE FROM history WHERE id IN (SELECT id FROM history ORDER BY visited_at ASC LIMIT ?1)",
            params![excess],
        )?;
        Ok(removed as i64)
    }

    // ------------------------------------------------------------------ zoom

    /// Remember the zoom for `host`; 100% removes the entry.
    pub fn set_zoom(&self, host: &str, level: f64) -> crate::Result<()> {
        let conn = self.conn();
        if (level - 1.0).abs() < 1e-6 {
            conn.execute("DELETE FROM zoom WHERE host = ?1", params![host])?;
        } else {
            conn.execute(
                "INSERT INTO zoom(host, level) VALUES(?1, ?2)
                 ON CONFLICT(host) DO UPDATE SET level = excluded.level",
                params![host, level],
            )?;
        }
        Ok(())
    }

    pub fn get_zoom(&self, host: &str) -> crate::Result<Option<f64>> {
        let conn = self.conn();
        let level = conn
            .query_row("SELECT level FROM zoom WHERE host = ?1", params![host], |r| r.get::<_, f64>(0))
            .optional()?;
        Ok(level)
    }

    /// `[{host, level}]` for every site with a stored zoom.
    pub fn zoom_levels_json(&self) -> crate::Result<String> {
        let conn = self.conn();
        let mut stmt = conn.prepare("SELECT host, level FROM zoom ORDER BY host")?;
        let rows = stmt
            .query_map([], |r| Ok(ZoomRow { host: r.get(0)?, level: r.get(1)? }))?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    pub fn clear_zoom(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM zoom", [])?;
        Ok(())
    }

    // -------------------------------------------------------------- favicons

    /// Cache the icon of `host` (replaces any previous one).
    pub fn put_favicon(&self, host: &str, mime: &str, data: &[u8]) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute(
            "INSERT INTO favicons(host, mime, data, fetched_at) VALUES(?1, ?2, ?3, ?4)
             ON CONFLICT(host) DO UPDATE SET
                 mime = excluded.mime, data = excluded.data, fetched_at = excluded.fetched_at",
            params![host, mime, data, Self::now()],
        )?;
        Ok(())
    }

    /// The cached icon of `host`: `(mime, bytes)`, or `None`.
    pub fn get_favicon(&self, host: &str) -> crate::Result<Option<(String, Vec<u8>)>> {
        let conn = self.conn();
        let icon = conn
            .query_row(
                "SELECT mime, data FROM favicons WHERE host = ?1",
                params![host],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        Ok(icon)
    }

    pub fn delete_favicon(&self, host: &str) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM favicons WHERE host = ?1", params![host])?;
        Ok(())
    }

    pub fn clear_favicons(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM favicons", [])?;
        Ok(())
    }

    /// Drop icons older than `ttl_secs` seconds, then the oldest ones until
    /// the table holds at most `max_bytes`. Returns how many were removed.
    pub fn prune_favicons(&self, ttl_secs: i64, max_bytes: i64) -> crate::Result<i64> {
        let conn = self.conn();
        let now = Self::now();
        let mut removed =
            conn.execute("DELETE FROM favicons WHERE fetched_at < ?1", params![now - ttl_secs])? as i64;
        if max_bytes >= 0 {
            loop {
                let total: i64 =
                    conn.query_row("SELECT COALESCE(SUM(LENGTH(data)), 0) FROM favicons", [], |r| r.get(0))?;
                if total <= max_bytes {
                    break;
                }
                let n = conn.execute(
                    "DELETE FROM favicons WHERE host = (SELECT host FROM favicons ORDER BY fetched_at ASC LIMIT 1)",
                    [],
                )? as i64;
                if n == 0 {
                    break;
                }
                removed += n;
            }
        }
        Ok(removed)
    }
}

/// Turn a search query into a safe FTS5 expression: split on whitespace and
/// non-alphanumerics, then prefix-match each fragment (`word*`), ANDed.
/// Quoting is avoided entirely, so FTS5 syntax characters (`-`, `:`, `(`,
/// `"`, …) in user input can never break the query. Returns `""` when nothing
/// usable remains (the caller then falls back to `LIKE`).
fn fts_query(query: &str) -> String {
    let mut fragments: Vec<String> = Vec::new();
    for token in query.split_whitespace() {
        let mut current = String::new();
        for c in token.chars() {
            if c.is_alphanumeric() {
                for lc in c.to_lowercase() {
                    current.push(lc);
                }
            } else if !current.is_empty() {
                fragments.push(std::mem::take(&mut current));
            }
        }
        if !current.is_empty() {
            fragments.push(current);
        }
    }
    fragments
        .iter()
        .map(|fragment| format!("{fragment}*"))
        .collect::<Vec<_>>()
        .join(" ")
}

/// Escape `%`, `_` and `\` for a `LIKE ... ESCAPE '\'` pattern (substring).
fn like_pattern(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 2);
    out.push('%');
    for c in text.chars() {
        if matches!(c, '%' | '_' | '\\') {
            out.push('\\');
        }
        out.push(c);
    }
    out.push('%');
    out
}