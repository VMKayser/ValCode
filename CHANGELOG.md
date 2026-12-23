# Registro de cambios

## Sin publicar

- **Esquema:** las funciones, clases y demás del archivo abierto, bajo el árbol de archivos.
- **Ajustes de cada extensión** en la configuración, y desde el engranaje de la extensión.
- **Tus propios snippets,** por lenguaje, para todos o para un proyecto: «Configurar fragmentos de código» en el menú Archivo.
- **`import` automático** al aceptar una sugerencia, también con los servidores que lo mandan aparte.
- **Aviso cuando `settings.json` está mal escrito,** con la línea del error. Los errores de cualquier JSON se ven también sin servidor de lenguaje.
- **Terminal con iconos,** como la de VS Code.
- **«Abrir como proyecto»** en el menú de cada carpeta del explorador.
- **Más extensiones:** las que traen miles de archivos, como Python o Pyright, y las de hasta 100 MB ya se instalan.
- La llave que cierra un bloque ya no sale en rojo por un error de más arriba.
- Los errores de un archivo desaparecen al cerrarlo, y los servidores de lenguaje se enteran.
- El teclado en pantalla se esconde al pasar del editor a la configuración.
- Si Android corta la conexión con Termux sin avisar, el agente se da cuenta: ya no quedan agentes ni servidores de lenguaje olvidados.
- **Volver a ValCode desde otra app:** si Android congela Termux justo después, la terminal responde en unos segundos; antes podía tardar más de un minuto. La salida de ese rato no se pierde, y el explorador ya no dice «carpeta vacía» mientras tanto.
- Si la última carpeta abierta en Termux ya no existe, ValCode lo dice y se queda en el proyecto que hay.
- **Programas de npm en Termux:** ya arrancan desde la terminal y como servidores de lenguaje. Antes fallaban con «/usr/bin/env: bad interpreter», y con ellos Python, TypeScript, HTML, CSS, JSON y YAML.
- Instalar un servidor de lenguaje instala también Node si falta, y el servidor arranca al terminar sin tener que reconectar. TypeScript se queda en la versión 6, la última que su servidor entiende.
- **Git:** bien los archivos con ñ, tildes o corchetes en el nombre, los proyectos que son una carpeta de un repositorio y los conflictos. Lo ignorado sale en gris en el explorador.
- El explorador enseña los archivos que empiezan por punto, como `.gitignore` o `.env`.
- Atrás manda ValCode al fondo en todas las versiones de Android: en algunas lo cerraba, y con él la terminal.
- La lista de sugerencias ya no se cierra cuando aparece el teclado en pantalla.
- Al tocar una pestaña se escribe en ella, aunque antes se estuviera en la terminal.
- ValCode ya no se cierra solo al cerrar un archivo que se estaba editando cuando detrás queda la configuración, la ficha de una extensión o ninguna pestaña.
- La configuración recuerda lo que buscabas y por dónde ibas al volver a su pestaña.
- Con las sugerencias del teclado activadas, el teclado ya no sigue con la palabra de antes al mover el cursor, deshacer o cambiar de pestaña.
- Deshacer recupera lo que había seleccionado al escribir encima con un teclado que propone palabras, y ya no deja media palabra.
- Con un teclado físico, Ctrl+Z y los demás atajos llegan siempre a ValCode: el teclado en pantalla se quedaba con algunos.
- Ctrl+RePág y Ctrl+AvPág cambian de pestaña.
- Al esconder el teclado, el texto vuelve a donde estaba en vez de dejar la primera línea medio tapada.
- Con un proyecto de Termux abierto, `settings.json` ya se abre y se guarda bien.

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
