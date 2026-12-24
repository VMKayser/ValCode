package dev.valcode.ide.ui.overlays

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.uniqueKeys
import java.text.Normalizer

/** Una fila de [QuickPick]. */
class QuickPickItem(
    val key: String,
    val label: String,
    /** Letras de [label] que casan con lo escrito. */
    val matches: List<IntRange> = emptyList(),
    /** Va detrás del nombre, más apagado. */
    val detail: String = "",
    val shortcut: String = "",
    val icon: (@Composable () -> Unit)? = null,
    /** Lo lleva escrito la primera fila de cada grupo. */
    val group: String = "",
    val onPick: () -> Unit,
)

/**
 * El cuadro que VS Code despliega arriba para archivos, comandos, símbolos y demás: se escribe, se
 * recorre con las flechas y `Enter` elige la fila marcada.
 */
@Composable
internal fun QuickPick(
    input: String,
    placeholder: String,
    items: List<QuickPickItem>,
    emptyText: String,
    touch: Boolean,
    /** Clave de la fila marcada al abrir. */
    current: String? = null,
    /** Lo escrito al abrir sale seleccionado, para cambiarlo entero. */
    startsSelected: Boolean = false,
    /** Recibe la clave de la fila marcada, al abrir y cada vez que cambia. */
    onHighlight: ((String) -> Unit)? = null,
    onInputChange: (String) -> Unit,
) {
    val colors = ValCodeTheme.colors
    var field by remember { mutableStateOf(TextFieldValue(input, TextRange(if (startsSelected) 0 else input.length, input.length))) }
    // Cambió desde fuera: un atajo abrió otro cuadro sin cerrar este.
    if (field.text != input) field = TextFieldValue(input, TextRange(input.length))
    // Un cuadro puede dar paso a otro sin que cambie lo escrito: se nota en el texto de ayuda.
    var selected by remember(input, placeholder) {
        mutableIntStateOf(if (input.isEmpty()) items.indexOfFirst { it.key == current }.coerceAtLeast(0) else 0)
    }
    val highlighted = items.getOrNull(selected)?.key
    LaunchedEffect(highlighted) { if (highlighted != null) onHighlight?.invoke(highlighted) }
    val list = rememberLazyListState()
    val keys = remember(items) { uniqueKeys(items) { it.key } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(input, placeholder) { list.scrollToItem((selected - 3).coerceAtLeast(0)) }
    LaunchedEffect(selected) {
        val visible = list.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: return@LaunchedEffect
        val whole = visible.last { it.offset + it.size <= list.layoutInfo.viewportEndOffset }.index
        if (selected < first || (selected == first && list.firstVisibleItemScrollOffset > 0)) {
            list.scrollToItem(selected)
        } else if (selected > whole) {
            list.scrollToItem((selected - (whole - first)).coerceAtLeast(0))
        }
    }

    fun move(key: Key): Boolean {
        if (items.isEmpty()) return false
        val page = list.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
        selected = when (key) {
            Key.DirectionDown -> (selected + 1) % items.size
            Key.DirectionUp -> (selected + items.size - 1) % items.size
            Key.PageDown -> (selected + page).coerceAtMost(items.lastIndex)
            Key.PageUp -> (selected - page).coerceAtLeast(0)
            else -> return false
        }
        return true
    }

    Box(Modifier.fillMaxSize().padding(top = 6.dp), contentAlignment = Alignment.TopCenter) {
        val shape = RoundedCornerShape(8.dp)
        Column(
            Modifier
                .padding(horizontal = 12.dp)
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .shadow(8.dp, shape)
                .clip(shape)
                .background(colors.quickInputBg)
                .border(1.dp, colors.widgetBorder, shape)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {}),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(6.dp)
                    .height(if (touch) 38.dp else 26.dp)
                    .background(colors.inputBg, RoundedCornerShape(2.dp))
                    .border(1.dp, colors.focusBorder, RoundedCornerShape(2.dp))
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (field.text.isEmpty()) {
                    Text(placeholder, color = colors.tabInactiveFg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BasicTextField(
                    value = field,
                    onValueChange = {
                        val changed = it.text != field.text
                        field = it
                        if (changed) onInputChange(it.text)
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
                    cursorBrush = SolidColor(colors.editorCursorFg),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { items.getOrNull(selected)?.onPick?.invoke() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = placeholder }
                        .focusRequester(focus)
                        .onPreviewKeyEvent { it.type == KeyEventType.KeyDown && move(it.key) },
                )
            }
            LazyColumn(state = list, modifier = Modifier.heightIn(max = 440.dp).padding(horizontal = 6.dp)) {
                itemsIndexed(items, key = { index, _ -> keys[index] }) { index, item ->
                    val startsGroup = item.group.isNotEmpty() && items.getOrNull(index - 1)?.group != item.group
                    if (startsGroup && index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.widgetBorder))
                    QuickPickRow(item, isSelected = index == selected, group = if (startsGroup) item.group else "", touch = touch)
                }
            }
            if (items.isEmpty()) {
                Text(emptyText, color = colors.sideBarFg, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            }
            Box(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun QuickPickRow(item: QuickPickItem, isSelected: Boolean, group: String, touch: Boolean) {
    val colors = ValCodeTheme.colors
    val hover = remember { MutableInteractionSource() }
    val isHovered by hover.collectIsHoveredAsState()
    val fg = if (isSelected) colors.listActiveSelectionFg else colors.sideBarFg
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (touch) 40.dp else 24.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(
                when {
                    isSelected -> colors.listActiveSelectionBg
                    isHovered -> colors.listHoverBg
                    else -> Color.Transparent
                },
            )
            .hoverable(hover)
            .clickable(onClick = item.onPick)
            .semantics { selected = isSelected }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item.icon?.invoke()
        // Si no cabe todo, se recorta el nombre y no lo que va a la derecha.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = withMatches(item.label, item.matches, colors.listHighlightFg),
                color = fg,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.detail,
                color = fg.copy(alpha = 0.7f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.shortcut.isNotEmpty()) KeyCaps(item.shortcut)
        if (group.isNotEmpty()) Text(group, color = if (isSelected) fg else colors.listHighlightFg, fontSize = 12.sp, maxLines = 1)
    }
}

/** `Ctrl+K Ctrl+0` como teclas sueltas. */
@Composable
internal fun KeyCaps(shortcut: String) {
    val colors = ValCodeTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        shortcut.split(' ').forEach { stroke ->
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                keysOf(stroke).forEach { key ->
                    Text(
                        text = key,
                        color = colors.sideBarFg,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier
                            .background(colors.inputBg, RoundedCornerShape(3.dp))
                            .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

/** Teclas de `Ctrl+Shift+P`; la última puede ser el propio `+`. */
internal fun keysOf(stroke: String): List<String> =
    if (stroke.endsWith("++")) stroke.dropLast(2).split('+') + "+" else stroke.split('+')

private fun withMatches(text: String, matches: List<IntRange>, color: Color): AnnotatedString {
    if (matches.isEmpty()) return AnnotatedString(text)
    val style = SpanStyle(color = color, fontWeight = FontWeight.Bold)
    return AnnotatedString(text, matches.map { AnnotatedString.Range(style, it.first, it.last + 1) })
}

/**
 * Dónde aparece en [text] cada palabra de [query], sin distinguir mayúsculas ni tildes, o null si
 * falta alguna.
 */
internal fun wordMatches(text: String, query: String): List<IntRange>? {
    val haystack = foldLetters(text)
    return query.split(' ').filter { it.isNotEmpty() }.map { word ->
        val at = haystack.indexOf(foldLetters(word))
        if (at < 0) return null
        at until at + word.length
    }
}

/** Letras sueltas en el mismo orden: así busca archivos el núcleo («wss» encuentra «WorkbenchShell»). */
internal fun looseMatches(text: String, query: String): List<IntRange> {
    wordMatches(text, query)?.let { return it }
    val haystack = foldLetters(text)
    val found = ArrayList<IntRange>()
    var from = 0
    for (letter in foldLetters(query)) {
        val at = haystack.indexOf(letter, from)
        if (at < 0) return emptyList()
        found += at..at
        from = at + 1
    }
    return found
}

/** Minúsculas sin tildes, letra por letra para que las posiciones sigan valiendo. */
private fun foldLetters(text: String): String = buildString(text.length) {
    for (c in text) append((if (c.code < 128) c else Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0]).lowercaseChar())
}
