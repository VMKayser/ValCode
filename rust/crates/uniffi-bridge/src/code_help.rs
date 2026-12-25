//! Ayuda del servidor de lenguaje con el código que hay bajo el cursor: dónde se usa, cambiarle el nombre
//! en todo el proyecto, correcciones rápidas, los parámetros de una llamada y dar formato.
//!
//! El servidor tarda y mientras tanto se puede seguir escribiendo. Sus cambios van por posición, así que
//! solo se aplican si el texto sigue siendo aquel por el que se le preguntó.

use core_l10n::t;
use std::collections::HashMap;
use std::sync::Arc;
use std::time::Duration;

use core_buffer::selection::is_word_char;
use core_buffer::Document;
use core_languages::vscode_id;
use core_lsp::{ChangedFile, LspClient, LspCodeAction, LspFileEdits, LspRange, LspSignatureHelp, RenameTarget};
use core_protocol::AgentClient;
use serde_json::Value;

use crate::extension_page::{Links, MarkdownBlockDto};
use crate::suggest::{caret, edits_of, word_start};
use crate::extension_host::{ExtensionCallDto, FileChange};
use crate::{agent_error, ask_all, now_unix_ms, strip_root_prefix, sync_syntax_incremental, DocumentServer, EngineState, Indentation, ValCodeEngine, ValCodeError};

/// Al guardar no se espera más por el formato.
const FORMAT_ON_SAVE_WAIT: Duration = Duration::from_secs(3);
/// Con más, una línea larguísima no deja ver nada.
const PREVIEW_CHARS: usize = 160;
/// Lo que se deja ver delante del nombre cuando hay que cortar.
const PREVIEW_LEAD: usize = 40;

/// Un sitio donde se usa un nombre.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReferenceDto {
    pub path: String,
    pub relative_path: String,
    pub line: u32,
    pub col_utf16: u32,
    /// Su línea, sin la sangría.
    pub preview: String,
    /// Dónde está el nombre en `preview`, en unidades UTF-16.
    pub name_start: u32,
    pub name_end: u32,
}

/// Lo que cambió en varios archivos a la vez.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WorkspaceChangeDto {
    pub files: u32,
    pub changes: u32,
    /// Los abiertos: hay que volver a dibujarlos.
    pub documents: Vec<u64>,
    /// Lo que falta por hacer, con [`ValCodeEngine::extension_run`].
    pub then: Option<ExtensionCallDto>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CodeActionDto {
    pub title: String,
    /// `quickfix`, `refactor.extract`, `source.organizeImports`…
    pub kind: String,
    pub is_preferred: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SignatureDto {
    pub label: String,
    /// El parámetro que se está escribiendo, en unidades UTF-16 de `label`.
    pub active_start: u32,
    pub active_end: u32,
    pub parameter_documentation: Vec<MarkdownBlockDto>,
    pub documentation: Vec<MarkdownBlockDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct SignatureHelpDto {
    pub signatures: Vec<SignatureDto>,
    pub active: u32,
}

/// Las acciones que se están ofreciendo, y para qué texto.
pub(crate) struct OfferedActions {
    doc_id: u64,
    revision: u64,
    /// Cada una con quien la ofrece, y si es una extensión.
    actions: Vec<(Arc<LspClient>, bool, LspCodeAction)>,
}

/// Los archivos del proyecto que no están abiertos.
trait ClosedFiles {
    fn read(&self, path: &str) -> Result<(String, u64), ValCodeError>;
    /// Falla si ya no es el que se leyó con fecha `mtime_ns`.
    fn write(&self, path: &str, mtime_ns: u64, text: String) -> Result<(), ValCodeError>;
}

/// El servidor los lee desde Termux, así que desde ahí también se pueden escribir.
struct TermuxFiles {
    runtime: Arc<tokio::runtime::Runtime>,
    agent: Arc<AgentClient>,
}

impl ClosedFiles for TermuxFiles {
    fn read(&self, path: &str) -> Result<(String, u64), ValCodeError> {
        let found = self.runtime.block_on(self.agent.fs_read_all(path)).map_err(|e| agent_error(t!("No se pudo leer '{0}': {1}", path, e)))?;
        let text = String::from_utf8(found.bytes).map_err(|_| agent_error(t!("'{0}' no es texto UTF-8", path)))?;
        Ok((text, found.mtime_ns))
    }

    fn write(&self, path: &str, mtime_ns: u64, text: String) -> Result<(), ValCodeError> {
        let done = self.runtime.block_on(self.agent.fs_write_atomic(path, Some(mtime_ns), text.into_bytes()));
        done.map(|_| ()).map_err(|e| agent_error(t!("No se pudo guardar '{0}': {1}", path, e)))
    }
}

fn unsupported(what: &str) -> ValCodeError {
    agent_error(t!("El servidor de este lenguaje no sabe {0}", what))
}

fn failed(e: core_lsp::LspError) -> ValCodeError {
    agent_error(e.to_string())
}

fn text_moved_on() -> ValCodeError {
    agent_error(t!("El texto cambió mientras tanto; inténtalo de nuevo").into())
}

fn utf16_len(text: &str) -> u32 {
    text.encode_utf16().count() as u32
}

/// La línea sin su sangría, recortada alrededor del nombre si es muy larga, y dónde queda este.
fn preview_of(line: &str, start_utf16: u32, end_utf16: u32) -> (String, u32, u32) {
    let line = line.trim_end();
    let char_at = |col: u32| {
        let mut units = 0;
        line.chars().take_while(|c| {
            units += c.len_utf16() as u32;
            units <= col
        }).count()
    };
    let (start, end) = (char_at(start_utf16), char_at(end_utf16.max(start_utf16)));
    let indent = line.chars().take_while(|c| c.is_whitespace()).count().min(start);
    let from = if end - indent > PREVIEW_CHARS { start.saturating_sub(PREVIEW_LEAD).max(indent) } else { indent };
    let shown: String = line.chars().skip(from).take(PREVIEW_CHARS).collect();
    let utf16_until = |chars: usize| shown.chars().take(chars).map(|c| c.len_utf16() as u32).sum();
    let (name_start, name_end) = (utf16_until(start - from), utf16_until(end - from));
    (shown, name_start, name_end)
}

/// El nombre que hay en el cursor o justo detrás de él.
fn word_at(text: &str, col: usize) -> Option<&str> {
    let start = word_start(text, col);
    let length = text[start..].find(|c| !is_word_char(c)).unwrap_or(text.len() - start);
    (length > 0).then(|| &text[start..start + length])
}

fn markdown(text: Option<&str>) -> Vec<MarkdownBlockDto> {
    text.map(core_markdown::parse).into_iter().flatten().map(|block| MarkdownBlockDto::new(block, Links::Web)).collect()
}

impl From<LspSignatureHelp> for SignatureHelpDto {
    fn from(help: LspSignatureHelp) -> Self {
        let (active, active_parameter) = (help.active, help.active_parameter);
        let signatures = help.signatures.into_iter().map(|signature| {
            let parameter = active_parameter.and_then(|index| signature.parameters.get(index));
            let range = parameter.map_or(0..0, |(range, _)| range.clone());
            SignatureDto {
                active_start: utf16_len(&signature.label[..range.start]),
                active_end: utf16_len(&signature.label[..range.end]),
                parameter_documentation: markdown(parameter.and_then(|(_, documentation)| documentation.as_deref())),
                documentation: markdown(signature.documentation.as_deref()),
                label: signature.label,
            }
        });
        Self { signatures: signatures.collect(), active: active as u32 }
    }
}

impl EngineState {
    pub(crate) fn doc_at(&self, path: &str) -> Option<u64> {
        self.docs.iter().find(|(_, entry)| entry.doc.file_path() == Some(path)).map(|(id, _)| *id)
    }
}

/// Dónde está el cursor de un documento y qué texto tenía al preguntar.
struct Asked {
    /// Quienes pueden contestar: al menos uno.
    helpers: Vec<DocumentServer>,
    line: u32,
    col_utf16: u32,
    /// La línea entera y el cursor en bytes.
    text: String,
    col: usize,
    revision: u64,
}

#[uniffi::export]
impl ValCodeEngine {
    /// Dónde se usa el nombre que hay en el cursor, su definición incluida.
    pub fn lsp_references(&self, doc_id: u64) -> Result<Vec<ReferenceDto>, ValCodeError> {
        let Asked { helpers, line, col_utf16, .. } = self.ask_at_cursor(doc_id, true, "references")?;
        let found = ask_all(&helpers, |client, path| async move { client.references(&path, line, col_utf16).await })?;
        if found.iter().all(Option::is_none) {
            return Err(unsupported(t!("buscar dónde se usa un nombre")));
        }
        let mut found: Vec<LspRange> = found.into_iter().flatten().flatten().collect();
        found.sort_by(|a, b| (&a.path, a.start_line, a.start_col_utf16).cmp(&(&b.path, b.start_line, b.start_col_utf16)));
        found.dedup();
        Ok(self.with_previews(found, &self.closed_files()?))
    }

    /// El nombre que se cambiaría en el cursor.
    pub fn lsp_rename_target(&self, doc_id: u64) -> Result<String, ValCodeError> {
        let Asked { helpers, line, col_utf16, text, col, .. } = self.ask_at_cursor(doc_id, false, "rename")?;
        let server = renamer(&helpers)?;
        let target = server.runtime.block_on(server.client.prepare_rename(&server.path, line, col_utf16)).map_err(failed)?;
        let name = match target.ok_or_else(|| unsupported(t!("cambiar nombres")))? {
            RenameTarget::Range { placeholder: Some(name), .. } => Some(name),
            RenameTarget::Range { start_line, start_col_utf16, end_line, end_col_utf16, .. } if start_line == line && end_line == line => {
                let units: Vec<u16> = text.encode_utf16().collect();
                units.get(start_col_utf16 as usize..end_col_utf16 as usize).map(String::from_utf16_lossy)
            }
            RenameTarget::Nothing => None,
            RenameTarget::Range { .. } | RenameTarget::Unknown => word_at(&text, col).map(str::to_owned),
        };
        name.filter(|name| !name.is_empty()).ok_or_else(|| agent_error(t!("Aquí no hay ningún nombre que se pueda cambiar").into()))
    }

    /// Cambia el nombre del cursor en todo el proyecto. Los archivos sin abrir se guardan ya cambiados, y
    /// los abiertos que no tenían cambios sin guardar, también.
    pub fn lsp_rename(&self, doc_id: u64, new_name: String) -> Result<WorkspaceChangeDto, ValCodeError> {
        let Asked { helpers, line, col_utf16, .. } = self.ask_at_cursor(doc_id, true, "rename")?;
        let server = renamer(&helpers)?;
        let known = self.revisions();
        let files = server.runtime.block_on(server.client.rename(&server.path, line, col_utf16, new_name.trim())).map_err(failed)?;
        self.apply_everywhere(files, &known, &self.closed_files()?, Some(server), Afterwards::Save)
    }

    /// Lo que el servidor ofrece hacer donde está el cursor o con lo seleccionado. Si nadie lo pidió
    /// (`by_hand`), solo se le pregunta cuando hay un error en la línea.
    pub fn lsp_code_actions(&self, doc_id: u64, by_hand: bool) -> Result<Vec<CodeActionDto>, ValCodeError> {
        let (range, near) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound { detail: doc_id.to_string() })?;
            let path = entry.doc.file_path().unwrap_or_default();
            let place = |byte: usize| {
                let (line, col) = entry.doc.byte_to_line_col(byte);
                let text = entry.doc.line_text(line).unwrap_or_default();
                (line as u32, utf16_len(&text[..col.min(text.len())]))
            };
            let selected = entry.doc.selections().primary();
            let ((start_line, start_col_utf16), (end_line, end_col_utf16)) = (place(selected.start()), place(selected.end()));
            let here = LspRange { path: path.to_owned(), start_line, start_col_utf16, end_line, end_col_utf16 };
            let mut near = guard.lsp_manager.diagnostics_for_path(path);
            near.retain(|known| !known.raw.is_null() && known.line <= end_line && known.end_line >= start_line);
            let touches = |known: &core_lsp::LspDiagnostic| {
                (known.line, known.start_col_utf16) <= (end_line, end_col_utf16) && (known.end_line, known.end_col_utf16) >= (start_line, start_col_utf16)
            };
            if near.iter().any(touches) {
                near.retain(touches);
                (here, near)
            } else if let Some(closest) = near.iter().min_by_key(|known| known.start_col_utf16.abs_diff(start_col_utf16)).filter(|_| selected.is_empty()).cloned() {
                // El de la misma línea también vale: acertar con el dedo en una letra es difícil.
                let range = LspRange {
                    path: here.path,
                    start_line: closest.line,
                    start_col_utf16: closest.start_col_utf16,
                    end_line: closest.end_line,
                    end_col_utf16: closest.end_col_utf16,
                };
                (range, vec![closest])
            } else {
                (here, Vec::new())
            }
        };
        if near.is_empty() && !by_hand {
            return Ok(Vec::new());
        }
        let Asked { helpers, revision, .. } = self.ask_at_cursor(doc_id, false, "codeAction")?;
        if by_hand && !helpers.iter().any(|helper| helper.client.has_code_actions()) {
            return Err(unsupported(t!("corregir ni reorganizar código")));
        }
        let is_extensions: Vec<_> = helpers.iter().map(|helper| (Arc::clone(&helper.client), helper.is_extensions)).collect();
        let offered = ask_all(&helpers, |client, _| {
            let (range, near) = (range.clone(), near.clone());
            async move {
                let actions = client.code_actions(&range, &near).await?;
                Ok((client, actions))
            }
        })?;
        let from = |client: &Arc<LspClient>| is_extensions.iter().any(|(other, is_extensions)| *is_extensions && Arc::ptr_eq(other, client));
        let mut actions: Vec<_> = offered
            .into_iter()
            .flat_map(|(client, actions)| {
                let is_extension = from(&client);
                actions.into_iter().map(move |action| (Arc::clone(&client), is_extension, action))
            })
            .collect();
        // Como en VS Code: primero las correcciones, y entre ellas la recomendada.
        actions.sort_by_key(|(_, _, action)| (!action.kind.starts_with("quickfix"), action.kind.starts_with("source"), !action.is_preferred));
        let shown = actions.iter().map(|(_, _, action)| CodeActionDto {
            title: action.title.clone(),
            kind: action.kind.clone(),
            is_preferred: action.is_preferred,
        });
        let shown = shown.collect();
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.offered_actions = Some(OfferedActions { doc_id, revision, actions });
        Ok(shown)
    }

    /// Hace la que está en ese puesto de las últimas que se ofrecieron.
    pub fn lsp_apply_code_action(&self, doc_id: u64, index: u32) -> Result<WorkspaceChangeDto, ValCodeError> {
        // También los demás documentos: puede cambiar varios.
        let Asked { helpers, .. } = self.ask_at_cursor(doc_id, true, "codeAction")?;
        let known = self.revisions();
        let (client, is_extension, action) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let is_same = |offered: &&OfferedActions| {
                offered.doc_id == doc_id && guard.docs.get(&doc_id).is_some_and(|entry| entry.doc.text_revision() == offered.revision)
            };
            let offered = guard.offered_actions.as_ref().filter(is_same).ok_or_else(text_moved_on)?;
            offered.actions.get(index as usize).cloned().ok_or_else(text_moved_on)?
        };
        let runtime = &helpers[0].runtime;
        // Un servidor cumple su orden y dice qué hay que cambiar. Una extensión cuenta con que sus cambios
        // ya estén hechos cuando le llega la suya, y ahí puede pedir cualquier cosa.
        let (files, command) = if is_extension {
            runtime.block_on(client.code_action_steps(&action)).map_err(failed)?
        } else {
            (runtime.block_on(client.code_action_edits(&action)).map_err(failed)?, None)
        };
        let mut change = self.apply_everywhere(files, &known, &self.closed_files()?, helpers.first(), Afterwards::Save)?;
        change.then = command.map(|(command, arguments)| ExtensionCallDto { command, arguments: arguments.to_string() });
        Ok(change)
    }

    /// Si lo que se acaba de teclear pide enseñar los parámetros de una llamada.
    pub fn signature_opens(&self, doc_id: u64, typed: String) -> bool {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let Some(entry) = guard.docs.get(&doc_id).filter(|entry| guard.settings.of(&entry.language_id).parameter_hints) else { return false };
        let opens = |triggers: &[String]| !typed.is_empty() && triggers.iter().any(|trigger| typed.ends_with(trigger.as_str()));
        let of_extensions = guard.live_host().zip(entry.doc.file_path()).map(|(host, path)| host.signature_triggers(path));
        opens(&entry.signature_triggers) || opens(&of_extensions.unwrap_or_default())
    }

    /// Los parámetros de la llamada que hay en el cursor, o nada si no está dentro de ninguna.
    pub fn lsp_signature_help(&self, doc_id: u64) -> Option<SignatureHelpDto> {
        let Asked { helpers, line, col_utf16, .. } = self.ask_at_cursor(doc_id, false, "signatureHelp").ok()?;
        let found = ask_all(&helpers, |client, path| async move { client.signature_help(&path, line, col_utf16).await }).ok()?;
        found.into_iter().flatten().next().map(SignatureHelpDto::from)
    }

    /// Da formato al documento. Devuelve cuántos cambios hizo.
    pub fn lsp_format_document(&self, doc_id: u64) -> Result<u32, ValCodeError> {
        self.format(doc_id, None)
    }

    /// Si ese documento puede cambiar justo antes de guardarse, porque hay que darle formato y alguien
    /// sabe, o porque alguna extensión quiere retocarlo.
    pub fn formats_on_save(&self, doc_id: u64) -> bool {
        self.wants_format(doc_id) || self.has_save_listeners()
    }

    /// Da formato antes de guardar y deja que las extensiones lo retoquen. Quien tarde o falle no impide
    /// guardar. Devuelve si cambió algo.
    pub fn format_before_saving(&self, doc_id: u64) -> bool {
        let is_formatted = self.wants_format(doc_id) && self.format(doc_id, Some(FORMAT_ON_SAVE_WAIT)).is_ok_and(|changes| changes > 0);
        self.let_extensions_edit_before_saving(doc_id) || is_formatted
    }
}

/// Quien sabe cambiar nombres.
fn renamer(helpers: &[DocumentServer]) -> Result<&DocumentServer, ValCodeError> {
    helpers.iter().find(|helper| helper.client.has_rename()).ok_or_else(|| unsupported(t!("cambiar nombres")))
}

/// Qué se hace con un documento sin cambios pendientes después de cambiarlo.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Afterwards {
    /// Se guarda: si no, el proyecto quedaría a medias en el disco.
    Save,
    Leave,
}

impl ValCodeEngine {
    fn wants_format(&self, doc_id: u64) -> bool {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).filter(|entry| guard.settings.of(&entry.language_id).format_on_save);
        entry.is_some_and(|entry| entry.lsp_opened || guard.extensions_offer(entry, "formatting"))
    }

    /// Los cambios que pide una extensión por su cuenta. Lo abierto queda sin guardar.
    pub(crate) fn apply_for_extensions(&self, files: Vec<LspFileEdits>, known: &HashMap<u64, u64>) -> Result<WorkspaceChangeDto, ValCodeError> {
        self.apply_everywhere(files, known, &self.closed_files()?, None, Afterwards::Leave)
    }

    /// Pone al día a quienes atienden `feature` y les señala el cursor. Con `everything`, también con los
    /// demás documentos abiertos: lo que respondan habla de todos.
    fn ask_at_cursor(&self, doc_id: u64, everything: bool, feature: &str) -> Result<Asked, ValCodeError> {
        if everything {
            let others: Vec<u64> = {
                let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                guard.docs.iter().filter(|(id, entry)| **id != doc_id && entry.lsp_opened).map(|(id, _)| *id).collect()
            };
            for other in others {
                self.language_server(other, None)?;
            }
        }
        let helpers = self.helpers(doc_id, feature)?;
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound { detail: doc_id.to_string() })?;
        let (line, col, text) = caret(&entry.doc);
        Ok(Asked { helpers, line: line as u32, col_utf16: utf16_len(&text[..col]), text, col, revision: entry.doc.text_revision() })
    }

    pub(crate) fn revisions(&self) -> HashMap<u64, u64> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.docs.iter().map(|(id, entry)| (*id, entry.doc.text_revision())).collect()
    }

    /// Le da a `owner`, uno de los que atienden ese documento, una orden suya, y hace los cambios que pida.
    pub(crate) fn run_on_server(&self, doc_id: u64, owner: &Arc<LspClient>, name: &str, arguments: Value) -> Result<WorkspaceChangeDto, ValCodeError> {
        let Asked { helpers, .. } = self.ask_at_cursor(doc_id, true, "codeLens")?;
        let server = helpers.iter().find(|helper| Arc::ptr_eq(&helper.client, owner)).ok_or_else(text_moved_on)?;
        let known = self.revisions();
        let files = server.runtime.block_on(server.client.command_edits(name, arguments)).map_err(failed)?;
        self.apply_everywhere(files, &known, &self.closed_files()?, Some(server), Afterwards::Save)
    }

    /// Unos sitios con el texto de su línea.
    pub(crate) fn places(&self, found: Vec<LspRange>) -> Result<Vec<ReferenceDto>, ValCodeError> {
        Ok(self.with_previews(found, &self.closed_files()?))
    }

    fn closed_files(&self) -> Result<TermuxFiles, ValCodeError> {
        let (runtime, agent) = self.require_agent()?;
        Ok(TermuxFiles { runtime, agent })
    }

    /// Le añade a cada sitio su línea. De los archivos que no se pueden leer, solo queda el sitio.
    fn with_previews(&self, found: Vec<LspRange>, closed: &dyn ClosedFiles) -> Vec<ReferenceDto> {
        let root = self.state.lock().unwrap_or_else(|p| p.into_inner()).workspace_root.clone().unwrap_or_default();
        let mut shown = Vec::with_capacity(found.len());
        for file in found.chunk_by(|a, b| a.path == b.path) {
            let path = &file[0].path;
            let open = {
                let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                guard.doc_at(path).map(|id| guard.docs[&id].doc.rope().clone())
            };
            let rope = open.unwrap_or_else(|| closed.read(path).map(|(text, _)| text.into()).unwrap_or_default());
            shown.extend(file.iter().map(|at| {
                let line = rope.get_line(at.start_line as usize).map(|line| line.to_string()).unwrap_or_default();
                let end = if at.end_line == at.start_line { at.end_col_utf16 } else { utf16_len(&line) };
                let (preview, name_start, name_end) = preview_of(&line, at.start_col_utf16, end);
                ReferenceDto {
                    path: path.clone(),
                    relative_path: strip_root_prefix(path, root.trim_end_matches('/')),
                    line: at.start_line,
                    col_utf16: at.start_col_utf16,
                    preview,
                    name_start,
                    name_end,
                }
            }));
        }
        shown
    }

    /// Hace los cambios de `files`, todos o, si algo no cuadra antes de empezar, ninguno. `known` es la
    /// revisión que tenía cada documento abierto al preguntar.
    fn apply_everywhere(
        &self,
        mut files: Vec<LspFileEdits>,
        known: &HashMap<u64, u64>,
        closed: &dyn ClosedFiles,
        server: Option<&DocumentServer>,
        afterwards: Afterwards,
    ) -> Result<WorkspaceChangeDto, ValCodeError> {
        files.retain(|file| !file.edits.is_empty());
        let mut change = WorkspaceChangeDto {
            files: files.len() as u32,
            changes: files.iter().map(|file| file.edits.len() as u32).sum(),
            documents: Vec::new(),
            then: None,
        };
        let is_open = |path: &str| self.state.lock().unwrap_or_else(|p| p.into_inner()).doc_at(path).is_some();
        // Primero se prepara todo: si uno no se puede leer, no se ha tocado nada.
        let mut ready = Vec::new();
        for file in files.iter().filter(|file| !is_open(&file.path)) {
            let (text, mtime_ns) = closed.read(&file.path)?;
            let mut doc = Document::from_str(0, &text);
            doc.apply_line_col_edits(&edits_of(&file.edits), now_unix_ms());
            ready.push((file.path.clone(), mtime_ns, doc.full_text()));
        }

        let mut were_saved = Vec::new();
        {
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let open: Vec<(u64, &LspFileEdits)> = files.iter().filter_map(|file| Some((guard.doc_at(&file.path)?, file))).collect();
            let has_moved = open.iter().any(|(id, _)| known.get(id) != Some(&guard.docs[id].doc.text_revision()));
            if has_moved || open.len() + ready.len() != files.len() {
                return Err(text_moved_on());
            }
            let EngineState { ref ts_registry, ref mut docs, .. } = *guard;
            for (id, file) in open {
                let Some(entry) = docs.get_mut(&id) else { continue };
                if afterwards == Afterwards::Save && !entry.doc.is_dirty() {
                    were_saved.push(id);
                }
                entry.doc.finish_composing_text();
                entry.doc.apply_edits_elsewhere(&edits_of(&file.edits), now_unix_ms());
                sync_syntax_incremental(ts_registry, entry);
                change.documents.push(id);
            }
        }

        let mut written = Vec::new();
        for (path, mtime_ns, text) in ready {
            if let Err(e) = closed.write(&path, mtime_ns, text.clone()) {
                let detail = t!("{0}. Los demás archivos sí cambiaron: deshaz en los abiertos o repite el cambio.", e);
                return Err(agent_error(detail));
            }
            written.push((path, text));
        }
        // Si no se puede, sigue abierto con su punto de «sin guardar».
        for id in were_saved {
            let _ = self.save_document(id);
        }
        let paths: Vec<String> = written.iter().map(|(path, _)| path.clone()).collect();
        if !paths.is_empty() {
            self.tell_files(&paths, FileChange::Changed);
        }
        if let Some(server) = server.filter(|server| !written.is_empty() && !server.is_extensions) {
            let _ = server.runtime.block_on(server.client.files_changed(&paths));
            let (client, files) = (Arc::clone(&server.client), self.read_by(server, written));
            server.runtime.spawn(async move { client.read_again(files).await });
        }
        Ok(change)
    }

    /// Los que son de un lenguaje del que se ocupa ese servidor.
    fn read_by(&self, server: &DocumentServer, files: Vec<(String, String)>) -> Vec<ChangedFile> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let language_of = |path: &str, text: &str| guard.languages.by_id(guard.languages.detect(path, text.lines().next()));
        let command_of = |path: &str, text: &str| Some(language_of(path, text)?.lsp.as_ref()?.command.clone());
        let command = guard.doc_at(&server.path).and_then(|id| guard.languages.by_id(&guard.docs[&id].language_id)?.lsp.as_ref());
        let Some(command) = command.map(|lsp| lsp.command.clone()) else { return Vec::new() };
        let of_this_server = files.into_iter().filter(|(path, text)| command_of(path, text).as_ref() == Some(&command));
        of_this_server
            .filter_map(|(path, text)| {
                let language_id = vscode_id(&language_of(&path, &text)?.id).to_owned();
                Some(ChangedFile { path, language_id, text })
            })
            .collect()
    }

    fn format(&self, doc_id: u64, wait: Option<Duration>) -> Result<u32, ValCodeError> {
        let not_found = || ValCodeError::DocumentNotFound { detail: doc_id.to_string() };
        // Quien instala un formateador quiere el suyo antes que el del servidor de lenguaje.
        let server = match self.extensions_for(doc_id, "formatting") {
            Some(extensions) => extensions,
            None => self.language_server(doc_id, None)?,
        };
        let (Indentation { tab_size, insert_spaces }, revision) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let entry = guard.docs.get(&doc_id).ok_or_else(not_found)?;
            (entry.indentation, entry.doc.text_revision())
        };
        let asked = server.client.format_document(&server.path, tab_size.into(), insert_spaces);
        let edits = server.runtime.block_on(async {
            match wait {
                Some(wait) => tokio::time::timeout(wait, asked).await.unwrap_or(Err(core_lsp::LspError::Timeout)),
                None => asked.await,
            }
        });
        let edits = edits.map_err(failed)?;
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let EngineState { ref ts_registry, ref mut docs, .. } = *guard;
        let entry = docs.get_mut(&doc_id).ok_or_else(not_found)?;
        if entry.doc.text_revision() != revision {
            return Err(text_moved_on());
        }
        if !edits.is_empty() {
            entry.doc.apply_edits_elsewhere(&edits_of(&edits), now_unix_ms());
            sync_syntax_incremental(ts_registry, entry);
        }
        Ok(edits.len() as u32)
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use std::cell::RefCell;
    use std::collections::BTreeMap;

    use core_lsp::LspTextEdit;

    use super::*;

    /// Un disco de mentira que apunta lo que se guarda.
    #[derive(Default)]
    struct FakeDisk(RefCell<BTreeMap<String, String>>);

    impl ClosedFiles for FakeDisk {
        fn read(&self, path: &str) -> Result<(String, u64), ValCodeError> {
            self.0.borrow().get(path).map(|text| (text.clone(), 1)).ok_or_else(|| agent_error(format!("falta {path}")))
        }

        fn write(&self, path: &str, _: u64, text: String) -> Result<(), ValCodeError> {
            self.0.borrow_mut().insert(path.to_owned(), text);
            Ok(())
        }
    }

    fn edit(line: u32, from: u32, to: u32, text: &str) -> LspTextEdit {
        LspTextEdit { start_line: line, start_col_utf16: from, end_line: line, end_col_utf16: to, new_text: text.to_owned() }
    }

    fn file(path: &str, edits: Vec<LspTextEdit>) -> LspFileEdits {
        LspFileEdits { path: path.to_owned(), edits }
    }

    fn text_of(engine: &ValCodeEngine, id: u64) -> String {
        engine.state.lock().unwrap().docs[&id].doc.full_text()
    }

    #[test]
    fn a_change_reaches_open_and_closed_files_or_none() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.rs").to_string_lossy().into_owned();
        std::fs::write(&path, "let total = 1;\nuse(total);\n").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let id = engine.open_file(path.clone()).unwrap().doc_id;
        let disk = FakeDisk::default();
        disk.0.borrow_mut().insert("/ws/b.rs".into(), "a::total;\r\n".into());
        let change = |other: &str| vec![file(&path, vec![edit(0, 4, 9, "suma"), edit(1, 4, 9, "suma")]), file(other, vec![edit(0, 3, 8, "suma")])];

        // Uno que no se puede leer: no cambia nada.
        assert!(engine.apply_everywhere(change("/ws/no.rs"), &engine.revisions(), &disk, None, Afterwards::Save).is_err());
        assert!(text_of(&engine, id).starts_with("let total"));

        // Se escribió algo mientras el servidor pensaba: tampoco.
        let old = engine.revisions();
        engine.apply_action(id, crate::EditorAction::TypeText { text: "\n".into(), timestamp_ms: 1 }).unwrap();
        assert!(engine.apply_everywhere(change("/ws/b.rs"), &old, &disk, None, Afterwards::Save).is_err());
        assert_eq!(disk.0.borrow()["/ws/b.rs"], "a::total;\r\n");
        engine.apply_action(id, crate::EditorAction::Undo).unwrap();

        engine.save_document(id).unwrap();
        let done = engine.apply_everywhere(change("/ws/b.rs"), &engine.revisions(), &disk, None, Afterwards::Save).unwrap();
        assert_eq!(done, WorkspaceChangeDto { files: 2, changes: 3, documents: vec![id], then: None });
        assert_eq!(text_of(&engine, id), "let suma = 1;\nuse(suma);\n");
        assert_eq!(disk.0.borrow()["/ws/b.rs"], "a::suma;\r\n");
        // No tenía cambios pendientes, así que queda guardado; y se deshace de una vez.
        assert_eq!(std::fs::read_to_string(&path).unwrap(), "let suma = 1;\nuse(suma);\n");
        engine.apply_action(id, crate::EditorAction::Undo).unwrap();
        assert_eq!(text_of(&engine, id), "let total = 1;\nuse(total);\n");
    }

    #[test]
    fn a_document_with_unsaved_changes_stays_unsaved() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.rs").to_string_lossy().into_owned();
        std::fs::write(&path, "total\n").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let id = engine.open_file(path.clone()).unwrap().doc_id;
        engine.apply_action(id, crate::EditorAction::TypeText { text: "x ".into(), timestamp_ms: 1 }).unwrap();
        let change = vec![file(&path, vec![edit(0, 2, 7, "suma")])];
        engine.apply_everywhere(change, &engine.revisions(), &FakeDisk::default(), None, Afterwards::Save).unwrap();
        assert_eq!(text_of(&engine, id), "x suma\n");
        assert_eq!(std::fs::read_to_string(&path).unwrap(), "total\n");
        assert!(engine.get_document_meta(id).unwrap().is_dirty);
    }

    #[test]
    fn a_place_shows_its_line_around_the_name() {
        assert_eq!(preview_of("\t\tlet año = 1;\r\n", 6, 9), ("let año = 1;".into(), 4, 7));
        assert_eq!(preview_of("😀 x", 3, 4), ("😀 x".into(), 3, 4));
        let long = format!("{}aquí{}", "-".repeat(500), "-".repeat(500));
        let (shown, start, end) = preview_of(&long, 500, 504);
        assert_eq!((shown.chars().count(), start, end), (PREVIEW_CHARS, PREVIEW_LEAD as u32, PREVIEW_LEAD as u32 + 4));
        // El servidor puede hablar de una línea que ya no está.
        assert_eq!(preview_of("", 7, 9), (String::new(), 0, 0));
    }

    #[test]
    fn references_are_grouped_and_read_from_the_editor_first() {
        let engine = ValCodeEngine::new().unwrap();
        engine.load_settings(None, Some("/ws/".into()), false);
        let disk = FakeDisk::default();
        disk.0.borrow_mut().insert("/ws/src/b.rs".into(), "x\n  total()\n".into());
        let at = |path: &str, line: u32, from: u32| LspRange { path: path.into(), start_line: line, start_col_utf16: from, end_line: line, end_col_utf16: from + 5 };
        let shown = engine.with_previews(vec![at("/ws/src/b.rs", 1, 2), at("/otra/c.rs", 3, 0)], &disk);
        assert_eq!((shown[0].relative_path.as_str(), shown[0].preview.as_str(), shown[0].name_start, shown[0].name_end), ("src/b.rs", "total()", 0, 5));
        assert_eq!((shown[1].relative_path.as_str(), shown[1].preview.as_str()), ("/otra/c.rs", ""));
    }

    #[test]
    fn the_word_under_the_cursor() {
        assert_eq!(word_at("a.total()", 4), Some("total"));
        assert_eq!(word_at("a.total()", 7), Some("total"));
        assert_eq!(word_at("a + b", 2), None);
    }

    #[test]
    fn without_a_server_it_says_so_and_saving_goes_on() {
        let engine = ValCodeEngine::new().unwrap();
        let id = engine.open_scratch("a.rs".into(), "fn a() {}\n".into(), None).unwrap().doc_id;
        assert!(engine.lsp_references(id).is_err() && engine.lsp_rename(id, "b".into()).is_err() && engine.lsp_code_actions(id, true).is_err());
        assert!(engine.lsp_code_actions(id, false).unwrap().is_empty());
        assert!(engine.lsp_apply_code_action(id, 0).is_err());
        assert!(engine.lsp_signature_help(id).is_none() && !engine.signature_opens(id, "(".into()) && !engine.format_before_saving(id));
    }

    /// Con un agente como el de Termux, en este mismo equipo.
    pub(crate) fn engine_with_agent() -> Arc<ValCodeEngine> {
        let engine = ValCodeEngine::new().unwrap();
        let key_hex = engine.termux_generate_session_hex().unwrap();
        let key = core_protocol::decode_hex(&key_hex).unwrap();
        let (port, wait_port) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            tokio::runtime::Runtime::new().unwrap().block_on(async move {
                let listener = termux_agent::server::bind_loopback_sync(0).unwrap();
                port.send(listener.local_addr().unwrap().port()).unwrap();
                let _ = termux_agent::server::serve_listener(listener, key, None, None).await;
            });
        });
        engine.termux_connect_agent(wait_port.recv().unwrap(), key_hex).unwrap();
        engine
    }

    #[test]
    #[ignore = "necesita clangd en el PATH"]
    fn a_real_server_knows_the_closed_files_it_renamed() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        let file = |name: &str, text: &str| {
            std::fs::write(root.join(name), text).unwrap();
            root.join(name).to_string_lossy().into_owned()
        };
        let command = |name: &str| format!(r#"{{ "directory": {root:?}, "file": "{name}", "command": "clang -c {name}" }}"#);
        file("compile_commands.json", &format!("[{}, {}]", command("main.c"), command("util.c")));
        file("util.h", "#pragma once\nint suma(int a, int b);\n");
        file("util.c", "#include \"util.h\"\nint suma(int a, int b) { return a + b; }\n");
        let main = file("main.c", "#include \"util.h\"\nint main(void) { return suma(1, 2); }\n");

        let engine = engine_with_agent();
        let id = engine.termux_open_file(main).unwrap().doc_id;
        engine.lsp_sync_document(id, root.to_string_lossy().into_owned());
        let click = crate::EditorAction::ClickAt { line: 1, visual_col: 26, extend: false, add_cursor: false, click_count: 1 };
        engine.apply_action(id, click).unwrap();
        let places = || {
            let found = engine.lsp_references(id).unwrap();
            found.iter().map(|at| at.path.rsplit('/').next().unwrap().to_owned()).collect::<Vec<_>>()
        };
        let everywhere = ["main.c", "util.c", "util.h"];
        let wait_until_found = || {
            for _ in 0..50 {
                if places() == everywhere {
                    break;
                }
                std::thread::sleep(Duration::from_millis(100));
            }
            assert_eq!(places(), everywhere);
        };
        wait_until_found();
        assert_eq!(engine.lsp_rename(id, "total".into()).unwrap().files, 3);
        wait_until_found();
        assert_eq!(engine.lsp_rename(id, "suma".into()).unwrap().files, 3);
    }

    /// Con un servidor de verdad: `cargo test -p uniffi-bridge -- --ignored real_server`.
    #[test]
    #[ignore = "necesita typescript-language-server en el PATH"]
    fn a_real_server_renames_fixes_and_formats() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().canonicalize().unwrap();
        let file = |name: &str, text: &str| {
            std::fs::write(root.join(name), text).unwrap();
            root.join(name).to_string_lossy().into_owned()
        };
        file("tsconfig.json", r#"{ "compilerOptions": { "strict": true, "target": "es2022", "module": "es2022", "moduleResolution": "bundler" } }"#);
        let sums = file("suma.ts", "export function suma(a: number, b: number): number {\n    return a + b;\n}\n");
        let closed = file("uso.ts", "import { suma } from \"./suma\";\nconsole.log(suma(1, 2));\n");
        let named = file("nombre.ts", "const nota = 1; // nota\nconsole.log(nota);\n");
        let broken = file("roto.ts", "const   x=suma(1, 2);\n");

        let engine = engine_with_agent();
        let open = |path: &str| {
            let id = engine.termux_open_file(path.to_owned()).unwrap().doc_id;
            engine.lsp_sync_document(id, root.to_string_lossy().into_owned());
            id
        };
        let click = |id: u64, line: u32, visual_col: u32| {
            let click = crate::EditorAction::ClickAt { line, visual_col, extend: false, add_cursor: false, click_count: 1 };
            engine.apply_action(id, click).unwrap();
        };

        // La palabra del comentario no es ese nombre.
        let id = open(&named);
        click(id, 1, 13);
        assert!(engine.fetch_occurrences(id) && engine.show_occurrences(id));
        let frame = crate::tests::frame_with_wrap(&engine, id, 0, 0);
        assert_eq!(frame.highlights.iter().map(|it| (it.rect.row, it.rect.start_cell)).collect::<Vec<_>>(), [(0, 6), (1, 12)]);

        let id = open(&sums);
        click(id, 0, 18);
        // Lo que tarda como poco una persona en pedirlo: el servidor ya dijo que está leyendo el proyecto.
        std::thread::sleep(Duration::from_millis(700));
        let places = engine.lsp_references(id).unwrap();
        assert_eq!(places.iter().map(|at| at.relative_path.rsplit('/').next().unwrap()).collect::<Vec<_>>(), ["suma.ts", "uso.ts", "uso.ts"]);
        assert_eq!(engine.lsp_rename_target(id).unwrap(), "suma");
        let change = engine.lsp_rename(id, "total".into()).unwrap();
        assert_eq!((change.files, change.changes, change.documents), (2, 3, vec![id]));
        assert_eq!(std::fs::read_to_string(&closed).unwrap(), "import { total } from \"./suma\";\nconsole.log(total(1, 2));\n");
        assert!(std::fs::read_to_string(&sums).unwrap().starts_with("export function total("));
        engine.lsp_sync_document(id, root.to_string_lossy().into_owned());

        let id = open(&broken);
        engine.apply_action(id, crate::EditorAction::ClickAt { line: 0, visual_col: 10, extend: false, add_cursor: false, click_count: 2 }).unwrap();
        engine.apply_action(id, crate::EditorAction::InsertText { text: "total".into(), timestamp_ms: 1 }).unwrap();
        engine.lsp_sync_document(id, root.to_string_lossy().into_owned());
        let has_error = || engine.lsp_get_diagnostics().iter().any(|found| found.path == broken);
        for _ in 0..100 {
            if has_error() {
                break;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
        let fixes = engine.lsp_code_actions(id, false).unwrap();
        let import = fixes.iter().position(|fix| fix.title.contains("import")).unwrap_or_else(|| panic!("{fixes:?}"));
        engine.lsp_apply_code_action(id, import as u32).unwrap();
        assert!(text_of(&engine, id).starts_with("import { total } from \"./suma\";\n"), "{}", text_of(&engine, id));
        assert!(engine.lsp_format_document(id).unwrap() > 0);
        assert!(text_of(&engine, id).ends_with("const x = total(1, 2);\n"), "{}", text_of(&engine, id));

        let line = text_of(&engine, id).lines().position(|line| line.starts_with("const")).unwrap() as u32;
        click(id, line, 16);
        assert!(engine.signature_opens(id, "(".into()));
        let help = engine.lsp_signature_help(id).unwrap();
        let signature = &help.signatures[help.active as usize];
        let active: Vec<u16> = signature.label.encode_utf16().skip(signature.active_start as usize).take((signature.active_end - signature.active_start) as usize).collect();
        assert_eq!((signature.label.as_str(), String::from_utf16(&active).unwrap().as_str()), ("total(a: number, b: number): number", "a: number"));
    }
}
