package dev.valcode.ide.bridge

import dev.valcode.ide.rust.WebviewAnswerDto
import dev.valcode.ide.rust.WebviewChange
import dev.valcode.ide.rust.WebviewEvent
import dev.valcode.ide.rust.WebviewFrameDto
import dev.valcode.ide.rust.WebviewIconDto

/** Lo que cambia en una pestaña que una extensión dibuja con una página web. */
sealed interface CoreWebviewChange {
    /** [column] es la de VS Code: 1, 2…, -1 la que tiene el foco y -2 al lado. */
    data class Opened(val title: String, val column: Int, val takesFocus: Boolean) : CoreWebviewChange

    /** Hay otra página que cargar. */
    data object Drawn : CoreWebviewChange
    data class Titled(val title: String) : CoreWebviewChange
    data class Marked(val icon: CoreExtensionIcon?) : CoreWebviewChange
    data class Message(val json: String) : CoreWebviewChange

    /** Con la columna 0 se queda donde está. */
    data class Revealed(val column: Int, val takesFocus: Boolean) : CoreWebviewChange
    data object Closed : CoreWebviewChange
}

/** Lo que pasa en una de ellas. */
sealed interface CoreWebviewEvent {
    data class Message(val json: String) : CoreWebviewEvent

    /** Lo que quiere recordar. */
    data class State(val json: String) : CoreWebviewEvent
    data class Shown(val isVisible: Boolean, val isActive: Boolean, val column: Int) : CoreWebviewEvent
    data object Closed : CoreWebviewEvent
}

/** Cómo hay que abrirla. Si [keepsContext], sigue viva mientras no se ve. */
data class CoreWebviewFrame(val url: String, val hasScripts: Boolean, val keepsContext: Boolean)

class CoreWebviewAnswer(val mime: String, val bytes: ByteArray)

internal fun WebviewChange.toCore(): CoreWebviewChange = when (this) {
    is WebviewChange.Opened -> CoreWebviewChange.Opened(title, column, takesFocus)
    WebviewChange.Drawn -> CoreWebviewChange.Drawn
    is WebviewChange.Titled -> CoreWebviewChange.Titled(title)
    is WebviewChange.Marked -> CoreWebviewChange.Marked(
        when (val icon = icon) {
            is WebviewIconDto.Named -> CoreExtensionIcon.Named(icon.name)
            is WebviewIconDto.Images -> CoreExtensionIcon.Images(icon.light, icon.dark)
            null -> null
        },
    )
    is WebviewChange.Message -> CoreWebviewChange.Message(json)
    is WebviewChange.Revealed -> CoreWebviewChange.Revealed(column, takesFocus)
    WebviewChange.Closed -> CoreWebviewChange.Closed
}

internal fun CoreWebviewEvent.toDto(): WebviewEvent = when (this) {
    is CoreWebviewEvent.Message -> WebviewEvent.Message(json)
    is CoreWebviewEvent.State -> WebviewEvent.State(json)
    is CoreWebviewEvent.Shown -> WebviewEvent.Shown(isVisible, isActive, column.toUInt())
    CoreWebviewEvent.Closed -> WebviewEvent.Closed
}

internal fun WebviewFrameDto.toCore() = CoreWebviewFrame(url, hasScripts, keepsContext)

internal fun WebviewAnswerDto.toCore() = CoreWebviewAnswer(mime, bytes)
