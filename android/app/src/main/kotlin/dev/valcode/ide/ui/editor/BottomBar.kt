package dev.valcode.ide.ui.editor

import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.graphics.toArgb
import dev.valcode.ide.theme.SliderColors
import kotlin.math.max

private const val BAR_HEIGHT_DP = 12f
private const val NARROW_BAR_HEIGHT_DP = 8f

/**
 * La barra de abajo, para las líneas que no caben a lo ancho. Como en VS Code, no ocupa sitio: sale encima
 * del texto al ir a los lados o con el ratón en el editor, y luego se va.
 */
internal class BottomBar(
    private val view: View,
    private val density: Float,
    private val scrollTo: (Float) -> Unit,
) {
    private val track = SliderTrack()
    private val fade = SliderFade(view)
    private val paint = Paint()
    private var left = 0f
    private var right = 0f
    private var scroll = Float.NaN
    private var isHovered = false
    private var isDragged = false
    private var grabbedAt = 0f
    private var grabbedScroll = 0f

    private val height: Float get() = (if (view.width > WIDE_VIEW_DP * density) BAR_HEIGHT_DP else NARROW_BAR_HEIGHT_DP) * density

    fun isOver(x: Float, y: Float): Boolean = track.canMove && x in left..right && y >= view.height - height

    /** Otro documento: que su primer desplazamiento no cuente como movimiento. */
    fun forget() {
        scroll = Float.NaN
        isDragged = false
        fade.forget()
    }

    /** Va de [left] a [right], el sitio del código. */
    fun place(scroll: Float, maxScroll: Float, left: Float, right: Float) {
        if (!this.scroll.isNaN() && this.scroll != scroll) fade.show(FINGER_HOLD_MS)
        this.scroll = scroll
        this.left = left
        this.right = right
        track.placeOnBar(viewSize = right - left, maxScroll, scroll, minSize = MIN_SLIDER_DP * density)
    }

    /** El ratón está en algún sitio del editor. */
    fun followMouse(isInside: Boolean) = fade.keep(isInside)

    fun onHoverEvent(event: MotionEvent) {
        val isOverNow = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT && isOver(event.x, event.y)
        if (isOverNow != isHovered) view.invalidate()
        isHovered = isOverNow
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragged = event.buttonState != MotionEvent.BUTTON_SECONDARY && grabs(event)
                if (!isDragged) return false
                view.parent?.requestDisallowInterceptTouchEvent(true)
                val x = event.x - left
                if (x !in track.start..track.end) scrollTo(scroll + track.scrollFor(x - track.start - track.size / 2f))
                grabbedAt = event.x
                grabbedScroll = scroll
                view.invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> if (isDragged) scrollTo(grabbedScroll + track.scrollFor(event.x - grabbedAt))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (isDragged) {
                isDragged = false
                fade.show(FINGER_HOLD_MS)
                view.invalidate()
                return true
            }
        }
        return isDragged
    }

    /** Un dedo solo la agarra por su control y si se ve: ahí también se toca el texto. */
    private fun grabs(event: MotionEvent): Boolean = when (Pointer.of(event)) {
        Pointer.MOUSE -> isOver(event.x, event.y)
        Pointer.TOUCHPAD_GESTURE -> false
        Pointer.FINGER -> {
            val margin = FINGER_MARGIN_DP * density
            val isOnSlider = event.x - left in track.start - margin..track.end + margin && event.y >= view.height - max(height, FINGER_WIDTH_DP * density)
            isOnSlider && track.canMove && visibility() > 0f
        }
    }

    /** Lo que se desplazó por arrastrarla, ya ajustado a los extremos. */
    fun scrolled(to: Float) {
        scroll = to
    }

    private fun visibility(): Float = fade.visibility(isInUse = isDragged || isHovered)

    fun draw(canvas: Canvas, colors: SliderColors) {
        val visibility = visibility()
        if (visibility <= 0f || !track.canMove) return
        val color = if (isDragged) colors.dragged else if (isHovered) colors.hovered else colors.idle
        paint.color = color.copy(alpha = color.alpha * visibility).toArgb()
        canvas.drawRect(left + track.start, view.height - height, left + track.end, view.height.toFloat(), paint)
        if (visibility < 1f) view.postInvalidateOnAnimation()
    }
}
