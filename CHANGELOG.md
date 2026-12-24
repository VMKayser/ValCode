# Registro de cambios

## 0.5.1 — 2026-12-24

Corrige un cierre de la 0.4.0 y la 0.5.0. Se instala encima y conserva tus datos.

### Arreglado

- **ValCode se cerraba** al escribir «coment» en la paleta de comandos.
- Tampoco lo cierran ya los resultados, ajustes o variables que salen repetidos en una lista.

### Qué archivo descargar

- `ValCode-arm64-release.apk`: casi todos los teléfonos y tablets.
- `ValCode-universal-release.apk`: cualquier dispositivo, si no sabes cuál elegir.
- `ValCode-armv7-release.apk` y `ValCode-x86_64-release.apk`: dispositivos antiguos de 32 bits, y Chromebooks o emuladores.

Requiere Android 9 o posterior. Android pedirá permiso para instalar aplicaciones de origen desconocido.

## 0.5.0 — 2026-12-23

Corrige un cierre inesperado de la 0.4.0 y se acerca más a VS Code. Conviene actualizar: se instala encima y conserva tus datos.

### Nuevo

- **Esquema:** las funciones, clases y demás del archivo abierto, bajo el árbol de archivos.
- **Ajustes de cada extensión** en la configuración, y desde el engranaje de la extensión.
- **Tus propios snippets,** por lenguaje, para todos o para un proyecto: «Configurar fragmentos de código» en el menú Archivo.
- **`import` automático** al aceptar una sugerencia, también con los servidores que lo mandan aparte.
- **Aviso cuando `settings.json` está mal escrito,** con la línea del error. Los errores de cualquier JSON se ven también sin servidor de lenguaje.
- **Python y TypeScript con un botón:** al instalar su servidor se instala también Node si falta, y arranca al terminar sin reconectar. TypeScript se queda en la versión 6, la última que su servidor entiende.
- **Más extensiones:** las que traen miles de archivos, como Python o Pyright, y las de hasta 100 MB ya se instalan.
- **Terminal con iconos,** como la de VS Code.
- **«Abrir como proyecto»** en el menú de cada carpeta del explorador.
- Ctrl+RePág y Ctrl+AvPág cambian de pestaña.
- El explorador enseña los archivos que empiezan por punto, como `.gitignore` o `.env`, y en gris lo que Git ignora.
- La configuración recuerda lo que buscabas y por dónde ibas al volver a su pestaña.

### Arreglado

- **ValCode se cerraba solo** al cerrar un archivo que se estaba editando, si detrás quedaba la configuración, la ficha de una extensión o ninguna pestaña.
- **Volver a ValCode desde otra app:** si Android congela Termux, la terminal responde en unos segundos; antes podía tardar más de un minuto. La salida de ese rato no se pierde, y el explorador ya no dice «carpeta vacía» mientras tanto.
- **Atrás** manda ValCode al fondo en todas las versiones de Android: en algunas lo cerraba, y con él la terminal.
- **Programas de npm en Termux:** ya arrancan desde la terminal y como servidores de lenguaje. Antes fallaban con «/usr/bin/env: bad interpreter».
- **Git:** bien los archivos con ñ, tildes o corchetes en el nombre, los proyectos que son una carpeta de un repositorio y los conflictos.
- **Deshacer** recupera lo que había seleccionado al escribir encima con un teclado que propone palabras, y ya no deja media palabra.
- **Teclado físico:** Ctrl+Z y los demás atajos llegan siempre a ValCode; el teclado en pantalla se quedaba con algunos.
- **Teclado en pantalla:** la lista de sugerencias ya no se cierra cuando aparece. Al esconderlo, el texto vuelve a donde estaba. También se esconde al pasar a la configuración.
- Con las sugerencias del teclado activadas, este ya no sigue con la palabra de antes al mover el cursor, deshacer o cambiar de pestaña.
- Al tocar una pestaña se escribe en ella, aunque antes se estuviera en la terminal.
- Con un proyecto de Termux abierto, `settings.json` ya se abre y se guarda bien.
- Si la última carpeta abierta en Termux ya no existe, ValCode lo dice y se queda en el proyecto que hay.
- Si Android corta la conexión con Termux sin avisar, ya no quedan agentes ni servidores de lenguaje olvidados.
- Los errores de un archivo desaparecen al cerrarlo, y los servidores de lenguaje se enteran.
- La llave que cierra un bloque ya no sale en rojo por un error de más arriba.

### Qué falta

- Las extensiones que necesitan JavaScript no se ejecutan; ValCode lo avisa antes de instalarlas.
- De los servidores de lenguaje se han probado en un dispositivo real los de C y C++, Python y TypeScript.
- El cursor se desvía un poco en líneas con caracteres chinos o japoneses.

### Qué archivo descargar

- `ValCode-arm64-release.apk`: casi todos los teléfonos y tablets.
- `ValCode-universal-release.apk`: cualquier dispositivo, si no sabes cuál elegir.
- `ValCode-armv7-release.apk` y `ValCode-x86_64-release.apk`: dispositivos antiguos de 32 bits, y Chromebooks o emuladores.
- `valcode-agent-*`: la app ya los incluye; no hace falta descargarlos.

Requiere Android 9 o posterior. Android pedirá permiso para instalar aplicaciones de origen desconocido.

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
