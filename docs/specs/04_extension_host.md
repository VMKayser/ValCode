# Especificación Bloque D: Extensiones con Programa en JavaScript

Muchas extensiones de VS Code son un programa que usa el módulo `vscode`. ValCode las ejecuta en Termux, en un proceso de Node.js aparte, y les da ese módulo. Aquí se explica cómo, y qué falta.

---

## 1. Piezas

```mermaid
flowchart LR
    UI["ExtensionRuntime (Kotlin): avisos, listas, barra de estado, salida, terminales"]
    Core["extension_host (Rust): documentos, ajustes, encargos"]
    Agent["valcode-agent (Termux)"]
    Host["exthost (Node.js): módulo vscode"]
    Ext["Extensiones en las que se confía"]
    UI <--> Core
    Core <-- "canal del agente" --> Agent
    Agent <-- "stdin / stdout" --> Host
    Host <--> Ext
```

- **`exthost/`** es JavaScript sin dependencias ni compilación. Va dentro de `libvalcode_core.so`; el núcleo lo copia a `~/.valcode/exthost/<huella>/` la primera vez.
- **El protocolo es LSP**, con el mismo cliente que los servidores de lenguaje. Las extensiones son para el editor un servidor más: sugerencias, información, definiciones, símbolos, correcciones, formato y diagnósticos llegan por el mismo camino. Lo que LSP no tiene va en mensajes `valcode/…`.
- **Un solo proceso** para todas las extensiones, como en VS Code. Una que falla o llama a `process.exit` no arrastra a las demás.

## 2. Confianza e instalación

1. Al instalar una extensión con programa, ValCode pregunta si se confía en su editor. Sin un sí, sirve solo lo pasivo (`R-10`).
2. Con Termux conectado, el paquete viaja por partes a `~/.valcode/extensions/<editor.nombre>/v<versión>-<tamaño>/`, y Node lo desempaqueta allí. Las versiones viejas y las desinstaladas se borran.
3. Si falta Node.js, un aviso ofrece instalarlo en la terminal.
4. Cada extensión arranca con sus `activationEvents`: un lenguaje, un comando, un archivo del proyecto o al terminar de abrir.

## 3. Lo que la extensión ve

- **Documentos:** los que están a la vista y los que cambió ValCode, con cambios incrementales. El texto vive en Rust; Node tiene su copia.
- **Ajustes:** los de fábrica de cada extensión, los del usuario y los del proyecto, con las secciones por lenguaje.
- **Archivos:** los de Termux, directamente. `findFiles` y los avisos de cambios respetan sus patrones.
- **Datos propios:** `globalState`, `workspaceState`, `secrets` y las carpetas de almacenamiento, en `~/.valcode/exthost-data/`. Los secretos quedan en un archivo de Termux, sin cifrar.

## 4. Lo que la extensión puede hacer

| Parte de la API | En ValCode |
| :--- | :--- |
| `languages.*` | Sugerencias, información, definición, referencias, símbolos, correcciones, parámetros, cambio de nombre, formato y diagnósticos |
| `commands` | En la paleta, y los de VS Code que tienen equivalente (`EditorCommands.kt`) |
| `window` | Avisos con botones, diálogos, listas, textos con comprobación, progreso, barra de estado, canales de salida y terminales |
| `workspace` | Abrir, editar y guardar documentos, `applyEdit`, participantes al guardar y vigilancia de archivos |
| `env` | Portapapeles y enlaces |

## 5. Lo que aún no

- Vistas propias: `Webview`, árboles laterales, editores personalizados y cuadernos.
- Decoraciones en el editor, CodeLens e indicaciones incrustadas.
- Atajos y menús declarados en `package.json`.
- Depuradores, tareas y proveedores de control de código fuente.
- Las opciones `env`, `shellPath` y `shellArgs` de las terminales.
- Módulos nativos (`.node`) compilados para otro sistema.

Una extensión que usa algo de esto no se detiene: recibe un objeto que no hace nada, y su ficha dice qué parte no funciona.

## 6. Cómo se prueba

- `node --test exthost/test/*.test.js`: la API, sin la app.
- `cargo test -p uniffi-bridge --lib -- --include-ignored extension_host`: el núcleo, el agente y Node juntos.
- `ExtensionRuntimeTest`: lo que se enseña y se responde en pantalla.
- Comprobado en un emulador, con Termux y Node.js 24, con Prettier, ESLint, Code Runner, Markdown All in One y Path Intellisense de Open VSX.
