//! Streaming RTF `{\pict ...}` extractor & writer.
//!
//! Uses a true brace/escape state machine (never regex) so nested braces and `\binN`
//! raw binary segments are parsed cleanly. Automatically deduplicates `\shppict` vs
//! `\nonshppict` fallbacks emitted by Word/macOS RTF, and prepends a valid 14-byte
//! `BITMAPFILEHEADER` for `\dibitmapN` streams so `.bmp` outputs open everywhere.

use base64::Engine as _;
use serde::{Deserialize, Serialize};

use super::{sha256_hex, sniff_magic};

const MAX_PICT_BYTES: usize = 32 * 1024 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RtfExtractedPicture {
    pub id: String,
    pub display_name: String,
    pub mime_type: String,
    pub extension: String,
    pub width_px: Option<i32>,
    pub height_px: Option<i32>,
    pub size_bytes: usize,
    pub sha256: String,
    pub data_base64: String,
}

#[derive(Debug, Clone, Default)]
struct PictBuilder {
    format: Option<&'static str>, // "png", "jpg", "dib", "emf", "wmf", "pict"
    picw: Option<i32>,
    pich: Option<i32>,
    hex_nibble: Option<u8>,
    bytes: Vec<u8>,
    overflowed: bool,
    in_nonshppict: bool,
}

#[derive(Debug, Clone, Default)]
struct GroupFrame {
    dest_name: Option<String>,
    saw_shppict_child: bool,
    in_nonshppict: bool,
    pict: Option<PictBuilder>,
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

/// Prepend a 14-byte `BITMAPFILEHEADER` to a raw Windows DIB (`BITMAPINFOHEADER` + pixels).
pub fn wrap_dib_as_bmp(dib: &[u8]) -> Option<Vec<u8>> {
    if dib.len() < 40 {
        return None;
    }
    let bi_size = u32::from_le_bytes(dib[0..4].try_into().ok()?) as usize;
    if bi_size < 40 || bi_size > dib.len() {
        return None;
    }
    let bi_bit_count = u16::from_le_bytes(dib[14..16].try_into().ok()?);
    let bi_compression = u32::from_le_bytes(dib[16..20].try_into().ok()?);
    let bi_clr_used = u32::from_le_bytes(dib[32..36].try_into().ok()?) as usize;

    let palette_entries = if bi_clr_used > 0 {
        bi_clr_used
    } else if bi_bit_count <= 8 {
        1usize << bi_bit_count
    } else {
        0
    };
    let bitfield_masks = if bi_size == 40 && bi_compression == 3 { 12usize } else { 0usize };
    let bf_off_bits = 14usize
        .checked_add(bi_size)?
        .checked_add(palette_entries.checked_mul(4)?)?
        .checked_add(bitfield_masks)?;
    let bf_size = 14usize.checked_add(dib.len())?;

    let mut bmp = Vec::with_capacity(bf_size);
    bmp.extend_from_slice(b"BM");
    bmp.extend_from_slice(&(bf_size as u32).to_le_bytes());
    bmp.extend_from_slice(&0u32.to_le_bytes());
    bmp.extend_from_slice(&(bf_off_bits as u32).to_le_bytes());
    bmp.extend_from_slice(dib);
    Some(bmp)
}

/// Extract an embedded Windows DIB from a WMF (`\wmetafile8`) stream emitted by Windows RichEdit,
/// WordPad, and older Office apps (`META_STRETCHDIB` `0x0F43` or `META_DIBSTRETCHBLT` `0x0B41`),
/// returning a standalone `.bmp` byte buffer.
pub fn extract_bmp_from_wmf(wmf: &[u8]) -> Option<Vec<u8>> {
    if wmf.len() < 18 {
        return None;
    }
    // Optional 22-byte Aldus Placeable Metafile header (`D7 CD C6 9A`).
    let mut pos = if wmf.len() >= 22 && wmf[0..4] == [0xD7, 0xCD, 0xC6, 0x9A] {
        22usize
    } else {
        0usize
    };
    if pos + 18 > wmf.len() {
        return None;
    }
    let meta_type = u16::from_le_bytes(wmf[pos..pos + 2].try_into().ok()?);
    let header_words = u16::from_le_bytes(wmf[pos + 2..pos + 4].try_into().ok()?) as usize;
    if (meta_type != 1 && meta_type != 2) || header_words < 9 {
        return None;
    }
    pos += header_words * 2;

    while pos + 6 <= wmf.len() {
        let rd_words = u32::from_le_bytes(wmf[pos..pos + 4].try_into().ok()?) as usize;
        let rd_func = u16::from_le_bytes(wmf[pos + 4..pos + 6].try_into().ok()?);
        if rd_words < 3 {
            break;
        }
        let rec_bytes = rd_words.checked_mul(2)?;
        if pos.checked_add(rec_bytes)? > wmf.len() {
            break;
        }
        if rd_func == 0x0000 {
            // META_EOF
            break;
        }
        // META_STRETCHDIB (0x0F43): 6 header + 4 rop + 2 colorUsage + 16 coords = 28 bytes before BITMAPINFO
        // META_DIBSTRETCHBLT (0x0B41): 6 header + 4 rop + 16 coords = 26 bytes before BITMAPINFO
        // META_SETDIBTODEV (0x0D33): 6 header + 2 colorUsage + 16 params = 24 bytes before BITMAPINFO
        let dib_offset = match rd_func {
            0x0F43 => Some(28usize),
            0x0B41 => Some(26usize),
            0x0D33 => Some(24usize),
            _ => None,
        };
        if let Some(off) = dib_offset {
            if off + 40 <= rec_bytes {
                if let Some(bmp) = wrap_dib_as_bmp(&wmf[pos + off..pos + rec_bytes]) {
                    return Some(bmp);
                }
            }
        }
        pos += rec_bytes;
    }
    None
}

/// Extract embedded pictures from an RTF byte stream.
pub fn extract_rtf_pictures(rtf_bytes: &[u8]) -> Vec<RtfExtractedPicture> {
    let mut stack: Vec<GroupFrame> = Vec::new();
    let mut results: Vec<RtfExtractedPicture> = Vec::new();
    let mut i = 0usize;
    let n = rtf_bytes.len();
    let b64 = base64::engine::general_purpose::STANDARD;

    while i < n {
        let b = rtf_bytes[i];
        match b {
            b'{' => {
                let parent_nonshppict = stack.last().map(|f| f.in_nonshppict).unwrap_or(false);
                stack.push(GroupFrame {
                    in_nonshppict: parent_nonshppict,
                    ..GroupFrame::default()
                });
                i += 1;
            }
            b'}' => {
                if let Some(frame) = stack.pop() {
                    if frame.dest_name.as_deref() == Some("shppict") {
                        if let Some(parent) = stack.last_mut() {
                            parent.saw_shppict_child = true;
                        }
                    }
                    if let Some(pict) = frame.pict {
                        let parent_saw_shppict = stack
                            .iter()
                            .rev()
                            .take(3)
                            .any(|f| f.saw_shppict_child);
                        let skip_dup = pict.in_nonshppict && parent_saw_shppict;
                        if !skip_dup && !pict.overflowed && !pict.bytes.is_empty() {
                            let (final_bytes, mime, ext) = match pict.format {
                                Some("dib") => {
                                    let bmp = wrap_dib_as_bmp(&pict.bytes).unwrap_or(pict.bytes);
                                    (bmp, "image/bmp".to_string(), "bmp".to_string())
                                }
                                Some("png") => (pict.bytes, "image/png".to_string(), "png".to_string()),
                                Some("jpg") => (pict.bytes, "image/jpeg".to_string(), "jpg".to_string()),
                                Some("emf") => (pict.bytes, "image/x-emf".to_string(), "emf".to_string()),
                                Some("wmf") => {
                                    if let Some(bmp) = extract_bmp_from_wmf(&pict.bytes) {
                                        (bmp, "image/bmp".to_string(), "bmp".to_string())
                                    } else {
                                        (pict.bytes, "image/wmf".to_string(), "wmf".to_string())
                                    }
                                }
                                Some("pict") => (pict.bytes, "image/x-pict".to_string(), "pict".to_string()),
                                _ => {
                                    if let Some((m, e)) = sniff_magic(&pict.bytes) {
                                        (pict.bytes, m.to_string(), e.to_string())
                                    } else {
                                        (pict.bytes, "application/octet-stream".to_string(), "bin".to_string())
                                    }
                                }
                            };
                            let idx = results.len();
                            let hash = sha256_hex(&final_bytes);
                            results.push(RtfExtractedPicture {
                                id: format!("rtf-pict-{}-{}", idx, &hash[..12]),
                                display_name: format!("image-{}.{}", idx + 1, ext),
                                mime_type: mime,
                                extension: ext,
                                width_px: pict.picw,
                                height_px: pict.pich,
                                size_bytes: final_bytes.len(),
                                sha256: hash,
                                data_base64: b64.encode(&final_bytes),
                            });
                        }
                    }
                }
                i += 1;
            }
            b'\\' => {
                i += 1;
                if i >= n {
                    break;
                }
                let next = rtf_bytes[i];
                if next == b'*' {
                    // Ignorable destination prefix `\*`
                    i += 1;
                    continue;
                }
                if !next.is_ascii_alphabetic() {
                    // Control symbol like `\'xx`, `\\`, `\{`, `\}`
                    if next == b'\'' {
                        i = (i + 3).min(n);
                    } else {
                        i += 1;
                    }
                    continue;
                }
                let word_start = i;
                while i < n && rtf_bytes[i].is_ascii_alphabetic() {
                    i += 1;
                }
                let word = std::str::from_utf8(&rtf_bytes[word_start..i]).unwrap_or("");

                // Optional signed integer parameter
                let param_start = i;
                if i < n && (rtf_bytes[i] == b'-' || rtf_bytes[i].is_ascii_digit()) {
                    if rtf_bytes[i] == b'-' {
                        i += 1;
                    }
                    while i < n && rtf_bytes[i].is_ascii_digit() {
                        i += 1;
                    }
                }
                let param: Option<i64> = if i > param_start {
                    std::str::from_utf8(&rtf_bytes[param_start..i])
                        .ok()
                        .and_then(|s| s.parse().ok())
                } else {
                    None
                };

                // Consume single space delimiter after control word.
                if i < n && rtf_bytes[i] == b' ' {
                    i += 1;
                }

                // Handle `\binN` raw binary stream!
                if word == "bin" {
                    let count = param.unwrap_or(0).max(0) as usize;
                    let end = i.saturating_add(count).min(n);
                    let raw_bin = &rtf_bytes[i..end];
                    if let Some(frame) = stack.last_mut() {
                        if let Some(ref mut pict) = frame.pict {
                            if pict.bytes.len() + raw_bin.len() <= MAX_PICT_BYTES {
                                pict.bytes.extend_from_slice(raw_bin);
                            } else {
                                pict.overflowed = true;
                            }
                        }
                    }
                    i = end;
                    continue;
                }

                if let Some(frame) = stack.last_mut() {
                    if frame.dest_name.is_none() {
                        match word {
                            "shppict" => frame.dest_name = Some("shppict".into()),
                            "nonshppict" => {
                                frame.dest_name = Some("nonshppict".into());
                                frame.in_nonshppict = true;
                            }
                            "pict" => {
                                frame.dest_name = Some("pict".into());
                                frame.pict = Some(PictBuilder {
                                    in_nonshppict: frame.in_nonshppict,
                                    ..PictBuilder::default()
                                });
                            }
                            _ => {}
                        }
                    }
                    if let Some(ref mut pict) = frame.pict {
                        match word {
                            "pngblip" => pict.format = Some("png"),
                            "jpegblip" => pict.format = Some("jpg"),
                            "dibitmap" => pict.format = Some("dib"),
                            "emfblip" => pict.format = Some("emf"),
                            "wmetafile" => pict.format = Some("wmf"),
                            "macpict" => pict.format = Some("pict"),
                            "picw" => pict.picw = param.map(|v| v as i32),
                            "pich" => pict.pich = param.map(|v| v as i32),
                            _ => {}
                        }
                    }
                }
            }
            _ => {
                // Inside a `\pict` group (and not inside a nested child group like `\*\blipuid`),
                // accumulate hex nibbles.
                if let Some(frame) = stack.last_mut() {
                    if let Some(ref mut pict) = frame.pict {
                        if !pict.overflowed {
                            if let Some(nib) = hex_val(b) {
                                if let Some(hi) = pict.hex_nibble.take() {
                                    if pict.bytes.len() < MAX_PICT_BYTES {
                                        pict.bytes.push((hi << 4) | nib);
                                    } else {
                                        pict.overflowed = true;
                                    }
                                } else {
                                    pict.hex_nibble = Some(nib);
                                }
                            }
                        }
                    }
                }
                i += 1;
            }
        }
    }

    results
}

/// Encode an RTF `\pict` group for a PNG or JPEG image (cross-OS compatible with Word, WPS,
/// LibreOffice, and Apple Notes/Pages).
pub fn encode_rtf_pict(bytes: &[u8], width_px: Option<u32>, height_px: Option<u32>) -> Option<String> {
    let (_, ext) = sniff_magic(bytes)?;
    let blip = match ext {
        "png" => "\\pngblip",
        "jpg" => "\\jpegblip",
        _ => return None,
    };
    let mut out = String::with_capacity(64 + bytes.len() * 2);
    out.push_str("{\\pict");
    out.push_str(blip);
    if let (Some(w), Some(h)) = (width_px, height_px) {
        // 1 px at 96 DPI == 15 twips
        let w_twips = w.saturating_mul(15);
        let h_twips = h.saturating_mul(15);
        out.push_str(&format!("\\picw{w}\\pich{h}\\picwgoal{w_twips}\\pichgoal{h_twips}"));
    }
    out.push(' ');
    const HEX: &[u8; 16] = b"0123456789abcdef";
    for (idx, &b) in bytes.iter().enumerate() {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
        if (idx + 1) % 64 == 0 {
            out.push('\n');
        }
    }
    out.push('}');
    Some(out)
}

/// Escape arbitrary Unicode text into RTF-1.9 `\uN?` control sequences (handles CJK & emoji cleanly).
pub fn escape_rtf_text(text: &str) -> String {
    let mut out = String::with_capacity(text.len() * 2);
    for ch in text.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '{' => out.push_str("\\{"),
            '}' => out.push_str("\\}"),
            '\n' => out.push_str("\\par\n"),
            '\r' => {}
            '\t' => out.push_str("\\tab "),
            c if (c as u32) < 0x80 => out.push(c),
            c => {
                // Encode UTF-16 code units as signed 16-bit `\uN?`
                let mut buf = [0u16; 2];
                for u in c.encode_utf16(&mut buf).iter().copied() {
                    let signed = u as i16;
                    out.push_str(&format!("\\u{signed}?"));
                }
            }
        }
    }
    out
}
