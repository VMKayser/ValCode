package dev.valcode.ide

import dev.valcode.ide.bridge.CoreOutlineItem
import dev.valcode.ide.ui.workbench.OutlineOrder
import dev.valcode.ide.ui.workbench.outlineNodeAt
import dev.valcode.ide.ui.workbench.outlineParents
import dev.valcode.ide.ui.workbench.outlineRows
import dev.valcode.ide.ui.workbench.outlineTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutlineRowsTest {
    private fun item(name: String, depth: Int, lines: IntRange, icon: String = "symbol-method") =
        CoreOutlineItem(name, icon = icon, depth = depth, startLine = lines.first, endLine = lines.last, line = lines.first, colUtf16 = 0)

    private val tree = outlineTree(
        listOf(
            item("Motor", 0, 0..9, "symbol-class"),
            item("parar", 1, 1..3),
            item("dentro", 2, 2..2, "symbol-variable"),
            item("Arrancar", 1, 4..6),
            item("parar", 1, 7..8),
            item("ayuda", 0, 11..12, "symbol-function"),
        ),
    )

    private fun names(collapsed: Set<String> = emptySet(), order: OutlineOrder = OutlineOrder.POSITION) =
        outlineRows(tree, collapsed, order).map { it.item.name }

    @Test
    fun rowsFollowTheTreeAndItsOrder() {
        assertEquals(listOf("Motor", "parar", "dentro", "Arrancar", "parar", "ayuda"), names())
        assertEquals(listOf("ayuda", "Motor", "Arrancar", "parar", "dentro", "parar"), names(order = OutlineOrder.NAME))
        assertEquals(listOf("Motor", "Arrancar", "parar", "dentro", "parar", "ayuda"), names(order = OutlineOrder.CATEGORY))
        assertEquals(6, outlineRows(tree, emptySet(), OutlineOrder.POSITION).map { it.key }.toSet().size)
    }

    @Test
    fun foldingHidesWhatIsInside() {
        val parents = outlineParents(tree)
        assertEquals(2, parents.size)
        assertEquals(listOf("Motor", "ayuda"), names(collapsed = parents))
        assertEquals(listOf("Motor", "parar", "Arrancar", "parar", "ayuda"), names(collapsed = setOf(tree[0].children[0].key)))
    }

    @Test
    fun theCursorIsInTheInnermostOne() {
        assertEquals("dentro", outlineNodeAt(tree, 2)?.item?.name)
        assertEquals(listOf("Motor", "parar"), outlineNodeAt(tree, 2)?.ancestors()?.map { it.item.name })
        assertEquals("Motor", outlineNodeAt(tree, 9)?.item?.name)
        assertNull(outlineNodeAt(tree, 10))
    }
}
