//! Core text buffer backed by `ropey::Rope`.
//!
//! Documents live exclusively in Rust memory (Rule R-01), exposing multi-cursor
//! editing, transactional Undo/Redo, UTF-8/UTF-16/grapheme coordinate conversions,
//! find/replace, and fast viewport line extraction.

pub mod encoding;
pub mod selection;
pub mod undo;

use encoding::{
    line_content_char_len, line_utf16_to_visual_col, line_visual_col_to_utf16,
    next_grapheme_byte, prev_grapheme_byte, utf16_to_line_byte, BufferError, ByteOffset, Utf16Col,
};
use ropey::{Rope, RopeSlice};
use selection::{next_word_boundary, prev_word_boundary, word_bounds_at, Selection, SelectionSet};
use std::collections::BTreeSet;
use undo::{TextEdit, Transaction, UndoHistory};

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

    pub fn label(self) -> &'static str {
        match self {
            LineEnding::Lf => "LF",
            LineEnding::Crlf => "CRLF",
        }
    }
}

/// Cursor movement directions shared across desktop keyboard and future touch inputs.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub enum MoveDirection {
    Left,
    Right,
    Up,
    Down,
    LineStart,
    LineEnd,
    DocStart,
    DocEnd,
    PageUp(u32),
    PageDown(u32),
}

/// Detects the dominant line-ending style of `text`, defaulting to `Lf`.
pub fn detect_line_ending(text: &str) -> LineEnding {
    if text.contains("\r\n") {
        LineEnding::Crlf
    } else {
        LineEnding::Lf
    }
}

/// An in-memory text document with multi-cursor selections, composing state, and undo history.
#[derive(Debug, Clone)]
pub struct Document {
    id: u64,
    rope: Rope,
    version: u64,
    saved_version: u64,
    line_ending: LineEnding,
    selections: SelectionSet,
    composing: Option<(usize, usize)>,
    history: UndoHistory,
    find_matches: Vec<(usize, usize)>,
    folded_lines: BTreeSet<u32>,
    file_path: Option<String>,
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
            selections: SelectionSet::single(0),
            composing: None,
            history: UndoHistory::default(),
            find_matches: Vec::new(),
            folded_lines: BTreeSet::new(),
            file_path: None,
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

    pub fn mark_saved(&mut self) {
        self.saved_version = self.version;
    }

    pub fn line_ending(&self) -> LineEnding {
        self.line_ending
    }

    pub fn set_file_path(&mut self, path: Option<String>) {
        self.file_path = path;
    }

    pub fn file_path(&self) -> Option<&str> {
        self.file_path.as_deref()
    }

    pub fn rope(&self) -> &Rope {
        &self.rope
    }

    pub fn full_text(&self) -> String {
        self.rope.to_string()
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

    pub fn selections(&self) -> &SelectionSet {
        &self.selections
    }

    pub fn composing_range(&self) -> Option<(usize, usize)> {
        self.composing
    }

    pub fn find_matches(&self) -> &[(usize, usize)] {
        &self.find_matches
    }

    pub fn folded_lines(&self) -> &BTreeSet<u32> {
        &self.folded_lines
    }

    pub fn is_folded(&self, line: u32) -> bool {
        self.folded_lines.contains(&line)
    }

    pub fn toggle_fold(&mut self, line: u32) {
        if !self.folded_lines.remove(&line) {
            self.folded_lines.insert(line);
        }
        self.version += 1;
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

    /// Returns `(line_idx, byte_in_line)` clamped to valid line content (never inside `\r\n`).
    pub fn byte_to_line_col(&self, abs_byte: usize) -> (usize, usize) {
        let clamped_byte = abs_byte.min(self.rope.len_bytes());
        let char_idx = self.rope.byte_to_char(clamped_byte);
        let line_idx = self.rope.char_to_line(char_idx);
        let line = self.rope.line(line_idx);
        let line_start_byte = self.rope.line_to_byte(line_idx);
        let content_bytes = line_content_byte_len(line);
        let byte_in_line = clamped_byte.saturating_sub(line_start_byte).min(content_bytes);
        (line_idx, byte_in_line)
    }

    /// Returns primary cursor as `(0-based line, 0-based utf16_col, 0-based visual_col)`.
    pub fn primary_cursor_position(&self, tab_size: u32) -> (u32, u32, u32) {
        let head = self.selections.primary().head.0;
        let (line_idx, byte_in_line) = self.byte_to_line_col(head);
        let line = self.rope.line(line_idx);
        let char_in_line = line.byte_to_char(byte_in_line);
        let utf16 = Utf16Col(line.char_to_utf16_cu(char_in_line) as u32);
        let visual = line_utf16_to_visual_col(line, utf16, tab_size)
            .map(|v| v.0)
            .unwrap_or(utf16.0);
        (line_idx as u32, utf16.0, visual)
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
        let abs_byte = self.rope.line_to_byte(line_idx) + byte_in_line;
        self.selections = SelectionSet::single(abs_byte);
        self.insert_text(text, 0);
        Ok(())
    }

    /// Moves primary cursor directly to 0-based `(line_idx, col_utf16)`.
    pub fn jump_to_utf16(&mut self, line_idx: usize, col_utf16: u32) {
        let total_lines = self.rope.len_lines().max(1);
        let target_line = line_idx.min(total_lines - 1);
        let line = self.rope.line(target_line);
        let max_utf16 = line.slice(..line_content_char_len(line)).len_utf16_cu();
        let clamped_col = Utf16Col((col_utf16 as usize).min(max_utf16) as u32);
        let byte_in_line = utf16_to_line_byte(line, clamped_col).unwrap_or(0);
        let abs_byte = self.rope.line_to_byte(target_line) + byte_in_line;
        self.selections = SelectionSet::single(abs_byte);
        self.version += 1;
    }

    /// Applies LSP formatting edits (`(start_line, start_u16, end_line, end_u16, new_text)`).
    pub fn apply_line_col_edits(
        &mut self,
        edits_in: &[(u32, u32, u32, u32, String)],
        now_ms: u64,
    ) {
        if edits_in.is_empty() {
            return;
        }
        let mut sorted = edits_in.to_vec();
        sorted.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| b.1.cmp(&a.1)));

        let mut text_edits = Vec::with_capacity(sorted.len());
        for (sl, sc, el, ec, new_text) in sorted {
            let start_b = self.line_col_utf16_to_byte(sl as usize, sc);
            let end_b = self.line_col_utf16_to_byte(el as usize, ec).max(start_b);
            text_edits.push(TextEdit {
                start_byte: start_b,
                deleted: self.slice_bytes_to_string(start_b, end_b),
                inserted: new_text,
            });
        }
        self.apply_edits_as_transaction(text_edits, now_ms, false);
    }

    fn line_col_utf16_to_byte(&self, line_idx: usize, col_utf16: u32) -> usize {
        let total = self.rope.len_lines().max(1);
        let l = line_idx.min(total - 1);
        let slice = self.rope.line(l);
        let max_u16 = slice.slice(..line_content_char_len(slice)).len_utf16_cu();
        let clamped = Utf16Col((col_utf16 as usize).min(max_u16) as u32);
        let b = utf16_to_line_byte(slice, clamped).unwrap_or(0);
        self.rope.line_to_byte(l) + b
    }

    /// Inserts `text` across all active selections (or replaces active composing range).
    pub fn insert_text(&mut self, text: &str, now_ms: u64) {
        if text.is_empty() && self.composing.is_none() {
            return;
        }
        if let Some((comp_start, comp_end)) = self.composing.take() {
            let clean_start = comp_start.min(self.rope.len_bytes());
            let clean_end = comp_end.min(self.rope.len_bytes()).max(clean_start);
            self.selections = SelectionSet::single_range(clean_start, clean_end);
        }

        let is_newline = text == "\n" || text == "\r\n";
        let normalized_input = if !is_newline && text.contains('\n') {
            normalize_newlines(text, self.line_ending)
        } else {
            text.to_owned()
        };

        let mut edits = Vec::with_capacity(self.selections.ranges.len());
        for sel in &self.selections.ranges {
            let start = sel.start().min(self.rope.len_bytes());
            let end = sel.end().min(self.rope.len_bytes());
            let inserted = if is_newline {
                let (line_idx, byte_in_line) = self.byte_to_line_col(start);
                let line_str = self.line_text(line_idx).unwrap_or_default();
                let prefix = &line_str[..byte_in_line.min(line_str.len())];
                let indent: String = prefix
                    .chars()
                    .take_while(|c| *c == ' ' || *c == '\t')
                    .collect();
                format!("{}{}", self.line_ending.as_str(), indent)
            } else {
                normalized_input.clone()
            };
            edits.push(TextEdit {
                start_byte: start,
                deleted: self.slice_bytes_to_string(start, end),
                inserted,
            });
        }

        let coalescable = !is_newline && !text.contains('\n') && text.chars().count() <= 4;
        self.apply_edits_as_transaction(edits, now_ms, coalescable);
    }

    /// Updates Android IME composing text without recording undo transactions until committed.
    pub fn set_composing_text(&mut self, text: &str) {
        let (start, end) = match self.composing {
            Some((s, e)) => (
                s.min(self.rope.len_bytes()),
                e.min(self.rope.len_bytes()).max(s.min(self.rope.len_bytes())),
            ),
            None => {
                let p = self.selections.primary();
                (p.start(), p.end())
            }
        };

        let start_char = self.rope.byte_to_char(start);
        let end_char = self.rope.byte_to_char(end);
        self.rope.remove(start_char..end_char);
        self.rope.insert(start_char, text);
        let new_end = start + text.len();
        self.composing = if text.is_empty() {
            None
        } else {
            Some((start, new_end))
        };
        self.selections = SelectionSet::single(new_end);
        self.version += 1;
    }

    /// Commits any pending IME composing range as an undoable edit.
    pub fn finish_composing_text(&mut self) {
        if let Some((start, end)) = self.composing.take() {
            let clean_start = start.min(self.rope.len_bytes());
            let clean_end = end.min(self.rope.len_bytes()).max(clean_start);
            let inserted = self.slice_bytes_to_string(clean_start, clean_end);
            if !inserted.is_empty() {
                let tx = Transaction {
                    edits: vec![TextEdit {
                        start_byte: clean_start,
                        deleted: String::new(),
                        inserted,
                    }],
                    before: SelectionSet::single(clean_start),
                    after: SelectionSet::single(clean_end),
                    timestamp_ms: 0,
                    coalescable: false,
                };
                self.history.push(tx);
            }
            self.selections = SelectionSet::single(clean_end);
            self.version += 1;
        }
    }

    /// Deletes one grapheme cluster (or line break) backward at each cursor, or deletes selections.
    pub fn backspace(&mut self, now_ms: u64) {
        self.finish_composing_text();
        let mut edits = Vec::with_capacity(self.selections.ranges.len());

        for sel in &self.selections.ranges {
            let (del_start, del_end) = if !sel.is_empty() {
                (sel.start(), sel.end())
            } else {
                let pos = sel.start().min(self.rope.len_bytes());
                if pos == 0 {
                    continue;
                }
                let (line_idx, byte_in_line) = self.byte_to_line_col(pos);
                if byte_in_line > 0 {
                    let line_start = self.rope.line_to_byte(line_idx);
                    let line_str = self.line_text(line_idx).unwrap_or_default();
                    let prev = prev_grapheme_byte(&line_str, byte_in_line);
                    (line_start + prev, pos)
                } else if line_idx > 0 {
                    // Join with previous line by deleting the full previous line ending (\n or \r\n).
                    let prev_line_start = self.rope.line_to_byte(line_idx - 1);
                    let prev_content = line_content_byte_len(self.rope.line(line_idx - 1));
                    (prev_line_start + prev_content, pos)
                } else {
                    continue;
                }
            };

            edits.push(TextEdit {
                start_byte: del_start,
                deleted: self.slice_bytes_to_string(del_start, del_end),
                inserted: String::new(),
            });
        }

        if !edits.is_empty() {
            self.apply_edits_as_transaction(edits, now_ms, true);
        }
    }

    /// Deletes one grapheme cluster (or line break) forward at each cursor, or deletes selections.
    pub fn delete_forward(&mut self, now_ms: u64) {
        self.finish_composing_text();
        let total_bytes = self.rope.len_bytes();
        let mut edits = Vec::with_capacity(self.selections.ranges.len());

        for sel in &self.selections.ranges {
            let (del_start, del_end) = if !sel.is_empty() {
                (sel.start(), sel.end())
            } else {
                let pos = sel.start().min(total_bytes);
                if pos >= total_bytes {
                    continue;
                }
                let (line_idx, byte_in_line) = self.byte_to_line_col(pos);
                let line = self.rope.line(line_idx);
                let content_bytes = line_content_byte_len(line);
                if byte_in_line < content_bytes {
                    let line_start = self.rope.line_to_byte(line_idx);
                    let line_str = self.line_text(line_idx).unwrap_or_default();
                    let next = next_grapheme_byte(&line_str, byte_in_line);
                    (pos, line_start + next)
                } else if line_idx + 1 < self.rope.len_lines() {
                    let next_line_start = self.rope.line_to_byte(line_idx + 1);
                    (pos, next_line_start)
                } else {
                    continue;
                }
            };

            edits.push(TextEdit {
                start_byte: del_start,
                deleted: self.slice_bytes_to_string(del_start, del_end),
                inserted: String::new(),
            });
        }

        if !edits.is_empty() {
            self.apply_edits_as_transaction(edits, now_ms, true);
        }
    }

    /// Moves all cursors in `dir`, optionally extending selections or jumping by words.
    pub fn move_cursors(&mut self, dir: MoveDirection, extend: bool, by_word: bool) {
        self.finish_composing_text();
        let total_lines = self.rope.len_lines();
        let mut new_ranges = Vec::with_capacity(self.selections.ranges.len());

        for sel in &self.selections.ranges {
            if !extend && !sel.is_empty() && matches!(dir, MoveDirection::Left | MoveDirection::Right)
            {
                let collapsed = if dir == MoveDirection::Left {
                    sel.start()
                } else {
                    sel.end()
                };
                new_ranges.push(Selection::caret(collapsed));
                continue;
            }

            let mut desired_col = sel.desired_visual_col;
            let new_head = match dir {
                MoveDirection::Left => {
                    desired_col = None;
                    let (line_idx, byte_in_line) = self.byte_to_line_col(sel.head.0);
                    if byte_in_line > 0 {
                        let line_start = self.rope.line_to_byte(line_idx);
                        let line_str = self.line_text(line_idx).unwrap_or_default();
                        let next_b = if by_word {
                            prev_word_boundary(&line_str, byte_in_line)
                        } else {
                            prev_grapheme_byte(&line_str, byte_in_line)
                        };
                        line_start + next_b
                    } else if line_idx > 0 {
                        let prev_start = self.rope.line_to_byte(line_idx - 1);
                        let prev_content = line_content_byte_len(self.rope.line(line_idx - 1));
                        prev_start + prev_content
                    } else {
                        0
                    }
                }
                MoveDirection::Right => {
                    desired_col = None;
                    let (line_idx, byte_in_line) = self.byte_to_line_col(sel.head.0);
                    let content_bytes = line_content_byte_len(self.rope.line(line_idx));
                    if byte_in_line < content_bytes {
                        let line_start = self.rope.line_to_byte(line_idx);
                        let line_str = self.line_text(line_idx).unwrap_or_default();
                        let next_b = if by_word {
                            next_word_boundary(&line_str, byte_in_line)
                        } else {
                            next_grapheme_byte(&line_str, byte_in_line)
                        };
                        line_start + next_b
                    } else if line_idx + 1 < total_lines {
                        self.rope.line_to_byte(line_idx + 1)
                    } else {
                        self.rope.line_to_byte(line_idx) + content_bytes
                    }
                }
                MoveDirection::Up | MoveDirection::PageUp(_) => {
                    let step = match dir {
                        MoveDirection::PageUp(n) => (n.max(1)) as usize,
                        _ => 1,
                    };
                    let (line_idx, byte_in_line) = self.byte_to_line_col(sel.head.0);
                    let vis = desired_col.unwrap_or_else(|| {
                        let l = self.rope.line(line_idx);
                        let utf16 = Utf16Col(l.char_to_utf16_cu(l.byte_to_char(byte_in_line)) as u32);
                        line_utf16_to_visual_col(l, utf16, 4).map(|v| v.0).unwrap_or(utf16.0)
                    });
                    desired_col = Some(vis);
                    if line_idx == 0 {
                        desired_col = None;
                        0
                    } else {
                        let target_line = line_idx.saturating_sub(step);
                        self.resolve_visual_col_byte(target_line, vis, 4)
                    }
                }
                MoveDirection::Down | MoveDirection::PageDown(_) => {
                    let step = match dir {
                        MoveDirection::PageDown(n) => (n.max(1)) as usize,
                        _ => 1,
                    };
                    let (line_idx, byte_in_line) = self.byte_to_line_col(sel.head.0);
                    let vis = desired_col.unwrap_or_else(|| {
                        let l = self.rope.line(line_idx);
                        let utf16 = Utf16Col(l.char_to_utf16_cu(l.byte_to_char(byte_in_line)) as u32);
                        line_utf16_to_visual_col(l, utf16, 4).map(|v| v.0).unwrap_or(utf16.0)
                    });
                    desired_col = Some(vis);
                    if line_idx + 1 >= total_lines {
                        desired_col = None;
                        self.rope.line_to_byte(line_idx)
                            + line_content_byte_len(self.rope.line(line_idx))
                    } else {
                        let target_line = (line_idx + step).min(total_lines - 1);
                        self.resolve_visual_col_byte(target_line, vis, 4)
                    }
                }
                MoveDirection::LineStart => {
                    desired_col = None;
                    let (line_idx, byte_in_line) = self.byte_to_line_col(sel.head.0);
                    let line_start = self.rope.line_to_byte(line_idx);
                    let line_str = self.line_text(line_idx).unwrap_or_default();
                    let first_non_ws = line_str
                        .char_indices()
                        .find(|(_, c)| !c.is_whitespace())
                        .map(|(i, _)| i)
                        .unwrap_or(0);
                    if byte_in_line == first_non_ws || first_non_ws == 0 {
                        line_start
                    } else {
                        line_start + first_non_ws
                    }
                }
                MoveDirection::LineEnd => {
                    desired_col = None;
                    let (line_idx, _) = self.byte_to_line_col(sel.head.0);
                    self.rope.line_to_byte(line_idx)
                        + line_content_byte_len(self.rope.line(line_idx))
                }
                MoveDirection::DocStart => {
                    desired_col = None;
                    0
                }
                MoveDirection::DocEnd => {
                    desired_col = None;
                    let last = total_lines.saturating_sub(1);
                    self.rope.line_to_byte(last) + line_content_byte_len(self.rope.line(last))
                }
            };

            let new_anchor = if extend { sel.anchor.0 } else { new_head };
            new_ranges.push(Selection {
                anchor: ByteOffset(new_anchor),
                head: ByteOffset(new_head),
                desired_visual_col: desired_col,
            });
        }

        self.selections.ranges = new_ranges;
        self.selections.normalize();
        self.version += 1;
    }

    /// Reverts the last transaction if available.
    pub fn undo(&mut self) -> bool {
        self.finish_composing_text();
        let Some(tx) = self.history.pop_undo() else {
            return false;
        };
        let mut post_edits = Vec::with_capacity(tx.edits.len());
        let mut running_delta: isize = 0;
        for e in &tx.edits {
            let post_start = (e.start_byte as isize + running_delta) as usize;
            post_edits.push((post_start, e.inserted.len(), e.deleted.clone()));
            running_delta += e.inserted.len() as isize - e.deleted.len() as isize;
        }
        for (post_start, ins_len, deleted) in post_edits.into_iter().rev() {
            let start_char = self.rope.byte_to_char(post_start);
            let end_char = self.rope.byte_to_char(post_start + ins_len);
            self.rope.remove(start_char..end_char);
            self.rope.insert(start_char, &deleted);
        }
        self.selections = tx.before;
        self.version += 1;
        true
    }

    /// Re-applies the last undone transaction if available.
    pub fn redo(&mut self) -> bool {
        self.finish_composing_text();
        let Some(tx) = self.history.pop_redo() else {
            return false;
        };
        for e in tx.edits.iter().rev() {
            let start_char = self.rope.byte_to_char(e.start_byte);
            let end_char = self.rope.byte_to_char(e.start_byte + e.deleted.len());
            self.rope.remove(start_char..end_char);
            self.rope.insert(start_char, &e.inserted);
        }
        self.selections = tx.after;
        self.version += 1;
        true
    }

    /// Returns selected text across cursors joined by the document's line ending.
    pub fn selected_text(&self) -> String {
        let mut parts = Vec::new();
        for sel in &self.selections.ranges {
            if !sel.is_empty() {
                parts.push(self.slice_bytes_to_string(sel.start(), sel.end()));
            }
        }
        if parts.is_empty() {
            let (line_idx, _) = self.byte_to_line_col(self.selections.primary().head.0);
            return self.line_text(line_idx).unwrap_or_default();
        }
        parts.join(self.line_ending.as_str())
    }

    pub fn select_all(&mut self) {
        self.finish_composing_text();
        let last = self.rope.len_lines().saturating_sub(1);
        let end = self.rope.line_to_byte(last) + line_content_byte_len(self.rope.line(last));
        self.selections = SelectionSet::single_range(0, end);
        self.version += 1;
    }

    /// VS Code `Ctrl+D`: selects the word under cursor, or adds the next matching occurrence.
    pub fn select_next_occurrence(&mut self) {
        self.finish_composing_text();
        let primary = self.selections.primary();
        if primary.is_empty() {
            let (line_idx, byte_in_line) = self.byte_to_line_col(primary.head.0);
            let line_start = self.rope.line_to_byte(line_idx);
            let line_str = self.line_text(line_idx).unwrap_or_default();
            let (ws, we) = word_bounds_at(&line_str, byte_in_line);
            if ws < we {
                self.selections.ranges[self.selections.primary_index] =
                    Selection::new(line_start + ws, line_start + we);
                self.selections.normalize();
                self.version += 1;
            }
            return;
        }

        let needle = self.slice_bytes_to_string(primary.start(), primary.end());
        if needle.is_empty() {
            return;
        }
        let haystack = self.rope.to_string();
        let search_from = self
            .selections
            .ranges
            .last()
            .map(|s| s.end())
            .unwrap_or(0)
            .min(haystack.len());

        let next_pos = haystack[search_from..]
            .find(&needle)
            .map(|rel| search_from + rel)
            .or_else(|| haystack[..search_from].find(&needle));

        if let Some(found) = next_pos {
            let new_sel = Selection::new(found, found + needle.len());
            if !self
                .selections
                .ranges
                .iter()
                .any(|s| s.start() == new_sel.start() && s.end() == new_sel.end())
            {
                self.selections.ranges.push(new_sel);
                self.selections.primary_index = self.selections.ranges.len() - 1;
                self.selections.normalize();
                self.version += 1;
            }
        }
    }

    /// VS Code `Ctrl+/`: toggles `comment_prefix` across all lines touched by selections.
    pub fn toggle_line_comment(&mut self, comment_prefix: &str, now_ms: u64) {
        if comment_prefix.is_empty() {
            return;
        }
        self.finish_composing_text();
        let target_lines = self.covered_line_indices();
        if target_lines.is_empty() {
            return;
        }

        let all_commented = target_lines.iter().all(|&l| {
            let txt = self.line_text(l).unwrap_or_default();
            let trimmed = txt.trim_start();
            trimmed.is_empty() || trimmed.starts_with(comment_prefix)
        });

        let mut edits = Vec::new();
        let prefix_with_space = format!("{} ", comment_prefix);
        for line_idx in target_lines {
            let line_start = self.rope.line_to_byte(line_idx);
            let txt = self.line_text(line_idx).unwrap_or_default();
            let indent_bytes = txt
                .char_indices()
                .find(|(_, c)| !c.is_whitespace())
                .map(|(i, _)| i)
                .unwrap_or(0);

            if all_commented {
                let after = &txt[indent_bytes..];
                if after.starts_with(&prefix_with_space) {
                    edits.push(TextEdit {
                        start_byte: line_start + indent_bytes,
                        deleted: prefix_with_space.clone(),
                        inserted: String::new(),
                    });
                } else if after.starts_with(comment_prefix) {
                    edits.push(TextEdit {
                        start_byte: line_start + indent_bytes,
                        deleted: comment_prefix.to_owned(),
                        inserted: String::new(),
                    });
                }
            } else {
                edits.push(TextEdit {
                    start_byte: line_start + indent_bytes,
                    deleted: String::new(),
                    inserted: prefix_with_space.clone(),
                });
            }
        }

        if !edits.is_empty() {
            self.apply_edits_as_transaction(edits, now_ms, false);
        }
    }

    /// VS Code `Alt+Up` / `Alt+Down`: moves the active block of lines up (`-1`) or down (`+1`).
    pub fn move_lines(&mut self, delta: i32, now_ms: u64) {
        if delta == 0 {
            return;
        }
        self.finish_composing_text();
        let lines = self.covered_line_indices();
        let Some(&first) = lines.first() else { return };
        let Some(&last) = lines.last() else { return };
        let total = self.rope.len_lines();

        if delta < 0 && first == 0 {
            return;
        }
        if delta > 0 && last + 1 >= total {
            return;
        }

        let swap_start = if delta < 0 { first - 1 } else { first };
        let swap_end = if delta < 0 { last } else { last + 1 };

        let mut extracted: Vec<String> = (swap_start..=swap_end)
            .map(|l| self.line_text(l).unwrap_or_default())
            .collect();

        if delta < 0 {
            let moved_above = extracted.remove(0);
            extracted.push(moved_above);
        } else {
            let moved_below = extracted.pop().unwrap_or_default();
            extracted.insert(0, moved_below);
        }

        let range_start = self.rope.line_to_byte(swap_start);
        let range_end =
            self.rope.line_to_byte(swap_end) + line_content_byte_len(self.rope.line(swap_end));
        let new_block = extracted.join(self.line_ending.as_str());
        let deleted = self.slice_bytes_to_string(range_start, range_end);

        let before = self.selections.clone();
        let start_char = self.rope.byte_to_char(range_start);
        let end_char = self.rope.byte_to_char(range_end);
        self.rope.remove(start_char..end_char);
        self.rope.insert(start_char, &new_block);

        let new_primary_line = if delta < 0 {
            first.saturating_sub(1)
        } else {
            first + 1
        };
        let new_caret = self.rope.line_to_byte(new_primary_line);
        let after = SelectionSet::single(new_caret);
        self.selections = after.clone();
        self.history.push(Transaction {
            edits: vec![TextEdit {
                start_byte: range_start,
                deleted,
                inserted: new_block,
            }],
            before,
            after,
            timestamp_ms: now_ms,
            coalescable: false,
        });
        self.version += 1;
    }

    /// Indents or outdents selected lines (or inserts spaces/tab when single empty selection).
    pub fn indent_lines(&mut self, indent: bool, tab_size: u8, insert_spaces: bool, now_ms: u64) {
        self.finish_composing_text();
        let indent_str = if insert_spaces {
            " ".repeat(tab_size.max(1) as usize)
        } else {
            "\t".to_owned()
        };

        if indent && self.selections.ranges.len() == 1 && self.selections.primary().is_empty() {
            self.insert_text(&indent_str, now_ms);
            return;
        }

        let target_lines = self.covered_line_indices();
        let mut edits = Vec::new();
        for line_idx in target_lines {
            let line_start = self.rope.line_to_byte(line_idx);
            if indent {
                edits.push(TextEdit {
                    start_byte: line_start,
                    deleted: String::new(),
                    inserted: indent_str.clone(),
                });
            } else {
                let txt = self.line_text(line_idx).unwrap_or_default();
                let remove_len = if txt.starts_with('\t') {
                    1
                } else {
                    txt.bytes()
                        .take(tab_size.max(1) as usize)
                        .take_while(|&b| b == b' ')
                        .count()
                };
                if remove_len > 0 {
                    edits.push(TextEdit {
                        start_byte: line_start,
                        deleted: txt[..remove_len].to_owned(),
                        inserted: String::new(),
                    });
                }
            }
        }
        if !edits.is_empty() {
            self.apply_edits_as_transaction(edits, now_ms, false);
        }
    }

    /// Handles mouse/pointer clicks (single, double=word, triple=line, Shift=extend, Alt=multi-cursor).
    pub fn click_at(
        &mut self,
        line: u32,
        visual_col: u32,
        tab_size: u32,
        extend: bool,
        add_cursor: bool,
        click_count: u8,
    ) {
        self.finish_composing_text();
        let total_lines = self.rope.len_lines();
        if total_lines == 0 {
            return;
        }
        let line_idx = (line as usize).min(total_lines - 1);
        let target_byte = self.resolve_visual_col_byte(line_idx, visual_col, tab_size);

        if click_count >= 3 {
            let start = self.rope.line_to_byte(line_idx);
            let end = if line_idx + 1 < total_lines {
                self.rope.line_to_byte(line_idx + 1)
            } else {
                start + line_content_byte_len(self.rope.line(line_idx))
            };
            self.selections = SelectionSet::single_range(start, end);
            self.version += 1;
            return;
        }

        if click_count == 2 {
            let line_start = self.rope.line_to_byte(line_idx);
            let line_str = self.line_text(line_idx).unwrap_or_default();
            let rel = target_byte.saturating_sub(line_start);
            let (ws, we) = word_bounds_at(&line_str, rel);
            let sel = Selection::new(line_start + ws, line_start + we);
            if add_cursor {
                self.selections.ranges.push(sel);
                self.selections.primary_index = self.selections.ranges.len() - 1;
                self.selections.normalize();
            } else {
                self.selections = SelectionSet::single_range(sel.anchor.0, sel.head.0);
            }
            self.version += 1;
            return;
        }

        if add_cursor {
            self.selections.ranges.push(Selection::caret(target_byte));
            self.selections.primary_index = self.selections.ranges.len() - 1;
            self.selections.normalize();
        } else if extend {
            let idx = self.selections.primary_index;
            let anchor = self.selections.ranges[idx].anchor.0;
            self.selections = SelectionSet::single_range(anchor, target_byte);
        } else {
            self.selections = SelectionSet::single(target_byte);
        }
        self.version += 1;
    }

    /// Sets primary selection anchor and active head from UTF-16 coordinates (touch handles).
    pub fn set_selection_utf16(
        &mut self,
        anchor_line: u32,
        anchor_col_utf16: u32,
        active_line: u32,
        active_col_utf16: u32,
    ) {
        self.finish_composing_text();
        let total = self.rope.len_lines().max(1);
        let al = (anchor_line as usize).min(total - 1);
        let hl = (active_line as usize).min(total - 1);

        let clamp_col_byte = |line_idx: usize, col_u16: u32| -> usize {
            let line = self.rope.line(line_idx);
            let content_chars = line_content_char_len(line);
            let max_u16 = line.char_to_utf16_cu(content_chars) as u32;
            let clamped = Utf16Col(col_u16.min(max_u16));
            let rel = utf16_to_line_byte(line, clamped)
                .unwrap_or_else(|_| line_content_byte_len(line));
            self.rope.line_to_byte(line_idx) + rel
        };

        let anchor_b = clamp_col_byte(al, anchor_col_utf16);
        let head_b = clamp_col_byte(hl, active_col_utf16);
        self.selections = SelectionSet::single_range(anchor_b, head_b);
        self.version += 1;
    }

    /// Finds all matches of `query` in the document, storing byte spans and returning match count.
    pub fn find_all(&mut self, query: &str, case_sensitive: bool) -> u32 {
        self.find_matches.clear();
        if query.is_empty() {
            self.version += 1;
            return 0;
        }
        let haystack = self.rope.to_string();
        if case_sensitive {
            let mut idx = 0usize;
            while let Some(rel) = haystack[idx..].find(query) {
                let start = idx + rel;
                let end = start + query.len();
                self.find_matches.push((start, end));
                idx = end.max(start + 1);
            }
        } else {
            let needle_lower = query.to_lowercase();
            let hay_lower = haystack.to_lowercase();
            if hay_lower.len() == haystack.len() {
                let mut idx = 0usize;
                while let Some(rel) = hay_lower[idx..].find(&needle_lower) {
                    let start = idx + rel;
                    let end = start + needle_lower.len();
                    if haystack.is_char_boundary(start) && haystack.is_char_boundary(end) {
                        self.find_matches.push((start, end));
                    }
                    idx = end.max(start + 1);
                }
            }
        }
        self.version += 1;
        self.find_matches.len() as u32
    }

    /// Replaces the next match after the primary cursor (or all matches when `replace_all` is true).
    pub fn replace_matches(
        &mut self,
        query: &str,
        replacement: &str,
        case_sensitive: bool,
        replace_all: bool,
        now_ms: u64,
    ) -> u32 {
        let count = self.find_all(query, case_sensitive);
        if count == 0 {
            return 0;
        }

        let edits: Vec<TextEdit> = if replace_all {
            self.find_matches
                .iter()
                .map(|&(s, e)| TextEdit {
                    start_byte: s,
                    deleted: self.slice_bytes_to_string(s, e),
                    inserted: replacement.to_owned(),
                })
                .collect()
        } else {
            let cur = self.selections.primary().start();
            let &(s, e) = self
                .find_matches
                .iter()
                .find(|&&(s, _)| s >= cur)
                .unwrap_or(&self.find_matches[0]);
            vec![TextEdit {
                start_byte: s,
                deleted: self.slice_bytes_to_string(s, e),
                inserted: replacement.to_owned(),
            }]
        };

        let replaced = edits.len() as u32;
        self.apply_edits_as_transaction(edits, now_ms, false);
        self.find_all(query, case_sensitive);
        replaced
    }

    /// Returns up to `max_utf16` UTF-16 code units before and after the primary cursor for IME.
    pub fn text_around_primary_cursor(&self, max_utf16: usize) -> (String, String) {
        let cap = max_utf16.min(256);
        let head_byte = self.selections.primary().head.0.min(self.rope.len_bytes());
        let head_char = self.rope.byte_to_char(head_byte);
        let head_utf16 = self.rope.char_to_utf16_cu(head_char);

        let before_start_utf16 = head_utf16.saturating_sub(cap);
        let before_start_char = self.rope.utf16_cu_to_char(before_start_utf16);
        let before = self.rope.slice(before_start_char..head_char).to_string();

        let total_utf16 = self.rope.len_utf16_cu();
        let after_end_utf16 = (head_utf16 + cap).min(total_utf16);
        let after_end_char = self.rope.utf16_cu_to_char(after_end_utf16);
        let after = self.rope.slice(head_char..after_end_char).to_string();

        (before, after)
    }

    /// Computes `(visual_cols, grapheme_count)` for line 0 without exposing `ropey` externally.
    pub fn first_line_metrics(&self, tab_size: u32) -> Result<(u32, u32), BufferError> {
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
        let utf16_end = encoding::line_byte_to_utf16(content_slice, content_bytes)?;
        let visual = line_utf16_to_visual_col(content_slice, utf16_end, tab_size)?;
        Ok((visual.0, grapheme_count))
    }

    fn resolve_visual_col_byte(&self, line_idx: usize, visual_col: u32, tab_size: u32) -> usize {
        let line = self.rope.line(line_idx);
        let utf16_col = line_visual_col_to_utf16(line, visual_col, tab_size);
        let byte_in_line = utf16_to_line_byte(line, utf16_col)
            .unwrap_or_else(|_| line_content_byte_len(line));
        self.rope.line_to_byte(line_idx) + byte_in_line
    }

    fn covered_line_indices(&self) -> Vec<usize> {
        let mut lines = BTreeSet::new();
        for sel in &self.selections.ranges {
            let (start_l, _) = self.byte_to_line_col(sel.start());
            let end_byte = if !sel.is_empty() && sel.end() > sel.start() {
                // Exclude trailing empty line if selection ends right at line start.
                let (end_l, col_b) = self.byte_to_line_col(sel.end());
                if col_b == 0 && end_l > start_l {
                    end_l - 1
                } else {
                    end_l
                }
            } else {
                start_l
            };
            for l in start_l..=end_byte {
                lines.insert(l);
            }
        }
        lines.into_iter().collect()
    }

    fn slice_bytes_to_string(&self, start_byte: usize, end_byte: usize) -> String {
        let s = start_byte.min(self.rope.len_bytes());
        let e = end_byte.min(self.rope.len_bytes()).max(s);
        let sc = self.rope.byte_to_char(s);
        let ec = self.rope.byte_to_char(e);
        self.rope.slice(sc..ec).to_string()
    }

    fn apply_edits_as_transaction(
        &mut self,
        mut edits: Vec<TextEdit>,
        timestamp_ms: u64,
        coalescable: bool,
    ) {
        if edits.is_empty() {
            return;
        }
        edits.sort_by_key(|e| e.start_byte);
        let before = self.selections.clone();

        for e in edits.iter().rev() {
            let start_char = self.rope.byte_to_char(e.start_byte);
            let end_char = self.rope.byte_to_char(e.start_byte + e.deleted.len());
            self.rope.remove(start_char..end_char);
            self.rope.insert(start_char, &e.inserted);
        }

        let mut running_delta: isize = 0;
        let mut new_ranges = Vec::with_capacity(edits.len());
        for e in &edits {
            let caret = (e.start_byte as isize + running_delta + e.inserted.len() as isize) as usize;
            new_ranges.push(Selection::caret(caret));
            running_delta += e.inserted.len() as isize - e.deleted.len() as isize;
        }
        let mut after = SelectionSet {
            ranges: new_ranges,
            primary_index: before.primary_index.min(edits.len() - 1),
        };
        after.normalize();

        self.selections = after.clone();
        self.history.push(Transaction {
            edits,
            before,
            after,
            timestamp_ms,
            coalescable,
        });
        self.version += 1;
    }
}

fn line_content_byte_len(line: RopeSlice<'_>) -> usize {
    let chars = line_content_char_len(line);
    line.char_to_byte(chars)
}

fn normalize_newlines(text: &str, line_ending: LineEnding) -> String {
    let lf = text.replace("\r\n", "\n");
    match line_ending {
        LineEnding::Lf => lf,
        LineEnding::Crlf => lf.replace('\n', "\r\n"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use encoding::{line_byte_to_utf16, line_has_complex_scripts};
    use std::time::Instant;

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

    #[test]
    fn multicursor_ctrl_d_editing_and_undo_redo_are_exact() {
        let mut doc = Document::from_str(1, "let foo = 1;\nlet foo = 2;\n");
        doc.click_at(0, 5, 4, false, false, 1);
        doc.select_next_occurrence(); // selects first "foo"
        doc.select_next_occurrence(); // adds second "foo"
        assert_eq!(doc.selections().ranges.len(), 2);

        doc.insert_text("bar", 100);
        doc.insert_text("_v2", 150);
        assert_eq!(doc.full_text(), "let bar_v2 = 1;\nlet bar_v2 = 2;\n");

        // Multi-cursor has 2 edits so undo reverses the latest edit cleanly
        assert!(doc.undo());
        assert_eq!(doc.full_text(), "let bar = 1;\nlet bar = 2;\n");
        assert!(doc.undo());
        assert_eq!(doc.full_text(), "let foo = 1;\nlet foo = 2;\n");
        assert!(doc.redo());
        assert_eq!(doc.full_text(), "let bar = 1;\nlet bar = 2;\n");
    }

    #[test]
    fn sequential_typing_coalesces_within_400ms() {
        let mut doc = Document::from_str(1, "");
        doc.insert_text("a", 100);
        doc.insert_text("b", 200);
        doc.insert_text("c", 300);
        assert_eq!(doc.full_text(), "abc");
        assert!(doc.undo());
        assert_eq!(doc.full_text(), "");
        assert!(!doc.undo());
    }

    #[test]
    fn toggle_comment_and_move_lines_work() {
        let mut doc = Document::from_str(1, "  alpha\n  beta\ngamma\n");
        doc.click_at(0, 2, 4, false, false, 1);
        doc.move_cursors(MoveDirection::Down, true, false);
        doc.toggle_line_comment("//", 100);
        assert_eq!(doc.full_text(), "  // alpha\n  // beta\ngamma\n");

        doc.toggle_line_comment("//", 200);
        assert_eq!(doc.full_text(), "  alpha\n  beta\ngamma\n");

        doc.click_at(2, 0, 4, false, false, 1);
        doc.move_lines(-1, 300);
        assert_eq!(doc.full_text(), "  alpha\ngamma\n  beta\n");
    }

    #[test]
    fn find_replace_and_ime_window_work() {
        let mut doc = Document::from_str(1, "Foo bar foo baz FOO");
        assert_eq!(doc.find_all("foo", false), 3);
        assert_eq!(doc.replace_matches("foo", "qux", false, true, 100), 3);
        assert_eq!(doc.full_text(), "qux bar qux baz qux");

        let (before, after) = doc.text_around_primary_cursor(256);
        assert!(before.len() <= 256 && after.len() <= 256);

        doc.set_selection_utf16(0, 4, 0, 7);
        assert_eq!(doc.selected_text(), "bar");
    }

    #[test]
    fn bench_viewport_100k() {
        let mut content = String::with_capacity(100_000 * 44);
        for i in 0..100_000 {
            content.push_str(&format!("pub fn item_{i:06}(val: usize) -> usize {{ val + 1 }}\n"));
        }
        let mut doc = Document::from_str(99, &content);
        doc.click_at(50_000, 10, 4, false, false, 1);
        doc.insert_text("edited_", 100);

        let start = Instant::now();
        let mut total_chars = 0usize;
        for line_idx in 50_000..50_060 {
            let line = doc.rope().line(line_idx);
            let len_chars = line_content_char_len(line);
            let text = line.slice(..len_chars).to_string();
            let _complex = line_has_complex_scripts(&text);
            let _u16 = line_byte_to_utf16(line, text.len()).unwrap();
            total_chars += text.len();
        }
        let elapsed = start.elapsed();
        println!(
            "bench_viewport_100k: 60 visible lines ({total_chars} bytes) sliced in {:.3} ms",
            elapsed.as_secs_f64() * 1000.0
        );
        assert!(
            elapsed.as_secs_f64() * 1000.0 < 2.0,
            "viewport slice exceeded 2.0 ms budget: {:?}",
            elapsed
        );
    }
}
