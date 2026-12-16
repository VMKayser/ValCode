//! Declarative multi-language registry loaded from `languages.toml` (Rule R-08).

use serde::Deserialize;
use std::path::Path;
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
    languages: Vec<LanguageDefinition>,
}

impl LanguageRegistry {
    /// Parses the embedded `assets/languages/languages.toml` catalog.
    pub fn builtin() -> Result<Self, LanguageError> {
        Self::from_toml_str(BUILTIN_LANGUAGES_TOML)
    }

    /// Parses a TOML string matching the `[[language]]` schema.
    pub fn from_toml_str(raw: &str) -> Result<Self, LanguageError> {
        let parsed: LanguagesFile = toml::from_str(raw)?;
        Ok(Self {
            languages: parsed.language,
        })
    }

    pub fn all(&self) -> &[LanguageDefinition] {
        &self.languages
    }

    pub fn by_id(&self, id: &str) -> Option<&LanguageDefinition> {
        self.languages.iter().find(|l| l.id == id)
    }

    /// Detects a language id using deterministic precedence:
    /// exact filename > extension > first-line shebang > `"plaintext"`.
    pub fn detect(&self, filename: &str, first_line: Option<&str>) -> &str {
        let basename = Path::new(filename)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(filename);

        if let Some(lang) = self
            .languages
            .iter()
            .find(|l| l.filenames.iter().any(|f| f == basename))
        {
            return &lang.id;
        }

        if let Some(ext) = Path::new(basename).extension().and_then(|s| s.to_str()) {
            let ext_lower = ext.to_ascii_lowercase();
            if let Some(lang) = self
                .languages
                .iter()
                .find(|l| l.extensions.iter().any(|e| e.eq_ignore_ascii_case(&ext_lower)))
            {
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
}
