package dev.valcode.ide.ui.markdown

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreMarkdownAlign
import dev.valcode.ide.bridge.CoreMarkdownBlock
import dev.valcode.ide.bridge.CoreMarkdownContent
import dev.valcode.ide.bridge.CoreMarkdownSpan
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.ValCodeThemeTokens
import dev.valcode.ide.ui.icons.RemoteImageState
import dev.valcode.ide.ui.icons.rememberRemoteImage

/** Un bloque de Markdown. [resolveImage] convierte lo que dice el documento en una dirección o un archivo. */
@Composable
internal fun MarkdownBlock(block: CoreMarkdownBlock, resolveImage: (String) -> String?) {
    val colors = ValCodeTheme.colors
    val top = (block.content as? CoreMarkdownContent.Heading)?.let { if (it.level <= 2) 18.dp else 12.dp } ?: 4.dp
    val quote = if (block.isQuoted) {
        Modifier
            .drawBehind { drawRect(colors.widgetBorder, size = Size(4.dp.toPx(), size.height)) }
            .padding(start = 16.dp)
    } else {
        Modifier
    }
    Row(Modifier.fillMaxWidth().then(quote).padding(top = top, bottom = 4.dp)) {
        if (block.indent > 0) {
            Text(
                text = block.marker.orEmpty(),
                color = colors.editorFg,
                fontSize = BODY,
                lineHeight = BODY_LINE,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.alignByBaseline().width((block.indent * 22).dp).padding(end = 8.dp),
            )
        }
        val align = if (block.isCentered) TextAlign.Center else TextAlign.Start
        Box(Modifier.weight(1f).alignByBaseline(), contentAlignment = if (block.isCentered) Alignment.TopCenter else Alignment.TopStart) {
            when (val content = block.content) {
                is CoreMarkdownContent.Paragraph -> Spans(content.spans, align, resolveImage)
                is CoreMarkdownContent.Heading -> Column(Modifier.fillMaxWidth()) {
                    val size = HEADING_SIZES[(content.level - 1).coerceIn(HEADING_SIZES.indices)]
                    Spans(content.spans, align, resolveImage, size, FontWeight.SemiBold)
                    if (content.level <= 2) {
                        Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(1.dp).background(colors.widgetBorder))
                    }
                }
                is CoreMarkdownContent.Code -> Text(
                    text = remember(content) { content.colored() },
                    color = colors.editorFg,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    softWrap = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.codeBg(), RoundedCornerShape(4.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                )
                is CoreMarkdownContent.Table -> Table(content, resolveImage)
                CoreMarkdownContent.Rule -> Box(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(1.dp).background(colors.widgetBorder))
            }
        }
    }
}

private val BODY = 14.sp
private val BODY_LINE = 21.sp
private val HEADING_SIZES = listOf(26.sp, 21.sp, 17.sp, 15.sp, 14.sp, 13.sp)

private fun ValCodeThemeTokens.codeBg(): Color = editorFg.copy(alpha = 0.08f)

@Composable
private fun Table(table: CoreMarkdownContent.Table, resolveImage: (String) -> String?) {
    val rows = table.rows
    val colors = ValCodeTheme.colors
    val columns = rows.maxOf { it.size }
    // Cada columna según su celda más larga; así una de una palabra no ocupa como una de una frase.
    val weights = remember(rows) {
        (0 until columns).map { column ->
            rows.maxOf { row -> row.getOrNull(column).orEmpty().sumOf { if (it.image != null) 12 else it.text.length } }.coerceIn(6, 60)
        }
    }
    Column(Modifier.widthIn(max = (weights.sum() * 9 + columns * 20).dp).border(1.dp, colors.widgetBorder)) {
        rows.forEachIndexed { index, row ->
            if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.widgetBorder))
            Row(Modifier.fillMaxWidth()) {
                repeat(columns) { column ->
                    Box(Modifier.weight(weights[column].toFloat()).padding(horizontal = 10.dp, vertical = 6.dp)) {
                        val weight = if (index == 0) FontWeight.SemiBold else null
                        val align = when (table.aligns.getOrNull(column)) {
                            CoreMarkdownAlign.Center -> TextAlign.Center
                            CoreMarkdownAlign.End -> TextAlign.End
                            else -> TextAlign.Start
                        }
                        Spans(row.getOrNull(column).orEmpty(), align, resolveImage, weight = weight)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Spans(
    spans: List<CoreMarkdownSpan>,
    align: TextAlign,
    resolveImage: (String) -> String?,
    size: TextUnit = BODY,
    weight: FontWeight? = null,
) {
    if (spans.none { it.image != null }) {
        StyledText(spans, align, size, weight, Modifier.fillMaxWidth())
        return
    }
    // Las imágenes van en fila con el texto, como las insignias de un README, y saltan de línea.
    val alignment = when (align) {
        TextAlign.Center -> Alignment.CenterHorizontally
        TextAlign.End -> Alignment.End
        else -> Alignment.Start
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp, alignment),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        val run = mutableListOf<CoreMarkdownSpan>()
        @Composable
        fun flush() {
            if (run.any { it.text.isNotBlank() }) StyledText(run.toList(), align, size, weight, Modifier)
            run.clear()
        }
        spans.forEach { span ->
            if (span.image == null) {
                run += span
            } else {
                flush()
                MarkdownImage(span, resolveImage(span.image))
            }
        }
        flush()
    }
}

@Composable
private fun StyledText(spans: List<CoreMarkdownSpan>, align: TextAlign, size: TextUnit, weight: FontWeight?, modifier: Modifier) {
    val colors = ValCodeTheme.colors
    val text = remember(spans, colors) { annotated(spans, colors) }
    Text(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = colors.editorFg,
            fontSize = size,
            lineHeight = size * 1.5f,
            fontWeight = weight,
            textAlign = align,
        ),
    )
}

private fun annotated(spans: List<CoreMarkdownSpan>, colors: ValCodeThemeTokens): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        val style = SpanStyle(
            fontWeight = if (span.bold) FontWeight.SemiBold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            textDecoration = if (span.strike) TextDecoration.LineThrough else null,
            fontFamily = if (span.code) JetBrainsMonoFamily else null,
            background = if (span.code) colors.codeBg() else Color.Unspecified,
        )
        val link = span.link
        if (link == null) {
            withStyle(style) { append(span.text) }
        } else {
            val hovered = SpanStyle(textDecoration = TextDecoration.Underline)
            withLink(LinkAnnotation.Url(link, TextLinkStyles(style.copy(color = colors.textLinkFg), hoveredStyle = hovered))) {
                append(span.text)
            }
        }
    }
}

private fun CoreMarkdownContent.Code.colored(): AnnotatedString = buildAnnotatedString {
    append(text)
    for (span in colors) {
        val style = SpanStyle(
            color = Color(span.fgArgb),
            fontWeight = if (span.styleFlags and 1 != 0) FontWeight.Bold else null,
            fontStyle = if (span.styleFlags and 2 != 0) FontStyle.Italic else null,
        )
        addStyle(style, span.startColUtf16, span.endColUtf16.coerceAtMost(text.length))
    }
}

@Composable
private fun MarkdownImage(span: CoreMarkdownSpan, source: String?) {
    val colors = ValCodeTheme.colors
    val uriHandler = LocalUriHandler.current
    val state by rememberRemoteImage(source)
    val open = span.link?.let { link -> Modifier.clickable { runCatching { uriHandler.openUri(link) } } } ?: Modifier
    when (val image = state) {
        is RemoteImageState.Ready -> {
            val width = span.imageWidth?.toFloat() ?: image.image.width
            Image(
                bitmap = image.image.bitmap,
                contentDescription = span.text.ifEmpty { null },
                modifier = Modifier
                    .widthIn(max = width.dp)
                    .fillMaxWidth()
                    .aspectRatio(image.image.width / image.image.height)
                    .then(open),
            )
        }
        RemoteImageState.Failed -> if (span.text.isNotBlank()) {
            Text(span.text, color = colors.tabInactiveFg, fontSize = 12.sp, fontStyle = FontStyle.Italic, modifier = open)
        }
        RemoteImageState.Loading -> Unit
    }
}
