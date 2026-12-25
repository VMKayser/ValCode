package dev.valcode.ide.code

import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreLensOutcome
import dev.valcode.ide.bridge.CoreReference
import dev.valcode.ide.bridge.CoreWorkspaceChange
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.bridge.reason
import dev.valcode.ide.l10n.t
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import java.util.concurrent.Executor

/**
 * Lo que se le pide al servidor de lenguaje sobre el código del cursor: dónde se usa, cambiarle el
 * nombre en todo el proyecto y corregirlo.
 *
 * @param worker donde se espera al servidor.
 */
class CodeHelp(
    private val core: ValCodeCoreClient,
    private val controller: WorkbenchController,
    private val worker: Executor,
    private val mainThread: Executor,
    private val host: Host,
) {
    interface Host {
        var state: WorkbenchUiState?
        fun jumpTo(path: String, line: Int, colUtf16: Int)

        /** Cambió el texto de esos documentos, y quizá también archivos que no están abiertos. */
        fun documentsChanged(ids: List<Long>)

        /** Lo que quedó por hacer, si lo pide quien ofreció el cambio. */
        fun run(call: CoreExtensionCall)

        /** Lo ejecuta en una terminal nueva, con los archivos ya guardados. */
        fun runInTerminal(command: String, folder: String)
    }

    /** El último encargo: lo que conteste el anterior ya no interesa. */
    private var lastRequest = 0

    fun findReferences() = ask(t("Buscando dónde se usa…"), { core.lspReferences(it) }) { _, found -> showReferences(found) }

    fun showReferences(found: List<CoreReference>) {
        when (found.size) {
            0 -> say(t("No se usa en ningún sitio"))
            1 -> goTo(found.single())
            else -> open(WorkbenchOverlay.References(places = found))
        }
    }

    /** Hace lo que ofrece un CodeLens. */
    fun runLens(docId: Long, lens: Long) = ask(null, { core.runCodeLens(it, lens) }, docId) { _, outcome ->
        when (outcome) {
            is CoreLensOutcome.References -> showReferences(outcome.places)
            is CoreLensOutcome.Terminal -> host.runInTerminal(outcome.command, outcome.folder)
            is CoreLensOutcome.Extension -> host.run(outcome.call)
            is CoreLensOutcome.Changed -> {
                host.documentsChanged(outcome.change.documents)
                outcome.change.then?.let(host::run)
            }
            null -> Unit
        }
    }

    fun goTo(place: CoreReference) {
        open(WorkbenchOverlay.None)
        host.jumpTo(place.path, place.line, place.colUtf16)
    }

    fun askNewName() = ask(t("Mirando el nombre…"), { core.lspRenameTarget(it) }) { docId, name ->
        open(WorkbenchOverlay.RenameSymbol(docId, name))
    }

    fun rename(asked: WorkbenchOverlay.RenameSymbol) {
        val name = asked.name.trim()
        open(WorkbenchOverlay.None)
        if (name.isEmpty() || name == asked.oldName) return
        ask(t("Cambiando el nombre…"), { core.lspRename(it, name) }) { _, change ->
            changed(change, t("«{0}» ahora es «{1}»", asked.oldName, name))
        }
    }

    fun openFixes() = ask(t("Buscando correcciones…"), { core.lspCodeActions(it, byHand = true) }) { docId, found ->
        if (found.isEmpty()) say(t("No hay correcciones ni cambios para este sitio")) else open(WorkbenchOverlay.CodeActions(docId, found))
    }

    fun apply(asked: WorkbenchOverlay.CodeActions, index: Int) {
        val action = asked.actions.getOrNull(index) ?: return
        open(WorkbenchOverlay.None)
        ask(t("Aplicando…"), { core.lspApplyCodeAction(asked.docId, index) }) { _, change -> changed(change, action.title) }
    }

    private fun changed(change: CoreWorkspaceChange, what: String) {
        host.documentsChanged(change.documents)
        change.then?.let(host::run)
        // Una acción puede ser solo un comando, y él contará lo que hizo.
        if (change.then != null && change.changes == 0) return
        val where = if (change.files == 1) t("1 archivo") else t("{0} archivos", change.files)
        say(if (change.changes == 0) t("No hizo falta cambiar nada") else t("{0}: {1} cambios en {2}", what, change.changes, where))
    }

    private fun <T> ask(
        doing: String?,
        request: (docId: Long) -> T,
        docId: Long? = host.state?.activeTab()?.docId,
        onAnswer: (docId: Long, T) -> Unit,
    ) {
        if (docId == null) return
        val number = ++lastRequest
        say(doing)
        worker.execute {
            val answer = runCatching { request(docId) }
            mainThread.execute {
                if (number != lastRequest) return@execute
                answer.onSuccess {
                    say(null)
                    onAnswer(docId, it)
                }.onFailure { say(it.reason) }
            }
        }
    }

    private fun open(overlay: WorkbenchOverlay) {
        host.state = host.state?.let { controller.setOverlay(it, overlay) }
    }

    private fun say(text: String?) {
        host.state = host.state?.let { controller.setStatusMessage(it, text) }
    }
}
