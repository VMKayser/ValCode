//! Temas de iconos de archivo de VS Code: Seti, que viene incluido, y los de las extensiones (SVG/PNG).

use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::path::{Component, Path, PathBuf};

use serde::Deserialize;

use crate::theme::{parse_vscode_hex_to_argb, strip_jsonc_comments};
use crate::SyntaxError;

const SETI_JSON: &str = include_str!("../../../../assets/icons/seti/vs-seti-icon-theme.json");

/// El mismo de fábrica que VS Code.
pub const DEFAULT_ICON_THEME: &str = "vs-seti";
/// Sin iconos junto a los nombres.
pub const NO_ICON_THEME: &str = "none";

/// Dibujo de un icono de archivo.
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum FileIcon {
    /// Imagen SVG o PNG de una extensión.
    Image { path: String },
    /// Carácter de la fuente de Seti, que viaja con la app.
    Seti { glyph: String, argb: u32 },
}

#[derive(Deserialize)]
struct RawIconDefinition {
    #[serde(rename = "iconPath")]
    icon_path: Option<String>,
    #[serde(rename = "fontCharacter")]
    font_character: Option<String>,
    #[serde(rename = "fontColor")]
    font_color: Option<String>,
}

#[derive(Deserialize)]
struct RawIconThemeFile {
    #[serde(default, rename = "iconDefinitions")]
    icon_definitions: HashMap<String, RawIconDefinition>,
    #[serde(flatten)]
    dark: IconAssociations,
    #[serde(default)]
    light: IconAssociations,
}

/// Qué icono (por su id en `iconDefinitions`) toca a cada nombre.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct IconAssociations {
    file: Option<String>,
    folder: Option<String>,
    folder_expanded: Option<String>,
    file_names: HashMap<String, String>,
    file_extensions: HashMap<String, String>,
    folder_names: HashMap<String, String>,
    folder_names_expanded: HashMap<String, String>,
    language_ids: HashMap<String, String>,
}

impl IconAssociations {
    fn lowercase_names(mut self) -> Self {
        for map in [
            &mut self.file_names,
            &mut self.file_extensions,
            &mut self.folder_names,
            &mut self.folder_names_expanded,
            &mut self.language_ids,
        ] {
            *map = std::mem::take(map).into_iter().map(|(k, v)| (k.to_ascii_lowercase(), v)).collect();
        }
        self
    }
}

#[derive(Clone, Debug)]
pub struct LoadedIconTheme {
    pub name: String,
    icons: HashMap<String, FileIcon>,
    dark: IconAssociations,
    /// Con un tema claro mandan estas; lo que no digan se busca en las otras.
    light: IconAssociations,
}

impl LoadedIconTheme {
    fn empty(name: &str) -> Self {
        Self {
            name: name.to_owned(),
            icons: HashMap::new(),
            dark: IconAssociations::default(),
            light: IconAssociations::default(),
        }
    }

    fn seti() -> Result<Self, SyntaxError> {
        let parsed: RawIconThemeFile = serde_json::from_str(SETI_JSON)?;
        Ok(Self::from_raw(DEFAULT_ICON_THEME, parsed, seti_icon))
    }

    pub fn from_file(
        json_path: &Path,
        extension_root: &Path,
        display_name: &str,
    ) -> Result<Self, SyntaxError> {
        let raw_txt = fs::read_to_string(json_path).map_err(|e| SyntaxError::Io(e.to_string()))?;
        let parsed: RawIconThemeFile = serde_json::from_str(&strip_jsonc_comments(&raw_txt))?;

        let json_dir = json_path.parent().unwrap_or(extension_root);
        let canonical_root = fs::canonicalize(extension_root)
            .unwrap_or_else(|_| extension_root.to_path_buf());
        Ok(Self::from_raw(display_name, parsed, |def| {
            let path = resolve_safe_icon_path(json_dir, &canonical_root, def.icon_path.as_deref()?)?;
            Some(FileIcon::Image { path })
        }))
    }

    fn from_raw(
        name: &str,
        raw: RawIconThemeFile,
        icon: impl Fn(&RawIconDefinition) -> Option<FileIcon>,
    ) -> Self {
        Self {
            name: name.to_owned(),
            icons: raw.icon_definitions.iter().filter_map(|(id, def)| Some((id.clone(), icon(def)?))).collect(),
            dark: raw.dark.lowercase_names(),
            light: raw.light.lowercase_names(),
        }
    }

    pub fn resolve(
        &self,
        name: &str,
        is_dir: bool,
        is_expanded: bool,
        language_id: &str,
        light: bool,
    ) -> Option<&FileIcon> {
        let sets = [light.then_some(&self.light), Some(&self.dark)];
        let find = |id: &dyn Fn(&IconAssociations) -> Option<&String>| {
            sets.iter().flatten().find_map(|set| self.icons.get(id(set)?))
        };

        let lower_name = name.to_ascii_lowercase();
        if is_dir {
            return is_expanded
                .then(|| find(&|s| s.folder_names_expanded.get(&lower_name)))
                .flatten()
                .or_else(|| find(&|s| s.folder_names.get(&lower_name)))
                .or_else(|| is_expanded.then(|| find(&|s| s.folder_expanded.as_ref())).flatten())
                .or_else(|| find(&|s| s.folder.as_ref()));
        }

        // Las extensiones compuestas (`d.ts`, `test.tsx`) van antes que la última.
        let by_extension = || {
            lower_name
                .match_indices('.')
                .find_map(|(dot, _)| find(&|s| s.file_extensions.get(&lower_name[dot + 1..])))
        };
        find(&|s| s.file_names.get(&lower_name))
            .or_else(by_extension)
            .or_else(|| find(&|s| s.language_ids.get(&language_id.to_ascii_lowercase())))
            .or_else(|| find(&|s| s.file.as_ref()))
    }
}

/// `"\\E001"` en `iconDefinitions` es el código del carácter en hexadecimal.
fn seti_icon(def: &RawIconDefinition) -> Option<FileIcon> {
    let code = def.font_character.as_deref()?.trim_start_matches('\\');
    let glyph = u32::from_str_radix(code, 16).ok().and_then(char::from_u32)?.to_string();
    let argb = parse_vscode_hex_to_argb(def.font_color.as_deref()?).ok()?;
    Some(FileIcon::Seti { glyph, argb })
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
        let none = LoadedIconTheme::empty(NO_ICON_THEME);
        let seti = LoadedIconTheme::seti().unwrap_or_else(|_| LoadedIconTheme::empty(DEFAULT_ICON_THEME));
        Self {
            themes: [none, seti].into_iter().map(|t| (t.name.clone(), t)).collect(),
            active: DEFAULT_ICON_THEME.to_owned(),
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
            self.active = DEFAULT_ICON_THEME.to_owned();
        }
    }

    pub fn resolve(
        &self,
        name: &str,
        is_dir: bool,
        is_expanded: bool,
        language_id: &str,
        light: bool,
    ) -> Option<FileIcon> {
        self.themes.get(&self.active)?.resolve(name, is_dir, is_expanded, language_id, light).cloned()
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
        let image = |name: &str, is_dir, is_expanded, lang: &str| {
            match reg.resolve(name, is_dir, is_expanded, lang, false) {
                Some(FileIcon::Image { path }) => path,
                other => panic!("{name}: {other:?}"),
            }
        };

        assert!(image("Cargo.toml", false, false, "toml").ends_with("cargo.svg"));
        assert!(image("main.rs", false, false, "rust").ends_with("rust.svg"));
        assert!(image("notes.unknown", false, false, "plaintext").ends_with("default.svg"));
        assert!(image("src", true, false, "").ends_with("folder_src.svg"));
        assert!(image("src", true, true, "").ends_with("folder_src_open.svg"));
        // Escape fuera del directorio de la extensión queda bloqueado -> cae a `_file`.
        assert!(image("evil.txt", false, false, "").ends_with("default.svg"));
    }

    #[test]
    fn seti_paints_each_language_and_leaves_folders_bare() {
        let reg = IconThemeRegistry::new_with_builtins();
        assert_eq!(reg.active_name(), DEFAULT_ICON_THEME);
        let seti = |name: &str, lang: &str, light: bool| match reg.resolve(name, false, false, lang, light) {
            Some(FileIcon::Seti { glyph, argb }) => (glyph, argb),
            other => panic!("{name}: {other:?}"),
        };
        let unknown = seti("notas.xyz", "plaintext", false);
        for (name, lang) in [("main.rs", "rust"), ("app.py", "python"), ("index.ts", "typescript"), ("Dockerfile", "dockerfile")] {
            assert_ne!(seti(name, lang, false), unknown, "{name}");
        }
        // Con un tema claro es el mismo dibujo en un tono más oscuro.
        let (dark, light) = (seti("main.rs", "rust", false), seti("main.rs", "rust", true));
        assert_eq!(dark.0, light.0);
        assert_ne!(dark.1, light.1);
        assert_eq!(reg.resolve("src", true, true, "", false), None);
    }
}
