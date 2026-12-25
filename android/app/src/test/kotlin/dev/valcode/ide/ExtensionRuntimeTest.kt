package dev.valcode.ide

import dev.valcode.ide.bridge.CoreExtensionAnswer
import dev.valcode.ide.bridge.CoreExtensionBoard
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionErrand
import dev.valcode.ide.bridge.CoreExtensionHost
import dev.valcode.ide.bridge.CoreExtensionFocus
import dev.valcode.ide.bridge.CoreExtensionHostState
import dev.valcode.ide.bridge.CoreExtensionIcon
import dev.valcode.ide.bridge.CoreExtensionKeyAnswer
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.bridge.CoreExtensionPick
import dev.valcode.ide.bridge.CoreExtensionPickEvent
import dev.valcode.ide.bridge.CoreExtensionPickItem
import dev.valcode.ide.bridge.CoreExtensionPlace
import dev.valcode.ide.bridge.CoreExtensionView
import dev.valcode.ide.bridge.CoreReference
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreRowIcon
import dev.valcode.ide.bridge.CoreRunningExtension
import dev.valcode.ide.bridge.CoreViewContainer
import dev.valcode.ide.bridge.CoreViewEvent
import dev.valcode.ide.bridge.CoreViewRow
import dev.valcode.ide.bridge.CoreViewTree
import dev.valcode.ide.bridge.CoreWebviewAnswer
import dev.valcode.ide.bridge.CoreWebviewChange
import dev.valcode.ide.bridge.CoreWebviewEvent
import dev.valcode.ide.bridge.CoreWebviewFrame
import dev.valcode.ide.bridge.CoreWelcomeLine
import dev.valcode.ide.extensions.ExtensionRuntime
import dev.valcode.ide.extensions.WebviewPages
import dev.valcode.ide.extensions.mergedMenu
import dev.valcode.ide.extensions.shownContainer
import dev.valcode.ide.extensions.titleButtons
import dev.valcode.ide.extensions.visibleViews
import dev.valcode.ide.theme.IconText
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.overlays.extensionItems
import dev.valcode.ide.ui.workbench.OpenTab
import dev.valcode.ide.ui.workbench.RowSpacing
import dev.valcode.ide.ui.workbench.TopMenuEntry
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionRuntimeTest {
    private class FakeExtensions : CoreExtensionHost {
        val errands = ArrayDeque<CoreExtensionErrand>()
        var board = CoreExtensionBoard(isRunning = true)
        var start: CoreExtensionHostState = CoreExtensionHostState.Running
        val log = mutableListOf<Any>()

        override fun trustExtension(storageDir: String, slug: String, isTrusted: Boolean): List<CoreInstalledExtension> = emptyList()
        override fun extensionsStart(storageDir: String, project: String?) = start.also { log += "start $project" }
        override fun extensionsStop() { log += "stop" }
        override fun extensionsWatch(shown: List<Long>, focused: Long?) { log += "watch" }

        /** No hay más que esperar: el hilo que atiende se acaba. */
        override fun extensionsWait(seen: Long, timeoutMs: Int): Long = error("cerrado")
        override fun extensionsTake() = errands.toList().also { errands.clear() }
        override fun extensionsBoard() = board
        override fun extensionOutput(channel: String) = "salida de $channel"
        override fun extensionRun(call: CoreExtensionCall) { log += call }
        override fun extensionAnswer(id: Long, answer: CoreExtensionAnswer) { log += id to answer }
        override fun extensionPickEvent(id: Long, event: CoreExtensionPickEvent) { log += id to event }
        override fun extensionCancel(taskId: Long) { log += "cancel $taskId" }
        override fun extensionTerminalClosed(id: Long) { log += "closed $id" }

        val menus = HashMap<String, List<CoreExtensionMenuItem>>()
        var keys = emptyMap<String, CoreExtensionKeyAnswer>()
        override fun extensionMenu(menu: String, place: CoreExtensionPlace) = menus[menu].orEmpty()
        override fun extensionKeys() = keys.filterValues { it is CoreExtensionKeyAnswer.Runs }.keys.toList()
        override fun extensionKey(keys: String, place: CoreExtensionPlace) = this.keys[keys].also { log += keys } ?: CoreExtensionKeyAnswer.Nothing

        var containers = emptyList<CoreViewContainer>()
        val trees = HashMap<String, CoreViewTree>()
        var welcome = emptyList<CoreWelcomeLine>()
        override fun extensionViews() = containers
        override fun extensionTree(view: String, known: Long?) = trees[view]?.takeIf { it.revision != known }
        override fun extensionWelcome(view: String) = welcome
        override fun extensionViewEvent(view: String, event: CoreViewEvent) { log += view to event }
        override fun extensionImage(path: String): ByteArray? = null

        /** Las páginas que siguen siendo de alguien. */
        val webviews = mutableSetOf<Long>()
        override fun webviewFrame(id: Long) = CoreWebviewFrame("https://a.valcode.invalid/", hasScripts = true, keepsContext = false).takeIf { id in webviews }
        override fun webviewAnswer(id: Long, url: String, key: String): CoreWebviewAnswer? = null
        override fun webviewLookScript() = ""
        override fun webviewCommand(id: Long, uri: String): CoreExtensionCall? = null
        override fun webviewEvent(id: Long, event: CoreWebviewEvent) { log += id to event }
    }

    private class FakeHost(override var state: WorkbenchUiState?) : ExtensionRuntime.Host {
        val done = mutableListOf<Any>()
        var terminalReady: ((Int?) -> Unit)? = null
        override fun documentsChanged(ids: List<Long>) = Unit
        override fun repaintEditors() { done += "pintar" }
        override fun documentSaved(id: Long) = Unit
        override fun reveal(docId: Long, line: Int) = Unit
        override fun showPlaces(places: List<CoreReference>) = Unit
        override fun openDocument(asked: CoreExtensionErrand.OpenDocument, then: (String?) -> Unit) = then(if (asked.path == "/no") "no existe" else null)
        override fun readClipboard() = "copiado"
        override fun writeClipboard(text: String) { done += text }
        override fun openLink(uri: String) = uri.startsWith("https:")
        override fun execute(command: KeyCommand) { done += command }
        override fun openExtension(id: String) { done += "ficha $id" }
        override fun installNode() { done += "node" }
        override fun connectTermux() { done += "termux" }
        override fun openTerminal(name: String, cwd: String?, then: (Int?) -> Unit) { terminalReady = then }
        override fun writeToTerminal(channelId: Int, text: String) { done += "$channelId<$text" }
        override fun showTerminal(channelId: Int) { done += "ver $channelId" }
        override fun closeTerminal(channelId: Int) { done += "cerrar $channelId" }
        override var isNarrow = false
        override val webviews = object : WebviewPages {
            override fun reload(id: Long) { done += "cargar $id" }
            override fun send(id: Long, json: String) { done += "$id $json" }
            override fun forget(id: Long) { done += "olvidar $id" }
        }
    }

    private val core = FakeExtensions()
    private val controller = WorkbenchController(WorkbenchStateTest.FakeCoreClient())
    private val host = FakeHost(controller.initialState("/ws", null, openStarterFile = false).let { it.copy(agentStatus = it.agentStatus.copy(connected = true)) })
    private val runtime = ExtensionRuntime(
        core, controller, "/ext",
        ExtensionRuntime.Threads(Runnable::run, Runnable::run, Runnable::run, Runnable::run) { it() },
        host,
    )
    private val state get() = host.state!!

    private fun ask(vararg errands: CoreExtensionErrand) {
        core.errands += errands
        runtime.attendOnce()
        runtime.overlayChanged()
    }

    private fun close() {
        host.state = state.copy(overlay = WorkbenchOverlay.None)
        runtime.overlayChanged()
    }

    private fun answers() = core.log.filterIsInstance<Pair<*, *>>().also { core.log.clear() }

    private fun list(id: Long, vararg labels: String, isLive: Boolean = false, many: Boolean = false, value: String = "") = CoreExtensionPick(
        id, isLive, isList = true, picksMany = many, value = value, items = labels.map { CoreExtensionPickItem(it, isPicked = it.endsWith("*")) },
    )

    @Test
    fun `without node it says how to get it, and a failure can be retried`() {
        core.start = CoreExtensionHostState.NeedsNode
        runtime.update()
        val notice = state.running.notices.single()
        assertTrue("Node.js" in notice.text)
        runtime.closeNotice(notice.key, 0)
        assertEquals(listOf<Any>("node"), host.done)

        core.start = CoreExtensionHostState.Failed("se cayó")
        runtime.update()
        core.log.clear()
        core.start = CoreExtensionHostState.Running
        runtime.closeNotice(state.running.notices.single().key, 0)
        assertEquals("start null", core.log.first())
        assertTrue(state.running.notices.isEmpty())
    }

    @Test
    fun `without Termux a command offers to connect it, and nothing runs`() {
        host.state = state.copy(agentStatus = state.agentStatus.copy(connected = false))
        runtime.run(CoreExtensionCall("sample.greet", "[]"))
        runtime.closeNotice(state.running.notices.single().key, 0)
        assertEquals(listOf<Any>("termux"), host.done)
        assertTrue(core.log.none { it is CoreExtensionCall })
    }

    private fun item(title: String, group: String = "", icon: String? = null) =
        CoreExtensionMenuItem(CoreExtensionCall(title), title, icon?.let { CoreExtensionIcon.Named(it) }, group)

    @Test
    fun `what extensions paint only needs the editors drawn again`() {
        ask(CoreExtensionErrand.Repaint)
        assertEquals(listOf<Any>("pintar"), host.done)
    }

    private fun webview(id: Long, vararg changes: CoreWebviewChange) {
        if (changes.any { it is CoreWebviewChange.Opened }) core.webviews += id
        ask(*changes.map { CoreExtensionErrand.Webview(id, it) }.toTypedArray())
        runtime.webviews.changed()
    }

    private fun tabsIn(paneId: Int) = (if (paneId == 1) state.primaryPane else state.secondaryPane)?.tabs?.map { it.title }

    @Test
    fun `a page opens beside, and its extension knows where it is seen`() {
        webview(5, CoreWebviewChange.Opened("One", column = -2, takesFocus = false), CoreWebviewChange.Message("1"), CoreWebviewChange.Drawn, CoreWebviewChange.Titled("Two"))
        assertEquals(emptyList<String>() to listOf("Two"), tabsIn(1) to tabsIn(2))
        assertEquals(1, state.focusedPaneId)
        assertEquals(listOf<Any>("5 1", "cargar 5"), host.done)
        assertEquals(listOf<Any>(5L to CoreWebviewEvent.Shown(isVisible = true, isActive = false, column = 2)), answers())

        webview(5, CoreWebviewChange.Revealed(column = 1, takesFocus = true))
        assertEquals(listOf("Two") to null, tabsIn(1) to tabsIn(2))
        assertEquals(listOf<Any>(5L to CoreWebviewEvent.Shown(isVisible = true, isActive = true, column = 1)), answers())

        // Con otra delante, sigue abierta pero no se ve.
        webview(6, CoreWebviewChange.Opened("Three", column = 1, takesFocus = true))
        assertEquals(
            listOf<Any>(
                5L to CoreWebviewEvent.Shown(isVisible = false, isActive = false, column = 1),
                6L to CoreWebviewEvent.Shown(isVisible = true, isActive = true, column = 1),
            ),
            answers(),
        )
        webview(5, CoreWebviewChange.Revealed(column = 0, takesFocus = false))
        assertEquals(listOf("Two", "Three"), tabsIn(1))
        assertEquals("Two", state.primaryPane.selectedTab()?.title)
    }

    @Test
    fun `a page cannot be in two places, nor split a narrow screen`() {
        host.isNarrow = true
        webview(5, CoreWebviewChange.Opened("One", column = -2, takesFocus = true))
        assertEquals(listOf("One") to null, tabsIn(1) to tabsIn(2))
        host.state = controller.toggleSplitEditor(state)
        assertEquals(emptyList<String>() to listOf("One"), tabsIn(1) to tabsIn(2))
        host.state = controller.toggleSplitEditor(state)
        assertEquals(listOf("One") to null, tabsIn(1) to tabsIn(2))
    }

    @Test
    fun `a page goes away with its tab, or with its extension`() {
        webview(5, CoreWebviewChange.Opened("One", column = -1, takesFocus = true))
        webview(6, CoreWebviewChange.Opened("Two", column = -1, takesFocus = true))
        webview(7, CoreWebviewChange.Opened("Three", column = -2, takesFocus = true))
        core.log.clear()
        host.done.clear()
        host.state = controller.requestCloseTabs(state, 1, listOf(state.primaryPane.tabs.first().docId))
        runtime.webviews.changed()
        assertEquals(listOf<Any>("olvidar 5"), host.done)
        assertEquals(listOf<Any>(5L to CoreWebviewEvent.Closed), answers())

        webview(7, CoreWebviewChange.Closed)
        assertEquals(listOf("Two") to null, tabsIn(1) to tabsIn(2))

        // Se paró sola: nadie dijo que la cerraran.
        core.webviews.clear()
        ask()
        assertEquals(emptyList<String>(), tabsIn(1))
    }

    @Test
    fun `a page has its buttons next to the tabs too`() {
        core.menus["editor/title"] = listOf(item("Save"))
        webview(5, CoreWebviewChange.Opened("One", column = -1, takesFocus = true))
        ask()
        assertEquals(listOf("Save"), state.running.titles[state.primaryPane.activeDocId]?.map { it.title })
    }

    @Test
    fun `what an extension adds to a menu goes to its place`() {
        val own = mapOf("navigation" to listOf(TopMenuEntry.Action("Go") {}), "9_paste" to listOf(TopMenuEntry.Action("Paste") {}), "empty" to emptyList())
        val ran = mutableListOf<String>()
        val menu = mergedMenu(own, listOf(item("Run", "navigation"), item("Sort", "1_edit").copy(submenu = "More"), item("Last"))) { ran += it.command }
        assertEquals(listOf("Go", "Run", "-", "More › Sort", "-", "Paste", "-", "Last"), menu.map { (it as? TopMenuEntry.Action)?.label ?: "-" })
        (menu[1] as TopMenuEntry.Action).onClick()
        assertEquals(listOf("Run"), ran)
    }

    @Test
    fun `the buttons next to the tabs follow the document, and there is one to run it`() {
        val doc = 7L
        host.state = state.copy(primaryPane = state.primaryPane.copy(tabs = listOf(OpenTab(doc, "a.md", "/ws/a.md", "markdown", isDirty = false, lineEnding = "LF")), activeDocId = doc))
        core.menus["editor/title/run"] = listOf(item("Run", "navigation", "play"), item("Run all", "navigation", "run-all"))
        core.menus["editor/title"] = listOf(item("Preview", "navigation", "eye"), item("Split", "navigation", "x"), item("Export"))
        runtime.attendOnce()
        val titles = state.running.titles.getValue(doc)
        fun names(limit: Int) = titleButtons(titles, limit).toList().map { part -> part.map { it.title } }
        assertEquals(listOf(listOf("Run", "Preview", "Split"), listOf("Export", "Run all")), names(4))
        assertEquals(listOf(listOf("Run"), listOf("Preview", "Split", "Export", "Run all")), names(1))

        core.board = CoreExtensionBoard()
        runtime.attendOnce()
        assertTrue(state.running.titles.isEmpty())
    }

    @Test
    fun `keys go to an extension only if it wants them and nothing is open on top`() {
        val call = CoreExtensionCall("sample.run", "[1]")
        core.keys = mapOf("alt+l" to CoreExtensionKeyAnswer.Waits, "alt+l o" to CoreExtensionKeyAnswer.Runs(call))
        runtime.update()
        core.log.clear()
        fun press(keys: String) = runtime.press(keys, CoreExtensionFocus.EDITOR)
        assertEquals(CoreExtensionKeyAnswer.Nothing, press("ctrl+s"))
        assertEquals(CoreExtensionKeyAnswer.Waits, press("alt+l"))
        assertEquals(CoreExtensionKeyAnswer.Runs(call), press("alt+l o"))
        // Antes de la orden se le cuenta lo último que se escribió.
        assertEquals(listOf("alt+l", "alt+l o", "watch", call), core.log)

        host.state = state.copy(overlay = WorkbenchOverlay.AboutValCode)
        assertEquals(CoreExtensionKeyAnswer.Nothing, press("alt+l"))
    }

    @Test
    fun `a notice is answered once, by choosing or by closing it`() {
        ask(
            CoreExtensionErrand.Message(1, 3, "¿Sigo?", options = listOf("Sí", "No")),
            CoreExtensionErrand.Message(2, 2, "Ojo"),
        )
        val (first, second) = state.running.notices
        runtime.closeNotice(first.key, 1)
        runtime.closeNotice(first.key)
        runtime.closeNotice(second.key)
        assertEquals(listOf(1L to CoreExtensionAnswer.Index(1), 2L to CoreExtensionAnswer.Nothing), answers())
    }

    @Test
    fun `questions wait for their turn and closing one is an answer`() {
        host.state = state.copy(overlay = WorkbenchOverlay.AboutValCode)
        ask(CoreExtensionErrand.Pick(list(1, "a", "b")), CoreExtensionErrand.Message(2, 1, "Grave", isModal = true, options = listOf("Vale")))
        assertEquals(WorkbenchOverlay.AboutValCode, state.overlay)
        close()
        runtime.pick(1)
        runtime.overlayChanged()
        val message = state.overlay as WorkbenchOverlay.ExtensionMessage
        runtime.answer(message, 0)
        assertEquals(listOf(1L to CoreExtensionAnswer.Picked(listOf(1)), 2L to CoreExtensionAnswer.Index(0)), answers())

        ask(CoreExtensionErrand.Pick(CoreExtensionPick(3, isLive = false, isList = false, value = "main")))
        host.state = controller.updateQuickInput(state, "otra")
        runtime.accept()
        ask(CoreExtensionErrand.Pick(list(4, "a")))
        close()
        assertEquals(listOf(3L to CoreExtensionAnswer.Text("otra"), 4L to CoreExtensionAnswer.Nothing), answers())
    }

    @Test
    fun `several can be ticked`() {
        ask(CoreExtensionErrand.Pick(list(1, "a", "b*", "c", many = true)))
        runtime.pick(2)
        runtime.pick(1)
        runtime.pick(0)
        val shown = extensionItems(state.overlay as WorkbenchOverlay.ExtensionPicker) {}
        assertEquals(listOf(true, false, true), shown.map { it.isChecked })
        runtime.accept()
        assertEquals(listOf(1L to CoreExtensionAnswer.Picked(listOf(0, 2))), answers())
    }

    @Test
    fun `a live list changes while one types and does not lose what was typed`() {
        fun type(text: String) {
            host.state = controller.updateQuickInput(state, text)
            runtime.pickTyped(text)
        }
        fun input() = (state.overlay as WorkbenchOverlay.ExtensionPicker).input
        ask(CoreExtensionErrand.Pick(list(1, "a", isLive = true)))
        type("x")
        type("xy")
        ask(CoreExtensionErrand.Pick(list(1, "x1", isLive = true, value = "x")))
        assertEquals("xy", input())
        ask(CoreExtensionErrand.Pick(list(1, "x1", isLive = true, value = "puesto")))
        assertEquals("puesto", input())
        runtime.pick(0)
        assertTrue(state.overlay is WorkbenchOverlay.ExtensionPicker)
        // La cierra ella: no hay que contárselo.
        ask(CoreExtensionErrand.PickClosed(1))
        assertEquals(WorkbenchOverlay.None, state.overlay)
        ask(CoreExtensionErrand.Pick(list(2, "a", isLive = true)))
        close()
        assertEquals(
            listOf(
                1L to CoreExtensionPickEvent.Typed("x"),
                1L to CoreExtensionPickEvent.Typed("xy"),
                1L to CoreExtensionPickEvent.Accepted(listOf(0)),
                2L to CoreExtensionPickEvent.Hidden,
            ),
            answers(),
        )
    }

    @Test
    fun `what they ask for is done and answered`() {
        ask(
            CoreExtensionErrand.OpenDocument(1, "/a", null, "", null, 0),
            CoreExtensionErrand.OpenDocument(2, "/no", null, "", null, 0),
            CoreExtensionErrand.ReadClipboard(3),
            CoreExtensionErrand.OpenLink(4, "https://a.b"),
            CoreExtensionErrand.OpenLink(5, "intent:cualquiera"),
            CoreExtensionErrand.Run(6, CoreExtensionCall("editor.action.formatDocument")),
            CoreExtensionErrand.Run(7, CoreExtensionCall("no.existe")),
        )
        val expected = listOf(
            1L to CoreExtensionAnswer.Done,
            2L to CoreExtensionAnswer.Refused("no existe"),
            3L to CoreExtensionAnswer.Text("copiado"),
            4L to CoreExtensionAnswer.Done,
            5L to CoreExtensionAnswer.Nothing,
            6L to CoreExtensionAnswer.Nothing,
            7L to CoreExtensionAnswer.Refused("command 'no.existe' not found"),
        )
        assertEquals(expected, answers())
        assertEquals(listOf<Any>(KeyCommand.FORMAT_DOCUMENT), host.done)

        runtime.run(CoreExtensionCall("extension.open", "[\"a.b\"]"))
        runtime.run(CoreExtensionCall("a.saludar"))
        assertEquals("ficha a.b", host.done.last())
        assertEquals(CoreExtensionCall("a.saludar"), core.log.last())
    }

    /** Un sitio propio con dos vistas y otra en el explorador. */
    private fun plantGarden() {
        val beds = CoreExtensionView("beds", "Beds", collapses = true, isLoaded = true)
        core.containers = listOf(
            CoreViewContainer("explorer", views = listOf(CoreExtensionView("weeds", "Weeds", startsClosed = true))),
            CoreViewContainer("garden", "Garden", views = listOf(beds, CoreExtensionView("tools", "Tools", startsClosed = true))),
            CoreViewContainer("shed", "Shed", views = listOf(CoreExtensionView("spades", "Spades", startsClosed = true))),
        )
        core.trees["beds"] = CoreViewTree(1, listOf(row("1", isOpen = true, context = "bed"), row("1.1", 1, context = "flower"), row("2", isOpen = false, context = "bed")))
        core.menus["view/item/context"] = listOf(
            CoreExtensionMenuItem(CoreExtensionCall("water"), "Water", group = "inline@1"),
            CoreExtensionMenuItem(CoreExtensionCall("dig"), "Dig"),
        )
        core.welcome = listOf(CoreWelcomeLine(listOf(CoreWelcomeLine.Part("Nothing")), isButton = false, isEnabled = true))
        runtime.sideViews.refresh()
        core.log.clear()
    }

    private fun row(handle: String, depth: Int = 0, isOpen: Boolean? = null, icon: CoreRowIcon? = null, context: String = "") =
        CoreViewRow(handle, depth, handle, isOpen = isOpen, icon = icon, context = context)

    private fun visit(container: String) {
        host.state = controller.showContainer(state, container)
        runtime.sideViews.changed()
    }

    private fun rowsOf(view: String) = state.running.views[view]?.rows.orEmpty().map { it.handle }

    @Test
    fun `a view is only asked for while it is seen`() {
        plantGarden()
        assertEquals(emptySet<String>(), state.visibleViews())
        visit("garden")
        assertEquals(listOf<Any>("beds" to CoreViewEvent.Shown(true)), core.log)
        assertEquals(listOf("1", "1.1", "2"), rowsOf("beds"))
        assertEquals(setOf("bed", "flower"), state.running.views["beds"]!!.inline.keys)
        core.log.clear()

        // La única de un sitio está siempre abierta, y lo que se vio antes sigue ahí para la vuelta.
        visit("shed")
        assertEquals(setOf<Any>("beds" to CoreViewEvent.Shown(false), "spades" to CoreViewEvent.Shown(true)), core.log.toSet())
        assertEquals("Nothing", state.running.views["spades"]!!.welcome.single().parts.single().text)
        assertEquals(listOf("1", "1.1", "2"), rowsOf("beds"))

        core.log.clear()
        runtime.pause()
        assertEquals(listOf<Any>("spades" to CoreViewEvent.Shown(false)), core.log)
        runtime.attend()
        assertTrue("spades" to CoreViewEvent.Shown(true) in core.log)
        host.state = controller.selectContainer(state, "shed")
        assertEquals(null, state.shownContainer)
    }

    @Test
    fun `folding does not wait for the extension`() {
        plantGarden()
        visit("garden")
        core.log.clear()
        runtime.sideViews.fold("beds", "1", isOpen = false)
        assertEquals(listOf("1", "2"), rowsOf("beds"))
        core.trees["beds"] = CoreViewTree(2, listOf(row("1", isOpen = false), row("2", isOpen = true), row("2.1", 1)))
        ask()
        assertEquals(listOf("1", "2", "2.1"), rowsOf("beds"))
        runtime.sideViews.foldAll("beds")
        assertEquals(listOf("1", "2"), rowsOf("beds"))
        assertEquals(listOf<Any>("beds" to CoreViewEvent.Folded("1", false), "beds" to CoreViewEvent.AllFolded), core.log)
    }

    @Test
    fun `the buttons of a row are not in its menu`() {
        plantGarden()
        assertEquals(listOf("Dig"), runtime.sideViews.menu("beds", "1").map { it.title })
        val water = CoreExtensionMenuItem(CoreExtensionCall("water", """[{"${'$'}item":["beds","2"]}]"""), "Water", group = "inline")
        core.menus["view/item/context"] = listOf(water)
        assertEquals(water, runtime.sideViews.button("beds", "2", CoreExtensionMenuItem(CoreExtensionCall("water"), "Water", group = "inline@1")))
    }

    @Test
    fun `an extension can bring a row to the screen`() {
        plantGarden()
        ask(CoreExtensionErrand.RevealRow("weeds", "7", selects = true, takesFocus = false))
        assertEquals("explorer", state.shownContainer)
        assertEquals(setOf("weeds"), state.visibleViews())
        assertEquals("7", state.running.revealed?.handle)
        assertEquals("7", state.running.selectedRows["weeds"])
        runtime.sideViews.wasRevealed(state.running.revealed!!)
        assertEquals(null, state.running.revealed)

        assertTrue(runtime.sideViews.run("workbench.view.extension.shed"))
        assertEquals("shed", state.shownContainer)
        assertTrue(runtime.sideViews.run("tools.focus"))
        assertEquals(setOf("beds", "tools"), state.visibleViews())
        assertTrue(runtime.sideViews.run("workbench.actions.treeView.beds.collapseAll"))
        assertTrue(listOf("editor.focus", "workbench.view.extension.nothing", "water").none(runtime.sideViews::run))
    }

    @Test
    fun `a restart forgets what was in the views, not where they were`() {
        plantGarden()
        visit("garden")
        core.log.clear()
        core.trees.clear()
        runtime.sideViews.restarted()
        assertEquals(listOf<Any>("beds" to CoreViewEvent.Shown(true)), core.log)
        assertTrue(rowsOf("beds").isEmpty())
        assertEquals("garden", state.shownContainer)
    }

    @Test
    fun `the page of a view is let go when its extension stops`() {
        val page = CoreExtensionView("page", "Page", page = 5)
        core.containers = listOf(CoreViewContainer("garden", "Garden", views = listOf(page)))
        runtime.sideViews.refresh()
        visit("garden")
        assertEquals(5L, state.running.containers.single().views.single().page)
        core.log.clear()
        runtime.pause()
        runtime.attend()
        assertTrue(host.done.isEmpty() && core.log.none { it is Pair<*, *> })
        core.containers = listOf(CoreViewContainer("garden", "Garden", views = listOf(page.copy(page = null))))
        ask()
        assertEquals(listOf<Any>("olvidar 5"), host.done)
    }

    @Test
    fun `icons line up with the arrows only when no row next to them has both`() {
        val file = CoreRowIcon.OfFile("a.txt", isFolder = false)
        val folder = CoreRowIcon.OfFile("src", isFolder = true)
        val rows = listOf(row("dir", isOpen = true, icon = folder), row("in", 1, icon = file), row("file", icon = file), row("plain"))
        assertEquals(listOf("plain"), rows.filter(RowSpacing(rows, hasFolderIcons = false)::keepsArrowSpace).map { it.handle })
        assertEquals(listOf("file", "plain"), rows.filter(RowSpacing(rows, hasFolderIcons = true)::keepsArrowSpace).map { it.handle })
        assertTrue(rows.drop(1).let { flat -> flat.none(RowSpacing(flat, hasFolderIcons = true)::keepsArrowSpace) })
    }

    @Test
    fun `a terminal gets what was written before it was ready`() {
        ask(
            CoreExtensionErrand.TerminalOpened(1, "npm", null),
            CoreExtensionErrand.TerminalText(1, "npm "),
            CoreExtensionErrand.TerminalShown(1),
            CoreExtensionErrand.TerminalText(1, "test\r"),
        )
        host.terminalReady!!(7)
        assertEquals(listOf<Any>("7<npm test\r", "ver 7"), host.done)
        core.log.clear()
        runtime.terminalsChanged(setOf(7))
        runtime.terminalsChanged(emptySet())
        runtime.terminalsChanged(emptySet())
        assertEquals(listOf<Any>("closed 1"), core.log)
    }

    @Test
    fun `one that does not start says so once`() {
        core.board = core.board.copy(extensions = listOf(CoreRunningExtension("a.b", isActive = false, error = "falta algo")))
        ask()
        ask()
        assertTrue("falta algo" in state.running.notices.single().text)
        host.state = state.copy(agentStatus = state.agentStatus.copy(connected = false))
        runtime.update()
        assertTrue(state.running.notices.isEmpty() && !state.running.board.isRunning)
    }

    @Test
    fun `icons in a text become letters of the icon font`() {
        val text = IconText.parse("$(check) Listo $(sync~spin) $(no-existe)")
        assertEquals("\uEAB2 Listo \uEA77 $(no-existe)", text.text)
        assertEquals(listOf(0..0, 8..8), text.icons)
        assertEquals("Listo  $(no-existe)", text.plain)
    }
}
