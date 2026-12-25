package dev.valcode.ide

import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.session.SavedSession
import dev.valcode.ide.session.SessionManager
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val project by lazy { tmp.newFolder("proyecto") }
    private val sessionDir by lazy { File(tmp.root, "session") }

    private fun file(name: String, text: String) = File(project, name).apply { writeText(text) }.absolutePath

    private fun emptyState(controller: WorkbenchController): WorkbenchUiState =
        controller.initialState(project.absolutePath, null, openStarterFile = false)

    /** Como si Android hubiera matado el proceso: motor, controlador y gestor nuevos. */
    private fun relaunch(tag: String = "p2"): Triple<MemoryCoreClient, SessionManager, WorkbenchController> {
        val core = MemoryCoreClient()
        return Triple(core, SessionManager(core, sessionDir, tag), WorkbenchController(core))
    }

    private fun sync(controller: WorkbenchController, core: MemoryCoreClient, state: WorkbenchUiState, docId: Long) =
        controller.syncMetaAcrossPanes(state, core.getDocumentMeta(docId))

    @Test
    fun `los cambios sin guardar sobreviven a la muerte del proceso`() {
        val (core, manager, controller) = relaunch("p1")
        val saved = file("guardado.txt", "igual")
        val edited = file("editado.txt", "original")
        var state = controller.openFile(emptyState(controller), saved)
        state = controller.openFile(state, edited)
        val editedId = state.activeTab()!!.docId
        core.type(editedId, "cambiado")
        state = sync(controller, core, state, editedId)
        state = controller.run(state, KeyCommand.NEW_UNTITLED_FILE)
        val untitledId = state.activeTab()!!.docId
        core.type(untitledId, "borrador")
        state = sync(controller, core, state, untitledId)
        core.jumpToLocation(editedId, 4, 1)
        core.jumpToLocation(untitledId, 2, 6)
        core.applyAction(editedId, CoreEditorAction.ToggleWordWrap)
        state = sync(controller, core, state, editedId)
        manager.persist(state, topLines = mapOf((1 to editedId) to 30))

        val (core2, manager2, controller2) = relaunch()
        val session = manager2.load()!!
        val restored = manager2.restore(controller2, emptyState(controller2), session)

        val tabs = restored.state.primaryPane.tabs
        assertEquals(3, tabs.size)
        assertEquals(listOf(false, true, true), tabs.map { it.isDirty })
        assertEquals(listOf("igual", "cambiado", "borrador"), tabs.map { core2.docs.getValue(it.docId).text })
        assertEquals("original", File(edited).readText())
        assertNull(tabs[2].path)
        assertEquals(tabs[2].docId, restored.state.activeTab()?.docId)
        assertEquals(3 to 7, restored.state.cursorLine to restored.state.cursorCol)
        assertEquals(listOf(0 to 0, 4 to 1, 2 to 6), tabs.map { core2.cursorPosition(it.docId)!!.run { line to colUtf16 } })
        assertEquals(listOf(false, true, false), tabs.map { it.wordWrap })
        assertEquals(listOf(0, 30, 0), tabs.map { restored.topLines[1 to it.docId] })
        assertNull(restored.pendingTermux)
    }

    @Test
    fun `si otra app cambio el archivo se pregunta antes de pisarlo`() {
        val (core, manager, controller) = relaunch("p1")
        val path = file("notas.txt", "v1")
        File(path).setLastModified(1_000_000_000_000)
        var state = controller.openFile(emptyState(controller), path)
        val id = state.activeTab()!!.docId
        core.type(id, "mis cambios")
        state = sync(controller, core, state, id)
        manager.persist(state)
        File(path).writeText("cambio ajeno")
        File(path).setLastModified(1_000_000_060_000)

        val (core2, manager2, controller2) = relaunch()
        val restored = manager2.restore(controller2, emptyState(controller2), manager2.load()!!).state
        val tab = restored.activeTab()!!
        assertEquals(path, tab.path)
        assertEquals("mis cambios", core2.docs.getValue(tab.docId).text)

        val asked = controller2.run(restored, KeyCommand.SAVE)
        assertEquals(WorkbenchOverlay.FileConflictDialog(tab.docId, "notas.txt"), asked.overlay)
        assertTrue(tab.docId in asked.askedConflicts)
        assertEquals("cambio ajeno", File(path).readText())

        core2.overwriteDocument(tab.docId)
        val settled = controller2.conflictSettled(asked, tab.docId)
        assertFalse(settled.activeTab()!!.isDirty)
        assertTrue(settled.askedConflicts.isEmpty())
        assertEquals("mis cambios", File(path).readText())
    }

    @Test
    fun `lo de Termux queda pendiente y no se pierde si se vuelve a cerrar sin conectar`() {
        val (core, manager, controller) = relaunch("p1")
        val home = "/data/data/com.termux/files/home/app"
        val clean = core.addRemote("$home/limpio.py", "a", 5)
        val dirty = core.addRemote("$home/sucio.py", "b", 9)
        core.type(dirty.docId, "b editado")
        var state = emptyState(controller).copy(workspaceRoot = home, isTermuxWorkspace = true, expandedDirs = setOf(home))
        state = controller.showDocument(state, clean)
        state = controller.showDocument(state, core.getDocumentMeta(dirty.docId))
        manager.persist(state)

        val (core2, manager2, controller2) = relaunch()
        val restored = manager2.restore(controller2, emptyState(controller2), manager2.load()!!)
        assertEquals(listOf("sucio.py"), restored.state.primaryPane.tabs.map { it.title })
        val doc = core2.docs.getValue(restored.state.activeTab()!!.docId)
        assertTrue(doc.isRemote)
        assertEquals(9L, doc.mtimeNs)
        assertEquals(home, restored.pendingTermux?.workspaceRoot)
        assertEquals(listOf("$home/limpio.py"), restored.pendingTermux?.tabs?.map { it.path })

        manager2.persist(restored.state, restored.pendingTermux)
        val again = manager2.load()!!
        assertTrue(again.isTermuxWorkspace)
        assertEquals(home, again.workspaceRoot)
        assertEquals(setOf("limpio.py", "sucio.py"), again.allTabs().map { it.title }.toSet())

        // Tercer arranque: los identificadores vuelven a empezar y no deben confundirse.
        val (core3, manager3, controller3) = relaunch("p3")
        val third = manager3.restore(controller3, emptyState(controller3), again)
        assertEquals("b editado", core3.docs.getValue(third.state.activeTab()!!.docId).text)
        assertEquals(listOf("$home/limpio.py"), third.pendingTermux?.tabs?.map { it.path })
    }

    @Test
    fun `la pestana de Termux que se usaba vuelve a ser la activa`() {
        val (core, manager, controller) = relaunch("p1")
        val home = "/data/data/com.termux/files/home/app"
        var state = emptyState(controller).copy(workspaceRoot = home, isTermuxWorkspace = true)
        val used = core.addRemote("$home/uno.py", "a", 5)
        state = controller.showDocument(state, core.addRemote("$home/otro.py", "b", 5))
        state = controller.selectTab(controller.showDocument(state, used), 1, used.docId)
        state = controller.selectTab(controller.showDocument(state, core.addRemote("$home/dos.py", "c", 5)), 1, used.docId)
        core.jumpToLocation(used.docId, 8, 2)
        manager.persist(state)

        val (_, manager2, controller2) = relaunch()
        val restored = manager2.restore(controller2, emptyState(controller2), manager2.load()!!)
        // Sin conectar, guardar otra vez no lo olvida.
        manager2.persist(restored.state, restored.pendingTermux)
        val pending = manager2.restore(controller2, emptyState(controller2), manager2.load()!!).pendingTermux!!
        val active = pending.tabs.single { it.docKey == pending.activeDocKey }
        assertEquals(Triple("uno.py", 8, 2), Triple(active.title, active.line, active.colUtf16))
    }

    @Test
    fun `un archivo del equipo no se queda en el sitio de la pestana de Termux que se usaba`() {
        val (core, manager, controller) = relaunch("p1")
        val used = core.addRemote("/data/data/com.termux/files/home/app/uno.py", "a", 5)
        val state = controller.openFile(emptyState(controller), file("local.txt", "x"))
        manager.persist(controller.showDocument(state, used))

        val (core2, manager2, controller2) = relaunch()
        val first = manager2.restore(controller2, emptyState(controller2), manager2.load()!!)
        manager2.persist(first.state, first.pendingTermux)
        val restored = manager2.restore(controller2, emptyState(controller2), manager2.load()!!)
        val pending = restored.pendingTermux!!
        val shown = restored.state.activeTab()!!
        assertEquals("local.txt", shown.title)
        assertEquals("uno.py", pending.tabs.single { it.docKey == pending.activeDocKey }.title)
        assertTrue(manager2.isWaiting(pending, shown))

        // Si mientras tanto se escribe en él, ya no se le cambia a nadie la pestaña de delante.
        core2.jumpToLocation(shown.docId, 0, 1)
        assertFalse(manager2.isWaiting(pending, shown))
        manager2.persist(restored.state, pending)
        assertEquals("local.txt", manager2.load()!!.run { primary.tabs.single { it.docKey == primary.activeDocKey } }.title)
    }

    @Test
    fun `las copias que ya no hacen falta se borran`() {
        val (core, manager, controller) = relaunch("p1")
        var state = controller.openFile(emptyState(controller), file("a.txt", "a"))
        val id = state.activeTab()!!.docId
        core.type(id, "b")
        state = sync(controller, core, state, id)
        manager.persist(state)
        assertEquals(1, sessionDir.listFiles()!!.count { it.name.endsWith(".bak") })
        core.saveDocument(id)
        manager.persist(sync(controller, core, state, id))
        assertEquals(0, sessionDir.listFiles()!!.count { it.name.endsWith(".bak") })
    }

    @Test
    fun `el editor dividido y el mismo archivo en los dos lados vuelven igual`() {
        val (_, manager, controller) = relaunch("p1")
        val a = file("a.txt", "a")
        val b = file("b.txt", "b")
        var state = controller.openFile(emptyState(controller), a)
        state = controller.toggleSplitEditor(state)
        state = controller.openFile(controller.focusPane(state, 2), b)
        manager.persist(state)

        val (_, manager2, controller2) = relaunch()
        val restored = manager2.restore(controller2, emptyState(controller2), manager2.load()!!).state
        assertEquals(listOf("a.txt"), restored.primaryPane.tabs.map { it.title })
        assertNotNull(restored.secondaryPane)
        assertEquals("b.txt", restored.secondaryPane!!.activeTab()?.title)
        assertEquals(2, restored.focusedPaneId)
        val shared = restored.secondaryPane!!.tabs.find { it.title == "a.txt" }
        if (shared != null) assertEquals(restored.primaryPane.tabs.first().docId, shared.docId)
    }

    @Test
    fun `una sesion danada se ignora`() {
        assertNull(SavedSession.fromJson("{ esto no es json"))
        assertNull(SavedSession.fromJson("""{"version": 99, "workspaceRoot": "/x"}"""))
        val (_, manager, _) = relaunch()
        assertNull(manager.load())
        val session = SavedSession(workspaceRoot = "/x", expandedDirs = listOf("/x", "/x/src"), usedCommands = listOf("save", "ext:a.b"))
        assertEquals(session, SavedSession.fromJson(session.toJson()))
        assertFalse(session.isTermuxWorkspace)
    }
}
