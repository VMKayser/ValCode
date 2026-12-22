package dev.valcode.ide

import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnsavedChangesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val core = MemoryCoreClient()
    private val controller = WorkbenchController(core)

    private fun open(state: WorkbenchUiState, name: String, dirty: Boolean): WorkbenchUiState {
        val path = File(tmp.root, name).apply { writeText("x") }.absolutePath
        val opened = controller.openFile(state, path)
        val id = opened.activeTab()!!.docId
        if (dirty) core.type(id, "editado")
        return controller.syncMetaAcrossPanes(opened, core.getDocumentMeta(id))
    }

    private fun start() = controller.initialState(tmp.root.absolutePath, null, openStarterFile = false)

    @Test
    fun `cerrar una pestana con cambios pregunta y no la cierra`() {
        val state = open(start(), "a.txt", dirty = true)
        val id = state.activeTab()!!.docId
        val asked = controller.requestCloseTabs(state, 1, listOf(id))
        assertEquals(WorkbenchOverlay.ConfirmCloseDialog(1, listOf(id), listOf("a.txt")), asked.overlay)
        assertEquals(1, asked.primaryPane.tabs.size)
        assertTrue(core.closed.isEmpty())

        val discarded = controller.closeTabs(asked, 1, listOf(id))
        assertTrue(discarded.primaryPane.tabs.isEmpty())
        assertEquals(WorkbenchOverlay.None, discarded.overlay)
    }

    @Test
    fun `cerrar todas cierra las limpias y pregunta por el resto`() {
        var state = open(start(), "limpio.txt", dirty = false)
        state = open(state, "sucio.txt", dirty = true)
        val next = controller.run(state, KeyCommand.CLOSE_ALL_TABS)
        assertEquals(listOf("sucio.txt"), next.primaryPane.tabs.map { it.title })
        assertEquals(listOf("sucio.txt"), (next.overlay as WorkbenchOverlay.ConfirmCloseDialog).names)
    }

    @Test
    fun `quitar la division pasa las pestanas al primer editor`() {
        var state = open(start(), "a.txt", dirty = false)
        state = controller.focusPane(controller.toggleSplitEditor(state), 2)
        state = open(state, "b.txt", dirty = true)
        val merged = controller.toggleSplitEditor(state)
        assertNull(merged.secondaryPane)
        assertEquals(listOf("a.txt", "b.txt"), merged.primaryPane.tabs.map { it.title })
        assertTrue(merged.primaryPane.tabs.last().isDirty)
        assertTrue(core.closed.isEmpty())
    }

    @Test
    fun `guardar un archivo sin titulo pide nombre y no pisa los existentes`() {
        File(tmp.root, "ya-existe.txt").writeText("importante")
        var state = controller.run(start(), KeyCommand.NEW_UNTITLED_FILE)
        val id = state.activeTab()!!.docId
        core.type(id, "nuevo")
        state = controller.run(controller.syncMetaAcrossPanes(state, core.getDocumentMeta(id)), KeyCommand.SAVE)
        val dialog = state.overlay as WorkbenchOverlay.SaveAsDialog

        val refused = controller.saveAs(state, dialog, "ya-existe.txt")
        assertTrue((refused.overlay as WorkbenchOverlay.SaveAsDialog).error!!.contains("Ya existe"))
        assertEquals("importante", File(tmp.root, "ya-existe.txt").readText())
        for (bad in listOf("", "../fuera.txt", "a//b.txt")) {
            assertTrue(controller.saveAs(state, dialog, bad).overlay is WorkbenchOverlay.SaveAsDialog)
        }

        val saved = controller.saveAs(state, dialog, "sub/nuevo.txt")
        assertEquals(WorkbenchOverlay.None, saved.overlay)
        assertEquals("nuevo", File(tmp.root, "sub/nuevo.txt").readText())
        assertEquals("nuevo.txt" to false, saved.activeTab()!!.let { it.title to it.isDirty })
    }

    @Test
    fun `atras cierra de arriba hacia abajo y luego sale`() {
        var state = controller.applyWindowLayout(open(start(), "a.txt", dirty = false), sidebarAsDrawer = true)
        assertTrue(!controller.canNavigateSystemBack(state))
        state = controller.togglePanel(state)
        state = controller.toggleSidebar(state)
        state = controller.setOverlay(state, WorkbenchOverlay.LanguagePicker(""))
        state = controller.navigateSystemBack(state)
        assertEquals(WorkbenchOverlay.None, state.overlay)
        assertTrue(state.isSidebarVisible)
        state = controller.navigateSystemBack(state)
        assertTrue(!state.isSidebarVisible && state.isPanelVisible)
        state = controller.navigateSystemBack(state)
        assertTrue(!state.isPanelVisible && !controller.canNavigateSystemBack(state))
    }

    @Test
    fun `el cajon se cierra al abrir un archivo y la barra vuelve al ensanchar`() {
        val wide = start()
        assertTrue(wide.isSidebarVisible)
        val narrow = controller.applyWindowLayout(wide, sidebarAsDrawer = true)
        assertTrue(!narrow.isSidebarVisible)
        val afterOpen = open(controller.toggleSidebar(narrow), "a.txt", dirty = false)
        assertTrue(!afterOpen.isSidebarVisible)
        assertTrue(controller.applyWindowLayout(afterOpen, sidebarAsDrawer = false).isSidebarVisible)
    }
}
