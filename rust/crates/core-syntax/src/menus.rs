//! Las órdenes de una extensión, y los menús y atajos desde los que se llega a ellas.

use crate::manifest::{list_of, text_of};
use crate::when::{holds, Lookup};
use serde_json::Value;
use std::cmp::Ordering;
use std::collections::HashMap;
use std::path::PathBuf;

/// El menú que es la paleta de comandos.
pub const PALETTE: &str = "commandPalette";
/// Con más hijos que estos, un menú no se puede leer.
const MAX_DEPTH: usize = 3;

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ContributedCommand {
    pub id: String,
    pub title: String,
    pub category: Option<String>,
    pub icon: Option<CommandIcon>,
    enablement: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum CommandIcon {
    /// Uno de los de VS Code, por su nombre.
    Named(String),
    /// Uno propio, para temas claros y para oscuros.
    Files { light: PathBuf, dark: PathBuf },
}

/// Un sitio de un menú.
#[derive(Clone, Debug, PartialEq)]
struct Entry {
    menu: String,
    opens: Opens,
    group: String,
    order: f64,
    when: String,
}

#[derive(Clone, Debug, PartialEq)]
enum Opens {
    Command(String),
    /// Otro menú, por su nombre.
    Menu(String),
}

/// Un atajo, con las teclas escritas siempre igual: `ctrl+shift+a`, `ctrl+k v`.
#[derive(Clone, Debug, PartialEq)]
struct Keybinding {
    keys: String,
    command: String,
    arguments: Option<Value>,
    when: String,
}

/// Las órdenes, los menús y los atajos de una extensión.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct ContributedMenus {
    commands: Vec<ContributedCommand>,
    entries: Vec<Entry>,
    /// El nombre de cada submenú y cómo se llama a la vista.
    submenus: Vec<(String, String)>,
    keybindings: Vec<Keybinding>,
}

/// Una fila de un menú.
#[derive(Clone, Debug, PartialEq)]
pub struct MenuItem {
    pub command: String,
    pub title: String,
    pub icon: Option<CommandIcon>,
    /// Los de un mismo grupo van juntos.
    pub group: String,
    /// El submenú del que cuelga, si cuelga de alguno.
    pub submenu: Option<String>,
    /// Como se le enseña a una persona: `Ctrl+K V`.
    pub shortcut: String,
    pub is_enabled: bool,
}

/// Lo que pasa al pulsar unas teclas.
#[derive(Clone, Debug, PartialEq)]
pub enum KeyAnswer {
    Nothing,
    /// Son el principio de otras.
    Waits,
    Runs { command: String, arguments: Option<Value> },
}

/// El icono de una orden o de un sitio para vistas, si dice alguno que exista.
pub(crate) fn icon_of(entry: &Value, locate: &dyn Fn(&str) -> Option<PathBuf>) -> Option<CommandIcon> {
    match entry.get("icon")? {
        Value::String(icon) => match icon.strip_prefix("$(").and_then(|rest| rest.strip_suffix(')')) {
            Some(name) => Some(CommandIcon::Named(name.to_owned())),
            None => locate(icon).map(|file| CommandIcon::Files { light: file.clone(), dark: file }),
        },
        both => Some(CommandIcon::Files { light: locate(&text_of(both, "light")?)?, dark: locate(&text_of(both, "dark")?)? }),
    }
}

/// Las de un `contributes`; `locate` encuentra un archivo de la extensión.
pub fn contributed_menus(contributes: &Value, locate: &dyn Fn(&str) -> Option<PathBuf>) -> ContributedMenus {
    let command = |entry: &Value| {
        let title = text_of(entry, "title").or_else(|| text_of(entry.get("title")?, "value"))?;
        Some(ContributedCommand {
            id: text_of(entry, "command")?,
            title,
            category: text_of(entry, "category"),
            icon: icon_of(entry, locate),
            enablement: text_of(entry, "enablement").unwrap_or_default(),
        })
    };
    let menus = contributes.get("menus").and_then(Value::as_object);
    let entries = menus.into_iter().flatten().flat_map(|(menu, places)| {
        places.as_array().into_iter().flatten().filter_map(move |place| {
            let opens = text_of(place, "command").map(Opens::Command).or_else(|| text_of(place, "submenu").map(Opens::Menu))?;
            let group = text_of(place, "group").unwrap_or_default();
            let (group, order) = group.split_once('@').unwrap_or((&group, ""));
            let when = text_of(place, "when").unwrap_or_default();
            Some(Entry { menu: menu.clone(), opens, group: group.to_owned(), order: order.parse().unwrap_or_default(), when })
        })
    });
    let submenu = |entry: &Value| Some((text_of(entry, "id")?, text_of(entry, "label")?));
    let keybinding = |entry: &Value| {
        Some(Keybinding {
            keys: normal_keys(&text_of(entry, "linux").or_else(|| text_of(entry, "key"))?)?,
            // Con un guion delante quita un atajo, y las extensiones no pueden.
            command: text_of(entry, "command").filter(|command| !command.starts_with('-'))?,
            arguments: entry.get("args").cloned(),
            when: text_of(entry, "when").unwrap_or_default(),
        })
    };
    ContributedMenus {
        commands: list_of(contributes, "commands").iter().filter_map(command).collect(),
        entries: entries.collect(),
        submenus: list_of(contributes, "submenus").iter().filter_map(submenu).collect(),
        keybindings: list_of(contributes, "keybindings").iter().filter_map(keybinding).collect(),
    }
}

/// Un atajo con sus teclas en orden, o nada si no se puede atender: una tecla de escribir sin `ctrl`,
/// `alt` ni `meta` es del editor, que no puede esperar a que conteste una extensión.
fn normal_keys(keys: &str) -> Option<String> {
    let strokes: Vec<String> = keys.split_whitespace().map(normal_stroke).collect::<Option<_>>()?;
    let first = strokes.first()?;
    let is_function = first.rsplit('+').next()?.strip_prefix('f').is_some_and(|number| number.parse::<u8>().is_ok());
    let is_free = is_function || ["ctrl+", "alt+", "meta+"].iter().any(|modifier| first.contains(modifier));
    is_free.then(|| strokes.join(" "))
}

fn normal_stroke(stroke: &str) -> Option<String> {
    let stroke = stroke.to_lowercase();
    let (modifiers, key) = stroke.rsplit_once('+').unwrap_or(("", &stroke));
    let mut has = [false; 4];
    for modifier in modifiers.split('+').filter(|modifier| !modifier.is_empty()) {
        let index = match modifier {
            "ctrl" => 0,
            "shift" => 1,
            "alt" => 2,
            "meta" | "cmd" | "win" => 3,
            _ => return None,
        };
        has[index] = true;
    }
    // `[KeyA]` es la tecla que en un teclado estadounidense escribe una `a`.
    let physical = key.strip_prefix('[').and_then(|key| key.strip_suffix(']')).filter(|key| !key.is_empty());
    let key = match physical {
        Some(name) => name.strip_prefix("key").or_else(|| name.strip_prefix("digit")).unwrap_or(name),
        None => key,
    };
    let key = match key {
        "" => return None,
        "esc" => "escape",
        key => key,
    };
    let names = ["ctrl+", "shift+", "alt+", "meta+"];
    Some(names.iter().zip(has).filter(|(_, is_on)| *is_on).map(|(name, _)| *name).chain([key]).collect())
}

/// `ctrl+k v` como lo escribe VS Code: `Ctrl+K V`.
fn shown_keys(keys: &str) -> String {
    let capital = |key: &str| {
        let mut letters = key.chars();
        letters.next().map(|first| first.to_uppercase().chain(letters).collect::<String>()).unwrap_or_default()
    };
    let strokes = keys.split(' ').map(|stroke| stroke.split('+').map(capital).collect::<Vec<_>>().join("+"));
    strokes.collect::<Vec<_>>().join(" ")
}

/// Lo que las extensiones ponen en un menú, como lo ordena VS Code.
pub fn menu(extensions: &[ContributedMenus], name: &str, lookup: Lookup) -> Vec<MenuItem> {
    if name == PALETTE {
        return palette(extensions, lookup);
    }
    let mut items = Vec::new();
    collect(extensions, name, None, lookup, &mut items);
    items
}

fn collect(extensions: &[ContributedMenus], name: &str, submenu: Option<(&str, &str, usize)>, lookup: Lookup, items: &mut Vec<MenuItem>) {
    let depth = submenu.map_or(0, |(_, _, depth)| depth);
    let title = |extension: &ContributedMenus, entry: &Entry| match &entry.opens {
        Opens::Command(id) => extension.command(id).map(|command| command.title.clone()),
        Opens::Menu(id) => extension.submenu(id).map(str::to_owned),
    };
    let mut found: Vec<(&ContributedMenus, &Entry, String)> = extensions
        .iter()
        .flat_map(|extension| extension.entries.iter().map(move |entry| (extension, entry)))
        .filter(|(_, entry)| entry.menu == name && holds(&entry.when, lookup))
        .filter_map(|(extension, entry)| Some((extension, entry, title(extension, entry)?)))
        .collect();
    found.sort_by(|(_, a, title_a), (_, b, title_b)| {
        by_group(&a.group, &b.group).then(a.order.total_cmp(&b.order)).then_with(|| title_a.cmp(title_b))
    });
    for (extension, entry, title) in found {
        // Dentro de un submenú manda el sitio del submenú.
        let group = submenu.map_or(entry.group.as_str(), |(group, _, _)| group);
        match &entry.opens {
            Opens::Command(id) => {
                let Some(command) = extension.command(id) else { continue };
                let item = extension.item(command, title, lookup);
                items.push(MenuItem { group: group.to_owned(), submenu: submenu.map(|(_, label, _)| label.to_owned()), ..item });
            }
            Opens::Menu(id) if depth < MAX_DEPTH => {
                let label = submenu.map_or(title.as_str(), |(_, label, _)| label);
                collect(extensions, id, Some((group, label, depth + 1)), lookup, items);
            }
            Opens::Menu(_) => {}
        }
    }
}

/// `navigation` va delante; las demás, por su nombre, y las que no tienen, al final.
fn by_group(a: &str, b: &str) -> Ordering {
    let rank = |group: &str| match group {
        "navigation" => 0,
        "" => 2,
        _ => 1,
    };
    rank(a).cmp(&rank(b)).then_with(|| a.cmp(b))
}

/// Todas las órdenes, salvo las que piden no salir ahora.
fn palette(extensions: &[ContributedMenus], lookup: Lookup) -> Vec<MenuItem> {
    let mut items = Vec::new();
    for extension in extensions {
        let mut is_shown: HashMap<&str, bool> = HashMap::new();
        for entry in extension.entries.iter().filter(|entry| entry.menu == PALETTE) {
            if let Opens::Command(id) = &entry.opens {
                *is_shown.entry(id).or_default() |= holds(&entry.when, lookup);
            }
        }
        for command in extension.commands.iter().filter(|command| is_shown.get(command.id.as_str()) != Some(&false)) {
            let title = match &command.category {
                Some(category) => format!("{category}: {}", command.title),
                None => command.title.clone(),
            };
            let item = extension.item(command, title, lookup);
            // En la paleta, una orden que ahora no vale no sale.
            items.extend(item.is_enabled.then_some(item));
        }
    }
    items
}

/// Los atajos de todas, para saber qué teclas hay que mirar.
pub fn keys(extensions: &[ContributedMenus]) -> Vec<String> {
    extensions.iter().flat_map(|extension| &extension.keybindings).map(|binding| binding.keys.clone()).collect()
}

/// Qué hacen unas teclas. Si las quieren varias, la última, como en VS Code.
pub fn press(extensions: &[ContributedMenus], pressed: &str, lookup: Lookup) -> KeyAnswer {
    let is_start = |keys: &str| keys.strip_prefix(pressed).is_some_and(|rest| rest.starts_with(' '));
    let mut bindings = extensions.iter().flat_map(|extension| &extension.keybindings).rev();
    let found = bindings.find(|binding| (binding.keys == pressed || is_start(&binding.keys)) && holds(&binding.when, lookup));
    match found {
        None => KeyAnswer::Nothing,
        Some(binding) if binding.keys != pressed => KeyAnswer::Waits,
        Some(binding) => KeyAnswer::Runs { command: binding.command.clone(), arguments: binding.arguments.clone() },
    }
}

impl ContributedMenus {
    fn command(&self, id: &str) -> Option<&ContributedCommand> {
        self.commands.iter().find(|command| command.id == id)
    }

    fn submenu(&self, id: &str) -> Option<&str> {
        self.submenus.iter().find(|(name, _)| name == id).map(|(_, label)| label.as_str())
    }

    fn item(&self, command: &ContributedCommand, title: String, lookup: Lookup) -> MenuItem {
        let binding = self.keybindings.iter().find(|binding| binding.command == command.id);
        MenuItem {
            command: command.id.clone(),
            title,
            icon: command.icon.clone(),
            group: String::new(),
            submenu: None,
            shortcut: binding.map(|binding| shown_keys(&binding.keys)).unwrap_or_default(),
            is_enabled: holds(&command.enablement, lookup),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn contributed(contributes: Value) -> ContributedMenus {
        contributed_menus(&contributes, &|path| path.ends_with(".svg").then(|| PathBuf::from("/x").join(path)))
    }

    fn sample() -> [ContributedMenus; 2] {
        [
            contributed(json!({
                "commands": [
                    { "command": "a.run", "title": "Run", "category": "A", "icon": "$(play)" },
                    { "command": "a.stop", "title": "Stop", "icon": { "light": "l.svg", "dark": "d.svg" }, "enablement": "a.running" },
                    { "command": "a.hidden", "title": "Hidden" },
                    { "command": "a.bold", "title": "Bold", "icon": "b.svg" },
                    { "command": "a.untitled" }
                ],
                "submenus": [{ "id": "a.more", "label": "More" }, { "id": "a.loop", "label": "Loop" }],
                "menus": {
                    "commandPalette": [{ "command": "a.hidden", "when": "false" }, { "command": "a.run", "when": "isLinux" }],
                    "editor/context": [
                        { "command": "a.stop", "group": "z_end" },
                        { "submenu": "a.more", "group": "2_edit" },
                        { "command": "a.run", "group": "navigation@2", "when": "editorLangId == js" },
                        { "command": "a.bold", "group": "navigation@1" },
                        { "command": "a.missing", "group": "navigation" }
                    ],
                    "a.more": [{ "command": "a.bold", "group": "x" }, { "submenu": "a.loop" }],
                    "a.loop": [{ "submenu": "a.more" }]
                },
                "keybindings": [
                    { "command": "a.run", "key": "cmd+r", "linux": "Alt+Ctrl+N" },
                    { "command": "a.bold", "key": "ctrl+k shift+b", "when": "editorLangId == md" },
                    { "command": "a.stop", "key": "enter" },
                    { "command": "a.stop", "key": "shift+tab" },
                    { "command": "-a.stop", "key": "ctrl+t" },
                    { "command": "a.stop" }
                ]
            })),
            contributed(json!({
                "commands": { "command": "b.run", "title": "B" },
                "menus": { "editor/context": [{ "command": "b.run", "group": "navigation@1" }] },
                "keybindings": { "command": "b.run", "key": "ctrl+alt+[KeyN]", "when": "b.on", "args": { "x": 1 } }
            })),
        ]
    }

    fn with(on: &'static [(&'static str, &'static str)]) -> impl Fn(&str) -> Option<Value> {
        move |key| on.iter().find(|(name, _)| *name == key).map(|(_, value)| json!(value))
    }

    #[test]
    fn a_menu_is_sorted_filtered_and_brings_its_submenus() {
        let context = with(&[("editorLangId", "js")]);
        let shown = menu(&sample(), "editor/context", &context);
        let rows: Vec<_> = shown.iter().map(|item| (item.title.as_str(), item.group.as_str(), item.submenu.as_deref(), item.is_enabled)).collect();
        let expected = [
            ("B", "navigation", None, true),
            ("Bold", "navigation", None, true),
            ("Run", "navigation", None, true),
            ("Bold", "2_edit", Some("More"), true),
            ("Bold", "2_edit", Some("More"), true),
            ("Stop", "z_end", None, false),
        ];
        assert_eq!(rows, expected);
        assert_eq!(shown[2].icon, Some(CommandIcon::Named("play".into())));
        assert_eq!(shown[1].icon, Some(CommandIcon::Files { light: "/x/b.svg".into(), dark: "/x/b.svg".into() }));
        assert_eq!((shown[2].shortcut.as_str(), shown[1].shortcut.as_str()), ("Ctrl+Alt+N", "Ctrl+K Shift+B"));
        assert!(menu(&sample(), "explorer/context", &context).is_empty());
    }

    #[test]
    fn the_palette_has_every_command_that_makes_sense_now() {
        let titles = |context: Lookup| menu(&sample(), PALETTE, context).into_iter().map(|item| item.title).collect::<Vec<_>>();
        assert_eq!(titles(&with(&[("isLinux", "yes")])), ["A: Run", "Bold", "B"]);
        assert_eq!(titles(&with(&[("a.running", "yes")])), ["Stop", "Bold", "B"]);
    }

    #[test]
    fn keys_run_what_wants_them_last() {
        let all = sample();
        assert_eq!(keys(&all), ["ctrl+alt+n", "ctrl+k shift+b", "ctrl+alt+n"]);
        let run = |command: &str, arguments| KeyAnswer::Runs { command: command.into(), arguments };
        assert_eq!(press(&all, "ctrl+alt+n", &with(&[])), run("a.run", None));
        assert_eq!(press(&all, "ctrl+alt+n", &with(&[("b.on", "yes")])), run("b.run", Some(json!({ "x": 1 }))));
        assert_eq!(press(&all, "ctrl+k", &with(&[("editorLangId", "md")])), KeyAnswer::Waits);
        assert_eq!(press(&all, "ctrl+k", &with(&[])), KeyAnswer::Nothing);
        assert_eq!(press(&all, "ctrl+k shift+b", &with(&[("editorLangId", "md")])), run("a.bold", None));
        assert_eq!(press(&all, "ctrl+alt", &with(&[])), KeyAnswer::Nothing);
    }
}
