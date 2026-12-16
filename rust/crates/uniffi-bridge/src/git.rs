//! Parseo de `git status --porcelain=v2 --branch` y diff unificado para marcas en el gutter.

use std::collections::HashMap;
use std::path::Path;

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
}

pub fn parse_git_status_porcelain_v2(workspace_root: &str, stdout: &str) -> ParsedGitStatus {
    let mut out = ParsedGitStatus {
        is_repo: true,
        branch: "HEAD".to_string(),
        ..Default::default()
    };

    let root = Path::new(workspace_root);
    for line in stdout.lines() {
        if let Some(head) = line.strip_prefix("# branch.head ") {
            out.branch = if head == "(detached)" {
                "detached HEAD".to_string()
            } else {
                head.trim().to_string()
            };
        } else if let Some(ab) = line.strip_prefix("# branch.ab ") {
            for part in ab.split_whitespace() {
                if let Some(a) = part.strip_prefix('+') {
                    out.ahead = a.parse().unwrap_or(0);
                } else if let Some(b) = part.strip_prefix('-') {
                    out.behind = b.parse().unwrap_or(0);
                }
            }
        } else if let Some(rest) = line.strip_prefix("1 ") {
            // `1 XY sub mH mI mW hH hI path` -> 8 campos antes de `path`.
            let fields: Vec<&str> = rest.splitn(8, ' ').collect();
            if fields.len() == 8 {
                push_tracked_entry(&mut out, root, fields[0], fields[7]);
            }
        } else if let Some(rest) = line.strip_prefix("2 ") {
            // `2 XY sub mH mI mW hH hI Xscore newPath\toldPath` -> 9 campos antes de paths.
            let fields: Vec<&str> = rest.splitn(9, ' ').collect();
            if fields.len() == 9 {
                let rel_path = fields[8].split('\t').next().unwrap_or(fields[8]);
                push_tracked_entry(&mut out, root, fields[0], rel_path);
            }
        } else if let Some(untracked_path) = line.strip_prefix("? ") {
            let rel = untracked_path.trim().to_string();
            let full = root.join(&rel).to_string_lossy().into_owned();
            out.untracked.push(ParsedGitFile {
                rel_path: rel,
                full_path: full,
                status_code: "??".to_string(),
            });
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
        let raw = "\
# branch.oid abc123
# branch.head feature/lsp
# branch.upstream origin/feature/lsp
# branch.ab +2 -1
1 M. N... 100644 100644 100644 aaa bbb src/lib.rs
1 .M N... 100644 100644 100644 aaa bbb src/main.rs
1 MM N... 100644 100644 100644 aaa bbb Cargo.toml
? nuevo.py
";
        let st = parse_git_status_porcelain_v2("/ws", raw);
        assert!(st.is_repo);
        assert_eq!(st.branch, "feature/lsp");
        assert_eq!(st.ahead, 2);
        assert_eq!(st.behind, 1);
        assert_eq!(st.staged.len(), 2);
        assert_eq!(st.unstaged.len(), 2);
        assert_eq!(st.untracked.len(), 1);
        assert_eq!(st.untracked[0].rel_path, "nuevo.py");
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
}
