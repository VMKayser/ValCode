package dev.valcode.ide

import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreConflictSide
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreGitAvailability
import dev.valcode.ide.bridge.CoreGitBranch
import dev.valcode.ide.bridge.CoreGitFileChange
import dev.valcode.ide.bridge.CoreGitOutcome
import dev.valcode.ide.bridge.CoreGitOutcomeKind
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.git.SourceControl
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.overlays.branchItems
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.GitDecision
import dev.valcode.ide.ui.workbench.GitQuestion
import dev.valcode.ide.ui.workbench.WorkbenchController
import dev.valcode.ide.ui.workbench.WorkbenchOverlay
import dev.valcode.ide.ui.workbench.WorkbenchUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceControlTest {
    private val edited = CoreGitFileChange("src/a.rs", "/ws/src/a.rs", "M")
    private val new = CoreGitFileChange("b.txt", "/ws/b.txt", "??")

    /** Un Git de mentira: apunta lo que se le pide y contesta lo que toque. */
    private class FakeGit(private val base: ValCodeCoreClient = WorkbenchStateTest.FakeCoreClient()) : ValCodeCoreClient by base {
        val done = mutableListOf<CoreGitAction>()
        val answers = ArrayDeque<CoreGitOutcome>()
        var status = CoreGitStatus.EMPTY.copy(availability = CoreGitAvailability.READY, branch = "main", upstream = "origin/main")

        var branches = emptyList<CoreGitBranch>()
        var unresolved = emptyList<String>()

        override fun filesWithConflicts(paths: List<String>) = paths.filter { it in unresolved }

        override fun gitStatus(workspaceRoot: String) = status
        override fun gitBranches(workspaceRoot: String) = branches
        override fun gitRun(folder: String, action: CoreGitAction): CoreGitOutcome {
            done += action
            return answers.removeFirstOrNull() ?: CoreGitOutcome(CoreGitOutcomeKind.DONE, "")
        }
    }

    private class FakeHost(override var state: WorkbenchUiState?) : SourceControl.Host {
        var commands = mutableListOf<String>()
        override fun filesChanged() = Unit
        override fun repaintEditors() = Unit
        override fun runInTerminal(command: String, folder: String) { commands += command }
        override fun openFolder(path: String) = Unit
        override fun openFile(path: String) = Unit
        override fun connectTermux() = Unit
    }

    private val git = FakeGit()
    private val controller = WorkbenchController(git)
    private val host = FakeHost(controller.initialState("/ws", null, openStarterFile = false))
    private val slowTasks = ArrayDeque<Runnable>()
    private val control = SourceControl(git, controller, Runnable::run, { slowTasks += it }, Runnable::run, host)
    private val state get() = host.state!!

    private fun has(vararg unstaged: CoreGitFileChange, staged: List<CoreGitFileChange> = emptyList()) {
        git.status = git.status.copy(unstaged = unstaged.filter { !it.isNew }, untracked = unstaged.filter { it.isNew }, staged = staged)
        control.refresh()
    }

    private fun finishSlowTasks() {
        while (slowTasks.isNotEmpty()) slowTasks.removeFirst().run()
    }

    @Test
    fun `commits what is staged or everything, and syncs if asked`() {
        has(edited, new)
        control.commit(andSync = false)
        assertTrue(state.gitNotice!!.contains("mensaje"))
        control.editMessage("Arregla a")
        control.commit(andSync = true)
        assertEquals("Confirmando…", state.gitTask)
        // Mientras trabaja no empieza otra cosa.
        control.run(CoreGitAction.Push)
        finishSlowTasks()
        assertEquals(listOf(CoreGitAction.Commit("Arregla a", everything = true), CoreGitAction.Sync), git.done)
        assertEquals("", state.gitCommitMessage)
        assertNull(state.gitTask)

        git.done.clear()
        has(new, staged = listOf(edited))
        control.editMessage("Solo a")
        control.commit(andSync = false)
        finishSlowTasks()
        assertEquals(listOf(CoreGitAction.Commit("Solo a", everything = false)), git.done)
    }

    @Test
    fun `conflicts and failures stop the commit and keep the message`() {
        has(edited.copy(statusCode = "U"))
        control.editMessage("Combina")
        control.commit(andSync = false)
        assertTrue(git.done.isEmpty() && state.gitNotice!!.contains("conflicto"))

        has(edited)
        git.answers += CoreGitOutcome(CoreGitOutcomeKind.FAILED, "algo raro")
        control.commit(andSync = true)
        finishSlowTasks()
        assertEquals(1, git.done.size)
        assertEquals("algo raro", state.gitNotice)
        assertEquals("Combina", state.gitCommitMessage)
    }

    @Test
    fun `what was missing is asked and then it goes on`() {
        has(edited)
        control.editMessage("Primero")
        git.answers += CoreGitOutcome(CoreGitOutcomeKind.NEEDS_IDENTITY, "")
        control.commit(andSync = false)
        finishSlowTasks()
        assertEquals(WorkbenchOverlay.GitIdentityDialog, state.overlay)
        control.setIdentity("Ana", "ana@example.com")
        finishSlowTasks()
        val commit = CoreGitAction.Commit("Primero", everything = true)
        assertEquals(listOf(commit, CoreGitAction.SetIdentity("Ana", "ana@example.com"), commit), git.done)
        assertEquals("", state.gitCommitMessage)

        git.done.clear()
        git.answers += CoreGitOutcome(CoreGitOutcomeKind.NEEDS_REMOTE, "")
        control.run(CoreGitAction.Publish)
        finishSlowTasks()
        assertEquals(WorkbenchOverlay.GitInput(GitQuestion.REMOTE_URL), state.overlay)
        control.answer(GitQuestion.REMOTE_URL, "https://example.com/a.git")
        finishSlowTasks()
        assertEquals(CoreGitAction.Publish, git.done.last())

        git.answers += CoreGitOutcome(CoreGitOutcomeKind.NEEDS_LOGIN, "entra", command = "git push")
        control.run(CoreGitAction.Push)
        finishSlowTasks()
        control.decide((state.overlay as WorkbenchOverlay.GitPrompt).decision)
        assertEquals(listOf("git push"), host.commands)
    }

    @Test
    fun `discarding always asks and separates new files`() {
        has(edited, new)
        control.askDiscard(listOf(edited, new))
        assertTrue(git.done.isEmpty())
        val prompt = state.overlay as WorkbenchOverlay.GitPrompt
        assertTrue(prompt.isDestructive && prompt.text.contains("se borrarán"))
        control.decide(prompt.decision)
        assertEquals(listOf(CoreGitAction.Discard(listOf("src/a.rs")), CoreGitAction.DeleteNew(listOf("b.txt"))), git.done)
        assertEquals(WorkbenchOverlay.None, state.overlay)
    }

    @Test
    fun `picking a change opens one comparison tab per file and side`() {
        has(edited)
        control.open(edited, isStaged = false)
        control.open(edited, isStaged = false)
        control.open(edited, isStaged = true)
        val pages = state.focusedPane().tabs.map { it.page }
        assertEquals(
            listOf(
                EditorPage.Comparison("a.rs", CoreCompareSource.Unstaged(edited), "/ws"),
                EditorPage.Comparison("a.rs", CoreCompareSource.Staged(edited), "/ws"),
            ),
            pages,
        )
        control.openChanges("/ws/otro.rs")
        assertEquals(2, state.focusedPane().tabs.size)

        val disk = controller.openPage(state, EditorPage.Comparison("n.txt", CoreCompareSource.Disk(7), "/ws"))
        assertEquals(2, controller.closeComparisonsWithDisk(disk, 7).focusedPane().tabs.size)
    }

    @Test
    fun `a status of another folder is ignored`() {
        val late = ArrayDeque<Runnable>()
        val slow = SourceControl(git, controller, { late += it }, { late += it }, Runnable::run, host)
        slow.refresh()
        host.state = state.copy(workspaceRoot = "/otra")
        late.removeFirst().run()
        assertEquals(CoreGitAvailability.UNKNOWN, state.gitStatus.availability)
    }

    @Test
    fun `losing Termux for a moment keeps the last known status`() {
        has(edited)
        git.status = CoreGitStatus.EMPTY.copy(availability = CoreGitAvailability.UNREACHABLE)
        control.refresh()
        assertEquals(listOf(edited), state.gitStatus.unstaged)
        git.status = CoreGitStatus.EMPTY.copy(availability = CoreGitAvailability.NO_REPOSITORY)
        control.refresh()
        assertEquals(CoreGitAvailability.NO_REPOSITORY, state.gitStatus.availability)
    }

    @Test
    fun `a merge with conflicts leaves a message ready to finish it`() {
        has(edited)
        git.answers += CoreGitOutcome(CoreGitOutcomeKind.CONFLICTS, "hay conflictos")
        control.run(CoreGitAction.Pull)
        finishSlowTasks()
        assertEquals("Combinar los cambios de origin/main", state.gitCommitMessage)
        assertEquals("hay conflictos", state.gitNotice)
    }

    @Test
    fun `another branch is chosen to merge it into this one`() {
        val branch = { name: String, isCurrent: Boolean -> CoreGitBranch(name, isRemote = '/' in name, isCurrent, 0, "algo") }
        git.branches = listOf(branch("main", true), branch("otra", false), branch("origin/mejora", false))
        control.refresh()
        control.pickBranch(toMerge = true)
        val picker = state.overlay as WorkbenchOverlay.BranchPicker
        assertEquals("main", picker.mergeInto)
        // Ni la actual ni crear una: eso es de cambiar de rama.
        val items = branchItems(picker, now = 0, control)
        assertEquals(listOf("otra", "origin/mejora"), items.map { it.label })
        assertTrue(branchItems(picker.copy(query = "nueva"), now = 0, control).isEmpty())
        items.first().onPick()
        assertEquals("Fusionando…", state.gitTask)
        finishSlowTasks()
        assertEquals(WorkbenchOverlay.None, state.overlay)
        assertEquals(CoreGitAction.Merge("otra"), git.done.single())
    }

    @Test
    fun `the message git proposes comes and goes with the merge`() {
        fun merging(message: String?) {
            git.status = git.status.copy(mergeMessage = message)
            control.refresh()
        }
        merging("Merge branch 'otra'")
        assertEquals("Merge branch 'otra'", state.gitCommitMessage)
        merging(null)
        assertEquals("", state.gitCommitMessage)

        // Lo que escribió la persona no se toca, ni vuelve lo que borró.
        control.editMessage("Mi mensaje")
        merging("Merge branch 'otra'")
        assertEquals("Mi mensaje", state.gitCommitMessage)
        control.editMessage("")
        control.refresh()
        assertEquals("", state.gitCommitMessage)
        control.editMessage("Junta otra")

        // Con todo resuelto a favor de lo propio no hay cambios, pero la fusión se confirma.
        control.commit(andSync = false)
        finishSlowTasks()
        assertEquals(CoreGitAction.Commit("Junta otra", everything = true), git.done.last())
        merging(null)
        control.editMessage("Nada")
        control.commit(andSync = false)
        assertTrue(state.gitNotice!!.contains("No hay cambios"))
    }

    @Test
    fun `staging a file that still has conflict marks asks first`() {
        val conflict = CoreGitFileChange("a.rs", "/ws/a.rs", "U")
        git.status = git.status.copy(unstaged = listOf(conflict))
        control.refresh()
        git.unresolved = listOf("/ws/a.rs")
        for (act in listOf({ control.stage(listOf(conflict)) }, { control.stageAll() })) {
            act()
            val prompt = state.overlay as WorkbenchOverlay.GitPrompt
            assertTrue(prompt.text, "a.rs" in prompt.text)
            assertTrue(git.done.isEmpty())
        }
        assertEquals(GitDecision.Run(listOf(CoreGitAction.StageAll)), (state.overlay as WorkbenchOverlay.GitPrompt).decision)

        git.unresolved = emptyList()
        control.stage(listOf(conflict))
        finishSlowTasks()
        assertEquals(CoreGitAction.Stage(listOf("a.rs")), git.done.single())
    }

    @Test
    fun `conflict commands work where there are conflicts and say so where there are none`() {
        val conflicts = object : ValCodeCoreClient by git {
            var count = 0
            val asked = mutableListOf<CoreEditorAction>()
            override fun conflictCount(docId: Long) = count
            override fun applyAction(docId: Long, action: CoreEditorAction): Long {
                asked += action
                if (action is CoreEditorAction.ResolveAllConflicts) count = 0
                return 1
            }
        }
        val controller = WorkbenchController(conflicts)
        val start = controller.executeKeyCommand(controller.initialState("/ws", null, openStarterFile = false), KeyCommand.NEW_UNTITLED_FILE, { "" }, {})
        fun after(command: KeyCommand) = controller.executeKeyCommand(start, command, { "" }, {})
        assertTrue(after(KeyCommand.NEXT_CONFLICT).statusMessage!!.contains("No hay conflictos"))
        assertTrue(after(KeyCommand.COMPARE_CONFLICTS).statusMessage!!.contains("No hay conflictos"))
        assertTrue(conflicts.asked.isEmpty())

        conflicts.count = 2
        assertTrue(after(KeyCommand.ACCEPT_BOTH_CHANGES).statusMessage!!.contains("El cursor no está"))
        val doc = start.activeTab()!!
        val compared = after(KeyCommand.COMPARE_CONFLICTS).focusedPane().selectedTab()!!.page as EditorPage.Comparison
        assertEquals(CoreCompareSource.Conflicts(doc.docId), compared.source)
        after(KeyCommand.ACCEPT_ALL_INCOMING)
        assertEquals(CoreConflictSide.INCOMING, (conflicts.asked.last() as CoreEditorAction.ResolveAllConflicts).side)
    }
}
