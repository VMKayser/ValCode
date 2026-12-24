//! Cliente JSON-RPC LSP asíncrono sobre `ByteDuplexChannel`.

use core_l10n::t;
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex as StdMutex, OnceLock};
use std::time::Duration;

use core_protocol::{ByteDuplexChannel, OutputSignal};
use serde_json::{json, Value};
use tokio::sync::{mpsc, oneshot};
use tokio::time::timeout;

use crate::reading::ProjectReading;
use crate::transport::{encode_lsp_message, LspFramingBuffer};
use crate::types::{
    file_uri_to_path, path_to_file_uri, LspCompletionItem, LspCompletionList, LspDiagnostic, LspError, LspHoverInfo,
    LspLocation, LspSymbol, LspTextEdit,
};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(12);
/// Un archivo que cambió en el disco sin estar abierto, con lo que dice ahora.
#[derive(Debug, Clone)]
pub struct ChangedFile {
    pub path: String,
    pub language_id: String,
    pub text: String,
}

/// La versión de un documento que se abrió solo para que el servidor lo lea.
const ONLY_READING: u64 = u64::MAX;
/// Leer más archivos de una vez tendría al servidor ocupado demasiado rato.
const MAX_READ_AGAIN: usize = 60;
const INITIALIZE_TIMEOUT: Duration = Duration::from_secs(20);

type PendingMap = StdMutex<HashMap<u64, oneshot::Sender<Result<Value, LspError>>>>;

/// Lo último que dijo cada servidor de cada archivo.
#[derive(Default)]
pub struct Diagnostics {
    by_path: StdMutex<HashMap<String, Vec<LspDiagnostic>>>,
    /// Lo que ValCode encuentra por su cuenta, sin servidor.
    own: StdMutex<HashMap<String, Vec<LspDiagnostic>>>,
    /// Avisa de cada cambio a quien duerma esperándolo.
    pub changed: OutputSignal,
}

impl Diagnostics {
    pub fn read<T>(&self, look: impl FnOnce(&HashMap<String, Vec<LspDiagnostic>>) -> T) -> T {
        look(&self.by_path.lock().unwrap_or_else(|p| p.into_inner()))
    }

    pub fn for_path(&self, path: &str) -> Vec<LspDiagnostic> {
        let mut found = self.read(|all| all.get(path).cloned().unwrap_or_default());
        found.extend(self.own.lock().unwrap_or_else(|p| p.into_inner()).get(path).into_iter().flatten().cloned());
        found
    }

    pub fn all(&self) -> Vec<LspDiagnostic> {
        let mut found: Vec<LspDiagnostic> = self.read(|all| all.values().flatten().cloned().collect());
        found.extend(self.own.lock().unwrap_or_else(|p| p.into_inner()).values().flatten().cloned());
        found
    }

    /// Lo que encontró ValCode en un archivo, en lugar de lo que hubiera. Devuelve si cambió algo.
    pub fn set_own(&self, path: &str, found: Vec<LspDiagnostic>) -> bool {
        Self::replace(&self.own, &self.changed, path.to_owned(), found)
    }

    fn set(&self, path: String, found: Vec<LspDiagnostic>) {
        Self::replace(&self.by_path, &self.changed, path, found);
    }

    fn replace(into: &StdMutex<HashMap<String, Vec<LspDiagnostic>>>, changed: &OutputSignal, path: String, found: Vec<LspDiagnostic>) -> bool {
        let mut by_path = into.lock().unwrap_or_else(|p| p.into_inner());
        let before = if found.is_empty() { by_path.remove(&path) } else { by_path.insert(path.clone(), found) };
        let is_same = by_path.get(&path) == before.as_ref();
        drop(by_path);
        if !is_same {
            changed.notify();
        }
        !is_same
    }
}

/// Los ajustes que los servidores piden o reciben, ya en forma de árbol.
#[derive(Default)]
pub struct ServerSettings {
    pub all: Value,
    /// Hay algo más que los de ValCode: de una extensión, o escrito a mano.
    pub is_custom: bool,
}

impl ServerSettings {
    /// Lo que hay en `a.b.c`; sin nada, `null`, y el servidor usa lo suyo.
    fn section(&self, path: Option<&str>) -> Value {
        let mut parts = path.into_iter().flat_map(|path| path.split('.')).filter(|part| !part.is_empty());
        parts.try_fold(&self.all, |at, part| at.get(part)).cloned().unwrap_or_default()
    }
}

/// Los cambios que pide el servidor mientras cumple una orden. Fuera de eso se le dice que no.
#[derive(Default)]
pub(crate) struct AskedEdits {
    pub(crate) is_expected: AtomicBool,
    pub(crate) list: StdMutex<Vec<Value>>,
}

pub struct LspClient {
    channel: Arc<Box<dyn ByteDuplexChannel>>,
    outbound_tx: mpsc::Sender<Vec<u8>>,
    next_id: AtomicU64,
    alive: Arc<AtomicBool>,
    pending: Arc<PendingMap>,
    diagnostics: Arc<Diagnostics>,
    owned_paths: Arc<StdMutex<Vec<String>>>,
    /// Los documentos que tiene abiertos y la revisión que conoce de cada uno.
    open_docs: StdMutex<HashMap<String, u64>>,
    /// Lo que dijo al arrancar que sabe hacer.
    capabilities: OnceLock<Value>,
    pub(crate) asked_edits: Arc<AskedEdits>,
    pub(crate) reading: Arc<ProjectReading>,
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
        diagnostics: Arc<Diagnostics>,
        settings: Arc<StdMutex<ServerSettings>>,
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
        let reader_diags = Arc::clone(&diagnostics);
        let reader_paths = Arc::clone(&owned_paths);
        let reader_settings = Arc::clone(&settings);
        let asked_edits = Arc::<AskedEdits>::default();
        let reader_edits = Arc::clone(&asked_edits);
        let reading = Arc::<ProjectReading>::default();
        let reader_reading = Arc::clone(&reading);
        let reader_task = tokio::spawn(async move {
            let mut framer = LspFramingBuffer::default();
            while let Some(chunk) = reader_ch.recv().await {
                framer.push_bytes(&chunk);
                while let Ok(Some(msg)) = framer.next_message() {
                    if msg["method"] == "$/progress" {
                        reader_reading.on_progress(&msg["params"]);
                        continue;
                    }
                    handle_inbound_message(
                        &msg,
                        &reader_tx,
                        &reader_pending,
                        &reader_diags,
                        &reader_paths,
                        &reader_settings,
                        &reader_edits,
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
            diagnostics,
            owned_paths,
            open_docs: StdMutex::default(),
            capabilities: OnceLock::new(),
            asked_edits,
            reading,
            reader_task,
            writer_task,
        });

        client.initialize(root_path).await?;
        let custom = {
            let settings = settings.lock().unwrap_or_else(|p| p.into_inner());
            settings.is_custom.then(|| settings.all.clone())
        };
        if let Some(settings) = custom {
            client.settings_changed(settings).await?;
        }
        Ok(client)
    }

    pub fn is_alive(&self) -> bool {
        self.alive.load(Ordering::Acquire)
    }

    pub fn clear_owned_diagnostics(&self) {
        let paths = std::mem::take(&mut *self.owned_paths.lock().unwrap_or_else(|p| p.into_inner()));
        paths.into_iter().for_each(|path| self.diagnostics.set(path, Vec::new()));
    }

    fn open_docs(&self) -> std::sync::MutexGuard<'_, HashMap<String, u64>> {
        self.open_docs.lock().unwrap_or_else(|p| p.into_inner())
    }

    pub fn has_open(&self, path: &str) -> bool {
        self.open_docs().contains_key(path)
    }

    /// Le cuenta cómo está el documento si no lo sabe ya. Devuelve si hizo falta.
    pub async fn sync_document(
        &self,
        path: &str,
        language_id: &str,
        revision: u64,
        text: impl FnOnce() -> String,
    ) -> Result<bool, LspError> {
        let known = self.open_docs().get(path).copied();
        if known == Some(revision) {
            return Ok(false);
        }
        // `version` es de 32 bits en el protocolo y solo tiene que crecer.
        let version = (revision & 0x7fff_ffff) as i32;
        if known.is_none() {
            self.did_open(path, language_id, version, &text()).await?;
        } else {
            self.did_change_full(path, version, &text()).await?;
        }
        self.open_docs().insert(path.to_owned(), revision);
        Ok(true)
    }

    async fn initialize(&self, root_path: &str) -> Result<(), LspError> {
        let root_uri = path_to_file_uri(root_path);
        let params = json!({
            "processId": null,
            "clientInfo": { "name": "ValCode", "version": "0.1.0" },
            "rootUri": root_uri,
            "workspaceFolders": [{ "uri": root_uri, "name": "workspace" }],
            "capabilities": {
                "workspace": {
                    "configuration": true,
                    "applyEdit": true,
                    "workspaceEdit": { "documentChanges": true, "resourceOperations": [] },
                    "executeCommand": {},
                    "didChangeConfiguration": { "dynamicRegistration": false }
                },
                "window": { "workDoneProgress": true },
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
                        "contextSupport": true,
                        "completionItem": {
                            "snippetSupport": true,
                            "deprecatedSupport": true,
                            "preselectSupport": true,
                            "labelDetailsSupport": true,
                            "tagSupport": { "valueSet": [1] },
                            "resolveSupport": { "properties": ["documentation", "detail", "additionalTextEdits"] },
                            "documentationFormat": ["markdown", "plaintext"]
                        },
                        "completionItemKind": { "valueSet": (1..=25).collect::<Vec<u8>>() }
                    },
                    "hover": {
                        "contentFormat": ["markdown", "plaintext"]
                    },
                    "definition": { "linkSupport": true },
                    "documentSymbol": {
                        "hierarchicalDocumentSymbolSupport": true,
                        "symbolKind": { "valueSet": (1..=26).collect::<Vec<u8>>() },
                        "tagSupport": { "valueSet": [1] }
                    },
                    "formatting": {},
                    "references": {},
                    "rename": { "prepareSupport": true },
                    "codeAction": {
                        "isPreferredSupport": true,
                        "disabledSupport": true,
                        "dataSupport": true,
                        "resolveSupport": { "properties": ["edit"] },
                        "codeActionLiteralSupport": {
                            "codeActionKind": { "valueSet": ["", "quickfix", "refactor", "refactor.extract", "refactor.inline", "refactor.rewrite", "source", "source.organizeImports", "source.fixAll"] }
                        }
                    },
                    "signatureHelp": {
                        "contextSupport": false,
                        "signatureInformation": {
                            "documentationFormat": ["markdown", "plaintext"],
                            "parameterInformation": { "labelOffsetSupport": true },
                            "activeParameterSupport": true
                        }
                    },
                    "publishDiagnostics": { "relatedInformation": false, "codeDescriptionSupport": false, "dataSupport": true }
                }
            }
        });

        let mut result = self
            .send_request_with_timeout("initialize", params, INITIALIZE_TIMEOUT)
            .await?;
        let _ = self.capabilities.set(result["capabilities"].take());
        self.send_notification("initialized", json!({})).await?;
        Ok(())
    }

    /// Algunos servidores leen los ajustes de aquí; otros los vuelven a pedir.
    pub async fn settings_changed(&self, all: Value) -> Result<(), LspError> {
        self.send_notification("workspace/didChangeConfiguration", json!({ "settings": all })).await
    }

    /// Avisa de archivos que cambiaron en el disco sin estar abiertos.
    pub async fn files_changed(&self, paths: &[String]) -> Result<(), LspError> {
        const CHANGED: u8 = 2;
        let changes: Vec<Value> = paths.iter().map(|path| json!({ "uri": path_to_file_uri(path), "type": CHANGED })).collect();
        self.send_notification("workspace/didChangeWatchedFiles", json!({ "changes": changes })).await
    }

    /// Le hace leer archivos que cambiaron en el disco: con el aviso de [`Self::files_changed`] algunos, como
    /// clangd, siguen con lo que sabían de ellos. Cada uno se abre, se espera a que lo lea y se cierra.
    /// Devuelve cuántos leyó.
    pub async fn read_again(&self, files: Vec<ChangedFile>) -> usize {
        if !self.provides("/documentSymbolProvider") {
            return 0;
        }
        let mut read = 0;
        for ChangedFile { path, language_id, text } in files.into_iter().take(MAX_READ_AGAIN) {
            if self.has_open(&path) {
                continue;
            }
            self.open_docs().insert(path.clone(), ONLY_READING);
            let is_open = self.did_open(&path, &language_id, 0, &text).await.is_ok();
            read += usize::from(is_open && self.document_symbols(&path).await.is_ok());
            // Si mientras tanto alguien lo abrió para editarlo, ya es suyo.
            if self.open_docs().get(&path) == Some(&ONLY_READING) {
                let _ = self.did_close(&path).await;
            }
        }
        read
    }

    async fn did_open(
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

    async fn did_change_full(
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
        self.open_docs().remove(path);
        self.diagnostics.set(path.to_owned(), Vec::new());
        self.send_notification(
            "textDocument/didClose",
            json!({
                "textDocument": { "uri": path_to_file_uri(path) }
            }),
        )
        .await
    }

    /// Lo que, al escribirlo, pide sugerencias: un punto, dos puntos…
    pub fn completion_triggers(&self) -> Vec<String> {
        let triggers = self.capability("/completionProvider/triggerCharacters").and_then(Value::as_array);
        triggers.into_iter().flatten().filter_map(Value::as_str).map(str::to_owned).collect()
    }

    pub(crate) fn capability(&self, pointer: &str) -> Option<&Value> {
        self.capabilities.get()?.pointer(pointer)
    }

    /// Un proveedor puede venir como `true` o como sus opciones.
    pub(crate) fn provides(&self, pointer: &str) -> bool {
        self.capability(pointer).is_some_and(|found| found.is_object() || found.as_bool() == Some(true))
    }

    /// `trigger` es lo escrito que las pidió, si es uno de los [`Self::completion_triggers`].
    pub async fn completion(
        &self,
        path: &str,
        line: u32,
        col_utf16: u32,
        trigger: Option<&str>,
    ) -> Result<LspCompletionList, LspError> {
        let context = match trigger {
            Some(trigger) => json!({ "triggerKind": 2, "triggerCharacter": trigger }),
            None => json!({ "triggerKind": 1 }),
        };
        let result = self
            .send_request(
                "textDocument/completion",
                json!({
                    "textDocument": { "uri": path_to_file_uri(path) },
                    "position": { "line": line, "character": col_utf16 },
                    "context": context
                }),
            )
            .await?;

        Ok(parse_completion_result(&result, line, self.provides("/completionProvider/resolveProvider")))
    }

    /// Lo que faltaba saber de una sugerencia. `item` es su [`LspCompletionItem::unresolved`].
    pub async fn resolve_completion(&self, item: Value) -> Result<LspCompletionItem, LspError> {
        let result = self.send_request("completionItem/resolve", item).await?;
        parse_completion_item(&result, 0, false).ok_or_else(|| LspError::Protocol(t!("sugerencia sin nombre").into()))
    }

    /// El esquema del documento, o nada si este servidor no lo sabe.
    pub async fn document_symbols(&self, path: &str) -> Result<Option<Vec<LspSymbol>>, LspError> {
        if !self.provides("/documentSymbolProvider") {
            return Ok(None);
        }
        let result = self.send_request("textDocument/documentSymbol", json!({ "textDocument": { "uri": path_to_file_uri(path) } })).await?;
        Ok(Some(parse_symbols(&result)))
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

    pub(crate) async fn send_request(&self, method: &str, params: Value) -> Result<Value, LspError> {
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
    diagnostics: &Diagnostics,
    owned_paths: &StdMutex<Vec<String>>,
    settings: &StdMutex<ServerSettings>,
    asked_edits: &AskedEdits,
) {
    let has_id = !msg.get("id").map(Value::is_null).unwrap_or(true);
    let method = msg.get("method").and_then(Value::as_str);

    // 1. Petición iniciada por el servidor LSP (requiere respuesta para no bloquear).
    if has_id && method.is_some() {
        let id = msg.get("id").cloned().unwrap_or(Value::Null);
        let result = match method {
            Some("workspace/configuration") => {
                let items = msg.pointer("/params/items").and_then(Value::as_array);
                let settings = settings.lock().unwrap_or_else(|p| p.into_inner());
                items.into_iter().flatten().map(|item| settings.section(item.get("section").and_then(Value::as_str))).collect()
            }
            Some("workspace/applyEdit") => {
                let is_expected = asked_edits.is_expected.load(Ordering::Acquire);
                if let Some(edit) = msg.pointer("/params/edit").filter(|_| is_expected) {
                    asked_edits.list.lock().unwrap_or_else(|p| p.into_inner()).push(edit.clone());
                }
                json!({ "applied": is_expected })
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
        diagnostics.set(path, list);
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
                raw: item.clone(),
            })
        })
        .collect()
}

/// Más no caben en la lista ni ayudan a encontrar nada.
const MAX_COMPLETIONS: usize = 3000;

fn parse_completion_result(val: &Value, line: u32, can_resolve: bool) -> LspCompletionList {
    let items = val.as_array().or_else(|| val.get("items")?.as_array());
    let items = items.into_iter().flatten().take(MAX_COMPLETIONS).filter_map(|item| parse_completion_item(item, line, can_resolve));
    LspCompletionList {
        items: items.collect(),
        is_incomplete: val.get("isIncomplete").and_then(Value::as_bool).unwrap_or(false),
    }
}

fn parse_completion_item(item: &Value, line: u32, can_resolve: bool) -> Option<LspCompletionItem> {
    let text = |key: &str| item.get(key).and_then(Value::as_str).map(str::to_owned);
    let is_on = |key: &str| item.get(key).and_then(Value::as_bool).unwrap_or(false);
    let label = text("label")?;
    let edit = item.get("textEdit").and_then(parse_text_edit);
    let beside_label = |key: &str| {
        let text = item.get("labelDetails")?.get(key)?.as_str()?;
        (!text.trim().is_empty()).then(|| text.to_owned())
    };
    let tags = item.get("tags").and_then(Value::as_array);
    Some(LspCompletionItem {
        signature: beside_label("detail"),
        origin: beside_label("description"),
        detail: text("detail"),
        insert_text: edit.as_ref().map(|edit| edit.new_text.clone()).or_else(|| text("insertText")).unwrap_or_else(|| label.clone()),
        is_snippet: item.get("insertTextFormat").and_then(Value::as_u64) == Some(2),
        kind: item.get("kind").and_then(Value::as_u64).map_or(1, |kind| kind.min(255) as u8),
        documentation: extract_markup_string(item.get("documentation")),
        filter_text: text("filterText"),
        sort_text: text("sortText"),
        is_preselected: is_on("preselect"),
        is_deprecated: is_on("deprecated") || tags.is_some_and(|tags| tags.iter().any(|tag| tag.as_u64() == Some(1))),
        edit_cols_utf16: edit
            .filter(|edit| edit.start_line == line && edit.end_line == line)
            .map(|edit| (edit.start_col_utf16, edit.end_col_utf16)),
        additional_edits: item.get("additionalTextEdits").and_then(Value::as_array).into_iter().flatten().filter_map(parse_text_edit).collect(),
        unresolved: can_resolve.then(|| item.clone()),
        label,
    })
}

/// Más no se recorren con la vista.
const MAX_SYMBOLS: usize = 5000;

fn parse_symbols(val: &Value) -> Vec<LspSymbol> {
    fn collect(items: &[Value], depth: u32, found: &mut Vec<LspSymbol>) {
        // Los servidores no prometen ningún orden.
        let mut items: Vec<&Value> = items.iter().collect();
        items.sort_by_key(|item| {
            let start = item.get("range").or_else(|| item.pointer("/location/range")).and_then(|range| range.get("start"));
            let at = |key: &str| start.and_then(|start| start.get(key)).and_then(Value::as_u64);
            (at("line"), at("character"))
        });
        for item in items {
            if found.len() >= MAX_SYMBOLS {
                return;
            }
            let Some(symbol) = parse_symbol(item, depth) else { continue };
            found.push(symbol);
            // Un anidamiento absurdo agotaría la pila.
            if let Some(children) = item.get("children").and_then(Value::as_array).filter(|_| depth < 64) {
                collect(children, depth + 1, found);
            }
        }
    }
    let mut found = Vec::new();
    collect(val.as_array().map_or(&[], Vec::as_slice), 0, &mut found);
    found
}

/// De un `DocumentSymbol` o, en los servidores más viejos, de un `SymbolInformation`.
fn parse_symbol(item: &Value, depth: u32) -> Option<LspSymbol> {
    let range = item.get("range").or_else(|| item.pointer("/location/range"))?;
    let name = item.get("selectionRange").unwrap_or(range);
    let at = |range: &Value, path: &str| range.pointer(path).and_then(Value::as_u64).map(|n| n as u32);
    let tags = item.get("tags").and_then(Value::as_array);
    Some(LspSymbol {
        name: item.get("name")?.as_str()?.to_owned(),
        detail: item.get("detail").and_then(Value::as_str).unwrap_or_default().to_owned(),
        kind: item.get("kind").and_then(Value::as_u64).map_or(13, |kind| kind.clamp(1, 26) as u8),
        depth,
        start_line: at(range, "/start/line")?,
        end_line: at(range, "/end/line")?,
        name_line: at(name, "/start/line")?,
        name_col_utf16: at(name, "/start/character")?,
        is_deprecated: tags.is_some_and(|tags| tags.iter().any(|tag| tag.as_u64() == Some(1))),
    })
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

pub(crate) fn extract_markup_string(val: Option<&Value>) -> Option<String> {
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

pub(crate) fn parse_text_edit(item: &Value) -> Option<LspTextEdit> {
    let at = |path: &str| item.pointer(path).and_then(Value::as_u64).map(|n| n as u32);
    Some(LspTextEdit {
        start_line: at("/range/start/line")?,
        start_col_utf16: at("/range/start/character")?,
        end_line: at("/range/end/line")?,
        end_col_utf16: at("/range/end/character")?,
        new_text: item.get("newText")?.as_str()?.to_owned(),
    })
}

fn parse_text_edits(val: &Value) -> Vec<LspTextEdit> {
    let Some(arr) = val.as_array() else {
        return Vec::new();
    };
    let mut edits: Vec<LspTextEdit> = arr
        .iter()
        .filter_map(parse_text_edit)
        .collect();
    // Orden inverso para aplicar múltiples edits sin desplazar rangos previos.
    edits.sort_by(|a, b| {
        b.start_line
            .cmp(&a.start_line)
            .then_with(|| b.start_col_utf16.cmp(&a.start_col_utf16))
    });
    edits
}
