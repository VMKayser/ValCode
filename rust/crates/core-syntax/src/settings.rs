//! Configuración compatible con VS Code: valores de fábrica < `settings.json` del usuario <
//! `.vscode/settings.json` del proyecto.

use core_l10n::t_later;
use serde::Serialize;
use serde_json::{json, Map, Value};

use crate::icons::DEFAULT_ICON_THEME;

/// Lo escrito en un `settings.json`, también lo que ValCode no conoce.
pub type SettingsLayer = Map<String, Value>;

#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct EditorSettings {
    #[serde(rename = "workbench.colorTheme")]
    pub color_theme: String,
    #[serde(rename = "window.autoDetectColorScheme")]
    pub follows_system: bool,
    #[serde(rename = "workbench.preferredDarkColorTheme")]
    pub dark_theme: String,
    #[serde(rename = "workbench.preferredLightColorTheme")]
    pub light_theme: String,
    #[serde(rename = "workbench.iconTheme")]
    pub icon_theme: String,
    #[serde(rename = "editor.fontSize")]
    pub font_size: u32,
    #[serde(rename = "editor.tabSize")]
    pub tab_size: u32,
    #[serde(rename = "editor.insertSpaces")]
    pub insert_spaces: bool,
    #[serde(rename = "editor.detectIndentation")]
    pub detect_indentation: bool,
    #[serde(rename = "editor.wordWrap")]
    pub word_wrap: String,
    #[serde(rename = "editor.minimap.enabled")]
    pub minimap_enabled: bool,
    #[serde(rename = "editor.stickyScroll.enabled")]
    pub sticky_scroll_enabled: bool,
    #[serde(rename = "editor.selectionHighlight")]
    pub selection_highlight: bool,
    #[serde(rename = "editor.occurrencesHighlight")]
    pub occurrences_highlight: String,
    #[serde(rename = "editor.bracketPairColorization.enabled")]
    pub bracket_pair_colorization: bool,
    #[serde(rename = "editor.autoClosingBrackets")]
    pub auto_closing_brackets: String,
    #[serde(rename = "editor.autoClosingQuotes")]
    pub auto_closing_quotes: String,
    #[serde(rename = "editor.autoSurround")]
    pub auto_surround: String,
    #[serde(rename = "editor.autoIndent")]
    pub auto_indent: String,
    #[serde(rename = "editor.formatOnSave")]
    pub format_on_save: bool,
    #[serde(rename = "editor.parameterHints.enabled")]
    pub parameter_hints: bool,
    #[serde(rename = "editor.codeLens")]
    pub code_lens: bool,
    #[serde(rename = "editor.inlayHints.enabled")]
    pub inlay_hints: String,
    /// `true`, `false` o `configuredByTheme`.
    #[serde(rename = "editor.semanticHighlighting.enabled")]
    pub semantic_highlighting: String,
    #[serde(rename = "editor.colorDecorators")]
    pub color_decorators: bool,
    #[serde(rename = "editor.defaultColorDecorators")]
    pub default_color_decorators: String,
    #[serde(rename = "editor.quickSuggestions")]
    pub quick_suggestions: bool,
    #[serde(rename = "editor.suggestOnTriggerCharacters")]
    pub suggest_on_trigger_characters: bool,
    #[serde(rename = "editor.acceptSuggestionOnEnter")]
    pub accept_suggestion_on_enter: String,
    #[serde(rename = "editor.tabCompletion")]
    pub tab_completion: String,
    #[serde(rename = "editor.wordBasedSuggestions")]
    pub word_based_suggestions: String,
    #[serde(rename = "editor.snippetSuggestions")]
    pub snippet_suggestions: String,
    #[serde(rename = "editor.suggest.snippetsPreventQuickSuggestions")]
    pub snippets_prevent_suggestions: bool,
    #[serde(rename = "files.autoSave")]
    pub auto_save: String,
    /// Lo que no se enseña: cada glob con `true`, `false` o `{ "when": … }`.
    #[serde(rename = "files.exclude")]
    pub files_exclude: SettingsLayer,
    /// Lo que además no se busca.
    #[serde(rename = "search.exclude")]
    pub search_exclude: SettingsLayer,
    #[serde(rename = "valcode.inputMode")]
    pub input_mode: String,
    /// Sugerencias y autocorrección del teclado en pantalla dentro del editor.
    #[serde(rename = "valcode.keyboardSuggestions")]
    pub keyboard_suggestions: bool,
    /// «auto» o el código de un idioma de la interfaz.
    #[serde(rename = "valcode.displayLanguage")]
    pub display_language: String,
}

impl Default for EditorSettings {
    fn default() -> Self {
        Self {
            color_theme: default_theme(true).to_owned(),
            follows_system: false,
            dark_theme: default_theme(true).to_owned(),
            light_theme: default_theme(false).to_owned(),
            icon_theme: DEFAULT_ICON_THEME.to_owned(),
            font_size: 14,
            tab_size: 4,
            insert_spaces: true,
            detect_indentation: true,
            word_wrap: "off".to_owned(),
            minimap_enabled: true,
            sticky_scroll_enabled: true,
            selection_highlight: true,
            occurrences_highlight: "singleFile".to_owned(),
            bracket_pair_colorization: true,
            auto_closing_brackets: "languageDefined".to_owned(),
            auto_closing_quotes: "languageDefined".to_owned(),
            auto_surround: "languageDefined".to_owned(),
            auto_indent: "full".to_owned(),
            format_on_save: false,
            parameter_hints: true,
            code_lens: true,
            inlay_hints: "on".to_owned(),
            semantic_highlighting: "configuredByTheme".to_owned(),
            color_decorators: true,
            default_color_decorators: "auto".to_owned(),
            quick_suggestions: true,
            suggest_on_trigger_characters: true,
            accept_suggestion_on_enter: "on".to_owned(),
            tab_completion: "off".to_owned(),
            word_based_suggestions: "matchingDocuments".to_owned(),
            snippet_suggestions: "inline".to_owned(),
            snippets_prevent_suggestions: false,
            auto_save: "afterDelay".to_owned(),
            files_exclude: excluded(&["**/.git", "**/.svn", "**/.hg", "**/.DS_Store", "**/Thumbs.db"]),
            search_exclude: excluded(&["**/node_modules", "**/bower_components", "**/*.code-search"]),
            input_mode: "auto".to_owned(),
            keyboard_suggestions: false,
            display_language: "auto".to_owned(),
        }
    }
}

fn excluded(globs: &[&str]) -> SettingsLayer {
    globs.iter().map(|glob| ((*glob).to_owned(), json!(true))).collect()
}

const FONT_SIZE: (u32, u32) = (8, 36);
const TAB_SIZE: (u32, u32) = (1, 16);

impl EditorSettings {
    /// Junta las capas, de la que menos manda a la que más. Un valor que no sirve no estropea los
    /// demás: queda el de la capa de abajo.
    pub fn from_layers(layers: &[&SettingsLayer]) -> Self {
        let mut merged = Self::default();
        for layer in layers {
            let text = |key: &str, into: &mut String| {
                if let Some(v) = layer.get(key).and_then(Value::as_str) {
                    *into = v.to_owned();
                }
            };
            let toggle = |key: &str, into: &mut bool| {
                if let Some(v) = layer.get(key).and_then(Value::as_bool) {
                    *into = v;
                }
            };
            let number = |key: &str, (min, max): (u32, u32), into: &mut u32| {
                if let Some(v) = layer.get(key).and_then(Value::as_f64) {
                    *into = v.round().clamp(f64::from(min), f64::from(max)) as u32;
                }
            };
            // Cada archivo añade los suyos y puede quitar los de abajo con `false`.
            let patterns = |key: &str, into: &mut SettingsLayer| {
                if let Some(v) = layer.get(key).and_then(Value::as_object) {
                    into.extend(v.clone());
                }
            };
            text("workbench.colorTheme", &mut merged.color_theme);
            toggle("window.autoDetectColorScheme", &mut merged.follows_system);
            text("workbench.preferredDarkColorTheme", &mut merged.dark_theme);
            text("workbench.preferredLightColorTheme", &mut merged.light_theme);
            text("workbench.iconTheme", &mut merged.icon_theme);
            number("editor.fontSize", FONT_SIZE, &mut merged.font_size);
            number("editor.tabSize", TAB_SIZE, &mut merged.tab_size);
            toggle("editor.insertSpaces", &mut merged.insert_spaces);
            toggle("editor.detectIndentation", &mut merged.detect_indentation);
            text("editor.wordWrap", &mut merged.word_wrap);
            toggle("editor.minimap.enabled", &mut merged.minimap_enabled);
            toggle("editor.stickyScroll.enabled", &mut merged.sticky_scroll_enabled);
            toggle("editor.selectionHighlight", &mut merged.selection_highlight);
            text("editor.occurrencesHighlight", &mut merged.occurrences_highlight);
            // Antes era un sí o no.
            if let Some(is_on) = layer.get("editor.occurrencesHighlight").and_then(Value::as_bool) {
                merged.occurrences_highlight = if is_on { "singleFile" } else { "off" }.to_owned();
            }
            toggle("editor.bracketPairColorization.enabled", &mut merged.bracket_pair_colorization);
            text("editor.autoClosingBrackets", &mut merged.auto_closing_brackets);
            text("editor.autoClosingQuotes", &mut merged.auto_closing_quotes);
            text("editor.autoSurround", &mut merged.auto_surround);
            text("editor.autoIndent", &mut merged.auto_indent);
            toggle("editor.formatOnSave", &mut merged.format_on_save);
            toggle("editor.parameterHints.enabled", &mut merged.parameter_hints);
            toggle("editor.codeLens", &mut merged.code_lens);
            text("editor.semanticHighlighting.enabled", &mut merged.semantic_highlighting);
            if let Some(is_on) = layer.get("editor.semanticHighlighting.enabled").and_then(Value::as_bool) {
                merged.semantic_highlighting = is_on.to_string();
            }
            toggle("editor.colorDecorators", &mut merged.color_decorators);
            text("editor.defaultColorDecorators", &mut merged.default_color_decorators);
            text("editor.inlayHints.enabled", &mut merged.inlay_hints);
            // Las que en VS Code cambian mientras se mantienen Ctrl+Alt: aquí se quedan como sin pulsarlas.
            for (written, meant) in [("onUnlessPressed", "on"), ("offUnlessPressed", "off")] {
                if merged.inlay_hints == written {
                    merged.inlay_hints = meant.to_owned();
                }
            }
            toggle("editor.quickSuggestions", &mut merged.quick_suggestions);
            // La forma larga distingue el código de los textos y comentarios; solo se usa la del código.
            if let Some(code) = layer.get("editor.quickSuggestions").and_then(|v| v.get("other")) {
                merged.quick_suggestions = code.as_bool().unwrap_or(code != "off");
            }
            toggle("editor.suggestOnTriggerCharacters", &mut merged.suggest_on_trigger_characters);
            text("editor.acceptSuggestionOnEnter", &mut merged.accept_suggestion_on_enter);
            text("editor.tabCompletion", &mut merged.tab_completion);
            text("editor.wordBasedSuggestions", &mut merged.word_based_suggestions);
            text("editor.snippetSuggestions", &mut merged.snippet_suggestions);
            toggle("editor.suggest.snippetsPreventQuickSuggestions", &mut merged.snippets_prevent_suggestions);
            text("files.autoSave", &mut merged.auto_save);
            patterns("files.exclude", &mut merged.files_exclude);
            patterns("search.exclude", &mut merged.search_exclude);
            text("valcode.inputMode", &mut merged.input_mode);
            toggle("valcode.keyboardSuggestions", &mut merged.keyboard_suggestions);
            text("valcode.displayLanguage", &mut merged.display_language);
        }
        // El primer tema de iconos de ValCode, el mismo dibujo para todo, dejó su sitio a Seti.
        if merged.icon_theme == "codicons-default" {
            merged.icon_theme = DEFAULT_ICON_THEME.to_owned();
        }
        merged
    }

    /// El tema que toca: el elegido, o el del modo en que esté el sistema si hay que seguirlo.
    pub fn theme(&self, is_system_dark: bool) -> &str {
        match (self.follows_system, is_system_dark) {
            (false, _) => &self.color_theme,
            (true, true) => &self.dark_theme,
            (true, false) => &self.light_theme,
        }
    }

    /// Cambia el que da [`Self::theme`].
    pub fn choose_theme(&mut self, name: String, is_system_dark: bool) {
        *match (self.follows_system, is_system_dark) {
            (false, _) => &mut self.color_theme,
            (true, true) => &mut self.dark_theme,
            (true, false) => &mut self.light_theme,
        } = name;
    }

    /// Cada clave con su valor, como en `settings.json`.
    pub fn to_layer(&self) -> SettingsLayer {
        match serde_json::to_value(self) {
            Ok(Value::Object(map)) => map,
            _ => SettingsLayer::new(),
        }
    }

    /// Lo que hay que escribir para pasar de `old` a `self`.
    pub fn changes_from(&self, old: &Self) -> Vec<(String, Value)> {
        let old = old.to_layer();
        self.to_layer().into_iter().filter(|(key, value)| old.get(key) != Some(value)).collect()
    }
}

/// El tema de fábrica de cada modo.
pub const fn default_theme(is_dark: bool) -> &'static str {
    if is_dark { "Dark Modern" } else { "Light Modern" }
}

pub enum SettingKind {
    Toggle,
    Number { min: u32, max: u32 },
    /// Valor y qué significa.
    Choice(&'static [(&'static str, &'static str)]),
    /// Globs con `true`, `false` o `{ "when": … }`.
    Patterns,
    ColorTheme,
    IconTheme,
}

impl SettingKind {
    /// Entre varias opciones, `true` y `false` se escriben sin comillas.
    pub fn as_written(&self, value: Value) -> Value {
        match (self, value.as_str()) {
            (Self::Choice(_), Some("true")) => true.into(),
            (Self::Choice(_), Some("false")) => false.into(),
            _ => value,
        }
    }

    /// Lo contrario de [`Self::as_written`].
    pub fn as_chosen(&self, value: &Value) -> Value {
        match (self, value) {
            (Self::Choice(_), Value::Bool(is_on)) => is_on.to_string().into(),
            _ => value.clone(),
        }
    }
}

/// Un ajuste tal como se presenta en la pestaña de configuración.
pub struct SettingDef {
    pub key: &'static str,
    pub group: &'static str,
    pub description: &'static str,
    pub kind: SettingKind,
}

const fn def(group: &'static str, key: &'static str, kind: SettingKind, description: &'static str) -> SettingDef {
    SettingDef { key, group, description, kind }
}

const TEXT_EDITOR: &str = t_later!("Editor de texto");
const WORKBENCH: &str = t_later!("Área de trabajo##grupo");
const SEARCH: &str = t_later!("Buscar##vista");
const VALCODE: &str = "ValCode";

const AUTO_CLOSING: &[(&str, &str)] = &[
    ("always", t_later!("Siempre.")),
    ("languageDefined", t_later!("Usa las reglas de cada lenguaje para decidir cuándo cerrar.")),
    ("beforeWhitespace", t_later!("Solo cuando el cursor está a la izquierda de un espacio en blanco.")),
    ("never", t_later!("Nunca.")),
];

/// Todo lo que ValCode entiende de `settings.json`, en el orden en que se muestra.
pub const SETTINGS: &[SettingDef] = &[
    def(TEXT_EDITOR, "files.autoSave", SettingKind::Choice(&[
        ("off", t_later!("Un editor con cambios nunca se guarda automáticamente.")),
        ("afterDelay", t_later!("Un editor con cambios se guarda solo un segundo después de dejar de escribir.")),
    ]), t_later!("Controla el guardado automático de los editores que tienen cambios sin guardar.")),
    def(TEXT_EDITOR, "files.exclude", SettingKind::Patterns,
        t_later!("Configura los patrones de los archivos y carpetas que no se enseñan en el explorador ni se buscan. Con «false» se vuelve a enseñar uno de los que ya vienen.")),
    def(TEXT_EDITOR, "editor.fontSize", SettingKind::Number { min: FONT_SIZE.0, max: FONT_SIZE.1 },
        t_later!("Controla el tamaño de fuente del editor.")),
    def(TEXT_EDITOR, "editor.tabSize", SettingKind::Number { min: TAB_SIZE.0, max: TAB_SIZE.1 },
        t_later!("El número de espacios a los que equivale una tabulación.")),
    def(TEXT_EDITOR, "editor.insertSpaces", SettingKind::Toggle, t_later!("Insertar espacios al presionar «TAB».")),
    def(TEXT_EDITOR, "editor.detectIndentation", SettingKind::Toggle,
        t_later!("Controla si el tamaño y los espacios de la sangría se detectan al abrir un archivo, a partir de su contenido.")),
    def(TEXT_EDITOR, "editor.wordWrap", SettingKind::Choice(&[
        ("off", t_later!("Las líneas no se ajustarán nunca.")),
        ("on", t_later!("Las líneas se ajustarán al ancho de la ventanilla.")),
    ]), t_later!("Controla cómo deben ajustarse las líneas.")),
    def(TEXT_EDITOR, "editor.minimap.enabled", SettingKind::Toggle, t_later!("Controla si se muestra el minimapa.")),
    def(TEXT_EDITOR, "editor.stickyScroll.enabled", SettingKind::Toggle,
        t_later!("Muestra los ámbitos actuales anidados durante el desplazamiento en la parte superior del editor.")),
    def(TEXT_EDITOR, "editor.selectionHighlight", SettingKind::Toggle,
        t_later!("Controla si el editor debe destacar las coincidencias similares a la selección.")),
    def(TEXT_EDITOR, "editor.occurrencesHighlight", SettingKind::Choice(&[
        ("off", t_later!("No resalta las repeticiones.")),
        ("singleFile", t_later!("Resalta las repeticiones solo en el archivo actual.")),
    ]), t_later!("Controla si las repeticiones del nombre bajo el cursor deben resaltarse.")),
    def(TEXT_EDITOR, "editor.autoClosingBrackets", SettingKind::Choice(AUTO_CLOSING),
        t_later!("Controla si el editor debe cerrar automáticamente los corchetes después de que el usuario agregue un corchete de apertura.")),
    def(TEXT_EDITOR, "editor.autoClosingQuotes", SettingKind::Choice(AUTO_CLOSING),
        t_later!("Controla si el editor debe cerrar automáticamente las comillas después de que el usuario agregue una comilla de apertura.")),
    def(TEXT_EDITOR, "editor.autoSurround", SettingKind::Choice(&[
        ("languageDefined", t_later!("Usa las reglas de cada lenguaje para decidir qué rodea la selección.")),
        ("never", t_later!("Escribir reemplaza siempre la selección.")),
    ]), t_later!("Controla si el editor debe rodear automáticamente las selecciones al escribir comillas o corchetes.")),
    def(TEXT_EDITOR, "editor.autoIndent", SettingKind::Choice(&[
        ("full", t_later!("Mantiene el sangrado de la línea actual y sigue las reglas de cada lenguaje.")),
        ("keep", t_later!("Mantiene el sangrado de la línea actual.")),
    ]), t_later!("Controla si el editor debe ajustar automáticamente el sangrado al escribir, pegar o mover líneas.")),
    def(TEXT_EDITOR, "editor.formatOnSave", SettingKind::Toggle,
        t_later!("Dar formato a un archivo al guardarlo. Hace falta un servidor de lenguaje que sepa hacerlo, y no se aplica al guardado automático.")),
    def(TEXT_EDITOR, "editor.parameterHints.enabled", SettingKind::Toggle,
        t_later!("Habilita un elemento emergente que muestra documentación de los parámetros e información de los tipos mientras escribe.")),
    def(TEXT_EDITOR, "editor.codeLens", SettingKind::Toggle, t_later!("Controla si el editor muestra CodeLens.")),
    def(TEXT_EDITOR, "editor.semanticHighlighting.enabled", SettingKind::Choice(&[
        ("true", t_later!("El resaltado semántico está habilitado para todos los temas de color.")),
        ("false", t_later!("El resaltado semántico está deshabilitado para todos los temas de color.")),
        ("configuredByTheme", t_later!("Lo decide el tema de color.")),
    ]), t_later!("Controla si los nombres toman el color de lo que son, según el servidor de lenguaje.")),
    def(TEXT_EDITOR, "editor.colorDecorators", SettingKind::Toggle,
        t_later!("Controla si se ve una muestra delante de cada color escrito en el código.")),
    def(TEXT_EDITOR, "editor.defaultColorDecorators", SettingKind::Choice(&[
        ("auto", t_later!("Solo si no los da el lenguaje ni una extensión.")),
        ("always", t_later!("Siempre, también junto a los que den el lenguaje y las extensiones.")),
        ("never", t_later!("Nunca: solo los que den el lenguaje y las extensiones.")),
    ]), t_later!("Controla cuándo busca ValCode los colores por su cuenta.")),
    def(TEXT_EDITOR, "editor.inlayHints.enabled", SettingKind::Choice(&[
        ("on", t_later!("Las pistas dentro del código están habilitadas.")),
        ("off", t_later!("Las pistas dentro del código están deshabilitadas.")),
    ]), t_later!("Controla si se muestran dentro del código los tipos y los nombres de los parámetros que da cada lenguaje.")),
    def(TEXT_EDITOR, "editor.quickSuggestions", SettingKind::Toggle,
        t_later!("Controla si las sugerencias deben mostrarse automáticamente al escribir.")),
    def(TEXT_EDITOR, "editor.suggestOnTriggerCharacters", SettingKind::Toggle,
        t_later!("Controla si deben aparecer sugerencias de forma automática al escribir caracteres desencadenadores.")),
    def(TEXT_EDITOR, "editor.acceptSuggestionOnEnter", SettingKind::Choice(&[
        ("on", t_later!("Intro acepta la sugerencia elegida.")),
        ("smart", t_later!("Intro acepta la sugerencia solo si cambia el texto.")),
        ("off", t_later!("Intro inserta siempre una línea; las sugerencias se aceptan con «TAB».")),
    ]), t_later!("Controla si las sugerencias deben aceptarse con «Intro», además de «TAB».")),
    def(TEXT_EDITOR, "editor.tabCompletion", SettingKind::Choice(&[
        ("off", t_later!("Deshabilita la finalización con «TAB».")),
        ("onlySnippets", t_later!("«TAB» completa un snippet cuando su prefijo coincide.")),
    ]), t_later!("Habilita la finalización con «TAB».")),
    def(TEXT_EDITOR, "editor.wordBasedSuggestions", SettingKind::Choice(&[
        ("off", t_later!("No sugerir palabras.")),
        ("currentDocument", t_later!("Sugerir palabras solo del documento activo.")),
        ("matchingDocuments", t_later!("Sugerir palabras de todos los documentos abiertos del mismo idioma.")),
        ("allDocuments", t_later!("Sugerir palabras de todos los documentos abiertos.")),
    ]), t_later!("Controla si las finalizaciones se deben calcular en función de las palabras del documento y desde qué documentos se calculan.")),
    def(TEXT_EDITOR, "editor.snippetSuggestions", SettingKind::Choice(&[
        ("top", t_later!("Mostrar sugerencias de fragmentos de código por encima de otras sugerencias.")),
        ("bottom", t_later!("Mostrar sugerencias de fragmentos de código por debajo de otras sugerencias.")),
        ("inline", t_later!("Mostrar sugerencias de fragmentos de código con otras sugerencias.")),
        ("none", t_later!("No mostrar sugerencias de fragmentos de código.")),
    ]), t_later!("Controla si se muestran los fragmentos de código con otras sugerencias y cómo se ordenan.")),
    def(TEXT_EDITOR, "editor.suggest.snippetsPreventQuickSuggestions", SettingKind::Toggle,
        t_later!("Controla si un fragmento de código activo impide sugerencias rápidas.")),
    def(TEXT_EDITOR, "editor.bracketPairColorization.enabled", SettingKind::Toggle,
        t_later!("Controla si está habilitada o no la coloración de pares de corchetes.")),
    def(WORKBENCH, "workbench.colorTheme", SettingKind::ColorTheme,
        t_later!("Especifica el tema de color utilizado en el área de trabajo.")),
    def(WORKBENCH, "window.autoDetectColorScheme", SettingKind::Toggle,
        t_later!("Elige el tema de color según el modo del sistema: «workbench.preferredDarkColorTheme» si es oscuro y «workbench.preferredLightColorTheme» si es claro.")),
    def(WORKBENCH, "workbench.preferredDarkColorTheme", SettingKind::ColorTheme,
        t_later!("Especifica el tema de color cuando el sistema está en modo oscuro y «window.autoDetectColorScheme» está activado.")),
    def(WORKBENCH, "workbench.preferredLightColorTheme", SettingKind::ColorTheme,
        t_later!("Especifica el tema de color cuando el sistema está en modo claro y «window.autoDetectColorScheme» está activado.")),
    def(WORKBENCH, "workbench.iconTheme", SettingKind::IconTheme,
        t_later!("Especifica el tema de iconos de archivo utilizado en el área de trabajo.")),
    def(SEARCH, "search.exclude", SettingKind::Patterns,
        t_later!("Configura los patrones de los archivos y carpetas que no salen en las búsquedas ni en «Ir a archivo», además de los de «files.exclude».")),
    def(VALCODE, "valcode.displayLanguage", SettingKind::Choice(&[
        ("auto", t_later!("El del sistema, o inglés si ValCode aún no está en ese idioma.")),
        ("es", "Español."),
        ("en", "English."),
    ]), t_later!("El idioma en el que se muestra ValCode.")),
    def(VALCODE, "valcode.inputMode", SettingKind::Choice(&[
        ("auto", t_later!("Escritorio si hay un teclado físico conectado; si no, táctil.")),
        ("touch", t_later!("Botones y filas grandes, y una barra de teclas sobre el teclado en pantalla.")),
        ("desktop", t_later!("La densidad de VS Code en un ordenador.")),
    ]), t_later!("Controla si la interfaz se adapta al dedo o al teclado y el ratón.")),
    def(VALCODE, "valcode.keyboardSuggestions", SettingKind::Toggle,
        t_later!("Controla si el teclado en pantalla sugiere y corrige palabras dentro del editor.")),
];

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jsonc::parse_object;

    #[test]
    fn the_display_language_setting_offers_every_language_there_is() {
        let offered = SETTINGS.iter().find(|def| def.key == "valcode.displayLanguage").map(|def| match def.kind {
            SettingKind::Choice(options) => options.iter().map(|(value, _)| *value).collect::<Vec<_>>(),
            _ => Vec::new(),
        });
        let expected: Vec<_> = std::iter::once("auto").chain(core_l10n::NAMES.iter().map(|(id, _)| *id)).collect();
        assert_eq!(offered, Some(expected));
    }

    #[test]
    fn layers_merge_and_a_wrong_value_does_not_spoil_the_rest() {
        let user = parse_object(r#"{ "editor.fontSize": 15.6, "editor.tabSize": "dos", "editor.wordWrap": "on" }"#).unwrap();
        let workspace = parse_object(r#"{ "editor.wordWrap": "off", "editor.minimap.enabled": false }"#).unwrap();
        let merged = EditorSettings::from_layers(&[&user, &workspace]);
        assert_eq!((merged.font_size, merged.tab_size), (16, 4));
        assert_eq!((merged.word_wrap.as_str(), merged.minimap_enabled), ("off", false));
        let old = parse_object(r#"{ "workbench.iconTheme": "codicons-default", "editor.fontSize": 900 }"#).unwrap();
        let merged = EditorSettings::from_layers(&[&old]);
        assert_eq!((merged.icon_theme.as_str(), merged.font_size), (DEFAULT_ICON_THEME, FONT_SIZE.1));
    }

    #[test]
    fn each_file_adds_its_patterns_and_can_take_away_the_ones_below() {
        let user = parse_object(r#"{ "files.exclude": { "**/.git": false, "**/*.pyc": true } }"#).unwrap();
        let workspace = parse_object(r#"{ "files.exclude": { "**/*.pyc": false, "dist": true }, "search.exclude": 3 }"#).unwrap();
        let merged = EditorSettings::from_layers(&[&user, &workspace]);
        let hidden: Vec<&String> = merged.files_exclude.iter().filter(|(_, on)| **on == json!(true)).map(|(glob, _)| glob).collect();
        assert_eq!(hidden, ["**/.DS_Store", "**/.hg", "**/.svn", "**/Thumbs.db", "dist"]);
        assert_eq!(merged.search_exclude, EditorSettings::default().search_exclude);
    }

    #[test]
    fn the_catalogue_covers_every_setting() {
        let mut described: Vec<&str> = SETTINGS.iter().map(|d| d.key).collect();
        let defaults = EditorSettings::default().to_layer();
        let mut known: Vec<&str> = defaults.keys().map(String::as_str).collect();
        described.sort_unstable();
        known.sort_unstable();
        assert_eq!(described, known);
        for def in SETTINGS {
            if let SettingKind::Choice(options) = def.kind {
                assert!(options.iter().any(|(v, _)| defaults[def.key] == *v), "{}", def.key);
            }
        }
    }
}
