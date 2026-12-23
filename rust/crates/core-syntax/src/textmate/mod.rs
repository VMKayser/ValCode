//! Colores por gramáticas TextMate, las mismas que usa VS Code y con su mismo recorrido.

mod bundled;
mod grammar;
mod pattern;
mod selector;
mod tokenizer;

use crate::theme::{is_within, WorkbenchThemeColors};
use crate::ByteStyleSpan;
use grammar::{Injection, Root};
use selector::Selector;
use std::collections::HashMap;
use std::ops::Range;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Instant;
use tokenizer::{Frame, ScopeId, Token, Tokenizer};

pub use bundled::bundled_languages;

/// Cuántas líneas ya coloreadas se guardan por documento.
const MAX_KEPT_LINES: usize = 4096;

/// Una gramática `.tmLanguage`.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GrammarSource {
    pub scope: String,
    /// El lenguaje que colorea; ninguno si solo la incluyen otras.
    pub language: Option<String>,
    pub file: GrammarFile,
    /// Los ámbitos de las gramáticas en las que se mete.
    pub injects_into: Vec<String>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum GrammarFile {
    /// De una extensión instalada.
    Path(PathBuf),
    /// De las que trae VS Code.
    Bundled(String),
}

impl GrammarFile {
    fn read(&self) -> Option<Vec<u8>> {
        match self {
            GrammarFile::Path(path) => std::fs::read(path).ok(),
            GrammarFile::Bundled(name) => bundled::read(name),
        }
    }
}

/// Las gramáticas disponibles. Cada una se prepara la primera vez que un archivo la necesita.
pub struct TextMateEngine {
    tokenizer: Tokenizer,
    extension_sources: Vec<GrammarSource>,
    roots: HashMap<String, Option<Arc<Root>>>,
    styles: Styles,
    /// Distingue lo guardado en un [`TextMateDocCache`] con otras gramáticas.
    generation: u64,
}

impl Default for TextMateEngine {
    fn default() -> Self {
        Self::new()
    }
}

impl TextMateEngine {
    pub fn new() -> Self {
        Self::with(Vec::new())
    }

    fn with(extension_sources: Vec<GrammarSource>) -> Self {
        static GENERATIONS: AtomicU64 = AtomicU64::new(1);
        let mut tokenizer = Tokenizer::default();
        tokenizer.library.sources = bundled::grammars();
        tokenizer.library.sources.extend(extension_sources.iter().cloned());
        Self {
            tokenizer,
            extension_sources,
            roots: HashMap::new(),
            styles: Styles::default(),
            generation: GENERATIONS.fetch_add(1, Ordering::Relaxed),
        }
    }

    /// Cambia las gramáticas de las extensiones. Devuelve si había algo que cambiar.
    pub fn set_grammars(&mut self, sources: Vec<GrammarSource>) -> bool {
        let is_new = sources != self.extension_sources;
        if is_new {
            *self = Self::with(sources);
        }
        is_new
    }

    fn root(&mut self, language_id: &str) -> Option<Arc<Root>> {
        if let Some(root) = self.roots.get(language_id) {
            return root.clone();
        }
        let sources = &self.tokenizer.library.sources;
        let scope = sources.iter().rev().find(|s| s.language.as_deref() == Some(language_id)).map(|s| s.scope.clone());
        let root = scope.and_then(|scope| self.build_root(&scope)).map(Arc::new);
        self.roots.insert(language_id.to_owned(), root.clone());
        root
    }

    fn build_root(&mut self, scope: &str) -> Option<Root> {
        let unit = self.tokenizer.unit(scope, scope)?;
        let mut injections = Vec::new();
        let mut inject = |selector: &str, rule| {
            injections.extend(Selector::parse(selector).into_iter().map(|selector| Injection { selector, rule }));
        };
        unit.injections.iter().for_each(|(selector, rule)| inject(selector, *rule));
        let sources = &self.tokenizer.library.sources;
        let is_guest = |source: &&GrammarSource| source.injects_into.iter().any(|target| is_within(scope, target));
        let guests: Vec<String> = sources.iter().filter(is_guest).map(|source| source.scope.clone()).collect();
        for guest in guests {
            if let Some(guest) = self.tokenizer.unit(&guest, scope) {
                inject(guest.injection_selector.as_deref().unwrap_or_default(), guest.rule);
            }
        }
        injections.sort_by_key(|injection| injection.selector.priority);
        Some(Root { rule: unit.rule, injections, scopes: self.tokenizer.scopes.root(scope) })
    }

    /// Colorea `[first_line..end_line)` y dice si quedó algo por recorrer: a partir de `deadline` se
    /// deja para la próxima vez y mientras tanto se da lo último que se supo, o una aproximación.
    /// `get_line` da cada línea sin su salto.
    pub fn highlight_lines(
        &mut self,
        language_id: &str,
        cache: &mut TextMateDocCache,
        lines: Range<usize>,
        theme: &WorkbenchThemeColors,
        deadline: Option<Instant>,
        mut get_line: impl FnMut(usize) -> String,
    ) -> (Vec<Vec<ByteStyleSpan>>, bool) {
        let Some(root) = self.root(language_id) else {
            return (vec![Vec::new(); lines.len()], false);
        };
        if cache.generation != self.generation {
            *cache = TextMateDocCache { generation: self.generation, ..TextMateDocCache::default() };
        }
        if cache.lines.len() < lines.end {
            cache.lines.resize_with(lines.end, CachedLine::default);
        }
        let start = |cache: &TextMateDocCache, line: usize| {
            cache.lines[line].start.clone().unwrap_or_else(|| Arc::new(vec![Frame::new(root.rule, root.scopes)]))
        };

        let mut has_time = true;
        while cache.checked < lines.end && has_time {
            let line = cache.checked;
            if !cache.lines[line].is_known {
                let before = start(cache, line);
                let (tokens, after) = self.tokenize(&root, line, &get_line(line), &before);
                cache.keep(line, lines.contains(&line).then_some(tokens));
                cache.lines[line].is_known = true;
                if let Some(next) = cache.lines.get_mut(line + 1) {
                    // Si la línea siguiente empieza igual que antes, lo que se sabía de ella sigue valiendo.
                    if next.start.as_ref() != Some(&after) {
                        next.is_known = false;
                        next.start = Some(if after == before { before } else { after });
                    }
                }
                has_time = deadline.is_none_or(|deadline| Instant::now() < deadline);
            }
            cache.checked += 1;
        }

        // Lo que aún no se vio nunca se colorea como si el archivo empezara ahí.
        let mut guessed = None;
        for line in lines.clone() {
            if cache.lines[line].tokens.is_none() {
                let before = if line < cache.checked { start(cache, line) } else { guessed.unwrap_or_else(|| start(cache, line)) };
                let (tokens, after) = self.tokenize(&root, line, &get_line(line), &before);
                cache.keep(line, Some(tokens));
                guessed = Some(after);
            }
        }
        self.styles.use_theme(theme);
        let is_pending = cache.checked < lines.end;
        (lines.map(|line| self.spans(cache.lines[line].tokens.as_deref().unwrap_or_default(), theme)).collect(), is_pending)
    }

    /// Los tramos de una línea y los bloques que deja abiertos.
    fn tokenize(&mut self, root: &Root, line: usize, text: &str, before: &[Frame]) -> (Vec<Token>, Arc<Vec<Frame>>) {
        let mut stack = before.to_vec();
        let mut tokens = self.tokenizer.tokenize(root, &format!("{text}\n"), line == 0, &mut stack);
        // El salto de línea no se pinta.
        if let Some(last) = tokens.iter().position(|(to, _)| *to >= text.len()) {
            tokens.truncate(last + 1);
            tokens[last].0 = text.len();
        }
        (tokens, Arc::new(stack))
    }

    fn spans(&mut self, tokens: &[Token], theme: &WorkbenchThemeColors) -> Vec<ByteStyleSpan> {
        let mut spans: Vec<ByteStyleSpan> = Vec::with_capacity(tokens.len());
        let mut start_byte = 0;
        for (end_byte, scopes) in tokens.iter().copied().filter(|(end, _)| *end > 0) {
            let (fg_argb, style_flags) = self.styles.of(scopes, &self.tokenizer, theme);
            match spans.last_mut() {
                Some(last) if last.fg_argb == fg_argb && last.style_flags == style_flags => last.end_byte = end_byte,
                _ => spans.push(ByteStyleSpan { start_byte, end_byte, fg_argb, style_flags }),
            }
            start_byte = end_byte;
        }
        spans
    }
}

/// Lo que el tema dice de cada pila de ámbitos, ya resuelto.
#[derive(Default)]
struct Styles {
    theme: (String, u32, usize),
    known: Vec<Option<(u32, u8)>>,
}

impl Styles {
    fn use_theme(&mut self, theme: &WorkbenchThemeColors) {
        let identity = (theme.name.clone(), theme.editor_fg, theme.token_rules.len());
        if self.theme != identity {
            *self = Self { theme: identity, known: Vec::new() };
        }
    }

    fn of(&mut self, scopes: ScopeId, tokenizer: &Tokenizer, theme: &WorkbenchThemeColors) -> (u32, u8) {
        let index = scopes as usize;
        if self.known.len() <= index {
            self.known.resize(tokenizer.scopes.len(), None);
        }
        if let Some(style) = self.known[index] {
            return style;
        }
        let inherited = tokenizer.scopes.parent(scopes).map_or((theme.editor_fg, 0), |parent| self.of(parent, tokenizer, theme));
        let mut path = tokenizer.scopes.path(scopes);
        let (fg, flags) = path.next().map_or((None, None), |scope| theme.style_of_scope(scope, path));
        let style = (fg.unwrap_or(inherited.0), flags.unwrap_or(inherited.1));
        self.known[index] = Some(style);
        style
    }
}

#[derive(Clone, Default)]
struct CachedLine {
    /// Los bloques abiertos al empezar la línea. Ninguno si aún no se llegó a ella.
    start: Option<Arc<Vec<Frame>>>,
    /// Si, empezando así, deja abiertos los que dice la línea siguiente.
    is_known: bool,
    tokens: Option<Vec<Token>>,
}

/// Lo que se sabe de un documento. Tras editarlo se conserva lo demás, a falta de comprobarlo.
#[derive(Clone, Default)]
pub struct TextMateDocCache {
    generation: u64,
    lines: Vec<CachedLine>,
    /// Las líneas anteriores a esta están comprobadas, y esta empieza como dice.
    checked: usize,
    /// Cuántas líneas guardan sus tramos.
    kept: usize,
}

impl TextMateDocCache {
    /// Desde la línea `line` se cambiaron `removed` saltos de línea por `added`.
    pub fn edit(&mut self, line: usize, removed: usize, added: usize) {
        self.checked = self.checked.min(line);
        let Some(first) = self.lines.get_mut(line) else { return };
        first.is_known = false;
        let after = (line + 1 + removed).min(self.lines.len());
        self.lines.splice(line + 1..after, std::iter::repeat_n(CachedLine::default(), added));
    }

    fn keep(&mut self, line: usize, tokens: Option<Vec<Token>>) {
        if self.kept >= MAX_KEPT_LINES {
            self.lines.iter_mut().for_each(|line| line.tokens = None);
            self.kept = 0;
        }
        self.kept += usize::from(tokens.is_some());
        self.lines[line].tokens = tokens;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::Path;

    impl TextMateEngine {
        /// Los tramos de cada línea con todos sus ámbitos, de fuera hacia dentro.
        fn scopes_of(&mut self, language_id: &str, lines: &[&str]) -> Vec<Vec<(String, String)>> {
            let root = self.root(language_id).unwrap();
            let mut stack = vec![Frame::new(root.rule, root.scopes)];
            let line = |(index, line): (usize, &&str)| {
                let mut from = 0;
                let mut spans = Vec::new();
                for (end, scopes) in self.tokenizer.tokenize(&root, &format!("{line}\n"), index == 0, &mut stack) {
                    let text = &line[from..end.min(line.len())];
                    let mut path: Vec<&str> = self.tokenizer.scopes.path(scopes).collect();
                    path.reverse();
                    if !text.is_empty() {
                        spans.push((text.to_owned(), path.join(" ")));
                    }
                    from = end.min(line.len());
                }
                spans
            };
            lines.iter().enumerate().map(line).collect()
        }
    }

    fn engine(grammars: &[(&str, &str)]) -> (tempfile::TempDir, TextMateEngine) {
        let dir = tempfile::tempdir().unwrap();
        let sources = grammars
            .iter()
            .enumerate()
            .map(|(i, (scope, json))| {
                let path = dir.path().join(format!("{i}.json"));
                std::fs::write(&path, json).unwrap();
                GrammarSource {
                    scope: (*scope).to_owned(),
                    language: Some(format!("lang{i}")),
                    file: GrammarFile::Path(path),
                    injects_into: Vec::new(),
                }
            })
            .collect();
        let mut engine = TextMateEngine::new();
        engine.set_grammars(sources);
        (dir, engine)
    }

    #[test]
    fn a_vscode_grammar_colours_blocks_captures_and_nested_rules() {
        let (_dir, mut engine) = engine(&[(
            "source.demo",
            r##"{
                // Las gramáticas a veces traen comentarios.
                "scopeName": "source.demo",
                "patterns": [{ "include": "#value" }, { "include": "#missing" }, { "match": "(roto", "name": "invalid" }],
                "repository": {
                    "value": { "patterns": [{ "include": "#list" }, { "include": "#string" }, { "include": "#call" }, { "include": "#end" }] },
                    "list": {
                        "begin": "\\[", "end": "\\]", "name": "meta.list",
                        "beginCaptures": { "0": { "name": "punctuation.open" } },
                        "endCaptures": { "0": { "name": "punctuation.close" } },
                        "patterns": [{ "include": "$self" }]
                    },
                    "string": {
                        "begin": "(['\"])", "end": "\\1", "name": "string.quoted", "contentName": "meta.inside",
                        "patterns": [{ "match": "\\\\.", "name": "constant.character.escape" }]
                    },
                    "call": { "match": "(\\w+)(\\()", "captures": { "1": { "name": "entity.name.function" }, "2": { "name": "punctuation.$1.paren" } } },
                    "end": { "match": "fin$", "name": "keyword.control" }
                }
            }"##,
        )]);
        let mut line = |text: &str| engine.scopes_of("lang0", &[text]).remove(0);
        assert_eq!(
            line("[f('a\"\\n')]"),
            [
                ("[", "source.demo meta.list punctuation.open"),
                ("f", "source.demo meta.list entity.name.function"),
                ("(", "source.demo meta.list punctuation.f.paren"),
                ("'", "source.demo meta.list string.quoted"),
                ("a\"", "source.demo meta.list string.quoted meta.inside"),
                ("\\n", "source.demo meta.list string.quoted meta.inside constant.character.escape"),
                ("'", "source.demo meta.list string.quoted"),
                (")", "source.demo meta.list"),
                ("]", "source.demo meta.list punctuation.close"),
            ]
            .map(|(text, scopes)| (text.to_owned(), scopes.to_owned()))
        );
        assert_eq!(line("fin"), [("fin".to_owned(), "source.demo keyword.control".to_owned())]);
        assert_eq!(line("fin de"), [("fin de".to_owned(), "source.demo".to_owned())]);
    }

    #[test]
    fn a_while_block_ends_with_the_first_line_that_does_not_match() {
        let (_dir, mut engine) = engine(&[(
            "text.demo",
            r##"{ "scopeName": "text.demo", "patterns": [{
                "begin": "^> ", "while": "^> ", "name": "markup.quote",
                "patterns": [{ "begin": "<", "end": ">", "name": "meta.tag" }]
            }] }"##,
        )]);
        let lines = engine.scopes_of("lang0", &["> uno <a", "> dos", "tres"]);
        assert_eq!(lines[1].last().unwrap().1, "text.demo markup.quote meta.tag");
        assert_eq!(lines[2], [("tres".to_owned(), "text.demo".to_owned())]);
    }

    #[test]
    fn grammars_include_each_other_and_use_the_bundled_ones() {
        let (_dir, mut engine) = engine(&[
            (
                "text.host",
                r##"{ "scopeName": "text.host", "patterns": [
                    { "begin": "<script>", "end": "</script>", "name": "meta.script", "patterns": [{ "include": "source.ts" }] },
                    { "include": "source.guest" }, { "include": "source.guest#word" }, { "include": "source.nadie" }
                ] }"##,
            ),
            (
                "source.guest",
                r##"{ "scopeName": "source.guest", "patterns": [{ "include": "text.host" }, { "match": "\\d+", "name": "constant.numeric" }],
                    "repository": { "word": { "match": "hola", "name": "keyword.guest" } } }"##,
            ),
        ]);
        let mut last = |text: &str| engine.scopes_of("lang0", &[text]).remove(0).pop().unwrap();
        assert_eq!(last("12"), ("12".to_owned(), "text.host constant.numeric".to_owned()));
        assert_eq!(last("hola"), ("hola".to_owned(), "text.host keyword.guest".to_owned()));
        assert_eq!(last("<script>f(1)</script>12"), ("12".to_owned(), "text.host constant.numeric".to_owned()));
        assert!(engine.scopes_of("lang0", &["<script>let a"])[0].iter().any(|(t, s)| t == "let" && s.contains("storage.type")));
    }

    #[test]
    fn captures_are_analysed_with_their_own_rules_and_guests_get_in() {
        let (_dir, mut engine) = engine(&[
            (
                "text.demo",
                r##"{ "scopeName": "text.demo", "patterns": [
                    { "match": "<(\\w+)>(.*)$", "captures": {
                        "1": { "name": "entity.$1" },
                        "2": { "name": "meta.rest", "patterns": [{ "match": "\\d+", "name": "constant.numeric" }] } } },
                    { "match": "# .*", "name": "comment.line" }
                ] }"##,
            ),
            (
                "guest.injection",
                r##"{ "scopeName": "guest.injection", "injectionSelector": "L:text.demo -comment",
                    "patterns": [{ "match": "TODO", "name": "keyword.todo" }] }"##,
            ),
        ]);
        let mut sources = engine.extension_sources.clone();
        assert_eq!(
            engine.scopes_of("lang0", &["<b>a 12"])[0],
            [("<", ""), ("b", " entity.b"), (">", ""), ("a ", " meta.rest"), ("12", " meta.rest constant.numeric")]
                .map(|(text, scopes)| (text.to_owned(), format!("text.demo{scopes}")))
        );
        assert_eq!(engine.scopes_of("lang0", &["TODO"])[0][0].1, "text.demo");

        sources[1].injects_into = vec!["text".to_owned()];
        assert!(engine.set_grammars(sources));
        assert_eq!(engine.scopes_of("lang0", &["TODO"])[0][0].1, "text.demo keyword.todo");
        assert_eq!(engine.scopes_of("lang0", &["# TODO"])[0][0].1, "text.demo comment.line");
    }

    #[test]
    fn every_bundled_language_with_a_grammar_can_be_highlighted() {
        let mut engine = TextMateEngine::new();
        let theme = crate::ThemeRegistry::load_builtin("Dark Modern").unwrap();
        let languages: Vec<String> = bundled::grammars().into_iter().filter_map(|source| source.language).collect();
        assert!(languages.len() > 55, "{languages:?}");
        for language in languages {
            let lines = ["# uno // dos", "\"tres\" <a b='1'> { }"];
            let mut cache = TextMateDocCache::default();
            let (spans, _) = engine.highlight_lines(&language, &mut cache, 0..2, &theme, None, |i| lines[i].to_owned());
            assert!(spans.iter().zip(lines).all(|(spans, line)| spans.last().unwrap().end_byte == line.len()), "{language}");
        }
        assert!(bundled_languages().iter().any(|l| l.id == "powershell" && l.line_comment.as_deref() == Some("#")));
    }

    fn walk(dir: &Path, out: &mut Vec<PathBuf>) {
        for entry in std::fs::read_dir(dir).unwrap().flatten() {
            let path = entry.path();
            if path.is_dir() {
                walk(&path, out);
            } else {
                out.push(path);
            }
        }
    }

    /// Cuenta las expresiones que no se pueden compilar, en las gramáticas de fábrica y en `EXTENSIONS`.
    #[test]
    #[ignore = "tarda; sirve para mejorar la traducción de expresiones"]
    fn list_unsupported_patterns() {
        fn walk_patterns(value: &serde_json::Value, out: &mut std::collections::BTreeSet<String>) {
            match value {
                serde_json::Value::Object(map) => {
                    out.extend(["match", "begin", "end", "while"].iter().filter_map(|key| map.get(*key)?.as_str()).map(str::to_owned));
                    map.values().for_each(|v| walk_patterns(v, out));
                }
                serde_json::Value::Array(list) => list.iter().for_each(|v| walk_patterns(v, out)),
                _ => {}
            }
        }
        let mut patterns = std::collections::BTreeSet::new();
        let mut files = Vec::new();
        if let Ok(dir) = std::env::var("EXTENSIONS") {
            walk(Path::new(&dir), &mut files);
        }
        let own = bundled::grammars().into_iter().map(|source| source.file);
        for file in own.chain(files.into_iter().map(GrammarFile::Path)) {
            let bytes = file.read().unwrap();
            let json = serde_json::from_slice(&bytes).or_else(|_| plist::from_bytes(&bytes));
            json.iter().for_each(|json| walk_patterns(json, &mut patterns));
        }
        let anchors = pattern::Anchors { is_first_line: true, is_at_anchor: true };
        let failed: Vec<(String, &String)> = patterns
            .iter()
            .filter_map(|p| Some((pattern::compile(p, anchors).err()?, p)))
            // Un cierre que nombra capturas de su apertura solo se compila con ellas puestas.
            .filter(|(error, _)| !error.contains("back reference"))
            .collect();
        println!("{} de {} expresiones", failed.len(), patterns.len());
        failed.iter().for_each(|(error, pattern)| println!("{error}\t{}", pattern.replace('\n', "⏎")));
    }

    /// Escribe los ámbitos de cada tramo para compararlos con los de VS Code: `SAMPLES` es un archivo
    /// con líneas `ámbito<TAB>muestra` y `EXTENSIONS`, una carpeta con extensiones sin comprimir.
    #[test]
    #[ignore = "necesita extensiones y muestras"]
    fn dump_scopes() {
        let mut files = Vec::new();
        walk(Path::new(&std::env::var("EXTENSIONS").unwrap()), &mut files);
        files.sort();
        let mut sources = Vec::new();
        for path in files.iter().filter(|path| path.ends_with("package.json")) {
            let manifest: serde_json::Value = serde_json::from_slice(&std::fs::read(path).unwrap()).unwrap();
            let dir = path.parent().unwrap();
            sources.extend(crate::manifest::contributed_grammars(&manifest["contributes"], &|file| {
                let file = dir.join(file);
                file.is_file().then_some(GrammarFile::Path(file))
            }));
        }
        for source in &mut sources {
            source.language = Some(source.scope.clone());
        }
        for sample in std::fs::read_to_string(std::env::var("SAMPLES").unwrap()).unwrap().lines() {
            let (scope, file) = sample.split_once('\t').unwrap();
            let mut engine = TextMateEngine::new();
            engine.set_grammars(sources.clone());
            for source in bundled::grammars() {
                engine.tokenizer.library.sources.insert(0, GrammarSource { language: Some(source.scope.clone()), ..source });
            }
            let text = std::fs::read_to_string(file).unwrap();
            let lines: Vec<&str> = text.lines().collect();
            let started = std::time::Instant::now();
            let spans = engine.scopes_of(scope, &lines);
            let first = started.elapsed().as_millis();
            engine.scopes_of(scope, &lines);
            eprintln!("{scope}: {} líneas, primera vez {first} ms, segunda {} ms", lines.len(), started.elapsed().as_millis() - first);
            std::fs::write(format!("{file}.tokens.json"), serde_json::to_string(&spans).unwrap()).unwrap();
        }
    }
}
