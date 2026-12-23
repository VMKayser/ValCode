package dev.valcode.ide

import dev.valcode.ide.bridge.CoreDirEntry
import dev.valcode.ide.bridge.CoreGitAvailability
import dev.valcode.ide.bridge.CoreGitFileChange
import dev.valcode.ide.bridge.CoreGitStatus
import dev.valcode.ide.ui.workbench.ExplorerRow
import dev.valcode.ide.ui.workbench.FileTreeNode
import dev.valcode.ide.ui.workbench.GitDecorations
import dev.valcode.ide.ui.workbench.GitMark
import dev.valcode.ide.ui.workbench.TreeEdit
import dev.valcode.ide.ui.workbench.explorerRows
import dev.valcode.ide.ui.workbench.nameProblem
import dev.valcode.ide.ui.workbench.targetDir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorerTest {
    private val root = "/ws"
    private val tree = listOf(
        node(0, "/ws/docs", isDir = true),
        node(0, "/ws/src", isDir = true, isExpanded = true),
        node(1, "/ws/src/ui", isDir = true, isExpanded = true),
        node(2, "/ws/src/ui/a.kt"),
        node(1, "/ws/src/main.rs"),
        node(0, "/ws/README.md"),
    )

    private fun node(depth: Int, path: String, isDir: Boolean = false, isExpanded: Boolean = false) =
        FileTreeNode(depth, CoreDirEntry(path.substringAfterLast('/'), path, isDir, 0, ""), isExpanded)

    private fun names(edit: TreeEdit?) = explorerRows(tree, root, edit).map {
        when (it) {
            is ExplorerRow.Node -> it.node.entry.name
            is ExplorerRow.Editor -> "[${it.depth}]"
        }
    }

    @Test
    fun theNameFieldGoesWhereTheEntryWillLand() {
        assertEquals(tree.map { it.entry.name }, names(null))
        // Una carpeta nueva encabeza la suya; un archivo va detrás de las subcarpetas.
        assertEquals("src [1] ui a.kt main.rs", names(TreeEdit.Create("/ws/src", true)).slice(1..5).joinToString(" "))
        assertEquals("ui a.kt [1] main.rs", names(TreeEdit.Create("/ws/src", false)).slice(2..5).joinToString(" "))
        assertEquals("main.rs [0] README.md", names(TreeEdit.Create(root, false)).slice(4..6).joinToString(" "))
        assertEquals(0, names(TreeEdit.Create(root, true)).indexOf("[0]"))
        // Vacía o aún sin desplegar, justo debajo de ella.
        assertEquals("docs [1] src", names(TreeEdit.Create("/ws/docs", false)).slice(0..2).joinToString(" "))
        assertEquals("ui [2] main.rs", names(TreeEdit.Rename(tree[3])).slice(2..4).joinToString(" "))
    }

    @Test
    fun newEntriesGoToTheSelectedFolder() {
        assertEquals("/ws/docs", targetDir(tree, root, "/ws/docs"))
        assertEquals("/ws/src/ui", targetDir(tree, root, "/ws/src/ui/a.kt"))
        assertEquals(root, targetDir(tree, root, "/ws/README.md"))
        assertEquals(root, targetDir(tree, root, null))
    }

    @Test
    fun aTakenNameIsRejectedBeforeTouchingTheDisk() {
        val rename = TreeEdit.Rename(tree[4])
        assertTrue(nameProblem(tree, root, rename, "ui")!!.contains("Ya existe"))
        assertNull("su propio nombre vale", nameProblem(tree, root, rename, "main.rs"))
        assertNull("en otra carpeta no estorba", nameProblem(tree, root, rename, "README.md"))
        val create = TreeEdit.Create("/ws/src", false)
        assertTrue(nameProblem(tree, root, create, " main.rs ")!!.contains("Ya existe"))
        assertTrue(nameProblem(tree, root, create, "../fuera")!!.contains("válido"))
        assertNull("crea las carpetas que falten", nameProblem(tree, root, create, "nuevo/mod.rs"))
        assertTrue(nameProblem(tree, root, rename, "a/b.rs")!!.contains("/"))
    }

    @Test
    fun gitMarksReachTheFoldersAbove() {
        fun change(path: String, code: String) = CoreGitFileChange(path, "$root/$path", code)
        val git = GitDecorations(
            CoreGitStatus(
                availability = CoreGitAvailability.READY, branch = "main", ahead = 0, behind = 0,
                staged = listOf(change("src/nuevo.rs", "A")),
                unstaged = listOf(change("src/ui/a.kt", "M"), change("src/nuevo.rs", "M")),
                untracked = listOf(change("build/", "??")),
                ignored = listOf("$root/docs/salida/", "$root/registro.log"),
            ),
        )
        assertEquals(GitMark.MODIFIED, git.ofFile("/ws/src/ui/a.kt"))
        assertEquals("cambiado después de añadirlo", GitMark.MODIFIED, git.ofFile("/ws/src/nuevo.rs"))
        assertEquals(GitMark.MODIFIED, git.ofDir("/ws/src"))
        assertEquals("Git no lista lo de dentro", GitMark.UNTRACKED, git.ofFile("/ws/build/x/y.o"))
        assertEquals(GitMark.UNTRACKED, git.ofDir("/ws/build"))
        assertNull(git.ofFile("/ws/README.md"))
        assertEquals(GitMark.IGNORED, git.ofFile("/ws/registro.log"))
        assertEquals("ni lo de dentro de una carpeta ignorada", GitMark.IGNORED, git.ofFile("/ws/docs/salida/a.html"))
        assertNull("lo ignorado no señala su carpeta", git.ofDir("/ws/docs"))
    }
}
