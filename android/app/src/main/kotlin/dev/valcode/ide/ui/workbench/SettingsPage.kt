package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import dev.valcode.ide.bridge.CoreSetting
import dev.valcode.ide.bridge.CoreSettingKind
import dev.valcode.ide.bridge.CoreSettingOption
import dev.valcode.ide.bridge.CoreSettingValue
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.selectionOutline
import dev.valcode.ide.ui.icons.iconThemeLabel
import dev.valcode.ide.ui.uniqueKeys
import dev.valcode.ide.ui.overlays.wordMatches
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * La configuración como pestaña: buscador, ámbito (usuario o proyecto) y un control por ajuste.
 * Cada cambio se escribe en su `settings.json` al momento.
 */
@Composable
internal fun SettingsPage(
    settings: List<CoreSetting>,
    /** Si esa extensión tiene un programa y la persona no quiso ejecutarlo. */
    isStopped: (extensionId: String) -> Boolean,
    touch: Boolean,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    /** Lo que hay que buscar, si alguien vino a por algo concreto. */
    wanted: String?,
    onWantedShown: () -> Unit,
    onChange: (key: String, value: CoreSettingValue?, inWorkspace: Boolean) -> Unit,
    onOpenJson: (inWorkspace: Boolean) -> Unit,
) {
    val colors = ValCodeTheme.colors
    var query by rememberSaveable { mutableStateOf("") }
    var inWorkspace by rememberSaveable { mutableStateOf(false) }
    val shown = remember(settings, query, inWorkspace) { settings.filter { it.matches(query, inWorkspace) } }
    val keys = remember(shown) { uniqueKeys(shown) { it.key } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Buscar otra cosa empieza desde arriba; volver a la pestaña, no: sigue donde estaba.
    LaunchedEffect(Unit) { snapshotFlow { query }.drop(1).collect { list.scrollToItem(0) } }
    LaunchedEffect(wanted) {
        if (wanted != null) {
            query = wanted
            onWantedShown()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val showIndex = maxWidth >= 640.dp
        Column(Modifier.widthIn(max = 1100.dp).fillMaxSize().padding(horizontal = if (showIndex) 24.dp else 12.dp)) {
            Spacer(Modifier.height(12.dp))
            SearchField(query, shown.size, touch, takeFocus, onFocusTaken, onChange = { query = it })
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                UnderlinedTab(t("Usuario"), !inWorkspace, touch) { inWorkspace = false }
                UnderlinedTab(t("Área de trabajo"), inWorkspace, touch) { inWorkspace = true }
                Spacer(Modifier.weight(1f))
                IconAction(Codicons.GO_TO_FILE, t("Abrir configuración (JSON)"), if (touch) 40.dp else 24.dp) { onOpenJson(inWorkspace) }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.widgetBorder))
            Row(Modifier.fillMaxSize()) {
                if (showIndex) {
                    val places = remember(shown) { shown.distinctBy { it.place } }
                    val current = shown.getOrNull(list.firstVisibleItemIndex)?.place
                    val firstExtension = places.firstOrNull { it.extensionId.isNotEmpty() }
                    Column(Modifier.width(180.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = 12.dp, end = 12.dp)) {
                        places.forEach { first ->
                            if (first === firstExtension) {
                                Text(
                                    t("Extensiones"),
                                    color = colors.tabInactiveFg,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = if (touch) 9.dp else 3.dp),
                                )
                            }
                            val isCurrent = first.place == current
                            Text(
                                text = first.group,
                                color = if (isCurrent) colors.editorFg else colors.tabInactiveFg,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(3.dp))
                                    .clickable { scope.launch { list.scrollToItem(shown.indexOfFirst { it.place == first.place }) } }
                                    .padding(start = if (first.extensionId.isEmpty()) 8.dp else 20.dp, end = 8.dp)
                                    .padding(vertical = if (touch) 9.dp else 3.dp),
                            )
                        }
                    }
                }
                LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxHeight()) {
                    itemsIndexed(shown, key = { index, _ -> keys[index] }) { index, setting ->
                        val before = shown.getOrNull(index - 1)
                        if (setting.place != before?.place) {
                            Text(
                                text = setting.group,
                                color = colors.editorFg,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 14.dp, top = 16.dp, bottom = 6.dp),
                            )
                            if (setting.extensionId.isNotEmpty() && isStopped(setting.extensionId)) {
                                Text(
                                    t("Esta extensión está instalada, pero su programa no se ejecuta. Mientras tanto, estos valores solo llegan a los servidores de lenguaje."),
                                    color = colors.tabInactiveFg,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    modifier = Modifier.padding(start = 14.dp, bottom = 6.dp),
                                )
                            }
                        }
                        if (setting.section.isNotEmpty() && (setting.section != before?.section || setting.place != before.place)) {
                            Text(
                                text = setting.section,
                                color = colors.editorFg,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 4.dp),
                            )
                        }
                        SettingRow(setting, inWorkspace, touch, onOpenJson = { onOpenJson(inWorkspace) }) { onChange(setting.key, it, inWorkspace) }
                    }
                    if (shown.isEmpty()) {
                        item {
                            Text(
                                t("No se encontraron configuraciones"),
                                color = colors.tabInactiveFg,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    count: Int,
    touch: Boolean,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onChange: (String) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(takeFocus) {
        if (takeFocus) {
            focus.requestFocus()
            onFocusTaken()
        }
    }
    FieldBox(Modifier.fillMaxWidth(), touch) {
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(t("Buscar en la configuración"), color = colors.tabInactiveFg, fontSize = 13.sp, maxLines = 1)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
                cursorBrush = SolidColor(colors.editorCursorFg),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .semantics { contentDescription = t("Buscar en la configuración") },
            )
        }
        if (query.isNotBlank()) {
            Text(
                text = if (count == 1) t("1 configuración encontrada") else t("{0} configuraciones encontradas", count),
                color = colors.tabInactiveFg,
                fontSize = 11.sp,
                maxLines = 1,
            )
            IconAction(Codicons.CLOSE, t("Borrar búsqueda"), if (touch) 32.dp else 20.dp) { onChange("") }
        }
    }
}

@Composable
private fun FieldBox(modifier: Modifier, touch: Boolean, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val colors = ValCodeTheme.colors
    Row(
        modifier = modifier
            .height(if (touch) 40.dp else 28.dp)
            .background(colors.inputBg, RoundedCornerShape(3.dp))
            .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

@Composable
internal fun UnderlinedTab(label: String, isSelected: Boolean, touch: Boolean, size: TextUnit = 13.sp, onSelect: () -> Unit) {
    val colors = ValCodeTheme.colors
    Column(
        Modifier
            .width(IntrinsicSize.Max)
            .clickable(role = Role.Tab, onClick = onSelect)
            .padding(horizontal = 8.dp),
    ) {
        Text(
            text = label,
            color = if (isSelected) colors.editorFg else colors.tabInactiveFg,
            fontSize = size,
            maxLines = 1,
            modifier = Modifier.padding(vertical = if (touch) 11.dp else 5.dp),
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(if (isSelected) colors.editorFg else Color.Transparent))
    }
}

@Composable
private fun SettingRow(
    setting: CoreSetting,
    inWorkspace: Boolean,
    touch: Boolean,
    onOpenJson: () -> Unit,
    onChange: (CoreSettingValue?) -> Unit,
) {
    val colors = ValCodeTheme.colors
    val hover = remember { MutableInteractionSource() }
    val isHovered by hover.collectIsHoveredAsState()
    val value = setting.valueIn(inWorkspace)
    val isModified = setting.writtenIn(inWorkspace) != null
    Row(
        Modifier
            .fillMaxWidth()
            .hoverable(hover)
            .background(if (isHovered) colors.listHoverBg else Color.Transparent, RoundedCornerShape(4.dp))
            .height(IntrinsicSize.Min)
            .padding(vertical = 8.dp),
    ) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(if (isModified) colors.focusBorder else Color.Transparent))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SettingTitle(setting, inWorkspace)
            if (setting.deprecation.isNotEmpty()) Text(setting.deprecation, color = colors.warningFg, fontSize = 12.sp, lineHeight = 16.sp)
            when (val kind = setting.kind) {
                CoreSettingKind.Toggle -> {
                    val isOn = (value as? CoreSettingValue.Toggle)?.on == true
                    Row(
                        Modifier
                            .clickable(role = Role.Checkbox) { onChange(CoreSettingValue.Toggle(!isOn)) }
                            .padding(vertical = if (touch) 6.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier
                                .size(18.dp)
                                .background(colors.inputBg, RoundedCornerShape(3.dp))
                                .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
                                .semantics { contentDescription = if (isOn) t("Activado") else t("Desactivado") },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isOn) CodiconGlyph(Codicons.CHECK, colors.inputFg, size = 14.sp)
                        }
                        Description(setting.description)
                    }
                }
                is CoreSettingKind.Number -> {
                    Description(setting.description)
                    NumberField(value as? CoreSettingValue.Number, kind, canBeEmpty = setting.defaultValue !is CoreSettingValue.Number, touch, onChange)
                }
                CoreSettingKind.Text -> {
                    Description(setting.description)
                    TextField((value as? CoreSettingValue.Text)?.value.orEmpty(), touch) { onChange(CoreSettingValue.Text(it)) }
                }
                CoreSettingKind.Patterns -> {
                    Description(setting.description)
                    PatternsField(setting, inWorkspace, touch, onChange)
                }
                CoreSettingKind.Json -> {
                    Description(setting.description)
                    Text(
                        t("Editar en settings.json"),
                        color = colors.textLinkFg,
                        fontSize = 13.sp,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onOpenJson).padding(vertical = if (touch) 8.dp else 1.dp),
                    )
                }
                is CoreSettingKind.Choice -> {
                    Description(setting.description)
                    ChoiceField(setting.key, (value as? CoreSettingValue.Text)?.value.orEmpty(), kind.options, touch) {
                        onChange(CoreSettingValue.Text(it))
                    }
                }
            }
        }
        SettingMenuButton(setting, value, isModified, isVisible = touch || isHovered, touch = touch, onReset = { onChange(null) })
    }
}

@Composable
private fun SettingTitle(setting: CoreSetting, inWorkspace: Boolean) {
    val colors = ValCodeTheme.colors
    val (category, name) = remember(setting.key) { settingTitle(setting.key) }
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = colors.sideBarFg)) { append("$category: ") }
            withStyle(SpanStyle(color = colors.editorFg, fontWeight = FontWeight.SemiBold)) { append(name) }
            if (setting.writtenIn(!inWorkspace) != null) {
                val other = if (inWorkspace) t("Usuario") else t("Área de trabajo")
                withStyle(SpanStyle(color = colors.tabInactiveFg, fontStyle = FontStyle.Italic, fontSize = 12.sp)) {
                    append(if (setting.writtenIn(inWorkspace) != null) t("  (También modificado en: {0})", other) else t("  (Modificado en: {0})", other))
                }
            }
        },
        fontSize = 13.sp,
    )
}

@Composable
private fun Description(text: String) {
    if (text.isNotEmpty()) Text(text, color = ValCodeTheme.colors.sideBarFg, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
private fun NumberField(
    value: CoreSettingValue.Number?,
    kind: CoreSettingKind.Number,
    canBeEmpty: Boolean,
    touch: Boolean,
    onChange: (CoreSettingValue?) -> Unit,
) {
    val colors = ValCodeTheme.colors
    var text by remember { mutableStateOf(value?.toString().orEmpty()) }
    LaunchedEffect(value) { if (text.trim().toDoubleOrNull() != value?.value) text = value?.toString().orEmpty() }
    val problem = numberProblem(text, kind, canBeEmpty)
    FieldBox(Modifier.width(200.dp), touch) {
        BasicTextField(
            value = text,
            onValueChange = {
                text = it
                val next = it.trim().toDoubleOrNull()
                if (numberProblem(it, kind, canBeEmpty) == null && next != value?.value) onChange(next?.let(CoreSettingValue::Number))
            },
            singleLine = true,
            textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
            cursorBrush = SolidColor(colors.editorCursorFg),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
    }
    if (problem != null) Text(problem, color = colors.errorFg, fontSize = 12.sp)
}

/** Qué le pasa a lo escrito, si no sirve. */
internal fun numberProblem(text: String, kind: CoreSettingKind.Number, canBeEmpty: Boolean): String? {
    if (text.isBlank() && canBeEmpty) return null
    val number = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return t("Se espera un número")
    return when {
        kind.isInteger && number % 1.0 != 0.0 -> t("Se espera un número entero")
        kind.min != null && number < kind.min -> t("El valor debe ser mayor o igual que {0}", CoreSettingValue.Number(kind.min))
        kind.max != null && number > kind.max -> t("El valor debe ser menor o igual que {0}", CoreSettingValue.Number(kind.max))
        else -> null
    }
}

/** Se guarda al hacer una pausa o al salir: escribir el archivo con cada letra sería demasiado. */
@Composable
private fun TextField(value: String, touch: Boolean, onChange: (String) -> Unit) {
    val colors = ValCodeTheme.colors
    var text by remember { mutableStateOf(value) }
    var saved by remember { mutableStateOf(value) }
    if (value != saved) {
        // Cambió por otro lado.
        saved = value
        text = value
    }
    fun save() {
        if (text == saved) return
        saved = text
        onChange(text)
    }
    LaunchedEffect(text) {
        delay(TEXT_PAUSE_MS)
        save()
    }
    val saveNow by rememberUpdatedState(::save)
    DisposableEffect(Unit) { onDispose { saveNow() } }
    FieldBox(Modifier.widthIn(max = 420.dp).fillMaxWidth(), touch) {
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
            cursorBrush = SolidColor(colors.editorCursorFg),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.weight(1f),
        )
    }
}

/** Los globs que valen, cada uno con su botón para quitarlo, y un campo para añadir otro. */
@Composable
private fun PatternsField(setting: CoreSetting, inWorkspace: Boolean, touch: Boolean, onChange: (CoreSettingValue?) -> Unit) {
    val colors = ValCodeTheme.colors
    val shown = remember(setting, inWorkspace) { setting.patternsIn(inWorkspace) }
    var text by rememberSaveable(setting.key, inWorkspace) { mutableStateOf("") }
    val button = if (touch) 40.dp else 22.dp
    fun add() {
        val glob = text.trim()
        if (glob.isEmpty()) return
        text = ""
        onChange(setting.withPattern(glob, isOn = true, inWorkspace))
    }
    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (touch) 0.dp else 2.dp)) {
        shown.forEach { (glob, condition) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = buildAnnotatedString {
                        append(glob)
                        if (condition != null) withStyle(SpanStyle(colors.tabInactiveFg, 12.sp)) { append(t("   si existe {0}", condition)) }
                    },
                    color = colors.editorFg,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                IconAction(Codicons.CLOSE, t("Quitar {0}", glob), button) { onChange(setting.withPattern(glob, isOn = false, inWorkspace)) }
            }
        }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            FieldBox(Modifier.weight(1f), touch) {
                Box(Modifier.weight(1f)) {
                    if (text.isEmpty()) Text(t("Agregar patrón, como **/*.pyc"), color = colors.tabInactiveFg, fontSize = 13.sp, maxLines = 1)
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
                        cursorBrush = SolidColor(colors.editorCursorFg),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { add() }),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = t("Patrón nuevo") },
                    )
                }
            }
            IconAction(Codicons.ADD, t("Agregar patrón"), button) { add() }
        }
    }
}

@Composable
private fun ChoiceField(key: String, value: String, options: List<CoreSettingOption>, touch: Boolean, onPick: (String) -> Unit) {
    val colors = ValCodeTheme.colors
    fun labelOf(id: String): String = if (key == "workbench.iconTheme") iconThemeLabel(id) else id
    var isOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                .height(if (touch) 40.dp else 26.dp)
                .background(colors.inputBg, RoundedCornerShape(3.dp))
                .border(1.dp, if (isOpen) colors.focusBorder else colors.inputBorder, RoundedCornerShape(3.dp))
                .clickable(role = Role.DropdownList) { isOpen = true }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(labelOf(value), color = colors.inputFg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            CodiconGlyph(Codicons.CHEVRON_DOWN, colors.inputFg, size = 14.sp)
        }
        if (isOpen) {
            Popup(onDismissRequest = { isOpen = false }, properties = PopupProperties(focusable = true)) {
                Column(
                    Modifier
                        .closesWithEscape { isOpen = false }
                        .width(320.dp)
                        .shadow(6.dp, RoundedCornerShape(4.dp))
                        .background(colors.quickInputBg)
                        .border(1.dp, colors.focusBorder, RoundedCornerShape(4.dp))
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    options.forEach { option ->
                        val isCurrent = option.value == value
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(if (isCurrent) colors.listActiveSelectionBg else Color.Transparent)
                                .selectionOutline(isCurrent, colors)
                                .clickable {
                                    isOpen = false
                                    if (!isCurrent) onPick(option.value)
                                }
                                .padding(horizontal = 8.dp, vertical = if (touch) 9.dp else 4.dp),
                        ) {
                            val fg = if (isCurrent) colors.listActiveSelectionFg else colors.sideBarFg
                            Text(labelOf(option.value), color = fg, fontSize = 13.sp)
                            if (option.description.isNotEmpty()) {
                                Text(option.description, color = fg.copy(alpha = 0.7f), fontSize = 11.5.sp, lineHeight = 15.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingMenuButton(
    setting: CoreSetting,
    value: CoreSettingValue?,
    isModified: Boolean,
    isVisible: Boolean,
    touch: Boolean,
    onReset: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var isOpen by remember { mutableStateOf(false) }
    val size = if (touch) 36.dp else 24.dp
    Box(Modifier.size(size)) {
        if (isVisible || isOpen) IconAction(Codicons.SETTINGS_GEAR, t("Más acciones de {0}", setting.key), size) { isOpen = true }
        if (isOpen) {
            val entries = listOf(
                TopMenuEntry.Action(t("Restablecer configuración"), enabled = isModified, onClick = onReset),
                TopMenuEntry.Divider,
                TopMenuEntry.Action(t("Copiar id. de configuración")) { clipboard.setText(AnnotatedString(setting.key)) },
                TopMenuEntry.Action(t("Copiar configuración como JSON")) {
                    clipboard.setText(AnnotatedString("${JSONObject.quote(setting.key)}: ${value?.toJson() ?: "null"}"))
                },
            )
            PointerMenu(Offset.Zero, entries, touch) { isOpen = false }
        }
    }
}

private fun CoreSettingValue.toJson(): String = if (this is CoreSettingValue.Text) JSONObject.quote(value) else toString()

/** Su grupo en la página: dos extensiones pueden llamarse igual. */
private val CoreSetting.place: String get() = "$extensionId/$group"

/** Lo escrito en ese `settings.json`, si lo hay. */
internal fun CoreSetting.writtenIn(workspace: Boolean): CoreSettingValue? = if (workspace) workspaceValue else userValue

/** Lo que vale vista desde ese ámbito. */
internal fun CoreSetting.valueIn(workspace: Boolean): CoreSettingValue? =
    (if (workspace) workspaceValue else null) ?: userValue ?: defaultValue

/** Los globs que valen desde ese ámbito y, si dependen de otro archivo, de cuál. */
internal fun CoreSetting.patternsIn(workspace: Boolean): List<Pair<String, String?>> {
    val all = LinkedHashMap<String, Any>()
    listOfNotNull(defaultValue, userValue, workspaceValue.takeIf { workspace }).forEach { layer ->
        val patterns = layer.toPatterns()
        patterns.keys().asSequence().sorted().forEach { all[it] = patterns.get(it) }
    }
    return all.filterValues(::hidesSomething).map { (glob, value) -> glob to (value as? JSONObject)?.getString("when") }
}

/** Lo que hay que escribir en ese ámbito para que [glob] valga o no. Null si ya no hace falta decir nada. */
internal fun CoreSetting.withPattern(glob: String, isOn: Boolean, workspace: Boolean): CoreSettingValue? {
    val below = copy(userValue = userValue.takeIf { workspace }, workspaceValue = null).patternsIn(workspace = false)
    val own = writtenIn(workspace).toPatterns()
    own.remove(glob)
    if (isOn != below.any { it.first == glob }) own.put(glob, isOn)
    return if (own.length() == 0) null else CoreSettingValue.Json(own.toString())
}

private fun CoreSettingValue?.toPatterns(): JSONObject =
    runCatching { JSONObject((this as CoreSettingValue.Json).text) }.getOrDefault(JSONObject())

private fun hidesSomething(value: Any): Boolean = value == true || (value as? JSONObject)?.has("when") == true

private const val TEXT_PAUSE_MS = 700L
private val EXTENSION_FILTER = Regex("@ext:(\\S*)")

/**
 * Busca por palabras en el título, la clave, la descripción y las opciones; `@modified` deja solo lo
 * cambiado y `@ext:editor.nombre`, lo de esa extensión.
 */
internal fun CoreSetting.matches(query: String, inWorkspace: Boolean): Boolean {
    val extension = EXTENSION_FILTER.find(query)?.groupValues?.get(1)
    if (extension != null && !extensionId.equals(extension, ignoreCase = true)) return false
    val rest = query.replace(EXTENSION_FILTER, "")
    val words = rest.replace("@modified", "")
    if (words != rest && writtenIn(inWorkspace) == null) return false
    val (category, name) = settingTitle(key)
    val options = (kind as? CoreSettingKind.Choice)?.options.orEmpty().joinToString(" ") { it.value }
    return wordMatches("$category $name $key $group $description $options", words) != null
}

/** Los nombres que no se escriben solo con la inicial en mayúscula, como en VS Code. */
private val OWN_SPELLING = mapOf(
    "typescript" to "TypeScript",
    "javascript" to "JavaScript",
    "github" to "GitHub",
    "powershell" to "PowerShell",
    "css" to "CSS",
    "html" to "HTML",
    "scss" to "SCSS",
    "less" to "LESS",
    "json" to "JSON",
    "php" to "PHP",
)

/** `editor.minimap.enabled` → «Editor › Minimap» y «Enabled», como lo titula VS Code en todos los idiomas. */
internal fun settingTitle(key: String): Pair<String, String> {
    val words = key.split('.').map { part ->
        OWN_SPELLING[part] ?: part.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replaceFirstChar { it.uppercase() }
    }
    return words.dropLast(1).joinToString(" › ") to words.last()
}
