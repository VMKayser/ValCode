package dev.valcode.ide.ui

/**
 * Una clave distinta para cada fila de una lista perezosa. Compose cierra la app si dos comparten la
 * suya, y las que vienen de extensiones pueden repetirse.
 */
internal fun <T> uniqueKeys(items: List<T>, key: (T) -> String): List<String> {
    val times = HashMap<String, Int>()
    return items.map { item ->
        val name = key(item)
        val before = times.getOrDefault(name, 0)
        times[name] = before + 1
        if (before == 0) name else "$name\u0000$before"
    }
}
