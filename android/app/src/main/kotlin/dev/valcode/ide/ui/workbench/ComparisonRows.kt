package dev.valcode.ide.ui.workbench

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.valcode.ide.bridge.CoreCompareSource
import dev.valcode.ide.bridge.CoreComparedRow
import dev.valcode.ide.bridge.CoreComparedText
import dev.valcode.ide.bridge.CoreComparison
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.bridge.reason
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** Filas que se piden de una vez. */
internal const val COMPARED_CHUNK = 64

/** Trozos que se conservan: varias pantallas a cada lado de lo que se ve. */
private const val KEPT_CHUNKS = 8

/**
 * Las filas de una comparación, pedidas al motor según se ven. El texto entero se queda en el motor;
 * aquí solo están los trozos cercanos. Se usa desde el hilo principal.
 */
internal class ComparisonRows(
    private val core: ValCodeCoreClient,
    private val worker: Executor,
    private val mainThread: Executor,
) {
    var comparison by mutableStateOf<CoreComparison?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private val chunks = mutableStateMapOf<Pair<Boolean, Int>, List<CoreComparedRow>>()
    private val asked = HashSet<Pair<Boolean, Int>>()
    private var isClosed = false
    private var paintedWith: String? = null

    /** Compara otra vez; lo anterior sigue a la vista hasta que haya con qué cambiarlo. */
    fun load(workspaceRoot: String, source: CoreCompareSource) = work {
        val found = runCatching { core.openComparison(workspaceRoot, source) }
        mainThread.execute {
            val old = comparison
            if (isClosed) {
                found.onSuccess { close(it) }
                return@execute
            }
            found.onSuccess {
                chunks.clear()
                asked.clear()
                comparison = it
                error = null
            }.onFailure {
                comparison = null
                error = it.reason
            }
            old?.let(::close)
        }
    }

    fun row(index: Int, inline: Boolean): CoreComparedRow? = chunks[inline to index / COMPARED_CHUNK]?.getOrNull(index % COMPARED_CHUNK)

    /**
     * Trae lo que falte de las filas [rows] y de las de al lado, y suelta lo que quedó lejos. Si [theme]
     * ya no es el de antes las trae otra vez: los colores del código vienen con ellas.
     */
    fun show(rows: IntRange, inline: Boolean, theme: String) {
        val current = comparison ?: return
        if (paintedWith != theme) asked.clear()
        paintedWith = theme
        val total = if (inline) current.inlineRows else current.splitRows
        val visible = rows.first / COMPARED_CHUNK..rows.last / COMPARED_CHUNK
        val wanted = (visible.first - 1..visible.last + 1).filter { it >= 0 && it * COMPARED_CHUNK < total }
        wanted.sortedBy { it !in visible }.forEach { ask(current, inline, it) }
        chunks.keys.filter { (mode, chunk) -> mode != inline || chunk < visible.first - KEPT_CHUNKS / 2 || chunk > visible.last + KEPT_CHUNKS / 2 }
            .forEach {
                chunks.remove(it)
                asked.remove(it)
            }
    }

    private fun ask(current: CoreComparison, inline: Boolean, chunk: Int) {
        val key = inline to chunk
        if (!asked.add(key)) return
        work {
            val found = runCatching { core.comparedRows(current.id, chunk * COMPARED_CHUNK, COMPARED_CHUNK, inline) }
            mainThread.execute {
                if (comparison?.id != current.id || key !in asked) return@execute
                found.onSuccess {
                    chunks[key] = it.rows
                    // Aún sin todos sus colores: ya se leen, y se piden otra vez.
                    if (it.isHighlightPending) {
                        asked.remove(key)
                        ask(current, inline, chunk)
                    }
                }.onFailure {
                    Log.w("ComparisonRows", "No se pudieron leer las filas: ${it.reason}")
                    asked.remove(key)
                }
            }
        }
    }

    fun close() {
        isClosed = true
        comparison?.let(::close)
        comparison = null
    }

    private fun close(old: CoreComparison) = work { runCatching { core.closeComparison(old.id) } }

    private fun work(task: () -> Unit) {
        // Al cerrar la app el trabajador ya no acepta nada, y el motor se va con ella.
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            Unit
        }
    }
}

/** La fila a la que ir desde [current] para ver el cambio siguiente o el anterior; al acabar, da la vuelta. */
internal fun nextChange(changes: List<Int>, current: Int, forward: Boolean): Int? =
    if (forward) changes.firstOrNull { it > current } ?: changes.firstOrNull() else changes.lastOrNull { it < current } ?: changes.lastOrNull()

/** El texto de una línea con sus colores, sus palabras cambiadas marcadas y sus tabulaciones en espacios. */
internal fun CoreComparedText.styled(tabSize: Int, changedBg: Color): AnnotatedString {
    // Dónde queda cada letra tras abrir las tabulaciones.
    val places = IntArray(text.length + 1)
    val shown = StringBuilder(text.length)
    text.forEachIndexed { index, char ->
        places[index] = shown.length
        if (char == '\t') repeat(tabSize - shown.length % tabSize) { shown.append(' ') } else shown.append(char)
    }
    places[text.length] = shown.length
    fun place(col: Int) = places[col.coerceIn(0, text.length)]
    return buildAnnotatedString {
        append(shown.toString())
        for (span in spans) {
            val style = SpanStyle(
                color = Color(span.fgArgb),
                fontWeight = if (span.styleFlags and 1 != 0) FontWeight.Bold else null,
                fontStyle = if (span.styleFlags and 2 != 0) FontStyle.Italic else null,
            )
            addStyle(style, place(span.startColUtf16), place(span.endColUtf16))
        }
        for (range in changed) addStyle(SpanStyle(background = changedBg), place(range.first), place(range.last + 1))
    }
}
