package dev.valcode.ide.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
