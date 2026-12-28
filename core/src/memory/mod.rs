//! Memory-saver policy: decides which background tabs may be put to sleep.
//!
//! Pure decision logic — the Kotlin shell owns the actual WebView suspension
//! (`WebSettings.setRendererEnabled(false)`, `pauseTimers()`, view destruction).
//! Keeping the policy here means it's testable and matches Gunwale's `memory.rs`.
//!
//! Two layers live here:
//!
//! - [`should_sleep`]: the original single-tab rule the JNI calls today —
//!   kept exactly as it is, signature and behaviour included.
//! - [`policy`]: the richer whole-strip policy ported from Gunwale — sleep
//!   thresholds ([`SleepAfter`]), sleeping sooner under memory pressure
//!   ([`MemoryPressure`]), and a max-awake-tabs rule. Start with
//!   [`MemoryPolicy`] and [`tabs_to_sleep`].

mod policy;

pub use policy::{
    tabs_due_for_sleep, tabs_over_awake_limit, tabs_to_sleep, tabs_to_sleep_now,
    MemoryPolicy, MemoryPressure, OverLimitDecision, SleepAfter, TabSnapshot, CHECK_INTERVAL_MS,
    JUST_LEFT_GRACE_MS, MAX_AWAKE_LIMIT,
};

/// Should this tab be slept right now?
///
/// A tab is never slept when it is the active tab or is playing audio. Otherwise
/// it sleeps once it has been idle longer than `sleep_after_ms`. A
/// `sleep_after_ms` of `0` means "never sleep automatically".
pub fn should_sleep(
    last_used_ms: u64,
    is_playing_audio: bool,
    is_active: bool,
    sleep_after_ms: u64,
    now_ms: u64,
) -> bool {
    if is_active || is_playing_audio {
        return false;
    }
    if sleep_after_ms == 0 {
        return false;
    }
    now_ms.saturating_sub(last_used_ms) >= sleep_after_ms
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn never_sleeps_active_or_playing() {
        assert!(!should_sleep(0, false, true, 1000, 999_999));
        assert!(!should_sleep(0, true, false, 1000, 999_999));
    }

    #[test]
    fn sleeps_when_idle_past_threshold() {
        assert!(should_sleep(1_000, false, false, 5_000, 10_000));
        assert!(!should_sleep(1_000, false, false, 5_000, 3_000));
    }

    #[test]
    fn zero_threshold_means_never() {
        assert!(!should_sleep(0, false, false, 0, u64::MAX));
    }

    #[test]
    fn the_threshold_is_inclusive_at_the_boundary() {
        // Exactly `sleep_after_ms` idle is enough; one millisecond less is not.
        assert!(should_sleep(1_000, false, false, 5_000, 6_000));
        assert!(!should_sleep(1_000, false, false, 5_000, 5_999));
    }

    #[test]
    fn a_last_used_in_the_future_does_not_wrap_around() {
        // saturating_sub keeps a skewed clock from sleeping everything.
        assert!(!should_sleep(10_000, false, false, 1_000, 5_000));
    }

    #[test]
    fn the_policy_layer_agrees_with_the_single_tab_rule() {
        let policy = MemoryPolicy {
            sleep_after_ms: 5_000,
            ..Default::default()
        };
        let plain = TabSnapshot {
            id: 1,
            last_used_ms: 1_000,
            ..Default::default()
        };
        let tabs = [plain];
        // Same inputs, same answer: idle past the threshold, plain tab.
        assert!(should_sleep(1_000, false, false, 5_000, 10_000));
        assert_eq!(tabs_due_for_sleep(&tabs, &policy, MemoryPressure::Fine, 10_000), vec![1]);
        // The policy additionally spares what the single-tab rule has no
        // notion of: pinned tabs (when asked), sleeping tabs, stay-awake pages.
        let mut pinned = plain;
        pinned.is_pinned = true;
        let keep = MemoryPolicy {
            keep_pinned_awake: true,
            ..policy
        };
        assert!(tabs_due_for_sleep(&[pinned], &keep, MemoryPressure::Fine, 10_000).is_empty());
        let loose = MemoryPolicy {
            keep_pinned_awake: false,
            ..policy
        };
        assert_eq!(tabs_due_for_sleep(&[pinned], &loose, MemoryPressure::Fine, 10_000), vec![1]);
    }

    #[test]
    fn the_policy_can_reach_every_tab_at_once() {
        let tabs: Vec<TabSnapshot> = (1..=5)
            .map(|n| TabSnapshot {
                id: n,
                last_used_ms: n * 1_000,
                ..Default::default()
            })
            .collect();
        let policy = MemoryPolicy {
            sleep_after_ms: 10_000,
            ..Default::default()
        };
        // At now = 20_000 every tab has idled ≥ 10 s (the youngest, tab 5,
        // by 15 s), so all sleep.
        assert_eq!(
            tabs_to_sleep(&tabs, &policy, MemoryPressure::Fine, 20_000),
            vec![1, 2, 3, 4, 5]
        );
        // At now = 12_000 only tabs 1 and 2 have idled ≥ 10 s.
        assert_eq!(tabs_to_sleep(&tabs, &policy, MemoryPressure::Fine, 12_000), vec![1, 2]);
    }
}