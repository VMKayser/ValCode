["if" "else" "for" "range" "switch" "case" "default" "select" "break" "continue" "return" "goto" "fallthrough"
 "defer" "go" "import"] @keyword.control
(call_expression function: (identifier) @entity.name.function)
(call_expression function: (selector_expression field: (field_identifier) @entity.name.function))
(function_declaration name: (identifier) @entity.name.function)
(method_declaration name: (field_identifier) @entity.name.function)
(package_clause (package_identifier) @entity.name.type)
(const_spec name: (identifier) @variable.other.constant)
