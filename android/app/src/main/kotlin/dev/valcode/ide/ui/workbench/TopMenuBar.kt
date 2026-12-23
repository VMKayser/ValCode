package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.KeyCommand
import kotlin.math.roundToInt

enum class TopMenuCategory(val label: String) {
    FILE("Archivo"),
    EDIT("Editar"),
    SELECTION("Selección"),
    VIEW("Ver"),
    GO("Ir"),
    RUN("Ejecutar"),
    TERMINAL("Terminal"),
    HELP("Ayuda"),
}

sealed interface TopMenuEntry {
    data class Action(
        val label: String,
        val shortcut: String = "",
        val checked: Boolean? = null,
        val enabled: Boolean = true,
        val onClick: () -> Unit,
    ) : TopMenuEntry

    data object Divider : TopMenuEntry
}

@Composable
fun TopMenuBarStrip(
    activeCategory: TopMenuCategory?,
    onSelectCategory: (TopMenuCategory?) -> Unit,
    onRegisterAnchorX: (TopMenuCategory, Float) -> Unit,
    modifier: Modifier = Modifier,
    itemPadding: PaddingValues = PaddingValues(horizontal = 7.dp, vertical = 4.dp),
) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TopMenuCategory.entries.forEach { cat ->
            val selected = activeCategory == cat
            Box(
                modifier = Modifier
                    .onGloballyPositioned { coords ->
                        onRegisterAnchorX(cat, coords.positionInRoot().x)
                    }
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (selected) colors.listActiveSelectionBg else Color.Transparent)
                    .pointerInput(activeCategory != null, cat) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Enter &&
                                    activeCategory != null &&
                                    activeCategory != cat
                                ) {
                                    onSelectCategory(cat)
                                }
                            }
                        }
                    }
                    .clickable {
                        onSelectCategory(if (selected) null else cat)
                    }
                    .padding(itemPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = cat.label,
                    color = if (selected) colors.listActiveSelectionFg else colors.titleBarFg,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun TopMenuDropdownOverlay(
    category: TopMenuCategory,
    anchorRootX: Float,
    topOffsetDp: Int,
    /** Sin sitio para la fila de menús en la barra de título: va dentro del desplegable. */
    compact: Boolean,
    touch: Boolean,
    state: WorkbenchUiState,
    onSelectCategory: (TopMenuCategory?) -> Unit,
    onOpenFolder: () -> Unit,
    onDismiss: () -> Unit,
    onExecuteCommand: (KeyCommand) -> Unit,
    onOpenSdcard: () -> Unit,
    onOpenTermuxHome: () -> Unit,
    onToggleAutoSave: () -> Unit,
    onToggleMinimap: () -> Unit,
    onToggleStickyScroll: () -> Unit,
    onConnectTermux: () -> Unit,
    onDisconnectTermux: () -> Unit = {},
    onProbeTermuxTools: () -> Unit,
    onClearTerminal: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val density = LocalDensity.current
    val hasDoc = state.activeTab() != null
    val hasPath = state.activeTab()?.path != null
    var containerRootX by remember { mutableFloatStateOf(0f) }

    val entries = remember(category, state) {
        buildMenuEntries(
            category = category,
            state = state,
            hasDoc = hasDoc,
            hasPath = hasPath,
            onExecuteCommand = onExecuteCommand,
            onOpenFolder = onOpenFolder,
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

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topOffsetDp.dp)
            .onGloballyPositioned { containerRootX = it.positionInRoot().x }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        val popupWidthDp = if (compact) maxWidth - 8.dp else 284.dp
        val popupWidthPx = with(density) { popupWidthDp.toPx() }
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val rawX = (anchorRootX - containerRootX).roundToInt()
        val maxAllowedX = (maxWidthPx - popupWidthPx - 8f).roundToInt().coerceAtLeast(4)
        val clampedX = rawX.coerceIn(4, maxAllowedX)

        Column(
            modifier = Modifier
                .offset { IntOffset(clampedX, 0) }
                .width(popupWidthDp)
                .heightIn(max = minOf(maxHeight - 8.dp, 520.dp))
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.panelBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(vertical = 4.dp),
        ) {
            if (compact) {
                TopMenuBarStrip(
                    activeCategory = category,
                    // Tocar el menú abierto no lo cierra: aquí las categorías son pestañas.
                    onSelectCategory = { it?.let(onSelectCategory) },
                    onRegisterAnchorX = { _, _ -> },
                    itemPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                )
                Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(1.dp).background(colors.panelBorder))
            }
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                entries.forEach { entry ->
                    when (entry) {
                        TopMenuEntry.Divider -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .height(1.dp)
                                    .background(colors.panelBorder),
                            )
                        }
                        is TopMenuEntry.Action -> {
                            val fg = if (entry.enabled) colors.sideBarFg else colors.tabInactiveFg
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = entry.enabled) {
                                        onDismiss()
                                        entry.onClick()
                                    }
                                    .padding(horizontal = 10.dp, vertical = if (touch) 12.dp else 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(modifier = Modifier.width(18.dp), contentAlignment = Alignment.CenterStart) {
                                    if (entry.checked == true) {
                                        CodiconGlyph(Codicons.CHECK, colors.tabActiveBorderTop, size = 12.sp)
                                    }
                                }
                                Text(
                                    text = entry.label,
                                    color = fg,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (entry.shortcut.isNotEmpty() && !compact) {
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = entry.shortcut,
                                        color = colors.tabInactiveFg,
                                        fontSize = 10.5.sp,
                                        fontFamily = JetBrainsMonoFamily,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildMenuEntries(
    category: TopMenuCategory,
    state: WorkbenchUiState,
    hasDoc: Boolean,
    hasPath: Boolean,
    onExecuteCommand: (KeyCommand) -> Unit,
    onOpenFolder: () -> Unit,
    onOpenSdcard: () -> Unit,
    onOpenTermuxHome: () -> Unit,
    onToggleAutoSave: () -> Unit,
    onToggleMinimap: () -> Unit,
    onToggleStickyScroll: () -> Unit,
    onConnectTermux: () -> Unit,
    onDisconnectTermux: () -> Unit,
    onProbeTermuxTools: () -> Unit,
    onClearTerminal: () -> Unit,
): List<TopMenuEntry> {
    fun cmd(
        label: String,
        shortcut: String,
        command: KeyCommand,
        enabled: Boolean = true,
        checked: Boolean? = null,
    ) = TopMenuEntry.Action(
        label = label,
        shortcut = shortcut,
        checked = checked,
        enabled = enabled,
        onClick = { onExecuteCommand(command) },
    )

    return when (category) {
        TopMenuCategory.FILE -> listOf(
            cmd("Nuevo archivo sin título", "Ctrl+N", KeyCommand.NEW_UNTITLED_FILE),
            cmd("Abrir archivo...", "Ctrl+P", KeyCommand.QUICK_OPEN),
            TopMenuEntry.Action("Abrir carpeta...", onClick = onOpenFolder),
            TopMenuEntry.Action("Abrir todo /sdcard", onClick = onOpenSdcard),
            TopMenuEntry.Action("Abrir Termux \$HOME...", onClick = onOpenTermuxHome),
            TopMenuEntry.Divider,
            cmd("Guardar", "Ctrl+S", KeyCommand.SAVE, enabled = hasDoc),
            cmd("Guardar como...", "Ctrl+Shift+S", KeyCommand.SAVE_AS, enabled = hasDoc),
            cmd("Guardar todo", "Ctrl+K S", KeyCommand.SAVE_ALL),
            TopMenuEntry.Action(
                label = "Guardado automático",
                checked = state.settings.autoSave == "afterDelay",
                onClick = onToggleAutoSave,
            ),
            TopMenuEntry.Divider,
            cmd("Reabrir pestaña cerrada", "Ctrl+Shift+T", KeyCommand.REOPEN_CLOSED_TAB, enabled = state.closedTabPaths.isNotEmpty()),
            cmd("Cerrar pestaña", "Ctrl+W", KeyCommand.CLOSE_TAB, enabled = hasDoc),
            cmd("Cerrar todas las pestañas", "Ctrl+K Ctrl+W", KeyCommand.CLOSE_ALL_TABS, enabled = state.focusedPane().tabs.isNotEmpty()),
            TopMenuEntry.Divider,
            cmd("Preferencias (settings.json)", "Ctrl+,", KeyCommand.OPEN_SETTINGS),
        )

        TopMenuCategory.EDIT -> listOf(
            cmd("Deshacer", "Ctrl+Z", KeyCommand.UNDO, enabled = hasDoc),
            cmd("Rehacer", "Ctrl+Y", KeyCommand.REDO, enabled = hasDoc),
            TopMenuEntry.Divider,
            cmd("Cortar", "Ctrl+X", KeyCommand.CUT, enabled = hasDoc),
            cmd("Copiar", "Ctrl+C", KeyCommand.COPY, enabled = hasDoc),
            cmd("Pegar", "Ctrl+V", KeyCommand.PASTE, enabled = hasDoc),
            TopMenuEntry.Divider,
            cmd("Buscar", "Ctrl+F", KeyCommand.FIND, enabled = hasDoc),
            cmd("Coincidencia siguiente", "F3", KeyCommand.FIND_NEXT, enabled = hasDoc),
            cmd("Coincidencia anterior", "Shift+F3", KeyCommand.FIND_PREVIOUS, enabled = hasDoc),
            cmd("Reemplazar", "Ctrl+H", KeyCommand.REPLACE, enabled = hasDoc),
            cmd("Buscar en archivos", "Ctrl+Shift+F", KeyCommand.GLOBAL_SEARCH),
            TopMenuEntry.Divider,
            cmd("Comentar / Descomentar línea", "Ctrl+/", KeyCommand.TOGGLE_COMMENT, enabled = hasDoc),
            cmd("Eliminar línea", "Ctrl+Shift+K", KeyCommand.DELETE_LINE, enabled = hasDoc),
            cmd("Insertar línea debajo", "Ctrl+Enter", KeyCommand.INSERT_LINE_BELOW, enabled = hasDoc),
            cmd("Insertar línea encima", "Ctrl+Shift+Enter", KeyCommand.INSERT_LINE_ABOVE, enabled = hasDoc),
            cmd("Formatear documento (LSP)", "Alt+Shift+F", KeyCommand.FORMAT_DOCUMENT, enabled = hasDoc),
        )

        TopMenuCategory.SELECTION -> listOf(
            cmd("Seleccionar todo", "Ctrl+A", KeyCommand.SELECT_ALL, enabled = hasDoc),
            cmd("Expandir selección de línea", "Ctrl+L", KeyCommand.SELECT_LINE, enabled = hasDoc),
            TopMenuEntry.Divider,
            cmd("Mover línea hacia arriba", "Alt+↑", KeyCommand.MOVE_LINE_UP, enabled = hasDoc),
            cmd("Mover línea hacia abajo", "Alt+↓", KeyCommand.MOVE_LINE_DOWN, enabled = hasDoc),
            cmd("Duplicar línea hacia arriba", "Shift+Alt+↑", KeyCommand.DUPLICATE_LINE_UP, enabled = hasDoc),
            cmd("Duplicar línea hacia abajo", "Shift+Alt+↓", KeyCommand.DUPLICATE_LINE_DOWN, enabled = hasDoc),
            TopMenuEntry.Divider,
            cmd("Añadir cursor encima", "Ctrl+Alt+↑", KeyCommand.ADD_CURSOR_ABOVE, enabled = hasDoc),
            cmd("Añadir cursor debajo", "Ctrl+Alt+↓", KeyCommand.ADD_CURSOR_BELOW, enabled = hasDoc),
            cmd("Añadir siguiente ocurrencia", "Ctrl+D", KeyCommand.SELECT_NEXT_OCCURRENCE, enabled = hasDoc),
            cmd("Seleccionar todas las ocurrencias", "Ctrl+Shift+L", KeyCommand.SELECT_ALL_OCCURRENCES, enabled = hasDoc),
            TopMenuEntry.Divider,
            cmd("Aplicar sangría", "Ctrl+]", KeyCommand.INDENT_LINE, enabled = hasDoc),
            cmd("Quitar sangría", "Ctrl+[", KeyCommand.OUTDENT, enabled = hasDoc),
        )

        TopMenuCategory.VIEW -> listOf(
            cmd("Paleta de comandos", "Ctrl+Shift+P", KeyCommand.COMMAND_PALETTE),
            TopMenuEntry.Divider,
            cmd("Explorador", "Ctrl+Shift+E", KeyCommand.SHOW_EXPLORER, checked = state.isSidebarVisible && state.activeActivity == ActivitySection.EXPLORER),
            cmd("Buscar", "Ctrl+Shift+F", KeyCommand.GLOBAL_SEARCH, checked = state.isSidebarVisible && state.activeActivity == ActivitySection.SEARCH),
            cmd("Control de código fuente", "Ctrl+Shift+G", KeyCommand.SHOW_SOURCE_CONTROL, checked = state.isSidebarVisible && state.activeActivity == ActivitySection.SOURCE_CONTROL),
            cmd("Ejecutar y depurar", "Ctrl+Shift+D", KeyCommand.SHOW_RUN_DEBUG, checked = state.isSidebarVisible && state.activeActivity == ActivitySection.RUN_DEBUG),
            cmd("Extensiones", "Ctrl+Shift+X", KeyCommand.SHOW_EXTENSIONS, checked = state.isSidebarVisible && state.activeActivity == ActivitySection.LANGUAGES),
            TopMenuEntry.Divider,
            cmd("Barra lateral primaria", "Ctrl+B", KeyCommand.TOGGLE_SIDEBAR, checked = state.isSidebarVisible),
            cmd("Panel inferior", "Ctrl+J", KeyCommand.TOGGLE_PANEL, checked = state.isPanelVisible),
            cmd("Problemas", "Ctrl+Shift+M", KeyCommand.SHOW_PROBLEMS),
            cmd("Consola de depuración", "Ctrl+Shift+Y", KeyCommand.SHOW_DEBUG_CONSOLE),
            cmd("Dividir editor", "Ctrl+\\", KeyCommand.SPLIT_EDITOR, checked = state.secondaryPane != null),
            TopMenuEntry.Divider,
            cmd("Modo Zen", "Ctrl+K Z", KeyCommand.TOGGLE_ZEN_MODE, checked = state.isZenMode),
            TopMenuEntry.Action("Minimap", checked = state.settings.minimapEnabled, onClick = onToggleMinimap),
            TopMenuEntry.Action("Sticky Scroll", checked = state.settings.stickyScrollEnabled, onClick = onToggleStickyScroll),
            cmd("Ajuste de línea", "Alt+Z", KeyCommand.TOGGLE_WORD_WRAP, checked = state.settings.wordWrap == "on"),
            TopMenuEntry.Divider,
            cmd("Aumentar zoom", "Ctrl++", KeyCommand.ZOOM_IN),
            cmd("Reducir zoom", "Ctrl+-", KeyCommand.ZOOM_OUT),
            cmd("Restablecer zoom", "Ctrl+0", KeyCommand.ZOOM_RESET),
            cmd("Elegir tema de color", "Ctrl+K Ctrl+T", KeyCommand.OPEN_THEME_PICKER),
            cmd("Cambiar modo de lenguaje", "Ctrl+K M", KeyCommand.CHANGE_LANGUAGE_MODE, enabled = hasDoc),
        )

        TopMenuCategory.GO -> listOf(
            cmd("Atrás", "Alt+←", KeyCommand.NAVIGATE_BACK, enabled = state.navBackStack.isNotEmpty()),
            cmd("Adelante", "Alt+→", KeyCommand.NAVIGATE_FORWARD, enabled = state.navForwardStack.isNotEmpty()),
            TopMenuEntry.Divider,
            cmd("Siguiente pestaña", "Ctrl+Tab", KeyCommand.NEXT_TAB, enabled = state.focusedPane().tabs.size > 1),
            cmd("Ir a archivo...", "Ctrl+P", KeyCommand.QUICK_OPEN),
            cmd("Ir a símbolo en el editor...", "Ctrl+Shift+O", KeyCommand.GOTO_SYMBOL, enabled = hasDoc),
            cmd("Ir a línea / columna...", "Ctrl+G", KeyCommand.GOTO_LINE, enabled = hasDoc),
            cmd("Ir a definición (LSP)", "F12", KeyCommand.GOTO_DEFINITION, enabled = hasDoc),
            cmd("Ir al paréntesis pareja", "Ctrl+Shift+\\", KeyCommand.JUMP_TO_BRACKET, enabled = hasDoc),
            TopMenuEntry.Divider,
            cmd("Siguiente problema", "F8", KeyCommand.NEXT_PROBLEM, enabled = state.diagnostics.isNotEmpty()),
            cmd("Problema anterior", "Shift+F8", KeyCommand.PREV_PROBLEM, enabled = state.diagnostics.isNotEmpty()),
        )

        TopMenuCategory.RUN -> {
            val isDebugging = state.dapSnapshot.state in setOf("initializing", "running", "stopped")
            listOf(
                cmd("Iniciar / Continuar depuración", "F5", KeyCommand.DEBUG_START_OR_CONTINUE, enabled = hasPath),
                cmd("Detener depuración", "Shift+F5", KeyCommand.DEBUG_STOP, enabled = isDebugging),
                TopMenuEntry.Divider,
                cmd("Paso por encima (Step Over)", "F10", KeyCommand.DEBUG_STEP_OVER, enabled = state.dapSnapshot.state == "stopped"),
                cmd("Paso dentro (Step Into)", "F11", KeyCommand.DEBUG_STEP_INTO, enabled = state.dapSnapshot.state == "stopped"),
                cmd("Salir de función (Step Out)", "Shift+F11", KeyCommand.DEBUG_STEP_OUT, enabled = state.dapSnapshot.state == "stopped"),
                TopMenuEntry.Divider,
                cmd("Alternar punto de interrupción", "F9", KeyCommand.TOGGLE_BREAKPOINT, enabled = hasDoc),
            )
        }

        TopMenuCategory.TERMINAL -> listOf(
            cmd("Nueva terminal", "Ctrl+Shift+`", KeyCommand.NEW_TERMINAL),
            cmd("Mostrar / Ocultar terminal", "Ctrl+J", KeyCommand.TOGGLE_PANEL),
            TopMenuEntry.Action("Limpiar terminal activa", enabled = state.ptyChannelId != null, onClick = onClearTerminal),
            TopMenuEntry.Divider,
            if (state.agentStatus.connected) {
                TopMenuEntry.Action("Desconectar agente Termux", onClick = onDisconnectTermux)
            } else {
                TopMenuEntry.Action("Conectar agente Termux", onClick = onConnectTermux)
            },
            TopMenuEntry.Action("Detectar compiladores y LSPs en Termux", enabled = state.agentStatus.connected, onClick = onProbeTermuxTools),
        )

        TopMenuCategory.HELP -> listOf(
            cmd("Paleta de comandos", "F1", KeyCommand.COMMAND_PALETTE),
            cmd("Referencia de atajos de teclado", "Ctrl+K Ctrl+R", KeyCommand.OPEN_KEYBINDINGS),
            TopMenuEntry.Divider,
            cmd("Acerca de ValCode", "", KeyCommand.OPEN_ABOUT),
        )
    }
}
