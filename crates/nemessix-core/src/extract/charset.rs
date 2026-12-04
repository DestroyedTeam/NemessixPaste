//! Clipboard HTML byte-stream charset detection & decoding, plus Windows codepage decoding
//! shared by the streaming RTF parser.
//!
//! Mirrors `HtmlClipboardDecoder.kt` with an exact 5-step resolution order:
//! 1. Empty input -> UTF-8 (`source: "empty"`).
//! 2. Leading BOM (`UTF-32BE`, `UTF-32LE`, `UTF-8`, `UTF-16BE`, `UTF-16LE`) — stripped!
//! 3. In-document declaration in the first 4096 bytes (`<?xml encoding="…"?>` then `<meta … charset=…>`).
//! 4. Caller-supplied `known_charset` (e.g. X11 target parameter), guarded against lying wide-charset labels.
//! 5. Statistical content detection via `chardetng::EncodingDetector`.
//! 6. Lossy UTF-8 fallback.

use encoding_rs::Encoding;
use once_cell::sync::Lazy;
use regex::Regex;
use serde::{Deserialize, Serialize};

/// Only the document head matters for a charset declaration; scan a bounded prefix.
const DECLARATION_SCAN_LIMIT: usize = 4096;

/// `encoding="x"` from an `<?xml … ?>` prolog.
static RE_XML_ENCODING: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?i)<\?xml[^>]*\bencoding\s*=\s*["']([a-zA-Z0-9_\-:.]+)["']"#)
        .expect("valid XML encoding regex")
});

/// `charset="x"` / `charset='x'` / `charset=x` anchored inside a `<meta>` tag so literal
/// `"charset=gbk"` text in the body is never mistaken for a declaration.
static RE_META_CHARSET: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?i)<meta[^>]{0,256}?charset\s*=\s*["']?\s*([a-zA-Z0-9_\-:.]+)"#)
        .expect("valid meta charset regex")
});

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DecodedHtmlResult {
    pub text: String,
    pub detected_charset: String,
    pub source: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ResolvedEncoding {
    Utf32Be,
    Utf32Le,
    Utf16Be,
    Utf16Le,
    Iso8859_1,
    EncodingRs(&'static Encoding),
}

impl ResolvedEncoding {
    fn name(self) -> &'static str {
        match self {
            Self::Utf32Be => "UTF-32BE",
            Self::Utf32Le => "UTF-32LE",
            Self::Utf16Be => "UTF-16BE",
            Self::Utf16Le => "UTF-16LE",
            Self::Iso8859_1 => "ISO-8859-1",
            Self::EncodingRs(enc) => enc.name(),
        }
    }

    fn decode(self, bytes: &[u8]) -> String {
        match self {
            Self::Utf32Be => decode_utf32(bytes, true),
            Self::Utf32Le => decode_utf32(bytes, false),
            Self::Utf16Be => encoding_rs::UTF_16BE
                .decode_without_bom_handling(bytes)
                .0
                .into_owned(),
            Self::Utf16Le => encoding_rs::UTF_16LE
                .decode_without_bom_handling(bytes)
                .0
                .into_owned(),
            Self::Iso8859_1 => bytes.iter().map(|&b| b as char).collect(),
            Self::EncodingRs(enc) => enc.decode_without_bom_handling(bytes).0.into_owned(),
        }
    }
}

/// Pure-Rust UTF-32 decoder supporting both big-endian and little-endian streams.
/// Invalid scalar values and truncated trailing bytes are replaced with `U+FFFD`.
fn decode_utf32(slice: &[u8], big_endian: bool) -> String {
    let mut out = String::with_capacity(slice.len() / 4);
    let mut chunks = slice.chunks_exact(4);
    for chunk in &mut chunks {
        let arr: [u8; 4] = [chunk[0], chunk[1], chunk[2], chunk[3]];
        let code = if big_endian {
            u32::from_be_bytes(arr)
        } else {
            u32::from_le_bytes(arr)
        };
        out.push(char::from_u32(code).unwrap_or(char::REPLACEMENT_CHARACTER));
    }
    if !chunks.remainder().is_empty() {
        out.push(char::REPLACEMENT_CHARACTER);
    }
    out
}

fn detect_bom(bytes: &[u8]) -> Option<(ResolvedEncoding, usize)> {
    if bytes.starts_with(&[0x00, 0x00, 0xFE, 0xFF]) {
        return Some((ResolvedEncoding::Utf32Be, 4));
    }
    if bytes.starts_with(&[0xFF, 0xFE, 0x00, 0x00]) {
        return Some((ResolvedEncoding::Utf32Le, 4));
    }
    if bytes.starts_with(&[0xEF, 0xBB, 0xBF]) {
        return Some((ResolvedEncoding::EncodingRs(encoding_rs::UTF_8), 3));
    }
    if bytes.starts_with(&[0xFE, 0xFF]) {
        return Some((ResolvedEncoding::Utf16Be, 2));
    }
    if bytes.starts_with(&[0xFF, 0xFE]) {
        return Some((ResolvedEncoding::Utf16Le, 2));
    }
    None
}

fn resolve_encoding(label: &str) -> Option<ResolvedEncoding> {
    let trimmed = label.trim();
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    match lower.as_str() {
        "utf-32" | "utf32" | "utf-32be" | "utf32be" | "csutf32" | "csutf32be"
        | "x-utf-32be-bom" => Some(ResolvedEncoding::Utf32Be),
        "utf-32le" | "utf32le" | "csutf32le" | "x-utf-32le-bom" => Some(ResolvedEncoding::Utf32Le),
        // Match Java's `Charset.forName("UTF-16")` default (big-endian when no BOM is present).
        "utf-16" | "utf16" | "utf-16be" | "utf16be" | "unicodebig" | "unicodebigunmarked"
        | "csunicode" => Some(ResolvedEncoding::Utf16Be),
        "utf-16le" | "utf16le" | "unicodelittle" | "unicodelittleunmarked" => {
            Some(ResolvedEncoding::Utf16Le)
        }
        // Exact ISO-8859-1 (1:1 Latin-1) matches Java's `Charsets.ISO_8859_1`.
        "iso-8859-1" | "iso8859-1" | "iso88591" | "iso_8859-1" | "iso_8859-1:1987"
        | "latin1" | "latin-1" | "l1" | "ibm819" | "cp819" => Some(ResolvedEncoding::Iso8859_1),
        // Common Windows / Java codepage aliases not in WHATWG label table.
        "cp936" | "ms936" | "windows-936" => Some(ResolvedEncoding::EncodingRs(encoding_rs::GB18030)),
        "cp950" | "ms950" | "windows-950" => Some(ResolvedEncoding::EncodingRs(encoding_rs::BIG5)),
        "cp932" | "ms932" | "windows-932" => {
            Some(ResolvedEncoding::EncodingRs(encoding_rs::SHIFT_JIS))
        }
        "cp949" | "ms949" | "windows-949" => Some(ResolvedEncoding::EncodingRs(encoding_rs::EUC_KR)),
        _ => Encoding::for_label(trimmed.as_bytes()).map(ResolvedEncoding::EncodingRs),
    }
}

fn resolve_declared_encoding(bytes: &[u8]) -> Option<ResolvedEncoding> {
    let head_len = bytes.len().min(DECLARATION_SCAN_LIMIT);
    // Lenient 1:1 Latin-1 projection so ASCII declarations are readable regardless of real encoding.
    let head: String = bytes[..head_len].iter().map(|&b| b as char).collect();

    let label = RE_XML_ENCODING
        .captures(&head)
        .and_then(|c| c.get(1))
        .or_else(|| RE_META_CHARSET.captures(&head).and_then(|c| c.get(1)))
        .map(|m| m.as_str())?;

    resolve_encoding(label)
}

/// Guards against lying wide-charset transport labels (e.g. AWT/JBR advertising
/// `text/html;charset=UTF-16` while delivering UTF-8 bytes).
fn is_plausible_label(label: &str, bytes: &[u8]) -> bool {
    let upper = label.trim().to_ascii_uppercase();
    if !upper.starts_with("UTF-16")
        && !upper.starts_with("UTF-32")
        && !upper.starts_with("UTF16")
        && !upper.starts_with("UTF32")
    {
        return true;
    }
    bytes.len() < 2 || bytes[0] == 0 || bytes[1] == 0
}

fn detect_by_content(bytes: &[u8]) -> Option<&'static Encoding> {
    let mut detector = chardetng::EncodingDetector::new();
    detector.feed(bytes, true);
    let (enc, assessed) = detector.guess_assess(None, true);
    if assessed {
        Some(enc)
    } else {
        None
    }
}

/// Decode raw clipboard `text/html` bytes into a UTF-8 `String` with charset provenance.
pub fn decode_html_bytes(bytes: &[u8], known_charset: Option<&str>) -> DecodedHtmlResult {
    // 1. Empty input.
    if bytes.is_empty() {
        return DecodedHtmlResult {
            text: String::new(),
            detected_charset: "UTF-8".to_string(),
            source: "empty".to_string(),
        };
    }

    // 2. Leading BOM (stripped).
    if let Some((enc, bom_len)) = detect_bom(bytes) {
        return DecodedHtmlResult {
            text: enc.decode(&bytes[bom_len..]),
            detected_charset: enc.name().to_string(),
            source: "bom".to_string(),
        };
    }

    // 3. In-document declaration (`<?xml encoding>` or `<meta charset>`).
    if let Some(enc) = resolve_declared_encoding(bytes) {
        return DecodedHtmlResult {
            text: enc.decode(bytes),
            detected_charset: enc.name().to_string(),
            source: "declared".to_string(),
        };
    }

    // 4. Caller-supplied `known_charset` (when plausible and recognized).
    if let Some(label) = known_charset.map(str::trim).filter(|s| !s.is_empty()) {
        if is_plausible_label(label, bytes) {
            if let Some(enc) = resolve_encoding(label) {
                return DecodedHtmlResult {
                    text: enc.decode(bytes),
                    detected_charset: enc.name().to_string(),
                    source: "known".to_string(),
                };
            }
        }
    }

    // 5. Statistical content detection via `chardetng`.
    if let Some(enc) = detect_by_content(bytes) {
        return DecodedHtmlResult {
            text: enc.decode_without_bom_handling(bytes).0.into_owned(),
            detected_charset: enc.name().to_string(),
            source: "detected".to_string(),
        };
    }

    // 6. Lossy UTF-8 fallback.
    DecodedHtmlResult {
        text: String::from_utf8_lossy(bytes).into_owned(),
        detected_charset: "UTF-8".to_string(),
        source: "fallback".to_string(),
    }
}

/// Decode a byte slice using a Windows codepage identifier (`\ansicpgN` / `\fcharsetN` in RTF).
pub fn decode_with_windows_codepage(bytes: &[u8], cpg: u32) -> String {
    if bytes.is_empty() {
        return String::new();
    }
    if cpg == 28591 {
        return bytes.iter().map(|&b| b as char).collect();
    }
    let enc: &'static Encoding = match cpg {
        65001 => encoding_rs::UTF_8,
        936 | 54936 => encoding_rs::GB18030,
        950 => encoding_rs::BIG5,
        932 => encoding_rs::SHIFT_JIS,
        949 | 1361 => encoding_rs::EUC_KR,
        1250 => encoding_rs::WINDOWS_1250,
        1251 => encoding_rs::WINDOWS_1251,
        1252 => encoding_rs::WINDOWS_1252,
        1253 => encoding_rs::WINDOWS_1253,
        1254 => encoding_rs::WINDOWS_1254,
        1255 => encoding_rs::WINDOWS_1255,
        1256 => encoding_rs::WINDOWS_1256,
        1257 => encoding_rs::WINDOWS_1257,
        1258 => encoding_rs::WINDOWS_1258,
        874 => encoding_rs::WINDOWS_874,
        10000 => encoding_rs::MACINTOSH,
        20866 => encoding_rs::KOI8_R,
        21866 => encoding_rs::KOI8_U,
        20932 => encoding_rs::EUC_JP,
        50220 => encoding_rs::ISO_2022_JP,
        _ => encoding_rs::WINDOWS_1252,
    };
    enc.decode_without_bom_handling(bytes).0.into_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn encode_utf16_le(s: &str, with_bom: bool) -> Vec<u8> {
        let mut out = Vec::with_capacity(s.len() * 2 + 2);
        if with_bom {
            out.extend_from_slice(&[0xFF, 0xFE]);
        }
        for unit in s.encode_utf16() {
            out.extend_from_slice(&unit.to_le_bytes());
        }
        out
    }

    fn encode_utf16_be(s: &str, with_bom: bool) -> Vec<u8> {
        let mut out = Vec::with_capacity(s.len() * 2 + 2);
        if with_bom {
            out.extend_from_slice(&[0xFE, 0xFF]);
        }
        for unit in s.encode_utf16() {
            out.extend_from_slice(&unit.to_be_bytes());
        }
        out
    }

    fn encode_utf32_be(s: &str, with_bom: bool) -> Vec<u8> {
        let mut out = Vec::with_capacity(s.len() * 4 + 4);
        if with_bom {
            out.extend_from_slice(&[0x00, 0x00, 0xFE, 0xFF]);
        }
        for ch in s.chars() {
            out.extend_from_slice(&(ch as u32).to_be_bytes());
        }
        out
    }

    fn encode_utf32_le(s: &str, with_bom: bool) -> Vec<u8> {
        let mut out = Vec::with_capacity(s.len() * 4 + 4);
        if with_bom {
            out.extend_from_slice(&[0xFF, 0xFE, 0x00, 0x00]);
        }
        for ch in s.chars() {
            out.extend_from_slice(&(ch as u32).to_le_bytes());
        }
        out
    }

    fn encode_latin1(s: &str) -> Vec<u8> {
        s.chars()
            .map(|c| {
                assert!((c as u32) <= 0xFF, "non-Latin-1 char in test");
                c as u8
            })
            .collect()
    }

    #[test]
    fn decodes_utf8_without_declaration() {
        let html = "<html><body><p>你好，世界 — IDEA</p></body></html>";
        let res = decode_html_bytes(html.as_bytes(), None);
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "UTF-8");
        assert_eq!(res.source, "detected");
    }

    #[test]
    fn honors_utf8_bom_and_strips_it() {
        let html = "<html><body>héllo</body></html>";
        let mut bytes = vec![0xEF, 0xBB, 0xBF];
        bytes.extend_from_slice(html.as_bytes());

        let res = decode_html_bytes(&bytes, None);
        assert_eq!(res.text, html);
        assert_eq!(res.text.chars().next(), Some('<'));
        assert_eq!(res.detected_charset, "UTF-8");
        assert_eq!(res.source, "bom");
    }

    #[test]
    fn honors_utf16le_and_utf16be_bom() {
        let html = "<html><body><p>Привет, мир</p></body></html>";

        let res_le = decode_html_bytes(&encode_utf16_le(html, true), None);
        assert_eq!(res_le.text, html);
        assert_eq!(res_le.detected_charset, "UTF-16LE");
        assert_eq!(res_le.source, "bom");

        let res_be = decode_html_bytes(&encode_utf16_be(html, true), None);
        assert_eq!(res_be.text, html);
        assert_eq!(res_be.detected_charset, "UTF-16BE");
        assert_eq!(res_be.source, "bom");
    }

    #[test]
    fn honors_utf32be_and_utf32le_bom() {
        let html = "<html><body>你好 🚀 café</body></html>";

        let res_be = decode_html_bytes(&encode_utf32_be(html, true), None);
        assert_eq!(res_be.text, html);
        assert_eq!(res_be.detected_charset, "UTF-32BE");
        assert_eq!(res_be.source, "bom");

        let res_le = decode_html_bytes(&encode_utf32_le(html, true), None);
        assert_eq!(res_le.text, html);
        assert_eq!(res_le.detected_charset, "UTF-32LE");
        assert_eq!(res_le.source, "bom");
    }

    #[test]
    fn honors_declared_meta_charset_over_content_detection() {
        let html = r#"<html><head><meta charset="gbk"></head><body><p>简体中文内容测试</p></body></html>"#;
        let (bytes, _, had_errors) = encoding_rs::GBK.encode(html);
        assert!(!had_errors);

        let res = decode_html_bytes(&bytes, None);
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "GBK");
        assert_eq!(res.source, "declared");
    }

    #[test]
    fn honors_http_equiv_content_type_charset() {
        let html = concat!(
            "<html><head>",
            r#"<meta http-equiv="Content-Type" content="text/html; charset=GBK">"#,
            "</head><body><p>中文乱码测试用例</p></body></html>"
        );
        let (bytes, _, had_errors) = encoding_rs::GBK.encode(html);
        assert!(!had_errors);

        let res = decode_html_bytes(&bytes, None);
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "GBK");
        assert_eq!(res.source, "declared");
    }

    #[test]
    fn ignores_charset_literal_in_body_text_without_meta_tag() {
        let html = "<html><body><p>设置 charset=gbk 会导致乱码，正确做法是使用 UTF-8 编码保存文件。</p></body></html>";
        let res = decode_html_bytes(html.as_bytes(), None);
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "UTF-8");
        assert_eq!(res.source, "detected");
    }

    #[test]
    fn honors_xml_encoding_prolog() {
        let html = r#"<?xml version="1.0" encoding="ISO-8859-1"?><html><body>café résumé</body></html>"#;
        let bytes = encode_latin1(html);

        let res = decode_html_bytes(&bytes, None);
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "ISO-8859-1");
        assert_eq!(res.source, "declared");
    }

    #[test]
    fn detects_undeclared_big5_via_content() {
        let html = "<html><body><p>繁體中文內容偵測測試，這是一段較長的文字以便編碼偵測器判斷。</p></body></html>";
        let (bytes, _, had_errors) = encoding_rs::BIG5.encode(html);
        assert!(!had_errors);

        let res = decode_html_bytes(&bytes, None);
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "Big5");
        assert_eq!(res.source, "detected");
    }

    #[test]
    fn decodes_known_utf16_charset_target_with_bom() {
        let html = "<html><body><p>你好，世界 — IntelliJ 复制的中文</p></body></html>";
        let bytes = encode_utf16_be(html, true);

        let res = decode_html_bytes(&bytes, Some("UTF-16"));
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "UTF-16BE");
        assert_eq!(res.source, "bom");
    }

    #[test]
    fn in_document_meta_overrides_lying_utf16_target_label() {
        let html = concat!(
            "<html><head>",
            r#"<meta http-equiv="content-type" content="text/html; charset=UTF-8">"#,
            "</head><body><p>你好，世界 — IntelliJ 复制的中文</p></body></html>"
        );
        let res = decode_html_bytes(html.as_bytes(), Some("UTF-16"));
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "UTF-8");
        assert_eq!(res.source, "declared");
    }

    #[test]
    fn decodes_known_utf16le_and_utf16be_targets_without_bom() {
        let html = "<html><body><p>简体中文，无 BOM</p></body></html>";

        let res_le = decode_html_bytes(&encode_utf16_le(html, false), Some("UTF-16LE"));
        assert_eq!(res_le.text, html);
        assert_eq!(res_le.detected_charset, "UTF-16LE");
        assert_eq!(res_le.source, "known");

        let res_be = decode_html_bytes(&encode_utf16_be(html, false), Some("UTF-16"));
        assert_eq!(res_be.text, html);
        assert_eq!(res_be.detected_charset, "UTF-16BE");
        assert_eq!(res_be.source, "known");
    }

    #[test]
    fn falls_back_to_detection_when_utf16_label_lies_about_utf8_bytes() {
        let html = "<html><body><p>你好，世界 — IntelliJ 复制的中文</p></body></html>";
        let res = decode_html_bytes(html.as_bytes(), Some("UTF-16"));
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "UTF-8");
        assert_eq!(res.source, "detected");
    }

    #[test]
    fn bom_overrides_wrong_known_charset() {
        let html = "<html><body>café 世界</body></html>";
        let mut bytes = vec![0xEF, 0xBB, 0xBF];
        bytes.extend_from_slice(html.as_bytes());

        let res = decode_html_bytes(&bytes, Some("ISO-8859-1"));
        assert_eq!(res.text, html);
        assert_eq!(res.detected_charset, "UTF-8");
        assert_eq!(res.source, "bom");
    }

    #[test]
    fn returns_empty_string_for_empty_input() {
        let res = decode_html_bytes(&[], None);
        assert_eq!(res.text, "");
        assert_eq!(res.detected_charset, "UTF-8");
        assert_eq!(res.source, "empty");
    }

    #[test]
    fn decodes_windows_codepages_for_rtf() {
        // CP936 (GB18030/GBK): "你好"
        assert_eq!(decode_with_windows_codepage(&[0xC4, 0xE3, 0xBA, 0xC3], 936), "你好");
        // CP65001 (UTF-8)
        assert_eq!(decode_with_windows_codepage("世界".as_bytes(), 65001), "世界");
        // CP1252: "€é"
        assert_eq!(decode_with_windows_codepage(&[0x80, 0xE9], 1252), "€é");
        // CP932 (Shift_JIS): "東京"
        let (sjis, _, _) = encoding_rs::SHIFT_JIS.encode("東京");
        assert_eq!(decode_with_windows_codepage(&sjis, 932), "東京");
        // CP950 (Big5): "繁體"
        let (big5, _, _) = encoding_rs::BIG5.encode("繁體");
        assert_eq!(decode_with_windows_codepage(&big5, 950), "繁體");
        // CP949 (EUC-KR): "한국어"
        let (euckr, _, _) = encoding_rs::EUC_KR.encode("한국어");
        assert_eq!(decode_with_windows_codepage(&euckr, 949), "한국어");
        // CP1251 (Cyrillic): "Привет"
        let (cp1251, _, _) = encoding_rs::WINDOWS_1251.encode("Привет");
        assert_eq!(decode_with_windows_codepage(&cp1251, 1251), "Привет");
        // Unknown codepage falls back cleanly to Windows-1252
        assert_eq!(decode_with_windows_codepage(&[0xE9], 99999), "é");
    }
}
