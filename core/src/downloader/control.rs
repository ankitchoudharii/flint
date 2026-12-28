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

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    /// A parked worker must wake on resume, whatever the interleaving.
    #[tokio::test]
    async fn wait_unpaused_wakes_on_resume() {
        let control = Arc::new(DownloadControl::new());
        control.pause();
        let waiter = {
            let control = Arc::clone(&control);
            tokio::spawn(async move { control.wait_unpaused().await })
        };
        tokio::task::yield_now().await;
        control.resume();
        let outcome = tokio::time::timeout(Duration::from_secs(5), waiter)
            .await
            .expect("resume must wake the parked worker")
            .expect("task must not panic");
        assert!(outcome, "resume means keep going");
    }

    /// A parked worker must wake on cancel and report it.
    #[tokio::test]
    async fn wait_unpaused_wakes_on_cancel() {
        let control = Arc::new(DownloadControl::new());
        control.pause();
        let waiter = {
            let control = Arc::clone(&control);
            tokio::spawn(async move { control.wait_unpaused().await })
        };
        tokio::task::yield_now().await;
        control.cancel();
        let outcome = tokio::time::timeout(Duration::from_secs(5), waiter)
            .await
            .expect("cancel must wake the parked worker")
            .expect("task must not panic");
        assert!(!outcome, "cancel means stop");
    }

    /// The select-interrupt used on stalled socket reads resolves on cancel.
    #[tokio::test]
    async fn cancelled_future_resolves_on_cancel() {
        let control = Arc::new(DownloadControl::new());
        let waiter = {
            let control = Arc::clone(&control);
            tokio::spawn(async move { control.cancelled().await })
        };
        tokio::task::yield_now().await;
        control.cancel();
        tokio::time::timeout(Duration::from_secs(5), waiter)
            .await
            .expect("cancel must resolve the interrupted-read future")
            .expect("the wait task must not panic");
    }

    /// Backoff sleeps end early on cancel instead of burning the full delay.
    #[tokio::test]
    async fn sleep_interruptible_ends_early_on_cancel() {
        let control = Arc::new(DownloadControl::new());
        let sleeper = {
            let control = Arc::clone(&control);
            tokio::spawn(async move { control.sleep_interruptible(Duration::from_secs(60)).await })
        };
        tokio::task::yield_now().await;
        control.cancel();
        let outcome = tokio::time::timeout(Duration::from_secs(5), sleeper)
            .await
            .expect("cancel must cut the backoff short")
            .expect("task must not panic");
        assert!(!outcome);
    }

    /// Without a pause the wait is a no-op, and the pause counter tracks.
    #[tokio::test]
    async fn unpaused_control_never_waits() {
        let control = DownloadControl::new();
        assert!(control.wait_unpaused().await);
        control.pause();
        control.pause();
        assert_eq!(control.pauses(), 2);
        assert!(control.is_paused());
        control.resume();
        assert!(!control.is_paused());
        assert!(control.wait_unpaused().await);
    }
}