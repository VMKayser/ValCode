package dev.valcode.ide

import dev.valcode.ide.ui.overlays.keysOf
import dev.valcode.ide.ui.overlays.CommandGroup.COMMON
import dev.valcode.ide.ui.overlays.CommandGroup.OTHER
import dev.valcode.ide.ui.overlays.CommandGroup.RECENT
import dev.valcode.ide.ui.overlays.CommandGroup.SIMILAR
import dev.valcode.ide.ui.overlays.PaletteActionItem
import dev.valcode.ide.ui.overlays.findCommands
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
    fun `a word is looked for where one starts`() {
        assertEquals(listOf(0..4, 6..6), wordMatches("Panel A", "panel a"))
        assertEquals(listOf(1..2), wordMatches("Abrir", "br"))
        assertEquals(listOf(4..4), wordMatches("Zoom+", "+"))
    }

    private val commands = listOf("quick_open" to "Ir a archivo", "zoom" to "Ver: Zoom", "save" to "Archivo: Guardar", "panel" to "Ver: Alternar el panel", "a" to "Panel A")
        .map { (id, label) -> PaletteActionItem(null, id, label, "") }
    private val english = mapOf("Archivo: Guardar" to "File: Save", "Ver: Zoom" to "View: Zoom")

    private fun find(query: String, vararg used: String) = findCommands(commands, query, used.toList(), english).map { it.item.id to it.group }

    @Test
    fun `the palette starts with what was used last, then goes by name`() {
        assertEquals(listOf("quick_open" to COMMON, "save" to OTHER, "a" to OTHER, "panel" to OTHER, "zoom" to OTHER), find(""))
        assertEquals(listOf("zoom" to RECENT, "quick_open" to RECENT, "save" to OTHER, "a" to OTHER, "panel" to OTHER), find("", "zoom", "gone", "quick_open"))
        assertEquals(listOf("panel" to RECENT, "zoom" to OTHER), find("ver", "panel"))
    }

    @Test
    fun `an exact name goes before one that only contains it`() {
        assertEquals(listOf("a" to OTHER, "panel" to OTHER), find("panel a"))
        assertEquals(listOf("save" to OTHER, "quick_open" to OTHER), find("arch"))
        assertEquals(listOf("save" to SIMILAR), find("uardar", "save"))
    }

    @Test
    fun `a command is also found by its name in English`() {
        val found = findCommands(commands, "save", emptyList(), english).single()
        assertEquals("save" to "File: Save", found.item.id to found.alias)
        assertEquals(emptyList<IntRange>(), found.matches)
        assertEquals("", findCommands(commands, "zoom", emptyList(), english).single().alias)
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
