//! Las pistas que un servidor escribe dentro del código: el tipo de una variable, el nombre de un parámetro.

use serde_json::{json, Value};

use crate::assist::number;
use crate::client::LspClient;
use crate::types::{path_to_file_uri, LspError};

/// Más no caben en lo que se pide de una vez.
const MAX_HINTS: usize = 5000;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HintKind {
    Type,
    Parameter,
    Other,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspInlayHint {
    pub line: u32,
    pub col_utf16: u32,
    /// En una sola línea.
    pub label: String,
    pub kind: HintKind,
    pub has_space_before: bool,
    pub has_space_after: bool,
}

impl LspClient {
    /// Las que caen entre esas dos posiciones, de línea y columna en UTF-16. `None` si este servidor no las da.
    pub async fn inlay_hints(&self, path: &str, start: (u32, u32), end: (u32, u32)) -> Result<Option<Vec<LspInlayHint>>, LspError> {
        if !self.provides("/inlayHintProvider") {
            return Ok(None);
        }
        let position = |(line, character): (u32, u32)| json!({ "line": line, "character": character });
        let params = json!({ "textDocument": { "uri": path_to_file_uri(path) }, "range": { "start": position(start), "end": position(end) } });
        let result = self.send_request("textDocument/inlayHint", params).await?;
        Ok(Some(result.as_array().into_iter().flatten().take(MAX_HINTS).filter_map(parse_hint).collect()))
    }
}

fn parse_hint(item: &Value) -> Option<LspInlayHint> {
    let label = match item.get("label")? {
        Value::String(label) => label.clone(),
        parts => parts.as_array()?.iter().filter_map(|part| part.get("value")?.as_str()).collect(),
    };
    let label: String = label.chars().map(|c| if c.is_control() { ' ' } else { c }).collect();
    let is_set = |name: &str| item.get(name).and_then(Value::as_bool).unwrap_or(false);
    (!label.is_empty()).then_some(LspInlayHint {
        line: number(item, "/position/line")?,
        col_utf16: number(item, "/position/character")?,
        label,
        kind: match number(item, "/kind") {
            Some(1) => HintKind::Type,
            Some(2) => HintKind::Parameter,
            _ => HintKind::Other,
        },
        has_space_before: is_set("paddingLeft"),
        has_space_after: is_set("paddingRight"),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_label_can_come_in_parts() {
        let hint = |item: Value| parse_hint(&item).map(|hint| (hint.col_utf16, hint.label, hint.kind, hint.has_space_before, hint.has_space_after));
        let position = json!({ "line": 2, "character": 5 });
        let parts = json!([{ "value": ": Vec<" }, { "value": "Item", "location": {} }, { "value": ">" }]);
        assert_eq!(hint(json!({ "position": position, "label": parts, "kind": 1 })), Some((5, ": Vec<Item>".into(), HintKind::Type, false, false)));
        assert_eq!(hint(json!({ "position": position, "label": "a:\n", "kind": 2, "paddingRight": true })), Some((5, "a: ".into(), HintKind::Parameter, false, true)));
        assert_eq!(hint(json!({ "position": position, "label": "" })), None);
    }
}
