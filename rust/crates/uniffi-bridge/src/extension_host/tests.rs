//! Con un anfitrión de verdad: `cargo test -p uniffi-bridge -- --include-ignored extension_host`.

use std::io::Write;
use std::sync::Arc;
use std::time::{Duration, Instant};

use super::errands::{ExtensionAnswer, ExtensionErrand};
use super::menus::{ExtensionFocus, ExtensionIconDto, ExtensionKeyAnswer, ExtensionPlaceDto};
use super::views::{ExtensionRowIcon, ExtensionViewEvent};
use super::*;
use crate::code_help::tests::engine_with_agent;
use crate::suggest::SuggestTrigger;
use crate::EditorAction;

struct Play {
    engine: Arc<ValCodeEngine>,
    folder: tempfile::TempDir,
}

impl Play {
    fn new() -> Self {
        let engine = engine_with_agent();
        let folder = tempfile::tempdir().unwrap();
        // Nada de esto puede acabar en la carpeta personal de quien ejecuta las pruebas.
        engine.state.lock().unwrap().agent_env.as_mut().unwrap().home = folder.path().join("home").to_string_lossy().into_owned();
        std::fs::create_dir(folder.path().join("home")).unwrap();
        Self { engine, folder }
    }

    fn path(&self, name: &str) -> String {
        self.folder.path().join(name).to_string_lossy().into_owned()
    }

    fn installs(&self, sample: &str) -> InstalledExtensionDto {
        let source = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../exthost/test").join(sample);
        let package = self.path(&format!("{sample}.vsix"));
        let mut writer = zip::ZipWriter::new(std::fs::File::create(&package).unwrap());
        for file in std::fs::read_dir(source).unwrap() {
            let file = file.unwrap();
            writer.start_file(format!("extension/{}", file.file_name().to_string_lossy()), zip::write::SimpleFileOptions::default()).unwrap();
            writer.write_all(&std::fs::read(file.path()).unwrap()).unwrap();
        }
        writer.finish().unwrap();
        self.engine.import_vsix_file(package, self.path("storage")).unwrap()
    }

    fn starts(&self) -> ExtensionHostState {
        self.engine.extensions_start(self.path("storage"), Some(self.folder.path().to_string_lossy().into_owned()))
    }

    fn opens(&self, name: &str, text: &str) -> u64 {
        std::fs::write(self.path(name), text).unwrap();
        let doc = self.engine.termux_open_file(self.path(name)).unwrap().doc_id;
        self.engine.extensions_watch(vec![doc], Some(doc));
        doc
    }

    fn text(&self, doc: u64) -> String {
        self.engine.state.lock().unwrap().docs[&doc].doc.full_text()
    }

    /// Espera a que las extensiones hagan algo, atendiendo lo que pidan.
    fn waits<T>(&self, mut look: impl FnMut(&[ExtensionErrand]) -> Option<T>) -> T {
        let start = Instant::now();
        let mut seen = 0;
        while start.elapsed() < Duration::from_secs(20) {
            if let Some(found) = look(&self.engine.extensions_take()) {
                return found;
            }
            seen = self.engine.extensions_wait(seen, 200);
        }
        panic!("no llegó lo que se esperaba; todo está así: {:?}", self.engine.extensions_board());
    }
}

#[test]
#[ignore = "necesita node en el PATH"]
fn an_untrusted_program_never_runs() {
    let play = Play::new();
    let installed = play.installs("sample");
    assert!(installed.has_program && !installed.is_trusted);
    assert_eq!(play.starts(), ExtensionHostState::Unneeded);
    assert!(!play.engine.extensions_board().is_running && !Path::new(&play.path("home/.valcode")).exists());

    let installed = play.engine.trust_extension(play.path("storage"), installed.slug, true).unwrap();
    assert!(installed[0].is_trusted);
    assert_eq!(play.starts(), ExtensionHostState::Running);
    let doc = play.opens("a.txt", "x\n");
    play.waits(|_| play.engine.extensions_board().extensions.first().is_some_and(|extension| extension.is_active).then_some(()));

    // Al dejar de confiar en ella se para, y lo suyo desaparece también de Termux al quitarla.
    play.engine.trust_extension(play.path("storage"), "test.sample".into(), false).unwrap();
    assert_eq!(play.starts(), ExtensionHostState::Unneeded);
    assert_eq!(play.engine.extensions_board(), ExtensionBoardDto::default());
    assert!(play.engine.lsp_hover(doc, 0, 0).is_err());
    assert!(Path::new(&play.path("home/.valcode/extensions/test.sample")).exists());
    play.engine.uninstall_extension(play.path("storage"), "test.sample".into()).unwrap();
    play.starts();
    assert!(!Path::new(&play.path("home/.valcode/extensions/test.sample")).exists());
}

#[test]
#[ignore = "necesita node en el PATH"]
fn an_extension_helps_with_a_document() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    play.engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let doc = play.opens("a.txt", "one TODO two\n");
    assert_eq!(play.starts(), ExtensionHostState::Running);
    let engine = &play.engine;

    let found = play.waits(|_| engine.lsp_get_diagnostics().pop());
    assert_eq!((found.message.as_str(), found.start_col_utf16, found.end_col_utf16, found.severity), ("left to do", 4, 8, 2));
    let board = play.waits(|_| Some(engine.extensions_board()).filter(|board| !board.status.is_empty()));
    assert_eq!((board.status[0].text.as_str(), board.status[0].is_right), ("$(check) sample", true));
    assert_eq!(board.extensions[0].missing, ["window.registerCustomEditorProvider"]);
    play.waits(|_| engine.state.lock().unwrap().live_host().unwrap().offers(&play.path("a.txt"), "hover").then_some(()));

    assert_eq!(engine.lsp_hover(doc, 0, 1).unwrap().unwrap().markdown, "one");
    engine.suggest(doc, SuggestTrigger::Invoked).unwrap();
    let shown = engine.suggest_from_server(doc).unwrap();
    let hello = shown.items.iter().position(|item| item.label == "hello").unwrap();
    assert!(shown.items.iter().any(|item| item.label == "line 0"));
    engine.accept_suggestion(doc, hello as u32, false, 1);
    assert!(play.text(doc).starts_with("hello you"), "{}", play.text(doc));
    assert_eq!(engine.take_suggestion_call(doc).map(|call| call.command.is_empty()), Some(false));
    assert_eq!(engine.take_suggestion_call(doc), None);

    assert_eq!(engine.lsp_format_document(doc).unwrap(), 1);
    assert!(play.text(doc).starts_with("    hello you"));
    // Lo que se escribe llega solo: ya no queda nada por hacer.
    engine.apply_action(doc, EditorAction::SelectAll).unwrap();
    engine.apply_action(doc, EditorAction::InsertText { text: "nada".into(), timestamp_ms: 2 }).unwrap();
    engine.extensions_watch(vec![doc], Some(doc));
    play.waits(|_| engine.lsp_get_diagnostics().is_empty().then_some(()));
}

#[test]
#[ignore = "necesita node en el PATH"]
fn an_extension_finds_colors_that_nobody_else_would() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    play.engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let doc = play.opens("a.txt", "rojo #fff\n");
    let engine = &play.engine;
    let line = || crate::tests::frame_with_wrap(engine, doc, 0, 0).lines[0].text.clone();
    // Mientras no hay quien sepa, los de siempre.
    assert!(engine.fetch_colors(doc) && engine.show_colors(doc));
    assert_eq!(line(), "rojo   #fff");
    assert_eq!(play.starts(), ExtensionHostState::Running);
    play.waits(|_| {
        if crate::tests::frame_with_wrap(engine, doc, 0, 0).needs_colors && engine.fetch_colors(doc) {
            engine.show_colors(doc);
        }
        (line() == "  rojo #fff").then_some(())
    });
    // Quien lo encontró dice cómo se escribe el nuevo.
    let red = engine.color_at(doc, 0, 0, 0).unwrap().color;
    let forms = engine.color_forms(doc, red.clone(), 0xFF00_00FF).unwrap().forms;
    assert_eq!(forms.iter().map(|form| (form.label.as_str(), form.text.as_str())).collect::<Vec<_>>(), [("por su nombre", "cielo")]);
    assert!(engine.write_color(doc, red, forms[0].text.clone(), 0xFF00_00FF).is_some());
    assert_eq!(line(), "  cielo #fff");
}

#[test]
#[ignore = "necesita node"]
fn an_extension_writes_inside_the_code() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    play.engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let doc = play.opens("a.txt", "TODO a\nb\n");
    assert_eq!(play.starts(), ExtensionHostState::Running);
    let engine = &play.engine;
    let shows = |wanted: &str| {
        play.waits(|_| {
            if crate::tests::frame_with_wrap(engine, doc, 0, 0).needs_inlay_hints && engine.fetch_inlay_hints(doc, 0, 9) {
                engine.show_inlay_hints(doc);
            }
            (crate::tests::frame_with_wrap(engine, doc, 0, 0).lines.iter().any(|line| line.text == wanted)).then_some(())
        });
    };
    shows("TODO: left a");
    engine.extension_run(ExtensionCallDto { command: "sample.done".into(), arguments: "[]".into() }).unwrap();
    shows("TODO: done a");
}

#[test]
#[ignore = "necesita node en el PATH"]
fn an_extension_tells_where_a_name_is() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    play.engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let doc = play.opens("a.txt", "TODO a\nb TODO xTODO a\n");
    assert_eq!(play.starts(), ExtensionHostState::Running);
    let engine = &play.engine;
    let is_offered = || {
        let guard = engine.state.lock().unwrap();
        guard.extensions_offer(&guard.docs[&doc], "documentHighlight")
    };
    play.waits(|_| is_offered().then_some(()));
    let rows_at = |line: u32, visual_col: u32| {
        engine.apply_action(doc, EditorAction::ClickAt { line, visual_col, extend: false, add_cursor: false, click_count: 1 }).unwrap();
        assert!(engine.fetch_occurrences(doc) && engine.show_occurrences(doc));
        let frame = crate::tests::frame_with_wrap(engine, doc, 0, 0);
        frame.highlights.iter().map(|it| (it.rect.row, it.rect.start_cell, it.background_argb)).collect::<Vec<_>>()
    };
    let (text, write) = (0xB857_5757, 0xB800_4972);
    // Lo que cuenta la extensión no es la palabra entera: también vale «xTODO».
    assert_eq!(rows_at(0, 1), [(1, 2, text), (1, 8, text), (0, 0, write)]);
    // Donde no sabe nada, la misma palabra.
    assert_eq!(rows_at(0, 5), [(0, 5, text), (1, 13, text)]);
}

#[test]
#[ignore = "necesita node en el PATH"]
fn an_extension_writes_above_a_line() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    play.engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let doc = play.opens("a.txt", "one\n\tTODO a\nTODO b\n");
    assert_eq!(play.starts(), ExtensionHostState::Running);
    let engine = &play.engine;
    // La primera respuesta llega tarde: el texto ya es otro, y hay que volver a preguntar.
    play.waits(|_| engine.fetch_code_lenses(doc, 0, 50).then_some(()));
    engine.apply_action(doc, EditorAction::InsertText { text: "x".into(), timestamp_ms: 1 }).unwrap();
    assert!(!engine.show_code_lenses(doc));
    let shown = || crate::code_lens::tests::settled(engine, doc);
    let of_line = |line: u32| shown().into_iter().find(|row| row.line == line).unwrap();
    assert_eq!(shown().len(), 2);
    let row = of_line(1);
    assert_eq!((row.cell, row.items.iter().map(|item| item.title.as_str()).collect::<Vec<_>>()), (4, vec!["$(check) Done", "2 tasks"]));
    let run = |item: &crate::conflicts::LensItemDto| {
        let crate::conflicts::LensActionDto::Run { lens } = item.action else { panic!("{item:?}") };
        let Some(crate::code_lens::LensOutcomeDto::Extension { call }) = engine.run_code_lens(doc, lens).unwrap() else { panic!("{item:?}") };
        engine.extension_run(call).unwrap();
    };
    run(&row.items[1]);
    let places = play.waits(|errands| {
        errands.iter().find_map(|errand| if let ExtensionErrand::ShowPlaces { places } = errand { Some(places.clone()) } else { None })
    });
    assert_eq!(places.iter().map(|at| (at.line, at.preview.as_str())).collect::<Vec<_>>(), [(1, "\tTODO a"), (2, "TODO b")]);
    run(&row.items[0]);
    play.waits(|_| (of_line(1).items[0].title == "Undo").then_some(()));
    engine.extensions_stop();
    assert!(shown().is_empty());
}

#[test]
#[ignore = "necesita node en el PATH"]
fn a_command_can_ask_and_change_the_text() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    play.engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let doc = play.opens("a.txt", "año nuevo\n");
    play.starts();
    let run = |command: &str| {
        let (engine, command) = (Arc::clone(&play.engine), command.to_owned());
        std::thread::spawn(move || engine.extension_run(ExtensionCallDto { command, arguments: "[]".into() }))
    };

    let greeting = run("sample.greet");
    let (id, text, options) = play.waits(|errands| {
        errands.iter().find_map(|errand| match errand {
            ExtensionErrand::Message { id, text, options, .. } => Some((*id, text.clone(), options.clone())),
            _ => None,
        })
    });
    assert_eq!((text.as_str(), options), ("Hello world", vec!["Yes".to_owned(), "No".to_owned()]));
    play.engine.extension_answer(id, ExtensionAnswer::Index { index: 0 });
    greeting.join().unwrap().unwrap();
    assert_eq!(play.waits(|_| Some(play.engine.extension_output("Sample".into())).filter(|text| !text.is_empty())), "answer: 1\n");

    play.engine.apply_action(doc, EditorAction::ClickAt { line: 0, visual_col: 1, extend: false, add_cursor: false, click_count: 2 }).unwrap();
    let upper = run("sample.upper");
    let changed = play.waits(|errands| {
        errands.iter().find_map(|errand| match errand {
            ExtensionErrand::DocumentsChanged { doc_ids } => Some(doc_ids.clone()),
            _ => None,
        })
    });
    upper.join().unwrap().unwrap();
    assert_eq!((changed, play.text(doc).as_str()), (vec![doc], "AÑO nuevo\n"));
    assert!(play.engine.get_document_meta(doc).unwrap().is_dirty);

    // Uno que no es de ninguna: se le pregunta a la interfaz, que tampoco lo conoce.
    let nothing = run("sample.nothing");
    play.waits(|errands| {
        for errand in errands {
            if let ExtensionErrand::Run { id, .. } = errand {
                play.engine.extension_answer(*id, ExtensionAnswer::Refused { reason: "no existe".into() });
            }
        }
        nothing.is_finished().then_some(())
    });
    assert!(nothing.join().unwrap().unwrap_err().to_string().contains("no existe"));
}

#[test]
#[ignore = "necesita node en el PATH"]
fn menus_and_keys_follow_what_is_on_screen() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    let doc = play.opens("a b.txt", "uno dos\n");
    let engine = &play.engine;
    let editor = ExtensionPlaceDto { focus: ExtensionFocus::Editor, doc_id: Some(doc), path: None, is_folder: false, webview: None, view: None, item: None };
    let titles = |menu: &str, place: &ExtensionPlaceDto| {
        engine.extension_menu(menu.into(), place.clone()).into_iter().map(|item| (item.title, item.is_enabled)).collect::<Vec<_>>()
    };
    let shown = |rows: &[(&str, bool)]| rows.iter().map(|(title, is_enabled)| ((*title).to_owned(), *is_enabled)).collect::<Vec<_>>();
    assert!(titles("commandPalette", &editor).is_empty());
    engine.trust_extension(play.path("storage"), slug, true).unwrap();

    assert_eq!(titles("commandPalette", &editor), shown(&[("Greet", true), ("Name", true)]));
    assert_eq!(titles("editor/context", &editor), shown(&[("Upper", false)]));
    engine.apply_action(doc, EditorAction::SelectAll).unwrap();
    assert_eq!(titles("commandPalette", &editor), shown(&[("Greet", true), ("Name", true), ("Upper", true)]));
    // Sin su programa en marcha, las teclas siguen siendo del editor.
    assert!(engine.extension_keys().is_empty());
    assert_eq!(engine.extension_key("ctrl+alt+g".into(), editor.clone()), ExtensionKeyAnswer::Nothing);

    play.starts();
    assert_eq!(engine.extension_keys(), ["ctrl+k u", "ctrl+alt+g"]);
    let runs = |command: &str, arguments: &str| ExtensionKeyAnswer::Runs { call: ExtensionCallDto { command: command.into(), arguments: arguments.into() } };
    let press = |keys: &str, place: &ExtensionPlaceDto| engine.extension_key(keys.into(), place.clone());
    assert_eq!(press("ctrl+k", &editor), ExtensionKeyAnswer::Waits);
    assert_eq!(press("ctrl+k u", &editor), runs("sample.upper", "[]"));
    assert_eq!(press("ctrl+k", &ExtensionPlaceDto { focus: ExtensionFocus::Elsewhere, ..editor.clone() }), ExtensionKeyAnswer::Nothing);
    assert_eq!(press("ctrl+alt+g", &editor), runs("sample.greet", "[7]"));

    // Una orden de un menú recibe su archivo, y puede cambiar lo que sale en otro.
    let file = ExtensionPlaceDto { focus: ExtensionFocus::Explorer, doc_id: None, path: Some(play.path("a b.txt")), is_folder: false, webview: None, view: None, item: None };
    let mark = engine.extension_menu("explorer/context".into(), file.clone()).remove(0);
    assert_eq!((mark.title.as_str(), mark.icon), ("Mark", Some(ExtensionIconDto::Named { name: "star".into() })));
    assert!(titles("explorer/context", &ExtensionPlaceDto { path: Some(play.path("home")), is_folder: true, ..file }).is_empty());
    engine.extension_run(mark.call).unwrap();
    play.waits(|_| (titles("editor/context", &editor) == shown(&[("Upper", true), ("Name", true)])).then_some(()));
}

#[test]
#[ignore = "necesita node en el PATH"]
fn what_an_extension_paints_is_seen_until_it_stops() {
    let play = Play::new();
    let slug = play.installs("sample").slug;
    play.engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let doc = play.opens("a.txt", "uno dos\n");
    play.starts();
    let engine = Arc::clone(&play.engine);
    let run = std::thread::spawn(move || engine.extension_run(ExtensionCallDto { command: "sample.paint".into(), arguments: "[]".into() }));
    let shows = || {
        let query = crate::ViewportQuery { doc_id: doc, first_row: 0, visible_rows: 5, first_visual_col: 0, max_visual_cols: 80, wrap_cols: 0, overview: None, find: None };
        play.engine.get_viewport_frame(query).unwrap()
    };
    // Pueden llegar en varias veces, y de cada una se avisa.
    let frame = play.waits(|errands| {
        let is_told = errands.iter().any(|errand| matches!(errand, ExtensionErrand::Repaint));
        Some(shows()).filter(|frame| is_told && !frame.decorations.is_empty() && !frame.line_notes.is_empty())
    });
    run.join().unwrap().unwrap();
    assert_eq!((frame.decorations[0].rect.start_cell, frame.decorations[0].background_argb), (6, 0x80FF_0000));
    // El color lo añade la propia extensión, con el nombre de otro.
    assert_eq!((frame.line_notes[0].text.as_str(), frame.line_notes[0].fg_argb), ("nota", 0xFFF1_4C4C));
    play.engine.extensions_stop();
    assert!(shows().decorations.is_empty());
}

#[test]
fn the_host_knows_how_each_language_is_written() {
    let engine = ValCodeEngine::new().unwrap();
    let languages = languages_of(&engine.state.lock().unwrap());
    let known = |id: &str| languages.as_array().unwrap().iter().find(|language| language["id"] == id).unwrap_or_else(|| panic!("falta {id}")).clone();
    let react = known("typescriptreact");
    assert!(react["extensions"].as_array().unwrap().contains(&json!(".tsx")));
    assert_eq!(known("python")["configuration"]["comments"]["lineComment"], "#");
    for id in ["javascript", "rust", "html", "css"] {
        assert!(known(id)["configuration"]["comments"].is_object(), "{id}");
    }
}

#[test]
#[ignore = "necesita node en el PATH"]
fn an_extension_draws_its_own_page() {
    use super::webviews::{WebviewChange, WebviewEvent, WebviewFrameDto, WebviewIconDto};
    let play = Play::new();
    let extension = play.installs("sample");
    play.engine.trust_extension(play.path("storage"), extension.slug, true).unwrap();
    assert_eq!(play.starts(), ExtensionHostState::Running);
    let engine = &play.engine;
    play.opens("a.txt", "");
    play.waits(|_| engine.extensions_board().extensions.iter().any(|extension| extension.is_active).then_some(()));
    engine.extension_run(ExtensionCallDto { command: "sample.panel".into(), arguments: "[]".into() }).unwrap();
    let mut told = Vec::new();
    let id = play.waits(|errands| {
        for errand in errands {
            if let ExtensionErrand::Webview { id, change } = errand {
                told.push(change.clone());
                if matches!(change, WebviewChange::Titled { .. }) {
                    return Some(*id);
                }
            }
        }
        None
    });
    assert_eq!(told[0], WebviewChange::Opened { title: "One".into(), column: -2, takes_focus: false });
    assert!(matches!(&told[1], WebviewChange::Marked { icon: Some(WebviewIconDto::Images { light, dark }) } if light.starts_with(b"<svg") && light == dark));
    assert_eq!(told[2..], [WebviewChange::Drawn, WebviewChange::Titled { title: "Two".into() }]);

    let WebviewFrameDto { url, has_scripts, keeps_context } = engine.webview_frame(id).unwrap();
    assert!(url.ends_with(".valcode.invalid/") && has_scripts && !keeps_context);
    let page = String::from_utf8(engine.webview_answer(id, url.clone(), "secret".into()).unwrap().bytes).unwrap();
    assert!(page.contains("acquireVsCodeApi") && page.contains("const key = \"secret\"") && page.contains("--vscode-button-background: #"));
    let resource = page.split("href=\"").nth(1).unwrap().split('"').next().unwrap().to_owned();
    let answer = engine.webview_answer(id, resource.clone(), String::new()).unwrap();
    assert!(answer.mime == "application/json" && answer.bytes.starts_with(b"{"));
    assert_eq!(engine.webview_answer(id, resource.replace("/package.json", "/../../secret"), String::new()), None);

    let place = ExtensionPlaceDto { focus: ExtensionFocus::Elsewhere, doc_id: None, path: None, is_folder: false, webview: Some(id), view: None, item: None };
    assert_eq!(engine.extension_menu("editor/title".into(), place).into_iter().map(|item| item.title).collect::<Vec<_>>(), ["Name"]);
    assert_eq!(engine.webview_command(id, "command:sample.greet?%5B1%5D".into()), Some(ExtensionCallDto { command: "sample.greet".into(), arguments: "[1]".into() }));
    assert_eq!(engine.webview_command(id, "command:sample.name".into()), None);

    engine.webview_event(id, WebviewEvent::State { json: "{\"a\":1}".into() });
    let page = engine.webview_answer(id, url, String::new()).unwrap().bytes;
    assert!(String::from_utf8(page).unwrap().contains(r#"let state = JSON.parse("{\"a\":1}")"#));
    engine.webview_event(id, WebviewEvent::Message { json: "{\"text\":\"hi\"}".into() });
    play.waits(|errands| errands.iter().any(|errand| matches!(errand, ExtensionErrand::Webview { change: WebviewChange::Message { json }, .. } if json == "{\"again\":\"hi\"}")).then_some(()));
    engine.webview_event(id, WebviewEvent::Closed);
    play.waits(|_| engine.extension_output("Sample".into()).contains("panel: gone").then_some(()));
    assert_eq!(engine.webview_frame(id), None);
}

#[test]
#[ignore = "necesita node en el PATH"]
fn an_extension_adds_a_view_to_the_side_bar() {
    let play = Play::new();
    let slug = play.installs("garden").slug;
    let engine = &play.engine;
    assert!(engine.extension_views().is_empty());
    engine.trust_extension(play.path("storage"), slug, true).unwrap();
    let places = || engine.extension_views().into_iter().map(|place| (place.id, place.views.into_iter().map(|view| view.name).collect())).collect::<Vec<(String, Vec<String>)>>();
    let expected = [("explorer".to_owned(), vec!["Weeds".to_owned()]), ("garden".to_owned(), vec!["Beds".to_owned(), "Page".to_owned()]), ("shed".to_owned(), vec!["Page".to_owned()])];
    // Están desde que se confía en ella, aunque todavía no se ejecute nada.
    assert_eq!(places(), expected);
    assert_eq!(play.starts(), ExtensionHostState::Running);
    assert!(!engine.extensions_board().extensions.iter().any(|extension| extension.is_active));

    let beds = || "garden.beds".to_owned();
    engine.extension_view_event(beds(), ExtensionViewEvent::Shown { is_visible: true });
    let tree = play.waits(|_| engine.extension_tree(beds(), None).filter(|tree| tree.rows.len() == 5));
    assert_eq!(engine.extension_tree(beds(), Some(tree.revision)), None);
    let view = engine.extension_views().remove(1).views.remove(0);
    assert_eq!((view.badge, view.message.as_str(), view.collapses, view.is_loaded), (2, "see Beds", true, true));
    let ExtensionRowIcon::Named { color: Some(color), .. } = tree.rows[1].icon.clone().unwrap() else { panic!("{:?}", tree.rows[1]) };
    assert_ne!(color, 0);
    let ExtensionRowIcon::Files { dark, .. } = tree.rows[0].icon.clone().unwrap() else { panic!("{:?}", tree.rows[0]) };
    assert!(String::from_utf8(engine.extension_image(dark).unwrap()).unwrap().contains("<svg"));

    // Cada fila tiene sus órdenes, y quien las hace recibe lo que hay en ella.
    let place = |item: Option<&str>| ExtensionPlaceDto { focus: ExtensionFocus::Elsewhere, doc_id: None, path: None, is_folder: false, webview: None, view: Some(beds()), item: item.map(str::to_owned) };
    let menu = |name: &str, item: Option<&str>| engine.extension_menu(name.into(), place(item));
    let titles = |items: &[super::menus::ExtensionMenuItemDto]| items.iter().map(|item| (item.title.clone(), item.group.clone())).collect::<Vec<_>>();
    let pair = |title: &str, group: &str| (title.to_owned(), group.to_owned());
    assert_eq!(titles(&menu("view/title", None)), [pair("Sow", "navigation")]);
    assert_eq!(titles(&menu("view/item/context", Some("0/roses"))), [pair("Dig", "")]);
    let of_flower = menu("view/item/context", Some("0/roses/red"));
    assert_eq!(titles(&of_flower), [pair("Water", "inline"), pair("Dig", "")]);
    engine.extension_run(of_flower[0].call.clone()).unwrap();
    play.waits(|_| engine.extension_output("Garden".into()).contains("water red").then_some(()));

    let (view, handle) = {
        let (engine, call) = (Arc::clone(engine), ExtensionCallDto { command: "garden.show".into(), arguments: "[]".into() });
        std::thread::spawn(move || engine.extension_run(call));
        play.waits(|errands| errands.iter().find_map(|errand| if let ExtensionErrand::RevealRow { view, handle, .. } = errand { Some((view.clone(), handle.clone())) } else { None }))
    };
    assert_eq!((view, handle.as_deref()), (beds(), Some("0/herbs/mint")));
    // La que es una página no la dibuja nadie hasta que se ve.
    let drawn = || engine.extension_views().into_iter().flat_map(|place| place.views).find(|view| view.id == "garden.page").unwrap();
    assert_eq!(drawn().page, None);
    engine.extension_view_event("garden.page".into(), ExtensionViewEvent::Shown { is_visible: true });
    let page = play.waits(|_| drawn().page.filter(|_| drawn().description == "today"));
    assert!(engine.webview_frame(page).unwrap().has_scripts);

    let welcome = engine.extension_welcome("garden.weeds".into());
    assert_eq!(welcome.iter().map(|line| line.is_button).collect::<Vec<_>>(), [false, true, false]);
    assert_eq!(welcome[1].parts[0].call, Some(ExtensionCallDto { command: "garden.dig".into(), arguments: "[1]".into() }));
    assert_eq!((welcome[2].parts[1].link.as_deref(), welcome[2].parts[1].call.as_ref()), (Some("https://example.com"), None));
    engine.extensions_stop();
    assert_eq!(engine.extension_tree(beds(), None), None);
    assert_eq!(places(), expected);
}
