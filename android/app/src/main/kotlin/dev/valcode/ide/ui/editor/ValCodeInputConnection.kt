package dev.valcode.ide.ui.editor

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.ValCodeCoreClient

/**
 * Minimal Android IME bridge backed strictly by Rust `core-buffer` (Rule R-01).
 * Never caches the full document inside the JVM.
 */
class ValCodeInputConnection(
    private val targetView: View,
    private val coreClient: ValCodeCoreClient,
    private val docIdProvider: () -> Long?,
    /** `typed`: el cambio lo escribió la persona, así que el cursor debe quedar a la vista. */
    private val onAfterMutation: (typed: Boolean) -> Unit,
) : BaseInputConnection(targetView, true) {

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        val docId = docIdProvider() ?: return false
        val str = text?.toString().orEmpty()
        coreClient.applyAction(
            docId,
            CoreEditorAction.InsertText(str, SystemClock.uptimeMillis()),
        )
        onAfterMutation(true)
        return true
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        val docId = docIdProvider() ?: return false
        coreClient.applyAction(docId, CoreEditorAction.SetComposing(text?.toString().orEmpty()))
        onAfterMutation(true)
        return true
    }

    override fun finishComposingText(): Boolean {
        val docId = docIdProvider() ?: return true
        coreClient.applyAction(docId, CoreEditorAction.FinishComposing)
        onAfterMutation(false)
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        val docId = docIdProvider() ?: return false
        val now = SystemClock.uptimeMillis()
        repeat(beforeLength.coerceIn(0, 64)) {
            coreClient.applyAction(docId, CoreEditorAction.Backspace(now))
        }
        repeat(afterLength.coerceIn(0, 64)) {
            coreClient.applyAction(docId, CoreEditorAction.DeleteForward(now))
        }
        onAfterMutation(true)
        return true
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
        val docId = docIdProvider() ?: return ""
        return coreClient.getTextAroundCursor(docId, n.coerceIn(0, 256)).before
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence {
        val docId = docIdProvider() ?: return ""
        return coreClient.getTextAroundCursor(docId, n.coerceIn(0, 256)).after
    }

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        return if (event.action == KeyEvent.ACTION_DOWN) {
            targetView.onKeyDown(event.keyCode, event)
        } else {
            targetView.onKeyUp(event.keyCode, event)
        }
    }
}
