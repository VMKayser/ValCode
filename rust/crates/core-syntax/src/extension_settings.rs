//! Los ajustes que declara una extensión en `contributes.configuration`.

use crate::manifest::{list_of, text_of};
use serde_json::{Map, Value};

#[derive(Clone, Debug, PartialEq)]
pub struct ExtensionSetting {
    pub key: String,
    /// `editor.nombre`.
    pub extension_id: String,
    pub extension_name: String,
    /// El título de su grupo.
    pub section: String,
    pub description: String,
    pub deprecation: String,
    pub kind: ExtensionSettingKind,
    pub default: Value,
}

#[derive(Clone, Debug, PartialEq)]
pub enum ExtensionSettingKind {
    Toggle,
    Number { min: Option<f64>, max: Option<f64>, is_integer: bool },
    Text,
    /// Valor y qué significa.
    Choice(Vec<(String, String)>),
    /// Listas, objetos y mezclas: se editan en `settings.json`.
    Json,
}

/// Los de un `contributes`; `id` y `name` son los de la extensión.
pub fn contributed_settings(contributes: &Value, id: &str, name: &str) -> Vec<ExtensionSetting> {
    let setting = |key: &str, section: &str, property: &Value| ExtensionSetting {
        extension_id: id.to_owned(),
        extension_name: name.to_owned(),
        ..setting(key, section, property)
    };
    let mut found = Vec::new();
    for group in list_of(contributes, "configuration") {
        let section = text_of(group, "title").unwrap_or_else(|| name.to_owned());
        let Some(properties) = group.get("properties").and_then(Value::as_object) else { continue };
        let mut settings: Vec<(f64, ExtensionSetting)> = properties
            .iter()
            .map(|(key, property)| (property.get("order").and_then(Value::as_f64).unwrap_or(f64::MAX), setting(key, &section, property)))
            .collect();
        // Estable: sin `order` quedan por nombre, como en VS Code.
        settings.sort_by(|(a, _), (b, _)| a.total_cmp(b));
        found.extend(settings.into_iter().map(|(_, setting)| setting));
    }
    found
}

fn setting(key: &str, section: &str, property: &Value) -> ExtensionSetting {
    // Muchas extensiones escriben Markdown también en la que debería ser texto normal.
    let either = |markdown: &str, plain: &str| {
        text_of(property, markdown).or_else(|| text_of(property, plain)).map(|text| plain_text(&text)).unwrap_or_default()
    };
    ExtensionSetting {
        key: key.to_owned(),
        extension_id: String::new(),
        extension_name: String::new(),
        section: section.to_owned(),
        description: either("markdownDescription", "description"),
        deprecation: either("markdownDeprecationMessage", "deprecationMessage"),
        kind: kind_of(property),
        default: property.get("default").cloned().unwrap_or_else(|| empty_value(property)),
    }
}

/// Los tipos que admite, sin `null`.
fn types_of(property: &Value) -> Vec<&str> {
    let types = match property.get("type") {
        Some(Value::Array(types)) => types.iter().filter_map(Value::as_str).collect(),
        Some(Value::String(single)) => vec![single.as_str()],
        _ => Vec::new(),
    };
    types.into_iter().filter(|name| *name != "null").collect()
}

fn kind_of(property: &Value) -> ExtensionSettingKind {
    if let Some(values) = property.get("enum").and_then(Value::as_array) {
        let about = |key: &str, i: usize| property.get(key)?.get(i)?.as_str();
        let describe = |i: usize| {
            about("markdownEnumDescriptions", i).or_else(|| about("enumDescriptions", i)).map(plain_text).unwrap_or_default()
        };
        let options: Option<Vec<(String, String)>> = values.iter().enumerate().map(|(i, value)| Some((value.as_str()?.to_owned(), describe(i)))).collect();
        return options.filter(|options| !options.is_empty()).map_or(ExtensionSettingKind::Json, ExtensionSettingKind::Choice);
    }
    let limit = |key: &str| property.get(key).and_then(Value::as_f64);
    let admits_null = property.get("type").is_some_and(Value::is_array);
    match types_of(property)[..] {
        ["boolean"] if !admits_null => ExtensionSettingKind::Toggle,
        ["string"] if !admits_null => ExtensionSettingKind::Text,
        ["number"] => ExtensionSettingKind::Number { min: limit("minimum"), max: limit("maximum"), is_integer: false },
        ["integer"] | ["integer", "number"] | ["number", "integer"] => ExtensionSettingKind::Number { min: limit("minimum"), max: limit("maximum"), is_integer: true },
        _ => ExtensionSettingKind::Json,
    }
}

/// Lo que vale sin decir nada, según su tipo.
fn empty_value(property: &Value) -> Value {
    match types_of(property).first() {
        Some(&"boolean") => Value::Bool(false),
        Some(&("number" | "integer")) => Value::from(0),
        Some(&"string") => Value::from(""),
        Some(&"array") => Value::Array(Vec::new()),
        Some(&"object") => Value::Object(Map::new()),
        _ => Value::Null,
    }
}

/// Una descripción sin las marcas de Markdown: `` `a` ``, `**b**`, `[c](url)` y `` `#clave#` ``.
fn plain_text(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find(['`', '*', '[']) {
        out.push_str(&rest[..at]);
        rest = &rest[at..];
        let link = rest.starts_with('[').then(|| rest.split_once("](")).flatten();
        if let Some((label, after)) = link.filter(|(label, _)| !label[1..].contains('[') && !label.contains("\n\n")) {
            if let Some((_, after)) = after.split_once(')') {
                out.push_str(&plain_text(&label[1..]));
                rest = after;
                continue;
            }
        }
        // Un `**` suelto es un comodín de rutas, no una negrita.
        let bold = rest.strip_prefix("**").and_then(|after| after.split_once("**"));
        if let Some((inside, after)) = bold.filter(|(inside, _)| !inside.is_empty() && inside.trim() == *inside) {
            out.push_str(&plain_text(inside));
            rest = after;
            continue;
        }
        if let Some((code, after)) = rest.strip_prefix('`').and_then(|after| after.split_once('`')) {
            out.push_str(code);
            rest = after;
            continue;
        }
        out.push_str(&rest[..1]);
        rest = &rest[1..];
    }
    out.push_str(rest);
    // `#editor.fontSize#` enlaza a otro ajuste.
    let words = out.split('#').collect::<Vec<_>>();
    let is_key = |word: &str| word.contains('.') && !word.contains(char::is_whitespace);
    let mut joined = String::with_capacity(out.len());
    for (i, word) in words.iter().enumerate() {
        let closes = i > 0 && (is_key(words[i - 1]) || is_key(word)) && words.len() > 2;
        if i > 0 && !closes {
            joined.push('#');
        }
        joined.push_str(word);
    }
    joined.trim().to_owned()
}

/// `{"a.b": 1, "a.c": 2}` → `{"a": {"b": 1, "c": 2}}`, como lo esperan los servidores de lenguaje. Las
/// últimas capas mandan.
pub fn nested<'a>(layers: impl Iterator<Item = (&'a String, &'a Value)>) -> Value {
    let mut root = Map::new();
    for (key, value) in layers {
        // `[python]` son ajustes para un lenguaje, no una ruta.
        if key.starts_with('[') {
            continue;
        }
        let mut parts: Vec<&str> = key.split('.').collect();
        let Some(last) = parts.pop() else { continue };
        let mut at = Some(&mut root);
        for part in parts {
            at = at.and_then(|map| map.entry(part).or_insert_with(|| Value::Object(Map::new())).as_object_mut());
        }
        let Some(map) = at else { continue };
        match (map.get_mut(last), value) {
            (Some(Value::Object(known)), Value::Object(more)) => known.extend(more.clone()),
            _ => {
                map.insert(last.to_owned(), value.clone());
            }
        }
    }
    Value::Object(root)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn each_setting_gets_the_control_it_needs() {
        let contributes = json!({ "configuration": [
            { "title": "Rust", "properties": {
                "r.on": { "type": "boolean", "markdownDescription": "Usa `cargo` y **no** [esto](https://x.y); ver `#r.max#`." },
                "r.max": { "type": ["null", "integer"], "minimum": 1, "default": null },
                "r.path": { "type": "string", "default": "~", "order": 1 },
                "r.mode": { "type": "string", "enum": ["a", "b"], "markdownEnumDescriptions": ["la `a`"], "default": "a" },
                "r.odd": { "type": ["null", "boolean"], "deprecationMessage": "Ya no" },
                "r.list": { "type": "array" },
                "r.level": { "enum": [1, 2] }
            } },
            { "properties": { "s.x": { "type": "number", "maximum": 2.5 } } }
        ] });
        let found = contributed_settings(&contributes, "yo.mia", "Mi extensión");
        assert_eq!(found[0].key, "r.path");
        let by = |key: &str| found.iter().find(|setting| setting.key == key).unwrap();
        assert_eq!(by("r.on").description, "Usa cargo y no esto; ver r.max.");
        let plain = setting("r.x", "", &json!({ "type": "array", "description": "Admite ** y *, como `**/b/**` o **`c`** ([ver](https://x.y))." }));
        assert_eq!(plain.description, "Admite ** y *, como **/b/** o c (ver).");
        assert_eq!((&by("r.on").kind, &by("r.on").default), (&ExtensionSettingKind::Toggle, &json!(false)));
        assert_eq!(by("r.max").kind, ExtensionSettingKind::Number { min: Some(1.0), max: None, is_integer: true });
        assert_eq!(by("r.max").default, Value::Null);
        assert_eq!(by("r.mode").kind, ExtensionSettingKind::Choice(vec![("a".into(), "la a".into()), ("b".into(), String::new())]));
        assert_eq!((&by("r.odd").kind, by("r.odd").deprecation.as_str()), (&ExtensionSettingKind::Json, "Ya no"));
        assert_eq!((&by("r.list").default, &by("r.level").kind), (&json!([]), &ExtensionSettingKind::Json));
        assert_eq!(by("s.x").section, "Mi extensión");
        assert_eq!(plain_text("El color #fff y C# van * tal [cual] #1"), "El color #fff y C# van * tal [cual] #1");
    }

    #[test]
    fn keys_become_a_tree_and_the_last_one_wins() {
        let low = json!({ "a.b.c": 1, "a.b.d": 2, "a.x": { "p": 1 }, "[rust]": { "e": 1 } });
        let high = json!({ "a.b.c": 3, "a.x": { "q": 2 }, "a.b.c.z": 9 });
        let layers = [&low, &high].into_iter().flat_map(|layer| layer.as_object().unwrap());
        assert_eq!(nested(layers), json!({ "a": { "b": { "c": 3, "d": 2 }, "x": { "p": 1, "q": 2 } } }));
    }
}
