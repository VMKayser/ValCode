//! Las pestañas y las vistas que una extensión dibuja con una página web. La pinta el WebView de Android; aquí se
//! prepara la página como la prepara VS Code y se decide qué archivos puede pedir.

use std::collections::{BTreeMap, HashMap};
use std::fmt::Write;
use std::ops::Range;
use std::path::{Component, Path};

use core_lsp::file_uri_to_path;
use core_syntax::theme::WorkbenchThemeColors;
use serde_json::{json, Value};

use super::desk::{is_on, text_of};
use super::ExtensionCallDto;
use crate::ValCodeEngine;

/// Donde vive cada página. `.invalid` no existe en Internet: solo se lo puede contestar ValCode.
const PAGES: &str = "valcode.invalid";
const RESOURCES: &str = ".vscode-resource.vscode-cdn.net";
const MAX_RESOURCE_BYTES: u64 = 32 * 1024 * 1024;
pub(super) const MAX_ICON_BYTES: u64 = 512 * 1024;

const STYLES: &str = include_str!("webview.css");
const SCRIPT: &str = include_str!("webview.js");

#[derive(Default)]
struct Options {
    scripts: bool,
    keeps: bool,
    /// Sí o no, o las órdenes que se permiten.
    commands: Value,
    roots: Vec<String>,
}

#[derive(Default)]
struct Webview {
    owner: String,
    view_type: String,
    html: String,
    options: Options,
    /// Lo que la página guardó con `setState`, en JSON.
    state: Option<String>,
}

#[derive(Default)]
pub(super) struct Webviews(BTreeMap<u64, Webview>);

/// El icono de una de esas pestañas. Sus archivos solo están en Termux, así que viaja lo que hay en ellos.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum WebviewIconDto {
    /// Uno de los de VS Code.
    Named { name: String },
    Images { light: Vec<u8>, dark: Vec<u8> },
}

/// Lo que cambia en una de esas pestañas.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum WebviewChange {
    /// `column` es la de VS Code: 1, 2…, -1 la que tiene el foco y -2 al lado.
    Opened { title: String, column: i32, takes_focus: bool },
    /// Hay otra página que cargar.
    Drawn,
    Titled { title: String },
    Marked { icon: Option<WebviewIconDto> },
    Message { json: String },
    /// Con la columna 0 se queda donde está.
    Revealed { column: i32, takes_focus: bool },
    Closed,
}

/// Lo que pasa en una de ellas.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum WebviewEvent {
    Message { json: String },
    /// Lo que quiere recordar.
    State { json: String },
    Shown { is_visible: bool, is_active: bool, column: u32 },
    Closed,
}

/// Cómo hay que abrirla.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WebviewFrameDto {
    pub url: String,
    pub has_scripts: bool,
    /// Sigue viva mientras no se ve.
    pub keeps_context: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WebviewAnswerDto {
    pub mime: String,
    pub bytes: Vec<u8>,
}

fn column_of(params: &Value) -> i32 {
    params["column"].as_i64().unwrap_or_default() as i32
}

/// `read` da lo que hay en un archivo de Termux.
fn change_of(params: &Value, read: impl Fn(&str) -> Option<Vec<u8>>) -> Option<WebviewChange> {
    let change = params.as_object()?.keys().find(|key| *key != "id")?;
    let value = &params[change];
    Some(match change.as_str() {
        // La de una vista se pone en su sitio, no en una pestaña.
        "create" if is_on(value, "inView") => return None,
        "create" => WebviewChange::Opened { title: text_of(value, "title"), column: column_of(value), takes_focus: !is_on(value, "preserveFocus") },
        "html" | "options" => WebviewChange::Drawn,
        "title" => WebviewChange::Titled { title: text_of(params, "title") },
        "icon" => WebviewChange::Marked {
            icon: match value["name"].as_str() {
                Some(name) => Some(WebviewIconDto::Named { name: name.to_owned() }),
                None => read(&text_of(value, "light")).zip(read(&text_of(value, "dark"))).map(|(light, dark)| WebviewIconDto::Images { light, dark }),
            },
        },
        "message" => WebviewChange::Message { json: value.to_string() },
        "reveal" => WebviewChange::Revealed { column: column_of(value), takes_focus: !is_on(value, "preserveFocus") },
        "close" => WebviewChange::Closed,
        _ => return None,
    })
}

impl Webviews {
    /// Se queda con lo que dice la extensión. La página solo se guarda aquí: puede pesar mucho.
    pub(super) fn follow(&mut self, params: &mut Value) {
        let Some(id) = params["id"].as_u64() else { return };
        if is_on(params, "close") {
            self.0.remove(&id);
            return;
        }
        if let Some(create) = params.get("create") {
            let view = Webview { owner: text_of(create, "owner"), view_type: text_of(create, "viewType"), options: Options::of(&create["options"]), ..Default::default() };
            self.0.insert(id, view);
        }
        let Some(view) = self.0.get_mut(&id) else { return };
        if let Some(options) = params.get("options") {
            // Si sigue viva escondida no puede cambiar después.
            view.options = Options { keeps: view.options.keeps, ..Options::of(options) };
        }
        if let Some(Value::String(html)) = params.get_mut("html").map(Value::take) {
            view.html = html;
        }
    }

    pub(super) fn view_type(&self, id: u64) -> Option<&str> {
        self.0.get(&id).map(|view| view.view_type.as_str())
    }
}

impl Options {
    fn of(params: &Value) -> Self {
        let roots = params["roots"].as_array().into_iter().flatten().filter_map(Value::as_str).map(str::to_owned);
        Self { scripts: is_on(params, "scripts"), keeps: is_on(params, "keeps"), commands: params["commands"].clone(), roots: roots.collect() }
    }

    fn allows(&self, command: &str) -> bool {
        match &self.commands {
            Value::Array(allowed) => allowed.iter().any(|each| each == command),
            allowed => allowed == &Value::Bool(true),
        }
    }

    /// El archivo que hay detrás de `url`, si es de una de sus carpetas.
    fn resource(&self, url: &str) -> Option<String> {
        let (host, path) = url.strip_prefix("https://")?.split_once('/')?;
        if file_uri_to_path(host).strip_suffix(RESOURCES)? != "file+" {
            return None;
        }
        let path = path.split(['?', '#']).next()?;
        let path = file_uri_to_path(&format!("/{path}"));
        let goes_up = Path::new(&path).components().any(|part| part == Component::ParentDir);
        let is_allowed = self.roots.iter().any(|root| Path::new(&path).starts_with(root));
        (is_allowed && !goes_up).then_some(path)
    }
}

impl Webview {
    /// Cada tipo de vista tiene su sitio: lo que guarda una no lo ve otra.
    fn url(&self) -> String {
        const START: u64 = 0xcbf2_9ce4_8422_2325;
        let name = self.owner.bytes().chain([0]).chain(self.view_type.bytes());
        let hash = name.fold(START, |hash, byte| (hash ^ u64::from(byte)).wrapping_mul(0x0100_0000_01b3));
        format!("https://{hash:016x}.{PAGES}/")
    }

    fn page(&self, look: &Look, key: &str) -> String {
        let mut head = format!("<style id=\"_defaultStyles\">:root {{ {} }}\n{STYLES}</style>", look.styles());
        if self.options.scripts {
            let state = self.state.as_deref().map_or_else(|| "undefined".to_owned(), |state| format!("JSON.parse({})", script_text(state)));
            let script = SCRIPT.replace("$KEY", &script_text(key)).replace("$STATE", &state);
            let _ = write!(head, "<script id=\"_vscodeApiScript\">{script}</script>");
        }
        dress(&self.html, &head, look)
    }
}

/// Un texto dentro de un `<script>`: nada de lo que lleve puede cerrarlo.
fn script_text(text: &str) -> String {
    Value::from(text).to_string().replace('<', "\\u003c")
}

/// El aspecto del editor, que las páginas toman por suyo.
struct Look {
    kind: &'static str,
    theme: String,
    variables: Vec<(String, String)>,
}

fn css_color(argb: u32) -> String {
    let [alpha, red, green, blue] = argb.to_be_bytes();
    if alpha == 255 {
        return format!("#{red:02x}{green:02x}{blue:02x}");
    }
    format!("rgba({red}, {green}, {blue}, {})", (f32::from(alpha) / 255.0 * 1000.0).round() / 1000.0)
}

impl Look {
    fn new(theme: &WorkbenchThemeColors, colors: &HashMap<String, u32>, font_size: u32) -> Self {
        const FONT: &str = "\"JetBrains Mono\", monospace";
        let mut variables: Vec<(String, String)> = colors
            .iter()
            .map(|(name, color)| (name.replacen('.', "-", 1), css_color(*color)))
            // Un tema puede venir de cualquiera, y esto acaba dentro de una página.
            .filter(|(name, _)| name.chars().all(|char| char.is_ascii_alphanumeric() || char == '-'))
            .collect();
        variables.sort();
        let own = [
            ("font-family", "system-ui, sans-serif"),
            ("font-weight", "normal"),
            ("font-size", "13px"),
            ("editor-font-family", FONT),
            ("editor-font-weight", "normal"),
            ("editor-font-size", &format!("{font_size}px")),
        ];
        variables.extend(own.map(|(name, value)| (name.to_owned(), value.to_owned())));
        let kind = match (theme.is_high_contrast, theme.is_dark) {
            (false, true) => "vscode-dark",
            (false, false) => "vscode-light",
            (true, true) => "vscode-high-contrast",
            (true, false) => "vscode-high-contrast-light",
        };
        Self { kind, theme: theme.name.clone(), variables }
    }

    fn styles(&self) -> String {
        let mut styles = String::from("--text-link-decoration: none; --monaco-monospace-font: var(--vscode-editor-font-family);");
        for (name, value) in &self.variables {
            let _ = write!(styles, " --vscode-{name}: {value};");
        }
        styles
    }

    /// Como en VS Code, uno claro de alto contraste lleva también la del oscuro.
    fn classes(&self) -> &'static str {
        if self.kind == "vscode-high-contrast-light" { "vscode-high-contrast vscode-high-contrast-light" } else { self.kind }
    }

    fn body(&self) -> String {
        let name = self.theme.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;");
        format!(" data-vscode-theme-kind=\"{}\" data-vscode-theme-name=\"{name}\" data-vscode-theme-id=\"{name}\" role=\"document\"", self.kind)
    }

    /// Para una página que ya se ve.
    fn script(&self) -> String {
        let variables: serde_json::Map<String, Value> = self.variables.iter().map(|(name, value)| (format!("--vscode-{name}"), value.as_str().into())).collect();
        format!("globalThis.valcodeLook?.({}, {}, {})", Value::Object(variables), Value::from(self.kind), Value::from(self.theme.as_str()))
    }
}

/// Las etiquetas que abre una página, por orden. Lo que hay en un comentario o en un programa no cuenta.
struct Tags<'a> {
    /// En minúsculas.
    html: &'a str,
    at: usize,
}

impl Tags<'_> {
    fn skip_past(&mut self, end: &str) {
        self.at = self.html[self.at..].find(end).map_or(self.html.len(), |found| self.at + found + end.len());
    }
}

impl<'a> Iterator for Tags<'a> {
    type Item = (&'a str, Range<usize>);

    fn next(&mut self) -> Option<Self::Item> {
        loop {
            let start = self.at + self.html[self.at..].find('<')?;
            let rest = &self.html[start..];
            self.at = start + 1;
            if rest.starts_with("<!--") {
                self.skip_past("-->");
                continue;
            }
            let name = &rest[1..];
            let name = &name[..name.find(|char: char| char.is_whitespace() || matches!(char, '/' | '>')).unwrap_or(name.len())];
            if !name.starts_with(|char: char| char.is_ascii_alphabetic()) {
                continue;
            }
            // Un `>` entre comillas no la cierra.
            let mut quote = None;
            let end = rest.char_indices().find(|(_, char)| {
                match (quote, char) {
                    (None, '"' | '\'') => quote = Some(*char),
                    (Some(open), char) if open == *char => quote = None,
                    _ => {}
                }
                quote.is_none() && *char == '>'
            });
            let end = start + end.map_or(rest.len(), |(at, _)| at + 1);
            self.at = end;
            if matches!(name, "script" | "style" | "title" | "textarea") {
                self.skip_past(&format!("</{name}"));
            }
            return Some((name, start..end));
        }
    }
}

/// Lo que vale `name` en una etiqueta. `lower` es la misma en minúsculas.
fn attribute<'a>(tag: &'a str, lower: &str, name: &str) -> Option<&'a str> {
    let mut from = 0;
    loop {
        let at = from + lower[from..].find(name)?;
        from = at + name.len();
        let rest = tag[from..].trim_start();
        let is_whole = lower[..at].ends_with(|char: char| char.is_whitespace() || matches!(char, '"' | '\'' | '/'));
        let Some(value) = rest.strip_prefix('=').filter(|_| is_whole) else { continue };
        let value = value.trim_start();
        return match value.chars().next()? {
            quote @ ('"' | '\'') => value[1..].split(quote).next(),
            _ => value.split(|char: char| char.is_whitespace() || char == '>').next(),
        };
    }
}

/// La página de una extensión con los estilos de ValCode, antes que nada de lo suyo, y con el tema
/// escrito en `<body>`, donde lo buscan.
fn dress(html: &str, head: &str, look: &Look) -> String {
    let lower = html.to_ascii_lowercase();
    let start = lower.trim_start().starts_with("<!doctype").then(|| lower.find('>')).flatten().map_or(0, |end| end + 1);
    // Lo que se cambia, por orden: qué trozo, y por qué.
    let mut changes: Vec<(Range<usize>, String)> = Vec::new();
    let mut head_at = None;
    let mut has_body = false;
    for (name, tag) in (Tags { html: &lower, at: start }) {
        let (text, lower) = (&html[tag.clone()], &lower[tag.clone()]);
        match name {
            "html" if head_at.is_none() => head_at = Some(tag.end),
            "head" if changes.is_empty() => head_at = Some(tag.end),
            // Las páginas de antes de 2020 escribían la dirección de los archivos de otra manera.
            "meta" if attribute(text, lower, "http-equiv").is_some_and(|value| value.eq_ignore_ascii_case("content-security-policy")) => {
                let source = "https://*.vscode-cdn.net";
                changes.push((tag, text.replace("vscode-webview-resource:", source).replace("vscode-resource:", source)));
            }
            "body" => {
                // Con un atributo repetido vale el primero.
                let class = attribute(text, lower, "class").unwrap_or_default().replace('"', "&quot;");
                let at = tag.start + "<body".len();
                changes.push((at..at, format!(" class=\"vscode-body {} {class}\"{}", look.classes(), look.body())));
                has_body = true;
                break;
            }
            _ => {}
        }
    }
    let head_at = head_at.unwrap_or(start);
    changes.insert(changes.partition_point(|(place, _)| place.start < head_at), (head_at..head_at, head.to_owned()));
    let mut page = String::from("<!DOCTYPE html>\n");
    let mut at = start;
    for (place, text) in changes {
        page.push_str(&html[at..place.start]);
        page.push_str(&text);
        at = place.end;
    }
    page.push_str(&html[at..]);
    if !has_body {
        // Una segunda `<body>` solo añade sus atributos a la que el navegador puso por su cuenta.
        let _ = write!(page, "<body class=\"vscode-body {}\"{}>", look.classes(), look.body());
    }
    page
}

fn mime_of(path: &str) -> &'static str {
    let extension = Path::new(path).extension().and_then(|extension| extension.to_str()).unwrap_or_default().to_ascii_lowercase();
    match extension.as_str() {
        "html" | "htm" => "text/html",
        "css" => "text/css",
        "js" | "mjs" | "cjs" => "text/javascript",
        "json" | "map" => "application/json",
        "svg" => "image/svg+xml",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "avif" => "image/avif",
        "bmp" => "image/bmp",
        "ico" => "image/x-icon",
        "woff" => "font/woff",
        "woff2" => "font/woff2",
        "ttf" => "font/ttf",
        "otf" => "font/otf",
        "wasm" => "application/wasm",
        "mp3" => "audio/mpeg",
        "ogg" => "audio/ogg",
        "wav" => "audio/wav",
        "mp4" => "video/mp4",
        "webm" => "video/webm",
        "pdf" => "application/pdf",
        "txt" | "md" => "text/plain",
        _ => "application/octet-stream",
    }
}

#[uniffi::export]
impl ValCodeEngine {
    pub fn webview_frame(&self, id: u64) -> Option<WebviewFrameDto> {
        self.on_webview(id, |view| WebviewFrameDto { url: view.url(), has_scripts: view.options.scripts, keeps_context: view.options.keeps })
    }

    /// Lo que hay en `url`: su página, o un archivo que se le deja leer. `key` es la contraseña con la
    /// que la página habla con ValCode, distinta cada vez: lo que lleve dentro de otros no la sabe.
    /// Puede leer de Termux: fuera del hilo de la interfaz.
    pub fn webview_answer(&self, id: u64, url: String, key: String) -> Option<WebviewAnswerDto> {
        let look = self.webview_look();
        let found = self.on_webview(id, |view| {
            let is_page = url.split(['?', '#']).next() == Some(view.url().as_str());
            if is_page { Ok(view.page(&look, &key)) } else { Err(view.options.resource(&url)) }
        })?;
        let path = match found {
            Ok(page) => return Some(WebviewAnswerDto { mime: "text/html".to_owned(), bytes: page.into_bytes() }),
            Err(path) => path?,
        };
        let bytes = self.read_in_termux(&path, MAX_RESOURCE_BYTES)?;
        Some(WebviewAnswerDto { mime: mime_of(&path).to_owned(), bytes })
    }

    /// Lo que hay que ejecutar en una página ya abierta para que siga al tema.
    pub fn webview_look_script(&self) -> String {
        self.webview_look().script()
    }

    /// La orden de un enlace `command:`, si a esa página se le permite.
    pub fn webview_command(&self, id: u64, uri: String) -> Option<ExtensionCallDto> {
        let call = ExtensionCallDto::of_link(&uri)?;
        self.on_webview(id, |view| view.options.allows(&call.command))?.then_some(call)
    }

    pub fn webview_event(&self, id: u64, event: WebviewEvent) {
        let event = match event {
            WebviewEvent::Message { json } => json!({ "id": id, "message": serde_json::from_str::<Value>(&json).unwrap_or_default() }),
            WebviewEvent::State { json } => {
                self.on_webview(id, |view| view.state = Some(json).filter(|json| !json.is_empty()));
                return;
            }
            WebviewEvent::Shown { is_visible, is_active, column } => {
                json!({ "id": id, "shown": { "visible": is_visible, "active": is_active, "viewColumn": column } })
            }
            WebviewEvent::Closed => {
                if let Some((host, _)) = self.host_and_runtime() {
                    host.desk.on_webviews(|views| views.0.remove(&id));
                }
                json!({ "id": id, "closed": true })
            }
        };
        self.tell_host("valcode/webviewEvent", event);
    }
}

impl ValCodeEngine {
    pub(super) fn webview_change(&self, params: &Value) -> Option<WebviewChange> {
        change_of(params, |path| self.read_in_termux(path, MAX_ICON_BYTES))
    }

    /// Siempre por Termux, que es donde vive la extensión: así no alcanza lo que es de la app.
    pub(super) fn read_in_termux(&self, path: &str, limit: u64) -> Option<Vec<u8>> {
        let (runtime, agent) = self.require_agent().ok()?;
        let is_small = runtime.block_on(agent.fs_stat(path)).ok()?.size <= limit;
        is_small.then(|| runtime.block_on(agent.fs_read_all(path)).ok()).flatten().map(|read| read.bytes)
    }

    fn on_webview<T>(&self, id: u64, look: impl FnOnce(&mut Webview) -> T) -> Option<T> {
        let (host, _) = self.host_and_runtime()?;
        host.desk.on_webviews(|views| views.0.get_mut(&id).map(look))
    }

    fn webview_look(&self) -> Look {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Look::new(&guard.active_theme, &guard.active_theme.by_name, guard.settings.general.font_size)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn look() -> Look {
        let theme = core_syntax::theme::ThemeRegistry::load_builtin("Dark Modern").unwrap();
        Look { variables: vec![("editor-background".into(), "#1f1f1f".into())], ..Look::new(&theme, &HashMap::new(), 14) }
    }

    fn dressed(html: &str) -> String {
        let look = look();
        dress(html, "[head]", &look).replace(&look.body(), " [theme]")
    }

    #[test]
    fn a_page_knows_whether_the_theme_is_high_contrast() {
        let kind = |theme: &str| Look::new(&core_syntax::theme::ThemeRegistry::load_builtin(theme).unwrap(), &HashMap::new(), 14).classes();
        assert_eq!(["Light Modern", "Default High Contrast"].map(kind), ["vscode-light", "vscode-high-contrast"]);
        assert_eq!(kind("Default High Contrast Light"), "vscode-high-contrast vscode-high-contrast-light");
    }

    #[test]
    fn a_page_gets_its_look_before_anything_else() {
        assert_eq!(
            dressed("<!doctype html>\n<HTML lang=es><Head data-a='>'><title><body></title></head><body id=x class='a \"b'>hi</body></html>"),
            "<!DOCTYPE html>\n\n<HTML lang=es><Head data-a='>'>[head]<title><body></title></head>\
             <body class=\"vscode-body vscode-dark a &quot;b\" [theme] id=x class='a \"b'>hi</body></html>"
        );
        assert_eq!(dressed("<!-- <head> --><p>hi"), "<!DOCTYPE html>\n[head]<!-- <head> --><p>hi<body class=\"vscode-body vscode-dark\" [theme]>");
        assert_eq!(dressed("<html><header>ñ</header>"), "<!DOCTYPE html>\n<html>[head]<header>ñ</header><body class=\"vscode-body vscode-dark\" [theme]>");
        assert_eq!(dressed(""), "<!DOCTYPE html>\n[head]<body class=\"vscode-body vscode-dark\" [theme]>");
        assert_eq!(dressed("<body"), "<!DOCTYPE html>\n[head]<body class=\"vscode-body vscode-dark \" [theme]");
        let old = dressed("<head><meta content=\"img-src vscode-resource: 'self'\" http-equiv=Content-Security-Policy></head><script>'<body>'</script>");
        assert!(old.starts_with("<!DOCTYPE html>\n<head>[head]<meta content=\"img-src https://*.vscode-cdn.net 'self'\""), "{old}");
    }

    #[test]
    fn a_page_reads_only_what_it_is_given() {
        let options = Options { roots: vec!["/x/ext".into()], ..Default::default() };
        let read = |url: &str| options.resource(url);
        assert_eq!(read("https://file%2B.vscode-resource.vscode-cdn.net/x/ext/a%20b.css?v=1#z").as_deref(), Some("/x/ext/a b.css"));
        assert_eq!(read("https://file+.vscode-resource.vscode-cdn.net/x/ext/a.css").as_deref(), Some("/x/ext/a.css"));
        for refused in [
            "https://file+.vscode-resource.vscode-cdn.net/x/extra/a.css",
            "https://file+.vscode-resource.vscode-cdn.net/x/ext/../secret",
            "https://file+.vscode-resource.vscode-cdn.net/x/ext/%2e%2e%2fsecret",
            "https://git+.vscode-resource.vscode-cdn.net/x/ext/a.css",
            "https://file+.vscode-resource.vscode-cdn.net.evil.com/x/ext/a.css",
            "http://file+.vscode-resource.vscode-cdn.net/x/ext/a.css",
            "https://example.com/x/ext/a.css",
        ] {
            assert_eq!(read(refused), None, "{refused}");
        }
    }

    #[test]
    fn what_a_theme_or_a_page_says_cannot_break_out() {
        let theme = core_syntax::theme::ThemeRegistry::load_builtin("Light Modern").unwrap();
        let colors = HashMap::from([("a}</style><script>".to_owned(), 0), ("editor.background".to_owned(), 0x8000_00FF)]);
        let theme = WorkbenchThemeColors { name: "\"><script>".into(), ..theme };
        let look = Look::new(&theme, &colors, 14);
        assert!(look.styles().contains("--vscode-editor-background: rgba(0, 0, 255, 0.502);"), "{}", look.styles());
        let view = Webview { state: Some("\"</script>\"".into()), options: Options { scripts: true, ..Default::default() }, ..Default::default() };
        let page = view.page(&look, "k");
        assert_eq!(page.matches("<script").count(), 1, "{page}");
        assert!(page.contains("JSON.parse(\"\\\"\\u003c/script>\\\"\")") && page.contains("name=\"&quot;>&lt;script>\""), "{page}");
    }

    #[test]
    fn a_change_says_what_there_is_to_do() {
        let change = |params| change_of(&params, |path| path.ends_with(".svg").then(|| path.into()));
        assert_eq!(change(json!({ "id": 1, "html": "<p>" })), Some(WebviewChange::Drawn));
        assert_eq!(change(json!({ "id": 1, "reveal": { "column": 0, "preserveFocus": true } })), Some(WebviewChange::Revealed { column: 0, takes_focus: false }));
        assert_eq!(change(json!({ "id": 1, "message": null })), Some(WebviewChange::Message { json: "null".into() }));
        assert_eq!(change(json!({ "id": 1, "icon": {} })), Some(WebviewChange::Marked { icon: None }));
        assert_eq!(change(json!({ "id": 1, "icon": { "light": "a.svg", "dark": "b.zip" } })), Some(WebviewChange::Marked { icon: None }));
        let icon = WebviewIconDto::Images { light: b"a.svg".into(), dark: b"b.svg".into() };
        assert_eq!(change(json!({ "id": 1, "icon": { "light": "a.svg", "dark": "b.svg" } })), Some(WebviewChange::Marked { icon: Some(icon) }));
        assert_eq!(change(json!({ "id": 1, "icon": { "name": "beaker" } })), Some(WebviewChange::Marked { icon: Some(WebviewIconDto::Named { name: "beaker".into() }) }));
        assert_eq!(change(json!({ "id": 1, "create": { "inView": true } })), None);
        assert_eq!(change(json!({ "id": 1 })), None);
    }

    #[test]
    fn a_link_runs_only_what_is_allowed() {
        assert!(Options { commands: json!(true), ..Default::default() }.allows("a"));
        assert!(!Options { commands: json!(false), ..Default::default() }.allows("a"));
        assert!(!Options::default().allows("a"));
        let some = Options { commands: json!(["a"]), ..Default::default() };
        assert!(some.allows("a") && !some.allows("b"));
    }
}
