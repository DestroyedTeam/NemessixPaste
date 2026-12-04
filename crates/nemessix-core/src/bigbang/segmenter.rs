//! Stage 2: Offline CJK + English POS-aware segmentation via `jieba-rs` (MIT) and
//! `icu_segmenter` (Unicode-3.0, JA/KO/TH/multi-script + grapheme clusters).

use icu_segmenter::{
    GraphemeClusterSegmenter, GraphemeClusterSegmenterBorrowed, WordSegmenter,
    WordSegmenterBorrowed,
};
use jieba_rs::Jieba;
use once_cell::sync::Lazy;

use super::{is_pure_punctuation, ChipCategory};

static JIEBA: Lazy<Jieba> = Lazy::new(Jieba::new);
static WORD_SEGMENTER: Lazy<WordSegmenterBorrowed<'static>> =
    Lazy::new(|| WordSegmenter::new_auto(Default::default()));
static GRAPHEME_SEGMENTER: Lazy<GraphemeClusterSegmenterBorrowed<'static>> =
    Lazy::new(GraphemeClusterSegmenter::new);

/// Eagerly warms up the static Jieba dictionary and ICU4X segmenters on a background thread.
pub fn warm_up_segmenters() {
    let _ = &*JIEBA;
    let _ = &*WORD_SEGMENTER;
    let _ = &*GRAPHEME_SEGMENTER;
}

#[derive(Debug, Clone)]
pub struct ProsePiece {
    pub start: usize,
    pub end: usize,
    pub category: ChipCategory,
    pub raw_tag: String,
    pub is_punctuation: bool,
}

/// Segment text into extended grapheme cluster byte ranges `(start, end)`.
pub fn segment_graphemes(text: &str) -> Vec<(usize, usize)> {
    let mut bounds = GRAPHEME_SEGMENTER.segment_str(text);
    let mut prev = match bounds.next() {
        Some(p) => p,
        None => return Vec::new(),
    };
    let mut out = Vec::new();
    for next in bounds {
        if next > prev {
            out.push((prev, next));
        }
        prev = next;
    }
    out
}

fn contains_kana_or_hangul_or_thai(s: &str) -> bool {
    s.chars().any(|c| {
        let cp = c as u32;
        (0x3040..=0x30FF).contains(&cp) // Hiragana + Katakana
            || (0xAC00..=0xD7AF).contains(&cp) // Hangul syllables
            || (0x0E00..=0x0E7F).contains(&cp) // Thai
    })
}

fn contains_han(s: &str) -> bool {
    s.chars().any(|c| {
        let cp = c as u32;
        (0x4E00..=0x9FFF).contains(&cp)
            || (0x3400..=0x4DBF).contains(&cp)
            || (0xF900..=0xFAFF).contains(&cp)
    })
}

/// Lightweight closed-class & morphological English POS classifier for pure Latin words.
fn classify_english_word(word: &str) -> (ChipCategory, &'static str) {
    let low = word.to_ascii_lowercase();
    match low.as_str() {
        "the" | "a" | "an" | "and" | "or" | "but" | "if" | "in" | "on" | "at" | "to" | "for"
        | "of" | "with" | "by" | "from" | "as" | "into" | "about" | "over" | "after" | "before"
        | "between" | "through" | "during" | "without" | "under" | "that" | "which" | "who"
        | "whom" | "whose" | "where" | "when" | "while" | "because" | "although" | "than" => {
            (ChipCategory::FunctionPunct, "en_func")
        }
        "is" | "are" | "was" | "were" | "be" | "been" | "being" | "have" | "has" | "had"
        | "do" | "does" | "did" | "will" | "would" | "shall" | "should" | "can" | "could"
        | "may" | "might" | "must" | "copy" | "paste" | "sync" | "open" | "save" | "send"
        | "get" | "set" | "run" | "build" | "test" | "fix" | "update" | "merge" | "install"
        | "delete" | "select" | "extract" | "search" => (ChipCategory::Verb, "en_v"),
        "i" | "you" | "he" | "she" | "it" | "we" | "they" | "me" | "him" | "her" | "us"
        | "them" | "my" | "your" | "his" | "its" | "our" | "their" | "this" | "these"
        | "those" | "very" | "also" | "just" | "only" | "not" | "no" | "all" | "any" | "some"
        | "more" | "most" | "new" | "good" | "fast" | "best" | "clean" => {
            (ChipCategory::Modifier, "en_mod")
        }
        _ => {
            if word.chars().all(|c| c.is_ascii_digit() || c == '.' || c == ',') && word.chars().any(|c| c.is_ascii_digit()) {
                (ChipCategory::CodeNumber, "m")
            } else if low.ends_with("ing") || low.ends_with("ize") || low.ends_with("ise") {
                (ChipCategory::Verb, "en_v")
            } else if low.ends_with("ly") || low.ends_with("ful") || low.ends_with("ous") || low.ends_with("ive") {
                (ChipCategory::Modifier, "en_mod")
            } else {
                (ChipCategory::IdentifierEn, "eng")
            }
        }
    }
}

/// Map ICTCLAS POS tag emitted by `jieba-rs` into the 7 UI chip categories.
fn map_jieba_pos(word: &str, tag: &str) -> (ChipCategory, bool) {
    if is_pure_punctuation(word) || tag == "w" || tag == "x" {
        if word.chars().all(|c| c.is_ascii_digit() || c == '.') && word.chars().any(|c| c.is_ascii_digit()) {
            return (ChipCategory::CodeNumber, false);
        }
        if word.chars().any(|c| c.is_alphanumeric()) && !is_pure_punctuation(word) {
            return (ChipCategory::IdentifierEn, false);
        }
        return (ChipCategory::FunctionPunct, true);
    }

    if tag == "eng" || word.chars().all(|c| c.is_ascii_alphabetic()) {
        let (cat, _) = classify_english_word(word);
        return (cat, false);
    }

    if word.chars().all(|c| c.is_ascii_digit() || c == '.' || c == '%') && word.chars().any(|c| c.is_ascii_digit()) {
        return (ChipCategory::CodeNumber, false);
    }

    match tag {
        "m" | "mq" | "t" | "tg" => (ChipCategory::CodeNumber, false),
        "n" | "nr" | "nrfg" | "nrt" | "ns" | "nt" | "nz" | "ng" | "s" | "f" | "j" | "l" | "i" => {
            (ChipCategory::NounProper, false)
        }
        "v" | "vd" | "vn" | "vg" | "vi" | "vq" => (ChipCategory::Verb, false),
        "a" | "ad" | "an" | "ag" | "b" | "z" | "d" | "df" | "dg" | "r" | "rr" | "rz" | "rzt"
        | "rzs" | "rzv" | "ry" | "ryt" | "rys" | "ryv" | "rg" | "q" => {
            (ChipCategory::Modifier, false)
        }
        "p" | "c" | "u" | "ud" | "ug" | "uj" | "ul" | "uv" | "uz" | "e" | "y" | "o" | "h" | "k" => {
            (ChipCategory::FunctionPunct, false)
        }
        _ => (ChipCategory::NounProper, false),
    }
}

/// Segment a prose slice (already stripped of Stage-1 protected entities).
pub fn segment_prose_slice(slice: &str) -> Vec<ProsePiece> {
    if slice.trim().is_empty() {
        return Vec::new();
    }

    // Use ICU4X WordSegmenter for Japanese/Korean/Thai slices so non-Chinese scripts
    // get proper dictionary/LSTM boundaries instead of Chinese-only Jieba heuristics.
    if contains_kana_or_hangul_or_thai(slice) && !contains_han(slice) {
        return segment_with_icu(slice);
    }

    if contains_han(slice) {
        let tagged = JIEBA.tag(slice, true);
        let mut pieces = Vec::with_capacity(tagged.len());
        let mut offset = 0usize;
        for t in tagged {
            let w_len = t.word.len();
            let start = offset;
            let end = (offset + w_len).min(slice.len());
            offset = end;
            if t.word.trim().is_empty() {
                continue;
            }
            let (category, is_punct) = map_jieba_pos(t.word, t.tag);
            pieces.push(ProsePiece {
                start,
                end,
                category,
                raw_tag: t.tag.to_string(),
                is_punctuation: is_punct,
            });
        }
        return pieces;
    }

    // Pure Latin/numbers/other scripts -> ICU4X WordSegmenter + English POS heuristic.
    segment_with_icu(slice)
}

fn segment_with_icu(slice: &str) -> Vec<ProsePiece> {
    let mut iter = WORD_SEGMENTER.segment_str(slice);
    let mut prev = match iter.next() {
        Some(p) => p,
        None => return Vec::new(),
    };
    let mut out = Vec::new();
    for next in iter {
        if next > prev {
            let tok = &slice[prev..next];
            if !tok.trim().is_empty() {
                let is_punct = is_pure_punctuation(tok);
                let (category, raw_tag) = if is_punct {
                    (ChipCategory::FunctionPunct, "w")
                } else if tok.chars().all(|c| c.is_ascii_alphabetic() || c == '\'') {
                    classify_english_word(tok)
                } else if tok.chars().any(|c| c.is_ascii_digit()) {
                    (ChipCategory::CodeNumber, "m")
                } else {
                    (ChipCategory::NounProper, "icu_word")
                };
                out.push(ProsePiece {
                    start: prev,
                    end: next,
                    category,
                    raw_tag: raw_tag.to_string(),
                    is_punctuation: is_punct,
                });
            }
        }
        prev = next;
    }
    out
}
