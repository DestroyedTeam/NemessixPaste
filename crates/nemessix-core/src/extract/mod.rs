//! Unified cross-platform sub-item extraction & synthesis for `flat-rtfd`, RTF `\pict`, and HTML.

pub mod charset;
pub mod flat_rtfd;
pub mod html_assets;
pub mod html_stream;
pub mod rtf_pict;
pub mod rtf_stream;

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum SubItemKind {
    Image,
    Video,
    Audio,
    Document,
    Directory,
    Link,
    TextSnippet,
    Other,
}

/// Sanitize an untrusted attachment filename against path traversal (`/`, `\`, `..`, NUL).
pub fn sanitize_filename(raw: &str, fallback: &str) -> String {
    let base = raw
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or("")
        .trim()
        .trim_matches('.');
    let cleaned: String = base
        .chars()
        .filter(|&c| c != '\0' && !c.is_control() && !matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|'))
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        fallback.to_string()
    } else {
        trimmed.to_string()
    }
}

/// Sniff `(mime, extension)` from leading magic bytes when declared MIME/extension is missing.
pub fn sniff_magic(bytes: &[u8]) -> Option<(&'static str, &'static str)> {
    if bytes.len() >= 8 && &bytes[0..8] == b"\x89PNG\r\n\x1a\n" {
        return Some(("image/png", "png"));
    }
    if bytes.len() >= 3 && &bytes[0..3] == b"\xFF\xD8\xFF" {
        return Some(("image/jpeg", "jpg"));
    }
    if bytes.len() >= 6 && (&bytes[0..6] == b"GIF87a" || &bytes[0..6] == b"GIF89a") {
        return Some(("image/gif", "gif"));
    }
    if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Some(("image/webp", "webp"));
    }
    if bytes.len() >= 2 && &bytes[0..2] == b"BM" {
        return Some(("image/bmp", "bmp"));
    }
    if bytes.len() >= 4 && (&bytes[0..4] == b"II*\x00" || &bytes[0..4] == b"MM\x00*") {
        return Some(("image/tiff", "tiff"));
    }
    if bytes.len() >= 5 && &bytes[0..5] == b"%PDF-" {
        return Some(("application/pdf", "pdf"));
    }
    if bytes.len() >= 12 && &bytes[4..8] == b"ftyp" {
        return Some(("video/mp4", "mp4"));
    }
    if let Ok(s) = std::str::from_utf8(&bytes[..bytes.len().min(256)]) {
        let trimmed = s.trim_start();
        if trimmed.starts_with("<svg") || (trimmed.starts_with("<?xml") && trimmed.contains("<svg")) {
            return Some(("image/svg+xml", "svg"));
        }
    }
    None
}

pub fn infer_kind_from_mime_or_ext(mime: Option<&str>, name: &str) -> SubItemKind {
    if let Some(m) = mime {
        let low = m.to_ascii_lowercase();
        if low.starts_with("image/") {
            return SubItemKind::Image;
        }
        if low.starts_with("video/") {
            return SubItemKind::Video;
        }
        if low.starts_with("audio/") {
            return SubItemKind::Audio;
        }
        if low == "application/pdf" || low.contains("rtf") || low.contains("document") || low.starts_with("text/") {
            return SubItemKind::Document;
        }
    }
    let ext = name
        .rsplit('.')
        .next()
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    match ext.as_str() {
        "png" | "jpg" | "jpeg" | "gif" | "webp" | "bmp" | "svg" | "tiff" | "tif" | "heic" | "ico" | "avif" => {
            SubItemKind::Image
        }
        "mp4" | "mov" | "mkv" | "webm" | "avi" | "m4v" => SubItemKind::Video,
        "mp3" | "wav" | "m4a" | "flac" | "ogg" | "aac" => SubItemKind::Audio,
        "pdf" | "doc" | "docx" | "rtf" | "txt" | "md" | "html" | "xlsx" | "pptx" | "csv" => {
            SubItemKind::Document
        }
        _ => SubItemKind::Other,
    }
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    let digest = hasher.finalize();
    let mut hex = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write;
        let _ = write!(&mut hex, "{:02x}", b);
    }
    hex
}
