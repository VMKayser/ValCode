//! Lee JSON aunque tenga errores: dice cuáles y dónde, y rescata lo que se entiende.

use core_l10n::t;
use serde_json::{Map, Number, Value};
use std::ops::Range;

const MAX_PROBLEMS: usize = 100;
/// Más hondo no se entra: agotaría la pila de un hilo de Android.
const MAX_DEPTH: usize = 200;

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct JsonProblem {
    /// En bytes.
    pub range: Range<usize>,
    pub message: String,
    /// Solo un aviso: el archivo se entiende igual.
    pub is_warning: bool,
}

/// Una clave del primer nivel, con lo que vale.
#[derive(Clone, Debug, PartialEq)]
pub struct JsonProperty {
    pub key: String,
    pub key_range: Range<usize>,
    pub value_range: Range<usize>,
    pub value: Value,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct CheckedJson {
    pub properties: Vec<JsonProperty>,
    pub problems: Vec<JsonProblem>,
}

impl CheckedJson {
    /// Lo que se pudo entender, si es un objeto.
    pub fn to_map(&self) -> Map<String, Value> {
        self.properties.iter().map(|property| (property.key.clone(), property.value.clone())).collect()
    }

    pub fn first_error(&self) -> Option<&JsonProblem> {
        self.problems.iter().find(|problem| !problem.is_warning)
    }
}

/// `is_lenient` acepta comentarios y comas finales, como `settings.json`.
pub fn check(text: &str, is_lenient: bool) -> CheckedJson {
    let start = if text.starts_with('\u{feff}') { 3 } else { 0 };
    let mut reader = Reader { text, at: start, is_lenient, found: CheckedJson::default() };
    reader.skip_blanks();
    if reader.at < text.len() {
        reader.value(0);
        reader.skip_blanks();
        if reader.at < text.len() {
            reader.problem_here(t!("Se esperaba el fin del archivo."));
        }
    }
    reader.found
}

struct Reader<'t> {
    text: &'t str,
    at: usize,
    is_lenient: bool,
    found: CheckedJson,
}

impl Reader<'_> {
    fn peek(&self) -> Option<u8> {
        self.text.as_bytes().get(self.at).copied()
    }

    fn add(&mut self, range: Range<usize>, message: &str, is_warning: bool) {
        // Un error arrastra otros en el mismo sitio, que no aclaran nada.
        let is_repeated = self.found.problems.last().is_some_and(|last| last.range.start == range.start && !last.is_warning);
        if self.found.problems.len() < MAX_PROBLEMS && !is_repeated {
            self.found.problems.push(JsonProblem { range, message: message.to_owned(), is_warning });
        }
    }

    /// Señala la palabra o el signo que hay aquí, o el final si no hay nada.
    fn problem_here(&mut self, message: &str) {
        let rest = &self.text[self.at..];
        let word = rest.find(|c: char| !(c.is_alphanumeric() || "_-.$".contains(c))).unwrap_or(rest.len());
        let length = if word > 0 { word } else { rest.chars().next().map_or(0, char::len_utf8) };
        self.add(self.at..self.at + length, message, false);
    }

    fn skip_blanks(&mut self) {
        loop {
            let rest = &self.text[self.at..];
            let blanks = rest.len() - rest.trim_start_matches([' ', '\t', '\r', '\n']).len();
            self.at += blanks;
            let rest = &rest[blanks..];
            let (end, is_closed) = if rest.starts_with("//") {
                (rest.find('\n').unwrap_or(rest.len()), true)
            } else if let Some(inside) = rest.strip_prefix("/*") {
                inside.find("*/").map_or((rest.len(), false), |end| (end + 4, true))
            } else {
                return;
            };
            let range = self.at..self.at + end;
            if !is_closed {
                self.add(range.clone(), t!("Falta cerrar el comentario."), false);
            } else if !self.is_lenient {
                self.add(range.clone(), t!("JSON no permite comentarios."), false);
            }
            self.at = range.end;
        }
    }

    /// Lo que hay aquí, o nada si no es un valor. Entonces no avanza.
    fn value(&mut self, depth: usize) -> Option<Value> {
        match self.peek() {
            Some(b'{') if depth < MAX_DEPTH => Some(self.object(depth)),
            Some(b'[') if depth < MAX_DEPTH => Some(self.array(depth)),
            Some(b'"') => Some(Value::String(self.string())),
            Some(b'-' | b'0'..=b'9' | b'a'..=b'z' | b'A'..=b'Z') => Some(self.word()),
            _ => {
                self.problem_here(t!("Se esperaba un valor."));
                None
            }
        }
    }

    /// Un número, `true`, `false` o `null`.
    fn word(&mut self) -> Value {
        let rest = &self.text[self.at..];
        let end = rest.find(|c: char| !(c.is_alphanumeric() || "_-+.$".contains(c))).unwrap_or(rest.len());
        let word = &rest[..end];
        let value = match word {
            "true" => Some(Value::Bool(true)),
            "false" => Some(Value::Bool(false)),
            "null" => Some(Value::Null),
            _ => serde_json::from_str::<Number>(word).ok().map(Value::Number),
        };
        if value.is_none() {
            let is_number = word.starts_with(|c: char| c == '-' || c.is_ascii_digit());
            self.problem_here(if is_number { t!("El número no está bien escrito.") } else { t!("Se esperaba un valor. Los textos van entre comillas dobles.") });
        }
        self.at += end;
        value.unwrap_or_default()
    }

    fn string(&mut self) -> String {
        let start = self.at;
        let bytes = self.text.as_bytes();
        let mut end = start + 1;
        while end < bytes.len() && bytes[end] != b'"' && bytes[end] != b'\n' {
            end += if bytes[end] == b'\\' { 2 } else { 1 };
        }
        let mut end = end.min(bytes.len());
        while !self.text.is_char_boundary(end) {
            end += 1;
        }
        if bytes.get(end) != Some(&b'"') {
            let shown = self.text[start..end].trim_end().len();
            self.add(start..start + shown, t!("Faltan las comillas de cierre."), false);
            self.at = end;
            return self.text[start + 1..end].trim_end().to_owned();
        }
        self.at = end + 1;
        let raw = &self.text[start..self.at];
        serde_json::from_str(raw).unwrap_or_else(|_| {
            self.add(start..start + raw.len(), t!("El texto tiene un carácter o una secuencia de escape que no es válida."), false);
            raw[1..raw.len() - 1].to_owned()
        })
    }

    /// Tras un elemento. Devuelve si hay otro; si no, ya se pasó el cierre.
    fn next(&mut self, close: u8, message: &str) -> bool {
        self.skip_blanks();
        match self.peek() {
            Some(b',') => {
                let comma = self.at;
                self.at += 1;
                self.skip_blanks();
                if self.peek() == Some(close) {
                    if !self.is_lenient {
                        self.add(comma..comma + 1, t!("Sobra la coma final."), false);
                    }
                    self.at += 1;
                    return false;
                }
                true
            }
            Some(byte) if byte == close => {
                self.at += 1;
                false
            }
            // El cierre del que lo contiene: este se quedó sin el suyo.
            None | Some(b'}' | b']') => {
                self.problem_here(message);
                false
            }
            // Falta la coma y se sigue como si estuviera.
            Some(_) => {
                self.problem_here(t!("Se esperaba una coma."));
                true
            }
        }
    }

    fn array(&mut self, depth: usize) -> Value {
        self.at += 1;
        let mut items = Vec::new();
        self.skip_blanks();
        if self.peek() == Some(b']') {
            self.at += 1;
            return Value::Array(items);
        }
        loop {
            let before = self.at;
            items.extend(self.value(depth + 1));
            self.step_over_stray(before);
            if !self.next(b']', t!("Falta cerrar la lista con «]».")) {
                return Value::Array(items);
            }
        }
    }

    fn object(&mut self, depth: usize) -> Value {
        self.at += 1;
        let mut map = Map::new();
        self.skip_blanks();
        if self.peek() == Some(b'}') {
            self.at += 1;
            return Value::Object(map);
        }
        loop {
            let before = self.at;
            self.property(depth, &mut map);
            self.step_over_stray(before);
            if !self.next(b'}', t!("Falta cerrar el objeto con «}».")) {
                return Value::Object(map);
            }
        }
    }

    fn property(&mut self, depth: usize, map: &mut Map<String, Value>) {
        let start = self.at;
        let key = match self.peek() {
            Some(b'"') => self.string(),
            Some(byte) if byte.is_ascii_alphabetic() || matches!(byte, b'_' | b'$' | b'\'') => {
                self.problem_here(t!("Los nombres van entre comillas dobles."));
                let rest = &self.text[self.at..];
                let end = rest.find([':', ',', '}', '\n']).unwrap_or(rest.len());
                self.at += end;
                rest[..end].trim().trim_matches('\'').to_owned()
            }
            _ => return self.problem_here(t!("Se esperaba el nombre de una propiedad, entre comillas dobles.")),
        };
        let key_range = start..self.at;
        self.skip_blanks();
        if self.peek() != Some(b':') {
            return self.problem_here(t!("Se esperaban dos puntos."));
        }
        self.at += 1;
        self.skip_blanks();
        let value_start = self.at;
        let Some(value) = self.value(depth + 1) else { return };
        if map.contains_key(&key) {
            self.add(key_range.clone(), t!("La propiedad está repetida: vale la última."), true);
        }
        if depth == 0 {
            let value_range = value_start..self.at;
            self.found.properties.push(JsonProperty { key: key.clone(), key_range, value_range, value: value.clone() });
        }
        map.insert(key, value);
    }

    /// Si no se avanzó, salta el signo que estorba para no quedarse en él.
    fn step_over_stray(&mut self, before: usize) {
        if self.at == before && !matches!(self.peek(), None | Some(b',' | b'}' | b']')) {
            self.at += self.text[self.at..].chars().next().map_or(0, char::len_utf8);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jsonc::parse_object;

    fn problems(text: &str, is_lenient: bool) -> Vec<(String, String)> {
        let found = check(text, is_lenient).problems;
        found.into_iter().map(|p| (text[p.range].to_owned(), p.message)).collect()
    }

    #[test]
    fn a_good_file_has_no_problems() {
        let text = "\u{feff}{ // nota\n \"a\": [1, -2.5e3, true, null, {\"b\": \"ñ\\u00e1\\\"\"},], /* x */ \"c\": {}, }\n";
        let found = check(text, true);
        assert_eq!(found.problems, []);
        assert_eq!(found.to_map(), parse_object(text).unwrap());
        assert_eq!(&text[found.properties[1].value_range.clone()], "{}");
        assert_eq!(check("  // solo un comentario\n", true).problems, []);
    }

    #[test]
    fn each_mistake_is_told_where_it_is() {
        let says = |text: &str, at: &str, message: &str| {
            let found = problems(text, true);
            assert!(found.len() == 1 && found[0].0 == at && found[0].1.contains(message), "{text}: {found:?}");
        };
        says("{ \"a\": 1\n \"b\": 2 }", "\"", "una coma");
        says("{ \"a\" 1 }", "1", "dos puntos");
        says("{ \"a\": }", "}", "un valor");
        says("{ \"a\": hola }", "hola", "comillas dobles");
        says("{ \"a\": 1.2.3 }", "1.2.3", "número");
        says("{ \"a\": \"sin cerrar\n}", "\"sin cerrar", "comillas de cierre");
        says("{ \"a\": \"\\q\" }", "\"\\q\"", "escape");
        says("{ a: 1 }", "a", "nombres van entre comillas");
        says("{ \"a\": [1, 2 }", "}", "«]»");
        says("{ \"a\": 1", "", "«}»");
        says("{ \"a\": 1 } x", "x", "fin del archivo");
        says("{ \"a\": 1 } /* x", "/* x", "comentario");
        says("{ \"a\": 1, \"a\": 2 }", "\"a\"", "repetida");
        assert_eq!(problems("{ \"a\": 1, } // x", false).len(), 2);
    }

    #[test]
    fn what_can_be_read_is_kept() {
        let found = check("{\n \"a\": 1\n \"b\": [1 2],\n \"c\": ,\n \"d\": tru,\n \"e\": \"x\"\n", true);
        let map = found.to_map();
        assert_eq!(Value::Object(map), serde_json::json!({ "a": 1, "b": [1, 2], "d": null, "e": "x" }));
        assert_eq!(found.problems.len(), 5);
    }

    #[test]
    fn nonsense_ends_and_does_not_blow_the_stack() {
        for text in ["{{{{", "]]]", "{\"a\":[}", "\"\\", "@@ñ@@", "{,,,}", "[,]", "{\"a\":\u{1F980}}", "{\"a\\", "'"] {
            assert!(!check(text, true).problems.is_empty(), "{text}");
        }
        assert!(!check(&"[".repeat(100_000), true).problems.is_empty());
        assert!(check(&"@".repeat(5000), true).problems.len() <= MAX_PROBLEMS);
    }
}
