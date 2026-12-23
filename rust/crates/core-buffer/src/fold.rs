//! Plegado: bloques cuyas líneas se esconden debajo de la primera.
//!
//! Los bloques se deducen de la sangría, igual que VS Code cuando el lenguaje no dice otra cosa: así
//! valen para cualquier archivo, tenga o no árbol sintáctico.

use std::ops::Range;

use ropey::{Rope, RopeSlice};

use crate::BufferEdit;

/// Un bloque: la línea que se queda a la vista y la última que se esconde.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub struct Fold {
    pub header: usize,
    pub last: usize,
}

impl Fold {
    fn hides(&self, line: usize) -> bool {
        self.header < line && line <= self.last
    }
}

/// Celdas de sangría de una línea; `None` si está en blanco.
fn indent_of(line: RopeSlice<'_>, tab_size: u32) -> Option<u32> {
    let tab = tab_size.max(1);
    let mut cells = 0;
    for c in line.chars() {
        match c {
            ' ' => cells += 1,
            '\t' => cells += tab - cells % tab,
            '\r' | '\n' => return None,
            _ => return Some(cells),
        }
    }
    None
}

/// Las líneas en blanco justo antes de un cierre (`}`, `</div>`) son del bloque; las demás separan.
fn closes_block(line: RopeSlice<'_>) -> bool {
    let mut text = line.chars().skip_while(|c| c.is_whitespace());
    match text.next() {
        Some('}' | ']' | ')') => true,
        Some('<') => text.next() == Some('/'),
        _ => false,
    }
}

pub(crate) fn is_foldable(rope: &Rope, header: usize, tab_size: u32) -> bool {
    let Some(indent) = indent_of(rope.line(header), tab_size) else { return false };
    let next = rope.lines_at(header + 1).find_map(|line| indent_of(line, tab_size));
    next.is_some_and(|next| next > indent)
}

pub(crate) fn block_at(rope: &Rope, header: usize, tab_size: u32) -> Option<Fold> {
    let indent = indent_of(rope.line(header), tab_size)?;
    let mut last = header;
    for (line, text) in rope.lines_at(header + 1).enumerate().map(|(i, text)| (header + 1 + i, text)) {
        match indent_of(text, tab_size) {
            None => {}
            Some(deeper) if deeper > indent => last = line,
            Some(_) => {
                if last > header && closes_block(text) {
                    last = line - 1;
                }
                break;
            }
        }
    }
    (last > header).then_some(Fold { header, last })
}

/// Todos los bloques del documento, por orden de su primera línea.
pub(crate) fn all_blocks(rope: &Rope, tab_size: u32) -> Vec<Fold> {
    let mut blocks = Vec::new();
    let mut open: Vec<(usize, u32)> = Vec::new();
    let mut last_text = 0;
    for (line, text) in rope.lines().enumerate() {
        let Some(indent) = indent_of(text, tab_size) else { continue };
        while let Some(&(header, _)) = open.last().filter(|(_, header_indent)| *header_indent >= indent) {
            open.pop();
            if last_text > header {
                blocks.push(Fold { header, last: if closes_block(text) { line - 1 } else { last_text } });
            }
        }
        open.push((line, indent));
        last_text = line;
    }
    blocks.extend(open.into_iter().filter(|(h, _)| last_text > *h).map(|(header, _)| Fold { header, last: last_text }));
    blocks.sort_unstable_by_key(|b| b.header);
    blocks
}

/// El bloque sin plegar más pequeño que contiene `line`, o que empieza en ella.
pub(crate) fn innermost_open_block(rope: &Rope, line: usize, tab_size: u32, folds: &FoldSet) -> Option<Fold> {
    let is_open = |block: &Fold| !folds.is_folded(block.header);
    if let Some(block) = block_at(rope, line, tab_size).filter(is_open) {
        return Some(block);
    }
    let mut indent = indent_of(rope.line(line), tab_size).unwrap_or(u32::MAX);
    for header in (0..line).rev() {
        let Some(outer) = indent_of(rope.line(header), tab_size).filter(|outer| *outer < indent) else { continue };
        indent = outer;
        if let Some(block) = block_at(rope, header, tab_size).filter(|b| b.hides(line) && is_open(b)) {
            return Some(block);
        }
    }
    None
}

/// Los bloques plegados de un documento.
#[derive(Clone, Debug, Default)]
pub(crate) struct FoldSet {
    /// Por orden de `header`, sin repetir.
    folds: Vec<Fold>,
    /// Líneas que no se ven: los tramos de `folds` unidos, en orden y sin tocarse.
    hidden: Vec<Range<usize>>,
}

impl FoldSet {
    pub fn is_empty(&self) -> bool {
        self.folds.is_empty()
    }

    pub fn hidden(&self) -> &[Range<usize>] {
        &self.hidden
    }

    pub fn is_folded(&self, header: usize) -> bool {
        self.folds.binary_search_by_key(&header, |f| f.header).is_ok()
    }

    /// El tramo escondido que contiene `line`.
    pub fn hidden_around(&self, line: usize) -> Option<&Range<usize>> {
        let idx = self.hidden.partition_point(|r| r.end <= line);
        self.hidden.get(idx).filter(|r| r.start <= line)
    }

    pub fn set(&mut self, folds: Vec<Fold>) {
        self.folds = folds;
        self.folds.sort_by_key(|f| f.header);
        self.folds.dedup_by_key(|f| f.header);
        self.hidden.clear();
        for fold in &self.folds {
            let (start, end) = (fold.header + 1, fold.last + 1);
            match self.hidden.last_mut() {
                Some(prev) if start <= prev.end => prev.end = prev.end.max(end),
                _ => self.hidden.push(start..end),
            }
        }
    }

    pub fn add(&mut self, fold: Fold) {
        let mut folds = std::mem::take(&mut self.folds);
        folds.push(fold);
        self.set(folds);
    }

    /// Despliega los bloques que cumplen `unfold`. Devuelve si había alguno.
    pub fn remove(&mut self, unfold: impl Fn(&Fold) -> bool) -> bool {
        let kept: Vec<Fold> = self.folds.iter().copied().filter(|f| !unfold(f)).collect();
        let changed = kept.len() != self.folds.len();
        if changed {
            self.set(kept);
        }
        changed
    }

    /// Despliega lo que haga falta para que `line` se vea.
    pub fn reveal(&mut self, line: usize) -> bool {
        self.hidden_around(line).is_some() && self.remove(|f| f.hides(line))
    }

    /// Mueve los bloques con el texto. Devuelve si cambió algo.
    pub fn apply_edit(&mut self, edit: &BufferEdit) -> bool {
        let moved: Vec<Fold> = self.folds.iter().filter_map(|f| moved_by(*f, edit)).collect();
        let changed = moved != self.folds;
        if changed {
            self.set(moved);
        }
        changed
    }
}

/// Dónde queda `fold` tras `edit`; `None` si el cambio lo rompe y es mejor desplegarlo.
fn moved_by(fold: Fold, edit: &BufferEdit) -> Option<Fold> {
    let (start, old_end, new_end) = (edit.start_point.row, edit.old_end_point.row, edit.new_end_point.row);
    let shift = |line: usize| line + new_end - old_end;
    let at_line_start = edit.start_point.col_byte == 0;
    if start > fold.last {
        Some(fold)
    } else if old_end < fold.header || (old_end == fold.header && (start < old_end || at_line_start)) {
        // Lo que había desde el final del cambio, cabecera incluida, ahora está en otra línea.
        Some(Fold { header: shift(fold.header), last: shift(fold.last) })
    } else if start >= fold.header && old_end <= fold.last && !(start == fold.header && at_line_start) {
        Some(Fold { last: shift(fold.last), ..fold }).filter(|f| f.last > f.header)
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::wrap::RowMetrics;
    use crate::{Document, MoveDirection};

    const ROWS: RowMetrics = RowMetrics { tab_size: 4, wrap_cols: 0 };

    const CODE: &str = "\
fn a() {
    if x {
        y();

    }
}

// fin
class B:
    def c():
        pass

    d = 1

e";

    /// Lo que se ve en pantalla, fila a fila.
    fn visible(doc: &mut Document) -> Vec<String> {
        doc.prepare_rows(ROWS);
        let layout = doc.rows(ROWS);
        (0..layout.total_rows()).map(|r| doc.line_text(layout.line_at_row(r).0).unwrap()).collect()
    }

    fn cursor(doc: &Document) -> (u32, u32) {
        let (line, col, _) = doc.primary_cursor_position(4);
        (line, col)
    }

    #[test]
    fn blocks_follow_the_indentation() {
        let rope = Rope::from_str(CODE);
        let blocks = all_blocks(&rope, 4);
        let ranges: Vec<_> = blocks.iter().map(|b| (b.header, b.last)).collect();
        // El blanco antes de «}» es del bloque; el que va antes de otra definición lo separa.
        assert_eq!(ranges, [(0, 4), (1, 3), (8, 12), (9, 10)]);
        for line in 0..rope.len_lines() {
            let expected = blocks.iter().copied().find(|b| b.header == line);
            assert_eq!(block_at(&rope, line, 4), expected, "línea {line}");
            assert_eq!(is_foldable(&rope, line, 4), expected.is_some(), "línea {line}");
        }
    }

    #[test]
    fn folding_hides_the_block_and_moves_the_cursor_out() {
        let mut doc = Document::from_str(1, CODE);
        doc.jump_to_utf16(2, 5);
        doc.toggle_fold(1, 4);
        assert_eq!(visible(&mut doc)[..4], ["fn a() {", "    if x {", "    }", "}"]);
        assert_eq!(cursor(&doc), (1, 10));
        // Las flechas pasan por encima de lo escondido en los dos sentidos.
        doc.move_cursors(MoveDirection::Right, false, false, ROWS);
        assert_eq!(cursor(&doc), (4, 0));
        doc.move_cursors(MoveDirection::Left, false, false, ROWS);
        assert_eq!(cursor(&doc), (1, 10));
        doc.move_cursors(MoveDirection::Down, false, false, ROWS);
        assert_eq!(cursor(&doc).0, 4);
        assert!(doc.is_folded(1));
        doc.toggle_fold(1, 4);
        assert_eq!(visible(&mut doc).len(), 15);
    }

    #[test]
    fn going_to_a_hidden_line_unfolds_it() {
        let mut doc = Document::from_str(1, CODE);
        doc.fold_all(4);
        assert_eq!(visible(&mut doc), ["fn a() {", "}", "", "// fin", "class B:", "", "e"]);
        doc.jump_to_utf16(10, 0);
        // Se abren los dos bloques que la esconden y ninguno más.
        assert_eq!(visible(&mut doc)[4..], ["class B:", "    def c():", "        pass", "", "    d = 1", "", "e"]);
        assert!(doc.is_folded(0));
        doc.unfold_all();
        assert_eq!(visible(&mut doc).len(), 15);
    }

    #[test]
    fn folding_from_inside_closes_the_nearest_open_block() {
        let mut doc = Document::from_str(1, CODE);
        doc.jump_to_utf16(2, 0);
        doc.fold_at_cursors(4);
        assert!(doc.is_folded(1) && !doc.is_folded(0));
        doc.fold_at_cursors(4);
        assert!(doc.is_folded(0));
        assert_eq!(cursor(&doc).0, 0);
        doc.unfold_at_cursors();
        assert!(doc.is_folded(1) && !doc.is_folded(0));
    }

    #[test]
    fn folds_travel_with_the_text() {
        let mut doc = Document::from_str(1, CODE);
        doc.toggle_fold(8, 4);
        doc.jump_to_utf16(0, 0);
        doc.insert_text("uno\ndos\n", 0);
        assert!(doc.is_folded(10));
        assert_eq!(visible(&mut doc)[10..], ["class B:", "", "e"]);
        // Escribir en la cabecera no la despliega.
        doc.jump_to_utf16(10, 7);
        doc.insert_text("(X)", 1);
        assert_eq!(visible(&mut doc)[10..], ["class B(X):", "", "e"]);
        doc.undo();
        doc.undo();
        assert_eq!(visible(&mut doc)[8..], ["class B:", "", "e"]);
        // Borrar la cabecera deja a la vista lo que escondía.
        doc.jump_to_utf16(8, 0);
        doc.delete_lines(2);
        assert_eq!(visible(&mut doc)[8..], ["    def c():", "        pass", "", "    d = 1", "", "e"]);
    }

    #[test]
    fn hidden_lines_and_wrapped_lines_live_together() {
        let mut doc = Document::from_str(1, "a:\n    b\nuna línea bastante larga\nc:\n    d");
        let metrics = RowMetrics { tab_size: 4, wrap_cols: 12 };
        doc.toggle_fold(0, 4);
        doc.toggle_fold(3, 4);
        doc.prepare_rows(metrics);
        let layout = doc.rows(metrics);
        let lines: Vec<_> = (0..layout.total_rows()).map(|r| layout.line_at_row(r)).collect();
        assert_eq!(lines, [(0, 0), (2, 0), (2, 1), (2, 2), (3, 0)]);
        assert_eq!(layout.visible_runs(0..5).collect::<Vec<_>>(), [0..1, 2..4]);
        assert_eq!(layout.visible_runs(2..3).collect::<Vec<_>>(), [2..3]);
    }

    #[test]
    fn random_edits_never_hide_the_cursor_or_break_the_rows() {
        let mut doc = Document::from_str(1, &CODE.repeat(5));
        let mut seed = 11u32;
        let mut next = |max: u32| {
            seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
            (seed >> 16) % max
        };
        for step in 0..600 {
            let line = next(doc.line_count() as u32);
            match next(9) {
                0 => doc.toggle_fold(line, 4),
                1 => doc.fold_all(4),
                2 => doc.insert_text("\n", step),
                3 => doc.insert_text("x {\n    y\n}", step),
                4 => doc.delete_lines(step),
                5 => doc.backspace(step),
                6 => {
                    doc.undo();
                }
                7 => doc.jump_to_utf16(line as usize, next(9)),
                _ => doc.move_cursors(MoveDirection::Down, next(2) == 0, false, ROWS),
            }
            doc.prepare_rows(ROWS);
            let layout = doc.rows(ROWS);
            let shown: Vec<usize> = layout.visible_runs(0..doc.line_count()).flatten().collect();
            let by_row: Vec<usize> = (0..layout.total_rows()).map(|r| layout.line_at_row(r).0).collect();
            assert_eq!(by_row, shown, "paso {step}");
            assert!(shown.contains(&(cursor(&doc).0 as usize)), "paso {step}");
        }
    }
}
