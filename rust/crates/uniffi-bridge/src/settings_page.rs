//! Los ajustes como se ven en la pestaña de configuración, los de ValCode y los de cada extensión, y
//! lo que de ellos les llega a los servidores de lenguaje.

use crate::language_settings::{add_server_names, LANGUAGE_SETTINGS};
use crate::{EditorSettingsDto, EngineState, ValCodeEngine, ValCodeError};
use core_l10n::tr;
use core_lsp::ServerSettings;
use core_syntax::extension_settings::{nested, ExtensionSetting, ExtensionSettingKind};
use core_syntax::settings::{EditorSettings, SettingKind, SettingsLayer, SETTINGS};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::sync::{Arc, LazyLock};

#[derive(Debug, Clone, uniffi::Record)]
pub struct SettingDto {
    pub key: String,
    /// Su sitio en el índice: una parte de ValCode o el nombre de la extensión que lo trae.
    pub group: String,
    /// Apartado dentro de la extensión, si tiene varios.
    pub section: String,
    /// `editor.nombre`, o vacío si es de ValCode.
    pub extension_id: String,
    pub description: String,
    /// Por qué ya no conviene usarlo, si es el caso.
    pub deprecation: String,
    pub kind: SettingKindDto,
    pub default_value: SettingValueDto,
    pub user_value: Option<SettingValueDto>,
    pub workspace_value: Option<SettingValueDto>,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum SettingKindDto {
    Toggle,
    Number { min: Option<f64>, max: Option<f64>, is_integer: bool },
    Text,
    Choice { options: Vec<SettingOptionDto> },
    /// Globs con `true`, `false` o `{ "when": … }`. Cada archivo se suma a los de abajo.
    Patterns,
    /// Solo se puede editar en `settings.json`.
    Json,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SettingOptionDto {
    pub value: String,
    pub description: String,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum SettingValueDto {
    Toggle { on: bool },
    Number { value: f64 },
    Text { value: String },
    /// Listas, objetos y `null`, como se escriben.
    Json { text: String },
}

impl SettingValueDto {
    pub(crate) fn from_json(value: &Value) -> Self {
        match value {
            Value::Bool(on) => Self::Toggle { on: *on },
            Value::Number(n) if n.as_f64().is_some() => Self::Number { value: n.as_f64().unwrap_or_default() },
            Value::String(text) => Self::Text { value: text.clone() },
            other => Self::Json { text: other.to_string() },
        }
    }

    fn into_json(self) -> Value {
        match self {
            Self::Toggle { on } => on.into(),
            Self::Number { value } if value.fract() == 0.0 => (value as i64).into(),
            Self::Number { value } => value.into(),
            Self::Text { value } => value.into(),
            Self::Json { text } => serde_json::from_str(&text).unwrap_or_default(),
        }
    }
}

fn option(value: &str, description: &str) -> SettingOptionDto {
    SettingOptionDto { value: value.to_owned(), description: description.to_owned() }
}

fn choices(options: &[(&str, &str)]) -> SettingKindDto {
    SettingKindDto::Choice { options: options.iter().map(|(value, about)| option(value, tr(about))).collect() }
}

/// Los de todas las extensiones. Si dos declaran el mismo, vale el primero, y los de ValCode mandan.
pub(crate) fn settings_of<'a>(extensions: impl Iterator<Item = &'a ExtensionSetting>) -> Arc<[ExtensionSetting]> {
    let mut seen: HashSet<&str> = SETTINGS.iter().map(|def| def.key).chain(LANGUAGE_SETTINGS.iter().map(|setting| setting.key)).collect();
    extensions.filter(|setting| seen.insert(&setting.key)).cloned().collect()
}

/// Lo que los servidores no dan por hecho: sin esto, el de JSON deja de revisar en cuanto recibe ajustes.
static SERVER_DEFAULTS: LazyLock<SettingsLayer> = LazyLock::new(|| {
    let defaults = json!({
        "json.validate.enable": true, "json.format.enable": true,
        "css.validate": true, "scss.validate": true, "less.validate": true,
        "html.validate.scripts": true, "html.validate.styles": true,
    });
    let mut defaults = defaults.as_object().cloned().unwrap_or_default();
    defaults.extend(LANGUAGE_SETTINGS.iter().map(|setting| (setting.key.to_owned(), setting.default())));
    defaults
});

/// Lleva a los servidores de lenguaje y a las extensiones los ajustes que valen ahora.
pub(crate) fn share_with_servers(state: &EngineState) {
    crate::extension_host::share_settings(state);
    let own = state.settings.general.to_layer();
    let written: Vec<(&String, &Value)> = state.settings_files.layers().into_iter().flatten().filter(|(key, _)| !own.contains_key(*key)).collect();
    let is_custom = !written.is_empty() || !state.extension_settings.is_empty();
    let extensions = state.extension_settings.iter().map(|setting| (&setting.key, &setting.default));
    let mut all = nested(SERVER_DEFAULTS.iter().chain(extensions).chain(&own).chain(written));
    add_server_names(&mut all);
    if state.lsp_manager.set_settings(ServerSettings { all, is_custom }) {
        let manager = Arc::clone(&state.lsp_manager);
        state.runtime.spawn(async move {
            manager.announce_settings().await;
            manager.diagnostics().ask_lenses_again();
            manager.diagnostics().ask_hints_again();
        });
    }
}

fn extension_kind(kind: &ExtensionSettingKind) -> SettingKindDto {
    match kind {
        ExtensionSettingKind::Toggle => SettingKindDto::Toggle,
        ExtensionSettingKind::Number { min, max, is_integer } => SettingKindDto::Number { min: *min, max: *max, is_integer: *is_integer },
        ExtensionSettingKind::Text => SettingKindDto::Text,
        ExtensionSettingKind::Choice(options) => {
            SettingKindDto::Choice { options: options.iter().map(|(value, about)| option(value, about)).collect() }
        }
        ExtensionSettingKind::Json => SettingKindDto::Json,
    }
}

/// Un `settings.json` que no se entiende del todo, y dónde está el primer error.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SettingsProblemDto {
    pub path: String,
    pub in_workspace: bool,
    /// Desde 1.
    pub line: u32,
    pub col_utf16: u32,
    pub message: String,
}

#[uniffi::export]
impl ValCodeEngine {
    /// Todos los ajustes que se pueden cambiar, con su valor en cada `settings.json`: los de ValCode y,
    /// detrás, los de cada extensión.
    pub fn list_settings(&self) -> Vec<SettingDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let files = &guard.settings_files;
        let written = |value: Option<&Value>| value.map(SettingValueDto::from_json);
        let defaults = EditorSettings::default().to_layer();
        let own = SETTINGS.iter().map(|def| SettingDto {
            key: def.key.to_owned(),
            group: tr(def.group).to_owned(),
            section: String::new(),
            extension_id: String::new(),
            description: tr(def.description).to_owned(),
            deprecation: String::new(),
            kind: match def.kind {
                SettingKind::Toggle => SettingKindDto::Toggle,
                SettingKind::Number { min, max } => SettingKindDto::Number { min: Some(min.into()), max: Some(max.into()), is_integer: true },
                SettingKind::Patterns => SettingKindDto::Patterns,
                SettingKind::Choice(options) => choices(options),
                SettingKind::ColorTheme => SettingKindDto::Choice { options: guard.themes.list_names().iter().map(|name| option(name, "")).collect() },
                SettingKind::IconTheme => SettingKindDto::Choice { options: guard.icon_themes.list_names().iter().map(|name| option(name, "")).collect() },
            },
            default_value: SettingValueDto::from_json(&defaults[def.key]),
            user_value: files.user_value(def.key).map(|value| SettingValueDto::from_json(&def.kind.as_chosen(value))),
            workspace_value: files.workspace_value(def.key).map(|value| SettingValueDto::from_json(&def.kind.as_chosen(value))),
        });
        let of_languages = LANGUAGE_SETTINGS.iter().map(|setting| SettingDto {
            key: setting.key.to_owned(),
            group: setting.group.to_owned(),
            section: String::new(),
            extension_id: String::new(),
            description: tr(setting.description).to_owned(),
            deprecation: String::new(),
            kind: if setting.options.is_empty() { SettingKindDto::Toggle } else { choices(setting.options) },
            default_value: SettingValueDto::from_json(&setting.default()),
            user_value: written(files.user_value(setting.key)),
            workspace_value: written(files.workspace_value(setting.key)),
        });
        let of_extensions = guard.extension_settings.iter().map(|setting| SettingDto {
            key: setting.key.clone(),
            group: setting.extension_name.clone(),
            section: if setting.section == setting.extension_name { String::new() } else { setting.section.clone() },
            extension_id: setting.extension_id.clone(),
            description: setting.description.clone(),
            deprecation: setting.deprecation.clone(),
            kind: extension_kind(&setting.kind),
            default_value: SettingValueDto::from_json(&setting.default),
            user_value: written(files.user_value(&setting.key)),
            workspace_value: written(files.workspace_value(&setting.key)),
        });
        // Los que dejaron de tener sentido solo estorban, salvo que alguien los use.
        let is_useful = |setting: &SettingDto| setting.deprecation.is_empty() || setting.user_value.is_some() || setting.workspace_value.is_some();
        own.chain(of_languages).chain(of_extensions.filter(is_useful)).collect()
    }

    /// Cambia un ajuste en el `settings.json` del usuario o del proyecto; sin valor, lo quita.
    pub fn change_setting(&self, key: String, value: Option<SettingValueDto>, in_workspace: bool) -> Result<EditorSettingsDto, ValCodeError> {
        let extensions = Arc::clone(&self.state.lock().unwrap_or_else(|p| p.into_inner()).extension_settings);
        let default = extensions.iter().find(|setting| setting.key == key).map(|setting| setting.default.clone());
        let default = default.or_else(|| EditorSettings::default().to_layer().remove(&key)).or_else(|| SERVER_DEFAULTS.get(&key).cloned());
        let own = SETTINGS.iter().find(|def| def.key == key);
        let value = value.map(SettingValueDto::into_json).map(|value| own.map_or(value.clone(), |def| def.kind.as_written(value)));
        self.change_settings_files(|files| files.set(&key, value, in_workspace, default))
    }

    /// La ruta del `settings.json` del proyecto, que se crea vacío si no existe.
    pub fn create_workspace_settings(&self) -> Result<String, ValCodeError> {
        let _turn = self.settings_turn.lock().unwrap_or_else(|p| p.into_inner());
        self.connected_settings_files().create_workspace()
    }

    /// El primer error de los `settings.json` que valen ahora, si hay alguno mal escrito.
    pub fn settings_problem(&self) -> Option<SettingsProblemDto> {
        self.state.lock().unwrap_or_else(|p| p.into_inner()).settings_files.problem()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[test]
    fn extension_settings_are_listed_changed_and_shared() {
        let dir = tempfile::tempdir().unwrap();
        let extension = dir.path().join("extensiones/yo.mia");
        fs::create_dir_all(&extension).unwrap();
        let manifest = json!({ "publisher": "yo", "name": "mia", "displayName": "Mía", "version": "1.0.0", "contributes": { "configuration": [
            { "title": "Mía", "properties": {
                "mia.nivel": { "type": "string", "enum": ["a", "b"], "default": "a" },
                "mia.max": { "type": ["integer", "null"], "default": null },
                "mia.viejo": { "type": "boolean", "deprecationMessage": "Usa otro" },
                "editor.fontSize": { "type": "number", "default": 99 }
            } },
            { "title": "Rutas", "properties": { "mia.rutas": { "type": "array", "default": ["x"] } } }
        ] } });
        fs::write(extension.join("package.json"), manifest.to_string()).unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let settings = dir.path().join("settings.json");
        engine.load_settings(Some(settings.to_string_lossy().into_owned()), None, false);
        engine.load_installed_extensions(dir.path().join("extensiones").to_string_lossy().into_owned());

        let of_extension = || engine.list_settings().into_iter().filter(|setting| setting.extension_id == "yo.mia").collect::<Vec<_>>();
        let listed = of_extension();
        let shown: Vec<_> = listed.iter().map(|setting| (setting.key.as_str(), setting.group.as_str(), setting.section.as_str())).collect();
        assert_eq!(shown, [("mia.max", "Mía", ""), ("mia.nivel", "Mía", ""), ("mia.rutas", "Mía", "Rutas")]);
        assert_eq!(listed[0].default_value, SettingValueDto::Json { text: "null".into() });
        assert_eq!(listed[2].default_value, SettingValueDto::Json { text: "[\"x\"]".into() });

        engine.change_setting("mia.nivel".into(), Some(SettingValueDto::Text { value: "b".into() }), false).unwrap();
        engine.change_setting("mia.max".into(), Some(SettingValueDto::Number { value: 3.0 }), false).unwrap();
        assert_eq!(fs::read_to_string(&settings).unwrap(), "{\n    \"mia.nivel\": \"b\",\n    \"mia.max\": 3\n}\n");
        let shared = |engine: &ValCodeEngine| engine.state.lock().unwrap().lsp_manager.settings();
        assert_eq!(shared(&engine)["mia"], json!({ "nivel": "b", "max": 3, "viejo": false, "rutas": ["x"] }));
        assert_eq!((&shared(&engine)["editor"]["fontSize"], &shared(&engine)["json"]["validate"]["enable"]), (&json!(14), &json!(true)));
        // Volver al valor de fábrica no deja rastro.
        engine.change_setting("mia.nivel".into(), Some(SettingValueDto::Text { value: "a".into() }), false).unwrap();
        engine.change_setting("mia.max".into(), None, false).unwrap();
        assert_eq!(fs::read_to_string(&settings).unwrap(), "{\n}\n");
    }

    #[test]
    fn a_choice_that_is_also_a_yes_or_no_is_written_like_vscode_does() {
        let dir = tempfile::tempdir().unwrap();
        let settings = dir.path().join("settings.json");
        let engine = ValCodeEngine::new().unwrap();
        engine.load_settings(Some(settings.to_string_lossy().into_owned()), None, false);
        let key = "editor.semanticHighlighting.enabled";
        for (chosen, written) in [("false", "false"), ("true", "true")] {
            engine.change_setting(key.into(), Some(SettingValueDto::Text { value: chosen.into() }), false).unwrap();
            assert!(fs::read_to_string(&settings).unwrap().contains(&format!("\"{key}\": {written}")));
            let shown = engine.list_settings().into_iter().find(|setting| setting.key == key).unwrap();
            assert_eq!(shown.user_value, Some(SettingValueDto::Text { value: chosen.into() }));
        }
        engine.change_setting(key.into(), Some(SettingValueDto::Text { value: "configuredByTheme".into() }), false).unwrap();
        assert_eq!(fs::read_to_string(&settings).unwrap(), "{\n}\n");
    }
}
