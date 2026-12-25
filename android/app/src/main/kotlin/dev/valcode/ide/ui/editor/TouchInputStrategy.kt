package dev.valcode.ide.ui.editor

import android.content.Context
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreSelectionEnd

/**
 * El dedo y el lápiz:
 * - Un toque pone el cursor y muestra el teclado en pantalla; dos eligen la palabra.
 * - Mantener pulsado elige la palabra y abre el menú contextual.
 * - Arrastrar las gotas ajusta la selección; en cualquier otro sitio, desplaza el texto con inercia.
 * - Pellizcar cambia el tamaño de la letra.
 */
class TouchInputStrategy(
    context: Context,
    private val host: EditorSurfaceHost,
) : EditorInputStrategy {

    private var activeHandle: Int = 0 // 0 = ninguno, 1 = ancla inicio, 2 = cabeza fin
    private var fixedEnd: CoreSelectionEnd? = null

    /** La gota cuelga bajo el texto: lo que hay del dedo a la fila que se está ajustando. */
    private var handleDropPx: Float = 0f
    private var zoomAccumScale: Float = 1f

    /** El toque frenó el texto, que iba deslizándose. */
    private var isStopping = false
    private var isTextTapped = false
    private var doubleTappedAt = 0L

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                zoomAccumScale = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomAccumScale *= detector.scaleFactor
                if (zoomAccumScale >= 1.09f) {
                    host.adjustFontSize(1)
                    zoomAccumScale = 1f
                } else if (zoomAccumScale <= 0.91f) {
                    host.adjustFontSize(-1)
                    zoomAccumScale = 1f
                }
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                isStopping = host.cancelFling()
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                // Tocar para frenar el texto no es elegir dónde escribir.
                val isThird = e.downTime - doubleTappedAt < ViewConfiguration.getDoubleTapTimeout() + ViewConfiguration.getTapTimeout()
                isTextTapped = !isStopping && tap(e, clickCount = if (isThird) 3 else 1)
                return true
            }

            /** Al salir, el teclado puede mover el texto: espera a que ya no llegue un segundo toque. */
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isTextTapped) host.showSoftKeyboard()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                tap(e, clickCount = 2)
                doubleTappedAt = e.eventTime
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                host.requestEditorFocus()
                if (host.isOverGutter(e.x)) return
                val (line, col) = host.hitTest(e.x, e.y)
                host.dispatchCoreAction(
                    CoreEditorAction.ClickAt(
                        line = line,
                        visualCol = col,
                        extend = false,
                        addCursor = false,
                        clickCount = 2,
                    ),
                )
                host.requestContextMenu(e.x, e.y)
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                host.scrollByPixels(distanceX, distanceY)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                host.flingScroll(-velocityX, -velocityY)
                return true
            }
        },
    )

    /** Lo que haya en ese punto. Devuelve si es texto. */
    private fun tap(e: MotionEvent, clickCount: Int): Boolean {
        host.requestEditorFocus()
        if (host.openStickyLineAt(e.x, e.y)) return false
        val (line, col) = host.hitTest(e.x, e.y)
        if (host.isOverBreakpointGutter(e.x)) {
            host.toggleBreakpointAtLine(line)
            return false
        }
        val folded = if (host.isOverGutter(e.x)) line else host.foldMarkerAt(e.x, e.y)
        if (folded != null) {
            host.dispatchCoreAction(CoreEditorAction.ToggleFold(folded))
            return false
        }
        // Del segundo toque ya se encargó el primero.
        if (host.isOverLens(e.x, e.y)) return clickCount == 1 && !host.runLensAt(e.x, e.y)
        if (host.openColorAt(e.x, e.y)) return false
        host.dispatchCoreAction(
            CoreEditorAction.ClickAt(
                line = line,
                visualCol = col,
                extend = e.metaState and KeyEvent.META_SHIFT_ON != 0,
                addCursor = e.metaState and KeyEvent.META_ALT_ON != 0,
                clickCount = clickCount,
            ),
        )
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val hitHandle = host.hitTestSelectionHandle(event.x, event.y)
            if (hitHandle != 0) {
                val ends = host.selectionEnds()
                if (ends != null) {
                    activeHandle = hitHandle
                    val dragged = if (hitHandle == 1) ends.start else ends.end
                    fixedEnd = if (hitHandle == 1) ends.end else ends.start
                    handleDropPx = event.y - host.rowCenterY(dragged.row)
                    host.cancelFling()
                    return true
                }
            }
        }

        if (activeHandle != 0) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val anchor = fixedEnd ?: return true
                    val dragged = host.hitTest(event.x, event.y - handleDropPx)
                    host.dispatchCoreAction(
                        CoreEditorAction.SetSelectionRange(
                            anchorLine = anchor.line,
                            anchorColUtf16 = anchor.colUtf16,
                            activeLine = dragged.line,
                            activeColUtf16 = dragged.colUtf16,
                        ),
                    )
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeHandle = 0
                    fixedEnd = null
                    return true
                }
            }
        }

        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) {
            return true
        }
        return gestureDetector.onTouchEvent(event)
    }
}
