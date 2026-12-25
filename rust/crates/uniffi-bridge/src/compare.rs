//! Comparación de dos versiones de un archivo, línea a línea y palabra a palabra.
//!
//! Cada versión es un documento del motor que no se enseña en ninguna pestaña: así salen con los mismos
//! colores que en el editor. La interfaz pide solo las filas que se ven.

use core_buffer::ConflictSide;
use core_l10n::t;
use std::ops::Range;
use std::path::Path;

use imara_diff::{Algorithm, Diff, InternedInput};
use ropey::Rope;

use crate::source_control::GitFileChangeDto;
use crate::{StyledSpan, ValCodeEngine, ValCodeError, ViewportQuery};

/// Lo más que contesta el agente de una vez: un archivo así de grande llegaría cortado.
const MAX_BLOB_BYTES: usize = 4 * 1024 * 1024;
/// En un cambio con más líneas no se buscan las palabras que cambiaron.
const MAX_WORD_DIFF_LINES: usize = 400;
/// Columnas que se enseñan de una línea enorme.
const MAX_COLS: u32 = 2_000;

/// Qué dos versiones se comparan.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum CompareSourceDto {
    /// Lo que entrará en el próximo commit, con el último commit.
    Staged { change: GitFileChangeDto },
    /// Lo que hay ahora en el archivo, con lo preparado.
    Unstaged { change: GitFileChangeDto },
    /// Un documento con cambios sin guardar, con su archivo.
    Disk { doc_id: u64 },
    /// Un documento con todos sus conflictos resueltos a favor de un lado, con el otro.
    Conflicts { doc_id: u64 },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ComparisonDto {
    pub id: u64,
    pub left_title: String,
    pub right_title: String,
    /// Filas lado a lado y, aparte, con todo en una columna.
    pub split_rows: u32,
    pub inline_rows: u32,
    /// La fila en la que empieza cada cambio.
    pub split_changes: Vec<u32>,
    pub inline_changes: Vec<u32>,
    pub added: u32,
    pub removed: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ColumnRangeDto {
    pub start_utf16: u32,
    pub end_utf16: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ComparedTextDto {
    pub text: String,
    pub spans: Vec<StyledSpan>,
    /// Las palabras que cambiaron, cuando no es toda la línea.
    pub changed: Vec<ColumnRangeDto>,
}

/// Una fila. Los números de línea empiezan en 0 y faltan en el lado que no la tiene.
#[derive(Debug, Clone, uniffi::Record)]
pub struct ComparedRowDto {
    pub is_changed: bool,
    pub left_line: Option<u32>,
    pub right_line: Option<u32>,
    /// En una sola columna, lo que no cambió viene solo a la derecha.
    pub left: Option<ComparedTextDto>,
    pub right: Option<ComparedTextDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ComparedRowsDto {
    pub rows: Vec<ComparedRowDto>,
    /// Faltan colores por calcular: hay que volver a pedirlas.
    pub is_highlight_pending: bool,
}

/// Líneas seguidas que son iguales en los dos lados, o un cambio.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Block {
    left: Range<u32>,
    right: Range<u32>,
    is_changed: bool,
}

impl Block {
    fn rows(&self, inline: bool) -> u32 {
        let (left, right) = (self.left.len() as u32, self.right.len() as u32);
        if self.is_changed && inline {
            left + right
        } else {
            left.max(right)
        }
    }

    /// Las líneas de cada lado que van en una de sus filas.
    fn row(&self, row: u32, inline: bool) -> (Option<u32>, Option<u32>) {
        let at = |lines: &Range<u32>, row: u32| Some(lines.start + row).filter(|line| *line < lines.end);
        let removed = self.left.len() as u32;
        match (self.is_changed && inline, row.checked_sub(removed)) {
            (true, Some(row)) => (None, at(&self.right, row)),
            (true, None) => (at(&self.left, row), None),
            _ => (at(&self.left, row), at(&self.right, row)),
        }
    }
}

pub(crate) struct Comparison {
    pub(crate) docs: [u64; 2],
    blocks: Vec<Block>,
}

struct Row {
    left: Option<u32>,
    right: Option<u32>,
    /// El cambio del que forma parte.
    change: Option<usize>,
}

impl Comparison {
    fn rows(&self, first: u32, count: u32, inline: bool) -> Vec<Row> {
        let mut rows = Vec::with_capacity(count as usize);
        let mut top = 0;
        for (index, block) in self.blocks.iter().enumerate() {
            let height = block.rows(inline);
            let start = first.saturating_sub(top).min(height);
            for row in start..height {
                if rows.len() == count as usize {
                    return rows;
                }
                let (left, right) = block.row(row, inline);
                rows.push(Row { left, right, change: block.is_changed.then_some(index) });
            }
            top += height;
        }
        rows
    }

    fn total_rows(&self, inline: bool) -> u32 {
        self.blocks.iter().map(|block| block.rows(inline)).sum()
    }

    fn change_rows(&self, inline: bool) -> Vec<u32> {
        let mut top = 0;
        let mut starts = Vec::new();
        for block in &self.blocks {
            if block.is_changed {
                starts.push(top);
            }
            top += block.rows(inline);
        }
        starts
    }
}

/// Las líneas de un documento sin su final: que uno use CRLF y el otro no, no cuenta como cambio.
fn lines_of(rope: &Rope) -> Vec<String> {
    rope.lines().map(|line| line.to_string().trim_end_matches(['\n', '\r']).to_owned()).collect()
}

fn compare_lines(left: &[String], right: &[String]) -> Vec<Block> {
    let mut input = InternedInput::default();
    input.update_before(left.iter().map(String::as_str).map(str::as_bytes));
    input.update_after(right.iter().map(String::as_str).map(str::as_bytes));
    let mut diff = Diff::compute(Algorithm::Histogram, &input);
    diff.postprocess_lines(&input);

    let mut blocks = Vec::new();
    let (mut left_at, mut right_at) = (0, 0);
    let mut keep_until = |blocks: &mut Vec<Block>, left: Range<u32>, right: Range<u32>| {
        if left_at < left.start {
            blocks.push(Block { left: left_at..left.start, right: right_at..right.start, is_changed: false });
        }
        (left_at, right_at) = (left.end, right.end);
    };
    for hunk in diff.hunks() {
        keep_until(&mut blocks, hunk.before.clone(), hunk.after.clone());
        blocks.push(Block { left: hunk.before, right: hunk.after, is_changed: true });
    }
    let (left_end, right_end) = (left.len() as u32, right.len() as u32);
    keep_until(&mut blocks, left_end..left_end, right_end..right_end);
    blocks
}

/// Parte un texto en palabras, espacios y signos sueltos.
fn words(text: &str) -> Vec<&str> {
    let kind = |c: char| match c {
        c if c.is_alphanumeric() || c == '_' => 0,
        ' ' | '\t' => 1,
        _ => 2,
    };
    let mut words = Vec::new();
    let mut start = 0;
    let mut chars = text.char_indices().peekable();
    while let Some((_, c)) = chars.next() {
        let end = chars.peek().map_or(text.len(), |(at, _)| *at);
        if kind(c) == 2 || chars.peek().is_none_or(|(_, next)| kind(*next) != kind(c)) {
            words.push(&text[start..end]);
            start = end;
        }
    }
    words
}

type LineRanges = Vec<Vec<Range<usize>>>;

/// Los tramos de cada línea que cambiaron, en bytes. Vacío donde cambió todo o no se sabe.
fn changed_words(left: &[String], right: &[String]) -> (LineRanges, LineRanges) {
    let nothing = |lines: &[String]| vec![Vec::new(); lines.len()];
    if left.is_empty() || right.is_empty() || left.len() + right.len() > MAX_WORD_DIFF_LINES {
        return (nothing(left), nothing(right));
    }
    // Con las mismas líneas a cada lado, cada una se compara con la suya: se confunde menos.
    if left.len() == right.len() && left.len() > 1 {
        return left.iter().zip(right).map(|(l, r)| changed_words(std::slice::from_ref(l), std::slice::from_ref(r))).fold(
            (Vec::new(), Vec::new()),
            |mut all, (l, r)| {
                all.0.extend(l);
                all.1.extend(r);
                all
            },
        );
    }
    let split = |lines: &'_ [String]| -> Vec<(usize, Range<usize>)> {
        lines
            .iter()
            .enumerate()
            .flat_map(|(index, line)| {
                let mut at = 0;
                words(line).into_iter().map(move |word| {
                    at += word.len();
                    (index, at - word.len()..at)
                }).collect::<Vec<_>>()
            })
            .collect()
    };
    let (left_words, right_words) = (split(left), split(right));
    let mut input = InternedInput::default();
    input.update_before(left_words.iter().map(|(line, range)| &left[*line][range.clone()]));
    input.update_after(right_words.iter().map(|(line, range)| &right[*line][range.clone()]));
    let mut diff = Diff::compute(Algorithm::Histogram, &input);
    diff.postprocess_no_heuristic(&input);

    let collect = |lines: &[String], words: &[(usize, Range<usize>)], is_changed: &dyn Fn(u32) -> bool| {
        let mut ranges = nothing(lines);
        for (index, (line, range)) in words.iter().enumerate() {
            if !is_changed(index as u32) {
                continue;
            }
            // Dos palabras cambiadas con solo un espacio en medio son un único tramo.
            match ranges[*line].last_mut() {
                Some(last) if lines[*line][last.end..range.start].trim().is_empty() => last.end = range.end,
                _ => ranges[*line].push(range.clone()),
            }
        }
        for (line, ranges) in lines.iter().zip(&mut ranges) {
            let text = line.trim();
            let start = line.len() - line.trim_start().len();
            if ranges.first().is_some_and(|range| range.start <= start && range.end >= start + text.len()) {
                ranges.clear();
            }
        }
        ranges
    };
    (
        collect(left, &left_words, &|word| diff.is_removed(word)),
        collect(right, &right_words, &|word| diff.is_added(word)),
    )
}

fn utf16_ranges(line: &str, ranges: &[Range<usize>]) -> Vec<ColumnRangeDto> {
    let col = |byte: usize| line[..byte].encode_utf16().count() as u32;
    ranges.iter().map(|range| ColumnRangeDto { start_utf16: col(range.start), end_utf16: col(range.end) }).collect()
}

fn compare_error(detail: impl Into<String>) -> ValCodeError {
    ValCodeError::IoError { detail: detail.into() }
}

/// Una versión por comparar.
struct Version {
    title: String,
    text: String,
}

#[uniffi::export]
impl ValCodeEngine {
    /// Compara dos versiones. Hay que cerrarla con [`Self::close_comparison`].
    pub fn open_comparison(&self, workspace_root: String, source: CompareSourceDto) -> Result<ComparisonDto, ValCodeError> {
        let (name, language, left, right) = self.versions(&workspace_root, source)?;
        let titles = (left.title, right.title);
        let left = self.open_scratch(name.clone(), left.text, language.clone())?.doc_id;
        let right = self.open_scratch(name, right.text, language)?.doc_id;
        let (left_lines, right_lines) = (self.document_lines(left)?, self.document_lines(right)?);
        self.keep_only_text_rows([left, right]);
        let comparison = Comparison { docs: [left, right], blocks: compare_lines(&left_lines, &right_lines) };
        let changes = || comparison.blocks.iter().filter(|block| block.is_changed);
        let dto = ComparisonDto {
            id: left,
            left_title: titles.0,
            right_title: titles.1,
            split_rows: comparison.total_rows(false),
            inline_rows: comparison.total_rows(true),
            split_changes: comparison.change_rows(false),
            inline_changes: comparison.change_rows(true),
            added: changes().map(|block| block.right.len() as u32).sum(),
            removed: changes().map(|block| block.left.len() as u32).sum(),
        };
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        guard.comparisons.insert(dto.id, comparison);
        Ok(dto)
    }

    pub fn compared_rows(&self, id: u64, first_row: u32, count: u32, inline: bool) -> Result<ComparedRowsDto, ValCodeError> {
        let (rows, docs, blocks) = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let comparison = guard.comparisons.get(&id).ok_or_else(|| compare_error(t!("La comparación ya se cerró")))?;
            let rows = comparison.rows(first_row, count.min(1_000), inline);
            let mut wanted: Vec<usize> = rows.iter().filter_map(|row| row.change).collect();
            wanted.dedup();
            let blocks: Vec<(usize, Block)> = wanted.into_iter().map(|index| (index, comparison.blocks[index].clone())).collect();
            (rows, comparison.docs, blocks)
        };
        let mut is_highlight_pending = false;
        let mut painted = |doc: u64, lines: Vec<u32>| -> Result<(u32, Vec<ComparedTextDto>), ValCodeError> {
            let (Some(first), Some(last)) = (lines.first().copied(), lines.last().copied()) else { return Ok((0, Vec::new())) };
            let frame = self.get_viewport_frame(ViewportQuery {
                doc_id: doc,
                first_row: first,
                visible_rows: last - first + 1,
                first_visual_col: 0,
                max_visual_cols: MAX_COLS,
                wrap_cols: 0,
                include_minimap: false,
                find: None,
            })?;
            is_highlight_pending |= frame.is_highlight_pending;
            let lines = frame.lines.into_iter().map(|line| ComparedTextDto { text: line.text, spans: line.spans, changed: Vec::new() });
            Ok((first, lines.collect()))
        };
        let (left_first, mut left) = painted(docs[0], rows.iter().filter_map(|row| row.left).collect())?;
        let (right_first, mut right) = painted(docs[1], rows.iter().filter_map(|row| row.right).collect())?;

        for (_, block) in &blocks {
            let old = self.some_lines(docs[0], &block.left)?;
            let new = self.some_lines(docs[1], &block.right)?;
            let (old_words, new_words) = changed_words(&old, &new);
            let mark = |side: &mut [ComparedTextDto], first: u32, lines: &Range<u32>, texts: &[String], words: &LineRanges| {
                for ((line, text), ranges) in lines.clone().zip(texts).zip(words) {
                    let shown = line.checked_sub(first).and_then(|index| side.get_mut(index as usize));
                    if let Some(shown) = shown {
                        shown.changed = utf16_ranges(text, ranges);
                    }
                }
            };
            mark(&mut left, left_first, &block.left, &old, &old_words);
            mark(&mut right, right_first, &block.right, &new, &new_words);
        }

        let text = |side: &[ComparedTextDto], first: u32, line: Option<u32>| side.get((line? - first) as usize).cloned();
        let rows = rows
            .into_iter()
            .map(|row| ComparedRowDto {
                is_changed: row.change.is_some(),
                left_line: row.left,
                right_line: row.right,
                left: if inline && row.change.is_none() { None } else { text(&left, left_first, row.left) },
                right: text(&right, right_first, row.right),
            })
            .collect();
        Ok(ComparedRowsDto { rows, is_highlight_pending })
    }

    pub fn close_comparison(&self, id: u64) {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(comparison) = guard.comparisons.remove(&id) {
            for doc in comparison.docs {
                guard.docs.remove(&doc);
            }
        }
    }
}

impl ValCodeEngine {
    fn document_lines(&self, doc_id: u64) -> Result<Vec<String>, ValCodeError> {
        Ok(lines_of(&self.document_rope(doc_id)?))
    }

    fn some_lines(&self, doc_id: u64, lines: &Range<u32>) -> Result<Vec<String>, ValCodeError> {
        let rope = self.document_rope(doc_id)?;
        let clean = |line: u32| rope.get_line(line as usize).map(|line| line.to_string().trim_end_matches(['\n', '\r']).to_owned());
        Ok(lines.clone().filter_map(clean).collect())
    }

    fn document_rope(&self, doc_id: u64) -> Result<Rope, ValCodeError> {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound { detail: doc_id.to_string() })?;
        Ok(entry.doc.rope().clone())
    }

    fn keep_only_text_rows(&self, docs: [u64; 2]) {
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        for id in docs {
            if let Some(entry) = guard.docs.get_mut(&id) {
                entry.doc.keep_only_text_rows();
            }
        }
    }

    /// El nombre del archivo, su lenguaje si está abierto y lo que hay a cada lado.
    fn versions(&self, root: &str, source: CompareSourceDto) -> Result<(String, Option<String>, Version, Version), ValCodeError> {
        let (change, is_staged) = match source {
            CompareSourceDto::Staged { change } => (change, true),
            CompareSourceDto::Unstaged { change } => (change, false),
            CompareSourceDto::Conflicts { doc_id } => {
                let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound { detail: doc_id.to_string() })?;
                return Ok((
                    entry.title.clone(),
                    Some(entry.language_id.clone()),
                    Version { title: t!("{0} (cambio actual)", entry.title), text: entry.doc.text_choosing(ConflictSide::Current) },
                    Version { title: t!("{0} (cambio entrante)", entry.title), text: entry.doc.text_choosing(ConflictSide::Incoming) },
                ));
            }
            CompareSourceDto::Disk { doc_id } => {
                let (path, title, language, text) = {
                    let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    let entry = guard.docs.get(&doc_id).ok_or_else(|| ValCodeError::DocumentNotFound { detail: doc_id.to_string() })?;
                    let path = entry.doc.file_path().map(str::to_owned);
                    (path, entry.title.clone(), entry.language_id.clone(), entry.doc.full_text())
                };
                let on_disk = self.read_text(path.as_deref().unwrap_or_default())?;
                return Ok((
                    title.clone(),
                    Some(language),
                    Version { title: t!("{0} (en el disco)", title), text: on_disk },
                    Version { title: t!("{0} (sin guardar)", title), text },
                ));
            }
        };
        let name = |path: &str| Path::new(path).file_name().map_or(path.to_owned(), |name| name.to_string_lossy().into_owned());
        let new_name = name(&change.rel_path);
        let old_path = change.original_path.as_deref().unwrap_or(&change.rel_path);
        let old_name = name(old_path);
        let (left, right) = if is_staged {
            (
                Version { title: t!("{0} (último commit)", old_name), text: self.git_blob(root, &format!("HEAD:{old_path}"))? },
                Version { title: t!("{0} (preparado)", new_name), text: self.git_blob(root, &format!(":0:{}", change.rel_path))? },
            )
        } else {
            // `change` es de cuando se abrió: desde entonces pudo aparecer un conflicto, volver el archivo…
            let (label, before) = match self.git_object(root, &format!(":0:{old_path}"))? {
                Some(before) => (t!("antes"), before),
                None => match self.git_object(root, &format!(":2:{old_path}"))? {
                    Some(mine) => (t!("tu versión"), mine),
                    None => (t!("antes"), String::new()),
                },
            };
            let now = match self.current_text(&change.full_path) {
                Err(_) if change.status_code == "D" => String::new(),
                now => now?,
            };
            (
                Version { title: format!("{old_name} ({label})"), text: before },
                Version { title: t!("{0} (ahora)", new_name), text: now },
            )
        };
        let language = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.docs.values().find(|entry| entry.doc.file_path() == Some(&*change.full_path)).map(|entry| entry.language_id.clone())
        };
        Ok((new_name, language, left, right))
    }

    /// Lo que Git guarda en `object`; vacío si no lo tiene, como en un archivo nuevo.
    fn git_blob(&self, root: &str, object: &str) -> Result<String, ValCodeError> {
        self.git_object(root, object).map(Option::unwrap_or_default)
    }

    fn git_object(&self, root: &str, object: &str) -> Result<Option<String>, ValCodeError> {
        let out = self.run_git(root, &["cat-file", "blob", object], 20_000)?;
        if out.exit_code != 0 {
            return Ok(None);
        }
        if out.stdout.len() >= MAX_BLOB_BYTES {
            return Err(compare_error(t!("El archivo es demasiado grande para compararlo")));
        }
        String::from_utf8(out.stdout).map(Some).map_err(|_| compare_error(t!("No es un archivo de texto: no se puede comparar")))
    }

    /// Lo que se ve de un archivo: si está abierto, con lo que aún no se guardó.
    pub(crate) fn current_text(&self, path: &str) -> Result<String, ValCodeError> {
        let open = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.docs.values().find(|entry| entry.doc.file_path() == Some(path)).map(|entry| entry.doc.full_text())
        };
        open.map_or_else(|| self.read_text(path), Ok)
    }

    pub(crate) fn read_text(&self, path: &str) -> Result<String, ValCodeError> {
        String::from_utf8(self.read_bytes(path)?).map_err(|_| compare_error(t!("No es un archivo de texto")))
    }

    /// Un archivo de la app o, si ella no lo alcanza, de Termux.
    pub(crate) fn read_bytes(&self, path: &str) -> Result<Vec<u8>, ValCodeError> {
        let error = match std::fs::read(path) {
            Ok(bytes) => return Ok(bytes),
            Err(error) => error,
        };
        let Ok((runtime, agent)) = self.require_agent() else {
            return Err(ValCodeError::IoError { detail: t!("No se pudo leer '{0}': {1}", path, error) });
        };
        let read = runtime.block_on(agent.fs_read_all(path));
        Ok(read.map_err(|e| ValCodeError::AgentError { detail: e.to_string() })?.bytes)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn lines(text: &str) -> Vec<String> {
        lines_of(&Rope::from_str(text))
    }

    fn comparison(left: &str, right: &str) -> Comparison {
        Comparison { docs: [0, 0], blocks: compare_lines(&lines(left), &lines(right)) }
    }

    fn shown(comparison: &Comparison, inline: bool) -> Vec<(Option<u32>, Option<u32>)> {
        comparison.rows(0, 100, inline).into_iter().map(|row| (row.left, row.right)).collect()
    }

    #[test]
    fn rows_line_up_side_by_side_and_in_one_column() {
        let both = comparison("a\nb\nc\nd\n", "a\nB\nB2\nc\nd\n");
        assert_eq!(
            shown(&both, false),
            [(Some(0), Some(0)), (Some(1), Some(1)), (None, Some(2)), (Some(2), Some(3)), (Some(3), Some(4)), (Some(4), Some(5))]
        );
        assert_eq!(shown(&both, true)[1..4], [(Some(1), None), (None, Some(1)), (None, Some(2))]);
        assert_eq!((both.total_rows(false), both.total_rows(true)), (6, 7));
        assert_eq!((both.change_rows(false), both.change_rows(true)), (vec![1], vec![1]));
        // Un trozo del medio es igual que cortarlo del total.
        for inline in [false, true] {
            let part: Vec<_> = both.rows(2, 3, inline).into_iter().map(|row| (row.left, row.right)).collect();
            assert_eq!(part, shown(&both, inline)[2..5]);
        }
    }

    #[test]
    fn line_endings_and_equal_files_are_not_changes() {
        let same = comparison("a\r\nb\r\n", "a\nb\n");
        assert!(same.change_rows(false).is_empty());
        assert_eq!(same.total_rows(true), 3);
        assert_eq!(shown(&comparison("", "nuevo"), true), [(Some(0), None), (None, Some(0))]);
    }

    #[test]
    fn changed_words_are_found_inside_a_line() {
        let words = |left: &str, right: &str| {
            let (l, r) = changed_words(&[left.to_owned()], &[right.to_owned()]);
            let cut = |line: &str, ranges: &[Range<usize>]| ranges.iter().map(|range| line[range.clone()].to_owned()).collect::<Vec<_>>();
            (cut(left, &l[0]), cut(right, &r[0]))
        };
        assert_eq!(words("let año = 1;", "let día = 1;"), (vec!["año".into()], vec!["día".into()]));
        assert_eq!(words("  f(a)", "  f(a, uno dos)"), (vec![], vec![", uno dos".into()]));
        // Si cambió entera, basta con el color de la línea.
        assert_eq!(words("uno", "dos"), (vec![], vec![]));
        let emoji = "🙂 a";
        let range = &utf16_ranges(emoji, &[5..6])[0];
        assert_eq!((range.start_utf16, range.end_utf16), (3, 4));
    }

    #[test]
    fn a_file_is_compared_with_what_is_unsaved() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.rs");
        std::fs::write(&path, "fn a() {}\nfn b() {}\n").unwrap();
        let engine = ValCodeEngine::new().unwrap();
        let doc_id = engine.open_file(path.to_string_lossy().into_owned()).unwrap().doc_id;
        std::fs::write(&path, "fn a() {}\nfn c() {}\n").unwrap();
        let found = engine.open_comparison(String::new(), CompareSourceDto::Disk { doc_id }).unwrap();
        assert_eq!((found.added, found.removed), (1, 1));
        assert_eq!(found.left_title, "a.rs (en el disco)");
        let rows = engine.compared_rows(found.id, 0, 50, true).unwrap().rows;
        let texts: Vec<_> = rows.iter().map(|row| (row.left.as_ref().map(|l| l.text.as_str()), row.right.as_ref().map(|r| r.text.as_str()))).collect();
        assert_eq!(texts, [(None, Some("fn a() {}")), (Some("fn c() {}"), None), (None, Some("fn b() {}")), (None, Some(""))]);
        assert!(!rows[0].right.as_ref().unwrap().spans.is_empty());
        let changed = &rows[2].right.as_ref().unwrap().changed[0];
        assert_eq!((changed.start_utf16, changed.end_utf16), (3, 4));
        engine.close_comparison(found.id);
        assert!(engine.compared_rows(found.id, 0, 1, true).is_err());
        assert!(engine.get_document_meta(doc_id).is_ok());
    }
}
