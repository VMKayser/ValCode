//! CodeLens: lo que un servidor escribe encima de una línea, como «3 referencias» o «▶ Run Test».

use serde_json::{json, Value};

use crate::assist::{number, parse_location, LspRange};
use crate::client::LspClient;
use crate::types::{path_to_file_uri, LspError};

/// Más no caben en un archivo que alguien lea.
const MAX_LENSES: usize = 2000;
/// La orden con que rust-analyzer pide ejecutar algo.
pub(crate) const RUN_CARGO: &str = "rust-analyzer.runSingle";

#[derive(Debug, Clone, PartialEq)]
pub struct LspCodeLens {
    pub line: u32,
    /// Lo que hay escrito. `None` si falta preguntarlo con [`LspClient::resolve_code_lens`].
    pub title: Option<String>,
    pub order: LensOrder,
    raw: Value,
}

/// Lo que se hace al pulsarlo.
#[derive(Debug, Clone, Default, PartialEq)]
pub enum LensOrder {
    /// Nada: solo cuenta algo, o pide lo que ValCode no sabe hacer.
    #[default]
    Nothing,
    /// Enseñar esos sitios.
    Show(Vec<LspRange>),
    /// Ejecutar algo en una terminal.
    Terminal { command: String, folder: String },
    /// Una orden de quien lo escribió, con lo que recibe.
    Command { name: String, arguments: Value },
}

impl LspClient {
    /// Los de un documento, por orden. `None` si este servidor no los tiene.
    pub async fn code_lenses(&self, path: &str) -> Result<Option<Vec<LspCodeLens>>, LspError> {
        if !self.provides("/codeLensProvider") {
            return Ok(None);
        }
        let params = json!({ "textDocument": { "uri": path_to_file_uri(path) } });
        let result = self.send_request("textDocument/codeLens", params).await?;
        let mut found: Vec<LspCodeLens> = result.as_array().into_iter().flatten().take(MAX_LENSES).filter_map(|item| self.parse_code_lens(item)).collect();
        found.sort_by_key(|lens| lens.line);
        Ok(Some(found))
    }

    /// El mismo con lo que le faltaba. Si no lo dice, se queda sin nada escrito.
    pub async fn resolve_code_lens(&self, lens: &LspCodeLens) -> Result<LspCodeLens, LspError> {
        let full = self.send_request("codeLens/resolve", lens.raw.clone()).await?;
        let found = self.parse_code_lens(&full).filter(|found| found.title.is_some());
        Ok(found.unwrap_or_else(|| LspCodeLens { title: Some(String::new()), ..lens.clone() }))
    }

    fn parse_code_lens(&self, item: &Value) -> Option<LspCodeLens> {
        let line = number(item, "/range/start/line")?;
        let command = item.get("command").filter(|command| command.is_object());
        let title = command.map(|command| command.get("title").and_then(Value::as_str).unwrap_or_default().to_owned());
        let title = title.or_else(|| (!self.provides("/codeLensProvider/resolveProvider")).then(String::new));
        let order = command.map(|command| self.order_of(command)).unwrap_or_default();
        Some(LspCodeLens { line, title, order, raw: item.clone() })
    }

    fn order_of(&self, command: &Value) -> LensOrder {
        let name = command.get("command").and_then(Value::as_str).unwrap_or_default();
        let arguments = command.get("arguments").cloned().unwrap_or_else(|| json!([]));
        if name.is_empty() {
            return LensOrder::Nothing;
        }
        if name == RUN_CARGO {
            return cargo_command(&arguments[0]).unwrap_or_default();
        }
        // Cada uno llama a su manera a enseñar sitios, pero todos dicen lo mismo: desde dónde y cuáles.
        if let (Some(_), Some(_), Some(places)) = (arguments[0].as_str(), number(&arguments[1], "/line"), arguments[2].as_array()) {
            let mut places: Vec<LspRange> = places.iter().filter_map(parse_location).collect();
            places.sort_by(|a, b| (&a.path, a.start_line, a.start_col_utf16).cmp(&(&b.path, b.start_line, b.start_col_utf16)));
            return if places.is_empty() { LensOrder::Nothing } else { LensOrder::Show(places) };
        }
        let known = self.capability("/executeCommandProvider/commands").and_then(Value::as_array);
        // Las extensiones registran las suyas cuando quieren y no las anuncian.
        if self.is_extensions() || known.is_some_and(|known| known.iter().any(|known| known == name)) {
            return LensOrder::Command { name: name.to_owned(), arguments };
        }
        LensOrder::Nothing
    }
}

/// La orden de terminal de lo que rust-analyzer llama «runnable».
fn cargo_command(runnable: &Value) -> Option<LensOrder> {
    let args = runnable.get("args")?;
    let text = |key: &str| args.get(key).and_then(Value::as_str);
    let words = |key: &str| args.get(key).and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(shell_word).collect::<Vec<_>>();
    let folder = text("cwd").or_else(|| text("workspaceRoot"))?.to_owned();
    let mut line: Vec<String> = Vec::new();
    for (name, value) in args.get("environment").and_then(Value::as_object).into_iter().flatten() {
        // Con otro nombre no sería una variable, sino parte de la orden.
        let is_name = !name.is_empty() && name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') && !name.starts_with(|c: char| c.is_ascii_digit());
        if let Some(value) = value.as_str().filter(|_| is_name) {
            line.push(format!("{name}={}", shell_word(value)));
        }
    }
    if runnable.get("kind").and_then(Value::as_str) == Some("shell") {
        line.push(shell_word(text("program")?));
        line.extend(words("args"));
    } else {
        line.push(shell_word(text("overrideCargo").unwrap_or("cargo")));
        line.extend(words("cargoArgs"));
        let after = words("executableArgs");
        if !after.is_empty() {
            line.push("--".to_owned());
            line.extend(after);
        }
    }
    Some(LensOrder::Terminal { command: line.join(" "), folder })
}

/// Una palabra de una orden, entre comillas si la shell fuera a entender en ella otra cosa.
fn shell_word(word: &str) -> String {
    let is_plain = !word.is_empty() && word.chars().all(|c| c.is_ascii_alphanumeric() || "-_=+./:,@%".contains(c));
    if is_plain { word.to_owned() } else { format!("'{}'", word.replace('\'', r"'\''")) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_runnable_becomes_one_line_the_shell_cannot_misread() {
        let runnable = json!({
            "label": "test tests::suma", "kind": "cargo",
            "args": {
                "environment": { "RUSTC_TOOLCHAIN": "/opt/rust 1", "A; rm -rf": "x" },
                "cwd": "/ws/app", "workspaceRoot": "/ws",
                "cargoArgs": ["test", "--package", "app", "--lib"],
                "executableArgs": ["tests::suma", "--exact", "a'b; ls"]
            }
        });
        let command = r"RUSTC_TOOLCHAIN='/opt/rust 1' cargo test --package app --lib -- tests::suma --exact 'a'\''b; ls'";
        assert_eq!(cargo_command(&runnable), Some(LensOrder::Terminal { command: command.into(), folder: "/ws/app".into() }));
        let shell = json!({ "kind": "shell", "args": { "program": "buck2", "args": ["run", "//app"], "cwd": "/ws" } });
        assert_eq!(cargo_command(&shell), Some(LensOrder::Terminal { command: "buck2 run //app".into(), folder: "/ws".into() }));
        assert_eq!(cargo_command(&json!({ "args": { "cargoArgs": ["run"] } })), None);
        assert_eq!(cargo_command(&Value::Null), None);
    }
}
