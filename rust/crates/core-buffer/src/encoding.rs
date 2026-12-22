//! Strict coordinate conversions across UTF-8 bytes, Unicode scalar indices,
//! UTF-16 code units (Android/LSP), and visual screen columns.

use ropey::RopeSlice;
use thiserror::Error;
use unicode_segmentation::UnicodeSegmentation;
use unicode_width::UnicodeWidthStr;

/// Absolute UTF-8 byte offset within a document or line.
#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct ByteOffset(pub usize);

/// Unicode scalar (`char`) index within a document or line.
#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct CharIdx(pub usize);

/// UTF-16 code-unit column within a line (used by Android `InputConnection`, `Canvas`, and LSP).
#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct Utf16Col(pub u32);

/// Visual column on screen after expanding tabs and accounting for wide CJK/emoji cells.
#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct VisualCol(pub u32);

/// Errors emitted by buffer indexing and coordinate conversion operations.
#[derive(Debug, Error, Eq, PartialEq)]
pub enum BufferError {
    #[error("line index {line} out of bounds (total lines: {total_lines})")]
    LineOutOfBounds { line: usize, total_lines: usize },
    #[error("offset {offset} out of bounds (max: {max})")]
    OffsetOutOfBounds { offset: usize, max: usize },
}

/// Returns the length of a line slice without its trailing line ending (`\n` or `\r\n`).
pub fn line_content_char_len(line: RopeSlice<'_>) -> usize {
    let mut len = line.len_chars();
    if len > 0 && line.char(len - 1) == '\n' {
        len -= 1;
        if len > 0 && line.char(len - 1) == '\r' {
            len -= 1;
        }
    }
    len
}

/// Converts a UTF-8 byte offset inside `line` into a UTF-16 code-unit column.
pub fn line_byte_to_utf16(line: RopeSlice<'_>, byte_in_line: usize) -> Result<Utf16Col, BufferError> {
    let max_bytes = line.len_bytes();
    if byte_in_line > max_bytes {
        return Err(BufferError::OffsetOutOfBounds {
            offset: byte_in_line,
            max: max_bytes,
        });
    }
    let char_idx = line.byte_to_char(byte_in_line);
    let utf16_cu = line.char_to_utf16_cu(char_idx);
    Ok(Utf16Col(utf16_cu as u32))
}

/// Converts a UTF-16 code-unit column inside `line` into a valid UTF-8 byte boundary.
///
/// If `utf16_col` points at the trailing surrogate of a 4-byte UTF-8 character,
/// `ropey::utf16_cu_to_char` snaps safely to the start of that character.
pub fn utf16_to_line_byte(line: RopeSlice<'_>, utf16_col: Utf16Col) -> Result<usize, BufferError> {
    let max_utf16 = line.len_utf16_cu();
    let col = utf16_col.0 as usize;
    if col > max_utf16 {
        return Err(BufferError::OffsetOutOfBounds {
            offset: col,
            max: max_utf16,
        });
    }
    let char_idx = line.utf16_cu_to_char(col);
    Ok(line.char_to_byte(char_idx))
}

/// Advances one extended grapheme cluster forward from `byte_in_line`,
/// clamping cleanly to the end of `line_str` without splitting CRLF.
pub fn next_grapheme_byte(line_str: &str, byte_in_line: usize) -> usize {
    if byte_in_line >= line_str.len() {
        return line_str.len();
    }
    let tail = &line_str[byte_in_line..];
    match tail.graphemes(true).next() {
        Some(g) => byte_in_line + g.len(),
        None => line_str.len(),
    }
}

/// Moves one extended grapheme cluster backward from `byte_in_line`,
/// clamping cleanly to `0` without splitting CRLF or ZWJ sequences.
pub fn prev_grapheme_byte(line_str: &str, byte_in_line: usize) -> usize {
    let clamped = byte_in_line.min(line_str.len());
    if clamped == 0 {
        return 0;
    }
    let prefix = &line_str[..clamped];
    match prefix.graphemes(true).next_back() {
        Some(g) => clamped - g.len(),
        None => 0,
    }
}

/// Computes the visual screen column for `utf16_col` inside `line`,
/// expanding `\t` to `tab_size` stops and measuring wide CJK/emoji graphemes.
pub fn line_utf16_to_visual_col(
    line: RopeSlice<'_>,
    utf16_col: Utf16Col,
    tab_size: u32,
) -> Result<VisualCol, BufferError> {
    let byte_end = utf16_to_line_byte(line, utf16_col)?;
    let prefix = line.byte_slice(..byte_end).to_string();
    Ok(VisualCol(advance_visual_col(&prefix, 0, tab_size)))
}

/// Visual column reached after writing `text` from `visual_col`.
pub(crate) fn advance_visual_col(text: &str, mut visual_col: u32, tab_size: u32) -> u32 {
    let tab = tab_size.max(1);
    for grapheme in text.graphemes(true) {
        if grapheme == "\t" {
            let rem = visual_col % tab;
            visual_col += tab - rem;
        } else if grapheme == "\r" || grapheme == "\n" || grapheme == "\r\n" {
            continue;
        } else {
            // Emoji sequences and CJK ideographs occupy 2 terminal/monospaced cells where applicable.
            let width = grapheme_cell_width(grapheme);
            visual_col += width;
        }
    }
    visual_col
}

pub(crate) fn grapheme_cell_width(grapheme: &str) -> u32 {
    // Multi-scalar ZWJ emoji sequences render as a single wide glyph cell.
    if grapheme.contains('\u{200D}') || grapheme.contains('\u{FE0F}') {
        return 2;
    }
    (grapheme.width().max(1)) as u32
}

/// Converts a visual screen column (e.g. from mouse/pointer click) into the nearest UTF-16 column.
pub fn line_visual_col_to_utf16(
    line: RopeSlice<'_>,
    target_visual_col: u32,
    tab_size: u32,
) -> Utf16Col {
    let tab = tab_size.max(1);
    let content_chars = line_content_char_len(line);
    let content = line.slice(..content_chars).to_string();
    let mut visual_col = 0u32;
    let mut utf16_col = 0u32;

    for grapheme in content.graphemes(true) {
        let g_visual = if grapheme == "\t" {
            tab - (visual_col % tab)
        } else {
            grapheme_cell_width(grapheme)
        };
        let g_utf16 = grapheme.encode_utf16().count() as u32;

        if target_visual_col <= visual_col + (g_visual / 2) {
            return Utf16Col(utf16_col);
        }
        visual_col += g_visual;
        utf16_col += g_utf16;
        if target_visual_col < visual_col {
            return Utf16Col(utf16_col);
        }
    }

    Utf16Col(utf16_col)
}

/// Fast-path detector: returns `true` when `text` contains tabs or non-ASCII characters
/// requiring per-grapheme width measurement in the renderer.
pub fn line_has_complex_scripts(text: &str) -> bool {
    text.bytes().any(|b| b == b'\t' || b >= 0x80)
}

#[cfg(test)]
mod tests {
    use super::*;
    use ropey::Rope;

    #[test]
    fn spanish_nfc_characters_map_between_utf8_and_utf16() {
        let rope = Rope::from_str("Hola, año ñandú ¿qué tal?\n");
        let line = rope.line(0);
        // "Hola, añ" -> 'H'(1)o(1)l(1)a(1),(1) (1)a(1)ñ(2) => 9 UTF-8 bytes, 8 UTF-16 code units
        let byte_after_ene = "Hola, añ".len();
        assert_eq!(byte_after_ene, 9);
        assert_eq!(line_byte_to_utf16(line, byte_after_ene).unwrap(), Utf16Col(8));
        assert_eq!(utf16_to_line_byte(line, Utf16Col(8)).unwrap(), 9);
    }

    #[test]
    fn decomposed_nfd_accent_moves_as_single_grapheme() {
        let s = "cafe\u{0301}s"; // 'e' + U+0301 combining acute = 3 UTF-8 bytes, 2 UTF-16 code units; total 7 UTF-8 bytes, 6 UTF-16 cu
        let rope = Rope::from_str(s);
        let line = rope.line(0);
        assert_eq!(s.len(), 7);
        assert_eq!(line_byte_to_utf16(line, s.len()).unwrap(), Utf16Col(6));
        // Stepping forward from 'e' skips both 'e' and combining acute
        let next = next_grapheme_byte(s, 3);
        assert_eq!(&s[3..next], "e\u{0301}");
        assert_eq!(prev_grapheme_byte(s, next), 3);
    }

    #[test]
    fn four_byte_emoji_uses_surrogate_pair_in_utf16() {
        let s = "a🦀b";
        let rope = Rope::from_str(s);
        let line = rope.line(0);
        // 'a' (1) + '🦀' (4 UTF-8 bytes, 2 UTF-16 cu) + 'b' (1)
        assert_eq!(line_byte_to_utf16(line, "a🦀".len()).unwrap(), Utf16Col(3));
        assert_eq!(line_byte_to_utf16(line, s.len()).unwrap(), Utf16Col(4));
        // Mid-surrogate (UTF-16 col 2) snaps cleanly to start of '🦀' (byte 1)
        assert_eq!(utf16_to_line_byte(line, Utf16Col(2)).unwrap(), 1);
        assert_eq!(line_utf16_to_visual_col(line, Utf16Col(3), 4).unwrap(), VisualCol(3));
    }

    #[test]
    fn zwj_family_emoji_is_single_grapheme_cluster() {
        let family = "👨\u{200D}👩\u{200D}👧\u{200D}👦";
        let s = format!("x{}y", family);
        let rope = Rope::from_str(&s);
        let line = rope.line(0);
        assert_eq!(family.len(), 25);
        assert_eq!(line_byte_to_utf16(line, 1 + family.len()).unwrap(), Utf16Col(12));
        let after_family = next_grapheme_byte(&s, 1);
        assert_eq!(after_family, 1 + family.len());
        assert_eq!(prev_grapheme_byte(&s, after_family), 1);
    }

    #[test]
    fn cjk_and_tabs_expand_visual_columns() {
        let s = "\t日本語a";
        let rope = Rope::from_str(s);
        let line = rope.line(0);
        // '\t' -> col 4, three CJK chars -> 3 * 2 = 6 -> col 10, 'a' -> col 11
        assert_eq!(line_utf16_to_visual_col(line, Utf16Col(4), 4).unwrap(), VisualCol(10));
        assert_eq!(line_utf16_to_visual_col(line, Utf16Col(5), 4).unwrap(), VisualCol(11));
    }

    #[test]
    fn crlf_and_empty_line_boundaries() {
        let crlf = "ab\r\ncd";
        assert_eq!(next_grapheme_byte(crlf, 2), 4);
        assert_eq!(prev_grapheme_byte(crlf, 4), 2);

        let empty = Rope::from_str("");
        assert_eq!(line_content_char_len(empty.line(0)), 0);
        assert_eq!(line_byte_to_utf16(empty.line(0), 0).unwrap(), Utf16Col(0));
    }

    #[test]
    fn out_of_bounds_returns_typed_error() {
        let rope = Rope::from_str("abc");
        let line = rope.line(0);
        assert!(matches!(
            line_byte_to_utf16(line, 10),
            Err(BufferError::OffsetOutOfBounds { offset: 10, max: 3 })
        ));
        assert!(matches!(
            utf16_to_line_byte(line, Utf16Col(10)),
            Err(BufferError::OffsetOutOfBounds { offset: 10, max: 3 })
        ));
    }
}
