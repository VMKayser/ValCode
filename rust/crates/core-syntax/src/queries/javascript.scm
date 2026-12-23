["if" "else" "for" "while" "do" "switch" "case" "default" "break" "continue" "return" "throw" "try" "catch"
 "finally" "import" "export" "from" "as" "await" "yield" "with" "debugger"] @keyword.control
(method_definition name: (property_identifier) @storage.type (#eq? @storage.type "constructor"))
(regex) @string.regexp
((identifier) @variable (#any-of? @variable "module" "console" "window" "document"))
