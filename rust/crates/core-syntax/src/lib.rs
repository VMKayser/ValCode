//! VS Code theme parsing and syntax-color resolution (Rule R-09).

use serde::Deserialize;
use std::collections::HashMap;
use thiserror::Error;

const DARK_MODERN_JSON: &str = include_str!("../../../../assets/themes/dark_modern.json");
const LIGHT_MODERN_JSON: &str = include_str!("../../../../assets/themes/light_modern.json");

/// Errors produced when loading or parsing VS Code themes.
#[derive(Debug, Error)]
pub enum SyntaxError {
    #[error("unknown built-in theme: {0}")]
    UnknownTheme(String),
    #[error("failed to parse theme JSON: {0}")]
    InvalidJson(#[from] serde_json::Error),
    #[error("invalid VS Code hex color '{0}'")]
    InvalidHexColor(String),
}

#[derive(Deserialize)]
struct RawVsCodeTheme {
    name: String,
    #[serde(rename = "type")]
    theme_type: String,
    #[serde(default)]
    colors: HashMap<String, String>,
}

/// Complete Workbench + Editor ARGB (`0xAARRGGBB`) palette mapped from VS Code theme tokens.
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
    pub input_bg: u32,
    pub input_fg: u32,
    pub input_border: u32,
    pub focus_border: u32,
    pub error_fg: u32,
    pub warning_fg: u32,
    pub button_bg: u32,
    pub button_fg: u32,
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
            // VS Code encodes #RRGGBBAA whereas Android Compose expects 0xAARRGGBB.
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

/// Loader for built-in VS Code themes.
pub struct ThemeRegistry;

impl ThemeRegistry {
    /// Loads a built-in theme by name (`"Dark Modern"`, `"Light Modern"`, etc.).
    pub fn load_builtin(name: &str) -> Result<WorkbenchThemeColors, SyntaxError> {
        let normalized = name.trim().to_ascii_lowercase().replace('_', " ");
        let raw_json = match normalized.as_str() {
            "dark modern" | "dark" => DARK_MODERN_JSON,
            "light modern" | "light" => LIGHT_MODERN_JSON,
            _ => return Err(SyntaxError::UnknownTheme(name.to_owned())),
        };
        Self::from_json_str(raw_json)
    }

    /// Parses a VS Code theme JSON payload into resolved ARGB tokens with safe fallbacks.
    pub fn from_json_str(raw_json: &str) -> Result<WorkbenchThemeColors, SyntaxError> {
        let raw: RawVsCodeTheme = serde_json::from_str(raw_json)?;
        let is_dark = !raw.theme_type.eq_ignore_ascii_case("light");
        let base_bg = if is_dark { 0xFF1F_1F1F } else { 0xFFFF_FFFF };
        let chrome_bg = if is_dark { 0xFF18_1818 } else { 0xFFF8_F8F8 };
        let base_fg = if is_dark { 0xFFCC_CCCC } else { 0xFF3B_3B3B };
        let border_def = if is_dark { 0xFF2B_2B2B } else { 0xFFE5_E5E5 };
        let accent_def = if is_dark { 0xFF00_78D4 } else { 0xFF00_5FB8 };

        let pick = |key: &str, fallback: u32| -> Result<u32, SyntaxError> {
            match raw.colors.get(key) {
                Some(hex) => parse_vscode_hex_to_argb(hex),
                None => Ok(fallback),
            }
        };

        let editor_bg = pick("editor.background", base_bg)?;
        let editor_fg = pick("editor.foreground", base_fg)?;
        let title_bar_bg = pick("titleBar.activeBackground", chrome_bg)?;
        let side_bar_bg = pick("sideBar.background", chrome_bg)?;
        let status_bar_bg = pick("statusBar.background", chrome_bg)?;

        Ok(WorkbenchThemeColors {
            name: raw.name,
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
            input_bg: pick("input.background", side_bar_bg)?,
            input_fg: pick("input.foreground", editor_fg)?,
            input_border: pick("input.border", border_def)?,
            focus_border: pick("focusBorder", accent_def)?,
            error_fg: pick("errorForeground", 0xFFF8_5149)?,
            warning_fg: pick("editorWarning.foreground", 0xFFCC_A700)?,
            button_bg: pick("button.background", accent_def)?,
            button_fg: pick("button.foreground", 0xFFFF_FFFF)?,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_vscode_hex_formats_to_android_argb() {
        assert_eq!(parse_vscode_hex_to_argb("#1F1F1F").unwrap(), 0xFF1F_1F1F);
        assert_eq!(parse_vscode_hex_to_argb("#264F7880").unwrap(), 0x8026_4F78);
        assert_eq!(parse_vscode_hex_to_argb("#abc").unwrap(), 0xFFAA_BBCC);
        assert!(parse_vscode_hex_to_argb("1F1F1F").is_err());
        assert!(parse_vscode_hex_to_argb("#12345").is_err());
    }

    #[test]
    fn loads_builtin_dark_and_light_modern_themes() {
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        assert!(dark.is_dark);
        assert_eq!(dark.editor_bg, 0xFF1F_1F1F);
        assert_eq!(dark.activity_bar_bg, 0xFF18_1818);
        assert_eq!(dark.activity_bar_active_border, 0xFF00_78D4);

        let light = ThemeRegistry::load_builtin("light_modern").unwrap();
        assert!(!light.is_dark);
        assert_eq!(light.editor_bg, 0xFFFF_FFFF);
        assert_eq!(light.activity_bar_bg, 0xFFF8_F8F8);
        assert_eq!(light.activity_bar_active_border, 0xFF00_5FB8);
    }
}
