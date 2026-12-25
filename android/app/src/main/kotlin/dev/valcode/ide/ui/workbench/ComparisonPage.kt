package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreComparedRow
import dev.valcode.ide.bridge.CoreComparedText
import dev.valcode.ide.bridge.CoreComparison
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.buttonSurface
import java.util.concurrent.Executor
import kotlinx.coroutines.launch

/** Desde qué ancho caben las dos versiones una al lado de la otra. */
private val SPLIT_WIDTH = 640.dp

/** Filas que se dejan por encima del cambio al que se salta. */
private const val ROWS_ABOVE = 3

class ComparisonActions(
    /** Abre el archivo en esa línea, desde 0. */
    val openAt: (path: String, line: Int) -> Unit,
    /** Se queda con lo que hay en el editor o con lo del disco. */
    val settle: (docId: Long, keepMine: Boolean) -> Unit,
)

@Composable
internal fun ComparisonPage(
    page: EditorPage.Comparison,
    state: WorkbenchUiState,
    core: ValCodeCoreClient,
    worker: Executor,
    touch: Boolean,
    actions: ComparisonActions,
) {
    val colors = ValCodeTheme.colors
    val context = LocalContext.current
    val rows = remember(page) { ComparisonRows(core, worker, ContextCompat.getMainExecutor(context)) }
    DisposableEffect(rows) { onDispose { rows.close() } }
    LaunchedEffect(rows, state.gitRevision) { rows.load(page.root, page.source) }

    var prefersSplit by rememberSaveable { mutableStateOf(true) }
    val list = rememberLazyListState()
    val comparison = rows.comparison
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.editorBg)) {
        val canSplit = maxWidth >= SPLIT_WIDTH
        val inline = !(canSplit && prefersSplit)
        Column(Modifier.fillMaxSize()) {
            if (comparison != null) {
                val changes = if (inline) comparison.inlineChanges else comparison.splitChanges
                // Lo primero que se ve es el primer cambio, y una sola vez: al volver a comparar no se mueve.
                var isPlaced by rememberSaveable(inline) { mutableStateOf(false) }
                LaunchedEffect(comparison.id, inline) {
                    val first = changes.firstOrNull()
                    if (!isPlaced && first != null) list.scrollToItem((first - ROWS_ABOVE).coerceAtLeast(0))
                    isPlaced = true
                }
                LaunchedEffect(comparison.id, inline, state.theme.name) {
                    snapshotFlow { list.firstVisibleItemIndex..(list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) }
                        .collect { rows.show(it.first..maxOf(it.first, it.last), inline, state.theme.name) }
                }
                Header(page, comparison, changes, list, touch, actions) {
                    if (canSplit) {
                        val label = if (inline) t("Ver lado a lado") else t("Ver en una columna")
                        IconAction(if (inline) Codicons.SPLIT_HORIZONTAL else Codicons.DIFF, label, if (touch) 38.dp else 26.dp) {
                            prefersSplit = inline
                        }
                    }
                }
                if (page.source is CoreCompareSource.Disk) ChooseVersion(page.source.docId, touch, actions)
                if (changes.isEmpty()) Message(t("No hay diferencias: las dos versiones son iguales."))
                val style = remember(state.settings.fontSize, colors) {
                    val size = state.settings.fontSize.sp
                    TextStyle(color = colors.editorFg, fontSize = size, lineHeight = size * 1.5f, fontFamily = JetBrainsMonoFamily)
                }
                val digits = maxOf(comparison.splitRows, 100).toString().length
                val numbers = (state.settings.fontSize * 0.62f * digits + 10f).dp
                LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                    items(if (inline) comparison.inlineRows else comparison.splitRows) { index ->
                        val row = rows.row(index, inline)
                        val onNumber = { line: Int -> openFrom(page.source, state, line, actions) }
                        when {
                            row == null -> Text(" ", style = style)
                            inline -> InlineRow(row, style, numbers, state.settings.tabSize, onNumber)
                            else -> SplitRow(row, style, numbers, state.settings.tabSize, onNumber)
                        }
                    }
                }
            } else {
                Message(rows.error?.let { t("No se pudo comparar: {0}", it) } ?: t("Comparando…"))
            }
        }
    }
}

private fun openFrom(source: CoreCompareSource, state: WorkbenchUiState, line: Int, actions: ComparisonActions) {
    val path = when (source) {
        is CoreCompareSource.Staged -> source.change.fullPath
        is CoreCompareSource.Unstaged -> source.change.fullPath
        is CoreCompareSource.Disk -> state.allTabs().find { it.docId == source.docId }?.path
        // Sus líneas no son las del archivo, que tiene los dos lados.
        is CoreCompareSource.Conflicts -> null
    }
    if (path != null) actions.openAt(path, line)
}

@Composable
private fun Message(text: String) {
    Text(text, color = ValCodeTheme.colors.tabInactiveFg, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
}

@Composable
private fun Header(
    page: EditorPage.Comparison,
    comparison: CoreComparison,
    changes: List<Int>,
    list: LazyListState,
    touch: Boolean,
    actions: ComparisonActions,
    viewButton: @Composable () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val scope = rememberCoroutineScope()
    val buttonSize = if (touch) 38.dp else 26.dp
    fun jump(forward: Boolean) {
        val target = nextChange(changes, list.firstVisibleItemIndex + ROWS_ABOVE, forward) ?: return
        scope.launch { list.scrollToItem((target - ROWS_ABOVE).coerceAtLeast(0)) }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (touch) 42.dp else 30.dp).padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${comparison.leftTitle}  →  ${comparison.rightTitle}",
            color = colors.breadcrumbFg,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text("+${comparison.added}", color = colors.gitAddedFg, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
        Text("−${comparison.removed}", color = colors.gitDeletedFg, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 6.dp))
        if (changes.isNotEmpty()) {
            IconAction(Codicons.ARROW_UP, t("Cambio anterior"), buttonSize) { jump(forward = false) }
            IconAction(Codicons.ARROW_DOWN, t("Cambio siguiente"), buttonSize) { jump(forward = true) }
        }
        viewButton()
        val change = (page.source as? CoreCompareSource.Unstaged)?.change ?: (page.source as? CoreCompareSource.Staged)?.change
        if (change != null && gitMarkOf(change.statusCode) != GitMark.DELETED) {
            IconAction(Codicons.GO_TO_FILE, t("Abrir archivo"), buttonSize) { actions.openAt(change.fullPath, 0) }
        }
    }
}

/** El archivo cambió por fuera y aquí hay cambios sin guardar: se elige viendo las dos versiones. */
@Composable
private fun ChooseVersion(docId: Long, touch: Boolean, actions: ComparisonActions) {
    val colors = ValCodeTheme.colors
    @Composable
    fun RowScope.choice(label: String, keepMine: Boolean) = Box(
        Modifier
            .weight(1f)
            .heightIn(min = if (touch) 40.dp else 28.dp)
            .clip(RoundedCornerShape(4.dp))
            .buttonSurface(colors, RoundedCornerShape(4.dp))
            .clickable(role = Role.Button) { actions.settle(docId, keepMine) }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = colors.buttonFg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choice(t("Quedarme con la del disco"), keepMine = false)
        choice(t("Quedarme con la mía"), keepMine = true)
    }
}

@Composable
private fun SplitRow(row: CoreComparedRow, style: TextStyle, numbers: Dp, tabSize: Int, onNumber: (Int) -> Unit) {
    val colors = ValCodeTheme.colors
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        // De la versión vieja no hay línea a la que ir.
        Side(row.left, row.leftLine, row.isChanged, isOld = true, style, numbers, tabSize, onNumber = null)
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.tabsBorder))
        Side(row.right, row.rightLine, row.isChanged, isOld = false, style, numbers, tabSize, onNumber)
    }
}

@Composable
private fun RowScope.Side(
    text: CoreComparedText?,
    line: Int?,
    isChanged: Boolean,
    isOld: Boolean,
    style: TextStyle,
    numbers: Dp,
    tabSize: Int,
    onNumber: ((Int) -> Unit)?,
) {
    val colors = ValCodeTheme.colors
    if (text == null) {
        Box(Modifier.weight(1f).fillMaxHeight().hatched(colors.diffDiagonalFill))
        return
    }
    val background = if (isChanged) lineColor(isOld) else Color.Transparent
    Row(Modifier.weight(1f).fillMaxHeight().background(background)) {
        LineNumber(line, style, numbers, onNumber)
        Sign(isChanged, isOld, style)
        LineText(text, isOld, style, tabSize)
    }
}

@Composable
private fun InlineRow(row: CoreComparedRow, style: TextStyle, numbers: Dp, tabSize: Int, onNumber: (Int) -> Unit) {
    val isOld = row.right == null
    val text = row.right ?: row.left ?: return
    Row(Modifier.fillMaxWidth().background(if (row.isChanged) lineColor(isOld) else Color.Transparent)) {
        LineNumber(row.leftLine, style, numbers, onClick = null)
        LineNumber(row.rightLine, style, numbers, onNumber)
        Sign(row.isChanged, isOld, style)
        LineText(text, isOld, style, tabSize)
    }
}

@Composable
private fun lineColor(isOld: Boolean): Color =
    if (isOld) ValCodeTheme.colors.diffRemovedLineBg else ValCodeTheme.colors.diffInsertedLineBg

@Composable
private fun LineNumber(line: Int?, style: TextStyle, width: Dp, onClick: ((Int) -> Unit)?) {
    Text(
        text = line?.let { "${it + 1}" }.orEmpty(),
        style = style,
        color = ValCodeTheme.colors.editorLineNumberFg,
        textAlign = TextAlign.End,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .width(width)
            .then(if (line != null && onClick != null) Modifier.clickable(onClickLabel = t("Abrir en esta línea")) { onClick(line) } else Modifier)
            .padding(end = 6.dp),
    )
}

@Composable
private fun Sign(isChanged: Boolean, isOld: Boolean, style: TextStyle) {
    val sign = if (!isChanged) " " else if (isOld) "−" else "+"
    Text(sign, style = style, color = ValCodeTheme.colors.editorLineNumberActiveFg, modifier = Modifier.padding(end = 6.dp))
}

@Composable
private fun RowScope.LineText(text: CoreComparedText, isOld: Boolean, style: TextStyle, tabSize: Int) {
    val colors = ValCodeTheme.colors
    val changedBg = if (isOld) colors.diffRemovedTextBg else colors.diffInsertedTextBg
    val shown = remember(text, tabSize, changedBg) { text.styled(tabSize, changedBg) }
    Text(shown, style = style, modifier = Modifier.weight(1f).padding(end = 6.dp))
}

/** Rayas en diagonal donde el otro lado tiene líneas y este no. */
private fun Modifier.hatched(color: Color): Modifier = clipToBounds().drawBehind {
    val step = 8.dp.toPx()
    var x = -size.height
    while (x < size.width) {
        drawLine(color, Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = 1.dp.toPx())
        x += step
    }
}
