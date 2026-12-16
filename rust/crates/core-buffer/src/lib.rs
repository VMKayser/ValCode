//! Core text buffer backed by `ropey::Rope`.
//!
//! Documents live exclusively in Rust memory (Rule R-01), exposing deterministic
//! line-based UTF-16 queries for the Android UI and LSP clients.

pub mod encoding;

use encoding::{line_content_char_len, utf16_to_line_byte, BufferError, Utf16Col};
use ropey::Rope;

/// Line ending convention detected or configured for a document.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub enum LineEnding {
    Lf,
    Crlf,
}

impl LineEnding {
    pub fn as_str(self) -> &'static str {
        match self {
            LineEnding::Lf => "\n",
            LineEnding::Crlf => "\r\n",
        }
    }
}

/// Detects the dominant line-ending style of `text`, defaulting to `Lf`.
pub fn detect_line_ending(text: &str) -> LineEnding {
    if text.contains("\r\n") {
        LineEnding::Crlf
    } else {
        LineEnding::Lf
    }
}

/// An in-memory text document with monotonic versioning and dirty tracking.
#[derive(Debug, Clone)]
pub struct Document {
    id: u64,
    rope: Rope,
    version: u64,
    saved_version: u64,
    line_ending: LineEnding,
}

impl Document {
    /// Creates a new document from initial UTF-8 text.
    pub fn from_str(id: u64, text: &str) -> Self {
        Self {
            id,
            rope: Rope::from_str(text),
            version: 1,
            saved_version: 1,
            line_ending: detect_line_ending(text),
        }
    }

    pub fn id(&self) -> u64 {
        self.id
    }

    pub fn version(&self) -> u64 {
        self.version
    }

    pub fn is_dirty(&self) -> bool {
        self.version != self.saved_version
    }

    pub fn line_ending(&self) -> LineEnding {
        self.line_ending
    }

    pub fn line_count(&self) -> usize {
        self.rope.len_lines()
    }

    pub fn utf8_byte_len(&self) -> usize {
        self.rope.len_bytes()
    }

    pub fn utf16_len(&self) -> usize {
        self.rope.len_utf16_cu()
    }

    /// Returns the line text without its trailing `\n` or `\r\n`, if `line_idx` is valid.
    pub fn line_text(&self, line_idx: usize) -> Option<String> {
        if line_idx >= self.rope.len_lines() {
            return None;
        }
        let line = self.rope.line(line_idx);
        let len = line_content_char_len(line);
        Some(line.slice(..len).to_string())
    }

    /// Inserts `text` at `(line_idx, utf16_col)` and bumps the monotonic version.
    pub fn insert_at_utf16(
        &mut self,
        line_idx: usize,
        col: Utf16Col,
        text: &str,
    ) -> Result<(), BufferError> {
        let total_lines = self.rope.len_lines();
        if line_idx >= total_lines {
            return Err(BufferError::LineOutOfBounds {
                line: line_idx,
                total_lines,
            });
        }
        let line = self.rope.line(line_idx);
        let max_content_utf16 = line.slice(..line_content_char_len(line)).len_utf16_cu();
        let clamped_col = Utf16Col((col.0 as usize).min(max_content_utf16) as u32);
        let byte_in_line = utf16_to_line_byte(line, clamped_col)?;
        let line_start_char = self.rope.line_to_char(line_idx);
        let insert_char = line_start_char + line.byte_to_char(byte_in_line);
        self.rope.insert(insert_char, text);
        self.version += 1;
        Ok(())
    }

    /// Marks the current buffer state as saved.
    pub fn mark_saved(&mut self) {
        self.saved_version = self.version;
    }

    /// Computes `(visual_cols, grapheme_count)` for line 0 without exposing `ropey` externally.
    pub fn first_line_metrics(&self, tab_size: u32) -> Result<(u32, u32), BufferError> {
        use encoding::{line_byte_to_utf16, line_utf16_to_visual_col, next_grapheme_byte};

        let first_text = self.line_text(0).unwrap_or_default();
        if first_text.is_empty() {
            return Ok((0, 0));
        }

        let mut grapheme_count = 0u32;
        let mut cursor = 0usize;
        while cursor < first_text.len() {
            let next = next_grapheme_byte(&first_text, cursor);
            if next <= cursor {
                break;
            }
            grapheme_count += 1;
            cursor = next;
        }

        let line = self.rope.line(0);
        let content_chars = line_content_char_len(line);
        let content_slice = line.slice(..content_chars);
        let content_bytes = content_slice.len_bytes();
        let utf16_end = line_byte_to_utf16(content_slice, content_bytes)?;
        let visual = line_utf16_to_visual_col(content_slice, utf16_end, tab_size)?;
        Ok((visual.0, grapheme_count))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn document_preserves_crlf_and_tracks_utf16_inserts() {
        let mut doc = Document::from_str(1, "fn main() {}\r\n// Español ñ 🦀");
        assert_eq!(doc.line_ending(), LineEnding::Crlf);
        assert_eq!(doc.line_count(), 2);
        assert!(!doc.is_dirty());
        assert_eq!(doc.line_text(0).as_deref(), Some("fn main() {}"));

        doc.insert_at_utf16(1, Utf16Col(11), "á").unwrap();
        assert!(doc.is_dirty());
        assert_eq!(doc.version(), 2);
        assert_eq!(doc.line_text(1).as_deref(), Some("// Español áñ 🦀"));

        doc.mark_saved();
        assert!(!doc.is_dirty());
    }

    #[test]
    fn document_handles_empty_input() {
        let doc = Document::from_str(7, "");
        assert_eq!(doc.line_count(), 1);
        assert_eq!(doc.line_text(0).as_deref(), Some(""));
        assert_eq!(doc.utf8_byte_len(), 0);
        assert_eq!(doc.utf16_len(), 0);
    }
}
