package dev.valcode.ide.ui.editor

import android.content.Context
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.ScaleGestureDetector
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreSelectionEnd

/**
 * Estrategia táctil opcional (`InputMode.TOUCH`) para uso sin teclado/ratón físico:
 * - Tap simple: posiciona cursor y muestra teclado en pantalla.
 * - Doble tap: selecciona palabra.
 * - Pulsación larga: selecciona palabra y abre menú contextual.
 * - Arrastrar gotas de selección: extiende selección simétricamente vía `SetSelectionRange`.
 * - Deslizamiento con inercia (`OverScroller`) + Pinch-to-Zoom de tamaño de fuente.
 * - Si hay teclado/ratón conectado simultáneamente, delega teclas y rueda al camino Desktop.
 */
class TouchInputStrategy(
    private val context: Context,
    private val host: EditorSurfaceHost,
    private val fallbackDesktop: DesktopInputStrategy = DesktopInputStrategy(context, host),
) : EditorInputStrategy {

    private var activeHandle: Int = 0 // 0 = ninguno, 1 = ancla inicio, 2 = cabeza fin
    private var fixedEnd: CoreSelectionEnd? = null

    /** La gota cuelga bajo el texto: lo que hay del dedo a la fila que se está ajustando. */
    private var handleDropPx: Float = 0f
    private var zoomAccumScale: Float = 1f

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
                host.cancelFling()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                host.requestEditorFocus()
                if (host.isOverGutter(e.x)) {
                    val (line, _) = host.hitTest(e.x, e.y)
                    if (host.isOverBreakpointGutter(e.x)) {
                        host.toggleBreakpointAtLine(line)
                    } else {
                        host.dispatchCoreAction(CoreEditorAction.ToggleFold(line))
                    }
                    return true
                }
                host.foldMarkerAt(e.x, e.y)?.let { folded ->
                    host.dispatchCoreAction(CoreEditorAction.ToggleFold(folded))
                    return true
                }
                if (host.runLensAt(e.x, e.y)) return true
                val (line, col) = host.hitTest(e.x, e.y)
                host.dispatchCoreAction(
                    CoreEditorAction.ClickAt(
                        line = line,
                        visualCol = col,
                        extend = false,
                        addCursor = false,
                        clickCount = 1,
                    ),
                )
                host.showSoftKeyboard()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                host.requestEditorFocus()
                if (host.runLensAt(e.x, e.y)) return true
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

    override fun onKeyDown(event: KeyEvent): Boolean = fallbackDesktop.onKeyDown(event)

    override fun onKeyUp(event: KeyEvent): Boolean = fallbackDesktop.onKeyUp(event)

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        fallbackDesktop.onGenericMotionEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Si viene de un ratón físico aunque estemos en modo táctil/auto, delegar a Desktop.
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
            return fallbackDesktop.onTouchEvent(event)
        }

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

    override fun pointerIconFor(event: MotionEvent): PointerIcon? =
        fallbackDesktop.pointerIconFor(event)
}
