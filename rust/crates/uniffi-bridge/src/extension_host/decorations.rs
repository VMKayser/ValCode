//! Lo que las extensiones pintan sobre el texto: fondos, colores de letra, bordes, y lo que escriben dentro
//! de una línea o detrás.

use std::collections::{BTreeMap, HashMap};
use std::ops::Range;

use core_buffer::encoding::{line_content_char_len, utf16_to_line_byte, Utf16Col};
use core_buffer::{Injected, InjectedBy};
use core_lsp::file_uri_to_path;
use core_syntax::css_color::parse_css_color;
use core_syntax::{ByteStyleSpan, ContributedColor, WorkbenchThemeColors, STYLE_BOLD, STYLE_ITALIC, STYLE_ROUND, STYLE_STRIKETHROUGH, STYLE_SWATCH, STYLE_UNDERLINE};
use serde::Deserialize;
use serde_json::Value;

use super::desk::text_of;
use crate::inside_text::{Ink, InsideText};
use crate::{CellRect, EngineState, OpenDocumentEntry, VisibleLine, VisibleRows};

/// Una nota más larga no cabe en ninguna pantalla.
const MAX_NOTE_CHARS: usize = 400;
/// Más textos dentro de un documento no se leerían, y costaría colocarlos en cada tecla.
const MAX_TEXTS_INSIDE: usize = 10_000;
/// Lo que ocupa una muestra de color, con su margen.
const SWATCH: &str = "  ";
/// Lo que ocupan los tres puntos de un bloque plegado.
const FOLD_MARK_CELLS: u32 = 3;
/// Un icono de 16 píxeles, que es lo normal, en una línea de las de VS Code.
const NATURAL_ICON: f32 = 16.0 / 19.0;

/// Un tramo pintado de una fila de la pantalla.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DecorationDto {
    pub rect: CellRect,
    /// Va de lado a lado del editor, y no solo bajo el texto.
    pub is_whole_line: bool,
    pub background_argb: u32,
    pub border_argb: u32,
    /// Qué lados lleva: 1 arriba, 2 derecha, 4 abajo, 8 izquierda.
    pub border_sides: u8,
}

/// Un dibujo junto al número de una línea.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct GutterIconDto {
    pub row: u32,
    /// Un archivo que solo está en Termux.
    pub path: String,
    /// Cuánto ocupa del alto de la línea, de 0 a 1.
    pub scale: f32,
}

/// Un texto que se enseña detrás de una línea sin ser parte de ella.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LineNoteDto {
    pub row: u32,
    pub cell: u32,
    pub text: String,
    pub fg_argb: u32,
    pub background_argb: u32,
    pub style_flags: u8,
}

/// Cómo se ve algo, con las palabras de CSS. Lo que no se dice no cambia.
#[derive(Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Look {
    background: Option<String>,
    foreground: Option<String>,
    border: Option<String>,
    border_color: Option<String>,
    border_width: Option<String>,
    text_decoration: Option<String>,
    font_style: Option<String>,
    font_weight: Option<String>,
    opacity: Option<String>,
    /// Lo que se escribe detrás, y a qué distancia.
    text: Option<String>,
    margin: Option<String>,
    after: Option<Box<Look>>,
    before: Option<Box<Look>>,
    border_radius: Option<String>,
    /// El archivo del dibujo del margen, y su tamaño.
    icon: Option<String>,
    icon_size: Option<String>,
    /// Su color en la barra de desplazamiento.
    ruler_color: Option<String>,
}

impl Look {
    /// Con lo que `over` diga por encima.
    fn with(&self, over: &Look) -> Look {
        let pick = |over: &Option<String>, own: &Option<String>| over.as_ref().or(own.as_ref()).cloned();
        let both = |over: &Option<Box<Look>>, own: &Option<Box<Look>>| match (own, over) {
            (Some(own), Some(over)) => Some(Box::new(own.with(over))),
            (own, over) => over.as_ref().or(own.as_ref()).cloned(),
        };
        Look {
            background: pick(&over.background, &self.background),
            foreground: pick(&over.foreground, &self.foreground),
            border: pick(&over.border, &self.border),
            border_color: pick(&over.border_color, &self.border_color),
            border_width: pick(&over.border_width, &self.border_width),
            text_decoration: pick(&over.text_decoration, &self.text_decoration),
            font_style: pick(&over.font_style, &self.font_style),
            font_weight: pick(&over.font_weight, &self.font_weight),
            opacity: pick(&over.opacity, &self.opacity),
            text: pick(&over.text, &self.text),
            margin: pick(&over.margin, &self.margin),
            icon: pick(&over.icon, &self.icon),
            icon_size: pick(&over.icon_size, &self.icon_size),
            ruler_color: pick(&over.ruler_color, &self.ruler_color),
            border_radius: pick(&over.border_radius, &self.border_radius),
            after: both(&over.after, &self.after),
            before: both(&over.before, &self.before),
        }
    }

    fn style_flags(&self) -> u8 {
        // Tras un «;» se cuelan otras propiedades de CSS.
        let says = |text: &Option<String>, word: &str| text.as_ref().is_some_and(|text| text.split(';').next().is_some_and(|text| text.contains(word)));
        let is_heavy = |weight: &String| weight.trim().parse().is_ok_and(|weight: u32| weight >= 600);
        let flags = [
            (says(&self.font_weight, "bold") || self.font_weight.as_ref().is_some_and(is_heavy), STYLE_BOLD),
            (says(&self.font_style, "italic") || says(&self.font_style, "oblique"), STYLE_ITALIC),
            (says(&self.text_decoration, "underline"), STYLE_UNDERLINE),
            (says(&self.text_decoration, "line-through"), STYLE_STRIKETHROUGH),
        ];
        flags.into_iter().filter(|(is_on, _)| *is_on).fold(0, |all, (_, flag)| all | flag)
    }

    /// El color del borde y sus lados.
    fn border(&self, colors: &Colors) -> (u32, u8) {
        let border = self.border.as_deref().unwrap_or_default().trim();
        if border.contains("none") || (border.is_empty() && self.border_width.is_none()) {
            return (0, 0);
        }
        // «1px solid rgba(1, 2, 3)»: lo que queda tras el grosor y el trazo es el color.
        let is_size = |word: &str| word.starts_with(|c: char| c.is_ascii_digit());
        let is_stroke = |word: &str| matches!(word, "solid" | "dashed" | "dotted" | "double" | "inset" | "outset" | "groove" | "ridge");
        let mut rest = border;
        while let Some(word) = rest.split_whitespace().next().filter(|word| is_size(word) || is_stroke(word)) {
            rest = rest[word.len()..].trim_start();
        }
        let color = self.border_color.as_deref().or((!rest.is_empty()).then_some(rest)).or(self.foreground.as_deref());
        let widths: Vec<bool> = self.border_width.iter().flat_map(|widths| widths.split_whitespace()).map(|width| !width.starts_with('0')).collect();
        // En el orden de CSS: arriba, derecha, abajo, izquierda. Lo que falta vale como su lado opuesto.
        let has_side = |side: usize| match (widths.get(side), side) {
            (Some(is_on), _) => *is_on,
            (None, 0) => true,
            (None, 3) => widths.get(1).or(widths.first()).copied().unwrap_or(true),
            (None, _) => widths.first().copied().unwrap_or(true),
        };
        let sides = (0..4).filter(|side| has_side(*side)).fold(0, |all, side| all | 1 << side);
        (color.and_then(|color| colors.find(color)).unwrap_or(colors.theme.editor_fg), sides)
    }

    fn paint(&self, colors: &Colors) -> Paint {
        let color = |name: &Option<String>| name.as_deref().and_then(|name| colors.find(name));
        let (border_argb, border_sides) = self.border(colors);
        let note = |look: &Look| {
            let text = look.text.as_deref()?;
            let background_argb = color(&look.background).unwrap_or_default();
            // Un espacio con fondo es una muestra de color, como las de Color Highlight.
            let is_swatch = text.trim().is_empty() && background_argb >> 24 != 0;
            if is_swatch {
                let is_round = look.border_radius.as_deref().is_some_and(|radius| radius.contains('%'));
                let style_flags = STYLE_SWATCH | if is_round { STYLE_ROUND } else { 0 };
                return Some(Note { text: SWATCH.into(), gap: 0, gap_after: 0, fg_argb: 0, background_argb, style_flags });
            }
            let margin = look.margin.as_deref().unwrap_or_default();
            (!text.trim().is_empty()).then(|| Note {
                text: text.chars().map(|c| if c.is_control() { ' ' } else { c }).take(MAX_NOTE_CHARS).collect(),
                gap: left_margin(margin),
                gap_after: right_margin(margin),
                fg_argb: color(&look.foreground).unwrap_or(colors.theme.editor_fg),
                background_argb,
                style_flags: look.style_flags(),
            })
        };
        Paint {
            background_argb: color(&self.background).unwrap_or_default(),
            border_argb,
            border_sides,
            foreground: color(&self.foreground),
            opacity: self.opacity.as_deref().and_then(|opacity| opacity.trim().parse().ok()).unwrap_or(1.0f32).clamp(0.0, 1.0),
            style_flags: self.style_flags(),
            before: self.before.as_deref().and_then(note),
            after: self.after.as_deref().and_then(note),
            icon: self.icon.clone().map(|path| (path, self.icon_size.as_deref().map_or(NATURAL_ICON, icon_scale))),
        }
    }
}

/// Un aspecto con los colores del tema actual ya resueltos.
struct Paint {
    background_argb: u32,
    border_argb: u32,
    border_sides: u8,
    foreground: Option<u32>,
    opacity: f32,
    style_flags: u8,
    before: Option<Note>,
    after: Option<Note>,
    /// El archivo y cuánto ocupa.
    icon: Option<(String, f32)>,
}

pub(crate) struct Note {
    pub(crate) text: String,
    /// Las celdas que deja antes y después.
    pub(crate) gap: u32,
    pub(crate) gap_after: u32,
    pub(crate) fg_argb: u32,
    pub(crate) background_argb: u32,
    pub(crate) style_flags: u8,
}

/// Un tipo de decoración, tal como lo describió la extensión, o lo que cambia de él en un sitio.
#[derive(Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct DecorationStyle {
    #[serde(flatten)]
    common: Look,
    dark: Look,
    light: Look,
    whole_line: bool,
    /// En qué carriles de la barra va; 0 es el del centro.
    ruler_lane: u8,
    /// Qué pasa al escribir pegado a un extremo: 0 entra por los dos, 1 por ninguno, 2 solo por el
    /// principio y 3 solo por el final.
    range_behavior: u8,
}

impl DecorationStyle {
    fn has_texts(&self) -> bool {
        [&self.common, &self.dark, &self.light].iter().any(|look| look.before.is_some() || look.after.is_some())
    }

    fn look(&self, is_dark: bool) -> Look {
        self.common.with(if is_dark { &self.dark } else { &self.light })
    }
}

/// Dónde va una decoración, en bytes del documento.
struct Mark {
    range: Range<usize>,
    grows_at_start: bool,
    grows_at_end: bool,
    /// Lo que cambia en este sitio, casi siempre el texto de la nota.
    own: Option<DecorationStyle>,
}

/// Las de un documento, por el orden en que se crearon sus tipos: las últimas van encima.
#[derive(Default)]
pub(crate) struct Decorations(BTreeMap<u64, Marks>);

/// Las de un tipo.
struct Marks {
    places: Vec<Mark>,
    /// Alguna escribe algo.
    have_texts: bool,
}

impl Decorations {
    /// Las lleva con el texto.
    pub(crate) fn follow_edit(&mut self, start: usize, old_end: usize, new_end: usize) {
        let moved = |at: usize| if at >= old_end { at - old_end + new_end } else { at.min(new_end) };
        for mark in self.0.values_mut().flat_map(|marks| &mut marks.places) {
            let Range { start: from, end: to } = mark.range;
            let from = if from > start || (from == old_end && !mark.grows_at_start) { moved(from) } else { from };
            let to = if to > start || (to == start && mark.grows_at_end) { moved(to) } else { to };
            mark.range = from..to.max(from);
        }
    }
}

/// Lo que han mandado pintar y aún no se ha recogido.
#[derive(Default)]
pub(super) struct PaintOrders {
    /// En orden; sin aspecto, se ha quitado.
    styles: Vec<(u64, Option<DecorationStyle>)>,
    /// Solo cuenta lo último de cada tipo en cada archivo.
    marks: HashMap<(String, u64), Placed>,
}

struct Placed {
    /// Línea y columna del principio, y línea y columna del final.
    ranges: Vec<[u32; 4]>,
    own: HashMap<usize, DecorationStyle>,
}

impl PaintOrders {
    pub(super) fn is_empty(&self) -> bool {
        self.styles.is_empty() && self.marks.is_empty()
    }

    pub(super) fn describe(&mut self, params: &Value) {
        let style = params.get("options").map(|options| DecorationStyle::deserialize(options).unwrap_or_default());
        self.styles.push((key_of(params), style));
    }

    pub(super) fn place(&mut self, params: &Value) {
        // Una sola lista de números, de cuatro en cuatro: puede haber miles.
        let numbers = params.get("ranges").and_then(Value::as_array).into_iter().flatten().map(|n| n.as_u64().unwrap_or_default() as u32);
        let numbers: Vec<u32> = numbers.collect();
        let own = params.get("own").and_then(Value::as_object).into_iter().flatten();
        let own = own.filter_map(|(index, style)| Some((index.parse().ok()?, DecorationStyle::deserialize(style).ok()?)));
        let placed = Placed { ranges: numbers.chunks_exact(4).map(|at| [at[0], at[1], at[2], at[3]]).collect(), own: own.collect() };
        self.marks.insert((file_uri_to_path(&text_of(params, "uri")), key_of(params)), placed);
    }
}

fn key_of(params: &Value) -> u64 {
    params.get("type").and_then(Value::as_u64).unwrap_or_default()
}

/// Los colores del tema y los que añaden las extensiones.
pub(super) struct Colors<'a> {
    pub(super) theme: &'a WorkbenchThemeColors,
    pub(super) contributed: &'a HashMap<String, ContributedColor>,
}

impl Colors<'_> {
    /// Un color escrito a mano o el nombre de uno.
    pub(super) fn find(&self, name: &str) -> Option<u32> {
        let mut name = name;
        // El de fábrica de una extensión puede ser a su vez otro nombre.
        for _ in 0..4 {
            if let Some(color) = self.theme.by_name.get(name).copied().or_else(|| parse_css_color(name)) {
                return Some(color);
            }
            let color = self.contributed.get(name)?;
            name = match (self.theme.is_high_contrast, self.theme.is_dark) {
                (false, true) => &color.dark,
                (false, false) => &color.light,
                (true, true) => &color.contrast_dark,
                (true, false) => &color.contrast_light,
            };
        }
        None
    }
}

/// Un cambio en la letra de unos bytes de una línea.
pub(crate) struct Tint {
    range: Range<usize>,
    foreground: Option<u32>,
    opacity: f32,
    style_flags: u8,
}

/// Lo que hay que pintar en las líneas a la vista.
#[derive(Default)]
pub(crate) struct Painting {
    pub(crate) rects: Vec<DecorationDto>,
    pub(crate) notes: Vec<LineNoteDto>,
    pub(crate) icons: Vec<GutterIconDto>,
    /// Hay iconos en el documento, estén o no en estas líneas: el margen no cambia de ancho al desplazarse.
    pub(crate) has_icons: bool,
    pub(crate) tints: HashMap<usize, Vec<Tint>>,
}

impl EngineState {
    /// Pone en cada documento abierto lo que se ha pedido pintar.
    pub(super) fn obey(&mut self, orders: PaintOrders) {
        for (key, style) in orders.styles {
            if let Some(style) = style {
                self.decoration_styles.insert(key, style);
                continue;
            }
            self.decoration_styles.remove(&key);
            for entry in self.docs.values_mut() {
                entry.marks_stamp += u64::from(entry.decorations.0.remove(&key).is_some());
            }
        }
        for ((path, key), placed) in orders.marks {
            let Some(id) = self.doc_at(&path) else { continue };
            let Some(entry) = self.docs.get_mut(&id) else { continue };
            entry.marks_stamp += 1;
            match self.decoration_styles.get(&key).filter(|_| !placed.ranges.is_empty()) {
                Some(style) => {
                    let have_texts = style.has_texts() || placed.own.values().any(DecorationStyle::has_texts);
                    let places = marks_of(placed, style.range_behavior, entry.doc.rope());
                    entry.decorations.0.insert(key, Marks { places, have_texts });
                }
                None => drop(entry.decorations.0.remove(&key)),
            }
        }
        let ids: Vec<u64> = self.docs.keys().copied().collect();
        ids.into_iter().for_each(|id| self.settle_decoration_texts(id));
    }

    /// Ya no hay quien las cambie ni las quite.
    pub(super) fn forget_decorations(&mut self) {
        self.decoration_styles.clear();
        for entry in self.docs.values_mut() {
            entry.decorations.0.clear();
            entry.marks_stamp += 1;
        }
    }

    /// Pone dentro de las líneas lo que las decoraciones escriben en ellas, si cambió algo. Lo de detrás del
    /// todo no las parte ni las empuja: eso son notas.
    pub(crate) fn settle_decoration_texts(&mut self, doc_id: u64) {
        let Some(entry) = self.docs.get(&doc_id) else { return };
        let now = Some((entry.doc.text_revision(), entry.marks_stamp, self.theme_stamp));
        if entry.settled_texts == now {
            return;
        }
        let texts = self.texts_inside(entry);
        let Some(entry) = self.docs.get_mut(&doc_id) else { return };
        entry.settled_texts = now;
        if texts.is_empty() && entry.decoration_texts.is_empty() {
            return;
        }
        let place = |(id, (byte, is_after_word, text)): (usize, &(usize, bool, InsideText))| Injected { byte: *byte, cells: text.cells(), by: InjectedBy::Decorations, id, is_after_word: *is_after_word };
        entry.doc.set_injected(InjectedBy::Decorations, texts.iter().enumerate().map(place).collect());
        entry.decoration_texts = texts.into_iter().map(|(_, _, text)| text).collect();
    }

    /// Dónde va cada uno, y si es de lo que tiene delante.
    fn texts_inside(&self, entry: &OpenDocumentEntry) -> Vec<(usize, bool, InsideText)> {
        let colors = Colors { theme: &self.active_theme, contributed: &self.extension_colors };
        let mut texts = Vec::new();
        for (key, marks) in entry.decorations.0.iter().filter(|(_, marks)| marks.have_texts) {
            let Some(style) = self.decoration_styles.get(key) else { continue };
            let look = style.look(colors.theme.is_dark);
            let common = look.paint(&colors);
            for mark in &marks.places {
                let own = mark.own.as_ref().map(|own| look.with(&own.look(colors.theme.is_dark)).paint(&colors));
                let paint = own.as_ref().unwrap_or(&common);
                if let Some(before) = &paint.before {
                    texts.push((mark.range.start, false, before.inside()));
                }
                if let Some(after) = paint.after.as_ref().filter(|_| !is_behind_line(entry.doc.rope(), mark.range.end, style.whole_line)) {
                    texts.push((mark.range.end, true, after.inside()));
                }
                if texts.len() >= MAX_TEXTS_INSIDE {
                    return texts;
                }
            }
        }
        texts
    }

    /// Lo que hay en `bytes`, que son los de las líneas a la vista.
    pub(crate) fn painting(&self, entry: &OpenDocumentEntry, visible: &VisibleRows, bytes: Range<usize>) -> Painting {
        let mut painting = Painting::default();
        self.paint_conflicts(entry, visible, &mut painting);
        let colors = Colors { theme: &self.active_theme, contributed: &self.extension_colors };
        for (key, marks) in &entry.decorations.0 {
            let Some(style) = self.decoration_styles.get(key) else { continue };
            let look = style.look(colors.theme.is_dark);
            let common = look.paint(&colors);
            painting.has_icons |= common.icon.is_some();
            for mark in marks.places.iter().filter(|mark| mark.range.start <= bytes.end && mark.range.end >= bytes.start) {
                let own = mark.own.as_ref().map(|own| look.with(&own.look(colors.theme.is_dark)).paint(&colors));
                painting.add(entry, visible, mark.range.clone(), style.whole_line, own.as_ref().unwrap_or(&common));
            }
        }
        painting
    }

    /// Lo que las extensiones marcan en la barra de desplazamiento: carriles, color y líneas.
    pub(crate) fn ruler_decorations(&self, entry: &OpenDocumentEntry) -> Vec<(u8, u32, Vec<Range<usize>>)> {
        let colors = Colors { theme: &self.active_theme, contributed: &self.extension_colors };
        let rope = entry.doc.rope();
        let of_style = |(key, marks): (&u64, &Marks)| {
            let style = self.decoration_styles.get(key)?;
            let color = colors.find(style.look(colors.theme.is_dark).ruler_color.as_deref()?)?;
            let lanes = if (1..=7).contains(&style.ruler_lane) { style.ruler_lane } else { 2 };
            let lines = marks.places.iter().map(|mark| rope.byte_to_line(mark.range.start)..rope.byte_to_line(mark.range.end) + 1);
            Some((lanes, color, lines.collect()))
        };
        entry.decorations.0.iter().filter_map(of_style).collect()
    }
}

impl Painting {
    fn add(&mut self, entry: &OpenDocumentEntry, visible: &VisibleRows, range: Range<usize>, is_whole_line: bool, paint: &Paint) {
        let (first_line, first_byte) = entry.doc.byte_to_line_col(range.start);
        let (last_line, last_byte) = entry.doc.byte_to_line_col(range.end);
        let has_box = paint.background_argb >> 24 != 0 || paint.border_sides != 0;
        let has_tint = paint.foreground.is_some() || paint.opacity < 1.0 || paint.style_flags != 0;
        let from = visible.lines.partition_point(|vl| vl.line < first_line);
        for vl in visible.lines[from..].iter().take_while(|vl| vl.line <= last_line) {
            let start = if vl.line == first_line && !is_whole_line { first_byte } else { 0 };
            let end = if vl.line == last_line && !is_whole_line { last_byte.min(vl.content_len) } else { vl.content_len };
            if has_box {
                let mut rects = Vec::new();
                if is_whole_line {
                    rects.extend(vl.shown.clone().map(|row| CellRect { row: vl.first_row + row as u32, start_cell: 0, end_cell: 0 }));
                } else {
                    visible.push_rects(vl, start..end, &mut rects);
                }
                let (background_argb, border_argb, border_sides) = (paint.background_argb, paint.border_argb, paint.border_sides);
                self.rects.extend(rects.into_iter().map(|rect| DecorationDto { rect, is_whole_line, background_argb, border_argb, border_sides }));
            }
            if let Some((path, scale)) = paint.icon.as_ref().filter(|_| vl.shown.contains(&0)) {
                // Solo cabe uno: el último que se puso.
                self.icons.retain(|icon| icon.row != vl.first_row);
                self.icons.push(GutterIconDto { row: vl.first_row, path: path.clone(), scale: *scale });
            }
            if has_tint && start < end {
                let tint = Tint { range: start..end, foreground: paint.foreground, opacity: paint.opacity, style_flags: paint.style_flags };
                self.tints.entry(vl.line).or_default().push(tint);
            }
        }
        if let (Some(note), Some(vl)) = (&paint.after, visible.line(last_line)) {
            let row = vl.rows.starts.len() - 1;
            if vl.shown.contains(&row) && is_behind_line(entry.doc.rope(), range.end, is_whole_line) {
                self.write(entry, visible, vl, row, note);
            }
        }
    }

    /// Detrás de lo que ya haya en esa fila.
    pub(crate) fn write(&mut self, entry: &OpenDocumentEntry, visible: &VisibleRows, vl: &VisibleLine, row: usize, note: &Note) {
        let shown_row = vl.first_row + row as u32;
        let end_of_text = || {
            let fold_mark = if entry.doc.is_folded(vl.line as u32) { FOLD_MARK_CELLS } else { 0 };
            visible.layout.cell_of_text(vl.line, &vl.rows, row, vl.content_len) + fold_mark
        };
        let end = self.notes.iter().rev().find(|other| other.row == shown_row).map_or_else(end_of_text, LineNoteDto::end_cell);
        self.notes.push(LineNoteDto {
            row: shown_row,
            cell: end + note.gap,
            text: note.text.clone(),
            fg_argb: note.fg_argb,
            background_argb: note.background_argb,
            style_flags: note.style_flags,
        });
    }
}

/// Lo que se escribe después de `byte` va detrás de la línea, y no en medio.
fn is_behind_line(rope: &ropey::Rope, byte: usize, is_whole_line: bool) -> bool {
    is_whole_line || rope.chars_at(rope.byte_to_char(byte)).take_while(|c| *c != '\n').all(char::is_whitespace)
}

impl Note {
    fn inside(&self) -> InsideText {
        let ink = Ink::Painted { fg_argb: self.fg_argb, bg_argb: self.background_argb, style_flags: self.style_flags };
        InsideText::new(&self.text, (self.gap as usize, self.gap_after as usize), ink)
    }
}

impl LineNoteDto {
    pub(crate) fn end_cell(&self) -> u32 {
        self.cell + self.text.chars().count() as u32
    }
}

fn marks_of(placed: Placed, range_behavior: u8, rope: &ropey::Rope) -> Vec<Mark> {
    let byte = |line: u32, col: u32| {
        if line as usize >= rope.len_lines() {
            return rope.len_bytes();
        }
        let slice = rope.line(line as usize);
        let content = slice.char_to_byte(line_content_char_len(slice));
        rope.line_to_byte(line as usize) + utf16_to_line_byte(slice, Utf16Col(col)).map_or(content, |byte| byte.min(content))
    };
    let Placed { ranges, mut own } = placed;
    let mark = |(index, [line, col, end_line, end_col]): (usize, [u32; 4])| {
        let start = byte(line, col);
        Mark {
            range: start..byte(end_line, end_col).max(start),
            grows_at_start: matches!(range_behavior, 0 | 2),
            grows_at_end: matches!(range_behavior, 0 | 3),
            own: own.remove(&index),
        }
    };
    ranges.into_iter().enumerate().map(mark).collect()
}

/// Lo que ocupa un icono con este `background-size` de CSS.
fn icon_scale(size: &str) -> f32 {
    let size = size.trim();
    let part = |unit: &str, whole: f32| Some(size.strip_suffix(unit)?.parse::<f32>().ok()? / whole);
    match size {
        "contain" | "cover" => 1.0,
        _ => part("%", 100.0).or_else(|| part("px", 19.0)).map_or(NATURAL_ICON, |scale| scale.clamp(0.1, 1.0)),
    }
}

/// Las celdas que deja a la izquierda un `margin` de CSS.
fn left_margin(margin: &str) -> u32 {
    // Arriba, derecha, abajo, izquierda; si falta, vale la de la derecha.
    margin_at(margin, &[3, 1, 0])
}

fn right_margin(margin: &str) -> u32 {
    margin_at(margin, &[1, 0])
}

/// La primera que haya de esas.
fn margin_at(margin: &str, places: &[usize]) -> u32 {
    let sizes: Vec<&str> = margin.split_whitespace().collect();
    let Some(size) = places.iter().find_map(|place| sizes.get(*place)) else { return 0 };
    let unit_at = size.find(|c: char| c.is_ascii_alphabetic()).unwrap_or(size.len());
    let (number, unit) = size.split_at(unit_at);
    let cells = match unit {
        "em" | "rem" => 1.8,
        "px" => 0.12,
        _ => 1.0,
    };
    number.parse::<f32>().map_or(0, |number| (number * cells).round().clamp(0.0, 40.0) as u32)
}

/// `spans` con cada cambio por encima. Donde no había color, el de siempre.
pub(crate) fn tinted(spans: Vec<ByteStyleSpan>, tints: &[Tint], fg_argb: u32) -> Vec<ByteStyleSpan> {
    tints.iter().fold(spans, |spans, tint| {
        let Range { start, end } = tint.range;
        let painted = |start_byte: usize, end_byte: usize, span: ByteStyleSpan| {
            let color = tint.foreground.unwrap_or(span.fg_argb);
            let alpha = ((color >> 24) as f32 * tint.opacity).round() as u32;
            ByteStyleSpan { start_byte, end_byte, fg_argb: alpha << 24 | color & 0xFF_FFFF, style_flags: span.style_flags | tint.style_flags }
        };
        let plain = ByteStyleSpan { start_byte: start, end_byte: end, fg_argb, style_flags: 0 };
        let mut out = Vec::with_capacity(spans.len() + 2);
        let mut done = start;
        for span in spans {
            if span.start_byte < start {
                out.push(ByteStyleSpan { end_byte: span.end_byte.min(start), ..span });
            }
            let inside = span.start_byte.max(start)..span.end_byte.min(end);
            if inside.start < inside.end {
                if done < inside.start {
                    out.push(painted(done, inside.start, plain));
                }
                done = inside.end;
                out.push(painted(inside.start, inside.end, span));
            }
            if span.end_byte > end {
                if done < end {
                    out.push(painted(done, end, plain));
                    done = end;
                }
                out.push(ByteStyleSpan { start_byte: span.start_byte.max(end), ..span });
            }
        }
        if done < end {
            out.push(painted(done, end, plain));
        }
        out
    })
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::{EditorAction, ValCodeEngine, ViewportFrame, ViewportQuery};

    struct Play {
        engine: std::sync::Arc<ValCodeEngine>,
        folder: tempfile::TempDir,
        doc: u64,
    }

    impl Play {
        fn new(text: &str) -> Self {
            let engine = ValCodeEngine::new().unwrap();
            let folder = tempfile::tempdir().unwrap();
            let path = folder.path().join("a.txt");
            std::fs::write(&path, text).unwrap();
            let doc = engine.open_file(path.to_string_lossy().into_owned()).unwrap().doc_id;
            Self { engine, folder, doc }
        }

        /// Un tipo y dónde va, como lo cuenta el anfitrión.
        fn paints(&self, key: u64, options: Value, ranges: Value, own: Value) {
            let uri = core_lsp::path_to_file_uri(&self.folder.path().join("a.txt").to_string_lossy());
            let mut orders = PaintOrders::default();
            orders.describe(&json!({ "type": key, "options": options }));
            orders.place(&json!({ "uri": uri, "type": key, "ranges": ranges, "own": own }));
            self.engine.state.lock().unwrap().obey(orders);
        }

        fn shows(&self) -> ViewportFrame {
            let query = ViewportQuery {
                doc_id: self.doc,
                first_row: 0,
                visible_rows: 20,
                first_visual_col: 0,
                max_visual_cols: 80,
                wrap_cols: 0,
                overview: None,
                find: None,
            };
            self.engine.get_viewport_frame(query).unwrap()
        }

        /// Fila, principio y final de cada recuadro.
        fn boxes(&self) -> Vec<(u32, u32, u32)> {
            self.shows().decorations.iter().map(|it| (it.rect.row, it.rect.start_cell, it.rect.end_cell)).collect()
        }

        fn types(&self, line: u32, visual_col: u32, text: &str) {
            let click = EditorAction::ClickAt { line, visual_col, extend: false, add_cursor: false, click_count: 1 };
            self.engine.apply_action(self.doc, click).unwrap();
            self.engine.apply_action(self.doc, EditorAction::InsertText { text: text.into(), timestamp_ms: 1 }).unwrap();
        }
    }

    #[test]
    fn backgrounds_borders_and_colors_follow_the_theme() {
        let play = Play::new("uno dos\n\n  tres\n");
        let options = json!({
            "background": "editorError.foreground", "border": "1px solid", "borderColor": "#00ff00", "borderWidth": "0 0 2px 0",
            "foreground": "gold", "fontWeight": "bold", "light": { "background": "rgba(0, 0, 255, 0.5)" }
        });
        play.paints(1, options, json!([0, 4, 2, 4]), json!({}));
        let frame = play.shows();
        // La línea vacía no tiene qué pintar.
        assert_eq!(play.boxes(), [(0, 4, 7), (2, 0, 4)]);
        let first = &frame.decorations[0];
        assert_eq!((first.background_argb, first.border_argb, first.border_sides, first.is_whole_line), (0xFFF1_4C4C, 0xFF00_FF00, 4, false));
        let span = &frame.lines[0].spans[0];
        assert_eq!((span.start_col_utf16, span.end_col_utf16, span.fg_argb, span.style_flags), (4, 7, 0xFFFF_D700, STYLE_BOLD));
        play.engine.set_theme("Light Modern".into()).unwrap();
        assert_eq!(play.shows().decorations[0].background_argb, 0x8000_00FF);

        play.paints(1, json!({ "background": "red", "wholeLine": true }), json!([1, 0, 1, 0]), json!({}));
        assert!(play.shows().decorations[0].is_whole_line && play.boxes() == [(1, 0, 0)]);
        // Señalan un punto de la línea, pero es para toda ella: así escribe Error Lens.
        play.paints(1, json!({ "foreground": "red", "wholeLine": true }), json!([0, 4, 0, 4]), json!({ "0": { "after": { "text": "fallo" } } }));
        let frame = play.shows();
        assert_eq!((frame.line_notes[0].cell, frame.lines[0].spans[0].end_col_utf16), (7, 7));
        play.paints(1, json!({ "background": "red" }), json!([]), json!({}));
        assert!(play.boxes().is_empty());
    }

    #[test]
    fn notes_go_behind_the_line_one_after_another() {
        let play = Play::new("año = 1\nx\n");
        let note = json!({ "after": { "margin": "0 0 0 4ch", "foreground": "#123456", "fontStyle": "italic", "textDecoration": "none;x:underline" } });
        let own = json!({ "0": { "after": { "text": "un\nfallo" } }, "1": { "after": { "text": "dentro" } }, "2": { "dark": { "after": { "text": "otro", "background": "#fff" } } } });
        play.paints(3, note, json!([0, 0, 0, 7, 0, 0, 0, 3, 1, 1, 1, 1]), own);
        play.paints(2, json!({ "after": { "text": "antes" } }), json!([0, 7, 0, 7, 9, 0, 9, 4]), json!({}));
        let frame = play.shows();
        let shown: Vec<_> = frame.line_notes.iter().map(|note| (note.row, note.cell, note.text.as_str(), note.style_flags)).collect();
        assert_eq!(shown, [(0, 17, "antes", 0), (2, 0, "antes", 0), (0, 26, "un fallo", STYLE_ITALIC), (1, 5, "otro", STYLE_ITALIC)]);
        assert_eq!((frame.line_notes[2].fg_argb, frame.line_notes[3].background_argb), (0xFF12_3456, 0xFFFF_FFFF));
        // Se puede llegar hasta el final de la nota.
        assert_eq!(frame.max_line_cols, 34);
        // En medio de una línea, aparta el texto.
        assert_eq!(frame.lines[0].text, "año    dentro = 1");
    }

    #[test]
    fn texts_inside_a_line_make_room_and_move_with_it() {
        let play = Play::new("uno dos tres\nfin\n");
        let name = json!({ "before": { "text": "→", "margin": "0 1ch 0 0", "foreground": "#123456", "background": "#ff0000" }, "after": { "text": "!", "fontWeight": "bold" }, "background": "blue" });
        play.paints(1, name, json!([0, 4, 0, 7]), json!({}));
        let line = |play: &Play| play.shows().lines[0].text.clone();
        let frame = play.shows();
        assert_eq!(line(&play), "uno → dos! tres");
        // El fondo del tramo es solo del tramo.
        assert_eq!(play.boxes(), [(0, 6, 9)]);
        let spans: Vec<_> = frame.lines[0].spans.iter().map(|span| (span.start_col_utf16, span.end_col_utf16, span.fg_argb, span.bg_argb, span.style_flags)).collect();
        assert!(spans.contains(&(4, 5, 0xFF12_3456, 0xFFFF_0000, 0)) && spans.iter().any(|span| (span.0, span.1, span.4) == (9, 10, STYLE_BOLD)), "{spans:?}");

        play.types(0, 7, "s");
        assert_eq!(line(&play), "uno → doss! tres");
        // Al quedar al final, es una nota: no parte la línea.
        play.paints(1, json!({ "after": { "text": "!" } }), json!([0, 9, 0, 13]), json!({}));
        let frame = play.shows();
        assert_eq!((line(&play).as_str(), frame.line_notes[0].cell), ("uno doss tres", 13));
        play.types(0, 13, " más");
        play.paints(1, json!({ "after": { "text": "!" } }), json!([0, 9, 0, 13]), json!({}));
        assert_eq!((line(&play).as_str(), play.shows().line_notes.len()), ("uno doss tres! más", 0));
        play.paints(1, json!({}), json!([]), json!({}));
        assert_eq!(line(&play), "uno doss tres más");
    }

    #[test]
    fn a_blank_with_a_background_is_a_color_sample() {
        let play = Play::new("color: red;\n");
        let sample = |color: &str| json!({ "text": " ", "margin": "0.1em 0.2em 0 0.2em", "background": color, "borderRadius": "50%" });
        play.paints(1, json!({ "before": sample("#ff0000"), "light": { "before": sample("#00ff00") } }), json!([0, 7, 0, 10]), json!({}));
        let shown = || {
            let line = play.shows().lines.remove(0);
            let span = line.spans.into_iter().find(|span| span.style_flags & STYLE_SWATCH != 0).unwrap();
            (line.text, span.start_col_utf16, span.end_col_utf16, span.bg_argb, span.style_flags)
        };
        assert_eq!(shown(), ("color:   red;".into(), 7, 9, 0xFFFF_0000, STYLE_SWATCH | STYLE_ROUND));
        play.engine.set_theme("Light Modern".into()).unwrap();
        assert_eq!(shown().3, 0xFF00_FF00);
    }

    #[test]
    fn a_line_has_room_for_one_icon() {
        let play = Play::new("uno\ndos\ntres\n");
        assert!(!play.shows().has_gutter_icons);
        play.paints(1, json!({ "icon": "/x/a.svg", "rangeBehavior": 1, "light": { "icon": "/x/b.svg" } }), json!([0, 0, 1, 2]), json!({}));
        play.paints(2, json!({ "icon": "/x/c.png", "iconSize": "50%" }), json!([1, 0, 1, 0]), json!({}));
        let icons = || play.shows().gutter_icons.into_iter().map(|icon| (icon.row, icon.path, icon.scale)).collect::<Vec<_>>();
        assert_eq!(icons(), [(0, "/x/a.svg".to_owned(), NATURAL_ICON), (1, "/x/c.png".to_owned(), 0.5)]);
        play.engine.set_theme("Light Modern".into()).unwrap();
        assert_eq!(icons()[0].1, "/x/b.svg");
        play.types(0, 0, "\n");
        assert_eq!(icons()[0].0, 1);
        assert!(play.shows().has_gutter_icons);
        play.paints(1, json!({ "icon": "/x/a.svg" }), json!([]), json!({}));
        play.paints(2, json!({}), json!([1, 0, 1, 0]), json!({}));
        assert!(!play.shows().has_gutter_icons && icons().is_empty());
        assert_eq!(["contain", "auto", "8px", "900%"].map(icon_scale), [1.0, NATURAL_ICON, 8.0 / 19.0, 1.0]);
    }

    #[test]
    fn what_they_mark_on_the_scrollbar_has_its_lane_and_color() {
        let play = Play::new(&"x\n".repeat(100));
        play.paints(1, json!({ "rulerColor": "#ff0000", "rulerLane": 4, "light": { "rulerColor": "#0000ff" } }), json!([10, 0, 19, 1]), json!({}));
        play.paints(2, json!({ "rulerColor": "#00ff00", "rulerLane": 0 }), json!([50, 0, 50, 1]), json!({}));
        play.paints(3, json!({ "background": "red" }), json!([70, 0, 70, 1]), json!({}));
        let marks = || {
            let frame = crate::overview::tests::shown(&play.engine, play.doc, 0, crate::overview::tests::whole_overview(1000));
            let of_cursor = |mark: &crate::overview::OverviewMarkDto| mark.lanes == 7;
            frame.overview.unwrap().marks.unwrap().into_iter().filter(|mark| !of_cursor(mark)).map(|mark| (mark.lanes, mark.argb)).collect::<Vec<_>>()
        };
        assert_eq!(marks(), [(4, 0xFFFF_0000), (2, 0xFF00_FF00)]);
        play.engine.set_theme("Light Modern".into()).unwrap();
        assert_eq!(marks()[0], (4, 0xFF00_00FF));
        play.paints(1, json!({}), json!([]), json!({}));
        assert_eq!(marks().len(), 1);
    }

    #[test]
    fn decorations_move_with_the_text() {
        let play = Play::new("uno dos\ntres\n");
        for behavior in 0..4 {
            play.paints(behavior, json!({ "background": "red", "rangeBehavior": behavior }), json!([0, 4, 0, 7]), json!({}));
        }
        play.types(0, 7, "!");
        play.types(0, 4, "¡");
        assert_eq!(play.boxes(), [(0, 4, 9), (0, 5, 8), (0, 4, 8), (0, 5, 9)]);
        play.types(0, 0, "á\n");
        assert_eq!(play.boxes()[1], (1, 5, 8));

        play.engine.apply_action(play.doc, EditorAction::SelectAll).unwrap();
        play.types(0, 0, "ñ");
        play.engine.apply_action(play.doc, EditorAction::SelectAll).unwrap();
        play.engine.apply_action(play.doc, EditorAction::InsertText { text: "ñ".into(), timestamp_ms: 2 }).unwrap();
        assert!(play.boxes().iter().all(|(row, start, end)| (*row, *start) == (0, 0) && *end <= 1));

        let mut orders = PaintOrders::default();
        (0..4).for_each(|key| orders.describe(&json!({ "type": key })));
        play.engine.state.lock().unwrap().obey(orders);
        assert!(play.boxes().is_empty());
    }

    #[test]
    fn a_tint_paints_over_the_syntax_and_between_it() {
        let span = |start_byte, end_byte, fg_argb| ByteStyleSpan { start_byte, end_byte, fg_argb, style_flags: 0 };
        let tint = |range, foreground, opacity| Tint { range, foreground, opacity, style_flags: 0 };
        let spans = vec![span(0, 3, 0xFF00_0001), span(5, 9, 0xFF00_0002)];
        let shown = |tints: &[Tint]| tinted(spans.clone(), tints, 0xFF00_0009).iter().map(|s| (s.start_byte, s.end_byte, s.fg_argb)).collect::<Vec<_>>();
        assert_eq!(
            shown(&[tint(2..7, None, 0.5)]),
            [(0, 2, 0xFF00_0001), (2, 3, 0x8000_0001), (3, 5, 0x8000_0009), (5, 7, 0x8000_0002), (7, 9, 0xFF00_0002)]
        );
        assert_eq!(shown(&[tint(3..5, Some(0xFF00_0007), 1.0), tint(8..12, Some(0xFF00_0008), 1.0)])[1..], [
            (3, 5, 0xFF00_0007),
            (5, 8, 0xFF00_0002),
            (8, 9, 0xFF00_0008),
            (9, 12, 0xFF00_0008)
        ]);
        assert_eq!(tinted(Vec::new(), &[tint(1..2, None, 1.0)], 7).len(), 1);
    }

    #[test]
    fn css_sizes_are_understood() {
        for (margin, cells) in [("0 0 0 4ch", 4), ("3em", 5), ("0 0 0 16px", 2), ("1ch 2ch", 2), ("", 0), ("auto", 0), ("0 0 0 9999ch", 40)] {
            assert_eq!(left_margin(margin), cells, "{margin}");
        }
        assert_eq!(["0 0 0 4ch", "0 2ch 0 0", "3ch"].map(right_margin), [0, 2, 3]);
        let play = Play::new("");
        let state = play.engine.state.lock().unwrap();
        let colors = Colors { theme: &state.active_theme, contributed: &state.extension_colors };
        let sides = |border: &str, width: Option<&str>| Look { border: Some(border.into()), border_width: width.map(str::to_owned), ..Look::default() }.border(&colors);
        assert_eq!(sides("1px solid rgba(255, 0, 0, 0.5)", None), (0x80FF_0000, 15));
        assert_eq!(sides("solid", Some("0 1px")).1, 10);
        assert_eq!(sides("none", None), (0, 0));
    }
}
