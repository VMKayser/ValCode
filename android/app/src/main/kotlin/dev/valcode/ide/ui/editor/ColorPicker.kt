package dev.valcode.ide.ui.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import kotlin.math.roundToInt

private val BOX_WIDTH = 220.dp
private val BOX_HEIGHT = 150.dp
private val ORIGINAL_WIDTH = 74.dp
private val GAP = 8.dp
private val HUES = List(7) { Color.hsv(it * 60f, 1f, 1f) }

/** El selector de un color del código, junto a su muestra: encima si cabe, para que la mano no lo tape. */
@Composable
fun ColorPicker(controller: ColorPickController, touch: Boolean) {
    val anchor = controller.anchor ?: return
    val headerHeight = if (touch) 40.dp else 24.dp
    val stripWidth = if (touch) 36.dp else 25.dp

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val (x, lineTop, lineHeight) = with(LocalDensity.current) { Triple(anchor.x.toDp(), anchor.top.toDp(), anchor.lineHeight.toDp()) }
        val width = min(BOX_WIDTH + (stripWidth + GAP) * 2 + GAP * 2, maxWidth - 8.dp)
        val height = headerHeight + BOX_HEIGHT + GAP * 2
        val top = if (lineTop >= height) lineTop - height else (lineTop + lineHeight).coerceAtMost(maxHeight - height).coerceAtLeast(0.dp)
        val left = x.coerceAtMost(maxWidth - width - 4.dp).coerceAtLeast(4.dp)

        PopupPanel(Modifier.offset(left, top).width(width)) {
            Column {
                Row(Modifier.fillMaxWidth().height(headerHeight)) {
                    WrittenColor(controller)
                    Box(
                        Modifier
                            .width(ORIGINAL_WIDTH)
                            .fillMaxHeight()
                            .overChecks { drawRect(controller.original.color) }
                            .button(t("Volver al color de antes"), controller::restore),
                    )
                }
                Row(Modifier.padding(GAP).height(BOX_HEIGHT), Arrangement.spacedBy(GAP)) {
                    ShadeBox(controller)
                    val opaque = { controller.picked.color.copy(alpha = 1f) }
                    Strip(
                        label = t("Opacidad"),
                        controller = controller,
                        // Arriba, opaco del todo.
                        place = { 1f - it.alpha },
                        pick = { color, at -> color.copy(alpha = ((1f - at) * 100f).roundToInt() / 100f) },
                        modifier = Modifier.width(stripWidth).overChecks { drawRect(Brush.verticalGradient(listOf(opaque(), opaque().copy(alpha = 0f)))) },
                    )
                    Strip(
                        label = t("Tono"),
                        controller = controller,
                        place = { it.hue / 360f },
                        pick = { color, at -> color.copy(hue = at * 360f) },
                        modifier = Modifier.width(stripWidth).drawWithCache {
                            val rainbow = Brush.verticalGradient(HUES)
                            onDrawBehind { drawRect(rainbow) }
                        },
                    )
                }
            }
        }
    }
}

/** El color elegido con lo que se escribe. Al tocarlo pasa a la forma siguiente. */
@Composable
private fun RowScope.WrittenColor(controller: ColorPickController) {
    // El texto va sobre el color, no sobre el tema.
    val ink = if (controller.picked.color.compositeOver(Color.White).luminance() > 0.4f) Color.Black else Color.White
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .overChecks { drawRect(controller.picked.color) }
            .button(t("{0}. Escribirlo de otra forma", controller.label), controller::nextForm)
            .padding(horizontal = 6.dp),
    ) {
        Text(controller.label, color = ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        CodiconGlyph(Codicons.COLOR_MODE, ink, size = 13.sp)
    }
}

/** De izquierda a derecha, más saturado; de abajo arriba, más claro. */
@Composable
private fun RowScope.ShadeBox(controller: ColorPickController) {
    val label = t("Saturación y brillo")
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .semantics { contentDescription = label }
            .picks(controller) { color, x, y -> color.copy(saturation = x, value = 1f - y) }
            .drawWithCache {
                val dark = Brush.verticalGradient(listOf(Color.Transparent, Color.Black))
                val radius = 5.dp.toPx()
                val line = 1.dp.toPx()
                onDrawBehind {
                    val picked = controller.picked
                    drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(picked.hue, 1f, 1f))))
                    drawRect(dark)
                    val at = Offset(picked.saturation * size.width, (1f - picked.value) * size.height)
                    drawCircle(Color.Black, radius + line, at, alpha = 0.6f, style = Stroke(line))
                    drawCircle(Color.White, radius, at, style = Stroke(line * 1.5f))
                }
            },
    )
}

@Composable
private fun Strip(
    label: String,
    controller: ColorPickController,
    place: (PickedColor) -> Float,
    pick: (PickedColor, at: Float) -> PickedColor,
    modifier: Modifier,
) {
    Box(
        modifier
            .fillMaxHeight()
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(place(controller.picked), 0f..1f)
                setProgress { at ->
                    controller.drag(pick(controller.picked, at.coerceIn(0f, 1f)))
                    controller.settle()
                    true
                }
            }
            .picks(controller) { color, _, y -> pick(color, y) }
            .drawWithCache {
                val line = 1.dp.toPx()
                val thickness = 4.dp.toPx()
                onDrawBehind {
                    val top = place(controller.picked) * (size.height - thickness)
                    drawRect(Color.Black, Offset(0f, top - line), Size(size.width, thickness + line * 2f), alpha = 0.6f, style = Stroke(line))
                    drawRect(Color.White, Offset(0f, top), Size(size.width, thickness), style = Stroke(line * 1.5f))
                }
            },
    )
}

/** Elige con el dedo o el ratón, sin soltar. A [pick] le llega dónde está, de 0 a 1. */
private fun Modifier.picks(controller: ColorPickController, pick: (PickedColor, x: Float, y: Float) -> PickedColor): Modifier = pointerInput(controller) {
    awaitEachGesture {
        val down = awaitFirstDown()
        fun moveTo(at: Offset) = controller.drag(pick(controller.picked, (at.x / size.width).coerceIn(0f, 1f), (at.y / size.height).coerceIn(0f, 1f)))
        down.consume()
        moveTo(down.position)
        drag(down.id) {
            it.consume()
            moveTo(it.position)
        }
        controller.settle()
    }
}

/** No es `clickable`: con ratón se llevaría el foco del editor. */
private fun Modifier.button(label: String, onPress: () -> Unit): Modifier = pointerInput(onPress) { detectTapGestures { onPress() } }.semantics {
    contentDescription = label
    onClick { onPress(); true }
}

/** Dibuja encima de los cuadros que dejan ver cuánto transparenta un color. */
private fun Modifier.overChecks(draw: DrawScope.() -> Unit): Modifier = drawWithCache {
    val side = 5.dp.toPx()
    val checks = Path()
    for (row in 0..(size.height / side).toInt()) {
        for (column in (row % 2)..(size.width / side).toInt() step 2) {
            val corner = Offset(column * side, row * side)
            checks.addRect(Rect(corner, Size(side, side)).intersect(Rect(Offset.Zero, size)))
        }
    }
    onDrawBehind {
        drawRect(Color.White)
        drawPath(checks, Color.LightGray)
        draw()
    }
}
