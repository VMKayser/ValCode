//! Las pistas que los servidores de lenguaje y las extensiones escriben dentro del código, como
//! `let x: i32` o `suma(a: 5)`.
//!
//! El documento sabe dónde va cada una y cuánto ocupa ([`Injected`]); aquí se guarda qué pone. Se piden las
//! de alrededor de lo que se ve cuando el texto descansa, y mientras tanto siguen a su texto.

use std::ops::Range;

use core_buffer::encoding::{advance_visual_col, line_content_char_len, utf16_to_line_byte, Utf16Col};
use core_buffer::selection::is_word_char;
use core_buffer::Injected;
use core_lsp::{HintKind, LspInlayHint};

use crate::{ask_all, EngineState, OpenDocumentEntry, StyledSpan, ValCodeEngine};

/// También se piden las de estas líneas por encima y por debajo: al desplazar un poco ya están.
const LINES_AROUND: u32 = 60;
/// Las letras que caben entre todas las de una línea, como en VS Code. La que se pasa se corta.
const MAX_LETTERS: usize = 43;

/// Lo que se escribe, con los huecos de los lados.
#[derive(Debug, Clone)]
pub(crate) struct Hint {
    text: String,
    /// La parte de `text` que lleva color, en bytes.
    label: Range<usize>,
    kind: HintKind,
}

/// Por qué texto y en qué ronda se preguntó.
#[derive(Clone, Copy, PartialEq, Eq)]
struct Asked {
    revision: u64,
    round: u64,
}

struct Arrived {
    revision: u64,
    lines: Range<u32>,
    hints: Vec<LspInlayHint>,
}

#[derive(Default)]
pub(crate) struct InlayHints {
    asked: Option<Asked>,
    /// Las líneas por las que ya se preguntó así.
    covered: Range<u32>,
    /// Contestaron todos, y ninguno sabe darlas.
    has_no_source: bool,
    /// Cada [`Injected`] del documento dice cuál es la suya.
    shown: Vec<Hint>,
    arrived: Option<Arrived>,
}

impl InlayHints {
    /// Hay alguien nuevo a quien preguntar.
    pub(crate) fn ask_again(&mut self) {
        self.asked = None;
    }
}

impl Hint {
    /// Con sitio para `room` letras.
    fn new(hint: &LspInlayHint, room: usize) -> Self {
        let is_short = hint.label.chars().count() <= room;
        let label = if is_short { hint.label.clone() } else { hint.label.chars().take(room).chain(['…']).collect() };
        // Dos puntos ya van pegados a lo suyo.
        let before = if hint.has_space_before && !label.starts_with(':') { " " } else { "" };
        let after = if hint.has_space_after { " " } else { "" };
        Self { label: before.len()..before.len() + label.len(), text: format!("{before}{label}{after}"), kind: hint.kind }
    }

    fn cells(&self) -> u32 {
        advance_visual_col(&self.text, 0, 1)
    }
}

impl EngineState {
    fn wants_inlay_hints(&self, entry: &OpenDocumentEntry) -> bool {
        self.settings.of(&entry.language_id).inlay_hints.starts_with("on")
            && self.agent.as_ref().is_some_and(|agent| agent.is_connected())
            && (entry.lsp_opened || self.extensions_offer(entry, "inlayHint"))
    }

    fn hint_question(&self, entry: &OpenDocumentEntry) -> Asked {
        Asked { revision: entry.doc.text_revision(), round: self.lsp_manager.diagnostics().hint_round() }
    }

    /// Falta pedir las de esas líneas, con [`ValCodeEngine::fetch_inlay_hints`].
    pub(crate) fn needs_inlay_hints(&self, entry: &OpenDocumentEntry, lines: Range<u32>) -> bool {
        let known = &entry.inlay_hints;
        if !self.wants_inlay_hints(entry) {
            return !known.shown.is_empty();
        }
        let now = self.hint_question(entry);
        match known.asked {
            Some(asked) if asked.round == now.round && known.has_no_source => false,
            Some(asked) if asked == now => lines.start < known.covered.start || lines.end > known.covered.end,
            _ => true,
        }
    }

    /// Una fila tal como se ve: con las pistas entre su texto, y los colores en su nuevo sitio. `row`: qué
    /// bytes del documento lleva.
    pub(crate) fn with_hints(&self, entry: &OpenDocumentEntry, row: Range<usize>, is_last: bool, text: String, spans: Vec<StyledSpan>) -> (String, Vec<StyledSpan>) {
        // La que está justo donde se parte la línea se ve en la fila siguiente.
        let hints = entry.doc.injected_in_line(entry.doc.rope().byte_to_line(row.start));
        let hints = hints.iter().filter(|hint| hint.byte >= row.start && (hint.byte < row.end || (is_last && hint.byte == row.end)));
        let mut hints = hints.peekable();
        if hints.peek().is_none() {
            return (text, spans);
        }
        let letters = |text: &str| text.encode_utf16().count() as u32;
        let mut woven = String::with_capacity(text.len() + MAX_LETTERS);
        // Dónde va cada una en el texto de la fila, y cuánto empuja a lo de detrás.
        let mut cuts: Vec<(u32, u32)> = Vec::new();
        let mut painted = Vec::new();
        let (mut from, mut seen) = (0, 0);
        for injected in hints {
            let Some(hint) = entry.inlay_hints.shown.get(injected.id) else { continue };
            let at = injected.byte - row.start;
            woven.push_str(&text[from..at]);
            seen += letters(&text[from..at]);
            from = at;
            let start = letters(&woven) + letters(&hint.text[..hint.label.start]);
            let kind = match hint.kind {
                HintKind::Type => "type",
                HintKind::Parameter => "parameter",
                HintKind::Other => "",
            };
            let color = |part: &str| self.theme_color(&if kind.is_empty() { format!("editorInlayHint.{}", part.to_lowercase()) } else { format!("editorInlayHint.{kind}{part}") });
            painted.push(StyledSpan {
                start_col_utf16: start,
                end_col_utf16: start + letters(&hint.text[hint.label.clone()]),
                fg_argb: color("Foreground"),
                bg_argb: color("Background"),
                style_flags: 0,
            });
            cuts.push((seen, letters(&hint.text)));
            woven.push_str(&hint.text);
        }
        woven.push_str(&text[from..]);
        for span in spans {
            let mut start = span.start_col_utf16;
            let inside = cuts.iter().map(|(at, _)| *at).filter(|at| (span.start_col_utf16 + 1..span.end_col_utf16).contains(at));
            for end in inside.chain([span.end_col_utf16]).filter(|end| *end > span.start_col_utf16) {
                let pushed: u32 = cuts.iter().take_while(|(at, _)| *at <= start).map(|(_, letters)| letters).sum();
                if start < end {
                    painted.push(StyledSpan { start_col_utf16: start + pushed, end_col_utf16: end + pushed, ..span.clone() });
                }
                start = end;
            }
        }
        painted.sort_by_key(|span| span.start_col_utf16);
        (woven, painted)
    }
}

impl OpenDocumentEntry {
    /// Cambia las de `lines` por esas, y deja las demás donde estén.
    fn put_hints(&mut self, lines: Range<u32>, found: &[LspInlayHint]) {
        let rope = self.doc.rope();
        let mut shown = Vec::new();
        let mut places = Vec::new();
        let mut put = |byte: usize, is_after_word: bool, hint: Hint| {
            places.push(Injected { byte, cells: hint.cells(), id: shown.len(), is_after_word });
            shown.push(hint);
        };
        for old in self.doc.injected() {
            let line = rope.byte_to_line(old.byte.min(rope.len_bytes())) as u32;
            if let Some(hint) = self.inlay_hints.shown.get(old.id).filter(|_| !lines.contains(&line)) {
                put(old.byte, old.is_after_word, hint.clone());
            }
        }
        let (mut line, mut room) = (u32::MAX, MAX_LETTERS);
        for hint in found.iter().filter(|hint| lines.contains(&hint.line) && (hint.line as usize) < rope.len_lines()) {
            if hint.line != line {
                (line, room) = (hint.line, MAX_LETTERS);
            }
            let slice = rope.line(line as usize);
            let Ok(at) = utf16_to_line_byte(slice, Utf16Col(hint.col_utf16)) else { continue };
            if room == 0 {
                continue;
            }
            // Un servidor puede dar el final con el salto de línea.
            let at = at.min(slice.char_to_byte(line_content_char_len(slice)));
            let is_after_word = slice.chars_at(slice.byte_to_char(at)).reversed().next().is_some_and(is_word_char);
            put(rope.line_to_byte(line as usize) + at, is_after_word, Hint::new(hint, room));
            room = room.saturating_sub(hint.label.chars().count());
        }
        self.inlay_hints.shown = shown;
        self.doc.set_injected(places);
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Pide las pistas de alrededor de esas líneas y espera a que contesten. Si devuelve que hay algo nuevo,
    /// se verá al llamar a [`Self::show_inlay_hints`].
    pub fn fetch_inlay_hints(&self, doc_id: u64, first_line: u32, last_line: u32) -> bool {
        let (asked, lines, end) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(entry) = guard.docs.get(&doc_id) else { return false };
            let (is_wanted, asked) = (guard.wants_inlay_hints(entry), guard.hint_question(entry));
            let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
            let rope = entry.doc.rope();
            let last = last_line.saturating_add(LINES_AROUND).min(rope.len_lines() as u32 - 1);
            let lines = first_line.saturating_sub(LINES_AROUND).min(last)..last + 1;
            let last_text = rope.line(last as usize);
            let end = (last, last_text.slice(..line_content_char_len(last_text)).len_utf16_cu() as u32);
            let known = &mut entry.inlay_hints;
            if !is_wanted {
                let is_something_shown = !known.shown.is_empty();
                *known = InlayHints { shown: std::mem::take(&mut known.shown), ..InlayHints::default() };
                known.arrived = is_something_shown.then(|| Arrived { revision: asked.revision, lines: 0..u32::MAX, hints: Vec::new() });
                return is_something_shown;
            }
            // También si después falla: preguntar sin parar no lo arreglaría.
            let is_next_to_known = known.asked == Some(asked) && lines.start <= known.covered.end && known.covered.start <= lines.end;
            known.covered = if is_next_to_known { known.covered.start.min(lines.start)..known.covered.end.max(lines.end) } else { lines.clone() };
            known.asked = Some(asked);
            (asked, lines, end)
        };
        let Ok(helpers) = self.helpers(doc_id, "inlayHint") else { return false };
        let start = (lines.start, 0);
        let Ok(answers) = ask_all(&helpers, |client, path| async move { client.inlay_hints(&path, start, end).await }) else { return false };
        let has_no_source = answers.len() == helpers.len() && answers.iter().all(Option::is_none);
        let mut hints: Vec<LspInlayHint> = answers.into_iter().flatten().flatten().collect();
        hints.sort_by_key(|hint| (hint.line, hint.col_utf16));
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        entry.inlay_hints.has_no_source = has_no_source;
        entry.inlay_hints.arrived = Some(Arrived { revision: asked.revision, lines, hints });
        true
    }

    /// Enseña lo último que llegó. `false` si no cambia nada, o si ya no sirve porque el texto es otro.
    pub fn show_inlay_hints(&self, doc_id: u64) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        let arrived = entry.inlay_hints.arrived.take().filter(|arrived| arrived.revision == entry.doc.text_revision());
        let Some(Arrived { lines, hints, .. }) = arrived else { return false };
        if hints.is_empty() && entry.inlay_hints.shown.is_empty() {
            return false;
        }
        entry.put_hints(lines, &hints);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::code_help::tests::engine_with_agent;
    use crate::code_lens::tests::until;
    use crate::settings_page::SettingValueDto;
    use crate::tests::frame_with_wrap;
    use crate::{EditorAction, ViewportFrame};

    fn hint(line: u32, col_utf16: u32, label: &str, kind: HintKind) -> LspInlayHint {
        LspInlayHint { line, col_utf16, label: label.into(), kind, has_space_before: kind != HintKind::Parameter, has_space_after: kind == HintKind::Parameter }
    }

    fn opened(text: &str, hints: &[LspInlayHint]) -> (std::sync::Arc<ValCodeEngine>, u64) {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.rs".into(), text.into(), None).unwrap().doc_id;
        engine.state.lock().unwrap().docs.get_mut(&doc).unwrap().put_hints(0..u32::MAX, hints);
        (engine, doc)
    }

    fn texts(frame: &ViewportFrame) -> Vec<&str> {
        frame.lines.iter().map(|line| line.text.as_str()).collect()
    }

    /// Los trozos de una fila con el color de una pista.
    fn painted(frame: &ViewportFrame, row: usize) -> Vec<String> {
        let line = &frame.lines[row];
        let letters: Vec<u16> = line.text.encode_utf16().collect();
        let hints = line.spans.iter().filter(|span| span.bg_argb != 0);
        hints.map(|span| String::from_utf16(&letters[span.start_col_utf16 as usize..span.end_col_utf16 as usize]).unwrap()).collect()
    }

    #[test]
    fn hints_go_between_the_text_and_keep_its_colors() {
        let text = "let ñu = suma(5);\nfn f() {}\n";
        let (engine, doc) = opened(text, &[hint(0, 6, ": i32", HintKind::Type), hint(0, 14, "a:", HintKind::Parameter), hint(1, 9, "fn f", HintKind::Other)]);
        let frame = frame_with_wrap(&engine, doc, 0, 0);
        assert_eq!(texts(&frame)[..2], ["let ñu: i32 = suma(a: 5);", "fn f() {} fn f"]);
        assert_eq!((painted(&frame, 0), painted(&frame, 1)), (vec![": i32".to_owned(), "a:".into()], vec!["fn f".to_owned()]));
        // El código conserva sus colores, corridos.
        let plain = engine.open_scratch("b.rs".into(), text.into(), None).unwrap().doc_id;
        let plain = frame_with_wrap(&engine, plain, 0, 0);
        let colors = |frame: &ViewportFrame, word: &str| {
            let line = &frame.lines[0];
            let at = line.text[..line.text.find(word).unwrap()].encode_utf16().count() as u32;
            line.spans.iter().find(|span| span.start_col_utf16 <= at && at < span.end_col_utf16).map(|span| (span.fg_argb, span.bg_argb))
        };
        for word in ["let", "suma", "5"] {
            assert_eq!(colors(&frame, word), colors(&plain, word), "{word}");
        }
    }

    #[test]
    fn the_cursor_and_the_boxes_leave_room_for_them() {
        let (engine, doc) = opened("let x = suma(5);\n", &[hint(0, 5, ": i32", HintKind::Type), hint(0, 13, "a:", HintKind::Parameter)]);
        let click = |visual_col| {
            engine.apply_action(doc, EditorAction::ClickAt { line: 0, visual_col, extend: false, add_cursor: false, click_count: 2 }).unwrap();
            let frame = frame_with_wrap(&engine, doc, 0, 0);
            (frame.primary_cell, frame.selections[0].start_cell, frame.selections[0].end_cell)
        };
        assert_eq!(click(4), (5, 4, 5));
        // «5», detrás de «a: ».
        assert_eq!(click(13), (22, 21, 22));
        assert_eq!(engine.text_position_at(doc, 0, 19, 0).unwrap().col_utf16, 13);
        assert_eq!(engine.text_position_at(doc, 0, 22, 0).unwrap().col_utf16, 14);
        // Escribir en la palabra empuja la pista que habla de ella.
        engine.apply_action(doc, EditorAction::ClickAt { line: 0, visual_col: 5, extend: false, add_cursor: false, click_count: 1 }).unwrap();
        engine.apply_action(doc, EditorAction::InsertText { text: "y".into(), timestamp_ms: 1 }).unwrap();
        assert_eq!(texts(&frame_with_wrap(&engine, doc, 0, 0))[0], "let xy: i32 = suma(a: 5);");
    }

    #[test]
    fn a_line_does_not_fill_up_with_them() {
        let long = "Vec<".repeat(12);
        let (engine, doc) = opened("f(a, b)\nx\n", &[hint(0, 2, &long, HintKind::Type), hint(0, 5, "b:", HintKind::Parameter), hint(1, 1, ": i32", HintKind::Type)]);
        let frame = frame_with_wrap(&engine, doc, 0, 0);
        assert_eq!(texts(&frame)[0], format!("f( {}…a, b)", &long[..MAX_LETTERS]));
        // Las de otras líneas se quedan cuando llegan unas nuevas.
        engine.state.lock().unwrap().docs.get_mut(&doc).unwrap().put_hints(0..1, &[hint(0, 2, "a:", HintKind::Parameter)]);
        assert_eq!(texts(&frame_with_wrap(&engine, doc, 0, 0))[..2], ["f(a: a, b)", "x: i32"]);
        assert_eq!(frame_with_wrap(&engine, doc, 0, 0).max_line_cols, 10);
    }

    /// Pide las que falten hasta que se vean esas líneas.
    fn shows(engine: &ValCodeEngine, doc: u64, wanted: &[&str]) {
        until("las pistas", || {
            if frame_with_wrap(engine, doc, 0, 0).needs_inlay_hints && engine.fetch_inlay_hints(doc, 0, 50) {
                engine.show_inlay_hints(doc);
            }
            let frame = frame_with_wrap(engine, doc, 0, 0);
            let texts = texts(&frame);
            wanted.iter().all(|wanted| texts.contains(wanted)).then_some(())
        });
    }

    #[test]
    #[ignore = "necesita rust-analyzer y cargo en el PATH"]
    fn a_real_server_says_when_it_knows_them() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        std::fs::create_dir(root.join("src")).unwrap();
        std::fs::write(root.join("Cargo.toml"), "[package]\nname = \"prueba\"\nversion = \"0.1.0\"\nedition = \"2021\"\n").unwrap();
        let path = root.join("src/main.rs");
        std::fs::write(&path, "fn suma(a: i32, b: i32) -> i32 {\n    a + b\n}\n\nfn main() {\n    let total = suma(1, 2);\n    println!(\"{total}\");\n}\n").unwrap();
        let engine = engine_with_agent();
        let doc = engine.termux_open_file(path.to_string_lossy().into_owned()).unwrap().doc_id;
        engine.lsp_sync_document(doc, root.to_string_lossy().into_owned());
        shows(&engine, doc, &["    let total: i32 = suma(a: 1, b: 2);"]);
    }

    #[test]
    #[ignore = "necesita typescript-language-server en el PATH"]
    fn a_real_server_tells_types_and_names() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        let file = |name: &str, text: &str| {
            std::fs::write(root.join(name), text).unwrap();
            root.join(name).to_string_lossy().into_owned()
        };
        file("tsconfig.json", r#"{ "compilerOptions": { "strict": true } }"#);
        let settings = file("settings.json", r#"{ "typescript.inlayHints.parameterNames.enabled": "all", "typescript.inlayHints.functionLikeReturnTypes.enabled": true }"#);
        let path = file("suma.ts", "function suma(a: number, b: number) {\n    return a + b;\n}\nconst total = suma(1, 2);\n");

        let engine = engine_with_agent();
        engine.load_settings(Some(settings), None, false);
        let doc = engine.termux_open_file(path).unwrap().doc_id;
        engine.lsp_sync_document(doc, root.to_string_lossy().into_owned());
        let settled = |wanted: [&str; 2]| shows(&engine, doc, &wanted);
        settled(["function suma(a: number, b: number): number {", "const total = suma(a: 1, b: 2);"]);
        assert!(!frame_with_wrap(&engine, doc, 0, 0).needs_inlay_hints);

        // Los ajustes nuevos valen sin tocar el texto, y al apagarlas no queda ninguna.
        let set = |key: &str, value: SettingValueDto| engine.change_setting(key.into(), Some(value), false).unwrap();
        set("typescript.inlayHints.variableTypes.enabled", SettingValueDto::Toggle { on: true });
        settled(["function suma(a: number, b: number): number {", "const total: number = suma(a: 1, b: 2);"]);
        set("editor.inlayHints.enabled", SettingValueDto::Text { value: "off".into() });
        settled(["function suma(a: number, b: number) {", "const total = suma(1, 2);"]);
        assert!(!frame_with_wrap(&engine, doc, 0, 0).needs_inlay_hints);
    }

    #[test]
    fn nobody_to_ask_leaves_the_text_alone() {
        let (engine, doc) = opened("let a;\n", &[]);
        assert!(!frame_with_wrap(&engine, doc, 0, 0).needs_inlay_hints);
        assert!(!engine.fetch_inlay_hints(doc, 0, 50) && !engine.show_inlay_hints(doc) && !engine.fetch_inlay_hints(99, 0, 50));
    }
}
