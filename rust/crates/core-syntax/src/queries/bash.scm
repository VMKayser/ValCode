["if" "then" "else" "elif" "fi" "for" "in" "do" "done" "while" "until" "case" "esac" "select"] @keyword.control
["local" "export" "declare" "typeset" "readonly"] @storage.modifier
(command argument: (word) @string.unquoted)
(file_redirect destination: (word) @string.unquoted)
((word) @constant.other.option (#match? @constant.other.option "^-"))
((word) @constant.numeric (#match? @constant.numeric "^[0-9]+$"))
(number) @constant.numeric
((command_name (word) @keyword.control) (#any-of? @keyword.control "return" "break" "continue"))
(for_statement [(word) (number)] @string.unquoted)
((command_name (word) @support.function.builtin)
  (#any-of? @support.function.builtin "alias" "cd" "echo" "eval" "exec" "exit" "printf" "pwd" "read" "set" "shift"
   "source" "test" "trap" "type" "ulimit" "umask" "wait"))
