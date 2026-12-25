//! Las extensiones que son un programa. Corren en Termux, en un proceso de Node aparte que les da el
//! módulo `vscode` (carpeta `exthost`), y solo si la persona confía en ellas. Aquí se arranca ese
//! proceso, se le cuenta lo que pasa en el editor y se atiende lo que pide.

pub(crate) mod decorations;
mod desk;
mod errands;
mod menus;
mod sources;
#[cfg(test)]
mod tests;
mod views;
mod webviews;

use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use core_l10n::t;
use core_languages::{vscode_id, LanguageDefinition};
use core_lsp::{path_to_file_uri, Diagnostics, Finder, LspClient, LspError};
use core_protocol::{AgentClient, ProcessSpawnSpec, RpcMethod, RuntimeBackend};
use core_syntax::settings::EditorSettings;
use core_syntax::{scan_installed_extensions, trust_extension_dir, InstalledExtensionInfo, WorkbenchThemeColors};
use ropey::Rope;
use serde_json::{json, Value};
use tokio::sync::mpsc;

pub use desk::{ExtensionBoardDto, ExtensionCallDto};

use crate::suggest::edits_of;
use crate::{agent_error, now_unix_ms, sync_syntax_incremental, DocumentServer, EngineState, InstalledExtensionDto, OpenDocumentEntry, ValCodeEngine, ValCodeError};
use desk::Desk;

/// Un mensaje al agente no puede llevar más de 16 MB.
const PART_BYTES: usize = 4 * 1024 * 1024;
/// Desempaquetar una extensión grande en un teléfono lleva su tiempo.
const LOAD_WAIT: Duration = Duration::from_secs(120);
/// Una orden puede preguntar algo, y nadie contesta con prisa.
const COMMAND_WAIT: Duration = Duration::from_secs(24 * 60 * 60);
/// Guardar no puede depender de una extensión atascada.
const BEFORE_SAVING_WAIT: Duration = Duration::from_secs(2);

/// Un programa de una extensión que hay que tener en marcha.
#[derive(Clone, PartialEq, Eq)]
struct Program {
    id: String,
    /// Su carpeta en Termux, distinta para cada versión.
    folder: String,
    package: std::path::PathBuf,
}

pub(crate) struct ExtensionHost {
    client: Arc<LspClient>,
    desk: Arc<Desk>,
    root: Option<String>,
    programs: Mutex<Vec<Program>>,
    /// Lo que se le cuenta sin esperar, en orden.
    news: mpsc::UnboundedSender<(&'static str, Value)>,
    known: tokio::sync::Mutex<KnownByHost>,
    told_diagnostics: Mutex<HashMap<String, Value>>,
}

/// Lo que ya se le contó.
#[derive(Default)]
struct KnownByHost {
    /// El lenguaje de cada documento abierto.
    languages: HashMap<String, String>,
    editors: Value,
    theme_kind: u8,
}

/// Un documento abierto, para ponerlo al día.
struct OpenText {
    path: String,
    language: String,
    revision: u64,
    rope: Rope,
}

/// Lo que se ve en el editor en un momento.
struct Desktop {
    texts: Vec<OpenText>,
    editors: Value,
    theme_kind: u8,
}

/// Cómo quedó el anfitrión tras [`ValCodeEngine::extensions_start`].
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionHostState {
    /// No hay nada que ejecutar.
    Unneeded,
    Running,
    /// En Termux falta Node.
    NeedsNode,
    Failed { reason: String },
}

impl ExtensionHost {
    pub(crate) fn offers(&self, path: &str, feature: &str) -> bool {
        self.client.is_alive() && self.desk.offers(path, feature)
    }

    pub(crate) fn completion_triggers(&self, path: &str) -> Vec<String> {
        self.desk.completion_triggers(path)
    }

    pub(crate) fn signature_triggers(&self, path: &str) -> Vec<String> {
        self.desk.signature_triggers(path)
    }

    fn tell(&self, method: &'static str, params: Value) {
        let _ = self.news.send((method, params));
    }

    /// Lo pone al día: qué documentos hay abiertos, qué dicen y cuáles se ven.
    async fn follow(&self, desktop: Desktop) -> Result<(), LspError> {
        let mut known = self.known.lock().await;
        let is_open: HashSet<&str> = desktop.texts.iter().map(|text| text.path.as_str()).collect();
        let gone: Vec<String> = known.languages.keys().filter(|path| !is_open.contains(path.as_str())).cloned().collect();
        for path in gone {
            known.languages.remove(&path);
            self.client.did_close(&path).await?;
        }
        for text in desktop.texts {
            let before = known.languages.insert(text.path.clone(), text.language.clone());
            // Con otro lenguaje es, para las extensiones, otro documento.
            if before.is_some_and(|language| language != text.language) {
                self.client.did_close(&text.path).await?;
            }
            self.client.sync_document(&text.path, &text.language, text.revision, || text.rope.to_string()).await?;
        }
        if std::mem::replace(&mut known.theme_kind, desktop.theme_kind) != desktop.theme_kind {
            self.client.send_notification("valcode/theme", json!({ "kind": desktop.theme_kind })).await?;
        }
        if known.editors != desktop.editors {
            self.client.send_notification("valcode/editors", desktop.editors.clone()).await?;
            known.editors = desktop.editors;
        }
        Ok(())
    }

    /// Los errores que no encontraron ellas, para las que los enseñan a su manera.
    pub(crate) fn share_diagnostics(&self, diagnostics: &Diagnostics) {
        let mut now: HashMap<String, Vec<Value>> = HashMap::new();
        for finder in [Finder::Server, Finder::ValCode] {
            diagnostics.read(finder, |by_path| {
                for found in by_path.values().flatten() {
                    let raw = if found.raw.is_null() {
                        json!({
                            "range": {
                                "start": { "line": found.line, "character": found.start_col_utf16 },
                                "end": { "line": found.end_line, "character": found.end_col_utf16 }
                            },
                            "message": found.message,
                            "severity": found.severity
                        })
                    } else {
                        found.raw.clone()
                    };
                    now.entry(found.path.clone()).or_default().push(raw);
                }
            });
        }
        let now: HashMap<String, Value> = now.into_iter().map(|(path, found)| (path, found.into())).collect();
        let mut told = self.told_diagnostics.lock().unwrap_or_else(|p| p.into_inner());
        let gone = told.keys().filter(|path| !now.contains_key(*path)).map(|path| (path, json!([])));
        let changed = now.iter().filter(|(path, found)| told.get(*path) != Some(found)).map(|(path, found)| (path, found.clone()));
        for (path, found) in gone.chain(changed) {
            self.tell("valcode/diagnostics", json!({ "uri": path_to_file_uri(path), "diagnostics": found }));
        }
        *told = now;
    }
}

/// Su `ColorThemeKind` en VS Code.
fn theme_kind(theme: &WorkbenchThemeColors) -> u8 {
    match (theme.is_high_contrast, theme.is_dark) {
        (false, false) => 1,
        (false, true) => 2,
        (true, true) => 3,
        (true, false) => 4,
    }
}

/// Los ajustes por separado: las extensiones preguntan de dónde sale cada uno.
fn settings_of(state: &EngineState) -> Value {
    let [user, workspace] = state.settings_files.layers();
    json!({ "defaults": EditorSettings::default().to_layer(), "user": user, "workspace": workspace })
}

/// Los lenguajes como los cuenta VS Code en sus propias extensiones: muchas leen de ahí cómo se comenta.
fn languages_of(state: &EngineState) -> Value {
    let dotted = |extensions: &[String]| extensions.iter().map(|extension| format!(".{extension}")).collect::<Vec<_>>();
    let language = |language: &LanguageDefinition| {
        let mut configuration = language.configuration.as_ref().map(|known| known.written().clone()).unwrap_or_default();
        if !language.comment_line.is_empty() {
            configuration.entry("comments").or_insert_with(|| json!({ "lineComment": language.comment_line }));
        }
        json!({
            "id": vscode_id(&language.id),
            "aliases": [language.name],
            "extensions": dotted(&language.extensions),
            "filenames": language.filenames,
            "configuration": configuration
        })
    };
    state.languages.all().iter().map(language).collect()
}

pub(crate) fn share_settings(state: &EngineState) {
    if let Some(host) = state.live_host() {
        host.tell("workspace/didChangeConfiguration", json!({ "settings": settings_of(state) }));
    }
}

impl EngineState {
    pub(crate) fn live_host(&self) -> Option<&Arc<ExtensionHost>> {
        self.extension_host.as_ref().filter(|host| host.client.is_alive())
    }

    /// Si alguna extensión en marcha atiende `feature` en ese documento.
    pub(crate) fn extensions_offer(&self, entry: &OpenDocumentEntry, feature: &str) -> bool {
        self.live_host().zip(entry.doc.file_path()).is_some_and(|(host, path)| host.offers(path, feature))
    }

    fn desktop(&self) -> Desktop {
        let compared: Vec<u64> = self.comparisons.values().flat_map(|comparison| comparison.docs).collect();
        let texts = self.docs.iter().filter(|(id, _)| !compared.contains(id)).filter_map(|(_, entry)| {
            Some(OpenText {
                path: entry.doc.file_path()?.to_owned(),
                language: entry.known_as().to_owned(),
                revision: entry.doc.text_revision(),
                rope: entry.doc.rope().clone(),
            })
        });
        let shown = self.shown_docs.iter().filter_map(|id| Some((id, self.docs.get(id)?)));
        let shown: Vec<_> = shown.filter_map(|(id, entry)| Some((id, entry, entry.doc.file_path()?))).collect();
        let editors: Vec<Value> = shown.iter().map(|(_, entry, path)| {
            let place = |byte: usize| {
                let (line, character) = entry.doc.byte_to_line_col_utf16(byte);
                json!({ "line": line, "character": character })
            };
            let selections = entry.doc.selections();
            // La principal es la primera.
            let mut ranges = selections.ranges.clone();
            ranges.swap(0, selections.primary_index.min(selections.ranges.len() - 1));
            let (first, last) = entry.shown_lines;
            json!({
                "uri": path_to_file_uri(path),
                "selections": ranges.iter().map(|range| json!({ "anchor": place(range.anchor.0), "active": place(range.head.0) })).collect::<Vec<_>>(),
                "visibleRange": { "start": { "line": first, "character": 0 }, "end": { "line": last, "character": 0 } },
                "tabSize": entry.indentation.tab_size,
                "insertSpaces": entry.indentation.insert_spaces
            })
        }).collect();
        let active = shown.iter().position(|(id, _, _)| Some(**id) == self.focused_doc);
        Desktop { texts: texts.collect(), editors: json!({ "visible": editors, "active": active }), theme_kind: theme_kind(&self.active_theme) }
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Deja que el programa de una extensión se ejecute, o que ya no. Devuelve cómo quedan todas.
    pub fn trust_extension(&self, storage_dir: String, slug: String, is_trusted: bool) -> Result<Vec<InstalledExtensionDto>, ValCodeError> {
        let storage = Path::new(&storage_dir);
        trust_extension_dir(storage, &slug, is_trusted).map_err(|e| ValCodeError::VsixError { detail: e.to_string() })?;
        let installed = scan_installed_extensions(storage);
        self.state.lock().unwrap_or_else(|p| p.into_inner()).use_menus(&installed);
        Ok(installed.iter().map(InstalledExtensionDto::from).collect())
    }

    /// Deja en marcha las extensiones en las que se confía y ninguna más. Si ya lo están, no hace nada.
    /// Habla con Termux y puede tardar: fuera del hilo de la interfaz.
    pub fn extensions_start(&self, storage_dir: String, project: Option<String>) -> ExtensionHostState {
        let _turn = self.host_turn.lock().unwrap_or_else(|p| p.into_inner());
        let installed = scan_installed_extensions(Path::new(&storage_dir));
        let Ok((runtime, agent)) = self.require_agent() else { return ExtensionHostState::Unneeded };
        let home = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.agent_env.as_ref().map_or_else(|| "/".to_owned(), |env| env.home.clone())
        };
        let wanted: Vec<Program> = installed.iter().filter(|each| each.is_trusted).filter_map(|extension| Program::of(extension, &home)).collect();
        let running = self.state.lock().unwrap_or_else(|p| p.into_inner()).live_host().cloned();
        if let Some(host) = running {
            let programs = host.programs.lock().unwrap_or_else(|p| p.into_inner()).clone();
            if host.root == project && !wanted.is_empty() && programs.iter().all(|program| wanted.contains(program)) {
                let new: Vec<Program> = wanted.into_iter().filter(|program| !programs.contains(program)).collect();
                if !new.is_empty() {
                    runtime.block_on(host.load(&agent, new));
                }
                return ExtensionHostState::Running;
            }
        }
        self.extensions_stop();
        let slugs: Vec<&str> = installed.iter().map(|extension| extension.slug.as_str()).collect();
        runtime.block_on(keep_only(&agent, &format!("{home}/.valcode/extensions"), &slugs));
        if wanted.is_empty() {
            return ExtensionHostState::Unneeded;
        }
        let has_node = runtime.block_on(agent.proc_which(vec!["node".into()])).is_ok_and(|found| found.values().any(Option::is_some));
        if !has_node {
            return ExtensionHostState::NeedsNode;
        }
        let options = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            json!({
                "language": core_l10n::language(),
                "storage": format!("{home}/.valcode/exthost-data"),
                "settings": settings_of(&guard),
                "languages": languages_of(&guard),
                "root": project,
                "themeKind": theme_kind(&guard.active_theme)
            })
        };
        let desk = Arc::new(Desk::new(Arc::clone(&self.extension_news)));
        let diagnostics = self.state.lock().unwrap_or_else(|p| p.into_inner()).lsp_manager.diagnostics();
        let started = runtime.block_on(ExtensionHost::launch(&agent, &home, project, options, diagnostics, desk));
        let host = match started {
            Ok(host) => Arc::new(host),
            Err(e) => return ExtensionHostState::Failed { reason: e.to_string() },
        };
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.forget_decorations();
            guard.extension_host = Some(Arc::clone(&host));
        }
        // Al activarse, una extensión mira qué hay abierto.
        self.update_host();
        runtime.block_on(host.load(&agent, wanted));
        self.extension_news.notify();
        ExtensionHostState::Running
    }

    pub fn extensions_stop(&self) {
        let (host, runtime) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.forget_decorations();
            (guard.extension_host.take(), Arc::clone(&guard.runtime))
        };
        if let Some(host) = host {
            runtime.block_on(host.client.shutdown());
            self.extension_news.notify();
        }
    }

    /// Qué documentos se ven y cuál tiene el foco. Se lo cuenta a las extensiones, con lo que se haya
    /// escrito o seleccionado desde la última vez.
    pub fn extensions_watch(&self, shown: Vec<u64>, focused: Option<u64>) {
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.shown_docs = shown;
            guard.focused_doc = focused;
        }
        self.update_host();
    }

    /// Duerme hasta que las extensiones enseñen o pidan algo, o venza el plazo. Devuelve la revisión
    /// actual, para la próxima espera.
    pub fn extensions_wait(&self, seen: u64, timeout_ms: u32) -> u64 {
        self.extension_news.wait(seen, Duration::from_millis(timeout_ms.into()))
    }

    pub fn extensions_board(&self) -> ExtensionBoardDto {
        let host = self.state.lock().unwrap_or_else(|p| p.into_inner()).live_host().cloned();
        host.map(|host| host.desk.show()).unwrap_or_default()
    }

    /// Lo escrito en un canal de salida.
    pub fn extension_output(&self, channel: String) -> String {
        let host = self.state.lock().unwrap_or_else(|p| p.into_inner()).live_host().cloned();
        host.map(|host| host.desk.output(&channel)).unwrap_or_default()
    }

    /// Ejecuta un comando de una extensión, que arranca si hace falta. Espera a que termine: puede
    /// preguntar algo por el camino, y eso llega por [`Self::extensions_take`].
    pub fn extension_run(&self, call: ExtensionCallDto) -> Result<(), ValCodeError> {
        let (host, runtime) = self.update_host().ok_or_else(|| agent_error(t!("Las extensiones no están en marcha").into()))?;
        let arguments: Value = serde_json::from_str(&call.arguments).unwrap_or_else(|_| json!([]));
        let params = json!({ "command": call.command, "arguments": arguments });
        let done = runtime.block_on(host.client.send_request_with_timeout("workspace/executeCommand", params, COMMAND_WAIT));
        match done {
            // Se pararon mientras tanto: no es que haya fallado.
            Ok(_) | Err(LspError::ChannelClosed) => Ok(()),
            Err(LspError::Rpc { detail, .. }) => Err(agent_error(detail)),
            Err(e) => Err(agent_error(e.to_string())),
        }
    }
}

impl Program {
    fn of(extension: &InstalledExtensionInfo, home: &str) -> Option<Self> {
        let package = extension.program.clone()?;
        // Un paquete rehecho puede llevar la misma versión.
        let size = std::fs::metadata(&package).ok()?.len();
        let version: String = extension.version.chars().filter(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '+')).collect();
        let folder = format!("{home}/.valcode/extensions/{}/v{version}-{size}", extension.slug);
        Some(Self { id: extension.id.clone(), folder, package })
    }
}

/// Borra de una carpeta de ValCode en Termux lo que ya no hace falta. Si no se puede, ahí se queda.
async fn keep_only(agent: &AgentClient, folder: &str, names: &[&str]) {
    let there = agent.fs_list_dir(folder, true).await.unwrap_or_default();
    for entry in there.iter().filter(|entry| !names.contains(&entry.name.as_str())) {
        let _ = agent.call(RpcMethod::FsDelete { path: format!("{folder}/{}", entry.name), recursive: true }).await;
    }
}

impl ExtensionHost {
    async fn launch(
        agent: &Arc<AgentClient>,
        home: &str,
        root: Option<String>,
        options: Value,
        diagnostics: Arc<Diagnostics>,
        desk: Arc<Desk>,
    ) -> Result<Self, LspError> {
        let failed = |e: String| LspError::Backend(e);
        let all_versions = format!("{home}/.valcode/exthost");
        let version = sources::version();
        let folder = format!("{all_versions}/{version}");
        if agent.fs_stat(&format!("{folder}/main.js")).await.is_err() {
            for (name, text) in sources::SOURCES {
                agent.fs_write_atomic(&format!("{folder}/{name}"), None, text.as_bytes().to_vec()).await.map_err(|e| failed(e.to_string()))?;
            }
            keep_only(agent, &all_versions, &[&version]).await;
        }
        // El proyecto puede estar donde Termux no llega.
        let project = root.clone().filter(|root| root != home);
        let is_reachable = match &project {
            Some(project) => agent.fs_stat(project).await.is_ok_and(|found| found.is_dir),
            None => false,
        };
        let spec = ProcessSpawnSpec {
            cmd: "node".into(),
            args: vec![format!("{folder}/main.js")],
            cwd: project.filter(|_| is_reachable).unwrap_or_else(|| home.to_owned()),
            env: Default::default(),
        };
        let channel = agent.spawn_lsp(spec).await.map_err(|e| failed(e.to_string()))?;
        let client = LspClient::start_host(channel, options, diagnostics, desk.clone()).await?;
        let (news, mut waiting) = mpsc::unbounded_channel::<(&'static str, Value)>();
        let messenger = Arc::downgrade(&client);
        tokio::spawn(async move {
            while let Some((method, params)) = waiting.recv().await {
                let Some(client) = messenger.upgrade() else { break };
                let _ = client.send_notification(method, params).await;
            }
        });
        Ok(Self { client, desk, root, programs: Mutex::default(), news, known: Default::default(), told_diagnostics: Mutex::default() })
    }

    /// Prepara y arranca extensiones. La que falle lo cuenta ella; las demás siguen.
    async fn load(&self, agent: &AgentClient, new: Vec<Program>) {
        let ask = |programs: Vec<Value>| self.client.send_request_with_timeout("valcode/load", json!({ "extensions": programs }), LOAD_WAIT);
        let entry = |program: &Program, parts: &[String]| json!({ "id": program.id, "folder": program.folder, "parts": parts });
        // Casi siempre están ya desempaquetadas de otra vez.
        let answer = ask(new.iter().map(|program| entry(program, &[])).collect()).await.unwrap_or_default();
        let told = |answer: &Value, program: &Program| {
            let mut answers = answer.as_array().into_iter().flatten();
            answers.find(|told| told["id"] == program.id.as_str()).cloned().unwrap_or_default()
        };
        for program in &new {
            let mut result = told(&answer, program);
            if result["isMissing"] == true {
                result = match self.send_package(agent, program).await {
                    Ok(parts) => ask(vec![entry(program, &parts)]).await.map_or_else(|e| json!({ "error": e.to_string() }), |answer| told(&answer, program)),
                    Err(reason) => json!({ "error": reason }),
                };
            }
            if let Some(reason) = result["error"].as_str() {
                self.desk.fail(&program.id, reason.to_owned());
            }
        }
        self.programs.lock().unwrap_or_else(|p| p.into_inner()).extend(new);
        self.tell("valcode/start", Value::Null);
    }

    /// Lleva a Termux el paquete de una extensión, en trozos. Devuelve dónde quedó cada uno.
    async fn send_package(&self, agent: &AgentClient, program: &Program) -> Result<Vec<String>, String> {
        let package = tokio::fs::read(&program.package).await.map_err(|e| e.to_string())?;
        let mut parts = Vec::new();
        for (number, bytes) in package.chunks(PART_BYTES).enumerate() {
            let path = format!("{}.part{number}", program.folder);
            agent.fs_write_atomic(&path, None, bytes.to_vec()).await.map_err(|e| e.to_string())?;
            parts.push(path);
        }
        Ok(parts)
    }
}

impl ValCodeEngine {
    /// Le cuenta al anfitrión lo que haya cambiado en el editor. Nada si no está en marcha.
    fn update_host(&self) -> Option<(Arc<ExtensionHost>, Arc<tokio::runtime::Runtime>)> {
        let (host, runtime, desktop) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (Arc::clone(guard.live_host()?), Arc::clone(&guard.runtime), guard.desktop())
        };
        runtime.block_on(host.follow(desktop)).ok()?;
        Some((host, runtime))
    }

    /// Las extensiones, como si fueran el servidor de lenguaje de ese documento, si alguna atiende
    /// `feature` en él.
    pub(crate) fn extensions_for(&self, doc_id: u64, feature: &str) -> Option<DocumentServer> {
        let path = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let path = guard.docs.get(&doc_id)?.doc.file_path()?.to_owned();
            guard.live_host()?.offers(&path, feature).then_some(path)?
        };
        let (host, runtime) = self.update_host()?;
        Some(DocumentServer { path, client: Arc::clone(&host.client), is_extensions: true, runtime, is_news: false })
    }

    /// Los que pueden contestar sobre `feature` en ese documento: su servidor de lenguaje, si tiene, y
    /// las extensiones. Si no hay nadie, por qué.
    pub(crate) fn helpers(&self, doc_id: u64, feature: &str) -> Result<Vec<DocumentServer>, ValCodeError> {
        let extensions = self.extensions_for(doc_id, feature);
        match (self.language_server(doc_id, None), extensions) {
            (Ok(server), extensions) => Ok([Some(server), extensions].into_iter().flatten().collect()),
            (Err(_), Some(extensions)) => Ok(vec![extensions]),
            (Err(e), None) => Err(e),
        }
    }

    /// Si hay que esperar por las extensiones antes de guardar ese documento.
    pub(crate) fn has_save_listeners(&self) -> bool {
        self.state.lock().unwrap_or_else(|p| p.into_inner()).live_host().is_some_and(|host| host.desk.listens_to_saving())
    }

    /// Deja que las extensiones retoquen un documento antes de guardarlo. Devuelve si cambió algo.
    pub(crate) fn let_extensions_edit_before_saving(&self, doc_id: u64) -> bool {
        let Some((host, runtime)) = self.has_save_listeners().then(|| self.update_host()).flatten() else { return false };
        let asked = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.docs.get(&doc_id).and_then(|entry| Some((entry.doc.file_path()?.to_owned(), entry.doc.text_revision())))
        };
        let Some((path, revision)) = asked else { return false };
        let edits = runtime.block_on(host.client.edits_before_saving(&path, BEFORE_SAVING_WAIT)).unwrap_or_default();
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let EngineState { ref ts_registry, ref mut docs, .. } = *guard;
        let Some(entry) = docs.get_mut(&doc_id).filter(|entry| !edits.is_empty() && entry.doc.text_revision() == revision) else { return false };
        entry.doc.apply_edits_elsewhere(&edits_of(&edits), now_unix_ms());
        sync_syntax_incremental(ts_registry, entry);
        true
    }

    /// Avisa de un documento recién guardado. No espera.
    pub(crate) fn tell_saved(&self, path: String) {
        let Some((host, runtime, desktop)) = ({
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.live_host().map(|host| (Arc::clone(host), Arc::clone(&guard.runtime), guard.desktop()))
        }) else {
            return;
        };
        runtime.spawn(async move {
            let _ = host.follow(desktop).await;
            let _ = host.client.did_save(&path, None).await;
            host.tell_files(&[path], FileChange::Changed);
        });
    }

    /// Avisa de archivos que se crearon, cambiaron o borraron desde ValCode.
    pub(crate) fn tell_files(&self, paths: &[String], change: FileChange) {
        if let Some(host) = self.state.lock().unwrap_or_else(|p| p.into_inner()).live_host() {
            host.tell_files(paths, change);
        }
    }
}

/// Con los números del protocolo.
#[derive(Clone, Copy)]
pub(crate) enum FileChange {
    Created = 1,
    Changed = 2,
    Deleted = 3,
}

impl ExtensionHost {
    fn tell_files(&self, paths: &[String], change: FileChange) {
        let changes: Vec<Value> = paths.iter().map(|path| json!({ "uri": path_to_file_uri(path), "type": change as u8 })).collect();
        self.tell("workspace/didChangeWatchedFiles", json!({ "changes": changes }));
    }
}
