//! Lo que un servidor sabe de cada nombre del código: si es un tipo, un parámetro, una constante…

use std::sync::Arc;

use serde_json::{json, Value};

use crate::client::LspClient;
use crate::types::{path_to_file_uri, LspError};

/// Los de VS Code. Hay servidores que solo mandan los que se les dicen.
pub(crate) const SEMANTIC_TYPES: [&str; 23] = [
    "namespace", "type", "class", "enum", "interface", "struct", "typeParameter", "parameter", "variable", "property", "enumMember", "event",
    "function", "method", "macro", "keyword", "modifier", "comment", "string", "number", "regexp", "operator", "decorator",
];
pub(crate) const SEMANTIC_MODIFIERS: [&str; 10] =
    ["declaration", "definition", "readonly", "static", "deprecated", "abstract", "async", "modification", "documentation", "defaultLibrary"];

/// Los nombres de lo que en cada [`LspSemanticToken`] son números.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SemanticLegend {
    pub kinds: Vec<String>,
    /// Uno por bit.
    pub modifiers: Vec<String>,
}

impl SemanticLegend {
    fn parse(legend: &Value) -> Option<Self> {
        let names = |key: &str| Some(legend.get(key)?.as_array()?.iter().map(|name| name.as_str().unwrap_or_default().to_owned()).collect());
        Some(Self { kinds: names("tokenTypes")?, modifiers: names("tokenModifiers")? })
    }

    pub fn modifiers_of(&self, bits: u32) -> Vec<String> {
        self.modifiers.iter().take(32).enumerate().filter(|(bit, _)| bits >> bit & 1 != 0).map(|(_, name)| name.clone()).collect()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LspSemanticToken {
    pub line: u32,
    pub col_utf16: u32,
    pub length_utf16: u32,
    pub kind: u32,
    pub modifiers: u32,
}

#[derive(Debug, Clone, Default)]
pub struct LspSemanticTokens {
    pub legend: Arc<SemanticLegend>,
    /// En orden.
    pub tokens: Vec<LspSemanticToken>,
}

impl LspClient {
    /// Los de todo el documento, que tiene `lines` líneas. `None` si este servidor no los da.
    pub async fn semantic_tokens(&self, path: &str, lines: u32) -> Result<Option<LspSemanticTokens>, LspError> {
        let document = json!({ "uri": path_to_file_uri(path) });
        let result = if self.provides("/semanticTokensProvider/full") {
            self.send_request("textDocument/semanticTokens/full", json!({ "textDocument": document })).await?
        } else if self.provides("/semanticTokensProvider/range") {
            let whole = json!({ "start": { "line": 0, "character": 0 }, "end": { "line": lines, "character": 0 } });
            self.send_request("textDocument/semanticTokens/range", json!({ "textDocument": document, "range": whole })).await?
        } else {
            return Ok(None);
        };
        // Entre las extensiones, cada una tiene la suya.
        let legend = result.get("legend").and_then(SemanticLegend::parse).or_else(|| SemanticLegend::parse(self.capability("/semanticTokensProvider/legend")?));
        Ok(Some(LspSemanticTokens { legend: legend.unwrap_or_default().into(), tokens: parse_tokens(&result["data"]) }))
    }
}

/// Van de cinco en cinco números, y cada sitio se cuenta desde el anterior.
fn parse_tokens(data: &Value) -> Vec<LspSemanticToken> {
    let numbers: Vec<u32> = data.as_array().into_iter().flatten().map(|number| number.as_u64().unwrap_or(0) as u32).collect();
    let (mut line, mut col) = (0u32, 0u32);
    let place = |token: &[u32]| {
        if token[0] > 0 {
            col = 0;
        }
        (line, col) = (line.saturating_add(token[0]), col.saturating_add(token[1]));
        LspSemanticToken { line, col_utf16: col, length_utf16: token[2], kind: token[3], modifiers: token[4] }
    };
    numbers.chunks_exact(5).map(place).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn places_are_counted_from_the_previous_one() {
        let tokens = parse_tokens(&json!([2, 5, 3, 0, 3, 0, 5, 4, 1, 0, 3, 2, 7, 2, 0, 9]));
        let places: Vec<_> = tokens.iter().map(|token| (token.line, token.col_utf16, token.length_utf16, token.kind, token.modifiers)).collect();
        assert_eq!(places, [(2, 5, 3, 0, 3), (2, 10, 4, 1, 0), (5, 2, 7, 2, 0)]);
        assert!(parse_tokens(&Value::Null).is_empty());
        let legend = SemanticLegend::parse(&json!({ "tokenTypes": ["type"], "tokenModifiers": ["a", "b", "c"] })).unwrap();
        assert_eq!(legend.modifiers_of(0b101), ["a", "c"]);
        assert_eq!(legend.modifiers_of(0b1000), Vec::<String>::new());
    }
}
