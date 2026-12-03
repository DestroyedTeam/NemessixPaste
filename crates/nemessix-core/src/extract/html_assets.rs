//! HTML asset extraction & safe cross-app projection (`data:`, inline `<svg>`, safe `file://`,
//! and explicit-only `https://` listing with zero background network fetches).

use base64::Engine as _;
use once_cell::sync::Lazy;
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

use super::{sanitize_filename, sha256_hex, sniff_magic};

const MAX_DATA_URI_BYTES: usize = 32 * 1024 * 1024;

static RE_IMG_SRC: Lazy<Regex> =
    Lazy::new(|| Regex::new(r#"(?is)<img\b[^>]*?\bsrc\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))[^>]*>"#).unwrap());

static RE_A_HREF: Lazy<Regex> =
    Lazy::new(|| Regex::new(r#"(?is)<a\b[^>]*?\bhref\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))[^>]*>(.*?)</a>"#).unwrap());

static RE_INLINE_SVG: Lazy<Regex> =
    Lazy::new(|| Regex::new(r#"(?is)<svg\b[^>]*>.*?</svg>"#).unwrap());

static RE_STRIP_TAGS: Lazy<Regex> = Lazy::new(|| Regex::new(r#"(?is)<[^>]+>"#).unwrap());

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum HtmlAssetSource {
    DataUri,
    InlineSvg,
    LocalFile,
    RemoteUrl,
    Hyperlink,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HtmlExtractedAsset {
    pub id: String,
    pub source: HtmlAssetSource,
    pub display_name: String,
    pub mime_type: Option<String>,
    pub size_bytes: Option<usize>,
    pub sha256: Option<String>,
    /// Populated for `DataUri` and `InlineSvg`.
    pub data_base64: Option<String>,
    /// Populated for `LocalFile` (sanitized local filesystem path; UNC paths rejected).
    pub local_path: Option<String>,
    /// Populated for `RemoteUrl` and `Hyperlink`.
    pub remote_url: Option<String>,
    pub anchor_text: Option<String>,
}

/// Decode RFC 2397 `data:[<mime>][;base64],<payload>`.
pub fn decode_data_uri(uri: &str) -> Option<(String, Vec<u8>)> {
    let rest = uri.strip_prefix("data:").or_else(|| uri.strip_prefix("DATA:"))?;
    let (meta, payload) = rest.split_once(',')?;
    let is_base64 = meta
        .split(';')
        .any(|part| part.trim().eq_ignore_ascii_case("base64"));
    let declared_mime = meta
        .split(';')
        .next()
        .map(str::trim)
        .filter(|s| !s.is_empty() && s.contains('/'))
        .unwrap_or("application/octet-stream");

    let bytes = if is_base64 {
        let compact: String = payload.chars().filter(|c| !c.is_ascii_whitespace()).collect();
        if compact.len() > (MAX_DATA_URI_BYTES * 4) / 3 + 16 {
            return None;
        }
        base64::engine::general_purpose::STANDARD
            .decode(compact.as_bytes())
            .ok()?
    } else {
        let decoded = percent_decode(payload);
        if decoded.len() > MAX_DATA_URI_BYTES {
            return None;
        }
        decoded
    };

    if bytes.len() > MAX_DATA_URI_BYTES {
        return None;
    }

    let final_mime = if declared_mime == "application/octet-stream" {
        sniff_magic(&bytes)
            .map(|(m, _)| m.to_string())
            .unwrap_or_else(|| declared_mime.to_string())
    } else {
        declared_mime.to_string()
    };
    Some((final_mime, bytes))
}

fn percent_decode(input: &str) -> Vec<u8> {
    let b = input.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let (Some(h), Some(l)) = (from_hex(b[i + 1]), from_hex(b[i + 2])) {
                out.push((h << 4) | l);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    out
}

fn from_hex(c: u8) -> Option<u8> {
    match c {
        b'0'..=b'9' => Some(c - b'0'),
        b'a'..=b'f' => Some(c - b'a' + 10),
        b'A'..=b'F' => Some(c - b'A' + 10),
        _ => None,
    }
}

/// Safely parse a `file://` URI into a local path while strictly rejecting Windows UNC
/// network hosts (`file://server/share/...`, `file:////server/share/...`, `file:///\\server\share`,
/// percent-encoded backslashes/slashes, etc.) to prevent SMB NTLM credential leaks!
pub fn parse_safe_file_uri(uri: &str) -> Option<String> {
    let low = uri.to_ascii_lowercase();
    let raw_path = if low.starts_with("file://") {
        let after = &uri[7..];
        let clean = after.split(['?', '#']).next().unwrap_or("");
        if let Some(rest) = clean.strip_prefix('/') {
            // Reject quadruple-slash (`file:////server/share`) and backslash UNC (`file:///\\server\share`)
            if rest.starts_with('/') || rest.starts_with('\\') {
                return None;
            }
            // `file:///...` -> local path
            format!("/{rest}")
        } else if clean.to_ascii_lowercase().starts_with("localhost/") {
            let rest = &clean[10..];
            if rest.starts_with('/') || rest.starts_with('\\') {
                return None;
            }
            format!("/{rest}")
        } else {
            // Non-empty non-localhost authority (UNC/remote host) -> REJECT!
            return None;
        }
    } else if low.starts_with("file:/") {
        // RFC 8089 / Java URI local path with omitted empty authority (`file:/path/to/file`)
        let after = &uri[5..];
        let clean = after.split(['?', '#']).next().unwrap_or("");
        if clean.starts_with("//") || clean.starts_with("/\\") {
            return None;
        }
        clean.to_string()
    } else {
        return None;
    };

    let decoded = String::from_utf8(percent_decode(&raw_path)).ok()?;
    if decoded.contains('\0') {
        return None;
    }
    // Reject decoded UNC / network prefixes (`//host`, `\\host`, `/\host`, `\/host`)
    if decoded.starts_with("//")
        || decoded.starts_with("\\\\")
        || decoded.starts_with("/\\")
        || decoded.starts_with("\\/")
    {
        return None;
    }
    // Also reject percent-encoded double slash/backslash right after leading `/` (`/\\host` -> `/\...` covered above; catch `/%2f` etc.)
    if let Some(after_slash) = decoded.strip_prefix('/') {
        if after_slash.starts_with('/') || after_slash.starts_with('\\') {
            return None;
        }
    }
    // Windows drive URI `/C:/Users/...` -> `C:/Users/...`
    let bytes = decoded.as_bytes();
    if bytes.len() >= 3 && bytes[0] == b'/' && bytes[1].is_ascii_alphabetic() && bytes[2] == b':' {
        Some(decoded[1..].to_string())
    } else {
        Some(decoded)
    }
}

fn ext_from_mime(mime: &str) -> &'static str {
    match mime.to_ascii_lowercase().as_str() {
        "image/png" => "png",
        "image/jpeg" | "image/jpg" => "jpg",
        "image/gif" => "gif",
        "image/webp" => "webp",
        "image/svg+xml" => "svg",
        "image/bmp" => "bmp",
        "image/tiff" => "tiff",
        "image/avif" => "avif",
        _ => "bin",
    }
}

/// Extract optional `SourceURL:` header from a Windows `CF_HTML` envelope (`Version:0.9` or `Version:1.0`).
fn extract_cf_html_source_url(html: &str) -> Option<&str> {
    for line in html.lines().take(12) {
        let trimmed = line.trim();
        if let Some(rest) = trimmed.strip_prefix("SourceURL:") {
            let url = rest.trim();
            if !url.is_empty() {
                return Some(url);
            }
        }
        if trimmed.starts_with('<') {
            break;
        }
    }
    None
}

/// Safely resolve a relative `<img src="sample.png">` against a local `file://` `SourceURL:`
/// from a Windows `CF_HTML` clipboard envelope, rejecting path traversal (`..`) and UNC hosts.
fn resolve_relative_local_src(src: &str, source_url: &str) -> Option<String> {
    if src.contains("://") || src.starts_with("data:") || src.starts_with("//") {
        return None;
    }
    let clean_rel = src.split(['?', '#']).next()?.trim();
    if clean_rel.is_empty()
        || clean_rel.starts_with('/')
        || clean_rel.starts_with('\\')
        || clean_rel.contains("..")
    {
        return None;
    }
    let base_local = parse_safe_file_uri(source_url)?;
    let dir_end = base_local.rfind(['/', '\\'])?;
    let base_dir = &base_local[..dir_end];
    let sep = if base_local.contains('\\') && !base_local.contains('/') {
        '\\'
    } else {
        '/'
    };
    let decoded_rel = String::from_utf8(percent_decode(clean_rel)).ok()?;
    if decoded_rel.contains('\0') || decoded_rel.contains("..") {
        return None;
    }
    Some(format!("{base_dir}{sep}{decoded_rel}"))
}

/// Extract embedded `data:` images, inline `<svg>`, safe `file://` image refs (including relative
/// paths resolved against `CF_HTML` `SourceURL:`), remote `https://` image refs, and `<a href>`
/// links from an HTML snippet (zero network calls!).
pub fn extract_html_assets(html: &str) -> Vec<HtmlExtractedAsset> {
    let mut out: Vec<HtmlExtractedAsset> = Vec::new();
    let b64 = base64::engine::general_purpose::STANDARD;
    let source_url = extract_cf_html_source_url(html);

    // 1. `<img src="...">`
    for cap in RE_IMG_SRC.captures_iter(html) {
        let src = cap
            .get(1)
            .or_else(|| cap.get(2))
            .or_else(|| cap.get(3))
            .map(|m| m.as_str().trim())
            .unwrap_or("");
        if src.is_empty() {
            continue;
        }
        let idx = out.len() + 1;
        let low = src.to_ascii_lowercase();
        if low.starts_with("data:") {
            if let Some((mime, bytes)) = decode_data_uri(src) {
                let ext = sniff_magic(&bytes)
                    .map(|(_, e)| e)
                    .unwrap_or_else(|| ext_from_mime(&mime));
                let hash = sha256_hex(&bytes);
                out.push(HtmlExtractedAsset {
                    id: format!("html-data-{}-{}", idx, &hash[..12]),
                    source: HtmlAssetSource::DataUri,
                    display_name: format!("image-{idx}.{ext}"),
                    mime_type: Some(mime),
                    size_bytes: Some(bytes.len()),
                    sha256: Some(hash),
                    data_base64: Some(b64.encode(&bytes)),
                    local_path: None,
                    remote_url: None,
                    anchor_text: None,
                });
            }
        } else if low.starts_with("file://") || low.starts_with("file:/") {
            if let Some(local) = parse_safe_file_uri(src) {
                let fname = sanitize_filename(&local, &format!("image-{idx}.png"));
                out.push(HtmlExtractedAsset {
                    id: format!("html-file-{idx}"),
                    source: HtmlAssetSource::LocalFile,
                    display_name: fname,
                    mime_type: None,
                    size_bytes: None,
                    sha256: None,
                    data_base64: None,
                    local_path: Some(local),
                    remote_url: None,
                    anchor_text: None,
                });
            }
        } else if low.starts_with("http://") || low.starts_with("https://") {
            let fname = sanitize_filename(
                src.split(['?', '#']).next().unwrap_or(""),
                &format!("remote-image-{idx}.png"),
            );
            out.push(HtmlExtractedAsset {
                id: format!("html-remote-{idx}"),
                source: HtmlAssetSource::RemoteUrl,
                display_name: fname,
                mime_type: None,
                size_bytes: None,
                sha256: None,
                data_base64: None,
                local_path: None,
                remote_url: Some(src.to_string()),
                anchor_text: None,
            });
        } else if let Some(base) = source_url {
            if let Some(local) = resolve_relative_local_src(src, base) {
                let fname = sanitize_filename(&local, &format!("image-{idx}.png"));
                out.push(HtmlExtractedAsset {
                    id: format!("html-file-{idx}"),
                    source: HtmlAssetSource::LocalFile,
                    display_name: fname,
                    mime_type: None,
                    size_bytes: None,
                    sha256: None,
                    data_base64: None,
                    local_path: Some(local),
                    remote_url: None,
                    anchor_text: None,
                });
            }
        }
    }

    // 2. Inline `<svg>...</svg>`
    for m in RE_INLINE_SVG.find_iter(html) {
        let mut svg = m.as_str().to_string();
        if !svg.contains("xmlns=") {
            if let Some(pos) = svg.find('>') {
                svg.insert_str(pos, r#" xmlns="http://www.w3.org/2000/svg""#);
            }
        }
        let bytes = svg.as_bytes();
        let idx = out.len() + 1;
        let hash = sha256_hex(bytes);
        out.push(HtmlExtractedAsset {
            id: format!("html-svg-{}-{}", idx, &hash[..12]),
            source: HtmlAssetSource::InlineSvg,
            display_name: format!("graphic-{idx}.svg"),
            mime_type: Some("image/svg+xml".into()),
            size_bytes: Some(bytes.len()),
            sha256: Some(hash),
            data_base64: Some(b64.encode(bytes)),
            local_path: None,
            remote_url: None,
            anchor_text: None,
        });
    }

    // 3. `<a href="...">` links
    let mut seen_links = std::collections::HashSet::new();
    for cap in RE_A_HREF.captures_iter(html) {
        let href = cap
            .get(1)
            .or_else(|| cap.get(2))
            .or_else(|| cap.get(3))
            .map(|m| m.as_str().trim())
            .unwrap_or("");
        let low = href.to_ascii_lowercase();
        if !(low.starts_with("http://") || low.starts_with("https://") || low.starts_with("mailto:")) {
            continue;
        }
        if !seen_links.insert(href.to_string()) {
            continue;
        }
        let raw_anchor = cap.get(4).map(|m| m.as_str()).unwrap_or("");
        let text = RE_STRIP_TAGS.replace_all(raw_anchor, "").trim().to_string();
        let idx = out.len() + 1;
        out.push(HtmlExtractedAsset {
            id: format!("html-link-{idx}"),
            source: HtmlAssetSource::Hyperlink,
            display_name: if text.is_empty() { href.to_string() } else { text.clone() },
            mime_type: Some("text/uri-list".into()),
            size_bytes: None,
            sha256: None,
            data_base64: None,
            local_path: None,
            remote_url: Some(href.to_string()),
            anchor_text: if text.is_empty() { None } else { Some(text) },
        });
    }

    out
}

/// Rewrite `<img src="file://...">` / `<img src="blob:...">` inside HTML using a caller-supplied
/// map of `original_src -> data:image/...;base64,...`, scrubbing dead `file://`/`blob:` URLs
/// that cannot survive browser sandboxes or cross-device sync.
pub fn rewrite_html_for_web_inline(
    html: &str,
    src_to_data_uri: &HashMap<String, String>,
    max_total_data_bytes: usize,
) -> String {
    let mut budget_used = 0usize;
    RE_IMG_SRC
        .replace_all(html, |caps: &regex::Captures| {
            let full = caps.get(0).map(|m| m.as_str()).unwrap_or("");
            let src = caps
                .get(1)
                .or_else(|| cap_or_none(caps, 2))
                .or_else(|| cap_or_none(caps, 3))
                .map(|m| m.as_str())
                .unwrap_or("");
            if let Some(replacement) = src_to_data_uri.get(src) {
                if budget_used + replacement.len() <= max_total_data_bytes {
                    budget_used += replacement.len();
                    return full.replacen(src, replacement, 1);
                }
            }
            let low = src.to_ascii_lowercase();
            if low.starts_with("file://") || low.starts_with("file:/") || low.starts_with("blob:") {
                // Dead sandbox/session URI: remove broken `<img>` tag rather than pasting a red-X box.
                return String::new();
            }
            full.to_string()
        })
        .into_owned()
}

fn cap_or_none<'t>(caps: &regex::Captures<'t>, idx: usize) -> Option<regex::Match<'t>> {
    caps.get(idx)
}
