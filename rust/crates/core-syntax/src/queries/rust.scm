["if" "else" "match" "for" "while" "loop" "return" "break" "continue" "await" "yield"] @keyword.control
[(integer_literal) (float_literal)] @constant.numeric
(primitive_type) @storage.type
((type_identifier) @variable.language (#eq? @variable.language "Self"))
((identifier) @variable.other.constant (#match? @variable.other.constant "^[A-Z][A-Z0-9_]*$"))
((identifier) @entity.name.type (#any-of? @entity.name.type "Some" "None" "Ok" "Err"))
(scoped_identifier path: (identifier) @entity.name.type)
(scoped_identifier path: (scoped_identifier name: (identifier) @entity.name.type))
(scoped_type_identifier path: (identifier) @entity.name.type)
(scoped_type_identifier path: (scoped_identifier name: (identifier) @entity.name.type))
(scoped_use_list path: (identifier) @entity.name.type)
(scoped_use_list path: (scoped_identifier name: (identifier) @entity.name.type))
