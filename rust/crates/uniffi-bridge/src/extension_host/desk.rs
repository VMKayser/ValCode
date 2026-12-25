//! Lo que las extensiones enseñan y piden, hasta que la interfaz lo recoge.

use std::collections::{BTreeMap, HashMap, VecDeque};
use std::sync::{Mutex, MutexGuard};

use core_lsp::{file_uri_to_path, Guest};
use core_protocol::OutputSignal;
use serde_json::Value;

use super::decorations::PaintOrders;
use super::views::Views;
use super::webviews::Webviews;

/// De cada canal de salida se guarda el final.
const MAX_OUTPUT_BYTES: usize = 256 * 1024;

/// Lo que alguna extensión atiende en un documento.
#[derive(Default)]
struct Offer {
    features: Vec<String>,
    completion_triggers: Vec<String>,
    signature_triggers: Vec<String>,
}

/// Algo de la barra de estado que ha puesto una extensión.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionStatusDto {
    pub id: u64,
    /// Con sus iconos escritos `$(check)`.
    pub text: String,
    pub tooltip: String,
    /// Lo que hace al pulsarlo, si hace algo.
    pub command: Option<ExtensionCallDto>,
    pub is_right: bool,
    /// El color del tema con que se pinta el fondo: `statusBarItem.errorBackground`.
    pub background: String,
}

/// Una orden con lo que recibe, tal como hay que devolvérsela a su extensión.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionCallDto {
    pub command: String,
    /// Una lista en JSON.
    pub arguments: String,
}

impl ExtensionCallDto {
    /// La de un enlace `command:x.y?[1]`.
    pub(super) fn of_link(link: &str) -> Option<Self> {
        let link = link.strip_prefix("command:")?;
        let (command, arguments) = link.split_once('?').unwrap_or((link, ""));
        let arguments = match serde_json::from_str(&file_uri_to_path(arguments)) {
            Ok(Value::Array(arguments)) => Value::Array(arguments),
            Ok(argument) => Value::Array(vec![argument]),
            Err(_) => Value::Array(Vec::new()),
        };
        Some(Self { command: file_uri_to_path(command), arguments: arguments.to_string() })
    }
}

/// Algo que está tardando.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ExtensionTaskDto {
    pub id: u64,
    pub title: String,
    pub message: String,
    pub percent: Option<f64>,
    pub can_cancel: bool,
    /// Pide un aviso y no solo un sitio en la barra de estado.
    pub is_loud: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct RunningExtensionDto {
    pub id: String,
    pub is_active: bool,
    /// Lo que tardó en arrancar.
    pub took_ms: u32,
    /// Por qué no arrancó.
    pub error: String,
    /// Lo que ha usado y ValCode no tiene todavía.
    pub missing: Vec<String>,
}

/// Cómo está todo lo de las extensiones en un momento.
#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct ExtensionBoardDto {
    pub is_running: bool,
    /// Por orden, de izquierda a derecha.
    pub status: Vec<ExtensionStatusDto>,
    pub tasks: Vec<ExtensionTaskDto>,
    pub extensions: Vec<RunningExtensionDto>,
    /// Los canales de salida que tienen algo escrito.
    pub outputs: Vec<String>,
}

/// Algo que hay que atender. Con `id`, la extensión espera respuesta.
#[derive(Debug, Clone, PartialEq)]
pub(super) struct Errand {
    pub(super) id: Option<Value>,
    pub(super) method: String,
    pub(super) params: Value,
}

#[derive(Default)]
struct Board {
    offers: HashMap<String, Offer>,
    /// Con lo a la izquierda que quiere estar cada uno.
    status: BTreeMap<u64, (f64, ExtensionStatusDto)>,
    tasks: BTreeMap<u64, ExtensionTaskDto>,
    extensions: BTreeMap<String, RunningExtensionDto>,
    outputs: Vec<(String, String)>,
    errands: VecDeque<Errand>,
    listens_to_saving: bool,
    /// Lo que han dicho con `setContext`, para sus menús y atajos.
    context: HashMap<String, Value>,
    paint: PaintOrders,
    webviews: Webviews,
    views: Views,
}

#[derive(Default)]
pub(super) struct Desk {
    board: Mutex<Board>,
    /// Avisa de cada novedad a quien duerma esperándola.
    pub(super) news: std::sync::Arc<OutputSignal>,
}

pub(super) fn text_of(params: &Value, key: &str) -> String {
    params.get(key).and_then(Value::as_str).unwrap_or_default().to_owned()
}

pub(super) fn is_on(params: &Value, key: &str) -> bool {
    params.get(key).and_then(Value::as_bool).unwrap_or_default()
}

fn texts_of(params: &Value, key: &str) -> Vec<String> {
    params.get(key).and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(str::to_owned).collect()
}

impl Desk {
    pub(super) fn new(news: std::sync::Arc<OutputSignal>) -> Self {
        Self { board: Mutex::default(), news }
    }

    fn board(&self) -> MutexGuard<'_, Board> {
        self.board.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// Si alguna extensión atiende `feature` en ese archivo.
    pub(super) fn offers(&self, path: &str, feature: &str) -> bool {
        self.board().offers.get(path).is_some_and(|offer| offer.features.iter().any(|offered| offered == feature))
    }

    pub(super) fn completion_triggers(&self, path: &str) -> Vec<String> {
        self.board().offers.get(path).map(|offer| offer.completion_triggers.clone()).unwrap_or_default()
    }

    pub(super) fn signature_triggers(&self, path: &str) -> Vec<String> {
        self.board().offers.get(path).map(|offer| offer.signature_triggers.clone()).unwrap_or_default()
    }

    /// Alguna quiere saber que se va a guardar, por si cambia algo antes.
    pub(super) fn listens_to_saving(&self) -> bool {
        self.board().listens_to_saving
    }

    pub(super) fn context(&self, key: &str) -> Option<Value> {
        self.board().context.get(key).cloned()
    }

    pub(super) fn take_errands(&self) -> VecDeque<Errand> {
        std::mem::take(&mut self.board().errands)
    }

    pub(super) fn take_paint_orders(&self) -> PaintOrders {
        std::mem::take(&mut self.board().paint)
    }

    pub(super) fn on_webviews<T>(&self, look: impl FnOnce(&mut Webviews) -> T) -> T {
        look(&mut self.board().webviews)
    }

    pub(super) fn on_views<T>(&self, look: impl FnOnce(&Views) -> T) -> T {
        look(&self.board().views)
    }

    /// Una extensión que ni siquiera llegó a cargarse.
    pub(super) fn fail(&self, id: &str, error: String) {
        let extension = RunningExtensionDto { id: id.to_owned(), error, ..Default::default() };
        self.board().extensions.insert(id.to_owned(), extension);
        self.news.notify();
    }

    pub(super) fn output(&self, channel: &str) -> String {
        self.board().outputs.iter().find(|(name, _)| name == channel).map(|(_, text)| text.clone()).unwrap_or_default()
    }

    pub(super) fn show(&self) -> ExtensionBoardDto {
        let board = self.board();
        let mut status: Vec<_> = board.status.values().collect();
        status.sort_by(|(a, left), (b, right)| left.is_right.cmp(&right.is_right).then(b.total_cmp(a)));
        ExtensionBoardDto {
            is_running: true,
            status: status.into_iter().map(|(_, item)| item.clone()).collect(),
            tasks: board.tasks.values().cloned().collect(),
            extensions: board.extensions.values().cloned().collect(),
            outputs: board.outputs.iter().filter(|(_, text)| !text.is_empty()).map(|(name, _)| name.clone()).collect(),
        }
    }
}

impl Board {
    fn extension(&mut self, params: &Value) -> &mut RunningExtensionDto {
        let id = text_of(params, "id");
        self.extensions.entry(id.clone()).or_insert_with(|| RunningExtensionDto { id, ..Default::default() })
    }

    fn write(&mut self, params: &Value) {
        let name = text_of(params, "channel");
        if is_on(params, "close") {
            self.outputs.retain(|(channel, _)| *channel != name);
            return;
        }
        let index = self.outputs.iter().position(|(channel, _)| *channel == name).unwrap_or_else(|| {
            self.outputs.push((name, String::new()));
            self.outputs.len() - 1
        });
        let text = &mut self.outputs[index].1;
        if is_on(params, "clear") {
            text.clear();
        }
        text.push_str(params.get("text").and_then(Value::as_str).unwrap_or_default());
        if text.len() > MAX_OUTPUT_BYTES {
            // Se corta por una línea entera, y se deja sitio para no cortar otra vez enseguida.
            let from = text.len() - MAX_OUTPUT_BYTES / 2;
            let cut = text.as_bytes()[from..].iter().position(|byte| *byte == b'\n').map_or(text.len(), |at| from + at + 1);
            text.drain(..cut);
        }
    }

    fn take_note(&mut self, method: &str, params: &Value) -> bool {
        let id = params.get("id").and_then(Value::as_u64).unwrap_or_default();
        match method {
            "valcode/features" => {
                let offer = Offer {
                    features: texts_of(params, "features"),
                    completion_triggers: texts_of(params, "completionTriggers"),
                    signature_triggers: texts_of(params, "signatureTriggers"),
                };
                self.offers.insert(file_uri_to_path(&text_of(params, "uri")), offer);
            }
            "valcode/context" => {
                self.context.insert(text_of(params, "key"), params.get("value").cloned().unwrap_or_default());
            }
            "valcode/willSave" => self.listens_to_saving = is_on(params, "isOn"),
            "valcode/statusBar" if is_on(params, "hidden") => drop(self.status.remove(&id)),
            "valcode/statusBar" => {
                let command = params.get("command").filter(|command| command.is_object()).map(|command| ExtensionCallDto {
                    command: text_of(command, "command"),
                    arguments: command.get("arguments").map_or_else(|| "[]".to_owned(), Value::to_string),
                });
                let item = ExtensionStatusDto {
                    id,
                    text: text_of(params, "text"),
                    tooltip: text_of(params, "tooltip"),
                    command,
                    is_right: params.get("alignment").and_then(Value::as_u64) == Some(2),
                    background: text_of(params, "background"),
                };
                let priority = params.get("priority").and_then(Value::as_f64).unwrap_or_default();
                self.status.insert(id, (priority, item));
            }
            "valcode/progress" if is_on(params, "done") => drop(self.tasks.remove(&id)),
            "valcode/progress" => {
                let task = ExtensionTaskDto {
                    id,
                    title: text_of(params, "title"),
                    message: text_of(params, "message"),
                    percent: params.get("percent").and_then(Value::as_f64),
                    can_cancel: is_on(params, "cancellable"),
                    is_loud: is_on(params, "isLoud"),
                };
                self.tasks.insert(id, task);
            }
            "valcode/extension" => {
                let extension = self.extension(params);
                extension.is_active = text_of(params, "state") == "active";
                extension.error = text_of(params, "error");
                extension.took_ms = params.get("ms").and_then(Value::as_u64).unwrap_or_default() as u32;
            }
            "valcode/unsupported" => {
                let what = text_of(params, "what");
                let missing = &mut self.extension(params).missing;
                if !missing.contains(&what) {
                    missing.push(what);
                }
            }
            "valcode/view" => return self.views.follow(params),
            "valcode/decorationType" => self.paint.describe(params),
            "valcode/decorations" => self.paint.place(params),
            "valcode/output" if !is_on(params, "show") => self.write(params),
            _ => return false,
        }
        true
    }
}

impl Guest for Desk {
    fn notified(&self, method: &str, mut params: Value) {
        let mut board = self.board();
        if method == "valcode/webview" {
            board.webviews.follow(&mut params);
        }
        if !board.take_note(method, &params) {
            board.errands.push_back(Errand { id: None, method: method.to_owned(), params });
        }
        drop(board);
        self.news.notify();
    }

    fn asked(&self, id: Value, method: &str, params: Value) {
        self.board().errands.push_back(Errand { id: Some(id), method: method.to_owned(), params });
        self.news.notify();
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn the_status_bar_is_ordered_and_items_come_and_go() {
        let desk = Desk::default();
        let put = |id: u64, text: &str, alignment: u8, priority: Value| {
            desk.notified("valcode/statusBar", json!({ "id": id, "text": text, "alignment": alignment, "priority": priority }));
        };
        put(1, "c", 2, json!(-1));
        put(2, "a", 1, json!(0.5));
        put(3, "b", 2, json!(1e300));
        put(4, "x", 1, json!(9));
        desk.notified("valcode/statusBar", json!({ "id": 4, "hidden": true }));
        desk.notified("valcode/statusBar", json!({ "id": 2, "text": "a", "command": { "title": "", "command": "x.y", "arguments": [1] } }));
        let shown = desk.show().status;
        assert_eq!(shown.iter().map(|item| item.text.as_str()).collect::<Vec<_>>(), ["a", "b", "c"]);
        assert_eq!(shown[0].command, Some(ExtensionCallDto { command: "x.y".into(), arguments: "[1]".into() }));
        assert_eq!(desk.news.generation(), 6);
    }

    #[test]
    fn a_channel_keeps_its_last_lines() {
        let desk = Desk::default();
        let write = |params: Value| desk.notified("valcode/output", params);
        for number in 0..60_000 {
            write(json!({ "channel": "a", "text": format!("línea {number}\n") }));
        }
        let kept = desk.output("a");
        assert!(kept.len() <= MAX_OUTPUT_BYTES && kept.starts_with("línea ") && kept.ends_with("línea 59999\n"));
        write(json!({ "channel": "b", "clear": true }));
        assert_eq!(desk.show().outputs, ["a"]);
        write(json!({ "channel": "a", "close": true }));
        write(json!({ "channel": "b", "show": true }));
        assert!(desk.show().outputs.is_empty());
        assert_eq!(desk.take_errands().len(), 1);
    }

    #[test]
    fn an_extension_says_what_it_offers_and_what_it_misses() {
        let desk = Desk::default();
        desk.notified("valcode/features", json!({ "uri": "file:///w/a%20b.md", "features": ["hover"], "completionTriggers": ["."] }));
        assert!(desk.offers("/w/a b.md", "hover") && !desk.offers("/w/a b.md", "rename") && !desk.offers("/w/c.md", "hover"));
        assert_eq!(desk.completion_triggers("/w/a b.md"), ["."]);
        desk.notified("valcode/unsupported", json!({ "id": "a.b", "what": "window.registerCustomEditorProvider" }));
        desk.notified("valcode/extension", json!({ "id": "a.b", "state": "active", "ms": 12 }));
        desk.notified("valcode/unsupported", json!({ "id": "a.b", "what": "window.registerCustomEditorProvider" }));
        let expected = RunningExtensionDto { id: "a.b".into(), is_active: true, took_ms: 12, missing: vec!["window.registerCustomEditorProvider".into()], ..Default::default() };
        assert_eq!(desk.show().extensions, [expected]);
    }
}
