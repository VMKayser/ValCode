package dev.valcode.ide

import android.view.KeyEvent
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionKeyAnswer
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
            KeyMatchResult.Matched(KeyCommand.PREV_TAB),
            engine.match(KeyStroke(KeyEvent.KEYCODE_PAGE_UP, ctrl = true), 710L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.NEXT_TAB),
            engine.match(KeyStroke(KeyEvent.KEYCODE_PAGE_DOWN, ctrl = true), 720L),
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
            KeyMatchResult.Matched(KeyCommand.FIND_REFERENCES),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F12, shift = true), 772L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.RENAME_SYMBOL),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F2), 773L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.QUICK_FIX),
            engine.match(KeyStroke(KeyEvent.KEYCODE_PERIOD, ctrl = true), 774L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.TRIGGER_PARAMETER_HINTS),
            engine.match(KeyStroke(KeyEvent.KEYCODE_SPACE, ctrl = true, shift = true), 775L),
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
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.COMMAND_PALETTE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F1), 850L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.NEXT_PROBLEM),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F8), 860L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.PREV_PROBLEM),
            engine.match(KeyStroke(KeyEvent.KEYCODE_F8, shift = true), 870L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.NEW_UNTITLED_FILE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_N, ctrl = true), 880L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.GOTO_LINE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_G, ctrl = true), 890L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.GOTO_SYMBOL),
            engine.match(KeyStroke(KeyEvent.KEYCODE_O, ctrl = true, shift = true), 900L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.DELETE_LINE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true, shift = true), 910L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SELECT_LINE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_L, ctrl = true), 920L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SELECT_ALL_OCCURRENCES),
            engine.match(KeyStroke(KeyEvent.KEYCODE_L, ctrl = true, shift = true), 930L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.DUPLICATE_LINE_UP),
            engine.match(KeyStroke(KeyEvent.KEYCODE_DPAD_UP, alt = true, shift = true), 940L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.ADD_CURSOR_BELOW),
            engine.match(KeyStroke(KeyEvent.KEYCODE_DPAD_DOWN, ctrl = true, alt = true), 950L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.NAVIGATE_BACK),
            engine.match(KeyStroke(KeyEvent.KEYCODE_DPAD_LEFT, alt = true), 960L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.TOGGLE_WORD_WRAP),
            engine.match(KeyStroke(KeyEvent.KEYCODE_Z, alt = true), 970L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.NEW_TERMINAL),
            engine.match(KeyStroke(KeyEvent.KEYCODE_GRAVE, ctrl = true, shift = true), 980L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.JUMP_TO_BRACKET),
            engine.match(KeyStroke(KeyEvent.KEYCODE_BACKSLASH, ctrl = true, shift = true), 990L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.INDENT_LINE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_RIGHT_BRACKET, ctrl = true), 1000L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.ZOOM_RESET),
            engine.match(KeyStroke(KeyEvent.KEYCODE_0, ctrl = true), 1010L),
        )
    }

    @Test
    fun two_step_ctrl_k_chords_work_and_respect_timeout() {
        val engine = KeybindingEngine(chordTimeoutMs = 1500L)

        val step1 = engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1000L)
        assertTrue(step1 is KeyMatchResult.PendingChord)

        val step2 = engine.match(KeyStroke(KeyEvent.KEYCODE_S, ctrl = true), 1400L)
        assertEquals(KeyMatchResult.Matched(KeyCommand.OPEN_KEYBINDINGS), step2)

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1450L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SAVE_ALL),
            engine.match(KeyStroke(KeyEvent.KEYCODE_S), 1480L),
        )

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1481L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.OPEN_FOLDER),
            engine.match(KeyStroke(KeyEvent.KEYCODE_O, ctrl = true), 1482L),
        )

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1485L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.MARKDOWN_PREVIEW_BESIDE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_V), 1490L),
        )
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.MARKDOWN_PREVIEW),
            engine.match(KeyStroke(KeyEvent.KEYCODE_V, ctrl = true, shift = true), 1495L),
        )

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1500L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.SHOW_HOVER),
            engine.match(KeyStroke(KeyEvent.KEYCODE_I, ctrl = true), 1600L),
        )

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1650L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.OPEN_KEYBINDINGS),
            engine.match(KeyStroke(KeyEvent.KEYCODE_R, ctrl = true), 1680L),
        )

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1690L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.TOGGLE_ZEN_MODE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_Z), 1695L),
        )

        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 1700L) is KeyMatchResult.PendingChord)
        assertEquals(
            KeyMatchResult.Matched(KeyCommand.CHANGE_LANGUAGE_MODE),
            engine.match(KeyStroke(KeyEvent.KEYCODE_M), 1800L),
        )

        // Timeout expires after > 1500ms: clears pending Ctrl+K so Ctrl+S runs normal SAVE instead of OPEN_KEYBINDINGS
        val step1b = engine.match(KeyStroke(KeyEvent.KEYCODE_K, ctrl = true), 2000L)
        assertTrue(step1b is KeyMatchResult.PendingChord)
        val afterTimeout = engine.match(KeyStroke(KeyEvent.KEYCODE_S, ctrl = true), 4000L)
        assertEquals(KeyMatchResult.Matched(KeyCommand.SAVE), afterTimeout)
        assertTrue(!engine.hasPendingChord(4000L))
    }

    @Test
    fun extension_shortcuts_win_and_can_have_two_parts() {
        val engine = KeybindingEngine()
        val asked = mutableListOf<String>()
        val call = CoreExtensionCall("x")
        engine.askExtensions = { keys ->
            asked += keys
            when (keys) {
                "ctrl+b", "ctrl+k v", "alt+l alt+o", "ctrl+shift+]" -> CoreExtensionKeyAnswer.Runs(call)
                "ctrl+k", "alt+l" -> CoreExtensionKeyAnswer.Waits
                else -> CoreExtensionKeyAnswer.Nothing
            }
        }
        val ctrlK = KeyStroke(KeyEvent.KEYCODE_K, ctrl = true)
        assertEquals(KeyMatchResult.OfExtension, engine.match(KeyStroke(KeyEvent.KEYCODE_B, ctrl = true), 0L))
        assertEquals(KeyMatchResult.OfExtension, engine.match(KeyStroke(KeyEvent.KEYCODE_RIGHT_BRACKET, ctrl = true, shift = true), 0L))
        assertTrue(engine.match(KeyStroke(KeyEvent.KEYCODE_L, alt = true), 10L) is KeyMatchResult.PendingChord)
        assertEquals(KeyMatchResult.OfExtension, engine.match(KeyStroke(KeyEvent.KEYCODE_O, alt = true), 20L))
        assertTrue(engine.match(ctrlK, 30L) is KeyMatchResult.PendingChord)
        assertEquals(KeyMatchResult.OfExtension, engine.match(KeyStroke(KeyEvent.KEYCODE_V), 40L))
        // La segunda parte que no es suya sigue siendo de ValCode.
        engine.match(ctrlK, 50L)
        assertEquals(KeyMatchResult.Matched(KeyCommand.TOGGLE_ZEN_MODE), engine.match(KeyStroke(KeyEvent.KEYCODE_Z), 60L))
        // Pasado un rato ya no hay nada a medias.
        engine.match(ctrlK, 100L)
        assertEquals(KeyMatchResult.Unmatched, engine.match(KeyStroke(KeyEvent.KEYCODE_V), 5000L))
        assertEquals("v", asked.last())
        // Con AltGr se está escribiendo.
        asked.clear()
        engine.match(KeyStroke(KeyEvent.KEYCODE_Q, alt = true, isTyping = true), 6000L)
        assertTrue(asked.isEmpty())
    }
}
