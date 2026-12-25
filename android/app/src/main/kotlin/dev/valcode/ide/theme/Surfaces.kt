package dev.valcode.ide.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** El marco de lo elegido en un tema de alto contraste, que casi no usa fondos. En los demás no pinta nada. */
fun Modifier.selectionOutline(isSelected: Boolean, colors: ValCodeThemeTokens, shape: Shape = RectangleShape): Modifier =
    if (isSelected && colors.isHighContrast) border(1.dp, colors.contrastActiveBorder, shape) else this

/** El fondo de un botón, con el borde que le pongan algunos temas. */
fun Modifier.buttonSurface(colors: ValCodeThemeTokens, shape: Shape, strength: Float = 1f): Modifier =
    background(colors.buttonBg.faded(strength), shape)
        .then(if (colors.buttonBorder.alpha > 0f) Modifier.border(1.dp, colors.buttonBorder.faded(strength), shape) else Modifier)

private fun Color.faded(strength: Float): Color = copy(alpha = alpha * strength)
