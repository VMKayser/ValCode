//! VS Code theme schema parser (`colors` + `tokenColors`) and scope style resolver.

use crate::semantic::SemanticColors;
use crate::{bundled, contrast, SyntaxError};
use core_l10n::t;
use serde::Deserialize;
use std::cell::RefCell;
use std::collections::HashMap;
use std::fs;
use std::path::Path;
use std::sync::Arc;

pub const STYLE_BOLD: u8 = 1 << 0;
pub const STYLE_ITALIC: u8 = 1 << 1;
pub const STYLE_UNDERLINE: u8 = 1 << 2;
pub const STYLE_STRIKETHROUGH: u8 = 1 << 3;
/// No es letra, sino un cuadro del color del fondo, o un círculo.
pub const STYLE_SWATCH: u8 = 1 << 4;
pub const STYLE_ROUND: u8 = 1 << 5;

#[derive(Deserialize)]
#[serde(untagged)]
enum ScopeSelector {
    Single(String),
    Multiple(Vec<String>),
}

#[derive(Deserialize)]
struct RawTokenSettings {
    foreground: Option<String>,
    #[serde(rename = "fontStyle")]
    font_style: Option<String>,
}

#[derive(Deserialize)]
struct RawTokenColor {
    scope: Option<ScopeSelector>,
    settings: Option<RawTokenSettings>,
}

#[derive(Default, Deserialize)]
struct RawVsCodeTheme {
    name: Option<String>,
    include: Option<String>,
    #[serde(rename = "type")]
    theme_type: Option<String>,
    #[serde(default)]
    colors: HashMap<String, Option<String>>,
    #[serde(rename = "tokenColors", default, deserialize_with = "token_colors")]
    token_colors: Vec<RawTokenColor>,
    #[serde(rename = "semanticHighlighting")]
    semantic_highlighting: Option<bool>,
    #[serde(rename = "semanticTokenColors", default)]
    semantic_token_colors: serde_json::Map<String, serde_json::Value>,
}

/// `tokenColors` también puede ser la ruta de un `.tmTheme`: sin él, el tema vale igual para el resto.
fn token_colors<'de, D: serde::Deserializer<'de>>(deserializer: D) -> Result<Vec<RawTokenColor>, D::Error> {
    #[derive(Deserialize)]
    #[serde(untagged)]
    enum Source {
        Rules(Vec<RawTokenColor>),
        Other(serde::de::IgnoredAny),
    }
    Ok(match Source::deserialize(deserializer)? {
        Source::Rules(rules) => rules,
        Source::Other(_) => Vec::new(),
    })
}

/// Los colores básicos de la terminal si el tema no los define: nombre, tema oscuro y tema claro.
const ANSI_COLORS: [(&str, u32, u32); 16] = [
    ("Black", 0xFF00_0000, 0xFF00_0000),
    ("Red", 0xFFCD_3131, 0xFFCD_3131),
    ("Green", 0xFF0D_BC79, 0xFF10_7C10),
    ("Yellow", 0xFFE5_E510, 0xFF94_9800),
    ("Blue", 0xFF24_72C8, 0xFF04_51A5),
    ("Magenta", 0xFFBC_3FBC, 0xFFBC_05BC),
    ("Cyan", 0xFF11_A8CD, 0xFF05_98BC),
    ("White", 0xFFE5_E5E5, 0xFF55_5555),
    ("BrightBlack", 0xFF66_6666, 0xFF66_6666),
    ("BrightRed", 0xFFF1_4C4C, 0xFFF1_4C4C),
    ("BrightGreen", 0xFF23_D18B, 0xFF14_CE14),
    ("BrightYellow", 0xFFF5_F543, 0xFFB5_BA00),
    ("BrightBlue", 0xFF3B_8EEA, 0xFF3B_8EEA),
    ("BrightMagenta", 0xFFD6_70D6, 0xFFD6_70D6),
    ("BrightCyan", 0xFF29_B8DB, 0xFF29_B8DB),
    ("BrightWhite", 0xFFE5_E5E5, 0xFFA5_A5A5),
];

/// Un `include` puede llevar a otro; más allá de esto es un ciclo.
const MAX_INCLUDES: usize = 8;

/// Compiled TextMate scope rule ready for O(n) prefix matching.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TokenRule {
    pub scope_prefix: String,
    /// Los ámbitos que deben rodear a `scope_prefix`, el más cercano primero.
    pub parents: Vec<String>,
    pub fg_argb: Option<u32>,
    /// `None` si la regla no habla del estilo; vacío, si lo quita.
    pub style_flags: Option<u8>,
}

/// Complete Workbench + Editor ARGB (`0xAARRGGBB`) palette and compiled `tokenColors`.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WorkbenchThemeColors {
    pub name: String,
    pub is_dark: bool,
    pub is_high_contrast: bool,
    /// Los bordes de un tema de alto contraste: el de cada parte y el de lo elegido. 0 si no los hay.
    pub contrast_border: u32,
    pub contrast_active_border: u32,
    pub title_bar_bg: u32,
    pub title_bar_fg: u32,
    pub title_bar_border: u32,
    pub activity_bar_bg: u32,
    pub activity_bar_fg: u32,
    pub activity_bar_inactive_fg: u32,
    pub activity_bar_border: u32,
    pub activity_bar_active_border: u32,
    pub activity_bar_badge_bg: u32,
    pub activity_bar_badge_fg: u32,
    pub side_bar_bg: u32,
    pub side_bar_fg: u32,
    pub side_bar_border: u32,
    pub side_bar_title_fg: u32,
    pub editor_bg: u32,
    pub editor_fg: u32,
    pub editor_line_highlight_bg: u32,
    /// 0 si basta con el fondo.
    pub editor_line_highlight_border: u32,
    pub editor_selection_bg: u32,
    /// 0 si lo seleccionado conserva sus colores.
    pub editor_selection_fg: u32,
    pub editor_cursor_fg: u32,
    pub editor_line_number_fg: u32,
    pub editor_line_number_active_fg: u32,
    pub editor_gutter_added_bg: u32,
    pub editor_gutter_modified_bg: u32,
    pub editor_gutter_deleted_bg: u32,
    pub tabs_bg: u32,
    pub tabs_border: u32,
    pub tab_active_bg: u32,
    pub tab_active_fg: u32,
    pub tab_inactive_bg: u32,
    pub tab_inactive_fg: u32,
    pub tab_border: u32,
    pub tab_active_border_top: u32,
    pub breadcrumb_bg: u32,
    pub breadcrumb_fg: u32,
    pub panel_bg: u32,
    pub panel_border: u32,
    pub terminal_bg: u32,
    pub terminal_fg: u32,
    pub terminal_cursor_bg: u32,
    pub terminal_cursor_fg: u32,
    /// Los 16 colores básicos, en su orden.
    pub terminal_ansi: Vec<u32>,
    pub panel_title_active_border: u32,
    pub panel_title_active_fg: u32,
    pub panel_title_inactive_fg: u32,
    pub status_bar_bg: u32,
    pub status_bar_fg: u32,
    pub status_bar_border: u32,
    pub status_bar_remote_bg: u32,
    pub status_bar_remote_fg: u32,
    pub list_hover_bg: u32,
    pub list_active_selection_bg: u32,
    pub list_active_selection_fg: u32,
    pub list_inactive_selection_bg: u32,
    pub tree_indent_guide_fg: u32,
    pub input_bg: u32,
    pub input_fg: u32,
    pub input_border: u32,
    pub focus_border: u32,
    pub error_fg: u32,
    pub warning_fg: u32,
    pub git_added_fg: u32,
    pub git_modified_fg: u32,
    pub git_deleted_fg: u32,
    pub git_untracked_fg: u32,
    pub git_ignored_fg: u32,
    pub diff_inserted_line_bg: u32,
    pub diff_removed_line_bg: u32,
    pub diff_inserted_text_bg: u32,
    pub diff_removed_text_bg: u32,
    pub diff_diagonal_fill: u32,
    pub quick_input_bg: u32,
    pub list_highlight_fg: u32,
    pub text_link_fg: u32,
    pub widget_border: u32,
    /// Los colores de los paréntesis, del nivel de fuera al de dentro y vuelta a empezar.
    pub bracket_colors: Vec<u32>,
    pub unexpected_bracket_fg: u32,
    /// El fondo de los huecos de un snippet.
    pub snippet_stop_bg: u32,
    pub symbol_function_fg: u32,
    pub symbol_class_fg: u32,
    pub symbol_type_fg: u32,
    pub button_bg: u32,
    pub button_fg: u32,
    pub button_border: u32,
    pub progress_bar_bg: u32,
    pub overview_ruler_border: u32,
    /// El control de la barra de desplazamiento y el del minimapa: quieto, con el ratón encima y al arrastrarlo.
    pub scrollbar_slider: [u32; 3],
    pub minimap_slider: [u32; 3],
    pub token_rules: Vec<TokenRule>,
    /// Los que da a lo que un servidor de lenguaje sabe de cada nombre.
    pub semantic: SemanticColors,
    /// Todos por su nombre de VS Code, que es como los piden las extensiones.
    pub by_name: Arc<HashMap<String, u32>>,
}

/// Los que ValCode no usa pero las extensiones sí: en un tema oscuro y en uno claro.
const OTHER_COLORS: [(&str, u32, u32); 63] = [
    ("badge.background", 0xFF4D_4D4D, 0xFFC4_C4C4),
    ("badge.foreground", 0xFFFF_FFFF, 0xFF33_3333),
    ("charts.blue", 0xFF37_94FF, 0xFF00_63D3),
    ("charts.green", 0xFF89_D185, 0xFF38_8A34),
    ("charts.orange", 0xFFD1_8616, 0xFFD1_8616),
    ("charts.purple", 0xFFB1_80D7, 0xFF65_2D90),
    ("charts.red", 0xFFF1_4C4C, 0xFFE5_1400),
    ("charts.yellow", 0xFFCC_A700, 0xFFBF_8803),
    ("descriptionForeground", 0xB3CC_CCCC, 0xFF71_7171),
    ("dropdown.background", 0xFF3C_3C3C, 0xFFFF_FFFF),
    ("dropdown.border", 0xFF3C_3C3C, 0xFFCE_CECE),
    ("dropdown.foreground", 0xFFF0_F0F0, 0xFF61_6161),
    ("editor.findMatchBackground", 0xFF51_5C6A, 0xFFA8_AC94),
    ("editor.findMatchHighlightBackground", 0x55EA_5C00, 0x55EA_5C00),
    ("editor.wordHighlightBackground", 0xB857_5757, 0x4057_5757),
    ("editor.wordHighlightStrongBackground", 0xB800_4972, 0x400E_639C),
    ("editorCodeLens.foreground", 0xFF99_9999, 0xFF91_9191),
    ("editorError.foreground", 0xFFF1_4C4C, 0xFFE5_1400),
    ("editorHint.foreground", 0xB3EE_EEEE, 0xFF6C_6C6C),
    ("editorInfo.foreground", 0xFF37_94FF, 0xFF1A_85FF),
    ("editorInlayHint.foreground", 0xFF96_9696, 0xFF96_9696),
    ("editorOverviewRuler.border", 0x4D7F_7F7F, 0x4D7F_7F7F),
    ("editorOverviewRuler.bracketMatchForeground", 0xFFA0_A0A0, 0xFFA0_A0A0),
    ("editorOverviewRuler.errorForeground", 0xB3FF_1212, 0xB3FF_1212),
    ("editorOverviewRuler.findMatchForeground", 0x7ED1_8616, 0x7ED1_8616),
    ("editorOverviewRuler.selectionHighlightForeground", 0xCCA0_A0A0, 0xCCA0_A0A0),
    ("editorOverviewRuler.wordHighlightForeground", 0xCCA0_A0A0, 0xCCA0_A0A0),
    ("editorOverviewRuler.wordHighlightStrongForeground", 0xCCC0_A0C0, 0xCCC0_A0C0),
    ("editorWhitespace.foreground", 0x29E3_E4E2, 0x3333_3333),
    ("editorWidget.background", 0xFF25_2526, 0xFFF3_F3F3),
    ("editorWidget.border", 0x33CC_CCCC, 0x3361_6161),
    ("gitDecoration.renamedResourceForeground", 0xFF73_C991, 0xFF00_7100),
    ("icon.foreground", 0xFFC5_C5C5, 0xFF42_4242),
    ("inputOption.activeBorder", 0xFF00_7ACC, 0xFF00_7ACC),
    ("inputValidation.errorBackground", 0xFF5A_1D1D, 0xFFF2_DEDE),
    ("inputValidation.errorBorder", 0xFFBE_1100, 0xFFBE_1100),
    ("inputValidation.infoBackground", 0xFF06_3B49, 0xFFD6_ECF2),
    ("inputValidation.infoBorder", 0xFF00_7ACC, 0xFF00_7ACC),
    ("inputValidation.warningBackground", 0xFF35_2A05, 0xFFF6_F5D2),
    ("inputValidation.warningBorder", 0xFFB8_9500, 0xFFB8_9500),
    ("keybindingLabel.background", 0x2B80_8080, 0x66DD_DDDD),
    ("keybindingLabel.border", 0x9933_3333, 0x66CC_CCCC),
    ("keybindingLabel.bottomBorder", 0x9944_4444, 0x66BB_BBBB),
    ("keybindingLabel.foreground", 0xFFCC_CCCC, 0xFF55_5555),
    ("list.errorForeground", 0xFFF8_8070, 0xFFB0_1011),
    ("list.warningForeground", 0xFFCC_A700, 0xFF85_5F00),
    ("pickerGroup.border", 0xFF3F_3F46, 0xFFCC_CEDB),
    ("pickerGroup.foreground", 0xFF37_94FF, 0xFF00_66BF),
    ("progressBar.background", 0xFF0E_70C0, 0xFF0E_70C0),
    ("scrollbar.shadow", 0xFF00_0000, 0xFFDD_DDDD),
    ("scrollbarSlider.activeBackground", 0x66BF_BFBF, 0x9900_0000),
    ("scrollbarSlider.background", 0x6679_7979, 0x6664_6464),
    ("scrollbarSlider.hoverBackground", 0xB364_6464, 0xB364_6464),
    ("strongForeground", 0xFFFF_FFFF, 0xFF00_0000),
    ("textBlockQuote.background", 0xFF22_2222, 0xFFF2_F2F2),
    ("textBlockQuote.border", 0x8000_7ACC, 0x8000_7ACC),
    ("textCodeBlock.background", 0x660A_0A0A, 0x66DC_DCDC),
    ("textLink.activeForeground", 0xFF37_94FF, 0xFF00_6AB1),
    ("textPreformat.background", 0x1AFF_FFFF, 0x1A00_0000),
    ("textPreformat.foreground", 0xFFD7_BA7D, 0xFFA3_1515),
    ("textSeparator.foreground", 0x2EFF_FFFF, 0x2E00_0000),
    ("toolbar.hoverBackground", 0x505A_5D5E, 0x50B8_B8B8),
    ("widget.shadow", 0x5C00_0000, 0x2900_0000),
];

/// Los que, si el tema no los dice, son otro suyo con esa parte de su fuerza.
const DERIVED_COLORS: [(&str, &str, f32); 39] = [
    ("button.secondaryBackground", "list.hoverBackground", 1.0),
    ("button.secondaryForeground", "foreground", 1.0),
    ("checkbox.background", "dropdown.background", 1.0),
    ("checkbox.border", "dropdown.border", 1.0),
    ("checkbox.foreground", "dropdown.foreground", 1.0),
    ("disabledForeground", "foreground", 0.5),
    ("editor.selectionHighlightBackground", "editor.selectionBackground", 0.18),
    ("editor.wordHighlightTextBackground", "editor.wordHighlightBackground", 1.0),
    ("editor.wordHighlightTextBorder", "editor.wordHighlightBorder", 1.0),
    ("editorHoverWidget.background", "editorWidget.background", 1.0),
    ("editorHoverWidget.border", "editorWidget.border", 1.0),
    ("editorHoverWidget.foreground", "foreground", 1.0),
    ("editorInlayHint.background", "badge.background", 0.1),
    ("editorInlayHint.parameterBackground", "editorInlayHint.background", 1.0),
    ("editorInlayHint.parameterForeground", "editorInlayHint.foreground", 1.0),
    ("editorInlayHint.typeBackground", "editorInlayHint.background", 1.0),
    ("editorInlayHint.typeForeground", "editorInlayHint.foreground", 1.0),
    ("editorOverviewRuler.addedForeground", "editorGutter.addedBackground", 0.6),
    ("editorOverviewRuler.currentContentForeground", "merge.currentHeaderBackground", 1.0),
    ("editorOverviewRuler.deletedForeground", "editorGutter.deletedBackground", 0.6),
    ("editorOverviewRuler.incomingContentForeground", "merge.incomingHeaderBackground", 1.0),
    ("editorOverviewRuler.infoForeground", "editorInfo.foreground", 1.0),
    ("editorOverviewRuler.modifiedForeground", "editorGutter.modifiedBackground", 0.6),
    ("editorOverviewRuler.warningForeground", "editorWarning.foreground", 1.0),
    ("editorOverviewRuler.wordHighlightTextForeground", "editorOverviewRuler.selectionHighlightForeground", 1.0),
    ("editorWidget.foreground", "foreground", 1.0),
    ("input.placeholderForeground", "foreground", 0.5),
    ("inputOption.activeBackground", "focusBorder", 0.4),
    ("list.focusOutline", "focusBorder", 1.0),
    ("menu.background", "dropdown.background", 1.0),
    ("menu.foreground", "dropdown.foreground", 1.0),
    ("menu.selectionBackground", "list.hoverBackground", 1.0),
    ("menu.selectionForeground", "dropdown.foreground", 1.0),
    ("minimapSlider.activeBackground", "scrollbarSlider.activeBackground", 0.5),
    ("minimapSlider.background", "scrollbarSlider.background", 0.5),
    ("minimapSlider.hoverBackground", "scrollbarSlider.hoverBackground", 0.5),
    ("problemsErrorIcon.foreground", "editorError.foreground", 1.0),
    ("problemsWarningIcon.foreground", "editorWarning.foreground", 1.0),
    ("quickInput.foreground", "foreground", 1.0),
];

impl WorkbenchThemeColors {
    /// Resolves `(fg_argb, style_flags)` for a TextMate scope (or space-separated scope stack)
    /// using longest prefix specificity, falling back to `editor_fg`.
    pub fn resolve_scope_style(&self, scope_stack: &str) -> (u32, u8) {
        let mut best_score = 0usize;
        let mut best_fg = self.editor_fg;
        let mut best_style = 0u8;

        for scope in scope_stack.split_whitespace().rev() {
            for rule in self.token_rules.iter().filter(|rule| rule.parents.is_empty()) {
                if is_within(scope, &rule.scope_prefix) {
                    let score = rule.scope_prefix.len();
                    if score >= best_score {
                        best_score = score;
                        if let Some(fg) = rule.fg_argb {
                            best_fg = fg;
                        }
                        best_style = rule.style_flags.unwrap_or(0);
                    }
                }
            }
            if best_score > 0 {
                break;
            }
        }

        (best_fg, best_style)
    }

    /// Lo que el tema dice de `scope`, el más interior de una pila. `outside` son los que lo
    /// rodean, el más cercano primero; de ellos hereda lo que quede sin decir.
    pub fn style_of_scope<'a, I>(&self, scope: &str, outside: I) -> (Option<u32>, Option<u8>)
    where
        I: Iterator<Item = &'a str> + Clone,
    {
        let depth_of = |rule: &TokenRule| rule.scope_prefix.split('.').count();
        let mut plain: Vec<&TokenRule> = Vec::new();
        let mut nested: Option<&TokenRule> = None;
        for rule in self.token_rules.iter().filter(|rule| is_within(scope, &rule.scope_prefix)) {
            if rule.parents.is_empty() {
                plain.push(rule);
                continue;
            }
            let mut around = outside.clone();
            if !rule.parents.iter().all(|parent| around.any(|scope| is_within(scope, parent))) {
                continue;
            }
            let weight = |rule: &TokenRule| (depth_of(rule), rule.parents.iter().map(String::len).collect::<Vec<_>>());
            if nested.is_none_or(|best| weight(rule) >= weight(best)) {
                nested = Some(rule);
            }
        }
        // De lo general a lo concreto; a igualdad, manda la última.
        plain.sort_by_key(|rule| depth_of(rule));
        let mut deepest = 0;
        let mut style = (None, None);
        for rule in plain {
            deepest = depth_of(rule);
            style = (rule.fg_argb.or(style.0), rule.style_flags.or(style.1));
        }
        match nested.filter(|rule| depth_of(rule) >= deepest) {
            Some(rule) => (rule.fg_argb.or(style.0), rule.style_flags.or(style.1)),
            None => style,
        }
    }
}

/// Si `scope` es `wanted` o algo más concreto: `string.quoted` está en `string`.
pub(crate) fn is_within(scope: &str, wanted: &str) -> bool {
    scope.strip_prefix(wanted).is_some_and(|rest| rest.is_empty() || rest.starts_with('.'))
}

/// Converts VS Code hex color (`#RGB`, `#RRGGBB`, `#RRGGBBAA`) into Android ARGB (`0xAARRGGBB`).
pub fn parse_vscode_hex_to_argb(hex: &str) -> Result<u32, SyntaxError> {
    let trimmed = hex.trim();
    let digits = trimmed
        .strip_prefix('#')
        .ok_or_else(|| SyntaxError::InvalidHexColor(hex.to_owned()))?;

    match digits.len() {
        3 => {
            let mut bytes = digits.bytes();
            let r = hex_nibble(bytes.next().unwrap_or(b'0'), hex)?;
            let g = hex_nibble(bytes.next().unwrap_or(b'0'), hex)?;
            let b = hex_nibble(bytes.next().unwrap_or(b'0'), hex)?;
            Ok(0xFF00_0000 | ((r * 17) << 16) | ((g * 17) << 8) | (b * 17))
        }
        6 => {
            let rgb = u32::from_str_radix(digits, 16)
                .map_err(|_| SyntaxError::InvalidHexColor(hex.to_owned()))?;
            Ok(0xFF00_0000 | rgb)
        }
        8 => {
            let rgba = u32::from_str_radix(digits, 16)
                .map_err(|_| SyntaxError::InvalidHexColor(hex.to_owned()))?;
            let rr_gg_bb = (rgba >> 8) & 0x00FF_FFFF;
            let aa = rgba & 0xFF;
            Ok((aa << 24) | rr_gg_bb)
        }
        _ => Err(SyntaxError::InvalidHexColor(hex.to_owned())),
    }
}

fn hex_nibble(b: u8, original: &str) -> Result<u32, SyntaxError> {
    match b {
        b'0'..=b'9' => Ok((b - b'0') as u32),
        b'a'..=b'f' => Ok((b - b'a' + 10) as u32),
        b'A'..=b'F' => Ok((b - b'A' + 10) as u32),
        _ => Err(SyntaxError::InvalidHexColor(original.to_owned())),
    }
}

/// De qué clase es un tema.
#[derive(Clone, Copy)]
struct ThemeKind {
    is_dark: bool,
    is_high_contrast: bool,
}

impl ThemeKind {
    /// Por su `uiTheme`, o el `type` que lleva dentro.
    fn of(base: &str) -> Self {
        Self { is_dark: !matches!(base, "vs" | "light" | "hc-light" | "hcLight"), is_high_contrast: base.starts_with("hc") }
    }
}

/// El mismo color con menos fuerza.
pub fn faded(argb: u32, factor: f32) -> u32 {
    let alpha = ((argb >> 24) as f32 * factor).round() as u32;
    (alpha << 24) | (argb & 0x00FF_FFFF)
}

pub(crate) fn parse_font_style(style: &str) -> u8 {
    let mut flags = 0u8;
    for part in style.split_whitespace() {
        match part.to_ascii_lowercase().as_str() {
            "bold" => flags |= STYLE_BOLD,
            "italic" => flags |= STYLE_ITALIC,
            "underline" => flags |= STYLE_UNDERLINE,
            "strikethrough" => flags |= STYLE_STRIKETHROUGH,
            _ => {}
        }
    }
    flags
}

/// Los temas que se pueden elegir: los de fábrica, que se leen al pedirlos, y los de las extensiones.
#[derive(Clone, Debug, Default)]
pub struct ThemeRegistry {
    added: HashMap<String, WorkbenchThemeColors>,
}

impl ThemeRegistry {
    pub fn list_names(&self) -> Vec<String> {
        let own = bundled::themes().map(|theme| theme.name.to_owned());
        let mut names: Vec<String> = self.added.keys().cloned().chain(own).collect();
        names.sort_by_cached_key(|name| name.to_lowercase());
        names.dedup();
        names
    }

    pub fn register_theme(&mut self, theme: WorkbenchThemeColors) {
        self.added.insert(theme.name.clone(), theme);
    }

    pub fn get(&self, name: &str) -> Result<WorkbenchThemeColors, SyntaxError> {
        let names = self.list_names();
        // En un `settings.json` de VS Code algunos de fábrica se llaman «Default Dark Modern».
        let wanted = name.trim().replace('_', " ");
        let short = wanted.get(..8).filter(|start| start.eq_ignore_ascii_case("default ")).map_or(wanted.as_str(), |_| &wanted[8..]);
        let same = |wanted: &str| names.iter().find(|known| known.eq_ignore_ascii_case(wanted));
        let known = names.iter().find(|known| *known == name).or_else(|| same(&wanted)).or_else(|| same(short));
        let known = known.ok_or_else(|| SyntaxError::UnknownTheme(name.to_owned()))?;
        match self.added.get(known) {
            Some(theme) => Ok(theme.clone()),
            None => Self::load_builtin(known),
        }
    }

    /// Un tema de fábrica por su nombre exacto.
    pub fn load_builtin(name: &str) -> Result<WorkbenchThemeColors, SyntaxError> {
        let unknown = || SyntaxError::UnknownTheme(name.to_owned());
        let theme = bundled::themes().find(|theme| theme.name == name).ok_or_else(unknown)?;
        let raw = serde_json::from_slice(&theme.read().ok_or_else(unknown)?)?;
        Self::resolve(raw, Some(name), Some(ThemeKind::of(theme.base)))
    }

    /// Lee el tema de una extensión, con los archivos que incluya sin salir de `root`. Manda la
    /// etiqueta del manifiesto sobre el nombre del archivo, y `ui_theme` dice si es claro u oscuro.
    pub fn load_from_extension(
        path: &Path,
        root: &Path,
        label: Option<&str>,
        ui_theme: Option<&str>,
    ) -> Result<WorkbenchThemeColors, SyntaxError> {
        let raw = Self::read_with_includes(path, root, MAX_INCLUDES)?;
        Self::resolve(raw, label, ui_theme.map(ThemeKind::of))
    }

    fn read_with_includes(path: &Path, root: &Path, depth: usize) -> Result<RawVsCodeTheme, SyntaxError> {
        let io = |e: std::io::Error| SyntaxError::Io(e.to_string());
        let path = path.canonicalize().map_err(io)?;
        if depth == 0 || !path.starts_with(root.canonicalize().map_err(io)?) {
            return Err(SyntaxError::VsixSecurity(t!("el tema se sale de su extensión: {0}", path.display())));
        }
        let content = fs::read_to_string(&path).map_err(io)?;
        let raw: RawVsCodeTheme = serde_json::from_str(&strip_jsonc_comments(&content))?;
        let Some(base_path) = raw.include.as_deref().and_then(|rel| Some(path.parent()?.join(rel))) else {
            return Ok(raw);
        };
        let mut base = Self::read_with_includes(&base_path, root, depth - 1)?;
        base.colors.extend(raw.colors);
        base.token_colors.extend(raw.token_colors);
        base.semantic_token_colors.extend(raw.semantic_token_colors);
        base.semantic_highlighting = raw.semantic_highlighting.or(base.semantic_highlighting);
        Ok(RawVsCodeTheme { name: raw.name.or(base.name), theme_type: raw.theme_type.or(base.theme_type), include: None, ..base })
    }

    /// Parses a VS Code theme JSON payload into resolved ARGB tokens and compiled `tokenColors`.
    pub fn from_json_str(raw_json: &str) -> Result<WorkbenchThemeColors, SyntaxError> {
        Self::resolve(serde_json::from_str(&strip_jsonc_comments(raw_json))?, None, None)
    }

    fn resolve(
        raw: RawVsCodeTheme,
        label: Option<&str>,
        kind: Option<ThemeKind>,
    ) -> Result<WorkbenchThemeColors, SyntaxError> {
        let theme_name = label
            .map(str::to_owned)
            .or(raw.name)
            .filter(|n| !n.trim().is_empty())
            .unwrap_or_else(|| "Custom VS Code Theme".to_owned());

        let ThemeKind { is_dark, is_high_contrast } = kind.unwrap_or_else(|| ThemeKind::of(raw.theme_type.as_deref().unwrap_or_default()));
        let by_kind = |dark: u32, light: u32| if is_dark { dark } else { light };
        // Los niveles que el tema deja transparentes no cuentan; de fábrica hay tres.
        let own_brackets = [by_kind(0xFFFF_D700, 0xFF04_31FA), by_kind(0xFFDA_70D6, 0xFF31_9331), by_kind(if is_high_contrast { 0xFF87_CEFA } else { 0xFF17_9FFF }, 0xFF7B_3814), 0, 0, 0];
        let bracket_color = |(level, own): (usize, u32)| {
            let hex = raw.colors.get(&format!("editorBracketHighlight.foreground{}", level + 1)).cloned().flatten();
            hex.and_then(|hex| parse_vscode_hex_to_argb(&hex).ok()).unwrap_or(own)
        };
        let bracket_colors = own_brackets.into_iter().enumerate().map(bracket_color).filter(|color| color >> 24 != 0).collect();
        let by_kind_f = |dark: f32, light: f32| if is_dark { dark } else { light };
        let written = raw.colors.iter().filter_map(|(key, hex)| Some((key.clone(), parse_vscode_hex_to_argb(hex.as_ref()?).ok()?)));
        let mut written: HashMap<String, u32> = written.collect();
        // Con un fondo en la línea del cursor, el marco solo se pinta si el tema lo pide.
        let has_line_border = written.get("editor.lineHighlightBackground").is_none_or(|color| color >> 24 == 0) || written.contains_key("editor.lineHighlightBorder");
        if is_high_contrast {
            contrast::fill(&mut written, is_dark);
        }
        let by_name: RefCell<HashMap<String, u32>> = RefCell::new(written);
        let pick = |key: &str, fallback: u32| -> Result<u32, SyntaxError> {
            Ok(*by_name.borrow_mut().entry(key.to_owned()).or_insert(fallback))
        };
        for (key, dark, light) in OTHER_COLORS {
            pick(key, by_kind(dark, light))?;
        }
        for (side, color) in [("current", 0x8040_C8AE), ("incoming", 0x8040_A6FF), ("common", 0x6660_6060)] {
            let header = pick(&format!("merge.{side}HeaderBackground"), color)?;
            // El contenido lleva el mismo color, con dos quintos de su fuerza.
            pick(&format!("merge.{side}ContentBackground"), (header >> 24) * 2 / 5 << 24 | header & 0x00FF_FFFF)?;
        }

        // Lo que el tema no dice vale lo que en el registro de colores de VS Code. Un borde que allí
        // no existe toma el color de su superficie.
        let foreground = pick("foreground", by_kind(0xFFCC_CCCC, 0xFF61_6161))?;
        let editor_bg = pick("editor.background", by_kind(0xFF1E_1E1E, 0xFFFF_FFFF))?;
        let editor_fg = pick("editor.foreground", by_kind(0xFFBB_BBBB, 0xFF33_3333))?;
        let title_bar_bg = pick("titleBar.activeBackground", by_kind(0xFF3C_3C3C, 0xFFDD_DDDD))?;
        let activity_bar_bg = pick("activityBar.background", by_kind(0xFF33_3333, 0xFF2C_2C2C))?;
        let activity_bar_fg = pick("activityBar.foreground", 0xFFFF_FFFF)?;
        let badge_bg = pick("activityBarBadge.background", 0xFF00_7ACC)?;
        let side_bar_bg = pick("sideBar.background", by_kind(0xFF25_2526, 0xFFF3_F3F3))?;
        let side_bar_fg = pick("sideBar.foreground", foreground)?;
        let status_bar_bg = pick("statusBar.background", 0xFF00_7ACC)?;
        let tabs_bg = pick("editorGroupHeader.tabsBackground", by_kind(0xFF25_2526, 0xFFF3_F3F3))?;
        let tab_active_bg = pick("tab.activeBackground", editor_bg)?;
        let tab_active_fg = pick("tab.activeForeground", by_kind(0xFFFF_FFFF, 0xFF33_3333))?;
        let panel_title_active_fg = pick("panelTitle.activeForeground", by_kind(0xFFE7_E7E7, 0xFF42_4242))?;
        let input_bg = pick("input.background", by_kind(0xFF3C_3C3C, 0xFFFF_FFFF))?;

        let mut token_rules = Vec::new();
        for tc in raw.token_colors {
            let Some(settings) = tc.settings else {
                continue;
            };
            let fg_argb = match settings.foreground {
                Some(ref hex) => parse_vscode_hex_to_argb(hex).ok(),
                None => None,
            };
            let style_flags = settings
                .font_style
                .as_deref()
                .map(parse_font_style);
            let Some(selector) = tc.scope else {
                continue;
            };
            let scopes: Vec<String> = match selector {
                ScopeSelector::Single(s) => s
                    .split(',')
                    .map(|p| p.trim().to_owned())
                    .filter(|p| !p.is_empty())
                    .collect(),
                ScopeSelector::Multiple(list) => list
                    .into_iter()
                    .flat_map(|s| {
                        s.split(',')
                            .map(|p| p.trim().to_owned())
                            .collect::<Vec<_>>()
                    })
                    .filter(|p| !p.is_empty())
                    .collect(),
            };
            for selector in scopes {
                let mut path = selector.split_whitespace().rev().filter(|scope| *scope != ">").map(str::to_owned);
                let Some(scope_prefix) = path.next() else { continue };
                token_rules.push(TokenRule {
                    scope_prefix,
                    parents: path.collect(),
                    fg_argb,
                    style_flags,
                });
            }
        }

        let panel_bg = pick("panel.background", editor_bg)?;
        let terminal_bg = pick("terminal.background", panel_bg)?;
        let terminal_fg = pick("terminal.foreground", by_kind(0xFFCC_CCCC, 0xFF33_3333))?;

        let contrast_border = pick("contrastBorder", 0)?;
        let line_border = pick("editor.lineHighlightBorder", by_kind(0xFF28_2828, 0xFFEE_EEEE))?;
        let mut theme = WorkbenchThemeColors {
            name: theme_name,
            is_dark,
            is_high_contrast,
            contrast_border,
            contrast_active_border: pick("contrastActiveBorder", 0)?,
            title_bar_bg,
            title_bar_fg: pick("titleBar.activeForeground", by_kind(0xFFCC_CCCC, 0xFF33_3333))?,
            title_bar_border: pick("titleBar.border", title_bar_bg)?,
            activity_bar_bg,
            activity_bar_fg,
            activity_bar_inactive_fg: pick("activityBar.inactiveForeground", faded(activity_bar_fg, 0.4))?,
            activity_bar_border: pick("activityBar.border", activity_bar_bg)?,
            activity_bar_active_border: pick("activityBar.activeBorder", activity_bar_fg)?,
            activity_bar_badge_bg: badge_bg,
            activity_bar_badge_fg: pick("activityBarBadge.foreground", 0xFFFF_FFFF)?,
            side_bar_bg,
            side_bar_fg,
            side_bar_border: pick("sideBar.border", side_bar_bg)?,
            side_bar_title_fg: pick("sideBarTitle.foreground", side_bar_fg)?,
            editor_bg,
            editor_fg,
            editor_line_highlight_bg: pick("editor.lineHighlightBackground", editor_bg)?,
            editor_line_highlight_border: if has_line_border { line_border } else { 0 },
            editor_selection_fg: pick("editor.selectionForeground", 0)?,
            editor_selection_bg: pick("editor.selectionBackground", by_kind(0xFF26_4F78, 0xFFAD_D6FF))?,
            editor_cursor_fg: pick("editorCursor.foreground", by_kind(0xFFAE_AFAD, 0xFF00_0000))?,
            editor_line_number_fg: pick("editorLineNumber.foreground", by_kind(0xFF85_8585, 0xFF23_7893))?,
            editor_line_number_active_fg: pick("editorLineNumber.activeForeground", by_kind(0xFFC6_C6C6, 0xFF0B_216F))?,
            editor_gutter_added_bg: pick("editorGutter.addedBackground", 0xFF2E_A043)?,
            editor_gutter_modified_bg: pick("editorGutter.modifiedBackground", by_kind(0xFF1B_81A8, 0xFF20_90D3))?,
            editor_gutter_deleted_bg: pick("editorGutter.deletedBackground", 0xFFF8_5149)?,
            tabs_bg,
            tabs_border: pick("editorGroupHeader.tabsBorder", tabs_bg)?,
            tab_active_bg,
            tab_active_fg,
            tab_inactive_bg: pick("tab.inactiveBackground", by_kind(0xFF2D_2D2D, 0xFFEC_ECEC))?,
            tab_inactive_fg: pick("tab.inactiveForeground", faded(tab_active_fg, by_kind_f(0.5, 0.7)))?,
            tab_border: pick("tab.border", by_kind(0xFF25_2526, 0xFFF3_F3F3))?,
            tab_active_border_top: pick("tab.activeBorderTop", tab_active_bg)?,
            breadcrumb_bg: pick("breadcrumb.background", editor_bg)?,
            breadcrumb_fg: pick("breadcrumb.foreground", faded(foreground, 0.8))?,
            panel_bg,
            panel_border: pick("panel.border", 0x5980_8080)?,
            terminal_bg,
            terminal_fg,
            terminal_cursor_bg: pick("terminalCursor.foreground", terminal_fg)?,
            terminal_cursor_fg: pick("terminalCursor.background", terminal_bg)?,
            terminal_ansi: ANSI_COLORS
                .iter()
                .map(|&(name, dark, light)| pick(&format!("terminal.ansi{name}"), by_kind(dark, light)))
                .collect::<Result<_, _>>()?,
            panel_title_active_border: pick("panelTitle.activeBorder", panel_title_active_fg)?,
            panel_title_active_fg,
            panel_title_inactive_fg: pick("panelTitle.inactiveForeground", faded(panel_title_active_fg, by_kind_f(0.6, 0.75)))?,
            status_bar_bg,
            status_bar_fg: pick("statusBar.foreground", 0xFFFF_FFFF)?,
            status_bar_border: pick("statusBar.border", status_bar_bg)?,
            status_bar_remote_bg: pick("statusBarItem.remoteBackground", badge_bg)?,
            status_bar_remote_fg: pick("statusBarItem.remoteForeground", 0xFFFF_FFFF)?,
            list_hover_bg: pick("list.hoverBackground", by_kind(0xFF2A_2D2E, 0xFFF0_F0F0))?,
            list_active_selection_bg: pick("list.activeSelectionBackground", by_kind(0xFF04_395E, 0xFF00_60C0))?,
            list_active_selection_fg: pick("list.activeSelectionForeground", 0xFFFF_FFFF)?,
            list_inactive_selection_bg: pick("list.inactiveSelectionBackground", by_kind(0xFF37_373D, 0xFFE4_E6F1))?,
            tree_indent_guide_fg: pick("tree.inactiveIndentGuidesStroke", by_kind(0x6658_5858, 0x66A9_A9A9))?,
            input_bg,
            input_fg: pick("input.foreground", foreground)?,
            input_border: pick("input.border", input_bg)?,
            focus_border: pick("focusBorder", by_kind(0xFF00_7FD4, 0xFF00_90F1))?,
            error_fg: pick("errorForeground", by_kind(0xFFF4_8771, 0xFFA1_260D))?,
            warning_fg: pick("editorWarning.foreground", by_kind(0xFFCC_A700, 0xFFBF_8803))?,
            git_added_fg: pick("gitDecoration.addedResourceForeground", by_kind(0xFF81_B88B, 0xFF58_7C0C))?,
            git_modified_fg: pick("gitDecoration.modifiedResourceForeground", by_kind(0xFFE2_C08D, 0xFF89_5503))?,
            git_deleted_fg: pick("gitDecoration.deletedResourceForeground", by_kind(0xFFC7_4E39, 0xFFAD_0707))?,
            git_untracked_fg: pick("gitDecoration.untrackedResourceForeground", by_kind(0xFF73_C991, 0xFF00_7100))?,
            git_ignored_fg: pick("gitDecoration.ignoredResourceForeground", by_kind(0xFF8C_8C8C, 0xFF8E_8E90))?,
            diff_inserted_line_bg: pick("diffEditor.insertedLineBackground", 0x339B_B955)?,
            diff_removed_line_bg: pick("diffEditor.removedLineBackground", 0x33FF_0000)?,
            diff_inserted_text_bg: pick("diffEditor.insertedTextBackground", by_kind(0x339C_CC2C, 0x409C_CC2C))?,
            diff_removed_text_bg: pick("diffEditor.removedTextBackground", 0x33FF_0000)?,
            diff_diagonal_fill: pick("diffEditor.diagonalFill", by_kind(0x33CC_CCCC, 0x3322_2222))?,
            quick_input_bg: pick("quickInput.background", by_kind(0xFF25_2526, 0xFFF3_F3F3))?,
            bracket_colors,
            unexpected_bracket_fg: pick("editorBracketHighlight.unexpectedBracket.foreground", 0xCCFF_1212)?,
            widget_border: pick("widget.border", by_kind(0xFF45_4545, 0xFFC8_C8C8))?,
            text_link_fg: pick("textLink.foreground", by_kind(0xFF37_94FF, 0xFF00_6AB1))?,
            list_highlight_fg: pick("list.highlightForeground", by_kind(0xFF2A_AAFF, 0xFF00_66BF))?,
            snippet_stop_bg: pick("editor.snippetTabstopHighlightBackground", by_kind(0x4D7C_7C7C, 0x330A_3264))?,
            symbol_function_fg: pick("symbolIcon.functionForeground", by_kind(0xFFB1_80D7, 0xFF65_2D90))?,
            symbol_class_fg: pick("symbolIcon.classForeground", by_kind(0xFFEE_9D28, 0xFFD6_7E00))?,
            symbol_type_fg: pick("symbolIcon.interfaceForeground", by_kind(0xFF75_BEFF, 0xFF00_7ACC))?,
            button_bg: pick("button.background", by_kind(0xFF0E_639C, 0xFF00_7ACC))?,
            button_fg: pick("button.foreground", 0xFFFF_FFFF)?,
            button_border: pick("button.border", contrast_border)?,
            progress_bar_bg: pick("progressBar.background", 0xFF0E_70C0)?,
            overview_ruler_border: pick("editorOverviewRuler.border", 0)?,
            scrollbar_slider: [0; 3],
            minimap_slider: [0; 3],
            token_rules,
            semantic: SemanticColors::new(raw.semantic_highlighting.unwrap_or(false), &raw.semantic_token_colors),
            by_name: Arc::default(),
        };
        let mut by_name = by_name.take();
        if is_high_contrast {
            // VS Code no rellena los cambios: los rodea. Aquí van con el color de ese borde, a media fuerza.
            let edges = ["diffEditor.insertedTextBorder", "diffEditor.removedTextBorder"].map(|name| by_name.get(name).copied().unwrap_or(0));
            let fill = |color: &mut u32, edge: u32, strength: f32| if *color >> 24 == 0 { *color = faded(edge, strength) };
            fill(&mut theme.diff_inserted_line_bg, edges[0], 0.15);
            fill(&mut theme.diff_inserted_text_bg, edges[0], 0.35);
            fill(&mut theme.diff_removed_line_bg, edges[1], 0.15);
            fill(&mut theme.diff_removed_text_bg, edges[1], 0.35);
        }
        for (name, source, strength) in DERIVED_COLORS {
            if let Some(color) = by_name.get(source).copied() {
                by_name.entry(name.to_owned()).or_insert_with(|| faded(color, strength));
            }
        }
        let slider = |part: &str| ["background", "hoverBackground", "activeBackground"].map(|state| by_name.get(&format!("{part}.{state}")).copied().unwrap_or(0));
        theme.scrollbar_slider = slider("scrollbarSlider");
        theme.minimap_slider = slider("minimapSlider");
        theme.by_name = Arc::new(by_name);
        Ok(theme)
    }
}

/// Strips `//` / `/* */` comments and trailing commas commonly present in VS Code JSONC theme files.
pub(crate) fn strip_jsonc_comments(input: &str) -> String {
    let mut no_comments = String::with_capacity(input.len());
    let mut in_string = false;
    let mut escaped = false;
    let mut chars = input.chars().peekable();

    while let Some(c) = chars.next() {
        if in_string {
            no_comments.push(c);
            if escaped {
                escaped = false;
            } else if c == '\\' {
                escaped = true;
            } else if c == '"' {
                in_string = false;
            }
            continue;
        }

        if c == '"' {
            in_string = true;
            no_comments.push(c);
        } else if c == '/' && chars.peek() == Some(&'/') {
            for nc in chars.by_ref() {
                if nc == '\n' {
                    no_comments.push('\n');
                    break;
                }
            }
        } else if c == '/' && chars.peek() == Some(&'*') {
            chars.next();
            while let Some(nc) = chars.next() {
                if nc == '*' && chars.peek() == Some(&'/') {
                    chars.next();
                    break;
                }
            }
        } else {
            no_comments.push(c);
        }
    }

    // Segunda pasada: eliminar comas colgantes antes de `}` o `]` fuera de cadenas.
    let bytes = no_comments.as_bytes();
    let mut cleaned = String::with_capacity(bytes.len());
    in_string = false;
    escaped = false;
    let mut i = 0;
    while i < bytes.len() {
        let ch = no_comments[i..].chars().next().unwrap();
        let ch_len = ch.len_utf8();
        if in_string {
            cleaned.push(ch);
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == '"' {
                in_string = false;
            }
            i += ch_len;
            continue;
        }
        if ch == '"' {
            in_string = true;
            cleaned.push(ch);
            i += ch_len;
            continue;
        }
        if ch == ',' {
            let mut look = i + ch_len;
            while look < bytes.len() && bytes[look].is_ascii_whitespace() {
                look += 1;
            }
            if look < bytes.len() && (bytes[look] == b'}' || bytes[look] == b']') {
                i += ch_len;
                continue;
            }
        }
        cleaned.push(ch);
        i += ch_len;
    }
    cleaned
}
