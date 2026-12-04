//! Pure-Rust streaming MurmurHash3 (128-bit x64), streaming file hashing,
//! deterministic `FileInfoTree` construction, and bounded total-size calculation.
//!
//! Bit-for-bit compatible with Kotlin `MurmurHash3.kt`, `CodecsUtils.kt`,
//! `FileInfoTree.kt`, `FileInfoTreeExt.kt`, and `FileUtils.kt`.

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::io::{self, Read};
use std::path::{Path, PathBuf};

/// Seed shared across all NemessixPaste platforms (`CodecsUtils.CROSS_PASTE_SEED`).
pub const CROSS_PASTE_SEED: u32 = 13_043_025;

const C1: u64 = 0x87c3_7b91_1142_53d5;
const C2: u64 = 0x4cf5_ad43_2745_937f;
const N1: u64 = 0x52dc_e729;
const N2: u64 = 0x3849_5ab5;
const HEX_DIGITS: &[u8; 16] = b"0123456789abcdef";
const STREAM_BUFFER_SIZE: usize = 65_536;
const TOTAL_SIZE_MAX_DEPTH: usize = 256;

/// Zero-allocation streaming MurmurHash3 x64 128-bit hasher.
#[derive(Debug, Clone)]
pub struct StreamingMurmurHash3 {
    h1: u64,
    h2: u64,
    total_len: u64,
    buf: [u8; 16],
    buf_len: usize,
}

impl StreamingMurmurHash3 {
    /// Creates a new streaming hasher initialized with `seed`.
    pub fn new(seed: u32) -> Self {
        let s = seed as u64;
        Self {
            h1: s,
            h2: s,
            total_len: 0,
            buf: [0u8; 16],
            buf_len: 0,
        }
    }

    /// Feeds an arbitrary slice of bytes into the hasher without heap allocation.
    pub fn update(&mut self, data: &[u8]) {
        if data.is_empty() {
            return;
        }

        self.total_len = self.total_len.wrapping_add(data.len() as u64);
        let mut offset = 0usize;

        if self.buf_len > 0 {
            let take = (16 - self.buf_len).min(data.len());
            self.buf[self.buf_len..self.buf_len + take].copy_from_slice(&data[..take]);
            self.buf_len += take;
            offset += take;

            if self.buf_len == 16 {
                let block = self.buf;
                self.buf_len = 0;
                self.process_block(&block);
            }
        }

        while data.len() - offset >= 16 {
            let block: &[u8; 16] = data[offset..offset + 16]
                .try_into()
                .expect("16-byte chunk slice");
            self.process_block(block);
            offset += 16;
        }

        let rem = data.len() - offset;
        if rem > 0 {
            self.buf[..rem].copy_from_slice(&data[offset..]);
            self.buf_len = rem;
        }
    }

    /// Finalizes the stream and returns `(h1, h2)`.
    pub fn finish(mut self) -> (u64, u64) {
        if self.buf_len > 0 {
            let mut k1 = 0u64;
            let mut k2 = 0u64;

            if self.buf_len >= 9 {
                for i in 8..self.buf_len {
                    k2 ^= (self.buf[i] as u64) << ((i - 8) * 8);
                }
                self.h2 ^= k2.wrapping_mul(C2).rotate_left(33).wrapping_mul(C1);
            }

            for i in 0..self.buf_len.min(8) {
                k1 ^= (self.buf[i] as u64) << (i * 8);
            }
            self.h1 ^= k1.wrapping_mul(C1).rotate_left(31).wrapping_mul(C2);
        }

        self.h1 ^= self.total_len;
        self.h2 ^= self.total_len;

        self.h1 = self.h1.wrapping_add(self.h2);
        self.h2 = self.h2.wrapping_add(self.h1);

        self.h1 = fmix64(self.h1);
        self.h2 = fmix64(self.h2);

        self.h1 = self.h1.wrapping_add(self.h2);
        self.h2 = self.h2.wrapping_add(self.h1);

        (self.h1, self.h2)
    }

    #[inline]
    fn process_block(&mut self, block: &[u8; 16]) {
        let k1 = u64::from_le_bytes(block[0..8].try_into().expect("8-byte k1 slice"));
        let k2 = u64::from_le_bytes(block[8..16].try_into().expect("8-byte k2 slice"));

        self.h1 ^= k1.wrapping_mul(C1).rotate_left(31).wrapping_mul(C2);
        self.h1 = self
            .h1
            .rotate_left(27)
            .wrapping_add(self.h2)
            .wrapping_mul(5)
            .wrapping_add(N1);

        self.h2 ^= k2.wrapping_mul(C2).rotate_left(33).wrapping_mul(C1);
        self.h2 = self
            .h2
            .rotate_left(31)
            .wrapping_add(self.h1)
            .wrapping_mul(5)
            .wrapping_add(N2);
    }
}

#[inline]
fn fmix64(mut h: u64) -> u64 {
    h ^= h >> 33;
    h = h.wrapping_mul(0xff51_afd7_ed55_8ccd);
    h ^= h >> 33;
    h = h.wrapping_mul(0xc4ce_b9fe_1a85_ec53);
    h ^= h >> 33;
    h
}

/// Encodes `(h1, h2)` as 32 lowercase hex characters in little-endian byte order,
/// matching Kotlin `StringBuilder.appendHex(hash1); appendHex(hash2)`.
pub fn format_murmur128_hex(h1: u64, h2: u64) -> String {
    let mut out = String::with_capacity(32);
    for b in h1.to_le_bytes().into_iter().chain(h2.to_le_bytes()) {
        out.push(HEX_DIGITS[(b >> 4) as usize] as char);
        out.push(HEX_DIGITS[(b & 0x0f) as usize] as char);
    }
    out
}

/// Hashes `bytes` using `CROSS_PASTE_SEED`.
///
/// When `empty_returns_empty` is `true`, an empty slice returns `""` (matching
/// `CodecsUtils.hash`). When `false`, even an empty slice is hashed via MurmurHash3
/// (matching `FileUtils.getFileHash`).
pub fn hash_bytes_nemessix(bytes: &[u8], empty_returns_empty: bool) -> String {
    if bytes.is_empty() && empty_returns_empty {
        return String::new();
    }
    let mut hasher = StreamingMurmurHash3::new(CROSS_PASTE_SEED);
    hasher.update(bytes);
    let (h1, h2) = hasher.finish();
    format_murmur128_hex(h1, h2)
}

/// Concatenates raw UTF-8 bytes of `items` with no separator and returns their
/// NemessixPaste MurmurHash3 hex digest (matching `CodecsUtils.hashByArray`).
///
/// Returns `""` when `items` is empty or the combined UTF-8 byte length is 0.
pub fn hash_strings_concat(items: &[&str]) -> String {
    if items.is_empty() {
        return String::new();
    }
    let mut hasher = StreamingMurmurHash3::new(CROSS_PASTE_SEED);
    let mut total_bytes = 0usize;
    for item in items {
        let bytes = item.as_bytes();
        total_bytes = total_bytes.saturating_add(bytes.len());
        hasher.update(bytes);
    }
    if total_bytes == 0 {
        return String::new();
    }
    let (h1, h2) = hasher.finish();
    format_murmur128_hex(h1, h2)
}

/// Result of streaming file hash calculation.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct FileHashResult {
    pub hash: String,
    pub size_bytes: u64,
}

/// Streams a file through `StreamingMurmurHash3` using a 64 KiB heap buffer.
pub fn hash_file_streaming(path: &Path, empty_returns_empty: bool) -> Result<FileHashResult, String> {
    let mut file =
        File::open(path).map_err(|e| format!("failed to open file '{}': {e}", path.display()))?;
    let mut hasher = StreamingMurmurHash3::new(CROSS_PASTE_SEED);
    let mut buf = vec![0u8; STREAM_BUFFER_SIZE];
    let mut size_bytes = 0u64;

    loop {
        match file.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                size_bytes = size_bytes.saturating_add(n as u64);
                hasher.update(&buf[..n]);
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => {
                return Err(format!("failed to read file '{}': {e}", path.display()));
            }
        }
    }

    let hash = if size_bytes == 0 && empty_returns_empty {
        String::new()
    } else {
        let (h1, h2) = hasher.finish();
        format_murmur128_hex(h1, h2)
    };

    Ok(FileHashResult { hash, size_bytes })
}

/// Rust mirror of Kotlin `@Serializable sealed interface FileInfoTree`.
///
/// Serializes with `"type": "dir"` / `"type": "file"` discriminator and keeps
/// directory children deterministically sorted via `BTreeMap`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "type")]
pub enum RustFileInfoTree {
    #[serde(rename = "dir")]
    Dir {
        tree: BTreeMap<String, RustFileInfoTree>,
        size: i64,
        hash: String,
    },
    #[serde(rename = "file")]
    File { size: i64, hash: String },
}

impl RustFileInfoTree {
    /// Returns the total byte size of this file or directory tree.
    pub fn size(&self) -> i64 {
        match self {
            RustFileInfoTree::Dir { size, .. } | RustFileInfoTree::File { size, .. } => *size,
        }
    }

    /// Returns the NemessixPaste content hash of this node.
    pub fn hash(&self) -> &str {
        match self {
            RustFileInfoTree::Dir { hash, .. } | RustFileInfoTree::File { hash, .. } => hash,
        }
    }
}

fn default_true() -> bool {
    true
}

fn default_max_depth() -> usize {
    64
}

fn default_max_entries() -> usize {
    200_000
}

/// Parameters for building a `RustFileInfoTree` from a filesystem path.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FileInfoTreeRequest {
    pub path: String,
    #[serde(default = "default_true")]
    pub empty_dir_hash_name: bool,
    #[serde(default)]
    pub empty_file_empty_hash: bool,
    #[serde(default)]
    pub unreadable_fallback_name_size: bool,
    #[serde(default = "default_max_depth")]
    pub max_depth: usize,
    #[serde(default = "default_max_entries")]
    pub max_entries: usize,
    #[serde(default)]
    pub follow_symlinks: bool,
}

/// Builds a `RustFileInfoTree` for a file or directory with cycle, depth, and entry guards.
pub fn build_file_info_tree(req: &FileInfoTreeRequest) -> Result<RustFileInfoTree, String> {
    if req.path.is_empty() {
        return Err("path must not be empty".to_string());
    }

    let root = Path::new(&req.path);
    // Resolve the root via `fs::metadata` so symlinked temp roots (e.g. macOS `/var` -> `/private/var`) work.
    let root_meta = fs::metadata(root)
        .map_err(|e| format!("failed to read metadata for '{}': {e}", root.display()))?;

    let mut entry_count = 0usize;
    let mut ancestors = HashSet::new();
    build_tree_node(root, &root_meta, req, 0, &mut entry_count, &mut ancestors)
}

fn build_tree_node(
    path: &Path,
    meta: &fs::Metadata,
    req: &FileInfoTreeRequest,
    depth: usize,
    entry_count: &mut usize,
    ancestors: &mut HashSet<PathBuf>,
) -> Result<RustFileInfoTree, String> {
    *entry_count += 1;
    if *entry_count > req.max_entries {
        return Err(format!(
            "max entry count ({}) exceeded at '{}'",
            req.max_entries,
            path.display()
        ));
    }

    if meta.is_dir() {
        if depth > req.max_depth {
            return Err(format!(
                "max directory depth ({}) exceeded at '{}'",
                req.max_depth,
                path.display()
            ));
        }

        let canon = fs::canonicalize(path).ok();
        let inserted = match canon {
            Some(ref c) => ancestors.insert(c.clone()),
            None => false,
        };

        let result = build_dir_children(path, req, depth, entry_count, ancestors);

        if inserted {
            if let Some(ref c) = canon {
                ancestors.remove(c);
            }
        }

        result
    } else if meta.is_file() {
        let name = path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default();
        build_single_file_node(path, &name, meta, req)
    } else {
        Err(format!("unsupported file type at '{}'", path.display()))
    }
}

fn build_dir_children(
    dir_path: &Path,
    req: &FileInfoTreeRequest,
    depth: usize,
    entry_count: &mut usize,
    ancestors: &mut HashSet<PathBuf>,
) -> Result<RustFileInfoTree, String> {
    let read_dir = fs::read_dir(dir_path)
        .map_err(|e| format!("failed to list directory '{}': {e}", dir_path.display()))?;

    let mut entries: Vec<(String, PathBuf)> = Vec::new();
    for entry_res in read_dir {
        let entry = entry_res.map_err(|e| {
            format!(
                "failed to read directory entry in '{}': {e}",
                dir_path.display()
            )
        })?;
        let name = entry.file_name().to_string_lossy().into_owned();
        entries.push((name, entry.path()));
    }
    entries.sort_by(|a, b| a.0.cmp(&b.0));

    let mut tree: BTreeMap<String, RustFileInfoTree> = BTreeMap::new();
    let mut total_size: i64 = 0;

    for (name, child_path) in entries {
        let lmeta = match fs::symlink_metadata(&child_path) {
            Ok(m) => m,
            Err(e) => {
                if req.unreadable_fallback_name_size {
                    continue;
                }
                return Err(format!(
                    "failed to stat entry '{}': {e}",
                    child_path.display()
                ));
            }
        };

        let effective_meta = if lmeta.file_type().is_symlink() {
            if !req.follow_symlinks {
                continue;
            }
            match fs::metadata(&child_path) {
                Ok(m) => m,
                Err(_) => continue,
            }
        } else {
            lmeta
        };

        if effective_meta.is_dir() {
            if depth + 1 > req.max_depth {
                return Err(format!(
                    "max directory depth ({}) exceeded at '{}'",
                    req.max_depth,
                    child_path.display()
                ));
            }
            if let Ok(child_canon) = fs::canonicalize(&child_path) {
                if ancestors.contains(&child_canon) {
                    continue;
                }
            }
            let child_node = build_tree_node(
                &child_path,
                &effective_meta,
                req,
                depth + 1,
                entry_count,
                ancestors,
            )?;
            total_size = total_size.saturating_add(child_node.size());
            tree.insert(name, child_node);
        } else if effective_meta.is_file() {
            *entry_count += 1;
            if *entry_count > req.max_entries {
                return Err(format!(
                    "max entry count ({}) exceeded at '{}'",
                    req.max_entries,
                    child_path.display()
                ));
            }
            let child_node = build_single_file_node(&child_path, &name, &effective_meta, req)?;
            total_size = total_size.saturating_add(child_node.size());
            tree.insert(name, child_node);
        }
    }

    let hash = if tree.is_empty() {
        if req.empty_dir_hash_name {
            let dir_name = dir_path
                .file_name()
                .map(|n| n.to_string_lossy())
                .unwrap_or_default();
            hash_bytes_nemessix(dir_name.as_bytes(), true)
        } else {
            String::new()
        }
    } else {
        let child_hashes: Vec<&str> = tree.values().map(RustFileInfoTree::hash).collect();
        hash_strings_concat(&child_hashes)
    };

    Ok(RustFileInfoTree::Dir {
        tree,
        size: total_size,
        hash,
    })
}

fn build_single_file_node(
    path: &Path,
    name: &str,
    meta: &fs::Metadata,
    req: &FileInfoTreeRequest,
) -> Result<RustFileInfoTree, String> {
    match hash_file_streaming(path, req.empty_file_empty_hash) {
        Ok(res) => Ok(RustFileInfoTree::File {
            size: i64::try_from(res.size_bytes).unwrap_or(i64::MAX),
            hash: res.hash,
        }),
        Err(err) => {
            if req.unreadable_fallback_name_size {
                let size = i64::try_from(meta.len()).unwrap_or(i64::MAX);
                Ok(RustFileInfoTree::File {
                    size,
                    hash: format!("{name}:{size}"),
                })
            } else {
                Err(err)
            }
        }
    }
}

/// Request payload for `calculate_total_size_with_limit`.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TotalSizeRequest {
    pub paths: Vec<String>,
    pub limit: i64,
}

enum WalkFrame {
    Visit { path: PathBuf, depth: usize },
    LeaveDir(PathBuf),
}

/// Iteratively calculates total file size across `req.paths`, stopping immediately
/// once `total > req.limit` (strict inequality). Missing or unreadable entries are skipped,
/// and symlink directory cycles are guarded via canonical ancestor tracking.
pub fn calculate_total_size_with_limit(req: &TotalSizeRequest) -> i64 {
    let mut total: i64 = 0;
    if total > req.limit {
        return total;
    }

    let mut ancestors: HashSet<PathBuf> = HashSet::new();
    let mut stack: Vec<WalkFrame> = Vec::with_capacity(req.paths.len());

    for raw in req.paths.iter().rev() {
        if !raw.is_empty() {
            stack.push(WalkFrame::Visit {
                path: PathBuf::from(raw),
                depth: 0,
            });
        }
    }

    while let Some(frame) = stack.pop() {
        if total > req.limit {
            break;
        }

        match frame {
            WalkFrame::LeaveDir(canon) => {
                ancestors.remove(&canon);
            }
            WalkFrame::Visit { path, depth } => {
                let Ok(meta) = fs::metadata(&path) else {
                    continue;
                };

                if meta.is_dir() {
                    if depth >= TOTAL_SIZE_MAX_DEPTH {
                        continue;
                    }
                    if let Ok(canon) = fs::canonicalize(&path) {
                        if !ancestors.insert(canon.clone()) {
                            continue;
                        }
                        stack.push(WalkFrame::LeaveDir(canon));
                    }

                    let Ok(read_dir) = fs::read_dir(&path) else {
                        continue;
                    };
                    for entry in read_dir.flatten() {
                        stack.push(WalkFrame::Visit {
                            path: entry.path(),
                            depth: depth + 1,
                        });
                    }
                } else if meta.is_file() {
                    let size = i64::try_from(meta.len()).unwrap_or(i64::MAX);
                    total = total.saturating_add(size);
                    if total > req.limit {
                        break;
                    }
                }
            }
        }
    }

    total
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    static TEST_COUNTER: AtomicU64 = AtomicU64::new(0);

    struct TempDirGuard {
        path: PathBuf,
    }

    impl TempDirGuard {
        fn new(label: &str) -> Self {
            let seq = TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "nemessix_fs_hash_test_{}_{}_{}",
                std::process::id(),
                seq,
                label
            ));
            let _ = fs::remove_dir_all(&path);
            fs::create_dir_all(&path).expect("create temp test dir");
            Self { path }
        }
    }

    impl Drop for TempDirGuard {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    #[test]
    fn test_vector_matches_kotlin_codecs_utils() {
        assert_eq!(
            hash_bytes_nemessix(b"test", true),
            "2e9715792ae84f8c71471d75ace36b46"
        );
        assert_eq!(
            hash_bytes_nemessix(b"test", false),
            "2e9715792ae84f8c71471d75ace36b46"
        );
        assert_eq!(
            hash_strings_concat(&["test"]),
            "2e9715792ae84f8c71471d75ace36b46"
        );
        assert_eq!(
            hash_strings_concat(&["te", "st"]),
            "2e9715792ae84f8c71471d75ace36b46"
        );
        assert_eq!(hash_strings_concat(&[]), "");
        assert_eq!(hash_strings_concat(&["", ""]), "");
    }

    #[test]
    fn test_streaming_matches_oneshot_across_all_sizes() {
        let chunk_sizes = [1usize, 2, 3, 5, 7, 15, 16, 17, 31, 64];
        for len in 0..=129usize {
            let data: Vec<u8> = (0..len)
                .map(|i| ((i as u32).wrapping_mul(37).wrapping_add(11)) as u8)
                .collect();

            let mut oneshot = StreamingMurmurHash3::new(CROSS_PASTE_SEED);
            oneshot.update(&data);
            let expected = oneshot.finish();
            let expected_hex = format_murmur128_hex(expected.0, expected.1);

            for &chunk in &chunk_sizes {
                let mut streamed = StreamingMurmurHash3::new(CROSS_PASTE_SEED);
                for slice in data.chunks(chunk) {
                    streamed.update(slice);
                }
                let actual = streamed.finish();
                assert_eq!(
                    actual, expected,
                    "tuple mismatch for len={len}, chunk={chunk}"
                );
                assert_eq!(
                    format_murmur128_hex(actual.0, actual.1),
                    expected_hex,
                    "hex mismatch for len={len}, chunk={chunk}"
                );
            }
        }
    }

    #[test]
    fn test_zero_byte_file_both_modes() {
        let dir = TempDirGuard::new("zero_byte");
        let file_path = dir.path.join("empty.bin");
        fs::write(&file_path, b"").expect("write empty file");

        let empty_mode = hash_file_streaming(&file_path, true).expect("hash empty true");
        assert_eq!(empty_mode.size_bytes, 0);
        assert_eq!(empty_mode.hash, "");

        let hash_mode = hash_file_streaming(&file_path, false).expect("hash empty false");
        assert_eq!(hash_mode.size_bytes, 0);
        assert_eq!(hash_mode.hash, hash_bytes_nemessix(b"", false));
        assert_eq!(hash_mode.hash, "6f6c03cdf5a6bf187fe5044e66076bc5");
        assert_eq!(hash_mode.hash.len(), 32);
    }

    #[test]
    fn test_empty_dir_both_modes() {
        let root = TempDirGuard::new("empty_dir");
        let empty_sub = root.path.join("empty_folder");
        fs::create_dir_all(&empty_sub).expect("create empty subdir");

        let with_name_req = FileInfoTreeRequest {
            path: empty_sub.to_string_lossy().into_owned(),
            empty_dir_hash_name: true,
            empty_file_empty_hash: false,
            unreadable_fallback_name_size: false,
            max_depth: 64,
            max_entries: 200_000,
            follow_symlinks: false,
        };
        let tree_with_name = build_file_info_tree(&with_name_req).expect("empty dir with name");
        assert_eq!(
            tree_with_name,
            RustFileInfoTree::Dir {
                tree: BTreeMap::new(),
                size: 0,
                hash: hash_bytes_nemessix(b"empty_folder", true),
            }
        );

        let without_name_req = FileInfoTreeRequest {
            empty_dir_hash_name: false,
            ..with_name_req
        };
        let tree_without_name =
            build_file_info_tree(&without_name_req).expect("empty dir without name");
        assert_eq!(
            tree_without_name,
            RustFileInfoTree::Dir {
                tree: BTreeMap::new(),
                size: 0,
                hash: String::new(),
            }
        );
    }

    #[test]
    fn test_nested_directory_hash_parity_and_json_format() {
        let root = TempDirGuard::new("nested");
        let sub = root.path.join("sub");
        fs::create_dir_all(&sub).expect("create subdir");

        fs::write(root.path.join("b.txt"), b"hello").expect("write b.txt");
        fs::write(root.path.join("a.txt"), b"test").expect("write a.txt");
        fs::write(sub.join("c.txt"), b"world").expect("write c.txt");

        let req = FileInfoTreeRequest {
            path: root.path.to_string_lossy().into_owned(),
            empty_dir_hash_name: true,
            empty_file_empty_hash: false,
            unreadable_fallback_name_size: false,
            max_depth: 64,
            max_entries: 200_000,
            follow_symlinks: false,
        };

        let result = build_file_info_tree(&req).expect("build nested tree");

        let hash_a = hash_bytes_nemessix(b"test", false);
        let hash_b = hash_bytes_nemessix(b"hello", false);
        let hash_c = hash_bytes_nemessix(b"world", false);
        let hash_sub = hash_strings_concat(&[hash_c.as_str()]);
        let expected_root_hash =
            hash_strings_concat(&[hash_a.as_str(), hash_b.as_str(), hash_sub.as_str()]);

        assert_eq!(result.size(), 14);
        assert_eq!(result.hash(), expected_root_hash);

        let json = serde_json::to_value(&result).expect("serialize tree");
        assert_eq!(json["type"], "dir");
        assert_eq!(json["size"], 14);
        assert_eq!(json["hash"], expected_root_hash);
        assert_eq!(json["tree"]["a.txt"]["type"], "file");
        assert_eq!(json["tree"]["a.txt"]["hash"], "2e9715792ae84f8c71471d75ace36b46");
        assert_eq!(json["tree"]["sub"]["type"], "dir");
        assert_eq!(json["tree"]["sub"]["tree"]["c.txt"]["type"], "file");
        assert_eq!(json["tree"]["sub"]["tree"]["c.txt"]["size"], 5);
    }

    #[test]
    fn test_calculate_total_size_with_limit_early_exit() {
        let root = TempDirGuard::new("total_size");
        let sub = root.path.join("sub");
        fs::create_dir_all(&sub).expect("create sub");

        let f1 = root.path.join("f1.bin");
        let f2 = root.path.join("f2.bin");
        let f3 = sub.join("f3.bin");
        let f4 = sub.join("f4.bin");
        fs::write(&f1, vec![1u8; 100]).expect("write f1");
        fs::write(&f2, vec![2u8; 100]).expect("write f2");
        fs::write(&f3, vec![3u8; 100]).expect("write f3");
        fs::write(&f4, vec![4u8; 100]).expect("write f4");

        // Early exit strictly above limit=150 across explicit paths (100 + 100 = 200 > 150, stops before sub).
        let early = calculate_total_size_with_limit(&TotalSizeRequest {
            paths: vec![
                f1.to_string_lossy().into_owned(),
                root.path.join("missing.bin").to_string_lossy().into_owned(),
                f2.to_string_lossy().into_owned(),
                sub.to_string_lossy().into_owned(),
            ],
            limit: 150,
        });
        assert_eq!(early, 200);

        // Exact boundary (total == limit) does NOT stop early; walks all 400 bytes.
        let full = calculate_total_size_with_limit(&TotalSizeRequest {
            paths: vec![root.path.to_string_lossy().into_owned()],
            limit: 400,
        });
        assert_eq!(full, 400);

        // Directory walk early exit: stops strictly above 250 (at 300, never reaches 400).
        let dir_early = calculate_total_size_with_limit(&TotalSizeRequest {
            paths: vec![root.path.to_string_lossy().into_owned()],
            limit: 250,
        });
        assert_eq!(dir_early, 300);
    }
}
