package dev.valcode.ide.ui.terminal

import android.view.KeyCharacterMap
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreAgentStatus
import dev.valcode.ide.termux.AnsiTerminalBuffer
import dev.valcode.ide.termux.TerminalLineSnapshot
import dev.valcode.ide.termux.TerminalSnapshot
import dev.valcode.ide.termux.TerminalSpan
import dev.valcode.ide.termux.TermuxEnvironmentCheck
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.ValCodeThemeTokens
import dev.valcode.ide.ui.workbench.TerminalTabState

@Composable
fun TerminalPanelView(
    agentStatus: CoreAgentStatus,
    termuxEnv: TermuxEnvironmentCheck,
    ptyChannelId: Int?,
    ptyExitCode: Int?,
    terminalTabs: List<TerminalTabState>,
    snapshot: TerminalSnapshot,
    isConnecting: Boolean,
    setupCommand: String?,
    errorMessage: String? = null,
    onConnectTermux: () -> Unit,
    onDisconnectTermux: () -> Unit,
    onRequestPermission: () -> Unit,
    onCopySetupCommand: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onProbeTools: () -> Unit,
    onSelectTerminalTab: (Int) -> Unit,
    onNewTerminalTab: () -> Unit,
    onCloseTerminalTab: (Int) -> Unit,
    onClearBuffer: () -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onSendInterrupt: () -> Unit,
    onResizePty: (cols: Int, rows: Int) -> Unit,
    onTerminalFocusChanged: (Boolean) -> Unit,
    onCopyOutput: ((String) -> Unit)? = null,
    onPasteClipboard: (() -> String)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = ValCodeTheme.colors

    if (!agentStatus.connected) {
        TermuxSetupWizardCard(
            termuxEnv = termuxEnv,
            isConnecting = isConnecting,
            setupCommand = setupCommand,
            errorMessage = errorMessage,
            onConnectTermux = onConnectTermux,
            onRequestPermission = onRequestPermission,
            onCopySetupCommand = onCopySetupCommand,
            onOpenTermuxApp = onOpenTermuxApp,
            onOpenBatterySettings = onOpenBatterySettings,
            modifier = modifier,
        )
        return
    }

    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    var lineInput by remember { mutableStateOf("") }
    var viewportFocused by remember { mutableStateOf(false) }
    var inputFocused by remember { mutableStateOf(false) }

    val cellMetrics = remember(measurer) {
        measurer.measure(
            text = AnnotatedString("M"),
            style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp),
        )
    }

    // Emoji, ideogramas e iconos salen de fuentes de respaldo cuyo avance no es múltiplo exacto
    // de la celda de JetBrains Mono: se mide cada glifo una vez y se corrige con letterSpacing para
    // que ocupe justo sus columnas y no desalinee el resto de la línea (tablas, htop, prompts).
    val clusterSpacing: (String, Int) -> TextUnit = remember(measurer, density) {
        val style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 13.sp)
        val cellAdvancePx = measurer.measure(AnnotatedString("M".repeat(20)), style)
            .multiParagraph.maxIntrinsicWidth / 20f
        val glyphAdvancePx = HashMap<String, Float>()
        val spacing: (String, Int) -> TextUnit = { glyph, columns ->
            val advance = glyphAdvancePx.getOrPut(glyph) {
                measurer.measure(AnnotatedString(glyph), style).multiParagraph.maxIntrinsicWidth
            }
            with(density) { (columns * cellAdvancePx - advance).toSp() }
        }
        spacing
    }

    // Igual que VS Code: la salida nueva solo arrastra al final si el usuario ya estaba abajo.
    // Si subió a leer el historial se queda ahí hasta que vuelva a bajar o escriba algo.
    var stickToBottom by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collect { (scrolling, canScrollForward) ->
                if (scrolling) stickToBottom = !canScrollForward
            }
    }
    LaunchedEffect(snapshot.revision, snapshot.lines.size, stickToBottom) {
        if (stickToBottom && snapshot.lines.isNotEmpty()) {
            listState.scrollToItem((snapshot.lines.size - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.panelBg),
    ) {
        // Barra de herramientas + pestañas multi-sesión PTY con scroll horizontal para pestañas.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .background(colors.sideBarBg)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CodiconGlyph(Codicons.TERMINAL, tint = colors.statusBarRemoteBg, size = 13.sp)
            Text(
                text = if (isConnecting) {
                    "Reconectando con Termux…"
                } else {
                    "PID ${agentStatus.pid} · ${agentStatus.lastRttMs}ms"
                },
                color = if (isConnecting) colors.statusBarRemoteBg else colors.sideBarFg,
                fontSize = 10.sp,
                maxLines = 1,
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                terminalTabs.forEach { tab ->
                    val isSelected = tab.channelId == ptyChannelId
                    Row(
                        modifier = Modifier
                            .background(
                                if (isSelected) colors.tabActiveBg else colors.panelBg,
                                RoundedCornerShape(3.dp),
                            )
                            .border(
                                1.dp,
                                if (isSelected) colors.tabActiveBorderTop else colors.panelBorder,
                                RoundedCornerShape(3.dp),
                            )
                            .clickable { onSelectTerminalTab(tab.channelId) }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (tab.exitCode != null) "${tab.label} [${tab.exitCode}]" else tab.label,
                            color = if (isSelected) colors.tabActiveFg else colors.tabInactiveFg,
                            fontSize = 10.sp,
                            maxLines = 1,
                        )
                        if (terminalTabs.size > 1) {
                            Text(
                                text = "×",
                                color = colors.tabInactiveFg,
                                fontSize = 11.sp,
                                modifier = Modifier.clickable { onCloseTerminalTab(tab.channelId) },
                            )
                        }
                    }
                }
                TerminalChipButton("+", colors.tabActiveBorderTop, colors.panelBorder, onNewTerminalTab)
                if (ptyExitCode != null || ptyChannelId == null) {
                    TerminalChipButton(
                        label = if (ptyExitCode != null) "Shell ($ptyExitCode) · Nueva" else "Nueva shell",
                        fg = colors.buttonFg,
                        bg = colors.buttonBg,
                        onClick = onNewTerminalTab,
                    )
                }
            }
            TerminalChipButton("Ctrl+C", colors.sideBarFg, colors.panelBorder, onSendInterrupt)
            TerminalChipButton("Tools", colors.sideBarFg, colors.panelBorder, onProbeTools)
            TerminalChipButton("Clear", colors.sideBarFg, colors.panelBorder, onClearBuffer)
            TerminalChipButton("Desconectar", colors.sideBarFg, colors.panelBorder, onDisconnectTermux)
        }

        // Viewport VT100/ANSI enfocado para teclado físico.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .border(
                    1.dp,
                    if (viewportFocused) colors.tabActiveBorderTop.copy(alpha = 0.5f) else Color.Transparent,
                )
                .focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    viewportFocused = focusState.hasFocus
                    onTerminalFocusChanged(viewportFocused || inputFocused)
                }
                .focusable()
                .clickable { runCatching { focusRequester.requestFocus() } }
                .onSizeChanged { size ->
                    val cellW = cellMetrics.size.width.coerceAtLeast(6)
                    val lineH = with(density) { 16.sp.toPx() }.toInt()
                        .coerceAtLeast(cellMetrics.size.height)
                        .coerceAtLeast(14)
                    val horizPad = with(density) { 16.dp.roundToPx() }
                    val vertPad = with(density) { 8.dp.roundToPx() }
                    val newCols = ((size.width - horizPad) / cellW).coerceIn(20, 300)
                    val newRows = ((size.height - vertPad) / lineH).coerceIn(4, 120)
                    onResizePty(newCols, newRows)
                }
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (
                        val action = mapTerminalKeyEvent(
                            event = keyEvent,
                            onCopy = { onCopyOutput?.invoke(snapshotPlainText(snapshot)) },
                            onPaste = { onPasteClipboard?.invoke() },
                            applicationCursorKeys = snapshot.applicationCursorKeys,
                            bracketedPaste = snapshot.bracketedPaste,
                        )
                    ) {
                        TerminalKeyAction.Pass -> false
                        TerminalKeyAction.Consumed -> true
                        is TerminalKeyAction.SendBytes -> {
                            stickToBottom = true
                            onSendPtyBytes(action.bytes)
                            true
                        }
                    }
                }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
            ) {
                items(snapshot.lines, key = { it.rowIndex }) { line ->
                    val showCursor = snapshot.cursorVisible && line.rowIndex == snapshot.cursorRow
                    val annotated = remember(
                        line,
                        showCursor,
                        if (showCursor) snapshot.cursorCol else -1,
                        colors,
                    ) {
                        buildTerminalLineAnnotatedString(
                            line = line,
                            cursorCol = snapshot.cursorCol,
                            showCursorOnLine = showCursor,
                            colors = colors,
                            clusterSpacing = clusterSpacing,
                        )
                    }
                    Text(
                        text = annotated,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        softWrap = false,
                    )
                }
            }
        }

        // Barra rápida para atajos táctiles / entrada por IME cuando no hay teclado físico.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(colors.titleBarBg)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TerminalChipButton("TAB", colors.sideBarFg, colors.panelBorder) { onSendPtyBytes(byteArrayOf(0x09)) }
            TerminalChipButton("ESC", colors.sideBarFg, colors.panelBorder) { onSendPtyBytes(byteArrayOf(0x1B)) }
            TerminalChipButton("↑", colors.sideBarFg, colors.panelBorder) {
                onSendPtyBytes(cursorKeySequence('A', snapshot.applicationCursorKeys))
            }
            TerminalChipButton("↓", colors.sideBarFg, colors.panelBorder) {
                onSendPtyBytes(cursorKeySequence('B', snapshot.applicationCursorKeys))
            }
            TerminalChipButton("Ctrl+D", colors.sideBarFg, colors.panelBorder) { onSendPtyBytes(byteArrayOf(0x04)) }

            BasicTextField(
                value = lineInput,
                onValueChange = { lineInput = it },
                singleLine = true,
                textStyle = TextStyle(
                    color = colors.editorFg,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                ),
                cursorBrush = SolidColor(colors.editorCursorFg),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        onSendPtyBytes((lineInput + "\r").toByteArray(Charsets.UTF_8))
                        lineInput = ""
                    },
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(24.dp)
                    .onFocusChanged { focusState ->
                        inputFocused = focusState.hasFocus
                        onTerminalFocusChanged(viewportFocused || inputFocused)
                    }
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when {
                            keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter -> {
                                onSendPtyBytes((lineInput + "\r").toByteArray(Charsets.UTF_8))
                                lineInput = ""
                                true
                            }
                            lineInput.isEmpty() && keyEvent.key == Key.DirectionUp -> {
                                onSendPtyBytes(cursorKeySequence('A', snapshot.applicationCursorKeys))
                                true
                            }
                            lineInput.isEmpty() && keyEvent.key == Key.DirectionDown -> {
                                onSendPtyBytes(cursorKeySequence('B', snapshot.applicationCursorKeys))
                                true
                            }
                            lineInput.isEmpty() && keyEvent.key == Key.Tab -> {
                                onSendPtyBytes(byteArrayOf(0x09))
                                true
                            }
                            else -> false
                        }
                    }
                    .background(colors.inputBg, RoundedCornerShape(3.dp))
                    .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                decorationBox = { inner ->
                    if (lineInput.isEmpty()) {
                        Text(
                            text = "Escribir comando y Enter...",
                            color = colors.sideBarFg.copy(alpha = 0.55f),
                            fontSize = 11.sp,
                            fontFamily = JetBrainsMonoFamily,
                        )
                    }
                    inner()
                },
            )
            TerminalChipButton("Enviar", colors.buttonFg, colors.buttonBg) {
                onSendPtyBytes((lineInput + "\r").toByteArray(Charsets.UTF_8))
                lineInput = ""
            }
        }
    }
}

@Composable
private fun TermuxSetupWizardCard(
    termuxEnv: TermuxEnvironmentCheck,
    isConnecting: Boolean,
    setupCommand: String?,
    errorMessage: String?,
    onConnectTermux: () -> Unit,
    onRequestPermission: () -> Unit,
    onCopySetupCommand: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ValCodeTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.panelBg)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CodiconGlyph(Codicons.REMOTE, tint = colors.statusBarRemoteBg, size = 16.sp)
            Text(
                text = "Asistente Nativo Termux ARM64 (0% PRoot · valcode-agent)",
                color = colors.editorFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (!errorMessage.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.errorFg.copy(alpha = 0.14f))
                    .border(1.dp, colors.errorFg.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Text(
                    text = errorMessage,
                    color = colors.editorFg,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                )
            }
        }

        val step1Text = if (termuxEnv.termuxInstalled) {
            "1. Termux detectado (v${termuxEnv.termuxVersionName ?: "?"})"
        } else {
            "1. Falta instalar Termux (F-Droid / GitHub >= 0.118)"
        }
        val step2Text = if (termuxEnv.hasRunCommandPermission) {
            "2. Permiso RUN_COMMAND concedido"
        } else {
            "2. Conceder permiso com.termux.permission.RUN_COMMAND"
        }

        Text(text = step1Text, color = colors.sideBarFg, fontSize = 12.sp)
        Text(text = step2Text, color = colors.sideBarFg, fontSize = 12.sp)
        Text(
            text = "3. Instalar ~/.local/bin/valcode-agent y activar allow-external-apps=true en Termux",
            color = colors.sideBarFg,
            fontSize = 12.sp,
        )
        Text(
            text = "Tip HyperOS: en Batería de Termux elige 'Sin restricciones' para evitar que se congele tras 5 s.",
            color = colors.tabInactiveFg,
            fontSize = 11.sp,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!termuxEnv.hasRunCommandPermission) {
                TerminalChipButton("Conceder permiso", colors.buttonFg, colors.buttonBg, onRequestPermission)
            }
            TerminalChipButton("Copiar comando (1 vez)", colors.sideBarFg, colors.panelBorder, onCopySetupCommand)
            if (termuxEnv.termuxInstalled) {
                TerminalChipButton("Abrir Termux", colors.sideBarFg, colors.panelBorder, onOpenTermuxApp)
            }
            TerminalChipButton("Batería HyperOS", colors.sideBarFg, colors.panelBorder, onOpenBatterySettings)
            TerminalChipButton(
                if (isConnecting) "Conectando..." else "Conectar valcode-agent",
                colors.buttonFg,
                colors.buttonBg,
                onConnectTermux,
            )
        }

        if (!setupCommand.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.inputBg)
                    .border(1.dp, colors.panelBorder, RoundedCornerShape(4.dp))
                    .padding(8.dp),
            ) {
                Text(
                    text = "Copiado al portapapeles (pega una sola vez en Termux):\n$setupCommand",
                    color = colors.editorFg.copy(alpha = 0.88f),
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    maxLines = 6,
                )
            }
        }
    }
}

@Composable
private fun TerminalChipButton(
    label: String,
    fg: Color,
    bg: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .background(bg.copy(alpha = 0.28f), RoundedCornerShape(3.dp))
            .border(1.dp, bg, RoundedCornerShape(3.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = fg, fontSize = 11.sp, maxLines = 1)
    }
}

private fun snapshotPlainText(snapshot: TerminalSnapshot): String {
    val rows = snapshot.lines.map { line ->
        line.spans.joinToString("") { it.text }.trimEnd()
    }.toMutableList()
    while (rows.size > 1 && rows.last().isEmpty()) {
        rows.removeAt(rows.lastIndex)
    }
    return rows.joinToString("\n")
}

private fun buildTerminalLineAnnotatedString(
    line: TerminalLineSnapshot,
    cursorCol: Int,
    showCursorOnLine: Boolean,
    colors: ValCodeThemeTokens,
    clusterSpacing: ((String, Int) -> TextUnit)? = null,
): AnnotatedString = buildAnnotatedString {
    val defaultFg = colors.editorFg
    val cursorFg = colors.panelBg
    val cursorBg = colors.editorCursorFg

    fun resolveFg(argb: Int, dim: Boolean): Color {
        val base = when (argb) {
            AnsiTerminalBuffer.DEFAULT_FG -> defaultFg
            AnsiTerminalBuffer.DEFAULT_BG -> colors.panelBg
            else -> Color(argb)
        }
        return if (dim) base.copy(alpha = 0.65f) else base
    }

    fun resolveBg(argb: Int): Color = when (argb) {
        AnsiTerminalBuffer.DEFAULT_BG -> Color.Unspecified
        AnsiTerminalBuffer.DEFAULT_FG -> defaultFg
        else -> Color(argb)
    }

    fun appendStyledSegment(
        span: TerminalSpan,
        text: String,
        isCursorCell: Boolean,
        letterSpacing: TextUnit = TextUnit.Unspecified,
    ) {
        val deco = when {
            span.underline && span.strikethrough -> TextDecoration.combine(
                listOf(TextDecoration.Underline, TextDecoration.LineThrough),
            )
            span.underline -> TextDecoration.Underline
            span.strikethrough -> TextDecoration.LineThrough
            else -> TextDecoration.None
        }
        pushStyle(
            SpanStyle(
                color = if (isCursorCell) cursorFg else resolveFg(span.fgArgb, span.dim),
                background = if (isCursorCell) cursorBg else resolveBg(span.bgArgb),
                fontWeight = if (span.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (span.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = deco,
                letterSpacing = letterSpacing,
            ),
        )
        append(text)
        pop()
    }

    if (line.spans.isEmpty()) {
        if (showCursorOnLine) {
            val pad = cursorCol.coerceIn(0, 399)
            if (pad > 0) append(" ".repeat(pad))
            pushStyle(SpanStyle(color = cursorFg, background = cursorBg))
            append(" ")
            pop()
        } else {
            append(" ")
        }
        return@buildAnnotatedString
    }

    var colOffset = 0
    var cursorDrawn = false
    for (span in line.spans) {
        if (span.isCluster) {
            // Una sola celda (emoji, ideograma…): se dibuja entera y ocupa justo span.columns.
            val endCol = colOffset + span.columns
            val isCursorCell = showCursorOnLine && !cursorDrawn && cursorCol in colOffset until endCol
            appendStyledSegment(
                span,
                span.text,
                isCursorCell,
                letterSpacing = clusterSpacing?.invoke(span.text, span.columns) ?: TextUnit.Unspecified,
            )
            if (isCursorCell) cursorDrawn = true
            colOffset = endCol
            continue
        }
        val text = span.text
        val endCol = colOffset + text.length
        if (showCursorOnLine && !cursorDrawn && cursorCol in colOffset until endCol) {
            val localIdx = cursorCol - colOffset
            if (localIdx > 0) {
                appendStyledSegment(span, text.substring(0, localIdx), isCursorCell = false)
            }
            appendStyledSegment(span, text.substring(localIdx, localIdx + 1), isCursorCell = true)
            if (localIdx + 1 < text.length) {
                appendStyledSegment(span, text.substring(localIdx + 1), isCursorCell = false)
            }
            cursorDrawn = true
        } else {
            appendStyledSegment(span, text, isCursorCell = false)
        }
        colOffset = endCol
    }

    if (showCursorOnLine && !cursorDrawn) {
        val pad = (cursorCol - colOffset).coerceIn(0, 399)
        if (pad > 0) append(" ".repeat(pad))
        pushStyle(SpanStyle(color = cursorFg, background = cursorBg))
        append(" ")
        pop()
    }
}

private sealed interface TerminalKeyAction {
    data object Pass : TerminalKeyAction
    data object Consumed : TerminalKeyAction
    data class SendBytes(val bytes: ByteArray) : TerminalKeyAction
}

/**
 * Flechas, Inicio y Fin: en modo DECCKM (`CSI ?1h`, lo activan vim, less, htop, nano…) se envían
 * como `ESC O x`; en modo normal, como `ESC [ x`. Igual que xterm y la terminal de VS Code.
 */
internal fun cursorKeySequence(final: Char, applicationCursorKeys: Boolean): ByteArray =
    (if (applicationCursorKeys) "\u001bO$final" else "\u001b[$final").toByteArray(Charsets.US_ASCII)

/**
 * Texto pegado. Con bracketed paste (`CSI ?2004h`, lo activan bash 5.1+, zsh, vim) se envuelve
 * para que la shell no ejecute cada línea al pegar; se quitan los delimitadores internos para
 * que un texto pegado no pueda cerrar el bloque antes de tiempo.
 */
internal fun pasteBytes(text: String, bracketedPaste: Boolean): ByteArray {
    val normalized = text.replace("\r\n", "\r").replace('\n', '\r')
    if (!bracketedPaste) return normalized.toByteArray(Charsets.UTF_8)
    val safe = normalized.replace("\u001b[200~", "").replace("\u001b[201~", "")
    return ("\u001b[200~" + safe + "\u001b[201~").toByteArray(Charsets.UTF_8)
}

private fun mapTerminalKeyEvent(
    event: KeyEvent,
    onCopy: () -> Unit,
    onPaste: () -> String?,
    applicationCursorKeys: Boolean = false,
    bracketedPaste: Boolean = false,
): TerminalKeyAction {
    val native = event.nativeKeyEvent
    if (event.isCtrlPressed && event.isShiftPressed) {
        when (event.key) {
            Key.C -> {
                onCopy()
                return TerminalKeyAction.Consumed
            }
            Key.V -> {
                val clip = onPaste().orEmpty()
                return if (clip.isEmpty()) {
                    TerminalKeyAction.Consumed
                } else {
                    TerminalKeyAction.SendBytes(pasteBytes(clip, bracketedPaste))
                }
            }
            else -> Unit
        }
    }
    if (event.isCtrlPressed) {
        val ctrlByte: ByteArray? = when (event.key) {
            Key.C -> byteArrayOf(0x03)
            Key.D -> byteArrayOf(0x04)
            Key.Z -> byteArrayOf(0x1A)
            Key.L -> byteArrayOf(0x0C)
            Key.Spacebar -> byteArrayOf(0x00)
            Key.LeftBracket -> byteArrayOf(0x1B)
            Key.Backslash -> byteArrayOf(0x1C)
            Key.RightBracket -> byteArrayOf(0x1D)
            Key.Slash -> byteArrayOf(0x1F)
            else -> {
                val u = native.getUnicodeChar(0)
                when (u) {
                    in 'a'.code..'z'.code -> byteArrayOf((u - 'a'.code + 1).toByte())
                    in 'A'.code..'Z'.code -> byteArrayOf((u - 'A'.code + 1).toByte())
                    else -> null
                }
            }
        }
        if (ctrlByte != null) return TerminalKeyAction.SendBytes(ctrlByte)
    }

    if (event.isAltPressed && !event.isCtrlPressed) {
        val meta = native.metaState and (AndroidKeyEvent.META_SHIFT_ON or AndroidKeyEvent.META_SHIFT_LEFT_ON or AndroidKeyEvent.META_SHIFT_RIGHT_ON)
        val u = native.getUnicodeChar(meta)
        if (u in 0x20..0x7E) {
            return TerminalKeyAction.SendBytes(byteArrayOf(0x1B, u.toByte()))
        }
    }

    val bytes = when (event.key) {
        Key.Enter, Key.NumPadEnter -> byteArrayOf('\r'.code.toByte())
        Key.Backspace -> byteArrayOf(0x7F)
        Key.Tab -> if (event.isShiftPressed) "\u001b[Z".toByteArray() else byteArrayOf('\t'.code.toByte())
        Key.Escape -> byteArrayOf(0x1B)
        Key.DirectionUp -> cursorKeySequence('A', applicationCursorKeys)
        Key.DirectionDown -> cursorKeySequence('B', applicationCursorKeys)
        Key.DirectionRight -> cursorKeySequence('C', applicationCursorKeys)
        Key.DirectionLeft -> cursorKeySequence('D', applicationCursorKeys)
        Key.MoveHome -> cursorKeySequence('H', applicationCursorKeys)
        Key.MoveEnd -> cursorKeySequence('F', applicationCursorKeys)
        Key.PageUp -> "\u001b[5~".toByteArray()
        Key.PageDown -> "\u001b[6~".toByteArray()
        Key.Delete -> "\u001b[3~".toByteArray()
        else -> {
            val ch = native.unicodeChar
            if (ch > 0 && (ch and KeyCharacterMap.COMBINING_ACCENT) == 0) {
                String(Character.toChars(ch)).toByteArray(Charsets.UTF_8)
            } else {
                null
            }
        }
    }
    return if (bytes != null) TerminalKeyAction.SendBytes(bytes) else TerminalKeyAction.Pass
}
