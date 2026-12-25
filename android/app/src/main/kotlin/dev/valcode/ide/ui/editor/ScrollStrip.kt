package dev.valcode.ide.ui.editor

import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.valcode.ide.bridge.CoreOverview
import dev.valcode.ide.bridge.CoreOverviewMark
import dev.valcode.ide.theme.SliderColors
import dev.valcode.ide.theme.ValCodeThemeTokens
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Por debajo de este ancho (un teléfono en vertical) el minimapa le quita sitio al código. */
private const val WIDE_VIEW_DP = 480f
private const val MINIMAP_WIDTH_DP = 68f
private const val BAR_WIDTH_DP = 14f
private const val NARROW_BAR_WIDTH_DP = 8f

/** Lo que se le perdona a un dedo alrededor del control. */
private const val FINGER_WIDTH_DP = 28f
private const val FINGER_MARGIN_DP = 10f

/** Lo que tarda en irse el control. A un dedo le cuesta más llegar hasta él que a un ratón. */
private const val MOUSE_HOLD_MS = 500L
private const val FINGER_HOLD_MS = 1_500L
private const val FADE_MS = 300f

/** Letras tan pequeñas no llenan su fila: con el color entero el minimapa pesaría más que el código. */
private const val MINIMAP_TEXT_ALPHA = 140

/** Lo que se espera sin escribir para poner al día los colores del minimapa. */
private const val REFRESH_DELAY_MS = 200L

/** El sitio del control de una barra, y cuánto desplaza el texto al moverlo. En píxeles. */
internal class SliderTrack {
    var top = 0f
        private set
    var size = 0f
        private set
    private var pxPerScroll = 0f

    val bottom: Float get() = top + size

    /** En la barra: el control mide lo que se ve del documento, pero nunca menos de [minSize]. */
    fun placeOnBar(viewHeight: Float, maxScroll: Float, scroll: Float, minSize: Float) {
        size = min(viewHeight, max(minSize, viewHeight * viewHeight / (viewHeight + maxScroll)))
        pxPerScroll = if (maxScroll > 0f) (viewHeight - size) / maxScroll else 0f
        top = scroll * pxPerScroll
    }

    /** En el minimapa, que también se desplaza: el control tapa justo las filas que se ven. */
    fun placeOnMinimap(viewHeight: Float, maxScroll: Float, scroll: Float, lineHeight: Float, rowHeight: Float, firstRow: Int) {
        val scale = rowHeight / lineHeight
        size = viewHeight * scale
        pxPerScroll = if (maxScroll > 0f) min(viewHeight - size, maxScroll * scale).coerceAtLeast(0f) / maxScroll else 0f
        top = scroll * scale - firstRow * rowHeight
    }

    fun scrollFor(px: Float): Float = if (pxPerScroll > 0f) px / pxPerScroll else 0f
}

/**
 * El borde derecho del editor, como en VS Code: el minimapa y la barra de desplazamiento, con las marcas
 * de los errores, los cambios de Git o lo que se busca. Se tocan y se arrastran para moverse por el archivo.
 */
internal class ScrollStrip(
    private val view: View,
    private val density: Float,
    private val scrollTo: (Float) -> Unit,
    private val askAgain: () -> Unit,
) {
    private enum class Part { BAR, MINIMAP }

    var hasMinimap = true
    val minimapRowPx: Float = max(2f, 2.5f * density)
    val minMarkPx: Int = (6f * density).toInt()

    /** Las marcas que ya se tienen: Rust no las manda otra vez si son las mismas. */
    var marksId = 0L
        private set
    private var marks: List<CoreOverviewMark> = emptyList()
    private var overview: CoreOverview? = null

    private val bar = SliderTrack()
    private val map = SliderTrack()
    private var scroll = Float.NaN
    private var lineHeight = 1f

    private var hovered: Part? = null
    private var dragged: Part? = null
    private var grabbedAt = 0f
    private var grabbedScroll = 0f
    private var shownUntil = 0L

    private val paint = Paint()
    private val fadeOut = Runnable { view.invalidate() }
    private val refresh = Runnable { askAgain() }

    private val isWide: Boolean get() = view.width > WIDE_VIEW_DP * density
    val minimapWidth: Float get() = if (hasMinimap && isWide) MINIMAP_WIDTH_DP * density else 0f
    private val barWidth: Float get() = (if (isWide) BAR_WIDTH_DP else NARROW_BAR_WIDTH_DP) * density
    val width: Float get() = minimapWidth + barWidth

    fun isOver(x: Float): Boolean = x >= view.width - width

    fun take(fresh: CoreOverview?) {
        overview = fresh
        fresh?.marks?.let {
            marks = it
            marksId = fresh.marksId
        }
        view.removeCallbacks(refresh)
        if (fresh?.isMinimapStale == true) view.postDelayed(refresh, REFRESH_DELAY_MS)
    }

    /** Otro documento: que su primer desplazamiento no cuente como movimiento. */
    fun forget() {
        scroll = Float.NaN
        dragged = null
        shownUntil = 0L
        view.removeCallbacks(fadeOut)
        view.removeCallbacks(refresh)
    }

    fun place(scroll: Float, maxScroll: Float, lineHeight: Float) {
        if (!this.scroll.isNaN() && this.scroll != scroll) show(FINGER_HOLD_MS)
        this.scroll = scroll
        this.lineHeight = lineHeight
        val height = view.height.toFloat()
        bar.placeOnBar(height, maxScroll, scroll, minSize = 28f * density)
        map.placeOnMinimap(height, maxScroll, scroll, lineHeight, minimapRowPx, overview?.minimapFirstRow ?: 0)
    }

    private fun show(holdMs: Long) {
        shownUntil = SystemClock.uptimeMillis() + holdMs
        view.removeCallbacks(fadeOut)
        view.postDelayed(fadeOut, holdMs)
    }

    /** De 0 a 1: cuánto se ven los controles. */
    private fun visibility(): Float {
        if (dragged != null || hovered != null) return 1f
        val late = SystemClock.uptimeMillis() - shownUntil
        return if (shownUntil == 0L) 0f else (1f - late / FADE_MS).coerceIn(0f, 1f)
    }

    // --- Ratón y dedo ---

    fun onHoverEvent(event: MotionEvent) {
        val now = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) null else partOf(event.x)
        if (now == hovered) return
        hovered = now
        if (now == null) show(MOUSE_HOLD_MS)
        view.invalidate()
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragged = null
                if (event.buttonState == MotionEvent.BUTTON_SECONDARY) return false
                val part = grabbedPart(event) ?: return false
                view.parent?.requestDisallowInterceptTouchEvent(true)
                dragged = part
                grab(part, event.y)
                view.invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                scrollTo(grabbedScroll + trackOf(dragged ?: return false).scrollFor(event.y - grabbedAt))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragged == null) return false
                dragged = null
                show(FINGER_HOLD_MS)
                view.invalidate()
                return true
            }
        }
        return dragged != null
    }

    private fun trackOf(part: Part): SliderTrack = if (part == Part.BAR) bar else map

    private fun partOf(x: Float): Part? = when {
        x >= view.width - barWidth -> Part.BAR
        x >= view.width - width -> Part.MINIMAP
        else -> null
    }

    /** Un dedo solo agarra la barra por su control y si se ve: al borde también se desliza para leer. */
    private fun grabbedPart(event: MotionEvent): Part? {
        val part = partOf(event.x)
        // Un panel táctil también es un ratón, aunque diga que lo que toca es un dedo.
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return part
        val margin = FINGER_MARGIN_DP * density
        val isOnSlider = event.x >= view.width - max(barWidth, FINGER_WIDTH_DP * density) && event.y in bar.top - margin..bar.bottom + margin
        return if (isOnSlider && visibility() > 0f) Part.BAR else part.takeIf { it == Part.MINIMAP }
    }

    /** Fuera del control, lo lleva primero hasta ahí. */
    private fun grab(part: Part, y: Float) {
        val track = trackOf(part)
        if (y !in track.top..track.bottom) {
            val isBar = part == Part.BAR
            val row = (overview?.minimapFirstRow ?: 0) + floor(y / minimapRowPx) + 0.5f
            scrollTo(if (isBar) scroll + track.scrollFor(y - track.top - track.size / 2f) else row * lineHeight - view.height / 2f)
        }
        grabbedAt = y
        grabbedScroll = scroll
    }

    /** Lo que se desplazó por arrastrarlo, ya ajustado a los extremos del documento. */
    fun scrolled(to: Float) {
        scroll = to
    }

    // --- Dibujo ---

    fun draw(canvas: Canvas, theme: ValCodeThemeTokens) {
        val height = view.height.toFloat()
        paint.color = theme.editorBg.toArgb()
        canvas.drawRect(view.width - width, 0f, view.width.toFloat(), height, paint)
        val visibility = visibility()
        if (minimapWidth > 0f) drawMinimap(canvas, theme, height, visibility)
        drawBar(canvas, theme, height, visibility)
        if (visibility > 0f && visibility < 1f) view.postInvalidateOnAnimation()
    }

    private fun drawBar(canvas: Canvas, theme: ValCodeThemeTokens, height: Float, visibility: Float) {
        val left = view.width - barWidth
        paint.color = theme.overviewRulerBorder.toArgb()
        canvas.drawRect(left, 0f, left + 1f, height, paint)
        val lane = floor((barWidth - 1f) / 3f)
        for (i in marks.indices) {
            val mark = marks[i]
            // El carril del centro se queda con lo que sobra.
            val from = when {
                mark.lanes and 1 != 0 -> left + 1f
                mark.lanes and 2 != 0 -> left + 1f + lane
                else -> view.width - lane
            }
            val to = when {
                mark.lanes and 4 != 0 -> view.width.toFloat()
                mark.lanes and 2 != 0 -> view.width - lane
                else -> left + 1f + lane
            }
            paint.color = mark.argb
            canvas.drawRect(from, mark.top.toFloat(), to, mark.bottom.toFloat(), paint)
        }
        drawSlider(canvas, Part.BAR, theme.scrollbarSlider, left, view.width.toFloat(), visibility)
    }

    private fun drawSlider(canvas: Canvas, part: Part, colors: SliderColors, left: Float, right: Float, visibility: Float) {
        val color: Color = when (part) {
            dragged -> colors.dragged
            hovered -> colors.hovered
            else -> colors.idle
        }
        // Si cabe todo no hay adónde ir.
        val track = trackOf(part)
        if (visibility <= 0f || track.scrollFor(1f) == 0f) return
        paint.color = color.copy(alpha = color.alpha * visibility).toArgb()
        canvas.drawRect(left, track.top, right, track.bottom, paint)
    }

    private fun drawMinimap(canvas: Canvas, theme: ValCodeThemeTokens, height: Float, visibility: Float) {
        val left = view.width - width
        val right = left + minimapWidth
        paint.color = theme.sideBarBorder.toArgb()
        canvas.drawRect(left, 0f, left + 1f, height, paint)

        val rows = overview?.minimap ?: return
        val textLeft = left + 5f * density
        val column = (right - textLeft - 3f * density) / 64f
        var top = 0f
        rows.rewind()
        while (rows.nextRow()) {
            val gitColor = when (rows.gitMarker) {
                1 -> theme.editorGutterAddedBg
                2 -> theme.editorGutterModifiedBg
                3 -> theme.editorGutterDeletedBg
                else -> null
            }
            if (gitColor != null) {
                paint.color = gitColor.toArgb()
                canvas.drawRect(left + density, top, left + 3f * density, top + minimapRowPx, paint)
            }
            repeat(rows.runs) {
                rows.nextRun()
                val from = textLeft + rows.column * column
                paint.color = rows.argb
                paint.alpha = MINIMAP_TEXT_ALPHA
                canvas.drawRect(from, top, from + rows.length * column, top + minimapRowPx - 0.8f, paint)
            }
            top += minimapRowPx
        }
        drawSlider(canvas, Part.MINIMAP, theme.minimapSlider, left, right, visibility)
    }
}
