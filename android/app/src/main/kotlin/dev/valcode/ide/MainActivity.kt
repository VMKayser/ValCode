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
import dev.valcode.ide.ui.workbench.BottomPanelTab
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

    private val termuxRpcExecutor = Executors.newSingleThreadExecutor()
    private val ptyPollerExecutor = Executors.newSingleThreadScheduledExecutor()
    private val terminalBuffer = AnsiTerminalBuffer()

    @Volatile
    private var ptyPollTask: ScheduledFuture<*>? = null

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
            val importedDir = File(filesDir, "imported_vsix").absolutePath
            uiState = controller.importVsix(current, tempVsix.absolutePath, importedDir)
        }.onFailure { err ->
            uiState = controller.setStatusMessage(current, "Error leyendo .vsix: ${err.message}")
        }
        tempVsix.delete()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        coreClient = NativeValCodeCoreClient()
        controller = WorkbenchController(coreClient)

        val starterWorkspace = SampleWorkspaceSeeder.ensureDemoWorkspace(this)
        val globalSettings = File(filesDir, "settings.json").absolutePath
        val initialEnv = TermuxBridgeManager.inspectEnvironment(this)
        uiState = controller.updateTermuxEnv(
            controller.initialState(starterWorkspace, globalSettings),
            initialEnv,
        )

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
                    onSelectActivity = { sec -> uiState = controller.selectActivity(state, sec) },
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
                        uiState = controller.createWorkspaceEntry(state, parent, name, isDir)
                    },
                    onOpenSdcard = { handleOpenSdcard() },
                    onSelectTab = { paneId, docId -> uiState = controller.selectTab(state, paneId, docId) },
                    onCloseTab = { paneId, docId -> uiState = controller.closeTab(state, paneId, docId) },
                    onToggleSplit = { uiState = controller.toggleSplitEditor(state) },
                    onFocusPane = { paneId -> uiState = controller.focusPane(state, paneId) },
                    onKeyCommand = { cmd -> dispatchCommand(cmd) },
                    onChordHint = { hint -> uiState?.let { uiState = controller.setStatusMessage(it, hint) } },
                    onViewportUpdated = { docId, ver, ln, col, sym ->
                        uiState?.let { uiState = controller.onViewportUpdated(it, docId, ver, ln, col, sym) }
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
                    onRespawnPty = { respawnPtyAsync() },
                    onClearTerminal = {
                        terminalBuffer.clear()
                        uiState?.let { st -> uiState = controller.updateTerminalSnapshot(st, terminalBuffer.snapshot()) }
                    },
                    onSendPtyBytes = { bytes -> sendPtyBytesAsync(bytes) },
                    onSendPtyInterrupt = { sendPtyInterruptAsync() },
                    onResizePty = { cols, rows -> resizePtyAsync(cols, rows) },
                    onTerminalFocusChanged = { focused -> isTerminalFocused = focused },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        val st = uiState
        if (st != null && st.agentStatus.connected && st.ptyChannelId != null && st.ptyExitCode == null) {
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
            }
        }
    }

    override fun onStop() {
        // Rule R-05: pause cursor blink, PTY polling & timers cleanly when backgrounded
        isActivityStarted = false
        cancelPtyPoll()
        activeSurfaces.values.forEach { it.pauseTimers() }
        super.onStop()
    }

    override fun onDestroy() {
        cancelPtyPoll()
        termuxRpcExecutor.shutdownNow()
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
                            terminalBuffer.clear()
                            terminalBuffer.resize(cols, rows)
                            uiState = controller.updateTerminalSnapshot(
                                controller.onAgentConnected(st, status, pty.channelId),
                                terminalBuffer.snapshot(),
                            )
                            scheduleNextPtyPoll(25L)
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
        termuxRpcExecutor.execute {
            runCatching { coreClient.termuxDisconnectAgent(shutdownRemote = true) }
            runOnUiThread {
                uiState?.let { st ->
                    uiState = controller.onAgentDisconnected(st, "Agente Termux apagado")
                }
            }
        }
    }

    private fun respawnPtyAsync() {
        val st = uiState ?: return
        if (!st.agentStatus.connected) return
        val oldCid = st.ptyChannelId
        val cwd = st.agentStatus.home.ifBlank { null }
        val cols = lastPtyCols
        val rows = lastPtyRows
        termuxRpcExecutor.execute {
            if (oldCid != null) {
                runCatching { coreClient.ptyClose(oldCid) }
            }
            runCatching { coreClient.ptySpawnShell(cwd, cols, rows) }
                .onSuccess { session ->
                    terminalBuffer.clear()
                    terminalBuffer.resize(cols, rows)
                    runOnUiThread {
                        uiState?.let { cur ->
                            uiState = controller.updateTerminalSnapshot(
                                controller.setPtySession(cur, session.channelId, null),
                                terminalBuffer.snapshot(),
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

    private fun probeTermuxToolsAsync() {
        val bins = listOf(
            "rustc", "cargo", "clang", "gcc", "python3", "node",
            "git", "go", "java", "rust-analyzer", "pyright-langserver", "clangd",
        )
        termuxRpcExecutor.execute {
            runCatching { coreClient.termuxWhichTools(bins) }
                .onSuccess { list ->
                    val found = list.filter { it.path != null }
                    val summary = if (found.isEmpty()) {
                        "Termux Tools: ninguna herramienta detectada en PATH"
                    } else {
                        "Termux Tools: " + found.joinToString(", ") { it.name }
                    }
                    terminalBuffer.feedText("\r\n\u001b[36m[ValCode Tool Probe]\u001b[0m $summary\r\n")
                    val snap = terminalBuffer.snapshot()
                    runOnUiThread {
                        uiState?.let { cur ->
                            uiState = controller.updateTerminalSnapshot(
                                controller.setStatusMessage(cur, summary),
                                snap,
                            )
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
                }
            }
        }
    }

    private fun openFilePossiblyRemote(path: String) {
        val st = uiState ?: return
        val useTermux = st.isTermuxWorkspace || path.startsWith("/data/data/com.termux/")
        if (!useTermux) {
            uiState = controller.openFile(st, path)
            return
        }
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.termuxOpenFile(path) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess {
                    uiState = controller.openFile(cur, path)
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
        terminalBuffer.resize(cols, rows)
        val cid = uiState?.ptyChannelId ?: return
        termuxRpcExecutor.execute {
            runCatching { coreClient.ptyResize(cid, cols, rows) }
        }
    }

    private fun scheduleNextPtyPoll(delayMs: Long) {
        if (!isActivityStarted) return
        ptyPollTask?.cancel(false)
        ptyPollTask = ptyPollerExecutor.schedule({
            if (!isActivityStarted) return@schedule
            val cid = uiState?.ptyChannelId ?: return@schedule
            val chunk = runCatching { coreClient.ptyPollOutput(cid) }.getOrNull() ?: return@schedule
            if (chunk.bytes.isNotEmpty()) {
                terminalBuffer.feedBytes(chunk.bytes)
                val snap = terminalBuffer.snapshot()
                runOnUiThread {
                    uiState?.let { cur ->
                        uiState = controller.updateTerminalSnapshot(cur, snap)
                    }
                }
            }
            if (chunk.closed) {
                runOnUiThread {
                    uiState?.let { cur ->
                        uiState = controller.setPtySession(cur, cid, chunk.exitCode ?: -1)
                    }
                }
                return@schedule
            }
            val nextDelay = if (chunk.bytes.isNotEmpty()) 33L else 120L
            scheduleNextPtyPoll(nextDelay)
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun cancelPtyPoll() {
        ptyPollTask?.cancel(false)
        ptyPollTask = null
    }

    private fun dispatchCommand(cmd: KeyCommand) {
        val current = uiState ?: return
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
    }

    private fun handleOpenSdcard() {
        val current = uiState ?: return
        if (hasAllFilesPermission()) {
            uiState = controller.openWorkspaceRoot(current, Environment.getExternalStorageDirectory().absolutePath)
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
