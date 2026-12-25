//! La muestra que va delante de cada color escrito en el código.
//!
//! Los dicen los servidores de lenguaje y las extensiones; si nadie sabe, los busca ValCode, en cualquier
//! lenguaje. Siguen a su texto, y se vuelven a buscar cuando descansa.
//!
//! Al tocar una se puede cambiar su color ([`ValCodeEngine::color_at`]): quien lo encontró dice cómo se
//! escribe el nuevo.

use core_buffer::encoding::{line_byte_to_utf16, utf16_to_line_byte, Utf16Col};
use core_buffer::{Document, Injected, InjectedBy};
use core_lsp::{opacity_of, LspColor, LspColorForm};
use core_syntax::css_color::parse_css_color;
use ropey::Rope;
use std::borrow::Cow;

use crate::inside_text::{Ink, InsideText, SWATCH};
use crate::{ask_all, now_unix_ms, sync_syntax_incremental, EngineState, OpenDocumentEntry, ValCodeEngine};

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
    pub(crate) shown: Vec<Sample>,
    /// De qué texto son. En otro ya no se sabe dónde acaba cada color.
    shown_revision: u64,
    /// La revisión, y los colores que tenía.
    arrived: Option<(u64, Vec<Found>)>,
}

pub(crate) struct Sample {
    pub(crate) look: InsideText,
    argb: u32,
    /// Lo que ocupa el color en el texto, en bytes.
    length: usize,
}

impl Sample {
    fn new(argb: u32, length: usize) -> Self {
        Self { look: InsideText::new(SWATCH, (0, 0), Ink::Color(argb)), argb, length }
    }
}

/// Un color del texto. En bytes del documento.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Found {
    start: usize,
    end: usize,
    argb: u32,
}

/// Un color escrito en el documento.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ColorDto {
    pub line: u32,
    pub col_utf16: u32,
    pub text: String,
    pub argb: u32,
}

/// Dónde se ve la muestra de un color.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ColorSampleDto {
    pub color: ColorDto,
    pub row: u32,
    pub cell: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ColorFormDto {
    pub label: String,
    /// Lo que se escribe en el documento.
    pub text: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ColorFormsDto {
    pub forms: Vec<ColorFormDto>,
    /// La que más se parece a lo que hay escrito.
    pub current: u32,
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

/// Los que se reconocen en cualquier texto: `#f00` suelto o entre comillas, `rgb(…)` y `hsl(…)`.
fn written_colors(rope: &Rope) -> Vec<Found> {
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
            let color = length.and_then(|length| Some(Found { start: line_start + at, end: line_start + at + length, argb: parse_css_color(&text[at..at + length])? }));
            found.extend(color);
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

/// Las formas de CSS, para los colores que encuentra ValCode.
fn css_forms(argb: u32) -> Vec<LspColorForm> {
    let [alpha, red, green, blue] = argb.to_be_bytes();
    let [hue, saturation, lightness] = to_hsl([red, green, blue].map(|byte| f32::from(byte) / 255.0));
    let labels = if alpha == 0xFF {
        [format!("rgb({red}, {green}, {blue})"), format!("hsl({hue}, {saturation}%, {lightness}%)"), format!("#{:06x}", argb & 0xFF_FFFF)]
    } else {
        let share = opacity_of(alpha);
        [format!("rgba({red}, {green}, {blue}, {share})"), format!("hsla({hue}, {saturation}%, {lightness}%, {share})"), format!("#{:06x}{alpha:02x}", argb & 0xFF_FFFF)]
    };
    labels.map(|label| LspColorForm { text: label.clone(), label }).into()
}

/// El tono en grados, y lo demás en tanto por ciento.
fn to_hsl([red, green, blue]: [f32; 3]) -> [u32; 3] {
    let (most, least) = (red.max(green).max(blue), red.min(green).min(blue));
    let (lightness, spread) = ((most + least) / 2.0, most - least);
    if spread == 0.0 {
        return [0, 0, (lightness * 100.0).round() as u32];
    }
    let sixth = if most == red {
        ((green - blue) / spread).rem_euclid(6.0)
    } else if most == green {
        (blue - red) / spread + 2.0
    } else {
        (red - green) / spread + 4.0
    };
    let saturation = spread / (1.0 - (2.0 * lightness - 1.0).abs());
    [(sixth * 60.0).round() as u32 % 360, (saturation * 100.0).round() as u32, (lightness * 100.0).round() as u32]
}

/// Cuál de `forms` está escrita en `text`, o la que se escribe igual con otro color.
fn form_of(forms: &[LspColorForm], text: &str) -> usize {
    let kind = |text: &str| if text.starts_with('#') { "#".to_owned() } else { text.split('(').next().unwrap_or_default().trim_end_matches('a').to_ascii_lowercase() };
    let same = forms.iter().position(|form| form.text.eq_ignore_ascii_case(text));
    same.or_else(|| forms.iter().position(|form| kind(&form.text) == kind(text))).unwrap_or(0)
}

/// Dónde está `color`, en bytes, si sigue escrito ahí.
fn place_of(doc: &Document, color: &ColorDto) -> Option<(usize, usize)> {
    let rope = doc.rope();
    let line = rope.get_line(color.line as usize)?;
    let start = rope.line_to_byte(color.line as usize) + utf16_to_line_byte(line, Utf16Col(color.col_utf16)).ok()?;
    let end = start + color.text.len();
    (rope.get_byte_slice(start..end)? == color.text.as_str()).then_some((start, end))
}

fn line_col(rope: &Rope, byte: usize) -> (u32, u32) {
    let line = rope.byte_to_line(byte);
    (line as u32, line_byte_to_utf16(rope.line(line), byte - rope.line_to_byte(line)).map_or(0, |col| col.0))
}

#[uniffi::export]
impl ValCodeEngine {
    /// El color cuya muestra se ve en esa celda de la pantalla.
    pub fn color_at(&self, doc_id: u64, row: u32, cell: u32, wrap_cols: u32) -> Option<ColorSampleDto> {
        let sample = self.with_rows(doc_id, wrap_cols, |doc, layout, _| {
            let (line, _) = layout.line_col_at(row, cell);
            let rows = layout.line_rows(line);
            let line_start = doc.rope().line_to_byte(line);
            let samples = doc.injected_in_line(line).iter().filter(|it| it.by == InjectedBy::Colors);
            samples.copied().find_map(|it| {
                let byte = it.byte - line_start;
                let (sample_row, _) = layout.position_of(line, byte);
                let end = layout.cell_of_text(line, &rows, rows.row_at_byte(byte), byte);
                let start = end.saturating_sub(it.cells);
                (sample_row == row && (start..end).contains(&cell)).then_some((it, start))
            })
        });
        let (injected, start) = sample.ok()??;
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).filter(|entry| entry.colors.shown_revision == entry.doc.text_revision())?;
        let sample = entry.colors.shown.get(injected.id)?;
        let rope = entry.doc.rope();
        let text = rope.get_byte_slice(injected.byte..injected.byte + sample.length)?.to_string();
        let (line, col_utf16) = line_col(rope, injected.byte);
        Some(ColorSampleDto { color: ColorDto { line, col_utf16, text, argb: sample.argb }, row, cell: start })
    }

    /// De qué formas se puede escribir `argb` en el sitio de `color`. Espera a que contesten los que saben
    /// de colores; si no hay nadie, son las de CSS. Nada, si el color ya no está ahí.
    pub fn color_forms(&self, doc_id: u64, color: ColorDto, argb: u32) -> Option<ColorFormsDto> {
        let asked = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id)?;
            let (_, end) = place_of(&entry.doc, &color)?;
            let (end_line, end_col_utf16) = line_col(entry.doc.rope(), end);
            LspColor { start_line: color.line, start_col_utf16: color.col_utf16, end_line, end_col_utf16, argb }
        };
        let helpers = self.helpers(doc_id, "documentColor").unwrap_or_default();
        let answers = ask_all(&helpers, |client, path| async move { client.color_forms(&path, asked).await }).unwrap_or_default();
        let forms = answers.into_iter().find(|forms| !forms.is_empty()).unwrap_or_else(|| css_forms(argb));
        let current = form_of(&forms, &color.text) as u32;
        Some(ColorFormsDto { forms: forms.into_iter().map(|form| ColorFormDto { label: form.label, text: form.text }).collect(), current })
    }

    /// Escribe `text`, que es `argb`, donde estaba `color`. Devuelve lo que queda escrito, o nada si el color
    /// ya no está ahí.
    pub fn write_color(&self, doc_id: u64, color: ColorDto, text: String, argb: u32) -> Option<ColorDto> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let EngineState { ref ts_registry, ref mut docs, .. } = *guard;
        let entry = docs.get_mut(&doc_id)?;
        let (start, end) = place_of(&entry.doc, &color)?;
        if text != color.text {
            let (end_line, end_col_utf16) = line_col(entry.doc.rope(), end);
            entry.doc.finish_composing_text();
            entry.doc.apply_edits_elsewhere(&[(color.line, color.col_utf16, end_line, end_col_utf16, text.clone())], now_unix_ms());
            sync_syntax_incremental(ts_registry, entry);
        }
        // Se ve ya, sin esperar a que se busquen otra vez.
        let samples = entry.doc.injected_in_line(color.line as usize).iter();
        let sample = samples.filter(|it| it.by == InjectedBy::Colors && it.byte == start).map(|it| it.id).next();
        if let Some(sample) = sample.and_then(|id| entry.colors.shown.get_mut(id)) {
            *sample = Sample::new(argb, text.len());
        }
        Some(ColorDto { text, argb, ..color })
    }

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
        let byte_at = |line: u32, col: u32| Some(rope.line_to_byte(line as usize) + utf16_to_line_byte(rope.get_line(line as usize)?, Utf16Col(col)).ok()?);
        let mut colors: Vec<Found> = answers
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|color| {
                let (start, end) = (byte_at(color.start_line, color.start_col_utf16)?, byte_at(color.end_line, color.end_col_utf16)?);
                Some(Found { start, end: end.max(start), argb: color.argb })
            })
            .collect();
        if finds_own {
            colors.extend(written_colors(&rope));
        }
        colors.sort_by_key(|color| color.start);
        colors.dedup_by_key(|color| color.start);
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
        let Some((revision, colors)) = arrived else { return false };
        entry.colors.shown = colors.iter().map(|color| Sample::new(color.argb, color.end - color.start)).collect();
        entry.colors.shown_revision = revision;
        let place = |(id, color): (usize, &Found)| Injected { byte: color.start, cells: SWATCH.len() as u32, by: InjectedBy::Colors, id, is_after_word: false };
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
        let found = |text: &str| written_colors(&Rope::from_str(text)).into_iter().map(|color| (text[color.start..color.end].to_owned(), color.argb)).collect::<Vec<_>>();
        assert_eq!(found("#abc\nñ \"#FF000080\", '#00f'"), [("#abc".to_owned(), 0xFFAA_BBCC), ("#FF000080".into(), 0x80FF_0000), ("#00f".into(), 0xFF00_00FF)]);
        assert_eq!(found("rgb(1, 2, 3) x:hsla(0 100% 50% / 0.5)"), [("rgb(1, 2, 3)".to_owned(), 0xFF01_0203), ("hsla(0 100% 50% / 0.5)".into(), 0x80FF_0000)]);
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
    #[test]
    fn a_color_is_written_in_every_css_form() {
        let labels = |argb| css_forms(argb).into_iter().map(|form| form.label).collect::<Vec<_>>();
        assert_eq!(labels(0xFFFF_8000), ["rgb(255, 128, 0)", "hsl(30, 100%, 50%)", "#ff8000"]);
        assert_eq!(labels(0x8000_0080), ["rgba(0, 0, 128, 0.5)", "hsla(240, 100%, 25%, 0.5)", "#00008080"]);
        assert_eq!(labels(0xFF80_8080), ["rgb(128, 128, 128)", "hsl(0, 0%, 50%)", "#808080"]);
        assert_eq!(labels(0xFFFF_00FF)[1], "hsl(300, 100%, 50%)");
        assert_eq!(labels(0xFFFF_FFFF)[1], "hsl(0, 0%, 100%)");
        let forms = css_forms(0xFFFF_8000);
        for (text, form) in [("#F80", 2), ("RGBA(1, 2, 3, 0)", 0), ("hsl(1 2% 3%)", 1), ("orange", 0), ("#FF8000", 2)] {
            assert_eq!(form_of(&forms, text), form, "{text}");
        }
    }

    #[test]
    fn touching_a_sample_changes_its_color() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.txt".into(), "ñ '#f00' #00ff00\n".into(), None).unwrap().doc_id;
        assert!(engine.color_at(doc, 0, 3, 0).is_none());
        assert!(engine.fetch_colors(doc) && engine.show_colors(doc));
        // Se ve: ñ '__#f00' __#00ff00
        let touched = |cell: u32| engine.color_at(doc, 0, cell, 0).map(|sample| (sample.color.text, sample.color.col_utf16, sample.cell));
        assert_eq!([2, 3, 4, 5, 10, 11, 12, 13].map(|cell| touched(cell).map(|(text, _, _)| text)).map(|text| text.as_deref().map(str::len)), [None, Some(4), Some(4), None, None, Some(7), Some(7), None]);
        assert_eq!(touched(12), Some(("#00ff00".into(), 9, 11)));
        // Con ajuste de línea, la segunda muestra se ve en la fila de abajo.
        assert_eq!(engine.color_at(doc, 1, 1, 11).map(|sample| (sample.color.text, sample.row, sample.cell)), Some(("#00ff00".into(), 1, 0)));

        let red = engine.color_at(doc, 0, 3, 0).unwrap().color;
        assert_eq!(red, ColorDto { line: 0, col_utf16: 3, text: "#f00".into(), argb: 0xFFFF_0000 });
        let forms = engine.color_forms(doc, red.clone(), 0x800000FF).unwrap();
        assert_eq!((forms.forms.len(), forms.current, forms.forms[2].text.as_str()), (3, 2, "#0000ff80"));
        let text = || engine.with_rows(doc, 0, |doc, _, _| doc.full_text()).unwrap();
        let sample = || frame_with_wrap(&engine, doc, 0, 0).lines[0].spans.iter().find(|span| span.style_flags == STYLE_SWATCH).unwrap().bg_argb;
        let blue = engine.write_color(doc, red.clone(), "#0000ff80".into(), 0x8000_00FF).unwrap();
        assert_eq!((text().as_str(), sample()), ("ñ '#0000ff80' #00ff00\n", 0x8000_00FF));
        // Hasta que se vuelvan a buscar no se sabe dónde acaba cada uno, pero se puede seguir cambiando el mismo.
        assert_eq!(touched(3), None);
        assert!(engine.write_color(doc, red.clone(), "x".into(), 0).is_none() && engine.color_forms(doc, red, 0).is_none());
        let again = engine.write_color(doc, blue.clone(), blue.text.clone(), blue.argb).unwrap();
        assert_eq!(engine.write_color(doc, again, "rgb(1, 2, 3)".into(), 0xFF01_0203).unwrap().text, "rgb(1, 2, 3)");
        engine.apply_action(doc, EditorAction::Undo).unwrap();
        assert_eq!(text(), "ñ '#0000ff80' #00ff00\n");
        engine.apply_action(doc, EditorAction::Undo).unwrap();
        assert_eq!(text(), "ñ '#f00' #00ff00\n");
    }
}
