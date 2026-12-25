package dev.valcode.ide

import dev.valcode.ide.theme.TerminalPalette
import dev.valcode.ide.theme.contrast
import dev.valcode.ide.theme.withContrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalPaletteTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    private val ansi = List(16) { 0xFF000000.toInt() or it * 0x010101 }
    private val palette = TerminalPalette(ansi, foreground = 0xFF333333.toInt(), background = white)

    private fun fg(color: Int, on: Int = TerminalPalette.DEFAULT_BG, isBold: Boolean = false, text: String = "a") =
        palette.foregroundOf(color, on, isBold, isDim = false, text = text)

    @Test
    fun `the theme decides the numbered colors and a program the others`() {
        assertEquals(ansi[3], fg(3))
        assertEquals(0xFF333333.toInt(), fg(16))
        assertEquals(0xFF112233.toInt(), fg(0xFF112233.toInt()))
        assertNull(palette.backgroundOf(TerminalPalette.DEFAULT_BG))
        assertEquals(ansi[4], palette.backgroundOf(4))
    }

    @Test
    fun `bold uses the bright tone of the first eight`() {
        assertEquals(ansi[9], fg(1, isBold = true))
        assertEquals(ansi[9], fg(9, isBold = true))
    }

    @Test
    fun `text that could not be read is changed just enough, but not drawings`() {
        val pale = 0xFFEEEEEE.toInt()
        val shown = fg(pale)
        assertTrue(contrast(shown, white) >= 4.5 && contrast(shown, white) < 6)
        assertEquals(pale, fg(pale, text = "█▀"))
        assertEquals(white, fg(white, on = black))
    }

    @Test
    fun `it looks on the other side when its own is not enough`() {
        val gray = 0xFF606060.toInt()
        assertTrue(contrast(withContrast(0xFF585858.toInt(), gray, 4.5), gray) >= 4.5)
    }
}
