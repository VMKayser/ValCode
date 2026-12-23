//! Los snippets que traen VS Code y las extensiones. Cada archivo se lee cuando hace falta su lenguaje.

use crate::textmate::ContributedFile;
use serde_json::{Map, Value};
use std::collections::HashMap;
use std::sync::Arc;

/// Un archivo de snippets de una extensión.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SnippetSource {
    /// Sin lenguaje, cada snippet dice los suyos en `scope`.
    pub language: Option<String>,
    pub file: ContributedFile,
    /// El nombre de la extensión, o vacío si es de las de fábrica.
    pub origin: String,
}

/// Un snippet, con uno solo de los textos que lo llaman.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CodeSnippet {
    pub prefix: String,
    pub name: String,
    pub description: String,
    pub body: String,
    pub origin: String,
}

#[derive(Default)]
pub struct SnippetLibrary {
    builtin: Vec<SnippetSource>,
    contributed: Vec<SnippetSource>,
    user: Vec<SnippetSource>,
    loaded: HashMap<String, Arc<[CodeSnippet]>>,
}

impl SnippetLibrary {
    pub fn new(builtin: Vec<SnippetSource>) -> Self {
        Self { builtin, ..Self::default() }
    }

    /// Los de las extensiones, en lugar de los que hubiera.
    pub fn set_contributed(&mut self, sources: Vec<SnippetSource>) {
        if self.contributed != sources {
            self.contributed = sources;
            self.loaded.clear();
        }
    }

    /// Los que escribe el usuario, en lugar de los que hubiera. Sus archivos cambian: se releen siempre.
    pub fn set_user(&mut self, sources: Vec<SnippetSource>) {
        self.user = sources;
        self.loaded.clear();
    }

    /// Los de un lenguaje; `canonical` cambia el nombre que le da VS Code por el de ValCode.
    pub fn for_language(&mut self, id: &str, canonical: fn(&str) -> &str) -> Arc<[CodeSnippet]> {
        if let Some(known) = self.loaded.get(id) {
            return known.clone();
        }
        let is_wanted = |language: &str| canonical(language.trim()) == id;
        let sources = self.user.iter().chain(&self.contributed).chain(&self.builtin);
        let found: Vec<CodeSnippet> = sources
            .filter(|source| source.language.as_deref().is_none_or(is_wanted))
            // Un error al escribir uno no deja sin los demás.
            .filter_map(|source| Some((source, crate::json_check::check(&String::from_utf8(source.file.read()?).ok()?, true).to_map())))
            .flat_map(|(source, json)| snippets_in(&json, &source.origin, &is_wanted))
            .collect();
        let found: Arc<[CodeSnippet]> = found.into();
        self.loaded.insert(id.to_owned(), found.clone());
        found
    }
}

fn snippets_in(json: &Map<String, Value>, origin: &str, is_wanted: &dyn Fn(&str) -> bool) -> Vec<CodeSnippet> {
    let mut found = Vec::new();
    for (name, value) in json {
        let Some(entry) = value.as_object() else { continue };
        let body = lines_of(entry.get("body"), "\n");
        let prefixes = match entry.get("prefix") {
            Some(Value::String(prefix)) => vec![prefix.as_str()],
            Some(Value::Array(list)) => list.iter().filter_map(Value::as_str).collect(),
            _ => Vec::new(),
        };
        let (Some(body), false) = (body, prefixes.is_empty()) else {
            // Algunos archivos antiguos los agrupan por lenguaje.
            if entry.values().any(Value::is_object) {
                found.extend(snippets_in(entry, origin, is_wanted));
            }
            continue;
        };
        let scope = entry.get("scope").and_then(Value::as_str).filter(|scope| !scope.trim().is_empty());
        if scope.is_some_and(|scope| !scope.split(',').any(is_wanted)) {
            continue;
        }
        let description = lines_of(entry.get("description"), " ").unwrap_or_default();
        found.extend(prefixes.into_iter().filter(|prefix| !prefix.is_empty()).map(|prefix| CodeSnippet {
            prefix: prefix.to_owned(),
            name: name.clone(),
            description: description.clone(),
            body: body.clone(),
            origin: origin.to_owned(),
        }));
    }
    found
}

/// Un texto, o una lista con uno por línea.
fn lines_of(value: Option<&Value>, separator: &str) -> Option<String> {
    match value? {
        Value::String(text) => Some(text.clone()),
        Value::Array(lines) => Some(lines.iter().filter_map(Value::as_str).collect::<Vec<_>>().join(separator)),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn snippets_come_one_per_prefix_and_only_for_their_language() {
        let json = crate::jsonc::parse_object(
            r#"{
                "Bucle": { "prefix": ["for", "forof"], "body": ["for ($1) {", "\t$0", "}"], "description": "Recorre" },
                "Otro": { "prefix": "x", "body": "x", "scope": "css, scss" },
                "Sin texto": { "prefix": "y" },
                "Grupo": { "Dentro": { "prefix": "z", "body": "z", "scope": "javascript,typescript" } },
            }"#,
        )
        .unwrap();
        let found = snippets_in(&json, "Uno", &|language| language.trim() == "typescript");
        let prefixes: Vec<_> = found.iter().map(|snippet| snippet.prefix.as_str()).collect();
        assert_eq!(prefixes, ["for", "forof", "z"]);
        assert_eq!((found[1].body.as_str(), found[1].origin.as_str()), ("for ($1) {\n\t$0\n}", "Uno"));
    }

    #[test]
    fn vscode_brings_its_own() {
        let mut library = SnippetLibrary::new(crate::textmate::bundled_snippets());
        let found = library.for_language("typescript", |id| id);
        assert!(found.iter().any(|snippet| snippet.prefix == "foreach =>" && snippet.body.contains("forEach")));
        assert!(library.for_language("lua", |id| id).is_empty());
    }
}
