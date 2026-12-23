package dev.valcode.ide.ui.workbench

import dev.valcode.ide.bridge.CoreAgentStatus
import dev.valcode.ide.bridge.CoreDapBreakpoint
import dev.valcode.ide.bridge.CoreDapSnapshot
import dev.valcode.ide.bridge.CoreDirEntry
import dev.valcode.ide.bridge.CoreDocumentMeta
import dev.valcode.ide.bridge.CoreDocumentSymbol
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreEditorSettings
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreLspCompletionItem
import dev.valcode.ide.bridge.CoreLspDiagnostic
import dev.valcode.ide.bridge.CoreLspServerStatus
import dev.valcode.ide.bridge.CoreQuickOpenMatch
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.bridge.CoreWorkspaceSearchFile
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.marketplace.MarketplaceExtension
import dev.valcode.ide.termux.AnsiTerminalBuffer
import dev.valcode.ide.termux.TerminalSnapshot
import dev.valcode.ide.termux.TermuxEnvironmentCheck
import dev.valcode.ide.theme.ValCodeThemeTokens
import dev.valcode.ide.ui.editor.InputMode
import dev.valcode.ide.ui.editor.KeyCommand
import java.io.File

enum class ActivitySection(val title: String) {
    EXPLORER("EXPLORER"),
    SEARCH("SEARCH"),
    SOURCE_CONTROL("SOURCE CONTROL"),
    RUN_DEBUG("RUN AND DEBUG"),
    LANGUAGES("EXTENSIONS"),
    SETTINGS("SETTINGS"),
}

enum class ExtensionsSubTab(val label: String) {
    MARKETPLACE("Tienda"),
    INSTALLED("Instaladas"),
    PLUGINS("Plugins"),
    LSPS("LSPs"),
}

enum class BottomPanelTab(val label: String) {
    PROBLEMS("PROBLEMS"),
    OUTPUT("OUTPUT"),
    DEBUG_CONSOLE("DEBUG CONSOLE"),
    TERMINAL("TERMINAL"),
}

data class OpenTab(
    val docId: Long,
    val title: String,
    val path: String?,
    val languageId: String,
    val isDirty: Boolean,
    val lineEnding: String,
    val version: Long = 1L,
)

data class EditorPaneState(
    val paneId: Int,
    val tabs: List<OpenTab> = emptyList(),
    val activeDocId: Long? = null,
    val findVisible: Boolean = false,
    val replaceVisible: Boolean = false,
    val findQuery: String = "",
    val replaceQuery: String = "",
    val findMatchCount: Int = 0,
    val breadcrumbSymbol: String? = null,
) {
    fun activeTab(): OpenTab? = tabs.find { it.docId == activeDocId }
}

data class FileTreeNode(
    val depth: Int,
    val entry: CoreDirEntry,
    val isExpanded: Boolean,
)

data class TerminalTabState(
    val channelId: Int,
    val label: String,
    val exitCode: Int? = null,
)

data class NavigationPoint(
    val path: String?,
    val docId: Long,
    val line0Based: Int,
    val colUtf16: Int,
)

sealed interface WorkbenchOverlay {
    data object None : WorkbenchOverlay
    data class QuickOpen(val query: String, val results: List<CoreQuickOpenMatch>) : WorkbenchOverlay
    data class CommandPalette(val query: String) : WorkbenchOverlay
    data class LanguagePicker(val query: String) : WorkbenchOverlay
    data class CompletionPopup(val items: List<CoreLspCompletionItem>) : WorkbenchOverlay
    data class HoverCard(val markdown: String) : WorkbenchOverlay
    data class ContextMenu(val xPx: Float, val yPx: Float) : WorkbenchOverlay
    data class NewEntryDialog(val isDir: Boolean, val parentDir: String) : WorkbenchOverlay
    data class GoToLine(val input: String = "") : WorkbenchOverlay
    data class GoToSymbol(val query: String = "", val symbols: List<CoreDocumentSymbol> = emptyList()) : WorkbenchOverlay
    data class KeyboardShortcuts(val query: String = "") : WorkbenchOverlay
    data object AboutValCode : WorkbenchOverlay
    data class RenameEntryDialog(val path: String, val currentName: String, val isDir: Boolean) : WorkbenchOverlay
    data class ConfirmDeleteDialog(val path: String, val name: String, val isDir: Boolean) : WorkbenchOverlay
}

data class WorkbenchUiState(
    val theme: ValCodeThemeTokens,
    val themesList: List<String>,
    val settings: CoreEditorSettings,
    val engineInfo: CoreEngineInfo,
    val languages: List<CoreLanguage>,
    val workspaceRoot: String,
    val globalSettingsPath: String?,
    val fileTree: List<FileTreeNode>,
    val expandedDirs: Set<String>,
    val activeActivity: ActivitySection = ActivitySection.EXPLORER,
    val isSidebarVisible: Boolean = true,
    val sidebarWidthDp: Float = 250f,
    val isPanelVisible: Boolean = false,
    val bottomPanelHeightDp: Float = 260f,
    val isBottomPanelMaximized: Boolean = false,
    val activePanelTab: BottomPanelTab = BottomPanelTab.TERMINAL,
    val isTermuxWorkspace: Boolean = false,
    val agentStatus: CoreAgentStatus = CoreAgentStatus.DISCONNECTED,
    val termuxEnv: TermuxEnvironmentCheck = TermuxEnvironmentCheck(
        termuxInstalled = false,
        termuxVersionName = null,
        hasRunCommandPermission = false,
        bundledAgentAvailable = false,
        setupCommandPreview = null,
    ),
    val isConnectingAgent: Boolean = false,
    val termuxSetupCommand: String? = null,
    val termuxErrorMessage: String? = null,
    val ptyChannelId: Int? = null,
    val ptyExitCode: Int? = null,
    val terminalTabs: List<TerminalTabState> = emptyList(),
    val terminalSnapshot: TerminalSnapshot = AnsiTerminalBuffer().snapshot(),
    val searchQuery: String = "",
    val searchCaseSensitive: Boolean = false,
    val isSearching: Boolean = false,
    val searchResults: List<CoreWorkspaceSearchFile> = emptyList(),
    val gitStatus: CoreGitStatus = CoreGitStatus.EMPTY,
    val gitCommitMessage: String = "",
    val isGitBusy: Boolean = false,
    val diagnostics: List<CoreLspDiagnostic> = emptyList(),
    val lspServers: List<CoreLspServerStatus> = emptyList(),
    val detectedToolPaths: Map<String, String?> = emptyMap(),
    val extensionsSubTab: ExtensionsSubTab = ExtensionsSubTab.MARKETPLACE,
    val marketplaceQuery: String = "",
    val marketplaceCategory: String? = null,
    val marketplaceResults: List<MarketplaceExtension> = emptyList(),
    val isLoadingMarketplace: Boolean = false,
    val installingExtensionId: String? = null,
    val installedExtensions: List<CoreInstalledExtension> = emptyList(),
    val iconThemesList: List<String> = listOf("codicons-default"),
    val wasmPlugins: List<CoreWasmPlugin> = emptyList(),
    val dapSnapshot: CoreDapSnapshot = CoreDapSnapshot.IDLE,
    val breakpoints: List<CoreDapBreakpoint> = emptyList(),
    val watchExpressions: List<String> = emptyList(),
    val watchValues: Map<String, String> = emptyMap(),
    val dapArgsInput: String = "",
    val debugConsoleInput: String = "",
    val effectiveInputMode: InputMode = InputMode.DESKTOP,
    val activeTopMenu: TopMenuCategory? = null,
    val isZenMode: Boolean = false,
    val preZenSidebarVisible: Boolean = true,
    val preZenPanelVisible: Boolean = false,
    val navBackStack: List<NavigationPoint> = emptyList(),
    val navForwardStack: List<NavigationPoint> = emptyList(),
    val closedTabPaths: List<String> = emptyList(),
    val untitledSeq: Int = 1,
    val primaryPane: EditorPaneState = EditorPaneState(paneId = 1),
    val secondaryPane: EditorPaneState? = null,
    val focusedPaneId: Int = 1,
    val cursorLine: Int = 1,
    val cursorCol: Int = 1,
    val statusMessage: String? = null,
    val overlay: WorkbenchOverlay = WorkbenchOverlay.None,
    val mutationTick: Long = 0L,
) {
    fun focusedPane(): EditorPaneState =
        if (focusedPaneId == 2 && secondaryPane != null) secondaryPane else primaryPane

    fun activeTab(): OpenTab? = focusedPane().activeTab()
}

class WorkbenchController(private val coreClient: ValCodeCoreClient) {

    fun initialState(workspaceRoot: String, globalSettingsPath: String?): WorkbenchUiState {
        val settings = coreClient.loadSettings(globalSettingsPath, workspaceRoot)
        val themeTokens = ValCodeThemeTokens.fromCoreTheme(coreClient.setTheme(settings.colorTheme))
        val expanded = setOf(workspaceRoot, "$workspaceRoot/src")
        val tree = buildFileTree(workspaceRoot, expanded)

        var state = WorkbenchUiState(
            theme = themeTokens,
            themesList = coreClient.listThemes(),
            iconThemesList = runCatching { coreClient.listIconThemes() }.getOrDefault(listOf("codicons-default")),
            wasmPlugins = runCatching { coreClient.loadWasmPlugins("") }.getOrDefault(emptyList()),
            effectiveInputMode = resolveEffectiveInputMode(settings.inputMode, hardwareKeyboardAttached = true),
            settings = settings,
            engineInfo = coreClient.engineInfo(),
            languages = coreClient.listLanguages(),
            workspaceRoot = workspaceRoot,
            globalSettingsPath = globalSettingsPath,
            fileTree = tree,
            expandedDirs = expanded,
            statusMessage = "Workspace listo (${tree.count { !it.entry.isDir }} archivos)",
        )

        val starterFile = tree.firstOrNull { !it.entry.isDir && it.entry.name == "main.rs" }
            ?: tree.firstOrNull { !it.entry.isDir }
        if (starterFile != null) {
            state = openFile(state, starterFile.entry.path)
        }
        return state
    }

    fun openWorkspaceRoot(state: WorkbenchUiState, newRoot: String): WorkbenchUiState {
        val expanded = setOf(newRoot)
        val tree = buildFileTree(newRoot, expanded, useTermux = false)
        val settings = coreClient.loadSettings(state.globalSettingsPath, newRoot)
        return state.copy(
            workspaceRoot = newRoot,
            isTermuxWorkspace = false,
            expandedDirs = expanded,
            fileTree = tree,
            settings = settings,
            activeActivity = ActivitySection.EXPLORER,
            isSidebarVisible = true,
            statusMessage = "Abierto ${File(newRoot).name}",
        )
    }

    fun openTermuxWorkspace(
        state: WorkbenchUiState,
        preloadedTree: List<FileTreeNode>? = null,
    ): WorkbenchUiState {
        if (!state.agentStatus.connected || state.agentStatus.home.isBlank()) {
            return state.copy(
                isPanelVisible = true,
                activePanelTab = BottomPanelTab.TERMINAL,
                statusMessage = "Conecta valcode-agent para explorar \$HOME en Termux",
            )
        }
        val home = state.agentStatus.home
        val expanded = setOf(home)
        val tree = preloadedTree ?: buildFileTree(home, expanded, useTermux = true)
        return state.copy(
            workspaceRoot = home,
            isTermuxWorkspace = true,
            expandedDirs = expanded,
            fileTree = tree,
            activeActivity = ActivitySection.EXPLORER,
            isSidebarVisible = true,
            statusMessage = "Termux \$HOME abierto ($home)",
        )
    }

    fun openFile(state: WorkbenchUiState, path: String): WorkbenchUiState {
        val useTermux = state.isTermuxWorkspace || path.startsWith("/data/data/com.termux/")
        val meta = runCatching {
            if (useTermux) coreClient.termuxOpenFile(path) else coreClient.openFile(path)
        }.getOrElse { err ->
            return state.copy(statusMessage = "Error abriendo archivo: ${err.message}")
        }
        val pane = state.focusedPane()
        val updatedPane = attachMetaToPane(pane, meta)
        return updatePane(state, updatedPane).copy(
            overlay = WorkbenchOverlay.None,
            cursorLine = 1,
            cursorCol = 1,
            statusMessage = null,
        )
    }

    fun selectTab(state: WorkbenchUiState, paneId: Int, docId: Long): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        if (pane.tabs.none { it.docId == docId }) return state
        return updatePane(state, pane.copy(activeDocId = docId)).copy(focusedPaneId = paneId)
    }

    fun closeTab(state: WorkbenchUiState, paneId: Int, docId: Long): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        val closingTab = pane.tabs.find { it.docId == docId }
        val remaining = pane.tabs.filterNot { it.docId == docId }
        val nextActive = if (pane.activeDocId == docId) {
            remaining.lastOrNull()?.docId
        } else {
            pane.activeDocId
        }
        val updatedPane = pane.copy(tabs = remaining, activeDocId = nextActive)

        // Close Rust doc only if no other split pane holds it open.
        val otherPane = if (paneId == 1) state.secondaryPane else state.primaryPane
        if (otherPane?.tabs?.none { it.docId == docId } != false) {
            coreClient.closeDocument(docId)
        }

        val updatedClosed = if (closingTab?.path != null) {
            (state.closedTabPaths.filterNot { it == closingTab.path } + closingTab.path).takeLast(20)
        } else {
            state.closedTabPaths
        }

        return if (paneId == 2 && remaining.isEmpty()) {
            state.copy(secondaryPane = null, focusedPaneId = 1, closedTabPaths = updatedClosed)
        } else {
            updatePane(state, updatedPane).copy(closedTabPaths = updatedClosed)
        }
    }

    fun toggleSplitEditor(state: WorkbenchUiState): WorkbenchUiState {
        if (state.secondaryPane != null) {
            val secTabs = state.secondaryPane.tabs
            secTabs.forEach { t ->
                if (state.primaryPane.tabs.none { it.docId == t.docId }) {
                    coreClient.closeDocument(t.docId)
                }
            }
            return state.copy(secondaryPane = null, focusedPaneId = 1)
        }
        val currentTab = state.focusedPane().activeTab()
        val second = if (currentTab != null) {
            EditorPaneState(paneId = 2, tabs = listOf(currentTab), activeDocId = currentTab.docId)
        } else {
            EditorPaneState(paneId = 2)
        }
        return state.copy(secondaryPane = second, focusedPaneId = 2)
    }

    fun focusPane(state: WorkbenchUiState, paneId: Int): WorkbenchUiState {
        if (paneId == 2 && state.secondaryPane == null) return state
        return state.copy(focusedPaneId = paneId)
    }

    fun saveActiveDocument(state: WorkbenchUiState): WorkbenchUiState {
        val tab = state.activeTab() ?: return state
        val meta = runCatching { coreClient.saveDocument(tab.docId) }.getOrElse { err ->
            return state.copy(statusMessage = "No se pudo guardar: ${err.message}")
        }
        return syncMetaAcrossPanes(state, meta).copy(statusMessage = "Guardado ${meta.title}")
    }

    fun executeKeyCommand(
        state: WorkbenchUiState,
        cmd: KeyCommand,
        clipboardTextProvider: () -> String,
        clipboardWriter: (String) -> Unit,
    ): WorkbenchUiState {
        val pane = state.focusedPane()
        val docId = pane.activeDocId
        val now = System.currentTimeMillis()

        return when (cmd) {
            KeyCommand.SAVE -> saveActiveDocument(state)
            KeyCommand.SAVE_ALL -> saveAllDocuments(state)
            KeyCommand.NEW_UNTITLED_FILE -> newUntitledFile(state)
            KeyCommand.REOPEN_CLOSED_TAB -> reopenClosedTab(state)
            KeyCommand.UNDO -> mutateDoc(state, docId, CoreEditorAction.Undo)
            KeyCommand.REDO -> mutateDoc(state, docId, CoreEditorAction.Redo)
            KeyCommand.SELECT_ALL -> mutateDoc(state, docId, CoreEditorAction.SelectAll)
            KeyCommand.SELECT_LINE -> mutateDoc(state, docId, CoreEditorAction.SelectLine)
            KeyCommand.SELECT_NEXT_OCCURRENCE -> mutateDoc(state, docId, CoreEditorAction.SelectNextOccurrence)
            KeyCommand.SELECT_ALL_OCCURRENCES -> mutateDoc(state, docId, CoreEditorAction.SelectAllOccurrences)
            KeyCommand.ADD_CURSOR_ABOVE -> mutateDoc(state, docId, CoreEditorAction.AddCursorVertical(-1))
            KeyCommand.ADD_CURSOR_BELOW -> mutateDoc(state, docId, CoreEditorAction.AddCursorVertical(1))
            KeyCommand.TOGGLE_COMMENT -> mutateDoc(state, docId, CoreEditorAction.ToggleComment(now))
            KeyCommand.MOVE_LINE_UP -> mutateDoc(state, docId, CoreEditorAction.MoveLines(-1, now))
            KeyCommand.MOVE_LINE_DOWN -> mutateDoc(state, docId, CoreEditorAction.MoveLines(1, now))
            KeyCommand.DUPLICATE_LINE_UP -> mutateDoc(state, docId, CoreEditorAction.DuplicateLines(true, now))
            KeyCommand.DUPLICATE_LINE_DOWN -> mutateDoc(state, docId, CoreEditorAction.DuplicateLines(false, now))
            KeyCommand.DELETE_LINE -> mutateDoc(state, docId, CoreEditorAction.DeleteLines(now))
            KeyCommand.INSERT_LINE_BELOW -> mutateDoc(state, docId, CoreEditorAction.InsertLineRelative(false, now))
            KeyCommand.INSERT_LINE_ABOVE -> mutateDoc(state, docId, CoreEditorAction.InsertLineRelative(true, now))
            KeyCommand.INDENT -> mutateDoc(state, docId, CoreEditorAction.Indent(now))
            KeyCommand.INDENT_LINE -> mutateDoc(state, docId, CoreEditorAction.IndentStrict(now))
            KeyCommand.OUTDENT -> mutateDoc(state, docId, CoreEditorAction.Outdent(now))
            KeyCommand.JUMP_TO_BRACKET -> mutateDoc(state, docId, CoreEditorAction.JumpToMatchingBracket)
            KeyCommand.COPY -> {
                if (docId != null) {
                    val selected = coreClient.getSelectedText(docId)
                    if (selected.isNotEmpty()) clipboardWriter(selected)
                }
                state
            }
            KeyCommand.CUT -> {
                if (docId != null) {
                    val cut = coreClient.cutSelectionOrLine(docId, now)
                    if (cut.isNotEmpty()) clipboardWriter(cut)
                    val meta = coreClient.getDocumentMeta(docId)
                    syncMetaAcrossPanes(state, meta).copy(mutationTick = state.mutationTick + 1)
                } else state
            }
            KeyCommand.PASTE -> {
                val clip = clipboardTextProvider()
                if (docId != null && clip.isNotEmpty()) {
                    mutateDoc(state, docId, CoreEditorAction.InsertText(clip, now))
                } else state
            }
            KeyCommand.FIND -> toggleFind(state, pane.paneId, replace = false)
            KeyCommand.REPLACE -> toggleFind(state, pane.paneId, replace = true)
            KeyCommand.QUICK_OPEN -> openQuickOpen(state)
            KeyCommand.COMMAND_PALETTE -> openCommandPalette(state)
            KeyCommand.GOTO_LINE -> if (docId != null) state.copy(overlay = WorkbenchOverlay.GoToLine("")) else state
            KeyCommand.GOTO_SYMBOL -> openGoToSymbol(state)
            KeyCommand.NAVIGATE_BACK -> navigateBack(state)
            KeyCommand.NAVIGATE_FORWARD -> navigateForward(state)
            KeyCommand.NEXT_PROBLEM -> jumpToProblem(state, forward = true)
            KeyCommand.PREV_PROBLEM -> jumpToProblem(state, forward = false)
            KeyCommand.TOGGLE_SIDEBAR -> toggleSidebar(state)
            KeyCommand.SHOW_EXPLORER -> state.copy(
                activeActivity = ActivitySection.EXPLORER,
                isSidebarVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.SHOW_SOURCE_CONTROL -> state.copy(
                activeActivity = ActivitySection.SOURCE_CONTROL,
                isSidebarVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.SHOW_RUN_DEBUG -> state.copy(
                activeActivity = ActivitySection.RUN_DEBUG,
                isSidebarVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.SHOW_EXTENSIONS -> state.copy(
                activeActivity = ActivitySection.LANGUAGES,
                isSidebarVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.TOGGLE_PANEL -> togglePanel(state)
            KeyCommand.SHOW_PROBLEMS -> state.copy(
                activePanelTab = BottomPanelTab.PROBLEMS,
                isPanelVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.SHOW_DEBUG_CONSOLE -> state.copy(
                activePanelTab = BottomPanelTab.DEBUG_CONSOLE,
                isPanelVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.NEW_TERMINAL -> state.copy(
                activePanelTab = BottomPanelTab.TERMINAL,
                isPanelVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.SPLIT_EDITOR -> toggleSplitEditor(state)
            KeyCommand.TOGGLE_ZEN_MODE -> toggleZenMode(state)
            KeyCommand.TOGGLE_WORD_WRAP -> toggleWordWrap(state)
            KeyCommand.CLOSE_TAB -> if (docId != null) closeTab(state, pane.paneId, docId) else state
            KeyCommand.NEXT_TAB -> {
                if (pane.tabs.size <= 1 || docId == null) state
                else {
                    val idx = pane.tabs.indexOfFirst { it.docId == docId }
                    val next = pane.tabs[(idx + 1) % pane.tabs.size]
                    selectTab(state, pane.paneId, next.docId)
                }
            }
            KeyCommand.ZOOM_IN -> adjustFontSize(state, 1)
            KeyCommand.ZOOM_OUT -> adjustFontSize(state, -1)
            KeyCommand.ZOOM_RESET -> resetFontSize(state)
            KeyCommand.OPEN_SETTINGS -> openSettingsFile(state)
            KeyCommand.OPEN_KEYBINDINGS -> state.copy(overlay = WorkbenchOverlay.KeyboardShortcuts(""))
            KeyCommand.OPEN_ABOUT -> state.copy(overlay = WorkbenchOverlay.AboutValCode)
            KeyCommand.OPEN_THEME_PICKER -> state.copy(
                activeActivity = ActivitySection.LANGUAGES,
                isSidebarVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.CLOSE_ALL_TABS -> {
                var next = state
                pane.tabs.toList().forEach { t ->
                    next = closeTab(next, pane.paneId, t.docId)
                }
                next
            }
            KeyCommand.GLOBAL_SEARCH -> state.copy(
                activeActivity = ActivitySection.SEARCH,
                isSidebarVisible = true,
                overlay = WorkbenchOverlay.None,
            )
            KeyCommand.CHANGE_LANGUAGE_MODE -> state.copy(
                overlay = WorkbenchOverlay.LanguagePicker(""),
            )
            KeyCommand.TRIGGER_COMPLETION,
            KeyCommand.GOTO_DEFINITION,
            KeyCommand.SHOW_HOVER,
            KeyCommand.FORMAT_DOCUMENT,
            KeyCommand.DEBUG_START_OR_CONTINUE,
            KeyCommand.DEBUG_STOP,
            KeyCommand.TOGGLE_BREAKPOINT,
            KeyCommand.DEBUG_STEP_OVER,
            KeyCommand.DEBUG_STEP_INTO,
            KeyCommand.DEBUG_STEP_OUT -> state
        }
    }

    fun toggleFind(state: WorkbenchUiState, paneId: Int, replace: Boolean): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        val next = if (!pane.findVisible || (replace && !pane.replaceVisible)) {
            pane.copy(findVisible = true, replaceVisible = replace)
        } else {
            pane.activeDocId?.let { coreClient.findInDocument(it, "", false) }
            pane.copy(findVisible = false, replaceVisible = false, findMatchCount = 0)
        }
        return updatePane(state, next)
    }

    fun updateFind(state: WorkbenchUiState, paneId: Int, query: String): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        val count = pane.activeDocId?.let { coreClient.findInDocument(it, query, false) } ?: 0
        return updatePane(state, pane.copy(findQuery = query, findMatchCount = count))
            .copy(mutationTick = state.mutationTick + 1)
    }

    fun updateReplaceQuery(state: WorkbenchUiState, paneId: Int, replaceQuery: String): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        return updatePane(state, pane.copy(replaceQuery = replaceQuery))
    }

    fun replaceInActive(state: WorkbenchUiState, paneId: Int, replaceAll: Boolean): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        val docId = pane.activeDocId ?: return state
        val replaced = coreClient.replaceInDocument(
            docId = docId,
            query = pane.findQuery,
            replacement = pane.replaceQuery,
            caseSensitive = false,
            replaceAll = replaceAll,
            timestampMs = System.currentTimeMillis(),
        )
        val remaining = coreClient.findInDocument(docId, pane.findQuery, false)
        val meta = coreClient.getDocumentMeta(docId)
        return syncMetaAcrossPanes(
            updatePane(state, pane.copy(findMatchCount = remaining)),
            meta,
        ).copy(
            mutationTick = state.mutationTick + 1,
            statusMessage = "Reemplazadas $replaced coincidencia(s)",
        )
    }

    fun toggleDirectory(state: WorkbenchUiState, dirPath: String): WorkbenchUiState {
        val nextExpanded = state.expandedDirs.toMutableSet()
        if (!nextExpanded.add(dirPath)) {
            nextExpanded.remove(dirPath)
        }
        return state.copy(
            expandedDirs = nextExpanded,
            fileTree = buildFileTree(state.workspaceRoot, nextExpanded, useTermux = state.isTermuxWorkspace),
        )
    }

    fun createWorkspaceEntry(
        state: WorkbenchUiState,
        parentDir: String,
        rawName: String,
        isDir: Boolean,
    ): WorkbenchUiState {
        val clean = rawName.trim().trim('/')
        if (clean.isEmpty() || clean.contains("..")) {
            return state.copy(overlay = WorkbenchOverlay.None, statusMessage = "Nombre inválido")
        }
        val target = "${parentDir.trimEnd('/')}/$clean"
        runCatching {
            val remote = state.isTermuxWorkspace || target.startsWith("/data/data/com.termux/")
            if (remote) {
                if (isDir) coreClient.termuxCreateDir(target) else coreClient.termuxCreateFile(target)
            } else {
                if (isDir) coreClient.createDir(target) else coreClient.createFile(target)
            }
        }.onFailure { err ->
            return state.copy(overlay = WorkbenchOverlay.None, statusMessage = "Error: ${err.message}")
        }
        val expanded = state.expandedDirs + parentDir
        val refreshed = state.copy(
            expandedDirs = expanded,
            fileTree = buildFileTree(state.workspaceRoot, expanded, useTermux = state.isTermuxWorkspace),
            overlay = WorkbenchOverlay.None,
            statusMessage = "Creado $clean",
        )
        return if (!isDir) openFile(refreshed, target) else refreshed
    }

    fun openQuickOpen(state: WorkbenchUiState): WorkbenchUiState {
        val results = runCatching {
            coreClient.quickOpenSearch(state.workspaceRoot, "", 40)
        }.getOrDefault(emptyList())
        return state.copy(overlay = WorkbenchOverlay.QuickOpen("", results))
    }

    fun updateQuickOpenQuery(state: WorkbenchUiState, query: String): WorkbenchUiState {
        val results = runCatching {
            coreClient.quickOpenSearch(state.workspaceRoot, query, 40)
        }.getOrDefault(emptyList())
        return state.copy(overlay = WorkbenchOverlay.QuickOpen(query, results))
    }

    fun openCommandPalette(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(overlay = WorkbenchOverlay.CommandPalette(""))

    fun updateCommandPaletteQuery(state: WorkbenchUiState, query: String): WorkbenchUiState =
        state.copy(overlay = WorkbenchOverlay.CommandPalette(query))

    fun setThemeByName(state: WorkbenchUiState, name: String): WorkbenchUiState {
        val tokens = ValCodeThemeTokens.fromCoreTheme(coreClient.setTheme(name))
        val updatedSettings = state.settings.copy(colorTheme = tokens.name)
        coreClient.updateSettings(updatedSettings)
        return state.copy(
            theme = tokens,
            settings = updatedSettings,
            overlay = WorkbenchOverlay.None,
            statusMessage = "Tema aplicado: ${tokens.name}",
        )
    }

    fun toggleTheme(state: WorkbenchUiState): WorkbenchUiState {
        val next = if (state.theme.isDark) "Light Modern" else "Dark Modern"
        return setThemeByName(state, next)
    }

    fun importVsix(state: WorkbenchUiState, vsixPath: String, storageDir: String): WorkbenchUiState {
        val summary = runCatching { coreClient.importVsixFile(vsixPath, storageDir) }.getOrElse { err ->
            return state.copy(statusMessage = "VSIX rechazado: ${err.message}")
        }
        val themes = coreClient.listThemes()
        val iconThemes = runCatching { coreClient.listIconThemes() }.getOrDefault(state.iconThemesList)
        var next = summary.importedThemes.firstOrNull()?.let { themeName ->
            runCatching { setThemeByName(state, themeName) }.getOrNull()
        } ?: state
        summary.importedIconThemes.firstOrNull()?.let { iconName ->
            runCatching { setIconThemeByName(next, iconName) }.getOrNull()?.let { applied ->
                next = applied
            }
        }

        val iconNote = if (summary.importedIconThemes.isNotEmpty()) {
            ", ${summary.importedIconThemes.size} iconos"
        } else {
            ""
        }
        return next.copy(
            themesList = themes,
            iconThemesList = iconThemes,
            statusMessage = "VSIX '${summary.extensionName}': ${summary.importedThemes.size} temas, ${summary.importedGrammars.size} gramáticas$iconNote (${summary.ignoredScriptsCount} scripts ignorados)",
        )
    }

    fun toggleMinimap(state: WorkbenchUiState): WorkbenchUiState {
        val next = state.settings.copy(minimapEnabled = !state.settings.minimapEnabled)
        coreClient.updateSettings(next)
        return state.copy(settings = next, overlay = WorkbenchOverlay.None)
    }

    fun adjustFontSize(state: WorkbenchUiState, deltaSp: Int): WorkbenchUiState {
        val nextSize = (state.settings.fontSize + deltaSp).coerceIn(8, 36)
        val next = state.settings.copy(fontSize = nextSize)
        coreClient.updateSettings(next)
        return state.copy(settings = next)
    }

    fun toggleStickyScroll(state: WorkbenchUiState): WorkbenchUiState {
        val next = state.settings.copy(stickyScrollEnabled = !state.settings.stickyScrollEnabled)
        coreClient.updateSettings(next)
        return state.copy(
            settings = next,
            mutationTick = state.mutationTick + 1,
            statusMessage = "Sticky Scroll: ${if (next.stickyScrollEnabled) "activado" else "oculto"}",
        )
    }

    fun toggleWordWrap(state: WorkbenchUiState): WorkbenchUiState {
        val wrapped = if (state.settings.wordWrap == "on") "off" else "on"
        val next = state.settings.copy(wordWrap = wrapped)
        coreClient.updateSettings(next)
        return state.copy(
            settings = next,
            statusMessage = "Ajuste de línea: ${if (wrapped == "on") "on" else "off"}",
        )
    }

    fun toggleAutoSave(state: WorkbenchUiState): WorkbenchUiState {
        val mode = if (state.settings.autoSave == "afterDelay") "off" else "afterDelay"
        val next = state.settings.copy(autoSave = mode)
        coreClient.updateSettings(next)
        return state.copy(
            settings = next,
            statusMessage = "Auto-guardado: ${if (mode == "afterDelay") "tras pausa" else "manual"}",
        )
    }

    fun resetFontSize(state: WorkbenchUiState): WorkbenchUiState {
        val next = state.settings.copy(fontSize = 14)
        coreClient.updateSettings(next)
        return state.copy(settings = next, statusMessage = "Zoom restablecido (14sp)")
    }

    fun setTopMenu(state: WorkbenchUiState, category: TopMenuCategory?): WorkbenchUiState =
        state.copy(activeTopMenu = category)

    fun newUntitledFile(state: WorkbenchUiState): WorkbenchUiState {
        val seq = state.untitledSeq
        val name = "Untitled-$seq"
        val meta = runCatching { coreClient.openScratch(name, "", null) }.getOrElse { err ->
            return state.copy(statusMessage = "Error creando archivo: ${err.message}")
        }
        val updatedPane = attachMetaToPane(state.focusedPane(), meta)
        return updatePane(recordNavigation(state), updatedPane).copy(
            untitledSeq = seq + 1,
            overlay = WorkbenchOverlay.None,
            activeTopMenu = null,
            cursorLine = 1,
            cursorCol = 1,
            statusMessage = "Creado $name",
        )
    }

    fun saveAllDocuments(state: WorkbenchUiState): WorkbenchUiState {
        val allDirtyWithPaths = (state.primaryPane.tabs + state.secondaryPane?.tabs.orEmpty())
            .distinctBy { it.docId }
            .filter { it.isDirty && it.path != null }
        if (allDirtyWithPaths.isEmpty()) {
            return state.copy(statusMessage = "Todos los archivos con ruta ya están guardados")
        }
        var current = state
        var savedCount = 0
        for (tab in allDirtyWithPaths) {
            runCatching { coreClient.saveDocument(tab.docId) }.onSuccess { meta ->
                current = syncMetaAcrossPanes(current, meta)
                savedCount++
            }
        }
        return current.copy(statusMessage = "Guardado(s) $savedCount archivo(s)")
    }

    fun reopenClosedTab(state: WorkbenchUiState): WorkbenchUiState {
        val lastPath = state.closedTabPaths.lastOrNull()
            ?: return state.copy(statusMessage = "No hay pestañas cerradas recientes")
        val trimmed = state.closedTabPaths.dropLast(1)
        return openFile(state.copy(closedTabPaths = trimmed), lastPath)
    }

    fun toggleZenMode(state: WorkbenchUiState): WorkbenchUiState {
        return if (!state.isZenMode) {
            state.copy(
                isZenMode = true,
                preZenSidebarVisible = state.isSidebarVisible,
                preZenPanelVisible = state.isPanelVisible,
                isSidebarVisible = false,
                isPanelVisible = false,
                activeTopMenu = null,
                overlay = WorkbenchOverlay.None,
                statusMessage = "Modo Zen activado (Ctrl+K Z para salir)",
            )
        } else {
            state.copy(
                isZenMode = false,
                isSidebarVisible = state.preZenSidebarVisible,
                isPanelVisible = state.preZenPanelVisible,
                activeTopMenu = null,
                statusMessage = null,
            )
        }
    }

    fun recordNavigation(state: WorkbenchUiState): WorkbenchUiState {
        val tab = state.activeTab() ?: return state
        val pt = NavigationPoint(
            path = tab.path,
            docId = tab.docId,
            line0Based = (state.cursorLine - 1).coerceAtLeast(0),
            colUtf16 = (state.cursorCol - 1).coerceAtLeast(0),
        )
        if (state.navBackStack.lastOrNull() == pt) return state
        return state.copy(
            navBackStack = (state.navBackStack + pt).takeLast(50),
            navForwardStack = emptyList(),
        )
    }

    fun navigateBack(state: WorkbenchUiState): WorkbenchUiState {
        val target = state.navBackStack.lastOrNull() ?: return state
        val remainingBack = state.navBackStack.dropLast(1)
        val curPt = state.activeTab()?.let { tab ->
            NavigationPoint(
                path = tab.path,
                docId = tab.docId,
                line0Based = (state.cursorLine - 1).coerceAtLeast(0),
                colUtf16 = (state.cursorCol - 1).coerceAtLeast(0),
            )
        }
        val nextFwd = if (curPt != null) (state.navForwardStack + curPt).takeLast(50) else state.navForwardStack
        val base = state.copy(navBackStack = remainingBack, navForwardStack = nextFwd)
        return jumpToNavPoint(base, target)
    }

    fun navigateForward(state: WorkbenchUiState): WorkbenchUiState {
        val target = state.navForwardStack.lastOrNull() ?: return state
        val remainingFwd = state.navForwardStack.dropLast(1)
        val curPt = state.activeTab()?.let { tab ->
            NavigationPoint(
                path = tab.path,
                docId = tab.docId,
                line0Based = (state.cursorLine - 1).coerceAtLeast(0),
                colUtf16 = (state.cursorCol - 1).coerceAtLeast(0),
            )
        }
        val nextBack = if (curPt != null) (state.navBackStack + curPt).takeLast(50) else state.navBackStack
        val base = state.copy(navBackStack = nextBack, navForwardStack = remainingFwd)
        return jumpToNavPoint(base, target)
    }

    private fun jumpToNavPoint(state: WorkbenchUiState, pt: NavigationPoint): WorkbenchUiState {
        return if (pt.path != null) {
            jumpToFileLocation(state, pt.path, pt.line0Based, pt.colUtf16)
        } else {
            val pane = state.focusedPane()
            if (pane.tabs.any { it.docId == pt.docId }) {
                runCatching { coreClient.jumpToLocation(pt.docId, pt.line0Based, pt.colUtf16) }
                selectTab(state, pane.paneId, pt.docId).copy(
                    cursorLine = pt.line0Based + 1,
                    cursorCol = pt.colUtf16 + 1,
                    mutationTick = state.mutationTick + 1,
                )
            } else state
        }
    }

    fun jumpToProblem(state: WorkbenchUiState, forward: Boolean): WorkbenchUiState {
        val diags = state.diagnostics
        if (diags.isEmpty()) {
            return state.copy(statusMessage = "0 problemas detectados")
        }
        val activePath = state.activeTab()?.path
        val curLine0 = (state.cursorLine - 1).coerceAtLeast(0)
        val chosen = if (forward) {
            diags.firstOrNull { it.path == activePath && it.line > curLine0 } ?: diags.first()
        } else {
            diags.lastOrNull { it.path == activePath && it.line < curLine0 } ?: diags.last()
        }
        val recorded = recordNavigation(state)
        return jumpToFileLocation(recorded, chosen.path, chosen.line, chosen.startColUtf16)
            .copy(statusMessage = chosen.message)
    }

    fun openGoToSymbol(state: WorkbenchUiState): WorkbenchUiState {
        val docId = state.activeTab()?.docId ?: return state
        val syms = runCatching { coreClient.listDocumentSymbols(docId) }.getOrDefault(emptyList())
        return state.copy(
            overlay = WorkbenchOverlay.GoToSymbol("", syms),
            activeTopMenu = null,
        )
    }

    fun renameWorkspaceEntry(
        state: WorkbenchUiState,
        oldPath: String,
        newName: String,
        isDir: Boolean,
    ): WorkbenchUiState {
        val clean = newName.trim().trim('/')
        if (clean.isEmpty() || clean.contains("..") || clean.contains('/')) {
            return state.copy(overlay = WorkbenchOverlay.None, statusMessage = "Nombre inválido")
        }
        val parent = oldPath.substringBeforeLast('/', "")
        val newPath = if (parent.isEmpty()) clean else "$parent/$clean"
        if (newPath == oldPath) {
            return state.copy(overlay = WorkbenchOverlay.None)
        }
        runCatching {
            val remote = state.isTermuxWorkspace || oldPath.startsWith("/data/data/com.termux/")
            if (remote) {
                coreClient.termuxRenamePath(oldPath, newPath)
            } else {
                coreClient.renamePath(oldPath, newPath)
            }
        }.onFailure { err ->
            return state.copy(overlay = WorkbenchOverlay.None, statusMessage = "Error renombrando: ${err.message}")
        }

        val updatedExpanded = if (isDir) {
            state.expandedDirs.map { dir ->
                when {
                    dir == oldPath -> newPath
                    dir.startsWith("$oldPath/") -> "$newPath/${dir.removePrefix("$oldPath/")}"
                    else -> dir
                }
            }.toSet()
        } else {
            state.expandedDirs
        }

        var next = state.copy(
            expandedDirs = updatedExpanded,
            fileTree = buildFileTree(state.workspaceRoot, updatedExpanded, useTermux = state.isTermuxWorkspace),
            overlay = WorkbenchOverlay.None,
            statusMessage = "Renombrado a $clean",
        )
        if (!isDir) {
            val openMatch = (next.primaryPane.tabs + next.secondaryPane?.tabs.orEmpty())
                .find { it.path == oldPath && !it.isDirty }
            if (openMatch != null) {
                next = closeTab(next, next.focusedPaneId, openMatch.docId)
                next = openFile(next, newPath)
            }
        }
        return next
    }

    fun openSettingsFile(state: WorkbenchUiState): WorkbenchUiState {
        val path = state.globalSettingsPath ?: "${state.workspaceRoot}/.vscode/settings.json"
        val f = File(path)
        if (!f.exists()) {
            f.parentFile?.mkdirs()
            f.writeText(
                """
                {
                  "workbench.colorTheme": "${state.theme.name}",
                  "workbench.iconTheme": "${state.settings.iconTheme}",
                  "editor.fontSize": ${state.settings.fontSize},
                  "editor.tabSize": ${state.settings.tabSize},
                  "editor.minimap.enabled": ${state.settings.minimapEnabled},
                  "valcode.inputMode": "${state.settings.inputMode}"
                }
                """.trimIndent() + "\n",
            )
        }
        return openFile(state, path)
    }

    fun onViewportUpdated(
        state: WorkbenchUiState,
        docId: Long,
        version: Long,
        line: Int,
        col: Int,
        symbol: String?,
    ): WorkbenchUiState {
        val meta = runCatching { coreClient.getDocumentMeta(docId) }.getOrNull()
        var next = if (meta != null) syncMetaAcrossPanes(state, meta) else state
        val pane = next.focusedPane()
        if (pane.activeDocId == docId) {
            next = updatePane(next, pane.copy(breadcrumbSymbol = symbol))
                .copy(cursorLine = line, cursorCol = col)
        }
        return next
    }

    fun resizeSidebar(state: WorkbenchUiState, deltaDp: Float): WorkbenchUiState =
        state.copy(sidebarWidthDp = (state.sidebarWidthDp + deltaDp).coerceIn(180f, 420f))

    fun resizeBottomPanel(state: WorkbenchUiState, deltaDp: Float): WorkbenchUiState =
        state.copy(
            bottomPanelHeightDp = (state.bottomPanelHeightDp - deltaDp).coerceIn(150f, 560f),
            isBottomPanelMaximized = false,
        )

    fun toggleMaximizeBottomPanel(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(isBottomPanelMaximized = !state.isBottomPanelMaximized)

    fun selectActivity(state: WorkbenchUiState, section: ActivitySection): WorkbenchUiState {
        return if (state.activeActivity == section) {
            state.copy(isSidebarVisible = !state.isSidebarVisible)
        } else {
            state.copy(activeActivity = section, isSidebarVisible = true)
        }
    }

    fun toggleSidebar(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(isSidebarVisible = !state.isSidebarVisible)

    fun togglePanel(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(isPanelVisible = !state.isPanelVisible)

    fun selectPanelTab(state: WorkbenchUiState, tab: BottomPanelTab): WorkbenchUiState =
        state.copy(activePanelTab = tab, isPanelVisible = true)

    fun setStatusMessage(state: WorkbenchUiState, msg: String?): WorkbenchUiState =
        state.copy(statusMessage = msg)

    fun setOverlay(state: WorkbenchUiState, overlay: WorkbenchOverlay): WorkbenchUiState =
        state.copy(overlay = overlay)

    fun updateTermuxEnv(state: WorkbenchUiState, env: TermuxEnvironmentCheck): WorkbenchUiState =
        state.copy(termuxEnv = env)

    fun setConnectingAgent(
        state: WorkbenchUiState,
        connecting: Boolean,
        setupCommand: String? = state.termuxSetupCommand,
        statusMessage: String? = state.statusMessage,
        errorMessage: String? = if (connecting) null else state.termuxErrorMessage,
    ): WorkbenchUiState = state.copy(
        isConnectingAgent = connecting,
        termuxSetupCommand = setupCommand,
        statusMessage = statusMessage,
        termuxErrorMessage = errorMessage,
    )

    fun onAgentConnected(
        state: WorkbenchUiState,
        status: CoreAgentStatus,
        ptyChannelId: Int?,
    ): WorkbenchUiState {
        val tabs = if (ptyChannelId != null) {
            listOf(TerminalTabState(channelId = ptyChannelId, label = "bash #1"))
        } else {
            emptyList()
        }
        return state.copy(
            agentStatus = status,
            isConnectingAgent = false,
            termuxSetupCommand = null,
            termuxErrorMessage = null,
            ptyChannelId = ptyChannelId,
            ptyExitCode = null,
            terminalTabs = tabs,
            isPanelVisible = true,
            activePanelTab = BottomPanelTab.TERMINAL,
            statusMessage = "Termux ARM64 conectado (PID ${status.pid}, ${status.lastRttMs} ms)",
        )
    }

    /**
     * Reanudación con el mismo agente tras perder la conexión: las pestañas siguen vivas y solo
     * se dan por cerradas las que el agente ya no conserva.
     */
    fun onAgentResumed(
        state: WorkbenchUiState,
        status: CoreAgentStatus,
        lostChannels: List<Int>,
    ): WorkbenchUiState {
        var next = state.copy(
            agentStatus = status,
            isConnectingAgent = false,
            termuxErrorMessage = null,
            statusMessage = "Reconectado con valcode-agent (${status.lastRttMs} ms)",
        )
        for (channelId in lostChannels) {
            next = markTerminalTabExited(next, channelId, -1)
        }
        return next
    }

    /**
     * Agente nuevo porque el anterior ya no existía (Termux reiniciado o HyperOS lo cerró):
     * las pestañas previas quedan cerradas pero conservan su historial, y se abre otra shell.
     */
    fun onAgentRelaunched(
        state: WorkbenchUiState,
        status: CoreAgentStatus,
        newChannelId: Int,
    ): WorkbenchUiState {
        val previous = state.terminalTabs.map { if (it.exitCode == null) it.copy(exitCode = -1) else it }
        val tab = TerminalTabState(channelId = newChannelId, label = "bash #${previous.size + 1}")
        return state.copy(
            agentStatus = status,
            isConnectingAgent = false,
            termuxSetupCommand = null,
            termuxErrorMessage = null,
            terminalTabs = previous + tab,
            ptyChannelId = newChannelId,
            ptyExitCode = null,
            isPanelVisible = true,
            activePanelTab = BottomPanelTab.TERMINAL,
            statusMessage = "Termux se reinició: se abrió una sesión nueva (PID ${status.pid})",
        )
    }

    fun onAgentDisconnected(
        state: WorkbenchUiState,
        reason: String? = null,
        errorReason: String? = null,
    ): WorkbenchUiState = state.copy(
        agentStatus = CoreAgentStatus.DISCONNECTED,
        isConnectingAgent = false,
        ptyChannelId = null,
        ptyExitCode = null,
        terminalTabs = emptyList(),
        lspServers = emptyList(),
        diagnostics = emptyList(),
        statusMessage = reason ?: "Desconectado de valcode-agent",
        termuxErrorMessage = errorReason,
    )

    fun setPtySession(
        state: WorkbenchUiState,
        channelId: Int?,
        exitCode: Int? = null,
    ): WorkbenchUiState = state.copy(
        ptyChannelId = channelId,
        ptyExitCode = exitCode,
    )

    fun addTerminalTab(state: WorkbenchUiState, channelId: Int): WorkbenchUiState {
        val num = state.terminalTabs.size + 1
        val tab = TerminalTabState(channelId = channelId, label = "bash #$num")
        return state.copy(
            terminalTabs = state.terminalTabs + tab,
            ptyChannelId = channelId,
            ptyExitCode = null,
            isPanelVisible = true,
            activePanelTab = BottomPanelTab.TERMINAL,
        )
    }

    fun selectTerminalTab(
        state: WorkbenchUiState,
        channelId: Int,
        snapshot: TerminalSnapshot,
    ): WorkbenchUiState {
        val tab = state.terminalTabs.find { it.channelId == channelId } ?: return state
        return state.copy(
            ptyChannelId = tab.channelId,
            ptyExitCode = tab.exitCode,
            terminalSnapshot = snapshot,
        )
    }

    fun markTerminalTabExited(
        state: WorkbenchUiState,
        channelId: Int,
        exitCode: Int,
    ): WorkbenchUiState {
        val updated = state.terminalTabs.map {
            if (it.channelId == channelId) it.copy(exitCode = exitCode) else it
        }
        return state.copy(
            terminalTabs = updated,
            ptyExitCode = if (state.ptyChannelId == channelId) exitCode else state.ptyExitCode,
        )
    }

    fun removeTerminalTab(state: WorkbenchUiState, channelId: Int): WorkbenchUiState {
        val remaining = state.terminalTabs.filterNot { it.channelId == channelId }
        val nextActive = if (state.ptyChannelId == channelId) remaining.lastOrNull() else remaining.find { it.channelId == state.ptyChannelId }
        return state.copy(
            terminalTabs = remaining,
            ptyChannelId = nextActive?.channelId,
            ptyExitCode = nextActive?.exitCode,
        )
    }

    fun updateTerminalSnapshot(
        state: WorkbenchUiState,
        snapshot: TerminalSnapshot,
    ): WorkbenchUiState = state.copy(terminalSnapshot = snapshot)

    fun setActiveDocumentLanguage(state: WorkbenchUiState, languageId: String): WorkbenchUiState {
        val docId = state.activeTab()?.docId ?: return state.copy(overlay = WorkbenchOverlay.None)
        val meta = runCatching { coreClient.setDocumentLanguage(docId, languageId) }.getOrElse { err ->
            return state.copy(
                overlay = WorkbenchOverlay.None,
                statusMessage = "Error cambiando lenguaje: ${err.message}",
            )
        }
        return syncMetaAcrossPanes(state, meta).copy(
            overlay = WorkbenchOverlay.None,
            mutationTick = state.mutationTick + 1,
            statusMessage = "Lenguaje cambiado a ${meta.languageId}",
        )
    }

    fun jumpToFileLocation(
        state: WorkbenchUiState,
        path: String,
        line0Based: Int,
        colUtf16: Int = 0,
    ): WorkbenchUiState {
        val opened = if (state.activeTab()?.path == path) {
            state
        } else {
            openFile(state, path)
        }
        val docId = opened.activeTab()?.docId ?: return opened
        runCatching { coreClient.jumpToLocation(docId, line0Based, colUtf16) }
        return opened.copy(
            cursorLine = line0Based + 1,
            cursorCol = colUtf16 + 1,
            mutationTick = opened.mutationTick + 1,
            overlay = WorkbenchOverlay.None,
        )
    }

    fun deleteWorkspaceEntry(
        state: WorkbenchUiState,
        path: String,
        isDir: Boolean,
    ): WorkbenchUiState {
        runCatching {
            val remote = state.isTermuxWorkspace || path.startsWith("/data/data/com.termux/")
            if (remote) {
                coreClient.termuxDeletePath(path, recursive = isDir)
            } else {
                coreClient.deletePath(path)
            }
        }.onFailure { err ->
            return state.copy(statusMessage = "Error eliminando: ${err.message}")
        }
        return state.copy(
            fileTree = buildFileTree(state.workspaceRoot, state.expandedDirs, useTermux = state.isTermuxWorkspace),
            statusMessage = "Eliminado ${path.substringAfterLast('/')}",
        )
    }

    fun updateSearchState(
        state: WorkbenchUiState,
        query: String = state.searchQuery,
        caseSensitive: Boolean = state.searchCaseSensitive,
        searching: Boolean = state.isSearching,
        results: List<CoreWorkspaceSearchFile> = state.searchResults,
    ): WorkbenchUiState = state.copy(
        searchQuery = query,
        searchCaseSensitive = caseSensitive,
        isSearching = searching,
        searchResults = results,
    )

    fun updateGitStatus(
        state: WorkbenchUiState,
        status: CoreGitStatus,
        busy: Boolean = false,
    ): WorkbenchUiState = state.copy(gitStatus = status, isGitBusy = busy)

    fun updateGitCommitMessage(state: WorkbenchUiState, msg: String): WorkbenchUiState =
        state.copy(gitCommitMessage = msg)

    fun setGitBusy(state: WorkbenchUiState, busy: Boolean): WorkbenchUiState =
        state.copy(isGitBusy = busy)

    fun updateLspState(
        state: WorkbenchUiState,
        diagnostics: List<CoreLspDiagnostic>,
        servers: List<CoreLspServerStatus>,
    ): WorkbenchUiState = state.copy(
        diagnostics = diagnostics,
        lspServers = servers,
        mutationTick = state.mutationTick + 1,
    )

    fun updateDetectedTools(
        state: WorkbenchUiState,
        toolPaths: Map<String, String?>,
    ): WorkbenchUiState = state.copy(detectedToolPaths = toolPaths)

    fun selectExtensionsSubTab(state: WorkbenchUiState, tab: ExtensionsSubTab): WorkbenchUiState =
        state.copy(extensionsSubTab = tab)

    fun updateMarketplaceState(
        state: WorkbenchUiState,
        query: String = state.marketplaceQuery,
        category: String? = state.marketplaceCategory,
        loading: Boolean = state.isLoadingMarketplace,
        results: List<MarketplaceExtension> = state.marketplaceResults,
    ): WorkbenchUiState = state.copy(
        marketplaceQuery = query,
        marketplaceCategory = category,
        isLoadingMarketplace = loading,
        marketplaceResults = results,
    )

    fun setInstallingExtension(state: WorkbenchUiState, extId: String?): WorkbenchUiState =
        state.copy(installingExtensionId = extId)

    fun updateInstalledExtensions(
        state: WorkbenchUiState,
        installed: List<CoreInstalledExtension>,
    ): WorkbenchUiState = state.copy(
        installedExtensions = installed,
        themesList = coreClient.listThemes(),
        iconThemesList = runCatching { coreClient.listIconThemes() }.getOrDefault(state.iconThemesList),
    )

    fun resolveEffectiveInputMode(modeStr: String, hardwareKeyboardAttached: Boolean): InputMode =
        when (modeStr.lowercase()) {
            "touch" -> InputMode.TOUCH
            "auto" -> if (hardwareKeyboardAttached) InputMode.DESKTOP else InputMode.TOUCH
            else -> InputMode.DESKTOP
        }

    fun applyHardwareKeyboardState(
        state: WorkbenchUiState,
        hardwareKeyboardAttached: Boolean,
    ): WorkbenchUiState = state.copy(
        effectiveInputMode = resolveEffectiveInputMode(state.settings.inputMode, hardwareKeyboardAttached),
    )

    fun cycleInputMode(
        state: WorkbenchUiState,
        hardwareKeyboardAttached: Boolean = true,
    ): WorkbenchUiState {
        val nextMode = when (state.settings.inputMode.lowercase()) {
            "desktop" -> "touch"
            "touch" -> "auto"
            else -> "desktop"
        }
        val updatedSettings = state.settings.copy(inputMode = nextMode)
        coreClient.updateSettings(updatedSettings)
        val effective = resolveEffectiveInputMode(nextMode, hardwareKeyboardAttached)
        val label = when (nextMode) {
            "touch" -> "Táctil (Touch)"
            "auto" -> "Auto (${if (effective == InputMode.DESKTOP) "Desktop" else "Táctil"})"
            else -> "Ordenador (Desktop)"
        }
        return state.copy(
            settings = updatedSettings,
            effectiveInputMode = effective,
            overlay = WorkbenchOverlay.None,
            statusMessage = "Modo de entrada: $label",
        )
    }

    fun setIconThemeByName(state: WorkbenchUiState, name: String): WorkbenchUiState {
        val resolved = runCatching { coreClient.setIconTheme(name) }.getOrElse { err ->
            return state.copy(statusMessage = "Icon theme error: ${err.message}")
        }
        val updatedSettings = state.settings.copy(iconTheme = resolved)
        coreClient.updateSettings(updatedSettings)
        return state.copy(
            settings = updatedSettings,
            mutationTick = state.mutationTick + 1,
            statusMessage = "Iconos aplicados: $resolved",
        )
    }

    fun updateDapSnapshot(state: WorkbenchUiState, snap: CoreDapSnapshot): WorkbenchUiState =
        state.copy(dapSnapshot = snap, mutationTick = state.mutationTick + 1)

    fun updateBreakpoints(state: WorkbenchUiState, bps: List<CoreDapBreakpoint>): WorkbenchUiState =
        state.copy(breakpoints = bps, mutationTick = state.mutationTick + 1)

    fun updateDapArgsInput(state: WorkbenchUiState, args: String): WorkbenchUiState =
        state.copy(dapArgsInput = args)

    fun updateDebugConsoleInput(state: WorkbenchUiState, expr: String): WorkbenchUiState =
        state.copy(debugConsoleInput = expr)

    fun addWatchExpression(state: WorkbenchUiState, expr: String): WorkbenchUiState {
        val clean = expr.trim()
        if (clean.isEmpty() || state.watchExpressions.contains(clean)) return state
        return state.copy(watchExpressions = state.watchExpressions + clean)
    }

    fun removeWatchExpression(state: WorkbenchUiState, expr: String): WorkbenchUiState = state.copy(
        watchExpressions = state.watchExpressions.filterNot { it == expr },
        watchValues = state.watchValues - expr,
    )

    fun updateWatchValues(state: WorkbenchUiState, values: Map<String, String>): WorkbenchUiState =
        state.copy(watchValues = values)

    fun updateWasmPlugins(state: WorkbenchUiState, plugins: List<CoreWasmPlugin>): WorkbenchUiState =
        state.copy(wasmPlugins = plugins)

    private fun mutateDoc(
        state: WorkbenchUiState,
        docId: Long?,
        action: CoreEditorAction,
    ): WorkbenchUiState {
        val id = docId ?: return state
        coreClient.applyAction(id, action)
        val meta = coreClient.getDocumentMeta(id)
        return syncMetaAcrossPanes(state, meta).copy(mutationTick = state.mutationTick + 1)
    }

    private fun attachMetaToPane(pane: EditorPaneState, meta: CoreDocumentMeta): EditorPaneState {
        val newTab = OpenTab(
            docId = meta.docId,
            title = meta.title,
            path = meta.path,
            languageId = meta.languageId,
            isDirty = meta.isDirty,
            lineEnding = meta.lineEnding,
        )
        val updatedTabs = if (pane.tabs.any { it.docId == meta.docId }) {
            pane.tabs.map { if (it.docId == meta.docId) newTab else it }
        } else {
            pane.tabs + newTab
        }
        return pane.copy(tabs = updatedTabs, activeDocId = meta.docId)
    }

    private fun syncMetaAcrossPanes(state: WorkbenchUiState, meta: CoreDocumentMeta): WorkbenchUiState {
        fun updateList(list: List<OpenTab>): List<OpenTab> = list.map { t ->
            if (t.docId == meta.docId) {
                t.copy(
                    title = meta.title,
                    path = meta.path,
                    languageId = meta.languageId,
                    isDirty = meta.isDirty,
                    lineEnding = meta.lineEnding,
                    version = t.version + 1,
                )
            } else t
        }

        return state.copy(
            primaryPane = state.primaryPane.copy(tabs = updateList(state.primaryPane.tabs)),
            secondaryPane = state.secondaryPane?.let { it.copy(tabs = updateList(it.tabs)) },
        )
    }

    private fun paneById(state: WorkbenchUiState, paneId: Int): EditorPaneState? =
        if (paneId == 1) state.primaryPane else state.secondaryPane

    private fun updatePane(state: WorkbenchUiState, pane: EditorPaneState): WorkbenchUiState =
        if (pane.paneId == 1) state.copy(primaryPane = pane) else state.copy(secondaryPane = pane)

    fun buildFileTree(
        root: String,
        expandedDirs: Set<String>,
        useTermux: Boolean = false,
    ): List<FileTreeNode> {
        val out = mutableListOf<FileTreeNode>()
        fun walk(dirPath: String, depth: Int) {
            if (depth > 6) return
            val entries = runCatching {
                if (useTermux) coreClient.termuxListDirectory(dirPath, false)
                else coreClient.listDirectory(dirPath, false)
            }.getOrDefault(emptyList())
            for (entry in entries) {
                val expanded = entry.isDir && expandedDirs.contains(entry.path)
                out.add(FileTreeNode(depth = depth, entry = entry, isExpanded = expanded))
                if (expanded) {
                    walk(entry.path, depth + 1)
                }
            }
        }
        walk(root, 0)
        return out
    }
}
