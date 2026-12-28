//! Process-wide engine state.
//!
//! The Kotlin shell calls `FlintCore.nativeInit(dataDir)` exactly once; everything
//! downstream (adblock engine, SQLite store, downloader registry) hangs off the
//! [`Engine`] held here. A single [`parking_lot::RwLock`] guards the mutable bits
//! so the hot adblock path can read without contending on writes.

use std::path::{Path, PathBuf};
use std::sync::Arc;

use parking_lot::RwLock;

use crate::adblock::AdblockEngine;
use crate::downloader::DownloaderRegistry;
use crate::privacy::PrivacyPolicy;
use crate::storage::Database;

/// The one engine instance for the process.
#[derive(Default)]
pub struct EngineInner {
    pub data_dir: Option<PathBuf>,
    pub adblock: Option<Arc<AdblockEngine>>,
    pub db: Option<Arc<Database>>,
    pub downloader: Option<Arc<DownloaderRegistry>>,
    pub privacy: PrivacyPolicy,
    pub initialized: bool,
}

pub static ENGINE: RwLock<EngineInner> = RwLock::new(EngineInner {
    data_dir: None,
    adblock: None,
    db: None,
    downloader: None,
    privacy: PrivacyPolicy::standard(),
    initialized: false,
});

/// Public handle used by the JNI layer.
#[derive(Clone, Default)]
pub struct Engine;

impl Engine {
    /// Initialize every subsystem. Safe to call once per process; later calls
    /// return `Ok(())` immediately.
    pub fn init(data_dir: &Path) -> crate::Result<()> {
        let mut g = ENGINE.write();
        if g.initialized {
            return Ok(());
        }
        std::fs::create_dir_all(data_dir)?;

        let db = Arc::new(Database::open(&data_dir.join("flint.sqlite3"))?);
        let adblock = Arc::new(AdblockEngine::new(data_dir.join("adblock")));
        let downloader = Arc::new(DownloaderRegistry::new(data_dir.join("downloads")));

        g.db = Some(db);
        g.adblock = Some(adblock);
        g.downloader = Some(downloader);
        g.data_dir = Some(data_dir.to_path_buf());
        g.initialized = true;
        Ok(())
    }

    pub fn shutdown() {
        let mut g = ENGINE.write();
        if let Some(dl) = g.downloader.take() {
            dl.shutdown_all();
        }
        g.adblock = None;
        g.db = None;
        g.downloader = None;
        g.initialized = false;
    }

    pub fn adblock() -> Option<Arc<AdblockEngine>> {
        ENGINE.read().adblock.clone()
    }

    pub fn db() -> Option<Arc<Database>> {
        ENGINE.read().db.clone()
    }

    pub fn downloader() -> Option<Arc<DownloaderRegistry>> {
        ENGINE.read().downloader.clone()
    }

    pub fn privacy() -> PrivacyPolicy {
        ENGINE.read().privacy.clone()
    }

    pub fn set_privacy(policy: PrivacyPolicy) {
        ENGINE.write().privacy = policy;
    }

    pub fn data_dir() -> Option<PathBuf> {
        ENGINE.read().data_dir.clone()
    }
}