//! Stage 1: Deterministic span-preserving entity pre-pass.
//!
//! Recognizes structured spans (URLs, file paths, IPs, UUIDs, emails, phones, OTP codes,
//! tracking numbers, SemVer, currency, `@mentions`, `#hashtags`, `camelCase`/`snake_case`)
//! BEFORE statistical word segmentation so structured tokens are never shredded.

use once_cell::sync::Lazy;
use regex::Regex;
use serde::{Deserialize, Serialize};

use super::ChipCategory;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum EntityKind {
    Url,
    FilePath,
    Email,
    IpAddress,
    Uuid,
    MacAddress,
    HexColor,
    GitSha,
    IsoDateTime,
    OtpCode,
    TrackingNumber,
    PhoneNumber,
    SemVer,
    Currency,
    Mention,
    Hashtag,
    CodeIdentifier,
}

impl EntityKind {
    pub fn chip_category(self) -> ChipCategory {
        match self {
            Self::Url | Self::FilePath | Self::Email => ChipCategory::LinkPath,
            Self::IpAddress
            | Self::Uuid
            | Self::MacAddress
            | Self::HexColor
            | Self::GitSha
            | Self::IsoDateTime
            | Self::OtpCode
            | Self::TrackingNumber
            | Self::PhoneNumber
            | Self::SemVer
            | Self::Currency => ChipCategory::CodeNumber,
            Self::Mention | Self::Hashtag | Self::CodeIdentifier => ChipCategory::IdentifierEn,
        }
    }

    pub fn raw_tag(self) -> &'static str {
        match self {
            Self::Url => "ENTITY_URL",
            Self::FilePath => "ENTITY_PATH",
            Self::Email => "ENTITY_EMAIL",
            Self::IpAddress => "ENTITY_IP",
            Self::Uuid => "ENTITY_UUID",
            Self::MacAddress => "ENTITY_MAC",
            Self::HexColor => "ENTITY_COLOR",
            Self::GitSha => "ENTITY_SHA",
            Self::IsoDateTime => "ENTITY_DATETIME",
            Self::OtpCode => "ENTITY_OTP",
            Self::TrackingNumber => "ENTITY_TRACKING",
            Self::PhoneNumber => "ENTITY_PHONE",
            Self::SemVer => "ENTITY_SEMVER",
            Self::Currency => "ENTITY_CURRENCY",
            Self::Mention => "ENTITY_MENTION",
            Self::Hashtag => "ENTITY_HASHTAG",
            Self::CodeIdentifier => "ENTITY_IDENTIFIER",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProtectedSpan {
    pub start: usize,
    pub end: usize,
    pub kind: EntityKind,
    pub priority: u8,
}

static RE_URL: Lazy<Regex> = Lazy::new(|| {
    Regex::new(
        r#"(?i)\b(?:(?:https?|ftp|file)://|mailto:)[^\s<>"'`\u3000\u3001\u3002\uff0c\uff01\uff1f\uff1b\uff1a\u3010\u3011\u300a\u300b\u300c\u300d]+|\bwww\.[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+(?:/[^\s<>"'`\u3000\u3001\u3002\uff0c\uff01\uff1f\uff1b\uff1a\u3010\u3011\u300a\u300b\u300c\u300d]*)?"#,
    )
    .unwrap()
});

static RE_WIN_PATH: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?:[A-Za-z]:\\|\\\\[A-Za-z0-9._-]+\\)[^\s<>"'|?*\u3000\uff0c\u3002\uff1b\uff1a\u3010\u3011]+"#).unwrap()
});

static RE_POSIX_PATH: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?:^|[\s(\[「【'"])((?:~|\.\.?|)/(?:[A-Za-z0-9._@+-]+/)*[A-Za-z0-9._@+-]+)"#).unwrap()
});

static RE_EMAIL: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"#).unwrap()
});

static RE_UUID: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[1-7][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\b"#)
        .unwrap()
});

static RE_IPV4: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"\b(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?:\.(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}(?::\d{1,5}|/\d{1,2})?\b"#)
        .unwrap()
});

static RE_MAC: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?i)\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b"#).unwrap()
});

static RE_HEX_COLOR: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?i)#[0-9a-f]{6}(?:[0-9a-f]{2})?\b"#).unwrap()
});

static RE_ISO_DATETIME: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"\b\d{4}[-/]\d{1,2}[-/]\d{1,2}(?:[T\s]\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})?)?\b"#)
        .unwrap()
});

static RE_OTP_CUE: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?i)(?:验证码|校验码|动态码|取件码|确认码|安全码|提取码|口令|verification\s+code|passcode|otp|pin|code)\s*[:：是为为\s\-]*([A-Za-z0-9]{4,8})\b"#)
        .unwrap()
});

static RE_TRACKING: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"\b(?:SF\d{10,13}|YT\d{13}|JT\d{13}|ZT\d{12,13}|JD[A-Z0-9]{11,13}|1Z[A-Z0-9]{16}|[A-Z]{2,4}[-_]\d{6,14})\b"#)
        .unwrap()
});

static RE_PHONE: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?:\+\d{1,3}[-\s]?)?\b1[3-9]\d{9}\b|\+\d{1,3}[-\s]\d{2,4}[-\s]\d{3,4}[-\s]\d{3,4}\b"#)
        .unwrap()
});

static RE_SEMVER: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"\bv?\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?(?:\+[0-9A-Za-z.-]+)?\b"#).unwrap()
});

static RE_CURRENCY: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?:[¥￥$€£]\s?\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?|[¥￥$€£]\s?\d+(?:\.\d{1,2})?)"#)
        .unwrap()
});

static RE_GIT_SHA: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"\b[0-9a-f]{7,40}\b"#).unwrap()
});

static RE_MENTION: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?:^|[\s(\[「【])(@[A-Za-z0-9_\u4e00-\u9fff-]{1,32})"#).unwrap()
});

static RE_HASHTAG: Lazy<Regex> = Lazy::new(|| {
    Regex::new(r#"(?:^|[\s(\[「【])(#[A-Za-z0-9_\u4e00-\u9fff-]{2,32}#?)"#).unwrap()
});

static RE_CODE_IDENT: Lazy<Regex> = Lazy::new(|| {
    Regex::new(
        r#"\b(?:[a-z]+(?:[A-Z][a-z0-9]+)+|[A-Z][a-z0-9]+(?:[A-Z][a-z0-9]+)+|[A-Za-z][A-Za-z0-9]*(?:_[A-Za-z0-9]+)+|[a-z][a-z0-9]*(?:-[a-z0-9]+)+)\b"#,
    )
    .unwrap()
});

/// Trim unbalanced trailing punctuation from URLs while preserving balanced Wikipedia-style `(...)`.
fn trim_url_end(text: &str, start: usize, mut end: usize) -> usize {
    let slice = &text[start..end];
    let mut paren_delta: isize = 0;
    let mut bracket_delta: isize = 0;
    let mut brace_delta: isize = 0;
    for c in slice.chars() {
        match c {
            '(' => paren_delta += 1,
            ')' => paren_delta -= 1,
            '[' => bracket_delta += 1,
            ']' => bracket_delta -= 1,
            '{' => brace_delta += 1,
            '}' => brace_delta -= 1,
            _ => {}
        }
    }
    while end > start {
        let s = &text[start..end];
        let Some(last) = s.chars().last() else {
            break;
        };
        let strip = match last {
            '.' | ',' | ';' | ':' | '!' | '?' | '\'' | '"' => true,
            ')' if paren_delta < 0 => {
                paren_delta += 1;
                true
            }
            ']' if bracket_delta < 0 => {
                bracket_delta += 1;
                true
            }
            '}' if brace_delta < 0 => {
                brace_delta += 1;
                true
            }
            _ => false,
        };
        if strip {
            end -= last.len_utf8();
        } else {
            break;
        }
    }
    end
}

pub fn extract_protected_spans(text: &str) -> Vec<ProtectedSpan> {
    let mut candidates: Vec<ProtectedSpan> = Vec::new();

    // Priority 100: URLs
    for m in RE_URL.find_iter(text) {
        let end = trim_url_end(text, m.start(), m.end());
        if end > m.start() {
            candidates.push(ProtectedSpan {
                start: m.start(),
                end,
                kind: EntityKind::Url,
                priority: 100,
            });
        }
    }

    // Priority 95: File paths (Windows / POSIX)
    for m in RE_WIN_PATH.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::FilePath,
            priority: 95,
        });
    }
    for cap in RE_POSIX_PATH.captures_iter(text) {
        if let Some(m) = cap.get(1) {
            let s = m.as_str();
            // Avoid matching bare `/foo` unless it has a directory slash or extension or `~/`
            if s.starts_with("~/") || s.starts_with("./") || s.starts_with("../") || s.matches('/').count() >= 2 || s.contains('.') {
                candidates.push(ProtectedSpan {
                    start: m.start(),
                    end: m.end(),
                    kind: EntityKind::FilePath,
                    priority: 94,
                });
            }
        }
    }

    // Priority 92: Email
    for m in RE_EMAIL.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::Email,
            priority: 92,
        });
    }

    // Priority 90: UUID, MAC, IPv4, Hex Color
    for m in RE_UUID.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::Uuid,
            priority: 90,
        });
    }
    for m in RE_MAC.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::MacAddress,
            priority: 89,
        });
    }
    for m in RE_IPV4.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::IpAddress,
            priority: 88,
        });
    }
    for m in RE_HEX_COLOR.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::HexColor,
            priority: 87,
        });
    }

    // Priority 86: OTP code near explicit trigger cue
    for cap in RE_OTP_CUE.captures_iter(text) {
        if let Some(m) = cap.get(1) {
            let s = m.as_str();
            if s.chars().any(|c| c.is_ascii_digit()) {
                candidates.push(ProtectedSpan {
                    start: m.start(),
                    end: m.end(),
                    kind: EntityKind::OtpCode,
                    priority: 86,
                });
            }
        }
    }

    // Priority 84: ISO Date/Time
    for m in RE_ISO_DATETIME.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::IsoDateTime,
            priority: 84,
        });
    }

    // Priority 82: Tracking / Order numbers
    for m in RE_TRACKING.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::TrackingNumber,
            priority: 82,
        });
    }

    // Priority 80: Phone numbers
    for m in RE_PHONE.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::PhoneNumber,
            priority: 80,
        });
    }

    // Priority 78: SemVer & Currency
    for m in RE_SEMVER.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::SemVer,
            priority: 78,
        });
    }
    for m in RE_CURRENCY.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::Currency,
            priority: 76,
        });
    }

    // Priority 74: Git SHA (require mix of hex letters and digits to avoid matching plain numbers or English words)
    for m in RE_GIT_SHA.find_iter(text) {
        let s = m.as_str();
        let has_digit = s.bytes().any(|b| b.is_ascii_digit());
        let has_hex_letter = s.bytes().any(|b| matches!(b, b'a'..=b'f'));
        if has_digit && has_hex_letter {
            candidates.push(ProtectedSpan {
                start: m.start(),
                end: m.end(),
                kind: EntityKind::GitSha,
                priority: 74,
            });
        }
    }

    // Priority 70: @mentions and #hashtags
    for cap in RE_MENTION.captures_iter(text) {
        if let Some(m) = cap.get(1) {
            candidates.push(ProtectedSpan {
                start: m.start(),
                end: m.end(),
                kind: EntityKind::Mention,
                priority: 70,
            });
        }
    }
    for cap in RE_HASHTAG.captures_iter(text) {
        if let Some(m) = cap.get(1) {
            candidates.push(ProtectedSpan {
                start: m.start(),
                end: m.end(),
                kind: EntityKind::Hashtag,
                priority: 69,
            });
        }
    }

    // Priority 60: Code identifiers (`camelCase`, `PascalCase`, `snake_case`, `kebab-case`)
    for m in RE_CODE_IDENT.find_iter(text) {
        candidates.push(ProtectedSpan {
            start: m.start(),
            end: m.end(),
            kind: EntityKind::CodeIdentifier,
            priority: 60,
        });
    }

    // Resolve overlaps: highest priority wins, then longest span, then earliest start.
    candidates.sort_by(|a, b| {
        b.priority
            .cmp(&a.priority)
            .then_with(|| (b.end - b.start).cmp(&(a.end - a.start)))
            .then_with(|| a.start.cmp(&b.start))
    });

    // Resolve overlaps in O(K log K) using a BTreeMap of disjoint chosen intervals:
    // highest priority wins, then longest span, then earliest start.
    let mut chosen_intervals: std::collections::BTreeMap<usize, usize> =
        std::collections::BTreeMap::new();
    let mut chosen: Vec<ProtectedSpan> = Vec::new();
    for cand in candidates {
        let overlaps_prev = chosen_intervals
            .range(..=cand.start)
            .next_back()
            .is_some_and(|(_, &prev_end)| prev_end > cand.start);
        if overlaps_prev {
            continue;
        }
        let overlaps_next = chosen_intervals
            .range(cand.start..)
            .next()
            .is_some_and(|(&next_start, _)| next_start < cand.end);
        if overlaps_next {
            continue;
        }
        chosen_intervals.insert(cand.start, cand.end);
        chosen.push(cand);
    }

    chosen.sort_by_key(|s| s.start);
    chosen
}

/// Non-destructively split `camelCase`, `PascalCase`, `snake_case`, or `kebab-case` into sub-words.
pub fn sub_split_identifier(full_text: &str, start: usize, end: usize) -> Vec<(usize, usize)> {
    let slice = &full_text[start..end];
    let chars: Vec<(usize, char)> = slice.char_indices().collect();
    if chars.is_empty() {
        return Vec::new();
    }

    let mut out = Vec::new();
    let mut seg_start = 0usize;

    for i in 0..chars.len() {
        let (byte_off, ch) = chars[i];
        if ch == '_' || ch == '-' {
            if byte_off > seg_start {
                out.push((start + seg_start, start + byte_off));
            }
            seg_start = byte_off + ch.len_utf8();
            continue;
        }
        if i > 0 && ch.is_ascii_uppercase() {
            let prev = chars[i - 1].1;
            let next_lower = chars.get(i + 1).map(|(_, c)| c.is_ascii_lowercase()).unwrap_or(false);
            if prev.is_ascii_lowercase() || prev.is_ascii_digit() || (prev.is_ascii_uppercase() && next_lower) {
                if byte_off > seg_start {
                    out.push((start + seg_start, start + byte_off));
                }
                seg_start = byte_off;
            }
        }
    }
    if slice.len() > seg_start {
        out.push((start + seg_start, end));
    }
    out
}
