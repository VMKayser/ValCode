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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.IconText
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.buttonSurface
import dev.valcode.ide.theme.selectionOutline
import dev.valcode.ide.ui.uniqueKeys
import dev.valcode.ide.ui.workbench.SmallButton
import java.text.Normalizer

/** Una fila de [QuickPick]. */
class QuickPickItem(
    val key: String,
    val label: String,
    /** Letras de [label] que casan con lo escrito. */
    val matches: List<IntRange> = emptyList(),
    /** Los iconos que lleva dentro [label]. */
    val icons: IconText? = null,
    /** Va detrás del nombre, más apagado. */
    val detail: String = "",
    /** En otra línea. */
    val below: String = "",
    val shortcut: String = "",
    val icon: (@Composable () -> Unit)? = null,
    /** Lo lleva escrito la primera fila de cada grupo. */
    val group: String = "",
    /** Si se pueden elegir varias, si esta lo está. */
    val isChecked: Boolean? = null,
    val onPick: () -> Unit,
)

/** Lo que una extensión le añade al cuadro. */
class QuickPickExtras(
    val title: String = "",
    /** Debajo del cuadro: qué se pide, o por qué no vale lo escrito. */
    val message: String = "",
    val isProblem: Boolean = false,
    val isPassword: Boolean = false,
    val isBusy: Boolean = false,
    /** Lo que hace `Intro`, si no es elegir la fila marcada. */
    val onSubmit: (() -> Unit)? = null,
    /** Para aceptar con el dedo. */
    val submitLabel: String? = null,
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
    extras: QuickPickExtras = NO_EXTRAS,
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
    // Con las flechas se está en la lista: ahí la barra espaciadora marca, no escribe.
    var isInList by remember(input, placeholder) { mutableStateOf(false) }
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
            Key.Spacebar -> {
                if (!isInList || items.getOrNull(selected)?.isChecked == null) return false
                items[selected].onPick()
                selected
            }
            else -> return false
        }
        isInList = true
        return true
    }
    val submit = extras.onSubmit ?: { items.getOrNull(selected)?.onPick?.invoke() }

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
            if (extras.title.isNotEmpty()) {
                Text(
                    extras.title,
                    color = colors.sideBarFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(start = 12.dp, end = 12.dp, top = 6.dp),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(6.dp)
                    .height(if (touch) 38.dp else 26.dp)
                    .background(colors.inputBg, RoundedCornerShape(2.dp))
                    .border(1.dp, if (extras.isProblem) colors.errorFg else colors.focusBorder, RoundedCornerShape(2.dp))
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
                    visualTransformation = if (extras.isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = if (extras.isPassword) KeyboardType.Password else KeyboardType.Unspecified,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = placeholder }
                        .focusRequester(focus)
                        .onPreviewKeyEvent { it.type == KeyEventType.KeyDown && move(it.key) },
                )
            }
            if (extras.isBusy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = colors.progressBarBg, trackColor = Color.Transparent)
            if (extras.message.isNotEmpty()) {
                Text(
                    extras.message,
                    color = if (extras.isProblem) colors.errorFg else colors.sideBarFg,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }
            LazyColumn(state = list, modifier = Modifier.weight(1f, fill = false).heightIn(max = 440.dp).padding(horizontal = 6.dp)) {
                itemsIndexed(items, key = { index, _ -> keys[index] }) { index, item ->
                    val startsGroup = item.group.isNotEmpty() && items.getOrNull(index - 1)?.group != item.group
                    if (startsGroup && index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.widgetBorder))
                    QuickPickRow(item, isSelected = index == selected, group = if (startsGroup) item.group else "", touch = touch)
                }
            }
            if (items.isEmpty() && emptyText.isNotEmpty()) {
                Text(emptyText, color = colors.sideBarFg, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
            }
            if (extras.submitLabel != null) {
                Box(Modifier.align(Alignment.End).padding(horizontal = 10.dp, vertical = 4.dp)) { SmallButton(extras.submitLabel, touch) { submit() } }
            }
            Box(Modifier.height(6.dp))
        }
    }
}

internal val NO_EXTRAS = QuickPickExtras()

@Composable
private fun QuickPickRow(item: QuickPickItem, isSelected: Boolean, group: String, touch: Boolean) {
    val colors = ValCodeTheme.colors
    val hover = remember { MutableInteractionSource() }
    val isHovered by hover.collectIsHoveredAsState()
    val fg = if (isSelected) colors.listActiveSelectionFg else colors.sideBarFg
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height((if (touch) 40.dp else 24.dp) + (if (item.below.isEmpty()) 0.dp else 16.dp))
            .clip(RoundedCornerShape(3.dp))
            .background(
                when {
                    isSelected -> colors.listActiveSelectionBg
                    isHovered -> colors.listHoverBg
                    else -> Color.Transparent
                },
            )
            .selectionOutline(isSelected, colors, RoundedCornerShape(3.dp))
            .hoverable(hover)
            .clickable(onClick = item.onPick)
            .semantics {
                selected = isSelected
                item.isChecked?.let { toggleableState = ToggleableState(it) }
            }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (item.isChecked != null) CheckMark(item.isChecked)
        item.icon?.invoke()
        // Si no cabe todo, se recorta el nombre y no lo que va a la derecha.
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = withMatches(item.label, item.matches, colors.listHighlightFg, item.icons),
                    color = fg,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = IconText.parse(item.detail).styled(),
                    color = fg.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.below.isNotEmpty()) {
                Text(IconText.parse(item.below).styled(), color = fg.copy(alpha = 0.7f), fontSize = 11.5.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (item.shortcut.isNotEmpty()) KeyCaps(item.shortcut)
        if (group.isNotEmpty()) Text(group, color = if (isSelected) fg else colors.listHighlightFg, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
internal fun CheckMark(isOn: Boolean) {
    val colors = ValCodeTheme.colors
    Box(
        Modifier
            .size(16.dp)
            .then(
                if (isOn) Modifier.buttonSurface(colors, RoundedCornerShape(3.dp))
                else Modifier.background(colors.inputBg, RoundedCornerShape(3.dp)).border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp)),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (isOn) CodiconGlyph(Codicons.CHECK, colors.buttonFg, size = 12.sp)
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

private fun withMatches(text: String, matches: List<IntRange>, color: Color, icons: IconText?): AnnotatedString {
    val style = SpanStyle(color = color, fontWeight = FontWeight.Bold)
    return AnnotatedString(text, matches.map { AnnotatedString.Range(style, it.first, it.last + 1) } + icons?.spans().orEmpty())
}

/**
 * Dónde aparece en [text] cada palabra de [query], sin distinguir mayúsculas ni tildes, o null si
 * falta alguna.
 */
internal fun wordMatches(text: String, query: String): List<IntRange>? {
    val haystack = foldLetters(text)
    return query.split(' ').filter { it.isNotEmpty() }.map { word ->
        val wanted = foldLetters(word)
        val places = generateSequence(haystack.indexOf(wanted)) { haystack.indexOf(wanted, it + 1) }.takeWhile { it >= 0 }
        // Mejor donde empieza una palabra que en medio de otra.
        val at = places.find { startsWord(haystack, it) } ?: places.firstOrNull() ?: return null
        at until at + word.length
    }
}

internal fun startsWord(text: String, at: Int): Boolean = at == 0 || !text[at].isLetterOrDigit() || !text[at - 1].isLetterOrDigit()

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
internal fun foldLetters(text: String): String = buildString(text.length) {
    for (c in text) append((if (c.code < 128) c else Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0]).lowercaseChar())
}
