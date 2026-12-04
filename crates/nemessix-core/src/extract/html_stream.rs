//! Single-pass streaming HTML analyzer, plain-text extractor, background-color detector,
//! and `text-indent` rich-text sanitizer replacing multi-pass `Ksoup` + `ph-css` DOM builds.
//!
//! Operates directly over UTF-8 byte slices without allocating a DOM tree and skips giant
//! attribute payloads (such as multi-megabyte `data:image/...;base64,...` URIs) in O(1) memory.

use serde::{Deserialize, Serialize};

use super::html_assets::{extract_html_assets, HtmlExtractedAsset};
use super::rtf_stream::slice_utf16_clean_boundary;

const MAX_TAG_DEPTH: usize = 1024;
const MAX_ATTR_CAPTURE_BYTES: usize = 16 * 1024;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HtmlAnalyzeOptions {
    /// If `Some(n)`, bound `plain_text` to at most `n` UTF-16 code units while still computing
    /// exact `total_plain_chars`.
    pub max_plain_chars: Option<usize>,
    #[serde(default)]
    pub include_background_color: bool,
    #[serde(default)]
    pub include_assets: bool,
    #[serde(default)]
    pub include_search_tokens: bool,
    /// If `Some(n)`, run Big Bang tokenization on a clean prefix of trimmed `plain_text`
    /// up to `n` UTF-16 code units in the same FFI call.
    pub big_bang_max_chars: Option<usize>,
    #[serde(default)]
    pub big_bang_options: Option<crate::bigbang::TokenizeOptions>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HtmlAnalyzeResult {
    pub plain_text: String,
    pub total_plain_chars: usize,
    pub truncated: bool,
    /// ARGB `0xAARRGGBB` signed `i32` (matching Compose `Color.toArgb()`), `None` if not detected.
    pub background_argb: Option<i32>,
    pub assets: Vec<HtmlExtractedAsset>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub search_tokens: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub big_bang: Option<crate::bigbang::BigBangResult>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub big_bang_analyzed_text: Option<String>,
}

#[derive(Debug, Clone, Default)]
struct ElementMeta {
    tag: String,
    id: Option<String>,
    class: Option<String>,
    style: Option<String>,
    bgcolor: Option<String>,
}

#[derive(Debug, Clone)]
struct TagFrame {
    tag: String,
    suppressed: bool,
}

#[inline]
fn is_block_tag(tag: &str) -> bool {
    matches!(
        tag,
        "address"
            | "article"
            | "aside"
            | "blockquote"
            | "br"
            | "dd"
            | "details"
            | "div"
            | "dl"
            | "dt"
            | "fieldset"
            | "figcaption"
            | "figure"
            | "footer"
            | "h1"
            | "h2"
            | "h3"
            | "h4"
            | "h5"
            | "h6"
            | "header"
            | "hr"
            | "li"
            | "main"
            | "nav"
            | "ol"
            | "p"
            | "pre"
            | "section"
            | "summary"
            | "table"
            | "tbody"
            | "tfoot"
            | "thead"
            | "tr"
            | "ul"
    )
}

#[inline]
fn is_void_tag(tag: &str) -> bool {
    matches!(
        tag,
        "area"
            | "base"
            | "br"
            | "col"
            | "embed"
            | "hr"
            | "img"
            | "input"
            | "link"
            | "meta"
            | "param"
            | "source"
            | "track"
            | "wbr"
    )
}

#[inline]
fn is_suppressed_tag(tag: &str) -> bool {
    matches!(
        tag,
        "head" | "title" | "script" | "style" | "noscript" | "template"
    )
}

#[inline]
fn is_raw_text_tag(tag: &str) -> bool {
    matches!(tag, "script" | "style" | "title")
}

struct PlainTextBuffer {
    out: String,
    max_utf16: Option<usize>,
    written_utf16: usize,
    total_utf16: usize,
    last_char: Option<char>,
    boundary: Option<char>,
}

impl PlainTextBuffer {
    fn new(max_utf16: Option<usize>) -> Self {
        let cap = max_utf16.map(|m| m.min(4096)).unwrap_or(256);
        Self {
            out: String::with_capacity(cap),
            max_utf16,
            written_utf16: 0,
            total_utf16: 0,
            last_char: None,
            boundary: None,
        }
    }

    #[inline]
    fn push_char(&mut self, ch: char) {
        let u16_len = ch.len_utf16();
        self.total_utf16 += u16_len;
        self.last_char = Some(ch);
        match self.max_utf16 {
            Some(limit) => {
                if self.written_utf16 + u16_len <= limit {
                    self.out.push(ch);
                    self.written_utf16 += u16_len;
                }
            }
            None => {
                self.out.push(ch);
                self.written_utf16 += u16_len;
            }
        }
    }

    fn push_str(&mut self, s: &str) {
        if s.is_empty() {
            return;
        }
        if self.max_utf16.is_none() {
            self.out.push_str(s);
            let u16_len = if s.is_ascii() {
                s.len()
            } else {
                s.chars().map(char::len_utf16).sum()
            };
            self.written_utf16 += u16_len;
            self.total_utf16 += u16_len;
            self.last_char = s.chars().next_back();
            return;
        }
        for ch in s.chars() {
            self.push_char(ch);
        }
    }

    fn push_text_node(&mut self, raw: &str) {
        if raw.is_empty() {
            return;
        }
        let decoded = if raw.as_bytes().contains(&b'&') {
            html_escape::decode_html_entities(raw)
        } else {
            std::borrow::Cow::Borrowed(raw)
        };
        let text: &str = &decoded;
        if text.is_empty() {
            return;
        }
        if let Some(sep) = self.boundary {
            let first = text.chars().next().unwrap_or('\0');
            let prev_is_newline = matches!(self.last_char, Some('\n') | Some('\r'));
            if self.total_utf16 > 0 && !prev_is_newline && first != '\n' && first != '\r' {
                self.push_char(sep);
            }
        }
        self.boundary = None;
        self.push_str(text);
    }

    fn push_br(&mut self) {
        self.push_char('\n');
        self.boundary = None;
    }
}

/// Find the byte offset of the closing tag `</tag...>` for raw-text elements (`script`/`style`/`title`).
fn find_raw_end_tag(bytes: &[u8], start: usize, tag: &str) -> Option<usize> {
    let tag_bytes = tag.as_bytes();
    let mut i = start;
    while i + 2 + tag_bytes.len() <= bytes.len() {
        if bytes[i] == b'<' && bytes[i + 1] == b'/' {
            let cand = &bytes[i + 2..i + 2 + tag_bytes.len()];
            if cand.eq_ignore_ascii_case(tag_bytes) {
                let after = i + 2 + tag_bytes.len();
                if after == bytes.len()
                    || matches!(bytes[after], b'>' | b'/' | b' ' | b'\t' | b'\r' | b'\n')
                {
                    return Some(i);
                }
            }
        }
        i += 1;
    }
    None
}

/// Parse attributes inside a start tag starting at `pos` (just after `<tagname`).
/// Returns `(next_byte_offset_after_tag, self_closing, has_hidden, optional_meta)`.
fn scan_tag_attributes(
    bytes: &[u8],
    mut pos: usize,
    tag: &str,
    capture_meta: bool,
) -> (usize, bool, bool, Option<ElementMeta>) {
    let n = bytes.len();
    let mut self_closing = false;
    let mut has_hidden = false;
    let mut meta = if capture_meta {
        Some(ElementMeta {
            tag: tag.to_string(),
            ..ElementMeta::default()
        })
    } else {
        None
    };

    while pos < n {
        while pos < n && matches!(bytes[pos], b' ' | b'\t' | b'\r' | b'\n' | b'\x0c') {
            pos += 1;
        }
        if pos >= n {
            break;
        }
        if bytes[pos] == b'>' {
            pos += 1;
            break;
        }
        if bytes[pos] == b'/' {
            if pos + 1 < n && bytes[pos + 1] == b'>' {
                self_closing = true;
                pos += 2;
                break;
            }
            pos += 1;
            continue;
        }

        // Attribute name
        let name_start = pos;
        while pos < n
            && !matches!(
                bytes[pos],
                b'=' | b'>' | b'/' | b' ' | b'\t' | b'\r' | b'\n' | b'\x0c'
            )
        {
            pos += 1;
        }
        let attr_name = &bytes[name_start..pos];

        while pos < n && matches!(bytes[pos], b' ' | b'\t' | b'\r' | b'\n' | b'\x0c') {
            pos += 1;
        }

        let mut val_span: Option<(usize, usize)> = None;
        if pos < n && bytes[pos] == b'=' {
            pos += 1;
            while pos < n && matches!(bytes[pos], b' ' | b'\t' | b'\r' | b'\n' | b'\x0c') {
                pos += 1;
            }
            if pos < n {
                if bytes[pos] == b'"' || bytes[pos] == b'\'' {
                    let quote = bytes[pos];
                    pos += 1;
                    let v_start = pos;
                    while pos < n && bytes[pos] != quote {
                        pos += 1;
                    }
                    let v_end = pos;
                    if pos < n {
                        pos += 1;
                    }
                    val_span = Some((v_start, v_end));
                } else {
                    let v_start = pos;
                    while pos < n && !matches!(bytes[pos], b'>' | b' ' | b'\t' | b'\r' | b'\n' | b'\x0c') {
                        pos += 1;
                    }
                    let v_end = pos;
                    val_span = Some((v_start, v_end));
                }
            }
        }

        if attr_name.eq_ignore_ascii_case(b"hidden") {
            has_hidden = true;
        }

        if let (Some(ref mut m), Some((vs, ve))) = (&mut meta, val_span) {
            // Only allocate small attribute values we actually need; giant attributes (e.g. data:image) are never touched!
            if ve > vs && ve - vs <= MAX_ATTR_CAPTURE_BYTES {
                let target_slot = if attr_name.eq_ignore_ascii_case(b"style") && m.style.is_none() {
                    Some(&mut m.style)
                } else if attr_name.eq_ignore_ascii_case(b"bgcolor") && m.bgcolor.is_none() {
                    Some(&mut m.bgcolor)
                } else if attr_name.eq_ignore_ascii_case(b"id") && m.id.is_none() {
                    Some(&mut m.id)
                } else if attr_name.eq_ignore_ascii_case(b"class") && m.class.is_none() {
                    Some(&mut m.class)
                } else {
                    None
                };
                if let Some(slot) = target_slot {
                    if let Ok(raw_val) = std::str::from_utf8(&bytes[vs..ve]) {
                        let decoded = if raw_val.as_bytes().contains(&b'&') {
                            html_escape::decode_html_entities(raw_val).into_owned()
                        } else {
                            raw_val.to_string()
                        };
                        *slot = Some(decoded);
                    }
                }
            }
        }
    }

    (pos, self_closing, has_hidden, meta)
}

/// Analyze HTML in a single streaming pass (plain text, exact char count, optional background color,
/// optional assets, optional search tokens, optional initial Big Bang tokenization).
pub fn analyze_html(html: &str, opts: &HtmlAnalyzeOptions) -> HtmlAnalyzeResult {
    let bytes = html.as_bytes();
    let n = bytes.len();
    let mut i = 0usize;

    let mut buf = PlainTextBuffer::new(opts.max_plain_chars);
    let mut stack: Vec<TagFrame> = Vec::with_capacity(16);
    let mut suppressed_depth: usize = 0;
    let mut overflow_depth: usize = 0;
    let mut overflow_suppressed_at: Option<usize> = None;

    let mut html_el: Option<ElementMeta> = None;
    let mut body_el: Option<ElementMeta> = None;
    let mut saw_body = false;
    let mut body_children: Vec<ElementMeta> = Vec::new();
    let mut top_level_children: Vec<ElementMeta> = Vec::new();

    while i < n {
        // Scan literal text up to next '<'
        let text_start = i;
        while i < n && bytes[i] != b'<' {
            i += 1;
        }
        if i > text_start && suppressed_depth == 0 {
            buf.push_text_node(&html[text_start..i]);
        }
        if i >= n {
            break;
        }

        // Now bytes[i] == b'<'
        if i + 1 >= n {
            if suppressed_depth == 0 {
                buf.push_text_node("<");
            }
            break;
        }

        let next = bytes[i + 1];

        // Comments, DOCTYPE, CDATA
        if next == b'!' {
            if i + 4 <= n && &bytes[i..i + 4] == b"<!--" {
                if let Some(rel) = html[i + 4..].find("-->") {
                    i = i + 4 + rel + 3;
                } else {
                    break;
                }
                continue;
            }
            if i + 9 <= n && bytes[i..i + 9].eq_ignore_ascii_case(b"<![cdata[") {
                if let Some(rel) = html[i + 9..].find("]]>") {
                    if suppressed_depth == 0 {
                        buf.push_str(&html[i + 9..i + 9 + rel]);
                    }
                    i = i + 9 + rel + 3;
                } else {
                    break;
                }
                continue;
            }
            // DOCTYPE or bogus comment: skip until '>'
            if let Some(rel) = html[i + 2..].find('>') {
                i = i + 2 + rel + 1;
            } else {
                break;
            }
            continue;
        }

        // Processing instruction `<?...>`
        if next == b'?' {
            if let Some(rel) = html[i + 2..].find('>') {
                i = i + 2 + rel + 1;
            } else {
                break;
            }
            continue;
        }

        // Closing tag `</tag...>`
        if next == b'/' {
            let mut j = i + 2;
            while j < n && matches!(bytes[j], b' ' | b'\t' | b'\r' | b'\n') {
                j += 1;
            }
            let name_start = j;
            while j < n
                && !matches!(
                    bytes[j],
                    b'>' | b' ' | b'\t' | b'\r' | b'\n' | b'/'
                )
            {
                j += 1;
            }
            let tag = html[name_start..j].to_ascii_lowercase();
            while j < n && bytes[j] != b'>' {
                j += 1;
            }
            i = if j < n { j + 1 } else { n };

            if tag.is_empty() {
                continue;
            }

            if overflow_depth > 0 {
                overflow_depth -= 1;
                if let Some(sup_level) = overflow_suppressed_at {
                    if overflow_depth < sup_level {
                        overflow_suppressed_at = None;
                        suppressed_depth = suppressed_depth.saturating_sub(1);
                    }
                }
            } else if let Some(pos) = stack.iter().rposition(|f| f.tag == tag) {
                // Pop stack back to matching tag (handles unclosed inline elements gracefully)
                while stack.len() > pos {
                    if let Some(popped) = stack.pop() {
                        if popped.suppressed {
                            suppressed_depth = suppressed_depth.saturating_sub(1);
                        }
                    }
                }
            }

            if suppressed_depth == 0 {
                if is_block_tag(&tag) && tag != "br" {
                    buf.boundary = Some('\n');
                } else if tag == "td" || tag == "th" {
                    buf.boundary = Some('\t');
                }
            }
            continue;
        }

        // Not a valid ASCII tag start (e.g. `a < b` in code): emit '<' literally
        if !next.is_ascii_alphabetic() {
            if suppressed_depth == 0 {
                buf.push_text_node("<");
            }
            i += 1;
            continue;
        }

        // Start tag `<tag ...>`
        let name_start = i + 1;
        let mut j = name_start;
        while j < n
            && !matches!(
                bytes[j],
                b'>' | b'/' | b' ' | b'\t' | b'\r' | b'\n' | b'\x0c'
            )
        {
            j += 1;
        }
        let tag = html[name_start..j].to_ascii_lowercase();

        // Implicitly close `<head>` if `<body>` appears without `</head>`
        if tag == "body" {
            if let Some(pos) = stack.iter().rposition(|f| f.tag == "head") {
                while stack.len() > pos {
                    if let Some(popped) = stack.pop() {
                        if popped.suppressed {
                            suppressed_depth = suppressed_depth.saturating_sub(1);
                        }
                    }
                }
            }
        }

        let parent_tag = stack.last().map(|f| f.tag.as_str());
        let is_direct_body_child = saw_body && parent_tag == Some("body");
        let is_top_level_fragment_child = !saw_body
            && (stack.is_empty() || (stack.len() == 1 && stack[0].tag == "html"))
            && tag != "html"
            && tag != "head"
            && tag != "body";

        let capture_meta = opts.include_background_color
            && (tag == "html"
                || tag == "body"
                || ((is_direct_body_child || is_top_level_fragment_child)
                    && !matches!(tag.as_str(), "script" | "style" | "noscript")));

        let (after_tag, self_closing, has_hidden, maybe_meta) =
            scan_tag_attributes(bytes, j, &tag, capture_meta);
        i = after_tag;

        if let Some(meta) = maybe_meta {
            if tag == "html" && html_el.is_none() {
                html_el = Some(meta);
            } else if tag == "body" && body_el.is_none() {
                body_el = Some(meta);
            } else if is_direct_body_child && body_children.len() < 64 {
                body_children.push(meta);
            } else if is_top_level_fragment_child && top_level_children.len() < 64 {
                top_level_children.push(meta);
            }
        }
        if tag == "body" {
            saw_body = true;
        }

        let void_or_self_closing = self_closing || is_void_tag(&tag);
        let tag_suppressed = has_hidden || is_suppressed_tag(&tag);

        if suppressed_depth == 0 && !tag_suppressed {
            if tag == "br" {
                buf.push_br();
            } else if is_block_tag(&tag) {
                buf.boundary = Some('\n');
            }
        }

        // Raw-text elements (`<script>`, `<style>`, `<title>`): skip straight to closing tag
        if !void_or_self_closing && is_raw_text_tag(&tag) {
            if let Some(end_pos) = find_raw_end_tag(bytes, i, &tag) {
                let mut k = end_pos + 2 + tag.len();
                while k < n && bytes[k] != b'>' {
                    k += 1;
                }
                i = if k < n { k + 1 } else { n };
            } else {
                break;
            }
            continue;
        }

        if !void_or_self_closing {
            if overflow_depth == 0 && stack.len() < MAX_TAG_DEPTH {
                if tag_suppressed {
                    suppressed_depth += 1;
                }
                stack.push(TagFrame {
                    tag,
                    suppressed: tag_suppressed,
                });
            } else {
                overflow_depth += 1;
                if tag_suppressed && overflow_suppressed_at.is_none() {
                    overflow_suppressed_at = Some(overflow_depth);
                    suppressed_depth += 1;
                }
            }
        }
    }

    let background_argb = if opts.include_background_color {
        let children = if saw_body {
            &body_children
        } else {
            &top_level_children
        };
        resolve_background_argb(html_el.as_ref(), body_el.as_ref(), children)
    } else {
        None
    };

    let assets = if opts.include_assets {
        extract_html_assets(html)
    } else {
        Vec::new()
    };

    let search_tokens = if opts.include_search_tokens {
        Some(crate::bigbang::build_search_tokens(&buf.out))
    } else {
        None
    };

    let (big_bang, big_bang_analyzed_text) = if let Some(max_bb) = opts.big_bang_max_chars {
        let trimmed = buf.out.trim();
        if trimmed.is_empty() || max_bb == 0 {
            (None, None)
        } else {
            let slice = slice_utf16_clean_boundary(trimmed, max_bb);
            let bb_opts = opts.big_bang_options.clone().unwrap_or_default();
            let res = crate::bigbang::tokenize_big_bang(slice, &bb_opts);
            (Some(res), Some(slice.to_string()))
        }
    } else {
        (None, None)
    };

    let truncated = buf.total_utf16 > buf.written_utf16;
    HtmlAnalyzeResult {
        plain_text: buf.out,
        total_plain_chars: buf.total_utf16,
        truncated,
        background_argb,
        assets,
        search_tokens,
        big_bang,
        big_bang_analyzed_text,
    }
}

/// Convenience wrapper returning exact `HtmlUtils.getPlainTextForPaste` plain text.
pub fn extract_html_plain_text_for_paste(html: &str) -> String {
    analyze_html(html, &HtmlAnalyzeOptions::default()).plain_text
}

/// Convenience wrapper returning exact `HtmlColorUtils.getBackgroundColor` ARGB (`0xAARRGGBB`).
pub fn extract_html_background_argb(html: &str) -> Option<i32> {
    analyze_html(
        html,
        &HtmlAnalyzeOptions {
            max_plain_chars: Some(0),
            include_background_color: true,
            ..HtmlAnalyzeOptions::default()
        },
    )
    .background_argb
}

fn resolve_background_argb(
    html_el: Option<&ElementMeta>,
    body_el: Option<&ElementMeta>,
    direct_children: &[ElementMeta],
) -> Option<i32> {
    if let Some(body) = body_el {
        if let Some(c) = color_from_element(body) {
            return Some(c);
        }
    }
    if direct_children.len() == 1 {
        if let Some(c) = color_from_element(&direct_children[0]) {
            return Some(c);
        }
    } else if direct_children.len() > 1 {
        if let Some(main_el) = find_main_container(direct_children) {
            if let Some(c) = color_from_element(main_el) {
                return Some(c);
            }
        }
    }
    if let Some(root) = html_el {
        if let Some(c) = color_from_element(root) {
            return Some(c);
        }
    }
    None
}

fn find_main_container(elements: &[ElementMeta]) -> Option<&ElementMeta> {
    elements
        .iter()
        .find(|el| {
            if matches!(el.tag.as_str(), "main" | "article") {
                return true;
            }
            if let Some(ref id) = el.id {
                if matches!(id.as_str(), "app" | "root" | "container" | "wrapper" | "main") {
                    return true;
                }
            }
            if let Some(ref cls) = el.class {
                if cls.split_whitespace().any(|c| {
                    matches!(c, "container" | "wrapper" | "main" | "app" | "root" | "content")
                }) {
                    return true;
                }
            }
            if el.tag == "div" {
                if let Some(ref style) = el.style {
                    if has_full_width_style(style) {
                        return true;
                    }
                }
            }
            false
        })
        .or_else(|| elements.iter().find(|el| el.tag == "div"))
}

fn has_full_width_style(style: &str) -> bool {
    let low = style.to_ascii_lowercase();
    for decl in low.split(';') {
        if let Some((prop, val)) = decl.split_once(':') {
            let p = prop.trim();
            let v = val.trim();
            if (p == "width" && v.starts_with("100%"))
                || ((p == "min-height" || p == "height") && v.starts_with("100vh"))
            {
                return true;
            }
        }
    }
    false
}

fn color_from_element(el: &ElementMeta) -> Option<i32> {
    if let Some(ref style) = el.style {
        if !style.is_empty() {
            if let Some(c) = parse_background_color_from_style(style) {
                return Some(c);
            }
        }
    }
    if let Some(ref bg) = el.bgcolor {
        if !bg.is_empty() {
            return Some(normalize_bgcolor_attr(bg));
        }
    }
    None
}

fn normalize_bgcolor_attr(raw: &str) -> i32 {
    let trimmed = raw.trim();
    if let Some(argb) = parse_css_color(trimmed) {
        return argb;
    }
    if trimmed.starts_with('#') {
        return 0xFFFF_FFFFu32 as i32; // Color.White fallback matching HtmlColorUtils.kt:138
    }
    0 // Color.Transparent
}

fn parse_background_color_from_style(style: &str) -> Option<i32> {
    let mut bg_shorthand: Option<&str> = None;
    for decl in split_top_level(style, b';') {
        let Some((prop_raw, val_raw)) = decl.split_once(':') else {
            continue;
        };
        let prop = prop_raw.trim();
        let val = strip_css_important(val_raw.trim());
        if val.is_empty() {
            continue;
        }
        if prop.eq_ignore_ascii_case("background-color") {
            if let Some(c) = parse_css_color(val) {
                return Some(c);
            }
        } else if prop.eq_ignore_ascii_case("background") && bg_shorthand.is_none() {
            bg_shorthand = Some(val);
        }
    }
    if let Some(val) = bg_shorthand {
        return extract_color_from_background_shorthand(val);
    }
    None
}

fn strip_css_important(val: &str) -> &str {
    let trimmed = val.trim();
    if let Some(idx) = trimmed.rfind('!') {
        if trimmed[idx + 1..].trim().eq_ignore_ascii_case("important") {
            return trimmed[..idx].trim();
        }
    }
    trimmed
}

fn extract_color_from_background_shorthand(val: &str) -> Option<i32> {
    if let Some(c) = parse_css_color(val) {
        return Some(c);
    }
    for token in split_css_whitespace_top_level(val) {
        let low = token.to_ascii_lowercase();
        if low.starts_with("url(") {
            continue;
        }
        if let Some(c) = parse_css_color(token) {
            return Some(c);
        }
        if low.contains("gradient(") {
            if let (Some(open), Some(close)) = (token.find('('), token.rfind(')')) {
                if close > open {
                    let inner = &token[open + 1..close];
                    for part in split_top_level(inner, b',') {
                        for sub in split_css_whitespace_top_level(part) {
                            if let Some(c) = parse_css_color(sub) {
                                return Some(c);
                            }
                        }
                    }
                }
            }
        }
    }
    None
}

fn parse_css_color(raw: &str) -> Option<i32> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.eq_ignore_ascii_case("transparent") {
        return Some(0);
    }
    let parsed = csscolorparser::parse(trimmed).ok()?;
    let [r, g, b, a] = parsed.to_rgba8();
    let argb = ((a as u32) << 24) | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
    Some(argb as i32)
}

fn split_top_level(s: &str, sep: u8) -> Vec<&str> {
    let bytes = s.as_bytes();
    let mut parts = Vec::new();
    let mut start = 0usize;
    let mut depth = 0i32;
    let mut quote: Option<u8> = None;
    for (i, &b) in bytes.iter().enumerate() {
        if let Some(q) = quote {
            if b == q {
                quote = None;
            }
            continue;
        }
        match b {
            b'"' | b'\'' => quote = Some(b),
            b'(' => depth += 1,
            b')' => depth = (depth - 1).max(0),
            c if c == sep && depth == 0 => {
                parts.push(&s[start..i]);
                start = i + 1;
            }
            _ => {}
        }
    }
    parts.push(&s[start..]);
    parts
}

fn split_css_whitespace_top_level(s: &str) -> Vec<&str> {
    let bytes = s.as_bytes();
    let mut tokens = Vec::new();
    let mut start: Option<usize> = None;
    let mut depth = 0i32;
    let mut quote: Option<u8> = None;
    for (i, &b) in bytes.iter().enumerate() {
        if let Some(q) = quote {
            if b == q {
                quote = None;
            }
            continue;
        }
        match b {
            b'"' | b'\'' => {
                if start.is_none() {
                    start = Some(i);
                }
                quote = Some(b);
            }
            b'(' => {
                if start.is_none() {
                    start = Some(i);
                }
                depth += 1;
            }
            b')' => {
                depth = (depth - 1).max(0);
            }
            b' ' | b'\t' | b'\r' | b'\n' | b'/' if depth == 0 => {
                if let Some(st) = start.take() {
                    tokens.push(&s[st..i]);
                }
            }
            _ => {
                if start.is_none() {
                    start = Some(i);
                }
            }
        }
    }
    if let Some(st) = start {
        tokens.push(&s[st..]);
    }
    tokens
}

fn contains_ascii_case_insensitive(haystack: &[u8], needle_lower: &[u8]) -> bool {
    if needle_lower.is_empty() {
        return true;
    }
    if haystack.len() < needle_lower.len() {
        return false;
    }
    haystack
        .windows(needle_lower.len())
        .any(|w| w.eq_ignore_ascii_case(needle_lower))
}

/// Streaming `HtmlUtils.sanitizeForRichText` replacement: removes exact `text-indent` CSS
/// declarations from inline `style` attributes while preserving vendor prefixes (`mso-text-indent`)
/// and leaving the rest of the HTML untouched without building a DOM tree.
pub fn sanitize_html_for_rich_text(html: &str) -> String {
    if !contains_ascii_case_insensitive(html.as_bytes(), b"text-indent") {
        return html.to_string();
    }

    let bytes = html.as_bytes();
    let n = bytes.len();
    let mut out = String::with_capacity(n);
    let mut i = 0usize;

    while i < n {
        let start = i;
        while i < n && bytes[i] != b'<' {
            i += 1;
        }
        out.push_str(&html[start..i]);
        if i >= n {
            break;
        }

        // Preserve comments / doctypes / closing tags / non-tags verbatim
        if i + 1 >= n || !bytes[i + 1].is_ascii_alphabetic() {
            if i + 4 <= n && &bytes[i..i + 4] == b"<!--" {
                if let Some(rel) = html[i + 4..].find("-->") {
                    let end = i + 4 + rel + 3;
                    out.push_str(&html[i..end]);
                    i = end;
                    continue;
                }
            }
            out.push('<');
            i += 1;
            continue;
        }

        // Find end of start tag respecting quotes
        let tag_start = i;
        let mut j = i + 1;
        while j < n && !matches!(bytes[j], b'>' | b'/' | b' ' | b'\t' | b'\r' | b'\n') {
            j += 1;
        }
        let mut tag_end = j;
        let mut q: Option<u8> = None;
        while tag_end < n {
            let b = bytes[tag_end];
            if let Some(cur_q) = q {
                if b == cur_q {
                    q = None;
                }
            } else if b == b'"' || b == b'\'' {
                q = Some(b);
            } else if b == b'>' {
                tag_end += 1;
                break;
            }
            tag_end += 1;
        }

        let tag_slice = &html[tag_start..tag_end];
        if !contains_ascii_case_insensitive(tag_slice.as_bytes(), b"text-indent") {
            out.push_str(tag_slice);
            i = tag_end;
            continue;
        }

        // Rewrite only the `style` attribute inside this tag
        rewrite_tag_strip_text_indent(tag_slice, &mut out);
        i = tag_end;
    }

    out
}

fn rewrite_tag_strip_text_indent(tag_slice: &str, out: &mut String) {
    let bytes = tag_slice.as_bytes();
    let n = bytes.len();
    let mut pos = 1usize; // skip '<'
    while pos < n && !matches!(bytes[pos], b'>' | b'/' | b' ' | b'\t' | b'\r' | b'\n') {
        pos += 1;
    }
    out.push_str(&tag_slice[..pos]);

    while pos < n {
        let ws_start = pos;
        while pos < n && matches!(bytes[pos], b' ' | b'\t' | b'\r' | b'\n' | b'\x0c') {
            pos += 1;
        }
        if pos >= n || bytes[pos] == b'>' || bytes[pos] == b'/' {
            out.push_str(&tag_slice[ws_start..]);
            return;
        }

        let attr_start = pos;
        while pos < n
            && !matches!(
                bytes[pos],
                b'=' | b'>' | b'/' | b' ' | b'\t' | b'\r' | b'\n' | b'\x0c'
            )
        {
            pos += 1;
        }
        let name = &bytes[attr_start..pos];

        let mut scan = pos;
        while scan < n && matches!(bytes[scan], b' ' | b'\t' | b'\r' | b'\n' | b'\x0c') {
            scan += 1;
        }

        let mut quote_char: Option<u8> = None;
        let mut val_span: Option<(usize, usize)> = None;
        if scan < n && bytes[scan] == b'=' {
            scan += 1;
            while scan < n && matches!(bytes[scan], b' ' | b'\t' | b'\r' | b'\n' | b'\x0c') {
                scan += 1;
            }
            if scan < n && (bytes[scan] == b'"' || bytes[scan] == b'\'') {
                let q = bytes[scan];
                quote_char = Some(q);
                scan += 1;
                let vs = scan;
                while scan < n && bytes[scan] != q {
                    scan += 1;
                }
                let ve = scan;
                if scan < n {
                    scan += 1;
                }
                val_span = Some((vs, ve));
            } else {
                let vs = scan;
                while scan < n && !matches!(bytes[scan], b'>' | b' ' | b'\t' | b'\r' | b'\n' | b'\x0c')
                {
                    scan += 1;
                }
                val_span = Some((vs, scan));
            }
            pos = scan;
        }

        if name.eq_ignore_ascii_case(b"style") {
            if let Some((vs, ve)) = val_span {
                let style_val = &tag_slice[vs..ve];
                let sanitized = strip_text_indent_from_style(style_val);
                if !sanitized.is_empty() {
                    out.push_str(&tag_slice[ws_start..attr_start]);
                    out.push_str("style=");
                    let q = quote_char.unwrap_or(b'"') as char;
                    out.push(q);
                    out.push_str(&sanitized);
                    out.push(q);
                }
                continue;
            }
        }

        out.push_str(&tag_slice[ws_start..pos]);
    }
}

fn strip_text_indent_from_style(style: &str) -> String {
    let kept: Vec<&str> = style
        .split(';')
        .filter_map(|decl| {
            let trimmed = decl.trim();
            if trimmed.is_empty() {
                return None;
            }
            match trimmed.find(':') {
                Some(colon) => {
                    let prop = trimmed[..colon].trim();
                    if prop.eq_ignore_ascii_case("text-indent") {
                        None
                    } else {
                        Some(trimmed)
                    }
                }
                None => Some(trimmed),
            }
        })
        .collect();
    kept.join("; ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserves_code_indentation_and_decodes_entities() {
        let html = "<pre>\tfun main() {\n    print(&quot;a  b&quot;)\n}\n\n  &lt;tail&gt;&nbsp; </pre>";
        assert_eq!(
            extract_html_plain_text_for_paste(html),
            "\tfun main() {\n    print(\"a  b\")\n}\n\n  <tail>\u{00a0} "
        );
    }

    #[test]
    fn keeps_block_and_explicit_line_breaks() {
        let html = "<div>one<br>two<br><br>three</div><p>four</p><div>five</div>";
        assert_eq!(
            extract_html_plain_text_for_paste(html),
            "one\ntwo\n\nthree\nfour\nfive"
        );
    }

    #[test]
    fn separates_table_cells_and_rows() {
        let html = "<table><tr><td>a</td><td>b</td></tr><tr><td>c</td><td>d</td></tr></table>";
        assert_eq!(extract_html_plain_text_for_paste(html), "a\tb\nc\td");
    }

    #[test]
    fn excludes_head_script_style_hidden_template() {
        let html = "<head><title>Not selected</title><style>body{}</style></head><body>visible\
            <script>if (a < b) secret()</script><span hidden>hidden</span>\
            <template>template</template><img src='https://example.invalid/pixel'>\
            <a href='https://example.invalid'> link</a></body>";
        assert_eq!(extract_html_plain_text_for_paste(html), "visible link");
    }

    #[test]
    fn preserves_literal_backslash_n() {
        assert_eq!(
            extract_html_plain_text_for_paste("<pre>  a\\nb  </pre>"),
            "  a\\nb  "
        );
    }

    #[test]
    fn extracts_background_colors_matching_html_color_utils() {
        assert_eq!(
            extract_html_background_argb(r#"<h1 style="background-color: rgb(255, 255, 255);">T</h1>"#),
            Some(0xFFFF_FFFFu32 as i32)
        );
        assert_eq!(
            extract_html_background_argb(r#"<pre style="background: transparent;">Code</pre>"#),
            Some(0)
        );
        assert_eq!(
            extract_html_background_argb(
                r#"<div style="color: rgb(31, 35, 40); font-size: 32px; background-color: rgb(240, 240, 240);">X</div>"#
            ),
            Some(0xFFF0_F0F0u32 as i32)
        );
        assert_eq!(
            extract_html_background_argb(r#"<p style="color: black; font-size: 14px;">None</p>"#),
            None
        );
        assert_eq!(
            extract_html_background_argb(r#"<div style="background-color: #FF0000;">Red</div>"#),
            Some(0xFFFF_0000u32 as i32)
        );
        assert_eq!(
            extract_html_background_argb(r#"<div style="background: #FFF;">White</div>"#),
            Some(0xFFFF_FFFFu32 as i32)
        );
        assert_eq!(
            extract_html_background_argb(
                r#"<div style="background: linear-gradient(90deg, #112233, #445566);">G</div>"#
            ),
            Some(0xFF11_2233u32 as i32)
        );
        // Malformed HTML must never panic
        let _ = extract_html_background_argb(r#"<div style="background-color: rgb(255, 255, 255""#);
    }

    #[test]
    fn sanitizes_exact_text_indent_preserving_mso_prefix() {
        let html = r#"<p style="text-indent: 2em; mso-text-indent: 1em; color: red;">Hi</p>"#;
        let out = sanitize_html_for_rich_text(html);
        assert!(!out.contains("text-indent: 2em"));
        assert!(out.contains("mso-text-indent: 1em"));
        assert!(out.contains("color: red"));

        let empty_after = r#"<p style="text-indent: -999px;">Hi</p>"#;
        assert_eq!(sanitize_html_for_rich_text(empty_after), "<p>Hi</p>");

        let untouched = "<p style=\"color: blue;\">Fast path</p>";
        assert_eq!(sanitize_html_for_rich_text(untouched), untouched);
    }

    #[test]
    fn streams_bounded_preview_and_skips_giant_data_uri() {
        let big_b64 = "A".repeat(256 * 1024);
        let html = format!(
            "<html><body><img src=\"data:image/png;base64,{big_b64}\"><p>{}</p></body></html>",
            "hello world ".repeat(100)
        );
        let res = analyze_html(
            &html,
            &HtmlAnalyzeOptions {
                max_plain_chars: Some(24),
                include_background_color: false,
                include_assets: false,
                include_search_tokens: false,
                big_bang_max_chars: Some(24),
                big_bang_options: None,
            },
        );
        assert_eq!(res.plain_text.len(), 24);
        assert_eq!(res.total_plain_chars, 1200);
        assert!(res.truncated);
        assert!(res.big_bang.is_some());
    }

    #[test]
    fn excludes_hidden_content_beyond_max_tag_depth() {
        let depth = MAX_TAG_DEPTH + 40;
        let open = "<div>".repeat(depth);
        let close = "</div>".repeat(depth);
        let html = format!("{open}<span hidden>deep-secret</span>visible-after{close}");
        let plain = extract_html_plain_text_for_paste(&html);
        assert!(!plain.contains("deep-secret"), "hidden content leaked: {plain}");
        assert!(plain.contains("visible-after"), "visible text missing: {plain}");
    }
}
