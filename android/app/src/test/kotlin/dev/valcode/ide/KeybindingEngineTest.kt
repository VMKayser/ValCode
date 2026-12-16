package dev.valcode.ide

import android.view.KeyEvent
import dev.valcode.ide.ui.editor.KeyCommand
import dev.valcode.ide.ui.editor.KeyMatchResult
import dev.valcode.ide.ui.editor.KeyStroke
import dev.valcode.ide.ui.editor.KeybindingEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeybindingEngineTest {

    @Test
    fun single_step_vscode_shortcuts_match() {
        val engine = KeybindingEngine()
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SAVE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_S, ctrl = true), 100L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.COMMAND_PALETTE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_P, ctrl = true, shift = true), 200L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SELECT_NEXT_OCCURRENCE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_D, ctrl = true), 300L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.TOGGLE_COMMENT),
            engine.match(KeyStroke(KeyEvent.KEYCODE_SLASH, ctrl = true), 400L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.MOVE_LINE_UP),
            engine.match(KeyStroke(KeyEvent.KEYCODE_DPAD_UP, alt = true), 500L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SPLIT_EDITOR),
            engine.match(KeyStroke(KeyEvent.KEYCODE_BACKSLASH, ctrl = true), 600L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.OUTDENT),
            engine.match(KeyStroke(KeyEvent.KEYCODE_TAB, shift = true), 700L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.GLOBAL_SEARCH),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F, ctrl = true, shift = true), 750L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.TRIGGER_COMPLETION),
            engine.match(KeyStroke(KeyEvent.KEYCODE_SPACE, ctrl = true), 760L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.GOTO_DEFINITION),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F12), 770L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.FORMAT_DOCUMENT),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F, alt = true, shift = true), 780L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.DEBUG_START_OR_CONTINUE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F5), 790L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.DEBUG_STOP),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F5, shift = true), 800L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.TOGGLE_BREAKPOINT),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F9), 810L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.DEBUG_STEP_OVER),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F10), 820L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.DEBUG_STEP_INTO),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F11), 830L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.DEBUG_STEP_OUT),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F11, shift = true), 840L),
        )
    }

    @Test
    fun two_step_ctrl_k_chords_work_and_respect_timeout() {
        val engine = KeybindingEngine(chordTimeoutMs = 1500L)

        val step1 = engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1000L)
        assertTrue(step1 is KeyMatchResult.PendingChord)

        val step2 = engine.match(KeyStroke(KeyEvent.KEYCODE_S, ctrl = true), 1400L)
        assertEquals(KeyMatchResult.Matched(KeyCommand.OPEN_SETTINGS), step2)

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1500L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SHOW_HOVER),
            engine.match(KeyStroke(KeyEvent.KEYCODE_I, ctrl = true), 1600L),
        )

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1700L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.CHANGE_LANGUAGE_MODE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_M), 1800L),
        )

        // Timeout expires after > 1500ms: clears pending Ctrl+K so Ctrl+S runs normal SAVE instead of OPEN_SETTINGS
        val step1b = engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 2000L)
        assertTrue(step1b is KeyMatchResult.PendingChord)
        val afterTimeout = engine.match(KeyStroke(KeyEvent.KEYCODE_S, ctrl = true), 4000L)
        assertEquals(KeyMatchResult.Matched(KeyCommand.SAVE), afterTimeout)
        assertTrue(!engine.hasPendingChord(4000L))
    }
}
