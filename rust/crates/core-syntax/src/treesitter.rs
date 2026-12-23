//! Tier 1 built-in Tree-sitter incremental syntax highlighting, folding, and breadcrumbs.

use crate::theme::WorkbenchThemeColors;
use crate::brackets::{marks_in, Bracket, Nesting};
use crate::{flatten_byte_spans, ByteStyleSpan};
use core_languages::configuration::{Pair, TokenKind};
use std::collections::HashMap;
use std::ops::Range;
use tree_sitter::{InputEdit, Language, Node, Parser, Query, QueryCursor, StreamingIterator, TextProvider, Tree};

/// Document outline symbol extracted from Tree-sitter AST (`Ctrl+Shift+O`).
#[derive(Debug, Clone, Eq, PartialEq)]
pub struct DocumentSymbol {
    pub name: String,
    pub kind: String,
    pub line: u32,
    pub col_utf16: u32,
    pub end_line: u32,
}

struct GrammarSpec {
    language: Language,
    query: Query,
}

/// Registry of statically linked Tree-sitter grammars compiled into `libvalcode_core.so`.
pub struct TreeSitterRegistry {
    grammars: HashMap<&'static str, GrammarSpec>,
}

impl Default for TreeSitterRegistry {
    fn default() -> Self {
        Self::new()
    }
}

impl TreeSitterRegistry {
    pub fn new() -> Self {
        let mut grammars = HashMap::new();

        register(
            &mut grammars,
            "rust",
            tree_sitter_rust::LANGUAGE.into(),
            tree_sitter_rust::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "python",
            tree_sitter_python::LANGUAGE.into(),
            tree_sitter_python::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "javascript",
            tree_sitter_javascript::LANGUAGE.into(),
            tree_sitter_javascript::HIGHLIGHT_QUERY,
        );
        register(
            &mut grammars,
            "jsx",
            tree_sitter_javascript::LANGUAGE.into(),
            &format!(
                "{}\n{}",
                tree_sitter_javascript::HIGHLIGHT_QUERY,
                tree_sitter_javascript::JSX_HIGHLIGHT_QUERY
            ),
        );
        let ts_combined = format!(
            "{}\n{}",
            tree_sitter_javascript::HIGHLIGHT_QUERY,
            tree_sitter_typescript::HIGHLIGHTS_QUERY
        );
        register(
            &mut grammars,
            "typescript",
            tree_sitter_typescript::LANGUAGE_TYPESCRIPT.into(),
            &ts_combined,
        );
        register(
            &mut grammars,
            "tsx",
            tree_sitter_typescript::LANGUAGE_TSX.into(),
            &format!(
                "{}\n{}",
                ts_combined,
                tree_sitter_javascript::JSX_HIGHLIGHT_QUERY
            ),
        );
        register(
            &mut grammars,
            "c",
            tree_sitter_c::LANGUAGE.into(),
            tree_sitter_c::HIGHLIGHT_QUERY,
        );
        let cpp_combined = format!(
            "{}\n{}",
            tree_sitter_c::HIGHLIGHT_QUERY,
            tree_sitter_cpp::HIGHLIGHT_QUERY
        );
        register(
            &mut grammars,
            "cpp",
            tree_sitter_cpp::LANGUAGE.into(),
            &cpp_combined,
        );
        register(
            &mut grammars,
            "go",
            tree_sitter_go::LANGUAGE.into(),
            tree_sitter_go::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "java",
            tree_sitter_java::LANGUAGE.into(),
            tree_sitter_java::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "json",
            tree_sitter_json::LANGUAGE.into(),
            tree_sitter_json::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "html",
            tree_sitter_html::LANGUAGE.into(),
            tree_sitter_html::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "css",
            tree_sitter_css::LANGUAGE.into(),
            tree_sitter_css::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "bash",
            tree_sitter_bash::LANGUAGE.into(),
            tree_sitter_bash::HIGHLIGHT_QUERY,
        );
        register(
            &mut grammars,
            "toml",
            tree_sitter_toml_ng::LANGUAGE.into(),
            tree_sitter_toml_ng::HIGHLIGHTS_QUERY,
        );
        register(
            &mut grammars,
            "kotlin",
            tree_sitter_kotlin_ng::LANGUAGE.into(),
            KOTLIN_HIGHLIGHTS_QUERY,
        );

        Self { grammars }
    }

    pub fn supports(&self, language_id: &str) -> bool {
        self.grammars.contains_key(language_id)
    }

    pub fn parse_document(&self, language_id: &str, text: &str) -> Option<TreeSitterDoc> {
        let spec = self.grammars.get(language_id)?;
        let mut parser = Parser::new();
        parser.set_language(&spec.language).ok()?;
        let tree = parser.parse(text.as_bytes(), None)?;
        Some(TreeSitterDoc {
            language_id: language_id.to_owned(),
            tree,
        })
    }

    /// Parses a document streaming byte chunks without copying the entire buffer into one `String`.
    pub fn parse_document_with<'a, F>(&self, language_id: &str, mut read_chunk: F) -> Option<TreeSitterDoc>
    where
        F: FnMut(usize) -> &'a [u8],
    {
        let spec = self.grammars.get(language_id)?;
        let mut parser = Parser::new();
        parser.set_language(&spec.language).ok()?;
        let mut cb = |byte_idx: usize, _pt: tree_sitter::Point| read_chunk(byte_idx);
        let tree = parser.parse_with_options(&mut cb, None, None)?;
        Some(TreeSitterDoc {
            language_id: language_id.to_owned(),
            tree,
        })
    }

    /// Incrementally updates `doc.tree` from rope edit deltas (`O(changed AST)`).
    pub fn reparse_incremental<'a, F>(
        &self,
        doc: &mut TreeSitterDoc,
        edits: &[InputEdit],
        mut read_chunk: F,
    ) -> bool
    where
        F: FnMut(usize) -> &'a [u8],
    {
        let Some(spec) = self.grammars.get(doc.language_id.as_str()) else {
            return false;
        };
        for edit in edits {
            doc.tree.edit(edit);
        }
        let mut parser = Parser::new();
        if parser.set_language(&spec.language).is_err() {
            return false;
        }
        let mut cb = |byte_idx: usize, _pt: tree_sitter::Point| read_chunk(byte_idx);
        if let Some(new_tree) = parser.parse_with_options(&mut cb, Some(&doc.tree), None) {
            doc.tree = new_tree;
            true
        } else {
            false
        }
    }

    pub fn highlight_range(
        &self,
        doc: &TreeSitterDoc,
        source: &[u8],
        start_byte: usize,
        end_byte: usize,
        theme: &WorkbenchThemeColors,
    ) -> Vec<ByteStyleSpan> {
        self.highlight_range_with_provider(doc, source, start_byte, end_byte, theme)
    }

    pub fn highlight_range_with_provider<P, I>(
        &self,
        doc: &TreeSitterDoc,
        provider: P,
        start_byte: usize,
        end_byte: usize,
        theme: &WorkbenchThemeColors,
    ) -> Vec<ByteStyleSpan>
    where
        P: TextProvider<I>,
        I: AsRef<[u8]>,
    {
        let Some(spec) = self.grammars.get(doc.language_id.as_str()) else {
            return Vec::new();
        };

        let mut cursor = QueryCursor::new();
        cursor.set_byte_range(start_byte..end_byte);
        let capture_names = spec.query.capture_names();
        let mut captures = cursor.captures(&spec.query, doc.tree.root_node(), provider);

        let mut raw_spans = Vec::new();
        while let Some((mat, cap_idx)) = captures.next() {
            let cap = mat.captures()[*cap_idx];
            let node = cap.node;
            let s = node.start_byte().max(start_byte);
            let e = node.end_byte().min(end_byte);
            if s >= e {
                continue;
            }
            let cap_name = capture_names
                .get(cap.index as usize)
                .copied()
                .unwrap_or("variable");
            let tm_scope = map_ts_capture_to_textmate(cap_name);
            let (fg_argb, style_flags) = theme.resolve_scope_style(tm_scope);
            raw_spans.push(ByteStyleSpan {
                start_byte: s,
                end_byte: e,
                fg_argb,
                style_flags,
            });
        }

        flatten_byte_spans(raw_spans)
    }

    pub fn reparse_full(&self, doc: &mut TreeSitterDoc, new_source: &str) {
        let Some(spec) = self.grammars.get(doc.language_id.as_str()) else {
            return;
        };
        let mut parser = Parser::new();
        if parser.set_language(&spec.language).is_ok() {
            if let Some(new_tree) = parser.parse(new_source.as_bytes(), None) {
                doc.tree = new_tree;
            }
        }
    }
}

fn register(
    map: &mut HashMap<&'static str, GrammarSpec>,
    id: &'static str,
    language: Language,
    query_src: &str,
) {
    if let Ok(query) = Query::new(&language, query_src) {
        map.insert(id, GrammarSpec { language, query });
    }
}

/// Parsed syntax tree attached to an open Tier 1 document.
pub struct TreeSitterDoc {
    pub language_id: String,
    pub tree: Tree,
}

/// Los signos sueltos. `<` y `>` solo van por parejas alrededor de tipos, y nunca dentro de `=>`.
fn is_bracket_token(node: Node) -> bool {
    let kind = node.kind();
    !node.is_named()
        && !kind.bytes().any(|b| b.is_ascii_alphanumeric())
        && (!kind.contains(['<', '>']) || kind.len() == 1 && node.parent().is_some_and(|parent| parent.kind().starts_with("type_")))
}

impl TreeSitterDoc {
    /// Los paréntesis que hay en `range`, con su nivel en todo el documento. Los de los textos y
    /// comentarios no salen: ahí el árbol no los distingue de las letras.
    pub fn brackets_in(&self, range: Range<usize>, pairs: &[Pair]) -> Vec<Bracket> {
        let mut found = Vec::new();
        let mut nesting = Nesting::new(pairs);
        let mut cursor = self.tree.walk();
        loop {
            let node = cursor.node();
            if node.start_byte() >= range.end {
                return found;
            }
            // De lo que acaba antes solo importa lo que quedó mal cerrado.
            let is_wanted = node.end_byte() > range.start || node.has_error();
            if node.child_count() == 0 && is_bracket_token(node) {
                for mark in marks_in(node.kind(), node.start_byte(), pairs) {
                    let start = mark.start as usize;
                    let bracket = Bracket { range: start..start + usize::from(mark.length), level: nesting.enter(mark) };
                    if start >= range.start && start < range.end {
                        found.push(bracket);
                    }
                }
            } else if is_wanted && cursor.goto_first_child() {
                continue;
            }
            while !cursor.goto_next_sibling() {
                if !cursor.goto_parent() {
                    return found;
                }
            }
        }
    }

    /// Qué sería una letra escrita en `at`; `before` es lo que hay en la línea hasta ahí.
    pub fn token_kind_at(&self, at: usize, before: &str) -> TokenKind {
        let is_open_ended = !before.ends_with("*/") && !before.ends_with("-->");
        let mut node = self.tree.root_node().descendant_for_byte_range(at.saturating_sub(1), at);
        while let Some(current) = node {
            let kind = current.kind();
            if matches!(kind, "template_substitution" | "interpolation" | "string_interpolation" | "expansion" | "command_substitution") {
                break;
            }
            let is_inside = current.start_byte() < at && at < current.end_byte();
            if kind.contains("comment") && (is_inside || (at == current.end_byte() && is_open_ended && !before.is_empty())) {
                return TokenKind::Comment;
            }
            if is_inside && (kind.contains("string") || matches!(kind, "char_literal" | "character_literal" | "character" | "regex" | "regex_pattern")) {
                return TokenKind::String;
            }
            node = current.parent();
        }
        TokenKind::Code
    }

    /// Walks AST ancestors at `byte_offset` to build a breadcrumb chain (e.g. `Engine > probe`).
    pub fn breadcrumb_symbol_at(&self, source: &[u8], byte_offset: usize) -> Option<String> {
        self.breadcrumb_symbol_with(byte_offset, |start, end| {
            std::str::from_utf8(source.get(start..end)?).ok().map(str::to_owned)
        })
    }

    /// Zero-copy breadcrumb resolver reading symbol names on demand via `read_range`.
    pub fn breadcrumb_symbol_with<F>(&self, byte_offset: usize, read_range: F) -> Option<String>
    where
        F: Fn(usize, usize) -> Option<String>,
    {
        let mut current = self
            .tree
            .root_node()
            .descendant_for_byte_range(byte_offset, byte_offset)?;
        let mut parts = Vec::new();
        loop {
            if is_symbol_container(current.kind()) {
                if let Some(name_node) = extract_container_name_node(current) {
                    if let Some(txt) = read_range(name_node.start_byte(), name_node.end_byte()) {
                        let clean = txt.split('(').next().unwrap_or(&txt).trim();
                        if !clean.is_empty() && clean.len() <= 48 {
                            parts.push(clean.to_owned());
                        }
                    }
                }
            }
            match current.parent() {
                Some(p) => current = p,
                None => break,
            }
        }
        if parts.is_empty() {
            None
        } else {
            parts.reverse();
            Some(parts.join(" > "))
        }
    }

    /// Collects outline symbols (`fn`, `struct`, `impl`, `class`, ...) across the AST (max 500).
    pub fn list_symbols_with<F>(&self, read_range: F) -> Vec<DocumentSymbol>
    where
        F: Fn(usize, usize) -> Option<String>,
    {
        let mut out = Vec::new();
        collect_symbols(self.tree.root_node(), &read_range, &mut out);
        out
    }

    /// Collects 0-based header lines enclosing `top_line` (outermost to innermost) for Sticky Scroll.
    pub fn sticky_header_lines(&self, top_line: u32, max_depth: usize) -> Vec<u32> {
        if max_depth == 0 {
            return Vec::new();
        }
        let mut lines = Vec::new();
        collect_sticky_ancestors(self.tree.root_node(), top_line, &mut lines);
        lines.dedup();
        lines.truncate(max_depth);
        lines
    }
}

fn extract_container_name_node(node: Node<'_>) -> Option<Node<'_>> {
    node.child_by_field_name("name")
        .or_else(|| node.child_by_field_name("declarator"))
        .or_else(|| node.child_by_field_name("type"))
}

fn symbol_kind_label(kind: &str) -> &'static str {
    match kind {
        "function_item" | "function_definition" | "function_declaration" => "fn",
        "method_declaration" | "method_definition" => "method",
        "struct_item" => "struct",
        "impl_item" => "impl",
        "enum_item" => "enum",
        "trait_item" => "trait",
        "class_definition" | "class_declaration" => "class",
        "interface_declaration" => "interface",
        "mod_item" => "mod",
        "object_declaration" => "object",
        "type_item" | "type_spec" => "type",
        _ => "symbol",
    }
}

fn collect_symbols<F>(node: Node<'_>, read_range: &F, out: &mut Vec<DocumentSymbol>)
where
    F: Fn(usize, usize) -> Option<String>,
{
    if out.len() >= 500 {
        return;
    }
    if is_symbol_container(node.kind()) {
        if let Some(name_node) = extract_container_name_node(node) {
            if let Some(txt) = read_range(name_node.start_byte(), name_node.end_byte()) {
                let clean = txt.split('(').next().unwrap_or(&txt).trim();
                if !clean.is_empty() && clean.len() <= 64 {
                    let pos = name_node.start_position();
                    out.push(DocumentSymbol {
                        name: clean.to_owned(),
                        kind: symbol_kind_label(node.kind()).to_owned(),
                        line: node.start_position().row as u32,
                        col_utf16: pos.column as u32,
                        end_line: node.end_position().row as u32,
                    });
                }
            }
        }
    }
    let mut cursor = node.walk();
    for child in node.children(&mut cursor) {
        if out.len() >= 500 {
            break;
        }
        collect_symbols(child, read_range, out);
    }
}

fn collect_sticky_ancestors(node: Node<'_>, top_line: u32, out: &mut Vec<u32>) {
    let s_row = node.start_position().row as u32;
    let e_row = node.end_position().row as u32;
    if s_row < top_line && e_row > top_line && is_symbol_container(node.kind()) {
        out.push(s_row);
    }
    let mut cursor = node.walk();
    for child in node.children(&mut cursor) {
        let cs = child.start_position().row as u32;
        let ce = child.end_position().row as u32;
        if cs <= top_line && ce > top_line {
            collect_sticky_ancestors(child, top_line, out);
        }
    }
}

fn is_symbol_container(kind: &str) -> bool {
    matches!(
        kind,
        "function_item"
            | "function_definition"
            | "function_declaration"
            | "method_declaration"
            | "method_definition"
            | "struct_item"
            | "impl_item"
            | "enum_item"
            | "trait_item"
            | "class_definition"
            | "class_declaration"
            | "interface_declaration"
            | "mod_item"
            | "object_declaration"
            | "type_item"
            | "type_spec"
    )
}

/// Maps Tree-sitter `@capture` names to canonical TextMate scopes.
pub fn map_ts_capture_to_textmate(capture: &str) -> &'static str {
    let clean = capture.trim_start_matches('@');
    match clean {
        "comment" | "comment.line" | "comment.block" | "comment.documentation" => "comment.line",
        "string" | "string.special" | "string.regex" => "string.quoted",
        "escape" | "string.escape" => "constant.character.escape",
        "number" | "float" | "integer" => "constant.numeric",
        "boolean" => "constant.language.boolean",
        "constant" | "constant.builtin" => "constant.language",
        "keyword.control" | "keyword.return" | "conditional" | "repeat" | "exception" => {
            "keyword.control"
        }
        "keyword.function" | "keyword.storage" | "storage" | "storageclass" => "storage.type",
        "keyword" | "keyword.operator" | "include" => "keyword",
        "function" | "function.method" | "method" => "entity.name.function",
        "function.call" | "method.call" | "function.builtin" | "function.macro" => {
            "support.function"
        }
        "type" | "type.definition" => "entity.name.type",
        "type.builtin" | "constructor" => "support.type",
        "variable.parameter" | "parameter" => "variable.parameter",
        "property" | "field" | "variable.member" => "variable.other.property",
        "attribute" => "entity.other.attribute-name",
        "tag" => "entity.name.tag",
        "operator" => "keyword.operator",
        "punctuation" | "punctuation.bracket" | "punctuation.delimiter" | "punctuation.special" => {
            "punctuation.definition"
        }
        "title" | "text.title" => "markup.heading",
        _ => {
            if clean.starts_with("comment") {
                "comment.line"
            } else if clean.starts_with("string") {
                "string.quoted"
            } else if clean.starts_with("keyword.control") {
                "keyword.control"
            } else if clean.starts_with("keyword") {
                "keyword"
            } else if clean.starts_with("function") {
                "entity.name.function"
            } else if clean.starts_with("type") {
                "entity.name.type"
            } else if clean.starts_with("constant") {
                "constant.language"
            } else {
                "variable"
            }
        }
    }
}

const KOTLIN_HIGHLIGHTS_QUERY: &str = r#"
(line_comment) @comment
(block_comment) @comment
(string_literal) @string
(multiline_string_literal) @string
(character_literal) @string
(escape_sequence) @string.escape
(number_literal) @number
(float_literal) @number
(function_declaration (identifier) @function)
(class_declaration (identifier) @type)
(object_declaration (identifier) @type)
(user_type (identifier) @type)
(call_expression (identifier) @function.call)
(parameter (identifier) @variable.parameter)
(annotation) @attribute
(visibility_modifier) @keyword
(function_modifier) @keyword
(class_modifier) @keyword
(property_modifier) @keyword
(inheritance_modifier) @keyword
["package" "import" "fun" "val" "var" "class" "object" "companion" "constructor" "this" "super" "by"] @keyword
["if" "else" "when" "for" "while" "do" "return" "try" "catch" "finally" "throw" "in" "is" "as"] @keyword.control
"#;
