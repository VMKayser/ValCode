package dev.valcode.ide

import dev.valcode.ide.bridge.CoreMinimap
import dev.valcode.ide.ui.editor.SliderTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollStripTest {
    private val track = SliderTrack()

    @Test
    fun `the slider measures what is seen and reaches both ends`() {
        track.placeOnBar(viewSize = 1_000f, maxScroll = 3_000f, scroll = 0f, minSize = 28f)
        assertEquals(250f, track.size, 0.01f)
        assertEquals(0f, track.start, 0.01f)
        track.placeOnBar(viewSize = 1_000f, maxScroll = 3_000f, scroll = 3_000f, minSize = 28f)
        assertEquals(1_000f, track.end, 0.01f)
        // Moverlo todo lo que puede recorre el documento entero.
        assertEquals(3_000f, track.scrollFor(750f), 0.01f)
    }

    @Test
    fun `a huge file keeps a slider that can be grabbed`() {
        track.placeOnBar(viewSize = 1_000f, maxScroll = 4_000_000f, scroll = 4_000_000f, minSize = 28f)
        assertEquals(28f, track.size, 0.01f)
        assertEquals(1_000f, track.end, 0.01f)
    }

    @Test
    fun `nothing moves when everything fits`() {
        track.placeOnBar(viewSize = 1_000f, maxScroll = 0f, scroll = 0f, minSize = 28f)
        assertFalse(track.canMove)
        assertEquals(0f, track.scrollFor(100f), 0f)
        track.placeOnMinimap(viewHeight = 1_000f, maxScroll = 0f, scroll = 0f, lineHeight = 20f, rowHeight = 2f, firstRow = 0)
        assertEquals(0f, track.scrollFor(100f), 0f)
    }

    @Test
    fun `on the minimap it covers the rows on screen`() {
        // 50 filas a la vista de 300: en el minimapa caben 500, así que está quieto.
        track.placeOnMinimap(viewHeight = 1_000f, maxScroll = 5_500f, scroll = 2_000f, lineHeight = 20f, rowHeight = 2f, firstRow = 0)
        assertEquals(200f, track.start, 0.01f)
        assertEquals(100f, track.size, 0.01f)
        assertEquals(20f, track.scrollFor(2f), 0.01f)
        // De un archivo largo solo se ve una parte, y el control la recorre de arriba abajo.
        track.placeOnMinimap(viewHeight = 1_000f, maxScroll = 100_000f, scroll = 100_000f, lineHeight = 20f, rowHeight = 2f, firstRow = 4_550)
        assertEquals(1_000f, track.end, 0.01f)
        assertEquals(100_000f, track.scrollFor(900f), 1f)
    }

    @Test
    fun `the rows of the minimap are read as they came`() {
        val bytes = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put(1).put(3).putShort(0).put(4).put(60).putShort(0).putInt(0xFF112233.toInt())
        bytes.put(0).put(0).putShort(0).put(0).put(1).putShort(0)
        val rows = CoreMinimap(bytes.array().copyOf(20))
        // Se dibuja muchas veces con las mismas filas.
        repeat(2) {
            rows.rewind()
            assertTrue(rows.nextRow())
            rows.nextRun()
            assertEquals(listOf(1, 3, 4, 60, 0xFF112233.toInt()), listOf(rows.runs, rows.gitMarker, rows.column, rows.length, rows.argb))
            assertTrue(rows.nextRow() && rows.runs == 0 && rows.nextRow() && rows.gitMarker == 1)
            assertFalse(rows.nextRow())
        }
    }
}
