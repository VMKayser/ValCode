package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreOutlineItem
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.selectionOutline
import dev.valcode.ide.ui.icons.SymbolIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lo que se espera desde la última letra: pedir el esquema recorre el archivo. */
private const val OUTLINE_DELAY_MS = 350L

/** El esquema del documento a la vista, al día con lo que se escribe. Null mientras se busca. */
@Composable
private fun rememberOutline(core: ValCodeCoreClient, tab: OpenTab?, hasServer: Boolean): List<CoreOutlineItem>? {
    var shown by remember { mutableStateOf<Pair<Long, List<CoreOutlineItem>>?>(null) }
    LaunchedEffect(tab?.docId, tab?.version, tab?.languageId, hasServer) {
        val id = tab?.docId ?: return@LaunchedEffect
        if (shown?.first == id) delay(OUTLINE_DELAY_MS)
        val known = withContext(Dispatchers.Default) { core.documentOutline(id) }
        shown = id to known.items
        if (known.needsServer) withContext(Dispatchers.IO) { core.outlineFromServer(id) }?.let { shown = id to it }
    }
    return shown?.takeIf { it.first == tab?.docId }?.second
}

/**
 * «Esquema», bajo el árbol de archivos: las funciones, clases y demás del documento a la vista.
 *
 * @param onJump va a esa línea y columna, desde 0; con `true` deja el foco en el editor.
 */
@Composable
internal fun OutlineView(
    core: ValCodeCoreClient,
    state: WorkbenchUiState,
    touch: Boolean,
    isOpen: Boolean,
    onToggle: () -> Unit,
    onJump: (line: Int, colUtf16: Int, focusEditor: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tab = state.activeTab()
    var order by rememberSaveable { mutableStateOf(OutlineOrder.POSITION) }
    var followsCursor by rememberSaveable { mutableStateOf(true) }
    var hasMenu by remember { mutableStateOf(false) }
    // Plegado y elegido son de cada archivo mientras siga abierto.
    val collapsedOf = remember { HashMap<Long, Set<String>>() }
    var collapsed by remember(tab?.docId) { mutableStateOf(collapsedOf[tab?.docId].orEmpty()) }
    var selected by remember(tab?.docId) { mutableStateOf<String?>(null) }

    fun collapse(keys: Set<String>) {
        collapsed = keys
        tab?.let { collapsedOf[it.docId] = keys }
    }

    val items = if (isOpen) rememberOutline(core, tab, state.lspServers.any { it.running }) else null
    val roots = remember(items) { outlineTree(items.orEmpty()) }

    Column(modifier) {
        SideBarSectionHeader(t("Esquema"), isOpen, touch, onToggle) {
            val buttonSize = if (touch) 34.dp else 22.dp
            IconAction(Codicons.COLLAPSE_ALL, t("Contraer todo"), buttonSize) { collapse(outlineParents(roots)) }
            Box {
                IconAction(Codicons.ELLIPSIS, t("Más acciones del esquema"), buttonSize) { hasMenu = true }
                if (hasMenu) {
                    val entries = buildList {
                        add(TopMenuEntry.Action(t("Seguir al cursor"), checked = followsCursor) { followsCursor = !followsCursor })
                        add(TopMenuEntry.Divider)
                        OutlineOrder.entries.forEach { add(TopMenuEntry.Action(it.label, checked = it == order) { order = it }) }
                    }
                    PointerMenu(Offset.Zero, entries, touch) { hasMenu = false }
                }
            }
        }
        if (!isOpen) return@Column
        when {
            tab == null -> OutlineMessage(t("El editor activo no puede proporcionar información de esquema."))
            items == null -> Unit
            items.isEmpty() -> OutlineMessage(t("No se encontraron símbolos en el documento «{0}».", tab.title))
            else -> OutlineTree(
                roots = roots,
                rows = remember(roots, collapsed, order) { outlineRows(roots, collapsed, order) },
                collapsed = collapsed,
                selected = selected,
                cursorLine = (state.cursorLine - 1).takeIf { followsCursor },
                touch = touch,
                onCollapse = ::collapse,
                onSelect = { selected = it },
                onJump = onJump,
            )
        }
    }
}

@Composable
private fun OutlineMessage(text: String) {
    Text(
        text = text,
        color = ValCodeTheme.colors.tabInactiveFg,
        fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

@Composable
private fun OutlineTree(
    roots: List<OutlineNode>,
    rows: List<OutlineNode>,
    collapsed: Set<String>,
    selected: String?,
    /** Desde 0, o null si no hay que seguirlo. */
    cursorLine: Int?,
    touch: Boolean,
    onCollapse: (Set<String>) -> Unit,
    onSelect: (String) -> Unit,
    onJump: (line: Int, colUtf16: Int, focusEditor: Boolean) -> Unit,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(roots, cursorLine) {
        val node = cursorLine?.let { outlineNodeAt(roots, it) } ?: return@LaunchedEffect
        // Lo plegado sigue plegado: se marca lo que se vea de ello.
        val visible = (node.ancestors() + node).let { path -> path.firstOrNull { it.key in collapsed } ?: node }
        onSelect(visible.key)
        list.revealRow(rows.indexOfFirst { it.key == visible.key })
    }

    fun select(node: OutlineNode) {
        onSelect(node.key)
        scope.launch { list.revealRow(rows.indexOf(node)) }
        onJump(node.item.line, node.item.colUtf16, false)
    }

    fun toggle(node: OutlineNode) = onCollapse(if (node.key in collapsed) collapsed - node.key else collapsed + node.key)

    fun handleKey(key: Key): Boolean {
        val at = rows.indexOfFirst { it.key == selected }
        val node = rows.getOrNull(at)
        when (key) {
            Key.DirectionDown -> rows.getOrNull(at + 1)?.let(::select)
            Key.DirectionUp -> rows.getOrNull(if (at < 0) 0 else at - 1)?.let(::select)
            Key.MoveHome -> rows.firstOrNull()?.let(::select)
            Key.MoveEnd -> rows.lastOrNull()?.let(::select)
            Key.DirectionRight -> if (node != null && node.children.isNotEmpty()) {
                if (node.key in collapsed) toggle(node) else rows.getOrNull(at + 1)?.let(::select)
            }
            Key.DirectionLeft -> if (node != null) {
                if (node.children.isNotEmpty() && node.key !in collapsed) toggle(node) else node.parent?.let(::select)
            }
            Key.Enter, Key.NumPadEnter -> node?.let { onJump(it.item.line, it.item.colUtf16, true) }
            else -> return false
        }
        return true
    }

    LazyColumn(
        state = list,
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { hasFocus = it.hasFocus }
            .focusRequester(focus)
            .onKeyEvent { it.type == KeyEventType.KeyDown && handleKey(it.key) }
            .focusable(),
    ) {
        items(rows, key = { it.key }) { node ->
            OutlineRow(
                node = node,
                touch = touch,
                isExpanded = node.key !in collapsed,
                isSelected = node.key == selected,
                treeHasFocus = hasFocus,
                onToggle = { toggle(node) },
                onClick = {
                    onSelect(node.key)
                    if (!touch) focus.requestFocus()
                    onJump(node.item.line, node.item.colUtf16, touch)
                },
            )
        }
    }
}

@Composable
private fun OutlineRow(
    node: OutlineNode,
    touch: Boolean,
    isExpanded: Boolean,
    isSelected: Boolean,
    treeHasFocus: Boolean,
    onToggle: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val metrics = remember(touch) { TreeMetrics(touch) }
    val interactions = remember { MutableInteractionSource() }
    val isHovered by interactions.collectIsHoveredAsState()
    val item = node.item
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(metrics.rowHeight)
            .background(
                when {
                    isSelected && treeHasFocus -> colors.listActiveSelectionBg
                    isSelected -> colors.listInactiveSelectionBg
                    isHovered -> colors.listHoverBg
                    else -> Color.Transparent
                },
            )
            .selectionOutline(isSelected, colors)
            .indentGuides(item.depth, metrics, colors.treeIndentGuideFg)
            .clickable(interactions, indication = null, onClick = onClick)
            .padding(start = metrics.start(item.depth), end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val nameColor = if (isSelected && treeHasFocus) colors.listActiveSelectionFg else colors.sideBarFg
        if (node.children.isEmpty()) {
            Spacer(Modifier.width(metrics.arrow))
        } else {
            Box(
                Modifier
                    .width(metrics.arrow)
                    .height(metrics.rowHeight)
                    .clickable(onClickLabel = if (isExpanded) t("Contraer") else t("Expandir"), onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) {
                CodiconGlyph(if (isExpanded) Codicons.CHEVRON_DOWN else Codicons.CHEVRON_RIGHT, nameColor, size = 16.sp)
            }
        }
        Spacer(Modifier.width(2.dp))
        SymbolIcon(item.icon)
        Spacer(Modifier.width(metrics.gap))
        Text(
            text = remember(item, colors) { nameAndDetail(item, colors.tabInactiveFg) },
            color = nameColor,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun nameAndDetail(item: CoreOutlineItem, dim: Color): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(textDecoration = if (item.isDeprecated) TextDecoration.LineThrough else null)) { append(item.name) }
    if (item.detail.isNotEmpty()) withStyle(SpanStyle(color = dim, fontSize = 12.sp)) { append("  ${item.detail}") }
}
