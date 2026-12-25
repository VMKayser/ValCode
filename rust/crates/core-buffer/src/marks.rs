//! Líneas señaladas desde fuera, como las que llevan un CodeLens: siguen a su texto mientras se edita.

use crate::BufferEdit;

#[derive(Debug, Clone, Default)]
pub(crate) struct LineMarks {
    /// Nunca pierden el orden, aunque dos acaben en la misma línea.
    lines: Vec<usize>,
}

impl LineMarks {
    pub fn set(&mut self, lines: Vec<usize>) {
        self.lines = lines;
    }

    pub fn lines(&self) -> &[usize] {
        &self.lines
    }

    /// Devuelve si se movió alguna. Las de un texto que se borra se quedan donde estaba.
    pub fn apply_edit(&mut self, edit: &BufferEdit) -> bool {
        let (start, old_end, new_end) = (edit.start_point.row, edit.old_end_point, edit.new_end_point.row);
        if start == old_end.row && start == new_end {
            return false;
        }
        let mut has_moved = false;
        for line in &mut self.lines {
            let moved = if *line > old_end.row || (*line == old_end.row && old_end.col_byte == 0) {
                *line - old_end.row + new_end
            } else if *line > start {
                if *line == old_end.row { new_end } else { start }
            } else {
                *line
            };
            has_moved |= moved != *line;
            *line = moved;
        }
        has_moved
    }
}

#[cfg(test)]
mod tests {
    use crate::undo::TextEdit;
    use crate::wrap::RowMetrics;
    use crate::Document;

    /// Pone `inserted` en lugar de `range` en un texto con esas líneas marcadas.
    fn moved(marked: &[usize], range: std::ops::Range<usize>, inserted: &str) -> Vec<usize> {
        let text = "a\nb\nc\nd\n";
        let mut doc = Document::from_str(1, text);
        doc.set_line_marks(marked.to_vec());
        let edit = TextEdit { start_byte: range.start, deleted: text[range].into(), inserted: inserted.into() };
        doc.apply_edits_as_transaction(vec![edit], 0, false);
        doc.line_marks().to_vec()
    }

    #[test]
    fn marks_follow_their_text() {
        assert_eq!(moved(&[1, 3], 4..5, "cc"), [1, 3]);
        assert_eq!(moved(&[1, 3], 5..5, "\nx\ny"), [1, 5]);
        // Un Intro al principio de la línea se la lleva hacia abajo; al final de la de antes, también.
        assert_eq!(moved(&[1, 3], 2..2, "\n"), [2, 4]);
        assert_eq!(moved(&[1, 3], 1..1, "\n"), [2, 4]);
        // Al juntarla con la de antes va con ella, y la de una línea borrada se queda en su sitio.
        assert_eq!(moved(&[1, 3], 1..2, ""), [0, 2]);
        assert_eq!(moved(&[1, 2, 3], 2..6, ""), [1, 1, 1]);
        assert_eq!(moved(&[0, 2], 0..7, "x"), [0, 0]);
    }

    #[test]
    fn a_marked_line_has_a_row_above() {
        let mut doc = Document::from_str(1, "a\nb\nc\n");
        doc.set_line_marks(vec![1, 1, 7]);
        let metrics = RowMetrics { tab_size: 4, wrap_cols: 0 };
        doc.prepare_rows(metrics);
        let rows = doc.rows(metrics);
        assert_eq!((rows.total_rows(), rows.row_above(0), rows.row_above(1), rows.row_above(2)), (5, None, Some(1), None));
        doc.set_line_marks(Vec::new());
        doc.prepare_rows(metrics);
        assert_eq!(doc.rows(metrics).total_rows(), 4);
    }
}
