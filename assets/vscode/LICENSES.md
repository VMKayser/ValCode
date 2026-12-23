# Gramáticas y temas de VS Code

`vscode.zip` sale de las extensiones de [VS Code 1.151.1](https://github.com/microsoft/vscode/tree/1.151.1/extensions), © Microsoft Corporation, licencia MIT. Lo genera `scripts/update-vscode-assets.py`, que solo quita espacios y comentarios y junta cada tema con los que incluye.
Muchas gramáticas vienen a su vez de otros proyectos:

## bat

- mmims/language-batchfile: MIT, https://github.com/mmims/language-batchfile (6154ae25a24e)

## clojure

- atom/language-clojure: MIT, https://github.com/atom/language-clojure (45bdb881501d)

## coffeescript

- atom/language-coffee-script: MIT, https://github.com/atom/language-coffee-script (0f6db9143663)

## cpp

- jeff-hykin/better-cpp-syntax: MIT, https://github.com/jeff-hykin/better-cpp-syntax (2fe8b635aa58)

  ```text
  ['MIT License', '', 'Copyright (c) 2019 Jeff Hykin', '', 'Permission is hereby granted, free of charge, to any person obtaining a copy', 'of this software and associated documentation files (the "Software"), to deal', 'in the Software without restriction, including without limitation the rights', 'to use, copy, modify, merge, publish, distribute, sublicense, and/or sell', 'copies of the Software, and to permit persons to whom the Software is', 'furnished to do so, subject to the following conditions:', '', 'The above copyright notice and this permission notice shall be included in all', 'copies or substantial portions of the Software.', '', 'THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR', 'IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,', 'FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE', 'AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER', 'LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,', 'OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE', 'SOFTWARE.']
  ```

- jeff-hykin/better-c-syntax: MIT, https://github.com/jeff-hykin/better-c-syntax (34712a6106a4)
- textmate/c.tmbundle: TextMate Bundle License, https://github.com/textmate/c.tmbundle (60daf83b9d45)

  ```text
  Copyright (c) textmate-c.tmbundle authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```

- NVIDIA/cuda-cpp-grammar: MIT, https://github.com/NVIDIA/cuda-cpp-grammar (81e88eaec517)

## csharp

- dotnet/csharp-tmLanguage: MIT, https://github.com/dotnet/csharp-tmLanguage (61acf50cb1c7)

## css

- microsoft/vscode-css: MIT License, https://github.com/microsoft/vscode-css (de9e6beee756)

  ```text
  MIT License

  Copyright (c) Microsoft Corporation.

  Permission is hereby granted, free of charge, to any person obtaining
  a copy of this software and associated documentation files (the
  "Software"), to deal in the Software without restriction, including
  without limitation the rights to use, copy, modify, merge, publish,
  distribute, sublicense, and/or sell copies of the Software, and to
  permit persons to whom the Software is furnished to do so, subject to
  the following conditions:

  The above copyright notice and this permission notice shall be
  included in all copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
  EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
  MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
  NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
  LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
  OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
  WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

  --------------------------------------------------------------------

  This package was derived from a TextMate bundle located at
  https://github.com/textmate/css.tmbundle and distributed under the following
  license, located in `README.mdown`:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.
  ```


## dart

- dart-lang/dart-syntax-highlight: BSD, https://github.com/dart-lang/dart-syntax-highlight (122ddbf14fa4)

  ```text
  Copyright 2020, the Dart project authors.

  Redistribution and use in source and binary forms, with or without
  modification, are permitted provided that the following conditions are
  met:

      * Redistributions of source code must retain the above copyright
      notice, this list of conditions and the following disclaimer.
      * Redistributions in binary form must reproduce the above
      copyright notice, this list of conditions and the following
      disclaimer in the documentation and/or other materials provided
      with the distribution.
      * Neither the name of Google LLC nor the names of its
      contributors may be used to endorse or promote products derived
      from this software without specific prior written permission.

  THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
  "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
  LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
  A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
  OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
  SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
  LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
  DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
  THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
  (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
  OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
  ```


## diff

- textmate/diff.tmbundle: TextMate Bundle License, https://github.com/textmate/diff.tmbundle (0593bb775eab)

  ```text
  Copyright (c) textmate-diff.tmbundle project authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## docker

- language-docker: Apache-2.0, https://github.com/moby/moby (bea959c7b793)

## dotenv

- dotenv-org/dotenv-vscode: MIT License, https://github.com/dotenv-org/dotenv-vscode (3b4caf3398b3)

  ```text
  MIT License

  Copyright (c) 2022 Scott Motte

  Permission is hereby granted, free of charge, to any person obtaining a copy
  of this software and associated documentation files (the "Software"), to deal
  in the Software without restriction, including without limitation the rights
  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
  copies of the Software, and to permit persons to whom the Software is
  furnished to do so, subject to the following conditions:

  The above copyright notice and this permission notice shall be included in all
  copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
  SOFTWARE.
  ```


## fsharp

- ionide/ionide-fsgrammar: MIT, https://github.com/ionide/ionide-fsgrammar (0cb968a4b8fd)

## git-base

- textmate/git.tmbundle: MIT, https://github.com/textmate/git.tmbundle (5870cf3f8aba)

  ```text
  Copyright (c) 2008 Tim Harper

  Permission is hereby granted, free of charge, to any person obtaining
  a copy of this software and associated documentation files (the"
  Software"), to deal in the Software without restriction, including
  without limitation the rights to use, copy, modify, merge, publish,
  distribute, sublicense, and/or sell copies of the Software, and to
  permit persons to whom the Software is furnished to do so, subject to
  the following conditions:

  The above copyright notice and this permission notice shall be
  included in all copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
  EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
  MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
  NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
  LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
  OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
  WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
  ```

- walles/git-commit-message-plus: MIT, https://github.com/walles/git-commit-message-plus (35a079dea5a9)

  ```text
  Copyright (c) 2023 Johan Walles <johan.walles@gmail.com>

  Permission is hereby granted, free of charge, to any person obtaining
  a copy of this software and associated documentation files (the"
  Software"), to deal in the Software without restriction, including
  without limitation the rights to use, copy, modify, merge, publish,
  distribute, sublicense, and/or sell copies of the Software, and to
  permit persons to whom the Software is furnished to do so, subject to
  the following conditions:

  The above copyright notice and this permission notice shall be
  included in all copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
  EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
  MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
  NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
  LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
  OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
  WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
  ```


## go

- go-syntax: MIT, https://github.com/worlpaker/go-syntax (4a9b120a52c3)

## groovy

- textmate/groovy.tmbundle: TextMate Bundle License, https://github.com/textmate/groovy.tmbundle (85d8f7c97ae4)

  ```text
  Copyright (c) textmate-groovy.tmbundle project authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## handlebars

- daaain/Handlebars: MIT, https://github.com/daaain/Handlebars (0ffd0a2d95bf)

  ```text
  -- Credits

  Adapted from the great sublime-text-handlebars package by Nicholas Westlake.

  Thanks a lot to all the generous contributors (in alphabetical order): @bittersweetryan, @bradcliffe, @calumbrodie, @duncanbeevers, @hlvnst, @jonschlinkert, @Krutius, @samselikoff, @utkarshkukreti, @zeppelin

  -- License

  (The MIT License)

  Copyright (c) daaain/Handlebars project authors

  Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the 'Software'), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

  The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED 'AS IS', WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
  ```


## hlsl

- shaders-tmLanguage: MIT, https://github.com/tgjones/shaders-tmLanguage (87c0dca3a391)

## html

- textmate/html.tmbundle: TextMate Bundle License, https://github.com/textmate/html.tmbundle (0c3d5ee54de3)

  ```text
  Copyright (c) textmate-html.tmbundle project authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## ini

- textmate/ini.tmbundle: TextMate Bundle License, https://github.com/textmate/ini.tmbundle (2af0cbb07049)

  ```text
  Copyright (c) textmate-ini.tmbundle project authors

  If not otherwise specified (see below), files in this folder fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## java

- redhat-developer/vscode-java: MIT, https://github.com/redhat-developer/vscode-java (28e59628a8ea)

  ```text
  Copyright (c) 2014 GitHub Inc.

  Permission is hereby granted, free of charge, to any person obtaining
  a copy of this software and associated documentation files (the
  "Software"), to deal in the Software without restriction, including
  without limitation the rights to use, copy, modify, merge, publish,
  distribute, sublicense, and/or sell copies of the Software, and to
  permit persons to whom the Software is furnished to do so, subject to
  the following conditions:

  The above copyright notice and this permission notice shall be
  included in all copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
  EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
  MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
  NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
  LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
  OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
  WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

  --------------------------------------------------------------------

  This package was derived from a TextMate bundle located at
  https://github.com/textmate/java.tmbundle and distributed under the following
  license, located in `README.mdown`:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.
  ```


## javascript

- microsoft/TypeScript-TmLanguage: MIT, https://github.com/microsoft/TypeScript-TmLanguage (3133e3d914db)
- textmate/javascript.tmbundle: TextMate Bundle License, https://github.com/textmate/javascript.tmbundle (fccf0af0c954)

  ```text
  Copyright (c) textmate-javascript.tmbundle project authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## json

- microsoft/vscode-JSON.tmLanguage: MIT, https://github.com/microsoft/vscode-JSON.tmLanguage (9bd83f1c252b)
- jeff-hykin/better-snippet-syntax: MIT, https://github.com/jeff-hykin/better-snippet-syntax (2b1bb124cb2b)

## julia

- JuliaEditorSupport/atom-language-julia: MIT, https://github.com/JuliaEditorSupport/atom-language-julia (dbaa99358d1d)

## latex

- jlelong/vscode-latex-basics: MIT, https://github.com/jlelong/vscode-latex-basics (0837e7aab6b7)

  ```text
  Copyright (c) vscode-latex-basics authors

  If not otherwise specified (see below), files in this repository fall under the MIT License


  The file syntaxes/LaTeX.tmLanguage.json is based on https://github.com/textmate/latex.tmbundle/blob/master/Syntaxes/LaTeX.plist
  but has been largely modified. The original file falls under the following license

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  The file syntaxes/markdown-latex-combined.tmLanguage.json is generated from the Markdown grammar
  included in VSCode and falls under the license described in markdown-latex-combined-license.txt.

  The file syntaxes/cpp-grammar-bailout.tmLanguage.json is generated from https://github.com/jeff-hykin/better-cpp-syntax
  and falls under the license described in cpp-bailout-license.txt.
  ```


## less

- language-less: MIT, https://github.com/radium-v/Better-Less (63c0cba9792e)

## log

- vscode-logfile-highlighter: MIT, https://github.com/emilast/vscode-logfile-highlighter (d3de1dfef09b)

## lua

- sumneko/lua.tmbundle: TextMate Bundle License, https://github.com/sumneko/lua.tmbundle (b295d83bf0e9)

  ```text
  Copyright (c) sumneko-lua.tmbundle project authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## make

- fadeevab/make.tmbundle: TextMate Bundle License, https://github.com/fadeevab/make.tmbundle (1d4c0b541959)

  ```text
  Copyright (c) textmate-make.tmbundle project authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## markdown-basics

- textmate/markdown.tmbundle: TextMate Bundle License, https://github.com/textmate/markdown.tmbundle (11cf764606cb)

  ```text
  Copyright (c) markdown.tmbundle authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```

- microsoft/vscode-markdown-tm-grammar: MIT, https://github.com/microsoft/vscode-markdown-tm-grammar (0812fc4b190e)

## markdown-math

- James-Yu/LaTeX-Workshop: MIT, https://github.com/James-Yu/LaTeX-Workshop (e4cd86f17315)

## objective-c

- jeff-hykin/better-objcpp-syntax: MIT, https://github.com/jeff-hykin/better-objcpp-syntax (5a7eb15eee38)
- jeff-hykin/better-objc-syntax: MIT, https://github.com/jeff-hykin/better-objc-syntax (119b75fb1f4d)

## perl

- textmate/perl.tmbundle: TextMate Bundle License, https://github.com/textmate/perl.tmbundle (a85927a902d6)

  ```text
  Copyright (c) textmate-perl.tmbundle project authors

  If not otherwise specified (see below), files in this repository fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## php

- language-php: MIT, https://github.com/KapitanOczywisty/language-php (14d55df14b91)

## powershell

- PowerShell/EditorSyntax: MIT, https://github.com/PowerShell/EditorSyntax (23eed76d483c)

## pug

- davidrios/pug-tmbundle: MIT, https://github.com/davidrios/pug-tmbundle (ae1dd60ca4aa)

## python

- MagicStack/MagicPython: MIT, https://github.com/MagicStack/MagicPython (7d0f2b22a5ad)

## r

- REditorSupport/vscode-R: MIT, https://github.com/REditorSupport/vscode-R-syntax (b19999607072)

## razor

- dotnet/razor: MIT, https://github.com/dotnet/roslyn (7a33db14140e)

  ```text
  MIT License

  Copyright (c) .NET Foundation and Contributors
  All Rights Reserved

  Permission is hereby granted, free of charge, to any person obtaining a copy
  of this software and associated documentation files (the "Software"), to deal
  in the Software without restriction, including without limitation the rights
  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
  copies of the Software, and to permit persons to whom the Software is
  furnished to do so, subject to the following conditions:

  The above copyright notice and this permission notice shall be included in all
  copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
  SOFTWARE.
  ```


## restructuredtext

- trond-snekvik/vscode-rst: MIT, https://github.com/trond-snekvik/vscode-rst (7f2d6bb4e206)

## ruby

- Shopify/ruby-lsp: MIT License, https://github.com/Shopify/ruby-lsp (e044408a069f)

  ```text
  The MIT License (MIT)

  Copyright (c) 2022-present, Shopify Inc.

  Permission is hereby granted, free of charge, to any person obtaining a copy
  of this software and associated documentation files (the "Software"), to deal
  in the Software without restriction, including without limitation the rights
  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
  copies of the Software, and to permit persons to whom the Software is
  furnished to do so, subject to the following conditions:

  The above copyright notice and this permission notice shall be included in
  all copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
  THE SOFTWARE.

  ================================================================================
  The following files and related configuration in package.json are based on a
  sequence of adaptions: grammars/ruby.cson.json, grammars/erb.cson.json,
  languages/erb.json.

  Copyright (c) 2016 Peng Lv
  Copyright (c) 2017-2019 Stafford Brunk
  https://github.com/rubyide/vscode-ruby

      Released under the MIT license
      https://github.com/rubyide/vscode-ruby/blob/main/LICENSE.txt

  Copyright (c) 2014 GitHub Inc.
  https://github.com/atom/language-ruby

      Released under the MIT license
      https://github.com/atom/language-ruby/blob/master/LICENSE.md

  https://github.com/textmate/ruby.tmbundle
      https://github.com/textmate/ruby.tmbundle#license
  ```


## rust

- rust-syntax: MIT, https://github.com/dustypomerleau/rust-syntax (24e041c9b0bd)

## scss

- atom/language-sass: MIT, https://github.com/atom/language-sass (f52ab12f7f93)

## shaderlab

- shaders-tmLanguage: MIT, https://github.com/tgjones/shaders-tmLanguage (c72c8b39380b)

## shellscript

- jeff-hykin/better-shell-syntax: MIT, https://github.com/jeff-hykin/better-shell-syntax (35020b0bd79a)

## sql

- microsoft/vscode-mssql: MIT, https://github.com/microsoft/vscode-mssql (684648ee5414)

## swift

- jtbandes/swift-tmlanguage: MIT, https://github.com/jtbandes/swift-tmlanguage (2be007b6bc88)
- vscode-swift: MIT, https://github.com/owensd/vscode-swift (cec27af6662e)

  ```text
  The MIT License (MIT)

  Copyright (c) 2015 David Owens II

  Permission is hereby granted, free of charge, to any person obtaining a copy
  of this software and associated documentation files (the "Software"), to deal
  in the Software without restriction, including without limitation the rights
  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
  copies of the Software, and to permit persons to whom the Software is
  furnished to do so, subject to the following conditions:

  The above copyright notice and this permission notice shall be included in all
  copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
  ```


## typescript-basics

- TypeScript-TmLanguage: MIT, https://github.com/microsoft/TypeScript-TmLanguage (48f608692aa6)

## vb

- textmate/asp.vb.net.tmbundle: TextMate Bundle License, https://github.com/textmate/asp.vb.net.tmbundle (72d44550b328)

  ```text
  Copyright (c) textmate-asp.vb.net.tmbundle project authors

  If not otherwise specified (see below), files in this folder fall under the following license:

  Permission to copy, use, modify, sell and distribute this
  software is granted. This software is provided "as is" without
  express or implied warranty, and with no claim as to its
  suitability for any purpose.

  An exception is made for files in readable text which contain their own license information,
  or files where an accompanying file exists (in the same directory) with a "-license" suffix added
  to the base-name name of the original file, and an extension of txt, html, or similar. For example
  "tidy" is accompanied by "tidy-license.txt".
  ```


## xml

- atom/language-xml: MIT, https://github.com/atom/language-xml (7bc75dfe779a)

## yaml

- RedCMD/YAML-Syntax-Highlighter: MIT, https://github.com/RedCMD/YAML-Syntax-Highlighter (53d38bbc66b7)

  ```text
  MIT License

  Copyright 2024 RedCMD

  Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the “Software”), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

  The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

  THE SOFTWARE IS PROVIDED “AS IS”, WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
  ```


## theme-abyss

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-kimbie-dark

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-monokai

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-monokai-dimmed

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-quietlight

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-red

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-solarized-dark

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-solarized-light

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)

## theme-tomorrow-night-blue

- Colorsublime-Themes: MIT, https://github.com/Colorsublime/Colorsublime-Themes (c10fdd8b1444)
