//! Texto que pone la vista dentro de una línea y que no está en el documento, como las pistas de tipos.
//!
//! Ocupa celdas, así que cambia dónde cae todo lo de detrás y por dónde se parte la línea. Ni se edita ni
//! se guarda, y sigue a su texto mientras se escribe.

use std::collections::HashSet;

use ropey::Rope;

use crate::selection::is_word_char;
use crate::wrap::LONG_LINE_BYTES;
use crate::BufferEdit;

/// Un texto que se ve justo delante de `byte`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Injected {
    pub byte: usize,
    pub cells: u32,
    pub by: InjectedBy,
    /// Cuál es, de los de quien lo pone.
    pub id: usize,
    /// Habla de la palabra que acaba ahí: si se le añaden letras, va detrás de ellas.
    pub is_after_word: bool,
}

/// Quién lo pone. En un mismo sitio, van en este orden.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum InjectedBy {
    Hints,
    Decorations,
    Colors,
}

#[derive(Debug, Clone, Default)]
pub(crate) struct InjectedTexts {
    /// Por orden de `byte`, y ahí, de quien los pone.
    items: Vec<Injected>,
}

impl InjectedTexts {
    /// Cambia los de `by`. Devuelve los sitios donde ya no se ve lo mismo.
    pub fn set(&mut self, by: InjectedBy, items: Vec<Injected>) -> Vec<usize> {
        let place = |item: &Injected| (item.byte, item.cells);
        let old: HashSet<_> = self.items.iter().filter(|item| item.by == by).map(place).collect();
        let new: HashSet<_> = items.iter().map(place).collect();
        self.items.retain(|item| item.by != by);
        self.items.extend(items);
        self.sort();
        old.symmetric_difference(&new).map(|(byte, _)| *byte).collect()
    }

    fn sort(&mut self) {
        self.items.sort_by_key(|item| (item.byte, item.by));
    }

    pub fn items(&self) -> &[Injected] {
        &self.items
    }

    /// Los de `line`. En una línea enorme no se ven: medirla en cada fotograma costaría demasiado.
    pub fn in_line(&self, rope: &Rope, line: usize) -> &[Injected] {
        if self.items.is_empty() || line >= rope.len_lines() {
            return &[];
        }
        let start = rope.line_to_byte(line);
        let is_last = line + 1 == rope.len_lines();
        let end = if is_last { rope.len_bytes() + 1 } else { rope.line_to_byte(line + 1) };
        if end - start > LONG_LINE_BYTES {
            return &[];
        }
        &self.items[self.items.partition_point(|item| item.byte < start)..self.items.partition_point(|item| item.byte < end)]
    }

    /// Los de un texto que se borra se van con él. `rope` ya es el texto cambiado.
    pub fn apply_edit(&mut self, edit: &BufferEdit, rope: &Rope) {
        let (start, old_end, new_end) = (edit.start_byte, edit.old_end_byte, edit.new_end_byte);
        let first = self.items.partition_point(|item| item.byte < start);
        if first == self.items.len() {
            return;
        }
        let is_insertion = start == old_end;
        let grows_word = is_insertion && rope.byte_slice(start..new_end).chars().all(is_word_char);
        let mut at = 0;
        self.items.retain_mut(|item| {
            let is_before = at < first;
            at += 1;
            if is_before {
                return true;
            }
            if item.byte > old_end || (item.byte == old_end && (!is_insertion || (grows_word && item.is_after_word))) {
                item.byte = item.byte - old_end + new_end;
                return true;
            }
            item.byte == start
        });
        // En el mismo sitio, los que no se mueven van ahora delante de los que sí.
        self.sort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::undo::TextEdit;
    use crate::wrap::RowMetrics;
    use crate::Document;

    const PLAIN: RowMetrics = RowMetrics { tab_size: 4, wrap_cols: 0 };

    fn at(byte: usize, cells: u32) -> Injected {
        Injected { byte, cells, by: InjectedBy::Hints, id: 0, is_after_word: false }
    }

    fn put(doc: &mut Document, items: Vec<Injected>) {
        doc.set_injected(InjectedBy::Hints, items);
    }

    fn edit(doc: &mut Document, range: std::ops::Range<usize>, inserted: &str) {
        let deleted = doc.rope().byte_slice(range.clone()).to_string();
        doc.apply_edits_as_transaction(vec![TextEdit { start_byte: range.start, deleted, inserted: inserted.into() }], 0, false);
    }

    #[test]
    fn it_moves_what_comes_after_it() {
        let mut doc = Document::from_str(1, "let x = suma(5);\n\tdos\n");
        // «let x: i32 = suma(a: 5);», con un espacio detrás de «a:».
        put(&mut doc, vec![at(13, 3), at(5, 5), at(21, 2)]);
        let rows = doc.rows(PLAIN);
        let line = rows.line_rows(0);
        let cell = |byte| rows.cell_at_byte(0, &line, 0, byte);
        assert_eq!([cell(4), cell(5), cell(6), cell(13), cell(14)], [4, 5, 11, 18, 22]);
        // Lo que empieza ahí se ve detrás de lo puesto; el cursor se queda delante.
        assert_eq!((rows.cell_of_text(0, &line, 0, 5), rows.cell_of_text(0, &line, 0, 13)), (10, 21));
        let col = |cell| rows.line_col_at(0, cell).1;
        assert_eq!([col(4), col(5), col(9), col(10), col(18), col(20), col(21), col(22), col(99)], [4, 5, 5, 5, 13, 13, 13, 14, 91]);
        // Al final de la línea, y con un tabulador delante.
        let line = rows.line_rows(1);
        assert_eq!((rows.cell_at_byte(1, &line, 0, 4), rows.cell_of_text(1, &line, 0, 4)), (7, 9));
        assert_eq!([rows.line_col_at(1, 7).1, rows.line_col_at(1, 8).1, rows.line_col_at(1, 12).1], [7, 7, 10]);
    }

    #[test]
    fn a_tab_stops_after_it_and_clicks_find_it() {
        let mut doc = Document::from_str(1, "a\tb");
        put(&mut doc, vec![at(1, 4)]);
        let rows = doc.rows(PLAIN);
        let line = rows.line_rows(0);
        assert_eq!((rows.cell_at_byte(0, &line, 0, 2), rows.cell_of_text(0, &line, 0, 1)), (8, 5));
        // El tabulador va de la 5 a la 8; en el documento, de la 1 a la 4.
        assert_eq!([rows.line_col_at(0, 5).1, rows.line_col_at(0, 7).1, rows.line_col_at(0, 8).1], [1, 4, 4]);
    }

    #[test]
    fn it_counts_when_the_line_wraps() {
        let wrapped = RowMetrics { tab_size: 4, wrap_cols: 10 };
        let mut doc = Document::from_str(1, "uno dos tres\ncorta");
        doc.prepare_rows(wrapped);
        assert_eq!(doc.rows(wrapped).total_rows(), 3);
        // Con «dos» más ancho, solo «uno» cabe en la primera fila, y lo puesto va con él a la segunda.
        put(&mut doc, vec![at(4, 5), at(18, 6)]);
        let rows = doc.rows(wrapped);
        let line = rows.line_rows(0);
        assert_eq!(line.starts.iter().map(|start| start.byte).collect::<Vec<_>>(), [0, 4, 8]);
        assert_eq!((rows.position_of(0, 4), rows.cell_of_text(0, &line, 1, 4), rows.position_of(0, 5)), ((1, 0), 5, (1, 6)));
        assert_eq!((rows.line_col_at(1, 3), rows.line_col_at(1, 6), rows.line_col_at(2, 1)), ((0, 4), (0, 5), (0, 9)));
        // Lo del final que no cabe pasa a la fila siguiente.
        assert_eq!((rows.total_rows(), rows.position_of(1, 5)), (5, (4, 0)));
        // Otro que ponga lo suyo no quita lo de los demás.
        doc.set_injected(InjectedBy::Decorations, vec![Injected { by: InjectedBy::Decorations, ..at(0, 4) }]);
        assert_eq!((doc.injected().len(), doc.rows(wrapped).position_of(0, 1)), (3, (0, 5)));
        doc.set_injected(InjectedBy::Decorations, Vec::new());
        assert_eq!(doc.rows(wrapped).total_rows(), 5);
        put(&mut doc, Vec::new());
        assert_eq!(doc.rows(wrapped).total_rows(), 3);
    }

    #[test]
    fn it_follows_its_text() {
        let places = |doc: &Document| doc.injected().iter().map(|item| item.byte).collect::<Vec<_>>();
        let mut doc = Document::from_str(1, "let x = f(5);");
        put(&mut doc, vec![Injected { is_after_word: true, ..at(5, 5) }, at(10, 3)]);
        edit(&mut doc, 5..5, "y");
        edit(&mut doc, 11..11, "1");
        assert_eq!((places(&doc), doc.rope().to_string()), (vec![6, 11], "let xy = f(15);".into()));
        edit(&mut doc, 4..6, "nombre");
        assert_eq!(places(&doc), [10, 15]);
        edit(&mut doc, 14..17, "");
        assert_eq!(places(&doc), [10]);
        edit(&mut doc, 10..10, "(");
        assert_eq!(places(&doc), [10]);
        edit(&mut doc, 0..0, "\n");
        assert_eq!((places(&doc), doc.rows(PLAIN).position_of(1, 12)), (vec![11], (1, 17)));
    }
}
