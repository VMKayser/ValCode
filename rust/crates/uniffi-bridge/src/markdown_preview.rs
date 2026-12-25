//! La vista previa de un Markdown. El texto se interpreta y se colorea aquí; la pantalla pide solo
//! los bloques que enseña.

use core_l10n::t;
use std::ops::Range;
use std::time::Instant;

use core_markdown::Block;
use core_syntax::{ByteStyleSpan, HighlightRequest, TextMateDocCache};

use crate::extension_page::{Links, MarkdownBlockDto, MarkdownKindDto};
use crate::{EngineState, StyledSpan, ValCodeEngine, ValCodeError, HIGHLIGHT_BUDGET};

const MAX_BLOCKS: usize = 200;
/// Un bloque de código más largo se lee sin colores.
const MAX_COLORED_BYTES: usize = 64 * 1024;

pub(crate) fn is_previewable(language_id: &str) -> bool {
    language_id == "markdown"
}

pub(crate) struct Preview {
    /// El documento abierto del que salió y por qué cambio iba.
    source: Option<(u64, u64)>,
    blocks: Vec<Block>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct MarkdownPreviewDto {
    pub id: u64,
    /// La línea del archivo en la que empieza cada bloque, desde 0.
    pub lines: Vec<u32>,
    pub anchors: Vec<MarkdownAnchorDto>,
}

/// Un sitio al que se va con un enlace `#name`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct MarkdownAnchorDto {
    pub name: String,
    pub block: u32,
}

#[uniffi::export]
impl ValCodeEngine {
    /// Interpreta un documento abierto, con lo que aún no se guardó, o el archivo `path`. Hay que
    /// cerrarla con [`Self::close_markdown_preview`]. Si nada cambió desde la vista `known`, no
    /// devuelve otra.
    pub fn open_markdown_preview(
        &self,
        doc_id: Option<u64>,
        path: Option<String>,
        known: Option<u64>,
    ) -> Result<Option<MarkdownPreviewDto>, ValCodeError> {
        let open = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let by_path = || guard.docs.values().find(|entry| path.is_some() && entry.doc.file_path() == path.as_deref());
            let entry = doc_id.and_then(|id| guard.docs.get(&id)).or_else(by_path);
            let source = entry.map(|entry| (entry.doc.id(), entry.doc.text_revision()));
            let shown = known.and_then(|id| guard.previews.get(&id));
            if source.is_some() && shown.is_some_and(|shown| shown.source == source) {
                return Ok(None);
            }
            source.zip(entry.map(|entry| entry.doc.rope().clone()))
        };
        let (source, text) = match (open, &path) {
            (Some((source, rope)), _) => (Some(source), rope.to_string()),
            (None, Some(path)) => (None, self.current_text(path)?),
            (None, None) => return Err(ValCodeError::DocumentNotFound { detail: t!("el documento se cerró sin guardarlo").to_owned() }),
        };
        let document = core_markdown::parse_document(&text);
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let id = guard.next_doc_id;
        guard.next_doc_id += 1;
        let preview = MarkdownPreviewDto {
            id,
            lines: document.blocks.iter().map(|block| block.line).collect(),
            anchors: document.anchors.into_iter().map(|(name, block)| MarkdownAnchorDto { name, block: block as u32 }).collect(),
        };
        guard.previews.insert(id, Preview { source, blocks: document.blocks });
        Ok(Some(preview))
    }

    pub fn markdown_preview_blocks(&self, id: u64, first: u32, count: u32) -> Vec<MarkdownBlockDto> {
        let blocks: Vec<Block> = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let blocks = guard.previews.get(&id).map_or(&[][..], |preview| &preview.blocks);
            blocks.iter().skip(first as usize).take(MAX_BLOCKS.min(count as usize)).cloned().collect()
        };
        self.colored(blocks, Links::Project)
    }

    pub fn close_markdown_preview(&self, id: u64) {
        self.state.lock().unwrap_or_else(|p| p.into_inner()).previews.remove(&id);
    }

    /// Si el archivo `path` tendría vista previa al abrirlo.
    pub fn has_preview(&self, path: String) -> bool {
        is_previewable(self.state.lock().unwrap_or_else(|p| p.into_inner()).languages.detect(&path, None))
    }

    /// Un archivo del proyecto que no se abre en el editor, como una imagen.
    pub fn read_project_file(&self, path: String, max_bytes: u64) -> Result<Vec<u8>, ValCodeError> {
        let size = match (std::fs::metadata(&path), self.require_agent()) {
            (Ok(file), _) => file.len(),
            (Err(_), Ok((runtime, agent))) => {
                let stat = runtime.block_on(agent.fs_stat(&path));
                stat.map_err(|e| ValCodeError::AgentError { detail: e.to_string() })?.size
            }
            (Err(error), Err(_)) => return Err(ValCodeError::IoError { detail: t!("No se pudo leer '{0}': {1}", path, error) }),
        };
        if size > max_bytes {
            return Err(ValCodeError::IoError { detail: t!("'{0}' es demasiado grande", path) });
        }
        self.read_bytes(&path)
    }
}

impl ValCodeEngine {
    /// Los bloques listos para dibujar, con su código coloreado.
    pub(crate) fn colored(&self, blocks: Vec<Block>, links: Links) -> Vec<MarkdownBlockDto> {
        let mut blocks: Vec<_> = blocks.into_iter().map(|block| MarkdownBlockDto::new(block, links)).collect();
        for block in &mut blocks {
            if let MarkdownKindDto::Code { language, text, colors } = &mut block.kind {
                *colors = self.code_colors(language, text);
            }
        }
        blocks
    }

    fn code_colors(&self, language: &str, text: &str) -> Vec<StyledSpan> {
        if language.is_empty() || text.len() > MAX_COLORED_BYTES {
            return Vec::new();
        }
        let lines = line_ranges(text);
        let mut cache = TextMateDocCache::default();
        let spans = loop {
            // El motor es de todos: con un código largo se suelta entre un rato y el siguiente.
            let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let EngineState { languages, ts_registry, tm_engine, active_theme: theme, .. } = &mut *guard;
            let Some(language) = languages.named(language) else {
                return Vec::new();
            };
            if let Some(doc) = ts_registry.parse_document(&language.id, text) {
                break ts_registry.highlight_range(&doc, text.as_bytes(), 0, text.len(), theme);
            }
            let deadline = Some(Instant::now() + HIGHLIGHT_BUDGET);
            let request = HighlightRequest { language_id: &language.id, lines: 0..lines.len(), theme, brackets: &[], deadline };
            let found = tm_engine.highlight_lines(request, &mut cache, |line| text[lines[line].clone()].to_owned());
            if !found.is_pending {
                let in_text = |(line, spans): (&Range<usize>, Vec<ByteStyleSpan>)| {
                    let start = line.start;
                    spans.into_iter().map(move |span| ByteStyleSpan {
                        start_byte: start + span.start_byte,
                        end_byte: start + span.end_byte,
                        ..span
                    })
                };
                break lines.iter().zip(found.spans).flat_map(in_text).collect();
            }
        };
        in_utf16(text, spans)
    }
}

/// Cada línea sin su salto.
fn line_ranges(text: &str) -> Vec<Range<usize>> {
    let mut start = 0;
    text.split('\n')
        .map(|line| {
            let range = start..start + line.len();
            start = range.end + 1;
            range
        })
        .collect()
}

/// `spans` van en orden y sin pisarse.
fn in_utf16(text: &str, spans: Vec<ByteStyleSpan>) -> Vec<StyledSpan> {
    let mut seen = (0, 0);
    let mut utf16_at = |byte: usize| {
        let byte = byte.min(text.len());
        seen = (byte, seen.1 + text.get(seen.0..byte).map_or(0, |part| part.encode_utf16().count() as u32));
        seen.1
    };
    spans
        .into_iter()
        .map(|span| StyledSpan {
            start_col_utf16: utf16_at(span.start_byte),
            end_col_utf16: utf16_at(span.end_byte),
            fg_argb: span.fg_argb,
            bg_argb: 0,
            style_flags: span.style_flags,
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{EditorAction, ValCodeEngine};

    fn code(blocks: &[MarkdownBlockDto], index: usize) -> (&str, &[StyledSpan]) {
        match &blocks[index].kind {
            MarkdownKindDto::Code { text, colors, .. } => (text, colors),
            other => panic!("{other:?}"),
        }
    }

    #[test]
    fn a_preview_follows_what_is_being_written() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("LEEME.md".to_owned(), "# Uso\n\nuno\n".to_owned(), None).unwrap();
        assert!(doc.has_preview);
        let first = engine.open_markdown_preview(Some(doc.doc_id), None, None).unwrap().unwrap();
        assert_eq!((first.lines.as_slice(), first.anchors[0].name.as_str()), ([0, 2].as_slice(), "uso"));
        assert!(engine.open_markdown_preview(Some(doc.doc_id), None, Some(first.id)).unwrap().is_none(), "no cambió nada");

        engine.apply_action(doc.doc_id, EditorAction::InsertText { text: "Hola\n\n".to_owned(), timestamp_ms: 1 }).unwrap();
        let second = engine.open_markdown_preview(Some(doc.doc_id), None, Some(first.id)).unwrap().unwrap();
        assert_eq!(second.lines, [0, 2, 4]);
        engine.close_markdown_preview(first.id);
        assert!(engine.markdown_preview_blocks(first.id, 0, 10).is_empty());
        assert_eq!(engine.markdown_preview_blocks(second.id, 1, 10).len(), 2);

        engine.close_document(doc.doc_id);
        assert!(engine.open_markdown_preview(Some(doc.doc_id), None, None).is_err());
    }

    #[test]
    fn a_file_that_is_not_open_has_a_preview_too() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("guia.md");
        std::fs::write(&path, "[otro](otro.md#sitio) [malo](javascript:x) [mapa](geo:1) [web](https://x.y)\n").unwrap();
        let path = path.to_string_lossy().into_owned();
        let engine = ValCodeEngine::new().unwrap();
        assert!(engine.has_preview(path.clone()) && !engine.has_preview("/a/main.rs".to_owned()));
        let preview = engine.open_markdown_preview(None, Some(path.clone()), None).unwrap().unwrap();
        let blocks = engine.markdown_preview_blocks(preview.id, 0, 10);
        let MarkdownKindDto::Paragraph { spans } = &blocks[0].kind else { panic!() };
        let links: Vec<&str> = spans.iter().filter_map(|span| span.link.as_deref()).collect();
        assert_eq!(links, ["otro.md#sitio", "https://x.y"]);
        assert_eq!(engine.read_project_file(path.clone(), 1000).unwrap().len(), 76);
        assert!(engine.read_project_file(path, 10).is_err());
    }

    #[test]
    fn code_has_its_colors() {
        let engine = ValCodeEngine::new().unwrap();
        // Rust va con Tree-sitter; YAML, con TextMate.
        let text = "```rs\n// ñ𝄞\nfn a() {}\n```\n\n```yml\na: 1\n# fin\n```\n\n```nada\nfn\n```\n\n```py\nf\"a {b.c()} d\"\n```\n".to_owned();
        let blocks = engine.parse_markdown(text);
        for (index, comment, line) in [(0, "// ñ𝄞", 0), (1, "# fin", 5)] {
            let (text, colors) = code(&blocks, index);
            let end = line + comment.encode_utf16().count() as u32;
            assert!(colors.iter().any(|span| (span.start_col_utf16, span.end_col_utf16) == (line, end)), "{text}: {colors:?}");
            assert!(colors.windows(2).all(|pair| pair[0].end_col_utf16 <= pair[1].start_col_utf16));
        }
        assert!(code(&blocks, 2).1.is_empty());
        // Un nombre dentro de una expresión dentro de una cadena.
        let nested = code(&blocks, 3).1;
        assert!(nested.windows(2).all(|pair| pair[0].end_col_utf16 <= pair[1].start_col_utf16), "{nested:?}");
        assert_eq!(nested.first().map(|span| span.fg_argb), nested.last().map(|span| span.fg_argb));
    }
}
