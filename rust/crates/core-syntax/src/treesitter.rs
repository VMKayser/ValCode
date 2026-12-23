//! Tier 1 built-in Tree-sitter incremental syntax highlighting, folding, and breadcrumbs.

use crate::theme::WorkbenchThemeColors;
use crate::outline::{outline_of_tree, OutlineSymbol};
use crate::brackets::{marks_in, Bracket, Nesting};
use crate::{flatten_byte_spans, ByteStyleSpan};
use core_languages::configuration::{Pair, TokenKind};
use std::collections::HashMap;
use std::ops::Range;
use std::sync::OnceLock;
use tree_sitter::{InputEdit, Language, Node, Parser, Query, QueryCursor, StreamingIterator, TextProvider, Tree};

struct GrammarSpec {
    language: Language,
    rules: Vec<&'static str>,
    /// Preparar las reglas de todos los lenguajes retrasaría el arranque: se espera a que haya algo que pintar.
    query: OnceLock<Option<Query>>,
}

impl GrammarSpec {
    fn query(&self) -> Option<&Query> {
        self.query.get_or_init(|| Query::new(&self.language, &self.rules.join("\n")).ok()).as_ref()
    }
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
        use tree_sitter_javascript::{HIGHLIGHT_QUERY as JS, JSX_HIGHLIGHT_QUERY as JSX};
        use tree_sitter_typescript::{HIGHLIGHTS_QUERY as TS, LANGUAGE_TSX, LANGUAGE_TYPESCRIPT};
        const OWN_JS: &str = include_str!("queries/javascript.scm");
        const ONLY_JS: &str = include_str!("queries/javascript-only.scm");
        const OWN_TS: &str = include_str!("queries/typescript.scm");
        const OWN_C: &str = include_str!("queries/c.scm");
        const OWN_CPP: &str = include_str!("queries/cpp.scm");
        // El de Rust no dice nada de los nombres sueltos: cualquier otra regla manda sobre esta.
        const RUST_NAMES: &str = "(identifier) @variable";

        let mut grammars = HashMap::new();
        let mut add = |id: &'static str, language: Language, rules: &[&'static str]| {
            grammars.insert(id, GrammarSpec { language, rules: rules.to_vec(), query: OnceLock::new() });
        };
        add("rust", tree_sitter_rust::LANGUAGE.into(), &[RUST_NAMES, tree_sitter_rust::HIGHLIGHTS_QUERY, include_str!("queries/rust.scm")]);
        add("python", tree_sitter_python::LANGUAGE.into(), &[tree_sitter_python::HIGHLIGHTS_QUERY, include_str!("queries/python.scm")]);
        add("javascript", tree_sitter_javascript::LANGUAGE.into(), &[JS, OWN_JS, ONLY_JS]);
        add("jsx", tree_sitter_javascript::LANGUAGE.into(), &[JS, JSX, OWN_JS, ONLY_JS]);
        add("typescript", LANGUAGE_TYPESCRIPT.into(), &[JS, TS, OWN_JS, OWN_TS]);
        add("tsx", LANGUAGE_TSX.into(), &[JS, TS, JSX, OWN_JS, OWN_TS]);
        add("c", tree_sitter_c::LANGUAGE.into(), &[tree_sitter_c::HIGHLIGHT_QUERY, OWN_C]);
        add("cpp", tree_sitter_cpp::LANGUAGE.into(), &[tree_sitter_c::HIGHLIGHT_QUERY, tree_sitter_cpp::HIGHLIGHT_QUERY, OWN_C, OWN_CPP]);
        add("go", tree_sitter_go::LANGUAGE.into(), &[tree_sitter_go::HIGHLIGHTS_QUERY, include_str!("queries/go.scm")]);
        add("java", tree_sitter_java::LANGUAGE.into(), &[tree_sitter_java::HIGHLIGHTS_QUERY, include_str!("queries/java.scm")]);
        add("json", tree_sitter_json::LANGUAGE.into(), &[tree_sitter_json::HIGHLIGHTS_QUERY, include_str!("queries/json.scm")]);
        add("html", tree_sitter_html::LANGUAGE.into(), &[tree_sitter_html::HIGHLIGHTS_QUERY, include_str!("queries/html.scm")]);
        add("css", tree_sitter_css::LANGUAGE.into(), &[tree_sitter_css::HIGHLIGHTS_QUERY, include_str!("queries/css.scm")]);
        add("bash", tree_sitter_bash::LANGUAGE.into(), &[tree_sitter_bash::HIGHLIGHT_QUERY, include_str!("queries/bash.scm")]);
        add("toml", tree_sitter_toml_ng::LANGUAGE.into(), &[tree_sitter_toml_ng::HIGHLIGHTS_QUERY]);
        add("kotlin", tree_sitter_kotlin_ng::LANGUAGE.into(), &[KOTLIN_HIGHLIGHTS_QUERY]);

        Self { grammars }
    }

    /// Si todos los lenguajes aceptan sus reglas; uno que no, se queda sin colores.
    #[cfg(test)]
    pub(crate) fn without_colors(&self) -> Vec<&'static str> {
        self.grammars.iter().filter(|(_, spec)| spec.query().is_none()).map(|(id, _)| *id).collect()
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
        let Some(query) = self.grammars.get(doc.language_id.as_str()).and_then(GrammarSpec::query) else {
            return Vec::new();
        };

        let mut cursor = QueryCursor::new();
        cursor.set_byte_range(start_byte..end_byte);
        let capture_names = query.capture_names();
        let mut captures = cursor.captures(query, doc.tree.root_node(), provider);

        let mut styles = vec![None; capture_names.len()];
        let mut raw_spans = Vec::new();
        while let Some((mat, cap_idx)) = captures.next() {
            let cap = mat.captures()[*cap_idx];
            let node = cap.node;
            let s = node.start_byte().max(start_byte);
            let e = node.end_byte().min(end_byte);
            if s >= e {
                continue;
            }
            let Some(style) = styles.get_mut(cap.index as usize) else { continue };
            let style_of = || theme.resolve_scope_style(map_ts_capture_to_textmate(capture_names[cap.index as usize]));
            let (fg_argb, style_flags) = *style.get_or_insert_with(style_of);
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

/// Parsed syntax tree attached to an open Tier 1 document.
pub struct TreeSitterDoc {
    pub language_id: String,
    pub tree: Tree,
}

/// Los signos sueltos. `<` y `>` solo van por parejas alrededor de tipos, y nunca dentro de `=>`.
fn is_bracket_token(node: Node) -> bool {
    let kind = node.kind();
    // Lo que el analizador supone que falta no está en el texto.
    !node.is_named()
        && !node.is_missing()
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

    /// El esquema del documento. `read` devuelve el texto entre dos bytes.
    pub fn outline(&self, read: impl Fn(usize, usize) -> String) -> Vec<OutlineSymbol> {
        outline_of_tree(&self.tree, read)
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
fn map_ts_capture_to_textmate(capture: &str) -> &str {
    let clean = capture.trim_start_matches('@');
    match clean {
        "comment" | "comment.line" | "comment.block" | "comment.documentation" => "comment.line",
        "string" | "string.special" => "string.quoted",
        "escape" | "string.escape" => "constant.character.escape",
        "number" | "float" | "integer" => "constant.numeric",
        "boolean" => "constant.language.boolean",
        "constant" => "variable.other.constant",
        "constant.builtin" => "constant.language",
        // Si el tema no dice nada del segundo, vale el primero.
        "constant.other.caps" | "constant.other.enum" => "variable.other.constant constant.other",
        "constant.other.rune" => "string.quoted constant.other.rune",
        "variable.builtin" => "variable.language",
        "keyword.control" | "keyword.return" | "conditional" | "repeat" | "exception" => {
            "keyword.control"
        }
        "keyword.function" | "keyword.storage" | "storage" | "storageclass" => "storage.type",
        "variable" => "variable.other.readwrite",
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
            // Las reglas propias ya usan sus nombres.
            let own = ["constant.", "entity.", "storage.", "string.quoted", "string.regexp", "string.unquoted", "support.", "variable."];
            if own.iter().any(|start| clean.starts_with(start)) {
                clean
            } else if clean.starts_with("comment") {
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
