package dev.valcode.ide.ui.workbench

import dev.valcode.ide.bridge.CoreOutlineItem
import dev.valcode.ide.l10n.t
import dev.valcode.ide.l10n.tLater

/** Cómo se ordena lo que cuelga de un mismo elemento. */
enum class OutlineOrder(private val text: String) {
    POSITION(tLater("Ordenar por: posición")),
    NAME(tLater("Ordenar por: nombre")),
    CATEGORY(tLater("Ordenar por: categoría")),
    ;

    val label get() = t(text)
}

/** Un elemento del esquema con lo que contiene. */
class OutlineNode(
    val item: CoreOutlineItem,
    /** Lo reconoce aunque el texto cambie de sitio: su nombre y el de los que lo contienen. */
    val key: String,
    val parent: OutlineNode?,
) {
    val children = ArrayList<OutlineNode>()

    /** De fuera adentro, sin contarse a sí mismo. */
    fun ancestors(): List<OutlineNode> = generateSequence(parent) { it.parent }.toList().asReversed()
}

/** De la lista plana del núcleo, donde cada elemento va detrás del que lo contiene, al árbol. */
fun outlineTree(items: List<CoreOutlineItem>): List<OutlineNode> {
    val roots = ArrayList<OutlineNode>()
    val open = ArrayList<OutlineNode>()
    val seen = HashMap<String, Int>()
    for (item in items) {
        while (open.size > item.depth) open.removeAt(open.lastIndex)
        val parent = open.lastOrNull()
        val name = "${parent?.key.orEmpty()}/${item.icon}:${item.name}"
        // Dos métodos pueden llamarse igual.
        val twins = seen.merge(name, 1, Int::plus) ?: 1
        val node = OutlineNode(item, if (twins == 1) name else "$name#$twins", parent)
        (parent?.children ?: roots) += node
        open += node
    }
    return roots
}

/** Las filas a la vista, de arriba abajo. */
fun outlineRows(roots: List<OutlineNode>, collapsed: Set<String>, order: OutlineOrder): List<OutlineNode> {
    val byOrder: Comparator<OutlineNode>? = when (order) {
        OutlineOrder.POSITION -> null
        OutlineOrder.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.item.name }
        OutlineOrder.CATEGORY -> compareBy<OutlineNode> { it.item.icon }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.name }
    }
    val rows = ArrayList<OutlineNode>()
    fun add(siblings: List<OutlineNode>) {
        for (node in if (byOrder == null) siblings else siblings.sortedWith(byOrder)) {
            rows += node
            if (node.key !in collapsed) add(node.children)
        }
    }
    add(roots)
    return rows
}

/** El elemento más interno que contiene la línea (desde 0), o null si está fuera de todos. */
fun outlineNodeAt(roots: List<OutlineNode>, line: Int): OutlineNode? {
    var found: OutlineNode? = null
    var siblings = roots
    while (true) {
        val inside = siblings.lastOrNull { line in it.item.startLine..it.item.endLine } ?: return found
        found = inside
        siblings = inside.children
    }
}

/** Todo lo que se puede plegar. */
fun outlineParents(roots: List<OutlineNode>): Set<String> {
    val keys = HashSet<String>()
    fun visit(node: OutlineNode) {
        if (node.children.isEmpty()) return
        keys += node.key
        node.children.forEach(::visit)
    }
    roots.forEach(::visit)
    return keys
}
