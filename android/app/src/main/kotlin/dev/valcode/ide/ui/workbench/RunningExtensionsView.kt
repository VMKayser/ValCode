package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionIcon
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.bridge.CoreExtensionStatus
import dev.valcode.ide.bridge.CoreExtensionTask
import dev.valcode.ide.extensions.ExtensionRuntime
import dev.valcode.ide.extensions.RunningExtensions
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.IconText
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.icons.SvgIconCache
import kotlinx.coroutines.delay

/** Los que caben sin tapar el código; los demás esperan su turno. */
private const val MAX_NOTICES = 3

/** Un aviso sin nada que elegir se va solo, como en VS Code. */
private const val NOTICE_MS = 15_000L

/** Un aviso de los de abajo a la derecha. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoticeCard(
    severity: Int,
    text: String,
    touch: Boolean,
    onClose: (() -> Unit)?,
    actions: List<Pair<String, () -> Unit>> = emptyList(),
    /** Algo que está tardando: null si no lo es, y negativo si no se sabe cuánto falta. */
    progress: Float? = null,
) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = Modifier
            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            .widthIn(max = 440.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.quickInputBg)
            .border(1.dp, colors.widgetBorder, RoundedCornerShape(6.dp))
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(start = 12.dp, top = if (touch) 2.dp else 6.dp, end = 2.dp)) {
            val (glyph, tint) = when (severity) {
                1 -> Codicons.ERROR to colors.errorFg
                2 -> Codicons.WARNING to colors.warningFg
                else -> Codicons.INFO to colors.textLinkFg
            }
            CodiconGlyph(glyph, tint, size = 16.sp, modifier = Modifier.padding(top = if (touch) 10.dp else 3.dp))
            Text(
                IconText.parse(text).styled(),
                color = colors.editorFg,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = if (touch) 9.dp else 2.dp, bottom = if (actions.isEmpty()) 10.dp else 0.dp, end = if (onClose == null) 12.dp else 0.dp)
                    .heightIn(max = 160.dp)
                    .verticalScroll(rememberScrollState()),
            )
            if (onClose != null) IconAction(Codicons.CLOSE, t("Cerrar aviso"), if (touch) 38.dp else 24.dp, colors.editorFg, onClose)
        }
        if (actions.isNotEmpty()) {
            FlowRow(
                Modifier.align(Alignment.End).padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                actions.forEach { (label, onClick) -> SmallButton(label, touch, onClick = onClick) }
            }
        }
        when {
            progress == null -> Unit
            progress < 0 -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.progressBarBg, trackColor = colors.widgetBorder)
            else -> LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = colors.progressBarBg, trackColor = colors.widgetBorder)
        }
    }
}

/** Lo que cuentan y preguntan las extensiones sin interrumpir. */
@Composable
internal fun ExtensionNotices(running: RunningExtensions, touch: Boolean, runtime: ExtensionRuntime) {
    running.board.tasks.filter { it.isLoud }.takeLast(MAX_NOTICES).forEach { task ->
        key("tarea:${task.id}") {
            NoticeCard(
                severity = 3,
                text = taskText(task),
                touch = touch,
                onClose = null,
                actions = if (task.canCancel) listOf(t("Cancelar") to { runtime.cancel(task.id) }) else emptyList(),
                progress = task.percent?.let { (it / 100).toFloat().coerceIn(0f, 1f) } ?: -1f,
            )
        }
    }
    running.notices.take(MAX_NOTICES).forEach { notice ->
        key(notice.key) {
            if (notice.options.isEmpty()) LaunchedEffect(Unit) {
                delay(NOTICE_MS)
                runtime.closeNotice(notice.key)
            }
            NoticeCard(
                severity = notice.severity,
                text = notice.text,
                touch = touch,
                onClose = { runtime.closeNotice(notice.key) },
                actions = notice.options.mapIndexed { index, option -> option to { runtime.closeNotice(notice.key, index) } },
            )
        }
    }
}

private fun taskText(task: CoreExtensionTask): String = listOf(task.title, task.message).filter { it.isNotEmpty() }.joinToString(": ")

/** Lo que las extensiones ponen en la barra de estado, a un lado o al otro. */
@Composable
internal fun ExtensionStatusItems(running: RunningExtensions, isRight: Boolean, compact: Boolean, runtime: ExtensionRuntime) {
    if (!isRight) {
        val quiet = running.board.tasks.lastOrNull { !it.isLoud }
        val doing = when {
            running.isStarting -> t("Iniciando extensiones…")
            quiet != null -> taskText(quiet)
            else -> null
        }
        if (doing != null) StatusLabel(IconText.parse("$(sync) " + if (compact) "" else doing), doing, null, null)
    }
    // En un teléfono solo cabe lo que avisa de algo.
    running.board.status.filter { it.isRight == isRight && (!compact || it.background.isNotEmpty()) }.forEach { item ->
        key(item.id) { StatusLabel(IconText.parse(item.text), item.tooltip, item.background, item.call?.let { { runtime.run(it) } }) }
    }
}

@Composable
private fun StatusLabel(text: IconText, tooltip: String, background: String?, onClick: (() -> Unit)?) {
    val colors = ValCodeTheme.colors
    val fill = when (background?.substringAfterLast('.')) {
        "errorBackground" -> colors.errorFg
        "warningBackground" -> colors.warningFg
        else -> null
    }
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .then(if (fill != null) Modifier.background(fill) else Modifier)
            .semantics { contentDescription = tooltip.ifEmpty { text.plain } }
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text.styled(),
            color = if (fill != null) colors.statusBarRemoteFg else colors.statusBarFg,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 220.dp),
        )
    }
}

/** El panel de salida: lo que escribe cada extensión en su canal. */
@Composable
internal fun OutputPanel(state: WorkbenchUiState, ownText: String, touch: Boolean, runtime: ExtensionRuntime) {
    val colors = ValCodeTheme.colors
    val running = state.running
    val channel = running.outputChannel
    Column(Modifier.fillMaxSize()) {
        if (running.board.outputs.isNotEmpty()) {
            var isOpen by remember { mutableStateOf(false) }
            Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.inputBg)
                        .clickable(role = Role.Button, onClickLabel = t("Elegir el canal de salida")) { isOpen = true }
                        .padding(horizontal = 10.dp, vertical = if (touch) 9.dp else 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(channel ?: "ValCode", color = colors.inputFg, fontSize = 12.sp, maxLines = 1)
                    CodiconGlyph(Codicons.CHEVRON_DOWN, colors.inputFg, size = 12.sp)
                }
                if (isOpen) {
                    val channels = listOf<String?>(null) + running.board.outputs
                    PointerMenu(Offset.Zero, channels.map { TopMenuEntry.Action(it ?: "ValCode", checked = it == channel) { runtime.pickOutput(it) } }, touch) { isOpen = false }
                }
            }
        }
        val lines = remember(channel, running.output, ownText) { (if (channel == null) ownText else running.output).trimEnd('\n').split('\n') }
        val list = rememberLazyListState()
        // Lo último es lo que importa.
        LaunchedEffect(channel, lines.size) { list.scrollToItem(lines.lastIndex) }
        SelectionContainer(Modifier.fillMaxSize()) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
                items(lines) { Text(it, color = colors.sideBarFg, fontFamily = JetBrainsMonoFamily, fontSize = 12.sp, lineHeight = 17.sp) }
            }
        }
    }
}

/** Un botón de una extensión junto a las pestañas, con el icono que ella trae. */
@Composable
internal fun ExtensionTitleButton(item: CoreExtensionMenuItem, size: Dp, run: (CoreExtensionCall) -> Unit) {
    val colors = ValCodeTheme.colors
    val opacity = if (item.isEnabled) 1f else 0.4f
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(5.dp))
            .clickable(enabled = item.isEnabled, role = Role.Button) { run(item.call) }
            .semantics { contentDescription = item.title }
            .alpha(opacity),
        contentAlignment = Alignment.Center,
    ) {
        ExtensionIcon(item.icon, Codicons.EXTENSIONS, colors.tabInactiveFg)
    }
}

/** El de un sitio de la barra de actividades: del dibujo solo cuenta la forma, y el color lo pone el tema. */
@Composable
internal fun ContainerIcon(icon: CoreExtensionIcon?, tint: Color) {
    val size = 24.dp
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val image = remember(icon, sizePx) { (icon as? CoreExtensionIcon.Files)?.let { SvgIconCache.loadOrNull(it.dark, sizePx) } }
    if (image != null) {
        Image(image, contentDescription = null, colorFilter = ColorFilter.tint(tint), modifier = Modifier.size(size))
    } else {
        CodiconGlyph(glyphOf(icon) ?: Codicons.EXTENSIONS, tint, size = 21.sp)
    }
}

/** El icono que trae una extensión, o [otherwise] si no trae ninguno que valga. */
@Composable
internal fun ExtensionIcon(icon: CoreExtensionIcon?, otherwise: String, tint: Color) {
    val isDark = ValCodeTheme.colors.isDark
    val image = remember(icon, isDark) {
        when (icon) {
            is CoreExtensionIcon.Files -> SvgIconCache.loadOrNull(if (isDark) icon.dark else icon.light)
            is CoreExtensionIcon.Images -> SvgIconCache.decodeOrNull(if (isDark) icon.dark else icon.light)
            else -> null
        }
    }
    val glyph = remember(icon) { glyphOf(icon) }
    if (image != null) {
        Image(image, contentDescription = null, modifier = Modifier.size(16.dp))
    } else {
        CodiconGlyph(glyph ?: otherwise, tint, size = 16.sp)
    }
}

private fun glyphOf(icon: CoreExtensionIcon?): String? =
    (icon as? CoreExtensionIcon.Named)?.let { IconText.parse("$(" + it.name + ")") }?.takeIf { it.icons.isNotEmpty() }?.text
