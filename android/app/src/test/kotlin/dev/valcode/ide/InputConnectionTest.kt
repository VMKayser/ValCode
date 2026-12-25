package dev.valcode.ide

import android.view.KeyEvent
import android.view.View
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreTextAroundCursor
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.rust.ValCodeException
import dev.valcode.ide.ui.editor.ValCodeInputConnection
import dev.valcode.ide.ui.editor.isTypingKey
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
    fun everythingThatChangesTheTextTakesTheSameWay() {
        fun isTyping(keyCode: Int, unicode: Char? = null, ctrl: Boolean = false, meta: Boolean = false) =
            isTypingKey(keyCode, unicode?.code ?: 0, ctrl, meta)
        assertTrue(isTyping(KeyEvent.KEYCODE_A, 'a'))
        // Con AltGr en un teclado español.
        assertTrue(isTyping(KeyEvent.KEYCODE_2, '@'))
        assertTrue(isTypingKey(KeyEvent.KEYCODE_LEFT_BRACKET, 0x80000000.toInt() or '´'.code, ctrl = false, meta = false))
        for (key in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_TAB)) assertTrue(isTyping(key))
        for (key in listOf(KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_F3)) assertFalse(isTyping(key))
        assertFalse(isTyping(KeyEvent.KEYCODE_A, 'a', ctrl = true))
        assertFalse(isTyping(KeyEvent.KEYCODE_A, 'a', meta = true))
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
