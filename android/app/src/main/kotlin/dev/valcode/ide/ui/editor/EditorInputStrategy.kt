package dev.valcode.ide.ui.editor

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import dev.valcode.ide.bridge.CoreEditorAction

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
    fun hitTestLineAndCol(xPx: Float, yPx: Float): Pair<Int, Int>
    fun isOverGutter(xPx: Float): Boolean
    fun isOverBreakpointGutter(xPx: Float): Boolean
    fun isOverMinimap(xPx: Float): Boolean
    fun dispatchCoreAction(action: CoreEditorAction)
    fun dispatchKeyCommand(command: KeyCommand)
    fun onChordHint(hint: String?)
    fun toggleBreakpointAtLine(line: Int)
    fun scrollByPixels(dx: Float, dy: Float)
    fun flingScroll(velocityX: Float, velocityY: Float)
    fun cancelFling()
    fun showSoftKeyboard()
    fun getSelectionEndpoints(): Pair<Pair<Int, Int>, Pair<Int, Int>>?
    fun hitTestSelectionHandle(xPx: Float, yPx: Float): Int
    fun adjustFontSize(deltaSp: Int)
    fun requestContextMenu(xPx: Float, yPx: Float)
    fun requestEditorFocus()
}

/**
 * Decouples physical keyboard + mouse/trackpad (`DesktopInputStrategy`, Phase 1 primary)
 * from future finger/stylus gestures (`TouchInputStrategy`, Phase 4).
 */
interface EditorInputStrategy {
    fun onKeyDown(event: KeyEvent): Boolean
    fun onKeyUp(event: KeyEvent): Boolean
    fun onGenericMotionEvent(event: MotionEvent): Boolean
    fun onTouchEvent(event: MotionEvent): Boolean
    fun pointerIconFor(event: MotionEvent): PointerIcon?
}
