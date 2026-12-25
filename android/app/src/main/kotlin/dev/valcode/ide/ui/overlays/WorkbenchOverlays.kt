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
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInWindow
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
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreSnippetFile
import dev.valcode.ide.bridge.CoreViewContainer
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.code.CodeHelp
import dev.valcode.ide.extensions.ExtensionRuntime
import dev.valcode.ide.extensions.NAVIGATION
import dev.valcode.ide.extensions.mergedMenu
import dev.valcode.ide.git.SourceControl
import dev.valcode.ide.l10n.L10n
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.buttonSurface
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.KeybindingCatalog
import dev.valcode.ide.ui.icons.FileIcon
import dev.valcode.ide.ui.icons.SymbolIcon
import dev.valcode.ide.ui.icons.iconThemeLabel
import dev.valcode.ide.ui.uniqueKeys
import dev.valcode.ide.ui.workbench.GitQuestion
import dev.valcode.ide.ui.workbench.MenuEntries
import dev.valcode.ide.ui.workbench.TopMenuEntry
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
    displayLanguage: String,
    onSelectDisplayLanguage: (String) -> Unit,
    languages: List<CoreLanguage>,
    wasmPlugins: List<CoreWasmPlugin> = emptyList(),
    engineInfo: CoreEngineInfo? = null,
    themesCount: Int = 0,
    installedExtensions: List<CoreInstalledExtension>,
    isConnected: Boolean,
    runtime: ExtensionRuntime,
    /** Los sitios de la barra lateral donde las extensiones tienen vistas. */
    containers: List<CoreViewContainer>,
    onDismiss: () -> Unit,
    onQuickInputChange: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onExecuteCommand: (KeyCommand) -> Unit,
    /** Los que se eligieron en la paleta, el último primero. */
    usedCommands: List<String>,
    onCommandUsed: (id: String) -> Unit,
    /** Vacío si la interfaz ya está en inglés. */
    englishTexts: () -> Map<String, String>,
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
            .background(if (overlay is WorkbenchOverlay.QuickInput || overlay is WorkbenchOverlay.ContextMenu) Color.Transparent else Color.Black.copy(alpha = 0.28f))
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
                        is WorkbenchOverlay.LanguagePicker -> t("Seleccionar modo de lenguaje")
                        is WorkbenchOverlay.IndentationPicker ->
                            if (overlay.insertSpaces == null) t("Seleccionar acción") else t("Seleccionar tamaño de tabulación para el archivo actual")
                        is WorkbenchOverlay.ThemePicker -> when (overlay.forSystemDark) {
                            null -> t("Seleccionar tema de color (flechas arriba/abajo para ver la vista previa)")
                            true -> t("Seleccionar tema de color para el modo oscuro del sistema")
                            false -> t("Seleccionar tema de color para el modo claro del sistema")
                        }
                        is WorkbenchOverlay.IconThemePicker -> t("Seleccionar tema de icono de archivo")
                        is WorkbenchOverlay.DisplayLanguagePicker -> t("Seleccionar el idioma para mostrar")
                        is WorkbenchOverlay.SnippetFilePicker -> t("Seleccionar archivo de fragmentos de código o crear fragmentos")
                        is WorkbenchOverlay.SnippetFileName -> t("Escribir el nombre del archivo de fragmentos de código")
                        is WorkbenchOverlay.BranchPicker -> overlay.mergeInto?.let { t("Elegir la rama que se fusionará en «{0}»", it) }
                            ?: t("Elegir una rama o escribir el nombre de una nueva")
                        is WorkbenchOverlay.GitInput -> overlay.question.placeholder()
                        is WorkbenchOverlay.References -> t("Ir a uno de los {0} sitios donde se usa", overlay.places.size)
                        is WorkbenchOverlay.RenameSymbol -> t("Nombre nuevo de «{0}»", overlay.oldName)
                        is WorkbenchOverlay.CodeActions -> t("Elegir una corrección o un cambio")
                        is WorkbenchOverlay.ExtensionPicker -> overlay.pick.placeholder
                        else -> t("Buscar archivos por nombre (escribe > para comandos, @ para símbolos o : para ir a una línea)")
                    },
                    current = when (overlay) {
                        is WorkbenchOverlay.ThemePicker -> colorTheme
                        is WorkbenchOverlay.IconThemePicker -> iconTheme
                        is WorkbenchOverlay.DisplayLanguagePicker -> displayLanguage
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
                                hasPrograms = installedExtensions.any { it.hasProgram && it.isTrusted },
                                ofExtensions = remember(installedExtensions) { runtime.menu("commandPalette") },
                                runtime = runtime,
                                containers = containers,
                                isConnected = isConnected,
                            )
                            val english = remember(L10n.language) { englishTexts() }
                            commandItems(findCommands(commands, overlay.query, usedCommands, english)) { item ->
                                picking {
                                    item.customAction?.invoke() ?: item.command?.let(onExecuteCommand)
                                    // Después: hay acciones que parten del estado que había al pintar la lista.
                                    onCommandUsed(item.id)
                                }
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
                            (listOf("plaintext" to t("Texto sin formato")) + languages.map { it.id to it.name })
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
                            overlay.themes.mapNotNull { (name, isDark, isHighContrast) ->
                                QuickPickItem(
                                    key = name,
                                    label = name,
                                    matches = wordMatches(name, overlay.query) ?: return@mapNotNull null,
                                    group = when {
                                        isHighContrast -> t("temas de alto contraste")
                                        isDark -> t("temas oscuros")
                                        else -> t("temas claros")
                                    },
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
                        is WorkbenchOverlay.DisplayLanguagePicker -> displayLanguageItems(overlay, onSelectDisplayLanguage)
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
                        is WorkbenchOverlay.ExtensionPicker -> remember(overlay) { extensionItems(overlay, runtime::pick) }
                        is WorkbenchOverlay.SnippetFileName -> listOfNotNull(
                            overlay.name.trim().ifEmpty { null }?.let { name ->
                                QuickPickItem(
                                    key = "crear",
                                    label = t("Crear «{0}.code-snippets»", name.removeSuffix(".code-snippets")),
                                    onPick = { onCreateSnippetFile("", name, overlay.inWorkspace) },
                                )
                            },
                        )
                    },
                    emptyText = when {
                        overlay is WorkbenchOverlay.GoToSymbol && overlay.symbols.isEmpty() ->
                            t("Este archivo no tiene símbolos que mostrar")
                        overlay is WorkbenchOverlay.SnippetFileName -> t("Escribe un nombre y pulsa Intro")
                        overlay is WorkbenchOverlay.GitInput -> overlay.question.emptyText()
                        overlay is WorkbenchOverlay.RenameSymbol -> t("Escribe el nombre nuevo y pulsa Intro")
                        overlay is WorkbenchOverlay.ExtensionPicker && (!overlay.pick.isList || overlay.pick.isBusy) -> ""
                        overlay !is WorkbenchOverlay.QuickOpen -> t("No hay resultados coincidentes")
                        overlay.isLoading -> t("Leyendo los archivos del proyecto…")
                        overlay.error != null -> t("No se pudieron leer los archivos: {0}", overlay.error)
                        else -> t("No hay archivos coincidentes")
                    },
                    touch = touch,
                    startsSelected = overlay is WorkbenchOverlay.RenameSymbol,
                    extras = (overlay as? WorkbenchOverlay.ExtensionPicker)?.let { extensionExtras(it, runtime) } ?: NO_EXTRAS,
                    onInputChange = onQuickInputChange,
                )
            }

            is WorkbenchOverlay.ExtensionMessage -> ExtensionMessageModal(overlay, runtime, onDismiss)

            is WorkbenchOverlay.TrustExtension -> TrustExtensionModal(
                extension = overlay.extension,
                onTrust = { runtime.trust(overlay.extension, isTrusted = true) },
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.HoverCard -> HoverCardModal(
                markdown = overlay.markdown,
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.ContextMenu -> EditorContextMenuPopup(
                xPx = overlay.xPx,
                yPx = overlay.yPx,
                touch = touch,
                runtime = runtime,
                onExecuteCommand = onExecuteCommand,
                onDismiss = onDismiss,
            )

            is WorkbenchOverlay.KeyboardShortcuts -> KeyboardShortcutsModal(
                initialQuery = overlay.query,
                runtime = runtime,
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
                extensionsCount = installedExtensions.size,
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
    hasPrograms: Boolean,
    ofExtensions: List<CoreExtensionMenuItem>,
    runtime: ExtensionRuntime,
    containers: List<CoreViewContainer>,
    isConnected: Boolean,
): List<PaletteActionItem> {
    val builtin = listOf(
        PaletteActionItem(KeyCommand.NEW_UNTITLED_FILE, "new_file", t("Archivo: Nuevo archivo sin título"), "Ctrl+N"),
        PaletteActionItem(KeyCommand.QUICK_OPEN, "quick_open", t("Ir a archivo (Quick Open)"), "Ctrl+P"),
        PaletteActionItem(KeyCommand.GOTO_LINE, "goto_line", t("Ir a línea / columna"), "Ctrl+G"),
        PaletteActionItem(KeyCommand.GOTO_SYMBOL, "goto_symbol", t("Ir a símbolo en el editor"), "Ctrl+Shift+O"),
        PaletteActionItem(KeyCommand.JUMP_TO_BRACKET, "goto_bracket", t("Ir al paréntesis pareja"), "Ctrl+Shift+\\"),
        PaletteActionItem(KeyCommand.NAVIGATE_BACK, "nav_back", t("Navegación: Ir atrás"), "Alt+←"),
        PaletteActionItem(KeyCommand.NAVIGATE_FORWARD, "nav_fwd", t("Navegación: Ir adelante"), "Alt+→"),
        PaletteActionItem(KeyCommand.OPEN_FOLDER, "open_folder", t("Archivo: Abrir carpeta..."), "Ctrl+K Ctrl+O"),
        PaletteActionItem(KeyCommand.SAVE, "save", t("Archivo: Guardar"), "Ctrl+S"),
        PaletteActionItem(KeyCommand.SAVE_AS, "save_as", t("Archivo: Guardar como..."), "Ctrl+Shift+S"),
        PaletteActionItem(KeyCommand.SAVE_ALL, "save_all", t("Archivo: Guardar todo"), "Ctrl+K S"),
        PaletteActionItem(KeyCommand.REOPEN_CLOSED_TAB, "reopen_tab", t("Archivo: Reabrir pestaña cerrada"), "Ctrl+Shift+T"),
        PaletteActionItem(null, "auto_save", t("Archivo: Alternar Guardado automático"), "", onToggleAutoSave),
        PaletteActionItem(KeyCommand.TOGGLE_ZEN_MODE, "zen_mode", t("Ver: Alternar Modo Zen"), "Ctrl+K Z"),
        PaletteActionItem(null, "sticky_scroll", t("Ver: Alternar Sticky Scroll"), "", onToggleStickyScroll),
        PaletteActionItem(KeyCommand.FOLD, "fold", t("Plegar"), "Ctrl+Shift+["),
        PaletteActionItem(KeyCommand.UNFOLD, "unfold", t("Desplegar"), "Ctrl+Shift+]"),
        PaletteActionItem(KeyCommand.FOLD_ALL, "fold_all", t("Plegar todo"), "Ctrl+K Ctrl+0"),
        PaletteActionItem(KeyCommand.UNFOLD_ALL, "unfold_all", t("Desplegar todo"), "Ctrl+K Ctrl+J"),
        PaletteActionItem(KeyCommand.TOGGLE_WORD_WRAP, "word_wrap", t("Ver: Alternar ajuste de línea"), "Alt+Z"),
        PaletteActionItem(null, "minimap", t("Ver: Alternar Minimap"), "", onToggleMinimap),
        PaletteActionItem(KeyCommand.DEBUG_START_OR_CONTINUE, "dap_start", t("Depurar: Iniciar / Continuar (Debug)"), "F5"),
        PaletteActionItem(KeyCommand.TOGGLE_BREAKPOINT, "dap_bp", t("Depurar: Alternar Breakpoint en línea actual"), "F9"),
        PaletteActionItem(KeyCommand.DEBUG_STEP_OVER, "dap_over", t("Depurar: Paso por encima (Step Over)"), "F10"),
        PaletteActionItem(KeyCommand.DEBUG_STEP_INTO, "dap_in", t("Depurar: Entrar en llamada (Step Into)"), "F11"),
        PaletteActionItem(KeyCommand.DEBUG_STEP_OUT, "dap_out", t("Depurar: Salir de función (Step Out)"), "Shift+F11"),
        PaletteActionItem(KeyCommand.DEBUG_STOP, "dap_stop", t("Depurar: Detener sesión DAP"), "Shift+F5"),
        PaletteActionItem(null, "input_mode", t("Preferencias: Alternar Modo Desktop / Táctil / Auto"), "", onCycleInputMode),
        PaletteActionItem(KeyCommand.OPEN_KEYBINDINGS, "keybindings", t("Preferencias: Abrir métodos abreviados de teclado"), "Ctrl+K Ctrl+S"),
        PaletteActionItem(KeyCommand.CHANGE_INDENTATION, "indentation", t("Cambiar la sangría del archivo"), ""),
        PaletteActionItem(KeyCommand.CHANGE_LANGUAGE_MODE, "lang_mode", t("Cambiar modo de lenguaje"), "Ctrl+K M"),
        PaletteActionItem(KeyCommand.GLOBAL_SEARCH, "global_search", t("Buscar en todo el proyecto (Search in Files)"), "Ctrl+Shift+F"),
        PaletteActionItem(KeyCommand.TRIGGER_COMPLETION, "lsp_completion", t("Desencadenar sugerencia"), "Ctrl+Space"),
        PaletteActionItem(KeyCommand.GOTO_DEFINITION, "lsp_def", t("LSP: Ir a definición (Go to Definition)"), "F12"),
        PaletteActionItem(KeyCommand.FIND_REFERENCES, "lsp_refs", t("Ir a referencias"), "Shift+F12"),
        PaletteActionItem(KeyCommand.RENAME_SYMBOL, "lsp_rename", t("Cambiar el nombre del símbolo"), "F2"),
        PaletteActionItem(KeyCommand.QUICK_FIX, "lsp_fix", t("Corrección rápida"), "Ctrl+."),
        PaletteActionItem(KeyCommand.TRIGGER_PARAMETER_HINTS, "lsp_params", t("Mostrar los parámetros de la llamada"), "Ctrl+Shift+Space"),
        PaletteActionItem(KeyCommand.SHOW_HOVER, "lsp_hover", t("LSP: Mostrar documentación Hover"), "Ctrl+K Ctrl+I"),
        PaletteActionItem(KeyCommand.FORMAT_DOCUMENT, "lsp_fmt", t("LSP: Formatear documento"), "Alt+Shift+F"),
        PaletteActionItem(KeyCommand.NEXT_PROBLEM, "next_prob", t("Problemas: Siguiente error o advertencia"), "F8"),
        PaletteActionItem(KeyCommand.PREV_PROBLEM, "prev_prob", t("Problemas: Error o advertencia anterior"), "Shift+F8"),
        PaletteActionItem(null, "git_sync", t("Git: Sincronizar cambios"), "") { git.run(CoreGitAction.Sync) },
        PaletteActionItem(null, "git_push", t("Git: Subir cambios"), "") { git.run(CoreGitAction.Push) },
        PaletteActionItem(null, "git_pull", t("Git: Bajar cambios"), "") { git.run(CoreGitAction.Pull) },
        PaletteActionItem(null, "git_fetch", t("Git: Mirar si hay cambios en el servidor"), "") { git.run(CoreGitAction.Fetch) },
        PaletteActionItem(null, "git_publish", t("Git: Publicar rama"), "") { git.run(CoreGitAction.Publish) },
        PaletteActionItem(null, "git_switch", t("Git: Cambiar de rama..."), "", { git.pickBranch() }),
        PaletteActionItem(null, "git_branch", t("Git: Crear rama..."), "") { git.ask(GitQuestion.NEW_BRANCH) },
        PaletteActionItem(null, "git_merge", t("Git: Fusionar rama..."), "") { git.pickBranch(toMerge = true) },
        PaletteActionItem(null, "git_merge_abort", t("Git: Anular la fusión"), "") { git.run(CoreGitAction.AbortMerge) },
        PaletteActionItem(KeyCommand.ACCEPT_CURRENT_CHANGE, "conflict_current", t("Conflicto de fusión: Aceptar cambio actual"), ""),
        PaletteActionItem(KeyCommand.ACCEPT_INCOMING_CHANGE, "conflict_incoming", t("Conflicto de fusión: Aceptar cambio entrante"), ""),
        PaletteActionItem(KeyCommand.ACCEPT_BOTH_CHANGES, "conflict_both", t("Conflicto de fusión: Aceptar ambos cambios"), ""),
        PaletteActionItem(KeyCommand.ACCEPT_ALL_CURRENT, "conflict_all_current", t("Conflicto de fusión: Aceptar todos los actuales"), ""),
        PaletteActionItem(KeyCommand.ACCEPT_ALL_INCOMING, "conflict_all_incoming", t("Conflicto de fusión: Aceptar todos los entrantes"), ""),
        PaletteActionItem(KeyCommand.ACCEPT_ALL_BOTH, "conflict_all_both", t("Conflicto de fusión: Aceptar todos, de los dos lados"), ""),
        PaletteActionItem(KeyCommand.NEXT_CONFLICT, "conflict_next", t("Conflicto de fusión: Siguiente conflicto"), ""),
        PaletteActionItem(KeyCommand.PREV_CONFLICT, "conflict_prev", t("Conflicto de fusión: Conflicto anterior"), ""),
        PaletteActionItem(KeyCommand.COMPARE_CONFLICTS, "conflict_compare", t("Conflicto de fusión: Comparar cambios"), ""),
        PaletteActionItem(null, "git_clone", t("Git: Clonar repositorio..."), "") { git.ask(GitQuestion.CLONE_URL) },
        PaletteActionItem(null, "git_changes", t("Git: Abrir los cambios del archivo"), "") { git.openChanges(activePath) },
        PaletteActionItem(null, "git_stage_all", t("Git: Preparar todos los cambios"), "") { git.stageAll() },
        PaletteActionItem(null, "git_refresh", t("Git: Actualizar estado y marcas"), "", git::refresh),
        PaletteActionItem(KeyCommand.NEW_TERMINAL, "new_term", t("Terminal: Nueva terminal integrada"), "Ctrl+Shift+`"),
        PaletteActionItem(KeyCommand.SPLIT_EDITOR, "split", t("Ver: Dividir Editor (Split View)"), "Ctrl+\\"),
        PaletteActionItem(KeyCommand.MARKDOWN_PREVIEW, "md_preview", t("Markdown: Abrir vista previa"), "Ctrl+Shift+V"),
        PaletteActionItem(KeyCommand.MARKDOWN_PREVIEW_BESIDE, "md_beside", t("Markdown: Abrir vista previa en el lateral"), "Ctrl+K V"),
        PaletteActionItem(KeyCommand.TOGGLE_SIDEBAR, "sidebar", t("Ver: Alternar Barra Lateral"), "Ctrl+B"),
        PaletteActionItem(KeyCommand.TOGGLE_PANEL, "panel", t("Ver: Alternar Panel Inferior"), "Ctrl+J"),
        PaletteActionItem(KeyCommand.FIND, "find", t("Editar: Buscar en archivo"), "Ctrl+F"),
        PaletteActionItem(KeyCommand.FIND_NEXT, "find_next", t("Editar: Coincidencia siguiente"), "F3"),
        PaletteActionItem(KeyCommand.FIND_PREVIOUS, "find_previous", t("Editar: Coincidencia anterior"), "Shift+F3"),
        PaletteActionItem(KeyCommand.REPLACE, "replace", t("Editar: Reemplazar en archivo"), "Ctrl+H"),
        PaletteActionItem(KeyCommand.TOGGLE_COMMENT, "comment", t("Alternar comentario de línea"), "Ctrl+/"),
        PaletteActionItem(KeyCommand.TOGGLE_BLOCK_COMMENT, "block_comment", t("Alternar comentario de bloque"), "Shift+Alt+A"),
        PaletteActionItem(KeyCommand.TOGGLE_TERMUX, "termux", if (isConnected) t("Termux: Desconectar") else t("Termux: Conectar"), ""),
        PaletteActionItem(KeyCommand.DELETE_LINE, "del_line", t("Editar: Eliminar línea"), "Ctrl+Shift+K"),
        PaletteActionItem(KeyCommand.DUPLICATE_LINE_DOWN, "dup_down", t("Selección: Duplicar línea abajo"), "Shift+Alt+↓"),
        PaletteActionItem(KeyCommand.SELECT_NEXT_OCCURRENCE, "ctrl_d", t("Selección: Añadir siguiente ocurrencia"), "Ctrl+D"),
        PaletteActionItem(KeyCommand.SELECT_ALL_OCCURRENCES, "all_occ", t("Selección: Seleccionar todas las ocurrencias"), "Ctrl+Shift+L"),
        PaletteActionItem(KeyCommand.OPEN_THEME_PICKER, "themes", t("Preferencias: Tema de color"), "Ctrl+K Ctrl+T"),
        PaletteActionItem(KeyCommand.OPEN_ICON_THEME_PICKER, "icon_themes", t("Preferencias: Tema de icono de archivo"), ""),
        PaletteActionItem(KeyCommand.CONFIGURE_DISPLAY_LANGUAGE, "display_language", t("Preferencias: Configurar el idioma para mostrar"), ""),
        PaletteActionItem(KeyCommand.OPEN_SETTINGS, "settings", t("Preferencias: Abrir configuración (interfaz de usuario)"), "Ctrl+,"),
        PaletteActionItem(KeyCommand.OPEN_SETTINGS_JSON, "settings_json", t("Preferencias: Abrir configuración del usuario (JSON)"), ""),
        PaletteActionItem(KeyCommand.CONFIGURE_SNIPPETS, "snippets", t("Fragmentos de código: Configurar fragmentos de código"), ""),
        PaletteActionItem(null, "vsix", t("Extensiones: Instalar desde VSIX..."), "", onImportVsixRequested),
        PaletteActionItem(KeyCommand.ZOOM_IN, "zoom_in", t("Ver: Aumentar tamaño de fuente"), "Ctrl++"),
        PaletteActionItem(KeyCommand.ZOOM_OUT, "zoom_out", t("Ver: Reducir tamaño de fuente"), "Ctrl+-"),
        PaletteActionItem(KeyCommand.ZOOM_RESET, "zoom_reset", t("Ver: Restablecer tamaño de fuente"), "Ctrl+0"),
        PaletteActionItem(KeyCommand.OPEN_ABOUT, "about", t("Ayuda: Acerca de ValCode"), ""),
        PaletteActionItem(KeyCommand.OPEN_LICENSES, "licenses", t("Ayuda: Licencias de terceros"), ""),
    )
    val restart = PaletteActionItem(null, "ext_restart", t("Desarrollador: Reiniciar las extensiones"), "", runtime::restart).takeIf { hasPrograms }
    val theirs = ofExtensions.map { item -> PaletteActionItem(null, "ext:${item.call.command}", item.title, item.shortcut) { runtime.run(item.call) } }
    val places = containers.filter { it.title.isNotEmpty() }.map { place ->
        PaletteActionItem(null, "container:${place.id}", t("Ver: Mostrar {0}", place.title), "") { runtime.sideViews.showContainer(place.id) }
    }
    return builtin + listOfNotNull(restart) + places + theirs + wasmPlugins.flatMap { plugin ->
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

private fun displayLanguageItems(overlay: WorkbenchOverlay.DisplayLanguagePicker, onSelect: (String) -> Unit): List<QuickPickItem> {
    val languages = listOf(L10n.AUTO to t("El del sistema")) + overlay.languages.map { it.id to it.name }
    return languages.mapNotNull { (id, name) ->
        QuickPickItem(key = id, label = name, matches = wordMatches(name, overlay.query) ?: return@mapNotNull null, detail = "($id)", onPick = { onSelect(id) })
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
            line == null -> t("Línea actual: {0}, carácter: {1}. Escribe el número de línea al que quieres ir.", cursorLine, cursorCol)
            col == null -> t("Ir a la línea {0}.", line)
            else -> t("Ir a la línea {0} y al carácter {1}.", line, col)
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
                Text("LSP Hover", color = colors.textLinkFg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Text(t("Cerrar"), color = colors.tabInactiveFg, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onDismiss))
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
    touch: Boolean,
    runtime: ExtensionRuntime,
    onExecuteCommand: (KeyCommand) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val entries = remember {
        fun entry(label: String, shortcut: String, command: KeyCommand) = TopMenuEntry.Action(label, shortcut) { onExecuteCommand(command) }
        val own = mapOf(
            NAVIGATION to listOf(
                entry(t("Ir a definición"), "F12", KeyCommand.GOTO_DEFINITION),
                entry(t("Ir a referencias"), "Shift+F12", KeyCommand.FIND_REFERENCES),
                entry(t("Ir a símbolo"), "Ctrl+Shift+O", KeyCommand.GOTO_SYMBOL),
            ),
            "1_modification" to listOf(
                entry(t("Cambiar el nombre"), "F2", KeyCommand.RENAME_SYMBOL),
                entry(t("Corrección rápida"), "Ctrl+.", KeyCommand.QUICK_FIX),
                entry(t("Formatear documento"), "Alt+Shift+F", KeyCommand.FORMAT_DOCUMENT),
                entry(t("Comentar línea"), "Ctrl+/", KeyCommand.TOGGLE_COMMENT),
                entry(t("Eliminar línea"), "Ctrl+Shift+K", KeyCommand.DELETE_LINE),
            ),
            "9_cutcopypaste" to listOf(
                entry(t("Cortar"), "Ctrl+X", KeyCommand.CUT),
                entry(t("Copiar"), "Ctrl+C", KeyCommand.COPY),
                entry(t("Pegar"), "Ctrl+V", KeyCommand.PASTE),
                entry(t("Seleccionar todo"), "Ctrl+A", KeyCommand.SELECT_ALL),
            ),
            "z_commands" to listOf(entry(t("Paleta de comandos"), "Ctrl+Shift+P", KeyCommand.COMMAND_PALETTE)),
        )
        mergedMenu(own, runtime.menu("editor/context"), runtime::run)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                // Se coloca junto al dedo, pero siempre entero dentro de la ventana.
                .layout { measurable, constraints ->
                    val menu = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val margin = 8.dp.roundToPx()
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        val at = Offset(xPx, yPx) - (coordinates?.positionInWindow() ?: Offset.Zero)
                        menu.place(
                            at.x.roundToInt().coerceIn(margin, (constraints.maxWidth - menu.width - margin).coerceAtLeast(margin)),
                            at.y.roundToInt().coerceIn(margin, (constraints.maxHeight - menu.height - margin).coerceAtLeast(margin)),
                        )
                    }
                }
                .widthIn(min = 240.dp, max = 340.dp)
                .width(IntrinsicSize.Max)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panelBg)
                .border(1.dp, colors.widgetBorder, RoundedCornerShape(6.dp))
                .verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
        ) {
            MenuEntries(entries, touch, onDismiss = onDismiss)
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

private class ShortcutRow(val category: String, val label: String, val shortcut: String, val run: () -> Unit)

@Composable
private fun KeyboardShortcutsModal(
    initialQuery: String,
    runtime: ExtensionRuntime,
    onExecuteCommand: (KeyCommand) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    var query by remember { mutableStateOf(initialQuery) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val all = remember {
        val theirs = runtime.menu("commandPalette").filter { it.shortcut.isNotEmpty() }.map { item ->
            ShortcutRow(t("Extensión"), item.title, item.shortcut) {
                onDismiss()
                runtime.run(item.call)
            }
        }
        KeybindingCatalog.all.map { ShortcutRow(it.category, it.label, it.shortcut) { onExecuteCommand(it.command) } } + theirs
    }
    val filtered = remember(query) {
        val q = query.trim()
        all.filter { row -> listOf(row.label, row.category, row.shortcut).any { it.contains(q, ignoreCase = true) } }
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
                    text = t("ATAJOS DE TECLADO ({0})", filtered.size),
                    color = colors.sideBarTitleFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text("Esc", color = colors.tabInactiveFg, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
            OverlaySearchField(
                value = query,
                placeholder = t("Buscar atajo por acción, categoría o tecla (Ctrl+K Ctrl+R)..."),
                focusRequester = focusRequester,
                onValueChange = { query = it },
                onSubmit = { filtered.firstOrNull()?.run?.invoke() },
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                val keys = uniqueKeys(filtered) { "${it.category}:${it.label}" }
                items(filtered.size, key = { keys[it] }) { index ->
                    val item = filtered[index]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = item.run)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.category,
                            color = colors.textLinkFg,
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
                color = colors.textLinkFg,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = t("Editor de código abierto para Android. No está afiliado a Microsoft."),
                color = colors.sideBarFg,
                fontSize = 12.sp,
            )
            Text(
                text = buildString {
                    appendLine(t("Versión: {0} ({1})", version, engineInfo?.targetArch.orEmpty()))
                    appendLine("Android: ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine(t("Lenguajes: {0} · Temas: {1}", languagesCount, themesCount))
                    append(t("Extensiones: {0} · Plugins WASM: {1}", extensionsCount, wasmPluginsCount))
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
                    text = t("Licencias de terceros"),
                    color = colors.textLinkFg,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable(onClick = onShowLicenses).padding(vertical = 6.dp),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .buttonSurface(colors, RoundedCornerShape(4.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(t("Aceptar"), color = colors.buttonFg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
                text = if (isDir) t("¿Eliminar carpeta y su contenido?") else t("¿Eliminar archivo?"),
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
                    text = t("Cancelar"),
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
                    Text(t("Eliminar"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
                    t("¿Guardar los cambios de {0}?", names.first())
                } else {
                    t("¿Guardar los cambios de {0} archivos?", names.size)
                },
                color = colors.sideBarTitleFg,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (names.size == 1) {
                    t("Si no los guardas, se pierden.")
                } else {
                    names.take(6).joinToString("\n") + if (names.size > 6) t("\n…y {0} más", names.size - 6) else ""
                },
                color = colors.editorFg,
                fontSize = 12.sp,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DialogButton(t("Cancelar"), colors.tabInactiveFg, null, onDismiss)
                DialogButton(t("No guardar"), colors.errorFg, null, onDiscard)
                DialogButton(t("Guardar"), colors.buttonFg, colors.buttonBg, onSave, Modifier.focusRequester(saveFocus))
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
                text = t("{0} cambió fuera del editor", title),
                color = colors.sideBarTitleFg,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = t(
                    "Lo modificó otro programa y aquí tienes cambios sin guardar. ¿Qué versión se queda?\n" +
                        "Si eliges la del disco, con Deshacer recuperas la tuya.",
                ),
                color = colors.editorFg,
                fontSize = 12.sp,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DialogButton(t("Decidir después"), colors.tabInactiveFg, null, onDismiss)
                DialogButton(t("Comparar"), colors.textLinkFg, null, onCompare)
                DialogButton(t("La del disco"), colors.buttonFg, colors.buttonBg, onUseDisk)
                DialogButton(t("La mía"), colors.buttonFg, colors.buttonBg, onKeepMine)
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
            Text(t("Guardar como"), color = colors.sideBarTitleFg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = t("En {0}", parentDir),
                color = colors.tabInactiveFg,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            OverlaySearchField(
                value = name,
                placeholder = t("carpeta/archivo.py"),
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
                DialogButton(t("Cancelar"), colors.tabInactiveFg, null, onDismiss)
                DialogButton(t("Guardar"), colors.buttonFg, colors.buttonBg, { if (name.isNotBlank()) onConfirm(name) })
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
    val colors = ValCodeTheme.colors
    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(4.dp))
            .then(if (bg != null) Modifier.background(bg) else Modifier)
            .then(if (bg != null && colors.buttonBorder.alpha > 0f) Modifier.border(1.dp, colors.buttonBorder, RoundedCornerShape(4.dp)) else Modifier)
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
        item(t("Aplicar sangría con espacios"), t("cambiar vista")) { onPickSize(true) },
        item(t("Aplicar sangría con tabulaciones"), t("cambiar vista")) { onPickSize(false) },
        item(t("Detectar sangría del contenido"), t("cambiar vista")) { onChange(CoreEditorAction.DetectIndentation) },
        item(t("Convertir sangría en espacios"), t("convertir archivo")) { convert(toSpaces = true) },
        item(t("Convertir sangría en tabulaciones"), t("convertir archivo")) { convert(toSpaces = false) },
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
        item("nuevo-global", t("Nuevo archivo de fragmentos de código globales..."), "", t("nuevos fragmentos")) { onNewFile(false) },
        if (overlay.hasProject) {
            item("nuevo-proyecto", t("Nuevo archivo de fragmentos de código para este proyecto..."), "", t("nuevos fragmentos")) { onNewFile(true) }
        } else {
            null
        },
    )
    return existing.mapNotNull { row(it, t("fragmentos existentes")) } + new.filterNotNull() + missing.mapNotNull { row(it, t("nuevos fragmentos")) }
}
