package dev.valcode.ide.ui.overlays

import android.os.Build
import android.os.SystemClock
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreSnippetFile
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.code.CodeHelp
import dev.valcode.ide.git.SourceControl
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.KeybindingCatalog
import dev.valcode.ide.ui.icons.FileIcon
import dev.valcode.ide.ui.icons.SymbolIcon
import dev.valcode.ide.ui.icons.iconThemeLabel
import dev.valcode.ide.ui.workbench.GitQuestion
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
    touch: Boolean,
    cursorLine: Int,
    cursorCol: Int,
    colorTheme: String,
    iconTheme: String,
    onPreviewTheme: (String?) -> Unit,
    onSelectTheme: (String) -> Unit,
    onSelectIconTheme: (String) -> Unit,
    languages: List<CoreLanguage>,
    wasmPlugins: List<CoreWasmPlugin> = emptyList(),
    engineInfo: CoreEngineInfo? = null,
    themesCount: Int = 0,
    installedExtensionsCount: Int = 0,
    onDismiss: () -> Unit,
    onQuickInputChange: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onExecuteCommand: (KeyCommand) -> Unit,
    onImportVsixRequested: () -> Unit,
    onToggleMinimap: () -> Unit,
    onToggleStickyScroll: () -> Unit = {},
    onToggleAutoSave: () -> Unit = {},
    onDeleteEntry: (path: String, isDir: Boolean) -> Unit = { _, _ -> },
    onSelectLanguage: (String) -> Unit,
    /** Columnas de la sangría del archivo activo. */
    indentSize: Int,
    onChangeIndentation: (CoreEditorAction) -> Unit,
    onPickIndentSize: (insertSpaces: Boolean) -> Unit,
    /** Pide el nombre de un archivo de fragmentos nuevo. */
    onNewSnippetFile: (inWorkspace: Boolean) -> Unit,
    onCreateSnippetFile: (languageId: String, name: String, inWorkspace: Boolean) -> Unit,
    git: SourceControl,
    codeHelp: CodeHelp,
    /** El archivo a la vista, para comparar sus cambios. */
    activePath: String?,
    onCycleInputMode: () -> Unit = {},
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit = { _, _ -> },
    onGoToLine: (line1Based: Int, col1Based: Int) -> Unit = { _, _ -> },
    onGoToSymbolJump: (line0Based: Int, colUtf16: Int) -> Unit = { _, _ -> },
    onSaveAndClose: (WorkbenchOverlay.ConfirmCloseDialog) -> Unit = {},
    onDiscardAndClose: (WorkbenchOverlay.ConfirmCloseDialog) -> Unit = {},
    onSaveAs: (WorkbenchOverlay.SaveAsDialog, name: String) -> Unit = { _, _ -> },
    onResolveConflict: (docId: Long, keepMine: Boolean) -> Unit = { _, _ -> },
    onCompareWithDisk: (WorkbenchOverlay.FileConflictDialog) -> Unit = {},
) {
    if (overlay is WorkbenchOverlay.None) return

    val colors = ValCodeTheme.colors

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (overlay is WorkbenchOverlay.QuickInput) Color.Transparent else Color.Black.copy(alpha = 0.28f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        when (overlay) {
            // Un solo cuadro para todos: al escribir «>» o «@» cambia lo que busca sin perder el foco.
            is WorkbenchOverlay.QuickInput -> {
                if (overlay is WorkbenchOverlay.ThemePicker) {
                    // Se cierre como se cierre, queda el tema elegido y no el último visto.
                    DisposableEffect(Unit) { onDispose { onPreviewTheme(null) } }
                }
                fun picking(action: () -> Unit): () -> Unit = {
                    onDismiss()
                    action()
                }
                QuickPick(
                    input = overlay.input,
                    placeholder = when (overlay) {
                        is WorkbenchOverlay.LanguagePicker -> "Seleccionar modo de lenguaje"
                        is WorkbenchOverlay.IndentationPicker ->
                            if (overlay.insertSpaces == null) "Seleccionar acción" else "Seleccionar tamaño de tabulación para el archivo actual"
                        is WorkbenchOverlay.ThemePicker -> "Seleccionar tema de color (flechas arriba/abajo para ver la vista previa)"
                        is WorkbenchOverlay.IconThemePicker -> "Seleccionar tema de icono de archivo"
                        is WorkbenchOverlay.SnippetFilePicker -> "Seleccionar archivo de fragmentos de código o crear fragmentos"
                        is WorkbenchOverlay.SnippetFileName -> "Escribir el nombre del archivo de fragmentos de código"
                        is WorkbenchOverlay.BranchPicker -> "Elegir una rama o escribir el nombre de una nueva"
                        is WorkbenchOverlay.GitInput -> overlay.question.placeholder()
                        is WorkbenchOverlay.References -> "Ir a uno de los ${overlay.places.size} sitios donde se usa"
                        is WorkbenchOverlay.RenameSymbol -> "Nombre nuevo de «${overlay.oldName}»"
                        is WorkbenchOverlay.CodeActions -> "Elegir una corrección o un cambio"
                        else -> "Buscar archivos por nombre (escribe > para comandos, @ para símbolos o : para ir a una línea)"
                    },
                    current = when (overlay) {
                        is WorkbenchOverlay.ThemePicker -> colorTheme
                        is WorkbenchOverlay.IconThemePicker -> iconTheme
                        is WorkbenchOverlay.IndentationPicker -> indentSize.toString()
                        else -> null
                    },
                    onHighlight = if (overlay is WorkbenchOverlay.ThemePicker) onPreviewTheme else null,
                    items = when (overlay) {
                        is WorkbenchOverlay.QuickOpen -> remember(overlay) {
                            overlay.results.map { file ->
                                val name = file.relativePath.substringAfterLast('/')
                                QuickPickItem(
                                    key = file.fullPath,
                                    label = name,
                                    matches = looseMatches(name, overlay.query),
                                    detail = file.relativePath.substringBeforeLast('/', ""),
                                    icon = { FileIcon(name) },
                                    onPick = { onOpenFile(file.fullPath) },
                                )
                            }
                        }
                        is WorkbenchOverlay.CommandPalette -> {
                            val commands = paletteCommands(
                                wasmPlugins = wasmPlugins,
                                onImportVsixRequested = onImportVsixRequested,
                                onToggleMinimap = onToggleMinimap,
                                onToggleStickyScroll = onToggleStickyScroll,
                                onToggleAutoSave = onToggleAutoSave,
                                git = git,
                                activePath = activePath,
                                onCycleInputMode = onCycleInputMode,
                                onRunWasmPlugin = onRunWasmPlugin,
                            )
                            commands.mapNotNull { item ->
                                QuickPickItem(
                                    key = item.id,
                                    label = item.label,
                                    matches = wordMatches(item.label, overlay.query) ?: return@mapNotNull null,
                                    shortcut = item.shortcut,
                                    onPick = picking {
                                        item.customAction?.invoke() ?: item.command?.let(onExecuteCommand)
                                    },
                                )
                            }
                        }
                        is WorkbenchOverlay.GoToSymbol -> remember(overlay) {
                            overlay.symbols.mapIndexedNotNull { index, symbol ->
                                QuickPickItem(
                                    key = "$index",
                                    label = symbol.name,
                                    matches = wordMatches(symbol.name, overlay.query) ?: return@mapIndexedNotNull null,
                                    detail = symbol.detail,
                                    icon = { SymbolIcon(symbol.icon) },
                                    onPick = picking { onGoToSymbolJump(symbol.line, symbol.colUtf16) },
                                )
                            }
                        }
                        is WorkbenchOverlay.GoToLine -> listOf(goToLineItem(overlay.query, cursorLine, cursorCol) { line, col ->
                            onDismiss()
                            onGoToLine(line, col)
                        })
                        is WorkbenchOverlay.IndentationPicker -> indentationItems(overlay, onChangeIndentation, onPickIndentSize)
                        is WorkbenchOverlay.LanguagePicker -> remember(overlay, languages) {
                            (listOf("plaintext" to "Texto sin formato") + languages.map { it.id to it.name })
                                .mapNotNull { (id, name) ->
                                    QuickPickItem(
                                        key = id,
                                        label = name,
                                        matches = wordMatches(name, overlay.query)
                                            ?: if (id.contains(overlay.query, ignoreCase = true)) emptyList() else return@mapNotNull null,
                                        detail = "($id)",
                                        onPick = { onSelectLanguage(id) },
                                    )
                                }
                        }
                        is WorkbenchOverlay.ThemePicker -> remember(overlay) {
                            overlay.themes.mapNotNull { (name, isDark) ->
                                QuickPickItem(
                                    key = name,
                                    label = name,
                                    matches = wordMatches(name, overlay.query) ?: return@mapNotNull null,
                                    group = if (isDark) "temas oscuros" else "temas claros",
                                    onPick = { onSelectTheme(name) },
                                )
                            }
                        }
                        is WorkbenchOverlay.IconThemePicker -> overlay.themes.mapNotNull { id ->
                            val name = iconThemeLabel(id)
                            QuickPickItem(
                                key = id,
                                label = name,
                                matches = wordMatches(name, overlay.query) ?: return@mapNotNull null,
                                onPick = { onSelectIconTheme(id) },
                            )
                        }
                        is WorkbenchOverlay.SnippetFilePicker -> remember(overlay) {
                            snippetFileItems(overlay, onNewSnippetFile) { file ->
                                if (file.path.isEmpty()) onCreateSnippetFile(file.languageId, "", false) else onOpenFile(file.path)
                            }
                        }
                        is WorkbenchOverlay.BranchPicker -> remember(overlay) { branchItems(overlay, System.currentTimeMillis(), git) }
                        is WorkbenchOverlay.GitInput -> gitInputItems(overlay, git)
                        is WorkbenchOverlay.References -> remember(overlay) { referenceItems(overlay, codeHelp) }
                        is WorkbenchOverlay.RenameSymbol -> renameItems(overlay, codeHelp)
                        is WorkbenchOverlay.CodeActions -> remember(overlay) { codeActionItems(overlay, codeHelp) }
                        is WorkbenchOverlay.SnippetFileName -> listOfNotNull(
                            overlay.name.trim().ifEmpty { null }?.let { name ->
                                QuickPickItem(
                                    key = "crear",
                                    label = "Crear «${name.removeSuffix(".code-snippets")}.code-snippets»",
                                    onPick = { onCreateSnippetFile("", name, overlay.inWorkspace) },
                                )
                            },
                        )
                    },
                    emptyText = when {
                        overlay is WorkbenchOverlay.GoToSymbol && overlay.symbols.isEmpty() ->
                            "Este archivo no tiene símbolos que mostrar"
                        overlay is WorkbenchOverlay.SnippetFileName -> "Escribe un nombre y pulsa Intro"
                        overlay is WorkbenchOverlay.GitInput -> overlay.question.emptyText()
                        overlay is WorkbenchOverlay.RenameSymbol -> "Escribe el nombre nuevo y pulsa Intro"
                        overlay !is WorkbenchOverlay.QuickOpen -> "No hay resultados coincidentes"
                        overlay.isLoading -> "Leyendo los archivos del proyecto…"
                        overlay.error != null -> "No se pudieron leer los archivos: ${overlay.error}"
                        else -> "No hay archivos coincidentes"
                    },
                    touch = touch,
                    startsSelected = overlay is WorkbenchOverlay.RenameSymbol,
                    onInputChange = onQuickInputChange,
                )
            }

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
                onShowLicenses = {
                    onDismiss()
                    onExecuteCommand(KeyCommand.OPEN_LICENSES)
                },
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
                onCompare = { onCompareWithDisk(overlay) },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.GitPrompt -> GitPromptModal(overlay, onConfirm = { git.decide(overlay.decision) }, onDismiss = onDismiss)

            WorkbenchOverlay.GitIdentityDialog -> GitIdentityModal(onConfirm = git::setIdentity, onDismiss = onDismiss)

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
internal fun Modifier.modalWidth(max: Dp): Modifier =
    padding(horizontal = 12.dp).widthIn(max = max).fillMaxWidth()

private fun paletteCommands(
    wasmPlugins: List<CoreWasmPlugin>,
    onImportVsixRequested: () -> Unit,
    onToggleMinimap: () -> Unit,
    onToggleStickyScroll: () -> Unit,
    onToggleAutoSave: () -> Unit,
    git: SourceControl,
    activePath: String?,
    onCycleInputMode: () -> Unit,
    onRunWasmPlugin: (pluginId: String, commandId: String) -> Unit,
): List<PaletteActionItem> {
    val builtin = listOf(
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
        PaletteActionItem(KeyCommand.OPEN_KEYBINDINGS, "keybindings", "Preferencias: Abrir métodos abreviados de teclado", "Ctrl+K Ctrl+S"),
        PaletteActionItem(KeyCommand.CHANGE_INDENTATION, "indentation", "Cambiar la sangría del archivo", ""),
        PaletteActionItem(KeyCommand.CHANGE_LANGUAGE_MODE, "lang_mode", "Cambiar modo de lenguaje", "Ctrl+K M"),
        PaletteActionItem(KeyCommand.GLOBAL_SEARCH, "global_search", "Buscar en todo el proyecto (Search in Files)", "Ctrl+Shift+F"),
        PaletteActionItem(KeyCommand.TRIGGER_COMPLETION, "lsp_completion", "Desencadenar sugerencia", "Ctrl+Space"),
        PaletteActionItem(KeyCommand.GOTO_DEFINITION, "lsp_def", "LSP: Ir a definición (Go to Definition)", "F12"),
        PaletteActionItem(KeyCommand.FIND_REFERENCES, "lsp_refs", "Ir a referencias", "Shift+F12"),
        PaletteActionItem(KeyCommand.RENAME_SYMBOL, "lsp_rename", "Cambiar el nombre del símbolo", "F2"),
        PaletteActionItem(KeyCommand.QUICK_FIX, "lsp_fix", "Corrección rápida", "Ctrl+."),
        PaletteActionItem(KeyCommand.TRIGGER_PARAMETER_HINTS, "lsp_params", "Mostrar los parámetros de la llamada", "Ctrl+Shift+Space"),
        PaletteActionItem(KeyCommand.SHOW_HOVER, "lsp_hover", "LSP: Mostrar documentación Hover", "Ctrl+K Ctrl+I"),
        PaletteActionItem(KeyCommand.FORMAT_DOCUMENT, "lsp_fmt", "LSP: Formatear documento", "Alt+Shift+F"),
        PaletteActionItem(KeyCommand.NEXT_PROBLEM, "next_prob", "Problemas: Siguiente error o advertencia", "F8"),
        PaletteActionItem(KeyCommand.PREV_PROBLEM, "prev_prob", "Problemas: Error o advertencia anterior", "Shift+F8"),
        PaletteActionItem(null, "git_sync", "Git: Sincronizar cambios", "") { git.run(CoreGitAction.Sync) },
        PaletteActionItem(null, "git_push", "Git: Subir cambios", "") { git.run(CoreGitAction.Push) },
        PaletteActionItem(null, "git_pull", "Git: Bajar cambios", "") { git.run(CoreGitAction.Pull) },
        PaletteActionItem(null, "git_fetch", "Git: Mirar si hay cambios en el servidor", "") { git.run(CoreGitAction.Fetch) },
        PaletteActionItem(null, "git_publish", "Git: Publicar rama", "") { git.run(CoreGitAction.Publish) },
        PaletteActionItem(null, "git_switch", "Git: Cambiar de rama...", "", git::pickBranch),
        PaletteActionItem(null, "git_branch", "Git: Crear rama...", "") { git.ask(GitQuestion.NEW_BRANCH) },
        PaletteActionItem(null, "git_clone", "Git: Clonar repositorio...", "") { git.ask(GitQuestion.CLONE_URL) },
        PaletteActionItem(null, "git_changes", "Git: Abrir los cambios del archivo", "") { git.openChanges(activePath) },
        PaletteActionItem(null, "git_stage_all", "Git: Preparar todos los cambios", "") { git.run(CoreGitAction.StageAll) },
        PaletteActionItem(null, "git_refresh", "Git: Actualizar estado y marcas", "", git::refresh),
        PaletteActionItem(KeyCommand.NEW_TERMINAL, "new_term", "Terminal: Nueva terminal integrada", "Ctrl+Shift+`"),
        PaletteActionItem(KeyCommand.SPLIT_EDITOR, "split", "Ver: Dividir Editor (Split View)", "Ctrl+\\"),
        PaletteActionItem(KeyCommand.MARKDOWN_PREVIEW, "md_preview", "Markdown: Abrir vista previa", "Ctrl+Shift+V"),
        PaletteActionItem(KeyCommand.MARKDOWN_PREVIEW_BESIDE, "md_beside", "Markdown: Abrir vista previa en el lateral", "Ctrl+K V"),
        PaletteActionItem(KeyCommand.TOGGLE_SIDEBAR, "sidebar", "Ver: Alternar Barra Lateral", "Ctrl+B"),
        PaletteActionItem(KeyCommand.TOGGLE_PANEL, "panel", "Ver: Alternar Panel Inferior", "Ctrl+J"),
        PaletteActionItem(KeyCommand.FIND, "find", "Editar: Buscar en archivo", "Ctrl+F"),
        PaletteActionItem(KeyCommand.FIND_NEXT, "find_next", "Editar: Coincidencia siguiente", "F3"),
        PaletteActionItem(KeyCommand.FIND_PREVIOUS, "find_previous", "Editar: Coincidencia anterior", "Shift+F3"),
        PaletteActionItem(KeyCommand.REPLACE, "replace", "Editar: Reemplazar en archivo", "Ctrl+H"),
        PaletteActionItem(KeyCommand.TOGGLE_COMMENT, "comment", "Alternar comentario de línea", "Ctrl+/"),
        PaletteActionItem(KeyCommand.TOGGLE_BLOCK_COMMENT, "block_comment", "Alternar comentario de bloque", "Shift+Alt+A"),
        PaletteActionItem(KeyCommand.DELETE_LINE, "del_line", "Editar: Eliminar línea", "Ctrl+Shift+K"),
        PaletteActionItem(KeyCommand.DUPLICATE_LINE_DOWN, "dup_down", "Selección: Duplicar línea abajo", "Shift+Alt+↓"),
        PaletteActionItem(KeyCommand.SELECT_NEXT_OCCURRENCE, "ctrl_d", "Selección: Añadir siguiente ocurrencia", "Ctrl+D"),
        PaletteActionItem(KeyCommand.SELECT_ALL_OCCURRENCES, "all_occ", "Selección: Seleccionar todas las ocurrencias", "Ctrl+Shift+L"),
        PaletteActionItem(KeyCommand.OPEN_THEME_PICKER, "themes", "Preferencias: Tema de color", "Ctrl+K Ctrl+T"),
        PaletteActionItem(KeyCommand.OPEN_ICON_THEME_PICKER, "icon_themes", "Preferencias: Tema de icono de archivo", ""),
        PaletteActionItem(KeyCommand.OPEN_SETTINGS, "settings", "Preferencias: Abrir configuración (interfaz de usuario)", "Ctrl+,"),
        PaletteActionItem(KeyCommand.OPEN_SETTINGS_JSON, "settings_json", "Preferencias: Abrir configuración del usuario (JSON)", ""),
        PaletteActionItem(KeyCommand.CONFIGURE_SNIPPETS, "snippets", "Fragmentos de código: Configurar fragmentos de código", ""),
        PaletteActionItem(null, "vsix", "Extensiones: Importar tema, iconos o gramática .vsix", "", onImportVsixRequested),
        PaletteActionItem(KeyCommand.ZOOM_IN, "zoom_in", "Ver: Aumentar tamaño de fuente", "Ctrl++"),
        PaletteActionItem(KeyCommand.ZOOM_OUT, "zoom_out", "Ver: Reducir tamaño de fuente", "Ctrl+-"),
        PaletteActionItem(KeyCommand.ZOOM_RESET, "zoom_reset", "Ver: Restablecer tamaño de fuente", "Ctrl+0"),
        PaletteActionItem(KeyCommand.OPEN_ABOUT, "about", "Ayuda: Acerca de ValCode", ""),
        PaletteActionItem(KeyCommand.OPEN_LICENSES, "licenses", "Ayuda: Licencias de terceros", ""),
    )
    return builtin + wasmPlugins.flatMap { plugin ->
        plugin.commands.map { cmd ->
            PaletteActionItem(
                command = null,
                id = "wasm:${plugin.id}:${cmd.id}",
                label = cmd.title,
                shortcut = "",
                customAction = { onRunWasmPlugin(plugin.id, cmd.id) },
            )
        }
    }
}

/** La única fila de «:»: dice adónde se va, o dónde se está mientras no se escribe un número. */
private fun goToLineItem(query: String, cursorLine: Int, cursorCol: Int, onGo: (line: Int, col: Int) -> Unit): QuickPickItem {
    val parts = query.split(':', ',').map { it.trim().toIntOrNull()?.coerceAtLeast(1) }
    val line = parts.first()
    val col = parts.getOrNull(1)
    return QuickPickItem(
        key = "line",
        label = when {
            line == null -> "Línea actual: $cursorLine, carácter: $cursorCol. Escribe el número de línea al que quieres ir."
            col == null -> "Ir a la línea $line."
            else -> "Ir a la línea $line y al carácter $col."
        },
        onPick = { if (line != null) onGo(line, col ?: 1) },
    )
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
        Triple("Ir a referencias", "Shift+F12", KeyCommand.FIND_REFERENCES),
        Triple("Ir a símbolo", "Ctrl+Shift+O", KeyCommand.GOTO_SYMBOL),
        Triple("Cambiar el nombre", "F2", KeyCommand.RENAME_SYMBOL),
        Triple("Corrección rápida", "Ctrl+.", KeyCommand.QUICK_FIX),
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
                .border(1.dp, colors.widgetBorder, RoundedCornerShape(6.dp))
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
internal fun OverlaySearchField(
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
                fontSize = 13.sp,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(
                color = colors.inputFg,
                fontSize = 13.sp,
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
                                .border(1.dp, colors.widgetBorder, RoundedCornerShape(3.dp))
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
    onShowLicenses: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }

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
                text = "ValCode",
                color = colors.tabActiveBorderTop,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Editor de código abierto para Android. No está afiliado a Microsoft.",
                color = colors.sideBarFg,
                fontSize = 12.sp,
            )
            Text(
                text = buildString {
                    appendLine("Versión: $version (${engineInfo?.targetArch.orEmpty()})")
                    appendLine("Android: ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Lenguajes: $languagesCount · Temas: $themesCount")
                    append("Extensiones: $extensionsCount · Plugins WASM: $wasmPluginsCount")
                },
                color = colors.editorFg,
                fontSize = 11.sp,
                fontFamily = JetBrainsMonoFamily,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Licencias de terceros",
                    color = colors.tabActiveBorderTop,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable(onClick = onShowLicenses).padding(vertical = 6.dp),
                )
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
    onCompare: () -> Unit,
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
                DialogButton("Comparar", colors.textLinkFg, null, onCompare)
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
internal fun DialogButton(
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

private fun indentationItems(
    overlay: WorkbenchOverlay.IndentationPicker,
    onChange: (CoreEditorAction) -> Unit,
    onPickSize: (insertSpaces: Boolean) -> Unit,
): List<QuickPickItem> {
    fun item(label: String, group: String = "", onPick: () -> Unit) =
        wordMatches(label, overlay.query)?.let { QuickPickItem(key = label, label = label, matches = it, group = group, onPick = onPick) }

    val insertSpaces = overlay.insertSpaces
    if (insertSpaces != null) {
        return (1..8).mapNotNull { item(it.toString()) { onChange(CoreEditorAction.SetIndentation(it, insertSpaces)) } }
    }
    fun convert(toSpaces: Boolean) = onChange(CoreEditorAction.ConvertIndentation(toSpaces, SystemClock.uptimeMillis()))
    return listOfNotNull(
        item("Aplicar sangría con espacios", "cambiar vista") { onPickSize(true) },
        item("Aplicar sangría con tabulaciones", "cambiar vista") { onPickSize(false) },
        item("Detectar sangría del contenido", "cambiar vista") { onChange(CoreEditorAction.DetectIndentation) },
        item("Convertir sangría en espacios", "convertir archivo") { convert(toSpaces = true) },
        item("Convertir sangría en tabulaciones", "convertir archivo") { convert(toSpaces = false) },
    )
}

/** Los archivos de fragmentos que hay, los que se pueden crear y un lenguaje por fila. */
private fun snippetFileItems(
    overlay: WorkbenchOverlay.SnippetFilePicker,
    onNewFile: (inWorkspace: Boolean) -> Unit,
    onPick: (CoreSnippetFile) -> Unit,
): List<QuickPickItem> {
    fun item(key: String, label: String, detail: String, group: String, pick: () -> Unit): QuickPickItem? {
        val matches = wordMatches(label, overlay.query)
            ?: if (overlay.query.isNotBlank() && detail.contains(overlay.query, ignoreCase = true)) emptyList() else return null
        return QuickPickItem(key = key, label = label, matches = matches, detail = detail, group = group, onPick = pick)
    }
    fun row(file: CoreSnippetFile, group: String) =
        item(file.path + file.languageId, file.label, "(${file.detail})", group) { onPick(file) }
    val (existing, missing) = overlay.files.partition { it.path.isNotEmpty() }
    val new = listOf(
        item("nuevo-global", "Nuevo archivo de fragmentos de código globales...", "", "nuevos fragmentos") { onNewFile(false) },
        if (overlay.hasProject) {
            item("nuevo-proyecto", "Nuevo archivo de fragmentos de código para este proyecto...", "", "nuevos fragmentos") { onNewFile(true) }
        } else {
            null
        },
    )
    return existing.mapNotNull { row(it, "fragmentos existentes") } + new.filterNotNull() + missing.mapNotNull { row(it, "nuevos fragmentos") }
}
