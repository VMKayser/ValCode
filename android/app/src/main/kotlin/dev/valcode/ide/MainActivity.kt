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
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.EditorSurfaceView
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.KeyMatchResult
import dev.valcode.ide.ui.editor.KeyStroke
import dev.valcode.ide.ui.editor.KeybindingEngine
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchShell
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import dev.valcode.ide.workspace.SampleWorkspaceSeeder
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var coreClient: NativeValCodeCoreClient
    private lateinit var controller: WorkbenchController
    private var uiState by mutableStateOf<WorkbenchUiState?>(null)
    private val activeSurfaces = mutableMapOf<Int, EditorSurfaceView>()
    private val globalKeybindings = KeybindingEngine()
    private var pendingSdcardSwitch = false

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
        uiState = controller.initialState(starterWorkspace, globalSettings)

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
                    onTogglePanel = { uiState = controller.togglePanel(state) },
                    onSelectPanelTab = { tab -> uiState = controller.selectPanelTab(state, tab) },
                    onOpenFile = { path -> uiState = controller.openFile(state, path) },
                    onToggleDir = { dir -> uiState = controller.toggleDirectory(state, dir) },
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
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activeSurfaces.values.forEach { it.resumeTimersIfFocused() }
        if (pendingSdcardSwitch && hasAllFilesPermission()) {
            pendingSdcardSwitch = false
            uiState?.let {
                uiState = controller.openWorkspaceRoot(it, Environment.getExternalStorageDirectory().absolutePath)
            }
        }
    }

    override fun onStop() {
        // Rule R-05: pause cursor blink & timers cleanly when backgrounded
        activeSurfaces.values.forEach { it.pauseTimers() }
        super.onStop()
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
