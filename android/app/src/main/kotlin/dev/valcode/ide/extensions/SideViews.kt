package dev.valcode.ide.extensions

import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionFocus
import dev.valcode.ide.bridge.CoreExtensionHost
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.bridge.CoreExtensionPlace
import dev.valcode.ide.bridge.CoreExtensionView
import dev.valcode.ide.bridge.CoreViewContainer
import dev.valcode.ide.bridge.CoreViewEvent
import dev.valcode.ide.bridge.CoreViewRow
import dev.valcode.ide.bridge.CoreWelcomeLine
import dev.valcode.ide.ui.workbench.ActivitySection
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import dev.valcode.ide.ui.workbench.isViewOpen
import org.json.JSONArray

/** Lo que hay dentro de una vista. */
data class ViewContents(
    val revision: Long? = null,
    val rows: List<CoreViewRow> = emptyList(),
    /** Los botones de su cabecera. */
    val title: List<CoreExtensionMenuItem> = emptyList(),
    /** Los que lleva cada fila, según de qué tipo sea. */
    val inline: Map<String, List<CoreExtensionMenuItem>> = emptyMap(),
    /** Lo que se enseña si no hay filas. */
    val welcome: List<CoreWelcomeLine> = emptyList(),
)

/** Una fila que una extensión quiere que se vea. Cada petición es distinta de las demás. */
class RevealedRow(val view: String, val handle: String?, val takesFocus: Boolean)

/** Las vistas de las extensiones: cuáles se ven, y qué se hace en ellas. */
class SideViews(
    private val core: CoreExtensionHost,
    private val controller: WorkbenchController,
    private val threads: ExtensionRuntime.Threads,
    private val host: ExtensionRuntime.Host,
) {
    /** Las que cada extensión sabe que se ven. */
    private var told = emptySet<String>()
    private var isPaused = false

    private inline fun show(change: (RunningExtensions) -> RunningExtensions) {
        host.state = host.state?.let { it.copy(running = change(it.running)) }
    }

    private fun tell(view: String, event: CoreViewEvent) =
        threads.worker.execute { runCatching { core.extensionViewEvent(view, event) } }

    /** Hay que llamarla cada vez que cambia lo que da [visibleViews]. */
    fun changed() {
        val visible = host.state?.visibleViews().orEmpty()
        val pages = host.state?.running?.containers.orEmpty().flatMap { it.views }.filter { it.page != null }.map { it.id }.toSet()
        // Una página sigue cargada: si creyera que no, se perdería lo que le mandan.
        val shown = if (isPaused) visible intersect pages else visible
        val before = told
        told = shown
        (before - shown).forEach { tell(it, CoreViewEvent.Shown(false)) }
        (shown - before).forEach { tell(it, CoreViewEvent.Shown(true)) }
        // Las que ya se vieron antes tienen algo que enseñar mientras se ponen al día.
        if ((shown - before).isNotEmpty()) refresh()
    }

    /** Con la app escondida no hace falta que trabajen. */
    fun pause() {
        isPaused = true
        changed()
    }

    fun resume() {
        isPaused = false
        changed()
    }

    /** Las extensiones arrancaron de cero: no saben qué se ve. */
    fun restarted() {
        told = emptySet()
        show { it.copy(views = emptyMap(), selectedRows = emptyMap(), revealed = null) }
        changed()
        refresh()
    }

    /** Vuelve a mirar qué hay en ellas. Si [isRepainting], también lo que no ha cambiado: es otro tema. */
    fun refresh(isRepainting: Boolean = false) = threads.worker.execute {
        val seen = host.state?.let { look(it, isRepainting) } ?: return@execute
        threads.main.execute { show(seen) }
    }

    /** Lo que hay ahora, y cómo anotarlo. Fuera del hilo principal. */
    fun look(state: WorkbenchUiState, isRepainting: Boolean = false): (RunningExtensions) -> RunningExtensions {
        val containers = runCatching { core.extensionViews() }.getOrDefault(emptyList())
        val known = state.running.views
        val views = containers.flatMap { it.views }.associateBy { it.id }
        // La página de una vista que ya no está no la va a pedir nadie más.
        val gone = pagesOf(state.running.containers) - pagesOf(containers)
        if (gone.isNotEmpty()) threads.main.execute { gone.forEach(host.webviews::forget) }
        val contents = state.visibleViews(containers).mapNotNull(views::get).associate { view ->
            view.id to runCatching { contentsOf(view, known[view.id], isRepainting) }.getOrDefault(ViewContents())
        }
        return { running ->
            val fresh = contents.filter { (id, next) -> (running.views[id]?.revision ?: 0) <= (next.revision ?: Long.MAX_VALUE) }
            running.copy(containers = containers, views = running.views.filterKeys(views::containsKey) + fresh)
        }
    }

    private fun contentsOf(view: CoreExtensionView, before: ViewContents?, isRepainting: Boolean): ViewContents {
        val place = CoreExtensionPlace(CoreExtensionFocus.ELSEWHERE, view = view.id)
        val title = core.extensionMenu("view/title", place)
        if (view.page != null) return ViewContents(title = title)
        if (!view.isLoaded) return ViewContents(title = title, welcome = core.extensionWelcome(view.id))
        val tree = core.extensionTree(view.id, before?.revision?.takeUnless { isRepainting })
        val rows = tree?.rows ?: before?.rows.orEmpty()
        return ViewContents(
            revision = tree?.revision ?: before?.revision,
            rows = rows,
            title = title,
            // Todas las del mismo tipo llevan los mismos.
            inline = rows.distinctBy { it.context }.associate { row ->
                row.context to core.extensionMenu(ITEM_MENU, place.copy(item = row.handle)).filter(::isInline)
            }.filterValues { it.isNotEmpty() },
            welcome = if (rows.isEmpty()) core.extensionWelcome(view.id) else emptyList(),
        )
    }

    /** Lo que se puede hacer con una fila, sin lo que ya tiene en botones. */
    fun menu(view: String, handle: String): List<CoreExtensionMenuItem> = itemsOf(view, handle).filterNot(::isInline)

    /** El botón [item] de esa fila: lo que recibe la extensión depende de cuál sea. */
    fun button(view: String, handle: String, item: CoreExtensionMenuItem): CoreExtensionMenuItem? =
        itemsOf(view, handle).find { isInline(it) && it.call.command == item.call.command }

    private fun itemsOf(view: String, handle: String): List<CoreExtensionMenuItem> =
        runCatching { core.extensionMenu(ITEM_MENU, CoreExtensionPlace(CoreExtensionFocus.ELSEWHERE, view = view, item = handle)) }.getOrDefault(emptyList())

    // Lo que hace la persona.

    fun fold(view: String, handle: String, isOpen: Boolean) {
        // Sin esperar a la extensión, que puede tardar en tener lo de dentro.
        edit(view) { rows ->
            val at = rows.indexOfFirst { it.handle == handle }
            if (at < 0) return@edit rows
            val inside = rows.drop(at + 1).takeWhile { it.depth > rows[at].depth }.size
            rows.take(at) + rows[at].copy(isOpen = isOpen) + rows.drop(at + 1 + if (isOpen) 0 else inside)
        }
        tell(view, CoreViewEvent.Folded(handle, isOpen))
    }

    fun foldAll(view: String) {
        edit(view) { rows -> rows.filter { it.depth == 0 }.map { if (it.isOpen == true) it.copy(isOpen = false) else it } }
        tell(view, CoreViewEvent.AllFolded)
    }

    fun check(view: String, handle: String, isOn: Boolean) {
        edit(view) { rows -> rows.map { if (it.handle == handle) it.copy(isChecked = isOn) else it } }
        tell(view, CoreViewEvent.Checked(handle, isOn))
    }

    private inline fun edit(view: String, change: (List<CoreViewRow>) -> List<CoreViewRow>) = show { running ->
        val contents = running.views[view] ?: return@show running
        running.copy(views = running.views + (view to contents.copy(rows = change(contents.rows))))
    }

    fun select(view: String, handle: String) {
        if (host.state?.running?.selectedRows?.get(view) == handle) return
        show { it.copy(selectedRows = it.selectedRows + (view to handle)) }
        tell(view, CoreViewEvent.Selected(listOf(handle)))
    }

    /** Lo pide una extensión. */
    fun reveal(view: String, handle: String?, selects: Boolean, takesFocus: Boolean) {
        if (!open(view)) return
        show { it.copy(revealed = RevealedRow(view, handle, takesFocus)) }
        if (handle != null && selects) select(view, handle)
    }

    /** Ya se ve: si se vuelve a la vista más tarde, no hay que moverla otra vez. */
    fun wasRevealed(row: RevealedRow) = show { if (it.revealed === row) it.copy(revealed = null) else it }

    /** La orden de una fila. Sus argumentos se quedan con la extensión. */
    fun callOf(view: String, handle: String) = CoreExtensionCall("_valcode.openItem", JSONArray(listOf(view, handle)).toString())

    fun foldSection(view: String, isOpen: Boolean) {
        host.state = host.state?.let { controller.foldView(it, view, isOpen) }
    }

    fun showContainer(id: String) {
        host.state = host.state?.let { controller.showContainer(it, id) }
    }

    /** Se pulsó su icono. */
    fun selectContainer(id: String) {
        host.state = host.state?.let { controller.selectContainer(it, id) }
    }

    fun image(path: String): ByteArray? = runCatching { core.extensionImage(path) }.getOrNull()

    // Las órdenes de VS Code que hablan de vistas.

    /** Si [command] es una de ellas, la hace. */
    fun run(command: String): Boolean {
        if (command.startsWith(SHOW_CONTAINER)) {
            val id = command.removePrefix(SHOW_CONTAINER)
            if (host.state?.running?.containers.orEmpty().none { it.id == id }) return false
            showContainer(id)
            return true
        }
        val collapsed = command.removeSurrounding("workbench.actions.treeView.", ".collapseAll")
        if (collapsed != command && containerOf(collapsed) != null) {
            foldAll(collapsed)
            return true
        }
        val view = command.removeSuffix(".focus").removeSuffix(".open")
        if (view == command || !open(view)) return false
        show { it.copy(revealed = RevealedRow(view, null, takesFocus = true)) }
        return true
    }

    private fun containerOf(view: String): CoreViewContainer? = host.state?.running?.containers.orEmpty().find { place -> place.views.any { it.id == view } }

    private fun open(view: String): Boolean {
        val container = containerOf(view) ?: return false
        host.state = host.state?.let { controller.foldView(controller.showContainer(it, container.id), view, isOpen = true) }
        return true
    }

    private companion object {
        const val ITEM_MENU = "view/item/context"
        const val SHOW_CONTAINER = "workbench.view.extension."

        fun pagesOf(containers: List<CoreViewContainer>) = containers.flatMap { it.views }.mapNotNull { it.page }.toSet()

        fun isInline(item: CoreExtensionMenuItem) = item.group.startsWith("inline")
    }
}

/** El sitio de vistas que hay en la barra lateral, si se ve alguno. */
val WorkbenchUiState.shownContainer: String?
    get() = when {
        !isSidebarVisible || isZenMode -> null
        activeActivity == ActivitySection.EXPLORER -> "explorer"
        activeActivity == ActivitySection.SOURCE_CONTROL -> "scm"
        activeActivity == ActivitySection.RUN_DEBUG -> "debug"
        activeActivity == ActivitySection.CONTRIBUTED -> activeContainer
        else -> null
    }

/** Las vistas desplegadas del sitio a la vista. */
fun WorkbenchUiState.visibleViews(containers: List<CoreViewContainer> = running.containers): Set<String> {
    val container = containers.find { it.id == shownContainer } ?: return emptySet()
    return container.views.filter { isViewOpen(container, it) }.map { it.id }.toSet()
}
