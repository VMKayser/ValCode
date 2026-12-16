package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme

@Composable
fun WorkbenchShell(
    state: WorkbenchUiState,
    onToggleTheme: () -> Unit,
    onSelectActivity: (ActivitySection) -> Unit,
    onToggleSidebar: () -> Unit,
    onTogglePanel: () -> Unit,
    onSelectPanelTab: (BottomPanelTab) -> Unit,
    onSelectLanguage: (CoreLanguage) -> Unit,
) {
    val colors = ValCodeTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.titleBarBg)
            .systemBarsPadding(),
    ) {
        TitleBar(
            themeName = state.theme.name,
            onToggleTheme = onToggleTheme,
            onToggleSidebar = onToggleSidebar,
            onTogglePanel = onTogglePanel,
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
                onToggleTheme = onToggleTheme,
            )
            VerticalDividerLine()

            if (state.isSidebarVisible) {
                SideBar(
                    state = state,
                    onSelectLanguage = onSelectLanguage,
                )
                VerticalDividerLine()
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(colors.editorBg),
            ) {
                EditorHeaderTabs(state = state)
                HorizontalDividerLine()

                BreadcrumbsRow(state = state)
                HorizontalDividerLine()

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    RustDiagnosticsWorkspaceCard(state = state)
                }

                if (state.isPanelVisible) {
                    HorizontalDividerLine()
                    BottomPanel(
                        state = state,
                        onSelectTab = onSelectPanelTab,
                        onClose = onTogglePanel,
                    )
                }
            }
        }

        HorizontalDividerLine()
        StatusBar(state = state, onToggleTheme = onToggleTheme)
    }
}

@Composable
private fun TitleBar(
    themeName: String,
    onToggleTheme: () -> Unit,
    onToggleSidebar: () -> Unit,
    onTogglePanel: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(colors.titleBarBg)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CodiconGlyph(Codicons.MENU, colors.titleBarFg, size = 15.sp)
        Spacer(Modifier.width(10.dp))
        CodiconGlyph(Codicons.ARROW_LEFT, colors.activityBarInactiveFg, size = 14.sp)
        Spacer(Modifier.width(6.dp))
        CodiconGlyph(Codicons.ARROW_RIGHT, colors.activityBarInactiveFg, size = 14.sp)

        Spacer(Modifier.weight(1f))

        Row(
            modifier = Modifier
                .width(340.dp)
                .height(24.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(colors.inputBg)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            CodiconGlyph(Codicons.SEARCH, colors.activityBarInactiveFg, size = 13.sp)
            Spacer(Modifier.width(6.dp))
            Text(
                text = "ValCode — Fase 0 ($themeName)",
                color = colors.titleBarFg,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.weight(1f))

        TitleActionIcon(Codicons.LAYOUT_SIDEBAR_LEFT, onClick = onToggleSidebar)
        Spacer(Modifier.width(8.dp))
        TitleActionIcon(Codicons.LAYOUT_PANEL, onClick = onTogglePanel)
        Spacer(Modifier.width(8.dp))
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
    onToggleTheme: () -> Unit,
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
                .clickable(onClick = onToggleTheme),
            contentAlignment = Alignment.Center,
        ) {
            CodiconGlyph(Codicons.SETTINGS_GEAR, colors.activityBarInactiveFg, size = 20.sp)
        }
    }
}

@Composable
private fun SideBar(
    state: WorkbenchUiState,
    onSelectLanguage: (CoreLanguage) -> Unit,
) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = Modifier
            .width(250.dp)
            .fillMaxHeight()
            .background(colors.sideBarBg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(35.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = state.activeActivity.title,
                color = colors.sideBarTitleFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .background(colors.sideBarBg)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CodiconGlyph(Codicons.CHEVRON_DOWN, colors.sideBarFg, size = 14.sp)
            Spacer(Modifier.width(4.dp))
            Text(
                text = "LANGUAGES.TOML (${state.languages.size})",
                color = colors.sideBarTitleFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(state.languages, key = { it.id }) { lang ->
                val isSelected = lang.id == state.selectedLanguageId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isSelected) colors.listActiveSelectionBg else colors.sideBarBg)
                        .clickable { onSelectLanguage(lang) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = lang.name,
                        color = if (isSelected) colors.listActiveSelectionFg else colors.sideBarFg,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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

@Composable
private fun EditorHeaderTabs(state: WorkbenchUiState) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(35.dp)
            .background(colors.tabsBg)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .background(colors.tabActiveBg),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(colors.tabActiveBorderTop),
            )
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "valcode_core.rs",
                    color = colors.tabActiveFg,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.width(8.dp))
                CodiconGlyph(Codicons.CLOSE, colors.tabInactiveFg, size = 13.sp)
            }
        }

        VerticalDividerLine()

        Row(
            modifier = Modifier
                .fillMaxHeight()
                .background(colors.tabInactiveBg)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "languages.toml",
                color = colors.tabInactiveFg,
                fontSize = 12.sp,
            )
        }

        Spacer(Modifier.weight(1f))

        Box(modifier = Modifier.padding(end = 10.dp)) {
            CodiconGlyph(Codicons.SPLIT_HORIZONTAL, colors.tabInactiveFg, size = 15.sp)
        }
    }
}

@Composable
private fun BreadcrumbsRow(state: WorkbenchUiState) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(22.dp)
            .background(colors.breadcrumbBg)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "ValCode  >  rust  >  uniffi-bridge  >  ValCodeEngine  (${state.detectedSampleLanguage})",
            color = colors.breadcrumbFg,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RustDiagnosticsWorkspaceCard(state: WorkbenchUiState) {
    val colors = ValCodeTheme.colors
    val info = state.engineInfo
    val probe = state.bufferProbe

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.editorBg),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "// ValCode Fase 0 — Puente Rust (UniFFI) + Compose Workbench Activo",
            color = colors.editorLineNumberActiveFg,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )
        Text(
            text = "Core v${info.coreVersion} | Arch: ${info.targetArch} | Lenguajes: ${info.builtinLanguagesCount} (${info.treeSitterCount} Tree-sitter + ${info.textmateCount} TextMate)",
            color = colors.editorFg,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 13.sp,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.editorLineHighlightBg)
                .padding(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Muestra Unicode: \"${state.sampleText}\"",
                    color = colors.editorFg,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 13.sp,
                )
                Text(
                    text = "UTF-8 bytes=${probe.utf8Bytes} | UTF-16 units=${probe.utf16Units} | Grafemas=${probe.firstLineGraphemes} | VisualCols=${probe.firstLineVisualCols} | EOL=${probe.lineEnding}",
                    color = colors.tabActiveBorderTop,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                )
            }
        }
        Text(
            text = "Lenguaje seleccionado en sidebar: ${state.selectedLanguageId} -> detección automática: ${state.detectedSampleLanguage}",
            color = colors.breadcrumbFg,
            fontFamily = JetBrainsMonoFamily,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun BottomPanel(
    state: WorkbenchUiState,
    onSelectTab: (BottomPanelTab) -> Unit,
    onClose: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(170.dp)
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

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Text(
                text = when (state.activePanelTab) {
                    BottomPanelTab.TERMINAL -> "$ valcode-agent --probe (Fase 2 conectará PTY nativo de Termux ARM64)"
                    BottomPanelTab.PROBLEMS -> "0 errores, 0 advertencias (Fase 3 conectará diagnósticos LSP)"
                    BottomPanelTab.OUTPUT -> "[RustCore] libvalcode_core.so cargado vía UniFFI (${state.engineInfo.targetArch})"
                    BottomPanelTab.DEBUG_CONSOLE -> "Debug Adapter Protocol (DAP) planificado en Fase 4"
                },
                color = colors.sideBarFg,
                fontFamily = JetBrainsMonoFamily,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun StatusBar(
    state: WorkbenchUiState,
    onToggleTheme: () -> Unit,
) {
    val colors = ValCodeTheme.colors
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
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CodiconGlyph(Codicons.REMOTE, colors.statusBarRemoteFg, size = 13.sp)
            Spacer(Modifier.width(5.dp))
            Text(
                text = "Local Offline",
                color = colors.statusBarRemoteFg,
                fontSize = 11.sp,
            )
        }

        Spacer(Modifier.width(10.dp))
        CodiconGlyph(Codicons.GIT_BRANCH, colors.statusBarFg, size = 13.sp)
        Spacer(Modifier.width(4.dp))
        Text("develop", color = colors.statusBarFg, fontSize = 11.sp)

        Spacer(Modifier.width(12.dp))
        CodiconGlyph(Codicons.ERROR, colors.statusBarFg, size = 13.sp)
        Spacer(Modifier.width(3.dp))
        Text("0", color = colors.statusBarFg, fontSize = 11.sp)
        Spacer(Modifier.width(6.dp))
        CodiconGlyph(Codicons.WARNING, colors.statusBarFg, size = 13.sp)
        Spacer(Modifier.width(3.dp))
        Text("0", color = colors.statusBarFg, fontSize = 11.sp)

        Spacer(Modifier.weight(1f))

        Text(
            text = "${state.engineInfo.builtinLanguagesCount} langs  |  UTF-8  |  ${state.bufferProbe.lineEnding}  |  ${state.theme.name}",
            color = colors.statusBarFg,
            fontSize = 11.sp,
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
