["if" "else" "for" "while" "do" "switch" "case" "default" "break" "continue" "return" "throw" "try" "catch"
 "finally" "new" "assert" "yield"] @keyword.control
((type_identifier) @storage.type (#eq? @storage.type "var"))
(super) @variable.language
["class" "interface" "enum" "record" "extends" "implements" "public" "private" "protected" "static" "final"
 "abstract" "native" "synchronized" "transient" "volatile" "strictfp" "throws"] @storage.modifier
[(type_identifier) (integral_type) (floating_point_type) (boolean_type) (void_type)] @storage.type.java
(formal_parameter name: (identifier) @variable.parameter)
(catch_formal_parameter name: (identifier) @variable.parameter)
(spread_parameter (variable_declarator name: (identifier) @variable.parameter))
(constructor_declaration name: (identifier) @entity.name.function)
(superclass (type_identifier) @entity.other.inherited-class)
(super_interfaces (type_list (type_identifier) @entity.other.inherited-class))
(extends_interfaces (type_list (type_identifier) @entity.other.inherited-class))
[(marker_annotation name: (identifier) @storage.type.annotation.java) (annotation name: (identifier) @storage.type.annotation.java)]
(enum_constant name: (identifier) @constant.other.enum)
