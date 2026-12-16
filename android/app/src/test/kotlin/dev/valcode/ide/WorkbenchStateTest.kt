package dev.valcode.ide

import dev.valcode.ide.bridge.CoreAgentStatus
import dev.valcode.ide.bridge.CoreBufferProbe
import dev.valcode.ide.bridge.CoreDirEntry
import dev.valcode.ide.bridge.CoreDocumentMeta
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreEditorSettings
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CorePtyOutputChunk
import dev.valcode.ide.bridge.CorePtySession
import dev.valcode.ide.bridge.CoreQuickOpenMatch
import dev.valcode.ide.bridge.CoreTermuxToolCheck
import dev.valcode.ide.bridge.CoreTextAroundCursor
import dev.valcode.ide.bridge.CoreTheme
import dev.valcode.ide.bridge.CoreViewportFrame
import dev.valcode.ide.bridge.CoreViewportQuery
import dev.valcode.ide.bridge.CoreVsixImportSummary
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.workbench.ActivitySection
import dev.valcode.ide.ui.workbench.BottomPanelTab
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkbenchStateTest {

    private class FakeCoreClient : ValCodeCoreClient {
        private var currentTheme = "Dark Modern"
        private val themes = mutableSetOf("Dark Modern", "Light Modern")
        private var settings = CoreEditorSettings()
        private var docSeq = 1L
        private val docs = mutableMapOf<Long, CoreDocumentMeta>()

        override fun engineInfo() = CoreEngineInfo("0.1.0", "aarch64", 27, 23, 4)

        override fun loadTheme(name: String): CoreTheme {
            val isDark = !name.contains("Light", ignoreCase = true)
            val bg = if (isDark) 0xFF1F1F1Fu else 0xFFFFFFFFu
            val chrome = if (isDark) 0xFF181818u else 0xFFF8F8F8u
            val fg = if (isDark) 0xFFCCCCCCu else 0xFF3B3B3Bu
            val border = if (isDark) 0xFF2B2B2Bu else 0xFFE5E5E5u
            val accent = if (isDark) 0xFF0078D4u else 0xFF005FB8u
            return CoreTheme(
                name = name,
                isDark = isDark,
                titleBarBg = chrome, titleBarFg = fg, titleBarBorder = border,
                activityBarBg = chrome, activityBarFg = fg, activityBarInactiveFg = 0xFF868686u,
                activityBarBorder = border, activityBarActiveBorder = accent,
                activityBarBadgeBg = accent, activityBarBadgeFg = 0xFFFFFFFFu,
                sideBarBg = chrome, sideBarFg = fg, sideBarBorder = border, sideBarTitleFg = fg,
                editorBg = bg, editorFg = fg, editorLineHighlightBg = bg,
                editorSelectionBg = 0xFF264F78u, editorCursorFg = fg,
                editorLineNumberFg = 0xFF6E7681u, editorLineNumberActiveFg = fg,
                editorGutterAddedBg = 0xFF2EA043u, editorGutterModifiedBg = accent, editorGutterDeletedBg = 0xFFF85149u,
                tabsBg = chrome, tabsBorder = border, tabActiveBg = bg, tabActiveFg = fg,
                tabInactiveBg = chrome, tabInactiveFg = 0xFF9D9D9Du, tabBorder = border, tabActiveBorderTop = accent,
                breadcrumbBg = bg, breadcrumbFg = 0xFFA9A9A9u, panelBg = chrome, panelBorder = border,
                panelTitleActiveBorder = accent, panelTitleActiveFg = fg, panelTitleInactiveFg = 0xFF9D9D9Du,
                statusBarBg = chrome, statusBarFg = fg, statusBarBorder = border,
                statusBarRemoteBg = accent, statusBarRemoteFg = 0xFFFFFFFFu,
                listHoverBg = chrome, listActiveSelectionBg = accent, listActiveSelectionFg = 0xFFFFFFFFu,
                inputBg = chrome, inputFg = fg, inputBorder = border, focusBorder = accent,
                errorFg = 0xFFF85149u, warningFg = 0xFFCCA700u, buttonBg = accent, buttonFg = 0xFFFFFFFFu,
            )
        }

        override fun listThemes(): List<String> = themes.toList().sorted()

        override fun setTheme(name: String): CoreTheme {
            currentTheme = name
            return loadTheme(name)
        }

        override fun importVsixFile(vsixPath: String, storageDir: String): CoreVsixImportSummary {
            themes.add("Cat Demo")
            return CoreVsixImportSummary("Cat Demo", listOf("Cat Demo"), emptyList(), 1)
        }

        override fun listLanguages() = listOf(
            CoreLanguage("rust", "Rust", "tree-sitter", "rs", "rust-analyzer"),
            CoreLanguage("python", "Python", "tree-sitter", "py", "pyright-langserver"),
        )

        override fun detectLanguage(filename: String, firstLine: String?): String =
            if (filename.endsWith(".py")) "python" else "rust"

        override fun probeBuffer(sampleText: String) =
            CoreBufferProbe(1, 20, 15, 18, 12, "LF")

        override fun openFile(path: String): CoreDocumentMeta {
            docs.values.find { it.path == path }?.let { return it }
            val id = docSeq++
            val meta = CoreDocumentMeta(
                docId = id,
                title = path.substringAfterLast('/'),
                path = path,
                languageId = detectLanguage(path, null),
                isDirty = false,
                totalLines = 10,
                lineEnding = "LF",
            )
            docs[id] = meta
            return meta
        }

        override fun openScratch(name: String, content: String, languageHint: String?): CoreDocumentMeta =
            openFile("/scratch/$name")

        override fun getDocumentMeta(docId: Long): CoreDocumentMeta =
            docs[docId] ?: error("missing doc")

        override fun saveDocument(docId: Long): CoreDocumentMeta {
            val saved = docs[docId]!!.copy(isDirty = false)
            docs[docId] = saved
            return saved
        }

        override fun saveDocumentAs(docId: Long, path: String): CoreDocumentMeta = saveDocument(docId)

        override fun closeDocument(docId: Long): Boolean = docs.remove(docId) != null

        override fun applyAction(docId: Long, action: CoreEditorAction): Long {
            docs[docId] = docs[docId]!!.copy(isDirty = true)
            return 2L
        }

        override fun getViewportFrame(query: CoreViewportQuery) = CoreViewportFrame(
            docVersion = 1L, totalLines = 10, maxLineCols = 80, primaryLine = 0, primaryVisualCol = 0,
            breadcrumbSymbol = null, lines = emptyList(), cursors = emptyList(),
            selections = emptyList(), findMatches = emptyList(), minimapRows = emptyList(),
        )

        override fun getSelectedText(docId: Long) = "selected"
        override fun getTextAroundCursor(docId: Long, maxUtf16: Int) = CoreTextAroundCursor("", "")
        override fun findInDocument(docId: Long, query: String, caseSensitive: Boolean): Int =
            if (query.isEmpty()) 0 else 3

        override fun replaceInDocument(
            docId: Long,
            query: String,
            replacement: String,
            caseSensitive: Boolean,
            replaceAll: Boolean,
            timestampMs: Long,
        ): Int = 3

        override fun listDirectory(path: String, showHidden: Boolean): List<CoreDirEntry> {
            return if (path == "/ws") {
                listOf(
                    CoreDirEntry("main.rs", "/ws/main.rs", false, 100, "rust"),
                    CoreDirEntry("app.py", "/ws/app.py", false, 80, "python"),
                )
            } else emptyList()
        }

        override fun createFile(path: String) {}
        override fun createDir(path: String) {}
        override fun renamePath(from: String, to: String) {}
        override fun deletePath(path: String) {}

        override fun quickOpenSearch(workspaceRoot: String, query: String, maxResults: Int) =
            listOf(CoreQuickOpenMatch("app.py", "/ws/app.py", 90))

        override fun loadSettings(globalPath: String?, workspaceRoot: String?): CoreEditorSettings = settings
        override fun updateSettings(settings: CoreEditorSettings) { this.settings = settings }

        private var connectedStatus = CoreAgentStatus.DISCONNECTED

        override fun termuxGenerateSessionHex(): String = "a".repeat(64)

        override fun termuxConnectAgent(port: Int, sessionHex: String): CoreAgentStatus {
            connectedStatus = CoreAgentStatus(
                connected = true,
                port = port,
                agentVersion = "0.1.0",
                pid = 4321,
                home = "/data/data/com.termux/files/home",
                prefix = "/data/data/com.termux/files/usr",
                shell = "/data/data/com.termux/files/usr/bin/bash",
                arch = "aarch64",
                ramMb = 8192L,
                lastRttMs = 1L,
            )
            return connectedStatus
        }

        override fun termuxDisconnectAgent(shutdownRemote: Boolean) {
            connectedStatus = CoreAgentStatus.DISCONNECTED
        }

        override fun termuxGetStatus(): CoreAgentStatus = connectedStatus
        override fun termuxPingAgent(): CoreAgentStatus = connectedStatus

        override fun termuxListDirectory(path: String, showHidden: Boolean): List<CoreDirEntry> =
            if (path == "/data/data/com.termux/files/home") {
                listOf(CoreDirEntry("hello.rs", "/data/data/com.termux/files/home/hello.rs", false, 42, "rust"))
            } else emptyList()

        override fun termuxOpenFile(remotePath: String): CoreDocumentMeta = openFile(remotePath)

        override fun termuxWhichTools(binaries: List<String>): List<CoreTermuxToolCheck> =
            binaries.map { CoreTermuxToolCheck(it, "/data/data/com.termux/files/usr/bin/$it") }

        override fun ptySpawnShell(cwd: String?, cols: Int, rows: Int): CorePtySession =
            CorePtySession(1, 5678, cwd ?: "/data/data/com.termux/files/home")

        override fun ptyWrite(channelId: Int, data: ByteArray) {}
        override fun ptyResize(channelId: Int, cols: Int, rows: Int) {}
        override fun ptySignal(channelId: Int, signal: Int) {}
        override fun ptyPollOutput(channelId: Int): CorePtyOutputChunk =
            CorePtyOutputChunk(ByteArray(0), closed = false, exitCode = null)
        override fun ptyClose(channelId: Int) {}
    }

    @Test
    fun split_view_tabs_find_and_vsix_theme_import_work() {
        val controller = WorkbenchController(FakeCoreClient())
        val initial = controller.initialState("/ws", null)
        assertEquals("main.rs", initial.primaryPane.activeTab()?.title)

        // Open second file and split view
        val withPy = controller.openFile(initial, "/ws/app.py")
        assertEquals(2, withPy.primaryPane.tabs.size)
        val split = controller.toggleSplitEditor(withPy)
        assertNotNull(split.secondaryPane)
        assertEquals(2, split.focusedPaneId)

        // Close secondary tab collapses split view cleanly
        val secDoc = split.secondaryPane!!.activeDocId!!
        val closedSplit = controller.closeTab(split, 2, secDoc)
        assertNull(closedSplit.secondaryPane)
        assertEquals(1, closedSplit.focusedPaneId)

        // Find/Replace & Quick Open
        val withFind = controller.updateFind(closedSplit, 1, "fn")
        assertEquals(3, withFind.primaryPane.findMatchCount)
        val quickOpen = controller.openQuickOpen(withFind)
        assertTrue(quickOpen.overlay is WorkbenchOverlay.QuickOpen)

        // VSIX import registers and applies theme
        val vsixState = controller.importVsix(withFind, "/tmp/demo.vsix", "/tmp/imported")
        assertEquals("Cat Demo", vsixState.theme.name)
        assertTrue(vsixState.themesList.contains("Cat Demo"))

        // Sidebar / panel toggles
        val collapsed = controller.selectActivity(vsixState, ActivitySection.EXPLORER)
        assertFalse(collapsed.isSidebarVisible)
        val panel = controller.selectPanelTab(collapsed, BottomPanelTab.TERMINAL)
        assertTrue(panel.isPanelVisible)
        assertEquals(BottomPanelTab.TERMINAL, panel.activePanelTab)
    }

    @Test
    fun key_commands_dispatch_copy_paste_and_save() {
        val controller = WorkbenchController(FakeCoreClient())
        val s0 = controller.initialState("/ws", null)
        var clipboard = "pasted_text"
        val s1 = controller.executeKeyCommand(
            state = s0,
            cmd = KeyCommand.PASTE,
            clipboardTextProvider = { clipboard },
            clipboardWriter = { clipboard = it },
        )
        assertTrue(s1.activeTab()!!.isDirty)
        val s2 = controller.executeKeyCommand(s1, KeyCommand.SAVE, { "" }, {})
        assertFalse(s2.activeTab()!!.isDirty)
    }

    @Test
    fun termux_connection_routes_workspace_and_remote_open_cleanly() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val s0 = controller.initialState("/ws", null)

        val status = fake.termuxConnectAgent(49100, "a".repeat(64))
        val connected = controller.onAgentConnected(s0, status, ptyChannelId = 1)
        assertTrue(connected.agentStatus.connected)
        assertEquals(BottomPanelTab.TERMINAL, connected.activePanelTab)
        assertTrue(connected.isPanelVisible)

        val termuxWs = controller.openTermuxWorkspace(connected)
        assertTrue(termuxWs.isTermuxWorkspace)
        assertEquals("/data/data/com.termux/files/home", termuxWs.workspaceRoot)
        assertTrue(termuxWs.fileTree.any { it.entry.name == "hello.rs" })

        val openedRemote = controller.openFile(termuxWs, "/data/data/com.termux/files/home/hello.rs")
        assertEquals("hello.rs", openedRemote.activeTab()?.title)

        val disconnected = controller.onAgentDisconnected(openedRemote)
        assertFalse(disconnected.agentStatus.connected)
        assertNull(disconnected.ptyChannelId)
    }
}
