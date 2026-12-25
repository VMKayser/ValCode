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
| `languages.*` | Sugerencias, información, definición, referencias, apariciones, símbolos, correcciones, parámetros, cambio de nombre, formato, CodeLens, pistas dentro del código, colores, resaltado semántico y diagnósticos |
| `commands` | En la paleta, en los menús y con sus teclas (abajo), y los de VS Code que tienen equivalente (`EditorCommands.kt`) |
| `window` | Avisos con botones, diálogos, listas, textos con comprobación, progreso, barra de estado, canales de salida, terminales, páginas web en una pestaña, y árboles y páginas en la barra lateral (abajo) |
| `workspace` | Abrir, editar y guardar documentos, `applyEdit`, participantes al guardar y vigilancia de archivos |
| `env` | Portapapeles y enlaces |

### Menús y atajos

Salen de `package.json`, así que se ven antes de que la extensión arranque. Solo cuentan las de confianza.

- **Menús:** `commandPalette`, `editor/context`, `explorer/context`, `editor/title`, `editor/title/run`, `view/title` y `view/item/context`, con sus submenús, en los grupos y el orden de VS Code. Los demás no se enseñan.
- **Condiciones (`when` y `enablement`):** la gramática completa (`core-syntax/src/when.rs`), sobre el archivo, el lenguaje, la selección, el foco, los ajustes (`config.…`) y lo que la extensión diga con `setContext`. Una clave que ValCode no conoce vale como si no estuviera.
- **El comando recibe** la `Uri` del archivo sobre el que se abrió el menú, y en el explorador también la lista de lo elegido.
- **Teclas:** simples o de dos partes, y ganan a las de ValCode si su condición se cumple. Se atienden mientras la extensión está en marcha y ni la terminal ni un cuadro tienen el foco. Quedan fuera las que son de escribir, como `enter` o `tab` sin `ctrl`, `alt` ni `meta`: el editor no espera a una extensión para escribir.

### Decoraciones

Lo que `createTextEditorDecorationType` y `setDecorations` pintan sobre el texto (`extension_host/decorations.rs`).

- **Se ve:** fondos, bordes con sus lados, color y estilo de la letra, opacidad, líneas enteras, y los textos de `before` y `after`: detrás de la línea si están al final, y dentro de ella, apartando el código, si están en medio. Un espacio con fondo es una muestra de color: un cuadro, o un círculo si lleva `borderRadius: '50%'`. Con los colores del tema (`ThemeColor`), los que añade la extensión y los escritos como en CSS, distintos si hace falta en un tema claro y en uno oscuro.
- **Siguen al texto** mientras se escribe, según su `rangeBehavior`, sin esperar a que la extensión las mande otra vez.
- **Viajan juntas:** los tramos son una sola lista de números, y lo que se repite sin cambios no se envía.
- **Los iconos del margen** (`gutterIconPath`) van donde los puntos de interrupción, uno por línea. El cuadro solo lleva su fila y su archivo; `GutterImages.kt` trae el dibujo de Termux aparte y lo guarda. Un icono escrito en una dirección `data:` lo deja antes el anfitrión en un archivo temporal.
- **Las marcas de la barra de desplazamiento** (`overviewRulerColor`) van en el carril de `overviewRulerLane`, junto a las del editor.
- **No se ve:** `contentIconPath`, el borde y la opacidad de esos textos, ni los trucos de CSS que se cuelan en `textDecoration`, como ocultar el original.

### Páginas web

`createWebviewPanel` abre una pestaña con una página de la extensión, y una vista de la barra lateral también puede serlo (`extension_host/webviews.rs`, `WebviewPage.kt`). Es lo único que ValCode pinta con el WebView de Android; el resto de la interfaz es nativa.

- **La página se prepara como en VS Code:** los estilos de fábrica, los colores del tema en `--vscode-…`, las clases y atributos de `<body>`, y `acquireVsCodeApi` con `postMessage`, `getState` y `setState`. Si cambia el tema, cambia sin volver a cargarse.
- **Solo lee lo que se le da:** `asWebviewUri` da las direcciones de VS Code (`https://file+.vscode-resource.vscode-cdn.net/…`), y las contesta el núcleo con los archivos de `localResourceRoots`, siempre por el agente de Termux. No alcanza los de la app.
- **Sin `enableScripts` no ejecuta nada.** Con él, habla con ValCode con una contraseña distinta en cada carga, que no conoce lo que lleve dentro de otras webs.
- **No se va a otra dirección.** Los enlaces se abren en el navegador, y los `command:` corren si `enableCommandUris` lo permite, en los dos casos solo si alguien los pulsa. Dentro puede enseñar otras webs con `https`, o un servidor de Termux en `localhost`.
- **En la barra lateral** (`registerWebviewViewProvider`), la extensión la dibuja la primera vez que se ve, y cuenta con su título, descripción, insignia y `show`. La vista dice qué página lleva (`valcode/view`), y lo demás es igual que en una pestaña.
- **Escondida, se cierra,** y al volver recupera lo de `setState`. Con `retainContextWhenHidden` sigue viva. Con la app en segundo plano, ninguna trabaja.
- **La columna** `Beside` parte el editor; en una pantalla angosta se abre en el mismo panel.
- **Aún no:** buscar dentro (`enableFindWidget`), ni volver a abrirlas en la sesión siguiente (`registerWebviewPanelSerializer`).

### Vistas en árbol

`createTreeView` y `registerTreeDataProvider` (`exthost/src/views.js`, `extension_host/views.rs`, `SideViews.kt`). El sitio, el nombre y la bienvenida salen de `package.json`, así que se ven antes de que la extensión arranque; mostrar una vista la activa (`onView:`).

- **Dónde:** en un sitio propio de la barra de actividades, o en el explorador, el control de código fuente, la depuración y las pruebas. Las que en VS Code van al panel de abajo o a la segunda barra están también en la barra lateral.
- **Node lleva el árbol** y manda solo las filas que se ven, con lo desplegado aplicado. Pregunta a la extensión cuando la vista está a la vista, y junta los avisos de cambio que llegan seguidos. Las filas llevan un identificador; el elemento de la extensión nunca sale de Node.
- **Cada fila:** nombre con partes resaltadas, descripción, icono (de VS Code con su color, un archivo, o el del tema para un archivo o carpeta), casilla, color de Git si habla de un archivo, y su orden al pulsarla. El icono de las que no se despliegan se alinea con las flechas por la misma regla que en VS Code.
- **La vista:** título, descripción, mensaje, insignia, «Contraer todo», `reveal`, selección y los eventos de desplegar, plegar, marcar y mostrar.
- **Menús:** `view/title` y `view/item/context`, con el grupo `inline` como botones de la fila. En una pantalla táctil salen al elegirla.
- **Órdenes:** `workbench.view.extension.<sitio>`, `<vista>.focus` y `workbench.actions.treeView.<vista>.collapseAll`.
- **Aún no:** el texto de ayuda de las filas, elegir varias a la vez y arrastrar.

### CodeLens

`registerCodeLensProvider` funciona entero: la lista, `resolveCodeLens` al verse cada uno y `onDidChangeCodeLenses`. Con iconos (`$(check)`) en el título. Las órdenes `editor.action.showReferences`, `goToLocations` y `peekLocations` abren la lista de sitios de ValCode, las llame quien las llame.

### Pistas dentro del código

`registerInlayHintsProvider`, con `onDidChangeInlayHints`. Se enseña el texto, también si viene en partes; `resolveInlayHint`, `textEdits`, y el comando o el sitio de cada parte no se usan.

### Colores

De `registerColorProvider` se usa `provideDocumentColors`, que pone una muestra delante de cada color, y `provideColorPresentations`, que dice cómo se escribe el que se elige al tocarla. Las formas que además cambian otra parte del documento (`additionalTextEdits`) no se ofrecen.

### Lenguajes

`extensions.all` incluye una extensión `vscode.languages` con la configuración de cada lenguaje (`contributes.languages`), que en VS Code traen las suyas. Better Comments y otras la leen para saber cómo se comenta.

## 5. Lo que aún no

- Editores personalizados y cuadernos.
- Indicaciones incrustadas.
- Menús del control de código fuente y de los comentarios, y atajos con teclas de escribir.
- Depuradores, tareas y proveedores de control de código fuente.
- Las opciones `env`, `shellPath` y `shellArgs` de las terminales.
- Módulos nativos (`.node`) compilados para otro sistema.

Una extensión que usa algo de esto no se detiene: recibe un objeto que no hace nada, y su ficha dice qué parte no funciona.

## 6. Cómo se prueba

- `node --test exthost/test/*.test.js`: la API, sin la app.
- `cargo test -p uniffi-bridge --lib -- --include-ignored extension_host`: el núcleo, el agente y Node juntos.
- `ExtensionRuntimeTest`: lo que se enseña y se responde en pantalla.
- `views.test.js` y `views.rs`: el árbol, los sitios y las condiciones.
- `webviews.rs`: qué se le pone a una página y qué archivos puede pedir.
- Comprobado en un emulador, con Termux y Node.js 24, con Prettier, ESLint, Code Runner, Markdown All in One, Path Intellisense, REST Client, Bookmarks y VS Code Pets de Open VSX.
