//! Declarative multi-language registry loaded from `languages.toml` (Rule R-08).

pub mod configuration;

use configuration::LanguageConfiguration;
use serde::Deserialize;
use std::path::Path;
use std::sync::Arc;
use thiserror::Error;

const BUILTIN_LANGUAGES_TOML: &str = include_str!("../../../../assets/languages/languages.toml");

/// Highlighting/AST tier used for a language.
#[derive(Copy, Clone, Debug, Eq, PartialEq, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum LanguageTier {
    TreeSitter,
    Textmate,
}

impl LanguageTier {
    pub fn as_str(self) -> &'static str {
        match self {
            LanguageTier::TreeSitter => "tree-sitter",
            LanguageTier::Textmate => "textmate",
        }
    }
}

/// Optional Debug Adapter Protocol configuration for Termux-backed debugging.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct DapConfig {
    pub command: String,
    #[serde(default)]
    pub args: Vec<String>,
    pub adapter_id: String,
    #[serde(default)]
    pub termux_install: Option<String>,
}

/// Optional Language Server Protocol configuration for Termux-backed intelligence.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct LspConfig {
    pub command: String,
    #[serde(default)]
    pub args: Vec<String>,
    #[serde(default)]
    pub root_markers: Vec<String>,
    #[serde(default)]
    pub termux_install: Option<String>,
}

/// Declarative definition of a single programming or markup language.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct LanguageDefinition {
    pub id: String,
    pub name: String,
    pub tier: LanguageTier,
    #[serde(default)]
    pub extensions: Vec<String>,
    #[serde(default)]
    pub filenames: Vec<String>,
    #[serde(default)]
    pub shebangs: Vec<String>,
    #[serde(default)]
    pub comment_line: String,
    #[serde(default = "default_tab_size")]
    pub tab_size: u8,
    #[serde(default = "default_insert_spaces")]
    pub insert_spaces: bool,
    #[serde(default)]
    pub lsp: Option<LspConfig>,
    #[serde(default)]
    pub dap: Option<DapConfig>,
    /// Cómo se escribe en él, si VS Code o una extensión lo dicen.
    #[serde(skip)]
    pub configuration: Option<Arc<LanguageConfiguration>>,
}

fn default_tab_size() -> u8 {
    4
}

fn default_insert_spaces() -> bool {
    true
}

#[derive(Deserialize)]
struct LanguagesFile {
    language: Vec<LanguageDefinition>,
}

/// Errors loading or validating language definitions.
#[derive(Debug, Error)]
pub enum LanguageError {
    #[error("failed to parse languages.toml: {0}")]
    InvalidToml(#[from] toml::de::Error),
}

/// In-memory catalog of known languages and their detection rules.
#[derive(Clone, Debug)]
pub struct LanguageRegistry {
    /// Los de `builtin` y, detrás, los de las extensiones.
    languages: Vec<LanguageDefinition>,
    builtin: Vec<LanguageDefinition>,
}

/// Cómo llama VS Code a los lenguajes que `languages.toml` nombra de otra manera.
const VSCODE_IDS: &[(&str, &str)] = &[
    ("javascriptreact", "jsx"),
    ("jsonc", "json"),
    ("shellscript", "bash"),
    ("typescriptreact", "tsx"),
];

/// El identificador de ValCode para un lenguaje de VS Code.
pub fn canonical_id(vscode_id: &str) -> &str {
    VSCODE_IDS.iter().find(|(id, _)| *id == vscode_id).map_or(vscode_id, |(_, id)| id)
}

/// Lo contrario: como se lo dicen los servidores de lenguaje.
pub fn vscode_id(id: &str) -> &str {
    VSCODE_IDS.iter().find(|(_, known)| *known == id && id != "json").map_or(id, |(vscode, _)| vscode)
}

impl LanguageRegistry {
    /// Parses the embedded `assets/languages/languages.toml` catalog.
    pub fn builtin() -> Result<Self, LanguageError> {
        Self::from_toml_str(BUILTIN_LANGUAGES_TOML)
    }

    /// Parses a TOML string matching the `[[language]]` schema.
    pub fn from_toml_str(raw: &str) -> Result<Self, LanguageError> {
        let parsed: LanguagesFile = toml::from_str(raw)?;
        Ok(Self { languages: parsed.language.clone(), builtin: parsed.language })
    }

    /// Añade lenguajes que vienen con ValCode sin estar en `languages.toml`.
    pub fn add_builtin(&mut self, languages: Vec<LanguageDefinition>) {
        self.set_contributed(languages, &[]);
        self.builtin = self.languages.clone();
    }

    /// Añade los lenguajes de las extensiones, en lugar de los que hubiera. `colored` son los que
    /// traen gramática: solo esos se quedan con archivos que ya eran de otro lenguaje.
    pub fn set_contributed(&mut self, contributed: Vec<LanguageDefinition>, colored: &[String]) {
        self.languages = self.builtin.clone();
        for mut language in contributed {
            if language.id == "plaintext" {
                continue;
            }
            let is_known = self.languages.iter().any(|l| l.id == language.id);
            if is_known || !colored.contains(&language.id) {
                language.extensions.retain(|ext| !self.languages.iter().any(|l| has_extension(l, ext)));
                language.filenames.retain(|name| !self.languages.iter().any(|l| l.filenames.contains(name)));
            }
            match self.languages.iter_mut().find(|l| l.id == language.id) {
                Some(known) => {
                    known.extensions.append(&mut language.extensions);
                    known.filenames.append(&mut language.filenames);
                    known.configuration = match (known.configuration.take(), language.configuration) {
                        (Some(before), Some(own)) => Some(Arc::new(before.extended_with(&own))),
                        (before, own) => own.or(before),
                    };
                    if known.comment_line.is_empty() {
                        known.comment_line = language.comment_line;
                    }
                }
                None => self.languages.push(language),
            }
        }
    }

    pub fn all(&self) -> &[LanguageDefinition] {
        &self.languages
    }

    pub fn by_id(&self, id: &str) -> Option<&LanguageDefinition> {
        self.languages.iter().find(|l| l.id == id)
    }

    /// Cómo se escribe en un lenguaje, aunque no se sepa nada de él.
    pub fn configuration(&self, id: &str) -> &LanguageConfiguration {
        match self.by_id(id) {
            Some(language) => language.configuration.as_deref().unwrap_or(LanguageConfiguration::basic()),
            None => LanguageConfiguration::plain_text(),
        }
    }

    /// El primero que cumple, con los de las extensiones por delante: para eso se instalaron.
    fn find(&self, matches: impl Fn(&LanguageDefinition) -> bool) -> Option<&LanguageDefinition> {
        let (builtin, contributed) = self.languages.split_at(self.builtin.len());
        contributed.iter().rev().chain(builtin).find(|l| matches(l))
    }

    /// El lenguaje que alguien llama `name`, como en ```` ```js ```` : por su id, su nombre, una
    /// extensión de sus archivos o el programa que lo ejecuta.
    pub fn named(&self, name: &str) -> Option<&LanguageDefinition> {
        let id = canonical_id(name);
        self.find(|l| l.id.eq_ignore_ascii_case(id))
            .or_else(|| self.find(|l| l.name.eq_ignore_ascii_case(name)))
            .or_else(|| self.find(|l| has_extension(l, name)))
            .or_else(|| self.find(|l| l.shebangs.iter().any(|program| program == name)))
    }

    /// Detects a language id using deterministic precedence:
    /// exact filename > longest extension > first-line shebang > `"plaintext"`.
    pub fn detect(&self, filename: &str, first_line: Option<&str>) -> &str {
        let basename = Path::new(filename)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(filename);

        if let Some(lang) = self
            .find(|l| l.filenames.iter().any(|f| f == basename))
        {
            return &lang.id;
        }

        // De `vista.html.erb` se prueba `html.erb` y luego `erb`.
        let suffixes = basename.match_indices('.').filter(|(at, _)| *at > 0).map(|(at, _)| &basename[at + 1..]);
        for suffix in suffixes {
            if let Some(lang) = self.find(|l| has_extension(l, suffix)) {
                return &lang.id;
            }
        }

        if let Some(line) = first_line {
            if let Some(bin) = parse_shebang_interpreter(line) {
                if let Some(lang) = self
                    .languages
                    .iter()
                    .find(|l| l.shebangs.iter().any(|s| s == bin))
                {
                    return &lang.id;
                }
            }
        }

        "plaintext"
    }
}

fn has_extension(language: &LanguageDefinition, extension: &str) -> bool {
    language.extensions.iter().any(|e| e.eq_ignore_ascii_case(extension))
}

fn parse_shebang_interpreter(first_line: &str) -> Option<&str> {
    let trimmed = first_line.trim_start();
    let rest = trimmed.strip_prefix("#!")?.trim();
    let mut parts = rest.split_whitespace();
    let first = parts.next()?;
    let cmd = first.rsplit('/').next().unwrap_or(first);
    if cmd == "env" {
        let next = parts.find(|arg| !arg.starts_with('-'))?;
        Some(next.rsplit('/').next().unwrap_or(next))
    } else {
        Some(cmd)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builtin_catalog_loads_and_detects_languages() {
        let registry = LanguageRegistry::builtin().expect("builtin languages.toml must parse");
        assert!(registry.all().len() >= 25);

        assert_eq!(registry.detect("Cargo.toml", None), "toml");
        assert_eq!(registry.detect("Dockerfile", None), "dockerfile");
        assert_eq!(registry.detect("Makefile", None), "makefile");
        assert_eq!(registry.detect("src/main.rs", None), "rust");
        assert_eq!(registry.detect("scripts/app.py", None), "python");
        assert_eq!(registry.detect("app/MainActivity.kt", None), "kotlin");
        assert_eq!(
            registry.detect("run_task", Some("#!/usr/bin/env python3")),
            "python"
        );
        assert_eq!(registry.detect("notes.unknown", None), "plaintext");
        let py = registry.by_id("python").expect("python entry exists");
        assert!(py.dap.is_some());
    }

    #[test]
    fn extensions_add_languages_without_taking_known_files() {
        let mut registry = LanguageRegistry::builtin().unwrap();
        let language = |id: &str, extensions: &[&str], comment: &str| LanguageDefinition {
            id: id.to_owned(),
            name: id.to_uppercase(),
            tier: LanguageTier::Textmate,
            extensions: extensions.iter().map(|e| (*e).to_owned()).collect(),
            filenames: Vec::new(),
            shebangs: Vec::new(),
            comment_line: comment.to_owned(),
            tab_size: 4,
            insert_spaces: true,
            lsp: None,
            dap: None,
            configuration: None,
        };
        let contributed = vec![
            language("terraform", &["tf"], "#"),
            language("erb", &["html.erb"], ""),
            language("python", &["py", "rpy"], "%"),
            language("sin-gramatica", &["rs", "raro"], ""),
        ];
        registry.set_contributed(contributed, &["terraform".to_owned(), "erb".to_owned()]);
        assert_eq!(registry.detect("red/main.tf", None), "terraform");
        assert_eq!(registry.detect("vista.html.erb", None), "erb");
        assert_eq!(registry.detect("vista.html", None), "html");
        assert_eq!(registry.detect("juego.rpy", None), "python");
        assert_eq!(registry.by_id("python").unwrap().comment_line, "#");
        assert_eq!(registry.detect("main.rs", None), "rust");
        assert_eq!(registry.detect("a.raro", None), "sin-gramatica");

        registry.set_contributed(Vec::new(), &[]);
        assert_eq!(registry.detect("red/main.tf", None), "plaintext");
        assert_eq!(canonical_id("typescriptreact"), "tsx");
    }
}
