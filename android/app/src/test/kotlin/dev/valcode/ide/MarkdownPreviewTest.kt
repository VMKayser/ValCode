package dev.valcode.ide

import dev.valcode.ide.bridge.CoreMarkdownBlock
import dev.valcode.ide.bridge.CoreMarkdownContent
import dev.valcode.ide.bridge.CoreMarkdownPreview
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.MarkdownPreviewBlocks
import dev.valcode.ide.ui.workbench.OpenTab
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import dev.valcode.ide.ui.workbench.blockAt
import dev.valcode.ide.ui.workbench.lineOfAnchor
import dev.valcode.ide.ui.workbench.resolveLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MarkdownPreviewTest {
    private class FakeCore(private val base: ValCodeCoreClient = WorkbenchStateTest.FakeCoreClient()) : ValCodeCoreClient by base {
        var opened = 0L
        var isChanged = true
        val closed = mutableListOf<Long>()
        val asked = mutableListOf<Pair<Long, Int>>()

        override fun openMarkdownPreview(docId: Long?, path: String?, known: Long?): CoreMarkdownPreview? {
            if (path == "/no") error("no existe")
            return if (known != null && !isChanged) null else CoreMarkdownPreview(++opened, List(1_000) { it * 2 }, emptyMap())
        }

        override fun markdownPreviewBlocks(id: Long, first: Int, count: Int): List<CoreMarkdownBlock> {
            asked += id to first
            return List(count) { CoreMarkdownBlock(CoreMarkdownContent.Code("", "$id:${first + it}")) }
        }

        override fun closeMarkdownPreview(id: Long) { closed += id }
    }

    private val core = FakeCore()
    private val blocks = MarkdownPreviewBlocks(core, Runnable::run, Runnable::run)
    private fun shown(index: Int) = (blocks.block(index)?.content as CoreMarkdownContent.Code?)?.text

    @Test
    fun `only the blocks around the screen are kept`() {
        blocks.load(1, null, isRepainted = false)
        assertEquals("1:3", shown(3))
        blocks.showBlocks(900..915)
        assertEquals("1:905", shown(905))
        assertNull(shown(3))
        blocks.showBlocks(0..10)
        assertEquals("1:3", shown(3))
    }

    @Test
    fun `writing changes what is on screen at once`() {
        blocks.load(1, null, isRepainted = false)
        blocks.showBlocks(200..210)
        blocks.load(1, null, isRepainted = false)
        assertEquals("2:205", shown(205))
        assertEquals(listOf(1L), core.closed)

        core.isChanged = false
        blocks.load(1, null, isRepainted = false)
        assertEquals(2L, blocks.preview?.id)
        // Con otro tema el texto es el mismo, pero sus colores no.
        blocks.load(1, null, isRepainted = true)
        assertEquals("3:205", shown(205))
        blocks.close()
        blocks.load(1, null, isRepainted = true)
        assertEquals(listOf(1L, 2L, 3L, 4L), core.closed)
    }

    @Test
    fun `an unreadable file says why and keeps the last thing seen`() {
        blocks.load(null, "/no", isRepainted = false)
        assertEquals("no existe", blocks.error)
        blocks.load(null, "/si", isRepainted = false)
        assertNull(blocks.error)
        blocks.load(null, "/no", isRepainted = false)
        assertNotNull(blocks.error)
        assertEquals("1:0", shown(0))
    }

    @Test
    fun `the text and the preview find each other`() {
        val lines = listOf(0, 4, 4, 10)
        assertEquals(0 to 0.5f, blockAt(lines, 2))
        assertEquals(2 to 0.5f, blockAt(lines, 7))
        assertEquals(3 to 0f, blockAt(lines, 50))
        assertEquals(0 to 0f, blockAt(listOf(3), 1))
    }

    @Test
    fun `links count from the document or from the project`() {
        assertEquals("/ws/docs/uso.md" to "paso-2", resolveLink("uso.md#paso-2", "/ws/docs", "/ws"))
        assertEquals("/ws/LEEME.md" to null, resolveLink("../LEEME.md", "/ws/docs", "/ws"))
        assertEquals("/ws/img/a.png" to null, resolveLink("/img/./a.png?raw=1", "/ws/docs", "/ws"))
        assertEquals(listOf(11, 11, null, null), listOf("L12", "12-L20", "uso", null).map(::lineOfAnchor))
    }

    private val controller = WorkbenchController(WorkbenchStateTest.FakeCoreClient())
    private val readme = OpenTab(7, "LEEME.md", "/ws/LEEME.md", "markdown", isDirty = false, lineEnding = "LF", hasPreview = true)

    private fun stateWith(tab: OpenTab): WorkbenchUiState {
        val state = controller.initialState("/ws", null)
        return state.copy(primaryPane = state.primaryPane.copy(tabs = listOf(tab), activeDocId = tab.docId))
    }

    @Test
    fun `a preview beside leaves the writer where they were`() {
        val state = controller.previewMarkdown(stateWith(readme), beside = true)
        assertEquals(1, state.focusedPaneId)
        assertEquals(readme, state.activeTab())
        val page = state.secondaryPane!!.selectedTab()!!.page as EditorPage.MarkdownPreview
        assertEquals(readme, page.sourceIn(state))
        // Un enlace a otro Markdown sigue en su panel; el código va al del texto.
        assertEquals(listOf(2, 1), listOf(true, false).map { controller.focusForLink(state, page, it).focusedPaneId })

        // Ya estaba aquí mismo: pasa al otro panel en vez de estar dos veces.
        val here = controller.previewMarkdown(stateWith(readme), beside = false)
        assertEquals(page, here.focusedPane().selectedTab()?.page)
        val moved = controller.previewMarkdown(controller.showSource(here, page)!!, beside = true)
        assertEquals(listOf(readme), moved.primaryPane.tabs)
        assertEquals(1, moved.secondaryPane!!.tabs.size)
    }

    @Test
    fun `only documents with a preview open one`() {
        val state = stateWith(readme.copy(hasPreview = false))
        assertEquals(state, controller.previewMarkdown(state, beside = true))
    }

    @Test
    fun `following a link reuses the tab and moves it to the title`() {
        val first = EditorPage.MarkdownPreview("/ws/a.md", null, "a.md")
        val state = controller.openPage(controller.openPage(stateWith(readme), first), first.copy(anchor = "uso"))
        assertEquals(2, state.primaryPane.tabs.size)
        assertEquals("uso", (state.focusedPane().selectedTab()?.page as EditorPage.MarkdownPreview).anchor)
        assertNull(controller.showSource(state, first))
    }
}
