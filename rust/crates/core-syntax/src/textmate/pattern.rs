//! Expresiones de las gramáticas, escritas para Oniguruma, sobre `fancy-regex`.

use fancy_regex::{Regex, RegexBuilder};
use std::collections::HashMap;
use std::ops::Range;

/// Pasos antes de dar por perdida una búsqueda: una línea no puede congelar el editor.
const BACKTRACK_LIMIT: usize = 100_000;
/// Algo que nunca aparece.
const NEVER: &str = r"[^\s\S]";

/// Propiedades de Unicode que se llaman de otra manera. Un sustituto (`Surrogate`) no puede salir en
/// un texto bien formado.
const PROPERTIES: &[(&str, &str)] =
    &[("p{XDigit}", r"\h"), ("p{Cntrl}", r"\p{Cc}"), ("p{Print}", r"\P{C}"), ("p{Surrogate}", ""), ("R", r"\n")];

pub type PatternId = u32;

/// Dónde se busca: `\A` solo vale en la primera línea y `\G`, justo donde acabó la apertura.
#[derive(Copy, Clone, Debug, Default, Eq, PartialEq)]
pub struct Anchors {
    pub is_first_line: bool,
    pub is_at_anchor: bool,
}

struct Pattern {
    source: String,
    /// Si nombra `\A` o `\G`, y entonces lo encontrado depende de dónde se busque.
    is_anchored: bool,
    /// Una por combinación de [`Anchors`]; se compilan al usarse. `None` si no es válida.
    compiled: [Option<Option<Box<Regex>>>; 4],
}

/// Todas las expresiones de las gramáticas cargadas, sin repetir.
#[derive(Default)]
pub struct Patterns {
    list: Vec<Pattern>,
    by_source: HashMap<String, PatternId>,
}

impl Patterns {
    pub fn add(&mut self, source: &str) -> PatternId {
        if let Some(id) = self.by_source.get(source) {
            return *id;
        }
        let id = self.list.len() as PatternId;
        let is_anchored = escapes(source).any(|(_, c)| matches!(c, 'A' | 'G'));
        self.list.push(Pattern { source: source.to_owned(), is_anchored, compiled: Default::default() });
        self.by_source.insert(source.to_owned(), id);
        id
    }

    pub fn len(&self) -> usize {
        self.list.len()
    }

    pub fn is_anchored(&self, id: PatternId) -> bool {
        self.list[id as usize].is_anchored
    }

    pub fn find(&mut self, id: PatternId, text: &str, from: usize, anchors: Anchors) -> Option<(usize, usize)> {
        // Si la búsqueda se agota, se da por no encontrada.
        let found = self.regex(id, anchors)?.find_from_pos(text, from).ok()??;
        Some((found.start(), found.end()))
    }

    /// Lo que encuentra [`Self::find`], con los límites de cada captura.
    pub fn captures(&mut self, id: PatternId, text: &str, from: usize, anchors: Anchors) -> Option<Vec<Option<Range<usize>>>> {
        let captures = self.regex(id, anchors)?.captures_from_pos(text, from).ok()??;
        Some((0..captures.len()).map(|i| captures.get(i).map(|m| m.range())).collect())
    }

    fn regex(&mut self, id: PatternId, anchors: Anchors) -> Option<&Regex> {
        let pattern = &mut self.list[id as usize];
        let variant = if pattern.is_anchored {
            usize::from(anchors.is_first_line) | usize::from(anchors.is_at_anchor) << 1
        } else {
            0
        };
        pattern.compiled[variant].get_or_insert_with(|| compile(&pattern.source, anchors).ok().map(Box::new)).as_deref()
    }
}

/// Compila una expresión tal como viene en la gramática.
pub fn compile(source: &str, anchors: Anchors) -> Result<Regex, String> {
    let translated = expand_group_calls(&translate(source, anchors)).ok_or("llamada a un grupo que no existe o muy larga")?;
    build(&translated).or_else(|error| match fixed_look_behinds(&translated) {
        Some(fixed) => build(&fixed),
        None => Err(error),
    })
}

fn build(regex: &str) -> Result<Regex, String> {
    RegexBuilder::new(regex).oniguruma_mode(true).backtrack_limit(BACKTRACK_LIMIT).build().map_err(|e| e.to_string())
}

/// Si un cierre nombra capturas de la apertura (`\1`).
pub fn has_back_references(source: &str) -> bool {
    escapes(source).any(|(_, c)| c.is_ascii_digit())
}

/// El cierre con lo que capturó la apertura en lugar de cada `\1`.
pub fn resolve_back_references(source: &str, text: &str, captures: &[Option<Range<usize>>]) -> String {
    let mut out = String::with_capacity(source.len());
    let mut from = 0;
    for (at, c) in escapes(source) {
        if !c.is_ascii_digit() || at < from {
            continue;
        }
        let digits = source[at + 1..].chars().take_while(char::is_ascii_digit).count();
        out.push_str(&source[from..at]);
        let index: usize = source[at + 1..at + 1 + digits].parse().unwrap_or(usize::MAX);
        if let Some(range) = captures.get(index).cloned().flatten() {
            for c in text[range].chars() {
                if r"-\{}*+?|^$.,[]()#".contains(c) || c.is_whitespace() {
                    out.push('\\');
                }
                out.push(c);
            }
        }
        from = at + 1 + digits;
    }
    out.push_str(&source[from..]);
    out
}

/// Posición y letra de cada `\x`.
fn escapes(source: &str) -> impl Iterator<Item = (usize, char)> + '_ {
    let mut chars = source.char_indices();
    std::iter::from_fn(move || loop {
        let (at, c) = chars.next()?;
        if c == '\\' {
            return Some((at, chars.next()?.1));
        }
    })
}

/// Lo que Oniguruma escribe de otra manera que `fancy-regex`.
fn translate(source: &str, anchors: Anchors) -> String {
    let mut out = String::with_capacity(source.len() + 8);
    let mut chars = source.chars();
    let mut class_depth = 0usize;
    let has_comments = is_extended(source);
    while let Some(c) = chars.next() {
        match c {
            '#' if has_comments && class_depth == 0 => {
                let comment = chars.as_str();
                chars = comment[comment.find('\n').unwrap_or(comment.len())..].chars();
            }
            '(' if class_depth == 0 && chars.as_str().starts_with("?#") => {
                chars = chars.as_str().split_once(')').map_or("", |(_, after)| after).chars();
            }
            // Lo que haya hasta que aparezca algo: `(?~\*/)`.
            '(' if class_depth == 0 && chars.as_str().starts_with("?~") => {
                let group = &source[source.len() - chars.as_str().len() - 1..];
                let end = groups(group).first().map_or(group.len(), |(_, end)| *end);
                out.push_str(&format!(r"(?:(?!{})[\s\S])*", translate(&group[3..end - 1], anchors)));
                chars = group[end..].chars();
            }
            '\\' => {
                let rest = chars.as_str();
                if let Some((ours, after)) = PROPERTIES.iter().find_map(|(name, ours)| Some((ours, rest.strip_prefix(name)?))) {
                    out.push_str(ours);
                    chars = after.chars();
                    continue;
                }
                // Puede traer varios códigos, `\x{85 2028}`. Y Unicode termina en 10FFFF, aunque algunas
                // gramáticas piden hasta 7FFFFFFF.
                if let Some((codes, after)) = rest.strip_prefix("x{").and_then(|r| r.split_once('}')) {
                    for code in codes.split_whitespace().filter_map(|code| u32::from_str_radix(code, 16).ok()) {
                        // Los que no son letras (`\x{D800}`) no pueden aparecer en el texto.
                        let code = if (0xD800..0xE000).contains(&code) { 0xE000 } else { code.min(0x10_FFFF) };
                        out.push_str(&format!(r"\x{{{code:X}}}"));
                    }
                    chars = after.chars();
                    continue;
                }
                if let Some((name, after)) = rest.strip_prefix("g<").and_then(|r| r.split_once('>')) {
                    out.push_str(&format!(r"\g<{}>", name.replace('-', "_")));
                    chars = after.chars();
                    continue;
                }
                match chars.next() {
                    Some('N') if class_depth == 0 => out.push_str(r"[^\n]"),
                    Some('A') if !anchors.is_first_line => out.push_str(NEVER),
                    Some('G') if !anchors.is_at_anchor => out.push_str(NEVER),
                    // El final del archivo: las líneas llegan con su salto, así que no es este.
                    Some('z') => out.push_str(r"(?<!\n)\z"),
                    // Un escape sin sentido es la letra misma.
                    Some(letter @ ('_' | '\'' | '"' | '`' | '<' | '>' | '@' | '%' | ',' | ';' | ':' | '=' | '!' | '/')) => out.push(letter),
                    Some(other) => out.extend([c, other]),
                    None => out.push_str(r"\\"),
                }
            }
            // Los nombres de grupo no admiten guiones.
            '(' if class_depth == 0 && names_a_group(chars.as_str()) => {
                let (name, after) = chars.as_str().split_once('>').unwrap_or_default();
                out.push_str(&format!("({}>", name.replace('-', "_")));
                chars = after.chars();
            }
            '[' => {
                class_depth += 1;
                out.push(c);
            }
            ']' if class_depth > 0 => {
                class_depth -= 1;
                out.push(c);
            }
            // `{2,0}` es `{0,2}` sin vuelta atrás.
            '{' if class_depth == 0 => match reversed_repetition(chars.as_str()) {
                Some((repetition, after)) => {
                    out.push_str(&repetition);
                    chars = after.chars();
                }
                None => out.push(c),
            },
            // En Oniguruma `$` es el final de la línea; aquí, el del texto.
            '$' if class_depth == 0 => out.push_str("(?m:$)"),
            _ => out.push(c),
        }
    }
    out
}

fn reversed_repetition(rest: &str) -> Option<(String, &str)> {
    let (bounds, after) = rest.split_once('}')?;
    let (most, least) = bounds.split_once(',')?;
    let (most, least): (u32, u32) = (most.parse().ok()?, least.parse().ok()?);
    (most > least).then(|| (format!("{{{least},{most}}}+"), after))
}

/// Las comprobaciones hacia atrás de `fancy-regex` necesitan un largo fijo. Las que no lo tienen se
/// reparten en una por cada forma de cumplirlas. `None` si no había ninguna que arreglar.
fn fixed_look_behinds(regex: &str) -> Option<String> {
    let flags = if is_extended(regex) { "(?x)" } else { "" };
    let is_fixed = |body: &str| build(&format!("{flags}(?<={body})")).is_ok();
    let mut out = String::with_capacity(regex.len());
    let mut from = 0;
    let mut has_changed = false;
    for (start, end) in groups(regex) {
        let kind = &regex[start..(start + 4).min(end)];
        if start < from || !matches!(kind, "(?<=" | "(?<!") {
            continue;
        }
        let body = &regex[start + 4..end - 1];
        let mut forms = Vec::new();
        // Lo que repite una captura (`\1`) no tiene largo: se da por no encontrado.
        if !has_back_references(body) {
            if is_fixed(body) {
                continue;
            }
            fixed_forms(body, &is_fixed, &mut forms);
        }
        out.push_str(&regex[from..start]);
        out.push_str("(?:");
        if kind == "(?<!" {
            forms.iter().for_each(|form| out.push_str(&format!("(?<!{form})")));
        } else if forms.is_empty() {
            out.push_str(NEVER);
        } else {
            out.push_str(&forms.iter().map(|form| format!("(?<={form})")).collect::<Vec<_>>().join("|"));
        }
        out.push(')');
        from = end;
        has_changed = true;
    }
    out.push_str(&regex[from..]);
    has_changed.then_some(out)
}

/// Todas las formas de largo fijo de una expresión: una por alternativa y por número de
/// repeticiones, hasta [`MAX_REPEATS`]. Las que pasan de [`MAX_FORMS`] se pierden.
fn fixed_forms(regex: &str, is_fixed: &dyn Fn(&str) -> bool, out: &mut Vec<String>) {
    const MAX_REPEATS: usize = 32;
    const MAX_FORMS: usize = 100;
    if out.len() >= MAX_FORMS {
        return;
    }
    if is_fixed(regex) {
        return out.push(regex.to_owned());
    }
    let options = alternatives(regex);
    if options.len() > 1 {
        return options.into_iter().for_each(|option| fixed_forms(option, is_fixed, out));
    }
    let varies = |item: &Item| item.repeats.is_some() || !is_fixed(&regex[item.start..item.end]);
    let Some(Item { start, end, repeats }) = items(regex).into_iter().find(varies) else { return };
    let (before, item, after) = (&regex[..start], &regex[start..end], &regex[end..]);
    if let Some((least, most, length)) = repeats {
        for times in least..=most.min(MAX_REPEATS) {
            fixed_forms(&format!("{before}{}{}", item.repeat(times), &after[length..]), is_fixed, out);
        }
    } else if let Some(group) = item.strip_prefix('(').and_then(|item| item.strip_suffix(')')) {
        let group = group.strip_prefix("?:").unwrap_or(group);
        if !group.starts_with('?') {
            alternatives(group).into_iter().for_each(|option| fixed_forms(&format!("{before}{option}{after}"), is_fixed, out));
        }
    }
}

/// Una letra, clase o grupo de una expresión.
struct Item {
    start: usize,
    end: usize,
    /// Cuántas veces puede repetirse, como mínimo y como máximo, y cuánto ocupa el decirlo.
    repeats: Option<(usize, usize, usize)>,
}

fn items(regex: &str) -> Vec<Item> {
    let mut out: Vec<Item> = Vec::new();
    let mut open = Vec::new();
    let mut from = 0;
    for (at, piece) in pieces(regex) {
        match piece {
            _ if at < from => {}
            "(" => open.push(at),
            ")" => {
                let start = open.pop().unwrap_or(at);
                if open.is_empty() {
                    out.push(Item { start, end: at + 1, repeats: None });
                }
            }
            _ if !open.is_empty() => {}
            _ => match (repetition(&regex[at..]), out.last_mut()) {
                (Some(repeats), Some(item)) => {
                    item.repeats = Some(repeats);
                    from = at + repeats.2;
                }
                _ => out.push(Item { start: at, end: at + piece.len(), repeats: None }),
            },
        }
    }
    out
}

/// `*`, `+`, `?` o `{2,5}`, con lo que le siga (`+?`).
fn repetition(regex: &str) -> Option<(usize, usize, usize)> {
    let (least, most, length) = match regex.chars().next()? {
        '*' => (0, usize::MAX, 1),
        '+' => (1, usize::MAX, 1),
        '?' => (0, 1, 1),
        '{' => {
            let bounds = regex[1..].split_once('}')?.0;
            let (least, most) = bounds.split_once(',').unwrap_or((bounds, bounds));
            let most = if most.is_empty() { usize::MAX } else { most.parse().ok()? };
            (least.parse().ok()?, most, bounds.len() + 2)
        }
        _ => return None,
    };
    Some((least, most, length + usize::from(regex[length..].starts_with(['?', '+']))))
}

/// Las alternativas de fuera, sin las de los grupos de dentro.
fn alternatives(regex: &str) -> Vec<&str> {
    let mut depth = 0usize;
    let mut from = 0;
    let mut out = Vec::new();
    for (at, piece) in pieces(regex) {
        match piece {
            "(" => depth += 1,
            ")" => depth = depth.saturating_sub(1),
            "|" if depth == 0 => {
                out.push(&regex[from..at]);
                from = at + 1;
            }
            _ => {}
        }
    }
    out.push(&regex[from..]);
    out
}

/// Dónde empieza y acaba cada grupo, por orden de aparición.
fn groups(regex: &str) -> Vec<(usize, usize)> {
    let mut open = Vec::new();
    let mut out: Vec<(usize, usize)> = Vec::new();
    for (at, piece) in pieces(regex) {
        if piece == "(" {
            open.push(out.len());
            out.push((at, regex.len()));
        } else if let Some(group) = (piece == ")").then(|| open.pop()).flatten() {
            out[group].1 = at + 1;
        }
    }
    out
}

/// Parte la expresión en letras, escapes y clases `[…]`, que cuentan como una sola pieza.
fn pieces(regex: &str) -> impl Iterator<Item = (usize, &str)> {
    let mut at = 0;
    std::iter::from_fn(move || {
        let first = regex[at..].chars().next()?;
        let mut length = first.len_utf8();
        if first == '\\' {
            length += regex[at + 1..].chars().next().map_or(0, char::len_utf8);
            if regex[at..].starts_with(r"\x{") {
                length = regex[at..].find('}').map_or(length, |end| end + 1);
            }
        } else if first == '[' {
            length = class_length(&regex[at..]);
        }
        let start = at;
        at += length;
        Some((start, &regex[start..at]))
    })
}

fn class_length(regex: &str) -> usize {
    let mut depth = 0usize;
    let mut is_escaped = false;
    for (at, c) in regex.char_indices() {
        match c {
            _ if is_escaped => is_escaped = false,
            '\\' => is_escaped = true,
            '[' => depth += 1,
            ']' => depth -= 1,
            _ => {}
        }
        if depth == 0 {
            return at + 1;
        }
    }
    regex.len()
}

/// Si la expresión entera admite espacios y comentarios: `(?x)`, o `(?ix)` al principio.
fn is_extended(regex: &str) -> bool {
    if regex.contains("(?x)") {
        return true;
    }
    let flags = regex.trim_start().strip_prefix("(?").and_then(|r| r.split_once(')')).map_or("", |(flags, _)| flags);
    flags.contains('x') && flags.chars().all(|c| matches!(c, 'x' | 'i' | 'm' | 's'))
}

/// `\g<nombre>` repite el patrón de un grupo, a veces desde dentro de él mismo. `fancy-regex` no lo
/// admite: se escribe el patrón en su sitio, hasta [`MAX_CALL_DEPTH`] niveles de anidamiento.
fn expand_group_calls(regex: &str) -> Option<String> {
    const MAX_CALL_DEPTH: usize = 3;
    const MAX_LENGTH: usize = 40_000;
    if !regex.contains(r"\g<") {
        return Some(regex.to_owned());
    }
    fn expand(regex: &str, bodies: &HashMap<String, String>, depth: usize) -> Option<String> {
        let mut out = String::with_capacity(regex.len());
        let mut rest = regex;
        while let Some((before, call)) = rest.split_once(r"\g<") {
            let (name, after) = call.split_once('>')?;
            out.push_str(before);
            if depth == MAX_CALL_DEPTH {
                out.push_str(NEVER);
            } else {
                out.push_str("(?:");
                out.push_str(&expand(bodies.get(name)?, bodies, depth + 1)?);
                out.push(')');
            }
            if out.len() > MAX_LENGTH {
                return None;
            }
            rest = after;
        }
        out.push_str(rest);
        Some(out)
    }
    expand(regex, &group_bodies(regex), 0)
}

/// El patrón de cada grupo, por su número y por su nombre, con los paréntesis de dentro sin capturar.
fn group_bodies(regex: &str) -> HashMap<String, String> {
    let captures = |start: usize| {
        let rest = &regex[start + 1..];
        !rest.starts_with(['?', '*']) || names_a_group(rest)
    };
    let spans = groups(regex);
    let mut bodies = HashMap::new();
    for (index, (start, end)) in spans.iter().copied().filter(|(start, _)| captures(*start)).enumerate() {
        let mut body = String::with_capacity(end - start);
        let mut from = start;
        for (inner, _) in spans.iter().copied().filter(|(at, _)| (start..end).contains(at) && captures(*at)) {
            body.push_str(&regex[from..inner]);
            body.push_str("(?:");
            let name = if names_a_group(&regex[inner + 1..]) { regex[inner..].find('>').unwrap_or(0) } else { 0 };
            from = inner + 1 + name;
        }
        body.push_str(&regex[from..end]);
        if let Some((name, _)) = regex[start..].strip_prefix("(?<").filter(|_| names_a_group(&regex[start + 1..])).and_then(|r| r.split_once('>')) {
            bodies.insert(name.to_owned(), body.clone());
        }
        bodies.insert((index + 1).to_string(), body);
    }
    bodies
}

/// Si lo que sigue a un paréntesis es `?<nombre>` y no una comprobación hacia atrás.
fn names_a_group(rest: &str) -> bool {
    rest.strip_prefix("?<").is_some_and(|r| !r.starts_with(['=', '!']) && r.contains('>'))
}

#[cfg(test)]
mod tests {
    use super::*;

    const ANYWHERE: Anchors = Anchors { is_first_line: true, is_at_anchor: true };

    #[test]
    fn oniguruma_syntax_is_understood() {
        let matches = |source: &str, text: &str| compile(source, ANYWHERE).unwrap().is_match(text).unwrap();
        // Grupos que se llaman a sí mismos, con guion en el nombre y comentarios con paréntesis.
        assert!(matches(r"^(?x) (?<a-b> \( (?: [^()] | \g<a-b> )* \) ) # (comentario", "(a(b)c)"));
        assert!(matches(r"fin$", "fin\n"));
        assert!(!matches(r"fin\z", "fin\n"));
        assert!(matches(r"[\x{7f}-\x{7fffffff}]", "ñ"));
        assert!(matches(r"^(<(?:[^<>]|\g<1>)*>)$", "<a<b>c>"));
        assert!(matches(r"^[\x{85 2028}a]{2,0}$", "a\u{2028}"));
        assert!(matches(r"^/\*(?~\*/)\*/$", "/* a * b */") && !matches(r"^/\*(?~\*/)\*/$", "/* a */ b */"));
        assert!(compile("(roto", ANYWHERE).is_err());
    }

    #[test]
    fn look_behinds_may_have_any_length() {
        let find = |source: &str, text: &str| compile(source, ANYWHERE).unwrap().find(text).unwrap().map(|m| m.start());
        assert_eq!(find(r"(?<={|{\s+|^do\s+)(\|)", "a | {  |x|"), Some(7));
        assert_eq!(find(r"(?<=^\s*)uno", "    uno"), Some(4));
        assert_eq!(find(r"(?<=^\s*)uno", "a   uno"), None);
        assert_eq!(find(r"(?<!\.\s*)\b(await)\b", "x. await await"), Some(9));
        assert_eq!(find(r"(?<=(let|class|style):).*", "class:a"), Some(6));
        let comments = "(?x) (?<= ^ # inicio (o no | algo)\n | (^|[^:])\\s | \\\\(?:[0-9a-f]{1,6}|.) ) uno";
        assert_eq!(find(comments, ": uno uno"), Some(6));
        assert_eq!(find(comments, r"x\00funo"), Some(5));
        assert_eq!(find(r"(~+)a(?!(?<=_\1)b)", "~ab"), Some(0));
    }

    #[test]
    fn a_search_depends_on_its_anchors_only_when_the_pattern_names_them() {
        let mut patterns = Patterns::default();
        let start = patterns.add(r"\Auno");
        let next = patterns.add(r"\Gdos");
        let plain = patterns.add("dos");
        assert_eq!(patterns.add("dos"), plain);
        assert!(patterns.is_anchored(next) && !patterns.is_anchored(plain));
        assert_eq!(patterns.find(start, "unodos", 0, ANYWHERE), Some((0, 3)));
        assert_eq!(patterns.find(start, "unodos", 0, Anchors::default()), None);
        assert_eq!(patterns.find(next, "unodos", 3, ANYWHERE), Some((3, 6)));
        assert_eq!(patterns.find(next, "unodos", 0, ANYWHERE), None);
        assert_eq!(patterns.find(next, "unodos", 3, Anchors::default()), None);
        assert_eq!(patterns.find(plain, "unodos", 0, Anchors::default()), Some((3, 6)));
    }

    #[test]
    fn a_closing_pattern_repeats_what_the_opening_captured() {
        let end = r"^\s*(\2)$|\\1";
        assert!(has_back_references(end) && !has_back_references(r"\\1"));
        let resolved = resolve_back_references(end, "<<a.b", &[Some(0..5), None, Some(2..5)]);
        assert_eq!(resolved, r"^\s*(a\.b)$|\\1");
    }
}
