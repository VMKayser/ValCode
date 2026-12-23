["if" "else" "for" "range" "switch" "case" "default" "select" "break" "continue" "return" "goto" "fallthrough"
 "defer" "go" "import"] @keyword.control
(call_expression function: (identifier) @entity.name.function)
(call_expression function: (selector_expression field: (field_identifier) @entity.name.function))
(function_declaration name: (identifier) @entity.name.function)
(method_declaration name: (field_identifier) @entity.name.function)
(package_clause (package_identifier) @entity.name.type)
(const_spec name: (identifier) @variable.other.constant)
(rune_literal) @constant.other.rune
((type_identifier) @storage.type.numeric.go
  (#any-of? @storage.type.numeric.go "bool" "byte" "complex64" "complex128" "error" "float32"
   "float64" "int" "int8" "int16" "int32" "int64" "rune" "string" "uint" "uint8" "uint16" "uint32" "uint64" "uintptr"))
(parameter_declaration name: (identifier) @variable.parameter)
(variadic_parameter_declaration name: (identifier) @variable.parameter)
