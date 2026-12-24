package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import dev.valcode.ide.bridge.CoreDapAction
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreFindMove
import dev.valcode.ide.bridge.CoreFindQuery
import dev.valcode.ide.bridge.CoreFindStatus
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.bridge.CoreSettingValue
import dev.valcode.ide.bridge.CoreSettingsProblem
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.EditorScrollMemory
import dev.valcode.ide.ui.editor.EditorSurfaceView
import dev.valcode.ide.ui.editor.InputMode
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.SuggestController
import dev.valcode.ide.ui.editor.SuggestPopup
import dev.valcode.ide.ui.editor.TouchAccessoryBar
import dev.valcode.ide.ui.icons.FileIcon
import dev.valcode.ide.ui.icons.FileNameAndFolder
import dev.valcode.ide.ui.overlays.WorkbenchOverlayHost
import dev.valcode.ide.ui.terminal.TerminalActions
import dev.valcode.ide.ui.terminal.TerminalPanelView
import dev.valcode.ide.ui.terminal.TerminalToolbar
import java.util.concurrent.Executor
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkbenchShell(
    state: WorkbenchUiState,
    coreClient: ValCodeCoreClient,
    /** Donde se espera a los servidores de lenguaje. */
    languageWorker: Executor,
    onRegisterSurface: (Int, EditorSurfaceView) -> Unit,
    onToggleTheme: () -> Unit,
    onSelectTheme: (String) -> Unit,
    onPreviewTheme: (String?) -> Unit,
    onSelectActivity: (ActivitySection) -> Unit,
    onToggleSidebar: () -> Unit,
    onResizeSidebar: (Float) -> Unit,
    onTogglePanel: () -> Unit,
    onSelectPanelTab: (BottomPanelTab) -> Unit,
    explorer: ExplorerActions,
    extensions: ExtensionActions,
    onSelectTab: (paneId: Int, docId: Long) -> Unit,
    onCloseTab: (paneId: Int, docId: Long) -> Unit,
    onToggleSplit: () -> Unit,
    onFocusPane: (Int) -> Unit,
    onKeyCommand: (KeyCommand) -> Unit,
    onChordHint: (String?) -> Unit,
    onViewportUpdated: (paneId: Int, docId: Long, version: Long, line: Int, col: Int, symbol: String?, find: CoreFindStatus) -> Unit,
    onFindQueryChange: (Int, CoreFindQuery) -> Unit,
    onFindStep: (Int, CoreFindMove) -> Unit,
    onFocusTaken: () -> Unit,
    onReplaceQueryChange: (Int, String) -> Unit,
    onReplaceAction: (Int, Boolean) -> Unit,
    onCloseFind: (Int) -> Unit,
    onOpenQuickOpen: () -> Unit,
    onQuickInputChange: (String) -> Unit,
    onOpenCommandPalette: () -> Unit,
    onContextMenu: (Float, Float) -> Unit,
    onDismissOverlay: () -> Unit,
    onImportVsix: () -> Unit,
    onToggleMinimap: () -> Unit,
    onAdjustFontSize: (Int) -> Unit,
    onChangeSetting: (key: String, value: CoreSettingValue?, inWorkspace: Boolean) -> Unit,
    onOpenSettingsFile: (inWorkspace: Boolean) -> Unit,
    /** El `settings.json` mal escrito del que hay que avisar. */
    settingsNotice: CoreSettingsProblem?,
    onOpenSettingsProblem: (CoreSettingsProblem) -> Unit,
    onCloseSettingsNotice: () -> Unit,
    onSettingsFound: () -> Unit,
    onNewSnippetFile: (inWorkspace: Boolean) -> Unit,
    onCreateSnippetFile: (languageId: String, name: String, inWorkspace: Boolean) -> Unit,
    terminal: TerminalActions,
    onRequestTermuxPermission: () -> Unit,
    onCopyTermuxSetup: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onSelectTerminalTab: (Int) -> Unit,
    onShowTermuxSetup: (Boolean) -> Unit,
    onCloseTerminalTab: (Int) -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onResizePty: (Int, Int) -> Unit,
    onTerminalFocusChanged: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleSearchCaseSensitive: () -> Unit,
    onRunGlobalSearch: () -> Unit,
    onJumpToLocation: (path: String, line0Based: Int, colUtf16: Int) -> Unit,
    onRefreshGit: () -> Unit,
    onGitCommitMessageChange: (String) -> Unit,
    onGitStageFile: (String) -> Unit,
    onGitUnstageFile: (String) -> Unit,
    onGitDiscardFile: (String) -> Unit,
    onGitCommit: () -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onChangeIndentation: (CoreEditorAction) -> Unit,
    onPickIndentSize: (insertSpaces: Boolean) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onInstallLanguageTool: (String) -> Unit,
    onToggleBreakpoint: (path: String, line0Based: Int) -> Unit,
    onStartDebug: () -> Unit,
    onDapAction: (CoreDapAction) -> Unit,
    onSelectDapFrame: (Long) -> Unit,
    onDapArgsChange: (String) -> Unit,
    onAddWatchExpr: (String) -> Unit,
    onRemoveWatchExpr: (String) -> Unit,
    onDebugConsoleInputChange: (String) -> Unit,
    onRunDebugConsoleEval: () -> Unit,
    onClearBreakpoints: () -> Unit,
    onSelectIconTheme: (String) -> Unit,
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit,
    onCycleInputMode: () -> Unit,
    onTouchInsertText: (String) -> Unit,
    onEscape: () -> Unit,
    onTouchMoveCursor: (CoreMoveDir) -> Unit,
    onTouchShowKeyboard: () -> Unit,
    onSelectTopMenu: (TopMenuCategory?) -> Unit = {},
    onExitZenMode: () -> Unit = {},
    onNavigateBack: () -> Unit = {},
    onNavigateForward: () -> Unit = {},
    onOpenGoToLine: () -> Unit = {},
    onGoToLine: (Int, Int) -> Unit = { _, _ -> },
    onGoToSymbolJump: (Int, Int) -> Unit = { _, _ -> },
    onDeleteEntry: (path: String, isDir: Boolean) -> Unit = { _, _ -> },
    onToggleStickyScroll: () -> Unit = {},
    onToggleAutoSave: () -> Unit = {},
    onOpenKeybindings: () -> Unit = {},
    onResizeBottomPanel: (Float) -> Unit = {},
    onToggleMaximizeBottomPanel: () -> Unit = {},
    onCopyTerminalText: (String) -> Unit = {},
    onReadClipboardText: () -> String = { "" },
    onWindowLayout: (sidebarAsDrawer: Boolean) -> Unit = {},
    isTerminalFocused: Boolean = false,
    onSaveAndClose: (WorkbenchOverlay.ConfirmCloseDialog) -> Unit = {},
    onDiscardAndClose: (WorkbenchOverlay.ConfirmCloseDialog) -> Unit = {},
    onSaveAs: (WorkbenchOverlay.SaveAsDialog, String) -> Unit = { _, _ -> },
    onResolveConflict: (docId: Long, keepMine: Boolean) -> Unit = { _, _ -> },
) {
    val colors = ValCodeTheme.colors
    val density = LocalDensity.current.density
    val topMenuAnchors = remember { mutableStateMapOf<TopMenuCategory, Float>() }
    val touch = state.effectiveInputMode == InputMode.TOUCH

    // safeDrawing = barras del sistema + recorte de cámara + teclado en pantalla. Con la app de
    // borde a borde, adjustResize no encoge la ventana: sin esto el teclado tapaba el código, la
    // terminal y la barra táctil.
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.titleBarBg)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val keyboardOpen = WindowInsets.isImeVisible
        var panelHasFocus by remember { mutableStateOf(false) }
        val typingInPanel = state.isPanelVisible && !state.isZenMode &&
            (panelHasFocus || isTerminalFocused || state.pendingFocus == FocusTarget.TERMINAL)
        val layout = remember(maxWidth, maxHeight, touch, keyboardOpen, typingInPanel) {
            WorkbenchLayout.resolve(maxWidth.value, maxHeight.value, touch, keyboardOpen, typingInPanel)
        }
        LaunchedEffect(layout.sidebarAsDrawer) { onWindowLayout(layout.sidebarAsDrawer) }
        val scrollMemory = remember { EditorScrollMemory() }
        val isSplit = state.secondaryPane != null
        LaunchedEffect(isSplit) { if (!isSplit) scrollMemory.mergePane(from = 2, into = 1) }
        // Hasta que el estado se entere del cambio de ancho no se dibuja la barra: evita que el
        // cajón aparezca abierto un instante al girar.
        val sidebarVisible = state.isSidebarVisible && !state.isZenMode &&
            state.sidebarIsDrawer == layout.sidebarAsDrawer

        val activityBar = @Composable {
            ActivityBar(
                active = state.activeActivity,
                onSelect = onSelectActivity,
                touch = touch,
                onKeyCommand = onKeyCommand,
            )
        }
        val sideBar = @Composable { modifier: Modifier ->
            SideBar(
                modifier = modifier,
                state = state,
                touch = touch,
                coreClient = coreClient,
                explorer = explorer,
                extensions = extensions,
                onFocusTaken = onFocusTaken,
                onSearchQueryChange = onSearchQueryChange,
                onToggleSearchCaseSensitive = onToggleSearchCaseSensitive,
                onRunGlobalSearch = onRunGlobalSearch,
                onJumpToLocation = onJumpToLocation,
                onRefreshGit = onRefreshGit,
                onGitCommitMessageChange = onGitCommitMessageChange,
                onGitStageFile = onGitStageFile,
                onGitUnstageFile = onGitUnstageFile,
                onGitDiscardFile = onGitDiscardFile,
                onGitCommit = onGitCommit,
                onInstallLanguageTool = onInstallLanguageTool,
                onStartDebug = onStartDebug,
                onDapAction = onDapAction,
                onSelectDapFrame = onSelectDapFrame,
                onDapArgsChange = onDapArgsChange,
                onAddWatchExpr = onAddWatchExpr,
                onRemoveWatchExpr = onRemoveWatchExpr,
                onClearBreakpoints = onClearBreakpoints,
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            if (layout.showTitleBar) TitleBar(
                state = state,
                layout = layout,
                onSelectTopMenu = onSelectTopMenu,
                onRegisterMenuAnchorX = { cat, x -> topMenuAnchors[cat] = x },
                onNavigateBack = onNavigateBack,
                onNavigateForward = onNavigateForward,
                onOpenQuickOpen = onOpenQuickOpen,
                onOpenCommandPalette = onOpenCommandPalette,
                onExitZenMode = onExitZenMode,
                onToggleSplit = onToggleSplit,
                onToggleSidebar = onToggleSidebar,
                onTogglePanel = onTogglePanel,
                onToggleTheme = onToggleTheme,
            )
            if (layout.showTitleBar) HorizontalDividerLine(colors.titleBarBorder)

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (!state.isZenMode && !layout.activityBarInDrawer) {
                        activityBar()
                        VerticalDividerLine(colors.activityBarBorder)
                    }

                    if (sidebarVisible && !layout.sidebarAsDrawer) {
                        sideBar(Modifier.width(state.sidebarWidthDp.dp))
                        // 1dp visual border + 16dp invisible drag sash for comfortable resizing
                        Box(
                            modifier = Modifier
                                .width(8.dp)
                                .fillMaxHeight()
                                .draggable(
                                    orientation = Orientation.Horizontal,
                                    state = rememberDraggableState { deltaPx ->
                                        onResizeSidebar(deltaPx / density)
                                    },
                                ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(colors.sideBarBorder),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(colors.editorBg),
                    ) {
                        SplitEditorArea(
                            stacked = layout.stackSplitEditors,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            primary = { paneModifier -> EditorPaneColumn(
                                pane = state.primaryPane,
                                isFocused = state.focusedPaneId == 1,
                                hasSecondary = state.secondaryPane != null,
                                state = state,
                                layout = layout,
                                coreClient = coreClient,
                                modifier = paneModifier,
                                onRegisterSurface = { onRegisterSurface(1, it) },
                                onSelectTab = { onSelectTab(1, it) },
                                onCloseTab = { onCloseTab(1, it) },
                                onToggleSplit = onToggleSplit,
                                onFocusPane = { onFocusPane(1) },
                                onKeyCommand = onKeyCommand,
                                onChordHint = onChordHint,
                                onViewportUpdated = { doc, ver, line, col, symbol, find ->
                                    onViewportUpdated(1, doc, ver, line, col, symbol, find)
                                },
                                onFindQueryChange = { onFindQueryChange(1, it) },
                                onFindStep = { onFindStep(1, it) },
                                onFocusTaken = onFocusTaken,
                                scrollMemory = scrollMemory, languageWorker = languageWorker,
                                onReplaceQueryChange = { onReplaceQueryChange(1, it) },
                                onReplaceAction = { onReplaceAction(1, it) },
                                onCloseFind = { onCloseFind(1) },
                                onContextMenu = onContextMenu,
                                onAdjustFontSize = onAdjustFontSize,
                                onToggleBreakpoint = onToggleBreakpoint,
                                onChangeSetting = onChangeSetting,
                                onOpenSettingsFile = onOpenSettingsFile,
                                onSettingsFound = onSettingsFound,
                                extensions = extensions,
                            ) },
                            secondary = state.secondaryPane?.let { secPane -> { paneModifier ->
                                EditorPaneColumn(
                                    pane = secPane,
                                    isFocused = state.focusedPaneId == 2,
                                    hasSecondary = true,
                                    state = state,
                                    layout = layout,
                                    coreClient = coreClient,
                                    modifier = paneModifier,
                                    onRegisterSurface = { onRegisterSurface(2, it) },
                                    onSelectTab = { onSelectTab(2, it) },
                                    onCloseTab = { onCloseTab(2, it) },
                                    onToggleSplit = onToggleSplit,
                                    onFocusPane = { onFocusPane(2) },
                                    onKeyCommand = onKeyCommand,
                                    onChordHint = onChordHint,
                                    onViewportUpdated = { doc, ver, line, col, symbol, find ->
                                        onViewportUpdated(2, doc, ver, line, col, symbol, find)
                                    },
                                    onFindQueryChange = { onFindQueryChange(2, it) },
                                    onFindStep = { onFindStep(2, it) },
                                    onFocusTaken = onFocusTaken,
                                    scrollMemory = scrollMemory, languageWorker = languageWorker,
                                    onReplaceQueryChange = { onReplaceQueryChange(2, it) },
                                    onReplaceAction = { onReplaceAction(2, it) },
                                    onCloseFind = { onCloseFind(2) },
                                    onContextMenu = onContextMenu,
                                    onAdjustFontSize = onAdjustFontSize,
                                    onToggleBreakpoint = onToggleBreakpoint,
                                    onChangeSetting = onChangeSetting,
                                    onOpenSettingsFile = onOpenSettingsFile,
                                    onSettingsFound = onSettingsFound,
                                    extensions = extensions,
                                )
                            } },
                        )

                        if (state.isPanelVisible && !state.isZenMode && layout.panelSpace != PanelSpace.NONE) {
                            if (layout.panelSpace != PanelSpace.SHARED) HorizontalDividerLine(colors.panelBorder) else Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .draggable(
                                        orientation = Orientation.Vertical,
                                        state = rememberDraggableState { deltaPx ->
                                            onResizeBottomPanel(deltaPx / density)
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(colors.panelBorder),
                                )
                                Box(
                                    modifier = Modifier
                                        .width(36.dp)
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(colors.widgetBorder),
                                )
                            }
                            BottomPanel(
                                state = state,
                                layout = layout,
                                onFocusChanged = { panelHasFocus = it },
                                onFocusTaken = onFocusTaken,
                                onSelectTab = onSelectPanelTab,
                                onClose = onTogglePanel,
                                onToggleMaximize = onToggleMaximizeBottomPanel,
                                terminal = terminal,
                                onRequestTermuxPermission = onRequestTermuxPermission,
                                onCopyTermuxSetup = onCopyTermuxSetup,
                                onOpenTermuxApp = onOpenTermuxApp,
                                onOpenBatterySettings = onOpenBatterySettings,
                                onSelectTerminalTab = onSelectTerminalTab,
                                onShowTermuxSetup = onShowTermuxSetup,
                                onCloseTerminalTab = onCloseTerminalTab,
                                onSendPtyBytes = onSendPtyBytes,
                                onResizePty = onResizePty,
                                onTerminalFocusChanged = onTerminalFocusChanged,
                                onCopyTerminalText = onCopyTerminalText,
                                onReadClipboardText = onReadClipboardText,
                                onJumpToLocation = onJumpToLocation,
                                onDebugConsoleInputChange = onDebugConsoleInputChange,
                                onRunDebugConsoleEval = onRunDebugConsoleEval,
                            )
                        }
                    }
                }
                if (sidebarVisible && layout.sidebarAsDrawer) {
                    SidebarDrawer(
                        widthDp = layout.drawerWidthDp,
                        onDismiss = onToggleSidebar,
                        activityBar = if (layout.activityBarInDrawer) activityBar else null,
                        sideBar = sideBar,
                    )
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    if (settingsNotice != null) SettingsNotice(settingsNotice, touch, onOpenSettingsProblem, onCloseSettingsNotice)
                    StatusToast(
                        message = state.statusMessage,
                        enabled = layout.compactChrome || !layout.showStatusBar,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                }
            }

            // La terminal tiene sus propias teclas; esta barra escribe en el editor.
            val editorTakesKeys = state.activeTab() != null && !isTerminalFocused &&
                state.overlay == WorkbenchOverlay.None &&
                !(sidebarVisible && layout.sidebarAsDrawer)
            if (touch && !state.isZenMode && editorTakesKeys) {
                TouchAccessoryBar(
                    onInsertText = onTouchInsertText,
                    onMoveCursor = onTouchMoveCursor,
                    onKeyCommand = onKeyCommand,
                    onToggleKeyboard = onTouchShowKeyboard,
                    onEscape = onEscape,
                )
            }

            if (!state.isZenMode && layout.showStatusBar) {
                HorizontalDividerLine(colors.statusBarBorder)
                StatusBar(
                    state = state,
                    compact = layout.compactChrome,
                    onOpenTerminal = { onSelectPanelTab(BottomPanelTab.TERMINAL) },
                    onOpenProblems = { onSelectPanelTab(BottomPanelTab.PROBLEMS) },
                    onOpenSourceControl = { onSelectActivity(ActivitySection.SOURCE_CONTROL) },
                    onOpenRunDebug = { onSelectActivity(ActivitySection.RUN_DEBUG) },
                    onOpenLanguagePicker = onOpenLanguagePicker,
                    onOpenIndentation = { onKeyCommand(KeyCommand.CHANGE_INDENTATION) },
                    onCycleInputMode = onCycleInputMode,
                    onOpenGoToLine = onOpenGoToLine,
                )
            }
        }

        state.activeTopMenu?.let { openCategory ->
            TopMenuDropdownOverlay(
                category = openCategory,
                anchorRootX = topMenuAnchors[openCategory] ?: 0f,
                topOffsetDp = if (layout.showTitleBar) layout.titleBarHeightDp else 0,
                compact = layout.compactChrome,
                touch = touch,
                state = state,
                onSelectCategory = onSelectTopMenu,
                onOpenFolder = explorer.openFolder,
                onDismiss = { onSelectTopMenu(null) },
                onExecuteCommand = onKeyCommand,
                onOpenSdcard = explorer.openSdcard,
                onOpenTermuxHome = explorer.openTermuxHome,
                onToggleAutoSave = onToggleAutoSave,
                onToggleMinimap = onToggleMinimap,
                onToggleStickyScroll = onToggleStickyScroll,
                onConnectTermux = terminal.connectTermux,
                onDisconnectTermux = terminal.disconnectTermux,
                onProbeTermuxTools = terminal.probeTools,
                onClearTerminal = terminal.clear,
            )
        }

        WorkbenchOverlayHost(
            overlay = state.overlay,
            touch = touch,
            cursorLine = state.cursorLine,
            cursorCol = state.cursorCol,
            colorTheme = state.settings.colorTheme,
            iconTheme = state.settings.iconTheme,
            onPreviewTheme = onPreviewTheme,
            onSelectTheme = onSelectTheme,
            onSelectIconTheme = onSelectIconTheme,
            languages = state.languages,
            wasmPlugins = state.wasmPlugins,
            engineInfo = state.engineInfo,
            themesCount = state.themesList.size,
            installedExtensionsCount = state.extensions.installed.size,
            onDismiss = onDismissOverlay,
            onQuickInputChange = onQuickInputChange,
            onOpenFile = { explorer.openFile(it, true) },
            onExecuteCommand = onKeyCommand,
            onImportVsixRequested = onImportVsix,
            onToggleMinimap = onToggleMinimap,
            onToggleStickyScroll = onToggleStickyScroll,
            onToggleAutoSave = onToggleAutoSave,
            onDeleteEntry = onDeleteEntry,
            onSelectLanguage = onSelectLanguage,
            indentSize = state.activeTab()?.tabSize ?: state.settings.tabSize,
            onChangeIndentation = onChangeIndentation,
            onPickIndentSize = onPickIndentSize,
            onNewSnippetFile = onNewSnippetFile,
            onCreateSnippetFile = onCreateSnippetFile,
            onRefreshGit = onRefreshGit,
            onCycleInputMode = onCycleInputMode,
            onRunWasmPlugin = onRunWasmPlugin,
            onGoToLine = onGoToLine,
            onGoToSymbolJump = onGoToSymbolJump,
            onSaveAndClose = onSaveAndClose,
            onDiscardAndClose = onDiscardAndClose,
            onSaveAs = onSaveAs,
            onResolveConflict = onResolveConflict,
        )
    }
}

/** Dos editores uno al lado del otro, o uno sobre otro cuando a lo ancho no entran. */
@Composable
private fun SplitEditorArea(
    stacked: Boolean,
    modifier: Modifier,
    primary: @Composable (Modifier) -> Unit,
    secondary: (@Composable (Modifier) -> Unit)?,
) {
    if (stacked) {
        Column(modifier) {
            primary(Modifier.weight(1f).fillMaxWidth())
            if (secondary != null) {
                HorizontalDividerLine()
                secondary(Modifier.weight(1f).fillMaxWidth())
            }
        }
    } else {
        Row(modifier) {
            primary(Modifier.weight(1f).fillMaxHeight())
            if (secondary != null) {
                VerticalDividerLine(ValCodeTheme.colors.widgetBorder)
                secondary(Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

/** Mensajes de estado cuando la barra inferior no tiene sitio para ellos. Se va solo. */
@Composable
private fun StatusToast(message: String?, enabled: Boolean, modifier: Modifier) {
    val colors = ValCodeTheme.colors
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(message) {
        visible = !message.isNullOrBlank()
        delay(4_000)
        visible = false
    }
    // El plazo corre aunque se vea en la barra de estado: al abrir el teclado no reaparece un aviso viejo.
    if (!enabled || !visible || message == null) return
    Text(
        text = message,
        color = colors.editorFg,
        fontSize = 12.5.sp,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .padding(12.dp)
            .widthIn(max = 480.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.panelBg)
            .border(1.dp, colors.widgetBorder, RoundedCornerShape(6.dp))
            .clickable(onClickLabel = "Cerrar aviso") { visible = false }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

/** Un `settings.json` que no se entiende del todo: qué dice y dónde. Se queda hasta arreglarlo o cerrarlo. */
@Composable
private fun SettingsNotice(problem: CoreSettingsProblem, touch: Boolean, onOpen: (CoreSettingsProblem) -> Unit, onClose: () -> Unit) {
    val colors = ValCodeTheme.colors
    val file = if (problem.inWorkspace) "La configuración del proyecto" else "Tu configuración"
    Column(
        modifier = Modifier
            .padding(12.dp)
            .widthIn(max = 440.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.quickInputBg)
            .border(1.dp, colors.widgetBorder, RoundedCornerShape(6.dp))
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(start = 12.dp, top = if (touch) 2.dp else 6.dp, end = 2.dp)) {
            CodiconGlyph(Codicons.WARNING, colors.warningFg, size = 16.sp, modifier = Modifier.padding(top = if (touch) 10.dp else 3.dp))
            Text(
                "$file (settings.json) tiene un error en la línea ${problem.line}: ${problem.message} Se aplica solo lo que se entiende.",
                color = colors.editorFg,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.weight(1f).padding(start = 10.dp, top = if (touch) 9.dp else 2.dp),
            )
            IconAction(Codicons.CLOSE, "Cerrar aviso", if (touch) 38.dp else 24.dp, colors.editorFg, onClose)
        }
        Box(Modifier.align(Alignment.End).padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 10.dp)) {
            SmallButton("Abrir settings.json", touch) { onOpen(problem) }
        }
    }
}

/** Barra lateral por encima del editor; tocar fuera la cierra. */
@Composable
private fun SidebarDrawer(
    widthDp: Float,
    onDismiss: () -> Unit,
    activityBar: (@Composable () -> Unit)?,
    sideBar: @Composable (Modifier) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .width(widthDp.dp)
                // Los huecos del cajón no deben contar como tocar fuera.
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            if (activityBar != null) {
                activityBar()
                VerticalDividerLine(ValCodeTheme.colors.activityBarBorder)
            }
            sideBar(Modifier.weight(1f))
            VerticalDividerLine(ValCodeTheme.colors.sideBarBorder)
        }
    }
}

@Composable
private fun TitleBar(
    state: WorkbenchUiState,
    layout: WorkbenchLayout,
    onSelectTopMenu: (TopMenuCategory?) -> Unit,
    onRegisterMenuAnchorX: (TopMenuCategory, Float) -> Unit,
    onNavigateBack: () -> Unit,
    onNavigateForward: () -> Unit,
    onOpenQuickOpen: () -> Unit,
    onOpenCommandPalette: () -> Unit,
    onExitZenMode: () -> Unit,
    onToggleSplit: () -> Unit,
    onToggleSidebar: () -> Unit,
    onTogglePanel: () -> Unit,
    onToggleTheme: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val workspaceName = state.workspaceRoot.substringAfterLast('/').ifEmpty { "ValCode" }
    val canBack = state.navBackStack.isNotEmpty()
    val canForward = state.navForwardStack.isNotEmpty()

    val iconSize = if (layout.titleBarHeightDp >= 44) 38.dp else 26.dp
    if (layout.compactChrome) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(layout.titleBarHeightDp.dp)
                .background(colors.titleBarBg)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!state.isZenMode) {
                TitleActionIcon(Codicons.MENU, "Barra lateral", iconSize, onToggleSidebar)
            }
            CommandCenterBox(
                label = workspaceName,
                onClick = onOpenQuickOpen,
                modifier = Modifier.weight(1f).height(30.dp).padding(horizontal = 4.dp),
            )
            if (state.isZenMode) {
                ExitZenButton(onExitZenMode)
            } else {
                TitleActionIcon(Codicons.LAYOUT_PANEL, "Panel inferior", iconSize, onTogglePanel)
                TitleActionIcon(Codicons.ELLIPSIS, "Menú", iconSize) { onSelectTopMenu(TopMenuCategory.FILE) }
            }
        }
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(layout.titleBarHeightDp.dp)
            .background(colors.titleBarBg)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleActionIcon(Codicons.MENU, "Paleta de comandos", iconSize, onOpenCommandPalette)
        Spacer(Modifier.width(4.dp))
        TopMenuBarStrip(
            activeCategory = state.activeTopMenu,
            onSelectCategory = onSelectTopMenu,
            onRegisterAnchorX = onRegisterMenuAnchorX,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(4.dp))
                .clickable(enabled = canBack, onClick = onNavigateBack),
            contentAlignment = Alignment.Center,
        ) {
            CodiconGlyph(
                Codicons.ARROW_LEFT,
                if (canBack) colors.titleBarFg else colors.activityBarInactiveFg,
                size = 13.sp,
            )
        }
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(4.dp))
                .clickable(enabled = canForward, onClick = onNavigateForward),
            contentAlignment = Alignment.Center,
        ) {
            CodiconGlyph(
                Codicons.ARROW_RIGHT,
                if (canForward) colors.titleBarFg else colors.activityBarInactiveFg,
                size = 13.sp,
            )
        }
        Spacer(Modifier.width(6.dp))

        CommandCenterBox(
            label = "$workspaceName (Ctrl+P)",
            onClick = onOpenQuickOpen,
            modifier = Modifier.widthIn(min = 140.dp, max = 230.dp).height(24.dp),
        )

        Spacer(Modifier.width(8.dp))
        if (state.isZenMode) {
            ExitZenButton(onExitZenMode)
            Spacer(Modifier.width(6.dp))
        }

        TitleActionIcon(Codicons.SPLIT_HORIZONTAL, "Dividir editor", iconSize, onToggleSplit)
        Spacer(Modifier.width(4.dp))
        TitleActionIcon(Codicons.LAYOUT_SIDEBAR_LEFT, "Barra lateral", iconSize, onToggleSidebar)
        Spacer(Modifier.width(4.dp))
        TitleActionIcon(Codicons.LAYOUT_PANEL, "Panel inferior", iconSize, onTogglePanel)
        Spacer(Modifier.width(4.dp))
        TitleActionIcon(Codicons.COLOR_MODE, "Cambiar tema claro u oscuro", iconSize, onToggleTheme)
    }
}

@Composable
private fun CommandCenterBox(label: String, onClick: () -> Unit, modifier: Modifier) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(colors.inputBg)
            .border(1.dp, colors.inputBorder, RoundedCornerShape(5.dp))
            .clickable(onClickLabel = "Buscar archivo", onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CodiconGlyph(Codicons.SEARCH, colors.activityBarInactiveFg, size = 12.sp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = colors.titleBarFg,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ExitZenButton(onExitZenMode: () -> Unit) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(colors.buttonBg)
            .clickable(onClick = onExitZenMode)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text("Salir Zen", color = colors.buttonFg, fontSize = 10.5.sp)
    }
}

@Composable
private fun TitleActionIcon(glyph: String, description: String, size: Dp = 26.dp, onClick: () -> Unit) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(4.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        CodiconGlyph(glyph, colors.titleBarFg, size = 15.sp)
    }
}

@Composable
private fun ActivityBar(
    active: ActivitySection,
    onSelect: (ActivitySection) -> Unit,
    touch: Boolean,
    onKeyCommand: (KeyCommand) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val items = listOf(
        ActivitySection.EXPLORER to Codicons.FILES,
        ActivitySection.SEARCH to Codicons.SEARCH,
        ActivitySection.SOURCE_CONTROL to Codicons.SOURCE_CONTROL,
        ActivitySection.RUN_DEBUG to Codicons.DEBUG_ALT,
        ActivitySection.LANGUAGES to Codicons.EXTENSIONS,
    )

    Column(
        modifier = Modifier
            .width(48.dp)
            .fillMaxHeight()
            .background(colors.activityBarBg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items.forEach { (section, glyph) ->
            val selected = section == active
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable { onSelect(section) },
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(colors.activityBarActiveBorder),
                    )
                }
                CodiconGlyph(
                    glyph = glyph,
                    tint = if (selected) colors.activityBarFg else colors.activityBarInactiveFg,
                    size = 21.sp,
                )
            }
        }

        Spacer(Modifier.weight(1f))

        var isMenuOpen by remember { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clickable(role = Role.Button) { isMenuOpen = true }
                .semantics { contentDescription = "Administrar" },
            contentAlignment = Alignment.Center,
        ) {
            CodiconGlyph(Codicons.SETTINGS_GEAR, colors.activityBarInactiveFg, size = 20.sp)
            if (isMenuOpen) {
                fun entry(label: String, shortcut: String, command: KeyCommand) =
                    TopMenuEntry.Action(label, shortcut) { onKeyCommand(command) }
                val entries = listOf(
                    entry("Paleta de comandos...", "Ctrl+Shift+P", KeyCommand.COMMAND_PALETTE),
                    TopMenuEntry.Divider,
                    entry("Configuración", "Ctrl+,", KeyCommand.OPEN_SETTINGS),
                    entry("Extensiones", "Ctrl+Shift+X", KeyCommand.SHOW_EXTENSIONS),
                    entry("Métodos abreviados de teclado", "Ctrl+K Ctrl+S", KeyCommand.OPEN_KEYBINDINGS),
                    TopMenuEntry.Divider,
                    entry("Tema de color", "Ctrl+K Ctrl+T", KeyCommand.OPEN_THEME_PICKER),
                    entry("Tema de icono de archivo", "", KeyCommand.OPEN_ICON_THEME_PICKER),
                )
                val barWidth = with(LocalDensity.current) { 48.dp.toPx() }
                PointerMenu(Offset(barWidth, 0f), entries, touch) { isMenuOpen = false }
            }
        }
    }
}

@Composable
private fun SideBar(
    modifier: Modifier,
    state: WorkbenchUiState,
    touch: Boolean,
    coreClient: ValCodeCoreClient,
    explorer: ExplorerActions,
    extensions: ExtensionActions,
    onFocusTaken: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleSearchCaseSensitive: () -> Unit,
    onRunGlobalSearch: () -> Unit,
    onJumpToLocation: (path: String, line0Based: Int, colUtf16: Int) -> Unit,
    onRefreshGit: () -> Unit,
    onGitCommitMessageChange: (String) -> Unit,
    onGitStageFile: (String) -> Unit,
    onGitUnstageFile: (String) -> Unit,
    onGitDiscardFile: (String) -> Unit,
    onGitCommit: () -> Unit,
    onInstallLanguageTool: (String) -> Unit,
    onStartDebug: () -> Unit,
    onDapAction: (CoreDapAction) -> Unit,
    onSelectDapFrame: (Long) -> Unit,
    onDapArgsChange: (String) -> Unit,
    onAddWatchExpr: (String) -> Unit,
    onRemoveWatchExpr: (String) -> Unit,
    onClearBreakpoints: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(colors.sideBarBg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(35.dp)
                .padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = state.activeActivity.title,
                color = colors.sideBarTitleFg,
                fontSize = 11.sp,
            )
            if (state.activeActivity == ActivitySection.EXPLORER) ExplorerMoreButton(touch, explorer)
            if (state.activeActivity == ActivitySection.LANGUAGES) ExtensionsMoreButton(touch, extensions)
        }

        when (state.activeActivity) {
            ActivitySection.EXPLORER -> ExplorerPanes(coreClient, state, touch, explorer)

            ActivitySection.LANGUAGES -> ExtensionsView(state, touch, extensions, onFocusTaken)

            ActivitySection.SEARCH -> {
                SearchSideBar(
                    state = state,
                    onFocusTaken = onFocusTaken,
                    onQueryChange = onSearchQueryChange,
                    onToggleCase = onToggleSearchCaseSensitive,
                    onRunSearch = onRunGlobalSearch,
                    onJumpToLocation = onJumpToLocation,
                )
            }
            ActivitySection.SOURCE_CONTROL -> {
                SourceControlSideBar(
                    state = state,
                    onRefreshGit = onRefreshGit,
                    onCommitMessageChange = onGitCommitMessageChange,
                    onStageFile = onGitStageFile,
                    onUnstageFile = onGitUnstageFile,
                    onDiscardFile = onGitDiscardFile,
                    onCommit = onGitCommit,
                    onOpenFile = { explorer.openFile(it, true) },
                )
            }
            ActivitySection.RUN_DEBUG -> {
                RunAndDebugSideBar(
                    state = state,
                    onStartDebug = onStartDebug,
                    onDapAction = onDapAction,
                    onSelectFrame = onSelectDapFrame,
                    onDapArgsChange = onDapArgsChange,
                    onAddWatchExpr = onAddWatchExpr,
                    onRemoveWatchExpr = onRemoveWatchExpr,
                    onClearBreakpoints = onClearBreakpoints,
                    onInstallTool = onInstallLanguageTool,
                    onJumpToLocation = onJumpToLocation,
                )
            }
        }
    }
}

@Composable
private fun SidebarRoadmapNote(msg: String) {
    Text(
        text = msg,
        color = ValCodeTheme.colors.tabInactiveFg,
        fontSize = 12.sp,
        modifier = Modifier.padding(12.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorPaneColumn(
    pane: EditorPaneState,
    isFocused: Boolean,
    hasSecondary: Boolean,
    state: WorkbenchUiState,
    layout: WorkbenchLayout,
    coreClient: ValCodeCoreClient,
    scrollMemory: EditorScrollMemory,
    languageWorker: Executor,
    modifier: Modifier,
    onRegisterSurface: (EditorSurfaceView) -> Unit,
    onSelectTab: (Long) -> Unit,
    onCloseTab: (Long) -> Unit,
    onToggleSplit: () -> Unit,
    onFocusPane: () -> Unit,
    onKeyCommand: (KeyCommand) -> Unit,
    onChordHint: (String?) -> Unit,
    onViewportUpdated: (docId: Long, version: Long, line: Int, col: Int, symbol: String?, find: CoreFindStatus) -> Unit,
    onFindQueryChange: (CoreFindQuery) -> Unit,
    onFindStep: (CoreFindMove) -> Unit,
    onFocusTaken: () -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onReplaceAction: (Boolean) -> Unit,
    onCloseFind: () -> Unit,
    onContextMenu: (Float, Float) -> Unit,
    onAdjustFontSize: (Int) -> Unit,
    onToggleBreakpoint: (path: String, line0Based: Int) -> Unit,
    onChangeSetting: (key: String, value: CoreSettingValue?, inWorkspace: Boolean) -> Unit,
    onOpenSettingsFile: (inWorkspace: Boolean) -> Unit,
    onSettingsFound: () -> Unit,
    extensions: ExtensionActions,
) {
    val colors = ValCodeTheme.colors
    val activeTab = pane.activeTab()
    val page = pane.selectedTab()?.page
    val touch = state.effectiveInputMode == InputMode.TOUCH

    // Lo buscado y lo desplazado en cada página siguen ahí al volver a su pestaña, hasta que se cierra.
    val pageStates = rememberSaveableStateHolder()
    val openPages = pane.tabs.mapNotNull { it.page?.tabId }
    val knownPages = remember { mutableSetOf<Long>() }
    LaunchedEffect(openPages) {
        (knownPages - openPages.toSet()).forEach(pageStates::removeState)
        knownPages.clear()
        knownPages += openPages
    }

    Column(modifier = modifier.background(colors.editorBg)) {
        // Tab bar
        if (layout.showTabs) Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(layout.tabHeightDp.dp)
                .background(colors.tabsBg)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            pane.tabs.forEach { tab ->
                val isSelected = tab.docId == pane.activeDocId
                val tabPosition = remember(tab.docId) { BringIntoViewRequester() }
                val hover = remember(tab.docId) { MutableInteractionSource() }
                val isHovered by hover.collectIsHoveredAsState()
                LaunchedEffect(tab.docId, isSelected) {
                    if (isSelected) tabPosition.bringIntoView()
                }
                Box(
                    modifier = Modifier
                        .bringIntoViewRequester(tabPosition)
                        .fillMaxHeight()
                        .background(if (isSelected) colors.tabActiveBg else colors.tabInactiveBg)
                        .hoverable(hover)
                        .clickable { onSelectTab(tab.docId) },
                ) {
                    if (isSelected) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(2.dp)
                                .background(if (isFocused) colors.tabActiveBorderTop else colors.tabBorder),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(start = 10.dp, end = if (touch) 2.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (tab.page) {
                            EditorPage.Settings -> CodiconGlyph(Codicons.SETTINGS, colors.sideBarFg, size = 16.sp)
                            is EditorPage.Extension -> CodiconGlyph(Codicons.EXTENSIONS, colors.sideBarFg, size = 16.sp)
                            null -> FileIcon(tab.title, languageId = tab.languageId)
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = tab.title,
                            color = if (isSelected) colors.tabActiveFg else colors.tabInactiveFg,
                            fontSize = 13.sp,
                        )
                        Spacer(Modifier.width(if (touch) 2.dp else 6.dp))
                        TabCloseButton(
                            title = tab.title,
                            isDirty = tab.isDirty,
                            isHovered = isHovered,
                            isAlwaysVisible = isSelected || touch,
                            size = if (touch) 32.dp else 20.dp,
                            onClose = { onCloseTab(tab.docId) },
                        )
                    }
                }
                VerticalDividerLine(colors.tabBorder)
            }
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .clickable(onClick = onToggleSplit),
            ) {
                CodiconGlyph(
                    glyph = if (hasSecondary) Codicons.CLOSE else Codicons.SPLIT_HORIZONTAL,
                    tint = colors.tabInactiveFg,
                    size = 14.sp,
                )
            }
        }
        HorizontalDividerLine(colors.tabsBorder)

        if (layout.showBreadcrumbs && activeTab != null) {
            Breadcrumbs(
                path = activeTab.path?.removePrefix(state.workspaceRoot)?.trimStart('/') ?: activeTab.title,
                languageId = activeTab.languageId,
                symbol = pane.breadcrumbSymbol,
                onOpenSymbols = {
                    onFocusPane()
                    onKeyCommand(KeyCommand.GOTO_SYMBOL)
                },
            )
        }

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // En un panel angosto el cuadro va encima del código, no sobre él: taparía varias líneas.
            val findDocked = maxWidth < 420.dp
            val findWidget = @Composable { modifier: Modifier ->
                FindReplaceWidget(
                    pane = pane,
                    touch = touch,
                    takeFocus = isFocused && state.pendingFocus == FocusTarget.FIND,
                    onFocusTaken = onFocusTaken,
                    onFindChange = onFindQueryChange,
                    onStep = onFindStep,
                    onReplaceChange = onReplaceQueryChange,
                    onReplaceNext = { onReplaceAction(false) },
                    onReplaceAll = { onReplaceAction(true) },
                    onClose = onCloseFind,
                    docked = findDocked,
                    modifier = modifier,
                )
            }
            Column(Modifier.fillMaxSize()) {
                if (pane.findVisible && findDocked) findWidget(Modifier.fillMaxWidth())
                // El teclado era para el editor, que ya no está; una página lo pide si lo necesita.
                if (activeTab == null && isFocused && touch) {
                    val keyboard = LocalSoftwareKeyboardController.current
                    LaunchedEffect(Unit) { keyboard?.hide() }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (page != null) {
                        pageStates.SaveableStateProvider(page.tabId) {
                            when (page) {
                                EditorPage.Settings -> SettingsPage(
                                    settings = remember(state.settings, state.mutationTick) { coreClient.listSettings() },
                                    touch = touch,
                                    hasWorkspaceFile = !state.isTermuxWorkspace,
                                    takeFocus = isFocused && state.pendingFocus == FocusTarget.FIND,
                                    onFocusTaken = onFocusTaken,
                                    wanted = state.wantedSettings.takeIf { isFocused },
                                    onWantedShown = onSettingsFound,
                                    onChange = onChangeSetting,
                                    onOpenJson = onOpenSettingsFile,
                                )
                                is EditorPage.Extension -> ExtensionPage(page.id, state.extensions, touch, extensions)
                            }
                        }
                    } else if (activeTab == null) {
                        EmptyEditorHints(touch = touch, onKeyCommand = {
                            onFocusPane()
                            onKeyCommand(it)
                        })
                    } else {
                        // Mide todo al crearse: otra densidad (un monitor, un plegable) pide otra superficie.
                        val density = LocalDensity.current
                        key(density.density, density.fontScale) {
                            val context = LocalContext.current
                            val suggest = remember { SuggestController(coreClient, languageWorker, ContextCompat.getMainExecutor(context)) }
                            AndroidView(
                                factory = { ctx ->
                                    EditorSurfaceView(ctx, coreClient, pane.paneId, scrollMemory, suggest).also { view ->
                                        onRegisterSurface(view)
                                    }
                                },
                                update = { view ->
                                    view.onKeyCommandListener = { cmd ->
                                        onFocusPane()
                                        onKeyCommand(cmd)
                                    }
                                    view.onChordHintListener = onChordHint
                                    view.onViewportStateListener = onViewportUpdated
                                    view.onContextMenuRequested = { x, y ->
                                        onFocusPane()
                                        onContextMenu(x, y)
                                    }
                                    view.onFontZoomDelta = onAdjustFontSize
                                    view.onBreakpointToggleListener = { line0 ->
                                        val targetKey = activeTab.path ?: activeTab.title
                                        onToggleBreakpoint(targetKey, line0)
                                    }
                                    view.bindState(
                                        newDocId = activeTab.docId,
                                        newDocVersion = activeTab.version + state.mutationTick,
                                        theme = state.theme,
                                        fontSize = state.settings.fontSize,
                                        tabSize = activeTab.tabSize,
                                        minimap = state.settings.minimapEnabled,
                                        inputMode = state.effectiveInputMode,
                                        stickyScroll = state.settings.stickyScrollEnabled,
                                        wordWrap = state.settings.wordWrap != "off",
                                        keyboardSuggestions = state.settings.keyboardSuggestions,
                                        find = pane.find.takeIf { pane.findVisible },
                                    )
                                },
                                onRelease = { view -> view.release() },
                                // Sin alto (la terminal ocupa todo) seguiría pintando encima de lo que tenga al lado.
                                modifier = Modifier.fillMaxSize().clipToBounds(),
                            )
                            SuggestPopup(suggest, state.settings.fontSize, touch)
                        }
                    }

                    if (pane.findVisible && !findDocked) {
                        findWidget(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, start = 8.dp, end = 16.dp))
                    }
                }
            }
        }
    }
}

/** Cierra la pestaña. Con cambios sin guardar es un punto, y al pasar por encima vuelve a ser una ✕. */
@Composable
private fun TabCloseButton(
    title: String,
    isDirty: Boolean,
    isHovered: Boolean,
    isAlwaysVisible: Boolean,
    size: Dp,
    onClose: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(5.dp))
            .clickable(role = Role.Button, onClick = onClose)
            .semantics { contentDescription = if (isDirty) "Cerrar $title, sin guardar" else "Cerrar $title" },
        contentAlignment = Alignment.Center,
    ) {
        when {
            isDirty && !isHovered -> CodiconGlyph(Codicons.CIRCLE_FILLED, colors.tabActiveFg, size = 14.sp)
            isHovered || isAlwaysVisible -> CodiconGlyph(Codicons.CLOSE, colors.tabActiveFg, size = 15.sp)
        }
    }
}

/** Ruta del archivo y símbolo donde está el cursor. Tocar el símbolo abre la lista de símbolos. */
@Composable
private fun Breadcrumbs(path: String, languageId: String, symbol: String?, onOpenSymbols: () -> Unit) {
    val colors = ValCodeTheme.colors
    val segments = path.split('/')
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .background(colors.breadcrumbBg)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { index, segment ->
            if (index > 0) CodiconGlyph(Codicons.CHEVRON_RIGHT, colors.breadcrumbFg, size = 14.sp)
            if (index == segments.lastIndex) {
                FileIcon(segment, languageId = languageId)
                Spacer(Modifier.width(4.dp))
            }
            Text(segment, color = colors.breadcrumbFg, fontSize = 12.sp, maxLines = 1)
        }
        if (!symbol.isNullOrEmpty()) {
            CodiconGlyph(Codicons.CHEVRON_RIGHT, colors.breadcrumbFg, size = 14.sp)
            Row(
                modifier = Modifier.clickable(onClickLabel = "Ir a símbolo", onClick = onOpenSymbols),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CodiconGlyph(Codicons.SYMBOL_STRUCTURE, colors.breadcrumbFg, size = 14.sp)
                Spacer(Modifier.width(4.dp))
                Text(symbol, color = colors.breadcrumbFg, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

/** Editor vacío: con teclado bastan los atajos; con el dedo hacen falta botones. */
@Composable
private fun EmptyEditorHints(touch: Boolean, onKeyCommand: (KeyCommand) -> Unit) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!touch) {
            Text(
                text = "ValCode — Ctrl+P para abrir un archivo o Ctrl+Shift+P para comandos",
                color = colors.tabInactiveFg,
                fontSize = 13.sp,
            )
            return@Column
        }
        Text("Ningún archivo abierto", color = colors.tabInactiveFg, fontSize = 13.sp)
        listOf(
            "Explorador de archivos" to KeyCommand.SHOW_EXPLORER,
            "Buscar un archivo" to KeyCommand.QUICK_OPEN,
            "Archivo nuevo" to KeyCommand.NEW_UNTITLED_FILE,
        ).forEach { (label, command) ->
            Box(
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(colors.inputBg)
                    .border(1.dp, colors.inputBorder, RoundedCornerShape(5.dp))
                    .clickable(role = Role.Button) { onKeyCommand(command) },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = colors.editorFg, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun FindReplaceWidget(
    pane: EditorPaneState,
    touch: Boolean,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onFindChange: (CoreFindQuery) -> Unit,
    onStep: (CoreFindMove) -> Unit,
    onReplaceChange: (String) -> Unit,
    onReplaceNext: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
    docked: Boolean,
    modifier: Modifier,
) {
    val colors = ValCodeTheme.colors
    val find = pane.find
    val status = pane.findStatus
    val buttonSize = if (touch) 36.dp else 24.dp
    val hasMatches = status.total > 0

    val counter: @Composable (Modifier) -> Unit = { counterModifier ->
        Text(
            text = when {
                status.invalid -> "Expresión inválida"
                find.text.isEmpty() -> ""
                status.total == 0 -> "Sin resultados"
                else -> "${if (status.current > 0) status.current.toString() else "?"} de ${status.total}"
            },
            color = if (status.invalid || (status.total == 0 && find.text.isNotEmpty())) colors.errorFg else colors.panelTitleInactiveFg,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = counterModifier,
        )
    }
    val steps: @Composable () -> Unit = {
        FindButton(Codicons.ARROW_UP, "Coincidencia anterior", buttonSize, enabled = hasMatches) { onStep(CoreFindMove.PREVIOUS) }
        FindButton(Codicons.ARROW_DOWN, "Coincidencia siguiente", buttonSize, enabled = hasMatches) { onStep(CoreFindMove.NEXT) }
    }

    val frame = if (docked) {
        Modifier.background(colors.panelBg)
    } else {
        Modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(5.dp))
            .background(colors.panelBg)
            .border(1.dp, colors.widgetBorder, RoundedCornerShape(5.dp))
    }
    Column(
        modifier = modifier.then(frame).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SearchField(
                value = find.text,
                placeholder = "Buscar",
                takeFocus = takeFocus,
                onFocusTaken = onFocusTaken,
                onValueChange = { onFindChange(find.copy(text = it)) },
                onEnter = { shift -> onStep(if (shift) CoreFindMove.PREVIOUS else CoreFindMove.NEXT) },
                modifier = Modifier.weight(1f),
            ) {
                FindToggle(Codicons.CASE_SENSITIVE, "Distinguir mayúsculas", find.caseSensitive, buttonSize) {
                    onFindChange(find.copy(caseSensitive = !find.caseSensitive))
                }
                FindToggle(Codicons.WHOLE_WORD, "Palabra completa", find.wholeWord, buttonSize) {
                    onFindChange(find.copy(wholeWord = !find.wholeWord))
                }
                FindToggle(Codicons.REGEX, "Expresión regular", find.regex, buttonSize) {
                    onFindChange(find.copy(regex = !find.regex))
                }
            }
            if (!docked) {
                counter(Modifier.widthIn(min = 72.dp))
                steps()
            }
            FindButton(Codicons.CLOSE, "Cerrar búsqueda", buttonSize, onClick = onClose)
        }
        if (pane.replaceVisible) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SearchField(
                    value = pane.replaceQuery,
                    placeholder = "Reemplazar",
                    onValueChange = onReplaceChange,
                    onEnter = { onReplaceNext() },
                    modifier = Modifier.weight(1f),
                )
                FindButton(Codicons.REPLACE, "Reemplazar", buttonSize, enabled = hasMatches, onClick = onReplaceNext)
                FindButton(Codicons.REPLACE_ALL, "Reemplazar todo", buttonSize, enabled = hasMatches, onClick = onReplaceAll)
            }
        }
        if (docked) {
            // En un teléfono, el contador y las flechas bajan a otra fila: dejan sitio a lo escrito.
            Row(verticalAlignment = Alignment.CenterVertically) {
                counter(Modifier.weight(1f).padding(start = 4.dp))
                steps()
            }
        }
    }
}

@Composable
private fun FindButton(
    glyph: String,
    description: String,
    size: Dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        CodiconGlyph(glyph, colors.panelTitleActiveFg.copy(alpha = if (enabled) 1f else 0.4f), size = 16.sp)
    }
}

@Composable
private fun FindToggle(glyph: String, description: String, checked: Boolean, size: Dp, onToggle: () -> Unit) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .size(size)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { contentDescription = description }
            .padding(2.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(if (checked) colors.buttonBg else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        CodiconGlyph(glyph, if (checked) colors.buttonFg else colors.inputFg, size = 16.sp)
    }
}

/** Campo de una línea que puede pedir el foco; al recibirlo así, deja todo su texto seleccionado. */
@Composable
private fun SearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
    takeFocus: Boolean = false,
    onFocusTaken: () -> Unit = {},
    onEnter: (shift: Boolean) -> Unit,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val colors = ValCodeTheme.colors
    var typed by remember { mutableStateOf(TextFieldValue(value)) }
    val shown = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(takeFocus) {
        if (takeFocus) {
            typed = TextFieldValue(value, TextRange(0, value.length))
            focusRequester.requestFocus()
            onFocusTaken()
        }
    }
    Row(
        modifier = modifier
            .heightIn(min = 28.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(colors.inputBg)
            .border(1.dp, colors.inputBorder, RoundedCornerShape(4.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 5.dp)) {
            if (value.isEmpty()) {
                Text(placeholder, color = colors.tabInactiveFg, fontSize = 13.sp, fontFamily = JetBrainsMonoFamily, maxLines = 1)
            }
            BasicTextField(
                value = shown,
                onValueChange = {
                    typed = it
                    if (it.text != value) onValueChange(it.text)
                },
                singleLine = true,
                textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp, fontFamily = JetBrainsMonoFamily),
                cursorBrush = SolidColor(colors.editorCursorFg),
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    capitalization = KeyboardCapitalization.None,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = { onEnter(false) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onPreviewKeyEvent { event ->
                        val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                        if (isEnter && event.type == KeyEventType.KeyDown) onEnter(event.isShiftPressed)
                        isEnter
                    },
            )
        }
        trailing()
    }
}

@Composable
private fun BottomPanel(
    state: WorkbenchUiState,
    layout: WorkbenchLayout,
    onFocusChanged: (Boolean) -> Unit,
    onFocusTaken: () -> Unit,
    onSelectTab: (BottomPanelTab) -> Unit,
    onClose: () -> Unit,
    onToggleMaximize: () -> Unit,
    terminal: TerminalActions,
    onRequestTermuxPermission: () -> Unit,
    onCopyTermuxSetup: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onSelectTerminalTab: (Int) -> Unit,
    onShowTermuxSetup: (Boolean) -> Unit,
    onCloseTerminalTab: (Int) -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onResizePty: (Int, Int) -> Unit,
    onTerminalFocusChanged: (Boolean) -> Unit,
    onCopyTerminalText: (String) -> Unit,
    onReadClipboardText: () -> String,
    onJumpToLocation: (path: String, line0Based: Int, colUtf16: Int) -> Unit,
    onDebugConsoleInputChange: (String) -> Unit,
    onRunDebugConsoleEval: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val touch = state.effectiveInputMode == InputMode.TOUCH
    val headerHeight = if (touch) 40.dp else 32.dp
    val toolbar = @Composable {
        TerminalToolbar(state.agentStatus.connected, state.isConnectingAgent, state.ptyChannelId != null, touch, terminal)
    }
    val panelHeight = when {
        layout.panelSpace == PanelSpace.HEADER_ONLY -> headerHeight
        layout.panelSpace == PanelSpace.ALL || state.isBottomPanelMaximized -> layout.maxPanelHeightDp.dp
        else -> state.bottomPanelHeightDp.coerceAtMost(layout.maxPanelHeightDp).dp
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(panelHeight)
            .onFocusChanged { onFocusChanged(it.hasFocus) }
            .background(colors.panelBg),
    ) {
        if (layout.showPanelToolbars) Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(headerHeight)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                BottomPanelTab.entries.forEach { tab ->
                    val active = tab == state.activePanelTab
                    val label = if (tab == BottomPanelTab.PROBLEMS && state.diagnostics.isNotEmpty()) {
                        "${tab.label} (${state.diagnostics.size})"
                    } else {
                        tab.label
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .clickable { onSelectTab(tab) }
                            .padding(end = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (active) colors.panelTitleActiveFg else colors.panelTitleInactiveFg,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        if (active) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .width(48.dp)
                                    .height(1.5.dp)
                                    .background(colors.panelTitleActiveBorder),
                            )
                        }
                    }
                }
            }
            if (state.activePanelTab == BottomPanelTab.TERMINAL && !layout.compactChrome) toolbar()
            val iconSize = if (touch) 38.dp else 24.dp
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .clickable(role = Role.Button, onClick = onToggleMaximize)
                    .semantics {
                        contentDescription =
                            if (state.isBottomPanelMaximized) "Restaurar panel" else "Maximizar panel"
                    },
                contentAlignment = Alignment.Center,
            ) {
                CodiconGlyph(
                    glyph = Codicons.CHEVRON_DOWN,
                    tint = colors.panelTitleInactiveFg,
                    size = 14.sp,
                    modifier = Modifier.graphicsLayer {
                        rotationZ = if (state.isBottomPanelMaximized) 0f else 180f
                    },
                )
            }
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .clickable(role = Role.Button, onClick = onClose)
                    .semantics { contentDescription = "Cerrar panel" },
                contentAlignment = Alignment.Center,
            ) {
                CodiconGlyph(Codicons.CLOSE, colors.panelTitleInactiveFg, size = 14.sp)
            }
        }
        if (layout.panelSpace == PanelSpace.HEADER_ONLY) return@Column
        when (state.activePanelTab) {
            BottomPanelTab.TERMINAL -> {
                TerminalPanelView(
                    showToolbar = layout.showPanelToolbars,
                    toolbar = toolbar.takeIf { layout.compactChrome },
                    takeFocus = state.pendingFocus == FocusTarget.TERMINAL,
                    onFocusTaken = onFocusTaken,
                    agentStatus = state.agentStatus,
                    termuxEnv = state.termuxEnv,
                    ptyChannelId = state.ptyChannelId,
                    terminalTabs = state.terminalTabs,
                    snapshot = state.terminalSnapshot,
                    isConnecting = state.isConnectingAgent,
                    setupCommand = state.termuxSetupCommand,
                    errorMessage = state.termuxErrorMessage,
                    touch = touch,
                    onConnectTermux = terminal.connectTermux,
                    onRequestPermission = onRequestTermuxPermission,
                    onCopySetupCommand = onCopyTermuxSetup,
                    onOpenTermuxApp = onOpenTermuxApp,
                    onOpenBatterySettings = onOpenBatterySettings,
                    onSelectTerminalTab = onSelectTerminalTab,
                    showTermuxSetup = state.showTermuxSetup,
                    onShowTermuxSetup = onShowTermuxSetup,
                    onCloseTerminalTab = onCloseTerminalTab,
                    onSendPtyBytes = onSendPtyBytes,
                    onResizePty = onResizePty,
                    onTerminalFocusChanged = onTerminalFocusChanged,
                    onCopyOutput = onCopyTerminalText,
                    onPasteClipboard = onReadClipboardText,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            BottomPanelTab.PROBLEMS -> {
                if (state.diagnostics.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                        Text(
                            text = "0 problemas detectados en archivos abiertos",
                            color = colors.sideBarFg,
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 12.sp,
                        )
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(vertical = 4.dp)) {
                        items(state.diagnostics) { diag ->
                            val isErr = diag.severity == 1
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onJumpToLocation(diag.path, diag.line, diag.startColUtf16)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CodiconGlyph(
                                    glyph = if (isErr) Codicons.ERROR else Codicons.WARNING,
                                    tint = if (isErr) colors.errorFg else colors.warningFg,
                                    size = 13.sp,
                                )
                                Text(
                                    text = diag.message,
                                    color = colors.editorFg,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${diag.path.substringAfterLast('/')}:${diag.line + 1}:${diag.startColUtf16 + 1}",
                                    color = colors.tabInactiveFg,
                                    fontSize = 11.sp,
                                    fontFamily = JetBrainsMonoFamily,
                                )
                            }
                        }
                    }
                }
            }
            BottomPanelTab.DEBUG_CONSOLE -> {
                DebugConsolePanel(
                    state = state,
                    onInputChange = onDebugConsoleInputChange,
                    onEval = onRunDebugConsoleEval,
                )
            }
            else -> {
                Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    val lspNote = if (state.lspServers.isNotEmpty()) {
                        " · LSP activos: " + state.lspServers.joinToString { it.command }
                    } else ""
                    val outputLine = if (state.agentStatus.connected) {
                        "[ValCode Core v${state.engineInfo.coreVersion}] Termux ${state.agentStatus.arch} PID ${state.agentStatus.pid} (${state.agentStatus.lastRttMs} ms)$lspNote"
                    } else {
                        "[ValCode Core v${state.engineInfo.coreVersion}] Tree-sitter (${state.engineInfo.treeSitterCount}) + TextMate (${state.engineInfo.textmateCount}) listos"
                    }
                    Text(
                        text = outputLine,
                        color = colors.sideBarFg,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchSideBar(
    state: WorkbenchUiState,
    onFocusTaken: () -> Unit,
    onQueryChange: (String) -> Unit,
    onToggleCase: () -> Unit,
    onRunSearch: () -> Unit,
    onJumpToLocation: (path: String, line0Based: Int, colUtf16: Int) -> Unit,
) {
    val colors = ValCodeTheme.colors
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SearchField(
                value = state.searchQuery,
                placeholder = "Buscar en el proyecto",
                takeFocus = state.pendingFocus == FocusTarget.WORKSPACE_SEARCH,
                onFocusTaken = onFocusTaken,
                onValueChange = onQueryChange,
                onEnter = { onRunSearch() },
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (state.searchCaseSensitive) colors.buttonBg else colors.inputBg)
                    .clickable(onClick = onToggleCase)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            ) {
                Text("Aa", color = if (state.searchCaseSensitive) colors.buttonFg else colors.inputFg, fontSize = 10.sp)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.buttonBg)
                    .clickable(onClick = onRunSearch)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(if (state.isSearching) "..." else "Ir", color = colors.buttonFg, fontSize = 10.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        val totalHits = state.searchResults.sumOf { it.matches.size }
        Text(
            text = "$totalHits resultado(s) en ${state.searchResults.size} archivo(s)",
            color = colors.tabInactiveFg,
            fontSize = 10.sp,
        )
        Spacer(Modifier.height(4.dp))
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            state.searchResults.forEach { fileRes ->
                item(key = "hdr:${fileRes.path}") { FileNameAndFolder(fileRes.relativePath, Modifier.padding(top = 6.dp)) }
                itemsIndexed(fileRes.matches, key = { index, _ -> "${fileRes.path}:$index" }) { _, hit ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onJumpToLocation(fileRes.path, (hit.lineNumber - 1).coerceAtLeast(0), 0) }
                            .padding(vertical = 3.dp, horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "${hit.lineNumber}",
                            color = colors.tabActiveBorderTop,
                            fontSize = 10.sp,
                            fontFamily = JetBrainsMonoFamily,
                        )
                        Text(
                            text = hit.lineText.trim(),
                            color = colors.sideBarFg,
                            fontSize = 11.sp,
                            fontFamily = JetBrainsMonoFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceControlSideBar(
    state: WorkbenchUiState,
    onRefreshGit: () -> Unit,
    onCommitMessageChange: (String) -> Unit,
    onStageFile: (String) -> Unit,
    onUnstageFile: (String) -> Unit,
    onDiscardFile: (String) -> Unit,
    onCommit: () -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val colors = ValCodeTheme.colors
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val branchText = if (state.gitStatus.isRepo) {
                "${state.gitStatus.branch} (+${state.gitStatus.ahead}/-${state.gitStatus.behind})"
            } else {
                "Sin repositorio Git"
            }
            Text(branchText, color = colors.sideBarTitleFg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.inputBg)
                    .clickable(onClick = onRefreshGit)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(if (state.isGitBusy) "..." else "Actualizar", color = colors.tabActiveBorderTop, fontSize = 10.sp)
            }
        }

        if (!state.gitStatus.isRepo) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Abre un proyecto con .git o inicializa con 'git init' en la Terminal.",
                color = colors.tabInactiveFg,
                fontSize = 11.sp,
            )
            return
        }

        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(3.dp))
                .background(colors.inputBg)
                .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            if (state.gitCommitMessage.isEmpty()) {
                Text("Mensaje de commit...", color = colors.tabInactiveFg, fontSize = 11.sp)
            }
            BasicTextField(
                value = state.gitCommitMessage,
                onValueChange = onCommitMessageChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.inputFg, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily),
                cursorBrush = SolidColor(colors.editorCursorFg),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(3.dp))
                .background(colors.buttonBg)
                .clickable(onClick = onCommit)
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("Commit (${state.gitStatus.staged.size} staged)", color = colors.buttonFg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(8.dp))

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            if (state.gitStatus.staged.isNotEmpty()) {
                item {
                    Text("STAGED (${state.gitStatus.staged.size})", color = colors.editorGutterAddedBg, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                items(state.gitStatus.staged, key = { "st:${it.relPath}" }) { ch ->
                    GitChangeRow(ch.relPath, ch.statusCode, primaryActionLabel = "-", onOpen = { onOpenFile(ch.fullPath) }, onPrimaryAction = { onUnstageFile(ch.relPath) })
                }
            }
            if (state.gitStatus.unstaged.isNotEmpty()) {
                item {
                    Text("MODIFICADOS (${state.gitStatus.unstaged.size})", color = colors.warningFg, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                }
                items(state.gitStatus.unstaged, key = { "un:${it.relPath}" }) { ch ->
                    GitChangeRow(
                        ch.relPath,
                        ch.statusCode,
                        primaryActionLabel = "+",
                        secondaryActionLabel = "↺",
                        onOpen = { onOpenFile(ch.fullPath) },
                        onPrimaryAction = { onStageFile(ch.relPath) },
                        onSecondaryAction = { onDiscardFile(ch.relPath) },
                    )
                }
            }
            if (state.gitStatus.untracked.isNotEmpty()) {
                item {
                    Text("SIN SEGUIMIENTO (${state.gitStatus.untracked.size})", color = colors.tabInactiveFg, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                }
                items(state.gitStatus.untracked, key = { "ut:${it.relPath}" }) { ch ->
                    GitChangeRow(ch.relPath, "U", primaryActionLabel = "+", onOpen = { onOpenFile(ch.fullPath) }, onPrimaryAction = { onStageFile(ch.relPath) })
                }
            }
        }
    }
}

@Composable
private fun GitChangeRow(
    relPath: String,
    code: String,
    primaryActionLabel: String,
    secondaryActionLabel: String? = null,
    onOpen: () -> Unit,
    onPrimaryAction: () -> Unit,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FileNameAndFolder(relPath, Modifier.weight(1f))
        Text(code, color = colors.tabActiveBorderTop, fontSize = 11.sp)
        if (secondaryActionLabel != null && onSecondaryAction != null) {
            Text(
                text = secondaryActionLabel,
                color = colors.errorFg,
                fontSize = 11.sp,
                modifier = Modifier.clickable(onClick = onSecondaryAction).padding(horizontal = 4.dp),
            )
        }
        Text(
            text = primaryActionLabel,
            color = colors.buttonFg,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(colors.buttonBg.copy(alpha = 0.5f), RoundedCornerShape(3.dp))
                .clickable(onClick = onPrimaryAction)
                .padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun RunAndDebugSideBar(
    state: WorkbenchUiState,
    onStartDebug: () -> Unit,
    onDapAction: (CoreDapAction) -> Unit,
    onSelectFrame: (Long) -> Unit,
    onDapArgsChange: (String) -> Unit,
    onAddWatchExpr: (String) -> Unit,
    onRemoveWatchExpr: (String) -> Unit,
    onClearBreakpoints: () -> Unit,
    onInstallTool: (String) -> Unit,
    onJumpToLocation: (path: String, line0Based: Int, colUtf16: Int) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val activeTab = state.activeTab()
    val activeLang = state.languages.find { it.id == activeTab?.languageId }
    val snap = state.dapSnapshot
    val isActive = snap.state == "running" || snap.state == "stopped" || snap.state == "initializing"
    var watchDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Estado de sesión y botón Iniciar / Continuar / Transport
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.buttonBg)
                    .clickable {
                        if (snap.state == "stopped") onDapAction(CoreDapAction.CONTINUE)
                        else onStartDebug()
                    }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = when (snap.state) {
                        "stopped" -> "▶ Continuar (F5)"
                        "running" -> "▶ Ejecutando..."
                        else -> "▶ Iniciar Debug (F5)"
                    },
                    color = colors.buttonFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (isActive) {
                DapIconBtn("⏸") { onDapAction(CoreDapAction.PAUSE) }
                DapIconBtn("⤵") { onDapAction(CoreDapAction.STEP_OVER) }
                DapIconBtn("↓") { onDapAction(CoreDapAction.STEP_IN) }
                DapIconBtn("↑") { onDapAction(CoreDapAction.STEP_OUT) }
                DapIconBtn("⏹", isError = true) { onDapAction(CoreDapAction.STOP) }
            }
        }

        val dapCmd = activeLang?.dapCommand
        val dapOk = dapCmd != null && state.detectedToolPaths[dapCmd] != null
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when {
                    activeLang == null -> "Abre un archivo para depurar"
                    dapCmd == null -> "${activeLang.name}: sin DAP"
                    dapOk -> "DAP listo: $dapCmd"
                    else -> "DAP: $dapCmd (${snap.state})"
                },
                color = colors.tabInactiveFg,
                fontSize = 10.sp,
                modifier = Modifier.weight(1f),
            )
            if (dapCmd != null && !dapOk && !activeLang.dapInstall.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.inputBg)
                        .clickable { onInstallTool(activeLang.dapInstall) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("Instalar", color = colors.tabActiveBorderTop, fontSize = 9.sp)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(3.dp))
                .background(colors.inputBg)
                .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            if (state.dapArgsInput.isEmpty()) {
                Text("Args CLI (ej. --port 8080)...", color = colors.tabInactiveFg, fontSize = 10.sp)
            }
            BasicTextField(
                value = state.dapArgsInput,
                onValueChange = onDapArgsChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.inputFg, fontSize = 10.sp, fontFamily = JetBrainsMonoFamily),
                cursorBrush = SolidColor(colors.editorCursorFg),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                Text(
                    text = "VARIABLES (${snap.variables.size})",
                    color = colors.sideBarTitleFg,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (snap.variables.isEmpty()) {
                item {
                    Text("Sin pausa activa o sin variables locales", color = colors.tabInactiveFg, fontSize = 10.sp)
                }
            } else {
                itemsIndexed(snap.variables, key = { index, it -> "v:$index:${it.name}" }) { _, v ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(v.name, color = colors.tabActiveBorderTop, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily)
                        Text("= ${v.value}", color = colors.sideBarFg, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            item {
                HorizontalDividerLine()
                Text(
                    text = "WATCH (${state.watchExpressions.size})",
                    color = colors.sideBarTitleFg,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(3.dp))
                            .background(colors.inputBg)
                            .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    ) {
                        if (watchDraft.isEmpty()) {
                            Text("Expresión Watch...", color = colors.tabInactiveFg, fontSize = 10.sp)
                        }
                        BasicTextField(
                            value = watchDraft,
                            onValueChange = { watchDraft = it },
                            singleLine = true,
                            textStyle = TextStyle(color = colors.inputFg, fontSize = 10.sp, fontFamily = JetBrainsMonoFamily),
                            cursorBrush = SolidColor(colors.editorCursorFg),
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (watchDraft.isNotBlank()) {
                                        onAddWatchExpr(watchDraft)
                                        watchDraft = ""
                                    }
                                },
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(colors.buttonBg)
                            .clickable {
                                if (watchDraft.isNotBlank()) {
                                    onAddWatchExpr(watchDraft)
                                    watchDraft = ""
                                }
                            }
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    ) {
                        Text("+", color = colors.buttonFg, fontSize = 11.sp)
                    }
                }
            }
            items(state.watchExpressions, key = { "w:$it" }) { expr ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "$expr = ${state.watchValues[expr] ?: "—"}",
                        color = colors.sideBarFg,
                        fontSize = 11.sp,
                        fontFamily = JetBrainsMonoFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "×",
                        color = colors.errorFg,
                        fontSize = 11.sp,
                        modifier = Modifier.clickable { onRemoveWatchExpr(expr) }.padding(horizontal = 4.dp),
                    )
                }
            }

            item {
                HorizontalDividerLine()
                Text(
                    text = "CALL STACK (${snap.frames.size})",
                    color = colors.sideBarTitleFg,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(snap.frames, key = { "f:${it.id}" }) { frame ->
                val selected = frame.id == snap.selectedFrameId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (selected) colors.listActiveSelectionBg else colors.sideBarBg)
                        .clickable {
                            onSelectFrame(frame.id)
                            frame.sourcePath?.let { p ->
                                onJumpToLocation(p, (frame.line1Based - 1).coerceAtLeast(0), 0)
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = frame.name,
                        color = if (selected) colors.listActiveSelectionFg else colors.editorFg,
                        fontSize = 11.sp,
                        fontFamily = JetBrainsMonoFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${frame.sourcePath?.substringAfterLast('/').orEmpty()}:${frame.line1Based}",
                        color = colors.tabInactiveFg,
                        fontSize = 10.sp,
                        fontFamily = JetBrainsMonoFamily,
                    )
                }
            }

            item {
                HorizontalDividerLine()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "BREAKPOINTS (${state.breakpoints.size})",
                        color = colors.sideBarTitleFg,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (state.breakpoints.isNotEmpty()) {
                        Text(
                            text = "Limpiar",
                            color = colors.errorFg,
                            fontSize = 10.sp,
                            modifier = Modifier.clickable(onClick = onClearBreakpoints),
                        )
                    }
                }
            }
            items(state.breakpoints, key = { "bp:${it.path}:${it.line0Based}" }) { bp ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onJumpToLocation(bp.path, bp.line0Based, 0) }
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("●", color = colors.errorFg, fontSize = 10.sp)
                    Text(
                        text = "${bp.path.substringAfterLast('/')}:${bp.line0Based + 1}",
                        color = colors.sideBarFg,
                        fontSize = 11.sp,
                        fontFamily = JetBrainsMonoFamily,
                    )
                }
            }
        }
    }
}

@Composable
private fun DapIconBtn(label: String, isError: Boolean = false, onClick: () -> Unit) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(colors.inputBg)
            .border(1.dp, colors.widgetBorder, RoundedCornerShape(3.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (isError) colors.errorFg else colors.editorFg, fontSize = 11.sp)
    }
}

@Composable
private fun DebugConsolePanel(
    state: WorkbenchUiState,
    onInputChange: (String) -> Unit,
    onEval: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val lines = state.dapSnapshot.console
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (lines.isEmpty()) {
                item {
                    Text(
                        text = "Debug Console (DAP) — Inicia depuración con F5 o evalúa expresiones estando pausado.",
                        color = colors.tabInactiveFg,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                }
            } else {
                items(lines) { line ->
                    val fg = when (line.category) {
                        "stderr" -> colors.errorFg
                        "console", "repl" -> colors.tabActiveBorderTop
                        else -> colors.sideBarFg
                    }
                    Text(
                        text = line.text,
                        color = fg,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(">", color = colors.tabActiveBorderTop, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.inputBg)
                    .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                if (state.debugConsoleInput.isEmpty()) {
                    Text("Evaluar expresión en REPL DAP...", color = colors.tabInactiveFg, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily)
                }
                BasicTextField(
                    value = state.debugConsoleInput,
                    onValueChange = onInputChange,
                    singleLine = true,
                    textStyle = TextStyle(color = colors.inputFg, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily),
                    cursorBrush = SolidColor(colors.editorCursorFg),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onEval() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.buttonBg)
                    .clickable(onClick = onEval)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text("Eval", color = colors.buttonFg, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun StatusBar(
    state: WorkbenchUiState,
    compact: Boolean,
    onOpenTerminal: () -> Unit,
    onOpenProblems: () -> Unit,
    onOpenSourceControl: () -> Unit,
    onOpenRunDebug: () -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onOpenIndentation: () -> Unit,
    onCycleInputMode: () -> Unit,
    onOpenGoToLine: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val tab = state.activeTab()
    val remoteLabel = when {
        state.isConnectingAgent -> "Conectando..."
        state.agentStatus.connected -> if (compact) "Termux" else "Termux: ${state.agentStatus.arch}"
        else -> null
    }
    val errorCount = state.diagnostics.count { it.severity == 1 }
    val warnCount = state.diagnostics.count { it.severity == 2 }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .background(colors.statusBarBg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .background(colors.statusBarRemoteBg)
                .clickable(onClickLabel = "Abrir la terminal", onClick = onOpenTerminal)
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            CodiconGlyph(Codicons.REMOTE, colors.statusBarRemoteFg, size = 14.sp)
            if (remoteLabel != null) Text(remoteLabel, color = colors.statusBarRemoteFg, fontSize = 12.sp)
        }

        if (state.gitStatus.isRepo) {
            StatusItem(
                text = state.gitStatus.branch,
                glyph = Codicons.GIT_BRANCH,
                maxTextWidth = if (compact) 90.dp else 220.dp,
                onClick = onOpenSourceControl,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .clickable(onClickLabel = "Ver problemas", onClick = onOpenProblems)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            CodiconGlyph(Codicons.ERROR, if (errorCount > 0) colors.errorFg else colors.statusBarFg, size = 14.sp)
            Text("$errorCount", color = colors.statusBarFg, fontSize = 12.sp)
            CodiconGlyph(Codicons.WARNING, if (warnCount > 0) colors.warningFg else colors.statusBarFg, size = 14.sp)
            Text("$warnCount", color = colors.statusBarFg, fontSize = 12.sp)
        }

        // El aviso ocupa lo que sobra: así nada se corre de sitio cuando aparece. En compacto no
        // cabe y lo muestra StatusToast.
        Text(
            text = state.statusMessage?.takeIf { !compact }.orEmpty(),
            color = colors.statusBarFg,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )

        if (!compact && state.dapSnapshot.state != "idle") {
            StatusItem("DAP: ${state.dapSnapshot.state}", glyph = Codicons.DEBUG_ALT, onClick = onOpenRunDebug)
        }
        if (!compact && state.lspServers.isNotEmpty()) StatusItem("LSP: ${state.lspServers.size}")
        if (tab != null) {
            StatusItem("Lín. ${state.cursorLine}, col. ${state.cursorCol}", onClick = onOpenGoToLine)
            if (!compact) {
                StatusItem(
                    if (tab.insertSpaces) "Espacios: ${tab.tabSize}" else "Tamaño de tabulación: ${tab.tabSize}",
                    onClick = onOpenIndentation,
                )
                StatusItem("UTF-8")
                StatusItem(tab.lineEnding)
            }
            val language = state.languages.find { it.id == tab.languageId }?.name ?: "Texto sin formato"
            StatusItem(language, onClick = onOpenLanguagePicker)
        }
        if (!compact) {
            StatusItem(
                if (state.effectiveInputMode == InputMode.TOUCH) "Táctil" else "Escritorio",
                onClick = onCycleInputMode,
            )
        }
        Spacer(Modifier.width(6.dp))
    }
}

@Composable
private fun StatusItem(
    text: String,
    glyph: String? = null,
    maxTextWidth: Dp = Dp.Unspecified,
    onClick: (() -> Unit)? = null,
) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (glyph != null) CodiconGlyph(glyph, colors.statusBarFg, size = 14.sp)
        Text(
            text = text,
            color = colors.statusBarFg,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = maxTextWidth),
        )
    }
}

@Composable
private fun HorizontalDividerLine(color: Color = ValCodeTheme.colors.widgetBorder) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(color),
    )
}

@Composable
private fun VerticalDividerLine(color: Color) {
    Box(
        modifier = Modifier
            .width(1.dp)
            .fillMaxHeight()
            .background(color),
    )
}
