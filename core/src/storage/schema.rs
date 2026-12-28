//! Schema creation and migration for the Flint local store.
//!
//! The database carries a `PRAGMA user_version`. Steps are additive and
//! idempotent (`CREATE TABLE IF NOT EXISTS`, guarded `ALTER TABLE`s), so a
//! database written by the baseline build (version 0/1) upgrades in place and
//! a fresh one lands straight on [`SCHEMA_VERSION`].
//!
//! ```text
//! user_version 1 — baseline: bookmarks, history (+ idx_history_url/time)
//! user_version 2 — folders, zoom, favicons, downloads, stats, FTS5 index
//! ```

use rusqlite::{Connection, OptionalExtension};

/// Current schema level written to `PRAGMA user_version`.
pub const SCHEMA_VERSION: i32 = 2;

/// Whether the bundled SQLite was compiled with FTS5. The `bundled` feature of
/// `rusqlite` (libsqlite3-sys 0.30) always defines `SQLITE_ENABLE_FTS5`, but a
/// system-library build or a future flag change could drop it, so the choice is
/// probed at open time and history search falls back to `LIKE`.
pub fn fts5_available(conn: &Connection) -> bool {
    conn.execute_batch(
        "CREATE VIRTUAL TABLE temp._flint_fts_probe USING fts5(x);
         DROP TABLE temp._flint_fts_probe;",
    )
    .is_ok()
}

/// Does `table` have a column called `column` (case-insensitive)?
pub fn has_column(conn: &Connection, table: &str, column: &str) -> rusqlite::Result<bool> {
    let mut stmt = conn.prepare(&format!("PRAGMA table_info({table})"))?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let name: String = row.get(1)?;
        if name.eq_ignore_ascii_case(column) {
            return Ok(true);
        }
    }
    Ok(false)
}

fn fts_table_exists(conn: &Connection) -> rusqlite::Result<bool> {
    let found: Option<i64> = conn
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'history_fts'",
            [],
            |r| r.get(0),
        )
        .optional()?;
    Ok(found.is_some())
}

/// Bring `conn` up to [`SCHEMA_VERSION`]. Safe to call on every open.
///
/// `fts5` must be [`fts5_available`]; when true the FTS5 index over `history`
/// (with its sync triggers) is created and backfilled, when false the tables
/// that depend on it are still created and search uses `LIKE` instead.
pub fn migrate(conn: &Connection, fts5: bool) -> rusqlite::Result<()> {
    let version: i32 = conn.pragma_query_value(None, "user_version", |r| r.get(0))?;

    if version < 1 {
        // Baseline schema (kept byte-identical so old databases keep working).
        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS bookmarks (
                 url        TEXT PRIMARY KEY,
                 title      TEXT NOT NULL DEFAULT '',
                 added_at   INTEGER NOT NULL
             );
             CREATE TABLE IF NOT EXISTS history (
                 id         INTEGER PRIMARY KEY AUTOINCREMENT,
                 url        TEXT NOT NULL,
                 title      TEXT NOT NULL DEFAULT '',
                 visited_at INTEGER NOT NULL
             );
             CREATE INDEX IF NOT EXISTS idx_history_url ON history(url);
             CREATE INDEX IF NOT EXISTS idx_history_time ON history(visited_at);",
        )?;
    }

    if version < 2 {
        let has_folder = has_column(conn, "bookmarks", "folder_id")?;
        let has_position = has_column(conn, "bookmarks", "position")?;
        conn.execute_batch("BEGIN")?;
        let result = (|| -> rusqlite::Result<()> {
            conn.execute_batch(
                "CREATE TABLE IF NOT EXISTS bookmark_folders (
                     id         INTEGER PRIMARY KEY AUTOINCREMENT,
                     name       TEXT NOT NULL,
                     parent_id  INTEGER REFERENCES bookmark_folders(id) ON DELETE CASCADE,
                     position   INTEGER NOT NULL DEFAULT 0,
                     is_toolbar INTEGER NOT NULL DEFAULT 0
                 );
                 CREATE INDEX IF NOT EXISTS idx_bookmark_folders_parent ON bookmark_folders(parent_id);
                 CREATE TABLE IF NOT EXISTS zoom (
                     host  TEXT PRIMARY KEY,
                     level REAL NOT NULL
                 );
                 CREATE TABLE IF NOT EXISTS favicons (
                     host       TEXT PRIMARY KEY,
                     mime       TEXT NOT NULL,
                     data       BLOB NOT NULL,
                     fetched_at INTEGER NOT NULL
                 );
                 CREATE INDEX IF NOT EXISTS idx_favicons_fetched ON favicons(fetched_at);
                 CREATE TABLE IF NOT EXISTS downloads (
                     id          INTEGER PRIMARY KEY AUTOINCREMENT,
                     url         TEXT NOT NULL,
                     dest        TEXT NOT NULL,
                     file_name   TEXT NOT NULL DEFAULT '',
                     state       TEXT NOT NULL,
                     bytes       INTEGER NOT NULL DEFAULT 0,
                     total       INTEGER,
                     started_at  INTEGER NOT NULL,
                     finished_at INTEGER
                 );
                 CREATE INDEX IF NOT EXISTS idx_downloads_started ON downloads(started_at);
                 CREATE INDEX IF NOT EXISTS idx_downloads_state ON downloads(state);
                 CREATE TABLE IF NOT EXISTS stats_daily (
                     day     TEXT PRIMARY KEY,
                     visits  INTEGER NOT NULL DEFAULT 0,
                     blocked INTEGER NOT NULL DEFAULT 0
                 );
                 CREATE TABLE IF NOT EXISTS stats_domains (
                     day    TEXT NOT NULL,
                     kind   TEXT NOT NULL,
                     domain TEXT NOT NULL,
                     count  INTEGER NOT NULL DEFAULT 0,
                     PRIMARY KEY (day, kind, domain)
                 );
                 CREATE INDEX IF NOT EXISTS idx_stats_domains_kind_day ON stats_domains(kind, day);
                 CREATE TABLE IF NOT EXISTS stats_counters (
                     key   TEXT PRIMARY KEY,
                     value INTEGER NOT NULL DEFAULT 0
                 );",
            )?;
            if !has_folder {
                conn.execute_batch(
                    "ALTER TABLE bookmarks ADD COLUMN folder_id INTEGER REFERENCES bookmark_folders(id) ON DELETE SET NULL;",
                )?;
            }
            if !has_position {
                conn.execute_batch("ALTER TABLE bookmarks ADD COLUMN position INTEGER NOT NULL DEFAULT 0;")?;
            }
            conn.execute_batch(
                "CREATE INDEX IF NOT EXISTS idx_bookmarks_folder ON bookmarks(folder_id);",
            )?;
            Ok(())
        })();
        match result {
            Ok(()) => conn.execute_batch("COMMIT")?,
            Err(e) => {
                let _ = conn.execute_batch("ROLLBACK");
                return Err(e);
            }
        }
    }

    // The FTS index is not gated on user_version: a database first opened by a
    // build without FTS5 gains the index as soon as one with it appears.
    if fts5 && !fts_table_exists(conn)? {
        conn.execute_batch("BEGIN")?;
        let result = (|| -> rusqlite::Result<()> {
            conn.execute_batch(
                "CREATE VIRTUAL TABLE history_fts USING fts5(
                     url, title,
                     content='history', content_rowid='id',
                     tokenize='unicode61'
                 );
                 CREATE TRIGGER IF NOT EXISTS history_fts_ai AFTER INSERT ON history BEGIN
                     INSERT INTO history_fts(rowid, url, title) VALUES (new.id, new.url, new.title);
                 END;
                 CREATE TRIGGER IF NOT EXISTS history_fts_ad AFTER DELETE ON history BEGIN
                     INSERT INTO history_fts(history_fts, rowid, url, title)
                         VALUES ('delete', old.id, old.url, old.title);
                 END;
                 CREATE TRIGGER IF NOT EXISTS history_fts_au AFTER UPDATE OF url, title ON history BEGIN
                     INSERT INTO history_fts(history_fts, rowid, url, title)
                         VALUES ('delete', old.id, old.url, old.title);
                     INSERT INTO history_fts(rowid, url, title) VALUES (new.id, new.url, new.title);
                 END;
                 INSERT INTO history_fts(history_fts) VALUES ('rebuild');",
            )?;
            Ok(())
        })();
        match result {
            Ok(()) => conn.execute_batch("COMMIT")?,
            Err(e) => {
                let _ = conn.execute_batch("ROLLBACK");
                return Err(e);
            }
        }
    }

    if version < SCHEMA_VERSION {
        conn.pragma_update(None, "user_version", SCHEMA_VERSION)?;
    }
    Ok(())
}