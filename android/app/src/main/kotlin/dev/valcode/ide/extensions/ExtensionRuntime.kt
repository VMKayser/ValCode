package dev.valcode.ide.extensions

import dev.valcode.ide.bridge.CoreExtensionAnswer
import dev.valcode.ide.bridge.CoreExtensionBoard
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionErrand
import dev.valcode.ide.bridge.CoreExtensionFocus
import dev.valcode.ide.bridge.CoreExtensionHost
import dev.valcode.ide.bridge.CoreExtensionHostState
import dev.valcode.ide.bridge.CoreExtensionKeyAnswer
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.bridge.CoreExtensionPick
import dev.valcode.ide.bridge.CoreExtensionPickEvent
import dev.valcode.ide.bridge.CoreExtensionPlace
import dev.valcode.ide.bridge.CoreReference
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.bridge.CoreViewContainer
import dev.valcode.ide.bridge.reason
import dev.valcode.ide.l10n.t
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.workbench.BottomPanelTab
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** Un aviso de abajo a la derecha. */
data class ExtensionNotice(
    val key: String,
    /** 1 error, 2 aviso, 3 información. */
    val severity: Int,
    val text: String,
    val options: List<String> = emptyList(),
)

/** Lo que enseñan las extensiones que son un programa. */
data class RunningExtensions(
    val board: CoreExtensionBoard = CoreExtensionBoard(),
    val isStarting: Boolean = false,
    val notices: List<ExtensionNotice> = emptyList(),
    /** El canal que se ve en el panel de salida, o null si es el de ValCode. */
    val outputChannel: String? = null,
    val output: String = "",
    /** Los botones que ponen junto a las pestañas, por pestaña a la vista. */
    val titles: Map<Long, List<CoreExtensionMenuItem>> = emptyMap(),
    /** Dónde tienen vistas en la barra lateral. */
    val containers: List<CoreViewContainer> = emptyList(),
    /** Lo que hay en cada una de las que se han visto. */
    val views: Map<String, ViewContents> = emptyMap(),
    /** La fila elegida de cada vista. */
    val selectedRows: Map<String, String> = emptyMap(),
    /** Lo último que pidieron enseñar en una vista. */
    val revealed: RevealedRow? = null,
)

/**
 * Pone en marcha las extensiones que son un programa, les cuenta qué se ve y hace lo que piden. Sus
 * funciones se llaman desde el hilo principal y no esperan a nadie.
 */
class ExtensionRuntime(
    private val core: CoreExtensionHost,
    private val controller: WorkbenchController,
    private val storageDir: String,
    private val threads: Threads,
    private val host: Host,
) {
    class Threads(
        /** Arrancarlas puede tardar segundos. */
        val starter: Executor,
        /** Lo que se les contesta, siempre en orden. */
        val worker: Executor,
        /** Un comando dura lo que quiera su extensión: cada uno, en su hilo. */
        val commands: Executor,
        val main: Executor,
        /** Lo mismo que [main], dentro de un momento. */
        val soon: (action: () -> Unit) -> Unit,
    )

    interface Host {
        var state: WorkbenchUiState?
        fun documentsChanged(ids: List<Long>)
        fun repaintEditors()
        fun documentSaved(id: Long)
        fun reveal(docId: Long, line: Int)
        fun showPlaces(places: List<CoreReference>)

        /** Con lo que salió mal, o null si ya se ve. */
        fun openDocument(asked: CoreExtensionErrand.OpenDocument, then: (problem: String?) -> Unit)
        fun readClipboard(): String
        fun writeClipboard(text: String)
        fun openLink(uri: String): Boolean
        fun execute(command: KeyCommand)
        fun openExtension(id: String)
        fun installNode()
        fun connectTermux()

        /** La abre sin ponerla delante. Con su canal, o null si no se pudo. */
        fun openTerminal(name: String, cwd: String?, then: (channelId: Int?) -> Unit)
        fun writeToTerminal(channelId: Int, text: String)
        fun showTerminal(channelId: Int)
        fun closeTerminal(channelId: Int)

        /** No hay sitio para dos paneles, uno al lado del otro. */
        val isNarrow: Boolean
        val webviews: WebviewPages
    }

    val webviews = WebviewTabs(core, controller, host)
    val sideViews = SideViews(core, controller, threads, host)

    private class Terminal {
        var channelId: Int? = null
        var isShown = false
        var isClosed = false

        /** Lo que se escribió antes de que estuviera lista. */
        val pending = StringBuilder()
    }

    /** Lo que se está preguntando a la vista, y lo que espera a que se cierre otro cuadro. */
    private var asked: WorkbenchOverlay? = null
    private val waiting = ArrayDeque<WorkbenchOverlay>()

    /** Lo que se escribió en la lista que maneja una extensión: puede volver tarde y no debe borrar nada. */
    private val typed = HashSet<String>()
    private val noticeAnswers = HashMap<String, (option: Int?) -> Unit>()
    private val terminals = HashMap<Long, Terminal>()
    private val isWatchPending = AtomicBoolean(false)

    /** Sus atajos, con el principio de los que van en dos partes. */
    @Volatile
    private var keys: Set<String> = emptySet()

    @Volatile
    private var seen = -1L

    @Volatile
    private var watcher: Thread? = null

    @Volatile
    private var isAttending = false

    private inline fun show(change: (RunningExtensions) -> RunningExtensions) {
        host.state = host.state?.let { it.copy(running = change(it.running)) }
    }

    /** Deja en marcha las que toca: cambió el proyecto, la conexión con Termux o lo instalado. */
    fun update() {
        val state = host.state ?: return
        if (!state.agentStatus.connected) return forget()
        val project = state.workspaceRoot.takeIf { state.isTermuxWorkspace || it.startsWith("/storage/") || it.startsWith("/sdcard") }
        val hasPrograms = state.extensions.installed.any { it.hasProgram && it.isTrusted }
        show { it.copy(isStarting = hasPrograms) }
        threads.starter.execute {
            val result = runCatching { core.extensionsStart(storageDir, project) }.getOrElse { CoreExtensionHostState.Failed(it.reason) }
            threads.main.execute { started(result) }
        }
    }

    private fun started(result: CoreExtensionHostState) {
        show { it.copy(isStarting = false) }
        closeNotice(START_NOTICE)
        when (result) {
            CoreExtensionHostState.Unneeded -> {
                show { it.copy(board = CoreExtensionBoard()) }
                sideViews.refresh()
            }
            CoreExtensionHostState.Running -> {
                sideViews.restarted()
                learnKeys()
                watchSoon()
                attend()
            }
            CoreExtensionHostState.NeedsNode -> notice(
                ExtensionNotice(START_NOTICE, 2, t("Las extensiones en JavaScript necesitan Node.js en Termux."), listOf(t("Instalar Node.js"))),
            ) { if (it == 0) host.installNode() }
            is CoreExtensionHostState.Failed -> notice(
                ExtensionNotice(START_NOTICE, 1, t("Las extensiones no arrancaron: {0}", result.reason), listOf(t("Reintentar"))),
            ) { if (it == 0) update() }
        }
    }

    fun restart() {
        threads.starter.execute { runCatching { core.extensionsStop() } }
        update()
    }

    /** Sin Termux no queda nada en marcha, ni a quién contestar. */
    private fun forget() {
        noticeAnswers.clear()
        waiting.clear()
        terminals.clear()
        keys = emptySet()
        closeAsked()
        webviews.closeAll()
        // Sus sitios en la barra lateral siguen ahí, para volver a ellos al conectar.
        show { RunningExtensions(containers = it.containers) }
        sideViews.refresh()
    }

    fun trust(extension: CoreInstalledExtension, isTrusted: Boolean) {
        host.state = host.state?.let { if (it.overlay is WorkbenchOverlay.TrustExtension) it.copy(overlay = WorkbenchOverlay.None) else it }
        threads.starter.execute {
            val result = runCatching { core.trustExtension(storageDir, extension.slug, isTrusted) }
            threads.main.execute {
                val state = host.state ?: return@execute
                host.state = result.fold(
                    { controller.updateInstalledExtensions(state, it) },
                    { controller.setStatusMessage(state, t("No se pudo cambiar: {0}", it.reason)) },
                )
            }
        }
    }

    /** Se movió el cursor, se escribió algo o se ve otro documento. Lo que venga seguido se cuenta junto. */
    fun watchSoon() {
        if (host.state?.running?.board?.isRunning != true && watcher == null) return
        if (!isWatchPending.compareAndSet(false, true)) return
        threads.soon {
            isWatchPending.set(false)
            watch()
        }
    }

    private fun watch(then: () -> Unit = {}) {
        val state = host.state ?: return then()
        val shown = shownDocs(state)
        val focused = focusedDoc(state)
        threads.worker.execute {
            runCatching { core.extensionsWatch(shown, focused) }
            then()
            val titles = titlesOf(shownPlaces(state))
            threads.main.execute { show { if (it.board.isRunning) it.copy(titles = titles) else it } }
        }
    }

    private fun shownDocs(state: WorkbenchUiState): List<Long> =
        listOfNotNull(state.primaryPane, state.secondaryPane)
            .mapNotNull { pane -> pane.tabs.find { it.docId == pane.activeDocId && it.page == null }?.docId }
            .distinct()

    private fun focusedDoc(state: WorkbenchUiState): Long? = state.activeTab()?.takeIf { it.page == null }?.docId

    /** Dónde está la persona, si no es en un panel de al lado. */
    private fun focusedPlace(state: WorkbenchUiState?, focus: CoreExtensionFocus): CoreExtensionPlace =
        CoreExtensionPlace(focus, state?.let(::focusedDoc), webview = (state?.focusedPane()?.selectedTab()?.page as? EditorPage.Webview)?.id)

    /** Las pestañas a la vista en las que una extensión puede poner botones. */
    private fun shownPlaces(state: WorkbenchUiState): Map<Long, CoreExtensionPlace> =
        shownDocs(state).associateWith { CoreExtensionPlace(CoreExtensionFocus.EDITOR, it) } +
            state.shownWebviews().filterValues { it.isVisible }.keys.associate {
                EditorPage.Webview(it, "").tabId to CoreExtensionPlace(CoreExtensionFocus.ELSEWHERE, webview = it)
            }

    // Menús y atajos.

    /** Lo que ponen en un menú; sin [place], el del documento que se está editando. */
    fun menu(name: String, place: CoreExtensionPlace? = null): List<CoreExtensionMenuItem> {
        val at = place ?: focusedPlace(host.state, CoreExtensionFocus.EDITOR)
        return runCatching { core.extensionMenu(name, at) }.getOrDefault(emptyList())
    }

    private fun titlesOf(places: Map<Long, CoreExtensionPlace>): Map<Long, List<CoreExtensionMenuItem>> = places.mapValues { (_, place) ->
        val runs = menu("editor/title/run", place)
        // Como en VS Code, para ejecutar hay un solo botón, el primero.
        runs.take(1) + menu("editor/title", place) + runs.drop(1).map { it.copy(icon = null) }
    }.filterValues { it.isNotEmpty() }

    private fun learnKeys() = threads.worker.execute {
        val all = runCatching { core.extensionKeys() }.getOrDefault(emptyList())
        keys = all.flatMap { listOf(it, it.substringBefore(' ')) }.toSet()
    }

    /** Se pulsaron unas teclas. Si son de una extensión, al volver ya se está haciendo lo que piden. */
    fun press(pressed: String, focus: CoreExtensionFocus): CoreExtensionKeyAnswer {
        val state = host.state
        if (pressed !in keys || state == null || state.overlay != WorkbenchOverlay.None) return CoreExtensionKeyAnswer.Nothing
        val answer = runCatching { core.extensionKey(pressed, focusedPlace(state, focus)) }
            .getOrDefault(CoreExtensionKeyAnswer.Nothing)
        if (answer is CoreExtensionKeyAnswer.Runs) run(answer.call)
        return answer
    }

    // Lo que piden.

    /** Las atiende mientras se ve la app: un hilo duerme hasta que pidan o enseñen algo. */
    fun attend() {
        isAttending = true
        sideViews.resume()
        if (watcher?.isAlive == true) return
        watcher = Thread({ keepAttending() }, "ValCodeExtensions").apply {
            isDaemon = true
            start()
        }
    }

    fun pause() {
        isAttending = false
        sideViews.pause()
    }

    private fun keepAttending() {
        while (isAttending) {
            val current = runCatching { core.extensionsWait(seen, WAIT_MS) }.getOrNull() ?: break
            if (current == seen) continue
            seen = current
            attendOnce()
            // Una barra de progreso puede cambiar cien veces por segundo.
            Thread.sleep(PAUSE_MS)
        }
        watcher = null
        // Se volvió a la app justo cuando este hilo se iba.
        if (isAttending) threads.main.execute { if (host.state?.running?.board?.isRunning == true) attend() }
    }

    internal fun attendOnce() {
        val errands = runCatching { core.extensionsTake() }.getOrDefault(emptyList())
        val board = runCatching { core.extensionsBoard() }.getOrDefault(CoreExtensionBoard())
        val channel = host.state?.running?.outputChannel
        val output = channel?.let { runCatching { core.extensionOutput(it) }.getOrNull() }.orEmpty()
        val titles = host.state?.takeIf { board.isRunning }?.let { titlesOf(shownPlaces(it)) }.orEmpty()
        val views = host.state?.let(sideViews::look)
        val orphans = webviews.orphans()
        threads.main.execute {
            tellNewFailures(board)
            show { it.copy(board = board, output = if (it.outputChannel == channel) output else it.output, titles = titles) }
            if (views != null) show(views)
            errands.forEach(::attendTo)
            if (orphans.isNotEmpty()) webviews.close(orphans)
        }
        if (!board.isRunning) isAttending = false
    }

    private fun tellNewFailures(board: CoreExtensionBoard) {
        val known = host.state?.running?.board?.extensions.orEmpty().filter { it.error.isNotEmpty() }.map { it.id }.toSet()
        for (failed in board.extensions.filter { it.error.isNotEmpty() && it.id !in known }) {
            val name = host.state?.extensions?.installedById(failed.id)?.name ?: failed.id
            notice(ExtensionNotice("fallo:${failed.id}", 1, t("{0} no arrancó: {1}", name, failed.error), listOf(t("Ver la extensión")))) {
                if (it == 0) host.openExtension(failed.id)
            }
        }
    }

    private fun attendTo(errand: CoreExtensionErrand) {
        when (errand) {
            is CoreExtensionErrand.DocumentsChanged -> host.documentsChanged(errand.docIds)
            is CoreExtensionErrand.Repaint -> host.repaintEditors()
            is CoreExtensionErrand.DocumentSaved -> host.documentSaved(errand.docId)
            is CoreExtensionErrand.SettingsChanged -> host.state = host.state?.let { controller.applySettings(it, errand.settings) }
            is CoreExtensionErrand.Message -> if (errand.isModal) {
                ask(WorkbenchOverlay.ExtensionMessage(errand))
            } else {
                notice(ExtensionNotice("aviso:${errand.id}", errand.severity, errand.text, errand.options)) { option ->
                    reply(errand.id, option?.let { CoreExtensionAnswer.Index(it) } ?: CoreExtensionAnswer.Nothing)
                }
            }
            is CoreExtensionErrand.Pick -> showPick(errand.pick)
            is CoreExtensionErrand.PickClosed -> closePick(errand.id)
            is CoreExtensionErrand.OpenDocument -> host.openDocument(errand) { problem ->
                // Lo busca en cuanto se le contesta: antes hay que contarle que se ve.
                watch()
                reply(errand.id, problem?.let { CoreExtensionAnswer.Refused(it) } ?: CoreExtensionAnswer.Done)
            }
            is CoreExtensionErrand.Reveal -> host.reveal(errand.docId, errand.line)
            is CoreExtensionErrand.ShowPlaces -> host.showPlaces(errand.places)
            is CoreExtensionErrand.ReadClipboard -> reply(errand.id, CoreExtensionAnswer.Text(host.readClipboard()))
            is CoreExtensionErrand.WriteClipboard -> {
                host.writeClipboard(errand.text)
                reply(errand.id, CoreExtensionAnswer.Done)
            }
            is CoreExtensionErrand.OpenLink ->
                reply(errand.id, if (host.openLink(errand.uri)) CoreExtensionAnswer.Done else CoreExtensionAnswer.Nothing)
            is CoreExtensionErrand.Run -> {
                val isKnown = runOwn(errand.call)
                watch()
                reply(errand.id, if (isKnown) CoreExtensionAnswer.Nothing else CoreExtensionAnswer.Refused("command '${errand.call.command}' not found"))
            }
            is CoreExtensionErrand.ShowOutput -> showOutput(errand.channel)
            is CoreExtensionErrand.TerminalOpened -> openTerminal(errand)
            is CoreExtensionErrand.TerminalText -> terminals[errand.id]?.let { terminal ->
                terminal.channelId?.let { host.writeToTerminal(it, errand.text) } ?: terminal.pending.append(errand.text)
            }
            is CoreExtensionErrand.TerminalShown -> terminals[errand.id]?.let { terminal ->
                terminal.isShown = true
                terminal.channelId?.let(host::showTerminal)
            }
            is CoreExtensionErrand.TerminalClosed -> terminals.remove(errand.id)?.let { terminal ->
                terminal.isClosed = true
                terminal.channelId?.let(host::closeTerminal)
            }
            is CoreExtensionErrand.RevealRow -> sideViews.reveal(errand.view, errand.handle, errand.selects, errand.takesFocus)
            is CoreExtensionErrand.Webview -> webviews.change(errand.id, errand.change)
        }
    }

    private fun reply(id: Long, answer: CoreExtensionAnswer) =
        threads.worker.execute { runCatching { core.extensionAnswer(id, answer) } }

    private fun tell(id: Long, event: CoreExtensionPickEvent) =
        threads.worker.execute { runCatching { core.extensionPickEvent(id, event) } }

    // Avisos.

    private fun notice(notice: ExtensionNotice, onAnswer: (option: Int?) -> Unit) {
        noticeAnswers[notice.key] = onAnswer
        show { running -> running.copy(notices = running.notices.filter { it.key != notice.key } + notice) }
    }

    /** Se eligió [option], o se cerró sin elegir. */
    fun closeNotice(key: String, option: Int? = null) {
        show { running -> running.copy(notices = running.notices.filter { it.key != key }) }
        noticeAnswers.remove(key)?.invoke(option)
    }

    fun openLink(uri: String) = host.openLink(uri)

    fun connectTermux() = host.connectTermux()

    fun cancel(taskId: Long) = threads.worker.execute { runCatching { core.extensionCancel(taskId) } }

    // Cuadros que preguntan.

    private fun isSame(one: WorkbenchOverlay, other: WorkbenchOverlay): Boolean = when (one) {
        is WorkbenchOverlay.ExtensionPicker -> other is WorkbenchOverlay.ExtensionPicker && other.pick.id == one.pick.id && other.pick.isLive == one.pick.isLive
        is WorkbenchOverlay.ExtensionMessage -> other is WorkbenchOverlay.ExtensionMessage && other.message.id == one.message.id
        else -> false
    }

    /** Lo pregunta ya, o cuando se cierre lo que la persona tiene delante. */
    private fun ask(overlay: WorkbenchOverlay) {
        val state = host.state ?: return
        val isFree = state.overlay == WorkbenchOverlay.None || state.overlay is WorkbenchOverlay.QuickInput && overlay is WorkbenchOverlay.QuickInput
        if (!isFree) {
            waiting += overlay
            return
        }
        val before = asked
        asked = overlay
        typed.clear()
        host.state = state.copy(overlay = overlay, activeTopMenu = null)
        if (before != null && !isSame(before, overlay)) left(before)
    }

    /** Hay que llamarla cada vez que cambia lo que hay delante: se pudo cerrar sin contestar. */
    fun overlayChanged() {
        val overlay = host.state?.overlay ?: return
        val before = asked
        if (before != null && !isSame(before, overlay)) {
            asked = null
            left(before)
        }
        if (overlay == WorkbenchOverlay.None) waiting.removeFirstOrNull()?.let(::ask)
    }

    private fun left(overlay: WorkbenchOverlay) {
        when {
            overlay is WorkbenchOverlay.ExtensionPicker && overlay.pick.isLive -> tell(overlay.pick.id, CoreExtensionPickEvent.Hidden)
            overlay is WorkbenchOverlay.ExtensionPicker -> reply(overlay.pick.id, CoreExtensionAnswer.Nothing)
            overlay is WorkbenchOverlay.ExtensionMessage -> reply(overlay.message.id, CoreExtensionAnswer.Nothing)
        }
    }

    private fun closeAsked() {
        val open = asked ?: return
        asked = null
        host.state = host.state?.let { if (isSame(open, it.overlay)) it.copy(overlay = WorkbenchOverlay.None) else it }
    }

    private fun showPick(pick: CoreExtensionPick) {
        val fresh = WorkbenchOverlay.ExtensionPicker(pick, pick.value, pickedAtFirst(pick))
        val at = waiting.indexOfFirst { isSame(it, fresh) }
        if (at >= 0) {
            waiting[at] = fresh
            return
        }
        val open = host.state?.overlay as? WorkbenchOverlay.ExtensionPicker
        if (open == null || !isSame(open, fresh)) return ask(fresh)
        // Lo que se escribe aquí va por delante de lo que ella sabe.
        val isTheirs = pick.value != open.pick.value && pick.value !in typed
        val next = fresh.copy(
            input = if (isTheirs) pick.value else open.input,
            chosen = if (pick.items == open.pick.items) open.chosen else fresh.chosen,
        )
        host.state = host.state?.copy(overlay = next)
    }

    private fun pickedAtFirst(pick: CoreExtensionPick): Set<Int> =
        if (pick.picksMany) pick.items.indices.filter { pick.items[it].isPicked }.toSet() else emptySet()

    private fun closePick(id: Long) {
        fun isIt(overlay: WorkbenchOverlay?) = overlay is WorkbenchOverlay.ExtensionPicker && overlay.pick.isLive && overlay.pick.id == id
        waiting.removeAll(::isIt)
        if (isIt(asked)) closeAsked()
    }

    fun pickTyped(text: String) {
        val open = host.state?.overlay as? WorkbenchOverlay.ExtensionPicker ?: return
        if (!open.pick.isLive) return
        typed += text
        tell(open.pick.id, CoreExtensionPickEvent.Typed(text))
    }

    /** Pulsar una fila la elige, o la marca si se pueden elegir varias. */
    fun pick(index: Int) {
        val open = host.state?.overlay as? WorkbenchOverlay.ExtensionPicker ?: return
        if (!open.pick.picksMany) return accept(open, listOf(index))
        val chosen = if (index in open.chosen) open.chosen - index else open.chosen + index
        host.state = host.state?.copy(overlay = open.copy(chosen = chosen))
    }

    /** Vale lo marcado, o lo escrito. */
    fun accept() {
        val open = host.state?.overlay as? WorkbenchOverlay.ExtensionPicker ?: return
        accept(open, open.chosen.sorted())
    }

    private fun accept(open: WorkbenchOverlay.ExtensionPicker, chosen: List<Int>) {
        // La cierra ella cuando quiera: puede dar paso a otra lista.
        if (open.pick.isLive) return tell(open.pick.id, CoreExtensionPickEvent.Accepted(chosen))
        closeAsked()
        reply(open.pick.id, if (open.pick.isList) CoreExtensionAnswer.Picked(chosen) else CoreExtensionAnswer.Text(open.input))
    }

    fun answer(asked: WorkbenchOverlay.ExtensionMessage, option: Int) {
        closeAsked()
        reply(asked.message.id, CoreExtensionAnswer.Index(option))
    }

    // Comandos.

    fun run(call: CoreExtensionCall) {
        if (runOwn(call)) return
        if (host.state?.agentStatus?.connected != true) {
            notice(ExtensionNotice("sin-termux", 2, t("Las extensiones se ejecutan en Termux, y no está conectado."), listOf(t("Conectar Termux")))) {
                if (it == 0) host.connectTermux()
            }
            return
        }
        // Antes, lo último que se escribió o seleccionó: puede que trabaje con eso.
        watch {
            threads.commands.execute {
                runCatching { core.extensionRun(call) }.onFailure { error ->
                    threads.main.execute { notice(ExtensionNotice("orden:${call.command}", 1, error.reason)) {} }
                }
            }
        }
    }

    /** Lo hace ValCode si es de los comandos de VS Code que conoce. */
    private fun runOwn(call: CoreExtensionCall): Boolean {
        val command = EditorCommands.find(call.command)
        val argument = EditorCommands.firstText(call.arguments)
        when {
            call.command == "workbench.action.openSettings" && argument != null ->
                host.state = host.state?.let { controller.openSettings(it, argument) }
            call.command in EditorCommands.OPEN_EXTENSION && argument != null -> host.openExtension(argument)
            call.command in EditorCommands.RESTART -> restart()
            call.command in EditorCommands.SHOW_OUTPUT -> showOutput(host.state?.running?.outputChannel)
            command != null -> host.execute(command)
            else -> return sideViews.run(call.command)
        }
        return true
    }

    // El panel de salida.

    fun showOutput(channel: String?) {
        host.state = host.state?.let { controller.selectPanelTab(it, BottomPanelTab.OUTPUT) }
        pickOutput(channel)
    }

    fun pickOutput(channel: String?) {
        show { it.copy(outputChannel = channel, output = "") }
        if (channel == null) return
        threads.worker.execute {
            val text = runCatching { core.extensionOutput(channel) }.getOrDefault("")
            threads.main.execute { show { if (it.outputChannel == channel) it.copy(output = text) else it } }
        }
    }

    // Terminales.

    private fun openTerminal(errand: CoreExtensionErrand.TerminalOpened) {
        val terminal = Terminal()
        terminals[errand.id] = terminal
        host.openTerminal(errand.name.ifEmpty { "sh" }, errand.cwd) { channelId ->
            when {
                channelId == null -> terminalGone(errand.id)
                terminal.isClosed -> host.closeTerminal(channelId)
                else -> {
                    terminal.channelId = channelId
                    if (terminal.pending.isNotEmpty()) host.writeToTerminal(channelId, terminal.pending.toString())
                    if (terminal.isShown) host.showTerminal(channelId)
                }
            }
        }
    }

    private fun terminalGone(id: Long) {
        terminals.remove(id)
        threads.worker.execute { runCatching { core.extensionTerminalClosed(id) } }
    }

    /** Quedan abiertas las de esos canales. */
    fun terminalsChanged(open: Set<Int>) {
        terminals.filterValues { terminal -> terminal.channelId?.let { it !in open } == true }.keys.toList().forEach(::terminalGone)
    }

    private companion object {
        const val START_NOTICE = "arranque"
        const val WAIT_MS = 60_000
        const val PAUSE_MS = 60L
    }
}
