//! Smart re-joining of selected Big Bang chips.

use serde::{Deserialize, Serialize};

use super::{is_pure_punctuation, BigBangToken};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RejoinMode {
    /// If selected chips are strictly contiguous in the original text, slice the original
    /// substring verbatim; if discontinuous, apply CJK/Latin typography-aware spacing.
    Smart,
    Space,
    Newline,
    Raw,
}

fn is_cjk(c: char) -> bool {
    let cp = c as u32;
    (0x4E00..=0x9FFF).contains(&cp)
        || (0x3400..=0x4DBF).contains(&cp)
        || (0x3040..=0x30FF).contains(&cp)
        || (0xAC00..=0xD7AF).contains(&cp)
}

fn is_latin_or_digit(c: char) -> bool {
    c.is_ascii_alphanumeric()
}

/// Rejoin selected tokens (by `token.index`) in ascending index order.
pub fn rejoin_tokens(
    original_text: &str,
    tokens: &[BigBangToken],
    selected_indices: &[usize],
    mode: RejoinMode,
) -> String {
    let mut idxs: Vec<usize> = selected_indices
        .iter()
        .copied()
        .filter(|&i| i < tokens.len())
        .collect();
    idxs.sort_unstable();
    idxs.dedup();
    if idxs.is_empty() {
        return String::new();
    }

    match mode {
        RejoinMode::Space => idxs
            .iter()
            .map(|&i| tokens[i].text.as_str())
            .collect::<Vec<_>>()
            .join(" "),
        RejoinMode::Newline => idxs
            .iter()
            .map(|&i| tokens[i].text.as_str())
            .collect::<Vec<_>>()
            .join("\n"),
        RejoinMode::Raw => idxs
            .iter()
            .map(|&i| tokens[i].text.as_str())
            .collect::<Vec<_>>()
            .concat(),
        RejoinMode::Smart => {
            // Check if selected indices are strictly contiguous in the token stream!
            let is_contiguous = idxs.windows(2).all(|w| w[1] == w[0] + 1);
            if is_contiguous {
                let first = &tokens[idxs[0]];
                let last = &tokens[*idxs.last().unwrap()];
                if first.byte_start <= last.byte_end && last.byte_end <= original_text.len() {
                    return original_text[first.byte_start..last.byte_end].to_string();
                }
            }

            let mut out = String::new();
            for (pos, &idx) in idxs.iter().enumerate() {
                let cur = &tokens[idx].text;
                if pos > 0 {
                    let prev = &tokens[idxs[pos - 1]].text;
                    let prev_last = prev.chars().last();
                    let cur_first = cur.chars().next();
                    let need_space = match (prev_last, cur_first) {
                        (Some(p), Some(c)) => {
                            if is_pure_punctuation(prev) || is_pure_punctuation(cur) {
                                false
                            } else if is_latin_or_digit(p) && is_latin_or_digit(c) {
                                true
                            } else if (is_cjk(p) && is_latin_or_digit(c))
                                || (is_latin_or_digit(p) && is_cjk(c))
                            {
                                true
                            } else {
                                false
                            }
                        }
                        _ => false,
                    };
                    if need_space {
                        out.push(' ');
                    }
                }
                out.push_str(cur);
            }
            out
        }
    }
}
