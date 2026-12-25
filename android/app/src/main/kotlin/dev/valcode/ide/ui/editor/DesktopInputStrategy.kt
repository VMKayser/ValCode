package dev.valcode.ide.ui.editor

import android.content.Context
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreMoveDir
import kotlin.math.abs

/**
 * Desktop-mode input handler (`InputMode.DESKTOP`) tailored for physical keyboards
 * (Spanish dead-key accents + VS Code multi-key chords) and physical mice/trackpads.
 */
class DesktopInputStrategy(
    private val context: Context,
    private val host: EditorSurfaceHost,
    private val keybindings: KeybindingEngine = KeybindingEngine(),
) : EditorInputStrategy {

    private var deadCharAccent: Int = 0
    private var lastClickTimeMs: Long = 0L
    private var clickStreak: Int = 0
    private var lastClickX: Float = -100f
    private var lastClickY: Float = -100f
    private var isDraggingSelection: Boolean = false

    override fun onKeyDown(event: KeyEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        when (val matched = keybindings.match(event.toStroke(), now)) {
            is KeyMatchResult.PendingChord -> {
                host.onChordHint(matched.hint)
                return true
            }
            is KeyMatchResult.Matched -> {
                host.onChordHint(null)
                host.dispatchKeyCommand(matched.command)
                return true
            }
            KeyMatchResult.OfExtension -> {
                host.onChordHint(null)
                return true
            }
            KeyMatchResult.Unmatched -> {
                host.onChordHint(null)
            }
        }

        // Standard editor navigation & editing keys
        val navAction: CoreEditorAction? = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> CoreEditorAction.MoveCursor(
                dir = CoreMoveDir.LEFT,
                extend = event.isShiftPressed,
                byWord = event.isCtrlPressed,
            )
            KeyEvent.KEYCODE_DPAD_RIGHT -> CoreEditorAction.MoveCursor(
                dir = CoreMoveDir.RIGHT,
                extend = event.isShiftPressed,
                byWord = event.isCtrlPressed,
            )
            KeyEvent.KEYCODE_DPAD_UP -> CoreEditorAction.MoveCursor(
                dir = CoreMoveDir.UP,
                extend = event.isShiftPressed,
                byWord = false,
            )
            KeyEvent.KEYCODE_DPAD_DOWN -> CoreEditorAction.MoveCursor(
                dir = CoreMoveDir.DOWN,
                extend = event.isShiftPressed,
                byWord = false,
            )
            KeyEvent.KEYCODE_MOVE_HOME -> CoreEditorAction.MoveCursor(
                dir = if (event.isCtrlPressed) CoreMoveDir.DOC_START else CoreMoveDir.LINE_START,
                extend = event.isShiftPressed,
                byWord = false,
            )
            KeyEvent.KEYCODE_MOVE_END -> CoreEditorAction.MoveCursor(
                dir = if (event.isCtrlPressed) CoreMoveDir.DOC_END else CoreMoveDir.LINE_END,
                extend = event.isShiftPressed,
                byWord = false,
            )
            KeyEvent.KEYCODE_PAGE_UP -> CoreEditorAction.MoveCursor(
                dir = CoreMoveDir.PAGE_UP,
                extend = event.isShiftPressed,
                byWord = false,
                pageLines = host.visibleLineCount(),
            )
            KeyEvent.KEYCODE_PAGE_DOWN -> CoreEditorAction.MoveCursor(
                dir = CoreMoveDir.PAGE_DOWN,
                extend = event.isShiftPressed,
                byWord = false,
                pageLines = host.visibleLineCount(),
            )
            KeyEvent.KEYCODE_DEL ->
                if (event.isCtrlPressed) CoreEditorAction.DeleteWord(forward = false, now) else CoreEditorAction.Backspace(now)
            KeyEvent.KEYCODE_FORWARD_DEL ->
                if (event.isCtrlPressed) CoreEditorAction.DeleteWord(forward = true, now) else CoreEditorAction.DeleteForward(now)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                CoreEditorAction.TypeText("\n", now)
            else -> null
        }

        if (navAction != null) {
            deadCharAccent = 0
            host.dispatchCoreAction(navAction)
            return true
        }

        // Physical keyboard character typing + Spanish dead-key diacritics (´, `, ^, ¨)
        if (!event.isCtrlPressed && !event.isMetaPressed) {
            val unicode = event.getUnicodeChar(event.metaState)
            if (unicode != 0) {
                if ((unicode and KeyCharacterMap.COMBINING_ACCENT) != 0) {
                    deadCharAccent = unicode and KeyCharacterMap.COMBINING_ACCENT_MASK
                    return true
                }
                val resolvedChar = if (deadCharAccent != 0) {
                    val combined = KeyCharacterMap.getDeadChar(deadCharAccent, unicode)
                    deadCharAccent = 0
                    if (combined != 0) combined else unicode
                } else {
                    unicode
                }
                if (resolvedChar >= 0x20 || resolvedChar == '\t'.code) {
                    val text = String(Character.toChars(resolvedChar))
                    host.dispatchCoreAction(CoreEditorAction.TypeText(text, now))
                    return true
                }
            }
        }

        return false
    }

    override fun onKeyUp(event: KeyEvent): Boolean = false

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val hScroll = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
            val ctrl = (event.metaState and KeyEvent.META_CTRL_ON) != 0
            val shift = (event.metaState and KeyEvent.META_SHIFT_ON) != 0

            if (ctrl && vScroll != 0f) {
                host.adjustFontSize(if (vScroll > 0f) 1 else -1)
                return true
            }

            val scrollStepPx = 96f
            val dx = if (hScroll != 0f) {
                hScroll * scrollStepPx
            } else if (shift) {
                -vScroll * scrollStepPx
            } else {
                0f
            }
            val dy = if (shift) 0f else -vScroll * scrollStepPx
            host.scrollByPixels(dx, dy)
            return true
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        val ctrlOrShift = event.metaState
        val extend = (ctrlOrShift and KeyEvent.META_SHIFT_ON) != 0
        val alt = (ctrlOrShift and KeyEvent.META_ALT_ON) != 0

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                host.requestEditorFocus()
                if (event.buttonState == MotionEvent.BUTTON_SECONDARY) {
                    host.requestContextMenu(x, y)
                    return true
                }

                if (host.isOverGutter(x)) {
                    val (line, _) = host.hitTest(x, y)
                    if (host.isOverBreakpointGutter(x)) {
                        host.toggleBreakpointAtLine(line)
                    } else {
                        host.dispatchCoreAction(CoreEditorAction.ToggleFold(line))
                    }
                    return true
                }
                host.foldMarkerAt(x, y)?.let { folded ->
                    host.dispatchCoreAction(CoreEditorAction.ToggleFold(folded))
                    return true
                }

                if (host.runLensAt(x, y)) return true

                val now = SystemClock.uptimeMillis()
                val sameSpot = abs(x - lastClickX) < 18f && abs(y - lastClickY) < 18f
                clickStreak = if (now - lastClickTimeMs < 400L && sameSpot) {
                    ((clickStreak) % 3) + 1
                } else {
                    1
                }
                lastClickTimeMs = now
                lastClickX = x
                lastClickY = y

                val (line, col) = host.hitTest(x, y)
                host.dispatchCoreAction(
                    CoreEditorAction.ClickAt(
                        line = line,
                        visualCol = col,
                        extend = extend,
                        addCursor = alt,
                        clickCount = clickStreak,
                    ),
                )
                isDraggingSelection = true
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDraggingSelection) {
                    val (line, col) = host.hitTest(x, y)
                    host.dispatchCoreAction(
                        CoreEditorAction.ClickAt(
                            line = line,
                            visualCol = col,
                            extend = true,
                            addCursor = false,
                            clickCount = 1,
                        ),
                    )
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDraggingSelection = false
            }
        }
        return false
    }

    override fun pointerIconFor(event: MotionEvent): PointerIcon? {
        val type = when {
            host.isOverGutter(event.x) || host.isOverScrollStrip(event.x) -> PointerIcon.TYPE_ARROW
            host.isOverLens(event.x, event.y) -> PointerIcon.TYPE_HAND
            else -> PointerIcon.TYPE_TEXT
        }
        return PointerIcon.getSystemIcon(context, type)
    }
}
