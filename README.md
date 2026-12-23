# ValCode

IDE nativo, **offline-first** y de ultra bajo consumo de RAM para tablets Android, con una interfaz fiel a **Visual Studio Code**, núcleo de alto rendimiento en **Rust (`UniFFI`)**, frontend nativo en **Kotlin + Jetpack Compose** y ejecución de compiladores/LSP a velocidad nativa ARM64 mediante un agente ligero en **Termux** (sin Electron, sin Node.js en el host y sin PRoot).

> **Dispositivo de referencia:** Xiaomi Pad 7 Pro (Snapdragon 8s Gen 3, 8/12 GB LPDDR5X, pantalla 11.2" 3.2K 3:2 a 144Hz, UFS 4.0, teclado físico + ratón/trackpad y HyperOS Workstation).
> **Estado actual:** Commit fundacional de arquitectura, reglas de ingeniería y especificaciones técnicas detalladas (previo al andamiaje de código en Fase 0).

---

## Pilares del Proyecto

- **Modo Ordenador primero (`InputMode::Desktop`):** Enfoque prioritario en teclado físico (acordes estilo VS Code, teclas muertas en español `á, é, í, ó, ú, ñ`) y ratón/trackpad (`PointerIcon`, rueda, clic derecho, multi-cursor `Alt+Click`). La capa de entrada está abstraída mediante `EditorInputStrategy` para incorporar **`InputMode::Touch`** como opción futura sin refactorizar el núcleo ni el renderizador.
- **Motor Universal Multilenguaje en 3 Niveles:**
  1. **Nivel 1 (`Tree-sitter` nativo estático):** 18+ lenguajes principales enlazados estáticamente en `libvalcode_core.so` (sin `dlopen`, cumpliendo `W^X` de Android) para resaltado incremental `< 1 ms`, code folding, outline y breadcrumbs.
  2. **Nivel 2 (motor TextMate propio en Rust puro):** las mismas gramáticas que VS Code (67 lenguajes de fábrica) y las de cualquier extensión `.vsix`, con los mismos ámbitos que `vscode-textmate` y sin dependencias C de Oniguruma.
  3. **Nivel 3 (Cliente Genérico LSP / DAP / Semantic Tokens):** Soporte declarativo vía `languages.toml` y `settings.json` conectado a servidores LSP nativos en Termux (`rust-analyzer`, `pyright`, `typescript-language-server`, `clangd`, `gopls`, `jdtls`, etc.).
- **Fidelidad Visual a VS Code e Importación `.vsix`:** Anatomía completa del Workbench (Title Bar + Command Center, Activity Bar, Sidebar, Tabs, Breadcrumbs, Split View, Panel, Status Bar), iconos oficiales `codicon.ttf` (`CC-BY-4.0`) y temas, gramáticas y snippets de extensiones `.vsix` sin ejecutar JavaScript.
- **Máxima Eficiencia de Batería y RAM:** Renderizado **100% guiado por eventos** (0% CPU/GPU en reposo), cero duplicación del texto en la JVM, presupuesto base **< 150 MB PSS** y apagado automático por inactividad de servidores LSP y del agente Termux.

---

## Índice de Documentación

| Documento | Propósito |
| :--- | :--- |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Arquitectura global, diagrama del sistema, modelo de hilos, presupuesto de RAM/batería y por qué Termux nativo supera a PRoot |
| [docs/DESIGN_RULES.md](docs/DESIGN_RULES.md) | Reglas de ingeniería no negociables (`R-01` a `R-12`): memoria, UTF-8/UTF-16, batería, seguridad `.vsix` y calidad |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Hoja de ruta incremental desde la Fase 0 (herramientas y andamiaje) hasta la Fase 4 (DAP, WASM, Touch Mode y CI/CD) |
| [docs/specs/01_termux_agent_protocol.md](docs/specs/01_termux_agent_protocol.md) | **Bloque A:** Protocolo binario multiplexado, seguridad loopback + token 256-bit, `RUN_COMMAND`, PTY/FS/LSP y resiliencia HyperOS |
| [docs/specs/02_editor_surface_viewport.md](docs/specs/02_editor_surface_viewport.md) | **Bloque B:** Internos de `core-buffer`, contrato UTF-8/UTF-16/grafemas, API `ViewportFrame` por lotes, pipeline Canvas 144Hz e `InputMode` |
| [docs/specs/03_languages_themes_vsix.md](docs/specs/03_languages_themes_vsix.md) | **Bloque C:** Motor multilenguaje en 3 niveles, `languages.toml`, Semantic Tokens, `settings.json`, importador seguro `.vsix` y `codicon.ttf` |

---

## Licencia y Atribuciones

- El código fuente de ValCode se distribuye bajo la licencia [MIT](LICENSE).
- Consulta [NOTICE](NOTICE) para detalles sobre la atribución `CC-BY-4.0` de `vscode-codicons`, fuentes de terceros y avisos de marcas registradas.
