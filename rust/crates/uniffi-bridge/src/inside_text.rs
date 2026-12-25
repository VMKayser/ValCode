//! Lo que se ve dentro de una línea sin ser del documento: las pistas de tipos y parámetros, y lo que
//! escriben las extensiones.
//!
//! El documento sabe dónde va cada uno y cuánto ocupa ([`core_buffer::Injected`]); aquí están qué pone y
//! cómo se mezcla con el texto.

use std::ops::Range;

use core_buffer::encoding::advance_visual_col;
use core_buffer::InjectedBy;
use core_lsp::HintKind;
use core_syntax::STYLE_SWATCH;

use crate::{EngineState, OpenDocumentEntry, StyledSpan};

/// Lo que ocupa una muestra de color, con su margen.
pub(crate) const SWATCH: &str = "  ";

#[derive(Debug, Clone)]
pub(crate) struct InsideText {
    /// Con los huecos de los lados.
    text: String,
    /// La parte de `text` que lleva color, en bytes.
    label: Range<usize>,
    ink: Ink,
}

#[derive(Debug, Clone, Copy)]
pub(crate) enum Ink {
    /// La que diga el tema para esa clase de pista.
    Hint(HintKind),
    Painted { fg_argb: u32, bg_argb: u32, style_flags: u8 },
    /// Una muestra de ese color, con el borde que se distinga en el tema.
    Color(u32),
}

impl InsideText {
    /// `gaps`: los espacios que deja antes y después.
    pub(crate) fn new(label: &str, gaps: (usize, usize), ink: Ink) -> Self {
        let text = format!("{}{label}{}", " ".repeat(gaps.0), " ".repeat(gaps.1));
        Self { label: gaps.0..gaps.0 + label.len(), text, ink }
    }

    pub(crate) fn cells(&self) -> u32 {
        advance_visual_col(&self.text, 0, 1)
    }
}

impl EngineState {
    /// Una fila tal como se ve: con lo que lleva dentro entre su texto, y los colores en su nuevo sitio. `row`:
    /// qué bytes del documento tiene.
    pub(crate) fn woven(&self, entry: &OpenDocumentEntry, row: Range<usize>, is_last: bool, text: String, spans: Vec<StyledSpan>) -> (String, Vec<StyledSpan>) {
        // Lo que está justo donde se parte la línea se ve en la fila siguiente.
        let inside = entry.doc.injected_in_line(entry.doc.rope().byte_to_line(row.start));
        let mut inside = inside.iter().filter(|it| it.byte >= row.start && (it.byte < row.end || (is_last && it.byte == row.end))).peekable();
        if inside.peek().is_none() {
            return (text, spans);
        }
        let letters = |text: &str| text.encode_utf16().count() as u32;
        let mut woven = String::with_capacity(text.len() + 64);
        // Dónde va cada uno en el texto de la fila, y cuánto empuja a lo de detrás.
        let mut cuts: Vec<(u32, u32)> = Vec::new();
        let mut painted = Vec::new();
        let (mut from, mut seen) = (0, 0);
        for injected in inside {
            let known = match injected.by {
                InjectedBy::Hints => entry.inlay_hints.shown.get(injected.id),
                InjectedBy::Decorations => entry.decoration_texts.get(injected.id),
                InjectedBy::Colors => entry.colors.shown.get(injected.id).map(|sample| &sample.look),
            };
            let Some(it) = known else { continue };
            let at = injected.byte - row.start;
            woven.push_str(&text[from..at]);
            seen += letters(&text[from..at]);
            from = at;
            let start = letters(&woven) + letters(&it.text[..it.label.start]);
            let (fg_argb, bg_argb, style_flags) = match it.ink {
                Ink::Painted { fg_argb, bg_argb, style_flags } => (fg_argb, bg_argb, style_flags),
                Ink::Color(argb) => (if self.active_theme.is_dark { 0xFFEE_EEEE } else { 0xFF00_0000 }, argb, STYLE_SWATCH),
                Ink::Hint(kind) => {
                    let [foreground, background] = match kind {
                        HintKind::Type => ["editorInlayHint.typeForeground", "editorInlayHint.typeBackground"],
                        HintKind::Parameter => ["editorInlayHint.parameterForeground", "editorInlayHint.parameterBackground"],
                        HintKind::Other => ["editorInlayHint.foreground", "editorInlayHint.background"],
                    };
                    (self.theme_color(foreground), self.theme_color(background), 0)
                }
            };
            painted.push(StyledSpan { start_col_utf16: start, end_col_utf16: start + letters(&it.text[it.label.clone()]), fg_argb, bg_argb, style_flags });
            cuts.push((seen, letters(&it.text)));
            woven.push_str(&it.text);
        }
        woven.push_str(&text[from..]);
        for span in spans {
            let mut start = span.start_col_utf16;
            let within = cuts.iter().map(|(at, _)| *at).filter(|at| (span.start_col_utf16 + 1..span.end_col_utf16).contains(at));
            for end in within.chain([span.end_col_utf16]) {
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
