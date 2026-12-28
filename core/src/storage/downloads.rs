//! Download records: state machine, progress and listing.
//!
//! Rows are pruned to the [`MAX_DOWNLOADS`] most recent entries on insert.
//! States are stored as snake_case strings so the JSON handed to the Kotlin
//! shell reads the same way.

use rusqlite::params;
use serde::{Deserialize, Serialize};

use super::Database;

/// Download records kept in the database (the oldest are dropped first).
pub const MAX_DOWNLOADS: i64 = 500;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DownloadState {
    InProgress,
    Paused,
    Completed,
    Failed,
    Cancelled,
}

impl DownloadState {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::InProgress => "in_progress",
            Self::Paused => "paused",
            Self::Completed => "completed",
            Self::Failed => "failed",
            Self::Cancelled => "cancelled",
        }
    }

    /// Unknown strings are treated as failures (the download never finished).
    pub fn parse(text: &str) -> Self {
        match text {
            "in_progress" => Self::InProgress,
            "paused" => Self::Paused,
            "completed" => Self::Completed,
            "cancelled" => Self::Cancelled,
            _ => Self::Failed,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct DownloadRow {
    pub id: i64,
    pub url: String,
    pub dest: String,
    pub file_name: String,
    pub state: DownloadState,
    /// Bytes received so far.
    pub bytes: i64,
    /// Total size when the server announced one.
    pub total: Option<i64>,
    pub started_at: i64,
    pub finished_at: Option<i64>,
}

impl Database {
    /// Record a new download and return its id. Prunes the list to
    /// [`MAX_DOWNLOADS`] entries.
    pub fn add_download(&self, url: &str, dest: &str, file_name: &str) -> crate::Result<i64> {
        let conn = self.conn();
        conn.execute(
            "INSERT INTO downloads(url, dest, file_name, state, bytes, started_at)
             VALUES(?1, ?2, ?3, ?4, 0, ?5)",
            params![url, dest, file_name, DownloadState::InProgress.as_str(), Self::now()],
        )?;
        let id = conn.last_insert_rowid();
        conn.execute(
            "DELETE FROM downloads WHERE id NOT IN
                 (SELECT id FROM downloads ORDER BY started_at DESC, id DESC LIMIT ?1)",
            params![MAX_DOWNLOADS],
        )?;
        Ok(id)
    }

    pub fn set_download_state(&self, id: i64, state: DownloadState) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("UPDATE downloads SET state = ?2 WHERE id = ?1", params![id, state.as_str()])?;
        Ok(())
    }

    /// Progress tick. `bytes` never goes backwards; a `None` total keeps the
    /// value already stored.
    pub fn update_download_progress(&self, id: i64, bytes: i64, total: Option<i64>) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute(
            "UPDATE downloads SET bytes = MAX(bytes, ?2), total = COALESCE(?3, total) WHERE id = ?1",
            params![id, bytes, total],
        )?;
        Ok(())
    }

    /// Final state for a download, stamping `finished_at`.
    pub fn finish_download(
        &self,
        id: i64,
        state: DownloadState,
        bytes: i64,
        total: Option<i64>,
    ) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute(
            "UPDATE downloads SET state = ?2, bytes = MAX(bytes, ?3), total = COALESCE(?4, total),
                 finished_at = ?5
             WHERE id = ?1",
            params![id, state.as_str(), bytes, total, Self::now()],
        )?;
        Ok(())
    }

    /// Most recent first, as a JSON array of download rows.
    pub fn downloads_json(&self, limit: i64) -> crate::Result<String> {
        let conn = self.conn();
        let mut stmt = conn.prepare(
            "SELECT id, url, dest, file_name, state, bytes, total, started_at, finished_at
             FROM downloads ORDER BY started_at DESC, id DESC LIMIT ?1",
        )?;
        let rows = stmt
            .query_map(params![limit], |r| {
                Ok(DownloadRow {
                    id: r.get(0)?,
                    url: r.get(1)?,
                    dest: r.get(2)?,
                    file_name: r.get(3)?,
                    state: DownloadState::parse(&r.get::<_, String>(4)?),
                    bytes: r.get(5)?,
                    total: r.get(6)?,
                    started_at: r.get(7)?,
                    finished_at: r.get(8)?,
                })
            })?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    pub fn remove_download(&self, id: i64) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM downloads WHERE id = ?1", params![id])?;
        Ok(())
    }

    pub fn clear_downloads(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute("DELETE FROM downloads", [])?;
        Ok(())
    }

    /// Downloads still marked in progress when the process died can never
    /// finish: mark them failed. Call once at startup.
    pub fn fail_unfinished_downloads(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute(
            "UPDATE downloads SET state = ?1, finished_at = ?2 WHERE state = ?3",
            params![
                DownloadState::Failed.as_str(),
                Self::now(),
                DownloadState::InProgress.as_str()
            ],
        )?;
        Ok(())
    }
}