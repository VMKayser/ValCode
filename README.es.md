# ValCode

[English](README.md) · **Español**

[![CI](https://github.com/VMKayser/ValCode/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/VMKayser/ValCode/actions/workflows/ci.yml)
[![Licencia MIT](https://img.shields.io/badge/licencia-MIT-blue.svg)](LICENSE)

Editor de código nativo para Android, en tablets y teléfonos, con una interfaz al estilo de Visual Studio Code. El núcleo está escrito en **Rust**, la interfaz en **Kotlin con Jetpack Compose**, y los compiladores y servidores de lenguaje corren en **Termux**. No usa Electron, y la interfaz no es una página web: el WebView de Android solo se abre para las pestañas que una extensión dibuja con una.

ValCode es un proyecto independiente. No es un port de VS Code ni tiene relación con Microsoft.

![El editor con sugerencias y la terminal, en una tablet](fastlane/metadata/android/es-ES/images/tenInchScreenshots/1.png)

<details>
<summary>Más capturas: Markdown y teléfono</summary>

![Vista previa de Markdown al lado del texto, con el tema claro](fastlane/metadata/android/es-ES/images/tenInchScreenshots/2.png)

<img src="fastlane/metadata/android/es-ES/images/phoneScreenshots/1.png" width="320" alt="Un archivo de Python abierto en un teléfono">

</details>

## Estado

Versión 0.5.0, en desarrollo. Las fases 0 a 10 de la [hoja de ruta](docs/ROADMAP.md) están implementadas y la 11, que busca parecerse a VS Code en los detalles, está en curso. Se prueba en una Xiaomi Pad 7 Pro y en un emulador con tamaño de teléfono.

La interfaz está en español y en inglés, y sigue el idioma del dispositivo. Para elegir otro, usa **Preferencias: Configurar el idioma para mostrar** en la paleta de comandos.

## Instalar

Descarga el APK desde [la última versión](https://github.com/VMKayser/ValCode/releases/latest). Casi todos los teléfonos y tablets usan `ValCode-arm64-release.apk`; si no sabes cuál es el tuyo, `ValCode-universal-release.apk` vale para todos. Requiere Android 9 o posterior.

Todas las versiones van firmadas con el mismo certificado, cuya huella SHA-256 es `FD:5F:74:29:3E:30:E9:EA:A0:8A:70:79:5F:E3:B6:C0:9A:D7:92:4E:2C:B4:5C:2F:38:EA:50:D2:6D:D3:45:AF`.

## Qué hace

| Área | Qué hay |
| :--- | :--- |
| Edición | Multicursor, vista dividida, plegado, ajuste de línea, búsqueda y reemplazo con expresiones regulares, y sangría detectada en cada archivo |
| Escritura | Sugerencias junto al cursor, snippets de VS Code, y paréntesis y comillas que se cierran solos |
| Lenguajes | Tree-sitter para 14 lenguajes. Para el resto, las gramáticas TextMate de VS Code (67) o de una extensión, con un motor propio en Rust |
| Teclado y ratón | Atajos de VS Code, incluidos los de dos pasos, y teclas muertas en español. También hay un modo táctil |
| Terminal | Varias pestañas, con la shell de Termux o con la de Android, que no necesita instalar nada |
| Inteligencia de código | Sugerencias del servidor de lenguaje, información al pasar el ratón, ir a la definición y a las referencias, cambiar nombres en todo el proyecto, correcciones rápidas, parámetros, CodeLens, diagnósticos y formato (también al guardar) mediante LSP |
| Depuración | Puntos de interrupción, variables, pila de llamadas y consola mediante DAP |
| Git | Preparar, confirmar, subir, bajar y clonar, con ramas, conflictos al fusionar, marcas en el margen y comparación de versiones lado a lado |
| Temas | 17 de los que trae VS Code, y los de cualquier extensión |
| Extensiones | De Open VSX o de un `.vsix`. Los temas, iconos, gramáticas y snippets funcionan sin instalar nada más; las que traen un programa en JavaScript, como Prettier o ESLint, corren en Termux si dices que confías en ellas. Plugins WebAssembly aislados |
| Markdown | Vista previa al lado del texto, que se actualiza mientras se escribe |
| Configuración | Pestaña con buscador que respeta tu `settings.json`, comentarios incluidos. Ajustes por proyecto y por lenguaje |

La edición, las sugerencias, los snippets y la terminal de Android funcionan sin conexión y sin instalar nada más. El LSP, la depuración, Git, los compiladores y las extensiones con programa necesitan Termux y sus herramientas. [Qué pueden hacer las extensiones y qué aún no](docs/specs/04_extension_host.md).

## Cómo está organizado

```
android/app            Interfaz en Kotlin y Jetpack Compose
android/rust-bridge    Módulo que compila el núcleo y genera los enlaces de Kotlin
rust/crates/
  core-buffer          Texto, cursores, historial y conversión entre UTF-8 y UTF-16
  core-syntax          Tree-sitter, TextMate, temas, ajustes y carga de paquetes .vsix
  core-languages       Definición de lenguajes
  core-markdown        Vista previa de Markdown y README de las extensiones
  core-terminal        Emulador de terminal
  core-pty             Procesos y terminales del sistema
  core-lsp, core-dap   Clientes de LSP y de depuración
  core-search          Lista de archivos, búsqueda y exclusiones
  core-plugins         Entorno aislado para plugins WebAssembly
  core-protocol        Protocolo entre la app y el agente
  termux-agent         Agente que corre en Termux: terminal, archivos y procesos
  uniffi-bridge        Puente entre Rust y Kotlin
exthost                Programa de Node.js que da a las extensiones el módulo `vscode`, en Termux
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

El APK queda en `android/app/build/outputs/apk/debug/`. Requiere Android 9 o posterior y se compila para ARM64; con `-Pvalcode.abis=arm64-v8a,armeabi-v7a,x86_64` salen también las demás arquitecturas. Cada ejecución de CI también publica el APK como artefacto `valcode-arm64-debug`.

## Documentación

- [Arquitectura](docs/ARCHITECTURE.md): componentes, hilos y presupuesto de memoria.
- [Reglas de diseño](docs/DESIGN_RULES.md): memoria, codificación de texto, batería, seguridad y calidad.
- [Hoja de ruta](docs/ROADMAP.md): qué incluye cada fase y cómo se verificó.
- Especificaciones: [protocolo del agente](docs/specs/01_termux_agent_protocol.md), [superficie de edición](docs/specs/02_editor_surface_viewport.md), [lenguajes, temas y `.vsix`](docs/specs/03_languages_themes_vsix.md) y [extensiones con programa](docs/specs/04_extension_host.md).

### Traducir ValCode

El código lleva cada texto en español, y [`l10n/en.json`](l10n/en.json) dice cómo es en inglés. Para añadir un idioma:

1. Copia `l10n/en.json` como `l10n/<código>.json` y traduce los valores. Deja como están las claves y los huecos `{0}`.
2. Añádelo a `LANGUAGES` y `NAMES` en [`core-l10n`](rust/crates/core-l10n/src/lib.rs), a `valcode.displayLanguage` en [`settings.rs`](rust/crates/core-syntax/src/settings.rs) y a [`locales_config.xml`](android/app/src/main/res/xml/locales_config.xml).
3. Ejecuta `cargo test -p core-l10n -p core-syntax`, que comprueba los huecos y la lista de idiomas.

## Licencia

El código se distribuye bajo la licencia [MIT](LICENSE). Los iconos, fuentes y demás recursos de terceros están detallados en [NOTICE](NOTICE).
