package dev.valcode.ide.bridge

import dev.valcode.ide.rust.ExtensionAnswer
import dev.valcode.ide.rust.ExtensionBoardDto
import dev.valcode.ide.rust.ExtensionCallDto
import dev.valcode.ide.rust.ExtensionErrand
import dev.valcode.ide.rust.ExtensionFocus
import dev.valcode.ide.rust.ExtensionHostState
import dev.valcode.ide.rust.ExtensionIconDto
import dev.valcode.ide.rust.ExtensionKeyAnswer
import dev.valcode.ide.rust.ExtensionMenuItemDto
import dev.valcode.ide.rust.ExtensionPickDto
import dev.valcode.ide.rust.ExtensionPickEvent
import dev.valcode.ide.rust.ExtensionPlaceDto

/** Una orden con lo que recibe, tal como hay que devolvérsela a su extensión: una lista en JSON. */
data class CoreExtensionCall(val command: String, val arguments: String = "[]")

/** Dónde está la persona al abrir un menú o pulsar unas teclas. */
enum class CoreExtensionFocus { EDITOR, EXPLORER, ELSEWHERE }

/** Sobre qué se abre un menú: un documento abierto, o un archivo o carpeta del explorador. */
data class CoreExtensionPlace(
    val focus: CoreExtensionFocus,
    val docId: Long? = null,
    val path: String? = null,
    val isFolder: Boolean = false,
    /** La página de una extensión que se ve, si no es un documento. */
    val webview: Long? = null,
    /** Una vista de una extensión, y su fila si es sobre una. */
    val view: String? = null,
    val item: String? = null,
)

sealed interface CoreExtensionIcon {
    /** Uno de los de VS Code. */
    data class Named(val name: String) : CoreExtensionIcon
    data class Files(val light: String, val dark: String) : CoreExtensionIcon

    /** Lo que hay en sus archivos, que no están en la app. */
    class Images(val light: ByteArray, val dark: ByteArray) : CoreExtensionIcon
}

/** Lo que pone una extensión en un menú, en la paleta o junto a las pestañas. */
data class CoreExtensionMenuItem(
    val call: CoreExtensionCall,
    val title: String,
    val icon: CoreExtensionIcon? = null,
    /** Los de un mismo grupo van juntos. */
    val group: String = "",
    /** El submenú del que cuelga, si cuelga de alguno. */
    val submenu: String? = null,
    val shortcut: String = "",
    val isEnabled: Boolean = true,
)

sealed interface CoreExtensionKeyAnswer {
    /** Esas teclas no son de ninguna. */
    data object Nothing : CoreExtensionKeyAnswer

    /** Falta la segunda parte. */
    data object Waits : CoreExtensionKeyAnswer
    data class Runs(val call: CoreExtensionCall) : CoreExtensionKeyAnswer
}

/** Algo de la barra de estado que ha puesto una extensión, con sus iconos escritos `$(check)`. */
data class CoreExtensionStatus(
    val id: Long,
    val text: String,
    val tooltip: String = "",
    val call: CoreExtensionCall? = null,
    val isRight: Boolean = false,
    /** El color del tema con que se pinta el fondo: `statusBarItem.errorBackground`. */
    val background: String = "",
)

/** Algo que está tardando. Si [isLoud], pide un aviso y no solo un sitio en la barra de estado. */
data class CoreExtensionTask(
    val id: Long,
    val title: String,
    val message: String = "",
    val percent: Double? = null,
    val canCancel: Boolean = false,
    val isLoud: Boolean = false,
)

data class CoreRunningExtension(
    val id: String,
    val isActive: Boolean,
    val tookMs: Int = 0,
    /** Por qué no arrancó. */
    val error: String = "",
    /** Lo que ha usado y ValCode no tiene todavía. */
    val missing: List<String> = emptyList(),
)

/** Cómo está todo lo de las extensiones en un momento. */
data class CoreExtensionBoard(
    val isRunning: Boolean = false,
    val status: List<CoreExtensionStatus> = emptyList(),
    val tasks: List<CoreExtensionTask> = emptyList(),
    val extensions: List<CoreRunningExtension> = emptyList(),
    /** Los canales de salida que tienen algo escrito. */
    val outputs: List<String> = emptyList(),
)

data class CoreExtensionPickItem(
    val label: String,
    val description: String = "",
    val detail: String = "",
    val isPicked: Boolean = false,
    /** No se elige: separa las de debajo, con su nombre. */
    val isSeparator: Boolean = false,
)

/** Una lista para elegir, o un texto para escribir. Si [isLive], la extensión la va cambiando mientras se ve. */
data class CoreExtensionPick(
    val id: Long,
    val isLive: Boolean,
    val isList: Boolean,
    val title: String = "",
    val placeholder: String = "",
    val prompt: String = "",
    val value: String = "",
    val isPassword: Boolean = false,
    val isBusy: Boolean = false,
    val picksMany: Boolean = false,
    val searchesDescription: Boolean = false,
    val searchesDetail: Boolean = false,
    /** Por qué no vale lo escrito. */
    val problem: String = "",
    val items: List<CoreExtensionPickItem> = emptyList(),
)

/** Lo que una extensión necesita de la interfaz. Las que llevan `id` esperan una [CoreExtensionAnswer]. */
sealed interface CoreExtensionErrand {
    data class DocumentsChanged(val docIds: List<Long>) : CoreExtensionErrand

    /** El texto es el mismo, pero hay algo nuevo pintado encima. */
    data object Repaint : CoreExtensionErrand
    data class DocumentSaved(val docId: Long) : CoreExtensionErrand
    data class SettingsChanged(val settings: CoreEditorSettings) : CoreExtensionErrand

    /** [severity]: 1 error, 2 aviso, 3 información. */
    data class Message(
        val id: Long,
        val severity: Int,
        val text: String,
        val detail: String = "",
        val isModal: Boolean = false,
        val options: List<String> = emptyList(),
    ) : CoreExtensionErrand

    data class Pick(val pick: CoreExtensionPick) : CoreExtensionErrand
    data class PickClosed(val id: Long) : CoreExtensionErrand

    /** Con [text] no es un archivo, sino algo que la extensión quiere enseñar. */
    data class OpenDocument(
        val id: Long,
        val path: String,
        val text: String?,
        val languageId: String,
        val line: Int?,
        val colUtf16: Int,
    ) : CoreExtensionErrand

    data class Reveal(val docId: Long, val line: Int) : CoreExtensionErrand

    /** Unos sitios del proyecto, para ir a uno. */
    data class ShowPlaces(val places: List<CoreReference>) : CoreExtensionErrand
    data class ReadClipboard(val id: Long) : CoreExtensionErrand
    data class WriteClipboard(val id: Long, val text: String) : CoreExtensionErrand
    data class OpenLink(val id: Long, val uri: String) : CoreExtensionErrand

    /** Un comando que no es de ninguna extensión. */
    data class Run(val id: Long, val call: CoreExtensionCall) : CoreExtensionErrand
    data class ShowOutput(val channel: String) : CoreExtensionErrand
    data class TerminalOpened(val id: Long, val name: String, val cwd: String?) : CoreExtensionErrand
    data class TerminalText(val id: Long, val text: String) : CoreExtensionErrand
    data class TerminalShown(val id: Long) : CoreExtensionErrand
    data class TerminalClosed(val id: Long) : CoreExtensionErrand
    /** Hay que traer a la pantalla una vista, o una fila suya. */
    data class RevealRow(val view: String, val handle: String?, val selects: Boolean, val takesFocus: Boolean) : CoreExtensionErrand
    data class Webview(val id: Long, val change: CoreWebviewChange) : CoreExtensionErrand
}

sealed interface CoreExtensionAnswer {
    /** Se cerró sin elegir nada. */
    data object Nothing : CoreExtensionAnswer
    data object Done : CoreExtensionAnswer
    data class Index(val index: Int) : CoreExtensionAnswer
    data class Picked(val indices: List<Int>) : CoreExtensionAnswer
    data class Text(val text: String) : CoreExtensionAnswer
    data class Refused(val reason: String) : CoreExtensionAnswer
}

/** Lo que pasa en una lista que la extensión maneja mientras se ve. */
sealed interface CoreExtensionPickEvent {
    data class Typed(val text: String) : CoreExtensionPickEvent
    data class Accepted(val indices: List<Int>) : CoreExtensionPickEvent
    data object Hidden : CoreExtensionPickEvent
}

sealed interface CoreExtensionHostState {
    data object Unneeded : CoreExtensionHostState
    data object Running : CoreExtensionHostState
    data object NeedsNode : CoreExtensionHostState
    data class Failed(val reason: String) : CoreExtensionHostState
}

/** Las extensiones que son un programa. Casi todo habla con Termux: fuera del hilo de la interfaz. */
interface CoreExtensionHost {
    fun trustExtension(storageDir: String, slug: String, isTrusted: Boolean): List<CoreInstalledExtension>

    /** Deja en marcha las extensiones en las que se confía y ninguna más. */
    fun extensionsStart(storageDir: String, project: String?): CoreExtensionHostState
    fun extensionsStop()

    /** Cuenta qué documentos se ven, con lo que se haya escrito o seleccionado. */
    fun extensionsWatch(shown: List<Long>, focused: Long?)

    /** Duerme hasta que las extensiones enseñen o pidan algo, y devuelve la revisión actual. */
    fun extensionsWait(seen: Long, timeoutMs: Int): Long
    fun extensionsTake(): List<CoreExtensionErrand>
    fun extensionsBoard(): CoreExtensionBoard
    fun extensionOutput(channel: String): String

    /** Espera a que termine, y puede preguntar algo por el camino. */
    fun extensionRun(call: CoreExtensionCall)
    fun extensionAnswer(id: Long, answer: CoreExtensionAnswer)
    fun extensionPickEvent(id: Long, event: CoreExtensionPickEvent)
    fun extensionCancel(taskId: Long)
    fun extensionTerminalClosed(id: Long)

    /** Lo que ponen en un menú de VS Code: `editor/context`, `explorer/context`, `commandPalette`… */
    fun extensionMenu(menu: String, place: CoreExtensionPlace): List<CoreExtensionMenuItem>

    /** Los atajos de las que están en marcha: `ctrl+shift+a`, `ctrl+k v`. Por otras teclas no hace falta preguntar. */
    fun extensionKeys(): List<String>
    fun extensionKey(keys: String, place: CoreExtensionPlace): CoreExtensionKeyAnswer

    /** Los sitios de la barra lateral donde tienen vistas, estén o no en marcha. */
    fun extensionViews(): List<CoreViewContainer>

    /** Las filas de una vista, o null si siguen siendo las de la revisión [known]. */
    fun extensionTree(view: String, known: Long?): CoreViewTree?

    /** Lo que enseña una vista sin nada dentro. */
    fun extensionWelcome(view: String): List<CoreWelcomeLine>
    fun extensionViewEvent(view: String, event: CoreViewEvent)

    /** Lo que hay en el archivo de un icono, que solo está en Termux. */
    fun extensionImage(path: String): ByteArray?

    /** Cómo se abre la página web de una pestaña; null si su extensión ya no está. */
    fun webviewFrame(id: Long): CoreWebviewFrame?

    /**
     * Lo que hay en [url]: su página, o un archivo que se le deja leer. [key] es la contraseña con la que
     * la página habla con ValCode. Puede leer de Termux.
     */
    fun webviewAnswer(id: Long, url: String, key: String): CoreWebviewAnswer?

    /** Lo que hay que ejecutar en una página ya abierta para que siga al tema. */
    fun webviewLookScript(): String

    /** La orden de un enlace `command:`, si a esa página se le permite. */
    fun webviewCommand(id: Long, uri: String): CoreExtensionCall?
    fun webviewEvent(id: Long, event: CoreWebviewEvent)
}

internal fun CoreExtensionPlace.toDto() = ExtensionPlaceDto(
    focus = when (focus) {
        CoreExtensionFocus.EDITOR -> ExtensionFocus.EDITOR
        CoreExtensionFocus.EXPLORER -> ExtensionFocus.EXPLORER
        CoreExtensionFocus.ELSEWHERE -> ExtensionFocus.ELSEWHERE
    },
    docId = docId?.toULong(),
    path = path,
    isFolder = isFolder,
    webview = webview?.toULong(),
    view = view,
    item = item,
)

internal fun ExtensionIconDto.toCore(): CoreExtensionIcon = when (this) {
    is ExtensionIconDto.Named -> CoreExtensionIcon.Named(name)
    is ExtensionIconDto.Files -> CoreExtensionIcon.Files(light, dark)
}

internal fun ExtensionMenuItemDto.toCore() = CoreExtensionMenuItem(
    call = call.toCore(),
    title = title,
    icon = icon?.toCore(),
    group = group,
    submenu = submenu,
    shortcut = shortcut,
    isEnabled = isEnabled,
)

internal fun ExtensionKeyAnswer.toCore(): CoreExtensionKeyAnswer = when (this) {
    ExtensionKeyAnswer.Nothing -> CoreExtensionKeyAnswer.Nothing
    ExtensionKeyAnswer.Waits -> CoreExtensionKeyAnswer.Waits
    is ExtensionKeyAnswer.Runs -> CoreExtensionKeyAnswer.Runs(call.toCore())
}

internal fun ExtensionHostState.toCore(): CoreExtensionHostState = when (this) {
    ExtensionHostState.Unneeded -> CoreExtensionHostState.Unneeded
    ExtensionHostState.Running -> CoreExtensionHostState.Running
    ExtensionHostState.NeedsNode -> CoreExtensionHostState.NeedsNode
    is ExtensionHostState.Failed -> CoreExtensionHostState.Failed(reason)
}

internal fun ExtensionCallDto.toCore() = CoreExtensionCall(command, arguments)

internal fun CoreExtensionCall.toDto() = ExtensionCallDto(command, arguments)

internal fun ExtensionBoardDto.toCore() = CoreExtensionBoard(
    isRunning = isRunning,
    status = status.map { CoreExtensionStatus(it.id.toLong(), it.text, it.tooltip, it.command?.toCore(), it.isRight, it.background) },
    tasks = tasks.map { CoreExtensionTask(it.id.toLong(), it.title, it.message, it.percent, it.canCancel, it.isLoud) },
    extensions = extensions.map { CoreRunningExtension(it.id, it.isActive, it.tookMs.toInt(), it.error, it.missing) },
    outputs = outputs,
)

private fun ExtensionPickDto.toCore() = CoreExtensionPick(
    id = id.toLong(),
    isLive = isLive,
    isList = isList,
    title = title,
    placeholder = placeholder,
    prompt = prompt,
    value = value,
    isPassword = isPassword,
    isBusy = isBusy,
    picksMany = picksMany,
    searchesDescription = searchesDescription,
    searchesDetail = searchesDetail,
    problem = problem,
    items = items.map { CoreExtensionPickItem(it.label, it.description, it.detail, it.isPicked, it.isSeparator) },
)

internal fun ExtensionErrand.toCore(): CoreExtensionErrand = when (this) {
    is ExtensionErrand.DocumentsChanged -> CoreExtensionErrand.DocumentsChanged(docIds.map { it.toLong() })
    is ExtensionErrand.Repaint -> CoreExtensionErrand.Repaint
    is ExtensionErrand.DocumentSaved -> CoreExtensionErrand.DocumentSaved(docId.toLong())
    is ExtensionErrand.SettingsChanged -> CoreExtensionErrand.SettingsChanged(settings.toCore())
    is ExtensionErrand.Message -> CoreExtensionErrand.Message(id.toLong(), severity.toInt(), text, detail, isModal, options)
    is ExtensionErrand.Pick -> CoreExtensionErrand.Pick(pick.toCore())
    is ExtensionErrand.PickClosed -> CoreExtensionErrand.PickClosed(id.toLong())
    is ExtensionErrand.OpenDocument -> CoreExtensionErrand.OpenDocument(id.toLong(), path, text, languageId, line?.toInt(), colUtf16.toInt())
    is ExtensionErrand.Reveal -> CoreExtensionErrand.Reveal(docId.toLong(), line.toInt())
    is ExtensionErrand.ShowPlaces -> CoreExtensionErrand.ShowPlaces(places.map { it.toCore() })
    is ExtensionErrand.ReadClipboard -> CoreExtensionErrand.ReadClipboard(id.toLong())
    is ExtensionErrand.WriteClipboard -> CoreExtensionErrand.WriteClipboard(id.toLong(), text)
    is ExtensionErrand.OpenLink -> CoreExtensionErrand.OpenLink(id.toLong(), uri)
    is ExtensionErrand.Run -> CoreExtensionErrand.Run(id.toLong(), call.toCore())
    is ExtensionErrand.ShowOutput -> CoreExtensionErrand.ShowOutput(channel)
    is ExtensionErrand.TerminalOpened -> CoreExtensionErrand.TerminalOpened(id.toLong(), name, cwd)
    is ExtensionErrand.TerminalText -> CoreExtensionErrand.TerminalText(id.toLong(), text)
    is ExtensionErrand.TerminalShown -> CoreExtensionErrand.TerminalShown(id.toLong())
    is ExtensionErrand.TerminalClosed -> CoreExtensionErrand.TerminalClosed(id.toLong())
    is ExtensionErrand.RevealRow -> CoreExtensionErrand.RevealRow(view, handle, selects, takesFocus)
    is ExtensionErrand.Webview -> CoreExtensionErrand.Webview(id.toLong(), change.toCore())
}

internal fun CoreExtensionAnswer.toDto(): ExtensionAnswer = when (this) {
    CoreExtensionAnswer.Nothing -> ExtensionAnswer.Nothing
    CoreExtensionAnswer.Done -> ExtensionAnswer.Done
    is CoreExtensionAnswer.Index -> ExtensionAnswer.Index(index.toUInt())
    is CoreExtensionAnswer.Picked -> ExtensionAnswer.Picked(indices.map { it.toUInt() })
    is CoreExtensionAnswer.Text -> ExtensionAnswer.Text(text)
    is CoreExtensionAnswer.Refused -> ExtensionAnswer.Refused(reason)
}

internal fun CoreExtensionPickEvent.toDto(): ExtensionPickEvent = when (this) {
    is CoreExtensionPickEvent.Typed -> ExtensionPickEvent.Typed(text)
    is CoreExtensionPickEvent.Accepted -> ExtensionPickEvent.Accepted(indices.map { it.toUInt() })
    CoreExtensionPickEvent.Hidden -> ExtensionPickEvent.Hidden
}
