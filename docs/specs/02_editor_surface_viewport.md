# Especificación Bloque B: `core-buffer`, Contrato UTF-8/UTF-16, `ViewportFrame` y `EditorSurfaceView` 144Hz

Esta especificación detalla el corazón del editor de ValCode: almacenamiento de texto en Rust, disciplina de codificación de caracteres, interfaz batched por `UniFFI`, renderizado Canvas sin asignaciones a 144Hz y arquitectura de entrada `Desktop`-first preparada para `Touch` futuro.

---

## 1. Internos de `core-buffer` (Rust)

- **Crate:** `rust/crates/core-buffer`
- **Estructura de texto:** `ropey::Rope` ($O(\log N)$ para inserciones, borrados y navegación por líneas, incluso en archivos de >100 MB o millones de líneas).
- **Metadatos por documento (`Document`):**
  - `id: DocumentId (u64)`
  - `rope: ropey::Rope`
  - `version: u64` (monotónico en cada edición; se sincroniza con LSP `version`)
  - `line_ending: LineEnding` (`Lf` o `Crlf`, detectado automáticamente al abrir y respetado al guardar)
  - `dirty: bool` (diferencia respecto a `saved_version`)
  - `selections: SelectionSet`
  - `composing: Option<ComposingRange>` (rango activo de composición IME)
  - `undo_tree: UndoTree`

### Reglas de `UndoTree` y Multi-Cursor
1. **Agrupación de Undo (`Coalescing`):**
   - Inserciones secuenciales de un solo grafema se fusionan en una misma transacción si ocurren dentro de **400 ms**, mantienen la misma cantidad de cursores y no cruzan límites de palabra (espacio, salto de línea o cambio de dirección).
   - Borrados consecutivos también se agrupan bajo la misma ventana temporal; acciones explícitas como pegar, formatear o aplicar un `WorkspaceEdit` de LSP crean nodos atómicos independientes.
2. **Invariante de `SelectionSet`:**
   - Contiene 1 o más cursores (`primary_index` + lista `ranges: Vec<Selection>`).
   - Siempre permanece **ordenado por offset ascendente y sin solapamientos**. Si dos cursores o selecciones se tocan tras un movimiento o edición (`Alt+Click`, `Ctrl+D`), se fusionan automáticamente en uno solo.
   - Cada cursor conserva `desired_visual_col: Option<u32>` para que al moverse verticalmente (`Up`/`Down`) atravesando líneas cortas vuelva a su columna original al regresar a una línea larga.

---

## 2. Contrato Estricto UTF-8 / UTF-16 / Grapheme Clusters (`encoding.rs`)

Para cumplir la regla `R-06`, **ningún módulo** convierte índices manualmente: toda traducción pasa por tipos fuertemente tipados en `core-buffer/src/encoding.rs`:

```rust
#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd)]
pub struct ByteOffset(pub usize);   // Offset absoluto UTF-8 en Rope (usado por Tree-sitter)

#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd)]
pub struct CharIdx(pub usize);      // Índice de scalar Unicode (char) en Rope

#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd)]
pub struct Utf16Col(pub u32);       // Columna en code units UTF-16 dentro de una línea (Android / LSP)

#[derive(Copy, Clone, Debug, Eq, PartialEq, Ord, PartialOrd)]
pub struct VisualCol(pub u32);      // Columna visual en pantalla (tabs expandidos, ancho CJK/emoji)
```

### Garantías de Conversión
1. **Movimientos de cursor (`Left`/`Right`/Backspace/Delete):** Operan por **Extended Grapheme Clusters** (`unicode-segmentation::UnicodeSegmentation`), nunca partiendo un emoji compuesto, un carácter NFD ni un surrogado UTF-16 por la mitad.
2. **Frontera Android y LSP (`Utf16Col`):**
   - `line_byte_to_utf16(line_idx, byte_in_line) -> Utf16Col` y `utf16_to_line_byte(line_idx, utf16_col) -> usize` usan las utilidades nativas $O(\log N)$ de `ropey` (`char_to_utf16_cu`, `utf16_cu_to_char`, `byte_to_char`, `char_to_byte`).
   - Los `StyledSpan`, posiciones de cursor, rangos de selección, `ComposingRange` y diagnósticos LSP que salen por `UniFFI` hacia `EditorSurfaceView` siempre se expresan en **`Utf16Col`**, coincidiendo 1:1 con el `String` UTF-16 de Kotlin y `Canvas.drawTextRun()`.
3. **Columna visual (`VisualCol`):** Expande tabuladores (`\t`) según `tab_size` (por defecto 4) y asigna ancho `2` a caracteres East Asian Wide (`unicode-width`) y emojis de presentación gráfica.
4. **Matriz Obligatoria de Pruebas Unitarias en `encoding.rs`:**
   - Español completo: `á, é, í, ó, ú, ü, ñ, Ñ, ¿, ¡` (composición NFC).
   - Acentos descompuestos NFD (`'e' + '\u{0301}'`): 3 bytes UTF-8, 2 `CharIdx`, 2 `Utf16Col`, **1 solo movimiento de cursor**.
   - Emoji de 4 bytes fuera del BMP (`🦀`): 4 bytes UTF-8, **2 code units UTF-16** (par subrogado), 1 cursor step.
   - Secuencia ZWJ compleja (`👨‍👩‍👧‍👦`): 25 bytes UTF-8, 11 `Utf16Col`, **1 solo grafema** para navegación/borrado.
   - Caracteres CJK (`日本語`): 3 bytes UTF-8, 1 `Utf16Col`, `VisualCol` de ancho 2.
   - Saltos `CRLF` (`\r\n`): el cursor nunca puede posicionarse entre `\r` y `\n`.
   - Casos límite de escala: archivo vacío (`0` bytes), línea minificada de `50,000` caracteres y archivo de `100,000` líneas.

---

## 3. Contrato UniFFI por Lotes (`ViewportFrame`)

Para cumplir `R-01` y `R-02`, Kotlin solicita **un único objeto `ViewportFrame` por redibujado**, enviando un `ViewportQuery` con el rango visible actual:

```rust
#[derive(uniffi::Record)]
pub struct ViewportQuery {
    pub doc_id: u64,
    pub first_row: u32,       // Filas de la pantalla; sin ajuste de línea, fila == línea
    pub visible_rows: u32,
    pub first_visual_col: u32,
    pub max_visual_cols: u32,
    pub wrap_cols: u32,       // Celdas por fila; 0 = sin ajuste de línea
    pub find: Option<FindQueryDto>, // Con «Buscar» abierto: qué resaltar y contar en este cuadro
    pub overview: Option<OverviewQuery>, // El borde derecho: marcas de la barra y minimapa
}

#[derive(uniffi::Record)]
pub struct FindQueryDto {
    pub text: String,
    pub case_sensitive: bool,
    pub whole_word: bool,
    pub regex: bool,
}

#[derive(uniffi::Record)]
pub struct FindStatusDto {
    pub current: u32,         // Coincidencia seleccionada, desde 1; 0 = ninguna
    pub total: u32,
    pub invalid: bool,        // La expresión regular no se entiende
}

#[derive(uniffi::Record)]
pub struct StyledSpan {
    pub start_col_utf16: u32,
    pub end_col_utf16: u32,
    pub fg_argb: u32,
    pub bg_argb: u32,      // 0 = transparente
    pub style_flags: u8,   // bit 0: bold, bit 1: italic, bit 2: underline, bit 3: strikethrough
}

#[derive(uniffi::Record)]
pub struct CellRect {         // Selecciones, búsqueda y paréntesis: un tramo de una fila
    pub row: u32,
    pub start_cell: u32,      // Celdas: tabuladores y caracteres anchos ya contados
    pub end_cell: u32,
}

#[derive(uniffi::Record)]
pub struct DiagnosticSpanDto {
    pub rect: CellRect,
    pub severity: u8,         // 1: Error, 2: Warning, 3: Info, 4: Hint
}

#[derive(uniffi::Record)]
pub struct RenderedLine {     // Una fila: la línea entera o uno de sus tramos
    pub row: u32,
    pub line_number: u32,     // 0-indexed en buffer; UI muestra line_number + 1
    pub is_continuation: bool, // La línea empezó en una fila anterior: sin número
    pub text: String,         // Solo esta fila (o slice acotado si es minificada > 4k chars)
    pub start_col_utf16: u32,
    pub text_cell: u32,       // Celda donde empieza `text`
    pub origin_cell: i32,     // Celda de la columna 0: desde ahí se cuentan los tabuladores
    pub has_complex_scripts: bool,
    pub spans: Vec<StyledSpan>,
    pub git_marker: u8,       // 0: none, 1: added, 2: modified, 3: deleted
    pub fold_state: u8,       // 0: none, 1: expanded, 2: collapsed
    pub fold_marker_cell: Option<u32>, // Celda del «⋯» de las líneas plegadas que siguen a esta fila
    pub has_breakpoint: bool,
    pub indent_guides_cols: Vec<u16>,
}

#[derive(uniffi::Record)]
pub struct CursorVisual {
    pub row: u32,
    pub cell: u32,
}

#[derive(uniffi::Record)]
pub struct StickyLine {
    pub line_number: u32,
    pub text: String,
    pub spans: Vec<StyledSpan>,
}

#[derive(uniffi::Record)]
pub struct OverviewDto {
    pub marks_id: u64,                        // Cambia con cualquier cosa que cambie las marcas
    pub marks: Option<Vec<OverviewMarkDto>>,  // `None` si quien pregunta ya tiene las de ese número
    pub minimap_first_row: u32,
    pub minimap: Vec<u8>,                     // Las filas en un solo bloque: ver 4.6
    pub is_minimap_stale: bool,
}

#[derive(uniffi::Record)]
pub struct ViewportFrame {
    pub doc_version: u64,
    pub total_lines: u32,
    pub total_rows: u32,
    pub max_line_cols: u32,
    pub primary_row: u32,
    pub primary_cell: u32,
    pub lines: Vec<RenderedLine>,
    pub cursors: Vec<CursorVisual>,
    pub selections: Vec<CellRect>,
    pub primary_selection: Option<SelectionEnds>, // Extremos, para las gotas táctiles
    pub highlights: Vec<DecorationDto>,       // Búsqueda y apariciones, con sus colores. Ver 4.7
    pub needs_occurrences: bool,              // Faltan las del nombre bajo el cursor
    pub needs_inlay_hints: bool,              // Faltan pistas en lo que se ve. Ver 4.8
    pub needs_colors: bool,                   // Hay que buscar otra vez los colores del texto
    pub find_status: FindStatusDto,
    pub matching_brackets: Vec<CellRect>,
    pub diagnostics: Vec<DiagnosticSpanDto>,
    pub sticky_lines: Vec<StickyLine>,
    pub overview: Option<OverviewDto>,
    pub lenses: Vec<LensRowDto>, // Filas añadidas encima de una línea, con lo que se puede hacer ahí
}
```

Rust decide en qué fila y celda cae cada cosa; Kotlin solo multiplica por el alto de fila y el ancho de celda. Para el camino inverso (tocar, arrastrar, saltar a una línea) están `text_position_at(row, cell)` y `row_of_position(line, col)`, que se llaman por gesto y nunca dentro de un frame ya calculado.

### Presupuesto de Latencia
- Sobre un archivo de **100,000 líneas**, `get_viewport_frame()` consulta únicamente ~45–65 líneas visibles en `ropey::Rope` + árbol `tree-sitter` (usando `QueryCursor::set_byte_range`) y completa en **< 2.0 ms** en un solo núcleo ARM64.
- Para líneas extremadamente largas (archivos JS/JSON minificados de 50k caracteres en 1 línea), Rust recorta el `text` y `spans` al rango horizontal `[first_visual_col - margin .. first_visual_col + max_visual_cols + margin]`, evitando pasar megabytes por FFI al dibujar una sola línea.

---

## 4. Pipeline de Renderizado 144Hz en `EditorSurfaceView.kt`

`EditorSurfaceView` hereda de `android.view.View` alojada dentro de Jetpack Compose mediante `AndroidView`, con aceleración por hardware obligatoria.

### 4.1 Orden Exacto de Capas (`Z-Order` en `onDraw`)
1. **Capa 1 — Fondo y línea activa:** Fondo `editor.background` + rectángulo de resaltado de la línea de cada cursor (`editor.lineHighlightBackground`).
2. **Capa 2 — Selecciones:** Rectángulos `CellRect` (`editor.selectionBackground`).
3. **Capa 3 — Guías de indentación (`Indent Guides`) y recuadros:** Líneas verticales de `1px` en `indent_guides_cols` (`editorIndentGuide.background` / `activeBackground`). Encima, los `highlights` del editor (ver 4.7) y después las `decorations` de las extensiones: los dos son `DecorationDto`, un fondo y un borde ya resueltos en Rust.
4. **Capa 4 — Texto estilizado:** Dibujo por runs usando `Canvas.drawTextRun()` (o `drawText(text, start, end, x, y, textPaint)`) iterando `StyledSpan` pre-resueltos en ARGB, sin crear objetos `String` temporales por span.
5. **Capa 5 — Paréntesis emparejados y subrayados LSP (`DiagnosticSpanDto`):** Ondas senoidales pre-calculadas en un `Path` reutilizable de 1 periodo repetido con traslación (cero asignaciones por frame).
6. **Capa 6 — Cursores:** Barras verticales de `2dp` (`editorCursor.foreground`) en fase con el estado de parpadeo.
7. **Capa 7 — Sticky Scroll Overlay (opcional):** Encabezados de clase/función fijados arriba con sombra sutil (`editorStickyScroll.background`).
8. **Capa 8 — Gutter izquierdo (fijo respecto al scroll horizontal):** Fondo del gutter, números de línea alineados a la derecha, barras verticales de Git (`3dp`), chevrons de *Code Folding* y puntos rojos de breakpoints.
9. **Capa 9 — Borde derecho (`ScrollStrip.kt`):** El minimapa, si está activado y la vista pasa de `480dp`, y las barras de desplazamiento, la vertical con sus marcas. Ver 4.6.

### 4.2 Estrategia Cero-Asignación y Caché de Métricas
- **Pre-alocación:** `textPaint`, `gutterPaint`, `bgPaint`, `cursorPaint`, `squigglePath` y `tmpRect` son propiedades mutables del `View` inicializadas una sola vez.
- **Métricas O(1) para fuente monoespaciada:** Al cargar `JetBrainsMono` con un `fontSize`, se mide el ancho exacto `charAdvancePx` una sola vez; el ancho de caracteres ASCII se calcula por simple multiplicación (`col * charAdvancePx`), reservando `Paint.measureText()` únicamente si la línea contiene emojis, CJK o scripts complejos (detectado con un flag `has_complex_scripts` en `RenderedLine`).

### 4.3 Máquina de Estados Guiada por Eventos (0% GPU/CPU en Reposo)
- **No existe ningún `Choreographer.postFrameCallback` continuo.**
- `EditorSurfaceView` permanece completamente dormido (`0%` uso de GPU y CPU) mientras no haya interacción.
- Únicas fuentes que disparan `invalidate()`:
  1. Mutación del documento o movimiento de cursor/selección.
  2. Scroll físico o animación de inercia `OverScroller` (el callback se auto-detiene en el instante en que `scroller.computeScrollOffset()` devuelve `false`).
  3. Llegada de un evento asíncrono (diagnósticos LSP, git status, recarga de archivo).
  4. Parpadeo del cursor (`530 ms` on/off): **solo activo** cuando `hasWindowFocus && isFocused && !isPowerSaveMode && activeSelectionsAreEmpty`. En `onWindowFocusChanged(false)` o `onStop()`, el timer se cancela al instante.

### 4.4 Filas Añadidas (`lenses`)
- Una fila de más encima de una línea, sin número ni texto del documento, con opciones que se tocan. Las usan los conflictos de Git y el CodeLens; si coinciden en una línea, comparten fila.
- `WrapMap::set_headed` dice qué líneas la llevan, así que **fila y línea pueden no coincidir aunque no haya ajuste de línea**: hay que pasar siempre por `row_of_line` y `line_at_row`. El cursor no se para en ellas; un toque fuera de una opción va a la línea de debajo.
- Las comparaciones no las llevan (`keep_only_text_rows`): sus dos lados tienen que ir a la par.
- **CodeLens** (`uniffi-bridge/src/code_lens.rs`): el frame solo dice que falta algo (`needs_code_lenses`). La vista espera a que el texto descanse 250 ms y lo pide fuera de su hilo con `fetch_code_lenses`: la lista entera si el texto cambió, y el contenido (`codeLens/resolve`) solo de lo que está a la vista y sus alrededores. `show_code_lenses`, en el hilo de la interfaz, descarta lo que llegó para un texto que ya no es el de ahora.
- Las líneas con CodeLens son marcas del documento (`core-buffer/src/marks.rs`) que se mueven con cada edición: no hay que esperar al servidor para que sigan en su sitio, ni pierden lo que decían mientras contesta.
- Si las filas entran con la vista desplazada, la línea de arriba se queda donde estaba.
- Si las opciones no caben a lo ancho, se usan sus nombres cortos (`short_title`).

### 4.5 Soft Wrap Opcional (`editor.wordWrap`)
- `"off"` (por defecto para máxima velocidad en archivos enormes): mapeo 1:1 `line_number == visual_row`.
- `"on"`: `core-buffer` (`wrap.rs`) guarda cuántas filas ocupa cada línea para un ancho dado. Se recorre el texto una sola vez por ancho; cada edición recalcula solo las líneas que toca. Los puntos donde se parte se calculan solo para las líneas visibles.
- Se parte entre palabras; las filas que continúan conservan la sangría, y un espacio que no entra cuelga al final de la fila.
- Las flechas arriba y abajo van por filas de la pantalla. `Inicio` y `Fin` siguen yendo a los extremos de la línea completa.
- Al cambiar el ancho (girar, dividir, zoom, activar el ajuste) se mantiene arriba el mismo texto.
- Coste medido (x86_64, release): repartir 100,000 líneas (10 MB) lleva 0.1–0.3 s la primera vez; después el frame cuesta lo mismo que sin ajuste (~0.1 ms) y cada tecla añade ~0.07 ms. En una única línea de 1 MB, cada tecla cuesta ~15 ms.

### 4.6 Barra de Desplazamiento y Minimapa
- **Marcas** (`uniffi-bridge/src/overview.rs`): tres carriles, como en VS Code. A la izquierda, Git; en el centro, los conflictos, lo que se busca, las apariciones y los paréntesis; a la derecha, errores y avisos; los cursores ocupan el ancho entero. Las extensiones eligen el suyo. Rust las coloca en píxeles, junta las que se tocan y les da un alto mínimo.
- Resumen el documento entero, así que **solo se cuentan y se mandan cuando cambian**: la vista dice qué `marks_id` tiene.
- **Minimapa** (`uniffi-bridge/src/minimap.rs`): por cada fila, tramos de columnas seguidas del mismo color. Van en un bloque de bytes, no en registros de UniFFI: son cientos de filas por fotograma. El formato está en `Minimap::rows`, y lo lee `CoreMinimap`.
- Sus colores se guardan por el contenido de la fila, así que solo se analiza lo nuevo, con un tope por fotograma. Un cambio puede alterar el color de otras filas (abrir un comentario): esas se ponen al día cuando se deja de escribir (`is_minimap_stale`), no con cada tecla.
- Si el documento no cabe, el minimapa se desplaza a la vez que el texto y llega al final con él.
- Coste medido (x86_64, optimizado, 200 filas): 0.17 ms por fotograma, y 0.8 ms mientras hay filas nuevas.
- **Barra de abajo** (`BottomBar.kt`): solo si alguna línea no cabe y no hay ajuste de línea. No ocupa sitio: sale encima del texto, a lo ancho del código.
- **Los controles aparecen al desplazar** o con el ratón en el editor (el del minimapa, solo con el ratón en él), y se desvanecen. Con el ratón se puede pulsar en cualquier sitio; con el dedo, solo se agarra una barra por su control y mientras se ve, porque al borde también se desliza para leer. Nada de esto mueve el cursor ni abre el teclado.

### 4.7 Lo que se Resalta en el Texto
- Lo calcula `uniffi-bridge/src/occurrences.rs` y llega en `highlights`, en el orden en que se pinta: las apariciones del nombre bajo el cursor, las del texto elegido y lo que busca «Buscar».
- **Texto elegido** (`editor.selectionHighlight`): es inmediato. Se busca en todo el documento sin distinguir mayúsculas, si cabe en una línea y no son solo espacios. No se repite si «Buscar» ya enseña lo mismo.
- **Nombre bajo el cursor** (`editor.occurrencesHighlight`): sigue el camino del CodeLens. El frame dice que falta (`needs_occurrences`), la vista espera 250 ms de reposo y lo pide fuera de su hilo con `fetch_occurrences` (`textDocument/documentHighlight`), y `show_occurrences` lo enseña si el texto no cambió. Un servidor que contesta una lista vacía manda: solo si no sabe contestar vale la misma palabra.
- Ir de una aparición a otra no vuelve a preguntar. Mientras se escribe no se pregunta ni se resalta nada: hay que mover el cursor.

### 4.8 Texto que no es del Documento (`Injected`)
- Las pistas de tipos y parámetros, y lo que las extensiones escriben con `before` y `after`, van dentro de la línea. El documento solo sabe quién pone cada uno, delante de qué byte va y cuántas celdas ocupa (`core-buffer/src/injected.rs`), y los mueve con cada edición: el que habla de una palabra se corre si a la palabra le crecen letras.
- **El reparto en filas las cuenta** (`wrap.rs`): empujan a lo de detrás, un tabulador se para después de ellas y cada una va en la fila de lo que tiene detrás. Todo pasa por `cell_at_byte`, `cell_of_text`, `position_of` y `line_col_at`; esta última devuelve columnas del documento, así que tocar una pista lleva al sitio donde está.
- **A qué lado:** en un mismo byte, el cursor y el final de una selección quedan delante de la pista (`cell_at_byte`), y el principio de lo que se marca, detrás (`cell_of_text`).
- `uniffi-bridge/src/inside_text.rs` los mete en `RenderedLine.text` con su color y su fondo (`StyledSpan.bg_argb`). La vista dibuja la fila sin saber qué es de quién; solo distingue las muestras de color (`STYLE_SWATCH`), que son un cuadro o un círculo.
- **Las pistas** (`inlay_hints.rs`) se piden como el CodeLens (`needs_inlay_hints`, `fetch_inlay_hints`, `show_inlay_hints`), con 60 líneas de margen; al desplazar, solo si se sale de lo ya pedido. Como en VS Code, una línea lleva 43 letras de pistas como mucho. Las líneas de más de 4 KB no llevan ninguna.
- **Las muestras de color** (`color_samples.rs`) siguen el mismo camino (`needs_colors`, `fetch_colors`, `show_colors`), con el documento entero. `editor.defaultColorDecorators` dice cuándo busca ValCode los colores por su cuenta: por defecto, solo si no los dan ni el servidor ni una extensión.
- **El selector de color** se abre con `color_at(fila, celda)`. Al soltar, `color_forms` pregunta a quien encontró el color cómo se escribe el nuevo (fuera del hilo de la interfaz) y `write_color` lo escribe en un solo paso de deshacer, si lo que había sigue ahí.

---

## 5. Arquitectura de Entrada (`InputMode::Desktop` Primero + Hooks `Touch`)

El teclado, la rueda y el puntero van siempre a `DesktopInputStrategy`. Los toques, a la estrategia que diga **con qué se toca** (`Pointer`), no el modo: en una tablet con teclado se usan el ratón y el dedo a la vez.

| Con qué | Estrategia |
|---|---|
| Ratón o clic de un panel táctil | `DesktopInputStrategy`: pulsar pone el cursor y arrastrar selecciona |
| Dedo o lápiz | `TouchInputStrategy`: arrastrar desplaza y mantener pulsado abre el menú |
| Dos dedos en un panel táctil (Android 14 o más nuevo) | `TouchInputStrategy`: Android los manda como un dedo que se desliza o pellizca |

`InputMode` decide solo lo que se ve: el tamaño de los botones y la barra de símbolos.

```kotlin
enum class InputMode { DESKTOP, TOUCH, AUTO }

interface EditorInputStrategy {
    fun onTouchEvent(event: MotionEvent): Boolean
}
```

### 5.1 `DesktopInputStrategy` (Objetivo Principal — Fase 1)
1. **Pipeline de Teclado Físico y Acordes VS Code:**
   - Intercepta primero eventos con `Ctrl`, `Alt` o `Meta` en `KeybindingEngine` antes de llegar al IME.
   - Soporta **acordes de dos pasos** estilo VS Code (ej. `Ctrl+K` seguido de `Ctrl+S` o `Ctrl+C`, con timeout de `1500 ms` mostrando `"Ctrl+K fue presionado. Esperando la segunda tecla..."` en la Status Bar).
   - **Teclas muertas en español (`´`, `` ` ``, `^`, `¨`):** Acumula el estado dead-char mediante `KeyCharacterMap.getDeadChar(deadChar, keyCode)` para producir `á, é, í, ó, ú, ü` nativamente con teclado físico español/latinoamericano.
2. **Pipeline de Ratón y Trackpad (`SOURCE_MOUSE` / `SOURCE_TOUCHPAD`):**
   - **Punteros nativos:** `PointerIcon.TYPE_TEXT` sobre el área de código, `TYPE_ARROW` sobre el margen, el minimapa y la barra, y `TYPE_HAND` sobre enlaces/diagnósticos clicables.
   - **Hover LSP:** `ACTION_HOVER_MOVE` reinicia un debounce de `300 ms`; al dispararse consulta `hover` en esa posición (`line`, `utf16_col`) sin mover el cursor principal.
   - **Rueda de desplazamiento:** Scroll vertical suave (`vscroll`), `Shift + Rueda` para scroll horizontal (`hscroll`) y `Ctrl + Rueda` para zoom de fuente (`editor.fontSize`).
   - **Clics y selección:**
     - `Left Click`: posiciona cursor principal (colapsa multi-cursor).
     - `Shift + Click`: extiende selección desde el ancla.
     - `Alt + Click`: añade/elimina cursor adicional en esa posición.
     - `Double Click`: selecciona palabra completa (`word_separators` de VS Code).
     - `Triple Click`: selecciona línea completa incluyendo salto de línea.
     - `Right Click` (`BUTTON_SECONDARY`): abre el menú contextual estilo VS Code (Ir a definición, Cortar, Copiar, Pegar, Command Palette).

### 5.2 `ValCodeInputConnection` (Puente Mínimo con Android IME)
- Extiende `BaseInputConnection(view, true)` sin almacenar copia del texto en la JVM:
  - `commitText(text, newCursorPosition)` → envía `EditorAction::CommitText { text }` a Rust (reemplaza `ComposingRange` si existe).
  - `setComposingText(text, newCursorPosition)` → actualiza `ComposingRange` dentro de `core-buffer` (subrayado de composición dibujado en Capa 5).
  - `finishComposingText()` → consolida el rango de composición en Rust.
  - `deleteSurroundingText(beforeLength, afterLength)` → traduce los `beforeLength`/`afterLength` en `Utf16Col` a borrado seguro por grafemas en Rust.
  - `getTextBeforeCursor(n, flags)` / `getTextAfterCursor(n, flags)` → consulta únicamente un slice acotado de máximo `n` caracteres (ej. `<= 256` code units UTF-16) directamente al `Document` en Rust.

### 5.3 `TouchInputStrategy`
- Un toque pone el cursor al levantar el dedo; dos eligen la palabra y tres la línea. El teclado en pantalla espera a que no llegue un segundo toque: al salir puede mover el texto.
- Tocar para frenar el texto no mueve el cursor.
- Las gotas de la selección y las flechas de plegar salen si lo último que tocó el editor fue un dedo.
- `"valcode.inputMode"` en `settings.json` elige `"desktop"`, `"touch"` o `"auto"`, que mira si hay un teclado físico.
