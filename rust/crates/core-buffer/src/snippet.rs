//! Plantillas de código con huecos, en la sintaxis de VS Code y de los servidores de lenguaje:
//! `for (${1:i} of ${2|a,b|}) { $0 }`, con variables (`$TM_FILENAME`) y transformaciones.

use crate::selection::{word_bounds_at, Selection, SelectionSet};
use crate::undo::TextEdit;
use crate::Document;
use fancy_regex::{Captures, Regex};
use std::sync::Arc;

/// Una plantilla ya analizada.
#[derive(Clone, Debug, Default)]
pub struct Snippet {
    nodes: Vec<Node>,
}

#[derive(Clone, Debug)]
enum Node {
    Text(String),
    Stop { index: u32, default: Vec<Node>, choices: Arc<[String]>, transform: Option<Arc<Transform>> },
    Variable { name: String, default: Vec<Node>, transform: Option<Arc<Transform>> },
}

/// `/expresión/formato/opciones`
#[derive(Debug)]
struct Transform {
    regex: Option<Regex>,
    is_global: bool,
    format: Vec<Format>,
}

#[derive(Debug)]
enum Format {
    Text(String),
    Group { index: usize, case: String, present: Option<String>, absent: Option<String> },
}

impl Snippet {
    pub fn parse(body: &str) -> Self {
        Self { nodes: Parser { rest: body }.nodes(None) }
    }

    /// Cómo queda antes de rellenarla, para enseñarla.
    pub fn preview(&self) -> String {
        fn write(nodes: &[Node], out: &mut String) {
            for node in nodes {
                match node {
                    Node::Text(text) => out.push_str(text),
                    Node::Stop { default, .. } | Node::Variable { default, .. } => write(default, out),
                }
            }
        }
        let mut out = String::new();
        write(&self.nodes, &mut out);
        out
    }
}

struct Parser<'a> {
    rest: &'a str,
}

impl<'a> Parser<'a> {
    fn eat(&mut self, text: &str) -> bool {
        self.rest.strip_prefix(text).map(|rest| self.rest = rest).is_some()
    }

    fn eat_while(&mut self, accepts: impl Fn(char) -> bool) -> &'a str {
        let end = self.rest.find(|c| !accepts(c)).unwrap_or(self.rest.len());
        let (found, rest) = self.rest.split_at(end);
        self.rest = rest;
        found
    }

    fn next_char(&mut self) -> Option<char> {
        let c = self.rest.chars().next()?;
        self.rest = &self.rest[c.len_utf8()..];
        Some(c)
    }

    /// Lo que sigue a una `\`, si es de lo que se puede escapar.
    fn escaped(&mut self, escapable: &str) -> char {
        match self.rest.chars().next().filter(|c| escapable.contains(*c)) {
            Some(c) => {
                self.next_char();
                c
            }
            None => '\\',
        }
    }

    /// Hasta `end`, que queda sin leer, o hasta el final.
    fn nodes(&mut self, end: Option<char>) -> Vec<Node> {
        let mut nodes = Vec::new();
        let mut text = String::new();
        while let Some(c) = self.rest.chars().next().filter(|c| Some(*c) != end) {
            self.next_char();
            match c {
                '\\' => text.push(self.escaped("$}\\")),
                '$' => match self.after_dollar() {
                    Some(node) => {
                        if !text.is_empty() {
                            nodes.push(Node::Text(std::mem::take(&mut text)));
                        }
                        nodes.push(node);
                    }
                    None => text.push('$'),
                },
                c => text.push(c),
            }
        }
        if !text.is_empty() {
            nodes.push(Node::Text(text));
        }
        nodes
    }

    /// Un hueco o una variable; si no lo es, no se lee nada.
    fn after_dollar(&mut self) -> Option<Node> {
        let before = self.rest;
        let node = self.stop_or_variable();
        if node.is_none() {
            self.rest = before;
        }
        node
    }

    fn stop_or_variable(&mut self) -> Option<Node> {
        let is_braced = self.eat("{");
        let digits = self.eat_while(|c| c.is_ascii_digit());
        let name = if digits.is_empty() { self.eat_while(|c| c.is_ascii_alphanumeric() || c == '_') } else { "" };
        if digits.is_empty() && name.is_empty() {
            return None;
        }
        let (mut default, mut choices, mut transform) = (Vec::new(), Vec::new(), None);
        if is_braced {
            if self.eat(":") {
                default = self.nodes(Some('}'));
            } else if !digits.is_empty() && self.eat("|") {
                choices = self.choices()?;
                default = choices.first().map(|choice| Node::Text(choice.clone())).into_iter().collect();
            } else if self.eat("/") {
                transform = Some(Arc::new(self.transform()?));
            }
            if !self.eat("}") {
                return None;
            }
        }
        Some(match digits.parse() {
            Ok(index) => Node::Stop { index, default, choices: choices.into(), transform },
            Err(_) if !digits.is_empty() => return None,
            Err(_) => Node::Variable { name: name.to_owned(), default, transform },
        })
    }

    fn choices(&mut self) -> Option<Vec<String>> {
        let mut choices = vec![String::new()];
        loop {
            match self.next_char()? {
                '|' => return Some(choices),
                ',' => choices.push(String::new()),
                '\\' => choices.last_mut()?.push(self.escaped(",|\\$}")),
                c => choices.last_mut()?.push(c),
            }
        }
    }

    fn transform(&mut self) -> Option<Transform> {
        let mut source = String::new();
        loop {
            match self.next_char()? {
                '/' => break,
                '\\' if self.eat("/") => source.push('/'),
                '\\' => source.extend(['\\', self.next_char()?]),
                c => source.push(c),
            }
        }
        let mut format = Vec::new();
        let mut text = String::new();
        loop {
            match self.next_char()? {
                '/' => break,
                '\\' => text.push(self.escaped("$}\\/")),
                '$' => {
                    let before = self.rest;
                    match self.group() {
                        Some(group) => {
                            format.extend([Format::Text(std::mem::take(&mut text)), group]);
                        }
                        None => {
                            self.rest = before;
                            text.push('$');
                        }
                    }
                }
                c => text.push(c),
            }
        }
        format.push(Format::Text(text));
        let options = self.eat_while(|c| c != '}');
        let flags: String = options.chars().filter(|c| "ims".contains(*c)).collect();
        let source = if flags.is_empty() { source } else { format!("(?{flags}){source}") };
        Some(Transform { regex: Regex::new(&source).ok(), is_global: options.contains('g'), format })
    }

    /// `$1`, `${1:/upcase}`, `${1:+si}`, `${1:?si:no}` o `${1:-no}`.
    fn group(&mut self) -> Option<Format> {
        let is_braced = self.eat("{");
        let index = self.eat_while(|c| c.is_ascii_digit()).parse().ok()?;
        let (mut case, mut present, mut absent) = (String::new(), None, None);
        if is_braced && self.eat(":") {
            if self.eat("/") {
                case = self.eat_while(|c| c.is_ascii_alphabetic()).to_owned();
            } else if self.eat("+") {
                present = Some(self.until("}")?);
            } else if self.eat("?") {
                present = Some(self.until(":")?);
                self.eat(":");
                absent = Some(self.until("}")?);
            } else {
                self.eat("-");
                absent = Some(self.until("}")?);
            }
        }
        (!is_braced || self.eat("}")).then_some(Format::Group { index, case, present, absent })
    }

    /// El texto hasta `end`, que queda sin leer.
    fn until(&mut self, end: &str) -> Option<String> {
        let mut text = String::new();
        while !self.rest.starts_with(end) {
            match self.next_char()? {
                '\\' => text.push(self.escaped("$}\\:/")),
                c => text.push(c),
            }
        }
        Some(text)
    }
}

impl Transform {
    fn apply(&self, value: &str) -> String {
        let Some(regex) = &self.regex else { return value.to_owned() };
        let mut out = String::new();
        let mut from = 0;
        let limit = if self.is_global { usize::MAX } else { 1 };
        for found in regex.captures_iter(value).take(limit).map_while(Result::ok) {
            let Some(whole) = found.get(0) else { break };
            out.push_str(&value[from..whole.start()]);
            self.write(Some(&found), &mut out);
            from = whole.end();
        }
        let has_absent = self.format.iter().any(|part| matches!(part, Format::Group { absent: Some(_), .. }));
        if out.is_empty() && from == 0 && has_absent && !regex.is_match(value).unwrap_or(true) {
            self.write(None, &mut out);
            return out;
        }
        out + &value[from..]
    }

    fn write(&self, found: Option<&Captures>, out: &mut String) {
        for part in &self.format {
            match part {
                Format::Text(text) => out.push_str(text),
                Format::Group { index, case, present, absent } => {
                    let text = found.and_then(|found| found.get(*index)).map(|m| m.as_str()).filter(|text| !text.is_empty());
                    match (text, present, absent) {
                        (Some(_), Some(present), _) => out.push_str(present),
                        (None, _, Some(absent)) => out.push_str(absent),
                        (Some(text), None, _) => out.push_str(&change_case(text, case)),
                        (None, _, None) => {}
                    }
                }
            }
        }
    }
}

fn change_case(text: &str, case: &str) -> String {
    let words = || text.split(|c: char| !c.is_ascii_alphanumeric()).filter(|word| !word.is_empty());
    match case {
        "upcase" => text.to_uppercase(),
        "downcase" => text.to_lowercase(),
        "capitalize" => with_first(text, char::to_ascii_uppercase),
        "pascalcase" => words().map(|word| with_first(word, char::to_ascii_uppercase)).collect(),
        "camelcase" => with_first(&change_case(text, "pascalcase"), char::to_ascii_lowercase),
        "snakecase" => separated(text, '_'),
        "kebabcase" => separated(text, '-'),
        _ => text.to_owned(),
    }
}

fn with_first(text: &str, change: impl Fn(&char) -> char) -> String {
    let mut chars = text.chars();
    chars.next().map(|first| change(&first)).into_iter().chain(chars).collect()
}

fn separated(text: &str, separator: char) -> String {
    let mut out = String::new();
    let mut was_lower = false;
    for c in text.chars() {
        if c.is_uppercase() && was_lower {
            out.push(separator);
        }
        was_lower = c.is_lowercase();
        out.extend(if c.is_whitespace() || c == '_' || c == '-' { separator } else { c }.to_lowercase());
    }
    out
}

/// Lo que se sabe de una variable: ninguno si no existe, y vacío si no tiene valor aquí.
pub type VariableValue = Option<String>;

/// Dónde y cómo se inserta una plantilla.
pub struct SnippetPlace<'a> {
    /// Bytes de antes del cursor que se cambian por ella: lo ya escrito de su nombre.
    pub overwrite_before: usize,
    pub overwrite_after: usize,
    pub tab_size: u8,
    pub insert_spaces: bool,
    pub variable: &'a dyn Fn(&str) -> VariableValue,
}

/// Una plantilla con los huecos en su sitio.
#[derive(Default)]
struct Rendered {
    text: String,
    stops: Vec<LiveStop>,
}

/// Un hueco que está en el documento.
#[derive(Clone, Debug)]
struct LiveStop {
    index: u32,
    start: usize,
    end: usize,
    /// Los que lo contienen, por su posición en la lista.
    parents: Vec<usize>,
    choices: Arc<[String]>,
    transform: Option<Arc<Transform>>,
    is_alive: bool,
}

/// Una plantilla recién insertada: `Tab` va de hueco en hueco.
#[derive(Clone, Debug)]
pub(crate) struct SnippetSession {
    /// En el orden del texto, cada uno detrás de los que lo contienen.
    stops: Vec<LiveStop>,
    current: u32,
}

/// Escribe los nodos y anota los huecos.
struct Renderer<'a> {
    ending: &'a str,
    indent: &'a str,
    /// Por qué se cambia cada tabulador del principio de una línea.
    tab: &'a str,
    variable: &'a dyn Fn(&str) -> VariableValue,
    out: Rendered,
    parents: Vec<usize>,
    /// El contenido de cada número de hueco, para los que se repiten.
    defaults: Vec<(u32, Vec<Node>)>,
    next_index: u32,
}

impl Renderer<'_> {
    fn write(&mut self, nodes: &[Node]) {
        for node in nodes {
            match node {
                Node::Text(text) => self.write_text(text),
                Node::Stop { index, default, choices, transform } => {
                    let mirrored = default.is_empty().then(|| self.defaults.iter().find(|(i, _)| i == index)).flatten();
                    let content = mirrored.map_or_else(|| default.clone(), |(_, nodes)| nodes.clone());
                    // Uno que se contiene a sí mismo no acabaría nunca.
                    let is_nested = self.parents.iter().any(|parent| self.out.stops[*parent].index == *index);
                    let (position, before) = (self.out.stops.len(), self.out.text.len());
                    self.write_stop(*index, if is_nested { &[] } else { &content }, choices, transform);
                    if let (Some(transform), true) = (transform, !content.is_empty()) {
                        let changed = transform.apply(&self.out.text[before..]);
                        self.out.text.replace_range(before.., &changed);
                        // Lo transformado es solo texto: los huecos que hubiera dentro ya no están.
                        self.out.stops.truncate(position + 1);
                        self.out.stops[position].end = self.out.text.len();
                    }
                }
                Node::Variable { name, default, transform } => match (self.variable)(name) {
                    Some(value) if value.is_empty() && transform.is_none() => self.write(default),
                    Some(value) => {
                        let value = transform.as_ref().map_or(value.clone(), |transform| transform.apply(&value));
                        self.out.text.push_str(&value);
                    }
                    None => {
                        self.next_index += 1;
                        let content = if default.is_empty() { vec![Node::Text(name.clone())] } else { default.clone() };
                        self.write_stop(self.next_index, &content, &Arc::from([]), &None);
                    }
                },
            }
        }
    }

    fn write_stop(&mut self, index: u32, content: &[Node], choices: &Arc<[String]>, transform: &Option<Arc<Transform>>) {
        let position = self.out.stops.len();
        let start = self.out.text.len();
        self.out.stops.push(LiveStop {
            index,
            start,
            end: start,
            parents: self.parents.clone(),
            choices: choices.clone(),
            transform: transform.clone(),
            is_alive: true,
        });
        self.parents.push(position);
        self.write(content);
        self.parents.pop();
        self.out.stops[position].end = self.out.text.len();
    }

    /// El texto de la plantilla, con las líneas a la altura del cursor.
    fn write_text(&mut self, text: &str) {
        for (i, line) in text.split('\n').enumerate() {
            let line = line.strip_suffix('\r').unwrap_or(line);
            if i > 0 {
                self.out.text.push_str(self.ending);
                self.out.text.push_str(self.indent);
            }
            let rest = if i > 0 { line.trim_start_matches('\t') } else { line };
            (0..line.len() - rest.len()).for_each(|_| self.out.text.push_str(self.tab));
            self.out.text.push_str(rest);
        }
    }
}

/// Los números de hueco que hay y el contenido del primero que lo tenga.
fn collect_defaults(nodes: &[Node], found: &mut Vec<(u32, Vec<Node>)>, highest: &mut u32) {
    for node in nodes {
        let (Node::Stop { default, .. } | Node::Variable { default, .. }) = node else { continue };
        if let Node::Stop { index, .. } = node {
            *highest = (*highest).max(*index);
            if !default.is_empty() && found.iter().all(|(i, _)| i != index) {
                found.push((*index, default.clone()));
            }
        }
        collect_defaults(default, found, highest);
    }
}

impl SnippetSession {
    /// Mueve los huecos con una edición de `[start, old_end)` que acaba en `new_end`.
    pub(crate) fn apply_edit(&mut self, start: usize, old_end: usize, new_end: usize) {
        let moved = |at: usize| at + new_end - old_end;
        let is_origin = |stop: &LiveStop| stop.is_alive && stop.index == self.current && stop.start <= start && old_end <= stop.end;
        let origin = self.stops.iter().position(is_origin);
        let parents = origin.map(|origin| self.stops[origin].parents.clone()).unwrap_or_default();
        for (i, stop) in self.stops.iter_mut().enumerate().filter(|(_, stop)| stop.is_alive) {
            // El hueco en el que se escribe crece también por los bordes, y con él los que lo contienen.
            let grows = Some(i) == origin || parents.contains(&i);
            let is_inside = stop.start <= start && old_end <= stop.end;
            let is_strictly_inside = is_inside && (start < old_end || (stop.start < start && start < stop.end));
            let is_empty = stop.start == stop.end;
            if (grows && is_inside) || (is_strictly_inside && !is_empty) {
                stop.end = moved(stop.end);
            } else if old_end < stop.start || (old_end == stop.start && !(is_empty && origin.is_some_and(|origin| i < origin))) {
                (stop.start, stop.end) = (moved(stop.start), moved(stop.end));
            } else if start < stop.end {
                stop.is_alive = false;
            }
        }
    }

    fn ranges(&self, index: u32) -> Vec<(usize, usize)> {
        self.stops.iter().filter(|stop| stop.is_alive && stop.index == index).map(|stop| (stop.start, stop.end)).collect()
    }

    /// Si todos los cursores están en huecos de ese número.
    fn holds(&self, index: u32, selections: &SelectionSet) -> bool {
        let ranges = self.ranges(index);
        selections.ranges.iter().all(|sel| ranges.iter().any(|(start, end)| *start <= sel.start() && sel.end() <= *end))
    }

    /// Los números en el orden de `Tab`: el cero es el último.
    fn order(&self) -> Vec<u32> {
        let mut indices: Vec<u32> = self.stops.iter().filter(|stop| stop.is_alive).map(|stop| stop.index).collect();
        indices.sort_unstable_by_key(|index| index.wrapping_sub(1));
        indices.dedup();
        indices
    }
}

impl Document {
    /// Inserta una plantilla en cada cursor y elige su primer hueco.
    pub fn insert_snippet(&mut self, snippet: &Snippet, place: &SnippetPlace, now_ms: u64) {
        self.finish_composing_text();
        let (mut defaults, mut highest) = (Vec::new(), 0);
        collect_defaults(&snippet.nodes, &mut defaults, &mut highest);
        let ending = self.line_ending().as_str();
        let tab = if place.insert_spaces { " ".repeat(usize::from(place.tab_size.max(1))) } else { "\t".to_owned() };
        let mut edits = Vec::with_capacity(self.selections.ranges.len());
        let mut stops: Vec<LiveStop> = Vec::new();
        let mut shift = 0isize;
        let overwritten = self.overwritten(place.overwrite_before, place.overwrite_after);
        for (cursor, (sel, (start, end))) in self.selections.ranges.iter().zip(overwritten).enumerate() {
            let (line, byte) = self.byte_to_line_col(sel.start());
            let line_text = self.line_text(line).unwrap_or_default();
            let before = &line_text[..byte.min(line_text.len())];
            let indent = &before[..before.len() - before.trim_start().len()];
            let selected = self.slice_bytes_to_string(sel.start(), sel.end());
            let variable = |name: &str| match name {
                "TM_SELECTED_TEXT" => Some(selected.clone()),
                "TM_CURRENT_LINE" => Some(line_text.clone()),
                "TM_CURRENT_WORD" => {
                    let (from, to) = word_bounds_at(&line_text, before.len());
                    Some(line_text.get(from..to).unwrap_or_default().trim().to_owned())
                }
                "TM_LINE_INDEX" => Some(line.to_string()),
                "TM_LINE_NUMBER" => Some((line + 1).to_string()),
                "CURSOR_INDEX" => Some(cursor.to_string()),
                "CURSOR_NUMBER" => Some((cursor + 1).to_string()),
                name => (place.variable)(name),
            };
            let mut renderer = Renderer {
                ending,
                indent,
                tab: &tab,
                variable: &variable,
                out: Rendered::default(),
                parents: Vec::new(),
                defaults: defaults.clone(),
                next_index: highest,
            };
            renderer.write(&snippet.nodes);
            if renderer.out.stops.iter().all(|stop| stop.index != 0) {
                renderer.write_stop(0, &[], &Arc::from([]), &None);
            }
            let first = stops.len();
            let base = start.saturating_add_signed(shift);
            stops.extend(renderer.out.stops.into_iter().map(|stop| LiveStop {
                start: base + stop.start,
                end: base + stop.end,
                parents: stop.parents.iter().map(|parent| parent + first).collect(),
                ..stop
            }));
            shift += renderer.out.text.len() as isize - (end - start) as isize;
            edits.push(TextEdit { start_byte: start, deleted: self.slice_bytes_to_string(start, end), inserted: renderer.out.text });
        }
        self.apply_edits_as_transaction(edits, now_ms, false);
        let session = SnippetSession { stops, current: 0 };
        let first = session.order().first().copied().unwrap_or(0);
        self.snippets.push(session);
        self.go_to_stop(first);
        self.history.amend_selection(&self.selections);
    }

    /// Lo que se cambia en cada cursor al completar algo que ya tenía `before` bytes escritos y `after`
    /// por delante. Los cursores secundarios solo pierden lo escrito si es lo mismo que en el principal.
    fn overwritten(&self, before: usize, after: usize) -> Vec<(usize, usize)> {
        let primary = self.selections.primary();
        let typed = self.slice_bytes_to_string(primary.start().saturating_sub(before), primary.start());
        let next = self.slice_bytes_to_string(primary.end(), primary.end() + after);
        let range = |sel: &Selection| {
            let (left, right) = (self.line_around(sel.start()).0, self.line_around(sel.end()).1);
            let is_same = left.ends_with(&typed) && right.starts_with(&next);
            if is_same { (sel.start() - typed.len(), sel.end() + next.len()) } else { (sel.start(), sel.end()) }
        };
        self.selections.ranges.iter().map(range).collect()
    }

    /// Cambia lo ya escrito de una palabra por la palabra entera.
    pub fn complete_word(&mut self, before: usize, after: usize, word: &str, now_ms: u64) {
        self.finish_composing_text();
        let edit = |(start, end)| TextEdit {
            start_byte: start,
            deleted: self.slice_bytes_to_string(start, end),
            inserted: word.to_owned(),
        };
        let edits = self.overwritten(before, after).into_iter().map(edit).collect();
        self.apply_edits_as_transaction(edits, now_ms, false);
    }

    /// Si hay huecos por los que ir con `Tab`.
    pub fn is_in_snippet(&self) -> bool {
        !self.snippets.is_empty()
    }

    /// Va al hueco siguiente o al anterior. `false` si no hay ninguna plantilla a medias.
    pub fn move_in_snippet(&mut self, is_forward: bool, now_ms: u64) -> bool {
        self.finish_composing_text();
        self.update_snippets();
        self.transform_current_stop(now_ms);
        let Some(session) = self.snippets.last() else { return false };
        let order = session.order();
        let at = order.iter().position(|index| *index == session.current).unwrap_or(0);
        let next = if is_forward { order.get(at + 1) } else { at.checked_sub(1).and_then(|at| order.get(at)) };
        match next {
            Some(&next) => self.go_to_stop(next),
            None if is_forward => {
                self.snippets.pop();
            }
            None => {}
        }
        true
    }

    /// Deja de seguir los huecos; el texto se queda.
    pub fn leave_snippets(&mut self) -> bool {
        !std::mem::take(&mut self.snippets).is_empty()
    }

    fn current_stops(&self) -> impl Iterator<Item = &LiveStop> {
        let session = self.snippets.last().into_iter();
        session.flat_map(|session| session.stops.iter().filter(|stop| stop.is_alive && stop.index == session.current))
    }

    /// Las opciones del hueco actual, si son fijas y aún no se ha escrito en él.
    pub fn snippet_choices(&self) -> &[String] {
        let primary = self.selections.primary();
        let mut stops = self.current_stops().filter(|stop| (stop.start, stop.end) == (primary.start(), primary.end()));
        stops.next().map_or(&[], |stop| &stop.choices)
    }

    /// Los huecos que quedan, para dibujarlos.
    pub fn snippet_ranges(&self) -> impl Iterator<Item = (usize, usize)> + '_ {
        let stops = self.snippets.iter().flat_map(|session| &session.stops);
        stops.filter(|stop| stop.is_alive).map(|stop| (stop.start, stop.end))
    }

    /// Tras cada cambio: si un cursor se fue de los huecos, la plantilla se da por acabada.
    pub fn update_snippets(&mut self) {
        while let Some(session) = self.snippets.last_mut() {
            let indices = [session.current].into_iter().chain(session.order());
            if let Some(index) = indices.into_iter().find(|index| session.holds(*index, &self.selections)) {
                session.current = index;
                return;
            }
            self.snippets.pop();
        }
    }

    fn go_to_stop(&mut self, index: u32) {
        let Some(session) = self.snippets.last_mut() else { return };
        session.current = index;
        let ranges = session.ranges(index);
        if index == 0 {
            // Se sigue con la plantilla en la que estaba esta, si la hay.
            self.snippets.pop();
        }
        if !ranges.is_empty() {
            let ranges = ranges.into_iter().map(|(start, end)| Selection::new(start, end)).collect();
            self.selections = SelectionSet { ranges, primary_index: 0 };
            self.selections.normalize();
        }
    }

    /// Los huecos con transformación la aplican al salir de ellos.
    fn transform_current_stop(&mut self, now_ms: u64) {
        let edits: Vec<TextEdit> = self
            .current_stops()
            .filter_map(|stop| {
                let deleted = self.slice_bytes_to_string(stop.start, stop.end);
                let inserted = stop.transform.as_ref()?.apply(&deleted);
                (inserted != deleted).then_some(TextEdit { start_byte: stop.start, deleted, inserted })
            })
            .collect();
        self.apply_edits_as_transaction(edits, now_ms, false);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Inserta `body` donde está `|`, y después teclea: `>` y `<` son `Tab` y `Shift+Tab`.
    fn played(start: &str, body: &str, keys: &str) -> String {
        let mut doc = Document::from_str(1, &start.replace('|', ""));
        let carets = start.match_indices('|').enumerate().map(|(i, (at, _))| Selection::caret(at - i));
        doc.selections = SelectionSet { ranges: carets.collect(), primary_index: 0 };
        let variable = |name: &str| match name {
            "TM_FILENAME_BASE" => Some("mi-archivo".to_owned()),
            "CLIPBOARD" => Some(String::new()),
            _ => None,
        };
        let place = SnippetPlace { overwrite_before: 0, overwrite_after: 0, tab_size: 2, insert_spaces: true, variable: &variable };
        doc.insert_snippet(&Snippet::parse(body), &place, 1);
        for key in keys.chars() {
            match key {
                '>' => assert!(doc.move_in_snippet(true, 1)),
                '<' => assert!(doc.move_in_snippet(false, 1)),
                key => doc.insert_text(&key.to_string(), 1),
            }
            doc.update_snippets();
        }
        // El texto con lo elegido entre corchetes, o `|` si es solo un cursor.
        let mut text = doc.full_text();
        for sel in doc.selections.ranges.iter().rev() {
            if sel.is_empty() {
                text.insert(sel.start(), '|');
            } else {
                text.insert(sel.end(), ']');
                text.insert(sel.start(), '[');
            }
        }
        text
    }

    #[test]
    fn tab_goes_through_the_stops_and_mirrors_follow() {
        let body = "for (let ${1:i} = 0; $1 < ${2:n}; $1++) {\n\t$0\n}";
        assert_eq!(played("  |", body, ""), "  for (let [i] = 0; [i] < n; [i]++) {\n    \n  }");
        assert_eq!(played("  |", body, "jk>"), "  for (let jk = 0; jk < [n]; jk++) {\n    \n  }");
        assert_eq!(played("  |", body, "jk>m<"), "  for (let [jk] = 0; [jk] < m; [jk]++) {\n    \n  }");
        assert_eq!(played("  |", body, "jk>m>x"), "  for (let jk = 0; jk < m; jk++) {\n    x|\n  }");
        assert_eq!(played("a| b|", "($1, ${2|x,y|})", "q>"), "a(q, [x]) b(q, [x])");
        assert_eq!(played("|", "f($1$2)", "a>b"), "f(ab|)");
        // Un espejo transformado no repite los huecos que hubiera dentro.
        let field = "f(${1:a: ${2:int}}) ${1/(\\w+).*/$1/} = $0;";
        assert_eq!(played("|", field, ">"), "f(a: [int]) a = ;");
        assert_eq!(played("|", field, "b>c"), "f(b) b = c|;");
        assert_eq!(played("|", "${1:uno ${2:dos}} tres", ">x"), "uno x| tres");
        assert_eq!(played("|", "${1:uno ${2:dos}} tres", "x>"), "x tres|");
        assert_eq!(played("|", "sin huecos", ""), "sin huecos|");
    }

    #[test]
    fn variables_escapes_and_transforms() {
        assert_eq!(played("|", "${TM_FILENAME_BASE/(.*)/${1:/pascalcase}/} \\$1 \\} \\a $", ""), "MiArchivo $1 } \\a $|");
        assert_eq!(played("|", "${CLIPBOARD:nada} ${OTRA} ${1:x", ""), "nada [OTRA] ${1:x");
        assert_eq!(played("|", "${1:nombre} ${1/(.*)/${1:/upcase}/}", ""), "[nombre] [NOMBRE]");
        assert_eq!(played("|", "${1/^_(.*)|x/${1:?privado:público}/} $2", "_a>"), "privado |");
        assert_eq!(change_case("miNombre largo", "snakecase"), "mi_nombre_largo");
        assert_eq!(change_case("mi nombre-largo", "camelcase"), "miNombreLargo");
    }

    #[test]
    fn a_snippet_inside_another_gives_way_to_it() {
        let mut doc = Document::from_str(1, "");
        let place = SnippetPlace { overwrite_before: 0, overwrite_after: 0, tab_size: 4, insert_spaces: true, variable: &|_| None };
        doc.insert_snippet(&Snippet::parse("a($1, ${2:x})"), &place, 1);
        doc.insert_text("lo", 1);
        doc.insert_snippet(&Snippet::parse("b($1)$0"), &SnippetPlace { overwrite_before: 2, ..place }, 1);
        doc.insert_text("y", 1);
        doc.update_snippets();
        assert!(doc.move_in_snippet(true, 1));
        assert_eq!((doc.full_text().as_str(), doc.selections.primary()), ("a(b(y), x)", Selection::caret(6)));
        assert!(doc.move_in_snippet(true, 1));
        assert_eq!(doc.selections.primary(), Selection::new(8, 9));
    }

    #[test]
    fn leaving_the_stops_ends_the_snippet() {
        let mut doc = Document::from_str(1, "\nfin");
        let place = SnippetPlace { overwrite_before: 0, overwrite_after: 0, tab_size: 4, insert_spaces: true, variable: &|_| None };
        doc.selections = SelectionSet::single(0);
        doc.insert_snippet(&Snippet::parse("a($1, $2)"), &place, 1);
        assert!(doc.is_in_snippet());
        assert_eq!(doc.snippet_ranges().count(), 3);
        doc.selections = SelectionSet::single(doc.full_text().len());
        doc.update_snippets();
        assert!(!doc.is_in_snippet() && !doc.move_in_snippet(true, 1));
        doc.undo();
        assert_eq!(doc.full_text(), "\nfin");
    }
}
