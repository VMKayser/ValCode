package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.valcode.ide.bridge.CoreDapAction
import dev.valcode.ide.bridge.CoreFindMove
import dev.valcode.ide.bridge.CoreFindQuery
import dev.valcode.ide.bridge.CoreFindStatus
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.marketplace.MarketplaceExtension
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.EditorScrollMemory
import dev.valcode.ide.ui.editor.EditorSurfaceView
import dev.valcode.ide.ui.editor.InputMode
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.TouchAccessoryBar
import dev.valcode.ide.ui.icons.SvgIconCache
import kotlinx.coroutines.delay
import dev.valcode.ide.ui.overlays.WorkbenchOverlayHost
import dev.valcode.ide.ui.terminal.TerminalPanelView

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkbenchShell(
    state: WorkbenchUiState,
    coreClient: ValCodeCoreClient,
    onRegisterSurface: (Int, EditorSurfaceView) -> Unit,
    onToggleTheme: () -> Unit,
    onSelectTheme: (String) -> Unit,
    onSelectActivity: (ActivitySection) -> Unit,
    onToggleSidebar: () -> Unit,
    onResizeSidebar: (Float) -> Unit,
    onTogglePanel: () -> Unit,
    onSelectPanelTab: (BottomPanelTab) -> Unit,
    onOpenFile: (String) -> Unit,
    onToggleDir: (String) -> Unit,
    onOpenNewEntryDialog: (isDir: Boolean) -> Unit,
    onCreateEntry: (parentDir: String, name: String, isDir: Boolean) -> Unit,
    onOpenSdcard: () -> Unit,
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
    onQuickOpenQueryChange: (String) -> Unit,
    onOpenCommandPalette: () -> Unit,
    onCommandPaletteQueryChange: (String) -> Unit,
    onContextMenu: (Float, Float) -> Unit,
    onDismissOverlay: () -> Unit,
    onImportVsix: () -> Unit,
    onToggleMinimap: () -> Unit,
    onAdjustFontSize: (Int) -> Unit,
    onOpenSettingsFile: () -> Unit,
    onOpenTermuxHome: () -> Unit,
    onConnectTermux: () -> Unit,
    onDisconnectTermux: () -> Unit,
    onRequestTermuxPermission: () -> Unit,
    onCopyTermuxSetup: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onProbeTermuxTools: () -> Unit,
    onSelectTerminalTab: (Int) -> Unit,
    onNewTerminalTab: () -> Unit,
    onNewLocalTerminalTab: () -> Unit,
    onShowTermuxSetup: (Boolean) -> Unit,
    onCloseTerminalTab: (Int) -> Unit,
    onClearTerminal: () -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onSendPtyInterrupt: () -> Unit,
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
    onSelectLanguage: (String) -> Unit,
    onInstallLanguageTool: (String) -> Unit,
    onInsertCompletion: (String) -> Unit,
    onSelectExtensionsSubTab: (ExtensionsSubTab) -> Unit,
    onMarketplaceQueryChange: (String) -> Unit,
    onRunMarketplaceSearch: (query: String, category: String?) -> Unit,
    onInstallMarketplaceExtension: (MarketplaceExtension) -> Unit,
    onUninstallExtension: (slug: String) -> Unit,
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
    onInstallWasmPlugin: () -> Unit,
    onUninstallWasmPlugin: (pluginId: String) -> Unit,
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit,
    onCycleInputMode: () -> Unit,
    onTouchInsertText: (String) -> Unit,
    onTouchMoveCursor: (CoreMoveDir) -> Unit,
    onTouchShowKeyboard: () -> Unit,
    onSelectTopMenu: (TopMenuCategory?) -> Unit = {},
    onExitZenMode: () -> Unit = {},
    onNavigateBack: () -> Unit = {},
    onNavigateForward: () -> Unit = {},
    onOpenGoToLine: () -> Unit = {},
    onGoToLine: (Int, Int) -> Unit = { _, _ -> },
    onGoToSymbolJump: (Int, Int) -> Unit = { _, _ -> },
    onOpenRenameDialog: (path: String, currentName: String, isDir: Boolean) -> Unit = { _, _, _ -> },
    onRenameEntry: (oldPath: String, newName: String, isDir: Boolean) -> Unit = { _, _, _ -> },
    onOpenDeleteDialog: (path: String, name: String, isDir: Boolean) -> Unit = { _, _, _ -> },
    onDeleteEntry: (path: String, isDir: Boolean) -> Unit = { _, _ -> },
    onToggleStickyScroll: () -> Unit = {},
    onToggleWordWrap: () -> Unit = {},
    onToggleKeyboardSuggestions: () -> Unit = {},
    onToggleAutoSave: () -> Unit = {},
    onOpenKeybindings: () -> Unit = {},
    onResizeBottomPanel: (Float) -> Unit = {},
    onToggleMaximizeBottomPanel: () -> Unit = {},
    onCopyTerminalText: (String) -> Unit = {},
    onReadClipboardText: () -> String = { "" },
    onWindowLayout: (sidebarAsDrawer: Boolean) -> Unit = {},
    isTerminalFocused: Boolean = false,
    onOpenFolder: () -> Unit = {},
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
                languageCount = state.languages.size,
                onSelect = onSelectActivity,
                onOpenSettings = { onSelectActivity(ActivitySection.SETTINGS) },
            )
        }
        val sideBar = @Composable { modifier: Modifier ->
            SideBar(
                modifier = modifier,
                state = state,
                touch = touch,
                coreClient = coreClient,
                onOpenFile = onOpenFile,
                onToggleDir = onToggleDir,
                onOpenNewEntryDialog = onOpenNewEntryDialog,
                onOpenRenameDialog = onOpenRenameDialog,
                onOpenDeleteDialog = onOpenDeleteDialog,
                onOpenSdcard = onOpenSdcard,
                onOpenFolder = onOpenFolder,
                onSelectTheme = onSelectTheme,
                onSelectIconTheme = onSelectIconTheme,
                onImportVsix = onImportVsix,
                onToggleMinimap = onToggleMinimap,
                onToggleStickyScroll = onToggleStickyScroll,
                onToggleWordWrap = onToggleWordWrap,
                onToggleKeyboardSuggestions = onToggleKeyboardSuggestions,
                onToggleAutoSave = onToggleAutoSave,
                onOpenKeybindings = onOpenKeybindings,
                onAdjustFontSize = onAdjustFontSize,
                onOpenSettingsFile = onOpenSettingsFile,
                onOpenTermuxHome = onOpenTermuxHome,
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
                onProbeTools = onProbeTermuxTools,
                onSelectLanguage = onSelectLanguage,
                onInstallLanguageTool = onInstallLanguageTool,
                onSelectExtensionsSubTab = onSelectExtensionsSubTab,
                onMarketplaceQueryChange = onMarketplaceQueryChange,
                onRunMarketplaceSearch = onRunMarketplaceSearch,
                onInstallMarketplaceExtension = onInstallMarketplaceExtension,
                onUninstallExtension = onUninstallExtension,
                onStartDebug = onStartDebug,
                onDapAction = onDapAction,
                onSelectDapFrame = onSelectDapFrame,
                onDapArgsChange = onDapArgsChange,
                onAddWatchExpr = onAddWatchExpr,
                onRemoveWatchExpr = onRemoveWatchExpr,
                onClearBreakpoints = onClearBreakpoints,
                onInstallWasmPlugin = onInstallWasmPlugin,
                onUninstallWasmPlugin = onUninstallWasmPlugin,
                onRunWasmPlugin = onRunWasmPlugin,
                onCycleInputMode = onCycleInputMode,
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
            if (layout.showTitleBar) HorizontalDividerLine()

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (!state.isZenMode && !layout.activityBarInDrawer) {
                        activityBar()
                        VerticalDividerLine()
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
                                scrollMemory = scrollMemory,
                                onReplaceQueryChange = { onReplaceQueryChange(1, it) },
                                onReplaceAction = { onReplaceAction(1, it) },
                                onCloseFind = { onCloseFind(1) },
                                onContextMenu = onContextMenu,
                                onAdjustFontSize = onAdjustFontSize,
                                onToggleBreakpoint = onToggleBreakpoint,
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
                                    scrollMemory = scrollMemory,
                                    onReplaceQueryChange = { onReplaceQueryChange(2, it) },
                                    onReplaceAction = { onReplaceAction(2, it) },
                                    onCloseFind = { onCloseFind(2) },
                                    onContextMenu = onContextMenu,
                                    onAdjustFontSize = onAdjustFontSize,
                                    onToggleBreakpoint = onToggleBreakpoint,
                                )
                            } },
                        )

                        if (state.isPanelVisible && !state.isZenMode && layout.panelSpace != PanelSpace.NONE) {
                            if (layout.panelSpace != PanelSpace.SHARED) HorizontalDividerLine() else Box(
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
                                        .background(colors.panelBorder),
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
                                onConnectTermux = onConnectTermux,
                                onDisconnectTermux = onDisconnectTermux,
                                onRequestTermuxPermission = onRequestTermuxPermission,
                                onCopyTermuxSetup = onCopyTermuxSetup,
                                onOpenTermuxApp = onOpenTermuxApp,
                                onOpenBatterySettings = onOpenBatterySettings,
                                onProbeTermuxTools = onProbeTermuxTools,
                                onSelectTerminalTab = onSelectTerminalTab,
                                onNewTerminalTab = onNewTerminalTab,
                                onNewLocalTerminalTab = onNewLocalTerminalTab,
                                onShowTermuxSetup = onShowTermuxSetup,
                                onCloseTerminalTab = onCloseTerminalTab,
                                onClearTerminal = onClearTerminal,
                                onSendPtyBytes = onSendPtyBytes,
                                onSendPtyInterrupt = onSendPtyInterrupt,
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
                StatusToast(
                    message = state.statusMessage,
                    enabled = layout.compactChrome || !layout.showStatusBar,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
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
                    onEscape = onDismissOverlay,
                )
            }

            if (!state.isZenMode && layout.showStatusBar) {
                HorizontalDividerLine()
                StatusBar(
                    state = state,
                    compact = layout.compactChrome,
                    onToggleTheme = onToggleTheme,
                    onOpenTerminal = { onSelectPanelTab(BottomPanelTab.TERMINAL) },
                    onOpenProblems = { onSelectPanelTab(BottomPanelTab.PROBLEMS) },
                    onOpenSourceControl = { onSelectActivity(ActivitySection.SOURCE_CONTROL) },
                    onOpenRunDebug = { onSelectActivity(ActivitySection.RUN_DEBUG) },
                    onOpenLanguagePicker = onOpenLanguagePicker,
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
                onOpenFolder = onOpenFolder,
                onDismiss = { onSelectTopMenu(null) },
                onExecuteCommand = onKeyCommand,
                onOpenSdcard = onOpenSdcard,
                onOpenTermuxHome = onOpenTermuxHome,
                onToggleAutoSave = onToggleAutoSave,
                onToggleMinimap = onToggleMinimap,
                onToggleStickyScroll = onToggleStickyScroll,
                onConnectTermux = onConnectTermux,
                onDisconnectTermux = onDisconnectTermux,
                onProbeTermuxTools = onProbeTermuxTools,
                onClearTerminal = onClearTerminal,
            )
        }

        WorkbenchOverlayHost(
            overlay = state.overlay,
            languages = state.languages,
            wasmPlugins = state.wasmPlugins,
            engineInfo = state.engineInfo,
            themesCount = state.themesList.size,
            installedExtensionsCount = state.installedExtensions.size,
            activeInputModeLabel = if (state.effectiveInputMode == InputMode.TOUCH) "Táctil" else "Desktop",
            onDismiss = onDismissOverlay,
            onQuickOpenQueryChange = onQuickOpenQueryChange,
            onOpenFile = onOpenFile,
            onCommandPaletteQueryChange = onCommandPaletteQueryChange,
            onExecuteCommand = onKeyCommand,
            onImportVsixRequested = onImportVsix,
            onToggleMinimap = onToggleMinimap,
            onToggleStickyScroll = onToggleStickyScroll,
            onToggleAutoSave = onToggleAutoSave,
            onCreateEntry = onCreateEntry,
            onRenameEntry = onRenameEntry,
            onDeleteEntry = onDeleteEntry,
            onSelectLanguage = onSelectLanguage,
            onInsertCompletion = onInsertCompletion,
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
                VerticalDividerLine()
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
            .border(1.dp, colors.panelBorder, RoundedCornerShape(6.dp))
            .clickable(onClickLabel = "Cerrar aviso") { visible = false }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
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
                VerticalDividerLine()
            }
            sideBar(Modifier.weight(1f))
            VerticalDividerLine()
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
    languageCount: Int,
    onSelect: (ActivitySection) -> Unit,
    onOpenSettings: () -> Unit,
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
                if (section == ActivitySection.LANGUAGES) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 6.dp, bottom = 6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.activityBarBadgeBg)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = languageCount.toString(),
                            color = colors.activityBarBadgeFg,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.weight(1f))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clickable(onClick = onOpenSettings),
            contentAlignment = Alignment.Center,
        ) {
            if (active == ActivitySection.SETTINGS) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(colors.activityBarActiveBorder),
                )
            }
            CodiconGlyph(
                Codicons.SETTINGS_GEAR,
                if (active == ActivitySection.SETTINGS) colors.activityBarFg else colors.activityBarInactiveFg,
                size = 20.sp,
            )
        }
    }
}

@Composable
private fun SideBar(
    modifier: Modifier,
    state: WorkbenchUiState,
    touch: Boolean,
    coreClient: ValCodeCoreClient,
    onOpenFile: (String) -> Unit,
    onToggleDir: (String) -> Unit,
    onOpenNewEntryDialog: (isDir: Boolean) -> Unit,
    onOpenRenameDialog: (path: String, currentName: String, isDir: Boolean) -> Unit,
    onOpenDeleteDialog: (path: String, name: String, isDir: Boolean) -> Unit,
    onOpenSdcard: () -> Unit,
    onOpenFolder: () -> Unit,
    onSelectTheme: (String) -> Unit,
    onSelectIconTheme: (String) -> Unit,
    onImportVsix: () -> Unit,
    onToggleMinimap: () -> Unit,
    onToggleStickyScroll: () -> Unit,
    onToggleWordWrap: () -> Unit,
    onToggleKeyboardSuggestions: () -> Unit,
    onToggleAutoSave: () -> Unit,
    onOpenKeybindings: () -> Unit,
    onAdjustFontSize: (Int) -> Unit,
    onOpenSettingsFile: () -> Unit,
    onOpenTermuxHome: () -> Unit,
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
    onProbeTools: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onInstallLanguageTool: (String) -> Unit,
    onSelectExtensionsSubTab: (ExtensionsSubTab) -> Unit,
    onMarketplaceQueryChange: (String) -> Unit,
    onRunMarketplaceSearch: (query: String, category: String?) -> Unit,
    onInstallMarketplaceExtension: (MarketplaceExtension) -> Unit,
    onUninstallExtension: (slug: String) -> Unit,
    onStartDebug: () -> Unit,
    onDapAction: (CoreDapAction) -> Unit,
    onSelectDapFrame: (Long) -> Unit,
    onDapArgsChange: (String) -> Unit,
    onAddWatchExpr: (String) -> Unit,
    onRemoveWatchExpr: (String) -> Unit,
    onClearBreakpoints: () -> Unit,
    onInstallWasmPlugin: () -> Unit,
    onUninstallWasmPlugin: (pluginId: String) -> Unit,
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit,
    onCycleInputMode: () -> Unit,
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
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = state.activeActivity.title,
                color = colors.sideBarTitleFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
            )
            if (state.activeActivity == ActivitySection.EXPLORER) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "+Archivo",
                        color = colors.tabActiveBorderTop,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clickable { onOpenNewEntryDialog(false) }
                            .padding(horizontal = 2.dp, vertical = if (touch) 9.dp else 2.dp),
                    )
                    Text(
                        text = "+Dir",
                        color = colors.tabActiveBorderTop,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .clickable { onOpenNewEntryDialog(true) }
                            .padding(horizontal = 2.dp, vertical = if (touch) 9.dp else 2.dp),
                    )
                }
            }
        }

        when (state.activeActivity) {
            ActivitySection.EXPLORER -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = state.workspaceRoot.substringAfterLast('/').uppercase(),
                        color = colors.sideBarTitleFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.agentStatus.connected) {
                        Text(
                            text = "Termux",
                            color = colors.statusBarRemoteBg,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .clickable(onClick = onOpenTermuxHome)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    val linkPadding = Modifier.padding(horizontal = 6.dp, vertical = if (touch) 8.dp else 2.dp)
                    Text(
                        text = "Abrir carpeta",
                        color = colors.tabActiveBorderTop,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .clickable(onClick = onOpenFolder)
                            .then(linkPadding),
                    )
                    Text(
                        text = "/sdcard",
                        color = colors.tabActiveBorderTop,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .clickable(onClick = onOpenSdcard)
                            .then(linkPadding),
                    )
                }

                val activePath = state.activeTab()?.path
                val rowPadding = if (touch) 2.dp else 5.dp
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(state.fileTree, key = { it.entry.path }) { node ->
                        val isActive = node.entry.path == activePath
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isActive) colors.listActiveSelectionBg else colors.sideBarBg)
                                .clickable {
                                    if (node.entry.isDir) onToggleDir(node.entry.path)
                                    else onOpenFile(node.entry.path)
                                }
                                .padding(
                                    start = (10 + node.depth * 14).dp,
                                    end = if (touch) 4.dp else 10.dp,
                                    top = rowPadding,
                                    bottom = rowPadding,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (node.entry.isDir) {
                                CodiconGlyph(
                                    glyph = if (node.isExpanded) Codicons.CHEVRON_DOWN else Codicons.CHEVRON_RIGHT,
                                    tint = colors.sideBarFg,
                                    size = 13.sp,
                                )
                                Spacer(Modifier.width(4.dp))
                                FileOrFolderIcon(
                                    name = node.entry.name,
                                    isDir = true,
                                    isExpanded = node.isExpanded,
                                    languageId = "",
                                    iconThemeName = state.settings.iconTheme,
                                    coreClient = coreClient,
                                    fallbackGlyph = Codicons.FILES,
                                    tint = colors.sideBarFg,
                                    size = 13.dp,
                                )
                            } else {
                                FileOrFolderIcon(
                                    name = node.entry.name,
                                    isDir = false,
                                    isExpanded = false,
                                    languageId = node.entry.languageId,
                                    iconThemeName = state.settings.iconTheme,
                                    coreClient = coreClient,
                                    fallbackGlyph = Codicons.FILES,
                                    tint = colors.activityBarInactiveFg,
                                    size = 14.dp,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = node.entry.name,
                                color = if (isActive) colors.listActiveSelectionFg else colors.sideBarFg,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TreeRowAction("✎", "Renombrar ${node.entry.name}", colors.tabInactiveFg, touch) {
                                onOpenRenameDialog(node.entry.path, node.entry.name, node.entry.isDir)
                            }
                            TreeRowAction("×", "Eliminar ${node.entry.name}", colors.errorFg.copy(alpha = 0.85f), touch) {
                                onOpenDeleteDialog(node.entry.path, node.entry.name, node.entry.isDir)
                            }
                        }
                    }
                }
            }

            ActivitySection.LANGUAGES -> {
                ExtensionsAndLanguagesSideBar(
                    state = state,
                    onSelectSubTab = onSelectExtensionsSubTab,
                    onMarketplaceQueryChange = onMarketplaceQueryChange,
                    onRunMarketplaceSearch = onRunMarketplaceSearch,
                    onInstallMarketplaceExtension = onInstallMarketplaceExtension,
                    onUninstallExtension = onUninstallExtension,
                    onImportVsix = onImportVsix,
                    onSelectTheme = onSelectTheme,
                    onSelectIconTheme = onSelectIconTheme,
                    onInstallWasmPlugin = onInstallWasmPlugin,
                    onUninstallWasmPlugin = onUninstallWasmPlugin,
                    onRunWasmPlugin = onRunWasmPlugin,
                    onProbeTools = onProbeTools,
                    onSelectLanguage = onSelectLanguage,
                    onInstallLanguageTool = onInstallLanguageTool,
                )
            }

            ActivitySection.SETTINGS -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SettingToggleRow("Minimap", if (state.settings.minimapEnabled) "Activo" else "Oculto", onToggleMinimap)
                    SettingToggleRow("Sticky Scroll", if (state.settings.stickyScrollEnabled) "Activo" else "Oculto", onToggleStickyScroll)
                    SettingToggleRow("Ajuste de línea (Alt+Z)", state.settings.wordWrap, onToggleWordWrap)
                    SettingToggleRow(
                        "Sugerencias del teclado",
                        if (state.settings.keyboardSuggestions) "Activas" else "Desactivadas",
                        onToggleKeyboardSuggestions,
                    )
                    SettingToggleRow(
                        "Auto-guardado",
                        if (state.settings.autoSave == "afterDelay") "Tras pausa" else "Manual",
                        onToggleAutoSave,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Fuente (${state.settings.fontSize}sp)", color = colors.sideBarFg, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(colors.inputBg)
                                    .clickable { onAdjustFontSize(-1) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("-", color = colors.inputFg, fontSize = 12.sp) }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(colors.inputBg)
                                    .clickable { onAdjustFontSize(1) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("+", color = colors.inputFg, fontSize = 12.sp) }
                        }
                    }
                    SettingToggleRow(
                        label = "Modo de entrada",
                        value = "${state.settings.inputMode.uppercase()} (${if (state.effectiveInputMode == InputMode.TOUCH) "Táctil" else "Desktop"})",
                        onClick = onCycleInputMode,
                    )
                    SettingToggleRow(
                        label = "Iconos (.vsix)",
                        value = state.settings.iconTheme,
                        onClick = {
                            val list = state.iconThemesList
                            if (list.size > 1) {
                                val nextIdx = (list.indexOf(state.settings.iconTheme) + 1) % list.size
                                onSelectIconTheme(list[nextIdx])
                            } else {
                                onSelectExtensionsSubTab(ExtensionsSubTab.INSTALLED)
                            }
                        },
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.inputBg)
                            .border(1.dp, colors.panelBorder, RoundedCornerShape(4.dp))
                            .clickable(onClick = onOpenKeybindings)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Atajos de teclado (Ctrl+K Ctrl+R)", color = colors.sideBarFg, fontSize = 11.5.sp)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.buttonBg)
                            .clickable(onClick = onOpenSettingsFile)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Abrir settings.json", color = colors.buttonFg, fontSize = 12.sp)
                    }
                }
            }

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
                    onOpenFile = onOpenFile,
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

/** Con el dedo hacen falta objetivos grandes: borrar y renombrar están uno junto al otro. */
@Composable
private fun TreeRowAction(symbol: String, description: String, tint: Color, touch: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .then(if (touch) Modifier.size(width = 40.dp, height = 38.dp) else Modifier.width(20.dp))
            .clip(RoundedCornerShape(4.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = tint, fontSize = if (touch) 15.sp else 12.sp)
    }
}

@Composable
private fun FileOrFolderIcon(
    name: String,
    isDir: Boolean,
    isExpanded: Boolean,
    languageId: String,
    iconThemeName: String,
    coreClient: ValCodeCoreClient,
    fallbackGlyph: String,
    tint: Color,
    size: Dp = 14.dp,
) {
    val iconPath = remember(name, isDir, isExpanded, languageId, iconThemeName) {
        if (iconThemeName == "codicons-default") null
        else coreClient.resolveFileIcon(name, isDir, isExpanded, languageId)
    }
    val bmp = remember(iconPath) { SvgIconCache.loadOrNull(iconPath) }
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = null,
            modifier = Modifier.size(size),
        )
    } else {
        CodiconGlyph(fallbackGlyph, tint, size = size.value.sp)
    }
}

@Composable
private fun ExtensionsAndLanguagesSideBar(
    state: WorkbenchUiState,
    onSelectSubTab: (ExtensionsSubTab) -> Unit,
    onMarketplaceQueryChange: (String) -> Unit,
    onRunMarketplaceSearch: (query: String, category: String?) -> Unit,
    onInstallMarketplaceExtension: (MarketplaceExtension) -> Unit,
    onUninstallExtension: (slug: String) -> Unit,
    onImportVsix: () -> Unit,
    onSelectTheme: (String) -> Unit,
    onSelectIconTheme: (String) -> Unit,
    onInstallWasmPlugin: () -> Unit,
    onUninstallWasmPlugin: (pluginId: String) -> Unit,
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit,
    onProbeTools: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onInstallLanguageTool: (String) -> Unit,
) {
    val colors = ValCodeTheme.colors
    Column(modifier = Modifier.fillMaxSize()) {
        // Sub-pestañas nativas: Tienda Open VSX | Instaladas | Plugins WASM | LSPs Termux
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            ExtensionsSubTab.entries.forEach { tab ->
                val active = state.extensionsSubTab == tab
                val label = when (tab) {
                    ExtensionsSubTab.MARKETPLACE -> "Tienda"
                    ExtensionsSubTab.INSTALLED -> "Instaladas (${state.installedExtensions.size})"
                    ExtensionsSubTab.PLUGINS -> "Plugins (${state.wasmPlugins.size})"
                    ExtensionsSubTab.LSPS -> "LSPs"
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (active) colors.buttonBg else colors.inputBg)
                        .border(1.dp, if (active) colors.focusBorder else colors.panelBorder, RoundedCornerShape(3.dp))
                        .clickable { onSelectSubTab(tab) }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = label,
                        color = if (active) colors.buttonFg else colors.sideBarFg,
                        fontSize = 10.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
        HorizontalDividerLine()

        when (state.extensionsSubTab) {
            ExtensionsSubTab.MARKETPLACE -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(3.dp))
                                .background(colors.inputBg)
                                .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                        ) {
                            if (state.marketplaceQuery.isEmpty()) {
                                Text("Buscar en Open VSX...", color = colors.tabInactiveFg, fontSize = 11.sp)
                            }
                            BasicTextField(
                                value = state.marketplaceQuery,
                                onValueChange = onMarketplaceQueryChange,
                                singleLine = true,
                                textStyle = TextStyle(color = colors.inputFg, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily),
                                cursorBrush = SolidColor(colors.editorCursorFg),
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = { onRunMarketplaceSearch(state.marketplaceQuery, state.marketplaceCategory) },
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .background(colors.buttonBg)
                                .clickable { onRunMarketplaceSearch(state.marketplaceQuery, state.marketplaceCategory) }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                        ) {
                            Text(if (state.isLoadingMarketplace) "..." else "Ir", color = colors.buttonFg, fontSize = 10.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val chips = listOf(
                            null to "Populares",
                            "Themes" to "Temas",
                            "Icon Themes" to "Iconos SVG",
                            "Programming Languages" to "Lenguajes",
                        )
                        chips.forEach { (cat, title) ->
                            val selected = state.marketplaceCategory == cat
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(if (selected) colors.tabActiveBorderTop.copy(alpha = 0.25f) else colors.inputBg)
                                    .clickable { onRunMarketplaceSearch(state.marketplaceQuery, cat) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(title, color = colors.sideBarFg, fontSize = 10.sp)
                            }
                        }
                    }

                    Text(
                        text = "Open VSX nativo: temas, iconos SVG y gramáticas en 1 clic (scripts JS bloqueados; usa pestaña Plugins para WASM).",
                        color = colors.tabInactiveFg,
                        fontSize = 10.sp,
                    )

                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(state.marketplaceResults, key = { it.id }) { ext ->
                            val isInstalling = state.installingExtensionId == ext.id
                            val isInstalled = state.installedExtensions.any {
                                it.name.equals(ext.displayName, ignoreCase = true) ||
                                    it.name.equals(ext.name, ignoreCase = true)
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(colors.panelBg)
                                    .border(1.dp, colors.panelBorder, RoundedCornerShape(4.dp))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = ext.displayName,
                                        color = colors.editorFg,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(if (isInstalled) colors.inputBg else colors.buttonBg)
                                            .clickable(enabled = !isInstalling) { onInstallMarketplaceExtension(ext) }
                                            .padding(horizontal = 7.dp, vertical = 3.dp),
                                    ) {
                                        Text(
                                            text = when {
                                                isInstalling -> "..."
                                                isInstalled -> "Reinstalar"
                                                else -> "Instalar"
                                            },
                                            color = if (isInstalled) colors.tabActiveBorderTop else colors.buttonFg,
                                            fontSize = 10.sp,
                                        )
                                    }
                                }
                                Text(
                                    text = "${ext.namespace} · v${ext.version} · ${formatDownloads(ext.downloadCount)}",
                                    color = colors.tabInactiveFg,
                                    fontSize = 10.sp,
                                    fontFamily = JetBrainsMonoFamily,
                                )
                                if (ext.description.isNotBlank()) {
                                    Text(
                                        text = ext.description,
                                        color = colors.sideBarFg,
                                        fontSize = 11.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            ExtensionsSubTab.INSTALLED -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "PAQUETES (${state.installedExtensions.size})",
                            color = colors.sideBarTitleFg,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.buttonBg)
                                .clickable(onClick = onImportVsix)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Importar .vsix", color = colors.buttonFg, fontSize = 10.sp)
                        }
                    }
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(state.installedExtensions, key = { it.slug }) { ext ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ext.name, color = colors.editorFg, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = "v${ext.version} · ${ext.themes.size} temas, ${ext.grammars.size} gramáticas, ${ext.iconThemes.size} iconos",
                                        color = colors.tabInactiveFg,
                                        fontSize = 10.sp,
                                    )
                                }
                                Text(
                                    text = "Quitar",
                                    color = colors.errorFg,
                                    fontSize = 10.sp,
                                    modifier = Modifier
                                        .clickable { onUninstallExtension(ext.slug) }
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                        item {
                            HorizontalDividerLine()
                            Text(
                                text = "ICONOS DE ARCHIVO (${state.iconThemesList.size})",
                                color = colors.sideBarTitleFg,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        items(state.iconThemesList, key = { "icon:$it" }) { iName ->
                            val active = iName == state.settings.iconTheme
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (active) colors.listActiveSelectionBg else colors.sideBarBg)
                                    .clickable { onSelectIconTheme(iName) }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (active) {
                                    CodiconGlyph(Codicons.CHECK, colors.listActiveSelectionFg, size = 12.sp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    text = iName,
                                    color = if (active) colors.listActiveSelectionFg else colors.sideBarFg,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        item {
                            HorizontalDividerLine()
                            Text(
                                text = "TEMAS (${state.themesList.size})",
                                color = colors.sideBarTitleFg,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        items(state.themesList, key = { "theme:$it" }) { tName ->
                            val active = tName == state.theme.name
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (active) colors.listActiveSelectionBg else colors.sideBarBg)
                                    .clickable { onSelectTheme(tName) }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (active) {
                                    CodiconGlyph(Codicons.CHECK, colors.listActiveSelectionFg, size = 12.sp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    text = tName,
                                    color = if (active) colors.listActiveSelectionFg else colors.sideBarFg,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }

            ExtensionsSubTab.PLUGINS -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PLUGINS WASM (W^X)",
                                color = colors.sideBarTitleFg,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Sandbox: máx 4 MiB RAM · Fuel 5M · sin red/disco",
                                color = colors.tabInactiveFg,
                                fontSize = 9.sp,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.buttonBg)
                                .clickable(onClick = onInstallWasmPlugin)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Instalar .wasm", color = colors.buttonFg, fontSize = 10.sp)
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(state.wasmPlugins, key = { it.id }) { plugin ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(colors.panelBg)
                                    .border(1.dp, colors.panelBorder, RoundedCornerShape(4.dp))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = plugin.name,
                                        color = colors.editorFg,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (plugin.isBuiltin) "BUILTIN" else "LOCAL",
                                        color = colors.tabActiveBorderTop,
                                        fontSize = 9.sp,
                                        fontFamily = JetBrainsMonoFamily,
                                    )
                                    if (!plugin.isBuiltin) {
                                        Text(
                                            text = "Quitar",
                                            color = colors.errorFg,
                                            fontSize = 10.sp,
                                            modifier = Modifier.clickable { onUninstallWasmPlugin(plugin.id) },
                                        )
                                    }
                                }
                                Text(
                                    text = plugin.description,
                                    color = colors.sideBarFg,
                                    fontSize = 10.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    plugin.commands.forEach { cmd ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(colors.buttonBg)
                                                .clickable { onRunWasmPlugin(plugin.id, cmd.id) }
                                                .padding(horizontal = 7.dp, vertical = 3.dp),
                                        ) {
                                            Text(
                                                text = cmd.title.removePrefix("WASM: "),
                                                color = colors.buttonFg,
                                                fontSize = 10.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            ExtensionsSubTab.LSPS -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "LENGUAJES (${state.languages.size})",
                            color = colors.sideBarTitleFg,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.inputBg)
                                .border(1.dp, colors.panelBorder, RoundedCornerShape(4.dp))
                                .clickable(onClick = onProbeTools)
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        ) {
                            Text("Detectar Termux", color = colors.tabActiveBorderTop, fontSize = 10.sp)
                        }
                    }
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(state.languages, key = { it.id }) { lang ->
                            val lspCmd = lang.lspCommand
                            val installed = lspCmd != null && state.detectedToolPaths[lspCmd] != null
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectLanguage(lang.id) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = lang.name,
                                    color = colors.sideBarFg,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = lang.tier,
                                    color = colors.tabInactiveFg,
                                    fontSize = 9.sp,
                                    fontFamily = JetBrainsMonoFamily,
                                )
                                if (installed) {
                                    Text(
                                        text = "LSP OK",
                                        color = colors.editorGutterAddedBg,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                } else if (!lang.termuxInstall.isNullOrBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(colors.buttonBg.copy(alpha = 0.25f))
                                            .clickable { onInstallLanguageTool(lang.termuxInstall) }
                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                    ) {
                                        Text("Instalar", color = colors.tabActiveBorderTop, fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDownloads(count: Long): String = when {
    count >= 1_000_000 -> String.format("%.1fM", count / 1_000_000.0)
    count >= 1_000 -> String.format("%.1fK", count / 1_000.0)
    else -> count.toString()
}

@Composable
private fun SettingToggleRow(label: String, value: String, onClick: () -> Unit) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = colors.sideBarFg, fontSize = 12.sp)
        Text(value, color = colors.tabActiveBorderTop, fontSize = 12.sp, fontFamily = JetBrainsMonoFamily)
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
) {
    val colors = ValCodeTheme.colors
    val activeTab = pane.activeTab()
    val touch = state.effectiveInputMode == InputMode.TOUCH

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
                LaunchedEffect(tab.docId, isSelected) {
                    if (isSelected) tabPosition.bringIntoView()
                }
                Box(
                    modifier = Modifier
                        .bringIntoViewRequester(tabPosition)
                        .fillMaxHeight()
                        .background(if (isSelected) colors.tabActiveBg else colors.tabInactiveBg)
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
                            .padding(start = 10.dp, end = if (touch) 2.dp else 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FileOrFolderIcon(
                            name = tab.title,
                            isDir = false,
                            isExpanded = false,
                            languageId = tab.languageId,
                            iconThemeName = state.settings.iconTheme,
                            coreClient = coreClient,
                            fallbackGlyph = Codicons.FILES,
                            tint = if (isSelected) colors.tabActiveFg else colors.tabInactiveFg,
                            size = 13.dp,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (tab.isDirty) "${tab.title} ●" else tab.title,
                            color = if (isSelected) colors.tabActiveFg else colors.tabInactiveFg,
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.width(if (touch) 2.dp else 8.dp))
                        Box(
                            modifier = Modifier
                                .size(if (touch) 32.dp else 18.dp)
                                .clickable(role = Role.Button) { onCloseTab(tab.docId) }
                                .semantics { contentDescription = "Cerrar ${tab.title}" },
                            contentAlignment = Alignment.Center,
                        ) {
                            CodiconGlyph(Codicons.CLOSE, colors.tabInactiveFg, size = 12.sp)
                        }
                    }
                }
                VerticalDividerLine()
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
        HorizontalDividerLine()

        // Breadcrumbs
        if (layout.showBreadcrumbs) Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .background(colors.breadcrumbBg)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val rel = activeTab?.path?.removePrefix(state.workspaceRoot)?.trimStart('/') ?: activeTab?.title.orEmpty()
            val crumb = if (pane.breadcrumbSymbol.isNullOrEmpty()) rel else "$rel  >  ${pane.breadcrumbSymbol}"
            Text(
                text = crumb,
                color = colors.breadcrumbFg,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (layout.showBreadcrumbs) HorizontalDividerLine()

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
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (activeTab == null) {
                        EmptyEditorHints(touch = touch, onKeyCommand = {
                            onFocusPane()
                            onKeyCommand(it)
                        })
                    } else {
                        AndroidView(
                            factory = { ctx ->
                                EditorSurfaceView(ctx, coreClient, pane.paneId, scrollMemory).also { view ->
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
                                    tabSize = state.settings.tabSize,
                                    minimap = state.settings.minimapEnabled,
                                    inputMode = state.effectiveInputMode,
                                    stickyScroll = state.settings.stickyScrollEnabled,
                                    wordWrap = state.settings.wordWrap != "off",
                                    keyboardSuggestions = state.settings.keyboardSuggestions,
                                    find = pane.find.takeIf { pane.findVisible },
                                )
                            },
                            // Sin alto (la terminal ocupa todo) seguiría pintando encima de lo que tenga al lado.
                            modifier = Modifier.fillMaxSize().clipToBounds(),
                        )
                    }

                    if (pane.findVisible && !findDocked) {
                        findWidget(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, start = 8.dp, end = 16.dp))
                    }
                }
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
            .border(1.dp, colors.panelBorder, RoundedCornerShape(5.dp))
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
    onConnectTermux: () -> Unit,
    onDisconnectTermux: () -> Unit,
    onRequestTermuxPermission: () -> Unit,
    onCopyTermuxSetup: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onProbeTermuxTools: () -> Unit,
    onSelectTerminalTab: (Int) -> Unit,
    onNewTerminalTab: () -> Unit,
    onNewLocalTerminalTab: () -> Unit,
    onShowTermuxSetup: (Boolean) -> Unit,
    onCloseTerminalTab: (Int) -> Unit,
    onClearTerminal: () -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onSendPtyInterrupt: () -> Unit,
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
        HorizontalDividerLine()
        when (state.activePanelTab) {
            BottomPanelTab.TERMINAL -> {
                TerminalPanelView(
                    showToolbar = layout.showPanelToolbars,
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
                    onConnectTermux = onConnectTermux,
                    onDisconnectTermux = onDisconnectTermux,
                    onRequestPermission = onRequestTermuxPermission,
                    onCopySetupCommand = onCopyTermuxSetup,
                    onOpenTermuxApp = onOpenTermuxApp,
                    onOpenBatterySettings = onOpenBatterySettings,
                    onProbeTools = onProbeTermuxTools,
                    onSelectTerminalTab = onSelectTerminalTab,
                    onNewTerminalTab = onNewTerminalTab,
                    onNewLocalTerminalTab = onNewLocalTerminalTab,
                    showTermuxSetup = state.showTermuxSetup,
                    onShowTermuxSetup = onShowTermuxSetup,
                    onCloseTerminalTab = onCloseTerminalTab,
                    onClearBuffer = onClearTerminal,
                    onSendPtyBytes = onSendPtyBytes,
                    onSendInterrupt = onSendPtyInterrupt,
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
                        "[ValCode Core v${state.engineInfo.coreVersion}] Tree-sitter (${state.engineInfo.treeSitterCount}) + Syntect (${state.engineInfo.textmateCount}+) listos"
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
                item(key = "hdr:${fileRes.path}") {
                    Text(
                        text = fileRes.relativePath,
                        color = colors.sideBarTitleFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                    )
                }
                items(fileRes.matches, key = { "${fileRes.path}:${it.lineNumber}:${it.lineText.hashCode()}" }) { hit ->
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
        Text(code, color = colors.tabActiveBorderTop, fontSize = 10.sp, fontFamily = JetBrainsMonoFamily)
        Text(
            text = relPath.substringAfterLast('/'),
            color = colors.sideBarFg,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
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
                items(snap.variables, key = { "v:${it.name}:${it.varType.orEmpty()}" }) { v ->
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
            .border(1.dp, colors.panelBorder, RoundedCornerShape(3.dp))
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
    onToggleTheme: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenProblems: () -> Unit,
    onOpenSourceControl: () -> Unit,
    onOpenRunDebug: () -> Unit,
    onOpenLanguagePicker: () -> Unit,
    onCycleInputMode: () -> Unit,
    onOpenGoToLine: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val tab = state.activeTab()
    val remoteLabel = when {
        state.isConnectingAgent -> "Conectando..."
        state.agentStatus.connected -> if (compact) "Termux" else "Termux ${state.agentStatus.arch}"
        else -> if (compact) "Local" else "Local Offline"
    }
    val branchLabel = if (state.gitStatus.isRepo) state.gitStatus.branch else "no-git"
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
                .clickable(onClick = onOpenTerminal)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CodiconGlyph(Codicons.REMOTE, colors.statusBarRemoteFg, size = 13.sp)
            Spacer(Modifier.width(5.dp))
            Text(remoteLabel, color = colors.statusBarRemoteFg, fontSize = 11.sp)
        }

        Spacer(Modifier.width(8.dp))
        Row(
            modifier = Modifier.clickable(onClick = onOpenSourceControl).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CodiconGlyph(Codicons.GIT_BRANCH, colors.statusBarFg, size = 13.sp)
            Spacer(Modifier.width(4.dp))
            Text(
                branchLabel,
                color = colors.statusBarFg,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = if (compact) 90.dp else 220.dp),
            )
        }

        Spacer(Modifier.width(10.dp))
        Row(
            modifier = Modifier.clickable(onClick = onOpenProblems).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CodiconGlyph(Codicons.ERROR, if (errorCount > 0) colors.errorFg else colors.statusBarFg, size = 12.sp)
            Text("$errorCount", color = colors.statusBarFg, fontSize = 11.sp)
            Spacer(Modifier.width(2.dp))
            CodiconGlyph(Codicons.WARNING, if (warnCount > 0) colors.warningFg else colors.statusBarFg, size = 12.sp)
            Text("$warnCount", color = colors.statusBarFg, fontSize = 11.sp)
        }

        // En compacto no cabe: lo muestra StatusToast.
        if (!compact && !state.statusMessage.isNullOrEmpty()) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = state.statusMessage,
                color = colors.tabActiveBorderTop,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }

        Spacer(Modifier.weight(1f))

        if (compact) {
            Text(
                text = "Ln ${state.cursorLine}, Col ${state.cursorCol}",
                color = colors.statusBarFg,
                fontSize = 11.sp,
                maxLines = 1,
                modifier = Modifier.clickable(onClick = onOpenGoToLine).padding(horizontal = 6.dp),
            )
            Text(
                text = tab?.languageId ?: "plaintext",
                color = colors.tabActiveBorderTop,
                fontSize = 11.sp,
                maxLines = 1,
                modifier = Modifier.clickable(onClick = onOpenLanguagePicker).padding(start = 4.dp, end = 10.dp),
            )
            return@Row
        }
        if (state.dapSnapshot.state != "idle") {
            Text(
                text = "DAP:${state.dapSnapshot.state}  |  ",
                color = if (state.dapSnapshot.state == "stopped") colors.warningFg else colors.tabActiveBorderTop,
                fontSize = 11.sp,
                modifier = Modifier.clickable(onClick = onOpenRunDebug),
            )
        }
        if (state.lspServers.isNotEmpty()) {
            Text(
                text = "LSP:${state.lspServers.size}  |  ",
                color = colors.editorGutterAddedBg,
                fontSize = 11.sp,
            )
        }
        Text(
            text = if (state.effectiveInputMode == InputMode.TOUCH) "Táctil" else "Desktop",
            color = colors.tabActiveBorderTop,
            fontSize = 11.sp,
            modifier = Modifier.clickable(onClick = onCycleInputMode).padding(horizontal = 4.dp),
        )
        Text("  |  ", color = colors.statusBarFg, fontSize = 11.sp)
        Text(
            text = "Ln ${state.cursorLine}, Col ${state.cursorCol}",
            color = colors.statusBarFg,
            fontSize = 11.sp,
            maxLines = 1,
            modifier = Modifier.clickable(onClick = onOpenGoToLine).padding(horizontal = 3.dp),
        )
        Text(
            text = "  |  Spaces: ${state.settings.tabSize}  |  UTF-8  |  ${tab?.lineEnding ?: "LF"}  |  ",
            color = colors.statusBarFg,
            fontSize = 11.sp,
            maxLines = 1,
        )
        Text(
            text = tab?.languageId ?: "plaintext",
            color = colors.tabActiveBorderTop,
            fontSize = 11.sp,
            modifier = Modifier.clickable(onClick = onOpenLanguagePicker).padding(horizontal = 4.dp),
        )
        Text("  |  ", color = colors.statusBarFg, fontSize = 11.sp)
        Text(
            text = state.theme.name,
            color = colors.statusBarFg,
            fontSize = 11.sp,
            modifier = Modifier
                .clickable(onClick = onToggleTheme)
                .padding(horizontal = 6.dp),
        )
        CodiconGlyph(Codicons.BELL, colors.statusBarFg, size = 13.sp)
        Spacer(Modifier.width(10.dp))
    }
}

@Composable
private fun HorizontalDividerLine() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ValCodeTheme.colors.panelBorder),
    )
}

@Composable
private fun VerticalDividerLine() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .fillMaxHeight()
            .background(ValCodeTheme.colors.sideBarBorder),
    )
}
