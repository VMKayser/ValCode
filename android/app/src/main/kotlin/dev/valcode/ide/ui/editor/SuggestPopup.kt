package dev.valcode.ide.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreSuggestion
import dev.valcode.ide.bridge.CoreSuggestionDetails
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.ValCodeThemeTokens
import dev.valcode.ide.ui.markdown.MarkdownBlock

private val LIST_WIDTH = 430.dp
private val DETAILS_WIDTH = 330.dp
private val MIN_DETAILS_WIDTH = 220.dp
private val MAX_NOTE_WIDTH = 200.dp
private const val MAX_ROWS = 12
private const val MAX_TOUCH_ROWS = 6

/** La lista de sugerencias junto a la palabra que se escribe, sobre el editor. */
@Composable
fun SuggestPopup(controller: SuggestController, fontSizeSp: Int, touch: Boolean) {
    val items = controller.items ?: return
    val anchor = controller.anchor ?: return
    if (items.isEmpty() && !controller.saysWhyEmpty) return

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val (wordX, lineTop, lineHeight) = with(density) { Triple(anchor.x.toDp(), anchor.top.toDp(), anchor.lineHeight.toDp()) }
        val rowHeight = lineHeight.coerceAtLeast(if (touch) 36.dp else 20.dp)
        val rows = items.size.coerceIn(1, if (touch) MAX_TOUCH_ROWS else MAX_ROWS)

        // Debajo de la línea si cabe, o si hay más sitio que encima.
        val below = maxHeight - lineTop - lineHeight
        val isBelow = below >= rowHeight * rows + 2.dp || below >= lineTop
        val room = (if (isBelow) below else lineTop).coerceAtLeast(rowHeight + 2.dp)
        val listHeight = min(rowHeight * rows, room - 2.dp)
        val shownRows = (listHeight / rowHeight).toInt().coerceAtLeast(1)
        SideEffect { controller.pageSize = shownRows }

        val width = min(if (items.isEmpty()) 220.dp else LIST_WIDTH, maxWidth - 8.dp)
        // El nombre queda justo debajo de lo escrito: el icono y el margen van a su izquierda.
        val left = (wordX - 27.dp).coerceAtMost(maxWidth - width - 4.dp).coerceAtLeast(4.dp)
        val vertical = if (isBelow) Modifier.align(Alignment.TopStart).offset(y = lineTop + lineHeight) else Modifier.align(Alignment.BottomStart).offset(y = lineTop - maxHeight)

        val details = controller.details
        val rightRoom = maxWidth - left - width - 8.dp
        val leftRoom = left - 8.dp
        val side = if (rightRoom >= MIN_DETAILS_WIDTH || leftRoom < MIN_DETAILS_WIDTH) rightRoom else leftRoom
        val isBeside = side >= MIN_DETAILS_WIDTH
        val detailsWidth = min(DETAILS_WIDTH, side)
        val isOnLeft = isBeside && rightRoom < MIN_DETAILS_WIDTH
        val start = if (details != null && isOnLeft) left - detailsWidth - 4.dp else left

        Row(vertical.offset(x = start), Arrangement.spacedBy(4.dp), if (isBelow) Alignment.Top else Alignment.Bottom) {
            val panel = @Composable { modifier: Modifier -> if (details != null) DetailsPanel(details, modifier) }
            if (isOnLeft) panel(Modifier.width(detailsWidth).heightIn(max = min(room, 320.dp)))
            Column {
                val stackedRoom = room - listHeight - 6.dp
                val isStacked = !isBeside && stackedRoom >= rowHeight * 2
                if (isStacked && !isBelow) panel(Modifier.width(width).heightIn(max = stackedRoom).padding(bottom = 4.dp))
                Panel(Modifier.width(width)) {
                    if (items.isEmpty()) {
                        Text(
                            text = if (controller.isAsking) "Cargando…" else "No hay sugerencias.",
                            color = ValCodeTheme.colors.sideBarFg,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    } else {
                        SuggestList(controller, items, fontSizeSp, rowHeight, listHeight)
                    }
                }
                if (isStacked && isBelow) panel(Modifier.width(width).heightIn(max = stackedRoom).padding(top = 4.dp))
            }
            if (isBeside && !isOnLeft) panel(Modifier.width(detailsWidth).heightIn(max = min(room, 320.dp)))
        }
    }
}

@Composable
private fun Panel(modifier: Modifier, content: @Composable () -> Unit) {
    val colors = ValCodeTheme.colors
    val shape = RoundedCornerShape(3.dp)
    // Los toques que caen aquí no son para el editor, que está debajo.
    Box(modifier.shadow(6.dp, shape).clip(shape).background(colors.quickInputBg).border(1.dp, colors.widgetBorder, shape).pointerInput(Unit) { detectTapGestures { } }) {
        content()
    }
}

@Composable
private fun SuggestList(controller: SuggestController, items: List<CoreSuggestion>, fontSizeSp: Int, rowHeight: Dp, height: Dp) {
    val list = rememberLazyListState()
    val selected = controller.selected
    LaunchedEffect(selected, items, height) {
        val view = list.layoutInfo
        val rows = view.visibleItemsInfo
        val first = rows.firstOrNull { it.offset >= view.viewportStartOffset }?.index
        val last = rows.lastOrNull { it.offset + it.size <= view.viewportEndOffset }?.index
        when {
            first == null || last == null || selected < first -> list.scrollToItem(selected)
            selected > last -> list.scrollToItem((selected - (last - first)).coerceAtLeast(0))
        }
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().height(height)) {
        itemsIndexed(items) { index, item ->
            SuggestRow(
                item = item,
                isSelected = index == selected,
                showsDetails = controller.showsDetails,
                fontSizeSp = fontSizeSp,
                height = rowHeight,
                onAccept = { controller.accept(index) },
                onToggleDetails = controller::toggleDetails,
            )
        }
    }
}

@Composable
private fun SuggestRow(
    item: CoreSuggestion,
    isSelected: Boolean,
    showsDetails: Boolean,
    fontSizeSp: Int,
    height: Dp,
    onAccept: () -> Unit,
    onToggleDetails: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val hover = remember { MutableInteractionSource() }
    val isHovered by hover.collectIsHoveredAsState()
    val accept by rememberUpdatedState(onAccept)
    val fg = if (isSelected) colors.listActiveSelectionFg else colors.editorFg
    val font = fontSizeSp.sp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .background(
                when {
                    isSelected -> colors.listActiveSelectionBg
                    isHovered -> colors.listHoverBg
                    else -> Color.Transparent
                },
            )
            .hoverable(hover)
            // No `clickable`: con ratón se llevaría el foco, y lo siguiente que se teclee es del editor.
            .pointerInput(Unit) { detectTapGestures { accept() } }
            .semantics {
                selected = isSelected
                onClick { accept(); true }
            }
            .padding(start = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val (glyph, tint) = suggestionIcon(item.icon, colors)
        CodiconGlyph(glyph, tint, size = 15.sp)
        Text(
            text = labelWithMatches(item, colors.listHighlightFg, fg.copy(alpha = 0.7f)),
            color = fg,
            fontFamily = JetBrainsMonoFamily,
            fontSize = font,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 6.dp).weight(1f),
        )
        val note = item.note.ifEmpty { if (isSelected && !showsDetails) item.detail else "" }
        if (note.isNotEmpty()) {
            Text(
                text = note,
                color = fg.copy(alpha = 0.7f),
                fontFamily = JetBrainsMonoFamily,
                fontSize = font * 0.85f,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp).widthIn(max = MAX_NOTE_WIDTH),
            )
        }
        if (isSelected && item.hasDetails) {
            val toggle by rememberUpdatedState(onToggleDetails)
            val label = if (showsDetails) "Ocultar detalles" else "Mostrar detalles"
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .width(height.coerceAtLeast(24.dp))
                    .height(height)
                    .pointerInput(Unit) { detectTapGestures { toggle() } }
                    .semantics {
                        contentDescription = label
                        onClick { toggle(); true }
                    },
            ) {
                CodiconGlyph(if (showsDetails) Codicons.CHEVRON_DOWN else Codicons.CHEVRON_RIGHT, fg, size = 14.sp)
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

@Composable
private fun DetailsPanel(details: CoreSuggestionDetails, modifier: Modifier) {
    Panel(modifier) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp)) {
            if (details.detail.isNotEmpty()) {
                Text(details.detail, color = ValCodeTheme.colors.editorFg, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, lineHeight = 17.sp)
            }
            details.documentation.forEach { MarkdownBlock(it) { null } }
        }
    }
}

private fun labelWithMatches(item: CoreSuggestion, highlight: Color, dim: Color): AnnotatedString {
    val matched = SpanStyle(color = highlight, fontWeight = FontWeight.Bold)
    val styles = item.matches.mapTo(ArrayList()) { AnnotatedString.Range(matched, it, it + 1) }
    if (item.isDeprecated) styles += AnnotatedString.Range(SpanStyle(textDecoration = TextDecoration.LineThrough), 0, item.label.length)
    val text = item.label + item.signature
    if (item.signature.isNotEmpty()) styles += AnnotatedString.Range(SpanStyle(color = dim), item.label.length, text.length)
    return AnnotatedString(text, styles)
}

/** Los dibujos y colores que VS Code da a cada clase de símbolo. */
private fun suggestionIcon(icon: String, colors: ValCodeThemeTokens): Pair<String, Color> = when (icon) {
    "symbol-method", "symbol-function", "symbol-constructor" -> Codicons.SYMBOL_METHOD to colors.symbolFunctionFg
    "symbol-field" -> Codicons.SYMBOL_FIELD to colors.symbolTypeFg
    "symbol-variable" -> Codicons.SYMBOL_VARIABLE to colors.symbolTypeFg
    "symbol-class" -> Codicons.SYMBOL_CLASS to colors.symbolClassFg
    "symbol-interface" -> Codicons.SYMBOL_INTERFACE to colors.symbolTypeFg
    "symbol-module" -> Codicons.SYMBOL_NAMESPACE to colors.sideBarFg
    "symbol-property" -> Codicons.SYMBOL_PROPERTY to colors.sideBarFg
    "symbol-unit" -> Codicons.SYMBOL_RULER to colors.sideBarFg
    "symbol-value" -> Codicons.SYMBOL_ENUM to colors.sideBarFg
    "symbol-enum" -> Codicons.SYMBOL_ENUM to colors.symbolClassFg
    "symbol-keyword" -> Codicons.SYMBOL_KEYWORD to colors.sideBarFg
    "symbol-snippet" -> Codicons.SYMBOL_SNIPPET to colors.sideBarFg
    "symbol-color" -> Codicons.SYMBOL_COLOR to colors.sideBarFg
    "symbol-file" -> Codicons.SYMBOL_FILE to colors.sideBarFg
    "symbol-reference" -> Codicons.GO_TO_FILE to colors.sideBarFg
    "symbol-folder" -> Codicons.FOLDER to colors.sideBarFg
    "symbol-enum-member" -> Codicons.SYMBOL_ENUM_MEMBER to colors.symbolTypeFg
    "symbol-constant" -> Codicons.SYMBOL_CONSTANT to colors.sideBarFg
    "symbol-structure" -> Codicons.SYMBOL_STRUCTURE to colors.sideBarFg
    "symbol-event" -> Codicons.SYMBOL_EVENT to colors.symbolClassFg
    "symbol-operator" -> Codicons.SYMBOL_OPERATOR to colors.sideBarFg
    "symbol-type-parameter" -> Codicons.SYMBOL_PARAMETER to colors.sideBarFg
    else -> Codicons.SYMBOL_STRING to colors.sideBarFg
}
