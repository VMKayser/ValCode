# Registro de cambios

## 0.4.0 — 2026-12-23

Primera versión publicada de ValCode, un editor de código abierto para Android que se parece a VS Code y funciona en teléfonos y tablets.

### Qué trae

- **Editor:** colores para más de 60 lenguajes, varios cursores, plegado, minimapa, paréntesis por niveles, sangría detectada en cada archivo, y buscar y reemplazar.
- **Sugerencias y snippets** mientras escribes, también sin conexión.
- **Terminal propia**, sin instalar nada. Con [Termux](https://termux.dev) se añaden sus paquetes, Git, los servidores de lenguaje y la depuración.
- **Explorador, búsqueda, pestañas y configuración** donde los pondría VS Code, con `settings.json`.
- **Extensiones de Open VSX:** temas, iconos, gramáticas y snippets.

### Qué falta

- Las extensiones que necesitan JavaScript no se ejecutan; ValCode lo avisa antes de instalarlas.
- De los servidores de lenguaje solo se ha probado `clangd` en un dispositivo real.
- El cursor se desvía un poco en líneas con caracteres chinos o japoneses.

### Qué archivo descargar

- `ValCode-arm64-release.apk`: casi todos los teléfonos y tablets.
- `ValCode-universal-release.apk`: cualquier dispositivo, si no sabes cuál elegir.
- `ValCode-armv7-release.apk` y `ValCode-x86_64-release.apk`: dispositivos antiguos de 32 bits, y Chromebooks o emuladores.
- `valcode-agent-*`: la app ya los incluye; no hace falta descargarlos.

Requiere Android 9 o posterior. Android pedirá permiso para instalar aplicaciones de origen desconocido.
