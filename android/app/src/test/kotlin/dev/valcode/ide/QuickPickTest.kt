package dev.valcode.ide

import dev.valcode.ide.ui.overlays.keysOf
import dev.valcode.ide.ui.overlays.looseMatches
import dev.valcode.ide.ui.overlays.wordMatches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickPickTest {
    @Test
    fun wordsMatchInAnyOrderWithoutAccents() {
        assertEquals(listOf(5..9), wordMatches("Ver: Líneas", "linea"))
        assertEquals(listOf(8..14, 0..3), wordMatches("Git: el archivo", "archivo git:"))
        assertEquals(emptyList<IntRange>(), wordMatches("Guardar", "  "))
        assertNull(wordMatches("Guardar", "guardar todo"))
    }

    @Test
    fun filesAlsoMatchByLooseLetters() {
        assertEquals(listOf(0..3), looseMatches("main.rs", "main"))
        assertEquals("WSt", looseMatches("WorkbenchState.kt", "wst").joinToString("") { "WorkbenchState.kt".substring(it) })
        assertEquals("la carpeta casa, el nombre no", emptyList<IntRange>(), looseMatches("a.kt", "src"))
    }

    @Test
    fun shortcutsSplitIntoKeys() {
        assertEquals(listOf("Ctrl", "Shift", "P"), keysOf("Ctrl+Shift+P"))
        assertEquals(listOf("Ctrl", "+"), keysOf("Ctrl++"))
        assertEquals(listOf("F12"), keysOf("F12"))
    }
}
