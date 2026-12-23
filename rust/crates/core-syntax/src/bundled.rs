//! Los lenguajes, gramáticas y temas que VS Code trae de fábrica; los prepara `scripts/update-vscode-assets.py`.

use crate::manifest::{contributed_grammars, contributed_languages, contributed_snippets};
use crate::{ContributedFile, ContributedLanguage, GrammarSource, SnippetSource};
use serde_json::Value;
use std::io::{Cursor, Read};
use std::sync::OnceLock;
use zip::ZipArchive;

static ARCHIVE: &[u8] = include_bytes!("../../../../assets/vscode/vscode.zip");

pub fn read(name: &str) -> Option<Vec<u8>> {
    let mut archive = ZipArchive::new(Cursor::new(ARCHIVE)).ok()?;
    let mut bytes = Vec::new();
    archive.by_name(name).ok()?.read_to_end(&mut bytes).ok()?;
    Some(bytes)
}

/// Un `package.json` con lo que aportan todas las extensiones de fábrica.
fn manifest() -> &'static Value {
    static MANIFEST: OnceLock<Value> = OnceLock::new();
    MANIFEST.get_or_init(|| read("package.json").and_then(|bytes| serde_json::from_slice(&bytes).ok()).unwrap_or(Value::Null))
}

pub fn grammars() -> Vec<GrammarSource> {
    contributed_grammars(manifest(), &|path| Some(ContributedFile::Bundled(path.to_owned())))
}

/// Un tema de fábrica, con su nombre en `settings.json`.
pub struct BundledTheme {
    pub name: &'static str,
    /// `vs` o `vs-dark`.
    pub base: &'static str,
    path: &'static str,
}

impl BundledTheme {
    pub fn read(&self) -> Option<Vec<u8>> {
        read(self.path)
    }
}

pub fn themes() -> impl Iterator<Item = BundledTheme> {
    manifest()["themes"].as_array().into_iter().flatten().filter_map(|theme| {
        Some(BundledTheme { name: theme["label"].as_str()?, base: theme["uiTheme"].as_str()?, path: theme["path"].as_str()? })
    })
}

pub fn bundled_snippets() -> Vec<SnippetSource> {
    contributed_snippets(manifest(), "", &|path| Some(ContributedFile::Bundled(path.to_owned())))
}

pub fn bundled_languages() -> Vec<ContributedLanguage> {
    contributed_languages(manifest(), &|path| String::from_utf8(read(path)?).ok())
}
