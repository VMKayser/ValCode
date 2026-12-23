package dev.valcode.ide.ui.editor

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.rust.ValCodeException

/**
 * Minimal Android IME bridge backed strictly by Rust `core-buffer` (Rule R-01).
 * Never caches the full document inside the JVM.
 *
 * Es de un solo documento: al cambiar de pestaña se crea otra. Así, la palabra que el teclado tenía a
 * medias termina en el archivo donde se escribió.
 */
class ValCodeInputConnection(
    private val targetView: View,
    private val coreClient: ValCodeCoreClient,
    private val docId: Long?,
    private val apply: (docId: Long, action: CoreEditorAction) -> Unit,
    /** `typed`: el cambio lo escribió la persona, así que el cursor debe quedar a la vista. */
    private val onAfterMutation: (typed: Boolean) -> Unit,
) : BaseInputConnection(targetView, true) {

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = withDocument(false) { id ->
        apply(id, CoreEditorAction.TypeText(text?.toString().orEmpty(), SystemClock.uptimeMillis()))
        onAfterMutation(true)
        true
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = withDocument(false) { id ->
        apply(id, CoreEditorAction.SetComposing(text?.toString().orEmpty()))
        onAfterMutation(true)
        true
    }

    override fun finishComposingText(): Boolean = withDocument(true) { id ->
        apply(id, CoreEditorAction.FinishComposing)
        onAfterMutation(false)
        true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean = withDocument(false) { id ->
        val now = SystemClock.uptimeMillis()
        repeat(beforeLength.coerceIn(0, 64)) {
            apply(id, CoreEditorAction.Backspace(now))
        }
        repeat(afterLength.coerceIn(0, 64)) {
            apply(id, CoreEditorAction.DeleteForward(now))
        }
        onAfterMutation(true)
        true
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence =
        withDocument("") { id -> coreClient.getTextAroundCursor(id, n.coerceIn(0, 256)).before }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence =
        withDocument("") { id -> coreClient.getTextAroundCursor(id, n.coerceIn(0, 256)).after }

    override fun getSelectedText(flags: Int): CharSequence? =
        withDocument(null) { id -> coreClient.getTextAroundCursor(id, 0).selected.ifEmpty { null } }

    private inline fun <T> withDocument(closed: T, block: (docId: Long) -> T): T {
        val id = docId ?: return closed
        return ifDocumentOpen(closed) { block(id) }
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

/**
 * Lo que devuelve [block], o [closed] si el documento ya se cerró. Al cerrar una pestaña, el teclado y
 * las teclas en camino le siguen hablando a su editor hasta que la pantalla se rehace.
 */
internal inline fun <T> ifDocumentOpen(closed: T, block: () -> T): T =
    try {
        block()
    } catch (_: ValCodeException.DocumentNotFound) {
        closed
    }
