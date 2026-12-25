package dev.valcode.ide

import dev.valcode.ide.bridge.CoreCodeAction
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreLensOutcome
import dev.valcode.ide.bridge.CoreReference
import dev.valcode.ide.bridge.CoreSignature
import dev.valcode.ide.bridge.CoreSignatureHelp
import dev.valcode.ide.bridge.CoreWorkspaceChange
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.code.CodeHelp
import dev.valcode.ide.code.LateAnswers
import dev.valcode.ide.ui.editor.CodeHelpController
import dev.valcode.ide.ui.editor.SuggestAnchor
import dev.valcode.ide.ui.overlays.codeActionItems
import dev.valcode.ide.ui.overlays.referenceItems
import dev.valcode.ide.ui.overlays.renameItems
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeHelpTest {
    /** Un servidor de lenguaje de mentira: contesta lo que toque. */
    private class FakeServer(private val base: ValCodeCoreClient = WorkbenchStateTest.FakeCoreClient()) : ValCodeCoreClient by base {
        var references: List<CoreReference> = emptyList()
        var actions: List<CoreCodeAction> = emptyList()
        var signature: CoreSignatureHelp? = null
        var failure: String? = null
        var outcome: CoreLensOutcome? = null
        var isAnswering = true
        var isStillUseful = true
        val log = mutableListOf<String>()

        override fun lspReferences(docId: Long) = failure?.let { error(it) } ?: references
        override fun lspRenameTarget(docId: Long) = "total"
        override fun lspRename(docId: Long, newName: String): CoreWorkspaceChange {
            log += "rename $newName"
            return CoreWorkspaceChange(files = 2, changes = 3, documents = listOf(docId))
        }
        override fun lspCodeActions(docId: Long, byHand: Boolean) = actions
        override fun lspApplyCodeAction(docId: Long, index: Int): CoreWorkspaceChange {
            log += "apply $index"
            return CoreWorkspaceChange(files = 1, changes = 1, documents = listOf(docId))
        }
        override fun signatureOpens(docId: Long, typed: String) = typed == "("
        override fun lspSignatureHelp(docId: Long) = signature
        override fun runCodeLens(docId: Long, lens: Long): CoreLensOutcome? {
            log += "lens $docId $lens"
            return outcome
        }
        override fun fetchCodeLenses(docId: Long, lines: IntRange): Boolean {
            log += "fetch $lines"
            return isAnswering
        }
        override fun showCodeLenses(docId: Long) = isStillUseful
    }

    private class FakeHost(override var state: WorkbenchUiState?) : CodeHelp.Host {
        val jumps = mutableListOf<String>()
        val changed = mutableListOf<Long>()
        val calls = mutableListOf<String>()
        override fun jumpTo(path: String, line: Int, colUtf16: Int) { jumps += "$path:$line:$colUtf16" }
        override fun documentsChanged(ids: List<Long>) { changed += ids }
        override fun run(call: CoreExtensionCall) { calls += call.command }
        override fun runInTerminal(command: String, folder: String) { calls += "$folder> $command" }
    }

    private val server = FakeServer()
    private val workbench = WorkbenchController(server)
    private val host = FakeHost(workbench.openFile(workbench.initialState("/ws", null, openStarterFile = false), "/ws/a.rs"))
    private val waiting = ArrayDeque<Runnable>()
    private val help = CodeHelp(server, workbench, { waiting += it }, Runnable::run, host)
    private val state get() = host.state!!

    private fun answer() {
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
    }

    private fun place(file: String, line: Int) = CoreReference("/ws/$file", file, line, 4, "let total = 1;", 4, 9)

    @Test
    fun `a single use is opened and several are listed by file`() {
        server.references = listOf(place("a.rs", 2))
        help.findReferences()
        assertNotNull(state.statusMessage)
        answer()
        assertEquals(listOf("/ws/a.rs:2:4"), host.jumps)
        assertNull(state.statusMessage)

        server.references = listOf(place("a.rs", 2), place("b.rs", 0))
        help.findReferences()
        answer()
        val listed = state.overlay as WorkbenchOverlay.References
        val items = referenceItems(listed, help)
        assertEquals(listOf("a.rs" to "3", "b.rs" to "1"), items.map { it.group to it.detail })
        assertEquals(listOf(4 until 9), items[0].matches)
        assertEquals(listOf("b.rs"), referenceItems(listed.copy(query = "b.rs"), help).map { it.group })
        items[1].onPick()
        assertEquals("/ws/b.rs:0:4", host.jumps.last())
        assertEquals(WorkbenchOverlay.None, state.overlay)
    }

    @Test
    fun `a lens does what it offers, wherever the cursor is`() {
        fun run(outcome: CoreLensOutcome?) {
            server.outcome = outcome
            help.runLens(docId = 77, lens = 3)
            answer()
        }
        run(null)
        run(CoreLensOutcome.References(listOf(place("a.rs", 2), place("b.rs", 0))))
        assertEquals(2, (state.overlay as WorkbenchOverlay.References).places.size)
        run(CoreLensOutcome.References(listOf(place("b.rs", 0))))
        assertEquals(listOf("/ws/b.rs:0:4"), host.jumps)
        run(CoreLensOutcome.Terminal("cargo test", "/ws"))
        run(CoreLensOutcome.Extension(CoreExtensionCall("mia.orden")))
        run(CoreLensOutcome.Changed(CoreWorkspaceChange(files = 1, changes = 1, documents = listOf(77))))
        assertEquals(listOf("/ws> cargo test", "mia.orden"), host.calls)
        assertEquals(listOf(77L), host.changed)
        assertEquals(List(6) { "lens 77 3" }, server.log)
    }

    @Test
    fun `lenses are asked for once the text rests, and again if it changed meanwhile`() {
        val timers = ArrayDeque<() -> Unit>()
        val shown = mutableListOf<Long>()
        val lenses = LateAnswers(server::fetchCodeLenses, server::showCodeLenses, { waiting += it }, Runnable::run, { timers += it }, { shown += it })
        fun rest() {
            while (timers.isNotEmpty()) timers.removeFirst()()
        }
        lenses.need(1, version = 1, lines = 0..9)
        lenses.need(1, version = 1, lines = 5..14)
        lenses.need(1, version = 2, lines = 5..14)
        assertEquals(2, timers.size)
        rest()
        // Mientras contestan se sigue escribiendo.
        lenses.need(1, version = 3, lines = 6..15)
        assertTrue(timers.isEmpty())
        server.isStillUseful = false
        answer()
        assertEquals(listOf("fetch 5..14"), server.log)
        assertTrue(shown.isEmpty())
        server.isStillUseful = true
        rest()
        answer()
        assertEquals(listOf("fetch 5..14", "fetch 6..15"), server.log)
        assertEquals(listOf(1L), shown)
        server.isAnswering = false
        lenses.need(1, version = 3, lines = 6..15)
        rest()
        answer()
        assertEquals(3, server.log.size)
        assertEquals(1, shown.size)
        assertTrue(timers.isEmpty())
    }

    @Test
    fun `renaming starts from the current name and only runs with another one`() {
        help.askNewName()
        answer()
        val asked = state.overlay as WorkbenchOverlay.RenameSymbol
        assertEquals("total", asked.input)
        assertTrue(renameItems(asked, help).isEmpty())
        assertTrue(renameItems(asked.copy(name = "  "), help).isEmpty())
        renameItems(asked.copy(name = " suma "), help).single().onPick()
        answer()
        assertEquals(listOf("rename suma"), server.log)
        assertEquals(1, host.changed.size)
        assertEquals("«total» ahora es «suma»: 3 cambios en 2 archivos", state.statusMessage)
    }

    @Test
    fun `fixes go first and keep their place in what the server offered`() {
        server.actions = listOf(
            CoreCodeAction("Extraer función", "refactor.extract"),
            CoreCodeAction("Importar HashMap", "quickfix"),
        )
        help.openFixes()
        answer()
        val items = codeActionItems(state.overlay as WorkbenchOverlay.CodeActions, help)
        assertEquals(listOf("Importar HashMap", "Extraer función"), items.map { it.label })
        items[0].onPick()
        answer()
        assertEquals(listOf("apply 1"), server.log)

        server.actions = emptyList()
        help.openFixes()
        answer()
        assertEquals(WorkbenchOverlay.None, state.overlay)
    }

    @Test
    fun `only the last request is answered and failures are explained`() {
        server.references = listOf(place("a.rs", 2))
        help.findReferences()
        server.failure = "No hay servidor"
        help.findReferences()
        answer()
        assertTrue(host.jumps.isEmpty())
        assertEquals("No hay servidor", state.statusMessage)
    }

    // --- Lo que aparece solo mientras se escribe ---

    private val hints = CodeHelpController(server, { waiting += it }, Runnable::run)
    private fun signatures(vararg labels: String) = CoreSignatureHelp(labels.map { CoreSignature(it, 0, 1) }, active = 0)
    private fun type(text: String) = hints.afterAction(1, CoreEditorAction.TypeText(text, 1))
    private fun arrow(dir: CoreMoveDir) = hints.takes(CoreEditorAction.MoveCursor(dir, extend = false, byWord = false))

    @Test
    fun `parameters open with a parenthesis and follow the call`() {
        server.signature = signatures("suma(a, b)")
        type("x")
        assertTrue(waiting.isEmpty())
        type("(")
        answer()
        assertEquals("suma(a, b)", hints.signature?.label)
        // Con una sola forma, las flechas son del editor.
        assertFalse(arrow(CoreMoveDir.DOWN))

        server.signature = null
        type(")")
        answer()
        assertFalse(hints.isOpen)
        assertFalse(hints.close())
    }

    @Test
    fun `the form chosen by hand stays while writing the same call`() {
        server.signature = signatures("suma(a)", "suma(a, b)")
        type("(")
        answer()
        assertTrue(arrow(CoreMoveDir.DOWN))
        type("1")
        type(",")
        // Aún no contestó lo primero: se pregunta una vez más, no dos.
        assertEquals(1, waiting.size)
        answer()
        assertEquals("suma(a, b)", hints.signature?.label)
        assertTrue(arrow(CoreMoveDir.DOWN))
        assertEquals("suma(a)", hints.signature?.label)
    }

    @Test
    fun `an answer that arrives after closing is dropped`() {
        server.signature = signatures("suma(a)")
        type("(")
        hints.close()
        answer()
        assertNull(hints.help)
    }

    @Test
    fun `the bulb only shows for fixes and goes away when the cursor moves`() {
        val cursor = SuggestAnchor(10f, 20f, 30f)
        server.actions = listOf(CoreCodeAction("Extraer función", "refactor.extract"))
        hints.lookForFix(1)
        answer()
        hints.follow(cursor, 500)
        assertNull(hints.fixAt)

        server.actions = listOf(CoreCodeAction("Importar HashMap", "quickfix"))
        hints.lookForFix(1)
        answer()
        hints.follow(cursor, 500)
        assertNotNull(hints.fixAt)

        hints.lookForFix(1)
        hints.forgetFix()
        answer()
        assertNull(hints.fixAt)
        assertFalse(hints.hasFix)
    }
}
