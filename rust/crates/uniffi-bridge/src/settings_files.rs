//! Los dos `settings.json` que cuentan: el del usuario y el del proyecto, y lo que resulta de juntarlos.

use crate::settings_page::SettingsProblemDto;
use crate::{write_file_safely, ValCodeError};
use core_l10n::t;
use core_protocol::{AgentClient, ExcludeRule, ProtocolError};
use core_syntax::jsonc;
use core_syntax::language_settings::by_language;
use core_syntax::settings::{EditorSettings, SettingsLayer};
use core_syntax::settings_check::check_settings;
use serde_json::Value;
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;
use tokio::runtime::Runtime;

/// El agente está en el mismo aparato: si tarda más es que ya no contesta.
const AGENT_WAIT: Duration = Duration::from_millis(1500);
const NOT_FOUND: i32 = 404;

/// Los ajustes que valen ahora.
#[derive(Default)]
pub(crate) struct ActiveSettings {
    pub(crate) general: EditorSettings,
    /// Los de los lenguajes que tienen algo propio.
    by_language: HashMap<String, EditorSettings>,
}

impl ActiveSettings {
    pub(crate) fn of(&self, language: &str) -> &EditorSettings {
        self.by_language.get(language).unwrap_or(&self.general)
    }

    /// Lo que no se enseña en el explorador.
    pub(crate) fn hidden(&self) -> Vec<ExcludeRule> {
        rules(&self.general.files_exclude)
    }

    /// Lo que no se busca: `search.exclude` puede devolver algo de lo anterior.
    pub(crate) fn unsearched(&self) -> Vec<ExcludeRule> {
        let mut all = self.general.files_exclude.clone();
        all.extend(self.general.search_exclude.clone());
        rules(&all)
    }
}

fn rules(patterns: &SettingsLayer) -> Vec<ExcludeRule> {
    let rule = |(glob, value): (&String, &Value)| {
        let when = value.get("when").and_then(Value::as_str).map(str::to_owned);
        (when.is_some() || value == &Value::Bool(true)).then(|| ExcludeRule { glob: glob.clone(), when })
    };
    patterns.iter().filter_map(rule).collect()
}

/// Quién lee y escribe el archivo: la app no alcanza lo de Termux y se lo pide al agente.
#[derive(Clone, Default)]
pub(crate) enum Disk {
    #[default]
    Local,
    /// Sin nadie si el agente no está conectado.
    Termux(Option<(Arc<Runtime>, Arc<AgentClient>)>),
}

impl Disk {
    fn ask<T>(&self, request: impl AsyncFnOnce(&AgentClient) -> Result<T, ProtocolError>) -> Result<T, ProtocolError> {
        let Self::Termux(Some((runtime, agent))) = self else { return Err(ProtocolError::Closed) };
        let wait = async { tokio::time::timeout(AGENT_WAIT, request(agent)).await.unwrap_or(Err(ProtocolError::Timeout)) };
        runtime.block_on(wait)
    }

    /// `None` si no existe.
    fn read(&self, path: &Path) -> Result<Option<String>, String> {
        match self {
            Self::Local => match fs::read_to_string(path) {
                Ok(text) => Ok(Some(text)),
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
                Err(e) => Err(e.to_string()),
            },
            Self::Termux(_) => match self.ask(async |agent| agent.fs_read_all(&path.to_string_lossy()).await) {
                Ok(found) => String::from_utf8(found.bytes).map(Some).map_err(|_| t!("no es texto UTF-8").to_owned()),
                Err(ProtocolError::RpcRemote { code: NOT_FOUND, .. }) => Ok(None),
                Err(e) => Err(e.to_string()),
            },
        }
    }

    fn write(&self, path: &Path, text: &str) -> Result<(), String> {
        if let Self::Termux(_) = self {
            // Crea también la carpeta.
            let bytes = text.as_bytes().to_vec();
            return self.ask(async |agent| agent.fs_write_atomic(&path.to_string_lossy(), None, bytes).await).map(drop).map_err(|e| e.to_string());
        }
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        write_file_safely(path, text.as_bytes()).map_err(|e| e.to_string())
    }
}

#[derive(Clone, Default)]
struct SettingsFile {
    path: Option<PathBuf>,
    disk: Disk,
    layer: SettingsLayer,
    problem: Option<Problem>,
}

/// El primer error de un archivo mal escrito.
#[derive(Clone, PartialEq)]
struct Problem {
    /// Desde 1.
    line: u32,
    col_utf16: u32,
    message: String,
}

impl SettingsFile {
    /// Pasa a ser el archivo de `path`. Si es el mismo, conserva lo que valía por si ahora no se entiende.
    fn open(&mut self, path: Option<PathBuf>, disk: Disk) {
        if self.path != path {
            *self = Self { path, ..Self::default() };
        }
        self.disk = disk;
        self.reload();
    }

    /// De un archivo mal escrito vale lo que se entiende, sobre lo último que valía.
    fn reload(&mut self) {
        let Some(path) = &self.path else { return };
        match self.disk.read(path) {
            Ok(Some(text)) => {
                let found = check_settings(&text, &[]);
                self.problem = found.first_error().map(|error| Problem::at(&text, error.range.start, &error.message));
                if self.problem.is_none() {
                    self.layer = found.to_map();
                } else {
                    self.layer.extend(found.to_map().into_iter().filter(|(_, value)| !value.is_null()));
                }
            }
            // El agente no contesta: seguirá diciendo lo mismo.
            Err(_) if matches!(self.disk, Disk::Termux(_)) => {}
            _ => {
                self.layer.clear();
                self.problem = None;
            }
        }
    }

    fn set(&mut self, key: &str, value: Option<Value>) -> Result<(), ValCodeError> {
        if let Some(path) = &self.path {
            let before = self.disk.read(path).map_err(|e| cannot_write(path, &e))?.unwrap_or_default();
            if let Some(error) = check_settings(&before, &[]).first_error() {
                let Problem { line, message, .. } = Problem::at(&before, error.range.start, &error.message);
                return Err(cannot_write(path, &t!("corrige antes la línea {0}. {1}", line, message)));
            }
            let after = jsonc::set_property(&before, key, value.as_ref()).map_err(|e| cannot_write(path, &e))?;
            if after != before && !(value.is_none() && before.is_empty()) {
                self.disk.write(path, &after).map_err(|e| cannot_write(path, &e))?;
            }
            self.reload();
        }
        match value {
            Some(value) => self.layer.insert(key.to_owned(), value),
            None => self.layer.remove(key),
        };
        Ok(())
    }
}

impl Problem {
    fn at(text: &str, byte: usize, message: &str) -> Self {
        let before = &text[..byte];
        let start = before.rfind('\n').map_or(0, |at| at + 1);
        Self {
            line: before.matches('\n').count() as u32 + 1,
            col_utf16: before[start..].encode_utf16().count() as u32,
            message: message.to_owned(),
        }
    }
}

fn cannot_write(path: &Path, why: &str) -> ValCodeError {
    let name = path.file_name().unwrap_or_default().to_string_lossy();
    ValCodeError::IoError { detail: t!("no se pudo escribir en {0}: {1}", name, why) }
}

#[derive(Clone, Default)]
pub(crate) struct SettingsFiles {
    user: SettingsFile,
    workspace: SettingsFile,
}

impl SettingsFiles {
    /// Lee el del usuario y el del proyecto, que está en `disk`.
    pub(crate) fn open(&mut self, user: Option<PathBuf>, workspace_root: Option<&Path>, disk: Disk) {
        self.user.open(user, Disk::Local);
        self.workspace.open(workspace_root.map(|root| root.join(".vscode").join("settings.json")), disk);
    }

    /// Vuelve a leerlos. Devuelve si cambió algo.
    pub(crate) fn reload(&mut self) -> bool {
        [&mut self.user, &mut self.workspace].into_iter().fold(false, |changed, file| {
            let before = (file.layer.clone(), file.problem.clone());
            file.reload();
            changed || before != (file.layer.clone(), file.problem.clone())
        })
    }

    /// El agente puede ser otro desde que se abrió el proyecto.
    pub(crate) fn reconnect(&mut self, runtime: &Arc<Runtime>, agent: Option<&Arc<AgentClient>>) {
        if let Disk::Termux(reader) = &mut self.workspace.disk {
            *reader = agent.map(|agent| (Arc::clone(runtime), Arc::clone(agent)));
        }
    }

    /// Crea el del proyecto si no existe, y dice cuál es.
    pub(crate) fn create_workspace(&self) -> Result<String, ValCodeError> {
        let SettingsFile { path: Some(path), disk, .. } = &self.workspace else {
            return Err(ValCodeError::IoError { detail: t!("no hay ningún proyecto abierto").to_owned() });
        };
        if disk.read(path).map_err(|e| cannot_write(path, &e))?.is_none() {
            disk.write(path, "{\n}\n").map_err(|e| cannot_write(path, &e))?;
        }
        Ok(path.to_string_lossy().into_owned())
    }

    pub(crate) fn merged(&self) -> EditorSettings {
        EditorSettings::from_layers(&self.layers())
    }

    pub(crate) fn active(&self) -> ActiveSettings {
        ActiveSettings { general: self.merged(), by_language: by_language(&self.layers()) }
    }

    pub(crate) fn layers(&self) -> [&SettingsLayer; 2] {
        [&self.user.layer, &self.workspace.layer]
    }

    pub(crate) fn is_settings_file(&self, path: &str) -> bool {
        [&self.user, &self.workspace].iter().any(|file| file.path.as_deref() == Some(Path::new(path)))
    }

    pub(crate) fn problem(&self) -> Option<SettingsProblemDto> {
        [(&self.user, false), (&self.workspace, true)].into_iter().find_map(|(file, in_workspace)| {
            let Problem { line, col_utf16, message } = file.problem.clone()?;
            let path = file.path.as_ref()?.to_string_lossy().into_owned();
            Some(SettingsProblemDto { path, in_workspace, line, col_utf16, message })
        })
    }

    pub(crate) fn user_value(&self, key: &str) -> Option<&Value> {
        self.user.layer.get(key)
    }

    pub(crate) fn workspace_value(&self, key: &str) -> Option<&Value> {
        self.workspace.layer.get(key)
    }

    /// Escribe en el archivo elegido. Lo que ya valdría sin escribirlo se quita, como hace VS Code;
    /// `default` es lo que vale de fábrica.
    pub(crate) fn set(&mut self, key: &str, value: Option<Value>, in_workspace: bool, default: Option<Value>) -> Result<(), ValCodeError> {
        let mut below = default;
        if in_workspace {
            below = self.user.layer.get(key).cloned().or(below);
        }
        let value = value.filter(|v| below.as_ref() != Some(v));
        if in_workspace { self.workspace.set(key, value) } else { self.user.set(key, value) }
    }

    /// Lleva la configuración a `wanted`, cambiando cada clave en el archivo que la decide.
    pub(crate) fn update_to(&mut self, wanted: &EditorSettings) -> Result<(), ValCodeError> {
        let mut defaults = EditorSettings::default().to_layer();
        for (key, value) in wanted.changes_from(&self.merged()) {
            let in_workspace = self.workspace.layer.contains_key(&key);
            self.set(&key, Some(value), in_workspace, defaults.remove(&key))?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn changes_go_to_the_file_that_decides_and_keep_what_is_not_ours() {
        let dir = tempfile::tempdir().unwrap();
        let user = dir.path().join("settings.json");
        let workspace = dir.path().join("proyecto/.vscode/settings.json");
        fs::create_dir_all(workspace.parent().unwrap()).unwrap();
        let written = "{\n    // para la tablet\n    \"editor.fontSize\": 18,\n    \"prettier.semi\": false\n}\n";
        fs::write(&user, written).unwrap();
        fs::write(&workspace, "{\n    \"editor.tabSize\": 2\n}\n").unwrap();
        let mut files = SettingsFiles::default();
        files.open(Some(user.clone()), Some(&dir.path().join("proyecto")), Disk::Local);

        let mut wanted = files.merged();
        assert_eq!((wanted.font_size, wanted.tab_size), (18, 2));
        wanted.tab_size = 8;
        wanted.minimap_enabled = false;
        files.update_to(&wanted).unwrap();
        assert_eq!(files.merged(), wanted);
        assert_eq!(fs::read_to_string(&workspace).unwrap(), "{\n    \"editor.tabSize\": 8\n}\n");
        assert_eq!(
            fs::read_to_string(&user).unwrap(),
            written.replace("false\n", "false,\n    \"editor.minimap.enabled\": false\n"),
        );

        // Volver al valor de fábrica no deja rastro.
        files.set("editor.minimap.enabled", Some(json!(true)), false, Some(json!(true))).unwrap();
        assert_eq!(fs::read_to_string(&user).unwrap(), written);
        // En el proyecto sí hace falta decirlo si el usuario tiene otra cosa.
        files.set("editor.fontSize", Some(json!(14)), true, Some(json!(14))).unwrap();
        assert_eq!(files.merged().font_size, 14);
    }

    #[test]
    fn a_broken_file_is_reported_and_never_overwritten() {
        let dir = tempfile::tempdir().unwrap();
        let user = dir.path().join("settings.json");
        let mut files = SettingsFiles::default();
        files.open(Some(user.clone()), None, Disk::Local);
        files.set("editor.fontSize", None, false, None).unwrap();
        assert!(!user.exists(), "quitar lo que no hay no crea el archivo");
        files.set("editor.fontSize", Some(json!(20)), false, None).unwrap();
        fs::write(&user, "{ \"editor.fontSize\": ").unwrap();
        let refused = files.set("editor.tabSize", Some(json!(2)), false, None).unwrap_err().to_string();
        assert!(refused.contains("corrige antes la línea 1. Se esperaba un valor."), "{refused}");
        assert_eq!(fs::read_to_string(&user).unwrap(), "{ \"editor.fontSize\": ");
        assert_eq!(files.merged().font_size, 20);
    }

    #[test]
    fn what_can_be_read_of_a_broken_file_counts() {
        let dir = tempfile::tempdir().unwrap();
        let user = dir.path().join("settings.json");
        fs::write(&user, "{\n    \"editor.fontSize\": 20\n    \"editor.tabSize\": 2,\n}\n").unwrap();
        let mut files = SettingsFiles::default();
        files.open(Some(user.clone()), None, Disk::Local);
        assert_eq!((files.merged().font_size, files.merged().tab_size), (20, 2));
        let problem = files.problem().unwrap();
        assert_eq!((problem.line, problem.col_utf16, problem.message.as_str(), problem.in_workspace), (3, 4, "Se esperaba una coma.", false));
        fs::write(&user, "{ \"editor.fontSize\": \"x\" }").unwrap();
        assert!(files.reload() && !files.reload());
        assert_eq!(files.problem(), None, "un valor que no sirve no es un archivo roto");
    }
}
