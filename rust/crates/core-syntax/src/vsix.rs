//! Safe passive `.vsix` importer (Rule R-10): extracts only themes, grammars,
//! fonts, and icons while rejecting path traversal, zip bombs, and all executable/JS files.

use crate::theme::ThemeRegistry;
use crate::SyntaxError;
use serde::Deserialize;
use std::fs;
use std::io::{Cursor, Read};
use std::path::{Component, Path, PathBuf};
use zip::ZipArchive;

const MAX_COMPRESSED_BYTES: usize = 25 * 1024 * 1024;
const MAX_UNCOMPRESSED_BYTES: usize = 50 * 1024 * 1024;
const MAX_ZIP_ENTRIES: usize = 2000;

#[derive(Deserialize)]
struct VsixPackageJson {
    name: Option<String>,
    #[serde(rename = "displayName")]
    display_name: Option<String>,
    version: Option<String>,
    contributes: Option<VsixContributes>,
}

#[derive(Deserialize)]
struct VsixContributes {
    #[serde(default)]
    themes: Vec<VsixThemeEntry>,
    #[serde(default)]
    grammars: Vec<VsixGrammarEntry>,
    #[serde(default, rename = "iconThemes")]
    icon_themes: Vec<VsixIconThemeEntry>,
}

#[derive(Deserialize)]
struct VsixIconThemeEntry {
    id: Option<String>,
    label: Option<String>,
    path: String,
}

#[derive(Deserialize)]
struct VsixThemeEntry {
    label: Option<String>,
    path: String,
}

#[derive(Deserialize)]
struct VsixGrammarEntry {
    language: Option<String>,
    path: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VsixIconThemeRef {
    pub label: String,
    pub json_path: String,
    pub ext_root: String,
}

/// Summary returned after safely importing passive VS Code assets from a `.vsix`.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VsixImportReport {
    pub extension_name: String,
    pub imported_themes: Vec<String>,
    pub imported_grammars: Vec<String>,
    pub imported_icon_themes: Vec<String>,
    pub ignored_scripts_count: u32,
    pub theme_paths: Vec<String>,
    pub icon_theme_refs: Vec<VsixIconThemeRef>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct InstalledExtensionInfo {
    pub slug: String,
    pub extension_name: String,
    pub version: String,
    pub themes: Vec<String>,
    pub theme_paths: Vec<String>,
    pub grammars: Vec<String>,
    pub icon_themes: Vec<String>,
    pub icon_theme_refs: Vec<VsixIconThemeRef>,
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

    let pkg: VsixPackageJson = match package_json_bytes {
        Some(raw) => serde_json::from_slice(&raw)
            .map_err(|e| SyntaxError::VsixSecurity(format!("invalid package.json: {e}")))?,
        None => {
            return Err(SyntaxError::VsixSecurity(
                "missing extension/package.json in VSIX".to_owned(),
            ));
        }
    };

    let ext_name = pkg
        .display_name
        .or(pkg.name)
        .unwrap_or_else(|| "imported-vsix".to_owned());
    let slug: String = ext_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() { c.to_ascii_lowercase() } else { '_' })
        .collect();
    let ext_dir = dest_dir.join(slug);
    fs::create_dir_all(&ext_dir).map_err(|e| SyntaxError::Io(e.to_string()))?;

    for (rel_path, bytes) in &staged_files {
        let out_path = ext_dir.join(rel_path);
        if let Some(parent) = out_path.parent() {
            fs::create_dir_all(parent).map_err(|e| SyntaxError::Io(e.to_string()))?;
        }
        fs::write(&out_path, bytes).map_err(|e| SyntaxError::Io(e.to_string()))?;
    }

    let mut imported_themes = Vec::new();
    let mut theme_paths = Vec::new();
    let mut imported_grammars = Vec::new();
    let mut imported_icon_themes = Vec::new();
    let mut icon_theme_refs = Vec::new();

    if let Some(contributes) = pkg.contributes {
        for t in contributes.themes {
            let clean_rel = normalize_manifest_rel_path(&t.path)?;
            let candidate = ext_dir.join("extension").join(&clean_rel);
            let theme_file = if candidate.is_file() {
                candidate
            } else {
                ext_dir.join(&clean_rel)
            };
            if theme_file.is_file() {
                let parsed = ThemeRegistry::load_from_file(&theme_file, t.label.as_deref())?;
                imported_themes.push(parsed.name);
                theme_paths.push(theme_file.to_string_lossy().into_owned());
            }
        }
        for g in contributes.grammars {
            let clean_rel = normalize_manifest_rel_path(&g.path)?;
            let candidate = ext_dir.join("extension").join(&clean_rel);
            if candidate.is_file() || ext_dir.join(&clean_rel).is_file() {
                imported_grammars.push(g.language.unwrap_or_else(|| clean_rel.to_string_lossy().into_owned()));
            }
        }
        for ic in contributes.icon_themes {
            let clean_rel = normalize_manifest_rel_path(&ic.path)?;
            let candidate = ext_dir.join("extension").join(&clean_rel);
            let icon_file = if candidate.is_file() {
                candidate
            } else {
                ext_dir.join(&clean_rel)
            };
            if icon_file.is_file() {
                let label = ic
                    .label
                    .or(ic.id)
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| ext_name.clone());
                imported_icon_themes.push(label.clone());
                icon_theme_refs.push(VsixIconThemeRef {
                    label,
                    json_path: icon_file.to_string_lossy().into_owned(),
                    ext_root: ext_dir.to_string_lossy().into_owned(),
                });
            }
        }
    }

    Ok(VsixImportReport {
        extension_name: ext_name,
        imported_themes,
        imported_grammars,
        imported_icon_themes,
        ignored_scripts_count,
        theme_paths,
        icon_theme_refs,
    })
}

pub fn scan_installed_extensions(storage_dir: &Path) -> Vec<InstalledExtensionInfo> {
    let Ok(rd) = fs::read_dir(storage_dir) else {
        return Vec::new();
    };
    let mut installed = Vec::new();
    for entry in rd.flatten() {
        let ext_dir = entry.path();
        if !ext_dir.is_dir() {
            continue;
        }
        let slug = entry.file_name().to_string_lossy().into_owned();
        let pkg_path = if ext_dir.join("extension/package.json").is_file() {
            ext_dir.join("extension/package.json")
        } else if ext_dir.join("package.json").is_file() {
            ext_dir.join("package.json")
        } else {
            continue;
        };

        let Ok(raw_pkg) = fs::read(&pkg_path) else {
            continue;
        };
        let Ok(pkg) = serde_json::from_slice::<VsixPackageJson>(&raw_pkg) else {
            continue;
        };

        let extension_name = pkg
            .display_name
            .or(pkg.name)
            .unwrap_or_else(|| slug.clone());
        let version = pkg.version.unwrap_or_else(|| "0.0.0".to_owned());

        let mut themes = Vec::new();
        let mut theme_paths = Vec::new();
        let mut grammars = Vec::new();
        let mut icon_themes = Vec::new();
        let mut icon_theme_refs = Vec::new();

        if let Some(contributes) = pkg.contributes {
            for t in contributes.themes {
                let Ok(clean_rel) = normalize_manifest_rel_path(&t.path) else {
                    continue;
                };
                let candidate = ext_dir.join("extension").join(&clean_rel);
                let theme_file = if candidate.is_file() {
                    candidate
                } else {
                    ext_dir.join(&clean_rel)
                };
                if theme_file.is_file() {
                    if let Ok(parsed) = ThemeRegistry::load_from_file(&theme_file, t.label.as_deref()) {
                        themes.push(parsed.name);
                        theme_paths.push(theme_file.to_string_lossy().into_owned());
                    }
                }
            }
            for g in contributes.grammars {
                let Ok(clean_rel) = normalize_manifest_rel_path(&g.path) else {
                    continue;
                };
                let candidate = ext_dir.join("extension").join(&clean_rel);
                if candidate.is_file() || ext_dir.join(&clean_rel).is_file() {
                    grammars.push(g.language.unwrap_or_else(|| clean_rel.to_string_lossy().into_owned()));
                }
            }
            for ic in contributes.icon_themes {
                let Ok(clean_rel) = normalize_manifest_rel_path(&ic.path) else {
                    continue;
                };
                let candidate = ext_dir.join("extension").join(&clean_rel);
                let icon_file = if candidate.is_file() {
                    candidate
                } else {
                    ext_dir.join(&clean_rel)
                };
                if icon_file.is_file() {
                    let label = ic
                        .label
                        .or(ic.id)
                        .filter(|s| !s.trim().is_empty())
                        .unwrap_or_else(|| extension_name.clone());
                    icon_themes.push(label.clone());
                    icon_theme_refs.push(VsixIconThemeRef {
                        label,
                        json_path: icon_file.to_string_lossy().into_owned(),
                        ext_root: ext_dir.to_string_lossy().into_owned(),
                    });
                }
            }
        }

        installed.push(InstalledExtensionInfo {
            slug,
            extension_name,
            version,
            themes,
            theme_paths,
            grammars,
            icon_themes,
            icon_theme_refs,
        });
    }
    installed.sort_by(|a, b| a.extension_name.to_lowercase().cmp(&b.extension_name.to_lowercase()));
    installed
}

pub fn uninstall_extension_dir(storage_dir: &Path, slug: &str) -> Result<(), SyntaxError> {
    if slug.is_empty()
        || !slug
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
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
    if file_name == "package.json" {
        return true;
    }
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    matches!(
        ext.as_str(),
        "json" | "tmlanguage" | "plist" | "sublime-syntax" | "svg" | "png" | "ttf" | "woff" | "woff2"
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
