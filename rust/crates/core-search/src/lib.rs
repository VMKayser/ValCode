//! Los archivos de un proyecto: cuáles se enseñan, la lista de «Ir a archivo» y la búsqueda. Lo usan la
//! app con lo que puede leer ella y el agente con lo de Termux.

use core_protocol::{ExcludeRule, GrepFileMatch, GrepLineMatch, GrepSearchReq};
use globset::{GlobBuilder, GlobMatcher, GlobSet, GlobSetBuilder};
use ignore::{DirEntry, WalkBuilder};
use std::fs;
use std::path::Path;

/// Uno mayor no lo escribió nadie a mano.
const MAX_SEARCHED_BYTES: u64 = 2 * 1024 * 1024;
const MAX_LINE_BYTES: usize = 240;

/// Lo que no se enseña ni se busca, como `files.exclude` de VS Code.
#[derive(Default)]
pub struct Excluded {
    globs: GlobSet,
    /// Los que dependen de que haya otro archivo al lado, y cómo se llama.
    with_sibling: Vec<(GlobMatcher, String)>,
}

impl Excluded {
    /// Una regla mal escrita no esconde nada y no estropea las demás.
    pub fn new(rules: &[ExcludeRule]) -> Self {
        let mut globs = GlobSetBuilder::new();
        let mut with_sibling = Vec::new();
        for rule in rules {
            let Ok(glob) = GlobBuilder::new(&rule.glob).literal_separator(true).build() else { continue };
            match &rule.when {
                Some(name) => with_sibling.push((glob.compile_matcher(), name.clone())),
                None => {
                    globs.add(glob);
                }
            }
        }
        Self { globs: globs.build().unwrap_or_default(), with_sibling }
    }

    /// `relative` es desde la raíz del proyecto; `has_sibling` dice si al lado hay algo con ese nombre.
    pub fn hides(&self, relative: &Path, has_sibling: impl Fn(&str) -> bool) -> bool {
        self.globs.is_match(relative)
            || self.with_sibling.iter().any(|(glob, name)| {
                let stem = relative.file_stem().unwrap_or_default().to_string_lossy();
                glob.is_match(relative) && has_sibling(&name.replace("$(basename)", &stem))
            })
    }
}

/// Los archivos bajo `root` en orden, sin entrar en lo que esconden `rules` ni en lo que ignora git.
fn files_under(root: &Path, rules: &[ExcludeRule]) -> impl Iterator<Item = DirEntry> {
    let excluded = Excluded::new(rules);
    let base = root.to_path_buf();
    WalkBuilder::new(root)
        .hidden(false)
        .sort_by_file_name(|a, b| a.cmp(b))
        .filter_entry(move |entry| {
            let relative = entry.path().strip_prefix(&base).unwrap_or(entry.path());
            entry.depth() == 0 || !excluded.hides(relative, |name| entry.path().with_file_name(name).exists())
        })
        .build()
        .flatten()
        .filter(|entry| entry.file_type().is_some_and(|kind| kind.is_file()))
}

/// Las rutas de los archivos bajo `root`, relativas a él.
pub fn list_files(root: &str, rules: &[ExcludeRule], max_files: usize) -> Vec<String> {
    files_under(Path::new(root), rules)
        .filter_map(|entry| Some(entry.path().strip_prefix(root).ok()?.to_string_lossy().into_owned()))
        .take(max_files)
        .collect()
}

/// Las líneas que contienen lo que se busca.
pub fn search(request: &GrepSearchReq) -> Vec<GrepFileMatch> {
    let mut found = Vec::new();
    let mut left = request.max_results.max(1) as usize;
    if request.query.is_empty() {
        return found;
    }
    let lowercase = request.query.to_lowercase();
    let is_hit = |line: &str| {
        if request.case_sensitive { line.contains(&request.query) } else { line.to_lowercase().contains(&lowercase) }
    };
    for entry in files_under(Path::new(&request.root), &request.exclude) {
        if left == 0 {
            break;
        }
        if !entry.metadata().is_ok_and(|meta| meta.len() <= MAX_SEARCHED_BYTES) {
            continue;
        }
        let Ok(text) = fs::read_to_string(entry.path()) else { continue };
        let matches: Vec<GrepLineMatch> = text
            .lines()
            .enumerate()
            .filter(|(_, line)| is_hit(line))
            .take(left)
            .map(|(at, line)| GrepLineMatch { line_number: at as u32 + 1, line_text: clipped(line).to_owned() })
            .collect();
        left -= matches.len();
        if !matches.is_empty() {
            found.push(GrepFileMatch { path: entry.path().to_string_lossy().into_owned(), matches });
        }
    }
    found
}

fn clipped(line: &str) -> &str {
    let mut end = line.len().min(MAX_LINE_BYTES);
    while !line.is_char_boundary(end) {
        end -= 1;
    }
    &line[..end]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rule(glob: &str) -> ExcludeRule {
        ExcludeRule { glob: glob.to_owned(), when: None }
    }

    #[test]
    fn globs_mean_what_they_mean_in_vs_code() {
        let hidden = |glob: &str, path: &str| Excluded::new(&[rule(glob)]).hides(Path::new(path), |_| false);
        for (glob, path) in [
            ("**/.git", ".git"),
            ("**/.git", "sub/.git"),
            ("**/*.pyc", "a/b/c.pyc"),
            ("*.log", "uno.log"),
            ("dist", "dist"),
            ("**/{build,out}", "app/out"),
            ("docs/**/*.pdf", "docs/a/b.pdf"),
        ] {
            assert!(hidden(glob, path), "{glob} esconde {path}");
        }
        for (glob, path) in [("**/.git", ".gitignore"), ("*.log", "sub/uno.log"), ("dist", "app/dist"), ("**/{sin cerrar", "a")] {
            assert!(!hidden(glob, path), "{glob} no esconde {path}");
        }
    }

    #[test]
    fn a_rule_can_depend_on_the_file_next_to_it() {
        let rules = [ExcludeRule { glob: "**/*.js".into(), when: Some("$(basename).ts".into()) }];
        let excluded = Excluded::new(&rules);
        let has = |name: &str| name == "uno.ts";
        assert!(excluded.hides(Path::new("src/uno.js"), has) && !excluded.hides(Path::new("src/dos.js"), has));
    }

    #[test]
    fn listing_and_searching_leave_out_the_same() {
        let dir = tempfile::tempdir().unwrap();
        for (name, text) in [
            (".git/config", "hola"),
            (".env", "hola"),
            ("node_modules/x/index.js", "hola"),
            ("src/uno.ts", "Hola\nnada\n hola ñ"),
            ("src/uno.js", "hola"),
            ("src/dos.js", "adiós"),
        ] {
            let path = dir.path().join(name);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, text).unwrap();
        }
        let root = dir.path().to_string_lossy().into_owned();
        let sibling = ExcludeRule { glob: "**/*.js".into(), when: Some("$(basename).ts".into()) };
        let exclude = vec![rule("**/.git"), rule("**/node_modules"), sibling];
        assert_eq!(list_files(&root, &exclude, 10), [".env", "src/dos.js", "src/uno.ts"]);
        assert_eq!(list_files(&root, &exclude, 2).len(), 2);

        let request = |max_results, case_sensitive| GrepSearchReq {
            root: root.clone(),
            query: "hola".into(),
            regex: false,
            case_sensitive,
            max_results,
            exclude: exclude.clone(),
        };
        let lines = |request| {
            let files = search(&request);
            files.into_iter().flat_map(|file| file.matches).map(|hit| (hit.line_number, hit.line_text)).collect::<Vec<_>>()
        };
        assert_eq!(lines(request(10, false)), [(1, "hola".into()), (1, "Hola".into()), (3, " hola ñ".into())]);
        assert_eq!(lines(request(10, true)).len(), 2);
        assert_eq!(lines(request(2, false)).len(), 2);
        assert_eq!(clipped(&"ñ".repeat(200)).len(), 240);
        assert_eq!(clipped(&format!("a{}", "ñ".repeat(200))).len(), 239);
    }
}
