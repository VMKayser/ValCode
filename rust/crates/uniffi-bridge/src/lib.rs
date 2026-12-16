//! UniFFI FFI boundary exposing ValCode's Rust core to Kotlin/Android.
//!
//! Enforces Rule R-12: zero `unwrap()`/`expect()` across FFI calls; all failures
//! are surfaced as typed `ValCodeError` values.

use core_buffer::Document;
use core_languages::LanguageRegistry;
use core_syntax::{ThemeRegistry, WorkbenchThemeColors};
use std::sync::Arc;

uniffi::setup_scaffolding!();

/// Typed error exported across the FFI boundary.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum ValCodeError {
    #[error("language registry error: {detail}")]
    LanguageRegistry { detail: String },
    #[error("theme error: {detail}")]
    ThemeError { detail: String },
    #[error("buffer error: {detail}")]
    BufferError { detail: String },
}

/// Runtime metadata describing the active Rust core library.
#[derive(Debug, Clone, uniffi::Record)]
pub struct EngineInfo {
    pub core_version: String,
    pub target_arch: String,
    pub builtin_languages_count: u32,
    pub tree_sitter_count: u32,
    pub textmate_count: u32,
}

/// Resolved VS Code theme palette in Android ARGB (`0xAARRGGBB`) integer format.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ThemeTokens {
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

impl From<WorkbenchThemeColors> for ThemeTokens {
    fn from(c: WorkbenchThemeColors) -> Self {
        Self {
            name: c.name,
            is_dark: c.is_dark,
            title_bar_bg: c.title_bar_bg,
            title_bar_fg: c.title_bar_fg,
            title_bar_border: c.title_bar_border,
            activity_bar_bg: c.activity_bar_bg,
            activity_bar_fg: c.activity_bar_fg,
            activity_bar_inactive_fg: c.activity_bar_inactive_fg,
            activity_bar_border: c.activity_bar_border,
            activity_bar_active_border: c.activity_bar_active_border,
            activity_bar_badge_bg: c.activity_bar_badge_bg,
            activity_bar_badge_fg: c.activity_bar_badge_fg,
            side_bar_bg: c.side_bar_bg,
            side_bar_fg: c.side_bar_fg,
            side_bar_border: c.side_bar_border,
            side_bar_title_fg: c.side_bar_title_fg,
            editor_bg: c.editor_bg,
            editor_fg: c.editor_fg,
            editor_line_highlight_bg: c.editor_line_highlight_bg,
            editor_selection_bg: c.editor_selection_bg,
            editor_cursor_fg: c.editor_cursor_fg,
            editor_line_number_fg: c.editor_line_number_fg,
            editor_line_number_active_fg: c.editor_line_number_active_fg,
            editor_gutter_added_bg: c.editor_gutter_added_bg,
            editor_gutter_modified_bg: c.editor_gutter_modified_bg,
            editor_gutter_deleted_bg: c.editor_gutter_deleted_bg,
            tabs_bg: c.tabs_bg,
            tabs_border: c.tabs_border,
            tab_active_bg: c.tab_active_bg,
            tab_active_fg: c.tab_active_fg,
            tab_inactive_bg: c.tab_inactive_bg,
            tab_inactive_fg: c.tab_inactive_fg,
            tab_border: c.tab_border,
            tab_active_border_top: c.tab_active_border_top,
            breadcrumb_bg: c.breadcrumb_bg,
            breadcrumb_fg: c.breadcrumb_fg,
            panel_bg: c.panel_bg,
            panel_border: c.panel_border,
            panel_title_active_border: c.panel_title_active_border,
            panel_title_active_fg: c.panel_title_active_fg,
            panel_title_inactive_fg: c.panel_title_inactive_fg,
            status_bar_bg: c.status_bar_bg,
            status_bar_fg: c.status_bar_fg,
            status_bar_border: c.status_bar_border,
            status_bar_remote_bg: c.status_bar_remote_bg,
            status_bar_remote_fg: c.status_bar_remote_fg,
            list_hover_bg: c.list_hover_bg,
            list_active_selection_bg: c.list_active_selection_bg,
            list_active_selection_fg: c.list_active_selection_fg,
            input_bg: c.input_bg,
            input_fg: c.input_fg,
            input_border: c.input_border,
            focus_border: c.focus_border,
            error_fg: c.error_fg,
            warning_fg: c.warning_fg,
            button_bg: c.button_bg,
            button_fg: c.button_fg,
        }
    }
}

/// Summary of a language entry from `languages.toml` for dynamic UI rendering.
#[derive(Debug, Clone, uniffi::Record)]
pub struct LanguageSummary {
    pub id: String,
    pub name: String,
    pub tier: String,
    pub primary_extension: String,
    pub lsp_command: Option<String>,
}

/// Diagnostic probe verifying UTF-8, UTF-16, grapheme, and visual-column parity in Rust.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BufferProbeResult {
    pub line_count: u32,
    pub utf8_bytes: u32,
    pub utf16_units: u32,
    pub first_line_visual_cols: u32,
    pub first_line_graphemes: u32,
    pub line_ending: String,
}

/// Primary Phase 0 entry point wrapping ValCode's Rust engine modules.
#[derive(uniffi::Object)]
pub struct ValCodeEngine {
    languages: LanguageRegistry,
}

#[uniffi::export]
impl ValCodeEngine {
    /// Initializes the ValCode Rust engine with the built-in language registry.
    #[uniffi::constructor]
    pub fn new() -> Result<Arc<Self>, ValCodeError> {
        let languages = LanguageRegistry::builtin().map_err(|e| ValCodeError::LanguageRegistry {
            detail: e.to_string(),
        })?;
        Ok(Arc::new(Self { languages }))
    }

    /// Returns static build and catalog metrics for diagnostics.
    pub fn engine_info(&self) -> EngineInfo {
        let all = self.languages.all();
        let tree_sitter_count = all
            .iter()
            .filter(|l| l.tier == core_languages::LanguageTier::TreeSitter)
            .count() as u32;
        let textmate_count = all
            .iter()
            .filter(|l| l.tier == core_languages::LanguageTier::Textmate)
            .count() as u32;

        EngineInfo {
            core_version: env!("CARGO_PKG_VERSION").to_owned(),
            target_arch: std::env::consts::ARCH.to_owned(),
            builtin_languages_count: all.len() as u32,
            tree_sitter_count,
            textmate_count,
        }
    }

    /// Loads one of the built-in VS Code themes (`"Dark Modern"`, `"Light Modern"`).
    pub fn load_builtin_theme(&self, theme_name: String) -> Result<ThemeTokens, ValCodeError> {
        let colors =
            ThemeRegistry::load_builtin(&theme_name).map_err(|e| ValCodeError::ThemeError {
                detail: e.to_string(),
            })?;
        Ok(ThemeTokens::from(colors))
    }

    /// Lists all declarative languages configured in `languages.toml`.
    pub fn list_languages(&self) -> Vec<LanguageSummary> {
        self.languages
            .all()
            .iter()
            .map(|l| LanguageSummary {
                id: l.id.clone(),
                name: l.name.clone(),
                tier: l.tier.as_str().to_owned(),
                primary_extension: l
                    .extensions
                    .first()
                    .or_else(|| l.filenames.first())
                    .cloned()
                    .unwrap_or_default(),
                lsp_command: l.lsp.as_ref().map(|lsp| lsp.command.clone()),
            })
            .collect()
    }

    /// Detects the language id for a filename and optional first line.
    pub fn detect_language(&self, filename: String, first_line: Option<String>) -> String {
        self.languages
            .detect(&filename, first_line.as_deref())
            .to_owned()
    }

    /// Exercises `core-buffer` UTF-8 / UTF-16 / grapheme / visual-column invariants on `sample_text`.
    pub fn probe_buffer(&self, sample_text: String) -> Result<BufferProbeResult, ValCodeError> {
        let doc = Document::from_str(1, &sample_text);
        let (first_line_visual_cols, first_line_graphemes) = doc
            .first_line_metrics(4)
            .map_err(|e| ValCodeError::BufferError {
                detail: e.to_string(),
            })?;

        Ok(BufferProbeResult {
            line_count: doc.line_count() as u32,
            utf8_bytes: doc.utf8_byte_len() as u32,
            utf16_units: doc.utf16_len() as u32,
            first_line_visual_cols,
            first_line_graphemes,
            line_ending: match doc.line_ending() {
                core_buffer::LineEnding::Lf => "LF".to_owned(),
                core_buffer::LineEnding::Crlf => "CRLF".to_owned(),
            },
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_exposes_languages_themes_and_buffer_probe() {
        let engine = ValCodeEngine::new().expect("engine initializes");
        let info = engine.engine_info();
        assert!(info.builtin_languages_count >= 25);
        assert!(info.tree_sitter_count >= 18);

        let dark = engine.load_builtin_theme("Dark Modern".to_owned()).unwrap();
        assert!(dark.is_dark);
        assert_eq!(dark.editor_bg, 0xFF1F_1F1F);

        assert_eq!(
            engine.detect_language("src/main.rs".to_owned(), None),
            "rust"
        );

        let probe = engine
            .probe_buffer("\tHola ñ 🦀👨‍👩‍👧‍👦".to_owned())
            .unwrap();
        assert_eq!(probe.line_count, 1);
        assert!(probe.utf8_bytes > probe.utf16_units);
        assert_eq!(probe.first_line_graphemes, 10);
        assert_eq!(probe.line_ending, "LF");
    }
}
