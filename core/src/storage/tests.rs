//! Functional smoke tests for the store. They run against the same bundled
//! SQLite the Android build ships, so FTS5, triggers, foreign keys and the
//! migrations are exercised for real.

use std::path::{Path, PathBuf};

use super::*;

fn temp_path(name: &str) -> PathBuf {
    std::env::temp_dir().join(format!("flint-store-test-{}-{}.sqlite3", std::process::id(), name))
}

fn remove_files(path: &Path) {
    for suffix in ["", "-wal", "-shm"] {
        let _ = std::fs::remove_file(format!("{}{}", path.display(), suffix));
    }
}

fn open_temp(name: &str) -> (Database, PathBuf) {
    let path = temp_path(name);
    remove_files(&path);
    let db = Database::open(&path).expect("open test database");
    (db, path)
}

fn json(text: &str) -> serde_json::Value {
    serde_json::from_str(text).expect("valid JSON")
}

#[test]
fn schema_is_versioned_and_wal() {
    let (db, path) = open_temp("schema");
    assert_eq!(db.schema_version().unwrap(), SCHEMA_VERSION);
    let mode: String = db.conn().pragma_query_value(None, "journal_mode", |r| r.get(0)).unwrap();
    assert_eq!(mode.to_lowercase(), "wal");
    drop(db);
    // Re-open: migration must be idempotent.
    let again = Database::open(&path).unwrap();
    assert_eq!(again.schema_version().unwrap(), SCHEMA_VERSION);
    remove_files(&path);
}

#[test]
fn bookmark_roundtrip_and_folders() {
    let (db, path) = open_temp("bookmarks");

    db.add_bookmark("https://a.test/", "A").unwrap();
    assert!(db.is_bookmarked("https://a.test/").unwrap());
    // Re-adding updates the title, never duplicates.
    db.add_bookmark("https://a.test/", "A2").unwrap();
    let rows = json(&db.bookmarks_json().unwrap());
    assert_eq!(rows.as_array().unwrap().len(), 1);
    assert_eq!(rows[0]["url"], "https://a.test/");
    assert_eq!(rows[0]["title"], "A2");
    assert!(rows[0]["added_at"].is_number());
    assert!(rows[0]["folder_id"].is_null());

    // Nested folders.
    assert!(db.create_bookmark_folder("  ", None, false).is_err(), "empty names are refused");
    let root = db.create_bookmark_folder("News", None, true).unwrap();
    let child = db.create_bookmark_folder("Tech", Some(root), false).unwrap();
    let folders = json(&db.bookmark_folders_json().unwrap());
    assert_eq!(folders.as_array().unwrap().len(), 2);
    assert_eq!(folders[0]["name"], "News");
    assert!(folders[0]["parent_id"].is_null());
    assert_eq!(folders[0]["is_toolbar"], true);
    assert_eq!(folders[1]["name"], "Tech");
    assert_eq!(folders[1]["parent_id"], root);

    db.rename_bookmark_folder(child, "Technology").unwrap();
    let folders = json(&db.bookmark_folders_json().unwrap());
    assert_eq!(folders[1]["name"], "Technology");

    db.add_bookmark_in_folder("https://b.test/", "B", Some(child)).unwrap();
    // An empty title must not clobber the stored one.
    db.add_bookmark_in_folder("https://b.test/", "", Some(root)).unwrap();
    let rows = json(&db.bookmarks_json().unwrap());
    let b = rows.as_array().unwrap().iter().find(|e| e["url"] == "https://b.test/").unwrap();
    assert_eq!(b["title"], "B");
    assert_eq!(b["folder_id"], root);

    db.move_bookmark_to_folder("https://b.test/", None).unwrap();
    let rows = json(&db.bookmarks_json().unwrap());
    let b = rows.as_array().unwrap().iter().find(|e| e["url"] == "https://b.test/").unwrap();
    assert!(b["folder_id"].is_null());

    // Deleting the root cascades to the child; the bookmark becomes unfiled
    // instead of vanishing.
    db.delete_bookmark_folder(root).unwrap();
    assert_eq!(json(&db.bookmark_folders_json().unwrap()).as_array().unwrap().len(), 0);
    let rows = json(&db.bookmarks_json().unwrap());
    let b = rows.as_array().unwrap().iter().find(|e| e["url"] == "https://b.test/").unwrap();
    assert!(b["folder_id"].is_null());

    db.remove_bookmark("https://a.test/").unwrap();
    assert!(!db.is_bookmarked("https://a.test/").unwrap());

    db.add_bookmark("https://c.test/", "C").unwrap();
    db.clear_bookmarks().unwrap();
    assert_eq!(db.bookmarks_json().unwrap(), "[]");
    remove_files(&path);
}

#[test]
fn history_search_uses_fts_then_falls_back() {
    let (db, path) = open_temp("history");
    db.add_history("https://rust-lang.org/", "Rust language").unwrap();
    db.add_history("https://example.com/page", "Example Page").unwrap();
    db.add_history("https://other.test/100%_done", "100% done").unwrap();

    // The FTS index exists (bundled SQLite has FTS5) and is backfilled.
    let indexed: i64 = db
        .conn()
        .query_row("SELECT COUNT(*) FROM sqlite_master WHERE name = 'history_fts'", [], |r| r.get(0))
        .unwrap();
    assert_eq!(indexed, 1);

    let hits = |q: &str| json(&db.search_history_json(q, 10).unwrap()).as_array().unwrap().len();
    assert_eq!(hits("rust"), 1);
    assert_eq!(hits("RUST lang"), 1, "case-insensitive, words ANDed");
    assert_eq!(hits("example page"), 1);
    assert_eq!(hits("zzzzz"), 0);
    assert_eq!(hits("100%"), 1, "LIKE wildcards in the query are literal");
    assert_eq!(hits("\"-(:*"), 0, "FTS syntax characters never break the query");
    assert_eq!(hits(""), 3, "empty query lists recent history");
    assert_eq!(json(&db.search_history_json("", 2).unwrap()).as_array().unwrap().len(), 2);

    // Delete keeps the index in sync (trigger).
    db.delete_history_url("https://rust-lang.org/").unwrap();
    assert_eq!(hits("rust"), 0);
    assert_eq!(db.history_count().unwrap(), 2);

    db.clear_history().unwrap();
    assert_eq!(db.history_count().unwrap(), 0);
    remove_files(&path);
}

#[test]
fn search_helpers() {
    assert_eq!(fts_query("rust-lang.org"), "rust* lang* org*");
    assert_eq!(fts_query("  Hello, World!  "), "hello* world*");
    assert_eq!(fts_query("!!!"), "");
    assert_eq!(like_pattern("a_b%c"), "%a\\_b\\%c%");
    assert_eq!(like_pattern(""), "%%");
}

#[test]
fn history_prune_keeps_newest() {
    let (db, path) = open_temp("prune");
    for i in 0..5 {
        db.add_history(&format!("https://p{i}.test/"), &format!("P{i}")).unwrap();
    }
    assert_eq!(db.history_count().unwrap(), 5);
    assert_eq!(db.prune_history(3).unwrap(), 2);
    assert_eq!(db.history_count().unwrap(), 3);
    assert_eq!(db.prune_history(10).unwrap(), 0);
    assert!(db.prune_history(-1).is_err());
    remove_files(&path);
}

#[test]
fn downloads_lifecycle() {
    let (db, path) = open_temp("downloads");
    let id = db.add_download("https://a.test/f.zip", "/sdcard/Download/f.zip", "f.zip").unwrap();
    assert!(id > 0);
    db.update_download_progress(id, 100, Some(1000)).unwrap();
    db.update_download_progress(id, 50, None).unwrap(); // bytes never regress
    let rows = json(&db.downloads_json(10).unwrap());
    assert_eq!(rows[0]["id"], id);
    assert_eq!(rows[0]["state"], "in_progress");
    assert_eq!(rows[0]["bytes"], 100);
    assert_eq!(rows[0]["total"], 1000);
    assert!(rows[0]["finished_at"].is_null());

    db.set_download_state(id, DownloadState::Paused).unwrap();
    assert_eq!(json(&db.downloads_json(10).unwrap())[0]["state"], "paused");

    db.finish_download(id, DownloadState::Completed, 1000, Some(1000)).unwrap();
    let rows = json(&db.downloads_json(10).unwrap());
    assert_eq!(rows[0]["state"], "completed");
    assert!(!rows[0]["finished_at"].is_null());

    // A restart marks leftovers as failed.
    let stale = db.add_download("https://a.test/g.zip", "/sdcard/Download/g.zip", "g.zip").unwrap();
    db.fail_unfinished_downloads().unwrap();
    let rows = json(&db.downloads_json(10).unwrap());
    let stale_row = rows.as_array().unwrap().iter().find(|e| e["id"] == stale).unwrap();
    assert_eq!(stale_row["state"], "failed");
    assert_eq!(rows.as_array().unwrap().iter().find(|e| e["id"] == id).unwrap()["state"], "completed");

    db.remove_download(id).unwrap();
    db.clear_downloads().unwrap();
    assert_eq!(db.downloads_json(10).unwrap(), "[]");
    remove_files(&path);
}

#[test]
fn zoom_and_favicons() {
    let (db, path) = open_temp("zoom");
    db.set_zoom("a.test", 1.5).unwrap();
    assert_eq!(db.get_zoom("a.test").unwrap(), Some(1.5));
    db.set_zoom("a.test", 1.0).unwrap(); // 100% removes the entry
    assert_eq!(db.get_zoom("a.test").unwrap(), None);
    db.set_zoom("b.test", 0.8).unwrap();
    let rows = json(&db.zoom_levels_json().unwrap());
    assert_eq!(rows.as_array().unwrap().len(), 1);
    assert_eq!(rows[0]["host"], "b.test");
    assert_eq!(rows[0]["level"], 0.8);
    db.clear_zoom().unwrap();
    assert_eq!(db.zoom_levels_json().unwrap(), "[]");

    db.put_favicon("a.test", "image/png", &[1, 2, 3, 4]).unwrap();
    let (mime, data) = db.get_favicon("a.test").unwrap().unwrap();
    assert_eq!(mime, "image/png");
    assert_eq!(data, vec![1, 2, 3, 4]);
    db.put_favicon("a.test", "image/x-icon", &[9]).unwrap(); // replaces
    let (mime, data) = db.get_favicon("a.test").unwrap().unwrap();
    assert_eq!(mime, "image/x-icon");
    assert_eq!(data, vec![9]);
    assert!(db.get_favicon("nope.test").unwrap().is_none());
    db.delete_favicon("a.test").unwrap();
    assert!(db.get_favicon("a.test").unwrap().is_none());

    // Pruning by age and by size.
    db.put_favicon("old.test", "image/png", &[0u8; 100]).unwrap();
    db.conn()
        .execute("UPDATE favicons SET fetched_at = fetched_at - 999999 WHERE host = 'old.test'", [])
        .unwrap();
    db.put_favicon("new.test", "image/png", &[0u8; 100]).unwrap();
    let removed = db.prune_favicons(3600, 50).unwrap();
    assert!(removed >= 1, "stale icon removed, size budget enforced");
    assert!(db.get_favicon("old.test").unwrap().is_none());
    remove_files(&path);
}

#[test]
fn stats_are_local_and_queryable() {
    let (db, path) = open_temp("stats");
    db.record_stats_visit("https://a.test/x").unwrap();
    db.record_stats_visit("https://a.test/y").unwrap();
    db.record_stats_visit("https://b.test/").unwrap();
    db.record_stats_blocked("https://ads.test/z").unwrap();
    // A URL without a host still counts as daily activity.
    db.record_stats_visit("not a url").unwrap();

    let daily = json(&db.daily_stats_json(7).unwrap());
    assert_eq!(daily.as_array().unwrap().len(), 1);
    assert_eq!(daily[0]["visits"], 4);
    assert_eq!(daily[0]["blocked"], 1);

    let visited = json(&db.top_domains_json("visited", 7, 10).unwrap());
    assert_eq!(visited[0]["domain"], "a.test");
    assert_eq!(visited[0]["count"], 2);
    assert_eq!(visited[1]["domain"], "b.test");
    let blocked = json(&db.top_domains_json("blocked", 7, 10).unwrap());
    assert_eq!(blocked[0]["domain"], "ads.test");

    db.bump_stat_counter("tabs_opened", 3).unwrap();
    db.bump_stat_counter("tabs_opened", -1).unwrap();
    assert_eq!(db.stat_counter("tabs_opened").unwrap(), 2);
    assert_eq!(db.stat_counter("never_set").unwrap(), 0);

    db.reset_stats().unwrap();
    assert_eq!(db.daily_stats_json(30).unwrap(), "[]");
    assert_eq!(db.top_domains_json("visited", 30, 10).unwrap(), "[]");
    assert_eq!(db.stat_counter("tabs_opened").unwrap(), 0);
    remove_files(&path);
}

#[test]
fn baseline_database_migrates_in_place() {
    // A database written by the baseline build: old schema, no user_version,
    // existing rows. Opening it with the new code must preserve everything.
    let path = temp_path("baseline");
    remove_files(&path);
    {
        let conn = rusqlite::Connection::open(&path).unwrap();
        conn.execute_batch(
            "CREATE TABLE bookmarks (
                 url        TEXT PRIMARY KEY,
                 title      TEXT NOT NULL DEFAULT '',
                 added_at   INTEGER NOT NULL
             );
             CREATE TABLE history (
                 id         INTEGER PRIMARY KEY AUTOINCREMENT,
                 url        TEXT NOT NULL,
                 title      TEXT NOT NULL DEFAULT '',
                 visited_at INTEGER NOT NULL
             );
             INSERT INTO bookmarks VALUES ('https://old.test/', 'Old', 123);
             INSERT INTO history(url, title, visited_at) VALUES ('https://old.test/h', 'Old H', 456);",
        )
        .unwrap();
    }

    let db = Database::open(&path).unwrap();
    assert_eq!(db.schema_version().unwrap(), SCHEMA_VERSION);
    assert!(db.is_bookmarked("https://old.test/").unwrap());
    let rows = json(&db.bookmarks_json().unwrap());
    assert_eq!(rows[0]["title"], "Old");
    assert_eq!(rows[0]["added_at"], 123);
    assert!(rows[0]["folder_id"].is_null());
    assert_eq!(json(&db.search_history_json("old", 10).unwrap()).as_array().unwrap().len(), 1);

    // The new features work on the migrated database.
    let root = db.create_bookmark_folder("Migrated", None, false).unwrap();
    db.add_bookmark_in_folder("https://old.test/", "Old", Some(root)).unwrap();
    let rows = json(&db.bookmarks_json().unwrap());
    assert_eq!(rows[0]["folder_id"], root);
    db.set_zoom("old.test", 1.25).unwrap();
    assert_eq!(db.get_zoom("old.test").unwrap(), Some(1.25));
    remove_files(&path);
}