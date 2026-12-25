package dev.valcode.ide

import dev.valcode.ide.bridge.CoreColor
import dev.valcode.ide.bridge.CoreColorForm
import dev.valcode.ide.bridge.CoreColorForms
import dev.valcode.ide.bridge.CoreColorSample
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.ui.editor.ColorPickController
import dev.valcode.ide.ui.editor.PickedColor
import dev.valcode.ide.ui.editor.SuggestAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorPickTest {
    /** Un documento con un solo color. */
    private class FakeCore(var text: String) : ValCodeCoreClient by WorkbenchStateTest.FakeCoreClient() {
        val log = mutableListOf<String>()

        override fun colorForms(docId: Long, color: CoreColor, argb: Int): CoreColorForms? {
            if (color.text != text) return null
            val digits = "%06x".format(argb and 0xFFFFFF)
            return CoreColorForms(listOf("rgb($digits)", "#$digits").map { CoreColorForm(it, it) }, if (text.startsWith("#")) 1 else 0)
        }

        override fun writeColor(docId: Long, color: CoreColor, text: String, argb: Int): CoreColor? {
            if (color.text != this.text) return null
            this.text = text
            log += text
            return color.copy(text = text, argb = argb)
        }
    }

    private val core = FakeCore("#ff0000")
    private val waiting = ArrayDeque<Runnable>()
    private val changed = mutableListOf<Long>()
    private val picker = ColorPickController(core, waiting::addLast, Runnable::run).apply { onWritten = { changed += it } }

    private fun answer() {
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
    }

    private fun open() = picker.open(7, CoreColorSample(CoreColor(0, 4, "#ff0000", 0xFFFF0000.toInt()), row = 3, cell = 4))

    @Test
    fun `colors survive the round trip`() {
        for (argb in listOf(0xFFFF0000, 0xFF00FF00, 0x800000FF, 0xFF7F7F7F, 0xFF000000, 0xFFFFFFFF, 0xFF1E90FF, 0x12FF0080, 0xFF010203)) {
            assertEquals(argb.toInt(), PickedColor.of(argb.toInt()).argb)
        }
        assertEquals(210f, PickedColor.of(0xFF0080FF.toInt()).hue, 0.5f)
    }

    @Test
    fun `what is chosen is written on release and keeps its form`() {
        open()
        assertEquals("#ff0000", picker.label)
        answer()
        picker.drag(picker.picked.copy(hue = 120f))
        assertTrue(core.log.isEmpty())
        picker.settle()
        answer()
        assertEquals(listOf("#00ff00"), core.log)
        picker.nextForm()
        assertEquals("rgb(00ff00)", core.text)
        assertEquals("rgb(00ff00)", picker.label)
        picker.restore()
        answer()
        assertEquals("rgb(ff0000)", core.text)
        assertEquals(listOf(7L, 7L, 7L), changed)
    }

    @Test
    fun `only the last choice counts`() {
        open()
        for (hue in listOf(60f, 180f, 240f)) {
            picker.drag(picker.picked.copy(hue = hue))
            picker.settle()
        }
        // Aún no se sabe cómo se escribe.
        picker.nextForm()
        answer()
        assertEquals(listOf("#0000ff"), core.log)
        // Sin cambios no se avisa.
        picker.settle()
        answer()
        assertEquals(listOf(7L), changed)
    }

    @Test
    fun `it follows its sample and closes when it is gone`() {
        open()
        answer()
        val place = { row: Int, cell: Int -> SuggestAnchor(cell * 10f, row * 20f, 20f) }
        picker.follow(500, place)
        assertEquals(SuggestAnchor(40f, 60f, 20f), picker.anchor)
        core.text = "otro"
        picker.settle()
        answer()
        assertFalse(picker.isOpen)
        assertNull(picker.anchor)
        open()
        picker.follow(50, place)
        assertFalse(picker.close())
        // Lo que se contesta después de cerrar no cambia nada.
        answer()
        assertTrue(core.log.isEmpty())
    }
}
