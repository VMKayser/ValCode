package dev.valcode.ide.ui.workbench

import dev.valcode.ide.bridge.CoreGitStatus

/** Cómo marca VS Code un archivo según Git: por orden, de lo que más importa ver a lo que menos. */
enum class GitMark(val letter: String) {
    CONFLICT("!"),
    DELETED("D"),
    MODIFIED("M"),
    ADDED("A"),
    RENAMED("R"),
    UNTRACKED("U"),
    IGNORED(""),
}

/** Marcas de Git de cada archivo, y de las carpetas que tienen dentro algo marcado. */
class GitDecorations(status: CoreGitStatus) {
    private val files = HashMap<String, GitMark>()
    private val dirs = HashMap<String, GitMark>()

    init {
        for (change in status.staged + status.unstaged) {
            mark(change.fullPath, gitMarkOf(change.statusCode))
        }
        for (change in status.untracked) {
            mark(change.fullPath.trimEnd('/'), GitMark.UNTRACKED)
        }
        // Lo ignorado sale en gris, sin señalar las carpetas de más arriba.
        for (path in status.ignored) {
            files[path.trimEnd('/')] = GitMark.IGNORED
        }
    }

    fun ofFile(path: String): GitMark? =
        // Git no lista lo que hay dentro de una carpeta sin seguimiento, solo la carpeta.
        files[path] ?: ancestorsOf(path).firstNotNullOfOrNull { files[it] }

    fun ofDir(path: String): GitMark? = dirs[path] ?: ofFile(path)

    private fun mark(path: String, mark: GitMark) {
        files.merge(path, mark, ::minOf)
        ancestorsOf(path).forEach { dirs.merge(it, mark, ::minOf) }
    }

    private fun ancestorsOf(path: String): Sequence<String> =
        generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }
            .takeWhile { it.isNotEmpty() }
}

/** La marca que corresponde a una letra de `git status`. */
internal fun gitMarkOf(statusCode: String): GitMark = when (statusCode) {
    "A" -> GitMark.ADDED
    "D" -> GitMark.DELETED
    "R", "C" -> GitMark.RENAMED
    "U" -> GitMark.CONFLICT
    "??" -> GitMark.UNTRACKED
    else -> GitMark.MODIFIED
}
