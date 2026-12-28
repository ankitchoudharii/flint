//! The richer memory-saver policy, ported from Gunwale's `memory.rs`.
//!
//! [`super::should_sleep`] is the single-tab rule the JNI calls today. This
//! module is the whole-strip decision: a [`MemoryPolicy`] (idle threshold,
//! pinned-tab rule, sooner-sleeping under memory pressure, max awake tabs)
//! applied to a list of [`TabSnapshot`]s yields exactly which tab ids the
//! Kotlin shell should suspend.
//!
//! Pure decision logic — no WebView, no Android, no clock reads of its own
//! (callers pass `now_ms`) — and fully unit-tested. The shell owns the
//! suspension itself (`setRendererEnabled(false)`, `pauseTimers()`, view
//! destruction) and wakes tabs by recreating their view from the saved
//! [`crate::session::TabState`].

use serde::{Deserialize, Serialize};

/// How often the shell should ask for sleep decisions. Gunwale checks every
/// 30 s from its event loop; the Android shell can poll at the same cadence.
pub const CHECK_INTERVAL_MS: u64 = 30_000;

/// Largest `max_awake_tabs` that makes sense; bigger values are clamped.
pub const MAX_AWAKE_LIMIT: u32 = 100;

/// A tab left within this window is spared by the awake-limit rule; the
/// decision then says when to look again instead.
pub const JUST_LEFT_GRACE_MS: u64 = 10_000;

/// Idle limits applied while the device is short of memory (Gunwale's
/// `Pressure::limit`): tabs may sleep after this long unused.
const LOW_PRESSURE_LIMIT_MS: u64 = 2 * 60 * 1000;
const VERY_LOW_PRESSURE_LIMIT_MS: u64 = 20_000;

/// How much memory the device still has for apps.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum MemoryPressure {
    #[default]
    Fine,
    Low,
    VeryLow,
}

impl MemoryPressure {
    /// `available_bytes`: what apps can still get; `total_bytes`: what the
    /// device has. A tenth of a large device is plenty, so the limits stop
    /// growing past 16 GiB (the same heuristic Gunwale uses). `(0, 0)` — the
    /// system did not say — counts as [`Self::Fine`].
    pub fn of(available_bytes: u64, total_bytes: u64) -> Self {
        let share = total_bytes.min(16 << 30);
        match available_bytes {
            _ if total_bytes == 0 => Self::Fine,
            a if a < share / 20 => Self::VeryLow,
            a if a < share / 10 => Self::Low,
            _ => Self::Fine,
        }
    }

    /// How long a tab may stay unused before this pressure sleeps it.
    pub fn sleep_limit_ms(self) -> Option<u64> {
        match self {
            Self::Fine => None,
            Self::Low => Some(LOW_PRESSURE_LIMIT_MS),
            Self::VeryLow => Some(VERY_LOW_PRESSURE_LIMIT_MS),
        }
    }
}

/// The "sleep inactive tabs after" choices, with the same settings names as
/// Gunwale.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum SleepAfter {
    #[serde(rename = "5m")]
    Minutes5,
    #[serde(rename = "10m")]
    Minutes10,
    #[default]
    #[serde(rename = "15m")]
    Minutes15,
    #[serde(rename = "30m")]
    Minutes30,
    #[serde(rename = "1h")]
    Hour1,
    #[serde(rename = "never")]
    Never,
}

impl SleepAfter {
    /// The idle threshold in milliseconds; `None` = never sleep on idle.
    pub fn duration_ms(self) -> Option<u64> {
        let minutes = match self {
            SleepAfter::Minutes5 => 5,
            SleepAfter::Minutes10 => 10,
            SleepAfter::Minutes15 => 15,
            SleepAfter::Minutes30 => 30,
            SleepAfter::Hour1 => 60,
            SleepAfter::Never => return None,
        };
        Some(minutes * 60 * 1000)
    }
}

/// The Memory Saver in force.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct MemoryPolicy {
    /// A background tab sleeps after this long unused; `0` = never on idle
    /// alone (memory pressure and the awake limit still apply).
    pub sleep_after_ms: u64,
    /// Pinned tabs never sleep on their own — the person put them there.
    pub keep_pinned_awake: bool,
    /// Sleep after a much shorter idle time while the device is short of
    /// memory (see [`MemoryPressure`]).
    pub sleep_sooner_under_pressure: bool,
    /// Most awake tabs at once, the one on screen included; `0` = no limit.
    pub max_awake_tabs: u32,
}

impl Default for MemoryPolicy {
    fn default() -> Self {
        Self {
            sleep_after_ms: SleepAfter::Minutes15.duration_ms().unwrap_or(0),
            keep_pinned_awake: true,
            // On a phone, memory pressure is routine; sleeping early is the
            // point of the feature. The shell can turn it off.
            sleep_sooner_under_pressure: true,
            max_awake_tabs: 0,
        }
    }
}

impl MemoryPolicy {
    /// A policy built around one of the Settings choices.
    pub fn with_sleep_after(after: SleepAfter) -> Self {
        Self {
            sleep_after_ms: after.duration_ms().unwrap_or(0),
            ..Self::default()
        }
    }

    /// Whether the shell has to look at the clock from time to time.
    pub fn needs_timer(&self) -> bool {
        self.sleep_after_ms != 0 || self.sleep_sooner_under_pressure
    }

    /// The idle limit in force right now: the shorter of the configured
    /// threshold and the pressure limit, when the policy opts into pressure.
    pub fn effective_idle_limit_ms(&self, pressure: MemoryPressure) -> Option<u64> {
        let configured = (self.sleep_after_ms != 0).then_some(self.sleep_after_ms);
        let sooner = self
            .sleep_sooner_under_pressure
            .then(|| pressure.sleep_limit_ms())
            .flatten();
        configured.into_iter().chain(sooner).min()
    }

    /// A tab may sleep only if it is in the background, is not a pinned tab
    /// the person wants kept awake, and is not playing sound (music or video
    /// would stop).
    fn may_sleep(&self, tab: &TabSnapshot) -> bool {
        !tab.is_active
            && !tab.is_sleeping
            && !tab.is_playing_audio
            && !(tab.is_pinned && self.keep_pinned_awake)
    }

    /// As [`Self::may_sleep`], for tabs that nobody asked to sleep: a page
    /// that said "not yet" is left alone until then.
    fn may_sleep_by_itself(&self, tab: &TabSnapshot, now_ms: u64) -> bool {
        self.may_sleep(tab)
            && tab.stays_awake_until_ms.is_none_or(|until| now_ms >= until)
    }
}

/// The slice of a tab's state the policy looks at. The shell builds these
/// from its live tabs — or from persisted [`crate::session::TabState`]s plus
/// the runtime audio flag, via [`TabSnapshot::of`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct TabSnapshot {
    pub id: u64,
    /// On screen right now; never slept.
    pub is_active: bool,
    pub is_pinned: bool,
    /// The page is making sound; sleeping it would stop the music or video.
    pub is_playing_audio: bool,
    /// Already asleep — nothing to decide, and it does not count as awake.
    pub is_sleeping: bool,
    /// A load is in flight; the awake-limit rule spares it until it ends.
    pub is_loading: bool,
    /// Wall-clock milliseconds of the last use.
    pub last_used_ms: u64,
    /// The page asked (through the shell) not to be slept until this time.
    pub stays_awake_until_ms: Option<u64>,
}

impl TabSnapshot {
    /// Build the snapshot from a persisted tab plus the runtime audio flag
    /// the session file does not carry. Load state and stay-awake requests
    /// are runtime-only, so they start empty.
    pub fn of(tab: &crate::session::TabState, is_playing_audio: bool) -> Self {
        Self {
            id: tab.id,
            is_active: tab.is_active,
            is_pinned: tab.is_pinned,
            is_playing_audio,
            is_sleeping: tab.is_sleeping,
            is_loading: false,
            last_used_ms: tab.last_used_ms,
            stays_awake_until_ms: None,
        }
    }
}

/// Background tabs whose inactivity exceeded the limit: the shorter of the
/// configured threshold and — when the policy opts in — the memory-pressure
/// limit.
pub fn tabs_due_for_sleep(
    tabs: &[TabSnapshot],
    policy: &MemoryPolicy,
    pressure: MemoryPressure,
    now_ms: u64,
) -> Vec<u64> {
    let Some(limit) = policy.effective_idle_limit_ms(pressure) else {
        return Vec::new();
    };
    tabs.iter()
        .filter(|t| policy.may_sleep_by_itself(t, now_ms))
        .filter(|t| now_ms.saturating_sub(t.last_used_ms) >= limit)
        .map(|t| t.id)
        .collect()
}

/// "Sleep Inactive Tabs Now": every background tab, regardless of time.
/// Works even when the automatic threshold is off, since the person asked
/// for it. Sound and pinned tabs are still spared (unless the policy says
/// otherwise), and a page's stay-awake request does not block this.
pub fn tabs_to_sleep_now(tabs: &[TabSnapshot], policy: &MemoryPolicy) -> Vec<u64> {
    tabs.iter()
        .filter(|t| policy.may_sleep(t))
        .map(|t| t.id)
        .collect()
}

/// The awake-limit decision: which tabs go over the max-awake-tabs budget,
/// and when to look again if a just-left tab had to wait.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct OverLimitDecision {
    /// Tab ids to sleep, least recently used first.
    pub to_sleep: Vec<u64>,
    /// When the shell should ask again if a recently used tab was spared.
    pub recheck_at_ms: Option<u64>,
}

/// The tabs over the max-awake-tabs limit: the least recently used go first.
/// A tab left within [`JUST_LEFT_GRACE_MS`] is spared, and the decision says
/// when to look again instead. `on_screen` marks tabs the shell shows (split
/// view); they are never chosen, nor are loading, pinned, or playing tabs.
/// The limit is clamped to [`MAX_AWAKE_LIMIT`]; `0` means no limit.
///
/// Tabs without a page of their own (a lazy New Tab, say) should not be in
/// the list at all — there is no memory to free.
pub fn tabs_over_awake_limit(
    tabs: &[TabSnapshot],
    policy: &MemoryPolicy,
    now_ms: u64,
    on_screen: impl Fn(u64) -> bool,
) -> OverLimitDecision {
    let limit = policy.max_awake_tabs.min(MAX_AWAKE_LIMIT) as usize;
    if limit == 0 {
        return OverLimitDecision::default();
    }
    let awake: Vec<&TabSnapshot> = tabs.iter().filter(|t| !t.is_sleeping).collect();
    let over = awake.len().saturating_sub(limit);
    if over == 0 {
        return OverLimitDecision::default();
    }
    // A page that loads has no place to come back to yet; its end brings us
    // back here. Same for on-screen tabs and the ones the policy protects.
    let mut ready: Vec<&TabSnapshot> = awake
        .into_iter()
        .filter(|t| !t.is_loading && !on_screen(t.id) && policy.may_sleep_by_itself(t, now_ms))
        .collect();
    ready.sort_by_key(|t| t.last_used_ms);
    ready.truncate(over);
    let (ready_now, just_left): (Vec<&TabSnapshot>, Vec<&TabSnapshot>) = ready
        .into_iter()
        .partition(|t| now_ms.saturating_sub(t.last_used_ms) >= JUST_LEFT_GRACE_MS);
    let recheck_at_ms = just_left
        .iter()
        .map(|t| t.last_used_ms.saturating_add(JUST_LEFT_GRACE_MS))
        .min();
    OverLimitDecision {
        to_sleep: ready_now.into_iter().map(|t| t.id).collect(),
        recheck_at_ms,
    }
}

/// The full decision for one pass: which tab ids the shell should sleep now.
/// Combines the idle rule ([`tabs_due_for_sleep`]) and the awake-limit rule
/// ([`tabs_over_awake_limit`], with the active tab treated as on screen),
/// without duplicates. A person asking to sleep tabs right now goes through
/// [`tabs_to_sleep_now`] instead.
pub fn tabs_to_sleep(
    tabs: &[TabSnapshot],
    policy: &MemoryPolicy,
    pressure: MemoryPressure,
    now_ms: u64,
) -> Vec<u64> {
    let mut ids = tabs_due_for_sleep(tabs, policy, pressure, now_ms);
    let on_screen = |id: u64| tabs.iter().any(|t| t.id == id && t.is_active);
    for id in tabs_over_awake_limit(tabs, policy, now_ms, on_screen).to_sleep {
        if !ids.contains(&id) {
            ids.push(id);
        }
    }
    ids
}

#[cfg(test)]
mod tests {
    use super::*;

    const GB: u64 = 1 << 30;

    fn snap(id: u64, last_used_ms: u64) -> TabSnapshot {
        TabSnapshot {
            id,
            last_used_ms,
            ..Default::default()
        }
    }

    fn active(mut t: TabSnapshot) -> TabSnapshot {
        t.is_active = true;
        t
    }

    #[test]
    fn pressure_classification_matches_the_device_limits() {
        for (available, total, expected) in [
            (8 * GB, 16 * GB, MemoryPressure::Fine),
            (3 * GB / 2, 16 * GB, MemoryPressure::Low),
            (GB / 2, 16 * GB, MemoryPressure::VeryLow),
            // Large devices have the same limits as one of 16 GiB.
            (2 * GB, 128 * GB, MemoryPressure::Fine),
            // Small ones lower ones.
            (GB / 2, 4 * GB, MemoryPressure::Fine),
            (GB / 3, 4 * GB, MemoryPressure::Low),
            (0, 4 * GB, MemoryPressure::VeryLow),
            // The system didn't say.
            (0, 0, MemoryPressure::Fine),
        ] {
            assert_eq!(MemoryPressure::of(available, total), expected, "{available} of {total}");
        }
        assert_eq!(MemoryPressure::default(), MemoryPressure::Fine);
    }

    #[test]
    fn pressure_sleep_limits() {
        assert_eq!(MemoryPressure::Fine.sleep_limit_ms(), None);
        assert_eq!(MemoryPressure::Low.sleep_limit_ms(), Some(120_000));
        assert_eq!(MemoryPressure::VeryLow.sleep_limit_ms(), Some(20_000));
    }

    #[test]
    fn sleep_after_durations_and_setting_names() {
        assert_eq!(SleepAfter::Minutes5.duration_ms(), Some(5 * 60 * 1000));
        assert_eq!(SleepAfter::Hour1.duration_ms(), Some(60 * 60 * 1000));
        assert_eq!(SleepAfter::Never.duration_ms(), None);
        assert_eq!(SleepAfter::default(), SleepAfter::Minutes15);
        assert_eq!(serde_json::to_string(&SleepAfter::Minutes30).unwrap(), "\"30m\"");
        assert_eq!(serde_json::from_str::<SleepAfter>("\"never\"").unwrap(), SleepAfter::Never);
        assert_eq!(MemoryPolicy::with_sleep_after(SleepAfter::Never).sleep_after_ms, 0);
    }

    #[test]
    fn policy_defaults_round_trip_and_tolerate_partial_json() {
        let json = serde_json::to_string(&MemoryPolicy::default()).unwrap();
        let back: MemoryPolicy = serde_json::from_str(&json).unwrap();
        assert_eq!(back, MemoryPolicy::default());
        // A partial object keeps the defaults for what it leaves out.
        let partial: MemoryPolicy = serde_json::from_str(r#"{"sleepAfterMs":60000}"#).unwrap();
        assert_eq!(partial.sleep_after_ms, 60_000);
        assert!(partial.keep_pinned_awake);
        assert!(partial.sleep_sooner_under_pressure);
        assert_eq!(partial.max_awake_tabs, 0);
    }

    #[test]
    fn idle_tabs_sleep_past_the_limit_and_not_before() {
        let policy = MemoryPolicy {
            sleep_after_ms: 300_000,
            ..Default::default()
        };
        let tabs = vec![snap(1, 1_000), snap(2, 400_000)];
        // Tab 1 (last used at 1 s) idles exactly 300 s at now = 301_000;
        // tab 2 was used after "now", so it never sleeps here.
        assert!(tabs_due_for_sleep(&tabs, &policy, MemoryPressure::Fine, 300_999).is_empty());
        assert_eq!(tabs_due_for_sleep(&tabs, &policy, MemoryPressure::Fine, 301_000), vec![1]);
        // A zero threshold never sleeps on idle alone.
        let never = MemoryPolicy {
            sleep_after_ms: 0,
            sleep_sooner_under_pressure: false,
            ..Default::default()
        };
        assert!(tabs_due_for_sleep(&tabs, &never, MemoryPressure::VeryLow, u64::MAX).is_empty());
    }

    #[test]
    fn active_audio_pinned_and_sleeping_tabs_never_sleep_on_idle() {
        let policy = MemoryPolicy {
            sleep_after_ms: 1_000,
            ..Default::default()
        };
        let now = 1_000_000;
        let mut audio = snap(2, 0);
        audio.is_playing_audio = true;
        let mut pinned = snap(3, 0);
        pinned.is_pinned = true;
        let mut sleeping = snap(4, 0);
        sleeping.is_sleeping = true;
        // Loading does not block the *idle* rule (as in Gunwale), only the
        // awake-limit one.
        let loading = snap(5, 0);
        let plain = snap(6, 0);
        let tabs = vec![active(snap(1, 0)), audio, pinned, sleeping, loading, plain];
        assert_eq!(tabs_due_for_sleep(&tabs, &policy, MemoryPressure::Fine, now), vec![5, 6]);
        // With keep_pinned_awake off, pinned tabs join in.
        let loose = MemoryPolicy {
            keep_pinned_awake: false,
            ..policy
        };
        assert_eq!(tabs_due_for_sleep(&tabs, &loose, MemoryPressure::Fine, now), vec![3, 5, 6]);
    }

    #[test]
    fn a_page_that_asked_to_stay_awake_is_left_alone_until_then() {
        let policy = MemoryPolicy {
            sleep_after_ms: 1_000,
            ..Default::default()
        };
        let mut tab = snap(1, 0);
        tab.stays_awake_until_ms = Some(50_000);
        assert!(tabs_due_for_sleep(&[tab], &policy, MemoryPressure::Fine, 49_999).is_empty());
        assert_eq!(tabs_due_for_sleep(&[tab], &policy, MemoryPressure::Fine, 50_000), vec![1]);
    }

    #[test]
    fn memory_pressure_sleeps_tabs_sooner_when_asked() {
        let tabs = vec![snap(1, 1_000), snap(2, 1_000)];
        let base = MemoryPolicy {
            sleep_after_ms: 900_000,
            sleep_sooner_under_pressure: true,
            ..Default::default()
        };
        // 99 s idle: fine for the 900 s threshold, below the 120 s low limit.
        assert!(tabs_due_for_sleep(&tabs, &base, MemoryPressure::Fine, 100_000).is_empty());
        assert!(tabs_due_for_sleep(&tabs, &base, MemoryPressure::Low, 100_000).is_empty());
        // ... but past the 20 s very-low limit.
        assert_eq!(tabs_due_for_sleep(&tabs, &base, MemoryPressure::VeryLow, 100_000), vec![1, 2]);
        // At 129 s idle the low limit kicks in.
        assert_eq!(tabs_due_for_sleep(&tabs, &base, MemoryPressure::Low, 130_000), vec![1, 2]);
        // Only when the policy opts in: at 99 s idle the very-low limit would
        // fire, but with the opt-out only the 900 s threshold counts.
        let plain = MemoryPolicy {
            sleep_after_ms: 900_000,
            sleep_sooner_under_pressure: false,
            ..Default::default()
        };
        assert!(tabs_due_for_sleep(&tabs, &plain, MemoryPressure::VeryLow, 100_000).is_empty());
        // "Never" still sleeps under pressure when opted in, and still needs
        // a timer; with both off, nothing ever polls.
        let never = MemoryPolicy {
            sleep_after_ms: 0,
            sleep_sooner_under_pressure: true,
            ..Default::default()
        };
        assert!(tabs_due_for_sleep(&tabs, &never, MemoryPressure::Fine, 999_999).is_empty());
        assert_eq!(tabs_due_for_sleep(&tabs, &never, MemoryPressure::VeryLow, 100_000), vec![1, 2]);
        assert!(never.needs_timer());
        assert!(plain.needs_timer(), "a threshold still needs the clock");
        let off = MemoryPolicy {
            sleep_after_ms: 0,
            sleep_sooner_under_pressure: false,
            ..Default::default()
        };
        assert!(!off.needs_timer());
    }

    #[test]
    fn the_awake_limit_sleeps_the_least_recently_used() {
        let tabs = vec![
            snap(1, 1_000),
            snap(2, 2_000),
            snap(3, 3_000),
            active(snap(4, 96_000)),
        ];
        let policy = MemoryPolicy {
            max_awake_tabs: 2,
            ..Default::default()
        };
        let now = 100_000;
        // Four awake, two allowed: the two oldest go, never the active one.
        let out = tabs_over_awake_limit(&tabs, &policy, now, |_| false);
        assert_eq!(out.to_sleep, vec![1, 2]);
        assert_eq!(out.recheck_at_ms, None);
        // No limit, or a limit at/above the awake count: nothing.
        let none = MemoryPolicy {
            max_awake_tabs: 0,
            ..Default::default()
        };
        assert!(tabs_over_awake_limit(&tabs, &none, now, |_| false).to_sleep.is_empty());
        let enough = MemoryPolicy {
            max_awake_tabs: 4,
            ..Default::default()
        };
        assert!(tabs_over_awake_limit(&tabs, &enough, now, |_| false).to_sleep.is_empty());
        // Sleeping tabs do not count as awake: three awake, limit three.
        let mut sleeping = snap(3, 3_000);
        sleeping.is_sleeping = true;
        let with_sleeping = vec![snap(1, 1_000), snap(2, 2_000), sleeping, active(snap(4, 96_000))];
        let limit3 = MemoryPolicy {
            max_awake_tabs: 3,
            ..Default::default()
        };
        assert!(tabs_over_awake_limit(&with_sleeping, &limit3, now, |_| false).to_sleep.is_empty());
    }

    #[test]
    fn a_just_left_tab_gets_its_grace_period() {
        // id1 was left 5 s ago (now 100_000, last 95_000) and is the oldest
        // candidate for the one slot over the limit.
        let tabs = vec![
            snap(1, 95_000),
            snap(2, 96_000),
            active(snap(3, 97_000)),
        ];
        let policy = MemoryPolicy {
            max_awake_tabs: 2,
            ..Default::default()
        };
        let out = tabs_over_awake_limit(&tabs, &policy, 100_000, |_| false);
        assert!(out.to_sleep.is_empty(), "five seconds is too fresh");
        assert_eq!(out.recheck_at_ms, Some(105_000), "95 s + the 10 s grace");
        // Once the grace passes, it sleeps — and no recheck is pending.
        let out = tabs_over_awake_limit(&tabs, &policy, 106_000, |_| false);
        assert_eq!(out.to_sleep, vec![1]);
        assert_eq!(out.recheck_at_ms, None);
    }

    #[test]
    fn the_awake_limit_spares_pinned_audio_loading_and_on_screen_tabs() {
        let mut pinned = snap(1, 1_000);
        pinned.is_pinned = true;
        let mut audio = snap(2, 2_000);
        audio.is_playing_audio = true;
        let mut loading = snap(3, 3_000);
        loading.is_loading = true;
        let onscreen = active(snap(4, 4_000));
        let mut waiting = snap(5, 5_000);
        waiting.stays_awake_until_ms = Some(2_000_000);
        let plain = snap(6, 6_000);
        let tabs = vec![pinned, audio, loading, onscreen, waiting, plain];
        let policy = MemoryPolicy {
            max_awake_tabs: 3,
            ..Default::default()
        };
        let now = 1_000_000;
        // Only `plain` is eligible: the rest is pinned, playing, loading,
        // on screen, or a page that asked to stay awake.
        let out = tabs_over_awake_limit(&tabs, &policy, now, |_| false);
        assert_eq!(out.to_sleep, vec![6]);
        // Once the page lets go, `waiting` joins.
        let tabs2 = vec![pinned, audio, loading, onscreen, snap(5, 5_000), plain];
        assert_eq!(
            tabs_over_awake_limit(&tabs2, &policy, now, |_| false).to_sleep,
            vec![5, 6]
        );
        // The on-screen tab is never chosen, even as the oldest candidate.
        let tabs3 = vec![snap(1, 1_000), snap(2, 2_000), snap(3, 3_000)];
        let limit2 = MemoryPolicy {
            max_awake_tabs: 2,
            ..Default::default()
        };
        let out = tabs_over_awake_limit(&tabs3, &limit2, 100_000, |id| id == 1);
        assert_eq!(out.to_sleep, vec![2]);
    }

    #[test]
    fn the_awake_limit_is_capped() {
        let tabs: Vec<TabSnapshot> = (1..=150).map(|n| snap(n, n)).collect();
        let policy = MemoryPolicy {
            max_awake_tabs: u32::MAX,
            ..Default::default()
        };
        let out = tabs_over_awake_limit(&tabs, &policy, 1_000_000, |_| false);
        // Clamped to MAX_AWAKE_LIMIT = 100: 150 awake means 50 sleep, oldest
        // first.
        assert_eq!(out.to_sleep.len(), 50);
        assert_eq!(out.to_sleep.first(), Some(&1));
        assert_eq!(out.to_sleep.last(), Some(&50));
    }

    #[test]
    fn sleep_now_ignores_time_and_stay_awake_requests() {
        let mut audio = snap(2, u64::MAX);
        audio.is_playing_audio = true;
        let mut pinned = snap(3, u64::MAX);
        pinned.is_pinned = true;
        let mut sleeping = snap(4, u64::MAX);
        sleeping.is_sleeping = true;
        let mut waiting = snap(5, u64::MAX);
        waiting.stays_awake_until_ms = Some(u64::MAX);
        let plain = snap(6, u64::MAX);
        let tabs = vec![active(snap(1, 0)), audio, pinned, sleeping, waiting, plain];
        let policy = MemoryPolicy::default(); // pinned kept awake, never-on-idle
        // The person asked: time and stay-awake requests are ignored, but
        // sound, the active tab, already-slept tabs and kept-awake pins are not.
        assert_eq!(tabs_to_sleep_now(&tabs, &policy), vec![5, 6]);
        let loose = MemoryPolicy {
            keep_pinned_awake: false,
            ..policy
        };
        assert_eq!(tabs_to_sleep_now(&tabs, &loose), vec![3, 5, 6]);
    }

    #[test]
    fn tabs_to_sleep_unions_idle_and_over_limit_without_duplicates() {
        let tabs = vec![snap(1, 1_000), snap(2, 2_000), active(snap(3, 90_000))];
        let now = 100_000;
        // Both are idle past the 60 s limit; the awake limit (2 of 3) would
        // also pick tab 1 — it is listed once.
        let policy = MemoryPolicy {
            sleep_after_ms: 60_000,
            max_awake_tabs: 2,
            ..Default::default()
        };
        assert_eq!(tabs_to_sleep(&tabs, &policy, MemoryPressure::Fine, now), vec![1, 2]);
        // With the idle rule effectively off, the awake limit still trims.
        let calm = MemoryPolicy {
            sleep_after_ms: 999_999_999,
            max_awake_tabs: 2,
            ..Default::default()
        };
        assert_eq!(tabs_to_sleep(&tabs, &calm, MemoryPressure::Fine, now), vec![1]);
        // Nothing at all when the policy is fully off.
        let off = MemoryPolicy {
            sleep_after_ms: 0,
            sleep_sooner_under_pressure: false,
            max_awake_tabs: 0,
            ..Default::default()
        };
        assert!(tabs_to_sleep(&tabs, &off, MemoryPressure::VeryLow, now).is_empty());
    }

    #[test]
    fn the_legacy_single_tab_rule_and_the_policy_agree() {
        // The idle part of the policy is exactly crate::memory::should_sleep
        // for a plain background tab with no pinned/awake requests.
        assert!(crate::memory::should_sleep(1_000, false, false, 60_000, 100_000));
        let policy = MemoryPolicy {
            sleep_after_ms: 60_000,
            ..Default::default()
        };
        assert_eq!(
            tabs_due_for_sleep(&[snap(1, 1_000)], &policy, MemoryPressure::Fine, 100_000),
            vec![1]
        );
        assert!(tabs_due_for_sleep(
            &[snap(1, 99_000)],
            &policy,
            MemoryPressure::Fine,
            100_000
        )
        .is_empty());
        // Active tabs: both rules say no.
        assert!(!crate::memory::should_sleep(1_000, false, true, 60_000, 100_000));
        assert!(tabs_due_for_sleep(
            &[active(snap(1, 1_000))],
            &policy,
            MemoryPressure::Fine,
            100_000
        )
        .is_empty());
    }

    #[test]
    fn snapshot_carries_what_the_session_remembers() {
        let tab = crate::session::TabState {
            id: 9,
            url: "https://example.test/".into(),
            last_used_ms: 42_000,
            is_pinned: true,
            is_sleeping: true,
            ..Default::default()
        };
        let s = TabSnapshot::of(&tab, false);
        assert_eq!(
            (s.id, s.last_used_ms, s.is_pinned, s.is_sleeping),
            (9, 42_000, true, true)
        );
        assert!(!s.is_active);
        assert!(!s.is_playing_audio);
        assert!(!s.is_loading);
        assert_eq!(s.stays_awake_until_ms, None);
        // A playing tab is spared even when everything else says sleep.
        let playing = TabSnapshot::of(&tab, true);
        assert!(tabs_to_sleep_now(&[playing], &MemoryPolicy::default()).is_empty());
    }
}