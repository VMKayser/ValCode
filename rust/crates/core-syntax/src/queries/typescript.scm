["is" "asserts" "infer" "satisfies"] @keyword
["interface" "type" "enum" "namespace" "module"] @storage.type
["abstract" "declare" "implements" "override" "private" "protected" "public" "readonly"] @storage.modifier
(import_statement "type" @keyword.control)
(predefined_type) @support.type
(predefined_type "void" @support.type)
(literal_type [(null) (undefined)] @support.type)
(property_signature name: (property_identifier) @variable.object.property)
(public_field_definition name: (property_identifier) @variable.object.property)
(required_parameter pattern: (identifier) @variable.parameter)
(optional_parameter pattern: (identifier) @variable.parameter)
(enum_body [(property_identifier) @variable.other.enummember (enum_assignment name: (property_identifier) @variable.other.enummember)])
(extends_clause value: (identifier) @entity.other.inherited-class)
(implements_clause (type_identifier) @entity.other.inherited-class)
(extends_type_clause type: (type_identifier) @entity.other.inherited-class)
