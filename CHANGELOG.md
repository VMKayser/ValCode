# Registro de cambios

## Sin publicar

### Nuevo

- **Extensiones con JavaScript:** Prettier, ESLint, Code Runner y otras ya funcionan, no solo los temas y los snippets. Corren en Termux con Node.js, y solo si dices que confías en su editor; puedes retirar la confianza cuando quieras. Sus comandos salen en la paleta, y sus avisos, listas, barra de estado, terminales y panel de salida se ven como en VS Code. La ficha de cada una dice qué le falta.
- **Las vistas de las extensiones en la barra lateral,** como las de Bookmarks o las mascotas de VS Code Pets: con su icono en la barra de actividades, sus árboles, botones, casillas y menús, o la página web que dibujen. También las que van en el explorador, en el control de código fuente y en la depuración.
- **Los menús y atajos de las extensiones:** lo que añaden sale en el menú del editor, en el del explorador y junto a las pestañas, como el ▷ de Code Runner, y sus teclas funcionan (`Ctrl+Alt+N`, o `Ctrl+B` para negrita con Markdown All in One). La paleta y la lista de atajos los enseñan.
- **Lo que las extensiones pintan en el código:** los mensajes de Error Lens al final de la línea, los comentarios de Better Comments, las sangrías de Indent Rainbow, y los colores de TODO Highlight y Color Highlight. También sus iconos junto al número de línea, como los de Bookmarks, y lo que escriben en medio del código, como los puntos de color de Color Highlight.
- **Las páginas de las extensiones:** las que abren una pestaña propia ya la enseñan, como la respuesta de «Send Request» en REST Client. Se abren al lado del código, o como una pestaña más en un teléfono, con los colores del tema y sus propios botones.
- **CodeLens,** como en VS Code: encima de cada función, cuántas veces se usa, y al tocarlo, dónde. En Rust, «▶ Run Test» ejecuta la prueba en la terminal. También los de las extensiones, como «Send Request» de REST Client. En TypeScript y JavaScript las referencias vienen apagadas, como en VS Code: se encienden en la configuración, buscando «codelens».
- **Pistas dentro del código,** como en VS Code: el tipo de cada variable y el nombre de cada parámetro salen en gris junto al código, sin ser parte del archivo: `let total: i32 = suma(a: 1, b: 2)`. Rust las da siempre; en TypeScript y JavaScript vienen apagadas, como en VS Code, y se encienden en la configuración, buscando «inlay». Se apagan todas con `editor.inlayHints.enabled`.
- **Lo que da un servidor de lenguaje ya no falta** si algo cambia mientras contesta, como le pasa a rust-analyzer al arrancar: se le vuelve a preguntar. Antes podían quedarse sin salir las pistas o las lentes hasta escribir algo.
- **Cada nombre con el color de lo que es,** como en VS Code: con un servidor de lenguaje, una constante o un parámetro se distinguen en todo el archivo, no solo donde se declaran, y en Rust se subraya lo que puede cambiar. También con lo que digan las extensiones y los temas. Se apaga con `editor.semanticHighlighting.enabled`.
- **Muestras de color,** como en VS Code: cada color escrito en el código lleva delante un cuadro que lo enseña, en CSS y en cualquier otro lenguaje (`#0078d4`, `rgb(…)`, `hsl(…)`). Con el servidor de CSS, también los que tienen nombre, como `red`. Se apagan con `editor.colorDecorators`.
- **Atrás cierra primero lo que haya abierto junto al código** (sugerencias, parámetros o el selector de color). Con un teclado conectado se salía de la aplicación.
- **Selector de color:** al tocar una muestra se elige otro color, con su opacidad, y se escribe al soltar de la misma forma en que estaba. Tocando el nombre se pasa a `rgb(…)`, `hsl(…)`, `#…` y las demás que sepa el lenguaje.
- **Dónde más está lo que miras,** como en VS Code: con el cursor en un nombre se resaltan los demás sitios donde se usa, y al elegir un texto, los que son iguales. Con un servidor de lenguaje no confunde dos cosas que se llaman igual, y distingue dónde se cambia. Se apaga con `editor.occurrencesHighlight` y `editor.selectionHighlight`.
- **Barra de desplazamiento con marcas,** como en VS Code: de un vistazo se ve en qué parte del archivo están los errores, los cambios de Git, los conflictos, lo que buscas y lo que marcan las extensiones. Se arrastra con el dedo o con el ratón, y también se esconde sola. Si hay líneas que no caben, sale otra abajo para ir a los lados.
- **Un minimapa de verdad:** recorre el archivo entero con los colores del código, enseña qué parte estás viendo y qué cambió, y sirve para moverse: toca o arrastra.
- **ValCode en inglés:** la interfaz sigue el idioma del dispositivo, o el que elijas con «Preferencias: Configurar el idioma para mostrar» o el ajuste `valcode.displayLanguage`. Cambia al momento, también en las extensiones que traen sus textos en ese idioma.
- **Git con servidor:** subir, bajar y sincronizar cambios, publicar una rama y clonar un repositorio, desde el panel de control de código fuente, la barra de estado o la paleta de comandos. Si el servidor pide entrar, ValCode abre en la terminal el inicio de sesión de GitHub; tu contraseña no pasa por la app.
- **Ramas:** cambiar, crear y traer las que solo están en el servidor, tocando la rama en la barra de estado.
- **Fusionar ramas y resolver conflictos,** como en VS Code: cada lado tiene su color y encima salen «Aceptar cambio actual», «entrante», «ambos» y «Comparar». «Git: Fusionar rama...» trae otra rama a la actual, y la fusión se puede anular. ValCode avisa si vas a preparar un archivo que aún tiene conflictos.
- **Comparar versiones:** tocar un cambio enseña el antes y el después, lado a lado o en una columna si la pantalla es angosta. También cuando un archivo abierto cambió fuera de ValCode, antes de elegir con cuál te quedas.
- El panel de Git confirma todos los cambios si no hay ninguno preparado, y pregunta el nombre y el correo la primera vez.
- **Cambiar un nombre en todo el proyecto** (`F2`), también en los archivos que no están abiertos.
- **Ir a referencias** (`Mayús+F12`): dónde se usa una función o una variable, por archivos.
- **Corrección rápida** (`Ctrl+.`): una bombilla avisa de que el error de la línea tiene arreglo, como añadir un `import` que falta.
- **Parámetros de la función** mientras se escribe la llamada.
- **Dar formato al guardar,** con el ajuste `editor.formatOnSave`.
- **Vista previa de Markdown** (`Ctrl+Mayús+V`, o `Ctrl+K V` para verla al lado): se actualiza mientras escribes y sigue al texto al desplazarlo. Con las imágenes del proyecto, y los enlaces llevan a los títulos y a otros archivos.
- **Ajustes por lenguaje,** como `"[python]": { "editor.tabSize": 4 }`. Go, Makefile, Markdown y YAML traen los de VS Code.
- **Ocultar archivos** del explorador y de las búsquedas con `files.exclude` y `search.exclude`, también desde la configuración.
- **Los proyectos de Termux tienen su propio `.vscode/settings.json`,** que se lee y se edita como los demás.
- Al volver a ValCode, cada pestaña sigue con su cursor, su desplazamiento y su ajuste de línea.
- **Los temas de VS Code, los de verdad:** Dark Modern y Light Modern eran una versión resumida. Ahora son los suyos, y vienen también Dark+, Light+, Monokai, Solarized, Abyss, Quiet Light y los demás.
- **Temas de alto contraste,** oscuro y claro, para quien necesita distinguir mejor las cosas: cada parte lleva su borde y lo elegido se rodea en vez de teñirse, como en VS Code.
- **El tema puede seguir al modo claro u oscuro del dispositivo,** como en VS Code: se activa en la configuración con `window.autoDetectColorScheme`, y se elige un tema para cada modo.
- **La terminal usa los colores del tema,** también en lo ya escrito. Con un tema claro el `$` de Termux no se veía; ahora un texto que no se leería sobre su fondo se oscurece o se aclara lo justo, como en VS Code.
- El código de la ficha de las extensiones y de la ayuda de las sugerencias tiene sus colores.

### Cambia

- La línea del cursor lleva un marco fino, como en VS Code.
- Al volver a una sección de la barra lateral, está como la dejaste: desplazada por donde ibas y con lo mismo abierto y plegado.
- Lo que encuentra «Buscar» lleva los colores del tema, y la coincidencia en la que estás se distingue de las demás.
- Los menús del editor y del explorador van por grupos, en el orden de VS Code.
- Con el editor partido, los botones de las extensiones salen solo en el panel que tiene el foco, como en VS Code.
- **La paleta de comandos recuerda lo que usas,** como en VS Code: primero lo último que elegiste y luego el resto por su nombre. Con ValCode en español, un comando también se encuentra por su nombre en inglés.
- «Abrir carpeta...» está también en la paleta de comandos y en `Ctrl+K Ctrl+O`.
- El botón azul de la barra de estado conecta Termux, y la paleta tiene «Termux: Conectar».
- `Alt+Z` ajusta las líneas solo del archivo que se ve, como en VS Code. Para todos, el ajuste es `editor.wordWrap`.

### Arreglado

- **ValCode se cerraba** al escribir «coment» en la paleta de comandos, desde la 0.4.0.
- El texto que un tema tacha ahora sale tachado.
- El botón «Enviar» de la terminal casi no se leía con un tema claro.
- **Con un teclado conectado, deslizar el dedo por el código lo seleccionaba** en vez de desplazarlo. Ahora el dedo y el ratón hacen cada uno lo suyo, aunque se usen a la vez, y dos dedos en el panel táctil desplazan.
- El cursor llega al momento al tocar con el dedo, y frenar el texto con un toque ya no lo mueve.
- El menú del editor salía lejos de donde se pedía, corrido el ancho de la barra lateral.
- Un clic en el minimapa movía el cursor.
- Al cambiar de tema con una comparación abierta, el código seguía con los colores del anterior.
- **Con un teclado físico, algunas letras salían cambiadas de orden** al escribir rápido justo después de volver al editor.
- Al escribir rápido, la lista de sugerencias podía quedarse en la letra anterior, y aceptar una escribía otra.
- Las sugerencias que van detrás de un punto marcan en azul las letras escritas, como las demás.
- Buscar una extensión por su identificador (`editor.nombre`) la pone la primera.
- Las extensiones instaladas enseñan su icono, también sin conexión.
- Los avisos de que no se pudo leer, guardar o crear un archivo salían en inglés.
- Descartar cambios pide siempre confirmación, y avisa si va a borrar un archivo nuevo.
- Los colores de un nombre dentro de una expresión dentro de una cadena, como en `f"{a.b}"`, ya no cortan los de alrededor.
- El código se colorea palabra por palabra como en VS Code: `if`, `return` o `import` van en morado, y los tipos, los números y las constantes con su color.
- La vista previa de Markdown respeta la alineación de las columnas de las tablas.
- Las líneas que se quedan fijas arriba al desplazar llevan sus colores.
- La pantalla ya no se queda desplazada a la derecha cuando las líneas se acortan.
- `Esc` cierra los menús que se abren con un botón o con el clic derecho.
- Si `settings.json` cambia desde otro programa, ValCode lo aplica sin reabrir el proyecto.
- Instalar un servidor de lenguaje sin una terminal de Termux abierta ya ejecuta la orden; antes solo abría la terminal.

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
