package dev.valcode.ide.extensions

import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionMenuItem
import dev.valcode.ide.ui.workbench.TopMenuEntry

/** El grupo que VS Code pone delante en todos los menús. */
const val NAVIGATION = "navigation"

/** `navigation` va delante; los demás, por su nombre, y lo que no tiene grupo, al final. */
private val GROUP_ORDER = compareBy<String> { group ->
    when (group) {
        NAVIGATION -> 0
        "" -> 2
        else -> 1
    }
}.thenBy { it }

/**
 * Un menú con lo de ValCode y lo de las extensiones, cada cosa en su sitio: [own] va por los nombres que
 * VS Code da a sus grupos, que son los que ellas usan.
 */
fun mergedMenu(
    own: Map<String, List<TopMenuEntry>>,
    theirs: List<CoreExtensionMenuItem>,
    run: (CoreExtensionCall) -> Unit,
): List<TopMenuEntry> {
    val byGroup = theirs.groupBy { it.group }
    val groups = (own.keys + byGroup.keys).sortedWith(GROUP_ORDER)
    val filled = groups.map { own[it].orEmpty() + byGroup[it].orEmpty().map { item -> item.entry(run) } }.filter { it.isNotEmpty() }
    return filled.flatMapIndexed { index, entries -> if (index == 0) entries else listOf(TopMenuEntry.Divider) + entries }
}

private fun CoreExtensionMenuItem.entry(run: (CoreExtensionCall) -> Unit) = TopMenuEntry.Action(
    label = submenu?.let { "$it › $title" } ?: title,
    shortcut = shortcut,
    enabled = isEnabled,
    onClick = { run(call) },
)

/** Los botones junto a las pestañas: hasta [limit] con su icono, y el resto en «…». */
fun titleButtons(items: List<CoreExtensionMenuItem>, limit: Int): Pair<List<CoreExtensionMenuItem>, List<CoreExtensionMenuItem>> {
    val buttons = items.filter { it.group == NAVIGATION && it.icon != null && it.submenu == null }.take(limit)
    return buttons to items - buttons.toSet()
}
