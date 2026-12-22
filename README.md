# ValCode

[![CI](https://github.com/VMKayser/ValCode/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/VMKayser/ValCode/actions/workflows/ci.yml)
[![Licencia MIT](https://img.shields.io/badge/licencia-MIT-blue.svg)](LICENSE)

Editor de código nativo para tablets Android, con una interfaz al estilo de Visual Studio Code. El núcleo está escrito en **Rust**, la interfaz en **Kotlin con Jetpack Compose**, y la terminal y los compiladores corren en **Termux**. No usa Electron ni un navegador por dentro.

ValCode es un proyecto independiente. No es un port de VS Code ni tiene relación con Microsoft.

## Estado

Versión 0.4.0, en desarrollo. Las fases 0 a 5 de la [hoja de ruta](docs/ROADMAP.md) están implementadas y probadas en una Xiaomi Pad 7 Pro. Todavía no hay una versión publicada en tiendas.

## Qué hace

| Área | Qué hay |
| :--- | :--- |
| Edición | Multicursor, deshacer y rehacer, vista dividida, búsqueda en el archivo, plegado de código y guardado automático |
| Lenguajes | Resaltado incremental con Tree-sitter para 14 gramáticas. Para el resto, gramáticas TextMate con `syntect` |
| Teclado y ratón | Atajos de VS Code, incluidos los de dos pasos, y teclas muertas en español. También hay un modo táctil |
| Terminal | Varias pestañas conectadas a la shell de Termux, con color y sin PRoot |
| Inteligencia de código | Autocompletado, información al pasar el ratón, ir a la definición, diagnósticos y formato mediante LSP |
| Depuración | Puntos de interrupción, variables, pila de llamadas y consola mediante DAP |
| Git | Estado, preparar, descartar y confirmar cambios, con marcas en el margen |
| Extensiones | Temas, iconos y gramáticas de paquetes `.vsix`, sin ejecutar su JavaScript. Plugins WebAssembly aislados |

La edición y el resaltado funcionan sin conexión y sin instalar nada más. La terminal, el LSP y la depuración necesitan Termux y las herramientas de cada lenguaje.

## Cómo está organizado

```
android/app            Interfaz en Kotlin y Jetpack Compose
android/rust-bridge    Módulo que compila el núcleo y genera los enlaces de Kotlin
rust/crates/
  core-buffer          Texto, cursores, historial y conversión entre UTF-8 y UTF-16
  core-syntax          Tree-sitter, TextMate y carga de paquetes .vsix
  core-languages       Definición de lenguajes y ajustes
  core-lsp, core-dap   Clientes de LSP y de depuración
  core-plugins         Entorno aislado para plugins WebAssembly
  core-protocol        Protocolo entre la app y el agente
  termux-agent         Agente que corre en Termux: terminal, archivos y procesos
  uniffi-bridge        Puente entre Rust y Kotlin
```

La app y el agente se comunican por `127.0.0.1` con un protocolo binario propio, autenticado con un token aleatorio de 256 bits. La interfaz pide al núcleo todo lo visible en una sola llamada por cuadro, para no cruzar el puente en cada línea.

## Compilar

Hace falta Rust estable con el destino `aarch64-linux-android`, `cargo-ndk`, JDK 21, el SDK 35 de Android y el NDK `28.2.13676358`.

```bash
# Pruebas del núcleo
cargo test --workspace

# Núcleo, agente, pruebas de la app y APK de depuración
cd android
./gradlew :rust-bridge:buildRustDebug \
          :rust-bridge:buildTermuxAgentArm64 \
          :rust-bridge:generateUniFFIBindings \
          :app:testDebugUnitTest \
          :app:assembleDebug
```

El APK queda en `android/app/build/outputs/apk/debug/`. Requiere Android 9 o posterior y un procesador ARM64. Cada ejecución de CI también publica el APK como artefacto `valcode-arm64-debug`.

## Documentación

- [Arquitectura](docs/ARCHITECTURE.md): componentes, hilos y presupuesto de memoria.
- [Reglas de diseño](docs/DESIGN_RULES.md): memoria, codificación de texto, batería, seguridad y calidad.
- [Hoja de ruta](docs/ROADMAP.md): qué incluye cada fase y cómo se verificó.
- Especificaciones: [protocolo del agente](docs/specs/01_termux_agent_protocol.md), [superficie de edición](docs/specs/02_editor_surface_viewport.md) y [lenguajes, temas y `.vsix`](docs/specs/03_languages_themes_vsix.md).

## Licencia

El código se distribuye bajo la licencia [MIT](LICENSE). Los iconos, fuentes y demás recursos de terceros están detallados en [NOTICE](NOTICE).
