package dev.valcode.ide

import androidx.compose.ui.graphics.Color
import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreComparedRow
import dev.valcode.ide.bridge.CoreComparedRows
import dev.valcode.ide.bridge.CoreComparedText
import dev.valcode.ide.bridge.CoreComparison
import dev.valcode.ide.bridge.CoreStyledSpan
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.ui.workbench.COMPARED_CHUNK
import dev.valcode.ide.ui.workbench.ComparisonRows
import dev.valcode.ide.ui.workbench.nextChange
import dev.valcode.ide.ui.workbench.styled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ComparisonRowsTest {
    private class FakeCore(private val base: ValCodeCoreClient = WorkbenchStateTest.FakeCoreClient()) : ValCodeCoreClient by base {
        var opened = 0L
        val closed = mutableListOf<Long>()
        val asked = mutableListOf<Int>()
        var pending = 0

        override fun openComparison(workspaceRoot: String, source: CoreCompareSource) =
            CoreComparison(++opened, "a", "b", 2_000, 2_000, listOf(5), listOf(5), 1, 1)

        override fun comparedRows(id: Long, firstRow: Int, count: Int, inline: Boolean): CoreComparedRows {
            asked += firstRow / COMPARED_CHUNK
            val rows = List(count) { CoreComparedRow(false, firstRow + it, firstRow + it, null, CoreComparedText("x", emptyList(), emptyList())) }
            return CoreComparedRows(rows, isHighlightPending = pending-- > 0)
        }

        override fun closeComparison(id: Long) { closed += id }
    }

    private val core = FakeCore()
    private val rows = ComparisonRows(core, Runnable::run, Runnable::run)
    private val source = CoreCompareSource.Disk(1)

    @Test
    fun `only the rows around the screen are kept`() {
        rows.load("/ws", source)
        rows.show(0..40, inline = true, theme = "Dark Modern")
        assertEquals(listOf(0, 1), core.asked)
        assertEquals(3, rows.row(3, inline = true)!!.rightLine)
        assertNull(rows.row(3, inline = false))
        rows.show(1_300..1_340, inline = true, theme = "Dark Modern")
        assertNotNull(rows.row(1_310, inline = true))
        assertNull(rows.row(3, inline = true))
        // Al volver se piden de nuevo.
        rows.show(0..40, inline = true, theme = "Dark Modern")
        assertNotNull(rows.row(3, inline = true))
    }

    @Test
    fun `comparing again replaces the old one and closing frees it`() {
        rows.load("/ws", source)
        rows.show(0..10, inline = true, theme = "Dark Modern")
        rows.load("/ws", source)
        assertEquals(listOf(1L), core.closed)
        assertNull(rows.row(0, inline = true))
        rows.close()
        rows.load("/ws", source)
        assertEquals(listOf(1L, 2L, 3L), core.closed)
    }

    @Test
    fun `rows are asked again until they have all their colours`() {
        core.pending = 2
        rows.load("/ws", source)
        rows.show(0..10, inline = false, theme = "Dark Modern")
        assertEquals(3, core.asked.count { it == 0 })
    }

    @Test
    fun `another theme brings the rows again with its colours`() {
        rows.load("/ws", source)
        rows.show(0..10, inline = true, theme = "Dark Modern")
        rows.show(0..12, inline = true, theme = "Dark Modern")
        assertEquals(listOf(0, 1), core.asked)
        rows.show(0..12, inline = true, theme = "Light Modern")
        assertEquals(listOf(0, 1, 0, 1), core.asked)
        // Mientras llegan, siguen las de antes.
        assertNotNull(rows.row(3, inline = true))
    }

    @Test
    fun `tabs open to their stop and the colours follow`() {
        val span = CoreStyledSpan(1, 3, 0xFF112233.toInt(), 0, 1)
        val shown = CoreComparedText("\tif\tx", listOf(span), listOf(4..4)).styled(4, Color.Red)
        assertEquals("    if  x", shown.text)
        assertEquals(listOf(4 to 6, 8 to 9), shown.spanStyles.map { it.start to it.end })
    }

    @Test
    fun `jumping between changes goes round`() {
        val changes = listOf(5, 40, 90)
        assertEquals(40, nextChange(changes, 5, forward = true))
        assertEquals(5, nextChange(changes, 90, forward = true))
        assertEquals(90, nextChange(changes, 3, forward = false))
        assertNull(nextChange(emptyList(), 3, forward = true))
    }
}
