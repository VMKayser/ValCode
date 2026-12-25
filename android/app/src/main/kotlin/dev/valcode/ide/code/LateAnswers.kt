package dev.valcode.ide.code

import java.util.concurrent.Executor

/**
 * Lo que los servidores de lenguaje y las extensiones cuentan de lo que se ve, y que puede tardar. El editor
 * dice qué le falta al dibujar, y aquí se pide cuando el texto y el cursor descansan.
 *
 * @param fetch lo pide y espera a que contesten. Devuelve si hay algo nuevo.
 * @param show lo enseña. `false` si ya no sirve.
 * @param worker donde se espera la respuesta: contar referencias puede costar segundos.
 * @param soon lo ejecuta en el hilo de la interfaz pasado un momento.
 * @param onShown llegó algo para ese documento.
 */
class LateAnswers(
    private val fetch: (docId: Long, lines: IntRange) -> Boolean,
    private val show: (docId: Long) -> Boolean,
    private val worker: Executor,
    private val mainThread: Executor,
    private val soon: (action: () -> Unit) -> Unit,
    private val onShown: (docId: Long) -> Unit,
) {
    private class Need(val version: Long, val lines: IntRange)

    private val needs = HashMap<Long, Need>()
    private val asking = HashSet<Long>()

    /** A [docId] le falta algo de [lines], con el texto y el cursor en [version]. */
    fun need(docId: Long, version: Long, lines: IntRange) {
        val before = needs.put(docId, Need(version, lines))
        if (docId !in asking && before?.version != version) waitForRest(docId, version)
    }

    private fun waitForRest(docId: Long, version: Long) = soon {
        val need = needs[docId]
        // Con otra versión algo siguió cambiando, y ya hay otra espera en marcha.
        if (need?.version == version && docId !in asking) ask(docId, need.lines)
    }

    private fun ask(docId: Long, lines: IntRange) {
        needs -= docId
        asking += docId
        worker.execute {
            val hasArrived = runCatching { fetch(docId, lines) }.getOrDefault(false)
            mainThread.execute {
                asking -= docId
                if (hasArrived && show(docId)) onShown(docId)
                needs[docId]?.let { waitForRest(docId, it.version) }
            }
        }
    }
}
