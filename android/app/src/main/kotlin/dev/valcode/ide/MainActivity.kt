package dev.valcode.ide

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.net.http.HttpResponseCache
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.IntentCompat
import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionErrand
import dev.valcode.ide.bridge.CoreExtensionFocus
import dev.valcode.ide.bridge.CoreExtensionPlace
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreAgentReconnect
import dev.valcode.ide.bridge.CoreAgentStatus
import dev.valcode.ide.bridge.CoreDapAction
import dev.valcode.ide.bridge.CoreDocumentMeta
import dev.valcode.ide.bridge.CoreReference
import dev.valcode.ide.bridge.CoreRefreshOutcome
import dev.valcode.ide.bridge.CorePtySession
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.bridge.CoreSettingsProblem
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.bridge.NativeValCodeCoreClient
import dev.valcode.ide.bridge.reason
import dev.valcode.ide.code.CodeHelp
import dev.valcode.ide.code.LateAnswers
import dev.valcode.ide.extensions.ExtensionRuntime
import dev.valcode.ide.extensions.shownWebviews
import dev.valcode.ide.git.SourceControl
import dev.valcode.ide.l10n.L10n
import dev.valcode.ide.l10n.t
import dev.valcode.ide.marketplace.ExtensionPages
import dev.valcode.ide.marketplace.OpenVsxClient
import dev.valcode.ide.session.PendingTermuxSession
import dev.valcode.ide.session.SessionManager
import dev.valcode.ide.session.isTermuxPath
import dev.valcode.ide.termux.AgentLaunchOutcome
import dev.valcode.ide.termux.AgentPulse
import dev.valcode.ide.termux.TermuxBridgeManager
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.EditorScrollMemory
import dev.valcode.ide.ui.editor.EditorSurfaceView
import dev.valcode.ide.ui.editor.ExactTextInput
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.KeyMatchResult
import dev.valcode.ide.ui.editor.KeybindingEngine
import dev.valcode.ide.ui.editor.toStroke
import dev.valcode.ide.ui.editor.buildMoveCursorAction
import dev.valcode.ide.ui.icons.ProvideFileIcons
import dev.valcode.ide.ui.icons.SvgIconCache
import dev.valcode.ide.ui.terminal.TerminalActions
import dev.valcode.ide.ui.terminal.TerminalMirror
import dev.valcode.ide.ui.terminal.TerminalSnapshot
import dev.valcode.ide.ui.workbench.ActivitySection
import dev.valcode.ide.ui.workbench.BottomPanelTab
import dev.valcode.ide.ui.workbench.ComparisonActions
import dev.valcode.ide.ui.workbench.ExplorerActions
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.FileTreeNode
import dev.valcode.ide.ui.workbench.ExtensionActions
import dev.valcode.ide.ui.workbench.ExtensionItem
import dev.valcode.ide.ui.workbench.ExtensionPageState
import dev.valcode.ide.ui.workbench.ExtensionQuery
import dev.valcode.ide.ui.workbench.ExtensionsState
import dev.valcode.ide.ui.workbench.FocusTarget
import dev.valcode.ide.ui.workbench.MarkdownPreviewActions
import dev.valcode.ide.ui.workbench.OpenTab
import dev.valcode.ide.ui.workbench.SourceControlActions
import dev.valcode.ide.ui.workbench.TerminalTabState
import dev.valcode.ide.ui.workbench.WebviewViews
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchLayout
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchShell
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import dev.valcode.ide.ui.workbench.isUseful
import dev.valcode.ide.ui.workbench.lineOfAnchor
import dev.valcode.ide.ui.workbench.supportNote
import dev.valcode.ide.workspace.SampleWorkspaceSeeder
import dev.valcode.ide.workspace.documentRealPath
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import androidx.lifecycle.lifecycleScope
import dev.valcode.ide.extensions.visibleViews
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private companion object {
        private const val TAG = "ValCode"
        private const val TERMINAL_FRAME_MS = 16L
        private const val TERMINAL_FLOOD_FRAME_MS = 100L
        private const val TERMINAL_FLOOD_LINES = 100
        private const val AGENT_PING_MS = 2_000
        private const val DIAGNOSTICS_WAIT_MS = 60_000
        private const val DIAGNOSTICS_PAUSE_MS = 100L
        private const val EDITOR_REST_MS = 250L
        private const val DISK_REFRESH_QUIET_MS = 600L
        private const val DISK_REFRESH_GAP_MS = 5_000L
        /** Ctrl+C, Ctrl+D y Enter: lo que lanza o termina un comando. */
        private val COMMAND_BYTES = setOf<Byte>(3, 4, 13)
        private const val LOCAL_WAIT_MS = 600_000L
        private val AGENT_RESUME_BACKOFF_MS = longArrayOf(0L, 250L, 750L, 1_500L)
        private const val EXTENSION_WATCH_MS = 120L
        private const val SESSION_SAVE_INTERVAL_MS = 2_000L

        /** Cuánto puede esperar onStop a que la sesión llegue al disco. */
        private const val SESSION_FLUSH_TIMEOUT_MS = 1_000L
        private const val MAX_EXTERNAL_FILE_BYTES = 16L * 1024 * 1024
    }

    private lateinit var coreClient: NativeValCodeCoreClient
    private lateinit var controller: WorkbenchController
    private var uiState by mutableStateOf<WorkbenchUiState?>(null)
    private val activeSurfaces = mutableMapOf<Int, EditorSurfaceView>()

    /** Se pidió el foco para un editor que aún no se ha dibujado. */
    private var editorWantsFocus = false

    /** El idioma en que se leyeron los textos de las extensiones y de los complementos WASM. */
    private var extensionsLanguage = ""
    private val globalKeybindings = KeybindingEngine().apply { askExtensions = { extensionRuntime.press(it, CoreExtensionFocus.ELSEWHERE) } }

    /** Carpeta que se abrirá en cuanto el usuario conceda acceso a los archivos. */
    private var pendingStorageRoot: String? = null
    private val extensionStorageDir: File by lazy { File(filesDir, "imported_vsix") }
    private val wasmPluginsDir: File by lazy { File(filesDir, "wasm_plugins") }

    private val termuxRpcExecutor = Executors.newSingleThreadExecutor()
    private val marketplaceExecutor = Executors.newSingleThreadExecutor()

    /** Lo de Git que pasa por la red: puede tardar minutos. */
    private val gitExecutor = Executors.newSingleThreadExecutor()
    private var extensionSearch: Job? = null

    /** Contar referencias por todo el proyecto no puede hacer esperar a las sugerencias. */
    private val lensExecutor = Executors.newSingleThreadExecutor()
    private val occurrencesExecutor = Executors.newSingleThreadExecutor()

    /** Lo que va dentro del código: pistas y colores. */
    private val hintsExecutor = Executors.newSingleThreadExecutor()
    private val semanticExecutor = Executors.newSingleThreadExecutor()

    /** Arrancar las extensiones, y contestarles. */
    private val extensionStarter = Executors.newSingleThreadExecutor()
    private val extensionWorker = Executors.newSingleThreadExecutor()
    private val extensionCommands = Executors.newCachedThreadPool()

    /** Lo que enseñan las extensiones y no es un archivo, por el nombre que le dan. */
    private val extensionDocs = HashMap<String, Long>()
    private val ptyPollerExecutor = Executors.newSingleThreadScheduledExecutor()

    /** Entrada del usuario a la terminal: nunca espera detrás de RPC lentas (árbol, git, LSP). */
    private val ptyInputExecutor = Executors.newSingleThreadExecutor()

    /** Tamaños por mandar a las terminales de Termux; de cada una solo importa el último. */
    private val ptyResizeExecutor = Executors.newSingleThreadExecutor()
    private val pendingResizes = ConcurrentHashMap<Int, Pair<Int, Int>>()
    private val agentPulse = AgentPulse()

    /** Conectar y reconectar con el agente (puede tardar segundos). */
    private val agentLifecycleExecutor = Executors.newSingleThreadExecutor()

    /** Archivos locales y sesión, siempre en orden: guardar primero y anotar la sesión después. */
    private val localFilesExecutor = Executors.newSingleThreadExecutor()
    private lateinit var sessionManager: SessionManager
    private val scrollMemory = EditorScrollMemory()
    private var pendingTermuxSession: PendingTermuxSession? = null

    /** Documentos abiertos desde otra app: no tienen ruta, se guardan por su `content://`. */
    private val externalDocs = ConcurrentHashMap<Long, Uri>()

    /** Se accede desde UI y lector de PTY: tiene que ser concurrente. */
    private val terminalMirrors = ConcurrentHashMap<Int, TerminalMirror>()
    private val localShellOpening = AtomicBoolean(false)

    private val ptyReaderLock = Any()

    @Volatile
    private var ptyReaderThread: Thread? = null
    private var diagnosticsWatcher: Thread? = null

    @Volatile
    private var ptyReaderRunning = false

    /** Cuántas veces se pidió al lector que mire el estado (protegido por [ptyReaderLock]). */
    private var ptyReaderKicks = 0L
    private val pendingTerminalUi = AtomicReference<TerminalUiUpdate?>(null)
    private val agentRecoveryInFlight = AtomicBoolean(false)

    @Volatile
    private var dapPollTask: ScheduledFuture<*>? = null
    private var lastDapStopNavigated: Triple<String, Int, String?>? = null

    @Volatile
    private var lspSyncDebounceTask: ScheduledFuture<*>? = null
    private val lastLspSyncedVersions = mutableMapOf<Long, Long>()

    @Volatile
    private var autoSaveDebounceTask: ScheduledFuture<*>? = null
    private var diskRefreshTask: ScheduledFuture<*>? = null
    private var lastDiskRefreshMs = 0L
    /** Se envió una orden a la terminal desde la última vez que se miró el disco. */
    private var commandSinceDiskRefresh = false

    @Volatile
    private var isActivityStarted = false

    private var isTerminalFocused by mutableStateOf(false)
    private var enterPressedInOverlay = false
    private var lastPtyCols = 100
    private var lastPtyRows = 28

    private val termuxPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val env = TermuxBridgeManager.inspectEnvironment(this)
        uiState?.let { st ->
            val msg = if (granted) {
                t("Permiso Termux RUN_COMMAND concedido")
            } else {
                t("Permiso Termux RUN_COMMAND denegado")
            }
            uiState = controller.updateTermuxEnv(st, env).copy(statusMessage = msg)
        }
    }

    /** Solo Android 9 y 10; desde Android 11 el acceso se concede en Ajustes. */
    private val legacyStorageLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            openPendingStorageRoot()
        } else {
            pendingStorageRoot = null
            showStatus(t("Sin permiso de almacenamiento no se pueden abrir carpetas del equipo"))
        }
    }

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? -> if (uri != null) openPickedFolder(uri) }

    private val vsixPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        installVsix(id = null, name = resolveDocumentDisplayName(uri, fallback = "extension.vsix")) { dest ->
            val input = contentResolver.openInputStream(uri) ?: throw IOException(t("no se pudo abrir el archivo"))
            input.use { from -> dest.outputStream().use { from.copyTo(it) } }
        }
    }

    private val wasmPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val current = uiState ?: return@registerForActivityResult
        val displayName = resolveDocumentDisplayName(uri)
        val ext = if (displayName.endsWith(".wat", ignoreCase = true)) "wat" else "wasm"
        val cleanStem = displayName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifEmpty { "plugin" }
        val tempFile = File(cacheDir, "${cleanStem}_${System.currentTimeMillis()}.$ext")
        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { out -> input.copyTo(out) }
            }
            wasmPluginsDir.mkdirs()
            val installed = coreClient.installWasmPlugin(tempFile.absolutePath, wasmPluginsDir.absolutePath)
            val allPlugins = coreClient.loadWasmPlugins(wasmPluginsDir.absolutePath)
            uiState = controller.updateWasmPlugins(
                controller.setStatusMessage(current, t("Plugin WASM instalado: {0}", installed.name)),
                allPlugins,
            )
        }.onFailure { err ->
            uiState = controller.setStatusMessage(current, t("Plugin WASM rechazado: {0}", err.reason))
        }
        tempFile.delete()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        coreClient = NativeValCodeCoreClient()
        controller = WorkbenchController(coreClient) { resources.configuration.locales[0].toLanguageTag() }
        val globalSettings = File(filesDir, "settings.json").absolutePath
        coreClient.setSystemDark(isSystemDark(resources.configuration))
        // Las extensiones traen textos en varios idiomas. El resto de los ajustes se lee después: puede nombrar un tema suyo.
        controller.useDisplayLanguage(coreClient.loadSettings(globalSettings, workspaceRoot = null, inTermux = false).displayLanguage)

        // Iconos y capturas de extensiones: no se vuelven a bajar mientras el servidor diga que valen.
        runCatching { HttpResponseCache.install(File(cacheDir, "http"), 24L * 1024 * 1024) }
        extensionStorageDir.mkdirs()
        wasmPluginsDir.mkdirs()
        val restoredExtensions = loadInstalledExtensions()
        val restoredThemes = runCatching { coreClient.listThemes() }.getOrNull()
        val restoredPlugins = loadWasmPlugins()
        extensionsLanguage = L10n.language

        sessionManager = SessionManager(coreClient, File(noBackupFilesDir, "session"))
        val savedSession = sessionManager.load()
        val savedLocalRoot = savedSession?.workspaceRoot?.takeIf { root ->
            !savedSession.isTermuxWorkspace && File(root).isDirectory && File(root).canRead()
        }
        SampleWorkspaceSeeder.removeOldSettings(this)
        val starterWorkspace = savedLocalRoot ?: SampleWorkspaceSeeder.ensureDemoWorkspace(this)
        val initialEnv = TermuxBridgeManager.inspectEnvironment(this)
        val baseInitial = controller.updateTermuxEnv(
            controller.initialState(
                starterWorkspace,
                globalSettings,
                expandedDirs = if (savedLocalRoot != null) savedSession.expandedDirs.toSet() else emptySet(),
                openStarterFile = savedSession == null,
            ),
            initialEnv,
        )
        val withExtensions = controller.updateInstalledExtensions(baseInitial, restoredExtensions)
        val withPlugins = controller.updateWasmPlugins(withExtensions, restoredPlugins)
        val withKeyboardMode = controller.applyHardwareKeyboardState(withPlugins, hasHardwareKeyboard())
        val withThemes = if (restoredThemes != null) {
            withKeyboardMode.copy(themesList = restoredThemes)
        } else {
            withKeyboardMode
        }
        val initial = if (savedSession != null) {
            val restored = sessionManager.restore(controller, withThemes, savedSession)
            pendingTermuxSession = restored.pendingTermux
            restored.topLines.forEach { (place, line) -> scrollMemory.returnTo(place.first, place.second, line) }
            restored.state.copy(isSidebarVisible = savedSession.sidebarVisible)
        } else {
            withThemes
        }
        uiState = initial.copy(usedCommands = savedSession?.usedCommands.orEmpty())
        Log.i(TAG, "MainActivity onCreate complete arch=${initial.engineInfo.targetArch} langs=${initial.languages.size}")
        refreshGitStatusAsync()
        // Al recrearse la actividad llega el mismo intent: ese archivo ya vino con la sesión.
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) openFromIntent(intent)

        setContent {
            val state = uiState ?: return@setContent

            LaunchedEffect(Unit) {
                snapshotFlow { uiState?.let(::sessionFingerprint) }
                    .conflate()
                    .collect {
                        delay(SESSION_SAVE_INTERVAL_MS)
                        persistSessionAsync()
                    }
            }
            // La terminal abre sola: no hace falta instalar ni configurar nada.
            val needsShell = state.isPanelVisible && state.activePanelTab == BottomPanelTab.TERMINAL &&
                state.terminalTabs.isEmpty() && !state.isConnectingAgent && !state.showTermuxSetup
            LaunchedEffect(needsShell) { if (needsShell) openLocalTerminalTab() }

            // Al cerrarse un diálogo se sigue escribiendo en el editor, no en el botón que quede primero.
            val overlayOpen = state.overlay != WorkbenchOverlay.None || state.activeTopMenu != null
            LaunchedEffect(overlayOpen) {
                if (!overlayOpen && !isTerminalFocused && uiState?.pendingFocus == null) {
                    activeSurfaces[uiState?.focusedPaneId]?.takeIf { it.isAttachedToWindow }?.requestEditorFocus()
                }
            }
            // Se atiende siempre: hay sistemas en los que, si no, Atrás destruye la actividad y con ella la
            // terminal y la conexión con Termux.
            BackHandler {
                val cur = uiState ?: return@BackHandler
                if (controller.canNavigateSystemBack(cur)) {
                    val next = controller.navigateSystemBack(cur)
                    uiState = next
                    if (!next.isPanelVisible) isTerminalFocused = false
                } else if (!focusedSurface().closesPopup()) {
                    moveTaskToBack(true)
                }
            }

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

            // Editar a mano un `settings.json` surte efecto al guardarlo.
            val unsavedSettings = state.allTabs().filter { controller.isSettingsFile(state, it.path) }.associate { it.docId to it.isDirty }
            LaunchedEffect(unsavedSettings) {
                if (unsavedSettings.containsValue(false)) refreshFromDiskAsync()
            }
            LaunchedEffect(L10n.language) {
                if (extensionsLanguage != L10n.language) {
                    extensionsLanguage = L10n.language
                    val (extensions, plugins) = withContext(Dispatchers.IO) { loadInstalledExtensions() to loadWasmPlugins() }
                    uiState = uiState?.let { controller.updateWasmPlugins(controller.updateInstalledExtensions(it, extensions), plugins) }
                    // Los nombres de sus vistas y de sus teclas no van en esa lista.
                    extensionRuntime.update()
                }
            }
            // Qué extensiones deben estar en marcha depende de todo esto.
            LaunchedEffect(state.agentStatus.connected, state.workspaceRoot, state.extensions.installed, state.detectedToolPaths["node"]) {
                extensionRuntime.update()
            }
            LaunchedEffect(state.overlay) { extensionRuntime.overlayChanged() }
            LaunchedEffect(state.terminalTabs) {
                extensionRuntime.terminalsChanged(state.terminalTabs.filter { it.exitCode == null }.map { it.channelId }.toSet())
            }
            LaunchedEffect(state.primaryPane.activeDocId, state.secondaryPane?.activeDocId, state.focusedPaneId, state.mutationTick) {
                extensionRuntime.watchSoon()
            }
            LaunchedEffect(state.shownWebviews()) { extensionRuntime.webviews.changed() }
            LaunchedEffect(state.visibleViews()) { extensionRuntime.sideViews.changed() }
            LaunchedEffect(state.theme) { extensionRuntime.sideViews.refresh(isRepainting = true) }
            // Con otro idioma se empieza de cero: hay textos que cada parte ya había preparado.
            ValCodeTheme(tokens = state.theme) { ExactTextInput { ProvideFileIcons(coreClient, state.settings.iconTheme, state.iconThemesList) { key(L10n.language) {
                WorkbenchShell(
                    state = state,
                    coreClient = coreClient,
                    languageWorker = termuxRpcExecutor,
                    scrollMemory = scrollMemory,
                    onRegisterSurface = { paneId, view ->
                        activeSurfaces[paneId] = view
                        view.askExtensions { extensionRuntime.press(it, CoreExtensionFocus.EDITOR) }
                        view.onLensesNeeded = codeLenses::need
                        view.onOccurrencesNeeded = occurrences::need
                        view.onInlayHintsNeeded = inlayHints::need
                        view.onColorsNeeded = colors::need
                        view.onSemanticTokensNeeded = semanticTokens::need
                        view.onLensPicked = codeHelp::runLens
                        view.colorPick.onWritten = { showChangedDocuments(listOf(it)) }
                        if (editorWantsFocus && paneId == uiState?.focusedPaneId) {
                            editorWantsFocus = false
                            view.post { view.requestEditorFocus() }
                        }
                    },
                    onToggleTheme = { uiState = controller.toggleTheme(state) },
                    onSelectTheme = { name -> uiState = controller.setThemeByName(state, name) },
                    onPreviewTheme = { name -> uiState = uiState?.let { controller.previewTheme(it, name) } },
                    onSelectActivity = { sec ->
                        uiState = controller.selectActivity(state, sec)
                    },
                    onToggleSidebar = { uiState = controller.toggleSidebar(state) },
                    onResizeSidebar = { deltaDp -> uiState = controller.resizeSidebar(state, deltaDp) },
                    onTogglePanel = {
                        val toggled = controller.togglePanel(state)
                        uiState = toggled
                        if (!toggled.isPanelVisible) leaveTerminal()
                    },
                    onSelectPanelTab = { tab ->
                        uiState = controller.selectPanelTab(state, tab)
                        if (tab != BottomPanelTab.TERMINAL) {
                            isTerminalFocused = false
                            // Con el teclado abierto solo cabría el editor: lo que se quiere ver es esto.
                            hideSoftKeyboard()
                        }
                    },
                    explorer = explorerActions,
                    extensions = extensionActions,
                    onSelectTab = { paneId, docId ->
                        uiState = controller.selectTab(state, paneId, docId)
                        tabSelected()
                    },
                    onCloseTab = { paneId, docId ->
                        val next = controller.requestCloseTabs(state, paneId, listOf(docId))
                        uiState = next
                        releaseClosedDocuments(state, next)
                    },
                    onToggleSplit = { uiState = controller.toggleSplitEditor(state) },
                    // Llega junto con otros cambios (un atajo, un aviso): sobre [state] los desharía.
                    onFocusPane = { paneId -> uiState = uiState?.let { controller.focusPane(it, paneId) } },
                    onKeyCommand = { cmd -> dispatchCommand(cmd) },
                    onChordHint = { hint -> uiState?.let { uiState = controller.setStatusMessage(it, hint) } },
                    onViewportUpdated = { paneId, docId, ver, ln, col, sym, find ->
                        uiState?.let { cur ->
                            val updated = controller.onViewportUpdated(cur, paneId, docId, ver, ln, col, sym, find)
                            uiState = updated
                            if (lastLspSyncedVersions[docId] != ver) {
                                lastLspSyncedVersions[docId] = ver
                                scheduleDebouncedLspSync(docId)
                            }
                            if (autoSavableTabs(updated).isNotEmpty()) scheduleAutoSave()
                            extensionRuntime.watchSoon()
                        }
                    },
                    onFindQueryChange = { paneId, q ->
                        uiState = controller.updateFind(state, paneId, q)
                        activeSurfaces[paneId]?.revealCursor(centered = true)
                    },
                    onFindStep = { paneId, move ->
                        uiState = controller.findStep(state, paneId, move)
                        activeSurfaces[paneId]?.revealCursor(centered = true)
                    },
                    onFocusTaken = { uiState = uiState?.copy(pendingFocus = null) },
                    onReplaceQueryChange = { paneId, r -> uiState = controller.updateReplaceQuery(state, paneId, r) },
                    onReplaceAction = { paneId, all ->
                        uiState = controller.replaceInActive(state, paneId, all)
                        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                        activeSurfaces[paneId]?.revealCursor(centered = true)
                    },
                    onCloseFind = { paneId -> closeFind(paneId) },
                    onOpenQuickOpen = { openQuickOpenAsync() },
                    onQuickInputChange = { input ->
                        val next = controller.updateQuickInput(state, input)
                        uiState = next
                        extensionRuntime.pickTyped(input)
                        val startsFiles = state.overlay !is WorkbenchOverlay.QuickOpen && next.overlay is WorkbenchOverlay.QuickOpen
                        if (startsFiles) loadQuickOpenAsync(next)
                    },
                    onOpenCommandPalette = { uiState = controller.openCommandPalette(state) },
                    onContextMenu = { x, y ->
                        uiState = controller.setOverlay(state, WorkbenchOverlay.ContextMenu(x, y))
                    },
                    onDismissOverlay = { uiState = controller.setOverlay(state, WorkbenchOverlay.None) },
                    onImportVsix = { vsixPickerLauncher.launch(arrayOf("*/*")) },
                    onToggleMinimap = { uiState = controller.toggleMinimap(state) },
                    onAdjustFontSize = { delta -> uiState = controller.adjustFontSize(state, delta) },
                    onChangeSetting = { key, value, inWorkspace ->
                        // Un campo guarda al cerrarse su pestaña: [state] aún la tendría abierta.
                        uiState = uiState?.let { withInputMode(controller.changeSetting(it, key, value, inWorkspace)) }
                        // Puede estar abierto en otra pestaña.
                        refreshFromDiskAsync()
                    },
                    onOpenSettingsFile = { inWorkspace -> openSettingsFile(inWorkspace) },
                    settingsNotice = controller.settingsNotice(state),
                    onOpenSettingsProblem = ::openSettingsProblem,
                    onCloseSettingsNotice = { uiState = uiState?.copy(isSettingsNoticeClosed = true) },
                    onSettingsFound = { uiState = uiState?.copy(wantedSettings = null) },
                    onNewSnippetFile = { inWorkspace ->
                        uiState = uiState?.let { controller.setOverlay(it, WorkbenchOverlay.SnippetFileName("", inWorkspace)) }
                    },
                    onCreateSnippetFile = ::createSnippetFile,
                    terminal = terminalActions,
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
                                statusMessage = t("Comando copiado: ábrelo en Termux y pégalo"),
                            )
                        }
                    },
                    onOpenTermuxApp = {
                        if (!TermuxBridgeManager.openTermuxApp(this)) {
                            uiState?.let { st ->
                                uiState = controller.setStatusMessage(st, t("No se encontró Termux instalado"))
                            }
                        }
                    },
                    onOpenBatterySettings = { TermuxBridgeManager.openBatteryOptimizationSettings(this) },
                    onSelectTerminalTab = { cid -> selectTerminalTab(cid) },
                    onShowTermuxSetup = { visible -> showTermuxSetup(visible) },
                    onCloseTerminalTab = { cid -> closeTerminalTabAsync(cid) },
                    onSendPtyBytes = { bytes -> sendPtyBytesAsync(bytes) },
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
                    sourceControl = sourceControlActions,
                    codeHelp = codeHelp,
                    runtime = extensionRuntime,
                    comparisons = comparisonActions,
                    previews = previewActions,
                    webviews = webviewViews,
                    onCompareWithDisk = { docId, title ->
                        uiState = uiState?.let { controller.openPage(it, EditorPage.Comparison(title, CoreCompareSource.Disk(docId), it.workspaceRoot)) }
                    },
                    onOpenLanguagePicker = {
                        uiState?.let { uiState = controller.setOverlay(it, WorkbenchOverlay.LanguagePicker("")) }
                    },
                    onSelectLanguage = { langId -> selectDocumentLanguageAsync(langId) },
                    onChangeIndentation = { action ->
                        uiState = uiState?.let { controller.changeIndentation(it, action) }
                        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                    },
                    onPickIndentSize = { spaces ->
                        uiState = uiState?.let { controller.setOverlay(it, WorkbenchOverlay.IndentationPicker(insertSpaces = spaces)) }
                    },
                    onInstallLanguageTool = { cmd -> installLanguageToolInTerminal(cmd) },
                    onToggleBreakpoint = { path, line0 -> toggleBreakpointAsync(path, line0) },
                    onStartDebug = { startDebugSessionAsync() },
                    onDapAction = { action -> runDapActionAsync(action) },
                    onSelectDapFrame = { fid -> selectDapFrameAsync(fid) },
                    onDapArgsChange = { txt ->
                        uiState?.let { uiState = controller.updateDapArgsInput(it, txt) }
                    },
                    onAddWatchExpr = { expr ->
                        uiState?.let { st ->
                            val updated = controller.addWatchExpression(st, expr)
                            uiState = updated
                            if (updated.dapSnapshot.state == "stopped") {
                                termuxRpcExecutor.execute { refreshWatchExpressionsOnWorker(updated.watchExpressions) }
                            }
                        }
                    },
                    onRemoveWatchExpr = { expr ->
                        uiState?.let { uiState = controller.removeWatchExpression(it, expr) }
                    },
                    onDebugConsoleInputChange = { txt ->
                        uiState?.let { uiState = controller.updateDebugConsoleInput(it, txt) }
                    },
                    onRunDebugConsoleEval = { evalDebugConsoleAsync() },
                    onClearBreakpoints = { clearBreakpointsAsync() },
                    onSelectIconTheme = { name ->
                        uiState?.let { st ->
                            SvgIconCache.clear()
                            uiState = controller.setIconThemeByName(st, name)
                        }
                    },
                    onCommandUsed = { id -> uiState = uiState?.let { controller.commandUsed(it, id) } },
                    onSelectDisplayLanguage = { id -> uiState = uiState?.let { controller.setDisplayLanguage(it, id) } },
                    onRunWasmPlugin = { pid, cmdId -> runWasmPluginAsync(pid, cmdId) },
                    onCycleInputMode = {
                        uiState?.let { st ->
                            uiState = controller.cycleInputMode(st, hasHardwareKeyboard())
                        }
                    },
                    onTouchInsertText = { txt -> injectTouchText(txt) },
                    onEscape = { escapeFromEditor() },
                    onTouchMoveCursor = { dir -> injectTouchMoveCursor(dir) },
                    onTouchShowKeyboard = { showTouchKeyboard() },
                    onSelectTopMenu = { cat -> uiState = controller.setTopMenu(state, cat) },
                    onExitZenMode = { uiState = controller.toggleZenMode(state) },
                    onNavigateBack = { navigateBackAndScroll() },
                    onNavigateForward = { navigateForwardAndScroll() },
                    onOpenGoToLine = {
                        if (state.activeTab() != null) {
                            uiState = controller.setOverlay(state, WorkbenchOverlay.GoToLine(""))
                        }
                    },
                    onGoToLine = { ln1, col1 -> jumpToLineInActive(ln1, col1) },
                    onGoToSymbolJump = { ln0, colU16 -> jumpToLineInActive(ln0 + 1, colU16 + 1) },
                    onDeleteEntry = { path, isDir -> deleteEntryPossiblyRemote(path, isDir) },
                    onToggleStickyScroll = {
                        uiState = controller.toggleStickyScroll(state)
                        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                    },
                    onToggleAutoSave = { uiState = controller.toggleAutoSave(state) },
                    onOpenKeybindings = {
                        uiState = controller.setOverlay(state, WorkbenchOverlay.KeyboardShortcuts(""))
                    },
                    onResizeBottomPanel = { deltaDp ->
                        uiState = controller.resizeBottomPanel(state, deltaDp)
                    },
                    onToggleMaximizeBottomPanel = {
                        uiState = controller.toggleMaximizeBottomPanel(state)
                    },
                    onCopyTerminalText = { txt ->
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("ValCode Terminal", txt))
                        uiState?.let { cur -> uiState = controller.setStatusMessage(cur, t("Salida de terminal copiada")) }
                    },
                    onReadClipboardText = {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                    },
                    onWindowLayout = { sidebarAsDrawer ->
                        uiState?.let { uiState = controller.applyWindowLayout(it, sidebarAsDrawer) }
                    },
                    isTerminalFocused = isTerminalFocused,
                    onSaveAndClose = { dialog -> saveAndCloseAsync(dialog) },
                    onResolveConflict = { docId, keepMine -> resolveConflictAsync(docId, keepMine) },
                    onDiscardAndClose = { dialog ->
                        uiState?.let { cur ->
                            val next = controller.closeTabs(cur, dialog.paneId, dialog.docIds)
                            uiState = next
                            releaseClosedDocuments(cur, next)
                        }
                    },
                    onSaveAs = { dialog, name -> saveAsPossiblyRemote(dialog, name) },
                )
            } } } }
        }
    }

    private fun isSystemDark(configuration: Configuration): Boolean =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Con sus textos en el idioma en uso, si los traen. */
    private fun loadInstalledExtensions(): List<CoreInstalledExtension> =
        runCatching { coreClient.loadInstalledExtensions(extensionStorageDir.absolutePath) }.getOrDefault(emptyList())

    /** Los que trae ValCode llevan sus textos en el idioma en uso. */
    private fun loadWasmPlugins(): List<CoreWasmPlugin> =
        runCatching { coreClient.loadWasmPlugins(wasmPluginsDir.absolutePath) }.getOrDefault(emptyList())

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        uiState?.let { st ->
            controller.useDisplayLanguage(st.settings.displayLanguage)
            uiState = controller.applyHardwareKeyboardState(controller.followSystem(st, isSystemDark(newConfig)), hasHardwareKeyboard(newConfig))
        }
    }

    /** `valcode.inputMode` pudo cambiar: «auto» depende de si hay un teclado conectado. */
    private fun withInputMode(state: WorkbenchUiState): WorkbenchUiState =
        controller.applyHardwareKeyboardState(state, hasHardwareKeyboard())

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        val st = uiState
        // Lo recuperado de la sesión anterior se guarda sin esperar a otra edición.
        scheduleAutoSave()
        ensurePtyReader()
        ensureDiagnosticsWatcher()
        if (st?.running?.board?.isRunning == true) extensionRuntime.attend()
        webviewViews.resume()
        if (st != null && st.dapSnapshot.state in setOf("initializing", "running", "stopped")) {
            scheduleNextDapPoll(250L)
        }
    }

    override fun onResume() {
        super.onResume()
        activeSurfaces.values.forEach { it.resumeTimersIfFocused() }
        val env = TermuxBridgeManager.inspectEnvironment(this)
        uiState?.let { uiState = controller.updateTermuxEnv(it, env) }
        if (uiState?.agentStatus?.connected == true && !agentRecoveryInFlight.get()) {
            agentLifecycleExecutor.execute {
                // Plazo corto: un agente congelado acepta TCP pero no contesta.
                val pingRes = runCatching { coreClient.termuxPingAgentTimeout(1_000) }
                pingRes.onSuccess { refreshedStatus ->
                    runOnUiThread {
                        uiState?.let { cur ->
                            if (cur.agentStatus.connected) {
                                uiState = cur.copy(agentStatus = refreshedStatus)
                            }
                        }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "onResume ping failed: ${err.reason}")
                    recoverAgentConnectionAsync(t("La conexión con Termux se perdió mientras ValCode estaba en segundo plano"))
                }
            }
        }
        if (hasAllFilesPermission()) openPendingStorageRoot()
    }

    /**
     * Al volver de otra app, también en pantalla dividida o tras una pausa tan corta que Android no
     * llegó a detener la actividad (sin `onStart` de por medio), sus cambios ya deben verse.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshFromDiskAsync()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFromIntent(intent)
    }

    override fun onStop() {
        // Rule R-05: pause cursor blink, PTY polling, DAP polling, LSP/auto-save debounce & evict idle LSP servers cleanly
        isActivityStarted = false
        extensionRuntime.pause()
        webviewViews.pause()
        stopPtyReader()
        cancelDapPoll()
        lspSyncDebounceTask?.cancel(false)
        lspSyncDebounceTask = null
        autoSaveDebounceTask?.cancel(false)
        autoSaveDebounceTask = null
        diskRefreshTask?.cancel(false)
        diskRefreshTask = null
        flushToDisk()
        activeSurfaces.values.forEach { it.pauseTimers() }
        termuxRpcExecutor.execute {
            runCatching { coreClient.lspEvictIdle(300L) }
        }
        super.onStop()
    }

    override fun onDestroy() {
        stopPtyReader()
        webviewViews.close()
        uiState?.terminalTabs?.filter { it.isLocal }?.forEach { runCatching { coreClient.ptyClose(it.channelId) } }
        cancelDapPoll()
        lspSyncDebounceTask?.cancel(false)
        autoSaveDebounceTask?.cancel(false)
        termuxRpcExecutor.shutdownNow()
        marketplaceExecutor.shutdownNow()
        gitExecutor.shutdownNow()
        lensExecutor.shutdownNow()
        occurrencesExecutor.shutdownNow()
        hintsExecutor.shutdownNow()
        semanticExecutor.shutdownNow()
        extensionStarter.shutdownNow()
        extensionWorker.shutdownNow()
        extensionCommands.shutdownNow()
        ptyPollerExecutor.shutdownNow()
        ptyInputExecutor.shutdownNow()
        ptyResizeExecutor.shutdownNow()
        agentLifecycleExecutor.shutdownNow()
        // Sin interrumpir: puede estar a medio guardar un archivo.
        localFilesExecutor.shutdown()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            val overlayOpen = uiState?.overlay != WorkbenchOverlay.None
            if (event.action == KeyEvent.ACTION_DOWN) {
                enterPressedInOverlay = overlayOpen
            } else if (event.action == KeyEvent.ACTION_UP && enterPressedInOverlay && !overlayOpen) {
                // Ese Enter ya confirmó el diálogo: al soltarlo no debe pulsar el botón que heredó el foco.
                enterPressedInOverlay = false
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                val cur = uiState
                if (cur?.activeTopMenu != null) {
                    uiState = controller.setTopMenu(cur, null)
                    return true
                }
                if (cur != null && cur.overlay != WorkbenchOverlay.None) {
                    uiState = controller.setOverlay(cur, WorkbenchOverlay.None)
                    return true
                }
            }
            // When terminal holds focus, pass keys straight through except 4 workbench toggle shortcuts
            val isTerminalActive = isTerminalFocused &&
                currentFocus !is EditorSurfaceView &&
                uiState?.overlay == WorkbenchOverlay.None &&
                uiState?.activeTopMenu == null
            if (isTerminalActive) {
                val cmdForTerminal: KeyCommand? = when {
                    event.isCtrlPressed && !event.isShiftPressed && !event.isAltPressed &&
                        (event.keyCode == KeyEvent.KEYCODE_J || event.keyCode == KeyEvent.KEYCODE_GRAVE) ->
                        KeyCommand.TOGGLE_PANEL
                    event.isCtrlPressed && event.isShiftPressed && !event.isAltPressed &&
                        event.keyCode == KeyEvent.KEYCODE_GRAVE ->
                        KeyCommand.NEW_TERMINAL
                    event.isCtrlPressed && event.isShiftPressed && !event.isAltPressed &&
                        event.keyCode == KeyEvent.KEYCODE_P ->
                        KeyCommand.COMMAND_PALETTE
                    !event.isCtrlPressed && !event.isShiftPressed && !event.isAltPressed &&
                        event.keyCode == KeyEvent.KEYCODE_F1 ->
                        KeyCommand.COMMAND_PALETTE
                    else -> null
                }
                if (cmdForTerminal != null) {
                    dispatchCommand(cmdForTerminal)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && escapeFromEditor()) return true
            // Intercept global workbench shortcuts when editor surface doesn't already own focus
            val isDebugOrNavFunctionKey =
                event.keyCode == KeyEvent.KEYCODE_F1 ||
                    event.keyCode == KeyEvent.KEYCODE_F3 ||
                    event.keyCode in KeyEvent.KEYCODE_F5..KeyEvent.KEYCODE_F12
            if (currentFocus !is EditorSurfaceView && (event.isCtrlPressed || event.isAltPressed || isDebugOrNavFunctionKey)) {
                when (val res = globalKeybindings.match(event.toStroke(), SystemClock.uptimeMillis())) {
                    KeyMatchResult.OfExtension -> return true
                    is KeyMatchResult.Matched -> {
                        val isTextFieldEditCmd = res.command in setOf(
                            KeyCommand.COPY,
                            KeyCommand.CUT,
                            KeyCommand.PASTE,
                            KeyCommand.SELECT_ALL,
                            KeyCommand.UNDO,
                            KeyCommand.REDO,
                            KeyCommand.INDENT,
                            KeyCommand.OUTDENT,
                            KeyCommand.INSERT_LINE_BELOW,
                            KeyCommand.INSERT_LINE_ABOVE,
                        )
                        if (isTextFieldEditCmd) {
                            return super.dispatchKeyEvent(event)
                        }
                        // En la terminal es pegar.
                        if (res.command == KeyCommand.MARKDOWN_PREVIEW && super.dispatchKeyEvent(event)) return true
                        dispatchCommand(res.command)
                        return true
                    }
                    is KeyMatchResult.PendingChord -> {
                        uiState?.let { uiState = controller.setStatusMessage(it, res.hint) }
                        return true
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
        Log.i(TAG, "connectTermuxAsync requested cols=$lastPtyCols rows=$lastPtyRows")
        uiState = controller.setConnectingAgent(
            // También se conecta sola al abrir la app: entonces el foco se queda donde estaba.
            state = controller.selectPanelTab(current, BottomPanelTab.TERMINAL).copy(pendingFocus = current.pendingFocus),
            connecting = true,
            statusMessage = t("Iniciando valcode-agent en Termux..."),
            errorMessage = null,
        )
        val cols = lastPtyCols
        val rows = lastPtyRows
        val preferredCwd = if (current.isTermuxWorkspace) current.workspaceRoot else null

        agentLifecycleExecutor.execute {
            when (val result = launchFreshAgent(preferredCwd, cols, rows)) {
                is FreshAgentResult.Connected -> runOnUiThread {
                    val st = uiState ?: return@runOnUiThread
                    Log.i(TAG, "Termux connected port=${result.status.port} pid=${result.status.pid} rtt=${result.status.lastRttMs}ms ch=${result.pty.channelId}")
                    uiState = withActiveTerminal(controller.onAgentConnected(st, result.status, result.pty.channelId))
                    afterAgentConnected(st)
                }
                is FreshAgentResult.Problem -> runOnUiThread {
                    uiState?.let { st ->
                        uiState = controller.setConnectingAgent(
                            st,
                            connecting = false,
                            setupCommand = result.setupCommand ?: st.termuxSetupCommand,
                            statusMessage = result.message,
                            errorMessage = result.message,
                        )
                    }
                }
            }
        }
    }

    private sealed interface FreshAgentResult {
        data class Connected(val status: CoreAgentStatus, val pty: CorePtySession) : FreshAgentResult
        data class Problem(val message: String, val setupCommand: String?) : FreshAgentResult
    }

    /** Lanza un agente nuevo vía Termux, conecta y abre una shell. Bloquea: nunca en el hilo de UI. */
    private fun launchFreshAgent(preferredCwd: String?, cols: Int, rows: Int): FreshAgentResult {
        val sessionHex = runCatching { coreClient.termuxGenerateSessionHex() }.getOrElse { err ->
            Log.e(TAG, "termuxGenerateSessionHex failed", err)
            return FreshAgentResult.Problem(t("Error generando clave HMAC: {0}", err.reason), null)
        }
        var connectedStatus: CoreAgentStatus? = null
        val launch = TermuxBridgeManager.launchAgentViaRunCommand(this, sessionHex) { port ->
            val status = runCatching { coreClient.termuxConnectAgent(port, sessionHex) }.getOrNull()
            connectedStatus = status
            status != null
        }
        return when (launch) {
            is AgentLaunchOutcome.Ready -> {
                val status = connectedStatus
                    ?: return FreshAgentResult.Problem(t("valcode-agent arrancó pero no se pudo autenticar."), null)
                runCatching { coreClient.ptySpawnShell(preferredCwd ?: status.home, cols, rows) }
                    .fold(
                        onSuccess = { FreshAgentResult.Connected(status, it) },
                        onFailure = { FreshAgentResult.Problem(t("Error abriendo la shell: {0}", it.reason), null) },
                    )
            }
            is AgentLaunchOutcome.NeedsSetup -> {
                Log.w(TAG, "launchFreshAgent NeedsSetup: ${launch.reason}")
                FreshAgentResult.Problem(launch.reason, launch.installCommand)
            }
            is AgentLaunchOutcome.Failed -> {
                Log.e(TAG, "launchFreshAgent Failed: ${launch.reason}")
                FreshAgentResult.Problem(launch.reason, null)
            }
        }
    }

    private fun afterAgentConnected(previous: WorkbenchUiState) {
        ensurePtyReader()
        ensureDiagnosticsWatcher()
        extensionRuntime.update()
        probeTermuxToolsAsync()
        refreshGitStatusAsync()
        previous.activeTab()?.docId?.let { syncDocLspSoon(it) }
        reopenPendingTermuxSession()
        scheduleAutoSave()
    }

    /** Lo que quedó abierto en Termux la última vez y no se podía leer sin el agente. */
    private fun reopenPendingTermuxSession() {
        val pending = pendingTermuxSession ?: return
        val settingsPath = uiState?.globalSettingsPath
        termuxRpcExecutor.execute {
            val expanded = pending.expandedDirs.toSet()
            val project = pending.workspaceRoot
                ?.takeIf { root -> runCatching { coreClient.termuxListDirectory(root) }.isSuccess }
                ?.let { controller.readTermuxProject(settingsPath, it, expanded) }
            val reopened = pending.tabs.mapNotNull { tab ->
                val meta = tab.path?.let { path -> runCatching { coreClient.termuxOpenFile(path) }.getOrNull() }
                meta?.let { tab to sessionManager.returnTo(tab, it) }
            }
            // Si el agente se cayó a mitad de camino, se reintenta en la próxima conexión.
            val stillConnected = runCatching { coreClient.termuxGetStatus().connected }.getOrDefault(false)
            if (!stillConnected) return@execute
            runOnUiThread {
                var next = uiState ?: return@runOnUiThread
                val current = pendingTermuxSession ?: return@runOnUiThread
                pendingTermuxSession = null
                val shown = next.activeTab()
                val returning = reopened.find { (tab, _) -> tab.docKey == current.activeDocKey }?.second?.docId
                val active = returning?.takeIf { sessionManager.isWaiting(current, shown) } ?: shown?.docId
                reopened.forEach { (tab, meta) ->
                    scrollMemory.returnTo(next.focusedPaneId, meta.docId, tab.topLine)
                    next = controller.showDocument(next, meta)
                }
                if (active != null) next = controller.selectTab(next, next.focusedPaneId, active)
                val root = current.workspaceRoot
                if (root != null && project != null) {
                    next = withInputMode(controller.openTermuxWorkspace(next, project, root, expanded))
                    if (next.sidebarIsDrawer) next = next.copy(isSidebarVisible = false)
                }
                val missing = pending.tabs.size - reopened.size
                uiState = when {
                    root != null && project == null -> controller.setStatusMessage(next, t("Ya no se puede abrir la carpeta de Termux {0}", root.substringAfterLast('/')))
                    missing > 0 -> controller.setStatusMessage(next, t("{0} archivo(s) de Termux ya no se pudieron abrir", missing))
                    else -> next
                }
                refreshGitStatusAsync()
            }
        }
    }

    /** El usuario eligió otra carpeta: ya no hay que volver al proyecto de Termux anterior. */
    private fun forgetPendingTermuxWorkspace() {
        pendingTermuxSession = pendingTermuxSession?.copy(workspaceRoot = null)?.takeIf { it.tabs.isNotEmpty() }
    }

    private fun disconnectTermuxAsync() {
        Log.i(TAG, "disconnectTermuxAsync invoked by user")
        // Primero el estado: así nadie toma este cierre por una caída e intenta reconectar.
        uiState?.let { st ->
            uiState = withActiveTerminal(
                controller.onAgentDisconnected(st, reason = t("Agente Termux apagado"), errorReason = null),
            )
        }
        agentLifecycleExecutor.execute {
            runCatching { coreClient.termuxDisconnectAgent(shutdownRemote = true) }
        }
    }

    private fun handleLostAgentConnection(reason: String) = recoverAgentConnectionAsync(reason)

    /**
     * Recupera la conexión sin intervención del usuario:
     * 1. Reconecta al mismo agente (mismo puerto y clave) y reengancha las terminales, que
     *    reciben la salida producida mientras no había conexión.
     * 2. Si el agente ya no existe, lanza uno nuevo vía Termux y abre otra shell.
     * Solo si eso también falla se vuelve al asistente de conexión.
     */
    private fun recoverAgentConnectionAsync(reason: String) {
        if (!agentRecoveryInFlight.compareAndSet(false, true)) return
        Log.w(TAG, "Recuperando conexión con valcode-agent: $reason")
        runOnUiThread {
            uiState?.let { st ->
                if (st.agentStatus.connected) {
                    uiState = controller.setConnectingAgent(
                        st,
                        connecting = true,
                        statusMessage = t("Reconectando con Termux..."),
                        errorMessage = null,
                    )
                }
            }
        }
        agentLifecycleExecutor.execute {
            try {
                // El usuario desconectó mientras esto esperaba su turno.
                if (uiState?.agentStatus?.connected != true) return@execute
                val resumed = resumeSameAgentWithBackoff()
                if (resumed != null) {
                    for (channelId in resumed.channelsWithGap) {
                        runCatching {
                            coreClient.terminalPrint(
                                channelId,
                                t("\r\n\u001b[33m[ValCode] Parte de la salida se perdió mientras no había conexión.\u001b[0m\r\n"),
                            )
                        }
                    }
                    runOnUiThread {
                        val cur = uiState ?: return@runOnUiThread
                        val next = controller.onAgentResumed(cur, resumed.status, resumed.lostChannels)
                        uiState = withActiveTerminal(next)
                        // Lo que se pidió mientras no contestaba pudo quedarse sin hacer.
                        resizeTerminals(next.terminalTabs.filter { !it.isLocal && it.exitCode == null }.map { it.channelId to false })
                        refreshFromDiskAsync()
                        ensureDiagnosticsWatcher()
                        next.activeTab()?.docId?.let { syncDocLspSoon(it) }
                    }
                    return@execute
                }

                val before = uiState
                val hadTabs = before?.terminalTabs?.any { !it.isLocal } == true
                val cwd = if (before?.isTermuxWorkspace == true) before.workspaceRoot else null
                val cols = lastPtyCols
                val rows = lastPtyRows
                when (val fresh = launchFreshAgent(cwd, cols, rows)) {
                    is FreshAgentResult.Connected -> {
                        if (hadTabs) {
                            coreClient.terminalPrint(
                                fresh.pty.channelId,
                                t("\u001b[33m[ValCode] Termux había cerrado la sesión anterior; esta es una shell nueva.\u001b[0m\r\n"),
                            )
                        }
                        runOnUiThread {
                            val cur = uiState ?: return@runOnUiThread
                            uiState = withActiveTerminal(
                                controller.onAgentRelaunched(cur, fresh.status, fresh.pty.channelId),
                            )
                            afterAgentConnected(cur)
                        }
                    }
                    is FreshAgentResult.Problem -> {
                        runCatching { coreClient.termuxDisconnectAgent(shutdownRemote = false) }
                        runOnUiThread {
                            val cur = uiState ?: return@runOnUiThread
                            val msg = t("Se perdió la conexión con Termux y no se pudo reabrir: {0}", fresh.message)
                            uiState = withActiveTerminal(
                                controller.onAgentDisconnected(cur, reason = msg, errorReason = msg)
                                    .copy(termuxSetupCommand = fresh.setupCommand ?: cur.termuxSetupCommand),
                            )
                        }
                    }
                }
            } finally {
                agentRecoveryInFlight.set(false)
                // Después de soltar la marca: con ella puesta, el lector no mira las pestañas de Termux.
                runOnUiThread { ensurePtyReader() }
            }
        }
    }

    private fun resumeSameAgentWithBackoff(): CoreAgentReconnect? {
        if (!runCatching { coreClient.termuxHasResumableSession() }.getOrDefault(false)) return null
        TermuxBridgeManager.wake(this)
        for (delayMs in AGENT_RESUME_BACKOFF_MS) {
            if (delayMs > 0) Thread.sleep(delayMs)
            val attempt = runCatching { coreClient.termuxReconnectAgent() }
            attempt.onSuccess { result ->
                Log.i(TAG, "Reanudado valcode-agent: ${result.resumedChannels.size} PTYs, perdidos=${result.lostChannels}")
                return result
            }
            Log.w(TAG, "Reconexión al mismo agente falló: ${attempt.exceptionOrNull()?.message}")
        }
        return null
    }

    private fun focusTerminal() {
        uiState = uiState?.copy(pendingFocus = FocusTarget.TERMINAL)
    }

    /** El panel se cerró: se sigue escribiendo en el editor. */
    private fun leaveTerminal() {
        isTerminalFocused = false
        activeSurfaces[uiState?.focusedPaneId]?.takeIf { it.isAttachedToWindow }?.requestEditorFocus()
    }

    private fun hideSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    private fun openTerminalTab() {
        if (uiState?.agentStatus?.connected == true) openTermuxTerminalTab() else openLocalTerminalTab()
    }

    /** Con [command], lo escribe y lo ejecuta en cuanto la terminal está lista. */
    private fun openTermuxTerminalTab(command: String? = null, folder: String? = null) {
        val cwd = folder ?: uiState?.agentStatus?.home?.ifBlank { null }
        openTerminalTabOn(termuxRpcExecutor, isLocal = false, command) { cols, rows -> coreClient.ptySpawnShell(cwd, cols, rows) }
    }

    /** Shell de Android como proceso de la propia app: funciona sin Termux. */
    private fun openLocalTerminalTab() {
        val st = uiState ?: return
        if (!localShellOpening.compareAndSet(false, true)) return
        val cwd = st.workspaceRoot.takeUnless { st.isTermuxWorkspace }
        openTerminalTabOn(localFilesExecutor, isLocal = true) { cols, rows ->
            coreClient.terminalOpenLocal(File(filesDir, "home").path, cacheDir.path, cwd, cols, rows)
        }
    }

    private fun openTerminalTabOn(
        executor: Executor,
        isLocal: Boolean,
        command: String? = null,
        open: (cols: Int, rows: Int) -> CorePtySession,
    ) {
        val cols = lastPtyCols
        val rows = lastPtyRows
        executor.execute {
            val result = runCatching { open(cols, rows) }
            if (isLocal) localShellOpening.set(false)
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                result.onSuccess { session ->
                    // El panel pudo cambiar de tamaño mientras se abría.
                    if (cols != lastPtyCols || rows != lastPtyRows) resizeTerminals(listOf(session.channelId to isLocal))
                    uiState = withActiveTerminal(controller.addTerminalTab(cur, session.channelId, isLocal))
                    ensurePtyReader()
                    if (command != null) sendPtyBytesAsync("$command\r".toByteArray(Charsets.UTF_8))
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, t("No se pudo abrir la terminal: {0}", err.reason))
                }
            }
        }
    }

    private fun showTermuxSetup(visible: Boolean) {
        val st = uiState ?: return
        // El teclado de la terminal taparía los pasos.
        if (visible) hideSoftKeyboard()
        val ready = st.termuxEnv.termuxInstalled && st.termuxEnv.hasRunCommandPermission
        // Con todo listo se conecta sin preguntar; si algo falla, aparecen los pasos con el motivo.
        if (visible && ready) connectTermuxAsync() else uiState = controller.setTermuxSetupVisible(st, visible)
    }

    /** Pone en pantalla el contenido de la terminal activa de [state]. */
    private fun withActiveTerminal(state: WorkbenchUiState): WorkbenchUiState {
        val open = state.terminalTabs.map { it.channelId }.toSet()
        terminalMirrors.keys.retainAll(open)
        val snapshot = state.ptyChannelId?.let { mirrorFor(it).refresh(coreClient, it) } ?: TerminalSnapshot.EMPTY
        return controller.updateTerminalSnapshot(state, snapshot)
    }

    private fun mirrorFor(channelId: Int): TerminalMirror =
        terminalMirrors.computeIfAbsent(channelId) { TerminalMirror() }

    private fun selectTerminalTab(channelId: Int) {
        val st = uiState ?: return
        uiState = controller.selectTerminalTab(st, channelId, mirrorFor(channelId).refresh(coreClient, channelId))
            .copy(pendingFocus = FocusTarget.TERMINAL)
    }

    private fun closeTerminalTabAsync(channelId: Int) {
        val st = uiState ?: return
        val isLocal = st.terminalTabs.any { it.channelId == channelId && it.isLocal }
        uiState = withActiveTerminal(controller.removeTerminalTab(st, channelId))
        val executor = if (isLocal) localFilesExecutor else termuxRpcExecutor
        executor.execute { runCatching { coreClient.ptyClose(channelId) } }
    }

    private fun toolNames(state: WorkbenchUiState): List<String> {
        val lspBins = state.languages.mapNotNull { it.lspCommand }
        val dapBins = state.languages.mapNotNull { it.dapCommand }
        val extraBins = listOf("rustc", "cargo", "clang", "gcc", "python3", "node", "npm", "git", "go", "java")
        return (lspBins + dapBins + extraBins).distinct()
    }

    /** Si el último comando instaló un servidor de lenguaje que faltaba, arranca sin tener que reconectar. */
    private fun noticeNewToolsAsync() {
        val names = toolNames(uiState ?: return)
        termuxRpcExecutor.execute {
            val paths = runCatching { coreClient.termuxWhichTools(names) }.getOrNull()?.associate { it.name to it.path } ?: return@execute
            runOnUiThread {
                val st = uiState ?: return@runOnUiThread
                if (paths == st.detectedToolPaths) return@runOnUiThread
                val updated = controller.updateDetectedTools(st, paths)
                val new = st.languages.mapNotNull { it.lspCommand }.distinct().filter { paths[it] != null && st.detectedToolPaths[it] == null }
                if (new.isEmpty() || st.detectedToolPaths.isEmpty()) {
                    uiState = updated
                    return@runOnUiThread
                }
                uiState = controller.setStatusMessage(updated, t("Listo: {0}", new.joinToString(", ")))
                listOfNotNull(st.primaryPane.activeDocId, st.secondaryPane?.activeDocId).distinct().forEach(::syncDocLspSoon)
            }
        }
    }

    private fun probeTermuxToolsAsync() {
        val bins = toolNames(uiState ?: return)
        termuxRpcExecutor.execute {
            runCatching { coreClient.termuxWhichTools(bins) }
                .onSuccess { list ->
                    val map = list.associate { it.name to it.path }
                    val found = list.filter { it.path != null }
                    val summary = if (found.isEmpty()) {
                        t("Termux Tools: ninguna herramienta detectada en PATH")
                    } else {
                        "Termux Tools (${found.size}): " + found.take(8).joinToString(", ") { it.name }
                    }
                    runOnUiThread {
                        uiState?.let { cur ->
                            uiState = controller.updateDetectedTools(controller.setStatusMessage(cur, summary), map)
                        }
                    }
                }
                .onFailure { err ->
                    runOnUiThread {
                        uiState?.let { cur ->
                            uiState = controller.setStatusMessage(cur, t("Error probando herramientas: {0}", err.reason))
                        }
                    }
                }
        }
    }

    /** Una carpeta del árbol, que ya se puede leer. */
    private fun openAsProject(path: String) {
        val st = uiState ?: return
        if (controller.isInTermux(st, path)) {
            openTermuxFolderAsync(path)
        } else {
            uiState = withInputMode(controller.openWorkspaceRoot(st, path))
            refreshGitStatusAsync()
        }
    }

    private fun openSettingsProblem(problem: CoreSettingsProblem) =
        openSettingsFile(problem.inWorkspace) { jumpToLineInActive(problem.line, problem.colUtf16 + 1) }

    /** Abre un `settings.json`, que se crea si no existe. El del proyecto puede estar en Termux. */
    private fun openSettingsFile(inWorkspace: Boolean, onOpened: () -> Unit = {}) {
        val st = uiState ?: return
        if (!inWorkspace) {
            uiState = controller.openUserSettingsFile(controller.recordNavigation(st))
            onOpened()
            focusEditor()
            return
        }
        val inTermux = st.isTermuxWorkspace
        (if (inTermux) termuxRpcExecutor else localFilesExecutor).execute {
            val res = runCatching {
                coreClient.createWorkspaceSettings().also { if (inTermux) coreClient.termuxOpenFile(it) }
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { path ->
                    uiState = controller.openFile(controller.recordNavigation(cur), path)
                    onOpened()
                    focusEditor()
                }.onFailure { uiState = controller.setStatusMessage(cur, t("No se pudo abrir settings.json: {0}", it.reason)) }
            }
        }
    }

    private fun createSnippetFile(languageId: String, name: String, inWorkspace: Boolean) {
        val st = uiState ?: return
        uiState = runCatching { coreClient.createSnippetFile(languageId, name, inWorkspace) }.fold(
            onSuccess = { path -> controller.openFile(controller.setOverlay(st, WorkbenchOverlay.None), path) },
            onFailure = { controller.setStatusMessage(st, it.reason) },
        )
        if (inWorkspace) refreshFromDiskAsync()
        focusEditor()
    }

    private fun openTermuxHomeAsync() {
        val st = uiState ?: return
        if (!st.agentStatus.connected || st.agentStatus.home.isBlank()) {
            connectTermuxAsync()
            return
        }
        openTermuxFolderAsync(st.agentStatus.home)
    }

    private fun openTermuxFolderAsync(root: String) {
        forgetPendingTermuxWorkspace()
        val settingsPath = uiState?.globalSettingsPath
        termuxRpcExecutor.execute {
            val project = controller.readTermuxProject(settingsPath, root, setOf(root))
            runOnUiThread {
                uiState?.let { cur ->
                    uiState = withInputMode(controller.openTermuxWorkspace(cur, project, root))
                    refreshGitStatusAsync()
                }
            }
        }
    }

    private fun openFilePossiblyRemote(path: String) {
        val raw = uiState ?: return
        val st = if (raw.activeTab()?.path != path) controller.recordNavigation(raw) else raw
        if (!controller.isInTermux(st, path)) {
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
                    uiState = controller.setStatusMessage(cur, t("Error abriendo en Termux: {0}", err.reason))
                }
            }
        }
    }

    private val extensionActions: ExtensionActions = ExtensionActions(
        search = ::searchExtensions,
        loadPopular = ::loadPopularExtensions,
        open = { id ->
            uiState = uiState?.let { controller.openPage(it, EditorPage.Extension(id, it.extensions.item(id).name)) }
        },
        reload = ::loadExtensionPage,
        install = ::installExtension,
        uninstall = ::uninstallExtension,
        openSettings = { id -> uiState = uiState?.let { controller.openSettings(it, "@ext:$id ") } },
        importVsix = { vsixPickerLauncher.launch(arrayOf("*/*")) },
        trust = { extension, isTrusted ->
            if (isTrusted) uiState = uiState?.let { controller.setOverlay(it, WorkbenchOverlay.TrustExtension(extension)) } else extensionRuntime.trust(extension, false)
        },
        run = { extensionRuntime.run(it) },
        pickTheme = { extension -> uiState = uiState?.let { controller.pickTheme(it, extension.themes) } },
        pickIconTheme = { extension -> uiState = uiState?.let { controller.pickIconTheme(it, extension.iconThemes) } },
        installWasm = {
            wasmPickerLauncher.launch(arrayOf("application/wasm", "text/plain", "application/octet-stream", "*/*"))
        },
        uninstallWasm = ::uninstallWasmPluginAsync,
        runWasm = ::runWasmPluginAsync,
        probeTools = ::probeTermuxToolsAsync,
        installTool = ::installLanguageToolInTerminal,
    )

    private val terminalActions = TerminalActions(
        new = {
            focusTerminal()
            openTerminalTab()
        },
        newLocal = {
            focusTerminal()
            openLocalTerminalTab()
        },
        kill = { uiState?.ptyChannelId?.let(::closeTerminalTabAsync) },
        clear = {
            uiState?.let { st ->
                st.ptyChannelId?.let { cid -> runCatching { coreClient.terminalClear(cid) } }
                uiState = withActiveTerminal(st)
            }
        },
        probeTools = ::probeTermuxToolsAsync,
        connectTermux = ::connectTermuxAsync,
        disconnectTermux = ::disconnectTermuxAsync,
    )

    private val sourceControl by lazy {
        SourceControl(
            core = coreClient,
            controller = controller,
            quickWorker = termuxRpcExecutor,
            slowWorker = gitExecutor,
            mainThread = ::runOnUiThread,
            host = object : SourceControl.Host {
                override var state by this@MainActivity::uiState
                override fun filesChanged() = refreshFromDiskAsync()
                override fun repaintEditors() = activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                override fun runInTerminal(command: String, folder: String) {
                    uiState = uiState?.let { controller.selectPanelTab(it, BottomPanelTab.TERMINAL) }
                    openTermuxTerminalTab(command, folder)
                }
                override fun openFolder(path: String) = openTermuxFolderAsync(path)
                override fun openFile(path: String) = explorerActions.openFile(path, true)
                override fun connectTermux() = showTermuxSetup(visible = true)
            },
        )
    }

    private val sourceControlActions by lazy {
        SourceControlActions(
            git = sourceControl,
            openFile = { explorerActions.openFile(it, true) },
            connectTermux = { showTermuxSetup(visible = true) },
            installGit = { installLanguageToolInTerminal("pkg install -y git") },
        )
    }

    private val codeHelp by lazy {
        CodeHelp(
            core = coreClient,
            controller = controller,
            worker = termuxRpcExecutor,
            mainThread = ::runOnUiThread,
            host = object : CodeHelp.Host {
                override var state by this@MainActivity::uiState
                override fun jumpTo(path: String, line: Int, colUtf16: Int) = jumpToLocationAsync(path, line, colUtf16)
                override fun documentsChanged(ids: List<Long>) {
                    showChangedDocuments(ids)
                    refreshGitStatusAsync()
                }
                override fun run(call: CoreExtensionCall) = extensionRuntime.run(call)
                override fun runInTerminal(command: String, folder: String) {
                    dispatchCommand(KeyCommand.SAVE_ALL)
                    uiState = uiState?.let { controller.selectPanelTab(it, BottomPanelTab.TERMINAL) }
                    openTermuxTerminalTab(command, folder)
                }
            },
        )
    }

    private val codeLenses by lazy {
        LateAnswers(
            fetch = coreClient::fetchCodeLenses,
            show = coreClient::showCodeLenses,
            worker = lensExecutor,
            mainThread = ::runOnUiThread,
            soon = ::onceAtRest,
            onShown = { id -> activeSurfaces.values.forEach { it.rowsChanged(id) } },
        )
    }

    private val occurrences by lazy {
        LateAnswers(
            fetch = { id, _ -> coreClient.fetchOccurrences(id) },
            show = coreClient::showOccurrences,
            worker = occurrencesExecutor,
            mainThread = ::runOnUiThread,
            soon = ::onceAtRest,
            onShown = { id -> activeSurfaces.values.forEach { it.paintChanged(id) } },
        )
    }

    private val inlayHints by lazy {
        LateAnswers(
            fetch = coreClient::fetchInlayHints,
            show = coreClient::showInlayHints,
            worker = hintsExecutor,
            mainThread = ::runOnUiThread,
            soon = ::onceAtRest,
            onShown = { id -> activeSurfaces.values.forEach { it.rowsChanged(id) } },
        )
    }

    private val colors by lazy {
        LateAnswers(
            fetch = { id, _ -> coreClient.fetchColors(id) },
            show = coreClient::showColors,
            worker = hintsExecutor,
            mainThread = ::runOnUiThread,
            soon = ::onceAtRest,
            onShown = { id -> activeSurfaces.values.forEach { it.rowsChanged(id) } },
        )
    }

    private val semanticTokens by lazy {
        LateAnswers(
            fetch = { id, _ -> coreClient.fetchSemanticTokens(id) },
            show = coreClient::showSemanticTokens,
            worker = semanticExecutor,
            mainThread = ::runOnUiThread,
            soon = ::onceAtRest,
            onShown = { id -> activeSurfaces.values.forEach { it.paintChanged(id) } },
        )
    }

    private fun onceAtRest(action: () -> Unit) {
        ptyPollerExecutor.schedule({ runOnUiThread(action) }, EDITOR_REST_MS, TimeUnit.MILLISECONDS)
    }

    private val extensionRuntime: ExtensionRuntime by lazy {
        ExtensionRuntime(
            core = coreClient,
            controller = controller,
            storageDir = extensionStorageDir.absolutePath,
            threads = ExtensionRuntime.Threads(
                starter = extensionStarter,
                worker = extensionWorker,
                commands = extensionCommands,
                main = ::runOnUiThread,
                soon = { action -> ptyPollerExecutor.schedule({ runOnUiThread(action) }, EXTENSION_WATCH_MS, TimeUnit.MILLISECONDS) },
            ),
            host = extensionHost,
        )
    }

    private val extensionHost = object : ExtensionRuntime.Host {
        override var state by this@MainActivity::uiState
        override fun documentsChanged(ids: List<Long>) = showChangedDocuments(ids)
        override fun repaintEditors() = activeSurfaces.values.forEach { it.rowsChanged() }
        override fun documentSaved(id: Long) {
            showChangedDocuments(listOf(id))
            refreshGitStatusAsync()
        }
        override fun showPlaces(places: List<CoreReference>) = codeHelp.showReferences(places)
        override fun reveal(docId: Long, line: Int) {
            val st = uiState ?: return
            val pane = listOfNotNull(st.focusedPane(), st.primaryPane, st.secondaryPane).find { it.activeDocId == docId } ?: return
            activeSurfaces[pane.paneId]?.scrollToLine(line)
        }
        override fun openDocument(asked: CoreExtensionErrand.OpenDocument, then: (String?) -> Unit) = openForExtension(asked, then)
        override fun readClipboard(): String = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
        override fun writeClipboard(text: String) {
            clipboard?.setPrimaryClip(ClipData.newPlainText("ValCode", text))
        }
        override fun openLink(uri: String): Boolean {
            val link = Uri.parse(uri)
            // Una extensión no debe poder lanzar cualquier otra app con lo que quiera.
            return link.scheme in setOf("http", "https", "mailto") && runCatching { startActivity(Intent(Intent.ACTION_VIEW, link)) }.isSuccess
        }
        override fun execute(command: KeyCommand) = dispatchCommand(command)
        override fun openExtension(id: String) = extensionActions.open(id)
        override fun installNode() = installLanguageToolInTerminal("pkg install -y nodejs-lts")
        override fun connectTermux() = showTermuxSetup(visible = true)
        override fun openTerminal(name: String, cwd: String?, then: (Int?) -> Unit) {
            val st = uiState ?: return then(null)
            val folder = cwd ?: st.workspaceRoot.takeIf { st.isTermuxWorkspace } ?: st.agentStatus.home
            termuxRpcExecutor.execute {
                val session = runCatching { coreClient.ptySpawnShell(folder, lastPtyCols, lastPtyRows) }.getOrNull()
                runOnUiThread {
                    val cur = uiState
                    if (cur == null || session == null) return@runOnUiThread then(null)
                    uiState = withActiveTerminal(controller.addExtensionTerminal(cur, session.channelId, name))
                    ensurePtyReader()
                    then(session.channelId)
                }
            }
        }
        override fun writeToTerminal(channelId: Int, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (agentPulse.sent()) runCatching { coreClient.ptyWakeWaiters() }
            ptyInputExecutor.execute { runCatching { coreClient.ptyWrite(channelId, bytes) } }
        }
        override fun showTerminal(channelId: Int) {
            uiState = uiState?.let { controller.selectPanelTab(it, BottomPanelTab.TERMINAL) }
            selectTerminalTab(channelId)
        }
        override fun closeTerminal(channelId: Int) = closeTerminalTabAsync(channelId)
        override val isNarrow get() = resources.configuration.screenWidthDp < WorkbenchLayout.COMPACT_WIDTH_DP
        override val webviews get() = webviewViews
    }

    private val webviewViews: WebviewViews by lazy {
        WebviewViews(
            coreClient,
            object : WebviewViews.Actions {
                override fun openLink(uri: String) {
                    extensionHost.openLink(uri)
                }
                override fun run(call: CoreExtensionCall) = extensionRuntime.run(call)
            },
        )
    }

    private val clipboard get() = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    /** Un archivo, o un texto que una extensión quiere enseñar. */
    private fun openForExtension(asked: CoreExtensionErrand.OpenDocument, then: (problem: String?) -> Unit) {
        val st = uiState ?: return then("")
        val text = asked.text
        val known = extensionDocs[asked.path]?.takeIf { id -> st.allTabs().any { it.docId == id } }
        fun shown(result: Result<WorkbenchUiState>) {
            result.onSuccess { uiState = controller.closeDrawer(it) }
            then(result.exceptionOrNull()?.reason)
        }
        if (text == null) {
            termuxRpcExecutor.execute {
                // Lo que está en Termux se lee aquí; al abrirlo ya está en el núcleo.
                val read = if (controller.isInTermux(st, asked.path)) runCatching { coreClient.termuxOpenFile(asked.path) } else Result.success(Unit)
                runOnUiThread {
                    val cur = uiState ?: return@runOnUiThread then("")
                    val next = read.map {
                        if (asked.line != null) controller.jumpToFileLocation(cur, asked.path, asked.line, asked.colUtf16) else controller.openFile(cur, asked.path)
                    }.mapCatching { opened ->
                        check(opened.activeTab()?.path == asked.path) { opened.statusMessage.orEmpty() }
                        opened
                    }
                    shown(next)
                    if (next.isSuccess && asked.line != null) activeSurfaces[uiState?.focusedPaneId]?.scrollToLine(asked.line)
                }
            }
            return
        }
        if (known != null) return shown(runCatching { controller.showDocument(st, coreClient.getDocumentMeta(known)) })
        localFilesExecutor.execute {
            val temp = File(cacheDir, "extension_${System.nanoTime()}.txt")
            val name = asked.path.substringAfterLast('/').substringAfterLast(':').ifEmpty { t("Sin título") }
            val meta = runCatching {
                temp.writeText(text)
                coreClient.restoreDocument(name, null, temp.absolutePath, asked.languageId.ifEmpty { null }, false, null)
            }
            temp.delete()
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread then("")
                meta.onSuccess { extensionDocs[asked.path] = it.docId }
                shown(meta.map { controller.showDocument(cur, it) })
            }
        }
    }

    /** El núcleo cambió el texto de esos documentos por su cuenta. */
    private fun showChangedDocuments(ids: List<Long>) {
        val cur = uiState ?: return
        val metas = ids.mapNotNull { runCatching { coreClient.getDocumentMeta(it) }.getOrNull() }
        uiState = metas.fold(cur, ::syncTabMetaSilently).let { it.copy(mutationTick = it.mutationTick + 1) }
        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        ids.forEach(::syncDocLspSoon)
    }

    private val comparisonActions = ComparisonActions(
        openAt = { path, line -> jumpToLocationAsync(path, line, 0) },
        settle = { docId, keepMine ->
            uiState = uiState?.let { controller.closeComparisonsWithDisk(it, docId) }
            resolveConflictAsync(docId, keepMine)
        },
    )

    private val previewActions = MarkdownPreviewActions(
        showSource = { page, line ->
            uiState?.let { showPreviewSource(it, page, line) }
        },
        openFile = { from, path, anchor ->
            val isPreview = coreClient.hasPreview(path)
            uiState = uiState?.let { controller.focusForLink(it, from, isPreview) }
            if (isPreview) {
                val page = EditorPage.MarkdownPreview(path, docId = null, name = path.substringAfterLast('/'), anchor = anchor)
                uiState = uiState?.let { controller.openPage(it, page) }
            } else {
                jumpToLocationAsync(path, lineOfAnchor(anchor) ?: 0, 0)
            }
        },
    )

    private fun showPreviewSource(state: WorkbenchUiState, page: EditorPage.MarkdownPreview, line: Int) {
        val shown = controller.showSource(state, page)
        if (shown == null) {
            page.path?.let { jumpToLocationAsync(it, line, 0) }
            return
        }
        // Si el texto no estaba a la vista, su panel aún se está creando: empezará por ahí.
        shown.activeTab()?.let { scrollMemory.returnTo(shown.focusedPaneId, it.docId, line) }
        uiState = shown
        activeSurfaces[shown.focusedPaneId]?.takeIf { it.isAttachedToWindow }?.scrollToLine(line)
    }

    private val explorerActions = ExplorerActions(
        openFile = { path, focusEditor ->
            openFilePossiblyRemote(path)
            if (focusEditor) focusEditor()
        },
        toggleDir = { dir ->
            uiState?.expandedDirs?.let { showExpandedDirs(if (dir in it) it - dir else it + dir) }
        },
        collapseAll = { uiState?.let { showExpandedDirs(setOf(it.workspaceRoot)) } },
        refresh = ::refreshFromDiskAsync,
        create = ::createEntryPossiblyRemote,
        rename = ::renameEntryPossiblyRemote,
        askDelete = { path, name, isDir ->
            uiState = uiState?.let { controller.setOverlay(it, WorkbenchOverlay.ConfirmDeleteDialog(path, name, isDir)) }
        },
        openFolder = ::pickFolder,
        openSdcard = ::handleOpenSdcard,
        openTermuxHome = ::openTermuxHomeAsync,
        openAsProject = ::openAsProject,
        extensionMenu = { path, isFolder ->
            extensionRuntime.menu("explorer/context", CoreExtensionPlace(CoreExtensionFocus.EXPLORER, path = path, isFolder = isFolder))
        },
        runExtension = { extensionRuntime.run(it) },
        jumpTo = { line, col, focusEditor ->
            jumpToLineInActive(line + 1, col + 1)
            if (focusEditor) {
                uiState = uiState?.let(controller::closeDrawer)
                focusEditor()
            }
        },
    )

    /** Se eligió otra pestaña: se escribe en ella, aunque el foco estuviera en la terminal. */
    private fun tabSelected() {
        refreshGitMarkersAsync()
        val tab = uiState?.activeTab() ?: return
        syncDocLspSoon(tab.docId)
        focusEditor()
    }

    /** Tras el próximo dibujado: si era la primera pestaña, el editor aún no existe. */
    private fun focusEditor() {
        window.decorView.post {
            val surface = activeSurfaces[uiState?.focusedPaneId]?.takeIf { it.isAttachedToWindow }
            if (surface != null) surface.requestEditorFocus() else editorWantsFocus = true
        }
    }

    private fun showExpandedDirs(expandedDirs: Set<String>) {
        val st = uiState ?: return
        if (!st.isTermuxWorkspace) {
            uiState = controller.showExpandedDirs(st, expandedDirs)
            return
        }
        // Se anota ya: si se abre otra carpeta antes de que Termux conteste, no se pierde esta.
        uiState = st.copy(expandedDirs = expandedDirs)
        termuxRpcExecutor.execute {
            val tree = readTree(st.workspaceRoot, expandedDirs, inTermux = true) ?: return@execute
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                if (cur.workspaceRoot == st.workspaceRoot && cur.expandedDirs == expandedDirs) {
                    uiState = cur.copy(fileTree = tree)
                }
            }
        }
    }

    private fun createEntryPossiblyRemote(parentDir: String, name: String, isDir: Boolean) {
        changeEntry(parentDir, { controller.createWorkspaceEntry(it, parentDir, name, isDir) }) {
            if (!isDir) focusEditor()
        }
    }

    private fun renameEntryPossiblyRemote(oldPath: String, newName: String) {
        changeEntry(oldPath, { controller.renameWorkspaceEntry(it, oldPath, newName) }) { before ->
            val oldPaths = before.allTabs().associate { it.docId to it.path }
            uiState?.allTabs()?.filter { oldPaths[it.docId] != it.path }?.forEach { syncDocLspSoon(it.docId) }
        }
    }

    private fun deleteEntryPossiblyRemote(path: String, isDir: Boolean) {
        uiState = uiState?.let { controller.setOverlay(it, WorkbenchOverlay.None) }
        changeEntry(path, { controller.deleteWorkspaceEntry(it, path, isDir) }) { before ->
            uiState?.let { releaseClosedDocuments(before, it) }
        }
    }

    /** Crea, renombra o borra en disco, sin parar la pantalla si es en Termux, y luego lo muestra. */
    private fun changeEntry(
        path: String,
        change: (WorkbenchUiState) -> (WorkbenchUiState) -> WorkbenchUiState,
        afterShown: (before: WorkbenchUiState) -> Unit,
    ) {
        val st = uiState ?: return
        fun show(result: (WorkbenchUiState) -> WorkbenchUiState) {
            val before = uiState ?: return
            uiState = result(before)
            afterShown(before)
            refreshGitStatusAsync()
        }
        if (controller.isInTermux(st, path)) {
            termuxRpcExecutor.execute {
                val result = change(st)
                runOnUiThread { show(result) }
            }
        } else {
            show(change(st))
        }
    }

    private fun sendPtyBytesAsync(bytes: ByteArray) {
        val st = uiState ?: return
        val tab = st.terminalTabs.find { it.channelId == st.ptyChannelId } ?: return
        if (bytes.any { it in COMMAND_BYTES }) commandSinceDiskRefresh = true
        if (tab.isLocal) {
            // No espera a nadie: ni a Termux ni a que el programa lea.
            runCatching { coreClient.ptyWrite(tab.channelId, bytes) }.onFailure { showStatus(it.reason) }
            return
        }
        if (agentPulse.sent()) runCatching { coreClient.ptyWakeWaiters() }
        ptyInputExecutor.execute {
            runCatching { coreClient.ptyWrite(tab.channelId, bytes) }
                .onFailure { err ->
                    Log.w(TAG, "ptyWrite(cid=${tab.channelId}) failed: ${err.reason}")
                    if (!runCatching { coreClient.termuxGetStatus().connected }.getOrDefault(false)) {
                        recoverAgentConnectionAsync(t("Conexión con valcode-agent perdida al escribir en la terminal"))
                    }
                }
        }
    }

    private fun resizePtyAsync(cols: Int, rows: Int) {
        if (cols == lastPtyCols && rows == lastPtyRows) return
        lastPtyCols = cols
        lastPtyRows = rows
        resizeTerminals(uiState?.terminalTabs.orEmpty().filter { it.exitCode == null }.map { it.channelId to it.isLocal })
    }

    /** Ajusta terminales (canal, es local) al tamaño del panel; el lector trae la pantalla resultante. */
    private fun resizeTerminals(terminals: List<Pair<Int, Boolean>>) {
        val cols = lastPtyCols
        val rows = lastPtyRows
        val (local, remote) = terminals.partition { it.second }
        local.forEach { (cid, _) -> runCatching { coreClient.ptyResize(cid, cols, rows) } }
        if (remote.isEmpty()) return
        remote.forEach { (cid, _) -> pendingResizes[cid] = cols to rows }
        ptyResizeExecutor.execute {
            for (cid in pendingResizes.keys) {
                val (latestCols, latestRows) = pendingResizes.remove(cid) ?: continue
                runCatching { coreClient.ptyResize(cid, latestCols, latestRows) }
            }
        }
    }

    /** Terminales de las que se puede leer ahora: las de Termux, solo si hay conexión. */
    private fun readableTabs(st: WorkbenchUiState): List<TerminalTabState> {
        val termuxReady = st.agentStatus.connected && !agentRecoveryInFlight.get()
        return st.terminalTabs.filter { it.exitCode == null && (it.isLocal || termuxReady) }
    }

    /**
     * Arranca (o despierta) el hilo lector de terminales. Duerme en `ptyWaitOutput` hasta que
     * llega salida: 0 despertares en reposo y eco inmediato al teclear (antes: sondeo cada
     * 33–120 ms aunque no pasara nada).
     */
    private fun ensurePtyReader() {
        if (!isActivityStarted) return
        val st = uiState ?: return
        if (readableTabs(st).isEmpty()) return
        synchronized(ptyReaderLock) {
            ptyReaderRunning = true
            ptyReaderKicks++
            if (ptyReaderThread?.isAlive == true) {
                // Puede haber pestañas nuevas: que el lector vuelva a mirar el estado.
                runCatching { coreClient.ptyWakeWaiters() }
                return
            }
            ptyReaderThread = Thread(::ptyReaderLoop, "ValCodePtyReader").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun stopPtyReader() {
        synchronized(ptyReaderLock) { ptyReaderRunning = false }
        runCatching { coreClient.ptyWakeWaiters() }
    }

    private fun ptyReaderLoop() {
        agentPulse.start()
        while (true) {
            val kicksSeen = synchronized(ptyReaderLock) {
                if (!ptyReaderRunning || !isActivityStarted) {
                    if (ptyReaderThread === Thread.currentThread()) ptyReaderThread = null
                    return
                }
                ptyReaderKicks
            }
            val st = uiState
            val liveTabs = st?.let(::readableTabs).orEmpty()
            if (st == null || liveTabs.isEmpty()) {
                // Solo se termina si nadie pidió mirar de nuevo mientras tanto: si se abrió una
                // pestaña justo ahora, `uiState` ya la tiene y hay que volver a leerlo.
                val exit = synchronized(ptyReaderLock) {
                    if (ptyReaderKicks != kicksSeen) {
                        false
                    } else {
                        ptyReaderRunning = false
                        if (ptyReaderThread === Thread.currentThread()) ptyReaderThread = null
                        true
                    }
                }
                if (exit) return else continue
            }

            // La generación se lee ANTES de drenar: lo que llegue después despierta la espera.
            val generation = runCatching { coreClient.ptyOutputGeneration() }.getOrDefault(0L)
            val update = drainPtyOutputs(liveTabs, st.ptyChannelId)
            val hasTermux = liveTabs.any { !it.isLocal }
            if (update != null) {
                postTerminalUiUpdate(update)
                // Lo que llegue durante la pausa se agrupa en la actualización siguiente.
                Thread.sleep(if (update.isFlood) TERMINAL_FLOOD_FRAME_MS else TERMINAL_FRAME_MS)
            }

            if (hasTermux) {
                // Si falla se recupera aparte; el lector sigue con las terminales de la propia app.
                if (!runCatching { coreClient.termuxGetStatus().connected }.getOrDefault(false)) {
                    recoverAgentConnectionAsync(t("Se cerró la conexión con valcode-agent"))
                    continue
                }
                if (agentPulse.msUntilCheck() == 0L) {
                    val isAnswering = runCatching { coreClient.termuxPingAgentTimeout(AGENT_PING_MS) }.isSuccess
                    agentPulse.heard()
                    // Un agente congelado mantiene el socket abierto pero no contesta.
                    if (!isAnswering) {
                        recoverAgentConnectionAsync(t("valcode-agent no responde (¿Termux congelado?)"))
                        continue
                    }
                }
            }
            // Sin Termux no hay latido que comprobar: solo despierta la salida.
            val timeoutMs = if (hasTermux) agentPulse.msUntilCheck() else LOCAL_WAIT_MS
            runCatching { coreClient.ptyWaitOutput(generation, timeoutMs.toInt()) }
        }
    }

    private data class TerminalUiUpdate(
        val activeChannelId: Int?,
        val activeSnapshot: TerminalSnapshot?,
        val exited: List<Pair<Int, Int>>,
        /** Pasaron más líneas de las que se pueden leer (un `cat` enorme, una compilación). */
        val isFlood: Boolean,
    ) {
        fun mergedWith(newer: TerminalUiUpdate): TerminalUiUpdate = TerminalUiUpdate(
            activeChannelId = if (newer.activeSnapshot != null) newer.activeChannelId else activeChannelId,
            activeSnapshot = newer.activeSnapshot ?: activeSnapshot,
            exited = exited + newer.exited,
            isFlood = newer.isFlood,
        )
    }

    private fun drainPtyOutputs(tabs: List<TerminalTabState>, activeCid: Int?): TerminalUiUpdate? {
        var activeDirty = false
        val exited = ArrayList<Pair<Int, Int>>()
        for (tab in tabs) {
            val status = runCatching { coreClient.terminalPoll(tab.channelId) }.getOrNull() ?: continue
            if (status.hasOutput) agentPulse.heard()
            if (tab.channelId == activeCid && status.revision != mirrorFor(tab.channelId).snapshot.revision) {
                activeDirty = true
            }
            if (status.closed) {
                exited.add(tab.channelId to (status.exitCode ?: -1))
            }
        }
        if (!activeDirty && exited.isEmpty()) return null
        if (!activeDirty || activeCid == null) return TerminalUiUpdate(activeCid, null, exited, isFlood = false)
        val mirror = mirrorFor(activeCid)
        val before = mirror.snapshot.cursorIndex
        val snapshot = mirror.refresh(coreClient, activeCid)
        return TerminalUiUpdate(activeCid, snapshot, exited, snapshot.cursorIndex - before > TERMINAL_FLOOD_LINES)
    }

    /** Agrupa actualizaciones: como mucho un `runOnUiThread` pendiente a la vez. */
    private fun postTerminalUiUpdate(update: TerminalUiUpdate) {
        while (true) {
            val prev = pendingTerminalUi.get()
            val merged = prev?.mergedWith(update) ?: update
            if (pendingTerminalUi.compareAndSet(prev, merged)) {
                if (prev == null) runOnUiThread { applyPendingTerminalUi() }
                return
            }
        }
    }

    private fun applyPendingTerminalUi() {
        val update = pendingTerminalUi.getAndSet(null) ?: return
        val cur = uiState ?: return
        var next = cur
        val snap = update.activeSnapshot
        if (snap != null && next.ptyChannelId == update.activeChannelId) {
            next = controller.updateTerminalSnapshot(next, snap)
        }
        for ((cid, code) in update.exited) {
            next = controller.markTerminalTabExited(next, cid, code)
        }
        uiState = next
        scheduleDiskRefresh()
    }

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
                controller.setStatusMessage(st, t("Comando copiado; conecta Termux y ejecútalo")),
                BottomPanelTab.TERMINAL,
            )
            return
        }
        val opened = controller.selectPanelTab(st, BottomPanelTab.TERMINAL)
        uiState = opened
        // Los paquetes se instalan en Termux: la shell integrada no tiene `pkg`.
        val tab = opened.activeTermuxTab() ?: opened.terminalTabs.lastOrNull { !it.isLocal && it.exitCode == null }
        if (tab != null) {
            selectTerminalTab(tab.channelId)
            sendPtyBytesAsync("$installCmd\r".toByteArray(Charsets.UTF_8))
        } else {
            openTermuxTerminalTab(installCmd)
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
                        .copy(statusMessage = t("Error buscando: {0}", err.reason))
                }
            }
        }
    }

    private fun jumpToLocationAsync(path: String, line0Based: Int, colUtf16: Int) {
        val raw = uiState ?: return
        val st = controller.recordNavigation(raw)
        val isRemote = controller.isInTermux(st, path)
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
                    uiState = controller.setStatusMessage(cur, t("Error abriendo ubicación: {0}", err.reason))
                }
            }
        }
    }

    private fun refreshGitStatusAsync() = sourceControl.refresh()

    private fun refreshGitMarkersAsync() {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        val ws = st.workspaceRoot
        termuxRpcExecutor.execute {
            runCatching { coreClient.gitRefreshFileMarkers(docId, ws) }
            runOnUiThread { activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() } }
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
        val ws = st.workspaceRoot
        termuxRpcExecutor.execute {
            if (st.agentStatus.connected && runCatching { coreClient.lspSyncDocument(docId, ws) }.getOrDefault(false)) {
                refreshLspServersOnWorker()
            }
            if (runCatching { coreClient.checkDocument(docId) }.getOrDefault(false)) refreshDiagnosticsOnWorker()
        }
    }

    private fun refreshDiagnosticsOnWorker() {
        val found = runCatching { coreClient.lspGetDiagnostics() }.getOrDefault(emptyList())
        runOnUiThread {
            uiState?.let { uiState = controller.updateDiagnostics(it, found) }
            activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        }
    }

    /**
     * Los servidores mandan los errores cuando los tienen, no cuando se les pregunta: un hilo duerme
     * hasta que lleguen, sin gastar nada mientras tanto.
     */
    private fun ensureDiagnosticsWatcher() {
        if (!isActivityStarted || diagnosticsWatcher?.isAlive == true) return
        diagnosticsWatcher = thread(name = "ValCodeDiagnostics", isDaemon = true) {
            var seen = -1L
            while (isActivityStarted && uiState?.agentStatus?.connected == true) {
                val current = runCatching { coreClient.lspWaitDiagnostics(seen, DIAGNOSTICS_WAIT_MS) }.getOrNull() ?: break
                if (current == seen) continue
                seen = current
                refreshDiagnosticsOnWorker()
                // Lo que llegue mientras tanto se muestra junto.
                Thread.sleep(DIAGNOSTICS_PAUSE_MS)
            }
        }
    }

    private fun refreshLspServersOnWorker() {
        val servers = runCatching { coreClient.lspActiveServers() }.getOrDefault(emptyList())
        runOnUiThread { uiState?.let { uiState = controller.updateLspServers(it, servers) } }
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
                        controller.setStatusMessage(cur, t("Sin información Hover en el cursor"))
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
                        uiState = controller.setStatusMessage(cur, t("Definición no encontrada"))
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
                    uiState = controller.setStatusMessage(cur, if (count == 0) t("Ya tenía el formato correcto") else t("Documento formateado"))
                    showChangedDocuments(listOf(docId))
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message)
                }
            }
        }
    }

    private fun saveInTermuxAsync(docId: Long) {
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.saveDocument(docId) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { meta ->
                    uiState = syncTabMetaSilently(cur, meta).copy(statusMessage = t("Guardado {0}", meta.title))
                    refreshGitStatusAsync()
                    syncDocLspSoon(meta.docId)
                }.onFailure { err ->
                    Log.w(TAG, "Remote save failed doc=$docId: ${err.reason}")
                    uiState = controller.saveFailed(cur, docId, err, t("No se pudo guardar en Termux: {0}", err.reason))
                }
            }
        }
    }

    /** Con formato o, si el servidor no contesta, sin él: guardar no puede depender de eso. */
    private fun formatAndSaveAsync(docId: Long) {
        termuxRpcExecutor.execute {
            val hasChanged = runCatching { coreClient.formatBeforeSaving(docId) }.getOrDefault(false)
            runOnUiThread {
                if (hasChanged) showChangedDocuments(listOf(docId))
                // Mientras tanto se pudo pasar a otra pestaña.
                if (uiState?.activeTab()?.docId == docId) dispatchCommand(KeyCommand.SAVE, isFormatted = true) else saveInTermuxAsync(docId)
            }
        }
    }

    private fun dispatchCommand(cmd: KeyCommand, isFormatted: Boolean = false) {
        val raw = uiState ?: return
        val current = if (raw.activeTopMenu != null) controller.setTopMenu(raw, null) else raw
        val surface = activeSurfaces[current.focusedPaneId]?.takeIf { it.isAttachedToWindow }
        if (surface?.takesCommand(cmd) == true) {
            uiState = uiState?.copy(activeTopMenu = null)
            surface.requestEditorFocus()
            return
        }
        when (cmd) {
            KeyCommand.NEW_TERMINAL -> {
                val opened = controller.selectPanelTab(current, BottomPanelTab.TERMINAL)
                uiState = opened
                if (opened.agentStatus.connected) {
                    openTerminalTab()
                } else {
                    connectTermuxAsync()
                }
                return
            }
            KeyCommand.NAVIGATE_BACK -> {
                uiState = current
                navigateBackAndScroll()
                return
            }
            KeyCommand.QUICK_OPEN -> {
                uiState = current
                openQuickOpenAsync()
                return
            }
            KeyCommand.NAVIGATE_FORWARD -> {
                uiState = current
                navigateForwardAndScroll()
                return
            }
            KeyCommand.NEXT_PROBLEM -> {
                val next = controller.jumpToProblem(current, forward = true)
                uiState = next
                activeSurfaces[next.focusedPaneId]?.let { surf ->
                    surf.scrollToLine((next.cursorLine - 1).coerceAtLeast(0))
                    surf.invalidateFrameFromExternalMutation()
                }
                return
            }
            KeyCommand.PREV_PROBLEM -> {
                val next = controller.jumpToProblem(current, forward = false)
                uiState = next
                activeSurfaces[next.focusedPaneId]?.let { surf ->
                    surf.scrollToLine((next.cursorLine - 1).coerceAtLeast(0))
                    surf.invalidateFrameFromExternalMutation()
                }
                return
            }
            KeyCommand.GOTO_DEFINITION -> {
                uiState = current
                triggerLspGotoDefinitionAsync()
                return
            }
            KeyCommand.SHOW_HOVER -> {
                uiState = current
                triggerLspHoverAsync()
                return
            }
            KeyCommand.FORMAT_DOCUMENT -> {
                uiState = current
                triggerLspFormatAsync()
                return
            }
            KeyCommand.FIND_REFERENCES, KeyCommand.RENAME_SYMBOL, KeyCommand.QUICK_FIX -> {
                uiState = current
                when (cmd) {
                    KeyCommand.FIND_REFERENCES -> codeHelp.findReferences()
                    KeyCommand.RENAME_SYMBOL -> codeHelp.askNewName()
                    else -> codeHelp.openFixes()
                }
                return
            }
            KeyCommand.TOGGLE_BREAKPOINT -> {
                uiState = current
                val tab = current.activeTab() ?: return
                toggleBreakpointAsync(tab.path ?: tab.title, (current.cursorLine - 1).coerceAtLeast(0))
                return
            }
            KeyCommand.DEBUG_START_OR_CONTINUE -> {
                uiState = current
                if (current.dapSnapshot.state == "stopped") {
                    runDapActionAsync(CoreDapAction.CONTINUE)
                } else {
                    startDebugSessionAsync()
                }
                return
            }
            KeyCommand.DEBUG_STOP -> {
                uiState = current
                runDapActionAsync(CoreDapAction.STOP)
                return
            }
            KeyCommand.DEBUG_STEP_OVER -> {
                uiState = current
                runDapActionAsync(CoreDapAction.STEP_OVER)
                return
            }
            KeyCommand.DEBUG_STEP_INTO -> {
                uiState = current
                runDapActionAsync(CoreDapAction.STEP_IN)
                return
            }
            KeyCommand.DEBUG_STEP_OUT -> {
                uiState = current
                runDapActionAsync(CoreDapAction.STEP_OUT)
                return
            }
            KeyCommand.SAVE -> {
                val tab = current.activeTab()
                if (tab != null && !isFormatted && coreClient.formatsOnSave(tab.docId)) {
                    uiState = current
                    formatAndSaveAsync(tab.docId)
                    return
                }
                if (tab != null && externalDocs.containsKey(tab.docId)) {
                    uiState = current
                    saveExternalDocumentAsync(tab.docId)
                    return
                }
                val isRemote = tab?.path != null && controller.isInTermux(current, tab.path)
                if (isRemote && tab != null) {
                    uiState = current
                    saveInTermuxAsync(tab.docId)
                    return
                }
            }
            KeyCommand.TOGGLE_TERMUX -> {
                uiState = current
                if (current.agentStatus.connected) disconnectTermuxAsync() else showTermuxSetup(visible = true)
                return
            }
            KeyCommand.OPEN_FOLDER -> {
                uiState = current
                pickFolder()
                return
            }
            KeyCommand.OPEN_LICENSES -> {
                uiState = current
                openLicensesAsync()
                return
            }
            KeyCommand.SAVE_ALL -> {
                current.allTabs().filter { it.isDirty && externalDocs.containsKey(it.docId) }
                    .forEach { saveExternalDocumentAsync(it.docId) }
                val dirtyTabs = (current.primaryPane.tabs + current.secondaryPane?.tabs.orEmpty())
                    .distinctBy { it.docId }
                    .filter { it.isDirty && it.path != null }
                val hasRemote = dirtyTabs.any { tab -> tab.path?.let { controller.isInTermux(current, it) } == true }
                if (hasRemote) {
                    uiState = current
                    val docIds = dirtyTabs.map { it.docId }
                    termuxRpcExecutor.execute {
                        val savedMetas = mutableListOf<dev.valcode.ide.bridge.CoreDocumentMeta>()
                        val problems = mutableListOf<Pair<Long, Throwable>>()
                        for (id in docIds) {
                            runCatching { coreClient.saveDocument(id) }
                                .onSuccess { savedMetas.add(it) }
                                .onFailure { problems += id to it }
                        }
                        runOnUiThread {
                            var cur = uiState ?: return@runOnUiThread
                            for (m in savedMetas) {
                                cur = syncTabMetaSilently(cur, m)
                            }
                            uiState = controller.saveAllFinished(cur, savedMetas.size, problems)
                            refreshGitStatusAsync()
                            cur.activeTab()?.docId?.let { syncDocLspSoon(it) }
                        }
                    }
                    return
                }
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
        releaseClosedDocuments(current, next)
        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
        surface?.forgetKeyboardWord()
        if (cmd == KeyCommand.NEXT_TAB || cmd == KeyCommand.PREV_TAB) tabSelected()
        if (cmd == KeyCommand.SAVE || cmd == KeyCommand.SAVE_ALL) {
            refreshGitStatusAsync()
            next.activeTab()?.docId?.let { syncDocLspSoon(it) }
        }
        if (cmd != KeyCommand.SELECT_ALL) {
            // Deshacer, ir al paréntesis, la siguiente coincidencia…: que se vea dónde pasó.
            val centered = cmd == KeyCommand.FIND_NEXT || cmd == KeyCommand.FIND_PREVIOUS ||
                cmd == KeyCommand.JUMP_TO_BRACKET || cmd == KeyCommand.NEXT_CONFLICT || cmd == KeyCommand.PREV_CONFLICT
            activeSurfaces[next.focusedPaneId]?.revealCursor(centered, onlyIfChanged = true)
        }
    }

    /** Lo siguiente que cierra `Esc` cuando no hay menús ni cuadros: las sugerencias, la búsqueda, los cursores… */
    private fun escapeFromEditor(): Boolean {
        val pane = uiState?.focusedPane() ?: return false
        val surface = focusedSurface()
        when {
            surface.closesPopup() -> Unit
            pane.findVisible -> closeFind(pane.paneId)
            surface?.isFocused == true -> surface.dispatchCoreAction(CoreEditorAction.Cancel)
            else -> return false
        }
        return true
    }

    private fun focusedSurface(): EditorSurfaceView? = uiState?.focusedPane()?.let { activeSurfaces[it.paneId] }?.takeIf { it.isAttachedToWindow }

    /** Cierra lo que haya abierto junto al código. `false` si no había nada. */
    private fun EditorSurfaceView?.closesPopup(): Boolean =
        this != null && (colorPick.close() || suggest.close() || help.close())

    private fun closeFind(paneId: Int) {
        uiState = uiState?.let { controller.closeFind(it, paneId) }
        activeSurfaces[paneId]?.requestEditorFocus()
    }

    private fun jumpToLineInActive(line1Based: Int, col1Based: Int) {
        val st = uiState ?: return
        val tab = st.activeTab() ?: return
        val recorded = controller.recordNavigation(st)
        val line0 = (line1Based - 1).coerceAtLeast(0)
        val col0 = (col1Based - 1).coerceAtLeast(0)
        runCatching { coreClient.jumpToLocation(tab.docId, line0, col0) }
        uiState = recorded.copy(
            cursorLine = line0 + 1,
            cursorCol = col0 + 1,
            overlay = WorkbenchOverlay.None,
            mutationTick = recorded.mutationTick + 1,
        )
        activeSurfaces[recorded.focusedPaneId]?.let { surf ->
            surf.scrollToLine(line0)
            surf.invalidateFrameFromExternalMutation()
        }
    }

    private fun navigateBackAndScroll() {
        val st = uiState ?: return
        val next = controller.navigateBack(st)
        uiState = next
        activeSurfaces[next.focusedPaneId]?.let { surf ->
            surf.scrollToLine((next.cursorLine - 1).coerceAtLeast(0))
            surf.invalidateFrameFromExternalMutation()
        }
    }

    private fun navigateForwardAndScroll() {
        val st = uiState ?: return
        val next = controller.navigateForward(st)
        uiState = next
        activeSurfaces[next.focusedPaneId]?.let { surf ->
            surf.scrollToLine((next.cursorLine - 1).coerceAtLeast(0))
            surf.invalidateFrameFromExternalMutation()
        }
    }

    /**
     * Tras un comando puede haber cambiado cualquier archivo: se mira cuando la terminal deja de
     * escribir. Lo que redibuja solo (`top`) no cuenta como comando y se mira más espaciado.
     */
    private fun scheduleDiskRefresh() {
        if (!isActivityStarted) return
        val untilNext = lastDiskRefreshMs + DISK_REFRESH_GAP_MS - SystemClock.elapsedRealtime()
        val waitMs = if (commandSinceDiskRefresh) DISK_REFRESH_QUIET_MS else maxOf(DISK_REFRESH_QUIET_MS, untilNext)
        diskRefreshTask?.cancel(false)
        diskRefreshTask = ptyPollerExecutor.schedule(
            { runOnUiThread { refreshFromDiskAsync() } },
            waitMs,
            TimeUnit.MILLISECONDS,
        )
    }

    /** Pone al día pestañas, explorador y git con lo que hayan cambiado la terminal u otras apps. */
    private fun refreshFromDiskAsync() {
        val st = uiState ?: return
        if (!isActivityStarted) return
        lastDiskRefreshMs = SystemClock.elapsedRealtime()
        commandSinceDiskRefresh = false
        val connected = st.agentStatus.connected
        val (remote, local) = st.allTabs()
            .filter { it.path != null && !externalDocs.containsKey(it.docId) }
            .partition { isTermuxPath(it.path) }
        val treeInTermux = st.isTermuxWorkspace
        // Quien lee los ajustes lee también el árbol, que depende de ellos.
        val settingsInTermux = treeInTermux && connected
        if (local.isNotEmpty() || !settingsInTermux) {
            localFilesExecutor.execute { refreshFromDiskOnWorker(st, local, withTree = !treeInTermux, withSettings = !settingsInTermux) }
        }
        if (connected && (remote.isNotEmpty() || treeInTermux)) {
            termuxRpcExecutor.execute { refreshFromDiskOnWorker(st, remote, withTree = treeInTermux, withSettings = settingsInTermux) }
        }
        // `git` corre en Termux: sin conexión no hay estado que actualizar.
        if (connected) {
            refreshGitStatusAsync()
            noticeNewToolsAsync()
        }
    }

    /** Los archivos del proyecto, o null si Termux dejó de contestar: vale más lo que ya se ve que una carpeta vacía. */
    private fun readTree(root: String, expandedDirs: Set<String>, inTermux: Boolean): List<FileTreeNode>? {
        var isIncomplete = false
        val tree = controller.buildFileTree(root, expandedDirs, useTermux = inTermux, onUnreadable = { isIncomplete = true })
        if (!inTermux || !isIncomplete) return tree
        if (runCatching { coreClient.termuxPingAgentTimeout(AGENT_PING_MS) }.isSuccess) return tree
        recoverAgentConnectionAsync(t("valcode-agent no contestó al leer la carpeta"))
        return null
    }

    private fun refreshFromDiskOnWorker(state: WorkbenchUiState, tabs: List<OpenTab>, withTree: Boolean, withSettings: Boolean) {
        val settings = if (withSettings) coreClient.refreshSettings() else null
        val refreshes = tabs.mapNotNull { tab ->
            runCatching { coreClient.refreshDocument(tab.docId, discardChanges = false) }
                .onFailure { Log.w(TAG, "No se pudo comprobar doc=${tab.docId}: ${it.reason}") }
                .getOrNull()
        }
        val tree = if (withTree) {
            readTree(state.workspaceRoot, state.expandedDirs, inTermux = state.isTermuxWorkspace)
        } else {
            null
        }
        runOnUiThread {
            val cur = uiState ?: return@runOnUiThread
            val refreshed = controller.applyRefreshes(cur, refreshes)
            val next = if (settings != null) withInputMode(controller.applySettings(refreshed, settings)) else refreshed
            // Si entretanto se abrió otra carpeta, este árbol ya no sirve.
            val treeIsCurrent = cur.workspaceRoot == state.workspaceRoot && cur.expandedDirs == state.expandedDirs
            uiState = if (tree != null && treeIsCurrent) next.copy(fileTree = tree) else next
            val reloaded = refreshes.filter { it.outcome == CoreRefreshOutcome.RELOADED }
            if (reloaded.isNotEmpty()) {
                activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                reloaded.forEach { syncDocLspSoon(it.meta.docId) }
            }
        }
    }

    private fun resolveConflictAsync(docId: Long, keepMine: Boolean) {
        val st = controller.setOverlay(uiState ?: return, WorkbenchOverlay.None)
        uiState = st
        val tab = st.allTabs().find { it.docId == docId } ?: return
        val executor = if (isTermuxPath(tab.path)) termuxRpcExecutor else localFilesExecutor
        executor.execute {
            val res = runCatching {
                if (keepMine) {
                    coreClient.overwriteDocument(docId)
                } else {
                    coreClient.refreshDocument(docId, discardChanges = true).meta
                }
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { meta ->
                    val message = if (keepMine) t("Guardado {0}", meta.title) else t("Se cargó {0} del disco", meta.title)
                    uiState = controller.setStatusMessage(controller.conflictSettled(cur, docId), message)
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                    syncDocLspSoon(docId)
                    // Puede quedar otro archivo en conflicto por el que preguntar.
                    refreshFromDiskAsync()
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, t("No se pudo resolver {0}: {1}", tab.title, err.reason))
                }
            }
        }
    }

    private fun openQuickOpenAsync() {
        val st = controller.openQuickOpen(uiState ?: return)
        uiState = st
        loadQuickOpenAsync(st)
    }

    private fun loadQuickOpenAsync(st: WorkbenchUiState) {
        val executor = if (st.isTermuxWorkspace) termuxRpcExecutor else localFilesExecutor
        executor.execute {
            val res = runCatching { coreClient.quickOpenLoad(st.workspaceRoot, st.isTermuxWorkspace) }
            runOnUiThread {
                uiState?.let { uiState = controller.quickOpenLoaded(it, res.exceptionOrNull()?.reason) }
            }
        }
    }

    private fun scheduleAutoSave() {
        if (!isActivityStarted) return
        autoSaveDebounceTask?.cancel(false)
        autoSaveDebounceTask = ptyPollerExecutor.schedule({
            val st = uiState
            if (isActivityStarted && st != null) {
                val (remote, local) = autoSavableTabs(st).partition { isTermuxPath(it.path) }
                if (local.isNotEmpty()) localFilesExecutor.execute { autoSaveOnWorker(local) }
                if (remote.isNotEmpty()) termuxRpcExecutor.execute { autoSaveOnWorker(remote) }
            }
        }, 1000L, TimeUnit.MILLISECONDS)
    }

    /** Todas las pestañas con cambios, no solo la que se ve: se puede cambiar de pestaña enseguida. */
    private fun autoSavableTabs(state: WorkbenchUiState): List<OpenTab> =
        if (state.settings.autoSave != "afterDelay") {
            emptyList()
        } else {
            state.allTabs().filter { tab ->
                tab.isDirty && tab.path != null && tab.docId !in state.askedConflicts &&
                    (!isTermuxPath(tab.path) || state.agentStatus.connected)
            }
        }

    private fun autoSaveOnWorker(tabs: List<OpenTab>): List<CoreDocumentMeta> {
        val saved = mutableListOf<CoreDocumentMeta>()
        val problems = mutableListOf<Pair<OpenTab, Throwable>>()
        for (tab in tabs) {
            runCatching { coreClient.saveDocument(tab.docId) }
                .onSuccess { saved += it }
                .onFailure { err ->
                    Log.w(TAG, "Autoguardado falló doc=${tab.docId}: ${err.reason}")
                    problems += tab to err
                }
        }
        runOnUiThread {
            uiState?.let { cur ->
                val synced = saved.fold(cur, ::syncTabMetaSilently)
                uiState = problems.fold(synced) { st, (tab, err) ->
                    controller.saveFailed(st, tab.docId, err, t("No se pudo guardar {0}: {1}", tab.title, err.reason))
                }
                refreshGitMarkersAsync()
            }
        }
        return saved
    }

    /** Lo que, al cambiar, merece volver a anotar la sesión. */
    private fun sessionFingerprint(state: WorkbenchUiState): List<Any?> = listOf(
        state.workspaceRoot,
        state.expandedDirs,
        state.primaryPane.tabs,
        state.primaryPane.activeDocId,
        state.secondaryPane?.tabs,
        state.secondaryPane?.activeDocId,
        state.cursorLine,
        state.cursorCol,
        state.isSidebarVisible,
        state.usedCommands,
    )

    private fun persistSessionAsync() {
        val state = uiState ?: return
        val pending = pendingTermuxSession
        if (localFilesExecutor.isShutdown) return
        val topLines = topLinesNow()
        localFilesExecutor.execute { persistSessionOnWorker(state, pending, topLines) }
    }

    private fun topLinesNow(): Map<Pair<Int, Long>, Int> {
        activeSurfaces.values.forEach { it.saveScrollPosition() }
        return scrollMemory.topLines()
    }

    private fun persistSessionOnWorker(state: WorkbenchUiState, pending: PendingTermuxSession?, topLines: Map<Pair<Int, Long>, Int>) {
        runCatching { sessionManager.persist(state, pending, topLines) }
            .onFailure { err -> Log.w(TAG, "No se pudo anotar la sesión: ${err.reason}") }
    }

    /**
     * La app deja de verse y Android puede cerrarla sin más avisos: guarda lo pendiente del
     * autoguardado y la sesión, y espera a que termine (con límite, para no bloquear la salida).
     */
    private fun flushToDisk() {
        val state = uiState ?: return
        val pending = pendingTermuxSession
        val local = autoSavableTabs(state).filter { !isTermuxPath(it.path) }
        val topLines = topLinesNow()
        val work = localFilesExecutor.submit {
            val saved = if (local.isEmpty()) emptyList() else autoSaveOnWorker(local)
            persistSessionOnWorker(saved.fold(state, ::syncTabMetaSilently), pending, topLines)
        }
        runCatching { work.get(SESSION_FLUSH_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            .onFailure { Log.w(TAG, "La sesión se sigue guardando en segundo plano") }
    }

    /** Avisa a los servidores de lenguaje y suelta los `content://` de lo que ya no está abierto. */
    private fun releaseClosedDocuments(before: WorkbenchUiState, after: WorkbenchUiState) {
        val stillOpen = after.allTabs().map { it.docId }.toSet()
        val closed = before.allTabs().map { it.docId }.filter { it !in stillOpen }
        if (closed.isEmpty()) return
        closed.forEach { externalDocs.remove(it) }
        val hadProblems = before.diagnostics.isNotEmpty()
        termuxRpcExecutor.execute {
            runCatching { coreClient.lspCloseDocuments() }
            if (hadProblems) refreshDiagnosticsOnWorker()
        }
    }

    private fun showStatus(message: String) {
        uiState?.let { uiState = controller.setStatusMessage(it, message) }
    }

    private fun saveAndCloseAsync(dialog: WorkbenchOverlay.ConfirmCloseDialog) {
        val state = controller.setOverlay(uiState ?: return, WorkbenchOverlay.None)
        uiState = state
        val tabs = state.allTabs().filter { it.docId in dialog.docIds }
        val (untitled, savable) = tabs.partition { it.path == null && !externalDocs.containsKey(it.docId) }
        val executor = if (savable.any { isTermuxPath(it.path) }) termuxRpcExecutor else localFilesExecutor
        executor.execute {
            val saved = mutableListOf<CoreDocumentMeta>()
            val problems = mutableListOf<Pair<OpenTab, Throwable>>()
            for (tab in savable) {
                runCatching {
                    externalDocs[tab.docId]?.let { writeExternalDocument(tab.docId, it) }
                        ?: coreClient.saveDocument(tab.docId)
                }.onSuccess { saved += it }
                    .onFailure { problems += tab to it }
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                val synced = saved.fold(cur, ::syncTabMetaSilently)
                // Si se escribió algo mientras se guardaba, la pestaña se queda.
                val finished = saved.filter { !it.isDirty }.map { it.docId }
                val closed = controller.closeTabs(synced, dialog.paneId, finished)
                releaseClosedDocuments(cur, closed)
                uiState = when {
                    problems.isNotEmpty() -> problems.fold(closed) { st, (tab, err) ->
                        controller.saveFailed(st, tab.docId, err, t("No se pudo guardar {0}: {1}", tab.title, err.reason))
                    }
                    untitled.isNotEmpty() ->
                        controller.openSaveAs(closed, untitled.first().docId, closeAfterSave = true)
                    else -> closed
                }
                refreshGitStatusAsync()
            }
        }
    }

    private fun saveAsPossiblyRemote(dialog: WorkbenchOverlay.SaveAsDialog, name: String) {
        val state = uiState ?: return
        fun finish(next: WorkbenchUiState) {
            uiState = next
            val saved = next.overlay !is WorkbenchOverlay.SaveAsDialog
            if (saved) {
                externalDocs.remove(dialog.docId)
                releaseClosedDocuments(state, next)
                refreshGitStatusAsync()
                next.activeTab()?.docId?.let { syncDocLspSoon(it) }
            }
        }
        if (isTermuxPath(dialog.parentDir)) {
            termuxRpcExecutor.execute {
                val next = controller.saveAs(state, dialog, name)
                runOnUiThread {
                    // Mientras se guardaba pudo cambiar la conexión o la terminal: eso no se pisa.
                    val cur = uiState ?: return@runOnUiThread
                    finish(
                        cur.copy(
                            primaryPane = next.primaryPane,
                            secondaryPane = next.secondaryPane,
                            overlay = next.overlay,
                            fileTree = next.fileTree,
                            mutationTick = cur.mutationTick + 1,
                            statusMessage = next.statusMessage,
                        ),
                    )
                }
            }
        } else {
            finish(controller.saveAs(state, dialog, name))
        }
    }

    /** "Abrir con ValCode" y "Compartir" desde otras apps. */
    private fun openFromIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data?.let { openExternalUri(it) }
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                if (stream != null) openExternalUri(stream) else if (!text.isNullOrEmpty()) openSharedText(text)
            }
        }
    }

    private fun openExternalUri(uri: Uri) {
        val alreadyOpen = externalDocs.entries.find { it.value == uri }?.key
        val state = uiState ?: return
        if (alreadyOpen != null) {
            val paneId = if (state.primaryPane.tabs.any { it.docId == alreadyOpen }) 1 else 2
            uiState = controller.selectTab(state, paneId, alreadyOpen)
            return
        }
        // Con la ruta real funcionan git, el autoguardado y la sesión; se prefiere si hay acceso.
        val path = realPathOf(uri)
        if (path != null && (isTermuxPath(path) && state.agentStatus.connected || isEditableLocalFile(path))) {
            openFilePossiblyRemote(path)
            return
        }
        localFilesExecutor.execute {
            val result = runCatching { readExternalDocument(uri) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                result.onSuccess { meta ->
                    externalDocs[meta.docId] = uri
                    uiState = controller.showDocument(cur, meta)
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, t("No se pudo abrir el archivo: {0}", err.reason))
                }
            }
        }
    }

    private fun openSharedText(text: String) {
        localFilesExecutor.execute {
            val temp = File(cacheDir, "shared_${System.nanoTime()}.txt")
            val result = runCatching {
                temp.writeText(text)
                // Entra como "sin guardar": no existe en ningún archivo todavía.
                coreClient.restoreDocument(t("Texto compartido"), null, temp.absolutePath, "plaintext", false, null)
            }
            temp.delete()
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                uiState = result.fold(
                    onSuccess = { controller.showDocument(cur, it) },
                    onFailure = { controller.setStatusMessage(cur, t("No se pudo abrir el texto: {0}", it.reason)) },
                )
            }
        }
    }

    private fun openLicensesAsync() {
        localFilesExecutor.execute {
            val result = runCatching { readDocument(t("Licencias de terceros"), assets.open("licenses.txt")) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                uiState = result.fold(
                    onSuccess = { controller.showDocument(cur, it) },
                    onFailure = { controller.setStatusMessage(cur, t("No se pudieron abrir las licencias: {0}", it.reason)) },
                )
            }
        }
    }

    private fun readExternalDocument(uri: Uri): CoreDocumentMeta {
        val input = contentResolver.openInputStream(uri) ?: error(t("la otra app no dio acceso"))
        return readDocument(resolveDocumentDisplayName(uri, fallback = "archivo.txt"), input)
    }

    /** El texto lo lee Rust desde una copia temporal: no pasa por la JVM (R-01). */
    private fun readDocument(name: String, input: InputStream): CoreDocumentMeta {
        val temp = File(cacheDir, "external_${System.nanoTime()}.tmp")
        try {
            input.use { source ->
                temp.outputStream().use { out ->
                    val chunk = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = source.read(chunk)
                        if (n < 0) break
                        total += n
                        check(total <= MAX_EXTERNAL_FILE_BYTES) { t("pesa más de 16 MB") }
                        out.write(chunk, 0, n)
                    }
                }
            }
            val meta = runCatching {
                coreClient.restoreDocument(name, null, temp.absolutePath, null, false, null)
            }.getOrElse { err ->
                // Estricto a propósito: abrir un binario como texto y guardarlo lo destruiría.
                throw if ("UTF-8" in err.reason) IllegalStateException(t("no es texto UTF-8")) else err
            }
            // Restaurar lo deja como modificado, pero todavía es igual al original.
            val revision = coreClient.backupDocument(meta.docId, temp.absolutePath).textRevision
            return coreClient.markDocumentSaved(meta.docId, revision)
        } finally {
            temp.delete()
        }
    }

    private fun writeExternalDocument(docId: Long, uri: Uri): CoreDocumentMeta {
        val temp = File(cacheDir, "external_$docId.tmp")
        try {
            val backup = coreClient.backupDocument(docId, temp.absolutePath)
            val out = contentResolver.openOutputStream(uri, "wt") ?: error(t("la otra app no deja escribir"))
            out.use { target -> temp.inputStream().use { it.copyTo(target) } }
            return coreClient.markDocumentSaved(docId, backup.textRevision)
        } finally {
            temp.delete()
        }
    }

    private fun saveExternalDocumentAsync(docId: Long) {
        val uri = externalDocs[docId] ?: return
        localFilesExecutor.execute {
            val result = runCatching { writeExternalDocument(docId, uri) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                result.onSuccess { meta ->
                    uiState = syncTabMetaSilently(cur, meta).copy(statusMessage = t("Guardado {0}", meta.title))
                }.onFailure { err ->
                    // Muchas apps comparten en solo lectura: se ofrece guardar una copia propia.
                    Log.w(TAG, "No se pudo escribir en $uri: ${err.reason}")
                    uiState = controller.openSaveAs(cur, docId).let { next ->
                        val dialog = next.overlay as? WorkbenchOverlay.SaveAsDialog ?: return@let next
                        next.copy(overlay = dialog.copy(error = t("El original es de solo lectura. Guarda una copia.")))
                    }
                }
            }
        }
    }

    private fun realPathOf(uri: Uri): String? = when (uri.scheme) {
        "file" -> uri.path
        "content" -> runCatching {
            val docId = if (DocumentsContract.isDocumentUri(this, uri)) {
                DocumentsContract.getDocumentId(uri)
            } else {
                DocumentsContract.getTreeDocumentId(uri)
            }
            documentRealPath(uri.authority, docId, Environment.getExternalStorageDirectory().absolutePath)
        }.getOrNull()
        else -> null
    }

    private fun isEditableLocalFile(path: String): Boolean =
        File(path).let { it.isFile && it.canRead() && it.canWrite() }

    private fun syncTabMetaSilently(
        state: WorkbenchUiState,
        meta: dev.valcode.ide.bridge.CoreDocumentMeta,
    ): WorkbenchUiState {
        // [meta] viene de otro hilo: si se escribió algo desde entonces, sigue habiendo que guardar.
        val isDirty = runCatching { coreClient.getDocumentMeta(meta.docId).isDirty }.getOrDefault(meta.isDirty)
        fun updateList(list: List<dev.valcode.ide.ui.workbench.OpenTab>) = list.map { t ->
            if (t.docId == meta.docId) t.copy(isDirty = isDirty, version = t.version + 1) else t
        }
        return state.copy(
            primaryPane = state.primaryPane.copy(tabs = updateList(state.primaryPane.tabs)),
            secondaryPane = state.secondaryPane?.let { it.copy(tabs = updateList(it.tabs)) },
        )
    }

    private fun updateExtensions(change: (ExtensionsState) -> ExtensionsState) {
        uiState = uiState?.let { controller.updateExtensions(it, change) }
    }

    private fun searchExtensions(text: String) {
        val query = ExtensionQuery.parse(text)
        val asksStore = text.isNotBlank() && !query.onlyInstalled
        extensionSearch?.cancel()
        uiState = uiState?.copy(isSidebarVisible = true, activeActivity = ActivitySection.LANGUAGES)
        updateExtensions { it.copy(query = text, results = if (asksStore) it.results else emptyList(), isLoading = asksStore, error = null) }
        if (!asksStore) return
        extensionSearch = lifecycleScope.launch {
            // Espera a que se deje de escribir.
            delay(400)
            val found = withContext(Dispatchers.IO) { runCatching { OpenVsxClient.search(query.words, query.category, size = 50) } }
            updateExtensions { it.copy(results = found.getOrDefault(emptyList()), isLoading = false, error = storeError(found)) }
        }
    }

    private fun loadPopularExtensions() {
        if (uiState?.extensions?.let { it.query.isNotBlank() || it.isLoading } != false) return
        updateExtensions { it.copy(isLoading = true, error = null) }
        extensionSearch = lifecycleScope.launch {
            val useful = async(Dispatchers.IO) { runCatching { OpenVsxClient.search("", "themes", size = 12) } }
            val found = withContext(Dispatchers.IO) { runCatching { OpenVsxClient.search("", size = 30) } }
            val recommended = useful.await()
            updateExtensions {
                it.copy(
                    recommended = recommended.getOrDefault(it.recommended),
                    popular = found.getOrDefault(it.popular),
                    isLoading = false,
                    error = storeError(found),
                )
            }
        }
    }

    private fun storeError(result: Result<*>): String? =
        result.exceptionOrNull()?.let { t("No se pudo consultar Open VSX: {0}", it.reason) }

    private fun loadExtensionPage(id: String) {
        fun show(page: ExtensionPageState) = updateExtensions { it.copy(pages = it.pages + (id to page)) }
        val installed = uiState?.extensions?.installedById(id)
        show(ExtensionPageState.Loading)
        lifecycleScope.launch {
            val content = runCatching { ExtensionPages.load(id, installed, coreClient) }
            show(content.fold({ ExtensionPageState.Ready(it) }, { ExtensionPageState.Failed(it.reason) }))
        }
    }

    private fun installExtension(item: ExtensionItem) {
        val store = item.store ?: return
        installVsix(store.id, store.displayName) { dest ->
            // Antes de bajar decenas de megas se mira si algo de ella sirve aquí.
            val details = ExtensionPages.loadDetails(store, installed = null, coreClient)
            if (!details.isUseful()) throw NotUsefulException(supportNote(details).orEmpty())
            OpenVsxClient.downloadVsix(store.downloadUrl, dest)
        }
    }

    /** Instala el paquete que [fetch] deja en el archivo que recibe. */
    private fun installVsix(id: String?, name: String, fetch: (File) -> Unit) {
        val current = uiState ?: return
        if (current.extensions.busyId != null) {
            uiState = controller.setStatusMessage(current, t("Espera a que termine la extensión anterior"))
            return
        }
        uiState = controller.setStatusMessage(
            controller.updateExtensions(current) { it.copy(busyId = id.orEmpty()) },
            t("Instalando {0}...", name),
        )
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val vsix = File.createTempFile("extension", ".vsix", cacheDir)
                try {
                    runCatching {
                        fetch(vsix)
                        val extension = coreClient.importVsixFile(vsix.absolutePath, extensionStorageDir.absolutePath)
                        extension to coreClient.loadInstalledExtensions(extensionStorageDir.absolutePath)
                    }
                } finally {
                    vsix.delete()
                }
            }
            val before = uiState ?: return@launch
            result.onSuccess { (extension, installed) ->
                SvgIconCache.clear()
                uiState = controller.extensionInstalled(before, extension, installed)
                activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
            }.onFailure { error ->
                updateExtensions { it.copy(busyId = null) }
                uiState = uiState?.let { controller.setStatusMessage(it, t("No se instaló {0}: {1}", name, error.reason)) }
                // La ficha explica por qué no sirve.
                if (error is NotUsefulException && id != null) extensionActions.open(id)
            }
        }
    }

    private class NotUsefulException(message: String) : IOException(message)

    private fun uninstallExtension(extension: CoreInstalledExtension) {
        if (uiState?.extensions?.busyId != null) return
        updateExtensions { it.copy(busyId = extension.id) }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { coreClient.uninstallExtension(extensionStorageDir.absolutePath, extension.slug) }
            }
            updateExtensions { it.copy(busyId = null) }
            val before = uiState ?: return@launch
            result.onSuccess { remaining ->
                var next = controller.updateInstalledExtensions(before, remaining)
                if (next.settings.colorTheme !in next.themesList) {
                    next = runCatching { controller.setThemeByName(next, if (before.theme.isDark) "Dark Modern" else "Light Modern") }.getOrDefault(next)
                }
                if (next.settings.iconTheme !in next.iconThemesList) next = controller.setIconThemeByName(next, "vs-seti")
                SvgIconCache.clear()
                uiState = controller.setStatusMessage(next, t("{0} desinstalada", extension.name))
                activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
            }.onFailure { error ->
                uiState = controller.setStatusMessage(before, t("No se pudo desinstalar {0}: {1}", extension.name, error.reason))
            }
        }
    }

    private fun hasHardwareKeyboard(cfg: Configuration = resources.configuration): Boolean =
        cfg.keyboard == Configuration.KEYBOARD_QWERTY &&
            cfg.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

    private fun resolveDocumentDisplayName(uri: Uri, fallback: String = "plugin.wasm"): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: fallback
    }

    private fun toggleBreakpointAsync(path: String, line0Based: Int) {
        termuxRpcExecutor.execute {
            runCatching {
                coreClient.toggleBreakpoint(path, line0Based)
                coreClient.listAllBreakpoints()
            }.onSuccess { all ->
                runOnUiThread {
                    val cur = uiState ?: return@runOnUiThread
                    uiState = controller.updateBreakpoints(cur, all)
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                }
            }
        }
    }

    private fun clearBreakpointsAsync() {
        termuxRpcExecutor.execute {
            runCatching {
                coreClient.clearBreakpoints(null)
                coreClient.listAllBreakpoints()
            }.onSuccess { all ->
                runOnUiThread {
                    val cur = uiState ?: return@runOnUiThread
                    uiState = controller.updateBreakpoints(cur, all)
                    activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
                }
            }
        }
    }

    private fun startDebugSessionAsync() {
        val current = uiState ?: return
        val tab = current.activeTab() ?: return
        val programPath = tab.path ?: run {
            uiState = controller.setStatusMessage(current, t("Guarda el archivo en disco antes de depurar"))
            return
        }
        val args = current.dapArgsInput
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.split(Regex("\\s+"))
            ?: emptyList()
        val cwd = current.workspaceRoot
        val langId = tab.languageId

        uiState = controller.setStatusMessage(
            controller.selectActivity(current, ActivitySection.RUN_DEBUG).copy(
                isSidebarVisible = true,
                isPanelVisible = true,
                activePanelTab = BottomPanelTab.DEBUG_CONSOLE,
            ),
            t("Iniciando sesión DAP para {0}...", langId),
        )

        termuxRpcExecutor.execute {
            val res = runCatching {
                coreClient.dapStartSession(langId, programPath, cwd, args)
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { snap ->
                    applyDapSnapshotOnUi(cur, snap, statusMsg = t("DAP activo ({0})", snap.state))
                    scheduleNextDapPoll(180L)
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message ?: t("Error iniciando DAP"))
                }
            }
        }
    }

    private fun runDapActionAsync(action: CoreDapAction) {
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.dapAction(action) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { snap ->
                    applyDapSnapshotOnUi(cur, snap)
                    if (snap.state == "terminated" || snap.state == "idle") {
                        cancelDapPoll()
                    } else {
                        scheduleNextDapPoll(150L)
                    }
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message ?: t("Error DAP"))
                }
            }
        }
    }

    private fun selectDapFrameAsync(frameId: Long) {
        termuxRpcExecutor.execute {
            val res = runCatching { coreClient.dapSelectFrame(frameId) }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { snap ->
                    applyDapSnapshotOnUi(cur, snap)
                    if (snap.state == "stopped" && cur.watchExpressions.isNotEmpty()) {
                        termuxRpcExecutor.execute { refreshWatchExpressionsOnWorker(cur.watchExpressions) }
                    }
                }
            }
        }
    }

    private fun evalDebugConsoleAsync() {
        val current = uiState ?: return
        val expr = current.debugConsoleInput.trim()
        if (expr.isEmpty()) return
        uiState = controller.updateDebugConsoleInput(current, "")
        termuxRpcExecutor.execute {
            val res = runCatching {
                coreClient.dapEvaluate(expr)
                coreClient.dapSnapshot()
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { snap ->
                    applyDapSnapshotOnUi(cur, snap)
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, "REPL DAP: ${err.reason}")
                }
            }
        }
    }

    private fun refreshWatchExpressionsOnWorker(expressions: List<String>) {
        if (expressions.isEmpty()) return
        val results = mutableMapOf<String, String>()
        for (expr in expressions) {
            val v = runCatching { coreClient.dapEvaluate(expr) }.getOrElse { err -> "<${err.message ?: "err"}>" }
            results[expr] = v
        }
        runOnUiThread {
            uiState?.let { cur ->
                uiState = controller.updateWatchValues(cur, results)
            }
        }
    }

    private fun applyDapSnapshotOnUi(
        current: WorkbenchUiState,
        snap: dev.valcode.ide.bridge.CoreDapSnapshot,
        statusMsg: String? = null,
    ) {
        var next = controller.updateDapSnapshot(current, snap)
        if (statusMsg != null) {
            next = controller.setStatusMessage(next, statusMsg)
        }
        if (snap.state == "stopped" && snap.activePath != null && snap.activeLine0Based != null) {
            val key = Triple(snap.activePath, snap.activeLine0Based, snap.stopReason)
            if (lastDapStopNavigated != key) {
                lastDapStopNavigated = key
                next = controller.jumpToFileLocation(next, snap.activePath, snap.activeLine0Based, 0)
                activeSurfaces.values.forEach { it.scrollToLine(snap.activeLine0Based) }
                if (next.watchExpressions.isNotEmpty()) {
                    val exprs = next.watchExpressions
                    termuxRpcExecutor.execute { refreshWatchExpressionsOnWorker(exprs) }
                }
            }
        } else if (snap.state != "stopped") {
            lastDapStopNavigated = null
        }
        uiState = next
        activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
    }

    private fun scheduleNextDapPoll(delayMs: Long) {
        if (!isActivityStarted) return
        dapPollTask?.cancel(false)
        dapPollTask = ptyPollerExecutor.schedule({
            if (!isActivityStarted) return@schedule
            val snap = runCatching { coreClient.dapSnapshot() }.getOrNull() ?: return@schedule
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                if (snap != cur.dapSnapshot) {
                    applyDapSnapshotOnUi(cur, snap)
                }
                if (snap.state in setOf("initializing", "running", "stopped") && isActivityStarted) {
                    scheduleNextDapPoll(if (snap.state == "running") 180L else 400L)
                }
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun cancelDapPoll() {
        dapPollTask?.cancel(false)
        dapPollTask = null
    }

    private fun uninstallWasmPluginAsync(pluginId: String) {
        marketplaceExecutor.execute {
            val res = runCatching {
                coreClient.uninstallWasmPlugin(wasmPluginsDir.absolutePath, pluginId)
            }
            runOnUiThread {
                val cur = uiState ?: return@runOnUiThread
                res.onSuccess { list ->
                    uiState = controller.updateWasmPlugins(
                        controller.setStatusMessage(cur, t("Plugin WASM eliminado: {0}", pluginId)),
                        list,
                    )
                }.onFailure { err ->
                    uiState = controller.setStatusMessage(cur, err.message ?: t("Error eliminando plugin"))
                }
            }
        }
    }

    private fun runWasmPluginAsync(pluginId: String, commandId: String) {
        val current = uiState ?: return
        val tab = current.activeTab() ?: run {
            uiState = controller.setStatusMessage(current, t("Abre un documento para ejecutar el plugin WASM"))
            return
        }
        val res = runCatching {
            coreClient.runWasmPluginOnDocument(tab.docId, pluginId, commandId)
        }
        res.onSuccess { out ->
            val meta = runCatching { coreClient.getDocumentMeta(tab.docId) }.getOrNull()
            val refreshed = if (meta != null) {
                current.copy(
                    primaryPane = current.primaryPane.copy(
                        tabs = current.primaryPane.tabs.map {
                            if (it.docId == meta.docId) it.copy(isDirty = meta.isDirty, version = it.version + 1) else it
                        },
                    ),
                    secondaryPane = current.secondaryPane?.let { sp ->
                        sp.copy(
                            tabs = sp.tabs.map {
                                if (it.docId == meta.docId) it.copy(isDirty = meta.isDirty, version = it.version + 1) else it
                            },
                        )
                    },
                    mutationTick = current.mutationTick + 1,
                )
            } else {
                current.copy(mutationTick = current.mutationTick + 1)
            }
            uiState = controller.setStatusMessage(refreshed, out.message)
            activeSurfaces.values.forEach { it.invalidateFrameFromExternalMutation() }
            syncDocLspSoon(tab.docId)
        }.onFailure { err ->
            uiState = controller.setStatusMessage(current, t("Error WASM: {0}", err.reason))
        }
    }

    private fun injectTouchText(text: String) {
        val surface = activeSurfaces[uiState?.focusedPaneId]?.takeIf { it.isAttachedToWindow } ?: return
        surface.requestEditorFocus()
        surface.dispatchCoreAction(CoreEditorAction.TypeText(text, SystemClock.uptimeMillis()))
    }

    private fun injectTouchMoveCursor(dir: CoreMoveDir) {
        val st = uiState ?: return
        val docId = st.activeTab()?.docId ?: return
        val surface = activeSurfaces[st.focusedPaneId]
        if (surface != null) {
            surface.dispatchCoreAction(buildMoveCursorAction(dir))
        } else {
            coreClient.applyAction(docId, buildMoveCursorAction(dir))
        }
        uiState = (uiState ?: st).let { it.copy(mutationTick = it.mutationTick + 1) }
    }

    private fun showTouchKeyboard() {
        val st = uiState ?: return
        activeSurfaces[st.focusedPaneId]?.showSoftKeyboard()
    }

    private fun handleOpenSdcard() =
        openLocalFolder(Environment.getExternalStorageDirectory().absolutePath)

    private fun pickFolder() {
        runCatching { folderPickerLauncher.launch(null) }
            .onFailure { showStatus(t("Este equipo no tiene selector de carpetas. Usa «Abrir todo /sdcard»")) }
    }

    private fun openPickedFolder(uri: Uri) {
        val path = realPathOf(uri)
        when {
            path == null ->
                showStatus(t("Esa carpeta no está en el equipo. Elige una del almacenamiento interno o la tarjeta SD"))
            !isTermuxPath(path) -> openLocalFolder(path)
            uiState?.agentStatus?.connected == true -> openTermuxFolderAsync(path)
            else -> {
                val pending = pendingTermuxSession ?: PendingTermuxSession(path, listOf(path), emptyList())
                pendingTermuxSession = pending.copy(workspaceRoot = path, expandedDirs = listOf(path))
                connectTermuxAsync()
            }
        }
    }

    private fun openLocalFolder(path: String) {
        pendingStorageRoot = path
        if (hasAllFilesPermission()) {
            openPendingStorageRoot()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val forThisApp = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            )
            // Algunos fabricantes solo traen la lista general de apps.
            val opened = listOf(forThisApp, Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                .any { runCatching { startActivity(it) }.isSuccess }
            if (!opened) {
                pendingStorageRoot = null
                showStatus(t("Concede «Acceso a todos los archivos» a ValCode en los Ajustes de Android"))
            }
        } else {
            legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun openPendingStorageRoot() {
        val root = pendingStorageRoot ?: return
        pendingStorageRoot = null
        val state = uiState ?: return
        if (!File(root).canRead()) {
            showStatus(t("Android no deja leer {0}", File(root).name))
            return
        }
        forgetPendingTermuxWorkspace()
        uiState = controller.openWorkspaceRoot(state, root)
        refreshGitStatusAsync()
    }

    private fun hasAllFilesPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
}
