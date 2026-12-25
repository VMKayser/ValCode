//! El esquema de un documento, para la vista «Esquema» y para «Ir a símbolo»: lo da el servidor de
//! lenguaje si sabe hacerlo; si no, Tree-sitter o, en Markdown, los títulos.

use crate::{ask_all, OpenDocumentEntry, ValCodeEngine};
use core_lsp::LspSymbol;
use core_syntax::outline_of_markdown;

/// Un elemento del esquema. Van en el orden del texto, con cada uno detrás del que lo contiene.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OutlineItemDto {
    pub name: String,
    /// Detrás del nombre, más apagado: los parámetros o el tipo, por ejemplo.
    pub detail: String,
    /// Un icono de VS Code, como `symbol-method`.
    pub icon: String,
    pub depth: u32,
    pub start_line: u32,
    pub end_line: u32,
    /// Dónde está el nombre.
    pub line: u32,
    pub col_utf16: u32,
    pub is_deprecated: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct OutlineDto {
    pub items: Vec<OutlineItemDto>,
    /// Falta preguntar al servidor de lenguaje, con [`ValCodeEngine::outline_from_server`].
    pub needs_server: bool,
}

/// Lo último que dijo el servidor.
pub(crate) struct ServerOutline {
    revision: u64,
    /// Nada si no sabe hacer esquemas.
    items: Option<Vec<OutlineItemDto>>,
}

fn icon_of_kind(kind: u8) -> &'static str {
    const ICONS: [&str; 26] = [
        "symbol-file", "symbol-module", "symbol-namespace", "symbol-package", "symbol-class", "symbol-method", "symbol-property",
        "symbol-field", "symbol-constructor", "symbol-enum", "symbol-interface", "symbol-function", "symbol-variable",
        "symbol-constant", "symbol-string", "symbol-number", "symbol-boolean", "symbol-array", "symbol-object", "symbol-key",
        "symbol-null", "symbol-enum-member", "symbol-structure", "symbol-event", "symbol-operator", "symbol-type-parameter",
    ];
    ICONS[usize::from(kind).clamp(1, ICONS.len()) - 1]
}

impl From<LspSymbol> for OutlineItemDto {
    fn from(symbol: LspSymbol) -> Self {
        Self {
            name: symbol.name,
            detail: symbol.detail,
            icon: icon_of_kind(symbol.kind).to_owned(),
            depth: symbol.depth,
            start_line: symbol.start_line,
            end_line: symbol.end_line,
            line: symbol.name_line,
            col_utf16: symbol.name_col_utf16,
            is_deprecated: symbol.is_deprecated,
        }
    }
}

impl OpenDocumentEntry {
    /// El esquema que se puede sacar sin servidor.
    fn own_outline(&self) -> Vec<OutlineItemDto> {
        let rope = self.doc.rope();
        let found = match &self.ts_doc {
            Some(tree) => tree.outline(|start, end| {
                let char_at = |byte: usize| rope.byte_to_char(byte.min(rope.len_bytes()));
                rope.slice(char_at(start)..char_at(end).max(char_at(start))).to_string()
            }),
            None if self.language_id == "markdown" => outline_of_markdown(rope.lines().map(Into::into)),
            None => Vec::new(),
        };
        let items = found.into_iter().map(|symbol| {
            let char = rope.byte_to_char(symbol.name_byte.min(rope.len_bytes()));
            let line = rope.char_to_line(char);
            OutlineItemDto {
                name: symbol.name,
                detail: String::new(),
                icon: symbol.icon.to_owned(),
                depth: symbol.depth,
                start_line: symbol.start_line,
                end_line: symbol.end_line,
                line: line as u32,
                col_utf16: (rope.char_to_utf16_cu(char) - rope.char_to_utf16_cu(rope.line_to_char(line))) as u32,
                is_deprecated: false,
            }
        });
        items.collect()
    }
}

#[uniffi::export]
impl ValCodeEngine {
    /// El esquema con lo que ya se sabe. Vacío si el documento no existe o su lenguaje no tiene.
    pub fn document_outline(&self, doc_id: u64) -> OutlineDto {
        let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let is_connected = guard.agent.as_ref().is_some_and(|agent| agent.is_connected());
        let Some(entry) = guard.docs.get(&doc_id) else { return OutlineDto { items: Vec::new(), needs_server: false } };
        let is_fresh = entry.outline.as_ref().is_some_and(|known| known.revision == entry.doc.text_revision() || known.items.is_none());
        let has_server = is_connected && (entry.lsp_opened || guard.extensions_offer(entry, "documentSymbol"));
        let needs_server = has_server && !is_fresh;
        // El del servidor vale aunque sea de hace unas letras: cambiar de uno a otro haría saltar la vista.
        let known = entry.outline.as_ref().filter(|_| has_server).and_then(|known| known.items.clone());
        OutlineDto { items: known.unwrap_or_else(|| entry.own_outline()), needs_server }
    }

    /// Lo pregunta al servidor de lenguaje y espera a que conteste. Nada si no lo da.
    pub fn outline_from_server(&self, doc_id: u64) -> Option<Vec<OutlineItemDto>> {
        let revision = {
            let guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
            guard.docs.get(&doc_id)?.doc.text_revision()
        };
        let helpers = self.helpers(doc_id, "documentSymbol").ok()?;
        let answers = ask_all(&helpers, |client, path| async move { client.document_symbols(&path).await }).ok()?;
        // Recién arrancado puede no tener nada todavía: entonces vale más el propio.
        let answer = answers.into_iter().flatten().max_by_key(|symbols| !symbols.is_empty());
        let items: Option<Vec<OutlineItemDto>> = answer.map(|symbols| symbols.into_iter().map(OutlineItemDto::from).collect());
        let mut guard = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let entry = guard.docs.get_mut(&doc_id)?;
        if items.as_ref().is_some_and(Vec::is_empty) && !entry.own_outline().is_empty() {
            return None;
        }
        entry.outline = Some(ServerOutline { revision, items: items.clone() });
        items
    }
}

#[cfg(test)]
mod tests {
    use crate::{EditorAction, ValCodeEngine};

    #[test]
    fn the_outline_follows_the_text() {
        let engine = ValCodeEngine::new().unwrap();
        let doc = engine.open_scratch("a.rs".into(), "struct Ñandú { x: u8 }\n/* 🦀 */ fn á() {}\n".into(), None).unwrap().doc_id;
        let shown = || {
            let outline = engine.document_outline(doc);
            assert!(!outline.needs_server);
            outline.items.into_iter().map(|item| (item.name, item.icon, item.depth, item.line, item.col_utf16)).collect::<Vec<_>>()
        };
        let expected = [("Ñandú", "structure", 0, 0, 7), ("x", "field", 1, 0, 15), ("á", "function", 0, 1, 12)];
        let expected = expected.map(|(name, icon, depth, line, col)| (name.to_owned(), format!("symbol-{icon}"), depth, line, col));
        assert_eq!(shown(), expected);
        engine.apply_action(doc, EditorAction::TypeText { text: "const Z: u8 = 1;\n".into(), timestamp_ms: 1 }).unwrap();
        assert_eq!((shown().len(), shown()[0].0.as_str(), shown()[3].3), (4, "Z", 2));

        let notes = engine.open_scratch("a.md".into(), "# Uno\ntexto\n## Dos\n".into(), None).unwrap().doc_id;
        let titles: Vec<_> = engine.document_outline(notes).items.into_iter().map(|item| (item.name, item.depth, item.line)).collect();
        assert_eq!(titles, [("# Uno".to_owned(), 0, 0), ("## Dos".to_owned(), 1, 2)]);
        assert!(engine.document_outline(999).items.is_empty());
    }
}
