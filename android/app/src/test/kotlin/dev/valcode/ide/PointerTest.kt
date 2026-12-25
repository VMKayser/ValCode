package dev.valcode.ide

import android.view.MotionEvent
import dev.valcode.ide.ui.editor.Pointer
import org.junit.Assert.assertEquals
import org.junit.Test

class PointerTest {
    @Test
    fun `two fingers on a touchpad scroll instead of selecting`() {
        assertEquals(Pointer.FINGER, Pointer.of(isFromMouse = false, MotionEvent.CLASSIFICATION_NONE))
        assertEquals(Pointer.FINGER, Pointer.of(isFromMouse = false, MotionEvent.CLASSIFICATION_DEEP_PRESS))
        assertEquals(Pointer.MOUSE, Pointer.of(isFromMouse = true, MotionEvent.CLASSIFICATION_NONE))
        assertEquals(Pointer.TOUCHPAD_GESTURE, Pointer.of(isFromMouse = true, MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE))
        assertEquals(Pointer.TOUCHPAD_GESTURE, Pointer.of(isFromMouse = true, MotionEvent.CLASSIFICATION_PINCH))
    }
}
