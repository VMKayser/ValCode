package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.EditorSurfaceView
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.overlays.WorkbenchOverlayHost
import dev.valcode.ide.ui.terminal.TerminalPanelView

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
    onViewportUpdated: (docId: Long, version: Long, line: Int, col: Int, symbol: String?) -> Unit,
    onFindQueryChange: (Int, String) -> Unit,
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
    onRespawnPty: () -> Unit,
    onClearTerminal: () -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onSendPtyInterrupt: () -> Unit,
    onResizePty: (Int, Int) -> Unit,
    onTerminalFocusChanged: (Boolean) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val density = LocalDensity.current.density

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.titleBarBg)
            .systemBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TitleBar(
                state = state,
                onOpenQuickOpen = onOpenQuickOpen,
                onOpenCommandPalette = onOpenCommandPalette,
                onToggleSplit = onToggleSplit,
                onToggleSidebar = onToggleSidebar,
                onTogglePanel = onTogglePanel,
                onToggleTheme = onToggleTheme,
            )
            HorizontalDividerLine()

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                ActivityBar(
                    active = state.activeActivity,
                    languageCount = state.languages.size,
                    onSelect = onSelectActivity,
                    onOpenSettings = { onSelectActivity(ActivitySection.SETTINGS) },
                )
                VerticalDividerLine()

                if (state.isSidebarVisible) {
                    SideBar(
                        state = state,
                        onOpenFile = onOpenFile,
                        onToggleDir = onToggleDir,
                        onOpenNewEntryDialog = onOpenNewEntryDialog,
                        onOpenSdcard = onOpenSdcard,
                        onSelectTheme = onSelectTheme,
                        onImportVsix = onImportVsix,
                        onToggleMinimap = onToggleMinimap,
                        onAdjustFontSize = onAdjustFontSize,
                        onOpenSettingsFile = onOpenSettingsFile,
                        onOpenTermuxHome = onOpenTermuxHome,
                    )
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
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        EditorPaneColumn(
                            pane = state.primaryPane,
                            isFocused = state.focusedPaneId == 1,
                            hasSecondary = state.secondaryPane != null,
                            state = state,
                            coreClient = coreClient,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            onRegisterSurface = { onRegisterSurface(1, it) },
                            onSelectTab = { onSelectTab(1, it) },
                            onCloseTab = { onCloseTab(1, it) },
                            onToggleSplit = onToggleSplit,
                            onFocusPane = { onFocusPane(1) },
                            onKeyCommand = onKeyCommand,
                            onChordHint = onChordHint,
                            onViewportUpdated = onViewportUpdated,
                            onFindQueryChange = { onFindQueryChange(1, it) },
                            onReplaceQueryChange = { onReplaceQueryChange(1, it) },
                            onReplaceAction = { onReplaceAction(1, it) },
                            onCloseFind = { onCloseFind(1) },
                            onContextMenu = onContextMenu,
                            onAdjustFontSize = onAdjustFontSize,
                        )

                        state.secondaryPane?.let { secPane ->
                            VerticalDividerLine()
                            EditorPaneColumn(
                                pane = secPane,
                                isFocused = state.focusedPaneId == 2,
                                hasSecondary = true,
                                state = state,
                                coreClient = coreClient,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                onRegisterSurface = { onRegisterSurface(2, it) },
                                onSelectTab = { onSelectTab(2, it) },
                                onCloseTab = { onCloseTab(2, it) },
                                onToggleSplit = onToggleSplit,
                                onFocusPane = { onFocusPane(2) },
                                onKeyCommand = onKeyCommand,
                                onChordHint = onChordHint,
                                onViewportUpdated = onViewportUpdated,
                                onFindQueryChange = { onFindQueryChange(2, it) },
                                onReplaceQueryChange = { onReplaceQueryChange(2, it) },
                                onReplaceAction = { onReplaceAction(2, it) },
                                onCloseFind = { onCloseFind(2) },
                                onContextMenu = onContextMenu,
                                onAdjustFontSize = onAdjustFontSize,
                            )
                        }
                    }

                    if (state.isPanelVisible) {
                        HorizontalDividerLine()
                        BottomPanel(
                            state = state,
                            onSelectTab = onSelectPanelTab,
                            onClose = onTogglePanel,
                            onConnectTermux = onConnectTermux,
                            onDisconnectTermux = onDisconnectTermux,
                            onRequestTermuxPermission = onRequestTermuxPermission,
                            onCopyTermuxSetup = onCopyTermuxSetup,
                            onOpenTermuxApp = onOpenTermuxApp,
                            onOpenBatterySettings = onOpenBatterySettings,
                            onProbeTermuxTools = onProbeTermuxTools,
                            onRespawnPty = onRespawnPty,
                            onClearTerminal = onClearTerminal,
                            onSendPtyBytes = onSendPtyBytes,
                            onSendPtyInterrupt = onSendPtyInterrupt,
                            onResizePty = onResizePty,
                            onTerminalFocusChanged = onTerminalFocusChanged,
                        )
                    }
                }
            }

            HorizontalDividerLine()
            StatusBar(
                state = state,
                onToggleTheme = onToggleTheme,
                onOpenTerminal = { onSelectPanelTab(BottomPanelTab.TERMINAL) },
            )
        }

        WorkbenchOverlayHost(
            overlay = state.overlay,
            onDismiss = onDismissOverlay,
            onQuickOpenQueryChange = onQuickOpenQueryChange,
            onOpenFile = onOpenFile,
            onCommandPaletteQueryChange = onCommandPaletteQueryChange,
            onExecuteCommand = onKeyCommand,
            onImportVsixRequested = onImportVsix,
            onToggleMinimap = onToggleMinimap,
            onCreateEntry = onCreateEntry,
        )
    }
}

@Composable
private fun TitleBar(
    state: WorkbenchUiState,
    onOpenQuickOpen: () -> Unit,
    onOpenCommandPalette: () -> Unit,
    onToggleSplit: () -> Unit,
    onToggleSidebar: () -> Unit,
    onTogglePanel: () -> Unit,
    onToggleTheme: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val workspaceName = state.workspaceRoot.substringAfterLast('/').ifEmpty { "ValCode" }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(colors.titleBarBg)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleActionIcon(Codicons.MENU, onClick = onOpenCommandPalette)
        Spacer(Modifier.width(8.dp))
        CodiconGlyph(Codicons.ARROW_LEFT, colors.activityBarInactiveFg, size = 14.sp)
        Spacer(Modifier.width(6.dp))
        CodiconGlyph(Codicons.ARROW_RIGHT, colors.activityBarInactiveFg, size = 14.sp)

        Spacer(Modifier.weight(1f))

        Row(
            modifier = Modifier
                .width(380.dp)
                .height(24.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(colors.inputBg)
                .border(1.dp, colors.inputBorder, RoundedCornerShape(5.dp))
                .clickable(onClick = onOpenQuickOpen)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            CodiconGlyph(Codicons.SEARCH, colors.activityBarInactiveFg, size = 13.sp)
            Spacer(Modifier.width(6.dp))
            Text(
                text = "$workspaceName — Buscar archivo (Ctrl+P)",
                color = colors.titleBarFg,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.weight(1f))

        TitleActionIcon(Codicons.SPLIT_HORIZONTAL, onClick = onToggleSplit)
        Spacer(Modifier.width(6.dp))
        TitleActionIcon(Codicons.LAYOUT_SIDEBAR_LEFT, onClick = onToggleSidebar)
        Spacer(Modifier.width(6.dp))
        TitleActionIcon(Codicons.LAYOUT_PANEL, onClick = onTogglePanel)
        Spacer(Modifier.width(6.dp))
        TitleActionIcon(Codicons.COLOR_MODE, onClick = onToggleTheme)
    }
}

@Composable
private fun TitleActionIcon(glyph: String, onClick: () -> Unit) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick),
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
    state: WorkbenchUiState,
    onOpenFile: (String) -> Unit,
    onToggleDir: (String) -> Unit,
    onOpenNewEntryDialog: (isDir: Boolean) -> Unit,
    onOpenSdcard: () -> Unit,
    onSelectTheme: (String) -> Unit,
    onImportVsix: () -> Unit,
    onToggleMinimap: () -> Unit,
    onAdjustFontSize: (Int) -> Unit,
    onOpenSettingsFile: () -> Unit,
    onOpenTermuxHome: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = Modifier
            .width(state.sidebarWidthDp.dp)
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
                        modifier = Modifier.clickable { onOpenNewEntryDialog(false) },
                    )
                    Text(
                        text = "+Dir",
                        color = colors.tabActiveBorderTop,
                        fontSize = 11.sp,
                        modifier = Modifier.clickable { onOpenNewEntryDialog(true) },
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
                    Text(
                        text = "/sdcard",
                        color = colors.tabActiveBorderTop,
                        fontSize = 10.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .clickable(onClick = onOpenSdcard)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }

                val activePath = state.activeTab()?.path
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
                                    end = 10.dp,
                                    top = 5.dp,
                                    bottom = 5.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (node.entry.isDir) {
                                CodiconGlyph(
                                    glyph = if (node.isExpanded) Codicons.CHEVRON_DOWN else Codicons.CHEVRON_RIGHT,
                                    tint = colors.sideBarFg,
                                    size = 13.sp,
                                )
                            } else {
                                CodiconGlyph(Codicons.FILES, colors.activityBarInactiveFg, size = 13.sp)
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
                            if (!node.entry.isDir && node.entry.languageId != "plaintext") {
                                Text(
                                    text = node.entry.languageId,
                                    color = colors.tabInactiveFg,
                                    fontSize = 10.sp,
                                    fontFamily = JetBrainsMonoFamily,
                                )
                            }
                        }
                    }
                }
            }

            ActivitySection.LANGUAGES -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "TEMAS (${state.themesList.size})",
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
                            Text("Importar .vsix", color = colors.buttonFg, fontSize = 11.sp)
                        }
                    }
                    state.themesList.forEach { tName ->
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

                    HorizontalDividerLine()
                    Text(
                        text = "LENGUAJES DECLARATIVOS (${state.languages.size})",
                        color = colors.sideBarTitleFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(state.languages, key = { it.id }) { lang ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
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
                                    fontSize = 10.sp,
                                    fontFamily = JetBrainsMonoFamily,
                                )
                            }
                        }
                    }
                }
            }

            ActivitySection.SETTINGS -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SettingToggleRow("Minimap", if (state.settings.minimapEnabled) "Activo" else "Oculto", onToggleMinimap)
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
                    SettingToggleRow("Modo de entrada", state.settings.inputMode.uppercase(), {})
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

            ActivitySection.SEARCH -> SidebarRoadmapNote("Búsqueda global en proyecto (grep-searcher) planificada en Fase 3. Usa Ctrl+F dentro del editor o Ctrl+P para Quick Open.")
            ActivitySection.SOURCE_CONTROL -> SidebarRoadmapNote("Source Control (gitoxide / Termux git) planificado en Fase 3.")
            ActivitySection.RUN_DEBUG -> SidebarRoadmapNote("Run & Debug (DAP) planificado en Fase 4.")
        }
    }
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

@Composable
private fun EditorPaneColumn(
    pane: EditorPaneState,
    isFocused: Boolean,
    hasSecondary: Boolean,
    state: WorkbenchUiState,
    coreClient: ValCodeCoreClient,
    modifier: Modifier,
    onRegisterSurface: (EditorSurfaceView) -> Unit,
    onSelectTab: (Long) -> Unit,
    onCloseTab: (Long) -> Unit,
    onToggleSplit: () -> Unit,
    onFocusPane: () -> Unit,
    onKeyCommand: (KeyCommand) -> Unit,
    onChordHint: (String?) -> Unit,
    onViewportUpdated: (docId: Long, version: Long, line: Int, col: Int, symbol: String?) -> Unit,
    onFindQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onReplaceAction: (Boolean) -> Unit,
    onCloseFind: () -> Unit,
    onContextMenu: (Float, Float) -> Unit,
    onAdjustFontSize: (Int) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val activeTab = pane.activeTab()

    Column(modifier = modifier.background(colors.editorBg)) {
        // Tab bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(35.dp)
                .background(colors.tabsBg)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            pane.tabs.forEach { tab ->
                val isSelected = tab.docId == pane.activeDocId
                Box(
                    modifier = Modifier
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
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (tab.isDirty) "${tab.title} ●" else tab.title,
                            color = if (isSelected) colors.tabActiveFg else colors.tabInactiveFg,
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { onCloseTab(tab.docId) },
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
        Row(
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
        HorizontalDividerLine()

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (activeTab == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "ValCode — Ctrl+P para abrir un archivo o Ctrl+Shift+P para comandos",
                        color = colors.tabInactiveFg,
                        fontSize = 13.sp,
                    )
                }
            } else {
                AndroidView(
                    factory = { ctx ->
                        EditorSurfaceView(ctx, coreClient).also { view ->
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
                        view.bindState(
                            newDocId = activeTab.docId,
                            newDocVersion = activeTab.version + state.mutationTick,
                            theme = state.theme,
                            fontSize = state.settings.fontSize,
                            tabSize = state.settings.tabSize,
                            minimap = state.settings.minimapEnabled,
                        )
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (pane.findVisible) {
                FindReplaceWidget(
                    pane = pane,
                    onFindChange = onFindQueryChange,
                    onReplaceChange = onReplaceQueryChange,
                    onReplaceNext = { onReplaceAction(false) },
                    onReplaceAll = { onReplaceAction(true) },
                    onClose = onCloseFind,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun FindReplaceWidget(
    pane: EditorPaneState,
    onFindChange: (String) -> Unit,
    onReplaceChange: (String) -> Unit,
    onReplaceNext: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = modifier
            .width(340.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(colors.panelBg)
            .border(1.dp, colors.panelBorder, RoundedCornerShape(5.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CompactInputBox(pane.findQuery, "Buscar...", onFindChange, Modifier.weight(1f))
            Text(
                text = "${pane.findMatchCount} res",
                color = colors.tabInactiveFg,
                fontSize = 11.sp,
                fontFamily = JetBrainsMonoFamily,
            )
            Box(modifier = Modifier.clickable(onClick = onClose)) {
                CodiconGlyph(Codicons.CLOSE, colors.panelTitleInactiveFg, size = 14.sp)
            }
        }
        if (pane.replaceVisible) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactInputBox(pane.replaceQuery, "Reemplazar...", onReplaceChange, Modifier.weight(1f))
                Text(
                    text = "1",
                    color = colors.buttonFg,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.buttonBg)
                        .clickable(onClick = onReplaceNext)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Text(
                    text = "Todo",
                    color = colors.buttonFg,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.buttonBg)
                        .clickable(onClick = onReplaceAll)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun CompactInputBox(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(colors.inputBg)
            .border(1.dp, colors.inputBorder, RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        if (value.isEmpty()) {
            Text(placeholder, color = colors.tabInactiveFg, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = colors.inputFg, fontSize = 11.sp, fontFamily = JetBrainsMonoFamily),
            cursorBrush = SolidColor(colors.editorCursorFg),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun BottomPanel(
    state: WorkbenchUiState,
    onSelectTab: (BottomPanelTab) -> Unit,
    onClose: () -> Unit,
    onConnectTermux: () -> Unit,
    onDisconnectTermux: () -> Unit,
    onRequestTermuxPermission: () -> Unit,
    onCopyTermuxSetup: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onProbeTermuxTools: () -> Unit,
    onRespawnPty: () -> Unit,
    onClearTerminal: () -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onSendPtyInterrupt: () -> Unit,
    onResizePty: (Int, Int) -> Unit,
    onTerminalFocusChanged: (Boolean) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val panelHeight = if (state.activePanelTab == BottomPanelTab.TERMINAL) 230.dp else 170.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(panelHeight)
            .background(colors.panelBg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BottomPanelTab.entries.forEach { tab ->
                val active = tab == state.activePanelTab
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .clickable { onSelectTab(tab) }
                        .padding(end = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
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
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                CodiconGlyph(Codicons.CLOSE, colors.panelTitleInactiveFg, size = 14.sp)
            }
        }
        HorizontalDividerLine()
        when (state.activePanelTab) {
            BottomPanelTab.TERMINAL -> {
                TerminalPanelView(
                    agentStatus = state.agentStatus,
                    termuxEnv = state.termuxEnv,
                    ptyChannelId = state.ptyChannelId,
                    ptyExitCode = state.ptyExitCode,
                    snapshot = state.terminalSnapshot,
                    isConnecting = state.isConnectingAgent,
                    setupCommand = state.termuxSetupCommand,
                    onConnectTermux = onConnectTermux,
                    onDisconnectTermux = onDisconnectTermux,
                    onRequestPermission = onRequestTermuxPermission,
                    onCopySetupCommand = onCopyTermuxSetup,
                    onOpenTermuxApp = onOpenTermuxApp,
                    onOpenBatterySettings = onOpenBatterySettings,
                    onProbeTools = onProbeTermuxTools,
                    onRespawnShell = onRespawnPty,
                    onClearBuffer = onClearTerminal,
                    onSendPtyBytes = onSendPtyBytes,
                    onSendInterrupt = onSendPtyInterrupt,
                    onResizePty = onResizePty,
                    onTerminalFocusChanged = onTerminalFocusChanged,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> {
                Box(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    val outputLine = if (state.agentStatus.connected) {
                        "[ValCode Core v${state.engineInfo.coreVersion}] Termux ARM64 PID ${state.agentStatus.pid} conectado (${state.agentStatus.lastRttMs} ms) · Tree-sitter (${state.engineInfo.treeSitterCount}) + Syntect (${state.engineInfo.textmateCount}+)"
                    } else {
                        "[ValCode Core v${state.engineInfo.coreVersion}] Tree-sitter (${state.engineInfo.treeSitterCount}) + Syntect (${state.engineInfo.textmateCount}+) listos"
                    }
                    Text(
                        text = when (state.activePanelTab) {
                            BottomPanelTab.TERMINAL -> ""
                            BottomPanelTab.PROBLEMS -> "0 errores, 0 advertencias (LSP en Fase 3)"
                            BottomPanelTab.OUTPUT -> outputLine
                            BottomPanelTab.DEBUG_CONSOLE -> "Debug Adapter Protocol (DAP) — Fase 4"
                        },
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
private fun StatusBar(
    state: WorkbenchUiState,
    onToggleTheme: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val tab = state.activeTab()
    val remoteLabel = when {
        state.isConnectingAgent -> "Conectando..."
        state.agentStatus.connected -> "Termux ARM64"
        else -> "Local Offline"
    }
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

        Spacer(Modifier.width(10.dp))
        CodiconGlyph(Codicons.GIT_BRANCH, colors.statusBarFg, size = 13.sp)
        Spacer(Modifier.width(4.dp))
        Text("develop", color = colors.statusBarFg, fontSize = 11.sp)

        if (!state.statusMessage.isNullOrEmpty()) {
            Spacer(Modifier.width(14.dp))
            Text(
                text = state.statusMessage,
                color = colors.tabActiveBorderTop,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.weight(1f))

        Text(
            text = "Ln ${state.cursorLine}, Col ${state.cursorCol}  |  Spaces: ${state.settings.tabSize}  |  UTF-8  |  ${tab?.lineEnding ?: "LF"}  |  ${tab?.languageId ?: "plaintext"}  |  ${state.theme.name}",
            color = colors.statusBarFg,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clickable(onClick = onToggleTheme)
                .padding(horizontal = 8.dp),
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
