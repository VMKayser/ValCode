//! Tier 2 pure-Rust TextMate highlighting engine (`syntect` + `regex-fancy`)
//! with 128-line ParseState checkpoint caching for zero-lag scrolling.

use crate::theme::WorkbenchThemeColors;
use crate::{flatten_byte_spans, ByteStyleSpan};
use std::fmt::Write as _;
use std::path::Path;
use syntect::parsing::{ParseState, ScopeStack, SyntaxReference, SyntaxSet, SyntaxSetBuilder};

const CHECKPOINT_INTERVAL: usize = 128;

/// Pure-Rust TextMate syntax registry covering 100+ built-in + imported grammars.
pub struct TextMateEngine {
    syntax_set: SyntaxSet,
}

impl Default for TextMateEngine {
    fn default() -> Self {
        Self::new()
    }
}

impl TextMateEngine {
    pub fn new() -> Self {
        Self {
            syntax_set: SyntaxSet::load_defaults_newlines(),
        }
    }

    /// Loads additional `.sublime-syntax` or `.tmLanguage` grammars from `dir`.
    pub fn load_extra_grammars_from_dir(&mut self, dir: &Path) {
        if !dir.is_dir() {
            return;
        }
        let mut builder = self.syntax_set.clone().into_builder();
        if builder.add_from_folder(dir, true).is_ok() {
            self.syntax_set = builder.build();
        }
    }

    pub fn find_syntax<'a>(&'a self, language_id: &str, filename: Option<&str>) -> &'a SyntaxReference {
        if let Some(fname) = filename {
            if let Some(ext) = Path::new(fname).extension().and_then(|e| e.to_str()) {
                if let Some(syn) = self.syntax_set.find_syntax_by_extension(ext) {
                    return syn;
                }
            }
            if let Some(base) = Path::new(fname).file_name().and_then(|s| s.to_str()) {
                if let Some(syn) = self.syntax_set.find_syntax_by_extension(base) {
                    return syn;
                }
            }
        }
        self.syntax_set
            .find_syntax_by_token(language_id)
            .unwrap_or_else(|| self.syntax_set.find_syntax_plain_text())
    }

    /// Highlights `[first_line..end_line_exclusive)` fetching ONLY lines from the nearest checkpoint.
    pub fn highlight_lines_with<F>(
        &self,
        syntax: &SyntaxReference,
        cache: &mut TextMateDocCache,
        total_lines: usize,
        first_line: usize,
        end_line_exclusive: usize,
        theme: &WorkbenchThemeColors,
        mut get_line_with_newline: F,
    ) -> Vec<Vec<ByteStyleSpan>>
    where
        F: FnMut(usize) -> String,
    {
        if total_lines == 0 || first_line >= total_lines {
            return Vec::new();
        }
        let end_line = end_line_exclusive.min(total_lines);
        let (start_line, mut parse_state, mut scope_stack) = cache.checkpoint_for(first_line, syntax);

        for idx in start_line..first_line {
            let line = get_line_with_newline(idx);
            if let Ok(ops) = parse_state.parse_line(&line, &self.syntax_set) {
                for (_, op) in ops {
                    let _ = scope_stack.apply(&op);
                }
            }
            if (idx + 1) % CHECKPOINT_INTERVAL == 0 {
                cache.store_checkpoint(idx + 1, parse_state.clone(), scope_stack.clone());
            }
        }

        let mut scope_buf = String::with_capacity(128);
        let mut out = Vec::with_capacity(end_line.saturating_sub(first_line));
        for idx in first_line..end_line {
            let line = get_line_with_newline(idx);
            let mut line_spans = Vec::new();
            let mut pos = 0usize;

            if let Ok(ops) = parse_state.parse_line(&line, &self.syntax_set) {
                for (op_pos, op) in ops {
                    let clamped = op_pos.min(line.len());
                    if clamped > pos {
                        fill_scope_buf(&scope_stack, &mut scope_buf);
                        let (fg_argb, style_flags) = theme.resolve_scope_style(&scope_buf);
                        line_spans.push(ByteStyleSpan {
                            start_byte: pos,
                            end_byte: clamped,
                            fg_argb,
                            style_flags,
                        });
                        pos = clamped;
                    }
                    let _ = scope_stack.apply(&op);
                }
            }

            if pos < line.len() {
                fill_scope_buf(&scope_stack, &mut scope_buf);
                let (fg_argb, style_flags) = theme.resolve_scope_style(&scope_buf);
                line_spans.push(ByteStyleSpan {
                    start_byte: pos,
                    end_byte: line.len(),
                    fg_argb,
                    style_flags,
                });
            }

            if (idx + 1) % CHECKPOINT_INTERVAL == 0 {
                cache.store_checkpoint(idx + 1, parse_state.clone(), scope_stack.clone());
            }

            out.push(flatten_byte_spans(line_spans));
        }

        out
    }

    /// Highlights `[first_line..end_line_exclusive)` using cached checkpoints.
    pub fn highlight_lines(
        &self,
        syntax: &SyntaxReference,
        cache: &mut TextMateDocCache,
        lines_with_newlines: &[String],
        first_line: usize,
        end_line_exclusive: usize,
        theme: &WorkbenchThemeColors,
    ) -> Vec<Vec<ByteStyleSpan>> {
        self.highlight_lines_with(
            syntax,
            cache,
            lines_with_newlines.len(),
            first_line,
            end_line_exclusive,
            theme,
            |idx| lines_with_newlines[idx].clone(),
        )
    }

    pub fn build_empty_builder() -> SyntaxSetBuilder {
        SyntaxSetBuilder::new()
    }
}

fn fill_scope_buf(scope_stack: &ScopeStack, out: &mut String) {
    out.clear();
    for (i, scope) in scope_stack.as_slice().iter().enumerate() {
        if i > 0 {
            out.push(' ');
        }
        let _ = write!(out, "{scope}");
    }
}

/// Per-document checkpoint cache storing `ParseState` snapshots every 128 lines.
#[derive(Clone, Default)]
pub struct TextMateDocCache {
    checkpoints: Vec<(usize, ParseState, ScopeStack)>,
}

impl TextMateDocCache {
    pub fn invalidate_from_line(&mut self, line: usize) {
        self.checkpoints.retain(|(cp_line, _, _)| *cp_line <= line);
    }

    fn checkpoint_for(
        &self,
        target_line: usize,
        syntax: &SyntaxReference,
    ) -> (usize, ParseState, ScopeStack) {
        if let Some((line, ps, ss)) = self
            .checkpoints
            .iter()
            .rev()
            .find(|(l, _, _)| *l <= target_line)
        {
            return (*line, ps.clone(), ss.clone());
        }
        (0, ParseState::new(syntax), ScopeStack::new())
    }

    fn store_checkpoint(&mut self, line: usize, ps: ParseState, ss: ScopeStack) {
        if let Some(existing) = self.checkpoints.iter_mut().find(|(l, _, _)| *l == line) {
            *existing = (line, ps, ss);
        } else {
            self.checkpoints.push((line, ps, ss));
            self.checkpoints.sort_by_key(|(l, _, _)| *l);
        }
    }
}
