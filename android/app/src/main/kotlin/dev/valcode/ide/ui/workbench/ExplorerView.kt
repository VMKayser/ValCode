package dev.valcode.ide.ui.workbench

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.extensions.NAVIGATION
import dev.valcode.ide.extensions.mergedMenu
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.ValCodeThemeTokens
import dev.valcode.ide.ui.icons.FileIcon
import dev.valcode.ide.ui.icons.LocalFileIcons
import kotlinx.coroutines.launch

/** Lo que el Explorador le pide al resto de la app. */
class ExplorerActions(
    val openFile: (path: String, focusEditor: Boolean) -> Unit,
    val toggleDir: (path: String) -> Unit,
    val collapseAll: () -> Unit,
    val refresh: () -> Unit,
    val create: (parentDir: String, name: String, isDir: Boolean) -> Unit,
    val rename: (path: String, newName: String) -> Unit,
    val askDelete: (path: String, name: String, isDir: Boolean) -> Unit,
    val openFolder: () -> Unit,
    val openSdcard: () -> Unit,
    val openTermuxHome: () -> Unit,
    /** Hace de una carpeta del árbol el proyecto abierto. */
    val openAsProject: (path: String) -> Unit,
    /** Lo que añaden las extensiones al menú de un archivo o carpeta. */
    val extensionMenu: (path: String, isFolder: Boolean) -> List<CoreExtensionMenuItem>,
    val runExtension: (CoreExtensionCall) -> Unit,
    /** Va a esa línea y columna del documento a la vista, desde 0. */
    val jumpTo: (line: Int, colUtf16: Int, focusEditor: Boolean) -> Unit,
)

/** Menú contextual abierto sobre una fila, o sobre el hueco de abajo si [node] es null. */
private data class TreeMenu(val node: FileTreeNode?, val at: Offset)

/** El explorador entero: los archivos y, debajo, el esquema del que está a la vista. */
@Composable
internal fun ExplorerPanes(core: ValCodeCoreClient, state: WorkbenchUiState, touch: Boolean, actions: ExplorerActions) {
    val colors = ValCodeTheme.colors
    var hasFiles by rememberSaveable { mutableStateOf(true) }
    var hasOutline by rememberSaveable { mutableStateOf(false) }
    var outlineShare by rememberSaveable { mutableFloatStateOf(0.4f) }
    var height by remember { mutableIntStateOf(1) }

    Column(Modifier.fillMaxSize().onSizeChanged { height = it.height.coerceAtLeast(1) }) {
        ExplorerView(
            state = state,
            touch = touch,
            actions = actions,
            isOpen = hasFiles,
            onOpen = { hasFiles = it },
            modifier = if (hasFiles) Modifier.weight(if (hasOutline) 1f - outlineShare else 1f) else Modifier,
        )
        val resize = rememberDraggableState { outlineShare = (outlineShare - it / height).coerceIn(0.15f, 0.85f) }
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (hasFiles && hasOutline) 7.dp else 1.dp)
                .draggable(resize, Orientation.Vertical, enabled = hasFiles && hasOutline),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.sideBarBorder))
        }
        OutlineView(
            core = core,
            state = state,
            touch = touch,
            isOpen = hasOutline,
            onToggle = { hasOutline = !hasOutline },
            onJump = actions.jumpTo,
            modifier = if (hasOutline) Modifier.weight(if (hasFiles) outlineShare else 1f) else Modifier,
        )
    }
}

@Composable
private fun ExplorerView(
    state: WorkbenchUiState,
    touch: Boolean,
    actions: ExplorerActions,
    isOpen: Boolean,
    onOpen: (Boolean) -> Unit,
    modifier: Modifier,
) {
    val colors = ValCodeTheme.colors
    val tree = state.fileTree
    val root = state.workspaceRoot
    val activePath = state.activeTab()?.path
    var selected by remember(root) { mutableStateOf(activePath) }
    var edit by remember(root) { mutableStateOf<TreeEdit?>(null) }
    var menu by remember { mutableStateOf<TreeMenu?>(null) }
    var hasFocus by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(activePath) { if (activePath != null) selected = activePath }

    fun startCreating(dir: String, isDir: Boolean) {
        onOpen(true)
        if (dir != root && dir !in state.expandedDirs) actions.toggleDir(dir)
        edit = TreeEdit.Create(dir, isDir)
    }

    fun select(node: FileTreeNode) {
        selected = node.entry.path
        scope.launch { list.revealRow(tree.indexOf(node)) }
    }

    /** Con el ratón el foco sigue en el árbol, como en VS Code: así las flechas recorren los archivos. */
    fun activate(node: FileTreeNode, focusEditor: Boolean) =
        if (node.entry.isDir) actions.toggleDir(node.entry.path) else actions.openFile(node.entry.path, focusEditor)

    fun handleKey(key: Key): Boolean {
        val at = tree.indexOfFirst { it.entry.path == selected }
        val node = tree.getOrNull(at)
        when (key) {
            Key.DirectionDown -> tree.getOrNull(at + 1)?.let(::select)
            Key.DirectionUp -> tree.getOrNull(if (at < 0) 0 else at - 1)?.let(::select)
            Key.MoveHome -> tree.firstOrNull()?.let(::select)
            Key.MoveEnd -> tree.lastOrNull()?.let(::select)
            Key.DirectionRight -> when {
                node?.entry?.isDir != true -> Unit
                !node.isExpanded -> actions.toggleDir(node.entry.path)
                else -> tree.getOrNull(at + 1)?.takeIf { it.depth > node.depth }?.let(::select)
            }
            Key.DirectionLeft -> when {
                node == null -> Unit
                node.isExpanded -> actions.toggleDir(node.entry.path)
                else -> tree.subList(0, at).lastOrNull { it.depth < node.depth }?.let(::select)
            }
            Key.Enter, Key.NumPadEnter -> node?.let { activate(it, focusEditor = true) }
            Key.F2 -> node?.let { edit = TreeEdit.Rename(it) }
            Key.Delete -> node?.entry?.let { actions.askDelete(it.path, it.name, it.isDir) }
            else -> return false
        }
        return true
    }

    fun menuFor(node: FileTreeNode?): List<TopMenuEntry> {
        val entry = node?.entry
        val dir = targetDir(tree, root, entry?.path)
        val path = entry?.path ?: root
        val navigation = listOfNotNull(
            TopMenuEntry.Action(t("Abrir")) { actions.openFile(path, true) }.takeIf { entry?.isDir == false },
            TopMenuEntry.Action(t("Nuevo archivo...")) { startCreating(dir, isDir = false) },
            TopMenuEntry.Action(t("Nueva carpeta...")) { startCreating(dir, isDir = true) },
            TopMenuEntry.Action(t("Abrir como proyecto")) { actions.openAsProject(path) }.takeIf { entry?.isDir == true },
        )
        val copyPath = listOfNotNull(
            TopMenuEntry.Action(t("Copiar ruta de acceso")) { clipboard.setText(AnnotatedString(path)) },
            TopMenuEntry.Action(t("Copiar ruta de acceso relativa")) {
                clipboard.setText(AnnotatedString(path.removePrefix("$root/")))
            }.takeIf { entry != null },
        )
        val change = if (entry == null) emptyList() else listOf(
            TopMenuEntry.Action(t("Cambiar nombre..."), "F2") { edit = TreeEdit.Rename(node) },
            TopMenuEntry.Action(t("Eliminar"), t("Supr")) { actions.askDelete(entry.path, entry.name, entry.isDir) },
        )
        val own = mapOf(NAVIGATION to navigation, "6_copypath" to copyPath, "7_modification" to change)
        return mergedMenu(own, actions.extensionMenu(path, entry?.isDir ?: true), actions.runExtension)
    }

    Column(modifier) {
        SideBarSectionHeader(
            title = root.substringAfterLast('/'),
            isOpen = isOpen,
            touch = touch,
            onToggle = { onOpen(!isOpen) },
        ) {
            val buttonSize = if (touch) 34.dp else 22.dp
            IconAction(Codicons.NEW_FILE, t("Nuevo archivo..."), buttonSize) {
                startCreating(targetDir(tree, root, selected), isDir = false)
            }
            IconAction(Codicons.NEW_FOLDER, t("Nueva carpeta..."), buttonSize) {
                startCreating(targetDir(tree, root, selected), isDir = true)
            }
            IconAction(Codicons.REFRESH, t("Actualizar explorador"), buttonSize, onClick = actions.refresh)
            IconAction(Codicons.COLLAPSE_ALL, t("Contraer carpetas en el explorador"), buttonSize, onClick = actions.collapseAll)
        }
        if (!isOpen) return@Column

        val rows = remember(tree, root, edit) { explorerRows(tree, root, edit) }
        val git = remember(state.gitStatus) { GitDecorations(state.gitStatus) }
        LaunchedEffect(edit) { list.revealRow(rows.indexOfFirst { it is ExplorerRow.Editor }) }
        Box(
            Modifier
                .fillMaxSize()
                .onFocusChanged { hasFocus = it.hasFocus }
                .focusRequester(focus)
                .onKeyEvent { it.type == KeyEventType.KeyDown && edit == null && handleKey(it.key) }
                .focusable()
                .onContextMenu { menu = TreeMenu(null, it) },
        ) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                items(
                    rows,
                    key = { row ->
                        when (row) {
                            is ExplorerRow.Node -> row.node.entry.path
                            is ExplorerRow.Editor -> "editor"
                        }
                    },
                ) { row ->
                    when (row) {
                        is ExplorerRow.Editor -> TreeNameField(
                            edit = row.edit,
                            depth = row.depth,
                            touch = touch,
                            problemOf = { nameProblem(tree, root, row.edit, it) },
                            onFinish = { name ->
                                edit = null
                                focus.requestFocus()
                                when (val it = row.edit) {
                                    is TreeEdit.Create -> if (name != null) actions.create(it.parentDir, name, it.isDir)
                                    is TreeEdit.Rename -> it.node.entry.let { entry ->
                                        if (name != null && name != entry.name) actions.rename(entry.path, name)
                                    }
                                }
                            },
                        )
                        is ExplorerRow.Node -> {
                            val node = row.node
                            val path = node.entry.path
                            Box {
                                TreeRow(
                                    node = node,
                                    touch = touch,
                                    isSelected = path == selected,
                                    treeHasFocus = hasFocus,
                                    mark = if (node.entry.isDir) git.ofDir(path) else git.ofFile(path),
                                    onClick = {
                                        selected = path
                                        focus.requestFocus()
                                        activate(node, focusEditor = touch)
                                    },
                                    onMenu = { menu = TreeMenu(node, it) },
                                )
                                menu?.takeIf { it.node?.entry?.path == path }?.let {
                                    PointerMenu(it.at, remember(it) { menuFor(node) }, touch) { menu = null }
                                }
                            }
                        }
                    }
                }
            }
            menu?.takeIf { it.node == null }?.let { PointerMenu(it.at, remember(it) { menuFor(null) }, touch) { menu = null } }
            if (rows.isEmpty()) {
                Text(
                    t("Esta carpeta está vacía."),
                    color = colors.tabInactiveFg,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** «⋯» de la cabecera: lo que en VS Code abre otra carpeta. */
@Composable
internal fun ExplorerMoreButton(touch: Boolean, actions: ExplorerActions) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconAction(Codicons.ELLIPSIS, t("Más acciones del explorador"), if (touch) 34.dp else 22.dp) { isOpen = true }
        if (isOpen) {
            val entries = listOf(
                TopMenuEntry.Action(t("Abrir carpeta..."), onClick = actions.openFolder),
                TopMenuEntry.Action(t("Abrir todo /sdcard"), onClick = actions.openSdcard),
                TopMenuEntry.Action(t("Abrir Termux \$HOME"), onClick = actions.openTermuxHome),
            )
            PointerMenu(Offset.Zero, entries, touch) { isOpen = false }
        }
    }
}

@Composable
internal fun SideBarSectionHeader(
    title: String,
    isOpen: Boolean,
    touch: Boolean,
    onToggle: () -> Unit,
    /** Se ve también con la sección plegada. */
    badge: @Composable () -> Unit = {},
    buttons: @Composable () -> Unit,
) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (touch) 34.dp else 22.dp)
            .clickable(onClick = onToggle)
            .padding(start = 2.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
            CodiconGlyph(if (isOpen) Codicons.CHEVRON_DOWN else Codicons.CHEVRON_RIGHT, colors.sideBarFg, size = 16.sp)
        }
        Text(
            text = title.uppercase(),
            color = colors.sideBarTitleFg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (isOpen) buttons()
        badge()
    }
}

/** Medidas de las filas de VS Code; con el dedo son más altas y se separan más. */
internal class TreeMetrics(touch: Boolean) {
    val rowHeight: Dp = if (touch) 34.dp else 22.dp
    val indent: Dp = if (touch) 12.dp else 8.dp
    val arrow: Dp = 16.dp
    val gap: Dp = 6.dp

    fun start(depth: Int): Dp = 6.dp + indent * depth
}

/** Una raya por carpeta abierta, bajo el centro de su flecha. */
internal fun Modifier.indentGuides(depth: Int, metrics: TreeMetrics, color: Color): Modifier = drawBehind {
    repeat(depth) { level ->
        val x = (metrics.start(level) + metrics.arrow / 2).toPx()
        drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TreeRow(
    node: FileTreeNode,
    touch: Boolean,
    isSelected: Boolean,
    treeHasFocus: Boolean,
    mark: GitMark?,
    onClick: () -> Unit,
    onMenu: (Offset) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val metrics = remember(touch) { TreeMetrics(touch) }
    val entry = node.entry
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    var pressedAt by remember { mutableStateOf(Offset.Zero) }
    val background = when {
        isSelected && treeHasFocus -> colors.listActiveSelectionBg
        isSelected -> colors.listInactiveSelectionBg
        isHovered -> colors.listHoverBg
        else -> Color.Transparent
    }
    val nameColor = when {
        isSelected && treeHasFocus -> colors.listActiveSelectionFg
        mark != null -> mark.color(colors)
        else -> colors.sideBarFg
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(metrics.rowHeight)
            .background(background)
            .indentGuides(node.depth, metrics, colors.treeIndentGuideFg)
            .onContextMenu(onMenu)
            .onPointerDown { pressedAt = it }
            .combinedClickable(
                interactionSource = interactions,
                indication = null,
                onLongClickLabel = t("Más acciones"),
                onLongClick = { onMenu(pressedAt) },
                onClick = onClick,
            )
            .padding(start = metrics.start(node.depth), end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TreeRowIcons(entry.name, entry.isDir, node.isExpanded, entry.languageId, nameColor, metrics)
        Text(
            text = entry.name,
            color = nameColor,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (mark != null && mark != GitMark.IGNORED) {
            Text(
                text = if (entry.isDir) "●" else mark.letter,
                color = nameColor,
                fontSize = if (entry.isDir) 8.sp else 11.sp,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

/** Flecha e icono. Si el tema no dibuja carpetas, el icono del archivo ocupa el sitio de la flecha. */
@Composable
private fun TreeRowIcons(
    name: String,
    isDir: Boolean,
    isExpanded: Boolean,
    languageId: String,
    arrowColor: Color,
    metrics: TreeMetrics,
) {
    val hasFolderIcons = LocalFileIcons.current.hasFolders
    if (isDir || hasFolderIcons) {
        Box(Modifier.width(metrics.arrow), contentAlignment = Alignment.Center) {
            if (isDir) {
                CodiconGlyph(
                    if (isExpanded) Codicons.CHEVRON_DOWN else Codicons.CHEVRON_RIGHT,
                    arrowColor,
                    size = 16.sp,
                )
            }
        }
        Spacer(Modifier.width(if (hasFolderIcons) 2.dp else metrics.gap))
    }
    if (!isDir || hasFolderIcons) {
        FileIcon(name, isDir = isDir, isExpanded = isExpanded, languageId = languageId)
        Spacer(Modifier.width(metrics.gap))
    }
}

internal fun GitMark.color(colors: ValCodeThemeTokens): Color = when (this) {
    GitMark.CONFLICT -> colors.errorFg
    GitMark.DELETED -> colors.gitDeletedFg
    GitMark.MODIFIED -> colors.gitModifiedFg
    GitMark.ADDED -> colors.gitAddedFg
    GitMark.RENAMED, GitMark.UNTRACKED -> colors.gitUntrackedFg
    GitMark.IGNORED -> colors.gitIgnoredFg
}

/** Cuadro donde se escribe el nombre, en la propia fila. `Enter` o salir lo acepta; `Esc` lo deja. */
@Composable
private fun TreeNameField(
    edit: TreeEdit,
    depth: Int,
    touch: Boolean,
    problemOf: (String) -> String?,
    onFinish: (name: String?) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val metrics = remember(touch) { TreeMetrics(touch) }
    val original = (edit as? TreeEdit.Rename)?.node?.entry
    val isDir = original?.isDir ?: (edit as TreeEdit.Create).isDir
    var field by remember(edit) {
        val name = original?.name.orEmpty()
        // Como VS Code, deja la extensión fuera de lo elegido: casi nunca es lo que se cambia.
        val stem = if (isDir) name.length else name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        mutableStateOf(TextFieldValue(name, TextRange(0, stem)))
    }
    val problem = problemOf(field.text)
    val focus = remember { FocusRequester() }
    var hadFocus by remember(edit) { mutableStateOf(false) }
    var isDone by remember(edit) { mutableStateOf(false) }

    fun finish(name: String?) {
        if (isDone) return
        isDone = true
        onFinish(name)
    }
    LaunchedEffect(edit) { focus.requestFocus() }
    BackHandler { finish(null) }

    Column(
        Modifier
            .fillMaxWidth()
            .indentGuides(depth, metrics, colors.treeIndentGuideFg)
            .padding(start = metrics.start(depth), end = 6.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(metrics.rowHeight), verticalAlignment = Alignment.CenterVertically) {
            TreeRowIcons(field.text, isDir, isExpanded = false, languageId = "", colors.sideBarFg, metrics)
            Box(
                Modifier
                    .weight(1f)
                    .height(metrics.rowHeight - 2.dp)
                    .background(colors.inputBg)
                    .border(1.dp, if (problem == null) colors.focusBorder else colors.errorFg)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = field,
                    onValueChange = { field = it },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
                    cursorBrush = SolidColor(colors.editorCursorFg),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { if (problem == null) finish(field.text.trim().ifEmpty { null }) },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = if (isDir) t("Nombre de la carpeta") else t("Nombre del archivo") }
                        .focusRequester(focus)
                        .onPreviewKeyEvent {
                            val isEscape = it.key == Key.Escape && it.type == KeyEventType.KeyDown
                            if (isEscape) finish(null)
                            isEscape
                        }
                        .onFocusChanged {
                            if (hadFocus && !it.isFocused) finish(field.text.trim().ifEmpty { null }.takeIf { problem == null })
                            hadFocus = it.isFocused
                        },
                )
            }
        }
        if (problem != null) {
            Text(
                text = problem,
                color = colors.inputFg,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.inputBg)
                    .border(1.dp, colors.errorFg)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

/** Deja la fila a la vista sin mover la lista si ya lo estaba. */
internal suspend fun LazyListState.revealRow(index: Int) {
    if (index < 0) return
    val visible = layoutInfo.visibleItemsInfo
    val isWhole = visible.any {
        it.index == index && it.offset >= 0 && it.offset + it.size <= layoutInfo.viewportEndOffset
    }
    if (!isWhole) animateScrollToItem((index - visible.size / 2).coerceAtLeast(0))
}
