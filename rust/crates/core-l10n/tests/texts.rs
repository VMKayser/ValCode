//! Todo lo que se enseña a una persona tiene que poder traducirse: aquí se compara el código con la tabla.

use std::collections::{BTreeMap, BTreeSet};
use std::path::{Path, PathBuf};

fn repo() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("../../..").canonicalize().expect("la raíz del repositorio")
}

fn files(dir: &Path, extension: &str, found: &mut Vec<PathBuf>) {
    for entry in std::fs::read_dir(dir).expect("se puede leer el repositorio").flatten() {
        let path = entry.path();
        if path.is_dir() {
            files(&path, extension, found);
        } else if path.extension().is_some_and(|ext| ext == extension) {
            found.push(path);
        }
    }
}

/// Los textos entre comillas de un archivo y lo que hay justo delante de cada uno. Se salta los comentarios.
fn literals(source: &str) -> Vec<(String, String)> {
    let chars: Vec<char> = source.chars().collect();
    let starts = |at: usize, what: &str| what.chars().enumerate().all(|(n, c)| chars.get(at + n) == Some(&c));
    let mut found = Vec::new();
    let mut code = String::new();
    let mut at = 0;
    while at < chars.len() {
        if starts(at, "//") {
            while at < chars.len() && chars[at] != '\n' {
                at += 1;
            }
        } else if starts(at, "/*") {
            while at < chars.len() && !starts(at, "*/") {
                at += 1;
            }
            at += 2;
        } else if starts(at, "\"\"\"") {
            at += 3;
            while at < chars.len() && !starts(at, "\"\"\"") {
                at += 1;
            }
            at += 3;
        } else if starts(at, "r#\"") {
            while at < chars.len() && !starts(at, "\"#") {
                at += 1;
            }
            at += 2;
        } else if chars[at] == '\'' && (chars.get(at + 2) == Some(&'\'') || chars.get(at + 1) == Some(&'\\')) {
            at += 2;
            while at < chars.len() && chars[at] != '\'' {
                at += 1;
            }
            at += 1;
        } else if chars[at] == '"' {
            let mut text = String::new();
            at += 1;
            while at < chars.len() && chars[at] != '"' {
                if chars[at] != '\\' {
                    text.push(chars[at]);
                    at += 1;
                    continue;
                }
                at += 2;
                match chars.get(at - 1) {
                    Some('n') => text.push('\n'),
                    Some('t') => text.push('\t'),
                    Some('r') => text.push('\r'),
                    Some('u') => {
                        let hex: String = chars[at..].iter().skip_while(|c| **c == '{').take_while(|c| c.is_ascii_hexdigit()).take(4).collect();
                        at += hex.len() + if chars.get(at) == Some(&'{') { 2 } else { 0 };
                        text.extend(u32::from_str_radix(&hex, 16).ok().and_then(char::from_u32));
                    }
                    Some('\n') => {
                        while chars.get(at).is_some_and(|c| c.is_whitespace()) {
                            at += 1;
                        }
                    }
                    Some(other) => text.push(*other),
                    None => {}
                }
            }
            at += 1;
            // Kotlin parte un texto largo en varios unidos con «+».
            let joined = code.trim_end().ends_with('+') && code.trim_end().trim_end_matches('+').trim().is_empty();
            match found.last_mut() {
                Some((_, last)) if joined => String::push_str(last, &text),
                _ => found.push((code.trim_end().to_owned(), text)),
            }
            code.clear();
        } else {
            code.push(chars[at]);
            at += 1;
        }
    }
    found
}

/// Cada texto que el código pide traducir, con el archivo donde está.
fn wanted() -> BTreeMap<String, PathBuf> {
    let mut wanted = BTreeMap::new();
    let mut kotlin = Vec::new();
    files(&repo().join("android/app/src/main/kotlin"), "kt", &mut kotlin);
    let mut rust = Vec::new();
    files(&repo().join("rust/crates"), "rs", &mut rust);
    let calls = |before: &str, names: &[&str]| {
        names.iter().any(|name| before.strip_suffix(name).is_some_and(|rest| !rest.ends_with(|c: char| c.is_alphanumeric() || c == '_')))
    };
    for (paths, names) in [(kotlin, ["t(", "tLater("]), (rust, ["t!(", "t_later!("])] {
        for path in paths {
            if path.components().any(|part| part.as_os_str() == "core-l10n") {
                continue;
            }
            let source = std::fs::read_to_string(&path).expect("código en UTF-8");
            for (before, text) in literals(&source) {
                assert!(!text.ends_with("${t("), "{}: un texto dentro de otro no se puede traducir: usa un hueco", path.display());
                if calls(&before, &names) {
                    wanted.insert(text, path.clone());
                }
            }
        }
    }
    wanted
}

fn holes(text: &str) -> BTreeSet<char> {
    let chars: Vec<char> = text.chars().collect();
    chars.windows(3).filter(|w| w[0] == '{' && w[1].is_ascii_digit() && w[2] == '}').map(|w| w[1]).collect()
}

#[test]
fn every_text_has_its_translation_and_nothing_is_left_over() {
    let wanted = wanted();
    assert!(wanted.len() > 1_000, "solo se encontraron {} textos", wanted.len());
    let english = core_l10n::texts(core_l10n::FALLBACK).expect("l10n/en.json");
    let missing: Vec<_> = wanted.iter().filter(|(text, _)| !english.contains_key(*text)).collect();
    assert!(missing.is_empty(), "sin traducir en l10n/en.json: {missing:#?}");
    let unused: Vec<_> = english.keys().filter(|text| !wanted.contains_key(*text)).collect();
    assert!(unused.is_empty(), "el código ya no los usa, quítalos de l10n/en.json: {unused:#?}");
}

#[test]
fn a_translation_keeps_the_same_holes() {
    for (id, _) in core_l10n::NAMES {
        for (text, translated) in core_l10n::texts(id).into_iter().flatten() {
            assert_eq!(holes(text), holes(translated), "{id}: {text}");
        }
    }
}
