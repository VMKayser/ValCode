//! Qué tiene mal escrito un `settings.json`, además de los errores de JSON.

use crate::extension_settings::{ExtensionSetting, ExtensionSettingKind};
use crate::json_check::{check, CheckedJson, JsonProblem, JsonProperty};
use crate::language_settings::{is_per_language, languages_of};
use crate::settings::{SettingKind, SETTINGS};
use core_l10n::t;
use serde_json::Value;

/// Lo que se espera de un ajuste.
enum Expected<'a> {
    Toggle,
    Number { min: Option<f64>, max: Option<f64>, is_integer: bool },
    Text,
    OneOf(Vec<&'a str>),
    Patterns,
}

impl Expected<'_> {
    /// Qué le pasa a `value`, si no sirve.
    fn problem_with(&self, value: &Value) -> Option<String> {
        let wrong_type = |name: &str| Some(t!("Tipo incorrecto. Se esperaba «{0}».", name));
        match self {
            Self::Toggle if !value.is_boolean() => wrong_type(t!("true» o «false")),
            Self::Text if !value.is_string() => wrong_type(t!("texto")),
            Self::Patterns if !value.is_object() => wrong_type(t!("objeto")),
            Self::Number { min, max, is_integer } => {
                let Some(number) = value.as_f64() else { return wrong_type(t!("número")) };
                match (min, max) {
                    (Some(min), _) if number < *min => Some(t!("El valor debe ser mayor o igual que {0}.", min)),
                    (_, Some(max)) if number > *max => Some(t!("El valor debe ser menor o igual que {0}.", max)),
                    _ if *is_integer && number.fract() != 0.0 => Some(t!("El valor debe ser un número entero.").to_owned()),
                    _ => None,
                }
            }
            Self::OneOf(options) => {
                let text = value.as_str().map(str::to_owned).or_else(|| Some(value.as_bool()?.to_string()));
                let is_known = text.is_some_and(|text| options.contains(&text.as_str()));
                (!is_known).then(|| t!("ValCode no admite este valor. Valores válidos: «{0}».", options.join(t!("», «"))))
            }
            _ => None,
        }
    }
}

fn expected<'a>(key: &str, extensions: &'a [ExtensionSetting]) -> Option<(Expected<'a>, &'a Value)> {
    if let Some(def) = SETTINGS.iter().find(|def| def.key == key) {
        let expected = match def.kind {
            SettingKind::Toggle => Expected::Toggle,
            SettingKind::Number { min, max } => Expected::Number { min: Some(min.into()), max: Some(max.into()), is_integer: false },
            SettingKind::Choice(options) => Expected::OneOf(options.iter().map(|(value, _)| *value).collect()),
            SettingKind::Patterns => Expected::Patterns,
            SettingKind::ColorTheme | SettingKind::IconTheme => Expected::Text,
        };
        return Some((expected, &Value::Null));
    }
    let setting = extensions.iter().find(|setting| setting.key == key)?;
    let expected = match &setting.kind {
        ExtensionSettingKind::Toggle => Expected::Toggle,
        ExtensionSettingKind::Number { min, max, is_integer } => Expected::Number { min: *min, max: *max, is_integer: *is_integer },
        ExtensionSettingKind::Text => Expected::Text,
        ExtensionSettingKind::Choice(options) => Expected::OneOf(options.iter().map(|(value, _)| value.as_str()).collect()),
        ExtensionSettingKind::Json => return None,
    };
    Some((expected, &setting.default))
}

/// Lee un `settings.json` y anota los errores de escritura y los valores que no sirven.
pub fn check_settings(text: &str, extensions: &[ExtensionSetting]) -> CheckedJson {
    let mut found = check(text, true);
    let is_object = !found.properties.is_empty() || found.first_error().is_some();
    if !is_object {
        let start = text.len() - text.trim_start_matches('\u{feff}').trim_start().len();
        if matches!(text.as_bytes().get(start), Some(b'[' | b'"' | b'0'..=b'9' | b'-' | b't' | b'f' | b'n')) {
            let end = text[start..].find('\n').map_or(text.len(), |end| start + end);
            let message = t!("La configuración va entre llaves: { \"ajuste\": valor }.").to_owned();
            found.problems.push(JsonProblem { range: start..end, message, is_warning: false });
        }
    }
    let mut warnings = Vec::new();
    for property in &found.properties {
        let is_broken = found.problems.iter().any(|problem| !problem.is_warning && property.value_range.contains(&problem.range.start));
        if is_broken {
            continue;
        }
        if languages_of(&property.key).next().is_none() {
            warnings.extend(warning(property, extensions));
        } else if property.value.is_object() {
            // Lo que vale solo para un lenguaje: dentro lleva otros ajustes.
            let start = property.value_range.start;
            for inner in check(&text[property.value_range.clone()], true).properties {
                let is_misplaced = SETTINGS.iter().any(|def| def.key == inner.key) && !is_per_language(&inner.key);
                let found = if is_misplaced {
                    let message = t!("Este ajuste no se puede cambiar para un solo lenguaje.").to_owned();
                    Some(JsonProblem { range: inner.key_range, message, is_warning: true })
                } else {
                    warning(&inner, extensions)
                };
                warnings.extend(found.map(|problem| JsonProblem { range: start + problem.range.start..start + problem.range.end, ..problem }));
            }
        } else {
            let message = t!("Tipo incorrecto. Se esperaba «objeto».").to_owned();
            warnings.push(JsonProblem { range: property.value_range.clone(), message, is_warning: true });
        }
    }
    found.problems.append(&mut warnings);
    found
}

/// Qué tiene de malo lo que vale un ajuste, si es que lo tiene.
fn warning(property: &JsonProperty, extensions: &[ExtensionSetting]) -> Option<JsonProblem> {
    // La forma larga de VS Code, que distingue el código de los textos y comentarios.
    if property.key == "editor.quickSuggestions" && property.value.is_object() {
        return None;
    }
    let (expected, default) = expected(&property.key, extensions)?;
    if &property.value == default {
        return None;
    }
    let message = expected.problem_with(&property.value)?;
    Some(JsonProblem { range: property.value_range.clone(), message, is_warning: true })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::extension_settings::contributed_settings;
    use serde_json::json;

    #[test]
    fn wrong_values_are_pointed_at() {
        let extensions = contributed_settings(
            &json!({ "configuration": { "properties": {
                "x.count": { "type": ["integer", "null"], "minimum": 1, "default": null },
                "x.mode": { "enum": ["a", "b"] },
                "x.list": { "type": "array" }
            } } }),
            "x.x",
            "X",
        );
        let text = r#"{
            "editor.fontSize": "grande", "editor.tabSize": 40, "editor.wordWrap": "bounded",
            "editor.minimap.enabled": 1, "editor.quickSuggestions": { "other": "on" }, "workbench.colorTheme": 3,
            "x.count": null, "x.mode": "c", "x.list": 7, "otra.cosa": [], "files.autoSave": "off"
        }"#;
        let found = check_settings(text, &extensions);
        let shown: Vec<&str> = found.problems.iter().map(|problem| &text[problem.range.clone()]).collect();
        assert_eq!(shown, [r#""grande""#, "40", r#""bounded""#, "1", "3", r#""c""#]);
        assert!(found.problems.iter().all(|problem| problem.is_warning));
        assert!(found.problems[2].message.ends_with("Valores válidos: «off», «on»."), "{}", found.problems[2].message);
        assert_eq!(check_settings("{ \"x.count\": 0.5 }", &extensions).problems.len(), 1);
        for good in ["true", "false", "\"configuredByTheme\""] {
            assert_eq!(check_settings(&format!("{{ \"editor.semanticHighlighting.enabled\": {good} }}"), &[]).problems, [], "{good}");
        }
    }

    #[test]
    fn what_is_for_one_language_is_checked_too() {
        let text = r#"{ "[python]": { "editor.tabSize": "dos", "editor.formatOnSave": true, "workbench.colorTheme": "X", "otra": 1 }, "[c]": 3, "files.exclude": [] }"#;
        let found = check_settings(text, &[]);
        let shown: Vec<&str> = found.problems.iter().map(|problem| &text[problem.range.clone()]).collect();
        assert_eq!(shown, [r#""dos""#, r#""workbench.colorTheme""#, "3", "[]"]);
        let broken = check_settings(r#"{ "[python]": { "editor.tabSize": "dos" "a": 1 } }"#, &[]);
        assert_eq!(broken.problems.iter().filter(|problem| problem.is_warning).count(), 0, "primero, el error");
    }

    #[test]
    fn a_file_that_is_not_an_object_is_an_error_and_an_empty_one_is_not() {
        assert_eq!(check_settings("[1]\n", &[]).first_error().map(|problem| problem.range.clone()), Some(0..3));
        for good in ["", " // nada\n", "{}", "{ }\n"] {
            assert_eq!(check_settings(good, &[]).problems, [], "{good}");
        }
        assert_eq!(check_settings("{ \"editor.fontSize\": tru }", &[]).problems.len(), 1);
    }
}
