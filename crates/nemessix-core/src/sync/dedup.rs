//! Composite `(groupId, originDeviceId)` 256-bit sliding high-watermark deduplication,
//! `hopPath` relay loop guard, and `ContentManifest` chunk integrity verification
//! (RFC-004 v2.1 §2.5.2, §3.3, and `R2-AG-05`).

use crate::canonical::sha256_hex;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashSet};
use subtle::ConstantTimeEq;

/// Sliding window size in sequence numbers (256 bits: `[high_seq - 255 ..= high_seq]`).
pub const WATERMARK_WINDOW_BITS: u64 = 256;

/// Maximum number of LAN relay hops permitted in `hopPath` (§3.3.2).
pub const MAX_LAN_RELAY_HOPS: usize = 2;

/// Supported `ContentManifest` schema version.
pub const MANIFEST_VERSION_V1: u32 = 1;

/// Maximum allowed size of `preview_thumbnail_bytes` in `ContentManifest` (16 KiB).
pub const MAX_PREVIEW_THUMBNAIL_BYTES: usize = 16 * 1024;

/// Maximum number of files permitted in a single `ContentManifest` (DoS bound).
pub const MAX_MANIFEST_FILES: usize = 4_096;

/// Maximum allowed chunk size in bytes per file entry (16 MiB, DoS bound).
pub const MAX_MANIFEST_CHUNK_SIZE: u32 = 16 * 1024 * 1024;

/// Maximum allowed number of chunks per individual file entry (DoS bound).
pub const MAX_MANIFEST_CHUNKS_PER_FILE: u32 = 65_536;

/// Maximum total number of chunks across all files in a `ContentManifest` (DoS bound).
pub const MAX_MANIFEST_TOTAL_CHUNKS: usize = 131_072;

/// Maximum total byte size across all files in a `ContentManifest` (16 GiB, DoS bound).
pub const MAX_MANIFEST_TOTAL_SIZE: u64 = 16 * 1024 * 1024 * 1024;

/// Verdict returned by [`OriginWatermarkStore::check_and_advance`] and [`OriginWatermarkStore::peek`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum WatermarkVerdict {
    /// Fresh sequence number accepted into the sliding window.
    Accepted,
    /// Sequence number within the 256-bit window was already seen.
    Duplicate,
    /// Sequence number fell strictly behind `high_seq - 255` and is permanently rejected.
    ExpiredReplay,
    /// Invalid sequence number (`origin_seq == 0`).
    InvalidSeq,
}

/// Per-`(group_id, origin_device_id)` 256-bit sliding high-watermark state.
///
/// Bit `offset = (high_seq - seq)` (for `0 <= offset < 256`):
/// - bit `0` (`seen_bitmap[0] & 1`) corresponds to `high_seq`;
/// - bit `255` (`seen_bitmap[3] & (1 << 63)`) corresponds to `high_seq - 255`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct OriginWatermark {
    pub high_seq: u64,
    pub seen_bitmap: [u64; 4],
}

impl OriginWatermark {
    /// Constructs a watermark from `high_seq` and a 32-byte big-endian bitmap representation
    /// (matching SQLite `OriginWatermarkEntity.seenBitmap`).
    pub fn from_high_seq_and_be_bytes(high_seq: u64, bytes: [u8; 32]) -> Self {
        Self {
            high_seq,
            seen_bitmap: bitmap_from_be_bytes(bytes),
        }
    }

    /// Serializes `seen_bitmap` to an exact 32-byte big-endian byte array (bit 255 in byte 0 MSB,
    /// bit 0 in byte 31 LSB).
    pub fn bitmap_to_be_bytes(&self) -> [u8; 32] {
        bitmap_to_be_bytes(&self.seen_bitmap)
    }

    /// Validates all internal consistency invariants of a persisted watermark before restoring it.
    ///
    /// - If `high_seq == 0`, `seen_bitmap` MUST be all-zero (`[0; 4]`).
    /// - If `high_seq > 0`, bit `0` (`seen_bitmap[0] & 1`) MUST be `1` (since `high_seq` itself
    ///   was observed), and when `high_seq < 256`, no bit at offset `>= high_seq` (which would
    ///   represent `seq <= 0`) may be set.
    pub fn validate_invariants(&self) -> Result<(), DedupError> {
        if self.high_seq == 0 {
            if self.seen_bitmap != [0; 4] {
                return Err(DedupError::InvalidWatermarkState);
            }
            return Ok(());
        }
        if (self.seen_bitmap[0] & 1) == 0 {
            return Err(DedupError::InvalidWatermarkState);
        }
        if self.high_seq < WATERMARK_WINDOW_BITS {
            for offset in (self.high_seq as usize)..(WATERMARK_WINDOW_BITS as usize) {
                if self.is_bit_set(offset) {
                    return Err(DedupError::InvalidWatermarkState);
                }
            }
        }
        Ok(())
    }

    fn is_bit_set(&self, offset: usize) -> bool {
        debug_assert!(offset < 256);
        let word = offset / 64;
        let bit = offset % 64;
        (self.seen_bitmap[word] & (1u64 << bit)) != 0
    }

    fn set_bit(&mut self, offset: usize) {
        debug_assert!(offset < 256);
        let word = offset / 64;
        let bit = offset % 64;
        self.seen_bitmap[word] |= 1u64 << bit;
    }

    fn shift_left(&mut self, delta: u64) {
        if delta == 0 {
            return;
        }
        if delta >= WATERMARK_WINDOW_BITS {
            self.seen_bitmap = [0; 4];
            return;
        }
        let word_shift = (delta / 64) as usize;
        let bit_shift = (delta % 64) as u32;
        let old = self.seen_bitmap;
        let mut shifted = [0u64; 4];
        for (i, slot) in shifted.iter_mut().enumerate().skip(word_shift) {
            let src = i - word_shift;
            let mut val = old[src] << bit_shift;
            if bit_shift > 0 && src > 0 {
                val |= old[src - 1] >> (64 - bit_shift);
            }
            *slot = val;
        }
        self.seen_bitmap = shifted;
    }

    fn evaluate(&self, origin_seq: u64) -> WatermarkVerdict {
        if origin_seq == 0 {
            return WatermarkVerdict::InvalidSeq;
        }
        if self.high_seq == 0 || origin_seq > self.high_seq {
            return WatermarkVerdict::Accepted;
        }
        let diff = self.high_seq - origin_seq;
        if diff >= WATERMARK_WINDOW_BITS {
            WatermarkVerdict::ExpiredReplay
        } else if self.is_bit_set(diff as usize) {
            WatermarkVerdict::Duplicate
        } else {
            WatermarkVerdict::Accepted
        }
    }
}

/// Converts a 256-bit `[u64; 4]` bitmap (word 0 = bits `0..64`, word 3 = bits `192..256`)
/// into an exact 32-byte big-endian byte array.
pub fn bitmap_to_be_bytes(bitmap: &[u64; 4]) -> [u8; 32] {
    let mut out = [0u8; 32];
    out[0..8].copy_from_slice(&bitmap[3].to_be_bytes());
    out[8..16].copy_from_slice(&bitmap[2].to_be_bytes());
    out[16..24].copy_from_slice(&bitmap[1].to_be_bytes());
    out[24..32].copy_from_slice(&bitmap[0].to_be_bytes());
    out
}

/// Converts an exact 32-byte big-endian byte array into a 256-bit `[u64; 4]` bitmap
/// (word 0 = bits `0..64`, word 3 = bits `192..256`).
pub fn bitmap_from_be_bytes(bytes: [u8; 32]) -> [u64; 4] {
    [
        u64::from_be_bytes(bytes[24..32].try_into().expect("8 bytes")),
        u64::from_be_bytes(bytes[16..24].try_into().expect("8 bytes")),
        u64::from_be_bytes(bytes[8..16].try_into().expect("8 bytes")),
        u64::from_be_bytes(bytes[0..8].try_into().expect("8 bytes")),
    ]
}

/// Composite `(group_id, origin_device_id)` 256-bit sliding high-watermark store (`R2-AG-05`).
///
/// Strictly isolates sequence namespaces across different `group_id`s so leaving, merging,
/// or re-joining one SyncGroup can never replay-collide with or corrupt another group.
#[derive(Debug, Clone, Default)]
pub struct OriginWatermarkStore {
    entries: BTreeMap<(String, String), OriginWatermark>,
}

impl OriginWatermarkStore {
    pub fn new() -> Self {
        Self::default()
    }

    /// Checks `origin_seq` for `(group_id, origin_device_id)` and advances the sliding window
    /// if accepted.
    pub fn check_and_advance(
        &mut self,
        group_id: &str,
        origin_device_id: &str,
        origin_seq: u64,
    ) -> WatermarkVerdict {
        if origin_seq == 0 {
            return WatermarkVerdict::InvalidSeq;
        }
        let wm = self
            .entries
            .entry((group_id.to_string(), origin_device_id.to_string()))
            .or_default();

        if wm.high_seq == 0 {
            wm.high_seq = origin_seq;
            wm.seen_bitmap = [1, 0, 0, 0];
            return WatermarkVerdict::Accepted;
        }

        if origin_seq > wm.high_seq {
            let delta = origin_seq - wm.high_seq;
            wm.shift_left(delta);
            wm.set_bit(0);
            wm.high_seq = origin_seq;
            return WatermarkVerdict::Accepted;
        }

        let diff = wm.high_seq - origin_seq;
        if diff >= WATERMARK_WINDOW_BITS {
            WatermarkVerdict::ExpiredReplay
        } else if wm.is_bit_set(diff as usize) {
            WatermarkVerdict::Duplicate
        } else {
            wm.set_bit(diff as usize);
            WatermarkVerdict::Accepted
        }
    }

    /// Pure read-only evaluation of `origin_seq` without mutating any state.
    pub fn peek(
        &self,
        group_id: &str,
        origin_device_id: &str,
        origin_seq: u64,
    ) -> WatermarkVerdict {
        if origin_seq == 0 {
            return WatermarkVerdict::InvalidSeq;
        }
        match self
            .entries
            .get(&(group_id.to_string(), origin_device_id.to_string()))
        {
            Some(wm) => wm.evaluate(origin_seq),
            None => WatermarkVerdict::Accepted,
        }
    }

    /// Returns the stored watermark for `(group_id, origin_device_id)`, if present.
    pub fn get(&self, group_id: &str, origin_device_id: &str) -> Option<&OriginWatermark> {
        self.entries
            .get(&(group_id.to_string(), origin_device_id.to_string()))
    }

    /// Restores a persisted watermark entry (e.g. from SQLite `OriginWatermarkEntity`),
    /// strictly enforcing [`OriginWatermark::validate_invariants`] before insertion.
    pub fn restore(
        &mut self,
        group_id: impl Into<String>,
        origin_device_id: impl Into<String>,
        watermark: OriginWatermark,
    ) -> Result<(), DedupError> {
        watermark.validate_invariants()?;
        self.entries
            .insert((group_id.into(), origin_device_id.into()), watermark);
        Ok(())
    }

    /// Removes all watermarks belonging to `group_id` for clean leave/merge isolation.
    /// Returns the number of removed entries.
    pub fn reset_group(&mut self, group_id: &str) -> usize {
        let before = self.entries.len();
        self.entries.retain(|(gid, _), _| gid != group_id);
        before - self.entries.len()
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }
}

/// Verdict returned by [`validate_hop_path`] for LAN relay loop protection (§3.3.2).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum HopVerdict {
    /// Envelope is eligible for forwarding after appending `local_device_id`.
    Eligible,
    /// `local_device_id` already appears in `hop_path`, or `hop_path` contains duplicate device IDs.
    LoopDetected,
    /// `hop_path` already reached `MAX_LAN_RELAY_HOPS` (2); no further relay allowed.
    MaxHopsExceeded,
    /// `local_device_id` or an entry in `hop_path` is empty or whitespace-only.
    InvalidHopId,
}

/// Validates whether `local_device_id` may relay a LAN sync envelope with the given `hop_path`.
pub fn validate_hop_path(local_device_id: &str, hop_path: &[String]) -> HopVerdict {
    if local_device_id.trim().is_empty() || hop_path.iter().any(|id| id.trim().is_empty()) {
        return HopVerdict::InvalidHopId;
    }
    let mut seen: HashSet<&str> = HashSet::with_capacity(hop_path.len());
    for hop in hop_path {
        if hop == local_device_id || !seen.insert(hop.as_str()) {
            return HopVerdict::LoopDetected;
        }
    }
    if hop_path.len() >= MAX_LAN_RELAY_HOPS {
        return HopVerdict::MaxHopsExceeded;
    }
    HopVerdict::Eligible
}

/// Errors returned by `ContentManifest` validation and chunk verification.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DedupError {
    UnsupportedManifestVersion {
        expected: u32,
        actual: u32,
    },
    FileCountMismatch {
        declared: u32,
        actual: usize,
    },
    TotalSizeOverflow,
    TotalSizeMismatch {
        declared: u64,
        actual: u64,
    },
    PreviewThumbnailTooLarge {
        size: usize,
        max: usize,
    },
    InvalidRelPath {
        file_idx: usize,
        rel_path: String,
    },
    InvalidChunkSize {
        file_idx: usize,
        chunk_size: u32,
    },
    ChunkCountMismatch {
        file_idx: usize,
        declared: u32,
        expected: u64,
    },
    ChunkListLengthMismatch {
        file_idx: usize,
        declared: u32,
        actual: usize,
    },
    InvalidSha256Hex {
        file_idx: usize,
        chunk_idx: Option<usize>,
        value: String,
    },
    FileIndexOutOfBounds {
        file_idx: usize,
        file_count: usize,
    },
    ChunkIndexOutOfBounds {
        file_idx: usize,
        chunk_idx: usize,
        chunk_count: usize,
    },
    ChunkSizeOutOfBounds {
        file_idx: usize,
        chunk_idx: usize,
        expected: usize,
        actual: usize,
    },
    ChunkHashMismatch {
        file_idx: usize,
        chunk_idx: usize,
        expected: String,
        actual: String,
    },
    ManifestLimitExceeded(String),
    DuplicatePath(String),
    OutOfOrderChunk {
        file_idx: usize,
        expected: u32,
        actual: u32,
    },
    IncompleteFile {
        file_idx: usize,
        expected_chunks: u32,
        verified_chunks: u32,
        expected_bytes: u64,
        verified_bytes: u64,
    },
    FileHashMismatch {
        file_idx: usize,
        expected: String,
        actual: String,
    },
    InvalidWatermarkState,
}

impl std::fmt::Display for DedupError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::UnsupportedManifestVersion { expected, actual } => {
                write!(f, "unsupported manifest_version: expected {expected}, got {actual}")
            }
            Self::FileCountMismatch { declared, actual } => {
                write!(f, "manifest file_count mismatch: declared {declared}, actual {actual}")
            }
            Self::TotalSizeOverflow => write!(f, "manifest total_size sum overflowed u64"),
            Self::TotalSizeMismatch { declared, actual } => {
                write!(f, "manifest total_size mismatch: declared {declared}, actual {actual}")
            }
            Self::PreviewThumbnailTooLarge { size, max } => {
                write!(f, "preview_thumbnail_bytes too large: {size} > {max} bytes")
            }
            Self::InvalidRelPath { file_idx, rel_path } => {
                write!(f, "invalid rel_path at file {file_idx}: {rel_path:?}")
            }
            Self::InvalidChunkSize {
                file_idx,
                chunk_size,
            } => {
                write!(f, "invalid chunk_size at file {file_idx}: {chunk_size}")
            }
            Self::ChunkCountMismatch {
                file_idx,
                declared,
                expected,
            } => {
                write!(
                    f,
                    "chunk_count mismatch at file {file_idx}: declared {declared}, expected {expected}"
                )
            }
            Self::ChunkListLengthMismatch {
                file_idx,
                declared,
                actual,
            } => {
                write!(
                    f,
                    "chunk_sha256_list length mismatch at file {file_idx}: declared {declared}, actual {actual}"
                )
            }
            Self::InvalidSha256Hex {
                file_idx,
                chunk_idx,
                value,
            } => match chunk_idx {
                Some(ci) => write!(
                    f,
                    "invalid lowercase 64-hex SHA-256 at file {file_idx} chunk {ci}: {value:?}"
                ),
                None => write!(
                    f,
                    "invalid lowercase 64-hex file_sha256 at file {file_idx}: {value:?}"
                ),
            },
            Self::FileIndexOutOfBounds {
                file_idx,
                file_count,
            } => {
                write!(f, "file_idx {file_idx} out of bounds (file_count={file_count})")
            }
            Self::ChunkIndexOutOfBounds {
                file_idx,
                chunk_idx,
                chunk_count,
            } => {
                write!(
                    f,
                    "chunk_idx {chunk_idx} out of bounds for file {file_idx} (chunk_count={chunk_count})"
                )
            }
            Self::ChunkSizeOutOfBounds {
                file_idx,
                chunk_idx,
                expected,
                actual,
            } => {
                write!(
                    f,
                    "chunk byte length mismatch at file {file_idx} chunk {chunk_idx}: expected {expected}, got {actual}"
                )
            }
            Self::ChunkHashMismatch {
                file_idx,
                chunk_idx,
                expected,
                actual,
            } => {
                write!(
                    f,
                    "chunk SHA-256 mismatch at file {file_idx} chunk {chunk_idx}: expected {expected}, got {actual}"
                )
            }
            Self::ManifestLimitExceeded(msg) => {
                write!(f, "manifest DoS limit exceeded: {msg}")
            }
            Self::DuplicatePath(path) => {
                write!(f, "duplicate or case-colliding manifest rel_path: {path:?}")
            }
            Self::OutOfOrderChunk {
                file_idx,
                expected,
                actual,
            } => {
                write!(
                    f,
                    "out-of-order chunk push for file {file_idx}: expected chunk {expected}, got {actual}"
                )
            }
            Self::IncompleteFile {
                file_idx,
                expected_chunks,
                verified_chunks,
                expected_bytes,
                verified_bytes,
            } => {
                write!(
                    f,
                    "incomplete file {file_idx}: verified {verified_chunks}/{expected_chunks} chunks ({verified_bytes}/{expected_bytes} bytes)"
                )
            }
            Self::FileHashMismatch {
                file_idx,
                expected,
                actual,
            } => {
                write!(
                    f,
                    "whole-file SHA-256 mismatch at file {file_idx}: expected {expected}, got {actual}"
                )
            }
            Self::InvalidWatermarkState => {
                write!(f, "invalid OriginWatermark state invariant violation")
            }
        }
    }
}

impl std::error::Error for DedupError {}

/// Per-file integrity descriptor inside a [`ContentManifest`] (§2.5.2).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ManifestFileEntry {
    pub rel_path: String,
    pub size: u64,
    pub file_sha256: String,
    pub chunk_size: u32,
    pub chunk_count: u32,
    pub chunk_sha256_list: Vec<String>,
}

/// Content manifest authenticated under CEK/AEAD prior to chunk transfer (§2.5.2 & §3.3).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ContentManifest {
    pub manifest_version: u32,
    pub total_size: u64,
    pub file_count: u32,
    pub files: Vec<ManifestFileEntry>,
    pub preview_thumbnail_bytes: Option<Vec<u8>>,
}

/// Returns the expected chunk count for a file of `size` bytes with `chunk_size > 0`.
pub const fn expected_chunks(size: u64, chunk_size: u32) -> u64 {
    if chunk_size == 0 {
        return 0;
    }
    size.div_ceil(chunk_size as u64)
}

fn is_valid_sha256_hex(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

fn is_safe_rel_path(rel_path: &str) -> bool {
    if rel_path.is_empty()
        || rel_path.starts_with('/')
        || rel_path.contains('\\')
        || rel_path.contains('\0')
    {
        return false;
    }
    let bytes = rel_path.as_bytes();
    if bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':' {
        return false;
    }
    for segment in rel_path.split('/') {
        if segment.is_empty() || segment == "." || segment == ".." {
            return false;
        }
    }
    true
}

impl ContentManifest {
    /// Strictly validates all structural, DoS-limit, path-safety/dedup, size, and SHA-256 invariants.
    pub fn validate_manifest(&self) -> Result<(), DedupError> {
        if self.manifest_version != MANIFEST_VERSION_V1 {
            return Err(DedupError::UnsupportedManifestVersion {
                expected: MANIFEST_VERSION_V1,
                actual: self.manifest_version,
            });
        }
        if self.files.len() != self.file_count as usize {
            return Err(DedupError::FileCountMismatch {
                declared: self.file_count,
                actual: self.files.len(),
            });
        }
        if self.files.len() > MAX_MANIFEST_FILES {
            return Err(DedupError::ManifestLimitExceeded(format!(
                "file count {} exceeds MAX_MANIFEST_FILES ({MAX_MANIFEST_FILES})",
                self.files.len()
            )));
        }
        if self.total_size > MAX_MANIFEST_TOTAL_SIZE {
            return Err(DedupError::ManifestLimitExceeded(format!(
                "declared total_size {} exceeds MAX_MANIFEST_TOTAL_SIZE ({MAX_MANIFEST_TOTAL_SIZE})",
                self.total_size
            )));
        }
        if let Some(ref thumb) = self.preview_thumbnail_bytes {
            if thumb.len() > MAX_PREVIEW_THUMBNAIL_BYTES {
                return Err(DedupError::PreviewThumbnailTooLarge {
                    size: thumb.len(),
                    max: MAX_PREVIEW_THUMBNAIL_BYTES,
                });
            }
        }

        let mut seen_paths: HashSet<String> = HashSet::with_capacity(self.files.len());
        let mut total_chunks: usize = 0;
        let mut computed_total: u64 = 0;
        for (file_idx, file) in self.files.iter().enumerate() {
            if !is_safe_rel_path(&file.rel_path) {
                return Err(DedupError::InvalidRelPath {
                    file_idx,
                    rel_path: file.rel_path.clone(),
                });
            }
            let normalized_path = file.rel_path.to_ascii_lowercase();
            if !seen_paths.insert(normalized_path) {
                return Err(DedupError::DuplicatePath(file.rel_path.clone()));
            }
            if file.chunk_size == 0 {
                return Err(DedupError::InvalidChunkSize {
                    file_idx,
                    chunk_size: 0,
                });
            }
            if file.chunk_size > MAX_MANIFEST_CHUNK_SIZE {
                return Err(DedupError::ManifestLimitExceeded(format!(
                    "file {file_idx} chunk_size {} exceeds MAX_MANIFEST_CHUNK_SIZE ({MAX_MANIFEST_CHUNK_SIZE})",
                    file.chunk_size
                )));
            }
            if file.chunk_count > MAX_MANIFEST_CHUNKS_PER_FILE {
                return Err(DedupError::ManifestLimitExceeded(format!(
                    "file {file_idx} chunk_count {} exceeds MAX_MANIFEST_CHUNKS_PER_FILE ({MAX_MANIFEST_CHUNKS_PER_FILE})",
                    file.chunk_count
                )));
            }
            let expected = expected_chunks(file.size, file.chunk_size);
            if u64::from(file.chunk_count) != expected {
                return Err(DedupError::ChunkCountMismatch {
                    file_idx,
                    declared: file.chunk_count,
                    expected,
                });
            }
            if file.chunk_sha256_list.len() != file.chunk_count as usize {
                return Err(DedupError::ChunkListLengthMismatch {
                    file_idx,
                    declared: file.chunk_count,
                    actual: file.chunk_sha256_list.len(),
                });
            }
            total_chunks = total_chunks
                .checked_add(file.chunk_sha256_list.len())
                .ok_or_else(|| {
                    DedupError::ManifestLimitExceeded(format!(
                        "total chunks overflowed MAX_MANIFEST_TOTAL_CHUNKS ({MAX_MANIFEST_TOTAL_CHUNKS})"
                    ))
                })?;
            if total_chunks > MAX_MANIFEST_TOTAL_CHUNKS {
                return Err(DedupError::ManifestLimitExceeded(format!(
                    "total chunks {total_chunks} exceeds MAX_MANIFEST_TOTAL_CHUNKS ({MAX_MANIFEST_TOTAL_CHUNKS})"
                )));
            }
            if !is_valid_sha256_hex(&file.file_sha256) {
                return Err(DedupError::InvalidSha256Hex {
                    file_idx,
                    chunk_idx: None,
                    value: file.file_sha256.clone(),
                });
            }
            for (chunk_idx, digest) in file.chunk_sha256_list.iter().enumerate() {
                if !is_valid_sha256_hex(digest) {
                    return Err(DedupError::InvalidSha256Hex {
                        file_idx,
                        chunk_idx: Some(chunk_idx),
                        value: digest.clone(),
                    });
                }
            }
            computed_total = computed_total
                .checked_add(file.size)
                .ok_or(DedupError::TotalSizeOverflow)?;
            if computed_total > MAX_MANIFEST_TOTAL_SIZE {
                return Err(DedupError::ManifestLimitExceeded(format!(
                    "computed total_size {computed_total} exceeds MAX_MANIFEST_TOTAL_SIZE ({MAX_MANIFEST_TOTAL_SIZE})"
                )));
            }
        }

        if computed_total != self.total_size {
            return Err(DedupError::TotalSizeMismatch {
                declared: self.total_size,
                actual: computed_total,
            });
        }
        Ok(())
    }

    /// Verifies exact chunk byte length bounds and constant-time SHA-256 integrity
    /// against `files[file_idx].chunk_sha256_list[chunk_idx]`.
    pub fn verify_chunk_bytes(
        &self,
        file_idx: usize,
        chunk_idx: usize,
        plaintext: &[u8],
    ) -> Result<(), DedupError> {
        let file = self
            .files
            .get(file_idx)
            .ok_or(DedupError::FileIndexOutOfBounds {
                file_idx,
                file_count: self.files.len(),
            })?;
        if file.chunk_size == 0 {
            return Err(DedupError::InvalidChunkSize {
                file_idx,
                chunk_size: 0,
            });
        }
        let expected_hex =
            file.chunk_sha256_list
                .get(chunk_idx)
                .ok_or(DedupError::ChunkIndexOutOfBounds {
                    file_idx,
                    chunk_idx,
                    chunk_count: file.chunk_sha256_list.len(),
                })?;
        if !is_valid_sha256_hex(expected_hex) {
            return Err(DedupError::InvalidSha256Hex {
                file_idx,
                chunk_idx: Some(chunk_idx),
                value: expected_hex.clone(),
            });
        }

        let chunk_size_u64 = u64::from(file.chunk_size);
        let offset = (chunk_idx as u64)
            .checked_mul(chunk_size_u64)
            .ok_or(DedupError::ChunkIndexOutOfBounds {
                file_idx,
                chunk_idx,
                chunk_count: file.chunk_sha256_list.len(),
            })?;
        if offset >= file.size {
            return Err(DedupError::ChunkIndexOutOfBounds {
                file_idx,
                chunk_idx,
                chunk_count: file.chunk_sha256_list.len(),
            });
        }
        let expected_len = usize::try_from((file.size - offset).min(chunk_size_u64))
            .expect("chunk_size fits in usize");
        if plaintext.len() != expected_len {
            return Err(DedupError::ChunkSizeOutOfBounds {
                file_idx,
                chunk_idx,
                expected: expected_len,
                actual: plaintext.len(),
            });
        }

        let actual_hex = sha256_hex(plaintext);
        if !bool::from(actual_hex.as_bytes().ct_eq(expected_hex.as_bytes())) {
            return Err(DedupError::ChunkHashMismatch {
                file_idx,
                chunk_idx,
                expected: expected_hex.clone(),
                actual: actual_hex,
            });
        }
        Ok(())
    }
}

/// Streaming whole-file SHA-256 verifier for assembling and authenticating a manifest file entry.
///
/// Enforces strict sequential chunk ordering (`0, 1, .., chunk_count - 1`), verifies each chunk's
/// exact byte length and per-chunk SHA-256 via [`ContentManifest::verify_chunk_bytes`], and
/// verifies the concatenated plaintext digest against `entry.file_sha256` in constant time on
/// [`Self::finish`]. Handles 0-byte files (`size == 0`, `chunk_count == 0`) cleanly.
#[derive(Debug, Clone)]
pub struct ManifestFileVerifier<'a> {
    manifest: &'a ContentManifest,
    file_idx: usize,
    hasher: Sha256,
    next_chunk_idx: u32,
    bytes_verified: u64,
}

impl<'a> ManifestFileVerifier<'a> {
    /// Creates a streaming verifier for `manifest.files[file_idx]` after validating the manifest
    /// and entry bounds.
    pub fn new(manifest: &'a ContentManifest, file_idx: usize) -> Result<Self, DedupError> {
        manifest.validate_manifest()?;
        if file_idx >= manifest.files.len() {
            return Err(DedupError::FileIndexOutOfBounds {
                file_idx,
                file_count: manifest.files.len(),
            });
        }
        Ok(Self {
            manifest,
            file_idx,
            hasher: Sha256::new(),
            next_chunk_idx: 0,
            bytes_verified: 0,
        })
    }

    pub fn next_chunk_idx(&self) -> u32 {
        self.next_chunk_idx
    }

    pub fn bytes_verified(&self) -> u64 {
        self.bytes_verified
    }

    /// Verifies and streams chunk `chunk_idx` in strict sequential order.
    pub fn push_chunk(&mut self, chunk_idx: u32, plaintext: &[u8]) -> Result<(), DedupError> {
        if chunk_idx != self.next_chunk_idx {
            return Err(DedupError::OutOfOrderChunk {
                file_idx: self.file_idx,
                expected: self.next_chunk_idx,
                actual: chunk_idx,
            });
        }
        self.manifest
            .verify_chunk_bytes(self.file_idx, chunk_idx as usize, plaintext)?;
        let next_idx = self
            .next_chunk_idx
            .checked_add(1)
            .ok_or(DedupError::TotalSizeOverflow)?;
        let next_bytes = self
            .bytes_verified
            .checked_add(plaintext.len() as u64)
            .ok_or(DedupError::TotalSizeOverflow)?;
        self.hasher.update(plaintext);
        self.next_chunk_idx = next_idx;
        self.bytes_verified = next_bytes;
        Ok(())
    }

    /// Completes whole-file verification, checking that all chunks and bytes were received and
    /// performing a constant-time SHA-256 comparison against `entry.file_sha256`.
    pub fn finish(self) -> Result<(), DedupError> {
        let entry = &self.manifest.files[self.file_idx];
        if self.next_chunk_idx != entry.chunk_count || self.bytes_verified != entry.size {
            return Err(DedupError::IncompleteFile {
                file_idx: self.file_idx,
                expected_chunks: entry.chunk_count,
                verified_chunks: self.next_chunk_idx,
                expected_bytes: entry.size,
                verified_bytes: self.bytes_verified,
            });
        }
        let expected_bytes =
            hex::decode(&entry.file_sha256).map_err(|_| DedupError::InvalidSha256Hex {
                file_idx: self.file_idx,
                chunk_idx: None,
                value: entry.file_sha256.clone(),
            })?;
        let actual_digest = self.hasher.finalize();
        if !bool::from(actual_digest.as_slice().ct_eq(expected_bytes.as_slice())) {
            return Err(DedupError::FileHashMismatch {
                file_idx: self.file_idx,
                expected: entry.file_sha256.clone(),
                actual: hex::encode(actual_digest),
            });
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn watermark_cross_group_isolation_and_reset_group() {
        let mut store = OriginWatermarkStore::new();

        // Advance group A to seq 500
        assert_eq!(
            store.check_and_advance("npg_alpha", "npd_dev1", 500),
            WatermarkVerdict::Accepted
        );
        // Same origin device in group B starts independently at seq 1 (R2-AG-05)
        assert_eq!(
            store.peek("npg_beta", "npd_dev1", 1),
            WatermarkVerdict::Accepted
        );
        assert_eq!(
            store.check_and_advance("npg_beta", "npd_dev1", 1),
            WatermarkVerdict::Accepted
        );
        assert_eq!(
            store.check_and_advance("npg_alpha", "npd_dev1", 1),
            WatermarkVerdict::ExpiredReplay
        );

        // Resetting group A does not affect group B
        assert_eq!(store.reset_group("npg_alpha"), 1);
        assert_eq!(
            store.check_and_advance("npg_alpha", "npd_dev1", 1),
            WatermarkVerdict::Accepted
        );
        assert_eq!(
            store.check_and_advance("npg_beta", "npd_dev1", 1),
            WatermarkVerdict::Duplicate
        );
    }

    #[test]
    fn watermark_256_bit_sliding_window_boundaries_and_out_of_order() {
        let mut store = OriginWatermarkStore::new();
        let g = "npg_main";
        let d = "npd_origin";

        // seq 0 is always invalid and never pollutes store
        assert_eq!(store.peek(g, d, 0), WatermarkVerdict::InvalidSeq);
        assert_eq!(store.check_and_advance(g, d, 0), WatermarkVerdict::InvalidSeq);
        assert!(store.is_empty());

        // Advance high_seq to 300
        assert_eq!(store.check_and_advance(g, d, 300), WatermarkVerdict::Accepted);
        assert_eq!(store.check_and_advance(g, d, 300), WatermarkVerdict::Duplicate);

        // Exact lower boundary: 300 - 255 = 45 (offset 255) -> Accepted once, then Duplicate
        assert_eq!(store.peek(g, d, 45), WatermarkVerdict::Accepted);
        assert_eq!(store.check_and_advance(g, d, 45), WatermarkVerdict::Accepted);
        assert_eq!(store.peek(g, d, 45), WatermarkVerdict::Duplicate);
        assert_eq!(store.check_and_advance(g, d, 45), WatermarkVerdict::Duplicate);

        // Just past boundary: 300 - 256 = 44 (offset 256) -> permanently ExpiredReplay
        assert_eq!(store.peek(g, d, 44), WatermarkVerdict::ExpiredReplay);
        assert_eq!(
            store.check_and_advance(g, d, 44),
            WatermarkVerdict::ExpiredReplay
        );

        // Word-boundary offsets (63, 64, 127, 128, 191, 192)
        for offset in [1u64, 63, 64, 65, 127, 128, 191, 192, 254] {
            let seq = 300 - offset;
            assert_eq!(store.check_and_advance(g, d, seq), WatermarkVerdict::Accepted);
            assert_eq!(store.check_and_advance(g, d, seq), WatermarkVerdict::Duplicate);
        }

        // Shift by 65 across word boundaries: 300 -> 365
        // Previously accepted seq 300 is now at offset 65 (still Duplicate)
        // Previously accepted seq 300 - 190 = 110 (not seen) vs 300 - 191 = 109 (was seen -> offset 256 -> ExpiredReplay!)
        assert_eq!(store.check_and_advance(g, d, 365), WatermarkVerdict::Accepted);
        assert_eq!(store.check_and_advance(g, d, 300), WatermarkVerdict::Duplicate);
        assert_eq!(store.check_and_advance(g, d, 110), WatermarkVerdict::Accepted);
        assert_eq!(
            store.check_and_advance(g, d, 109),
            WatermarkVerdict::ExpiredReplay
        );

        // Jump by >= 256 clears entire old bitmap cleanly
        assert_eq!(store.check_and_advance(g, d, 700), WatermarkVerdict::Accepted);
        assert_eq!(
            store.check_and_advance(g, d, 365),
            WatermarkVerdict::ExpiredReplay
        );
        assert_eq!(store.check_and_advance(g, d, 445), WatermarkVerdict::Accepted);
        assert_eq!(
            store.check_and_advance(g, d, 444),
            WatermarkVerdict::ExpiredReplay
        );
    }

    #[test]
    fn watermark_32_byte_big_endian_round_trip() {
        let mut store = OriginWatermarkStore::new();
        assert_eq!(
            store.check_and_advance("g1", "d1", 260),
            WatermarkVerdict::Accepted
        );
        assert_eq!(
            store.check_and_advance("g1", "d1", 5), // offset 255 -> MSB of byte 0
            WatermarkVerdict::Accepted
        );
        let wm = *store.get("g1", "d1").unwrap();
        let be = wm.bitmap_to_be_bytes();
        assert_eq!(be[31], 0x01); // bit 0 (high_seq = 260)
        assert_eq!(be[0], 0x80); // bit 255 (seq = 5)
        for &b in &be[1..31] {
            assert_eq!(b, 0);
        }

        let restored = OriginWatermark::from_high_seq_and_be_bytes(wm.high_seq, be);
        assert_eq!(restored, wm);

        let mut store2 = OriginWatermarkStore::new();
        store2.restore("g1", "d1", restored).unwrap();
        assert_eq!(
            store2.check_and_advance("g1", "d1", 260),
            WatermarkVerdict::Duplicate
        );
        assert_eq!(
            store2.check_and_advance("g1", "d1", 5),
            WatermarkVerdict::Duplicate
        );
        assert_eq!(
            store2.check_and_advance("g1", "d1", 6),
            WatermarkVerdict::Accepted
        );
    }

    #[test]
    fn hop_path_loop_and_max_hops_guard() {
        assert_eq!(validate_hop_path("npd_b", &[]), HopVerdict::Eligible);
        assert_eq!(
            validate_hop_path("npd_b", &["npd_a".to_string()]),
            HopVerdict::Eligible
        );
        assert_eq!(
            validate_hop_path("npd_b", &["npd_a".to_string(), "npd_c".to_string()]),
            HopVerdict::MaxHopsExceeded
        );
        assert_eq!(
            validate_hop_path("npd_b", &["npd_b".to_string()]),
            HopVerdict::LoopDetected
        );
        // Loop detection takes precedence even when hop_path.len() >= MAX_LAN_RELAY_HOPS
        assert_eq!(
            validate_hop_path("npd_b", &["npd_a".to_string(), "npd_b".to_string()]),
            HopVerdict::LoopDetected
        );

        // Duplicate hops in hop_path -> LoopDetected (M1A-CG-12)
        assert_eq!(
            validate_hop_path("npd_b", &["npd_a".to_string(), "npd_a".to_string()]),
            HopVerdict::LoopDetected
        );

        // Empty or whitespace local_device_id or hop entries -> InvalidHopId (M1A-CG-12)
        assert_eq!(validate_hop_path("", &[]), HopVerdict::InvalidHopId);
        assert_eq!(validate_hop_path("   ", &[]), HopVerdict::InvalidHopId);
        assert_eq!(
            validate_hop_path("npd_b", &["".to_string()]),
            HopVerdict::InvalidHopId
        );
        assert_eq!(
            validate_hop_path("npd_b", &["npd_a".to_string(), " \t ".to_string()]),
            HopVerdict::InvalidHopId
        );
        assert_eq!(
            validate_hop_path("npd_b", &["".to_string(), "".to_string()]),
            HopVerdict::InvalidHopId
        );
    }

    fn build_valid_manifest(payload: &[u8], chunk_size: u32) -> ContentManifest {
        let chunks: Vec<&[u8]> = if payload.is_empty() {
            Vec::new()
        } else {
            payload.chunks(chunk_size as usize).collect()
        };
        let chunk_hashes: Vec<String> = chunks.iter().map(|c| sha256_hex(c)).collect();
        let entry = ManifestFileEntry {
            rel_path: "folder/sample.bin".to_string(),
            size: payload.len() as u64,
            file_sha256: sha256_hex(payload),
            chunk_size,
            chunk_count: chunk_hashes.len() as u32,
            chunk_sha256_list: chunk_hashes,
        };
        ContentManifest {
            manifest_version: 1,
            total_size: payload.len() as u64,
            file_count: 1,
            files: vec![entry],
            preview_thumbnail_bytes: Some(vec![0xAA; 128]),
        }
    }

    #[test]
    fn content_manifest_validation_and_chunk_verification() {
        let payload: Vec<u8> = (0u8..100).collect();
        let manifest = build_valid_manifest(&payload, 64);
        assert_eq!(manifest.validate_manifest(), Ok(()));

        // Verify exact chunks
        assert_eq!(manifest.verify_chunk_bytes(0, 0, &payload[0..64]), Ok(()));
        assert_eq!(manifest.verify_chunk_bytes(0, 1, &payload[64..100]), Ok(()));

        // Wrong chunk length rejected before/independently of hash
        assert!(matches!(
            manifest.verify_chunk_bytes(0, 0, &payload[0..63]),
            Err(DedupError::ChunkSizeOutOfBounds {
                expected: 64,
                actual: 63,
                ..
            })
        ));
        assert!(matches!(
            manifest.verify_chunk_bytes(0, 1, &payload[64..99]),
            Err(DedupError::ChunkSizeOutOfBounds {
                expected: 36,
                actual: 35,
                ..
            })
        ));

        // Corrupted chunk bytes rejected with ChunkHashMismatch
        let mut tampered = payload[0..64].to_vec();
        tampered[0] ^= 0xFF;
        assert!(matches!(
            manifest.verify_chunk_bytes(0, 0, &tampered),
            Err(DedupError::ChunkHashMismatch {
                file_idx: 0,
                chunk_idx: 0,
                ..
            })
        ));

        // Out-of-bounds file or chunk index
        assert!(matches!(
            manifest.verify_chunk_bytes(1, 0, &payload[0..64]),
            Err(DedupError::FileIndexOutOfBounds { .. })
        ));
        assert!(matches!(
            manifest.verify_chunk_bytes(0, 2, &payload[0..1]),
            Err(DedupError::ChunkIndexOutOfBounds { .. })
        ));

        // Empty file (0 bytes, 0 chunks) is valid
        let empty_manifest = build_valid_manifest(&[], 64);
        assert_eq!(empty_manifest.validate_manifest(), Ok(()));
    }

    #[test]
    fn content_manifest_rejects_malformed_fields_and_path_traversal() {
        let payload = b"hello world";

        // Bad manifest version
        let mut m = build_valid_manifest(payload, 8);
        m.manifest_version = 2;
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::UnsupportedManifestVersion {
                expected: 1,
                actual: 2
            })
        ));

        // File count mismatch
        let mut m = build_valid_manifest(payload, 8);
        m.file_count = 2;
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::FileCountMismatch {
                declared: 2,
                actual: 1
            })
        ));

        // Total size mismatch
        let mut m = build_valid_manifest(payload, 8);
        m.total_size = 999;
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::TotalSizeMismatch {
                declared: 999,
                actual: 11
            })
        ));

        // Thumbnail > 16 KiB
        let mut m = build_valid_manifest(payload, 8);
        m.preview_thumbnail_bytes = Some(vec![0u8; MAX_PREVIEW_THUMBNAIL_BYTES + 1]);
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::PreviewThumbnailTooLarge { .. })
        ));
        m.preview_thumbnail_bytes = Some(vec![0u8; MAX_PREVIEW_THUMBNAIL_BYTES]);
        assert_eq!(m.validate_manifest(), Ok(()));

        // Path traversal / invalid rel_path vectors
        for bad_path in [
            "",
            "../secret.txt",
            "a/../b.txt",
            "..",
            "/etc/passwd",
            "a\\b.txt",
            "a\0b.txt",
            "./a.txt",
            "a//b.txt",
            "C:foo.txt",
        ] {
            let mut m = build_valid_manifest(payload, 8);
            m.files[0].rel_path = bad_path.to_string();
            assert!(
                matches!(m.validate_manifest(), Err(DedupError::InvalidRelPath { .. })),
                "expected InvalidRelPath for {bad_path:?}"
            );
        }

        // Zero chunk_size
        let mut m = build_valid_manifest(payload, 8);
        m.files[0].chunk_size = 0;
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::InvalidChunkSize { .. })
        ));

        // Wrong chunk_count
        let mut m = build_valid_manifest(payload, 8);
        m.files[0].chunk_count = 1;
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::ChunkCountMismatch {
                declared: 1,
                expected: 2,
                ..
            })
        ));

        // Uppercase or truncated SHA-256 rejected
        let mut m = build_valid_manifest(payload, 8);
        m.files[0].file_sha256 = m.files[0].file_sha256.to_ascii_uppercase();
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::InvalidSha256Hex {
                chunk_idx: None,
                ..
            })
        ));

        let mut m = build_valid_manifest(payload, 8);
        m.files[0].chunk_sha256_list[0] = "deadbeef".to_string();
        assert!(matches!(
            m.validate_manifest(),
            Err(DedupError::InvalidSha256Hex {
                chunk_idx: Some(0),
                ..
            })
        ));

        // Checked addition overflow on total_size
        let h = sha256_hex(b"");
        let overflow_manifest = ContentManifest {
            manifest_version: 1,
            total_size: 10,
            file_count: 2,
            files: vec![
                ManifestFileEntry {
                    rel_path: "a.bin".to_string(),
                    size: u64::MAX,
                    file_sha256: h.clone(),
                    chunk_size: u32::MAX,
                    chunk_count: (u64::MAX.div_ceil(u64::from(u32::MAX))) as u32,
                    chunk_sha256_list: Vec::new(),
                },
                ManifestFileEntry {
                    rel_path: "b.bin".to_string(),
                    size: 1,
                    file_sha256: h,
                    chunk_size: 1,
                    chunk_count: 1,
                    chunk_sha256_list: vec![sha256_hex(b"x")],
                },
            ],
            preview_thumbnail_bytes: None,
        };
        // Note: first file fails ChunkListLengthMismatch before overflow; test genuine overflow with matching sizes:
        assert!(overflow_manifest.validate_manifest().is_err());

        // Real u64::MAX + 1 overflow when file 1 has size=u64::MAX? Since chunk_count is u32,
        // max representable single-file size with valid chunk_count is u32::MAX * u32::MAX (~1.84e19, < u64::MAX),
        // and two files of size 10_000_000_000_000_000_000 bytes would require ~2.3B chunks.
        // Verify expected_chunks handles u64::MAX without overflow!
        assert_eq!(expected_chunks(0, 65536), 0);
        assert_eq!(expected_chunks(1, 65536), 1);
        assert_eq!(expected_chunks(65536, 65536), 1);
        assert_eq!(expected_chunks(65537, 65536), 2);
        assert_eq!(expected_chunks(u64::MAX, 1), u64::MAX);
    }

    #[test]
    fn watermark_exact_word_shifts_and_u64_max_jump() {
        for shift in [1u64, 63, 64, 65, 127, 128, 191, 192, 255, 256] {
            let mut store = OriginWatermarkStore::new();
            assert_eq!(
                store.check_and_advance("g", "d", 10),
                WatermarkVerdict::Accepted
            );
            assert_eq!(
                store.check_and_advance("g", "d", 10 + shift),
                WatermarkVerdict::Accepted
            );
            let expected = if shift < 256 {
                WatermarkVerdict::Duplicate
            } else {
                WatermarkVerdict::ExpiredReplay
            };
            assert_eq!(
                store.check_and_advance("g", "d", 10),
                expected,
                "failed for shift={shift}"
            );
        }

        // Jump straight to u64::MAX without overflow
        let mut store = OriginWatermarkStore::new();
        assert_eq!(
            store.check_and_advance("g", "d", 1),
            WatermarkVerdict::Accepted
        );
        assert_eq!(
            store.check_and_advance("g", "d", u64::MAX),
            WatermarkVerdict::Accepted
        );
        assert_eq!(
            store.check_and_advance("g", "d", u64::MAX - 255),
            WatermarkVerdict::Accepted
        );
        assert_eq!(
            store.check_and_advance("g", "d", u64::MAX - 256),
            WatermarkVerdict::ExpiredReplay
        );
    }

    #[test]
    fn watermark_restore_enforces_invariants() {
        let mut store = OriginWatermarkStore::new();

        // high_seq == 0 with all-zero bitmap is valid
        let zero_ok = OriginWatermark {
            high_seq: 0,
            seen_bitmap: [0; 4],
        };
        assert_eq!(zero_ok.validate_invariants(), Ok(()));
        assert_eq!(store.restore("g", "d_zero", zero_ok), Ok(()));

        // high_seq == 0 with any non-zero bit is rejected
        let zero_bad = OriginWatermark {
            high_seq: 0,
            seen_bitmap: [1, 0, 0, 0],
        };
        assert_eq!(
            store.restore("g", "d_bad0", zero_bad),
            Err(DedupError::InvalidWatermarkState)
        );
        assert!(store.get("g", "d_bad0").is_none());

        // high_seq > 0 without bit 0 set is rejected
        let missing_high = OriginWatermark {
            high_seq: 10,
            seen_bitmap: [0b10, 0, 0, 0],
        };
        assert_eq!(
            store.restore("g", "d_bad1", missing_high),
            Err(DedupError::InvalidWatermarkState)
        );
        assert!(store.get("g", "d_bad1").is_none());

        // high_seq == 1 with bit 1 set (seq = 0) is rejected
        let seq_zero_bit = OriginWatermark {
            high_seq: 1,
            seen_bitmap: [0b11, 0, 0, 0],
        };
        assert_eq!(
            store.restore("g", "d_bad2", seq_zero_bit),
            Err(DedupError::InvalidWatermarkState)
        );

        // high_seq == 64 with bit 64 set (word 1 bit 0 -> seq = 0) is rejected; bit 63 (seq = 1) is valid
        let boundary_64_bad = OriginWatermark {
            high_seq: 64,
            seen_bitmap: [1, 1, 0, 0],
        };
        assert_eq!(
            boundary_64_bad.validate_invariants(),
            Err(DedupError::InvalidWatermarkState)
        );
        let boundary_64_ok = OriginWatermark {
            high_seq: 64,
            seen_bitmap: [1 | (1u64 << 63), 0, 0, 0],
        };
        assert_eq!(boundary_64_ok.validate_invariants(), Ok(()));

        // high_seq == 255 with bit 255 set (seq = 0) is rejected; high_seq == 256 with bit 255 set (seq = 1) is valid
        let boundary_255_bad = OriginWatermark {
            high_seq: 255,
            seen_bitmap: [1, 0, 0, 1u64 << 63],
        };
        assert_eq!(
            boundary_255_bad.validate_invariants(),
            Err(DedupError::InvalidWatermarkState)
        );
        let boundary_256_ok = OriginWatermark {
            high_seq: 256,
            seen_bitmap: [1, 0, 0, 1u64 << 63],
        };
        assert_eq!(boundary_256_ok.validate_invariants(), Ok(()));
        assert_eq!(store.restore("g", "d_256", boundary_256_ok), Ok(()));
    }

    #[test]
    fn manifest_file_verifier_whole_file_integrity_and_zero_byte() {
        // Multi-chunk valid file assembly
        let payload: Vec<u8> = (0u8..200).collect();
        let manifest = build_valid_manifest(&payload, 64);
        let mut verifier = ManifestFileVerifier::new(&manifest, 0).unwrap();
        verifier.push_chunk(0, &payload[0..64]).unwrap();
        verifier.push_chunk(1, &payload[64..128]).unwrap();
        verifier.push_chunk(2, &payload[128..192]).unwrap();
        verifier.push_chunk(3, &payload[192..200]).unwrap();
        assert_eq!(verifier.next_chunk_idx(), 4);
        assert_eq!(verifier.bytes_verified(), 200);
        assert_eq!(verifier.finish(), Ok(()));

        // Valid chunk hashes that disagree with whole-file file_sha256 MUST fail finish()!
        let mut mismatched = build_valid_manifest(&payload, 64);
        mismatched.files[0].file_sha256 = sha256_hex(b"completely different file");
        assert_eq!(mismatched.validate_manifest(), Ok(()));
        let mut bad_verifier = ManifestFileVerifier::new(&mismatched, 0).unwrap();
        bad_verifier.push_chunk(0, &payload[0..64]).unwrap();
        bad_verifier.push_chunk(1, &payload[64..128]).unwrap();
        bad_verifier.push_chunk(2, &payload[128..192]).unwrap();
        bad_verifier.push_chunk(3, &payload[192..200]).unwrap();
        assert!(matches!(
            bad_verifier.finish(),
            Err(DedupError::FileHashMismatch { file_idx: 0, .. })
        ));

        // Out-of-order chunk push rejected without corrupting verifier state
        let mut ooo = ManifestFileVerifier::new(&manifest, 0).unwrap();
        assert_eq!(
            ooo.push_chunk(1, &payload[64..128]),
            Err(DedupError::OutOfOrderChunk {
                file_idx: 0,
                expected: 0,
                actual: 1,
            })
        );
        // Calling finish() early fails with IncompleteFile
        ooo.push_chunk(0, &payload[0..64]).unwrap();
        assert!(matches!(
            ooo.finish(),
            Err(DedupError::IncompleteFile {
                file_idx: 0,
                expected_chunks: 4,
                verified_chunks: 1,
                expected_bytes: 200,
                verified_bytes: 64,
            })
        ));

        // 0-byte file succeeds when file_sha256 == SHA-256("")
        let empty_manifest = build_valid_manifest(&[], 64);
        let empty_verifier = ManifestFileVerifier::new(&empty_manifest, 0).unwrap();
        assert_eq!(empty_verifier.finish(), Ok(()));

        // 0-byte file fails finish() if file_sha256 != SHA-256("")
        let mut bad_empty = build_valid_manifest(&[], 64);
        bad_empty.files[0].file_sha256 = sha256_hex(b"not empty");
        let bad_empty_verifier = ManifestFileVerifier::new(&bad_empty, 0).unwrap();
        assert!(matches!(
            bad_empty_verifier.finish(),
            Err(DedupError::FileHashMismatch { file_idx: 0, .. })
        ));
    }

    #[test]
    fn manifest_rejects_duplicate_case_colliding_paths_and_dos_limits() {
        let empty_sha = sha256_hex(b"");

        // Exact duplicate and case-colliding rel_path rejected
        let dup_manifest = ContentManifest {
            manifest_version: MANIFEST_VERSION_V1,
            total_size: 0,
            file_count: 2,
            files: vec![
                ManifestFileEntry {
                    rel_path: "Docs/Readme.txt".to_string(),
                    size: 0,
                    file_sha256: empty_sha.clone(),
                    chunk_size: 64,
                    chunk_count: 0,
                    chunk_sha256_list: Vec::new(),
                },
                ManifestFileEntry {
                    rel_path: "docs/readme.txt".to_string(),
                    size: 0,
                    file_sha256: empty_sha.clone(),
                    chunk_size: 64,
                    chunk_count: 0,
                    chunk_sha256_list: Vec::new(),
                },
            ],
            preview_thumbnail_bytes: None,
        };
        assert_eq!(
            dup_manifest.validate_manifest(),
            Err(DedupError::DuplicatePath("docs/readme.txt".to_string()))
        );

        // 1. MAX_MANIFEST_FILES exceeded
        let too_many_files: Vec<ManifestFileEntry> = (0..=MAX_MANIFEST_FILES)
            .map(|i| ManifestFileEntry {
                rel_path: format!("f_{i}.bin"),
                size: 0,
                file_sha256: empty_sha.clone(),
                chunk_size: 64,
                chunk_count: 0,
                chunk_sha256_list: Vec::new(),
            })
            .collect();
        let m_files = ContentManifest {
            manifest_version: MANIFEST_VERSION_V1,
            total_size: 0,
            file_count: too_many_files.len() as u32,
            files: too_many_files,
            preview_thumbnail_bytes: None,
        };
        assert!(matches!(
            m_files.validate_manifest(),
            Err(DedupError::ManifestLimitExceeded(_))
        ));

        // 2. MAX_MANIFEST_CHUNK_SIZE exceeded
        let mut m_chunk_size = build_valid_manifest(b"abc", 64);
        m_chunk_size.files[0].chunk_size = MAX_MANIFEST_CHUNK_SIZE + 1;
        assert!(matches!(
            m_chunk_size.validate_manifest(),
            Err(DedupError::ManifestLimitExceeded(_))
        ));

        // 3. MAX_MANIFEST_CHUNKS_PER_FILE exceeded
        let m_chunks_per_file = ContentManifest {
            manifest_version: MANIFEST_VERSION_V1,
            total_size: u64::from(MAX_MANIFEST_CHUNKS_PER_FILE) + 1,
            file_count: 1,
            files: vec![ManifestFileEntry {
                rel_path: "huge_chunks.bin".to_string(),
                size: u64::from(MAX_MANIFEST_CHUNKS_PER_FILE) + 1,
                file_sha256: empty_sha.clone(),
                chunk_size: 1,
                chunk_count: MAX_MANIFEST_CHUNKS_PER_FILE + 1,
                chunk_sha256_list: Vec::new(),
            }],
            preview_thumbnail_bytes: None,
        };
        assert!(matches!(
            m_chunks_per_file.validate_manifest(),
            Err(DedupError::ManifestLimitExceeded(_))
        ));

        // 4. MAX_MANIFEST_TOTAL_CHUNKS exceeded across multiple valid-per-file entries
        // 3 files x 43_691 chunks = 131_073 > 131_072
        let per_file = 43_691usize;
        let chunk_list = vec![empty_sha.clone(); per_file];
        let m_total_chunks = ContentManifest {
            manifest_version: MANIFEST_VERSION_V1,
            total_size: (per_file as u64) * 3,
            file_count: 3,
            files: (0..3)
                .map(|i| ManifestFileEntry {
                    rel_path: format!("part_{i}.bin"),
                    size: per_file as u64,
                    file_sha256: empty_sha.clone(),
                    chunk_size: 1,
                    chunk_count: per_file as u32,
                    chunk_sha256_list: chunk_list.clone(),
                })
                .collect(),
            preview_thumbnail_bytes: None,
        };
        assert!(matches!(
            m_total_chunks.validate_manifest(),
            Err(DedupError::ManifestLimitExceeded(_))
        ));

        // 5. MAX_MANIFEST_TOTAL_SIZE exceeded
        let m_total_size = ContentManifest {
            manifest_version: MANIFEST_VERSION_V1,
            total_size: MAX_MANIFEST_TOTAL_SIZE + 1,
            file_count: 1,
            files: vec![ManifestFileEntry {
                rel_path: "giant.bin".to_string(),
                size: MAX_MANIFEST_TOTAL_SIZE + 1,
                file_sha256: empty_sha,
                chunk_size: MAX_MANIFEST_CHUNK_SIZE,
                chunk_count: expected_chunks(MAX_MANIFEST_TOTAL_SIZE + 1, MAX_MANIFEST_CHUNK_SIZE)
                    as u32,
                chunk_sha256_list: Vec::new(),
            }],
            preview_thumbnail_bytes: None,
        };
        assert!(matches!(
            m_total_size.validate_manifest(),
            Err(DedupError::ManifestLimitExceeded(_))
        ));
    }
}
