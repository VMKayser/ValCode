//! Ajuste de línea: en qué filas de la pantalla se reparte cada línea del documento.
//!
//! Las columnas visuales siempre se cuentan sobre la línea sin partir, así los tabuladores y los
//! clics valen lo mismo con el ajuste activado o no. Cada fila es un tramo de esas columnas.

use std::borrow::Cow;
use std::cell::{OnceCell, RefCell};
use std::ops::Range;

use ropey::{Rope, RopeSlice};
use unicode_segmentation::UnicodeSegmentation;

use crate::encoding::{advance_visual_col, grapheme_cell_width, line_content_char_len};
use crate::BufferEdit;

/// A partir de este tamaño compensa recordar cómo se partió la línea entre un cuadro y otro.
const LONG_LINE_BYTES: usize = 4096;

/// Con menos columnas no se puede leer nada: mejor que sobresalga.
const MIN_WRAP_COLS: u32 = 8;

/// Medidas de la vista que deciden en qué filas cae el texto.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub struct RowMetrics {
    pub tab_size: u32,
    /// Celdas por fila; `0` = sin ajuste de línea, una fila por línea.
    pub wrap_cols: u32,
}

/// Posición dentro de una línea donde empieza una fila.
#[derive(Copy, Clone, Debug, Default, Eq, PartialEq)]
pub struct RowStart {
    pub byte: usize,
    pub visual_col: u32,
    /// Columna del último carácter de la fila anterior.
    last_col_before: u32,
}

/// Las filas de una línea; siempre hay al menos una.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LineRows {
    pub starts: Vec<RowStart>,
    /// Celdas que se dejan libres a la izquierda de las filas que continúan la línea.
    indent: u32,
}

impl Default for LineRows {
    fn default() -> Self {
        Self { starts: vec![RowStart::default()], indent: 0 }
    }
}

impl LineRows {
    pub fn indent_of(&self, row: usize) -> u32 {
        if row == 0 { 0 } else { self.indent }
    }

    pub fn row_at_byte(&self, byte: usize) -> usize {
        self.starts.partition_point(|s| s.byte <= byte).saturating_sub(1)
    }

    /// Celda de la pantalla donde cae `visual_col` dentro de `row`.
    pub fn cell(&self, row: usize, visual_col: u32) -> u32 {
        self.indent_of(row) + visual_col.saturating_sub(self.starts[row].visual_col)
    }

    /// Celda donde caería la columna 0 de la línea si `row` siguiera hacia la izquierda.
    pub fn origin_cell(&self, row: usize) -> i32 {
        self.indent_of(row) as i32 - self.starts[row].visual_col as i32
    }

    /// Columna de la línea que se ve en `cell`, sin salirse de la fila.
    fn visual_col_at(&self, row: usize, cell: u32) -> u32 {
        let col = self.starts[row].visual_col + cell.saturating_sub(self.indent_of(row));
        self.starts.get(row + 1).map_or(col, |next| col.min(next.last_col_before))
    }
}

/// Reparte `text` (sin salto de línea) en filas de `wrap_cols` celdas, a ser posible entre palabras.
pub fn wrap_line(text: &str, tab_size: u32, wrap_cols: u32) -> LineRows {
    let mut wrapper = Wrapper::new(tab_size.max(1), wrap_cols.max(MIN_WRAP_COLS));
    if text.is_ascii() {
        for b in text.bytes() {
            wrapper.push(char::from(b), 1, 1);
        }
    } else {
        for g in text.graphemes(true) {
            let first = g.chars().next().unwrap_or(' ');
            wrapper.push(first, g.len(), grapheme_cell_width(g));
        }
    }
    wrapper.rows
}

struct Wrapper {
    tab: u32,
    cols: u32,
    rows: LineRows,
    pos: RowStart,
    /// Último sitio donde se puede partir sin cortar una palabra.
    last_break: RowStart,
    in_leading_blank: bool,
}

impl Wrapper {
    fn new(tab: u32, cols: u32) -> Self {
        Self {
            tab,
            cols,
            rows: LineRows::default(),
            pos: RowStart::default(),
            last_break: RowStart::default(),
            in_leading_blank: true,
        }
    }

    fn push(&mut self, first: char, bytes: usize, width: u32) {
        let width = if first == '\t' { self.tab - self.pos.visual_col % self.tab } else { width };
        let blank = first == ' ' || first == '\t';
        if self.in_leading_blank && !blank {
            self.in_leading_blank = false;
            if self.rows.starts.len() == 1 {
                self.rows.indent = self.pos.visual_col.min(self.cols / 2);
            }
        }
        // Los ideogramas no llevan espacios: se puede partir a ambos lados.
        let wide = width == 2 && !blank;
        if wide || matches!(first, '(' | '[' | '{') {
            self.allow_break();
        }
        loop {
            let row = self.rows.starts.len() - 1;
            let start = self.rows.starts[row];
            let used = self.rows.cell(row, self.pos.visual_col);
            // Un espacio que no entra se queda colgado al final: la fila siguiente empieza en palabra.
            let hangs = first == ' ' && used == self.cols;
            if used + width <= self.cols || hangs || self.pos.byte == start.byte {
                break;
            }
            let next = if self.last_break.byte > start.byte { self.last_break } else { self.pos };
            self.rows.starts.push(next);
        }
        self.pos = RowStart {
            byte: self.pos.byte + bytes,
            visual_col: self.pos.visual_col + width,
            last_col_before: self.pos.visual_col,
        };
        if blank || wide || matches!(first, ',' | ';' | '.' | ')' | ']' | '}' | '?' | '/' | '|' | '&' | '-') {
            self.allow_break();
        }
    }

    fn allow_break(&mut self) {
        // Partir en la sangría dejaría una fila en blanco.
        if !self.in_leading_blank {
            self.last_break = self.pos;
        }
    }
}

/// Cuántas filas ocupa cada línea de un documento con unas medidas dadas.
#[derive(Clone, Debug)]
pub(crate) struct WrapMap {
    metrics: RowMetrics,
    rows: Vec<u32>,
    /// Líneas escondidas por el plegado: no ocupan ninguna fila.
    hidden: Vec<Range<usize>>,
    /// Líneas con una fila añadida encima, que no es texto.
    headed: Vec<usize>,
    /// Fila donde empieza cada línea, más el total al final; se suma al pedirla tras un cambio.
    /// Si la línea lleva una fila encima, empieza en ella.
    starts: OnceCell<Vec<u32>>,
    /// Última línea larga que se pidió: suele llenar la pantalla cuadro tras cuadro.
    long_line: RefCell<Option<(usize, LineRows)>>,
}

impl WrapMap {
    pub fn new(rope: &Rope, metrics: RowMetrics) -> Self {
        let mut map = Self {
            metrics,
            rows: Vec::with_capacity(rope.len_lines()),
            hidden: Vec::new(),
            headed: Vec::new(),
            starts: OnceCell::new(),
            long_line: RefCell::new(None),
        };
        map.rows.extend(rope.lines().map(|line| count_rows(line, metrics)));
        map
    }

    pub fn metrics(&self) -> RowMetrics {
        self.metrics
    }

    pub fn set_hidden(&mut self, hidden: &[Range<usize>]) {
        if self.hidden != hidden {
            self.hidden = hidden.to_vec();
            self.starts.take();
        }
    }

    pub fn set_headed(&mut self, headed: &[usize]) {
        if self.headed != headed {
            self.headed = headed.to_vec();
            self.starts.take();
        }
    }

    /// Filas añadidas encima de `line`.
    fn rows_above(&self, line: usize) -> u32 {
        let starts = self.starts();
        let is_shown = starts.get(line + 1).is_some_and(|next| *next > starts[line]);
        u32::from(is_shown && self.headed.binary_search(&line).is_ok())
    }

    /// Vuelve a contar las líneas que tocó `edit`; `rope` ya lo tiene aplicado.
    pub fn apply_edit(&mut self, edit: &BufferEdit, rope: &Rope) {
        let (first, new_last) = (edit.start_point.row, edit.new_end_point.row);
        let counted = (first..=new_last).map(|line| count_rows(rope.line(line), self.metrics));
        self.rows.splice(first..=edit.old_end_point.row, counted);
        self.starts.take();
        self.long_line.take();
    }

    fn starts(&self) -> &[u32] {
        self.starts.get_or_init(|| {
            let mut starts = Vec::with_capacity(self.rows.len() + 1);
            let mut total = 0;
            starts.push(total);
            let mut hidden = self.hidden.iter().peekable();
            let mut headed = self.headed.iter().peekable();
            for (line, rows) in self.rows.iter().enumerate() {
                while hidden.next_if(|h| h.end <= line).is_some() {}
                let has_header = headed.next_if(|h| **h == line).is_some();
                if !hidden.peek().is_some_and(|h| h.start <= line) {
                    total += rows + u32::from(has_header);
                }
                starts.push(total);
            }
            starts
        })
    }

    fn line_rows(&self, line: usize, text: RopeSlice<'_>) -> LineRows {
        if self.metrics.wrap_cols == 0 {
            return LineRows::default();
        }
        if text.len_bytes() < LONG_LINE_BYTES {
            return wrap_slice(text, self.metrics);
        }
        let mut cached = self.long_line.borrow_mut();
        match cached.as_ref() {
            Some((cached_line, rows)) if *cached_line == line => rows.clone(),
            _ => {
                let rows = wrap_slice(text, self.metrics);
                *cached = Some((line, rows.clone()));
                rows
            }
        }
    }
}

fn wrap_slice(line: RopeSlice<'_>, metrics: RowMetrics) -> LineRows {
    let content: Cow<'_, str> = line.slice(..line_content_char_len(line)).into();
    wrap_line(&content, metrics.tab_size, metrics.wrap_cols)
}

fn count_rows(line: RopeSlice<'_>, metrics: RowMetrics) -> u32 {
    if metrics.wrap_cols == 0 {
        return 1;
    }
    // Ningún carácter ocupa más celdas que bytes, salvo el tabulador.
    let cols = metrics.wrap_cols as usize;
    let mut max_cells = line.len_bytes();
    if max_cells <= cols {
        let tabs: usize = line.chunks().map(|c| c.bytes().filter(|&b| b == b'\t').count()).sum();
        max_cells += tabs * (metrics.tab_size.max(1) as usize - 1);
    }
    if max_cells <= cols {
        return 1;
    }
    wrap_slice(line, metrics).starts.len() as u32
}

/// El documento visto como filas de la pantalla. Sin ajuste de línea, bloques plegados ni filas
/// añadidas hay una fila por línea.
#[derive(Copy, Clone)]
pub struct RowLayout<'a> {
    rope: &'a Rope,
    tab_size: u32,
    wrap: Option<&'a WrapMap>,
}

impl<'a> RowLayout<'a> {
    pub(crate) fn new(rope: &'a Rope, tab_size: u32, wrap: Option<&'a WrapMap>) -> Self {
        Self { rope, tab_size, wrap }
    }

    pub(crate) fn tab_size(&self) -> u32 {
        self.tab_size
    }

    pub fn total_rows(&self) -> u32 {
        self.row_of_line(self.rope.len_lines())
    }

    /// Fila donde empieza el texto de `line`.
    pub fn row_of_line(&self, line: usize) -> u32 {
        let line = line.min(self.rope.len_lines());
        self.wrap.map_or(line as u32, |w| w.starts()[line] + w.rows_above(line))
    }

    /// La fila añadida encima de `line`, si la lleva y no está escondida.
    pub fn row_above(&self, line: usize) -> Option<u32> {
        let map = self.wrap?;
        (map.rows_above(line) > 0).then(|| map.starts()[line])
    }

    /// Línea que ocupa `row` y cuál de sus filas es. Una fila añadida vale por la que tiene debajo.
    pub fn line_at_row(&self, row: u32) -> (usize, usize) {
        let row = row.min(self.total_rows().saturating_sub(1));
        match self.wrap {
            None => (row as usize, 0),
            Some(w) => {
                let line = w.starts().partition_point(|&s| s <= row).saturating_sub(1);
                (line, (row - w.starts()[line]).saturating_sub(w.rows_above(line)) as usize)
            }
        }
    }

    /// `row`, o la siguiente con texto en el sentido en que se va; `None` si no queda ninguna.
    pub(crate) fn text_row(&self, row: u32, is_going_down: bool) -> Option<u32> {
        let is_added = row < self.row_of_line(self.line_at_row(row).0);
        match (is_added, is_going_down) {
            (false, _) => Some(row),
            (true, true) => Some(row + 1),
            (true, false) => row.checked_sub(1),
        }
    }

    /// Los tramos de `lines` que no esconde el plegado.
    pub fn visible_runs(&self, lines: Range<usize>) -> impl Iterator<Item = Range<usize>> + 'a {
        let hidden = self.wrap.map_or(&[][..], |w| &w.hidden);
        let first = hidden.partition_point(|h| h.end <= lines.start);
        let starts = std::iter::once(lines.start).chain(hidden[first..].iter().map(|h| h.end));
        let ends = hidden[first..].iter().map(|h| h.start).chain([lines.end]);
        starts
            .zip(ends)
            .take_while(move |(start, _)| *start < lines.end)
            .map(move |(start, end)| start..end.min(lines.end))
            .filter(|run| !run.is_empty())
    }

    pub fn line_rows(&self, line: usize) -> LineRows {
        self.wrap.map_or_else(LineRows::default, |w| w.line_rows(line, self.rope.line(line)))
    }

    /// Celda donde se ve `byte_in_line` dentro de `row`, una de las filas de `line`.
    pub fn cell_at_byte(&self, line: usize, rows: &LineRows, row: usize, byte_in_line: usize) -> u32 {
        let start = rows.starts[row];
        let before: Cow<'_, str> =
            self.rope.line(line).byte_slice(start.byte..byte_in_line.max(start.byte)).into();
        rows.cell(row, advance_visual_col(&before, start.visual_col, self.tab_size))
    }

    /// Fila y celda donde se ve `byte_in_line`.
    pub fn position_of(&self, line: usize, byte_in_line: usize) -> (u32, u32) {
        let rows = self.line_rows(line);
        let row = rows.row_at_byte(byte_in_line);
        (self.row_of_line(line) + row as u32, self.cell_at_byte(line, &rows, row, byte_in_line))
    }

    /// Línea y columna visual que hay en una celda de la pantalla.
    pub fn line_col_at(&self, row: u32, cell: u32) -> (usize, u32) {
        let (line, row) = self.line_at_row(row);
        (line, self.line_rows(line).visual_col_at(row, cell))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rows(text: &str, cols: u32) -> Vec<String> {
        let wrapped = wrap_line(text, 4, cols);
        let ends = wrapped.starts.iter().skip(1).map(|s| s.byte).chain([text.len()]);
        wrapped
            .starts
            .iter()
            .zip(ends)
            .enumerate()
            .map(|(i, (s, e))| format!("{}{}", " ".repeat(wrapped.indent_of(i) as usize), &text[s.byte..e]))
            .collect()
    }

    #[test]
    fn lines_break_between_words_and_keep_their_indentation() {
        assert_eq!(rows("corta", 10), ["corta"]);
        assert_eq!(rows("", 10), [""]);
        assert_eq!(rows("uno dos tres cuatro", 10), ["uno dos ", "tres ", "cuatro"]);
        assert_eq!(rows("    let x = suma(a, b);", 16), ["    let x = suma", "    (a, b);"]);
        // Una palabra más larga que la fila se corta donde toque.
        assert_eq!(rows("abcdefghijklmnopqrst", 8), ["abcdefgh", "ijklmnop", "qrst"]);
        assert_eq!(rows("0123456789", 10), ["0123456789"]);
        assert_eq!(rows("uno, 45678, abc", 11), ["uno, 45678, ", "abc"]);
        // Una sangría enorme no deja la continuación sin sitio.
        assert!(rows(&format!("{}hola mundo", " ".repeat(14)), 16).iter().all(|r| r.len() <= 16));
        assert_eq!(rows(&" ".repeat(20), 8).len(), 3);
        // Un ancho imposible (vista sin medir todavía) no se queda dando vueltas.
        assert_eq!(rows("漢字", 0), ["漢字"]);
    }

    #[test]
    fn wide_characters_and_tabs_count_their_cells() {
        assert_eq!(rows("漢字漢字漢", 8), ["漢字漢字", "漢"]);
        assert_eq!(rows("a漢字漢字", 8), ["a漢字漢", "字"]);
        let tabs = wrap_line("\tabcd efgh", 4, 10);
        assert_eq!(tabs.starts[1], RowStart { byte: 6, visual_col: 9, last_col_before: 8 });
        assert_eq!((tabs.indent_of(0), tabs.indent_of(1)), (0, 4));
        assert_eq!(tabs.cell(1, 11), 6);
        let emoji = wrap_line("ñandú 🦀🦀 fin", 4, 10);
        assert_eq!(emoji.starts[1], RowStart { byte: 17, visual_col: 11, last_col_before: 10 });
        assert_eq!((emoji.row_at_byte(16), emoji.row_at_byte(17)), (0, 1));
    }

    fn doc_with_rows(text: &str, wrap_cols: u32) -> (crate::Document, RowMetrics) {
        let mut doc = crate::Document::from_str(1, text);
        let metrics = RowMetrics { tab_size: 4, wrap_cols };
        doc.prepare_rows(metrics);
        (doc, metrics)
    }

    #[test]
    fn rows_map_to_lines_and_back() {
        let (doc, metrics) = doc_with_rows("uno\nuno dos tres cuatro\n\nfin", 10);
        let layout = doc.rows(metrics);
        assert_eq!(layout.total_rows(), 6);
        assert_eq!((0..4).map(|l| layout.row_of_line(l)).collect::<Vec<_>>(), [0, 1, 4, 5]);
        let lines: Vec<_> = (0..7).map(|r| layout.line_at_row(r)).collect();
        assert_eq!(lines, [(0, 0), (1, 0), (1, 1), (1, 2), (2, 0), (3, 0), (3, 0)]);
        // «dos» empieza en la primera fila; «cuatro», en la tercera.
        assert_eq!(layout.position_of(1, 4), (1, 4));
        assert_eq!(layout.position_of(1, 15), (3, 2));
        assert_eq!(layout.line_col_at(3, 2), (1, 15));
        // A la derecha del texto: el último carácter de la fila, no el primero de la siguiente.
        assert_eq!(layout.line_col_at(1, 40), (1, 7));
        assert_eq!(layout.line_col_at(3, 40), (1, 53));

        let plain = doc.rows(RowMetrics { wrap_cols: 0, ..metrics });
        assert_eq!((plain.total_rows(), plain.line_at_row(1)), (4, (1, 0)));
        assert_eq!((plain.position_of(1, 15), plain.line_col_at(1, 40)), ((1, 15), (1, 40)));
    }

    #[test]
    fn long_lines_are_remembered_until_the_text_changes() {
        let (mut doc, metrics) = doc_with_rows(&"palabra ".repeat(1000), 16);
        assert_eq!(doc.rows(metrics).line_rows(0).starts.len(), 500);
        assert_eq!(doc.rows(metrics).line_rows(0).starts.len(), 500);
        doc.insert_text("palabra palabra ", 1);
        assert_eq!(doc.rows(metrics).line_rows(0).starts.len(), 501);
        assert_eq!(doc.rows(metrics).total_rows(), 501);
    }

    #[test]
    fn editing_updates_the_map_as_if_it_were_rebuilt() {
        let text = "una línea bastante larga\ncorta\n\tcon tab\n".repeat(20);
        let (mut doc, metrics) = doc_with_rows(&text, 12);
        // Secuencia fija de ediciones variadas: insertar, borrar y deshacer en muchos sitios.
        let mut seed = 7u32;
        let mut next = |max: u32| {
            seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
            (seed >> 16) % max
        };
        for step in 0..400 {
            doc.click_at(next(doc.line_count() as u32), next(12), 4, false, next(3) == 0, 1);
            match next(7) {
                0 => doc.insert_text("\n", step),
                1 => doc.insert_text("palabra larga y otra\nsegunda", step),
                2 => doc.delete_lines(step),
                3 => doc.backspace(step),
                4 => {
                    doc.undo();
                }
                5 => {
                    doc.redo();
                }
                _ => doc.duplicate_lines(false, step),
            }
            let fresh = WrapMap::new(doc.rope(), metrics);
            let layout = doc.rows(metrics);
            assert_eq!(layout.wrap.unwrap().starts(), fresh.starts(), "paso {step}");
        }
    }
}
