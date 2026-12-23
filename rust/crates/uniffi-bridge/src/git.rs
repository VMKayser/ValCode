//! Parseo de `git status` y del diff unificado para marcas en el gutter.

use std::collections::HashMap;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedGitFile {
    pub rel_path: String,
    pub full_path: String,
    pub status_code: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedGitStatus {
    pub is_repo: bool,
    pub branch: String,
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
pub const STATUS_ARGS: [&str; 5] = ["status", "--porcelain=v2", "--branch", "-z", "--ignored=matching"];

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
        is_repo: true,
        branch: "HEAD".to_string(),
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
                push_tracked_entry(&mut out, root, fields[0], fields[7]);
            }
        } else if let Some(rest) = entry.strip_prefix("2 ") {
            // `2 XY sub mH mI mW hH hI Xscore path`, y aparte el camino que tenía antes.
            let fields: Vec<&str> = rest.splitn(9, ' ').collect();
            entries.next();
            if fields.len() == 9 {
                push_tracked_entry(&mut out, root, fields[0], fields[8]);
            }
        } else if let Some(rest) = entry.strip_prefix("u ") {
            // `u XY sub m1 m2 m3 mW h1 h2 h3 path`: un conflicto por resolver.
            if let Some(rel) = rest.splitn(10, ' ').nth(9) {
                out.unstaged.push(ParsedGitFile {
                    rel_path: rel.to_string(),
                    full_path: full_path(rel),
                    status_code: "U".to_string(),
                });
            }
        } else if let Some(rel) = entry.strip_prefix("? ") {
            out.untracked.push(ParsedGitFile {
                rel_path: rel.to_string(),
                full_path: full_path(rel),
                status_code: "??".to_string(),
            });
        } else if let Some(rel) = entry.strip_prefix("! ") {
            out.ignored.push(full_path(rel));
        }
    }
    out
}

fn push_tracked_entry(out: &mut ParsedGitStatus, root: &Path, xy: &str, rel: &str) {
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
        });
    }
    if wt != '.' {
        out.unstaged.push(ParsedGitFile {
            rel_path: rel.to_string(),
            full_path: full,
            status_code: wt.to_string(),
        });
    }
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
        assert!(st.is_repo);
        assert_eq!((st.branch.as_str(), st.ahead, st.behind), ("feature/lsp", 2, 1));
        let shown = |files: &[ParsedGitFile]| files.iter().map(|f| format!("{} {}", f.status_code, f.full_path)).collect::<Vec<_>>();
        assert_eq!(shown(&st.staged), ["M /repo/src/lib.rs", "M /repo/Cargo.toml", "R /repo/nuevo.rs"]);
        assert_eq!(
            shown(&st.unstaged),
            ["M /repo/año nuevo/piñata [1].rs", "M /repo/Cargo.toml", "U /repo/con conflicto.rs"]
        );
        assert_eq!(shown(&st.untracked), ["?? /repo/nuevo.py"]);
        assert_eq!(st.unstaged[0].rel_path, "año nuevo/piñata [1].rs");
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
    fn a_folder_inside_a_repository_sees_and_stages_its_files() {
        let dir = tempfile::tempdir().unwrap();
        let app = dir.path().join("app");
        std::fs::create_dir(&app).unwrap();
        std::fs::write(dir.path().join(".gitignore"), "*.log\n").unwrap();
        for name in ["piñata [1].py", "p.py", "a.log"] {
            std::fs::write(app.join(name), "x = 1\n").unwrap();
        }
        let git = std::process::Command::new("git").args(["init", "-q"]).current_dir(dir.path()).status();
        if !git.is_ok_and(|status| status.success()) {
            return; // Sin Git no hay nada que comprobar.
        }
        let engine = crate::ValCodeEngine::new().unwrap();
        let folder = app.to_string_lossy().into_owned();
        engine.git_stage(folder.clone(), "app/piñata [1].py".into()).unwrap();
        let status = engine.git_status(folder.clone());
        let paths = |files: Vec<crate::GitFileChangeDto>| files.into_iter().map(|file| file.full_path).collect::<Vec<_>>();
        assert!(status.is_repo);
        assert_eq!(paths(status.staged), [format!("{folder}/piñata [1].py")]);
        assert!(paths(status.untracked).contains(&format!("{folder}/p.py")));
        assert_eq!(status.ignored, [format!("{folder}/a.log")]);

        engine.git_unstage(folder.clone(), "app/piñata [1].py".into()).unwrap();
        assert!(engine.git_status(folder).staged.is_empty());
    }
}
