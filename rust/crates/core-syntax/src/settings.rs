//! Configuración compatible con VS Code: valores de fábrica < `settings.json` del usuario <
//! `.vscode/settings.json` del proyecto.

use serde::Serialize;
use serde_json::{json, Map, Value};

use crate::icons::DEFAULT_ICON_THEME;

/// Lo escrito en un `settings.json`, también lo que ValCode no conoce.
pub type SettingsLayer = Map<String, Value>;

#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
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
    #[serde(rename = "editor.detectIndentation")]
    pub detect_indentation: bool,
    #[serde(rename = "editor.wordWrap")]
    pub word_wrap: String,
    #[serde(rename = "editor.minimap.enabled")]
    pub minimap_enabled: bool,
    #[serde(rename = "editor.stickyScroll.enabled")]
    pub sticky_scroll_enabled: bool,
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
}

impl Default for EditorSettings {
    fn default() -> Self {
        Self {
            color_theme: "Dark Modern".to_owned(),
            icon_theme: DEFAULT_ICON_THEME.to_owned(),
            font_size: 14,
            tab_size: 4,
            insert_spaces: true,
            detect_indentation: true,
            word_wrap: "off".to_owned(),
            minimap_enabled: true,
            sticky_scroll_enabled: true,
            bracket_pair_colorization: true,
            auto_closing_brackets: "languageDefined".to_owned(),
            auto_closing_quotes: "languageDefined".to_owned(),
            auto_surround: "languageDefined".to_owned(),
            auto_indent: "full".to_owned(),
            format_on_save: false,
            parameter_hints: true,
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
            text("workbench.iconTheme", &mut merged.icon_theme);
            number("editor.fontSize", FONT_SIZE, &mut merged.font_size);
            number("editor.tabSize", TAB_SIZE, &mut merged.tab_size);
            toggle("editor.insertSpaces", &mut merged.insert_spaces);
            toggle("editor.detectIndentation", &mut merged.detect_indentation);
            text("editor.wordWrap", &mut merged.word_wrap);
            toggle("editor.minimap.enabled", &mut merged.minimap_enabled);
            toggle("editor.stickyScroll.enabled", &mut merged.sticky_scroll_enabled);
            toggle("editor.bracketPairColorization.enabled", &mut merged.bracket_pair_colorization);
            text("editor.autoClosingBrackets", &mut merged.auto_closing_brackets);
            text("editor.autoClosingQuotes", &mut merged.auto_closing_quotes);
            text("editor.autoSurround", &mut merged.auto_surround);
            text("editor.autoIndent", &mut merged.auto_indent);
            toggle("editor.formatOnSave", &mut merged.format_on_save);
            toggle("editor.parameterHints.enabled", &mut merged.parameter_hints);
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
        }
        // El primer tema de iconos de ValCode, el mismo dibujo para todo, dejó su sitio a Seti.
        if merged.icon_theme == "codicons-default" {
            merged.icon_theme = DEFAULT_ICON_THEME.to_owned();
        }
        merged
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

const TEXT_EDITOR: &str = "Editor de texto";
const WORKBENCH: &str = "Área de trabajo";
const SEARCH: &str = "Buscar";
const VALCODE: &str = "ValCode";

const AUTO_CLOSING: &[(&str, &str)] = &[
    ("always", "Siempre."),
    ("languageDefined", "Usa las reglas de cada lenguaje para decidir cuándo cerrar."),
    ("beforeWhitespace", "Solo cuando el cursor está a la izquierda de un espacio en blanco."),
    ("never", "Nunca."),
];

/// Todo lo que ValCode entiende de `settings.json`, en el orden en que se muestra.
pub const SETTINGS: &[SettingDef] = &[
    def(TEXT_EDITOR, "files.autoSave", SettingKind::Choice(&[
        ("off", "Un editor con cambios nunca se guarda automáticamente."),
        ("afterDelay", "Un editor con cambios se guarda solo un segundo después de dejar de escribir."),
    ]), "Controla el guardado automático de los editores que tienen cambios sin guardar."),
    def(TEXT_EDITOR, "files.exclude", SettingKind::Patterns,
        "Configura los patrones de los archivos y carpetas que no se enseñan en el explorador ni se buscan. Con «false» se vuelve a enseñar uno de los que ya vienen."),
    def(TEXT_EDITOR, "editor.fontSize", SettingKind::Number { min: FONT_SIZE.0, max: FONT_SIZE.1 },
        "Controla el tamaño de fuente del editor."),
    def(TEXT_EDITOR, "editor.tabSize", SettingKind::Number { min: TAB_SIZE.0, max: TAB_SIZE.1 },
        "El número de espacios a los que equivale una tabulación."),
    def(TEXT_EDITOR, "editor.insertSpaces", SettingKind::Toggle, "Insertar espacios al presionar «TAB»."),
    def(TEXT_EDITOR, "editor.detectIndentation", SettingKind::Toggle,
        "Controla si el tamaño y los espacios de la sangría se detectan al abrir un archivo, a partir de su contenido."),
    def(TEXT_EDITOR, "editor.wordWrap", SettingKind::Choice(&[
        ("off", "Las líneas no se ajustarán nunca."),
        ("on", "Las líneas se ajustarán al ancho de la ventanilla."),
    ]), "Controla cómo deben ajustarse las líneas."),
    def(TEXT_EDITOR, "editor.minimap.enabled", SettingKind::Toggle, "Controla si se muestra el minimapa."),
    def(TEXT_EDITOR, "editor.stickyScroll.enabled", SettingKind::Toggle,
        "Muestra los ámbitos actuales anidados durante el desplazamiento en la parte superior del editor."),
    def(TEXT_EDITOR, "editor.autoClosingBrackets", SettingKind::Choice(AUTO_CLOSING),
        "Controla si el editor debe cerrar automáticamente los corchetes después de que el usuario agregue un corchete de apertura."),
    def(TEXT_EDITOR, "editor.autoClosingQuotes", SettingKind::Choice(AUTO_CLOSING),
        "Controla si el editor debe cerrar automáticamente las comillas después de que el usuario agregue una comilla de apertura."),
    def(TEXT_EDITOR, "editor.autoSurround", SettingKind::Choice(&[
        ("languageDefined", "Usa las reglas de cada lenguaje para decidir qué rodea la selección."),
        ("never", "Escribir reemplaza siempre la selección."),
    ]), "Controla si el editor debe rodear automáticamente las selecciones al escribir comillas o corchetes."),
    def(TEXT_EDITOR, "editor.autoIndent", SettingKind::Choice(&[
        ("full", "Mantiene el sangrado de la línea actual y sigue las reglas de cada lenguaje."),
        ("keep", "Mantiene el sangrado de la línea actual."),
    ]), "Controla si el editor debe ajustar automáticamente el sangrado al escribir, pegar o mover líneas."),
    def(TEXT_EDITOR, "editor.formatOnSave", SettingKind::Toggle,
        "Dar formato a un archivo al guardarlo. Hace falta un servidor de lenguaje que sepa hacerlo, y no se aplica al guardado automático."),
    def(TEXT_EDITOR, "editor.parameterHints.enabled", SettingKind::Toggle,
        "Habilita un elemento emergente que muestra documentación de los parámetros e información de los tipos mientras escribe."),
    def(TEXT_EDITOR, "editor.quickSuggestions", SettingKind::Toggle,
        "Controla si las sugerencias deben mostrarse automáticamente al escribir."),
    def(TEXT_EDITOR, "editor.suggestOnTriggerCharacters", SettingKind::Toggle,
        "Controla si deben aparecer sugerencias de forma automática al escribir caracteres desencadenadores."),
    def(TEXT_EDITOR, "editor.acceptSuggestionOnEnter", SettingKind::Choice(&[
        ("on", "Intro acepta la sugerencia elegida."),
        ("smart", "Intro acepta la sugerencia solo si cambia el texto."),
        ("off", "Intro inserta siempre una línea; las sugerencias se aceptan con «TAB»."),
    ]), "Controla si las sugerencias deben aceptarse con «Intro», además de «TAB»."),
    def(TEXT_EDITOR, "editor.tabCompletion", SettingKind::Choice(&[
        ("off", "Deshabilita la finalización con «TAB»."),
        ("onlySnippets", "«TAB» completa un snippet cuando su prefijo coincide."),
    ]), "Habilita la finalización con «TAB»."),
    def(TEXT_EDITOR, "editor.wordBasedSuggestions", SettingKind::Choice(&[
        ("off", "No sugerir palabras."),
        ("currentDocument", "Sugerir palabras solo del documento activo."),
        ("matchingDocuments", "Sugerir palabras de todos los documentos abiertos del mismo idioma."),
        ("allDocuments", "Sugerir palabras de todos los documentos abiertos."),
    ]), "Controla si las finalizaciones se deben calcular en función de las palabras del documento y desde qué documentos se calculan."),
    def(TEXT_EDITOR, "editor.snippetSuggestions", SettingKind::Choice(&[
        ("top", "Mostrar sugerencias de fragmentos de código por encima de otras sugerencias."),
        ("bottom", "Mostrar sugerencias de fragmentos de código por debajo de otras sugerencias."),
        ("inline", "Mostrar sugerencias de fragmentos de código con otras sugerencias."),
        ("none", "No mostrar sugerencias de fragmentos de código."),
    ]), "Controla si se muestran los fragmentos de código con otras sugerencias y cómo se ordenan."),
    def(TEXT_EDITOR, "editor.suggest.snippetsPreventQuickSuggestions", SettingKind::Toggle,
        "Controla si un fragmento de código activo impide sugerencias rápidas."),
    def(TEXT_EDITOR, "editor.bracketPairColorization.enabled", SettingKind::Toggle,
        "Controla si está habilitada o no la coloración de pares de corchetes."),
    def(WORKBENCH, "workbench.colorTheme", SettingKind::ColorTheme,
        "Especifica el tema de color utilizado en el área de trabajo."),
    def(WORKBENCH, "workbench.iconTheme", SettingKind::IconTheme,
        "Especifica el tema de iconos de archivo utilizado en el área de trabajo."),
    def(SEARCH, "search.exclude", SettingKind::Patterns,
        "Configura los patrones de los archivos y carpetas que no salen en las búsquedas ni en «Ir a archivo», además de los de «files.exclude»."),
    def(VALCODE, "valcode.inputMode", SettingKind::Choice(&[
        ("auto", "Escritorio si hay un teclado físico conectado; si no, táctil."),
        ("touch", "Botones y filas grandes, y una barra de teclas sobre el teclado en pantalla."),
        ("desktop", "La densidad de VS Code en un ordenador."),
    ]), "Controla si la interfaz se adapta al dedo o al teclado y el ratón."),
    def(VALCODE, "valcode.keyboardSuggestions", SettingKind::Toggle,
        "Controla si el teclado en pantalla sugiere y corrige palabras dentro del editor."),
];

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jsonc::parse_object;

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
