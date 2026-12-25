//! Los colores que da quien entiende el código: el servidor de lenguaje o una extensión.
//!
//! Van por encima de los de la gramática y solo cambian lo que dicen. Se piden cuando el texto descansa; mientras
//! se escribe, los que hay siguen a su palabra.

use std::collections::{HashMap, VecDeque};
use std::ops::Range;

use core_buffer::encoding::{line_content_char_len, utf16_to_line_byte, Utf16Col};
use core_buffer::selection::is_word_char;
use core_buffer::BufferEdit;
use core_lsp::LspSemanticTokens;
use core_syntax::semantic::{SemanticKinds, SemanticStyle};
use core_syntax::{ByteStyleSpan, WorkbenchThemeColors};
use ropey::Rope;

use crate::{ask_all, EngineState, OpenDocumentEntry, ValCodeEngine};

/// Con más cambios de una vez, como al reemplazar en todo el archivo, sale a cuenta volver a preguntar.
const MAX_FOLLOWED: usize = 100;

/// Por qué texto, en qué ronda y a quién se preguntó.
#[derive(Clone, Copy, PartialEq, Eq)]
struct Asked {
    revision: u64,
    round: u64,
    has_server: bool,
    have_extensions: bool,
}

/// En bytes del documento, y cuál de los [`Kind`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Token {
    start: u32,
    end: u32,
    kind: u16,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Kind {
    name: String,
    modifiers: Vec<String>,
}

/// En orden, y sin pisarse.
#[derive(Debug, Default, PartialEq, Eq)]
struct Tokens {
    list: Vec<Token>,
    kinds: Vec<Kind>,
}

#[derive(Default)]
pub(crate) struct SemanticTokens {
    asked: Option<Asked>,
    /// La revisión del texto en el que valen.
    arrived: Option<(u64, Tokens)>,
    shown: Tokens,
    /// Cómo se pinta cada clase, y con qué tema.
    styles: Vec<SemanticStyle>,
    theme_stamp: Option<u64>,
    /// Cambia con lo que se enseña.
    pub(crate) stamp: u64,
}

impl Tokens {
    fn new(found: &LspSemanticTokens, rope: &Rope) -> Self {
        let mut tokens = Self::default();
        let mut known: HashMap<(u32, u32), u16> = HashMap::new();
        for in_line in found.tokens.chunk_by(|a, b| a.line == b.line) {
            let Some(line) = rope.get_line(in_line[0].line as usize) else { break };
            let start = rope.line_to_byte(in_line[0].line as usize);
            let length = line.char_to_byte(line_content_char_len(line));
            let byte = |col: u32| utf16_to_line_byte(line, Utf16Col(col)).unwrap_or(length).min(length) + start;
            for token in in_line {
                let (from, to) = (byte(token.col_utf16) as u32, byte(token.col_utf16.saturating_add(token.length_utf16)) as u32);
                let is_after_last = tokens.list.last().is_none_or(|last| last.end <= from);
                let Some(name) = found.legend.kinds.get(token.kind as usize).filter(|_| from < to && is_after_last) else { continue };
                let kind = *known.entry((token.kind, token.modifiers)).or_insert_with(|| {
                    tokens.kinds.push(Kind { name: name.clone(), modifiers: found.legend.modifiers_of(token.modifiers) });
                    (tokens.kinds.len() - 1) as u16
                });
                tokens.list.push(Token { start: from, end: to, kind });
            }
        }
        tokens
    }

    /// Los que tocan `bytes`.
    fn within(&self, bytes: &Range<usize>) -> &[Token] {
        let from = self.list.partition_point(|token| token.end as usize <= bytes.start);
        let to = self.list.partition_point(|token| (token.start as usize) < bytes.end);
        &self.list[from..to.max(from)]
    }
}

impl SemanticTokens {
    pub(crate) fn ask_again(&mut self) {
        self.asked = None;
    }

    /// Escribir junto a una palabra la alarga, y un signo la corta. `rope` ya es el texto cambiado.
    pub(crate) fn follow(&mut self, edits: &[BufferEdit], rope: &Rope) {
        if edits.len() > MAX_FOLLOWED {
            self.shown = Tokens::default();
        }
        if self.shown.list.is_empty() {
            return;
        }
        // Todos los cursores escriben lo mismo, y de los cambios solo el último está ya en su sitio.
        let written = edits.last().and_then(|edit| rope.get_byte_slice(edit.start_byte..edit.new_end_byte));
        let is_word = written.is_some_and(|text| text.chars().all(is_word_char));
        edits.iter().for_each(|edit| self.follow_edit(edit, is_word));
    }

    fn follow_edit(&mut self, edit: &BufferEdit, is_word: bool) {
        let (start, old_end, new_end) = (edit.start_byte as u32, edit.old_end_byte as u32, edit.new_end_byte as u32);
        let list = &mut self.shown.list;
        let first = list.partition_point(|token| token.end < start);
        if first == list.len() {
            return;
        }
        let is_insertion = start == old_end;
        let mut grows_word = is_insertion && is_word;
        let moved = |byte: u32| byte - old_end + new_end;
        let mut at = 0;
        list.retain_mut(|token| {
            at += 1;
            if at <= first {
                return true;
            }
            let touches = token.start <= start && start <= token.end;
            if is_insertion && touches && grows_word {
                token.end = moved(token.end);
                // Entre dos pegados, solo crece el primero.
                grows_word = false;
            } else if token.start >= old_end {
                (token.start, token.end) = (moved(token.start), moved(token.end));
            } else if token.end > old_end && token.start < start && !is_insertion {
                token.end = moved(token.end);
            } else if token.end > old_end && !is_insertion {
                (token.start, token.end) = (new_end, moved(token.end));
            } else {
                token.end = token.end.min(start);
            }
            token.start < token.end
        });
    }

    /// `spans`, los colores de una línea que empieza en `line_start` y mide `length`, con lo que se sabe de
    /// cada nombre por encima.
    pub(crate) fn paint(&self, line_start: usize, spans: Vec<ByteStyleSpan>, text_color: u32, length: usize) -> Vec<ByteStyleSpan> {
        let tokens = self.shown.within(&(line_start..line_start + length)).iter();
        let tokens = tokens.filter_map(|token| {
            let style = self.styles.get(usize::from(token.kind)).filter(|style| !style.is_empty())?;
            Some(((token.start as usize).saturating_sub(line_start)..token.end as usize - line_start, style))
        });
        let mut tokens = tokens.peekable();
        if tokens.peek().is_none() {
            return spans;
        }
        let mut out = Vec::with_capacity(spans.len() * 2);
        let mut pending = VecDeque::from(spans);
        for (range, style) in tokens {
            let painted = |start_byte: usize, end_byte: usize, below: Option<ByteStyleSpan>| {
                let (fg_argb, flags) = below.map_or((text_color, 0), |span| (span.fg_argb, span.style_flags));
                ByteStyleSpan { start_byte, end_byte, fg_argb: style.fg_argb.unwrap_or(fg_argb), style_flags: flags & !style.style_mask | style.style_flags }
            };
            let mut at = range.start;
            while let Some(span) = pending.pop_front_if(|span| span.start_byte < range.end) {
                if span.start_byte < range.start {
                    out.push(ByteStyleSpan { end_byte: span.end_byte.min(range.start), ..span });
                }
                if span.end_byte > at {
                    let from = span.start_byte.max(at);
                    if from > at {
                        out.push(painted(at, from, None));
                    }
                    at = span.end_byte.min(range.end);
                    out.push(painted(from, at, Some(span)));
                }
                if span.end_byte > range.end {
                    pending.push_front(ByteStyleSpan { start_byte: range.end, ..span });
                    break;
                }
            }
            if at < range.end {
                out.push(painted(at, range.end, None));
            }
        }
        out.extend(pending);
        out
    }

    /// Los colores de cada clase cambian con el tema.
    pub(crate) fn settle_styles(&mut self, theme: &WorkbenchThemeColors, theme_stamp: u64, kinds: &SemanticKinds, language: &str) {
        if self.theme_stamp.replace(theme_stamp) != Some(theme_stamp) {
            self.styles = self.shown.kinds.iter().map(|kind| kinds.style_of(theme, &kind.name, &kind.modifiers, language)).collect();
            self.stamp += 1;
        }
    }
}

impl EngineState {
    /// Nada, si no se quieren.
    fn semantic_question(&self, entry: &OpenDocumentEntry) -> Option<Asked> {
        let is_wanted = match self.settings.of(&entry.language_id).semantic_highlighting.as_str() {
            "true" => true,
            "false" => false,
            _ => self.active_theme.semantic.is_on,
        };
        let have_extensions = self.extensions_offer(entry, "semanticTokens");
        (is_wanted && (entry.lsp_opened || have_extensions)).then(|| Asked {
            revision: entry.doc.text_revision(),
            round: self.lsp_manager.diagnostics().token_round(),
            has_server: entry.lsp_opened,
            have_extensions,
        })
    }

    /// Hay que pedirlos, con [`ValCodeEngine::fetch_semantic_tokens`].
    pub(crate) fn needs_semantic_tokens(&self, entry: &OpenDocumentEntry) -> bool {
        match self.semantic_question(entry) {
            None => !entry.semantic.shown.list.is_empty(),
            question => entry.semantic.asked != question,
        }
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Pide los colores del documento y espera a que contesten. Si devuelve que hay algo nuevo, se verá al
    /// llamar a [`Self::show_semantic_tokens`].
    pub fn fetch_semantic_tokens(&self, doc_id: u64) -> bool {
        let (question, rope) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(entry) = guard.docs.get(&doc_id) else { return false };
            let question = guard.semantic_question(entry);
            let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
            // También si después falla: preguntar sin parar no lo arreglaría.
            entry.semantic.asked = question;
            let Some(question) = question else {
                entry.semantic.arrived = Some((entry.doc.text_revision(), Tokens::default()));
                return !entry.semantic.shown.list.is_empty();
            };
            (question, entry.doc.rope().clone())
        };
        let Ok(helpers) = self.helpers(doc_id, "semanticTokens") else { return false };
        let lines = rope.len_lines() as u32;
        let Ok(answers) = ask_all(&helpers, |client, path| async move { client.semantic_tokens(&path, lines).await }) else { return false };
        let found = answers.into_iter().flatten().find(|found| !found.tokens.is_empty()).unwrap_or_default();
        let tokens = Tokens::new(&found, &rope);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        let is_news = !tokens.list.is_empty() || !entry.semantic.shown.list.is_empty();
        entry.semantic.arrived = Some((question.revision, tokens));
        is_news
    }

    /// Enseña lo último que llegó. `false` si ya no sirve porque el texto es otro.
    pub fn show_semantic_tokens(&self, doc_id: u64) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        let arrived = entry.semantic.arrived.take().filter(|(revision, _)| *revision == entry.doc.text_revision());
        let Some((_, tokens)) = arrived else { return false };
        if entry.semantic.shown != tokens {
            entry.semantic.shown = tokens;
            entry.semantic.theme_stamp = None;
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use core_lsp::{LspSemanticToken, SemanticLegend};
    use core_syntax::STYLE_UNDERLINE;

    use super::*;
    use crate::code_help::tests::engine_with_agent;
    use crate::code_lens::tests::until;
    use crate::settings_page::SettingValueDto;
    use crate::tests::frame_with_wrap;
    use crate::EditorAction;

    /// Cada token: línea, columna, largo y clase, que puede llevar modificadores.
    fn tokens(places: &[(u32, u32, u32, &str)]) -> LspSemanticTokens {
        let mut legend = SemanticLegend { kinds: Vec::new(), modifiers: ["readonly", "mutable"].map(str::to_owned).into() };
        let tokens = places.iter().map(|&(line, col_utf16, length_utf16, kind)| {
            let mut parts = kind.split('.');
            legend.kinds.push(parts.next().unwrap().to_owned());
            let modifiers = parts.map(|name| 1 << legend.modifiers.iter().position(|known| known == name).unwrap()).sum();
            LspSemanticToken { line, col_utf16, length_utf16, kind: legend.kinds.len() as u32 - 1, modifiers }
        });
        let tokens = tokens.collect();
        LspSemanticTokens { legend: Arc::new(legend), tokens }
    }

    fn opened(text: &str, places: &[(u32, u32, u32, &str)]) -> (Arc<ValCodeEngine>, u64) {
        opened_as("a.txt", text, places)
    }

    fn opened_as(name: &str, text: &str, places: &[(u32, u32, u32, &str)]) -> (Arc<ValCodeEngine>, u64) {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch(name.into(), text.into(), None).unwrap().doc_id;
        let mut guard = engine.state.lock().unwrap();
        let entry = guard.docs.get_mut(&doc).unwrap();
        entry.semantic.shown = Tokens::new(&tokens(places), entry.doc.rope());
        drop(guard);
        (engine, doc)
    }

    /// El texto con color de la primera fila, y lo que lleva cada trozo.
    fn painted(engine: &ValCodeEngine, doc: u64) -> Vec<(String, u32, u8)> {
        let frame = frame_with_wrap(engine, doc, 0, 0);
        let line = &frame.lines[0];
        let letters: Vec<u16> = line.text.encode_utf16().collect();
        let text = |span: &crate::StyledSpan| String::from_utf16(&letters[span.start_col_utf16 as usize..span.end_col_utf16 as usize]).unwrap();
        line.spans.iter().map(|span| (text(span), span.fg_argb & 0xFF_FFFF, span.style_flags)).collect()
    }

    fn words(engine: &ValCodeEngine, doc: u64) -> Vec<String> {
        painted(engine, doc).into_iter().map(|(text, ..)| text).collect()
    }

    #[test]
    fn tokens_only_change_what_they_say() {
        let span = |start_byte, end_byte, fg_argb, style_flags| ByteStyleSpan { start_byte, end_byte, fg_argb, style_flags };
        let style = |fg_argb, style_mask, style_flags| SemanticStyle { fg_argb, style_mask, style_flags };
        let of = |tokens: &[(u32, u32, u16)]| SemanticTokens {
            shown: Tokens { list: tokens.iter().map(|&(start, end, kind)| Token { start, end, kind }).collect(), kinds: Vec::new() },
            styles: vec![style(Some(9), 0, 0), style(None, 4, 4), style(None, 0, 0), style(Some(8), 1, 0)],
            ..SemanticTokens::default()
        };
        let base = || vec![span(0, 4, 1, 1), span(6, 10, 2, 0)];
        // La línea empieza en el byte 100.
        let paint = |tokens: &[(u32, u32, u16)]| of(tokens).paint(100, base(), 7, 20);
        assert_eq!(paint(&[(100, 104, 0)]), [span(0, 4, 9, 1), span(6, 10, 2, 0)]);
        assert_eq!(paint(&[(102, 108, 0)]), [span(0, 2, 1, 1), span(2, 4, 9, 1), span(4, 6, 9, 0), span(6, 8, 9, 0), span(8, 10, 2, 0)]);
        assert_eq!(paint(&[(100, 102, 3), (102, 104, 1), (112, 115, 1)]), [span(0, 2, 8, 0), span(2, 4, 1, 5), span(6, 10, 2, 0), span(12, 15, 7, 4)]);
        // Los que no dicen nada, y los de otras líneas.
        assert_eq!(paint(&[(90, 100, 0), (100, 104, 2), (120, 124, 0)]), base());
    }

    #[test]
    fn words_get_their_meaning_from_the_server() {
        let places = [(0, 0, 2, "variable"), (0, 3, 5, "variable.mutable"), (0, 9, 2, "variable.readonly"), (0, 40, 2, "type"), (9, 0, 1, "type")];
        let (engine, doc) = opened("ñu total PI\n", &places);
        // En texto sin formato, «mutable» no dice nada: es de Rust.
        assert_eq!(painted(&engine, doc), [("ñu".to_owned(), 0x9C_DCFE, 0), ("total".into(), 0x9C_DCFE, 0), ("PI".into(), 0x4F_C1FF, 0)]);
        engine.set_theme("Light Modern".into()).unwrap();
        assert!(painted(&engine, doc).contains(&("PI".to_owned(), 0x00_70C1, 0)));
        let (engine, doc) = opened_as("a.rs", "ñu total PI\n", &places);
        assert!(painted(&engine, doc).contains(&("total".to_owned(), 0x9C_DCFE, STYLE_UNDERLINE)));
        // En otro lenguaje ya no valen.
        engine.set_document_language(doc, "plaintext".into()).unwrap();
        assert_eq!(painted(&engine, doc), []);
    }

    #[test]
    fn they_follow_their_word_while_typing() {
        let (engine, doc) = opened("uno dos;tres\n", &[(0, 0, 3, "type"), (0, 4, 3, "variable"), (0, 8, 4, "type")]);
        let put = |visual_col: u32, text: &str| {
            engine.apply_action(doc, EditorAction::ClickAt { line: 0, visual_col, extend: false, add_cursor: false, click_count: 1 }).unwrap();
            engine.apply_action(doc, EditorAction::InsertText { text: text.into(), timestamp_ms: 1 }).unwrap();
        };
        put(3, "s");
        assert_eq!(words(&engine, doc), ["unos", "dos", "tres"]);
        put(6, "ñ");
        assert_eq!(words(&engine, doc), ["unos", "dños", "tres"]);
        put(5, "x ");
        assert_eq!(words(&engine, doc), ["unos", "dños", "tres"]);
        // Un signo en medio la corta hasta que se vuelva a preguntar.
        put(2, "-");
        assert_eq!(words(&engine, doc), ["un", "dños", "tres"]);
        engine.apply_action(doc, EditorAction::Undo).unwrap();
        assert_eq!(words(&engine, doc), ["un", "dños", "tres"]);
        engine.apply_action(doc, EditorAction::ClickAt { line: 0, visual_col: 8, extend: false, add_cursor: false, click_count: 1 }).unwrap();
        engine.apply_action(doc, EditorAction::ClickAt { line: 0, visual_col: 14, extend: true, add_cursor: false, click_count: 1 }).unwrap();
        engine.apply_action(doc, EditorAction::Backspace { timestamp_ms: 9 }).unwrap();
        assert_eq!(words(&engine, doc), ["un", "d", "es"]);
    }

    #[test]
    fn the_minimap_uses_them_too() {
        use crate::minimap::tests::minimap_rows;
        use crate::overview::tests::{shown, whole_overview};
        let (engine, doc) = opened("uno dos\n", &[(0, 4, 3, "type")]);
        let colors = || minimap_rows(&shown(&engine, doc, 0, whole_overview(1000))).remove(0).1.into_iter().map(|(_, _, argb)| argb).collect::<Vec<_>>();
        assert_eq!(colors(), [0xFFCC_CCCC, 0xFF4E_C9B0]);
        engine.set_theme("Light Modern".into()).unwrap();
        assert_eq!(colors(), [0xFF3B_3B3B, 0xFF26_7F99]);
    }

    #[test]
    #[ignore = "necesita rust-analyzer en el PATH"]
    fn a_real_server_underlines_what_can_change() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        std::fs::create_dir(root.join("src")).unwrap();
        std::fs::write(root.join("Cargo.toml"), "[package]\nname = \"prueba\"\nversion = \"0.1.0\"\nedition = \"2021\"\n").unwrap();
        let path = root.join("src/main.rs");
        std::fs::write(&path, "fn main() { let mut total = 1; total += 1; let fijo = total; }\n").unwrap();
        let engine = engine_with_agent();
        let doc = engine.termux_open_file(path.to_string_lossy().into_owned()).unwrap().doc_id;
        engine.lsp_sync_document(doc, root.to_string_lossy().into_owned());
        until("los subrayados", || {
            if frame_with_wrap(&engine, doc, 0, 0).needs_semantic_tokens && engine.fetch_semantic_tokens(doc) {
                engine.show_semantic_tokens(doc);
            }
            let spans = painted(&engine, doc);
            let underlined = spans.iter().filter(|(text, _, flags)| flags & STYLE_UNDERLINE != 0 && text == "total").count();
            (underlined == 3 && spans.iter().any(|(text, _, flags)| text == "fijo" && *flags == 0)).then_some(())
        });
    }

    #[test]
    #[ignore = "necesita typescript-language-server en el PATH"]
    fn a_real_server_colors_what_the_grammar_cannot_know() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        std::fs::write(root.join("tsconfig.json"), "{}").unwrap();
        let path = root.join("a.ts");
        std::fs::write(&path, "const tope = 3;\nlet x = tope;\nfunction f(otro: number) { return otro + x; }\n").unwrap();
        let engine = engine_with_agent();
        let doc = engine.termux_open_file(path.to_string_lossy().into_owned()).unwrap().doc_id;
        engine.lsp_sync_document(doc, root.to_string_lossy().into_owned());
        let of = |row: usize, word: &str| {
            let frame = frame_with_wrap(&engine, doc, 0, 0);
            let line = &frame.lines[row];
            let at = line.text.find(word).unwrap() as u32;
            line.spans.iter().find(|span| span.start_col_utf16 <= at && at < span.end_col_utf16).map(|span| span.fg_argb)
        };
        until("los colores", || {
            if frame_with_wrap(&engine, doc, 0, 0).needs_semantic_tokens && engine.fetch_semantic_tokens(doc) {
                engine.show_semantic_tokens(doc);
            }
            // Que «tope» sea constante no se ve en esa línea: hay que entender la otra.
            (of(1, "tope") == Some(0xFF4F_C1FF)).then_some(())
        });
        assert_eq!(of(1, "x"), Some(0xFF9C_DCFE));
        assert!(!frame_with_wrap(&engine, doc, 0, 0).needs_semantic_tokens);
        engine.load_settings(Some(root.join("settings.json").to_string_lossy().into_owned()), None, false);
        engine.change_setting("editor.semanticHighlighting.enabled".into(), Some(SettingValueDto::Text { value: "false".into() }), false).unwrap();
        assert!(frame_with_wrap(&engine, doc, 0, 0).needs_semantic_tokens && engine.fetch_semantic_tokens(doc) && engine.show_semantic_tokens(doc));
        assert_ne!(of(1, "tope"), Some(0xFF4F_C1FF));
        assert!(!frame_with_wrap(&engine, doc, 0, 0).needs_semantic_tokens);
    }
}
