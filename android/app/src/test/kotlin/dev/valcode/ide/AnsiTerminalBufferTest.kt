package dev.valcode.ide.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.valcode.ide.ui.terminal.cursorKeySequence
import dev.valcode.ide.ui.terminal.pasteBytes

class AnsiTerminalBufferTest {

    @Test
    fun parses_sgr_truecolor_osc_title_and_split_utf8() {
        val term = AnsiTerminalBuffer(initialCols = 40, initialRows = 6)

        // Secuencia OSC título + color rojo SGR + saludo con tilde partida en bytes UTF-8
        val part1 = "\u001b]0;~/proyecto\u0007\u001b[38;2;255;120;50mHol\u001b[0m ".toByteArray()
        val accentedWord = "Programación🦀".toByteArray(Charsets.UTF_8)
        val splitPoint = 9 // parte dentro de secuencia multibyte UTF-8

        term.feedBytes(part1)
        term.feedBytes(accentedWord.copyOfRange(0, splitPoint))
        term.feedBytes(accentedWord.copyOfRange(splitPoint, accentedWord.size))

        val snap = term.snapshot()
        assertEquals("~/proyecto", snap.windowTitle)
        assertEquals("Hola Programación🦀".replace("Hola ", "Hol "), term.plainText())
        assertTrue(snap.lines.first().spans.any { it.fgArgb == 0xFFFF7832.toInt() })
    }

    @Test
    fun handles_clear_screen_and_cursor_repositioning() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 4)
        term.feedText("linea1\r\nlinea2\r\n")
        assertTrue(term.plainText().contains("linea1"))

        term.feedText("\u001b[2J\u001b[Hnuevo")
        assertEquals("nuevo", term.plainText())
    }

    @Test
    fun ignores_esc_charset_designations_without_printing_literal_b() {
        val term = AnsiTerminalBuffer(initialCols = 40, initialRows = 6)
        term.feedText("\u001b(Bprompt$ \u001b)0ok")
        assertEquals("prompt$ ok", term.plainText())
    }

    @Test
    fun snapshot_trims_trailing_blank_grid_rows_below_cursor() {
        val term = AnsiTerminalBuffer(initialCols = 80, initialRows = 28)
        term.feedText("user@pad7:~$ ")
        val snap = term.snapshot()
        assertEquals(1, snap.lines.size)
        assertEquals(0, snap.cursorRow)
        assertEquals(13, snap.cursorCol)
    }

    @Test
    fun shrink_resize_pushes_top_rows_to_scrollback_keeping_active_prompt_visible() {
        val term = AnsiTerminalBuffer(initialCols = 40, initialRows = 20)
        for (i in 0..12) {
            term.feedText("linea-$i")
            if (i < 12) term.feedText("\r\n")
        }
        assertEquals(12, term.snapshot().cursorRow)

        term.resize(40, 6)
        val snap = term.snapshot()
        assertEquals(6, snap.rows)
        assertEquals(12, snap.cursorRow)
        assertTrue(snap.lines.any { line -> line.spans.any { it.text.contains("linea-12") } })
        assertTrue(snap.lines.any { line -> line.spans.any { it.text.contains("linea-0") } })
    }

    @Test
    fun handles_readline_csi_edit_alt_screen_cursor_visibility_and_pending_wrap() {
        val term = AnsiTerminalBuffer(initialCols = 10, initialRows = 4)

        // Exact width followed by CRLF must not produce a blank intermediate row (pendingWrap)
        term.feedText("0123456789\r\nnext")
        assertEquals("0123456789\nnext", term.plainText())

        // CSI DCH (P), ICH (@), ECH (X), IL (L), DL (M)
        term.feedText("\u001b[2J\u001b[Habcdef")
        term.feedText("\u001b[1;3H\u001b[2P") // delete 'cd' -> "abef"
        assertEquals("abef", term.plainText())
        term.feedText("\u001b[1;3H\u001b[2@XY") // insert 2 spaces then overwrite with XY -> "abXYef"
        assertEquals("abXYef", term.plainText())
        term.feedText("\u001b[1;5H\u001b[2X") // erase 2 chars at col 5 -> "abXY"
        assertEquals("abXY", term.plainText())

        term.feedText("\r\nrow2\r\nrow3")
        term.feedText("\u001b[2;1H\u001b[1Lins") // insert line at row 2
        assertTrue(term.plainText().contains("ins"))
        term.feedText("\u001b[2;1H\u001b[1M") // delete inserted line
        assertFalse(term.plainText().contains("ins"))

        // Cursor visibility (?25l / ?25h) & alternate screen (?1049h / ?1049l)
        term.feedText("\u001b[?25l")
        assertFalse(term.snapshot().cursorVisible)
        term.feedText("\u001b[?1049h\u001b[Hvim-buffer")
        assertTrue(term.snapshot().isAlternateScreen)
        assertEquals("vim-buffer", term.plainText())

        term.feedText("\u001b[?1049l\u001b[?25h")
        val restored = term.snapshot()
        assertFalse(restored.isAlternateScreen)
        assertTrue(restored.cursorVisible)
        assertTrue(term.plainText().startsWith("abXY"))
    }

    @Test
    fun scrollback_lines_are_compressed_once_and_reused_between_snapshots() {
        val term = AnsiTerminalBuffer(initialCols = 30, initialRows = 5, maxScrollback = 100)
        for (i in 0 until 20) term.feedText("linea-$i\r\n")
        val first = term.snapshot()
        term.feedText("mas")
        val second = term.snapshot()

        // La primera línea del historial no cambió: debe ser el mismo objeto (sin recomprimir).
        assertSame(first.lines[0], second.lines[0])
        assertTrue(second.lines[0].spans.any { it.text == "linea-0" })
    }

    @Test
    fun row_indices_stay_stable_and_unique_after_the_scrollback_limit() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 4, maxScrollback = 50)
        for (i in 0 until 60) term.feedText("l$i\r\n")
        val before = term.snapshot()
        val tracked = before.lines.first { line -> line.spans.any { it.text == "l30" } }

        for (i in 60 until 70) term.feedText("l$i\r\n")
        val after = term.snapshot()
        val same = after.lines.first { line -> line.spans.any { it.text == "l30" } }

        // Una línea conserva su índice aunque se descarten líneas antiguas (clave estable).
        assertEquals(tracked.rowIndex, same.rowIndex)
        val keys = after.lines.map { it.rowIndex }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(keys.sorted(), keys)
        assertTrue(after.lines.any { it.rowIndex == after.cursorRow })
    }

    @Test
    fun scroll_region_keeps_header_and_footer_fixed_like_less_or_vim() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 5)
        term.feedText("CABECERA\r\nuno\r\ndos\r\ntres\r\nPIE")
        // Región filas 2..4 (1-based): el desplazamiento no toca la cabecera ni el pie.
        term.feedText("\u001b[2;4r\u001b[4;1H\n")
        val lines = term.plainText().lines()
        assertEquals("CABECERA", lines[0])
        assertEquals("dos", lines[1])
        assertEquals("tres", lines[2])
        assertEquals("", lines[3])
        assertEquals("PIE", lines[4])
        // Lo que sale de una región parcial no va al historial.
        assertEquals(5, term.snapshot().lines.size)
    }

    @Test
    fun reverse_index_at_region_top_scrolls_region_down() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 4)
        term.feedText("A\r\nB\r\nC\r\nD")
        term.feedText("\u001b[2;3r\u001b[2;1H\u001bM")
        assertEquals(listOf("A", "", "B", "D"), term.plainText().lines())
    }

    @Test
    fun insert_and_delete_lines_respect_the_scroll_region() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 4)
        term.feedText("A\r\nB\r\nC\r\nD")
        term.feedText("\u001b[1;3r\u001b[1;1H\u001b[L")
        assertEquals(listOf("", "A", "B", "D"), term.plainText().lines())
        term.feedText("\u001b[M")
        assertEquals(listOf("A", "B", "", "D"), term.plainText().lines())
    }

    @Test
    fun answers_cursor_position_and_device_attribute_queries() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 5)
        val replies = mutableListOf<String>()
        term.onResponse = { replies.add(String(it, Charsets.US_ASCII)) }
        term.feedText("ab\r\ncde\u001b[6n\u001b[c\u001b[>c\u001b[5n")
        assertEquals(
            listOf("\u001b[2;4R", "\u001b[?62;22c", "\u001b[>1;10;0c", "\u001b[0n"),
            replies,
        )
    }

    @Test
    fun tracks_application_cursor_keys_and_bracketed_paste_modes() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 5)
        assertFalse(term.snapshot().applicationCursorKeys)
        term.feedText("\u001b[?1h\u001b[?2004h")
        assertTrue(term.snapshot().applicationCursorKeys)
        assertTrue(term.snapshot().bracketedPaste)
        term.feedText("\u001b[?1l\u001b[?2004l")
        assertFalse(term.snapshot().applicationCursorKeys)
        assertFalse(term.snapshot().bracketedPaste)
    }

    @Test
    fun cursor_keys_and_paste_are_encoded_like_xterm() {
        assertEquals("\u001b[A", String(cursorKeySequence('A', applicationCursorKeys = false)))
        assertEquals("\u001bOA", String(cursorKeySequence('A', applicationCursorKeys = true)))
        assertEquals("ls\rpwd", String(pasteBytes("ls\npwd", bracketedPaste = false)))
        assertEquals(
            "\u001b[200~echo hola\rexit\u001b[201~",
            String(pasteBytes("echo hola\r\nexit\u001b[201~", bracketedPaste = true)),
        )
    }

    @Test
    fun wide_characters_take_two_columns_and_render_as_one_cluster() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 3)
        term.feedText("a😀b中")
        val snap = term.snapshot()
        assertEquals("a😀b中", term.plainText())
        // a(1) + 😀(2) + b(1) + 中(2) = 6 columnas: el cursor queda donde lo espera readline.
        assertEquals(6, snap.cursorCol)
        val spans = snap.lines.first().spans
        assertEquals(listOf("a", "😀", "b", "中"), spans.map { it.text })
        assertEquals(listOf(1, 2, 1, 2), spans.map { it.columns })
        assertEquals(listOf(false, true, false, true), spans.map { it.isCluster })
    }

    @Test
    fun emoji_split_across_pty_chunks_is_still_one_character() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 3)
        val bytes = "x🦀y".toByteArray(Charsets.UTF_8)
        for (b in bytes) term.feedBytes(byteArrayOf(b))
        assertEquals("x🦀y", term.plainText())
        assertEquals(4, term.snapshot().cursorCol)
    }

    @Test
    fun combining_marks_and_variation_selectors_stay_in_the_previous_cell() {
        val term = AnsiTerminalBuffer(initialCols = 20, initialRows = 3)
        term.feedText("e\u0301x\u2764\uFE0F")
        val snap = term.snapshot()
        assertEquals("e\u0301x\u2764\uFE0F", term.plainText())
        assertEquals(3, snap.cursorCol)
        val first = snap.lines.first().spans.first()
        assertEquals("e\u0301", first.text)
        assertEquals(1, first.columns)
        assertTrue(first.isCluster)
    }

    @Test
    fun wide_character_that_does_not_fit_wraps_to_the_next_line() {
        val term = AnsiTerminalBuffer(initialCols = 10, initialRows = 3) // mínimo del buffer: 10
        term.feedText("abcdefghi中")
        assertEquals(listOf("abcdefghi", "中"), term.plainText().lines())
        val snap = term.snapshot()
        assertEquals(2, snap.cursorCol)
        assertEquals(snap.lines[1].rowIndex, snap.cursorRow)
    }

    @Test
    fun overwriting_half_of_a_wide_character_clears_the_other_half() {
        val term = AnsiTerminalBuffer(initialCols = 10, initialRows = 3)
        term.feedText("中文\rx")
        assertEquals("x 文", term.plainText())
        term.feedText("\r\u001b[3Cy")
        assertEquals("x  y", term.plainText())
    }

    @Test
    fun supplementary_private_use_icons_are_narrow() {
        // Iconos Nerd Font v3 (Material Design) viven en U+F0001+: un par sustituto de ancho 1.
        val term = AnsiTerminalBuffer(initialCols = 10, initialRows = 3)
        term.feedText("\uDB80\uDC01 git")
        assertEquals(5, term.snapshot().cursorCol)
    }

    @Test
    fun char_width_table_matches_wcwidth_for_common_cases() {
        assertEquals(1, TerminalCharWidth.of('a'.code))
        assertEquals(1, TerminalCharWidth.of('ñ'.code))
        assertEquals(1, TerminalCharWidth.of(0x2502)) // │ dibujo de cajas
        assertEquals(1, TerminalCharWidth.of(0x2714)) // ✔ sin presentación emoji
        assertEquals(2, TerminalCharWidth.of(0x2705)) // ✅
        assertEquals(2, TerminalCharWidth.of(0x26A1)) // ⚡
        assertEquals(2, TerminalCharWidth.of(0x4E2D)) // 中
        assertEquals(2, TerminalCharWidth.of(0xAC00)) // 가
        assertEquals(2, TerminalCharWidth.of(0x1F600)) // 😀
        assertEquals(2, TerminalCharWidth.of(0x1F980)) // 🦀
        assertEquals(0, TerminalCharWidth.of(0x0301)) // acento combinante
        assertEquals(0, TerminalCharWidth.of(0x200D)) // ZWJ
        assertEquals(0, TerminalCharWidth.of(0xFE0F)) // selector de variación
        assertEquals(1, TerminalCharWidth.of(0xF0001)) // icono Nerd Font (uso privado)
    }
}
