//! Los apartados `"[python]": { … }` de un `settings.json`: lo que vale solo para un lenguaje.

use crate::settings::{EditorSettings, SettingsLayer};
use core_languages::canonical_id;
use serde_json::json;
use std::collections::HashMap;
use std::sync::LazyLock;

/// Lo que VS Code trae puesto para algunos lenguajes.
static DEFAULTS: LazyLock<SettingsLayer> = LazyLock::new(|| {
    let defaults = json!({
        "[go]": { "editor.insertSpaces": false },
        "[makefile]": { "editor.insertSpaces": false },
        "[markdown]": { "editor.wordWrap": "on", "editor.quickSuggestions": false },
        "[yaml]": { "editor.insertSpaces": true, "editor.tabSize": 2 },
    });
    defaults.as_object().cloned().unwrap_or_default()
});

/// Los lenguajes de un apartado: `[a]`, o `[a][b]` si es de varios. Ninguno si la clave no lo es.
pub fn languages_of(key: &str) -> impl Iterator<Item = &str> {
    let inside = key.strip_prefix('[').and_then(|key| key.strip_suffix(']'));
    inside.into_iter().flat_map(|inside| inside.split("]["))
}

/// Si ese ajuste puede ser distinto en cada lenguaje.
pub fn is_per_language(key: &str) -> bool {
    key.starts_with("editor.") && key != "editor.fontSize"
}

/// Los ajustes de cada lenguaje que tiene algo propio. Como en VS Code, lo dicho para un lenguaje manda
/// sobre lo dicho para todos, venga del archivo que venga.
pub fn by_language(layers: &[&SettingsLayer]) -> HashMap<String, EditorSettings> {
    let mut own: HashMap<&str, SettingsLayer> = HashMap::new();
    for (key, section) in std::iter::once(&*DEFAULTS).chain(layers.iter().copied()).flatten() {
        let Some(section) = section.as_object() else { continue };
        for language in languages_of(key) {
            let known = section.iter().filter(|(key, _)| is_per_language(key));
            own.entry(canonical_id(language)).or_default().extend(known.map(|(key, value)| (key.clone(), value.clone())));
        }
    }
    own.into_iter()
        .map(|(language, section)| {
            let all: Vec<&SettingsLayer> = layers.iter().copied().chain([&section]).collect();
            (language.to_owned(), EditorSettings::from_layers(&all))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jsonc::parse_object;

    #[test]
    fn what_is_said_for_a_language_wins() {
        let user = parse_object(
            r#"{ "editor.tabSize": 8, "editor.wordWrap": "on",
                 "[python][shellscript]": { "editor.tabSize": 3, "editor.formatOnSave": true, "editor.fontSize": 30, "workbench.colorTheme": "X" },
                 "[markdown]": { "editor.quickSuggestions": { "other": "on" } }, "[roto]": 3 }"#,
        )
        .unwrap();
        let workspace = parse_object(r#"{ "editor.tabSize": 6, "[python]": { "editor.formatOnSave": false }, "[jsonc]": { "editor.tabSize": 2 } }"#).unwrap();
        let settings = by_language(&[&user, &workspace]);
        let python = &settings["python"];
        assert_eq!((python.tab_size, python.format_on_save, python.word_wrap.as_str()), (3, false, "on"));
        assert_eq!((python.font_size, python.color_theme.as_str()), (14, "Dark Modern"), "esos no van por lenguaje");
        assert_eq!((settings["bash"].tab_size, settings["bash"].format_on_save), (3, true));
        assert_eq!((settings["json"].tab_size, settings.contains_key("roto")), (2, false));
        // Lo que VS Code trae de fábrica para un lenguaje también manda sobre lo dicho para todos.
        assert_eq!((settings["yaml"].tab_size, settings["go"].insert_spaces, settings["go"].tab_size), (2, false, 6));
        assert!(settings["markdown"].quick_suggestions && settings["markdown"].word_wrap == "on");
    }

    #[test]
    fn only_bracketed_keys_name_languages() {
        let names = |key| languages_of(key).collect::<Vec<_>>();
        assert_eq!(names("[a][b]"), ["a", "b"]);
        assert_eq!(names("[a]"), ["a"]);
        assert!(names("editor.tabSize").is_empty() && names("[a").is_empty());
    }
}
