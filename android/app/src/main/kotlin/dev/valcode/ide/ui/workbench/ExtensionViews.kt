package dev.valcode.ide.ui.workbench

import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreExtensionIcon
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.bridge.CoreExtensionView
import dev.valcode.ide.bridge.CoreRowIcon
import dev.valcode.ide.bridge.CoreViewContainer
import dev.valcode.ide.bridge.CoreViewRow
import dev.valcode.ide.bridge.CoreWelcomeLine
import dev.valcode.ide.extensions.ExtensionRuntime
import dev.valcode.ide.extensions.ViewContents
import dev.valcode.ide.extensions.mergedMenu
import dev.valcode.ide.extensions.titleButtons
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.IconText
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.selectionOutline
import dev.valcode.ide.ui.icons.FileIcon
import dev.valcode.ide.ui.icons.LocalFileIcons
import dev.valcode.ide.ui.icons.SvgIconCache
import dev.valcode.ide.ui.overlays.CheckMark
import dev.valcode.ide.ui.uniqueKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Las vistas que las extensiones ponen en [container], cada una en su sección. */
internal fun extensionPanes(container: String, state: WorkbenchUiState, touch: Boolean, runtime: ExtensionRuntime, webviews: WebviewViews): List<SidePane> {
    val place = state.running.containers.find { it.id == container } ?: return emptyList()
    return place.views.map { view ->
        val isOpen = state.isViewOpen(place, view)
        SidePane(view.id, isOpen) { modifier ->
            Column(modifier) {
                SideBarSectionHeader(
                    title = view.name,
                    description = view.description,
                    isOpen = isOpen,
                    touch = touch,
                    onToggle = { runtime.sideViews.foldSection(view.id, !isOpen) },
                ) { if (state.agentStatus.connected) ViewButtons(view, state.running.views[view.id], touch, runtime) }
                if (isOpen) ExtensionView(view, state, touch, runtime, webviews)
            }
        }
    }
}

/** El sitio que añadió una extensión. Con una sola vista, su cabecera es la de la barra. */
@Composable
internal fun ContributedSideBar(state: WorkbenchUiState, touch: Boolean, runtime: ExtensionRuntime, webviews: WebviewViews) {
    val place = state.contributedContainer() ?: return
    val only = place.views.singleOrNull()
    if (only != null) ExtensionView(only, state, touch, runtime, webviews) else SidePanes(extensionPanes(place.id, state, touch, runtime, webviews))
}

@Composable
internal fun ContributedHeaderButtons(state: WorkbenchUiState, touch: Boolean, runtime: ExtensionRuntime) {
    val only = state.contributedContainer()?.views?.singleOrNull()?.takeIf { state.agentStatus.connected } ?: return
    Row(verticalAlignment = Alignment.CenterVertically) { ViewButtons(only, state.running.views[only.id], touch, runtime) }
}

internal fun WorkbenchUiState.contributedContainer(): CoreViewContainer? = running.containers.find { it.id == activeContainer }

/** Lo que pone arriba del todo: el sitio y, si solo tiene una vista que se llama de otra manera, también ella. */
internal fun WorkbenchUiState.contributedTitle(): String {
    val place = contributedContainer() ?: return ""
    val only = place.views.singleOrNull()?.name?.takeIf { it.isNotEmpty() && !it.equals(place.title, ignoreCase = true) }
    return listOfNotNull(place.title, only).joinToString(": ").uppercase()
}

@Composable
private fun ViewButtons(view: CoreExtensionView, contents: ViewContents?, touch: Boolean, runtime: ExtensionRuntime) {
    val size = if (touch) 34.dp else 22.dp
    val (buttons, more) = titleButtons(contents?.title.orEmpty(), limit = 4)
    buttons.forEach { ExtensionTitleButton(it, size, runtime::run) }
    if (view.collapses) IconAction(Codicons.COLLAPSE_ALL, t("Contraer todo"), size) { runtime.sideViews.foldAll(view.id) }
    if (more.isNotEmpty()) MenuButton(Codicons.ELLIPSIS, t("Más acciones..."), size, touch) { mergedMenu(emptyMap(), more, runtime::run) }
}

@Composable
private fun ExtensionView(view: CoreExtensionView, state: WorkbenchUiState, touch: Boolean, runtime: ExtensionRuntime, webviews: WebviewViews) {
    val contents = state.running.views[view.id] ?: ViewContents()
    if (!state.agentStatus.connected) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ViewText(AnnotatedString(t("Las extensiones se ejecutan en Termux, y no está conectado.")))
            PanelButton(glyph = null, t("Conectar Termux"), touch, onClick = runtime::connectTermux)
        }
        return
    }
    if (view.page != null) {
        val revealed = state.running.revealed?.takeIf { it.view == view.id }
        LaunchedEffect(revealed) {
            if (revealed?.takesFocus == true) webviews.focus(view.page)
            revealed?.let(runtime.sideViews::wasRevealed)
        }
        return WebviewPage(view.page, state, webviews, touch, ValCodeTheme.colors.sideBarBg)
    }
    Column(Modifier.fillMaxSize()) {
        if (view.message.isNotEmpty()) {
            Box(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { ViewText(IconText.parse(view.message).styled()) }
        }
        if (contents.rows.isEmpty()) ViewWelcome(contents.welcome, touch, runtime) else ViewTree(view, contents, state, touch, runtime)
    }
}

@Composable
private fun ViewText(text: AnnotatedString) = Text(text, color = ValCodeTheme.colors.sideBarFg, fontSize = 13.sp, lineHeight = 18.sp)

@Composable
private fun ViewWelcome(lines: List<CoreWelcomeLine>, touch: Boolean, runtime: ExtensionRuntime) {
    val colors = ValCodeTheme.colors
    fun follow(part: CoreWelcomeLine.Part) {
        if (part.call != null) runtime.run(part.call) else part.link?.let(runtime::openLink)
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        for (line in lines) {
            val first = line.parts.first()
            if (line.isButton) {
                val label = IconText.parse(first.text)
                PanelButton(label.icons.firstOrNull()?.let(label.text::substring), label.plain, touch, line.isEnabled) { follow(first) }
                continue
            }
            val style = TextLinkStyles(SpanStyle(color = colors.textLinkFg))
            ViewText(
                buildAnnotatedString {
                    for (part in line.parts) {
                        val text = IconText.parse(part.text).styled()
                        if (part.link == null && part.call == null) append(text) else withLink(LinkAnnotation.Clickable(part.text, style) { follow(part) }) { append(text) }
                    }
                },
            )
        }
    }
}

/** Menú abierto sobre una fila. */
private class RowMenu(val handle: String, val at: Offset, val items: List<CoreExtensionMenuItem>)

@Composable
private fun ViewTree(view: CoreExtensionView, contents: ViewContents, state: WorkbenchUiState, touch: Boolean, runtime: ExtensionRuntime) {
    val views = runtime.sideViews
    val rows = contents.rows
    val selected = state.running.selectedRows[view.id]
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<RowMenu?>(null) }
    val git = remember(state.gitStatus) { GitDecorations(state.gitStatus) }
    val hasFolderIcons = LocalFileIcons.current.hasFolders
    val spacing = remember(rows, hasFolderIcons) { RowSpacing(rows, hasFolderIcons) }
    val keys = remember(rows) { uniqueKeys(rows) { it.handle } }

    val revealed = state.running.revealed?.takeIf { it.view == view.id }
    LaunchedEffect(revealed, rows) {
        if (revealed == null) return@LaunchedEffect
        val at = rows.indexOfFirst { it.handle == revealed.handle }
        // Sus filas pueden llegar un momento después.
        if (at < 0 && revealed.handle != null) return@LaunchedEffect
        list.revealRow(at)
        if (revealed.takesFocus) focus.requestFocus()
        views.wasRevealed(revealed)
    }

    fun select(row: CoreViewRow) {
        views.select(view.id, row.handle)
        scope.launch { list.revealRow(rows.indexOf(row)) }
    }

    fun activate(row: CoreViewRow) {
        if (row.runs) runtime.run(views.callOf(view.id, row.handle)) else if (row.isOpen != null) views.fold(view.id, row.handle, !row.isOpen)
    }

    fun handleKey(key: Key): Boolean {
        val at = rows.indexOfFirst { it.handle == selected }
        val row = rows.getOrNull(at)
        when (key) {
            Key.DirectionDown -> rows.getOrNull(at + 1)?.let(::select)
            Key.DirectionUp -> rows.getOrNull(if (at < 0) 0 else at - 1)?.let(::select)
            Key.MoveHome -> rows.firstOrNull()?.let(::select)
            Key.MoveEnd -> rows.lastOrNull()?.let(::select)
            Key.DirectionRight -> when (row?.isOpen) {
                false -> views.fold(view.id, row.handle, isOpen = true)
                true -> rows.getOrNull(at + 1)?.takeIf { it.depth > row.depth }?.let(::select)
                null -> Unit
            }
            Key.DirectionLeft -> when {
                row == null -> Unit
                row.isOpen == true -> views.fold(view.id, row.handle, isOpen = false)
                else -> rows.subList(0, at).lastOrNull { it.depth < row.depth }?.let(::select)
            }
            Key.Enter, Key.NumPadEnter -> row?.let(::activate)
            Key.Spacebar -> when {
                row?.isChecked != null -> views.check(view.id, row.handle, !row.isChecked)
                row?.isOpen != null -> views.fold(view.id, row.handle, !row.isOpen)
            }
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
        itemsIndexed(rows, key = { index, _ -> keys[index] }) { _, row ->
            Box {
                ViewRow(
                    row = row,
                    buttons = contents.inline[row.context].orEmpty(),
                    touch = touch,
                    hasIcon = spacing.hasIcon(row),
                    keepsArrowSpace = spacing.keepsArrowSpace(row),
                    isSelected = row.handle == selected,
                    treeHasFocus = hasFocus,
                    mark = row.path?.let { if (row.isOpen != null) git.ofDir(it) else git.ofFile(it) },
                    loadImage = views::image,
                    onToggle = { views.fold(view.id, row.handle, row.isOpen != true) },
                    onCheck = { views.check(view.id, row.handle, it) },
                    onClick = {
                        views.select(view.id, row.handle)
                        focus.requestFocus()
                        activate(row)
                    },
                    onButton = { item ->
                        views.select(view.id, row.handle)
                        views.button(view.id, row.handle, item)?.let { runtime.run(it.call) }
                    },
                    onMenu = { at ->
                        views.select(view.id, row.handle)
                        menu = RowMenu(row.handle, at, views.menu(view.id, row.handle)).takeIf { it.items.isNotEmpty() }
                    },
                )
                menu?.takeIf { it.handle == row.handle }?.let { open ->
                    PointerMenu(open.at, remember(open) { mergedMenu(emptyMap(), open.items, runtime::run) }, touch) { menu = null }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ViewRow(
    row: CoreViewRow,
    buttons: List<CoreExtensionMenuItem>,
    touch: Boolean,
    hasIcon: Boolean,
    /** Sin flecha, deja su hueco para quedar a la altura de las que sí la llevan. */
    keepsArrowSpace: Boolean,
    isSelected: Boolean,
    treeHasFocus: Boolean,
    mark: GitMark?,
    loadImage: (String) -> ByteArray?,
    onToggle: () -> Unit,
    onCheck: (Boolean) -> Unit,
    onClick: () -> Unit,
    onButton: (CoreExtensionMenuItem) -> Unit,
    onMenu: (Offset) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val metrics = remember(touch) { TreeMetrics(touch) }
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
            .selectionOutline(isSelected, colors)
            .indentGuides(row.depth, metrics, colors.treeIndentGuideFg)
            .onContextMenu(onMenu)
            .onPointerDown { pressedAt = it }
            .combinedClickable(
                interactionSource = interactions,
                indication = null,
                onLongClickLabel = t("Más acciones"),
                onLongClick = { onMenu(pressedAt) },
                onClick = onClick,
            )
            .then(if (row.spoken.isEmpty()) Modifier else Modifier.semantics { contentDescription = row.spoken })
            .padding(start = metrics.start(row.depth), end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (row.isOpen != null) {
            Box(
                Modifier
                    .width(metrics.arrow)
                    .height(metrics.rowHeight)
                    .clickable(onClickLabel = if (row.isOpen) t("Contraer") else t("Expandir"), onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) {
                CodiconGlyph(if (row.isOpen) Codicons.CHEVRON_DOWN else Codicons.CHEVRON_RIGHT, nameColor, size = 16.sp)
            }
        } else if (keepsArrowSpace) {
            Spacer(Modifier.width(metrics.arrow))
        }
        if (row.isOpen != null || keepsArrowSpace) Spacer(Modifier.width(if (hasIcon) 2.dp else metrics.gap))
        if (row.isChecked != null) {
            Box(Modifier.height(metrics.rowHeight).clickable { onCheck(!row.isChecked) }.padding(end = metrics.gap), contentAlignment = Alignment.Center) {
                CheckMark(row.isChecked)
            }
        }
        if (row.icon != null && hasIcon) {
            RowIcon(row.icon, isOpen = row.isOpen == true, nameColor, loadImage)
            Spacer(Modifier.width(metrics.gap))
        }
        Text(
            text = remember(row, colors) { nameAndDescription(row, colors.listHighlightFg, colors.tabInactiveFg) },
            color = nameColor,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (isHovered || isSelected) buttons.forEach { ExtensionTitleButton(it, if (touch) 32.dp else 20.dp) { _ -> onButton(it) } }
    }
}

/**
 * Dónde empieza cada fila, como en VS Code: el icono de una que no se despliega ocupa el sitio de la flecha
 * si a su lado no hay ninguna que se despliegue y lleve también icono.
 */
internal class RowSpacing(rows: List<CoreViewRow>, private val hasFolderIcons: Boolean) {
    private val hasArrows = rows.any { it.isOpen != null }
    private val besideIcons = HashSet<String>()

    init {
        val parents = ArrayList<String>()
        val families = HashMap<String, MutableList<CoreViewRow>>()
        for (row in rows) {
            while (parents.size > row.depth) parents.removeAt(parents.lastIndex)
            families.getOrPut(parents.lastOrNull().orEmpty()) { ArrayList() } += row
            parents += row.handle
        }
        families.values.filter { family -> family.any { it.isOpen != null && hasIcon(it) } }.forEach { family -> family.mapTo(besideIcons) { it.handle } }
    }

    /** Algunos temas de iconos no traen ninguno para las carpetas. */
    fun hasIcon(row: CoreViewRow): Boolean = row.icon != null && (hasFolderIcons || (row.icon as? CoreRowIcon.OfFile)?.isFolder != true)

    fun keepsArrowSpace(row: CoreViewRow): Boolean =
        row.isOpen == null && hasArrows && (row.handle in besideIcons || row.isChecked != null || !hasIcon(row))
}

private fun nameAndDescription(row: CoreViewRow, highlight: Color, dim: Color): AnnotatedString = buildAnnotatedString {
    append(row.label)
    for (range in row.highlights.filter { it.last < row.label.length }) {
        addStyle(SpanStyle(color = highlight, fontWeight = FontWeight.Bold), range.first, range.last + 1)
    }
    if (row.description.isNotEmpty()) withStyle(SpanStyle(color = dim, fontSize = 12.sp)) {
        append("  ")
        append(row.description)
    }
}

@Composable
private fun RowIcon(icon: CoreRowIcon, isOpen: Boolean, tint: Color, loadImage: (String) -> ByteArray?) {
    when (icon) {
        is CoreRowIcon.Named -> ExtensionIcon(CoreExtensionIcon.Named(icon.name), otherwise = "", tint = icon.color?.let(::Color) ?: tint)
        is CoreRowIcon.OfFile -> FileIcon(icon.name, isDir = icon.isFolder, isExpanded = isOpen)
        is CoreRowIcon.Files -> Box(Modifier.size(16.dp)) {
            rememberTermuxImage(if (ValCodeTheme.colors.isDark) icon.dark else icon.light, loadImage)?.let {
                Image(it, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Los iconos que solo están en Termux, por su ruta. Muchas filas llevan el mismo. */
private val termuxImages = LruCache<String, ImageBitmap>(200)

@Composable
private fun rememberTermuxImage(path: String, load: (String) -> ByteArray?): ImageBitmap? {
    val image by produceState(termuxImages.get(path), path) {
        value = termuxImages.get(path) ?: withContext(Dispatchers.IO) { load(path)?.let(SvgIconCache::decodeOrNull) }?.also { termuxImages.put(path, it) }
    }
    return image
}
