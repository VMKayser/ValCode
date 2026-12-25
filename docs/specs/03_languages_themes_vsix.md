# Especificación Bloque C: Motor Universal Multilenguaje (3 Niveles), `settings.json` e Importador `.vsix`

Esta especificación define cómo **ValCode** soporta la gran mayoría de los lenguajes de programación sin hardcodear lógica por lenguaje en la UI, cómo integra **LSP Semantic Tokens**, cómo gestiona el esquema de configuración compatible con VS Code y cómo importa temas, gramáticas e iconos `.vsix` de forma segura. Los programas de las extensiones se tratan en [04_extension_host.md](04_extension_host.md).

---

## 1. Motor Multilenguaje en 3 Niveles

```mermaid
flowchart TB
    FileOpen["Archivo abierto (nombre, extensión, shebang, settings.json)"] --> LangDetect["core-languages: Resolver LanguageId"]
    LangDetect --> Tier1Check{"¿Existe gramática Tree-sitter estática?"}
    Tier1Check -- "Sí (18+ principales)" --> Tier1["Nivel 1: Tree-sitter Incremental (< 1 ms, Fold, Outline, Indent)"]
    Tier1Check -- "No" --> Tier2["Nivel 2: motor TextMate propio (gramáticas de VS Code y de extensiones)"]
    Tier1 --> BaseSpans["Spans Sintácticos Base"]
    Tier2 --> BaseSpans
    LangDetect --> LspCheck{"¿LSP configurado e instalado en Termux?"}
    LspCheck -- "Sí" --> Tier3["Nivel 3: LSP (Completado, Diagnósticos, F12) + Semantic Tokens"]
    Tier3 --> Merge["SemanticTokens::paint (Superposición sobre Spans Base)"]
    BaseSpans --> Merge
    LspCheck -- "No" --> FinalSpans["StyledSpans listos para ViewportFrame"]
    Merge --> FinalSpans
```

### Reglas de Detección y Precedencia del Lenguaje
1. `files.associations` en `settings.json` (máxima prioridad; permite asociar patrones glob como `"*.mdx": "markdown"`).
2. Selección manual temporal en la Status Bar (sobrescribe la sesión del documento abierto).
3. Coincidencia exacta de nombre de archivo (`Cargo.toml`, `Dockerfile`, `Makefile`, `CMakeLists.txt`, `.gitignore`).
4. Extensión de archivo (`.rs`, `.py`, `.ts`, `.tsx`, `.kt`, etc.).
5. Shebang en primera línea (`#!/usr/bin/env python3`, `#!/bin/bash`, `#!/usr/bin/env node`).
6. Fallback final: `plaintext`.

---

## 2. Nivel 1 — Tree-sitter Estático (18+ Lenguajes Principales)

En cumplimiento de la política `W^X` de Android (sin descargar ni ejecutar `dlopen()` sobre librerías compartidas externas), los parsers más usados se enlazan estáticamente dentro de `libvalcode_core.so` (~5–7 MB en ARM64):

| Categoría | Lenguajes en Nivel 1 | Capacidades AST Integradas |
| :--- | :--- | :--- |
| **Sistemas** | Rust, C, C++, Go, Zig | `highlights.scm`, `folds.scm`, `outline.scm`, `indents.scm` |
| **Web** | JavaScript, TypeScript, JSX, TSX, HTML, CSS, JSON | Resaltado combinado con inyección (`<script>`/`<style>` en HTML), folding, outline |
| **Backend / Mobile / Scripting** | Python, Java, Kotlin, C#, PHP, Ruby, Bash | AST incremental completo, breadcrumbs de clase/función, `Ctrl+/` por contexto |
| **Datos y Documentación** | SQL, YAML, TOML, Markdown | Inyección de bloques de código dentro de Markdown |

### Normalización de Capturas Tree-sitter → Scopes TextMate
Para que **cualquier tema de VS Code** coloree los lenguajes de Nivel 1 de forma idéntica a VS Code, `core-syntax` traduce las capturas estándar de Tree-sitter a la jerarquía canónica de scopes TextMate:

| Captura Tree-sitter | Scope TextMate Equivalente |
| :--- | :--- |
| `@keyword` | `keyword` |
| `@keyword.function`, `@keyword.storage` | `storage.type` / `keyword.declaration` |
| `@function`, `@function.method` | `entity.name.function` |
| `@function.call`, `@method.call` | `entity.name.function.call` / `support.function` |
| `@type`, `@type.builtin` | `entity.name.type` / `support.type` |
| `@variable.parameter` | `variable.parameter` |
| `@property`, `@field` | `variable.other.property` |
| `@constant`, `@constant.builtin` | `constant.language` / `variable.other.constant` |
| `@string`, `@string.escape` | `string.quoted` / `constant.character.escape` |
| `@number`, `@float` | `constant.numeric` |
| `@comment`, `@comment.documentation` | `comment.line` / `comment.block.documentation` |
| `@operator`, `@punctuation.bracket` | `keyword.operator` / `punctuation.definition` |

Con esas capturas no basta: Tree-sitter llama `@keyword` igual a `if` que a `def`, y VS Code los pinta distinto. Cada lenguaje tiene detrás unas reglas propias, `core-syntax/src/queries/*.scm`, que mandan sobre las de su gramática y nombran los ámbitos TextMate directamente. La prueba `treesitter_paints_words_like_vscode` compara palabra por palabra con las gramáticas de VS Code. Las consultas de un lenguaje se preparan la primera vez que se pinta.

---

## 3. Nivel 2 — Motor TextMate (`core-syntax/src/textmate/`)

- **Mismo recorrido que `vscode-textmate`:** reglas `begin`/`end`/`while`, capturas con sus propias reglas, nombres con `$1`, inyecciones (`injectTo`, `injectionSelector`), `$self`, `$base` y gramáticas que incluyen a otras. Da los mismos ámbitos en los mismos sitios.
- **Expresiones de Oniguruma en Rust puro:** `pattern.rs` las traduce a `fancy-regex` (llamadas a grupos `\g<n>`, comprobaciones hacia atrás de largo variable, `\G`, `(?~…)`). Cada una se compila la primera vez que se usa. `cargo test -p core-syntax list_unsupported -- --ignored --nocapture` lista las que no se pueden escribir; una regla así se ignora.
- **Gramáticas de fábrica:** `assets/vscode/vscode.zip` trae las de VS Code y sus `language-configuration.json`; las licencias están en `LICENSES.md`, al lado. Se actualizan con `scripts/update-vscode-assets.py`.
- **Extensiones:** los lenguajes y gramáticas que declara un `.vsix` se usan en cuanto se instala, también en los archivos ya abiertos. Lo que diga `languages.toml` de un archivo conocido manda sobre las extensiones.
- **Sin tirones:** se guarda con qué bloques abiertos empieza cada línea. Tras editar se analiza desde la línea cambiada hasta la primera que empieza igual que antes. Un fotograma dedica como mucho `HIGHLIGHT_BUDGET` a líneas sin ver; si no alcanza, colorea de forma aproximada y `ViewportFrame.is_highlight_pending` pide otro.
- Las líneas de más de 20 000 bytes no se analizan, como en VS Code.

### 3.1 Sugerencias y snippets

La lista la arma `uniffi-bridge/src/suggest.rs`; Kotlin solo la dibuja y le pasa las teclas (`SuggestController`).

| Origen | Cuándo |
| :--- | :--- |
| Servidor de lenguaje | Si hay uno en marcha. Se le vuelve a preguntar solo cuando avisa de que su lista está incompleta. |
| Snippets | Siempre, salvo tras un carácter del servidor (`.`, `::`). |
| Palabras | Si el servidor no da nada, según `editor.wordBasedSuggestions`. |

- **Se abre sola** al escribir una letra al final de una palabra, en código: ni en textos, ni en comentarios, ni en números, ni en Markdown.
- **Orden:** parecido con lo escrito, `sortText` y nombre. La primera letra que coincide tiene que empezar una palabra (`contador`, `mi_contador`, `miContador`).
- **La pregunta al servidor no bloquea:** mientras contesta se ven los snippets, y su respuesta se descarta si la lista ya es otra.
- **Las plantillas** (`core-buffer/src/snippet.rs`) siguen la gramática de TextMate que usa VS Code. Un `Tab` sale del snippet al pasar el último hueco, y también se da por acabado si el cursor se va de todos.
- **`$CLIPBOARD` queda vacío:** Android avisa cada vez que una app lee el portapapeles.
- **Tras cambiar de versión de VS Code**, `scripts/update-vscode-assets.py` trae también sus snippets y sus temas.

---

## 4. Nivel 3 — Registro Declarativo `languages.toml`, LSP, Semantic Tokens y RAM Governor

### 4.1 Esquema `assets/languages/languages.toml`
Toda definición de lenguaje vive en `languages.toml` y puede ampliarse o sobrescribirse desde el `settings.json` del usuario:

```toml
[[language]]
id = "rust"
name = "Rust"
extensions = ["rs"]
filenames = []
highlighter = "tree-sitter:rust"
comment_line = "//"
comment_block = ["/*", "*/"]
tab_size = 4
insert_spaces = true
[language.lsp]
command = "rust-analyzer"
args = []
root_markers = ["Cargo.toml"]
termux_pkg = "rust-analyzer"
[language.formatter]
command = "rustfmt"
args = ["--edition", "2021"]
[language.dap]
command = "lldb-dap"
args = []
[language.runner]
command = "cargo"
args = ["run"]

[[language]]
id = "python"
name = "Python"
extensions = ["py", "pyi", "pyw"]
shebangs = ["python", "python3"]
highlighter = "tree-sitter:python"
comment_line = "#"
tab_size = 4
insert_spaces = true
[language.lsp]
command = "pyright-langserver"
args = ["--stdio"]
root_markers = ["pyproject.toml", "requirements.txt", ".git"]
termux_install = "npm install -g pyright"
[language.formatter]
command = "ruff"
args = ["format", "-"]
[language.dap]
command = "python3"
args = ["-m", "debugpy.adapter"]
[language.runner]
command = "python3"
args = ["$FILE"]

[[language]]
id = "typescript"
name = "TypeScript"
extensions = ["ts", "mts", "cts"]
highlighter = "tree-sitter:typescript"
comment_line = "//"
comment_block = ["/*", "*/"]
tab_size = 2
insert_spaces = true
[language.lsp]
command = "typescript-language-server"
args = ["--stdio"]
root_markers = ["package.json", "tsconfig.json"]
termux_install = "npm install -g typescript typescript-language-server"
```

### 4.2 Catálogo de Presets Multilenguaje Auto-Detectables en Termux
ValCode ejecuta `proc.which_check` al conectar con Termux para mostrar en el panel **Languages / Extensions** qué servidores ya están disponibles y ofrecer instalación en 1 clic:

| Lenguaje / Stack | Servidor LSP Recomendado | Comando en Termux |
| :--- | :--- | :--- |
| TypeScript / JavaScript | `typescript-language-server` | `npm i -g typescript typescript-language-server` |
| HTML / CSS / JSON / ESLint | `vscode-langservers-extracted` | `npm i -g vscode-langservers-extracted` |
| Python | `pyright` / `ruff` | `npm i -g pyright` + `pkg install ruff` |
| Rust | `rust-analyzer` | `pkg install rust rust-analyzer` |
| C / C++ | `clangd` | `pkg install clang` |
| Go | `gopls` | `pkg install golang && go install golang.org/x/tools/gopls@latest` |
| Java | `jdtls` | `pkg install openjdk-21 jdtls` |
| Kotlin | `kotlin-language-server` | Instalador gestionado en `~/.local/share/valcode/lsp` |
| PHP | `phpactor` / `intelephense` | `composer global require phpactor/phpactor` o `npm i -g intelephense` |
| Lua | `lua-language-server` | `pkg install lua-language-server` |
| Bash / Shell | `bash-language-server` | `npm i -g bash-language-server` |
| Zig | `zls` | `pkg install zig zls` |
| Dart | `dart language-server` | SDK Dart en Termux |
| SQL | `sqls` | `go install github.com/sqls-server/sqls@latest` |

### 4.3 Resaltado Semántico (`LSP Semantic Tokens`)
Lo que un servidor o una extensión saben de cada nombre va por encima de los colores de la gramática, y solo cambia lo que dice.
1. **Se pide** cuando el texto descansa (`needs_semantic_tokens`, `fetch_semantic_tokens`, `show_semantic_tokens`), con `textDocument/semanticTokens/full`, o con `range` sobre todo el documento si el servidor no da otra cosa. `workspace/semanticTokens/refresh` hace preguntar otra vez.
2. `core-lsp/src/semantic.rs` lee los números de cinco en cinco, cada sitio contado desde el anterior. Los nombres de las clases salen de la leyenda del servidor; las extensiones mandan la suya con cada respuesta, porque cada una tiene otra.
3. `uniffi-bridge/src/semantic_tokens.rs` los guarda en bytes del documento, en orden y sin pisarse. **Siguen al texto:** una letra junto a una palabra la alarga y un signo la corta, hasta la próxima respuesta. Con más de 100 cambios de una vez se olvidan.
4. **El color de cada clase** (`core-syntax/src/semantic.rs`) se calcula una vez por tema, con la puntuación de VS Code: `clase.modificador:lenguaje` gana cuanto más concreto. Primero mira `semanticTokenColors`; lo que el tema no dice, color y cada estilo por separado, sale del ámbito de TextMate que más se parece a la clase. A las clases de VS Code se suman las de rust-analyzer, cuyo servidor funciona aquí sin su extensión, y las que aportan las instaladas (`semanticTokenTypes`, `semanticTokenScopes`).
5. **Se pintan** sobre los tramos de cada línea antes que los paréntesis de colores y las decoraciones, tanto en el `ViewportFrame` como en el minimapa.

`editor.semanticHighlighting.enabled` vale `true`, `false` o `configuredByTheme`: por defecto lo decide el `semanticHighlighting` del tema.

### 4.4 Gobernador de RAM y Batería para Servidores LSP (`LspGovernor`)
1. **Arranque perezoso:** Ningún LSP se inicia al abrir ValCode; solo arranca cuando se abre el primer documento de su `LanguageId` y un `root_marker` válido.
2. **Instancia compartida por Workspace:** Todos los archivos `.rs` del mismo proyecto comparten un único proceso `rust-analyzer`.
3. **Idle Timeout automático:** Si se cierran todas las pestañas de un lenguaje, se inicia un contador (`valcode.lsp.idleTimeoutSeconds`, defecto `300` segundos); al vencer, envía `shutdown` + `exit` al servidor LSP.
4. **Límite LRU según RAM del dispositivo:** Por defecto permite máximo **`3` servidores LSP simultáneos** en dispositivos de 8 GB RAM (`5` en 12 GB RAM). Al abrir un cuarto lenguaje distinto, el servidor menos usado recientemente sin pestañas visibles se cierra automáticamente para proteger la batería y memoria.

---

## 5. Esquema `settings.json` Compatible con VS Code

ValCode respeta la precedencia estándar de VS Code:
`Valores por defecto` < `Global (app_files/settings.json)` < `Workspace (<proyecto>/.vscode/settings.json)`.

```json
{
  "workbench.colorTheme": "Dark Modern",
  "window.autoDetectColorScheme": false,
  "workbench.preferredDarkColorTheme": "Dark Modern",
  "workbench.preferredLightColorTheme": "Light Modern",
  "workbench.iconTheme": "vs-seti",
  "workbench.activityBar.location": "side",
  "workbench.sideBar.location": "left",
  "workbench.editor.enablePreview": true,

  "editor.fontFamily": "JetBrains Mono",
  "editor.fontSize": 14,
  "editor.lineHeight": 1.45,
  "editor.tabSize": 4,
  "editor.insertSpaces": true,
  "editor.wordWrap": "off",
  "editor.minimap.enabled": true,
  "editor.stickyScroll.enabled": true,
  "editor.autoClosingBrackets": "languageDefined",
  "editor.autoClosingQuotes": "languageDefined",
  "editor.autoSurround": "languageDefined",
  "editor.autoIndent": "full",
  "editor.bracketPairColorization.enabled": true,
  "editor.semanticHighlighting.enabled": "configuredByTheme",
  "editor.cursorBlinking": "smooth",

  "valcode.keyboardSuggestions": false,

  "files.autoSave": "afterDelay",
  "files.autoSaveDelay": 1000,
  "files.associations": {
    "*.conf": "ini"
  },

  "terminal.integrated.fontSize": 13,
  "terminal.integrated.defaultProfile.linux": "bash",

  "valcode.inputMode": "desktop",
  "valcode.lsp.idleTimeoutSeconds": 300,
  "valcode.lsp.maxConcurrent": 3,
  "valcode.termux.idleTimeoutSeconds": 300,
  "valcode.power.pauseBlinkUnfocused": true,
  "valcode.languages": {}
}
```

`valcode.keyboardSuggestions` permite que el teclado en pantalla sugiera y corrija dentro del editor. Viene apagado porque cambia el código (`usr` → `use`); hace falta encenderlo para escribir en japonés o chino.

---

## 6. Importador Seguro `.vsix`, Temas VS Code y `codicon.ttf`

### 6.1 Pipeline de Seguridad para Paquetes `.vsix` (`R-10`)
Un archivo `.vsix` es un paquete Open Packaging Conventions (`.zip`). `core-syntax::vsix` aplica este filtro estricto antes de extraer una sola entrada a `~/.local/share/valcode/imported/`:
1. **Validación de contenedor:** Verificar firma mágica ZIP (`PK\x03\x04`) y rechazar archivos mayores a **100 MB** comprimidos.
2. **Protección contra Zip Bomb y ZIP Slip:**
   - Límite duro de **20 000 entradas** y **50 MB** extraídos en total.
   - Rechazar cualquier ruta relativa que contenga `..`, rutas absolutas o enlaces simbólicos.
3. **Allowlist estricta de recursos pasivos:**
   - **Permitido:** `extension/package.json`, `README.md`, `CHANGELOG.md`, `*.json` (temas, gramáticas, icon themes), `*.tmLanguage`, `*.plist`, `*.svg`, `*.ttf`, `*.woff`, `*.woff2`, `*.png`.
   - **Nunca se extrae:** `*.js`, `*.mjs`, `*.cjs`, `*.ts`, `*.wasm`, `*.node`, ejecutables ELF/PE/Mach-O o scripts shell. Si la extensión tiene un programa, el paquete se guarda entero y sin abrir junto a lo extraído, por si la persona decide confiar en ella.

#### Instalación y ficha

- Cada extensión vive en una carpeta con su `editor.nombre`. Se prepara aparte y se cambia de una vez: si algo falla a medias, la versión anterior sigue entera.
- Un recurso roto se salta sin invalidar los demás. Los textos `%clave%` salen de `package.nls.es.json` o `package.nls.json`.
- `core-syntax::manifest` describe lo que aporta una extensión y marca lo que ValCode usa. Con eso la ficha avisa y la tienda no baja un paquete del que nada serviría.
- `core-markdown` convierte README y registro de cambios en bloques con estilo, con el HTML habitual (`<img>`, `<p align="center">`, `<table>`) y sin ejecutar nada; Kotlin los dibuja con componentes nativos.

### 6.2 Mapeo de Tokens de Color VS Code → Jetpack Compose (`ValCodeThemeTokens`)
Todos los paneles del Workbench leen desde una única instancia inmutable `ValCodeThemeTokens` generada en Rust al cargar el tema activo:

| Token VS Code (`colors` JSON) | Uso en ValCode Workbench / Canvas |
| :--- | :--- |
| `titleBar.activeBackground` / `activeForeground` | Barra superior (34dp) y Command Center |
| `activityBar.background` / `foreground` / `activeBorder` | Barra vertical de actividad (48dp) |
| `sideBar.background` / `foreground` / `border` | Explorador, Búsqueda, Source Control, Debug, Lenguajes |
| `tab.activeBackground` / `inactiveBackground` / `activeBorderTop` | Pestañas de editores y grupos Split View |
| `breadcrumb.background` / `foreground` | Barra de ruta estructural bajo las pestañas |
| `editor.background` / `foreground` / `lineHighlightBackground` | Fondo, texto por defecto y línea activa en `EditorSurfaceView` |
| `editorLineNumber.foreground` / `activeForeground` | Números de línea en el gutter |
| `editor.selectionBackground` / `editorCursor.foreground` | Selecciones y cursores en el Canvas |
| `editorGutter.addedBackground` / `modifiedBackground` / `deletedBackground` | Indicadores Git inline |
| `panel.background` / `panelTitle.activeBorder` | Panel inferior (`Problems`, `Output`, `Debug Console`, `Terminal`) |
| `terminal.ansiBlack` .. `terminal.ansiBrightWhite` | Paleta completa de 16 colores de la terminal integrada. Las celdas guardan el número del color, no el color: al cambiar de tema cambia lo ya escrito |
| `terminal.background`, `terminal.foreground`, `terminalCursor.*` | Fondo, texto y cursor de la terminal. Todo texto llega a un contraste de 4,5 con su fondo (`minimumContrastRatio`) |
| `statusBar.background` / `foreground` / `noFolderBackground` | Barra de estado inferior (24dp) |
| `editor.lineHighlightBorder` | Marco de la línea del cursor. No se pinta si el tema le pone un fondo y no define el marco |
| `quickInput.background` / `list.activeSelectionBackground` | Command Palette (`Ctrl+Shift+P`) y Quick Open (`Ctrl+P`) |

#### Alto contraste

- Un tema es de alto contraste si su `uiTheme` es `hc-black` o `hc-light`, o si dentro pone `"type": "hcDark"` o `"hcLight"`.
- Esos temas casi no escriben colores: cuentan con los del registro de VS Code, que para ellos son otros. `core-syntax::contrast` tiene esa tabla, y un color que depende de otro (`sideBar.border` → `contrastBorder`) respeta lo que el tema escriba.
- `contrastActiveBorder` rodea lo elegido (filas, pestaña, menú) y `editor.selectionForeground` pinta el texto seleccionado. La interfaz lo hace con `Modifier.selectionOutline` y `Modifier.buttonSurface`, que en los demás temas no pintan nada de más.
- El comparador de VS Code rodea los cambios sin rellenarlos. ValCode los rellena con el color de ese borde, a media fuerza, porque una fila puede ocupar varias líneas en pantalla.
- Las páginas de las extensiones reciben `vscode-high-contrast` (y además `vscode-high-contrast-light` en el claro), y los programas, `ColorThemeKind` 3 o 4.

### 6.3 Integración de `codicon.ttf` (`CC-BY-4.0`)
- El archivo `assets/fonts/codicon.ttf` procedente de `microsoft/vscode-codicons` se compila en `res/font/codicon.ttf`.
- En Kotlin se expone un objeto tipado `Codicons` mapeado directamente al codepoint Unicode oficial de cada icono (ej. `Files = '\uEA7B'`, `Search = '\uEA6D'`, `SourceControl = '\uEA68'`, `DebugAlt = '\uEB91'`, `Extensions = '\uEA6E'`, `Terminal = '\uEA85'`, `SplitHorizontal = '\uEB56'`), garantizando iconos pixel-perfect idénticos a VS Code con atribución explícita en [NOTICE](../../NOTICE).
