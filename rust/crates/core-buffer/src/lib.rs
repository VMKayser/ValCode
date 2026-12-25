//! Core text buffer backed by `ropey::Rope`.
//!
//! Documents live exclusively in Rust memory (Rule R-01), exposing multi-cursor
//! editing, transactional Undo/Redo, UTF-8/UTF-16/grapheme coordinate conversions,
//! find/replace, and fast viewport line extraction.

pub mod encoding;
pub mod find;
pub mod indentation;
pub mod selection;
pub mod snippet;
pub mod typing;
pub mod undo;
mod conflict;
mod fold;
mod injected;
mod marks;
pub mod wrap;

use encoding::{
    line_content_char_len, line_utf16_to_visual_col, line_visual_col_to_utf16,
    next_grapheme_byte, prev_grapheme_byte, utf16_to_line_byte, BufferError, ByteOffset, Utf16Col,
};
use find::{FindQuery, FindState, FindStatus, FindStep};
use ropey::{Rope, RopeSlice};
use selection::{word_bounds_at, word_left, word_right, Selection, SelectionSet};
use std::collections::BTreeSet;
use undo::{TextEdit, Transaction, UndoHistory};
use typing::AutoClosed;
use conflict::ConflictMarkers;
pub use conflict::{Conflict, ConflictSide};
pub use injected::{Injected, InjectedBy};
use injected::InjectedTexts;
use marks::LineMarks;
use fold::{all_blocks, block_at, innermost_open_block, is_foldable, FoldSet};
use wrap::{RowLayout, RowMetrics, WrapMap};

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

/// 0-based `(row, byte_col)` position matching Tree-sitter `Point` semantics.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub struct BufferPoint {
    pub row: usize,
    pub col_byte: usize,
}

/// Byte/point edit delta emitted on every rope mutation for incremental AST reparsing.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub struct BufferEdit {
    pub start_byte: usize,
    pub old_end_byte: usize,
    pub new_end_byte: usize,
    pub start_point: BufferPoint,
    pub old_end_point: BufferPoint,
    pub new_end_point: BufferPoint,
}

/// Detects the dominant line-ending style of `text`, defaulting to `Lf`.
pub fn detect_line_ending(text: &str) -> LineEnding {
    if text.contains("\r\n") {
        LineEnding::Crlf
    } else {
        LineEnding::Lf
    }
}

/// Revisión que ningún documento alcanza (empiezan en 1).
const NEVER_SAVED: u64 = 0;

/// Hasta dónde se busca la pareja de un paréntesis.
const MAX_SCAN_BYTES: usize = 32 * 1024;

/// Anchos distintos que se mantienen al día a la vez: el mismo archivo en varios paneles.
const MAX_WRAP_MAPS: usize = 3;

/// Una selección más larga no se le pasa al teclado: no le sirve y copiarla cuesta.
const MAX_SELECTED_UTF16: usize = 4096;

/// El texto a cada lado de la selección principal. `selected` va vacío si es demasiado largo.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct TextAroundCursor {
    pub before: String,
    pub selected: String,
    pub after: String,
}

/// La palabra que el teclado en pantalla aún puede cambiar. No está en el historial hasta que termina.
#[derive(Clone, Debug)]
struct Composing {
    start: usize,
    end: usize,
    /// Lo que había seleccionado donde se empezó a escribir, y los cursores de entonces.
    replaced: String,
    before: SelectionSet,
}

/// De un texto elegido más largo que esto no se busca dónde más está.
const MAX_TWIN_BYTES: usize = 200;
/// En un archivo mayor, buscar mientras se arrastra la selección se notaría.
const MAX_TWINS_TEXT: usize = 8 << 20;

/// An in-memory text document with multi-cursor selections, composing state, and undo history.
#[derive(Debug, Clone)]
pub struct Document {
    id: u64,
    rope: Rope,
    /// Cambia con cualquier cosa visible (texto, cursores, plegado, búsqueda): invalida el dibujo.
    version: u64,
    /// Cambia solo con el texto: decide si hay algo sin guardar.
    text_revision: u64,
    saved_revision: u64,
    line_ending: LineEnding,
    selections: SelectionSet,
    composing: Option<Composing>,
    /// Paréntesis y comillas que se cerraron solos, mientras el cursor siga dentro.
    auto_closed: Vec<AutoClosed>,
    /// Las plantillas que se están rellenando, cada una dentro de la anterior.
    snippets: Vec<snippet::SnippetSession>,
    /// La revisión en que un Intro dejó puesto el sangrado, si no se ha escrito nada más.
    auto_indented: Option<u64>,
    history: UndoHistory,
    find: FindState,
    /// Dónde más está el texto elegido.
    twins: FindState,
    folds: FoldSet,
    conflicts: ConflictMarkers,
    marks: LineMarks,
    injected: InjectedTexts,
    /// Es una de las versiones de una comparación: ahí cada fila es una línea.
    has_only_text_rows: bool,
    file_path: Option<String>,
    pending_edits: Vec<BufferEdit>,
    /// Del que se usó hace más tiempo al más reciente.
    wrap_maps: Vec<WrapMap>,
}

impl Document {
    /// Creates a new document from initial UTF-8 text.
    pub fn from_str(id: u64, text: &str) -> Self {
        let rope = Rope::from_str(text);
        Self {
            id,
            conflicts: ConflictMarkers::find(&rope),
            marks: LineMarks::default(),
            injected: InjectedTexts::default(),
            rope,
            version: 1,
            text_revision: 1,
            saved_revision: 1,
            line_ending: detect_line_ending(text),
            selections: SelectionSet::single(0),
            composing: None,
            auto_closed: Vec::new(),
            snippets: Vec::new(),
            auto_indented: None,
            history: UndoHistory::default(),
            find: FindState::default(),
            twins: FindState::default(),
            folds: FoldSet::default(),
            has_only_text_rows: false,
            file_path: None,
            pending_edits: Vec::new(),
            wrap_maps: Vec::new(),
        }
    }

    pub fn id(&self) -> u64 {
        self.id
    }

    pub fn version(&self) -> u64 {
        self.version
    }

    /// Hay texto sin guardar. Mover el cursor o seleccionar no cuenta como cambio.
    pub fn is_dirty(&self) -> bool {
        self.text_revision != self.saved_revision
    }

    pub fn text_revision(&self) -> u64 {
        self.text_revision
    }

    pub fn mark_saved(&mut self) {
        self.saved_revision = self.text_revision;
    }

    /// Marca como guardada una revisión concreta: si el texto cambió después, sigue modificado.
    pub fn mark_saved_at(&mut self, text_revision: u64) {
        self.saved_revision = text_revision;
    }

    /// El contenido no coincide con ningún archivo (p. ej. recuperado de una copia de seguridad).
    pub fn mark_unsaved(&mut self) {
        self.saved_revision = NEVER_SAVED;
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
        self.composing.as_ref().map(|composing| (composing.start, composing.end))
    }

    pub fn find_matches(&self) -> &[(usize, usize)] {
        self.find.matches()
    }

    pub fn is_folded(&self, line: u32) -> bool {
        self.folds.is_folded(line as usize)
    }

    /// En `line` empieza un bloque que se puede plegar.
    pub fn is_foldable(&self, line: u32, tab_size: u32) -> bool {
        is_foldable(&self.rope, line as usize, tab_size)
    }

    /// Pliega o despliega el bloque que empieza en `line`.
    pub fn toggle_fold(&mut self, line: u32, tab_size: u32) {
        let line = line as usize;
        if line >= self.rope.len_lines() {
            return;
        }
        if !self.folds.remove(|f| f.header == line) {
            let Some(block) = block_at(&self.rope, line, tab_size) else { return };
            self.folds.add(block);
        }
        self.after_folding();
    }

    /// VS Code `Ctrl+Shift+[`: pliega el bloque abierto más cercano a cada cursor.
    pub fn fold_at_cursors(&mut self, tab_size: u32) {
        for line in self.cursor_lines() {
            if let Some(block) = innermost_open_block(&self.rope, line, tab_size, &self.folds) {
                self.folds.add(block);
            }
        }
        self.after_folding();
    }

    /// VS Code `Ctrl+Shift+]`.
    pub fn unfold_at_cursors(&mut self) {
        let lines = self.cursor_lines();
        self.folds.remove(|f| lines.contains(&f.header));
        self.after_folding();
    }

    pub fn fold_all(&mut self, tab_size: u32) {
        self.folds.set(all_blocks(&self.rope, tab_size));
        self.after_folding();
    }

    pub fn unfold_all(&mut self) {
        self.folds.set(Vec::new());
        self.after_folding();
    }

    fn cursor_lines(&self) -> Vec<usize> {
        self.selections.ranges.iter().map(|s| self.byte_to_line_col(s.head.0).0).collect()
    }

    /// Un cursor dentro de lo que se acaba de plegar pasa al final de la línea que queda a la vista.
    fn after_folding(&mut self) {
        let mut ranges = std::mem::take(&mut self.selections.ranges);
        for sel in &mut ranges {
            let hidden = [sel.head.0, sel.anchor.0]
                .into_iter()
                .find_map(|byte| self.folds.hidden_around(self.byte_to_line_col(byte).0));
            if let Some(hidden) = hidden {
                *sel = Selection::caret(self.line_end_byte(hidden.start - 1));
            }
        }
        self.selections.ranges = ranges;
        self.selections.normalize();
        self.sync_hidden_rows();
        self.version += 1;
    }

    fn sync_hidden_rows(&mut self) {
        for map in &mut self.wrap_maps {
            map.set_hidden(self.folds.hidden());
        }
    }

    /// Las líneas que llevan encima una fila que no es texto, por orden.
    fn headed_lines(&self) -> Vec<usize> {
        if self.has_only_text_rows {
            return Vec::new();
        }
        let marked = self.marks.lines().iter().copied().filter(|line| *line < self.rope.len_lines());
        let mut lines: Vec<usize> = self.conflicts().iter().map(|conflict| conflict.start).chain(marked).collect();
        lines.sort_unstable();
        lines.dedup();
        lines
    }

    /// Pone una fila encima de cada una de `lines`, que van por orden y siguen a su texto.
    pub fn set_line_marks(&mut self, lines: Vec<usize>) {
        self.marks.set(lines);
    }

    /// Dónde está ahora cada una de las líneas señaladas, en el mismo orden.
    pub fn line_marks(&self) -> &[usize] {
        self.marks.lines()
    }

    /// Lo que pone `by` dentro de las líneas, en lugar de lo que tuviera puesto. Sigue a su texto.
    pub fn set_injected(&mut self, by: InjectedBy, items: Vec<Injected>) {
        let changed = self.injected.set(by, items);
        if self.wrap_maps.is_empty() {
            return;
        }
        let touched: BTreeSet<usize> = changed.into_iter().map(|byte| self.rope.byte_to_line(byte.min(self.rope.len_bytes()))).collect();
        for map in &mut self.wrap_maps {
            map.recount(&touched, &self.rope, &self.injected);
        }
    }

    /// Por orden.
    pub fn injected(&self) -> &[Injected] {
        self.injected.items()
    }

    pub fn injected_in_line(&self, line: usize) -> &[Injected] {
        self.injected.in_line(&self.rope, line)
    }

    pub fn keep_only_text_rows(&mut self) {
        self.has_only_text_rows = true;
    }

    pub fn conflicts(&self) -> Vec<Conflict> {
        self.conflicts.conflicts()
    }

    /// Deja en su sitio lo elegido del conflicto que hay en `line`; `false` si no hay ninguno.
    pub fn resolve_conflict(&mut self, line: usize, side: ConflictSide, now_ms: u64) -> bool {
        let found: Vec<_> = self.conflicts().into_iter().filter(|conflict| conflict.lines().contains(&line)).collect();
        self.settle(&found, side, now_ms);
        !found.is_empty()
    }

    /// Lo mismo con todos, en un solo paso de deshacer. Contesta cuántos había.
    pub fn resolve_all_conflicts(&mut self, side: ConflictSide, now_ms: u64) -> usize {
        let found = self.conflicts();
        self.settle(&found, side, now_ms);
        found.len()
    }

    fn settle(&mut self, conflicts: &[Conflict], side: ConflictSide, now_ms: u64) {
        let lines = |range: std::ops::Range<usize>| {
            self.slice_bytes_to_string(self.rope.line_to_byte(range.start), self.rope.line_to_byte(range.end))
        };
        let edits = conflicts.iter().map(|conflict| TextEdit {
            start_byte: self.rope.line_to_byte(conflict.start),
            deleted: lines(conflict.lines()),
            inserted: conflict.kept(side).into_iter().map(lines).collect(),
        });
        self.edit_around_cursors(edits.collect(), now_ms);
    }

    /// El texto como quedaría eligiendo `side` en todos los conflictos.
    pub fn text_choosing(&self, side: ConflictSide) -> String {
        let mut text = String::new();
        let mut done = 0;
        for conflict in self.conflicts() {
            for range in std::iter::once(done..conflict.start).chain(conflict.kept(side)) {
                let bytes = self.rope.line_to_byte(range.start)..self.rope.line_to_byte(range.end);
                text.extend(self.rope.byte_slice(bytes).chunks());
            }
            done = conflict.end + 1;
        }
        text.extend(self.rope.byte_slice(self.rope.line_to_byte(done)..).chunks());
        text
    }

    /// Lleva el cursor al conflicto siguiente o al anterior, dando la vuelta; `false` si no hay.
    pub fn jump_to_conflict(&mut self, forward: bool) -> bool {
        let found = self.conflicts();
        let line = self.byte_to_line_col(self.selections.primary().head.0).0;
        let next = if forward {
            found.iter().find(|conflict| conflict.start > line).or(found.first())
        } else {
            found.iter().rev().find(|conflict| conflict.start < line).or(found.last())
        };
        let Some(next) = next else { return false };
        self.jump_to_utf16(next.start, 0);
        true
    }

    fn line_end_byte(&self, line: usize) -> usize {
        self.rope.line_to_byte(line) + line_content_byte_len(self.rope.line(line))
    }

    /// Mover el cursor a los lados salta lo plegado en vez de entrar en ello.
    fn skip_hidden(&self, byte: usize, forward: bool) -> usize {
        match self.folds.hidden_around(self.byte_to_line_col(byte).0) {
            Some(hidden) if forward && hidden.end < self.rope.len_lines() => self.rope.line_to_byte(hidden.end),
            Some(hidden) => self.line_end_byte(hidden.start - 1),
            None => byte,
        }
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

    /// Como [`Self::apply_line_col_edits`], pero los cursores se quedan junto a su texto.
    pub fn apply_edits_elsewhere(&mut self, edits: &[(u32, u32, u32, u32, String)], now_ms: u64) {
        if edits.is_empty() {
            return;
        }
        let edits = edits.iter().map(|(start_line, start_col, end_line, end_col, text)| {
            let start = self.line_col_utf16_to_byte(*start_line as usize, *start_col);
            let end = self.line_col_utf16_to_byte(*end_line as usize, *end_col).max(start);
            TextEdit { start_byte: start, deleted: self.slice_bytes_to_string(start, end), inserted: text.clone() }
        });
        self.edit_around_cursors(edits.collect(), now_ms);
    }

    /// Aplica `edits` y deja cada cursor junto al texto que tenía al lado.
    fn edit_around_cursors(&mut self, edits: Vec<TextEdit>, now_ms: u64) {
        if edits.is_empty() {
            return;
        }
        let moved = |at: usize| {
            let before = edits.iter().filter(|edit| edit.start_byte < at || (edit.deleted.is_empty() && edit.start_byte == at));
            before.fold(at, |now, edit| {
                // Si está dentro de lo que cambia, avanza lo mismo, sin salirse.
                let passed = (at - edit.start_byte).min(edit.deleted.len());
                let mut kept = if passed == edit.deleted.len() { edit.inserted.len() } else { passed.min(edit.inserted.len()) };
                while !edit.inserted.is_char_boundary(kept) {
                    kept -= 1;
                }
                now + kept - passed
            })
        };
        let ranges = self.selections.ranges.iter().map(|sel| Selection::new(moved(sel.anchor.0), moved(sel.head.0))).collect();
        let selected = SelectionSet { ranges, primary_index: self.selections.primary_index };
        self.apply_edits_as_transaction(edits, now_ms, false);
        self.history.amend_selection(&selected);
        self.selections = selected;
    }

    /// `Esc`: se olvida de los huecos de una plantilla o, si no hay, de los demás cursores y de la selección.
    pub fn cancel(&mut self) {
        self.finish_composing_text();
        if self.leave_snippets() {
            return;
        }
        let primary = self.selections.primary();
        let keeps_selection = self.selections.ranges.len() > 1;
        self.selections = if keeps_selection { SelectionSet::single_range(primary.anchor.0, primary.head.0) } else { SelectionSet::single(primary.head.0) };
    }

    /// Las palabras de más de una letra de los `max_bytes` que rodean al cursor, sin la que se está escribiendo.
    pub fn words_around_cursor(&self, max_bytes: usize) -> std::collections::HashSet<String> {
        let head = self.selections.primary().head.0;
        let (start, end) = (head.saturating_sub(max_bytes / 2), head + max_bytes / 2);
        let text = self.slice_bytes_to_string(start, end);
        let at = head - start.min(head);
        let mut words = std::collections::HashSet::new();
        for word in text.split(|c| !selection::is_word_char(c)) {
            let from = word.as_ptr() as usize - text.as_ptr() as usize;
            let is_current = (from..=from + word.len()).contains(&at);
            if !is_current && word.len() > 1 && !word.starts_with(|c: char| c.is_ascii_digit()) && !words.contains(word) {
                words.insert(word.to_owned());
            }
        }
        words
    }

    /// Cambia el contenido por `text` como una sola edición que se puede deshacer. Solo toca el tramo
    /// que difiere y deja el cursor junto al mismo texto, o en la misma línea si ese texto cambió.
    pub fn replace_content(&mut self, text: &str, now_ms: u64) {
        self.finish_composing_text();
        let old = self.full_text();
        let prefix = common_prefix_len(&old, text);
        let suffix = common_suffix_len(&old[prefix..], &text[prefix..]);
        let (old_end, new_end) = (old.len() - suffix, text.len() - suffix);
        if prefix == old_end && prefix == new_end {
            return;
        }

        let cursor = self.selections.primary().head.0;
        let (line, _) = self.byte_to_line_col(cursor);
        let col_utf16 = old[self.rope.line_to_byte(line)..cursor].encode_utf16().count() as u32;
        self.apply_edits_as_transaction(
            vec![TextEdit {
                start_byte: prefix,
                deleted: old[prefix..old_end].to_owned(),
                inserted: text[prefix..new_end].to_owned(),
            }],
            now_ms,
            false,
        );
        let target = if cursor <= prefix {
            cursor
        } else if cursor >= old_end {
            cursor - old_end + new_end
        } else {
            self.line_col_utf16_to_byte(line, col_utf16)
        };
        self.selections = SelectionSet::single(target);
        self.line_ending = detect_line_ending(text);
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
        if let Some(composing) = self.composing.take() {
            // Como si se escribiera de una vez sobre lo que había: así se deshace entero.
            self.replace_rope_bytes(composing.start, composing.end, &composing.replaced);
            self.selections = composing.before;
            if text.is_empty() && self.selections.ranges.iter().all(|sel| sel.start() == sel.end()) {
                self.version += 1;
                return;
            }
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
        let mut composing = self.composing.take().unwrap_or_else(|| {
            let primary = self.selections.primary();
            let start = primary.start().min(self.rope.len_bytes());
            let end = primary.end().min(self.rope.len_bytes());
            Composing { start, end, replaced: self.slice_bytes_to_string(start, end), before: self.selections.clone() }
        });
        if text.is_empty() && composing.start == composing.end {
            return;
        }
        self.replace_rope_bytes(composing.start, composing.end, text);
        composing.end = composing.start + text.len();
        self.selections = SelectionSet::single(composing.end);
        self.version += 1;
        self.composing = Some(composing);
        if text.is_empty() {
            self.finish_composing_text();
        }
    }

    /// Commits any pending IME composing range as an undoable edit.
    pub fn finish_composing_text(&mut self) {
        let Some(composing) = self.composing.take() else { return };
        let inserted = self.slice_bytes_to_string(composing.start, composing.end);
        let after = SelectionSet::single(composing.end);
        if inserted != composing.replaced {
            self.history.push(Transaction {
                edits: vec![TextEdit { start_byte: composing.start, deleted: composing.replaced, inserted }],
                before: composing.before,
                after: after.clone(),
                timestamp_ms: 0,
                coalescable: false,
                joins_previous: false,
            });
        }
        self.selections = after;
        self.version += 1;
    }

    /// Deletes one grapheme cluster (or line break) backward at each cursor, or deletes selections.
    pub fn backspace(&mut self, now_ms: u64) {
        self.delete_backward(now_ms, |_, _| None);
    }

    /// La tecla Retroceso: además se lleva la pareja recién cerrada y borra el sangrado por niveles.
    pub fn type_backspace(&mut self, tab_size: u8, now_ms: u64) {
        self.delete_backward(now_ms, |doc, at| doc.backspace_range(at, tab_size));
    }

    /// `special` puede decidir qué borrar en un cursor.
    fn delete_backward(&mut self, now_ms: u64, special: impl Fn(&Self, usize) -> Option<(usize, usize)>) {
        self.finish_composing_text();
        let mut edits = Vec::with_capacity(self.selections.ranges.len());

        for sel in &self.selections.ranges {
            let (del_start, del_end) = if !sel.is_empty() {
                (sel.start(), sel.end())
            } else if let Some(range) = special(self, sel.start()) {
                range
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
        self.delete_after(now_ms, |_, _| None);
    }

    /// `special` puede decidir qué borrar en un cursor.
    fn delete_after(&mut self, now_ms: u64, special: impl Fn(&Self, usize) -> Option<(usize, usize)>) {
        self.finish_composing_text();
        let total_bytes = self.rope.len_bytes();
        let mut edits = Vec::with_capacity(self.selections.ranges.len());

        for sel in &self.selections.ranges {
            let (del_start, del_end) = if !sel.is_empty() {
                (sel.start(), sel.end())
            } else if let Some(range) = special(self, sel.start()) {
                range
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

    /// Dónde cae el cursor de `sel` al moverse `delta` filas, y la celda a la que quiere volver
    /// (`None` al llegar a un extremo del documento).
    fn vertical_target(
        &self,
        layout: &RowLayout<'_>,
        sel: &Selection,
        delta: i64,
    ) -> (usize, Option<u32>) {
        let (line, byte_in_line) = self.byte_to_line_col(sel.head.0);
        let (row, cell) = layout.position_of(line, byte_in_line);
        let last_row = layout.total_rows().saturating_sub(1);
        if delta < 0 && row.checked_sub(1).and_then(|above| layout.text_row(above, false)).is_none() {
            return (0, None);
        }
        if delta > 0 && row >= last_row {
            let end = self.rope.line_to_byte(line) + line_content_byte_len(self.rope.line(line));
            return (end, None);
        }
        let goal_cell = sel.desired_visual_col.unwrap_or(cell);
        let target_row = (i64::from(row) + delta).clamp(0, i64::from(last_row)) as u32;
        let target_row = layout.text_row(target_row, delta > 0).unwrap_or(target_row);
        let (line, visual_col) = layout.line_col_at(target_row, goal_cell);
        (self.resolve_visual_col_byte(line, visual_col, layout.tab_size()), Some(goal_cell))
    }

    /// Moves all cursors in `dir`, optionally extending selections or jumping by words.
    /// Up and down go by the screen rows given by `metrics`.
    pub fn move_cursors(
        &mut self,
        dir: MoveDirection,
        extend: bool,
        by_word: bool,
        metrics: RowMetrics,
    ) {
        self.finish_composing_text();
        self.prepare_rows(metrics);
        let layout = self.rows(metrics);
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

            let desired_col;
            let new_head = match dir {
                MoveDirection::Left => {
                    desired_col = None;
                    let (line_idx, byte_in_line) = self.byte_to_line_col(sel.head.0);
                    if byte_in_line > 0 {
                        let line_start = self.rope.line_to_byte(line_idx);
                        let line_str = self.line_text(line_idx).unwrap_or_default();
                        let next_b = if by_word {
                            word_left(&line_str, byte_in_line)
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
                            word_right(&line_str, byte_in_line)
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
                MoveDirection::Up
                | MoveDirection::PageUp(_)
                | MoveDirection::Down
                | MoveDirection::PageDown(_) => {
                    let delta = match dir {
                        MoveDirection::Up => -1,
                        MoveDirection::PageUp(n) => -i64::from(n.max(1)),
                        MoveDirection::PageDown(n) => i64::from(n.max(1)),
                        _ => 1,
                    };
                    let (byte, goal_cell) = self.vertical_target(&layout, sel, delta);
                    desired_col = goal_cell;
                    byte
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

            let new_head = match dir {
                MoveDirection::Left => self.skip_hidden(new_head, false),
                MoveDirection::Right => self.skip_hidden(new_head, true),
                _ => new_head,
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
        let mut is_done = false;
        while let Some(tx) = self.history.pop_undo() {
            let goes_on = tx.joins_previous;
            self.revert(tx);
            is_done = true;
            if !goes_on {
                break;
            }
        }
        is_done
    }

    fn revert(&mut self, tx: Transaction) {
        let mut post_edits = Vec::with_capacity(tx.edits.len());
        let mut running_delta: isize = 0;
        for e in &tx.edits {
            let post_start = (e.start_byte as isize + running_delta) as usize;
            post_edits.push((post_start, e.inserted.len(), e.deleted.clone()));
            running_delta += e.inserted.len() as isize - e.deleted.len() as isize;
        }
        for (post_start, ins_len, deleted) in post_edits.into_iter().rev() {
            self.replace_rope_bytes(post_start, post_start + ins_len, &deleted);
        }
        self.selections = tx.before;
        self.version += 1;
    }

    /// Re-applies the last undone transaction if available.
    pub fn redo(&mut self) -> bool {
        self.finish_composing_text();
        let mut is_done = false;
        while let Some(tx) = self.history.pop_redo() {
            for e in tx.edits.iter().rev() {
                self.replace_rope_bytes(e.start_byte, e.start_byte + e.deleted.len(), &e.inserted);
            }
            self.selections = tx.after;
            self.version += 1;
            is_done = true;
            if !self.history.redo_joins() {
                break;
            }
        }
        is_done
    }

    /// Une la última edición a la anterior: se deshacen y se rehacen a la vez.
    pub fn join_last_edit(&mut self) {
        self.history.join_last();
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

    /// Lo seleccionado, si sirve para buscarlo: corto y de una sola línea.
    pub fn search_seed(&self) -> Option<String> {
        const MAX_BYTES: usize = 200;
        let sel = self.selections.primary();
        if sel.is_empty() || sel.end() - sel.start() > MAX_BYTES {
            return None;
        }
        Some(self.slice_bytes_to_string(sel.start(), sel.end())).filter(|text| !text.contains(['\n', '\r']))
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
        self.replace_rope_bytes(range_start, range_end, &new_block);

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
            joins_previous: false,
        });
        self.version += 1;
    }

    /// Deja listo el reparto en filas para `metrics`: recorre el texto solo la primera vez.
    pub fn prepare_rows(&mut self, metrics: RowMetrics) {
        // El cursor llegó a una línea escondida (buscar, ir a línea, deshacer): se abre para verlo.
        for line in self.cursor_lines() {
            if self.folds.reveal(line) {
                self.sync_hidden_rows();
                self.version += 1;
            }
        }
        let headed = self.headed_lines();
        if metrics.wrap_cols == 0 && self.folds.is_empty() && headed.is_empty() {
            self.wrap_maps.retain(|w| w.metrics().wrap_cols > 0);
            return;
        }
        let mut map = match self.wrap_maps.iter().position(|w| w.metrics() == metrics) {
            Some(idx) => self.wrap_maps.remove(idx),
            None => {
                let mut map = WrapMap::new(&self.rope, metrics, &self.injected);
                map.set_hidden(self.folds.hidden());
                map
            }
        };
        map.set_headed(&headed);
        if self.wrap_maps.len() == MAX_WRAP_MAPS {
            self.wrap_maps.remove(0);
        }
        self.wrap_maps.push(map);
    }

    /// El documento repartido en filas; sin `prepare_rows` antes, una fila por línea.
    pub fn rows(&self, metrics: RowMetrics) -> RowLayout<'_> {
        let map = self.wrap_maps.iter().find(|w| w.metrics() == metrics);
        RowLayout::new(&self.rope, metrics.tab_size, map, &self.injected)
    }

    /// Drains pending rope edit deltas emitted since the last call (for incremental Tree-sitter).
    pub fn take_pending_edits(&mut self) -> Vec<BufferEdit> {
        std::mem::take(&mut self.pending_edits)
    }

    /// VS Code `Ctrl+Shift+K`: deletes all lines covered by active selections.
    pub fn delete_lines(&mut self, now_ms: u64) {
        self.finish_composing_text();
        let blocks = self.covered_line_blocks();
        if blocks.is_empty() {
            return;
        }
        let total = self.rope.len_lines();
        let mut edits = Vec::with_capacity(blocks.len());
        for (first, last) in blocks {
            let (del_start, del_end) = if total <= 1 || (first == 0 && last + 1 >= total) {
                (0usize, self.rope.len_bytes())
            } else if last + 1 < total {
                (self.rope.line_to_byte(first), self.rope.line_to_byte(last + 1))
            } else {
                let prev_line = first - 1;
                let prev_end =
                    self.rope.line_to_byte(prev_line) + line_content_byte_len(self.rope.line(prev_line));
                (prev_end, self.rope.len_bytes())
            };
            if del_end > del_start {
                edits.push(TextEdit {
                    start_byte: del_start,
                    deleted: self.slice_bytes_to_string(del_start, del_end),
                    inserted: String::new(),
                });
            }
        }
        if !edits.is_empty() {
            self.apply_edits_as_transaction(edits, now_ms, false);
        }
    }

    /// VS Code `Shift+Alt+Up` / `Shift+Alt+Down`: duplicates the selected lines above or below.
    pub fn duplicate_lines(&mut self, up: bool, now_ms: u64) {
        self.finish_composing_text();
        let blocks = self.covered_line_blocks();
        if blocks.is_empty() {
            return;
        }
        let nl = self.line_ending.as_str();
        let mut edits = Vec::with_capacity(blocks.len());
        let mut caret_offsets_in_insert = Vec::with_capacity(blocks.len());
        for (first, last) in blocks {
            let block_text: String = (first..=last)
                .map(|l| self.line_text(l).unwrap_or_default())
                .collect::<Vec<_>>()
                .join(nl);
            if up {
                let start_b = self.rope.line_to_byte(first);
                let inserted = format!("{block_text}{nl}");
                caret_offsets_in_insert.push(0usize);
                edits.push(TextEdit {
                    start_byte: start_b,
                    deleted: String::new(),
                    inserted,
                });
            } else {
                let end_b =
                    self.rope.line_to_byte(last) + line_content_byte_len(self.rope.line(last));
                let inserted = format!("{nl}{block_text}");
                caret_offsets_in_insert.push(inserted.len());
                edits.push(TextEdit {
                    start_byte: end_b,
                    deleted: String::new(),
                    inserted,
                });
            }
        }
        self.apply_edits_with_caret_offsets(edits, &caret_offsets_in_insert, now_ms, false);
    }

    /// VS Code `Ctrl+Enter` / `Ctrl+Shift+Enter`: inserts an indented blank line below or above.
    pub fn insert_line_relative(&mut self, above: bool, now_ms: u64) {
        self.finish_composing_text();
        let mut lines = BTreeSet::new();
        for sel in &self.selections.ranges {
            let (l, _) = self.byte_to_line_col(sel.head.0);
            lines.insert(l);
        }
        if lines.is_empty() {
            return;
        }
        let nl = self.line_ending.as_str();
        let mut edits = Vec::with_capacity(lines.len());
        let mut caret_offsets = Vec::with_capacity(lines.len());
        for line_idx in lines {
            let line_str = self.line_text(line_idx).unwrap_or_default();
            let indent: String = line_str
                .chars()
                .take_while(|c| *c == ' ' || *c == '\t')
                .collect();
            if above {
                let start_b = self.rope.line_to_byte(line_idx);
                let inserted = format!("{indent}{nl}");
                caret_offsets.push(indent.len());
                edits.push(TextEdit {
                    start_byte: start_b,
                    deleted: String::new(),
                    inserted,
                });
            } else {
                let end_b = self.rope.line_to_byte(line_idx)
                    + line_content_byte_len(self.rope.line(line_idx));
                let inserted = format!("{nl}{indent}");
                caret_offsets.push(inserted.len());
                edits.push(TextEdit {
                    start_byte: end_b,
                    deleted: String::new(),
                    inserted,
                });
            }
        }
        self.apply_edits_with_caret_offsets(edits, &caret_offsets, now_ms, false);
    }

    /// VS Code `Ctrl+X`: cuts active selections, or the full line(s) when selection is empty.
    pub fn cut_or_delete_lines(&mut self, now_ms: u64) -> String {
        self.finish_composing_text();
        if self.selections.ranges.iter().any(|s| !s.is_empty()) {
            let copied = self.selected_text();
            let edits: Vec<TextEdit> = self
                .selections
                .ranges
                .iter()
                .filter(|s| !s.is_empty())
                .map(|s| TextEdit {
                    start_byte: s.start(),
                    deleted: self.slice_bytes_to_string(s.start(), s.end()),
                    inserted: String::new(),
                })
                .collect();
            self.apply_edits_as_transaction(edits, now_ms, false);
            return copied;
        }
        let lines = self.covered_line_indices();
        if lines.is_empty() {
            return String::new();
        }
        let nl = self.line_ending.as_str();
        let mut copied = lines
            .iter()
            .map(|&l| self.line_text(l).unwrap_or_default())
            .collect::<Vec<_>>()
            .join(nl);
        copied.push_str(nl);
        self.delete_lines(now_ms);
        copied
    }

    /// VS Code `Ctrl+L`: selects the current line, or extends to the next line on repeat.
    pub fn select_current_line(&mut self) {
        self.finish_composing_text();
        let total = self.rope.len_lines().max(1);
        let next_line_end = |line_idx: usize| -> usize {
            if line_idx + 1 < total {
                self.rope.line_to_byte(line_idx + 1)
            } else {
                self.rope.len_bytes()
            }
        };
        let primary = self.selections.primary();
        let (start_l, _) = self.byte_to_line_col(primary.start());
        let line_start = self.rope.line_to_byte(start_l);
        let target_end = if !primary.is_empty() && primary.start() == line_start {
            let (end_l, end_b) = self.byte_to_line_col(primary.end());
            if end_b == 0 && end_l > start_l {
                next_line_end(end_l.min(total - 1))
            } else {
                let candidate = next_line_end(end_l);
                if candidate == primary.end() && end_l + 1 < total {
                    next_line_end(end_l + 1)
                } else {
                    candidate
                }
            }
        } else {
            let (end_l, _) = self.byte_to_line_col(primary.end());
            next_line_end(end_l)
        };
        self.selections = SelectionSet::single_range(line_start, target_end);
        self.version += 1;
    }

    /// VS Code `Ctrl+Shift+L`: selects all occurrences of the current selection or word under cursor.
    pub fn select_all_occurrences(&mut self) {
        self.finish_composing_text();
        let primary = self.selections.primary();
        if primary.is_empty() {
            let (line_idx, byte_in_line) = self.byte_to_line_col(primary.head.0);
            let line_start = self.rope.line_to_byte(line_idx);
            let line_str = self.line_text(line_idx).unwrap_or_default();
            let (ws, we) = word_bounds_at(&line_str, byte_in_line);
            if ws >= we {
                return;
            }
            self.selections.ranges[self.selections.primary_index] =
                Selection::new(line_start + ws, line_start + we);
        }

        let current_primary = self.selections.primary();
        let needle = self.slice_bytes_to_string(current_primary.start(), current_primary.end());
        if needle.is_empty() {
            return;
        }
        let haystack = self.rope.to_string();
        let mut ranges = Vec::new();
        let mut prim_idx = 0usize;
        let mut search_from = 0usize;
        while let Some(rel) = haystack[search_from..].find(&needle) {
            let abs_s = search_from + rel;
            let abs_e = abs_s + needle.len();
            if abs_s == current_primary.start() && abs_e == current_primary.end() {
                prim_idx = ranges.len();
            }
            ranges.push(Selection::new(abs_s, abs_e));
            search_from = abs_e.max(abs_s + 1);
            if ranges.len() >= 256 {
                break;
            }
        }
        if !ranges.is_empty() {
            self.selections = SelectionSet {
                ranges,
                primary_index: prim_idx,
            };
            self.selections.normalize();
            self.version += 1;
        }
    }

    /// VS Code `Ctrl+Alt+Up` / `Ctrl+Alt+Down`: adds an extra cursor above or below.
    pub fn add_cursor_vertical(&mut self, delta: i32, tab_size: u32) {
        if delta == 0 {
            return;
        }
        self.finish_composing_text();
        let source = if delta < 0 {
            self.selections.ranges.first().copied()
        } else {
            self.selections.ranges.last().copied()
        };
        let Some(sel) = source else { return };
        let metrics = RowMetrics { tab_size, wrap_cols: 0 };
        self.prepare_rows(metrics);
        let layout = self.rows(metrics);
        let (byte, Some(goal_cell)) = self.vertical_target(&layout, &sel, i64::from(delta.signum()))
        else {
            return;
        };
        self.selections.ranges.push(Selection {
            desired_visual_col: Some(goal_cell),
            ..Selection::caret(byte)
        });
        self.selections.primary_index = self.selections.ranges.len() - 1;
        self.selections.normalize();
        self.version += 1;
    }

    /// Finds matching `()[]{} ` pair near primary cursor as 0-based `((open_line, open_u16), (close_line, close_u16))`.
    pub fn find_matching_bracket(&self) -> Option<((u32, u32), (u32, u32))> {
        let (b1, b2) = self.match_bracket_bytes()?;
        let (min_b, max_b) = if b1 <= b2 { (b1, b2) } else { (b2, b1) };
        Some((self.byte_to_line_col_utf16(min_b), self.byte_to_line_col_utf16(max_b)))
    }

    /// VS Code `Ctrl+Shift+\`: jumps primary cursor to matching bracket partner.
    pub fn jump_to_matching_bracket(&mut self) -> bool {
        self.finish_composing_text();
        let Some((_cur_b, partner_b)) = self.match_bracket_bytes() else {
            return false;
        };
        self.selections = SelectionSet::single(partner_b);
        self.version += 1;
        true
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
        self.set_selections_utf16(&[[anchor_line, anchor_col_utf16, active_line, active_col_utf16]]);
    }

    /// Lo mismo con varias a la vez; la primera es la principal.
    pub fn set_selections_utf16(&mut self, places: &[[u32; 4]]) {
        self.finish_composing_text();
        let last_line = self.rope.len_lines().max(1) - 1;
        let clamp_col_byte = |line_idx: u32, col_u16: u32| -> usize {
            let line_idx = (line_idx as usize).min(last_line);
            let line = self.rope.line(line_idx);
            let content_chars = line_content_char_len(line);
            let max_u16 = line.char_to_utf16_cu(content_chars) as u32;
            let clamped = Utf16Col(col_u16.min(max_u16));
            let rel = utf16_to_line_byte(line, clamped)
                .unwrap_or_else(|_| line_content_byte_len(line));
            self.rope.line_to_byte(line_idx) + rel
        };

        let ranges: Vec<Selection> = places
            .iter()
            .map(|[anchor_line, anchor_col, line, col]| Selection::new(clamp_col_byte(*anchor_line, *anchor_col), clamp_col_byte(*line, *col)))
            .collect();
        if !ranges.is_empty() {
            self.selections = SelectionSet { ranges, primary_index: 0 };
            self.selections.normalize();
            self.version += 1;
        }
    }

    /// Busca `query` y deja las coincidencias al día; no repite el trabajo si nada cambió.
    pub fn find(&mut self, query: &FindQuery) -> FindStatus {
        let rope = &self.rope;
        self.find.refresh(query, self.text_revision, || rope.to_string());
        self.find.status(self.primary_range())
    }

    /// Busca dónde más está el texto elegido, sin distinguir mayúsculas; con `is_wanted` a `false` lo olvida.
    /// Quedan en [`Self::twins`], con el elegido entre ellos. No repite el trabajo si nada cambió.
    pub fn find_twins(&mut self, is_wanted: bool) {
        let query = self.chosen_text().filter(|_| is_wanted).map_or_else(FindQuery::default, |text| FindQuery { text, ..FindQuery::default() });
        let rope = &self.rope;
        self.twins.refresh(&query, self.text_revision, || rope.to_string());
    }

    pub fn twins(&self) -> &[(usize, usize)] {
        self.twins.matches()
    }

    /// «Buscar» enseña lo mismo que [`Self::twins`].
    pub fn is_finding_twins(&self) -> bool {
        self.find.is_like(&self.twins)
    }

    /// El texto elegido, si puede interesar dónde más está: cabe en una línea, no es solo espacios y, con
    /// varias selecciones, es el mismo en todas.
    fn chosen_text(&self) -> Option<String> {
        let (start, end) = self.primary_range();
        let is_short = start < end && end - start <= MAX_TWIN_BYTES && self.rope.len_bytes() <= MAX_TWINS_TEXT;
        if !is_short || self.rope.byte_to_line(start) != self.rope.byte_to_line(end) {
            return None;
        }
        let text = self.slice_bytes_to_string(start, end);
        let is_same = |sel: &Selection| sel.end() - sel.start() <= MAX_TWIN_BYTES && self.slice_bytes_to_string(sel.start(), sel.end()).to_lowercase() == text.to_lowercase();
        let is_useful = !text.chars().all(|c| c == ' ' || c == '\t') && self.selections.ranges.iter().all(is_same);
        is_useful.then_some(text)
    }

    /// Selecciona la coincidencia a la que lleva `step`, si hay alguna.
    pub fn find_step(&mut self, query: &FindQuery, step: FindStep) -> FindStatus {
        self.find(query);
        if let Some((start, end)) = self.find.target(step, self.primary_range()) {
            self.finish_composing_text();
            self.selections = SelectionSet::single_range(start, end);
            self.version += 1;
        }
        self.find.status(self.primary_range())
    }

    fn primary_range(&self) -> (usize, usize) {
        let sel = self.selections.primary();
        (sel.start(), sel.end())
    }

    /// Reemplaza todas las coincidencias, o solo la seleccionada y pasa a la siguiente. Si no hay
    /// ninguna seleccionada, la primera vez solo la muestra.
    pub fn replace_matches(
        &mut self,
        query: &FindQuery,
        replacement: &str,
        replace_all: bool,
        now_ms: u64,
    ) -> u32 {
        let status = self.find(query);
        let targets = if replace_all {
            self.find.matches().to_vec()
        } else if status.current > 0 {
            vec![self.primary_range()]
        } else {
            Vec::new()
        };
        let edits: Vec<TextEdit> = targets
            .into_iter()
            .map(|(start, end)| {
                let deleted = self.slice_bytes_to_string(start, end);
                TextEdit {
                    start_byte: start,
                    inserted: self.find.replacement_for(&deleted, replacement),
                    deleted,
                }
            })
            .collect();
        let replaced = edits.len() as u32;
        if replaced > 0 {
            self.apply_edits_as_transaction(edits, now_ms, false);
        }
        if replace_all {
            self.find(query);
        } else {
            self.find_step(query, FindStep::Nearest);
        }
        replaced
    }

    /// Lo que el teclado en pantalla necesita ver: hasta `max_utf16` unidades a cada lado de la selección.
    pub fn text_around_primary_cursor(&self, max_utf16: usize) -> TextAroundCursor {
        let cap = max_utf16.min(256);
        let primary = self.selections.primary();
        let start_char = self.rope.byte_to_char(primary.start().min(self.rope.len_bytes()));
        let end_char = self.rope.byte_to_char(primary.end().min(self.rope.len_bytes()));
        let start_utf16 = self.rope.char_to_utf16_cu(start_char);
        let end_utf16 = self.rope.char_to_utf16_cu(end_char);

        let first_char = self.rope.utf16_cu_to_char(start_utf16.saturating_sub(cap));
        let last_char = self.rope.utf16_cu_to_char((end_utf16 + cap).min(self.rope.len_utf16_cu()));
        let is_short = end_utf16 - start_utf16 <= MAX_SELECTED_UTF16;
        TextAroundCursor {
            before: self.rope.slice(first_char..start_char).to_string(),
            selected: if is_short { self.rope.slice(start_char..end_char).to_string() } else { String::new() },
            after: self.rope.slice(end_char..last_char).to_string(),
        }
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

    fn covered_line_blocks(&self) -> Vec<(usize, usize)> {
        let lines = self.covered_line_indices();
        let mut blocks: Vec<(usize, usize)> = Vec::new();
        for l in lines {
            if let Some(last_block) = blocks.last_mut() {
                if l == last_block.1 + 1 {
                    last_block.1 = l;
                    continue;
                }
            }
            blocks.push((l, l));
        }
        blocks
    }

    pub fn byte_to_line_col_utf16(&self, abs_byte: usize) -> (u32, u32) {
        let (line_idx, col_b) = self.byte_to_line_col(abs_byte);
        let slice = self.rope.line(line_idx);
        let u16_col = encoding::line_byte_to_utf16(slice, col_b).map(|u| u.0).unwrap_or(0);
        (line_idx as u32, u16_col)
    }

    fn match_bracket_bytes(&self) -> Option<(usize, usize)> {
        let len = self.rope.len_bytes();
        if len == 0 {
            return None;
        }
        let head = self.selections.primary().head.0.min(len);
        // `byte_slice` entra en pánico si el corte cae dentro de un carácter ("ñ", emojis).
        let byte_at = |idx: usize| self.rope.get_byte(idx);
        let is_bracket = |b: u8| matches!(b, b'(' | b')' | b'[' | b']' | b'{' | b'}');
        let origin = if byte_at(head).map(is_bracket).unwrap_or(false) {
            head
        } else if head > 0 && byte_at(head - 1).map(is_bracket).unwrap_or(false) {
            head - 1
        } else {
            return None;
        };
        let ch = byte_at(origin)?;
        let (open_ch, close_ch, forward) = match ch {
            b'(' => (b'(', b')', true),
            b'[' => (b'[', b']', true),
            b'{' => (b'{', b'}', true),
            b')' => (b'(', b')', false),
            b']' => (b'[', b']', false),
            b'}' => (b'{', b'}', false),
            _ => return None,
        };

        let mut depth = 1i32;
        if forward {
            for (rel, b) in self.rope.bytes_at(origin + 1).take(MAX_SCAN_BYTES).enumerate() {
                if b == open_ch {
                    depth += 1;
                } else if b == close_ch {
                    depth -= 1;
                    if depth == 0 {
                        return Some((origin, origin + 1 + rel));
                    }
                }
            }
        } else {
            return self.bracket_before(origin, open_ch, close_ch).map(|open| (origin, open));
        }
        None
    }

    /// Dónde se abrió lo que se cierra en `at`.
    fn bracket_before(&self, at: usize, open: u8, close: u8) -> Option<usize> {
        let mut depth = 1i32;
        let mut bytes = self.rope.bytes_at(at);
        for walked in 1..=MAX_SCAN_BYTES {
            let byte = bytes.prev()?;
            if byte == close {
                depth += 1;
            } else if byte == open {
                depth -= 1;
                if depth == 0 {
                    return Some(at - walked);
                }
            }
        }
        None
    }

    fn slice_bytes_to_string(&self, start_byte: usize, end_byte: usize) -> String {
        let s = start_byte.min(self.rope.len_bytes());
        let e = end_byte.min(self.rope.len_bytes()).max(s);
        let sc = self.rope.byte_to_char(s);
        let ec = self.rope.byte_to_char(e);
        self.rope.slice(sc..ec).to_string()
    }

    fn replace_rope_bytes(&mut self, start_byte: usize, end_byte: usize, inserted: &str) {
        let s = start_byte.min(self.rope.len_bytes());
        let e = end_byte.min(self.rope.len_bytes()).max(s);
        let start_point = byte_to_point(&self.rope, s);
        let old_end_point = byte_to_point(&self.rope, e);
        let start_char = self.rope.byte_to_char(s);
        let end_char = self.rope.byte_to_char(e);
        if start_char < end_char || !inserted.is_empty() {
            self.text_revision += 1;
        }
        if start_char < end_char {
            self.rope.remove(start_char..end_char);
        }
        if !inserted.is_empty() {
            self.rope.insert(start_char, inserted);
        }
        let new_end_byte = s + inserted.len();
        let new_end_point = byte_to_point(&self.rope, new_end_byte);
        let edit = BufferEdit {
            start_byte: s,
            old_end_byte: e,
            new_end_byte,
            start_point,
            old_end_point,
            new_end_point,
        };
        self.injected.apply_edit(&edit, &self.rope);
        for map in &mut self.wrap_maps {
            map.apply_edit(&edit, &self.rope, &self.injected);
        }
        if self.folds.apply_edit(&edit) {
            self.sync_hidden_rows();
        }
        let have_marks_moved = self.marks.apply_edit(&edit);
        if self.conflicts.apply_edit(&edit, &self.rope) || have_marks_moved {
            let headed = self.headed_lines();
            self.wrap_maps.iter_mut().for_each(|map| map.set_headed(&headed));
        }
        self.auto_closed.retain_mut(|closed| closed.apply_edit(s, e, new_end_byte));
        self.snippets.iter_mut().for_each(|snippet| snippet.apply_edit(s, e, new_end_byte));
        self.pending_edits.push(edit);
    }

    fn apply_edits_as_transaction(
        &mut self,
        edits: Vec<TextEdit>,
        timestamp_ms: u64,
        coalescable: bool,
    ) {
        let offsets: Vec<usize> = edits.iter().map(|e| e.inserted.len()).collect();
        self.apply_edits_with_caret_offsets(edits, &offsets, timestamp_ms, coalescable);
    }

    fn apply_edits_with_caret_offsets(
        &mut self,
        mut edits: Vec<TextEdit>,
        caret_offsets: &[usize],
        timestamp_ms: u64,
        coalescable: bool,
    ) {
        if edits.is_empty() {
            return;
        }
        let mut paired: Vec<(TextEdit, usize)> = edits
            .drain(..)
            .enumerate()
            .map(|(i, e)| {
                let off = caret_offsets.get(i).copied().unwrap_or(e.inserted.len());
                (e, off)
            })
            .collect();
        paired.sort_by_key(|(e, _)| e.start_byte);
        let before = self.selections.clone();

        for (e, _) in paired.iter().rev() {
            self.replace_rope_bytes(e.start_byte, e.start_byte + e.deleted.len(), &e.inserted);
        }

        let mut running_delta: isize = 0;
        let mut new_ranges = Vec::with_capacity(paired.len());
        let mut sorted_edits = Vec::with_capacity(paired.len());
        for (e, caret_off) in paired {
            let caret = (e.start_byte as isize + running_delta + caret_off as isize) as usize;
            new_ranges.push(Selection::caret(caret));
            running_delta += e.inserted.len() as isize - e.deleted.len() as isize;
            sorted_edits.push(e);
        }
        let mut after = SelectionSet {
            ranges: new_ranges,
            primary_index: before.primary_index.min(sorted_edits.len() - 1),
        };
        after.normalize();

        self.selections = after.clone();
        self.history.push(Transaction {
            edits: sorted_edits,
            before,
            after,
            timestamp_ms,
            coalescable,
            joins_previous: false,
        });
        self.version += 1;
    }
}

fn byte_to_point(rope: &Rope, byte_idx: usize) -> BufferPoint {
    let clamped = byte_idx.min(rope.len_bytes());
    let char_idx = rope.byte_to_char(clamped);
    let row = rope.char_to_line(char_idx);
    let col_byte = clamped.saturating_sub(rope.line_to_byte(row));
    BufferPoint { row, col_byte }
}

/// Bytes iniciales iguales, sin partir un carácter.
fn common_prefix_len(a: &str, b: &str) -> usize {
    let same = a.bytes().zip(b.bytes()).take_while(|(x, y)| x == y).count();
    (0..=same).rev().find(|&i| a.is_char_boundary(i) && b.is_char_boundary(i)).unwrap_or(0)
}

/// Bytes finales iguales, sin partir un carácter.
fn common_suffix_len(a: &str, b: &str) -> usize {
    let same = a.bytes().rev().zip(b.bytes().rev()).take_while(|(x, y)| x == y).count();
    (0..=same)
        .rev()
        .find(|&i| a.is_char_boundary(a.len() - i) && b.is_char_boundary(b.len() - i))
        .unwrap_or(0)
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

    const NO_WRAP: RowMetrics = RowMetrics { tab_size: 4, wrap_cols: 0 };

    fn find_query(text: &str) -> FindQuery {
        FindQuery { text: text.to_owned(), ..FindQuery::default() }
    }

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
    fn replacing_the_content_keeps_the_cursor_next_to_its_text_and_can_be_undone() {
        let original = "uno\ndos\ntres\ncuatro\n";
        let at = |doc: &Document| doc.byte_to_line_col(doc.selections().primary().head.0);

        // Líneas nuevas por encima: el cursor sigue en «cuatro».
        let mut doc = Document::from_str(1, original);
        doc.jump_to_utf16(3, 2);
        doc.replace_content("cero\nuno\ndos\ntres\ncuatro\n", 10);
        assert_eq!(doc.full_text(), "cero\nuno\ndos\ntres\ncuatro\n");
        assert_eq!(at(&doc), (4, 2));
        assert!(doc.undo());
        assert_eq!(doc.full_text(), original);

        // Cambios antes y después: misma línea y columna.
        let mut doc = Document::from_str(1, original);
        doc.jump_to_utf16(1, 1);
        doc.replace_content("UNO\ndos\ntres\nCUATRO\n", 10);
        assert_eq!(at(&doc), (1, 1));

        // Más corto que la posición del cursor.
        let mut doc = Document::from_str(1, original);
        doc.jump_to_utf16(3, 6);
        doc.replace_content("x", 10);
        assert_eq!((doc.full_text().as_str(), at(&doc)), ("x", (0, 1)));
        doc.replace_content("", 11);
        assert_eq!(doc.full_text(), "");
    }

    #[test]
    fn replacing_the_content_never_splits_a_character() {
        // «é» y «è» comparten el primer byte; «ñ» y «±» el último.
        for (from, to) in [("aéz", "aèz"), ("ñ", "±"), ("🦀🦀", "🦀"), ("a", "aa"), ("áéí\r\n", "áéí\n")] {
            let mut doc = Document::from_str(1, from);
            doc.select_all();
            doc.replace_content(to, 10);
            assert_eq!(doc.full_text(), to);
            assert!(doc.undo());
            assert_eq!(doc.full_text(), from);
        }
        let mut doc = Document::from_str(1, "igual");
        let version = doc.version();
        doc.replace_content("igual", 10);
        assert_eq!(doc.version(), version, "sin diferencias no hay edición");
    }

    #[test]
    fn moving_the_cursor_or_searching_does_not_mark_the_document_as_modified() {
        let mut doc = Document::from_str(1, "uno dos\ntres (cuatro)\n");
        doc.move_cursors(MoveDirection::Down, false, false, NO_WRAP);
        doc.click_at(1, 6, 4, false, false, 1);
        doc.jump_to_utf16(0, 2);
        doc.select_all();
        doc.find_step(&find_query("dos"), FindStep::Next);
        assert!(doc.version() > 1, "el dibujo sí debe invalidarse");
        assert!(!doc.is_dirty(), "sin tocar el texto no hay nada que guardar");

        doc.jump_to_utf16(0, 0);
        doc.insert_text("x", 10);
        assert!(doc.is_dirty());
        doc.mark_saved();
        doc.move_cursors(MoveDirection::Right, false, false, NO_WRAP);
        assert!(!doc.is_dirty());
        assert!(doc.undo());
        assert!(doc.is_dirty(), "deshacer después de guardar también es un cambio");
    }

    #[test]
    fn edits_made_while_saving_stay_unsaved() {
        let mut doc = Document::from_str(1, "a");
        doc.insert_text("b", 1);
        let being_written = doc.text_revision();
        doc.insert_text("c", 2);
        doc.mark_saved_at(being_written);
        assert!(doc.is_dirty());

        doc.mark_saved();
        assert!(!doc.is_dirty());
        doc.mark_unsaved();
        assert!(doc.is_dirty());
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
    fn up_and_down_follow_the_screen_rows_when_wrapped() {
        let wrapped = RowMetrics { tab_size: 4, wrap_cols: 10 };
        let mut doc = Document::from_str(1, "uno dos tres cuatro\nfin de todo");
        doc.click_at(0, 6, 4, false, false, 1);
        let mut offsets = Vec::new();
        for dir in [MoveDirection::Down, MoveDirection::Down, MoveDirection::Down, MoveDirection::Up] {
            doc.move_cursors(dir, false, false, wrapped);
            offsets.push(doc.selections().primary().head.0);
        }
        // «uno dos |tres |cuatro»: la fila corta no hace olvidar la columna 6.
        assert_eq!(offsets, [12, 19, 26, 19]);
        doc.move_cursors(MoveDirection::PageUp(9), false, false, wrapped);
        assert_eq!(doc.selections().primary().head.0, 6);
        doc.move_cursors(MoveDirection::Up, false, false, wrapped);
        assert_eq!(doc.selections().primary().head.0, 0);
        doc.move_cursors(MoveDirection::PageDown(9), true, false, wrapped);
        assert_eq!(doc.selections().primary().head.0, 27);
        doc.move_cursors(MoveDirection::Down, false, false, NO_WRAP);
        assert_eq!(doc.selections().primary().head.0, doc.utf8_byte_len());

        let mut tabs = Document::from_str(1, "\tab\n  cd");
        tabs.click_at(0, 2, 2, false, false, 1);
        tabs.move_cursors(MoveDirection::Down, false, false, RowMetrics { tab_size: 2, wrap_cols: 0 });
        assert_eq!(tabs.primary_cursor_position(2), (1, 2, 2));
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
        doc.move_cursors(MoveDirection::Down, true, false, NO_WRAP);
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
        assert_eq!(doc.find(&find_query("foo")).total, 3);
        assert_eq!(doc.replace_matches(&find_query("foo"), "qux", true, 100), 3);
        assert_eq!(doc.full_text(), "qux bar qux baz qux");

        doc.set_selection_utf16(0, 4, 0, 7);
        assert_eq!(doc.selected_text(), "bar");
        let around = doc.text_around_primary_cursor(3);
        assert_eq!((around.before.as_str(), around.selected.as_str(), around.after.as_str()), ("ux ", "bar", " qu"));
    }

    #[test]
    fn undo_brings_back_what_the_keyboard_replaced() {
        // El teclado va cambiando la palabra y al final la confirma, o la deja como está.
        for is_committed in [true, false] {
            let mut doc = Document::from_str(1, "uno dos tres");
            doc.set_selection_utf16(0, 4, 0, 7);
            doc.set_composing_text("h");
            doc.set_composing_text("hol");
            if is_committed {
                doc.insert_text("hola", 100);
            } else {
                doc.set_composing_text("hola");
                doc.finish_composing_text();
            }
            assert_eq!(doc.full_text(), "uno hola tres");
            assert!(doc.undo());
            assert_eq!(doc.full_text(), "uno dos tres");
            assert_eq!(doc.selected_text(), "dos");
            assert!(!doc.undo());
            assert!(doc.redo());
            assert_eq!(doc.full_text(), "uno hola tres");
        }
    }

    #[test]
    fn undo_in_the_middle_of_a_keyboard_word_removes_it() {
        let mut doc = Document::from_str(1, "hola");
        doc.click_at(0, 0, 4, false, false, 1);
        doc.set_composing_text("x");
        doc.set_composing_text("xx");
        assert_eq!(doc.full_text(), "xxhola");
        assert!(doc.undo());
        assert_eq!(doc.full_text(), "hola");
    }

    #[test]
    fn a_keyboard_word_erased_leaves_no_trace_but_the_selection_it_replaced() {
        let mut doc = Document::from_str(1, "uno dos");
        doc.set_composing_text("a");
        doc.set_composing_text("");
        assert!(!doc.undo());

        doc.set_composing_text("a");
        doc.insert_text("", 100);
        assert_eq!(doc.full_text(), "uno dos");
        assert!(!doc.undo());

        doc.set_selection_utf16(0, 3, 0, 7);
        doc.set_composing_text("a");
        doc.set_composing_text("");
        assert_eq!(doc.full_text(), "uno");
        assert!(doc.undo());
        assert_eq!(doc.full_text(), "uno dos");
    }

    #[test]
    fn a_keyboard_word_reaches_every_cursor_when_committed() {
        let mut doc = Document::from_str(1, "a\nb\n");
        doc.click_at(0, 1, 4, false, false, 1);
        doc.click_at(1, 1, 4, false, true, 1);
        doc.set_composing_text("x");
        doc.insert_text("xy", 100);
        assert_eq!(doc.full_text(), "axy\nbxy\n");
        assert!(doc.undo());
        assert_eq!(doc.full_text(), "a\nb\n");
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

    #[test]
    fn phase5_vscode_editing_primitives_and_pending_edits_work() {
        let mut doc = Document::from_str(1, "  one\n  two\nthree\n");
        let _ = doc.take_pending_edits();

        // Insert line below & above preserving indentation
        doc.click_at(0, 3, 4, false, false, 1);
        doc.insert_line_relative(false, 100);
        doc.insert_text("mid", 101);
        assert_eq!(doc.line_text(1).as_deref(), Some("  mid"));
        assert!(!doc.take_pending_edits().is_empty());

        doc.click_at(1, 3, 4, false, false, 1);
        doc.insert_line_relative(true, 110);
        doc.insert_text("top", 111);
        assert_eq!(doc.line_text(1).as_deref(), Some("  top"));

        // Duplicate line down / up
        doc.click_at(0, 2, 4, false, false, 1);
        doc.duplicate_lines(false, 120);
        assert_eq!(doc.line_text(0).as_deref(), Some("  one"));
        assert_eq!(doc.line_text(1).as_deref(), Some("  one"));

        doc.duplicate_lines(true, 130);
        assert_eq!(doc.line_text(2).as_deref(), Some("  one"));

        // Strict indent & outdent mid-line
        doc.click_at(0, 4, 4, false, false, 1);
        let two = indentation::Indentation { tab_size: 2, insert_spaces: true };
        doc.shift_lines(1, two, 140);
        assert_eq!(doc.line_text(0).as_deref(), Some("    one"));
        doc.shift_lines(-1, two, 150);
        assert_eq!(doc.line_text(0).as_deref(), Some("  one"));

        // Delete line
        doc.delete_lines(160);
        assert_ne!(doc.line_count(), 0);
        assert!(doc.undo());
        assert_eq!(doc.line_text(0).as_deref(), Some("  one"));

        // Cut whole line when selection is empty
        doc.click_at(0, 3, 4, false, false, 1);
        let cut = doc.cut_or_delete_lines(170);
        assert_eq!(cut, "  one\n");

        // Select current line & repeat to extend
        let mut sel_doc = Document::from_str(2, "alpha\nbeta\ngamma");
        sel_doc.click_at(0, 2, 4, false, false, 1);
        sel_doc.select_current_line();
        assert_eq!(sel_doc.selected_text(), "alpha\n");
        sel_doc.select_current_line();
        assert_eq!(sel_doc.selected_text(), "alpha\nbeta\n");

        // Select all occurrences (Ctrl+Shift+L)
        let mut occ_doc = Document::from_str(3, "let val = 1; val + val;");
        occ_doc.click_at(0, 5, 4, false, false, 1);
        occ_doc.select_all_occurrences();
        assert_eq!(occ_doc.selections().ranges.len(), 3);
        occ_doc.insert_text("num", 200);
        assert_eq!(occ_doc.full_text(), "let num = 1; num + num;");

        // Add cursor above/below (Ctrl+Alt+Up/Down)
        let mut mc_doc = Document::from_str(4, "aaa\nbbb\nccc\n");
        mc_doc.click_at(1, 1, 4, false, false, 1);
        mc_doc.add_cursor_vertical(-1, 4);
        mc_doc.add_cursor_vertical(1, 4);
        assert_eq!(mc_doc.selections().ranges.len(), 3);
        mc_doc.insert_text("X", 210);
        assert_eq!(mc_doc.full_text(), "aXaa\nbXbb\ncXcc\n");

        // Matching brackets (Ctrl+Shift+\)
        let mut br_doc = Document::from_str(5, "fn f(a: [u8; 2]) { a }");
        br_doc.click_at(0, 4, 4, false, false, 1); // on '(' at col 4
        let pair = br_doc.find_matching_bracket().unwrap();
        assert_eq!(pair.0, (0, 4));
        assert_eq!(pair.1, (0, 15)); // matching ')' at col 15
        assert!(br_doc.jump_to_matching_bracket());
        assert_eq!(br_doc.primary_cursor_position(4).1, 15);
    }

    #[test]
    fn bracket_matching_survives_multibyte_characters() {
        let text = "f(\"ñandú 🦀\") // á\n(ñ)\n🦀";
        let mut doc = Document::from_str(9, text);
        for (line, content) in text.lines().enumerate() {
            for col in 0..=content.chars().count() as u32 + 1 {
                doc.click_at(line as u32, col, 4, false, false, 1);
                let _ = doc.find_matching_bracket();
            }
        }
        doc.click_at(1, 0, 4, false, false, 1);
        assert_eq!(doc.find_matching_bracket(), Some(((1, 0), (1, 2))));
    }
}
