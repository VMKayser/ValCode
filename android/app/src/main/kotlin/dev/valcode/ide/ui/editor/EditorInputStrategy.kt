package dev.valcode.ide.ui.editor

import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreSelectionEnds
import dev.valcode.ide.bridge.CoreTextPosition

enum class InputMode {
    DESKTOP,
    TOUCH,
    AUTO,
}

/**
 * Coordinates surface hit-testing and side effects exposed by `EditorSurfaceView`
 * to an `EditorInputStrategy`.
 */
interface EditorSurfaceHost {
    fun currentDocId(): Long?
    fun visibleLineCount(): Int
    fun hitTest(xPx: Float, yPx: Float): CoreTextPosition
    fun isOverGutter(xPx: Float): Boolean
    fun isOverBreakpointGutter(xPx: Float): Boolean
    fun isOverScrollbar(xPx: Float, yPx: Float): Boolean

    /** Línea plegada cuyo «⋯» está en ese punto. */
    fun foldMarkerAt(xPx: Float, yPx: Float): Int?

    fun isOverLens(xPx: Float, yPx: Float): Boolean

    /** Hace lo que dice la opción que hay en ese punto, si hay alguna. */
    fun runLensAt(xPx: Float, yPx: Float): Boolean

    /** Abre el selector del color cuya muestra hay en ese punto, si hay alguna. */
    fun openColorAt(xPx: Float, yPx: Float): Boolean

    fun isOverColor(xPx: Float, yPx: Float): Boolean

    /** Va a la línea del encabezado fijo que hay en ese punto, si hay alguna. */
    fun openStickyLineAt(xPx: Float, yPx: Float): Boolean
    fun dispatchCoreAction(action: CoreEditorAction)
    fun dispatchKeyCommand(command: KeyCommand)
    fun onChordHint(hint: String?)
    fun toggleBreakpointAtLine(line: Int)
    fun scrollByPixels(dx: Float, dy: Float)
    fun flingScroll(velocityX: Float, velocityY: Float)

    /** Devuelve si el texto iba deslizándose. */
    fun cancelFling(): Boolean
    fun showSoftKeyboard()
    fun selectionEnds(): CoreSelectionEnds?

    /** 0 = ninguno, 1 = inicio, 2 = fin. */
    fun hitTestSelectionHandle(xPx: Float, yPx: Float): Int

    /** Centro vertical de una fila de la pantalla. */
    fun rowCenterY(row: Int): Float
    fun adjustFontSize(deltaSp: Int)
    fun requestContextMenu(xPx: Float, yPx: Float)
    fun requestEditorFocus()
}

/** Con qué se toca. */
internal enum class Pointer {
    MOUSE,

    /** También un lápiz. */
    FINGER,

    /** Dos dedos sobre un panel táctil: Android los manda como un dedo que se desliza o que pellizca. */
    TOUCHPAD_GESTURE;

    companion object {
        /** Un panel táctil dice que lo que toca es un dedo: por eso se mira de dónde viene y no con qué se toca. */
        fun of(event: MotionEvent): Pointer = of(
            isFromMouse = event.isFromSource(InputDevice.SOURCE_MOUSE),
            classification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.classification else MotionEvent.CLASSIFICATION_NONE,
        )

        fun of(isFromMouse: Boolean, classification: Int): Pointer = when {
            !isFromMouse -> FINGER
            classification == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE || classification == MotionEvent.CLASSIFICATION_PINCH -> TOUCHPAD_GESTURE
            else -> MOUSE
        }
    }
}

/**
 * Lo que hace un toque en el editor. En una tablet con teclado se usan el ratón y el dedo a la vez, así
 * que no depende de [InputMode]: cada gesto va a `DesktopInputStrategy` o a `TouchInputStrategy` según su [Pointer].
 */
interface EditorInputStrategy {
    fun onTouchEvent(event: MotionEvent): Boolean
}
