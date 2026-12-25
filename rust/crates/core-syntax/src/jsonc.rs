//! `settings.json` admite comentarios y comas finales. Aquí se lee, y se cambia una clave dejando
//! el resto del archivo como lo escribió su dueño.

use core_l10n::t;
use serde_json::{Map, Value};
use std::ops::Range;

/// VS Code admite comentarios y comas finales en estos archivos aunque acaben en `.json`.
pub fn allows_comments(path: &str) -> bool {
    let mut parts = path.rsplit('/');
    let name = parts.next().unwrap_or_default();
    let is_known = matches!(
        name,
        ".babelrc" | ".babelrc.json" | ".ember-cli" | ".eslintrc" | ".eslintrc.json" | ".hintrc" | ".jsfmtrc" | ".jshintrc" | ".swcrc"
            | "babel.config.json" | "bun.lock" | "language-configuration.json" | "typedoc.json"
    );
    let is_project = (name.starts_with("tsconfig") || name.starts_with("jsconfig")) && name.ends_with(".json");
    let is_kind = [".jsonc", ".code-snippets", ".code-workspace"].iter().any(|end| name.ends_with(end));
    is_known || is_project || is_kind || parts.next() == Some(".vscode")
}

pub fn parse_object(text: &str) -> Result<Map<String, Value>, String> {
    parse_plain(&to_plain_json(text))
}

/// Pone `key` a `value`, o la quita si es `None`. Falla, sin inventar nada, si `text` no se entiende.
pub fn set_property(text: &str, key: &str, value: Option<&Value>) -> Result<String, String> {
    let text = if to_plain_json(text).trim().is_empty() { "{\n}\n" } else { text };
    let plain = to_plain_json(text);
    let mut expected = parse_plain(&plain)?;
    let properties = properties(&plain).ok_or(t!("no es un objeto JSON"))?;
    let found = properties.iter().rposition(|p| p.key == key);
    let indent = indent_of(text, &properties);
    let written = |value: &Value| written(value, indent, indent, eol_of(text));
    let candidates = match (value, found) {
        (None, None) => return Ok(text.to_owned()),
        (None, Some(at)) => {
            expected.remove(key);
            without_property(text, &plain, &properties, at)
        }
        (Some(value), Some(at)) => {
            expected.insert(key.to_owned(), value.clone());
            let range = properties[at].value.clone();
            let inside = with_changes_inside(&text[range.clone()], value);
            inside.into_iter().chain([written(value)]).map(|value| spliced(text, range.clone(), &value)).collect()
        }
        (Some(value), None) => {
            expected.insert(key.to_owned(), value.clone());
            with_new_property(text, &plain, &properties, indent, &format!("{}: {}", Value::from(key), written(value)))
        }
    };
    // Mejor no escribir que estropear el archivo: se comprueba que solo cambió lo pedido.
    candidates
        .into_iter()
        .find(|c| parse_object(c).is_ok_and(|parsed| parsed == expected))
        .ok_or_else(|| t!("no se pudo cambiar «{0}» sin tocar lo demás", key))
}

/// Un valor como lo escribe VS Code: los objetos, con una clave por línea.
fn written(value: &Value, indent: &str, unit: &str, eol: &str) -> String {
    let Some(object) = value.as_object().filter(|object| !object.is_empty()) else { return value.to_string() };
    let deeper = format!("{indent}{unit}");
    let line = |(key, value): (&String, &Value)| format!("{eol}{deeper}{}: {}", Value::from(key.as_str()), written(value, &deeper, unit, eol));
    let lines: Vec<String> = object.iter().map(line).collect();
    format!("{{{}{eol}{indent}}}", lines.join(","))
}

/// `text`, un objeto de varias líneas, cambiado clave a clave para conservar sus comentarios.
fn with_changes_inside(text: &str, wanted: &Value) -> Option<String> {
    let (wanted, before) = (wanted.as_object()?, parse_object(text).ok()?);
    if before.is_empty() || !text.contains('\n') {
        return None;
    }
    let gone = before.keys().filter(|key| !wanted.contains_key(*key)).map(|key| (key, None));
    let changed = wanted.iter().filter(|(key, value)| before.get(*key) != Some(value)).map(|(key, value)| (key, Some(value)));
    changed.chain(gone).try_fold(text.to_owned(), |text, (key, value)| set_property(&text, key, value)).ok()
}

struct Property {
    key: String,
    start: usize,
    value: Range<usize>,
}

fn parse_plain(plain: &str) -> Result<Map<String, Value>, String> {
    if plain.trim().is_empty() {
        return Ok(Map::new());
    }
    serde_json::from_str(plain).map_err(|e| e.to_string())
}

/// Espacios en lugar de comentarios y comas finales: es JSON, y cada byte sigue en su sitio.
fn to_plain_json(text: &str) -> String {
    let mut out = text.as_bytes().to_vec();
    if text.starts_with('\u{feff}') {
        out[..3].fill(b' ');
    }
    let mut last_comma = None;
    let mut i = 0;
    while i < out.len() {
        match (out[i], out.get(i + 1)) {
            (b'"', _) => {
                last_comma = None;
                i = string_end(&out, i);
                continue;
            }
            (b'/', Some(b'/')) => {
                while i < out.len() && out[i] != b'\n' {
                    out[i] = b' ';
                    i += 1;
                }
                continue;
            }
            (b'/', Some(b'*')) => {
                let end = text[i + 2..].find("*/").map_or(out.len(), |at| i + 2 + at + 2);
                out[i..end].iter_mut().filter(|b| **b != b'\n').for_each(|b| *b = b' ');
                i = end;
                continue;
            }
            (b',', _) => last_comma = Some(i),
            (b'}' | b']', _) => {
                if let Some(comma) = last_comma.take() {
                    out[comma] = b' ';
                }
            }
            (b, _) if b.is_ascii_whitespace() => {}
            _ => last_comma = None,
        }
        i += 1;
    }
    String::from_utf8(out).unwrap_or_default()
}

/// Posición tras la comilla que cierra la cadena que empieza en `start`.
fn string_end(bytes: &[u8], start: usize) -> usize {
    let mut i = start + 1;
    while i < bytes.len() {
        match bytes[i] {
            b'\\' => i += 1,
            b'"' => return i + 1,
            _ => {}
        }
        i += 1;
    }
    bytes.len()
}

/// Las claves del primer nivel, en orden. `plain` ya se sabe válido.
fn properties(plain: &str) -> Option<Vec<Property>> {
    let bytes = plain.as_bytes();
    let next = |from: usize, skip: &[u8]| (from..bytes.len()).find(|&i| !bytes[i].is_ascii_whitespace() && !skip.contains(&bytes[i]));
    let mut found = Vec::new();
    let mut i = next(0, b"")?;
    if bytes[i] != b'{' {
        return None;
    }
    i += 1;
    loop {
        let start = next(i, b",")?;
        if bytes[start] == b'}' {
            return Some(found);
        }
        let key_end = string_end(bytes, start);
        let key = serde_json::from_str(plain.get(start..key_end)?).ok()?;
        let value_start = next(key_end, b":")?;
        let value_end = value_end(bytes, value_start);
        found.push(Property { key, start, value: value_start..value_end });
        i = value_end;
    }
}

fn value_end(bytes: &[u8], start: usize) -> usize {
    let mut depth = 0usize;
    let mut i = start;
    while i < bytes.len() {
        match bytes[i] {
            b'"' => {
                i = string_end(bytes, i);
                if depth == 0 {
                    return i;
                }
                continue;
            }
            b'{' | b'[' => depth += 1,
            b'}' | b']' if depth == 0 => return i,
            b'}' | b']' => {
                depth -= 1;
                if depth == 0 {
                    return i + 1;
                }
            }
            b',' if depth == 0 => return i,
            b if depth == 0 && b.is_ascii_whitespace() => return i,
            _ => {}
        }
        i += 1;
    }
    bytes.len()
}

fn spliced(text: &str, range: Range<usize>, with: &str) -> String {
    format!("{}{with}{}", &text[..range.start], &text[range.end..])
}

fn line_start(text: &str, at: usize) -> usize {
    text[..at].rfind('\n').map_or(0, |i| i + 1)
}

/// Dónde acaba la línea de `at`, sin su salto.
fn line_end(text: &str, at: usize) -> usize {
    let end = text[at..].find('\n').map_or(text.len(), |i| at + i);
    if text[at..end].ends_with('\r') { end - 1 } else { end }
}

fn eol_of(text: &str) -> &'static str {
    if text.contains("\r\n") { "\r\n" } else { "\n" }
}

fn indent_of<'t>(text: &'t str, properties: &[Property]) -> &'t str {
    let before = properties.first().map(|p| &text[line_start(text, p.start)..p.start]);
    before.filter(|before| !before.is_empty() && before.trim().is_empty()).unwrap_or("    ")
}

/// Formas de añadir una clave al final, de la que mejor queda a la más simple.
fn with_new_property(text: &str, plain: &str, properties: &[Property], indent: &str, entry: &str) -> Vec<String> {
    let eol = eol_of(text);
    let line = format!("{eol}{indent}{entry}");
    let Some(last) = properties.last() else {
        let open = plain.find('{').map_or(0, |i| i + 1);
        let close = plain.rfind('}').unwrap_or(open);
        let tail = if text[open..close].contains('\n') { "" } else { eol };
        return vec![spliced(text, open..open, &format!("{line}{tail}"))];
    };
    let end = last.value.end;
    let mut options = Vec::new();
    // Detrás del comentario de su línea, que sigue hablando de la clave de antes.
    let after_comment = line_end(text, end);
    if plain[end..after_comment].trim().is_empty() {
        let rest = &text[end..after_comment];
        let has_comma = rest.trim_start().starts_with(',');
        let comma = if has_comma { "" } else { "," };
        options.push(spliced(text, end..after_comment, &format!("{comma}{rest}{line}")));
    }
    options.push(spliced(text, end..end, &format!(",{line}")));
    options.push(spliced(text, end..end, &format!(", {entry}")));
    // Ya había una coma final más abajo: sobra la que se añade.
    options.push(spliced(text, end..end, &format!(",{line}")).replacen(&format!("{line},"), &line, 1));
    options
}

/// Sin la clave y, si estaba sola, sin su línea; o solo sin la clave, si la línea abre un comentario.
fn without_property(text: &str, plain: &str, properties: &[Property], at: usize) -> Vec<String> {
    let property = &properties[at];
    let bytes = plain.as_bytes();
    let is_last = at + 1 == properties.len();
    let own_comma = (property.value.end..text.len())
        .find(|&i| !text.as_bytes()[i].is_ascii_whitespace())
        .filter(|&i| text.as_bytes()[i] == b',');
    let range = property.start..own_comma.map_or(property.value.end, |i| i + 1);
    let mut ranges = vec![range.clone()];
    // La línea entera, si no había nada más en ella.
    let (from, to) = (line_start(text, range.start), line_end(text, range.end));
    if text[from..range.start].trim().is_empty() && plain[range.end..to].trim().is_empty() {
        let newline = text[to..].find('\n').map_or(to, |i| to + i + 1);
        ranges.insert(0, from..newline);
    }
    // La última se lleva también la coma que la separaba de la anterior.
    let previous_comma = (is_last && own_comma.is_none() && at > 0)
        .then(|| (properties[at - 1].value.end..property.start).find(|&i| bytes[i] == b','))
        .flatten();
    ranges
        .into_iter()
        .map(|range| {
            let mut out = spliced(text, range, "");
            if let Some(comma) = previous_comma {
                out.remove(comma);
            }
            out
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const FILE: &str = "// Mis ajustes\n{\n  \"editor.fontSize\": 14, // grande\n  /* tema */\n  \"workbench.colorTheme\": \"Uno // no es comentario\",\n  \"[rust]\": { \"editor.tabSize\": 2, },\n  \"otra.extension\": [1, 2,], // final\n}\n";

    #[test]
    fn reads_comments_and_trailing_commas() {
        let map = parse_object(FILE).unwrap();
        assert_eq!(map["editor.fontSize"], 14);
        assert_eq!(map["workbench.colorTheme"], "Uno // no es comentario");
        assert_eq!(map["[rust]"], json!({"editor.tabSize": 2}));
        assert!(parse_object("").unwrap().is_empty());
        assert!(parse_object("{ \"a\": }").is_err());
        assert!(parse_object("\u{feff}{\"a\": 1}").is_ok());
        assert!(parse_object("{ /* sin cerrar").is_err());
    }

    #[test]
    fn changing_a_key_leaves_the_rest_as_written() {
        let changed = set_property(FILE, "editor.fontSize", Some(&json!(18))).unwrap();
        assert_eq!(changed, FILE.replace("14", "18"));

        let added = set_property(FILE, "files.autoSave", Some(&json!("off"))).unwrap();
        assert_eq!(added, FILE.replace("// final\n", "// final\n  \"files.autoSave\": \"off\"\n"));
        assert_eq!(set_property(&added, "files.autoSave", None).unwrap(), FILE.replace("2,], //", "2,] //"));

        let no_comma = "{\n    \"a\": 1 // uno\n}\n";
        let added = set_property(no_comma, "b", Some(&json!(true))).unwrap();
        assert_eq!(added, "{\n    \"a\": 1, // uno\n    \"b\": true\n}\n");
        assert_eq!(set_property(&added, "b", None).unwrap(), no_comma);
        assert_eq!(set_property(&added, "a", None).unwrap(), "{\n    \"b\": true\n}\n");
    }

    #[test]
    fn an_object_is_written_by_lines_and_keeps_its_comments() {
        let one = set_property("{\n  \"a\": 1\n}\n", "x", Some(&json!({ "**/*.pyc": true, "**/*.js": { "when": "b" }, "vacío": {} }))).unwrap();
        let shown = "{\n  \"a\": 1,\n  \"x\": {\n    \"**/*.js\": {\n      \"when\": \"b\"\n    },\n    \"**/*.pyc\": true,\n    \"vacío\": {}\n  }\n}\n";
        assert_eq!(one, shown);

        let commented = "{\n    \"x\": {\n        // compilados\n        \"**/*.pyc\": true, // de Python\n        \"b\": true\n    }\n}\n";
        let more = set_property(commented, "x", Some(&json!({ "**/*.pyc": false, "c": true }))).unwrap();
        assert_eq!(more, "{\n    \"x\": {\n        // compilados\n        \"**/*.pyc\": false, // de Python\n        \"c\": true\n    }\n}\n");
        assert_eq!(set_property("{ \"x\": { \"a\": 1 } }", "x", Some(&json!({ "b": 2 }))).unwrap(), "{ \"x\": {\n        \"b\": 2\n    } }");
    }

    #[test]
    fn odd_shapes_stay_valid_or_are_left_alone() {
        let one = json!(1);
        for (before, after) in [
            ("", "{\n    \"x\": 1\n}\n"),
            ("{}", "{\n    \"x\": 1\n}"),
            ("{ \"a\": 1 }", "{ \"a\": 1,\n    \"x\": 1 }"),
            ("{\r\n\t\"a\": {}\r\n}\r\n", "{\r\n\t\"a\": {},\r\n\t\"x\": 1\r\n}\r\n"),
        ] {
            assert_eq!(set_property(before, "x", Some(&one)).unwrap(), after);
        }
        for text in ["{\n  \"a\": 1 /* sigue\n  aquí */\n}", "{\n  \"a\": 1\n  , \"b\": [\"}\", {\"c\": \"\\\"\"}]\n  ,\n}", "{ // nada\n}"] {
            let with = set_property(text, "x", Some(&one)).unwrap();
            let mut expected = parse_object(text).unwrap();
            expected.insert("x".to_owned(), one.clone());
            assert_eq!(parse_object(&with).unwrap(), expected);
            assert_eq!(parse_object(&set_property(&with, "x", None).unwrap()), parse_object(text));
        }
        assert!(set_property("{ \"a\": 1", "x", Some(&one)).is_err());
        assert!(set_property("[1]", "x", Some(&one)).is_err());
    }

    #[test]
    fn only_some_files_take_comments() {
        for path in ["/p/.vscode/launch.json", "tsconfig.build.json", "/a/x.jsonc", "/a/uno.code-snippets", "/a/.eslintrc"] {
            assert!(allows_comments(path), "{path}");
        }
        for path in ["/p/package.json", "data.json", "/tsconfig/data.json"] {
            assert!(!allows_comments(path), "{path}");
        }
    }
}
