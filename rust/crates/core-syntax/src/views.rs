//! Las vistas que una extensión añade a la barra lateral, y el sitio donde va cada una.

use crate::manifest::{list_of, text_of};
use crate::menus::{icon_of, CommandIcon};
use crate::when::{holds, Lookup};
use core_l10n::t;
use serde_json::Value;
use std::path::PathBuf;

/// Los sitios de VS Code que ya tienen lo suyo; las vistas de una extensión van debajo.
const BUILT_IN: [&str; 3] = ["explorer", "scm", "debug"];
/// El de las pruebas, que solo está si alguna extensión lo usa.
const TESTING: &str = "test";

#[derive(Clone, Debug, PartialEq, Eq)]
struct Container {
    id: String,
    title: String,
    icon: Option<CommandIcon>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct View {
    id: String,
    name: String,
    container: String,
    when: String,
    starts_closed: bool,
}

/// Lo que se enseña en una vista mientras no tiene nada.
#[derive(Clone, Debug, PartialEq, Eq)]
struct Welcome {
    view: String,
    contents: String,
    when: String,
    enablement: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ContributedViews {
    containers: Vec<Container>,
    views: Vec<View>,
    welcomes: Vec<Welcome>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ShownView {
    pub id: String,
    pub name: String,
    pub starts_closed: bool,
}

/// Un sitio con las vistas que tocan ahora.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ShownContainer {
    pub id: String,
    /// Vacío en los que ya son de ValCode.
    pub title: String,
    pub icon: Option<CommandIcon>,
    pub views: Vec<ShownView>,
}

/// Una línea de la bienvenida de una vista.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WelcomeLine {
    pub parts: Vec<WelcomePart>,
    /// Un enlace solo en su línea es un botón.
    pub is_button: bool,
    pub is_enabled: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WelcomePart {
    pub text: String,
    /// A dónde lleva, si es un enlace: una página o una orden, `command:x.y`.
    pub link: Option<String>,
}

fn is_page(view: &Value) -> bool {
    view.get("type").and_then(Value::as_str) == Some("webview")
}

/// Si alguna de las `views` de un `contributes` es una página web.
pub(crate) fn has_pages(views: &Value) -> bool {
    views.as_object().into_iter().flat_map(|places| places.values()).filter_map(Value::as_array).flatten().any(is_page)
}

/// Las de un `contributes`; `locate` encuentra un archivo de la extensión.
pub fn contributed_views(contributes: &Value, locate: &dyn Fn(&str) -> Option<PathBuf>) -> ContributedViews {
    let places = contributes.get("viewsContainers").and_then(Value::as_object);
    // En VS Code van a la barra lateral, al panel de abajo o a la segunda barra, y se pueden mover de
    // uno a otro. Aquí van todas a la barra lateral.
    let containers = places.into_iter().flat_map(|places| places.values()).filter_map(Value::as_array).flatten();
    let container = |entry: &Value| Some(Container { id: text_of(entry, "id")?, title: text_of(entry, "title")?, icon: icon_of(entry, locate) });
    let groups = contributes.get("views").and_then(Value::as_object);
    let views = groups.into_iter().flatten().flat_map(|(container, views)| {
        // Las que son una página web todavía no se pueden enseñar.
        views.as_array().into_iter().flatten().filter(|view| !is_page(view)).filter_map(move |view| {
            Some(View {
                id: text_of(view, "id")?,
                name: text_of(view, "name")?,
                container: container.clone(),
                when: text_of(view, "when").unwrap_or_default(),
                // Las de los sitios de siempre empiezan plegadas, para no quitarles el suyo.
                starts_closed: BUILT_IN.contains(&container.as_str()) || matches!(text_of(view, "visibility").as_deref(), Some("collapsed" | "hidden")),
            })
        })
    });
    let welcome = |entry: &Value| {
        Some(Welcome {
            view: text_of(entry, "view")?,
            contents: text_of(entry, "contents")?,
            when: text_of(entry, "when").unwrap_or_default(),
            enablement: text_of(entry, "enablement").unwrap_or_default(),
        })
    };
    ContributedViews {
        containers: containers.filter_map(container).collect(),
        views: views.collect(),
        welcomes: list_of(contributes, "viewsWelcome").iter().filter_map(welcome).collect(),
    }
}

/// Los sitios que tienen alguna vista ahora: primero los de VS Code y después los de las extensiones.
pub fn containers(extensions: &[ContributedViews], lookup: Lookup) -> Vec<ShownContainer> {
    let own = BUILT_IN.map(|id| ShownContainer { id: id.to_owned(), title: String::new(), icon: None, views: Vec::new() });
    let testing = ShownContainer { id: TESTING.to_owned(), title: t!("Pruebas").into(), icon: Some(CommandIcon::Named("beaker".to_owned())), views: Vec::new() };
    let mut shown: Vec<ShownContainer> = own.into_iter().chain([testing]).collect();
    for Container { id, title, icon } in extensions.iter().flat_map(|extension| &extension.containers) {
        if !shown.iter().any(|container| container.id == *id) {
            shown.push(ShownContainer { id: id.clone(), title: title.clone(), icon: icon.clone(), views: Vec::new() });
        }
    }
    for view in extensions.iter().flat_map(|extension| &extension.views).filter(|view| holds(&view.when, lookup)) {
        // Como en VS Code, la de un sitio que no existe acaba en el explorador.
        let place = shown.iter().position(|container| container.id == view.container).unwrap_or(0);
        if !shown[place].views.iter().any(|known| known.id == view.id) {
            shown[place].views.push(ShownView { id: view.id.clone(), name: view.name.clone(), starts_closed: view.starts_closed });
        }
    }
    shown.retain(|container| !container.views.is_empty());
    shown
}

/// La bienvenida de una vista, línea a línea.
pub fn welcome(extensions: &[ContributedViews], view: &str, lookup: Lookup) -> Vec<WelcomeLine> {
    let welcomes = extensions.iter().flat_map(|extension| &extension.welcomes);
    let shown = welcomes.filter(|welcome| welcome.view == view && holds(&welcome.when, lookup));
    let lines = shown.flat_map(|welcome| {
        let is_enabled = holds(&welcome.enablement, lookup);
        welcome.contents.lines().map(str::trim).filter(|line| !line.is_empty()).map(move |line| {
            let parts = linked(line);
            let is_button = matches!(parts.as_slice(), [WelcomePart { link: Some(_), .. }]);
            WelcomeLine { parts, is_button, is_enabled }
        })
    });
    lines.collect()
}

/// Separa los enlaces, escritos como en Markdown, del texto que los rodea.
fn linked(line: &str) -> Vec<WelcomePart> {
    let mut parts: Vec<WelcomePart> = Vec::new();
    let plain = |parts: &mut Vec<WelcomePart>, text: &str| match parts.last_mut() {
        _ if text.is_empty() => {}
        Some(WelcomePart { text: before, link: None }) => before.push_str(text),
        _ => parts.push(WelcomePart { text: text.to_owned(), link: None }),
    };
    let mut rest = line;
    while let Some(start) = rest.find('[') {
        let (before, tail) = rest.split_at(start);
        plain(&mut parts, before);
        match link_at(tail) {
            Some((text, link, end)) => {
                parts.push(WelcomePart { text: text.to_owned(), link: Some(link.to_owned()) });
                rest = &tail[end..];
            }
            None => {
                plain(&mut parts, "[");
                rest = &tail[1..];
            }
        }
    }
    plain(&mut parts, rest);
    parts
}

/// El enlace con el que empieza `text`, y dónde acaba.
fn link_at(text: &str) -> Option<(&str, &str, usize)> {
    let middle = text.find("](")?;
    let end = middle + text[middle..].find(')')?;
    // Detrás puede llevar un título, que no se enseña.
    let link = text[middle + 2..end].split_whitespace().next()?;
    let is_known = ["command:", "https://", "http://"].iter().any(|scheme| link.starts_with(scheme));
    let label = &text[1..middle];
    (is_known && !label.is_empty() && !label.contains(']')).then_some((label, link, end + 1))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn garden() -> ContributedViews {
        contributed_views(&serde_json::from_str::<Value>(include_str!("../../../../exthost/test/garden/package.json")).unwrap()["contributes"], &|path| {
            Some(PathBuf::from("/ext").join(path))
        })
    }

    fn places(extensions: &[ContributedViews], lookup: Lookup) -> Vec<(String, Vec<String>)> {
        containers(extensions, lookup).into_iter().map(|place| (place.id, place.views.into_iter().map(|view| view.id).collect())).collect()
    }

    #[test]
    fn views_go_where_they_ask_if_there_is_something_to_show() {
        let garden = garden();
        let other = contributed_views(
            &json!({ "views": { "garden": [{ "id": "other.seeds", "name": "Seeds" }], "nowhere": [{ "id": "other.lost", "name": "Lost" }], "test": [{ "id": "other.tests", "name": "Tests" }] } }),
            &|_| None,
        );
        let all = [garden.clone(), other];
        let expected = [("explorer", vec!["garden.weeds", "other.lost"]), ("test", vec!["other.tests"]), ("garden", vec!["garden.beds", "other.seeds"])];
        assert_eq!(places(&all, &|_| None), expected.map(|(id, views)| (id.to_owned(), views.into_iter().map(str::to_owned).collect())));

        let shown = containers(&[garden], &|key| (key == "garden.hasTools").then(|| json!(true)));
        let icon = CommandIcon::Files { light: "/ext/icon.svg".into(), dark: "/ext/icon.svg".into() };
        assert_eq!((shown[1].title.as_str(), shown[1].icon.as_ref()), ("Garden", Some(&icon)));
        assert_eq!(shown[1].views.iter().map(|view| (view.name.as_str(), view.starts_closed)).collect::<Vec<_>>(), [("Beds", false), ("Tools", true)]);
        assert!(shown[0].views[0].starts_closed);
    }

    #[test]
    fn a_link_alone_in_its_line_is_a_button() {
        let lines = welcome(&[garden()], "garden.weeds", &|_| None);
        let shown: Vec<Vec<(&str, Option<&str>)>> = lines.iter().map(|line| line.parts.iter().map(|part| (part.text.as_str(), part.link.as_deref())).collect()).collect();
        assert_eq!(
            shown,
            [
                vec![("No weeds.", None)],
                vec![("Dig", Some("command:garden.dig?%5B1%5D"))],
                vec![("Read ", None), ("more", Some("https://example.com")), (" or ", None), ("sow", Some("command:garden.sow")), (".", None)],
            ]
        );
        assert_eq!(lines.iter().map(|line| line.is_button).collect::<Vec<_>>(), [false, true, false]);
        assert_eq!(linked("a [b] [c](javascript:x) [d"), [WelcomePart { text: "a [b] [c](javascript:x) [d".into(), link: None }]);
    }
}
