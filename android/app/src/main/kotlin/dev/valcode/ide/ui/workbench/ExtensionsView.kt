package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreWasmPlugin
import dev.valcode.ide.l10n.t
import dev.valcode.ide.l10n.tLater
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.theme.buttonSurface
import dev.valcode.ide.ui.icons.RemoteImageState
import dev.valcode.ide.ui.icons.rememberRemoteImage
import java.util.Locale

private val FILTERS = listOf(
    tLater("Instaladas") to "@installed ",
    tLater("Temas") to "@category:themes ",
    tLater("Lenguajes de programación") to "@category:\"programming languages\" ",
    tLater("Fragmentos de código") to "@category:snippets ",
)

/** Buscador arriba y, sin buscar nada, lo instalado y lo popular en secciones que se pliegan. */
@Composable
internal fun ExtensionsView(state: WorkbenchUiState, touch: Boolean, actions: ExtensionActions, onFocusTaken: () -> Unit) {
    val colors = ValCodeTheme.colors
    val extensions = state.extensions
    val query = remember(extensions.query) { ExtensionQuery.parse(extensions.query) }
    var closed by rememberSaveable { mutableStateOf(setOf(WASM, SERVERS)) }
    LaunchedEffect(Unit) { if (extensions.popular.isEmpty()) actions.loadPopular() }

    fun LazyListScope.section(title: String, count: Int?, content: LazyListScope.() -> Unit) {
        val isOpen = title !in closed
        item(key = title) {
            SideBarSectionHeader(t(title), isOpen, touch, onToggle = { closed = if (isOpen) closed + title else closed - title }) {
                if (count != null) CountBadge(count)
            }
        }
        if (isOpen) content()
    }

    Column(Modifier.fillMaxSize()) {
        ExtensionSearchField(extensions.query, touch, state.pendingFocus == FocusTarget.EXTENSION_SEARCH, onFocusTaken, actions.search)
        LazyColumn(Modifier.fillMaxSize()) {
            if (extensions.query.isBlank()) {
                section(tLater("Instalado"), extensions.installed.size) {
                    if (extensions.installed.isEmpty()) note(t("Todavía no hay extensiones instaladas."))
                    extensionRows("installed", extensions.installedItems(), extensions, touch, actions)
                }
                val recommended = extensions.storeItems(extensions.recommended).filter { it.installed == null }
                if (recommended.isNotEmpty()) {
                    section(tLater("Recomendado"), null) {
                        extensionRows("recommended", recommended, extensions, touch, actions)
                    }
                }
                section(tLater("Popular"), null) {
                    storeStatus(extensions, extensions.popular, actions.loadPopular)
                    extensionRows("popular", extensions.storeItems(extensions.popular), extensions, touch, actions)
                }
                section(WASM, state.wasmPlugins.size) {
                    items(state.wasmPlugins, key = { "wasm:${it.id}" }) { WasmRow(it, touch, actions) }
                }
                section(SERVERS, null) {
                    val servers = state.languages.filter { it.lspCommand != null }
                    items(servers, key = { "server:${it.id}" }) { language ->
                        ServerRow(language, state.detectedToolPaths[language.lspCommand] != null, touch, actions)
                    }
                }
            } else if (query.onlyInstalled) {
                val found = extensions.installedItems(query.words)
                if (found.isEmpty()) note(t("No se encontraron extensiones."))
                extensionRows("installed", found, extensions, touch, actions)
            } else {
                storeStatus(extensions, extensions.results) { actions.search(extensions.query) }
                extensionRows("results", extensions.storeItems(extensions.results), extensions, touch, actions)
            }
        }
    }
}

private val WASM = tLater("Complementos WASM")
private val SERVERS = tLater("Servidores de lenguaje")

private fun LazyListScope.note(text: String) = item {
    Text(text, color = ValCodeTheme.colors.tabInactiveFg, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
}

private fun LazyListScope.storeStatus(extensions: ExtensionsState, shown: List<*>, onRetry: () -> Unit) {
    when {
        extensions.isLoading && shown.isEmpty() -> note(t("Consultando Open VSX..."))
        extensions.error != null && !extensions.isLoading -> item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(extensions.error, color = ValCodeTheme.colors.sideBarFg, fontSize = 13.sp)
                SmallButton(t("Reintentar"), touch = false, onClick = onRetry)
            }
        }
        shown.isEmpty() && !extensions.isLoading -> note(t("No se encontraron extensiones."))
    }
}

private fun LazyListScope.extensionRows(
    group: String,
    found: List<ExtensionItem>,
    extensions: ExtensionsState,
    touch: Boolean,
    actions: ExtensionActions,
) = items(found, key = { "$group:${it.id}" }) { item ->
    ExtensionRow(item, isBusy = extensions.busyId == item.id, canInstall = extensions.busyId == null, touch, actions)
}

@Composable
private fun ExtensionSearchField(query: String, touch: Boolean, takeFocus: Boolean, onFocusTaken: () -> Unit, onChange: (String) -> Unit) {
    val colors = ValCodeTheme.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(takeFocus) {
        if (takeFocus) {
            focus.requestFocus()
            onFocusTaken()
        }
    }
    Row(
        Modifier
            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 8.dp)
            .fillMaxWidth()
            .height(if (touch) 40.dp else 28.dp)
            .background(colors.inputBg, RoundedCornerShape(3.dp))
            .border(1.dp, colors.inputBorder, RoundedCornerShape(3.dp))
            .padding(start = 8.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(t("Buscar extensiones en Open VSX"), color = colors.tabInactiveFg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.inputFg, fontSize = 13.sp),
                cursorBrush = SolidColor(colors.editorCursorFg),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = t("Buscar extensiones") },
            )
        }
        val size = if (touch) 34.dp else 22.dp
        if (query.isNotEmpty()) IconAction(Codicons.CLOSE, t("Borrar búsqueda"), size) { onChange("") }
        MenuButton(Codicons.FILTER, t("Filtrar extensiones..."), size, touch) {
            FILTERS.map { (label, filter) -> TopMenuEntry.Action(t(label)) { onChange(filter) } }
        }
    }
}

/** Un icono que abre un menú; las entradas se piden al abrirlo. */
@Composable
internal fun MenuButton(glyph: String, description: String, size: Dp, touch: Boolean, entries: () -> List<TopMenuEntry>) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconAction(glyph, description, size) { isOpen = true }
        if (isOpen) PointerMenu(Offset.Zero, entries(), touch) { isOpen = false }
    }
}

@Composable
internal fun ExtensionsMoreButton(touch: Boolean, actions: ExtensionActions) {
    MenuButton(Codicons.ELLIPSIS, t("Vistas y más acciones..."), if (touch) 34.dp else 22.dp, touch) {
        listOf(
            TopMenuEntry.Action(t("Actualizar"), onClick = actions.loadPopular),
            TopMenuEntry.Divider,
            TopMenuEntry.Action(t("Instalar desde VSIX..."), onClick = actions.importVsix),
            TopMenuEntry.Action(t("Instalar complemento WASM..."), onClick = actions.installWasm),
            TopMenuEntry.Divider,
            TopMenuEntry.Action(t("Detectar servidores de lenguaje en Termux"), onClick = actions.probeTools),
        )
    }
}

@Composable
private fun ExtensionRow(item: ExtensionItem, isBusy: Boolean, canInstall: Boolean, touch: Boolean, actions: ExtensionActions) {
    val colors = ValCodeTheme.colors
    val hover = remember { MutableInteractionSource() }
    val isHovered by hover.collectIsHoveredAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .hoverable(hover)
            .background(if (isHovered) colors.listHoverBg else Color.Transparent)
            .clickable { actions.open(item.id) }
            .padding(start = 16.dp, end = if (touch) 6.dp else 12.dp, top = 9.dp, bottom = if (touch) 6.dp else 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ExtensionIcon(item, 42.dp)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = item.name,
                    color = colors.sideBarFg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (item.installed == null && item.store != null) {
                    IconCount(Codicons.CLOUD_DOWNLOAD, shortCount(item.store.downloadCount), colors.tabInactiveFg)
                    item.store.averageRating?.let { IconCount(Codicons.STAR_FULL, ratingText(it), colors.tabInactiveFg) }
                }
            }
            Text(item.description, color = colors.sideBarFg, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.height(if (touch) 36.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.publisher, color = colors.tabInactiveFg, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (item.store?.verified == true) {
                        CodiconGlyph(Codicons.VERIFIED, colors.textLinkFg, Modifier.padding(start = 4.dp), size = 12.sp)
                    }
                }
                when {
                    isBusy -> Text(t("Un momento..."), color = colors.tabInactiveFg, fontSize = 12.sp)
                    item.installed != null -> InstalledMenu(item.installed, touch, actions)
                    else -> SmallButton(t("Instalar"), touch, isEnabled = canInstall) { actions.install(item) }
                }
            }
        }
    }
}

@Composable
internal fun InstalledMenu(installed: CoreInstalledExtension, touch: Boolean, actions: ExtensionActions) {
    val clipboard = LocalClipboardManager.current
    MenuButton(Codicons.SETTINGS_GEAR, t("Administrar {0}", installed.name), if (touch) 34.dp else 22.dp, touch) {
        buildList {
            if (installed.themes.isNotEmpty()) add(TopMenuEntry.Action(t("Establecer tema de color")) { actions.pickTheme(installed) })
            if (installed.iconThemes.isNotEmpty()) {
                add(TopMenuEntry.Action(t("Establecer tema de icono de archivo")) { actions.pickIconTheme(installed) })
            }
            if (isNotEmpty()) add(TopMenuEntry.Divider)
            if (installed.hasProgram) {
                val label = if (installed.isTrusted) t("Dejar de ejecutar") else t("Confiar y ejecutar")
                add(TopMenuEntry.Action(label) { actions.trust(installed, !installed.isTrusted) })
            }
            add(TopMenuEntry.Action(t("Desinstalar")) { actions.uninstall(installed) })
            add(TopMenuEntry.Divider)
            if (installed.hasSettings) add(TopMenuEntry.Action(t("Configuración de la extensión")) { actions.openSettings(installed.id) })
            add(TopMenuEntry.Action(t("Copiar id. de la extensión")) { clipboard.setText(AnnotatedString(installed.id)) })
        }
    }
}

@Composable
internal fun ExtensionIcon(item: ExtensionItem, size: Dp) {
    val colors = ValCodeTheme.colors
    val state by rememberRemoteImage(item.icon)
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        when (val image = state) {
            is RemoteImageState.Ready -> Image(image.image.bitmap, contentDescription = null, modifier = Modifier.fillMaxSize())
            RemoteImageState.Failed -> CodiconGlyph(Codicons.EXTENSIONS, colors.tabInactiveFg, size = (size.value * 0.75f).sp)
            RemoteImageState.Loading -> Unit
        }
    }
}

@Composable
internal fun IconCount(glyph: String, text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        CodiconGlyph(glyph, color, size = 12.sp)
        Text(text, color = color, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
internal fun SmallButton(label: String, touch: Boolean, isEnabled: Boolean = true, onClick: () -> Unit) {
    val colors = ValCodeTheme.colors
    Box(
        Modifier
            .clip(RoundedCornerShape(3.dp))
            .buttonSurface(colors, RoundedCornerShape(3.dp), strength = if (isEnabled) 1f else 0.4f)
            .clickable(enabled = isEnabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (touch) 14.dp else 8.dp, vertical = if (touch) 8.dp else 2.dp),
    ) {
        Text(label, color = if (isEnabled) colors.buttonFg else colors.buttonFg.copy(alpha = 0.6f), fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun CountBadge(count: Int) {
    val colors = ValCodeTheme.colors
    Box(Modifier.background(colors.tabInactiveFg.copy(alpha = 0.3f), RoundedCornerShape(9.dp)).padding(horizontal = 6.dp, vertical = 1.dp)) {
        Text("$count", color = colors.sideBarFg, fontSize = 11.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WasmRow(plugin: CoreWasmPlugin, touch: Boolean, actions: ExtensionActions) {
    val colors = ValCodeTheme.colors
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(plugin.name, color = colors.sideBarFg, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (!plugin.isBuiltin) {
                MenuButton(Codicons.SETTINGS_GEAR, t("Administrar {0}", plugin.name), if (touch) 34.dp else 22.dp, touch) {
                    listOf(TopMenuEntry.Action(t("Desinstalar")) { actions.uninstallWasm(plugin.id) })
                }
            }
        }
        Text(plugin.description, color = colors.sideBarFg, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            plugin.commands.forEach { command ->
                SmallButton(command.title.removePrefix("WASM: "), touch) { actions.runWasm(plugin.id, command.id) }
            }
        }
    }
}

@Composable
private fun ServerRow(language: CoreLanguage, isFound: Boolean, touch: Boolean, actions: ExtensionActions) {
    val colors = ValCodeTheme.colors
    Row(
        Modifier.fillMaxWidth().height(if (touch) 48.dp else 36.dp).padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(language.name, color = colors.sideBarFg, fontSize = 13.sp, maxLines = 1)
            Text(language.lspCommand.orEmpty(), color = colors.tabInactiveFg, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        val install = language.termuxInstall
        if (isFound) {
            CodiconGlyph(Codicons.CHECK, colors.editorGutterAddedBg, Modifier.semantics { contentDescription = t("Encontrado") }, size = 14.sp)
        } else if (!install.isNullOrBlank()) {
            SmallButton(t("Instalar"), touch) { actions.installTool(install) }
        }
    }
}

internal fun shortCount(count: Long): String = when {
    count >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", count / 1_000_000.0)
    count >= 1_000 -> "${count / 1_000}K"
    else -> "$count"
}

internal fun ratingText(rating: Double): String = String.format(Locale.ROOT, "%.1f", rating).removeSuffix(".0")
