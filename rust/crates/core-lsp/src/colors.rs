//! Los colores que un servidor reconoce en un documento, y las formas que conoce de escribirlos.

use serde_json::{json, Value};

use crate::assist::number;
use crate::client::{parse_text_edit, LspClient};
use crate::types::{path_to_file_uri, LspError};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LspColor {
    pub start_line: u32,
    pub start_col_utf16: u32,
    pub end_line: u32,
    pub end_col_utf16: u32,
    pub argb: u32,
}

/// Una forma de escribir un color.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspColorForm {
    pub label: String,
    /// Lo que va en lugar del color que había.
    pub text: String,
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

    /// Cómo se puede escribir ese color en el sitio que dice.
    pub async fn color_forms(&self, path: &str, color: LspColor) -> Result<Vec<LspColorForm>, LspError> {
        if !self.provides("/colorProvider") {
            return Ok(Vec::new());
        }
        let [alpha, red, green, blue] = color.argb.to_be_bytes();
        let [red, green, blue] = [red, green, blue].map(|byte| f64::from(byte) / 255.0);
        let params = json!({
            "textDocument": { "uri": path_to_file_uri(path) },
            "color": { "red": red, "green": green, "blue": blue, "alpha": opacity_of(alpha) },
            "range": {
                "start": { "line": color.start_line, "character": color.start_col_utf16 },
                "end": { "line": color.end_line, "character": color.end_col_utf16 },
            },
        });
        let result = self.send_request("textDocument/colorPresentation", params).await?;
        Ok(result.as_array().into_iter().flatten().filter_map(|item| parse_form(item, &color)).collect())
    }
}

/// De 0 a 1, con los decimales justos: `0.48` y no `0.47843137254901963`, que es lo que se escribiría.
pub fn opacity_of(alpha: u8) -> f64 {
    let exact = f64::from(alpha) / 255.0;
    let short = [100.0, 1000.0].map(|places| (exact * places).round() / places);
    short.into_iter().find(|share| (share * 255.0).round() == f64::from(alpha)).unwrap_or(exact)
}

fn parse_color(item: &Value) -> Option<LspColor> {
    let color = item.get("color")?;
    let byte = |name: &str| color.get(name).and_then(Value::as_f64).map(|share| (share.clamp(0.0, 1.0) * 255.0).round() as u32);
    Some(LspColor {
        start_line: number(item, "/range/start/line")?,
        start_col_utf16: number(item, "/range/start/character")?,
        end_line: number(item, "/range/end/line")?,
        end_col_utf16: number(item, "/range/end/character")?,
        argb: byte("alpha").unwrap_or(0xFF) << 24 | byte("red")? << 16 | byte("green")? << 8 | byte("blue")?,
    })
}

/// Las que además cambian otra parte del documento se dejan fuera: solo se sabe escribir en su sitio.
fn parse_form(item: &Value, color: &LspColor) -> Option<LspColorForm> {
    let label = item.get("label")?.as_str()?.to_owned();
    if item.get("additionalTextEdits").and_then(Value::as_array).is_some_and(|edits| !edits.is_empty()) {
        return None;
    }
    let Some(edit) = item.get("textEdit").filter(|edit| !edit.is_null()) else {
        return Some(LspColorForm { text: label.clone(), label });
    };
    let edit = parse_text_edit(edit)?;
    let is_its_place = (edit.start_line, edit.start_col_utf16) == (color.start_line, color.start_col_utf16)
        && (edit.end_line, edit.end_col_utf16) == (color.end_line, color.end_col_utf16);
    is_its_place.then_some(LspColorForm { label, text: edit.new_text })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_color_comes_in_shares() {
        let range = json!({ "start": { "line": 1, "character": 4 }, "end": { "line": 1, "character": 8 } });
        let argb = |color: Value| parse_color(&json!({ "range": range, "color": color })).map(|color| (color.start_line, color.start_col_utf16, color.argb));
        assert_eq!(argb(json!({ "red": 1, "green": 0.5, "blue": 0, "alpha": 0.25 })), Some((1, 4, 0x40FF_8000)));
        assert_eq!(argb(json!({ "red": 2, "green": 0, "blue": 0 })), Some((1, 4, 0xFFFF_0000)));
        assert_eq!(argb(json!({ "red": 1 })), None);
    }
    #[test]
    fn opacity_is_written_short_and_does_not_drift() {
        assert_eq!([0, 0x80, 0x7A, 0x81, 0xFF].map(opacity_of), [0.0, 0.5, 0.48, 0.506, 1.0]);
        for alpha in 0..=255 {
            assert_eq!((opacity_of(alpha) * 255.0).round() as u8, alpha);
        }
    }

    #[test]
    fn only_what_fits_in_its_place_can_be_written() {
        let color = LspColor { start_line: 1, start_col_utf16: 4, end_line: 1, end_col_utf16: 8, argb: 0 };
        let edit = |end: u32| json!({ "range": { "start": { "line": 1, "character": 4 }, "end": { "line": 1, "character": end } }, "newText": "azul" });
        let text = |item: Value| parse_form(&item, &color).map(|form| form.text);
        assert_eq!(text(json!({ "label": "#00f" })).as_deref(), Some("#00f"));
        assert_eq!(text(json!({ "label": "blue", "textEdit": edit(8), "additionalTextEdits": [] })).as_deref(), Some("azul"));
        assert_eq!(text(json!({ "label": "blue", "textEdit": edit(9) })), None);
        assert_eq!(text(json!({ "label": "blue", "additionalTextEdits": [edit(8)] })), None);
    }
}
