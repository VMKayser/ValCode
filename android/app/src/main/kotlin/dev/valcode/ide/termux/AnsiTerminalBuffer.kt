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
    private data class Cell(
        var ch: Char = ' ',
        var fgArgb: Int = DEFAULT_FG,
        var bgArgb: Int = DEFAULT_BG,
        var bold: Boolean = false,
        var underline: Boolean = false,
    )

    private enum class ParseState {
        GROUND,
        ESC,
        CSI,
        OSC,
        OSC_ESC,
    }

    private var cols = initialCols.coerceIn(10, 400)
    private var rows = initialRows.coerceIn(4, 200)
    private var grid = MutableList(rows) { Array(cols) { Cell(fgArgb = defaultFgArgb, bgArgb = defaultBgArgb) } }
    private val scrollback = ArrayDeque<Array<Cell>>()

    private var cursorRow = 0
    private var cursorCol = 0
    private var currentFg = defaultFgArgb
    private var currentBg = defaultBgArgb
    private var currentBold = false
    private var currentUnderline = false
    private var currentInverse = false
    private var windowTitle = "bash"
    private var revision = 1L

    private var parseState = ParseState.GROUND
    private val escapeBuf = StringBuilder()
    private val utf8Decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val utf8Pending = ByteArrayOutputStream(8)

    @Synchronized
    fun resize(newCols: Int, newRows: Int) {
        val targetCols = newCols.coerceIn(10, 400)
        val targetRows = newRows.coerceIn(4, 200)
        if (targetCols == cols && targetRows == rows) return

        val resized = MutableList(targetRows) { r ->
            if (r < grid.size) {
                val oldRow = grid[r]
                Array(targetCols) { c ->
                    if (c < oldRow.size) oldRow[c].copy()
                    else Cell(fgArgb = defaultFgArgb, bgArgb = defaultBgArgb)
                }
            } else {
                Array(targetCols) { Cell(fgArgb = defaultFgArgb, bgArgb = defaultBgArgb) }
            }
        }
        grid = resized
        cols = targetCols
        rows = targetRows
        cursorRow = cursorRow.coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
        revision++
    }

    @Synchronized
    fun clear() {
        scrollback.clear()
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                grid[r][c] = Cell(fgArgb = defaultFgArgb, bgArgb = defaultBgArgb)
            }
        }
        cursorRow = 0
        cursorCol = 0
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
            processChar(outBuf.get())
        }
        revision++
    }

    @Synchronized
    fun feedText(text: String) {
        feedBytes(text.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun snapshot(): TerminalSnapshot {
        val total = scrollback.size + grid.size
        val lines = ArrayList<TerminalLineSnapshot>(total)
        scrollback.forEachIndexed { idx, rowCells ->
            lines.add(TerminalLineSnapshot(idx, compressRow(rowCells)))
        }
        grid.forEachIndexed { idx, rowCells ->
            lines.add(TerminalLineSnapshot(scrollback.size + idx, compressRow(rowCells)))
        }
        return TerminalSnapshot(
            lines = lines,
            cursorRow = scrollback.size + cursorRow,
            cursorCol = cursorCol,
            windowTitle = windowTitle,
            cols = cols,
            rows = rows,
            revision = revision,
        )
    }

    @Synchronized
    fun plainText(): String {
        val all = ArrayList<String>(scrollback.size + grid.size)
        for (row in scrollback) {
            all.add(row.joinToString("") { it.ch.toString() }.trimEnd())
        }
        for (row in grid) {
            all.add(row.joinToString("") { it.ch.toString() }.trimEnd())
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
            if (c.ch != ' ' || c.bgArgb != defaultBgArgb || c.underline) {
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

        for (i in 0..lastNonSpace) {
            val c = cells[i]
            if (sb.isNotEmpty() &&
                (c.fgArgb != curFg || c.bgArgb != curBg || c.bold != curBold || c.underline != curUnder)
            ) {
                spans.add(TerminalSpan(sb.toString(), curFg, curBg, curBold, curUnder))
                sb.clear()
                curFg = c.fgArgb
                curBg = c.bgArgb
                curBold = c.bold
                curUnder = c.underline
            }
            sb.append(c.ch)
        }
        if (sb.isNotEmpty()) {
            spans.add(TerminalSpan(sb.toString(), curFg, curBg, curBold, curUnder))
        }
        return spans
    }

    private fun processChar(ch: Char) {
        when (parseState) {
            ParseState.GROUND -> handleGroundChar(ch)
            ParseState.ESC -> when (ch) {
                '[' -> {
                    escapeBuf.clear()
                    parseState = ParseState.CSI
                }
                ']' -> {
                    escapeBuf.clear()
                    parseState = ParseState.OSC
                }
                'c' -> {
                    clear()
                    resetSgr()
                    parseState = ParseState.GROUND
                }
                else -> parseState = ParseState.GROUND
            }
            ParseState.CSI -> {
                if (ch.code in 0x40..0x7e) {
                    applyCsi(escapeBuf.toString(), ch)
                    escapeBuf.clear()
                    parseState = ParseState.GROUND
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
        }
    }

    private fun handleGroundChar(ch: Char) {
        when (ch) {
            '\u001b' -> parseState = ParseState.ESC
            '\r' -> cursorCol = 0
            '\n' -> lineFeed()
            '\b' -> if (cursorCol > 0) cursorCol--
            '\t' -> {
                val nextStop = ((cursorCol / 8) + 1) * 8
                cursorCol = nextStop.coerceAtMost(cols - 1)
            }
            '\u0007' -> Unit
            else -> {
                if (ch.code < 0x20) return
                if (cursorCol >= cols) {
                    cursorCol = 0
                    lineFeed()
                }
                val fg = if (currentInverse) currentBg else currentFg
                val bg = if (currentInverse) currentFg else currentBg
                grid[cursorRow][cursorCol] = Cell(
                    ch = ch,
                    fgArgb = fg,
                    bgArgb = bg,
                    bold = currentBold,
                    underline = currentUnderline,
                )
                cursorCol++
            }
        }
    }

    private fun lineFeed() {
        if (cursorRow < rows - 1) {
            cursorRow++
        } else {
            val top = grid.removeAt(0)
            scrollback.addLast(top)
            while (scrollback.size > maxScrollback) {
                scrollback.removeFirst()
            }
            grid.add(Array(cols) { Cell(fgArgb = defaultFgArgb, bgArgb = defaultBgArgb) })
        }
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

    private fun applyCsi(paramsRaw: String, finalChar: Char) {
        if (paramsRaw.startsWith("?") || paramsRaw.startsWith(">")) {
            // Secuencias privadas DEC (cursor show/hide, bracketed paste, etc.) se ignoran limpiamente.
            return
        }
        val params = if (paramsRaw.isEmpty()) {
            emptyList()
        } else {
            paramsRaw.split(';').map { it.toIntOrNull() ?: 0 }
        }
        val p1 = params.firstOrNull()?.coerceAtLeast(1) ?: 1

        when (finalChar) {
            'A' -> cursorRow = (cursorRow - p1).coerceAtLeast(0)
            'B' -> cursorRow = (cursorRow + p1).coerceAtMost(rows - 1)
            'C' -> cursorCol = (cursorCol + p1).coerceAtMost(cols - 1)
            'D' -> cursorCol = (cursorCol - p1).coerceAtLeast(0)
            'G' -> cursorCol = (p1 - 1).coerceIn(0, cols - 1)
            'H', 'f' -> {
                val r = (params.getOrNull(0)?.coerceAtLeast(1) ?: 1) - 1
                val c = (params.getOrNull(1)?.coerceAtLeast(1) ?: 1) - 1
                cursorRow = r.coerceIn(0, rows - 1)
                cursorCol = c.coerceIn(0, cols - 1)
            }
            'J' -> {
                val mode = params.firstOrNull() ?: 0
                when (mode) {
                    2, 3 -> {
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
            grid[row][c] = Cell(fgArgb = defaultFgArgb, bgArgb = defaultBgArgb)
        }
    }

    private fun resetSgr() {
        currentFg = defaultFgArgb
        currentBg = defaultBgArgb
        currentBold = false
        currentUnderline = false
        currentInverse = false
    }

    private fun applySgr(codes: List<Int>) {
        var i = 0
        while (i < codes.size) {
            when (val code = codes[i]) {
                0 -> resetSgr()
                1 -> currentBold = true
                4 -> currentUnderline = true
                7 -> currentInverse = true
                22 -> currentBold = false
                24 -> currentUnderline = false
                27 -> currentInverse = false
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
