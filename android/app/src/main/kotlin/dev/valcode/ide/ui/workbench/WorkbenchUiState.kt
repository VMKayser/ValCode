package dev.valcode.ide.ui.workbench

import dev.valcode.ide.bridge.CoreAgentStatus
import dev.valcode.ide.bridge.CoreCodeAction
import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreConflictSide
import dev.valcode.ide.bridge.CoreDapBreakpoint
import dev.valcode.ide.bridge.CoreDapSnapshot
import dev.valcode.ide.bridge.CoreDirEntry
import dev.valcode.ide.bridge.CoreDocumentMeta
import dev.valcode.ide.bridge.CoreDocumentRefresh
import dev.valcode.ide.bridge.CoreDisplayLanguage
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreEditorSettings
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreGitBranch
import dev.valcode.ide.bridge.CoreReference
import dev.valcode.ide.bridge.CoreSettingValue
import dev.valcode.ide.bridge.CoreSettingsProblem
import dev.valcode.ide.bridge.CoreSnippetFile
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreFindMove
import dev.valcode.ide.bridge.CoreFindQuery
import dev.valcode.ide.bridge.CoreFindStatus
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.bridge.CoreExtensionErrand
import dev.valcode.ide.bridge.CoreExtensionIcon
import dev.valcode.ide.bridge.CoreExtensionPick
import dev.valcode.ide.bridge.CoreExtensionView
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreLspDiagnostic
import dev.valcode.ide.bridge.CoreLspServerStatus
import dev.valcode.ide.bridge.CoreQuickOpenMatch
import dev.valcode.ide.bridge.CoreRefreshOutcome
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.bridge.CoreWorkspaceSearchFile
import dev.valcode.ide.bridge.CoreOutlineItem
import dev.valcode.ide.bridge.CoreViewContainer
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.bridge.isFileChanged
import dev.valcode.ide.bridge.reason
import dev.valcode.ide.extensions.RunningExtensions
import dev.valcode.ide.l10n.L10n
import dev.valcode.ide.l10n.t
import dev.valcode.ide.l10n.tLater
import dev.valcode.ide.session.isTermuxPath
import dev.valcode.ide.termux.TermuxEnvironmentCheck
import dev.valcode.ide.ui.terminal.TerminalSnapshot
import dev.valcode.ide.theme.ValCodeThemeTokens
import dev.valcode.ide.ui.editor.InputMode
import dev.valcode.ide.ui.editor.KeyCommand
import java.io.File

enum class ActivitySection(private val text: String) {
    EXPLORER(tLater("EXPLORADOR")),
    SEARCH(tLater("BUSCAR")),
    SOURCE_CONTROL(tLater("CONTROL DE CÓDIGO FUENTE")),
    RUN_DEBUG(tLater("EJECUTAR Y DEPURAR")),
    LANGUAGES(tLater("EXTENSIONES")),

    /** Un sitio que añade una extensión: dice cuál [WorkbenchUiState.activeContainer]. */
    CONTRIBUTED(""),
    ;

    val title get() = t(text)
}

enum class BottomPanelTab(private val text: String) {
    PROBLEMS(tLater("PROBLEMAS")),
    OUTPUT(tLater("SALIDA")),
    DEBUG_CONSOLE(tLater("CONSOLA DE DEPURACIÓN")),
    TERMINAL(tLater("TERMINAL")),
    ;

    val label get() = t(text)
}

data class OpenTab(
    val docId: Long,
    private val name: String,
    val path: String?,
    val languageId: String,
    val isDirty: Boolean,
    val lineEnding: String,
    val tabSize: Int = 4,
    val insertSpaces: Boolean = true,
    val wordWrap: Boolean = false,
    val minimap: Boolean = true,
    val stickyScroll: Boolean = true,
    val hasPreview: Boolean = false,
    val version: Long = 1L,
    /** Lo que muestra si no es un documento; su [docId] es negativo y el motor no lo conoce. */
    val page: EditorPage? = null,
) {
    /** El de una página está en el idioma en uso, aunque se abriera en otro. */
    val title get() = page?.title ?: name
}

/** Pestañas del editor que no son archivos. */
sealed interface EditorPage {
    val tabId: Long
    val title: String

    data object Settings : EditorPage {
        override val tabId = -1L
        override val title get() = t("Configuración")
    }

    data class Extension(val id: String, val name: String) : EditorPage {
        override val tabId = -2L - (id.lowercase().hashCode().toLong() and 0xFFFFFFFFL)
        override val title get() = t("Extensión: {0}", name)
    }

    /** Dos versiones de un archivo, una al lado de la otra. Al abrir otro proyecto, [root] sigue siendo el suyo. */
    data class Comparison(val name: String, val source: CoreCompareSource, val root: String) : EditorPage {
        private val key = when (source) {
            is CoreCompareSource.Staged -> "staged:${source.change.fullPath}"
            is CoreCompareSource.Unstaged -> "unstaged:${source.change.fullPath}"
            is CoreCompareSource.Disk -> "disk:${source.docId}"
            is CoreCompareSource.Conflicts -> "conflicts:${source.docId}"
        }
        override val tabId = -(1L shl 33) - (key.hashCode().toLong() and 0xFFFFFFFFL)
        override val title get() = when (source) {
            is CoreCompareSource.Staged -> t("{0} (preparado)", name)
            is CoreCompareSource.Unstaged -> t("{0} (cambios)", name)
            is CoreCompareSource.Disk -> t("{0} (disco y editor)", name)
            is CoreCompareSource.Conflicts -> t("{0} (cambio actual y entrante)", name)
        }
    }

    /** Un documento con su formato. Sin [path] aún no se guardó y solo lo conoce el motor, por [docId]. */
    data class MarkdownPreview(val path: String?, val docId: Long?, val name: String, val anchor: String? = null) : EditorPage {
        override val tabId = -(1L shl 34) - ((path ?: "$docId").hashCode().toLong() and 0xFFFFFFFFL)
        override val title get() = t("Vista previa de {0}", name)

        /** La pestaña con el texto, si está abierto. */
        fun sourceIn(state: WorkbenchUiState): OpenTab? =
            state.allTabs().find { it.page == null && (if (path != null) it.path == path else it.docId == docId) }
    }

    /** Lo que una extensión dibuja con una página web. */
    data class Webview(val id: Long, val name: String, val icon: CoreExtensionIcon? = null) : EditorPage {
        override val tabId = -(1L shl 35) - id
        override val title get() = name
    }
}

/** Lo que se le pregunta a la persona para seguir con algo de Git. */
enum class GitQuestion { NEW_BRANCH, REMOTE_URL, CLONE_URL }

/** Lo que se hace si la persona dice que sí en un [WorkbenchOverlay.GitPrompt]. */
sealed interface GitDecision {
    data class Run(val actions: List<CoreGitAction>) : GitDecision
    data class Commit(val andSync: Boolean) : GitDecision
    data class Terminal(val command: String) : GitDecision
}

data class EditorPaneState(
    val paneId: Int,
    val tabs: List<OpenTab> = emptyList(),
    val activeDocId: Long? = null,
    val findVisible: Boolean = false,
    val replaceVisible: Boolean = false,
    val find: CoreFindQuery = CoreFindQuery(),
    val replaceQuery: String = "",
    val findStatus: CoreFindStatus = CoreFindStatus(),
    val breadcrumbSymbol: String? = null,
) {
    /** La pestaña a la vista, sea o no un documento. */
    fun selectedTab(): OpenTab? = tabs.find { it.docId == activeDocId }

    /** El documento a la vista. */
    fun activeTab(): OpenTab? = selectedTab()?.takeIf { it.page == null }
}

/** Campo que debe recibir el foco en cuanto se dibuje. */
enum class FocusTarget { FIND, WORKSPACE_SEARCH, EXTENSION_SEARCH, TERMINAL }

data class FileTreeNode(
    val depth: Int,
    val entry: CoreDirEntry,
    val isExpanded: Boolean,
)

data class TerminalTabState(
    val channelId: Int,
    val label: String,
    val exitCode: Int? = null,
    /** Shell de Android dentro de la app; si no, vive en Termux. */
    val isLocal: Boolean = false,
)

data class ThemeChoice(val name: String, val isDark: Boolean, val isHighContrast: Boolean = false)

data class NavigationPoint(
    val path: String?,
    val docId: Long,
    val line0Based: Int,
    val colUtf16: Int,
)

sealed interface WorkbenchOverlay {
    data object None : WorkbenchOverlay
    data class QuickOpen(
        val query: String,
        val results: List<CoreQuickOpenMatch> = emptyList(),
        /** Se está leyendo la lista de archivos del proyecto. */
        val isLoading: Boolean = false,
        val error: String? = null,
    ) : QuickInput {
        override val input get() = query
    }
    data class CommandPalette(val query: String) : QuickInput {
        override val input get() = ">$query"
    }
    data class GoToLine(val query: String = "") : QuickInput {
        override val input get() = ":$query"
    }
    data class GoToSymbol(val query: String = "", val symbols: List<CoreOutlineItem> = emptyList()) : QuickInput {
        override val input get() = "@$query"
    }
    /** Con [insertSpaces] ya elegido falta el tamaño. */
    data class IndentationPicker(val query: String = "", val insertSpaces: Boolean? = null) : QuickInput {
        override val input get() = query
    }
    data class LanguagePicker(val query: String) : QuickInput {
        override val input get() = query
    }
    /** Con [forSystemDark], el tema que se elige es el de ese modo del sistema. */
    data class ThemePicker(val query: String, val themes: List<ThemeChoice>, val forSystemDark: Boolean? = null) : QuickInput {
        override val input get() = query
    }
    data class IconThemePicker(val query: String, val themes: List<String>) : QuickInput {
        override val input get() = query
    }
    data class DisplayLanguagePicker(val query: String, val languages: List<CoreDisplayLanguage>) : QuickInput {
        override val input get() = query
    }
    data class SnippetFilePicker(
        val query: String,
        val files: List<CoreSnippetFile>,
        /** El proyecto puede tener los suyos: los de Termux aún no. */
        val hasProject: Boolean,
    ) : QuickInput {
        override val input get() = query
    }

    /** Falta el nombre de un archivo de fragmentos nuevo. */
    data class SnippetFileName(val name: String, val inWorkspace: Boolean) : QuickInput {
        override val input get() = name
    }

    /** Mientras [isLoading], aún se están leyendo. */
    data class BranchPicker(
        val query: String = "",
        val branches: List<CoreGitBranch> = emptyList(),
        val isLoading: Boolean = true,
        /** La rama que recibirá la elegida, si no se trata de cambiar de rama sino de fusionar. */
        val mergeInto: String? = null,
    ) : QuickInput {
        override val input get() = query
    }

    data class GitInput(val question: GitQuestion, val text: String = "") : QuickInput {
        override val input get() = text
    }

    data class GitPrompt(
        val title: String,
        val text: String,
        val confirmLabel: String,
        val decision: GitDecision,
        val isDestructive: Boolean = false,
    ) : WorkbenchOverlay

    /** Quién firma los commits. */
    data object GitIdentityDialog : WorkbenchOverlay

    /** Lo que se escribe en el cuadro de arriba; su primer signo dice qué se busca, como en VS Code. */
    sealed interface QuickInput : WorkbenchOverlay {
        val input: String
    }

    data class References(val query: String = "", val places: List<CoreReference>) : QuickInput {
        override val input get() = query
    }

    data class RenameSymbol(val docId: Long, val oldName: String, val name: String = oldName) : QuickInput {
        override val input get() = name
    }

    data class CodeActions(val docId: Long, val actions: List<CoreCodeAction>, val query: String = "") : QuickInput {
        override val input get() = query
    }

    /** Lo que pregunta una extensión: una lista para elegir, con lo ya marcado en [chosen], o un texto. */
    data class ExtensionPicker(val pick: CoreExtensionPick, override val input: String, val chosen: Set<Int> = emptySet()) : QuickInput

    data class ExtensionMessage(val message: CoreExtensionErrand.Message) : WorkbenchOverlay

    /** Antes de ejecutar el programa de una extensión. */
    data class TrustExtension(val extension: CoreInstalledExtension) : WorkbenchOverlay

    data class HoverCard(val markdown: String) : WorkbenchOverlay

    /** El del editor, en ese punto de la ventana. */
    data class ContextMenu(val xPx: Float, val yPx: Float) : WorkbenchOverlay
    data class KeyboardShortcuts(val query: String = "") : WorkbenchOverlay
    data object AboutValCode : WorkbenchOverlay
    data class ConfirmDeleteDialog(val path: String, val name: String, val isDir: Boolean) : WorkbenchOverlay

    /** Cerrar pestañas con cambios sin guardar: guardar, descartar o seguir editando. */
    data class ConfirmCloseDialog(
        val paneId: Int,
        val docIds: List<Long>,
        val names: List<String>,
    ) : WorkbenchOverlay

    /** El archivo cambió en el disco y aquí hay cambios sin guardar: elegir qué versión queda. */
    data class FileConflictDialog(val docId: Long, val title: String) : WorkbenchOverlay

    data class SaveAsDialog(
        val docId: Long,
        val parentDir: String,
        val suggestedName: String,
        val closeAfterSave: Boolean = false,
        val error: String? = null,
    ) : WorkbenchOverlay
}

data class WorkbenchUiState(
    val theme: ValCodeThemeTokens,
    val themesList: List<String>,
    val settings: CoreEditorSettings,
    val engineInfo: CoreEngineInfo,
    val languages: List<CoreLanguage>,
    val workspaceRoot: String,
    val globalSettingsPath: String?,
    val settingsProblem: CoreSettingsProblem? = null,
    /** Se cerró el aviso de [settingsProblem]: no vuelve hasta que cambie. */
    val isSettingsNoticeClosed: Boolean = false,
    /** Lo que debe buscar la configuración al mostrarse. */
    val wantedSettings: String? = null,
    val fileTree: List<FileTreeNode>,
    val expandedDirs: Set<String>,
    val activeActivity: ActivitySection = ActivitySection.EXPLORER,
    val activeContainer: String? = null,
    /** Las vistas de extensiones que la persona desplegó o plegó. */
    val viewFolding: Map<String, Boolean> = emptyMap(),
    val isSidebarVisible: Boolean = true,
    /** En ventanas angostas la barra lateral es un cajón sobre el editor; ver [WorkbenchLayout]. */
    val sidebarIsDrawer: Boolean = false,
    /** Si la barra estaba abierta antes de pasar a cajón, para devolverla al ensanchar. */
    val dockedSidebarVisible: Boolean = true,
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
    /** Documentos en conflicto con su archivo por los que ya se preguntó: el autoguardado no insiste. */
    val askedConflicts: Set<Long> = emptySet(),
    /** Se muestran los pasos para conectar Termux en lugar de la terminal. */
    val showTermuxSetup: Boolean = false,
    val terminalSnapshot: TerminalSnapshot = TerminalSnapshot.EMPTY,
    val searchQuery: String = "",
    val pendingFocus: FocusTarget? = null,
    val searchCaseSensitive: Boolean = false,
    val isSearching: Boolean = false,
    val searchResults: List<CoreWorkspaceSearchFile> = emptyList(),
    val gitStatus: CoreGitStatus = CoreGitStatus.EMPTY,
    /** Sube cada vez que se vuelve a mirar Git: lo comparado puede haber cambiado. */
    val gitRevision: Long = 0L,
    val gitCommitMessage: String = "",
    /** Lo que Git está haciendo («Subiendo…»), o null si nada. */
    val gitTask: String? = null,
    /** Por qué no se pudo hacer lo último que se pidió. */
    val gitNotice: String? = null,
    val diagnostics: List<CoreLspDiagnostic> = emptyList(),
    val lspServers: List<CoreLspServerStatus> = emptyList(),
    val detectedToolPaths: Map<String, String?> = emptyMap(),
    val extensions: ExtensionsState = ExtensionsState(),
    val running: RunningExtensions = RunningExtensions(),
    val iconThemesList: List<String> = listOf("vs-seti"),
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
    /** Los comandos que se eligieron en la paleta, el último primero. */
    val usedCommands: List<String> = emptyList(),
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

    /** La terminal a la vista, si vive en Termux. */
    fun activeTermuxTab(): TerminalTabState? =
        terminalTabs.find { it.channelId == ptyChannelId && !it.isLocal && it.exitCode == null }

    fun isLocalTerminalActive(): Boolean =
        terminalTabs.any { it.channelId == ptyChannelId && it.isLocal && it.exitCode == null }

    fun allTabs(): List<OpenTab> =
        (primaryPane.tabs + secondaryPane?.tabs.orEmpty()).distinctBy { it.docId }
}

class WorkbenchController(
    private val coreClient: ValCodeCoreClient,
    /** El idioma del dispositivo, como `es-BO`. */
    private val systemLanguage: () -> String = { "es" },
) {

    fun initialState(
        workspaceRoot: String,
        globalSettingsPath: String?,
        expandedDirs: Set<String> = emptySet(),
        openStarterFile: Boolean = true,
    ): WorkbenchUiState {
        val settings = coreClient.loadSettings(globalSettingsPath, workspaceRoot, inTermux = false)
        useDisplayLanguage(settings.displayLanguage)
        // Puede nombrar un tema que aquí no está instalado.
        val theme = runCatching { coreClient.setTheme(settings.colorTheme) }.getOrElse { coreClient.setTheme("Dark Modern") }
        val themeTokens = ValCodeThemeTokens.fromCoreTheme(theme)
        val expanded = expandedDirs.ifEmpty { setOf(workspaceRoot, "$workspaceRoot/src") }
        val tree = buildFileTree(workspaceRoot, expanded)

        var state = WorkbenchUiState(
            theme = themeTokens,
            themesList = coreClient.listThemes(),
            iconThemesList = runCatching { coreClient.listIconThemes() }.getOrDefault(listOf("vs-seti")),
            wasmPlugins = runCatching { coreClient.loadWasmPlugins("") }.getOrDefault(emptyList()),
            effectiveInputMode = resolveEffectiveInputMode(settings.inputMode, hardwareKeyboardAttached = true),
            settings = settings,
            engineInfo = coreClient.engineInfo(),
            languages = coreClient.listLanguages(),
            workspaceRoot = workspaceRoot,
            globalSettingsPath = globalSettingsPath,
            settingsProblem = runCatching { coreClient.settingsProblem() }.getOrNull(),
            fileTree = tree,
            expandedDirs = expanded,
            statusMessage = t("Workspace listo ({0} archivos)", tree.count { !it.entry.isDir }).takeIf { openStarterFile },
        )

        val starterFile = tree.firstOrNull { !it.entry.isDir && it.entry.name == "main.rs" }
            ?: tree.firstOrNull { !it.entry.isDir }
        if (openStarterFile && starterFile != null) {
            state = openFile(state, starterFile.entry.path)
        }
        return state
    }

    /**
     * La ventana cruzó el ancho en el que la barra lateral pasa de fija a cajón (girar el equipo,
     * abrir un plegable, pantalla dividida). El cajón empieza cerrado para no tapar el editor.
     */
    fun applyWindowLayout(state: WorkbenchUiState, sidebarAsDrawer: Boolean): WorkbenchUiState = when {
        state.sidebarIsDrawer == sidebarAsDrawer -> state
        sidebarAsDrawer -> state.copy(
            sidebarIsDrawer = true,
            dockedSidebarVisible = state.isSidebarVisible,
            isSidebarVisible = false,
        )
        else -> state.copy(sidebarIsDrawer = false, isSidebarVisible = state.dockedSidebarVisible)
    }

    /** Tras elegir algo en el cajón, se cierra para dejar ver el editor. */
    fun closeDrawer(state: WorkbenchUiState): WorkbenchUiState = state.withDrawerClosed()

    private fun WorkbenchUiState.withDrawerClosed(): WorkbenchUiState =
        if (sidebarIsDrawer && isSidebarVisible) copy(isSidebarVisible = false) else this

    private enum class BackTarget { MENU, OVERLAY, DRAWER, FIND, ZEN, PANEL }

    private fun backTarget(state: WorkbenchUiState): BackTarget? = when {
        state.activeTopMenu != null -> BackTarget.MENU
        state.overlay != WorkbenchOverlay.None -> BackTarget.OVERLAY
        state.sidebarIsDrawer && state.isSidebarVisible && !state.isZenMode -> BackTarget.DRAWER
        state.focusedPane().findVisible -> BackTarget.FIND
        state.isZenMode -> BackTarget.ZEN
        state.sidebarIsDrawer && state.isPanelVisible -> BackTarget.PANEL
        else -> null
    }

    /** Si Atrás tiene algo que cerrar; si no, debe salir de la app. */
    fun canNavigateSystemBack(state: WorkbenchUiState): Boolean = backTarget(state) != null

    /** Botón o gesto Atrás: cierra lo último que se abrió encima del editor. */
    fun navigateSystemBack(state: WorkbenchUiState): WorkbenchUiState = when (backTarget(state)) {
        BackTarget.MENU -> setTopMenu(state, null)
        BackTarget.OVERLAY -> setOverlay(state, WorkbenchOverlay.None)
        BackTarget.DRAWER -> toggleSidebar(state)
        BackTarget.FIND -> closeFind(state, state.focusedPaneId)
        BackTarget.ZEN -> toggleZenMode(state)
        BackTarget.PANEL -> togglePanel(state)
        null -> state
    }

    fun openWorkspaceRoot(state: WorkbenchUiState, newRoot: String): WorkbenchUiState {
        val expanded = setOf(newRoot)
        // Primero los ajustes: dicen qué se esconde en el explorador.
        val opened = reloadSettings(state.copy(workspaceRoot = newRoot, isTermuxWorkspace = false))
        return opened.copy(
            expandedDirs = expanded,
            fileTree = buildFileTree(newRoot, expanded, useTermux = false),
            activeActivity = ActivitySection.EXPLORER,
            isSidebarVisible = true,
            statusMessage = t("Abierto {0}", File(newRoot).name),
        )
    }

    /** Los ajustes y los archivos de un proyecto de Termux. Tarda: no es para el hilo de la interfaz. */
    fun readTermuxProject(globalSettingsPath: String?, root: String, expandedDirs: Set<String>): Pair<CoreEditorSettings, List<FileTreeNode>> =
        coreClient.loadSettings(globalSettingsPath, root, inTermux = true) to buildFileTree(root, expandedDirs, useTermux = true)

    fun openTermuxWorkspace(
        state: WorkbenchUiState,
        preloaded: Pair<CoreEditorSettings, List<FileTreeNode>>? = null,
        root: String = state.agentStatus.home,
        expandedDirs: Set<String> = setOf(root),
    ): WorkbenchUiState {
        if (!state.agentStatus.connected || state.agentStatus.home.isBlank()) {
            return state.copy(
                isPanelVisible = true,
                activePanelTab = BottomPanelTab.TERMINAL,
                statusMessage = t("Conecta valcode-agent para explorar \$HOME en Termux"),
            )
        }
        val (settings, tree) = preloaded ?: readTermuxProject(state.globalSettingsPath, root, expandedDirs)
        return applySettings(state.copy(workspaceRoot = root, isTermuxWorkspace = true), settings).copy(
            expandedDirs = expandedDirs,
            fileTree = tree,
            activeActivity = ActivitySection.EXPLORER,
            isSidebarVisible = true,
            statusMessage = t("Abierto en Termux: {0}", root),
        )
    }

    /** Si a [path] solo se llega a través de Termux. Los archivos de la app, como `settings.json`, están aquí. */
    fun isInTermux(state: WorkbenchUiState, path: String): Boolean =
        path.startsWith("/data/data/com.termux/") || (state.isTermuxWorkspace && path.startsWith("${state.workspaceRoot}/"))

    fun openFile(state: WorkbenchUiState, path: String): WorkbenchUiState {
        val meta = runCatching {
            if (isInTermux(state, path)) coreClient.termuxOpenFile(path) else coreClient.openFile(path)
        }.getOrElse { err ->
            return state.copy(statusMessage = t("Error abriendo archivo: {0}", err.reason))
        }
        return showDocument(state, meta)
    }

    /** Pone un documento ya abierto en el motor como pestaña activa del editor enfocado. */
    fun showDocument(state: WorkbenchUiState, meta: CoreDocumentMeta): WorkbenchUiState {
        val shown = updatePane(state, attachMetaToPane(state.focusedPane(), meta)).withDrawerClosed()
            .copy(overlay = WorkbenchOverlay.None, statusMessage = null)
        // Si ya era el activo, el cursor no se ha movido y nadie va a volver a decir dónde está.
        val wasActive = state.focusedPane().activeDocId == meta.docId
        return if (wasActive) shown else shown.copy(cursorLine = 1, cursorCol = 1)
    }

    fun selectTab(state: WorkbenchUiState, paneId: Int, docId: Long): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        if (pane.tabs.none { it.docId == docId }) return state
        return updatePane(state, pane.copy(activeDocId = docId)).copy(focusedPaneId = paneId)
    }

    /** Cierra pestañas, pero pregunta antes si alguna perdería cambios sin guardar. */
    fun requestCloseTabs(state: WorkbenchUiState, paneId: Int, docIds: List<Long>): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        val otherPane = if (paneId == 1) state.secondaryPane else state.primaryPane
        val losing = pane.tabs.filter { tab ->
            tab.docId in docIds && tab.isDirty && otherPane?.tabs?.any { it.docId == tab.docId } != true
        }
        if (losing.isEmpty()) return closeTabs(state, paneId, docIds)
        val clean = docIds - losing.map { it.docId }.toSet()
        return closeTabs(state, paneId, clean).copy(
            overlay = WorkbenchOverlay.ConfirmCloseDialog(
                paneId = paneId,
                docIds = losing.map { it.docId },
                names = losing.map { it.title },
            ),
        )
    }

    /** Cierra sin preguntar: lo que no esté guardado se pierde. Ver [requestCloseTabs]. */
    fun closeTabs(state: WorkbenchUiState, paneId: Int, docIds: List<Long>): WorkbenchUiState =
        docIds.fold(state) { acc, id -> closeTab(acc, paneId, id) }
            .copy(overlay = WorkbenchOverlay.None)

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
            // Juntar los grupos, no cerrar los archivos del segundo: podían tener cambios.
            val moved = state.secondaryPane.tabs.filter { t ->
                state.primaryPane.tabs.none { it.docId == t.docId }
            }
            return state.copy(
                primaryPane = state.primaryPane.copy(
                    tabs = state.primaryPane.tabs + moved,
                    activeDocId = state.primaryPane.activeDocId ?: moved.lastOrNull()?.docId,
                ),
                secondaryPane = null,
                focusedPaneId = 1,
            )
        }
        val currentTab = state.focusedPane().selectedTab()
        val second = if (currentTab != null) {
            EditorPaneState(paneId = 2, tabs = listOf(currentTab), activeDocId = currentTab.docId)
        } else {
            EditorPaneState(paneId = 2)
        }
        // Una página web no puede estar en dos sitios: se va al panel nuevo.
        val first = if (currentTab?.page is EditorPage.Webview) closeTab(state, state.focusedPaneId, currentTab.docId) else state
        return first.copy(secondaryPane = second, focusedPaneId = 2)
    }

    fun focusPane(state: WorkbenchUiState, paneId: Int): WorkbenchUiState {
        if (paneId == 2 && state.secondaryPane == null) return state
        return state.copy(focusedPaneId = paneId)
    }

    fun saveActiveDocument(state: WorkbenchUiState): WorkbenchUiState {
        val tab = state.activeTab() ?: return state
        if (tab.path == null) return openSaveAs(state, tab.docId)
        val meta = runCatching { coreClient.saveDocument(tab.docId) }.getOrElse { err ->
            return saveFailed(state, tab.docId, err, t("No se pudo guardar: {0}", err.reason))
        }
        return syncMetaAcrossPanes(state, meta).copy(statusMessage = t("Guardado {0}", meta.title))
    }

    /** Explica por qué no se guardó [docId]; si su archivo cambió en el disco, pregunta qué hacer. */
    fun saveFailed(state: WorkbenchUiState, docId: Long, err: Throwable, message: String): WorkbenchUiState =
        if (err.isFileChanged) askFileConflict(state, docId) else state.copy(statusMessage = message)

    /** Con otro diálogo abierto solo avisa: se volverá a preguntar la próxima vez. */
    fun askFileConflict(state: WorkbenchUiState, docId: Long): WorkbenchUiState {
        val title = state.allTabs().find { it.docId == docId }?.title ?: return state
        val warned = state.copy(statusMessage = t("{0} cambió en el disco: no se ha guardado", title))
        if (state.overlay !is WorkbenchOverlay.None) return warned
        return warned.copy(
            overlay = WorkbenchOverlay.FileConflictDialog(docId, title),
            askedConflicts = state.askedConflicts + docId,
        )
    }

    /** Aplica lo que [ValCodeCoreClient.refreshDocument] encontró al mirar los archivos abiertos. */
    fun applyRefreshes(state: WorkbenchUiState, refreshes: List<CoreDocumentRefresh>): WorkbenchUiState =
        refreshes.fold(state) { cur, (checked, outcome) ->
            // Pudo cerrarse o editarse desde que se miró: cuenta cómo está ahora.
            val meta = runCatching { coreClient.getDocumentMeta(checked.docId) }.getOrNull() ?: return@fold cur
            when (outcome) {
                CoreRefreshOutcome.CONFLICT ->
                    if (meta.docId in cur.askedConflicts) cur else askFileConflict(cur, meta.docId)
                CoreRefreshOutcome.RELOADED ->
                    conflictSettled(cur, meta.docId).copy(mutationTick = cur.mutationTick + 1)
                CoreRefreshOutcome.UNCHANGED ->
                    if (cur.allTabs().any { it.docId == meta.docId && it.isDirty != meta.isDirty }) {
                        conflictSettled(cur, meta.docId)
                    } else {
                        cur.copy(askedConflicts = cur.askedConflicts - meta.docId)
                    }
            }
        }

    /** El documento y su archivo vuelven a coincidir, o ya se decidió cuál queda. */
    fun conflictSettled(state: WorkbenchUiState, docId: Long): WorkbenchUiState =
        syncMetaAcrossPanes(state, coreClient.getDocumentMeta(docId))
            .copy(askedConflicts = state.askedConflicts - docId)

    fun openSaveAs(
        state: WorkbenchUiState,
        docId: Long,
        closeAfterSave: Boolean = false,
    ): WorkbenchUiState {
        val tab = state.allTabs().find { it.docId == docId } ?: return state
        val currentDir = tab.path?.substringBeforeLast('/')
        return state.copy(
            activeTopMenu = null,
            overlay = WorkbenchOverlay.SaveAsDialog(
                docId = docId,
                parentDir = currentDir ?: state.workspaceRoot,
                suggestedName = suggestFileName(tab),
                closeAfterSave = closeAfterSave,
            ),
        )
    }

    private fun suggestFileName(tab: OpenTab): String =
        if (tab.title.contains('.')) tab.title else "${tab.title}.txt"

    /** Guarda con otro nombre. Si algo falla, el diálogo sigue abierto y explica por qué. */
    fun saveAs(state: WorkbenchUiState, dialog: WorkbenchOverlay.SaveAsDialog, rawName: String): WorkbenchUiState {
        fun retry(error: String) =
            state.copy(overlay = dialog.copy(suggestedName = rawName, error = error))

        val name = rawName.trim().trim('/')
        if (name.isEmpty() || name.split('/').any { it.isBlank() || it == ".." }) return retry(t("Nombre inválido"))
        val target = "${dialog.parentDir.trimEnd('/')}/$name"
        if (state.allTabs().any { it.path == target }) return retry(t("'{0}' ya está abierto en otra pestaña", name))

        val remote = isTermuxPath(target) || (state.isTermuxWorkspace && dialog.parentDir == state.workspaceRoot)
        val meta = runCatching {
            if (remote) {
                coreClient.termuxSaveDocumentAs(dialog.docId, target)
            } else {
                if (File(target).exists()) return retry(t("Ya existe '{0}'. Elige otro nombre", name))
                coreClient.saveDocumentAs(dialog.docId, target)
            }
        }.getOrElse { err -> return retry(t("No se pudo guardar: {0}", err.reason)) }

        val saved = syncMetaAcrossPanes(state, meta).copy(
            overlay = WorkbenchOverlay.None,
            fileTree = buildFileTree(state.workspaceRoot, state.expandedDirs, useTermux = state.isTermuxWorkspace),
            askedConflicts = state.askedConflicts - meta.docId,
            mutationTick = state.mutationTick + 1,
            statusMessage = t("Guardado {0}", meta.title),
        )
        return if (dialog.closeAfterSave) closeTabs(saved, saved.focusedPaneId, listOf(meta.docId)) else saved
    }

    fun executeKeyCommand(
        state: WorkbenchUiState,
        cmd: KeyCommand,
        clipboardTextProvider: () -> String,
        clipboardWriter: (String) -> Unit,
    ): WorkbenchUiState {
        val pane = state.focusedPane()
        val docId = pane.activeTab()?.docId
        val now = System.currentTimeMillis()

        return when (cmd) {
            KeyCommand.SAVE -> saveActiveDocument(state)
            KeyCommand.SAVE_AS -> if (docId != null) openSaveAs(state, docId) else state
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
            KeyCommand.TOGGLE_BLOCK_COMMENT -> mutateDoc(state, docId, CoreEditorAction.ToggleBlockComment(now))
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
            KeyCommand.ACCEPT_CURRENT_CHANGE -> settleConflict(state, docId, CoreEditorAction.ResolveConflict(null, CoreConflictSide.CURRENT, now))
            KeyCommand.ACCEPT_INCOMING_CHANGE -> settleConflict(state, docId, CoreEditorAction.ResolveConflict(null, CoreConflictSide.INCOMING, now))
            KeyCommand.ACCEPT_BOTH_CHANGES -> settleConflict(state, docId, CoreEditorAction.ResolveConflict(null, CoreConflictSide.BOTH, now))
            KeyCommand.ACCEPT_ALL_CURRENT -> settleConflict(state, docId, CoreEditorAction.ResolveAllConflicts(CoreConflictSide.CURRENT, now))
            KeyCommand.ACCEPT_ALL_INCOMING -> settleConflict(state, docId, CoreEditorAction.ResolveAllConflicts(CoreConflictSide.INCOMING, now))
            KeyCommand.ACCEPT_ALL_BOTH -> settleConflict(state, docId, CoreEditorAction.ResolveAllConflicts(CoreConflictSide.BOTH, now))
            KeyCommand.NEXT_CONFLICT -> settleConflict(state, docId, CoreEditorAction.JumpToConflict(forward = true))
            KeyCommand.PREV_CONFLICT -> settleConflict(state, docId, CoreEditorAction.JumpToConflict(forward = false))
            KeyCommand.COMPARE_CONFLICTS -> compareConflicts(state)
            KeyCommand.FOLD -> mutateDoc(state, docId, CoreEditorAction.Fold)
            KeyCommand.UNFOLD -> mutateDoc(state, docId, CoreEditorAction.Unfold)
            KeyCommand.FOLD_ALL -> mutateDoc(state, docId, CoreEditorAction.FoldAll)
            KeyCommand.UNFOLD_ALL -> mutateDoc(state, docId, CoreEditorAction.UnfoldAll)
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
            KeyCommand.FIND -> openFind(state, pane.paneId, replace = false)
            KeyCommand.FIND_NEXT -> findStep(state, pane.paneId, CoreFindMove.NEXT)
            KeyCommand.FIND_PREVIOUS -> findStep(state, pane.paneId, CoreFindMove.PREVIOUS)
            KeyCommand.REPLACE -> openFind(state, pane.paneId, replace = true)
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
                pendingFocus = FocusTarget.EXTENSION_SEARCH,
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
            KeyCommand.MARKDOWN_PREVIEW -> previewMarkdown(state, beside = false)
            KeyCommand.MARKDOWN_PREVIEW_BESIDE -> previewMarkdown(state, beside = true)
            KeyCommand.TOGGLE_ZEN_MODE -> toggleZenMode(state)
            KeyCommand.TOGGLE_WORD_WRAP -> toggleWordWrap(state)
            KeyCommand.CLOSE_TAB ->
                pane.activeDocId?.let { requestCloseTabs(state, pane.paneId, listOf(it)) } ?: state
            KeyCommand.NEXT_TAB, KeyCommand.PREV_TAB -> {
                if (pane.tabs.size <= 1) state
                else {
                    val idx = pane.tabs.indexOfFirst { it.docId == pane.activeDocId }
                    val step = if (cmd == KeyCommand.NEXT_TAB) 1 else -1
                    selectTab(state, pane.paneId, pane.tabs[(idx + step).mod(pane.tabs.size)].docId)
                }
            }
            KeyCommand.ZOOM_IN -> adjustFontSize(state, 1)
            KeyCommand.ZOOM_OUT -> adjustFontSize(state, -1)
            KeyCommand.ZOOM_RESET -> resetFontSize(state)
            KeyCommand.OPEN_SETTINGS -> openPage(state, EditorPage.Settings)
                // Al buscador, como en VS Code. En táctil haría salir el teclado sin pedirlo.
                .copy(pendingFocus = FocusTarget.FIND.takeIf { state.effectiveInputMode != InputMode.TOUCH })
            KeyCommand.OPEN_SETTINGS_JSON -> openUserSettingsFile(state)
            KeyCommand.CONFIGURE_SNIPPETS -> state.copy(
                overlay = WorkbenchOverlay.SnippetFilePicker(
                    query = "",
                    files = runCatching { coreClient.listSnippetFiles() }.getOrDefault(emptyList()),
                    hasProject = !state.isTermuxWorkspace,
                ),
            )
            KeyCommand.OPEN_KEYBINDINGS -> state.copy(overlay = WorkbenchOverlay.KeyboardShortcuts(""))
            KeyCommand.OPEN_ABOUT -> state.copy(overlay = WorkbenchOverlay.AboutValCode)
            KeyCommand.OPEN_THEME_PICKER -> pickTheme(state)
            KeyCommand.OPEN_ICON_THEME_PICKER -> pickIconTheme(state)
            KeyCommand.CONFIGURE_DISPLAY_LANGUAGE -> setOverlay(state, WorkbenchOverlay.DisplayLanguagePicker("", coreClient.displayLanguages())).copy(activeTopMenu = null)
            KeyCommand.CLOSE_ALL_TABS -> requestCloseTabs(state, pane.paneId, pane.tabs.map { it.docId })
            KeyCommand.GLOBAL_SEARCH -> state.copy(
                activeActivity = ActivitySection.SEARCH,
                isSidebarVisible = true,
                overlay = WorkbenchOverlay.None,
                searchQuery = searchSeed(docId) ?: state.searchQuery,
                pendingFocus = FocusTarget.WORKSPACE_SEARCH,
            )
            KeyCommand.CHANGE_INDENTATION -> state.copy(overlay = WorkbenchOverlay.IndentationPicker())
            KeyCommand.CHANGE_LANGUAGE_MODE -> state.copy(
                overlay = WorkbenchOverlay.LanguagePicker(""),
            )
            KeyCommand.OPEN_FOLDER, KeyCommand.OPEN_LICENSES,
            KeyCommand.TOGGLE_TERMUX,
            KeyCommand.TRIGGER_COMPLETION,
            KeyCommand.GOTO_DEFINITION,
            KeyCommand.SHOW_HOVER,
            KeyCommand.FORMAT_DOCUMENT,
            KeyCommand.FIND_REFERENCES,
            KeyCommand.RENAME_SYMBOL,
            KeyCommand.QUICK_FIX,
            KeyCommand.TRIGGER_PARAMETER_HINTS,
            KeyCommand.DEBUG_START_OR_CONTINUE,
            KeyCommand.DEBUG_STOP,
            KeyCommand.TOGGLE_BREAKPOINT,
            KeyCommand.DEBUG_STEP_OVER,
            KeyCommand.DEBUG_STEP_INTO,
            KeyCommand.DEBUG_STEP_OUT -> state
        }
    }

    /** Abre «Buscar» y pone el foco en él; con algo seleccionado, busca eso. */
    fun openFind(state: WorkbenchUiState, paneId: Int, replace: Boolean): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        // Una página busca con su propio campo.
        if (pane.selectedTab()?.page != null) return state.copy(pendingFocus = FocusTarget.FIND)
        val seed = searchSeed(pane.activeDocId)
        return updatePane(
            state,
            pane.copy(
                findVisible = true,
                replaceVisible = replace || (pane.findVisible && pane.replaceVisible),
                find = if (seed != null) pane.find.copy(text = seed) else pane.find,
            ),
        ).copy(pendingFocus = FocusTarget.FIND)
    }

    private fun searchSeed(docId: Long?): String? =
        docId?.let { runCatching { coreClient.getSearchSeed(it) }.getOrNull() }

    fun closeFind(state: WorkbenchUiState, paneId: Int): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        return updatePane(state, pane.copy(findVisible = false, replaceVisible = false, findStatus = CoreFindStatus()))
    }

    fun updateFind(state: WorkbenchUiState, paneId: Int, query: CoreFindQuery): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        return goToMatch(updatePane(state, pane.copy(find = query)), paneId, CoreFindMove.NEAREST)
    }

    /** Siguiente o anterior; con la búsqueda cerrada la vuelve a abrir con lo último que se buscó. */
    fun findStep(state: WorkbenchUiState, paneId: Int, move: CoreFindMove): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        if (pane.find.text.isEmpty()) return openFind(state, paneId, replace = false)
        return goToMatch(updatePane(state, pane.copy(findVisible = true)), paneId, move)
    }

    private fun goToMatch(state: WorkbenchUiState, paneId: Int, move: CoreFindMove): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        val docId = pane.activeTab()?.docId ?: return state
        val status = coreClient.findInDocument(docId, pane.find, move)
        return updatePane(state, pane.copy(findStatus = status)).copy(mutationTick = state.mutationTick + 1)
    }

    fun updateReplaceQuery(state: WorkbenchUiState, paneId: Int, replaceQuery: String): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        return updatePane(state, pane.copy(replaceQuery = replaceQuery))
    }

    fun replaceInActive(state: WorkbenchUiState, paneId: Int, replaceAll: Boolean): WorkbenchUiState {
        val pane = paneById(state, paneId) ?: return state
        val docId = pane.activeTab()?.docId ?: return state
        val replaced = coreClient.replaceInDocument(
            docId = docId,
            query = pane.find,
            replacement = pane.replaceQuery,
            replaceAll = replaceAll,
            timestampMs = System.currentTimeMillis(),
        )
        val next = syncMetaAcrossPanes(state, coreClient.getDocumentMeta(docId))
            .copy(mutationTick = state.mutationTick + 1)
        return if (replaceAll) next.copy(statusMessage = t("Reemplazadas: {0}", replaced)) else next
    }

    fun toggleDirectory(state: WorkbenchUiState, dirPath: String): WorkbenchUiState =
        showExpandedDirs(state, if (dirPath in state.expandedDirs) state.expandedDirs - dirPath else state.expandedDirs + dirPath)

    fun showExpandedDirs(state: WorkbenchUiState, expandedDirs: Set<String>): WorkbenchUiState = state.copy(
        expandedDirs = expandedDirs,
        fileTree = buildFileTree(state.workspaceRoot, expandedDirs, useTermux = state.isTermuxWorkspace),
    )

    /**
     * Crea en disco y devuelve cómo reflejarlo. Va aparte porque en Termux tarda, y mientras tanto
     * la pantalla puede haber cambiado. Igual en [renameWorkspaceEntry] y [deleteWorkspaceEntry].
     */
    fun createWorkspaceEntry(
        state: WorkbenchUiState,
        parentDir: String,
        rawName: String,
        isDir: Boolean,
    ): (WorkbenchUiState) -> WorkbenchUiState {
        val clean = rawName.trim().trim('/')
        if (clean.isEmpty() || clean.contains("..")) return { setStatusMessage(it, t("Nombre inválido")) }
        val target = "${parentDir.trimEnd('/')}/$clean"
        val remote = isInTermux(state, target)
        runCatching {
            if (remote) {
                if (isDir) coreClient.termuxCreateDir(target) else coreClient.termuxCreateFile(target)
            } else {
                if (isDir) coreClient.createDir(target) else coreClient.createFile(target)
            }
        }.onFailure { err -> return { setStatusMessage(it, t("Error: {0}", err.reason)) } }
        // Ya abierto, mostrarlo no espera a Termux.
        if (remote && !isDir) runCatching { coreClient.termuxOpenFile(target) }
        val showTree = readTree(state, state.expandedDirs + parentDir)
        return { cur ->
            val shown = showTree(cur).copy(statusMessage = t("Creado {0}", clean))
            if (isDir) shown else openFile(shown, target)
        }
    }

    /** Lee el árbol; al mostrarlo se descarta si entretanto se abrió otra carpeta. */
    private fun readTree(state: WorkbenchUiState, expanded: Set<String>): (WorkbenchUiState) -> WorkbenchUiState {
        val tree = buildFileTree(state.workspaceRoot, expanded, useTermux = state.isTermuxWorkspace)
        return { cur ->
            val isCurrent = cur.workspaceRoot == state.workspaceRoot && cur.expandedDirs == state.expandedDirs
            if (isCurrent) cur.copy(expandedDirs = expanded, fileTree = tree) else cur
        }
    }

    /** Abre el buscador vacío; los archivos llegan con [quickOpenLoaded] tras leerlos aparte. */
    fun openQuickOpen(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(overlay = WorkbenchOverlay.QuickOpen("", isLoading = true))

    fun quickOpenLoaded(state: WorkbenchUiState, error: String? = null): WorkbenchUiState {
        val overlay = state.overlay as? WorkbenchOverlay.QuickOpen ?: return state
        val loaded = overlay.copy(isLoading = false, error = error)
        return updateQuickOpenQuery(state.copy(overlay = loaded), overlay.query)
    }

    fun updateQuickOpenQuery(state: WorkbenchUiState, query: String): WorkbenchUiState {
        val overlay = state.overlay as? WorkbenchOverlay.QuickOpen ?: return state
        val ready = !overlay.isLoading && overlay.error == null
        val results = if (ready) coreClient.quickOpenSearch(query, 40) else emptyList()
        return state.copy(overlay = overlay.copy(query = query, results = results))
    }

    fun openCommandPalette(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(overlay = WorkbenchOverlay.CommandPalette(""))

    /** Al pasar a buscar archivos la lista queda por leer ([WorkbenchOverlay.QuickOpen.isLoading]). */
    fun updateQuickInput(state: WorkbenchUiState, input: String): WorkbenchUiState {
        val current = state.overlay as? WorkbenchOverlay.QuickInput ?: return state
        when (current) {
            is WorkbenchOverlay.LanguagePicker -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.IndentationPicker -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.ThemePicker -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.IconThemePicker -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.DisplayLanguagePicker -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.SnippetFilePicker -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.SnippetFileName -> return state.copy(overlay = current.copy(name = input))
            is WorkbenchOverlay.BranchPicker -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.GitInput -> return state.copy(overlay = current.copy(text = input))
            is WorkbenchOverlay.References -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.RenameSymbol -> return state.copy(overlay = current.copy(name = input))
            is WorkbenchOverlay.CodeActions -> return state.copy(overlay = current.copy(query = input))
            is WorkbenchOverlay.ExtensionPicker -> return state.copy(overlay = current.copy(input = input))
            else -> Unit
        }
        val query = input.drop(1)
        return when (input.firstOrNull()) {
            '>' -> state.copy(overlay = WorkbenchOverlay.CommandPalette(query))
            ':' -> state.copy(overlay = WorkbenchOverlay.GoToLine(query))
            '@' -> {
                val symbols = (current as? WorkbenchOverlay.GoToSymbol)?.symbols ?: documentSymbols(state)
                state.copy(overlay = WorkbenchOverlay.GoToSymbol(query, symbols))
            }
            else -> if (current is WorkbenchOverlay.QuickOpen) {
                updateQuickOpenQuery(state, input)
            } else {
                state.copy(overlay = WorkbenchOverlay.QuickOpen(input, isLoading = true))
            }
        }
    }

    fun setThemeByName(state: WorkbenchUiState, name: String): WorkbenchUiState =
        saveSettings(state, state.settings.copy(colorTheme = name)).copy(overlay = WorkbenchOverlay.None)

    /** Guarda [settings] en los `settings.json` y lo pone en uso; si no se puede, dice por qué. */
    private fun saveSettings(state: WorkbenchUiState, settings: CoreEditorSettings): WorkbenchUiState =
        runCatching { coreClient.updateSettings(settings) }.fold(
            onSuccess = { applySettings(state, it) },
            onFailure = { settingsNotSaved(state, it) },
        )

    /** Si es porque el archivo está mal escrito, vuelve el aviso que ayuda a arreglarlo. */
    private fun settingsNotSaved(state: WorkbenchUiState, error: Throwable): WorkbenchUiState =
        setStatusMessage(state, error.reason).copy(isSettingsNoticeClosed = false)

    fun changeSetting(state: WorkbenchUiState, key: String, value: CoreSettingValue?, inWorkspace: Boolean): WorkbenchUiState =
        runCatching { coreClient.changeSetting(key, value, inWorkspace) }.fold(
            onSuccess = { applySettings(state, it) },
            onFailure = { settingsNotSaved(state, it) },
        )

    /** Vuelve a leer los `settings.json`: se editaron a mano o cambió el proyecto. */
    fun reloadSettings(state: WorkbenchUiState): WorkbenchUiState =
        applySettings(state, coreClient.loadSettings(state.globalSettingsPath, state.workspaceRoot, state.isTermuxWorkspace))

    fun applySettings(state: WorkbenchUiState, settings: CoreEditorSettings): WorkbenchUiState {
        useDisplayLanguage(settings.displayLanguage)
        // La sangría de cada archivo puede depender de los ajustes.
        val metas = state.allTabs().filter { it.page == null }.map { it.docId }.distinct()
            .mapNotNull { runCatching { coreClient.getDocumentMeta(it) }.getOrNull() }
        val synced = metas.fold(state, ::syncMetaAcrossPanes)
        val problem = runCatching { coreClient.settingsProblem() }.getOrNull()
        val next = synced.copy(
            settings = settings,
            mutationTick = state.mutationTick + 1,
            settingsProblem = problem,
            isSettingsNoticeClosed = state.isSettingsNoticeClosed && problem == state.settingsProblem,
        )
        return previewTheme(next, null)
    }

    /** Cambia la sangría del archivo activo. */
    fun changeIndentation(state: WorkbenchUiState, action: CoreEditorAction): WorkbenchUiState =
        mutateDoc(state, state.activeTab()?.docId, action).copy(overlay = WorkbenchOverlay.None)

    fun isSettingsFile(state: WorkbenchUiState, path: String?): Boolean =
        path != null && (path == state.globalSettingsPath || path == "${state.workspaceRoot}/.vscode/settings.json")

    /** Abre una pestaña que no es un documento, o va a ella si ya estaba. */
    fun openPage(state: WorkbenchUiState, page: EditorPage): WorkbenchUiState {
        val holder = listOfNotNull(state.focusedPane(), state.primaryPane, state.secondaryPane)
            .find { pane -> pane.tabs.any { it.docId == page.tabId } }
        val pane = (holder ?: state.focusedPane()).withPage(page)
        return updatePane(state, pane).withDrawerClosed()
            .copy(focusedPaneId = pane.paneId, overlay = WorkbenchOverlay.None, activeTopMenu = null)
    }

    private fun EditorPaneState.withPage(page: EditorPage): EditorPaneState {
        val tab = OpenTab(page.tabId, name = "", path = null, languageId = "", isDirty = false, lineEnding = "", page = page)
        val isOpen = tabs.any { it.docId == tab.docId }
        return copy(tabs = if (isOpen) tabs.map { if (it.docId == tab.docId) tab else it } else tabs + tab, activeDocId = tab.docId)
    }

    /** Enseña con su formato el documento activo; [beside], en el otro panel y sin dejar de escribir en este. */
    fun previewMarkdown(state: WorkbenchUiState, beside: Boolean): WorkbenchUiState {
        val tab = state.activeTab()?.takeIf { it.hasPreview } ?: return state
        val page = EditorPage.MarkdownPreview(tab.path, tab.docId, tab.title)
        if (!beside) return openPage(state, page)
        val here = state.focusedPane().let { pane -> pane.copy(tabs = pane.tabs.filterNot { it.docId == page.tabId }) }
        val other = if (here.paneId == 1) state.secondaryPane ?: EditorPaneState(paneId = 2) else state.primaryPane
        return updatePane(updatePane(state.copy(secondaryPane = state.secondaryPane ?: other), here), other.withPage(page))
            .withDrawerClosed().copy(overlay = WorkbenchOverlay.None, activeTopMenu = null)
    }

    /**
     * Pone delante la página de una extensión, en la columna que ella pide: 1, 2…, -1 la que tiene el
     * foco, -2 al lado, y 0 donde esté. Si [isNarrow] no se parte la pantalla para eso.
     */
    fun showWebview(state: WorkbenchUiState, page: EditorPage.Webview, column: Int, takesFocus: Boolean, isNarrow: Boolean): WorkbenchUiState {
        val holder = listOfNotNull(state.primaryPane, state.secondaryPane).find { pane -> pane.tabs.any { it.docId == page.tabId } }
        val hasBeside = state.secondaryPane != null || !isNarrow
        val target = when {
            column == 0 && holder != null -> holder.paneId
            column == 1 -> 1
            column == -2 && hasBeside -> 3 - state.focusedPaneId
            column >= 2 && hasBeside -> 2
            else -> state.focusedPaneId
        }
        val moved = if (holder != null && holder.paneId != target) closeTab(state, holder.paneId, page.tabId) else state
        val pane = (if (target == 2) moved.secondaryPane ?: EditorPaneState(paneId = 2) else moved.primaryPane).withPage(page)
        val shown = updatePane(moved, pane)
        return if (takesFocus) shown.withDrawerClosed().copy(focusedPaneId = target) else shown
    }

    fun updateWebview(state: WorkbenchUiState, id: Long, change: (EditorPage.Webview) -> EditorPage.Webview): WorkbenchUiState {
        fun EditorPaneState.updated() = copy(tabs = tabs.map { tab -> (tab.page as? EditorPage.Webview)?.takeIf { it.id == id }?.let { tab.copy(page = change(it)) } ?: tab })
        return state.copy(primaryPane = state.primaryPane.updated(), secondaryPane = state.secondaryPane?.updated())
    }

    fun closeWebviews(state: WorkbenchUiState, ids: Set<Long>): WorkbenchUiState =
        listOfNotNull(state.primaryPane, state.secondaryPane).fold(state) { before, pane ->
            val closing = pane.tabs.filter { (it.page as? EditorPage.Webview)?.id in ids }
            closing.fold(before) { left, tab -> closeTab(left, pane.paneId, tab.docId) }
        }

    /** Lleva el foco adonde se abre un enlace de [page]: su panel, o el otro si es un archivo que se edita. */
    fun focusForLink(state: WorkbenchUiState, page: EditorPage.MarkdownPreview, isPreview: Boolean): WorkbenchUiState {
        val own = if (state.secondaryPane?.tabs?.any { it.docId == page.tabId } == true) 2 else 1
        return focusPane(state, if (isPreview || state.secondaryPane == null) own else 3 - own)
    }

    /** Va a la pestaña con el texto de [page]; null si no está abierta. */
    fun showSource(state: WorkbenchUiState, page: EditorPage.MarkdownPreview): WorkbenchUiState? {
        val source = page.sourceIn(state) ?: return null
        val pane = listOfNotNull(state.focusedPane(), state.primaryPane, state.secondaryPane).first { source in it.tabs }
        return selectTab(focusPane(state, pane.paneId), pane.paneId, source.docId)
    }

    /** Ya se eligió qué versión de un documento se queda: no hay nada que comparar. */
    fun closeComparisonsWithDisk(state: WorkbenchUiState, docId: Long): WorkbenchUiState {
        val tabId = EditorPage.Comparison("", CoreCompareSource.Disk(docId), root = "").tabId
        return listOfNotNull(state.primaryPane, state.secondaryPane)
            .filter { pane -> pane.tabs.any { it.docId == tabId } }
            .fold(state) { acc, pane -> closeTab(acc, pane.paneId, tabId) }
    }

    /** Pinta con [name] sin elegirlo; sin nombre, vuelve al tema elegido. */
    fun previewTheme(state: WorkbenchUiState, name: String?): WorkbenchUiState {
        val wanted = name ?: state.settings.colorTheme
        if (state.theme.name == wanted) return state
        val theme = runCatching { coreClient.setTheme(wanted) }.getOrElse { return state }
        return state.copy(theme = ValCodeThemeTokens.fromCoreTheme(theme))
    }

    /** El sistema pasó al modo oscuro o al claro. */
    fun followSystem(state: WorkbenchUiState, isDark: Boolean): WorkbenchUiState =
        coreClient.setSystemDark(isDark)?.let { applySettings(state, it) } ?: state

    fun toggleTheme(state: WorkbenchUiState): WorkbenchUiState {
        if (state.settings.systemIsDark != null) {
            return setStatusMessage(state, t("El tema sigue al del sistema. Para cambiarlo a mano, desactiva «window.autoDetectColorScheme» en la configuración"))
        }
        return setThemeByName(state, if (state.theme.isDark) state.settings.lightTheme else state.settings.darkTheme)
    }

    fun toggleMinimap(state: WorkbenchUiState): WorkbenchUiState =
        saveSettings(state, state.settings.copy(minimapEnabled = !state.settings.minimapEnabled))
            .copy(overlay = WorkbenchOverlay.None)

    fun adjustFontSize(state: WorkbenchUiState, deltaSp: Int): WorkbenchUiState =
        saveSettings(state, state.settings.copy(fontSize = (state.settings.fontSize + deltaSp).coerceIn(8, 36)))

    fun toggleStickyScroll(state: WorkbenchUiState): WorkbenchUiState =
        saveSettings(state, state.settings.copy(stickyScrollEnabled = !state.settings.stickyScrollEnabled))

    fun toggleWordWrap(state: WorkbenchUiState): WorkbenchUiState =
        if (state.activeTab()?.page != null) state else mutateDoc(state, state.activeTab()?.docId, CoreEditorAction.ToggleWordWrap)

    fun toggleAutoSave(state: WorkbenchUiState): WorkbenchUiState =
        saveSettings(state, state.settings.copy(autoSave = if (state.settings.autoSave == "afterDelay") "off" else "afterDelay"))

    fun resetFontSize(state: WorkbenchUiState): WorkbenchUiState =
        saveSettings(state, state.settings.copy(fontSize = 14))

    fun setTopMenu(state: WorkbenchUiState, category: TopMenuCategory?): WorkbenchUiState =
        state.copy(activeTopMenu = category)

    fun newUntitledFile(state: WorkbenchUiState): WorkbenchUiState {
        val seq = state.untitledSeq
        val name = "Untitled-$seq"
        val meta = runCatching { coreClient.openScratch(name, "", null) }.getOrElse { err ->
            return state.copy(statusMessage = t("Error creando archivo: {0}", err.reason))
        }
        val updatedPane = attachMetaToPane(state.focusedPane(), meta)
        return updatePane(recordNavigation(state), updatedPane).copy(
            untitledSeq = seq + 1,
            overlay = WorkbenchOverlay.None,
            activeTopMenu = null,
            cursorLine = 1,
            cursorCol = 1,
            statusMessage = t("Creado {0}", name),
        )
    }

    fun saveAllDocuments(state: WorkbenchUiState): WorkbenchUiState {
        val allDirtyWithPaths = (state.primaryPane.tabs + state.secondaryPane?.tabs.orEmpty())
            .distinctBy { it.docId }
            .filter { it.isDirty && it.path != null }
        if (allDirtyWithPaths.isEmpty()) {
            return state.copy(statusMessage = t("Todos los archivos con ruta ya están guardados"))
        }
        var current = state
        var savedCount = 0
        val problems = mutableListOf<Pair<Long, Throwable>>()
        for (tab in allDirtyWithPaths) {
            runCatching { coreClient.saveDocument(tab.docId) }.onSuccess { meta ->
                current = syncMetaAcrossPanes(current, meta)
                savedCount++
            }.onFailure { problems += tab.docId to it }
        }
        return saveAllFinished(current, savedCount, problems)
    }

    fun saveAllFinished(
        state: WorkbenchUiState,
        savedCount: Int,
        problems: List<Pair<Long, Throwable>>,
    ): WorkbenchUiState {
        if (problems.isEmpty()) return state.copy(statusMessage = t("Guardado(s) {0} archivo(s)", savedCount))
        val (docId, err) = problems.firstOrNull { it.second.isFileChanged } ?: problems.first()
        val total = savedCount + problems.size
        return saveFailed(state, docId, err, t("Guardados {0}/{1} (error: {2})", savedCount, total, err.reason))
    }

    fun reopenClosedTab(state: WorkbenchUiState): WorkbenchUiState {
        val lastPath = state.closedTabPaths.lastOrNull()
            ?: return state.copy(statusMessage = t("No hay pestañas cerradas recientes"))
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
                statusMessage = t("Modo Zen activado (Ctrl+K Z para salir)"),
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
            return state.copy(statusMessage = t("0 problemas detectados"))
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
        if (state.activeTab() == null) return state
        return state.copy(
            overlay = WorkbenchOverlay.GoToSymbol("", documentSymbols(state)),
            activeTopMenu = null,
        )
    }

    private fun documentSymbols(state: WorkbenchUiState): List<CoreOutlineItem> =
        state.activeTab()?.let { coreClient.documentOutline(it.docId).items }.orEmpty()

    fun renameWorkspaceEntry(
        state: WorkbenchUiState,
        oldPath: String,
        newName: String,
    ): (WorkbenchUiState) -> WorkbenchUiState {
        val clean = newName.trim().trim('/')
        if (clean.isEmpty() || clean.contains("..") || clean.contains('/')) {
            return { setStatusMessage(it, t("Nombre inválido")) }
        }
        val newPath = "${oldPath.substringBeforeLast('/')}/$clean"
        if (newPath == oldPath) return { it }
        val moved = runCatching {
            if (isInTermux(state, oldPath)) {
                coreClient.termuxRenamePath(oldPath, newPath)
            } else {
                coreClient.renamePath(oldPath, newPath)
            }
        }.getOrElse { err -> return { setStatusMessage(it, t("Error renombrando: {0}", err.reason)) } }

        fun follow(path: String): String =
            if (path == oldPath || path.startsWith("$oldPath/")) newPath + path.removePrefix(oldPath) else path
        fun follow(point: NavigationPoint): NavigationPoint = point.copy(path = point.path?.let(::follow))

        val showTree = readTree(state, state.expandedDirs.map(::follow).toSet())
        return { cur ->
            moved.fold(showTree(cur), ::syncMetaAcrossPanes).copy(
                navBackStack = cur.navBackStack.map(::follow),
                navForwardStack = cur.navForwardStack.map(::follow),
                closedTabPaths = cur.closedTabPaths.map(::follow),
                statusMessage = t("Renombrado a {0}", clean),
            )
        }
    }

    fun openUserSettingsFile(state: WorkbenchUiState): WorkbenchUiState {
        val path = state.globalSettingsPath ?: return state
        val file = File(path)
        if (!file.exists()) {
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText("{\n}\n")
            }.onFailure { return setStatusMessage(state, t("No se pudo crear {0}: {1}", file.name, it.reason)) }
        }
        return openFile(state, path)
    }

    /** La configuración, buscando [query]: `@ext:editor.nombre` deja solo los ajustes de una extensión. */
    fun openSettings(state: WorkbenchUiState, query: String): WorkbenchUiState =
        openPage(state, EditorPage.Settings).copy(wantedSettings = query)

    /** El aviso de un `settings.json` mal escrito, si no se está arreglando ya. */
    fun settingsNotice(state: WorkbenchUiState): CoreSettingsProblem? =
        state.settingsProblem.takeIf { !state.isSettingsNoticeClosed && it?.path != state.activeTab()?.path }

    fun onViewportUpdated(
        state: WorkbenchUiState,
        paneId: Int,
        docId: Long,
        version: Long,
        line: Int,
        col: Int,
        symbol: String?,
        findStatus: CoreFindStatus,
    ): WorkbenchUiState {
        val meta = runCatching { coreClient.getDocumentMeta(docId) }.getOrNull()
        var next = if (meta != null) syncMetaAcrossPanes(state, meta) else state
        val pane = next.focusedPane()
        if (pane.activeDocId == docId) {
            next = updatePane(next, pane.copy(breadcrumbSymbol = symbol))
                .copy(cursorLine = line, cursorCol = col)
        }
        val drawn = paneById(next, paneId) ?: return next
        val isStale = drawn.findVisible && drawn.activeDocId == docId && drawn.findStatus != findStatus
        return if (isStale) updatePane(next, drawn.copy(findStatus = findStatus)) else next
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

    /** Pulsar el icono de un sitio que ya se ve esconde la barra, como en los demás. */
    fun selectContainer(state: WorkbenchUiState, id: String): WorkbenchUiState =
        if (state.activeActivity == ActivitySection.CONTRIBUTED && state.activeContainer == id) {
            state.copy(isSidebarVisible = !state.isSidebarVisible)
        } else {
            showContainer(state, id)
        }

    fun showContainer(state: WorkbenchUiState, id: String): WorkbenchUiState {
        val section = when (id) {
            "explorer" -> ActivitySection.EXPLORER
            "scm" -> ActivitySection.SOURCE_CONTROL
            "debug" -> ActivitySection.RUN_DEBUG
            else -> ActivitySection.CONTRIBUTED
        }
        val container = if (section == ActivitySection.CONTRIBUTED) id else state.activeContainer
        return state.copy(activeActivity = section, activeContainer = container, isSidebarVisible = true, isZenMode = false)
    }

    fun foldView(state: WorkbenchUiState, view: String, isOpen: Boolean): WorkbenchUiState =
        state.copy(viewFolding = state.viewFolding + (view to isOpen))

    fun toggleSidebar(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(isSidebarVisible = !state.isSidebarVisible)

    fun togglePanel(state: WorkbenchUiState): WorkbenchUiState =
        if (state.isPanelVisible) {
            state.copy(isPanelVisible = false, pendingFocus = null)
        } else {
            selectPanelTab(state, state.activePanelTab)
        }

    fun selectPanelTab(state: WorkbenchUiState, tab: BottomPanelTab): WorkbenchUiState =
        state.copy(
            activePanelTab = tab,
            isPanelVisible = true,
            pendingFocus = if (tab == BottomPanelTab.TERMINAL) FocusTarget.TERMINAL else null,
        )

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
        showTermuxSetup = errorMessage != null,
    )

    fun setTermuxSetupVisible(state: WorkbenchUiState, visible: Boolean): WorkbenchUiState =
        state.copy(showTermuxSetup = visible)

    fun onAgentConnected(
        state: WorkbenchUiState,
        status: CoreAgentStatus,
        ptyChannelId: Int?,
    ): WorkbenchUiState {
        val local = state.terminalTabs.filter { it.isLocal }
        val tabs = if (ptyChannelId != null) local + nextTab(local, ptyChannelId, isLocal = false) else local
        return state.copy(
            agentStatus = status,
            isConnectingAgent = false,
            termuxSetupCommand = null,
            termuxErrorMessage = null,
            showTermuxSetup = false,
            ptyChannelId = ptyChannelId ?: local.lastOrNull()?.channelId,
            ptyExitCode = null,
            terminalTabs = tabs,
            isPanelVisible = true,
            activePanelTab = BottomPanelTab.TERMINAL,
            statusMessage = t("Termux conectado (PID {0}, {1} ms)", status.pid, status.lastRttMs),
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
            statusMessage = t("Reconectado con valcode-agent ({0} ms)", status.lastRttMs),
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
        val previous = state.terminalTabs.map {
            if (it.exitCode == null && !it.isLocal) it.copy(exitCode = -1) else it
        }
        val relaunched = state.copy(
            agentStatus = status,
            isConnectingAgent = false,
            termuxSetupCommand = null,
            termuxErrorMessage = null,
            showTermuxSetup = false,
            terminalTabs = previous + nextTab(previous, newChannelId, isLocal = false),
            statusMessage = t("Termux se reinició: se abrió una sesión nueva (PID {0})", status.pid),
        )
        // Nadie pidió reconectar: a quien escribe en una terminal de la app no se le cambia de sitio.
        if (state.isLocalTerminalActive()) return relaunched
        return relaunched.copy(
            ptyChannelId = newChannelId,
            ptyExitCode = null,
            isPanelVisible = true,
            activePanelTab = BottomPanelTab.TERMINAL,
        )
    }

    fun onAgentDisconnected(
        state: WorkbenchUiState,
        reason: String? = null,
        errorReason: String? = null,
    ): WorkbenchUiState {
        // Las terminales de la propia app no dependen de Termux y siguen abiertas.
        val local = state.terminalTabs.filter { it.isLocal }
        val active = local.find { it.channelId == state.ptyChannelId } ?: local.lastOrNull()
        return state.copy(
            agentStatus = CoreAgentStatus.DISCONNECTED,
            isConnectingAgent = false,
            ptyChannelId = active?.channelId,
            ptyExitCode = active?.exitCode,
            terminalTabs = local,
            lspServers = emptyList(),
            diagnostics = emptyList(),
            statusMessage = reason ?: t("Desconectado de valcode-agent"),
            termuxErrorMessage = errorReason,
            showTermuxSetup = errorReason != null && !state.isLocalTerminalActive(),
        )
    }

    fun setPtySession(
        state: WorkbenchUiState,
        channelId: Int?,
        exitCode: Int? = null,
    ): WorkbenchUiState = state.copy(
        ptyChannelId = channelId,
        ptyExitCode = exitCode,
    )

    private fun nextTab(tabs: List<TerminalTabState>, channelId: Int, isLocal: Boolean): TerminalTabState {
        val shell = if (isLocal) "sh" else "bash"
        // El número más alto en uso, no la cantidad: al cerrar pestañas no se repiten nombres.
        val last = tabs.filter { it.isLocal == isLocal }
            .maxOfOrNull { it.label.substringAfterLast('#').toIntOrNull() ?: 0 } ?: 0
        return TerminalTabState(channelId = channelId, label = "$shell #${last + 1}", isLocal = isLocal)
    }

    /** Una terminal que abrió una extensión: no se pone delante hasta que ella lo pida. */
    fun addExtensionTerminal(state: WorkbenchUiState, channelId: Int, name: String): WorkbenchUiState =
        state.copy(terminalTabs = state.terminalTabs + TerminalTabState(channelId, name), ptyChannelId = state.ptyChannelId ?: channelId)

    fun addTerminalTab(state: WorkbenchUiState, channelId: Int, isLocal: Boolean = false): WorkbenchUiState {
        val tab = nextTab(state.terminalTabs, channelId, isLocal)
        return state.copy(
            terminalTabs = state.terminalTabs + tab,
            showTermuxSetup = false,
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
                statusMessage = t("Error cambiando lenguaje: {0}", err.reason),
            )
        }
        return syncMetaAcrossPanes(state, meta).copy(
            overlay = WorkbenchOverlay.None,
            mutationTick = state.mutationTick + 1,
            statusMessage = t("Lenguaje cambiado a {0}", meta.languageId),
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
        return opened.withDrawerClosed().copy(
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
    ): (WorkbenchUiState) -> WorkbenchUiState {
        runCatching {
            if (isInTermux(state, path)) {
                coreClient.termuxDeletePath(path, recursive = isDir)
            } else {
                coreClient.deletePath(path)
            }
        }.onFailure { err -> return { setStatusMessage(it, t("Error eliminando: {0}", err.reason)) } }
        fun isGone(other: String?): Boolean = other != null && (other == path || other.startsWith("$path/"))

        val showTree = readTree(state, state.expandedDirs.filterNot(::isGone).toSet())
        return { cur ->
            // Lo que tenía cambios sin guardar sigue abierto: es la única copia que queda.
            val closed = listOfNotNull(cur.primaryPane, cur.secondaryPane).fold(showTree(cur)) { acc, pane ->
                pane.tabs.filter { isGone(it.path) && !it.isDirty }.fold(acc) { s, tab -> closeTab(s, pane.paneId, tab.docId) }
            }
            closed.copy(
                closedTabPaths = closed.closedTabPaths.filterNot(::isGone),
                statusMessage = t("Eliminado {0}", path.substringAfterLast('/')),
            )
        }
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

    fun updateGitStatus(state: WorkbenchUiState, status: CoreGitStatus): WorkbenchUiState =
        state.copy(gitStatus = status, gitRevision = state.gitRevision + 1, gitCommitMessage = commitMessage(state, status.mergeMessage))

    /** Al empezar una fusión se propone el mensaje de Git; al anularla se quita, si nadie lo cambió. */
    private fun commitMessage(state: WorkbenchUiState, proposed: String?): String {
        val before = state.gitStatus.mergeMessage
        return when {
            proposed != null && before == null -> state.gitCommitMessage.ifBlank { proposed }
            proposed == null && before == state.gitCommitMessage -> ""
            else -> state.gitCommitMessage
        }
    }

    fun updateDiagnostics(state: WorkbenchUiState, found: List<CoreLspDiagnostic>): WorkbenchUiState =
        state.copy(diagnostics = found, mutationTick = state.mutationTick + 1)

    fun updateLspServers(state: WorkbenchUiState, servers: List<CoreLspServerStatus>): WorkbenchUiState =
        state.copy(lspServers = servers)

    fun updateDetectedTools(
        state: WorkbenchUiState,
        toolPaths: Map<String, String?>,
    ): WorkbenchUiState = state.copy(detectedToolPaths = toolPaths)

    fun updateExtensions(state: WorkbenchUiState, change: (ExtensionsState) -> ExtensionsState): WorkbenchUiState =
        state.copy(extensions = change(state.extensions))

    /** Pone lo instalado y, con ello, los temas y lenguajes que hay: un archivo abierto puede cambiar de lenguaje. */
    fun updateInstalledExtensions(
        state: WorkbenchUiState,
        installed: List<CoreInstalledExtension>,
    ): WorkbenchUiState {
        val documents = state.allTabs().filter { it.page == null }
        val metas = documents.mapNotNull { runCatching { coreClient.getDocumentMeta(it.docId) }.getOrNull() }
        return metas.fold(state, ::syncMetaAcrossPanes).copy(
            extensions = state.extensions.copy(installed = installed),
            themesList = coreClient.listThemes(),
            iconThemesList = runCatching { coreClient.listIconThemes() }.getOrDefault(state.iconThemesList),
            languages = coreClient.listLanguages(),
            mutationTick = state.mutationTick + 1,
        )
    }

    /** Recién instalada: si trae un programa, pregunta si se confía en ella; si trae temas, ofrece elegir uno. */
    fun extensionInstalled(
        state: WorkbenchUiState,
        extension: CoreInstalledExtension,
        installed: List<CoreInstalledExtension>,
    ): WorkbenchUiState {
        val next = updateInstalledExtensions(state, installed)
        // La página pudo leerse de la tienda; al volver a ella se lee de lo instalado.
        val pages = next.extensions.pages.filterKeys { !it.equals(extension.id, ignoreCase = true) }
        val ready = next.copy(
            extensions = next.extensions.copy(busyId = null, pages = pages),
            statusMessage = t("{0} {1} instalada", extension.name, extension.version),
        )
        return when {
            extension.hasProgram && !extension.isTrusted -> ready.copy(overlay = WorkbenchOverlay.TrustExtension(extension))
            extension.themes.isNotEmpty() -> pickTheme(ready, extension.themes)
            extension.iconThemes.isNotEmpty() -> pickIconTheme(ready, extension.iconThemes)
            else -> ready
        }
    }

    /** Abre el selector con esos temas, o con todos. */
    fun pickTheme(state: WorkbenchUiState, names: List<String> = state.themesList): WorkbenchUiState {
        val themes = names.mapNotNull { name ->
            runCatching { coreClient.loadTheme(name).let { ThemeChoice(name, it.isDark, it.isHighContrast) } }.getOrNull()
        }
        val forSystemDark = state.settings.systemIsDark
        // Primero los del modo que toca; los de alto contraste, al final.
        val inOrder = themes.sortedWith(compareBy({ it.isHighContrast }, { it.isDark != (forSystemDark ?: false) }))
        return state.copy(overlay = WorkbenchOverlay.ThemePicker("", inOrder, forSystemDark), activeTopMenu = null)
    }

    fun pickIconTheme(state: WorkbenchUiState, names: List<String> = state.iconThemesList): WorkbenchUiState =
        state.copy(overlay = WorkbenchOverlay.IconThemePicker("", names), activeTopMenu = null)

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
        val saved = saveSettings(state, state.settings.copy(inputMode = nextMode))
        val label = when (nextMode) {
            "touch" -> t("táctil")
            "desktop" -> t("escritorio")
            else -> t("automático")
        }
        return applyHardwareKeyboardState(saved, hardwareKeyboardAttached)
            .copy(overlay = WorkbenchOverlay.None, statusMessage = t("Modo de entrada: {0}", label))
    }

    fun commandUsed(state: WorkbenchUiState, id: String): WorkbenchUiState =
        state.copy(usedCommands = (listOf(id) + (state.usedCommands - id)).take(50))

    /** Pone la interfaz en el idioma [setting]; «auto» es el del dispositivo, que puede haber cambiado. */
    fun useDisplayLanguage(setting: String) {
        val tag = if (setting == L10n.AUTO) systemLanguage() else setting
        val shown = coreClient.setDisplayLanguage(tag)
        if (shown.id != L10n.language) L10n.use(shown.id, shown.texts)
    }

    /** [id] es «auto» o el código de un idioma. */
    fun setDisplayLanguage(state: WorkbenchUiState, id: String): WorkbenchUiState =
        saveSettings(state, state.settings.copy(displayLanguage = id)).copy(overlay = WorkbenchOverlay.None)

    fun setIconThemeByName(state: WorkbenchUiState, name: String): WorkbenchUiState {
        val resolved = runCatching { coreClient.setIconTheme(name) }.getOrElse { err ->
            return state.copy(statusMessage = t("Icon theme error: {0}", err.reason))
        }
        return saveSettings(state, state.settings.copy(iconTheme = resolved)).copy(overlay = WorkbenchOverlay.None)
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

    fun tabFromMeta(meta: CoreDocumentMeta): OpenTab = OpenTab(
        docId = meta.docId,
        name = meta.title,
        path = meta.path,
        languageId = meta.languageId,
        isDirty = meta.isDirty,
        lineEnding = meta.lineEnding,
        tabSize = meta.tabSize,
        insertSpaces = meta.insertSpaces,
        wordWrap = meta.wordWrap,
        minimap = meta.minimap,
        stickyScroll = meta.stickyScroll,
        hasPreview = meta.hasPreview,
    )

    /** Hace [action] si hay conflictos, y si no dice por qué no. */
    private fun settleConflict(state: WorkbenchUiState, docId: Long?, action: CoreEditorAction): WorkbenchUiState {
        val before = docId?.let(coreClient::conflictCount) ?: 0
        if (docId == null || before == 0) return setStatusMessage(state, t("No hay conflictos en este archivo"))
        val settled = mutateDoc(state, docId, action)
        val isOutside = action is CoreEditorAction.ResolveConflict && coreClient.conflictCount(docId) == before
        return if (isOutside) setStatusMessage(settled, t("El cursor no está en ningún conflicto")) else settled
    }

    private fun compareConflicts(state: WorkbenchUiState): WorkbenchUiState {
        val tab = state.activeTab()?.takeIf { it.page == null && coreClient.conflictCount(it.docId) > 0 }
            ?: return setStatusMessage(state, t("No hay conflictos en este archivo"))
        return openPage(state, EditorPage.Comparison(tab.title, CoreCompareSource.Conflicts(tab.docId), state.workspaceRoot))
    }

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
        val newTab = tabFromMeta(meta)
        val updatedTabs = if (pane.tabs.any { it.docId == meta.docId }) {
            pane.tabs.map { if (it.docId == meta.docId) newTab else it }
        } else {
            pane.tabs + newTab
        }
        return pane.copy(tabs = updatedTabs, activeDocId = meta.docId)
    }

    fun syncMetaAcrossPanes(state: WorkbenchUiState, meta: CoreDocumentMeta): WorkbenchUiState {
        fun updateList(list: List<OpenTab>): List<OpenTab> = list.map { t ->
            if (t.docId == meta.docId) {
                t.copy(
                    name = meta.title,
                    path = meta.path,
                    languageId = meta.languageId,
                    isDirty = meta.isDirty,
                    lineEnding = meta.lineEnding,
                    tabSize = meta.tabSize,
                    insertSpaces = meta.insertSpaces,
                    wordWrap = meta.wordWrap,
                    minimap = meta.minimap,
                    stickyScroll = meta.stickyScroll,
                    hasPreview = meta.hasPreview,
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
        onUnreadable: () -> Unit = {},
    ): List<FileTreeNode> {
        val out = mutableListOf<FileTreeNode>()
        fun walk(dirPath: String, depth: Int) {
            if (depth > 6) return
            val entries = runCatching {
                if (useTermux) coreClient.termuxListDirectory(dirPath, showHidden = true)
                else coreClient.listDirectory(dirPath, showHidden = true)
            }.onFailure { onUnreadable() }.getOrDefault(emptyList())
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

/** Una vista sola en su sitio no se puede plegar: no quedaría nada. */
fun WorkbenchUiState.isViewOpen(container: CoreViewContainer, view: CoreExtensionView): Boolean =
    container.title.isNotEmpty() && container.views.size == 1 || (viewFolding[view.id] ?: !view.startsClosed)
