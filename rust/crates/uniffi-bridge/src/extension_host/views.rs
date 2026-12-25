//! Las vistas de las extensiones: un árbol o una página web. Qué hay desplegado en un árbol lo sabe el
//! anfitrión, que es quien tiene los elementos; aquí se guardan las filas que salen de ello y se decide
//! qué vistas tocan ahora.

use std::collections::HashMap;

use core_lsp::file_uri_to_path;
use core_syntax::menus::CommandIcon;
use core_syntax::views;
use serde_json::{json, Value};

use super::decorations::Colors;
use super::desk::{is_on, text_of};
use super::menus::{ExtensionFocus, ExtensionIconDto, ExtensionPlaceDto, Surroundings};
use super::webviews::MAX_ICON_BYTES;
use super::ExtensionCallDto;
use crate::ValCodeEngine;

/// Una fila, tal como la manda el anfitrión.
struct Row {
    shown: ExtensionRowDto,
    /// El nombre del color de su icono, si pide uno.
    color: Option<String>,
}

#[derive(Default)]
struct View {
    title: Option<String>,
    description: String,
    message: String,
    badge: (u32, String),
    collapses: bool,
    /// La que la dibuja, si es una página web.
    page: Option<u64>,
    /// Nada hasta que llegan por primera vez.
    rows: Option<Vec<Row>>,
    /// Cambia con cada tanda de filas, y no se repite aunque la vista se cierre y vuelva.
    revision: u64,
}

#[derive(Default)]
pub(super) struct Views {
    trees: HashMap<String, View>,
    changes: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionRowIcon {
    /// Uno de los de VS Code, quizá con un color propio.
    Named { name: String, color: Option<u32> },
    /// Archivos que solo están en Termux: lo que hay en ellos lo da [`ValCodeEngine::extension_image`].
    Files { light: String, dark: String },
    /// El que dé el tema de iconos a un archivo o carpeta que se llama así.
    OfFile { name: String, is_folder: bool },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionRowDto {
    /// Por el que se habla de ella con la extensión.
    pub handle: String,
    pub depth: u32,
    pub label: String,
    /// Lo que se resalta del nombre: principio y final de cada trozo, seguidos.
    pub highlights: Vec<u32>,
    pub description: String,
    pub icon: Option<ExtensionRowIcon>,
    /// El archivo del que habla, si habla de uno.
    pub path: Option<String>,
    /// Si está desplegada; nada en las que no se despliegan.
    pub is_open: Option<bool>,
    /// Hace algo al pulsarla.
    pub runs: bool,
    /// De qué tipo es, para saber qué órdenes le tocan.
    pub context: String,
    pub is_checked: Option<bool>,
    /// Cómo leerla en voz alta, si no basta con su nombre.
    pub spoken: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionTreeDto {
    pub revision: u64,
    pub rows: Vec<ExtensionRowDto>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionViewDto {
    pub id: String,
    pub name: String,
    pub description: String,
    /// Encima de sus filas.
    pub message: String,
    /// Un número junto a su icono; 0 si no lleva.
    pub badge: u32,
    pub badge_tooltip: String,
    pub starts_closed: bool,
    /// Tiene un botón para plegarlo todo.
    pub collapses: bool,
    /// Ya se sabe si tiene algo dentro.
    pub is_loaded: bool,
    /// La que la dibuja, si es una página web y ya se ha visto.
    pub page: Option<u64>,
}

/// Un sitio de la barra lateral con las vistas que tocan ahora. Los de VS Code (`explorer`, `scm`,
/// `debug`) van sin título.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionContainerDto {
    pub id: String,
    pub title: String,
    pub icon: Option<ExtensionIconDto>,
    pub views: Vec<ExtensionViewDto>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionWelcomePartDto {
    pub text: String,
    /// La página a la que lleva, o la orden que ejecuta, si es un enlace.
    pub link: Option<String>,
    pub call: Option<ExtensionCallDto>,
}

/// Una línea de lo que enseña una vista sin nada dentro.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionWelcomeLineDto {
    pub parts: Vec<ExtensionWelcomePartDto>,
    pub is_button: bool,
    pub is_enabled: bool,
}

/// Lo que hace la persona en una vista.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum ExtensionViewEvent {
    Shown { is_visible: bool },
    Folded { handle: String, is_open: bool },
    AllFolded,
    Selected { handles: Vec<String> },
    Checked { handle: String, is_on: bool },
}

fn row_of(row: &Value) -> Row {
    let text = |key: &str| text_of(row, key);
    let icon = &row["icon"];
    let of_file = |is_folder| Some(ExtensionRowIcon::OfFile { name: text_of(icon, "of"), is_folder });
    let named = || Some(ExtensionRowIcon::Named { name: icon["name"].as_str()?.to_owned(), color: None });
    let files = || Some(ExtensionRowIcon::Files { light: icon["light"].as_str()?.to_owned(), dark: icon["dark"].as_str()?.to_owned() });
    let numbers = |key: &str| row[key].as_array().into_iter().flatten().filter_map(Value::as_u64).map(|number| number as u32).collect();
    let shown = ExtensionRowDto {
        handle: text("handle"),
        depth: row["depth"].as_u64().unwrap_or_default() as u32,
        label: text("label"),
        highlights: numbers("highlights"),
        description: text("description"),
        icon: match icon["kind"].as_str() {
            Some(kind) => of_file(kind == "folder"),
            None => named().or_else(files),
        },
        path: row["uri"].as_str().filter(|uri| uri.starts_with("file:")).map(file_uri_to_path),
        is_open: row["isOpen"].as_bool(),
        runs: is_on(row, "runs"),
        context: text("context"),
        is_checked: row["check"].as_bool(),
        spoken: text("spoken"),
    };
    Row { shown, color: icon["color"].as_str().map(str::to_owned) }
}

impl Views {
    /// Se queda con lo que dice la extensión. Devuelve si no hay nada más que hacer con ello.
    pub(super) fn follow(&mut self, params: &Value) -> bool {
        let id = text_of(params, "id");
        if params.get("reveal").is_some() {
            return false;
        }
        if is_on(params, "close") {
            self.trees.remove(&id);
            return true;
        }
        if let Some(create) = params.get("create") {
            self.trees.insert(id.clone(), View { collapses: is_on(create, "collapses"), page: create["page"].as_u64(), ..Default::default() });
        }
        let Some(tree) = self.trees.get_mut(&id) else { return true };
        if let Some(title) = params.get("title") {
            tree.title = title.as_str().map(str::to_owned);
        }
        if params.get("description").is_some() {
            tree.description = text_of(params, "description");
        }
        if params.get("message").is_some() {
            tree.message = text_of(params, "message");
        }
        if let Some(badge) = params.get("badge") {
            tree.badge = (badge["value"].as_u64().unwrap_or_default() as u32, text_of(badge, "tooltip"));
        }
        if let Some(rows) = params.get("rows").and_then(Value::as_array) {
            self.changes += 1;
            tree.revision = self.changes;
            tree.rows = Some(rows.iter().map(row_of).collect());
        }
        true
    }

    pub(super) fn context_of(&self, view: &str, handle: &str) -> Option<String> {
        let rows = self.trees.get(view)?.rows.as_ref()?;
        rows.iter().find(|row| row.shown.handle == handle).map(|row| row.shown.context.clone())
    }

    fn describe(&self, view: views::ShownView) -> ExtensionViewDto {
        let unknown = View::default();
        let tree = self.trees.get(&view.id).unwrap_or(&unknown);
        ExtensionViewDto {
            name: tree.title.clone().unwrap_or(view.name),
            id: view.id,
            description: tree.description.clone(),
            message: tree.message.clone(),
            badge: tree.badge.0,
            badge_tooltip: tree.badge.1.clone(),
            starts_closed: view.starts_closed,
            collapses: tree.collapses,
            is_loaded: tree.rows.is_some(),
            page: tree.page,
        }
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Los sitios de la barra lateral donde las extensiones tienen vistas, estén o no en marcha.
    pub fn extension_views(&self) -> Vec<ExtensionContainerDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if guard.extension_views.is_empty() {
            return Vec::new();
        }
        let nowhere = ExtensionPlaceDto { focus: ExtensionFocus::Elsewhere, doc_id: guard.focused_doc, path: None, is_folder: false, webview: None, view: None, item: None };
        let around = Surroundings::new(&guard, &nowhere);
        let shown = views::containers(&guard.extension_views, &|key| around.lookup(key));
        let host = guard.live_host();
        let describe = |view| match host {
            Some(host) => host.desk.on_views(|views| views.describe(view)),
            None => Views::default().describe(view),
        };
        let container = |place: views::ShownContainer| ExtensionContainerDto {
            id: place.id,
            title: place.title,
            icon: place.icon.map(ExtensionIconDto::from),
            views: place.views.into_iter().map(describe).collect(),
        };
        shown.into_iter().map(container).collect()
    }

    /// Las filas de una vista, o nada si siguen siendo las de la revisión `known`.
    pub fn extension_tree(&self, view: String, known: Option<u64>) -> Option<ExtensionTreeDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let colors = Colors { theme: &guard.active_theme, contributed: &guard.extension_colors };
        guard.live_host()?.desk.on_views(|views| {
            let tree = views.trees.get(&view).filter(|tree| known != Some(tree.revision))?;
            let rows = tree.rows.as_ref()?.iter().map(|row| {
                let mut shown = row.shown.clone();
                if let Some(ExtensionRowIcon::Named { color, .. }) = &mut shown.icon {
                    *color = row.color.as_deref().and_then(|name| colors.find(name));
                }
                shown
            });
            Some(ExtensionTreeDto { revision: tree.revision, rows: rows.collect() })
        })
    }

    /// Lo que enseña una vista sin nada dentro.
    pub fn extension_welcome(&self, view: String) -> Vec<ExtensionWelcomeLineDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let place = ExtensionPlaceDto { focus: ExtensionFocus::Elsewhere, doc_id: guard.focused_doc, path: None, is_folder: false, webview: None, view: Some(view.clone()), item: None };
        let around = Surroundings::new(&guard, &place);
        let line = |line: views::WelcomeLine| ExtensionWelcomeLineDto {
            parts: line.parts.into_iter().map(|part| {
                let call = part.link.as_deref().and_then(ExtensionCallDto::of_link);
                ExtensionWelcomePartDto { text: part.text, link: part.link.filter(|_| call.is_none()), call }
            }).collect(),
            is_button: line.is_button,
            is_enabled: line.is_enabled,
        };
        views::welcome(&guard.extension_views, &view, &|key| around.lookup(key)).into_iter().map(line).collect()
    }

    /// Cuenta lo que pasa en una vista. No espera a que cambie nada.
    pub fn extension_view_event(&self, view: String, event: ExtensionViewEvent) {
        let event = match event {
            ExtensionViewEvent::Shown { is_visible } => json!({ "id": view, "visible": is_visible }),
            ExtensionViewEvent::Folded { handle, is_open: true } => json!({ "id": view, "open": handle }),
            ExtensionViewEvent::Folded { handle, .. } => json!({ "id": view, "close": handle }),
            ExtensionViewEvent::AllFolded => json!({ "id": view, "collapseAll": true }),
            ExtensionViewEvent::Selected { handles } => json!({ "id": view, "selected": handles }),
            ExtensionViewEvent::Checked { handle, is_on } => json!({ "id": view, "check": { "handle": handle, "isOn": is_on } }),
        };
        self.tell_host("valcode/viewEvent", event);
    }

    /// Lo que hay en el archivo de un icono, que solo está en Termux. Puede tardar.
    pub fn extension_image(&self, path: String) -> Option<Vec<u8>> {
        self.read_in_termux(&path, MAX_ICON_BYTES)
    }
}

impl From<CommandIcon> for ExtensionIconDto {
    fn from(icon: CommandIcon) -> Self {
        match icon {
            CommandIcon::Named(name) => Self::Named { name },
            CommandIcon::Files { light, dark } => Self::Files { light: light.to_string_lossy().into_owned(), dark: dark.to_string_lossy().into_owned() },
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_view_keeps_the_last_it_was_told() {
        let mut views = Views::default();
        let shown = || views::ShownView { id: "a".into(), name: "A".into(), starts_closed: false };
        assert!(views.follow(&json!({ "id": "a", "rows": [] })) && !views.describe(shown()).is_loaded);
        assert!(views.follow(&json!({ "id": "a", "create": { "collapses": true } })));
        views.follow(&json!({ "id": "a", "title": "B" }));
        views.follow(&json!({ "id": "a", "badge": { "value": 3, "tooltip": "tres" } }));
        views.follow(&json!({ "id": "a", "message": "hola" }));
        views.follow(&json!({ "id": "a", "message": null }));
        let view = views.describe(shown());
        assert_eq!((view.name.as_str(), view.message.as_str(), view.badge, view.collapses, view.is_loaded), ("B", "", 3, true, false));

        views.follow(&json!({ "id": "a", "rows": [
            { "handle": "0/x", "depth": 0, "label": "x", "icon": { "kind": "folder", "of": "src" }, "uri": "file:///w/a%20b", "isOpen": false, "context": "bed" },
            { "handle": "0/y", "depth": 1, "label": "y", "icon": { "name": "heart", "color": "charts.red" }, "uri": "untitled:y", "check": true, "highlights": [0, 1] }
        ] }));
        let first = views.trees["a"].revision;
        let rows = views.trees["a"].rows.as_ref().unwrap();
        assert_eq!((rows[0].shown.path.as_deref(), rows[0].shown.is_open, rows[0].shown.is_checked), (Some("/w/a b"), Some(false), None));
        assert_eq!(rows[0].shown.icon, Some(ExtensionRowIcon::OfFile { name: "src".into(), is_folder: true }));
        assert_eq!((rows[1].shown.path.as_deref(), rows[1].shown.is_open, rows[1].color.as_deref()), (None, None, Some("charts.red")));
        assert_eq!(views.context_of("a", "0/x").as_deref(), Some("bed"));

        // Traerla a la vista es cosa de la interfaz.
        assert!(!views.follow(&json!({ "id": "a", "reveal": { "handle": "0/x" } })));
        views.follow(&json!({ "id": "a", "close": true }));
        assert_eq!(views.describe(shown()).name, "A");
        views.follow(&json!({ "id": "a", "create": {} }));
        views.follow(&json!({ "id": "a", "rows": [] }));
        assert!(views.trees["a"].revision > first);
        views.follow(&json!({ "id": "a", "create": { "page": 7 } }));
        assert_eq!((views.describe(shown()).page, views.describe(shown()).is_loaded), (Some(7), false));
    }
}
