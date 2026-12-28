//! Pause / resume / cancel control for a single download.
//!
//! Port of Gunwale's `DownloadControl`: while paused, workers park on a tokio
//! [`Notify`] gate and burn 0% CPU until [`resume`](DownloadControl::resume)
//! or [`cancel`](DownloadControl::cancel) wakes them.

use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::time::Duration;

use tokio::sync::Notify;

pub(crate) struct DownloadControl {
    pause: AtomicBool,
    cancel: AtomicBool,
    /// How many times [`pause`](Self::pause) was called: the single-stream
    /// path uses the delta to notice a server that hung up while the download
    /// was held paused with the connection open.
    pauses: AtomicUsize,
    gate: Notify,
}

impl DownloadControl {
    pub(crate) fn new() -> Self {
        Self {
            pause: AtomicBool::new(false),
            cancel: AtomicBool::new(false),
            pauses: AtomicUsize::new(0),
            gate: Notify::new(),
        }
    }

    pub(crate) fn pause(&self) {
        self.pauses.fetch_add(1, Ordering::SeqCst);
        self.pause.store(true, Ordering::SeqCst);
    }

    pub(crate) fn resume(&self) {
        self.pause.store(false, Ordering::SeqCst);
        self.gate.notify_waiters();
    }

    /// Stop for good. Wakes every parked worker immediately.
    pub(crate) fn cancel(&self) {
        self.cancel.store(true, Ordering::SeqCst);
        self.pause.store(false, Ordering::SeqCst);
        self.gate.notify_waiters();
    }

    pub(crate) fn is_paused(&self) -> bool {
        self.pause.load(Ordering::SeqCst)
    }

    pub(crate) fn is_cancelled(&self) -> bool {
        self.cancel.load(Ordering::SeqCst)
    }

    pub(crate) fn pauses(&self) -> usize {
        self.pauses.load(Ordering::SeqCst)
    }

    /// Park with 0% CPU while paused. Returns `false` if cancelled.
    ///
    /// The waiter is registered (and the flags re-checked) before parking, so a
    /// `resume`/`cancel` landing mid-check can never be lost.
    pub(crate) async fn wait_unpaused(&self) -> bool {
        loop {
            if self.is_cancelled() {
                return false;
            }
            if !self.is_paused() {
                return true;
            }
            let notified = self.gate.notified();
            tokio::pin!(notified);
            notified.as_mut().enable();
            // Re-check after registering: the gate may have fired in between.
            if self.is_cancelled() {
                return false;
            }
            if !self.is_paused() {
                return true;
            }
            notified.await;
        }
    }

    /// Resolves the moment cancellation is requested. Used in `tokio::select!`
    /// to interrupt a stalled network read without waiting for the server.
    pub(crate) async fn cancelled(&self) {
        loop {
            if self.is_cancelled() {
                return;
            }
            let notified = self.gate.notified();
            tokio::pin!(notified);
            notified.as_mut().enable();
            if self.is_cancelled() {
                return;
            }
            notified.await;
        }
    }

    /// Sleep for `dur` unless cancelled early. Returns `false` if cancelled.
    pub(crate) async fn sleep_interruptible(&self, dur: Duration) -> bool {
        let deadline = tokio::time::Instant::now() + dur;
        loop {
            if self.is_cancelled() {
                return false;
            }
            let notified = self.gate.notified();
            tokio::pin!(notified);
            notified.as_mut().enable();
            if self.is_cancelled() {
                return false;
            }
            tokio::select! {
                _ = tokio::time::sleep_until(deadline) => {}
                _ = notified => {}
            }
        }
    }
}