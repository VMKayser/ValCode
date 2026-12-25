//! Parseo de `git status` y del diff unificado para marcas en el gutter.

use core_l10n::t;
use std::collections::HashMap;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedGitFile {
    pub rel_path: String,
    pub full_path: String,
    pub status_code: String,
    /// Cómo se llamaba antes, si se renombró o se copió.
    pub original_path: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedGitStatus {
    pub branch: String,
    /// La rama del servidor a la que se suben los cambios; vacío si no tiene.
    pub upstream: String,
    pub has_commits: bool,
    pub ahead: u32,
    pub behind: u32,
    pub staged: Vec<ParsedGitFile>,
    pub unstaged: Vec<ParsedGitFile>,
    pub untracked: Vec<ParsedGitFile>,
    /// Lo que `.gitignore` deja fuera. De una carpeta entera solo viene ella, acabada en `/`.
    pub ignored: Vec<String>,
}

/// Argumentos de `git status`. Con `-z` los nombres llegan tal cual: sin él, uno con ñ o tildes llega
/// entre comillas y con códigos.
/// Lo nuevo se cuenta archivo a archivo, para poder abrirlo y prepararlo por separado.
pub const STATUS_ARGS: [&str; 6] = ["status", "--porcelain=v2", "--branch", "-z", "--ignored=matching", "-uall"];

/// La raíz del repositorio en el que está la carpeta `folder`. `prefix` es lo que contesta
/// `git rev-parse --show-prefix`: el camino de una a otra.
pub fn repository_root(folder: &str, prefix: &str) -> PathBuf {
    let depth = prefix.split('/').filter(|part| !part.trim().is_empty()).count();
    Path::new(folder).ancestors().nth(depth).unwrap_or(Path::new(folder)).to_owned()
}

/// Cómo nombrarle a Git un archivo por su camino desde la raíz del repositorio, aunque la carpeta abierta
/// sea otra, y sin que corchetes ni asteriscos signifiquen nada.
pub fn exact_path(rel_path: &str) -> String {
    format!(":(top,literal){rel_path}")
}

/// Lee la salida de [`STATUS_ARGS`]. Git da los caminos desde `root`, la raíz del repositorio.
pub fn parse_git_status(root: &Path, stdout: &str) -> ParsedGitStatus {
    let mut out = ParsedGitStatus {
        branch: "HEAD".to_string(),
        has_commits: true,
        ..Default::default()
    };
    let full_path = |rel: &str| root.join(rel).to_string_lossy().into_owned();
    let mut entries = stdout.split('\0');
    while let Some(entry) = entries.next() {
        if let Some(head) = entry.strip_prefix("# branch.head ") {
            out.branch = if head == "(detached)" {
                "detached HEAD".to_string()
            } else {
                head.trim().to_string()
            };
        } else if entry == "# branch.oid (initial)" {
            out.has_commits = false;
        } else if let Some(upstream) = entry.strip_prefix("# branch.upstream ") {
            out.upstream = upstream.to_string();
        } else if let Some(ab) = entry.strip_prefix("# branch.ab ") {
            for part in ab.split_whitespace() {
                if let Some(a) = part.strip_prefix('+') {
                    out.ahead = a.parse().unwrap_or(0);
                } else if let Some(b) = part.strip_prefix('-') {
                    out.behind = b.parse().unwrap_or(0);
                }
            }
        } else if let Some(rest) = entry.strip_prefix("1 ") {
            // `1 XY sub mH mI mW hH hI path` -> 7 campos antes de `path`.
            let fields: Vec<&str> = rest.splitn(8, ' ').collect();
            if fields.len() == 8 {
                push_tracked_entry(&mut out, root, fields[0], fields[7], None);
            }
        } else if let Some(rest) = entry.strip_prefix("2 ") {
            // `2 XY sub mH mI mW hH hI Xscore path`, y aparte el camino que tenía antes.
            let fields: Vec<&str> = rest.splitn(9, ' ').collect();
            let original = entries.next();
            if fields.len() == 9 {
                push_tracked_entry(&mut out, root, fields[0], fields[8], original);
            }
        } else if let Some(rest) = entry.strip_prefix("u ") {
            // `u XY sub m1 m2 m3 mW h1 h2 h3 path`: un conflicto por resolver.
            if let Some(rel) = rest.splitn(10, ' ').nth(9) {
                out.unstaged.push(ParsedGitFile {
                    rel_path: rel.to_string(),
                    full_path: full_path(rel),
                    status_code: "U".to_string(),
                    original_path: None,
                });
            }
        } else if let Some(rel) = entry.strip_prefix("? ") {
            out.untracked.push(ParsedGitFile {
                rel_path: rel.to_string(),
                full_path: full_path(rel),
                status_code: "??".to_string(),
                original_path: None,
            });
        } else if let Some(rel) = entry.strip_prefix("! ") {
            out.ignored.push(full_path(rel));
        }
    }
    out
}

fn push_tracked_entry(out: &mut ParsedGitStatus, root: &Path, xy: &str, rel: &str, original: Option<&str>) {
    let bytes = xy.as_bytes();
    if bytes.len() < 2 {
        return;
    }
    let idx = bytes[0] as char;
    let wt = bytes[1] as char;
    let full = root.join(rel).to_string_lossy().into_owned();

    if idx != '.' {
        out.staged.push(ParsedGitFile {
            rel_path: rel.to_string(),
            full_path: full.clone(),
            status_code: idx.to_string(),
            original_path: original.filter(|_| matches!(idx, 'R' | 'C')).map(str::to_owned),
        });
    }
    if wt != '.' {
        out.unstaged.push(ParsedGitFile {
            rel_path: rel.to_string(),
            full_path: full,
            status_code: wt.to_string(),
            original_path: original.filter(|_| matches!(wt, 'R' | 'C')).map(str::to_owned),
        });
    }
}

/// Una rama de este repositorio, o del servidor si aún no se ha traído aquí.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedBranch {
    pub name: String,
    pub is_remote: bool,
    pub is_current: bool,
    /// Cuándo se hizo su último commit, en segundos desde 1970.
    pub last_commit: i64,
    pub subject: String,
}

pub const BRANCH_ARGS: [&str; 5] = [
    "for-each-ref",
    "--sort=-committerdate",
    "--format=%(refname)%00%(symref)%00%(HEAD)%00%(committerdate:unix)%00%(contents:subject)",
    "refs/heads",
    "refs/remotes",
];

/// Lee la salida de [`BRANCH_ARGS`]: primero la actual, luego las de aquí y después las que solo están
/// en el servidor.
pub fn parse_branches(stdout: &str) -> Vec<ParsedBranch> {
    let mut branches: Vec<ParsedBranch> = stdout
        .lines()
        .filter_map(|line| {
            let mut fields = line.splitn(5, '\0');
            let refname = fields.next()?;
            // `origin/HEAD` solo señala a otra.
            if !fields.next()?.is_empty() {
                return None;
            }
            let is_current = fields.next()? == "*";
            let last_commit = fields.next()?.parse().unwrap_or(0);
            let subject = fields.next().unwrap_or_default().to_owned();
            let (name, is_remote) = match refname.strip_prefix("refs/heads/") {
                Some(name) => (name, false),
                None => (refname.strip_prefix("refs/remotes/")?, true),
            };
            Some(ParsedBranch { name: name.to_owned(), is_remote, is_current, last_commit, subject })
        })
        .collect();
    let local: std::collections::HashSet<String> = branches.iter().filter(|b| !b.is_remote).map(|b| b.name.clone()).collect();
    branches.retain(|b| !b.is_remote || b.name.split_once('/').is_none_or(|(_, name)| !local.contains(name)));
    branches.sort_by_key(|b| (!b.is_current, b.is_remote));
    branches
}

/// El nombre que Git aceptaría para una rama escrita a mano: VS Code también cambia los espacios por guiones.
pub fn branch_name(typed: &str) -> String {
    let dashed = typed.split_whitespace().collect::<Vec<_>>().join("-");
    dashed.trim_start_matches('-').to_owned()
}

/// Un texto como una sola palabra para la shell.
pub fn shell_word(text: &str) -> String {
    format!("'{}'", text.replace('\'', "'\\''"))
}

/// La carpeta que crea `git clone` para una dirección.
pub fn clone_folder(url: &str) -> Option<&str> {
    let name = url.trim().trim_end_matches('/').rsplit(['/', ':']).next()?;
    let name = name.strip_suffix(".git").unwrap_or(name);
    (!name.is_empty() && name != "." && name != "..").then_some(name)
}

/// Por qué falló una orden de Git.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GitFailure {
    /// El servidor pide entrar. Es el de GitHub si `is_github`, que se resuelve con su programa.
    NeedsLogin { is_github: bool },
    NeedsIdentity,
    NeedsRemote,
    Conflicts,
    Other(String),
}

/// Explica en cristiano lo que contestó Git (en inglés: ver `LANGUAGE` en las órdenes).
pub fn explain_failure(stdout: &str, stderr: &str) -> GitFailure {
    let says = |text: &str| stderr.contains(text) || stdout.contains(text);
    let other = |text: &str| GitFailure::Other(text.to_owned());
    if ["could not read Username", "could not read Password", "Authentication failed", "Permission denied (publickey", "Host key verification failed"]
        .into_iter()
        .any(says)
    {
        return GitFailure::NeedsLogin { is_github: stderr.contains("https://github.com") };
    }
    if says("Please tell me who you are") || says("unable to auto-detect email address") {
        return GitFailure::NeedsIdentity;
    }
    if says("CONFLICT (") || says("you have unmerged files") || says("because you have unmerged paths") {
        return GitFailure::Conflicts;
    }
    if says("No configured push destination") || says("does not appear to be a git repository") {
        return GitFailure::NeedsRemote;
    }
    if says("cannot run ssh") {
        return other(t!("Falta SSH en Termux. Instálalo con «pkg install openssh»."));
    }
    if says("cannot change to") {
        return other(t!("Termux no puede entrar en esta carpeta."));
    }
    if says("Could not resolve host") || says("Could not resolve hostname") || says("Network is unreachable") {
        return other(t!("No hay conexión con el servidor."));
    }
    if says("[rejected]") || says("non-fast-forward") {
        return other(t!("En el servidor hay cambios que aquí no están. Bájalos antes de subir los tuyos."));
    }
    if says("would be overwritten by merge") || says("cannot pull with rebase: You have unstaged changes") {
        return other(t!("Bajar cambiaría archivos que tienes sin confirmar. Confírmalos o descártalos antes."));
    }
    if says("would be overwritten by checkout") {
        return other(t!("Cambiar de rama pisaría cambios que tienes sin confirmar. Confírmalos o descártalos antes."));
    }
    if says("nothing to commit") || says("nothing added to commit") {
        return other(t!("No hay cambios que confirmar."));
    }
    if says("Repository not found") {
        return other(t!("No existe ese repositorio, o tu cuenta no puede verlo."));
    }
    if says("already exists and is not an empty directory") {
        return other(t!("Ya hay una carpeta con ese nombre."));
    }
    if says("is not a valid branch name") {
        return other(t!("Ese nombre no vale para una rama."));
    }
    if says("a branch named") && says("already exists") {
        return other(t!("Ya hay una rama con ese nombre."));
    }
    // Lo que Git destaca; si no, su última línea.
    let text = if stderr.trim().is_empty() { stdout } else { stderr };
    let lines = || text.lines().map(str::trim).filter(|line| !line.is_empty());
    let told = lines().find_map(|line| line.strip_prefix("fatal: ").or_else(|| line.strip_prefix("error: ")));
    GitFailure::Other(told.or_else(|| lines().next_back()).unwrap_or(t!("Git no dijo qué falló.")).to_owned())
}

/// La carpeta en la que Git no confía por ser de otro dueño, como las del almacenamiento compartido.
pub fn untrusted_folder(stderr: &str) -> Option<&str> {
    let (_, rest) = stderr.split_once("detected dubious ownership in repository at '")?;
    rest.split_once('\'').map(|(folder, _)| folder)
}

/// Convierte la salida de `git diff -U0 HEAD -- <file>` a un mapa `line_0based -> marcador`:
/// `1` = línea agregada, `2` = línea modificada, `3` = eliminación en esa frontera.
pub fn parse_unified_diff_markers(diff_stdout: &str) -> HashMap<u32, u8> {
    let mut markers = HashMap::new();
    for line in diff_stdout.lines() {
        let Some(after_at) = line.strip_prefix("@@ ") else {
            continue;
        };
        let Some(end_at) = after_at.find(" @@") else {
            continue;
        };
        let hunk = &after_at[..end_at];
        let mut parts = hunk.split_whitespace();
        let Some(old_part) = parts.next() else { continue };
        let Some(new_part) = parts.next() else { continue };

        let (_, old_count) = parse_hunk_range(old_part.trim_start_matches('-'));
        let (new_start_1, new_count) = parse_hunk_range(new_part.trim_start_matches('+'));

        if new_count == 0 {
            let marker_line = new_start_1.saturating_sub(1);
            markers.entry(marker_line).or_insert(3u8);
        } else if old_count == 0 {
            let first = new_start_1.saturating_sub(1);
            for offset in 0..new_count {
                markers.insert(first + offset, 1u8);
            }
        } else {
            let first = new_start_1.saturating_sub(1);
            for offset in 0..new_count {
                markers.insert(first + offset, 2u8);
            }
        }
    }
    markers
}

fn parse_hunk_range(raw: &str) -> (u32, u32) {
    if let Some((start_s, count_s)) = raw.split_once(',') {
        let start = start_s.parse::<u32>().unwrap_or(0);
        let count = count_s.parse::<u32>().unwrap_or(1);
        (start, count)
    } else {
        let start = raw.parse::<u32>().unwrap_or(0);
        (start, 1)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_porcelain_v2_branch_and_changes() {
        let raw = [
            "# branch.oid abc123",
            "# branch.head feature/lsp",
            "# branch.upstream origin/feature/lsp",
            "# branch.ab +2 -1",
            "1 M. N... 100644 100644 100644 aaa bbb src/lib.rs",
            "1 .M N... 100644 100644 100644 aaa bbb año nuevo/piñata [1].rs",
            "1 MM N... 100644 100644 100644 aaa bbb Cargo.toml",
            "2 R. N... 100644 100644 100644 aaa bbb R100 nuevo.rs",
            "viejo.rs",
            "u UU N... 100644 100644 100644 100644 aaa bbb ccc con conflicto.rs",
            "? nuevo.py",
            "! node_modules/",
            "",
        ]
        .join("\0");
        let st = parse_git_status(&repository_root("/repo/app/web", "app/web/\n"), &raw);
        assert_eq!((st.upstream.as_str(), st.has_commits), ("origin/feature/lsp", true));
        assert_eq!((st.branch.as_str(), st.ahead, st.behind), ("feature/lsp", 2, 1));
        let shown = |files: &[ParsedGitFile]| files.iter().map(|f| format!("{} {}", f.status_code, f.full_path)).collect::<Vec<_>>();
        assert_eq!(shown(&st.staged), ["M /repo/src/lib.rs", "M /repo/Cargo.toml", "R /repo/nuevo.rs"]);
        assert_eq!(
            shown(&st.unstaged),
            ["M /repo/año nuevo/piñata [1].rs", "M /repo/Cargo.toml", "U /repo/con conflicto.rs"]
        );
        assert_eq!(shown(&st.untracked), ["?? /repo/nuevo.py"]);
        assert_eq!(st.unstaged[0].rel_path, "año nuevo/piñata [1].rs");
        assert_eq!(st.staged[2].original_path.as_deref(), Some("viejo.rs"));
        assert_eq!(st.ignored, ["/repo/node_modules/"]);
        assert_eq!(repository_root("/repo", "\n"), Path::new("/repo"));
    }

    #[test]
    fn parses_unified_diff_hunks_for_add_modify_delete() {
        let diff = "\
@@ -0,0 +1,2 @@
@@ -5,1 +7,1 @@
@@ -10,2 +11,0 @@
";
        let markers = parse_unified_diff_markers(diff);
        assert_eq!(markers.get(&0), Some(&1)); // added
        assert_eq!(markers.get(&1), Some(&1)); // added
        assert_eq!(markers.get(&6), Some(&2)); // modified (1-based line 7 -> 0-based 6)
        assert_eq!(markers.get(&10), Some(&3)); // deleted
    }

    #[test]
    fn branches_come_without_duplicates_and_the_current_one_first() {
        let raw = "refs/remotes/origin/nueva\0\0 \x0050\0Algo nuevo\nrefs/heads/main\0\0 \x0040\0Arreglo\n\
                   refs/heads/feat/x\0\0*\x0030\0Prueba\nrefs/remotes/origin/HEAD\0refs/remotes/origin/main\0 \x0040\0Arreglo\n\
                   refs/remotes/origin/main\0\0 \x0040\0Arreglo\n";
        let shown: Vec<_> = parse_branches(raw).into_iter().map(|b| (b.name, b.is_remote, b.last_commit)).collect();
        assert_eq!(shown, [("feat/x".into(), false, 30), ("main".into(), false, 40), ("origin/nueva".into(), true, 50)]);
        assert_eq!(branch_name("  -mi rama  nueva "), "mi-rama-nueva");
    }

    #[test]
    fn failures_are_explained() {
        let github = "fatal: could not read Username for 'https://github.com': terminal prompts disabled";
        assert_eq!(explain_failure("", github), GitFailure::NeedsLogin { is_github: true });
        assert_eq!(
            explain_failure("", "git@gitlab.com: Permission denied (publickey)."),
            GitFailure::NeedsLogin { is_github: false }
        );
        assert_eq!(explain_failure("CONFLICT (content): Merge conflict in a.txt", ""), GitFailure::Conflicts);
        assert_eq!(explain_failure("", "warning: x\nfatal: algo raro\n"), GitFailure::Other("algo raro".into()));
        let dubious = "fatal: detected dubious ownership in repository at '/storage/emulated/0/web'\nTo add an exception";
        assert_eq!(untrusted_folder(dubious), Some("/storage/emulated/0/web"));
    }

    #[test]
    fn names_from_outside_stay_a_single_word() {
        assert_eq!(shell_word("a'; rm -rf ~"), "'a'\\''; rm -rf ~'");
        assert_eq!(clone_folder("https://github.com/ana/mi-web.git"), Some("mi-web"));
        assert_eq!(clone_folder("git@github.com:ana/mi-web/"), Some("mi-web"));
        assert_eq!(clone_folder("https://ejemplo.com/.."), None);
    }
}
