["if" "else" "for" "while" "do" "switch" "case" "default" "break" "continue" "return" "goto"
 "#define" "#include" "#if" "#ifdef" "#ifndef" "#elif" "#else" "#endif" (preproc_directive)] @keyword.control
[(primitive_type) (sized_type_specifier)] @storage.type
((preproc_arg) @constant.numeric (#match? @constant.numeric "^\\s*[0-9]"))
(null) @constant.language
(preproc_def name: (identifier) @entity.name.function.preprocessor)
(preproc_ifdef name: (identifier) @entity.name.function.preprocessor)
(preproc_function_def name: (identifier) @entity.name.function.preprocessor)
[(true) (false)] @constant.language
["struct" "union" "enum"] @storage.type
"typedef" @keyword
["const" "extern" "inline" "register" "static" "volatile"] @storage.modifier
(parameter_declaration declarator: (identifier) @variable.parameter)
(parameter_declaration declarator: (pointer_declarator declarator: (identifier) @variable.parameter))
(parameter_declaration declarator: (pointer_declarator declarator: (pointer_declarator declarator: (identifier) @variable.parameter)))
(char_literal) @string.quoted
