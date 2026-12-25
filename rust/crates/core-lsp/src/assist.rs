//! Lo que un servidor sabe hacer con el código, además de sugerir: dónde se usa un nombre, cambiarlo en
//! todas partes, corregir un error y explicar los parámetros de una llamada.

use core_l10n::t;
use std::ops::Range;
use std::sync::atomic::Ordering;

use serde_json::{json, Value};

use crate::client::{extract_markup_string, parse_text_edit, LspClient};
use crate::types::{file_uri_to_path, path_to_file_uri, LspDiagnostic, LspError, LspTextEdit};

/// Más no se recorren con la vista.
const MAX_REFERENCES: usize = 5000;

/// Un trozo de un archivo, en columnas UTF-16.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspRange {
    pub path: String,
    pub start_line: u32,
    pub start_col_utf16: u32,
    pub end_line: u32,
    pub end_col_utf16: u32,
}

/// Lo que hay que cambiar en un archivo.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspFileEdits {
    pub path: String,
    pub edits: Vec<LspTextEdit>,
}

/// Lo que se puede cambiar de nombre en un sitio.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RenameTarget {
    /// El servidor no lo dice de antemano: vale la palabra que haya.
    Unknown,
    Nothing,
    Range { start_line: u32, start_col_utf16: u32, end_line: u32, end_col_utf16: u32, placeholder: Option<String> },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspCodeAction {
    pub title: String,
    /// `quickfix`, `refactor.extract`, `source.organizeImports`…
    pub kind: String,
    pub is_preferred: bool,
    /// Tal como la mandó el servidor.
    raw: Value,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LspSignature {
    pub label: String,
    pub documentation: Option<String>,
    /// Dónde está en `label` cada parámetro, en bytes, y qué significa.
    pub parameters: Vec<(Range<usize>, Option<String>)>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LspSignatureHelp {
    pub signatures: Vec<LspSignature>,
    pub active: usize,
    /// El que se está escribiendo, si es uno de los de la firma activa.
    pub active_parameter: Option<usize>,
}

/// Un sitio del mismo archivo donde está lo que se preguntó.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LspHighlight {
    pub start_line: u32,
    pub start_col_utf16: u32,
    pub end_line: u32,
    pub end_col_utf16: u32,
    /// Para qué se usa ahí: 1 es solo texto, 2 se lee y 3 se cambia.
    pub kind: u8,
}

fn at_position(path: &str, line: u32, col_utf16: u32) -> Value {
    json!({ "textDocument": { "uri": path_to_file_uri(path) }, "position": { "line": line, "character": col_utf16 } })
}

impl LspClient {
    /// Dónde se usa lo que hay ahí, empezando por donde se define. `None` si este servidor no lo sabe.
    pub async fn references(&self, path: &str, line: u32, col_utf16: u32) -> Result<Option<Vec<LspRange>>, LspError> {
        if !self.provides("/referencesProvider") {
            return Ok(None);
        }
        let mut params = at_position(path, line, col_utf16);
        params["context"] = json!({ "includeDeclaration": true });
        self.reading.finished().await?;
        let result = self.send_request("textDocument/references", params).await?;
        let mut found: Vec<LspRange> = result.as_array().into_iter().flatten().filter_map(parse_location).take(MAX_REFERENCES).collect();
        found.sort_by(|a, b| (&a.path, a.start_line, a.start_col_utf16).cmp(&(&b.path, b.start_line, b.start_col_utf16)));
        found.dedup();
        Ok(Some(found))
    }

    /// Dónde más está en ese archivo lo que hay ahí. `None` si este servidor no lo sabe.
    pub async fn document_highlights(&self, path: &str, line: u32, col_utf16: u32) -> Result<Option<Vec<LspHighlight>>, LspError> {
        if !self.provides("/documentHighlightProvider") {
            return Ok(None);
        }
        let result = self.send_request("textDocument/documentHighlight", at_position(path, line, col_utf16)).await?;
        Ok(result.as_array().map(|found| found.iter().filter_map(parse_highlight).collect()))
    }

    /// `None` si este servidor no sabe cambiar nombres.
    pub async fn prepare_rename(&self, path: &str, line: u32, col_utf16: u32) -> Result<Option<RenameTarget>, LspError> {
        if !self.has_rename() {
            return Ok(None);
        }
        if !self.provides("/renameProvider/prepareProvider") {
            return Ok(Some(RenameTarget::Unknown));
        }
        match self.send_request("textDocument/prepareRename", at_position(path, line, col_utf16)).await {
            Ok(result) => Ok(Some(parse_rename_target(&result))),
            // Así dicen que ahí no hay ningún nombre.
            Err(LspError::Rpc { .. }) => Ok(Some(RenameTarget::Nothing)),
            Err(e) => Err(e),
        }
    }

    pub fn has_rename(&self) -> bool {
        self.provides("/renameProvider")
    }

    pub async fn rename(&self, path: &str, line: u32, col_utf16: u32, new_name: &str) -> Result<Vec<LspFileEdits>, LspError> {
        let mut params = at_position(path, line, col_utf16);
        params["newName"] = json!(new_name);
        self.reading.finished().await?;
        parse_workspace_edit(&self.send_request("textDocument/rename", params).await?)
    }

    pub fn has_code_actions(&self) -> bool {
        self.provides("/codeActionProvider")
    }

    /// Lo que ofrece para `range`, donde están los errores `known`.
    pub async fn code_actions(&self, range: &LspRange, known: &[LspDiagnostic]) -> Result<Vec<LspCodeAction>, LspError> {
        if !self.has_code_actions() {
            return Ok(Vec::new());
        }
        let params = json!({
            "textDocument": { "uri": path_to_file_uri(&range.path) },
            "range": {
                "start": { "line": range.start_line, "character": range.start_col_utf16 },
                "end": { "line": range.end_line, "character": range.end_col_utf16 }
            },
            "context": {
                "diagnostics": known.iter().filter(|known| !known.raw.is_null()).map(|known| &known.raw).collect::<Vec<_>>(),
                "triggerKind": 1
            }
        });
        let result = self.send_request("textDocument/codeAction", params).await?;
        Ok(result.as_array().into_iter().flatten().filter_map(parse_code_action).collect())
    }

    /// Lo que cambia `action`, y la orden que hay que dar después, con lo que recibe.
    pub async fn code_action_steps(&self, action: &LspCodeAction) -> Result<(Vec<LspFileEdits>, Option<(String, Value)>), LspError> {
        let is_command = action.raw.get("command").is_some_and(Value::is_string);
        let mut full = action.raw.clone();
        if !is_command && full.get("edit").is_none() && self.provides("/codeActionProvider/resolveProvider") {
            full = self.send_request("codeAction/resolve", full).await?;
        }
        let edits = full.get("edit").map_or_else(|| Ok(Vec::new()), parse_workspace_edit)?;
        // Una orden suelta es ella misma la acción.
        let command = if is_command { Some(&full) } else { full.get("command").filter(|command| command.is_object()) };
        let command = command.and_then(|command| {
            let arguments = command.get("arguments").cloned().unwrap_or_else(|| json!([]));
            Some((command.get("command")?.as_str()?.to_owned(), arguments))
        });
        Ok((edits, command))
    }

    /// Lo que cambia `action`. Si la hace el servidor con una orden suya, espera a que diga qué cambiar.
    pub async fn code_action_edits(&self, action: &LspCodeAction) -> Result<Vec<LspFileEdits>, LspError> {
        let (mut edits, command) = self.code_action_steps(action).await?;
        if let Some((name, arguments)) = command {
            match self.command_edits(&name, arguments).await {
                Ok(asked) => edits.extend(asked),
                // Con los cambios ya hechos no hace falta la orden: muchas solo mueven el cursor de otro editor.
                Err(e) if edits.is_empty() || matches!(e, LspError::Protocol(_)) => return Err(e),
                Err(_) => {}
            }
        }
        Ok(edits)
    }

    /// Le da al servidor una orden suya. Devuelve lo que pidió cambiar mientras la cumplía.
    pub async fn command_edits(&self, name: &str, arguments: Value) -> Result<Vec<LspFileEdits>, LspError> {
        self.asked_edits.is_expected.store(true, Ordering::Release);
        let done = self.send_request("workspace/executeCommand", json!({ "command": name, "arguments": arguments })).await;
        self.asked_edits.is_expected.store(false, Ordering::Release);
        let asked = std::mem::take(&mut *self.asked_edits.list.lock().unwrap_or_else(|p| p.into_inner()));
        if asked.is_empty() {
            done?;
        }
        let edits: Result<Vec<_>, _> = asked.iter().map(parse_workspace_edit).collect();
        Ok(edits?.concat())
    }

    /// Lo que, al escribirlo, abre la ayuda de los parámetros: un paréntesis, una coma…
    pub fn signature_triggers(&self) -> Vec<String> {
        let of = |pointer: &str| self.capability(pointer).and_then(Value::as_array).cloned().unwrap_or_default();
        let both = [of("/signatureHelpProvider/triggerCharacters"), of("/signatureHelpProvider/retriggerCharacters")].concat();
        both.iter().filter_map(Value::as_str).map(str::to_owned).collect()
    }

    pub async fn signature_help(&self, path: &str, line: u32, col_utf16: u32) -> Result<Option<LspSignatureHelp>, LspError> {
        if !self.provides("/signatureHelpProvider") {
            return Ok(None);
        }
        let result = self.send_request("textDocument/signatureHelp", at_position(path, line, col_utf16)).await?;
        Ok(parse_signature_help(&result))
    }
}

pub(crate) fn number(value: &Value, pointer: &str) -> Option<u32> {
    value.pointer(pointer).and_then(Value::as_u64).map(|n| n as u32)
}

pub fn parse_location(item: &Value) -> Option<LspRange> {
    Some(LspRange {
        path: file_uri_to_path(item.get("uri")?.as_str()?),
        start_line: number(item, "/range/start/line")?,
        start_col_utf16: number(item, "/range/start/character")?,
        end_line: number(item, "/range/end/line")?,
        end_col_utf16: number(item, "/range/end/character")?,
    })
}

fn parse_highlight(item: &Value) -> Option<LspHighlight> {
    Some(LspHighlight {
        start_line: number(item, "/range/start/line")?,
        start_col_utf16: number(item, "/range/start/character")?,
        end_line: number(item, "/range/end/line")?,
        end_col_utf16: number(item, "/range/end/character")?,
        kind: number(item, "/kind").map_or(1, |kind| kind as u8),
    })
}

fn parse_rename_target(result: &Value) -> RenameTarget {
    if result.get("defaultBehavior").and_then(Value::as_bool) == Some(true) {
        return RenameTarget::Unknown;
    }
    let range = result.get("range").unwrap_or(result);
    let at = |pointer: &str| number(range, pointer);
    let (Some(start_line), Some(start_col_utf16), Some(end_line), Some(end_col_utf16)) =
        (at("/start/line"), at("/start/character"), at("/end/line"), at("/end/character"))
    else {
        return RenameTarget::Nothing;
    };
    let placeholder = result.get("placeholder").and_then(Value::as_str).map(str::to_owned);
    RenameTarget::Range { start_line, start_col_utf16, end_line, end_col_utf16, placeholder }
}

/// Los cambios de cada archivo. Es un error que pida crear, mover o borrar alguno: a medias dejaría el
/// proyecto roto.
pub fn parse_workspace_edit(edit: &Value) -> Result<Vec<LspFileEdits>, LspError> {
    let mut files: Vec<LspFileEdits> = Vec::new();
    let mut add = |uri: &str, raw: &Value| -> Result<(), LspError> {
        let raw = raw.as_array().map_or(&[][..], Vec::as_slice);
        let edits: Vec<LspTextEdit> = raw.iter().filter_map(parse_text_edit).collect();
        if edits.len() != raw.len() {
            return Err(LspError::Protocol(t!("un cambio que no se entiende").into()));
        }
        let path = file_uri_to_path(uri);
        match files.iter_mut().find(|file| file.path == path) {
            Some(file) => file.edits.extend(edits),
            None if edits.is_empty() => {}
            None => files.push(LspFileEdits { path, edits }),
        }
        Ok(())
    };
    // Con los dos, el que manda es `documentChanges`.
    if let Some(changes) = edit.get("documentChanges").and_then(Value::as_array) {
        for change in changes {
            let uri = change.pointer("/textDocument/uri").and_then(Value::as_str);
            let uri = uri.ok_or_else(|| LspError::Protocol(t!("el cambio crea, mueve o borra archivos, y eso aún no se puede").into()))?;
            add(uri, &change["edits"])?;
        }
    } else if let Some(changes) = edit.get("changes").and_then(Value::as_object) {
        for (uri, edits) in changes {
            add(uri, edits)?;
        }
    }
    Ok(files)
}

/// `None` para las que el servidor manda diciendo que aquí no se pueden aplicar: serían casi todas.
fn parse_code_action(item: &Value) -> Option<LspCodeAction> {
    if item.get("disabled").is_some() {
        return None;
    }
    Some(LspCodeAction {
        title: item.get("title")?.as_str()?.to_owned(),
        kind: item.get("kind").and_then(Value::as_str).unwrap_or_default().to_owned(),
        is_preferred: item.get("isPreferred").and_then(Value::as_bool).unwrap_or(false),
        raw: item.clone(),
    })
}

fn parse_signature_help(result: &Value) -> Option<LspSignatureHelp> {
    let signatures: Vec<&Value> = result.get("signatures")?.as_array()?.iter().collect();
    let last = signatures.len().checked_sub(1)?;
    let active = (number(result, "/activeSignature").unwrap_or(0) as usize).min(last);
    let index = number(signatures[active], "/activeParameter").or_else(|| number(result, "/activeParameter")).unwrap_or(0) as usize;
    let signatures: Vec<LspSignature> = signatures.into_iter().map(parse_signature).collect();
    let active_parameter = (index < signatures[active].parameters.len()).then_some(index);
    Some(LspSignatureHelp { signatures, active, active_parameter })
}

fn parse_signature(item: &Value) -> LspSignature {
    let label = item.get("label").and_then(Value::as_str).unwrap_or_default().to_owned();
    let mut from = 0;
    let parameters = item.get("parameters").and_then(Value::as_array).into_iter().flatten().map(|parameter| {
        let range = match &parameter["label"] {
            // Cada uno se busca detrás del anterior: `a` está también dentro de `datos`.
            Value::String(name) => label[from..].find(name.as_str()).map(|at| from + at..from + at + name.len()),
            ends => {
                let byte = |pointer: &str| utf16_to_byte(&label, number(ends, pointer)?);
                byte("/0").zip(byte("/1")).map(|(start, end)| start..end.max(start))
            }
        };
        let range = range.unwrap_or(from..from);
        from = range.end;
        (range, extract_markup_string(parameter.get("documentation")))
    });
    LspSignature { parameters: parameters.collect(), documentation: extract_markup_string(item.get("documentation")), label }
}

fn utf16_to_byte(text: &str, col: u32) -> Option<usize> {
    let mut units = 0;
    for (at, c) in text.char_indices() {
        if units >= col {
            return Some(at);
        }
        units += c.len_utf16() as u32;
    }
    (units >= col).then_some(text.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn range(line: u32, from: u32, to: u32) -> Value {
        json!({ "start": { "line": line, "character": from }, "end": { "line": line, "character": to } })
    }

    #[test]
    fn a_workspace_edit_groups_by_file_in_both_shapes() {
        let edit = json!({ "range": range(1, 2, 3), "newText": "b" });
        let old = parse_workspace_edit(&json!({ "changes": { "file:///ws/a%20b.rs": [edit, edit] } })).unwrap();
        assert_eq!((old.len(), old[0].path.as_str(), old[0].edits.len()), (1, "/ws/a b.rs", 2));
        let change = |uri: &str| json!({ "textDocument": { "uri": uri, "version": 1 }, "edits": [edit] });
        let new = parse_workspace_edit(&json!({
            "documentChanges": [change("file:///ws/a.rs"), change("file:///ws/b.rs"), change("file:///ws/a.rs")],
            "changes": { "file:///ws/no.rs": [edit] }
        }));
        let new = new.unwrap();
        assert_eq!(new.iter().map(|file| (file.path.as_str(), file.edits.len())).collect::<Vec<_>>(), [("/ws/a.rs", 2), ("/ws/b.rs", 1)]);
        assert!(parse_workspace_edit(&Value::Null).unwrap().is_empty());
    }

    #[test]
    fn an_edit_it_cannot_apply_whole_is_an_error() {
        let moves = json!({ "documentChanges": [{ "kind": "rename", "oldUri": "file:///a", "newUri": "file:///b" }] });
        assert!(parse_workspace_edit(&moves).is_err());
        let broken = json!({ "changes": { "file:///a": [{ "newText": "x" }] } });
        assert!(parse_workspace_edit(&broken).is_err());
    }

    #[test]
    fn the_name_to_change_comes_in_three_shapes() {
        let found = |placeholder: Option<&str>| RenameTarget::Range {
            start_line: 4,
            start_col_utf16: 1,
            end_line: 4,
            end_col_utf16: 6,
            placeholder: placeholder.map(str::to_owned),
        };
        assert_eq!(parse_rename_target(&range(4, 1, 6)), found(None));
        assert_eq!(parse_rename_target(&json!({ "range": range(4, 1, 6), "placeholder": "total" })), found(Some("total")));
        assert_eq!(parse_rename_target(&json!({ "defaultBehavior": true })), RenameTarget::Unknown);
        assert_eq!(parse_rename_target(&Value::Null), RenameTarget::Nothing);
    }

    #[test]
    fn parameters_are_found_by_name_or_by_position() {
        let help = parse_signature_help(&json!({
            "signatures": [
                { "label": "f(datos: ñ, a: b)", "parameters": [{ "label": "datos: ñ" }, { "label": "a: b", "documentation": "el segundo" }] },
                { "label": "g(ñ, 😀x)", "activeParameter": 1, "parameters": [{ "label": [2, 3] }, { "label": [5, 8] }] },
                { "label": "h()" }
            ],
            "activeSignature": 0,
            "activeParameter": 1
        }));
        let help = help.unwrap();
        let named = |signature: &LspSignature| signature.parameters.iter().map(|(at, _)| signature.label[at.clone()].to_owned()).collect::<Vec<_>>();
        assert_eq!(named(&help.signatures[0]), ["datos: ñ", "a: b"]);
        assert_eq!(named(&help.signatures[1]), ["ñ", "😀x"]);
        assert_eq!((help.active, help.active_parameter), (0, Some(1)));
        assert_eq!(help.signatures[0].parameters[1].1.as_deref(), Some("el segundo"));

        // Ya se escribieron más de los que tiene, o no hay ninguna firma.
        let past = json!({ "signatures": [{ "label": "h()" }], "activeSignature": 7, "activeParameter": 3 });
        assert_eq!(parse_signature_help(&past).map(|help| (help.active, help.active_parameter)), Some((0, None)));
        assert_eq!(parse_signature_help(&json!({ "signatures": [] })), None);
        assert_eq!(parse_signature_help(&Value::Null), None);
    }
}
