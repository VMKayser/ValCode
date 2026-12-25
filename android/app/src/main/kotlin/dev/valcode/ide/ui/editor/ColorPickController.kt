package dev.valcode.ide.ui.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.valcode.ide.bridge.CoreColor
import dev.valcode.ide.bridge.CoreColorForm
import dev.valcode.ide.bridge.CoreColorSample
import dev.valcode.ide.bridge.ValCodeCoreClient
import java.util.concurrent.Executor

/** Un color como se elige: el tono en grados, y lo demás de 0 a 1. */
data class PickedColor(val hue: Float, val saturation: Float, val value: Float, val alpha: Float) {
    val color: Color get() = Color.hsv(hue, saturation, value, alpha)
    val argb: Int get() = color.toArgb()

    companion object {
        fun of(argb: Int): PickedColor {
            val (alpha, red, green, blue) = listOf(24, 16, 8, 0).map { (argb ushr it and 0xFF) / 255f }
            val most = maxOf(red, green, blue)
            val spread = most - minOf(red, green, blue)
            val sixth = when {
                spread == 0f -> 0f
                most == red -> ((green - blue) / spread).mod(6f)
                most == green -> (blue - red) / spread + 2f
                else -> (red - green) / spread + 4f
            }
            return PickedColor((sixth * 60f).coerceIn(0f, 360f), if (most == 0f) 0f else spread / most, most, alpha)
        }
    }
}

/**
 * El selector que se abre al tocar la muestra de un color. Mientras se arrastra solo cambia él; al soltar se
 * escribe en el documento, de la misma forma en que estaba escrito.
 *
 * @param worker donde se espera a quien sabe escribir colores.
 * @param ui el hilo de la interfaz.
 */
@Stable
class ColorPickController(
    private val core: ValCodeCoreClient,
    private val worker: Executor,
    private val ui: Executor,
) {
    var picked: PickedColor by mutableStateOf(PickedColor(0f, 0f, 0f, 1f))
        private set

    /** El que había al abrirlo. */
    var original: PickedColor by mutableStateOf(picked)
        private set
    var anchor: SuggestAnchor? by mutableStateOf(null)
        private set
    private var forms: List<CoreColorForm> by mutableStateOf(emptyList())
    private var form: Int by mutableIntStateOf(0)

    val label: String get() = forms.getOrNull(form)?.label ?: written?.text.orEmpty()
    val isOpen: Boolean get() = written != null

    /** Lo escrito ahora en el documento. */
    private var written: CoreColor? by mutableStateOf(null)
    private var docId = 0L
    private var row = 0
    private var cell = 0

    /** El color que escriben [forms]. */
    private var formsOf = 0

    @Volatile private var lastRequest = 0

    /** Se escribió un color en ese documento. */
    var onWritten: (docId: Long) -> Unit = {}

    fun open(id: Long, sample: CoreColorSample) {
        docId = id
        written = sample.color
        row = sample.row
        cell = sample.cell
        original = PickedColor.of(sample.color.argb)
        picked = original
        forms = emptyList()
        askForms { current -> form = current }
    }

    fun drag(to: PickedColor) {
        picked = to
    }

    /** Se soltó: escribe lo elegido. */
    fun settle() {
        val isFirst = forms.isEmpty()
        askForms { current ->
            if (isFirst) form = current
            write()
        }
    }

    /** Lo escribe de la forma siguiente: `rgb(…)`, `hsl(…)`, `#…` */
    fun nextForm() {
        // Aún no se sabe cómo se escribe el elegido.
        if (forms.isEmpty() || formsOf != picked.argb) return
        form = (form + 1) % forms.size
        write()
    }

    fun restore() {
        picked = original
        settle()
    }

    /** `false` si no estaba abierto. */
    fun close(): Boolean {
        val wasOpen = isOpen
        lastRequest++
        written = null
        anchor = null
        return wasOpen
    }

    /** Sigue a la muestra al dibujar. [placeOf] dice dónde se ve una celda. */
    fun follow(editorHeight: Int, placeOf: (row: Int, cell: Int) -> SuggestAnchor) {
        if (!isOpen) return
        val at = placeOf(row, cell)
        if (at.top + at.lineHeight <= 0f || at.top >= editorHeight) close() else anchor = at
    }

    /** Pregunta cómo se escribe el color elegido. Con varias preguntas seguidas solo cuenta la última. */
    private fun askForms(onKnown: (current: Int) -> Unit) {
        val color = written ?: return
        val request = ++lastRequest
        val (id, argb) = docId to picked.argb
        worker.execute {
            val found = if (request == lastRequest) runCatching { core.colorForms(id, color, argb) }.getOrNull() else null
            ui.execute {
                if (request != lastRequest) return@execute
                if (found == null || found.forms.isEmpty()) {
                    close()
                    return@execute
                }
                forms = found.forms
                formsOf = argb
                form = form.coerceAtMost(forms.lastIndex)
                onKnown(found.current)
            }
        }
    }

    private fun write() {
        val color = written ?: return
        val now = core.writeColor(docId, color, forms[form].text, formsOf)
        if (now == null) {
            close()
            return
        }
        written = now
        if (now.text != color.text) onWritten(docId)
    }
}
