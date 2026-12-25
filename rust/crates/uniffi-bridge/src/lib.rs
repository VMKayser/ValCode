//! UniFFI FFI boundary exposing ValCode's Rust core to Kotlin/Android.
//!
//! Enforces Rule R-01 (documents stay strictly in Rust), Rule R-02 (single
//! `get_viewport_frame` call per draw frame), and Rule R-12 (zero panics across FFI).

use core_l10n::t;
use core_buffer::{
    encoding::{
        line_byte_to_utf16, line_content_char_len, line_has_complex_scripts,
        line_visual_col_to_utf16, utf16_to_line_byte, Utf16Col,
    },
    wrap::{LineRows, RowLayout, RowMetrics},
    find, Document, MoveDirection,
};
use core_dap::{DapClient, DapSnapshot};
use core_languages::{canonical_id, vscode_id, LanguageDefinition, LanguageRegistry, LanguageTier};
use core_lsp::{Finder, LspManager};
use core_plugins::{PluginRegistry, WasmPluginInfo};
use core_protocol::{
    decode_hex, generate_session_token, rename_without_replacing, AgentClient, GrepFileMatch, GrepLineMatch, GrepSearchReq, OutputSignal,
    ProcessSpawnSpec, ProtocolError, PtySpawnSpec, RpcMethod, RuntimeBackend, SysEnvInfo,
};
use core_buffer::indentation::Indentation;
use core_buffer::typing::{AutoClosing, Typing};
use core_languages::configuration::{Pair, TokenKind};
use core_search::Excluded;
use core_syntax::{
    bundled_languages, bundled_snippets, Bracket, HighlightRequest, SnippetLibrary,
    ContributedColor, describe_extension, import_vsix_file, scan_installed_extensions, ContributedLanguage, GrammarSource, uninstall_extension_dir, ByteStyleSpan,
    default_theme, EditorSettings, FileIcon, IconThemeRegistry, InstalledExtensionInfo, TextMateDocCache, TextMateEngine,
    ThemeRegistry, TreeSitterDoc, TreeSitterRegistry, WorkbenchThemeColors,
};
use core_syntax::extension_settings::ExtensionSetting;
use core_syntax::menus::ContributedMenus;
use core_syntax::semantic::SemanticKinds;
use core_syntax::views::ContributedViews;
use core_syntax::jsonc::allows_comments;
use conflicts::{ConflictSideDto, LensRowDto};
use minimap::Minimap;
use overview::{OverviewDto, OverviewQuery, OverviewSources};
use extension_host::decorations::{tinted, DecorationDto, DecorationStyle, Decorations, GutterIconDto, LineNoteDto};
use nucleo_matcher::{
    pattern::{CaseMatching, Normalization, Pattern},
    Config as NucleoConfig, Matcher, Utf32Str,
};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet, VecDeque};
use std::fs;
use std::io::Write as _;
use std::ops::Range;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// `mtime` esperado que ningún archivo real tiene: el agente responde 409 si el destino existe y
/// lo crea si no. Evita vaciar un archivo de Termux al "crear" otro con el mismo nombre.
const MUST_NOT_EXIST: Option<u64> = Some(0);

const QUICK_OPEN_MAX_FILES: u32 = 20_000;
/// Lo que un fotograma puede dedicar a analizar líneas que aún no se han visto.
const HIGHLIGHT_BUDGET: Duration = Duration::from_millis(6);

/// Distingue los temporales de guardados simultáneos dentro del mismo proceso.
static SAVE_TMP_COUNTER: AtomicU64 = AtomicU64::new(0);

mod code_help;
mod code_lens;
mod color_samples;
mod compare;
mod conflicts;
mod display_language;
mod extension_host;
mod extension_page;
mod git;
mod inlay_hints;
mod semantic_tokens;
mod inside_text;
mod json_documents;
mod language_settings;
mod markdown_preview;
mod minimap;
mod occurrences;
mod outline;
mod overview;
mod settings_files;
mod settings_page;
mod snippet_variables;
mod source_control;
mod suggest;
mod terminals;
mod user_snippets;
use extension_host::FileChange;
use extension_page::{ExtensionDetailsDto, Links, MarkdownBlockDto};
use settings_files::{ActiveSettings, Disk, SettingsFiles};
use terminals::{LocalShellSpec, TerminalHub, TerminalSession};

uniffi::setup_scaffolding!();

/// Typed error exported across the FFI boundary (no field named `message`).
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum ValCodeError {
    #[error("language registry error: {detail}")]
    LanguageRegistry { detail: String },
    #[error("theme error: {detail}")]
    ThemeError { detail: String },
    #[error("terminal error: {detail}")]
    TerminalError { detail: String },
    #[error("buffer error: {detail}")]
    BufferError { detail: String },
    #[error("document not found: {detail}")]
    DocumentNotFound { detail: String },
    #[error("io error: {detail}")]
    IoError { detail: String },
    /// El archivo cambió en el disco desde que se abrió: guardar pisaría ese cambio.
    #[error("file changed on disk: {detail}")]
    FileChanged { detail: String },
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

/// El control de una barra: quieto, con el ratón encima y al arrastrarlo.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SliderColors {
    pub idle: u32,
    pub hovered: u32,
    pub dragged: u32,
}

impl From<[u32; 3]> for SliderColors {
    fn from([idle, hovered, dragged]: [u32; 3]) -> Self {
        Self { idle, hovered, dragged }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ThemeTokens {
    pub name: String,
    pub is_dark: bool,
    pub is_high_contrast: bool,
    /// Los bordes de un tema de alto contraste, o 0.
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
    pub editor_line_highlight_border: u32,
    /// 0 si lo seleccionado conserva sus colores.
    pub editor_selection_fg: u32,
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
    pub terminal_bg: u32,
    pub terminal_fg: u32,
    pub terminal_cursor_bg: u32,
    pub terminal_cursor_fg: u32,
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
    pub snippet_stop_bg: u32,
    pub symbol_function_fg: u32,
    pub symbol_class_fg: u32,
    pub symbol_type_fg: u32,
    pub button_bg: u32,
    pub button_fg: u32,
    pub button_border: u32,
    pub progress_bar_bg: u32,
    pub overview_ruler_border: u32,
    pub scrollbar_slider: SliderColors,
    pub minimap_slider: SliderColors,
}

impl From<&WorkbenchThemeColors> for ThemeTokens {
    fn from(c: &WorkbenchThemeColors) -> Self {
        Self {
            name: c.name.clone(),
            is_dark: c.is_dark,
            is_high_contrast: c.is_high_contrast,
            contrast_border: c.contrast_border,
            contrast_active_border: c.contrast_active_border,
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
            editor_line_highlight_border: c.editor_line_highlight_border,
            editor_selection_fg: c.editor_selection_fg,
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
            terminal_bg: c.terminal_bg,
            terminal_fg: c.terminal_fg,
            terminal_cursor_bg: c.terminal_cursor_bg,
            terminal_cursor_fg: c.terminal_cursor_fg,
            terminal_ansi: c.terminal_ansi.clone(),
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
            list_inactive_selection_bg: c.list_inactive_selection_bg,
            tree_indent_guide_fg: c.tree_indent_guide_fg,
            input_bg: c.input_bg,
            input_fg: c.input_fg,
            input_border: c.input_border,
            focus_border: c.focus_border,
            error_fg: c.error_fg,
            warning_fg: c.warning_fg,
            git_added_fg: c.git_added_fg,
            git_modified_fg: c.git_modified_fg,
            git_deleted_fg: c.git_deleted_fg,
            git_untracked_fg: c.git_untracked_fg,
            git_ignored_fg: c.git_ignored_fg,
            diff_inserted_line_bg: c.diff_inserted_line_bg,
            diff_removed_line_bg: c.diff_removed_line_bg,
            diff_inserted_text_bg: c.diff_inserted_text_bg,
            diff_removed_text_bg: c.diff_removed_text_bg,
            diff_diagonal_fill: c.diff_diagonal_fill,
            quick_input_bg: c.quick_input_bg,
            list_highlight_fg: c.list_highlight_fg,
            text_link_fg: c.text_link_fg,
            widget_border: c.widget_border,
            snippet_stop_bg: c.snippet_stop_bg,
            symbol_function_fg: c.symbol_function_fg,
            symbol_class_fg: c.symbol_class_fg,
            symbol_type_fg: c.symbol_type_fg,
            button_bg: c.button_bg,
            button_fg: c.button_fg,
            button_border: c.button_border,
            progress_bar_bg: c.progress_bar_bg,
            overview_ruler_border: c.overview_ruler_border,
            scrollbar_slider: c.scrollbar_slider.into(),
            minimap_slider: c.minimap_slider.into(),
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
    pub termux_install: Option<String>,
    pub dap_command: Option<String>,
    pub dap_install: Option<String>,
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
    pub first_row: u32,
    pub visible_rows: u32,
    pub first_visual_col: u32,
    pub max_visual_cols: u32,
    /// Celdas por fila con el ajuste de línea; `0` = desactivado, una fila por línea.
    pub wrap_cols: u32,
    /// Las marcas de la barra de desplazamiento y el minimapa.
    pub overview: Option<OverviewQuery>,
    /// Lo que se está buscando, para resaltarlo; `None` con la búsqueda cerrada.
    pub find: Option<FindQueryDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FindQueryDto {
    pub text: String,
    pub case_sensitive: bool,
    pub whole_word: bool,
    pub regex: bool,
}

impl From<FindQueryDto> for find::FindQuery {
    fn from(q: FindQueryDto) -> Self {
        Self { text: q.text, case_sensitive: q.case_sensitive, whole_word: q.whole_word, regex: q.regex }
    }
}

/// A qué coincidencia ir: la más cercana (al escribir), la siguiente o la anterior.
#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum FindMove {
    Nearest,
    Next,
    Previous,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, uniffi::Record)]
pub struct FindStatusDto {
    /// Qué coincidencia está seleccionada, desde 1; 0 = ninguna.
    pub current: u32,
    pub total: u32,
    /// La expresión regular no se entiende.
    pub invalid: bool,
}

impl From<find::FindStatus> for FindStatusDto {
    fn from(s: find::FindStatus) -> Self {
        Self { current: s.current, total: s.total, invalid: s.invalid }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct StyledSpan {
    pub start_col_utf16: u32,
    pub end_col_utf16: u32,
    pub fg_argb: u32,
    pub bg_argb: u32,
    pub style_flags: u8,
}

/// Una fila de la pantalla: una línea entera o, con el ajuste de línea, uno de sus tramos.
#[derive(Debug, Clone, uniffi::Record)]
pub struct RenderedLine {
    pub row: u32,
    pub line_number: u32,
    /// La línea empezó en una fila anterior.
    pub is_continuation: bool,
    pub text: String,
    /// Columna de la línea donde empieza `text`.
    pub start_col_utf16: u32,
    /// Celda donde empieza `text`.
    pub text_cell: u32,
    /// Celda donde caería la columna 0 de la línea: desde ahí se cuentan los tabuladores.
    pub origin_cell: i32,
    pub has_complex_scripts: bool,
    pub spans: Vec<StyledSpan>,
    pub git_marker: u8,
    pub fold_state: u8,
    /// Celda donde va el «⋯» de las líneas plegadas que siguen a esta fila.
    pub fold_marker_cell: Option<u32>,
    pub has_breakpoint: bool,
    pub indent_guides_cols: Vec<u16>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct CursorVisual {
    pub row: u32,
    pub cell: u32,
}

/// Tramo de una fila de la pantalla, en celdas (tabuladores y caracteres anchos ya contados).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CellRect {
    pub row: u32,
    pub start_cell: u32,
    pub end_cell: u32,
}

/// Un extremo de la selección: dónde está en el texto y dónde se ve.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SelectionEnd {
    pub line: u32,
    pub col_utf16: u32,
    pub row: u32,
    pub cell: u32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SelectionEnds {
    pub start: SelectionEnd,
    pub end: SelectionEnd,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TextPosition {
    pub line: u32,
    pub visual_col: u32,
    pub col_utf16: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DiagnosticSpanDto {
    pub rect: CellRect,
    pub severity: u8,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LspDiagnosticDto {
    pub path: String,
    pub line: u32,
    pub start_col_utf16: u32,
    pub end_line: u32,
    pub end_col_utf16: u32,
    pub severity: u8,
    pub message: String,
    pub source: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LspHoverDto {
    pub markdown: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LspLocationDto {
    pub path: String,
    pub line: u32,
    pub col_utf16: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LspServerStatusDto {
    pub language_id: String,
    pub command: String,
    pub root_path: String,
    pub running: bool,
    pub diagnostic_count: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct WorkspaceSearchHitDto {
    pub line_number: u32,
    pub line_text: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct WorkspaceSearchFileDto {
    pub path: String,
    pub relative_path: String,
    pub matches: Vec<WorkspaceSearchHitDto>,
}

/// Dibujo de un icono de archivo.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum FileIconDto {
    /// Imagen SVG o PNG de una extensión.
    Image { path: String },
    /// Carácter de la fuente de Seti, que viaja con la app.
    Seti { glyph: String, argb: u32 },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DapBreakpointDto {
    pub path: String,
    pub line_0based: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DapStackFrameDto {
    pub id: i64,
    pub name: String,
    pub source_path: Option<String>,
    pub line_1based: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DapVariableDto {
    pub name: String,
    pub value: String,
    pub var_type: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DapConsoleLineDto {
    pub category: String,
    pub text: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DapSnapshotDto {
    pub state: String,
    pub language_id: String,
    pub program: String,
    pub active_path: Option<String>,
    pub active_line_0based: Option<u32>,
    pub stop_reason: Option<String>,
    pub frames: Vec<DapStackFrameDto>,
    pub selected_frame_id: Option<i64>,
    pub variables: Vec<DapVariableDto>,
    pub console: Vec<DapConsoleLineDto>,
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum DapControlAction {
    Continue,
    Pause,
    StepOver,
    StepIn,
    StepOut,
    Stop,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct StickyLineDto {
    pub line_number: u32,
    pub text: String,
    pub spans: Vec<StyledSpan>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ViewportFrame {
    pub doc_version: u64,
    pub total_lines: u32,
    pub total_rows: u32,
    /// Las columnas de la línea más ancha a la vista.
    pub max_line_cols: u32,
    pub primary_line: u32,
    pub primary_visual_col: u32,
    pub primary_row: u32,
    pub primary_cell: u32,
    pub breadcrumb_symbol: Option<String>,
    pub lines: Vec<RenderedLine>,
    pub cursors: Vec<CursorVisual>,
    pub selections: Vec<CellRect>,
    /// Extremos de la selección principal, estén o no a la vista.
    pub primary_selection: Option<SelectionEnds>,
    /// Lo que se busca, y las demás apariciones de lo elegido y del nombre bajo el cursor.
    pub highlights: Vec<DecorationDto>,
    pub find_status: FindStatusDto,
    pub overview: Option<OverviewDto>,
    /// Quedan líneas de arriba sin analizar: hay que pedir otro fotograma para tener sus colores.
    pub is_highlight_pending: bool,
    pub diagnostics: Vec<DiagnosticSpanDto>,
    pub debug_active_line: Option<u32>,
    pub matching_brackets: Vec<CellRect>,
    /// Los huecos del snippet que se está rellenando.
    pub snippet_stops: Vec<CellRect>,
    pub sticky_lines: Vec<StickyLineDto>,
    /// Lo que pintan las extensiones.
    pub decorations: Vec<DecorationDto>,
    pub line_notes: Vec<LineNoteDto>,
    pub gutter_icons: Vec<GutterIconDto>,
    /// El documento tiene iconos en el margen, estén o no a la vista: hay que dejarles sitio.
    pub has_gutter_icons: bool,
    /// Filas sin texto del archivo, con lo que se puede hacer en la línea de debajo.
    pub lenses: Vec<LensRowDto>,
    /// Hay CodeLens por pedir, con [`ValCodeEngine::fetch_code_lenses`], cuando el texto descanse.
    pub needs_code_lenses: bool,
    /// Faltan las apariciones del nombre bajo el cursor, que se piden con [`ValCodeEngine::fetch_occurrences`]
    /// cuando descanse.
    pub needs_occurrences: bool,
    /// Faltan pistas dentro de lo que se ve, que se piden con [`ValCodeEngine::fetch_inlay_hints`] cuando
    /// descanse.
    pub needs_inlay_hints: bool,
    /// Hay que buscar los colores del texto, con [`ValCodeEngine::fetch_colors`], cuando descanse.
    pub needs_colors: bool,
    /// Faltan los colores de los nombres, que se piden con [`ValCodeEngine::fetch_semantic_tokens`] cuando
    /// descanse.
    pub needs_semantic_tokens: bool,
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
    pub tab_size: u32,
    pub insert_spaces: bool,
    pub word_wrap: bool,
    pub minimap: bool,
    pub sticky_scroll: bool,
    /// Se puede ver con su formato, como un Markdown.
    pub has_preview: bool,
}

/// Datos para volver a enlazar una copia de seguridad con su archivo de origen.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RefreshOutcome {
    Unchanged,
    /// Se cargó la versión del disco.
    Reloaded,
    /// El archivo cambió y el documento también: tiene que decidir el usuario.
    Conflict,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DocumentRefresh {
    pub meta: DocumentMeta,
    pub outcome: RefreshOutcome,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct DocumentBackupInfo {
    pub text_revision: u64,
    pub is_remote: bool,
    pub disk_mtime_ns: Option<u64>,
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
    /// Lo que se teclea: a diferencia de [`Self::InsertText`], cierra paréntesis, sangra, etcétera.
    TypeText { text: String, timestamp_ms: u64 },
    SetComposing { text: String },
    FinishComposing,
    Backspace { timestamp_ms: u64 },
    DeleteForward { timestamp_ms: u64 },
    DeleteWord { forward: bool, timestamp_ms: u64 },
    MoveCursor {
        dir: MoveDir,
        extend: bool,
        by_word: bool,
        page_lines: u32,
        /// Igual que en [`ViewportQuery`]: arriba y abajo van por filas de la pantalla.
        wrap_cols: u32,
    },
    Undo,
    Redo,
    SelectAll,
    SelectNextOccurrence,
    ToggleComment { timestamp_ms: u64 },
    ToggleBlockComment { timestamp_ms: u64 },
    /// `Esc`: deja los huecos de un snippet, los demás cursores o la selección, por ese orden.
    Cancel,
    /// Con qué se sangra este archivo a partir de ahora.
    SetIndentation { tab_size: u32, insert_spaces: bool },
    DetectIndentation,
    /// Rehace la sangría que ya hay.
    ConvertIndentation { insert_spaces: bool, timestamp_ms: u64 },
    /// Solo en este archivo, digan lo que digan los ajustes.
    ToggleWordWrap,
    MoveLines { delta: i32, timestamp_ms: u64 },
    Indent { timestamp_ms: u64 },
    Outdent { timestamp_ms: u64 },
    ClickAt { line: u32, visual_col: u32, extend: bool, add_cursor: bool, click_count: u8 },
    ToggleFold { line: u32 },
    /// Pliega el bloque que rodea a cada cursor.
    Fold,
    Unfold,
    FoldAll,
    UnfoldAll,
    SetSelectionRange { anchor_line: u32, anchor_col_utf16: u32, active_line: u32, active_col_utf16: u32 },
    DeleteLines { timestamp_ms: u64 },
    DuplicateLines { up: bool, timestamp_ms: u64 },
    InsertLineRelative { above: bool, timestamp_ms: u64 },
    IndentStrict { timestamp_ms: u64 },
    SelectLine,
    SelectAllOccurrences,
    AddCursorVertical { delta: i32 },
    JumpToMatchingBracket,
    /// Se queda con un lado del conflicto que hay en `line` o, sin ella, donde está el cursor.
    ResolveConflict { line: Option<u32>, side: ConflictSideDto, timestamp_ms: u64 },
    ResolveAllConflicts { side: ConflictSideDto, timestamp_ms: u64 },
    JumpToConflict { forward: bool },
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
    /// Vacío si no hay nada seleccionado, o si es demasiado para el teclado.
    pub selected: String,
    pub after: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct InstalledExtensionDto {
    pub slug: String,
    pub id: String,
    pub name: String,
    pub publisher: String,
    pub version: String,
    pub description: String,
    pub files_dir: String,
    pub icon: Option<String>,
    pub themes: Vec<String>,
    pub grammars: Vec<String>,
    pub icon_themes: Vec<String>,
    pub has_settings: bool,
    /// Trae un programa, que solo se ejecuta si se confía en ella.
    pub has_program: bool,
    pub is_trusted: bool,
}

impl From<&InstalledExtensionInfo> for InstalledExtensionDto {
    fn from(info: &InstalledExtensionInfo) -> Self {
        Self {
            slug: info.slug.clone(),
            id: info.id.clone(),
            name: info.name.clone(),
            publisher: info.publisher.clone(),
            version: info.version.clone(),
            description: info.description.clone(),
            files_dir: info.files_dir.to_string_lossy().into_owned(),
            icon: info.icon.as_ref().map(|path| path.to_string_lossy().into_owned()),
            themes: info.themes.iter().map(|theme| theme.name.clone()).collect(),
            grammars: info.grammars.iter().map(|g| g.language.clone().unwrap_or_else(|| g.scope.clone())).collect(),
            icon_themes: info.icon_themes.iter().map(|theme| theme.label.clone()).collect(),
            has_settings: !info.settings.is_empty(),
            has_program: info.program.is_some(),
            is_trusted: info.is_trusted,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct WasmPluginCommandDto {
    pub id: String,
    pub title: String,
    pub languages: Vec<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct WasmPluginDto {
    pub id: String,
    pub name: String,
    pub version: String,
    pub description: String,
    pub is_builtin: bool,
    pub commands: Vec<WasmPluginCommandDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct WasmExecResultDto {
    pub changed: bool,
    pub fuel_consumed: u64,
    pub message: String,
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
pub struct TerminalStatusDto {
    /// Cambia con cada modificación de la pantalla.
    pub revision: u64,
    /// `true` solo si la shell terminó de verdad (no por perder la conexión con Termux).
    pub closed: bool,
    pub exit_code: Option<i32>,
    /// Llegó algo del programa. La pantalla también cambia sin que llegue nada, al redimensionarla.
    pub has_output: bool,
}

/// Tramo de una línea de terminal con el mismo estilo (`style`: ver `core_terminal::style`).
#[derive(Debug, Clone, uniffi::Record)]
pub struct TerminalSpanDto {
    pub text: String,
    pub fg_argb: u32,
    pub bg_argb: u32,
    pub style: u8,
    pub columns: u32,
    pub is_cluster: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TerminalLineDto {
    pub index: u64,
    pub spans: Vec<TerminalSpanDto>,
}

/// Cambios de una terminal desde la revisión que ya tenía la interfaz.
#[derive(Debug, Clone, uniffi::Record)]
pub struct TerminalFrameDto {
    pub revision: u64,
    pub reset: bool,
    pub first_index: u64,
    pub line_count: u32,
    pub lines: Vec<TerminalLineDto>,
    pub cursor_index: u64,
    pub cursor_col: u32,
    pub cursor_visible: bool,
    pub alternate_screen: bool,
    pub application_cursor_keys: bool,
    pub bracketed_paste: bool,
    pub title: String,
    pub cols: u32,
    pub rows: u32,
}

impl From<core_terminal::Frame> for TerminalFrameDto {
    fn from(frame: core_terminal::Frame) -> Self {
        let span = |s: core_terminal::Span| TerminalSpanDto {
            text: s.text,
            fg_argb: s.fg,
            bg_argb: s.bg,
            style: s.style,
            columns: s.columns as u32,
            is_cluster: s.is_cluster,
        };
        TerminalFrameDto {
            revision: frame.revision,
            reset: frame.reset,
            first_index: frame.first_index,
            line_count: frame.line_count as u32,
            lines: frame
                .lines
                .into_iter()
                .map(|l| TerminalLineDto { index: l.index, spans: l.spans.into_iter().map(span).collect() })
                .collect(),
            cursor_index: frame.cursor_index,
            cursor_col: frame.cursor_col as u32,
            cursor_visible: frame.cursor_visible,
            alternate_screen: frame.alternate_screen,
            application_cursor_keys: frame.application_cursor_keys,
            bracketed_paste: frame.bracketed_paste,
            title: frame.title,
            cols: frame.cols as u32,
            rows: frame.rows as u32,
        }
    }
}

/// Resultado de reanudar una sesión con el mismo `valcode-agent` tras perder la conexión.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AgentReconnectDto {
    pub status: AgentStatusDto,
    /// PTYs reenganchados; su salida pendiente llega por `terminal_poll` como siempre.
    pub resumed_channels: Vec<u32>,
    /// PTYs reenganchados con salida perdida (salió del búfer circular del agente).
    pub channels_with_gap: Vec<u32>,
    /// PTYs que el agente ya no conserva (p. ej. se reinició): la pestaña debe darse por cerrada.
    pub lost_channels: Vec<u32>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TermuxToolCheckDto {
    pub name: String,
    pub path: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EditorSettingsDto {
    /// El que está en uso: si se sigue al sistema, el del modo en que esté.
    pub color_theme: String,
    /// Si el sistema está en modo oscuro, o nada si el tema no depende de él.
    pub system_is_dark: Option<bool>,
    pub dark_theme: String,
    pub light_theme: String,
    pub icon_theme: String,
    pub font_size: u32,
    pub tab_size: u32,
    pub insert_spaces: bool,
    pub word_wrap: String,
    pub minimap_enabled: bool,
    pub sticky_scroll_enabled: bool,
    pub bracket_pair_colorization: bool,
    pub auto_save: String,
    pub input_mode: String,
    pub keyboard_suggestions: bool,
    /// «auto» o el código de un idioma.
    pub display_language: String,
}

impl EditorSettingsDto {
    fn new(s: &EditorSettings, color_theme: String, is_system_dark: bool) -> Self {
        Self {
            color_theme,
            system_is_dark: s.follows_system.then_some(is_system_dark),
            dark_theme: s.dark_theme.clone(),
            light_theme: s.light_theme.clone(),
            icon_theme: s.icon_theme.clone(),
            font_size: s.font_size,
            tab_size: s.tab_size,
            insert_spaces: s.insert_spaces,
            word_wrap: s.word_wrap.clone(),
            minimap_enabled: s.minimap_enabled,
            sticky_scroll_enabled: s.sticky_scroll_enabled,
            bracket_pair_colorization: s.bracket_pair_colorization,
            auto_save: s.auto_save.clone(),
            input_mode: s.input_mode.clone(),
            keyboard_suggestions: s.keyboard_suggestions,
            display_language: s.display_language.clone(),
        }
    }
}

/// Quien sabe de un documento: su servidor de lenguaje, o las extensiones.
struct DocumentServer {
    path: String,
    client: Arc<core_lsp::LspClient>,
    is_extensions: bool,
    runtime: Arc<tokio::runtime::Runtime>,
    /// El documento había cambiado desde la última vez.
    is_news: bool,
}

/// Cómo se enseña un documento, que puede depender de su lenguaje.
#[derive(Clone, Copy, Default)]
struct DocumentLook {
    word_wrap: bool,
    minimap: bool,
    sticky_scroll: bool,
}

struct OpenDocumentEntry {
    doc: Document,
    title: String,
    language_id: String,
    ts_doc: Option<TreeSitterDoc>,
    tm_cache: TextMateDocCache,
    is_remote: bool,
    /// Fecha del archivo al leerlo o guardarlo por última vez, para no pisar cambios ajenos.
    disk_mtime_ns: Option<u64>,
    git_markers: HashMap<u32, u8>,
    /// Sube cuando cambia algo que se marca en la barra y no viene del texto: Git o una extensión.
    marks_stamp: u64,
    /// Algún servidor de lenguaje se ocupa de él.
    lsp_opened: bool,
    /// Lo que, al escribirlo, pide sugerencias al servidor.
    lsp_triggers: Vec<String>,
    /// Lo que, al escribirlo, le pide los parámetros de la llamada.
    signature_triggers: Vec<String>,
    /// La lista que se está enseñando.
    suggestions: Option<suggest::Suggestions>,
    /// La que se acaba de aceptar sin saber aún qué más cambiaba.
    accepted: Option<suggest::AcceptedSuggestion>,
    outline: Option<outline::ServerOutline>,
    indentation: Indentation,
    /// La eligió la persona: no cambia con los ajustes.
    is_indentation_chosen: bool,
    look: DocumentLook,
    /// También la eligió la persona.
    is_word_wrap_chosen: bool,
    /// Sus palabras y la revisión de la que salen.
    words: (u64, Vec<String>),
    /// La primera línea que se ve y la última.
    shown_lines: (u32, u32),
    /// Lo que quiere hacer después la sugerencia que se acaba de aceptar.
    after_accept: Option<extension_host::ExtensionCallDto>,
    decorations: Decorations,
    /// Lo que escriben dentro de las líneas, y con qué texto, decoraciones y tema se puso.
    decoration_texts: Vec<inside_text::InsideText>,
    settled_texts: Option<(u64, u64, u64)>,
    minimap_colors: minimap::MinimapColors,
    code_lenses: code_lens::CodeLenses,
    occurrences: occurrences::Occurrences,
    inlay_hints: inlay_hints::InlayHints,
    colors: color_samples::ColorSamples,
    semantic: semantic_tokens::SemanticTokens,
}

struct EngineState {
    next_doc_id: u64,
    next_lens_id: u64,
    languages: LanguageRegistry,
    themes: ThemeRegistry,
    icon_themes: IconThemeRegistry,
    active_theme: WorkbenchThemeColors,
    /// Cambia con cada tema.
    theme_stamp: u64,
    is_system_dark: bool,
    settings: ActiveSettings,
    settings_files: SettingsFiles,
    /// Lo que no se enseña en el explorador.
    excluded: Excluded,
    /// Los que declaran las extensiones instaladas.
    extension_settings: Arc<[ExtensionSetting]>,
    /// Los menús y atajos de las extensiones en las que se confía.
    extension_menus: Vec<ContributedMenus>,
    /// Lo que añaden a la barra lateral.
    extension_views: Vec<ContributedViews>,
    /// Los colores que añaden a los del tema.
    extension_colors: HashMap<String, ContributedColor>,
    /// Las clases de nombres que se saben pintar, con las que añaden ellas.
    semantic_kinds: SemanticKinds,
    /// Los tipos de decoración que han creado, por orden.
    decoration_styles: HashMap<u64, DecorationStyle>,
    /// Los fragmentos de código del usuario, junto a su `settings.json`.
    snippets_dir: Option<PathBuf>,
    workspace_root: Option<String>,
    /// Sus archivos solo los alcanza el agente.
    is_workspace_in_termux: bool,
    snippets: SnippetLibrary,
    ts_registry: TreeSitterRegistry,
    tm_engine: TextMateEngine,
    plugins: PluginRegistry,
    docs: HashMap<u64, OpenDocumentEntry>,
    /// Las que se están enseñando. Sus documentos están también en `docs`.
    comparisons: HashMap<u64, compare::Comparison>,
    previews: HashMap<u64, markdown_preview::Preview>,
    /// Antes que `runtime`: al soltarse termina las shells locales que el runtime espera.
    terminals: Arc<TerminalHub>,
    runtime: Arc<tokio::runtime::Runtime>,
    agent: Option<Arc<AgentClient>>,
    agent_port: u16,
    /// Clave de la sesión vigente: permite reconectar al mismo agente (y a sus PTYs) sin
    /// relanzarlo vía Termux. Solo vive en memoria.
    agent_session_key: Option<Vec<u8>>,
    pty_output_signal: Arc<OutputSignal>,
    agent_env: Option<SysEnvInfo>,
    agent_last_rtt_ms: u64,
    lsp_manager: Arc<LspManager>,
    missing_lsp_commands: HashSet<String>,
    offered_actions: Option<code_help::OfferedActions>,
    /// Archivos ya cerrados de los que falta avisar a su servidor de lenguaje.
    left_servers: Vec<String>,
    /// Donde corren las extensiones que son un programa.
    extension_host: Option<Arc<extension_host::ExtensionHost>>,
    /// Los documentos que se ven, y el que tiene el foco.
    shown_docs: Vec<u64>,
    focused_doc: Option<u64>,
    /// El proyecto abierto y la carpeta desde la que arrancan sus servidores de lenguaje.
    server_root: Option<(String, String)>,
    breakpoints: HashMap<String, BTreeSet<u32>>,
    dap_client: Option<Arc<DapClient>>,
    quick_open: Arc<QuickOpenIndex>,
}

impl EngineState {
    /// Deja disponible todo lo que ValCode aprovecha de las extensiones instaladas.
    fn use_extensions(&mut self, extensions: &[InstalledExtensionInfo]) {
        extensions.iter().for_each(|extension| self.use_themes(extension));
        self.use_menus(extensions);
        self.extension_colors = extensions.iter().flat_map(|extension| extension.colors.clone()).collect();
        self.semantic_kinds = SemanticKinds::default();
        extensions.iter().flat_map(|extension| &extension.semantic_kinds).for_each(|contributes| self.semantic_kinds.add(contributes));

        let grammars: Vec<GrammarSource> = extensions
            .iter()
            .flat_map(|extension| &extension.grammars)
            .cloned()
            .collect();
        let colored: Vec<String> = grammars.iter().filter_map(|g| g.language.as_deref()).map(|id| canonical_id(id).to_owned()).collect();
        let languages = extensions.iter().flat_map(|extension| &extension.languages).map(contributed_language).collect();
        self.languages.set_contributed(languages, &colored);
        self.tm_engine.set_grammars(grammars);
        self.snippets.set_contributed(extensions.iter().flat_map(|extension| &extension.snippets).cloned().collect());
        self.extension_settings = settings_page::settings_of(extensions.iter().flat_map(|extension| &extension.settings));
        settings_page::share_with_servers(self);
        // Los archivos abiertos cambian de lenguaje sin tener que cerrarlos.
        for entry in self.docs.values_mut() {
            entry.tm_cache = TextMateDocCache::default();
            let is_known = self.languages.by_id(&entry.language_id).is_some();
            if !is_known || entry.language_id == "plaintext" {
                let text = entry.doc.full_text();
                let path = entry.doc.file_path().unwrap_or(&entry.title);
                entry.language_id = self.languages.detect(path, text.lines().next()).to_owned();
                entry.ts_doc = self.ts_registry.parse_document(&entry.language_id, &text);
                entry.follow(&self.settings);
            }
        }
    }

    /// Quita de una carpeta lo que esconde `files.exclude`.
    fn without_excluded(&self, mut entries: Vec<DirEntry>) -> Vec<DirEntry> {
        let root = Path::new(self.workspace_root.as_deref().unwrap_or_default());
        let names: HashSet<String> = entries.iter().map(|entry| entry.name.clone()).collect();
        entries.retain(|entry| {
            let relative = Path::new(&entry.path).strip_prefix(root).unwrap_or(Path::new(&entry.name));
            !self.excluded.hides(relative, |name| names.contains(name))
        });
        entries
    }

    /// Pinta con ese tema, también las terminales.
    fn use_theme(&mut self, theme: WorkbenchThemeColors) {
        self.terminals.set_theme(&theme);
        self.active_theme = theme;
        self.theme_stamp += 1;
    }

    fn use_themes(&mut self, extension: &InstalledExtensionInfo) {
        for theme in &extension.themes {
            self.themes.register_theme(theme.clone());
        }
        for icons in &extension.icon_themes {
            let _ = self.icon_themes.register_from_file(Path::new(&icons.json_path), Path::new(&icons.ext_root), &icons.label);
        }
    }
}

#[derive(Default)]
struct QuickOpenIndex {
    root: String,
    /// Rutas relativas a `root`, ordenadas.
    files: Vec<String>,
}

/// Thread-safe primary Rust engine exposed to Kotlin/Compose.
#[derive(uniffi::Object)]
pub struct ValCodeEngine {
    state: Mutex<EngineState>,
    /// Quien lee o escribe los `settings.json`, de uno en uno: en Termux tarda, y no puede ser con `state`.
    settings_turn: Mutex<()>,
    /// Quien arranca o para las extensiones, también de uno en uno.
    host_turn: Mutex<()>,
    extension_news: Arc<OutputSignal>,
}

#[uniffi::export]
impl ValCodeEngine {
    #[uniffi::constructor]
    pub fn new() -> Result<Arc<Self>, ValCodeError> {
        let mut languages = LanguageRegistry::builtin().map_err(|e| ValCodeError::LanguageRegistry {
            detail: e.to_string(),
        })?;
        languages.add_builtin(bundled_languages().iter().map(contributed_language).collect());
        let themes = ThemeRegistry::default();
        let active_theme = themes.get("Dark Modern").map_err(|e| ValCodeError::ThemeError {
            detail: e.to_string(),
        })?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| ValCodeError::AgentError {
                detail: t!("no se pudo iniciar tokio: {0}", e),
            })?;
        let pty_output_signal = OutputSignal::new();
        let terminals = TerminalHub::new(Arc::clone(&pty_output_signal));
        terminals.set_theme(&active_theme);
        Ok(Arc::new(Self {
            settings_turn: Mutex::default(),
            host_turn: Mutex::default(),
            extension_news: OutputSignal::new(),
            state: Mutex::new(EngineState {
                next_doc_id: 1,
                next_lens_id: 0,
                is_system_dark: true,
                comparisons: HashMap::new(),
                previews: HashMap::new(),
                languages,
                themes,
                icon_themes: IconThemeRegistry::new_with_builtins(),
                active_theme,
                theme_stamp: 0,
                settings: SettingsFiles::default().active(),
                settings_files: SettingsFiles::default(),
                excluded: Excluded::default(),
                extension_settings: Arc::default(),
                extension_menus: Vec::new(),
                extension_views: Vec::new(),
                extension_colors: HashMap::new(),
                semantic_kinds: SemanticKinds::default(),
                decoration_styles: HashMap::new(),
                snippets_dir: None,
                workspace_root: None,
                is_workspace_in_termux: false,
                snippets: SnippetLibrary::new(bundled_snippets()),
                ts_registry: TreeSitterRegistry::new(),
                tm_engine: TextMateEngine::new(),
                plugins: PluginRegistry::new_with_builtins(),
                docs: HashMap::new(),
                terminals: Arc::new(terminals),
                runtime: Arc::new(runtime),
                agent: None,
                agent_port: 0,
                agent_session_key: None,
                pty_output_signal,
                agent_env: None,
                agent_last_rtt_ms: 0,
                lsp_manager: Arc::new(LspManager::new(2)),
                quick_open: Arc::default(),
                missing_lsp_commands: HashSet::new(),
                offered_actions: None,
                left_servers: Vec::new(),
                extension_host: None,
                shown_docs: Vec::new(),
                focused_doc: None,
                server_root: None,
                breakpoints: HashMap::new(),
                dap_client: None,
            }),
        }))
    }

    pub fn engine_info(&self) -> EngineInfo {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let all = guard.languages.all();
        let tree_sitter_count = all
            .iter()
            .filter(|l| l.tier == LanguageTier::TreeSitter)
            .count() as u32;
        let textmate_count = all
            .iter()
            .filter(|l| l.tier == LanguageTier::Textmate)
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

    /// Pinta con otro tema. No cambia la configuración: de eso se encarga [`Self::update_settings`].
    pub fn set_theme(&self, name: String) -> Result<ThemeTokens, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let colors = guard.themes.get(&name).map_err(|e| ValCodeError::ThemeError {
            detail: e.to_string(),
        })?;
        guard.use_theme(colors.clone());
        Ok(ThemeTokens::from(&colors))
    }

    pub fn import_vsix_file(
        &self,
        vsix_path: String,
        storage_dir: String,
    ) -> Result<InstalledExtensionDto, ValCodeError> {
        let dest = Path::new(&storage_dir);
        let extension =
            import_vsix_file(Path::new(&vsix_path), dest).map_err(|e| ValCodeError::VsixError {
                detail: e.to_string(),
            })?;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.use_extensions(&scan_installed_extensions(dest));
        Ok(InstalledExtensionDto::from(&extension))
    }

    pub fn load_installed_extensions(&self, storage_dir: String) -> Vec<InstalledExtensionDto> {
        let dest = Path::new(&storage_dir);
        let infos = scan_installed_extensions(dest);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.use_extensions(&infos);
        infos.iter().map(InstalledExtensionDto::from).collect()
    }

    pub fn uninstall_extension(
        &self,
        storage_dir: String,
        slug: String,
    ) -> Result<Vec<InstalledExtensionDto>, ValCodeError> {
        let dest = Path::new(&storage_dir);
        uninstall_extension_dir(dest, &slug).map_err(|e| ValCodeError::VsixError {
            detail: e.to_string(),
        })?;

        let infos = scan_installed_extensions(dest);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.themes = ThemeRegistry::default();
        let icon_theme = guard.icon_themes.active_name().to_owned();
        guard.icon_themes = IconThemeRegistry::new_with_builtins();
        guard.use_extensions(&infos);

        let current_name = guard.active_theme.name.clone();
        if guard.themes.get(&current_name).is_err() {
            if let Ok(fallback) = guard.themes.get("Dark Modern") {
                guard.use_theme(fallback);
                guard.settings.general.color_theme = "Dark Modern".to_owned();
            }
        }
        // Si la extensión quitada era la de los iconos, quedan los de fábrica.
        let _ = guard.icon_themes.set_active(&icon_theme);
        guard.settings.general.icon_theme = guard.icon_themes.active_name().to_owned();
        Ok(infos.iter().map(InstalledExtensionDto::from).collect())
    }

    /// Describe una extensión por su `package.json`; `strings` son sus textos traducidos, el
    /// idioma preferido primero.
    pub fn describe_extension(&self, manifest: String, strings: Vec<String>) -> Result<ExtensionDetailsDto, ValCodeError> {
        let details = describe_extension(&manifest, &strings)
            .map_err(|e| ValCodeError::VsixError { detail: format!("package.json: {e}") })?;
        Ok(ExtensionDetailsDto::from(details))
    }

    pub fn parse_markdown(&self, text: String) -> Vec<MarkdownBlockDto> {
        self.colored(core_markdown::parse(&text), Links::Web)
    }

    pub fn list_icon_themes(&self) -> Vec<String> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.icon_themes.list_names()
    }

    pub fn set_icon_theme(&self, name: String) -> Result<String, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let resolved = guard.icon_themes.set_active(&name).map_err(|e| ValCodeError::ThemeError {
            detail: e.to_string(),
        })?;
        Ok(resolved)
    }

    pub fn resolve_file_icon(
        &self,
        name: String,
        is_dir: bool,
        is_expanded: bool,
        language_id: String,
    ) -> Option<FileIconDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let light = !guard.active_theme.is_dark;
        let language_id = if language_id.is_empty() && !is_dir {
            guard.languages.detect(&name, None).to_owned()
        } else {
            language_id
        };
        Some(match guard.icon_themes.resolve(&name, is_dir, is_expanded, &language_id, light)? {
            FileIcon::Image { path } => FileIconDto::Image { path },
            FileIcon::Seti { glyph, argb } => FileIconDto::Seti { glyph, argb },
        })
    }

    pub fn load_wasm_plugins(&self, storage_dir: String) -> Vec<WasmPluginDto> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard
            .plugins
            .reload_from_dir(Path::new(&storage_dir))
            .iter()
            .map(wasm_plugin_dto_from)
            .collect()
    }

    pub fn install_wasm_plugin(
        &self,
        wasm_path: String,
        storage_dir: String,
    ) -> Result<WasmPluginDto, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let info = guard
            .plugins
            .install_wasm_file(Path::new(&wasm_path), Path::new(&storage_dir), "")
            .map_err(|e| ValCodeError::VsixError {
                detail: e.to_string(),
            })?;
        Ok(wasm_plugin_dto_from(&info))
    }

    pub fn uninstall_wasm_plugin(
        &self,
        storage_dir: String,
        plugin_id: String,
    ) -> Result<Vec<WasmPluginDto>, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let list = guard
            .plugins
            .uninstall_plugin(Path::new(&storage_dir), &plugin_id)
            .map_err(|e| ValCodeError::VsixError {
                detail: e.to_string(),
            })?;
        Ok(list.iter().map(wasm_plugin_dto_from).collect())
    }

    pub fn run_wasm_plugin_on_document(
        &self,
        doc_id: u64,
        plugin_id: String,
        command_id: String,
    ) -> Result<WasmExecResultDto, ValCodeError> {
        let now_ms = now_unix_ms();

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let (input_text, s_line, s_u16, e_line, e_u16) = {
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let rope = entry.doc.rope();
            let primary = entry.doc.selections().primary();
            let (start_b, end_b, txt) = if !primary.is_empty() {
                (primary.start(), primary.end(), entry.doc.selected_text())
            } else {
                (0usize, rope.len_bytes(), entry.doc.full_text())
            };
            let (sl, sb) = entry.doc.byte_to_line_col(start_b);
            let (el, eb) = entry.doc.byte_to_line_col(end_b);
            let su16 = line_byte_to_utf16(rope.line(sl), sb).map(|u| u.0).unwrap_or(0);
            let eu16 = line_byte_to_utf16(rope.line(el), eb).map(|u| u.0).unwrap_or(0);
            (txt, sl as u32, su16, el as u32, eu16)
        };

        let outcome = guard
            .plugins
            .execute(&plugin_id, &command_id, &input_text)
            .map_err(|e| ValCodeError::VsixError {
                detail: e.to_string(),
            })?;

        if outcome.replaced_document {
            let EngineState {
                ref ts_registry,
                ref mut docs,
                ..
            } = *guard;
            let entry = docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            entry
                .doc
                .apply_line_col_edits(&[(s_line, s_u16, e_line, e_u16, outcome.output_text)], now_ms);
            sync_syntax_incremental(ts_registry, entry);
        }

        Ok(WasmExecResultDto {
            changed: outcome.replaced_document,
            fuel_consumed: outcome.fuel_consumed,
            message: outcome.message,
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
                termux_install: l.lsp.as_ref().and_then(|lsp| lsp.termux_install.clone()),
                dap_command: l.dap.as_ref().map(|dap| dap.command.clone()),
                dap_install: l.dap.as_ref().and_then(|dap| dap.termux_install.clone()),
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
        // Antes de leer: si cambia entretanto, se notará al comparar.
        let disk_mtime_ns = local_mtime_ns(&path);
        let content = fs::read_to_string(&path).map_err(|e| ValCodeError::IoError {
            detail: t!("no se pudo leer '{0}': {1}", path, e),
        })?;
        let title = Path::new(&path)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(&path)
            .to_owned();
        self.open_internal(title, Some(path), content, None, disk_mtime_ns)
    }

    pub fn open_scratch(
        &self,
        name: String,
        content: String,
        language_hint: Option<String>,
    ) -> Result<DocumentMeta, ValCodeError> {
        self.open_internal(name, None, content, language_hint, None)
    }

    pub fn get_document_meta(&self, doc_id: u64) -> Result<DocumentMeta, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        Ok(meta_from_entry(entry))
    }

    pub fn save_document(&self, doc_id: u64) -> Result<DocumentMeta, ValCodeError> {
        let (path, text, saved_revision, is_remote, expected_mtime_ns, runtime, agent) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let path = entry
                .doc
                .file_path()
                .map(str::to_owned)
                .ok_or_else(|| ValCodeError::IoError {
                    detail: t!("el documento aún no tiene archivo").to_owned(),
                })?;
            (
                path,
                entry.doc.full_text(),
                entry.doc.text_revision(),
                entry.is_remote,
                entry.disk_mtime_ns,
                Arc::clone(&guard.runtime),
                guard.agent.clone(),
            )
        };

        let new_mtime = if is_remote {
            let client = agent.ok_or_else(|| ValCodeError::AgentError {
                detail: t!("no hay conexión activa con valcode-agent para guardar archivo de Termux").into(),
            })?;
            let mtime = runtime
                .block_on(client.fs_write_atomic(&path, expected_mtime_ns, text.into_bytes()))
                .map_err(|e| match e {
                    ProtocolError::RpcRemote { code: 409, .. } => file_changed(&path),
                    e => ValCodeError::AgentError {
                        detail: t!("error guardando '{0}' en Termux: {1}", path, e),
                    },
                })?;
            Some(mtime)
        } else {
            // Si lo borraron, guardar lo vuelve a crear.
            let current = local_mtime_ns(&path);
            if expected_mtime_ns.is_some() && current.is_some() && current != expected_mtime_ns {
                return Err(file_changed(&path));
            }
            write_file_safely(Path::new(&path), text.as_bytes()).map_err(|e| ValCodeError::IoError {
                detail: t!("no se pudo guardar '{0}': {1}", path, e),
            })?;
            local_mtime_ns(&path)
        };

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        entry.disk_mtime_ns = new_mtime;
        // Guardar en Termux tarda: lo que se escribió mientras tanto sigue sin guardar.
        entry.doc.mark_saved_at(saved_revision);
        let meta = meta_from_entry(entry);
        if guard.is_snippet_file(&path) {
            guard.reload_user_snippets();
        }
        drop(guard);
        self.tell_saved(path);
        Ok(meta)
    }

    /// Guarda aunque el archivo haya cambiado en el disco: gana lo que hay en el editor.
    pub fn overwrite_document(&self, doc_id: u64) -> Result<DocumentMeta, ValCodeError> {
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if let Some(entry) = guard.docs.get_mut(&doc_id) {
                entry.disk_mtime_ns = None;
            }
        }
        self.save_document(doc_id)
    }

    /// Pone al día un documento si su archivo cambió por fuera (la terminal, `git`, otra app).
    ///
    /// Con cambios sin guardar no toca nada y devuelve `Conflict`, salvo que `discard_changes` pida
    /// quedarse con la versión del disco. La recarga se puede deshacer.
    pub fn refresh_document(
        &self,
        doc_id: u64,
        discard_changes: bool,
    ) -> Result<DocumentRefresh, ValCodeError> {
        let not_found = || ValCodeError::DocumentNotFound { detail: doc_id.to_string() };
        let (path, known_mtime, is_remote, meta) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(not_found)?;
            let meta = meta_from_entry(entry);
            (entry.doc.file_path().map(str::to_owned), entry.disk_mtime_ns, entry.is_remote, meta)
        };
        let unchanged = |meta| Ok(DocumentRefresh { meta, outcome: RefreshOutcome::Unchanged });
        let Some(path) = path else { return unchanged(meta) };

        let agent_error = |e: ProtocolError| ValCodeError::AgentError { detail: e.to_string() };
        let remote = if is_remote { Some(self.require_agent()?) } else { None };
        let mtime = match &remote {
            Some((runtime, client)) => match runtime.block_on(client.fs_stat(&path)) {
                Ok(stat) => Some(stat.mtime_ns),
                // Borrado: se conserva abierto lo que había.
                Err(ProtocolError::RpcRemote { .. }) => None,
                Err(e) => return Err(agent_error(e)),
            },
            None => local_mtime_ns(&path),
        };
        if mtime.is_none() || (mtime == known_mtime && !discard_changes) {
            return unchanged(meta);
        }
        let (bytes, mtime) = match &remote {
            Some((runtime, client)) => {
                let snap = runtime.block_on(client.fs_read_all(&path)).map_err(agent_error)?;
                (snap.bytes, Some(snap.mtime_ns))
            }
            None => {
                let bytes = fs::read(&path).map_err(|e| ValCodeError::IoError {
                    detail: t!("no se pudo leer '{0}': {1}", path, e),
                })?;
                (bytes, mtime)
            }
        };
        let text = String::from_utf8(bytes).map_err(|_| ValCodeError::IoError {
            detail: t!("'{0}' ya no es un archivo de texto UTF-8", path),
        })?;

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let EngineState { ref ts_registry, ref mut docs, .. } = *guard;
        let entry = docs.get_mut(&doc_id).ok_or_else(not_found)?;
        if entry.disk_mtime_ns != known_mtime {
            // Se guardó mientras se leía: lo leído ya es viejo.
            return unchanged(meta_from_entry(entry));
        }
        let outcome = if entry.doc.full_text() == text {
            RefreshOutcome::Unchanged
        } else if entry.doc.is_dirty() && !discard_changes {
            // Se conserva la fecha antigua: guardar seguirá avisando hasta que alguien decida.
            return Ok(DocumentRefresh { meta: meta_from_entry(entry), outcome: RefreshOutcome::Conflict });
        } else {
            entry.doc.replace_content(&text, now_unix_ms());
            sync_syntax_incremental(ts_registry, entry);
            RefreshOutcome::Reloaded
        };
        entry.doc.mark_saved();
        entry.disk_mtime_ns = mtime;
        Ok(DocumentRefresh { meta: meta_from_entry(entry), outcome })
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
        write_file_safely(Path::new(&path), text.as_bytes()).map_err(|e| ValCodeError::IoError {
            detail: t!("no se pudo guardar '{0}': {1}", path, e),
        })?;
        let saved_revision = guard.docs.get(&doc_id).map_or(0, |e| e.doc.text_revision());
        let disk_mtime_ns = local_mtime_ns(&path);
        rebind_document_path(&mut guard, doc_id, path, saved_revision, false, disk_mtime_ns)
    }

    /// "Guardar como" dentro de Termux: escribe por el agente y el documento pasa a ser remoto.
    /// Falla si ya existe algo en `remote_path`, para no pisar un archivo sin preguntar.
    pub fn termux_save_document_as(
        &self,
        doc_id: u64,
        remote_path: String,
    ) -> Result<DocumentMeta, ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        let (text, saved_revision) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            (entry.doc.full_text(), entry.doc.text_revision())
        };
        self.termux_create_file(remote_path.clone())?;
        let mtime = runtime
            .block_on(client.fs_write_atomic(&remote_path, None, text.into_bytes()))
            .map_err(|e| ValCodeError::AgentError {
                detail: t!("error guardando '{0}' en Termux: {1}", remote_path, e),
            })?;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        rebind_document_path(&mut guard, doc_id, remote_path, saved_revision, true, Some(mtime))
    }

    /// Vuelca el texto actual (guardado o no) en `target_path` sin tocar el estado del documento.
    /// Lo usa la copia de seguridad de cambios sin guardar; el texto no cruza a la JVM.
    pub fn backup_document(
        &self,
        doc_id: u64,
        target_path: String,
    ) -> Result<DocumentBackupInfo, ValCodeError> {
        let (text, info) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let info = DocumentBackupInfo {
                text_revision: entry.doc.text_revision(),
                is_remote: entry.is_remote,
                disk_mtime_ns: entry.disk_mtime_ns,
            };
            (entry.doc.full_text(), info)
        };
        write_file_safely(Path::new(&target_path), text.as_bytes()).map_err(|e| {
            ValCodeError::IoError {
                detail: t!("no se pudo respaldar el documento en '{0}': {1}", target_path, e),
            }
        })?;
        Ok(info)
    }

    /// Reabre un documento con los cambios sin guardar de `backup_path`. Queda marcado como
    /// modificado, y si era de Termux conserva su `mtime` para detectar conflictos al guardar.
    pub fn restore_document(
        &self,
        title: String,
        path: Option<String>,
        backup_path: String,
        language_id: Option<String>,
        is_remote: bool,
        disk_mtime_ns: Option<u64>,
    ) -> Result<DocumentMeta, ValCodeError> {
        let content = fs::read_to_string(&backup_path).map_err(|e| ValCodeError::IoError {
            detail: t!("no se pudo leer la copia '{0}': {1}", backup_path, e),
        })?;
        let meta = self.open_internal(title, path, content, language_id, disk_mtime_ns)?;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&meta.doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: meta.doc_id.to_string(),
        })?;
        entry.is_remote = is_remote;
        entry.doc.mark_unsaved();
        Ok(meta_from_entry(entry))
    }

    /// Marca como guardada la revisión `text_revision`, escrita por fuera del núcleo (por ejemplo a
    /// través de un `ContentResolver` de Android).
    pub fn mark_document_saved(
        &self,
        doc_id: u64,
        text_revision: u64,
    ) -> Result<DocumentMeta, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        entry.doc.mark_saved_at(text_revision);
        Ok(meta_from_entry(entry))
    }

    pub fn close_document(&self, doc_id: u64) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.leave_servers(doc_id);
        guard.docs.remove(&doc_id).is_some()
    }

    pub fn apply_action(&self, doc_id: u64, action: EditorAction) -> Result<u64, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        let indentation = entry.indentation;
        let Indentation { tab_size, .. } = indentation;
        let language = guard.languages.by_id(&entry.language_id);
        let comment_prefix = language.map_or_else(|| "//".to_owned(), |language| language.comment_line.clone());

        // Con un snippet a medias, `Tab` va de hueco en hueco.
        let doc = guard.docs.get_mut(&doc_id).map(|entry| &mut entry.doc);
        let is_snippet_action = match (&action, doc) {
            (EditorAction::Indent { timestamp_ms }, Some(doc)) => {
                doc.move_in_snippet(true, *timestamp_ms) || guard.expand_snippet_at_cursor(doc_id, *timestamp_ms)
            }
            (EditorAction::Outdent { timestamp_ms }, Some(doc)) => doc.move_in_snippet(false, *timestamp_ms),
            _ => false,
        };
        let mut text_mutated = is_snippet_action;
        if !is_snippet_action {
            let EngineState { docs, languages, tm_engine, settings, .. } = &mut *guard;
            let entry = docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let settings = settings.of(&entry.language_id);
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
                    entry.doc.type_backspace(indentation.tab_size, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::DeleteWord { forward, timestamp_ms } => {
                    entry.doc.delete_word(forward, timestamp_ms);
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
                    wrap_cols,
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
                    let metrics = RowMetrics { tab_size: tab_size.into(), wrap_cols };
                    entry.doc.move_cursors(mapped, extend, by_word, metrics);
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
                EditorAction::TypeText { text, timestamp_ms } => {
                    let kinds = token_kinds_at_cursors(tm_engine, entry, &text);
                    let typing = Typing {
                        language: languages.configuration(&entry.language_id),
                        indentation,
                        closes_brackets: AutoClosing::from_setting(&settings.auto_closing_brackets),
                        closes_quotes: AutoClosing::from_setting(&settings.auto_closing_quotes),
                        surrounds: settings.auto_surround != "never",
                        indents: !matches!(settings.auto_indent.as_str(), "none" | "keep"),
                        token_at: &|at| kinds.iter().find(|(byte, _)| *byte == at).map_or(TokenKind::Code, |(_, kind)| *kind),
                    };
                    entry.doc.type_text(&text, &typing, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::ToggleComment { timestamp_ms } => {
                    let block = languages.configuration(&entry.language_id).block_comment.as_ref();
                    match block.filter(|_| comment_prefix.is_empty()) {
                        Some((open, close)) => entry.doc.toggle_lines_in_block_comment((open, close), timestamp_ms),
                        None => entry.doc.toggle_line_comment(&comment_prefix, timestamp_ms),
                    }
                    text_mutated = true;
                }
                EditorAction::ToggleBlockComment { timestamp_ms } => {
                    if let Some((open, close)) = &languages.configuration(&entry.language_id).block_comment {
                        entry.doc.toggle_block_comment((open, close), timestamp_ms);
                        text_mutated = true;
                    }
                }
                EditorAction::MoveLines { delta, timestamp_ms } => {
                    entry.doc.move_lines(delta, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::Indent { timestamp_ms } => {
                    let typing = Typing {
                        language: languages.configuration(&entry.language_id),
                        indentation,
                        closes_brackets: AutoClosing::default(),
                        closes_quotes: AutoClosing::default(),
                        surrounds: false,
                        indents: !matches!(settings.auto_indent.as_str(), "none" | "keep"),
                        token_at: &|_| TokenKind::Code,
                    };
                    entry.doc.type_tab(&typing, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::Outdent { timestamp_ms } => {
                    entry.doc.shift_lines(-1, indentation, timestamp_ms);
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
                    entry.doc.toggle_fold(line, tab_size.into());
                }
                EditorAction::Fold => entry.doc.fold_at_cursors(tab_size.into()),
                EditorAction::Unfold => entry.doc.unfold_at_cursors(),
                EditorAction::FoldAll => entry.doc.fold_all(tab_size.into()),
                EditorAction::UnfoldAll => entry.doc.unfold_all(),
                EditorAction::SetSelectionRange {
                    anchor_line,
                    anchor_col_utf16,
                    active_line,
                    active_col_utf16,
                } => {
                    entry.doc.set_selection_utf16(
                        anchor_line,
                        anchor_col_utf16,
                        active_line,
                        active_col_utf16,
                    );
                }
                EditorAction::DeleteLines { timestamp_ms } => {
                    entry.doc.delete_lines(timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::DuplicateLines { up, timestamp_ms } => {
                    entry.doc.duplicate_lines(up, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::InsertLineRelative { above, timestamp_ms } => {
                    entry.doc.insert_line_relative(above, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::IndentStrict { timestamp_ms } => {
                    entry.doc.shift_lines(1, indentation, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::SelectLine => entry.doc.select_current_line(),
                EditorAction::SelectAllOccurrences => entry.doc.select_all_occurrences(),
                EditorAction::AddCursorVertical { delta } => {
                    entry.doc.add_cursor_vertical(delta, tab_size.into());
                }
                EditorAction::Cancel => entry.doc.cancel(),
                EditorAction::SetIndentation { tab_size, insert_spaces } => {
                    entry.indentation = Indentation { tab_size: tab_size.clamp(1, 255) as u8, insert_spaces };
                    entry.is_indentation_chosen = true;
                }
                EditorAction::DetectIndentation => {
                    entry.indentation = Indentation::detect(entry.doc.rope(), entry.indentation);
                    entry.is_indentation_chosen = true;
                }
                EditorAction::ConvertIndentation { insert_spaces, timestamp_ms } => {
                    entry.indentation.insert_spaces = insert_spaces;
                    entry.is_indentation_chosen = true;
                    entry.doc.convert_indentation(entry.indentation, timestamp_ms);
                    text_mutated = true;
                }
                EditorAction::ToggleWordWrap => {
                    entry.look.word_wrap = !entry.look.word_wrap;
                    entry.is_word_wrap_chosen = true;
                }
                EditorAction::JumpToMatchingBracket => {
                    let _ = entry.doc.jump_to_matching_bracket();
                }
                EditorAction::ResolveConflict { line, side, timestamp_ms } => {
                    let line = line.unwrap_or_else(|| entry.doc.primary_cursor_position(tab_size.into()).0);
                    text_mutated = entry.doc.resolve_conflict(line as usize, side.into(), timestamp_ms);
                }
                EditorAction::ResolveAllConflicts { side, timestamp_ms } => {
                    text_mutated = entry.doc.resolve_all_conflicts(side.into(), timestamp_ms) > 0;
                }
                EditorAction::JumpToConflict { forward } => {
                    entry.doc.jump_to_conflict(forward);
                }
            }
        }

        if text_mutated {
            let EngineState {
                ref ts_registry,
                ref mut docs,
                ..
            } = *guard;
            if let Some(entry) = docs.get_mut(&doc_id) {
                sync_syntax_incremental(ts_registry, entry);
            }
        }
        if let Some(entry) = guard.docs.get_mut(&doc_id) {
            entry.doc.update_snippets();
        }

        let ver = guard
            .docs
            .get(&doc_id)
            .map(|e| e.doc.version())
            .unwrap_or(0);
        Ok(ver)
    }

    /// VS Code `Ctrl+X`: cuts active selections, or cuts the full line when selection is empty.
    pub fn cut_selection_or_line(
        &self,
        doc_id: u64,
        timestamp_ms: u64,
    ) -> Result<String, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let EngineState {
            ref ts_registry,
            ref mut docs,
            ..
        } = *guard;
        let entry = docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        let cut = entry.doc.cut_or_delete_lines(timestamp_ms);
        sync_syntax_incremental(ts_registry, entry);
        Ok(cut)
    }

    /// Single batched FFI call building the entire visible viewport (Rule R-02).
    pub fn get_viewport_frame(&self, query: ViewportQuery) -> Result<ViewportFrame, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let theme = guard.active_theme.clone();
        let tab_size = guard.docs.get(&query.doc_id).map_or(4, |entry| entry.indentation.tab_size.into());
        let settings = guard.settings.of(guard.docs.get(&query.doc_id).map_or("", |entry| &entry.language_id));
        let sticky_scroll_enabled = settings.sticky_scroll_enabled;
        let wants_twins = settings.selection_highlight;

        let (use_textmate, total_lines, doc_bp_lines, debug_active_line) = {
            let entry = guard.docs.get(&query.doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: query.doc_id.to_string(),
            })?;
            let key = entry.doc.file_path().unwrap_or(&entry.title).to_owned();
            let bps = guard.breakpoints.get(&key).cloned().unwrap_or_default();
            let active_dbg_line = guard.dap_client.as_ref().and_then(|dap| {
                let snap = dap.snapshot();
                if snap.state == core_dap::DapSessionState::Stopped {
                    match (snap.active_path.as_deref(), snap.active_line_1based) {
                        (Some(ap), Some(l1)) if ap == key => Some(l1.saturating_sub(1)),
                        _ => None,
                    }
                } else {
                    None
                }
            });
            (
                entry.ts_doc.is_none() && entry.language_id != "plaintext",
                entry.doc.line_count() as u32,
                bps,
                active_dbg_line,
            )
        };

        let metrics = RowMetrics { tab_size, wrap_cols: query.wrap_cols };
        let is_finding = query.find.is_some();
        let mut find_status = FindStatusDto::default();
        guard.settle_decoration_texts(query.doc_id);
        let EngineState { ref mut docs, ref semantic_kinds, theme_stamp, .. } = *guard;
        if let Some(entry) = docs.get_mut(&query.doc_id) {
            entry.semantic.settle_styles(&theme, theme_stamp, semantic_kinds, &entry.language_id);
            entry.doc.prepare_rows(metrics);
            if let Some(query) = query.find.clone() {
                find_status = entry.doc.find(&query.into()).into();
            }
            entry.doc.find_twins(wants_twins);
            entry.follow_writing();
        }
        let (mut minimap_first_row, mut minimap) = (0, Minimap::default());
        if let Some(overview) = query.overview.as_ref().filter(|overview| overview.minimap_row_px > 0.0) {
            let total_rows = guard.docs.get(&query.doc_id).map_or(0, |entry| entry.doc.rows(metrics).total_rows());
            minimap_first_row = overview.minimap_first_row(query.first_row.min(total_rows), total_rows);
            minimap = guard.minimap(query.doc_id, metrics, minimap_first_row, overview.minimap_rows(), &theme);
        }
        let entry = guard.docs.get(&query.doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: query.doc_id.to_string(),
        })?;
        let layout = entry.doc.rows(metrics);
        let total_rows = layout.total_rows();
        let first_row = query.first_row.min(total_rows.saturating_sub(1));
        let end_row = first_row.saturating_add(query.visible_rows.max(1)).min(total_rows);
        let first_line = layout.line_at_row(first_row).0 as u32;
        let end_line = layout.line_at_row(end_row.saturating_sub(1)).0 as u32 + 1;

        // Compute TextMate lines upfront via checkpoint-sliced incremental feeder (O(viewport))
        let shown_lines: Vec<Range<usize>> =
            layout.visible_runs(first_line as usize..end_line as usize).collect();
        let bracket_pairs = guard.colored_brackets(query.doc_id);
        let mut brackets_by_line: HashMap<usize, Vec<Bracket>> = HashMap::new();
        let mut is_highlight_pending = minimap.is_pending;
        let tm_spans_by_line: Option<HashMap<usize, Vec<ByteStyleSpan>>> = if use_textmate {
            let deadline = Some(Instant::now() + HIGHLIGHT_BUDGET);
            let EngineState {
                ref mut tm_engine,
                ref mut docs,
                ..
            } = *guard;
            if let Some(entry) = docs.get_mut(&query.doc_id) {
                let OpenDocumentEntry {
                    ref doc,
                    ref mut tm_cache,
                    ref language_id,
                    ..
                } = *entry;
                let mut by_line = HashMap::new();
                for run in &shown_lines {
                    let request = HighlightRequest { language_id, lines: run.clone(), theme: &theme, brackets: &bracket_pairs, deadline };
                    let found = tm_engine.highlight_lines(request, tm_cache, |line| doc.line_text(line).unwrap_or_default());
                    is_highlight_pending |= found.is_pending;
                    by_line.extend(run.clone().zip(found.spans));
                    brackets_by_line.extend(run.clone().zip(found.brackets));
                }
                Some(by_line)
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

        let sticky_headers = match entry.ts_doc {
            Some(ref ts_doc) if sticky_scroll_enabled && first_line > 0 => ts_doc.sticky_header_lines(first_line, 3),
            _ => Vec::new(),
        };

        // Compute Tree-sitter byte spans for the visible byte range ONLY with zero full-file allocation
        let mut ts_spans = Vec::new();
        if let Some(ref ts_doc) = entry.ts_doc {
            let above = sticky_headers.iter().map(|&line| line as usize..line as usize + 1);
            for run in above.filter(|header| header.end <= first_line as usize).chain(shown_lines.iter().cloned()) {
                ts_spans.extend(guard.ts_registry.highlight_range_with_provider(
                    ts_doc,
                    RopeTextProvider(rope),
                    rope.line_to_byte(run.start),
                    rope.line_to_byte(run.end),
                    &theme,
                ));
                if bracket_pairs.is_empty() {
                    continue;
                }
                for bracket in ts_doc.brackets_in(rope.line_to_byte(run.start)..rope.line_to_byte(run.end), &bracket_pairs) {
                    let line = rope.byte_to_line(bracket.range.start);
                    let start = rope.line_to_byte(line);
                    let range = bracket.range.start - start..bracket.range.end - start;
                    brackets_by_line.entry(line).or_default().push(Bracket { range, ..bracket });
                }
            }
        }

        let (primary_line, _, primary_visual_col) = entry.doc.primary_cursor_position(tab_size);
        let primary_head = entry.doc.selections().primary().head.0;
        let breadcrumb_symbol = entry.ts_doc.as_ref().and_then(|d| {
            d.breadcrumb_symbol_with(primary_head, |s, e| {
                let s_c = rope.byte_to_char(s.min(rope.len_bytes()));
                let e_c = rope.byte_to_char(e.min(rope.len_bytes()).max(s_c));
                Some(rope.slice(s_c..e_c).to_string())
            })
        });

        let visible = VisibleRows::new(entry.doc.rows(metrics), rope, first_line, first_row..end_row);
        let painting = guard.painting(entry, &visible, start_byte..end_byte);
        let mut lenses = guard.conflict_lenses(entry, &visible, first_row..end_row);
        guard.add_code_lenses(entry, &visible, first_row..end_row, &mut lenses);
        let needs_code_lenses = guard.needs_code_lenses(entry, first_line..end_line);
        let highlights = guard.highlights(entry, &visible, start_byte..end_byte, is_finding);
        let needs_occurrences = guard.needs_occurrences(entry);
        let needs_colors = guard.needs_colors(entry);
        let needs_semantic_tokens = guard.needs_semantic_tokens(entry);
        let needs_inlay_hints = guard.needs_inlay_hints(entry, first_line..end_line);

        // Los colores de `window`, unos bytes de la línea, contados desde donde empieza.
        let spans_of_line = |line: usize, window: Range<usize>| -> Vec<StyledSpan> {
            let start = rope.line_to_byte(line);
            let spans: Vec<ByteStyleSpan> = match tm_spans_by_line {
                Some(ref by_line) => by_line.get(&line).cloned().unwrap_or_default(),
                None => ts_spans
                    .iter()
                    .filter(|s| s.end_byte > start && s.start_byte < start + window.end)
                    .map(|s| ByteStyleSpan { start_byte: s.start_byte.saturating_sub(start), end_byte: s.end_byte - start, ..*s })
                    .collect(),
            };
            let spans = entry.semantic.paint(start, spans, theme.editor_fg, rope.line(line).len_bytes());
            let brackets = brackets_by_line.get(&line).map_or(&[][..], Vec::as_slice);
            let bracket_color = |bracket: &Bracket| match bracket.level {
                Some(level) => theme.bracket_colors.get(level as usize % theme.bracket_colors.len().max(1)).copied(),
                None => Some(theme.unexpected_bracket_fg),
            };
            let colored: Vec<_> = brackets.iter().filter_map(|b| Some((b.range.clone(), bracket_color(b)?))).collect();

            let slice = rope.line(line);
            let to_utf16 = |byte: usize| line_byte_to_utf16(slice, byte).map_or(0, |u| u.0);
            let window_u16 = to_utf16(window.start);
            let in_window = |byte: usize| to_utf16(byte.clamp(window.start, window.end)).saturating_sub(window_u16);
            let tints = painting.tints.get(&line).map_or(&[][..], Vec::as_slice);
            tinted(paint_brackets(spans, &colored), tints, theme.editor_fg)
                .into_iter()
                .filter(|span| span.end_byte > window.start && span.start_byte < window.end)
                .map(|span| StyledSpan {
                    start_col_utf16: in_window(span.start_byte),
                    end_col_utf16: in_window(span.end_byte),
                    fg_argb: span.fg_argb,
                    bg_argb: 0,
                    style_flags: span.style_flags,
                })
                .filter(|span| span.start_col_utf16 < span.end_col_utf16)
                .collect()
        };

        let layout = visible.layout;
        let mut rendered_lines = Vec::with_capacity((end_row - first_row) as usize);
        let ends_of_notes = painting.notes.iter().map(LineNoteDto::end_cell);
        let mut max_line_cols = ends_of_notes.max().filter(|_| query.wrap_cols == 0).unwrap_or(0);

        for vl in &visible.lines {
            let l_idx = vl.line;
            let line_num = l_idx as u32;
            let line_slice = rope.line(l_idx);
            let content_chars = line_content_char_len(line_slice);
            let full_line_text = line_slice.slice(..content_chars).to_string();

            let complex = line_has_complex_scripts(&full_line_text);
            let line_start = rope.line_to_byte(l_idx);
            let has_hints = !entry.doc.injected_in_line(l_idx).is_empty();
            // Medir una línea enorme en cada fotograma costaría demasiado: ahí valen los caracteres.
            max_line_cols = max_line_cols.max(if (complex || has_hints) && full_line_text.len() <= 4096 {
                layout.cell_of_text(l_idx, &vl.rows, vl.rows.starts.len() - 1, full_line_text.len())
            } else {
                content_chars as u32
            });

            // De una línea enorme (> 4096 bytes) solo se prepara lo que se ve.
            let window = if full_line_text.len() <= 4096 {
                0..full_line_text.len()
            } else if query.wrap_cols > 0 {
                vl.row_bytes(vl.shown.start).start..vl.row_bytes(vl.shown.end - 1).end
            } else {
                let approx_char_start = (query.first_visual_col as usize).saturating_sub(64);
                let approx_char_end = (approx_char_start + query.max_visual_cols as usize + 256)
                    .min(content_chars);
                let safe_start = approx_char_start.min(approx_char_end);
                line_slice.char_to_byte(safe_start)..line_slice.char_to_byte(approx_char_end)
            };
            let to_utf16 = |byte: usize| line_byte_to_utf16(line_slice, byte).map_or(0, |u| u.0);
            let window_u16 = to_utf16(window.start);
            let styled_spans = spans_of_line(l_idx, window.clone());

            let indent_guides_cols = compute_indent_guides(&full_line_text, tab_size);
            let fold_state = if entry.doc.is_folded(line_num) {
                2
            } else if entry.doc.is_foldable(line_num, tab_size) {
                1
            } else {
                0
            };
            let git_marker = entry.git_markers.get(&line_num).copied().unwrap_or(0);
            let has_breakpoint = doc_bp_lines.contains(&line_num);

            for row in vl.shown.clone() {
                let row_bytes = vl.row_bytes(row);
                let bytes = row_bytes.start.max(window.start)..row_bytes.end.min(window.end);
                let start_u16 = to_utf16(bytes.start) - window_u16;
                let end_u16 = to_utf16(bytes.end) - window_u16;
                let is_first = row == 0;
                let is_last = row + 1 == vl.rows.starts.len();
                let text_cell = if complex || !is_first {
                    layout.cell_at_byte(l_idx, &vl.rows, row, bytes.start)
                } else {
                    bytes.start as u32
                };
                let spans = styled_spans
                    .iter()
                    .filter(|s| s.end_col_utf16 > start_u16 && s.start_col_utf16 < end_u16)
                    .map(|s| StyledSpan {
                        start_col_utf16: s.start_col_utf16.max(start_u16) - start_u16,
                        end_col_utf16: s.end_col_utf16.min(end_u16) - start_u16,
                        ..s.clone()
                    })
                    .collect();
                let text = full_line_text[bytes.clone()].to_owned();
                let (text, spans) = guard.woven(entry, line_start + bytes.start..line_start + bytes.end, is_last, text, spans);
                rendered_lines.push(RenderedLine {
                    row: vl.first_row + row as u32,
                    line_number: line_num,
                    is_continuation: !is_first,
                    start_col_utf16: window_u16 + start_u16,
                    text_cell,
                    origin_cell: vl.rows.origin_cell(row),
                    has_complex_scripts: complex || (has_hints && line_has_complex_scripts(&text)),
                    text,
                    spans,
                    // La marca de «aquí se borró» va al pie de la línea; las otras, en toda ella.
                    git_marker: if git_marker == 3 && !is_last { 0 } else { git_marker },
                    fold_state: if is_first { fold_state } else { 0 },
                    fold_marker_cell: (is_last && fold_state == 2)
                        .then(|| layout.cell_of_text(l_idx, &vl.rows, row, row_bytes.end)),
                    has_breakpoint: has_breakpoint && is_first,
                    indent_guides_cols: indent_guides_cols
                        .iter()
                        .copied()
                        .filter(|&col| is_first || u32::from(col) < vl.rows.indent_of(row))
                        .collect(),
                });
            }
        }

        // Cursores y selecciones a la vista
        let sels = entry.doc.selections();
        let mut cursors = Vec::with_capacity(sels.ranges.len());
        let mut selection_rects = Vec::new();
        let (primary_head_line, primary_head_byte) = entry.doc.byte_to_line_col(primary_head);
        let (primary_row, primary_cell) = layout.position_of(primary_head_line, primary_head_byte);

        for sel in &sels.ranges {
            let (head_line, head_byte) = entry.doc.byte_to_line_col(sel.head.0);
            if let Some(vl) = visible.line(head_line) {
                let row = vl.rows.row_at_byte(head_byte);
                if vl.shown.contains(&row) {
                    cursors.push(CursorVisual {
                        row: vl.first_row + row as u32,
                        cell: layout.cell_at_byte(head_line, &vl.rows, row, head_byte),
                    });
                }
            }

            if !sel.is_empty() {
                visible.push_range(&entry.doc, sel.start()..sel.end(), &mut selection_rects);
            }
        }
        let primary_sel = sels.primary();
        let selection_end = |byte: usize, is_end: bool| {
            let (line, byte_in_line) = entry.doc.byte_to_line_col(byte);
            let rows = layout.line_rows(line);
            // Si acaba justo donde se parte la línea, se ve al final de esa fila y no en la otra.
            let row = rows.row_at_byte(byte_in_line.saturating_sub(usize::from(is_end)));
            let cell = if is_end { layout.cell_at_byte(line, &rows, row, byte_in_line) } else { layout.cell_of_text(line, &rows, row, byte_in_line) };
            SelectionEnd {
                line: line as u32,
                col_utf16: line_byte_to_utf16(rope.line(line), byte_in_line).map_or(0, |u| u.0),
                row: layout.row_of_line(line) + row as u32,
                cell,
            }
        };
        let primary_selection = (!primary_sel.is_empty()).then(|| SelectionEnds {
            start: selection_end(primary_sel.start(), false),
            end: selection_end(primary_sel.end(), true),
        });

        let mut viewport_diags = Vec::new();
        let file_diags =
            entry.doc.file_path().map(|fp| guard.lsp_manager.diagnostics_for_path(fp)).unwrap_or_default();
        for d in &file_diags {
            let Some(vl) = visible.line(d.line as usize) else { continue };
            let end_col = if d.end_line == d.line { d.end_col_utf16 } else { d.start_col_utf16 + 8 };
            let to_byte = |col: u32| {
                utf16_to_line_byte(rope.line(vl.line), Utf16Col(col))
                    .map_or(vl.content_len, |byte| byte.min(vl.content_len))
            };
            let mut rects = Vec::new();
            visible.push_rects(vl, to_byte(d.start_col_utf16)..to_byte(end_col), &mut rects);
            if rects.is_empty() {
                rects.extend(visible.one_cell_at(vl, to_byte(d.start_col_utf16)));
            }
            viewport_diags
                .extend(rects.into_iter().map(|rect| DiagnosticSpanDto { rect, severity: d.severity }));
        }

        let mut snippet_stops = Vec::new();
        for (start, end) in entry.doc.snippet_ranges() {
            visible.push_range(&entry.doc, start..end, &mut snippet_stops);
        }
        let mut matching_brackets = Vec::new();
        let bracket_pair = entry.doc.find_matching_bracket();
        if let Some((open, close)) = bracket_pair {
            for (line, col) in [open, close] {
                let Some(vl) = visible.line(line as usize) else { continue };
                if let Ok(byte) = utf16_to_line_byte(rope.line(vl.line), Utf16Col(col)) {
                    visible.push_rects(vl, byte..byte + 1, &mut matching_brackets);
                }
            }
        }

        let sticky_line = |line_number: u32| {
            let text = entry.doc.line_text(line_number as usize)?;
            Some(StickyLineDto { line_number, spans: spans_of_line(line_number as usize, 0..text.len()), text })
        };
        let sticky_lines = sticky_headers.into_iter().filter_map(sticky_line).collect();

        let overview = query.overview.as_ref().map(|overview| {
            let sources = OverviewSources {
                layout: &visible.layout,
                find: query.find.as_ref(),
                diagnostics: &file_diags,
                brackets: [bracket_pair.map(|pair| pair.0 .0), bracket_pair.map(|pair| pair.1 .0)],
            };
            let (marks_id, marks) = guard.overview_marks(entry, overview, &sources);
            OverviewDto { marks_id, marks, minimap_first_row, minimap: minimap.rows, is_minimap_stale: minimap.is_stale }
        });

        let doc_version = entry.doc.version();
        if let Some(entry) = guard.docs.get_mut(&query.doc_id) {
            entry.shown_lines = (first_line, end_line.saturating_sub(1));
        }

        Ok(ViewportFrame {
            doc_version,
            total_lines,
            total_rows,
            max_line_cols,
            primary_line,
            primary_visual_col,
            primary_row,
            primary_cell,
            breadcrumb_symbol,
            lines: rendered_lines,
            cursors,
            selections: selection_rects,
            primary_selection,
            highlights,
            needs_occurrences,
            needs_inlay_hints,
            needs_colors,
            needs_semantic_tokens,
            find_status,
            overview,
            is_highlight_pending,
            diagnostics: viewport_diags,
            debug_active_line,
            matching_brackets,
            snippet_stops,
            sticky_lines,
            decorations: painting.rects,
            line_notes: painting.notes,
            gutter_icons: painting.icons,
            has_gutter_icons: painting.has_icons,
            lenses,
            needs_code_lenses,
        })
    }

    /// Posición del texto que se ve en una celda de la pantalla (para tocar y arrastrar).
    pub fn text_position_at(
        &self,
        doc_id: u64,
        row: u32,
        cell: u32,
        wrap_cols: u32,
    ) -> Result<TextPosition, ValCodeError> {
        self.with_rows(doc_id, wrap_cols, |doc, layout, tab_size| {
            let (line, visual_col) = layout.line_col_at(row, cell);
            let col = line_visual_col_to_utf16(doc.rope().line(line), visual_col, tab_size);
            TextPosition { line: line as u32, visual_col, col_utf16: col.0 }
        })
    }

    /// Fila de la pantalla donde se ve una posición del texto.
    pub fn row_of_position(
        &self,
        doc_id: u64,
        line: u32,
        col_utf16: u32,
        wrap_cols: u32,
    ) -> Result<u32, ValCodeError> {
        self.with_rows(doc_id, wrap_cols, |doc, layout, _| {
            let line = (line as usize).min(doc.line_count() - 1);
            let byte = utf16_to_line_byte(doc.rope().line(line), Utf16Col(col_utf16)).unwrap_or(0);
            layout.position_of(line, byte).0
        })
    }

    pub fn get_selected_text(&self, doc_id: u64) -> Result<String, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        Ok(entry.doc.selected_text())
    }

    /// Lo seleccionado, si sirve para buscarlo; así un bloque enorme no cruza a la JVM.
    pub fn get_search_seed(&self, doc_id: u64) -> Result<Option<String>, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        Ok(entry.doc.search_seed())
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
        let around = entry.doc.text_around_primary_cursor(max_utf16 as usize);
        Ok(TextAroundCursor { before: around.before, selected: around.selected, after: around.after })
    }

    pub fn find_in_document(
        &self,
        doc_id: u64,
        query: FindQueryDto,
        go_to: FindMove,
    ) -> Result<FindStatusDto, ValCodeError> {
        let step = match go_to {
            FindMove::Nearest => find::FindStep::Nearest,
            FindMove::Next => find::FindStep::Next,
            FindMove::Previous => find::FindStep::Previous,
        };
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        Ok(entry.doc.find_step(&query.into(), step).into())
    }

    pub fn replace_in_document(
        &self,
        doc_id: u64,
        query: FindQueryDto,
        replacement: String,
        replace_all: bool,
        timestamp_ms: u64,
    ) -> Result<u32, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let EngineState {
            ref ts_registry,
            ref mut docs,
            ..
        } = *guard;
        let entry = docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        let replaced = entry.doc.replace_matches(
            &query.into(),
            &replacement,
            replace_all,
            timestamp_ms,
        );
        if replaced > 0 {
            sync_syntax_incremental(ts_registry, entry);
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
            detail: t!("no se pudo leer la carpeta '{0}': {1}", path, e),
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
        Ok(guard.without_excluded(entries))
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
                detail: t!("no se pudo crear el archivo '{0}': {1}", path, e),
            })?;
        self.tell_files(&[path], FileChange::Created);
        Ok(())
    }

    pub fn create_dir(&self, path: String) -> Result<(), ValCodeError> {
        fs::create_dir_all(&path).map_err(|e| ValCodeError::IoError {
            detail: t!("no se pudo crear la carpeta '{0}': {1}", path, e),
        })?;
        self.tell_files(&[path], FileChange::Created);
        Ok(())
    }

    /// Renombra en disco y muda lo que haya abierto de ahí, sin perder sus cambios ni su historial.
    /// Devuelve los documentos mudados.
    pub fn rename_path(&self, from: String, to: String) -> Result<Vec<DocumentMeta>, ValCodeError> {
        rename_without_replacing(Path::new(&from), Path::new(&to)).map_err(|e| ValCodeError::IoError {
            detail: t!("no se pudo cambiar el nombre de '{0}' a '{1}': {2}", from, to, e),
        })?;
        Ok(self.move_open_documents(&from, &to))
    }

    pub fn delete_path(&self, path: String) -> Result<(), ValCodeError> {
        let p = Path::new(&path);
        if p.is_dir() {
            fs::remove_dir_all(p)
        } else {
            fs::remove_file(p)
        }
        .map_err(|e| ValCodeError::IoError {
            detail: t!("no se pudo eliminar '{0}': {1}", path, e),
        })?;
        self.tell_files(&[path], FileChange::Deleted);
        Ok(())
    }

    /// Lee la lista de archivos del proyecto para «Ir a archivo» y devuelve cuántos hay. Recorrer
    /// el proyecto es lo lento: se hace una vez al abrir el buscador y no en cada tecla.
    pub fn quick_open_load(&self, workspace_root: String, use_termux: bool) -> Result<u32, ValCodeError> {
        let exclude = self.state.lock().unwrap_or_else(|p| p.into_inner()).settings.unsearched();
        let mut files = if use_termux {
            let (runtime, client) = self.require_agent()?;
            runtime
                .block_on(client.fs_list_files(&workspace_root, QUICK_OPEN_MAX_FILES, exclude))
                .map_err(|e| ValCodeError::AgentError { detail: e.to_string() })?
        } else if Path::new(&workspace_root).is_dir() {
            core_search::list_files(&workspace_root, &exclude, QUICK_OPEN_MAX_FILES as usize)
        } else {
            return Err(ValCodeError::IoError { detail: t!("'{0}' no es una carpeta", workspace_root) });
        };
        files.sort_unstable();
        let count = files.len() as u32;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.quick_open = Arc::new(QuickOpenIndex { root: workspace_root, files });
        Ok(count)
    }

    /// Busca en la última lista leída con [`Self::quick_open_load`].
    pub fn quick_open_search(&self, query: String, max_results: u32) -> Vec<QuickOpenMatch> {
        let index = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            Arc::clone(&guard.quick_open)
        };
        let to_match = |rel: &String, score| QuickOpenMatch {
            relative_path: rel.clone(),
            full_path: format!("{}/{rel}", index.root.trim_end_matches('/')),
            score,
        };
        let cap = max_results.max(1) as usize;
        if query.trim().is_empty() {
            return index.files.iter().take(cap).map(|rel| to_match(rel, 1)).collect();
        }

        let mut matcher = Matcher::new(NucleoConfig::DEFAULT.match_paths());
        let pattern = Pattern::parse(&query, CaseMatching::Smart, Normalization::Smart);
        let mut buf = Vec::new();
        let mut scored: Vec<(u32, &String)> = index
            .files
            .iter()
            .filter_map(|rel| Some((pattern.score(Utf32Str::new(rel, &mut buf), &mut matcher)?, rel)))
            .collect();
        scored.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(b.1)));
        scored.into_iter().take(cap).map(|(score, rel)| to_match(rel, score)).collect()
    }

    pub fn load_settings(
        &self,
        global_path: Option<String>,
        workspace_root: Option<String>,
        in_termux: bool,
    ) -> EditorSettingsDto {
        let _turn = self.settings_turn.lock().unwrap_or_else(|p| p.into_inner());
        let mut files = self.connected_settings_files();
        let user = global_path.map(PathBuf::from);
        let snippets_dir = user.as_deref().and_then(|path| Some(path.parent()?.join("snippets")));
        let disk = if in_termux { Disk::Termux(self.require_agent().ok()) } else { Disk::Local };
        files.open(user, workspace_root.as_deref().map(Path::new), disk);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.settings_files = files;
        guard.snippets_dir = snippets_dir;
        guard.workspace_root = workspace_root;
        guard.is_workspace_in_termux = in_termux;
        guard.reload_user_snippets();
        apply_settings(&mut guard)
    }

    /// Vuelve a leer los `settings.json`, que pudo cambiar otro programa. Nada si siguen igual.
    pub fn refresh_settings(&self) -> Option<EditorSettingsDto> {
        let _turn = self.settings_turn.lock().unwrap_or_else(|p| p.into_inner());
        let mut files = self.connected_settings_files();
        let is_changed = files.reload();
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.settings_files = files;
        is_changed.then(|| apply_settings(&mut guard))
    }

    /// El sistema pasó al modo oscuro o al claro. Devuelve los ajustes si con eso cambian.
    pub fn set_system_dark(&self, is_dark: bool) -> Option<EditorSettingsDto> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let is_change = std::mem::replace(&mut guard.is_system_dark, is_dark) != is_dark;
        (is_change && guard.settings.general.follows_system).then(|| apply_settings(&mut guard))
    }

    /// Guarda lo que cambie respecto a los `settings.json`, sin tocar lo demás que haya en ellos.
    pub fn update_settings(&self, dto: EditorSettingsDto) -> Result<EditorSettingsDto, ValCodeError> {
        let (shown_theme, is_system_dark) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (theme_in_use(&guard, &guard.settings.general), guard.is_system_dark)
        };
        self.change_settings_files(|files| {
            let mut wanted = EditorSettings {
                icon_theme: dto.icon_theme,
                font_size: dto.font_size,
                tab_size: dto.tab_size,
                insert_spaces: dto.insert_spaces,
                word_wrap: dto.word_wrap,
                minimap_enabled: dto.minimap_enabled,
                sticky_scroll_enabled: dto.sticky_scroll_enabled,
                bracket_pair_colorization: dto.bracket_pair_colorization,
                auto_save: dto.auto_save,
                input_mode: dto.input_mode,
                keyboard_suggestions: dto.keyboard_suggestions,
                display_language: dto.display_language,
                // Los que solo se cambian desde la configuración.
                ..files.merged()
            };
            // Siguiendo al sistema, el que se enseña puede no ser el escrito. Si nadie lo ha elegido, se queda como está.
            if !wanted.follows_system || dto.color_theme != shown_theme {
                wanted.choose_theme(dto.color_theme, is_system_dark);
            }
            files.update_to(&wanted)
        })
    }

    fn open_internal(
        &self,
        title: String,
        path: Option<String>,
        content: String,
        language_hint: Option<String>,
        disk_mtime_ns: Option<u64>,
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

        let mut entry = OpenDocumentEntry {
            doc,
            title,
            language_id,
            ts_doc,
            tm_cache: TextMateDocCache::default(),
            is_remote: false,
            disk_mtime_ns,
            git_markers: HashMap::new(),
            marks_stamp: 0,
            lsp_opened: false,
            lsp_triggers: Vec::new(),
            signature_triggers: Vec::new(),
            suggestions: None,
            accepted: None,
            outline: None,
            words: (0, Vec::new()),
            decorations: Decorations::default(),
            decoration_texts: Vec::new(),
            settled_texts: None,
            minimap_colors: minimap::MinimapColors::default(),
            shown_lines: (0, 0),
            after_accept: None,
            code_lenses: code_lens::CodeLenses::default(),
            occurrences: occurrences::Occurrences::default(),
            inlay_hints: inlay_hints::InlayHints::default(),
            colors: color_samples::ColorSamples::default(),
            semantic: semantic_tokens::SemanticTokens::default(),
            indentation: Indentation { tab_size: 4, insert_spaces: true },
            is_indentation_chosen: false,
            look: DocumentLook::default(),
            is_word_wrap_chosen: false,
        };
        entry.follow(&guard.settings);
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
        let (runtime, signal) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (Arc::clone(&guard.runtime), Arc::clone(&guard.pty_output_signal))
        };

        let addr = format!("127.0.0.1:{port}");
        let conn_key = key.clone();
        let (client, env, rtt) = runtime
            .block_on(async move {
                let client = AgentClient::connect_with_signal(&addr, &conn_key, signal).await?;
                let rtt = client.ping_with_timeout(Duration::from_secs(5)).await?;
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
        guard.agent_session_key = Some(key);
        guard.agent_env = Some(env);
        guard.agent_last_rtt_ms = rtt;
        guard.missing_lsp_commands.clear();
        Ok(dto)
    }

    /// Vuelve a conectar con el mismo agente (mismo puerto y clave) y reengancha sus PTYs
    /// reenviando la salida que se produjo mientras no había conexión.
    ///
    /// Falla si no hay sesión previa o si el agente ya no existe; en ese caso hay que
    /// relanzarlo vía Termux con `termux_connect_agent`.
    pub fn termux_reconnect_agent(&self) -> Result<AgentReconnectDto, ValCodeError> {
        let (runtime, signal, port, key, known_seqs) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let key = guard.agent_session_key.clone().ok_or_else(|| ValCodeError::AgentError {
                detail: t!("No hay una sesión previa de valcode-agent para reanudar").into(),
            })?;
            if guard.agent_port == 0 {
                return Err(ValCodeError::AgentError {
                    detail: t!("Puerto de la sesión previa desconocido").into(),
                });
            }
            // El cliente anterior se conserva hasta que la reconexión funcione: si falla, un
            // nuevo intento necesita sus secuencias de PTY para reanudar sin repetir salida.
            let seqs = guard
                .agent
                .as_ref()
                .map(|c| c.pty_read_seqs())
                .unwrap_or_default();
            (
                Arc::clone(&guard.runtime),
                Arc::clone(&guard.pty_output_signal),
                guard.agent_port,
                key,
                seqs,
            )
        };

        let addr = format!("127.0.0.1:{port}");
        let result = runtime.block_on(async move {
            let client = AgentClient::connect_with_signal(&addr, &key, signal).await?;
            let rtt = client.ping_with_timeout(Duration::from_secs(3)).await?;
            let env = client.env_info().await?;
            let alive = client.list_ptys().await?;
            let mut resumed = Vec::new();
            let mut with_gap = Vec::new();
            let mut lost = Vec::new();
            for (channel_id, seq) in known_seqs {
                if !alive.iter().any(|p| p.channel_id == channel_id) {
                    lost.push(channel_id);
                    continue;
                }
                match client.attach_pty(channel_id, seq).await {
                    Ok((_, gap)) => {
                        resumed.push(channel_id);
                        if gap {
                            with_gap.push(channel_id);
                        }
                    }
                    Err(_) => lost.push(channel_id),
                }
            }
            Ok::<_, core_protocol::ProtocolError>((client, env, rtt, resumed, with_gap, lost))
        });
        let (client, env, rtt, resumed, with_gap, lost) =
            result.map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;

        let status = AgentStatusDto {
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
        let (old_client, lsp_manager) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            // Los LSP vivían en la conexión anterior y el agente ya los cerró.
            for doc in guard.docs.values_mut() {
                doc.lsp_opened = false;
            }
            let old = guard.agent.replace(client);
            guard.agent_env = Some(env);
            guard.agent_last_rtt_ms = rtt;
            guard.missing_lsp_commands.clear();
            guard.server_root = None;
            guard.extension_host = None;
            (old, Arc::clone(&guard.lsp_manager))
        };
        drop(old_client);
        self.extension_news.notify();
        runtime.block_on(lsp_manager.shutdown_all());
        Ok(AgentReconnectDto {
            status,
            resumed_channels: resumed,
            channels_with_gap: with_gap,
            lost_channels: lost,
        })
    }

    /// `true` si hay una sesión (puerto + clave) que `termux_reconnect_agent` puede reanudar.
    pub fn termux_has_resumable_session(&self) -> bool {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.agent_session_key.is_some() && guard.agent_port != 0
    }

    pub fn termux_disconnect_agent(&self, shutdown_remote: bool) {
        self.extensions_stop();
        let (runtime, client, lsp_manager) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.agent_port = 0;
            guard.agent_session_key = None;
            guard.agent_env = None;
            guard.terminals.forget_remote();
            guard.agent_last_rtt_ms = 0;
            guard.missing_lsp_commands.clear();
            guard.server_root = None;
            for doc in guard.docs.values_mut() {
                doc.lsp_opened = false;
            }
            (
                Arc::clone(&guard.runtime),
                guard.agent.take(),
                Arc::clone(&guard.lsp_manager),
            )
        };
        runtime.block_on(lsp_manager.shutdown_all());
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
        self.termux_ping_agent_timeout(15_000)
    }

    /// Ping con plazo propio: detecta en pocos segundos un agente congelado por el sistema.
    pub fn termux_ping_agent_timeout(&self, timeout_ms: u32) -> Result<AgentStatusDto, ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        let max_wait = Duration::from_millis(u64::from(timeout_ms.max(100)));
        let rtt = runtime
            .block_on(client.ping_with_timeout(max_wait))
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
        Ok(guard.without_excluded(entries))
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
            detail: t!("archivo binario no UTF-8: '{0}'", remote_path),
        })?;
        let title = Path::new(&remote_path)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(&remote_path)
            .to_owned();
        let meta = self.open_internal(title, Some(remote_path), content, None, Some(snap.mtime_ns))?;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(entry) = guard.docs.get_mut(&meta.doc_id) {
            entry.is_remote = true;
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
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            for (name, found) in &map {
                if found.is_some() {
                    guard.missing_lsp_commands.remove(name);
                }
            }
        }
        Ok(map
            .into_iter()
            .map(|(name, path)| TermuxToolCheckDto { name, path })
            .collect())
    }

    pub fn termux_create_file(&self, remote_path: String) -> Result<(), ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.fs_write_atomic(&remote_path, MUST_NOT_EXIST, Vec::new()))
            .map_err(|e| ValCodeError::AgentError {
                detail: match e {
                    ProtocolError::RpcRemote { code: 409, .. } => {
                        t!("ya existe '{0}'", remote_path)
                    }
                    other => other.to_string(),
                },
            })?;
        self.tell_files(&[remote_path], FileChange::Created);
        Ok(())
    }

    pub fn termux_create_dir(&self, remote_path: String) -> Result<(), ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.call(RpcMethod::FsMkdir {
                path: remote_path.clone(),
                recursive: true,
            }))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        self.tell_files(&[remote_path], FileChange::Created);
        Ok(())
    }

    /// Como [`Self::rename_path`], por el agente.
    pub fn termux_rename_path(&self, from: String, to: String) -> Result<Vec<DocumentMeta>, ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.call(RpcMethod::FsRename {
                from: from.clone(),
                to: to.clone(),
            }))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        Ok(self.move_open_documents(&from, &to))
    }

    pub fn termux_delete_path(&self, remote_path: String, recursive: bool) -> Result<(), ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.call(RpcMethod::FsDelete {
                path: remote_path.clone(),
                recursive,
            }))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        self.tell_files(&[remote_path], FileChange::Deleted);
        Ok(())
    }

    pub fn set_document_language(
        &self,
        doc_id: u64,
        language_id: String,
    ) -> Result<DocumentMeta, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let valid = guard.languages.by_id(&language_id).is_some() || language_id == "plaintext";
        if !valid {
            return Err(ValCodeError::LanguageRegistry {
                detail: t!("lenguaje desconocido: '{0}'", language_id),
            });
        }
        let text = {
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            entry.doc.full_text()
        };
        let ts_doc = guard.ts_registry.parse_document(&language_id, &text);
        let EngineState { docs, settings, .. } = &mut *guard;
        let entry = docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        entry.language_id = language_id;
        entry.ts_doc = ts_doc;
        entry.tm_cache = TextMateDocCache::default();
        entry.lsp_opened = false;
        entry.semantic = Default::default();
        entry.follow(settings);
        Ok(meta_from_entry(entry))
    }

    /// Dónde está el cursor principal, si el documento sigue abierto.
    pub fn cursor_position(&self, doc_id: u64) -> Option<TextPosition> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id)?;
        let (line, col_utf16, visual_col) = entry.doc.primary_cursor_position(entry.indentation.tab_size.into());
        Some(TextPosition { line, visual_col, col_utf16 })
    }

    pub fn jump_to_location(
        &self,
        doc_id: u64,
        line: u32,
        col_utf16: u32,
    ) -> Result<u64, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        entry.doc.jump_to_utf16(line as usize, col_utf16);
        Ok(entry.doc.version())
    }

    pub fn workspace_search(
        &self,
        root: String,
        query: String,
        case_sensitive: bool,
        max_results: u32,
        use_termux: bool,
    ) -> Result<Vec<WorkspaceSearchFileDto>, ValCodeError> {
        if query.is_empty() {
            return Ok(Vec::new());
        }
        let exclude = self.state.lock().unwrap_or_else(|p| p.into_inner()).settings.unsearched();
        let max_results = max_results.max(1);
        let request = GrepSearchReq { root, query, regex: false, case_sensitive, max_results, exclude };
        let root = request.root.trim_end_matches('/').to_owned();
        let found = if use_termux {
            let (runtime, client) = self.require_agent()?;
            runtime.block_on(client.grep_search(request)).map_err(|e| agent_error(e.to_string()))?
        } else if Path::new(&root).is_dir() {
            core_search::search(&request)
        } else {
            return Err(ValCodeError::IoError { detail: t!("directorio inválido para búsqueda: '{0}'", root) });
        };
        let hit = |hit: GrepLineMatch| WorkspaceSearchHitDto { line_number: hit.line_number, line_text: hit.line_text };
        let file = |file: GrepFileMatch| WorkspaceSearchFileDto {
            relative_path: strip_root_prefix(&file.path, &root),
            path: file.path,
            matches: file.matches.into_iter().map(hit).collect(),
        };
        Ok(found.into_iter().map(file).collect())
    }

    /// Le cuenta al servidor de lenguaje cómo va un documento, y lo arranca si hace falta. Devuelve si
    /// hubo algo que contarle.
    pub fn lsp_sync_document(&self, doc_id: u64, workspace_root: String) -> bool {
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if guard.server_root.as_ref().is_some_and(|(project, _)| *project != workspace_root) {
                guard.server_root = None;
            }
            let has_server = guard.docs.get(&doc_id).and_then(|entry| guard.languages.by_id(&entry.language_id)?.lsp.as_ref());
            if has_server.is_none_or(|server| guard.missing_lsp_commands.contains(&server.command)) {
                return false;
            }
        }
        self.language_server(doc_id, Some(workspace_root)).is_ok_and(|server| server.is_news)
    }

    /// Avisa a los servidores de lenguaje de los documentos que se han cerrado. Habla con Termux: fuera
    /// del hilo de la interfaz.
    pub fn lsp_close_documents(&self) {
        let (paths, runtime, lsp_mgr) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (std::mem::take(&mut guard.left_servers), Arc::clone(&guard.runtime), Arc::clone(&guard.lsp_manager))
        };
        if !paths.is_empty() {
            runtime.block_on(async {
                for path in &paths {
                    lsp_mgr.close_document(path).await;
                }
            });
        }
    }

    /// Duerme hasta que cambien los errores que dan los servidores de lenguaje o venza el plazo.
    /// Devuelve la revisión actual, para la próxima espera.
    pub fn lsp_wait_diagnostics(&self, seen: u64, timeout_ms: u32) -> u64 {
        let diagnostics = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.lsp_manager.diagnostics()
        };
        diagnostics.changed.wait(seen, Duration::from_millis(timeout_ms.into()))
    }

    pub fn lsp_get_diagnostics(&self) -> Vec<LspDiagnosticDto> {
        let lsp_mgr = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if let Some(host) = guard.live_host() {
                host.share_diagnostics(&guard.lsp_manager.diagnostics());
            }
            Arc::clone(&guard.lsp_manager)
        };
        lsp_mgr
            .all_diagnostics()
            .into_iter()
            .map(|d| LspDiagnosticDto {
                path: d.path,
                line: d.line,
                start_col_utf16: d.start_col_utf16,
                end_line: d.end_line,
                end_col_utf16: d.end_col_utf16,
                severity: d.severity,
                message: d.message,
                source: d.source,
            })
            .collect()
    }

    pub fn lsp_hover(
        &self,
        doc_id: u64,
        line: u32,
        col_utf16: u32,
    ) -> Result<Option<LspHoverDto>, ValCodeError> {
        let helpers = self.helpers(doc_id, "hover")?;
        let found = ask_all(&helpers, |client, path| async move { client.hover(&path, line, col_utf16).await })?;
        let texts: Vec<String> = found.into_iter().flatten().map(|hover| hover.markdown).collect();
        Ok((!texts.is_empty()).then(|| LspHoverDto { markdown: texts.join("\n\n---\n\n") }))
    }

    pub fn lsp_goto_definition(
        &self,
        doc_id: u64,
        line: u32,
        col_utf16: u32,
    ) -> Result<Option<LspLocationDto>, ValCodeError> {
        let helpers = self.helpers(doc_id, "definition")?;
        let found = ask_all(&helpers, |client, path| async move { client.goto_definition(&path, line, col_utf16).await })?;
        Ok(found.into_iter().flatten().next().map(|l| LspLocationDto {
            path: l.path,
            line: l.line,
            col_utf16: l.col_utf16,
        }))
    }

    pub fn lsp_active_servers(&self) -> Vec<LspServerStatusDto> {
        let (runtime, lsp_mgr) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (Arc::clone(&guard.runtime), Arc::clone(&guard.lsp_manager))
        };
        runtime
            .block_on(lsp_mgr.active_servers())
            .into_iter()
            .map(|s| LspServerStatusDto {
                language_id: s.language_id,
                command: s.command,
                root_path: s.root_path,
                running: s.running,
                diagnostic_count: s.diagnostic_count,
            })
            .collect()
    }

    pub fn lsp_evict_idle(&self, max_idle_secs: u64) {
        let (runtime, lsp_mgr) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (Arc::clone(&guard.runtime), Arc::clone(&guard.lsp_manager))
        };
        runtime.block_on(lsp_mgr.evict_idle(Duration::from_secs(max_idle_secs)));
    }

    pub fn lsp_shutdown_all(&self) {
        let (runtime, lsp_mgr) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            for doc in guard.docs.values_mut() {
                doc.lsp_opened = false;
            }
            (Arc::clone(&guard.runtime), Arc::clone(&guard.lsp_manager))
        };
        runtime.block_on(lsp_mgr.shutdown_all());
    }

    /// Abre la shell de Android dentro de la app, sin Termux.
    pub fn terminal_open_local(
        &self,
        home: String,
        tmp_dir: String,
        cwd: Option<String>,
        cols: u16,
        rows: u16,
    ) -> Result<PtySessionDto, ValCodeError> {
        let (runtime, terminals) = self.terminal_context();
        let spec = LocalShellSpec {
            home: &home,
            tmp_dir: &tmp_dir,
            cwd: cwd.as_deref(),
            cols: cols.max(10),
            rows: rows.max(4),
        };
        let (channel_id, pid, cwd) = terminals.open_local(&runtime, &spec).map_err(|e| {
            ValCodeError::TerminalError { detail: e.to_string() }
        })?;
        Ok(PtySessionDto { channel_id, pid, cwd })
    }

    /// Abre una shell en Termux a través de `valcode-agent`.
    pub fn pty_spawn_shell(
        &self,
        cwd: Option<String>,
        cols: u16,
        rows: u16,
    ) -> Result<PtySessionDto, ValCodeError> {
        let (runtime, client) = self.require_agent()?;
        let (terminals, default_home) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let home = guard
                .agent_env
                .as_ref()
                .map(|e| e.home.clone())
                .unwrap_or_else(|| "/data/data/com.termux/files/home".into());
            (Arc::clone(&guard.terminals), home)
        };
        let (cols, rows) = (cols.max(10), rows.max(4));
        let effective_cwd = cwd.unwrap_or(default_home);
        let spawned = runtime
            .block_on(client.spawn_buffered_pty(PtySpawnSpec {
                cmd: None,
                args: Vec::new(),
                cwd: effective_cwd.clone(),
                env: Default::default(),
                cols,
                rows,
            }))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        terminals.add_remote(spawned.channel_id, cols, rows);

        Ok(PtySessionDto {
            channel_id: spawned.channel_id,
            pid: spawned.pid,
            cwd: effective_cwd,
        })
    }

    pub fn pty_write(&self, channel_id: u32, data: Vec<u8>) -> Result<(), ValCodeError> {
        let session = self.terminal(channel_id)?;
        if session.is_local() {
            return session.write(data).map_err(|e| ValCodeError::TerminalError { detail: e.into() });
        }
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.write_stream(channel_id, data))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })
    }

    pub fn pty_resize(&self, channel_id: u32, cols: u16, rows: u16) -> Result<(), ValCodeError> {
        let session = self.terminal(channel_id)?;
        let (cols, rows) = (cols.max(10), rows.max(4));
        let resized = session.resize(cols, rows);
        self.pty_wake_waiters();
        if session.is_local() {
            return resized.map_err(|e| ValCodeError::TerminalError { detail: e.to_string() });
        }
        let (runtime, client) = self.require_agent()?;
        runtime
            .block_on(client.resize_pty(channel_id, cols, rows))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })
    }

    /// Procesa la salida pendiente de una terminal y dice si cambió o terminó.
    pub fn terminal_poll(&self, channel_id: u32) -> TerminalStatusDto {
        let Ok(session) = self.terminal(channel_id) else {
            return TerminalStatusDto { revision: 0, closed: true, exit_code: None, has_output: false };
        };
        let mut has_output = false;
        let mut closed = session.exit_code().is_some();
        let mut exit_code = session.exit_code();
        if !session.is_local() {
            // Sin conexión no se sabe si la shell terminó: no se marca cerrada (puede reanudarse).
            let agent = {
                let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                guard.agent.clone().map(|c| (Arc::clone(&guard.runtime), c))
            };
            if let Some((runtime, client)) = agent {
                let poll = client.poll_pty_output(channel_id);
                has_output = !poll.bytes.is_empty();
                let reply = session.feed(&poll.bytes);
                if !reply.is_empty() {
                    runtime.spawn(async move { client.write_stream(channel_id, reply).await });
                }
                closed = poll.closed;
                exit_code = poll.exit_code;
            }
        }
        let revision = session.screen().revision();
        TerminalStatusDto { revision, closed, exit_code, has_output }
    }

    /// Lo que cambió en la pantalla desde `seen_revision` (0 para recibirla entera).
    pub fn terminal_frame(
        &self,
        channel_id: u32,
        seen_revision: u64,
    ) -> Result<TerminalFrameDto, ValCodeError> {
        let session = self.terminal(channel_id)?;
        let frame = session.screen().frame(seen_revision);
        Ok(frame.into())
    }

    /// Escribe un aviso de ValCode en la pantalla, sin pasar por la shell.
    pub fn terminal_print(&self, channel_id: u32, text: String) -> Result<(), ValCodeError> {
        self.terminal(channel_id)?.feed(text.as_bytes());
        self.pty_wake_waiters();
        Ok(())
    }

    /// Borra la pantalla y el historial de una terminal.
    pub fn terminal_clear(&self, channel_id: u32) -> Result<(), ValCodeError> {
        self.terminal(channel_id)?.screen().clear();
        self.pty_wake_waiters();
        Ok(())
    }

    /// Generación actual de la señal de salida (para pasarla a `pty_wait_output`).
    pub fn pty_output_generation(&self) -> u64 {
        let signal = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            Arc::clone(&guard.pty_output_signal)
        };
        signal.generation()
    }

    /// Bloquea el hilo llamador (nunca el de UI) hasta que llegue salida de algún PTY, se cierre
    /// uno, cambie la conexión o venza `timeout_ms`. Devuelve la nueva generación. Sustituye
    /// el sondeo periódico: en reposo no hay ningún despertar.
    pub fn pty_wait_output(&self, seen_generation: u64, timeout_ms: u32) -> u64 {
        let signal = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            Arc::clone(&guard.pty_output_signal)
        };
        signal.wait(seen_generation, Duration::from_millis(u64::from(timeout_ms)))
    }

    /// Despierta a quien esté en `pty_wait_output` (al pausar la app o cambiar de sesión).
    pub fn pty_wake_waiters(&self) {
        let signal = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            Arc::clone(&guard.pty_output_signal)
        };
        signal.notify();
    }

    pub fn pty_close(&self, channel_id: u32) {
        let is_local = self.terminal(channel_id).is_ok_and(|s| s.is_local());
        let (runtime, terminals) = self.terminal_context();
        terminals.close(&runtime, channel_id);
        if is_local {
            return;
        }
        if let Ok((runtime, client)) = self.require_agent() {
            let _ = runtime.block_on(client.close_stream(channel_id));
        }
    }

    pub fn toggle_breakpoint(&self, path: String, line_0based: u32) -> Vec<u32> {
        let (updated_0based, lines_1based, runtime_dap) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let set = guard.breakpoints.entry(path.clone()).or_default();
            if !set.insert(line_0based) {
                set.remove(&line_0based);
            }
            let v0: Vec<u32> = set.iter().copied().collect();
            if v0.is_empty() {
                guard.breakpoints.remove(&path);
            }
            let v1: Vec<u32> = v0.iter().map(|l| l + 1).collect();
            let dap_pair = guard
                .dap_client
                .as_ref()
                .filter(|d| d.is_alive())
                .map(|d| (Arc::clone(&guard.runtime), Arc::clone(d)));
            (v0, v1, dap_pair)
        };
        if let Some((runtime, dap)) = runtime_dap {
            let _ = runtime.block_on(dap.set_breakpoints(&path, &lines_1based));
        }
        updated_0based
    }

    pub fn list_all_breakpoints(&self) -> Vec<DapBreakpointDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let mut out = Vec::new();
        for (path, lines) in &guard.breakpoints {
            for &line in lines {
                out.push(DapBreakpointDto {
                    path: path.clone(),
                    line_0based: line,
                });
            }
        }
        out.sort_by(|a, b| a.path.cmp(&b.path).then_with(|| a.line_0based.cmp(&b.line_0based)));
        out
    }

    pub fn clear_breakpoints(&self, path: Option<String>) {
        let (cleared_paths, runtime_dap) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let paths = match path {
                Some(p) => {
                    guard.breakpoints.remove(&p);
                    vec![p]
                }
                None => {
                    let keys: Vec<String> = guard.breakpoints.keys().cloned().collect();
                    guard.breakpoints.clear();
                    keys
                }
            };
            let dap_pair = guard
                .dap_client
                .as_ref()
                .filter(|d| d.is_alive())
                .map(|d| (Arc::clone(&guard.runtime), Arc::clone(d)));
            (paths, dap_pair)
        };
        if let Some((runtime, dap)) = runtime_dap {
            for p in cleared_paths {
                let _ = runtime.block_on(dap.set_breakpoints(&p, &[]));
            }
        }
    }

    pub fn dap_start_session(
        &self,
        language_id: String,
        program_path: String,
        cwd: String,
        args: Vec<String>,
    ) -> Result<DapSnapshotDto, ValCodeError> {
        let (dap_cfg, runtime, agent, prev_dap, initial_bps) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let lang_def = guard.languages.by_id(&language_id).cloned().ok_or_else(|| {
                ValCodeError::LanguageRegistry {
                    detail: t!("Lenguaje desconocido para DAP: '{0}'", language_id),
                }
            })?;
            let dap_cfg = lang_def.dap.ok_or_else(|| ValCodeError::AgentError {
                detail: t!("Sin adaptador DAP configurado para '{0}' (prueba Python, Rust, C/C++, Go o JS/TS)", lang_def.name),
            })?;
            let client = guard
                .agent
                .as_ref()
                .filter(|c| c.is_connected())
                .cloned()
                .ok_or_else(|| ValCodeError::AgentError {
                    detail: t!("Conecta Termux (valcode-agent) para depurar con DAP").into(),
                })?;
            let initial_bps: Vec<(String, Vec<u32>)> = guard
                .breakpoints
                .iter()
                .filter(|(p, lines)| !lines.is_empty() && p.starts_with('/'))
                .map(|(p, lines)| (p.clone(), lines.iter().map(|l| l + 1).collect()))
                .collect();
            let prev = guard.dap_client.take();
            (dap_cfg, Arc::clone(&guard.runtime), client, prev, initial_bps)
        };

        if let Some(old) = prev_dap {
            runtime.block_on(old.disconnect());
        }

        let spec = ProcessSpawnSpec {
            cmd: dap_cfg.command.clone(),
            args: dap_cfg.args.clone(),
            cwd: cwd.clone(),
            env: BTreeMap::new(),
        };
        let channel = runtime.block_on(agent.spawn_lsp(spec)).map_err(|e| {
            let hint = dap_cfg
                .termux_install
                .as_deref()
                .map(|c| t!(" (instala en Termux: {0})", c))
                .unwrap_or_default();
            ValCodeError::AgentError {
                detail: t!("No se pudo lanzar DAP '{0}'{1}: {2}", dap_cfg.command, hint, e),
            }
        })?;

        let dap = runtime
            .block_on(DapClient::start_launch(
                channel,
                &language_id,
                &dap_cfg.adapter_id,
                &program_path,
                &cwd,
                args,
                initial_bps,
            ))
            .map_err(|e| {
                let hint = dap_cfg
                    .termux_install
                    .as_deref()
                    .map(|c| t!(" · Instala en Termux: {0}", c))
                    .unwrap_or_default();
                ValCodeError::AgentError {
                    detail: t!("Error handshake DAP '{0}'{1}: {2}", dap_cfg.command, hint, e),
                }
            })?;

        let dto = dap_snapshot_dto_from(&dap.snapshot());
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.dap_client = Some(dap);
        Ok(dto)
    }

    pub fn dap_snapshot(&self) -> DapSnapshotDto {
        let client = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.dap_client.clone()
        };
        match client {
            Some(d) => dap_snapshot_dto_from(&d.snapshot()),
            None => dap_snapshot_dto_from(&DapSnapshot::idle()),
        }
    }

    pub fn dap_action(&self, action: DapControlAction) -> Result<DapSnapshotDto, ValCodeError> {
        let (runtime, dap) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let client = guard.dap_client.clone().ok_or_else(|| ValCodeError::AgentError {
                detail: t!("No hay sesión de depuración DAP activa").into(),
            })?;
            (Arc::clone(&guard.runtime), client)
        };

        let snap = match action {
            DapControlAction::Continue => runtime.block_on(dap.continue_exec()),
            DapControlAction::Pause => runtime.block_on(dap.pause()),
            DapControlAction::StepOver => runtime.block_on(dap.step_over()),
            DapControlAction::StepIn => runtime.block_on(dap.step_in()),
            DapControlAction::StepOut => runtime.block_on(dap.step_out()),
            DapControlAction::Stop => Ok(runtime.block_on(dap.disconnect())),
        }
        .map_err(|e| ValCodeError::AgentError {
            detail: e.to_string(),
        })?;
        Ok(dap_snapshot_dto_from(&snap))
    }

    pub fn dap_select_frame(&self, frame_id: i64) -> Result<DapSnapshotDto, ValCodeError> {
        let (runtime, dap) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let client = guard.dap_client.clone().ok_or_else(|| ValCodeError::AgentError {
                detail: t!("No hay sesión DAP activa").into(),
            })?;
            (Arc::clone(&guard.runtime), client)
        };
        let snap = runtime
            .block_on(dap.select_frame(frame_id))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })?;
        Ok(dap_snapshot_dto_from(&snap))
    }

    pub fn dap_evaluate(&self, expression: String) -> Result<String, ValCodeError> {
        let (runtime, dap) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let client = guard.dap_client.clone().ok_or_else(|| ValCodeError::AgentError {
                detail: t!("No hay sesión DAP activa").into(),
            })?;
            (Arc::clone(&guard.runtime), client)
        };
        runtime
            .block_on(dap.evaluate(&expression))
            .map_err(|e| ValCodeError::AgentError {
                detail: e.to_string(),
            })
    }
}

impl EngineState {
    /// Los paréntesis que se colorean por parejas. Quien resalte un documento tiene que pedir siempre los
    /// mismos: se guardan con las líneas ya analizadas.
    fn colored_brackets(&self, doc_id: u64) -> Vec<Pair> {
        let Some(entry) = self.docs.get(&doc_id) else { return Vec::new() };
        if !self.settings.of(&entry.language_id).bracket_pair_colorization {
            return Vec::new();
        }
        self.languages.configuration(&entry.language_id).colored_brackets.clone()
    }

    /// El documento deja de estar abierto con el nombre que tiene: sus errores ya no cuentan.
    fn leave_servers(&mut self, doc_id: u64) {
        let Some(entry) = self.docs.get_mut(&doc_id) else { return };
        let was_opened = std::mem::take(&mut entry.lsp_opened);
        let Some(path) = entry.doc.file_path().map(str::to_owned) else { return };
        self.lsp_manager.diagnostics().set(Finder::ValCode, &path, Vec::new());
        if was_opened {
            self.left_servers.push(path);
        }
    }
}

impl ValCodeEngine {
    /// Tras renombrar `from` en disco, lo que haya abierto de ahí pasa a llamarse como toca.
    fn move_open_documents(&self, from: &str, to: &str) -> Vec<DocumentMeta> {
        let moves: Vec<(u64, String)> = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let docs = guard.docs.iter();
            docs.filter_map(|(id, e)| Some((*id, moved_path(e.doc.file_path()?, from, to)?))).collect()
        };
        self.tell_files(&[from.to_owned()], FileChange::Deleted);
        self.tell_files(&[to.to_owned()], FileChange::Created);
        // Con el nombre viejo todavía puesto: para el servidor de lenguaje es otro archivo.
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            for (doc_id, _) in &moves {
                guard.leave_servers(*doc_id);
            }
        }
        self.lsp_close_documents();
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let breakpoints = std::mem::take(&mut guard.breakpoints);
        guard.breakpoints = breakpoints
            .into_iter()
            .map(|(path, lines)| (moved_path(&path, from, to).unwrap_or(path), lines))
            .collect();
        moves
            .into_iter()
            .filter_map(|(doc_id, path)| set_document_path(&mut guard, doc_id, path).ok().map(|e| meta_from_entry(e)))
            .collect()
    }

    fn with_rows<T>(
        &self,
        doc_id: u64,
        wrap_cols: u32,
        read: impl FnOnce(&Document, RowLayout<'_>, u32) -> T,
    ) -> Result<T, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        let tab_size = entry.indentation.tab_size.into();
        let metrics = RowMetrics { tab_size, wrap_cols };
        entry.doc.prepare_rows(metrics);
        Ok(read(&entry.doc, entry.doc.rows(metrics), tab_size))
    }

    fn terminal_context(&self) -> (Arc<tokio::runtime::Runtime>, Arc<TerminalHub>) {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        (Arc::clone(&guard.runtime), Arc::clone(&guard.terminals))
    }

    fn terminal(&self, channel_id: u32) -> Result<Arc<TerminalSession>, ValCodeError> {
        let (_, terminals) = self.terminal_context();
        terminals.get(channel_id).ok_or_else(|| ValCodeError::TerminalError {
            detail: t!("esa terminal ya se cerró").into(),
        })
    }

    /// Los `settings.json`, listos para leerlos y escribirlos. Quien llama tiene el turno.
    fn connected_settings_files(&self) -> SettingsFiles {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let mut files = guard.settings_files.clone();
        files.reconnect(&guard.runtime, guard.agent.as_ref().filter(|agent| agent.is_connected()));
        files
    }

    /// Cambia los `settings.json` y pone en uso lo que digan. Mientras escribe no retiene el motor.
    fn change_settings_files(&self, change: impl FnOnce(&mut SettingsFiles) -> Result<(), ValCodeError>) -> Result<EditorSettingsDto, ValCodeError> {
        let _turn = self.settings_turn.lock().unwrap_or_else(|p| p.into_inner());
        let mut files = self.connected_settings_files();
        let done = change(&mut files);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        // Aunque algo no se pudiera escribir, lo anterior sí.
        guard.settings_files = files;
        let settings = apply_settings(&mut guard);
        done.map(|()| settings)
    }

    fn require_agent(&self) -> Result<(Arc<tokio::runtime::Runtime>, Arc<AgentClient>), ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let client = guard
            .agent
            .as_ref()
            .filter(|c| c.is_connected())
            .cloned()
            .ok_or_else(|| ValCodeError::AgentError {
                detail: t!("Termux agent no conectado").into(),
            })?;
        Ok((Arc::clone(&guard.runtime), client))
    }

    /// El servidor de lenguaje de un documento, con el texto al día. Arranca uno si no lo hay.
    fn language_server(&self, doc_id: u64, project: Option<String>) -> Result<DocumentServer, ValCodeError> {
        let agent_error = |detail: String| ValCodeError::AgentError { detail };
        // Si es un archivo que se acaba de cerrar, el aviso tiene que llegar antes que la nueva apertura.
        self.lsp_close_documents();
        let (path, language, runtime, agent, manager, known_root, home) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
                detail: doc_id.to_string(),
            })?;
            let path = entry.doc.file_path().map(str::to_owned);
            let path = path.ok_or_else(|| agent_error(t!("Guarda o abre un archivo en disco para usar LSP").into()))?;
            // Ningún servidor sabe qué ajustes hay: de estos se ocupa ValCode.
            if guard.settings_files.is_settings_file(&path) {
                return Err(agent_error(t!("La configuración la revisa ValCode").into()));
            }
            let language = guard.languages.by_id(&entry.language_id).cloned();
            let language = language.ok_or_else(|| agent_error(t!("Sin configuración LSP para '{0}'", entry.language_id)))?;
            let agent = guard.agent.clone().filter(|agent| agent.is_connected());
            let agent = agent.ok_or_else(|| agent_error(t!("Conecta Termux (valcode-agent) para usar autocompletado/LSP").into()))?;
            let home = guard.agent_env.as_ref().map_or_else(|| "/".to_owned(), |env| env.home.clone());
            (path, language, Arc::clone(&guard.runtime), agent, Arc::clone(&guard.lsp_manager), guard.server_root.clone(), home)
        };
        let Some(command) = language.lsp.as_ref().map(|server| server.command.clone()) else {
            return Err(agent_error(t!("'{0}' no define servidor LSP en languages.toml", language.name)));
        };

        // Termux no entra en la carpeta privada de la app: ahí el servidor arranca desde su `home`.
        let root = match (known_root, project) {
            (Some((_, root)), _) => root,
            (None, Some(project)) => {
                let is_reachable = runtime.block_on(agent.fs_stat(&project)).is_ok_and(|found| found.is_dir);
                let root = if is_reachable { project.clone() } else { home.clone() };
                let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                guard.server_root = Some((project, root.clone()));
                root
            }
            (None, None) => home.clone(),
        };
        let path_inside = (root != home || path.starts_with(&home)).then_some(path.as_str());
        let started = runtime.block_on(manager.ensure_server(&agent, &language, path_inside, &root));

        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let client = match started {
            Ok(client) => client,
            Err(e) => {
                let detail = t!("LSP '{0}' no disponible ({1}). Instálalo en Termux desde panel Languages.", command, e);
                guard.missing_lsp_commands.insert(command);
                return Err(agent_error(detail));
            }
        };
        guard.missing_lsp_commands.remove(&command);
        let entry = guard.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
            detail: doc_id.to_string(),
        })?;
        let is_opening = !std::mem::replace(&mut entry.lsp_opened, true);
        if is_opening {
            entry.code_lenses.ask_again();
            entry.occurrences = Default::default();
            entry.inlay_hints.ask_again();
            entry.semantic.ask_again();
        }
        entry.lsp_triggers = client.completion_triggers();
        entry.signature_triggers = client.signature_triggers();
        let (revision, rope, known_as) = (entry.doc.text_revision(), entry.doc.rope().clone(), entry.known_as().to_owned());
        let diagnostics = guard.lsp_manager.diagnostics();
        drop(guard);
        let is_news = runtime
            .block_on(client.sync_document(&path, &known_as, revision, || rope.to_string()))
            .map_err(|e| agent_error(e.to_string()))?;
        if is_opening {
            diagnostics.wake();
        }
        Ok(DocumentServer { path, client, is_extensions: false, runtime, is_news })
    }
}

/// Les pregunta a todos a la vez. Devuelve lo que contesten, en su orden; si no contesta nadie, por qué.
fn ask_all<T, F>(helpers: &[DocumentServer], ask: impl Fn(Arc<core_lsp::LspClient>, String) -> F) -> Result<Vec<T>, ValCodeError>
where
    T: Send + 'static,
    F: std::future::Future<Output = Result<T, core_lsp::LspError>> + Send + 'static,
{
    let Some(first) = helpers.first() else { return Ok(Vec::new()) };
    let asked: Vec<_> = helpers.iter().map(|helper| helper.runtime.spawn(ask(Arc::clone(&helper.client), helper.path.clone()))).collect();
    let mut found = Vec::new();
    let mut failure = None;
    for answer in asked {
        match first.runtime.block_on(answer) {
            Ok(Ok(answer)) => found.push(answer),
            Ok(Err(e)) => failure = failure.or(Some(e.to_string())),
            Err(e) => failure = failure.or(Some(e.to_string())),
        }
    }
    match failure {
        Some(detail) if found.is_empty() => Err(agent_error(detail)),
        _ => Ok(found),
    }
}

fn dap_snapshot_dto_from(s: &DapSnapshot) -> DapSnapshotDto {
    DapSnapshotDto {
        state: s.state.as_str().to_owned(),
        language_id: s.language_id.clone(),
        program: s.program.clone(),
        active_path: s.active_path.clone(),
        active_line_0based: s.active_line_1based.map(|l| l.saturating_sub(1)),
        stop_reason: s.stop_reason.clone(),
        frames: s
            .frames
            .iter()
            .map(|f| DapStackFrameDto {
                id: f.id,
                name: f.name.clone(),
                source_path: f.source_path.clone(),
                line_1based: f.line_1based,
            })
            .collect(),
        selected_frame_id: s.selected_frame_id,
        variables: s
            .variables
            .iter()
            .map(|v| DapVariableDto {
                name: v.name.clone(),
                value: v.value.clone(),
                var_type: v.var_type.clone(),
            })
            .collect(),
        console: s
            .console
            .iter()
            .map(|c| DapConsoleLineDto {
                category: c.category.clone(),
                text: c.text.clone(),
            })
            .collect(),
    }
}

fn wasm_plugin_dto_from(info: &WasmPluginInfo) -> WasmPluginDto {
    // Los que trae ValCode tienen sus textos en la tabla; los de otros se enseñan como vienen.
    let shown = |text: &str| core_l10n::tr(text).to_owned();
    WasmPluginDto {
        id: info.id.clone(),
        name: info.name.clone(),
        version: info.version.clone(),
        description: shown(&info.description),
        is_builtin: info.is_builtin,
        commands: info
            .commands
            .iter()
            .map(|c| WasmPluginCommandDto {
                id: c.id.clone(),
                title: shown(&c.title),
                languages: c.languages.clone(),
            })
            .collect(),
    }
}

fn strip_root_prefix(full_path: &str, root_trimmed: &str) -> String {
    if let Some(stripped) = full_path.strip_prefix(root_trimmed) {
        stripped.trim_start_matches('/').to_string()
    } else {
        full_path.to_string()
    }
}

/// La sangría de un archivo: la que ya use, si se pide detectarla, o la de los ajustes.
fn indentation_of(doc: &Document, settings: &EditorSettings) -> Indentation {
    let wanted = Indentation { tab_size: settings.tab_size.clamp(1, 255) as u8, insert_spaces: settings.insert_spaces };
    if settings.detect_indentation { Indentation::detect(doc.rope(), wanted) } else { wanted }
}

/// El nombre del tema que piden esos ajustes. Si era para seguir al sistema y no está instalado, el de fábrica.
fn theme_in_use(state: &EngineState, settings: &EditorSettings) -> String {
    let name = settings.theme(state.is_system_dark);
    if settings.follows_system && state.themes.get(name).is_err() { default_theme(state.is_system_dark) } else { name }.to_owned()
}

/// Pone en uso lo que digan los `settings.json`.
fn apply_settings(state: &mut EngineState) -> EditorSettingsDto {
    let active = state.settings_files.active();
    let theme_name = theme_in_use(state, &active.general);
    if let Ok(theme) = state.themes.get(&theme_name) {
        state.use_theme(theme);
    }
    let _ = state.icon_themes.set_active(&active.general.icon_theme);
    state.icon_themes.ensure_active_valid();
    state.settings = active;
    state.excluded = Excluded::new(&state.settings.hidden());
    for entry in state.docs.values_mut() {
        entry.follow(&state.settings);
    }
    settings_page::share_with_servers(state);
    EditorSettingsDto::new(&state.settings.general, theme_name, state.is_system_dark)
}

impl OpenDocumentEntry {
    /// Como llaman a su lenguaje los servidores y las extensiones.
    fn known_as(&self) -> &str {
        let allows_comments = self.language_id == "json" && self.doc.file_path().is_some_and(allows_comments);
        if allows_comments { "jsonc" } else { vscode_id(&self.language_id) }
    }

    /// Toma lo que digan los ajustes para su lenguaje, menos lo que se eligió a mano.
    fn follow(&mut self, settings: &ActiveSettings) {
        let settings = settings.of(&self.language_id);
        if !self.is_indentation_chosen {
            self.indentation = indentation_of(&self.doc, settings);
        }
        self.look = DocumentLook {
            word_wrap: if self.is_word_wrap_chosen { self.look.word_wrap } else { settings.word_wrap != "off" },
            minimap: settings.minimap_enabled,
            sticky_scroll: settings.sticky_scroll_enabled,
        };
    }
}

/// En qué clase de texto está cada cursor, si `text` es algo que dependa de ello.
fn token_kinds_at_cursors(tm_engine: &mut TextMateEngine, entry: &OpenDocumentEntry, text: &str) -> Vec<(usize, TokenKind)> {
    if text != "\n" && !text.starts_with(|c: char| c.is_ascii_punctuation()) {
        return Vec::new();
    }
    entry.doc.selections().ranges.iter().map(|sel| sel.start()).map(|at| (at, token_kind_at(tm_engine, entry, at))).collect()
}

/// Qué sería una letra escrita en ese byte.
fn token_kind_at(tm_engine: &mut TextMateEngine, entry: &OpenDocumentEntry, at: usize) -> TokenKind {
    let (line, byte) = entry.doc.byte_to_line_col(at);
    let line_text = entry.doc.line_text(line).unwrap_or_default();
    let byte = byte.min(line_text.len());
    match &entry.ts_doc {
        Some(ts_doc) => ts_doc.token_kind_at(at, &line_text[..byte]),
        None => tm_engine.token_kind_at(&entry.language_id, &entry.tm_cache, line, &line_text, byte),
    }
}

/// `spans` con los paréntesis de otro color por encima, sin tocar su letra.
fn paint_brackets(spans: Vec<ByteStyleSpan>, brackets: &[(Range<usize>, u32)]) -> Vec<ByteStyleSpan> {
    if brackets.is_empty() {
        return spans;
    }
    let mut out = Vec::with_capacity(spans.len() + brackets.len() * 2);
    let mut pending = VecDeque::from(spans);
    for (range, color) in brackets {
        let mut style_flags = 0;
        while let Some(span) = pending.pop_front_if(|span| span.start_byte < range.end) {
            if span.start_byte < range.start {
                out.push(ByteStyleSpan { end_byte: span.end_byte.min(range.start), ..span });
            }
            if span.end_byte > range.start {
                style_flags = span.style_flags;
            }
            if span.end_byte > range.end {
                pending.push_front(ByteStyleSpan { start_byte: range.end, ..span });
                break;
            }
        }
        out.push(ByteStyleSpan { start_byte: range.start, end_byte: range.end, fg_argb: *color, style_flags });
    }
    out.extend(pending);
    out
}

fn sync_syntax_incremental(ts_registry: &TreeSitterRegistry, entry: &mut OpenDocumentEntry) {
    let edits = entry.doc.take_pending_edits();
    if edits.is_empty() {
        return;
    }
    entry.semantic.follow(&edits, entry.doc.rope());
    for edit in &edits {
        let row = edit.start_point.row;
        entry.tm_cache.edit(row, edit.old_end_point.row - row, edit.new_end_point.row - row);
        entry.decorations.follow_edit(edit.start_byte, edit.old_end_byte, edit.new_end_byte);
    }

    let OpenDocumentEntry {
        ref doc,
        ref mut ts_doc,
        ref language_id,
        ..
    } = *entry;

    if let Some(ref mut ts) = *ts_doc {
        let ts_edits: Vec<tree_sitter::InputEdit> = edits
            .into_iter()
            .map(|e| tree_sitter::InputEdit {
                start_byte: e.start_byte,
                old_end_byte: e.old_end_byte,
                new_end_byte: e.new_end_byte,
                start_position: tree_sitter::Point {
                    row: e.start_point.row,
                    column: e.start_point.col_byte,
                },
                old_end_position: tree_sitter::Point {
                    row: e.old_end_point.row,
                    column: e.old_end_point.col_byte,
                },
                new_end_position: tree_sitter::Point {
                    row: e.new_end_point.row,
                    column: e.new_end_point.col_byte,
                },
            })
            .collect();
        let rope = doc.rope();
        let ok = ts_registry.reparse_incremental(ts, &ts_edits, |byte_idx| {
            if byte_idx >= rope.len_bytes() {
                &[]
            } else {
                let (chunk, chunk_start, _, _) = rope.chunk_at_byte(byte_idx);
                &chunk.as_bytes()[byte_idx - chunk_start..]
            }
        });
        if !ok {
            *ts_doc = ts_registry.parse_document_with(language_id, |byte_idx| {
                if byte_idx >= rope.len_bytes() {
                    &[]
                } else {
                    let (chunk, chunk_start, _, _) = rope.chunk_at_byte(byte_idx);
                    &chunk.as_bytes()[byte_idx - chunk_start..]
                }
            });
        }
    }
}

fn agent_error(detail: String) -> ValCodeError {
    ValCodeError::AgentError { detail }
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn local_mtime_ns(path: &str) -> Option<u64> {
    let modified = fs::metadata(path).ok()?.modified().ok()?;
    let since_epoch = modified.duration_since(UNIX_EPOCH).ok()?;
    Some(since_epoch.as_nanos() as u64)
}

fn file_changed(path: &str) -> ValCodeError {
    ValCodeError::FileChanged {
        detail: t!("'{0}' cambió en el disco", path),
    }
}

/// Escribe en un archivo temporal del mismo directorio y lo renombra encima del destino: un
/// cierre a mitad de la escritura deja intacto el archivo anterior en vez de truncado.
///
/// Si el directorio no admite archivos nuevos pero el destino sí es escribible, escribe directo.
fn write_file_safely(target: &Path, bytes: &[u8]) -> std::io::Result<()> {
    // Renombrar encima de un enlace simbólico lo reemplazaría: se escribe en el archivo real.
    let real = fs::canonicalize(target).unwrap_or_else(|_| target.to_path_buf());
    let (Some(parent), Some(name)) = (real.parent(), real.file_name()) else {
        return fs::write(&real, bytes);
    };
    let seq = SAVE_TMP_COUNTER.fetch_add(1, Ordering::Relaxed);
    let tmp = parent.join(format!(
        ".{}.valcode.tmp.{}.{seq}",
        name.to_string_lossy(),
        std::process::id()
    ));
    let mut file = match fs::OpenOptions::new().write(true).create_new(true).open(&tmp) {
        Ok(file) => file,
        Err(_) => return fs::write(&real, bytes),
    };
    let written = file
        .write_all(bytes)
        .and_then(|()| file.sync_all())
        .and_then(|()| {
            if let Ok(meta) = fs::metadata(&real) {
                // En /sdcard (FUSE) los permisos son fijos y esto falla: no es un problema.
                let _ = fs::set_permissions(&tmp, meta.permissions());
            }
            fs::rename(&tmp, &real)
        });
    if written.is_err() {
        let _ = fs::remove_file(&tmp);
    }
    written
}

fn contributed_language(language: &ContributedLanguage) -> LanguageDefinition {
    LanguageDefinition {
        id: canonical_id(&language.id).to_owned(),
        name: language.name.clone().unwrap_or_else(|| language.id.clone()),
        tier: LanguageTier::Textmate,
        extensions: language.extensions.clone(),
        filenames: language.filenames.clone(),
        shebangs: Vec::new(),
        comment_line: language.configuration.as_ref().and_then(|c| c.line_comment.clone()).unwrap_or_default(),
        tab_size: 4,
        insert_spaces: true,
        lsp: None,
        dap: None,
        configuration: language.configuration.clone(),
    }
}

/// Dónde queda `path` cuando `from` (él mismo o una carpeta que lo contiene) pasa a ser `to`.
fn moved_path(path: &str, from: &str, to: &str) -> Option<String> {
    let rest = path.strip_prefix(from)?;
    (rest.is_empty() || rest.starts_with('/')).then(|| format!("{to}{rest}"))
}

/// Cambia el nombre de un documento abierto; con otra extensión puede ser otro lenguaje.
fn set_document_path(state: &mut EngineState, doc_id: u64, path: String) -> Result<&mut OpenDocumentEntry, ValCodeError> {
    let entry = state.docs.get_mut(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound {
        detail: doc_id.to_string(),
    })?;
    let text = entry.doc.full_text();
    let language = state.languages.detect(&path, text.lines().next());
    if language != entry.language_id {
        entry.ts_doc = state.ts_registry.parse_document(language, &text);
        entry.tm_cache = TextMateDocCache::default();
        entry.language_id = language.to_owned();
        entry.follow(&state.settings);
    }
    entry.title = Path::new(&path)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or(&path)
        .to_owned();
    entry.doc.set_file_path(Some(path));
    Ok(entry)
}

fn rebind_document_path(
    state: &mut EngineState,
    doc_id: u64,
    path: String,
    saved_revision: u64,
    is_remote: bool,
    disk_mtime_ns: Option<u64>,
) -> Result<DocumentMeta, ValCodeError> {
    let entry = set_document_path(state, doc_id, path)?;
    entry.is_remote = is_remote;
    entry.disk_mtime_ns = disk_mtime_ns;
    entry.doc.mark_saved_at(saved_revision);
    Ok(meta_from_entry(entry))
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
        tab_size: entry.indentation.tab_size.into(),
        insert_spaces: entry.indentation.insert_spaces,
        word_wrap: entry.look.word_wrap,
        minimap: entry.look.minimap,
        sticky_scroll: entry.look.sticky_scroll,
        has_preview: markdown_preview::is_previewable(&entry.language_id),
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

/// Una línea del documento con alguna fila a la vista.
struct VisibleLine {
    line: usize,
    rows: LineRows,
    /// Fila de la pantalla donde empieza la línea.
    first_row: u32,
    /// Cuáles de sus filas se ven.
    shown: Range<usize>,
    content_len: usize,
}

impl VisibleLine {
    fn row_bytes(&self, row: usize) -> Range<usize> {
        let end = self.rows.starts.get(row + 1).map_or(self.content_len, |next| next.byte);
        self.rows.starts[row].byte..end
    }
}

struct VisibleRows<'a> {
    layout: RowLayout<'a>,
    lines: Vec<VisibleLine>,
}

impl<'a> VisibleRows<'a> {
    fn new(layout: RowLayout<'a>, rope: &ropey::Rope, first_line: u32, shown_rows: Range<u32>) -> Self {
        let mut lines = Vec::new();
        for line in layout.visible_runs(first_line as usize..rope.len_lines()).flatten() {
            let first_row = layout.row_of_line(line);
            if first_row >= shown_rows.end {
                break;
            }
            let rows = layout.line_rows(line);
            let count = rows.starts.len() as u32;
            let slice = rope.line(line);
            lines.push(VisibleLine {
                line,
                rows,
                first_row,
                shown: shown_rows.start.saturating_sub(first_row) as usize
                    ..count.min(shown_rows.end - first_row) as usize,
                content_len: slice.char_to_byte(line_content_char_len(slice)),
            });
        }
        Self { layout, lines }
    }

    fn line(&self, line: usize) -> Option<&VisibleLine> {
        self.lines.binary_search_by_key(&line, |vl| vl.line).ok().map(|idx| &self.lines[idx])
    }

    /// Añade un rectángulo por cada fila a la vista que toque `bytes`.
    fn push_rects(&self, vl: &VisibleLine, bytes: Range<usize>, out: &mut Vec<CellRect>) {
        for row in vl.shown.clone() {
            let row_bytes = vl.row_bytes(row);
            if bytes.start >= row_bytes.end || bytes.end <= row_bytes.start {
                continue;
            }
            // Lo que pone la vista delante del primer carácter queda fuera, salvo que venga de la fila de antes.
            let start_cell = if bytes.start < row_bytes.start {
                self.layout.cell_at_byte(vl.line, &vl.rows, row, row_bytes.start)
            } else {
                self.layout.cell_of_text(vl.line, &vl.rows, row, bytes.start)
            };
            let end_cell = self.layout.cell_at_byte(vl.line, &vl.rows, row, bytes.end.min(row_bytes.end));
            out.push(CellRect { row: vl.first_row + row as u32, start_cell, end_cell: end_cell.max(start_cell) });
        }
    }

    /// Lo mismo para un tramo del documento, que puede abarcar varias líneas.
    fn push_range(&self, doc: &Document, bytes: Range<usize>, out: &mut Vec<CellRect>) {
        let (first_line, first_byte) = doc.byte_to_line_col(bytes.start);
        let (last_line, last_byte) = doc.byte_to_line_col(bytes.end);
        for vl in self.lines.iter().filter(|vl| (first_line..=last_line).contains(&vl.line)) {
            let start = if vl.line == first_line { first_byte } else { 0 };
            let end = if vl.line == last_line { last_byte } else { vl.content_len };
            if vl.line < last_line && start >= vl.content_len {
                // De esta línea solo entra el salto: se ve como una celda.
                out.extend(self.one_cell_at(vl, vl.content_len));
            } else {
                self.push_rects(vl, start..end, out);
            }
        }
    }

    fn one_cell_at(&self, vl: &VisibleLine, byte: usize) -> Option<CellRect> {
        let row = vl.rows.row_at_byte(byte);
        let cell = self.layout.cell_of_text(vl.line, &vl.rows, row, byte);
        vl.shown.contains(&row).then(|| CellRect {
            row: vl.first_row + row as u32,
            start_cell: cell,
            end_cell: cell + 1,
        })
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::minimap::tests::minimap_rows;
    use crate::overview::tests::whole_overview;
    use crate::settings_page::{SettingKindDto, SettingValueDto};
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

    struct LocalTerminal {
        engine: Arc<ValCodeEngine>,
        channel: u32,
        _home: tempfile::TempDir,
    }

    impl LocalTerminal {
        fn open(cwd: Option<&str>) -> Self {
            let home = tempdir().unwrap();
            let path = home.path().to_str().unwrap().to_owned();
            let engine = ValCodeEngine::new().unwrap();
            let opened = engine
                .terminal_open_local(path.clone(), path, cwd.map(str::to_owned), 80, 24)
                .expect("abre la shell del sistema");
            LocalTerminal { engine, channel: opened.channel_id, _home: home }
        }

        fn type_line(&self, text: &str) {
            self.engine.pty_write(self.channel, format!("{text}\r").into_bytes()).unwrap();
        }

        fn text(&self) -> String {
            let frame = self.engine.terminal_frame(self.channel, 0).unwrap();
            let line = |l: &TerminalLineDto| l.spans.iter().map(|s| s.text.as_str()).collect::<String>();
            frame.lines.iter().map(line).collect::<Vec<_>>().join("\n")
        }

        fn wait_until(&self, what: &str, done: impl Fn(&Self) -> bool) {
            let limit = std::time::Instant::now() + Duration::from_secs(10);
            while !done(self) {
                assert!(std::time::Instant::now() < limit, "no llegó: {what}\n{}", self.text());
                let seen = self.engine.pty_output_generation();
                self.engine.pty_wait_output(seen, 50);
            }
        }
    }

    pub(crate) fn frame_with_wrap(engine: &ValCodeEngine, doc_id: u64, first_row: u32, wrap_cols: u32) -> ViewportFrame {
        frame_with_find(engine, doc_id, first_row, wrap_cols, None)
    }

    fn find_query(text: &str) -> FindQueryDto {
        FindQueryDto { text: text.to_owned(), case_sensitive: false, whole_word: false, regex: false }
    }

    fn frame_with_find(
        engine: &ValCodeEngine,
        doc_id: u64,
        first_row: u32,
        wrap_cols: u32,
        find: Option<&str>,
    ) -> ViewportFrame {
        engine
            .get_viewport_frame(ViewportQuery {
                doc_id,
                first_row,
                visible_rows: 20,
                first_visual_col: 0,
                max_visual_cols: 80,
                wrap_cols,
                overview: Some(whole_overview(600)),
                find: find.map(find_query),
            })
            .unwrap()
    }

    #[test]
    fn folded_frame_skips_the_hidden_lines_and_keeps_their_colors_right() {
        let engine = ValCodeEngine::new().unwrap();
        // Uno con árbol sintáctico y otro con gramática TextMate: cada uno pinta por su camino.
        let rust = "fn a() {\n    uno();\n}\nfn b() {}\n";
        let ruby = "def a\n  uno\nend\ndef b; end\n";
        for (name, text) in [("a.rs", rust), ("a.rb", ruby)] {
            let doc = engine.open_scratch(name.to_owned(), text.to_owned(), None).unwrap().doc_id;
            let open = frame_with_wrap(&engine, doc, 0, 0);
            assert_eq!((open.lines[0].fold_state, open.lines[0].fold_marker_cell), (1, None), "{name}");
            engine.apply_action(doc, EditorAction::ToggleFold { line: 0 }).unwrap();
            let folded = frame_with_wrap(&engine, doc, 0, 0);
            let rows: Vec<_> = folded.lines.iter().map(|l| (l.row, l.line_number)).collect();
            assert_eq!(rows, [(0, 0), (1, 2), (2, 3), (3, 4)], "{name}");
            assert_eq!((folded.total_lines, folded.total_rows), (5, 4), "{name}");
            let header = &folded.lines[0];
            assert_eq!((header.fold_state, header.fold_marker_cell), (2, Some(header.text.len() as u32)), "{name}");
            assert_eq!(folded.lines[2].text, open.lines[3].text, "{name}");
            let colors = |l: &RenderedLine| {
                l.spans.iter().map(|s| (s.start_col_utf16, s.end_col_utf16, s.fg_argb)).collect::<Vec<_>>()
            };
            assert_eq!(colors(&folded.lines[2]), colors(&open.lines[3]), "{name}");
            assert_eq!(minimap_rows(&folded).len(), 4);

            engine.apply_action(doc, EditorAction::UnfoldAll).unwrap();
            assert_eq!(frame_with_wrap(&engine, doc, 0, 0).total_rows, 5, "{name}");
        }
    }

    #[test]
    fn wrapped_frame_splits_lines_into_rows() {
        let engine = ValCodeEngine::new().unwrap();
        let text = "    let suma = primero + segundo;\n\nfn fin() {}\n";
        let doc = engine.open_scratch("a.rs".to_owned(), text.to_owned(), None).unwrap().doc_id;
        let frame = frame_with_wrap(&engine, doc, 0, 20);
        let rows: Vec<_> = frame
            .lines
            .iter()
            .map(|l| (l.row, l.line_number, l.is_continuation, l.text_cell, l.origin_cell, l.text.as_str()))
            .collect();
        assert_eq!(
            rows,
            [
                (0, 0, false, 0, 0, "    let suma = "),
                (1, 0, true, 4, -11, "primero + "),
                (2, 0, true, 4, -21, "segundo;"),
                (3, 1, false, 0, 0, ""),
                (4, 2, false, 0, 0, "fn fin() {}"),
                (5, 3, false, 0, 0, ""),
            ],
        );
        assert_eq!((frame.total_lines, frame.total_rows), (4, 6));
        assert_eq!((frame.lines[4].fold_state, frame.lines[1].indent_guides_cols.as_slice()), (0, &[0u16][..]));

        // Los colores de cada fila son los mismos que sin ajuste, corridos a su sitio.
        let whole = &frame_with_wrap(&engine, doc, 0, 0).lines[0];
        let color_at = |spans: &[StyledSpan], col: u32| {
            spans.iter().find(|s| (s.start_col_utf16..s.end_col_utf16).contains(&col)).map(|s| s.fg_argb)
        };
        for (row, start, len) in [(0, 0, 15), (1, 15, 10), (2, 25, 8)] {
            for col in 0..len {
                assert_eq!(color_at(&frame.lines[row].spans, col), color_at(&whole.spans, start + col));
            }
        }

        // A partir de la segunda fila de una línea, solo lo que se ve.
        let scrolled = frame_with_wrap(&engine, doc, 2, 20);
        assert_eq!((scrolled.lines[0].row, scrolled.lines[0].text.as_str()), (2, "segundo;"));
        assert_eq!(scrolled.lines[0].start_col_utf16, 25);
        assert_eq!(scrolled.lines[1].line_number, 1);
    }

    #[test]
    fn frame_measures_its_widest_line_in_columns() {
        let engine = ValCodeEngine::new().unwrap();
        for (text, cols) in [("", 0), ("uno\ncuatro\n", 6), ("\t\tuno\ncuatro", 11), ("漢字\nab", 4)] {
            let doc = engine.open_scratch("a.txt".to_owned(), text.to_owned(), None).unwrap().doc_id;
            assert_eq!(frame_with_wrap(&engine, doc, 0, 0).max_line_cols, cols, "{text:?}");
        }
    }

    #[test]
    fn wrapped_frame_places_cursor_selection_and_matches_by_cell() {
        let engine = ValCodeEngine::new().unwrap();
        let text = "\tuno dos tres cuatro\n\nfin (a)";
        let doc = engine.open_scratch("a.txt".to_owned(), text.to_owned(), None).unwrap().doc_id;
        let rect = |row, start_cell, end_cell| CellRect { row, start_cell, end_cell };
        engine
            .apply_action(
                doc,
                EditorAction::SetSelectionRange {
                    anchor_line: 0,
                    anchor_col_utf16: 5,
                    active_line: 2,
                    active_col_utf16: 3,
                },
            )
            .unwrap();
        // Filas: «→uno dos |tres |cuatro», vacía, «fin (a)».
        let frame = frame_with_find(&engine, doc, 0, 12, Some("s tres c"));
        assert_eq!(
            frame.selections,
            [rect(0, 8, 12), rect(1, 4, 9), rect(2, 4, 10), rect(3, 0, 1), rect(4, 0, 3)],
        );
        assert_eq!(highlighted(&frame), [rect(0, 10, 12), rect(1, 4, 9), rect(2, 4, 5)]);
        assert_eq!((frame.primary_row, frame.primary_cell, frame.primary_line), (4, 3, 2));
        let ends = frame.primary_selection.unwrap();
        assert_eq!(ends.start, SelectionEnd { line: 0, col_utf16: 5, row: 0, cell: 8 });
        assert_eq!(ends.end, SelectionEnd { line: 2, col_utf16: 3, row: 4, cell: 3 });
        // Sin ajuste, el tabulador también cuenta sus celdas.
        assert_eq!(frame_with_wrap(&engine, doc, 0, 0).selections, [rect(0, 8, 23), rect(1, 0, 1), rect(2, 0, 3)]);

        engine.jump_to_location(doc, 2, 4).unwrap();
        assert_eq!(frame_with_wrap(&engine, doc, 0, 12).matching_brackets, [rect(4, 4, 5), rect(4, 6, 7)]);

        let position = |line, visual_col, col_utf16| TextPosition { line, visual_col, col_utf16 };
        assert_eq!(engine.text_position_at(doc, 1, 6, 12).unwrap(), position(0, 14, 11));
        assert_eq!(engine.text_position_at(doc, 1, 99, 12).unwrap(), position(0, 16, 13));
        assert_eq!(engine.text_position_at(doc, 0, 2, 0).unwrap(), position(0, 2, 0));
        assert_eq!(engine.row_of_position(doc, 0, 14, 12).unwrap(), 2);
        assert_eq!(engine.row_of_position(doc, 2, 0, 12).unwrap(), 4);
        assert_eq!(engine.row_of_position(doc, 99, 99, 0).unwrap(), 2);
    }

    fn highlighted(frame: &ViewportFrame) -> Vec<CellRect> {
        frame.highlights.iter().map(|it| it.rect.clone()).collect()
    }

    #[test]
    fn frame_highlights_and_counts_what_is_being_searched() {
        let engine = ValCodeEngine::new().unwrap();
        let text = "uno\n".repeat(500);
        let doc = engine.open_scratch("a.txt".to_owned(), text, None).unwrap().doc_id;
        let rect = |row, start_cell, end_cell| CellRect { row, start_cell, end_cell };
        let status = |current, total| FindStatusDto { current, total, invalid: false };

        assert_eq!(engine.find_in_document(doc, find_query("NO"), FindMove::Next).unwrap(), status(1, 500));
        assert_eq!(engine.find_in_document(doc, find_query("NO"), FindMove::Previous).unwrap(), status(500, 500));
        let frame = frame_with_find(&engine, doc, 480, 0, Some("no"));
        assert_eq!((frame.primary_line, frame.find_status), (499, status(500, 500)));
        assert_eq!((frame.highlights.len(), &highlighted(&frame)[0]), (20, &rect(480, 1, 3)));

        // Al escribir, la cuenta y el resaltado siguen al texto sin volver a pedir la búsqueda.
        engine.jump_to_location(doc, 0, 0).unwrap();
        let insert = EditorAction::InsertText { text: "no ".to_owned(), timestamp_ms: 1 };
        engine.apply_action(doc, insert).unwrap();
        let frame = frame_with_find(&engine, doc, 0, 0, Some("no"));
        assert_eq!((frame.find_status, &highlighted(&frame)[1]), (status(0, 501), &rect(0, 4, 6)));
        assert!(frame_with_wrap(&engine, doc, 0, 0).highlights.is_empty());

        // Una coincidencia de varias líneas se resalta en todas.
        let query = FindQueryDto { regex: true, ..find_query("^uno\\nuno$") };
        engine.jump_to_location(doc, 1, 0).unwrap();
        engine.find_in_document(doc, query.clone(), FindMove::Nearest).unwrap();
        assert_eq!(frame_with_wrap(&engine, doc, 0, 0).selections, [rect(1, 0, 3), rect(2, 0, 3)]);
        assert_eq!(engine.replace_in_document(doc, query, "x".to_owned(), true, 2).unwrap(), 249);
    }

    #[test]
    fn huge_single_line_wraps_without_sending_it_whole() {
        let engine = ValCodeEngine::new().unwrap();
        let text = "{\"clave\": [1, 2, 3]}, ".repeat(20_000);
        let doc = engine.open_scratch("a.json".to_owned(), text, None).unwrap().doc_id;
        let rows = frame_with_wrap(&engine, doc, 0, 40).total_rows;
        let frame = frame_with_wrap(&engine, doc, rows / 2, 40);
        assert!(rows > 10_000);
        assert_eq!((frame.lines.len(), frame.lines[0].row), (20, rows / 2));
        assert!(frame.lines.iter().all(|l| l.text.trim_end().len() <= 40 && l.is_continuation));
    }

    #[test]
    fn local_shell_runs_commands_without_termux() {
        let project = tempdir().unwrap();
        let term = LocalTerminal::open(project.path().to_str());
        term.type_line("echo \"suma: $((40 + 2)) ñ🦀\"; pwd; echo $HOME");
        let cwd = project.path().to_str().unwrap().to_owned();
        let home = term._home.path().to_str().unwrap().to_owned();
        term.wait_until("salida", |t| {
            let text = t.text();
            text.contains("suma: 42 ñ🦀") && text.contains(&cwd) && text.contains(&home)
        });
        assert!(term._home.path().join(".mkshrc").is_file());

        term.type_line("exit 3");
        term.wait_until("cierre", |t| t.engine.terminal_poll(t.channel).closed);
        assert_eq!(term.engine.terminal_poll(term.channel).exit_code, Some(3));
        assert!(term.text().contains("suma: 42"), "lo escrito sigue a la vista");
    }

    #[test]
    fn local_shell_interrupts_the_running_program_and_resizes() {
        let term = LocalTerminal::open(Some("/carpeta/que/no/existe"));
        term.type_line("sleep 60; echo termino=$?");
        std::thread::sleep(Duration::from_millis(300));
        term.engine.pty_write(term.channel, vec![0x03]).unwrap();
        term.engine.pty_resize(term.channel, 101, 33).unwrap();
        term.type_line("stty size");
        term.wait_until("tamaño nuevo", |t| t.text().contains("33 101"));
        assert!(!term.engine.terminal_poll(term.channel).closed);
    }

    #[test]
    fn closing_a_local_terminal_ends_its_programs() {
        let term = LocalTerminal::open(None);
        term.type_line("echo pid=$$; sleep 77");
        let pid = std::cell::Cell::new(0i32);
        term.wait_until("pid", |t| {
            let text = t.text();
            let found = text.lines().find_map(|l| l.split_once("pid=")?.1.trim().parse().ok());
            found.map(|p| pid.set(p)).is_some()
        });
        term.engine.pty_close(term.channel);
        let limit = std::time::Instant::now() + Duration::from_secs(8);
        while unsafe { libc::kill(pid.get(), 0) } == 0 {
            assert!(std::time::Instant::now() < limit, "la shell sigue viva");
            std::thread::sleep(Duration::from_millis(50));
        }
        assert!(term.engine.terminal_frame(term.channel, 0).is_err());
        assert!(term.engine.terminal_poll(term.channel).closed);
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
                first_row: 0,
                visible_rows: 10,
                first_visual_col: 0,
                max_visual_cols: 120,
                wrap_cols: 0,
                overview: Some(whole_overview(600)),
                find: None,
            })
            .unwrap();
        assert!(!frame.lines[0].spans.is_empty());
        assert_eq!(frame.lines[0].fold_state, 1);
        assert!(!minimap_rows(&frame).is_empty());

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
                first_row: 0,
                visible_rows: 10,
                first_visual_col: 0,
                max_visual_cols: 120,
                wrap_cols: 0,
                overview: None,
                find: None,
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
                first_row: 0,
                visible_rows: 10,
                first_visual_col: 0,
                max_visual_cols: 120,
                wrap_cols: 0,
                overview: None,
                find: None,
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
        let root = dir.path().to_string_lossy().into_owned();
        assert!(engine.quick_open_search("mainrs".to_owned(), 10).is_empty());
        assert_eq!(engine.quick_open_load(root.clone(), false).unwrap(), 2);
        let matches = engine.quick_open_search("mainrs".to_owned(), 10);
        assert_eq!(matches.len(), 1);
        assert_eq!(matches[0].relative_path, "src/main.rs");
        assert_eq!(matches[0].full_path, format!("{root}/src/main.rs"));
        assert_eq!(engine.quick_open_search(String::new(), 10).len(), 2);

        let meta = engine
            .open_file(dir.path().join("src/main.rs").to_string_lossy().into_owned())
            .unwrap();
        assert_eq!(engine.find_in_document(meta.doc_id, find_query("fn"), FindMove::Nearest).unwrap().total, 2);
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
        assert_eq!(summary.themes, vec!["Nord Mini"]);
        let tokens = engine.set_theme("Nord Mini".to_owned()).unwrap();
        assert_eq!(tokens.editor_bg, 0xFF2E_3440);
    }

    #[test]
    fn grammars_color_new_languages_even_in_files_already_open() {
        let dir = tempdir().unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let open = |name: &str, text: &str| engine.open_scratch(name.to_owned(), text.to_owned(), None).unwrap();
        let script = open("x.ps1", &"Write-Host \"hola\" # nota\n".repeat(6000));
        assert_eq!(script.language_id, "powershell");
        let shown = |doc_id, first_row| {
            let frame = frame_with_wrap(&engine, doc_id, first_row, 0);
            let colors: Vec<_> = frame.lines[0].spans.iter().map(|s| (s.end_col_utf16, s.fg_argb)).collect();
            (colors, frame.is_highlight_pending)
        };
        // El final se ve con colores enseguida, aunque falte recorrer lo de arriba.
        let (start, _) = shown(script.doc_id, 0);
        assert!(start.len() >= 3);
        let mut frames = vec![shown(script.doc_id, 5990)];
        while frames.last().unwrap().1 {
            frames.push(shown(script.doc_id, 5990));
        }
        assert!(frames.len() > 1 && frames.iter().all(|(spans, _)| *spans == start));

        let demo = open("a.demo", "uno 12");
        assert_eq!((demo.language_id.as_str(), shown(demo.doc_id, 0).0.len()), ("plaintext", 0));
        let vsix = dir.path().join("demo.vsix");
        let mut zip = ZipWriter::new(fs::File::create(&vsix).unwrap());
        zip.start_file("extension/package.json", SimpleFileOptions::default()).unwrap();
        zip.write_all(
            br#"{ "name": "demo", "contributes": {
                "languages": [{ "id": "demo", "extensions": [".demo"] }],
                "grammars": [{ "language": "demo", "scopeName": "source.demo", "path": "./demo.json" }] } }"#,
        )
        .unwrap();
        zip.start_file("extension/demo.json", SimpleFileOptions::default()).unwrap();
        zip.write_all(br#"{ "scopeName": "source.demo", "patterns": [{ "match": "\\d+", "name": "constant.numeric" }] }"#).unwrap();
        zip.finish().unwrap();
        let storage = dir.path().join("imported").to_string_lossy().into_owned();
        let imported = engine.import_vsix_file(vsix.to_string_lossy().into_owned(), storage.clone()).unwrap();
        assert_eq!(engine.get_document_meta(demo.doc_id).unwrap().language_id, "demo");
        assert_eq!(shown(demo.doc_id, 0).0.len(), 2);
        engine.uninstall_extension(storage, imported.slug).unwrap();
        assert_eq!(engine.get_document_meta(demo.doc_id).unwrap().language_id, "plaintext");
    }

    #[test]
    fn typing_follows_the_language_and_brackets_are_colored_by_level() {
        let engine = ValCodeEngine::new().unwrap();
        let type_keys = |name: &str, keys: &str| {
            let doc = engine.open_scratch(name.to_owned(), String::new(), None).unwrap().doc_id;
            for key in keys.chars() {
                engine.apply_action(doc, EditorAction::TypeText { text: key.to_string(), timestamp_ms: 1 }).unwrap();
                frame_with_wrap(&engine, doc, 0, 0);
            }
            doc
        };
        let text = |doc| document_text(&engine, doc);
        assert_eq!(text(type_keys("a.rs", "fn a() {\nb(\"x\");")), "fn a() {\n    b(\"x\");\n}");
        assert_eq!(text(type_keys("a.lua", "if a then\nb = 'x'\nend")), "if a then\n    b = 'x'\nend");
        assert_eq!(text(type_keys("a.py", "def f(x):\nreturn f\"{x}\"")), "def f(x):\n    return f\"{x}\"");
        assert_eq!(text(type_keys("a.html", "<p>\n")), "<p>\n    ");
        assert_eq!(text(type_keys("b.html", "<div class=\"a\">\n<p>b")), "<div class=\"a\">\n    <p>b");
        assert_eq!(text(type_keys("a.txt", "don't (a")), "don't (a)");

        // Un nivel, un color, también a través de las líneas; en un texto o comentario, ninguno.
        let [gold, orchid, blue, red] = [0xFFFF_D700, 0xFFDA_70D6, 0xFF17_9FFF, 0xCCFF_1212];
        let colors = |name: &str, source: &str, line: usize| -> Vec<(String, u32)> {
            let doc = engine.open_scratch(name.to_owned(), source.to_owned(), None).unwrap().doc_id;
            let row = &frame_with_wrap(&engine, doc, 0, 0).lines[line];
            let part = |s: &StyledSpan| row.text[s.start_col_utf16 as usize..s.end_col_utf16 as usize].to_owned();
            row.spans.iter().map(|s| (part(s), s.fg_argb)).filter(|(_, color)| [gold, orchid, blue, red].contains(color)).collect()
        };
        let own = |list: &[(&str, u32)]| list.iter().map(|(text, color)| ((*text).to_owned(), *color)).collect::<Vec<_>>();
        let nested = own(&[("(", orchid), ("[", blue), ("]", blue), (")", orchid)]);
        assert_eq!(colors("b.rs", "fn a() {\n  b([\"(\"]) // (\n}", 1), nested);
        assert_eq!(colors("b.lua", "a = {\n  b([')']) -- (\n}", 1), nested);
        assert_eq!(colors("b.swift", "a {\n}}", 1), own(&[("}", gold), ("}", red)]));
        assert_eq!(colors("b.txt", "(a)", 0), []);

        let css = type_keys("a.css", "a { }");
        engine.apply_action(css, EditorAction::ToggleComment { timestamp_ms: 1 }).unwrap();
        assert_eq!(text(css), "/* a { } */");
        engine.apply_action(css, EditorAction::ToggleBlockComment { timestamp_ms: 1 }).unwrap();
        assert_eq!(text(css), "a { }");
    }

    #[test]
    fn renaming_moves_open_documents_without_losing_their_changes() {
        let dir = tempdir().unwrap();
        let at = |rel: &str| dir.path().join(rel).to_string_lossy().into_owned();
        fs::create_dir_all(dir.path().join("src")).unwrap();
        fs::write(at("src/a.txt"), "fn alpha() {}\n").unwrap();
        fs::write(at("src2.txt"), "otro\n").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let doc_id = engine.open_file(at("src/a.txt")).unwrap().doc_id;
        engine.open_file(at("src2.txt")).unwrap();
        engine.toggle_breakpoint(at("src/a.txt"), 0);
        let insert = EditorAction::InsertText { text: "// mio\n".to_owned(), timestamp_ms: 100 };
        engine.apply_action(doc_id, insert).unwrap();

        let moved = engine.rename_path(at("src/a.txt"), at("src/a.rs")).unwrap();
        assert_eq!(moved.len(), 1);
        assert_eq!((moved[0].title.as_str(), moved[0].language_id.as_str()), ("a.rs", "rust"));
        assert!(moved[0].is_dirty);

        // Con la carpeta va lo de dentro, pero no lo que solo empieza igual.
        let moved = engine.rename_path(at("src"), at("lib")).unwrap();
        assert_eq!(moved.iter().map(|m| m.path.clone()).collect::<Vec<_>>(), [Some(at("lib/a.rs"))]);
        assert_eq!(engine.list_all_breakpoints()[0].path, at("lib/a.rs"));

        assert!(!engine.save_document(doc_id).unwrap().is_dirty);
        assert_eq!(fs::read_to_string(at("lib/a.rs")).unwrap(), "// mio\nfn alpha() {}\n");
        assert!(!dir.path().join("src").exists(), "guardar no recrea el nombre viejo");
        engine.apply_action(doc_id, EditorAction::Undo).unwrap();
        assert!(engine.get_document_meta(doc_id).unwrap().is_dirty, "se puede deshacer lo de antes");
    }

    #[test]
    fn saving_replaces_the_file_atomically_and_leaves_no_temporaries() {
        let dir = tempdir().unwrap();
        let file = dir.path().join("script.sh");
        fs::write(&file, "echo uno\n").unwrap();
        let link = dir.path().join("enlace.sh");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            fs::set_permissions(&file, fs::Permissions::from_mode(0o755)).unwrap();
            std::os::unix::fs::symlink(&file, &link).unwrap();
        }

        let engine = ValCodeEngine::new().unwrap();
        let meta = engine.open_file(link.to_string_lossy().into_owned()).unwrap();
        engine
            .apply_action(
                meta.doc_id,
                EditorAction::InsertText { text: "# ñ\n".to_owned(), timestamp_ms: 1 },
            )
            .unwrap();
        assert!(!engine.save_document(meta.doc_id).unwrap().is_dirty);

        assert_eq!(fs::read_to_string(&file).unwrap(), "# ñ\necho uno\n");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(&file).unwrap().permissions().mode();
            assert_eq!(mode & 0o777, 0o755, "conserva los permisos de ejecución");
            assert!(fs::symlink_metadata(&link).unwrap().file_type().is_symlink());
        }
        assert_eq!(fs::read_dir(dir.path()).unwrap().count(), 2);
    }

    #[test]
    fn unsaved_changes_survive_a_restart_through_backups() {
        let dir = tempdir().unwrap();
        let file = dir.path().join("notas.py");
        fs::write(&file, "x = 1\n").unwrap();
        let path = file.to_string_lossy().into_owned();
        let backup = dir.path().join("copia.bak").to_string_lossy().into_owned();

        let engine = ValCodeEngine::new().unwrap();
        let meta = engine.open_file(path.clone()).unwrap();
        engine
            .apply_action(
                meta.doc_id,
                EditorAction::InsertText { text: "y = 2\n".to_owned(), timestamp_ms: 1 },
            )
            .unwrap();
        let info = engine.backup_document(meta.doc_id, backup.clone()).unwrap();
        assert!(!info.is_remote);
        assert!(engine.get_document_meta(meta.doc_id).unwrap().is_dirty);
        assert_eq!(fs::read_to_string(&file).unwrap(), "x = 1\n");

        // Otro proceso: motor nuevo, mismo disco.
        let engine = ValCodeEngine::new().unwrap();
        let restored = engine
            .restore_document("notas.py".to_owned(), Some(path), backup, None, false, None)
            .unwrap();
        assert!(restored.is_dirty);
        assert_eq!(restored.language_id, "python");
        assert!(!engine.save_document(restored.doc_id).unwrap().is_dirty);
        assert_eq!(fs::read_to_string(&file).unwrap(), "y = 2\nx = 1\n");
    }

    #[test]
    fn restored_termux_documents_never_fall_back_to_local_writes() {
        let dir = tempdir().unwrap();
        let backup = dir.path().join("copia.bak");
        fs::write(&backup, "contenido sin guardar").unwrap();
        let remote = dir.path().join("remoto.txt");

        let engine = ValCodeEngine::new().unwrap();
        let meta = engine
            .restore_document(
                "remoto.txt".to_owned(),
                Some(remote.to_string_lossy().into_owned()),
                backup.to_string_lossy().into_owned(),
                None,
                true,
                Some(7),
            )
            .unwrap();
        assert!(matches!(
            engine.save_document(meta.doc_id),
            Err(ValCodeError::AgentError { .. })
        ));
        assert!(!remote.exists());
        assert!(engine.get_document_meta(meta.doc_id).unwrap().is_dirty);
    }

    fn type_text(engine: &ValCodeEngine, doc_id: u64, text: &str) {
        engine
            .apply_action(doc_id, EditorAction::InsertText { text: text.to_owned(), timestamp_ms: 1 })
            .unwrap();
    }

    fn document_text(engine: &ValCodeEngine, doc_id: u64) -> String {
        engine.state.lock().unwrap().docs[&doc_id].doc.full_text()
    }

    /// Escribe como lo haría otro programa; la pausa asegura una fecha distinta.
    fn write_outside(path: &Path, text: &str) {
        std::thread::sleep(Duration::from_millis(20));
        fs::write(path, text).unwrap();
    }

    #[test]
    fn saving_never_overwrites_a_file_changed_by_someone_else() {
        let dir = tempdir().unwrap();
        let file = dir.path().join("nota.txt");
        fs::write(&file, "original\n").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_file(file.to_string_lossy().into_owned()).unwrap().doc_id;

        type_text(&engine, doc, "mío ");
        write_outside(&file, "de otro\n");
        assert!(matches!(engine.save_document(doc), Err(ValCodeError::FileChanged { .. })));
        assert_eq!(fs::read_to_string(&file).unwrap(), "de otro\n");

        // Comprobar tampoco decide por el usuario, ni olvida el conflicto.
        for _ in 0..2 {
            let refreshed = engine.refresh_document(doc, false).unwrap();
            assert_eq!(refreshed.outcome, RefreshOutcome::Conflict);
            assert!(refreshed.meta.is_dirty);
        }
        assert_eq!(document_text(&engine, doc), "mío original\n");
        assert!(engine.save_document(doc).is_err());

        // Quedarse con lo del editor.
        assert!(!engine.overwrite_document(doc).unwrap().is_dirty);
        assert_eq!(fs::read_to_string(&file).unwrap(), "mío original\n");
        type_text(&engine, doc, "y ");
        engine.save_document(doc).expect("tras decidir, se guarda con normalidad");

        // Quedarse con lo del disco; deshacer recupera lo que se había escrito.
        type_text(&engine, doc, "sin guardar ");
        write_outside(&file, "de otro otra vez\n");
        let refreshed = engine.refresh_document(doc, true).unwrap();
        assert_eq!(refreshed.outcome, RefreshOutcome::Reloaded);
        assert!(!refreshed.meta.is_dirty);
        assert_eq!(document_text(&engine, doc), "de otro otra vez\n");
        engine.apply_action(doc, EditorAction::Undo).unwrap();
        assert!(document_text(&engine, doc).contains("sin guardar"));
    }

    #[test]
    fn documents_without_changes_follow_their_file() {
        let dir = tempdir().unwrap();
        let file = dir.path().join("main.rs");
        fs::write(&file, "fn a() {}\nfn b() {}\n").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_file(file.to_string_lossy().into_owned()).unwrap().doc_id;
        let outcome = |discard| engine.refresh_document(doc, discard).unwrap().outcome;
        assert_eq!(outcome(false), RefreshOutcome::Unchanged);

        write_outside(&file, "// nuevo\nfn a() {}\nfn b() {}\nfn c() {}\n");
        assert_eq!(outcome(false), RefreshOutcome::Reloaded);
        assert!(!engine.get_document_meta(doc).unwrap().is_dirty);
        assert_eq!(engine.document_outline(doc).items.len(), 3, "la sintaxis también se actualiza");
        assert_eq!(outcome(false), RefreshOutcome::Unchanged);

        // Solo cambia la fecha (`touch`): ni recarga ni conflicto al guardar.
        type_text(&engine, doc, "x");
        engine.save_document(doc).unwrap();
        let text = document_text(&engine, doc);
        write_outside(&file, &text);
        assert_eq!(outcome(false), RefreshOutcome::Unchanged);
        type_text(&engine, doc, "y");
        engine.save_document(doc).unwrap();

        // Borrado: sigue abierto y guardar lo vuelve a crear.
        fs::remove_file(&file).unwrap();
        assert_eq!(outcome(false), RefreshOutcome::Unchanged);
        engine.save_document(doc).unwrap();
        assert!(file.is_file());

        // Contenido que no se puede mostrar: el documento queda como estaba.
        let text = document_text(&engine, doc);
        std::thread::sleep(Duration::from_millis(20));
        fs::write(&file, [0xff, 0xfe, 0x00]).unwrap();
        assert!(engine.refresh_document(doc, false).is_err());
        assert_eq!(document_text(&engine, doc), text);
    }

    /// Un agente de verdad, como el de Termux, en otro hilo.
    fn connect_agent(engine: &ValCodeEngine) {
        let key_hex = engine.termux_generate_session_hex().unwrap();
        let key = decode_hex(&key_hex).unwrap();
        let (port_tx, port_rx) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            let runtime = tokio::runtime::Runtime::new().unwrap();
            runtime.block_on(async move {
                let listener = termux_agent::server::bind_loopback_sync(0).unwrap();
                port_tx.send(listener.local_addr().unwrap().port()).unwrap();
                let _ = termux_agent::server::serve_listener(listener, key, None, None).await;
            });
        });
        engine.termux_connect_agent(port_rx.recv().unwrap(), key_hex).unwrap();
    }

    #[test]
    fn the_theme_can_follow_the_system() {
        let dir = tempdir().unwrap();
        let file = dir.path().join("settings.json");
        let written = || fs::read_to_string(&file).unwrap_or_default();
        let engine = ValCodeEngine::new().unwrap();
        let shown = |settings: &EditorSettingsDto| (settings.color_theme.clone(), engine.state.lock().unwrap().active_theme.name.clone());
        let both = |name: &str| (name.to_owned(), name.to_owned());
        engine.load_settings(Some(file.to_string_lossy().into_owned()), None, false);
        assert!(engine.set_system_dark(false).is_none(), "si no se pide, el sistema no pinta nada");

        let turn = |key: &str, value| engine.change_setting(key.to_owned(), Some(value), false).unwrap();
        let settings = turn("window.autoDetectColorScheme", SettingValueDto::Toggle { on: true });
        assert_eq!((shown(&settings), settings.system_is_dark), (both("Light Modern"), Some(false)));
        // El que se elige es el de ese modo.
        let settings = engine.update_settings(EditorSettingsDto { color_theme: "Quiet Light".into(), ..settings }).unwrap();
        assert_eq!(shown(&settings), both("Quiet Light"));
        assert!(written().contains("\"workbench.preferredLightColorTheme\": \"Quiet Light\"") && !written().contains("workbench.colorTheme"));
        let settings = engine.set_system_dark(true).unwrap();
        assert_eq!((shown(&settings), settings.system_is_dark), (both("Dark Modern"), Some(true)));
        assert!(engine.set_system_dark(true).is_none());

        // Con uno que ya no está instalado, el de fábrica, y lo escrito no se toca.
        let settings = turn("workbench.preferredDarkColorTheme", SettingValueDto::Text { value: "Otro".into() });
        assert_eq!(shown(&settings), both("Dark Modern"));
        engine.update_settings(EditorSettingsDto { font_size: 20, ..settings }).unwrap();
        assert!(written().contains("\"Otro\"") && written().contains("20"));
        let settings = turn("window.autoDetectColorScheme", SettingValueDto::Toggle { on: false });
        assert_eq!((shown(&settings), settings.system_is_dark), (both("Dark Modern"), None));
    }

    #[test]
    fn a_termux_project_has_its_own_settings() {
        let dir = tempdir().unwrap();
        let root = dir.path().join("proyecto");
        let user = dir.path().join("settings.json");
        let workspace = root.join(".vscode/settings.json");
        fs::create_dir_all(workspace.parent().unwrap()).unwrap();
        fs::write(&user, "{ \"editor.tabSize\": 3 }").unwrap();
        fs::write(&workspace, "{\n    \"editor.fontSize\": 20,\n    \"files.exclude\": { \"**/*.pyc\": true }\n}\n").unwrap();
        fs::write(root.join("a.py"), "hola").unwrap();
        fs::write(root.join("a.pyc"), "hola").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let load = || {
            let path = |path: &Path| Some(path.to_string_lossy().into_owned());
            engine.load_settings(path(&user), path(&root), true)
        };
        assert_eq!((load().font_size, load().tab_size), (14, 3), "sin agente no se alcanza el del proyecto");
        connect_agent(&engine);
        assert_eq!((load().font_size, load().tab_size), (20, 3));

        let listed = engine.termux_list_directory(root.to_string_lossy().into_owned(), true).unwrap();
        assert_eq!(listed.iter().map(|entry| entry.name.as_str()).collect::<Vec<_>>(), [".vscode", "a.py"]);
        assert_eq!(engine.quick_open_load(root.to_string_lossy().into_owned(), true).unwrap(), 2);
        let found = engine.workspace_search(root.to_string_lossy().into_owned(), "hola".into(), false, 10, true).unwrap();
        assert_eq!(found.iter().map(|file| file.relative_path.as_str()).collect::<Vec<_>>(), ["a.py"]);

        // Un botón de la interfaz cambia el archivo que decide, y la configuración, el que se elija.
        let settings = engine.update_settings(EditorSettingsDto { font_size: 18, ..load() }).unwrap();
        assert_eq!(settings.font_size, 18);
        let two = Some(SettingValueDto::Number { value: 2.0 });
        assert_eq!(engine.change_setting("editor.tabSize".into(), two, true).unwrap().tab_size, 2);
        let written = fs::read_to_string(&workspace).unwrap();
        assert!(written.contains("\"editor.fontSize\": 18,\n") && written.contains("\"editor.tabSize\": 2\n"), "{written}");
        assert_eq!(fs::read_to_string(&user).unwrap(), "{ \"editor.tabSize\": 3 }");

        let created = engine.create_workspace_settings().unwrap();
        assert_eq!((created.as_str(), fs::read_to_string(&workspace).unwrap()), (&*workspace.to_string_lossy(), written));
        fs::remove_file(&workspace).unwrap();
        engine.create_workspace_settings().unwrap();
        assert_eq!(fs::read_to_string(&workspace).unwrap(), "{\n}\n");
        engine.refresh_settings();

        // Lo que cambia la terminal se nota al volver a mirar.
        assert!(engine.refresh_settings().is_none());
        fs::write(&workspace, "{ \"editor.fontSize\": 11 }").unwrap();
        assert_eq!(engine.refresh_settings().unwrap().font_size, 11);
        // Sin agente vale lo último que se supo, y no se puede escribir.
        engine.termux_disconnect_agent(false);
        assert!(engine.refresh_settings().is_none());
        assert_eq!(load().font_size, 11);
        assert!(engine.update_settings(EditorSettingsDto { font_size: 30, ..load() }).is_err());
        assert_eq!(engine.update_settings(EditorSettingsDto { tab_size: 5, ..load() }).unwrap().tab_size, 5);
    }

    #[test]
    fn each_language_has_its_settings() {
        let dir = tempdir().unwrap();
        let settings = dir.path().join("settings.json");
        fs::write(&settings, "{ \"[python]\": { \"editor.tabSize\": 2, \"editor.minimap.enabled\": false }, \"[makefile]\": { \"editor.tabSize\": 8 } }").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        engine.load_settings(Some(settings.to_string_lossy().into_owned()), None, false);
        let open = |name: &str| engine.open_scratch(name.to_owned(), String::new(), None).unwrap();
        let python = open("a.py");
        assert_eq!((python.tab_size, python.minimap, python.sticky_scroll, python.word_wrap), (2, false, true, false));
        let make = open("Makefile");
        assert_eq!((make.tab_size, make.insert_spaces, make.minimap), (8, false, true));
        assert!(open("LEEME.md").word_wrap, "como en VS Code");
        engine.apply_action(make.doc_id, EditorAction::InsertText { text: "a\n\tñ𝄞".to_owned(), timestamp_ms: 1 }).unwrap();
        assert_eq!(engine.cursor_position(make.doc_id), Some(TextPosition { line: 1, visual_col: 10, col_utf16: 4 }));

        // Al cambiar de lenguaje vale lo del nuevo, salvo lo elegido a mano en ese archivo.
        engine.apply_action(python.doc_id, EditorAction::ToggleWordWrap).unwrap();
        let now = engine.set_document_language(python.doc_id, "go".to_owned()).unwrap();
        assert_eq!((now.tab_size, now.insert_spaces, now.minimap, now.word_wrap), (4, false, true, true));
        fs::write(&settings, "{ \"[go]\": { \"editor.insertSpaces\": true, \"editor.wordWrap\": \"off\" } }").unwrap();
        engine.refresh_settings().unwrap();
        let now = engine.get_document_meta(python.doc_id).unwrap();
        assert_eq!((now.insert_spaces, now.word_wrap), (true, true));
    }

    #[test]
    fn the_explorer_hides_what_the_settings_say() {
        let dir = tempdir().unwrap();
        let root = dir.path().to_string_lossy().into_owned();
        for name in [".git/config", "dist/a.js", "src/dist/b.js", "src/uno.ts", "src/uno.js", "src/dos.js"] {
            let path = dir.path().join(name);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, "x").unwrap();
        }
        let engine = ValCodeEngine::new().unwrap();
        let names = |folder: &str| {
            let listed = engine.list_directory(format!("{root}{folder}"), true).unwrap();
            listed.into_iter().map(|entry| entry.name).collect::<Vec<_>>()
        };
        engine.load_settings(None, Some(root.clone()), false);
        assert_eq!(names(""), ["dist", "src"]);
        let pattern = "{ \"dist\": true, \"**/.git\": false, \"**/*.js\": { \"when\": \"$(basename).ts\" } }";
        engine.change_setting("files.exclude".into(), Some(SettingValueDto::Json { text: pattern.into() }), true).unwrap();
        assert_eq!(names(""), [".git", ".vscode", "src"]);
        assert_eq!(names("/src"), ["dist", "dos.js", "uno.ts"]);
    }

    #[test]
    fn termux_files_are_protected_and_listed_through_the_agent() {
        let dir = tempdir().unwrap();
        let root = dir.path().to_string_lossy().into_owned();
        let file = dir.path().join("src/app.py");
        fs::create_dir_all(file.parent().unwrap()).unwrap();
        fs::create_dir_all(dir.path().join(".git")).unwrap();
        fs::write(dir.path().join(".git/config"), "").unwrap();
        fs::write(dir.path().join(".gitignore"), "build/\n").unwrap();
        fs::create_dir_all(dir.path().join("build")).unwrap();
        fs::write(dir.path().join("build/salida.py"), "").unwrap();
        fs::write(&file, "a = 1\n").unwrap();

        let engine = ValCodeEngine::new().unwrap();
        connect_agent(&engine);

        assert_eq!(engine.quick_open_load(root.clone(), true).unwrap(), 2, ".gitignore y src/app.py");
        let found = engine.quick_open_search("app".to_owned(), 10);
        assert_eq!(found[0].full_path, file.to_string_lossy());

        let doc = engine.termux_open_file(found[0].full_path.clone()).unwrap().doc_id;
        let outcome = |discard| engine.refresh_document(doc, discard).unwrap().outcome;
        assert_eq!(outcome(false), RefreshOutcome::Unchanged);
        write_outside(&file, "a = 2\n");
        assert_eq!(outcome(false), RefreshOutcome::Reloaded);
        assert_eq!(document_text(&engine, doc), "a = 2\n");

        type_text(&engine, doc, "# mío\n");
        write_outside(&file, "a = 3\n");
        assert!(matches!(engine.save_document(doc), Err(ValCodeError::FileChanged { .. })));
        assert_eq!(outcome(false), RefreshOutcome::Conflict);
        engine.overwrite_document(doc).unwrap();
        assert_eq!(fs::read_to_string(&file).unwrap(), document_text(&engine, doc));

        fs::remove_file(&file).unwrap();
        assert_eq!(outcome(false), RefreshOutcome::Unchanged);
        engine.save_document(doc).unwrap();
        assert!(file.is_file());
    }

    #[test]
    fn save_as_names_untitled_documents_and_detects_their_language() {
        let dir = tempdir().unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let meta = engine
            .open_scratch("Untitled-1".to_owned(), String::new(), None)
            .unwrap();
        engine
            .apply_action(
                meta.doc_id,
                EditorAction::InsertText { text: "print(1)\n".to_owned(), timestamp_ms: 1 },
            )
            .unwrap();
        assert!(engine.save_document(meta.doc_id).is_err());

        let target = dir.path().join("nuevo/app.py").to_string_lossy().into_owned();
        let saved = engine.save_document_as(meta.doc_id, target.clone()).unwrap();
        assert_eq!(saved.title, "app.py");
        assert_eq!(saved.language_id, "python");
        assert!(!saved.is_dirty);
        assert_eq!(fs::read_to_string(target).unwrap(), "print(1)\n");
    }

    #[test]
    fn phase3_language_switch_jump_and_local_workspace_search_work() {
        let dir = tempdir().unwrap();
        let src_dir = dir.path().join("pkg");
        fs::create_dir_all(&src_dir).unwrap();
        let py_file = src_dir.join("notes.txt");
        fs::write(&py_file, "line 0\ndef greet():\n    return 'hola'\n").unwrap();

        let engine = ValCodeEngine::new().unwrap();
        let langs = engine.list_languages();
        assert!(langs
            .iter()
            .any(|l| l.id == "rust" && l.termux_install.is_some()));

        let meta = engine
            .open_file(py_file.to_string_lossy().into_owned())
            .unwrap();
        assert_eq!(meta.language_id, "plaintext");

        let switched = engine
            .set_document_language(meta.doc_id, "python".to_owned())
            .unwrap();
        assert_eq!(switched.language_id, "python");

        engine.jump_to_location(meta.doc_id, 1, 4).unwrap();
        let frame = engine
            .get_viewport_frame(ViewportQuery {
                doc_id: meta.doc_id,
                first_row: 0,
                visible_rows: 10,
                first_visual_col: 0,
                max_visual_cols: 80,
                wrap_cols: 0,
                overview: None,
                find: None,
            })
            .unwrap();
        assert_eq!(frame.primary_line, 1);
        assert_eq!((frame.cursors[0].row, frame.cursors[0].cell), (1, 4));
        assert!(!frame.lines[1].spans.is_empty());

        let search_hits = engine
            .workspace_search(
                dir.path().to_string_lossy().into_owned(),
                "greet".to_owned(),
                true,
                20,
                false,
            )
            .unwrap();
        assert_eq!(search_hits.len(), 1);
        assert_eq!(search_hits[0].matches[0].line_number, 2);

        // Persistencia y desinstalación de extensión .vsix en almacenamiento
        let vsix_dir = dir.path().join("ext_store");
        let vsix_path = dir.path().join("drac.vsix");
        let mut zw = ZipWriter::new(fs::File::create(&vsix_path).unwrap());
        let opts = SimpleFileOptions::default();
        zw.start_file("extension/package.json", opts).unwrap();
        zw.write_all(br#"{"name":"drac-theme","displayName":"Drac Theme","version":"1.2.3","contributes":{"themes":[{"label":"Drac Dark","path":"./themes/drac.json"}]}}"#).unwrap();
        zw.start_file("extension/themes/drac.json", opts).unwrap();
        zw.write_all(br##"{"name":"Drac Dark","type":"dark","colors":{"editor.background":"#282A36","editor.foreground":"#F8F8F2"}}"##).unwrap();
        zw.finish().unwrap();

        engine
            .import_vsix_file(
                vsix_path.to_string_lossy().into_owned(),
                vsix_dir.to_string_lossy().into_owned(),
            )
            .unwrap();
        engine.set_theme("Drac Dark".to_owned()).unwrap();

        let fresh_engine = ValCodeEngine::new().unwrap();
        let loaded = fresh_engine.load_installed_extensions(vsix_dir.to_string_lossy().into_owned());
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].version, "1.2.3");
        assert!(fresh_engine.list_themes().contains(&"Drac Dark".to_owned()));

        let remaining = fresh_engine
            .uninstall_extension(vsix_dir.to_string_lossy().into_owned(), loaded[0].slug.clone())
            .unwrap();
        assert!(remaining.is_empty());
        assert!(!fresh_engine.list_themes().contains(&"Drac Dark".to_owned()));

        // Phase 4: breakpoints & DAP metadata
        assert!(langs.iter().any(|l| l.id == "python" && l.dap_command.as_deref() == Some("python3")));
        let bp_path = py_file.to_string_lossy().into_owned();
        let bps = engine.toggle_breakpoint(bp_path.clone(), 1);
        assert_eq!(bps, vec![1]);
        let bp_frame = engine
            .get_viewport_frame(ViewportQuery {
                doc_id: meta.doc_id,
                first_row: 0,
                visible_rows: 10,
                first_visual_col: 0,
                max_visual_cols: 80,
                wrap_cols: 0,
                overview: None,
                find: None,
            })
            .unwrap();
        assert!(bp_frame.lines[1].has_breakpoint);
        assert_eq!(bp_frame.debug_active_line, None);
        assert!(engine.toggle_breakpoint(bp_path, 1).is_empty());
        assert_eq!(engine.dap_snapshot().state, "idle");

        // Phase 4B: WASM sandbox execution, icon themes, and touch selection range
        assert!(engine.list_icon_themes().contains(&"vs-seti".to_owned()));
        let wasm_doc = engine
            .open_scratch("ws.txt".to_owned(), "hello   \nworld\t \n".to_owned(), None)
            .unwrap();
        let wasm_res = engine
            .run_wasm_plugin_on_document(
                wasm_doc.doc_id,
                "valcode.builtin.whitespace".to_owned(),
                "trim-trailing-whitespace".to_owned(),
            )
            .unwrap();
        assert!(wasm_res.changed);
        assert!(wasm_res.fuel_consumed > 0);
        engine
            .apply_action(
                wasm_doc.doc_id,
                EditorAction::SetSelectionRange {
                    anchor_line: 0,
                    anchor_col_utf16: 0,
                    active_line: 0,
                    active_col_utf16: 5,
                },
            )
            .unwrap();
        assert_eq!(engine.get_selected_text(wasm_doc.doc_id).unwrap(), "hello");

        // Phase 5: persistence, outline symbols, sticky scroll, matching brackets & cut line
        let settings_file = dir.path().join("global_settings.json");
        let mut loaded_cfg = engine.load_settings(
            Some(settings_file.to_string_lossy().into_owned()),
            None,
            false,
        );
        loaded_cfg.font_size = 16;
        engine.update_settings(loaded_cfg).unwrap();
        assert_eq!(fs::read_to_string(&settings_file).unwrap(), "{\n    \"editor.fontSize\": 16\n}\n");
        let theme = SettingValueDto::Text { value: "Light Modern".to_owned() };
        let changed = engine.change_setting("workbench.colorTheme".to_owned(), Some(theme.clone()), false).unwrap();
        assert_eq!((changed.color_theme.as_str(), changed.font_size), ("Light Modern", 16));
        let listed = engine.list_settings();
        let color = listed.iter().find(|s| s.key == "workbench.colorTheme").unwrap();
        assert_eq!((color.user_value.clone(), color.workspace_value.clone()), (Some(theme), None));
        assert!(matches!(&color.kind, SettingKindDto::Choice { options } if options.iter().any(|o| o.value == "Dark Modern")));
        let reloaded_engine = ValCodeEngine::new().unwrap();
        let reloaded_cfg = reloaded_engine.load_settings(
            Some(settings_file.to_string_lossy().into_owned()),
            None,
            false,
        );
        assert_eq!(reloaded_cfg.font_size, 16);

        let sym_doc = engine
            .open_scratch(
                "lib.rs".to_owned(),
                "struct Foo {\n    x: i32,\n}\n\nimpl Foo {\n    fn calc(&self) -> i32 {\n        let a = (1 + 2);\n        a\n    }\n}\n".to_owned(),
                Some("rust".to_owned()),
            )
            .unwrap();
        let symbols = engine.document_outline(sym_doc.doc_id).items;
        assert!(symbols.iter().any(|s| s.icon == "symbol-structure" && s.name == "Foo"));
        assert!(symbols.iter().any(|s| s.icon == "symbol-method" && s.name == "calc"));

        engine.jump_to_location(sym_doc.doc_id, 6, 16).unwrap(); // on '(' in (1 + 2)
        let sym_frame = engine
            .get_viewport_frame(ViewportQuery {
                doc_id: sym_doc.doc_id,
                first_row: 6,
                visible_rows: 10,
                first_visual_col: 0,
                max_visual_cols: 80,
                wrap_cols: 0,
                overview: None,
                find: None,
            })
            .unwrap();
        assert!(!sym_frame.sticky_lines.is_empty());
        assert_eq!(sym_frame.sticky_lines[0].line_number, 4);
        // La línea fija lleva los mismos colores que en su sitio.
        let header_in_place = engine
            .get_viewport_frame(ViewportQuery { doc_id: sym_doc.doc_id, first_row: 0, visible_rows: 10, first_visual_col: 0, max_visual_cols: 80, wrap_cols: 0, overview: None, find: None })
            .unwrap();
        assert!(!sym_frame.sticky_lines[0].spans.is_empty());
        assert_eq!(format!("{:?}", sym_frame.sticky_lines[0].spans), format!("{:?}", header_in_place.lines[4].spans));
        assert_eq!(
            sym_frame.matching_brackets,
            [CellRect { row: 6, start_cell: 16, end_cell: 17 }, CellRect { row: 6, start_cell: 22, end_cell: 23 }],
        );

        let cut = engine.cut_selection_or_line(sym_doc.doc_id, 500).unwrap();
        assert!(cut.contains("(1 + 2)"));
    }
}
