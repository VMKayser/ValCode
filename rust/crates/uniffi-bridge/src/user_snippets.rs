//! Los fragmentos de código que escribe el usuario: `snippets/`, junto a su `settings.json`, y el
//! `.vscode` del proyecto.

use crate::{write_file_safely, EngineState, ValCodeEngine, ValCodeError};
use core_l10n::{t, t_later, tr};
use core_languages::vscode_id;
use core_syntax::{ContributedFile, SnippetSource};
use std::fs;
use std::path::{Path, PathBuf};

const SHARED_EXTENSION: &str = "code-snippets";
const OF_USER: &str = t_later!("Fragmento de código del usuario");
const OF_WORKSPACE: &str = t_later!("Fragmento de código del área de trabajo");

/// Un archivo de fragmentos que ya existe, o el que tendría un lenguaje que aún no lo tiene.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SnippetFileDto {
    /// El nombre del lenguaje, o el del archivo si vale para varios.
    pub label: String,
    /// El identificador del lenguaje, o de quién es el archivo.
    pub detail: String,
    /// Vacía si todavía no existe.
    pub path: String,
    /// Como lo llama VS Code; vacío si el archivo no es de uno solo.
    pub language_id: String,
}

fn files_in(dir: &Path, extension: &str) -> Vec<PathBuf> {
    let found = fs::read_dir(dir).into_iter().flatten().flatten().map(|entry| entry.path());
    let mut found: Vec<PathBuf> = found.filter(|path| path.is_file() && path.extension().is_some_and(|ext| ext == extension)).collect();
    found.sort();
    found
}

fn stem_of(path: &Path) -> String {
    path.file_stem().unwrap_or_default().to_string_lossy().into_owned()
}

fn template(language: Option<&str>) -> String {
    let (what, scope, about) = match language {
        Some(name) => (t!("tus fragmentos de código para {0}", name), "", ""),
        None => (
            t!("tus fragmentos de código").to_owned(),
            "\t// \t\"scope\": \"javascript,typescript\",\n",
            t!("\t// «scope» dice en qué lenguajes salen, separados por comas; sin él, salen en todos.\n"),
        ),
    };
    let help = t!(
        "\t// Escribe aquí {0}. Cada uno lleva un nombre, un prefijo, un cuerpo y una descripción.\n\
         \t// El prefijo es lo que escribes para llamarlo, y el cuerpo, lo que inserta: $1 y $2 son los sitios por los que pasa\n\
         \t// el tabulador, $0 es donde queda el cursor al final y {1} trae un texto ya escrito.\n",
        what,
        t!("${1:nombre}")
    );
    let (example, title, about_example) = (t!("Ejemplo:"), t!("Escribir en la consola"), t!("Escribe algo en la consola"));
    format!(
        "{{\n{help}{about}\
         \t// {example}\n\
         \t// \"{title}\": {{\n{scope}\
         \t// \t\"prefix\": \"log\",\n\
         \t// \t\"body\": [\n\
         \t// \t\t\"console.log('$1');\",\n\
         \t// \t\t\"$2\"\n\
         \t// \t],\n\
         \t// \t\"description\": \"{about_example}\"\n\
         \t// }}\n}}\n"
    )
}

impl EngineState {
    fn workspace_snippets_dir(&self) -> Option<PathBuf> {
        self.workspace_root.as_deref().filter(|_| !self.is_workspace_in_termux).map(|root| Path::new(root).join(".vscode"))
    }

    pub(crate) fn is_snippet_file(&self, path: &str) -> bool {
        let dir = Path::new(path).parent();
        dir.is_some() && (dir == self.snippets_dir.as_deref() || (path.ends_with(SHARED_EXTENSION) && dir == self.workspace_snippets_dir().as_deref()))
    }

    /// Vuelve a leer qué archivos hay; su contenido se lee cuando haga falta.
    pub(crate) fn reload_user_snippets(&mut self) {
        let source = |path: PathBuf, language: Option<String>, origin: &str| SnippetSource {
            language,
            file: ContributedFile::Path(path),
            origin: origin.to_owned(),
        };
        let mut found = Vec::new();
        if let Some(dir) = &self.snippets_dir {
            found.extend(files_in(dir, "json").into_iter().map(|path| {
                let language = stem_of(&path);
                source(path, Some(language), tr(OF_USER))
            }));
            found.extend(files_in(dir, SHARED_EXTENSION).into_iter().map(|path| source(path, None, tr(OF_USER))));
        }
        if let Some(dir) = self.workspace_snippets_dir() {
            found.extend(files_in(&dir, SHARED_EXTENSION).into_iter().map(|path| source(path, None, tr(OF_WORKSPACE))));
        }
        self.snippets.set_user(found);
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// Los archivos de fragmentos que hay y, detrás, los lenguajes que aún no tienen el suyo.
    pub fn list_snippet_files(&self) -> Vec<SnippetFileDto> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let names: Vec<(&str, &str)> = guard.languages.all().iter().map(|language| (vscode_id(&language.id), language.name.as_str())).collect();
        let name_of = |id: &str| names.iter().find(|(known, _)| *known == id).map_or_else(|| id.to_owned(), |(_, name)| (*name).to_owned());
        let shared = |path: PathBuf, detail: &str| SnippetFileDto {
            label: stem_of(&path),
            detail: detail.to_owned(),
            path: path.to_string_lossy().into_owned(),
            language_id: String::new(),
        };
        let mut found = Vec::new();
        if let Some(dir) = &guard.snippets_dir {
            found.extend(files_in(dir, "json").into_iter().map(|path| {
                let id = stem_of(&path);
                SnippetFileDto { label: name_of(&id), detail: id.clone(), path: path.to_string_lossy().into_owned(), language_id: id }
            }));
            found.extend(files_in(dir, SHARED_EXTENSION).into_iter().map(|path| shared(path, "global")));
        }
        if let Some(dir) = guard.workspace_snippets_dir() {
            found.extend(files_in(&dir, SHARED_EXTENSION).into_iter().map(|path| shared(path, "proyecto")));
        }
        let mut missing: Vec<SnippetFileDto> = names
            .iter()
            .filter(|(id, _)| found.iter().all(|file| file.language_id != *id))
            .map(|(id, name)| SnippetFileDto { label: (*name).to_owned(), detail: (*id).to_owned(), path: String::new(), language_id: (*id).to_owned() })
            .collect();
        missing.sort_by_key(|file| file.label.to_lowercase());
        found.extend(missing);
        found
    }

    /// Crea un archivo de fragmentos con un ejemplo comentado, si no existe, y devuelve su ruta. Con
    /// `language_id` es el de ese lenguaje; si no, uno llamado `name` para varios.
    pub fn create_snippet_file(&self, language_id: String, name: String, in_workspace: bool) -> Result<String, ValCodeError> {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let fail = |detail: String| ValCodeError::IoError { detail };
        let is_shared = language_id.is_empty();
        let dir = if is_shared && in_workspace { guard.workspace_snippets_dir() } else { guard.snippets_dir.clone() };
        let dir = dir.ok_or_else(|| fail(t!("no hay dónde guardar los fragmentos de código").to_owned()))?;
        let name = name.trim().trim_end_matches(SHARED_EXTENSION).trim_end_matches('.');
        let stem = if is_shared { name } else { language_id.as_str() };
        if stem.is_empty() || stem.starts_with('.') || stem.contains(['/', '\\', '\0']) {
            return Err(fail(t!("«{0}» no sirve como nombre de archivo", stem)));
        }
        let path = dir.join(format!("{stem}.{}", if is_shared { SHARED_EXTENSION } else { "json" }));
        if !path.exists() {
            let language = guard.languages.all().iter().find(|language| vscode_id(&language.id) == language_id).map(|language| language.name.clone());
            let text = template(if is_shared { None } else { Some(language.as_deref().unwrap_or(&language_id)) });
            fs::create_dir_all(&dir).and_then(|()| write_file_safely(&path, text.as_bytes())).map_err(|e| fail(e.to_string()))?;
            guard.reload_user_snippets();
        }
        Ok(path.to_string_lossy().into_owned())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::suggest::SuggestTrigger;

    #[test]
    fn files_are_created_listed_and_used() {
        let dir = tempfile::tempdir().unwrap();
        let project = dir.path().join("proyecto");
        fs::create_dir_all(&project).unwrap();
        let engine = ValCodeEngine::new().unwrap();
        engine.load_settings(Some(dir.path().join("settings.json").to_string_lossy().into_owned()), Some(project.to_string_lossy().into_owned()), false);
        let listed = engine.list_snippet_files();
        assert!(listed.iter().all(|file| file.path.is_empty()));
        assert!(listed.iter().any(|file| file.language_id == "shellscript") && listed.iter().any(|file| file.label == "Python"));

        let ours = engine.create_snippet_file("shellscript".into(), String::new(), false).unwrap();
        let shared = engine.create_snippet_file(String::new(), " mio.code-snippets".into(), true).unwrap();
        assert!(ours.ends_with("/snippets/shellscript.json") && shared.ends_with("/proyecto/.vscode/mio.code-snippets"));
        for bad in ["", "../x", "a/b", "."] {
            assert!(engine.create_snippet_file(String::new(), bad.into(), false).is_err(), "{bad}");
        }
        for path in [&ours, &shared] {
            let text = fs::read_to_string(path).unwrap();
            assert_eq!(core_syntax::json_check::check(&text, true), Default::default(), "{text}");
            // El ejemplo, sin comentar, tiene que valer.
            let example = text.split("Ejemplo:\n").nth(1).unwrap().replace("\t// ", "").replace("// ", "");
            let example = core_syntax::json_check::check(&format!("{{{example}"), true);
            assert!(example.problems.is_empty() && example.properties.len() == 1, "{example:?}");
        }
        let first: Vec<_> = engine.list_snippet_files().into_iter().take(2).map(|file| (file.label, file.detail)).collect();
        assert_eq!(first, [("Shell Script".to_owned(), "shellscript".to_owned()), ("mio".to_owned(), "proyecto".to_owned())]);

        // Al guardar uno sale ya entre las sugerencias, aunque el archivo tenga un error más abajo.
        let doc = engine.open_file(ours).unwrap().doc_id;
        assert_eq!(engine.get_document_meta(doc).unwrap().language_id, "json");
        let text = "{ \"Saludo\": { \"prefix\": \"zsaluda\", \"body\": \"echo hola\" }, \"x\" }";
        engine.apply_action(doc, crate::EditorAction::SelectAll).unwrap();
        engine.apply_action(doc, crate::EditorAction::TypeText { text: text.to_owned(), timestamp_ms: 1 }).unwrap();
        engine.save_document(doc).unwrap();
        let script = engine.open_scratch("a.sh".into(), "zsal".into(), None).unwrap().doc_id;
        engine.jump_to_location(script, 0, 4).unwrap();
        let shown = engine.suggest(script, SuggestTrigger::Invoked).unwrap();
        assert_eq!(shown.items[0].label, "zsaluda");
    }
}
