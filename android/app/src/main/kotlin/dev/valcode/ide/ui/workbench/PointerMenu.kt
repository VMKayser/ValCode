package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import kotlin.math.roundToInt

/** Botón de un solo icono, como los de las cabeceras de VS Code. */
@Composable
internal fun IconAction(
    glyph: String,
    description: String,
    size: Dp,
    tint: Color = ValCodeTheme.colors.sideBarFg,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(5.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        CodiconGlyph(glyph, tint, size = 16.sp)
    }
}

/** Una ventana flotante solo recibe las teclas si algo de ella tiene el foco. */
@Composable
internal fun Modifier.closesWithEscape(onDismiss: () -> Unit): Modifier {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    return onKeyEvent { event ->
        val isEscape = event.key == Key.Escape
        if (isEscape && event.type == KeyEventType.KeyDown) onDismiss()
        isEscape
    }.focusRequester(focus).focusable()
}

/** Menú contextual junto al puntero, entero dentro de la ventana. [at] cuenta desde quien lo abre. */
@Composable
internal fun PointerMenu(at: Offset, entries: List<TopMenuEntry>, touch: Boolean, onDismiss: () -> Unit) {
    val colors = ValCodeTheme.colors
    val position = remember(at) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ) = IntOffset(
                (anchorBounds.left + at.x.roundToInt()).coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width)),
                (anchorBounds.top + at.y.roundToInt()).coerceIn(0, maxOf(0, windowSize.height - popupContentSize.height)),
            )
        }
    }
    Popup(position, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Column(
            Modifier
                .closesWithEscape(onDismiss)
                .widthIn(min = 200.dp, max = 340.dp)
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
internal fun MenuEntries(
    entries: List<TopMenuEntry>,
    touch: Boolean,
    showShortcuts: Boolean = true,
    onDismiss: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    entries.forEach { entry ->
        when (entry) {
            TopMenuEntry.Divider -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .height(1.dp)
                    .background(colors.widgetBorder),
            )
            is TopMenuEntry.Action -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = entry.enabled) {
                        onDismiss()
                        entry.onClick()
                    }
                    .padding(horizontal = 10.dp, vertical = if (touch) 12.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.width(18.dp), contentAlignment = Alignment.CenterStart) {
                    if (entry.checked == true) {
                        CodiconGlyph(Codicons.CHECK, colors.tabActiveBorderTop, size = 12.sp)
                    }
                }
                Text(
                    text = entry.label,
                    color = if (entry.enabled) colors.sideBarFg else colors.tabInactiveFg,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (entry.shortcut.isNotEmpty() && showShortcuts) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = entry.shortcut,
                        color = colors.tabInactiveFg,
                        fontSize = 10.5.sp,
                        fontFamily = JetBrainsMonoFamily,
                    )
                }
            }
        }
    }
}

/** Clic derecho del ratón o del panel táctil. El más interno se lo queda. */
internal fun Modifier.onContextMenu(onOpen: (Offset) -> Unit): Modifier = pointerInput(onOpen) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            val press = event.changes.firstOrNull() ?: continue
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed && !press.isConsumed) {
                event.changes.forEach { it.consume() }
                onOpen(press.position)
            }
        }
    }
}

/** Dónde empieza cada toque, sin quedárselo: una pulsación larga no lo dice. */
internal fun Modifier.onPointerDown(onDown: (Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press) event.changes.firstOrNull()?.let { onDown(it.position) }
        }
    }
}
