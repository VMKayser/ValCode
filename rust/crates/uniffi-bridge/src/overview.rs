//! El borde derecho del editor: las marcas de la barra de desplazamiento, y dónde empieza el minimapa.
//!
//! Las marcas resumen el documento entero, así que solo se cuentan y se mandan cuando cambian.

use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::ops::Range;

use core_buffer::wrap::RowLayout;
use core_lsp::LspDiagnostic;
use core_syntax::theme::faded;

use crate::occurrences::Use;
use crate::{EngineState, FindQueryDto, OpenDocumentEntry};

/// Los carriles de la barra, como los numera VS Code: se pueden sumar.
const LEFT: u8 = 1;
const CENTER: u8 = 2;
const RIGHT: u8 = 4;
const FULL: u8 = 7;

/// Los cursores van por encima de todo.
const CURSORS: u8 = 8;

#[derive(Debug, Clone, uniffi::Record)]
pub struct OverviewQuery {
    /// El alto de la vista, que es el de la barra.
    pub height_px: u32,
    pub line_height_px: f32,
    /// Lo que ocupa la marca más pequeña.
    pub min_mark_px: u32,
    /// Las marcas que ya se tienen; si son las mismas, no se mandan.
    pub known_marks: u64,
    /// El alto de una fila del minimapa; 0 si no se enseña.
    pub minimap_row_px: f32,
}

/// Una marca de la barra, en píxeles desde arriba.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OverviewMarkDto {
    /// 1 izquierda, 2 centro y 4 derecha, o la suma de varios.
    pub lanes: u8,
    pub top: u32,
    pub bottom: u32,
    pub argb: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct OverviewDto {
    pub marks_id: u64,
    /// `None` si son las que ya se tenían. Las últimas van encima.
    pub marks: Option<Vec<OverviewMarkDto>>,
    /// La fila del documento que hay arriba del todo en el minimapa.
    pub minimap_first_row: u32,
    /// Sus filas, como las deja [`EngineState::minimap`].
    pub minimap: Vec<u8>,
    /// Tiene colores de antes del último cambio: conviene pedirlo otra vez cuando se deje de escribir.
    pub is_minimap_stale: bool,
}

/// Lo que hay que saber del documento además de sus líneas.
pub(crate) struct OverviewSources<'a> {
    pub(crate) layout: &'a RowLayout<'a>,
    pub(crate) find: Option<&'a FindQueryDto>,
    pub(crate) diagnostics: &'a [LspDiagnostic],
    /// Las líneas de los dos paréntesis que se resaltan.
    pub(crate) brackets: [Option<u32>; 2],
}

/// Las marcas de un mismo color y carril. Las de más `level` van encima.
struct Group {
    level: u8,
    lanes: u8,
    argb: u32,
    lines: Vec<Range<usize>>,
    /// Los cursores son una raya, tres veces más fina que las demás.
    is_thin: bool,
}

impl OverviewQuery {
    fn visible_rows(&self) -> f32 {
        self.height_px as f32 / self.line_height_px.max(1.0)
    }

    /// Las filas que se pueden recorrer: la última llega hasta media pantalla.
    fn content_rows(&self, total_rows: u32) -> f32 {
        let visible = self.visible_rows();
        (total_rows as f32 + visible / 2.0).max(visible)
    }

    /// La fila de arriba del minimapa. Si no cabe entero se desplaza a la vez que el texto, más despacio.
    pub(crate) fn minimap_first_row(&self, first_row: u32, total_rows: u32) -> u32 {
        let visible = self.visible_rows();
        let last_scroll = self.content_rows(total_rows) - visible;
        if last_scroll <= 0.0 {
            return 0;
        }
        let last_top = (self.height_px as f32 / self.minimap_row_px - visible).clamp(0.0, last_scroll);
        (first_row as f32 * (1.0 - last_top / last_scroll)) as u32
    }

    pub(crate) fn minimap_rows(&self) -> u32 {
        if self.minimap_row_px > 0.0 { (self.height_px as f32 / self.minimap_row_px).ceil() as u32 + 1 } else { 0 }
    }

    fn place(&self, groups: Vec<Group>, layout: &RowLayout) -> Vec<OverviewMarkDto> {
        let scale = self.height_px as f32 / self.content_rows(layout.total_rows());
        let height = self.height_px as f32;
        let mut marks: Vec<OverviewMarkDto> = Vec::new();
        for Group { lanes, argb, mut lines, is_thin, .. } in groups {
            let half = self.min_mark_px as f32 / if is_thin { 6.0 } else { 2.0 };
            lines.sort_unstable_by_key(|lines| lines.start);
            // Las líneas seguidas son una sola marca.
            lines.dedup_by(|next, last| {
                let is_next = next.start <= last.end;
                if is_next {
                    last.end = last.end.max(next.end);
                }
                is_next
            });
            let own = marks.len();
            for lines in lines {
                let mut top = layout.row_of_line(lines.start) as f32 * scale;
                let mut bottom = layout.row_of_line(lines.end) as f32 * scale;
                if is_thin || bottom - top < half * 2.0 {
                    let middle = ((top + bottom) / 2.0).min(height - half).max(half);
                    (top, bottom) = (middle - half, middle + half);
                }
                let (top, bottom) = (top.round() as u32, (bottom.round() as u32).min(self.height_px));
                match marks[own..].last_mut() {
                    Some(last) if top <= last.bottom => last.bottom = last.bottom.max(bottom),
                    _ => marks.push(OverviewMarkDto { lanes, top, bottom, argb }),
                }
            }
        }
        marks
    }
}

impl EngineState {
    /// Las marcas y su número; `None` si son las que ya se tenían.
    pub(crate) fn overview_marks(&self, entry: &OpenDocumentEntry, query: &OverviewQuery, sources: &OverviewSources) -> (u64, Option<Vec<OverviewMarkDto>>) {
        let id = self.marks_id(entry, query, sources);
        (id, (id != query.known_marks).then(|| query.place(self.mark_groups(entry, sources), sources.layout)))
    }

    /// Cambia con cualquier cosa que cambie las marcas.
    fn marks_id(&self, entry: &OpenDocumentEntry, query: &OverviewQuery, sources: &OverviewSources) -> u64 {
        let mut id = DefaultHasher::new();
        (entry.doc.id(), entry.doc.version(), entry.marks_stamp, sources.layout.total_rows()).hash(&mut id);
        (query.height_px, query.line_height_px.to_bits(), query.min_mark_px).hash(&mut id);
        (self.shown_occurrences(entry).len(), self.ruler_twins(entry, sources).count()).hash(&mut id);
        (&self.active_theme.name, self.active_theme.is_dark, sources.brackets).hash(&mut id);
        if let Some(find) = sources.find {
            (&find.text, find.case_sensitive, find.whole_word, find.regex).hash(&mut id);
        }
        for sel in &entry.doc.selections().ranges {
            sel.head.0.hash(&mut id);
        }
        for found in sources.diagnostics {
            (found.line, found.end_line, found.severity).hash(&mut id);
        }
        // El 0 es «todavía ninguna».
        id.finish().max(1)
    }

    /// Las de lo elegido solo salen aquí si no están ya las del nombre bajo el cursor.
    fn ruler_twins<'a>(&self, entry: &'a OpenDocumentEntry, sources: &OverviewSources) -> impl Iterator<Item = Range<usize>> + 'a {
        let is_wanted = !self.wants_occurrences(entry);
        self.twins_of_selection(entry, sources.find.is_some()).filter(move |_| is_wanted)
    }

    fn mark_groups(&self, entry: &OpenDocumentEntry, sources: &OverviewSources) -> Vec<Group> {
        let mut groups = Vec::new();
        let mut add = |level: u8, lanes: u8, argb: u32, lines: Vec<Range<usize>>| {
            if argb >> 24 != 0 && !lines.is_empty() {
                groups.push(Group { level, lanes, argb, lines, is_thin: level == CURSORS });
            }
        };
        let line = |line: u32| line as usize..line as usize + 1;

        for (marker, color) in [(1, "added"), (2, "modified"), (3, "deleted")] {
            let lines = entry.git_markers.iter().filter(|(_, kind)| **kind == marker).map(|(at, _)| line(*at));
            add(0, LEFT, self.theme_color(&format!("editorOverviewRuler.{color}Foreground")), lines.collect());
        }
        let rope = entry.doc.rope();
        for kind in [Use::Text, Use::Read, Use::Write] {
            let places = self.shown_occurrences(entry).iter().filter(|(_, of)| *of == kind);
            let color = self.theme_color(&format!("editorOverviewRuler.wordHighlight{}Foreground", kind.color()));
            add(1, CENTER, color, places.map(|(place, _)| rope.byte_to_line(place.start)..rope.byte_to_line(place.end) + 1).collect());
        }
        let twins = self.ruler_twins(entry, sources).map(|twin| line(rope.byte_to_line(twin.start) as u32));
        add(1, CENTER, self.theme_color("editorOverviewRuler.selectionHighlightForeground"), twins.collect());
        if sources.find.is_some() {
            let matches = entry.doc.find_matches().iter().map(|(start, end)| rope.byte_to_line(*start)..rope.byte_to_line(*end) + 1);
            add(1, CENTER, self.theme_color("editorOverviewRuler.findMatchForeground"), matches.collect());
        }
        let conflicts = entry.doc.conflicts();
        let current = conflicts.iter().map(|conflict| conflict.start..conflict.current().end);
        add(2, FULL, self.theme_color("editorOverviewRuler.currentContentForeground"), current.collect());
        let incoming = conflicts.iter().map(|conflict| conflict.incoming().start..conflict.end + 1);
        add(2, FULL, self.theme_color("editorOverviewRuler.incomingContentForeground"), incoming.collect());
        for (lanes, argb, lines) in self.ruler_decorations(entry) {
            add(3, lanes, argb, lines);
        }
        let brackets = sources.brackets.into_iter().flatten().map(line);
        add(4, CENTER, self.theme_color("editorOverviewRuler.bracketMatchForeground"), brackets.collect());
        for (level, severity, color) in [(5, 3, "info"), (6, 2, "warning"), (7, 1, "error")] {
            let found = sources.diagnostics.iter().filter(|found| found.severity == severity);
            let lines = found.map(|found| found.line as usize..found.end_line.max(found.line) as usize + 1);
            add(level, RIGHT, self.theme_color(&format!("editorOverviewRuler.{color}Foreground")), lines.collect());
        }
        let heads = entry.doc.selections().ranges.iter().map(|sel| rope.byte_to_line(sel.head.0)).map(|at| at..at + 1);
        add(CURSORS, FULL, faded(self.theme_color("editorCursor.foreground"), 0.7), heads.collect());
        groups.sort_by_key(|group| group.level);
        groups
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::{EditorAction, ValCodeEngine, ViewportFrame, ViewportQuery};

    /// Una vista de `height_px`, con filas de 10 píxeles en el texto y de 2 en el minimapa.
    pub(crate) fn whole_overview(height_px: u32) -> OverviewQuery {
        OverviewQuery { height_px, line_height_px: 10.0, min_mark_px: 6, known_marks: 0, minimap_row_px: 2.0 }
    }

    pub(crate) fn shown(engine: &ValCodeEngine, doc_id: u64, first_row: u32, overview: OverviewQuery) -> ViewportFrame {
        let query = ViewportQuery { doc_id, first_row, visible_rows: 20, first_visual_col: 0, max_visual_cols: 80, wrap_cols: 0, overview: Some(overview), find: None };
        engine.get_viewport_frame(query).unwrap()
    }

    fn marks(frame: &ViewportFrame) -> Vec<(u8, u32, u32)> {
        frame.overview.as_ref().unwrap().marks.as_ref().unwrap().iter().map(|mark| (mark.lanes, mark.top, mark.bottom)).collect()
    }

    #[test]
    fn each_kind_of_mark_goes_to_its_lane_and_neighbours_become_one() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "x\n".repeat(150), None).unwrap().doc_id;
        {
            let mut guard = engine.state.lock().unwrap();
            let entry = guard.docs.get_mut(&doc).unwrap();
            entry.git_markers = (40..60).map(|line| (line, 1)).chain([(100, 3)]).collect();
        }
        // 151 líneas y media pantalla más, de 100 filas: 201 filas en 1005 píxeles, a 5 por fila.
        let frame = shown(&engine, doc, 0, OverviewQuery { height_px: 1005, line_height_px: 10.05, ..whole_overview(0) });
        assert_eq!(marks(&frame), [(LEFT, 200, 300), (LEFT, 500, 506), (FULL, 2, 4)]);
    }

    #[test]
    fn the_name_under_the_cursor_is_marked_once_it_arrives() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "x\n".repeat(50) + "nombre\n" + &"x\n".repeat(99) + "nombre", None).unwrap().doc_id;
        let twice = EditorAction::ClickAt { line: 50, visual_col: 1, extend: false, add_cursor: false, click_count: 2 };
        engine.apply_action(doc, twice).unwrap();
        let before = shown(&engine, doc, 0, whole_overview(1000)).overview.unwrap().marks_id;
        assert!(engine.fetch_occurrences(doc) && engine.show_occurrences(doc));
        let frame = shown(&engine, doc, 0, OverviewQuery { known_marks: before, ..whole_overview(1000) });
        assert_eq!(marks(&frame).iter().filter(|(lanes, ..)| *lanes == CENTER).count(), 2);
        // Sin ellas, las del texto elegido, que no cuentan el propio.
        let off = crate::settings_page::SettingValueDto::Text { value: "off".into() };
        engine.change_setting("editor.occurrencesHighlight".into(), Some(off), false).unwrap();
        let frame = shown(&engine, doc, 0, whole_overview(1000));
        assert_eq!(marks(&frame).iter().filter(|(lanes, ..)| *lanes == CENTER).count(), 1);
    }

    #[test]
    fn the_same_marks_are_not_sent_twice() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "x\n".repeat(150), None).unwrap().doc_id;
        let first = shown(&engine, doc, 0, whole_overview(1000)).overview.unwrap();
        let known = OverviewQuery { known_marks: first.marks_id, ..whole_overview(1000) };
        let again = shown(&engine, doc, 50, known.clone()).overview.unwrap();
        assert!(first.marks.is_some() && again.marks.is_none());
        let down = EditorAction::ClickAt { line: 90, visual_col: 0, extend: false, add_cursor: false, click_count: 1 };
        engine.apply_action(doc, down).unwrap();
        assert!(shown(&engine, doc, 50, known).overview.unwrap().marks.is_some());
    }

    #[test]
    fn a_long_file_scrolls_its_minimap_from_the_first_row_to_the_last() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "x\n".repeat(4_999), None).unwrap().doc_id;
        // Se ven 100 filas; en el minimapa caben 500.
        let at = |row: u32| shown(&engine, doc, row, whole_overview(1000)).overview.unwrap();
        assert_eq!((at(0).minimap_first_row, whole_overview(1000).minimap_rows()), (0, 501));
        // Al final, el control queda abajo del todo: sus 100 filas son las últimas que caben.
        assert_eq!(at(4_950).minimap_first_row, 4_950 - 400);
        let middle = at(2_475).minimap_first_row;
        assert!((2_200..2_300).contains(&middle), "{middle}");
    }
}
