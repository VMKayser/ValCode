//! Búsqueda dentro de un documento: coincidencias siempre al día con el texto.

use regex::{Regex, RegexBuilder};

/// Lo que se escribe en «Buscar» y sus tres botones.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct FindQuery {
    pub text: String,
    pub case_sensitive: bool,
    pub whole_word: bool,
    pub regex: bool,
}

/// A qué coincidencia ir.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub enum FindStep {
    /// La que empieza en la selección o después: al escribir, la vista no salta de más.
    Nearest,
    Next,
    Previous,
}

#[derive(Copy, Clone, Debug, Default, Eq, PartialEq)]
pub struct FindStatus {
    /// Qué coincidencia está seleccionada, desde 1; 0 = ninguna.
    pub current: u32,
    pub total: u32,
    /// La expresión regular no se entiende.
    pub invalid: bool,
}

#[derive(Clone, Debug, Default)]
pub(crate) struct FindState {
    query: FindQuery,
    /// `None` con la búsqueda vacía o una expresión inválida.
    pattern: Option<Regex>,
    text_revision: u64,
    /// Rangos de bytes, en orden y sin solaparse.
    matches: Vec<(usize, usize)>,
}

impl FindState {
    pub fn matches(&self) -> &[(usize, usize)] {
        &self.matches
    }

    /// Buscan lo mismo.
    pub fn is_like(&self, other: &Self) -> bool {
        let text = |state: &Self| if state.query.case_sensitive { state.query.text.clone() } else { state.query.text.to_lowercase() };
        let options = |state: &Self| (state.query.case_sensitive, state.query.whole_word, state.query.regex);
        options(self) == options(other) && text(self) == text(other)
    }

    /// Vuelve a buscar solo si cambió la consulta o el texto.
    pub fn refresh(&mut self, query: &FindQuery, text_revision: u64, text: impl FnOnce() -> String) {
        if *query != self.query {
            self.query = query.clone();
            self.pattern = compile(query);
        } else if text_revision == self.text_revision {
            return;
        }
        self.text_revision = text_revision;
        self.matches.clear();
        if let Some(pattern) = &self.pattern {
            let text = text();
            let found = pattern.find_iter(&text).map(|m| (m.start(), m.end())).filter(|(s, e)| s < e);
            self.matches.extend(found);
        }
    }

    pub fn status(&self, selection: (usize, usize)) -> FindStatus {
        FindStatus {
            current: self.matches.binary_search(&selection).map_or(0, |idx| idx as u32 + 1),
            total: self.matches.len() as u32,
            invalid: self.pattern.is_none() && !self.query.text.is_empty(),
        }
    }

    /// La coincidencia a la que lleva `step`; al llegar a un extremo da la vuelta.
    pub fn target(&self, step: FindStep, (start, end): (usize, usize)) -> Option<(usize, usize)> {
        let first_from = |byte| self.matches.partition_point(|m| m.0 < byte);
        let idx = match step {
            FindStep::Nearest => first_from(start),
            FindStep::Next => first_from(end),
            FindStep::Previous => match self.matches.partition_point(|m| m.1 <= start) {
                0 => self.matches.len().checked_sub(1)?,
                after => after - 1,
            },
        };
        self.matches.get(idx).or(self.matches.first()).copied()
    }

    /// Lo que se escribe en lugar de `found`. Con expresión regular valen `$1`, `\n` y `\t`.
    pub fn replacement_for(&self, found: &str, replacement: &str) -> String {
        let captures = self.pattern.as_ref().filter(|_| self.query.regex).and_then(|p| p.captures(found));
        let Some(captures) = captures else { return replacement.to_owned() };
        let mut out = String::new();
        let mut chars = replacement.chars().peekable();
        while let Some(c) = chars.next() {
            match (c, chars.peek().copied()) {
                ('$', Some(next)) if next.is_ascii_digit() => {
                    let group = next as usize - '0' as usize;
                    out.push_str(captures.get(group).map_or("", |m| m.as_str()));
                }
                ('$', Some('$')) => out.push('$'),
                ('\\', Some('n')) => out.push('\n'),
                ('\\', Some('t')) => out.push('\t'),
                ('\\', Some('\\')) => out.push('\\'),
                _ => {
                    out.push(c);
                    continue;
                }
            }
            chars.next();
        }
        out
    }
}

fn compile(query: &FindQuery) -> Option<Regex> {
    if query.text.is_empty() {
        return None;
    }
    let mut pattern = if query.regex { query.text.clone() } else { regex::escape(&query.text) };
    if query.whole_word {
        // «\b» junto a un signo exigiría una letra al otro lado: ahí la palabra ya está cortada.
        let is_word = |c: Option<char>| query.regex || c.is_some_and(|c| c.is_alphanumeric() || c == '_');
        let start = if is_word(query.text.chars().next()) { r"\b" } else { "" };
        let end = if is_word(query.text.chars().next_back()) { r"\b" } else { "" };
        pattern = format!("{start}(?:{pattern}){end}");
    }
    RegexBuilder::new(&pattern)
        .case_insensitive(!query.case_sensitive)
        .multi_line(true)
        .crlf(true)
        .build()
        .ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Document;

    fn query(text: &str) -> FindQuery {
        FindQuery { text: text.to_owned(), ..FindQuery::default() }
    }

    fn total(text: &str, query: &FindQuery) -> u32 {
        Document::from_str(1, text).find(query).total
    }

    #[test]
    fn options_narrow_what_matches() {
        let text = "Total total subtotal total_neto\nÑandú ñandú İstanbul";
        assert_eq!(total(text, &query("total")), 4);
        assert_eq!(total(text, &FindQuery { case_sensitive: true, ..query("total") }), 3);
        assert_eq!(total(text, &FindQuery { whole_word: true, ..query("total") }), 2);
        assert_eq!(total(text, &query("ÑANDÚ")), 2);
        assert_eq!(total("a.b axb", &query("a.b")), 1);
        assert_eq!(total("a.b axb", &FindQuery { regex: true, ..query("a.b") }), 2);
        assert_eq!(total("f(x) f(x)y", &FindQuery { whole_word: true, ..query("f(x)") }), 2);
        assert_eq!(total("uno\r\ndos\r\n", &FindQuery { regex: true, ..query("^\\w+$") }), 2);
        assert_eq!(total("aaa", &FindQuery { regex: true, ..query("b*") }), 0);
        assert_eq!(total("aaa", &query("")), 0);
        let mut doc = Document::from_str(1, "a(b");
        assert_eq!(doc.find(&FindQuery { regex: true, ..query("a(") }), FindStatus { invalid: true, ..FindStatus::default() });
        assert_eq!(doc.find(&query("a(")), FindStatus { current: 0, total: 1, invalid: false });
    }

    #[test]
    fn stepping_goes_around_and_counts() {
        let mut doc = Document::from_str(1, "uno dos uno dos uno");
        let q = query("uno");
        let mut go = |step| {
            let current = doc.find_step(&q, step).current;
            (current, doc.selections().primary().start())
        };
        assert_eq!(go(FindStep::Nearest), (1, 0));
        assert_eq!(go(FindStep::Nearest), (1, 0));
        assert_eq!(go(FindStep::Next), (2, 8));
        assert_eq!(go(FindStep::Next), (3, 16));
        assert_eq!(go(FindStep::Next), (1, 0));
        assert_eq!(go(FindStep::Previous), (3, 16));
        assert_eq!(go(FindStep::Previous), (2, 8));

        // Sin coincidencias, la selección no se mueve.
        assert_eq!(doc.find_step(&query("zzz"), FindStep::Next), FindStatus::default());
        assert_eq!(doc.selections().primary().start(), 8);
        // Al completar la palabra se queda en la misma coincidencia.
        doc.click_at(0, 0, 4, false, false, 1);
        doc.find_step(&query("d"), FindStep::Nearest);
        assert_eq!(doc.find_step(&query("dos"), FindStep::Nearest).current, 1);
    }

    #[test]
    fn only_a_short_selection_seeds_the_search() {
        let mut doc = Document::from_str(1, "uno dos\ntres");
        assert_eq!(doc.search_seed(), None);
        doc.find_step(&query("dos"), FindStep::Next);
        assert_eq!(doc.search_seed().as_deref(), Some("dos"));
        doc.select_all();
        assert_eq!(doc.search_seed(), None);
        let mut long = Document::from_str(1, &"x".repeat(201));
        long.select_all();
        assert_eq!(long.search_seed(), None);
    }

    #[test]
    fn matches_follow_the_text_as_it_changes() {
        let mut doc = Document::from_str(1, "uno dos uno");
        let q = query("uno");
        doc.find(&q);
        doc.click_at(0, 0, 4, false, false, 1);
        doc.insert_text("uno y ", 1);
        assert_eq!(doc.find(&q).total, 3);
        assert_eq!(doc.find_matches(), [(0, 3), (6, 9), (14, 17)]);
        doc.undo();
        doc.find(&q);
        assert_eq!(doc.find_matches(), [(0, 3), (8, 11)]);
    }

    #[test]
    fn replacing_one_by_one_shows_each_match_first() {
        let mut doc = Document::from_str(1, "uno dos uno");
        let q = query("uno");
        doc.click_at(0, 2, 4, false, false, 1);
        // La primera vez solo muestra cuál va a cambiar.
        assert_eq!(doc.replace_matches(&q, "tres", false, 1), 0);
        assert_eq!(doc.find(&q).current, 2);
        assert_eq!(doc.replace_matches(&q, "tres", false, 2), 1);
        assert_eq!(doc.full_text(), "uno dos tres");
        assert_eq!(doc.find(&q), FindStatus { current: 1, total: 1, invalid: false });
        assert_eq!(doc.replace_matches(&q, "", true, 3), 1);
        assert_eq!(doc.full_text(), " dos tres");
        assert_eq!(doc.replace_matches(&q, "x", true, 4), 0);
    }

    #[test]
    fn regex_replacements_use_their_groups() {
        let mut doc = Document::from_str(1, "ancho=10; alto=20;");
        let q = FindQuery { regex: true, ..query("(\\w+)=(\\d+);") };
        assert_eq!(doc.replace_matches(&q, "$2:$1$$\\n", true, 1), 2);
        assert_eq!(doc.full_text(), "10:ancho$\n 20:alto$\n");
        // Sin expresión regular, el texto se escribe tal cual.
        assert_eq!(doc.replace_matches(&query("ancho"), "$1\\n", true, 2), 1);
        assert_eq!(doc.full_text(), "10:$1\\n$\n 20:alto$\n");
    }
}
