package dev.valcode.ide.ui.editor

import dev.valcode.ide.bridge.CoreExtensionCall
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.valcode.ide.bridge.CoreEditorAction
import dev.valcode.ide.bridge.CoreMoveDir
import dev.valcode.ide.bridge.CoreSuggestTrigger
import dev.valcode.ide.bridge.CoreSuggestion
import dev.valcode.ide.bridge.CoreSuggestionDetails
import dev.valcode.ide.bridge.CoreSuggestionOutcome
import dev.valcode.ide.bridge.CoreSuggestions
import dev.valcode.ide.bridge.ValCodeCoreClient
import java.util.concurrent.Executor

/** Dónde empieza la palabra que se completa, en píxeles del editor. */
data class SuggestAnchor(val x: Float, val top: Float, val lineHeight: Float)

/**
 * La lista de sugerencias de un editor: qué teclas son para ella y qué se ve. Quién las busca y las
 * ordena es el núcleo.
 *
 * @param worker donde se espera al servidor de lenguaje.
 * @param ui el hilo de la interfaz.
 */
@Stable
class SuggestController(
    private val core: ValCodeCoreClient,
    private val worker: Executor,
    private val ui: Executor,
) {
    /** Lo que se está enseñando, o null. Vacía mientras contesta el servidor, o si no hay ninguna. */
    var items: List<CoreSuggestion>? by mutableStateOf(null)
        private set
    var selected: Int by mutableIntStateOf(0)
        private set
    var details: CoreSuggestionDetails? by mutableStateOf(null)
        private set
    var showsDetails: Boolean by mutableStateOf(false)
        private set
    var isAsking: Boolean by mutableStateOf(false)
        private set
    var anchor: SuggestAnchor? by mutableStateOf(null)
        private set

    /** Filas que caben a la vista, para `RePág` y `AvPág`. */
    var pageSize: Int = 12

    /** Celdas entre el principio de la palabra y el cursor. */
    var wordCells: Int = 0
        private set

    /** Se escribió una sugerencia. */
    var onAccepted: () -> Unit = {}

    /** Lo que quedó por hacer tras escribirla, si lo pide quien la ofreció. */
    var onCall: (CoreExtensionCall) -> Unit = {}

    private var docId: Long = -1L
    private var lastRequest = 0
    @Volatile private var lastDetailsRequest = 0

    /** Cuántas veces se ha rehecho la lista porque cambió la palabra. */
    @Volatile private var timesAsked = 0

    /** Se pidió con `Ctrl+Espacio`: entonces también se dice que no hay ninguna. */
    private var isInvoked = false

    /** Se eligió otra a mano: la que llegue después no debe quitarla. */
    private var hasMoved = false

    /** Con la lista vacía, si se dice que se está buscando o que no hay ninguna. */
    var saysWhyEmpty: Boolean by mutableStateOf(false)
        private set

    val isOpen: Boolean get() = items != null

    /** Si [action] es para la lista: moverse por ella o aceptar con `Intro`. */
    fun takes(action: CoreEditorAction): Boolean {
        val count = items?.size ?: return false
        if (count == 0) return false
        when {
            action is CoreEditorAction.MoveCursor && !action.extend && !action.byWord -> when (action.dir) {
                CoreMoveDir.UP -> select(if (selected == 0) count - 1 else selected - 1)
                CoreMoveDir.DOWN -> select(if (selected == count - 1) 0 else selected + 1)
                CoreMoveDir.PAGE_UP -> select((selected - pageSize).coerceAtLeast(0))
                CoreMoveDir.PAGE_DOWN -> select((selected + pageSize).coerceAtMost(count - 1))
                else -> return false
            }
            action is CoreEditorAction.TypeText && action.text == "\n" -> return accept(selected, byEnter = true)
            else -> return false
        }
        return true
    }

    /** Lo que cambia en la lista tras aplicar [action] al documento. */
    fun afterAction(id: Long, action: CoreEditorAction) {
        when (action) {
            is CoreEditorAction.TypeText -> ask(id, if (action.text.isEmpty()) CoreSuggestTrigger.Moved else CoreSuggestTrigger.Typed(action.text))
            is CoreEditorAction.SetComposing -> ask(id, if (action.text.isEmpty()) CoreSuggestTrigger.Moved else CoreSuggestTrigger.Typed(action.text))
            is CoreEditorAction.Backspace, is CoreEditorAction.DeleteForward, is CoreEditorAction.DeleteWord -> if (isOpen) ask(id, CoreSuggestTrigger.Moved)
            is CoreEditorAction.MoveCursor -> {
                val staysInLine = action.dir == CoreMoveDir.LEFT || action.dir == CoreMoveDir.RIGHT
                if (isOpen && staysInLine && !action.extend) ask(id, CoreSuggestTrigger.Moved) else close()
            }
            CoreEditorAction.FinishComposing -> Unit
            is CoreEditorAction.Indent, is CoreEditorAction.Outdent -> ask(id, CoreSuggestTrigger.SnippetStop)
            else -> close()
        }
    }

    /** `Ctrl+Espacio`: la abre y, si ya lo está, enseña o esconde los detalles. */
    fun invoke(id: Long) {
        if (items.isNullOrEmpty()) ask(id, CoreSuggestTrigger.Invoked) else toggleDetails()
    }

    fun toggleDetails() {
        showsDetails = !showsDetails
        refreshDetails()
    }

    fun select(index: Int) {
        selected = index
        hasMoved = true
        refreshDetails()
    }

    /** Escribe esa sugerencia. `false` si `Intro` no debe aceptarla. */
    fun accept(index: Int, byEnter: Boolean = false): Boolean {
        val id = docId
        val outcome = core.acceptSuggestion(id, index, byEnter, System.nanoTime() / 1_000_000)
        forget()
        if (outcome == CoreSuggestionOutcome.REJECTED) return false
        ask(id, CoreSuggestTrigger.SnippetStop)
        onAccepted()
        if (outcome == CoreSuggestionOutcome.NEEDS_SERVER) {
            worker.execute {
                val hasChanged = core.finishSuggestion(id)
                ui.execute {
                    if (hasChanged) onAccepted()
                    core.takeSuggestionCall(id)?.let(onCall)
                }
            }
        } else {
            core.takeSuggestionCall(id)?.let(onCall)
        }
        return true
    }

    /** `false` si no estaba abierta. */
    fun close(): Boolean {
        if (!isOpen && !isAsking) return false
        core.closeSuggestions(docId)
        forget()
        return true
    }

    /** Sigue a la palabra al dibujar; si deja de verse, se cierra. */
    fun follow(at: SuggestAnchor, editorHeight: Int) {
        if (at.top + at.lineHeight <= 0f || at.top >= editorHeight) close() else anchor = at
    }

    private fun forget() {
        lastDetailsRequest++
        items = null
        details = null
        anchor = null
        isAsking = false
        isInvoked = false
        hasMoved = false
        saysWhyEmpty = false
        selected = 0
    }

    private fun ask(id: Long, trigger: CoreSuggestTrigger) {
        if (id != docId) close()
        docId = id
        if (trigger != CoreSuggestTrigger.Moved) hasMoved = false
        isInvoked = trigger == CoreSuggestTrigger.Invoked
        timesAsked++
        show(core.suggest(id, trigger))
    }

    private fun show(found: CoreSuggestions?) {
        val needsServer = found?.needsServer == true
        if (found == null || (found.items.isEmpty() && !needsServer && !isAsking)) {
            val at = anchor.takeIf { isInvoked }
            val saysNone = isInvoked
            forget()
            if (saysNone) {
                items = emptyList()
                saysWhyEmpty = true
                anchor = at
            }
            return
        }
        val kept = if (hasMoved) items?.getOrNull(selected) else null
        wordCells = found.wordCells
        items = found.items
        saysWhyEmpty = isInvoked
        selected = found.items.indexOfFirst { it.label == kept?.label && it.icon == kept.icon }.takeIf { it >= 0 } ?: found.selected
        refreshDetails()
        if (needsServer && !isAsking) askServer()
    }

    private fun askServer() {
        val id = docId
        val request = ++lastRequest
        isAsking = true
        worker.execute {
            val before = timesAsked
            val found = core.suggestFromServer(id)
            ui.execute {
                // Mientras contestaba se pudo cerrar, o abrir otra y volver a preguntar.
                if (isAsking && request == lastRequest) {
                    isAsking = false
                    // Con otra letra escrita, esta lista ya es vieja, y aceptar una de sus filas escribiría otra.
                    if (found != null) show(if (before == timesAsked) found else core.suggest(id, CoreSuggestTrigger.Moved))
                }
            }
        }
    }

    private fun refreshDetails() {
        val request = ++lastDetailsRequest
        val item = items?.getOrNull(selected).takeIf { showsDetails }
        details = item?.let { core.suggestionDetails(docId, selected) }
        if (item?.needsServer != true) return
        val (id, index) = docId to selected
        worker.execute {
            // Al pasar deprisa por la lista solo se pregunta por la última.
            val found = if (request == lastDetailsRequest) core.resolveSuggestion(id, index) else null
            ui.execute { if (found != null && request == lastDetailsRequest) details = found }
        }
    }
}
