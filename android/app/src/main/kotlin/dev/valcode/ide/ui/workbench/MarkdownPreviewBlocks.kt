package dev.valcode.ide.ui.workbench

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.valcode.ide.bridge.CoreMarkdownBlock
import dev.valcode.ide.bridge.CoreMarkdownPreview
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.bridge.reason
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** Bloques que se piden de una vez. */
internal const val PREVIEW_CHUNK = 40

/** Trozos que se conservan a cada lado de lo que se ve. */
private const val KEPT_AROUND = 3

/**
 * Los bloques de una vista previa, pedidos al motor según se ven: el documento entero se queda en él.
 * Se usa desde el hilo principal.
 */
internal class MarkdownPreviewBlocks(
    private val core: ValCodeCoreClient,
    private val worker: Executor,
    private val mainThread: Executor,
) {
    var preview by mutableStateOf<CoreMarkdownPreview?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private val chunks = mutableStateMapOf<Int, List<CoreMarkdownBlock>>()
    private val asked = HashSet<Int>()
    private var visible = 0..0
    private var isClosed = false

    /**
     * Mira otra vez el documento. Lo que se ve cambia de golpe, ya con sus bloques, para que no
     * parpadee al escribir. [isRepainted]: hay que traerlo todo aunque el texto sea el mismo.
     */
    fun load(docId: Long?, path: String?, isRepainted: Boolean) {
        val known = preview?.id?.takeIf { !isRepainted }
        val shown = visible
        work {
            val found = runCatching {
                core.openMarkdownPreview(docId, path, known)?.let { new -> new to shown.associateWith { blocksOf(new, it) } }
            }
            mainThread.execute {
                val new = found.getOrNull()
                if (isClosed) {
                    new?.first?.let(::close)
                    return@execute
                }
                error = found.exceptionOrNull()?.reason
                if (new == null) return@execute
                preview?.let(::close)
                preview = new.first
                chunks.clear()
                chunks.putAll(new.second)
                asked.clear()
                asked += new.second.keys
                show(visible)
            }
        }
    }

    fun block(index: Int): CoreMarkdownBlock? = chunks[index / PREVIEW_CHUNK]?.getOrNull(index % PREVIEW_CHUNK)

    fun showBlocks(blocks: IntRange) = show(blocks.first / PREVIEW_CHUNK..blocks.last / PREVIEW_CHUNK)

    private fun show(wanted: IntRange) {
        visible = wanted
        val current = preview ?: return
        val near = (wanted.first - 1..wanted.last + 1).filter { it >= 0 && it * PREVIEW_CHUNK < current.lines.size }
        near.sortedBy { it !in wanted }.filter(asked::add).forEach { ask(current, it) }
        val far = chunks.keys.filter { it < wanted.first - KEPT_AROUND || it > wanted.last + KEPT_AROUND }
        far.forEach(chunks::remove)
        asked -= far.toSet()
    }

    private fun ask(current: CoreMarkdownPreview, chunk: Int) = work {
        val found = runCatching { blocksOf(current, chunk) }
        mainThread.execute {
            if (preview?.id != current.id || chunk !in asked) return@execute
            found.onSuccess { chunks[chunk] = it }.onFailure {
                Log.w("MarkdownPreview", "No se pudieron leer los bloques: ${it.reason}")
                asked -= chunk
            }
        }
    }

    private fun blocksOf(preview: CoreMarkdownPreview, chunk: Int): List<CoreMarkdownBlock> =
        core.markdownPreviewBlocks(preview.id, chunk * PREVIEW_CHUNK, PREVIEW_CHUNK)

    fun close() {
        isClosed = true
        preview?.let(::close)
        preview = null
    }

    private fun close(old: CoreMarkdownPreview) = work { runCatching { core.closeMarkdownPreview(old.id) } }

    private fun work(task: () -> Unit) {
        // Al cerrar la app el trabajador ya no acepta nada, y el motor se va con ella.
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            Unit
        }
    }
}

/** El bloque en el que cae [line] y cuánto de él queda por encima, de 0 a 1. */
internal fun blockAt(lines: List<Int>, line: Int): Pair<Int, Float> {
    val index = lines.indexOfLast { it <= line }
    if (index < 0) return 0 to 0f
    val next = lines.drop(index + 1).firstOrNull { it > lines[index] } ?: return index to 0f
    return index to (line - lines[index]).toFloat() / (next - lines[index])
}

/** Adónde lleva el enlace [link] de un documento que está en [dir]: el archivo y lo que va tras `#`. */
internal fun resolveLink(link: String, dir: String, root: String): Pair<String, String?> {
    val path = link.substringBefore('#').substringBefore('?')
    val anchor = link.substringAfter('#', "").ifEmpty { null }
    // Como en VS Code, `/docs/uso.md` cuenta desde el proyecto y no desde la raíz del sistema.
    val full = if (path.startsWith('/')) root + path else "$dir/$path"
    return normalized(full) to anchor
}

private fun normalized(path: String): String {
    val parts = ArrayDeque<String>()
    for (part in path.split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull()
            else -> parts += part
        }
    }
    return parts.joinToString("/", prefix = "/")
}

/** La línea de `#L12`, `#12` o `#L12,4`, desde 0. */
internal fun lineOfAnchor(anchor: String?): Int? =
    anchor?.let { Regex("""^L?(\d+)""").find(it) }?.groupValues?.get(1)?.toIntOrNull()?.let { (it - 1).coerceAtLeast(0) }
