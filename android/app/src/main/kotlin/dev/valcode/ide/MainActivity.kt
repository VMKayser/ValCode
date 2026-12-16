package dev.valcode.ide

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.NativeValCodeCoreClient
import dev.valcode.ide.termux.AgentLaunchOutcome
import dev.valcode.ide.termux.AnsiTerminalBuffer
import dev.valcode.ide.termux.TermuxBridgeManager
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.EditorSurfaceView
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.KeyMatchResult
import dev.valcode.ide.ui.editor.KeyStroke
import dev.valcode.ide.ui.editor.KeybindingEngine
import dev.valcode.ide.marketplace.MarketplaceExtension
import dev.valcode.ide.marketplace.OpenVsxClient
import dev.valcode.ide.ui.workbench.ActivitySection
import dev.valcode.ide.ui.workbench.BottomPanelTab
import dev.valcode.ide.ui.workbench.ExtensionsSubTab
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchShell
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import dev.valcode.ide.workspace.SampleWorkspaceSeeder
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    private lateinit var coreClient: NativeValCodeCoreClient
    private lateinit var controller: WorkbenchController
    private var uiState by mutableStateOf<WorkbenchUiState?>(null)
    private val activeSurfaces = mutableMapOf<Int, EditorSurfaceView>()
    private val globalKeybindings = KeybindingEngine()
    private var pendingSdcardSwitch = false
    private val extensionStorageDir: File by lazy { File(filesDir, "imported_vsix") }

    private val termuxRpcExecutor = Executors.newSingleThreadExecutor()
    private val marketplaceExecutor = Executors.newSingleThreadExecutor()
    private val ptyPollerExecutor = Executors.newSingleThreadScheduledExecutor()
    private val terminalBuffers = mutableMapOf<Int, AnsiTerminalBuffer>()
    private val emptyTerminalBuffer = AnsiTerminalBuffer()

    @Volatile
    private var ptyPollTask: ScheduledFuture<*>? = null

    @Volatile
    private var lspSyncDebounceTask: ScheduledFuture<*>? = null
    private val lastLspSyncedVersions = mutableMapOf<Long, Long>()

    @Volatile
    private var isActivityStarted = false

    @Volatile
    private var isTerminalFocused = false
    private var lastPtyCols = 100
    private var lastPtyRows = 28

    private val termuxPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val env = TermuxBridgeManager.inspectEnvironment(this)
        uiState?.let { st ->
            val msg = if (granted) {
                "Permiso Termux RUN_COMMAND concedido"
            } else {
                "Permiso Termux RUN_COMMAND denegado"
            }
            uiState = controller.updateTermuxEnv(st, env).copy(statusMessage = msg)
        }
    }

    private val vsixPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val current = uiState ?: return@registerForActivityResult
        val tempVsix = File(cacheDir, "import_temp.vsix")
        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                tempVsix.outputStream().use { out -> input.copyTo(out) }
            }
            extensionStorageDir.mkdirs()
            val imported = controller.importVsix(current, tempVsix.absolutePath, extensionStorageDir.absolutePath)
            val installed = runCatching {
                coreClient.loadInstalledExtensions(extensionStorageDir.absolutePath)
            }.getOrNull()
            uiState = if (installed != null) {
                controller.updateInstalledExtensions(imported, installed)
            } else {
                imported
            }
            activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        }.onFailure { err ->
            uiState = controller.setStatusMessage(current, "Error leyendo .vsix: ${err.message}")
        }
        tempVsix.delete()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        coreClient = NativeValCodeCoreClient()
        controller = WorkbenchController(coreClient)

        extensionStorageDir.mkdirs()
        val restoredExtensions = runCatching {
            coreClient.loadInstalledExtensions(extensionStorageDir.absolutePath)
        }.getOrDefault(emptyList())
        val restoredThemes = runCatching { coreClient.listThemes() }.getOrNull()

        val starterWorkspace = SampleWorkspaceSeeder.ensureDemoWorkspace(this)
        val globalSettings = File(filesDir, "settings.json").absolutePath
        val initialEnv = TermuxBridgeManager.inspectEnvironment(this)
        val baseInitial = controller.updateTermuxEnv(
            controller.initialState(starterWorkspace, globalSettings),
            initialEnv,
        )
        val withExtensions = controller.updateInstalledExtensions(baseInitial, restoredExtensions)
        val initial = if (restoredThemes != null) {
            withExtensions.copy(themesList = restoredThemes)
        } else {
            withExtensions
        }
        uiState = initial
        refreshGitStatusAsync()

        setContent {
            val state = uiState ?: return@setContent

            LaunchedEffect(state.theme.isDark) {
                if (state.theme.isDark) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                    )
                }
            }

            ValCodeTheme(tokens = state.theme) {
                WorkbenchShell(
                    state = state,
                    coreClient = coreClient,
                    onRegisterSurface = { paneId, view -> activeSurfaces[paneId] = view },
                    onToggleTheme = { uiState = controller.toggleTheme(state) },
                    onSelectTheme = { name -> uiState = controller.setThemeByName(state, name) },
                    onSelectActivity = { sec ->
                        val next = controller.selectActivity(state, sec)
                        uiState = next
                        if (sec == ActivitySection.LANGUAGES &&
                            next.isSidebarVisible &&
                            next.marketplaceResults.isEmpty() &&
                            !next.isLoadingMarketplace
                        ) {
                            runMarketplaceSearchAsync(next.marketplaceQuery, next.marketplaceCategory)
                        }
                    },
                    onToggleSidebar = { uiState = controller.toggleSidebar(state) },
                    onResizeSidebar = { deltaDp -> uiState = controller.resizeSidebar(state, deltaDp) },
                    onTogglePanel = {
                        val toggled = controller.togglePanel(state)
                        uiState = toggled
                        if (!toggled.isPanelVisible) isTerminalFocused = false
                    },
                    onSelectPanelTab = { tab ->
                        uiState = controller.selectPanelTab(state, tab)
                        if (tab != BottomPanelTab.TERMINAL) isTerminalFocused = false
                    },
                    onOpenFile = { path -> openFilePossiblyRemote(path) },
                    onToggleDir = { dir -> toggleDirPossiblyRemote(dir) },
                    onOpenNewEntryDialog = { isDir ->
                        uiState = controller.setOverlay(
                            state,
                            WorkbenchOverlay.NewEntryDialog(isDir, state.workspaceRoot),
                        )
                    },
                    onCreateEntry = { parent, name, isDir ->
                        if (state.isTermuxWorkspace || parent.startsWith("/data/data/com.termux/")) {
                            termuxRpcExecutor.execute {
                                val updated = controller.createWorkspaceEntry(state, parent, name, isDir)
                                runOnUiThread { uiState = updated }
                            }
                        } else {
                            uiState = controller.createWorkspaceEntry(state, parent, name, isDir)
                        }
                    },
                    onOpenSdcard = { handleOpenSdcard() },
                    onSelectTab = { paneId, docId ->
                        uiState = controller.selectTab(state, paneId, docId)
                        refreshGitMarkersAsync()
                        syncDocLspSoon(docId)
                    },
                    onCloseTab = { paneId, docId ->
                        val next = controller.closeTab(state, paneId, docId)
                        uiState = next
                        val stillOpen = next.primaryPane.tabs.any { it.docId == docId } ||
                            (next.secondaryPane?.tabs?.any { it.docId == docId } == true)
                        if (!stillOpen && state.agentStatus.connected) {
                            termuxRpcExecutor.execute {
                                runCatching { coreClient.lspCloseDocument(docId) }
                                refreshLspDiagnosticsOnWorker()
                            }
                        }
                    },
                    onToggleSplit = { uiState = controller.toggleSplitEditor(state) },
                    onFocusPane = { paneId -> uiState = controller.focusPane(state, paneId) },
                    onKeyCommand = { cmd -> dispatchCommand(cmd) },
                    onChordHint = { hint -> uiState?.let { uiState = controller.setStatusMessage(it, hint) } },
                    onViewportUpdated = { docId, ver, ln, col, sym ->
                        uiState?.let { cur ->
                            uiState = controller.onViewportUpdated(cur, docId, ver, ln, col, sym)
                            if (cur.agentStatus.connected && lastLspSyncedVersions[docId] != ver) {
                                lastLspSyncedVersions[docId] = ver
                                scheduleDebouncedLspSync(docId)
                            }
                        }
                    },
                    onFindQueryChange = { paneId, q -> uiState = controller.updateFind(state, paneId, q) },
                    onReplaceQueryChange = { paneId, r -> uiState = controller.updateReplaceQuery(state, paneId, r) },
                    onReplaceAction = { paneId, all ->
                        uiState = controller.replaceInActive(state, paneId, all)
                        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                    },
                    onCloseFind = { paneId -> uiState = controller.toggleFind(state, paneId, replace = false) },
                    onOpenQuickOpen = { uiState = controller.openQuickOpen(state) },
                    onQuickOpenQueryChange = { q -> uiState = controller.updateQuickOpenQuery(state, q) },
                    onOpenCommandPalette = { uiState = controller.openCommandPalette(state) },
                    onCommandPaletteQueryChange = { q -> uiState = controller.updateCommandPaletteQuery(state, q) },
                    onContextMenu = { x, y ->
                        uiState = controller.setOverlay(state, WorkbenchOverlay.ContextMenu(x, y))
                    },
                    onDismissOverlay = { uiState = controller.setOverlay(state, WorkbenchOverlay.None) },
                    onImportVsix = { vsixPickerLauncher.launch(arrayOf("*/*")) },
                    onToggleMinimap = { uiState = controller.toggleMinimap(state) },
                    onAdjustFontSize = { delta -> uiState = controller.adjustFontSize(state, delta) },
                    onOpenSettingsFile = { uiState = controller.openSettingsFile(state) },
                    onOpenTermuxHome = { openTermuxHomeAsync() },
                    onConnectTermux = { connectTermuxAsync() },
                    onDisconnectTermux = { disconnectTermuxAsync() },
                    onRequestTermuxPermission = {
                        termuxPermissionLauncher.launch(TermuxBridgeManager.PERMISSION_RUN_COMMAND)
                    },
                    onCopyTermuxSetup = {
                        val cmd = TermuxBridgeManager.copySetupCommandToClipboard(this)
                        uiState?.let { st ->
                            uiState = controller.setConnectingAgent(
                                st,
                                connecting = false,
                                setupCommand = cmd,
                                statusMessage = "Comando copiado: ábrelo en Termux y pégalo",
                            )
                        }
                    },
                    onOpenTermuxApp = {
                        if (!TermuxBridgeManager.openTermuxApp(this)) {
                            uiState?.let { st ->
                                uiState = controller.setStatusMessage(st, "No se encontró Termux instalado")
                            }
                        }
                    },
                    onOpenBatterySettings = { TermuxBridgeManager.openBatteryOptimizationSettings(this) },
                    onProbeTermuxTools = { probeTermuxToolsAsync() },
                    onSelectTerminalTab = { cid -> selectTerminalTab(cid) },
                    onNewTerminalTab = { spawnNewTerminalTabAsync() },
                    onCloseTerminalTab = { cid -> closeTerminalTabAsync(cid) },
                    onClearTerminal = {
                        val cid = uiState?.ptyChannelId
                        if (cid != null) {
                            val buf = bufferForChannel(cid)
                            buf.clear()
                            uiState?.let { st -> uiState = controller.updateTerminalSnapshot(st, buf.snapshot()) }
                        }
                    },
                    onSendPtyBytes = { bytes -> sendPtyBytesAsync(bytes) },
                    onSendPtyInterrupt = { sendPtyInterruptAsync() },
                    onResizePty = { cols, rows -> resizePtyAsync(cols, rows) },
                    onTerminalFocusChanged = { focused -> isTerminalFocused = focused },
                    onSearchQueryChange = { q ->
                        uiState?.let { uiState = controller.updateSearchState(it, query = q) }
                    },
                    onToggleSearchCaseSensitive = {
                        uiState?.let { st ->
                            uiState = controller.updateSearchState(st, caseSensitive = !st.searchCaseSensitive)
                        }
                    },
                    onRunGlobalSearch = { runGlobalSearchAsync() },
                    onJumpToLocation = { path, line0, col -> jumpToLocationAsync(path, line0, col) },
                    onRefreshGit = { refreshGitStatusAsync() },
                    onGitCommitMessageChange = { msg ->
                        uiState?.let { uiState = controller.updateGitCommitMessage(it, msg) }
                    },
                    onGitStageFile = { rel -> runGitActionAsync { coreClient.gitStage(it, rel) } },
                    onGitUnstageFile = { rel -> runGitActionAsync { coreClient.gitUnstage(it, rel) } },
                    onGitDiscardFile = { rel -> runGitActionAsync { coreClient.gitDiscard(it, rel) } },
                    onGitCommit = { commitGitAsync() },
                    onOpenLanguagePicker = {
                        uiState?.let { uiState = controller.setOverlay(it, WorkbenchOverlay.LanguagePicker("")) }
                    },
                    onSelectLanguage = { langId -> selectDocumentLanguageAsync(langId) },
                    onInstallLanguageTool = { cmd -> installLanguageToolInTerminal(cmd) },
                    onInsertCompletion = { txt -> insertCompletionText(txt) },
                    onSelectExtensionsSubTab = { subTab ->
                        val cur = uiState ?: return@WorkbenchShell
                        val next = controller.selectExtensionsSubTab(cur, subTab)
                        uiState = next
                        if (subTab == ExtensionsSubTab.MARKETPLACE &&
                            next.marketplaceResults.isEmpty() &&
                            !next.isLoadingMarketplace
                        ) {
                            runMarketplaceSearchAsync(next.marketplaceQuery, next.marketplaceCategory)
                        }
                    },
                    onMarketplaceQueryChange = { q ->
                        uiState?.let { cur ->
                            uiState = controller.updateMarketplaceState(cur, query = q)
                        }
                    },
                    onRunMarketplaceSearch = { q, cat ->
                        runMarketplaceSearchAsync(q, cat)
                    },
                    onInstallMarketplaceExtension = { ext ->
                        installMarketplaceExtensionAsync(ext)
                    },
                    onUninstallExtension = { slug ->
                        uninstallExtensionAsync(slug)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        val st = uiState
        if (st != null && st.agentStatus.connected && st.terminalTabs.any { it.exitCode == null }) {
            scheduleNextPtyPoll(33L)
        }
    }

    override fun onResume() {
        super.onResume()
        activeSurfaces.values.forEach { it.resumeTimersIfFocused() }
        val env = TermuxBridgeManager.inspectEnvironment(this)
        uiState?.let { uiState = controller.updateTermuxEnv(it, env) }
        if (pendingSdcardSwitch && hasAllFilesPermission()) {
            pendingSdcardSwitch = false
            uiState?.let {
                uiState = controller.openWorkspaceRoot(it, Environment.getExternalStorageDirectory().absolutePath)
                refreshGitStatusAsync()
            }
        }
    }

    override fun onStop() {
        // Rule R-05: pause cursor blink, PTY polling, LSP debounce & evict idle LSP servers cleanly
        isActivityStarted = false
        cancelPtyPoll()
        lspSyncDebounceTask?.cancel(false)
        lspSyncDebounceTask = null
        activeSurfaces.values.forEach { it.pauseTimers() }
        termuxRpcExecutor.execute {
            runCatching { coreClient.lspEvictIdle(300L) }
        }
        super.onStop()
    }

    override fun onDestroy() {
        cancelPtyPoll()
        lspSyncDebounceTask?.cancel(false)
        termuxRpcExecutor.shutdownNow()
        marketplaceExecutor.shutdownNow()
        ptyPollerExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && uiState?.overlay != WorkbenchOverlay.None) {
                uiState?.let { uiState = controller.setOverlay(it, WorkbenchOverlay.None) }
                return true
            }
            // Intercept global workbench shortcuts when editor surface doesn't already own focus
            if (currentFocus !is EditorSurfaceView && (event.isCtrlPressed || event.isAltPressed)) {
                val stroke = KeyStroke(
                    keyCode = event.keyCode,
                    ctrl = event.isCtrlPressed,
                    shift = event.isShiftPressed,
                    alt = event.isAltPressed,
                    meta = event.isMetaPressed,
                )
                when (val res = globalKeybindings.match(stroke, SystemClock.uptimeMillis())) {
                    is KeyMatchResult.Matched -> {
                        if (isTerminalFocused &&
                            res.command != KeyCommand.TOGGLE_PANEL &&
                            res.command != KeyCommand.COMMAND_PALETTE
                        ) {
                            return super.dispatchKeyEvent(event)
                        }
                        dispatchCommand(res.command)
                        return true
                    }
                    is KeyMatchResult.PendingChord -> {
                        if (!isTerminalFocused) {
                            uiState?.let { uiState = controller.setStatusMessage(it, res.hint) }
                            return true
                        }
                    }
                    KeyMatchResult.Unmatched -> Unit
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun connectTermuxAsync() {
        val current = uiState ?: return
        if (current.isConnectingAgent) return
        uiState = controller.setConnectingAgent(
            state = controller.selectPanelTab(current, BottomPanelTab.TERMINAL),
            connecting = true,
            statusMessage = "Lanzando valcode-agent en Termux...",
        )
        val cols = lastPtyCols
        val rows = lastPtyRows

        termuxRpcExecutor.execute {
            val sessionHex = runCatching { coreClient.termuxGenerateSessionHex() }.getOrElse { err ->
                runOnUiThread {
                    uiState?.let { st ->
                        uiState = controller.setConnectingAgent(
                            st,
                            connecting = false,
                            statusMessage = "Error generando clave HMAC: ${err.message}",
                        )
                    }
                }
                return@execute
            }

            when (val launch = TermuxBridgeManager.launchAgentViaRunCommand(this, sessionHex)) {
                is AgentLaunchOutcome.Ready -> {
                    val connResult = runCatching {
                        val status = coreClient.termuxConnectAgent(launch.port, launch.sessionHex)
                        val pty = coreClient.ptySpawnShell(status.home, cols, rows)
                        status to pty
                    }
                    runOnUiThread {
                        val st = uiState ?: return@runOnUiThread
                        connResult.onSuccess { (status, pty) ->
                            val buf = bufferForChannel(pty.channelId)
                            buf.clear()
                            buf.resize(cols, rows)
                            uiState = controller.updateTerminalSnapshot(
                                controller.onAgentConnected(st, status, pty.channelId),
                                buf.snapshot(),
                            )
                            scheduleNextPtyPoll(25L)
                            probeTermuxToolsAsync()
                            refreshGitStatusAsync()
                            st.activeTab()?.docId?.let { syncDocLspSoon(it) }
                        }.onFailure { err ->
                            uiState = controller.setConnectingAgent(
                                st,
                                connecting = false,
                                statusMessage = "Handshake HMAC falló: ${err.message}",
                            )
                        }
                    }
                }
                is AgentLaunchOutcome.NeedsSetup -> {
                    runOnUiThread {
                        uiState?.let { st ->
                            uiState = controller.setConnectingAgent(
                                st,
                                connecting = false,
                                setupCommand = launch.installCommand,
                                statusMessage = launch.reason,
                            )
                        }
                    }
                }
                is AgentLaunchOutcome.Failed -> {
                    runOnUiThread {
                        uiState?.let { st ->
                            uiState = controller.setConnectingAgent(
                                st,
                                connecting = false,
                                statusMessage = launch.reason,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun disconnectTermuxAsync() {
        cancelPtyPoll()
        terminalBuffers.clear()
        termuxRpcExecutor.execute {
            runCatching { coreClient.termuxDisconnectAgent(shutdownRemote = true) }
            runOnUiThread {
                uiState?.let { st ->
                    uiState = controller.updateTerminalSnapshot(
                        controller.onAgentDisconnected(st, "Agente Termux apagado"),
                        emptyTerminalBuffer.snapshot(),
                    )
                }
            }
        }
    }

    private fun spawnNewTerminalTabAsync() {
        val st = uiState ?: return
        if (!st.agentStatus.connected) return
        val cwd = st.agentStatus.home.ifBlank { null }
        val cols = lastPtyCols
        val rows = lastPtyRows
        termuxRpcExecutor.execute {
            runCatching { coreClient.ptySpawnShell(cwd, cols, rows) }
                .onSuccess { session ->
                    val buf = bufferForChannel(session.channelId)
                    buf.clear()
                    buf.resize(cols, rows)
                    runOnUiThread {
                        uiState?.let { cur ->
                            uiState = controller.updateTerminalSnapshot(
                                controller.addTerminalTab(cur, session.channelId),
                                buf.snapshot(),
                            )
                        }
                        scheduleNextPtyPoll(25L)
                    }
                }
                .onFailure { err ->
                    runOnUiThread {
                        uiState?.let { cur ->
                            uiState = controller.setStatusMessage(cur, "Error creando shell: ${err.message}")
                        }
                    }
                }
        }
    }

    private fun selectTerminalTab(channelId: Int) {
        val st = uiState ?: return
        val snap = bufferForChannel(channelId).snapshot()
        uiState = controller.selectTerminalTab(st, channelId, snap)
    }

    private fun closeTerminalTabAsync(channelId: Int) {
        val st = uiState ?: return
        terminalBuffers.remove(channelId)
        val next = controller.removeTerminalTab(st, channelId)
        val nextSnap = next.ptyChannelId?.let { bufferForChannel(it).snapshot() } ?: emptyTerminalBuffer.snapshot()
        uiState = controller.updateTerminalSnapshot(next, nextSnap)
        termuxRpcExecutor.execute {
            runCatching { coreClient.ptyClose(channelId) }
        }
    }

    private fun probeTermuxToolsAsync() {
        val current = uiState ?: return
        val lspBins = current.languages.mapNotNull { it.lspCommand }.distinct()
        val extraBins = listOf("rustc", "cargo", "clang", "gcc", "python3", "node", "npm", "git", "go", "java")
        val bins = (lspBins + extraBins).distinct()

        termuxRpcExecutor.execute {
            runCatching { coreClient.termuxWhichTools(bins) }
                .onSuccess { list ->
                    val map = list.associate { it.name to it.path }
                    val found = list.filter { it.path != null }
                    val summary = if (found.isEmpty()) {
                        "Termux Tools: ninguna herramienta detectada en PATH"
                    } else {
                        "Termux Tools (${found.size}): " + found.take(8).joinToString(", ") { it.name }
                    }
                    val activeCid = uiState?.ptyChannelId
                    val snap = activeCid?.let { cid ->
                        val buf = bufferForChannel(cid)
                        buf.feedText("\r\n\u001b[36m[ValCode Tool Probe]\u001b[0m $summary\r\n")
                        buf.snapshot()
                    }
                    runOnUiThread {
                        uiState?.let { cur ->
                            var updated = controller.updateDetectedTools(
                                controller.setStatusMessage(cur, summary),
                                map,
                            )
                            if (snap != null) {
                                updated = controller.updateTerminalSnapshot(updated, snap)
                            }
                            uiState = updated
                        }
                    }
                }
                .onFailure { err ->
                    runOnUiThread {
                        uiState?.let { cur ->
                            uiState = controller.setStatusMessage(cur, "Error probando herramientas: ${err.message}")
                        }
                    }
                }
        }
    }

    private fun openTermuxHomeAsync() {
        val st = uiState ?: return
        if (!st.agentStatus.connected || st.agentStatus.home.isBlank()) {
            connectTermuxAsync()
            return
        }
        val home = st.agentStatus.home
        termuxRpcExecutor.execute {
            val tree = controller.buildFileTree(home, setOf(home), useTermux = true)
            runOnUiThread {
                uiState?.let { cur ->
                    uiState = controller.openTermuxWorkspace(cur, preloadedTree = tree)
                    refreshGitStatusAsync()
                }
            }
        }
    }

    private fun openFilePossiblyRemote(path: String) {
        val st = uiState ?: return
        val useTermux = st.isTermuxWorkspace || path.startsWith("/data/data/com.termux/")
        if (!useTermux) {
            val next = controller.openFile(st, path)
            uiState = next
            refreshGitMarkersAsync()
            next.activeTab()?.docId?.let { syncDocLspSoon(it) }
            return
        }
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.termuxOpenFile(path) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess {
                    val next = controller.openFile(cur, path)
                    uiState = next
                    refreshGitMarkersAsync()
                    next.activeTab()?.docId?.let { syncDocLspSoon(it) }
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, "Error abriendo en Termux: ${err.message}")
                }
            }
        }
    }

    private fun toggleDirPossiblyRemote(dirPath: String) {
        val st = uiState ?: return
        if (!st.isTermuxWorkspace) {
            uiState = controller.toggleDirectory(st, dirPath)
            return
        }
        val nextExpanded = st.expandedDirs.toMutableSet()
        if (!nextExpanded.add(dirPath)) nextExpanded.remove(dirPath)
        termuxRpcExecutor.execute {
            val tree = controller.buildFileTree(st.workspaceRoot, nextExpanded, useTermux = true)
            runOnUiThread {
                uiState?.let { cur ->
                    uiState = cur.copy(expandedDirs = nextExpanded, fileTree = tree)
                }
            }
        }
    }

    private fun sendPtyBytesAsync(bytes: ByteArray) {
        val cid = uiState?.ptyChannelId ?: return
        termuxRpcExecutor.execute {
            runCatching { coreClient.ptyWrite(cid, bytes) }
            if (isActivityStarted) scheduleNextPtyPoll(16L)
        }
    }

    private fun sendPtyInterruptAsync() {
        val cid = uiState?.ptyChannelId ?: return
        termuxRpcExecutor.execute {
            runCatching { coreClient.ptySignal(cid, 2) } // SIGINT
            if (isActivityStarted) scheduleNextPtyPoll(16L)
        }
    }

    private fun resizePtyAsync(cols: Int, rows: Int) {
        if (cols == lastPtyCols && rows == lastPtyRows) return
        lastPtyCols = cols
        lastPtyRows = rows
        terminalBuffers.values.forEach { it.resize(cols, rows) }
        val tabs = uiState?.terminalTabs.orEmpty()
        if (tabs.isEmpty()) return
        termuxRpcExecutor.execute {
            tabs.filter { it.exitCode == null }.forEach { tab ->
                runCatching { coreClient.ptyResize(tab.channelId, cols, rows) }
            }
        }
    }

    private fun scheduleNextPtyPoll(delayMs: Long) {
        if (!isActivityStarted) return
        ptyPollTask?.cancel(false)
        ptyPollTask = ptyPollerExecutor.schedule({
            if (!isActivityStarted) return@schedule
            val st = uiState ?: return@schedule
            val tabs = st.terminalTabs
            if (tabs.isEmpty()) return@schedule

            var receivedAny = false
            val activeCid = st.ptyChannelId
            var updatedActiveSnap: dev.valcode.ide.termux.TerminalSnapshot? = null
            val newlyClosed = mutableListOf<Pair<Int, Int>>()

            for (tab in tabs) {
                if (tab.exitCode != null) continue
                val chunk = runCatching { coreClient.ptyPollOutput(tab.channelId) }.getOrNull() ?: continue
                if (chunk.bytes.isNotEmpty()) {
                    receivedAny = true
                    val buf = bufferForChannel(tab.channelId)
                    buf.feedBytes(chunk.bytes)
                    if (tab.channelId == activeCid) {
                        updatedActiveSnap = buf.snapshot()
                    }
                }
                if (chunk.closed) {
                    newlyClosed.add(tab.channelId to (chunk.exitCode ?: -1))
                }
            }

            if (updatedActiveSnap != null || newlyClosed.isNotEmpty()) {
                runOnUiThread {
                    uiState?.let { cur ->
                        var next = cur
                        if (updatedActiveSnap != null && next.ptyChannelId == activeCid) {
                            next = controller.updateTerminalSnapshot(next, updatedActiveSnap)
                        }
                        for ((cid, code) in newlyClosed) {
                            next = controller.markTerminalTabExited(next, cid, code)
                        }
                        uiState = next
                    }
                }
            }

            val stillRunning = uiState?.terminalTabs?.any { it.exitCode == null } == true
            if (stillRunning && isActivityStarted) {
                scheduleNextPtyPoll(if (receivedAny) 33L else 120L)
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun cancelPtyPoll() {
        ptyPollTask?.cancel(false)
        ptyPollTask = null
    }

    private fun bufferForChannel(channelId: Int): AnsiTerminalBuffer =
        terminalBuffers.getOrPut(channelId) { AnsiTerminalBuffer(lastPtyCols, lastPtyRows) }

    private fun selectDocumentLanguageAsync(langId: String) {
        val st = uiState ?: return
        val updated = controller.setActiveDocumentLanguage(st, langId)
        uiState = updated
        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        updated.activeTab()?.docId?.let { syncDocLspSoon(it) }
    }

    private fun installLanguageToolInTerminal(installCmd: String) {
        val st = uiState ?: return
        if (!st.agentStatus.connected) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("ValCode Install", installCmd))
            uiState = controller.selectPanelTab(
                controller.setStatusMessage(st, "Comando copiado; conecta Termux y ejecútalo"),
                BottomPanelTab.TERMINAL,
            )
            return
        }
        val opened = controller.selectPanelTab(st, BottomPanelTab.TERMINAL)
        uiState = opened
        val cid = opened.ptyChannelId
        if (cid != null) {
            sendPtyBytesAsync("$installCmd\r".toByteArray(Charsets.UTF_8))
        } else {
            spawnNewTerminalTabAsync()
        }
    }

    private fun runGlobalSearchAsync() {
        val st = uiState ?: return
        val query = st.searchQuery.trim()
        if (query.isEmpty()) {
            uiState = controller.updateSearchState(st, results = emptyList())
            return
        }
        uiState = controller.updateSearchState(st, searching = true)
        termuxRpcExecutor.execute {
            val res = runCatching {
                coreClient.workspaceSearch(
                    root = st.workspaceRoot,
                    query = query,
                    caseSensitive = st.searchCaseSensitive,
                    maxResults = 150,
                    useTermux = st.isTermuxWorkspace,
                )
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { list ->
                    uiState = controller.updateSearchState(cur, searching = false, results = list)
                }.onFailure { err ->
                    uiState = controller.updateSearchState(cur, searching = false)
                        .copy(statusMessage = "Error buscando: ${err.message}")
                }
            }
        }
    }

    private fun jumpToLocationAsync(path: String, line0Based: Int, colUtf16: Int) {
        val st = uiState ?: return
        val isRemote = st.isTermuxWorkspace || path.startsWith("/data/data/com.termux/")
        val alreadyOpen = st.activeTab()?.path == path
        if (!isRemote || alreadyOpen) {
            val next = controller.jumpToFileLocation(st, path, line0Based, colUtf16)
            uiState = next
            activeSurfaces[next.focusedPaneId]?.scrollToLine(line0Based)
            return
        }
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.termuxOpenFile(path) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess {
                    val next = controller.jumpToFileLocation(cur, path, line0Based, colUtf16)
                    uiState = next
                    activeSurfaces[next.focusedPaneId]?.scrollToLine(line0Based)
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, "Error abriendo ubicación: ${err.message}")
                }
            }
        }
    }

    private fun refreshGitStatusAsync() {
        val ws = uiState?.workspaceRoot ?: return
        val docId = uiState?.activeTab()?.docId
        termuxRpcExecutor.execute {
            val git = coreClient.gitStatus(ws)
            if (docId != null) {
                runCatching { coreClient.gitRefreshFileMarkers(docId, ws) }
            }
            runOnUiThread {
                uiState?.let { cur ->
                    uiState = controller.updateGitStatus(cur, git, busy = false)
                }
                activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
            }
        }
    }

    private fun refreshGitMarkersAsync() {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        val ws = st.workspaceRoot
        termuxRpcExecutor.execute {
            runCatching { coreClient.gitRefreshFileMarkers(docId, ws) }
            runOnUiThread { activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() } }
        }
    }

    private fun runGitActionAsync(action: (String) -> Unit) {
        val st = uiState ?: return
        val ws = st.workspaceRoot
        uiState = controller.setGitBusy(st, true)
        termuxRpcExecutor.execute {
            val res = runCatching { action(ws) }
            val updated = coreClient.gitStatus(ws)
            st.activeTab()?.docId?.let { runCatching { coreClient.gitRefreshFileMarkers(it, ws) } }
            runOnUiThread {
                uiState?.let { cur ->
                    var next = controller.updateGitStatus(cur, updated, busy = false)
                    res.onFailure { err ->
                        next = controller.setStatusMessage(next, "Git: ${err.message}")
                    }
                    uiState = next
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                }
            }
        }
    }

    private fun commitGitAsync() {
        val st = uiState ?: return
        val msg = st.gitCommitMessage.trim()
        if (msg.isEmpty()) {
            uiState = controller.setStatusMessage(st, "Escribe un mensaje para el commit")
            return
        }
        val ws = st.workspaceRoot
        uiState = controller.setGitBusy(st, true)
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.gitCommit(ws, msg) }
            val updated = coreClient.gitStatus(ws)
            st.activeTab()?.docId?.let { runCatching { coreClient.gitRefreshFileMarkers(it, ws) } }
            runOnUiThread {
                uiState?.let { cur ->
                    var next = controller.updateGitStatus(cur, updated, busy = false)
                    res.onSuccess { summary ->
                        next = controller.updateGitCommitMessage(next, "").copy(statusMessage = summary)
                    }.onFailure { err ->
                        next = controller.setStatusMessage(next, "Git commit: ${err.message}")
                    }
                    uiState = next
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                }
            }
        }
    }

    private fun scheduleDebouncedLspSync(docId: Long) {
        lspSyncDebounceTask?.cancel(false)
        lspSyncDebounceTask = ptyPollerExecutor.schedule({
            if (isActivityStarted) {
                syncDocLspSoon(docId)
            }
        }, 350L, TimeUnit.MILLISECONDS)
    }

    private fun syncDocLspSoon(docId: Long) {
        val st = uiState ?: return
        if (!st.agentStatus.connected) return
        val ws = st.workspaceRoot
        termuxRpcExecutor.execute {
            val ok = runCatching { coreClient.lspSyncDocument(docId, ws) }.getOrDefault(false)
            if (ok) {
                refreshLspDiagnosticsOnWorker()
            }
        }
    }

    private fun refreshLspDiagnosticsOnWorker() {
        val diags = runCatching { coreClient.lspGetDiagnostics() }.getOrDefault(emptyList())
        val srvs = runCatching { coreClient.lspActiveServers() }.getOrDefault(emptyList())
        runOnUiThread {
            uiState?.let { cur ->
                uiState = controller.updateLspState(cur, diags, srvs)
            }
            activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        }
    }

    private fun triggerLspCompletionAsync() {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        val line0 = (st.cursorLine - 1).coerceAtLeast(0)
        val col0 = (st.cursorCol - 1).coerceAtLeast(0)
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.lspCompletion(docId, line0, col0) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { items ->
                    uiState = controller.setOverlay(cur, WorkbenchOverlay.CompletionPopup(items))
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message)
                }
            }
        }
    }

    private fun insertCompletionText(insertText: String) {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        coreClient.applyAction(docId, CoreEditorAction.InsertText(insertText, System.currentTimeMillis()))
        val meta = coreClient.getDocumentMeta(docId)
        uiState = st.copy(
            primaryPane = st.primaryPane.copy(tabs = st.primaryPane.tabs.map { if (it.docId == docId) it.copy(isDirty = meta.isDirty, version = it.version + 1) else it }),
            mutationTick = st.mutationTick + 1,
        )
        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        syncDocLspSoon(docId)
    }

    private fun triggerLspHoverAsync() {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        val line0 = (st.cursorLine - 1).coerceAtLeast(0)
        val col0 = (st.cursorCol - 1).coerceAtLeast(0)
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.lspHover(docId, line0, col0) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { hover ->
                    uiState = if (hover != null) {
                        controller.setOverlay(cur, WorkbenchOverlay.HoverCard(hover.markdown))
                    } else {
                        controller.setStatusMessage(cur, "Sin información Hover en el cursor")
                    }
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message)
                }
            }
        }
    }

    private fun triggerLspGotoDefinitionAsync() {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        val line0 = (st.cursorLine - 1).coerceAtLeast(0)
        val col0 = (st.cursorCol - 1).coerceAtLeast(0)
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.lspGotoDefinition(docId, line0, col0) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { loc ->
                    if (loc != null) {
                        jumpToLocationAsync(loc.path, loc.line, loc.colUtf16)
                    } else {
                        uiState = controller.setStatusMessage(cur, "Definición no encontrada")
                    }
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message)
                }
            }
        }
    }

    private fun triggerLspFormatAsync() {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.lspFormatDocument(docId) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { count ->
                    uiState = controller.setStatusMessage(cur.copy(mutationTick = cur.mutationTick + 1), "Formateado ($count cambios LSP)")
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                    syncDocLspSoon(docId)
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message)
                }
            }
        }
    }

    private fun dispatchCommand(cmd: KeyCommand) {
        val current = uiState ?: return
        when (cmd) {
            KeyCommand.TRIGGER_COMPLETION -> {
                triggerLspCompletionAsync()
                return
            }
            KeyCommand.GOTO_DEFINITION -> {
                triggerLspGotoDefinitionAsync()
                return
            }
            KeyCommand.SHOW_HOVER -> {
                triggerLspHoverAsync()
                return
            }
            KeyCommand.FORMAT_DOCUMENT -> {
                triggerLspFormatAsync()
                return
            }
            else -> Unit
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val next = controller.executeKeyCommand(
            state = current,
            cmd = cmd,
            clipboardTextProvider = {
                cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            },
            clipboardWriter = { text ->
                cm?.setPrimaryClip(ClipData.newPlainText("ValCode", text))
            },
        )
        uiState = next
        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        if (cmd == KeyCommand.SAVE) {
            refreshGitStatusAsync()
            next.activeTab()?.docId?.let { syncDocLspSoon(it) }
        }
    }

    private fun runMarketplaceSearchAsync(query: String, category: String?) {
        val current = uiState ?: return
        uiState = controller.updateMarketplaceState(
            state = current,
            query = query,
            category = category,
            loading = true,
        )
        marketplaceExecutor.execute {
            val res = runCatching {
                OpenVsxClient.search(query = query, category = category, size = 25)
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { items ->
                    uiState = controller.updateMarketplaceState(
                        state = cur,
                        loading = false,
                        results = items,
                    ).copy(statusMessage = "${items.size} extensiones en Open VSX")
                }.onFailure { err ->
                    uiState = controller.updateMarketplaceState(
                        state = cur,
                        loading = false,
                    ).copy(statusMessage = "Error buscando en Open VSX: ${err.message}")
                }
            }
        }
    }

    private fun installMarketplaceExtensionAsync(ext: MarketplaceExtension) {
        val current = uiState ?: return
        if (current.installingExtensionId != null) return
        uiState = controller.setStatusMessage(
            controller.setInstallingExtension(current, ext.id),
            "Descargando ${ext.displayName} v${ext.version}...",
        )
        marketplaceExecutor.execute {
            extensionStorageDir.mkdirs()
            val safeSlug = "${ext.namespace}.${ext.name}".replace(Regex("[^A-Za-z0-9._-]"), "_")
            val tempVsix = File(cacheDir, "vsix_${safeSlug}_${System.currentTimeMillis()}.vsix")
            val result = try {
                OpenVsxClient.downloadVsix(ext.downloadUrl, tempVsix)
                val summary = coreClient.importVsixFile(tempVsix.absolutePath, extensionStorageDir.absolutePath)
                val installed = coreClient.loadInstalledExtensions(extensionStorageDir.absolutePath)
                val themes = coreClient.listThemes()
                Result.success(Triple(summary, installed, themes))
            } catch (err: Throwable) {
                Result.failure(err)
            } finally {
                tempVsix.delete()
            }

            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                val cleared = controller.setInstallingExtension(cur, null)
                result.onSuccess { (summary, installed, themes) ->
                    var next = controller.updateInstalledExtensions(cleared, installed)
                        .copy(themesList = themes)
                    summary.importedThemes.firstOrNull()?.let { themeName ->
                        runCatching { controller.setThemeByName(next, themeName) }.getOrNull()?.let { applied ->
                            next = applied
                        }
                    }
                    val statusMsg = if (
                        summary.importedThemes.isEmpty() &&
                        summary.importedGrammars.isEmpty() &&
                        summary.ignoredScriptsCount > 0
                    ) {
                        "Instalada '${summary.extensionName}' (${summary.ignoredScriptsCount} scripts JS omitidos — usa LSP en Termux)"
                    } else {
                        val baseMsg = "Instalada '${summary.extensionName}': ${summary.importedThemes.size} temas, ${summary.importedGrammars.size} gramáticas"
                        if (summary.ignoredScriptsCount > 0) {
                            "$baseMsg (${summary.ignoredScriptsCount} scripts JS omitidos)"
                        } else {
                            baseMsg
                        }
                    }
                    uiState = controller.setStatusMessage(next, statusMsg)
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(
                        cleared,
                        "Error instalando ${ext.displayName}: ${err.message}",
                    )
                }
            }
        }
    }

    private fun uninstallExtensionAsync(slug: String) {
        marketplaceExecutor.execute {
            val res = runCatching {
                val remaining = coreClient.uninstallExtension(extensionStorageDir.absolutePath, slug)
                val themes = coreClient.listThemes()
                remaining to themes
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { (remaining, themes) ->
                    var next = controller.updateInstalledExtensions(cur, remaining)
                        .copy(themesList = themes)
                    if (!themes.contains(next.settings.colorTheme)) {
                        runCatching { controller.setThemeByName(next, "Dark Modern") }.getOrNull()?.let { fallback ->
                            next = fallback
                        }
                    }
                    uiState = controller.setStatusMessage(next, "Extensión desinstalada: $slug")
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, "Error desinstalando: ${err.message}")
                }
            }
        }
    }

    private fun handleOpenSdcard() {
        val current = uiState ?: return
        if (hasAllFilesPermission()) {
            uiState = controller.openWorkspaceRoot(current, Environment.getExternalStorageDirectory().absolutePath)
            refreshGitStatusAsync()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingSdcardSwitch = true
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            startActivity(intent)
        }
    }

    private fun hasAllFilesPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else true
    }
}
