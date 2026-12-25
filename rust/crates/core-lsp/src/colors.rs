//! Los colores que un servidor reconoce en un documento.

use serde_json::{json, Value};

use crate::assist::number;
use crate::client::LspClient;
use crate::types::{path_to_file_uri, LspError};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LspColor {
    /// Dónde empieza.
    pub line: u32,
    pub col_utf16: u32,
    pub argb: u32,
}

impl LspClient {
    /// Todos los del documento. `None` si este servidor no los busca.
    pub async fn document_colors(&self, path: &str) -> Result<Option<Vec<LspColor>>, LspError> {
        if !self.provides("/colorProvider") {
            return Ok(None);
        }
        let result = self.send_request("textDocument/documentColor", json!({ "textDocument": { "uri": path_to_file_uri(path) } })).await?;
        Ok(Some(result.as_array().into_iter().flatten().filter_map(parse_color).collect()))
    }
}

fn parse_color(item: &Value) -> Option<LspColor> {
    let color = item.get("color")?;
    let byte = |name: &str| color.get(name).and_then(Value::as_f64).map(|share| (share.clamp(0.0, 1.0) * 255.0).round() as u32);
    Some(LspColor {
        line: number(item, "/range/start/line")?,
        col_utf16: number(item, "/range/start/character")?,
        argb: byte("alpha").unwrap_or(0xFF) << 24 | byte("red")? << 16 | byte("green")? << 8 | byte("blue")?,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_color_comes_in_shares() {
        let range = json!({ "start": { "line": 1, "character": 4 }, "end": { "line": 1, "character": 8 } });
        let argb = |color: Value| parse_color(&json!({ "range": range, "color": color })).map(|color| (color.line, color.col_utf16, color.argb));
        assert_eq!(argb(json!({ "red": 1, "green": 0.5, "blue": 0, "alpha": 0.25 })), Some((1, 4, 0x40FF_8000)));
        assert_eq!(argb(json!({ "red": 2, "green": 0, "blue": 0 })), Some((1, 4, 0xFFFF_0000)));
        assert_eq!(argb(json!({ "red": 1 })), None);
    }
}
