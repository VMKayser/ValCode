package dev.valcode.ide

import android.view.View
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreTextAroundCursor
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.rust.ValCodeException
import dev.valcode.ide.ui.editor.ValCodeInputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** El teclado sigue hablándole al editor un momento después de cerrarse la pestaña. */
class InputConnectionTest {
    private class OpenDocuments(
        val open: MutableSet<Long>,
        base: ValCodeCoreClient = WorkbenchStateTest.FakeCoreClient(),
    ) : ValCodeCoreClient by base {
        val applied = mutableListOf<Pair<Long, CoreEditorAction>>()

        override fun applyAction(docId: Long, action: CoreEditorAction): Long {
            if (docId !in open) throw ValCodeException.DocumentNotFound(docId.toString())
            applied += docId to action
            return 1L
        }

        override fun getTextAroundCursor(docId: Long, maxUtf16: Int): CoreTextAroundCursor {
            if (docId !in open) throw ValCodeException.DocumentNotFound(docId.toString())
            return CoreTextAroundCursor("antes", "después")
        }
    }

    private var redraws = 0

    private fun connect(core: OpenDocuments, docId: Long?) = ValCodeInputConnection(
        targetView = View(null),
        coreClient = core,
        docId = docId,
        apply = { id, action -> core.applyAction(id, action) },
        onAfterMutation = { redraws++ },
    )

    @Test
    fun keyboardCanTalkToAClosedDocument() {
        val core = OpenDocuments(mutableSetOf(5L))
        val keyboard = connect(core, 5L)
        assertTrue(keyboard.setComposingText("hola", 1))
        core.open.clear()
        redraws = 0

        assertTrue(keyboard.finishComposingText())
        assertFalse(keyboard.commitText("x", 1))
        assertFalse(keyboard.setComposingText("x", 1))
        assertFalse(keyboard.deleteSurroundingText(1, 1))
        assertEquals("", keyboard.getTextBeforeCursor(10, 0))
        assertEquals("", keyboard.getTextAfterCursor(10, 0))
        assertEquals(1, core.applied.size)
        assertEquals(0, redraws)
    }

    @Test
    fun wordInProgressEndsInItsOwnDocument() {
        val core = OpenDocuments(mutableSetOf(1L, 2L))
        val first = connect(core, 1L)
        first.setComposingText("hola", 1)
        val second = connect(core, 2L)
        first.finishComposingText()
        second.setComposingText("x", 1)

        assertEquals(listOf(1L, 1L, 2L), core.applied.map { it.first })
        assertEquals(CoreEditorAction.FinishComposing, core.applied[1].second)
    }

    @Test
    fun withoutDocumentNothingHappens() {
        val core = OpenDocuments(mutableSetOf())
        val keyboard = connect(core, null)
        assertTrue(keyboard.finishComposingText())
        assertFalse(keyboard.commitText("x", 1))
        assertTrue(core.applied.isEmpty())
    }
}
