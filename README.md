# ValCode

**English** · [Español](README.es.md)

[![CI](https://github.com/VMKayser/ValCode/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/VMKayser/ValCode/actions/workflows/ci.yml)
[![MIT license](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

A native code editor for Android tablets and phones that looks and works like Visual Studio Code. The core is written in **Rust**, the interface in **Kotlin with Jetpack Compose**, and compilers and language servers run in **Termux**. There is no Electron, and the interface is not a web page: Android's WebView only opens for the tabs that an extension draws with one.

ValCode is an independent project. It is not a port of VS Code and has no relationship with Microsoft.

![The editor with suggestions and the terminal, on a tablet](fastlane/metadata/android/en-US/images/tenInchScreenshots/1.png)

<details>
<summary>More screenshots: Markdown and phone</summary>

![Markdown preview next to the text, with the light theme](fastlane/metadata/android/en-US/images/tenInchScreenshots/2.png)

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="320" alt="A Python file open on a phone">

</details>

## Status

Version 0.5.0, in development. It is tested on a Xiaomi Pad 7 Pro and on a phone-sized emulator.

The interface is in English and Spanish and follows the language of your device. To choose one, run **Preferences: Configure Display Language** from the Command Palette.

## Install

Download the APK from [the latest release](https://github.com/VMKayser/ValCode/releases/latest). Almost every phone and tablet uses `ValCode-arm64-release.apk`; if you are not sure, `ValCode-universal-release.apk` works on all of them. It needs Android 9 or later.

Every release is signed with the same certificate. Its SHA-256 fingerprint is `FD:5F:74:29:3E:30:E9:EA:A0:8A:70:79:5F:E3:B6:C0:9A:D7:92:4E:2C:B4:5C:2F:38:EA:50:D2:6D:D3:45:AF`.

## What it does

| Area | What is there |
| :--- | :--- |
| Editing | Multiple cursors, split view, folding, word wrap, find and replace with regular expressions, and indentation detected per file |
| Typing | Suggestions next to the cursor, VS Code's snippets, and brackets and quotes that close themselves |
| Languages | Tree-sitter for 14 languages. For the rest, VS Code's TextMate grammars (67 languages) or those of an extension, with an engine of its own in Rust |
| Keyboard and mouse | VS Code's shortcuts, two-step ones included, and dead keys. There is also a touch mode |
| Terminal | Several tabs, with Termux's shell or Android's own, which needs nothing installed |
| Code intelligence | Completion, hover, definitions, references, project-wide rename, quick fixes, parameter hints, inlay hints, CodeLens, diagnostics and formatting (also on save) through LSP |
| Debugging | Breakpoints, variables, call stack and console through DAP |
| Git | Stage, commit, push, pull and clone, with branches, merge conflicts, gutter marks and side-by-side comparison |
| Themes | 17 of the themes that ship with VS Code, and those of any extension |
| Extensions | From Open VSX or a `.vsix`. Themes, icons, grammars and snippets work with nothing else installed; those with a JavaScript program, such as Prettier or ESLint, run in Termux once you say you trust them. Sandboxed WebAssembly plugins |
| Markdown | A preview next to the text that updates as you type |
| Settings | A searchable tab that respects your `settings.json`, comments included. Per-project and per-language settings |

Editing, suggestions, snippets and Android's terminal work offline with nothing else installed. LSP, debugging, Git, compilers and extensions with a program need Termux and each one's tools. [What extensions can and cannot do yet](docs/specs/04_extension_host.md) (in Spanish).

## How it is organised

```
android/app            Interface in Kotlin and Jetpack Compose
android/rust-bridge    Builds the core and generates the Kotlin bindings
rust/crates/
  core-buffer          Text, cursors, history, and UTF-8 to UTF-16 conversion
  core-syntax          Tree-sitter, TextMate, themes, settings and .vsix loading
  core-languages       Language definitions
  core-markdown        Markdown preview and extension READMEs
  core-terminal        Terminal emulator
  core-pty             System processes and terminals
  core-lsp, core-dap   LSP and debugger clients
  core-search          File list, search and exclusions
  core-plugins         Sandbox for WebAssembly plugins
  core-protocol        Protocol between the app and the agent
  termux-agent         Agent that runs in Termux: terminal, files and processes
  uniffi-bridge        Bridge between Rust and Kotlin
exthost                Node.js program that gives extensions the `vscode` module, in Termux
```

The app and the agent talk over `127.0.0.1` with a binary protocol of their own, authenticated with a random 256-bit token. The interface asks the core for everything on screen in a single call per frame, so it does not cross the bridge once per line.

## Build

You need stable Rust with the `aarch64-linux-android` target, `cargo-ndk`, JDK 21, Android SDK 35 and NDK `28.2.13676358`.

```bash
# Core tests
cargo test --workspace

# Core, agent, app tests and debug APK
cd android
./gradlew :rust-bridge:buildRustDebug \
          :rust-bridge:buildTermuxAgentArm64 \
          :rust-bridge:generateUniFFIBindings \
          :app:testDebugUnitTest \
          :app:assembleDebug
```

The APK ends up in `android/app/build/outputs/apk/debug/`. It is built for ARM64; add `-Pvalcode.abis=arm64-v8a,armeabi-v7a,x86_64` for the other architectures. Every CI run also publishes the APK as the `valcode-arm64-debug` artifact.

## Documentation

These documents, the code comments and the changelog are in Spanish.

- [Architecture](docs/ARCHITECTURE.md): components, threads and memory budget.
- [Design rules](docs/DESIGN_RULES.md): memory, text encoding, battery, security and quality.
- [Roadmap](docs/ROADMAP.md): what each phase includes and how it was checked.
- Specifications: [agent protocol](docs/specs/01_termux_agent_protocol.md), [editing surface](docs/specs/02_editor_surface_viewport.md), [languages, themes and `.vsix`](docs/specs/03_languages_themes_vsix.md) and [extensions with a program](docs/specs/04_extension_host.md).

Issues and pull requests are welcome in English or Spanish.

### Translating ValCode

The code carries each text in Spanish, and [`l10n/en.json`](l10n/en.json) says how it reads in English. To add a language:

1. Copy `l10n/en.json` as `l10n/<code>.json` and translate the values. Leave the keys and the `{0}` placeholders as they are.
2. Add it to `LANGUAGES` and `NAMES` in [`core-l10n`](rust/crates/core-l10n/src/lib.rs), to `valcode.displayLanguage` in [`settings.rs`](rust/crates/core-syntax/src/settings.rs) and to [`locales_config.xml`](android/app/src/main/res/xml/locales_config.xml).
3. Run `cargo test -p core-l10n -p core-syntax`, which checks the placeholders and the list of languages.

## License

The code is released under the [MIT](LICENSE) license. Third-party icons, fonts and other assets are listed in [NOTICE](NOTICE).
