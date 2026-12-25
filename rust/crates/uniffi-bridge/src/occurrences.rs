//! Lo que el editor resalta en el texto por su cuenta: lo que se busca, las demás apariciones de lo elegido
//! y las del nombre bajo el cursor.
//!
//! Estas últimas las sabe el servidor de lenguaje, que distingue dónde se cambia y no confunde dos nombres
//! iguales; sin él, vale la misma palabra. Se piden cuando el cursor descansa, fuera del hilo de la interfaz.

use std::ops::Range;

use core_buffer::encoding::{utf16_to_line_byte, Utf16Col};
use core_buffer::selection::is_word_char;
use core_lsp::LspHighlight;
use ropey::Rope;

use crate::extension_host::decorations::DecorationDto;
use crate::{ask_all, CellRect, EngineState, OpenDocumentEntry, ValCodeEngine, VisibleRows};

/// Más no se van a mirar.
const MAX_PLACES: usize = 10_000;
/// Un borde por los cuatro lados.
const ALL_SIDES: u8 = 15;

/// Para qué se usa el nombre ahí.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Use {
    /// Es la misma palabra, y no se sabe más.
    Text,
    Read,
    Write,
}

impl Use {
    /// Cómo se llama en los colores del tema.
    pub(crate) fn color(self) -> &'static str {
        match self {
            Use::Text => "Text",
            Use::Read => "",
            Use::Write => "Strong",
        }
    }
}

/// La palabra donde está el cursor, en ese texto.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Word {
    revision: u64,
    bytes: Range<usize>,
}

/// Unos sitios y el texto en el que valen, en orden.
struct Places {
    revision: u64,
    found: Vec<(Range<usize>, Use)>,
}

#[derive(Default)]
pub(crate) struct Occurrences {
    /// El texto que se vio la última vez.
    revision: Option<u64>,
    /// Dónde quedó el cursor al cambiar el texto. Hasta que no se mueva de ahí se está escribiendo, y
    /// resaltar lo que se escribe estorba.
    written_at: Option<(usize, usize)>,
    asked: Option<Word>,
    arrived: Option<Places>,
    shown: Option<Places>,
}

impl OpenDocumentEntry {
    /// Se llama con cada fotograma, para saber si el cursor se movió o se está escribiendo.
    pub(crate) fn follow_writing(&mut self) {
        let chosen = self.doc.selections().primary();
        let place = (chosen.start(), chosen.end());
        let now = self.doc.text_revision();
        let writing = &mut self.occurrences;
        if writing.revision.replace(now).is_some_and(|before| before != now) {
            writing.written_at = Some(place);
        } else if writing.written_at != Some(place) {
            writing.written_at = None;
        }
    }

    /// La que toca el cursor. Con algo elegido, la que lo contiene entero.
    fn word_at_cursor(&self) -> Option<Word> {
        let chosen = self.doc.selections().primary();
        let (line, start) = self.doc.byte_to_line_col(chosen.start());
        let (last_line, end) = self.doc.byte_to_line_col(chosen.end());
        let rope = self.doc.rope();
        let text = rope.line(line);
        if last_line != line {
            return None;
        }
        let (at, from) = (text.byte_to_char(start), rope.line_to_byte(line));
        let before = text.chars_at(at).reversed().take_while(|c| is_word_char(*c)).map(char::len_utf8).sum::<usize>();
        let after = text.chars_at(at).take_while(|c| is_word_char(*c)).map(char::len_utf8).sum::<usize>();
        let is_inside = before + after > 0 && end <= start + after;
        is_inside.then(|| Word { revision: self.doc.text_revision(), bytes: from + start - before..from + start + after })
    }
}

impl EngineState {
    /// Las del nombre bajo el cursor, si ya se saben. Ir de una a otra no las cambia.
    pub(crate) fn shown_occurrences<'a>(&self, entry: &'a OpenDocumentEntry) -> &'a [(Range<usize>, Use)] {
        let known = entry.occurrences.shown.as_ref().filter(|shown| shown.revision == entry.doc.text_revision());
        let Some((known, word)) = known.filter(|_| self.wants_occurrences(entry)).zip(entry.word_at_cursor()) else { return &[] };
        let is_one = known.found.iter().any(|(place, _)| place.start <= word.bytes.start && word.bytes.end <= place.end);
        if is_one { &known.found } else { &[] }
    }

    pub(crate) fn wants_occurrences(&self, entry: &OpenDocumentEntry) -> bool {
        self.settings.of(&entry.language_id).occurrences_highlight != "off"
    }

    /// Falta pedirlas, con [`ValCodeEngine::fetch_occurrences`].
    pub(crate) fn needs_occurrences(&self, entry: &OpenDocumentEntry) -> bool {
        self.wants_occurrences(entry)
            && entry.occurrences.written_at.is_none()
            && self.shown_occurrences(entry).is_empty()
            && entry.word_at_cursor().is_some_and(|word| entry.occurrences.asked.as_ref() != Some(&word))
    }

    /// Las demás apariciones del texto elegido, si no son lo mismo que ya enseña «Buscar».
    pub(crate) fn twins_of_selection<'a>(&self, entry: &'a OpenDocumentEntry, is_finding: bool) -> impl Iterator<Item = Range<usize>> + 'a {
        let is_wanted = self.settings.of(&entry.language_id).selection_highlight;
        let twins = if is_wanted && !(is_finding && entry.doc.is_finding_twins()) { entry.doc.twins() } else { &[] };
        let chosen = &entry.doc.selections().ranges;
        twins.iter().map(|(start, end)| *start..*end).filter(|twin| !chosen.iter().any(|sel| sel.start() < twin.end && twin.start < sel.end()))
    }

    /// Los recuadros de lo que hay en `bytes`, que son los de las líneas a la vista. Los últimos van encima.
    pub(crate) fn highlights(&self, entry: &OpenDocumentEntry, visible: &VisibleRows, bytes: Range<usize>, is_finding: bool) -> Vec<DecorationDto> {
        let mut painted = Vec::new();
        let mut paint = |place: Range<usize>, background_argb: u32, border_argb: u32| {
            let mut rects: Vec<CellRect> = Vec::new();
            visible.push_range(&entry.doc, place, &mut rects);
            painted.extend(rects.into_iter().map(|rect| DecorationDto {
                rect,
                is_whole_line: false,
                background_argb,
                border_argb,
                border_sides: if border_argb == 0 { 0 } else { ALL_SIDES },
            }));
        };
        let is_seen = |place: &Range<usize>| place.start < bytes.end && bytes.start < place.end;
        let colors = |name: &str| (self.theme_color(&format!("editor.{name}Background")), self.theme_color(&format!("editor.{name}Border")));

        let occurrences = self.shown_occurrences(entry);
        for kind in [Use::Text, Use::Read, Use::Write] {
            let mut seen = occurrences.iter().filter(|(place, of)| *of == kind && is_seen(place)).peekable();
            if seen.peek().is_some() {
                let (background, border) = colors(&format!("wordHighlight{}", kind.color()));
                seen.for_each(|(place, _)| paint(place.clone(), background, border));
            }
        }
        let mut twins = self.twins_of_selection(entry, is_finding).filter(is_seen).peekable();
        if twins.peek().is_some() {
            let (background, border) = colors("selectionHighlight");
            twins.for_each(|place| paint(place, background, border));
        }
        if is_finding {
            let chosen = entry.doc.selections().primary();
            let (other, current) = (colors("findMatchHighlight"), colors("findMatch"));
            let matches = entry.doc.find_matches();
            let first = matches.partition_point(|m| m.1 <= bytes.start);
            for &(start, end) in matches[first..].iter().take_while(|m| m.0 < bytes.end) {
                let (background, border) = if (start, end) == (chosen.start(), chosen.end()) { current } else { other };
                paint(start..end, background, border);
            }
        }
        painted
    }
}

/// La misma palabra entera, con sus mayúsculas.
fn same_words(rope: &Rope, word: &str) -> Vec<(Range<usize>, Use)> {
    let text = rope.to_string();
    let is_whole = |at: usize| !text[..at].ends_with(is_word_char) && !text[at + word.len()..].starts_with(is_word_char);
    let found = text.match_indices(word).map(|(at, _)| at).filter(|at| is_whole(*at));
    found.take(MAX_PLACES).map(|at| (at..at + word.len(), Use::Text)).collect()
}

/// Los sitios que dio un servidor, que cuenta en líneas y unidades UTF-16.
fn placed(rope: &Rope, found: &[LspHighlight]) -> Vec<(Range<usize>, Use)> {
    let byte_at = |line: u32, col: u32| {
        let line = line as usize;
        (line < rope.len_lines()).then(|| utf16_to_line_byte(rope.line(line), Utf16Col(col)).ok().map(|byte| rope.line_to_byte(line) + byte)).flatten()
    };
    let mut places: Vec<_> = found.iter().take(MAX_PLACES).filter_map(|place| {
        let bytes = byte_at(place.start_line, place.start_col_utf16)?..byte_at(place.end_line, place.end_col_utf16)?;
        let kind = match place.kind {
            2 => Use::Read,
            3 => Use::Write,
            _ => Use::Text,
        };
        (bytes.start < bytes.end).then_some((bytes, kind))
    }).collect();
    places.sort_by_key(|(bytes, _)| bytes.start);
    places
}

#[uniffi::export]
impl ValCodeEngine {
    /// Busca las apariciones del nombre bajo el cursor y espera a que contesten. Si devuelve que hay algo
    /// nuevo, se verá al llamar a [`Self::show_occurrences`].
    pub fn fetch_occurrences(&self, doc_id: u64) -> bool {
        let (word, rope, (line, col)) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(entry) = guard.docs.get(&doc_id) else { return false };
            let Some(word) = entry.word_at_cursor().filter(|_| guard.needs_occurrences(entry)) else { return false };
            let at = entry.doc.byte_to_line_col_utf16(entry.doc.selections().primary().head.0);
            let rope = entry.doc.rope().clone();
            // También si después falla: preguntar sin parar no lo arreglaría.
            if let Some(entry) = guard.docs.get_mut(&doc_id) {
                entry.occurrences.asked = Some(word.clone());
            }
            (word, rope, at)
        };
        let helpers = self.helpers(doc_id, "documentHighlight").unwrap_or_default();
        let answers = ask_all(&helpers, |client, path| async move { client.document_highlights(&path, line, col).await }).unwrap_or_default();
        let found = match answers.into_iter().flatten().next() {
            Some(found) => placed(&rope, &found),
            None => same_words(&rope, &rope.byte_slice(word.bytes.clone()).to_string()),
        };
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        entry.occurrences.arrived = Some(Places { revision: word.revision, found });
        true
    }

    /// Enseña lo último que llegó. `false` si ya no sirve, porque el texto cambió mientras tanto.
    pub fn show_occurrences(&self, doc_id: u64) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        let arrived = entry.occurrences.arrived.take().filter(|places| places.revision == entry.doc.text_revision());
        let Some(places) = arrived else { return false };
        entry.occurrences.shown = Some(places);
        entry.marks_stamp += 1;
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings_page::SettingValueDto;
    use crate::{EditorAction, FindQueryDto, ViewportFrame, ViewportQuery};

    fn shown(engine: &ValCodeEngine, doc_id: u64, find: Option<&str>) -> ViewportFrame {
        let find = find.map(|text| FindQueryDto { text: text.into(), case_sensitive: false, whole_word: false, regex: false });
        let query = ViewportQuery { doc_id, first_row: 0, visible_rows: 20, first_visual_col: 0, max_visual_cols: 80, wrap_cols: 0, overview: None, find };
        engine.get_viewport_frame(query).unwrap()
    }

    /// Fila, principio y final de cada recuadro.
    fn boxes(frame: &ViewportFrame) -> Vec<(u32, u32, u32)> {
        frame.highlights.iter().map(|it| (it.rect.row, it.rect.start_cell, it.rect.end_cell)).collect()
    }

    fn click(engine: &ValCodeEngine, doc: u64, line: u32, visual_col: u32, click_count: u8) {
        let action = EditorAction::ClickAt { line, visual_col, extend: false, add_cursor: false, click_count };
        engine.apply_action(doc, action).unwrap();
    }

    #[test]
    fn the_name_under_the_cursor_is_found_as_a_whole_word() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "año años\nx = año;\nAño (año)\n".into(), None).unwrap().doc_id;
        let ask = || engine.fetch_occurrences(doc) && engine.show_occurrences(doc);
        // Detrás de la palabra también cuenta.
        click(&engine, doc, 1, 7, 1);
        assert!(shown(&engine, doc, None).needs_occurrences && ask());
        let frame = shown(&engine, doc, None);
        let all = [(0, 0, 3), (1, 4, 7), (2, 5, 8)];
        assert_eq!((boxes(&frame), frame.needs_occurrences), (all.to_vec(), false));
        assert_eq!(frame.highlights[0].background_argb, 0xB857_5757);
        // Al ir a otra de ellas siguen, sin preguntar otra vez.
        click(&engine, doc, 2, 6, 1);
        let frame = shown(&engine, doc, None);
        assert_eq!((boxes(&frame), frame.needs_occurrences), (all.to_vec(), false));
        // En otra palabra ya no valen, y donde no hay ninguna no se pregunta.
        click(&engine, doc, 0, 5, 1);
        let frame = shown(&engine, doc, None);
        assert!(boxes(&frame).is_empty() && frame.needs_occurrences);
        click(&engine, doc, 3, 0, 1);
        assert!(!shown(&engine, doc, None).needs_occurrences && !ask());
    }

    #[test]
    fn what_arrives_late_for_another_text_is_dropped() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "uno uno".into(), None).unwrap().doc_id;
        assert!(shown(&engine, doc, None).needs_occurrences && engine.fetch_occurrences(doc));
        engine.apply_action(doc, EditorAction::TypeText { text: "x".into(), timestamp_ms: 1 }).unwrap();
        // Mientras se escribe tampoco se pregunta: hay que mover el cursor.
        assert!(!engine.show_occurrences(doc) && !shown(&engine, doc, None).needs_occurrences);
        click(&engine, doc, 0, 6, 1);
        assert!(shown(&engine, doc, None).needs_occurrences && engine.fetch_occurrences(doc) && engine.show_occurrences(doc));
        assert_eq!(boxes(&shown(&engine, doc, None)), [(0, 5, 8)]);
        let off = SettingValueDto::Text { value: "off".into() };
        engine.change_setting("editor.occurrencesHighlight".into(), Some(off), false).unwrap();
        let frame = shown(&engine, doc, None);
        assert!(frame.highlights.is_empty() && !frame.needs_occurrences);
    }

    #[test]
    fn the_chosen_text_shows_its_twins_and_finding_has_its_own_colors() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "total Total\nsubtotal  x\n".into(), None).unwrap().doc_id;
        click(&engine, doc, 0, 2, 2);
        let frame = shown(&engine, doc, None);
        // Sin distinguir mayúsculas y también dentro de otra palabra, pero no encima de lo elegido.
        assert_eq!(boxes(&frame), [(0, 6, 11), (1, 3, 8)]);
        assert_eq!(frame.highlights[0].background_argb >> 24, 0x26);
        // «Buscar» ya enseña lo mismo: solo la elegida cambia de color.
        let frame = shown(&engine, doc, Some("TOTAL"));
        assert_eq!(boxes(&frame), [(0, 0, 5), (0, 6, 11), (1, 3, 8)]);
        let colors: Vec<u32> = frame.highlights.iter().map(|it| it.background_argb).collect();
        assert!(colors[0] != colors[1] && colors[1] == colors[2]);
        assert_eq!(boxes(&shown(&engine, doc, Some("sub"))), [(0, 6, 11), (1, 3, 8), (1, 0, 3)]);
        // Unos espacios elegidos no buscan nada.
        click(&engine, doc, 1, 8, 2);
        assert!(boxes(&shown(&engine, doc, None)).is_empty());
    }

    #[test]
    fn a_server_tells_where_the_name_is_written() {
        let rope = Rope::from_str("let ñu = 1;\nñu + ñu\n");
        let place = |line: u32, start: u32, kind: u8| LspHighlight { start_line: line, start_col_utf16: start, end_line: line, end_col_utf16: start + 2, kind };
        let found = placed(&rope, &[place(1, 5, 2), place(0, 4, 3), place(9, 0, 1)]);
        assert_eq!(found, [(4..7, Use::Write), (19..22, Use::Read)]);
    }
}
