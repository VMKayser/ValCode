package dev.valcode.ide.ui.editor

import android.os.SystemClock
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Por debajo de este ancho (un teléfono en vertical) las barras son más finas y no hay minimapa. */
internal const val WIDE_VIEW_DP = 480f
internal const val MIN_SLIDER_DP = 28f

/** Lo que se le perdona a un dedo alrededor del control. */
internal const val FINGER_WIDTH_DP = 28f
internal const val FINGER_MARGIN_DP = 10f

/** Lo que tarda en irse el control. A un dedo le cuesta más llegar hasta él que a un ratón. */
private const val MOUSE_HOLD_MS = 500L
internal const val FINGER_HOLD_MS = 1_500L
private const val FADE_MS = 300f

/** El sitio del control de una barra, y cuánto desplaza el texto al moverlo. En píxeles. */
internal class SliderTrack {
    var start = 0f
        private set
    var size = 0f
        private set
    private var pxPerScroll = 0f

    val end: Float get() = start + size

    /** `false` si cabe todo: no hay adónde ir. */
    val canMove: Boolean get() = pxPerScroll > 0f

    /** En una barra: el control mide lo que se ve del documento, pero nunca menos de [minSize]. */
    fun placeOnBar(viewSize: Float, maxScroll: Float, scroll: Float, minSize: Float) {
        size = min(viewSize, max(minSize, viewSize * viewSize / (viewSize + maxScroll)))
        pxPerScroll = if (maxScroll > 0f) (viewSize - size) / maxScroll else 0f
        start = scroll * pxPerScroll
    }

    /** En el minimapa, que también se desplaza: el control tapa justo las filas que se ven. */
    fun placeOnMinimap(viewHeight: Float, maxScroll: Float, scroll: Float, lineHeight: Float, rowHeight: Float, firstRow: Int) {
        val scale = rowHeight / lineHeight
        size = viewHeight * scale
        pxPerScroll = if (maxScroll > 0f) min(viewHeight - size, maxScroll * scale).coerceAtLeast(0f) / maxScroll else 0f
        start = scroll * scale - firstRow * rowHeight
    }

    fun scrollFor(px: Float): Float = if (canMove) px / pxPerScroll else 0f
}

/** Cuánto se ve un control: entero mientras se usa, y luego se desvanece. */
internal class SliderFade(private val view: View) {
    private var isKept = false
    private var shownUntil = 0L
    private val fadeOut = Runnable { view.invalidate() }

    fun show(holdMs: Long) {
        shownUntil = SystemClock.uptimeMillis() + holdMs
        view.removeCallbacks(fadeOut)
        view.postDelayed(fadeOut, holdMs)
    }

    /** Se ve hasta que se diga lo contrario. */
    fun keep(isKept: Boolean) {
        if (this.isKept == isKept) return
        this.isKept = isKept
        if (!isKept) show(MOUSE_HOLD_MS)
        view.invalidate()
    }

    fun forget() {
        shownUntil = 0L
        view.removeCallbacks(fadeOut)
    }

    /** De 0 a 1. */
    fun visibility(isInUse: Boolean): Float {
        if (isInUse || isKept) return 1f
        val late = SystemClock.uptimeMillis() - shownUntil
        return if (shownUntil == 0L) 0f else (1f - late / FADE_MS).coerceIn(0f, 1f)
    }
}
