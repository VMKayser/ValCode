package dev.valcode.ide.ui.editor

import android.view.KeyEvent

/** Pure-Kotlin key stroke descriptor enabling JVM unit testing without Android framework mocks. */
data class KeyStroke(
    val keyCode: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val meta: Boolean = false,
)

enum class KeyCommand {
    SAVE,
    UNDO,
    REDO,
    COPY,
    CUT,
    PASTE,
    SELECT_ALL,
    SELECT_NEXT_OCCURRENCE,
    TOGGLE_COMMENT,
    MOVE_LINE_UP,
    MOVE_LINE_DOWN,
    FIND,
    REPLACE,
    QUICK_OPEN,
    COMMAND_PALETTE,
    TOGGLE_SIDEBAR,
    TOGGLE_PANEL,
    SPLIT_EDITOR,
    CLOSE_TAB,
    NEXT_TAB,
    INDENT,
    OUTDENT,
    ZOOM_IN,
    ZOOM_OUT,
    OPEN_SETTINGS,
    OPEN_THEME_PICKER,
    CLOSE_ALL_TABS,
    GLOBAL_SEARCH,
    TRIGGER_COMPLETION,
    GOTO_DEFINITION,
    SHOW_HOVER,
    FORMAT_DOCUMENT,
    CHANGE_LANGUAGE_MODE,
    DEBUG_START_OR_CONTINUE,
    DEBUG_STOP,
    TOGGLE_BREAKPOINT,
    DEBUG_STEP_OVER,
    DEBUG_STEP_INTO,
    DEBUG_STEP_OUT,
}

sealed interface KeyMatchResult {
    data class Matched(val command: KeyCommand) : KeyMatchResult
    data class PendingChord(val hint: String) : KeyMatchResult
    data object Unmatched : KeyMatchResult
}

/**
 * VS Code-compatible shortcut matcher supporting single chords and 2-step chords (`Ctrl+K ...`).
 */
class KeybindingEngine(
    private val chordTimeoutMs: Long = 1500L,
) {
    private var pendingPrefix: KeyStroke? = null
    private var pendingTimestampMs: Long = 0L

    fun hasPendingChord(nowMs: Long): Boolean {
        val active = pendingPrefix != null && (nowMs - pendingTimestampMs) <= chordTimeoutMs
        if (!active) pendingPrefix = null
        return active
    }

    fun clearPending() {
        pendingPrefix = null
    }

    fun match(stroke: KeyStroke, nowMs: Long): KeyMatchResult {
        if (isModifierOnlyKey(stroke.keyCode)) {
            return KeyMatchResult.Unmatched
        }

        if (pendingPrefix != null && (nowMs - pendingTimestampMs) <= chordTimeoutMs) {
            val first = pendingPrefix!!
            pendingPrefix = null
            if (first.ctrl && first.keyCode == KeyEvent.KEYCODE_K) {
                val secondCmd = when {
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.OPEN_SETTINGS
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_T -> KeyCommand.OPEN_THEME_PICKER
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_W -> KeyCommand.CLOSE_ALL_TABS
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_C -> KeyCommand.TOGGLE_COMMENT
                    stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_I -> KeyCommand.SHOW_HOVER
                    !stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_M -> KeyCommand.CHANGE_LANGUAGE_MODE
                    else -> null
                }
                if (secondCmd != null) return KeyMatchResult.Matched(secondCmd)
            }
            return KeyMatchResult.Unmatched
        }
        pendingPrefix = null

        // Initiate 2-step VS Code chord on Ctrl+K
        if (stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_K) {
            pendingPrefix = stroke
            pendingTimestampMs = nowMs
            return KeyMatchResult.PendingChord("Se presionó Ctrl+K. Esperando segunda tecla...")
        }

        val cmd = when {
            stroke.ctrl && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_P -> KeyCommand.COMMAND_PALETTE
            stroke.ctrl && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_F -> KeyCommand.GLOBAL_SEARCH
            stroke.ctrl && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_Z -> KeyCommand.REDO
            stroke.alt && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_F -> KeyCommand.FORMAT_DOCUMENT
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F5 -> KeyCommand.DEBUG_START_OR_CONTINUE
            !stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F5 -> KeyCommand.DEBUG_STOP
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F9 -> KeyCommand.TOGGLE_BREAKPOINT
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F10 -> KeyCommand.DEBUG_STEP_OVER
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F11 -> KeyCommand.DEBUG_STEP_INTO
            !stroke.ctrl && stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F11 -> KeyCommand.DEBUG_STEP_OUT
            !stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F12 -> KeyCommand.GOTO_DEFINITION
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_SPACE -> KeyCommand.TRIGGER_COMPLETION
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_S -> KeyCommand.SAVE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_Z -> KeyCommand.UNDO
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_Y -> KeyCommand.REDO
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_C -> KeyCommand.COPY
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_X -> KeyCommand.CUT
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_V -> KeyCommand.PASTE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_A -> KeyCommand.SELECT_ALL
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_D -> KeyCommand.SELECT_NEXT_OCCURRENCE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_SLASH -> KeyCommand.TOGGLE_COMMENT
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_F -> KeyCommand.FIND
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_H -> KeyCommand.REPLACE
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_P -> KeyCommand.QUICK_OPEN
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_B -> KeyCommand.TOGGLE_SIDEBAR
            stroke.ctrl && !stroke.shift && !stroke.alt && (stroke.keyCode == KeyEvent.KEYCODE_J || stroke.keyCode == KeyEvent.KEYCODE_GRAVE) -> KeyCommand.TOGGLE_PANEL
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_BACKSLASH -> KeyCommand.SPLIT_EDITOR
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_W -> KeyCommand.CLOSE_TAB
            stroke.ctrl && !stroke.shift && !stroke.alt && stroke.keyCode == KeyEvent.KEYCODE_TAB -> KeyCommand.NEXT_TAB
            stroke.ctrl && (stroke.keyCode == KeyEvent.KEYCODE_EQUALS || stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_ADD) -> KeyCommand.ZOOM_IN
            stroke.ctrl && (stroke.keyCode == KeyEvent.KEYCODE_MINUS || stroke.keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT) -> KeyCommand.ZOOM_OUT
            stroke.alt && !stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_DPAD_UP -> KeyCommand.MOVE_LINE_UP
            stroke.alt && !stroke.ctrl && stroke.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> KeyCommand.MOVE_LINE_DOWN
            !stroke.ctrl && !stroke.alt && stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_TAB -> KeyCommand.OUTDENT
            !stroke.ctrl && !stroke.alt && !stroke.shift && stroke.keyCode == KeyEvent.KEYCODE_TAB -> KeyCommand.INDENT
            else -> null
        }

        return if (cmd != null) KeyMatchResult.Matched(cmd) else KeyMatchResult.Unmatched
    }

    private fun isModifierOnlyKey(keyCode: Int): Boolean = keyCode in setOf(
        KeyEvent.KEYCODE_CTRL_LEFT,
        KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_SHIFT_LEFT,
        KeyEvent.KEYCODE_SHIFT_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT,
        KeyEvent.KEYCODE_ALT_RIGHT,
        KeyEvent.KEYCODE_META_LEFT,
        KeyEvent.KEYCODE_META_RIGHT,
        KeyEvent.KEYCODE_CAPS_LOCK,
    )
}
