//! CodeLens: lo que los servidores de lenguaje y las extensiones escriben encima de una línea.
//!
//! La lista entera se pide cuando el texto descansa; lo escrito en cada uno, que puede costar una búsqueda
//! por todo el proyecto, solo al verse. Todo llega fuera del hilo de la interfaz y espera a que ella lo
//! enseñe: así puede dejar quieto lo que se estaba leyendo.

use std::collections::HashMap;
use std::ops::{Range, RangeInclusive};
use std::sync::{Arc, Weak};

use core_lsp::{LensOrder, LspClient, LspCodeLens};

use crate::code_help::{ReferenceDto, WorkspaceChangeDto};
use crate::conflicts::{LensActionDto, LensItemDto, LensRowDto};
use crate::extension_host::ExtensionCallDto;
use crate::{ask_all, EngineState, OpenDocumentEntry, ValCodeEngine, ValCodeError, VisibleRows};

/// Los de las líneas de alrededor también se preguntan: al desplazar un poco ya están.
const LINES_AROUND: u32 = 20;
/// Las que se preguntan de una vez.
const MAX_AT_ONCE: usize = 40;

#[derive(Clone)]
struct CodeLens {
    id: u64,
    lens: LspCodeLens,
    owner: Weak<LspClient>,
    is_extension: bool,
    /// Lo que ponía antes de volver a preguntarlo.
    previous: Option<(String, LensOrder)>,
}

/// Por qué texto y en qué ronda se preguntó.
#[derive(Clone, Copy, PartialEq, Eq)]
struct Asked {
    revision: u64,
    round: u64,
}

#[derive(Clone, Default)]
struct LensList {
    /// Va a la par de las líneas marcadas del documento.
    items: Vec<CodeLens>,
    /// Contestaron todos, y ninguno sabe darlos: no hay que insistir cada vez que cambie el texto.
    has_no_source: bool,
}

#[derive(Default)]
pub(crate) struct CodeLenses {
    asked: Option<Asked>,
    shown: LensList,
    /// Lo último que llegó, con la línea de cada uno, y el texto por el que se preguntó.
    arrived: Option<(u64, Vec<usize>, LensList)>,
}

/// Lo que hay que hacer al pulsar uno.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum LensOutcomeDto {
    References { places: Vec<ReferenceDto> },
    Terminal { command: String, folder: String },
    Extension { call: ExtensionCallDto },
    /// Ya está hecho, y cambió esto.
    Changed { change: WorkspaceChangeDto },
}

impl CodeLens {
    /// Lo que se enseña y lo que hace. `None` si todavía no se sabe.
    fn face(&self) -> Option<(&str, &LensOrder)> {
        match (&self.lens.title, &self.previous) {
            (Some(title), _) => Some((title, &self.lens.order)),
            (None, Some((title, order))) => Some((title, order)),
            (None, None) => None,
        }
    }
}

impl CodeLenses {
    fn is_empty(&self) -> bool {
        self.shown.items.is_empty()
    }

    /// Hay alguien nuevo a quien preguntar, o lo de antes puede haber cambiado.
    pub(crate) fn ask_again(&mut self) {
        self.asked = None;
    }
}

impl EngineState {
    fn wants_code_lenses(&self, entry: &OpenDocumentEntry) -> bool {
        self.settings.of(&entry.language_id).code_lens
            && self.agent.as_ref().is_some_and(|agent| agent.is_connected())
            && (entry.lsp_opened || self.extensions_offer(entry, "codeLens"))
    }

    fn lens_question(&self, entry: &OpenDocumentEntry) -> Asked {
        Asked { revision: entry.doc.text_revision(), round: self.lsp_manager.diagnostics().lens_round() }
    }

    /// Hay que volver a pedir la lista.
    fn is_lens_list_old(&self, entry: &OpenDocumentEntry) -> bool {
        let now = self.lens_question(entry);
        entry.code_lenses.asked.is_none_or(|asked| asked.round != now.round || (asked != now && !entry.code_lenses.shown.has_no_source))
    }

    /// Falta pedir algo de lo que se ve, con [`ValCodeEngine::fetch_code_lenses`].
    pub(crate) fn needs_code_lenses(&self, entry: &OpenDocumentEntry, lines: Range<u32>) -> bool {
        if !self.wants_code_lenses(entry) {
            return !entry.code_lenses.is_empty();
        }
        self.is_lens_list_old(entry) || entry.has_unresolved_lenses(lines)
    }

    /// Las filas de los que se ven, detrás de lo que ya tuviera su línea en `rows`.
    pub(crate) fn add_code_lenses(&self, entry: &OpenDocumentEntry, visible: &VisibleRows, shown: Range<u32>, rows: &mut Vec<LensRowDto>) {
        let Some(first) = visible.lines.first() else { return };
        let marked = entry.doc.line_marks().iter().copied().zip(&entry.code_lenses.shown.items);
        for (line, lens) in marked.skip_while(|(line, _)| *line < first.line) {
            let Some(row) = visible.layout.row_above(line) else { continue };
            if row >= shown.end {
                break;
            }
            if row < shown.start {
                continue;
            }
            let item = lens.face().filter(|(title, _)| !title.is_empty()).map(|(title, order)| LensItemDto {
                title: title.to_owned(),
                short_title: title.to_owned(),
                action: if *order == LensOrder::Nothing { LensActionDto::Nothing } else { LensActionDto::Run { lens: lens.id } },
            });
            match rows.iter_mut().find(|known| known.row == row) {
                Some(known) => known.items.extend(item),
                None => rows.push(LensRowDto {
                    row,
                    line: line as u32,
                    cell: entry.indent_cells(line),
                    fg_argb: self.theme_color("editorCodeLens.foreground"),
                    items: item.into_iter().collect(),
                }),
            }
        }
        rows.sort_by_key(|lens| lens.row);
    }
}

impl OpenDocumentEntry {
    /// Alguno de `lines` aún no dice nada.
    fn has_unresolved_lenses(&self, lines: Range<u32>) -> bool {
        let mut marked = self.doc.line_marks().iter().zip(&self.code_lenses.shown.items);
        marked.any(|(line, lens)| lens.lens.title.is_none() && lines.contains(&(*line as u32)))
    }

    fn indent_cells(&self, line: usize) -> u32 {
        let tab = u32::from(self.indentation.tab_size.max(1));
        let text = self.doc.rope().line(line);
        text.chars().take_while(|c| matches!(c, ' ' | '\t')).fold(0, |cells, c| if c == '\t' { (cells / tab + 1) * tab } else { cells + 1 })
    }
}

/// Lo que ya ponían los de antes en esa línea vale hasta saber lo nuevo: si no, parpadearían al escribir.
fn keep_faces(new: &mut [(usize, CodeLens)], old: &[(usize, CodeLens)]) {
    let place = |list: &[(usize, CodeLens)]| {
        let mut seen: HashMap<usize, usize> = HashMap::new();
        let mut number = |line: usize| {
            let count = seen.entry(line).or_default();
            *count += 1;
            *count
        };
        list.iter().map(|(line, _)| (*line, number(*line))).collect::<Vec<_>>()
    };
    let known: HashMap<_, _> = place(old).into_iter().zip(old).collect();
    for (at, (_, lens)) in place(new).into_iter().zip(new) {
        let before = known.get(&at).filter(|(_, before)| before.owner.ptr_eq(&lens.owner));
        lens.previous = before.and_then(|(_, before)| before.face()).map(|(title, order)| (title.to_owned(), order.clone()));
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Pide la lista, si es otra, y lo que ponen los de esas líneas, y espera a que contesten. Si devuelve
    /// que hay algo nuevo, se verá al llamar a [`Self::show_code_lenses`].
    pub fn fetch_code_lenses(&self, doc_id: u64, first_line: u32, last_line: u32) -> bool {
        let (is_old, asked) = {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(entry) = guard.docs.get(&doc_id) else { return false };
            let (is_wanted, is_old, asked) = (guard.wants_code_lenses(entry), guard.is_lens_list_old(entry), guard.lens_question(entry));
            let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
            if !is_wanted {
                let is_something_shown = !entry.code_lenses.is_empty();
                entry.code_lenses.asked = None;
                entry.code_lenses.arrived = is_something_shown.then(|| (asked.revision, Vec::new(), LensList::default()));
                return is_something_shown;
            }
            // También si después falla: preguntar sin parar no lo arreglaría.
            entry.code_lenses.asked = Some(asked);
            (is_old, asked)
        };
        let Some((lines, mut list)) = (if is_old { self.ask_lens_list(doc_id) } else { self.shown_lenses(doc_id) }) else { return false };
        self.resolve_lenses(first_line.saturating_sub(LINES_AROUND)..=last_line.saturating_add(LINES_AROUND), &lines, &mut list);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        entry.code_lenses.arrived = Some((asked.revision, lines, list));
        true
    }

    /// Enseña lo último que llegó. `false` si ya no sirve, porque el texto cambió mientras tanto.
    pub fn show_code_lenses(&self, doc_id: u64) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get_mut(&doc_id) else { return false };
        let Some((revision, lines, list)) = entry.code_lenses.arrived.take() else { return false };
        if revision != entry.doc.text_revision() {
            return false;
        }
        entry.doc.set_line_marks(lines);
        entry.code_lenses.shown = list;
        true
    }

    /// El documento vuelve a estar a la vista: lo que se contó en otros pudo cambiar mientras tanto.
    pub fn document_seen_again(&self, doc_id: u64) {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(entry) = guard.docs.get_mut(&doc_id) {
            entry.code_lenses.ask_again();
            entry.inlay_hints.ask_again();
        }
    }

    /// Hace lo que ofrece uno.
    pub fn run_code_lens(&self, doc_id: u64, lens: u64) -> Result<Option<LensOutcomeDto>, ValCodeError> {
        let (chosen, order) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound { detail: doc_id.to_string() })?;
            let Some(chosen) = entry.code_lenses.shown.items.iter().find(|item| item.id == lens) else { return Ok(None) };
            let Some((_, order)) = chosen.face() else { return Ok(None) };
            (chosen.clone(), order.clone())
        };
        Ok(match order {
            LensOrder::Nothing => None,
            LensOrder::Show(places) => Some(LensOutcomeDto::References { places: self.places(places)? }),
            LensOrder::Terminal { command, folder } => Some(LensOutcomeDto::Terminal { command, folder }),
            LensOrder::Command { name, arguments } if chosen.is_extension => {
                Some(LensOutcomeDto::Extension { call: ExtensionCallDto { command: name, arguments: arguments.to_string() } })
            }
            LensOrder::Command { name, arguments } => match chosen.owner.upgrade() {
                Some(owner) => Some(LensOutcomeDto::Changed { change: self.run_on_server(doc_id, &owner, &name, arguments)? }),
                None => None,
            },
        })
    }
}

impl ValCodeEngine {
    fn ask_lens_list(&self, doc_id: u64) -> Option<(Vec<usize>, LensList)> {
        let helpers = self.helpers(doc_id, "codeLens").ok()?;
        let answers = ask_all(&helpers, |client, path| async move {
            let found = client.code_lenses(&path).await?;
            Ok((client, found))
        });
        let answers = answers.ok()?;
        let has_no_source = answers.len() == helpers.len() && answers.iter().all(|(_, found)| found.is_none());
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let last_line = guard.docs.get(&doc_id)?.doc.line_count().saturating_sub(1);
        let mut found = Vec::new();
        for (owner, lenses) in answers {
            let is_extension = helpers.iter().any(|helper| helper.is_extensions && Arc::ptr_eq(&helper.client, &owner));
            for lens in lenses.into_iter().flatten() {
                guard.next_lens_id += 1;
                let line = (lens.line as usize).min(last_line);
                found.push((line, CodeLens { id: guard.next_lens_id, lens, owner: Arc::downgrade(&owner), is_extension, previous: None }));
            }
        }
        found.sort_by_key(|(line, _)| *line);
        let entry = guard.docs.get(&doc_id)?;
        let old: Vec<_> = entry.doc.line_marks().iter().copied().zip(entry.code_lenses.shown.items.iter().cloned()).collect();
        keep_faces(&mut found, &old);
        let (lines, items) = found.into_iter().unzip();
        Some((lines, LensList { items, has_no_source }))
    }

    fn shown_lenses(&self, doc_id: u64) -> Option<(Vec<usize>, LensList)> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id)?;
        Some((entry.doc.line_marks().to_vec(), entry.code_lenses.shown.clone()))
    }

    /// Pregunta a la vez lo que ponen los de esas líneas.
    fn resolve_lenses(&self, near: RangeInclusive<u32>, lines: &[usize], list: &mut LensList) {
        let runtime = Arc::clone(&self.state.lock().unwrap_or_else(|p| p.into_inner()).runtime);
        let missing = lines.iter().zip(&mut list.items).filter(|(line, item)| item.lens.title.is_none() && near.contains(&(**line as u32)));
        let asked: Vec<_> = missing
            .take(MAX_AT_ONCE)
            .map(|(_, item)| {
                let (owner, lens) = (item.owner.upgrade(), item.lens.clone());
                let answer = async move { Some(owner?.resolve_code_lens(&lens).await) };
                (item, runtime.spawn(answer))
            })
            .collect();
        for (item, answer) in asked {
            match runtime.block_on(answer) {
                Ok(Some(Ok(lens))) => item.lens = lens,
                // Se queda con lo de antes, si lo había, y no se vuelve a preguntar hasta que cambie el texto.
                _ => {
                    let (title, order) = item.previous.take().unwrap_or_default();
                    (item.lens.title, item.lens.order) = (Some(title), order);
                }
            }
        }
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use std::time::{Duration, Instant};

    use super::*;
    use crate::code_help::tests::engine_with_agent;
    use crate::tests::frame_with_wrap;
    use crate::EditorAction;

    /// Las filas de un documento cuando no queda nada por pedir.
    pub(crate) fn settled(engine: &ValCodeEngine, doc: u64) -> Vec<LensRowDto> {
        for _ in 0..10 {
            let frame = frame_with_wrap(engine, doc, 0, 0);
            if !frame.needs_code_lenses {
                return frame.lenses;
            }
            if engine.fetch_code_lenses(doc, 0, 50) {
                engine.show_code_lenses(doc);
            }
        }
        panic!("no deja de pedir más");
    }

    pub(crate) fn until<T>(what: &str, mut look: impl FnMut() -> Option<T>) -> T {
        let start = Instant::now();
        while start.elapsed() < Duration::from_secs(40) {
            if let Some(found) = look() {
                return found;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
        panic!("no llegó: {what}");
    }

    fn titles(rows: &[LensRowDto]) -> Vec<(u32, u32, Vec<&str>)> {
        rows.iter().map(|row| (row.line, row.row, row.items.iter().map(|item| item.title.as_str()).collect())).collect()
    }

    fn run(engine: &ValCodeEngine, doc: u64, item: &LensItemDto) -> Option<LensOutcomeDto> {
        let LensActionDto::Run { lens } = item.action else { panic!("{item:?}") };
        engine.run_code_lens(doc, lens).unwrap()
    }

    #[test]
    fn without_anyone_to_ask_there_is_nothing_to_wait_for() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.ts".into(), "let a;\n".into(), None).unwrap().doc_id;
        assert!(settled(&engine, doc).is_empty());
        assert!(!engine.fetch_code_lenses(doc, 0, 50) && !engine.show_code_lenses(doc) && !engine.fetch_code_lenses(99, 0, 50));
        assert_eq!(engine.run_code_lens(doc, 1).unwrap(), None);
    }

    #[test]
    #[ignore = "necesita typescript-language-server en el PATH"]
    fn a_real_server_counts_references() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        let file = |name: &str, text: &str| {
            std::fs::write(root.join(name), text).unwrap();
            root.join(name).to_string_lossy().into_owned()
        };
        file("tsconfig.json", r#"{ "compilerOptions": { "strict": true } }"#);
        let settings = file("settings.json", r#"{ "typescript.referencesCodeLens.enabled": true, "typescript.referencesCodeLens.showOnAllFunctions": true }"#);
        file("uso.ts", "import { suma } from \"./suma\";\nsuma(1, 2);\n");
        let path = file("suma.ts", "export function suma(a: number, b: number) {\n    return a + b;\n}\n\nfunction sola() {}\n");

        let engine = engine_with_agent();
        engine.load_settings(Some(settings), None, false);
        let doc = engine.termux_open_file(path).unwrap().doc_id;
        engine.lsp_sync_document(doc, root.to_string_lossy().into_owned());
        let rows = until("las referencias", || Some(settled(&engine, doc)).filter(|rows| rows.len() == 2));
        assert_eq!(titles(&rows), [(0, 0, vec!["2 references"]), (4, 5, vec!["0 references"])]);
        assert_eq!(rows[1].items[0].action, LensActionDto::Nothing);
        let Some(LensOutcomeDto::References { places }) = run(&engine, doc, &rows[0].items[0]) else { panic!() };
        assert_eq!(places.iter().map(|at| (at.path.rsplit('/').next().unwrap(), at.line)).collect::<Vec<_>>(), [("uso.ts", 0), ("uso.ts", 1)]);

        // Al escribir siguen con su línea y no pierden lo que ponían mientras se vuelve a preguntar.
        engine.apply_action(doc, EditorAction::InsertText { text: "// nuevo\n".into(), timestamp_ms: 1 }).unwrap();
        let frame = frame_with_wrap(&engine, doc, 0, 0);
        assert!(frame.needs_code_lenses);
        assert_eq!(titles(&frame.lenses), [(1, 1, vec!["2 references"]), (5, 6, vec!["0 references"])]);
        // Lo que se pidió por un texto que ya no es el de ahora no se enseña.
        assert!(engine.fetch_code_lenses(doc, 0, 50));
        engine.apply_action(doc, EditorAction::InsertText { text: "\n".into(), timestamp_ms: 2 }).unwrap();
        assert!(!engine.show_code_lenses(doc));
        assert_eq!(titles(&settled(&engine, doc)), [(2, 2, vec!["2 references"]), (6, 7, vec!["0 references"])]);

        // Lo que cambió en otro archivo se cuenta al volver a este, y hasta entonces se ve lo de antes.
        let other = engine.termux_open_file(root.join("uso.ts").to_string_lossy().into_owned()).unwrap().doc_id;
        engine.lsp_sync_document(other, root.to_string_lossy().into_owned());
        engine.apply_action(other, EditorAction::InsertText { text: "suma(3, 4);\n".into(), timestamp_ms: 3 }).unwrap();
        engine.lsp_sync_document(other, root.to_string_lossy().into_owned());
        assert!(!frame_with_wrap(&engine, doc, 0, 0).needs_code_lenses);
        engine.document_seen_again(doc);
        let frame = frame_with_wrap(&engine, doc, 0, 0);
        assert!(frame.needs_code_lenses);
        assert_eq!(titles(&frame.lenses)[0].2, ["2 references"]);
        assert_eq!(titles(&settled(&engine, doc))[0].2, ["3 references"]);

        engine.change_setting("editor.codeLens".into(), Some(crate::settings_page::SettingValueDto::Toggle { on: false }), false).unwrap();
        assert!(settled(&engine, doc).is_empty());
        assert_eq!(frame_with_wrap(&engine, doc, 0, 0).total_rows, 8);
    }

    #[test]
    #[ignore = "necesita rust-analyzer y cargo en el PATH"]
    fn a_real_server_offers_to_run_a_test() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        std::fs::create_dir(root.join("src")).unwrap();
        std::fs::write(root.join("Cargo.toml"), "[package]\nname = \"prueba\"\nversion = \"0.1.0\"\nedition = \"2021\"\n").unwrap();
        let path = root.join("src/main.rs");
        std::fs::write(&path, "fn main() {}\n\n#[test]\nfn suma() {\n    assert_eq!(1 + 1, 2);\n}\n").unwrap();

        let engine = engine_with_agent();
        let doc = engine.termux_open_file(path.to_string_lossy().into_owned()).unwrap().doc_id;
        engine.lsp_sync_document(doc, root.to_string_lossy().into_owned());
        let rows = until("las órdenes", || Some(settled(&engine, doc)).filter(|rows| rows.len() == 2));
        assert_eq!(rows.iter().map(|row| row.line).collect::<Vec<_>>(), [0, 3]);
        let Some(LensOutcomeDto::Terminal { command, folder }) = run(&engine, doc, &rows[1].items[0]) else { panic!("{rows:?}") };
        assert!(command.contains("cargo test") && command.contains("suma") && command.contains(" -- "), "{command}");
        assert_eq!(folder, root.to_string_lossy());
    }
}
