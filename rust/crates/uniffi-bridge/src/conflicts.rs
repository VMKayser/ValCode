//! Los conflictos de Git en el editor: los colores de cada lado y la fila para elegir con cuál quedarse.

use std::ops::Range;

use core_buffer::{Conflict, ConflictSide, Document};
use core_l10n::t;

use crate::extension_host::decorations::{DecorationDto, Note, Painting};
use crate::{CellRect, EngineState, OpenDocumentEntry, ValCodeEngine, ValCodeError, VisibleRows};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConflictSideDto {
    /// Lo de la rama en la que se está.
    Current,
    /// Lo que se trae.
    Incoming,
    Both,
}

impl From<ConflictSideDto> for ConflictSide {
    fn from(side: ConflictSideDto) -> Self {
        match side {
            ConflictSideDto::Current => Self::Current,
            ConflictSideDto::Incoming => Self::Incoming,
            ConflictSideDto::Both => Self::Both,
        }
    }
}

/// Una fila encima de una línea con lo que se puede hacer ahí, como el CodeLens de VS Code.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LensRowDto {
    pub row: u32,
    /// La línea a la que se refiere, que es la de debajo.
    pub line: u32,
    /// Dónde empieza lo escrito.
    pub cell: u32,
    pub fg_argb: u32,
    pub items: Vec<LensItemDto>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LensItemDto {
    pub title: String,
    /// Para cuando la fila entera no cabe, como en un teléfono.
    pub short_title: String,
    pub action: LensActionDto,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LensActionDto {
    ResolveConflict { side: ConflictSideDto },
    CompareConflicts,
    /// Lo que ofrezca un CodeLens, con [`ValCodeEngine::run_code_lens`].
    Run { lens: u64 },
    /// Solo cuenta algo.
    Nothing,
}

fn choices() -> Vec<LensItemDto> {
    let item = |title: &str, short: &str, action| LensItemDto { title: title.to_owned(), short_title: short.to_owned(), action };
    let accept = |title: &str, short: &str, side| item(title, short, LensActionDto::ResolveConflict { side });
    vec![
        accept(t!("Aceptar cambio actual"), t!("Actual"), ConflictSideDto::Current),
        accept(t!("Aceptar cambio entrante"), t!("Entrante"), ConflictSideDto::Incoming),
        accept(t!("Aceptar ambos cambios"), t!("Ambos"), ConflictSideDto::Both),
        item(t!("Comparar cambios"), t!("Comparar"), LensActionDto::CompareConflicts),
    ]
}

#[uniffi::export]
impl ValCodeEngine {
    pub fn conflict_count(&self, doc_id: u64) -> Result<u32, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound { detail: doc_id.to_string() })?;
        Ok(entry.doc.conflicts().len() as u32)
    }

    /// Cuáles de estos archivos tienen aún conflictos en el disco, que es lo que Git prepara.
    pub fn files_with_conflicts(&self, paths: Vec<String>) -> Vec<String> {
        let has_conflicts = |path: &String| {
            self.read_text(path).is_ok_and(|text| !Document::from_str(0, &text).conflicts().is_empty())
        };
        paths.into_iter().filter(has_conflicts).collect()
    }
}

impl EngineState {
    /// La fila de opciones de cada conflicto que se ve.
    pub(crate) fn conflict_lenses(&self, entry: &OpenDocumentEntry, visible: &VisibleRows, rows: Range<u32>) -> Vec<LensRowDto> {
        let conflicts = entry.doc.conflicts();
        if conflicts.is_empty() {
            return Vec::new();
        }
        let shown = conflicts.iter().filter_map(|conflict| Some((conflict.start, visible.layout.row_above(conflict.start)?)));
        let fg_argb = self.theme_color("editorCodeLens.foreground");
        shown
            .filter(|(_, row)| rows.contains(row))
            .map(|(line, row)| LensRowDto { row, line: line as u32, cell: 0, fg_argb, items: choices() })
            .collect()
    }

    /// Los colores de VS Code: más fuertes en las líneas que ponen nombre a cada lado.
    pub(crate) fn paint_conflicts(&self, entry: &OpenDocumentEntry, visible: &VisibleRows, painting: &mut Painting) {
        let (Some(first), Some(last)) = (visible.lines.first(), visible.lines.last()) else { return };
        let is_shown = |conflict: &Conflict| conflict.start <= last.line && conflict.end >= first.line;
        for conflict in entry.doc.conflicts().into_iter().filter(is_shown) {
            let ancestor = conflict.ancestor().unwrap_or(0..0);
            for (lines, color) in [
                (conflict.start..conflict.start + 1, "merge.currentHeaderBackground"),
                (conflict.current(), "merge.currentContentBackground"),
                (ancestor.start..(ancestor.start + 1).min(ancestor.end), "merge.commonHeaderBackground"),
                (ancestor.start + 1..ancestor.end, "merge.commonContentBackground"),
                (conflict.incoming(), "merge.incomingContentBackground"),
                (conflict.end..conflict.end + 1, "merge.incomingHeaderBackground"),
            ] {
                let is_header = color.contains("Header");
                self.paint_lines(visible, lines, color, is_header, painting);
            }
            for (line, text) in [(conflict.start, t!("(Cambio actual)")), (conflict.end, t!("(Cambio entrante)"))] {
                let Some(vl) = visible.line(line) else { continue };
                let row = vl.rows.starts.len() - 1;
                if vl.shown.contains(&row) {
                    let note = Note {
                        text: text.to_owned(),
                        gap: 1,
                        gap_after: 0,
                        fg_argb: self.theme_color("descriptionForeground"),
                        background_argb: 0,
                        style_flags: 0,
                    };
                    painting.write(entry, visible, vl, row, &note);
                }
            }
        }
    }

    fn paint_lines(&self, visible: &VisibleRows, lines: Range<usize>, color: &str, is_header: bool, painting: &mut Painting) {
        let border = self.active_theme.by_name.get("merge.border").copied().filter(|_| is_header);
        let from = visible.lines.partition_point(|vl| vl.line < lines.start);
        for vl in visible.lines[from..].iter().take_while(|vl| vl.line < lines.end) {
            let rows = vl.shown.clone().map(|row| vl.first_row + row as u32);
            painting.rects.extend(rows.map(|row| DecorationDto {
                rect: CellRect { row, start_cell: 0, end_cell: 0 },
                is_whole_line: true,
                background_argb: self.theme_color(color),
                border_argb: border.unwrap_or(0),
                border_sides: if border.is_some() { 1 | 4 } else { 0 },
            }));
        }
    }

    /// El color que el tema da a `name`, uno de los que siempre están resueltos.
    pub(crate) fn theme_color(&self, name: &str) -> u32 {
        self.active_theme.by_name.get(name).copied().unwrap_or(0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::compare::CompareSourceDto;
    use crate::tests::frame_with_wrap;
    use crate::EditorAction;

    const MERGED: &str = "uno\n<<<<<<< HEAD\nmío\n||||||| base\nviejo\n=======\nsuyo\n>>>>>>> otra\ndos\n";

    fn opened(engine: &ValCodeEngine) -> u64 {
        engine.open_scratch("a.txt".into(), MERGED.into(), None).unwrap().doc_id
    }

    #[test]
    fn a_conflict_shows_its_colors_its_sides_and_what_can_be_chosen() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = opened(&engine);
        for wrap in [0, 40] {
            let frame = frame_with_wrap(&engine, doc, 0, wrap);
            assert_eq!(frame.total_rows, frame.total_lines + 1);
            let lens = &frame.lenses[0];
            assert_eq!((frame.lenses.len(), lens.row, lens.line), (1, 1, 1));
            let titles: Vec<_> = lens.items.iter().map(|item| item.title.as_str()).collect();
            assert_eq!(titles, ["Aceptar cambio actual", "Aceptar cambio entrante", "Aceptar ambos cambios", "Comparar cambios"]);
            assert!(frame.lines.iter().all(|line| line.row != lens.row), "la fila es solo suya");

            // Todas las líneas menos la de en medio, y ninguna de fuera.
            let painted: Vec<u32> = frame.decorations.iter().map(|rect| rect.rect.row).collect();
            assert_eq!(painted, [2, 3, 4, 5, 7, 8]);
            assert!(frame.decorations.iter().all(|rect| rect.is_whole_line && rect.background_argb >> 24 != 0));
            let notes: Vec<_> = frame.line_notes.iter().map(|note| (note.row, note.cell, note.text.as_str())).collect();
            assert_eq!(notes, [(2, 13, "(Cambio actual)"), (8, 13, "(Cambio entrante)")]);
        }
    }

    #[test]
    fn touching_the_added_row_falls_on_the_line_below() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = opened(&engine);
        let line_at = |row| engine.text_position_at(doc, row, 3, 0).unwrap().line;
        assert_eq!([0, 1, 2, 3].map(line_at), [0, 1, 1, 2]);
        assert_eq!(engine.row_of_position(doc, 1, 0, 0).unwrap(), 2);
        // Si la fila queda arriba del todo, se ve; si queda justo encima, ya no.
        assert_eq!(frame_with_wrap(&engine, doc, 1, 0).lenses.len(), 1);
        let below = frame_with_wrap(&engine, doc, 2, 0);
        assert!(below.lenses.is_empty());
        assert_eq!((below.lines[0].row, below.lines[0].line_number), (2, 1));
    }

    #[test]
    fn choosing_a_side_takes_the_rest_away() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = opened(&engine);
        assert_eq!(engine.conflict_count(doc).unwrap(), 1);
        engine.apply_action(doc, EditorAction::ResolveConflict { line: Some(1), side: ConflictSideDto::Incoming, timestamp_ms: 0 }).unwrap();
        let frame = frame_with_wrap(&engine, doc, 0, 0);
        let text: Vec<_> = frame.lines.iter().map(|line| line.text.as_str()).collect();
        assert_eq!(text, ["uno", "suyo", "dos", ""]);
        assert!(frame.lenses.is_empty() && frame.decorations.is_empty() && frame.line_notes.is_empty());
        assert_eq!(engine.conflict_count(doc).unwrap(), 0);
        engine.apply_action(doc, EditorAction::Undo).unwrap();
        assert_eq!(frame_with_wrap(&engine, doc, 0, 0).lenses.len(), 1);
    }

    #[test]
    fn both_sides_are_compared_whole() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = opened(&engine);
        let found = engine.open_comparison(String::new(), CompareSourceDto::Conflicts { doc_id: doc }).unwrap();
        assert_eq!((found.left_title.as_str(), found.right_title.as_str()), ("a.txt (cambio actual)", "a.txt (cambio entrante)"));
        assert_eq!((found.added, found.removed, found.split_rows), (1, 1, 4));
    }

    #[test]
    fn a_comparison_that_shows_the_marks_does_not_lose_its_place() {
        let engine = ValCodeEngine::new().unwrap();
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.txt");
        std::fs::write(&path, MERGED).unwrap();
        let clean = dir.path().join("b.txt");
        std::fs::write(&clean, "=======\n").unwrap();
        let paths = [&path, &clean, &dir.path().join("no está")].map(|path| path.to_string_lossy().into_owned());
        assert_eq!(engine.files_with_conflicts(paths.to_vec()), paths[..1]);
        let doc_id = engine.open_file(path.to_string_lossy().into_owned()).unwrap().doc_id;
        engine.apply_action(doc_id, EditorAction::TypeText { text: "x".into(), timestamp_ms: 0 }).unwrap();
        let found = engine.open_comparison(String::new(), CompareSourceDto::Disk { doc_id }).unwrap();
        let rows = engine.compared_rows(found.id, 0, 50, false).unwrap().rows;
        let right: Vec<_> = rows.iter().filter_map(|row| row.right.as_ref()).map(|side| side.text.clone()).collect();
        assert_eq!(right.join("\n"), format!("x{MERGED}"));
    }
}
