package dev.valcode.ide.git

import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreGitAvailability
import dev.valcode.ide.bridge.CoreGitFileChange
import dev.valcode.ide.bridge.CoreGitOutcome
import dev.valcode.ide.bridge.CoreGitOutcomeKind
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.bridge.reason
import dev.valcode.ide.l10n.t
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.GitDecision
import dev.valcode.ide.ui.workbench.GitQuestion
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import java.util.concurrent.Executor

/**
 * Lleva a Git lo que se pide en la interfaz y deja el resultado en el estado. Sus funciones se llaman
 * desde el hilo principal y no esperan a Git.
 */
class SourceControl(
    private val core: ValCodeCoreClient,
    private val controller: WorkbenchController,
    private val quickWorker: Executor,
    /** Para lo que puede tardar minutos: no hace esperar al explorador ni al servidor de lenguaje. */
    private val slowWorker: Executor,
    private val mainThread: Executor,
    private val host: Host,
) {
    interface Host {
        var state: WorkbenchUiState?

        /** Git cambió archivos: hay que releer las pestañas y el explorador. */
        fun filesChanged()
        fun repaintEditors()
        fun runInTerminal(command: String, folder: String)
        fun openFolder(path: String)
        fun openFile(path: String)
        fun connectTermux()
    }

    /** Lo que quedó a medias mientras la persona contesta algo. */
    private var afterAnswer: (() -> Unit)? = null

    fun refresh() {
        val asked = host.state ?: return
        val docId = asked.activeTab()?.docId
        quickWorker.execute {
            val status = core.gitStatus(asked.workspaceRoot)
            if (docId != null) runCatching { core.gitRefreshFileMarkers(docId, asked.workspaceRoot) }
            mainThread.execute {
                // Si entretanto se abrió otra carpeta, esto ya no es suyo.
                host.state?.takeIf { it.workspaceRoot == asked.workspaceRoot }?.let { host.state = withStatus(it, status) }
                host.repaintEditors()
            }
        }
    }

    /** Si Termux dejó de contestar un momento, vale más lo último que se supo que un panel vacío. */
    private fun withStatus(state: WorkbenchUiState, status: CoreGitStatus): WorkbenchUiState =
        if (status.availability == CoreGitAvailability.UNREACHABLE && state.gitStatus.isRepo) state else controller.updateGitStatus(state, status)

    fun editMessage(text: String) {
        host.state = host.state?.copy(gitCommitMessage = text, gitNotice = null)
    }

    fun closeNotice() {
        host.state = host.state?.copy(gitNotice = null)
    }

    /** Hace [actions] una tras otra mientras salgan bien, en [folder] o en el proyecto; luego, [then]. */
    fun run(actions: List<CoreGitAction>, folder: String? = null, then: ((CoreGitOutcome) -> Unit)? = null) {
        val asked = host.state ?: return
        if (asked.gitTask != null || actions.isEmpty()) return
        host.state = asked.copy(gitTask = actions.first().progress, gitNotice = null)
        val docId = asked.activeTab()?.docId
        val worker = if (actions.any { it.isSlow }) slowWorker else quickWorker
        worker.execute {
            var outcome = DONE
            for (action in actions) {
                outcome = runCatching { core.gitRun(folder ?: asked.workspaceRoot, action) }
                    .getOrElse { CoreGitOutcome(CoreGitOutcomeKind.FAILED, it.reason) }
                if (outcome.kind != CoreGitOutcomeKind.DONE) break
            }
            val status = core.gitStatus(asked.workspaceRoot)
            if (docId != null) runCatching { core.gitRefreshFileMarkers(docId, asked.workspaceRoot) }
            mainThread.execute {
                val now = host.state ?: return@execute
                val updated = if (now.workspaceRoot == asked.workspaceRoot) withStatus(now, status) else now
                host.state = updated.copy(gitTask = null)
                host.repaintEditors()
                tell(outcome) { run(actions, folder, then) }
                if (actions.any { it.changesFiles }) host.filesChanged()
                if (outcome.kind == CoreGitOutcomeKind.DONE) then?.invoke(outcome)
            }
        }
    }

    fun run(action: CoreGitAction, then: ((CoreGitOutcome) -> Unit)? = null) = run(listOf(action), then = then)

    private fun tell(outcome: CoreGitOutcome, retry: () -> Unit) {
        val state = host.state ?: return
        host.state = when (outcome.kind) {
            CoreGitOutcomeKind.DONE ->
                if (outcome.message.isBlank()) state else controller.setStatusMessage(state, outcome.message)
            CoreGitOutcomeKind.NEEDS_LOGIN -> {
                val command = outcome.command
                if (command == null) {
                    failed(state, outcome.message)
                } else {
                    val prompt = WorkbenchOverlay.GitPrompt(
                        title = t("Entra en tu cuenta"),
                        text = outcome.message,
                        confirmLabel = t("Abrir la terminal"),
                        decision = GitDecision.Terminal(command),
                    )
                    controller.setOverlay(state, prompt)
                }
            }
            CoreGitOutcomeKind.NEEDS_IDENTITY -> {
                afterAnswer = retry
                controller.setOverlay(state, WorkbenchOverlay.GitIdentityDialog)
            }
            CoreGitOutcomeKind.NEEDS_REMOTE -> {
                afterAnswer = retry
                controller.setOverlay(state, WorkbenchOverlay.GitInput(GitQuestion.REMOTE_URL))
            }
            CoreGitOutcomeKind.CONFLICTS -> {
                val message = state.gitCommitMessage.ifBlank { t("Combinar los cambios de {0}", state.gitStatus.upstream) }
                failed(state, outcome.message).copy(gitCommitMessage = message)
            }
            CoreGitOutcomeKind.FAILED -> failed(state, outcome.message)
        }
    }

    private fun failed(state: WorkbenchUiState, message: String): WorkbenchUiState =
        controller.setStatusMessage(state, "Git: $message").copy(gitNotice = message)

    private fun refuse(message: String) {
        host.state = host.state?.copy(gitNotice = message)
    }

    /** Confirma lo preparado o, si no hay nada preparado, todo lo que cambió. */
    fun commit(andSync: Boolean, evenIfUnsaved: Boolean = false) {
        val state = host.state ?: return
        val status = state.gitStatus
        val everything = status.staged.isEmpty()
        // Quedarse en todo con lo propio no deja cambios, pero la fusión hay que confirmarla igual.
        val isEmpty = everything && status.unstaged.isEmpty() && status.untracked.isEmpty()
        if (isEmpty && status.mergeMessage == null) return refuse(t("No hay cambios que confirmar."))
        if (status.unstaged.any { it.isConflict }) {
            return refuse(t("Quedan archivos en conflicto. Resuélvelos y prepáralos antes de confirmar."))
        }
        if (state.gitCommitMessage.isBlank()) return refuse(t("Escribe un mensaje que diga qué cambiaste."))

        val inCommit = (if (everything) status.unstaged + status.untracked else status.staged).mapTo(HashSet()) { it.fullPath }
        val unsaved = state.allTabs().filter { it.isDirty && it.path in inCommit }.map { it.title }
        if (unsaved.isNotEmpty() && !evenIfUnsaved) {
            val prompt = WorkbenchOverlay.GitPrompt(
                title = t("Hay cambios sin guardar"),
                text = t("Lo que no guardaste en {0} no entrará en el commit.", unsaved.joinToString()),
                confirmLabel = t("Confirmar igualmente"),
                decision = GitDecision.Commit(andSync),
            )
            host.state = controller.setOverlay(state, prompt)
            return
        }
        run(CoreGitAction.Commit(state.gitCommitMessage, everything)) {
            host.state = host.state?.copy(gitCommitMessage = "")
            if (andSync) syncOrPublish()
        }
    }

    /** Sube y baja lo que falte; una rama que solo está aquí se publica. */
    fun syncOrPublish() {
        val status = host.state?.gitStatus ?: return
        run(if (status.upstream.isEmpty()) CoreGitAction.Publish else CoreGitAction.Sync)
    }

    /** Prepara [changes]; si alguno tiene aún las marcas de un conflicto, pregunta antes, como VS Code. */
    fun stage(changes: List<CoreGitFileChange>, action: CoreGitAction = CoreGitAction.Stage(changes.map { it.relPath })) {
        val conflicts = changes.filter { it.isConflict }
        if (conflicts.isEmpty()) return run(action)
        quickWorker.execute {
            val unresolved = runCatching { core.filesWithConflicts(conflicts.map { it.fullPath }) }.getOrDefault(emptyList())
            mainThread.execute {
                val state = host.state ?: return@execute
                if (unresolved.isEmpty()) return@execute run(action)
                val prompt = WorkbenchOverlay.GitPrompt(
                    title = t("Quedan conflictos sin resolver"),
                    text = t("Tal como está guardado, en {0} siguen los dos lados y las marcas de Git, y entrarían así en el commit.", unresolved.joinToString { it.substringAfterLast('/') }),
                    confirmLabel = t("Preparar igualmente"),
                    decision = GitDecision.Run(listOf(action)),
                )
                host.state = controller.setOverlay(state, prompt)
            }
        }
    }

    fun stageAll() = stage(host.state?.gitStatus?.unstaged.orEmpty(), CoreGitAction.StageAll)

    fun askDiscard(changes: List<CoreGitFileChange>) {
        val state = host.state ?: return
        val (new, edited) = changes.partition { it.isNew }
        if (changes.isEmpty()) return
        val name = changes.first().relPath.substringAfterLast('/')
        val prompt = WorkbenchOverlay.GitPrompt(
            title = when {
                changes.size > 1 -> t("¿Descartar los cambios de {0} archivos?", changes.size)
                new.isEmpty() -> t("¿Descartar los cambios de «{0}»?", name)
                else -> t("¿Borrar «{0}»?", name)
            },
            text = when {
                new.isEmpty() -> t("Se perderá lo que escribiste desde la última vez que lo preparaste o confirmaste.")
                edited.isEmpty() -> t("Git no tiene ninguna copia: no se podrá recuperar.")
                else -> t("Los nuevos ({0}) se borrarán y Git no tiene ninguna copia de ellos.", new.size)
            },
            confirmLabel = if (edited.isEmpty()) t("Borrar") else t("Descartar"),
            decision = GitDecision.Run(
                listOfNotNull(
                    CoreGitAction.Discard(edited.map { it.relPath }).takeIf { edited.isNotEmpty() },
                    CoreGitAction.DeleteNew(new.map { it.relPath }).takeIf { new.isNotEmpty() },
                ),
            ),
            isDestructive = true,
        )
        host.state = controller.setOverlay(state, prompt)
    }

    fun decide(decision: GitDecision) {
        val state = controller.setOverlay(host.state ?: return, WorkbenchOverlay.None)
        host.state = state
        when (decision) {
            is GitDecision.Run -> run(decision.actions)
            is GitDecision.Commit -> commit(decision.andSync, evenIfUnsaved = true)
            is GitDecision.Terminal -> host.runInTerminal(decision.command, state.workspaceRoot)
        }
    }

    fun setIdentity(name: String, email: String) {
        if (name.isBlank() || email.isBlank()) return
        host.state = host.state?.let { controller.setOverlay(it, WorkbenchOverlay.None) }
        val retry = afterAnswer
        run(CoreGitAction.SetIdentity(name, email)) { retry?.invoke() }
    }

    /** Elegir a qué rama cambiar o, con [toMerge], cuál traer a la actual. */
    fun pickBranch(toMerge: Boolean = false) {
        val state = host.state ?: return
        host.state = controller.setOverlay(state, WorkbenchOverlay.BranchPicker(mergeInto = state.gitStatus.branch.takeIf { toMerge }))
        quickWorker.execute {
            val found = runCatching { core.gitBranches(state.workspaceRoot) }.getOrDefault(emptyList())
            mainThread.execute {
                val now = host.state ?: return@execute
                val picker = now.overlay as? WorkbenchOverlay.BranchPicker ?: return@execute
                host.state = now.copy(overlay = picker.copy(branches = found, isLoading = false))
            }
        }
    }

    fun switchBranch(action: CoreGitAction.Switch, isCurrent: Boolean) {
        host.state = host.state?.let { controller.setOverlay(it, WorkbenchOverlay.None) }
        if (!isCurrent) run(action)
    }

    fun merge(branch: String) {
        host.state = host.state?.let { controller.setOverlay(it, WorkbenchOverlay.None) }
        run(CoreGitAction.Merge(branch))
    }

    fun ask(question: GitQuestion) {
        val state = host.state ?: return
        if (question == GitQuestion.CLONE_URL && !state.agentStatus.connected) return host.connectTermux()
        host.state = controller.setOverlay(state, WorkbenchOverlay.GitInput(question))
    }

    fun answer(question: GitQuestion, text: String) {
        val state = host.state ?: return
        host.state = controller.setOverlay(state, WorkbenchOverlay.None)
        when (question) {
            GitQuestion.NEW_BRANCH -> run(CoreGitAction.CreateBranch(text))
            GitQuestion.REMOTE_URL -> {
                val retry = afterAnswer
                run(CoreGitAction.AddRemote(text)) { retry?.invoke() }
            }
            GitQuestion.CLONE_URL -> run(listOf(CoreGitAction.Clone(text)), folder = state.agentStatus.home) { cloned ->
                cloned.folder?.let(host::openFolder)
            }
        }
    }

    /** Lo que hace VS Code al elegir un cambio: comparar o, si el archivo es nuevo, abrirlo. */
    fun open(change: CoreGitFileChange, isStaged: Boolean) {
        val state = host.state ?: return
        // Un conflicto se resuelve editando el archivo.
        if (change.isNew || change.isConflict) return host.openFile(change.fullPath)
        val source = if (isStaged) CoreCompareSource.Staged(change) else CoreCompareSource.Unstaged(change)
        host.state = controller.openPage(state, EditorPage.Comparison(change.relPath.substringAfterLast('/'), source, state.workspaceRoot))
    }

    /** Lo mismo con un archivo cualquiera del proyecto, si Git le ve cambios. */
    fun openChanges(path: String?) {
        val status = host.state?.gitStatus ?: return
        val unstaged = status.unstaged.find { it.fullPath == path }
        val change = unstaged ?: status.staged.find { it.fullPath == path }
        if (change == null) {
            host.state = host.state?.let { controller.setStatusMessage(it, t("Este archivo no tiene cambios que comparar")) }
        } else {
            open(change, isStaged = unstaged == null)
        }
    }

    private companion object {
        val DONE = CoreGitOutcome(CoreGitOutcomeKind.DONE, "")
    }
}

/** Lo que se lee mientras Git trabaja. */
private val CoreGitAction.progress: String
    get() = when (this) {
        is CoreGitAction.Clone -> t("Clonando…")
        is CoreGitAction.Commit -> t("Confirmando…")
        CoreGitAction.Fetch -> t("Mirando el servidor…")
        CoreGitAction.Pull -> t("Bajando cambios…")
        CoreGitAction.Push -> t("Subiendo cambios…")
        CoreGitAction.Sync -> t("Sincronizando…")
        CoreGitAction.Publish -> t("Publicando la rama…")
        is CoreGitAction.Switch, is CoreGitAction.CreateBranch -> t("Cambiando de rama…")
        is CoreGitAction.Merge -> t("Fusionando…")
        else -> t("Trabajando…")
    }

private val CoreGitAction.isSlow: Boolean
    get() = when (this) {
        is CoreGitAction.Clone, is CoreGitAction.Commit, CoreGitAction.Fetch, CoreGitAction.Pull, CoreGitAction.Push,
        CoreGitAction.Sync, CoreGitAction.Publish, is CoreGitAction.Merge,
        -> true
        else -> false
    }

private val CoreGitAction.changesFiles: Boolean
    get() = when (this) {
        is CoreGitAction.Discard, is CoreGitAction.DeleteNew, CoreGitAction.Pull, CoreGitAction.Sync, is CoreGitAction.Switch,
        is CoreGitAction.Merge, CoreGitAction.AbortMerge,
        -> true
        else -> false
    }
