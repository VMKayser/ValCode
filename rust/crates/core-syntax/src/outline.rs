//! El esquema de un documento: sus funciones, clases, propiedades… según el árbol de Tree-sitter, o
//! los títulos si es Markdown. Los nombres de los iconos son los de VS Code.

use tree_sitter::{Node, Tree};

/// Más no se recorren con la vista, y un JSON grande puede tener cientos de miles.
const MAX_SYMBOLS: usize = 5000;
const MAX_NAME: usize = 120;

/// Un elemento del esquema. Van en el orden del texto, con cada uno detrás del que lo contiene.
#[derive(Debug, Clone, Eq, PartialEq)]
pub struct OutlineSymbol {
    pub name: String,
    /// Un icono de VS Code, como `symbol-method`.
    pub icon: &'static str,
    pub depth: u32,
    pub start_line: u32,
    pub end_line: u32,
    /// Dónde está el nombre, en bytes desde el principio del documento.
    pub name_byte: usize,
}

/// Si un nodo sale en el esquema, con qué icono y cuál es su nombre.
fn symbol_of<'t>(node: Node<'t>, is_in_function: bool, is_data: bool) -> Option<(&'static str, Node<'t>)> {
    let field = |name: &str| node.child_by_field_name(name);
    let named = |icon: &'static str| Some((icon, field("name")?));
    let parent_kind = node.parent().map_or("", |parent| parent.kind());
    match node.kind() {
        "function_item" | "function_signature_item" | "function_definition" | "function_declaration" | "generator_function_declaration" => {
            let is_method = matches!(parent_kind, "declaration_list" | "class_body" | "field_declaration_list")
                || (parent_kind == "block" && class_around(node));
            let icon = if is_method { "symbol-method" } else { "symbol-function" };
            Some((icon, field("name").or_else(|| Some(innermost_declarator(field("declarator")?)))?))
        }
        "method_declaration" | "method_definition" | "method_signature" | "abstract_method_signature" | "method_elem" => {
            let name = field("name")?;
            Some(("symbol-method", name))
        }
        "constructor_declaration" => named("symbol-constructor"),
        "class_definition" | "class_declaration" | "abstract_class_declaration" | "record_declaration" => named("symbol-class"),
        "object_declaration" => named("symbol-class"),
        "interface_declaration" | "trait_item" => named("symbol-interface"),
        "struct_item" | "union_item" => named("symbol-structure"),
        "enum_item" | "enum_declaration" => named("symbol-enum"),
        "enum_variant" | "enum_constant" | "enumerator" | "enum_assignment" => named("symbol-enum-member"),
        "enum_entry" => Some(("symbol-enum-member", node.named_child(0)?)),
        "impl_item" => Some(("symbol-class", field("type")?)),
        "mod_item" | "namespace_definition" | "internal_module" | "module" if field("name").is_some() => named("symbol-module"),
        "macro_definition" | "preproc_function_def" => named("symbol-function"),
        "preproc_def" => named("symbol-constant"),
        "const_item" | "static_item" => named("symbol-constant"),
        "type_item" | "type_alias_declaration" | "type_alias" => named("symbol-type-parameter"),
        "type_spec" => {
            let icon = match field("type").map_or("", |kind| kind.kind()) {
                "struct_type" => "symbol-structure",
                "interface_type" => "symbol-interface",
                _ => "symbol-class",
            };
            named(icon)
        }
        "struct_specifier" | "class_specifier" | "union_specifier" | "enum_specifier" if field("body").is_some() => match node.kind() {
            "class_specifier" => named("symbol-class"),
            "enum_specifier" => named("symbol-enum"),
            _ => named("symbol-structure"),
        },
        "type_definition" => Some(("symbol-interface", innermost_declarator(field("declarator")?))),
        // Los datos de una clase o estructura.
        "field_declaration" => {
            let name = field("name").or_else(|| Some(innermost_declarator(field("declarator")?)))?;
            Some(("symbol-field", name))
        }
        "public_field_definition" | "property_signature" => named("symbol-property"),
        "field_definition" => Some(("symbol-property", field("property")?)),
        // Las variables de dentro de una función no salen.
        "variable_declarator" | "const_spec" | "var_spec" | "property_declaration" | "assignment" | "variable_assignment" if !is_in_function => variable(node),
        "variable_declarator" => Some(("symbol-function", field("name").filter(|_| is_function_value(node))?)),
        "pair" if is_data => data_pair(node),
        "table" | "table_array_element" => Some(("symbol-module", node.named_child(0)?)),
        "rule_set" => Some(("symbol-class", node.named_child(0)?)),
        "media_statement" | "keyframes_statement" => Some(("symbol-module", node.named_child(0)?)),
        "element" | "script_element" | "style_element" => Some(("symbol-field", node.named_child(0)?)),
        _ => None,
    }
}

/// Si lo que rodea a una función de Python es una clase.
fn class_around(node: Node<'_>) -> bool {
    node.parent().and_then(|block| block.parent()).is_some_and(|owner| owner.kind() == "class_definition")
}

/// El nombre dentro de `*nombre[3](int a)`.
fn innermost_declarator(mut node: Node<'_>) -> Node<'_> {
    while let Some(inner) = node.child_by_field_name("declarator").or_else(|| {
        matches!(node.kind(), "reference_declarator" | "parenthesized_declarator").then(|| node.named_child(0)).flatten()
    }) {
        node = inner;
    }
    node.child_by_field_name("name").filter(|_| node.kind() == "variable_declarator").unwrap_or(node)
}

fn is_function_value(node: Node<'_>) -> bool {
    let value = node.child_by_field_name("value").map_or("", |value| value.kind());
    matches!(value, "arrow_function" | "function_expression" | "function" | "generator_function" | "lambda_expression")
}

fn variable(node: Node<'_>) -> Option<(&'static str, Node<'_>)> {
    let name = match node.kind() {
        // Python: solo `nombre = …` suelto, no `a.b = …` ni dentro de otra expresión.
        "assignment" => {
            let left = node.child_by_field_name("left")?;
            let is_plain = left.kind() == "identifier" && node.parent()?.kind() == "expression_statement";
            let owner = node.parent()?.parent()?;
            let is_top = owner.kind() == "module" || owner.parent().is_some_and(|owner| owner.kind() == "class_definition");
            is_plain.then_some(left).filter(|_| is_top)?
        }
        "property_declaration" => {
            let declared = node.named_children(&mut node.walk()).find(|child| child.kind() == "variable_declaration")?;
            declared.named_child(0)?
        }
        _ => node.child_by_field_name("name")?,
    };
    // `const { a, b } = …` no tiene un nombre que poner.
    if matches!(name.kind(), "object_pattern" | "array_pattern") {
        return None;
    }
    let owner = node.parent();
    let icon = match node.kind() {
        _ if is_function_value(node) => "symbol-function",
        "const_spec" => "symbol-constant",
        "property_declaration" => "symbol-property",
        "variable_declarator" if owner.is_some_and(|owner| owner.kind() == "field_declaration") => return None,
        "variable_declarator" if owner.and_then(|owner| owner.child(0)).is_some_and(|word| word.kind() == "const") => "symbol-constant",
        _ => "symbol-variable",
    };
    Some((icon, name))
}

/// Una clave de JSON o TOML.
fn data_pair(node: Node<'_>) -> Option<(&'static str, Node<'_>)> {
    let (key, value) = match node.child_by_field_name("key") {
        Some(key) => (key.named_child(0)?, node.child_by_field_name("value")?),
        None => (node.named_child(0)?, node.named_child(1)?),
    };
    let icon = match value.kind() {
        "object" | "inline_table" => "symbol-module",
        "array" => "symbol-array",
        "string" => "symbol-string",
        "number" | "integer" | "float" => "symbol-number",
        "true" | "false" | "boolean" => "symbol-boolean",
        _ => "symbol-variable",
    };
    Some((icon, key))
}

fn is_function(kind: &str) -> bool {
    matches!(
        kind,
        "function_item" | "function_definition" | "function_declaration" | "generator_function_declaration" | "function_expression"
            | "method_declaration" | "method_definition" | "constructor_declaration" | "arrow_function" | "closure_expression"
            | "lambda" | "lambda_expression" | "lambda_literal" | "func_literal"
    )
}

fn tidy(name: &str) -> String {
    let words: Vec<&str> = name.split_whitespace().collect();
    let name = words.join(" ");
    match name.char_indices().nth(MAX_NAME) {
        Some((at, _)) => format!("{}…", &name[..at]),
        None => name,
    }
}

/// `div#id.clase`, como lo escribe VS Code.
fn tag_name(tag: Node<'_>, read: &impl Fn(usize, usize) -> String) -> Option<String> {
    let text = |node: Node<'_>| read(node.start_byte(), node.end_byte());
    let mut cursor = tag.walk();
    let mut name = String::new();
    let mut classes = String::new();
    for child in tag.named_children(&mut cursor) {
        match child.kind() {
            "tag_name" => name = text(child),
            "attribute" => {
                let key = child.named_child(0).map(text)?;
                let value = child.named_child(1).map(text).unwrap_or_default();
                let value = value.trim_matches(['"', '\'']);
                match key.as_str() {
                    "id" => name.push_str(&format!("#{value}")),
                    "class" => value.split_whitespace().for_each(|class| classes.push_str(&format!(".{class}"))),
                    _ => {}
                }
            }
            _ => {}
        }
    }
    Some(name + &classes)
}

/// `read` devuelve el texto entre dos bytes del documento.
pub fn outline_of_tree(tree: &Tree, read: impl Fn(usize, usize) -> String) -> Vec<OutlineSymbol> {
    let mut found: Vec<OutlineSymbol> = Vec::new();
    // Sin recursión: un archivo generado puede anidar más de lo que cabe en la pila de un hilo de Android.
    let mut cursor = tree.walk();
    // Los objetos de JavaScript tienen los mismos nodos que JSON, pero ahí no son datos.
    let is_data = tree.root_node().kind() == "document";
    // Por cada nodo en el que se ha entrado, si era un símbolo y si era una función.
    let mut entered: Vec<(bool, bool)> = Vec::new();
    let (mut depth, mut functions) = (0u32, 0u32);
    'walk: while found.len() < MAX_SYMBOLS {
        let node = cursor.node();
        let symbol = symbol_of(node, functions > 0, is_data).and_then(|(icon, name_node)| {
            let name = match name_node.kind() {
                "start_tag" | "self_closing_tag" => tag_name(name_node, &read)?,
                _ => tidy(&read(name_node.start_byte(), name_node.end_byte().min(name_node.start_byte() + 4 * MAX_NAME))),
            };
            (!name.is_empty()).then(|| OutlineSymbol {
                name,
                icon,
                depth,
                start_line: node.start_position().row as u32,
                end_line: node.end_position().row as u32,
                name_byte: name_node.start_byte(),
            })
        });
        let is_symbol = symbol.is_some();
        found.extend(symbol);
        if cursor.goto_first_child() {
            let is_function = is_function(node.kind());
            entered.push((is_symbol, is_function));
            depth += u32::from(is_symbol);
            functions += u32::from(is_function);
            continue;
        }
        while !cursor.goto_next_sibling() {
            if !cursor.goto_parent() {
                break 'walk;
            }
            let (was_symbol, was_function) = entered.pop().unwrap_or_default();
            depth -= u32::from(was_symbol);
            functions -= u32::from(was_function);
        }
    }
    found
}

/// Los títulos de un documento de Markdown. Cada uno llega hasta el siguiente de su nivel.
pub fn outline_of_markdown<'a>(lines: impl Iterator<Item = std::borrow::Cow<'a, str>>) -> Vec<OutlineSymbol> {
    let mut found: Vec<OutlineSymbol> = Vec::new();
    // Los títulos abiertos: su nivel y su puesto en `found`.
    let mut open: Vec<(usize, usize)> = Vec::new();
    let mut fence: Option<(char, usize)> = None;
    let mut byte = 0;
    let mut last_line = 0;
    for (number, line) in (0u32..).zip(lines) {
        let start = byte;
        byte += line.len();
        last_line = number;
        let text = line.trim_end();
        let content = text.trim_start_matches(' ');
        if text.len() - content.len() > 3 {
            continue;
        }
        let mark = content.chars().next().filter(|c| matches!(c, '`' | '~'));
        let length = mark.map_or(0, |mark| content.chars().take_while(|c| *c == mark).count());
        match (fence, mark) {
            (Some((open_mark, open_length)), Some(mark)) if mark == open_mark && length >= open_length && content.chars().all(|c| c == mark) => fence = None,
            (Some(_), _) => {}
            (None, Some(mark)) if length >= 3 => fence = Some((mark, length)),
            _ => {
                let level = content.bytes().take_while(|b| *b == b'#').count();
                let is_title = (1..=6).contains(&level) && content[level..].starts_with([' ', '\t']);
                if !is_title || found.len() >= MAX_SYMBOLS {
                    continue;
                }
                while let Some((_, i)) = open.pop_if(|(other, _)| *other >= level) {
                    found[i].end_line = number.saturating_sub(1);
                }
                open.push((level, found.len()));
                found.push(OutlineSymbol {
                    name: tidy(content.trim_end_matches('#')),
                    icon: "symbol-string",
                    depth: open.len() as u32 - 1,
                    start_line: number,
                    end_line: number,
                    name_byte: start + (text.len() - content.len()),
                });
            }
        }
    }
    for (_, i) in open {
        found[i].end_line = last_line;
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::TreeSitterRegistry;

    /// Una línea por elemento, sangrada según lo que lo contiene.
    fn outline(language: &str, source: &str) -> Vec<String> {
        let registry = TreeSitterRegistry::new();
        let doc = registry.parse_document(language, source).unwrap();
        let found = doc.outline(|start, end| source[start..end].to_owned());
        found.iter().map(|s| format!("{}{} {}", "  ".repeat(s.depth as usize), s.icon.trim_start_matches("symbol-"), s.name)).collect()
    }

    #[test]
    fn code_shows_what_it_declares() {
        let rust = "const N: u8 = 1;\nstruct A { x: u8 }\nenum E { Uno }\nimpl<T> Tr for A {\n fn f(&self) { let y = 1; fn dentro() {} }\n}\nmod m { trait T { fn g(); } }";
        let expected = ["constant N", "structure A", "  field x", "enum E", "  enum-member Uno", "class A", "  method f", "    function dentro", "module m", "  interface T", "    method g"];
        assert_eq!(outline("rust", rust), expected);

        let ts = "const a = 1;\nlet { b } = c;\nexport const f = (x) => { const no = 1; const si = () => 1; };\nclass K { p = 1; constructor() {} m() {} }\ninterface I { q: string }\nenum E { X }\ntype T = string;";
        let expected = ["constant a", "function f", "  function si", "class K", "  property p", "  method constructor", "  method m", "interface I", "  property q", "enum E", "type-parameter T"];
        assert_eq!(outline("typescript", ts), expected);

        let python = "X = 1\na.b = 2\nclass C:\n    y = 2\n    def m(self):\n        z = 3\n        def dentro(): pass\ndef f(): pass";
        assert_eq!(outline("python", python), ["variable X", "class C", "  variable y", "  method m", "    function dentro", "function f"]);
    }

    #[test]
    fn c_like_names_are_found_under_their_types() {
        let c = "#define N 3\nstruct P { int x; char *nombre[3]; };\nstatic char *leer(int a) { int b; return 0; }\ntypedef struct { int z; } Q;\nenum E { UNO };";
        let expected = ["constant N", "structure P", "  field x", "  field nombre", "function leer", "interface Q", "  field z", "enum E", "  enum-member UNO"];
        assert_eq!(outline("c", c), expected);
        let cpp = "namespace n { class K { public: void m() {} int &r(); }; }\nvoid n::K::s() {}";
        assert_eq!(outline("cpp", cpp), ["module n", "  class K", "    method m", "    field r", "function n::K::s"]);
        let go = "package p\nconst C = 1\nvar v int\ntype S struct { A int }\nfunc (s S) M() { x := 1 }\nfunc F() {}";
        assert_eq!(outline("go", go), ["constant C", "variable v", "structure S", "  field A", "method M", "function F"]);
        let java = "class A { int x = 1; A() {} void m() { int no; } enum E { UNO } }";
        assert_eq!(outline("java", java), ["class A", "  field x", "  constructor A", "  method m", "  enum E", "    enum-member UNO"]);
        let kotlin = "class A(val z: Int) {\n  val x = 1\n  fun m() { val no = 1 }\n}\nobject O\nfun f() {}";
        assert_eq!(outline("kotlin", kotlin), ["class A", "  property x", "  method m", "class O", "function f"]);
        assert_eq!(outline("bash", "A=1\nf() { B=2; }"), ["variable A", "function f"]);
    }

    #[test]
    fn data_and_pages_show_their_structure() {
        let json = "{\"a\": {\"b\": [1, {\"c\": true}]}, \"d\": \"x\", \"e\": 2, \"f\": null}";
        assert_eq!(outline("json", json), ["module a", "  array b", "    boolean c", "string d", "number e", "variable f"]);
        assert_eq!(outline("toml", "x = 1\n[a.b]\ny = \"z\""), ["number x", "module a.b", "  string y"]);
        assert_eq!(outline("css", ".a,\n.b { color: red }\n@media print { p { top: 0 } }"), ["class .a, .b", "module print", "  class p"]);
        assert_eq!(outline("html", "<main id=\"m\" class=\"a b\"><br/><p>x</p></main>"), ["field main#m.a.b", "  field br", "  field p"]);
        // Los objetos de JavaScript no son datos.
        assert_eq!(outline("javascript", "const x = { a: 1, 'b': 2 };"), ["constant x"]);
    }

    #[test]
    fn markdown_shows_its_titles() {
        let text = "# Uno\n\n## Dos ##\n```sh\n# no\n```\n### Tres\n## Cuatro\n#no\n    # tampoco\n# Cinco\nfin\n";
        let found = outline_of_markdown(text.split_inclusive('\n').map(Into::into));
        let shown: Vec<_> = found.iter().map(|s| (s.name.as_str(), s.depth, s.start_line, s.end_line)).collect();
        assert_eq!(shown, [("# Uno", 0, 0, 9), ("## Dos", 1, 2, 6), ("### Tres", 2, 6, 6), ("## Cuatro", 1, 7, 9), ("# Cinco", 0, 10, 11)]);
        assert_eq!(&text[found[3].name_byte..][..9], "## Cuatro");
    }
}
