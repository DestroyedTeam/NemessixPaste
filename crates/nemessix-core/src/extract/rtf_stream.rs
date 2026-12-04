//! Single-pass streaming RTF 1.9 analyzer replacing Swing `RTFEditorKit`.
//!
//! Walks the raw RTF byte stream once with a brace/destination state machine to extract:
//! - Accurate plain text (Unicode `\uN` with UTF-16 surrogate pairing & `\ucN` ANSI fallback
//!   skipping, `\ansicpgN` + per-font `\fcharsetN`/`\cpgN` `\'hh` codepage decoding, raw UTF-8/ANSI
//!   bytes, control symbols, and exact UTF-16 code-unit counting/truncation);
//! - Optional embedded pictures (`\pict`, `\shppict`/`\nonshppict` deduplication, `\binN`,
//!   DIB/WMF -> `.bmp` conversion) in the exact same byte pass;
//! - Optional background color (`\colortbl` + `\cbN`/`\chcbpatN`/`\highlightN`/`\cbpatN` and
//!   `{\*\background ...}` `fillColor`);
//! - Optional fused FTS5 search tokens and Big Bang tokenization on a clean UTF-16 prefix.

use base64::Engine as _;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

use super::charset::decode_with_windows_codepage;
use super::rtf_pict::{extract_bmp_from_wmf, wrap_dib_as_bmp, RtfExtractedPicture};
use super::{sha256_hex, sniff_magic};

const MAX_PICT_BYTES: usize = 32 * 1024 * 1024;
const MAX_BRACE_DEPTH: usize = 4096;
const MAX_SEARCH_BUF_BYTES: usize = 64 * 1024;
const MAX_BG_PROP_BYTES: usize = 64;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RtfAnalyzeOptions {
    /// If `Some(n)`, truncate `plain_text` to at most `n` UTF-16 code units while still
    /// computing exact `total_plain_chars`.
    pub max_plain_chars: Option<usize>,
    #[serde(default)]
    pub include_pictures: bool,
    #[serde(default)]
    pub include_background_color: bool,
    #[serde(default)]
    pub include_search_tokens: bool,
    /// If `Some(n)`, run Big Bang tokenization on a clean prefix of `plain_text` up to `n`
    /// UTF-16 code units in the same call.
    pub big_bang_max_chars: Option<usize>,
    #[serde(default)]
    pub big_bang_options: Option<crate::bigbang::TokenizeOptions>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RtfAnalyzeResult {
    pub plain_text: String,
    pub total_plain_chars: usize,
    pub truncated: bool,
    /// ARGB `0xAARRGGBB` signed `i32` (matching Compose `Color.toArgb()`), `None` if no background color found.
    pub background_argb: Option<i32>,
    pub pictures: Vec<RtfExtractedPicture>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub search_tokens: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub big_bang: Option<crate::bigbang::BigBangResult>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub big_bang_analyzed_text: Option<String>,
}

/// Slice `text` cleanly at a nearby newline, sentence boundary, or whitespace within
/// `[max(cut - 240, max_utf16 / 2), cut]` measured in UTF-16 code units, matching
/// `InspectorAnalysisCache.sliceTextAtCleanBoundary` without ever splitting UTF-8 characters
/// or UTF-16 surrogate pairs.
pub fn slice_utf16_clean_boundary(text: &str, max_utf16: usize) -> &str {
    if max_utf16 == 0 || text.is_empty() {
        return text;
    }

    let mut u16_pos = 0usize;
    let mut hard_cut: Option<(usize, usize)> = None;
    for (byte_idx, ch) in text.char_indices() {
        let next_u16 = u16_pos + ch.len_utf16();
        if next_u16 > max_utf16 {
            hard_cut = Some((byte_idx, u16_pos));
            break;
        }
        u16_pos = next_u16;
    }

    let Some((hard_cut_byte, cut_u16)) = hard_cut else {
        return text;
    };

    let search_start_u16 = cut_u16.saturating_sub(240).max(max_utf16 / 2);
    let mut best_boundary_byte: Option<usize> = None;
    let mut cur_end_u16 = cut_u16;

    for (byte_idx, ch) in text[..hard_cut_byte].char_indices().rev() {
        let ch_start_u16 = cur_end_u16.saturating_sub(ch.len_utf16());
        if ch_start_u16 < search_start_u16 {
            break;
        }
        let end_byte = byte_idx + ch.len_utf8();
        if ch == '\n' {
            best_boundary_byte = Some(end_byte);
            break;
        }
        if best_boundary_byte.is_none()
            && (ch.is_whitespace()
                || matches!(
                    ch,
                    '。' | '！' | '？' | '；' | '.' | '!' | '?' | ',' | '，' | '、'
                ))
        {
            best_boundary_byte = Some(end_byte);
        }
        cur_end_u16 = ch_start_u16;
    }

    let final_cut = best_boundary_byte.unwrap_or(hard_cut_byte);
    &text[..final_cut]
}

/// Convenience wrapper to extract full plain text from an RTF byte stream.
pub fn extract_rtf_plain_text(rtf_bytes: &[u8]) -> String {
    analyze_rtf(rtf_bytes, &RtfAnalyzeOptions::default()).plain_text
}

/// Analyze an RTF byte stream in a single streaming pass.
pub fn analyze_rtf(rtf_bytes: &[u8], opts: &RtfAnalyzeOptions) -> RtfAnalyzeResult {
    let mut parser = RtfParser::new(opts);
    parser.parse(rtf_bytes);
    parser.finish()
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum BgCaptureKind {
    Name,
    Value,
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

#[derive(Debug, Clone)]
struct GroupState {
    uc: usize,
    skip_text: bool,
    ignorable_star: bool,
    in_colortbl: bool,
    in_fonttbl: bool,
    in_background: bool,
    bg_capture_kind: Option<BgCaptureKind>,
    saw_first_control: bool,
    font_id: Option<i32>,
    char_bg_idx: Option<usize>,
    para_bg_idx: Option<usize>,
    dest_name: Option<&'static str>,
    saw_shppict_child: bool,
    in_nonshppict: bool,
    pict: Option<PictBuilder>,
}

impl GroupState {
    fn root() -> Self {
        Self {
            uc: 1,
            skip_text: false,
            ignorable_star: false,
            in_colortbl: false,
            in_fonttbl: false,
            in_background: false,
            bg_capture_kind: None,
            saw_first_control: false,
            font_id: None,
            char_bg_idx: None,
            para_bg_idx: None,
            dest_name: None,
            saw_shppict_child: false,
            in_nonshppict: false,
            pict: None,
        }
    }

    fn inherit_from(parent: &Self) -> Self {
        Self {
            uc: parent.uc,
            skip_text: parent.skip_text,
            ignorable_star: false,
            in_colortbl: parent.in_colortbl,
            in_fonttbl: parent.in_fonttbl,
            in_background: parent.in_background,
            bg_capture_kind: None,
            saw_first_control: false,
            font_id: parent.font_id,
            char_bg_idx: parent.char_bg_idx,
            para_bg_idx: parent.para_bg_idx,
            dest_name: None,
            saw_shppict_child: false,
            in_nonshppict: parent.in_nonshppict,
            pict: None,
        }
    }
}

struct RtfParser<'a> {
    opts: &'a RtfAnalyzeOptions,
    stack: Vec<GroupState>,
    overflow_depth: usize,
    doc_cpg: u32,
    default_font_id: Option<i32>,
    font_charsets: HashMap<i32, u32>,
    fonttbl_cur_font: Option<i32>,
    fonttbl_cur_cpg: Option<u32>,
    colortbl: Vec<Option<i32>>,
    cur_r: Option<u8>,
    cur_g: Option<u8>,
    cur_b: Option<u8>,
    doc_background_argb: Option<i32>,
    bg_sn: String,
    bg_sv: String,
    saw_visible_text: bool,
    first_text_bg_idx: Option<usize>,
    fallback_bg_idx: Option<usize>,
    hex_buf: Vec<u8>,
    raw_high_buf: Vec<u8>,
    pending_high_surrogate: Option<u16>,
    skip_ansi_fallback: usize,
    plain_text: String,
    plain_text_utf16: usize,
    plain_text_capped: bool,
    total_plain_chars: usize,
    search_text_buf: Option<String>,
    pictures: Vec<RtfExtractedPicture>,
}

impl<'a> RtfParser<'a> {
    fn new(opts: &'a RtfAnalyzeOptions) -> Self {
        let search_text_buf = if opts.include_search_tokens && opts.max_plain_chars.is_some() {
            Some(String::new())
        } else {
            None
        };
        Self {
            opts,
            stack: Vec::with_capacity(16),
            overflow_depth: 0,
            doc_cpg: 1252,
            default_font_id: None,
            font_charsets: HashMap::new(),
            fonttbl_cur_font: None,
            fonttbl_cur_cpg: None,
            colortbl: Vec::new(),
            cur_r: None,
            cur_g: None,
            cur_b: None,
            doc_background_argb: None,
            bg_sn: String::new(),
            bg_sv: String::new(),
            saw_visible_text: false,
            first_text_bg_idx: None,
            fallback_bg_idx: None,
            hex_buf: Vec::new(),
            raw_high_buf: Vec::new(),
            pending_high_surrogate: None,
            skip_ansi_fallback: 0,
            plain_text: String::new(),
            plain_text_utf16: 0,
            plain_text_capped: false,
            total_plain_chars: 0,
            search_text_buf,
            pictures: Vec::new(),
        }
    }

    #[inline]
    fn active_cpg(&self) -> u32 {
        let fid = self
            .stack
            .last()
            .and_then(|f| f.font_id)
            .or(self.default_font_id);
        if let Some(id) = fid {
            if let Some(&cpg) = self.font_charsets.get(&id) {
                if cpg == 1252 && self.doc_cpg == 65001 {
                    return 65001;
                }
                return cpg;
            }
        }
        self.doc_cpg
    }

    fn emit_char(&mut self, ch: char) {
        if self.opts.include_background_color && !self.saw_visible_text && !ch.is_whitespace() {
            self.saw_visible_text = true;
            if let Some(frame) = self.stack.last() {
                self.first_text_bg_idx = frame.char_bg_idx.or(frame.para_bg_idx);
            }
        }
        let u16_len = ch.len_utf16();
        self.total_plain_chars += u16_len;
        if !self.plain_text_capped {
            if let Some(limit) = self.opts.max_plain_chars {
                if self.plain_text_utf16 + u16_len <= limit {
                    self.plain_text.push(ch);
                    self.plain_text_utf16 += u16_len;
                } else {
                    self.plain_text_capped = true;
                }
            } else {
                self.plain_text.push(ch);
                self.plain_text_utf16 += u16_len;
            }
        }
        if let Some(ref mut sb) = self.search_text_buf {
            if sb.len() + ch.len_utf8() <= MAX_SEARCH_BUF_BYTES {
                sb.push(ch);
            }
        }
    }

    fn flush_pending_surrogate(&mut self) {
        if self.pending_high_surrogate.take().is_some() {
            self.emit_char(char::REPLACEMENT_CHARACTER);
        }
    }

    fn flush_hex_buf(&mut self) {
        if self.hex_buf.is_empty() {
            return;
        }
        self.flush_pending_surrogate();
        let cpg = self.active_cpg();
        let decoded = decode_with_windows_codepage(&self.hex_buf, cpg);
        self.hex_buf.clear();
        for ch in decoded.chars() {
            self.emit_char(ch);
        }
    }

    fn flush_raw_high_buf(&mut self) {
        if self.raw_high_buf.is_empty() {
            return;
        }
        self.flush_pending_surrogate();
        let cpg = self.active_cpg();
        let decoded = if cpg == 65001 {
            String::from_utf8_lossy(&self.raw_high_buf).into_owned()
        } else if cpg == 1252 {
            match std::str::from_utf8(&self.raw_high_buf) {
                Ok(s) => s.to_string(),
                Err(_) => decode_with_windows_codepage(&self.raw_high_buf, cpg),
            }
        } else {
            decode_with_windows_codepage(&self.raw_high_buf, cpg)
        };
        self.raw_high_buf.clear();
        for ch in decoded.chars() {
            self.emit_char(ch);
        }
    }

    fn flush_text_buffers(&mut self) {
        self.flush_hex_buf();
        self.flush_raw_high_buf();
    }

    fn commit_fonttbl_entry(&mut self) {
        if let (Some(fid), Some(cpg)) = (self.fonttbl_cur_font, self.fonttbl_cur_cpg) {
            self.font_charsets.insert(fid, cpg);
        }
        self.fonttbl_cur_font = None;
        self.fonttbl_cur_cpg = None;
    }

    fn commit_colortbl_entry(&mut self) {
        if self.cur_r.is_some() || self.cur_g.is_some() || self.cur_b.is_some() {
            let r = self.cur_r.unwrap_or(0) as u32;
            let g = self.cur_g.unwrap_or(0) as u32;
            let b = self.cur_b.unwrap_or(0) as u32;
            let argb = (0xFF00_0000u32 | (r << 16) | (g << 8) | b) as i32;
            self.colortbl.push(Some(argb));
        } else {
            self.colortbl.push(None);
        }
        self.cur_r = None;
        self.cur_g = None;
        self.cur_b = None;
    }

    fn emit_unicode_escape(&mut self, n: i64) {
        self.flush_text_buffers();

        if (0x10000..=0x10FFFF).contains(&n) {
            self.flush_pending_surrogate();
            let ch = char::from_u32(n as u32).unwrap_or(char::REPLACEMENT_CHARACTER);
            self.emit_char(ch);
            return;
        }

        let u = (n as i32 & 0xFFFF) as u16;
        if (0xD800..=0xDBFF).contains(&u) {
            self.flush_pending_surrogate();
            self.pending_high_surrogate = Some(u);
        } else if (0xDC00..=0xDFFF).contains(&u) {
            if let Some(hi) = self.pending_high_surrogate.take() {
                let scalar =
                    0x10000u32 + (((hi as u32 - 0xD800) << 10) | (u as u32 - 0xDC00));
                let ch = char::from_u32(scalar).unwrap_or(char::REPLACEMENT_CHARACTER);
                self.emit_char(ch);
            } else {
                self.emit_char(char::REPLACEMENT_CHARACTER);
            }
        } else {
            self.flush_pending_surrogate();
            let ch = char::from_u32(u as u32).unwrap_or(char::REPLACEMENT_CHARACTER);
            self.emit_char(ch);
        }
    }

    fn push_group(&mut self) {
        self.flush_text_buffers();
        self.skip_ansi_fallback = 0;
        if self.stack.len() >= MAX_BRACE_DEPTH {
            self.overflow_depth += 1;
            return;
        }
        let next = match self.stack.last() {
            Some(parent) => GroupState::inherit_from(parent),
            None => GroupState::root(),
        };
        self.stack.push(next);
    }

    fn pop_group(&mut self) {
        self.flush_text_buffers();
        self.skip_ansi_fallback = 0;
        if self.overflow_depth > 0 {
            self.overflow_depth -= 1;
            return;
        }
        let Some(frame) = self.stack.pop() else {
            return;
        };

        if frame.in_fonttbl {
            self.commit_fonttbl_entry();
        }
        if frame.dest_name == Some("colortbl")
            && (self.cur_r.is_some() || self.cur_g.is_some() || self.cur_b.is_some())
        {
            self.commit_colortbl_entry();
        }
        if frame.dest_name == Some("sp") && frame.in_background && self.opts.include_background_color
        {
            if self.bg_sn.trim().eq_ignore_ascii_case("fillcolor") {
                if let Ok(val) = self.bg_sv.trim().parse::<i64>() {
                    self.doc_background_argb = Some(colorref_to_argb(val));
                }
            }
            self.bg_sn.clear();
            self.bg_sv.clear();
        }
        if frame.dest_name == Some("shppict") {
            if let Some(parent) = self.stack.last_mut() {
                parent.saw_shppict_child = true;
            }
        }
        if let Some(pict) = frame.pict {
            finalize_pict(pict, &self.stack, &mut self.pictures);
        }
    }

    fn parse(&mut self, rtf_bytes: &[u8]) {
        let n = rtf_bytes.len();
        let mut i = 0usize;

        while i < n {
            let b = rtf_bytes[i];
            match b {
                b'{' => {
                    self.push_group();
                    i += 1;
                }
                b'}' => {
                    self.pop_group();
                    i += 1;
                }
                b'\\' => {
                    i += 1;
                    if i >= n {
                        break;
                    }
                    let next = rtf_bytes[i];

                    // Ignorable destination marker `\*`
                    if next == b'*' {
                        i += 1;
                        if self.overflow_depth == 0 {
                            if let Some(frame) = self.stack.last_mut() {
                                if !frame.saw_first_control {
                                    frame.ignorable_star = true;
                                }
                            }
                        }
                        continue;
                    }

                    // Escaped newline `\<CR>`, `\<LF>`, or `\<CR><LF>` is an implicit `\par`.
                    if next == b'\r' || next == b'\n' {
                        i += 1;
                        if next == b'\r' && i < n && rtf_bytes[i] == b'\n' {
                            i += 1;
                        }
                        if self.can_emit_text() {
                            self.flush_text_buffers();
                            self.flush_pending_surrogate();
                            self.skip_ansi_fallback = 0;
                            self.emit_char('\n');
                        }
                        continue;
                    }

                    // Control symbols (non-alphabetic)
                    if !next.is_ascii_alphabetic() {
                        if next == b'\'' {
                            if i + 2 < n {
                                if let (Some(hi), Some(lo)) =
                                    (hex_val(rtf_bytes[i + 1]), hex_val(rtf_bytes[i + 2]))
                                {
                                    i += 3;
                                    if self.can_emit_text() {
                                        if self.skip_ansi_fallback > 0 {
                                            self.skip_ansi_fallback -= 1;
                                        } else {
                                            self.flush_raw_high_buf();
                                            self.hex_buf.push((hi << 4) | lo);
                                        }
                                    }
                                    continue;
                                }
                            }
                            i += 1;
                            continue;
                        }

                        i += 1;
                        if !self.can_emit_text() {
                            continue;
                        }
                        match next {
                            b'\\' | b'{' | b'}' => {
                                if self.skip_ansi_fallback > 0 {
                                    self.skip_ansi_fallback -= 1;
                                } else {
                                    self.flush_text_buffers();
                                    self.flush_pending_surrogate();
                                    self.emit_char(next as char);
                                }
                            }
                            b'~' => {
                                if self.skip_ansi_fallback > 0 {
                                    self.skip_ansi_fallback -= 1;
                                } else {
                                    self.flush_text_buffers();
                                    self.flush_pending_surrogate();
                                    self.emit_char('\u{00A0}');
                                }
                            }
                            b'_' => {
                                if self.skip_ansi_fallback > 0 {
                                    self.skip_ansi_fallback -= 1;
                                } else {
                                    self.flush_text_buffers();
                                    self.flush_pending_surrogate();
                                    self.emit_char('-');
                                }
                            }
                            b'-' => {
                                // Optional hyphen emits nothing.
                            }
                            _ => {}
                        }
                        continue;
                    }

                    // Control word: `[a-zA-Z]+` + optional signed integer + optional single space delimiter.
                    let word_start = i;
                    while i < n && rtf_bytes[i].is_ascii_alphabetic() {
                        i += 1;
                    }
                    let word = std::str::from_utf8(&rtf_bytes[word_start..i]).unwrap_or("");

                    let param_start = i;
                    if i < n
                        && rtf_bytes[i] == b'-'
                        && i + 1 < n
                        && rtf_bytes[i + 1].is_ascii_digit()
                    {
                        i += 1;
                        while i < n && rtf_bytes[i].is_ascii_digit() {
                            i += 1;
                        }
                    } else {
                        while i < n && rtf_bytes[i].is_ascii_digit() {
                            i += 1;
                        }
                    }
                    let param: Option<i64> = if i > param_start {
                        std::str::from_utf8(&rtf_bytes[param_start..i])
                            .ok()
                            .and_then(|s| s.parse::<i64>().ok())
                    } else {
                        None
                    };

                    // Consume the single optional space delimiter after the control word.
                    if i < n && rtf_bytes[i] == b' ' {
                        i += 1;
                    }

                    // `\binN` raw binary data must ALWAYS be consumed before any group logic.
                    if word == "bin" {
                        let count = param.unwrap_or(0).max(0) as usize;
                        let end = i.saturating_add(count).min(n);
                        let raw_bin = &rtf_bytes[i..end];
                        if self.overflow_depth == 0 {
                            if let Some(frame) = self.stack.last_mut() {
                                if let Some(ref mut pict) = frame.pict {
                                    if !pict.overflowed {
                                        if pict.bytes.len().saturating_add(raw_bin.len())
                                            <= MAX_PICT_BYTES
                                        {
                                            pict.bytes.extend_from_slice(raw_bin);
                                        } else {
                                            pict.overflowed = true;
                                        }
                                    }
                                }
                            }
                        }
                        i = end;
                        continue;
                    }

                    if self.overflow_depth == 0 {
                        self.handle_control_word(word, param);
                    }
                }
                b'\r' | b'\n' => {
                    // Raw unescaped CR/LF are ignored per RTF spec and do NOT flush `hex_buf`
                    // so line-wrapped multi-byte `\'hh` runs decode intact.
                    i += 1;
                }
                _ => {
                    if self.overflow_depth == 0 {
                        self.handle_literal_byte(b);
                    }
                    i += 1;
                }
            }
        }
    }

    #[inline]
    fn can_emit_text(&self) -> bool {
        self.overflow_depth == 0
            && self
                .stack
                .last()
                .map(|f| !f.skip_text)
                .unwrap_or(false)
    }

    fn handle_control_word(&mut self, word: &str, param: Option<i64>) {
        if self.stack.is_empty() {
            return;
        }

        // First-control-word destination classification for the current group.
        let (is_first, ignorable_star, in_bg, in_nonshppict) = {
            let f = self.stack.last().unwrap();
            (
                !f.saw_first_control,
                f.ignorable_star,
                f.in_background,
                f.in_nonshppict,
            )
        };
        if is_first {
            let frame = self.stack.last_mut().unwrap();
            frame.saw_first_control = true;
            if ignorable_star {
                match word {
                    "shppict" => {
                        frame.dest_name = Some("shppict");
                        frame.skip_text = true;
                    }
                    "background" => {
                        frame.dest_name = Some("background");
                        frame.in_background = true;
                        frame.skip_text = true;
                    }
                    "shpinst" if in_bg => {
                        // Keep `in_background` & `skip_text` active to parse nested `fillColor`.
                    }
                    "nonshppict" => {
                        frame.dest_name = Some("nonshppict");
                        frame.in_nonshppict = true;
                        frame.skip_text = true;
                    }
                    _ => {
                        frame.skip_text = true;
                    }
                }
            }
        }

        // Destination transitions (works whether first control word or preceded by formatting).
        let should_clear_bg_props = {
            let frame = self.stack.last_mut().unwrap();
            let mut clear_bg_props = false;
            if frame.dest_name.is_none() {
                match word {
                    "colortbl" => {
                        frame.dest_name = Some("colortbl");
                        frame.in_colortbl = true;
                        frame.skip_text = true;
                    }
                    "fonttbl" => {
                        frame.dest_name = Some("fonttbl");
                        frame.in_fonttbl = true;
                        frame.skip_text = true;
                    }
                    "shppict" => {
                        frame.dest_name = Some("shppict");
                        frame.skip_text = true;
                    }
                    "nonshppict" => {
                        frame.dest_name = Some("nonshppict");
                        frame.in_nonshppict = true;
                        frame.skip_text = true;
                    }
                    "pict" => {
                        frame.dest_name = Some("pict");
                        frame.skip_text = true;
                        if self.opts.include_pictures {
                            frame.pict = Some(PictBuilder {
                                in_nonshppict,
                                ..PictBuilder::default()
                            });
                        }
                    }
                    "background" => {
                        frame.dest_name = Some("background");
                        frame.in_background = true;
                        frame.skip_text = true;
                    }
                    "sp" if frame.in_background && self.opts.include_background_color => {
                        frame.dest_name = Some("sp");
                        frame.skip_text = true;
                        clear_bg_props = true;
                    }
                    "sn" if frame.in_background && self.opts.include_background_color => {
                        frame.dest_name = Some("sn");
                        frame.bg_capture_kind = Some(BgCaptureKind::Name);
                        frame.skip_text = true;
                    }
                    "sv" if frame.in_background && self.opts.include_background_color => {
                        frame.dest_name = Some("sv");
                        frame.bg_capture_kind = Some(BgCaptureKind::Value);
                        frame.skip_text = true;
                    }
                    _ if is_non_content_destination(word, param.is_some()) => {
                        frame.skip_text = true;
                    }
                    _ => {}
                }
            }
            clear_bg_props
        };
        if should_clear_bg_props {
            self.bg_sn.clear();
            self.bg_sv.clear();
        }
        if word == "colortbl" {
            self.cur_r = None;
            self.cur_g = None;
            self.cur_b = None;
        }

        // Snapshot flags from current frame before mutating parser-wide state.
        let (in_colortbl, in_fonttbl, in_background, has_pict, skip_text, uc) = {
            let f = self.stack.last().unwrap();
            (
                f.in_colortbl,
                f.in_fonttbl,
                f.in_background,
                f.pict.is_some(),
                f.skip_text,
                f.uc,
            )
        };

        // 1. Inside `\pict`: collect picture metadata.
        if has_pict {
            if let Some(ref mut pict) = self.stack.last_mut().unwrap().pict {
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
            return;
        }

        // 2. Inside `\colortbl`: collect RGB components.
        if in_colortbl {
            match word {
                "red" => {
                    if let Some(v) = param {
                        self.cur_r = Some(v.clamp(0, 255) as u8);
                    }
                }
                "green" => {
                    if let Some(v) = param {
                        self.cur_g = Some(v.clamp(0, 255) as u8);
                    }
                }
                "blue" => {
                    if let Some(v) = param {
                        self.cur_b = Some(v.clamp(0, 255) as u8);
                    }
                }
                _ => {}
            }
            return;
        }

        // 3. Inside `\fonttbl`: map `\fN` to Windows codepage from `\fcharsetN` / `\cpgN`.
        if in_fonttbl {
            match word {
                "f" => {
                    if let Some(fid) = param {
                        if self.fonttbl_cur_font.is_some() {
                            self.commit_fonttbl_entry();
                        }
                        self.fonttbl_cur_font = Some(fid as i32);
                        self.fonttbl_cur_cpg = None;
                    }
                }
                "fcharset" => {
                    if let Some(cs) = param {
                        self.fonttbl_cur_cpg = fcharset_to_codepage(cs as i32);
                    }
                }
                "cpg" => {
                    if let Some(cp) = param {
                        if cp > 0 {
                            self.fonttbl_cur_cpg = Some(cp as u32);
                        }
                    }
                }
                _ => {}
            }
            return;
        }

        // 4. Inside `\background`: support direct `\fillColorN` control word.
        if in_background {
            if self.opts.include_background_color && word.eq_ignore_ascii_case("fillcolor") {
                if let Some(val) = param {
                    self.doc_background_argb = Some(colorref_to_argb(val));
                }
            }
            return;
        }

        // 5. Document/group encoding & formatting controls.
        match word {
            "ansicpg" => {
                if let Some(cp) = param {
                    if cp > 0 {
                        self.flush_text_buffers();
                        self.doc_cpg = cp as u32;
                    }
                }
                return;
            }
            "mac" => {
                self.flush_text_buffers();
                self.doc_cpg = 10000;
                return;
            }
            "pc" | "pca" => {
                self.flush_text_buffers();
                self.doc_cpg = 1252;
                return;
            }
            "deff" => {
                if let Some(fid) = param {
                    self.default_font_id = Some(fid as i32);
                }
                return;
            }
            "uc" => {
                if let Some(u) = param {
                    self.stack.last_mut().unwrap().uc = u.max(0) as usize;
                }
                return;
            }
            "f" => {
                if let Some(fid) = param {
                    self.flush_text_buffers();
                    self.stack.last_mut().unwrap().font_id = Some(fid as i32);
                }
                return;
            }
            _ => {}
        }

        if skip_text {
            return;
        }

        // 6. Background color tracking on visible groups.
        if self.opts.include_background_color {
            match word {
                "cb" | "chcbpat" | "highlight" => {
                    let idx = param.unwrap_or(0);
                    let frame = self.stack.last_mut().unwrap();
                    if idx > 0 {
                        let idx_u = idx as usize;
                        frame.char_bg_idx = Some(idx_u);
                        if self.fallback_bg_idx.is_none() {
                            self.fallback_bg_idx = Some(idx_u);
                        }
                    } else {
                        frame.char_bg_idx = None;
                    }
                    return;
                }
                "cbpat" => {
                    let idx = param.unwrap_or(0);
                    let frame = self.stack.last_mut().unwrap();
                    if idx > 0 {
                        let idx_u = idx as usize;
                        frame.para_bg_idx = Some(idx_u);
                        if self.fallback_bg_idx.is_none() {
                            self.fallback_bg_idx = Some(idx_u);
                        }
                    } else {
                        frame.para_bg_idx = None;
                    }
                    return;
                }
                "plain" => {
                    self.stack.last_mut().unwrap().char_bg_idx = None;
                    return;
                }
                "pard" => {
                    self.stack.last_mut().unwrap().para_bg_idx = None;
                    return;
                }
                _ => {}
            }
        }

        // 7. Unicode escape `\uN`.
        if word == "u" {
            if let Some(n) = param {
                self.emit_unicode_escape(n);
                self.skip_ansi_fallback = uc;
            }
            return;
        }

        // 8. Text-emitting control words.
        let emitted = match word {
            "par" | "line" | "row" | "page" => Some('\n'),
            "tab" | "cell" => Some('\t'),
            "emdash" => Some('—'),
            "endash" => Some('–'),
            "emspace" => Some('\u{2003}'),
            "enspace" => Some('\u{2002}'),
            "qmspace" => Some('\u{2005}'),
            "lquote" => Some('‘'),
            "rquote" => Some('’'),
            "ldblquote" => Some('“'),
            "rdblquote" => Some('”'),
            "bullet" => Some('•'),
            _ => None,
        };
        if let Some(ch) = emitted {
            self.flush_text_buffers();
            self.flush_pending_surrogate();
            self.skip_ansi_fallback = 0;
            self.emit_char(ch);
        }
    }

    fn handle_literal_byte(&mut self, b: u8) {
        if self.stack.is_empty() {
            // Ignore preamble/postamble bytes outside root `{...}` (e.g. leading/trailing whitespace).
            return;
        }

        // 1. Inside `\pict`: accumulate hex nibbles.
        if let Some(frame) = self.stack.last_mut() {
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
                return;
            }
        }

        let (in_colortbl, in_fonttbl, bg_capture_kind, skip_text) = {
            let f = self.stack.last().unwrap();
            (f.in_colortbl, f.in_fonttbl, f.bg_capture_kind, f.skip_text)
        };

        // 2. Inside `\colortbl`: `;` terminates each color entry.
        if in_colortbl {
            if b == b';' {
                self.commit_colortbl_entry();
            }
            return;
        }

        // 3. Inside `\fonttbl`: `;` terminates each font entry.
        if in_fonttbl {
            if b == b';' {
                self.commit_fonttbl_entry();
            }
            return;
        }

        // 4. Inside `{\*\background ...}` `{\sn ...}` / `{\sv ...}` shape property capture.
        if let Some(kind) = bg_capture_kind {
            if b.is_ascii() {
                let target = match kind {
                    BgCaptureKind::Name => &mut self.bg_sn,
                    BgCaptureKind::Value => &mut self.bg_sv,
                };
                if target.len() < MAX_BG_PROP_BYTES {
                    target.push(b as char);
                }
            }
            return;
        }

        if skip_text {
            return;
        }

        // 5. Visible body byte.
        if self.skip_ansi_fallback > 0 {
            self.skip_ansi_fallback -= 1;
            return;
        }

        if b < 0x80 {
            self.flush_text_buffers();
            self.flush_pending_surrogate();
            self.emit_char(b as char);
        } else {
            self.flush_hex_buf();
            self.raw_high_buf.push(b);
        }
    }

    fn finish(mut self) -> RtfAnalyzeResult {
        self.flush_text_buffers();
        self.flush_pending_surrogate();

        // Finalize any unclosed `\pict` groups gracefully on truncated RTF input.
        while let Some(frame) = self.stack.pop() {
            if let Some(pict) = frame.pict {
                finalize_pict(pict, &self.stack, &mut self.pictures);
            }
        }

        let background_argb = if self.opts.include_background_color {
            let from_text = self
                .first_text_bg_idx
                .filter(|&idx| idx > 0)
                .and_then(|idx| self.colortbl.get(idx).copied().flatten());
            let from_fallback = if !self.saw_visible_text {
                self.fallback_bg_idx
                    .filter(|&idx| idx > 0)
                    .and_then(|idx| self.colortbl.get(idx).copied().flatten())
            } else {
                None
            };
            from_text.or(self.doc_background_argb).or(from_fallback)
        } else {
            None
        };

        let search_tokens = if self.opts.include_search_tokens {
            let src = self.search_text_buf.as_deref().unwrap_or(&self.plain_text);
            Some(crate::bigbang::build_search_tokens(src))
        } else {
            None
        };

        let (big_bang, big_bang_analyzed_text) = if let Some(max_chars) = self.opts.big_bang_max_chars
        {
            let analyzed = slice_utf16_clean_boundary(&self.plain_text, max_chars);
            let bb_opts = self.opts.big_bang_options.clone().unwrap_or_default();
            let result = crate::bigbang::tokenize_big_bang(analyzed, &bb_opts);
            (Some(result), Some(analyzed.to_string()))
        } else {
            (None, None)
        };

        let truncated = self.total_plain_chars > self.plain_text_utf16;

        RtfAnalyzeResult {
            plain_text: self.plain_text,
            total_plain_chars: self.total_plain_chars,
            truncated,
            background_argb,
            pictures: self.pictures,
            search_tokens,
            big_bang,
            big_bang_analyzed_text,
        }
    }
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn colorref_to_argb(colorref: i64) -> i32 {
    let v = (colorref as u32) & 0x00FF_FFFF;
    let r = v & 0xFF;
    let g = (v >> 8) & 0xFF;
    let b = (v >> 16) & 0xFF;
    (0xFF00_0000u32 | (r << 16) | (g << 8) | b) as i32
}

fn fcharset_to_codepage(fcharset: i32) -> Option<u32> {
    match fcharset {
        0 => Some(1252),
        1 => None, // DEFAULT_CHARSET: inherit document `\ansicpg`
        77 => Some(10000),
        128 => Some(932),
        129 | 130 => Some(949),
        134 => Some(936),
        136 => Some(950),
        161 => Some(1253),
        162 => Some(1254),
        163 => Some(1258),
        177 => Some(1255),
        178 => Some(1256),
        186 => Some(1257),
        204 => Some(1251),
        222 => Some(874),
        238 => Some(1250),
        _ => None,
    }
}

fn is_non_content_destination(word: &str, has_param: bool) -> bool {
    match word {
        "fonttbl" | "colortbl" | "stylesheet" | "info" | "pict" | "object" | "objdata"
        | "themedata" | "colorschememapping" | "latentstyles" | "datastore" | "xmlnstbl"
        | "listtable" | "listoverridetable" | "revtbl" | "rsidtbl" | "mmathPr" | "fldinst"
        | "generator" | "filetbl" | "pgdsctbl" | "header" | "headerl" | "headerr" | "headerf"
        | "footer" | "footerl" | "footerr" | "footerf" | "footnote" | "author" | "operator"
        | "creatim" | "revtim" | "printim" | "buptim" | "title" | "subject" | "manager"
        | "company" | "category" | "keywords" | "doccomm" | "hlinkbase" | "blipuid"
        | "nonshppict" | "expandedcolortbl" | "shppict" | "background" | "picprop" | "panose"
        | "falt" | "fontemb" | "fontfile" | "datafield" | "objclass" | "objname" => true,
        // `\csN`/`\dsN`/`\tsN` with a numeric parameter outside `\stylesheet` / `\*` are style
        // references applied to visible runs (e.g. Word hyperlinks `{\cs16\ul Click here}`).
        "cs" | "ds" | "ts" => !has_param,
        _ => false,
    }
}

fn finalize_pict(
    pict: PictBuilder,
    stack: &[GroupState],
    results: &mut Vec<RtfExtractedPicture>,
) {
    let parent_saw_shppict = stack.iter().rev().take(3).any(|f| f.saw_shppict_child);
    let skip_dup = pict.in_nonshppict && parent_saw_shppict;
    if skip_dup || pict.overflowed || pict.bytes.is_empty() {
        return;
    }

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
                (
                    pict.bytes,
                    "application/octet-stream".to_string(),
                    "bin".to_string(),
                )
            }
        }
    };

    let idx = results.len();
    let hash = sha256_hex(&final_bytes);
    let b64 = base64::engine::general_purpose::STANDARD;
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

#[cfg(test)]
mod tests {
    use super::*;

    const TINY_PNG: &[u8] = &[
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00,
        0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49,
        0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];

    fn to_hex(bytes: &[u8]) -> String {
        let mut s = String::with_capacity(bytes.len() * 2);
        for &b in bytes {
            use std::fmt::Write;
            let _ = write!(&mut s, "{:02x}", b);
        }
        s
    }

    #[test]
    fn extracts_cjk_unicode_and_surrogate_pair_emoji() {
        // \u20013? = '中', \u25991? = '文', \u-10179?\u-8688? = U+1F610 ('😐')
        let rtf = br"{\rtf1\ansi\ansicpg1252\uc1 \u20013?\u25991? \u-10179?\u-8688?!}";
        let res = analyze_rtf(rtf, &RtfAnalyzeOptions::default());
        assert_eq!(res.plain_text, "中文 😐!");
        // UTF-16 code units: 中(1) + 文(1) + ' '(1) + 😐(2) + !(1) = 6
        assert_eq!(res.total_plain_chars, 6);
        assert!(!res.truncated);
    }

    #[test]
    fn handles_uc2_multibyte_ansi_fallback_skipping() {
        // \uc2 skips two `\'hh` fallback bytes after `\u20013` ('中').
        let rtf = br"{\rtf1\ansi\ansicpg936\uc2\u20013\'d6\'d0OK}";
        assert_eq!(extract_rtf_plain_text(rtf), "中OK");
    }

    #[test]
    fn decodes_gbk_hex_escapes_and_font_fcharset() {
        // Explicit \ansicpg936 with line-wrapped `\'hh` sequence ("你好").
        let rtf_cpg = b"{\\rtf1\\ansi\\ansicpg936 \\'c4\r\n\\'e3\\'ba\\'c3}";
        assert_eq!(extract_rtf_plain_text(rtf_cpg), "你好");

        // Per-font \fcharset134 -> CP936 without \ansicpg936.
        let rtf_font =
            br"{\rtf1\ansi\deff0{\fonttbl{\f0\fnil\fcharset134 PingFang SC;}{\f1\fswiss\fcharset0 Arial;}}\f0 \'c4\'e3\'ba\'c3 \f1 caf\'e9}";
        assert_eq!(extract_rtf_plain_text(rtf_font), "你好 café");
    }

    #[test]
    fn preserves_raw_utf8_and_ansi_high_bytes_and_skips_outer_whitespace() {
        let mut ansi = b"{\\rtf1\\ansi\\ansicpg1252 caf".to_vec();
        ansi.push(0xE9);
        ansi.push(b'}');
        assert_eq!(extract_rtf_plain_text(&ansi), "café");

        let utf8 = "{\\rtf1\\ansi valid UTF-8 你好}".as_bytes();
        assert_eq!(extract_rtf_plain_text(utf8), "valid UTF-8 你好");

        let padded = b"\t \r\n{\\rtf1\\ansi\\deff0 code\\tab  value\\line\\line end}\r\n \t";
        assert_eq!(extract_rtf_plain_text(padded), "code\t value\n\nend");
    }

    #[test]
    fn decodes_control_symbols_and_skips_non_content_destinations() {
        let rtf = concat!(
            r"{\rtf1\ansi",
            r"{\*\generator Msftedit 5.41;}",
            r"{\info{\title Hidden}{\author Bob}}",
            r"{\stylesheet{\s0 Normal;}{\*\cs10 Default Paragraph Font;}}",
            r"{\header Header text}{\footer Footer text}",
            r#"{\field{\*\fldinst HYPERLINK "https://example.com"}{\fldrslt Click}}"#,
            r" \emdash\endash\lquote a\rquote\ldblquote b\rdblquote\bullet",
            r"  \\\{\}\~\_\-",
            "\\\nNextLine}"
        );
        assert_eq!(
            extract_rtf_plain_text(rtf.as_bytes()),
            "Click —–‘a’“b”• \\{}\u{00A0}-\nNextLine"
        );
    }

    #[test]
    fn extracts_background_color_from_colortbl_and_background_destination() {
        // \cb1 -> RGB(30, 40, 50) = 0xFF1E2832
        let rtf_cb1 =
            br"{\rtf1\ansi{\colortbl;\red30\green40\blue50;\red255\green255\blue0;}\cb1 Hello}";
        let res1 = analyze_rtf(
            rtf_cb1,
            &RtfAnalyzeOptions {
                include_background_color: true,
                ..Default::default()
            },
        );
        assert_eq!(res1.plain_text, "Hello");
        assert_eq!(res1.background_argb, Some(0xFF1E_2832u32 as i32));

        // \highlight2 -> RGB(255, 255, 0) = 0xFFFFFF00
        let rtf_hl2 =
            br"{\rtf1\ansi{\colortbl;\red30\green40\blue50;\red255\green255\blue0;}\highlight2 World}";
        let res2 = analyze_rtf(
            rtf_hl2,
            &RtfAnalyzeOptions {
                include_background_color: true,
                ..Default::default()
            },
        );
        assert_eq!(res2.background_argb, Some(0xFFFF_FF00u32 as i32));

        // \cb0 (auto) must NOT override transparent.
        let rtf_cb0 = br"{\rtf1\ansi{\colortbl;\red255\green0\blue0;}\cb0 Plain}";
        let res0 = analyze_rtf(
            rtf_cb0,
            &RtfAnalyzeOptions {
                include_background_color: true,
                ..Default::default()
            },
        );
        assert_eq!(res0.background_argb, None);

        // `{\*\background ...}` shape `fillColor` COLORREF 65535 (0x0000FFFF -> R=255,G=255,B=0).
        let rtf_bg_dest =
            br"{\rtf1\ansi{\*\background{\shp{\*\shpinst{\sp{\sn fillColor}{\sv 65535}}}}}Body}";
        let res_bg = analyze_rtf(
            rtf_bg_dest,
            &RtfAnalyzeOptions {
                include_background_color: true,
                ..Default::default()
            },
        );
        assert_eq!(res_bg.plain_text, "Body");
        assert_eq!(res_bg.background_argb, Some(0xFFFF_FF00u32 as i32));
    }

    #[test]
    fn extracts_png_picture_and_text_in_single_pass_with_shppict_dedup() {
        let hex_png = to_hex(TINY_PNG);
        let rtf = format!(
            concat!(
                r"{{\rtf1\ansi Before ",
                r"{{\*\shppict{{\pict\pngblip\picw1\pich1 {{\*\blipuid 01020304}} {}}}}}",
                r"{{\nonshppict{{\pict\wmetafile8 01000900}}}}",
                r"After}}"
            ),
            hex_png
        );

        let res = analyze_rtf(
            rtf.as_bytes(),
            &RtfAnalyzeOptions {
                include_pictures: true,
                ..Default::default()
            },
        );
        assert_eq!(res.plain_text, "Before After");
        assert_eq!(res.pictures.len(), 1);
        assert_eq!(res.pictures[0].mime_type, "image/png");
        assert_eq!(res.pictures[0].extension, "png");
        assert_eq!(res.pictures[0].width_px, Some(1));
        assert_eq!(res.pictures[0].height_px, Some(1));
        assert_eq!(res.pictures[0].size_bytes, TINY_PNG.len());
        let decoded = base64::engine::general_purpose::STANDARD
            .decode(&res.pictures[0].data_base64)
            .unwrap();
        assert_eq!(decoded, TINY_PNG);

        // When `include_pictures` is false, pictures are skipped cleanly without leaking hex.
        let res_no_pic = analyze_rtf(rtf.as_bytes(), &RtfAnalyzeOptions::default());
        assert_eq!(res_no_pic.plain_text, "Before After");
        assert!(res_no_pic.pictures.is_empty());
    }

    #[test]
    fn supports_bin_raw_bytes_inside_pict_containing_braces() {
        let mut rtf = Vec::new();
        rtf.extend_from_slice(b"{\\rtf1\\ansi Start{\\pict\\pngblip\\bin");
        let payload = b"\x89PNG\r\n\x1a\n{}\\\x00";
        rtf.extend_from_slice(payload.len().to_string().as_bytes());
        rtf.push(b' ');
        rtf.extend_from_slice(payload);
        rtf.extend_from_slice(b"}End}");

        let res = analyze_rtf(
            &rtf,
            &RtfAnalyzeOptions {
                include_pictures: true,
                ..Default::default()
            },
        );
        assert_eq!(res.plain_text, "StartEnd");
        assert_eq!(res.pictures.len(), 1);
        assert_eq!(res.pictures[0].size_bytes, payload.len());
    }

    #[test]
    fn truncates_plain_text_by_utf16_while_keeping_exact_total_plain_chars() {
        // "abcd😐ef" has UTF-16 length: 4 + 2 + 2 = 8.
        // With max_plain_chars = 5, '😐' (2 units) would exceed 5, so plain_text stops at "abcd" (4 units),
        // never skipping '😐' to append 'e', while total_plain_chars is exact 8!
        let rtf = br"{\rtf1\ansi abcd\u-10179?\u-8688?ef}";
        let res = analyze_rtf(
            rtf,
            &RtfAnalyzeOptions {
                max_plain_chars: Some(5),
                ..Default::default()
            },
        );
        assert_eq!(res.plain_text, "abcd");
        assert_eq!(res.total_plain_chars, 8);
        assert!(res.truncated);
    }

    #[test]
    fn fuses_big_bang_and_search_tokens_in_one_call() {
        let rtf = "{\\rtf1\\ansi 验证码 849201，查看 https://example.com/docs\\par 第二行内容测试。}";
        let res = analyze_rtf(
            rtf.as_bytes(),
            &RtfAnalyzeOptions {
                include_search_tokens: true,
                big_bang_max_chars: Some(32),
                ..Default::default()
            },
        );
        let search = res.search_tokens.as_deref().unwrap_or("");
        assert!(search.contains("849201"));
        assert!(search.contains("https://example.com/docs"));

        let bb = res.big_bang.as_ref().expect("big_bang should be populated");
        let analyzed = res
            .big_bang_analyzed_text
            .as_deref()
            .expect("big_bang_analyzed_text should be populated");
        assert!(analyzed.encode_utf16().count() <= 32);
        assert!(!bb.tokens.is_empty());
    }

    #[test]
    fn slice_utf16_clean_boundary_prefers_newline_and_preserves_surrogates() {
        let text = "第一行内容在这里。\n第二行非常长的内容一直延续到后面没有任何换行符直到末尾";
        let sliced = slice_utf16_clean_boundary(text, 16);
        assert_eq!(sliced, "第一行内容在这里。\n");

        // Never splits an astral emoji at boundary.
        let emoji_text = "abc😐xyz";
        assert_eq!(slice_utf16_clean_boundary(emoji_text, 4), "abc");
        assert_eq!(slice_utf16_clean_boundary(emoji_text, 5), "abc😐");
    }

    #[test]
    fn panic_safe_on_malformed_and_unbalanced_inputs() {
        let cases: &[&[u8]] = &[
            b"",
            b"}}}}}",
            b"{\\rtf1 unclosed \\",
            b"{\\rtf1 trailing hex \\' \\'a",
            b"{\\rtf1 \\bin999999999999999999 abc}",
            b"{\\rtf1 \\cb999999999999 \\u-10179?}",
            b"{\\rtf1 \\u-8688? \\u-10179?A}",
        ];
        for &case in cases {
            let _ = analyze_rtf(
                case,
                &RtfAnalyzeOptions {
                    include_pictures: true,
                    include_background_color: true,
                    ..Default::default()
                },
            );
        }

        // Deeply nested braces beyond MAX_BRACE_DEPTH must not stack-overflow or OOM.
        let mut deep = vec![b'{'; 6000];
        deep.extend_from_slice(b"\\rtf1 deep");
        deep.extend(std::iter::repeat(b'}').take(6000));
        let _ = extract_rtf_plain_text(&deep);
    }
}
