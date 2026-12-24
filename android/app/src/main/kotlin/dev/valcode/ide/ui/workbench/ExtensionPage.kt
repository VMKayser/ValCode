package dev.valcode.ide.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreContribution
import dev.valcode.ide.bridge.CoreContributionItem
import dev.valcode.ide.bridge.CoreExtensionBoard
import dev.valcode.ide.bridge.CoreExtensionDetails
import dev.valcode.ide.bridge.CoreMarkdownBlock
import dev.valcode.ide.l10n.t
import dev.valcode.ide.l10n.tLater
import dev.valcode.ide.marketplace.ExtensionPageContent
import dev.valcode.ide.theme.CodiconGlyph
import dev.valcode.ide.theme.Codicons
import dev.valcode.ide.theme.JetBrainsMonoFamily
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.markdown.MarkdownBlock
import java.io.File
import java.net.URI

private enum class ExtensionTab(private val text: String) {
    DETAILS(tLater("Detalles")),
    FEATURES(tLater("Características")),
    CHANGELOG(tLater("Registro de cambios")),
    ;

    val label get() = t(text)
}

/** La ficha de una extensión: qué es, qué aporta y qué de eso funciona en ValCode. */
@Composable
internal fun ExtensionPage(id: String, extensions: ExtensionsState, running: CoreExtensionBoard, isConnected: Boolean, touch: Boolean, actions: ExtensionActions) {
    val colors = ValCodeTheme.colors
    val item = remember(extensions, id) { extensions.item(id) }
    val page = extensions.pages[id]
    val content = (page as? ExtensionPageState.Ready)?.content
    var wanted by rememberSaveable(id) { mutableStateOf(ExtensionTab.DETAILS) }
    // Al instalarla se olvida lo leído de la tienda: ahora mandan sus archivos.
    LaunchedEffect(id, page == null) { if (page == null) actions.reload(id) }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val isWide = maxWidth >= 760.dp
        val side = if (isWide) 24.dp else 14.dp
        Column(Modifier.widthIn(max = 1100.dp).fillMaxSize()) {
            // Con el teclado abierto o en apaisado la cabecera se encoge para dejar sitio al texto.
            val program = item.installed?.takeIf { it.hasProgram && it.isTrusted }?.let { runningNote(it.id, running, isConnected) }
            Header(item, content?.details, program, isWide, extensions.busyId, touch, actions, Modifier.padding(start = side, end = side, top = 16.dp))
            val tabs = ExtensionTab.entries.filter {
                when (it) {
                    ExtensionTab.DETAILS -> true
                    ExtensionTab.FEATURES -> content?.details?.contributions?.isNotEmpty() == true
                    ExtensionTab.CHANGELOG -> content?.changelog?.isNotEmpty() == true
                }
            }
            val tab = wanted.takeIf { it in tabs } ?: ExtensionTab.DETAILS
            Row(Modifier.padding(horizontal = side - 8.dp).padding(top = 8.dp)) {
                tabs.forEach { UnderlinedTab(it.label.uppercase(), it == tab, touch, 11.sp) { wanted = it } }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.widgetBorder))
            when {
                page is ExtensionPageState.Failed -> Column(
                    Modifier.padding(side),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(t("No se pudo leer la ficha: {0}", page.reason), color = colors.editorFg, fontSize = 13.sp)
                    SmallButton(t("Reintentar"), touch) { actions.reload(id) }
                }
                content == null -> Text(t("Cargando..."), color = colors.tabInactiveFg, fontSize = 13.sp, modifier = Modifier.padding(side))
                tab == ExtensionTab.DETAILS -> Row(Modifier.fillMaxSize()) {
                    Document(content.readme, item, content, Modifier.weight(1f).fillMaxHeight(), side) {
                        if (!isWide) item { AboutPanel(item, content, actions.search, Modifier.padding(top = 24.dp)) }
                    }
                    if (isWide) {
                        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.widgetBorder))
                        AboutPanel(item, content, actions.search, Modifier.width(250.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp))
                    }
                }
                tab == ExtensionTab.FEATURES -> Features(content.details.contributions, side)
                else -> Document(content.changelog, item, content, Modifier.fillMaxSize(), side)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(
    item: ExtensionItem,
    details: CoreExtensionDetails?,
    program: ProgramNote?,
    isWide: Boolean,
    busyId: String?,
    touch: Boolean,
    actions: ExtensionActions,
    modifier: Modifier,
) {
    val colors = ValCodeTheme.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (isWide) 20.dp else 12.dp)) {
        ExtensionIcon(item, if (isWide) 112.dp else 56.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    item.name,
                    color = colors.editorFg,
                    fontSize = if (isWide) 25.sp else 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text("v${item.version}", color = colors.tabInactiveFg, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.store?.verified == true) CodiconGlyph(Codicons.VERIFIED, colors.textLinkFg, size = 13.sp)
                    Text(item.publisher, color = colors.editorFg, fontSize = 13.sp)
                }
                item.store?.let { store ->
                    IconCount(Codicons.CLOUD_DOWNLOAD, "%,d".format(store.downloadCount), colors.editorFg)
                    store.averageRating?.let { Stars(it) }
                }
            }
            Text(item.description, color = colors.editorFg, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val installed = item.installed
                when {
                    busyId == item.id -> Text(t("Un momento..."), color = colors.tabInactiveFg, fontSize = 13.sp)
                    installed != null -> {
                        if (installed.themes.isNotEmpty()) SmallButton(t("Establecer tema de color"), touch) { actions.pickTheme(installed) }
                        if (installed.iconThemes.isNotEmpty()) SmallButton(t("Establecer tema de icono"), touch) { actions.pickIconTheme(installed) }
                        if (installed.hasProgram && !installed.isTrusted) SmallButton(t("Confiar y ejecutar"), touch) { actions.trust(installed, true) }
                        SmallButton(t("Desinstalar"), touch, isEnabled = busyId == null) { actions.uninstall(installed) }
                        InstalledMenu(installed, touch, actions)
                    }
                    item.store != null -> SmallButton(t("Instalar"), touch, isEnabled = busyId == null && details?.isUseful() != false) {
                        actions.install(item)
                    }
                }
            }
            if (program != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val (glyph, tint) = if (program.isProblem) Codicons.ERROR to colors.errorFg else Codicons.CHECK to colors.gitUntrackedFg
                    CodiconGlyph(glyph, tint, size = 14.sp)
                    Text(program.text, color = colors.editorFg, fontSize = 12.5.sp, lineHeight = 17.sp)
                }
            }
            details?.let(::supportNote)?.takeIf { program == null || details.contributions.any { !it.works } }?.let { note ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CodiconGlyph(if (details.isUseful()) Codicons.INFO else Codicons.WARNING, if (details.isUseful()) colors.textLinkFg else colors.warningFg, size = 14.sp)
                    Text(note, color = colors.editorFg, fontSize = 12.5.sp, lineHeight = 17.sp)
                }
            }
        }
    }
}

@Composable
private fun Stars(rating: Double) {
    val color = ValCodeTheme.colors.editorFg
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            val glyph = when {
                rating >= index + 0.75 -> Codicons.STAR_FULL
                rating >= index + 0.25 -> Codicons.STAR_HALF
                else -> Codicons.STAR_EMPTY
            }
            CodiconGlyph(glyph, color, size = 13.sp)
        }
        Text(" ${ratingText(rating)}", color = color, fontSize = 12.sp)
    }
}

@Composable
private fun Document(
    blocks: List<CoreMarkdownBlock>,
    item: ExtensionItem,
    content: ExtensionPageContent,
    modifier: Modifier,
    side: Dp,
    footer: LazyListScope.() -> Unit = {},
) {
    val local = item.installed?.filesDir
    val remote = content.store?.filesUrl
    LazyColumn(modifier.padding(horizontal = side)) {
        item { Spacer(Modifier.height(10.dp)) }
        if (blocks.isEmpty()) item { Text(t("Sin README disponible."), color = ValCodeTheme.colors.tabInactiveFg, fontSize = 13.sp) }
        items(blocks) { block -> MarkdownBlock(block) { resolveImage(it, local, remote) } }
        footer()
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutPanel(item: ExtensionItem, content: ExtensionPageContent, onSearch: (String) -> Unit, modifier: Modifier) {
    val colors = ValCodeTheme.colors
    val uriHandler = LocalUriHandler.current
    @Composable
    fun title(text: String) = Text(text, color = colors.editorFg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

    @Composable
    fun fact(name: String, value: String) {
        if (value.isEmpty()) return
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text(name, color = colors.tabInactiveFg, fontSize = 12.sp, modifier = Modifier.width(92.dp))
            SelectionContainer(Modifier.weight(1f)) { Text(value, color = colors.editorFg, fontSize = 12.sp) }
        }
    }
    Column(modifier) {
        val details = content.details
        title(if (item.installed != null) t("Instalación") else "Open VSX")
        fact(t("Identificador"), item.id)
        fact(t("Versión"), item.version)
        content.store?.let { store ->
            if (item.installed != null && store.version != item.installed.version) fact(t("En la tienda"), store.version)
            fact(t("Actualizada"), store.updatedAt.take(10))
            fact(t("Tamaño"), store.downloadSize?.let(::sizeText).orEmpty())
        }
        fact(t("Licencia"), details.license)
        if (details.categories.isNotEmpty()) {
            title(t("Categorías"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                details.categories.forEach { category ->
                    Text(
                        category,
                        color = colors.editorFg,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clickable { onSearch("@category:\"${category.lowercase()}\" ") }
                            .background(colors.inputBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
        val links = listOf(
            "Open VSX" to content.store?.let { "https://open-vsx.org/extension/${it.namespace}/${it.name}" }.orEmpty(),
            t("Repositorio") to details.repository,
            t("Problemas##incidencias") to details.bugs,
            t("Sitio web") to details.homepage,
        ).filter { it.second.isNotEmpty() }
        if (links.isNotEmpty()) title(t("Recursos"))
        links.forEach { (label, url) ->
            Text(
                label,
                color = colors.textLinkFg,
                fontSize = 12.sp,
                modifier = Modifier.clickable { runCatching { uriHandler.openUri(url) } }.padding(vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun Features(contributions: List<CoreContribution>, side: Dp) {
    val colors = ValCodeTheme.colors
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = side)) {
        contributions.forEach { contribution ->
            item {
                Row(
                    Modifier.padding(top = 18.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("${contributionTitle(contribution.point)} (${contribution.items.size})", color = colors.editorFg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (contribution.works) t("Funciona en ValCode") else t("Todavía no en ValCode"),
                        color = if (contribution.works) colors.gitUntrackedFg else colors.tabInactiveFg,
                        fontSize = 12.sp,
                    )
                }
            }
            items(contribution.items) { FeatureRow(contribution.point, it) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun FeatureRow(point: String, item: CoreContributionItem) {
    val colors = ValCodeTheme.colors
    val isId = point in setOf("commands", "configuration", "languages", "grammars", "snippets")
    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(item.name, color = colors.editorFg, fontSize = if (isId) 12.sp else 13.sp, fontFamily = if (isId) JetBrainsMonoFamily else null)
                if (item.description.isNotEmpty()) {
                    Text(item.description, color = colors.tabInactiveFg, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
            if (item.detail.isNotEmpty()) {
                Text(
                    item.detail,
                    color = colors.tabInactiveFg,
                    fontSize = 12.sp,
                    fontFamily = if (isId) JetBrainsMonoFamily else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 260.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.widgetBorder))
    }
}

private val CONTRIBUTION_TITLES = mapOf(
    "themes" to tLater("Temas de color"),
    "iconThemes" to tLater("Temas de icono de archivo"),
    "productIconThemes" to tLater("Temas de icono del producto"),
    "grammars" to tLater("Gramáticas"),
    "languages" to tLater("Lenguajes de programación"),
    "snippets" to tLater("Fragmentos de código"),
    "commands" to tLater("Comandos"),
    "configuration" to tLater("Configuración"),
    "views" to tLater("Vistas"),
    "debuggers" to tLater("Depuradores"),
    "customEditors" to tLater("Editores personalizados"),
)

private fun contributionTitle(point: String): String = CONTRIBUTION_TITLES[point]?.let { t(it) } ?: point

/** Al menos una parte de la extensión sirve en ValCode. */
internal fun CoreExtensionDetails.isUseful(): Boolean = hasCode || contributions.any { it.works }

/** Qué esperar de ella aquí; nada que decir si funciona entera. */
internal fun supportNote(details: CoreExtensionDetails): String? {
    fun names(works: Boolean) = details.contributions.filter { it.works == works }.joinToString(", ") { contributionTitle(it.point).lowercase() }
    val missing = names(works = false)
    return when {
        details.hasCode && missing.isEmpty() -> t("Es un programa en JavaScript: se ejecuta en Termux, con Node.js, si confías en ella.")
        details.hasCode -> t("Es un programa en JavaScript: se ejecuta en Termux, con Node.js, si confías en ella. Todavía no: {0}.", missing)
        !details.isUseful() -> t("ValCode todavía no usa nada de lo que aporta esta extensión.")
        missing.isNotEmpty() -> t("ValCode usa {0}. Todavía no: {1}.", names(works = true), missing)
        else -> null
    }
}

/** Cómo le va al programa de una extensión. */
internal data class ProgramNote(val text: String, val isProblem: Boolean = false)

internal fun runningNote(id: String, board: CoreExtensionBoard, isConnected: Boolean): ProgramNote {
    val program = board.extensions.find { it.id.equals(id, ignoreCase = true) }
    val missing = program?.missing.orEmpty().joinToString(", ")
    return when {
        !isConnected -> ProgramNote(t("Se pondrá en marcha al conectar Termux."))
        program == null -> ProgramNote(t("Todavía no está en marcha."))
        program.error.isNotEmpty() -> ProgramNote(t("No arrancó: {0}", program.error), isProblem = true)
        !program.isActive -> ProgramNote(t("Lista: se activará cuando haga falta."))
        missing.isNotEmpty() -> ProgramNote(t("En marcha. Usa algo que ValCode no tiene todavía: {0}.", missing))
        else -> ProgramNote(t("En marcha: se activó en {0} ms.", program.tookMs))
    }
}

/** La dirección o el archivo de una imagen del README; las rutas relativas salen del paquete. */
internal fun resolveImage(source: String, filesDir: String?, filesUrl: String?): String? = runCatching {
    when {
        source.startsWith("https://") -> source
        source.startsWith("http://") -> "https://" + source.removePrefix("http://")
        source.startsWith("//") -> "https:$source"
        source.startsWith("data:") -> null
        else -> {
            val path = source.substringBefore('?').substringBefore('#').removePrefix("/")
            val local = filesDir?.let { File(it, path).canonicalFile }
            val isInside = local != null && local.path.startsWith(File(filesDir).canonicalPath + File.separator)
            if (isInside && local!!.isFile) local.path else filesUrl?.let { URI(it).resolve(path).toString() }
        }
    }
}.getOrNull()

private fun sizeText(bytes: Long): String =
    if (bytes >= 1024 * 1024) "%.1f MB".format(bytes / 1048576.0) else "${maxOf(1, bytes / 1024)} KB"
