package dev.valcode.ide

import dev.valcode.ide.bridge.CoreTerminalFrame
import dev.valcode.ide.bridge.CoreTerminalLine
import dev.valcode.ide.bridge.CoreTerminalSpan
import dev.valcode.ide.ui.terminal.TerminalMirror
import dev.valcode.ide.ui.terminal.cursorKeySequence
import dev.valcode.ide.ui.terminal.pasteBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TerminalScreenTest {
    private fun line(index: Long, text: String) = CoreTerminalLine(index, listOf(CoreTerminalSpan(text, 0, 0)))

    private fun frame(revision: Long, first: Long, count: Int, vararg lines: CoreTerminalLine, reset: Boolean = false) =
        CoreTerminalFrame(revision, reset, first, count, lines.toList(), cursorIndex = first, cursorCol = 0)

    private fun TerminalMirror.text() = snapshot.lines.map { l -> l.index to l.spans.joinToString("") { it.text } }

    @Test
    fun only_changed_lines_are_replaced() {
        val mirror = TerminalMirror()
        mirror.apply(frame(1, 0, 3, line(0, "a"), line(1, "b"), line(2, "c"), reset = true))
        val before = mirror.snapshot.lines
        mirror.apply(frame(2, 0, 3, line(1, "B")))

        assertEquals(listOf(0L to "a", 1L to "B", 2L to "c"), mirror.text())
        assertSame("lo que no cambió no se vuelve a crear", before[0], mirror.snapshot.lines[0])
        assertEquals("la captura anterior no se altera", "b", before[1].spans.single().text)
    }

    @Test
    fun history_that_fell_off_disappears_and_new_lines_may_be_blank() {
        val mirror = TerminalMirror()
        mirror.apply(frame(1, 0, 3, line(0, "a"), line(1, "b"), line(2, "c"), reset = true))
        mirror.apply(frame(2, 2, 3, line(3, "d")))
        assertEquals(listOf(2L to "c", 3L to "d", 4L to ""), mirror.text())

        // Un salto mayor que todo lo que había.
        mirror.apply(frame(3, 50, 1, line(50, "z")))
        assertEquals(listOf(50L to "z"), mirror.text())
    }

    @Test
    fun reset_and_shrinking_drop_what_was_there() {
        val mirror = TerminalMirror()
        mirror.apply(frame(1, 5, 3, line(5, "a"), line(6, "b"), line(7, "c"), reset = true))
        mirror.apply(frame(2, 5, 2))
        assertEquals(listOf(5L to "a", 6L to "b"), mirror.text())
        mirror.apply(frame(3, 0, 2, line(0, "vim"), reset = true))
        assertEquals(listOf(0L to "vim", 1L to ""), mirror.text())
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
}
