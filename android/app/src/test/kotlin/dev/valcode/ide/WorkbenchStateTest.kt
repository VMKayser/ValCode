package dev.valcode.ide

import dev.valcode.ide.bridge.CoreAgentStatus
import dev.valcode.ide.bridge.CoreBufferProbe
import dev.valcode.ide.bridge.CoreCodeAction
import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreComparedRows
import dev.valcode.ide.bridge.CoreComparison
import dev.valcode.ide.bridge.CoreDapAction
import dev.valcode.ide.bridge.CoreDapBreakpoint
import dev.valcode.ide.bridge.CoreDapSnapshot
import dev.valcode.ide.bridge.CoreDirEntry
import dev.valcode.ide.bridge.CoreColor
import dev.valcode.ide.bridge.CoreColorForms
import dev.valcode.ide.bridge.CoreDocumentMeta
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreGitAvailability
import dev.valcode.ide.bridge.CoreGitBranch
import dev.valcode.ide.bridge.CoreGitOutcome
import dev.valcode.ide.bridge.CoreGitOutcomeKind
import dev.valcode.ide.bridge.CoreMarkdownPreview
import dev.valcode.ide.bridge.CoreOutline
import dev.valcode.ide.bridge.CoreOutlineItem
import dev.valcode.ide.bridge.CoreReference
import dev.valcode.ide.bridge.CoreSignatureHelp
import dev.valcode.ide.bridge.CoreSuggestionOutcome
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreEditorSettings
import dev.valcode.ide.bridge.CoreDisplayLanguage
import dev.valcode.ide.bridge.CoreDisplayTexts
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreExtensionDetails
import dev.valcode.ide.bridge.CoreFileIcon
import dev.valcode.ide.bridge.CoreFindMove
import dev.valcode.ide.bridge.CoreFindQuery
import dev.valcode.ide.bridge.CoreFindStatus
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreLensOutcome
import dev.valcode.ide.bridge.CoreLspDiagnostic
import dev.valcode.ide.bridge.CoreLspHover
import dev.valcode.ide.bridge.CoreLspLocation
import dev.valcode.ide.bridge.CoreLspServerStatus
import dev.valcode.ide.bridge.CoreMarkdownBlock
import dev.valcode.ide.bridge.CorePtySession
import dev.valcode.ide.bridge.CoreQuickOpenMatch
import dev.valcode.ide.bridge.CoreSetting
import dev.valcode.ide.bridge.CoreSettingValue
import dev.valcode.ide.bridge.CoreSettingsProblem
import dev.valcode.ide.bridge.CoreSnippetFile
import dev.valcode.ide.bridge.CoreSuggestTrigger
import dev.valcode.ide.bridge.CoreSuggestionDetails
import dev.valcode.ide.bridge.CoreSuggestions
import dev.valcode.ide.bridge.CoreTerminalFrame
import dev.valcode.ide.bridge.CoreTerminalStatus
import dev.valcode.ide.bridge.CoreTermuxToolCheck
import dev.valcode.ide.bridge.CoreTextAroundCursor
import dev.valcode.ide.bridge.CoreTextPosition
import dev.valcode.ide.bridge.CoreTheme
import dev.valcode.ide.bridge.CoreViewportFrame
import dev.valcode.ide.bridge.CoreViewportQuery
import dev.valcode.ide.bridge.CoreWasmExecResult
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.bridge.CoreWasmPluginCommand
import dev.valcode.ide.bridge.CoreWorkspaceChange
import dev.valcode.ide.bridge.CoreWorkspaceSearchFile
import dev.valcode.ide.bridge.CoreWorkspaceSearchHit
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.marketplace.MarketplaceExtension
import dev.valcode.ide.ui.editor.InputMode
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.terminal.TerminalSnapshot
import dev.valcode.ide.ui.workbench.ActivitySection
import dev.valcode.ide.ui.workbench.BottomPanelTab
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.ExtensionQuery
import dev.valcode.ide.ui.workbench.FocusTarget
import dev.valcode.ide.ui.workbench.TopMenuCategory
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun installedExtension(id: String, name: String, themes: List<String> = emptyList()) =
    CoreInstalledExtension(id.lowercase(), id, name, id.substringBefore('.'), "1.0.0", "", "/ext/$id", themes, emptyList())

class WorkbenchStateTest {

    internal class FakeCoreClient : ValCodeCoreClient {
        private var currentTheme = "Dark Modern"
        private val themes = mutableSetOf("Dark Modern", "Light Modern")
        private var settings = CoreEditorSettings()
        private var docSeq = 1L
        private val docs = mutableMapOf<Long, CoreDocumentMeta>()
        var searchSeed: String? = "selected"
        var docsMovedOnRename: List<CoreDocumentMeta> = emptyList()
        val findMoves = mutableListOf<Pair<CoreFindQuery, CoreFindMove>>()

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
                terminalBg = chrome, terminalFg = fg, terminalCursorBg = fg, terminalCursorFg = chrome, terminalAnsi = List(16) { fg },
                panelTitleActiveBorder = accent, panelTitleActiveFg = fg, panelTitleInactiveFg = 0xFF9D9D9Du,
                statusBarBg = chrome, statusBarFg = fg, statusBarBorder = border,
                statusBarRemoteBg = accent, statusBarRemoteFg = 0xFFFFFFFFu,
                listHoverBg = chrome, listActiveSelectionBg = accent, listActiveSelectionFg = 0xFFFFFFFFu,
                listInactiveSelectionBg = border, treeIndentGuideFg = border,
                inputBg = chrome, inputFg = fg, inputBorder = border, focusBorder = accent,
                errorFg = 0xFFF85149u, warningFg = 0xFFCCA700u,
                gitAddedFg = 0xFF81B88Bu, gitModifiedFg = 0xFFE2C08Du, gitDeletedFg = 0xFFC74E39u, gitUntrackedFg = 0xFF73C991u,
                gitIgnoredFg = 0xFF8C8C8Cu,
                quickInputBg = chrome, listHighlightFg = accent, textLinkFg = accent, widgetBorder = border,
                snippetStopBg = border, symbolFunctionFg = accent, symbolClassFg = accent, symbolTypeFg = accent,
                buttonBg = accent, buttonFg = 0xFFFFFFFFu,
            )
        }

        override fun listThemes(): List<String> = themes.toList().sorted()

        override fun setTheme(name: String): CoreTheme {
            currentTheme = name
            return loadTheme(name)
        }

        override fun importVsixFile(vsixPath: String, storageDir: String): CoreInstalledExtension {
            themes.add("Cat Demo")
            return installedExtension("acme.cat", "Cat Demo", listOf("Cat Demo"))
        }

        private val installedExts = mutableListOf<CoreInstalledExtension>()

        override fun loadInstalledExtensions(storageDir: String): List<CoreInstalledExtension> =
            installedExts.toList()

        override fun uninstallExtension(storageDir: String, slug: String): List<CoreInstalledExtension> {
            installedExts.removeAll { it.slug == slug }
            return installedExts.toList()
        }

        override fun describeExtension(manifest: String, strings: List<String>) =
            CoreExtensionDetails("", "", "", "", emptyList(), false, emptyList())

        override fun parseMarkdown(text: String): List<CoreMarkdownBlock> = emptyList()
        override fun openMarkdownPreview(docId: Long?, path: String?, known: Long?): CoreMarkdownPreview? = null
        override fun markdownPreviewBlocks(id: Long, first: Int, count: Int): List<CoreMarkdownBlock> = emptyList()
        override fun closeMarkdownPreview(id: Long) = Unit
        override fun hasPreview(path: String): Boolean = path.endsWith(".md")
        override fun readProjectFile(path: String, maxBytes: Long): ByteArray = ByteArray(0)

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
            val doc = docs[docId]!!
            docs[docId] = if (action == CoreEditorAction.ToggleWordWrap) doc.copy(wordWrap = !doc.wordWrap) else doc.copy(isDirty = true)
            return 2L
        }

        override fun cutSelectionOrLine(docId: Long, timestampMs: Long): String {
            docs[docId] = docs[docId]!!.copy(isDirty = true)
            return "line_cut\n"
        }

        override fun outlineFromServer(docId: Long): List<CoreOutlineItem>? = null
        override fun documentOutline(docId: Long) = CoreOutline(listOf(
            CoreOutlineItem("Engine", icon = "symbol-structure", depth = 0, startLine = 0, endLine = 5, line = 0, colUtf16 = 11),
            CoreOutlineItem("run", icon = "symbol-method", depth = 1, startLine = 2, endLine = 4, line = 2, colUtf16 = 7),
        ))

        override fun getViewportFrame(query: CoreViewportQuery) = CoreViewportFrame(
            docVersion = 1L, totalLines = 10, totalRows = 10, maxLineCols = 80,
            primaryLine = 0, primaryVisualCol = 0, primaryRow = 0, primaryCell = 0,
            breadcrumbSymbol = null, lines = emptyList(), cursors = emptyList(),
            selections = emptyList(),
        )

        override fun textPositionAt(docId: Long, row: Int, cell: Int, wrapCols: Int) =
            CoreTextPosition(row, cell, cell)

        override fun rowOfPosition(docId: Long, line: Int, colUtf16: Int, wrapCols: Int) = line
        override fun getSelectedText(docId: Long) = "selected"
        override fun getSearchSeed(docId: Long) = searchSeed
        override fun getTextAroundCursor(docId: Long, maxUtf16: Int) = CoreTextAroundCursor("", "")
        override fun findInDocument(docId: Long, query: CoreFindQuery, move: CoreFindMove): CoreFindStatus {
            findMoves += query to move
            return if (query.text.isEmpty()) CoreFindStatus() else CoreFindStatus(current = 1, total = 3)
        }

        override fun replaceInDocument(
            docId: Long,
            query: CoreFindQuery,
            replacement: String,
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
        override fun renamePath(from: String, to: String): List<CoreDocumentMeta> = docsMovedOnRename
        override fun deletePath(path: String) {}

        override fun quickOpenLoad(workspaceRoot: String, useTermux: Boolean) = 1
        override fun quickOpenSearch(query: String, maxResults: Int) =
            listOf(CoreQuickOpenMatch("app.py", "/ws/app.py", 90))

        override fun loadSettings(globalPath: String?, workspaceRoot: String?, inTermux: Boolean): CoreEditorSettings = settings
        override fun refreshSettings(): CoreEditorSettings? = null
        override fun setSystemDark(isDark: Boolean): CoreEditorSettings? {
            if (settings.systemIsDark == null) return null
            settings = settings.copy(systemIsDark = isDark, colorTheme = if (isDark) settings.darkTheme else settings.lightTheme)
            return settings
        }
        override fun createWorkspaceSettings(): String = "/ws/.vscode/settings.json"
        override fun updateSettings(settings: CoreEditorSettings): CoreEditorSettings {
            check(settingsWritable) { "settings.json: corrige antes el archivo" }
            return settings.also { this.settings = it }
        }
        var settingsWritable = true
        override fun listSettings(): List<CoreSetting> = emptyList()
        var problem: CoreSettingsProblem? = null
        override fun settingsProblem(): CoreSettingsProblem? = problem
        override fun listSnippetFiles(): List<CoreSnippetFile> = emptyList()
        override fun createSnippetFile(languageId: String, name: String, inWorkspace: Boolean): String = "/snippets/$name.code-snippets"
        override fun checkDocument(docId: Long): Boolean = false
        override fun changeSetting(key: String, value: CoreSettingValue?, inWorkspace: Boolean): CoreEditorSettings =
            updateSettings(settings.copy(tabSize = (value as CoreSettingValue.Number).value.toInt()))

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
        override fun ptyClose(channelId: Int) {}

        override fun terminalOpenLocal(home: String, tmpDir: String, cwd: String?, cols: Int, rows: Int): CorePtySession =
            CorePtySession(0x70000000, 4321, cwd ?: home)

        override fun terminalPoll(channelId: Int) = CoreTerminalStatus(revision = 0, closed = false, exitCode = null)
        override fun terminalFrame(channelId: Int, seenRevision: Long): CoreTerminalFrame =
            throw UnsupportedOperationException()
        override fun terminalPrint(channelId: Int, text: String) {}
        override fun terminalClear(channelId: Int) {}

        override fun setDocumentLanguage(docId: Long, languageId: String): CoreDocumentMeta {
            val cur = docs[docId]!!
            val updated = cur.copy(languageId = languageId)
            docs[docId] = updated
            return updated
        }

        private val cursors = mutableMapOf<Long, CoreTextPosition>()
        override fun cursorPosition(docId: Long): CoreTextPosition? = cursors[docId]
        override fun jumpToLocation(docId: Long, line: Int, colUtf16: Int): Long {
            cursors[docId] = CoreTextPosition(line, colUtf16, colUtf16)
            return 5L
        }
        override fun termuxCreateFile(remotePath: String) {}
        override fun termuxCreateDir(remotePath: String) {}
        override fun termuxRenamePath(from: String, to: String): List<CoreDocumentMeta> = docsMovedOnRename
        override fun termuxDeletePath(remotePath: String, recursive: Boolean) {}

        override fun workspaceSearch(
            root: String,
            query: String,
            caseSensitive: Boolean,
            maxResults: Int,
            useTermux: Boolean,
        ): List<CoreWorkspaceSearchFile> = listOf(
            CoreWorkspaceSearchFile(
                path = "$root/main.rs",
                relativePath = "main.rs",
                matches = listOf(CoreWorkspaceSearchHit(3, "fn main() {}")),
            ),
        )

        override fun gitStatus(workspaceRoot: String) = CoreGitStatus(
            availability = CoreGitAvailability.READY,
            branch = "develop",
            ahead = 1,
            behind = 0,
            staged = emptyList(),
            unstaged = emptyList(),
            untracked = emptyList(),
        )

        override fun gitBranches(workspaceRoot: String): List<CoreGitBranch> = emptyList()
        override fun gitRun(folder: String, action: CoreGitAction) = CoreGitOutcome(CoreGitOutcomeKind.DONE, "")
        override fun openComparison(workspaceRoot: String, source: CoreCompareSource) =
            CoreComparison(1L, "antes", "ahora", 0, 0, emptyList(), emptyList(), 0, 0)
        override fun comparedRows(id: Long, firstRow: Int, count: Int, inline: Boolean) = CoreComparedRows(emptyList(), false)
        override fun closeComparison(id: Long) {}
        override fun gitRefreshFileMarkers(docId: Long, workspaceRoot: String) = 0
        override fun lspSyncDocument(docId: Long, workspaceRoot: String) = true
        override fun lspCloseDocuments() {}
        override fun lspGetDiagnostics(): List<CoreLspDiagnostic> = emptyList()
        /** Lo que contesta [suggest] y, cuando se pregunta, el servidor. */
        var suggestions: CoreSuggestions? = null
        var serverSuggestions: CoreSuggestions? = null
        val suggestLog = mutableListOf<String>()
        var suggestionOutcome = CoreSuggestionOutcome.WRITTEN

        override fun suggest(docId: Long, trigger: CoreSuggestTrigger): CoreSuggestions? {
            if (trigger == CoreSuggestTrigger.SnippetStop) return null
            suggestLog += trigger.toString()
            return suggestions
        }
        override fun suggestFromServer(docId: Long): CoreSuggestions? = serverSuggestions
        override fun acceptSuggestion(docId: Long, index: Int, byEnter: Boolean, timestampMs: Long): CoreSuggestionOutcome {
            suggestLog += "accept $index"
            return suggestionOutcome
        }
        override fun finishSuggestion(docId: Long): Boolean {
            suggestLog += "finish"
            return true
        }
        override fun resolveSuggestion(docId: Long, index: Int): CoreSuggestionDetails? {
            suggestLog += "resolve $index"
            return CoreSuggestionDetails("del servidor $index", emptyList())
        }
        override fun closeSuggestions(docId: Long) { suggestLog += "close" }
        override fun suggestionDetails(docId: Long, index: Int) = CoreSuggestionDetails("detalle $index", emptyList())
        override fun lspHover(docId: Long, line: Int, colUtf16: Int): CoreLspHover? = null
        override fun lspGotoDefinition(docId: Long, line: Int, colUtf16: Int): CoreLspLocation? = null
        override fun lspFormatDocument(docId: Long) = 0
        override fun formatsOnSave(docId: Long) = false
        override fun formatBeforeSaving(docId: Long) = false
        override fun lspReferences(docId: Long): List<CoreReference> = emptyList()
        override fun lspRenameTarget(docId: Long) = ""
        override fun lspRename(docId: Long, newName: String) = CoreWorkspaceChange(0, 0, emptyList())
        override fun lspCodeActions(docId: Long, byHand: Boolean): List<CoreCodeAction> = emptyList()
        override fun lspApplyCodeAction(docId: Long, index: Int) = CoreWorkspaceChange(0, 0, emptyList())
        override fun signatureOpens(docId: Long, typed: String) = false
        override fun lspSignatureHelp(docId: Long): CoreSignatureHelp? = null
        override fun fetchCodeLenses(docId: Long, lines: IntRange): Boolean = false
        override fun showCodeLenses(docId: Long): Boolean = false
        override fun fetchOccurrences(docId: Long): Boolean = false
        override fun showOccurrences(docId: Long): Boolean = false
        override fun fetchInlayHints(docId: Long, lines: IntRange): Boolean = false
        override fun showInlayHints(docId: Long): Boolean = false
        override fun fetchColors(docId: Long): Boolean = false
        override fun fetchSemanticTokens(docId: Long): Boolean = false
        override fun showSemanticTokens(docId: Long): Boolean = false
        override fun showColors(docId: Long): Boolean = false
        override fun colorAt(docId: Long, row: Int, cell: Int, wrapCols: Int) = null
        override fun colorForms(docId: Long, color: CoreColor, argb: Int): CoreColorForms? = null
        override fun writeColor(docId: Long, color: CoreColor, text: String, argb: Int): CoreColor? = null
        override fun documentSeenAgain(docId: Long) = Unit
        override fun runCodeLens(docId: Long, lens: Long): CoreLensOutcome? = null
        override fun lspActiveServers(): List<CoreLspServerStatus> = emptyList()
        override fun lspEvictIdle(maxIdleSecs: Long) {}
        override fun lspShutdownAll() {}

        private val breakpointsMap = mutableMapOf<String, MutableSet<Int>>()
        private var currentIconTheme = "vs-seti"
        private val iconThemes = mutableListOf("vs-seti", "Material Demo Icons")
        private val wasmPlugins = mutableListOf(
            CoreWasmPlugin(
                id = "valcode.builtin.whitespace",
                name = "Trim Whitespace (WASM)",
                version = "1.0.0",
                description = "Built-in",
                isBuiltin = true,
                commands = listOf(CoreWasmPluginCommand("trim-trailing-whitespace", "WASM: Limpiar espacios", emptyList())),
            ),
        )

        override fun toggleBreakpoint(path: String, line0Based: Int): List<Int> {
            val set = breakpointsMap.getOrPut(path) { mutableSetOf() }
            if (!set.add(line0Based)) set.remove(line0Based)
            return set.sorted()
        }

        override fun listAllBreakpoints(): List<CoreDapBreakpoint> =
            breakpointsMap.flatMap { (p, lines) -> lines.sorted().map { CoreDapBreakpoint(p, it) } }

        override fun clearBreakpoints(path: String?) {
            if (path == null) breakpointsMap.clear() else breakpointsMap.remove(path)
        }

        override fun dapStartSession(languageId: String, programPath: String, cwd: String, args: List<String>) =
            CoreDapSnapshot.IDLE.copy(state = "running", languageId = languageId, program = programPath)

        override fun dapSnapshot(): CoreDapSnapshot = CoreDapSnapshot.IDLE
        override fun dapAction(action: CoreDapAction): CoreDapSnapshot = CoreDapSnapshot.IDLE
        override fun dapSelectFrame(frameId: Long): CoreDapSnapshot = CoreDapSnapshot.IDLE
        override fun dapEvaluate(expression: String): String = "42"
        override fun listIconThemes(): List<String> = iconThemes.toList()
        override fun displayLanguages() = listOf(CoreDisplayLanguage("es", "Español"), CoreDisplayLanguage("en", "English"))
        override fun setDisplayLanguage(tag: String): CoreDisplayTexts =
            if (tag.startsWith("es")) CoreDisplayTexts("es", emptyMap()) else CoreDisplayTexts("en", mapOf("Modo de entrada: {0}" to "Input mode: {0}", "táctil" to "touch"))
        override fun setIconTheme(name: String): String {
            currentIconTheme = name
            return name
        }

        override fun resolveFileIcon(name: String, isDir: Boolean, isExpanded: Boolean, languageId: String): CoreFileIcon? =
            if (currentIconTheme == "vs-seti") null else CoreFileIcon.Image("/tmp/icons/$name.svg")

        override fun loadWasmPlugins(storageDir: String): List<CoreWasmPlugin> = wasmPlugins.toList()
        override fun installWasmPlugin(wasmPath: String, storageDir: String): CoreWasmPlugin = wasmPlugins.first()
        override fun uninstallWasmPlugin(storageDir: String, pluginId: String): List<CoreWasmPlugin> = wasmPlugins.toList()
        override fun runWasmPluginOnDocument(docId: Long, pluginId: String, commandId: String) =
            CoreWasmExecResult(changed = true, fuelConsumed = 128L, message = "Trim Whitespace (WASM) ejecutado")
    }

    @Test
    fun `a theme that follows the system changes with it and not by hand`() {
        val controller = WorkbenchController(FakeCoreClient())
        val start = controller.initialState("/w", null)
        assertEquals("Dark Modern", controller.followSystem(start, isDark = false).theme.name)
        assertEquals("Light Modern", controller.toggleTheme(start).theme.name)

        val following = controller.applySettings(start, start.settings.copy(systemIsDark = true))
        val byHand = controller.toggleTheme(following)
        assertTrue(byHand.theme.isDark && byHand.statusMessage != following.statusMessage)
        val fake = FakeCoreClient().apply { updateSettings(following.settings) }
        val light = WorkbenchController(fake).followSystem(following, isDark = false)
        assertEquals("Light Modern", light.theme.name)
        val picker = controller.pickTheme(following).overlay as WorkbenchOverlay.ThemePicker
        assertTrue(picker.forSystemDark == true && picker.themes.first().isDark && !picker.themes.last().isDark)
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
        val withFind = controller.updateFind(closedSplit, 1, CoreFindQuery("fn"))
        assertEquals(3, withFind.primaryPane.findStatus.total)
        val quickOpen = controller.openQuickOpen(withFind)
        // Mientras se leen los archivos se puede ir escribiendo; al llegar se busca lo escrito.
        val typing = controller.updateQuickOpenQuery(quickOpen, "app")
        assertEquals(WorkbenchOverlay.QuickOpen("app", isLoading = true), typing.overlay)
        val loaded = controller.quickOpenLoaded(typing).overlay as WorkbenchOverlay.QuickOpen
        assertEquals("app" to listOf("app.py"), loaded.query to loaded.results.map { it.relativePath })
        val failed = controller.quickOpenLoaded(typing, "sin conexión").overlay as WorkbenchOverlay.QuickOpen
        assertEquals("sin conexión" to 0, failed.error to failed.results.size)
        val closed = controller.setOverlay(typing, WorkbenchOverlay.None)
        assertEquals("cerrado antes de tiempo, no se reabre", closed, controller.quickOpenLoaded(closed))

        // Sidebar / panel toggles
        val collapsed = controller.selectActivity(withFind, ActivitySection.EXPLORER)
        assertFalse(collapsed.isSidebarVisible)
        val panel = controller.selectPanelTab(collapsed, BottomPanelTab.TERMINAL)
        assertTrue(panel.isPanelVisible)
        assertEquals(BottomPanelTab.TERMINAL, panel.activePanelTab)
    }

    @Test
    fun opening_the_terminal_moves_the_focus_to_it() {
        val controller = WorkbenchController(FakeCoreClient())
        val start = controller.initialState("/ws", null).copy(isPanelVisible = false, activePanelTab = BottomPanelTab.TERMINAL)

        val opened = controller.togglePanel(start)
        assertEquals(true to FocusTarget.TERMINAL, opened.isPanelVisible to opened.pendingFocus)
        // Cerrarlo antes de que lo reciba no deja la petición colgada para la próxima vez.
        val closed = controller.togglePanel(opened)
        assertEquals(false to null, closed.isPanelVisible to closed.pendingFocus)
        assertNull(controller.selectPanelTab(opened, BottomPanelTab.PROBLEMS).pendingFocus)
    }

    @Test
    fun next_and_previous_tab_go_around() {
        val controller = WorkbenchController(FakeCoreClient())
        fun WorkbenchUiState.run(cmd: KeyCommand) = controller.executeKeyCommand(this, cmd, { "" }, {})
        val files = listOf("/ws/a.rs", "/ws/b.rs", "/ws/c.rs")
        val start = files.fold(controller.initialState("/ws", null)) { state, path -> controller.openFile(state, path) }
        val count = start.primaryPane.tabs.size
        assertTrue(count >= 3)
        val active = { state: WorkbenchUiState -> state.primaryPane.tabs.indexOfFirst { it.docId == state.primaryPane.activeDocId } }

        assertEquals(count - 1, active(start))
        val first = start.run(KeyCommand.NEXT_TAB)
        assertEquals(0, active(first))
        assertEquals(count - 1, active(first.run(KeyCommand.PREV_TAB)))
        assertEquals(count - 2, active(start.run(KeyCommand.PREV_TAB)))
    }

    @Test
    fun find_opens_seeded_with_the_selection_and_steps_through_matches() {
        val core = FakeCoreClient()
        val controller = WorkbenchController(core)
        fun WorkbenchUiState.run(cmd: KeyCommand) = controller.executeKeyCommand(this, cmd, { "" }, {})
        val start = controller.openFile(controller.initialState("/ws", null), "/ws/main.rs")

        // Abre con el foco pedido y lo seleccionado; sin selección conserva la última búsqueda.
        val opened = start.run(KeyCommand.FIND)
        assertEquals("selected", opened.primaryPane.find.text)
        assertEquals(FocusTarget.FIND, opened.pendingFocus)
        core.searchSeed = null
        val again = opened.copy(pendingFocus = null).run(KeyCommand.FIND)
        assertTrue(again.primaryPane.findVisible)
        assertEquals("selected" to FocusTarget.FIND, again.primaryPane.find.text to again.pendingFocus)

        // F3 sigue con lo último que se buscó aunque el cuadro esté cerrado.
        val closed = controller.closeFind(again, 1)
        assertFalse(closed.primaryPane.findVisible)
        val next = closed.run(KeyCommand.FIND_NEXT)
        assertTrue(next.primaryPane.findVisible)
        assertEquals(CoreFindQuery("selected") to CoreFindMove.NEXT, core.findMoves.last())
        next.run(KeyCommand.FIND_PREVIOUS)
        assertEquals(CoreFindMove.PREVIOUS, core.findMoves.last().second)

        // La cuenta la trae cada cuadro dibujado, así sigue a lo que se escribe.
        val docId = next.primaryPane.activeDocId!!
        val drawn = controller.onViewportUpdated(next, 1, docId, 2, 1, 1, null, CoreFindStatus(2, 5))
        assertEquals(CoreFindStatus(2, 5), drawn.primaryPane.findStatus)

        // Sin nada que buscar, F3 abre el cuadro.
        val empty = start.run(KeyCommand.FIND_NEXT)
        assertEquals(true to FocusTarget.FIND, empty.primaryPane.findVisible to empty.pendingFocus)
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

    @Test
    fun phase3_language_switcher_search_git_lsp_and_multi_terminal_work() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val s0 = controller.initialState("/ws", null)

        val switched = controller.setActiveDocumentLanguage(s0, "python")
        assertEquals("python", switched.activeTab()?.languageId)

        val jumped = controller.jumpToFileLocation(switched, "/ws/app.py", 4, 2)
        assertEquals("app.py", jumped.activeTab()?.title)
        assertEquals(5, jumped.cursorLine)
        assertEquals(3, jumped.cursorCol)

        val hits = fake.workspaceSearch("/ws", "main", false, 50, false)
        val searched = controller.updateSearchState(jumped, query = "main", results = hits)
        assertEquals(1, searched.searchResults.size)

        val gitUpdated = controller.updateGitStatus(searched, fake.gitStatus("/ws"))
        assertTrue(gitUpdated.gitStatus.isRepo)
        assertEquals("develop", gitUpdated.gitStatus.branch)

        val status = fake.termuxConnectAgent(49100, "a".repeat(64))
        val connected = controller.onAgentConnected(gitUpdated, status, ptyChannelId = 1)
        val addedTab = controller.addTerminalTab(connected, channelId = 2)
        assertEquals(2, addedTab.terminalTabs.size)
        assertEquals(2, addedTab.ptyChannelId)

        val selectedFirst = controller.selectTerminalTab(addedTab, 1, TerminalSnapshot.EMPTY)
        assertEquals(1, selectedFirst.ptyChannelId)

        val exited = controller.markTerminalTabExited(selectedFirst, 1, 0)
        assertEquals(0, exited.ptyExitCode)

        val removed = controller.removeTerminalTab(exited, 1)
        assertEquals(1, removed.terminalTabs.size)
        assertEquals(2, removed.ptyChannelId)

        val remoteWs = controller.openTermuxWorkspace(removed)
        val remoteCreated = controller.createWorkspaceEntry(remoteWs, remoteWs.workspaceRoot, "new.py", false)(remoteWs)
        assertEquals("new.py", remoteCreated.activeTab()?.title)
    }

    private fun storeExtension(id: String, name: String) = MarketplaceExtension(
        id = id, namespace = id.substringBefore('.'), name = id.substringAfter('.'), displayName = name, description = "De la tienda",
        version = "2.0.0", downloadCount = 8, averageRating = 4.9, verified = true, downloadUrl = "https://open-vsx.org/x.vsix",
    )

    @Test
    fun `una extension se ve igual desde la tienda y desde las instaladas`() {
        val controller = WorkbenchController(FakeCoreClient())
        val cat = installedExtension("Acme.cat", "Cat Demo", listOf("Cat Demo"))
        val found = controller.updateExtensions(controller.initialState("/ws", null)) {
            it.copy(results = listOf(storeExtension("acme.cat", "Cat"), storeExtension("acme.dog", "Dog")))
        }
        val installed = controller.extensionInstalled(found, cat, listOf(cat))
        assertEquals(listOf("Cat Demo"), (installed.overlay as WorkbenchOverlay.ThemePicker).themes.map { it.name })

        val (known, unknown) = installed.extensions.storeItems(installed.extensions.results)
        assertEquals("Cat Demo" to "1.0.0", known.name to known.version)
        assertEquals("De la tienda", known.description)
        assertNull(unknown.installed)
        assertEquals(listOf("Acme.cat"), installed.extensions.installedItems("demo acme").map { it.id })
        assertEquals(emptyList<String>(), installed.extensions.installedItems("perro").map { it.id })
    }

    @Test
    fun `la pagina de una extension se abre una sola vez`() {
        val controller = WorkbenchController(FakeCoreClient())
        val start = controller.initialState("/ws", null)
        val page = EditorPage.Extension("acme.cat", "Cat")
        val twice = controller.openPage(controller.openPage(start, page), page.copy(id = "Acme.Cat"))
        assertEquals(1, twice.primaryPane.tabs.count { it.page is EditorPage.Extension })
        assertEquals("Extensión: Cat", twice.primaryPane.selectedTab()?.title)
        val other = controller.openPage(twice, EditorPage.Extension("acme.dog", "Dog"))
        assertEquals(2, other.primaryPane.tabs.count { it.page is EditorPage.Extension })
    }

    @Test
    fun `el buscador de extensiones entiende los filtros`() {
        assertEquals(ExtensionQuery("dark theme", onlyInstalled = false, category = null), ExtensionQuery.parse("dark  theme"))
        assertEquals(ExtensionQuery("cat", onlyInstalled = true, category = null), ExtensionQuery.parse("@installed cat"))
        assertEquals(ExtensionQuery("go", onlyInstalled = false, category = "themes"), ExtensionQuery.parse("@category:themes go"))
        assertEquals(
            ExtensionQuery("", onlyInstalled = false, category = "programming languages"),
            ExtensionQuery.parse("@category:\"programming languages\" "),
        )
        assertNull(ExtensionQuery.parse("@category:").category)
    }

    @Test
    fun phase4_debug_touch_mode_icons_and_wasm_plugins_work() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val s0 = controller.initialState("/ws", null)

        // "auto" de fábrica: táctil en un equipo sin teclado, escritorio con teclado.
        assertEquals("auto", s0.settings.inputMode)
        assertEquals(InputMode.TOUCH, controller.applyHardwareKeyboardState(s0, false).effectiveInputMode)
        val desktopMode = controller.cycleInputMode(s0, hardwareKeyboardAttached = false)
        assertEquals("desktop", desktopMode.settings.inputMode)
        assertEquals(InputMode.DESKTOP, desktopMode.effectiveInputMode)

        val touchMode = controller.cycleInputMode(desktopMode, hardwareKeyboardAttached = false)
        assertEquals("touch", touchMode.settings.inputMode)
        assertEquals(InputMode.TOUCH, touchMode.effectiveInputMode)

        val autoDetached = controller.cycleInputMode(touchMode, hardwareKeyboardAttached = false)
        assertEquals("auto", autoDetached.settings.inputMode)
        assertEquals(InputMode.TOUCH, autoDetached.effectiveInputMode)

        val autoAttached = controller.applyHardwareKeyboardState(autoDetached, hardwareKeyboardAttached = true)
        assertEquals(InputMode.DESKTOP, autoAttached.effectiveInputMode)

        val iconSet = controller.setIconThemeByName(autoAttached, "Material Demo Icons")
        assertEquals("Material Demo Icons", iconSet.settings.iconTheme)

        val withWatch = controller.addWatchExpression(iconSet, "total_count")
        val withVal = controller.updateWatchValues(withWatch, mapOf("total_count" to "99"))
        assertEquals("99", withVal.watchValues["total_count"])

        fake.toggleBreakpoint("/ws/app.py", 3)
        val withBps = controller.updateBreakpoints(withVal, fake.listAllBreakpoints())
        assertEquals(1, withBps.breakpoints.size)
        assertEquals(3, withBps.breakpoints[0].line0Based)

        val dapSnap = controller.updateDapSnapshot(
            withBps,
            fake.dapStartSession("python", "/ws/app.py", "/ws", emptyList()),
        )
        assertEquals("running", dapSnap.dapSnapshot.state)
        assertTrue(dapSnap.wasmPlugins.any { it.isBuiltin })
    }

    @Test
    fun phase5_top_menu_zen_mode_navigation_history_and_shortcuts_work() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val s0 = controller.initialState("/ws", null)

        // Top menu open/close
        val menuOpen = controller.setTopMenu(s0, TopMenuCategory.FILE)
        assertEquals(TopMenuCategory.FILE, menuOpen.activeTopMenu)
        assertNull(controller.setTopMenu(menuOpen, null).activeTopMenu)

        // New untitled file & Save All
        val sUntitled = controller.executeKeyCommand(s0, KeyCommand.NEW_UNTITLED_FILE, { "" }, {})
        assertEquals("Untitled-1", sUntitled.activeTab()?.title)
        val sEditedMain = controller.openFile(controller.recordNavigation(sUntitled), "/ws/main.rs")
        val sDirty = controller.executeKeyCommand(sEditedMain, KeyCommand.DELETE_LINE, { "" }, {})
        assertTrue(sDirty.activeTab()!!.isDirty)
        val sSavedAll = controller.executeKeyCommand(sDirty, KeyCommand.SAVE_ALL, { "" }, {})
        assertFalse(sSavedAll.activeTab()!!.isDirty)

        // Cut whole line copies to clipboard cleanly
        var clip = ""
        val sCut = controller.executeKeyCommand(sSavedAll, KeyCommand.CUT, { "" }, { clip = it })
        assertEquals("line_cut\n", clip)
        assertTrue(sCut.activeTab()!!.isDirty)

        // Reopen closed tab
        val sClosed = controller.closeTab(sCut, 1, sCut.activeTab()!!.docId)
        assertTrue(sClosed.closedTabPaths.contains("/ws/main.rs"))
        val sReopened = controller.executeKeyCommand(sClosed, KeyCommand.REOPEN_CLOSED_TAB, { "" }, {})
        assertEquals("/ws/main.rs", sReopened.activeTab()?.path)

        // Navigate back/forward
        val sRec = controller.recordNavigation(sReopened)
        val sPy = controller.jumpToFileLocation(sRec, "/ws/app.py", 3, 2)
        assertEquals("/ws/app.py", sPy.activeTab()?.path)
        val sBack = controller.navigateBack(sPy)
        assertEquals("/ws/main.rs", sBack.activeTab()?.path)
        val sFwd = controller.navigateForward(sBack)
        assertEquals("/ws/app.py", sFwd.activeTab()?.path)

        // Zen mode hides sidebar & panel then restores prior visibility
        val sWithPanel = controller.selectPanelTab(sFwd, BottomPanelTab.TERMINAL)
        assertTrue(sWithPanel.isSidebarVisible && sWithPanel.isPanelVisible)
        val sZen = controller.toggleZenMode(sWithPanel)
        assertTrue(sZen.isZenMode)
        assertFalse(sZen.isSidebarVisible)
        assertFalse(sZen.isPanelVisible)
        val sUnzen = controller.toggleZenMode(sZen)
        assertFalse(sUnzen.isZenMode)
        assertTrue(sUnzen.isSidebarVisible)
        assertTrue(sUnzen.isPanelVisible)

        // Go to Symbol, Keybindings overlay, and settings toggles
        val sSym = controller.executeKeyCommand(sUnzen, KeyCommand.GOTO_SYMBOL, { "" }, {})
        assertTrue(sSym.overlay is WorkbenchOverlay.GoToSymbol)
        assertEquals(2, (sSym.overlay as WorkbenchOverlay.GoToSymbol).symbols.size)

        // Un solo cuadro: el primer signo decide qué se busca.
        val sCommands = controller.updateQuickInput(sSym, ">gua")
        assertEquals(WorkbenchOverlay.CommandPalette("gua"), sCommands.overlay)
        assertEquals(WorkbenchOverlay.GoToLine("12"), controller.updateQuickInput(sCommands, ":12").overlay)
        val back = controller.updateQuickInput(sCommands, "@s").overlay as WorkbenchOverlay.GoToSymbol
        assertEquals("s" to 2, back.query to back.symbols.size)
        assertEquals(WorkbenchOverlay.QuickOpen("ma", isLoading = true), controller.updateQuickInput(sCommands, "ma").overlay)
        val picker = controller.setOverlay(sSym, WorkbenchOverlay.LanguagePicker(""))
        assertEquals(WorkbenchOverlay.LanguagePicker(">c"), controller.updateQuickInput(picker, ">c").overlay)
        val sThemes = controller.executeKeyCommand(sSym, KeyCommand.OPEN_THEME_PICKER, { "" }, {})
        assertEquals(listOf(false, true), (sThemes.overlay as WorkbenchOverlay.ThemePicker).themes.map { it.isDark })
        val sSeen = controller.previewTheme(sThemes, "Light Modern")
        assertEquals("Light Modern" to "Dark Modern", sSeen.theme.name to sSeen.settings.colorTheme)

        // La configuración es una pestaña más, pero no un documento.
        val sPage = controller.executeKeyCommand(sSym, KeyCommand.OPEN_SETTINGS, { "" }, {})
        assertEquals(EditorPage.Settings, sPage.focusedPane().selectedTab()?.page)
        assertNull(sPage.activeTab())
        assertEquals("no se abre dos veces", sPage.allTabs().size, controller.openPage(sPage, EditorPage.Settings).allTabs().size)
        assertEquals(sPage.primaryPane.tabs, controller.executeKeyCommand(sPage, KeyCommand.UNDO, { "" }, {}).primaryPane.tabs)
        assertEquals(sSym.allTabs(), controller.executeKeyCommand(sPage, KeyCommand.CLOSE_TAB, { "" }, {}).allTabs())
        assertEquals(2, controller.changeSetting(sPage, "editor.tabSize", CoreSettingValue.Number(2.0), false).settings.tabSize)
        fake.settingsWritable = false
        val sFailed = controller.toggleMinimap(sPage)
        assertEquals("sin guardar no cambia, y lo dice", sPage.settings, sFailed.settings)
        assertTrue(sFailed.statusMessage!!.contains("corrige"))
        assertEquals("@ext:a.b ", controller.openSettings(sSym, "@ext:a.b ").wantedSettings)

        // Un `settings.json` mal escrito avisa hasta que se cierra, se abre o cambia el error.
        fake.settingsWritable = true
        fun problemAt(line: Int) = CoreSettingsProblem("/settings.json", false, line, 0, "Se esperaba una coma.")
        fake.problem = problemAt(3)
        val sBroken = controller.reloadSettings(sSym)
        assertEquals(3, controller.settingsNotice(sBroken)?.line)
        assertEquals("también al arrancar", 3, controller.settingsNotice(controller.initialState("/ws", "/settings.json"))?.line)
        val sDismissed = sBroken.copy(isSettingsNoticeClosed = true)
        assertNull(controller.settingsNotice(controller.reloadSettings(sDismissed)))
        fake.settingsWritable = false
        assertEquals("no se pudo guardar por eso", 3, controller.settingsNotice(controller.toggleMinimap(sDismissed))?.line)
        fake.settingsWritable = true
        assertNull("ya se está arreglando", controller.settingsNotice(controller.openFile(sBroken, "/settings.json")))
        fake.problem = problemAt(5)
        assertEquals(5, controller.settingsNotice(controller.reloadSettings(sDismissed))?.line)
        fake.problem = null
        assertNull(controller.settingsNotice(controller.reloadSettings(sBroken)))

        // Con un proyecto de Termux, los archivos de la app siguen siendo locales.
        val sTermux = sSym.copy(isTermuxWorkspace = true, workspaceRoot = "/data/data/com.termux/files/home/app")
        assertTrue(controller.isInTermux(sTermux, "/data/data/com.termux/files/home/app/main.rs"))
        assertTrue(controller.isInTermux(sSym, "/data/data/com.termux/files/usr/include/stdio.h"))
        assertFalse(controller.isInTermux(sTermux, "/data/user/0/dev.valcode.ide/files/settings.json"))
        fake.settingsWritable = true

        assertEquals("al cerrar vuelve el elegido", sThemes, controller.previewTheme(sSeen, null))
        assertEquals("cerrado, no se reabre", sUnzen, controller.updateQuickInput(sUnzen, "x"))

        val sKeys = controller.executeKeyCommand(sSym, KeyCommand.OPEN_KEYBINDINGS, { "" }, {})
        assertTrue(sKeys.overlay is WorkbenchOverlay.KeyboardShortcuts)

        val sSticky = controller.toggleStickyScroll(sKeys)
        assertFalse(sSticky.settings.stickyScrollEnabled)
        val sWrap = controller.toggleWordWrap(sSticky)
        assertEquals(true to "off", sWrap.activeTab()?.wordWrap to sWrap.settings.wordWrap)
        val sAutoSave = controller.toggleAutoSave(sWrap)
        assertEquals("off", sAutoSave.settings.autoSave)
        assertFalse(sAutoSave.settings.keyboardSuggestions)
    }

    @Test
    fun bottom_panel_resize_maximize_and_termux_error_lifecycle_work() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val s0 = controller.initialState("/ws", null)

        // Resize clamps cleanly to [150f, 560f] and upward drag increases height
        val sMaxed = controller.toggleMaximizeBottomPanel(s0)
        assertTrue(sMaxed.isBottomPanelMaximized)
        val sDraggedUp = controller.resizeBottomPanel(sMaxed, -120f)
        assertFalse(sDraggedUp.isBottomPanelMaximized)
        assertEquals(380f, sDraggedUp.bottomPanelHeightDp, 0.01f)
        assertEquals(560f, controller.resizeBottomPanel(sDraggedUp, -900f).bottomPanelHeightDp, 0.01f)
        assertEquals(150f, controller.resizeBottomPanel(sDraggedUp, 900f).bottomPanelHeightDp, 0.01f)

        // Termux error lifecycle: connecting clears error -> error sets it -> connect clears it -> disconnect preserves errorReason
        val sFail = controller.setConnectingAgent(
            sDraggedUp,
            connecting = false,
            errorMessage = "allow-external-apps=true requerido",
        )
        assertEquals("allow-external-apps=true requerido", sFail.termuxErrorMessage)

        val sConnStart = controller.setConnectingAgent(sFail, connecting = true)
        assertNull(sConnStart.termuxErrorMessage)

        val sConnErr = controller.setConnectingAgent(sConnStart, connecting = false, errorMessage = "Timeout")
        assertEquals("Timeout", sConnErr.termuxErrorMessage)

        val connected = controller.onAgentConnected(
            sConnErr,
            CoreAgentStatus(
                connected = true,
                port = 51001,
                agentVersion = "0.1.0",
                pid = 4242,
                home = "/data/data/com.termux/files/home",
                prefix = "/data/data/com.termux/files/usr",
                shell = "/bin/bash",
                arch = "aarch64",
                ramMb = 8192,
                lastRttMs = 1,
            ),
            ptyChannelId = 7,
        )
        assertNull(connected.termuxErrorMessage)
        assertTrue(connected.agentStatus.connected)

        val lost = controller.onAgentDisconnected(
            connected,
            reason = "HyperOS congeló Termux",
            errorReason = "HyperOS congeló Termux",
        )
        assertFalse(lost.agentStatus.connected)
        assertEquals("HyperOS congeló Termux", lost.termuxErrorMessage)

        val cleanDisconnect = controller.onAgentDisconnected(connected, reason = "Apagado", errorReason = null)
        assertNull(cleanDisconnect.termuxErrorMessage)
    }

    @Test
    fun resuming_the_same_agent_keeps_tabs_and_closes_only_lost_ones() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val status = fake.termuxConnectAgent(49100, "a".repeat(64))
        var st = controller.onAgentConnected(controller.initialState("/ws", null), status, ptyChannelId = 1)
        st = controller.addTerminalTab(st, 2)
        st = controller.setConnectingAgent(st, connecting = true, statusMessage = "Reconectando con Termux...")

        val resumed = controller.onAgentResumed(st, status.copy(lastRttMs = 4), lostChannels = listOf(1))

        assertFalse(resumed.isConnectingAgent)
        assertEquals(listOf(1, 2), resumed.terminalTabs.map { it.channelId })
        assertEquals(-1, resumed.terminalTabs.first { it.channelId == 1 }.exitCode)
        assertNull(resumed.terminalTabs.first { it.channelId == 2 }.exitCode)
        assertTrue(resumed.statusMessage.orEmpty().contains("Reconectado"))
    }

    @Test
    fun relaunching_the_agent_keeps_old_tabs_as_history_and_opens_a_new_shell() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val status = fake.termuxConnectAgent(49100, "a".repeat(64))
        val st = controller.onAgentConnected(controller.initialState("/ws", null), status, ptyChannelId = 7)

        val relaunched = controller.onAgentRelaunched(st, status.copy(pid = 999), newChannelId = 123456)

        assertEquals(listOf(7, 123456), relaunched.terminalTabs.map { it.channelId })
        assertEquals(-1, relaunched.terminalTabs[0].exitCode)
        assertNull(relaunched.terminalTabs[1].exitCode)
        assertEquals(123456, relaunched.ptyChannelId)
        assertTrue(relaunched.agentStatus.connected)
        assertFalse(relaunched.isConnectingAgent)
    }

    @Test
    fun built_in_terminals_survive_every_termux_connection_change() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val status = fake.termuxConnectAgent(49100, "a".repeat(64))
        fun labels(st: WorkbenchUiState) = st.terminalTabs.map { it.label to it.exitCode }

        var st = controller.addTerminalTab(controller.initialState("/ws", null), 100, isLocal = true)
        assertFalse(st.agentStatus.connected)
        assertEquals(100, st.ptyChannelId)

        st = controller.onAgentConnected(st, status, ptyChannelId = 1)
        assertEquals(listOf("sh #1" to null, "bash #1" to null), labels(st))
        assertEquals(1, st.ptyChannelId)

        st = controller.onAgentRelaunched(st, status, newChannelId = 2)
        assertEquals(listOf("sh #1" to null, "bash #1" to -1, "bash #2" to null), labels(st))

        st = controller.onAgentDisconnected(st, reason = "Apagado", errorReason = null)
        assertEquals(listOf("sh #1" to null), labels(st))
        assertEquals(100, st.ptyChannelId)
        assertNull(st.ptyExitCode)
        assertFalse(st.showTermuxSetup)
    }

    @Test
    fun losing_termux_does_not_move_someone_typing_in_a_built_in_terminal() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val status = fake.termuxConnectAgent(49100, "a".repeat(64))
        var st = controller.addTerminalTab(controller.initialState("/ws", null), 100, isLocal = true)
        st = controller.onAgentConnected(st, status, ptyChannelId = 1)
        st = controller.selectTerminalTab(st, 100, TerminalSnapshot.EMPTY)

        assertEquals(100, controller.onAgentRelaunched(st, status, newChannelId = 2).ptyChannelId)

        val lost = controller.onAgentDisconnected(st, reason = "Termux cerrado", errorReason = "Termux cerrado")
        assertEquals(100, lost.ptyChannelId)
        assertFalse("los pasos de Termux no tapan la terminal en uso", lost.showTermuxSetup)
        assertEquals("Termux cerrado", lost.statusMessage)
    }

    @Test
    fun terminal_names_are_not_reused_while_a_later_one_is_open() {
        val controller = WorkbenchController(FakeCoreClient())
        var st = controller.addTerminalTab(controller.initialState("/ws", null), 100, isLocal = true)
        st = controller.addTerminalTab(st, 101, isLocal = true)
        st = controller.addTerminalTab(controller.removeTerminalTab(st, 100), 102, isLocal = true)
        assertEquals(listOf("sh #2", "sh #3"), st.terminalTabs.map { it.label })
    }

    @Test
    fun termux_steps_appear_when_the_connection_fails_and_leave_once_it_works() {
        val fake = FakeCoreClient()
        val controller = WorkbenchController(fake)
        val s0 = controller.addTerminalTab(controller.initialState("/ws", null), 100, isLocal = true)
        assertFalse(s0.showTermuxSetup)

        val failed = controller.setConnectingAgent(s0, connecting = false, statusMessage = null, errorMessage = "Sin permiso")
        assertTrue(failed.showTermuxSetup)
        assertEquals(1, failed.terminalTabs.size)
        assertFalse(controller.setTermuxSetupVisible(failed, visible = false).showTermuxSetup)

        val connected = controller.onAgentConnected(failed, fake.termuxConnectAgent(1, "a".repeat(64)), ptyChannelId = 1)
        assertFalse(connected.showTermuxSetup)
    }

    @Test
    fun renamingAndDeletingFollowWhatIsOpen() {
        val core = FakeCoreClient()
        val controller = WorkbenchController(core)
        var state = controller.openFile(controller.initialState("/ws", null), "/ws/src/a.rs")
        state = controller.openFile(state, "/ws/src/b.rs")
        val (a, b) = state.primaryPane.tabs.takeLast(2)
        state = controller.recordNavigation(state)

        core.docsMovedOnRename = listOf(core.getDocumentMeta(b.docId).copy(title = "c.rs", path = "/ws/src/c.rs", isDirty = true))
        val rename = controller.renameWorkspaceEntry(state, "/ws/src/b.rs", "c.rs")
        // Entretanto se cambió de pestaña: el resultado no la devuelve atrás.
        val renamed = rename(controller.selectTab(state, 1, a.docId))
        assertEquals(a.docId, renamed.activeTab()?.docId)
        assertEquals(listOf("a.rs", "c.rs"), renamed.primaryPane.tabs.takeLast(2).map { it.title })
        assertEquals("/ws/src/c.rs", renamed.navBackStack.last().path)

        val deleted = controller.deleteWorkspaceEntry(renamed, "/ws/src", isDir = true)(renamed)
        assertTrue(deleted.allTabs().none { it.docId == a.docId })
        assertTrue("sin guardar: es la única copia", deleted.allTabs().any { it.docId == b.docId })
        assertTrue(deleted.closedTabPaths.none { it.startsWith("/ws/src/") })
    }
}
