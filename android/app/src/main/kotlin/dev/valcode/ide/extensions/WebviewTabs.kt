package dev.valcode.ide.extensions

import dev.valcode.ide.bridge.CoreExtensionHost
import dev.valcode.ide.bridge.CoreWebviewChange
import dev.valcode.ide.bridge.CoreWebviewEvent
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchUiState

/** Las páginas ya cargadas, una por pestaña. */
interface WebviewPages {
    fun reload(id: Long)
    fun send(id: Long, json: String)

    /** Su pestaña se cerró. */
    fun forget(id: Long)
}

/** Dónde está cada pestaña que una extensión dibuja con una página web, y qué se le cuenta a ella. */
class WebviewTabs(
    private val core: CoreExtensionHost,
    private val controller: WorkbenchController,
    private val host: ExtensionRuntime.Host,
) {
    private var told = emptyMap<Long, CoreWebviewEvent.Shown>()

    fun change(id: Long, change: CoreWebviewChange) {
        val state = host.state ?: return
        when (change) {
            is CoreWebviewChange.Opened -> {
                val shown = controller.showWebview(state, EditorPage.Webview(id, change.title), change.column, change.takesFocus, host.isNarrow)
                host.state = controller.closeDrawer(shown)
            }
            is CoreWebviewChange.Revealed -> state.webview(id)?.let { page ->
                host.state = controller.showWebview(state, page, change.column, change.takesFocus, host.isNarrow)
            }
            is CoreWebviewChange.Titled -> host.state = controller.updateWebview(state, id) { it.copy(name = change.title) }
            is CoreWebviewChange.Marked -> host.state = controller.updateWebview(state, id) { it.copy(icon = change.icon) }
            is CoreWebviewChange.Message -> host.webviews.send(id, change.json)
            CoreWebviewChange.Drawn -> host.webviews.reload(id)
            CoreWebviewChange.Closed -> close(setOf(id))
        }
    }

    /** Las que siguen abiertas y ya no son de nadie: su extensión se paró. */
    fun orphans(): Set<Long> = host.state?.shownWebviews()?.keys.orEmpty().filter { core.webviewFrame(it) == null }.toSet()

    fun close(ids: Set<Long>) {
        host.state = host.state?.let { controller.closeWebviews(it, ids) }
    }

    fun closeAll() = close(host.state?.shownWebviews()?.keys.orEmpty())

    /** Hay que llamarla cada vez que cambia lo que da [shownWebviews]. */
    fun changed() {
        val shown = host.state?.shownWebviews() ?: return
        val before = told
        told = shown
        for ((id, event) in shown) if (before[id] != event) core.webviewEvent(id, event)
        for (id in before.keys - shown.keys) {
            core.webviewEvent(id, CoreWebviewEvent.Closed)
            host.webviews.forget(id)
        }
    }
}

private fun WorkbenchUiState.webview(id: Long): EditorPage.Webview? =
    allTabs().firstNotNullOfOrNull { tab -> (tab.page as? EditorPage.Webview)?.takeIf { it.id == id } }

/** Cómo está cada una de esas pestañas: si se ve, si tiene el foco y en qué panel. */
fun WorkbenchUiState.shownWebviews(): Map<Long, CoreWebviewEvent.Shown> = buildMap {
    for (pane in listOfNotNull(primaryPane, secondaryPane)) for (tab in pane.tabs) {
        val page = tab.page as? EditorPage.Webview ?: continue
        val isVisible = pane.activeDocId == tab.docId
        put(page.id, CoreWebviewEvent.Shown(isVisible, isVisible && pane.paneId == focusedPaneId, pane.paneId))
    }
}
