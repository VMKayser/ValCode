//! VS Code theme schema parser (`colors` + `tokenColors`) and scope style resolver.

use crate::SyntaxError;
use serde::Deserialize;
use std::collections::HashMap;
use std::fs;
use std::path::Path;

const DARK_MODERN_JSON: &str = include_str!("../../../../assets/themes/dark_modern.json");
const LIGHT_MODERN_JSON: &str = include_str!("../../../../assets/themes/light_modern.json");

pub const STYLE_BOLD: u8 = 1 << 0;
pub const STYLE_ITALIC: u8 = 1 << 1;
pub const STYLE_UNDERLINE: u8 = 1 << 2;
pub const STYLE_STRIKETHROUGH: u8 = 1 << 3;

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

#[derive(Deserialize)]
struct RawVsCodeTheme {
    name: Option<String>,
    #[serde(rename = "type")]
    theme_type: Option<String>,
    #[serde(default)]
    colors: HashMap<String, Option<String>>,
    #[serde(rename = "tokenColors", default)]
    token_colors: Vec<RawTokenColor>,
}

/// Compiled TextMate scope rule ready for O(n) prefix matching.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TokenRule {
    pub scope_prefix: String,
    pub fg_argb: Option<u32>,
    pub style_flags: u8,
}

/// Complete Workbench + Editor ARGB (`0xAARRGGBB`) palette and compiled `tokenColors`.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WorkbenchThemeColors {
    pub name: String,
    pub is_dark: bool,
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
    pub editor_selection_bg: u32,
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
    pub quick_input_bg: u32,
    pub list_highlight_fg: u32,
    pub symbol_function_fg: u32,
    pub symbol_class_fg: u32,
    pub symbol_type_fg: u32,
    pub button_bg: u32,
    pub button_fg: u32,
    pub token_rules: Vec<TokenRule>,
}

impl WorkbenchThemeColors {
    /// Resolves `(fg_argb, style_flags)` for a TextMate scope (or space-separated scope stack)
    /// using longest prefix specificity, falling back to `editor_fg`.
    pub fn resolve_scope_style(&self, scope_stack: &str) -> (u32, u8) {
        let mut best_score = 0usize;
        let mut best_fg = self.editor_fg;
        let mut best_style = 0u8;

        for scope in scope_stack.split_whitespace().rev() {
            for rule in &self.token_rules {
                if scope == rule.scope_prefix
                    || (scope.starts_with(&rule.scope_prefix)
                        && scope.as_bytes().get(rule.scope_prefix.len()) == Some(&b'.'))
                {
                    let score = rule.scope_prefix.len();
                    if score >= best_score {
                        best_score = score;
                        if let Some(fg) = rule.fg_argb {
                            best_fg = fg;
                        }
                        best_style = rule.style_flags;
                    }
                }
            }
            if best_score > 0 {
                break;
            }
        }

        (best_fg, best_style)
    }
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

fn parse_font_style(style: &str) -> u8 {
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

/// Loader and registry for built-in and imported VS Code themes.
#[derive(Clone, Debug)]
pub struct ThemeRegistry {
    themes: HashMap<String, WorkbenchThemeColors>,
}

impl Default for ThemeRegistry {
    fn default() -> Self {
        Self::new_with_builtins()
    }
}

impl ThemeRegistry {
    pub fn new_with_builtins() -> Self {
        let mut themes = HashMap::new();
        if let Ok(dark) = Self::from_json_str(DARK_MODERN_JSON, None) {
            themes.insert(dark.name.clone(), dark);
        }
        if let Ok(light) = Self::from_json_str(LIGHT_MODERN_JSON, None) {
            themes.insert(light.name.clone(), light);
        }
        Self { themes }
    }

    pub fn list_names(&self) -> Vec<String> {
        let mut names: Vec<String> = self.themes.keys().cloned().collect();
        names.sort();
        names
    }

    pub fn register_theme(&mut self, theme: WorkbenchThemeColors) {
        self.themes.insert(theme.name.clone(), theme);
    }

    pub fn get(&self, name: &str) -> Result<WorkbenchThemeColors, SyntaxError> {
        if let Some(exact) = self.themes.get(name) {
            return Ok(exact.clone());
        }
        let normalized = name.trim().to_ascii_lowercase().replace('_', " ");
        // En un `settings.json` de VS Code los de fábrica se llaman «Default Dark Modern».
        let normalized = normalized.strip_prefix("default ").unwrap_or(&normalized);
        self.themes
            .values()
            .find(|t| t.name.to_ascii_lowercase() == normalized)
            .cloned()
            .ok_or_else(|| SyntaxError::UnknownTheme(name.to_owned()))
    }

    /// Loads a built-in theme by name (`"Dark Modern"`, `"Light Modern"`, etc.).
    pub fn load_builtin(name: &str) -> Result<WorkbenchThemeColors, SyntaxError> {
        let normalized = name.trim().to_ascii_lowercase().replace('_', " ");
        let raw_json = match normalized.as_str() {
            "dark modern" | "dark" => DARK_MODERN_JSON,
            "light modern" | "light" => LIGHT_MODERN_JSON,
            _ => return Err(SyntaxError::UnknownTheme(name.to_owned())),
        };
        Self::from_json_str(raw_json, None)
    }

    /// Loads a VS Code JSON theme file from disk (strip `//` comments if JSONC).
    pub fn load_from_file(path: &Path, fallback_name: Option<&str>) -> Result<WorkbenchThemeColors, SyntaxError> {
        let content = fs::read_to_string(path).map_err(|e| SyntaxError::Io(e.to_string()))?;
        Self::from_json_str(&content, fallback_name)
    }

    /// Parses a VS Code theme JSON payload into resolved ARGB tokens and compiled `tokenColors`.
    pub fn from_json_str(
        raw_json: &str,
        fallback_name: Option<&str>,
    ) -> Result<WorkbenchThemeColors, SyntaxError> {
        let cleaned = strip_jsonc_comments(raw_json);
        let raw: RawVsCodeTheme = serde_json::from_str(&cleaned)?;
        let theme_name = raw
            .name
            .filter(|n| !n.trim().is_empty())
            .or_else(|| fallback_name.map(str::to_owned))
            .unwrap_or_else(|| "Custom VS Code Theme".to_owned());

        let is_dark = !raw
            .theme_type
            .as_deref()
            .unwrap_or("dark")
            .eq_ignore_ascii_case("light");
        let base_bg = if is_dark { 0xFF1F_1F1F } else { 0xFFFF_FFFF };
        let chrome_bg = if is_dark { 0xFF18_1818 } else { 0xFFF8_F8F8 };
        let base_fg = if is_dark { 0xFFCC_CCCC } else { 0xFF3B_3B3B };
        let border_def = if is_dark { 0xFF2B_2B2B } else { 0xFFE5_E5E5 };
        let accent_def = if is_dark { 0xFF00_78D4 } else { 0xFF00_5FB8 };

        let by_kind = |dark: u32, light: u32| if is_dark { dark } else { light };
        let pick = |key: &str, fallback: u32| -> Result<u32, SyntaxError> {
            match raw.colors.get(key) {
                Some(Some(hex)) => Ok(parse_vscode_hex_to_argb(hex).unwrap_or(fallback)),
                _ => Ok(fallback),
            }
        };

        let editor_bg = pick("editor.background", base_bg)?;
        let editor_fg = pick("editor.foreground", base_fg)?;
        let title_bar_bg = pick("titleBar.activeBackground", chrome_bg)?;
        let side_bar_bg = pick("sideBar.background", chrome_bg)?;
        let status_bar_bg = pick("statusBar.background", chrome_bg)?;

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
                .map(parse_font_style)
                .unwrap_or(0);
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
            for scope_prefix in scopes {
                token_rules.push(TokenRule {
                    scope_prefix,
                    fg_argb,
                    style_flags,
                });
            }
        }

        Ok(WorkbenchThemeColors {
            name: theme_name,
            is_dark,
            title_bar_bg,
            title_bar_fg: pick("titleBar.activeForeground", editor_fg)?,
            title_bar_border: pick("titleBar.border", border_def)?,
            activity_bar_bg: pick("activityBar.background", chrome_bg)?,
            activity_bar_fg: pick("activityBar.foreground", editor_fg)?,
            activity_bar_inactive_fg: pick("activityBar.inactiveForeground", 0xFF86_8686)?,
            activity_bar_border: pick("activityBar.border", border_def)?,
            activity_bar_active_border: pick("activityBar.activeBorder", accent_def)?,
            activity_bar_badge_bg: pick("activityBarBadge.background", accent_def)?,
            activity_bar_badge_fg: pick("activityBarBadge.foreground", 0xFFFF_FFFF)?,
            side_bar_bg,
            side_bar_fg: pick("sideBar.foreground", editor_fg)?,
            side_bar_border: pick("sideBar.border", border_def)?,
            side_bar_title_fg: pick("sideBarTitle.foreground", editor_fg)?,
            editor_bg,
            editor_fg,
            editor_line_highlight_bg: pick("editor.lineHighlightBackground", editor_bg)?,
            editor_selection_bg: pick("editor.selectionBackground", 0xFF26_4F78)?,
            editor_cursor_fg: pick("editorCursor.foreground", editor_fg)?,
            editor_line_number_fg: pick("editorLineNumber.foreground", 0xFF6E_7681)?,
            editor_line_number_active_fg: pick("editorLineNumber.activeForeground", editor_fg)?,
            editor_gutter_added_bg: pick("editorGutter.addedBackground", 0xFF2E_A043)?,
            editor_gutter_modified_bg: pick("editorGutter.modifiedBackground", accent_def)?,
            editor_gutter_deleted_bg: pick("editorGutter.deletedBackground", 0xFFF8_5149)?,
            tabs_bg: pick("editorGroupHeader.tabsBackground", chrome_bg)?,
            tabs_border: pick("editorGroupHeader.tabsBorder", border_def)?,
            tab_active_bg: pick("tab.activeBackground", editor_bg)?,
            tab_active_fg: pick("tab.activeForeground", editor_fg)?,
            tab_inactive_bg: pick("tab.inactiveBackground", chrome_bg)?,
            tab_inactive_fg: pick("tab.inactiveForeground", 0xFF9D_9D9D)?,
            tab_border: pick("tab.border", border_def)?,
            tab_active_border_top: pick("tab.activeBorderTop", accent_def)?,
            breadcrumb_bg: pick("breadcrumb.background", editor_bg)?,
            breadcrumb_fg: pick("breadcrumb.foreground", 0xFFA9_A9A9)?,
            panel_bg: pick("panel.background", chrome_bg)?,
            panel_border: pick("panel.border", border_def)?,
            panel_title_active_border: pick("panelTitle.activeBorder", accent_def)?,
            panel_title_active_fg: pick("panelTitle.activeForeground", editor_fg)?,
            panel_title_inactive_fg: pick("panelTitle.inactiveForeground", 0xFF9D_9D9D)?,
            status_bar_bg,
            status_bar_fg: pick("statusBar.foreground", editor_fg)?,
            status_bar_border: pick("statusBar.border", border_def)?,
            status_bar_remote_bg: pick("statusBarItem.remoteBackground", accent_def)?,
            status_bar_remote_fg: pick("statusBarItem.remoteForeground", 0xFFFF_FFFF)?,
            list_hover_bg: pick("list.hoverBackground", title_bar_bg)?,
            list_active_selection_bg: pick("list.activeSelectionBackground", accent_def)?,
            list_active_selection_fg: pick("list.activeSelectionForeground", 0xFFFF_FFFF)?,
            list_inactive_selection_bg: pick("list.inactiveSelectionBackground", by_kind(0xFF37_373D, 0xFFE4_E6F1))?,
            tree_indent_guide_fg: pick("tree.inactiveIndentGuidesStroke", by_kind(0x6658_5858, 0x66A9_A9A9))?,
            input_bg: pick("input.background", side_bar_bg)?,
            input_fg: pick("input.foreground", editor_fg)?,
            input_border: pick("input.border", border_def)?,
            focus_border: pick("focusBorder", accent_def)?,
            error_fg: pick("errorForeground", 0xFFF8_5149)?,
            warning_fg: pick("editorWarning.foreground", 0xFFCC_A700)?,
            git_added_fg: pick("gitDecoration.addedResourceForeground", by_kind(0xFF81_B88B, 0xFF58_7C0C))?,
            git_modified_fg: pick("gitDecoration.modifiedResourceForeground", by_kind(0xFFE2_C08D, 0xFF89_5503))?,
            git_deleted_fg: pick("gitDecoration.deletedResourceForeground", by_kind(0xFFC7_4E39, 0xFFAD_0707))?,
            git_untracked_fg: pick("gitDecoration.untrackedResourceForeground", by_kind(0xFF73_C991, 0xFF00_7100))?,
            quick_input_bg: pick("quickInput.background", by_kind(0xFF22_2222, 0xFFF8_F8F8))?,
            list_highlight_fg: pick("list.highlightForeground", by_kind(0xFF2A_AAFF, 0xFF00_66BF))?,
            symbol_function_fg: pick("symbolIcon.functionForeground", by_kind(0xFFB1_80D7, 0xFF65_2D90))?,
            symbol_class_fg: pick("symbolIcon.classForeground", by_kind(0xFFEE_9D28, 0xFFD6_7E00))?,
            symbol_type_fg: pick("symbolIcon.interfaceForeground", by_kind(0xFF75_BEFF, 0xFF00_7ACC))?,
            button_bg: pick("button.background", accent_def)?,
            button_fg: pick("button.foreground", 0xFFFF_FFFF)?,
            token_rules,
        })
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
