//! Safe passive `.vsix` importer (Rule R-10): extracts only themes, grammars,
//! fonts, and icons while rejecting path traversal, zip bombs, and all executable/JS files.

use crate::extension_settings::{contributed_settings, ExtensionSetting};
use crate::manifest::{contributed_grammars, contributed_languages, contributed_snippets, list_of, localized_manifest, text_of, ContributedLanguage};
use crate::textmate::{ContributedFile, GrammarSource};
use crate::SnippetSource;
use crate::theme::{ThemeRegistry, WorkbenchThemeColors};
use crate::SyntaxError;
use serde_json::Value;
use std::fs;
use std::io::{Cursor, Read};
use std::path::{Component, Path, PathBuf};
use zip::ZipArchive;

const MAX_COMPRESSED_BYTES: usize = 25 * 1024 * 1024;
const MAX_UNCOMPRESSED_BYTES: usize = 50 * 1024 * 1024;
const MAX_ZIP_ENTRIES: usize = 2000;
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
    let bytes = fs::read(vsix_path).map_err(|e| SyntaxError::Io(e.to_string()))?;
    import_vsix_bytes(&bytes, dest_dir)
}

pub fn import_vsix_bytes(data: &[u8], dest_dir: &Path) -> Result<VsixImportReport, SyntaxError> {
    if data.len() > MAX_COMPRESSED_BYTES {
        return Err(SyntaxError::VsixSecurity(
            "VSIX exceeds 25 MiB compressed limit".to_owned(),
        ));
    }
    if !data.starts_with(b"PK\x03\x04") {
        return Err(SyntaxError::VsixSecurity("invalid ZIP header in VSIX".to_owned()));
    }

    let cursor = Cursor::new(data);
    let mut archive = ZipArchive::new(cursor)
        .map_err(|e| SyntaxError::VsixSecurity(format!("corrupt VSIX archive: {e}")))?;

    if archive.len() > MAX_ZIP_ENTRIES {
        return Err(SyntaxError::VsixSecurity(
            "VSIX exceeds 2000 entry limit".to_owned(),
        ));
    }

    fs::create_dir_all(dest_dir).map_err(|e| SyntaxError::Io(e.to_string()))?;

    let mut total_uncompressed = 0usize;
    let mut ignored_scripts_count = 0u32;
    let mut package_json_bytes: Option<Vec<u8>> = None;
    let mut staged_files: Vec<(PathBuf, Vec<u8>)> = Vec::new();

    for idx in 0..archive.len() {
        let mut entry = archive
            .by_index(idx)
            .map_err(|e| SyntaxError::VsixSecurity(format!("bad VSIX entry: {e}")))?;

        let rel_path = sanitize_relative_zip_path(entry.name())?;
        if entry.is_dir() {
            continue;
        }
        if entry.unix_mode().map(|m| (m & 0o170000) == 0o120000).unwrap_or(false) {
            return Err(SyntaxError::VsixSecurity("symlinks forbidden in VSIX".to_owned()));
        }

        if !is_allowed_passive_asset(&rel_path) {
            if is_script_or_binary(&rel_path) {
                ignored_scripts_count += 1;
            }
            continue;
        }

        let mut buf = Vec::new();
        let mut chunk = [0u8; 8192];
        loop {
            let n = entry
                .read(&mut chunk)
                .map_err(|e| SyntaxError::Io(e.to_string()))?;
            if n == 0 {
                break;
            }
            total_uncompressed += n;
            if total_uncompressed > MAX_UNCOMPRESSED_BYTES {
                return Err(SyntaxError::VsixSecurity(
                    "VSIX exceeds 50 MiB uncompressed limit".to_owned(),
                ));
            }
            buf.extend_from_slice(&chunk[..n]);
        }

        if rel_path == Path::new("extension/package.json") || rel_path == Path::new("package.json") {
            package_json_bytes = Some(buf.clone());
        }
        staged_files.push((rel_path, buf));
    }

    let raw_manifest = package_json_bytes.ok_or_else(|| {
        SyntaxError::VsixSecurity("missing extension/package.json in VSIX".to_owned())
    })?;
    let manifest: Value = serde_json::from_slice(&raw_manifest)
        .map_err(|e| SyntaxError::VsixSecurity(format!("invalid package.json: {e}")))?;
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
    for (rel_path, bytes) in &staged_files {
        let out_path = staging.join(rel_path);
        if let Some(parent) = out_path.parent() {
            fs::create_dir_all(parent).map_err(io)?;
        }
        fs::write(&out_path, bytes).map_err(io)?;
    }
    let incoming = read_extension(&staging, &slug).ok_or_else(|| {
        SyntaxError::VsixSecurity("unreadable package.json in VSIX".to_owned())
    })?;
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
        .ok_or_else(|| SyntaxError::Io(format!("cannot read {}", ext_dir.display())))?;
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
    let strings: Vec<String> = ["package.nls.es.json", "package.nls.json"].into_iter().filter_map(read).collect();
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
        return Err(SyntaxError::VsixSecurity(format!(
            "invalid extension slug: {slug}"
        )));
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
        return Err(SyntaxError::VsixSecurity(format!(
            "unsafe path in VSIX: {name}"
        )));
    }
    let path = Path::new(name);
    let mut clean = PathBuf::new();
    for comp in path.components() {
        match comp {
            Component::Normal(part) => clean.push(part),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(SyntaxError::VsixSecurity(format!(
                    "path traversal detected in VSIX: {name}"
                )));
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
