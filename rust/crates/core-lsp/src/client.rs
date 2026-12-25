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

use crate::lens::RUN_CARGO;
use crate::reading::ProjectReading;
use crate::semantic::{SEMANTIC_MODIFIERS, SEMANTIC_TYPES};
use crate::transport::{encode_lsp_message, LspFramingBuffer};
use crate::types::{
    file_uri_to_path, path_to_file_uri, LspCompletionItem, LspCompletionList, LspDiagnostic, LspError, LspHoverInfo,
    LspLocation, LspSymbol, LspTextEdit,
};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(12);
/// El error de quien deja a medias una respuesta porque algo cambió. rust-analyzer lo da mucho al arrancar.
const CONTENT_MODIFIED: i64 = -32801;
const ASK_AGAIN_AFTER_MS: [u64; 5] = [50, 100, 200, 400, 800];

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

/// Quién encontró un error. Lo que dice uno de un archivo no quita lo que dijeron los demás.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Finder {
    Server,
    /// Sin servidor, por su cuenta.
    ValCode,
    Extensions,
}

type ByPath = HashMap<String, Vec<LspDiagnostic>>;

/// Lo último que dijo cada uno de cada archivo.
#[derive(Default)]
pub struct Diagnostics {
    found: StdMutex<[ByPath; 3]>,
    lens_round: AtomicU64,
    hint_round: AtomicU64,
    token_round: AtomicU64,
    /// Avisa de cada cambio a quien duerma esperándolo.
    pub changed: OutputSignal,
}

impl Diagnostics {
    /// Cambia cuando los CodeLens que se dieron ya no valen, aunque el texto sea el mismo.
    pub fn lens_round(&self) -> u64 {
        self.lens_round.load(Ordering::Acquire)
    }

    pub fn ask_lenses_again(&self) {
        self.lens_round.fetch_add(1, Ordering::AcqRel);
        self.wake();
    }

    /// Lo mismo, con las pistas dentro del código.
    pub fn hint_round(&self) -> u64 {
        self.hint_round.load(Ordering::Acquire)
    }

    pub fn ask_hints_again(&self) {
        self.hint_round.fetch_add(1, Ordering::AcqRel);
        self.wake();
    }

    /// Y con los colores de los nombres.
    pub fn token_round(&self) -> u64 {
        self.token_round.load(Ordering::Acquire)
    }

    pub fn ask_tokens_again(&self) {
        self.token_round.fetch_add(1, Ordering::AcqRel);
        self.wake();
    }

    /// Que quien espere cambios vuelva a mirar.
    pub fn wake(&self) {
        self.changed.notify();
    }

    /// Lo que encontró uno solo, por archivo.
    pub fn read<T>(&self, finder: Finder, look: impl FnOnce(&ByPath) -> T) -> T {
        look(&self.lock()[finder as usize])
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, [ByPath; 3]> {
        self.found.lock().unwrap_or_else(|p| p.into_inner())
    }

    pub fn for_path(&self, path: &str) -> Vec<LspDiagnostic> {
        self.lock().iter().filter_map(|by_path| by_path.get(path)).flatten().cloned().collect()
    }

    pub fn all(&self) -> Vec<LspDiagnostic> {
        self.lock().iter().flat_map(HashMap::values).flatten().cloned().collect()
    }

    /// Lo que encontró en un archivo, en lugar de lo que hubiera dicho antes. Devuelve si cambió algo.
    pub fn set(&self, finder: Finder, path: &str, found: Vec<LspDiagnostic>) -> bool {
        let mut all = self.lock();
        let by_path = &mut all[finder as usize];
        let before = if found.is_empty() { by_path.remove(path) } else { by_path.insert(path.to_owned(), found) };
        let is_same = by_path.get(path) == before.as_ref();
        drop(all);
        if !is_same {
            self.changed.notify();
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

/// Quien atiende al anfitrión de extensiones, que pide mucho más que un servidor de lenguaje.
pub trait Guest: Send + Sync {
    fn notified(&self, method: &str, params: Value);
    /// Se contesta cuando se sepa, con [`LspClient::reply`]: puede depender de la persona.
    fn asked(&self, id: Value, method: &str, params: Value);
}

/// Lo que hace falta para atender lo que llega.
struct Inbound {
    outbound_tx: mpsc::Sender<Vec<u8>>,
    pending: Arc<PendingMap>,
    diagnostics: Arc<Diagnostics>,
    finder: Finder,
    owned_paths: Arc<StdMutex<Vec<String>>>,
    settings: Arc<StdMutex<ServerSettings>>,
    asked_edits: Arc<AskedEdits>,
    guest: Option<Arc<dyn Guest>>,
}

pub struct LspClient {
    finder: Finder,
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
        self.forget_findings();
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
        let client = Self::connect(channel, diagnostics, Arc::clone(&settings), None);
        client.initialize(server_introduction(root_path)).await?;
        let custom = {
            let settings = settings.lock().unwrap_or_else(|p| p.into_inner());
            settings.is_custom.then(|| settings.all.clone())
        };
        if let Some(settings) = custom {
            client.settings_changed(settings).await?;
        }
        Ok(client)
    }

    /// Habla con el anfitrión de extensiones, que recibe `options` al empezar.
    pub async fn start_host(
        channel: Box<dyn ByteDuplexChannel>,
        options: Value,
        diagnostics: Arc<Diagnostics>,
        guest: Arc<dyn Guest>,
    ) -> Result<Arc<Self>, LspError> {
        let client = Self::connect(channel, diagnostics, Arc::default(), Some(guest));
        client.initialize(json!({ "initializationOptions": options })).await?;
        Ok(client)
    }

    fn connect(
        channel: Box<dyn ByteDuplexChannel>,
        diagnostics: Arc<Diagnostics>,
        settings: Arc<StdMutex<ServerSettings>>,
        guest: Option<Arc<dyn Guest>>,
    ) -> Arc<Self> {
        let finder = if guest.is_some() { Finder::Extensions } else { Finder::Server };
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
        let reader_alive = Arc::clone(&alive);
        let asked_edits = Arc::<AskedEdits>::default();
        let inbound = Inbound {
            outbound_tx: outbound_tx.clone(),
            pending: Arc::clone(&pending),
            diagnostics: Arc::clone(&diagnostics),
            finder,
            owned_paths: Arc::clone(&owned_paths),
            settings,
            asked_edits: Arc::clone(&asked_edits),
            guest,
        };
        let reading = Arc::<ProjectReading>::default();
        let reader_reading = Arc::clone(&reading);
        let reader_task = tokio::spawn(async move {
            let mut framer = LspFramingBuffer::default();
            while let Some(chunk) = reader_ch.recv().await {
                framer.push_bytes(&chunk);
                while let Some(msg) = framer.next_message().transpose() {
                    // Un mensaje que no se entiende no deja sordo a ValCode para los demás.
                    let Ok(msg) = msg else { continue };
                    if msg["method"] == "$/progress" {
                        reader_reading.on_progress(&msg["params"]);
                        continue;
                    }
                    inbound.handle(msg).await;
                }
            }
            reader_alive.store(false, Ordering::Release);
            if let Ok(mut map) = inbound.pending.lock() {
                for (_, tx) in map.drain() {
                    let _ = tx.send(Err(LspError::ChannelClosed));
                }
            }
        });

        Arc::new(Self {
            finder,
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
        })
    }

    pub fn is_alive(&self) -> bool {
        self.alive.load(Ordering::Acquire)
    }

    pub(crate) fn is_extensions(&self) -> bool {
        self.finder == Finder::Extensions
    }

    /// Al marcharse, lo que encontró deja de valer.
    fn forget_findings(&self) {
        let paths = std::mem::take(&mut *self.owned_paths.lock().unwrap_or_else(|p| p.into_inner()));
        for path in &paths {
            self.diagnostics.set(self.finder, path, Vec::new());
        }
        self.diagnostics.ask_lenses_again();
        self.diagnostics.ask_hints_again();
        self.diagnostics.ask_tokens_again();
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

    async fn initialize(&self, params: Value) -> Result<(), LspError> {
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
        // Un corrector de estilo puede hablar de todo el proyecto, y sigue haciéndolo.
        if self.finder == Finder::Server {
            self.diagnostics.set(Finder::Server, path, Vec::new());
        }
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

    /// Lo que quiere cambiar justo antes de que se guarde.
    pub async fn edits_before_saving(&self, path: &str, wait: Duration) -> Result<Vec<LspTextEdit>, LspError> {
        let params = json!({ "textDocument": { "uri": path_to_file_uri(path) }, "reason": 1 });
        Ok(parse_text_edits(&self.send_request_with_timeout("textDocument/willSaveWaitUntil", params, wait).await?))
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
        self.forget_findings();
        let _ = self.channel.close().await;
    }

    pub async fn reply(&self, id: Value, result: Value) -> Result<(), LspError> {
        let encoded = encode_lsp_message(&json!({ "jsonrpc": "2.0", "id": id, "result": result }))?;
        self.outbound_tx.send(encoded).await.map_err(|_| LspError::ChannelClosed)
    }

    /// Contesta que no se pudo, y por qué.
    pub async fn refuse(&self, id: Value, message: &str) -> Result<(), LspError> {
        const FAILED: i32 = -32803;
        let encoded = encode_lsp_message(&json!({ "jsonrpc": "2.0", "id": id, "error": { "code": FAILED, "message": message } }))?;
        self.outbound_tx.send(encoded).await.map_err(|_| LspError::ChannelClosed)
    }

    pub async fn send_notification(&self, method: &str, params: Value) -> Result<(), LspError> {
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

    /// Si lo que el servidor sabe cambia mientras contesta, vuelve a preguntar.
    pub(crate) async fn send_request(&self, method: &str, params: Value) -> Result<Value, LspError> {
        // Una orden podría haber hecho ya parte de lo suyo.
        let can_repeat = method != "workspace/executeCommand";
        for pause in ASK_AGAIN_AFTER_MS {
            match self.send_request_with_timeout(method, params.clone(), REQUEST_TIMEOUT).await {
                Err(LspError::Rpc { code: CONTENT_MODIFIED, .. }) if can_repeat => tokio::time::sleep(Duration::from_millis(pause)).await,
                answer => return answer,
            }
        }
        self.send_request_with_timeout(method, params, REQUEST_TIMEOUT).await
    }

    pub async fn send_request_with_timeout(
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

/// Cómo se presenta ValCode a un servidor: quién es, qué proyecto hay abierto y qué sabe usar.
fn server_introduction(root_path: &str) -> Value {
    let root_uri = path_to_file_uri(root_path);
    json!({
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
                "codeLens": { "refreshSupport": true },
                "inlayHint": { "refreshSupport": true },
                "semanticTokens": { "refreshSupport": true },
                "didChangeConfiguration": { "dynamicRegistration": false }
            },
            "window": { "workDoneProgress": true },
            "general": {
                "positionEncodings": ["utf-16"]
            },
            // Lo que rust-analyzer solo ofrece a quien dice que sabe hacerlo.
            "experimental": { "commands": { "commands": [RUN_CARGO, "rust-analyzer.showReferences"] } },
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
                "documentHighlight": {},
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
                "codeLens": {},
                "inlayHint": {},
                "colorProvider": {},
                "semanticTokens": {
                    "requests": { "full": true, "range": true },
                    "tokenTypes": SEMANTIC_TYPES,
                    "tokenModifiers": SEMANTIC_MODIFIERS,
                    "formats": ["relative"],
                    "augmentsSyntaxTokens": true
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
    })
}

impl Inbound {
    async fn handle(&self, mut msg: Value) {
        let id = msg.get_mut("id").map(Value::take).filter(|id| !id.is_null());
        let method = msg.get("method").and_then(Value::as_str).map(str::to_owned);
        let params = msg.get_mut("params").map(Value::take).unwrap_or_default();
        let is_refresh = match method.as_deref() {
            Some("workspace/codeLens/refresh") => {
                self.diagnostics.ask_lenses_again();
                true
            }
            Some("workspace/inlayHint/refresh") => {
                self.diagnostics.ask_hints_again();
                true
            }
            Some("workspace/semanticTokens/refresh") => {
                self.diagnostics.ask_tokens_again();
                true
            }
            _ => false,
        };
        if is_refresh && id.is_none() {
            return;
        }
        match (id, method, &self.guest) {
            (Some(id), Some(method), Some(guest)) if !is_refresh => guest.asked(id, &method, params),
            (Some(id), Some(method), _) => {
                let reply = json!({ "jsonrpc": "2.0", "id": id, "result": self.answer(&method, &params) });
                if let Ok(bytes) = encode_lsp_message(&reply) {
                    let _ = self.outbound_tx.send(bytes).await;
                }
            }
            (Some(id), None, _) => self.answered(id.as_u64(), &mut msg),
            (None, Some(method), _) if method == "textDocument/publishDiagnostics" => self.found(&params),
            (None, Some(method), Some(guest)) => guest.notified(&method, params),
            _ => {}
        }
    }

    /// Lo que pide un servidor no puede quedar sin respuesta: se quedaría esperando.
    fn answer(&self, method: &str, params: &Value) -> Value {
        match method {
            "workspace/configuration" => {
                let settings = self.settings.lock().unwrap_or_else(|p| p.into_inner());
                let items = params.get("items").and_then(Value::as_array).into_iter().flatten();
                items.map(|item| settings.section(item.get("section").and_then(Value::as_str))).collect()
            }
            "workspace/applyEdit" => {
                let is_expected = self.asked_edits.is_expected.load(Ordering::Acquire);
                if let Some(edit) = params.get("edit").filter(|_| is_expected) {
                    self.asked_edits.list.lock().unwrap_or_else(|p| p.into_inner()).push(edit.clone());
                }
                json!({ "applied": is_expected })
            }
            _ => Value::Null,
        }
    }

    /// Contestó a algo que le preguntó ValCode.
    fn answered(&self, id: Option<u64>, msg: &mut Value) {
        let waiting = id.and_then(|id| self.pending.lock().ok()?.remove(&id));
        let Some(waiting) = waiting else { return };
        let answer = match msg.get("error") {
            Some(error) => {
                let code = error.get("code").and_then(Value::as_i64).unwrap_or(-1);
                let detail = error.get("message").and_then(Value::as_str).unwrap_or("error LSP desconocido").to_owned();
                Err(LspError::Rpc { code, detail })
            }
            None => Ok(msg.get_mut("result").map(Value::take).unwrap_or_default()),
        };
        let _ = waiting.send(answer);
    }

    fn found(&self, params: &Value) {
        let Some(uri) = params.get("uri").and_then(Value::as_str) else { return };
        let path = file_uri_to_path(uri);
        let list = parse_diagnostics_list(&path, params.get("diagnostics"));
        if let Ok(mut paths) = self.owned_paths.lock() {
            if !paths.contains(&path) {
                paths.push(path.clone());
            }
        }
        self.diagnostics.set(self.finder, &path, list);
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
        command: item.get("command").filter(|command| command.is_object()).cloned(),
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
