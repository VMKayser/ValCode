//! Lo que las extensiones piden al editor. Lo que sabe hacer el núcleo se hace aquí; lo demás es cosa de
//! la interfaz, que lo recoge con [`ValCodeEngine::extensions_take`].

use core_languages::{canonical_id, vscode_id};
use core_lsp::{file_uri_to_path, parse_location, parse_workspace_edit};
use serde_json::{json, Value};

use super::desk::{is_on, text_of, Errand};
use super::webviews::WebviewChange;
use super::{ExtensionCallDto, ExtensionHost};
use crate::code_help::ReferenceDto;
use crate::settings_page::SettingValueDto;
use crate::{now_unix_ms, sync_syntax_incremental, EditorSettingsDto, EngineState, Indentation, ValCodeEngine};

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionPickItemDto {
    pub label: String,
    pub description: String,
    pub detail: String,
    pub is_picked: bool,
    /// No se elige: separa las de debajo, con su nombre.
    pub is_separator: bool,
}

/// Una lista para elegir, o un texto para escribir.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionPickDto {
    pub id: u64,
    /// La extensión la va cambiando mientras se ve; se le cuenta todo con
    /// [`ValCodeEngine::extension_pick_event`]. Las demás esperan una sola respuesta.
    pub is_live: bool,
    pub is_list: bool,
    pub title: String,
    pub placeholder: String,
    pub prompt: String,
    pub value: String,
    pub is_password: bool,
    pub is_busy: bool,
    pub picks_many: bool,
    /// Se busca también en lo de detrás del nombre, y en lo de debajo.
    pub searches_description: bool,
    pub searches_detail: bool,
    /// Por qué no vale lo escrito.
    pub problem: String,
    pub items: Vec<ExtensionPickItemDto>,
}

/// Lo que una extensión necesita de la interfaz. Lo que lleva `id` espera un
/// [`ValCodeEngine::extension_answer`].
#[derive(Debug, Clone, uniffi::Enum)]
pub enum ExtensionErrand {
    /// Hay que volver a dibujar estos documentos.
    DocumentsChanged { doc_ids: Vec<u64> },
    /// El texto es el mismo, pero hay algo nuevo pintado encima.
    Repaint,
    DocumentSaved { doc_id: u64 },
    SettingsChanged { settings: EditorSettingsDto },
    /// Se contesta con el puesto de la opción elegida. `severity`: 1 error, 2 aviso, 3 información.
    Message { id: u64, severity: u8, text: String, detail: String, is_modal: bool, options: Vec<String> },
    /// Se contesta con los puestos elegidos, o con lo escrito.
    Pick { pick: ExtensionPickDto },
    PickClosed { id: u64 },
    /// Con `text` no es un archivo, sino algo que la extensión quiere enseñar.
    OpenDocument { id: u64, path: String, text: Option<String>, language_id: String, line: Option<u32>, col_utf16: u32 },
    Reveal { doc_id: u64, line: u32 },
    /// Unos sitios del proyecto, para ir a uno.
    ShowPlaces { places: Vec<ReferenceDto> },
    /// Una fila de una vista, o la vista entera, que hay que traer a la pantalla.
    RevealRow { view: String, handle: Option<String>, selects: bool, takes_focus: bool },
    /// Una pestaña que la extensión dibuja con una página web.
    Webview { id: u64, change: WebviewChange },
    ReadClipboard { id: u64 },
    WriteClipboard { id: u64, text: String },
    OpenLink { id: u64, uri: String },
    /// Un comando que no es de ninguna extensión.
    Run { id: u64, call: ExtensionCallDto },
    ShowOutput { channel: String },
    TerminalOpened { id: u64, name: String, cwd: Option<String> },
    TerminalText { id: u64, text: String },
    TerminalShown { id: u64 },
    TerminalClosed { id: u64 },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionAnswer {
    /// Se cerró sin elegir nada.
    Nothing,
    Done,
    Index { index: u32 },
    Picked { indices: Vec<u32> },
    Text { text: String },
    /// No se pudo, y por qué.
    Refused { reason: String },
}

/// Lo que pasa en una lista que la extensión maneja mientras se ve.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionPickEvent {
    Typed { text: String },
    Accepted { indices: Vec<u32> },
    Hidden,
}

fn number(params: &Value, pointer: &str) -> Option<u32> {
    params.pointer(pointer).and_then(Value::as_u64).map(|number| number as u32)
}

fn pick_of(id: u64, params: &Value, is_live: bool, is_list: bool) -> ExtensionPickDto {
    let item = |item: &Value| ExtensionPickItemDto {
        label: text_of(item, "label"),
        description: text_of(item, "description"),
        detail: text_of(item, "detail"),
        is_picked: is_on(item, "picked"),
        is_separator: is_on(item, "isSeparator"),
    };
    ExtensionPickDto {
        id,
        is_live,
        is_list,
        title: text_of(params, "title"),
        placeholder: text_of(params, "placeholder"),
        prompt: text_of(params, "prompt"),
        value: text_of(params, "value"),
        is_password: is_on(params, "password"),
        is_busy: is_on(params, "busy"),
        picks_many: is_on(params, "many"),
        searches_description: is_on(params, "byDescription"),
        searches_detail: is_on(params, "byDetail"),
        problem: text_of(params, "problem"),
        items: params.get("items").and_then(Value::as_array).into_iter().flatten().map(item).collect(),
    }
}

/// Lo que se hace con algo que piden.
enum Outcome {
    /// Hecho, y esto es lo que hay que contestar.
    Answer(Value),
    /// Hecho; además la interfaz tiene que enterarse.
    AnswerAndTell(Value, ExtensionErrand),
    /// Lo hace la interfaz.
    Ask(ExtensionErrand),
    Nothing,
}

#[uniffi::export]
impl ValCodeEngine {
    /// Atiende lo que las extensiones han pedido y devuelve lo que le toca a la interfaz. Puede leer y
    /// escribir archivos: fuera del hilo de la interfaz.
    pub fn extensions_take(&self) -> Vec<ExtensionErrand> {
        let Some((host, runtime)) = self.host_and_runtime() else { return Vec::new() };
        let mut left = Vec::new();
        let orders = host.desk.take_paint_orders();
        if !orders.is_empty() {
            self.state.lock().unwrap_or_else(|p| p.into_inner()).obey(orders);
            left.push(ExtensionErrand::Repaint);
        }
        for Errand { id, method, params } in host.desk.take_errands() {
            let number = id.as_ref().and_then(Value::as_u64).or_else(|| params.get("id")?.as_u64()).unwrap_or_default();
            let answer = match self.attend(number, &method, &params) {
                Outcome::Answer(answer) => Some(answer),
                Outcome::AnswerAndTell(answer, errand) => {
                    left.push(errand);
                    Some(answer)
                }
                Outcome::Ask(errand) => {
                    left.push(errand);
                    None
                }
                Outcome::Nothing => Some(Value::Null),
            };
            if let (Some(id), Some(answer)) = (id, answer) {
                // Que vean ya el documento como quedó.
                self.update_host();
                let _ = runtime.block_on(host.client.reply(id, answer));
            }
        }
        left
    }

    pub fn extension_answer(&self, id: u64, answer: ExtensionAnswer) {
        // Si se abrió algo, la extensión lo busca en cuanto le contestan.
        let Some((host, runtime)) = self.update_host() else { return };
        let answer = match answer {
            ExtensionAnswer::Nothing => Value::Null,
            ExtensionAnswer::Done => true.into(),
            ExtensionAnswer::Index { index } => index.into(),
            ExtensionAnswer::Picked { indices } => indices.into(),
            ExtensionAnswer::Text { text } => text.into(),
            ExtensionAnswer::Refused { reason } => {
                let _ = runtime.block_on(host.client.refuse(id.into(), &reason));
                return;
            }
        };
        let _ = runtime.block_on(host.client.reply(id.into(), answer));
    }

    pub fn extension_pick_event(&self, id: u64, event: ExtensionPickEvent) {
        let event = match event {
            ExtensionPickEvent::Typed { text } => json!({ "id": id, "value": text }),
            ExtensionPickEvent::Accepted { indices } => json!({ "id": id, "accepted": indices }),
            ExtensionPickEvent::Hidden => json!({ "id": id, "hidden": true }),
        };
        self.tell_host("valcode/pickEvent", event);
    }

    /// Pide que se deje algo que está tardando.
    pub fn extension_cancel(&self, task_id: u64) {
        self.tell_host("valcode/pickEvent", json!({ "id": task_id, "cancelled": true }));
    }

    /// Una terminal de una extensión que se cerró.
    pub fn extension_terminal_closed(&self, id: u64) {
        self.tell_host("valcode/terminalClosed", json!({ "id": id }));
    }
}

impl ValCodeEngine {
    pub(super) fn host_and_runtime(&self) -> Option<(std::sync::Arc<ExtensionHost>, std::sync::Arc<tokio::runtime::Runtime>)> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Some((guard.live_host()?.clone(), guard.runtime.clone()))
    }

    pub(super) fn tell_host(&self, method: &'static str, params: Value) {
        if let Some((host, _)) = self.host_and_runtime() {
            host.tell(method, params);
        }
    }

    fn attend(&self, id: u64, method: &str, params: &Value) -> Outcome {
        use Outcome::{Answer, Ask, Nothing};
        let text = |key: &str| text_of(params, key);
        match method {
            "valcode/languages" => {
                let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                Answer(guard.languages.all().iter().map(|language| vscode_id(&language.id)).collect())
            }
            "valcode/languageOf" => {
                let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                Answer(vscode_id(guard.languages.detect(&text("path"), None)).into())
            }
            "valcode/setLanguage" => self.changed_document(params, |engine, doc_id| {
                engine.set_document_language(doc_id, canonical_id(&text("languageId")).to_owned()).is_ok()
            }),
            "workspace/applyEdit" => self.apply_what_they_ask(&params["edit"]),
            "valcode/save" => self.save_what_they_ask(params),
            "valcode/updateConfiguration" => {
                let value = Some(params["value"].clone()).filter(|value| !value.is_null());
                let changed = self.change_setting(text("key"), value.as_ref().map(SettingValueDto::from_json), is_on(params, "toWorkspace"));
                match changed {
                    Ok(settings) => Outcome::AnswerAndTell(true.into(), ExtensionErrand::SettingsChanged { settings }),
                    Err(_) => Answer(false.into()),
                }
            }
            "valcode/insertSnippet" => self.changed_document(params, |engine, doc_id| {
                let places = params["ranges"].as_array().into_iter().flatten().filter_map(|range| {
                    Some([number(range, "/start/line")?, number(range, "/start/character")?, number(range, "/end/line")?, number(range, "/end/character")?])
                });
                engine.on_document(doc_id, |state| {
                    if let Some(entry) = state.docs.get_mut(&doc_id) {
                        entry.doc.set_selections_utf16(&places.collect::<Vec<_>>());
                    }
                    state.insert_snippet(doc_id, &text("snippet"), 0, 0, now_unix_ms());
                })
            }),
            "valcode/select" => self.changed_document(params, |engine, doc_id| {
                let places = params["selections"].as_array().into_iter().flatten().filter_map(|range| {
                    Some([number(range, "/anchor/line")?, number(range, "/anchor/character")?, number(range, "/active/line")?, number(range, "/active/character")?])
                });
                engine.on_document(doc_id, |state| {
                    if let Some(entry) = state.docs.get_mut(&doc_id) {
                        entry.doc.set_selections_utf16(&places.collect::<Vec<_>>());
                    }
                })
            }),
            "valcode/indentation" => self.changed_document(params, |engine, doc_id| {
                engine.on_document(doc_id, |state| {
                    if let Some(entry) = state.docs.get_mut(&doc_id) {
                        let tab_size = number(params, "/tabSize").unwrap_or(4).clamp(1, 255) as u8;
                        entry.indentation = Indentation { tab_size, insert_spaces: is_on(params, "insertSpaces") };
                        entry.is_indentation_chosen = true;
                    }
                })
            }),
            "valcode/reveal" => match self.document_at(params) {
                Some(doc_id) => Ask(ExtensionErrand::Reveal { doc_id, line: number(params, "/range/start/line").unwrap_or_default() }),
                None => Nothing,
            },
            "valcode/showPlaces" => {
                let places = params["places"].as_array().into_iter().flatten().filter_map(parse_location).collect();
                Outcome::AnswerAndTell(Value::Null, ExtensionErrand::ShowPlaces { places: self.places(places).unwrap_or_default() })
            }
            "valcode/showMessage" => Ask(ExtensionErrand::Message {
                id,
                severity: number(params, "/severity").unwrap_or(3).clamp(1, 3) as u8,
                text: text("message"),
                detail: text("detail"),
                is_modal: is_on(params, "modal"),
                options: params["items"].as_array().into_iter().flatten().filter_map(Value::as_str).map(str::to_owned).collect(),
            }),
            "valcode/quickPick" => Ask(ExtensionErrand::Pick { pick: pick_of(id, params, false, true) }),
            "valcode/inputBox" => Ask(ExtensionErrand::Pick { pick: pick_of(id, params, false, false) }),
            "valcode/pick" => Ask(ExtensionErrand::Pick { pick: pick_of(id, params, true, is_on(params, "isList")) }),
            "valcode/pickClosed" => Ask(ExtensionErrand::PickClosed { id }),
            "valcode/showDocument" => Ask(ExtensionErrand::OpenDocument {
                id,
                path: file_uri_to_path(&text("uri")),
                text: params.get("text").and_then(Value::as_str).map(str::to_owned),
                language_id: canonical_id(&text("languageId")).to_owned(),
                line: number(params, "/selection/start/line"),
                col_utf16: number(params, "/selection/start/character").unwrap_or_default(),
            }),
            "valcode/view" => Ask(ExtensionErrand::RevealRow {
                view: text_of(params, "id"),
                handle: params["reveal"]["handle"].as_str().map(str::to_owned),
                selects: is_on(&params["reveal"], "select"),
                takes_focus: is_on(&params["reveal"], "focus"),
            }),
            "valcode/webview" => self.webview_change(params).map_or(Nothing, |change| Ask(ExtensionErrand::Webview { id, change })),
            "valcode/clipboard" => Ask(match params.get("text").and_then(Value::as_str) {
                Some(text) => ExtensionErrand::WriteClipboard { id, text: text.to_owned() },
                None => ExtensionErrand::ReadClipboard { id },
            }),
            "valcode/openExternal" => Ask(ExtensionErrand::OpenLink { id, uri: text("uri") }),
            "valcode/executeCommand" => {
                let call = ExtensionCallDto { command: text("command"), arguments: params["arguments"].to_string() };
                Ask(ExtensionErrand::Run { id, call })
            }
            "valcode/output" => Ask(ExtensionErrand::ShowOutput { channel: text("channel") }),
            "valcode/terminal" => {
                let create = &params["create"];
                if create.is_object() {
                    let cwd = Some(text_of(create, "cwd")).filter(|cwd| !cwd.is_empty());
                    Ask(ExtensionErrand::TerminalOpened { id, name: text_of(create, "name"), cwd })
                } else if is_on(params, "close") {
                    Ask(ExtensionErrand::TerminalClosed { id })
                } else if is_on(params, "show") {
                    Ask(ExtensionErrand::TerminalShown { id })
                } else {
                    Ask(ExtensionErrand::TerminalText { id, text: text("text") })
                }
            }
            _ => Nothing,
        }
    }

    fn document_at(&self, params: &Value) -> Option<u64> {
        let path = file_uri_to_path(params["uri"].as_str()?);
        self.state.lock().unwrap_or_else(|p| p.into_inner()).doc_at(&path)
    }

    fn on_document(&self, doc_id: u64, change: impl FnOnce(&mut EngineState)) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if !guard.docs.contains_key(&doc_id) {
            return false;
        }
        change(&mut guard);
        let EngineState { ref ts_registry, ref mut docs, .. } = *guard;
        if let Some(entry) = docs.get_mut(&doc_id) {
            sync_syntax_incremental(ts_registry, entry);
        }
        true
    }

    /// Hace `change` en el documento del que hablan, si está abierto.
    fn changed_document(&self, params: &Value, change: impl FnOnce(&Self, u64) -> bool) -> Outcome {
        match self.document_at(params).filter(|doc_id| change(self, *doc_id)) {
            Some(doc_id) => Outcome::AnswerAndTell(true.into(), ExtensionErrand::DocumentsChanged { doc_ids: vec![doc_id] }),
            None => Outcome::Answer(false.into()),
        }
    }

    fn apply_what_they_ask(&self, edit: &Value) -> Outcome {
        let refused = || Outcome::Answer(json!({ "applied": false }));
        let Ok(files) = parse_workspace_edit(edit) else { return refused() };
        let known = self.revisions();
        // Si dicen para qué versión eran los cambios y ya es otra, caerían donde no deben.
        let is_old = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let mut changes = edit["documentChanges"].as_array().into_iter().flatten();
            changes.any(|change| {
                let version = change.pointer("/textDocument/version").and_then(Value::as_u64);
                let path = change.pointer("/textDocument/uri").and_then(Value::as_str).map(file_uri_to_path);
                let revision = path.and_then(|path| Some(known[&guard.doc_at(&path)?] & 0x7fff_ffff));
                version.is_some() && version != revision
            })
        };
        if is_old {
            return refused();
        }
        match self.apply_for_extensions(files, &known) {
            Ok(change) => Outcome::AnswerAndTell(json!({ "applied": true }), ExtensionErrand::DocumentsChanged { doc_ids: change.documents }),
            Err(_) => refused(),
        }
    }

    fn save_what_they_ask(&self, params: &Value) -> Outcome {
        let unsaved = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let one = params["uri"].as_str().map(file_uri_to_path);
            let is_wanted = |path: &str| one.as_deref().is_none_or(|one| one == path);
            let docs = guard.docs.iter().filter(|(_, entry)| entry.doc.is_dirty() && entry.doc.file_path().is_some_and(is_wanted));
            docs.map(|(id, _)| *id).collect::<Vec<_>>()
        };
        let mut saved = Vec::new();
        for doc_id in &unsaved {
            self.format_before_saving(*doc_id);
            if self.save_document(*doc_id).is_ok() {
                saved.push(*doc_id);
            }
        }
        let is_done: Value = (saved.len() == unsaved.len()).into();
        match saved[..] {
            [] => Outcome::Answer(is_done),
            [doc_id] => Outcome::AnswerAndTell(is_done, ExtensionErrand::DocumentSaved { doc_id }),
            _ => Outcome::AnswerAndTell(is_done, ExtensionErrand::DocumentsChanged { doc_ids: saved }),
        }
    }
}
