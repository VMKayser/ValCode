//! La sangría de cada archivo: con qué se hace y de cuántas columnas es.

use crate::undo::TextEdit;
use crate::Document;
use ropey::Rope;

/// Cuántas líneas se miran para adivinarla.
const MAX_LINES: usize = 10_000;
/// Una línea más larga no dice nada de la sangría.
const MAX_LINE_BYTES: usize = 64 * 1024;
/// En orden de preferencia si empatan.
const SIZES: [usize; 7] = [2, 4, 6, 8, 3, 5, 7];
const MAX_SIZE: usize = 8;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Indentation {
    pub tab_size: u8,
    pub insert_spaces: bool,
}

/// Lo que cambia la sangría de una línea a la siguiente.
#[derive(Default)]
struct Step {
    spaces: usize,
    /// No es sangría: se alineó con algo de la línea de arriba.
    is_alignment: bool,
}

fn step(before: (&str, usize), after: (&str, usize)) -> Step {
    let (above, line) = (&before.0.as_bytes()[..before.1], &after.0.as_bytes()[..after.1]);
    let shared = above.iter().zip(line).take_while(|(a, b)| a == b).count();
    let count = |rest: &[u8]| {
        let spaces = rest.iter().filter(|byte| **byte == b' ').count();
        (spaces, rest.len() - spaces)
    };
    let (above_spaces, above_tabs) = count(&above[shared..]);
    let (spaces, tabs) = count(&line[shared..]);
    if (above_spaces > 0 && above_tabs > 0) || (spaces > 0 && tabs > 0) {
        return Step::default();
    }
    let changed = above_spaces.abs_diff(spaces);
    match above_tabs.abs_diff(tabs) {
        0 => {
            let (above, line) = (before.0.as_bytes(), after.0.as_bytes());
            let starts_under_a_word = spaces > 0
                && line.get(spaces).is_some_and(|byte| *byte != b' ')
                && above.get(spaces - 1) == Some(&b' ');
            Step { spaces: changed, is_alignment: changed > 0 && starts_under_a_word && above.last() == Some(&b',') }
        }
        tabs if changed.is_multiple_of(tabs) => Step { spaces: changed / tabs, is_alignment: false },
        _ => Step::default(),
    }
}

impl Indentation {
    fn tab(self) -> usize {
        usize::from(self.tab_size.max(1))
    }

    /// Lo que ocupa `text`, en columnas.
    pub(crate) fn columns(self, text: &str) -> usize {
        text.chars().fold(0, |column, c| if c == '\t' { (column / self.tab() + 1) * self.tab() } else { column + 1 })
    }

    /// El sangrado `whitespace` con `levels` niveles más, de parada en parada.
    pub(crate) fn shifted(self, whitespace: &str, levels: isize) -> String {
        if levels == 0 {
            return whitespace.to_owned();
        }
        let columns = self.columns(whitespace);
        let stops = if levels < 0 {
            columns.div_ceil(self.tab()).saturating_sub(levels.unsigned_abs())
        } else {
            columns / self.tab() + levels.unsigned_abs()
        };
        if self.insert_spaces { " ".repeat(stops * self.tab()) } else { "\t".repeat(stops) }
    }

    /// Lo que falta desde el final de `before` hasta la siguiente parada.
    pub(crate) fn next_stop(self, before: &str) -> String {
        if self.insert_spaces { " ".repeat(self.tab() - self.columns(before) % self.tab()) } else { "\t".to_owned() }
    }

    /// La que usa el texto; lo que no se pueda saber sale de `default`. Hace las mismas cuentas que VS Code.
    pub fn detect(rope: &Rope, default: Self) -> Self {
        let (mut with_tabs, mut with_spaces) = (0usize, 0usize);
        let mut steps = [0usize; MAX_SIZE + 1];
        let mut above = (String::new(), 0);
        for line in rope.lines().take(MAX_LINES).filter(|line| line.len_bytes() <= MAX_LINE_BYTES) {
            let mut text = String::with_capacity(line.len_bytes());
            line.chunks().for_each(|chunk| text.push_str(chunk));
            text.truncate(text.trim_end_matches(['\r', '\n']).len());
            let Some(indent) = text.bytes().position(|byte| byte != b' ' && byte != b'\t') else { continue };
            if text[..indent].contains('\t') {
                with_tabs += 1;
            } else if indent > 1 {
                with_spaces += 1;
            }
            let step = step((&above.0, above.1), (&text, indent));
            if step.is_alignment && !(default.insert_spaces && usize::from(default.tab_size) == step.spaces) {
                continue;
            }
            if let Some(count) = steps.get_mut(step.spaces) {
                *count += 1;
            }
            above = (text, indent);
        }

        let insert_spaces = if with_tabs == with_spaces { default.insert_spaces } else { with_spaces > with_tabs };
        if !insert_spaces {
            return Self { insert_spaces, ..default };
        }
        let mut best = (0, usize::from(default.tab_size));
        for size in SIZES {
            if steps[size] > best.0 {
                best = (steps[size], size);
            }
        }
        // Con sangría de 2 hay muchos saltos de 4, de los que salen dos niveles a la vez.
        if best.1 == 4 && steps[4] > 0 && steps[2] > 0 && steps[2] * 2 >= steps[4] {
            best.1 = 2;
        }
        Self { tab_size: best.1 as u8, insert_spaces }
    }
}

impl Document {
    /// Rehace con espacios o con tabuladores la sangría de todas las líneas.
    pub fn convert_indentation(&mut self, to: Indentation, now_ms: u64) {
        self.finish_composing_text();
        let tab = " ".repeat(usize::from(to.tab_size.max(1)));
        let mut edits = Vec::new();
        let mut start = 0;
        for line in self.rope.lines() {
            let indent: String = line.chars().take_while(|c| *c == ' ' || *c == '\t').collect();
            let converted = if to.insert_spaces { indent.replace('\t', &tab) } else { indent.replace(&tab, "\t") };
            if converted != indent {
                edits.push(TextEdit { start_byte: start, deleted: indent, inserted: converted });
            }
            start += line.len_bytes();
        }
        self.edit_around_cursors(edits, now_ms);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEFAULT: Indentation = Indentation { tab_size: 4, insert_spaces: true };

    fn detected(text: &str) -> (u8, bool) {
        let found = Indentation::detect(&Rope::from_str(text), DEFAULT);
        (found.tab_size, found.insert_spaces)
    }

    #[test]
    fn each_file_says_how_it_is_indented() {
        assert_eq!(detected(""), (4, true));
        assert_eq!(detected("a {\n  b {\n    c\n  }\n}\n"), (2, true));
        assert_eq!(detected("a:\r\n    b:\r\n        c\r\n\r\n    d\r\n"), (4, true));
        assert_eq!(detected("a {\n\tb {\n\t\tc\n\t}\n}\n"), (4, false));
        assert_eq!(detected("a\n   b\n      c\n   d\ne\n   f\n"), (3, true));
        // Dos niveles que se cierran a la vez no hacen que parezca de 4.
        assert_eq!(detected("a\n  b\n    c\nd\n  e\n    f\ng\n"), (2, true));
        // Lo alineado con la línea de arriba no es sangría.
        assert_eq!(detected("let x = 1,\n    y = 2;\nlet z = 1,\n    w = 2;\nif (a) {\n  b\n}\n"), (2, true));
        assert_eq!(detected("/*\n * nota\n * nota\n */\n"), (4, true));
    }

    #[test]
    fn the_indentation_of_the_whole_file_can_change() {
        let mut doc = Document::from_str(1, "a\n\tb  c\n\t\td\te\n");
        doc.convert_indentation(Indentation { tab_size: 2, insert_spaces: true }, 1);
        assert_eq!(doc.full_text(), "a\n  b  c\n    d\te\n");
        doc.convert_indentation(Indentation { tab_size: 2, insert_spaces: false }, 2);
        assert_eq!(doc.full_text(), "a\n\tb  c\n\t\td\te\n");
        doc.undo();
        assert_eq!(doc.full_text(), "a\n  b  c\n    d\te\n");
    }
}
