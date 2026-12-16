package dev.valcode.ide.ui.overlays

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreLspCompletionItem
import dev.valcode.ide.bridge.CoreQuickOpenMatch
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.KeyCommand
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
    onDismiss: () -> Unit,
    onQuickOpenQueryChange: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onCommandPaletteQueryChange: (String) -> Unit,
    onExecuteCommand: (KeyCommand) -> Unit,
    onImportVsixRequested: () -> Unit,
    onToggleMinimap: () -> Unit,
    onCreateEntry: (parentDir: String, name: String, isDir: Boolean) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onInsertCompletion: (String) -> Unit,
    onRefreshGit: () -> Unit,
    onCycleInputMode: () -> Unit = {},
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit = { _, _ -> },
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

            WorkbenchOverlay.None -> Unit
        }
    }
}

@Composable
private fun QuickOpenModal(
    query: String,
    results: List<CoreQuickOpenMatch>,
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
                .width(560.dp)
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
                    text = "Sin coincidencias en el workspace",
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
    onRefreshGit: () -> Unit,
    onCycleInputMode: () -> Unit,
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val commands = remember(wasmPlugins, onImportVsixRequested, onToggleMinimap, onRefreshGit, onCycleInputMode, onRunWasmPlugin) {
        val base = listOf(
            PaletteActionItem(KeyCommand.DEBUG_START_OR_CONTINUE, "dap_start", "Depurar: Iniciar / Continuar (Debug)", "F5"),
            PaletteActionItem(KeyCommand.TOGGLE_BREAKPOINT, "dap_bp", "Depurar: Alternar Breakpoint en línea actual", "F9"),
            PaletteActionItem(KeyCommand.DEBUG_STEP_OVER, "dap_over", "Depurar: Paso por encima (Step Over)", "F10"),
            PaletteActionItem(KeyCommand.DEBUG_STEP_INTO, "dap_in", "Depurar: Entrar en llamada (Step Into)", "F11"),
            PaletteActionItem(KeyCommand.DEBUG_STEP_OUT, "dap_out", "Depurar: Salir de función (Step Out)", "Shift+F11"),
            PaletteActionItem(KeyCommand.DEBUG_STOP, "dap_stop", "Depurar: Detener sesión DAP", "Shift+F5"),
            PaletteActionItem(null, "input_mode", "Preferencias: Alternar Modo Desktop / Táctil / Auto", "", onCycleInputMode),
            PaletteActionItem(KeyCommand.CHANGE_LANGUAGE_MODE, "lang_mode", "Cambiar modo de lenguaje (Change Language Mode)", "Ctrl+K M"),
            PaletteActionItem(KeyCommand.GLOBAL_SEARCH, "global_search", "Buscar en todo el proyecto (Search in Files)", "Ctrl+Shift+F"),
            PaletteActionItem(KeyCommand.TRIGGER_COMPLETION, "lsp_completion", "LSP: Mostrar sugerencias (Autocomplete)", "Ctrl+Space"),
            PaletteActionItem(KeyCommand.GOTO_DEFINITION, "lsp_def", "LSP: Ir a definición (Go to Definition)", "F12"),
            PaletteActionItem(KeyCommand.SHOW_HOVER, "lsp_hover", "LSP: Mostrar documentación Hover", "Ctrl+K Ctrl+I"),
            PaletteActionItem(KeyCommand.FORMAT_DOCUMENT, "lsp_fmt", "LSP: Formatear documento", "Alt+Shift+F"),
            PaletteActionItem(null, "git_refresh", "Git: Actualizar estado y marcas", "", onRefreshGit),
            PaletteActionItem(KeyCommand.SAVE, "save", "Archivo: Guardar", "Ctrl+S"),
            PaletteActionItem(KeyCommand.SPLIT_EDITOR, "split", "Ver: Dividir Editor (Split View)", "Ctrl+\\"),
            PaletteActionItem(KeyCommand.TOGGLE_SIDEBAR, "sidebar", "Ver: Alternar Barra Lateral", "Ctrl+B"),
            PaletteActionItem(KeyCommand.TOGGLE_PANEL, "panel", "Ver: Alternar Panel Inferior", "Ctrl+J"),
            PaletteActionItem(KeyCommand.FIND, "find", "Editar: Buscar en archivo", "Ctrl+F"),
            PaletteActionItem(KeyCommand.REPLACE, "replace", "Editar: Reemplazar en archivo", "Ctrl+H"),
            PaletteActionItem(KeyCommand.TOGGLE_COMMENT, "comment", "Editar: Comentar / Descomentar línea", "Ctrl+/"),
            PaletteActionItem(KeyCommand.SELECT_NEXT_OCCURRENCE, "ctrl_d", "Selección: Añadir siguiente ocurrencia", "Ctrl+D"),
            PaletteActionItem(KeyCommand.OPEN_THEME_PICKER, "themes", "Preferencias: Elegir Tema de Color", "Ctrl+K Ctrl+T"),
            PaletteActionItem(KeyCommand.OPEN_SETTINGS, "settings", "Preferencias: Abrir settings.json", "Ctrl+K Ctrl+S"),
            PaletteActionItem(null, "minimap", "Ver: Alternar Minimap", "", onToggleMinimap),
            PaletteActionItem(null, "vsix", "Extensiones: Importar tema, iconos o gramática .vsix", "", onImportVsixRequested),
            PaletteActionItem(KeyCommand.ZOOM_IN, "zoom_in", "Ver: Aumentar tamaño de fuente", "Ctrl++"),
            PaletteActionItem(KeyCommand.ZOOM_OUT, "zoom_out", "Ver: Reducir tamaño de fuente", "Ctrl+-"),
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
                .width(580.dp)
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
                .width(500.dp)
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
                .width(460.dp)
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
                .width(520.dp)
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
        Triple("Copiar", "Ctrl+C", KeyCommand.COPY),
        Triple("Cortar", "Ctrl+X", KeyCommand.CUT),
        Triple("Pegar", "Ctrl+V", KeyCommand.PASTE),
        Triple("Seleccionar todo", "Ctrl+A", KeyCommand.SELECT_ALL),
        Triple("Comentar línea", "Ctrl+/", KeyCommand.TOGGLE_COMMENT),
        Triple("Paleta de comandos", "Ctrl+Shift+P", KeyCommand.COMMAND_PALETTE),
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .offset { IntOffset(xPx.roundToInt().coerceAtLeast(12), yPx.roundToInt().coerceAtLeast(40)) }
                .width(240.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.panelBorder, RoundedCornerShape(6.dp))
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
                .width(380.dp)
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
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
        )
    }
}
