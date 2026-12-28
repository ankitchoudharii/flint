//! Parallel byte-range workers with dynamic work stealing.
//!
//! Port of Gunwale's `WorkPool` / `multipart_worker` to async `reqwest`:
//! the file is split into equal slices; every worker pulls a slice from the
//! shared pool and writes it at exact offsets through its own file handle.
//! An idle worker steals the tail of the largest remaining slice (when at
//! least [`MIN_STEAL_REMAINING_BYTES`] remain), so one slow connection can
//! never stall the final stretch.
//!
//! Memory stays flat regardless of file size: each worker handles one network
//! chunk at a time (hyper bounds chunk size), and nothing is ever buffered
//! whole. Up to [`MAX_WORKERS`] workers run in parallel on a phone.

use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;

use futures::StreamExt;
use parking_lot::Mutex;
use reqwest::Response;

use super::disk;
use super::net::{self, CookieJar};
use super::Task;

/// Minimum remaining bytes in an active slice before an idle worker steals
/// half of it.
const MIN_STEAL_REMAINING_BYTES: u64 = 256 * 1024;

/// Minimum slice size when deciding how many workers to spawn.
pub(crate) const MIN_SLICE_BYTES: u64 = 64 * 1024;

/// Retry backoff delays for transient range errors.
const RETRY_BACKOFF_MS: [u64; 3] = [250, 600, 1200];

#[derive(Debug, Clone, Copy)]
struct ActiveSlice {
    cursor: u64,
    end: u64,
    active: bool,
}

pub(crate) struct WorkPool {
    /// The first part, for worker 0: its answer is already open.
    start: Option<(u64, u64)>,
    queue: Vec<(u64, u64)>,
    active: Vec<ActiveSlice>,
    total: u64,
    fallback_to_single: bool,
    fatal_error: Option<String>,
}

impl WorkPool {
    fn new(total: u64, num_workers: usize) -> Self {
        let mut queue = Vec::with_capacity(num_workers);
        let chunk = total / (num_workers as u64);
        let mut start = 0u64;
        for i in 0..num_workers {
            let end = if i + 1 == num_workers {
                total - 1
            } else {
                (start + chunk).saturating_sub(1)
            };
            if start <= end {
                queue.push((start, end));
            }
            start = end + 1;
        }
        queue.reverse();
        let active = vec![ActiveSlice { cursor: 0, end: 0, active: false }; num_workers];
        let start = queue.pop();
        Self {
            start,
            queue,
            active,
            total,
            fallback_to_single: false,
            fatal_error: None,
        }
    }

    /// Pop the next slice, or dynamically steal the upper half of the largest
    /// remaining active slice (if at least 256 KiB remains in it).
    fn acquire(&mut self, worker_id: usize) -> Option<(u64, u64)> {
        if self.fallback_to_single || self.fatal_error.is_some() {
            self.active[worker_id].active = false;
            return None;
        }
        let own = if worker_id == 0 { self.start.take() } else { None };
        if let Some((start, end)) = own.or_else(|| self.queue.pop()) {
            self.active[worker_id] = ActiveSlice { cursor: start, end, active: true };
            return Some((start, end));
        }

        // Dynamic work-stealing: find the active slice with the most remaining
        // bytes and take its upper half.
        let mut best_idx = None;
        let mut best_rem = 0u64;
        for (idx, slice) in self.active.iter().enumerate() {
            if idx == worker_id || !slice.active || slice.cursor > slice.end {
                continue;
            }
            let rem = slice.end - slice.cursor + 1;
            if rem >= MIN_STEAL_REMAINING_BYTES && rem > best_rem {
                best_rem = rem;
                best_idx = Some(idx);
            }
        }
        if let Some(victim_idx) = best_idx {
            let victim = &mut self.active[victim_idx];
            let half = (victim.end - victim.cursor) / 2;
            let mid = victim.cursor + half;
            if mid < victim.end {
                let stolen_start = mid + 1;
                let stolen_end = victim.end;
                victim.end = mid;
                self.active[worker_id] =
                    ActiveSlice { cursor: stolen_start, end: stolen_end, active: true };
                return Some((stolen_start, stolen_end));
            }
        }

        self.active[worker_id].active = false;
        None
    }

    /// The worker's current slice end. `None` means stop (fallback or fatal).
    fn refresh_end(&mut self, worker_id: usize) -> Option<u64> {
        if self.fallback_to_single || self.fatal_error.is_some() {
            return None;
        }
        Some(self.active[worker_id].end)
    }

    /// After reading `n` bytes at `cursor`: clamp to the (possibly stolen)
    /// slice end, advance the recorded cursor, and return `(take, end)`.
    /// `None` means stop (fallback or fatal).
    fn clamp_read(&mut self, worker_id: usize, cursor: u64, n: usize) -> Option<(usize, u64)> {
        if self.fallback_to_single || self.fatal_error.is_some() {
            return None;
        }
        let slice = &mut self.active[worker_id];
        if cursor > slice.end {
            return Some((0, slice.end));
        }
        let remaining = (slice.end - cursor + 1) as usize;
        let take = n.min(remaining);
        slice.cursor = cursor + take as u64;
        Some((take, slice.end))
    }

    fn set_fatal(&mut self, message: String) {
        self.fatal_error.get_or_insert(message);
    }
}

pub(crate) enum MultipartOutcome {
    Done,
    FallbackToSingle,
    Failed(String),
}

/// Run `num_workers` parallel range workers against `target_url`, writing into
/// the pre-allocated part file. `first` is worker 0's already-open answer (the
/// request that probed ranges and carries bytes from offset 0).
pub(crate) async fn run_multipart(
    task: &Arc<Task>,
    client: &reqwest::Client,
    cookies: &Arc<CookieJar>,
    target_url: &str,
    total: u64,
    num_workers: usize,
    first: Response,
) -> MultipartOutcome {
    // Pre-allocate the exact target size once so every worker can write to its
    // offset through an independent file handle with zero lock contention.
    if let Err(e) = disk::preallocate(&task.part_path, total) {
        return MultipartOutcome::Failed(format!("create part file: {e}"));
    }

    let pool = Arc::new(Mutex::new(WorkPool::new(total, num_workers)));
    let mut first = Some(first);
    let mut workers = tokio::task::JoinSet::new();
    for worker_id in 0..num_workers {
        // Worker 0 keeps the already-open answer for its first slice.
        let opened = if worker_id == 0 { first.take() } else { None };
        let task = Arc::clone(task);
        let client = client.clone();
        let cookies = Arc::clone(cookies);
        let url = target_url.to_string();
        let pool = Arc::clone(&pool);
        workers.spawn(async move {
            worker(worker_id, &client, &cookies, &task, &url, &pool, opened).await;
        });
    }

    while let Some(joined) = workers.join_next().await {
        if let Err(e) = joined {
            pool.lock().set_fatal(format!("download worker panicked: {e}"));
        }
    }

    let (fallback, fatal) = {
        let pool = pool.lock();
        (pool.fallback_to_single, pool.fatal_error.clone())
    };
    if fallback {
        return MultipartOutcome::FallbackToSingle;
    }
    if let Some(err) = fatal {
        return MultipartOutcome::Failed(err);
    }
    let got = task.downloaded.load(Ordering::Relaxed);
    if got != total {
        return MultipartOutcome::Failed(format!(
            "incomplete multi-part transfer: {got}/{total} bytes"
        ));
    }
    MultipartOutcome::Done
}

#[allow(clippy::too_many_arguments)]
async fn worker(
    worker_id: usize,
    client: &reqwest::Client,
    cookies: &CookieJar,
    task: &Arc<Task>,
    target_url: &str,
    pool: &Arc<Mutex<WorkPool>>,
    mut opened: Option<Response>,
) {
    let control = &task.control;
    let file = match disk::open_part(&task.part_path) {
        Ok(f) => f,
        Err(e) => {
            pool.lock().set_fatal(format!("open part file: {e}"));
            return;
        }
    };

    loop {
        if !control.wait_unpaused().await {
            return;
        }
        let Some((mut cursor, mut current_end)) = pool.lock().acquire(worker_id) else {
            return;
        };
        let mut attempt = 0usize;

        while cursor <= current_end {
            if !control.wait_unpaused().await {
                return;
            }
            // Refresh the end boundary: another worker may have stolen our tail
            // while we paused or retried.
            match pool.lock().refresh_end(worker_id) {
                Some(end) => current_end = end,
                None => return,
            }
            if cursor > current_end {
                break;
            }

            let range = format!("bytes={cursor}-{current_end}");
            let resp = match opened.take().filter(|_| cursor == 0) {
                Some(resp) => resp,
                None => match net::fetch(client, cookies, control, target_url, Some(&range)).await {
                    Ok((_, resp)) => resp,
                    Err(e) => {
                        if attempt < RETRY_BACKOFF_MS.len()
                            && control
                                .sleep_interruptible(Duration::from_millis(
                                    RETRY_BACKOFF_MS[attempt],
                                ))
                                .await
                        {
                            attempt += 1;
                            continue;
                        }
                        if !control.is_cancelled() {
                            pool.lock().set_fatal(format!("range request failed: {e:#}"));
                        }
                        return;
                    }
                },
            };

            let status = resp.status().as_u16();
            if matches!(status, 403 | 429 | 200 | 405 | 416 | 501) {
                // Rate-limited, parallel ranges rejected, or a mismatched probe:
                // fall back to a single stream cleanly.
                pool.lock().fallback_to_single = true;
                return;
            }
            if status != 206 {
                if attempt < RETRY_BACKOFF_MS.len()
                    && control
                        .sleep_interruptible(Duration::from_millis(RETRY_BACKOFF_MS[attempt]))
                        .await
                {
                    attempt += 1;
                    continue;
                }
                pool.lock().set_fatal(format!("unexpected range HTTP status {status}"));
                return;
            }
            if !net::continues_at(&resp, cursor, Some(pool.lock().total)) {
                // Not the part we asked for: a cache or a replaced file would
                // corrupt the download in silence.
                pool.lock().fallback_to_single = true;
                return;
            }

            let mut stream = resp.bytes_stream();
            let mut paused_mid_stream = false;

            loop {
                if control.is_cancelled() {
                    return;
                }
                if control.is_paused() {
                    // Close the stream while paused; on resume we issue a fresh
                    // Range request from `cursor`.
                    paused_mid_stream = true;
                    break;
                }
                // Re-check the end: a thief may have stolen the tail mid-stream.
                match pool.lock().refresh_end(worker_id) {
                    Some(end) => current_end = end,
                    None => return,
                }
                if cursor > current_end {
                    break;
                }

                let chunk = tokio::select! {
                    chunk = stream.next() => chunk,
                    // A silent server must not hold a cancel hostage.
                    _ = control.cancelled() => return,
                };
                match chunk {
                    Some(Ok(bytes)) => {
                        let (take, end) =
                            match pool.lock().clamp_read(worker_id, cursor, bytes.len()) {
                                Some(v) => v,
                                None => return,
                            };
                        current_end = end;
                        if take == 0 {
                            break;
                        }
                        if let Err(e) = disk::write_all_at(&file, cursor, &bytes[..take]) {
                            pool.lock().set_fatal(format!("disk write failed: {e}"));
                            return;
                        }
                        cursor += take as u64;
                        task.downloaded.fetch_add(take as u64, Ordering::Relaxed);
                        attempt = 0; // progress made: reset the retry counter
                        if take < bytes.len() || cursor > current_end {
                            break;
                        }
                    }
                    // Stream ended early or failed: retry the remainder below.
                    Some(Err(_)) | None => break,
                }
            }

            if paused_mid_stream {
                continue;
            }
            if cursor > current_end {
                break;
            }
            // The stream ended (or failed) before the slice end: retry from
            // `cursor` with a fresh Range request.
            if attempt < RETRY_BACKOFF_MS.len()
                && control
                    .sleep_interruptible(Duration::from_millis(RETRY_BACKOFF_MS[attempt]))
                    .await
            {
                attempt += 1;
                continue;
            }
            if !control.is_cancelled() {
                pool.lock().set_fatal("stream truncated before range end".to_string());
            }
            return;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn slices_tile_the_whole_file() {
        let mut pool = WorkPool::new(1_000_000, 4);
        let mut acquired = Vec::new();
        for worker in 0..4 {
            acquired.push(pool.acquire(worker).expect("every slice is handed out"));
        }
        // Worker 0 gets the reserved first slice; the rest come off the queue.
        assert_eq!(
            acquired,
            vec![
                (0, 249_999),
                (250_000, 499_999),
                (500_000, 749_999),
                (750_000, 999_999),
            ]
        );
        assert!(pool.acquire(0).is_none(), "nothing is left to hand out");
    }

    #[test]
    fn leftover_bytes_go_to_the_last_worker() {
        // 1_000_001 bytes over 3 workers: the remainder lands in the last slice.
        let mut pool = WorkPool::new(1_000_001, 3);
        let mut covered = Vec::new();
        for worker in 0..3 {
            covered.push(pool.acquire(worker).unwrap());
        }
        assert_eq!(covered[0].0, 0);
        assert_eq!(covered[2].1, 1_000_000, "the file's last byte is claimed");
        // Contiguous coverage, no gaps and no overlaps.
        for pair in covered.windows(2) {
            assert_eq!(pair[0].1 + 1, pair[1].0);
        }
    }

    #[test]
    fn idle_worker_steals_the_upper_half_of_the_largest_slice() {
        let mut pool = WorkPool::new(1_000_000, 2);
        assert_eq!(pool.acquire(0), Some((0, 499_999)));
        assert_eq!(pool.acquire(1), Some((500_000, 999_999)));
        // Worker 0 made progress to byte 150_000 (350 KiB left: stealable).
        assert_eq!(pool.clamp_read(0, 100_000, 50_000), Some((50_000, 499_999)));
        // The queue is empty, so an idle worker steals the tail of worker 0's
        // slice: half of (499_999 - 150_000) is 174_999, so the thief takes
        // bytes 325_000..=499_999 and the victim keeps up to 324_999.
        assert_eq!(pool.acquire(1), Some((325_000, 499_999)));
        assert_eq!(pool.refresh_end(0), Some(324_999));
    }

    #[test]
    fn small_remainders_are_never_stolen() {
        let mut pool = WorkPool::new(1_000_000, 2);
        pool.acquire(0).unwrap(); // (0, 499_999)
        pool.acquire(1).unwrap(); // (500_000, 999_999)
        // Both slices are down to 200 KiB left: below the 256 KiB stealing
        // threshold, so an idle worker finds nothing worth taking.
        pool.clamp_read(0, 200_000, 100_000); // cursor 300_000, 200 KiB left
        pool.clamp_read(1, 700_000, 100_000); // cursor 800_000, 200 KiB left
        assert!(pool.acquire(0).is_none(), "no slice has enough left to steal");
        assert!(pool.acquire(1).is_none());
    }

    #[test]
    fn clamp_read_clamps_to_the_stolen_end() {
        let mut pool = WorkPool::new(1_000_000, 2);
        pool.acquire(0).unwrap();
        pool.acquire(1).unwrap();
        pool.clamp_read(0, 100_000, 50_000); // cursor -> 150_000
        pool.acquire(1).unwrap(); // steals (325_000, 499_999)
        // Worker 0 reads a chunk that straddles its new end: only the bytes up
        // to 324_999 may be written; the thief re-fetches the rest.
        assert_eq!(pool.clamp_read(0, 300_000, 100_000), Some((25_000, 324_999)));
        // A read fully past the stolen end writes nothing.
        assert_eq!(pool.clamp_read(0, 324_999, 100_000), Some((1, 324_999)));
        assert_eq!(pool.clamp_read(0, 325_000, 100_000), Some((0, 324_999)));
    }

    #[test]
    fn fatal_and_fallback_stop_every_worker() {
        let mut pool = WorkPool::new(1_000_000, 2);
        pool.set_fatal("boom".to_string());
        assert!(pool.acquire(0).is_none());
        assert!(pool.refresh_end(0).is_none());
        assert!(pool.clamp_read(0, 0, 10).is_none());
        assert_eq!(pool.fatal_error.as_deref(), Some("boom"));

        let mut pool = WorkPool::new(1_000_000, 2);
        pool.fallback_to_single = true;
        assert!(pool.acquire(0).is_none());
        assert!(pool.refresh_end(1).is_none());
    }
}