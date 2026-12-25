# Hoja de Ruta de Implementación — ValCode

El desarrollo se organiza en 5 fases incrementales. Cada fase produce un entregable funcional y verificable en la **Xiaomi Pad 7 Pro** sin comprometer la arquitectura a largo plazo.

> **Estado actual:** **Fases 0, 1, 2, 3, 4 y 5 completadas y verificadas** (`cargo test --workspace` 43/43 + `:app:testDebugUnitTest` 11/11 + verificado en **Xiaomi Pad 7 Pro** con `119.5 MB` TOTAL PSS).

---

## [x] Fase 0 — Herramientas y Andamiaje del Monorepo

**Objetivo:** Preparar el entorno de compilación cruzada Rust ↔ Android y crear el esqueleto mínimo compilable del proyecto.

### Entregables
- Instalación y verificación de prerrequisitos en Linux: `rustup` (toolchain estable + target `aarch64-linux-android`), `cargo-ndk` y OpenJDK 21 integrados con el SDK Android (`compileSdk 35`) y `NDK 28.2.13676358` existentes.
- Workspace Cargo (`Cargo.toml`, `rust-toolchain.toml`) con los crates iniciales (`core-buffer`, `core-languages`, `core-syntax`, `uniffi-bridge`, `termux-agent`).
- Proyecto Android Gradle (`android/rust-bridge` + `android/app`) con tarea automatizada `cargo-ndk` + `uniffi-bindgen`.
- Recursos iniciales en `assets/`: `JetBrainsMono`, `codicon.ttf`, temas base `Dark Modern` / `Light Modern` y `languages.toml`.
- Cascarón visual mínimo del Workbench en Compose conectado a una llamada de prueba en Rust.

### Criterio de Verificación
- `cargo test --workspace` pasa en Linux.
- `./gradlew :rust-bridge:buildRustDebug :app:assembleDebug` genera un APK `arm64-v8a` instalable por `adb` que muestra el tema Dark Modern e invoca correctamente a `libvalcode_core.so`.

---

## [x] Fase 1 — Núcleo de Edición + `EditorSurfaceView` 144Hz (Desktop Mode) + Workbench VS Code (MVP Offline)

**Objetivo:** Conseguir un editor de código diario 100% offline, ultrarrápido y visualmente fiel a VS Code optimizado para teclado físico y ratón/trackpad.

### Entregables
- **`core-buffer`:** `ropey::Rope`, árbol `UndoRedo` con agrupación temporal, selección multi-cursor, rango `composing` explícito y módulo `encoding.rs` con pruebas completas UTF-8 ↔ UTF-16 ↔ grafemas.
- **`core-languages` & `core-syntax`:**
  - Nivel 1: 18+ gramáticas Tree-sitter enlazadas estáticamente (`highlights`, `folds`, `outline`, `indents`).
  - Nivel 2: motor TextMate propio en Rust puro, con las gramáticas de VS Code y las de cualquier extensión + cargador seguro de temas y gramáticas `.vsix`.
  - Esquema `settings.json` compatible con VS Code.
- **`uniffi-bridge`:** Contrato `ViewportFrame` en una única llamada FFI por frame.
- **`EditorSurfaceView` (Modo Ordenador `InputMode::Desktop`):**
  - Pipeline Canvas de 9 capas sin asignaciones en `onDraw()`, renderizado guiado por eventos a 144Hz, gutter (números, folding chevrons), indent guides, bracket colorization, minimap y soft-wrap opcional.
  - Motor de atajos de teclado VS Code (incluyendo acordes de 2 pasos y teclas muertas en español) + `DesktopInputStrategy` para ratón/trackpad (`PointerIcon`, rueda vertical/horizontal/zoom, clic derecho, `Alt+Click`, selección doble/triple clic).
- **Workbench VS Code en Jetpack Compose:**
  - Title Bar + Command Center, Activity Bar (`codicon.ttf`), Explorer local, Pestañas con **Split View**, Breadcrumbs, Quick Open (`Ctrl+P`), Command Palette (`Ctrl+Shift+P`), búsqueda en archivo (`Ctrl+F`/`Ctrl+H`) y Status Bar dinámica.

### Criterio de Verificación
- Benchmark `ViewportFrame` sobre archivo de 100,000 líneas `< 2 ms`.
- `< 1%` de *janky frames* en `dumpsys gfxinfo` durante scroll rápido en la Pad 7 Pro; RAM base `< 150 MB PSS`.
- Edición fluida con teclado físico en español, temas `.vsix` importados y Split View en pantalla 3:2.

---

## [x] Fase 2 — `valcode-agent` (Termux Nativo) + Terminal Integrada

**Objetivo:** Conectar ValCode con Termux a velocidad 100% nativa ARM64 (sin PRoot) para compilar, ejecutar código y acceder a proyectos en Termux `$HOME`.

### Entregables
- **`core-protocol`:** Framing binario multiplexado de 12 bytes (`MessagePack` para RPC + bytes crudos para streams) sobre `127.0.0.1` con autenticación por token aleatorio de 256 bits.
- **`termux-agent` (`valcode-agent`):** Binario estático Rust (~3 MB) con `pty.*`, `fs.*`, `proc.*`, `--idle-timeout` y bajo consumo de RAM (`4–8 MB`).
- **Integración Android (`TermuxLauncher`):** Permiso `RUN_COMMAND`, asistente de configuración inicial en 3 pasos + guía de batería en HyperOS y máquina de estados con reconexión transparente.
- **Panel Inferior (`Ctrl+J`):** Emulador de terminal VT100/ANSI TrueColor multi-pestaña (`Ctrl+\``) conectado al PTY nativo de Termux + selector de carpeta en Termux `$HOME`.

### Criterio de Verificación
- Arranque automático de `valcode-agent` desde ValCode, apertura de shell `bash`/`zsh` con colores TrueColor y compilación/ejecución offline de proyectos Python, Rust y C/C++ a velocidad nativa.

---

## [x] Fase 3 — Inteligencia Multilenguaje (LSP), Búsqueda Global y Git

**Objetivo:** Alcanzar paridad diaria de programación con un IDE completo de escritorio.

### Entregables
- **`core-lsp`:** Cliente LSP completo sobre Tokio conectado por canales `lsp.*` de `valcode-agent`:
  - `didOpen` / `didChange` incremental, autocompletado flotante, firma de funciones, hover Markdown (al pasar el ratón o `Ctrl+K Ctrl+I`), diagnósticos en vivo + panel **PROBLEMS**, Ir a definición (`F12`), referencias (`Shift+F12`), formateo y superposición de **LSP Semantic Tokens**.
  - **LSP RAM & Battery Governor:** Arranque bajo demanda, apagado tras inactividad y límite LRU configurable.
- **Panel de Lenguajes / Extensiones:** Autodetección de LSPs y compiladores instalados en Termux + instalación en 1 clic desde la terminal integrada para 15+ ecosistemas.
- **`core-search`:** Búsqueda global en proyecto (`Ctrl+Shift+F`) usando `grep-searcher` + `ignore` (local y remota dentro de Termux vía `fs.search_grep`) y `nucleo` fuzzy matching.
- **`core-git`:** Marcas de diff inline en el gutter + panel **Source Control** (`gix` / `git` nativo para diff, stage, unstage, commit y ramas).

### Criterio de Verificación
- Sesión completa en Modo Avión programando en al menos 3 lenguajes distintos (ej. Python, TypeScript y Rust) con autocompletado LSP, diagnósticos, búsqueda global instantánea y commit en Git.

---

## [x] Fase 4 — Depuración (DAP), Extensibilidad WASM, Modo Táctil y CI/CD

**Objetivo:** Completar herramientas avanzadas, soporte opcional sin teclado físico y publicación continua en GitHub / F-Droid.

### Entregables Implementados
- **Depuración (`core-dap`):** Breakpoints clicables en el gutter + `F9`, línea activa en Canvas, panel **Run & Debug** (Variables, Watch, Call Stack, Callbacks `F5`/`F10`/`F11`/`Shift+F5`) y **Debug Console** REPL compatible con `debugpy`, `lldb-dap`, `dlv` y `node`.
- **Modo Táctil Opcional (`InputMode::Touch` / `Auto`):** `TouchInputStrategy` con gotas de selección arrastrables (`SetSelectionRange`), menú contextual long-press, pinch-to-zoom, inercia `OverScroller` y barra táctil de símbolos `TouchAccessoryBar` oculta al 100% en modo `Desktop`.
- **Iconos `.vsix` y Plugins WASM (`core-plugins`):** Cargador seguro de `iconThemes` SVG/PNG (`SvgIconCache` + `androidsvg`) y sandbox WebAssembly puro en Rust con `wasmi` (`portable-dispatch`, máx 4 MiB RAM, fuel cap 5M, cero WASI/JIT/red/disco).
- **Automatización GitHub y F-Droid:** `.github/workflows/ci.yml`, `.github/workflows/release.yml` y receta `metadata/dev.valcode.ide.yml`.

### Criterio de Verificación
- Depuración paso a paso con breakpoints desde Termux, uso cómodo en tablet sin teclado en modo táctil opcional y pipeline verde en GitHub Actions.

---

## [x] Fase 5 — Barra de Menú Superior, Atajos VS Code Completos y Optimización de Rendimiento

**Objetivo:** Completar la experiencia de escritorio VS Code (menú superior interactivo y atajos completos) junto con optimizaciones medibles de latencia, memoria y tamaño binario.

### Entregables Implementados
- **Menú Superior VS Code (`TopMenuBarStrip` + `TopMenuDropdownOverlay`):** Menús **Archivo**, **Editar**, **Selección**, **Ver**, **Ir**, **Ejecutar**, **Terminal** y **Ayuda** integrados en el `TitleBar`, con conmutación al pasar el ratón con menú abierto y badges de atajo en monoespaciado.
- **Atajos de Teclado y Acciones VS Code (`KeybindingEngine` + `KeybindingCatalog`):**
  - 72 comandos con acordes de 1 y 2 pasos (`Ctrl+N`, `Ctrl+K S`, `Ctrl+K Ctrl+O`, `Ctrl+Shift+T`, `Ctrl+Shift+K`, `Ctrl+Enter`/`Ctrl+Shift+Enter`, `Shift+Alt+↑/↓`, `Ctrl+L`, `Ctrl+Shift+L`, `Ctrl+Alt+↑/↓`, `Ctrl+G`, `Ctrl+Shift+O`, `Ctrl+Shift+\`, `Alt+←/→`, `F1`, `F8`/`Shift+F8`, `Alt+Z`, `Ctrl+K Z` Modo Zen, `Ctrl+]`/`Ctrl+[`, ``Ctrl+Shift+` ``, `Ctrl+0`, `Ctrl+K Ctrl+S`).
  - Modal buscable de Atajos de Teclado, Go to Line (`Ctrl+G`), Go to Symbol AST (`Ctrl+Shift+O`), Acerca de ValCode, historial de navegación y CRUD renombrar/eliminar en el Explorador.
- **Optimizaciones Core & Canvas:**
  - Perfil Rust optimizado para dependencias en desarrollo (`[profile.dev.package."*"] opt-level = 2`, reduciendo `libvalcode_core.so` en disco de `175 MB` a `60 MB` y dentro del APK de `38.1 MB` a `28.5 MB`).
  - Tree-sitter incremental real (`tree.edit` + `parse_with_options` zero-copy sobre `ropey`) y TextMate por checkpoints (`highlight_lines_with` sin re-materializar líneas previas).
  - Persistencia atómica de `settings.json`, auto-guardado `afterDelay` cancelado en `onStop()` (Regla R-05), **Sticky Scroll** clicable, resaltado de paréntesis pareja y trazado ondulado reutilizable zero-alloc en `EditorSurfaceView` (Regla R-03).

### Criterio de Verificación
- `43/43` tests Rust + `11/11` tests JVM en verde; arranque sin errores en Xiaomi Pad 7 Pro con `~116.8 MB` de memoria total (`119,572 KB PSS`, `25,077 KB Native Heap`, `7,810 KB Dalvik Heap`).

---

## [x] Fase 6 — Android en General: Teléfonos, Sesión Persistente y Más Arquitecturas

**Objetivo:** Que ValCode se use con comodidad en cualquier Android, con o sin teclado físico, y que no se pierda trabajo cuando el sistema cierra la app.

### Entregables Implementados
- **Disposición adaptable (`WorkbenchLayout`):** cajón lateral, menú **⋯**, editores apilados y barras que ceden su sitio al código cuando falta alto. El teclado en pantalla ya no tapa el editor ni la terminal.
- **Terminal táctil (`TerminalImeView`):** cada tecla llega a la shell al pulsarla (Tab, `vim`, `[y/n]`), con fila de `ESC`, `TAB`, `CTRL` y flechas.
- **Sesión persistente (`SessionManager`):** proyecto, pestañas y cambios sin guardar vuelven tras cerrarse el proceso.
- **Cierre seguro:** aviso al cerrar con cambios sin guardar, **Guardar como** (`Ctrl+Shift+S`) y escritura atómica de archivos locales.
- **Integración con Android:** «Abrir con» y «Compartir», selector de carpetas, botón Atrás, icono propio y permisos de almacenamiento en Android 9 y 10.
- **Arquitecturas:** `-Pvalcode.abis=arm64-v8a,armeabi-v7a,x86_64` genera un APK por ABI y uno universal, todos con `valcode-agent` incluido.

---

## [x] Fase 7 — Terminal Propia en Rust

**Objetivo:** Tener una terminal que abra al instante, sin instalar ni configurar nada, y mantener Termux para quien necesite paquetes.

### Entregables Implementados
- **Terminal integrada (`sh #n`):** la shell de Android corre como proceso de la app. El panel la abre solo; Termux pasa a ser opcional, con el botón **Usar Termux**.
- **Emulador en Rust (`core-terminal`):** sustituye al de Kotlin, también para las pestañas de Termux. A la JVM solo cruzan las líneas que cambian.
- **PTY compartido (`core-pty`):** el mismo código abre shells en la app y en `valcode-agent`.
- **Convivencia:** conectar, perder o apagar Termux no cierra las terminales de la app ni les quita el foco.
- **Teclado físico:** al tocar la terminal se puede escribir directamente en ella, no solo en el campo inferior.

### Criterio de Verificación
- Emulador Android 15 x86_64 con APK de release, volcando 8 MB de texto con colores en una pestaña de Termux (4 repeticiones): la app usa ~335 ms de CPU, frente a ~1.760 ms de la versión anterior, y termina con 95 MB de PSS frente a 133 MB. Parte de la mejora viene de refrescar menos durante el volcado.
- La salida línea a línea cuesta lo mismo que antes: ahí domina el dibujo, no el emulador.
- Falta medirlo en un dispositivo físico.

### Pendiente conocido
- La terminal integrada solo tiene los comandos de Android: ni `git`, ni Python, ni gestor de paquetes. Incluir `git` en el APK es el siguiente candidato.
- Si Android cierra la app, las terminales abiertas se pierden: la sesión recupera el proyecto y los archivos, no las shells.

---

## [x] Fase 8 — Convivir con lo que Cambia Fuera del Editor

**Objetivo:** Usar la terminal, `git` u otras apps sobre los mismos archivos que están abiertos, sin perder cambios ni reabrir nada.

### Entregables Implementados
- **Guardado protegido:** ni el autoguardado ni `Ctrl+S` pisan un archivo que cambió en el disco; se pregunta qué versión se queda.
- **Recarga automática** de los archivos abiertos sin cambios propios, locales y de Termux.
- **Explorador y git al día** cuando termina un comando en la terminal o al volver de otra app.
- **«Ir a archivo» (`Ctrl+P`) en Termux**, sin lo que excluye `.gitignore`. La lista se lee una vez al abrir el buscador, fuera del hilo de la interfaz.

### Pendiente conocido
- Los archivos abiertos desde otra app con «Abrir con» (`content://`) no se vigilan: Android no da una fecha fiable para ellos.
- Con el mismo archivo cambiado en los dos lados hay que elegir una versión; aún no se pueden comparar.

---

## [x] Fase 9 — Leer y Escribir en Pantallas Angostas

**Objetivo:** Que en un teléfono no haya que desplazarse a los lados para leer una línea, ni perseguir el cursor al escribir.

### Entregables Implementados
- **Ajuste de línea (`Alt+Z`, `editor.wordWrap`):** las líneas largas se reparten en filas entre palabras y con su sangría. Vale para el cursor, la selección, la búsqueda, los errores, los paréntesis y las marcas del margen.
- **El cursor siempre a la vista** al escribir con el teclado en pantalla o moverse con las flechas de la barra táctil.
- **Selección táctil exacta:** arrastrar una gota ya no salta a la línea de abajo.
- **Buscar de verdad en el archivo:** `Ctrl+F` pone el cursor en el cuadro y usa lo seleccionado; `Enter`, `F3` y las flechas saltan de una coincidencia a otra. Admite mayúsculas, palabra completa y expresiones regulares (con `$1` al reemplazar), y la cuenta sigue al texto mientras se escribe.
- **Cada pestaña recuerda por dónde ibas** al cambiar de archivo, dividir o cerrar la división.
- **Tabuladores y caracteres anchos:** la selección, la búsqueda y los subrayados caen en su sitio en líneas que los tienen.

### Pendiente conocido
- El cursor puede verse algo corrido en líneas con kanji: la fuente los dibuja más angostos que las dos celdas que se les reservan.

---

## [x] Fase 10 — Lo que Solo se Ve en un Dispositivo Real

**Objetivo:** Corregir lo que apareció al usar ValCode en una tablet (Xiaomi Pad 7 Pro, HyperOS) y no en el emulador.

### Entregables Implementados
- **La terminal de Termux sobrevive al segundo plano:** algunos fabricantes congelan Termux a los pocos segundos de salir de la app. Al volver se le despierta y se sigue en la misma sesión.
- **En pantallas bajas, el alto es para donde se escribe:** con el teclado abierto, la terminal o el editor ocupan todo el sitio.
- **Abrir o cambiar de terminal lleva el foco a ella:** lo tecleado ya no acaba en el archivo abierto.
- **El teclado en pantalla no corrige el código** (`valcode.keyboardSuggestions`, apagado de fábrica).
- **Al dividir, el panel nuevo empieza donde estabas**, y los avisos viejos no reaparecen al abrir el teclado.

### Pendiente conocido
- Si el sistema llega a cerrar Termux del todo, sus terminales sí se pierden: hay que quitarle el ahorro de batería.

---

## [~] Fase 11 — Parecerse a VS Code También en los Detalles

**Objetivo:** Que quien viene de VS Code encuentre cada cosa donde la espera y con el mismo aspecto.

### Entregables Implementados
- **Plegado de bloques:** la flecha del margen, `Ctrl+Shift+[` y `Ctrl+K Ctrl+0` ocultan las líneas de verdad. Los bloques salen de la sangría, así que vale para cualquier lenguaje. Los pliegues siguen al texto al editar, y se abren solos si el cursor, una búsqueda o un salto caen dentro.
- **Explorador:** iconos Seti, acciones en la cabecera, nombres escritos en el propio árbol, menú contextual (pulsación larga o clic derecho), teclado (`↑↓←→`, `F2`, `Supr`) y colores de Git que llegan hasta las carpetas.
- **Renombrar y borrar sin perder nada:** la pestaña abierta se muda con su archivo o carpeta, con sus cambios, su historial y sus puntos de interrupción. Un nombre ocupado se rechaza en vez de pisar el otro archivo. Al borrar se cierran las pestañas, salvo las que tienen cambios sin guardar.
- **Un solo cuadro de búsqueda:** archivos, comandos (`>`), símbolos (`@`), línea (`:`), lenguajes y temas comparten cuadro, con flechas, coincidencias resaltadas y atajos. El tema de color se ve al recorrer la lista y no cambia si se cancela.
- **Pestañas, ruta y barra de estado:** iconos por archivo, punto de «sin guardar» en el lugar de la ✕, ruta con el símbolo actual y una barra de estado con solo lo que muestra VS Code.
- **Configuración como pestaña (`Ctrl+,`):** buscador (con `@modified`), ámbitos de usuario y de área de trabajo, un control por ajuste, avisos de valor no válido y «Restablecer». El engranaje abre el menú de VS Code.
- **`settings.json` sin sorpresas:** cada cambio toca solo su clave, en el archivo que la decide, y respeta comentarios, comas finales y claves de otras extensiones. Un valor equivocado no invalida los demás, un archivo a medio escribir no se pisa y editarlo a mano surte efecto al guardar.
- **Extensiones como en VS Code:** buscador con filtros (`@installed`, `@category:themes`), secciones «Instalado», «Recomendado» y «Popular», y una ficha por extensión con su README, su registro de cambios, lo que aporta y qué parte de eso funciona en ValCode. Lo que necesita un programa lo dice antes de bajarlo.
- **Temas con sus colores:** vienen los de VS Code tal como los publica, con los dos de alto contraste y sus bordes. Lo que un tema no define toma el valor del registro de colores de VS Code, se respetan `uiTheme`, `include` y los nombres traducidos, y cada separador usa el color de su zona. Con `window.autoDetectColorScheme`, el tema cambia con el modo del dispositivo.
- **Escribir como en VS Code:** paréntesis y comillas se cierran solos, se escriben por encima al llegar a ellos y se borran juntos; escribir uno con texto elegido lo rodea. `Intro` sangra y continúa los comentarios, y `}` o `end` vuelven a la altura de su apertura. Las reglas de cada lenguaje son las de su `language-configuration.json`, el de VS Code o el de una extensión. Vale con varios cursores y con el teclado en pantalla.
- **Comentarios:** `Ctrl+/` usa el comentario de bloque en los lenguajes que no tienen de línea (HTML, CSS, Markdown) y `Shift+Alt+A` lo pone o lo quita en cualquiera.
- **Barra de desplazamiento y minimapa:** las marcas de VS Code (errores, Git, conflictos, búsqueda, extensiones y cursores) en sus tres carriles, y el archivo entero en pequeño con sus colores. Los dos se arrastran, con ratón o con el dedo, y no mueven el cursor.
- **Paréntesis por niveles:** el color depende de la profundidad en todo el documento, con los colores del tema, y el que no tiene pareja sale en rojo. Los que están en un texto o un comentario no cuentan.
- **Sugerencias al escribir:** la lista sale junto al cursor con lo que diga el servidor de lenguaje, los snippets y, si el servidor no da nada, las palabras de los archivos abiertos. Mismo orden, iconos, letras resaltadas y panel de detalles que en VS Code. Se maneja con flechas, `Intro`, `Tab`, `Esc`, `Ctrl+Espacio` o `Ctrl+I`, y con el dedo. Funciona sin Termux.
- **Snippets:** los de VS Code y los de cualquier extensión, con huecos, espejos, opciones fijas, variables y transformaciones. `Tab` y `Shift+Tab` van de hueco en hueco, también con varios cursores y con un snippet dentro de otro.
- **Sangría de cada archivo:** se detecta al abrirlo con las mismas cuentas que VS Code (`editor.detectIndentation`), y la usan `Tab`, `Intro`, los snippets y el formateador. «Espacios: 2» en la barra de estado deja elegirla, detectarla de nuevo o convertir el archivo.
- **Teclas de edición:** `Tab` llega hasta la siguiente parada y pone una línea en blanco a la altura de su bloque; sangrar varias líneas no pierde la selección. `Ctrl+Retroceso` y `Ctrl+Supr` borran por palabras y `Ctrl+→` se detiene donde lo hace VS Code.
- **Esquema:** bajo el árbol de archivos, las funciones, clases y demás del documento a la vista, con los iconos y el orden de VS Code. Sigue al cursor, se pliega y se recorre con el teclado. Lo da el servidor de lenguaje si sabe hacerlo; si no, Tree-sitter y, en Markdown, los títulos. «Ir a símbolo» usa el mismo.
- **`import` automático:** al aceptar una sugerencia se añade también el `import`, aunque el servidor lo mande aparte, y se deshacen juntos. Los detalles que falten se piden al mirar cada sugerencia.
- **Ajustes de las extensiones:** los que declara cada una salen en la configuración con su grupo, su control y sus valores posibles, y el engranaje de la extensión lleva a ellos (`@ext:editor.nombre`). Los valores llegan a los servidores de lenguaje y a las extensiones que se ejecutan; si una está parada, la página lo dice.
- **Snippets propios:** «Configurar fragmentos de código» crea o abre los de un lenguaje, los de todos y los del proyecto (`.vscode/*.code-snippets`), con el mismo formato que VS Code. Valen al guardar.
- **Aviso de `settings.json` mal escrito:** dice el error y la línea, y lleva hasta ella. Mientras tanto se aplica lo que se entiende. Los errores de cualquier JSON se subrayan aunque no haya un servidor de lenguaje, y en `settings.json` también los valores que no corresponden.
- **Git completo:** iniciar, clonar, subir, bajar, sincronizar, publicar y cambiar o crear ramas, con el `git` de Termux. Lo que va por la red tiene su propio hilo y no frena el editor. Cada fallo conocido se explica y ofrece el paso que falta: iniciar sesión (en la terminal, con `gh`), poner nombre y correo o unir el repositorio a una dirección.
- **Fusiones y conflictos:** se fusiona una rama desde la paleta o el panel de Git, que propone el mensaje de Git y deja anularla. Los conflictos se reconocen en cualquier archivo abierto, con los colores del tema para cada lado (también el original, con `diff3`) y una fila encima para elegir, que en un teléfono usa nombres cortos. Las órdenes `merge-conflict.*` de VS Code están en la paleta. No hay editor de fusión de tres paneles.
- **CodeLens:** los de los servidores de lenguaje y los de las extensiones, con sus iconos y a la altura del código. La lista se pide cuando el texto descansa y lo que dice cada uno, solo al verse; mientras tanto siguen a su línea con lo que decían. Tocarlos enseña los sitios, ejecuta la orden de quien los puso o abre la terminal. Comprobado con `typescript-language-server`, `rust-analyzer` y REST Client.
- **Pistas dentro del código:** los tipos y los nombres de los parámetros que dan los servidores de lenguaje y las extensiones, con los colores de VS Code. Ocupan sitio en la línea y cuentan para el ajuste de línea, pero el cursor, las selecciones y lo que se copia son solo del documento. Mientras se escribe siguen a su texto. Los ajustes de VS Code para TypeScript y JavaScript se traducen a los nombres de su servidor. No se pueden tocar para ir a la definición ni para insertarlas, y no se ocultan al pulsar `Ctrl+Alt`. Comprobado con `typescript-language-server` y `rust-analyzer`.
- **Resaltado semántico:** los colores de cada nombre según el servidor de lenguaje o las extensiones, con las reglas de VS Code: primero lo que diga el tema (`semanticTokenColors`) y, si no, el ámbito de TextMate que más se parece. También en el minimapa. Siguen a su palabra mientras se escribe. Se pide siempre el documento entero, sin `delta`, y no se lee `editor.semanticTokenColorCustomizations`. Comprobado con `typescript-language-server` y `rust-analyzer`.
- **Muestras de color:** delante de cada color, dentro de la línea. Los dicen los servidores de lenguaje y las extensiones; si nadie sabe, los busca ValCode en cualquier lenguaje, con las mismas reglas que VS Code y hasta 500 por documento. Comprobado con `vscode-css-language-server`.
- **Selector de color:** se abre al tocar una muestra o con un clic. Falta abrirlo solo con pasar el ratón (`editor.colorDecoratorsActivatedOn`) y el que inserta un color donde no hay ninguno.
- **Apariciones:** las del nombre bajo el cursor las dan el servidor de lenguaje o las extensiones, con un color para donde se lee y otro para donde se cambia; sin ellos, la misma palabra. Las del texto elegido salen al momento, sin distinguir mayúsculas. También en la barra de desplazamiento. No se buscan en los demás archivos abiertos (`multiFile`).
- **Comparación de versiones:** lo preparado, lo que no y lo que cambió en el disco frente al editor. Las filas, los colores y los cambios dentro de cada línea los calcula Rust, y la pantalla pide solo las que se ven.
- **Más ayuda al programar:** referencias, cambio de nombre en todo el proyecto, correcciones rápidas con su bombilla, parámetros de la llamada y formato al guardar. Los cambios llegan a los archivos abiertos y a los cerrados, o a ninguno si algo no cuadra antes de empezar. Mientras el servidor lee el proyecto no se cambian nombres: contestaría a medias. Comprobado con `typescript-language-server`.
- **Vista previa de Markdown:** el documento se queda en Rust, que lo interpreta, colorea su código y entrega solo los bloques de alrededor de la pantalla. Enseña lo que aún no se guardó, va a la par del editor cuando los dos están a la vista y vuelve al texto por la línea que se leía. Los enlaces llevan a títulos, a otros archivos del proyecto y a la web; las imágenes de un proyecto de Termux llegan por el agente. No dibuja fórmulas ni diagramas Mermaid.
- **Ajustes por lenguaje y por proyecto:** las secciones `"[lenguaje]"` ganan a los ajustes generales, y los proyectos de Termux tienen su `.vscode/settings.json` a través del agente. `files.exclude` y `search.exclude` se suman entre los de fábrica, los del usuario y los del proyecto, con `when` incluido, y valen igual en el explorador, «Ir a archivo» y la búsqueda. Los snippets de `.vscode` de un proyecto de Termux aún no se leen.
- **Interfaz en español y en inglés:** una sola tabla, `l10n/en.json`, sirve a Kotlin y a Rust, con las palabras de VS Code en los menús y los ajustes. Sigue el idioma del dispositivo o el elegido, sin reiniciar. Una prueba compara el código con la tabla: no pasa si falta o sobra un texto.
- **Extensiones con programa:** un proceso de Node.js en Termux les da el módulo `vscode` y habla con el núcleo como un servidor de lenguaje más, así que sus sugerencias, errores, correcciones y formato llegan por el camino que ya había. Solo corre lo que la persona aprueba, y nunca dentro de la app. Comprobado con Prettier, ESLint, Code Runner y Markdown All in One. Sus menús, sus botones junto a las pestañas y sus atajos salen donde en VS Code, con las mismas condiciones (`when`). Lo que pintan sobre el texto, como los mensajes de Error Lens, también se ve, y las pestañas que dibujan con una página web, como las respuestas de REST Client. También sus vistas en la barra lateral, sean un árbol, como en Bookmarks, o una página web. Lo que falta está en la [especificación](specs/04_extension_host.md).
- **Terminal con los iconos de VS Code:** nueva terminal, elegir shell, terminar y más acciones, en la cabecera del panel o encima de la terminal si la pantalla es angosta.
- **Servidores de lenguaje sin pedirlos:** arrancan al abrir el archivo, uno por proyecto aunque sirva a varios lenguajes, y los errores llegan solos mientras se escribe, sin sondeo. Si Termux no puede entrar en la carpeta del proyecto, arrancan desde su `home`. Comprobado en una Xiaomi Pad 7 Pro con `clangd`, `pyright` y `typescript-language-server`.
