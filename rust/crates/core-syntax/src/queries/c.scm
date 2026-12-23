["if" "else" "for" "while" "do" "switch" "case" "default" "break" "continue" "return" "goto"
 "#define" "#include" "#if" "#ifdef" "#ifndef" "#elif" "#else" "#endif" (preproc_directive)] @keyword.control
[(primitive_type) (sized_type_specifier)] @storage.type
((preproc_arg) @constant.numeric (#match? @constant.numeric "^\\s*[0-9]"))
(null) @constant.language
(preproc_def name: (identifier) @entity.name.function.preprocessor)
(preproc_ifdef name: (identifier) @entity.name.function.preprocessor)
(preproc_function_def name: (identifier) @entity.name.function.preprocessor)
[(true) (false)] @constant.language
