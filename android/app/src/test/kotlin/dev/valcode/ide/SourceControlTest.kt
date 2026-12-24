package dev.valcode.ide

import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreGitAction
import dev.valcode.ide.bridge.CoreGitAvailability
import dev.valcode.ide.bridge.CoreGitFileChange
import dev.valcode.ide.bridge.CoreGitOutcome
import dev.valcode.ide.bridge.CoreGitOutcomeKind
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.git.SourceControl
import dev.valcode.ide.ui.workbench.EditorPage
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

        override fun gitStatus(workspaceRoot: String) = status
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
}
