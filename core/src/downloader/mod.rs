//! Multi-connection ranged download engine.
//!
//! Port of Gunwale's `downloader.rs` (MIT) to Flint's async stack
//! (reqwest + tokio). The public API is unchanged from the baseline:
//! [`DownloaderRegistry::new`], [`start`](DownloaderRegistry::start),
//! [`pause`](DownloaderRegistry::pause), [`resume`](DownloaderRegistry::resume),
//! [`cancel`](DownloaderRegistry::cancel),
//! [`progress`](DownloaderRegistry::progress),
//! [`shutdown_all`](DownloaderRegistry::shutdown_all) — plus a
//! [`state`](DownloaderRegistry::state) getter.
//!
//! How it works:
//! * The first request is already the download (`GET` with `Range: bytes=0-`,
//!   redirects followed manually, up to 10 hops). Its answer tells the size
//!   and whether the server sends parts — no probe round trip.
//! * Files at or above [`MIN_MULTIPART_BYTES`] are split across up to
//!   [`MAX_WORKERS`] parallel workers that write into a part file at exact
//!   offsets, with dynamic work-stealing so one slow connection can never
//!   stall the final stretch (see [`multipart`]).
//! * Servers that reject parallel ranges (403/429) or ignore `Range` fall
//!   back transparently to a single stream (see [`single`]), which can itself
//!   resume mid-file when the server accepts ranges.
//! * Pause/resume/cancel park workers on a [`Notify`] gate — 0% CPU while
//!   paused (see [`control`]).
//! * Same-origin cookies are carried across CDN redirects, and never leak to
//!   a different origin (see [`net`]).
//! * Memory stays flat for phone-sized budgets: one network chunk per worker
//!   in flight, nothing buffered whole, part files preallocated sparse.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;

use anyhow::{bail, Context};
use parking_lot::RwLock;

mod control;
mod disk;
mod multipart;
mod net;
mod single;

use control::DownloadControl;
use multipart::MultipartOutcome;
use net::CookieJar;

/// Minimum file size (bytes) before a download is split across parallel
/// workers. Below it, one stream is cheaper than the setup.
pub(crate) const MIN_MULTIPART_BYTES: u64 = 2 * 1024 * 1024;

/// Maximum parallel range workers. Gunwale uses 16 on desktop; a phone gains
/// little past 8, and every worker costs a connection plus a chunk buffer.
pub(crate) const MAX_WORKERS: usize = 8;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DownloadState {
    Running,
    Paused,
    Completed,
    Cancelled,
    Failed,
}

impl DownloadState {
    fn is_terminal(self) -> bool {
        matches!(self, Self::Completed | Self::Cancelled | Self::Failed)
    }
}

pub(crate) struct Task {
    state: RwLock<DownloadState>,
    downloaded: AtomicU64,
    total: AtomicU64,
    control: DownloadControl,
    /// The unfinished file, while there is one. Deterministic (name + id), so
    /// [`DownloaderRegistry::cancel`] can remove it right away without waiting
    /// for the workers to notice.
    part_path: PathBuf,
    /// The final file path — `part_path` renamed into place on success. Kept so
    /// the shell can hand a completed download to the user (open / share / save).
    dest: PathBuf,
}

pub struct DownloaderRegistry {
    dir: PathBuf,
    tasks: RwLock<HashMap<u64, Arc<Task>>>,
    next_id: AtomicU64,
    cookies: Arc<CookieJar>,
    rt: tokio::runtime::Runtime,
}

impl DownloaderRegistry {
    pub fn new(dir: PathBuf) -> Self {
        let _ = std::fs::create_dir_all(&dir);
        let rt = tokio::runtime::Builder::new_multi_thread()
            // Downloads are I/O bound; four threads leave room for up to
            // MAX_WORKERS range workers plus the coordinator without starving.
            .worker_threads(4)
            .enable_all()
            .build()
            .expect("failed to build downloader runtime");
        Self {
            dir,
            tasks: RwLock::new(HashMap::new()),
            next_id: AtomicU64::new(1),
            cookies: Arc::new(CookieJar::default()),
            rt,
        }
    }

    /// Start a download of `url`, saved as `file_name` under the registry's
    /// directory. Returns the task id immediately; poll
    /// [`progress`](Self::progress) / [`state`](Self::state).
    pub fn start(&self, url: &str, file_name: &str) -> crate::Result<u64> {
        self.start_with_cookie(url, file_name, None)
    }

    pub fn start_with_cookie(
        &self,
        url: &str,
        file_name: &str,
        cookie_header: Option<&str>,
    ) -> crate::Result<u64> {
        // Validate before creating the task, so a bad URL never leaves a
        // phantom entry behind.
        let parsed = url::Url::parse(url).context("invalid download URL")?;
        if !matches!(parsed.scheme(), "http" | "https") {
            bail!("unsupported URL scheme: {}", parsed.scheme());
        }
        if let Some(cookie) = cookie_header.filter(|c| !c.trim().is_empty()) {
            self.cookies.seed_header(&parsed, cookie);
        }
        let client = net::build_client()?;

        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let dest = self.safe_dest(file_name);
        let part_path = part_path_for(&dest, id);
        let task = Arc::new(Task {
            state: RwLock::new(DownloadState::Running),
            downloaded: AtomicU64::new(0),
            total: AtomicU64::new(0),
            control: DownloadControl::new(),
            part_path,
            dest: dest.clone(),
        });
        self.tasks.write().insert(id, task.clone());

        let cookies = Arc::clone(&self.cookies);
        let url = url.to_string();
        self.rt.spawn(async move {
            run_task(id, task, client, cookies, url, dest).await;
        });

        Ok(id)
    }

    /// Pause a running download. Workers park at their next chunk boundary
    /// with 0% CPU until [`resume`](Self::resume) or [`cancel`](Self::cancel).
    pub fn pause(&self, id: u64) {
        if let Some(task) = self.tasks.read().get(&id) {
            let mut state = task.state.write();
            if *state == DownloadState::Running {
                task.control.pause();
                *state = DownloadState::Paused;
            }
        }
    }

    /// Resume a paused download.
    pub fn resume(&self, id: u64) {
        if let Some(task) = self.tasks.read().get(&id) {
            let mut state = task.state.write();
            if *state == DownloadState::Paused {
                *state = DownloadState::Running;
                task.control.resume();
            }
        }
    }

    /// Cancel a download for good. The unfinished part file goes right now;
    /// workers drop their connections at the next checkpoint.
    pub fn cancel(&self, id: u64) {
        if let Some(task) = self.tasks.read().get(&id) {
            task.control.cancel();
            remove_file_quiet(&task.part_path);
            let mut state = task.state.write();
            if !state.is_terminal() {
                *state = DownloadState::Cancelled;
            }
        }
    }

    /// Progress 0.0..=1.0, or `None` when the total size is unknown (or the id
    /// is unknown). The JNI layer maps `None` to -1.0.
    pub fn progress(&self, id: u64) -> Option<f64> {
        self.tasks.read().get(&id).and_then(|task| {
            let total = task.total.load(Ordering::Relaxed);
            if total == 0 {
                None
            } else {
                let done = task.downloaded.load(Ordering::Relaxed).min(total);
                Some((done as f64 / total as f64).min(1.0))
            }
        })
    }

    /// Current state of a download, or `None` when the id is unknown.
    pub fn state(&self, id: u64) -> Option<DownloadState> {
        self.tasks.read().get(&id).map(|task| *task.state.read())
    }

    /// Final file path for a download, or `None` when the id is unknown. Only
    /// meaningful once [`state`](Self::state) is `Completed` — before then the
    /// bytes live in the `.part` file, not at this path.
    pub fn path(&self, id: u64) -> Option<PathBuf> {
        self.tasks.read().get(&id).map(|task| task.dest.clone())
    }

    /// Bytes downloaded so far and total expected bytes (0 when unknown).
    pub fn byte_counts(&self, id: u64) -> Option<(u64, u64)> {
        self.tasks.read().get(&id).map(|task| {
            (
                task.downloaded.load(Ordering::Relaxed),
                task.total.load(Ordering::Relaxed),
            )
        })
    }

    /// Cancel every download (e.g. on engine shutdown). Idempotent.
    pub fn shutdown_all(&self) {
        for task in self.tasks.read().values() {
            task.control.cancel();
            remove_file_quiet(&task.part_path);
            let mut state = task.state.write();
            if !state.is_terminal() {
                *state = DownloadState::Cancelled;
            }
        }
    }

    fn safe_dest(&self, file_name: &str) -> PathBuf {
        self.dir.join(sanitize_file_name(file_name))
    }
}

/// A safe name for `file_name`: no path separators, no control characters,
/// no traversal (`.`/`..`), bounded length (room for the `.id.part` suffix
/// under a 255-byte name limit).
fn sanitize_file_name(file_name: &str) -> String {
    let mut clean = String::new();
    for c in file_name.chars() {
        if clean.len() >= 196 {
            break;
        }
        if c.is_alphanumeric() || "*+-.() ".contains(c) {
            clean.push(c);
        }
    }
    let clean = clean.trim();
    if clean.is_empty() || clean.trim_matches('.').is_empty() {
        "download".to_string()
    } else {
        clean.to_string()
    }
}

impl Drop for DownloaderRegistry {
    fn drop(&mut self) {
        // Never leave a running download or an unfinished file behind.
        self.shutdown_all();
    }
}

/// The unfinished file for `dest`: `<name>.<id>.part` in the same directory.
/// The id keeps two downloads of the same name from writing one file.
fn part_path_for(dest: &Path, id: u64) -> PathBuf {
    let mut os = dest.as_os_str().to_os_string();
    os.push(format!(".{id}.part"));
    PathBuf::from(os)
}

fn remove_file_quiet(path: &Path) {
    match std::fs::remove_file(path) {
        Err(e) if e.kind() != std::io::ErrorKind::NotFound => {
            log::warn!("could not remove {}: {e}", path.display());
        }
        _ => {}
    }
}

/// The per-download coordinator: open, pick a path, transfer, finalize.
async fn run_task(
    id: u64,
    task: Arc<Task>,
    client: reqwest::Client,
    cookies: Arc<CookieJar>,
    url: String,
    dest: PathBuf,
) {
    let result = transfer(&task, &client, &cookies, &url).await;

    // Cancel wins over everything: no partial file, no final file, no rename.
    if task.control.is_cancelled() {
        remove_file_quiet(&task.part_path);
        *task.state.write() = DownloadState::Cancelled;
        return;
    }

    match result {
        Ok(()) => {
            // Put the bytes on durable storage before the file gets its name.
            if let Ok(file) = std::fs::File::open(&task.part_path) {
                let _ = file.sync_all();
            }
            if let Err(e) = std::fs::rename(&task.part_path, &dest) {
                log::warn!("download {id}: could not finalize {}: {e}", dest.display());
                remove_file_quiet(&task.part_path);
                *task.state.write() = cancelled_or_failed(&task);
                return;
            }
            // A cancel that lands while the file is being renamed still wins:
            // a cancelled download leaves no file behind (Gunwale's rule).
            if task.control.is_cancelled() {
                remove_file_quiet(&dest);
                *task.state.write() = DownloadState::Cancelled;
                return;
            }
            *task.state.write() = DownloadState::Completed;
            log::info!("download {id} completed: {}", dest.display());
        }
        Err(e) => {
            remove_file_quiet(&task.part_path);
            let state = cancelled_or_failed(&task);
            if state == DownloadState::Failed {
                log::warn!("download {id} failed: {e:#}");
            }
            *task.state.write() = state;
        }
    }
}

/// The terminal state after a failed transfer: a cancel that raced the failure
/// wins, so the list never shows `Failed` for something the user cancelled.
fn cancelled_or_failed(task: &Task) -> DownloadState {
    if task.control.is_cancelled() {
        DownloadState::Cancelled
    } else {
        DownloadState::Failed
    }
}

/// Get the whole file into the part file. Returns `Ok(())` only when every
/// byte has arrived; the caller renames.
async fn transfer(
    task: &Arc<Task>,
    client: &reqwest::Client,
    cookies: &Arc<CookieJar>,
    url: &str,
) -> crate::Result<()> {
    // The first request is already the download: `Range: bytes=0-` tells the
    // size and whether the server sends parts, with no probe round trip.
    let mut opened = net::fetch_opened(client, cookies, &task.control, url).await?;
    task.total.store(opened.total.unwrap_or(0), Ordering::Relaxed);

    let want_multipart = opened.supports_range
        && opened.total.is_some_and(|t| t >= MIN_MULTIPART_BYTES);
    if let (true, Some(size)) = (want_multipart, opened.total) {
        let workers = ((size / multipart::MIN_SLICE_BYTES).max(1) as usize).clamp(2, MAX_WORKERS);
        if workers > 1 {
            // `supports_range` guarantees the answer is open.
            if let Some(first) = opened.answer.take() {
                match multipart::run_multipart(
                    task,
                    client,
                    cookies,
                    &opened.final_url,
                    size,
                    workers,
                    first,
                )
                .await
                {
                    MultipartOutcome::Done => return Ok(()),
                    MultipartOutcome::FallbackToSingle => {
                        log::debug!("download: no parallel ranges, one stream instead");
                        // Start over from the original URL: signed CDN redirects
                        // expire, and the partial part file goes.
                        remove_file_quiet(&task.part_path);
                        task.downloaded.store(0, Ordering::Relaxed);
                        opened.final_url = url.to_string();
                        opened.answer = None;
                    }
                    MultipartOutcome::Failed(error) => anyhow::bail!(error),
                }
            }
        }
    }

    // Either a small file, a server without ranges, or the fallback: one stream.
    single::run_single_stream(task, client, cookies, opened).await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn file_names_are_sanitized() {
        assert_eq!(sanitize_file_name("report.pdf"), "report.pdf");
        assert_eq!(sanitize_file_name("report (1).pdf"), "report (1).pdf");
        assert_eq!(sanitize_file_name("instalação ё.exe"), "instalação ё.exe");
        // Traversal and separators can never escape the directory.
        assert_eq!(sanitize_file_name("../../etc/passwd"), "....etcpasswd");
        assert_eq!(sanitize_file_name("/absolute/path"), "absolutepath");
        assert_eq!(sanitize_file_name(".."), "download");
        assert_eq!(sanitize_file_name("..."), "download");
        assert_eq!(sanitize_file_name(""), "download");
        assert_eq!(sanitize_file_name("   "), "download");
        // Control characters are dropped.
        assert_eq!(sanitize_file_name("a\u{0}b\u{1}c"), "abc");
        // The name is bounded, leaving room for the `.id.part` suffix.
        let long = sanitize_file_name(&"x".repeat(500));
        assert_eq!(long.len(), 196);
        assert!(part_path_for(&Path::new("/d").join(long.as_str()), 7)
            .to_string_lossy()
            .len()
            < 255);
    }

    #[test]
    fn part_files_carry_the_id() {
        let dest = Path::new("/d/file.bin");
        assert_eq!(part_path_for(dest, 3), Path::new("/d/file.bin.3.part"));
    }
}