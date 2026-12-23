//! Lo que pasa al teclear: cerrar solo los paréntesis y comillas, rodear la selección, sangrar la
//! línea nueva y quitar por parejas, con las reglas de cada lenguaje y como lo hace VS Code.

use crate::selection::{is_word_char, Selection, SelectionSet};
use crate::undo::TextEdit;
use crate::Document;
use core_languages::configuration::{AutoClosingPair, EnterIndent, LanguageConfiguration, Pattern, TokenKind};

/// Ante qué letras se cierran los paréntesis y las comillas si el lenguaje no dice otra cosa.
const CLOSE_BRACKETS_BEFORE: &str = "'\"`;:.,=}])> \n\t";
const CLOSE_QUOTES_BEFORE: &str = ";:.,=}])> \n\t";

/// Cuándo se cierra solo: `editor.autoClosingBrackets` y `editor.autoClosingQuotes`.
#[derive(Copy, Clone, Debug, Default, Eq, PartialEq)]
pub enum AutoClosing {
    Always,
    #[default]
    LanguageDefined,
    BeforeWhitespace,
    Never,
}

impl AutoClosing {
    pub fn from_setting(value: &str) -> Self {
        match value {
            "always" => Self::Always,
            "beforeWhitespace" => Self::BeforeWhitespace,
            "never" => Self::Never,
            _ => Self::LanguageDefined,
        }
    }
}

/// Las reglas con las que se teclea en un documento.
pub struct Typing<'a> {
    pub language: &'a LanguageConfiguration,
    pub tab_size: u8,
    pub insert_spaces: bool,
    pub closes_brackets: AutoClosing,
    pub closes_quotes: AutoClosing,
    pub surrounds: bool,
    /// Si la línea nueva sigue las reglas del lenguaje; si no, solo conserva el sangrado.
    pub indents: bool,
    /// Qué sería una letra escrita en ese byte.
    pub token_at: &'a dyn Fn(usize) -> TokenKind,
}

impl Typing<'_> {
    fn columns(&self, whitespace: &str) -> usize {
        let tab = usize::from(self.tab_size.max(1));
        whitespace.chars().fold(0, |column, c| if c == '\t' { (column / tab + 1) * tab } else { column + 1 })
    }

    /// El sangrado `whitespace` con `levels` niveles más, escrito con tabuladores o espacios.
    fn shifted(&self, whitespace: &str, levels: isize) -> String {
        if levels == 0 {
            return whitespace.to_owned();
        }
        let tab = usize::from(self.tab_size.max(1));
        let columns = self.columns(whitespace);
        let columns = if levels < 0 {
            (columns.div_ceil(tab).saturating_sub(levels.unsigned_abs())) * tab
        } else {
            (columns / tab + levels.unsigned_abs()) * tab
        };
        if self.insert_spaces {
            " ".repeat(columns)
        } else {
            "\t".repeat(columns / tab)
        }
    }
}

/// Un cierre que se escribió solo: escribirlo encima lo salta y borrar su apertura se lo lleva.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct AutoClosed {
    /// Donde acaba la apertura.
    open_end: usize,
    close_start: usize,
    length: usize,
}

impl AutoClosed {
    /// Se corre con una edición de `[start, old_end)` que acaba en `new_end`. `false` si lo tocó.
    pub(crate) fn apply_edit(&mut self, start: usize, old_end: usize, new_end: usize) -> bool {
        let shift = |at: usize| at - old_end + new_end;
        if old_end < self.open_end || (old_end == self.open_end && start < self.open_end) {
            // Cambió la apertura, salvo que todo quedara antes de ella.
            if old_end == self.open_end {
                return false;
            }
            self.open_end = shift(self.open_end);
            self.close_start = shift(self.close_start);
        } else if start >= self.open_end && old_end <= self.close_start {
            self.close_start = shift(self.close_start);
        } else if start < self.close_start + self.length {
            return false;
        }
        true
    }
}

fn leading_whitespace(line: &str) -> &str {
    &line[..line.len() - line.trim_start_matches([' ', '\t']).len()]
}

fn is_quote(c: char) -> bool {
    matches!(c, '"' | '\'' | '`')
}

impl Document {
    /// Escribe lo que tecleó la persona. Con más de una letra (una palabra del teclado en pantalla, un
    /// texto pegado) no aplica ninguna regla.
    pub fn type_text(&mut self, text: &str, typing: &Typing, now_ms: u64) {
        let mut letters = text.chars();
        let letter = letters.next().filter(|_| letters.next().is_none());
        let Some(letter) = letter.filter(|_| self.composing_range().is_none()) else {
            return self.insert_text(text, now_ms);
        };
        self.forget_far_closings();
        let has_done = if letter == '\n' {
            self.type_newline(typing, now_ms)
        } else {
            self.surround(letter, typing, now_ms)
                || self.skip_closing(letter)
                || self.type_with_closing(letter, typing, now_ms)
                || self.type_reindenting(letter, typing, now_ms)
        };
        if !has_done {
            self.insert_text(text, now_ms);
        }
    }

    /// Los cierres que ya no tienen un cursor dentro son texto como otro cualquiera.
    fn forget_far_closings(&mut self) {
        let heads: Vec<usize> = self.selections.ranges.iter().map(|sel| sel.head.0).collect();
        self.auto_closed.retain(|closed| heads.iter().any(|head| (closed.open_end..=closed.close_start).contains(head)));
    }

    fn surround(&mut self, letter: char, typing: &Typing, now_ms: u64) -> bool {
        let pair = typing.language.surrounding.iter().find(|(open, _)| open.chars().eq([letter]));
        let Some((open, close)) = pair.filter(|_| typing.surrounds) else { return false };
        let texts: Vec<String> = self.selections.ranges.iter().map(|sel| self.slice_bytes_to_string(sel.start(), sel.end())).collect();
        let is_quote_over_quote = |text: &str| is_quote(letter) && text.chars().count() == 1 && text.starts_with(is_quote);
        if texts.iter().any(|text| text.trim().is_empty() || is_quote_over_quote(text)) {
            return false;
        }
        let mut selected = Vec::with_capacity(texts.len());
        let mut edits = Vec::with_capacity(texts.len());
        for (sel, text) in self.selections.ranges.iter().zip(texts) {
            // Lo seleccionado sigue seleccionado, corrido por lo que se añadió antes.
            let shift = (open.len() + close.len()) * edits.len() + open.len();
            selected.push(Selection::new(sel.anchor.0 + shift, sel.head.0 + shift));
            edits.push(TextEdit { start_byte: sel.start(), inserted: format!("{open}{text}{close}"), deleted: text });
        }
        let primary_index = self.selections.primary_index;
        self.apply_edits_as_transaction(edits, now_ms, false);
        self.select_after_edit(SelectionSet { ranges: selected, primary_index });
        true
    }

    /// Escribir un cierre que ya está puesto solo lo salta.
    fn skip_closing(&mut self, letter: char) -> bool {
        let is_next = |sel: &Selection| {
            let closing = self.auto_closed.iter().find(|closed| closed.close_start == sel.head.0 && closed.length == letter.len_utf8());
            let text = closing.map(|closed| self.slice_bytes_to_string(closed.close_start, closed.close_start + closed.length));
            let is_escaped = is_quote(letter) && sel.head.0 > 0 && self.rope().get_byte(sel.head.0 - 1) == Some(b'\\');
            sel.is_empty() && !is_escaped && text.is_some_and(|text| text.chars().eq([letter]))
        };
        if !self.selections.ranges.iter().all(is_next) {
            return false;
        }
        let heads: Vec<usize> = self.selections.ranges.iter().map(|sel| sel.head.0).collect();
        self.auto_closed.retain(|closed| !heads.contains(&closed.close_start));
        self.selections.ranges = heads.iter().map(|head| Selection::caret(head + letter.len_utf8())).collect();
        self.version += 1;
        true
    }

    fn type_with_closing(&mut self, letter: char, typing: &Typing, now_ms: u64) -> bool {
        let Some(close) = self.closing_for(letter, typing) else { return false };
        let edits = self.selections.ranges.iter().map(|sel| TextEdit {
            start_byte: sel.head.0,
            deleted: String::new(),
            inserted: format!("{letter}{close}"),
        });
        let edits: Vec<TextEdit> = edits.collect();
        let carets = vec![letter.len_utf8(); edits.len()];
        self.apply_edits_with_caret_offsets(edits, &carets, now_ms, false);
        for sel in &self.selections.ranges {
            self.auto_closed.push(AutoClosed { open_end: sel.head.0, close_start: sel.head.0, length: close.len() });
        }
        true
    }

    /// Con qué se cierra lo que abre `letter`, si se puede en todos los cursores.
    fn closing_for(&self, letter: char, typing: &Typing) -> Option<String> {
        let when = if is_quote(letter) { typing.closes_quotes } else { typing.closes_brackets };
        if when == AutoClosing::Never || self.selections.ranges.iter().any(|sel| !sel.is_empty()) {
            return None;
        }
        let pairs = &typing.language.auto_closing;
        let heads = || self.selections.ranges.iter().map(|sel| sel.head.0);
        let sides: Vec<(String, String)> = heads().map(|head| self.line_around(head)).collect();
        // La más larga que acabe con esta letra: tras una `f`, `f"` antes que `"`.
        let opens = |pair: &&AutoClosingPair| {
            let start = pair.open.strip_suffix(letter);
            start.is_some_and(|start| sides.iter().all(|(before, _)| before.ends_with(start)))
        };
        let pair = pairs.iter().filter(opens).max_by_key(|pair| pair.open.len())?;
        // `(*` cierra con `*)`, pero tras teclear `(` el `)` ya está puesto.
        let is_inside = |inner: &&AutoClosingPair| {
            pair.open.len() > 1 && inner.open != pair.open && pair.open.contains(&inner.open) && pair.close.ends_with(&inner.close)
        };
        let inner = pairs.iter().filter(is_inside).max_by_key(|inner| inner.open.len()).map_or("", |inner| &inner.close);

        let before = match when {
            AutoClosing::BeforeWhitespace => " \t",
            _ if typing.language.auto_close_before.is_some() => typing.language.auto_close_before.as_deref().unwrap_or_default(),
            _ if is_quote(letter) => CLOSE_QUOTES_BEFORE,
            _ => CLOSE_BRACKETS_BEFORE,
        };
        for (head, (text_before, text_after)) in heads().zip(&sides) {
            let is_before_closing = !pairs.iter().any(|p| text_after.starts_with(&p.open)) && pairs.iter().any(|p| text_after.starts_with(&p.close));
            let fits = when == AutoClosing::Always || text_after.chars().next().is_none_or(|next| before.contains(next));
            // Tras una letra es un apóstrofo, o el final de algo que empezó antes.
            let ends_word = pair.open.len() == 1 && matches!(letter, '"' | '\'') && text_before.ends_with(is_word_char);
            if !(fits || is_before_closing) || (ends_word && when != AutoClosing::Always) || pair.not_in.contains(&(typing.token_at)(head)) {
                return None;
            }
        }
        let is_inner_present = sides.iter().all(|(_, after)| after.starts_with(inner));
        Some(pair.close[..pair.close.len() - if is_inner_present { inner.len() } else { 0 }].to_owned())
    }

    /// `}` o un `end` al principio de una línea la ponen a la altura de lo que cierran.
    fn type_reindenting(&mut self, letter: char, typing: &Typing, now_ms: u64) -> bool {
        if !typing.indents || self.selections.ranges.iter().any(|sel| !sel.is_empty()) {
            return false;
        }
        let mut edits = Vec::with_capacity(self.selections.ranges.len());
        for sel in &self.selections.ranges {
            let head = sel.head.0;
            let (before, after) = self.line_around(head);
            let indent = leading_whitespace(&before);
            let typed = format!("{before}{letter}");
            let closes = |(_, close): &&(String, String)| close.chars().eq([letter]);
            let bracket = typing.language.brackets.iter().find(closes).filter(|_| indent.len() == before.len());
            let wanted = if let Some((open, close)) = bracket {
                self.line_opening(head, open, close).map(|line| leading_whitespace(&line).to_owned())
            } else {
                let decrease = typing.language.decrease_indent.as_ref();
                let starts_closing = |rule: &&Pattern| {
                    rule.matches(&format!("{typed}{after}")) && !rule.matches(&format!("{before}{after}"))
                };
                decrease.filter(starts_closing).and_then(|_| {
                    let line = self.byte_to_line_col(head).0;
                    let above = (0..line).rev().filter_map(|line| self.line_text(line)).find(|text| !text.trim().is_empty())?;
                    let has_opened = typing.language.increase_indent.as_ref().is_some_and(|rule| rule.matches(&above));
                    Some(typing.shifted(leading_whitespace(&above), if has_opened { 0 } else { -1 }))
                })
            };
            let Some(wanted) = wanted.filter(|wanted| wanted != indent) else { return false };
            edits.push(TextEdit { start_byte: head - before.len(), inserted: format!("{wanted}{}", &typed[indent.len()..]), deleted: before });
        }
        self.apply_edits_as_transaction(edits, now_ms, false);
        true
    }

    /// La línea donde se abrió lo que se cerraría en `at`.
    fn line_opening(&self, at: usize, open: &str, close: &str) -> Option<String> {
        let (&[open], &[close]) = (open.as_bytes(), close.as_bytes()) else { return None };
        let start = self.bracket_before(at, open, close)?;
        self.line_text(self.byte_to_line_col(start).0)
    }

    fn type_newline(&mut self, typing: &Typing, now_ms: u64) -> bool {
        let ending = self.line_ending().as_str();
        // El sangrado que puso el Intro anterior no se queda en una línea vacía.
        let trims = self.auto_indented == Some(self.text_revision());
        let mut edits = Vec::with_capacity(self.selections.ranges.len());
        let mut carets = Vec::with_capacity(self.selections.ranges.len());
        for sel in &self.selections.ranges {
            let (before, after) = (self.line_around(sel.start()).0, self.line_around(sel.end()).1);
            let line = self.byte_to_line_col(sel.start()).0;
            let previous = line.checked_sub(1).and_then(|line| self.line_text(line)).unwrap_or_default();
            let (indent, kind, append) = self.new_line(typing, sel.start(), &previous, &before, &after);
            let mut inserted = format!("{ending}{indent}{append}");
            carets.push(inserted.len());
            if kind == EnterIndent::IndentOutdent {
                inserted.push_str(ending);
                inserted.push_str(leading_whitespace(&before));
            }
            let is_left_blank = trims && sel.is_empty() && before.trim().is_empty() && after.is_empty();
            let start_byte = if is_left_blank { sel.start() - before.len() } else { sel.start() };
            edits.push(TextEdit { start_byte, deleted: self.slice_bytes_to_string(start_byte, sel.end()), inserted });
        }
        self.apply_edits_with_caret_offsets(edits, &carets, now_ms, false);
        self.auto_indented = Some(self.text_revision());
        true
    }

    /// El sangrado de la línea nueva al partir una en `before` y `after`, y qué se escribe tras él.
    fn new_line(&self, typing: &Typing, at: usize, previous: &str, before: &str, after: &str) -> (String, EnterIndent, String) {
        let language = typing.language;
        let own = leading_whitespace(before).to_owned();
        if !typing.indents {
            return (own, EnterIndent::Same, String::new());
        }
        if let Some(rule) = language.enter_rule(previous, before, after) {
            let kept = &own[..own.len().saturating_sub(rule.remove)];
            // Cada tabulador de la regla es un nivel, se sangre con lo que se sangre.
            let append = rule.append.trim_start_matches('\t');
            let tabs = (rule.append.len() - append.len()) as isize;
            let levels = match rule.indent {
                // ` * ` va a la altura del comentario, no un nivel dentro.
                EnterIndent::IndentOutdent if !rule.append.is_empty() => tabs,
                EnterIndent::Same => tabs,
                EnterIndent::Indent | EnterIndent::IndentOutdent => tabs + 1,
                EnterIndent::Outdent => tabs - 1,
            };
            return (typing.shifted(kept, levels), rule.indent, append.to_owned());
        }
        let (start, end) = (before.trim_end(), after.trim_start());
        if (typing.token_at)(at) == TokenKind::Code {
            if let Some((_, close)) = language.brackets.iter().find(|(open, _)| start.ends_with(open.as_str())) {
                let kind = if end.starts_with(close.as_str()) { EnterIndent::IndentOutdent } else { EnterIndent::Indent };
                return (typing.shifted(&own, 1), kind, String::new());
            }
        }
        let is = |rule: &Option<Pattern>, text: &str| rule.as_ref().is_some_and(|rule| rule.matches(text));
        if is(&language.increase_indent, before) {
            let kind = if is(&language.decrease_indent, end) { EnterIndent::IndentOutdent } else { EnterIndent::Indent };
            return (typing.shifted(&own, 1), kind, String::new());
        }
        if is(&language.indent_next, before) {
            return (typing.shifted(&own, 1), EnterIndent::Indent, String::new());
        }
        if is(&language.indent_next, previous) && !start.is_empty() {
            return (leading_whitespace(previous).to_owned(), EnterIndent::Same, String::new());
        }
        (own, EnterIndent::Same, String::new())
    }

    /// Lo que borra Retroceso en `at`, si no es una letra: la pareja recién cerrada, o el sangrado
    /// hasta el tabulador anterior.
    pub(crate) fn backspace_range(&self, at: usize, tab_size: u8) -> Option<(usize, usize)> {
        let before = self.line_around(at).0;
        if let Some(closed) = self.auto_closed.iter().find(|closed| closed.open_end == at && closed.close_start == at) {
            let open = before.chars().next_back()?;
            return Some((at - open.len_utf8(), at + closed.length));
        }
        if before.is_empty() || !before.bytes().all(|b| b == b' ') {
            return None;
        }
        let tab = usize::from(tab_size.max(1));
        Some((at - ((before.len() - 1) % tab + 1), at))
    }

    /// `Shift+Alt+A` de VS Code: pone o quita un comentario de bloque alrededor de cada selección.
    pub fn toggle_block_comment(&mut self, (open, close): (&str, &str), now_ms: u64) {
        self.finish_composing_text();
        let spans: Vec<(usize, usize)> = self.selections.ranges.iter().map(|sel| (sel.start(), sel.end())).collect();
        self.toggle_comment_around(&spans, open, close, now_ms);
    }

    /// `Ctrl+/` en un lenguaje sin comentario de línea: encierra las líneas enteras.
    pub fn toggle_lines_in_block_comment(&mut self, (open, close): (&str, &str), now_ms: u64) {
        self.finish_composing_text();
        let mut spans: Vec<(usize, usize)> = Vec::new();
        for sel in &self.selections.ranges {
            let (first, last) = (self.byte_to_line_col(sel.start()).0, self.byte_to_line_col(sel.end()).0);
            let first_text = self.line_text(first).unwrap_or_default();
            let start = self.rope().line_to_byte(first) + leading_whitespace(&first_text).len();
            let end = self.rope().line_to_byte(last) + self.line_text(last).unwrap_or_default().trim_end().len();
            if spans.last().is_none_or(|(_, before)| *before < start) {
                spans.push((start, end.max(start)));
            }
        }
        self.toggle_comment_around(&spans, open, close, now_ms);
    }

    fn toggle_comment_around(&mut self, spans: &[(usize, usize)], open: &str, close: &str, now_ms: u64) {
        let mut edits = Vec::with_capacity(spans.len());
        // Lo comentado: dónde empezaba, dónde queda y cuánto mide.
        let mut contents: Vec<(usize, usize, usize)> = Vec::with_capacity(spans.len());
        let mut shift = 0isize;
        let mut changed_to = 0;
        for &(start, end) in spans {
            // Otro cursor ya cambió el comentario en el que está este.
            if start < changed_to {
                continue;
            }
            let (before, after) = (self.line_around(start).0, self.line_around(end).1);
            let text = self.slice_bytes_to_string(start, end);
            let around = before.rfind(open).zip(after.find(close)).filter(|(opens, closes)| {
                !before[opens + open.len()..].contains(close) && !after[..*closes].contains(open)
            });
            // Con el comentario dentro de lo elegido, alrededor, o sin él.
            let (from, to) = match around {
                Some((opens, closes)) if uncommented(&text, open, close).is_none() => {
                    (start - (before.len() - opens), end + closes + close.len())
                }
                _ => (start, end),
            };
            let whole = self.slice_bytes_to_string(from, to);
            let (inserted, content) = match uncommented(&whole, open, close) {
                Some(content) => (content.to_owned(), (from + whole.find(content).unwrap_or(0), from, content.len())),
                None => (format!("{open} {text} {close}"), (start, start + open.len() + 1, text.len())),
            };
            changed_to = to;
            contents.push((content.0, content.1.saturating_add_signed(shift), content.2));
            shift += inserted.len() as isize - (to - from) as isize;
            edits.push(TextEdit { start_byte: from, deleted: whole, inserted });
        }
        let moved = |at: usize| {
            let content = contents.iter().rev().find(|(old, _, _)| *old <= at).or(contents.first());
            content.map_or(at, |(old, new, length)| new + at.saturating_sub(*old).min(*length))
        };
        let ranges = self.selections.ranges.iter().map(|sel| Selection::new(moved(sel.anchor.0), moved(sel.head.0))).collect();
        let selected = SelectionSet { ranges, primary_index: self.selections.primary_index };
        self.apply_edits_as_transaction(edits, now_ms, false);
        self.select_after_edit(selected);
    }

    /// Lo que hay en la línea de `at` a cada lado.
    pub(crate) fn line_around(&self, at: usize) -> (String, String) {
        let (line, byte) = self.byte_to_line_col(at);
        let text = self.line_text(line).unwrap_or_default();
        let (before, after) = text.split_at(byte.min(text.len()));
        (before.to_owned(), after.to_owned())
    }

    fn select_after_edit(&mut self, mut selected: SelectionSet) {
        selected.normalize();
        self.history.amend_selection(&selected);
        self.selections = selected;
    }
}

/// Lo que hay dentro de un comentario de bloque, sin el espacio que lo separa.
fn uncommented<'a>(text: &'a str, open: &str, close: &str) -> Option<&'a str> {
    let inside = text.trim().strip_prefix(open)?.strip_suffix(close)?;
    let inside = inside.strip_prefix(' ').unwrap_or(inside);
    Some(inside.strip_suffix(' ').unwrap_or(inside))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    /// Teclea `keys` donde está `|` y devuelve el texto con el cursor; `<` borra y lo demás se escribe.
    fn typed(config: &Value, start: &str, keys: &str) -> String {
        let language = LanguageConfiguration::parse(config.as_object().unwrap());
        // Para la prueba, lo que va detrás de una comilla o de `//` en su línea es texto o comentario.
        let source = std::cell::RefCell::new(String::new());
        let token_at = |at: usize| {
            let text = source.borrow();
            let line = text[..at].rsplit('\n').next().unwrap_or_default();
            if line.contains("//") {
                TokenKind::Comment
            } else if line.matches('"').count() % 2 == 1 {
                TokenKind::String
            } else {
                TokenKind::Code
            }
        };
        let typing = Typing {
            language: &language,
            tab_size: 4,
            insert_spaces: true,
            closes_brackets: AutoClosing::default(),
            closes_quotes: AutoClosing::default(),
            surrounds: true,
            indents: true,
            token_at: &token_at,
        };
        let mut cursors: Vec<usize> = start.match_indices('|').enumerate().map(|(i, (at, _))| at - i).collect();
        let mut doc = Document::from_str(1, &start.replace('|', ""));
        if start.contains("||") {
            // `||texto||` es una selección.
            cursors = vec![cursors[0], cursors[2]];
            doc.selections = SelectionSet { ranges: vec![Selection::new(cursors[0], cursors[1])], primary_index: 0 };
        } else {
            doc.selections = SelectionSet { ranges: cursors.iter().map(|at| Selection::caret(*at)).collect(), primary_index: 0 };
        }
        for (i, key) in keys.chars().enumerate() {
            source.replace(doc.full_text());
            if key == '<' {
                doc.type_backspace(4, i as u64);
            } else {
                doc.type_text(&key.to_string(), &typing, i as u64);
            }
        }
        let mut out = doc.full_text();
        for sel in doc.selections.ranges.iter().rev() {
            out.insert(sel.end(), '|');
            if !sel.is_empty() {
                out.insert(sel.start(), '|');
            }
        }
        let after = doc.full_text();
        while doc.undo() {}
        assert_eq!(doc.full_text(), start.replace('|', ""), "deshacer");
        while doc.redo() {}
        assert_eq!(doc.full_text(), after, "rehacer");
        out
    }

    fn braces() -> Value {
        json!({
            "comments": { "lineComment": "//", "blockComment": ["/*", "*/"] },
            "brackets": [["{", "}"], ["[", "]"], ["(", ")"]],
            "autoClosingPairs": [
                ["{", "}"], ["(", ")"], ["${", "}"],
                { "open": "\"", "close": "\"", "notIn": ["string", "comment"] },
                { "open": "'", "close": "'", "notIn": ["string", "comment"] },
                { "open": "/*", "close": "*/", "notIn": ["string"] }, { "open": "/**", "close": " */", "notIn": ["string"] }
            ],
            "surroundingPairs": [["(", ")"], ["\"", "\""], ["'", "'"]],
            "onEnterRules": [
                { "beforeText": "^\\s*/\\*\\*(?!/)([^*]|\\*(?!/))*$", "afterText": "^\\s*\\*/$",
                  "action": { "indent": "indentOutdent", "appendText": " * " } },
                { "beforeText": "^(\\t|[ ])*[ ]\\*([ ]([^*]|\\*(?!/))*)?$", "action": { "indent": "none", "appendText": "* " } },
                { "beforeText": "^(\\t|[ ])*[ ]\\*/\\s*$", "action": { "indent": "none", "removeText": 1 } },
                { "beforeText": "^.*\\([^\\)]*$", "afterText": "^\\s*\\).*$", "action": { "indent": "indentOutdent", "appendText": "\t" } }
            ],
            "indentationRules": { "indentNextLinePattern": "^\\s*(if|for)\\s*\\(.*\\)\\s*$" }
        })
    }

    #[test]
    fn brackets_and_quotes_close_by_themselves() {
        let config = braces();
        let typed = |start: &str, keys: &str| typed(&config, start, keys);
        assert_eq!(typed("|", "f(\"a\")"), "f(\"a\")|");
        assert_eq!(typed("|", "f(<"), "f|");
        assert_eq!(typed("|", "f(x<<"), "f|");
        // Ante una palabra no se cierra, ante otro cierre sí.
        assert_eq!(typed("|uno", "("), "(|uno");
        assert_eq!(typed("[|]", "("), "[(|)]");
        // Ni un apóstrofo, ni en un comentario, ni una comilla que cierra un texto.
        assert_eq!(typed("|", "don't"), "don't|");
        assert_eq!(typed("// |", "'a"), "// 'a|");
        assert_eq!(typed("\"a|", "\""), "\"a\"|");
        assert_eq!(typed("\"a|", "("), "\"a(|)");
        // Un cierre que ya estaba no se salta, y el que sigue a `$` no se pone dos veces.
        assert_eq!(typed("(|)", ")"), "()|)");
        assert_eq!(typed("|", "${"), "${|}");
        assert_eq!(typed("|", "\"\\\""), "\"\\\"|\"");
        assert_eq!(typed("|\n|", "(a)"), "(a)|\n(a)|");
    }

    #[test]
    fn typing_over_a_selection_surrounds_it() {
        let config = braces();
        assert_eq!(typed(&config, "a ||uno||", "("), "a (|uno|)");
        assert_eq!(typed(&config, "a ||uno||", "\"'"), "a \"'|uno|'\"");
        assert_eq!(typed(&config, "a ||uno||", "x"), "a x|");
        assert_eq!(typed(&config, "||  ||", "("), "(|");
    }

    #[test]
    fn enter_follows_the_language() {
        let config = braces();
        let typed = |start: &str, keys: &str| typed(&config, start, keys);
        assert_eq!(typed("  |", "{\nx\n}"), "  {\n    x\n  }|\n  }");
        assert_eq!(typed("|", "{\n"), "{\n    |\n}");
        assert_eq!(typed("f(a, {|", "\n"), "f(a, {\n    |");
        assert_eq!(typed("  f|", "(\na"), "  f(\n    a|\n  )");
        assert_eq!(typed("    a|", "\n\nb"), "    a\n\n    b|");
        assert_eq!(typed("if (a)|", "\nb\nc"), "if (a)\n    b\nc|");
        // Documentación: `/**`, Intro, y al acabar `*/` se quita el espacio de más.
        assert_eq!(typed("  |", "/**\nx\ny"), "  /**\n   * x\n   * y|\n   */");
        assert_eq!(typed("   */|", "\n"), "   */\n  |");
    }

    #[test]
    fn closing_words_and_brackets_go_back_to_their_opening() {
        let config = braces();
        assert_eq!(typed(&config, "  a {\n      |", "}"), "  a {\n  }|");
        let words = json!({
            "brackets": [["(", ")"]],
            "indentationRules": { "increaseIndentPattern": "\\bthen\\s*$", "decreaseIndentPattern": "^\\s*(end|else)\\b" }
        });
        assert_eq!(typed(&words, "if a then|", "\nb\nend"), "if a then\n    b\nend|");
        assert_eq!(typed(&words, "if a then|", "\nend"), "if a then\nend|");
    }

    #[test]
    fn backspace_goes_back_one_tab_stop() {
        let config = braces();
        assert_eq!(typed(&config, "      |x", "<"), "    |x");
        assert_eq!(typed(&config, "    |x", "<"), "|x");
        assert_eq!(typed(&config, "a    |", "<"), "a   |");
    }

    #[test]
    fn block_comments_come_and_go_keeping_the_selection() {
        let mut doc = Document::from_str(1, "  uno dos\ntres");
        let state = |doc: &Document| (doc.full_text(), doc.selections.ranges[0].start(), doc.selections.ranges[0].end());
        doc.selections = SelectionSet { ranges: vec![Selection::new(6, 9)], primary_index: 0 };
        doc.toggle_block_comment(("/*", "*/"), 1);
        assert_eq!(state(&doc), ("  uno /* dos */\ntres".to_owned(), 9, 12));
        doc.toggle_block_comment(("/*", "*/"), 2);
        assert_eq!(state(&doc), ("  uno dos\ntres".to_owned(), 6, 9));
        doc.toggle_lines_in_block_comment(("<!--", "-->"), 3);
        assert_eq!(state(&doc), ("  <!-- uno dos -->\ntres".to_owned(), 11, 14));
        doc.toggle_lines_in_block_comment(("<!--", "-->"), 4);
        assert_eq!(state(&doc), ("  uno dos\ntres".to_owned(), 6, 9));
        doc.selections = SelectionSet::single(0);
        doc.toggle_block_comment(("/*", "*/"), 5);
        assert_eq!(state(&doc), ("/*  */  uno dos\ntres".to_owned(), 3, 3));
        doc.toggle_block_comment(("/*", "*/"), 6);
        assert_eq!(doc.full_text(), "  uno dos\ntres");

        // Con dos cursores en cualquier parte del mismo comentario se quita una vez.
        let mut doc = Document::from_str(1, "a /* bcd */ e /* f */");
        doc.selections = SelectionSet { ranges: vec![Selection::new(6, 6), Selection::new(8, 8)], primary_index: 0 };
        doc.toggle_block_comment(("/*", "*/"), 1);
        assert_eq!(doc.full_text(), "a bcd e /* f */");
        assert_eq!(doc.selections.ranges.iter().map(|sel| sel.head.0).collect::<Vec<_>>(), [3, 5]);
        // Entre dos comentarios no se está dentro de ninguno.
        doc.selections = SelectionSet::single(7);
        doc.toggle_block_comment(("/*", "*/"), 3);
        assert_eq!(doc.full_text(), "a bcd e/*  */ /* f */");
    }
}
