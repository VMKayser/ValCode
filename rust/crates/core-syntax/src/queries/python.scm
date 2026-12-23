; Las reglas de estos archivos van detrás de las de cada gramática y mandan sobre ellas: dejan los
; colores como los de VS Code. Sus nombres son ámbitos TextMate.
["if" "elif" "else" "for" "while" "break" "continue" "return" "try" "except" "finally" "raise" "with" "as"
 "import" "from" "pass" "del" "yield" "await" "assert" "match" "case"] @keyword.control
["and" "or" "not" "in" "is" "not in" "is not"] @keyword
((identifier) @variable.language (#any-of? @variable.language "self" "cls"))
((identifier) @support.type
  (#any-of? @support.type "bool" "bytearray" "bytes" "classmethod" "complex" "dict" "float" "frozenset" "int"
   "list" "object" "property" "set" "slice" "staticmethod" "str" "super" "tuple" "type"))
((identifier) @support.type (#match? @support.type "^[A-Z][A-Za-z]*(Error|Exception|Warning)$"))
((identifier) @constant.language (#any-of? @constant.language "NotImplemented" "Ellipsis"))
(parameters (identifier) @variable (#any-of? @variable "self" "cls"))
(for_statement "in" @keyword.control)
(for_in_clause "in" @keyword.control)
(class_definition name: (identifier) @entity.name.type)
