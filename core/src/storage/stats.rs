//! Local-only usage statistics: daily activity, per-domain counts and
//! arbitrary counters. Everything stays in the SQLite file — zero telemetry.
//!
//! Days are local calendar days (`YYYY-MM-DD`), so the numbers line up with
//! what the user sees on the device.

use rusqlite::params;
use serde::Serialize;

use super::Database;

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct DailyStatRow {
    pub day: String,
    pub visits: i64,
    pub blocked: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct DomainCountRow {
    pub domain: String,
    pub count: i64,
}

/// The local calendar day, `offset_days` from today (negative = past), as
/// `YYYY-MM-DD`.
fn day_key(offset_days: i64) -> String {
    (chrono::Local::now() - chrono::Duration::days(offset_days))
        .format("%Y-%m-%d")
        .to_string()
}

/// Lowercased host of a URL, for per-domain counters. `None` when the URL
/// cannot be parsed (the daily counter still applies).
fn host_of(url: &str) -> Option<String> {
    url::Url::parse(url)
        .ok()
        .and_then(|u| u.host_str().map(|h| h.to_lowercase()))
}

impl Database {
    /// Count one page visit: today's `visits` plus the domain under `visited`.
    pub fn record_stats_visit(&self, url: &str) -> crate::Result<()> {
        self.record_stat(url, "visits", "visited")
    }

    /// Count one blocked request: today's `blocked` plus the domain under
    /// `blocked`.
    pub fn record_stats_blocked(&self, url: &str) -> crate::Result<()> {
        self.record_stat(url, "blocked", "blocked")
    }

    fn record_stat(&self, url: &str, daily_column: &str, domain_kind: &str) -> crate::Result<()> {
        let day = day_key(0);
        let host = host_of(url);
        let conn = self.conn();
        // The column name is one of two literals chosen above, never user input.
        conn.execute(
            &format!(
                "INSERT INTO stats_daily(day, {daily_column}) VALUES(?1, 1)
                 ON CONFLICT(day) DO UPDATE SET {daily_column} = {daily_column} + 1"
            ),
            params![day],
        )?;
        if let Some(host) = host {
            conn.execute(
                "INSERT INTO stats_domains(day, kind, domain, count) VALUES(?1, ?2, ?3, 1)
                 ON CONFLICT(day, kind, domain) DO UPDATE SET count = count + 1",
                params![day, domain_kind, host],
            )?;
        }
        Ok(())
    }

    /// Add `delta` to a named counter and return the new value.
    pub fn bump_stat_counter(&self, key: &str, delta: i64) -> crate::Result<i64> {
        let conn = self.conn();
        conn.execute(
            "INSERT INTO stats_counters(key, value) VALUES(?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = value + excluded.value",
            params![key, delta],
        )?;
        conn.query_row("SELECT value FROM stats_counters WHERE key = ?1", params![key], |r| r.get(0))
            .map_err(Into::into)
    }

    /// Current value of a named counter (0 when never set). SUM over no rows
    /// is NULL, so a missing key yields 0 instead of "no rows".
    pub fn stat_counter(&self, key: &str) -> crate::Result<i64> {
        let conn = self.conn();
        conn.query_row(
            "SELECT COALESCE(SUM(value), 0) FROM stats_counters WHERE key = ?1",
            params![key],
            |r| r.get(0),
        )
        .map_err(Into::into)
    }

    /// Daily activity for the last `days` local days (all days when
    /// `days <= 0`), oldest first, as `[{day, visits, blocked}]`.
    pub fn daily_stats_json(&self, days: i64) -> crate::Result<String> {
        let cutoff: Option<String> = if days > 0 { Some(day_key(days - 1)) } else { None };
        let conn = self.conn();
        let mut stmt = conn.prepare(
            "SELECT day, visits, blocked FROM stats_daily
             WHERE (?1 IS NULL OR day >= ?1) ORDER BY day ASC",
        )?;
        let rows = stmt
            .query_map(params![cutoff], |r| {
                Ok(DailyStatRow {
                    day: r.get(0)?,
                    visits: r.get(1)?,
                    blocked: r.get(2)?,
                })
            })?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    /// Top domains for a kind (`visited` or `blocked`) over the last `days`
    /// local days (all when `days <= 0`), as `[{domain, count}]`, most first.
    pub fn top_domains_json(&self, kind: &str, days: i64, limit: i64) -> crate::Result<String> {
        let cutoff: Option<String> = if days > 0 { Some(day_key(days - 1)) } else { None };
        let conn = self.conn();
        let mut stmt = conn.prepare(
            "SELECT domain, SUM(count) AS total FROM stats_domains
             WHERE kind = ?1 AND (?2 IS NULL OR day >= ?2)
             GROUP BY domain ORDER BY total DESC, domain ASC LIMIT ?3",
        )?;
        let rows = stmt
            .query_map(params![kind, cutoff, limit], |r| {
                Ok(DomainCountRow {
                    domain: r.get(0)?,
                    count: r.get(1)?,
                })
            })?
            .filter_map(Result::ok)
            .collect::<Vec<_>>();
        Ok(serde_json::to_string(&rows)?)
    }

    /// Delete every locally stored statistics row.
    pub fn reset_stats(&self) -> crate::Result<()> {
        let conn = self.conn();
        conn.execute_batch(
            "DELETE FROM stats_daily;
             DELETE FROM stats_domains;
             DELETE FROM stats_counters;",
        )?;
        Ok(())
    }
}