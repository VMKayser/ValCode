//! UniFFI FFI boundary exposing ValCode's Rust core to Kotlin/Android.
//!
//! Enforces Rule R-01 (documents stay strictly in Rust), Rule R-02 (single
//! `get_viewport_frame` call per draw frame), and Rule R-12 (zero panics across FFI).

use core_buffer::{
    encoding::{
        line_byte_to_utf16, line_content_char_len, line_has_complex_scripts,
        line_utf16_to_visual_col, Utf16Col,
    },
    Document, MoveDirection,
};
use core_languages::LanguageRegistry;
use core_protocol::{
    decode_hex, generate_session_token, AgentClient, PtySpawnSpec, SysEnvInfo,
};
use core_syntax::{
    import_vsix_file, ByteStyleSpan, EditorSettings, TextMateDocCache, TextMateEngine,
    ThemeRegistry, TreeSitterDoc, TreeSitterRegistry, WorkbenchThemeColors, STYLE_BOLD,
};
use ignore::WalkBuilder;
use nucleo_matcher::{
    pattern::{CaseMatching, Normalization, Pattern},
    Config as NucleoConfig, Matcher, Utf32Str,
};
use std::collections::HashMap;
use std::fs;
use std::path::Path;
use std::sync::{Arc, Mutex};

uniffi::setup_scaffolding!();

/// Typed error exported across the FFI boundary (no field named `message`).
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum ValCodeError {
    #[error("language registry error: {detail}")]
    LanguageRegistry { detail: String },
    #[error("theme error: {detail}")]
    ThemeError { detail: String },
    #[error("buffer error: {detail}")]
    BufferError { detail: String },
    #[error("document not found: {detail}")]
    DocumentNotFound { detail: String },
    #[error("io error: {detail}")]
    IoError { detail: String },
    #[error("vsix error: {detail}")]
    VsixError { detail: String },
    #[error("termux agent error: {detail}")]
    AgentError { detail: String },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EngineInfo {
    pub core_version: String,
    pub target_arch: String,
    pub builtin_languages_count: u32,
    pub tree_sitter_count: u32,
    pub textmate_count: u32,
}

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

impl From<&WorkbenchThemeColors> for ThemeTokens {
    fn from(c: &WorkbenchThemeColors) -> Self {
        Self {
            name: c.name.clone(),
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

#[derive(Debug, Clone, uniffi::Record)]
pub struct LanguageSummary {
    pub id: String,
    pub name: String,
    pub tier: String,
    pub primary_extension: String,
    pub lsp_command: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct BufferProbeResult {
    pub line_count: u32,
    pub utf8_bytes: u32,
    pub utf16_units: u32,
    pub first_line_visual_cols: u32,
    pub first_line_graphemes: u32,
    pub line_ending: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ViewportQuery {
    pub doc_id: u64,
    pub first_line: u32,
    pub visible_lines: u32,
    pub first_visual_col: u32,
    pub max_visual_cols: u32,
    pub include_minimap: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct StyledSpan {
    pub start_col_utf16: u32,
    pub end_col_utf16: u32,
    pub fg_argb: u32,
    pub bg_argb: u32,
    pub style_flags: u8,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct RenderedLine {
    pub line_number: u32,
    pub text: String,
    pub horizontal_offset_utf16: u32,
    pub has_complex_scripts: bool,
    pub spans: Vec<StyledSpan>,
    pub git_marker: u8,
    pub fold_state: u8,
    pub has_breakpoint: bool,
    pub indent_guides_cols: Vec<u16>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct CursorVisual {
    pub line: u32,
    pub col_utf16: u32,
    pub visual_col: u32,
    pub is_primary: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SelectionRect {
    pub line: u32,
    pub start_col_utf16: u32,
    pub end_col_utf16: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FindMatchRect {
    pub line: u32,
    pub start_col_utf16: u32,
    pub end_col_utf16: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct MinimapRow {
    pub line_number: u32,
    pub density_mask: u64,
    pub dominant_argb: u32,
    pub marker: u8,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ViewportFrame {
    pub doc_version: u64,
    pub total_lines: u32,
    pub max_line_cols: u32,
    pub primary_line: u32,
    pub primary_visual_col: u32,
    pub breadcrumb_symbol: Option<String>,
    pub lines: Vec<RenderedLine>,
    pub cursors: Vec<CursorVisual>,
    pub selections: Vec<SelectionRect>,
    pub find_matches: Vec<FindMatchRect>,
    pub minimap_rows: Vec<MinimapRow>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DocumentMeta {
    pub doc_id: u64,
    pub title: String,
    pub path: Option<String>,
    pub language_id: String,
    pub is_dirty: bool,
    pub total_lines: u32,
    pub line_ending: String,
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum MoveDir {
    Left,
    Right,
    Up,
    Down,
    LineStart,
    LineEnd,
    DocStart,
    DocEnd,
    PageUp,
    PageDown,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum EditorAction {
    InsertText { text: String, timestamp_ms: u64 },
    SetComposing { text: String },
    FinishComposing,
    Backspace { timestamp_ms: u64 },
    DeleteForward { timestamp_ms: u64 },
    MoveCursor { dir: MoveDir, extend: bool, by_word: bool, page_lines: u32 },
    Undo,
    Redo,
    SelectAll,
    SelectNextOccurrence,
    ToggleComment { timestamp_ms: u64 },
    MoveLines { delta: i32, timestamp_ms: u64 },
    Indent { timestamp_ms: u64 },
    Outdent { timestamp_ms: u64 },
    ClickAt { line: u32, visual_col: u32, extend: bool, add_cursor: bool, click_count: u8 },
    ToggleFold { line: u32 },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DirEntry {
    pub name: String,
    pub path: String,
    pub is_dir: bool,
    pub size_bytes: u64,
    pub language_id: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct QuickOpenMatch {
    pub relative_path: String,
    pub full_path: String,
    pub score: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TextAroundCursor {
    pub before: String,
    pub after: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct VsixImportSummary {
    pub extension_name: String,
    pub imported_themes: Vec<String>,
    pub imported_grammars: Vec<String>,
    pub ignored_scripts_count: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct AgentStatusDto {
    pub connected: bool,
    pub port: u16,
    pub agent_version: String,
    pub pid: u32,
    pub home: String,
    pub prefix: String,
    pub shell: String,
    pub arch: String,
    pub ram_mb: u64,
    pub last_rtt_ms: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PtySessionDto {
    pub channel_id: u32,
    pub pid: u32,
    pub cwd: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct PtyOutputChunkDto {
    pub bytes: Vec<u8>,
    pub closed: bool,
    pub exit_code: Option<i32>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TermuxToolCheckDto {
    pub name: String,
    pub path: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EditorSettingsDto {
    pub color_theme: String,
    pub font_size: u32,
    pub tab_size: u32,
    pub insert_spaces: bool,
    pub word_wrap: String,
    pub minimap_enabled: bool,
    pub sticky_scroll_enabled: bool,
    pub bracket_pair_colorization: bool,
    pub auto_save: String,
    pub input_mode: String,
}

impl From<&EditorSettings> for EditorSettingsDto {
    fn from(s: &EditorSettings) -> Self {
        Self {
            color_theme: s.color_theme.clone(),
            font_size: s.font_size,
            tab_size: s.tab_size,
            insert_spaces: s.insert_spaces,
            word_wrap: s.word_wrap.clone(),
            minimap_enabled: s.minimap_enabled,
            sticky_scroll_enabled: s.sticky_scroll_enabled,
            bracket_pair_colorization: s.bracket_pair_colorization,
            auto_save: s.auto_save.clone(),
            input_mode: s.input_mode.clone(),
        }
    }
}

struct OpenDocumentEntry {
    doc: Document,
    title: String,
    language_id: String,
    ts_doc: Option<TreeSitterDoc>,
    tm_cache: TextMateDocCache,
    is_remote: bool,
    remote_mtime_ns: Option<u64>,
}

struct EngineState {
    next_doc_id: u64,
    languages: LanguageRegistry,
    themes: ThemeRegistry,
    active_theme: WorkbenchThemeColors,
    settings: EditorSettings,
    ts_registry: TreeSitterRegistry,
    tm_engine: TextMateEngine,
    docs: HashMap<u64, OpenDocumentEntry>,
    runtime: Arc<tokio::runtime::Runtime>,
    agent: Option<Arc<AgentClient>>,
    agent_port: u16,
    agent_env: Option<SysEnvInfo>,
    agent_last_rtt_ms: u64,
}

/// Thread-safe primary Rust engine exposed to Kotlin/Compose.
#[derive(uniffi::Object)]
pub struct ValCodeEngine {
    state: Mutex<EngineState>,
}

#[uniffi::export]
impl ValCodeEngine {
    #[uniffi::constructor]
    pub fn new() -> Result<Arc<Self>, ValCodeError> {
        let languages = LanguageRegistry::builtin().map_err(|e| ValCodeError::LanguageRegistry {
            detail: e.to_string(),
        })?;
        let themes = ThemeRegistry::new_with_builtins();
        let active_theme = themes.get("Dark Modern").map_err(|e| ValCodeError::ThemeError {
            detail: e.to_string(),
        })?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| ValCodeError::AgentError {
                detail: format!("failed to build tokio runtime: {e}"),
            })?;
        Ok(Arc::new(Self {
            state: Mutex::new(EngineState {
                next_doc_id: 1,
                languages,
                themes,
                active_theme,
                settings: EditorSettings::default(),
                ts_registry: TreeSitterRegistry::new(),
                tm_engine: TextMateEngine::new(),
                docs: HashMap::new(),
                runtime: Arc::new(runtime),
                agent: None,
                agent_port: 0,
                agent_env: None,
                agent_last_rtt_ms: 0,
            }),
        }))
    }

    pub fn engine_info(&self) -> EngineInfo {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let all = guard.languages.all();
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

    pub fn load_builtin_theme(&self, theme_name: String) -> Result<ThemeTokens, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let colors = guard.themes.get(&theme_name).map_err(|e| ValCodeError::ThemeError {
            detail: e.to_string(),
        })?;
        Ok(ThemeTokens::from(&colors))
    }

    pub fn list_themes(&self) -> Vec<String> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.themes.list_names()
    }

    pub fn set_theme(&self, name: String) -> Result<ThemeTokens, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let colors = guard.themes.get(&name).map_err(|e| ValCodeError::ThemeError {
            detail: e.to_string(),
        })?;
        guard.active_theme = colors.clone();
        guard.settings.color_theme = colors.name.clone();
        Ok(ThemeTokens::from(&colors))
    }

    pub fn import_vsix_file(
        &self,
        vsix_path: String,
        storage_dir: String,
    ) -> Result<VsixImportSummary, ValCodeError> {
        let dest = Path::new(&storage_dir);
        let report =
            import_vsix_file(Path::new(&vsix_path), dest).map_err(|e| ValCodeError::VsixError {
                detail: e.to_string(),
            })?;

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        for theme_file in &report.theme_paths {
            if let Ok(parsed) = ThemeRegistry::load_from_file(Path::new(theme_file), None) {
                guard.themes.register_theme(parsed);
            }
        }
        guard.tm_engine.load_extra_grammars_from_dir(dest);

        Ok(VsixImportSummary {
            extension_name: report.extension_name,
            imported_themes: report.imported_themes,
            imported_grammars: report.imported_grammars,
            ignored_scripts_count: report.ignored_scripts_count,
        })
    }

    pub fn list_languages(&self) -> Vec<LanguageSummary> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard
            .languages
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

    pub fn detect_language(&self, filename: String, first_line: Option<String>) -> String {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard
            .languages
            .detect(&filename, first_line.as_deref())
            .to_owned()
    }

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
            line_ending: doc.line_ending().label().to_owned(),
        })
    }

    pub fn open_file(&self, path: String) -> Result<DocumentMeta, ValCodeError> {
        let content = fs::read_to_string(&path).map_err(|e| ValCodeError::IoError {
            detail: format!("failed to read '{path}': {e}"),
        })?;
        let title = Path::new(&path)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(&path)
            .to_owned();
        self.open_internal(title, Some(path), content, None)
    }

    pub fn open_scratch(
        &self,
        name: String,
        content: String,
        language_hint: Option<String>,
    ) -> Result<DocumentMeta, ValCodeError> {
        self.open_internal(name, None, content, language_hint)
    }

    pub fn get_document_meta(&self, doc_id: u64) -> Result<DocumentMeta, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        Ok(meta_from_entry(entry))
    }

    pub fn save_document(&self, doc_id: u64) -> Result<DocumentMeta, ValCodeError> {
        let (path, text, is_remote, expected_mtime_ns, runtime, agent) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let path = entry
                .doc
                .file_path()
                .map(str::to_owned)
                .ok_or_else(|| ValCodeError::IoError {
                    detail: "scratch document has no file path".to_owned(),
                })?;
            (
                path,
                entry.doc.full_text(),
                entry.is_remote,
                entry.remote_mtime_ns,
                Arc::clone(&guard.runtime),
                guard.agent.clone(),
            )
        };

        let new_remote_mtime = if is_remote {
            let client = agent.ok_or_else(|| ValCodeError::AgentError {
                detail: "no hay conexión activa con valcode-agent para guardar archivo de Termux".into(),
            })?;
            let mtime = runtime
                .block_on(client.fs_write_atomic(&path, expected_mtime_ns, text.into_bytes()))
                .map_err(|e| ValCodeError::AgentError {
                    detail: format!("error guardando '{path}' en Termux: {e}"),
                })?;
            Some(mtime)
        } else {
            fs::write(&path, text.as_bytes()).map_err(|e| ValCodeError::IoError {
                detail: format!("failed to save '{path}': {e}"),
            })?;
            None
        };

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        if new_remote_mtime.is_some() {
            entry.remote_mtime_ns = new_remote_mtime;
        }
        entry.doc.mark_saved();
        Ok(meta_from_entry(entry))
    }

    pub fn save_document_as(&self, doc_id: u64, path: String) -> Result<DocumentMeta, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let text = {
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            entry.doc.full_text()
        };
        if let Some(parent) = Path::new(&path).parent() {
            let _ = fs::create_dir_all(parent);
        }
        fs::write(&path, text.as_bytes()).map_err(|e| ValCodeError::IoError {
            detail: format!("failed to save '{path}': {e}"),
        })?;
        let new_lang = {
            let first = text.lines().next();
            guard.languages.detect(&path, first).to_owned()
        };
        let ts_doc = guard.ts_registry.parse_document(&new_lang, &text);
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        entry.doc.set_file_path(Some(path.clone()));
        entry.title = Path::new(&path)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(&path)
            .to_owned();
        entry.language_id = new_lang;
        entry.ts_doc = ts_doc;
        entry.tm_cache = TextMateDocCache::default();
        entry.doc.mark_saved();
        Ok(meta_from_entry(entry))
    }

    pub fn close_document(&self, doc_id: u64) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.docs.remove(&doc_id).is_some()
    }

    pub fn apply_action(&self, doc_id: u64, action: EditorAction) -> Result<u64, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let tab_size = guard.settings.tab_size as u8;
        let insert_spaces = guard.settings.insert_spaces;

        let comment_prefix = {
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            guard
                .languages
                .by_id(&entry.language_id)
                .map(|l| l.comment_line.clone())
                .unwrap_or_else(|| "//".to_owned())
        };

        let mut text_mutated = false;
        let edited_line_hint = {
            let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let before_line = entry.doc.primary_cursor_position(tab_size as u32).0 as usize;
            match action {
                EditorAction::InsertText { text, timestamp_ms } => {
                    entry.doc.insert_text(&text, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::SetComposing { text } => {
                    entry.doc.set_composing_text(&text);
                    text_mutated = true;
                }
                EditorAction::FinishComposing => {
                    entry.doc.finish_composing_text();
                    text_mutated = true;
                }
                EditorAction::Backspace { timestamp_ms } => {
                    entry.doc.backspace(timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::DeleteForward { timestamp_ms } => {
                    entry.doc.delete_forward(timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::MoveCursor {
                    dir,
                    extend,
                    by_word,
                    page_lines,
                } => {
                    let mapped = match dir {
                        MoveDir::Left => MoveDirection::Left,
                        MoveDir::Right => MoveDirection::Right,
                        MoveDir::Up => MoveDirection::Up,
                        MoveDir::Down => MoveDirection::Down,
                        MoveDir::LineStart => MoveDirection::LineStart,
                        MoveDir::LineEnd => MoveDirection::LineEnd,
                        MoveDir::DocStart => MoveDirection::DocStart,
                        MoveDir::DocEnd => MoveDirection::DocEnd,
                        MoveDir::PageUp => MoveDirection::PageUp(page_lines),
                        MoveDir::PageDown => MoveDirection::PageDown(page_lines),
                    };
                    entry.doc.move_cursors(mapped, extend, by_word);
                }
                EditorAction::Undo => {
                    if entry.doc.undo() {
                        text_mutated = true;
                    }
                }
                EditorAction::Redo => {
                    if entry.doc.redo() {
                        text_mutated = true;
                    }
                }
                EditorAction::SelectAll => entry.doc.select_all(),
                EditorAction::SelectNextOccurrence => entry.doc.select_next_occurrence(),
                EditorAction::ToggleComment { timestamp_ms } => {
                    entry.doc.toggle_line_comment(&comment_prefix, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::MoveLines { delta, timestamp_ms } => {
                    entry.doc.move_lines(delta, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::Indent { timestamp_ms } => {
                    entry.doc.indent_lines(true, tab_size, insert_spaces, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::Outdent { timestamp_ms } => {
                    entry.doc.indent_lines(false, tab_size, insert_spaces, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::ClickAt {
                    line,
                    visual_col,
                    extend,
                    add_cursor,
                    click_count,
                } => {
                    entry.doc.click_at(
                        line,
                        visual_col,
                        tab_size as u32,
                        extend,
                        add_cursor,
                        click_count,
                    );
                }
                EditorAction::ToggleFold { line } => {
                    entry.doc.toggle_fold(line);
                }
            }
            before_line
        };

        if text_mutated {
            let full = guard
                .docs
                .get(&doc_id)
                .map(|e| e.doc.full_text())
                .unwrap_or_default();
            let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            entry.tm_cache.invalidate_from_line(edited_line_hint.saturating_sub(1));
            if let Some(ts_doc) = entry.ts_doc.as_mut() {
                // Borrow conflict avoided: split ts_registry before mutating entry
                let _ = ts_doc;
            }
            // Reparse Tree-sitter outside mutable doc borrow:
            if entry.ts_doc.is_some() {
                let lang_id = entry.language_id.clone();
                let new_ts = guard.ts_registry.parse_document(&lang_id, &full);
                if let Some(e) = guard.docs.get_mut(&doc_id) {
                    e.ts_doc = new_ts;
                }
            }
        }

        let ver = guard
            .docs
            .get(&doc_id)
            .map(|e| e.doc.version())
            .unwrap_or(0);
        Ok(ver)
    }

    /// Single batched FFI call building the entire visible viewport (Rule R-02).
    pub fn get_viewport_frame(&self, query: ViewportQuery) -> Result<ViewportFrame, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let theme = guard.active_theme.clone();
        let tab_size = guard.settings.tab_size.max(1);
        let bracket_colors_enabled = guard.settings.bracket_pair_colorization;

        // Determine if TextMate highlighting is needed for this doc
        let use_textmate = {
            let entry = guard.docs.get(&query.doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: query.doc_id.to_string(),
            })?;
            entry.ts_doc.is_none() && entry.language_id != "plaintext"
        };

        let total_lines = {
            let entry = guard.docs.get(&query.doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: query.doc_id.to_string(),
            })?;
            entry.doc.line_count() as u32
        };

        let first_line = query.first_line.min(total_lines.saturating_sub(1));
        let end_line = (first_line + query.visible_lines.max(1)).min(total_lines);

        // Compute TextMate lines upfront if Tier 2 applies
        let tm_spans_by_line: Option<Vec<Vec<ByteStyleSpan>>> = if use_textmate {
            let (lines_with_nl, lang_id, title) = {
                let entry = guard.docs.get(&query.doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                    detail: query.doc_id.to_string(),
                })?;
                let mut ls = Vec::with_capacity(end_line as usize);
                for idx in 0..end_line as usize {
                    let mut txt = entry.doc.line_text(idx).unwrap_or_default();
                    txt.push('\n');
                    ls.push(txt);
                }
                (ls, entry.language_id.clone(), entry.title.clone())
            };
            // Split borrows cleanly on EngineState
            let EngineState {
                ref tm_engine,
                ref mut docs,
                ..
            } = *guard;
            if let Some(entry) = docs.get_mut(&query.doc_id) {
                let syn = tm_engine.find_syntax(&lang_id, Some(&title));
                Some(tm_engine.highlight_lines(
                    syn,
                    &mut entry.tm_cache,
                    &lines_with_nl,
                    first_line as usize,
                    end_line as usize,
                    &theme,
                ))
            } else {
                None
            }
        } else {
            None
        };

        let entry = guard.docs.get(&query.doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: query.doc_id.to_string(),
        })?;

        let rope = entry.doc.rope();
        let start_byte = rope.line_to_byte(first_line as usize);
        let end_byte = if (end_line as usize) < rope.len_lines() {
            rope.line_to_byte(end_line as usize)
        } else {
            rope.len_bytes()
        };

        // Compute Tree-sitter byte spans for the visible byte range ONLY with zero full-file allocation
        let ts_spans = if let Some(ref ts_doc) = entry.ts_doc {
            guard.ts_registry.highlight_range_with_provider(
                ts_doc,
                RopeTextProvider(rope),
                start_byte,
                end_byte,
                &theme,
            )
        } else {
            Vec::new()
        };

        let foldable = entry
            .ts_doc
            .as_ref()
            .map(|d| d.foldable_lines(first_line, end_line))
            .unwrap_or_default();

        let (primary_line, _, primary_visual_col) = entry.doc.primary_cursor_position(tab_size);
        let primary_head = entry.doc.selections().primary().head.0;
        let breadcrumb_symbol = entry.ts_doc.as_ref().and_then(|d| {
            d.breadcrumb_symbol_with(primary_head, |s, e| {
                let s_c = rope.byte_to_char(s.min(rope.len_bytes()));
                let e_c = rope.byte_to_char(e.min(rope.len_bytes()).max(s_c));
                Some(rope.slice(s_c..e_c).to_string())
            })
        });

        let mut rendered_lines = Vec::with_capacity((end_line - first_line) as usize);
        let mut max_line_cols = 0u32;

        for line_num in first_line..end_line {
            let l_idx = line_num as usize;
            let line_slice = rope.line(l_idx);
            let content_chars = line_content_char_len(line_slice);
            let full_line_text = line_slice.slice(..content_chars).to_string();
            let line_start_abs = rope.line_to_byte(l_idx);
            let line_end_abs = line_start_abs + full_line_text.len();

            max_line_cols = max_line_cols.max(content_chars as u32);
            let complex = line_has_complex_scripts(&full_line_text);

            // Slice huge single lines (> 4096 chars) horizontally to avoid huge JNI transfers.
            let (display_text, horiz_utf16, byte_window_start, byte_window_end) =
                if full_line_text.len() > 4096 {
                    let approx_char_start = (query.first_visual_col as usize).saturating_sub(64);
                    let approx_char_end = (approx_char_start + query.max_visual_cols as usize + 256)
                        .min(content_chars);
                    let safe_start = approx_char_start.min(approx_char_end);
                    let sub = line_slice.slice(safe_start..approx_char_end).to_string();
                    let u16_off = line_slice.char_to_utf16_cu(safe_start) as u32;
                    let b_start = line_slice.char_to_byte(safe_start);
                    let b_end = line_slice.char_to_byte(approx_char_end);
                    (sub, u16_off, b_start, b_end)
                } else {
                    (full_line_text.clone(), 0u32, 0usize, full_line_text.len())
                };

            let line_byte_spans: Vec<ByteStyleSpan> = if let Some(ref tm_lines) = tm_spans_by_line {
                tm_lines
                    .get((line_num - first_line) as usize)
                    .cloned()
                    .unwrap_or_default()
            } else {
                ts_spans
                    .iter()
                    .filter(|s| s.end_byte > line_start_abs && s.start_byte < line_end_abs)
                    .map(|s| ByteStyleSpan {
                        start_byte: s.start_byte.saturating_sub(line_start_abs),
                        end_byte: (s.end_byte - line_start_abs).min(full_line_text.len()),
                        fg_argb: s.fg_argb,
                        style_flags: s.style_flags,
                    })
                    .collect()
            };

            let mut styled_spans = Vec::with_capacity(line_byte_spans.len());
            for bs in line_byte_spans {
                let s_b = bs.start_byte.max(byte_window_start);
                let e_b = bs.end_byte.min(byte_window_end);
                if s_b >= e_b {
                    continue;
                }
                let s_u16 = line_byte_to_utf16(line_slice, s_b)
                    .map(|u| u.0.saturating_sub(horiz_utf16))
                    .unwrap_or(0);
                let e_u16 = line_byte_to_utf16(line_slice, e_b)
                    .map(|u| u.0.saturating_sub(horiz_utf16))
                    .unwrap_or(s_u16);
                if s_u16 < e_u16 {
                    styled_spans.push(StyledSpan {
                        start_col_utf16: s_u16,
                        end_col_utf16: e_u16,
                        fg_argb: bs.fg_argb,
                        bg_argb: 0,
                        style_flags: bs.style_flags,
                    });
                }
            }

            if bracket_colors_enabled && display_text.len() <= 1024 {
                apply_bracket_highlights(&display_text, &mut styled_spans);
            }

            let indent_guides_cols = compute_indent_guides(&full_line_text, tab_size);
            let fold_state = if entry.doc.is_folded(line_num) {
                2
            } else if foldable.contains(&line_num) {
                1
            } else {
                0
            };

            rendered_lines.push(RenderedLine {
                line_number: line_num,
                text: display_text,
                horizontal_offset_utf16: horiz_utf16,
                has_complex_scripts: complex,
                spans: styled_spans,
                git_marker: 0,
                fold_state,
                has_breakpoint: false,
                indent_guides_cols,
            });
        }

        // Cursors & Selections inside or relevant to viewport
        let sels = entry.doc.selections();
        let mut cursors = Vec::with_capacity(sels.ranges.len());
        let mut selection_rects = Vec::new();

        for (idx, sel) in sels.ranges.iter().enumerate() {
            let (head_l, head_b) = entry.doc.byte_to_line_col(sel.head.0);
            let h_slice = rope.line(head_l);
            let h_utf16 = line_byte_to_utf16(h_slice, head_b).map(|u| u.0).unwrap_or(0);
            let h_vis = line_utf16_to_visual_col(h_slice, Utf16Col(h_utf16), tab_size)
                .map(|v| v.0)
                .unwrap_or(h_utf16);
            cursors.push(CursorVisual {
                line: head_l as u32,
                col_utf16: h_utf16,
                visual_col: h_vis,
                is_primary: idx == sels.primary_index,
            });

            if !sel.is_empty() {
                let (s_line, s_b) = entry.doc.byte_to_line_col(sel.start());
                let (e_line, e_b) = entry.doc.byte_to_line_col(sel.end());
                let vis_s = s_line.max(first_line as usize);
                let vis_e = e_line.min(end_line.saturating_sub(1) as usize);
                for l in vis_s..=vis_e {
                    let l_slice = rope.line(l);
                    let content_len_b =
                        l_slice.char_to_byte(line_content_char_len(l_slice));
                    let start_col_b = if l == s_line { s_b } else { 0 };
                    let end_col_b = if l == e_line { e_b } else { content_len_b };
                    let start_u16 = line_byte_to_utf16(l_slice, start_col_b).map(|u| u.0).unwrap_or(0);
                    let end_u16 = line_byte_to_utf16(l_slice, end_col_b).map(|u| u.0).unwrap_or(start_u16);
                    let end_visual_rect = if l < e_line && start_u16 == end_u16 {
                        end_u16 + 1
                    } else {
                        end_u16
                    };
                    if end_visual_rect > start_u16 {
                        selection_rects.push(SelectionRect {
                            line: l as u32,
                            start_col_utf16: start_u16,
                            end_col_utf16: end_visual_rect,
                        });
                    }
                }
            }
        }

        // Find match rects in viewport
        let mut find_match_rects = Vec::new();
        for &(ms, me) in entry.doc.find_matches() {
            if me < start_byte || ms > end_byte {
                continue;
            }
            let (ml, sb) = entry.doc.byte_to_line_col(ms);
            let (el, eb) = entry.doc.byte_to_line_col(me);
            if ml == el && ml >= first_line as usize && (ml as u32) < end_line {
                let l_slice = rope.line(ml);
                let s_u16 = line_byte_to_utf16(l_slice, sb).map(|u| u.0).unwrap_or(0);
                let e_u16 = line_byte_to_utf16(l_slice, eb).map(|u| u.0).unwrap_or(s_u16);
                if e_u16 > s_u16 {
                    find_match_rects.push(FindMatchRect {
                        line: ml as u32,
                        start_col_utf16: s_u16,
                        end_col_utf16: e_u16,
                    });
                }
            }
        }

        // Minimap density sampling (64-bit column mask)
        let mut minimap_rows = Vec::new();
        if query.include_minimap {
            let mm_end = (first_line + 160).min(total_lines);
            minimap_rows.reserve((mm_end - first_line) as usize);
            for line_num in first_line..mm_end {
                let line_slice = rope.line(line_num as usize);
                let content_len = line_content_char_len(line_slice).min(64);
                let mut mask = 0u64;
                for (col, ch) in line_slice.slice(..content_len).chars().enumerate() {
                    if !ch.is_whitespace() {
                        mask |= 1u64 << col;
                    }
                }
                let dominant = rendered_lines
                    .get((line_num - first_line) as usize)
                    .and_then(|rl| rl.spans.first().map(|s| s.fg_argb))
                    .unwrap_or(theme.editor_fg);
                minimap_rows.push(MinimapRow {
                    line_number: line_num,
                    density_mask: mask,
                    dominant_argb: dominant,
                    marker: 0,
                });
            }
        }

        Ok(ViewportFrame {
            doc_version: entry.doc.version(),
            total_lines,
            max_line_cols: max_line_cols.max(80),
            primary_line,
            primary_visual_col,
            breadcrumb_symbol,
            lines: rendered_lines,
            cursors,
            selections: selection_rects,
            find_matches: find_match_rects,
            minimap_rows,
        })
    }

    pub fn get_selected_text(&self, doc_id: u64) -> Result<String, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        Ok(entry.doc.selected_text())
    }

    pub fn get_text_around_cursor(
        &self,
        doc_id: u64,
        max_utf16: u32,
    ) -> Result<TextAroundCursor, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        let (before, after) = entry.doc.text_around_primary_cursor(max_utf16 as usize);
        Ok(TextAroundCursor { before, after })
    }

    pub fn find_in_document(
        &self,
        doc_id: u64,
        query: String,
        case_sensitive: bool,
    ) -> Result<u32, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        Ok(entry.doc.find_all(&query, case_sensitive))
    }

    pub fn replace_in_document(
        &self,
        doc_id: u64,
        query: String,
        replacement: String,
        case_sensitive: bool,
        replace_all: bool,
        timestamp_ms: u64,
    ) -> Result<u32, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let (replaced, full_text, lang_id) = {
            let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let count = entry.doc.replace_matches(
                &query,
                &replacement,
                case_sensitive,
                replace_all,
                timestamp_ms,
            );
            (count, entry.doc.full_text(), entry.language_id.clone())
        };
        if replaced > 0 {
            let new_ts = guard.ts_registry.parse_document(&lang_id, &full_text);
            if let Some(entry) = guard.docs.get_mut(&doc_id) {
                entry.ts_doc = new_ts;
                entry.tm_cache = TextMateDocCache::default();
            }
        }
        Ok(replaced)
    }

    pub fn list_directory(
        &self,
        path: String,
        show_hidden: bool,
    ) -> Result<Vec<DirEntry>, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let read_dir = fs::read_dir(&path).map_err(|e| ValCodeError::IoError {
            detail: format!("cannot read dir '{path}': {e}"),
        })?;

        let mut entries = Vec::new();
        for item in read_dir {
            let Ok(entry) = item else { continue };
            let file_name = entry.file_name().to_string_lossy().into_owned();
            if !show_hidden && file_name.starts_with('.') && file_name != ".vscode" {
                continue;
            }
            let meta = entry.metadata();
            let is_dir = meta.as_ref().map(|m| m.is_dir()).unwrap_or(false);
            let size_bytes = meta.as_ref().map(|m| m.len()).unwrap_or(0);
            let language_id = if is_dir {
                String::new()
            } else {
                guard.languages.detect(&file_name, None).to_owned()
            };
            entries.push(DirEntry {
                name: file_name,
                path: entry.path().to_string_lossy().into_owned(),
                is_dir,
                size_bytes,
                language_id,
            });
        }

        entries.sort_by(|a, b| {
            b.is_dir
                .cmp(&a.is_dir)
                .then_with(|| a.name.to_ascii_lowercase().cmp(&b.name.to_ascii_lowercase()))
        });
        Ok(entries)
    }

    pub fn create_file(&self, path: String) -> Result<(), ValCodeError> {
        if let Some(parent) = Path::new(&path).parent() {
            fs::create_dir_all(parent).map_err(|e| ValCodeError::IoError {
                detail: e.to_string(),
            })?;
        }
        fs::OpenOptions::new()
            .create_new(true)
            .write(true)
            .open(&path)
            .map_err(|e| ValCodeError::IoError {
                detail: format!("failed to create file '{path}': {e}"),
            })?;
        Ok(())
    }

    pub fn create_dir(&self, path: String) -> Result<(), ValCodeError> {
        fs::create_dir_all(&path).map_err(|e| ValCodeError::IoError {
            detail: format!("failed to create dir '{path}': {e}"),
        })
    }

    pub fn rename_path(&self, from: String, to: String) -> Result<(), ValCodeError> {
        fs::rename(&from, &to).map_err(|e| ValCodeError::IoError {
            detail: format!("failed to rename '{from}' -> '{to}': {e}"),
        })
    }

    pub fn delete_path(&self, path: String) -> Result<(), ValCodeError> {
        let p = Path::new(&path);
        if p.is_dir() {
            fs::remove_dir_all(p)
        } else {
            fs::remove_file(p)
        }
        .map_err(|e| ValCodeError::IoError {
            detail: format!("failed to delete '{path}': {e}"),
        })
    }

    pub fn quick_open_search(
        &self,
        workspace_root: String,
        query: String,
        max_results: u32,
    ) -> Result<Vec<QuickOpenMatch>, ValCodeError> {
        let root = Path::new(&workspace_root);
        if !root.is_dir() {
            return Err(ValCodeError::IoError {
                detail: format!("workspace root not a directory: '{workspace_root}'"),
            });
        }

        let mut files = Vec::new();
        for dent in WalkBuilder::new(root).hidden(false).max_depth(Some(8)).build() {
            let Ok(entry) = dent else { continue };
            if !entry.file_type().map(|ft| ft.is_file()).unwrap_or(false) {
                continue;
            }
            let full = entry.path();
            if full.components().any(|c| c.as_os_str() == ".git") {
                continue;
            }
            let rel = full
                .strip_prefix(root)
                .unwrap_or(full)
                .to_string_lossy()
                .into_owned();
            files.push((rel, full.to_string_lossy().into_owned()));
            if files.len() >= 10_000 {
                break;
            }
        }

        let cap = max_results.max(1) as usize;
        if query.trim().is_empty() {
            files.sort_by(|a, b| a.0.cmp(&b.0));
            return Ok(files
                .into_iter()
                .take(cap)
                .map(|(relative_path, full_path)| QuickOpenMatch {
                    relative_path,
                    full_path,
                    score: 1,
                })
                .collect());
        }

        let mut matcher = Matcher::new(NucleoConfig::DEFAULT.match_paths());
        let pattern = Pattern::parse(&query, CaseMatching::Smart, Normalization::Smart);
        let mut buf = Vec::new();
        let mut scored = Vec::new();

        for (rel, full) in files {
            let haystack = Utf32Str::new(&rel, &mut buf);
            if let Some(score) = pattern.score(haystack, &mut matcher) {
                scored.push(QuickOpenMatch {
                    relative_path: rel,
                    full_path: full,
                    score,
                });
            }
        }

        scored.sort_by(|a, b| b.score.cmp(&a.score).then_with(|| a.relative_path.cmp(&b.relative_path)));
        scored.truncate(cap);
        Ok(scored)
    }

    pub fn load_settings(
        &self,
        global_path: Option<String>,
        workspace_root: Option<String>,
    ) -> EditorSettingsDto {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let merged = EditorSettings::load_layered(
            global_path.as_deref().map(Path::new),
            workspace_root.as_deref().map(Path::new),
        );
        if let Ok(theme) = guard.themes.get(&merged.color_theme) {
            guard.active_theme = theme;
        }
        guard.settings = merged.clone();
        EditorSettingsDto::from(&merged)
    }

    pub fn update_settings(&self, dto: EditorSettingsDto) {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.settings = EditorSettings {
            color_theme: dto.color_theme,
            font_size: dto.font_size.clamp(8, 36),
            tab_size: dto.tab_size.clamp(1, 16),
            insert_spaces: dto.insert_spaces,
            word_wrap: dto.word_wrap,
            minimap_enabled: dto.minimap_enabled,
            sticky_scroll_enabled: dto.sticky_scroll_enabled,
            bracket_pair_colorization: dto.bracket_pair_colorization,
            auto_save: dto.auto_save,
            input_mode: dto.input_mode,
        };
    }

    fn open_internal(
        &self,
        title: String,
        path: Option<String>,
        content: String,
        language_hint: Option<String>,
    ) -> Result<DocumentMeta, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(ref p) = path {
            if let Some(existing) = guard
                .docs
                .values()
                .find(|e| e.doc.file_path() == Some(p.as_str()))
            {
                return Ok(meta_from_entry(existing));
            }
        }

        let doc_id = guard.next_doc_id;
        guard.next_doc_id += 1;

        let first_line = content.lines().next();
        let language_id = language_hint.unwrap_or_else(|| {
            guard
                .languages
                .detect(path.as_deref().unwrap_or(&title), first_line)
                .to_owned()
        });

        let mut doc = Document::from_str(doc_id, &content);
        doc.set_file_path(path);
        let ts_doc = guard.ts_registry.parse_document(&language_id, &content);

        let entry = OpenDocumentEntry {
            doc,
            title,
            language_id,
            ts_doc,
            tm_cache: TextMateDocCache::default(),
            is_remote: false,
            remote_mtime_ns: None,
        };
        let meta = meta_from_entry(&entry);
        guard.docs.insert(doc_id, entry);
        Ok(meta)
    }

    pub fn termux_generate_session_hex(&self) -> Result<String, ValCodeError> {
        let (_bytes, hex) = generate_session_token().map_err(|e| ValCodeError::AgentError {
            detail: e.to_string(),
        })?;
        Ok(hex)
    }

    pub fn termux_connect_agent(
        &self,
        port: u16,
        session_hex: String,
    ) -> Result<AgentStatusDto, ValCodeError> {
        let key = decode_hex(&session_hex).map_err(|e| ValCodeError::AgentError {
            detail: e.to_string(),
        })?;
        let runtime = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            Arc::clone(&guard.runtime)
        };

        let addr = format!("127.0.0.1:{port}");
        let (client, env, rtt) = runtime
            .block_on(async move {
                let client = AgentClient::connect(&addr, &key).await?;
                let rtt = client.ping().await?;
                let env = client.env_info().await?;
                Ok::<_, core_protocol::ProtocolError>((client, env, rtt))
            })
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;

        let dto = AgentStatusDto {
            connected: true,
            port,
            agent_version: env.agent_version.clone(),
            pid: env.pid,
            home: env.home.clone(),
            prefix: env.prefix.clone(),
            shell: env.shell.clone(),
            arch: env.arch.clone(),
            ram_mb: env.ram_mb,
            last_rtt_ms: rtt,
        };

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.agent = Some(client);
        guard.agent_port = port;
        guard.agent_env = Some(env);
        guard.agent_last_rtt_ms = rtt;
        Ok(dto)
    }

    pub fn termux_disconnect_agent(&self, shutdown_remote: bool) {
        let (runtime, client) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.agent_port = 0;
            guard.agent_env = None;
            guard.agent_last_rtt_ms = 0;
            (Arc::clone(&guard.runtime), guard.agent.take())
        };
        if shutdown_remote {
            if let Some(c) = client {
                let _ = runtime.block_on(c.shutdown("client-disconnect"));
            }
        }
    }

    pub fn termux_get_status(&self) -> AgentStatusDto {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let connected = guard
            .agent
            .as_ref()
            .map(|c| c.is_connected())
            .unwrap_or(false);
        if let (true, Some(env)) = (connected, guard.agent_env.as_ref()) {
            AgentStatusDto {
                connected: true,
                port: guard.agent_port,
                agent_version: env.agent_version.clone(),
                pid: env.pid,
                home: env.home.clone(),
                prefix: env.prefix.clone(),
                shell: env.shell.clone(),
                arch: env.arch.clone(),
                ram_mb: env.ram_mb,
                last_rtt_ms: guard.agent_last_rtt_ms,
            }
        } else {
            AgentStatusDto {
                connected: false,
                port: 0,
                agent_version: String::new(),
                pid: 0,
                home: String::new(),
                prefix: String::new(),
                shell: String::new(),
                arch: String::new(),
                ram_mb: 0,
                last_rtt_ms: 0,
            }
        }
    }

    pub fn termux_ping_agent(&self) -> Result<AgentStatusDto, ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        let rtt = runtime
            .block_on(client.ping())
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.agent_last_rtt_ms = rtt;
        }
        Ok(self.termux_get_status())
    }

    pub fn termux_list_directory(
        &self,
        path: String,
        show_hidden: bool,
    ) -> Result<Vec<DirEntry>, ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        let raw_entries = runtime
            .block_on(client.fs_list_dir(&path, show_hidden))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;

        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let mut entries: Vec<DirEntry> = raw_entries
            .into_iter()
            .map(|e| {
                let language_id = if e.is_dir {
                    String::new()
                } else {
                    guard.languages.detect(&e.name, None).to_owned()
                };
                DirEntry {
                    name: e.name,
                    path: e.path,
                    is_dir: e.is_dir,
                    size_bytes: e.size,
                    language_id,
                }
            })
            .collect();
        entries.sort_by(|a, b| {
            b.is_dir
                .cmp(&a.is_dir)
                .then_with(|| a.name.to_ascii_lowercase().cmp(&b.name.to_ascii_lowercase()))
        });
        Ok(entries)
    }

    pub fn termux_open_file(&self, remote_path: String) -> Result<DocumentMeta, ValCodeError> {
        {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if let Some(existing) = guard
                .docs
                .values()
                .find(|e| e.doc.file_path() == Some(remote_path.as_str()))
            {
                return Ok(meta_from_entry(existing));
            }
        }
        let (runtime, client) = self.require_agent()?;
        let snap = runtime
            .block_on(client.fs_read_all(&remote_path))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        let content = String::from_utf8(snap.bytes).map_err(|_| ValCodeError::AgentError {
            detail: format!("archivo binario no UTF-8: '{remote_path}'"),
        })?;
        let title = Path::new(&remote_path)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(&remote_path)
            .to_owned();
        let meta = self.open_internal(title, Some(remote_path), content, None)?;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(entry) = guard.docs.get_mut(&meta.doc_id) {
            entry.is_remote = true;
            entry.remote_mtime_ns = Some(snap.mtime_ns);
        }
        Ok(meta)
    }

    pub fn termux_which_tools(
        &self,
        binaries: Vec<String>,
    ) -> Result<Vec<TermuxToolCheckDto>, ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        let map = runtime
            .block_on(client.proc_which(binaries))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        Ok(map
            .into_iter()
            .map(|(name, path)| TermuxToolCheckDto { name, path })
            .collect())
    }

    pub fn pty_spawn_shell(
        &self,
        cwd: Option<String>,
        cols: u16,
        rows: u16,
    ) -> Result<PtySessionDto, ValCodeError> {
        let (runtime, client, default_home) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let client = guard.agent.as_ref().filter(|c| c.is_connected()).cloned().ok_or_else(|| {
                ValCodeError::AgentError {
                    detail: "Termux agent no conectado".into(),
                }
            })?;
            let home = guard
                .agent_env
                .as_ref()
                .map(|e| e.home.clone())
                .unwrap_or_else(|| "/data/data/com.termux/files/home".into());
            (Arc::clone(&guard.runtime), client, home)
        };

        let effective_cwd = cwd.unwrap_or(default_home);
        let spawned = runtime
            .block_on(client.spawn_buffered_pty(PtySpawnSpec {
                cmd: None,
                args: Vec::new(),
                cwd: effective_cwd.clone(),
                env: Default::default(),
                cols: cols.max(10),
                rows: rows.max(4),
            }))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;

        Ok(PtySessionDto {
            channel_id: spawned.channel_id,
            pid: spawned.pid,
            cwd: effective_cwd,
        })
    }

    pub fn pty_write(&self, channel_id: u32, data: Vec<u8>) -> Result<(), ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.write_stream(channel_id, data))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })
    }

    pub fn pty_resize(&self, channel_id: u32, cols: u16, rows: u16) -> Result<(), ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.resize_pty(channel_id, cols.max(10), rows.max(4)))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })
    }

    pub fn pty_signal(&self, channel_id: u32, signal: i32) -> Result<(), ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.signal_pty(channel_id, signal))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })
    }

    pub fn pty_poll_output(&self, channel_id: u32) -> PtyOutputChunkDto {
        let client = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.agent.clone()
        };
        match client {
            Some(c) => {
                let poll = c.poll_pty_output(channel_id);
                PtyOutputChunkDto {
                    bytes: poll.bytes,
                    closed: poll.closed,
                    exit_code: poll.exit_code,
                }
            }
            None => PtyOutputChunkDto {
                bytes: Vec::new(),
                closed: true,
                exit_code: None,
            },
        }
    }

    pub fn pty_close(&self, channel_id: u32) {
        let client_pair = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.agent.clone().map(|c| (Arc::clone(&guard.runtime), c))
        };
        if let Some((runtime, client)) = client_pair {
            let _ = runtime.block_on(client.close_stream(channel_id));
        }
    }
}

impl ValCodeEngine {
    fn require_agent(&self) -> Result<(Arc<tokio::runtime::Runtime>, Arc<AgentClient>), ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let client = guard
            .agent
            .as_ref()
            .filter(|c| c.is_connected())
            .cloned()
            .ok_or_else(|| ValCodeError::AgentError {
                detail: "Termux agent no conectado".into(),
            })?;
        Ok((Arc::clone(&guard.runtime), client))
    }
}

fn meta_from_entry(entry: &OpenDocumentEntry) -> DocumentMeta {
    DocumentMeta {
        doc_id: entry.doc.id(),
        title: entry.title.clone(),
        path: entry.doc.file_path().map(str::to_owned),
        language_id: entry.language_id.clone(),
        is_dirty: entry.doc.is_dirty(),
        total_lines: entry.doc.line_count() as u32,
        line_ending: entry.doc.line_ending().label().to_owned(),
    }
}

struct RopeTextProvider<'a>(&'a ropey::Rope);

struct RopeNodeChunks<'a> {
    chunks: ropey::iter::Chunks<'a>,
    offset_in_first: usize,
    remaining_bytes: usize,
}

impl<'a> Iterator for RopeNodeChunks<'a> {
    type Item = &'a [u8];

    fn next(&mut self) -> Option<Self::Item> {
        if self.remaining_bytes == 0 {
            return None;
        }
        let chunk = self.chunks.next()?;
        let bytes = chunk.as_bytes();
        let start = self.offset_in_first.min(bytes.len());
        self.offset_in_first = 0;
        let slice = &bytes[start..];
        let take = slice.len().min(self.remaining_bytes);
        self.remaining_bytes -= take;
        Some(&slice[..take])
    }
}

impl<'a> tree_sitter::TextProvider<&'a [u8]> for RopeTextProvider<'a> {
    type I = RopeNodeChunks<'a>;

    fn text(&mut self, node: tree_sitter::Node) -> Self::I {
        let start = node.start_byte().min(self.0.len_bytes());
        let end = node.end_byte().min(self.0.len_bytes()).max(start);
        let (chunks, chunk_byte_idx, _, _) = self.0.chunks_at_byte(start);
        RopeNodeChunks {
            chunks,
            offset_in_first: start.saturating_sub(chunk_byte_idx),
            remaining_bytes: end - start,
        }
    }
}

fn compute_indent_guides(line_text: &str, tab_size: u32) -> Vec<u16> {
    let tab = tab_size.max(1);
    let mut cols = 0u32;
    for ch in line_text.chars() {
        match ch {
            ' ' => cols += 1,
            '\t' => cols += tab - (cols % tab),
            _ => break,
        }
    }
    let mut guides = Vec::new();
    let mut c = tab;
    while c <= cols {
        guides.push((c - tab) as u16);
        c += tab;
    }
    guides
}

fn apply_bracket_highlights(text: &str, spans: &mut Vec<StyledSpan>) {
    const BRACKET_PALETTE: [u32; 3] = [0xFFFF_D700, 0xFFDA_70D6, 0xFF17_9FFF];
    let mut depth = 0usize;
    let mut bracket_spans = Vec::new();
    for (utf16_idx, ch) in text.encode_utf16().enumerate() {
        match ch as u8 as char {
            '(' | '[' | '{' if ch < 128 => {
                let color = BRACKET_PALETTE[depth % BRACKET_PALETTE.len()];
                depth += 1;
                bracket_spans.push(StyledSpan {
                    start_col_utf16: utf16_idx as u32,
                    end_col_utf16: utf16_idx as u32 + 1,
                    fg_argb: color,
                    bg_argb: 0,
                    style_flags: STYLE_BOLD,
                });
            }
            ')' | ']' | '}' if ch < 128 => {
                depth = depth.saturating_sub(1);
                let color = BRACKET_PALETTE[depth % BRACKET_PALETTE.len()];
                bracket_spans.push(StyledSpan {
                    start_col_utf16: utf16_idx as u32,
                    end_col_utf16: utf16_idx as u32 + 1,
                    fg_argb: color,
                    bg_argb: 0,
                    style_flags: STYLE_BOLD,
                });
            }
            _ => {}
        }
    }
    if bracket_spans.is_empty() {
        return;
    }
    // Keep bracket colors simple by splitting only non-overlapping or appending where unstyled.
    for bs in bracket_spans {
        if !spans
            .iter()
            .any(|s| s.start_col_utf16 <= bs.start_col_utf16 && s.end_col_utf16 >= bs.end_col_utf16)
        {
            spans.push(bs);
        }
    }
    spans.sort_by_key(|s| s.start_col_utf16);
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use tempfile::tempdir;
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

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

    #[test]
    fn viewport_frame_highlights_tier1_rust_python_and_tier2_lua() {
        let engine = ValCodeEngine::new().unwrap();

        let rust_meta = engine
            .open_scratch(
                "main.rs".to_owned(),
                "pub fn hola() {\n    let x = \"ValCode\";\n}\n".to_owned(),
                None,
            )
            .unwrap();
        let frame = engine
            .get_viewport_frame(ViewportQuery {
                doc_id: rust_meta.doc_id,
                first_line: 0,
                visible_lines: 10,
                first_visual_col: 0,
                max_visual_cols: 120,
                include_minimap: true,
            })
            .unwrap();
        assert!(!frame.lines[0].spans.is_empty());
        assert_eq!(frame.lines[0].fold_state, 1);
        assert!(!frame.minimap_rows.is_empty());

        let py_meta = engine
            .open_scratch(
                "app.py".to_owned(),
                "def saludar(nombre):\n    return f'Hola {nombre}'\n".to_owned(),
                None,
            )
            .unwrap();
        let py_frame = engine
            .get_viewport_frame(ViewportQuery {
                doc_id: py_meta.doc_id,
                first_line: 0,
                visible_lines: 10,
                first_visual_col: 0,
                max_visual_cols: 120,
                include_minimap: false,
            })
            .unwrap();
        assert!(!py_frame.lines[0].spans.is_empty());

        let lua_meta = engine
            .open_scratch(
                "init.lua".to_owned(),
                "local function ok()\n  return 42\nend\n".to_owned(),
                None,
            )
            .unwrap();
        let lua_frame = engine
            .get_viewport_frame(ViewportQuery {
                doc_id: lua_meta.doc_id,
                first_line: 0,
                visible_lines: 10,
                first_visual_col: 0,
                max_visual_cols: 120,
                include_minimap: false,
            })
            .unwrap();
        assert!(!lua_frame.lines[0].spans.is_empty());
    }

    #[test]
    fn quick_open_find_edit_and_vsix_import_work() {
        let dir = tempdir().unwrap();
        fs::create_dir_all(dir.path().join("src")).unwrap();
        fs::write(dir.path().join("src/main.rs"), "fn alpha() {}\nfn beta() {}\n").unwrap();
        fs::write(dir.path().join("README.md"), "# Demo\n").unwrap();

        let engine = ValCodeEngine::new().unwrap();
        let matches = engine
            .quick_open_search(dir.path().to_string_lossy().into_owned(), "mainrs".to_owned(), 10)
            .unwrap();
        assert_eq!(matches.len(), 1);
        assert!(matches[0].relative_path.ends_with("main.rs"));

        let meta = engine
            .open_file(dir.path().join("src/main.rs").to_string_lossy().into_owned())
            .unwrap();
        assert_eq!(engine.find_in_document(meta.doc_id, "fn".to_owned(), true).unwrap(), 2);
        engine
            .apply_action(
                meta.doc_id,
                EditorAction::InsertText {
                    text: "// test\n".to_owned(),
                    timestamp_ms: 100,
                },
            )
            .unwrap();
        let saved = engine.save_document(meta.doc_id).unwrap();
        assert!(!saved.is_dirty);

        // VSIX import registers theme dynamically
        let vsix_path = dir.path().join("demo.vsix");
        let mut zw = ZipWriter::new(fs::File::create(&vsix_path).unwrap());
        let opts = SimpleFileOptions::default();
        zw.start_file("extension/package.json", opts).unwrap();
        zw.write_all(br#"{"name":"nord-mini","contributes":{"themes":[{"label":"Nord Mini","path":"./themes/nord.json"}]}}"#).unwrap();
        zw.start_file("extension/themes/nord.json", opts).unwrap();
        zw.write_all(br##"{"name":"Nord Mini","type":"dark","colors":{"editor.background":"#2E3440","editor.foreground":"#D8DEE9"}}"##).unwrap();
        zw.finish().unwrap();

        let summary = engine
            .import_vsix_file(
                vsix_path.to_string_lossy().into_owned(),
                dir.path().join("imported").to_string_lossy().into_owned(),
            )
            .unwrap();
        assert_eq!(summary.imported_themes, vec!["Nord Mini"]);
        let tokens = engine.set_theme("Nord Mini".to_owned()).unwrap();
        assert_eq!(tokens.editor_bg, 0xFF2E_3440);
    }
}
