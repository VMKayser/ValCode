package dev.valcode.ide.code

import dev.valcode.ide.bridge.ValCodeCoreClient
import java.util.concurrent.Executor

/**
 * Lo que los servidores de lenguaje y las extensiones escriben encima de las líneas. El editor dice qué le
 * falta al dibujar, y aquí se pide cuando el texto descansa.
 *
 * @param worker donde se espera la respuesta: contar referencias puede costar segundos.
 * @param soon lo ejecuta en el hilo de la interfaz pasado un momento.
 * @param onShown llegó algo para ese documento, y sus líneas pueden haber cambiado de sitio.
 */
class CodeLenses(
    private val core: ValCodeCoreClient,
    private val worker: Executor,
    private val mainThread: Executor,
    private val soon: (action: () -> Unit) -> Unit,
    private val onShown: (docId: Long) -> Unit,
) {
    private class Need(val version: Long, val lines: IntRange)

    private val needs = HashMap<Long, Need>()
    private val asking = HashSet<Long>()

    /** A [docId] le falta algo de [lines], con el texto en [version]. */
    fun need(docId: Long, version: Long, lines: IntRange) {
        val before = needs.put(docId, Need(version, lines))
        if (docId !in asking && before?.version != version) waitForRest(docId, version)
    }

    private fun waitForRest(docId: Long, version: Long) = soon {
        val need = needs[docId]
        // Con otra versión el texto siguió cambiando, y ya hay otra espera en marcha.
        if (need?.version == version && docId !in asking) ask(docId, need.lines)
    }

    private fun ask(docId: Long, lines: IntRange) {
        needs -= docId
        asking += docId
        worker.execute {
            val hasArrived = runCatching { core.fetchCodeLenses(docId, lines) }.getOrDefault(false)
            mainThread.execute {
                asking -= docId
                if (hasArrived && core.showCodeLenses(docId)) onShown(docId)
                needs[docId]?.let { waitForRest(docId, it.version) }
            }
        }
    }
}
