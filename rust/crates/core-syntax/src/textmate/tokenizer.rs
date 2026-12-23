//! El recorrido de una línea, igual que en `vscode-textmate`: mismos ámbitos en los mismos sitios.

use super::grammar::{build, CaptureRules, RawGrammar, Root, Rule, RuleId, RuleKind, Unit};
use super::pattern::{resolve_back_references, Anchors, PatternId, Patterns};
use super::GrammarSource;
use core_languages::configuration::TokenKind;
use std::collections::{HashMap, HashSet};
use std::ops::Range;
use std::sync::Arc;

/// Las líneas más largas no se analizan, como `editor.maxTokenizationLineLength`.
const MAX_LINE_BYTES: usize = 20_000;
/// Un bloque dentro de otro, y de otro… Ningún código de verdad llega aquí.
const MAX_DEPTH: usize = 400;

pub type ScopeId = u32;

/// Pilas de ámbitos: cada nodo es un ámbito dentro de otro. Las repetidas comparten nodo.
#[derive(Default)]
pub struct ScopeTree {
    nodes: Vec<(Option<ScopeId>, Arc<str>)>,
    kinds: Vec<TokenKind>,
    ids: HashMap<(Option<ScopeId>, Arc<str>), ScopeId>,
}

impl ScopeTree {
    /// `names` puede traer varios ámbitos separados por espacios.
    fn push(&mut self, parent: ScopeId, names: &str) -> ScopeId {
        names.split_whitespace().fold(parent, |parent, name| self.node(Some(parent), name))
    }

    pub fn root(&mut self, name: &str) -> ScopeId {
        self.node(None, name)
    }

    fn node(&mut self, parent: Option<ScopeId>, name: &str) -> ScopeId {
        let key = (parent, Arc::from(name));
        *self.ids.entry(key).or_insert_with_key(|key| {
            let outside = parent.map_or(TokenKind::Code, |parent| self.kinds[parent as usize]);
            self.kinds.push(own_kind(name).unwrap_or(outside));
            self.nodes.push(key.clone());
            self.nodes.len() as ScopeId - 1
        })
    }

    pub fn len(&self) -> usize {
        self.nodes.len()
    }

    pub fn kind(&self, id: ScopeId) -> TokenKind {
        self.kinds[id as usize]
    }

    pub fn parent(&self, id: ScopeId) -> Option<ScopeId> {
        self.nodes[id as usize].0
    }

    /// Los ámbitos de dentro hacia fuera.
    pub fn path(&self, id: ScopeId) -> impl Iterator<Item = &str> + Clone {
        std::iter::successors(Some(id), |id| self.parent(*id)).map(|id| &*self.nodes[id as usize].1)
    }
}

/// Lo que un ámbito dice de su texto. Una expresión regular cuenta como texto, y lo incrustado en él
/// (`meta.embedded`) vuelve a ser código.
fn own_kind(name: &str) -> Option<TokenKind> {
    let mut before = "";
    name.split(|c: char| !c.is_ascii_alphanumeric() && c != '_').find_map(|word| {
        let kind = match word {
            "comment" => Some(TokenKind::Comment),
            "string" | "regex" => Some(TokenKind::String),
            "embedded" if before == "meta" => Some(TokenKind::Code),
            _ => None,
        };
        before = word;
        kind
    })
}

/// Un bloque abierto.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Frame {
    rule: RuleId,
    /// Dónde se abrió y dónde acabó su apertura, si fue en esta línea.
    entered_at: Option<usize>,
    anchor: Option<usize>,
    /// Si su apertura llegó hasta el final de la línea.
    begin_took_eol: bool,
    /// Su cierre, si depende de lo que capturó la apertura.
    closing: Option<PatternId>,
    name_scopes: ScopeId,
    content_scopes: ScopeId,
}

impl Frame {
    pub fn new(rule: RuleId, scopes: ScopeId) -> Self {
        Self {
            rule,
            entered_at: None,
            anchor: None,
            begin_took_eol: false,
            closing: None,
            name_scopes: scopes,
            content_scopes: scopes,
        }
    }
}

/// Hasta dónde llega un tramo y con qué ámbitos.
pub type Token = (usize, ScopeId);

struct Found {
    /// `None` si es el cierre del bloque.
    rule: Option<RuleId>,
    pattern: PatternId,
    range: (usize, usize),
}

#[derive(Copy, Clone)]
struct Remembered {
    line: u64,
    range: Option<(usize, usize)>,
}

/// Las reglas de todas las gramáticas cargadas y lo que se recuerda al recorrerlas.
#[derive(Default)]
pub struct Tokenizer {
    pub patterns: Patterns,
    pub rules: Vec<Rule>,
    pub scopes: ScopeTree,
    /// Qué se busca dentro de cada regla, con los grupos ya abiertos.
    searches: HashMap<RuleId, Arc<[(PatternId, RuleId)]>>,
    /// Si una inyección de un lenguaje vale en unos ámbitos.
    injected: HashMap<(RuleId, u32, ScopeId), bool>,
    /// Lo último que encontró cada expresión: vale para el resto de la línea.
    remembered: Vec<Remembered>,
    line: u64,
    lines: u64,
    pub library: Library,
}

/// De dónde salen las gramáticas y las que ya están preparadas.
#[derive(Default)]
pub struct Library {
    pub sources: Vec<GrammarSource>,
    /// Por su ámbito y el del lenguaje del archivo, que es a lo que apunta `$base`.
    units: HashMap<(String, String), Option<Arc<Unit>>>,
}

impl Library {
    /// Las de las extensiones van detrás y ganan.
    fn source(&self, scope: &str) -> Option<&GrammarSource> {
        self.sources.iter().rev().find(|source| source.scope == scope)
    }
}

struct Line<'a> {
    text: &'a str,
    root: &'a Root,
}

impl Tokenizer {
    /// Prepara la gramática `scope` para usarla dentro de un archivo cuyo lenguaje es `base`.
    pub fn unit(&mut self, scope: &str, base: &str) -> Option<Arc<Unit>> {
        let key = (scope.to_owned(), base.to_owned());
        if let Some(unit) = self.library.units.get(&key) {
            return unit.clone();
        }
        let raw = self.library.source(scope).and_then(|source| {
            let mut raw = RawGrammar::parse(&source.file.read()?)?;
            raw.scope = scope.to_owned();
            Some(raw)
        });
        let exists = |scope: &str| self.library.source(scope).is_some();
        let unit = raw.map(|raw| Arc::new(build(&raw, base, &exists, &mut self.patterns, &mut self.rules)));
        self.library.units.insert(key, unit.clone());
        unit
    }

    /// Recorre una línea, que llega con su `\n`, y deja en `stack` los bloques que siguen abiertos.
    pub fn tokenize(&mut self, root: &Root, text: &str, is_first_line: bool, stack: &mut Vec<Frame>) -> Vec<Token> {
        let mut out = Vec::new();
        for frame in stack.iter_mut() {
            frame.entered_at = None;
            frame.anchor = None;
        }
        if text.len() > MAX_LINE_BYTES {
            out.extend(stack.last().map(|frame| (text.len(), frame.content_scopes)));
        } else {
            self.scan(&Line { text, root }, is_first_line, 0, stack, &mut out, true);
        }
        out
    }

    fn scan(&mut self, line: &Line, mut is_first_line: bool, mut at: usize, stack: &mut Vec<Frame>, out: &mut Vec<Token>, is_whole: bool) {
        self.lines += 1;
        self.line = self.lines;
        let mut anchor = None;
        if is_whole {
            (is_first_line, at, anchor) = self.check_while(line, is_first_line, stack, out);
        }
        let end = line.text.len();
        while let Some(top) = stack.last() {
            let scopes = top.content_scopes;
            let anchors = Anchors { is_first_line, is_at_anchor: anchor == Some(at) };
            let Some(found) = self.find_next(line, at, anchors, stack) else {
                return produce(out, scopes, end);
            };
            let Some(captures) = self.patterns.captures(found.pattern, line.text, at, anchors) else {
                return produce(out, scopes, end);
            };
            let (from, to) = found.range;
            let has_advanced = to > at;
            produce(out, scopes, from);

            let Some(rule) = found.rule else {
                let Some(mut closed) = stack.pop() else { return };
                closed.content_scopes = closed.name_scopes;
                stack.push(closed);
                self.capture(line, is_first_line, stack, out, closing_captures, &captures);
                let Some(closed) = stack.pop() else { return };
                produce(out, closed.name_scopes, to);
                anchor = closed.anchor;
                if !has_advanced && closed.entered_at == Some(at) {
                    // Se abrió y se cerró sin avanzar: así seguiría para siempre.
                    let scopes = closed.content_scopes;
                    stack.push(closed);
                    return produce(out, scopes, end);
                }
                (is_first_line, at) = if has_advanced { (false, to) } else { (is_first_line, at) };
                continue;
            };

            let name = self.rules[rule as usize].name.as_ref().map(|name| name.resolve(line.text, &captures));
            let name_scopes = name.map_or(scopes, |name| self.scopes.push(scopes, &name));
            stack.push(Frame {
                rule,
                entered_at: Some(at),
                anchor,
                begin_took_eol: to == end,
                closing: None,
                name_scopes,
                content_scopes: name_scopes,
            });
            if matches!(self.rules[rule as usize].kind, RuleKind::Block { .. }) {
                self.capture(line, is_first_line, stack, out, opening_captures, &captures);
                produce(out, name_scopes, to);
                anchor = Some(to);
                let opened = &self.rules[rule as usize];
                let content_name = opened.content_name.as_ref().map(|name| name.resolve(line.text, &captures));
                let content_scopes = content_name.map_or(name_scopes, |name| self.scopes.push(name_scopes, &name));
                let closing = match &opened.kind {
                    RuleKind::Block { closing, .. } if closing.has_references => {
                        Some(self.patterns.add(&resolve_back_references(&closing.source, line.text, &captures)))
                    }
                    _ => None,
                };
                if let Some(frame) = stack.last_mut() {
                    frame.content_scopes = content_scopes;
                    frame.closing = closing;
                }
                let mut below = stack.iter().rev().skip(1).take_while(|frame| frame.entered_at == Some(at));
                let is_repeated = !has_advanced && below.any(|frame| frame.rule == rule);
                if is_repeated || stack.len() > MAX_DEPTH {
                    // Vuelve a abrir la misma regla sin avanzar.
                    stack.pop();
                    return produce(out, scopes, end);
                }
            } else {
                self.capture(line, is_first_line, stack, out, match_captures, &captures);
                produce(out, name_scopes, to);
                stack.pop();
                if !has_advanced {
                    if stack.len() > 1 {
                        stack.pop();
                    }
                    let scopes = stack.last().map_or(scopes, |frame| frame.content_scopes);
                    return produce(out, scopes, end);
                }
            }
            if has_advanced {
                at = to;
                is_first_line = false;
            }
        }
    }

    /// Cierra los bloques `while` que esta línea ya no cumple. Devuelve si sigue siendo el principio
    /// del archivo, por dónde continuar y dónde vale `\G`.
    fn check_while(&mut self, line: &Line, mut is_first_line: bool, stack: &mut Vec<Frame>, out: &mut Vec<Token>) -> (bool, usize, Option<usize>) {
        let mut at = 0;
        let mut anchor = stack.last().is_some_and(|frame| frame.begin_took_eol).then_some(0);
        for depth in 0..stack.len() {
            let RuleKind::Block { closing, is_while: true, .. } = &self.rules[stack[depth].rule as usize].kind else {
                continue;
            };
            let pattern = stack[depth].closing.unwrap_or(closing.pattern);
            let anchors = Anchors { is_first_line, is_at_anchor: anchor == Some(at) };
            let Some(captures) = self.patterns.captures(pattern, line.text, at, anchors) else {
                stack.truncate(depth);
                break;
            };
            let Some(whole) = captures.first().cloned().flatten() else { continue };
            // Lo de dentro sigue abierto: se aparta mientras se analiza lo que cumple.
            let above = stack.split_off(depth + 1);
            let scopes = stack[depth].content_scopes;
            produce(out, scopes, whole.start);
            self.capture(line, is_first_line, stack, out, closing_captures, &captures);
            produce(out, scopes, whole.end);
            stack.extend(above);
            anchor = Some(whole.end);
            if whole.end > at {
                at = whole.end;
                is_first_line = false;
            }
        }
        (is_first_line, at, anchor)
    }

    /// Lo primero que aparece desde `at`: una regla, el cierre del bloque o una inyección.
    fn find_next(&mut self, line: &Line, at: usize, anchors: Anchors, stack: &[Frame]) -> Option<Found> {
        let top = stack.last()?;
        let mut closing = None;
        let mut closes_last = false;
        if let RuleKind::Block { closing: end, is_while: false, closes_last: last, .. } = &self.rules[top.rule as usize].kind {
            closing = Some(top.closing.unwrap_or(end.pattern));
            closes_last = *last;
        }
        let mut best: Option<Found> = None;
        if let Some(pattern) = closing.filter(|_| !closes_last) {
            best = self.find(line, pattern, at, anchors).map(|range| Found { rule: None, pattern, range });
        }
        self.find_in(top.rule, line, at, anchors, &mut best);
        if let Some(pattern) = closing.filter(|_| closes_last) {
            let range = self.find(line, pattern, at, anchors);
            if let Some(range) = range.filter(|range| best.as_ref().is_none_or(|best| range.0 < best.range.0)) {
                best = Some(Found { rule: None, pattern, range });
            }
        }
        if line.root.injections.is_empty() {
            return best;
        }

        let mut injected: Option<Found> = None;
        let mut has_priority = false;
        for (index, injection) in line.root.injections.iter().enumerate() {
            let key = (line.root.rule, index as u32, top.content_scopes);
            let is_wanted = match self.injected.get(&key) {
                Some(wanted) => *wanted,
                None => {
                    let mut path: Vec<&str> = self.scopes.path(top.content_scopes).collect();
                    path.reverse();
                    let wanted = injection.selector.matches(&path);
                    self.injected.insert(key, wanted);
                    wanted
                }
            };
            if !is_wanted {
                continue;
            }
            let before = injected.as_ref().map(|found| found.range.0);
            self.find_in(injection.rule, line, at, anchors, &mut injected);
            let now = injected.as_ref().map(|found| found.range.0);
            if now != before {
                has_priority = injection.selector.priority < 0;
            }
            if now == Some(at) {
                break;
            }
        }
        match (best, injected) {
            (Some(own), Some(guest)) if own.range.0 < guest.range.0 || own.range.0 == guest.range.0 && !has_priority => Some(own),
            (own, guest) => guest.or(own),
        }
    }

    /// Mejora `best` con lo que busca `rule`: gana lo que empieza antes y, a igualdad, lo que ya había.
    fn find_in(&mut self, rule: RuleId, line: &Line, at: usize, anchors: Anchors, best: &mut Option<Found>) {
        if best.as_ref().is_some_and(|best| best.range.0 == at) {
            return;
        }
        for (pattern, rule) in self.search_of(rule).iter() {
            let Some(range) = self.find(line, *pattern, at, anchors) else { continue };
            if best.as_ref().is_none_or(|best| range.0 < best.range.0) {
                *best = Some(Found { rule: Some(*rule), pattern: *pattern, range });
                if range.0 == at {
                    return;
                }
            }
        }
    }

    fn find(&mut self, line: &Line, pattern: PatternId, at: usize, anchors: Anchors) -> Option<(usize, usize)> {
        if self.patterns.is_anchored(pattern) {
            return self.patterns.find(pattern, line.text, at, anchors);
        }
        let index = pattern as usize;
        if self.remembered.len() <= index {
            self.remembered.resize(self.patterns.len(), Remembered { line: 0, range: None });
        }
        let known = self.remembered[index];
        if known.line == self.line && known.range.is_none_or(|(from, _)| from >= at) {
            return known.range;
        }
        let range = self.patterns.find(pattern, line.text, at, anchors);
        self.remembered[index] = Remembered { line: self.line, range };
        range
    }

    fn search_of(&mut self, rule: RuleId) -> Arc<[(PatternId, RuleId)]> {
        if let Some(search) = self.searches.get(&rule) {
            return Arc::clone(search);
        }
        let mut out = Vec::new();
        let start = &self.rules[rule as usize];
        // Un grupo ya abierto no aporta nada nuevo, y puede incluirse a sí mismo.
        let mut seen = HashSet::new();
        let mut pending = match start.kind {
            RuleKind::Block { .. } => start.patterns.clone(),
            _ => vec![rule],
        };
        pending.reverse();
        while let Some(id) = pending.pop() {
            let rule = &self.rules[id as usize];
            match &rule.kind {
                RuleKind::Match { pattern, .. } => out.push((*pattern, id)),
                RuleKind::Block { begin, .. } => out.push((*begin, id)),
                RuleKind::Group if seen.insert(id) => pending.extend(rule.patterns.iter().rev()),
                RuleKind::Group => {}
                RuleKind::External { scope, name, base } => {
                    let (scope, name, base) = (scope.clone(), name.clone(), base.clone());
                    let unit = self.unit(&scope, &base);
                    pending.extend(unit.and_then(|unit| match name {
                        Some(name) => unit.named.get(&name).copied(),
                        None => Some(unit.rule),
                    }));
                }
            }
        }
        let search: Arc<[(PatternId, RuleId)]> = out.into();
        self.searches.insert(rule, Arc::clone(&search));
        search
    }

    /// Reparte los ámbitos de las capturas del bloque o la regla que está en lo alto de `stack`.
    fn capture(
        &mut self,
        line: &Line,
        is_first_line: bool,
        stack: &mut Vec<Frame>,
        out: &mut Vec<Token>,
        which: fn(&RuleKind) -> &CaptureRules,
        captures: &[Option<Range<usize>>],
    ) {
        let Some(top) = stack.last() else { return };
        let (owner, scopes) = (top.rule as usize, top.content_scopes);
        let Some(limit) = captures.first().cloned().flatten().map(|whole| whole.end) else { return };
        // Capturas abiertas, una dentro de otra: hasta dónde llegan y sus ámbitos.
        let mut open: Vec<(usize, ScopeId)> = Vec::new();
        for (index, range) in captures.iter().enumerate() {
            let Some(rule) = which(&self.rules[owner].kind).get(index).and_then(Option::as_ref) else { continue };
            let Some(range) = range.clone().filter(|range| !range.is_empty()) else { continue };
            if range.start > limit {
                break;
            }
            while let Some((end, scopes)) = open.last().copied().filter(|(end, _)| *end <= range.start) {
                produce(out, scopes, end);
                open.pop();
            }
            let outside = open.last().map_or(scopes, |(_, scopes)| *scopes);
            produce(out, outside, range.start);

            let name = rule.name.as_ref().map(|name| name.resolve(line.text, captures));
            if let Some(inner) = rule.rule {
                let name_scopes = name.map_or(scopes, |name| self.scopes.push(scopes, &name));
                let content = rule.content_name.as_ref().map(|name| name.resolve(line.text, captures));
                let content_scopes = content.map_or(name_scopes, |name| self.scopes.push(name_scopes, &name));
                let depth = stack.len();
                if depth > MAX_DEPTH {
                    continue;
                }
                stack.push(Frame { entered_at: Some(range.start), content_scopes, ..Frame::new(inner, name_scopes) });
                let part = Line { text: &line.text[..range.end], root: line.root };
                // Lo que se recuerde ahí dentro es de un texto más corto.
                let outer = self.line;
                self.scan(&part, is_first_line && range.start == 0, range.start, stack, out, false);
                self.line = outer;
                stack.truncate(depth);
            } else if let Some(name) = name {
                open.push((range.end, self.scopes.push(outside, &name)));
            }
        }
        while let Some((end, scopes)) = open.pop() {
            produce(out, scopes, end);
        }
    }
}

fn opening_captures(kind: &RuleKind) -> &CaptureRules {
    match kind {
        RuleKind::Block { begin_captures, .. } => begin_captures,
        _ => &NO_CAPTURES,
    }
}

fn closing_captures(kind: &RuleKind) -> &CaptureRules {
    match kind {
        RuleKind::Block { closing_captures, .. } => closing_captures,
        _ => &NO_CAPTURES,
    }
}

fn match_captures(kind: &RuleKind) -> &CaptureRules {
    match kind {
        RuleKind::Match { captures, .. } => captures,
        _ => &NO_CAPTURES,
    }
}

static NO_CAPTURES: CaptureRules = Vec::new();

/// Añade un tramo hasta `end`, salvo que ya se hubiera pasado de ahí.
fn produce(out: &mut Vec<Token>, scopes: ScopeId, end: usize) {
    let from = out.last().map_or(0, |(end, _)| *end);
    if end <= from {
        return;
    }
    match out.last_mut() {
        Some((last, same)) if *same == scopes => *last = end,
        _ => out.push((end, scopes)),
    }
}
