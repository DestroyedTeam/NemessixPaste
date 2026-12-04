//! Two-stage offline Big Bang ("拆词") tokenization pipeline and FTS5 search tokenizer.

pub mod entities;
pub mod rejoin;
pub mod segmenter;

use serde::{Deserialize, Serialize};

pub use entities::{EntityKind, ProtectedSpan};
pub use rejoin::{rejoin_tokens, RejoinMode};
pub use segmenter::segment_prose_slice;

/// 7 UI-friendly chip categories for Big Bang display and filtering.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ChipCategory {
    LinkPath,
    CodeNumber,
    IdentifierEn,
    NounProper,
    Verb,
    Modifier,
    FunctionPunct,
}

impl ChipCategory {
    #[inline]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::LinkPath => "LINK_PATH",
            Self::CodeNumber => "CODE_NUMBER",
            Self::IdentifierEn => "IDENTIFIER_EN",
            Self::NounProper => "NOUN_PROPER",
            Self::Verb => "VERB",
            Self::Modifier => "MODIFIER",
            Self::FunctionPunct => "FUNCTION_PUNCT",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum TokenGranularity {
    Word,
    Char,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TokenizeOptions {
    #[serde(default = "default_granularity")]
    pub granularity: TokenGranularity,
    /// When true, split `camelCase` / `snake_case` / `kebab-case` identifiers into sub-words.
    #[serde(default)]
    pub sub_split_identifiers: bool,
    /// When true, omit pure punctuation / whitespace-only tokens.
    #[serde(default)]
    pub hide_punctuation: bool,
}

fn default_granularity() -> TokenGranularity {
    TokenGranularity::Word
}

impl Default for TokenizeOptions {
    fn default() -> Self {
        Self {
            granularity: TokenGranularity::Word,
            sub_split_identifiers: false,
            hide_punctuation: false,
        }
    }
}

/// A single selectable Big Bang chip with exact UTF-8 byte & UTF-16 code-unit offsets
/// (UTF-16 offsets allow O(1) lossless slicing against Kotlin/Java/Swift `String`!).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BigBangToken {
    pub index: usize,
    pub text: String,
    /// Exact UTF-8 byte start offset in the input string.
    pub byte_start: usize,
    /// Exact UTF-8 byte end offset (exclusive) in the input string.
    pub byte_end: usize,
    /// Exact UTF-16 code-unit start offset (for JVM/Swift `String.substring`).
    pub utf16_start: usize,
    /// Exact UTF-16 code-unit end offset (exclusive).
    pub utf16_end: usize,
    pub category: ChipCategory,
    /// Raw POS tag (e.g. "n", "v", "eng", "m") or entity tag (e.g. "ENTITY_URL", "ENTITY_OTP").
    pub raw_tag: String,
    pub entity_kind: Option<EntityKind>,
    pub is_punctuation: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BigBangResult {
    pub tokens: Vec<BigBangToken>,
    pub category_counts: std::collections::BTreeMap<String, usize>,
}

/// Maps UTF-8 byte indices to UTF-16 code-unit offsets in O(N) once per call.
fn build_utf16_prefix_table(text: &str) -> Vec<usize> {
    let mut table = vec![0usize; text.len() + 1];
    let mut u16_pos = 0usize;
    for (byte_idx, ch) in text.char_indices() {
        table[byte_idx] = u16_pos;
        u16_pos += ch.len_utf16();
        let next_idx = byte_idx + ch.len_utf8();
        for slot in &mut table[byte_idx + 1..=next_idx] {
            *slot = u16_pos;
        }
    }
    table
}

/// Execute the two-stage Big Bang tokenizer over arbitrary multilingual text.
pub fn tokenize_big_bang(text: &str, options: &TokenizeOptions) -> BigBangResult {
    if text.is_empty() {
        return BigBangResult {
            tokens: Vec::new(),
            category_counts: std::collections::BTreeMap::new(),
        };
    }

    let utf16_map = build_utf16_prefix_table(text);
    let mut raw_tokens: Vec<BigBangToken> = Vec::new();

    if options.granularity == TokenGranularity::Char {
        // Character/grapheme-cluster granularity using ICU4X grapheme segmenter.
        let graphemes = segmenter::segment_graphemes(text);
        for (start, end) in graphemes {
            let slice = &text[start..end];
            if slice.trim().is_empty() {
                continue;
            }
            let is_punct = is_pure_punctuation(slice);
            if options.hide_punctuation && is_punct {
                continue;
            }
            let category = if is_punct {
                ChipCategory::FunctionPunct
            } else if slice.chars().all(|c| c.is_ascii_digit()) {
                ChipCategory::CodeNumber
            } else if slice.chars().all(|c| c.is_ascii_alphabetic()) {
                ChipCategory::IdentifierEn
            } else {
                ChipCategory::NounProper
            };
            raw_tokens.push(BigBangToken {
                index: 0,
                text: slice.to_string(),
                byte_start: start,
                byte_end: end,
                utf16_start: utf16_map[start],
                utf16_end: utf16_map[end],
                category,
                raw_tag: if is_punct { "w".into() } else { "char".into() },
                entity_kind: None,
                is_punctuation: is_punct,
            });
        }
    } else {
        // Stage 1: Deterministic non-overlapping entity pre-pass.
        let spans = entities::extract_protected_spans(text);
        let mut cursor = 0usize;

        for span in spans {
            if span.start > cursor {
                emit_prose_slice(
                    text,
                    cursor,
                    span.start,
                    &utf16_map,
                    options,
                    &mut raw_tokens,
                );
            }

            if options.sub_split_identifiers && span.kind == EntityKind::CodeIdentifier {
                for (sub_start, sub_end) in entities::sub_split_identifier(text, span.start, span.end) {
                    let sub_slice = &text[sub_start..sub_end];
                    if sub_slice.trim().is_empty() {
                        continue;
                    }
                    let is_punct = is_pure_punctuation(sub_slice);
                    if options.hide_punctuation && is_punct {
                        continue;
                    }
                    raw_tokens.push(BigBangToken {
                        index: 0,
                        text: sub_slice.to_string(),
                        byte_start: sub_start,
                        byte_end: sub_end,
                        utf16_start: utf16_map[sub_start],
                        utf16_end: utf16_map[sub_end],
                        category: if is_punct {
                            ChipCategory::FunctionPunct
                        } else {
                            ChipCategory::IdentifierEn
                        },
                        raw_tag: "IDENTIFIER_PART".into(),
                        entity_kind: Some(EntityKind::CodeIdentifier),
                        is_punctuation: is_punct,
                    });
                }
            } else {
                let slice = &text[span.start..span.end];
                raw_tokens.push(BigBangToken {
                    index: 0,
                    text: slice.to_string(),
                    byte_start: span.start,
                    byte_end: span.end,
                    utf16_start: utf16_map[span.start],
                    utf16_end: utf16_map[span.end],
                    category: span.kind.chip_category(),
                    raw_tag: span.kind.raw_tag().into(),
                    entity_kind: Some(span.kind),
                    is_punctuation: false,
                });
            }

            cursor = span.end;
        }

        if cursor < text.len() {
            emit_prose_slice(
                text,
                cursor,
                text.len(),
                &utf16_map,
                options,
                &mut raw_tokens,
            );
        }
    }

    let mut category_counts = std::collections::BTreeMap::new();
    for (i, tok) in raw_tokens.iter_mut().enumerate() {
        tok.index = i;
        *category_counts
            .entry(tok.category.as_str().to_string())
            .or_insert(0) += 1;
    }

    BigBangResult {
        tokens: raw_tokens,
        category_counts,
    }
}

fn emit_prose_slice(
    full_text: &str,
    slice_start: usize,
    slice_end: usize,
    utf16_map: &[usize],
    options: &TokenizeOptions,
    out: &mut Vec<BigBangToken>,
) {
    let slice = &full_text[slice_start..slice_end];
    if slice.trim().is_empty() {
        return;
    }
    let pieces = segmenter::segment_prose_slice(slice);
    for piece in pieces {
        let abs_start = slice_start + piece.start;
        let abs_end = slice_start + piece.end;
        let tok_text = &full_text[abs_start..abs_end];
        if tok_text.trim().is_empty() {
            continue;
        }
        let is_punct = piece.is_punctuation || is_pure_punctuation(tok_text);
        if options.hide_punctuation && is_punct {
            continue;
        }
        out.push(BigBangToken {
            index: 0,
            text: tok_text.to_string(),
            byte_start: abs_start,
            byte_end: abs_end,
            utf16_start: utf16_map[abs_start],
            utf16_end: utf16_map[abs_end],
            category: if is_punct {
                ChipCategory::FunctionPunct
            } else {
                piece.category
            },
            raw_tag: piece.raw_tag,
            entity_kind: None,
            is_punctuation: is_punct,
        });
    }
}

/// Upper byte budget for FTS5 search token generation so multi-megabyte log pastes
/// never stall clipboard persistence while keeping full search recall on practical clips.
const MAX_SEARCH_TOKEN_INPUT_BYTES: usize = 64 * 1024;

/// Produce space-separated FTS5 search content tokens, replacing ICU4J BreakIterator
/// while preserving URLs, file paths, OTP codes, and code identifiers intact for search recall!
pub fn build_search_tokens(text: &str) -> String {
    if text.trim().is_empty() {
        return String::new();
    }
    let bounded = if text.len() > MAX_SEARCH_TOKEN_INPUT_BYTES {
        let mut end = MAX_SEARCH_TOKEN_INPUT_BYTES;
        while end > 0 && !text.is_char_boundary(end) {
            end -= 1;
        }
        &text[..end]
    } else {
        text
    };
    let result = tokenize_big_bang(
        bounded,
        &TokenizeOptions {
            granularity: TokenGranularity::Word,
            sub_split_identifiers: false,
            hide_punctuation: true,
        },
    );
    let mut parts: Vec<String> = Vec::with_capacity(result.tokens.len() * 2);
    for tok in &result.tokens {
        let trimmed = tok.text.trim();
        if trimmed.is_empty() {
            continue;
        }
        parts.push(trimmed.to_string());
        // Also emit sub-tokens for compound identifiers so both `getPasteItem` and `Paste` match!
        if tok.entity_kind == Some(EntityKind::CodeIdentifier) {
            for (s, e) in entities::sub_split_identifier(bounded, tok.byte_start, tok.byte_end) {
                let sub = bounded[s..e].trim();
                if sub.len() >= 2 && sub != trimmed && !is_pure_punctuation(sub) {
                    parts.push(sub.to_string());
                }
            }
        }
    }
    parts.join(" ")
}

pub(crate) fn is_pure_punctuation(s: &str) -> bool {
    !s.is_empty()
        && s.chars().all(|c| {
            c.is_ascii_punctuation()
                || matches!(
                    c,
                    '，' | '。'
                        | '！'
                        | '？'
                        | '、'
                        | '；'
                        | '：'
                        | '“'
                        | '”'
                        | '‘'
                        | '’'
                        | '（'
                        | '）'
                        | '【'
                        | '】'
                        | '《'
                        | '》'
                        | '「'
                        | '」'
                        | '『'
                        | '』'
                        | '—'
                        | '…'
                        | '·'
                        | '～'
                        | '¥'
                        | '￥'
                )
        })
}
