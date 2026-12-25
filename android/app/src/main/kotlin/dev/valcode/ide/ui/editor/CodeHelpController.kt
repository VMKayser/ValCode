package dev.valcode.ide.ui.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.bridge.CoreSignature
import dev.valcode.ide.bridge.CoreSignatureHelp
import dev.valcode.ide.bridge.ValCodeCoreClient
import java.util.concurrent.Executor

/**
 * Lo que el servidor de lenguaje cuenta en un editor sin que se le pida: los parámetros de la llamada
 * que se escribe y si el error de la línea tiene arreglo.
 *
 * @param worker donde se espera al servidor.
 * @param ui el hilo de la interfaz.
 */
@Stable
class CodeHelpController(
    private val core: ValCodeCoreClient,
    private val worker: Executor,
    private val ui: Executor,
) {
    var help: CoreSignatureHelp? by mutableStateOf(null)
        private set
    var shown: Int by mutableIntStateOf(0)
        private set
    var anchor: SuggestAnchor? by mutableStateOf(null)
        private set

    /** Altura de la fila del cursor si el error que hay en ella tiene arreglo. */
    var fixAt: SuggestAnchor? by mutableStateOf(null)
        private set

    val signature: CoreSignature? get() = help?.signatures?.getOrNull(shown)
    val isOpen: Boolean get() = help != null
    var hasFix: Boolean = false
        private set

    @Volatile private var lastRequest = 0
    @Volatile private var lastFixRequest = 0
    private var isAsking = false

    /** Se movió el cursor mientras el servidor contestaba: lo que diga ya es viejo. */
    private var asksAgain = false

    /** Con varias formas de llamar a lo mismo, las flechas pasan de una a otra. */
    fun takes(action: CoreEditorAction): Boolean {
        val count = help?.signatures?.size ?: return false
        if (count < 2 || action !is CoreEditorAction.MoveCursor || action.extend || action.byWord) return false
        when (action.dir) {
            CoreMoveDir.UP -> next(-1)
            CoreMoveDir.DOWN -> next(1)
            else -> return false
        }
        return true
    }

    fun next(step: Int) {
        val count = help?.signatures?.size ?: return
        shown = (shown + step).mod(count)
    }

    fun afterAction(id: Long, action: CoreEditorAction) {
        when (action) {
            is CoreEditorAction.TypeText -> if (isOpen || isAsking || core.signatureOpens(id, action.text)) ask(id)
            is CoreEditorAction.SetComposing, is CoreEditorAction.Backspace, is CoreEditorAction.DeleteForward,
            is CoreEditorAction.DeleteWord, is CoreEditorAction.MoveCursor, is CoreEditorAction.ClickAt,
            -> if (isOpen) ask(id)
            CoreEditorAction.FinishComposing -> Unit
            else -> close()
        }
    }

    /** `Ctrl+Shift+Espacio`. */
    fun invoke(id: Long) = ask(id)

    /** `false` si no estaba abierta. */
    fun close(): Boolean {
        val wasOpen = isOpen
        lastRequest++
        isAsking = false
        asksAgain = false
        help = null
        anchor = null
        return wasOpen
    }

    private fun ask(id: Long) {
        if (isAsking) {
            asksAgain = true
            return
        }
        isAsking = true
        val request = ++lastRequest
        worker.execute {
            val found = if (request == lastRequest) core.lspSignatureHelp(id) else null
            ui.execute {
                if (request != lastRequest) return@execute
                isAsking = false
                val again = asksAgain
                asksAgain = false
                if (again) {
                    ask(id)
                } else if (found == null) {
                    close()
                } else {
                    // La que se eligió a mano sigue a la vista mientras se escribe la misma llamada.
                    val isSame = help?.signatures?.map { it.label } == found.signatures.map { it.label }
                    if (!isSame) shown = found.active
                    help = found
                    onChanged()
                }
            }
        }
    }

    /** Hay algo nuevo que colocar junto al cursor. */
    var onChanged: () -> Unit = {}

    /** El cursor se movió o cambió el texto: hasta que descanse no se sabe si hay arreglo. */
    fun forgetFix() {
        lastFixRequest++
        hasFix = false
        fixAt = null
    }

    /** El cursor lleva un momento quieto. */
    fun lookForFix(id: Long) {
        val request = ++lastFixRequest
        worker.execute {
            if (request != lastFixRequest) return@execute
            val found = runCatching { core.lspCodeActions(id, byHand = false) }.getOrDefault(emptyList())
            ui.execute {
                if (request == lastFixRequest && found.any { it.isFix }) {
                    hasFix = true
                    onChanged()
                }
            }
        }
    }

    /** Sigue al cursor al dibujar. */
    fun follow(cursor: SuggestAnchor, editorHeight: Int) {
        val isVisible = cursor.top + cursor.lineHeight > 0f && cursor.top < editorHeight
        if (isOpen) {
            if (isVisible) anchor = cursor else close()
        }
        fixAt = cursor.takeIf { hasFix && isVisible }
    }
}
