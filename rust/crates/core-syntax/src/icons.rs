//! Cargador seguro de File Icon Themes VS Code (.vsix SVG/PNG).

use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::path::{Component, Path, PathBuf};

use serde::Deserialize;

use crate::theme::strip_jsonc_comments;
use crate::SyntaxError;

#[derive(Deserialize)]
struct RawIconDefinition {
    #[serde(rename = "iconPath")]
    icon_path: Option<String>,
}

#[derive(Deserialize)]
struct RawIconThemeFile {
    #[serde(default, rename = "iconDefinitions")]
    icon_definitions: HashMap<String, RawIconDefinition>,
    file: Option<String>,
    folder: Option<String>,
    #[serde(rename = "folderExpanded")]
    folder_expanded: Option<String>,
    #[serde(default, rename = "fileNames")]
    file_names: HashMap<String, String>,
    #[serde(default, rename = "fileExtensions")]
    file_extensions: HashMap<String, String>,
    #[serde(default, rename = "folderNames")]
    folder_names: HashMap<String, String>,
    #[serde(default, rename = "folderNamesExpanded")]
    folder_names_expanded: HashMap<String, String>,
    #[serde(default, rename = "languageIds")]
    language_ids: HashMap<String, String>,
}

#[derive(Clone, Debug)]
pub struct LoadedIconTheme {
    pub name: String,
    default_file: Option<String>,
    default_folder: Option<String>,
    default_folder_expanded: Option<String>,
    file_names: HashMap<String, String>,
    file_extensions: HashMap<String, String>,
    folder_names: HashMap<String, String>,
    folder_names_expanded: HashMap<String, String>,
    language_ids: HashMap<String, String>,
}

impl LoadedIconTheme {
    pub fn empty_named(name: &str) -> Self {
        Self {
            name: name.to_owned(),
            default_file: None,
            default_folder: None,
            default_folder_expanded: None,
            file_names: HashMap::new(),
            file_extensions: HashMap::new(),
            folder_names: HashMap::new(),
            folder_names_expanded: HashMap::new(),
            language_ids: HashMap::new(),
        }
    }

    pub fn from_file(
        json_path: &Path,
        extension_root: &Path,
        display_name: &str,
    ) -> Result<Self, SyntaxError> {
        let raw_txt = fs::read_to_string(json_path).map_err(|e| SyntaxError::Io(e.to_string()))?;
        let cleaned = strip_jsonc_comments(&raw_txt);
        let parsed: RawIconThemeFile = serde_json::from_str(&cleaned)?;

        let json_dir = json_path.parent().unwrap_or(extension_root);
        let canonical_root = fs::canonicalize(extension_root)
            .unwrap_or_else(|_| extension_root.to_path_buf());

        // Mapear cada iconDefinition id -> ruta absoluta verificada dentro de `extension_root`.
        let mut resolved_defs: HashMap<String, String> = HashMap::new();
        for (def_id, def) in parsed.icon_definitions {
            let Some(rel_icon) = def.icon_path else {
                continue;
            };
            if let Some(safe_abs) = resolve_safe_icon_path(json_dir, &canonical_root, &rel_icon) {
                resolved_defs.insert(def_id, safe_abs);
            }
        }

        let resolve_id = |id_opt: Option<&String>| -> Option<String> {
            id_opt.and_then(|id| resolved_defs.get(id).cloned())
        };

        let map_lowercase = |src: HashMap<String, String>| -> HashMap<String, String> {
            let mut out = HashMap::with_capacity(src.len());
            for (k, def_id) in src {
                if let Some(p) = resolved_defs.get(&def_id) {
                    out.insert(k.to_ascii_lowercase(), p.clone());
                }
            }
            out
        };

        Ok(Self {
            name: display_name.to_owned(),
            default_file: resolve_id(parsed.file.as_ref()),
            default_folder: resolve_id(parsed.folder.as_ref()),
            default_folder_expanded: resolve_id(parsed.folder_expanded.as_ref()),
            file_names: map_lowercase(parsed.file_names),
            file_extensions: map_lowercase(parsed.file_extensions),
            folder_names: map_lowercase(parsed.folder_names),
            folder_names_expanded: map_lowercase(parsed.folder_names_expanded),
            language_ids: map_lowercase(parsed.language_ids),
        })
    }

    pub fn resolve(
        &self,
        name: &str,
        is_dir: bool,
        is_expanded: bool,
        language_id: &str,
    ) -> Option<&str> {
        let lower_name = name.to_ascii_lowercase();
        if is_dir {
            if is_expanded {
                if let Some(p) = self.folder_names_expanded.get(&lower_name) {
                    return Some(p.as_str());
                }
            }
            if let Some(p) = self.folder_names.get(&lower_name) {
                return Some(p.as_str());
            }
            if is_expanded {
                if let Some(ref p) = self.default_folder_expanded {
                    return Some(p.as_str());
                }
            }
            return self.default_folder.as_deref();
        }

        if let Some(p) = self.file_names.get(&lower_name) {
            return Some(p.as_str());
        }

        // Probar extensiones compuestas (ej. `d.ts`, `test.tsx`) antes que la última extensión.
        let mut search_from = 0usize;
        while let Some(dot_rel) = lower_name[search_from..].find('.') {
            let dot_idx = search_from + dot_rel;
            let ext = &lower_name[dot_idx + 1..];
            if !ext.is_empty() {
                if let Some(p) = self.file_extensions.get(ext) {
                    return Some(p.as_str());
                }
            }
            search_from = dot_idx + 1;
        }

        if !language_id.is_empty() && language_id != "plaintext" {
            let lower_lang = language_id.to_ascii_lowercase();
            if let Some(p) = self.language_ids.get(&lower_lang) {
                return Some(p.as_str());
            }
        }

        self.default_file.as_deref()
    }
}

pub struct IconThemeRegistry {
    themes: BTreeMap<String, LoadedIconTheme>,
    active: String,
}

impl Default for IconThemeRegistry {
    fn default() -> Self {
        Self::new_with_builtins()
    }
}

impl IconThemeRegistry {
    pub fn new_with_builtins() -> Self {
        let mut themes = BTreeMap::new();
        themes.insert(
            "codicons-default".to_owned(),
            LoadedIconTheme::empty_named("codicons-default"),
        );
        Self {
            themes,
            active: "codicons-default".to_owned(),
        }
    }

    pub fn register_from_file(
        &mut self,
        json_path: &Path,
        extension_root: &Path,
        display_name: &str,
    ) -> Result<String, SyntaxError> {
        let loaded = LoadedIconTheme::from_file(json_path, extension_root, display_name)?;
        let name = loaded.name.clone();
        self.themes.insert(name.clone(), loaded);
        Ok(name)
    }

    pub fn list_names(&self) -> Vec<String> {
        self.themes.keys().cloned().collect()
    }

    pub fn active_name(&self) -> &str {
        &self.active
    }

    pub fn set_active(&mut self, name: &str) -> Result<String, SyntaxError> {
        if let Some(exact) = self.themes.get_key_value(name) {
            self.active = exact.0.clone();
            return Ok(self.active.clone());
        }
        let target = name.trim().to_ascii_lowercase();
        if let Some(found) = self
            .themes
            .keys()
            .find(|k| k.to_ascii_lowercase() == target)
            .cloned()
        {
            self.active = found.clone();
            return Ok(found);
        }
        Err(SyntaxError::UnknownTheme(name.to_owned()))
    }

    pub fn ensure_active_valid(&mut self) {
        if !self.themes.contains_key(&self.active) {
            self.active = "codicons-default".to_owned();
        }
    }

    pub fn resolve_icon_path(
        &self,
        name: &str,
        is_dir: bool,
        is_expanded: bool,
        language_id: &str,
    ) -> Option<String> {
        self.themes
            .get(&self.active)?
            .resolve(name, is_dir, is_expanded, language_id)
            .map(str::to_owned)
    }
}

fn resolve_safe_icon_path(json_dir: &Path, canonical_root: &Path, raw: &str) -> Option<String> {
    let trimmed = raw.trim().replace('\\', "/");
    if trimmed.is_empty() || trimmed.starts_with('/') {
        return None;
    }
    let rel = Path::new(&trimmed);
    let mut joined = PathBuf::from(json_dir);
    for comp in rel.components() {
        match comp {
            Component::Normal(p) => joined.push(p),
            Component::CurDir => {}
            Component::ParentDir => {
                joined.pop();
            }
            Component::RootDir | Component::Prefix(_) => return None,
        }
    }
    let canon = fs::canonicalize(&joined).ok()?;
    if !canon.starts_with(canonical_root) || !canon.is_file() {
        return None;
    }
    Some(canon.to_string_lossy().into_owned())
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn icon_theme_resolves_precedence_and_blocks_escape() {
        let dir = tempdir().unwrap();
        let ext_root = dir.path().join("material_icons");
        let icons_dir = ext_root.join("extension/icons");
        fs::create_dir_all(&icons_dir).unwrap();

        fs::write(icons_dir.join("rust.svg"), "<svg/>").unwrap();
        fs::write(icons_dir.join("cargo.svg"), "<svg/>").unwrap();
        fs::write(icons_dir.join("default.svg"), "<svg/>").unwrap();
        fs::write(icons_dir.join("folder.svg"), "<svg/>").unwrap();
        fs::write(icons_dir.join("folder_src.svg"), "<svg/>").unwrap();
        fs::write(icons_dir.join("folder_src_open.svg"), "<svg/>").unwrap();

        let outside = dir.path().join("secret.svg");
        fs::write(&outside, "<svg/>").unwrap();

        let json_path = ext_root.join("extension/theme.json");
        fs::write(
            &json_path,
            r#"{
                // Comentario JSONC con coma colgante
                "iconDefinitions": {
                    "_file": { "iconPath": "./icons/default.svg" },
                    "_rust": { "iconPath": "./icons/rust.svg" },
                    "_cargo": { "iconPath": "./icons/cargo.svg" },
                    "_folder": { "iconPath": "./icons/folder.svg" },
                    "_src": { "iconPath": "./icons/folder_src.svg" },
                    "_src_open": { "iconPath": "./icons/folder_src_open.svg" },
                    "_escape": { "iconPath": "../../secret.svg" },
                },
                "file": "_file",
                "folder": "_folder",
                "fileNames": { "Cargo.toml": "_cargo", "evil.txt": "_escape" },
                "fileExtensions": { "rs": "_rust" },
                "folderNames": { "src": "_src" },
                "folderNamesExpanded": { "src": "_src_open" },
            }"#,
        )
        .unwrap();

        let mut reg = IconThemeRegistry::new_with_builtins();
        let name = reg
            .register_from_file(&json_path, &ext_root, "Material Demo")
            .unwrap();
        reg.set_active(&name).unwrap();

        assert!(reg
            .resolve_icon_path("Cargo.toml", false, false, "toml")
            .unwrap()
            .ends_with("cargo.svg"));
        assert!(reg
            .resolve_icon_path("main.rs", false, false, "rust")
            .unwrap()
            .ends_with("rust.svg"));
        assert!(reg
            .resolve_icon_path("notes.unknown", false, false, "plaintext")
            .unwrap()
            .ends_with("default.svg"));
        assert!(reg
            .resolve_icon_path("src", true, false, "")
            .unwrap()
            .ends_with("folder_src.svg"));
        assert!(reg
            .resolve_icon_path("src", true, true, "")
            .unwrap()
            .ends_with("folder_src_open.svg"));
        // Escape fuera del directorio de la extensión queda bloqueado -> cae a `_file`.
        assert!(reg
            .resolve_icon_path("evil.txt", false, false, "")
            .unwrap()
            .ends_with("default.svg"));
    }
}
