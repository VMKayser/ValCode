//! Los menús y atajos de las extensiones: qué toca enseñar según lo que hay en pantalla.

use std::path::Path;

use core_lsp::path_to_file_uri;
use core_syntax::menus::{self, KeyAnswer};
use core_syntax::InstalledExtensionInfo;
use serde_json::{json, Value};

use super::ExtensionCallDto;
use crate::{vscode_id, EngineState, ValCodeEngine};

/// Dónde está la persona al abrir un menú o pulsar unas teclas.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionFocus {
    Editor,
    Explorer,
    Elsewhere,
}

/// Sobre qué se abre un menú: un documento abierto, o un archivo o carpeta del explorador.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionPlaceDto {
    pub focus: ExtensionFocus,
    pub doc_id: Option<u64>,
    pub path: Option<String>,
    pub is_folder: bool,
    /// La página de una extensión que se ve, si no es un documento.
    pub webview: Option<u64>,
    /// Una vista de una extensión, y su fila si es sobre una.
    pub view: Option<String>,
    pub item: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionIconDto {
    /// Uno de los de VS Code.
    Named { name: String },
    Files { light: String, dark: String },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionMenuItemDto {
    pub call: ExtensionCallDto,
    pub title: String,
    pub icon: Option<ExtensionIconDto>,
    /// Los de un mismo grupo van juntos.
    pub group: String,
    /// El submenú del que cuelga, si cuelga de alguno.
    pub submenu: Option<String>,
    pub shortcut: String,
    pub is_enabled: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionKeyAnswer {
    /// Esas teclas no son de ninguna.
    Nothing,
    /// Falta la segunda parte.
    Waits,
    Runs { call: ExtensionCallDto },
}

/// Lo que se sabe del sitio.
pub(super) struct Surroundings<'a> {
    state: &'a EngineState,
    place: &'a ExtensionPlaceDto,
    path: Option<String>,
    language: Option<String>,
}

impl<'a> Surroundings<'a> {
    pub(super) fn new(state: &'a EngineState, place: &'a ExtensionPlaceDto) -> Self {
        let entry = place.doc_id.and_then(|id| state.docs.get(&id));
        let path = entry.and_then(|entry| entry.doc.file_path()).map(str::to_owned).or_else(|| place.path.clone());
        let language = match (entry, &path) {
            (Some(entry), _) => Some(entry.known_as().to_owned()),
            (None, Some(path)) if !place.is_folder => Some(vscode_id(state.languages.detect(path, None)).to_owned()),
            _ => None,
        };
        Self { state, place, path, language }
    }

    /// Como lo reciben las órdenes: `exthost` lo convierte en una `Uri`.
    fn resource(&self) -> Option<Value> {
        self.path.as_ref().map(|path| json!({ "$uri": path_to_file_uri(path) }))
    }

    pub(super) fn lookup(&self, key: &str) -> Option<Value> {
        if let Some(setting) = key.strip_prefix("config.") {
            return self.state.setting(setting);
        }
        let ExtensionPlaceDto { focus, doc_id, is_folder, webview, view, item, .. } = self.place;
        let path = self.path.as_deref().map(Path::new);
        let name = |part: Option<&std::ffi::OsStr>| part.map(|part| part.to_string_lossy().into_owned());
        let entry = doc_id.and_then(|id| self.state.docs.get(&id));
        let selections = entry.map(|entry| &entry.doc.selections().ranges);
        let has_folder = self.state.workspace_root.is_some();
        let value = match key {
            "isLinux" | "isWorkspaceTrusted" => json!(true),
            "workspaceFolderCount" => json!(u8::from(has_folder)),
            "workbenchState" => json!(if has_folder { "folder" } else { "empty" }),

            "resource" => json!(path_to_file_uri(self.path.as_deref()?)),
            "resourceSet" | "isFileSystemResource" => json!(path.is_some()),
            "resourceScheme" => json!(if path.is_some() { "file" } else { "untitled" }),
            "resourcePath" => json!(self.path.as_deref()?),
            "resourceFilename" => json!(name(path?.file_name())?),
            "resourceExtname" => json!(format!(".{}", name(path?.extension())?)),
            "resourceDirname" => json!(path?.parent()?.to_string_lossy()),
            "resourceLangId" => json!(self.language.as_ref()?),

            "editorLangId" if entry.is_some() => json!(self.language.as_ref()?),
            "activeWebviewPanelId" => json!(self.state.live_host()?.desk.on_webviews(|views| views.view_type((*webview)?).map(str::to_owned))?),
            "view" | "focusedView" => json!(view.as_ref()?),
            "viewItem" => json!(self.state.live_host()?.desk.on_views(|views| views.context_of(view.as_deref()?, item.as_deref()?))?),
            "editorIsOpen" => json!(entry.is_some() || webview.is_some()),
            "activeEditor" if entry.is_some() => json!("workbench.editors.files.textFileEditor"),
            "editorFocus" | "editorTextFocus" | "textInputFocus" => json!(*focus == ExtensionFocus::Editor && entry.is_some()),
            "editorHasSelection" => json!(selections?.iter().any(|range| !range.is_empty())),
            "editorHasMultipleSelections" => json!(selections?.len() > 1),

            "explorerResourceIsFolder" => json!(is_folder),
            "explorerResourceIsRoot" => json!(self.path.is_some() && self.path == self.state.workspace_root),
            "explorerViewletFocus" | "filesExplorerFocus" | "listFocus" => json!(*focus == ExtensionFocus::Explorer),
            // Con ella delante, las teclas son todas suyas.
            "terminalFocus" => json!(false),
            // Lo demás solo lo saben ellas.
            _ => return self.state.live_host()?.desk.context(key),
        };
        Some(value)
    }
}

impl EngineState {
    /// Lo que vale un ajuste ahora, sea de ValCode o de una extensión.
    fn setting(&self, key: &str) -> Option<Value> {
        let written = self.settings_files.layers().into_iter().rev().find_map(|layer| layer.get(key).cloned());
        let of_extension = || self.extension_settings.iter().find(|setting| setting.key == key).map(|setting| setting.default.clone());
        written.or_else(of_extension).or_else(|| self.settings.general.to_layer().get(key).cloned())
    }

    /// Solo cuentan las que se pueden ejecutar: las órdenes y las vistas son de su programa.
    pub(crate) fn use_menus(&mut self, extensions: &[InstalledExtensionInfo]) {
        let running = || extensions.iter().filter(|extension| extension.is_trusted && extension.program.is_some());
        self.extension_menus = running().map(|extension| extension.menus.clone()).collect();
        self.extension_views = running().map(|extension| extension.views.clone()).collect();
    }
}

fn call(command: String, arguments: Vec<Value>) -> ExtensionCallDto {
    ExtensionCallDto { command, arguments: Value::Array(arguments).to_string() }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Lo que las extensiones ponen en un menú de VS Code: `editor/context`, `explorer/context`,
    /// `editor/title`, `commandPalette`…
    pub fn extension_menu(&self, menu: String, place: ExtensionPlaceDto) -> Vec<ExtensionMenuItemDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if guard.extension_menus.is_empty() {
            return Vec::new();
        }
        let around = Surroundings::new(&guard, &place);
        let resource = around.resource().filter(|_| menu != menus::PALETTE);
        let arguments: Vec<Value> = match resource {
            _ if place.view.is_some() => place.item.iter().map(|item| json!({ "$item": [place.view, item] })).collect(),
            // El explorador da además la lista de lo seleccionado.
            Some(resource) if menu == "explorer/context" => vec![resource.clone(), json!([resource])],
            Some(resource) => vec![resource],
            None => Vec::new(),
        };
        let shown = menus::menu(&guard.extension_menus, &menu, &|key| around.lookup(key));
        let item = |item: menus::MenuItem| ExtensionMenuItemDto {
            call: call(item.command, arguments.clone()),
            title: item.title,
            icon: item.icon.map(ExtensionIconDto::from),
            group: item.group,
            submenu: item.submenu,
            shortcut: item.shortcut,
            is_enabled: item.is_enabled,
        };
        shown.into_iter().map(item).collect()
    }

    /// Los atajos de las extensiones en marcha: `ctrl+shift+a`, `ctrl+k v`. Con otras teclas no hace
    /// falta preguntar.
    pub fn extension_keys(&self) -> Vec<String> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if guard.live_host().is_some() { menus::keys(&guard.extension_menus) } else { Vec::new() }
    }

    /// Qué hacen unas teclas para las extensiones en marcha.
    pub fn extension_key(&self, keys: String, place: ExtensionPlaceDto) -> ExtensionKeyAnswer {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if guard.live_host().is_none() {
            return ExtensionKeyAnswer::Nothing;
        }
        let around = Surroundings::new(&guard, &place);
        match menus::press(&guard.extension_menus, &keys, &|key| around.lookup(key)) {
            KeyAnswer::Nothing => ExtensionKeyAnswer::Nothing,
            KeyAnswer::Waits => ExtensionKeyAnswer::Waits,
            KeyAnswer::Runs { command, arguments } => ExtensionKeyAnswer::Runs { call: call(command, arguments.into_iter().collect()) },
        }
    }
}
