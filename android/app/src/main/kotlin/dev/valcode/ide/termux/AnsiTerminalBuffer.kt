package dev.valcode.ide.termux

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

data class TerminalSpan(
    val text: String,
    val fgArgb: Int,
    val bgArgb: Int,
    val bold: Boolean,
    val underline: Boolean,
    val italic: Boolean = false,
    val dim: Boolean = false,
    val strikethrough: Boolean = false,
    /** Columnas que ocupa en pantalla. */
    val columns: Int = text.length,
    /**
     * `true` si el tramo es una sola celda especial (emoji, ideograma, icono fuera del BMP o letra
     * con marcas combinantes): se dibuja entera y ocupa exactamente [columns] columnas. En un tramo
     * normal cada `Char` de `text` es una columna.
     */
    val isCluster: Boolean = false,
)

data class TerminalLineSnapshot(
    val rowIndex: Int,
    val spans: List<TerminalSpan>,
)

data class TerminalSnapshot(
    val lines: List<TerminalLineSnapshot>,
    val cursorRow: Int,
    val cursorCol: Int,
    val windowTitle: String,
    val cols: Int,
    val rows: Int,
    val revision: Long,
    val cursorVisible: Boolean = true,
    val isAlternateScreen: Boolean = false,
    /** DECCKM (`CSI ?1h`): las flechas deben enviarse como `ESC O A` (vim, less, htop…). */
    val applicationCursorKeys: Boolean = false,
    /** `CSI ?2004h`: el pegado debe ir entre `ESC[200~` y `ESC[201~`. */
    val bracketedPaste: Boolean = false,
)

/**
 * Buffer de pantalla VT100/ANSI de estado acotado (scrollback + rejilla SGR truecolor/256-color)
 * con decodificación UTF-8 incremental entre fragmentos PTY arbitrarios.
 */
class AnsiTerminalBuffer(
    initialCols: Int = 100,
    initialRows: Int = 28,
    private val defaultFgArgb: Int = DEFAULT_FG,
    private val defaultBgArgb: Int = DEFAULT_BG,
    private val maxScrollback: Int = 2000,
) {
    /**
     * Una celda de la rejilla. `cp` es el code point completo (un emoji no cabe en un `Char`),
     * `extra` guarda las marcas combinantes que se le pegan (é = e + U+0301, ❤️ = ❤ + U+FE0F) y
     * `width` vale 2 en la primera celda de un carácter ancho y 0 en la celda que le sigue.
     */
    private data class Cell(
        var cp: Int = ' '.code,
        var extra: String? = null,
        var width: Int = 1,
        var fgArgb: Int = DEFAULT_FG,
        var bgArgb: Int = DEFAULT_BG,
        var bold: Boolean = false,
        var underline: Boolean = false,
        var italic: Boolean = false,
        var dim: Boolean = false,
        var strikethrough: Boolean = false,
    )

    private enum class ParseState {
        GROUND,
        ESC,
        ESC_INTERMEDIATE,
        CSI,
        OSC,
        OSC_ESC,
        DCS,
        DCS_ESC,
    }

    private var cols = initialCols.coerceIn(10, 400)
    private var rows = initialRows.coerceIn(4, 200)
    private var grid = MutableList(rows) { blankRow(cols) }
    private val scrollback = ArrayDeque<Array<Cell>>()

    /**
     * Instantánea ya comprimida de cada línea del historial. Una línea que sale de la pantalla
     * no vuelve a cambiar, así que se comprime una sola vez al entrar al historial en lugar de
     * recomprimir las 2.000 líneas en cada actualización.
     */
    private val scrollbackLines = ArrayDeque<TerminalLineSnapshot>()

    /**
     * Líneas descartadas del principio del historial. Hace que `rowIndex` sea absoluto y estable
     * (una línea conserva su índice al desplazarse), lo que evita recomponer filas sin cambios.
     */
    private var droppedLines = 0

    private var cursorRow = 0
    private var cursorCol = 0
    private var pendingWrap = false
    private var cursorVisible = true

    /** Región de desplazamiento DECSTBM (filas inclusivas); por defecto, toda la pantalla. */
    private var scrollTop = 0
    private var scrollBottom = rows - 1
    private var applicationCursorKeys = false
    private var bracketedPaste = false

    /**
     * Respuestas que el programa espera por su stdin (posición del cursor, identificación de
     * terminal). Se invoca dentro de [feedBytes]: debe ser rápida y no bloquear.
     */
    @Volatile
    var onResponse: ((ByteArray) -> Unit)? = null
    private var savedCursorRow = 0
    private var savedCursorCol = 0
    private var savedPendingWrap = false

    private var inAltScreen = false
    private var savedPrimaryGrid: MutableList<Array<Cell>>? = null
    private var savedPrimaryCursorRow = 0
    private var savedPrimaryCursorCol = 0
    private var savedPrimaryPendingWrap = false

    private var currentFg = defaultFgArgb
    private var currentBg = defaultBgArgb
    private var currentBold = false
    private var currentDim = false
    private var currentItalic = false
    private var currentUnderline = false
    private var currentStrikethrough = false
    private var currentInverse = false
    private var windowTitle = "bash"
    private var revision = 1L

    private var parseState = ParseState.GROUND
    private val escapeBuf = StringBuilder()
    private val utf8Decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val utf8Pending = ByteArrayOutputStream(8)

    private fun blankCell() = Cell(fgArgb = defaultFgArgb, bgArgb = defaultBgArgb)

    private fun blankRow(width: Int = cols) = Array(width) { blankCell() }

    private fun pushScrollback(row: Array<Cell>) {
        val absIndex = droppedLines + scrollback.size
        scrollback.addLast(row)
        scrollbackLines.addLast(TerminalLineSnapshot(absIndex, compressRow(row)))
        while (scrollback.size > maxScrollback) {
            scrollback.removeFirst()
            scrollbackLines.removeFirst()
            droppedLines++
        }
    }

    private fun clearScrollback() {
        droppedLines += scrollback.size
        scrollback.clear()
        scrollbackLines.clear()
    }

    private fun isBlankRow(cells: Array<Cell>): Boolean = cells.all {
        it.isBlankGlyph() && it.bgArgb == defaultBgArgb && !it.underline && !it.strikethrough
    }

    private fun Cell.isBlankGlyph(): Boolean = cp == ' '.code && width == 1 && extra == null

    /** Texto visible de una fila; las celdas de continuación de un carácter ancho no aportan nada. */
    private fun rowText(row: Array<Cell>): String {
        val sb = StringBuilder(row.size)
        for (cell in row) {
            if (cell.width == 0) continue
            sb.appendCodePoint(cell.cp)
            cell.extra?.let { sb.append(it) }
        }
        return sb.toString()
    }

    @Synchronized
    fun resize(newCols: Int, newRows: Int) {
        val targetCols = newCols.coerceIn(10, 400)
        val targetRows = newRows.coerceIn(4, 200)
        if (targetCols == cols && targetRows == rows) return

        if (!inAltScreen && targetRows < rows && cursorRow >= targetRows) {
            val overflow = (cursorRow - (targetRows - 1)).coerceIn(0, grid.size - targetRows)
            repeat(overflow) {
                pushScrollback(grid.removeAt(0))
            }
            cursorRow = (cursorRow - overflow).coerceIn(0, targetRows - 1)
        }

        val resized = MutableList(targetRows) { r ->
            if (r < grid.size) {
                val oldRow = grid[r]
                Array(targetCols) { c ->
                    if (c < oldRow.size) oldRow[c].copy() else blankCell()
                }
            } else {
                blankRow(targetCols)
            }
        }
        grid = resized
        cols = targetCols
        rows = targetRows
        resetScrollRegion()
        cursorRow = cursorRow.coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
        pendingWrap = false
        revision++
    }

    @Synchronized
    fun clear() {
        clearScrollback()
        resetScrollRegion()
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                grid[r][c] = blankCell()
            }
        }
        cursorRow = 0
        cursorCol = 0
        pendingWrap = false
        revision++
    }

    @Synchronized
    fun feedBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        utf8Pending.write(bytes)
        val raw = utf8Pending.toByteArray()
        val inBuf = ByteBuffer.wrap(raw)
        val outBuf = CharBuffer.allocate(raw.size.coerceAtLeast(16) * 2)
        utf8Decoder.decode(inBuf, outBuf, false)
        outBuf.flip()

        utf8Pending.reset()
        if (inBuf.hasRemaining()) {
            val rem = ByteArray(inBuf.remaining())
            inBuf.get(rem)
            utf8Pending.write(rem)
        }

        while (outBuf.hasRemaining()) {
            val ch = outBuf.get()
            // El decodificador nunca parte un par sustituto entre fragmentos (decodifica secuencias
            // UTF-8 completas), así que basta con mirar el siguiente `Char`.
            if (Character.isHighSurrogate(ch) && outBuf.hasRemaining() &&
                Character.isLowSurrogate(outBuf.get(outBuf.position()))
            ) {
                val low = outBuf.get()
                if (parseState == ParseState.GROUND) {
                    printCodePoint(Character.toCodePoint(ch, low))
                } else {
                    processChar(ch)
                    processChar(low)
                }
            } else {
                processChar(ch)
            }
        }
        revision++
    }

    @Synchronized
    fun feedText(text: String) {
        feedBytes(text.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun snapshot(): TerminalSnapshot {
        if (inAltScreen) {
            val lines = ArrayList<TerminalLineSnapshot>(grid.size)
            grid.forEachIndexed { idx, rowCells ->
                lines.add(TerminalLineSnapshot(idx, compressRow(rowCells)))
            }
            return TerminalSnapshot(
                lines = lines,
                cursorRow = cursorRow,
                cursorCol = cursorCol,
                windowTitle = windowTitle,
                cols = cols,
                rows = rows,
                revision = revision,
                cursorVisible = cursorVisible,
                isAlternateScreen = true,
                applicationCursorKeys = applicationCursorKeys,
                bracketedPaste = bracketedPaste,
            )
        }

        var lastNonEmptyRow = -1
        for (r in grid.indices.reversed()) {
            if (!isBlankRow(grid[r])) {
                lastNonEmptyRow = r
                break
            }
        }
        val lastGridRow = maxOf(cursorRow, lastNonEmptyRow).coerceIn(0, grid.lastIndex)
        val gridBase = droppedLines + scrollback.size
        val lines = ArrayList<TerminalLineSnapshot>(scrollbackLines.size + lastGridRow + 1)
        lines.addAll(scrollbackLines)
        for (idx in 0..lastGridRow) {
            lines.add(TerminalLineSnapshot(gridBase + idx, compressRow(grid[idx])))
        }
        return TerminalSnapshot(
            lines = lines,
            cursorRow = gridBase + cursorRow,
            cursorCol = cursorCol,
            windowTitle = windowTitle,
            cols = cols,
            rows = rows,
            revision = revision,
            cursorVisible = cursorVisible,
            isAlternateScreen = false,
            applicationCursorKeys = applicationCursorKeys,
            bracketedPaste = bracketedPaste,
        )
    }

    @Synchronized
    fun plainText(): String {
        val all = ArrayList<String>(scrollback.size + grid.size)
        if (!inAltScreen) {
            for (row in scrollback) {
                all.add(rowText(row).trimEnd())
            }
        }
        for (row in grid) {
            all.add(rowText(row).trimEnd())
        }
        while (all.size > 1 && all.last().isEmpty()) {
            all.removeAt(all.lastIndex)
        }
        return all.joinToString("\n")
    }

    private fun compressRow(cells: Array<Cell>): List<TerminalSpan> {
        var lastNonSpace = -1
        for (i in cells.indices.reversed()) {
            val c = cells[i]
            if (!c.isBlankGlyph() || c.bgArgb != defaultBgArgb || c.underline || c.strikethrough) {
                lastNonSpace = i
                break
            }
        }
        if (lastNonSpace < 0) return emptyList()

        val spans = ArrayList<TerminalSpan>()
        val sb = StringBuilder()
        var curFg = cells[0].fgArgb
        var curBg = cells[0].bgArgb
        var curBold = cells[0].bold
        var curUnder = cells[0].underline
        var curItalic = cells[0].italic
        var curDim = cells[0].dim
        var curStrike = cells[0].strikethrough

        fun flush() {
            if (sb.isEmpty()) return
            spans.add(
                TerminalSpan(
                    text = sb.toString(),
                    fgArgb = curFg,
                    bgArgb = curBg,
                    bold = curBold,
                    underline = curUnder,
                    italic = curItalic,
                    dim = curDim,
                    strikethrough = curStrike,
                ),
            )
            sb.clear()
        }

        var i = 0
        while (i <= lastNonSpace) {
            val c = cells[i]
            if (sb.isNotEmpty() &&
                (c.fgArgb != curFg ||
                    c.bgArgb != curBg ||
                    c.bold != curBold ||
                    c.underline != curUnder ||
                    c.italic != curItalic ||
                    c.dim != curDim ||
                    c.strikethrough != curStrike)
            ) {
                flush()
            }
            curFg = c.fgArgb
            curBg = c.bgArgb
            curBold = c.bold
            curUnder = c.underline
            curItalic = c.italic
            curDim = c.dim
            curStrike = c.strikethrough

            // Carácter ancho completo (su continuación está en la celda siguiente).
            val wide = c.width == 2 && i + 1 < cells.size && cells[i + 1].width == 0
            val simple = !wide && c.width == 1 && c.extra == null && c.cp <= 0xFFFF
            when {
                // Continuación huérfana (se borró o sobrescribió la mitad izquierda): un espacio.
                c.width == 0 -> sb.append(' ')
                simple -> sb.append(c.cp.toChar())
                else -> {
                    flush()
                    val glyph = StringBuilder(4).appendCodePoint(c.cp)
                    c.extra?.let { glyph.append(it) }
                    spans.add(
                        TerminalSpan(
                            text = glyph.toString(),
                            fgArgb = c.fgArgb,
                            bgArgb = c.bgArgb,
                            bold = c.bold,
                            underline = c.underline,
                            italic = c.italic,
                            dim = c.dim,
                            strikethrough = c.strikethrough,
                            columns = if (wide) 2 else 1,
                            isCluster = true,
                        ),
                    )
                    if (wide) i++
                }
            }
            i++
        }
        flush()
        return spans
    }

    private fun processChar(ch: Char) {
        when (parseState) {
            ParseState.GROUND -> handleGroundChar(ch)
            ParseState.ESC -> handleEscChar(ch)
            ParseState.ESC_INTERMEDIATE -> {
                if (ch.code !in 0x20..0x2f) {
                    parseState = ParseState.GROUND
                }
            }
            ParseState.CSI -> {
                if (ch.code in 0x40..0x7e) {
                    applyCsi(escapeBuf.toString(), ch)
                    escapeBuf.clear()
                    parseState = ParseState.GROUND
                } else if (ch == '\u001b') {
                    escapeBuf.clear()
                    parseState = ParseState.ESC
                } else {
                    if (escapeBuf.length < 128) escapeBuf.append(ch)
                }
            }
            ParseState.OSC -> when (ch) {
                '\u0007' -> {
                    applyOsc(escapeBuf.toString())
                    escapeBuf.clear()
                    parseState = ParseState.GROUND
                }
                '\u001b' -> parseState = ParseState.OSC_ESC
                else -> if (escapeBuf.length < 256) escapeBuf.append(ch)
            }
            ParseState.OSC_ESC -> {
                if (ch == '\\') {
                    applyOsc(escapeBuf.toString())
                }
                escapeBuf.clear()
                parseState = ParseState.GROUND
            }
            ParseState.DCS -> when (ch) {
                '\u0007' -> parseState = ParseState.GROUND
                '\u001b' -> parseState = ParseState.DCS_ESC
                else -> Unit
            }
            ParseState.DCS_ESC -> {
                parseState = when (ch) {
                    '\\' -> ParseState.GROUND
                    '\u001b' -> ParseState.DCS_ESC
                    else -> ParseState.DCS
                }
            }
        }
    }

    private fun handleEscChar(ch: Char) {
        when (ch) {
            '[' -> {
                escapeBuf.clear()
                parseState = ParseState.CSI
            }
            ']' -> {
                escapeBuf.clear()
                parseState = ParseState.OSC
            }
            'P' -> {
                escapeBuf.clear()
                parseState = ParseState.DCS
            }
            '(', ')', '*', '+', '#', '%', ' ' -> {
                parseState = ParseState.ESC_INTERMEDIATE
            }
            'c' -> {
                clear()
                resetSgr()
                applicationCursorKeys = false
                bracketedPaste = false
                cursorVisible = true
                parseState = ParseState.GROUND
            }
            '7' -> {
                savedCursorRow = cursorRow
                savedCursorCol = cursorCol
                savedPendingWrap = pendingWrap
                parseState = ParseState.GROUND
            }
            '8' -> {
                cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                cursorCol = savedCursorCol.coerceIn(0, cols - 1)
                pendingWrap = savedPendingWrap
                parseState = ParseState.GROUND
            }
            'M' -> {
                reverseIndex()
                pendingWrap = false
                parseState = ParseState.GROUND
            }
            'D' -> {
                lineFeed()
                pendingWrap = false
                parseState = ParseState.GROUND
            }
            'E' -> {
                cursorCol = 0
                lineFeed()
                pendingWrap = false
                parseState = ParseState.GROUND
            }
            '=', '>' -> {
                parseState = ParseState.GROUND
            }
            else -> parseState = ParseState.GROUND
        }
    }

    private fun handleGroundChar(ch: Char) {
        when (ch) {
            '\u001b' -> parseState = ParseState.ESC
            '\r' -> {
                cursorCol = 0
                pendingWrap = false
            }
            '\n' -> {
                lineFeed()
                pendingWrap = false
            }
            '\b' -> {
                if (pendingWrap) {
                    pendingWrap = false
                } else if (cursorCol > 0) {
                    cursorCol--
                }
            }
            '\t' -> {
                pendingWrap = false
                val nextStop = ((cursorCol / 8) + 1) * 8
                cursorCol = nextStop.coerceAtMost(cols - 1)
            }
            '\u0007' -> Unit
            else -> {
                if (ch.code < 0x20) return
                printCodePoint(ch.code)
            }
        }
    }

    private fun newCell(cp: Int, width: Int): Cell {
        val fg = if (currentInverse) currentBg else currentFg
        val bg = if (currentInverse) currentFg else currentBg
        return Cell(
            cp = cp,
            width = width,
            fgArgb = fg,
            bgArgb = bg,
            bold = currentBold,
            underline = currentUnderline,
            italic = currentItalic,
            dim = currentDim,
            strikethrough = currentStrikethrough,
        )
    }

    /** Escribe un carácter en el cursor respetando su ancho (0, 1 o 2 columnas). */
    private fun printCodePoint(cp: Int) {
        val width = TerminalCharWidth.of(cp)
        if (width == 0) {
            if (cp in 0x7F..0x9F) return // controles C1: no se dibujan
            attachCombining(cp)
            return
        }
        if (pendingWrap) {
            cursorCol = 0
            lineFeed()
            pendingWrap = false
        }
        if (width == 2 && cols < 2) return
        if (width == 2 && cursorCol == cols - 1) {
            // No cabe en la última columna: como xterm, se deja en blanco y pasa a la línea siguiente.
            clearCellForOverwrite(cursorRow, cursorCol)
            grid[cursorRow][cursorCol] = newCell(' '.code, 1)
            cursorCol = 0
            lineFeed()
        }
        val row = grid[cursorRow]
        clearCellForOverwrite(cursorRow, cursorCol)
        row[cursorCol] = newCell(cp, width)
        if (width == 2) {
            clearCellForOverwrite(cursorRow, cursorCol + 1)
            row[cursorCol + 1] = newCell(' '.code, 0)
        }
        val next = cursorCol + width
        if (next <= cols - 1) {
            cursorCol = next
        } else {
            cursorCol = cols - 1
            pendingWrap = true
        }
    }

    /**
     * Antes de sobrescribir una celda que es la mitad de un carácter ancho, se borra la otra
     * mitad: si no, quedaría medio emoji colgando.
     */
    private fun clearCellForOverwrite(row: Int, col: Int) {
        val cells = grid[row]
        val cell = cells.getOrNull(col) ?: return
        when (cell.width) {
            2 -> cells.getOrNull(col + 1)?.takeIf { it.width == 0 }?.let { cells[col + 1] = blankCell() }
            0 -> cells.getOrNull(col - 1)?.takeIf { it.width == 2 }?.let { cells[col - 1] = blankCell() }
        }
    }

    /** Marca combinante, ZWJ o selector de variación: se pega al último carácter escrito. */
    private fun attachCombining(cp: Int) {
        var col = if (pendingWrap) cursorCol else cursorCol - 1
        if (col < 0) return
        val cells = grid[cursorRow]
        if (cells[col].width == 0 && col > 0) col--
        val target = cells[col]
        val current = target.extra
        if ((current?.length ?: 0) >= MAX_COMBINING_CHARS) return
        target.extra = (current ?: "") + String(Character.toChars(cp))
    }

    private fun lineFeed() {
        if (cursorRow == scrollBottom) {
            scrollRegionUp(1)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    private fun reverseIndex() {
        if (cursorRow == scrollTop) {
            scrollRegionDown(1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    private fun resetScrollRegion() {
        scrollTop = 0
        scrollBottom = rows - 1
    }

    /** Sube el contenido de la región; solo pasa al historial si la región es toda la pantalla. */
    private fun scrollRegionUp(count: Int) {
        val fullScreen = scrollTop == 0 && scrollBottom == rows - 1
        repeat(count.coerceIn(0, scrollBottom - scrollTop + 1)) {
            val top = grid.removeAt(scrollTop)
            if (fullScreen && !inAltScreen) pushScrollback(top)
            grid.add(scrollBottom, blankRow())
        }
    }

    private fun scrollRegionDown(count: Int) {
        repeat(count.coerceIn(0, scrollBottom - scrollTop + 1)) {
            grid.removeAt(scrollBottom)
            grid.add(scrollTop, blankRow())
        }
    }

    private fun respond(text: String) {
        val cb = onResponse ?: return
        runCatching { cb(text.toByteArray(Charsets.US_ASCII)) }
    }

    private fun applyOsc(raw: String) {
        val sep = raw.indexOf(';')
        if (sep > 0) {
            val code = raw.substring(0, sep)
            if (code == "0" || code == "2") {
                val title = raw.substring(sep + 1).trim()
                if (title.isNotEmpty()) {
                    windowTitle = title
                }
            }
        }
    }

    private fun applyDecPrivateCsi(paramsRaw: String, finalChar: Char) {
        if (finalChar != 'h' && finalChar != 'l') return
        val enable = finalChar == 'h'
        val codes = paramsRaw.substring(1).split(';').mapNotNull { it.toIntOrNull() }
        for (code in codes) {
            when (code) {
                1 -> applicationCursorKeys = enable
                25 -> cursorVisible = enable
                2004 -> bracketedPaste = enable
                47, 1047, 1049 -> {
                    if (enable) {
                        enterAltScreen(saveCursor = (code == 1049), clearScreen = (code == 1049 || code == 1047))
                    } else {
                        exitAltScreen(restoreCursor = (code == 1049))
                    }
                    resetScrollRegion()
                }
            }
        }
    }

    private fun enterAltScreen(saveCursor: Boolean, clearScreen: Boolean) {
        if (saveCursor) {
            savedPrimaryCursorRow = cursorRow
            savedPrimaryCursorCol = cursorCol
            savedPrimaryPendingWrap = pendingWrap
        }
        if (!inAltScreen) {
            savedPrimaryGrid = MutableList(grid.size) { r ->
                Array(grid[r].size) { c -> grid[r][c].copy() }
            }
            inAltScreen = true
        }
        if (clearScreen) {
            grid = MutableList(rows) { blankRow() }
            cursorRow = 0
            cursorCol = 0
            pendingWrap = false
        }
    }

    private fun exitAltScreen(restoreCursor: Boolean) {
        val saved = savedPrimaryGrid
        if (inAltScreen && saved != null) {
            grid = MutableList(rows) { r ->
                if (r < saved.size) {
                    val oldRow = saved[r]
                    Array(cols) { c -> if (c < oldRow.size) oldRow[c].copy() else blankCell() }
                } else {
                    blankRow()
                }
            }
            savedPrimaryGrid = null
            inAltScreen = false
        }
        if (restoreCursor) {
            cursorRow = savedPrimaryCursorRow.coerceIn(0, rows - 1)
            cursorCol = savedPrimaryCursorCol.coerceIn(0, cols - 1)
            pendingWrap = savedPrimaryPendingWrap
        }
    }

    private fun applyCsi(paramsRaw: String, finalChar: Char) {
        if (paramsRaw.startsWith("?")) {
            applyDecPrivateCsi(paramsRaw, finalChar)
            return
        }
        if (paramsRaw.startsWith(">") || paramsRaw.startsWith("=")) {
            // Secondary Device Attributes: algunos programas (vim, tmux) esperan la respuesta.
            if (paramsRaw.startsWith(">") && finalChar == 'c') respond("\u001b[>1;10;0c")
            return
        }
        val params = if (paramsRaw.isEmpty()) {
            emptyList()
        } else {
            paramsRaw.split(';').map { it.toIntOrNull() ?: 0 }
        }
        val p1 = params.firstOrNull()?.coerceAtLeast(1) ?: 1

        when (finalChar) {
            'A' -> {
                cursorRow = (cursorRow - p1).coerceAtLeast(0)
                pendingWrap = false
            }
            'B' -> {
                cursorRow = (cursorRow + p1).coerceAtMost(rows - 1)
                pendingWrap = false
            }
            'C' -> {
                cursorCol = (cursorCol + p1).coerceAtMost(cols - 1)
                pendingWrap = false
            }
            'D' -> {
                cursorCol = (cursorCol - p1).coerceAtLeast(0)
                pendingWrap = false
            }
            'E' -> {
                cursorRow = (cursorRow + p1).coerceAtMost(rows - 1)
                cursorCol = 0
                pendingWrap = false
            }
            'F' -> {
                cursorRow = (cursorRow - p1).coerceAtLeast(0)
                cursorCol = 0
                pendingWrap = false
            }
            'G' -> {
                cursorCol = (p1 - 1).coerceIn(0, cols - 1)
                pendingWrap = false
            }
            'd' -> {
                cursorRow = (p1 - 1).coerceIn(0, rows - 1)
                pendingWrap = false
            }
            'H', 'f' -> {
                val r = (params.getOrNull(0)?.coerceAtLeast(1) ?: 1) - 1
                val c = (params.getOrNull(1)?.coerceAtLeast(1) ?: 1) - 1
                cursorRow = r.coerceIn(0, rows - 1)
                cursorCol = c.coerceIn(0, cols - 1)
                pendingWrap = false
            }
            '@' -> {
                val count = p1.coerceAtMost(cols - cursorCol)
                val row = grid[cursorRow]
                for (c in (cols - 1) downTo (cursorCol + count)) {
                    row[c] = row[c - count]
                }
                clearRowRange(cursorRow, cursorCol, cursorCol + count)
                pendingWrap = false
            }
            'P' -> {
                val count = p1.coerceAtMost(cols - cursorCol)
                val row = grid[cursorRow]
                for (c in cursorCol until (cols - count)) {
                    row[c] = row[c + count]
                }
                clearRowRange(cursorRow, cols - count, cols)
                pendingWrap = false
            }
            'X' -> {
                clearRowRange(cursorRow, cursorCol, (cursorCol + p1).coerceAtMost(cols))
                pendingWrap = false
            }
            'L' -> {
                if (cursorRow in scrollTop..scrollBottom) {
                    repeat(p1.coerceAtMost(scrollBottom - cursorRow + 1)) {
                        grid.removeAt(scrollBottom)
                        grid.add(cursorRow, blankRow())
                    }
                    cursorCol = 0
                }
                pendingWrap = false
            }
            'M' -> {
                if (cursorRow in scrollTop..scrollBottom) {
                    repeat(p1.coerceAtMost(scrollBottom - cursorRow + 1)) {
                        grid.removeAt(cursorRow)
                        grid.add(scrollBottom, blankRow())
                    }
                    cursorCol = 0
                }
                pendingWrap = false
            }
            'S' -> {
                scrollRegionUp(p1)
                pendingWrap = false
            }
            'T' -> {
                scrollRegionDown(p1)
                pendingWrap = false
            }
            'r' -> {
                // DECSTBM: región de desplazamiento (vim, less, nano, htop, tmux la usan).
                val top = (params.getOrNull(0)?.takeIf { it > 0 } ?: 1) - 1
                val bottom = ((params.getOrNull(1)?.takeIf { it > 0 } ?: rows) - 1).coerceAtMost(rows - 1)
                if (top < bottom) {
                    scrollTop = top
                    scrollBottom = bottom
                } else {
                    resetScrollRegion()
                }
                cursorRow = 0
                cursorCol = 0
                pendingWrap = false
            }
            'n' -> when (params.firstOrNull() ?: 0) {
                5 -> respond("\u001b[0n")
                6 -> respond("\u001b[${cursorRow + 1};${cursorCol + 1}R")
            }
            'c' -> if ((params.firstOrNull() ?: 0) == 0) respond("\u001b[?62;22c")
            's' -> {
                savedCursorRow = cursorRow
                savedCursorCol = cursorCol
                savedPendingWrap = pendingWrap
            }
            'u' -> {
                cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                cursorCol = savedCursorCol.coerceIn(0, cols - 1)
                pendingWrap = savedPendingWrap
            }
            'J' -> {
                val mode = params.firstOrNull() ?: 0
                pendingWrap = false
                when (mode) {
                    2 -> {
                        for (r in 0 until rows) {
                            clearRowRange(r, 0, cols)
                        }
                    }
                    3 -> {
                        if (!inAltScreen) clearScrollback()
                        for (r in 0 until rows) {
                            clearRowRange(r, 0, cols)
                        }
                    }
                    1 -> {
                        for (r in 0 until cursorRow) clearRowRange(r, 0, cols)
                        clearRowRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
                    }
                    else -> {
                        clearRowRange(cursorRow, cursorCol, cols)
                        for (r in (cursorRow + 1) until rows) clearRowRange(r, 0, cols)
                    }
                }
            }
            'K' -> {
                val mode = params.firstOrNull() ?: 0
                pendingWrap = false
                when (mode) {
                    2 -> clearRowRange(cursorRow, 0, cols)
                    1 -> clearRowRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
                    else -> clearRowRange(cursorRow, cursorCol, cols)
                }
            }
            'm' -> applySgr(if (params.isEmpty()) listOf(0) else params)
        }
    }

    private fun clearRowRange(row: Int, startCol: Int, endColExclusive: Int) {
        val s = startCol.coerceIn(0, cols)
        val e = endColExclusive.coerceIn(0, cols)
        for (c in s until e) {
            grid[row][c] = blankCell()
        }
    }

    private fun resetSgr() {
        currentFg = defaultFgArgb
        currentBg = defaultBgArgb
        currentBold = false
        currentDim = false
        currentItalic = false
        currentUnderline = false
        currentStrikethrough = false
        currentInverse = false
    }

    private fun applySgr(codes: List<Int>) {
        var i = 0
        while (i < codes.size) {
            when (val code = codes[i]) {
                0 -> resetSgr()
                1 -> currentBold = true
                2 -> currentDim = true
                3 -> currentItalic = true
                4 -> currentUnderline = true
                7 -> currentInverse = true
                9 -> currentStrikethrough = true
                22 -> {
                    currentBold = false
                    currentDim = false
                }
                23 -> currentItalic = false
                24 -> currentUnderline = false
                27 -> currentInverse = false
                29 -> currentStrikethrough = false
                39 -> currentFg = defaultFgArgb
                49 -> currentBg = defaultBgArgb
                in 30..37 -> currentFg = ANSI_STANDARD[code - 30]
                in 40..47 -> currentBg = ANSI_STANDARD[code - 40]
                in 90..97 -> currentFg = ANSI_BRIGHT[code - 90]
                in 100..107 -> currentBg = ANSI_BRIGHT[code - 100]
                38, 48 -> {
                    val isFg = code == 38
                    val mode = codes.getOrNull(i + 1)
                    if (mode == 5 && i + 2 < codes.size) {
                        val color = xterm256Color(codes[i + 2])
                        if (isFg) currentFg = color else currentBg = color
                        i += 2
                    } else if (mode == 2 && i + 4 < codes.size) {
                        val r = codes[i + 2].coerceIn(0, 255)
                        val g = codes[i + 3].coerceIn(0, 255)
                        val b = codes[i + 4].coerceIn(0, 255)
                        val color = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        if (isFg) currentFg = color else currentBg = color
                        i += 4
                    }
                }
            }
            i++
        }
    }

    companion object {
        /** Tope de marcas combinantes por celda (evita que un flujo malicioso crezca sin límite). */
        private const val MAX_COMBINING_CHARS = 16

        const val DEFAULT_FG = 0xFFCCCCCC.toInt()
        const val DEFAULT_BG = 0xFF181818.toInt()

        private val ANSI_STANDARD = intArrayOf(
            0xFF000000.toInt(),
            0xFFCD3131.toInt(),
            0xFF0DBC79.toInt(),
            0xFFE5E510.toInt(),
            0xFF2472C8.toInt(),
            0xFFBC3FBC.toInt(),
            0xFF11A8CD.toInt(),
            0xFFE5E5E5.toInt(),
        )

        private val ANSI_BRIGHT = intArrayOf(
            0xFF666666.toInt(),
            0xFFF14C4C.toInt(),
            0xFF23D18B.toInt(),
            0xFFF5F543.toInt(),
            0xFF3B8EEA.toInt(),
            0xFFD670D6.toInt(),
            0xFF29B8DB.toInt(),
            0xFFFFFFFF.toInt(),
        )

        private fun xterm256Color(index: Int): Int {
            val n = index.coerceIn(0, 255)
            return when {
                n < 8 -> ANSI_STANDARD[n]
                n < 16 -> ANSI_BRIGHT[n - 8]
                n < 232 -> {
                    val v = n - 16
                    val r = component6((v / 36) % 6)
                    val g = component6((v / 6) % 6)
                    val b = component6(v % 6)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                else -> {
                    val gray = 8 + (n - 232) * 10
                    (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                }
            }
        }

        private fun component6(step: Int): Int = if (step == 0) 0 else 55 + step * 40
    }
}
