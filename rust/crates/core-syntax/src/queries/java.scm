["if" "else" "for" "while" "do" "switch" "case" "default" "break" "continue" "return" "throw" "try" "catch"
 "finally" "new" "assert" "yield"] @keyword.control
((type_identifier) @storage.type (#eq? @storage.type "var"))
(super) @variable.language
