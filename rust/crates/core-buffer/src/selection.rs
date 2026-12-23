//! Multi-cursor selection management and VS Code-compatible word boundary helpers.

use crate::encoding::ByteOffset;

/// Default VS Code `editor.wordSeparators` characters.
const VSCODE_WORD_SEPARATORS: &str = "`~!@#$%^&*()-=+[{]}\\|;:'\",.<>/?";

/// Single cursor or selection range in UTF-8 byte offsets.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub struct Selection {
    pub anchor: ByteOffset,
    pub head: ByteOffset,
    pub desired_visual_col: Option<u32>,
}

impl Selection {
    pub fn caret(offset: usize) -> Self {
        let b = ByteOffset(offset);
        Self {
            anchor: b,
            head: b,
            desired_visual_col: None,
        }
    }

    pub fn new(anchor: usize, head: usize) -> Self {
        Self {
            anchor: ByteOffset(anchor),
            head: ByteOffset(head),
            desired_visual_col: None,
        }
    }

    pub fn start(self) -> usize {
        self.anchor.0.min(self.head.0)
    }

    pub fn end(self) -> usize {
        self.anchor.0.max(self.head.0)
    }

    pub fn is_empty(self) -> bool {
        self.anchor == self.head
    }
}

/// Ordered, non-overlapping set of selections with a tracked primary cursor.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SelectionSet {
    pub ranges: Vec<Selection>,
    pub primary_index: usize,
}

impl Default for SelectionSet {
    fn default() -> Self {
        Self::single(0)
    }
}

impl SelectionSet {
    pub fn single(offset: usize) -> Self {
        Self {
            ranges: vec![Selection::caret(offset)],
            primary_index: 0,
        }
    }

    pub fn single_range(anchor: usize, head: usize) -> Self {
        Self {
            ranges: vec![Selection::new(anchor, head)],
            primary_index: 0,
        }
    }

    pub fn primary(&self) -> Selection {
        self.ranges[self.primary_index.min(self.ranges.len().saturating_sub(1))]
    }

    /// Sorts selections ascending and coalesces overlapping or touching selections,
    /// keeping `primary_index` aligned with the primary range.
    pub fn normalize(&mut self) {
        if self.ranges.is_empty() {
            self.ranges.push(Selection::caret(0));
            self.primary_index = 0;
            return;
        }

        let primary_marker = self.primary();
        let mut tagged: Vec<(Selection, bool)> = self
            .ranges
            .drain(..)
            .enumerate()
            .map(|(idx, sel)| (sel, idx == self.primary_index))
            .collect();

        tagged.sort_by_key(|(s, _)| (s.start(), s.end()));

        let mut merged: Vec<(Selection, bool)> = Vec::with_capacity(tagged.len());
        for (sel, is_prim) in tagged {
            if let Some((last, last_prim)) = merged.last_mut() {
                let overlaps = if last.is_empty() && sel.is_empty() {
                    last.start() == sel.start()
                } else {
                    sel.start() <= last.end()
                };
                if overlaps {
                    let new_start = last.start().min(sel.start());
                    let new_end = last.end().max(sel.end());
                    let reversed = sel.head < sel.anchor || last.head < last.anchor;
                    *last = if reversed && sel.head.0 == new_start {
                        Selection::new(new_end, new_start)
                    } else {
                        Selection::new(new_start, new_end)
                    };
                    *last_prim = *last_prim || is_prim;
                    continue;
                }
            }
            merged.push((sel, is_prim));
        }

        let mut new_primary = 0usize;
        self.ranges = merged
            .into_iter()
            .enumerate()
            .map(|(i, (s, p))| {
                if p || s == primary_marker {
                    new_primary = i;
                }
                s
            })
            .collect();
        self.primary_index = new_primary.min(self.ranges.len().saturating_sub(1));
    }
}

/// Returns `true` if `ch` belongs to an identifier/word run under VS Code rules.
pub fn is_word_char(ch: char) -> bool {
    !ch.is_whitespace() && !VSCODE_WORD_SEPARATORS.contains(ch)
}

#[derive(Copy, Clone, Eq, PartialEq)]
enum CharClass {
    Whitespace,
    Word,
    Separator,
}

fn classify_char(ch: char) -> CharClass {
    if ch.is_whitespace() {
        CharClass::Whitespace
    } else if is_word_char(ch) {
        CharClass::Word
    } else {
        CharClass::Separator
    }
}

/// Returns `(start_byte, end_byte)` within `line_str` for the word/token around `byte_in_line`.
pub fn word_bounds_at(line_str: &str, byte_in_line: usize) -> (usize, usize) {
    if line_str.is_empty() {
        return (0, 0);
    }
    let idx = byte_in_line.min(line_str.len());
    // Find character at idx, or step back one char if at end of line.
    let (pivot_start, pivot_char) = if idx < line_str.len() {
        match line_str[idx..].chars().next() {
            Some(c) => (idx, c),
            None => return (0, 0),
        }
    } else {
        match line_str.char_indices().next_back() {
            Some((s, c)) => (s, c),
            None => return (0, 0),
        }
    };

    let target_class = classify_char(pivot_char);
    let mut start = pivot_start;
    for (s, c) in line_str[..pivot_start].char_indices().rev() {
        if classify_char(c) == target_class {
            start = s;
        } else {
            break;
        }
    }

    let mut end = pivot_start + pivot_char.len_utf8();
    for (rel_s, c) in line_str[end..].char_indices() {
        if classify_char(c) == target_class {
            end = pivot_start + pivot_char.len_utf8() + rel_s + c.len_utf8();
        } else {
            break;
        }
    }

    (start, end)
}

/// Moves one word left from `byte_in_line` inside `line_str`.
pub fn prev_word_boundary(line_str: &str, byte_in_line: usize) -> usize {
    let mut pos = byte_in_line.min(line_str.len());
    if pos == 0 {
        return 0;
    }
    // Skip trailing whitespace first.
    while let Some((s, c)) = line_str[..pos].char_indices().next_back() {
        if c.is_whitespace() {
            pos = s;
        } else {
            break;
        }
    }
    if pos == 0 {
        return 0;
    }
    let first_class = match line_str[..pos].chars().next_back() {
        Some(c) => classify_char(c),
        None => return 0,
    };
    while let Some((s, c)) = line_str[..pos].char_indices().next_back() {
        if classify_char(c) == first_class {
            pos = s;
        } else {
            break;
        }
    }
    pos
}

/// Where the word that follows `at` ends, skipping the blanks before it.
pub fn next_word_end(line: &str, at: usize) -> usize {
    let at = at.min(line.len());
    let word = line.len() - line[at..].trim_start().len();
    let Some(class) = line[word..].chars().next().map(classify_char) else { return line.len() };
    line[word..].find(|c| classify_char(c) != class).map_or(line.len(), |length| word + length)
}

/// Whether `line[start..end]` is a lone separator glued to the word after it, like the dot of `a.b`.
fn is_lone_separator(line: &str, start: usize, end: usize) -> bool {
    let mut chars = line[start..end].chars();
    let is_one = chars.next().is_some_and(|c| classify_char(c) == CharClass::Separator) && chars.next().is_none();
    is_one && line[end..].starts_with(is_word_char)
}

/// `Ctrl+Left` within a line.
pub fn word_left(line: &str, at: usize) -> usize {
    let start = prev_word_boundary(line, at);
    let end = start + line[start..at].trim_end().len();
    if start < end && is_lone_separator(line, start, end) { prev_word_boundary(line, start) } else { start }
}

/// `Ctrl+Right` within a line.
pub fn word_right(line: &str, at: usize) -> usize {
    let end = next_word_end(line, at);
    let start = at + (line[at..end].len() - line[at..end].trim_start().len());
    if start < end && is_lone_separator(line, start, end) { next_word_end(line, end) } else { end }
}
