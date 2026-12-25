//! La muestra que va delante de cada color escrito en el código.
//!
//! Los dicen los servidores de lenguaje y las extensiones; si nadie sabe, los busca ValCode, en cualquier
//! lenguaje. Siguen a su texto, y se vuelven a buscar cuando descansa.

use core_buffer::encoding::{utf16_to_line_byte, Utf16Col};
use core_buffer::{Injected, InjectedBy};
use core_syntax::css_color::parse_css_color;
use ropey::Rope;
use std::borrow::Cow;

use crate::inside_text::{Ink, InsideText, SWATCH};
use crate::{ask_all, EngineState, OpenDocumentEntry, ValCodeEngine};

/// Los que se enseñan de un documento, como en VS Code.
const MAX_COLORS: usize = 500;

/// Por qué texto se preguntó y a quién.
#[derive(Clone, Copy, PartialEq, Eq)]
struct Asked {
    revision: u64,
    has_server: bool,
    have_extensions: bool,
    finds_own: Finds,
}

/// Cuándo los busca ValCode.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Finds {
    IfNobodyKnows,
    Always,
    Never,
}

#[derive(Default)]
pub(crate) struct ColorSamples {
    asked: Option<Asked>,
    /// Cada [`Injected`] del documento dice cuál es la suya.
    pub(crate) shown: Vec<InsideText>,
    /// La revisión, y dónde va cada color.
    arrived: Option<(u64, Vec<(usize, u32)>)>,
}

impl EngineState {
    /// Nada, si no se quieren.
    fn color_question(&self, entry: &OpenDocumentEntry) -> Option<Asked> {
        let settings = self.settings.of(&entry.language_id);
        settings.color_decorators.then(|| Asked {
            revision: entry.doc.text_revision(),
            has_server: entry.lsp_opened,
            have_extensions: self.extensions_offer(entry, "documentColor"),
            finds_own: match settings.default_color_decorators.as_str() {
                "always" => Finds::Always,
                "never" => Finds::Never,
                _ => Finds::IfNobodyKnows,
            },
        })
    }

    /// Hay que buscarlos, con [`ValCodeEngine::fetch_colors`].
    pub(crate) fn needs_colors(&self, entry: &OpenDocumentEntry) -> bool {
        match self.color_question(entry) {
            None => !entry.colors.shown.is_empty(),
            question => entry.colors.asked != question,
        }
    }
}

/// Los que se reconocen en cualquier texto: `#f00` suelto o entre comillas, `rgb(…)` y `hsl(…)`. Dónde
/// empieza cada uno, en bytes.
fn written_colors(rope: &Rope) -> Vec<(usize, u32)> {
    let mut found = Vec::new();
    let mut line_start = 0;
    for line in rope.lines() {
        let text: Cow<'_, str> = line.into();
        let bytes = text.as_bytes();
        for (at, byte) in bytes.iter().enumerate() {
            let before = at.checked_sub(1).map(|at| bytes[at]);
            let length = match byte {
                b'#' if before.is_none_or(|byte| byte.is_ascii_whitespace() || matches!(byte, b'"' | b'\'')) => hex_length(&bytes[at..]),
                b'r' | b'h' if !before.is_some_and(|byte| byte.is_ascii_alphanumeric() || byte == b'_') => function_length(&bytes[at..]),
                _ => None,
            };
            let color = length.and_then(|length| parse_css_color(&text[at..at + length]));
            found.extend(color.map(|color| (line_start + at, color)));
            if found.len() >= MAX_COLORS {
                return found;
            }
        }
        line_start += text.len();
    }
    found
}

fn hex_length(text: &[u8]) -> Option<usize> {
    let digits = text[1..].iter().take_while(|byte| byte.is_ascii_hexdigit()).count();
    let is_alone = text.get(1 + digits).is_none_or(|byte| byte.is_ascii_whitespace() || matches!(byte, b'"' | b'\'' | b';' | b',' | b')'));
    (is_alone && matches!(digits, 3 | 4 | 6 | 8)).then_some(1 + digits)
}

fn function_length(text: &[u8]) -> Option<usize> {
    let name = ["rgba(", "rgb(", "hsla(", "hsl("].into_iter().find(|name| text.starts_with(name.as_bytes()))?;
    let inside = text[name.len()..].iter().take_while(|byte| byte.is_ascii_digit() || byte.is_ascii_whitespace() || matches!(byte, b',' | b'.' | b'%' | b'/')).count();
    let length = name.len() + inside + 1;
    (text.get(length - 1) == Some(&b')')).then_some(length)
}

#[uniffi::export]
impl ValCodeEngine {
    /// Busca los colores del documento y espera a que contesten. Si devuelve que hay algo nuevo, se verá al
    /// llamar a [`Self::show_colors`].
    pub fn fetch_colors(&self, doc_id: u64) -> bool {
        let (question, rope) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(entry) = guard.docs.get(&doc_id) else { return false };
            let question = guard.color_question(entry);
            let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
            // También si después falla: preguntar sin parar no lo arreglaría.
            entry.colors.asked = question;
            let Some(question) = question else {
                entry.colors.arrived = Some((entry.doc.text_revision(), Vec::new()));
                return !entry.colors.shown.is_empty();
            };
            (question, entry.doc.rope().clone())
        };
        let helpers = if question.has_server || question.have_extensions { self.helpers(doc_id, "documentColor") } else { Ok(Vec::new()) };
        let answers = helpers.and_then(|helpers| ask_all(&helpers, |client, path| async move { client.document_colors(&path).await }));
        let answers = answers.unwrap_or_default();
        let finds_own = question.finds_own == Finds::Always || (question.finds_own == Finds::IfNobodyKnows && answers.iter().all(Option::is_none));
        let mut colors: Vec<(usize, u32)> = answers
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|color| {
                let line = rope.get_line(color.line as usize)?;
                Some((rope.line_to_byte(color.line as usize) + utf16_to_line_byte(line, Utf16Col(color.col_utf16)).ok()?, color.argb))
            })
            .collect();
        if finds_own {
            colors.extend(written_colors(&rope));
        }
        colors.sort_by_key(|(byte, _)| *byte);
        colors.dedup_by_key(|(byte, _)| *byte);
        colors.truncate(MAX_COLORS);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        let is_news = !colors.is_empty() || !entry.colors.shown.is_empty();
        entry.colors.arrived = Some((question.revision, colors));
        is_news
    }

    /// Enseña lo último que llegó. `false` si ya no sirve porque el texto es otro.
    pub fn show_colors(&self, doc_id: u64) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        let arrived = entry.colors.arrived.take().filter(|(revision, _)| *revision == entry.doc.text_revision());
        let Some((_, colors)) = arrived else { return false };
        let sample = |argb: u32| InsideText::new(SWATCH, (0, 0), Ink::Color(argb));
        entry.colors.shown = colors.iter().map(|(_, argb)| sample(*argb)).collect();
        let place = |(id, (byte, _)): (usize, &(usize, u32))| Injected { byte: *byte, cells: SWATCH.len() as u32, by: InjectedBy::Colors, id, is_after_word: false };
        entry.doc.set_injected(InjectedBy::Colors, colors.iter().enumerate().map(place).collect());
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::settings_page::SettingValueDto;
    use crate::tests::frame_with_wrap;
    use crate::EditorAction;
    use core_syntax::STYLE_SWATCH;

    #[test]
    fn colors_are_found_in_any_text() {
        let found = |text: &str| written_colors(&Rope::from_str(text)).into_iter().map(|(at, argb)| (text[at..].chars().take(4).collect::<String>(), argb)).collect::<Vec<_>>();
        assert_eq!(found("#abc\nñ \"#FF000080\", '#00f'"), [("#abc".to_owned(), 0xFFAA_BBCC), ("#FF0".into(), 0x80FF_0000), ("#00f".into(), 0xFF00_00FF)]);
        assert_eq!(found("rgb(1, 2, 3) x:hsla(0 100% 50% / 0.5)"), [("rgb(".to_owned(), 0xFF01_0203), ("hsla".into(), 0x80FF_0000)]);
        for text in ["#12", "#12345", "x#fff", "#fffg", "# fff", "srgb(1, 2, 3)", "rgb(a, 2, 3)", "rgb(1, 2", "rgb()", "red", "h", "#"] {
            assert!(found(text).is_empty(), "{text}");
        }
        assert_eq!(written_colors(&Rope::from_str(&"#fff ".repeat(900))).len(), MAX_COLORS);
    }

    #[test]
    fn samples_go_before_each_color_and_follow_it() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "uno '#ff0000'\n".into(), None).unwrap().doc_id;
        let shown = || {
            let frame = frame_with_wrap(&engine, doc, 0, 0);
            let line = &frame.lines[0];
            let samples = line.spans.iter().filter(|span| span.style_flags == STYLE_SWATCH);
            (line.text.clone(), samples.map(|span| (span.start_col_utf16, span.bg_argb, span.fg_argb)).collect::<Vec<_>>(), frame.needs_colors)
        };
        assert_eq!(shown(), ("uno '#ff0000'".into(), vec![], true));
        assert!(engine.fetch_colors(doc) && engine.show_colors(doc));
        assert_eq!(shown(), ("uno '  #ff0000'".into(), vec![(5, 0xFFFF_0000, 0xFFEE_EEEE)], false));
        engine.set_theme("Light Modern".into()).unwrap();
        assert_eq!(shown().1[0].2, 0xFF00_0000);

        engine.apply_action(doc, EditorAction::InsertText { text: "ñ ".into(), timestamp_ms: 1 }).unwrap();
        assert_eq!((shown().0.as_str(), shown().2), ("ñ uno '  #ff0000'", true));
        // Lo que se buscó en otro texto ya no vale.
        assert!(engine.fetch_colors(doc));
        engine.apply_action(doc, EditorAction::InsertText { text: "a".into(), timestamp_ms: 2 }).unwrap();
        assert!(!engine.show_colors(doc));

        let set = |key: &str, value: SettingValueDto| engine.change_setting(key.into(), Some(value), false).unwrap();
        let dir = tempfile::tempdir().unwrap();
        engine.load_settings(Some(dir.path().join("settings.json").to_string_lossy().into_owned()), None, false);
        for (key, value) in [("editor.defaultColorDecorators", SettingValueDto::Text { value: "never".into() }), ("editor.colorDecorators", SettingValueDto::Toggle { on: false })] {
            assert!(engine.fetch_colors(doc) && engine.show_colors(doc) && !shown().1.is_empty());
            set(key, value);
            assert!(shown().2 && engine.fetch_colors(doc) && engine.show_colors(doc));
            assert_eq!(shown(), ("ñ auno '#ff0000'".into(), vec![], false));
            engine.change_setting(key.into(), None, false).unwrap();
        }
    }
}
