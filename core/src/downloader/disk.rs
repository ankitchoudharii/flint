//! Part-file plumbing shared by the single-stream and multi-part paths.
//!
//! Downloads are written to `<name>.<id>.part` and renamed into place only
//! when the whole file has arrived, so a cancel or a crash never leaves a
//! half file under the real name.
//!
//! Multi-part workers write through independent file handles at exact offsets
//! (`write_at`, port of Gunwale's `write_all_at`), so there is no shared
//! cursor and no lock on the data path. The writes are small (one network
//! chunk at a time) and land on local flash; keeping them synchronous avoids
//! per-write task hops on the runtime's worker threads.

use std::fs::{File, OpenOptions};
use std::io::{self, ErrorKind};
use std::os::unix::fs::FileExt;
use std::path::Path;

/// Write all of `buf` at exact file `offset` without moving a shared cursor.
pub(crate) fn write_all_at(file: &File, mut offset: u64, mut buf: &[u8]) -> io::Result<()> {
    while !buf.is_empty() {
        let n = file.write_at(buf, offset)?;
        if n == 0 {
            return Err(io::Error::new(
                ErrorKind::WriteZero,
                "failed to write chunk to disk",
            ));
        }
        buf = &buf[n..];
        offset += n as u64;
    }
    Ok(())
}

/// Create (or replace) the unfinished file.
pub(crate) fn create_part(path: &Path) -> io::Result<File> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .open(path)
}

/// Open an existing part file for writing, without touching its length: the
/// multi-part workers each get an independent handle and write at exact
/// offsets into the pre-allocated file.
pub(crate) fn open_part(path: &Path) -> io::Result<File> {
    OpenOptions::new().write(true).open(path)
}

/// Pre-allocate `path` to exactly `total` bytes so every worker can write to
/// its own offset from the start. Sparse on modern file systems (f2fs/ext4),
/// so an unfinished download costs no more disk than it has received.
pub(crate) fn preallocate(path: &Path, total: u64) -> io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let file = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .open(path)?;
    file.set_len(total)?;
    Ok(())
}