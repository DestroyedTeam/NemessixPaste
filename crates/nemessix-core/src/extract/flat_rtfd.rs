//! Byte-verified macOS `com.apple.flat-rtfd` (NeXT/Apple v3 serialized NSFileWrapper)
//! parser & writer.
//!
//! Handles BOTH small inline leaf entries (`w1 != 0x80000000`) AND large page-aligned
//! leaf entries (`w1 == 0x80000000`, `actualLen`, `paddingLen`, zero-padded to vm_page_size),
//! `"."` directory stat tables (`kind: 0=file, 1=dir, 4=symlink`), nested directories,
//! LE/BE endianness detection, `TXT.rtf` `\NeXTGraphic` ordering, and strict safety caps.

use base64::Engine as _;
use once_cell::sync::Lazy;
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

use super::{infer_kind_from_mime_or_ext, sanitize_filename, sha256_hex, sniff_magic, SubItemKind};

const MAX_STREAM_BYTES: usize = 64 * 1024 * 1024;
const MAX_DEPTH: usize = 16;
const MAX_ENTRIES: usize = 1024;
const PAGE_ALIGN_SENTINEL: u32 = 0x8000_0000;

static RE_NEXT_GRAPHIC: Lazy<Regex> =
    Lazy::new(|| Regex::new(r#"\\NeXTGraphic\s+([^\\}\r\n]+)"#).unwrap());

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RtfdAttachment {
    pub id: String,
    pub original_name: String,
    pub display_name: String,
    pub mime_type: Option<String>,
    pub kind: SubItemKind,
    pub size_bytes: usize,
    pub sha256: String,
    pub visual_order: usize,
    pub data_base64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RtfdExtractResult {
    pub rtf_text: Option<String>,
    pub attachments: Vec<RtfdAttachment>,
    pub skipped_symlinks: usize,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Endian {
    Little,
    Big,
}

fn read_u32(data: &[u8], off: &mut usize, endian: Endian) -> Result<u32, String> {
    let end = off
        .checked_add(4)
        .ok_or_else(|| "flat-rtfd offset overflow".to_string())?;
    if end > data.len() {
        return Err(format!("flat-rtfd unexpected EOF at offset {}", *off));
    }
    let slice: [u8; 4] = data[*off..end].try_into().unwrap();
    *off = end;
    Ok(match endian {
        Endian::Little => u32::from_le_bytes(slice),
        Endian::Big => u32::from_be_bytes(slice),
    })
}

fn read_slice<'a>(data: &'a [u8], off: &mut usize, len: usize) -> Result<&'a [u8], String> {
    let end = off
        .checked_add(len)
        .ok_or_else(|| "flat-rtfd length overflow".to_string())?;
    if end > data.len() {
        return Err(format!(
            "flat-rtfd slice out of bounds: off={} len={} total={}",
            *off,
            len,
            data.len()
        ));
    }
    let out = &data[*off..end];
    *off = end;
    Ok(out)
}

#[derive(Debug, Clone)]
struct RawEntry {
    path_parts: Vec<String>,
    bytes: Vec<u8>,
}

fn decode_leaf_payload(payload: &[u8], endian: Endian) -> Result<Vec<u8>, String> {
    let mut off = 0usize;
    let w0 = read_u32(payload, &mut off, endian)?;
    if w0 != 1 {
        return Err(format!("flat-rtfd leaf expected marker 1, got {w0}"));
    }
    let w1 = read_u32(payload, &mut off, endian)?;
    if w1 == PAGE_ALIGN_SENTINEL {
        // Large page-aligned payload (>= 16 KiB on Apple Silicon / >= 4 KiB on x86_64).
        let actual_len = read_u32(payload, &mut off, endian)? as usize;
        let padding_len = read_u32(payload, &mut off, endian)? as usize;
        let _pad = read_slice(payload, &mut off, padding_len)?;
        let content = read_slice(payload, &mut off, actual_len)?;
        Ok(content.to_vec())
    } else {
        let actual_len = w1 as usize;
        let content = read_slice(payload, &mut off, actual_len)?;
        Ok(content.to_vec())
    }
}

/// Parse the special `"."` directory stat table mapping child name -> kind (`0=file, 1=dir, 4=symlink`).
fn parse_dot_stat_table(dot_blob: &[u8], endian: Endian) -> HashMap<String, u32> {
    let mut map = HashMap::new();
    let mut off = 0usize;
    let Ok(count) = read_u32(dot_blob, &mut off, endian) else {
        return map;
    };
    let count = (count as usize).min(MAX_ENTRIES);
    let mut names = Vec::with_capacity(count);
    for _ in 0..count {
        let Ok(nlen) = read_u32(dot_blob, &mut off, endian) else {
            return map;
        };
        let Ok(nb) = read_slice(dot_blob, &mut off, nlen as usize) else {
            return map;
        };
        names.push(String::from_utf8_lossy(nb).to_string());
    }
    let mut stat_lens = Vec::with_capacity(count);
    for _ in 0..count {
        let Ok(slen) = read_u32(dot_blob, &mut off, endian) else {
            return map;
        };
        stat_lens.push(slen as usize);
    }
    for (name, slen) in names.into_iter().zip(stat_lens.into_iter()) {
        let Ok(stat_bytes) = read_slice(dot_blob, &mut off, slen) else {
            break;
        };
        // Stat record layout: { u32 mtime, u32 mode, u32 kind, u32 reserved }
        if stat_bytes.len() >= 12 {
            let mut soff = 8usize;
            if let Ok(kind) = read_u32(stat_bytes, &mut soff, endian) {
                map.insert(name, kind);
            }
        }
    }
    map
}

fn parse_directory_block(
    block: &[u8],
    endian: Endian,
    depth: usize,
    prefix: &[String],
    total_entries: &mut usize,
    skipped_symlinks: &mut usize,
    out_files: &mut Vec<RawEntry>,
) -> Result<(), String> {
    if depth > MAX_DEPTH {
        return Err("flat-rtfd exceeded max directory recursion depth".into());
    }
    let mut off = 0usize;
    let version = read_u32(block, &mut off, endian)?;
    if version != 3 {
        return Err(format!("flat-rtfd unsupported directory version {version}"));
    }
    let entry_count = read_u32(block, &mut off, endian)? as usize;
    *total_entries = total_entries
        .checked_add(entry_count)
        .ok_or_else(|| "flat-rtfd entry count overflow".to_string())?;
    if *total_entries > MAX_ENTRIES {
        return Err(format!("flat-rtfd exceeded max entries ({MAX_ENTRIES})"));
    }

    let mut names = Vec::with_capacity(entry_count);
    for _ in 0..entry_count {
        let name_len = read_u32(block, &mut off, endian)? as usize;
        let name_bytes = read_slice(block, &mut off, name_len)?;
        names.push(String::from_utf8_lossy(name_bytes).to_string());
    }

    let mut lengths = Vec::with_capacity(entry_count);
    for _ in 0..entry_count {
        lengths.push(read_u32(block, &mut off, endian)? as usize);
    }

    let mut payloads: Vec<(&str, &[u8])> = Vec::with_capacity(entry_count);
    for (name, len) in names.iter().zip(lengths.iter()) {
        let payload = read_slice(block, &mut off, *len)?;
        payloads.push((name.as_str(), payload));
    }

    // First decode `"."` metadata stat table if present.
    let mut stat_kinds: HashMap<String, u32> = HashMap::new();
    for (name, payload) in &payloads {
        if *name == "." {
            if let Ok(dot_blob) = decode_leaf_payload(payload, endian) {
                stat_kinds = parse_dot_stat_table(&dot_blob, endian);
            }
            break;
        }
    }

    for (name, payload) in payloads {
        if name == "." {
            continue;
        }
        let kind = stat_kinds.get(name).copied();
        if kind == Some(4) {
            // Security: NEVER materialize or follow symlinks!
            *skipped_symlinks += 1;
            continue;
        }

        let mut peek_off = 0usize;
        let first_word = read_u32(payload, &mut peek_off, endian).unwrap_or(0);
        let is_dir = kind == Some(1) || (kind.is_none() && first_word == 3);

        let mut next_prefix = prefix.to_vec();
        next_prefix.push(name.to_string());

        if is_dir {
            parse_directory_block(
                payload,
                endian,
                depth + 1,
                &next_prefix,
                total_entries,
                skipped_symlinks,
                out_files,
            )?;
        } else {
            let content = decode_leaf_payload(payload, endian)?;
            out_files.push(RawEntry {
                path_parts: next_prefix,
                bytes: content,
            });
        }
    }
    Ok(())
}

/// Parse a `com.apple.flat-rtfd` binary stream into its `TXT.rtf` source + ordered attachments.
pub fn parse_flat_rtfd(bytes: &[u8]) -> Result<RtfdExtractResult, String> {
    if bytes.len() < 12 {
        return Err("flat-rtfd too short".into());
    }
    if bytes.len() > MAX_STREAM_BYTES {
        return Err(format!("flat-rtfd exceeds {MAX_STREAM_BYTES} byte limit"));
    }
    if &bytes[0..4] != b"rtfd" {
        return Err("flat-rtfd missing 'rtfd' magic header".into());
    }
    let endian = if &bytes[8..12] == [3, 0, 0, 0] {
        Endian::Little
    } else if &bytes[8..12] == [0, 0, 0, 3] {
        Endian::Big
    } else {
        return Err("flat-rtfd unrecognized directory version/endianness".into());
    };

    let mut total_entries = 0usize;
    let mut skipped_symlinks = 0usize;
    let mut raw_entries = Vec::new();
    parse_directory_block(
        &bytes[8..],
        endian,
        0,
        &[],
        &mut total_entries,
        &mut skipped_symlinks,
        &mut raw_entries,
    )?;

    let mut rtf_text: Option<String> = None;
    let mut attachment_entries: Vec<RawEntry> = Vec::new();
    for entry in raw_entries {
        if entry.path_parts.len() == 1 && entry.path_parts[0].eq_ignore_ascii_case("TXT.rtf") {
            rtf_text = Some(String::from_utf8_lossy(&entry.bytes).to_string());
        } else {
            attachment_entries.push(entry);
        }
    }

    // Extract visual order from `{\NeXTGraphic <filename> ...}` inside TXT.rtf.
    let mut order_map: HashMap<String, usize> = HashMap::new();
    if let Some(ref rtf) = rtf_text {
        for (idx, cap) in RE_NEXT_GRAPHIC.captures_iter(rtf).enumerate() {
            if let Some(m) = cap.get(1) {
                let raw_name = m.as_str().trim();
                order_map.entry(raw_name.to_string()).or_insert(idx);
            }
        }
    }

    let b64 = base64::engine::general_purpose::STANDARD;
    let mut attachments: Vec<RtfdAttachment> = attachment_entries
        .into_iter()
        .enumerate()
        .map(|(fallback_idx, entry)| {
            let original_name = entry.path_parts.join("/");
            let leaf_name = entry.path_parts.last().map(String::as_str).unwrap_or("attachment");
            let sniffed = sniff_magic(&entry.bytes);
            let mut safe_name = sanitize_filename(leaf_name, &format!("attachment-{fallback_idx}"));
            if !safe_name.contains('.') {
                if let Some((_, ext)) = sniffed {
                    safe_name.push('.');
                    safe_name.push_str(ext);
                }
            }
            let mime = sniffed.map(|(m, _)| m.to_string());
            let kind = infer_kind_from_mime_or_ext(mime.as_deref(), &safe_name);
            let hash = sha256_hex(&entry.bytes);
            let visual_order = order_map
                .get(leaf_name)
                .or_else(|| order_map.get(&original_name))
                .copied()
                .unwrap_or(10_000 + fallback_idx);
            RtfdAttachment {
                id: format!("rtfd-{}-{}", fallback_idx, &hash[..12]),
                original_name,
                display_name: safe_name,
                mime_type: mime,
                kind,
                size_bytes: entry.bytes.len(),
                sha256: hash,
                visual_order,
                data_base64: b64.encode(&entry.bytes),
            }
        })
        .collect();

    attachments.sort_by_key(|a| a.visual_order);
    for (idx, att) in attachments.iter_mut().enumerate() {
        att.visual_order = idx;
    }

    Ok(RtfdExtractResult {
        rtf_text,
        attachments,
        skipped_symlinks,
    })
}

/// Encode a `TXT.rtf` + regular file attachments into a valid Apple `com.apple.flat-rtfd` v3 stream.
/// Uses little-endian encoding (matching Apple Silicon & x86_64 macOS) and inline leaf records.
pub fn write_flat_rtfd(rtf_text: &str, files: &[(&str, &[u8])]) -> Vec<u8> {
    let mut children: Vec<(String, Vec<u8>)> = Vec::with_capacity(files.len() + 1);
    children.push(("TXT.rtf".to_string(), rtf_text.as_bytes().to_vec()));
    for (idx, (name, data)) in files.iter().enumerate() {
        let safe = sanitize_filename(name, &format!("attachment-{idx}.bin"));
        children.push((safe, data.to_vec()));
    }

    // Build `"."` stat table blob.
    let mut dot_blob = Vec::new();
    dot_blob.extend_from_slice(&(children.len() as u32).to_le_bytes());
    for (name, _) in &children {
        dot_blob.extend_from_slice(&(name.len() as u32).to_le_bytes());
        dot_blob.extend_from_slice(name.as_bytes());
    }
    for _ in &children {
        dot_blob.extend_from_slice(&16u32.to_le_bytes());
    }
    for _ in &children {
        dot_blob.extend_from_slice(&0u32.to_le_bytes()); // mtime
        dot_blob.extend_from_slice(&0o100644u32.to_le_bytes()); // regular file mode
        dot_blob.extend_from_slice(&0u32.to_le_bytes()); // kind = 0 (regular file)
        dot_blob.extend_from_slice(&0u32.to_le_bytes()); // reserved
    }

    let encode_leaf = |content: &[u8]| -> Vec<u8> {
        let mut buf = Vec::with_capacity(8 + content.len());
        buf.extend_from_slice(&1u32.to_le_bytes());
        buf.extend_from_slice(&(content.len() as u32).to_le_bytes());
        buf.extend_from_slice(content);
        buf
    };

    let mut all_entries: Vec<(String, Vec<u8>)> = Vec::with_capacity(children.len() + 1);
    all_entries.push((".".to_string(), encode_leaf(&dot_blob)));
    for (name, content) in children {
        all_entries.push((name, encode_leaf(&content)));
    }

    let mut out = Vec::new();
    out.extend_from_slice(b"rtfd");
    out.extend_from_slice(&0u32.to_le_bytes());
    // DirectoryBlock header
    out.extend_from_slice(&3u32.to_le_bytes());
    out.extend_from_slice(&(all_entries.len() as u32).to_le_bytes());
    for (name, _) in &all_entries {
        out.extend_from_slice(&(name.len() as u32).to_le_bytes());
        out.extend_from_slice(name.as_bytes());
    }
    for (_, payload) in &all_entries {
        out.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    }
    for (_, payload) in &all_entries {
        out.extend_from_slice(payload);
    }
    out
}
