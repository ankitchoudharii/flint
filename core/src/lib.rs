//! Flint browser engine core.
//!
//! A Rust library compiled to a native `.so` (via cargo-ndk) and loaded by the
//! thin Kotlin/Compose shell through JNI. It owns everything that is *not* the
//! Android UI or the WebView lifecycle:
//!
//! - [`adblock`]   — request matcher + public filter-list management
//! - [`downloader`]— multi-connection ranged download engine
//! - [`privacy`]   — privacy profiles, tracking-param stripping, header policy
//! - [`storage`]   — SQLite WAL store for bookmarks, history, downloads, stats
//! - [`session`]   — tab/session save & restore
//! - [`memory`]    — memory-saver policy (which tabs may sleep)
//!
//! The JNI boundary lives in [`jni`]; this crate never touches Android types
//! beyond the `jni` crate's own wrappers.

pub mod adblock;
pub mod downloader;
pub mod jni;
pub mod memory;
pub mod privacy;
pub mod session;
pub mod storage;

pub mod state;

pub use state::Engine;

/// Crate-wide result alias.
pub type Result<T> = anyhow::Result<T>;

/// Human-readable build stamp, surfaced in Settings → About.
pub fn build_info() -> &'static str {
    concat!("flint-core ", env!("CARGO_PKG_VERSION"))
}