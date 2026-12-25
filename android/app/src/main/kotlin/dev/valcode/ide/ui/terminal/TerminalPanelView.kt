package dev.valcode.ide.ui.terminal

import android.view.KeyCharacterMap
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.valcode.ide.bridge.CoreAgentStatus
import dev.valcode.ide.bridge.CoreTerminalLine
import dev.valcode.ide.bridge.CoreTerminalSpan
import dev.valcode.ide.l10n.t
import dev.valcode.ide.termux.TermuxEnvironmentCheck
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.ValCodeThemeTokens
import dev.valcode.ide.theme.selectionOutline
import dev.valcode.ide.ui.workbench.IconAction
import dev.valcode.ide.ui.workbench.MenuButton
import dev.valcode.ide.ui.workbench.TerminalTabState
import dev.valcode.ide.ui.workbench.TopMenuEntry

@Composable
fun TerminalPanelView(
    agentStatus: CoreAgentStatus,
    termuxEnv: TermuxEnvironmentCheck,
    ptyChannelId: Int?,
    terminalTabs: List<TerminalTabState>,
    snapshot: TerminalSnapshot,
    isConnecting: Boolean,
    setupCommand: String?,
    errorMessage: String? = null,
    onConnectTermux: () -> Unit,
    onRequestPermission: () -> Unit,
    onCopySetupCommand: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onSelectTerminalTab: (Int) -> Unit,
    showTermuxSetup: Boolean,
    onShowTermuxSetup: (Boolean) -> Unit,
    onCloseTerminalTab: (Int) -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onResizePty: (cols: Int, rows: Int) -> Unit,
    onTerminalFocusChanged: (Boolean) -> Unit,
    onCopyOutput: ((String) -> Unit)? = null,
    onPasteClipboard: (() -> String)? = null,
    touch: Boolean = false,
    showToolbar: Boolean = true,
    /** Los botones de la terminal, si no están en la cabecera del panel. */
    toolbar: (@Composable () -> Unit)? = null,
    takeFocus: Boolean = false,
    onFocusTaken: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (takeFocus && showTermuxSetup && !agentStatus.connected) {
        // El asistente no tiene dónde escribir.
        LaunchedEffect(Unit) { onFocusTaken() }
    }
    CompositionLocalProvider(LocalTouchChips provides touch) {
        TerminalPanelContent(
            agentStatus, termuxEnv, ptyChannelId, terminalTabs, snapshot, isConnecting,
            setupCommand, errorMessage, onConnectTermux, onRequestPermission,
            onCopySetupCommand, onOpenTermuxApp, onOpenBatterySettings,
            onSelectTerminalTab, showTermuxSetup, onShowTermuxSetup, onCloseTerminalTab,
            onSendPtyBytes, onResizePty, onTerminalFocusChanged, onCopyOutput,
            onPasteClipboard, touch, showToolbar, toolbar, takeFocus, onFocusTaken, modifier,
        )
    }
}

/** Lo que hacen los botones de la terminal. */
class TerminalActions(
    val new: () -> Unit,
    val newLocal: () -> Unit,
    /** Cierra la terminal a la vista y lo que haya dentro. */
    val kill: () -> Unit,
    val clear: () -> Unit,
    val probeTools: () -> Unit,
    val connectTermux: () -> Unit,
    val disconnectTermux: () -> Unit,
)

/** Los botones de VS Code: nueva, qué shell, terminar y más. */
@Composable
internal fun TerminalToolbar(isTermuxConnected: Boolean, isConnecting: Boolean, hasTerminal: Boolean, touch: Boolean, actions: TerminalActions) {
    val size = if (touch) 38.dp else 24.dp
    val tint = ValCodeTheme.colors.sideBarFg
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconAction(Codicons.ADD, t("Nueva terminal"), size, tint, actions.new)
        MenuButton(Codicons.CHEVRON_DOWN, t("Iniciar perfil..."), if (touch) 30.dp else 18.dp, touch) {
            listOf(
                if (isTermuxConnected) {
                    TopMenuEntry.Action("Termux (bash)", onClick = actions.new)
                } else {
                    TopMenuEntry.Action(t("Conectar Termux..."), enabled = !isConnecting, onClick = actions.connectTermux)
                },
                TopMenuEntry.Action(t("Shell de Android (sh)"), onClick = actions.newLocal),
            )
        }
        if (hasTerminal) IconAction(Codicons.TRASH, t("Terminar terminal"), size, tint, actions.kill)
        MenuButton(Codicons.ELLIPSIS, t("Vistas y más acciones..."), size, touch) {
            buildList {
                add(TopMenuEntry.Action(t("Borrar terminal"), enabled = hasTerminal, onClick = actions.clear))
                add(TopMenuEntry.Divider)
                if (isTermuxConnected) {
                    add(TopMenuEntry.Action(t("Detectar herramientas de Termux"), onClick = actions.probeTools))
                    add(TopMenuEntry.Action(t("Desconectar Termux"), onClick = actions.disconnectTermux))
                } else {
                    add(TopMenuEntry.Action(t("Conectar Termux..."), enabled = !isConnecting, onClick = actions.connectTermux))
                }
            }
        }
    }
}

@Composable
private fun TerminalTab(tab: TerminalTabState, isSelected: Boolean, canClose: Boolean, touch: Boolean, onSelect: () -> Unit, onClose: () -> Unit) {
    val colors = ValCodeTheme.colors
    val fg = if (isSelected) colors.listActiveSelectionFg else colors.tabInactiveFg
    Row(
        modifier = Modifier
            .height(if (touch) 34.dp else 22.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (isSelected) colors.listActiveSelectionBg else Color.Transparent)
            .selectionOutline(isSelected, colors, RoundedCornerShape(4.dp))
            .clickable(role = Role.Tab, onClick = onSelect)
            .semantics { selected = isSelected }
            .padding(start = if (touch) 10.dp else 6.dp, end = if (canClose) 0.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CodiconGlyph(if (tab.isLocal) Codicons.TERMINAL else Codicons.TERMINAL_BASH, fg, size = 14.sp)
        Text(
            text = if (tab.exitCode != null) "${tab.label} [${tab.exitCode}]" else tab.label,
            color = fg,
            fontSize = 12.sp,
            maxLines = 1,
        )
        if (canClose) IconAction(Codicons.CLOSE, t("Terminar {0}", tab.label), if (touch) 32.dp else 20.dp, fg, onClose)
    }
}

/** Botones de la terminal con tamaño para el dedo. */
private val LocalTouchChips = staticCompositionLocalOf { false }

@Composable
private fun TerminalPanelContent(
    agentStatus: CoreAgentStatus,
    termuxEnv: TermuxEnvironmentCheck,
    ptyChannelId: Int?,
    terminalTabs: List<TerminalTabState>,
    snapshot: TerminalSnapshot,
    isConnecting: Boolean,
    setupCommand: String?,
    errorMessage: String?,
    onConnectTermux: () -> Unit,
    onRequestPermission: () -> Unit,
    onCopySetupCommand: () -> Unit,
    onOpenTermuxApp: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onSelectTerminalTab: (Int) -> Unit,
    showTermuxSetup: Boolean,
    onShowTermuxSetup: (Boolean) -> Unit,
    onCloseTerminalTab: (Int) -> Unit,
    onSendPtyBytes: (ByteArray) -> Unit,
    onResizePty: (cols: Int, rows: Int) -> Unit,
    onTerminalFocusChanged: (Boolean) -> Unit,
    onCopyOutput: ((String) -> Unit)?,
    onPasteClipboard: (() -> String)?,
    touch: Boolean,
    showToolbar: Boolean,
    toolbar: (@Composable () -> Unit)?,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    modifier: Modifier,
) {
    val colors = ValCodeTheme.colors

    if (showTermuxSetup && !agentStatus.connected) {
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
            onBack = { onShowTermuxSetup(false) },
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
    var ctrlArmed by remember { mutableStateOf(false) }
    var imeView by remember { mutableStateOf<TerminalImeView?>(null) }

    // Quien abre o cambia de terminal va a escribir en ella. El teclado en pantalla se queda como
    // estaba: abrirlo taparía la salida a quien solo quiere mirarla.
    LaunchedEffect(takeFocus, imeView) {
        if (!takeFocus || (touch && imeView == null)) return@LaunchedEffect
        if (touch) imeView?.requestFocus() else runCatching { focusRequester.requestFocus() }
        onFocusTaken()
    }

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
        // Como en VS Code, una sola terminal no necesita pestaña. Los botones van en la cabecera del
        // panel si caben; si no, aquí.
        if (showToolbar && (terminalTabs.size > 1 || isConnecting || toolbar != null)) Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (touch) 40.dp else 28.dp)
                .padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).fillMaxHeight().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                terminalTabs.forEach { tab ->
                    TerminalTab(
                        tab = tab,
                        isSelected = tab.channelId == ptyChannelId,
                        canClose = terminalTabs.size > 1,
                        touch = touch,
                        onSelect = { onSelectTerminalTab(tab.channelId) },
                        onClose = { onCloseTerminalTab(tab.channelId) },
                    )
                }
                if (isConnecting) {
                    Text(t("Conectando con Termux…"), color = colors.tabInactiveFg, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp))
                }
            }
            toolbar?.invoke()
        }

        // Viewport VT100/ANSI enfocado para teclado físico.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.terminalBg)
                .border(
                    1.dp,
                    if (viewportFocused) colors.focusBorder.copy(alpha = 0.5f) else Color.Transparent,
                )
                .focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    viewportFocused = focusState.hasFocus
                    onTerminalFocusChanged(viewportFocused || inputFocused)
                }
                // Antes de `focusable`: más adentro no recibe las teclas del nodo con foco.
                .onPreviewKeyEvent { keyEvent ->
                    // En modo táctil las teclas las atiende TerminalImeView.
                    if (keyEvent.type != KeyEventType.KeyDown || inputFocused) return@onPreviewKeyEvent false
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
                .focusable(enabled = !touch)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    val ime = imeView
                    if (touch && ime != null) ime.showKeyboard() else runCatching { focusRequester.requestFocus() }
                }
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
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            if (touch) {
                AndroidView(
                    factory = { ctx ->
                        TerminalImeView(ctx).also { view ->
                            imeView = view
                            view.setOnFocusChangeListener { _, focused ->
                                inputFocused = focused
                                onTerminalFocusChanged(focused || viewportFocused)
                            }
                        }
                    },
                    update = { view ->
                        view.onText = { text ->
                            stickToBottom = true
                            onSendPtyBytes(softKeyBytes(text, ctrlArmed))
                            ctrlArmed = false
                        }
                        view.onKey = { native ->
                            val typed = native.unicodeChar
                            val bytes = if (ctrlArmed && typed > 0) {
                                softKeyBytes(String(Character.toChars(typed)), ctrl = true)
                            } else {
                                val action = mapTerminalKeyEvent(
                                    event = KeyEvent(native),
                                    onCopy = { onCopyOutput?.invoke(snapshotPlainText(snapshot)) },
                                    onPaste = { onPasteClipboard?.invoke() },
                                    applicationCursorKeys = snapshot.applicationCursorKeys,
                                    bracketedPaste = snapshot.bracketedPaste,
                                )
                                (action as? TerminalKeyAction.SendBytes)?.bytes
                            }
                            if (bytes != null) {
                                stickToBottom = true
                                ctrlArmed = false
                                onSendPtyBytes(bytes)
                            }
                            bytes != null
                        }
                    },
                    onRelease = {
                        imeView = null
                        onTerminalFocusChanged(false)
                    },
                    modifier = Modifier.size(1.dp),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
            ) {
                items(snapshot.lines, key = { it.index }) { line ->
                    val showCursor = snapshot.cursorVisible && line.index == snapshot.cursorIndex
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

        if (touch) {
            // Con el foco en el editor manda su propia barra: dos filas de teclas no caben.
            if (inputFocused || viewportFocused) TouchKeyRow(
                snapshot = snapshot,
                ctrlArmed = ctrlArmed,
                onToggleCtrl = {
                    ctrlArmed = !ctrlArmed
                    imeView?.showKeyboard()
                },
                onSend = { bytes ->
                    stickToBottom = true
                    ctrlArmed = false
                    onSendPtyBytes(bytes)
                },
                onPaste = {
                    onPasteClipboard?.invoke()?.takeIf { it.isNotEmpty() }
                        ?.let { onSendPtyBytes(pasteBytes(it, snapshot.bracketedPaste)) }
                },
                onCopy = { onCopyOutput?.invoke(snapshotPlainText(snapshot)) },
                onShowKeyboard = { imeView?.showKeyboard() },
            )
            return@Column
        }

        // Entrada por líneas, para el modo de escritorio.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .background(colors.titleBarBg)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TerminalChipButton("TAB", colors.sideBarFg, colors.widgetBorder) { onSendPtyBytes(byteArrayOf(0x09)) }
            TerminalChipButton("ESC", colors.sideBarFg, colors.widgetBorder) { onSendPtyBytes(byteArrayOf(0x1B)) }
            TerminalChipButton("↑", colors.sideBarFg, colors.widgetBorder) {
                onSendPtyBytes(cursorKeySequence('A', snapshot.applicationCursorKeys))
            }
            TerminalChipButton("↓", colors.sideBarFg, colors.widgetBorder) {
                onSendPtyBytes(cursorKeySequence('B', snapshot.applicationCursorKeys))
            }
            TerminalChipButton("Ctrl+D", colors.sideBarFg, colors.widgetBorder) { onSendPtyBytes(byteArrayOf(0x04)) }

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
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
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
                            text = t("Escribir comando y Enter..."),
                            color = colors.sideBarFg.copy(alpha = 0.55f),
                            fontSize = 11.sp,
                            fontFamily = JetBrainsMonoFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                },
            )
            TerminalChipButton(t("Enviar"), colors.buttonFg, colors.buttonBg, isMain = true) {
                onSendPtyBytes((lineInput + "\r").toByteArray(Charsets.UTF_8))
                lineInput = ""
            }
        }
    }
}

/** Teclas que el teclado en pantalla no tiene. Ctrl queda armado para la siguiente letra. */
@Composable
private fun TouchKeyRow(
    snapshot: TerminalSnapshot,
    ctrlArmed: Boolean,
    onToggleCtrl: () -> Unit,
    onSend: (ByteArray) -> Unit,
    onPaste: () -> Unit,
    onCopy: () -> Unit,
    onShowKeyboard: () -> Unit,
) {
    val colors = ValCodeTheme.colors
    val fg = colors.sideBarFg
    val bg = colors.widgetBorder
    fun arrow(final: Char) = onSend(cursorKeySequence(final, snapshot.applicationCursorKeys))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(colors.titleBarBg)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TerminalChipButton("ESC", fg, bg) { onSend(byteArrayOf(0x1B)) }
        TerminalChipButton("TAB", fg, bg) { onSend(byteArrayOf(0x09)) }
        TerminalChipButton(
            "CTRL",
            if (ctrlArmed) colors.buttonFg else fg,
            if (ctrlArmed) colors.buttonBg else bg,
            isMain = ctrlArmed,
            onClick = onToggleCtrl,
        )
        TerminalChipButton("^C", fg, bg, t("Interrumpir (Ctrl+C)")) { onSend(byteArrayOf(0x03)) }
        TerminalChipButton("↑", fg, bg) { arrow('A') }
        TerminalChipButton("↓", fg, bg) { arrow('B') }
        TerminalChipButton("←", fg, bg) { arrow('D') }
        TerminalChipButton("→", fg, bg) { arrow('C') }
        listOf("/", "-", "|", "~").forEach { symbol ->
            TerminalChipButton(symbol, fg, bg) { onSend(symbol.toByteArray()) }
        }
        IconAction(Codicons.PASTE, t("Pegar"), 38.dp, fg, onPaste)
        IconAction(Codicons.COPY, t("Copiar la salida"), 38.dp, fg, onCopy)
        IconAction(Codicons.KEYBOARD, t("Mostrar el teclado"), 38.dp, fg, onShowKeyboard)
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    onBack: () -> Unit,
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
                text = t("Usar también Termux"),
                color = colors.editorFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            TerminalChipButton(t("Volver a la terminal"), colors.sideBarFg, colors.widgetBorder, onClick = onBack)
        }
        Text(
            text = t("La terminal integrada trae los comandos de Android. Termux añade git, Python, Node, compiladores y servidores de lenguaje."),
            color = colors.sideBarFg,
            fontSize = 12.sp,
        )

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
            t("1. Termux detectado (v{0})", termuxEnv.termuxVersionName ?: "?")
        } else {
            t("1. Falta instalar Termux (F-Droid / GitHub >= 0.118)")
        }
        val step2Text = if (termuxEnv.hasRunCommandPermission) {
            t("2. Permiso RUN_COMMAND concedido")
        } else {
            t("2. Conceder permiso com.termux.permission.RUN_COMMAND")
        }

        Text(text = step1Text, color = colors.sideBarFg, fontSize = 12.sp)
        Text(text = step2Text, color = colors.sideBarFg, fontSize = 12.sp)
        Text(
            text = t("3. Instalar ~/.local/bin/valcode-agent y activar allow-external-apps=true en Termux"),
            color = colors.sideBarFg,
            fontSize = 12.sp,
        )
        Text(
            text = t("Si Termux se congela en segundo plano, pon su batería en 'Sin restricciones'. En HyperOS, One UI y similares suele hacer falta."),
            color = colors.tabInactiveFg,
            fontSize = 11.sp,
        )

        // En varias líneas: "Conectar" es el último y no debe quedar escondido a la derecha.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!termuxEnv.hasRunCommandPermission) {
                TerminalChipButton(t("Conceder permiso"), colors.buttonFg, colors.buttonBg, isMain = true, onClick = onRequestPermission)
            }
            TerminalChipButton(t("Copiar comando (1 vez)"), colors.sideBarFg, colors.widgetBorder, onClick = onCopySetupCommand)
            if (termuxEnv.termuxInstalled) {
                TerminalChipButton(t("Abrir Termux"), colors.sideBarFg, colors.widgetBorder, onClick = onOpenTermuxApp)
            }
            TerminalChipButton(t("Ajustes de batería"), colors.sideBarFg, colors.widgetBorder, onClick = onOpenBatterySettings)
            TerminalChipButton(
                if (isConnecting) t("Conectando...") else t("Conectar valcode-agent"),
                colors.buttonFg,
                colors.buttonBg,
                isMain = true,
                onClick = onConnectTermux,
            )
        }

        if (!setupCommand.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.inputBg)
                    .border(1.dp, colors.widgetBorder, RoundedCornerShape(4.dp))
                    .padding(8.dp),
            ) {
                Text(
                    text = t("Copiado al portapapeles (pega una sola vez en Termux):\n{0}", setupCommand),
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
    /** Para quien no ve la pantalla, si [label] no se entiende al leerlo. */
    description: String? = null,
    isMain: Boolean = false,
    onClick: () -> Unit,
) {
    val touch = LocalTouchChips.current
    val colors = ValCodeTheme.colors
    Box(
        modifier = Modifier
            .then(if (touch) Modifier.height(34.dp).widthIn(min = 40.dp) else Modifier)
            // La letra de un botón solo se lee sobre su fondo entero.
            .background(if (isMain) bg else bg.copy(alpha = 0.28f), RoundedCornerShape(3.dp))
            .border(1.dp, if (colors.isHighContrast) colors.contrastBorder else bg, RoundedCornerShape(3.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (description != null) contentDescription = description }
            .padding(horizontal = if (touch) 10.dp else 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = fg, fontSize = if (touch) 12.5.sp else 11.sp, maxLines = 1)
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
    line: CoreTerminalLine,
    cursorCol: Int,
    showCursorOnLine: Boolean,
    colors: ValCodeThemeTokens,
    clusterSpacing: ((String, Int) -> TextUnit)? = null,
): AnnotatedString = buildAnnotatedString {
    val cursorFg = colors.terminalCursorFg
    val cursorBg = colors.terminalCursorBg

    fun colorOf(span: CoreTerminalSpan, text: String): Color {
        val color = Color(colors.terminal.foregroundOf(span.fgArgb, span.bgArgb, span.bold, span.dim, text))
        return if (span.dim) color.copy(alpha = 0.5f) else color
    }

    fun appendStyledSegment(
        span: CoreTerminalSpan,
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
                color = if (isCursorCell) cursorFg else colorOf(span, text),
                background = if (isCursorCell) cursorBg else colors.terminal.backgroundOf(span.bgArgb)?.let(::Color) ?: Color.Unspecified,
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
