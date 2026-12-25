//! El `package.json` de una extensión: sus textos traducidos y una descripción de lo que aporta.

use crate::textmate::{ContributedFile, GrammarSource};
use crate::SnippetSource;
use core_l10n::t;
use core_languages::configuration::LanguageConfiguration;
use serde_json::{Map, Value};
use std::sync::Arc;

/// Lo que se cuenta de una extensión en su página.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ExtensionDetails {
    pub license: String,
    pub repository: String,
    pub homepage: String,
    pub bugs: String,
    pub categories: Vec<String>,
    /// Trae un programa en JavaScript además de lo que declara.
    pub has_code: bool,
    pub contributions: Vec<Contribution>,
}

/// Lo que aporta de una clase: `themes`, `commands`, `languages`…
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Contribution {
    pub point: String,
    /// ValCode lo usa al instalarla.
    pub works: bool,
    pub items: Vec<ContributionItem>,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct ContributionItem {
    pub name: String,
    pub description: String,
    /// Atajo, extensiones de archivo o valor por omisión, según la clase.
    pub detail: String,
}

/// Lo declarativo que ValCode aplica de verdad.
const WORKING_POINTS: [&str; 5] = ["themes", "iconThemes", "languages", "grammars", "snippets"];
/// Lo que solo sirve si detrás hay un programa que lo atienda.
const POINTS_OF_PROGRAMS: [&str; 2] = ["commands", "configuration"];
const MAX_ITEMS: usize = 400;

/// Cambia cada `%clave%` por su texto; `strings` va del idioma preferido al de reserva.
pub fn localized_manifest(manifest: &str, strings: &[String]) -> Result<Value, serde_json::Error> {
    let mut manifest: Value = serde_json::from_str(manifest)?;
    let tables: Vec<Map<String, Value>> = strings
        .iter()
        .filter_map(|text| crate::jsonc::parse_object(text).ok())
        .collect();
    localize(&mut manifest, &tables);
    Ok(manifest)
}

fn localize(value: &mut Value, tables: &[Map<String, Value>]) {
    match value {
        Value::String(text) => {
            let Some(key) = text.strip_prefix('%').and_then(|rest| rest.strip_suffix('%')) else {
                return;
            };
            let found = tables.iter().find_map(|table| {
                let entry = table.get(key)?;
                entry.as_str().or_else(|| entry.get("message")?.as_str())
            });
            if let Some(found) = found {
                *text = found.to_owned();
            }
        }
        Value::Array(items) => items.iter_mut().for_each(|item| localize(item, tables)),
        Value::Object(map) => map.values_mut().for_each(|item| localize(item, tables)),
        _ => {}
    }
}

pub(crate) fn text_of(value: &Value, key: &str) -> Option<String> {
    let text = value.get(key)?.as_str()?.trim();
    (!text.is_empty()).then(|| text.to_owned())
}

/// Una lista, o el único elemento cuando se escribió sin ella.
pub(crate) fn list_of<'a>(value: &'a Value, key: &str) -> &'a [Value] {
    match value.get(key) {
        Some(Value::Array(items)) => items,
        Some(single @ Value::Object(_)) => std::slice::from_ref(single),
        _ => &[],
    }
}

pub fn describe_extension(manifest: &str, strings: &[String]) -> Result<ExtensionDetails, serde_json::Error> {
    let manifest = localized_manifest(manifest, strings)?;
    // `repository` y `bugs` pueden ser la dirección o un objeto que la lleva.
    let link = |key: &str| {
        let url = text_of(&manifest, key).or_else(|| text_of(manifest.get(key)?, "url")).unwrap_or_default();
        let url = url.trim_start_matches("git+").to_owned();
        if url.starts_with("https://") || url.starts_with("http://") { url } else { String::new() }
    };
    let contributes = manifest.get("contributes").and_then(Value::as_object);
    let has_code = has_program(&manifest);
    let mut contributions: Vec<Contribution> = contributes
        .into_iter()
        .flatten()
        .filter_map(|(point, value)| {
            let mut items = items_of(point, value, &manifest);
            items.truncate(MAX_ITEMS);
            let works = WORKING_POINTS.contains(&point.as_str()) || (has_code && POINTS_OF_PROGRAMS.contains(&point.as_str()));
            (!items.is_empty()).then(|| Contribution { point: point.clone(), works, items })
        })
        .collect();
    contributions.sort_by_key(|c| (!c.works, WORKING_POINTS.iter().position(|point| *point == c.point)));
    Ok(ExtensionDetails {
        license: text_of(&manifest, "license").unwrap_or_default(),
        repository: link("repository"),
        homepage: link("homepage"),
        bugs: link("bugs"),
        categories: list_of(&manifest, "categories").iter().filter_map(Value::as_str).map(str::to_owned).collect(),
        has_code,
        contributions,
    })
}

/// Si, además de lo que declara, trae un programa en JavaScript.
pub(crate) fn has_program(manifest: &Value) -> bool {
    ["main", "browser"].iter().any(|key| text_of(manifest, key).is_some())
}

/// El nombre de un comando en la paleta: `Prettier: Format Document`.
fn command_title(entry: &Value) -> String {
    let title = text_of(entry, "title").or_else(|| text_of(entry.get("title")?, "value")).unwrap_or_default();
    match text_of(entry, "category") {
        Some(category) => format!("{category}: {title}"),
        None => title,
    }
}

/// Un comando que se puede elegir en la paleta.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ContributedCommand {
    pub id: String,
    pub title: String,
}

/// Los comandos de un `contributes`, menos los que pide no enseñar en la paleta.
pub fn contributed_commands(contributes: &Value) -> Vec<ContributedCommand> {
    let menus = contributes.get("menus").unwrap_or(&Value::Null);
    let is_hidden = |id: &str| {
        let mut places = list_of(menus, "commandPalette").iter();
        places.any(|place| text_of(place, "command").as_deref() == Some(id) && text_of(place, "when").as_deref() == Some("false"))
    };
    let command = |entry: &Value| {
        let (id, title) = (text_of(entry, "command")?, command_title(entry));
        (!title.is_empty() && !is_hidden(&id)).then_some(ContributedCommand { id, title })
    };
    list_of(contributes, "commands").iter().filter_map(command).collect()
}

/// Lo que se muestra de cada clase; de las que no tienen nada que contar, nada.
fn items_of(point: &str, value: &Value, manifest: &Value) -> Vec<ContributionItem> {
    let contributes = &manifest["contributes"];
    let entries = list_of(contributes, point);
    let named = |keys: &[&str], detail: &dyn Fn(&Value) -> String| -> Vec<ContributionItem> {
        entries
            .iter()
            .filter_map(|entry| {
                let name = keys.iter().find_map(|key| text_of(entry, key))?;
                Some(ContributionItem { name, description: String::new(), detail: detail(entry) })
            })
            .collect()
    };
    match point {
        "themes" => named(&["label", "id"], &|entry| match text_of(entry, "uiTheme").as_deref() {
            Some("vs" | "hc-light") => t!("Claro").to_owned(),
            _ => t!("Oscuro").to_owned(),
        }),
        "iconThemes" | "productIconThemes" => named(&["label", "id"], &|_| String::new()),
        "grammars" => named(&["language", "scopeName"], &|entry| text_of(entry, "scopeName").unwrap_or_default()),
        "snippets" => named(&["language", "path"], &|_| String::new()),
        "debuggers" => named(&["label", "type"], &|entry| text_of(entry, "type").unwrap_or_default()),
        "languages" => named(&["id"], &|entry| {
            let files = ["extensions", "filenames"].iter().flat_map(|key| list_of(entry, key));
            files.filter_map(Value::as_str).collect::<Vec<_>>().join(", ")
        }),
        "commands" => {
            let keybindings = list_of(contributes, "keybindings");
            entries
                .iter()
                .filter_map(|entry| {
                    let command = text_of(entry, "command")?;
                    let key = keybindings.iter().find(|binding| text_of(binding, "command").as_ref() == Some(&command));
                    let detail = key.and_then(|binding| text_of(binding, "key")).unwrap_or_default();
                    Some(ContributionItem { name: command, description: command_title(entry), detail })
                })
                .collect()
        }
        "configuration" => entries
            .iter()
            .filter_map(|section| section.get("properties")?.as_object())
            .flatten()
            .map(|(key, property)| ContributionItem {
                name: key.clone(),
                description: ["markdownDescription", "description", "markdownDeprecationMessage"]
                    .iter()
                    .find_map(|field| text_of(property, field))
                    .unwrap_or_default(),
                detail: property.get("default").map(Value::to_string).unwrap_or_default(),
            })
            .collect(),
        "views" => value
            .as_object()
            .into_iter()
            .flat_map(|places| places.values())
            .filter_map(Value::as_array)
            .flatten()
            .filter_map(|view| Some(ContributionItem { name: text_of(view, "name")?, detail: text_of(view, "id")?, ..Default::default() }))
            .collect(),
        "customEditors" => named(&["displayName", "viewType"], &|entry| text_of(entry, "viewType").unwrap_or_default()),
        _ => Vec::new(),
    }
}

/// Un lenguaje que declara una extensión, con los datos de su `language-configuration.json`.
#[derive(Clone, Debug, PartialEq)]
pub struct ContributedLanguage {
    pub id: String,
    pub name: Option<String>,
    /// Sin el punto inicial; puede tener varios (`html.erb`).
    pub extensions: Vec<String>,
    pub filenames: Vec<String>,
    pub configuration: Option<Arc<LanguageConfiguration>>,
}

fn texts_of(value: &Value, key: &str) -> Vec<String> {
    list_of(value, key).iter().filter_map(Value::as_str).map(str::to_owned).collect()
}

/// Los lenguajes de un `contributes`; `read` lee un archivo de la extensión.
pub fn contributed_languages(contributes: &Value, read: &dyn Fn(&str) -> Option<String>) -> Vec<ContributedLanguage> {
    let language = |entry: &Value| {
        let texts = |key: &str| texts_of(entry, key);
        let configuration = text_of(entry, "configuration")
            .and_then(|path| read(&path))
            .and_then(|text| crate::jsonc::parse_object(&text).ok())
            .map(|json| Arc::new(LanguageConfiguration::parse(&json)));
        Some(ContributedLanguage {
            id: text_of(entry, "id")?,
            name: texts("aliases").into_iter().find(|alias| !alias.is_empty()),
            extensions: texts("extensions").iter().map(|ext| ext.trim_start_matches('.').to_owned()).collect(),
            filenames: texts("filenames"),
            // Antes era un texto; ahora también puede ser `{ "comment": "//" }`.
            configuration,
        })
    };
    list_of(contributes, "languages").iter().filter_map(language).collect()
}

/// Las gramáticas de un `contributes`; `locate` encuentra un archivo de la extensión.
pub fn contributed_grammars(contributes: &Value, locate: &dyn Fn(&str) -> Option<ContributedFile>) -> Vec<GrammarSource> {
    let grammar = |entry: &Value| {
        Some(GrammarSource {
            scope: text_of(entry, "scopeName")?,
            language: text_of(entry, "language"),
            file: locate(&text_of(entry, "path")?)?,
            injects_into: texts_of(entry, "injectTo"),
            unbalanced: texts_of(entry, "unbalancedBracketScopes"),
        })
    };
    list_of(contributes, "grammars").iter().filter_map(grammar).collect()
}

/// Los archivos de snippets de un `contributes`.
pub fn contributed_snippets(contributes: &Value, origin: &str, locate: &dyn Fn(&str) -> Option<ContributedFile>) -> Vec<SnippetSource> {
    let snippet = |entry: &Value| {
        Some(SnippetSource {
            language: text_of(entry, "language"),
            file: locate(&text_of(entry, "path")?)?,
            origin: origin.to_owned(),
        })
    };
    list_of(contributes, "snippets").iter().filter_map(snippet).collect()
}
