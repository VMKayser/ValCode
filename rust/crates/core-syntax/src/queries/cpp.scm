["try" "catch" "throw" "new" "delete" "using" "co_await" "co_return" "co_yield"] @keyword.control
(auto) @storage.type
(namespace_identifier) @entity.name.type
(using_declaration "namespace" (identifier) @entity.name.type)
["class" "namespace" "template" "typename"] @storage.type
["public" "private" "protected"] @storage.type.modifier
["virtual" "explicit" "friend" "constexpr" "mutable" "final" "override" "noexcept"] @storage.modifier
(parameter_declaration declarator: (reference_declarator (identifier) @variable.parameter))
