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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.icons.iconThemeLabel
import dev.valcode.ide.ui.overlays.wordMatches
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * La configuración como pestaña: buscador, ámbito (usuario o proyecto) y un control por ajuste.
 * Cada cambio se escribe en su `settings.json` al momento.
 */
@Composable
internal fun SettingsPage(
    settings: List<CoreSetting>,
    touch: Boolean,
    hasWorkspaceFile: Boolean,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onChange: (key: String, value: CoreSettingValue?, inWorkspace: Boolean) -> Unit,
    onOpenJson: (inWorkspace: Boolean) -> Unit,
) {
    val colors = ValCodeTheme.colors
    var query by rememberSaveable { mutableStateOf("") }
    var wantsWorkspace by rememberSaveable { mutableStateOf(false) }
    val inWorkspace = wantsWorkspace && hasWorkspaceFile
    val shown = remember(settings, query, inWorkspace) { settings.filter { it.matches(query, inWorkspace) } }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(query) { list.scrollToItem(0) }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val showIndex = maxWidth >= 640.dp
        Column(Modifier.widthIn(max = 1100.dp).fillMaxSize().padding(horizontal = if (showIndex) 24.dp else 12.dp)) {
            Spacer(Modifier.height(12.dp))
            SearchField(query, shown.size, touch, takeFocus, onFocusTaken, onChange = { query = it })
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                UnderlinedTab("Usuario", !inWorkspace, touch) { wantsWorkspace = false }
                if (hasWorkspaceFile) UnderlinedTab("Área de trabajo", inWorkspace, touch) { wantsWorkspace = true }
                Spacer(Modifier.weight(1f))
                IconAction(Codicons.GO_TO_FILE, "Abrir configuración (JSON)", if (touch) 40.dp else 24.dp) { onOpenJson(inWorkspace) }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.widgetBorder))
            Row(Modifier.fillMaxSize()) {
                if (showIndex) {
                    val groups = shown.map { it.group }.distinct()
                    val current = shown.getOrNull(list.firstVisibleItemIndex)?.group
                    Column(Modifier.width(180.dp).padding(top = 12.dp, end = 12.dp)) {
                        groups.forEach { group ->
                            Text(
                                text = group,
                                color = if (group == current) colors.editorFg else colors.tabInactiveFg,
                                fontWeight = if (group == current) FontWeight.SemiBold else FontWeight.Normal,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(3.dp))
                                    .clickable { scope.launch { list.animateScrollToItem(shown.indexOfFirst { it.group == group }) } }
                                    .padding(horizontal = 8.dp, vertical = if (touch) 9.dp else 3.dp),
                            )
                        }
                    }
                }
                LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxHeight()) {
                    itemsIndexed(shown, key = { _, it -> it.key }) { index, setting ->
                        if (setting.group != shown.getOrNull(index - 1)?.group) {
                            Text(
                                text = setting.group,
                                color = colors.editorFg,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 14.dp, top = 16.dp, bottom = 6.dp),
                            )
                        }
                        SettingRow(setting, inWorkspace, touch) { onChange(setting.key, it, inWorkspace) }
                    }
                    if (shown.isEmpty()) {
                        item {
                            Text(
                                "No se encontraron configuraciones",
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
            if (query.isEmpty()) Text("Buscar en la configuración", color = colors.tabInactiveFg, fontSize = 13.sp, maxLines = 1)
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
                    .semantics { contentDescription = "Buscar en la configuración" },
            )
        }
        if (query.isNotBlank()) {
            Text(
                text = if (count == 1) "1 configuración encontrada" else "$count configuraciones encontradas",
                color = colors.tabInactiveFg,
                fontSize = 11.sp,
                maxLines = 1,
            )
            IconAction(Codicons.CLOSE, "Borrar búsqueda", if (touch) 32.dp else 20.dp) { onChange("") }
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
private fun SettingRow(setting: CoreSetting, inWorkspace: Boolean, touch: Boolean, onChange: (CoreSettingValue?) -> Unit) {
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
                                .semantics { contentDescription = if (isOn) "Activado" else "Desactivado" },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isOn) CodiconGlyph(Codicons.CHECK, colors.inputFg, size = 14.sp)
                        }
                        Description(setting.description)
                    }
                }
                is CoreSettingKind.Number -> {
                    Description(setting.description)
                    NumberField(value as? CoreSettingValue.Number, kind, touch, onChange)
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
                val other = if (inWorkspace) "Usuario" else "Área de trabajo"
                withStyle(SpanStyle(color = colors.tabInactiveFg, fontStyle = FontStyle.Italic, fontSize = 12.sp)) {
                    append(if (setting.writtenIn(inWorkspace) != null) "  (También modificado en: $other)" else "  (Modificado en: $other)")
                }
            }
        },
        fontSize = 13.sp,
    )
}

@Composable
private fun Description(text: String) {
    Text(text, color = ValCodeTheme.colors.sideBarFg, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
private fun NumberField(
    value: CoreSettingValue.Number?,
    kind: CoreSettingKind.Number,
    touch: Boolean,
    onChange: (CoreSettingValue) -> Unit,
) {
    val colors = ValCodeTheme.colors
    var text by remember { mutableStateOf(value?.toString().orEmpty()) }
    LaunchedEffect(value) { if (text.trim().toDoubleOrNull() != value?.value) text = value?.toString().orEmpty() }
    val number = text.trim().toDoubleOrNull()
    val problem = when {
        number == null -> "Se espera un número"
        number < kind.min -> "El valor debe ser mayor o igual que ${kind.min}"
        number > kind.max -> "El valor debe ser menor o igual que ${kind.max}"
        else -> null
    }
    FieldBox(Modifier.width(200.dp), touch) {
        BasicTextField(
            value = text,
            onValueChange = {
                text = it
                val next = it.trim().toDoubleOrNull()
                if (next != null && next >= kind.min && next <= kind.max && next != value?.value) onChange(CoreSettingValue.Number(next))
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
        if (isVisible || isOpen) IconAction(Codicons.SETTINGS_GEAR, "Más acciones de ${setting.key}", size) { isOpen = true }
        if (isOpen) {
            val entries = listOf(
                TopMenuEntry.Action("Restablecer configuración", enabled = isModified, onClick = onReset),
                TopMenuEntry.Divider,
                TopMenuEntry.Action("Copiar id. de configuración") { clipboard.setText(AnnotatedString(setting.key)) },
                TopMenuEntry.Action("Copiar configuración como JSON") {
                    clipboard.setText(AnnotatedString("${JSONObject.quote(setting.key)}: ${value?.toJson() ?: "null"}"))
                },
            )
            PointerMenu(Offset.Zero, entries, touch) { isOpen = false }
        }
    }
}

private fun CoreSettingValue.toJson(): String = if (this is CoreSettingValue.Text) JSONObject.quote(value) else toString()

/** Lo escrito en ese `settings.json`, si lo hay. */
internal fun CoreSetting.writtenIn(workspace: Boolean): CoreSettingValue? = if (workspace) workspaceValue else userValue

/** Lo que vale vista desde ese ámbito. */
internal fun CoreSetting.valueIn(workspace: Boolean): CoreSettingValue? =
    (if (workspace) workspaceValue else null) ?: userValue ?: defaultValue

/** Busca por palabras en el título, la clave, la descripción y las opciones; `@modified` deja solo lo cambiado. */
internal fun CoreSetting.matches(query: String, inWorkspace: Boolean): Boolean {
    val words = query.replace("@modified", "")
    if (words != query && writtenIn(inWorkspace) == null) return false
    val (category, name) = settingTitle(key)
    val options = (kind as? CoreSettingKind.Choice)?.options.orEmpty().joinToString(" ") { it.value }
    return wordMatches("$category $name $key $description $options", words) != null
}

/** `editor.minimap.enabled` → «Editor › Minimap» y «Enabled», como lo titula VS Code en todos los idiomas. */
internal fun settingTitle(key: String): Pair<String, String> {
    val words = key.split('.').map { part ->
        part.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replaceFirstChar { it.uppercase() }
    }
    return words.dropLast(1).joinToString(" › ") to words.last()
}
