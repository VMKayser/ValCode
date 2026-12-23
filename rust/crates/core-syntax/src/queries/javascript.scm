; También valen para TypeScript.
["if" "else" "for" "while" "do" "switch" "case" "default" "break" "continue" "return" "throw" "try" "catch"
 "finally" "import" "export" "from" "as" "await" "yield" "with" "debugger"] @keyword.control
["class" "function" "let" "const" "var"] @storage.type
["async" "static" "extends"] @storage.modifier
"=>" @storage.type
(class_declaration name: (_) @entity.name.type.class)
(arrow_function parameter: (identifier) @variable.parameter)
(method_definition name: (property_identifier) @storage.type (#eq? @storage.type "constructor"))
(regex) @string.regexp
((identifier) @variable (#any-of? @variable "module" "console" "window" "document"))
(regex_flags) @keyword
(method_definition ["get" "set"] @storage.type)
(lexical_declaration kind: "const" (variable_declarator name: (identifier) @variable.other.constant))
(for_in_statement kind: "const" left: (identifier) @variable.other.constant)
(variable_declarator name: (identifier) @entity.name.function value: [(arrow_function) (function_expression)])
((identifier) @variable.other.constant (#match? @variable.other.constant "^[A-Z][A-Z0-9_]+$"))
