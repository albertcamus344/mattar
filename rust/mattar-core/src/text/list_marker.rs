//! Pure, allocation-free list-marker classifier shared by PDF line-gutter detection
//! (`pdf/parser.rs`) and paragraph reconstruction (`text/flow.rs`).

/// Semantic category of a recognized list or section marker.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum ListMarkerKind {
    /// Explicit bullet symbol (e.g. `•`, `▪`, `–`, `-`, `*`, or PUA bullet glyphs).
    ExplicitBullet,
    /// Explicitly delimited list marker (e.g. `1.`, `12)`, `(1)`, `a)`, `iv.`).
    DelimitedMarker,
    /// Undelimited dotted numeric token (e.g. `3.1`, `3.14`, `2.1.3`) that may be either
    /// a section heading (`3.1 Original GAE Launcher`) or a wrapped prose decimal (`3.14 is`).
    AmbiguousDottedNumber,
}

const MAX_MARKER_CHARS: usize = 8;

/// Returns true if `ch` is an explicit bullet glyph that can appear as a standalone token
/// or line-leading marker.
fn is_bullet_symbol(ch: char) -> bool {
    matches!(
        ch,
        '•' | '·'
            | '▪'
            | '▫'
            | '◦'
            | '○'
            | '●'
            | '■'
            | '□'
            | '◆'
            | '◇'
            | '➢'
            | '➣'
            | '➤'
            | '➔'
            | '→'
            | '⇒'
            | '✓'
            | '✔'
            | '✗'
            | '✘'
            | '-'
            | '–'
            | '—'
            | '*'
            | '∑'
            | '▸'
            | '►'
            | '∙'
            | '‣'
    ) || ('\u{E000}'..='\u{F8FF}').contains(&ch)
}

/// Validates a numeric stem like `"1"`, `"12"`, `"1.2"`, `"3.1.4"`:
/// must contain at least one ASCII digit, only ASCII digits and `.`, no leading/trailing `.`,
/// and no consecutive `..`.
fn is_valid_numeric_stem(stem: &str) -> bool {
    let bytes = stem.as_bytes();
    if bytes.is_empty() || bytes[0] == b'.' || bytes[bytes.len() - 1] == b'.' {
        return false;
    }
    let mut prev_dot = false;
    for &b in bytes {
        if b == b'.' {
            if prev_dot {
                return false;
            }
            prev_dot = true;
        } else if b.is_ascii_digit() {
            prev_dot = false;
        } else {
            return false;
        }
    }
    true
}

/// Validates an alphabetic or short Roman numeral stem like `"a"`, `"A"`, `"ii"`, `"iv"`, `"IX"`.
fn is_valid_alpha_or_roman_stem(stem: &str) -> bool {
    if stem.is_empty() {
        return false;
    }
    let bytes = stem.as_bytes();
    if bytes.len() == 1 && bytes[0].is_ascii_alphabetic() {
        return true;
    }
    bytes.len() <= 4
        && bytes
            .iter()
            .all(|b| matches!(b.to_ascii_lowercase(), b'i' | b'v' | b'x'))
}

/// Classifies a single trimmed marker token (no internal whitespace).
///
/// When `allow_lowercase_o_bullet` is true (used by `parser.rs` for standalone gutter tokens),
/// a lone `'o'` is treated as an `ExplicitBullet`.
fn classify_token(token: &str, allow_lowercase_o_bullet: bool) -> Option<ListMarkerKind> {
    if token.is_empty() || token.chars().count() > MAX_MARKER_CHARS {
        return None;
    }

    let mut chars = token.chars();
    if let (Some(ch), None) = (chars.next(), chars.next()) {
        if is_bullet_symbol(ch) || (allow_lowercase_o_bullet && ch == 'o') {
            return Some(ListMarkerKind::ExplicitBullet);
        }
    }

    let bytes = token.as_bytes();
    let last = *bytes.last()?;
    if last == b')' {
        let stem = if bytes[0] == b'(' {
            &token[1..token.len() - 1]
        } else {
            &token[..token.len() - 1]
        };
        if is_valid_numeric_stem(stem) || is_valid_alpha_or_roman_stem(stem) {
            return Some(ListMarkerKind::DelimitedMarker);
        }
        return None;
    }

    if last == b'.' {
        // Reject unbalanced opening parenthesis like "(1."
        if bytes[0] == b'(' {
            return None;
        }
        let stem = &token[..token.len() - 1];
        if is_valid_numeric_stem(stem) || is_valid_alpha_or_roman_stem(stem) {
            return Some(ListMarkerKind::DelimitedMarker);
        }
        return None;
    }

    // Ambiguous dotted number: e.g. "3.1", "3.14", "1.2.3" (must contain at least one '.'
    // and valid digit-only segments so bare numbers like "2024" or "100" are rejected).
    if bytes.contains(&b'.') && is_valid_numeric_stem(token) {
        return Some(ListMarkerKind::AmbiguousDottedNumber);
    }

    None
}

/// Classifies a standalone prefix token (used by `pdf/parser.rs` gutter detection).
pub(crate) fn classify_standalone_list_marker(text: &str) -> Option<ListMarkerKind> {
    classify_token(text.trim(), true)
}

/// Classifies a list or section marker at the start of a trimmed line (used by `text/flow.rs`).
///
/// Requires trailing whitespace after the marker token and rejects bare numbers, bare quantities,
/// unbalanced parentheses, over-long tokens (> 8 chars), and leading periods.
pub(crate) fn classify_line_list_marker(trimmed: &str) -> Option<ListMarkerKind> {
    let ws_idx = trimmed.find(char::is_whitespace)?;
    let token = &trimmed[..ws_idx];
    classify_token(token, false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classifies_explicit_bullets_and_delimited_markers() {
        assert_eq!(
            classify_line_list_marker("• First item"),
            Some(ListMarkerKind::ExplicitBullet)
        );
        assert_eq!(
            classify_line_list_marker("- Dash item"),
            Some(ListMarkerKind::ExplicitBullet)
        );
        assert_eq!(
            classify_line_list_marker("* Star item"),
            Some(ListMarkerKind::ExplicitBullet)
        );
        assert_eq!(
            classify_line_list_marker("\u{E001} PUA bullet"),
            Some(ListMarkerKind::ExplicitBullet)
        );
        assert_eq!(
            classify_line_list_marker("1. Numbered"),
            Some(ListMarkerKind::DelimitedMarker)
        );
        assert_eq!(
            classify_line_list_marker("12) Paren numbered"),
            Some(ListMarkerKind::DelimitedMarker)
        );
        assert_eq!(
            classify_line_list_marker("(1) Wrapped numbered"),
            Some(ListMarkerKind::DelimitedMarker)
        );
        assert_eq!(
            classify_line_list_marker("a) Alpha"),
            Some(ListMarkerKind::DelimitedMarker)
        );
        assert_eq!(
            classify_line_list_marker("iv. Roman"),
            Some(ListMarkerKind::DelimitedMarker)
        );
        assert_eq!(
            classify_standalone_list_marker("o"),
            Some(ListMarkerKind::ExplicitBullet)
        );
        assert_eq!(
            classify_standalone_list_marker("\u{F0B7}"),
            Some(ListMarkerKind::ExplicitBullet)
        );
    }

    #[test]
    fn classifies_ambiguous_dotted_numbers_and_rejects_prose_numbers() {
        assert_eq!(
            classify_line_list_marker("3.1 Original GAE Launcher"),
            Some(ListMarkerKind::AmbiguousDottedNumber)
        );
        assert_eq!(
            classify_line_list_marker("3.14 is approximately pi"),
            Some(ListMarkerKind::AmbiguousDottedNumber)
        );
        assert_eq!(classify_line_list_marker("2024 was a strong year"), None);
        assert_eq!(classify_line_list_marker("100 million users"), None);
        assert_eq!(classify_line_list_marker(". Describe the lifecycle"), None);
        assert_eq!(classify_line_list_marker(". foo"), None);
        assert_eq!(classify_line_list_marker(".. foo"), None);
        assert_eq!(classify_line_list_marker("(1. unbalanced"), None);
        assert_eq!(classify_line_list_marker("123456789. too long"), None);
        assert_eq!(classify_line_list_marker("1.NoSpace"), None);
        assert_eq!(classify_line_list_marker("-hyphenated"), None);
        assert_eq!(classify_line_list_marker("o not a line bullet"), None);
    }
}
