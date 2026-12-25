# Reglas de Diseño e Ingeniería — ValCode

Estas **13 reglas (`R-01` a `R-13`)** son contratos técnicos no negociables para todo el código de ValCode (Rust y Kotlin). Su cumplimiento garantiza bajo consumo de RAM, máxima duración de batería, latencia estable a 144Hz y seguridad al importar recursos de terceros.

---

### `R-01` — Cero texto duplicado en la JVM
- **Regla:** El contenido completo de cualquier archivo abierto vive **exclusivamente** en Rust dentro de `ropey::Rope`. Kotlin/Compose jamás mantiene una copia completa del documento en `String`, `StringBuilder` o `SpannableStringBuilder`.
- **Justificación:** Duplicar archivos grandes en la memoria gestionada de ART/JVM dispara el consumo de RAM y provoca pausas del Garbage Collector durante la edición.
- **Cómo se verifica:** Revisión estática de `android/app` y pruebas unitarias asegurando que `EditorViewModel` y `EditorSurfaceView` solo reciben estructuras `ViewportFrame` limitadas a las líneas visibles.

---

### `R-02` — Una sola llamada FFI por frame
- **Regla:** `EditorSurfaceView.onDraw()` obtiene toda la información necesaria para dibujar la pantalla mediante **una única llamada UniFFI por frame** (`get_viewport_frame`), nunca invocando JNI/FFI por cada línea, token o carácter.
- **Justificación:** Cruzar la frontera JNI/UniFFI tiene un coste fijo por llamada; agrupar líneas, spans, cursores, diagnósticos y guías en un solo lote mantiene el frame por debajo de `2 ms`.
- **Cómo se verifica:** Inspección del contrato en `uniffi-bridge` y perfilado de tiempo de frame (`dumpsys gfxinfo` + benchmark Rust).

---

### `R-03` — Cero asignaciones de memoria dentro de `onDraw()`
- **Regla:** El método `EditorSurfaceView.onDraw(canvas)` no debe instanciar objetos (`Paint`, `Rect`, `RectF`, `Path`, `String` temporales, lambdas ni colecciones boxed). Todo recurso gráfico se pre-aloca al inicializar o al cambiar fuente/tema.
- **Justificación:** A 144Hz (`6.9 ms` por frame), cualquier presión al Garbage Collector produce caídas de frames (*jank*) perceptibles al hacer scroll.
- **Cómo se verifica:** Auditoría de `onDraw()` en revisiones de código y verificación de `< 1%` de *janky frames* con `adb shell dumpsys gfxinfo dev.valcode.ide`.

---

### `R-04` — Renderizado 100% guiado por eventos para máxima batería
- **Regla:** Prohibido ejecutar un bucle continuo de refresco a 144Hz cuando el editor está quieto. El Canvas solo llama a `invalidate()` cuando cambia un dato real: entrada de teclado/ratón, scroll activo (`OverScroller`), diagnóstico/LSP entrante o parpadeo del cursor (solo mientras la ventana tiene foco y el modo ahorro de batería está desactivado).
- **Justificación:** Mantener la GPU y los núcleos grandes refrescando texto estático drena la batería de la tablet innecesariamente.
- **Cómo se verifica:** Trazas de Android GPU Profiler / `Choreographer` verificando `0` frames renderizados tras 2 segundos sin interacción del usuario.

---

### `R-05` — Gestión agresiva de recursos y ciclo de vida en HyperOS
- **Regla:** En `onStop()`, ValCode pausa temporizadores de parpadeo, watchers locales y heartbeats de red. Antes guarda lo pendiente del autoguardado local y la sesión, con un límite de 1 s: es el último aviso antes de que Android pueda cerrar el proceso. Los servidores LSP y `valcode-agent` tienen temporizadores de apagado automático por inactividad (configurables) y política LRU de servidores simultáneos según la RAM del dispositivo.
- **Justificación:** Maximiza autonomía de batería, evita que HyperOS cierre procesos inesperadamente por consumo en segundo plano y mantiene libre la RAM de la tablet cuando se cambia de aplicación.
- **Cómo se verifica:** Pruebas de ciclo de vida Android + verificación de procesos activos en Termux tras expirar `idleTimeoutSeconds`.

---

### `R-06` — Contrato estricto de codificación UTF-8 / UTF-16 / Grapheme Clusters
- **Regla:** Todas las fronteras entre Rust, Tree-sitter, Android y LSP usan tipos explícitos (`ByteOffset`, `CharIdx`, `Utf16Col`, `VisualCol`). Todas las conversiones se centralizan en `core-buffer::encoding`; está prohibido indexar strings arbitrariamente con `.len()` o `charAt()` asumiendo igualdad entre bytes y columnas visuales.
- **Justificación:** Rust/Tree-sitter operan en bytes UTF-8, mientras que Android (`InputConnection`, `drawTextRun`) y LSP usan unidades UTF-16, y el cursor humano avanza por clústeres de grafemas extendidos. Un fallo desalinea cursores con `ñ`, tildes o emojis.
- **Cómo se verifica:** Matriz obligatoria de tests unitarios en `core-buffer` cubriendo español (`á, é, í, ó, ú, ü, ñ, ¿, ¡`), acentos descompuestos NFD, emojis de 4 bytes y secuencias ZWJ (`👨‍👩‍👧‍👦`), CJK y saltos `LF`/`CRLF`.

---

### `R-07` — Modo Ordenador (`Desktop`) primero, con abstracción limpia para `Touch` futuro
- **Regla:** Toda interacción del editor se canaliza a través de `EditorInputStrategy`. La Fase 1 implementa `DesktopInputStrategy` (teclado físico + ratón/trackpad) como experiencia principal, dejando definidos sin acoplamiento los hooks para `TouchInputStrategy` en una fase posterior.
- **Justificación:** Garantiza ergonomía de escritorio real desde el día 1 en la tablet sin interferencias táctiles ni reescrituras futuras al habilitar el modo táctil opcional.
- **Cómo se verifica:** Verificación de que `EditorViewModel` y `core-buffer` desconocen el origen físico del evento (teclado/ratón vs táctil) y operan solo con acciones semánticas (`EditorAction`).

---

### `R-08` — Cero lenguajes hardcodeados en la UI
- **Regla:** Ningún componente Kotlin de la interfaz puede contener listas fijas de extensiones, nombres de lenguajes o comandos LSP/compilación. Toda definición de lenguaje, resaltado, comentarios, LSP, DAP y runner proviene declarativamente de `core-languages` (`languages.toml` + `settings.json`).
- **Justificación:** Permite soportar la gran mayoría de lenguajes existentes y futuros mediante configuración o importación de gramáticas, sin recompilar la aplicación.
- **Cómo se verifica:** Revisión de `android/app` para comprobar que el selector de lenguaje, iconos de pestañas y menú de ejecución leen dinámicamente el registro emitido por Rust.

---

### `R-09` — Fidelidad total a tokens de color de VS Code
- **Regla:** Prohibido usar colores hexadecimales fijos en componentes del Workbench o en el Canvas del editor. Todos los colores y estilos fluyen desde `ValCodeThemeTokens`, poblado por esquemas de temas estándar de VS Code (`colors`, `tokenColors`, `semanticTokenColors`).
- **Justificación:** Asegura fidelidad visual idéntica a VS Code en `Dark Modern` / `Light Modern` y permite cambiar por completo la apariencia de toda la app al cargar cualquier tema `.vsix`.
- **Cómo se verifica:** Lint/revisión en `android/app/src/main/kotlin/dev/valcode/ide/ui` comprobando uso exclusivo de `ValCodeTheme.colors` y pruebas de carga dinámica con temas claros y oscuros.

---

### `R-10` — Seguridad estricta en importación `.vsix`
- **Regla:** El cargador `.vsix` trata los paquetes exclusivamente como archivos ZIP pasivos de recursos (temas JSON, gramáticas TextMate `.tmLanguage.json`/`.plist`, packs de iconos SVG/JSON). Rechaza *path traversal* (`..`), limita la descompresión (`50 MB` y `500` entradas máximo) y **descarta/ignora estrictamente cualquier archivo ejecutable o script** (`.js`, `.mjs`, `.cjs`, `.wasm`, `.node`, binarios).
- **Justificación:** Mantiene la compatibilidad visual y sintáctica con el ecosistema VS Code con 0 MB de Node.js y sin superficie de ataque por ejecución de código arbitrario.
- **Cómo se verifica:** Tests unitarios en `core-syntax` con archivos `.vsix` malformados (ZIP slip, zip bomb simulada y payloads con scripts JS) verificando rechazo seguro.

---

### `R-11` — Cumplimiento legal y licencias
- **Regla:** ValCode mantiene código MIT, atribuye adecuadamente `codicon.ttf` (`CC-BY-4.0`) y fuentes/dependencias en `NOTICE`, y prohíbe incluir marcas registradas de Microsoft ("Visual Studio Code", logo oficial) o extensiones propietarias cerradas.
- **Justificación:** Protege la publicación limpia del proyecto en GitHub y futuros repositorios como F-Droid / IzzyOnDroid.
- **Cómo se verifica:** Verificación de `LICENSE`, `NOTICE` y revisión de assets/recursos antes de cada release.

---

### `R-12` — Puertas de calidad obligatorias
- **Regla:** Ninguna función expuesta por FFI puede usar `.unwrap()` o `.expect()` sobre entradas externas/de usuario (todo error se propaga tipado vía `Result<T, ValCodeError>`). Cada cambio en el núcleo debe superar `cargo test --workspace`, el benchmark de viewport `< 2 ms` y la compilación Android `./gradlew :app:testDebugUnitTest :app:assembleDebug`.
- **Justificación:** Un `panic!` no capturado en Rust a través de JNI aborta inmediatamente todo el proceso Android con pérdida de trabajo no guardado.
- **Cómo se verifica:** Ejecución en local y en CI de GitHub Actions en cada Pull Request.

---

### `R-13` — Todo texto para personas se puede traducir
- **Regla:** Un texto que se enseña se escribe en español dentro de `t("…")` en Kotlin o `t!("…")` en Rust, con huecos `{0}` en vez de interpolarlo, y su inglés va en `l10n/en.json`. Los textos fijos se marcan con `tLater` o `t_later!` y se traducen al enseñarlos. Los registros (`Log`) y lo que lee otro programa no se traducen.
- **Justificación:** Quien no habla español también usa ValCode, y un texto montado a trozos no se puede traducir a una lengua con otro orden.
- **Cómo se verifica:** `cargo test -p core-l10n` compara el código con la tabla y falla si falta o sobra alguno.
