//! VS Code-compatible `settings.json` loader with layered precedence:
//! Built-in Defaults < Global settings.json < Workspace `.vscode/settings.json`.

use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;

use crate::icons::DEFAULT_ICON_THEME;

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct EditorSettings {
    #[serde(rename = "workbench.colorTheme")]
    pub color_theme: String,
    #[serde(rename = "workbench.iconTheme")]
    pub icon_theme: String,
    #[serde(rename = "editor.fontSize")]
    pub font_size: u32,
    #[serde(rename = "editor.tabSize")]
    pub tab_size: u32,
    #[serde(rename = "editor.insertSpaces")]
    pub insert_spaces: bool,
    #[serde(rename = "editor.wordWrap")]
    pub word_wrap: String,
    #[serde(rename = "editor.minimap.enabled")]
    pub minimap_enabled: bool,
    #[serde(rename = "editor.stickyScroll.enabled")]
    pub sticky_scroll_enabled: bool,
    #[serde(rename = "editor.bracketPairColorization.enabled")]
    pub bracket_pair_colorization: bool,
    #[serde(rename = "files.autoSave")]
    pub auto_save: String,
    #[serde(rename = "valcode.inputMode")]
    pub input_mode: String,
    /// Sugerencias y autocorrección del teclado en pantalla dentro del editor.
    #[serde(rename = "valcode.keyboardSuggestions")]
    pub keyboard_suggestions: bool,
}

impl Default for EditorSettings {
    fn default() -> Self {
        Self {
            color_theme: "Dark Modern".to_owned(),
            icon_theme: DEFAULT_ICON_THEME.to_owned(),
            font_size: 14,
            tab_size: 4,
            insert_spaces: true,
            word_wrap: "off".to_owned(),
            minimap_enabled: true,
            sticky_scroll_enabled: true,
            bracket_pair_colorization: true,
            auto_save: "afterDelay".to_owned(),
            input_mode: "auto".to_owned(),
            keyboard_suggestions: false,
        }
    }
}

#[derive(Deserialize)]
struct PartialSettings {
    #[serde(rename = "workbench.colorTheme")]
    color_theme: Option<String>,
    #[serde(rename = "workbench.iconTheme")]
    icon_theme: Option<String>,
    #[serde(rename = "editor.fontSize")]
    font_size: Option<u32>,
    #[serde(rename = "editor.tabSize")]
    tab_size: Option<u32>,
    #[serde(rename = "editor.insertSpaces")]
    insert_spaces: Option<bool>,
    #[serde(rename = "editor.wordWrap")]
    word_wrap: Option<String>,
    #[serde(rename = "editor.minimap.enabled")]
    minimap_enabled: Option<bool>,
    #[serde(rename = "editor.stickyScroll.enabled")]
    sticky_scroll_enabled: Option<bool>,
    #[serde(rename = "editor.bracketPairColorization.enabled")]
    bracket_pair_colorization: Option<bool>,
    #[serde(rename = "files.autoSave")]
    auto_save: Option<String>,
    #[serde(rename = "valcode.inputMode")]
    input_mode: Option<String>,
    #[serde(rename = "valcode.keyboardSuggestions")]
    keyboard_suggestions: Option<bool>,
}

impl EditorSettings {
    pub fn load_layered(global_path: Option<&Path>, workspace_root: Option<&Path>) -> Self {
        let mut merged = Self::default();
        if let Some(gp) = global_path {
            if let Ok(raw) = fs::read_to_string(gp) {
                merged.apply_json_str(&raw);
            }
        }
        if let Some(ws) = workspace_root {
            let ws_settings = ws.join(".vscode").join("settings.json");
            if let Ok(raw) = fs::read_to_string(ws_settings) {
                merged.apply_json_str(&raw);
            }
        }
        merged
    }

    pub fn apply_json_str(&mut self, json: &str) {
        if let Ok(p) = serde_json::from_str::<PartialSettings>(json) {
            if let Some(v) = p.color_theme { self.color_theme = v; }
            // El primer tema de iconos de ValCode, el mismo dibujo para todo, dejó su sitio a Seti.
            if let Some(v) = p.icon_theme.filter(|v| v != "codicons-default") { self.icon_theme = v; }
            if let Some(v) = p.font_size { self.font_size = v.clamp(8, 36); }
            if let Some(v) = p.tab_size { self.tab_size = v.clamp(1, 16); }
            if let Some(v) = p.insert_spaces { self.insert_spaces = v; }
            if let Some(v) = p.word_wrap { self.word_wrap = v; }
            if let Some(v) = p.minimap_enabled { self.minimap_enabled = v; }
            if let Some(v) = p.sticky_scroll_enabled { self.sticky_scroll_enabled = v; }
            if let Some(v) = p.bracket_pair_colorization { self.bracket_pair_colorization = v; }
            if let Some(v) = p.auto_save { self.auto_save = v; }
            if let Some(v) = p.input_mode { self.input_mode = v; }
            if let Some(v) = p.keyboard_suggestions { self.keyboard_suggestions = v; }
        }
    }

    /// Atomically persists settings as formatted VS Code `settings.json`.
    pub fn save_to_file(&self, path: &Path) -> std::io::Result<()> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        let mut json = serde_json::to_string_pretty(self)
            .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
        json.push('\n');
        let tmp = path.with_extension("json.tmp");
        fs::write(&tmp, json.as_bytes())?;
        fs::rename(tmp, path)?;
        Ok(())
    }
}
