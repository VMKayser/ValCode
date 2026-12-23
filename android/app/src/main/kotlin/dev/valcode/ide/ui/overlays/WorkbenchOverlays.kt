package dev.valcode.ide.ui.overlays

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreDocumentSymbol
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreLspCompletionItem
import dev.valcode.ide.bridge.CoreQuickOpenMatch
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.KeybindingCatalog
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import kotlin.math.roundToInt

data class PaletteActionItem(
    val command: KeyCommand?,
    val id: String,
    val label: String,
    val shortcut: String,
    val customAction: (() -> Unit)? = null,
)

@Composable
fun WorkbenchOverlayHost(
    overlay: WorkbenchOverlay,
    languages: List<CoreLanguage>,
    wasmPlugins: List<CoreWasmPlugin> = emptyList(),
    engineInfo: CoreEngineInfo? = null,
    themesCount: Int = 0,
    installedExtensionsCount: Int = 0,
    activeInputModeLabel: String = "Desktop",
    onDismiss: () -> Unit,
    onQuickOpenQueryChange: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onCommandPaletteQueryChange: (String) -> Unit,
    onExecuteCommand: (KeyCommand) -> Unit,
    onImportVsixRequested: () -> Unit,
    onToggleMinimap: () -> Unit,
    onToggleStickyScroll: () -> Unit = {},
    onToggleAutoSave: () -> Unit = {},
    onCreateEntry: (parentDir: String, name: String, isDir: Boolean) -> Unit,
    onRenameEntry: (oldPath: String, newName: String, isDir: Boolean) -> Unit = { _, _, _ -> },
    onDeleteEntry: (path: String, isDir: Boolean) -> Unit = { _, _ -> },
    onSelectLanguage: (String) -> Unit,
    onInsertCompletion: (String) -> Unit,
    onRefreshGit: () -> Unit,
    onCycleInputMode: () -> Unit = {},
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit = { _, _ -> },
    onGoToLine: (line1Based: Int, col1Based: Int) -> Unit = { _, _ -> },
    onGoToSymbolJump: (line0Based: Int, colUtf16: Int) -> Unit = { _, _ -> },
    onSaveAndClose: (WorkbenchOverlay.ConfirmCloseDialog) -> Unit = {},
    onDiscardAndClose: (WorkbenchOverlay.ConfirmCloseDialog) -> Unit = {},
    onSaveAs: (WorkbenchOverlay.SaveAsDialog, name: String) -> Unit = { _, _ -> },
    onResolveConflict: (docId: Long, keepMine: Boolean) -> Unit = { _, _ -> },
) {
    if (overlay is WorkbenchOverlay.None) return

    val colors = ValCodeTheme.colors

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        when (overlay) {
            is WorkbenchOverlay.QuickOpen -> QuickOpenModal(
                query = overlay.query,
                results = overlay.results,
                emptyText = when {
                    overlay.isLoading -> "Leyendo los archivos del proyecto…"
                    overlay.error != null -> "No se pudieron leer los archivos: ${overlay.error}"
                    else -> "Sin coincidencias en el proyecto"
                },
                onQueryChange = onQuickOpenQueryChange,
                onSelectFile = onOpenFile,
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.CommandPalette -> CommandPaletteModal(
                query = overlay.query,
                wasmPlugins = wasmPlugins,
                onQueryChange = onCommandPaletteQueryChange,
                onExecuteCommand = onExecuteCommand,
                onImportVsixRequested = onImportVsixRequested,
                onToggleMinimap = onToggleMinimap,
                onToggleStickyScroll = onToggleStickyScroll,
                onToggleAutoSave = onToggleAutoSave,
                onRefreshGit = onRefreshGit,
                onCycleInputMode = onCycleInputMode,
                onRunWasmPlugin = onRunWasmPlugin,
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.LanguagePicker -> LanguagePickerModal(
                initialQuery = overlay.query,
                languages = languages,
                onSelectLanguage = onSelectLanguage,
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.CompletionPopup -> CompletionModal(
                items = overlay.items,
                onSelect = { item ->
                    onDismiss()
                    onInsertCompletion(item.insertText)
                },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.HoverCard -> HoverCardModal(
                markdown = overlay.markdown,
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.ContextMenu -> EditorContextMenuPopup(
                xPx = overlay.xPx,
                yPx = overlay.yPx,
                onExecuteCommand = {
                    onDismiss()
                    onExecuteCommand(it)
                },
            )

            is WorkbenchOverlay.NewEntryDialog -> NewEntryModal(
                isDir = overlay.isDir,
                parentDir = overlay.parentDir,
                onConfirm = { name -> onCreateEntry(overlay.parentDir, name, overlay.isDir) },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.GoToLine -> GoToLineModal(
                initialInput = overlay.input,
                onConfirm = { ln, col ->
                    onDismiss()
                    onGoToLine(ln, col)
                },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.GoToSymbol -> GoToSymbolModal(
                initialQuery = overlay.query,
                symbols = overlay.symbols,
                onSelect = { sym ->
                    onDismiss()
                    onGoToSymbolJump(sym.line, sym.colUtf16)
                },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.KeyboardShortcuts -> KeyboardShortcutsModal(
                initialQuery = overlay.query,
                onExecuteCommand = {
                    onDismiss()
                    onExecuteCommand(it)
                },
                onDismiss = onDismiss,
            )

            WorkbenchOverlay.AboutValCode -> AboutValCodeModal(
                engineInfo = engineInfo,
                languagesCount = languages.size,
                themesCount = themesCount,
                extensionsCount = installedExtensionsCount,
                wasmPluginsCount = wasmPlugins.size,
                inputModeLabel = activeInputModeLabel,
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.RenameEntryDialog -> RenameEntryModal(
                currentName = overlay.currentName,
                isDir = overlay.isDir,
                onConfirm = { newName -> onRenameEntry(overlay.path, newName, overlay.isDir) },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.ConfirmDeleteDialog -> ConfirmDeleteModal(
                name = overlay.name,
                isDir = overlay.isDir,
                onConfirm = { onDeleteEntry(overlay.path, overlay.isDir) },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.ConfirmCloseDialog -> ConfirmCloseModal(
                names = overlay.names,
                onSave = { onSaveAndClose(overlay) },
                onDiscard = { onDiscardAndClose(overlay) },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.FileConflictDialog -> FileConflictModal(
                title = overlay.title,
                onKeepMine = { onResolveConflict(overlay.docId, true) },
                onUseDisk = { onResolveConflict(overlay.docId, false) },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.SaveAsDialog -> SaveAsModal(
                parentDir = overlay.parentDir,
                suggestedName = overlay.suggestedName,
                error = overlay.error,
                onConfirm = { name -> onSaveAs(overlay, name) },
                onDismiss = onDismiss,
            )

            WorkbenchOverlay.None -> Unit
        }
    }
}

/** Ancho cómodo en tablet que se encoge, con margen, en un teléfono. */
private fun Modifier.modalWidth(max: Dp): Modifier =
    padding(horizontal = 12.dp).widthIn(max = max).fillMaxWidth()

@Composable
private fun QuickOpenModal(
    query: String,
    results: List<CoreQuickOpenMatch>,
    emptyText: String,
    onQueryChange: (String) -> Unit,
    onSelectFile: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 42.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(560.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(8.dp),
        ) {
            OverlaySearchField(
                value = query,
                placeholder = "Buscar archivo por nombre (Ctrl+P)...",
                focusRequester = focusRequester,
                onValueChange = onQueryChange,
                onSubmit = { results.firstOrNull()?.let { onSelectFile(it.fullPath) } },
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                items(results, key = { it.fullPath }) { match ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { onSelectFile(match.fullPath) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CodiconGlyph(Codicons.FILES, colors.activityBarInactiveFg, size = 14.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = match.relativePath,
                            color = colors.sideBarFg,
                            fontSize = 12.sp,
                            fontFamily = JetBrainsMonoFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            if (results.isEmpty()) {
                Text(
                    text = emptyText,
                    color = colors.tabInactiveFg,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun CommandPaletteModal(
    query: String,
    wasmPlugins: List<CoreWasmPlugin>,
    onQueryChange: (String) -> Unit,
    onExecuteCommand: (KeyCommand) -> Unit,
    onImportVsixRequested: () -> Unit,
    onToggleMinimap: () -> Unit,
    onToggleStickyScroll: () -> Unit,
    onToggleAutoSave: () -> Unit,
    onRefreshGit: () -> Unit,
    onCycleInputMode: () -> Unit,
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val commands = remember(
        wasmPlugins,
        onImportVsixRequested,
        onToggleMinimap,
        onToggleStickyScroll,
        onToggleAutoSave,
        onRefreshGit,
        onCycleInputMode,
        onRunWasmPlugin,
    ) {
        val base = listOf(
            PaletteActionItem(KeyCommand.NEW_UNTITLED_FILE, "new_file", "Archivo: Nuevo archivo sin título", "Ctrl+N"),
            PaletteActionItem(KeyCommand.QUICK_OPEN, "quick_open", "Ir a archivo (Quick Open)", "Ctrl+P"),
            PaletteActionItem(KeyCommand.GOTO_LINE, "goto_line", "Ir a línea / columna", "Ctrl+G"),
            PaletteActionItem(KeyCommand.GOTO_SYMBOL, "goto_symbol", "Ir a símbolo en el editor", "Ctrl+Shift+O"),
            PaletteActionItem(KeyCommand.JUMP_TO_BRACKET, "goto_bracket", "Ir al paréntesis pareja", "Ctrl+Shift+\\"),
            PaletteActionItem(KeyCommand.NAVIGATE_BACK, "nav_back", "Navegación: Ir atrás", "Alt+←"),
            PaletteActionItem(KeyCommand.NAVIGATE_FORWARD, "nav_fwd", "Navegación: Ir adelante", "Alt+→"),
            PaletteActionItem(KeyCommand.SAVE, "save", "Archivo: Guardar", "Ctrl+S"),
            PaletteActionItem(KeyCommand.SAVE_AS, "save_as", "Archivo: Guardar como...", "Ctrl+Shift+S"),
            PaletteActionItem(KeyCommand.SAVE_ALL, "save_all", "Archivo: Guardar todo", "Ctrl+K S"),
            PaletteActionItem(KeyCommand.REOPEN_CLOSED_TAB, "reopen_tab", "Archivo: Reabrir pestaña cerrada", "Ctrl+Shift+T"),
            PaletteActionItem(null, "auto_save", "Archivo: Alternar Guardado automático", "", onToggleAutoSave),
            PaletteActionItem(KeyCommand.TOGGLE_ZEN_MODE, "zen_mode", "Ver: Alternar Modo Zen", "Ctrl+K Z"),
            PaletteActionItem(null, "sticky_scroll", "Ver: Alternar Sticky Scroll", "", onToggleStickyScroll),
            PaletteActionItem(KeyCommand.FOLD, "fold", "Plegar", "Ctrl+Shift+["),
            PaletteActionItem(KeyCommand.UNFOLD, "unfold", "Desplegar", "Ctrl+Shift+]"),
            PaletteActionItem(KeyCommand.FOLD_ALL, "fold_all", "Plegar todo", "Ctrl+K Ctrl+0"),
            PaletteActionItem(KeyCommand.UNFOLD_ALL, "unfold_all", "Desplegar todo", "Ctrl+K Ctrl+J"),
            PaletteActionItem(KeyCommand.TOGGLE_WORD_WRAP, "word_wrap", "Ver: Alternar ajuste de línea", "Alt+Z"),
            PaletteActionItem(null, "minimap", "Ver: Alternar Minimap", "", onToggleMinimap),
            PaletteActionItem(KeyCommand.DEBUG_START_OR_CONTINUE, "dap_start", "Depurar: Iniciar / Continuar (Debug)", "F5"),
            PaletteActionItem(KeyCommand.TOGGLE_BREAKPOINT, "dap_bp", "Depurar: Alternar Breakpoint en línea actual", "F9"),
            PaletteActionItem(KeyCommand.DEBUG_STEP_OVER, "dap_over", "Depurar: Paso por encima (Step Over)", "F10"),
            PaletteActionItem(KeyCommand.DEBUG_STEP_INTO, "dap_in", "Depurar: Entrar en llamada (Step Into)", "F11"),
            PaletteActionItem(KeyCommand.DEBUG_STEP_OUT, "dap_out", "Depurar: Salir de función (Step Out)", "Shift+F11"),
            PaletteActionItem(KeyCommand.DEBUG_STOP, "dap_stop", "Depurar: Detener sesión DAP", "Shift+F5"),
            PaletteActionItem(null, "input_mode", "Preferencias: Alternar Modo Desktop / Táctil / Auto", "", onCycleInputMode),
            PaletteActionItem(KeyCommand.OPEN_KEYBINDINGS, "keybindings", "Preferencias: Ver Atajos de Teclado", "Ctrl+K Ctrl+R"),
            PaletteActionItem(KeyCommand.CHANGE_LANGUAGE_MODE, "lang_mode", "Cambiar modo de lenguaje (Change Language Mode)", "Ctrl+K M"),
            PaletteActionItem(KeyCommand.GLOBAL_SEARCH, "global_search", "Buscar en todo el proyecto (Search in Files)", "Ctrl+Shift+F"),
            PaletteActionItem(KeyCommand.TRIGGER_COMPLETION, "lsp_completion", "LSP: Mostrar sugerencias (Autocomplete)", "Ctrl+Space"),
            PaletteActionItem(KeyCommand.GOTO_DEFINITION, "lsp_def", "LSP: Ir a definición (Go to Definition)", "F12"),
            PaletteActionItem(KeyCommand.SHOW_HOVER, "lsp_hover", "LSP: Mostrar documentación Hover", "Ctrl+K Ctrl+I"),
            PaletteActionItem(KeyCommand.FORMAT_DOCUMENT, "lsp_fmt", "LSP: Formatear documento", "Alt+Shift+F"),
            PaletteActionItem(KeyCommand.NEXT_PROBLEM, "next_prob", "Problemas: Siguiente error o advertencia", "F8"),
            PaletteActionItem(KeyCommand.PREV_PROBLEM, "prev_prob", "Problemas: Error o advertencia anterior", "Shift+F8"),
            PaletteActionItem(null, "git_refresh", "Git: Actualizar estado y marcas", "", onRefreshGit),
            PaletteActionItem(KeyCommand.NEW_TERMINAL, "new_term", "Terminal: Nueva terminal integrada", "Ctrl+Shift+`"),
            PaletteActionItem(KeyCommand.SPLIT_EDITOR, "split", "Ver: Dividir Editor (Split View)", "Ctrl+\\"),
            PaletteActionItem(KeyCommand.TOGGLE_SIDEBAR, "sidebar", "Ver: Alternar Barra Lateral", "Ctrl+B"),
            PaletteActionItem(KeyCommand.TOGGLE_PANEL, "panel", "Ver: Alternar Panel Inferior", "Ctrl+J"),
            PaletteActionItem(KeyCommand.FIND, "find", "Editar: Buscar en archivo", "Ctrl+F"),
            PaletteActionItem(KeyCommand.FIND_NEXT, "find_next", "Editar: Coincidencia siguiente", "F3"),
            PaletteActionItem(KeyCommand.FIND_PREVIOUS, "find_previous", "Editar: Coincidencia anterior", "Shift+F3"),
            PaletteActionItem(KeyCommand.REPLACE, "replace", "Editar: Reemplazar en archivo", "Ctrl+H"),
            PaletteActionItem(KeyCommand.TOGGLE_COMMENT, "comment", "Editar: Comentar / Descomentar línea", "Ctrl+/"),
            PaletteActionItem(KeyCommand.DELETE_LINE, "del_line", "Editar: Eliminar línea", "Ctrl+Shift+K"),
            PaletteActionItem(KeyCommand.DUPLICATE_LINE_DOWN, "dup_down", "Selección: Duplicar línea abajo", "Shift+Alt+↓"),
            PaletteActionItem(KeyCommand.SELECT_NEXT_OCCURRENCE, "ctrl_d", "Selección: Añadir siguiente ocurrencia", "Ctrl+D"),
            PaletteActionItem(KeyCommand.SELECT_ALL_OCCURRENCES, "all_occ", "Selección: Seleccionar todas las ocurrencias", "Ctrl+Shift+L"),
            PaletteActionItem(KeyCommand.OPEN_THEME_PICKER, "themes", "Preferencias: Elegir Tema de Color", "Ctrl+K Ctrl+T"),
            PaletteActionItem(KeyCommand.OPEN_SETTINGS, "settings", "Preferencias: Abrir settings.json", "Ctrl+K Ctrl+S"),
            PaletteActionItem(null, "vsix", "Extensiones: Importar tema, iconos o gramática .vsix", "", onImportVsixRequested),
            PaletteActionItem(KeyCommand.ZOOM_IN, "zoom_in", "Ver: Aumentar tamaño de fuente", "Ctrl++"),
            PaletteActionItem(KeyCommand.ZOOM_OUT, "zoom_out", "Ver: Reducir tamaño de fuente", "Ctrl+-"),
            PaletteActionItem(KeyCommand.ZOOM_RESET, "zoom_reset", "Ver: Restablecer tamaño de fuente", "Ctrl+0"),
            PaletteActionItem(KeyCommand.OPEN_ABOUT, "about", "Ayuda: Acerca de ValCode", ""),
        )
        val pluginItems = wasmPlugins.flatMap { plugin ->
            plugin.commands.map { cmd ->
                PaletteActionItem(
                    command = null,
                    id = "wasm:${plugin.id}:${cmd.id}",
                    label = cmd.title,
                    shortcut = "WASM",
                    customAction = { onRunWasmPlugin(plugin.id, cmd.id) },
                )
            }
        }
        base + pluginItems
    }

    val filtered = remember(query, commands) {
        val q = query.trim().removePrefix(">").trim()
        if (q.isEmpty()) commands else commands.filter { it.label.contains(q, ignoreCase = true) }
    }

    fun trigger(item: PaletteActionItem) {
        onDismiss()
        if (item.customAction != null) {
            item.customAction.invoke()
        } else if (item.command != null) {
            onExecuteCommand(item.command)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 42.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(580.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(8.dp),
        ) {
            OverlaySearchField(
                value = query,
                placeholder = "> Ejecutar comando (Ctrl+Shift+P)...",
                focusRequester = focusRequester,
                onValueChange = onQueryChange,
                onSubmit = { filtered.firstOrNull()?.let { trigger(it) } },
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                items(filtered, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { trigger(item) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.label,
                            color = colors.sideBarFg,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.shortcut.isNotEmpty()) {
                            Text(
                                text = item.shortcut,
                                color = colors.tabInactiveFg,
                                fontSize = 11.sp,
                                fontFamily = JetBrainsMonoFamily,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguagePickerModal(
    initialQuery: String,
    languages: List<CoreLanguage>,
    onSelectLanguage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var query by remember { mutableStateOf(initialQuery) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val items = remember(query, languages) {
        val base = listOf(CoreLanguage("plaintext", "Plain Text", "textmate", "txt", null, null)) + languages
        val q = query.trim()
        if (q.isEmpty()) base else base.filter {
            it.name.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 42.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(500.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(8.dp),
        ) {
            OverlaySearchField(
                value = query,
                placeholder = "Seleccionar lenguaje de programación (e.g. python, rust, english)...",
                focusRequester = focusRequester,
                onValueChange = { query = it },
                onSubmit = { items.firstOrNull()?.let { onSelectLanguage(it.id) } },
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                items(items, key = { it.id }) { lang ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { onSelectLanguage(lang.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(lang.name, color = colors.sideBarFg, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(
                            text = "${lang.id} · ${lang.tier}",
                            color = colors.tabInactiveFg,
                            fontSize = 11.sp,
                            fontFamily = JetBrainsMonoFamily,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompletionModal(
    items: List<CoreLspCompletionItem>,
    onSelect: (CoreLspCompletionItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 72.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(460.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Sugerencias LSP (${items.size})", color = colors.sideBarTitleFg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("Esc", color = colors.tabInactiveFg, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
            if (items.isEmpty()) {
                Text("Sin sugerencias en esta posición", color = colors.tabInactiveFg, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                    items(items) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { onSelect(item) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.label,
                                color = colors.editorFg,
                                fontSize = 12.sp,
                                fontFamily = JetBrainsMonoFamily,
                                modifier = Modifier.weight(1f),
                            )
                            if (!item.detail.isNullOrBlank()) {
                                Text(
                                    text = item.detail,
                                    color = colors.tabInactiveFg,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HoverCardModal(
    markdown: String,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 80.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(520.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("LSP Hover", color = colors.tabActiveBorderTop, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text("Cerrar", color = colors.tabInactiveFg, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
            Text(
                text = markdown,
                color = colors.editorFg,
                fontSize = 12.sp,
                fontFamily = JetBrainsMonoFamily,
            )
        }
    }
}

@Composable
private fun EditorContextMenuPopup(
    xPx: Float,
    yPx: Float,
    onExecuteCommand: (KeyCommand) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val items = listOf(
        Triple("Ir a definición", "F12", KeyCommand.GOTO_DEFINITION),
        Triple("Ir a símbolo", "Ctrl+Shift+O", KeyCommand.GOTO_SYMBOL),
        Triple("Formatear documento", "Alt+Shift+F", KeyCommand.FORMAT_DOCUMENT),
        Triple("Copiar", "Ctrl+C", KeyCommand.COPY),
        Triple("Cortar", "Ctrl+X", KeyCommand.CUT),
        Triple("Pegar", "Ctrl+V", KeyCommand.PASTE),
        Triple("Seleccionar todo", "Ctrl+A", KeyCommand.SELECT_ALL),
        Triple("Comentar línea", "Ctrl+/", KeyCommand.TOGGLE_COMMENT),
        Triple("Eliminar línea", "Ctrl+Shift+K", KeyCommand.DELETE_LINE),
        Triple("Paleta de comandos", "Ctrl+Shift+P", KeyCommand.COMMAND_PALETTE),
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                // Se coloca junto al dedo, pero siempre entero dentro de la ventana.
                .layout { measurable, constraints ->
                    val menu = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val margin = 8.dp.roundToPx()
                    val x = xPx.roundToInt()
                        .coerceIn(margin, (constraints.maxWidth - menu.width - margin).coerceAtLeast(margin))
                    val y = yPx.roundToInt()
                        .coerceIn(margin, (constraints.maxHeight - menu.height - margin).coerceAtLeast(margin))
                    layout(constraints.maxWidth, constraints.maxHeight) { menu.place(x, y) }
                }
                .width(240.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.panelBorder, RoundedCornerShape(6.dp))
                .verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
        ) {
            items.forEach { (label, shortcut, cmd) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onExecuteCommand(cmd) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, color = colors.sideBarFg, fontSize = 12.sp)
                    Text(
                        shortcut,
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
private fun NewEntryModal(
    isDir: Boolean,
    parentDir: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var text by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(380.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (isDir) "Nueva carpeta en ${parentDir.substringAfterLast('/')}" else "Nuevo archivo en ${parentDir.substringAfterLast('/')}",
                color = colors.sideBarTitleFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            OverlaySearchField(
                value = text,
                placeholder = if (isDir) "nombre_carpeta" else "nuevo_archivo.rs",
                focusRequester = focusRequester,
                onValueChange = { text = it },
                onSubmit = { if (text.isNotBlank()) onConfirm(text) },
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = "Cancelar",
                    color = colors.tabInactiveFg,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.buttonBg)
                        .clickable { if (text.isNotBlank()) onConfirm(text) }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Crear", color = colors.buttonFg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun OverlaySearchField(
    value: String,
    placeholder: String,
    focusRequester: FocusRequester,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(colors.inputBg)
            .border(1.dp, colors.inputBorder, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                color = colors.tabInactiveFg,
                fontSize = 12.sp,
                fontFamily = JetBrainsMonoFamily,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(
                color = colors.inputFg,
                fontSize = 12.sp,
                fontFamily = JetBrainsMonoFamily,
            ),
            cursorBrush = SolidColor(colors.editorCursorFg),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
        )
    }
}

@Composable
private fun GoToLineModal(
    initialInput: String,
    onConfirm: (line1Based: Int, col1Based: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var text by remember { mutableStateOf(initialInput) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    fun submit() {
        val parts = text.trim().split(':', ',').filter { it.isNotBlank() }
        val line1 = parts.getOrNull(0)?.toIntOrNull()?.coerceAtLeast(1) ?: return
        val col1 = parts.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        onConfirm(line1, col1)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 42.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(420.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OverlaySearchField(
                value = text,
                placeholder = "Ir a línea[:columna] (ej. 42 o 42:10)...",
                focusRequester = focusRequester,
                onValueChange = { text = it },
                onSubmit = { submit() },
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Ctrl+G · Presiona Enter para saltar", color = colors.tabInactiveFg, fontSize = 11.sp)
                Text("Cerrar", color = colors.tabInactiveFg, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
        }
    }
}

@Composable
private fun GoToSymbolModal(
    initialQuery: String,
    symbols: List<CoreDocumentSymbol>,
    onSelect: (CoreDocumentSymbol) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var query by remember { mutableStateOf(initialQuery) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val filtered = remember(query, symbols) {
        val q = query.trim().removePrefix("@").trim()
        if (q.isEmpty()) symbols
        else symbols.filter {
            it.name.contains(q, ignoreCase = true) || it.kind.contains(q, ignoreCase = true)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 42.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(520.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(8.dp),
        ) {
            OverlaySearchField(
                value = query,
                placeholder = "@ Ir a símbolo en el editor (Ctrl+Shift+O)...",
                focusRequester = focusRequester,
                onValueChange = { query = it },
                onSubmit = { filtered.firstOrNull()?.let { onSelect(it) } },
            )
            Spacer(Modifier.height(6.dp))
            if (filtered.isEmpty()) {
                Text(
                    text = if (symbols.isEmpty()) "Sin símbolos AST disponibles para este archivo" else "Sin coincidencias",
                    color = colors.tabInactiveFg,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(filtered, key = { "${it.kind}:${it.name}:${it.line}:${it.colUtf16}" }) { sym ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { onSelect(sym) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = sym.kind,
                                color = colors.tabActiveBorderTop,
                                fontSize = 10.5.sp,
                                fontFamily = JetBrainsMonoFamily,
                                modifier = Modifier.width(54.dp),
                            )
                            Text(
                                text = sym.name,
                                color = colors.sideBarFg,
                                fontSize = 12.sp,
                                fontFamily = JetBrainsMonoFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = ":${sym.line + 1}",
                                color = colors.tabInactiveFg,
                                fontSize = 11.sp,
                                fontFamily = JetBrainsMonoFamily,
                            )
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                Text("Esc para cerrar", color = colors.tabInactiveFg, fontSize = 10.5.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
        }
    }
}

@Composable
private fun KeyboardShortcutsModal(
    initialQuery: String,
    onExecuteCommand: (KeyCommand) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var query by remember { mutableStateOf(initialQuery) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val filtered = remember(query) {
        val q = query.trim()
        if (q.isEmpty()) KeybindingCatalog.all
        else KeybindingCatalog.all.filter {
            it.label.contains(q, ignoreCase = true) ||
                it.category.contains(q, ignoreCase = true) ||
                it.shortcut.contains(q, ignoreCase = true)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 40.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .modalWidth(640.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "ATAJOS DE TECLADO (${filtered.size})",
                    color = colors.sideBarTitleFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text("Esc", color = colors.tabInactiveFg, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
            OverlaySearchField(
                value = query,
                placeholder = "Buscar atajo por acción, categoría o tecla (Ctrl+K Ctrl+R)...",
                focusRequester = focusRequester,
                onValueChange = { query = it },
                onSubmit = { filtered.firstOrNull()?.let { onExecuteCommand(it.command) } },
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                items(filtered, key = { "${it.category}:${it.label}" }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { onExecuteCommand(item.command) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.category,
                            color = colors.tabActiveBorderTop,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(74.dp),
                        )
                        Text(
                            text = item.label,
                            color = colors.sideBarFg,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .background(colors.inputBg)
                                .border(1.dp, colors.panelBorder, RoundedCornerShape(3.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = item.shortcut,
                                color = colors.editorFg,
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

@Composable
private fun AboutValCodeModal(
    engineInfo: CoreEngineInfo?,
    languagesCount: Int,
    themesCount: Int,
    extensionsCount: Int,
    wasmPluginsCount: Int,
    inputModeLabel: String,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val rt = Runtime.getRuntime()
    val jvmUsedMb = ((rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)).coerceAtLeast(1)

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(460.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "ValCode IDE",
                color = colors.tabActiveBorderTop,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "IDE nativo y sin conexión para Android (Rust + UniFFI + Compose + Termux)",
                color = colors.sideBarFg,
                fontSize = 12.sp,
            )
            Text(
                text = buildString {
                    appendLine("Core Rust: v${engineInfo?.coreVersion ?: "0.1.0"} (${engineInfo?.targetArch ?: "aarch64"})")
                    appendLine("Lenguajes: $languagesCount (Tree-sitter ${engineInfo?.treeSitterCount ?: 0} + TextMate 100+)")
                    appendLine("Temas cargados: $themesCount · VSIX instalados: $extensionsCount · WASM: $wasmPluginsCount")
                    appendLine("Modo de entrada: $inputModeLabel · Heap JVM usado: ${jvmUsedMb} MB")
                    append("Seguridad: Sandbox W^X WASM (sin ejecución de JS .vsix)")
                },
                color = colors.editorFg,
                fontSize = 11.sp,
                fontFamily = JetBrainsMonoFamily,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.buttonBg)
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Aceptar", color = colors.buttonFg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun RenameEntryModal(
    currentName: String,
    isDir: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var text by remember(currentName) { mutableStateOf(currentName) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(380.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (isDir) "Renombrar carpeta" else "Renombrar archivo",
                color = colors.sideBarTitleFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            OverlaySearchField(
                value = text,
                placeholder = currentName,
                focusRequester = focusRequester,
                onValueChange = { text = it },
                onSubmit = { if (text.isNotBlank()) onConfirm(text) },
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = "Cancelar",
                    color = colors.tabInactiveFg,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.buttonBg)
                        .clickable { if (text.isNotBlank()) onConfirm(text) }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Renombrar", color = colors.buttonFg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun ConfirmDeleteModal(
    name: String,
    isDir: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(380.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.errorFg, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (isDir) "¿Eliminar carpeta y su contenido?" else "¿Eliminar archivo?",
                color = colors.sideBarTitleFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = name,
                color = colors.editorFg,
                fontSize = 12.sp,
                fontFamily = JetBrainsMonoFamily,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = "Cancelar",
                    color = colors.tabInactiveFg,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.errorFg)
                        .clickable(onClick = onConfirm)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text("Eliminar", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun ConfirmCloseModal(
    names: List<String>,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    // Con teclado físico, Enter guarda (Escape ya cancela).
    val saveFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { saveFocus.requestFocus() } }
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(420.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (names.size == 1) {
                    "¿Guardar los cambios de ${names.first()}?"
                } else {
                    "¿Guardar los cambios de ${names.size} archivos?"
                },
                color = colors.sideBarTitleFg,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (names.size == 1) {
                    "Si no los guardas, se pierden."
                } else {
                    names.take(6).joinToString("\n") + if (names.size > 6) "\n…y ${names.size - 6} más" else ""
                },
                color = colors.editorFg,
                fontSize = 12.sp,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogButton("Cancelar", colors.tabInactiveFg, null, onDismiss)
                DialogButton("No guardar", colors.errorFg, null, onDiscard)
                DialogButton("Guardar", colors.buttonFg, colors.buttonBg, onSave, Modifier.focusRequester(saveFocus))
            }
        }
    }
}

/** Sin foco inicial en ningún botón: un Enter que se estaba escribiendo no debe decidir por nadie. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FileConflictModal(
    title: String,
    onKeepMine: () -> Unit,
    onUseDisk: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(440.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "$title cambió fuera del editor",
                color = colors.sideBarTitleFg,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Lo modificó otro programa y aquí tienes cambios sin guardar. ¿Qué versión se queda?\n" +
                    "Si eliges la del disco, con Deshacer recuperas la tuya.",
                color = colors.editorFg,
                fontSize = 12.sp,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DialogButton("Decidir después", colors.tabInactiveFg, null, onDismiss)
                DialogButton("La del disco", colors.buttonFg, colors.buttonBg, onUseDisk)
                DialogButton("La mía", colors.buttonFg, colors.buttonBg, onKeepMine)
            }
        }
    }
}

@Composable
private fun SaveAsModal(
    parentDir: String,
    suggestedName: String,
    error: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var name by remember { mutableStateOf(suggestedName) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .modalWidth(420.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.focusBorder, RoundedCornerShape(6.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Guardar como", color = colors.sideBarTitleFg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = "En $parentDir",
                color = colors.tabInactiveFg,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            OverlaySearchField(
                value = name,
                placeholder = "carpeta/archivo.py",
                focusRequester = focusRequester,
                onValueChange = { name = it },
                onSubmit = { if (name.isNotBlank()) onConfirm(name) },
            )
            if (error != null) {
                Text(error, color = colors.errorFg, fontSize = 12.sp)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogButton("Cancelar", colors.tabInactiveFg, null, onDismiss)
                DialogButton("Guardar", colors.buttonFg, colors.buttonBg, { if (name.isNotBlank()) onConfirm(name) })
            }
        }
    }
}

@Composable
private fun DialogButton(
    label: String,
    fg: Color,
    bg: Color?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(4.dp))
            .then(if (bg != null) Modifier.background(bg) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
