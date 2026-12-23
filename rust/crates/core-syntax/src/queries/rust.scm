["if" "else" "match" "for" "while" "loop" "return" "break" "continue" "await" "yield"] @keyword.control
[(integer_literal) (float_literal)] @constant.numeric
(primitive_type) @storage.type
((type_identifier) @variable.language (#eq? @variable.language "Self"))
((identifier) @entity.name.type (#match? @entity.name.type "^[A-Z]"))
(macro_invocation macro: (identifier) @entity.name.function.macro)
(lifetime (identifier) @entity.name.type.lifetime)
((identifier) @constant.other.caps (#match? @constant.other.caps "^[A-Z][A-Z0-9_]+$"))
(scoped_identifier path: (identifier) @entity.name.type)
(scoped_identifier path: (scoped_identifier name: (identifier) @entity.name.type))
(scoped_type_identifier path: (identifier) @entity.name.type)
(scoped_type_identifier path: (scoped_identifier name: (identifier) @entity.name.type))
(scoped_use_list path: (identifier) @entity.name.type)
(scoped_use_list path: (scoped_identifier name: (identifier) @entity.name.type))
["let" "const" "struct" "enum" "trait" "type" "union"] @storage.type
["pub" "static" (mutable_specifier)] @storage.modifier
(parameter pattern: (identifier) @variable)
(closure_parameters (identifier) @variable)
