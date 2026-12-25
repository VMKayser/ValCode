//! Los errores de un JSON abierto, sin servidor de lenguaje, como los da VS Code recién instalado.

use crate::{EngineState, ValCodeEngine};
use core_buffer::encoding::line_byte_to_utf16;
use core_lsp::{Finder, LspDiagnostic};
use core_syntax::json_check::{check, JsonProblem};
use core_syntax::jsonc::allows_comments;
use core_syntax::settings_check::check_settings;
use ropey::Rope;
use std::path::Path;
use std::sync::Arc;

/// Uno mayor no lo escribió nadie a mano, y revisarlo con cada tecla costaría.
const MAX_CHECKED_BYTES: usize = 1024 * 1024;

const ERROR: u8 = 1;
const WARNING: u8 = 2;

fn diagnostic(path: &str, rope: &Rope, problem: JsonProblem) -> LspDiagnostic {
    let place = |byte: usize| {
        let line = rope.byte_to_line(byte.min(rope.len_bytes()));
        let col = line_byte_to_utf16(rope.line(line), byte - rope.line_to_byte(line)).map_or(0, |col| col.0);
        (line as u32, col)
    };
    let ((line, start_col_utf16), (end_line, end_col_utf16)) = (place(problem.range.start), place(problem.range.end));
    LspDiagnostic {
        path: path.to_owned(),
        line,
        start_col_utf16,
        end_line,
        // Donde falta algo no hay nada que subrayar: se marca una letra.
        end_col_utf16: if problem.range.is_empty() { end_col_utf16 + 1 } else { end_col_utf16 },
        severity: if problem.is_warning { WARNING } else { ERROR },
        message: problem.message,
        source: Some("json".to_owned()),
        ..LspDiagnostic::default()
    }
}

impl EngineState {
    /// Si en ese JSON valen los comentarios y las comas finales.
    pub(crate) fn is_lenient_json(&self, path: &str) -> bool {
        let is_snippet_file = self.snippets_dir.as_deref().is_some_and(|dir| Path::new(path).parent() == Some(dir));
        is_snippet_file || self.settings_files.is_settings_file(path) || allows_comments(path)
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Revisa un documento JSON, si no lo hace ya un servidor. Devuelve si cambió lo que se sabía de él.
    pub fn check_document(&self, doc_id: u64) -> bool {
        let (path, rope, is_lenient, extensions, manager) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(entry) = guard.docs.get(&doc_id) else { return false };
            let Some(path) = entry.doc.file_path().map(str::to_owned) else { return false };
            let is_settings = guard.settings_files.is_settings_file(&path);
            let is_ours = entry.language_id == "json" && (is_settings || !entry.lsp_opened) && entry.doc.rope().len_bytes() <= MAX_CHECKED_BYTES;
            if !is_ours {
                return guard.lsp_manager.diagnostics().set(Finder::ValCode, &path, Vec::new());
            }
            let extensions = is_settings.then(|| Arc::clone(&guard.extension_settings));
            (path.clone(), entry.doc.rope().clone(), guard.is_lenient_json(&path), extensions, Arc::clone(&guard.lsp_manager))
        };
        let text = rope.to_string();
        let found = match extensions {
            Some(extensions) => check_settings(&text, &extensions),
            None => check(&text, is_lenient),
        };
        let found = found.problems.into_iter().map(|problem| diagnostic(&path, &rope, problem)).collect();
        manager.diagnostics().set(Finder::ValCode, &path, found)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::EditorAction;
    use std::fs;

    #[test]
    fn json_is_checked_without_a_server() {
        let dir = tempfile::tempdir().unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let settings = dir.path().join("settings.json");
        engine.load_settings(Some(settings.to_string_lossy().into_owned()), Some(dir.path().to_string_lossy().into_owned()), false);
        let open = |name: &str, text: &str| {
            fs::write(dir.path().join(name), text).unwrap();
            engine.open_file(dir.path().join(name).to_string_lossy().into_owned()).unwrap().doc_id
        };
        let told = || engine.lsp_get_diagnostics().into_iter().map(|d| (d.line, d.start_col_utf16, d.end_col_utf16, d.severity)).collect::<Vec<_>>();

        let doc = open("datos.json", "{\n  \"ñ𝄞\": 1, // no\n  \"b\": 2\n}\n");
        assert!(engine.check_document(doc) && !engine.check_document(doc));
        assert_eq!(told(), [(1, 12, 17, ERROR)]);
        engine.jump_to_location(doc, 1, 10).unwrap();
        engine.apply_action(doc, EditorAction::DeleteLines { timestamp_ms: 1 }).unwrap();
        assert!(engine.check_document(doc) && told().is_empty());

        // En la configuración valen los comentarios, y se mira también lo que dice cada ajuste.
        let doc = open("settings.json", "{\n  // sí\n  \"editor.fontSize\": \"x\",\n  \"editor.tabSize\": 2\n  \"a\": 1,\n}\n");
        assert!(engine.check_document(doc));
        assert_eq!(told(), [(4, 2, 3, ERROR), (2, 21, 24, WARNING)]);
        engine.close_document(doc);
        assert!(told().is_empty());

        let doc = open("uno.rs", "{");
        assert!(!engine.check_document(doc));
    }
}
