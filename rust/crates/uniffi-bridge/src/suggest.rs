//! Las sugerencias que salen junto al cursor al escribir: las del servidor de lenguaje, los snippets y,
//! si el servidor no da ninguna, las palabras de los archivos abiertos. Es el mismo reparto que hace VS Code.

use crate::extension_host::ExtensionCallDto;
use crate::extension_page::{Links, MarkdownBlockDto};
use crate::snippet_variables::SnippetVariables;
use crate::{ask_all, sync_syntax_incremental, token_kind_at, EngineState, OpenDocumentEntry, ValCodeEngine};
use core_buffer::snippet::{Snippet, SnippetPlace};
use core_buffer::selection::is_word_char;
use core_buffer::Document;
use core_languages::canonical_id;
use core_languages::configuration::TokenKind;
use core_lsp::{LspClient, LspCompletionItem, LspTextEdit};
use core_syntax::CodeSnippet;
use nucleo_matcher::pattern::{Atom, AtomKind, CaseMatching, Normalization};
use nucleo_matcher::{Config, Matcher, Utf32Str};
use ropey::Rope;
use serde_json::Value;
use std::collections::BTreeSet;
use std::sync::Arc;

const MAX_SHOWN: usize = 100;
/// Lo que se mira de cada archivo para sacar sus palabras.
const WORDS_BYTES: usize = 512 * 1024;

/// Por qué se piden.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum SuggestTrigger {
    /// Se acaba de teclear `text`.
    Typed { text: String },
    /// `Ctrl+Espacio`.
    Invoked,
    /// Se borró algo o se movió el cursor: solo siguen las que ya había.
    Moved,
    /// Se llegó a un hueco de un snippet, que puede tener opciones fijas.
    SnippetStop,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SuggestionsDto {
    pub items: Vec<SuggestionDto>,
    /// Cuál se elige de entrada.
    pub selected: u32,
    /// Celdas entre el principio de la palabra y el cursor.
    pub word_cells: u32,
    /// Falta preguntar al servidor de lenguaje, con [`ValCodeEngine::suggest_from_server`].
    pub needs_server: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SuggestionDto {
    pub label: String,
    /// Un icono de VS Code, como `symbol-method`.
    pub icon: String,
    /// Va pegado al nombre, más apagado: los parámetros, por ejemplo.
    pub signature: String,
    /// A la derecha, siempre.
    pub note: String,
    /// A la derecha, solo en la elegida.
    pub detail: String,
    /// Las letras de `label` que coinciden con lo escrito.
    pub matches_utf16: Vec<u32>,
    pub is_deprecated: bool,
    /// Tiene algo que contar en [`ValCodeEngine::suggestion_details`].
    pub has_details: bool,
    /// El servidor puede contar más, con [`ValCodeEngine::resolve_suggestion`].
    pub needs_server: bool,
}

/// Qué pasó al aceptar una sugerencia.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SuggestionOutcome {
    /// No se escribió: con `Intro` depende de `editor.acceptSuggestionOnEnter`.
    Rejected,
    Written,
    /// Escrita, pero falta saber si trae un `import`: lo pone [`ValCodeEngine::finish_suggestion`].
    NeedsServer,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SuggestionDetailsDto {
    pub detail: String,
    pub documentation: Vec<MarkdownBlockDto>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum Source {
    Server,
    Snippet,
    Word,
    /// Una opción fija de un hueco.
    Choice,
}

#[derive(Clone)]
struct Suggestion {
    source: Source,
    label: String,
    icon: &'static str,
    signature: String,
    note: String,
    detail: String,
    /// En Markdown. La de un snippet se saca de lo que inserta.
    documentation: String,
    filter: String,
    sort: String,
    insert: String,
    is_snippet: bool,
    /// Columna de la línea, en bytes, desde la que reemplaza.
    start: usize,
    /// Bytes de detrás del cursor que también reemplaza.
    after: usize,
    is_preselected: bool,
    is_deprecated: bool,
    elsewhere: Vec<LspTextEdit>,
    /// Lo que hay que mandarle al servidor para que cuente el resto.
    unresolved: Option<Arc<Value>>,
    /// Quién la ofreció.
    client: Option<Arc<LspClient>>,
    /// Lo que pide hacer después de escribirla.
    then: Option<ExtensionCallDto>,
}

/// Una sugerencia ya escrita de la que falta saber qué más cambia.
pub(crate) struct AcceptedSuggestion {
    item: Arc<Value>,
    client: Arc<LspClient>,
    /// Lo que había delante de la palabra: si ya no es igual, lo que diga el servidor no encaja.
    before: Rope,
    line: u32,
    col_utf16: u32,
    /// Cómo quedó el documento al escribirla.
    revision: u64,
}

#[derive(Clone, Debug, Eq, PartialEq)]
enum Server {
    /// No hay, o no hace falta.
    Unneeded,
    Needed { trigger: Option<String> },
    Asked { trigger: Option<String> },
    /// Ya contestó; `is_partial` si con otra letra hay que volver a preguntar.
    Answered { is_partial: bool },
}

/// La lista abierta de un documento.
pub(crate) struct Suggestions {
    line: usize,
    /// Columna donde empieza la palabra, en bytes.
    start: usize,
    items: Vec<Suggestion>,
    /// Las que se ven, por orden.
    shown: Vec<usize>,
    server: Server,
    /// Se pidió, o viene tras un punto: sigue abierta aunque aún no haya nada escrito.
    allows_empty: bool,
}

/// La línea del cursor principal y su columna en bytes.
pub(crate) fn caret(doc: &Document) -> (usize, usize, String) {
    let (line, col) = doc.byte_to_line_col(doc.selections().primary().head.0);
    let text = doc.line_text(line).unwrap_or_default();
    (line, col.min(text.len()), text)
}

pub(crate) fn word_start(text: &str, col: usize) -> usize {
    text[..col].char_indices().rev().take_while(|(_, c)| is_word_char(*c)).last().map_or(col, |(at, _)| at)
}

fn icon_of_kind(kind: u8) -> &'static str {
    const ICONS: [&str; 25] = [
        "symbol-text", "symbol-method", "symbol-function", "symbol-constructor", "symbol-field", "symbol-variable", "symbol-class",
        "symbol-interface", "symbol-module", "symbol-property", "symbol-unit", "symbol-value", "symbol-enum", "symbol-keyword",
        "symbol-snippet", "symbol-color", "symbol-file", "symbol-reference", "symbol-folder", "symbol-enum-member",
        "symbol-constant", "symbol-structure", "symbol-event", "symbol-operator", "symbol-type-parameter",
    ];
    ICONS[usize::from(kind).clamp(1, ICONS.len()) - 1]
}

impl Suggestion {
    fn word(word: String, start: usize) -> Self {
        Self::plain(Source::Word, "symbol-text", word, start)
    }

    fn plain(source: Source, icon: &'static str, text: String, start: usize) -> Self {
        Self {
            source,
            icon,
            signature: String::new(),
            note: String::new(),
            detail: String::new(),
            documentation: String::new(),
            filter: text.clone(),
            sort: text.to_lowercase(),
            insert: text.clone(),
            is_snippet: false,
            label: text,
            start,
            after: 0,
            is_preselected: false,
            is_deprecated: false,
            elsewhere: Vec::new(),
            unresolved: None,
            client: None,
            then: None,
        }
    }

    fn snippet(snippet: &CodeSnippet, line: &str, col: usize, order: &str) -> Self {
        // Como los de fábrica van primero, llevan delante una letra anterior.
        let group = if snippet.origin.is_empty() { 'a' } else { 'z' };
        let origin = if snippet.origin.is_empty() { String::new() } else { format!(" ({})", snippet.origin) };
        let about = if snippet.description.is_empty() { &snippet.name } else { &snippet.description };
        Self {
            note: snippet.name.clone(),
            detail: format!("{about}{origin}"),
            sort: format!("{order}{group}-{}", snippet.prefix.to_lowercase()),
            insert: snippet.body.clone(),
            is_snippet: true,
            ..Self::plain(Source::Snippet, "symbol-snippet", snippet.prefix.clone(), prefix_start(line, col, &snippet.prefix))
        }
    }

    fn server(item: LspCompletionItem, client: Option<Arc<LspClient>>, line: &str, col: usize, start: usize) -> Self {
        let byte = |utf16: u32| {
            let mut units = 0;
            let is_there = |(_, c): &(usize, char)| {
                let start = units;
                units += c.len_utf16() as u32;
                start >= utf16
            };
            line.char_indices().find(is_there).map_or(line.len(), |(at, _)| at)
        };
        let (start, end) = item.edit_cols_utf16.map_or((start, col), |(from, to)| (byte(from).min(col), byte(to).max(col)));
        let then = item.command.and_then(|command| {
            let arguments = command.get("arguments").map_or_else(|| "[]".to_owned(), Value::to_string);
            Some(ExtensionCallDto { command: command.get("command")?.as_str()?.to_owned(), arguments })
        });
        Self {
            client,
            then,
            signature: item.signature.unwrap_or_default(),
            note: item.origin.unwrap_or_default(),
            detail: item.detail.unwrap_or_default(),
            documentation: item.documentation.unwrap_or_default(),
            filter: item.filter_text.unwrap_or_else(|| item.label.clone()),
            sort: item.sort_text.unwrap_or_else(|| item.label.clone()).to_lowercase(),
            insert: item.insert_text,
            is_snippet: item.is_snippet,
            after: end - col,
            is_preselected: item.is_preselected,
            is_deprecated: item.is_deprecated,
            unresolved: item.unresolved.filter(|_| item.additional_edits.is_empty()).map(Arc::new),
            elsewhere: item.additional_edits,
            ..Self::plain(Source::Server, icon_of_kind(item.kind), item.label, start)
        }
    }
}

/// Desde dónde reemplaza un snippet: lo que haya escrito de su nombre, aunque no sean letras (`#reg`).
fn prefix_start(line: &str, col: usize, prefix: &str) -> usize {
    let word = word_start(line, col);
    let is_start = |at: &usize| {
        let typed = &line[*at..col];
        prefix.get(..typed.len()).is_some_and(|start| start.eq_ignore_ascii_case(typed))
    };
    line[..word].char_indices().map(|(at, _)| at).find(is_start).unwrap_or(word)
}

/// Cuánto se parece `label` a lo escrito, y en qué letras. Nada si no están todas en orden, o si la
/// primera cae en mitad de una palabra.
fn score(matcher: &mut Matcher, typed: &Atom, label: &str) -> Option<(u32, Vec<u32>)> {
    let mut buffer = Vec::new();
    let mut found = Vec::new();
    let score = typed.indices(Utf32Str::new(label, &mut buffer), matcher, &mut found)?;
    found.sort_unstable();
    let first = *found.first()? as usize;
    let before = first.checked_sub(1).and_then(|at| label.chars().nth(at));
    let own = label.chars().nth(first)?;
    let is_boundary = before.is_none_or(|before| !before.is_alphanumeric() || (own.is_uppercase() && !before.is_uppercase()));
    is_boundary.then_some((u32::from(score), found))
}

impl Suggestions {
    /// Las que quedan con lo que hay escrito ahora, o nada si el cursor se fue de la palabra.
    fn refresh(&mut self, doc: &Document) -> Option<SuggestionsDto> {
        let (line, col, text) = caret(doc);
        let is_choice = self.items.first().is_some_and(|item| item.source == Source::Choice);
        let word = text.get(self.start..col).filter(|_| line == self.line)?;
        if !is_choice && (!word.chars().all(is_word_char) || (word.is_empty() && !self.allows_empty)) {
            return None;
        }
        if let (Server::Answered { is_partial: true }, false) = (&self.server, word.is_empty()) {
            self.server = Server::Needed { trigger: None };
        }

        let mut config = Config::DEFAULT;
        config.prefer_prefix = true;
        let mut matcher = Matcher::new(config);
        let atom_of = |typed: &str| Atom::new(typed, CaseMatching::Ignore, Normalization::Smart, AtomKind::Fuzzy, false);
        let word_atom = (!word.is_empty()).then(|| atom_of(word));
        let mut ranked: Vec<(u32, usize, Vec<u32>)> = Vec::new();
        for (i, item) in self.items.iter().enumerate() {
            let typed = if is_choice { "" } else { text.get(item.start..col).unwrap_or_default() };
            // Una palabra que ya está entera no completa nada.
            if item.source == Source::Word && item.insert == typed {
                continue;
            }
            if typed.is_empty() {
                ranked.push((0, i, Vec::new()));
                continue;
            }
            let atom = atom_of(typed);
            let Some((points, found)) = score(&mut matcher, &atom, &item.filter) else { continue };
            // Con las mismas letras gana la que las tiene igual de mayúsculas.
            let points = points * 2 + u32::from(item.filter.starts_with(typed));
            // El servidor puede comparar con algo que no se ve, como `.fill`: en el nombre se marca solo la palabra.
            let found = if item.filter == item.label {
                found
            } else {
                word_atom.as_ref().and_then(|word| score(&mut matcher, word, &item.label)).map_or(Vec::new(), |(_, found)| found)
            };
            ranked.push((points, i, found));
        }
        let key = |i: usize| (&self.items[i].sort, &self.items[i].label);
        ranked.sort_by(|(a, i, _), (b, j, _)| b.cmp(a).then_with(|| key(*i).cmp(&key(*j))));
        ranked.truncate(MAX_SHOWN);

        self.shown = ranked.iter().map(|(_, i, _)| *i).collect();
        let needs_server = matches!(self.server, Server::Needed { .. });
        if ranked.is_empty() && !needs_server && !matches!(self.server, Server::Asked { .. }) {
            return None;
        }
        let best = ranked.first().map(|(points, _, _)| *points);
        let selected = ranked.iter().position(|(points, i, _)| Some(*points) == best && self.items[*i].is_preselected);
        let items = ranked.into_iter().map(|(_, i, found)| {
            let item = &self.items[i];
            SuggestionDto {
                label: item.label.clone(),
                icon: item.icon.to_owned(),
                signature: item.signature.clone(),
                note: item.note.clone(),
                detail: if item.source == Source::Server { item.detail.lines().next().unwrap_or_default().to_owned() } else { String::new() },
                matches_utf16: utf16_columns(&item.label, &found),
                is_deprecated: item.is_deprecated,
                has_details: !item.detail.is_empty() || !item.documentation.is_empty() || item.unresolved.is_some(),
                needs_server: item.unresolved.is_some(),
            }
        });
        Some(SuggestionsDto {
            items: items.collect(),
            selected: selected.unwrap_or(0) as u32,
            word_cells: word.chars().count() as u32,
            needs_server,
        })
    }
}

/// De posiciones de letra a columnas UTF-16.
fn utf16_columns(text: &str, chars: &[u32]) -> Vec<u32> {
    let mut column = 0;
    let mut wanted = chars.iter().copied().peekable();
    let mut found = Vec::with_capacity(chars.len());
    for (at, c) in (0..).zip(text.chars()) {
        if wanted.next_if_eq(&at).is_some() {
            found.push(column);
        }
        column += c.len_utf16() as u32;
    }
    found
}

pub(crate) fn edits_of(edits: &[LspTextEdit]) -> Vec<(u32, u32, u32, u32, String)> {
    let edits = edits.iter().map(|edit| (edit.start_line, edit.start_col_utf16, edit.end_line, edit.end_col_utf16, edit.new_text.clone()));
    edits.collect()
}

/// Escribe lo que faltaba de una sugerencia si todo cae delante de la palabra, que estaba en `word`, y
/// ahí nadie ha tocado nada desde entonces.
fn write_late_edits(entry: &mut OpenDocumentEntry, before: &Rope, word: (u32, u32), edits: &[LspTextEdit]) -> bool {
    let rope = entry.doc.rope();
    let length = before.len_chars();
    let is_same = rope.len_chars() >= length && rope.slice(..length) == before.slice(..);
    if edits.is_empty() || !is_same || edits.iter().any(|edit| (edit.end_line, edit.end_col_utf16) > word) {
        return false;
    }
    entry.doc.apply_edits_elsewhere(&edits_of(edits), crate::now_unix_ms());
    true
}

impl EngineState {
    /// Si lo que se acaba de teclear abre la lista sola, y con qué se pregunta al servidor.
    fn opens_alone(&mut self, doc_id: u64, typed: &str) -> Option<Option<String>> {
        let of_extensions = self.triggers_of_extensions(doc_id);
        let Self { docs, settings, tm_engine, .. } = self;
        let entry = docs.get(&doc_id)?;
        let settings = settings.of(&entry.language_id);
        let (line, col, text) = caret(&entry.doc);
        let last = typed.chars().next_back()?;
        if !is_word_char(last) {
            let trigger = entry.lsp_triggers.iter().chain(&of_extensions).find(|trigger| text[..col].ends_with(trigger.as_str()) && trigger.ends_with(last));
            return trigger.filter(|_| settings.suggest_on_trigger_characters).map(|trigger| Some(trigger.clone()));
        }
        let word = &text[word_start(&text, col)..col];
        let is_inside_word = text[col..].starts_with(is_word_char) && word.chars().count() > 1;
        let is_number = word.starts_with(|c: char| c.is_ascii_digit());
        let is_held_back = settings.snippets_prevent_suggestions && entry.doc.is_in_snippet();
        if !settings.quick_suggestions || is_held_back || is_inside_word || is_number {
            return None;
        }
        let start = entry.doc.rope().line_to_byte(line) + col;
        (token_kind_at(tm_engine, entry, start) == TokenKind::Code).then_some(None)
    }

    fn triggers_of_extensions(&self, doc_id: u64) -> Vec<String> {
        let path = self.docs.get(&doc_id).and_then(|entry| entry.doc.file_path());
        self.live_host().zip(path).map(|(host, path)| host.completion_triggers(path)).unwrap_or_default()
    }

    fn open_suggestions(&mut self, doc_id: u64, trigger: Option<String>, is_invoked: bool) -> Option<SuggestionsDto> {
        let is_connected = self.agent.as_ref().is_some_and(|agent| agent.is_connected());
        let entry = self.docs.get(&doc_id)?;
        let (line, col, text) = caret(&entry.doc);
        let start = word_start(&text, col);
        let language = entry.language_id.clone();
        let has_server = entry.lsp_opened
            || self.extensions_offer(entry, "completion")
            || (is_invoked && entry.doc.file_path().is_some() && self.languages.by_id(&language).is_some_and(|language| language.lsp.is_some()));
        let server = if has_server && is_connected { Server::Needed { trigger: trigger.clone() } } else { Server::Unneeded };

        let mut items = Vec::new();
        // Tras un punto solo valen las del servidor.
        if trigger.is_none() {
            items.extend(self.snippet_suggestions(&language, &text, col));
            if server == Server::Unneeded {
                items.extend(self.word_suggestions(doc_id, start));
            }
        }
        let allows_empty = is_invoked || trigger.is_some();
        let mut suggestions = Suggestions { line, start, items, shown: Vec::new(), server, allows_empty };
        let entry = self.docs.get_mut(&doc_id)?;
        let shown = suggestions.refresh(&entry.doc);
        entry.suggestions = shown.is_some().then_some(suggestions);
        shown
    }

    fn snippet_suggestions(&mut self, language: &str, line: &str, col: usize) -> Vec<Suggestion> {
        let order = match self.settings.of(language).snippet_suggestions.as_str() {
            "none" => return Vec::new(),
            "top" => "\0",
            "bottom" => "\u{10ffff}",
            _ => "",
        };
        let snippets = self.snippets.for_language(language, canonical_id);
        snippets.iter().map(|snippet| Suggestion::snippet(snippet, line, col, order)).collect()
    }

    fn word_suggestions(&mut self, doc_id: u64, start: usize) -> Vec<Suggestion> {
        let Some(entry) = self.docs.get(&doc_id) else { return Vec::new() };
        let mut words: BTreeSet<String> = entry.doc.words_around_cursor(WORDS_BYTES).into_iter().collect();
        let language = entry.language_id.clone();
        let wanted = self.settings.of(&language).word_based_suggestions.as_str();
        let is_wanted = |other: &OpenDocumentEntry| match wanted {
            "allDocuments" => true,
            "matchingDocuments" => other.language_id == language,
            _ => false,
        };
        if wanted == "off" {
            return Vec::new();
        }
        let compared: Vec<u64> = self.comparisons.values().flat_map(|comparison| comparison.docs).collect();
        let is_other = |id: &u64| *id != doc_id && !compared.contains(id);
        for (_, other) in self.docs.iter_mut().filter(|(id, other)| is_other(id) && is_wanted(other)) {
            let revision = other.doc.text_revision();
            if other.words.0 != revision {
                other.words = (revision, other.doc.words_around_cursor(WORDS_BYTES).into_iter().collect());
            }
            words.extend(other.words.1.iter().cloned());
        }
        words.into_iter().map(|word| Suggestion::word(word, start)).collect()
    }

    /// Lo que se puede poner en el lugar de una variable de un snippet.
    fn snippet_variables(&self, entry: &OpenDocumentEntry) -> SnippetVariables {
        let language = self.languages.configuration(&entry.language_id);
        SnippetVariables::new(entry.doc.file_path(), &entry.title, self.workspace_root.as_deref(), language)
    }

    pub(crate) fn insert_snippet(&mut self, doc_id: u64, body: &str, before: usize, after: usize, now_ms: u64) {
        let Some(variables) = self.docs.get(&doc_id).map(|entry| self.snippet_variables(entry)) else { return };
        let Some(entry) = self.docs.get_mut(&doc_id) else { return };
        let place = SnippetPlace {
            overwrite_before: before,
            overwrite_after: after,
            tab_size: entry.indentation.tab_size,
            insert_spaces: entry.indentation.insert_spaces,
            variable: &|name| variables.value(name),
        };
        entry.doc.insert_snippet(&Snippet::parse(body), &place, now_ms);
    }

    /// `Tab` justo detrás del nombre de un snippet, si `editor.tabCompletion` lo pide.
    pub(crate) fn expand_snippet_at_cursor(&mut self, doc_id: u64, now_ms: u64) -> bool {
        let Some(entry) = self.docs.get(&doc_id).filter(|entry| self.settings.of(&entry.language_id).tab_completion != "off") else { return false };
        let (_, col, text) = caret(&entry.doc);
        let language = entry.language_id.clone();
        if !entry.doc.selections().ranges.iter().all(|sel| sel.is_empty()) {
            return false;
        }
        let snippets = self.snippets.for_language(&language, canonical_id);
        let is_whole = |snippet: &&CodeSnippet| {
            text[..col].strip_suffix(snippet.prefix.as_str()).is_some_and(|rest| !(rest.ends_with(is_word_char) && snippet.prefix.starts_with(is_word_char)))
        };
        let Some(snippet) = snippets.iter().filter(is_whole).max_by_key(|snippet| snippet.prefix.len()) else { return false };
        self.insert_snippet(doc_id, &snippet.body, snippet.prefix.len(), 0, now_ms);
        true
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// La lista tras un cambio, o nada si no hay que enseñarla.
    pub fn suggest(&self, doc_id: u64, trigger: SuggestTrigger) -> Option<SuggestionsDto> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let state = &mut *guard;
        let entry = state.docs.get_mut(&doc_id)?;
        let mut open = entry.suggestions.take();
        match trigger {
            SuggestTrigger::Invoked => state.open_suggestions(doc_id, None, true),
            SuggestTrigger::SnippetStop => {
                let (line, col, _) = caret(&entry.doc);
                let selected = entry.doc.selections().primary();
                let start = col.saturating_sub(selected.end() - selected.start());
                let choices = entry.doc.snippet_choices().iter().enumerate();
                let items: Vec<Suggestion> = choices
                    .map(|(i, choice)| Suggestion { sort: format!("{i:04}"), ..Suggestion::plain(Source::Choice, "symbol-value", choice.clone(), start) })
                    .collect();
                if items.is_empty() {
                    return None;
                }
                let mut suggestions = Suggestions { line, start, items, shown: Vec::new(), server: Server::Unneeded, allows_empty: true };
                let shown = suggestions.refresh(&entry.doc);
                entry.suggestions = Some(suggestions);
                shown
            }
            SuggestTrigger::Moved | SuggestTrigger::Typed { .. } => {
                let is_choice = open.as_ref().and_then(|open| open.items.first()).is_some_and(|item| item.source == Source::Choice);
                if let Some(shown) = open.as_mut().filter(|_| !is_choice).and_then(|open| open.refresh(&entry.doc)) {
                    entry.suggestions = open;
                    return Some(shown);
                }
                let SuggestTrigger::Typed { text } = trigger else { return None };
                let server_trigger = state.opens_alone(doc_id, &text)?;
                state.open_suggestions(doc_id, server_trigger, false)
            }
        }
    }

    /// Pregunta al servidor de lenguaje y devuelve la lista con lo que diga, quizá vacía. Espera a que
    /// conteste. Nada si para entonces la lista ya es otra.
    pub fn suggest_from_server(&self, doc_id: u64) -> Option<SuggestionsDto> {
        let (line, start, col, text, trigger) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get_mut(&doc_id)?;
            let (line, col, text) = caret(&entry.doc);
            let open = entry.suggestions.as_mut().filter(|open| open.line == line)?;
            let Server::Needed { trigger } = open.server.clone() else { return None };
            open.server = Server::Asked { trigger: trigger.clone() };
            (line, open.start, col, text, trigger)
        };
        let col_utf16 = text[..col].encode_utf16().count() as u32;
        let helpers = self.helpers(doc_id, "completion").unwrap_or_default();
        let of_extensions = self.state.lock().unwrap_or_else(|p| p.into_inner()).triggers_of_extensions(doc_id);
        let answers = ask_all(&helpers, |client, path| {
            let is_extensions = helpers.iter().any(|helper| helper.is_extensions && Arc::ptr_eq(&helper.client, &client));
            let triggers = if is_extensions { of_extensions.clone() } else { client.completion_triggers() };
            // Lo que abre la lista para uno no le dice nada al otro.
            let is_mine = trigger.as_ref().is_none_or(|trigger| triggers.contains(trigger));
            let trigger = trigger.clone();
            async move {
                let answer = if is_mine { client.completion(&path, line as u32, col_utf16, trigger.as_deref()).await? } else { Default::default() };
                Ok((client, answer))
            }
        });

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let state = &mut *guard;
        let entry = state.docs.get_mut(&doc_id)?;
        // Mientras contestaba se pudo cerrar la lista, o abrir otra.
        let is_same = |open: &Suggestions| open.line == line && open.start == start && matches!(open.server, Server::Asked { .. });
        let mut open = entry.suggestions.take_if(|open| is_same(open))?;
        let answers = answers.unwrap_or_default();
        open.server = Server::Answered { is_partial: answers.iter().any(|(_, answer)| answer.is_incomplete) };
        open.items.retain(|item| item.source == Source::Snippet);
        let has_none = answers.iter().all(|(_, answer)| answer.items.is_empty());
        for (client, answer) in answers {
            open.items.extend(answer.items.into_iter().map(|item| Suggestion::server(item, Some(Arc::clone(&client)), &text, col, start)));
        }
        if has_none && trigger.is_none() {
            open.server = Server::Unneeded;
            open.items.extend(state.word_suggestions(doc_id, start));
        }
        let entry = state.docs.get_mut(&doc_id)?;
        let shown = open.refresh(&entry.doc);
        entry.suggestions = shown.is_some().then_some(open);
        shown.or_else(|| Some(SuggestionsDto { items: Vec::new(), selected: 0, word_cells: 0, needs_server: false }))
    }

    /// Escribe la que está en ese puesto de la lista y la cierra.
    pub fn accept_suggestion(&self, doc_id: u64, index: u32, by_enter: bool, timestamp_ms: u64) -> SuggestionOutcome {
        use SuggestionOutcome::{NeedsServer, Rejected, Written};
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let state = &mut *guard;
        let Some(entry) = state.docs.get_mut(&doc_id) else { return Rejected };
        let Some(open) = entry.suggestions.take() else { return Rejected };
        let Some(item) = open.shown.get(index as usize).and_then(|i| open.items.get(*i)) else { return Rejected };
        entry.doc.finish_composing_text();
        let (line, col, text) = caret(&entry.doc);
        let before = col.saturating_sub(item.start);
        let changes_nothing = !item.is_snippet && text[..col].ends_with(item.insert.as_str());
        match state.settings.of(&entry.language_id).accept_suggestion_on_enter.as_str() {
            "off" if by_enter => return Rejected,
            "smart" if by_enter && changes_nothing => return Rejected,
            _ => {}
        }
        entry.after_accept = item.then.clone();
        entry.accepted = item.unresolved.clone().zip(item.client.clone()).map(|(unresolved, client)| {
            let rope = entry.doc.rope();
            let word = rope.byte_to_char(rope.line_to_byte(line) + item.start.min(col));
            AcceptedSuggestion {
                item: unresolved,
                client,
                before: rope.slice(..word).into(),
                line: line as u32,
                col_utf16: text[..item.start.min(col)].encode_utf16().count() as u32,
                revision: 0,
            }
        });
        let outcome = if entry.accepted.is_some() { NeedsServer } else { Written };
        entry.doc.apply_edits_elsewhere(&edits_of(&item.elsewhere), timestamp_ms);
        if item.source == Source::Choice {
            entry.doc.insert_text(&item.insert, timestamp_ms);
        } else if item.is_snippet || item.insert.contains('\n') {
            let body = if item.is_snippet { item.insert.clone() } else { item.insert.replace('\\', "\\\\").replace('$', "\\$") };
            state.insert_snippet(doc_id, &body, before, item.after, timestamp_ms);
        } else {
            entry.doc.complete_word(before, item.after, &item.insert, timestamp_ms);
        }
        let EngineState { ts_registry, docs, .. } = state;
        if let Some(entry) = docs.get_mut(&doc_id) {
            if !item.elsewhere.is_empty() {
                entry.doc.join_last_edit();
            }
            entry.doc.update_snippets();
            sync_syntax_incremental(ts_registry, entry);
            if let Some(accepted) = &mut entry.accepted {
                accepted.revision = entry.doc.text_revision();
            }
        }
        outcome
    }

    /// Pregunta al servidor qué más cambia la que se acaba de aceptar, como un `import`, y lo pone.
    /// Devuelve si cambió algo.
    pub fn finish_suggestion(&self, doc_id: u64) -> bool {
        let (accepted, runtime) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let accepted = guard.docs.get_mut(&doc_id).and_then(|entry| entry.accepted.take());
            let Some(accepted) = accepted else { return false };
            (accepted, Arc::clone(&guard.runtime))
        };
        let answer = runtime.block_on(accepted.client.resolve_completion(accepted.item.as_ref().clone()));
        let edits = answer.map(|item| item.additional_edits).unwrap_or_default();
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let EngineState { ts_registry, docs, .. } = &mut *guard;
        let Some(entry) = docs.get_mut(&doc_id) else { return false };
        let has_typed = entry.doc.text_revision() != accepted.revision;
        let is_done = write_late_edits(entry, &accepted.before, (accepted.line, accepted.col_utf16), &edits);
        if is_done {
            // Si ya se escribió algo más, se deshace aparte.
            if !has_typed {
                entry.doc.join_last_edit();
            }
            sync_syntax_incremental(ts_registry, entry);
        }
        is_done
    }

    /// Lo que quiere que se haga la última aceptada, una sola vez. Se hace con
    /// [`ValCodeEngine::extension_run`], cuando ya está escrita del todo.
    pub fn take_suggestion_call(&self, doc_id: u64) -> Option<ExtensionCallDto> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.docs.get_mut(&doc_id)?.after_accept.take()
    }

    /// Los detalles de la que está en ese puesto, preguntando al servidor lo que no contó.
    pub fn resolve_suggestion(&self, doc_id: u64, index: u32) -> Option<SuggestionDetailsDto> {
        let (item, client, runtime) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let open = guard.docs.get(&doc_id)?.suggestions.as_ref()?;
            let item = open.items.get(*open.shown.get(index as usize)?)?;
            (item.unresolved.clone()?, item.client.clone()?, Arc::clone(&guard.runtime))
        };
        let answer = runtime.block_on(client.resolve_completion(item.as_ref().clone())).ok()?;
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let open = guard.docs.get_mut(&doc_id)?.suggestions.as_mut()?;
            // Mientras contestaba pudo cambiar el orden, o la lista entera.
            let known = open.items.iter_mut().find(|known| known.unresolved.as_ref().is_some_and(|other| Arc::ptr_eq(other, &item)))?;
            known.detail = answer.detail.unwrap_or_else(|| std::mem::take(&mut known.detail));
            known.documentation = answer.documentation.unwrap_or_else(|| std::mem::take(&mut known.documentation));
            known.elsewhere = answer.additional_edits;
            known.unresolved = None;
        }
        self.suggestion_details(doc_id, index)
    }

    pub fn close_suggestions(&self, doc_id: u64) {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(entry) = guard.docs.get_mut(&doc_id) {
            entry.suggestions = None;
        }
    }

    /// Lo que se cuenta de la que está en ese puesto.
    pub fn suggestion_details(&self, doc_id: u64, index: u32) -> Option<SuggestionDetailsDto> {
        let (detail, documentation) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id)?;
            let open = entry.suggestions.as_ref()?;
            let item = open.items.get(*open.shown.get(index as usize)?)?;
            let documentation = if item.source == Source::Snippet {
                // Un snippet de Markdown puede traer su propio bloque de código.
                format!("``````{}\n{}\n``````", entry.language_id, Snippet::parse(&item.insert).preview())
            } else {
                item.documentation.clone()
            };
            (item.detail.clone(), documentation)
        };
        if detail.is_empty() && documentation.is_empty() {
            return None;
        }
        let documentation = self.colored(core_markdown::parse(&documentation), Links::Web);
        Some(SuggestionDetailsDto { detail, documentation })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{DocumentMeta, EditorAction};

    struct Play {
        engine: std::sync::Arc<ValCodeEngine>,
        doc: u64,
    }

    impl Play {
        fn open(name: &str, text: &str) -> Self {
            let engine = ValCodeEngine::new().unwrap();
            let DocumentMeta { doc_id: doc, .. } = engine.open_scratch(name.to_owned(), text.to_owned(), None).unwrap();
            engine.apply_action(doc, EditorAction::MoveCursor { dir: crate::MoveDir::DocEnd, extend: false, by_word: false, page_lines: 0, wrap_cols: 0 }).unwrap();
            Self { engine, doc }
        }

        /// Teclea y devuelve lo que se sugiere al acabar.
        fn types(&self, keys: &str) -> Vec<String> {
            let mut shown = None;
            for key in keys.chars() {
                self.engine.apply_action(self.doc, EditorAction::TypeText { text: key.to_string(), timestamp_ms: 1 }).unwrap();
                crate::tests::frame_with_wrap(&self.engine, self.doc, 0, 0);
                shown = self.engine.suggest(self.doc, SuggestTrigger::Typed { text: key.to_string() });
            }
            labels(shown)
        }

        fn asks(&self, trigger: SuggestTrigger) -> Vec<String> {
            labels(self.engine.suggest(self.doc, trigger))
        }

        fn does(&self, action: EditorAction) {
            self.engine.apply_action(self.doc, action).unwrap();
        }

        fn accepts(&self, index: u32) -> bool {
            self.engine.accept_suggestion(self.doc, index, false, 1) != SuggestionOutcome::Rejected
        }

        fn text(&self) -> String {
            self.engine.state.lock().unwrap().docs[&self.doc].doc.full_text()
        }

        fn server_says(&self, items: Vec<LspCompletionItem>) -> Vec<String> {
            let mut guard = self.engine.state.lock().unwrap();
            let entry = guard.docs.get_mut(&self.doc).unwrap();
            let (line, col, text) = caret(&entry.doc);
            let start = word_start(&text, col);
            let items = items.into_iter().map(|item| Suggestion::server(item, None, &text, col, start)).collect();
            let server = Server::Answered { is_partial: false };
            let mut open = Suggestions { line, start, items, shown: Vec::new(), server, allows_empty: true };
            let shown = open.refresh(&entry.doc);
            entry.suggestions = Some(open);
            labels(shown)
        }
    }

    fn labels(shown: Option<SuggestionsDto>) -> Vec<String> {
        shown.into_iter().flat_map(|shown| shown.items).map(|item| item.label).collect()
    }

    #[test]
    fn words_and_snippets_show_up_while_typing() {
        let play = Play::open("a.lua", "local contador = 1\nlocal conteo = 2\n-- control\n");
        assert_eq!(play.types("cont"), ["contador", "conteo", "control"]);
        assert_eq!(play.types("e"), ["conteo"]);
        assert!(play.types("o").is_empty());
        play.does(EditorAction::Backspace { timestamp_ms: 1 });
        assert_eq!(play.asks(SuggestTrigger::Invoked), ["conteo"]);
        assert!(play.accepts(0));
        assert!(play.text().ends_with("\nconteo"));
        // Ni dentro de un comentario, ni en mitad de un número, ni con lo que ya está completo.
        assert!(play.types("\n-- con").is_empty());
        assert!(play.types("\nx = 1").is_empty());
        assert_eq!(play.asks(SuggestTrigger::Moved), Vec::<String>::new());
        assert!(play.asks(SuggestTrigger::Invoked).is_empty());

        // Borrar deja la lista abierta mientras quede palabra.
        assert_eq!(play.types("\nconta"), ["contador"]);
        play.does(EditorAction::Backspace { timestamp_ms: 1 });
        assert_eq!(play.asks(SuggestTrigger::Moved).len(), 3);
        play.does(EditorAction::Cancel);
        play.engine.close_suggestions(play.doc);
        assert_eq!(play.engine.accept_suggestion(play.doc, 0, false, 1), SuggestionOutcome::Rejected);
    }

    #[test]
    fn a_snippet_is_filled_in_with_tab() {
        let play = Play::open("a.ts", "");
        let shown = play.types("fore");
        assert_eq!(shown[0], "foreach =>");
        let details = play.engine.suggestion_details(play.doc, 0).unwrap();
        assert!(details.detail.contains("=>") && !details.documentation.is_empty());
        assert!(play.accepts(0));
        assert_eq!(play.text(), "array.forEach(element => {\n    \n});");
        play.types("lista");
        play.does(EditorAction::Indent { timestamp_ms: 1 });
        play.types("e");
        play.does(EditorAction::Indent { timestamp_ms: 1 });
        play.types("x");
        assert_eq!(play.text(), "lista.forEach(e => {\n    x\n});");
        // Lo que no son letras también cuenta como principio del nombre.
        play.types("\n#reg");
        assert!(play.accepts(0));
        assert!(play.text().contains("x\n    //#region "), "{}", play.text());
    }

    #[test]
    fn the_language_server_decides_what_it_replaces() {
        let play = Play::open("a.rs", "fn main() {}\n");
        play.types("x.pri");
        let edit = |text: &str| LspTextEdit { start_line: 0, start_col_utf16: 0, end_line: 0, end_col_utf16: 0, new_text: text.to_owned() };
        let item = |label: &str, insert: &str| LspCompletionItem { label: label.into(), insert_text: insert.into(), kind: 2, ..Default::default() };
        let shown = play.server_says(vec![
            LspCompletionItem { is_snippet: true, additional_edits: vec![edit("use p;\n")], ..item("print(…)", "print(${1:a})$0") },
            LspCompletionItem { sort_text: Some("0".into()), is_preselected: true, ..item("private", "private") },
            LspCompletionItem { edit_cols_utf16: Some((0, 5)), filter_text: Some("x.principal".into()), ..item("principal", "y::principal") },
            item("sprint", "sprint"),
        ]);
        assert_eq!(shown, ["principal", "private", "print(…)"]);
        assert!(play.accepts(2));
        assert_eq!(play.text(), "use p;\nfn main() {}\nx.print(a)");
        play.types("b");
        play.does(EditorAction::Indent { timestamp_ms: 1 });
        play.types(";\nx.pri");
        play.server_says(vec![LspCompletionItem { edit_cols_utf16: Some((0, 5)), filter_text: Some("x.principal".into()), ..item("principal", "y::principal") }]);
        assert!(play.accepts(0));
        assert_eq!(play.text(), "use p;\nfn main() {}\nx.print(b);\ny::principal");
    }

    #[test]
    fn letters_typed_are_marked_even_if_the_server_compares_with_something_else() {
        let play = Play::open("a.ts", "lista.fi");
        play.server_says(vec![LspCompletionItem { label: "fill".into(), insert_text: ".fill".into(), edit_cols_utf16: Some((5, 8)), filter_text: Some(".fill".into()), ..Default::default() }]);
        let mut guard = play.engine.state.lock().unwrap();
        let entry = guard.docs.get_mut(&play.doc).unwrap();
        let shown = entry.suggestions.as_mut().unwrap().refresh(&entry.doc).unwrap();
        assert_eq!(shown.items[0].matches_utf16, [0, 1]);
    }

    #[test]
    fn an_import_that_comes_late_is_put_in_its_place() {
        let play = Play::open("a.ts", "// 🦀\nlet a = Fo");
        let late = |edit: (u32, u32), before: &Rope| {
            let edit = LspTextEdit { start_line: edit.0, start_col_utf16: edit.1, end_line: edit.0, end_col_utf16: edit.1, new_text: "import Foo;\n".into() };
            let mut guard = play.engine.state.lock().unwrap();
            write_late_edits(guard.docs.get_mut(&play.doc).unwrap(), before, (1, 8), &[edit])
        };
        let before = Rope::from_str("// 🦀\nlet a = ");
        play.server_says(vec![LspCompletionItem { label: "Foo".into(), insert_text: "Foo".into(), ..Default::default() }]);
        assert!(play.accepts(0));
        play.types(";");
        // Detrás de la palabra ya no se sabe dónde cae.
        assert!(!late((1, 9), &before));
        assert!(late((0, 0), &before));
        play.types("\n");
        assert_eq!(play.text(), "import Foo;\n// 🦀\nlet a = Foo;\n");
        // Lo de delante ya no es lo que el servidor conocía.
        assert!(!late((0, 0), &before));
    }

    #[test]
    fn a_suggestion_and_its_import_are_undone_together() {
        let play = Play::open("a.ts", "let a = Fo");
        let edit = LspTextEdit { start_line: 0, start_col_utf16: 0, end_line: 0, end_col_utf16: 0, new_text: "import Foo;\n".into() };
        play.server_says(vec![LspCompletionItem { label: "Foo".into(), insert_text: "Foo".into(), additional_edits: vec![edit], ..Default::default() }]);
        assert!(play.accepts(0));
        assert_eq!(play.text(), "import Foo;\nlet a = Foo");
        play.does(EditorAction::Undo);
        assert_eq!(play.text(), "let a = Fo");
        play.does(EditorAction::Redo);
        assert_eq!(play.text(), "import Foo;\nlet a = Foo");
    }

    #[test]
    fn a_snippet_uses_the_indentation_of_its_file() {
        let play = Play::open("a.ts", "if (a) {\n  b();\n}\n");
        play.types("foreach");
        assert!(play.accepts(0));
        assert!(play.text().ends_with("array.forEach(element => {\n  \n});"), "{}", play.text());
        let size = |play: &Play| play.engine.get_document_meta(play.doc).map(|meta| (meta.tab_size, meta.insert_spaces)).unwrap();
        assert_eq!(size(&play), (2, true));
        play.does(EditorAction::ConvertIndentation { insert_spaces: false, timestamp_ms: 2 });
        assert!(play.text().starts_with("if (a) {\n\tb();"));
        assert_eq!(size(&play), (2, false));
        play.does(EditorAction::SetIndentation { tab_size: 8, insert_spaces: true });
        assert_eq!(size(&play), (8, true));
    }

    #[test]
    fn settings_decide_when_indentation_is_not_detected() {
        let dir = tempfile::tempdir().unwrap();
        let play = Play::open("a.ts", "if (a) {\n  b();\n}\n");
        play.engine.load_settings(Some(dir.path().join("settings.json").to_string_lossy().into_owned()), None, false);
        let detect = |on| play.engine.change_setting("editor.detectIndentation".to_owned(), Some(crate::settings_page::SettingValueDto::Toggle { on }), false).unwrap();
        let size = || play.engine.get_document_meta(play.doc).unwrap().tab_size;
        detect(false);
        assert_eq!(size(), 4);
        detect(true);
        assert_eq!(size(), 2);
        // Lo que se eligió para el archivo manda sobre los ajustes.
        play.does(EditorAction::SetIndentation { tab_size: 3, insert_spaces: true });
        detect(false);
        assert_eq!(size(), 3);
    }

    #[test]
    fn variables_know_the_file_and_the_date() {
        let language = core_languages::configuration::LanguageConfiguration::basic();
        let variables = SnippetVariables::new(Some("/p/web/src/mi.vista.ts"), "", Some("/p/web"), language);
        let value = |name: &str| variables.value(name).unwrap();
        assert_eq!([value("TM_FILENAME_BASE"), value("RELATIVE_FILEPATH"), value("WORKSPACE_NAME")], ["mi.vista", "src/mi.vista.ts", "web"]);
        assert!(value("CURRENT_YEAR").parse::<u32>().unwrap() >= 2024 && value("CURRENT_MONTH").len() == 2);
        assert_eq!((value("UUID").len(), value("RANDOM").len()), (36, 6));
        assert_eq!(variables.value("NO_EXISTE"), None);
    }
}
