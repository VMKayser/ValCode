//! Cliente JSON-RPC LSP asíncrono sobre `ByteDuplexChannel`.

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;

use core_protocol::ByteDuplexChannel;
use serde_json::{json, Value};
use tokio::sync::{mpsc, oneshot};
use tokio::time::timeout;

use crate::transport::{encode_lsp_message, LspFramingBuffer};
use crate::types::{
    file_uri_to_path, path_to_file_uri, LspCompletionItem, LspDiagnostic, LspError, LspHoverInfo,
    LspLocation, LspTextEdit,
};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(12);
const INITIALIZE_TIMEOUT: Duration = Duration::from_secs(20);

type PendingMap = StdMutex<HashMap<u64, oneshot::Sender<Result<Value, LspError>>>>;
pub type SharedDiagnosticsMap = Arc<StdMutex<HashMap<String, Vec<LspDiagnostic>>>>;

pub struct LspClient {
    channel: Arc<Box<dyn ByteDuplexChannel>>,
    outbound_tx: mpsc::Sender<Vec<u8>>,
    next_id: AtomicU64,
    alive: Arc<AtomicBool>,
    pending: Arc<PendingMap>,
    shared_diagnostics: SharedDiagnosticsMap,
    owned_paths: Arc<StdMutex<Vec<String>>>,
    reader_task: tokio::task::JoinHandle<()>,
    writer_task: tokio::task::JoinHandle<()>,
}

impl Drop for LspClient {
    fn drop(&mut self) {
        self.alive.store(false, Ordering::Release);
        self.clear_owned_diagnostics();
        self.reader_task.abort();
        self.writer_task.abort();
    }
}

impl LspClient {
    pub async fn start(
        channel: Box<dyn ByteDuplexChannel>,
        root_path: &str,
        shared_diagnostics: SharedDiagnosticsMap,
    ) -> Result<Arc<Self>, LspError> {
        let channel = Arc::new(channel);
        let (outbound_tx, mut outbound_rx) = mpsc::channel::<Vec<u8>>(64);
        let alive = Arc::new(AtomicBool::new(true));
        let pending: Arc<PendingMap> = Arc::new(StdMutex::new(HashMap::new()));
        let owned_paths: Arc<StdMutex<Vec<String>>> = Arc::new(StdMutex::new(Vec::new()));

        let writer_ch = Arc::clone(&channel);
        let writer_alive = Arc::clone(&alive);
        let writer_task = tokio::spawn(async move {
            while let Some(bytes) = outbound_rx.recv().await {
                if writer_ch.send(bytes).await.is_err() {
                    break;
                }
            }
            writer_alive.store(false, Ordering::Release);
        });

        let reader_ch = Arc::clone(&channel);
        let reader_tx = outbound_tx.clone();
        let reader_alive = Arc::clone(&alive);
        let reader_pending = Arc::clone(&pending);
        let reader_diags = Arc::clone(&shared_diagnostics);
        let reader_paths = Arc::clone(&owned_paths);
        let reader_task = tokio::spawn(async move {
            let mut framer = LspFramingBuffer::default();
            while let Some(chunk) = reader_ch.recv().await {
                framer.push_bytes(&chunk);
                while let Ok(Some(msg)) = framer.next_message() {
                    handle_inbound_message(
                        &msg,
                        &reader_tx,
                        &reader_pending,
                        &reader_diags,
                        &reader_paths,
                    )
                    .await;
                }
            }
            reader_alive.store(false, Ordering::Release);
            if let Ok(mut map) = reader_pending.lock() {
                for (_, tx) in map.drain() {
                    let _ = tx.send(Err(LspError::ChannelClosed));
                }
            }
        });

        let client = Arc::new(Self {
            channel,
            outbound_tx,
            next_id: AtomicU64::new(1),
            alive,
            pending,
            shared_diagnostics,
            owned_paths,
            reader_task,
            writer_task,
        });

        client.initialize(root_path).await?;
        Ok(client)
    }

    pub fn is_alive(&self) -> bool {
        self.alive.load(Ordering::Acquire)
    }

    pub fn clear_owned_diagnostics(&self) {
        if let (Ok(mut paths), Ok(mut diags)) = (
            self.owned_paths.lock(),
            self.shared_diagnostics.lock(),
        ) {
            for p in paths.drain(..) {
                diags.remove(&p);
            }
        }
    }

    async fn initialize(&self, root_path: &str) -> Result<(), LspError> {
        let root_uri = path_to_file_uri(root_path);
        let params = json!({
            "processId": null,
            "clientInfo": { "name": "ValCode", "version": "0.1.0" },
            "rootUri": root_uri,
            "workspaceFolders": [{ "uri": root_uri, "name": "workspace" }],
            "capabilities": {
                "general": {
                    "positionEncodings": ["utf-16"]
                },
                "textDocument": {
                    "synchronization": {
                        "didSave": true,
                        "willSave": false,
                        "willSaveWaitUntil": false
                    },
                    "completion": {
                        "completionItem": {
                            "snippetSupport": false,
                            "documentationFormat": ["markdown", "plaintext"]
                        }
                    },
                    "hover": {
                        "contentFormat": ["markdown", "plaintext"]
                    },
                    "definition": { "linkSupport": true },
                    "formatting": {},
                    "publishDiagnostics": { "relatedInformation": false }
                }
            }
        });

        let _ = self
            .send_request_with_timeout("initialize", params, INITIALIZE_TIMEOUT)
            .await?;
        self.send_notification("initialized", json!({})).await?;
        Ok(())
    }

    pub async fn did_open(
        &self,
        path: &str,
        language_id: &str,
        version: i32,
        text: &str,
    ) -> Result<(), LspError> {
        self.send_notification(
            "textDocument/didOpen",
            json!({
                "textDocument": {
                    "uri": path_to_file_uri(path),
                    "languageId": language_id,
                    "version": version,
                    "text": text
                }
            }),
        )
        .await
    }

    pub async fn did_change_full(
        &self,
        path: &str,
        version: i32,
        text: &str,
    ) -> Result<(), LspError> {
        self.send_notification(
            "textDocument/didChange",
            json!({
                "textDocument": {
                    "uri": path_to_file_uri(path),
                    "version": version
                },
                "contentChanges": [{ "text": text }]
            }),
        )
        .await
    }

    pub async fn did_save(&self, path: &str, text: Option<&str>) -> Result<(), LspError> {
        let mut params = json!({
            "textDocument": { "uri": path_to_file_uri(path) }
        });
        if let Some(t) = text {
            params["text"] = Value::String(t.to_string());
        }
        self.send_notification("textDocument/didSave", params).await
    }

    pub async fn did_close(&self, path: &str) -> Result<(), LspError> {
        if let Ok(mut diags) = self.shared_diagnostics.lock() {
            diags.remove(path);
        }
        self.send_notification(
            "textDocument/didClose",
            json!({
                "textDocument": { "uri": path_to_file_uri(path) }
            }),
        )
        .await
    }

    pub async fn completion(
        &self,
        path: &str,
        line: u32,
        col_utf16: u32,
    ) -> Result<Vec<LspCompletionItem>, LspError> {
        let result = self
            .send_request(
                "textDocument/completion",
                json!({
                    "textDocument": { "uri": path_to_file_uri(path) },
                    "position": { "line": line, "character": col_utf16 }
                }),
            )
            .await?;

        Ok(parse_completion_result(&result))
    }

    pub async fn hover(
        &self,
        path: &str,
        line: u32,
        col_utf16: u32,
    ) -> Result<Option<LspHoverInfo>, LspError> {
        let result = self
            .send_request(
                "textDocument/hover",
                json!({
                    "textDocument": { "uri": path_to_file_uri(path) },
                    "position": { "line": line, "character": col_utf16 }
                }),
            )
            .await?;

        Ok(parse_hover_result(&result))
    }

    pub async fn goto_definition(
        &self,
        path: &str,
        line: u32,
        col_utf16: u32,
    ) -> Result<Option<LspLocation>, LspError> {
        let result = self
            .send_request(
                "textDocument/definition",
                json!({
                    "textDocument": { "uri": path_to_file_uri(path) },
                    "position": { "line": line, "character": col_utf16 }
                }),
            )
            .await?;

        Ok(parse_definition_result(&result))
    }

    pub async fn format_document(
        &self,
        path: &str,
        tab_size: u32,
        insert_spaces: bool,
    ) -> Result<Vec<LspTextEdit>, LspError> {
        let result = self
            .send_request(
                "textDocument/formatting",
                json!({
                    "textDocument": { "uri": path_to_file_uri(path) },
                    "options": {
                        "tabSize": tab_size.max(1),
                        "insertSpaces": insert_spaces
                    }
                }),
            )
            .await?;

        Ok(parse_text_edits(&result))
    }

    pub async fn shutdown(&self) {
        let _ = self
            .send_request_with_timeout("shutdown", Value::Null, Duration::from_secs(2))
            .await;
        let _ = self.send_notification("exit", Value::Null).await;
        self.alive.store(false, Ordering::Release);
        self.clear_owned_diagnostics();
        let _ = self.channel.close().await;
    }

    async fn send_notification(&self, method: &str, params: Value) -> Result<(), LspError> {
        if !self.is_alive() {
            return Err(LspError::ChannelClosed);
        }
        let msg = json!({
            "jsonrpc": "2.0",
            "method": method,
            "params": params
        });
        let encoded = encode_lsp_message(&msg)?;
        self.outbound_tx
            .send(encoded)
            .await
            .map_err(|_| LspError::ChannelClosed)
    }

    async fn send_request(&self, method: &str, params: Value) -> Result<Value, LspError> {
        self.send_request_with_timeout(method, params, REQUEST_TIMEOUT)
            .await
    }

    async fn send_request_with_timeout(
        &self,
        method: &str,
        params: Value,
        wait_max: Duration,
    ) -> Result<Value, LspError> {
        if !self.is_alive() {
            return Err(LspError::ChannelClosed);
        }
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let msg = json!({
            "jsonrpc": "2.0",
            "id": id,
            "method": method,
            "params": params
        });
        let encoded = encode_lsp_message(&msg)?;

        let (tx, rx) = oneshot::channel();
        {
            let mut map = self.pending.lock().map_err(|_| LspError::ChannelClosed)?;
            map.insert(id, tx);
        }

        if self.outbound_tx.send(encoded).await.is_err() {
            if let Ok(mut map) = self.pending.lock() {
                map.remove(&id);
            }
            return Err(LspError::ChannelClosed);
        }

        match timeout(wait_max, rx).await {
            Ok(Ok(res)) => res,
            Ok(Err(_)) => Err(LspError::ChannelClosed),
            Err(_) => {
                if let Ok(mut map) = self.pending.lock() {
                    map.remove(&id);
                }
                Err(LspError::Timeout)
            }
        }
    }
}

async fn handle_inbound_message(
    msg: &Value,
    outbound_tx: &mpsc::Sender<Vec<u8>>,
    pending: &PendingMap,
    shared_diags: &SharedDiagnosticsMap,
    owned_paths: &StdMutex<Vec<String>>,
) {
    let has_id = !msg.get("id").map(Value::is_null).unwrap_or(true);
    let method = msg.get("method").and_then(Value::as_str);

    // 1. Petición iniciada por el servidor LSP (requiere respuesta para no bloquear).
    if has_id && method.is_some() {
        let id = msg.get("id").cloned().unwrap_or(Value::Null);
        let result = match method {
            Some("workspace/configuration") => {
                let count = msg
                    .pointer("/params/items")
                    .and_then(Value::as_array)
                    .map(|a| a.len())
                    .unwrap_or(0);
                Value::Array(vec![Value::Null; count])
            }
            _ => Value::Null,
        };
        let reply = json!({ "jsonrpc": "2.0", "id": id, "result": result });
        if let Ok(bytes) = encode_lsp_message(&reply) {
            let _ = outbound_tx.send(bytes).await;
        }
        return;
    }

    // 2. Respuesta JSON-RPC a una petición enviada por ValCode.
    if has_id && method.is_none() {
        if let Some(id) = msg.get("id").and_then(Value::as_u64) {
            let tx = pending.lock().ok().and_then(|mut m| m.remove(&id));
            if let Some(tx) = tx {
                if let Some(err) = msg.get("error") {
                    let code = err.get("code").and_then(Value::as_i64).unwrap_or(-1);
                    let detail = err
                        .get("message")
                        .and_then(Value::as_str)
                        .unwrap_or("error LSP desconocido")
                        .to_string();
                    let _ = tx.send(Err(LspError::Rpc { code, detail }));
                } else {
                    let result = msg.get("result").cloned().unwrap_or(Value::Null);
                    let _ = tx.send(Ok(result));
                }
            }
        }
        return;
    }

    // 3. Notificación del servidor (`textDocument/publishDiagnostics`).
    if method == Some("textDocument/publishDiagnostics") {
        let Some(params) = msg.get("params") else {
            return;
        };
        let Some(uri) = params.get("uri").and_then(Value::as_str) else {
            return;
        };
        let path = file_uri_to_path(uri);
        let list = parse_diagnostics_list(&path, params.get("diagnostics"));
        if let Ok(mut paths) = owned_paths.lock() {
            if !paths.contains(&path) {
                paths.push(path.clone());
            }
        }
        if let Ok(mut map) = shared_diags.lock() {
            if list.is_empty() {
                map.remove(&path);
            } else {
                map.insert(path, list);
            }
        }
    }
}

fn parse_diagnostics_list(path: &str, raw: Option<&Value>) -> Vec<LspDiagnostic> {
    let Some(arr) = raw.and_then(Value::as_array) else {
        return Vec::new();
    };
    arr.iter()
        .filter_map(|item| {
            let range = item.get("range")?;
            let start = range.get("start")?;
            let end = range.get("end")?;
            let message = item.get("message")?.as_str()?.to_string();
            let severity = item
                .get("severity")
                .and_then(Value::as_u64)
                .map(|s| s.clamp(1, 4) as u8)
                .unwrap_or(1);
            let source = item.get("source").and_then(Value::as_str).map(str::to_string);
            Some(LspDiagnostic {
                path: path.to_string(),
                line: start.get("line").and_then(Value::as_u64).unwrap_or(0) as u32,
                start_col_utf16: start.get("character").and_then(Value::as_u64).unwrap_or(0) as u32,
                end_line: end.get("line").and_then(Value::as_u64).unwrap_or(0) as u32,
                end_col_utf16: end.get("character").and_then(Value::as_u64).unwrap_or(0) as u32,
                severity,
                message,
                source,
            })
        })
        .collect()
}

fn parse_completion_result(val: &Value) -> Vec<LspCompletionItem> {
    let items = if let Some(arr) = val.as_array() {
        arr
    } else if let Some(arr) = val.get("items").and_then(Value::as_array) {
        arr
    } else {
        return Vec::new();
    };

    let mut out = Vec::with_capacity(items.len().min(80));
    for item in items.iter().take(80) {
        let Some(label) = item.get("label").and_then(Value::as_str) else {
            continue;
        };
        let insert_text = item
            .pointer("/textEdit/newText")
            .and_then(Value::as_str)
            .or_else(|| item.get("insertText").and_then(Value::as_str))
            .unwrap_or(label);
        let clean_insert = strip_basic_snippets(insert_text);
        let detail = item.get("detail").and_then(Value::as_str).map(str::to_string);
        let kind = item
            .get("kind")
            .and_then(Value::as_u64)
            .map(|k| k.min(255) as u8)
            .unwrap_or(1);
        let documentation = extract_markup_string(item.get("documentation"));
        out.push(LspCompletionItem {
            label: label.to_string(),
            detail,
            insert_text: clean_insert,
            kind,
            documentation,
        });
    }
    out
}

fn strip_basic_snippets(raw: &str) -> String {
    // Limpieza simple de marcadores `$0` / `${1:arg}` cuando snippetSupport=false aún devuelve plantilla.
    let mut out = String::with_capacity(raw.len());
    let chars: Vec<char> = raw.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '$' && i + 1 < chars.len() {
            if chars[i + 1].is_ascii_digit() {
                i += 2;
                while i < chars.len() && chars[i].is_ascii_digit() {
                    i += 1;
                }
                continue;
            }
            if chars[i + 1] == '{' {
                if let Some(close_rel) = chars[i + 2..].iter().position(|&c| c == '}') {
                    let inside: String = chars[i + 2..i + 2 + close_rel].iter().collect();
                    if let Some((_, default_txt)) = inside.split_once(':') {
                        out.push_str(default_txt);
                    }
                    i += 3 + close_rel;
                    continue;
                }
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

fn parse_hover_result(val: &Value) -> Option<LspHoverInfo> {
    if val.is_null() {
        return None;
    }
    let contents = val.get("contents")?;
    let markdown = if let Some(arr) = contents.as_array() {
        arr.iter()
            .filter_map(|v| extract_markup_string(Some(v)))
            .filter(|s| !s.trim().is_empty())
            .collect::<Vec<_>>()
            .join("\n\n")
    } else {
        extract_markup_string(Some(contents)).unwrap_or_default()
    };
    if markdown.trim().is_empty() {
        return None;
    }
    let range = val.get("range");
    Some(LspHoverInfo {
        markdown,
        start_line: range
            .and_then(|r| r.pointer("/start/line"))
            .and_then(Value::as_u64)
            .map(|n| n as u32),
        start_col_utf16: range
            .and_then(|r| r.pointer("/start/character"))
            .and_then(Value::as_u64)
            .map(|n| n as u32),
        end_line: range
            .and_then(|r| r.pointer("/end/line"))
            .and_then(Value::as_u64)
            .map(|n| n as u32),
        end_col_utf16: range
            .and_then(|r| r.pointer("/end/character"))
            .and_then(Value::as_u64)
            .map(|n| n as u32),
    })
}

fn extract_markup_string(val: Option<&Value>) -> Option<String> {
    let v = val?;
    if let Some(s) = v.as_str() {
        return Some(s.to_string());
    }
    if let Some(s) = v.get("value").and_then(Value::as_str) {
        if let Some(lang) = v.get("language").and_then(Value::as_str) {
            return Some(format!("```{lang}\n{s}\n```"));
        }
        return Some(s.to_string());
    }
    None
}

fn parse_definition_result(val: &Value) -> Option<LspLocation> {
    let first = if let Some(arr) = val.as_array() {
        arr.first()?
    } else if val.is_object() {
        val
    } else {
        return None;
    };

    if let Some(target_uri) = first.get("targetUri").and_then(Value::as_str) {
        let pos = first
            .pointer("/targetSelectionRange/start")
            .or_else(|| first.pointer("/targetRange/start"))?;
        return Some(LspLocation {
            path: file_uri_to_path(target_uri),
            line: pos.get("line").and_then(Value::as_u64).unwrap_or(0) as u32,
            col_utf16: pos.get("character").and_then(Value::as_u64).unwrap_or(0) as u32,
        });
    }

    let uri = first.get("uri").and_then(Value::as_str)?;
    let start = first.pointer("/range/start")?;
    Some(LspLocation {
        path: file_uri_to_path(uri),
        line: start.get("line").and_then(Value::as_u64).unwrap_or(0) as u32,
        col_utf16: start.get("character").and_then(Value::as_u64).unwrap_or(0) as u32,
    })
}

fn parse_text_edits(val: &Value) -> Vec<LspTextEdit> {
    let Some(arr) = val.as_array() else {
        return Vec::new();
    };
    let mut edits: Vec<LspTextEdit> = arr
        .iter()
        .filter_map(|item| {
            let start = item.pointer("/range/start")?;
            let end = item.pointer("/range/end")?;
            let new_text = item.get("newText")?.as_str()?.to_string();
            Some(LspTextEdit {
                start_line: start.get("line").and_then(Value::as_u64).unwrap_or(0) as u32,
                start_col_utf16: start.get("character").and_then(Value::as_u64).unwrap_or(0) as u32,
                end_line: end.get("line").and_then(Value::as_u64).unwrap_or(0) as u32,
                end_col_utf16: end.get("character").and_then(Value::as_u64).unwrap_or(0) as u32,
                new_text,
            })
        })
        .collect();
    // Orden inverso para aplicar múltiples edits sin desplazar rangos previos.
    edits.sort_by(|a, b| {
        b.start_line
            .cmp(&a.start_line)
            .then_with(|| b.start_col_utf16.cmp(&a.start_col_utf16))
    });
    edits
}
