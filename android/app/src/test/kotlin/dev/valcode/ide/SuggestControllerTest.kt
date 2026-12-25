package dev.valcode.ide

import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.bridge.CoreSuggestion
import dev.valcode.ide.bridge.CoreSuggestionOutcome
import dev.valcode.ide.bridge.CoreSuggestions
import dev.valcode.ide.ui.editor.SuggestAnchor
import dev.valcode.ide.ui.editor.SuggestController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class SuggestControllerTest {
    private val core = WorkbenchStateTest.FakeCoreClient()
    private val waiting = ArrayDeque<Runnable>()
    private val controller = SuggestController(core, worker = { waiting += it }, ui = Executor(Runnable::run))

    private fun suggestions(vararg labels: String, needsServer: Boolean = false) =
        CoreSuggestions(labels.map { CoreSuggestion(it, "symbol-text") }, needsServer = needsServer, wordCells = 2)

    private fun type(text: String) {
        val action = CoreEditorAction.TypeText(text, 1)
        if (!controller.takes(action)) controller.afterAction(1, action)
    }

    private fun move(dir: CoreMoveDir) = controller.takes(CoreEditorAction.MoveCursor(dir, extend = false, byWord = false))

    @Test
    fun arrowsMoveThroughTheListOnlyWhileItIsOpen() {
        assertFalse(move(CoreMoveDir.DOWN))
        core.suggestions = suggestions("uno", "dos", "tres")
        type("u")
        assertTrue(move(CoreMoveDir.UP))
        assertEquals(2, controller.selected)
        assertTrue(move(CoreMoveDir.DOWN))
        assertEquals(0, controller.selected)
        assertFalse(move(CoreMoveDir.LEFT))

        type("\n")
        assertEquals("accept 0", core.suggestLog.last())
        assertFalse(controller.isOpen)
        assertFalse(controller.close())
    }

    @Test
    fun enterWritesALineWhenItDoesNotAccept() {
        core.suggestions = suggestions("uno")
        core.suggestionOutcome = CoreSuggestionOutcome.REJECTED
        type("u")
        assertFalse(controller.takes(CoreEditorAction.TypeText("\n", 1)))
        assertFalse(controller.isOpen)
    }

    @Test
    fun theServerAnswerKeepsWhatWasChosen() {
        core.suggestions = suggestions("uno", "dos", needsServer = true)
        type("u")
        core.suggestions = suggestions("uno", "dos")
        type("n")
        assertEquals(1, waiting.size)
        move(CoreMoveDir.DOWN)
        core.serverSuggestions = suggestions("cero", "uno", "dos")
        waiting.removeFirst().run()
        assertEquals(2, controller.selected)
        assertFalse(controller.isAsking)

        // Lo que conteste para una lista ya cerrada no la vuelve a abrir.
        core.suggestions = suggestions("uno", needsServer = true)
        type("u")
        controller.close()
        waiting.removeFirst().run()
        assertFalse(controller.isOpen)
    }

    @Test
    fun aLateAnswerDoesNotHideWhatIsBeingTyped() {
        val screen = ArrayDeque<Runnable>()
        val controller = SuggestController(core, worker = { waiting += it }, ui = { screen += it })
        fun type(text: String) = controller.afterAction(1, CoreEditorAction.TypeText(text, 1))
        core.suggestions = suggestions("fin", needsServer = true)
        type("f")
        core.serverSuggestions = suggestions("fill", "flat", "fin")
        waiting.removeFirst().run()
        // El servidor ya contestó, pero su lista aún no se ha enseñado.
        core.suggestions = suggestions("fill", "fin")
        type("i")
        screen.removeFirst().run()
        assertEquals(listOf("fill", "fin"), controller.items?.map { it.label })
        assertFalse(controller.isAsking)
    }

    @Test
    fun askingByHandSaysWhenThereAreNone() {
        type("u")
        assertFalse(controller.isOpen)
        controller.invoke(1)
        assertTrue(controller.isOpen && controller.saysWhyEmpty && controller.items!!.isEmpty())
        type("a")
        assertFalse(controller.isOpen)

        core.suggestions = suggestions("uno")
        controller.invoke(1)
        assertNull(controller.details)
        controller.invoke(1)
        assertNotNull(controller.details)
        controller.follow(SuggestAnchor(0f, 900f, 20f), editorHeight = 600)
        assertFalse(controller.isOpen)
    }

    @Test
    fun theServerIsAskedForTheRestOfASuggestion() {
        val pending = CoreSuggestions(listOf("uno", "dos", "tres").map { CoreSuggestion(it, "symbol-class", needsServer = true) }, wordCells = 1)
        core.suggestions = pending
        type("u")
        controller.toggleDetails()
        assertEquals("detalle 0", controller.details?.detail)
        move(CoreMoveDir.DOWN)
        move(CoreMoveDir.DOWN)
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
        assertEquals("del servidor 2", controller.details?.detail)
        assertEquals(listOf("resolve 2"), core.suggestLog.filter { it.startsWith("resolve") })

        var redrawn = 0
        controller.onAccepted = { redrawn++ }
        core.suggestionOutcome = CoreSuggestionOutcome.NEEDS_SERVER
        assertTrue(controller.accept(0))
        assertEquals(1, redrawn)
        waiting.removeFirst().run()
        assertEquals(2, redrawn)
        assertEquals("finish", core.suggestLog.last())
    }
}
