//! El minimapa: qué columnas de cada fila tienen texto, y de qué color.
//!
//! Enseña cientos de filas y se desplaza con el texto, así que los colores se calculan una sola vez y se
//! guardan por el contenido de la fila: al escribir más arriba, las de abajo siguen siendo las mismas.

use std::collections::hash_map::DefaultHasher;
use std::collections::HashMap;
use std::hash::Hasher;
use std::ops::Range;
use std::time::{Duration, Instant};

use core_buffer::wrap::{RowLayout, RowMetrics};
use core_syntax::textmate::HighlightRequest;
use core_syntax::theme::WorkbenchThemeColors;
use core_syntax::ByteStyleSpan;
use ropey::{Rope, RopeSlice};

use crate::{line_content_char_len, EngineState, OpenDocumentEntry, RopeTextProvider};

/// Columnas del texto que entran.
const COLS: u32 = 64;
/// Las filas sin color, o con uno de antes del último cambio, que se resuelven en cada fotograma.
const NEW_ROWS: usize = 64;
const OLD_ROWS: usize = 128;
const BUDGET: Duration = Duration::from_millis(3);
const MAX_KNOWN_ROWS: usize = 4_096;

/// Columnas seguidas con texto del mismo color.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Run {
    from: u8,
    len: u8,
    argb: u32,
}

/// Los colores que ya se saben de un documento.
#[derive(Default)]
pub(crate) struct MinimapColors {
    theme: String,
    rows: HashMap<u64, KnownRow>,
}

struct KnownRow {
    /// Con qué texto y con qué colores de los nombres se calculó: un comentario que se abre arriba puede
    /// cambiarlo.
    revision: (u64, u64),
    runs: Box<[Run]>,
}

#[derive(Default)]
pub(crate) struct Minimap {
    /// Por cada fila, cuántos tramos lleva, su marca de Git y dos bytes libres; y por cada tramo, la
    /// columna, el ancho, otros dos libres y el color.
    pub(crate) rows: Vec<u8>,
    /// Hay filas sin analizar, que mientras van con el color del texto.
    pub(crate) is_pending: bool,
    /// Hay filas con los colores de antes del último cambio. Se ponen al día al dejar de escribir.
    pub(crate) is_stale: bool,
}

/// El trozo de una línea que va en una fila.
struct Piece {
    line: usize,
    first_cell: u32,
    chars: Range<usize>,
    key: u64,
}

impl Piece {
    /// Cada carácter visible: su columna y el byte de la línea donde está.
    fn cells<'a>(&self, line: RopeSlice<'a>, tab_size: u32) -> impl Iterator<Item = (u32, usize, char)> + 'a {
        let (mut cell, mut byte) = (self.first_cell, line.char_to_byte(self.chars.start));
        line.slice(self.chars.clone()).chars().map_while(move |ch| {
            let at = (cell, byte, ch);
            cell += if ch == '\t' { tab_size - cell % tab_size } else { 1 };
            byte += ch.len_utf8();
            (at.0 < COLS).then_some(at)
        })
    }

    fn paint(&self, line: RopeSlice, tab_size: u32, spans: &[ByteStyleSpan], text_color: u32) -> Box<[Run]> {
        let mut runs: Vec<Run> = Vec::new();
        let mut spans = spans.iter().peekable();
        for (cell, byte, ch) in self.cells(line, tab_size) {
            while spans.next_if(|span| span.end_byte <= byte).is_some() {}
            if ch.is_whitespace() {
                continue;
            }
            let argb = spans.peek().filter(|span| span.start_byte <= byte).map_or(text_color, |span| span.fg_argb);
            match runs.last_mut() {
                Some(run) if run.argb == argb && u32::from(run.from + run.len) == cell => run.len += 1,
                _ => runs.push(Run { from: cell as u8, len: 1, argb }),
            }
        }
        runs.into()
    }
}

fn pieces(layout: &RowLayout, rope: &Rope, rows: Range<u32>) -> Vec<Option<Piece>> {
    let mut wrapped = None;
    let piece = |row: u32| {
        let (line, row_in_line) = layout.line_at_row(row);
        // Una fila añadida, como la de CodeLens, se queda en blanco.
        if row < layout.row_of_line(line) {
            return None;
        }
        let slice = rope.line(line);
        let mut piece = Piece { line, first_cell: 0, chars: 0..line_content_char_len(slice), key: 0 };
        if layout.row_of_line(line + 1) > layout.row_of_line(line) + 1 {
            let rows = match wrapped.take() {
                Some((of, rows)) if of == line => rows,
                _ => layout.line_rows(line),
            };
            let char_at = |row: usize| rows.starts.get(row).map(|start| slice.byte_to_char(start.byte.min(slice.len_bytes())));
            piece.first_cell = rows.indent_of(row_in_line);
            let end = char_at(row_in_line + 1).unwrap_or(piece.chars.end).min(piece.chars.end);
            piece.chars = char_at(row_in_line).unwrap_or(0).min(end)..end;
            wrapped = Some((line, rows));
        }
        // Más allá de esos caracteres ya no entra nada, por estrechos que sean.
        let end = piece.chars.end.min(piece.chars.start + COLS as usize);
        let mut key = DefaultHasher::new();
        key.write_u32(piece.first_cell);
        slice.slice(piece.chars.start..end).chunks().for_each(|chunk| key.write(chunk.as_bytes()));
        piece.key = key.finish();
        Some(piece)
    };
    rows.map(piece).collect()
}

impl EngineState {
    pub(crate) fn minimap(&mut self, doc_id: u64, metrics: RowMetrics, first_row: u32, rows: u32, theme: &WorkbenchThemeColors) -> Minimap {
        let Some(entry) = self.docs.get_mut(&doc_id) else { return Minimap::default() };
        let layout = entry.doc.rows(metrics);
        let tab_size = metrics.tab_size.max(1);
        let pieces = pieces(&layout, entry.doc.rope(), first_row..(first_row + rows).min(layout.total_rows()));

        let known = &mut entry.minimap_colors;
        if known.theme != theme.name || known.rows.len() > MAX_KNOWN_ROWS {
            *known = MinimapColors { theme: theme.name.clone(), rows: HashMap::new() };
        }
        let revision = (entry.doc.text_revision(), entry.semantic.stamp);
        let is_new = |piece: &&Piece| !known.rows.contains_key(&piece.key);
        let mut wanted: Vec<&Piece> = pieces.iter().flatten().filter(is_new).collect();
        let has_new = !wanted.is_empty();
        let mut old = pieces.iter().flatten().filter(|piece| known.rows.get(&piece.key).is_some_and(|row| row.revision != revision));
        if !has_new {
            wanted = old.by_ref().take(OLD_ROWS).collect();
        }
        let is_stale = old.next().is_some();
        let is_long = has_new && wanted.len() > NEW_ROWS;
        wanted.truncate(if has_new { NEW_ROWS } else { OLD_ROWS });
        let is_cut = !wanted.is_empty() && self.color_rows(doc_id, &wanted, tab_size, theme);

        let Some(entry) = self.docs.get(&doc_id) else { return Minimap::default() };
        let mut out = Vec::with_capacity(pieces.len() * 32);
        for piece in &pieces {
            let plain;
            let (runs, marker) = match piece {
                None => (&[][..], 0),
                Some(piece) => {
                    let runs = match entry.minimap_colors.rows.get(&piece.key) {
                        Some(row) => &row.runs[..],
                        None => {
                            plain = piece.paint(entry.doc.rope().line(piece.line), tab_size, &[], theme.editor_fg);
                            &plain[..]
                        }
                    };
                    (runs, entry.git_markers.get(&(piece.line as u32)).copied().unwrap_or(0))
                }
            };
            out.extend_from_slice(&[runs.len() as u8, marker, 0, 0]);
            for run in runs {
                out.extend_from_slice(&[run.from, run.len, 0, 0]);
                out.extend_from_slice(&run.argb.to_le_bytes());
            }
        }
        Minimap { rows: out, is_pending: is_long || (has_new && is_cut), is_stale: is_stale || (!has_new && is_cut) }
    }

    /// Calcula y guarda los colores de esas filas. Devuelve si se acabó el tiempo antes.
    fn color_rows(&mut self, doc_id: u64, wanted: &[&Piece], tab_size: u32, theme: &WorkbenchThemeColors) -> bool {
        let brackets = self.colored_brackets(doc_id);
        let EngineState { tm_engine, ts_registry, docs, .. } = self;
        let Some(entry) = docs.get_mut(&doc_id) else { return false };
        let OpenDocumentEntry { doc, ts_doc, tm_cache, language_id, minimap_colors, semantic, .. } = entry;
        let (rope, revision) = (doc.rope(), (doc.text_revision(), semantic.stamp));
        let deadline = Some(Instant::now() + BUDGET);
        let mut is_cut = false;
        for near in wanted.chunk_by(|a, b| b.line <= a.line + 1) {
            let lines = near[0].line..near[near.len() - 1].line + 1;
            let mut by_line: Vec<Vec<ByteStyleSpan>> = vec![Vec::new(); lines.len()];
            if let Some(ts_doc) = ts_doc {
                let (start, end) = (rope.line_to_byte(lines.start), rope.line_to_byte(lines.end));
                for span in ts_registry.highlight_range_with_provider(ts_doc, RopeTextProvider(rope), start, end, theme) {
                    // Un comentario o un texto pueden abarcar varias líneas.
                    for line in rope.byte_to_line(span.start_byte)..=rope.byte_to_line(span.end_byte.max(span.start_byte + 1) - 1) {
                        let from = rope.line_to_byte(line);
                        let own = ByteStyleSpan { start_byte: span.start_byte.saturating_sub(from), end_byte: span.end_byte - from, ..span };
                        if let Some(spans) = line.checked_sub(lines.start).and_then(|at| by_line.get_mut(at)) {
                            spans.push(own);
                        }
                    }
                }
            } else if language_id != "plaintext" {
                let request = HighlightRequest { language_id, lines: lines.clone(), theme, brackets: &brackets, deadline };
                let found = tm_engine.highlight_lines(request, tm_cache, |line| doc.line_text(line).unwrap_or_default());
                if found.is_pending {
                    is_cut = true;
                    break;
                }
                by_line = found.spans;
            }
            for (at, spans) in by_line.iter_mut().enumerate() {
                let line = lines.start + at;
                *spans = semantic.paint(rope.line_to_byte(line), std::mem::take(spans), theme.editor_fg, rope.line(line).len_bytes());
            }
            for piece in near {
                let runs = piece.paint(rope.line(piece.line), tab_size, &by_line[piece.line - lines.start], theme.editor_fg);
                minimap_colors.rows.insert(piece.key, KnownRow { revision, runs });
            }
        }
        is_cut
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use crate::overview::tests::{shown, whole_overview};
    use crate::{EditorAction, ValCodeEngine, ViewportFrame};

    /// Por fila: su marca de Git y, por tramo, la columna, el ancho y el color.
    pub(crate) fn minimap_rows(frame: &ViewportFrame) -> Vec<(u8, Vec<(u8, u8, u32)>)> {
        let mut bytes = frame.overview.as_ref().map_or(&[][..], |overview| &overview.minimap);
        let mut rows = Vec::new();
        while let [runs, marker, _, _, rest @ ..] = bytes {
            let (own, next) = rest.split_at(usize::from(*runs) * 8);
            bytes = next;
            rows.push((*marker, own.chunks_exact(8).map(|run| (run[0], run[1], u32::from_le_bytes(run[4..].try_into().unwrap()))).collect()));
        }
        rows
    }

    fn places(frame: &ViewportFrame) -> Vec<Vec<(u8, u8)>> {
        minimap_rows(frame).into_iter().map(|(_, runs)| runs.into_iter().map(|(from, len, _)| (from, len)).collect()).collect()
    }

    #[test]
    fn tabs_take_their_width_and_long_lines_end_at_the_edge() {
        let engine = ValCodeEngine::new().unwrap();
        let text = format!("ab c\n\tx\n{}", "z".repeat(200));
        let doc = engine.open_scratch("a.txt".into(), text, None).unwrap().doc_id;
        let frame = shown(&engine, doc, 1, whole_overview(1000));
        assert_eq!(frame.overview.as_ref().unwrap().minimap_first_row, 0);
        assert_eq!(places(&frame), [vec![(0, 2), (3, 1)], vec![(4, 1)], vec![(0, 64)]]);
    }

    /// Los colores del minimapa cuando ya no queda ninguno por calcular.
    fn settled(engine: &ValCodeEngine, doc: u64) -> ViewportFrame {
        (0..200).map(|_| shown(engine, doc, 0, whole_overview(1000))).find(|frame| !frame.is_highlight_pending).unwrap()
    }

    #[test]
    fn every_row_gets_the_colors_of_its_code_even_out_of_sight() {
        let engine = ValCodeEngine::new().unwrap();
        // Uno con Tree-sitter y otro con gramática de TextMate.
        for (name, line) in [("a.rs", "let x = 1; // nota"), ("a.lua", "local x = 1 -- nota")] {
            let doc = engine.open_scratch(name.into(), format!("{line}\n").repeat(300), None).unwrap().doc_id;
            let rows = minimap_rows(&settled(&engine, doc));
            let colors = |row: usize| rows[row].1.iter().map(|run| run.2).collect::<Vec<_>>();
            assert_eq!(rows.len(), 301);
            assert_eq!(colors(0), colors(290), "{name}");
            assert!(colors(290).contains(&0xFF6A_9955), "{name}: {:x?}", colors(290));
        }
    }

    #[test]
    fn a_comment_opened_above_reaches_the_rows_below() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.rs".into(), format!("\n{}", "let x = 1;\n".repeat(60)), None).unwrap().doc_id;
        let last = |frame: &ViewportFrame| minimap_rows(frame)[59].1.iter().map(|run| run.2).collect::<Vec<_>>();
        assert!(!last(&settled(&engine, doc)).contains(&0xFF6A_9955));
        engine.apply_action(doc, EditorAction::TypeText { text: "/*".into(), timestamp_ms: 1 }).unwrap();
        // Al escribir solo se colorea lo escrito; el resto espera, sin pedir más fotogramas por ello.
        let typed = shown(&engine, doc, 0, whole_overview(1000));
        assert!(typed.overview.as_ref().unwrap().is_minimap_stale && !typed.is_highlight_pending);
        let later = shown(&engine, doc, 0, whole_overview(1000));
        assert!(last(&later).iter().all(|color| *color == 0xFF6A_9955), "{:x?}", last(&later));
        assert!(!later.overview.unwrap().is_minimap_stale);
    }
}
