//! Los dos `settings.json` que cuentan: el del usuario y el del proyecto.

use crate::{write_file_safely, ValCodeError};
use core_syntax::jsonc;
use core_syntax::settings::{EditorSettings, SettingsLayer};
use serde_json::Value;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Default)]
struct SettingsFile {
    path: Option<PathBuf>,
    layer: SettingsLayer,
}

impl SettingsFile {
    fn at(path: Option<PathBuf>) -> Self {
        let mut file = Self { path, layer: SettingsLayer::new() };
        file.reload();
        file
    }

    /// Si está a medio escribir y no se entiende, sigue valiendo lo último que se entendió.
    fn reload(&mut self) {
        let Some(path) = &self.path else { return };
        match fs::read_to_string(path) {
            Ok(text) => {
                if let Ok(layer) = jsonc::parse_object(&text) {
                    self.layer = layer;
                }
            }
            Err(_) => self.layer.clear(),
        }
    }

    fn set(&mut self, key: &str, value: Option<Value>) -> Result<(), ValCodeError> {
        if let Some(path) = &self.path {
            let before = match fs::read_to_string(path) {
                Ok(text) => text,
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => String::new(),
                Err(e) => return Err(cannot_write(path, &e.to_string())),
            };
            let after = jsonc::set_property(&before, key, value.as_ref())
                .map_err(|e| cannot_write(path, &format!("corrige antes el archivo ({e})")))?;
            if after != before && !(value.is_none() && before.is_empty()) {
                if let Some(parent) = path.parent() {
                    fs::create_dir_all(parent).map_err(|e| cannot_write(path, &e.to_string()))?;
                }
                write_file_safely(path, after.as_bytes()).map_err(|e| cannot_write(path, &e.to_string()))?;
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

fn cannot_write(path: &Path, why: &str) -> ValCodeError {
    let name = path.file_name().unwrap_or_default().to_string_lossy();
    ValCodeError::IoError { detail: format!("no se pudo escribir en {name}: {why}") }
}

#[derive(Default)]
pub(crate) struct SettingsFiles {
    user: SettingsFile,
    workspace: SettingsFile,
}

impl SettingsFiles {
    pub(crate) fn open(user: Option<PathBuf>, workspace_root: Option<&Path>) -> Self {
        let workspace = workspace_root.map(|root| root.join(".vscode").join("settings.json"));
        Self { user: SettingsFile::at(user), workspace: SettingsFile::at(workspace) }
    }

    pub(crate) fn merged(&self) -> EditorSettings {
        EditorSettings::from_layers(&[&self.user.layer, &self.workspace.layer])
    }

    pub(crate) fn user_value(&self, key: &str) -> Option<&Value> {
        self.user.layer.get(key)
    }

    pub(crate) fn workspace_value(&self, key: &str) -> Option<&Value> {
        self.workspace.layer.get(key)
    }

    /// Escribe en el archivo elegido. Lo que ya valdría sin escribirlo se quita, como hace VS Code.
    pub(crate) fn set(&mut self, key: &str, value: Option<Value>, in_workspace: bool) -> Result<(), ValCodeError> {
        let mut below = EditorSettings::default().to_layer().remove(key);
        if in_workspace {
            below = self.user.layer.get(key).cloned().or(below);
        }
        let value = value.filter(|v| below.as_ref() != Some(v));
        if in_workspace { self.workspace.set(key, value) } else { self.user.set(key, value) }
    }

    /// Lleva la configuración a `wanted`, cambiando cada clave en el archivo que la decide.
    pub(crate) fn update_to(&mut self, wanted: &EditorSettings) -> Result<(), ValCodeError> {
        for (key, value) in wanted.changes_from(&self.merged()) {
            let in_workspace = self.workspace.layer.contains_key(&key);
            self.set(&key, Some(value), in_workspace)?;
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
        let mut files = SettingsFiles::open(Some(user.clone()), Some(&dir.path().join("proyecto")));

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
        files.set("editor.minimap.enabled", Some(json!(true)), false).unwrap();
        assert_eq!(fs::read_to_string(&user).unwrap(), written);
        // En el proyecto sí hace falta decirlo si el usuario tiene otra cosa.
        files.set("editor.fontSize", Some(json!(14)), true).unwrap();
        assert_eq!(files.merged().font_size, 14);
    }

    #[test]
    fn a_broken_file_is_reported_and_never_overwritten() {
        let dir = tempfile::tempdir().unwrap();
        let user = dir.path().join("settings.json");
        let mut files = SettingsFiles::open(Some(user.clone()), None);
        files.set("editor.fontSize", None, false).unwrap();
        assert!(!user.exists(), "quitar lo que no hay no crea el archivo");
        files.set("editor.fontSize", Some(json!(20)), false).unwrap();
        fs::write(&user, "{ \"editor.fontSize\": ").unwrap();
        assert!(files.set("editor.tabSize", Some(json!(2)), false).is_err());
        assert_eq!(fs::read_to_string(&user).unwrap(), "{ \"editor.fontSize\": ");
        assert_eq!(files.merged().font_size, 20);
    }
}
