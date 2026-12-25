//! Los conflictos que Git deja escritos en un archivo, entre `<<<<<<<` y `>>>>>>>`.

use std::ops::Range;

use ropey::{Rope, RopeSlice};

use crate::line_content_byte_len;
use crate::BufferEdit;

#[derive(Copy, Clone, Debug, Eq, PartialEq)]
enum Marker {
    Current,
    Ancestor,
    Middle,
    Incoming,
}

impl Marker {
    /// Se mira solo el principio: vale lo mismo una línea de un millón de letras.
    fn of(line: RopeSlice<'_>) -> Option<Self> {
        let mut bytes = line.bytes();
        let first = bytes.next()?;
        let marker = match first {
            b'<' => Self::Current,
            b'|' => Self::Ancestor,
            b'=' => Self::Middle,
            b'>' => Self::Incoming,
            _ => return None,
        };
        let is_whole = bytes.take(6).filter(|byte| *byte == first).count() == 6;
        (is_whole && (marker != Self::Middle || line_content_byte_len(line) == 7)).then_some(marker)
    }
}

/// Un conflicto, por las líneas que lo parten.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub struct Conflict {
    pub start: usize,
    /// Donde empieza lo que había antes de los dos cambios, si Git lo escribió.
    ancestor: Option<usize>,
    middle: usize,
    pub end: usize,
}

/// Con qué quedarse.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub enum ConflictSide {
    Current,
    Incoming,
    Both,
}

impl Conflict {
    pub fn lines(&self) -> Range<usize> {
        self.start..self.end + 1
    }

    pub fn current(&self) -> Range<usize> {
        self.start + 1..self.ancestor.unwrap_or(self.middle)
    }

    /// Lo que había antes, con la línea que lo encabeza.
    pub fn ancestor(&self) -> Option<Range<usize>> {
        self.ancestor.map(|line| line..self.middle)
    }

    pub fn incoming(&self) -> Range<usize> {
        self.middle + 1..self.end
    }

    /// Las líneas que se quedan al elegir `side`.
    pub(crate) fn kept(&self, side: ConflictSide) -> Vec<Range<usize>> {
        match side {
            ConflictSide::Current => vec![self.current()],
            ConflictSide::Incoming => vec![self.incoming()],
            ConflictSide::Both => vec![self.current(), self.incoming()],
        }
    }
}

/// Las marcas de un documento, que siguen a su texto sin volver a leerlo entero.
#[derive(Clone, Debug, Default)]
pub(crate) struct ConflictMarkers(Vec<(usize, Marker)>);

impl ConflictMarkers {
    pub fn find(rope: &Rope) -> Self {
        Self(markers_in(rope, 0..rope.len_lines()))
    }

    /// `rope` ya tiene aplicado `edit`. Contesta si pudo cambiar algún conflicto.
    pub fn apply_edit(&mut self, edit: &BufferEdit, rope: &Rope) -> bool {
        let (first, old_last, new_last) = (edit.start_point.row, edit.old_end_point.row, edit.new_end_point.row);
        let written = markers_in(rope, first..new_last + 1);
        let from = self.0.partition_point(|(line, _)| *line < first);
        let to = self.0.partition_point(|(line, _)| *line <= old_last);
        let is_same = from == self.0.len() && written.is_empty();
        if !is_same {
            self.0[to..].iter_mut().for_each(|(line, _)| *line = *line - old_last + new_last);
            self.0.splice(from..to, written);
        }
        !is_same
    }

    pub fn conflicts(&self) -> Vec<Conflict> {
        let mut found = Vec::new();
        let (mut start, mut ancestor, mut middle) = (None, None, None);
        for &(line, marker) in &self.0 {
            match marker {
                Marker::Current => (start, ancestor, middle) = (Some(line), None, None),
                Marker::Ancestor if middle.is_none() => ancestor = ancestor.or(Some(line)),
                Marker::Middle => middle = middle.or(Some(line)),
                Marker::Incoming => {
                    if let (Some(start), Some(middle)) = (start, middle) {
                        found.push(Conflict { start, ancestor, middle, end: line });
                    }
                    (start, ancestor, middle) = (None, None, None);
                }
                Marker::Ancestor => {}
            }
        }
        found
    }
}

fn markers_in(rope: &Rope, lines: Range<usize>) -> Vec<(usize, Marker)> {
    let end = lines.end.min(rope.len_lines());
    if lines.start >= end {
        return Vec::new();
    }
    let texts = rope.lines_at(lines.start).take(end - lines.start);
    (lines.start..end).zip(texts).filter_map(|(line, text)| Some((line, Marker::of(text)?))).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::wrap::RowMetrics;
    use crate::{Document, MoveDirection};

    const ROWS: RowMetrics = RowMetrics { tab_size: 4, wrap_cols: 0 };

    const MERGED: &str = "\
uno
<<<<<<< HEAD
mío
=======
suyo
también
>>>>>>> otra
dos
<<<<<<< HEAD
||||||| abc
viejo
=======
nuevo
>>>>>>> otra
fin
";

    fn open(text: &str) -> Document {
        let mut doc = Document::from_str(1, text);
        doc.prepare_rows(ROWS);
        doc
    }

    /// Las filas de la pantalla; las que se añaden encima de una línea salen como `^línea`.
    fn screen(doc: &mut Document) -> Vec<String> {
        doc.prepare_rows(ROWS);
        let layout = doc.rows(ROWS);
        (0..layout.total_rows())
            .map(|row| {
                let line = layout.line_at_row(row).0;
                if row < layout.row_of_line(line) { format!("^{line}") } else { doc.line_text(line).unwrap_or_default() }
            })
            .collect()
    }

    #[test]
    fn conflicts_are_found_with_and_without_the_common_ancestor() {
        let found = open(MERGED).conflicts();
        assert_eq!(found.len(), 2);
        assert_eq!((found[0].current(), found[0].ancestor(), found[0].incoming()), (2..3, None, 4..6));
        assert_eq!((found[1].current(), found[1].ancestor(), found[1].incoming()), (9..9, Some(9..11), 12..13));
    }

    #[test]
    fn half_written_marks_and_titles_underlined_with_equals_are_not_conflicts() {
        for text in [
            "Título\n=======\ntexto\n",
            "<<<<<<< HEAD\na\n=======\nb\n",
            "<<<<<< corto\n=======\n>>>>>>> x\n",
            "<<<<<<< HEAD\na\n========\nb\n>>>>>>> x\n",
            ">>>>>>> x\n=======\n<<<<<<< y\n",
        ] {
            assert!(open(text).conflicts().is_empty(), "{text}");
        }
        // Uno sin cerrar no se traga el siguiente.
        assert_eq!(open("<<<<<<< a\n<<<<<<< b\n1\n=======\n2\n>>>>>>> c\n").conflicts()[0].start, 1);
    }

    #[test]
    fn choosing_a_side_leaves_only_its_lines_and_is_undone_in_one_step() {
        let chosen = |side| {
            let mut doc = open(MERGED);
            assert!(doc.resolve_conflict(4, side, 0));
            let text = doc.full_text();
            doc.undo();
            assert_eq!(doc.full_text(), MERGED);
            assert_eq!(doc.conflicts().len(), 2);
            text.split("dos").next().unwrap().to_owned()
        };
        assert_eq!(chosen(ConflictSide::Current), "uno\nmío\n");
        assert_eq!(chosen(ConflictSide::Incoming), "uno\nsuyo\ntambién\n");
        assert_eq!(chosen(ConflictSide::Both), "uno\nmío\nsuyo\ntambién\n");

        let mut doc = open(MERGED);
        assert!(!doc.resolve_conflict(0, ConflictSide::Both, 0), "la primera línea no es de ninguno");
        assert_eq!(doc.resolve_all_conflicts(ConflictSide::Current, 0), 2);
        assert_eq!(doc.full_text(), "uno\nmío\ndos\nfin\n");
        doc.undo();
        assert_eq!(doc.full_text(), MERGED);
    }

    #[test]
    fn windows_line_endings_survive_the_choice() {
        let mut doc = open("a\r\n<<<<<<< x\r\n1\r\n=======\r\n2\r\n>>>>>>> y\r\nb\r\n");
        assert!(doc.resolve_conflict(1, ConflictSide::Both, 0));
        assert_eq!(doc.full_text(), "a\r\n1\r\n2\r\nb\r\n");
    }

    #[test]
    fn each_conflict_has_a_row_of_its_own_above_it() {
        let mut doc = open(MERGED);
        let shown = screen(&mut doc);
        assert_eq!(shown.len(), MERGED.lines().count() + 1 + 2);
        assert_eq!(shown[..3], ["uno", "^1", "<<<<<<< HEAD"]);
        assert_eq!(shown[8..11], ["dos", "^8", "<<<<<<< HEAD"]);

        // Escribir encima lo baja todo, y romper la marca quita la fila.
        doc.insert_text("x\n", 0);
        assert_eq!(screen(&mut doc)[1..4], ["uno", "^2", "<<<<<<< HEAD"]);
        doc.jump_to_utf16(2, 0);
        doc.insert_text(" ", 0);
        assert_eq!(doc.conflicts().len(), 1);
        assert_eq!(screen(&mut doc).len(), MERGED.lines().count() + 2 + 1);
    }

    #[test]
    fn the_cursor_steps_over_the_added_rows() {
        let mut doc = open(MERGED);
        let line_after = |doc: &mut Document, dir| {
            doc.move_cursors(dir, false, false, ROWS);
            doc.primary_cursor_position(4).0
        };
        assert_eq!(line_after(&mut doc, MoveDirection::Down), 1);
        assert_eq!(line_after(&mut doc, MoveDirection::Down), 2);
        assert_eq!(line_after(&mut doc, MoveDirection::Up), 1);
        assert_eq!(line_after(&mut doc, MoveDirection::Up), 0);

        // Con el conflicto en la primera línea, subir desde ella va al principio.
        let mut doc = open("<<<<<<< a\n1\n=======\n2\n>>>>>>> b");
        doc.jump_to_utf16(0, 4);
        assert_eq!(line_after(&mut doc, MoveDirection::Up), 0);
        assert_eq!(doc.selections().primary().head.0, 0);
    }

    #[test]
    fn a_folded_conflict_takes_no_extra_row() {
        let mut doc = open("def f():\n    a\n<<<<<<< x\n1\n=======\n2\n>>>>>>> y\n");
        let rows = screen(&mut doc).len();
        doc.toggle_fold(0, 4);
        assert_eq!(screen(&mut doc).len(), rows - 1, "solo se esconde la línea con sangría");
        let mut doc = open("a\n    b\n<<<<<<< x\n    1\n=======\n    2\n>>>>>>> y\n");
        doc.fold_all(4);
        let shown = screen(&mut doc);
        assert!(shown.contains(&"^2".to_owned()), "{shown:?}");
    }

    #[test]
    fn going_from_conflict_to_conflict_wraps_around() {
        let mut doc = open(MERGED);
        let mut visited = Vec::new();
        for forward in [true, true, true, false] {
            assert!(doc.jump_to_conflict(forward));
            visited.push(doc.primary_cursor_position(4).0);
        }
        assert_eq!(visited, [1, 8, 1, 8]);
        assert!(!open("nada\n").jump_to_conflict(true));
    }

    #[test]
    fn marks_follow_any_edit_as_if_they_were_read_again() {
        // Cambios variados y repetibles, sin depender del azar.
        let pieces = ["<<<<<<< a\n", "=======\n", ">>>>>>> b\n", "|||||||\n", "x", "\n", "", "texto\nmás\n"];
        let mut doc = open(MERGED);
        let mut seed = 7usize;
        let mut next = |limit: usize| {
            seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345) % (1 << 31);
            seed / 7 % limit.max(1)
        };
        for step in 0..400 {
            let lines = doc.line_count();
            let (from, piece) = (next(lines), pieces[next(pieces.len())]);
            let to = (from + next(3)).min(lines - 1);
            doc.apply_line_col_edits(&[(from as u32, next(3) as u32, to as u32, 3, piece.to_owned())], 0);
            if step % 9 == 0 {
                doc.undo();
            }
            let again = ConflictMarkers::find(doc.rope()).conflicts();
            assert_eq!(doc.conflicts(), again, "paso {step}\n{}", doc.full_text());
        }
    }
}
