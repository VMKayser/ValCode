//! De los archivos `.tmLanguage` (JSON o plist) a reglas listas para recorrer.

use super::pattern::{has_back_references, PatternId, Patterns};
use super::selector::Selector;
use crate::jsonc;
use serde_json::{Map, Value};
use std::collections::HashMap;
use std::ops::Range;

/// Una gramática leída, sin preparar.
pub struct RawGrammar {
    root: Map<String, Value>,
    pub scope: String,
}

impl RawGrammar {
    pub fn parse(bytes: &[u8]) -> Option<Self> {
        let text = String::from_utf8_lossy(bytes);
        let root = if text.trim_start_matches('\u{feff}').trim_start().starts_with('<') {
            plist::from_bytes(bytes).ok()?
        } else {
            jsonc::parse_object(&text).ok()?
        };
        let scope = root.get("scopeName")?.as_str()?.to_owned();
        Some(Self { root, scope })
    }

    fn repository(&self) -> Option<&Map<String, Value>> {
        self.root.get("repository")?.as_object()
    }
}

pub type RuleId = u32;

/// El `name` de una regla. Puede depender de lo encontrado: `meta.tag.$1.html`.
#[derive(Debug)]
pub struct Name {
    text: String,
    is_dynamic: bool,
}

impl Name {
    fn of(value: Option<&Value>) -> Option<Self> {
        let text = value?.as_str()?.to_owned();
        let is_dynamic = text.contains('$');
        Some(Self { text, is_dynamic })
    }

    pub fn resolve<'a>(&'a self, line: &str, captures: &[Option<Range<usize>>]) -> std::borrow::Cow<'a, str> {
        if !self.is_dynamic {
            return self.text.as_str().into();
        }
        let mut out = String::with_capacity(self.text.len() + 8);
        let mut rest = self.text.as_str();
        while let Some((before, after)) = rest.split_once('$') {
            out.push_str(before);
            let is_braced = after.starts_with('{');
            let body = after.strip_prefix('{').unwrap_or(after);
            let digits = body.len() - body.trim_start_matches(|c: char| c.is_ascii_digit()).len();
            let captured = body[..digits].parse().ok().map(|index: usize| {
                captures.get(index).cloned().flatten().map_or("", |range| &line[range]).trim_start_matches('.')
            });
            let command = is_braced.then(|| body[digits..].strip_prefix(":/")?.split_once('}')).flatten();
            rest = match (captured, is_braced, command) {
                (Some(text), false, _) => {
                    out.push_str(text);
                    &body[digits..]
                }
                (Some(text), true, Some(("downcase", tail))) => {
                    out.push_str(&text.to_lowercase());
                    tail
                }
                (Some(text), true, Some(("upcase", tail))) => {
                    out.push_str(&text.to_uppercase());
                    tail
                }
                _ => {
                    out.push('$');
                    after
                }
            };
        }
        out.push_str(rest);
        out.into()
    }
}

/// Lo que se hace con cada captura, por su número.
pub type CaptureRules = Vec<Option<CaptureRule>>;

#[derive(Debug)]
pub struct CaptureRule {
    pub name: Option<Name>,
    pub content_name: Option<Name>,
    /// Reglas con las que se analiza lo capturado.
    pub rule: Option<RuleId>,
}

#[derive(Debug)]
pub struct Closing {
    pub source: String,
    pub pattern: PatternId,
    pub has_references: bool,
}

#[derive(Debug)]
pub enum RuleKind {
    /// Solo agrupa otras reglas.
    Group,
    /// Una gramática entera o una de sus reglas. Se prepara al llegar a ella: Markdown nombra
    /// decenas de lenguajes y un archivo usa dos o tres.
    External { scope: String, name: Option<String>, base: String },
    Match { pattern: PatternId, captures: CaptureRules },
    /// Se abre con `begin` y se cierra con `end`, o dura mientras cada línea cumpla `while`.
    Block {
        begin: PatternId,
        begin_captures: CaptureRules,
        closing: Closing,
        closing_captures: CaptureRules,
        is_while: bool,
        closes_last: bool,
    },
}

#[derive(Debug)]
pub struct Rule {
    pub name: Option<Name>,
    pub content_name: Option<Name>,
    pub kind: RuleKind,
    pub patterns: Vec<RuleId>,
    /// Si le falta todo lo que incluye, que no se busque por ella.
    is_hollow: bool,
}

#[derive(Debug)]
pub struct Injection {
    pub selector: Selector,
    pub rule: RuleId,
}

/// Por dónde empieza un lenguaje.
#[derive(Debug)]
pub struct Root {
    /// Ámbitos cuyos paréntesis no van por parejas.
    pub unbalanced: Vec<String>,
    pub rule: RuleId,
    pub scopes: super::tokenizer::ScopeId,
    /// Por prioridad.
    pub injections: Vec<Injection>,
}

/// Una gramática preparada.
#[derive(Debug)]
pub struct Unit {
    pub rule: RuleId,
    /// Las reglas de su `repository`, que otras gramáticas pueden incluir sueltas.
    pub named: HashMap<String, RuleId>,
    /// Las que trae para sí misma.
    pub injections: Vec<(String, RuleId)>,
    /// Dónde quiere meterse si otra gramática la recibe.
    pub injection_selector: Option<String>,
}

/// Prepara una gramática. `base` es el ámbito del lenguaje del archivo y `exists` dice si hay
/// gramática para un ámbito.
pub fn build(raw: &RawGrammar, base: &str, exists: &dyn Fn(&str) -> bool, patterns: &mut Patterns, rules: &mut Vec<Rule>) -> Unit {
    let mut builder = Builder { raw, base, exists, patterns, rules, ids: HashMap::new() };
    let everywhere = Repository(raw.repository().into_iter().collect());
    let rule = builder.whole();
    let named = raw.repository().into_iter().flatten().map(|(name, value)| (name.clone(), builder.rule(value, &everywhere))).collect();
    let injections = raw.root.get("injections").and_then(Value::as_object).into_iter().flatten();
    let injections = injections.map(|(selector, value)| (selector.clone(), builder.rule(value, &everywhere))).collect();
    let injection_selector = raw.root.get("injectionSelector").and_then(Value::as_str).map(str::to_owned);
    Unit { rule, named, injections, injection_selector }
}

/// Las reglas con nombre que se ven desde un punto de la gramática: la lista general y las de las
/// reglas que traen la suya, de fuera hacia dentro.
#[derive(Clone)]
struct Repository<'a>(Vec<&'a Map<String, Value>>);

impl<'a> Repository<'a> {
    fn get(&self, name: &str) -> Option<&'a Value> {
        self.0.iter().rev().find_map(|repository| repository.get(name))
    }
}

struct Builder<'a, 'b> {
    raw: &'a RawGrammar,
    base: &'b str,
    exists: &'b dyn Fn(&str) -> bool,
    patterns: &'b mut Patterns,
    rules: &'b mut Vec<Rule>,
    /// Las reglas ya preparadas, por la dirección de su texto: `raw` no se mueve mientras tanto.
    ids: HashMap<*const (), RuleId>,
}

impl<'a> Builder<'a, '_> {
    /// Reserva el sitio de una regla antes de prepararla, para que pueda incluirse a sí misma.
    fn reserve(&mut self, key: *const ()) -> RuleId {
        let id = self.add(RuleKind::Group);
        self.ids.insert(key, id);
        id
    }

    fn add(&mut self, kind: RuleKind) -> RuleId {
        self.rules.push(Rule { name: None, content_name: None, kind, patterns: Vec::new(), is_hollow: false });
        self.rules.len() as RuleId - 1
    }

    /// La gramática entera.
    fn whole(&mut self) -> RuleId {
        let key = std::ptr::from_ref(self.raw).cast();
        if let Some(id) = self.ids.get(&key) {
            return *id;
        }
        let id = self.reserve(key);
        let (patterns, is_hollow) = self.list(self.raw.root.get("patterns"), &Repository(self.raw.repository().into_iter().collect()));
        let name = Some(Name { text: self.raw.scope.clone(), is_dynamic: false });
        self.rules[id as usize] = Rule { name, content_name: None, kind: RuleKind::Group, patterns, is_hollow };
        id
    }

    fn rule(&mut self, value: &'a Value, repository: &Repository<'a>) -> RuleId {
        let key = std::ptr::from_ref(value).cast();
        if let Some(id) = self.ids.get(&key) {
            return *id;
        }
        let id = self.reserve(key);
        let text = |key: &str| value.get(key).and_then(Value::as_str);
        let shared = value.get("captures");
        let (kind, (patterns, is_hollow)) = if let Some(source) = text("match") {
            let captures = self.captures(shared, repository);
            (RuleKind::Match { pattern: self.patterns.add(source), captures }, (Vec::new(), false))
        } else if let Some(begin) = text("begin") {
            let begin = self.patterns.add(begin);
            let begin_captures = self.captures(value.get("beginCaptures").or(shared), repository);
            let is_while = text("while").is_some();
            let source = text("while").or(text("end")).unwrap_or("\u{ffff}");
            let own = if is_while { "whileCaptures" } else { "endCaptures" };
            let closing_captures = self.captures(value.get(own).or(shared), repository);
            let closing =
                Closing { source: source.to_owned(), pattern: self.patterns.add(source), has_references: has_back_references(source) };
            let closes_last = match value.get("applyEndPatternLast") {
                Some(Value::Bool(last)) => *last,
                Some(Value::Number(n)) => n.as_f64() != Some(0.0),
                _ => false,
            };
            let kind = RuleKind::Block { begin, begin_captures, closing, closing_captures, is_while, closes_last };
            (kind, self.list(value.get("patterns"), repository))
        } else {
            let mut repository = repository.clone();
            repository.0.extend(value.get("repository").and_then(Value::as_object));
            let content = match value.get("patterns") {
                None if text("include").is_some() => self.included(value, &repository).map_or((Vec::new(), true), |id| (vec![id], false)),
                patterns => self.list(patterns, &repository),
            };
            (RuleKind::Group, content)
        };
        self.rules[id as usize] =
            Rule { name: Name::of(value.get("name")), content_name: Name::of(value.get("contentName")), kind, patterns, is_hollow };
        id
    }

    /// Las reglas de un `patterns` y si no queda ninguna de las que nombraba.
    fn list(&mut self, patterns: Option<&'a Value>, repository: &Repository<'a>) -> (Vec<RuleId>, bool) {
        let wanted = patterns.and_then(Value::as_array).map_or(&[][..], Vec::as_slice);
        let mut found = Vec::with_capacity(wanted.len());
        for value in wanted {
            let id = if value.get("include").is_some() { self.included(value, repository) } else { Some(self.rule(value, repository)) };
            found.extend(id.filter(|id| !self.rules[*id as usize].is_hollow));
        }
        let is_hollow = found.is_empty() && !wanted.is_empty();
        (found, is_hollow)
    }

    fn included(&mut self, value: &'a Value, repository: &Repository<'a>) -> Option<RuleId> {
        let target = value.get("include")?.as_str()?;
        if let Some(name) = target.strip_prefix('#') {
            return Some(self.rule(repository.get(name)?, repository));
        }
        let (scope, name) = target.split_once('#').map_or((target, None), |(scope, name)| (scope, Some(name)));
        let scope = match scope {
            "$self" => &self.raw.scope,
            "$base" => self.base,
            _ => scope,
        };
        if scope != self.raw.scope {
            let external = RuleKind::External { scope: scope.to_owned(), name: name.map(str::to_owned), base: self.base.to_owned() };
            return (self.exists)(scope).then(|| self.add(external));
        }
        match name {
            Some(name) => {
                let own = self.raw.repository()?;
                Some(self.rule(own.get(name)?, &Repository(vec![own])))
            }
            None => Some(self.whole()),
        }
    }

    fn captures(&mut self, value: Option<&'a Value>, repository: &Repository<'a>) -> CaptureRules {
        let entries: Vec<(usize, &'a Value)> = match value {
            Some(Value::Object(map)) => map.iter().filter_map(|(key, v)| Some((key.parse().ok()?, v))).collect(),
            Some(Value::Array(list)) => list.iter().enumerate().collect(),
            _ => Vec::new(),
        };
        let mut captures = CaptureRules::new();
        for (index, entry) in entries.into_iter().filter(|(index, _)| *index < 1000) {
            if captures.len() <= index {
                captures.resize_with(index + 1, || None);
            }
            captures[index] = Some(CaptureRule {
                name: Name::of(entry.get("name")),
                content_name: Name::of(entry.get("contentName")),
                rule: entry.get("patterns").is_some().then(|| self.rule(entry, repository)),
            });
        }
        captures
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_take_what_was_captured() {
        let name = |text: &str| Name::of(Some(&Value::from(text))).unwrap();
        let captures = [Some(0..7), Some(1..4), None];
        let resolve = |text: &str| name(text).resolve("<DIV id", &captures).into_owned();
        assert_eq!(resolve("meta.tag"), "meta.tag");
        assert_eq!(resolve("meta.$1.html"), "meta.DIV.html");
        assert_eq!(resolve("meta.${1:/downcase}.html"), "meta.div.html");
        assert_eq!(resolve("meta.$2.$x"), "meta..$x");
    }
}
