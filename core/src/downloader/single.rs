//! Single-stream download: the transparent fallback when a server does not
//! send parallel ranges, and the path for small files.
//!
//! Port of Gunwale's `run_single_stream`:
//! * resumes mid-file with a `Range` header after a pause when the server
//!   supports ranges,
//! * retries transient network errors and HTTP 5xx with backoff,
//! * restarts from byte 0 when a server hung up a connection that was held
//!   open across a pause (the "impatient server" case),
//! * verifies `Content-Range` on every resumed `206` so a wrong cache answer
//!   can never corrupt the file.

use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;

use anyhow::{bail, Context, Result};
use futures::StreamExt;

use super::disk;
use super::net::{self, CookieJar, Opened};
use super::Task;

/// Retry backoff delays for transient network / HTTP 5xx errors.
const RETRY_BACKOFF_MS: [u64; 2] = [300, 800];

pub(crate) async fn run_single_stream(
    task: &Arc<Task>,
    client: &reqwest::Client,
    cookies: &Arc<CookieJar>,
    mut opened: Opened,
) -> Result<()> {
    let control = &task.control;
    let file = disk::create_part(&task.part_path).context("create part file")?;

    let mut received = 0u64;
    let mut total = opened.total;
    let mut supports_range = opened.supports_range;
    let mut current_url = std::mem::take(&mut opened.final_url);
    let mut first = opened.answer.take();
    let mut attempt = 0usize;
    // Pause count when this pass started: the delta tells us whether the
    // server hung up a connection held across a pause.
    let mut pauses_seen = control.pauses();

    loop {
        if !control.wait_unpaused().await {
            bail!("cancelled");
        }

        // Resume mid-file with a Range header when the server supports ranges.
        let resuming = received > 0 && supports_range;
        let range_hdr = resuming.then(|| format!("bytes={received}-"));

        let resp = match first.take() {
            Some(resp) => resp,
            None => match net::fetch(client, cookies, control, &current_url, range_hdr.as_deref()).await {
                Ok((url, resp)) => {
                    current_url = url;
                    resp
                }
                Err(e) => {
                    if (received == 0 || supports_range)
                        && attempt < RETRY_BACKOFF_MS.len()
                        && control
                            .sleep_interruptible(Duration::from_millis(RETRY_BACKOFF_MS[attempt]))
                            .await
                    {
                        attempt += 1;
                        continue;
                    }
                    return Err(e).context(if received == 0 {
                        "no answer"
                    } else {
                        "stream broken"
                    });
                }
            },
        };

        let status = resp.status().as_u16();
        if (500..=599).contains(&status) {
            if (received == 0 || supports_range)
                && attempt < RETRY_BACKOFF_MS.len()
                && control
                    .sleep_interruptible(Duration::from_millis(RETRY_BACKOFF_MS[attempt]))
                    .await
            {
                attempt += 1;
                continue;
            }
            bail!("HTTP status {status}");
        }
        if resuming && status == 200 {
            // Server ignored Range on resume: restart cleanly from byte 0.
            supports_range = false;
            received = 0;
            task.downloaded.store(0, Ordering::Relaxed);
            file.set_len(0).context("truncate part file")?;
            if let Some(cl) = net::parse_content_length(&resp) {
                total = Some(cl);
                task.total.store(cl, Ordering::Relaxed);
            }
            continue;
        } else if resuming && status == 206 {
            if !net::continues_at(&resp, received, total) {
                // Not the part we are missing: start over, without ranges.
                supports_range = false;
                received = 0;
                task.downloaded.store(0, Ordering::Relaxed);
                file.set_len(0).context("truncate part file")?;
                continue;
            }
            if let Some(t) = net::content_range_total(&resp) {
                total = Some(t);
                task.total.store(t, Ordering::Relaxed);
            }
        } else if (200..=299).contains(&status) {
            if status != 206 {
                if let Some(cl) = net::parse_content_length(&resp) {
                    total = Some(cl);
                    task.total.store(cl, Ordering::Relaxed);
                }
            }
            if net::accepts_ranges(&resp) {
                supports_range = true;
            }
        } else {
            bail!("HTTP status {status}");
        }

        // Whether the body has a well-defined end, captured before the
        // response is consumed by the stream.
        let chunked = net::is_chunked(&resp);
        let mut stream = resp.bytes_stream();
        let mut paused_reconnect = false;
        let mut stream_err: Option<anyhow::Error> = None;

        loop {
            if control.is_cancelled() {
                bail!("cancelled");
            }
            if control.is_paused() {
                if supports_range {
                    // Close the socket while paused; resume seamlessly with a
                    // Range header.
                    paused_reconnect = true;
                    break;
                }
                // No ranges: hold the connection open and wait at 0% CPU. The
                // server may hang up meanwhile; the pass below notices.
                if !control.wait_unpaused().await {
                    bail!("cancelled");
                }
            }
            let chunk = tokio::select! {
                chunk = stream.next() => chunk,
                _ = control.cancelled() => bail!("cancelled"),
            };
            match chunk {
                Some(Ok(bytes)) => {
                    disk::write_all_at(&file, received, &bytes)
                        .context("disk write failed")?;
                    received += bytes.len() as u64;
                    task.downloaded.store(received, Ordering::Relaxed);
                    attempt = 0;
                }
                Some(Err(e)) => {
                    stream_err = Some(anyhow::Error::new(e));
                    break;
                }
                None => break,
            }
        }

        if paused_reconnect {
            // The restart-from-zero heuristic below exists for connections
            // held open across a pause (servers without ranges). A range
            // resume issues a fresh, verified request instead, so its errors
            // belong to the retry logic — absorb the pause count here.
            pauses_seen = control.pauses();
            continue;
        }
        // Without a length, the end of the connection looks like the end of
        // the file.
        let has_end = total.is_some() || chunked;
        // A pause may have come while this waited for the server: if the server
        // hung up meanwhile, start over rather than trust a short stream.
        let pauses_now = control.pauses();
        if pauses_now != pauses_seen
            && (stream_err.is_some() || !has_end || total.is_some_and(|t| received < t))
        {
            log::debug!("single stream: the server did not wait, from the start again");
            received = 0;
            task.downloaded.store(0, Ordering::Relaxed);
            file.set_len(0).context("truncate part file")?;
            pauses_seen = pauses_now;
            continue;
        }
        pauses_seen = pauses_now;

        if let Some(err) = stream_err {
            if (received == 0 || supports_range)
                && attempt < RETRY_BACKOFF_MS.len()
                && control
                    .sleep_interruptible(Duration::from_millis(RETRY_BACKOFF_MS[attempt]))
                    .await
            {
                attempt += 1;
                continue;
            }
            return Err(err).context("stream error");
        }
        if let Some(expected) = total {
            if received < expected {
                if (received == 0 || supports_range)
                    && attempt < RETRY_BACKOFF_MS.len()
                    && control
                        .sleep_interruptible(Duration::from_millis(RETRY_BACKOFF_MS[attempt]))
                        .await
                {
                    attempt += 1;
                    continue;
                }
                bail!("short read: {received}/{expected}");
            }
        }

        // Mirror the final total for progress reporting, then flush.
        let final_total = total.unwrap_or(received);
        task.total.store(final_total, Ordering::Relaxed);
        file.sync_data().context("could not flush to disk")?;
        return Ok(());
    }
}