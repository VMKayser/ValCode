package dev.valcode.ide.ui.workbench

import dev.valcode.ide.l10n.t

/** Lo que se está escribiendo dentro del árbol, como en VS Code: un nombre nuevo o uno que cambia. */
sealed interface TreeEdit {
    data class Create(val parentDir: String, val isDir: Boolean) : TreeEdit
    data class Rename(val node: FileTreeNode) : TreeEdit
}

sealed interface ExplorerRow {
    data class Node(val node: FileTreeNode) : ExplorerRow
    data class Editor(val depth: Int, val edit: TreeEdit) : ExplorerRow
}

/**
 * Filas del árbol con el cuadro de texto en su sitio: una carpeta nueva encabeza la suya, y un
 * archivo nuevo va detrás de las subcarpetas.
 */
fun explorerRows(tree: List<FileTreeNode>, root: String, edit: TreeEdit?): List<ExplorerRow> {
    val rows = tree.mapTo(ArrayList<ExplorerRow>(tree.size + 1)) { ExplorerRow.Node(it) }
    when (edit) {
        null -> Unit
        is TreeEdit.Rename -> {
            val at = tree.indexOfFirst { it.entry.path == edit.node.entry.path }
            if (at >= 0) rows[at] = ExplorerRow.Editor(tree[at].depth, edit)
        }
        is TreeEdit.Create -> {
            val parent = tree.indexOfFirst { it.entry.path == edit.parentDir }
            if (parent < 0 && edit.parentDir != root) return rows
            val depth = if (parent < 0) 0 else tree[parent].depth + 1
            var at = parent + 1
            if (!edit.isDir) {
                while (at < tree.size && tree[at].depth >= depth && (tree[at].depth > depth || tree[at].entry.isDir)) at++
            }
            rows.add(at, ExplorerRow.Editor(depth, edit))
        }
    }
    return rows
}

/** Carpeta donde cae un archivo nuevo: la elegida, o la del archivo elegido. */
fun targetDir(tree: List<FileTreeNode>, root: String, selectedPath: String?): String {
    val selected = tree.find { it.entry.path == selectedPath }?.entry ?: return root
    return if (selected.isDir) selected.path else selected.path.substringBeforeLast('/', root)
}

/** Por qué no vale un nombre, o null si vale. */
fun nameProblem(tree: List<FileTreeNode>, root: String, edit: TreeEdit, rawName: String): String? {
    val name = rawName.trim().trim('/')
    if (name.isEmpty()) return null
    val original = (edit as? TreeEdit.Rename)?.node?.entry
    val parent = original?.path?.substringBeforeLast('/', root) ?: (edit as TreeEdit.Create).parentDir
    return when {
        name.split('/').any { it == "." || it == ".." } -> t("«{0}» no es un nombre válido.", name)
        original != null && '/' in name -> t("El nombre no puede llevar «/».")
        name != original?.name && tree.any { it.entry.path == "$parent/$name" } ->
            t("Ya existe «{0}» en esta ubicación. Elige otro nombre.", name)
        else -> null
    }
}
