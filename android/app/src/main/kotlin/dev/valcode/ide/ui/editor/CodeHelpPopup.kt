package dev.valcode.ide.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.markdown.MarkdownBlock

private val HELP_WIDTH = 480.dp
private val HELP_HEIGHT = 180.dp

/** Los parámetros de la llamada que se escribe, encima de su línea para no tapar las sugerencias. */
@Composable
fun SignaturePopup(controller: CodeHelpController, suggest: SuggestController, fontSizeSp: Int, touch: Boolean) {
    val help = controller.help ?: return
    val signature = controller.signature ?: return
    val anchor = controller.anchor ?: return
    val colors = ValCodeTheme.colors

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val (cursorX, lineTop, lineHeight) = with(LocalDensity.current) { Triple(anchor.x.toDp(), anchor.top.toDp(), anchor.lineHeight.toDp()) }
        val below = maxHeight - lineTop - lineHeight
        val isAbove = lineTop >= 48.dp || lineTop >= below
        // Sin sitio encima y con la lista abierta debajo, taparía lo que se está eligiendo.
        if (!isAbove && suggest.isOpen) return@BoxWithConstraints
        val room = (if (isAbove) lineTop else below).coerceAtLeast(24.dp)
        val width = min(HELP_WIDTH, maxWidth - 8.dp)
        val left = cursorX.coerceAtMost(maxWidth - width - 4.dp).coerceAtLeast(4.dp)
        val vertical = if (isAbove) Modifier.align(Alignment.BottomStart).offset(y = lineTop - maxHeight) else Modifier.align(Alignment.TopStart).offset(y = lineTop + lineHeight)

        PopupPanel(vertical.offset(x = left).widthIn(max = width).heightIn(max = min(room, HELP_HEIGHT))) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.Top) {
                if (help.signatures.size > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 8.dp)) {
                        StepButton(Codicons.CHEVRON_LEFT, t("Forma anterior"), touch) { controller.next(-1) }
                        Text("${controller.shown + 1}/${help.signatures.size}", color = colors.tabInactiveFg, fontSize = 12.sp)
                        StepButton(Codicons.CHEVRON_RIGHT, t("Forma siguiente"), touch) { controller.next(1) }
                    }
                }
                Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
                    val active = SpanStyle(color = colors.listHighlightFg, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)
                    val styles = listOf(AnnotatedString.Range(active, signature.activeStart, signature.activeEnd)).filter { it.start < it.end }
                    Text(
                        text = AnnotatedString(signature.label, styles),
                        color = colors.editorFg,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = fontSizeSp.sp,
                    )
                    (signature.parameterDocumentation + signature.documentation).forEach { MarkdownBlock(it) { null } }
                }
            }
        }
    }
}

@Composable
private fun StepButton(glyph: String, label: String, touch: Boolean, onStep: () -> Unit) {
    // No `clickable`: con ratón se llevaría el foco del editor.
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(if (touch) 32.dp else 18.dp)
            .pointerInput(onStep) { detectTapGestures { onStep() } }
            .semantics {
                contentDescription = label
                onClick { onStep(); true }
            },
    ) { CodiconGlyph(glyph, ValCodeTheme.colors.sideBarFg, size = 14.sp) }
}

/** La bombilla junto a la línea del cursor cuando su error tiene arreglo. */
@Composable
fun FixLightBulb(controller: CodeHelpController, touch: Boolean, onOpen: () -> Unit) {
    val at = controller.fixAt ?: return
    val (top, lineHeight) = with(LocalDensity.current) { at.top.toDp() to at.lineHeight.toDp() }
    // Con el dedo hace falta más sitio que una línea; el margen izquierdo no lo pide nadie más.
    val height: Dp = if (touch) lineHeight.coerceAtLeast(36.dp) else lineHeight
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .offset(y = top + (lineHeight - height) / 2)
            .width(if (touch) 36.dp else 20.dp)
            .height(height)
            .clickable(onClickLabel = t("Mostrar correcciones"), onClick = onOpen)
            .semantics { contentDescription = t("Corrección rápida") },
    ) {
        Box(Modifier.background(ValCodeTheme.colors.editorBg, RoundedCornerShape(3.dp)).padding(1.dp)) {
            CodiconGlyph(Codicons.LIGHTBULB, ValCodeTheme.colors.warningFg, size = 15.sp)
        }
    }
}
