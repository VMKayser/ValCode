//! Safe passive `.vsix` importer (Rule R-10): extracts only themes, grammars,
//! fonts, and icons while rejecting path traversal, zip bombs, and all executable/JS files.

use crate::extension_settings::{contributed_settings, ExtensionSetting};
use crate::manifest::{contributed_grammars, contributed_languages, contributed_snippets, list_of, localized_manifest, text_of, ContributedLanguage};
use crate::textmate::{ContributedFile, GrammarSource};
use crate::SnippetSource;
use crate::theme::{ThemeRegistry, WorkbenchThemeColors};
use crate::SyntaxError;
use core_l10n::t;
use serde_json::Value;
use std::fs;
use std::io::{Read, Seek};
use std::path::{Component, Path, PathBuf};
use zip::ZipArchive;

const MAX_PACKAGE_BYTES: u64 = 100 * 1024 * 1024;
/// De lo que se guarda, ya descomprimido.
const MAX_EXTRACTED_BYTES: u64 = 50 * 1024 * 1024;
/// Pyright trae casi cinco mil, y de ellos aquí se usan unos pocos.
const MAX_ZIP_ENTRIES: usize = 20_000;
const STAGING_PREFIX: &str = ".preparando-";

/// Un tema de iconos y dónde está.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VsixIconThemeRef {
    pub label: String,
    pub json_path: String,
    pub ext_root: String,
}

/// Una extensión instalada: lo que se sabe de ella y lo que ValCode puede usar.
#[derive(Clone, Debug)]
pub struct InstalledExtensionInfo {
    /// Su carpeta dentro del almacén.
    pub slug: String,
    /// `editor.nombre`, como en la tienda.
    pub id: String,
    pub name: String,
    pub publisher: String,
    pub version: String,
    pub description: String,
    /// Carpeta con su `package.json`, su README y sus recursos.
    pub files_dir: PathBuf,
    pub themes: Vec<WorkbenchThemeColors>,
    pub grammars: Vec<GrammarSource>,
    pub languages: Vec<ContributedLanguage>,
    pub snippets: Vec<SnippetSource>,
    pub icon_themes: Vec<VsixIconThemeRef>,
    pub settings: Vec<ExtensionSetting>,
}

/// Summary returned after safely importing passive VS Code assets from a `.vsix`.
#[derive(Clone, Debug)]
pub struct VsixImportReport {
    pub extension: InstalledExtensionInfo,
    pub ignored_scripts_count: u32,
}

pub fn import_vsix_file(vsix_path: &Path, dest_dir: &Path) -> Result<VsixImportReport, SyntaxError> {
    let io = |e: std::io::Error| SyntaxError::Io(e.to_string());
    let file = fs::File::open(vsix_path).map_err(io)?;
    if file.metadata().map_err(io)?.len() > MAX_PACKAGE_BYTES {
        return Err(rejected(t!("pesa más de 100 MB")));
    }
    import_vsix(file, dest_dir)
}

fn rejected(why: impl Into<String>) -> SyntaxError {
    SyntaxError::VsixSecurity(why.into())
}

pub fn import_vsix(package: impl Read + Seek, dest_dir: &Path) -> Result<VsixImportReport, SyntaxError> {
    let mut archive = ZipArchive::new(package).map_err(|e| rejected(t!("el archivo está dañado ({0})", e)))?;
    if archive.len() > MAX_ZIP_ENTRIES {
        return Err(rejected(t!("trae más de 20.000 archivos")));
    }

    // Primero se mira todo lo que trae, sin descomprimir ni escribir nada.
    let mut ignored_scripts_count = 0u32;
    let mut wanted: Vec<(usize, PathBuf)> = Vec::new();
    for index in 0..archive.len() {
        let entry = archive.by_index(index).map_err(|e| rejected(t!("el archivo está dañado ({0})", e)))?;
        let path = sanitize_relative_zip_path(entry.name())?;
        if entry.is_dir() {
            continue;
        }
        if entry.unix_mode().is_some_and(|mode| mode & 0o170000 == 0o120000) {
            return Err(rejected(t!("contiene enlaces simbólicos")));
        }
        if is_allowed_passive_asset(&path) {
            wanted.push((index, path));
        } else if is_script_or_binary(&path) {
            ignored_scripts_count += 1;
        }
    }

    let mut left = MAX_EXTRACTED_BYTES;
    let mut extract = |index: usize| -> Result<Vec<u8>, SyntaxError> {
        let entry = archive.by_index(index).map_err(|e| rejected(t!("el archivo está dañado ({0})", e)))?;
        let mut bytes = Vec::new();
        entry.take(left + 1).read_to_end(&mut bytes).map_err(|e| SyntaxError::Io(e.to_string()))?;
        left = left.checked_sub(bytes.len() as u64).ok_or_else(|| rejected(t!("ocupa más de 50 MB una vez instalada")))?;
        Ok(bytes)
    };

    let manifest_index = ["extension/package.json", "package.json"]
        .iter()
        .find_map(|name| wanted.iter().find(|(_, path)| path == Path::new(name)))
        .map(|(index, _)| *index)
        .ok_or_else(|| rejected(t!("no es una extensión de VS Code: falta package.json")))?;
    let manifest: Value =
        serde_json::from_slice(&extract(manifest_index)?).map_err(|e| rejected(t!("su package.json no se entiende ({0})", e)))?;
    let slug: String = extension_id(&manifest, "imported-vsix")
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || matches!(c, '.' | '-') { c.to_ascii_lowercase() } else { '_' })
        .collect();
    let slug = slug.trim_start_matches('.').replace("..", "_");

    // Se prepara aparte: si algo falla a medias, la versión instalada sigue entera.
    let io = |e: std::io::Error| SyntaxError::Io(e.to_string());
    let staging = dest_dir.join(format!("{STAGING_PREFIX}{slug}"));
    if staging.exists() {
        fs::remove_dir_all(&staging).map_err(io)?;
    }
    let mut prepare = || {
        for (index, path) in &wanted {
            let out_path = staging.join(path);
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent).map_err(io)?;
            }
            fs::write(&out_path, extract(*index)?).map_err(io)?;
        }
        read_extension(&staging, &slug).ok_or_else(|| rejected(t!("su package.json no se entiende")))
    };
    let incoming = match prepare() {
        Ok(extension) => extension,
        Err(e) => {
            let _ = fs::remove_dir_all(&staging);
            return Err(e);
        }
    };
    // La versión anterior pudo quedar en una carpeta con otro nombre.
    for old in scan_installed_extensions(dest_dir) {
        if old.id.eq_ignore_ascii_case(&incoming.id) {
            uninstall_extension_dir(dest_dir, &old.slug)?;
        }
    }
    let ext_dir = dest_dir.join(&slug);
    if ext_dir.exists() {
        fs::remove_dir_all(&ext_dir).map_err(io)?;
    }
    fs::rename(&staging, &ext_dir).map_err(io)?;

    let extension = read_extension(&ext_dir, &slug)
        .ok_or_else(|| SyntaxError::Io(t!("no se puede leer {0}", ext_dir.display())))?;
    Ok(VsixImportReport { extension, ignored_scripts_count })
}

pub fn scan_installed_extensions(storage_dir: &Path) -> Vec<InstalledExtensionInfo> {
    let Ok(entries) = fs::read_dir(storage_dir) else {
        return Vec::new();
    };
    let mut installed: Vec<InstalledExtensionInfo> = entries
        .flatten()
        .filter_map(|entry| {
            let slug = entry.file_name().to_string_lossy().into_owned();
            if slug.starts_with(STAGING_PREFIX) {
                return None;
            }
            read_extension(&entry.path(), &slug)
        })
        .collect();
    installed.sort_by_key(|ext| ext.name.to_lowercase());
    installed
}

/// `editor.nombre`; una extensión sin editor es solo su nombre.
fn extension_id(manifest: &Value, fallback: &str) -> String {
    let name = text_of(manifest, "name").unwrap_or_else(|| fallback.to_owned());
    match text_of(manifest, "publisher") {
        Some(publisher) => format!("{publisher}.{name}"),
        None => name,
    }
}

/// Lee una extensión ya extraída. Un recurso roto se salta: no invalida los demás.
fn read_extension(ext_dir: &Path, slug: &str) -> Option<InstalledExtensionInfo> {
    let files_dir = [ext_dir.join("extension"), ext_dir.to_owned()]
        .into_iter()
        .find(|dir| dir.join("package.json").is_file())?;
    let read = |name: &str| fs::read_to_string(files_dir.join(name)).ok();
    let own_language = format!("package.nls.{}.json", core_l10n::language());
    let strings: Vec<String> = [own_language.as_str(), "package.nls.json"].into_iter().filter_map(read).collect();
    let manifest = localized_manifest(&read("package.json")?, &strings).ok()?;
    let contributes = manifest.get("contributes").unwrap_or(&Value::Null);
    let resource = |entry: &Value| {
        let path = files_dir.join(normalize_manifest_rel_path(&text_of(entry, "path")?).ok()?);
        path.is_file().then_some(path)
    };

    let id = extension_id(&manifest, slug);
    let name = text_of(&manifest, "displayName").or_else(|| text_of(&manifest, "name")).unwrap_or_else(|| slug.to_owned());
    let themes = list_of(contributes, "themes")
        .iter()
        .filter_map(|entry| {
            let (label, base) = (text_of(entry, "label"), text_of(entry, "uiTheme"));
            ThemeRegistry::load_from_extension(&resource(entry)?, &files_dir, label.as_deref(), base.as_deref()).ok()
        })
        .collect();
    let locate = |path: &str| {
        let path = files_dir.join(normalize_manifest_rel_path(path).ok()?);
        path.is_file().then_some(ContributedFile::Path(path))
    };
    let grammars = contributed_grammars(contributes, &locate);
    let snippets = contributed_snippets(contributes, &name, &locate);
    let languages = contributed_languages(contributes, &|path| read(normalize_manifest_rel_path(path).ok()?.to_str()?));
    let icon_themes = list_of(contributes, "iconThemes")
        .iter()
        .filter_map(|entry| {
            Some(VsixIconThemeRef {
                json_path: resource(entry)?.to_string_lossy().into_owned(),
                ext_root: ext_dir.to_string_lossy().into_owned(),
                label: text_of(entry, "label").or_else(|| text_of(entry, "id")).unwrap_or_else(|| name.clone()),
            })
        })
        .collect();

    let settings = contributed_settings(contributes, &id, &name);

    Some(InstalledExtensionInfo {
        slug: slug.to_owned(),
        publisher: text_of(&manifest, "publisher").unwrap_or_default(),
        version: text_of(&manifest, "version").unwrap_or_else(|| "0.0.0".to_owned()),
        description: text_of(&manifest, "description").unwrap_or_default(),
        id,
        name,
        files_dir,
        themes,
        grammars,
        languages,
        snippets,
        icon_themes,
        settings,
    })
}

pub fn uninstall_extension_dir(storage_dir: &Path, slug: &str) -> Result<(), SyntaxError> {
    if slug.is_empty()
        || slug.starts_with('.')
        || !slug
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.'))
    {
        return Err(SyntaxError::VsixSecurity(t!("nombre de extensión no válido: {0}", slug)));
    }
    let target = storage_dir.join(slug);
    if target.is_dir() {
        fs::remove_dir_all(&target).map_err(|e| SyntaxError::Io(e.to_string()))?;
    }
    Ok(())
}

fn normalize_manifest_rel_path(raw: &str) -> Result<PathBuf, SyntaxError> {
    let trimmed = raw.trim().trim_start_matches("./");
    sanitize_relative_zip_path(trimmed)
}

fn sanitize_relative_zip_path(name: &str) -> Result<PathBuf, SyntaxError> {
    if name.contains('\0') || name.contains('\\') || name.starts_with('/') {
        return Err(SyntaxError::VsixSecurity(t!("contiene una ruta no válida: {0}", name)));
    }
    let path = Path::new(name);
    let mut clean = PathBuf::new();
    for comp in path.components() {
        match comp {
            Component::Normal(part) => clean.push(part),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(SyntaxError::VsixSecurity(t!("contiene una ruta que se sale de su carpeta: {0}", name)));
            }
        }
    }
    Ok(clean)
}

fn is_allowed_passive_asset(path: &Path) -> bool {
    let file_name = path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    if matches!(file_name.as_str(), "package.json" | "readme.md" | "changelog.md") {
        return true;
    }
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    matches!(
        ext.as_str(),
        "json" | "code-snippets" | "tmlanguage" | "plist" | "sublime-syntax" | "svg" | "png" | "ttf" | "woff" | "woff2"
    )
}

fn is_script_or_binary(path: &Path) -> bool {
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    matches!(
        ext.as_str(),
        "js" | "mjs" | "cjs" | "ts" | "wasm" | "node" | "so" | "dll" | "exe" | "sh" | "bat"
    )
}
