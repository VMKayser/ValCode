# Arquitectura del Sistema — ValCode

Este documento define la arquitectura técnica de referencia de **ValCode** (`dev.valcode.ide`), diseñada para ofrecer una experiencia fiel a Visual Studio Code con latencia mínima, máximo ahorro energético y ejecución nativa en teléfonos y tablets Android.

---

## 1. Diagrama General del Sistema

```mermaid
flowchart TB
    subgraph AndroidApp["App Android (Kotlin + Jetpack Compose, targetSdk 35)"]
        Workbench["Workbench UI (TitleBar, ActivityBar, Sidebar, Tabs, Split View, Panel, StatusBar)"]
        Surface["EditorSurfaceView (Canvas 144Hz, InputConnection, EditorInputStrategy)"]
        TerminalUI["Panel Terminal multi-pestaña (solo dibuja)"]
        Adapter["Kotlin RustBridge Adapter (ViewModels, StateFlows, ValCodeThemeTokens)"]
        Launcher["TermuxLauncher (Intent com.termux.RUN_COMMAND + Setup Wizard)"]
    end

    subgraph RustCore["Rust Core (libvalcode_core.so vía UniFFI + cargo-ndk)"]
        FFI["UniFFI Batched Bridge (1 ViewportFrame por frame)"]
        Buffer["core-buffer (ropey, UndoTree, Multi-cursor, UTF-8 / UTF-16)"]
        LangReg["core-languages (languages.toml, settings.json, Semantic Tokens)"]
        Syntax["core-syntax (Tree-sitter 18+ estático, motor TextMate propio, VSIX loader)"]
        LSP["core-lsp (Cliente LSP + DAP async en Tokio)"]
        Search["core-search (grep-searcher, ignore, nucleo fuzzy)"]
        Git["core-git (gitoxide / gix)"]
        Term["core-terminal (Emulador VT100/ANSI, historial)"]
        LocalPTY["core-pty (Shell de Android, sin Termux)"]
        RPCClient["core-protocol (Multiplexor TCP 127.0.0.1 + Auth Token 256-bit)"]
    end

    subgraph Termux["Entorno Termux Nativo ARM64 (0% PRoot)"]
        Agent["valcode-agent (Binario Rust ~3 MB, auto-idle exit)"]
        PTY["PTY Shells (bash / zsh / fish vía openpty)"]
        LSPProcs["Servidores LSP y DAP bajo demanda"]
        ExtHost["exthost: extensiones de confianza en Node.js"]
        FS["Proyectos POSIX en Termux HOME (UFS 4.0 nativo)"]
    end

    Workbench --> Adapter
    Surface --> Adapter
    TerminalUI --> Adapter
    Adapter --> FFI
    FFI --> Buffer
    FFI --> LangReg
    FFI --> Syntax
    FFI --> LSP
    FFI --> Search
    FFI --> Git
    FFI --> Term
    Term --> LocalPTY
    Term --> RPCClient
    LSP --> RPCClient
    Workbench --> Launcher
    Launcher -. "Arranque inicial en background" .-> Agent
    RPCClient <== "TCP Loopback 127.0.0.1 + Bearer Token" ==> Agent
    Agent --> PTY
    Agent --> LSPProcs
    Agent --> ExtHost
    Agent --> FS
```

---

## 2. Hardware de Referencia y Contexto del SO

ValCode se diseña tomando como línea base la **Xiaomi Pad 7 Pro**, manteniendo compatibilidad general con teléfonos y tablets Android (`arm64-v8a`, `armeabi-v7a` y `x86_64`, desde Android 9):

| Componente | Especificación de Referencia | Impacto en la Arquitectura |
| :--- | :--- | :--- |
| **SoC** | Qualcomm Snapdragon 8s Gen 3 (4nm: 1x Cortex-X4 + 4x A720 + 3x A520) | Compilación paralela en Termux y parsing instantáneo en Rust |
| **Memoria** | 8 GB / 12 GB LPDDR5X | Presupuesto estricto `< 150 MB` base del IDE y LRU para LSPs |
| **Almacenamiento** | UFS 4.0 (256/512 GB) / UFS 3.1 (128 GB) | Acceso POSIX directo evitando cuellos de botella de SAF |
| **Pantalla** | 11.2" IPS 3.2K (`3200×2136`), relación `3:2`, hasta `144Hz` | Split View real de 2 editores lado a lado y frame budget `< 6.9 ms` |
| **SO / Modo** | HyperOS (Android 15/16) con Modo Workstation | Ventanas redimensionables, atajos de teclado físico y gestión agresiva de batería |

---

## 3. Estructura Objetivo del Monorepo

```text
ValCode/
├── Cargo.toml                         # Workspace Rust (core + termux-agent)
├── rust-toolchain.toml                # Toolchain fijado + target aarch64-linux-android
├── LICENSE                            # Licencia MIT del código fuente
├── NOTICE                             # Atribución CC-BY-4.0 (vscode-codicons) y avisos legales
├── README.md                          # En inglés; README.es.md es el mismo en español
├── fastlane/                          # Textos y capturas para las tiendas, como F-Droid
├── docs/
│   ├── ARCHITECTURE.md                # Este documento
│   ├── DESIGN_RULES.md                # Reglas de ingeniería R-01 a R-13
│   ├── ROADMAP.md                     # Plan por fases (Fase 0 a Fase 4)
│   └── specs/
│       ├── 01_termux_agent_protocol.md
│       ├── 02_editor_surface_viewport.md
│       ├── 03_languages_themes_vsix.md
│       └── 04_extension_host.md
├── exthost/                           # Módulo `vscode` para las extensiones, en Node.js puro; viaja dentro del núcleo
├── l10n/                              # Textos de la interfaz en cada idioma, menos el español del código
├── assets/
│   ├── fonts/                         # JetBrainsMono-*.ttf + codicon.ttf
│   ├── vscode/                        # Gramáticas, snippets y temas de VS Code (vscode.zip)
│   └── languages/                     # languages.toml (catálogo declarativo y presets LSP)
├── rust/
│   └── crates/
│       ├── core-buffer/               # ropey, undo/redo, multi-cursor, composing, UTF-8/UTF-16
│       ├── core-l10n/                 # Elige el idioma y rellena los textos de l10n/
│       ├── core-languages/            # Registro declarativo de lenguajes y presets LSP/Runners
│       ├── core-syntax/               # Tree-sitter (18+) + motor TextMate propio + .vsix loader
│       ├── core-search/               # ignore + globset: lista de archivos, búsqueda y files.exclude
│       ├── core-git/                  # Diff en gutter + status/stage/commit con gix
│       ├── core-lsp/                  # Cliente LSP + Semantic Tokens + DAP async (Tokio)
│       ├── core-terminal/             # Emulador VT100/ANSI: celdas, historial y cambios por línea
│       ├── core-pty/                  # openpty + fork/exec, compartido por la app y valcode-agent
│       ├── core-protocol/             # Framing binario multiplexado + Token Auth 256-bit
│       ├── uniffi-bridge/             # cdylib exportando ViewportFrame y API por lotes a Kotlin
│       └── termux-agent/              # Binario ejecutable nativo ARM64 (valcode-agent)
├── android/
│   ├── settings.gradle.kts
│   ├── build.gradle.kts               # compileSdk 35, targetSdk 35, ndkVersion "28.2.13676358"
│   ├── rust-bridge/                   # Módulo Gradle: cargo-ndk + uniffi-bindgen automático
│   └── app/src/main/
│       ├── AndroidManifest.xml        # RUN_COMMAND, <queries> com.termux, MANAGE_EXTERNAL_STORAGE
│       └── kotlin/dev/valcode/ide/
│           ├── theme/                 # Motor dinámico de tokens VS Code -> Compose
│           ├── ui/workbench/          # TitleBar, ActivityBar, Sidebars, Tabs, Breadcrumbs, StatusBar
│           ├── ui/editor/             # EditorSurfaceView, EditorInputStrategy, Desktop/Touch, IME
│           ├── ui/palette/            # Command Palette (Ctrl+Shift+P) y Quick Open (Ctrl+P)
│           ├── ui/terminal/           # Panel Terminal (VT100/ANSI) + Problems + Output
│           ├── bridge/                # Adaptador Kotlin limpio sobre bindings UniFFI
│           └── termux/                # TermuxLauncher + Setup Wizard + Reconexión automática
└── .github/workflows/
    ├── ci.yml                         # cargo test + gradle unit tests + APK debug ARM64 + revisión de ARMv7 y x86_64
    └── release.yml                    # APK firmados por ABI + universal + valcode-agent
```

---

## 4. Por Qué Agente Nativo en Termux en Lugar de PRoot

Debido a que la prioridad es el **máximo rendimiento** y la **distribución open-source en GitHub / F-Droid** (sin restricciones artificiales de Google Play que impiden la interoperabilidad), PRoot queda descartado como backend principal:

| Dimensión | Linux embebido con PRoot | Agente Nativo en Termux (`valcode-agent`) |
| :--- | :--- | :--- |
| **Mecanismo de syscalls** | Intercepta cada syscall en espacio de usuario vía `ptrace()` y amplifica 2 cambios de contexto a **4–10** por llamada | Llamadas directas al kernel Linux de Android sobre Bionic libc |
| **Consumo de RAM extra** | ~5–15 MB por árbol de procesos + 150–400 MB en disco para el rootfs | **~4–8 MB** el daemon Rust (0 MB cuando se cierra ValCode o expira el idle timeout) |
| **Rendimiento de CPU puro** | ~90% del nativo | **100% nativo ARM64** |
| **I/O, Git, `cargo`, `npm`, `pip` y LSP** | **2x a 10x más lento** (penalización severa en `stat`/`openat` sobre miles de archivos) | **100% nativo** sobre UFS 4.0 |
| **Tamaño del APK** | 50–250+ MB | **~18–28 MB** |
| **Uso sin Termux** | N/A | **Degradación elegante:** edición, Tree-sitter, TextMate, temas `.vsix` y búsqueda local y una terminal con los comandos de Android funcionan 100% offline sin Termux |

Toda la interacción con el entorno de ejecución pasa por el trait `RuntimeBackend` en Rust:
- **`TermuxAgentBackend`** (principal): puente autenticado hacia `valcode-agent`.
- **`LocalAndroidBackend`** (siempre disponible): edición, resaltado, búsqueda y git en almacenamiento local, más la terminal integrada (§6.3).
- **Extensible a futuro:** `SshRemoteBackend` (programar conectado a un servidor/PC remoto) o `StandaloneTargetSdk28Backend` (sabiendo que Android 15/16 permite instalar `targetSdk >= 24`) sin cambiar una sola línea de UI o del editor.

---

## 5. Modelo de Hilos y Concurrencia

La separación estricta de responsabilidades entre hilos evita micro-tirones a 144Hz y bloqueos ANR:

1. **Hilo UI de Android (`MainLooper`):**
   - Solo ejecuta composición de Jetpack Compose, despacho de eventos de entrada (`KeyEvent`/`MotionEvent`) y `EditorSurfaceView.onDraw()`.
   - Nunca realiza I/O de disco, red, parseo de JSON/VSIX ni espera respuestas asíncronas de LSP o Termux.
   - Adquiere únicamente el snapshot `ViewportFrame` (lectura rápida sincronizada `< 2 ms`).
2. **Runtime Tokio en Rust (`valcode-rt`):**
   - Hilos worker dedicados para: I/O multiplexado TCP con `valcode-agent`, máquina de estados LSP/DAP, indexación de archivos y búsqueda con `grep-searcher`, operaciones `gix` y parseo asíncrono de fallback TextMate en archivos grandes.
   - Notifica cambios de estado a Kotlin mediante callbacks UniFFI despachados hacia `MutableSharedFlow` / `MutableStateFlow` en `Dispatchers.Default`.
3. **Disciplina de Locks:**
   - El `Document` activo mantiene la mutación directa en memoria inmediata para no introducir latencia al escribir; el lock del buffer nunca se retiene mientras se esperan operaciones de red o disco.

---

## 6. Modos de Interacción (`InputMode`)

El modo decide lo que se ve: el tamaño de los botones y la barra de símbolos. Lo que hace un toque en el editor lo decide **con qué se toca**, porque en una tablet con teclado se usan el ratón y el dedo a la vez: `EditorSurfaceView` reparte cada gesto entre `DesktopInputStrategy` y `TouchInputStrategy`.

- **`InputMode::Desktop` (Prioridad absoluta desde Fase 1):**
  - Diseñado para tablet acoplada a **teclado físico + ratón o trackpad** (Xiaomi Pad 7 Pro Keyboard).
  - Acordes de teclado VS Code (incluyendo secuencias de 2 pasos como `Ctrl+K Ctrl+S`), teclas muertas de teclado físico en español (`á, é, í, ó, ú, ñ`), puntero de ratón dinámico (`PointerIcon`), hover LSP, scroll vertical/horizontal/zoom con rueda, selección por arrastre/doble/triple clic, `Alt+Click` multi-cursor y menú contextual con clic derecho.
- **`InputMode::Touch` (sin teclado físico; `"auto"`, el valor de fábrica, lo elige solo):**
  - Los puntos de extensión (`TouchSelectionHandles`, `LongPress`, `PinchZoom`, `TouchAccessoryBar`) quedan aislados en `TouchInputStrategy`, conmutable mediante `"valcode.inputMode": "desktop" | "touch" | "auto"`, sin contaminar la ergonomía ni el espacio en pantalla del modo escritorio.

### 6.1 Disposición según el espacio (`WorkbenchLayout`)

La disposición depende del tamaño real de la ventana, ya descontados las barras del sistema y el teclado en pantalla, y no del tipo de equipo. Sirve igual para teléfonos, plegables, tablets y pantalla dividida:

| Espacio disponible | Qué cambia |
| :--- | :--- |
| Ancho < 720 dp | La barra lateral pasa a ser un cajón sobre el editor |
| Ancho < 600 dp | La barra de actividades va dentro del cajón, el menú en **⋯** y los editores divididos se apilan |
| Alto < 420 dp | Se ocultan la ruta del archivo y la barra de estado |
| Alto < 260 dp (apaisado con teclado) | Se ocultan también la barra de título y las pestañas |

### 6.2 Sesión y cambios sin guardar (`SessionManager`)

Android cierra procesos en segundo plano sin avisar. Cada 2 s, si algo cambió, y siempre en `onStop()`, se anotan en `noBackupFilesDir/session` el proyecto, las pestañas y una copia de cada documento sin guardar. La copia la escribe Rust, así que el texto no cruza a la JVM (`R-01`).

- Al volver a abrir, todo reaparece como estaba. Lo que vive en Termux se reabre al reconectar el agente.
- Si otra app cambió el archivo entretanto, la copia reaparece igual, pero no se guarda sola: se pregunta qué versión se queda.

**Archivos que cambian por fuera** (la terminal, `git`, otra app). Rust guarda la fecha del archivo al leerlo y al guardarlo:

- **Guardar nunca pisa un cambio ajeno.** Si la fecha no coincide, `save_document` falla con `FileChanged` y se elige entre la versión del editor y la del disco. Elegir la del disco se puede deshacer.
- **Sin cambios propios, el documento se recarga solo** (`refresh_document`), con el cursor junto al mismo texto.
- **No hay sondeo (`R-04`).** Se comprueba al recuperar el foco de la ventana y 600 ms después de que la terminal deje de escribir tras un comando. Si un programa se redibuja solo (`top`), como mucho cada 5 s. A la vez se ponen al día el explorador y git.

### 6.3 Terminal

Hay dos clases de pestaña y comparten emulador, teclado y panel:

| Pestaña | Dónde corre la shell | Qué trae |
| :--- | :--- | :--- |
| `sh #n` | Proceso hijo de la propia app (`core-pty`) | `/system/bin/sh` y los comandos de Android (toybox). Abre sin instalar nada |
| `bash #n` | Termux, a través de `valcode-agent` | Paquetes: `git`, Python, Node, compiladores, servidores LSP |

- **El emulador vive en Rust (`core-terminal`).** Kotlin guarda un espejo (`TerminalMirror`) y pide con `terminal_frame(canal, revisión)` solo las líneas que cambiaron. Nada consulta en bucle: el lector duerme hasta que `OutputSignal` avisa (`R-04`).
- **La salida de `sh` no pasa por la JVM.** Una tarea de Tokio la lee y la procesa; la interfaz recoge el resultado una vez por fotograma, o diez veces por segundo si pasan más líneas de las que se pueden leer.
- **Las `sh` no dependen de Termux.** Conectar, perder o apagar el agente no las cierra ni les quita el foco.
- **Fin de una `sh`:** al cerrar la pestaña recibe `SIGHUP` y, si a los 2 s sigue viva, `SIGKILL`. Si Android cierra la app, se van con ella.
- **`$HOME` propio:** `files/home`, con un `.mkshrc` que se crea la primera vez y que el usuario puede editar.

---

## 7. Almacenamiento en Android y Cumplimiento `W^X`

1. **Política `W^X` (Android 10+ / `targetSdk 35`):**
   - Android prohíbe `execve()` o carga dinámica de binarios escribibles desde el directorio de datos de la app.
   - Por ello, ValCode **nunca descarga ni carga `.so` en tiempo de ejecución (`dlopen`)**:
     - Nivel 1 (`Tree-sitter`): enlazado estáticamente dentro de `libvalcode_core.so`.
     - Nivel 2 (motor TextMate propio sobre `fancy-regex`): las gramáticas de VS Code (`assets/vscode/`) y las de las extensiones, en Rust puro.
     - Nivel 3 (LSP/compiladores): ejecutados nativamente dentro del contexto permitido de Termux vía `valcode-agent`.
     - La terminal integrada ejecuta `/system/bin/sh`, que ya viene en Android. Un programa copiado en `files/home` no se puede ejecutar; un script sí, con `sh script.sh`.
2. **Acceso Rápido al Sistema de Archivos (Evitando cuellos de SAF):**
   - **Proyectos en Termux (`$HOME`):** Leídos, buscados y observados directamente por `valcode-agent` sobre POSIX nativo (velocidad UFS 4.0 real, sin copias ni SAF).
   - **Proyectos en almacenamiento compartido (`/sdcard/...`):** Al distribuirse en GitHub / F-Droid, ValCode solicita `MANAGE_EXTERNAL_STORAGE` para acceso POSIX directo desde Rust, manteniendo SAF como respaldo opcional si el usuario prefiere no otorgar dicho permiso.

---

## 8. Presupuesto de RAM, Latencia y Batería

| Métrica | Objetivo Máximo | Estrategia Principal |
| :--- | :--- | :--- |
| **RAM base del IDE (sin LSP)** | **< 150 MB PSS** | Compose + Canvas (`60–100 MB`), Rust Core (`20–45 MB`), `valcode-agent` (`4–8 MB`); cero copia del texto en la JVM |
| **Generación de `ViewportFrame` (100k líneas)** | **< 2 ms** | `ropey::Rope` ($O(\log N)$) + `tree-sitter` incremental + consulta estricta al rango visible |
| **Tiempo de `onDraw()` en 3.2K @ 144Hz** | **< 4 ms** (límite 6.9 ms) | Una sola llamada FFI por frame + cero asignaciones de objetos en `onDraw()` |
| **Consumo CPU/GPU en reposo** | **0%** | Renderizado 100% guiado por eventos (sin loop de juego), pausa de parpadeo de cursor sin foco |
| **Consumo en segundo plano (HyperOS)** | **~0% / 0 MB extra** | Pausa de watchers en `onStop()`, heartbeat suspendido y auto-cierre por inactividad de LSPs y `valcode-agent` |
