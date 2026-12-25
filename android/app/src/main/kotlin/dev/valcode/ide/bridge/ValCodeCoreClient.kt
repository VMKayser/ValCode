package dev.valcode.ide.bridge

import dev.valcode.ide.l10n.t
import dev.valcode.ide.rust.AgentStatusDto
import dev.valcode.ide.rust.BufferProbeResult
import dev.valcode.ide.rust.CellRect
import dev.valcode.ide.rust.ColorDto
import dev.valcode.ide.rust.CompareSourceDto
import dev.valcode.ide.rust.ComparedRowDto
import dev.valcode.ide.rust.ComparedTextDto
import dev.valcode.ide.rust.ComparisonDto
import dev.valcode.ide.rust.ConflictSideDto
import dev.valcode.ide.rust.CursorVisual
import dev.valcode.ide.rust.DapBreakpointDto
import dev.valcode.ide.rust.DapConsoleLineDto
import dev.valcode.ide.rust.DapControlAction
import dev.valcode.ide.rust.DapSnapshotDto
import dev.valcode.ide.rust.DapStackFrameDto
import dev.valcode.ide.rust.DapVariableDto
import dev.valcode.ide.rust.DecorationDto
import dev.valcode.ide.rust.DiagnosticSpanDto
import dev.valcode.ide.rust.DirEntry
import dev.valcode.ide.rust.DocumentMeta
import dev.valcode.ide.rust.EditorAction
import dev.valcode.ide.rust.EditorSettingsDto
import dev.valcode.ide.rust.EngineInfo
import dev.valcode.ide.rust.FileIconDto
import dev.valcode.ide.rust.FindMove
import dev.valcode.ide.rust.FindQueryDto
import dev.valcode.ide.rust.FindStatusDto
import dev.valcode.ide.rust.GitActionDto
import dev.valcode.ide.rust.GitAvailabilityDto
import dev.valcode.ide.rust.GitFileChangeDto
import dev.valcode.ide.rust.GitOutcomeKindDto
import dev.valcode.ide.rust.GitStatusDto
import dev.valcode.ide.rust.InstalledExtensionDto
import dev.valcode.ide.rust.LanguageSummary
import dev.valcode.ide.rust.LensActionDto
import dev.valcode.ide.rust.LensOutcomeDto
import dev.valcode.ide.rust.LensRowDto
import dev.valcode.ide.rust.LspDiagnosticDto
import dev.valcode.ide.rust.LspHoverDto
import dev.valcode.ide.rust.LspLocationDto
import dev.valcode.ide.rust.LspServerStatusDto
import dev.valcode.ide.rust.MarkdownAlignDto
import dev.valcode.ide.rust.MarkdownBlockDto
import dev.valcode.ide.rust.MarkdownKindDto
import dev.valcode.ide.rust.MarkdownSpanDto
import dev.valcode.ide.rust.MoveDir
import dev.valcode.ide.rust.OutlineItemDto
import dev.valcode.ide.rust.OverviewDto
import dev.valcode.ide.rust.OverviewQuery
import dev.valcode.ide.rust.PtySessionDto
import dev.valcode.ide.rust.QuickOpenMatch
import dev.valcode.ide.rust.ReferenceDto
import dev.valcode.ide.rust.RefreshOutcome
import dev.valcode.ide.rust.RenderedLine
import dev.valcode.ide.rust.SelectionEnd
import dev.valcode.ide.rust.SettingKindDto
import dev.valcode.ide.rust.SettingValueDto
import dev.valcode.ide.rust.SliderColors
import dev.valcode.ide.rust.StickyLineDto
import dev.valcode.ide.rust.StyledSpan
import dev.valcode.ide.rust.SuggestTrigger
import dev.valcode.ide.rust.SuggestionDetailsDto
import dev.valcode.ide.rust.SuggestionOutcome
import dev.valcode.ide.rust.SuggestionsDto
import dev.valcode.ide.rust.TerminalFrameDto
import dev.valcode.ide.rust.TerminalLineDto
import dev.valcode.ide.rust.TermuxToolCheckDto
import dev.valcode.ide.rust.TextAroundCursor
import dev.valcode.ide.rust.TextPosition
import dev.valcode.ide.rust.ThemeTokens
import dev.valcode.ide.rust.ValCodeEngine
import dev.valcode.ide.rust.ViewportFrame
import dev.valcode.ide.rust.ViewportQuery
import dev.valcode.ide.rust.WasmExecResultDto
import dev.valcode.ide.rust.WasmPluginCommandDto
import dev.valcode.ide.rust.WasmPluginDto
import dev.valcode.ide.rust.WorkspaceChangeDto
import dev.valcode.ide.rust.WorkspaceSearchFileDto
import dev.valcode.ide.rust.WorkspaceSearchHitDto
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CoreEngineInfo(
    val coreVersion: String,
    val targetArch: String,
    val builtinLanguagesCount: Int,
    val treeSitterCount: Int,
    val textmateCount: Int,
)

data class CoreLanguage(
    val id: String,
    val name: String,
    val tier: String,
    val primaryExtension: String,
    val lspCommand: String?,
    val termuxInstall: String? = null,
    val dapCommand: String? = null,
    val dapInstall: String? = null,
)

data class CoreBufferProbe(
    val lineCount: Int,
    val utf8Bytes: Int,
    val utf16Units: Int,
    val firstLineVisualCols: Int,
    val firstLineGraphemes: Int,
    val lineEnding: String,
)

/** Lo necesario para volver a enlazar una copia de seguridad con su archivo de origen. */
data class CoreDocumentBackup(
    val textRevision: Long,
    val isRemote: Boolean,
    val diskMtimeNs: Long?,
)

enum class CoreRefreshOutcome { UNCHANGED, RELOADED, CONFLICT }

data class CoreDocumentRefresh(val meta: CoreDocumentMeta, val outcome: CoreRefreshOutcome)

data class CoreDocumentMeta(
    val docId: Long,
    val title: String,
    val path: String?,
    val languageId: String,
    val isDirty: Boolean,
    val totalLines: Int,
    val lineEnding: String,
    val tabSize: Int = 4,
    val insertSpaces: Boolean = true,
    val wordWrap: Boolean = false,
    val minimap: Boolean = true,
    val stickyScroll: Boolean = true,
    /** Se puede ver con su formato, como un Markdown. */
    val hasPreview: Boolean = false,
)

data class CoreViewportQuery(
    val docId: Long,
    val firstRow: Int,
    val visibleRows: Int,
    val firstVisualCol: Int,
    val maxVisualCols: Int,
    /** Celdas por fila con el ajuste de línea; 0 = desactivado, una fila por línea. */
    val wrapCols: Int = 0,
    /** Lo que se está buscando, para resaltarlo; null con la búsqueda cerrada. */
    val find: CoreFindQuery? = null,
    /** Las marcas de la barra de desplazamiento y el minimapa. */
    val overview: CoreOverviewQuery? = null,
)

data class CoreOverviewQuery(
    /** El alto de la vista, que es el de la barra. */
    val heightPx: Int,
    val lineHeightPx: Float,
    val minMarkPx: Int,
    /** Las marcas que ya se tienen: si son las mismas, no llegan otra vez. */
    val knownMarks: Long,
    /** El alto de una fila del minimapa; 0 si no se enseña. */
    val minimapRowPx: Float,
)

data class CoreFindQuery(
    val text: String = "",
    val caseSensitive: Boolean = false,
    val wholeWord: Boolean = false,
    val regex: Boolean = false,
)

/** A qué coincidencia ir: la más cercana (al escribir), la siguiente o la anterior. */
enum class CoreFindMove { NEAREST, NEXT, PREVIOUS }

data class CoreFindStatus(
    /** Qué coincidencia está seleccionada, desde 1; 0 = ninguna. */
    val current: Int = 0,
    val total: Int = 0,
    /** La expresión regular no se entiende. */
    val invalid: Boolean = false,
)

data class CoreStyledSpan(
    val startColUtf16: Int,
    val endColUtf16: Int,
    val fgArgb: Int,
    val bgArgb: Int,
    val styleFlags: Int,
)

/** Una fila de la pantalla: una línea entera o, con el ajuste de línea, uno de sus tramos. */
data class CoreRenderedLine(
    val row: Int,
    val lineNumber: Int,
    /** La línea empezó en una fila anterior. */
    val isContinuation: Boolean,
    val text: String,
    /** Columna de la línea donde empieza [text]. */
    val startColUtf16: Int,
    /** Celda donde empieza [text]. */
    val textCell: Int,
    /** Celda donde caería la columna 0 de la línea: desde ahí se cuentan los tabuladores. */
    val originCell: Int,
    val hasComplexScripts: Boolean,
    val spans: List<CoreStyledSpan>,
    val gitMarker: Int,
    /** 0 = nada que plegar, 1 = se puede plegar, 2 = plegada. */
    val foldState: Int,
    /** Celda donde va el «⋯» de las líneas plegadas que siguen a esta fila. */
    val foldMarkerCell: Int?,
    val hasBreakpoint: Boolean,
    val indentGuidesCols: List<Int>,
)

data class CoreCursorVisual(
    val row: Int,
    val cell: Int,
)

/** Tramo de una fila de la pantalla, en celdas (tabuladores y caracteres anchos ya contados). */
data class CoreCellRect(
    val row: Int,
    val startCell: Int,
    val endCell: Int,
)

/** Un extremo de la selección: dónde está en el texto y dónde se ve. */
data class CoreSelectionEnd(
    val line: Int,
    val colUtf16: Int,
    val row: Int,
    val cell: Int,
)

data class CoreSelectionEnds(
    val start: CoreSelectionEnd,
    val end: CoreSelectionEnd,
)

data class CoreTextPosition(
    val line: Int,
    val visualCol: Int,
    val colUtf16: Int,
)

/** Una marca de la barra de desplazamiento, en píxeles desde arriba. */
data class CoreOverviewMark(
    /** 1 izquierda, 2 centro y 4 derecha, o la suma de varios. */
    val lanes: Int,
    val top: Int,
    val bottom: Int,
    val argb: Int,
)

/** Lo que resume el documento en el borde del editor. */
class CoreOverview(
    val marksId: Long,
    /** `null` si son las que ya se tenían. Las últimas van encima. */
    val marks: List<CoreOverviewMark>?,
    /** La fila del documento que hay arriba del todo en el minimapa. */
    val minimapFirstRow: Int,
    val minimap: CoreMinimap,
    /** Tiene colores de antes del último cambio: conviene pedirlo otra vez al dejar de escribir. */
    val isMinimapStale: Boolean = false,
)

/**
 * Las filas del minimapa, sin copiarlas: van en un solo bloque de bytes, que se recorre en orden. Tras
 * cada [nextRow] hay que leer sus [runs] tramos con [nextRun].
 */
class CoreMinimap(bytes: ByteArray) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    var runs = 0
        private set

    /** 0 nada, 1 añadida, 2 cambiada y 3 borrada. */
    var gitMarker = 0
        private set

    /** Columnas seguidas con texto del mismo color. */
    var column = 0
        private set
    var length = 0
        private set
    var argb = 0
        private set

    fun rewind() {
        buffer.rewind()
    }

    fun nextRow(): Boolean {
        if (!buffer.hasRemaining()) return false
        runs = buffer.get().toInt()
        gitMarker = buffer.get().toInt()
        buffer.getShort()
        return true
    }

    fun nextRun() {
        column = buffer.get().toInt()
        length = buffer.get().toInt()
        buffer.getShort()
        argb = buffer.getInt()
    }
}

data class CoreDiagnosticSpan(
    val rect: CoreCellRect,
    val severity: Int,
)

data class CoreStickyLine(
    val lineNumber: Int,
    val text: String,
    val spans: List<CoreStyledSpan> = emptyList(),
)

/** Lo que pinta una extensión en una fila. [borderSides]: 1 arriba, 2 derecha, 4 abajo, 8 izquierda. */
data class CoreDecoration(
    val rect: CoreCellRect,
    /** De lado a lado del editor, y no solo bajo el texto. */
    val isWholeLine: Boolean,
    val backgroundArgb: Int,
    val borderArgb: Int,
    val borderSides: Int,
)

/** Un dibujo junto al número de una línea. */
data class CoreGutterIcon(
    val row: Int,
    /** Un archivo que solo está en Termux. */
    val path: String,
    /** Cuánto ocupa del alto de la línea, de 0 a 1. */
    val scale: Float,
)

/** Un texto que se enseña detrás de una línea sin ser parte de ella. */
/** Un color escrito en el documento. */
data class CoreColor(val line: Int, val colUtf16: Int, val text: String, val argb: Int)

/** Dónde se ve la muestra de un color. */
data class CoreColorSample(val color: CoreColor, val row: Int, val cell: Int)

/** Una forma de escribir un color. */
data class CoreColorForm(val label: String, val text: String)

/** @param current la que más se parece a lo que hay escrito. */
data class CoreColorForms(val forms: List<CoreColorForm>, val current: Int)

data class CoreLineNote(
    val row: Int,
    val cell: Int,
    val text: String,
    val fgArgb: Int,
    val backgroundArgb: Int,
    val styleFlags: Int,
)

enum class CoreConflictSide {
    /** Lo de la rama en la que se está. */
    CURRENT,
    /** Lo que se trae. */
    INCOMING,
    BOTH,
}

/** Una fila encima de una línea con lo que se puede hacer ahí, como el CodeLens de VS Code. */
data class CoreLensRow(
    val row: Int,
    /** La línea a la que se refiere, que es la de debajo. */
    val line: Int,
    /** Dónde empieza lo escrito. */
    val cell: Int,
    val fgArgb: Int,
    val items: List<CoreLensItem>,
)

data class CoreLensItem(val title: String, val shortTitle: String, val action: CoreLensAction)

sealed interface CoreLensAction {
    data class ResolveConflict(val side: CoreConflictSide) : CoreLensAction
    data object CompareConflicts : CoreLensAction

    /** Lo que ofrezca un CodeLens, con [ValCodeCoreClient.runCodeLens]. */
    data class Run(val lens: Long) : CoreLensAction

    /** Solo cuenta algo. */
    data object Nothing : CoreLensAction
}

/** Lo que hay que hacer al pulsar un CodeLens. */
sealed interface CoreLensOutcome {
    data class References(val places: List<CoreReference>) : CoreLensOutcome
    data class Terminal(val command: String, val folder: String) : CoreLensOutcome
    data class Extension(val call: CoreExtensionCall) : CoreLensOutcome

    /** Ya está hecho, y cambió esto. */
    data class Changed(val change: CoreWorkspaceChange) : CoreLensOutcome
}

/** Un elemento del esquema. Van en el orden del texto, con cada uno detrás del que lo contiene. */
data class CoreOutlineItem(
    val name: String,
    /** Detrás del nombre, más apagado: los parámetros o el tipo, por ejemplo. */
    val detail: String = "",
    /** Un icono de VS Code, como `symbol-method`. */
    val icon: String,
    val depth: Int,
    val startLine: Int,
    val endLine: Int,
    /** Dónde está el nombre. */
    val line: Int,
    val colUtf16: Int,
    val isDeprecated: Boolean = false,
)

data class CoreOutline(
    val items: List<CoreOutlineItem>,
    /** Falta preguntar al servidor de lenguaje. */
    val needsServer: Boolean = false,
)

data class CoreViewportFrame(
    val docVersion: Long,
    val totalLines: Int,
    val totalRows: Int,
    val maxLineCols: Int,
    val primaryLine: Int,
    val primaryVisualCol: Int,
    val primaryRow: Int,
    val primaryCell: Int,
    val breadcrumbSymbol: String?,
    val lines: List<CoreRenderedLine>,
    val cursors: List<CoreCursorVisual>,
    val selections: List<CoreCellRect>,
    /** Extremos de la selección principal, estén o no a la vista. */
    val primarySelection: CoreSelectionEnds? = null,
    /** Lo que se busca, y las demás apariciones de lo elegido y del nombre bajo el cursor. */
    val highlights: List<CoreDecoration> = emptyList(),
    val findStatus: CoreFindStatus = CoreFindStatus(),
    val overview: CoreOverview? = null,
    /** Quedan líneas de arriba sin analizar: otro fotograma traerá sus colores. */
    val isHighlightPending: Boolean = false,
    val diagnostics: List<CoreDiagnosticSpan> = emptyList(),
    val debugActiveLine: Int? = null,
    val matchingBrackets: List<CoreCellRect> = emptyList(),
    /** Los huecos del snippet que se está rellenando. */
    val snippetStops: List<CoreCellRect> = emptyList(),
    val stickyLines: List<CoreStickyLine> = emptyList(),
    val decorations: List<CoreDecoration> = emptyList(),
    val lineNotes: List<CoreLineNote> = emptyList(),
    val gutterIcons: List<CoreGutterIcon> = emptyList(),
    /** El documento tiene iconos en el margen, estén o no a la vista: hay que dejarles sitio. */
    val hasGutterIcons: Boolean = false,
    /** Filas sin texto del archivo, con lo que se puede hacer en la línea de debajo. */
    val lenses: List<CoreLensRow> = emptyList(),
    /** Hay CodeLens por pedir, con [ValCodeCoreClient.fetchCodeLenses], cuando el texto descanse. */
    val needsCodeLenses: Boolean = false,
    /** Faltan las apariciones del nombre bajo el cursor. */
    val needsOccurrences: Boolean = false,
    /** Faltan pistas dentro de lo que se ve, como los tipos o los nombres de los parámetros. */
    val needsInlayHints: Boolean = false,
    /** Hay que buscar otra vez los colores escritos en el código. */
    val needsColors: Boolean = false,
    /** Lo mismo, con los colores de los nombres. */
    val needsSemanticTokens: Boolean = false,
)

data class CoreLspDiagnostic(
    val path: String,
    val line: Int,
    val startColUtf16: Int,
    val endLine: Int,
    val endColUtf16: Int,
    val severity: Int,
    val message: String,
    val source: String?,
)

/** Por qué se piden sugerencias. */
sealed interface CoreSuggestTrigger {
    data class Typed(val text: String) : CoreSuggestTrigger
    data object Invoked : CoreSuggestTrigger

    /** Se borró o se movió el cursor: solo siguen las que ya había. */
    data object Moved : CoreSuggestTrigger

    /** Se llegó a un hueco de un snippet, que puede tener opciones fijas. */
    data object SnippetStop : CoreSuggestTrigger
}

data class CoreSuggestions(
    val items: List<CoreSuggestion>,
    val selected: Int = 0,
    /** Celdas entre el principio de la palabra y el cursor. */
    val wordCells: Int = 0,
    /** Falta preguntar al servidor de lenguaje. */
    val needsServer: Boolean = false,
)

data class CoreSuggestion(
    val label: String,
    /** Un icono de VS Code, como `symbol-method`. */
    val icon: String,
    /** Va pegado al nombre: los parámetros, por ejemplo. */
    val signature: String = "",
    /** A la derecha, siempre. */
    val note: String = "",
    /** A la derecha, solo en la elegida. */
    val detail: String = "",
    /** Las letras de [label] que coinciden con lo escrito. */
    val matches: List<Int> = emptyList(),
    val isDeprecated: Boolean = false,
    val hasDetails: Boolean = false,
    /** El servidor puede contar más de ella. */
    val needsServer: Boolean = false,
)

/** Qué pasó al aceptar una sugerencia. */
enum class CoreSuggestionOutcome {
    /** No se escribió: con `Intro` depende de los ajustes. */
    REJECTED,
    WRITTEN,

    /** Escrita, pero falta preguntar si trae un `import`. */
    NEEDS_SERVER,
}

data class CoreSuggestionDetails(val detail: String, val documentation: List<CoreMarkdownBlock>)

data class CoreLspHover(
    val markdown: String,
)

/** Un sitio donde se usa un nombre. El nombre está en [preview] de [nameStart] a [nameEnd]. */
data class CoreReference(
    val path: String,
    val relativePath: String,
    val line: Int,
    val colUtf16: Int,
    val preview: String,
    val nameStart: Int,
    val nameEnd: Int,
)

/** Lo que cambió en varios archivos a la vez; [documents] son los que están abiertos. */
data class CoreWorkspaceChange(
    val files: Int,
    val changes: Int,
    val documents: List<Long>,
    /** Lo que falta por hacer, si lo ofreció una extensión. */
    val then: CoreExtensionCall? = null,
)

data class CoreCodeAction(
    val title: String,
    /** `quickfix`, `refactor.extract`, `source.organizeImports`… */
    val kind: String,
    val isPreferred: Boolean = false,
) {
    val isFix: Boolean get() = kind.startsWith("quickfix")
}

/** El parámetro que se escribe está en [label] de [activeStart] a [activeEnd]. */
data class CoreSignature(
    val label: String,
    val activeStart: Int,
    val activeEnd: Int,
    val parameterDocumentation: List<CoreMarkdownBlock> = emptyList(),
    val documentation: List<CoreMarkdownBlock> = emptyList(),
)

data class CoreSignatureHelp(val signatures: List<CoreSignature>, val active: Int)

data class CoreLspLocation(
    val path: String,
    val line: Int,
    val colUtf16: Int,
)

data class CoreLspServerStatus(
    val languageId: String,
    val command: String,
    val rootPath: String,
    val running: Boolean,
    val diagnosticCount: Int,
)

data class CoreWorkspaceSearchHit(
    val lineNumber: Int,
    val lineText: String,
)

data class CoreWorkspaceSearchFile(
    val path: String,
    val relativePath: String,
    val matches: List<CoreWorkspaceSearchHit>,
)

/** Dibujo de un icono de archivo. */
sealed interface CoreFileIcon {
    /** Imagen SVG o PNG de una extensión. */
    data class Image(val path: String) : CoreFileIcon

    /** Carácter de la fuente de Seti, que viaja con la app. */
    data class Seti(val glyph: String, val argb: Int) : CoreFileIcon
}

data class CoreGitFileChange(
    val relPath: String,
    val fullPath: String,
    /** La letra de `git status`; `??` si Git no lo conoce y `U` si está en conflicto. */
    val statusCode: String,
    /** Cómo se llamaba antes, si se renombró. */
    val originalPath: String? = null,
) {
    val isNew: Boolean get() = statusCode == "??"
    val isConflict: Boolean get() = statusCode == "U"
}

/** Una extensión instalada. [filesDir] es donde están su `package.json` y su README. */
data class CoreInstalledExtension(
    val slug: String,
    val id: String,
    val name: String,
    val publisher: String,
    val version: String,
    val description: String,
    val filesDir: String,
    val themes: List<String>,
    val grammars: List<String>,
    val iconThemes: List<String> = emptyList(),
    val hasSettings: Boolean = false,
    /** Trae un programa, que solo se ejecuta si se confía en ella. */
    val hasProgram: Boolean = false,
    val isTrusted: Boolean = false,
    /** El archivo de su imagen, si trae una. */
    val icon: String? = null,
)

data class CoreDapBreakpoint(
    val path: String,
    val line0Based: Int,
)

data class CoreDapStackFrame(
    val id: Long,
    val name: String,
    val sourcePath: String?,
    val line1Based: Int,
)

data class CoreDapVariable(
    val name: String,
    val value: String,
    val varType: String?,
)

data class CoreDapConsoleLine(
    val category: String,
    val text: String,
)

data class CoreDapSnapshot(
    val state: String,
    val languageId: String,
    val program: String,
    val activePath: String?,
    val activeLine0Based: Int?,
    val stopReason: String?,
    val frames: List<CoreDapStackFrame>,
    val selectedFrameId: Long?,
    val variables: List<CoreDapVariable>,
    val console: List<CoreDapConsoleLine>,
) {
    companion object {
        val IDLE = CoreDapSnapshot(
            state = "idle",
            languageId = "",
            program = "",
            activePath = null,
            activeLine0Based = null,
            stopReason = null,
            frames = emptyList(),
            selectedFrameId = null,
            variables = emptyList(),
            console = emptyList(),
        )
    }
}

enum class CoreDapAction {
    CONTINUE,
    PAUSE,
    STEP_OVER,
    STEP_IN,
    STEP_OUT,
    STOP,
}

data class CoreWasmPluginCommand(
    val id: String,
    val title: String,
    val languages: List<String>,
)

data class CoreWasmPlugin(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val isBuiltin: Boolean,
    val commands: List<CoreWasmPluginCommand>,
)

data class CoreWasmExecResult(
    val changed: Boolean,
    val fuelConsumed: Long,
    val message: String,
)

/** Si hay algo que enseñar de Git en la carpeta abierta y, si no, qué lo impide. */
enum class CoreGitAvailability {
    /** Aún no se ha mirado. */
    UNKNOWN,
    READY,
    NO_REPOSITORY,
    /** La carpeta es de otro dueño y Git no se fía: pasa en el almacenamiento compartido. */
    UNTRUSTED,
    NOT_INSTALLED,
    /** Termux no puede entrar en la carpeta: es de las que guarda ValCode para sí. */
    OUT_OF_REACH,
    /** Termux no contesta. */
    UNREACHABLE,
}

data class CoreGitStatus(
    val availability: CoreGitAvailability,
    val branch: String,
    val ahead: Int,
    val behind: Int,
    val staged: List<CoreGitFileChange>,
    val unstaged: List<CoreGitFileChange>,
    val untracked: List<CoreGitFileChange>,
    /** Rutas completas; las de carpetas acaban en `/`. */
    val ignored: List<String> = emptyList(),
    /** La rama del servidor a la que se suben los cambios; vacío si no tiene. */
    val upstream: String = "",
    val hasCommits: Boolean = true,
    /** El mensaje que Git propone para una fusión a medias; `null` si no hay ninguna. */
    val mergeMessage: String? = null,
) {
    val isRepo: Boolean get() = availability == CoreGitAvailability.READY

    companion object {
        val EMPTY = CoreGitStatus(CoreGitAvailability.UNKNOWN, "", 0, 0, emptyList(), emptyList(), emptyList())
    }
}

data class CoreGitBranch(
    val name: String,
    /** Solo está en el servidor: elegirla la trae. */
    val isRemote: Boolean,
    val isCurrent: Boolean,
    val lastCommitSeconds: Long,
    val subject: String,
)

/** Lo que se le puede pedir a Git. Los caminos van desde la raíz del repositorio. */
sealed interface CoreGitAction {
    data object Init : CoreGitAction
    data object TrustFolder : CoreGitAction
    /** Clona en la carpeta en la que se pide. */
    data class Clone(val url: String) : CoreGitAction
    data class Stage(val paths: List<String>) : CoreGitAction
    data object StageAll : CoreGitAction
    data class Unstage(val paths: List<String>) : CoreGitAction
    data object UnstageAll : CoreGitAction
    data class Discard(val paths: List<String>) : CoreGitAction
    /** Borra archivos que Git no conoce. */
    data class DeleteNew(val paths: List<String>) : CoreGitAction
    /** Con [everything] se prepara antes todo lo cambiado. */
    data class Commit(val message: String, val everything: Boolean) : CoreGitAction
    data class SetIdentity(val name: String, val email: String) : CoreGitAction
    data class AddRemote(val url: String) : CoreGitAction
    data object Fetch : CoreGitAction
    data object Pull : CoreGitAction
    data object Push : CoreGitAction
    /** Bajar y después subir. */
    data object Sync : CoreGitAction
    /** Primera subida de una rama. */
    data object Publish : CoreGitAction
    data class Switch(val branch: String, val isRemote: Boolean) : CoreGitAction
    data class CreateBranch(val name: String) : CoreGitAction
    /** Trae a la rama actual lo que tiene otra. */
    data class Merge(val branch: String) : CoreGitAction
    /** Deja todo como estaba antes de una fusión a medias. */
    data object AbortMerge : CoreGitAction
}

enum class CoreGitOutcomeKind { DONE, FAILED, NEEDS_LOGIN, NEEDS_IDENTITY, NEEDS_REMOTE, CONFLICTS }

data class CoreGitOutcome(
    val kind: CoreGitOutcomeKind,
    val message: String,
    /** Para entrar en el servidor desde la terminal. */
    val command: String? = null,
    /** Lo que creó [CoreGitAction.Clone]. */
    val folder: String? = null,
)

/** Qué dos versiones se comparan. */
sealed interface CoreCompareSource {
    /** Lo que entrará en el próximo commit, con el último commit. */
    data class Staged(val change: CoreGitFileChange) : CoreCompareSource
    /** Lo que hay ahora en el archivo, con lo preparado. */
    data class Unstaged(val change: CoreGitFileChange) : CoreCompareSource
    /** Un documento con cambios sin guardar, con su archivo. */
    data class Disk(val docId: Long) : CoreCompareSource
    /** Los dos lados de todos los conflictos de un documento. */
    data class Conflicts(val docId: Long) : CoreCompareSource
}

data class CoreComparison(
    val id: Long,
    val leftTitle: String,
    val rightTitle: String,
    /** Filas lado a lado y, aparte, con todo en una columna. */
    val splitRows: Int,
    val inlineRows: Int,
    /** La fila en la que empieza cada cambio. */
    val splitChanges: List<Int>,
    val inlineChanges: List<Int>,
    val added: Int,
    val removed: Int,
)

data class CoreComparedText(
    val text: String,
    val spans: List<CoreStyledSpan>,
    /** Las palabras que cambiaron, cuando no es toda la línea. */
    val changed: List<IntRange>,
)

/** Una fila. Los números de línea empiezan en 0 y faltan en el lado que no la tiene. */
data class CoreComparedRow(
    val isChanged: Boolean,
    val leftLine: Int?,
    val rightLine: Int?,
    /** En una sola columna, lo que no cambió viene solo a la derecha. */
    val left: CoreComparedText?,
    val right: CoreComparedText?,
)

/** [isHighlightPending]: faltan colores por calcular, hay que volver a pedirlas. */
data class CoreComparedRows(val rows: List<CoreComparedRow>, val isHighlightPending: Boolean)

enum class CoreMoveDir {
    LEFT, RIGHT, UP, DOWN, LINE_START, LINE_END, DOC_START, DOC_END, PAGE_UP, PAGE_DOWN,
}

sealed interface CoreEditorAction {
    data class InsertText(val text: String, val timestampMs: Long) : CoreEditorAction

    /** Lo que se teclea: a diferencia de [InsertText], cierra paréntesis, sangra, etcétera. */
    data class TypeText(val text: String, val timestampMs: Long) : CoreEditorAction
    data class SetComposing(val text: String) : CoreEditorAction
    data object FinishComposing : CoreEditorAction
    data class Backspace(val timestampMs: Long) : CoreEditorAction
    data class DeleteForward(val timestampMs: Long) : CoreEditorAction
    data class DeleteWord(val forward: Boolean, val timestampMs: Long) : CoreEditorAction
    data class MoveCursor(
        val dir: CoreMoveDir,
        val extend: Boolean,
        val byWord: Boolean,
        val pageLines: Int = 20,
        /** Igual que en [CoreViewportQuery]: arriba y abajo van por filas de la pantalla. */
        val wrapCols: Int = 0,
    ) : CoreEditorAction
    data object Undo : CoreEditorAction
    data object Redo : CoreEditorAction
    data object SelectAll : CoreEditorAction
    data object SelectNextOccurrence : CoreEditorAction
    data class ToggleComment(val timestampMs: Long) : CoreEditorAction
    data class ToggleBlockComment(val timestampMs: Long) : CoreEditorAction

    /** `Esc`: deja los huecos de un snippet, los demás cursores o la selección, por ese orden. */
    data object Cancel : CoreEditorAction

    /** Con qué se sangra este archivo a partir de ahora. */
    data class SetIndentation(val tabSize: Int, val insertSpaces: Boolean) : CoreEditorAction
    data object DetectIndentation : CoreEditorAction

    /** Rehace la sangría que ya hay. */
    data class ConvertIndentation(val insertSpaces: Boolean, val timestampMs: Long) : CoreEditorAction

    /** Solo en este archivo, digan lo que digan los ajustes. */
    data object ToggleWordWrap : CoreEditorAction
    data class MoveLines(val delta: Int, val timestampMs: Long) : CoreEditorAction
    data class Indent(val timestampMs: Long) : CoreEditorAction
    data class Outdent(val timestampMs: Long) : CoreEditorAction
    data class ClickAt(
        val line: Int,
        val visualCol: Int,
        val extend: Boolean,
        val addCursor: Boolean,
        val clickCount: Int,
    ) : CoreEditorAction
    data class ToggleFold(val line: Int) : CoreEditorAction
    data object Fold : CoreEditorAction
    data object Unfold : CoreEditorAction
    data object FoldAll : CoreEditorAction
    data object UnfoldAll : CoreEditorAction
    data class SetSelectionRange(
        val anchorLine: Int,
        val anchorColUtf16: Int,
        val activeLine: Int,
        val activeColUtf16: Int,
    ) : CoreEditorAction
    data class DeleteLines(val timestampMs: Long) : CoreEditorAction
    data class DuplicateLines(val up: Boolean, val timestampMs: Long) : CoreEditorAction
    data class InsertLineRelative(val above: Boolean, val timestampMs: Long) : CoreEditorAction
    data class IndentStrict(val timestampMs: Long) : CoreEditorAction
    data object SelectLine : CoreEditorAction
    data object SelectAllOccurrences : CoreEditorAction
    data class AddCursorVertical(val delta: Int) : CoreEditorAction
    data object JumpToMatchingBracket : CoreEditorAction
    /** Se queda con un lado del conflicto que hay en [line] o, sin ella, donde está el cursor. */
    data class ResolveConflict(val line: Int?, val side: CoreConflictSide, val timestampMs: Long) : CoreEditorAction
    data class ResolveAllConflicts(val side: CoreConflictSide, val timestampMs: Long) : CoreEditorAction
    data class JumpToConflict(val forward: Boolean) : CoreEditorAction
}

data class CoreDirEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val sizeBytes: Long,
    val languageId: String,
)

data class CoreQuickOpenMatch(
    val relativePath: String,
    val fullPath: String,
    val score: Int,
)

data class CoreTextAroundCursor(
    val before: String,
    val after: String,
    /** Vacío si no hay nada seleccionado, o si es demasiado para el teclado. */
    val selected: String = "",
)

/** Lo que dice de sí misma una extensión en su `package.json`. */
data class CoreExtensionDetails(
    val license: String,
    val repository: String,
    val homepage: String,
    val bugs: String,
    val categories: List<String>,
    /** Trae un programa en JavaScript además de lo que declara. */
    val hasCode: Boolean,
    val contributions: List<CoreContribution>,
)

/** Lo que aporta de una clase ([point] es `themes`, `commands`…) y si ValCode lo usa. */
data class CoreContribution(val point: String, val works: Boolean, val items: List<CoreContributionItem>)

data class CoreContributionItem(val name: String, val description: String, val detail: String)

/** Un bloque de Markdown ya interpretado. */
data class CoreMarkdownBlock(
    val content: CoreMarkdownContent,
    val indent: Int = 0,
    val marker: String? = null,
    val isQuoted: Boolean = false,
    val isCentered: Boolean = false,
)

sealed interface CoreMarkdownContent {
    data class Paragraph(val spans: List<CoreMarkdownSpan>) : CoreMarkdownContent
    data class Heading(val level: Int, val spans: List<CoreMarkdownSpan>) : CoreMarkdownContent

    /** Las columnas de [colors] cuentan desde el principio de [text], saltos de línea incluidos. */
    data class Code(val language: String, val text: String, val colors: List<CoreStyledSpan> = emptyList()) : CoreMarkdownContent

    /** Filas de celdas; la primera es la cabecera. */
    data class Table(val rows: List<List<List<CoreMarkdownSpan>>>, val aligns: List<CoreMarkdownAlign> = emptyList()) : CoreMarkdownContent
    data object Rule : CoreMarkdownContent
}

/** Hacia dónde va el texto de una columna. */
enum class CoreMarkdownAlign { Start, Center, End }

/** Una vista previa abierta en el motor. */
data class CoreMarkdownPreview(
    val id: Long,
    /** La línea del archivo en la que empieza cada bloque, desde 0. */
    val lines: List<Int>,
    /** Los sitios a los que se va con un enlace `#nombre`, y su bloque. */
    val anchors: Map<String, Int>,
) {
    fun blockOf(anchor: String): Int? = anchors[anchor] ?: anchors[anchor.lowercase()]
}

data class CoreMarkdownSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val link: String? = null,
    val image: String? = null,
    val imageWidth: Int? = null,
)

data class CoreAgentStatus(
    val connected: Boolean,
    val port: Int,
    val agentVersion: String,
    val pid: Int,
    val home: String,
    val prefix: String,
    val shell: String,
    val arch: String,
    val ramMb: Long,
    val lastRttMs: Long,
) {
    companion object {
        val DISCONNECTED = CoreAgentStatus(
            connected = false,
            port = 0,
            agentVersion = "",
            pid = 0,
            home = "",
            prefix = "",
            shell = "",
            arch = "",
            ramMb = 0L,
            lastRttMs = 0L,
        )
    }
}

/** Resultado de reanudar la sesión con el mismo `valcode-agent` tras perder la conexión. */
data class CoreAgentReconnect(
    val status: CoreAgentStatus,
    val resumedChannels: List<Int>,
    val channelsWithGap: List<Int>,
    val lostChannels: List<Int>,
)

data class CorePtySession(
    val channelId: Int,
    val pid: Int,
    val cwd: String,
)

data class CoreTerminalStatus(
    /** Cambia con cada modificación de la pantalla. */
    val revision: Long,
    val closed: Boolean,
    val exitCode: Int?,
    /** Llegó algo de Termux. La pantalla también cambia sin que llegue nada, al redimensionarla. */
    val hasOutput: Boolean = false,
)

/** Tramo de una línea de terminal con el mismo estilo. */
data class CoreTerminalSpan(
    val text: String,
    val fgArgb: Int,
    val bgArgb: Int,
    private val style: Int = 0,
    /** Columnas que ocupa en pantalla. */
    val columns: Int = text.length,
    /**
     * `true` si es una sola celda especial (emoji, ideograma, letra con marcas combinantes): se
     * dibuja entera y ocupa justo [columns]. Si no, cada `Char` de [text] es una columna.
     */
    val isCluster: Boolean = false,
) {
    // Mismos bits que `core_terminal::style`.
    val bold: Boolean get() = style and 1 != 0
    val dim: Boolean get() = style and 2 != 0
    val italic: Boolean get() = style and 4 != 0
    val underline: Boolean get() = style and 8 != 0
    val strikethrough: Boolean get() = style and 16 != 0
}

data class CoreTerminalLine(
    /** Posición desde que se abrió la terminal: no cambia al desplazarse la pantalla. */
    val index: Long,
    val spans: List<CoreTerminalSpan>,
)

/** Cambios de una terminal desde la revisión que ya se tenía. */
data class CoreTerminalFrame(
    val revision: Long,
    /** Nada de lo anterior sirve: [lines] trae todo el contenido. */
    val reset: Boolean,
    val firstIndex: Long,
    /** Líneas que hay que mostrar desde [firstIndex]; las desconocidas están vacías. */
    val lineCount: Int,
    val lines: List<CoreTerminalLine>,
    val cursorIndex: Long,
    val cursorCol: Int,
    val cursorVisible: Boolean = true,
    val alternateScreen: Boolean = false,
    val applicationCursorKeys: Boolean = false,
    val bracketedPaste: Boolean = false,
)

data class CoreTermuxToolCheck(
    val name: String,
    val path: String?,
)

data class CoreEditorSettings(
    /** El que está en uso: si se sigue al sistema, el del modo en que esté. */
    val colorTheme: String = "Dark Modern",
    /** Si el sistema está en modo oscuro, o `null` si el tema no depende de él. */
    val systemIsDark: Boolean? = null,
    val darkTheme: String = "Dark Modern",
    val lightTheme: String = "Light Modern",
    val iconTheme: String = "vs-seti",
    val fontSize: Int = 14,
    val tabSize: Int = 4,
    val insertSpaces: Boolean = true,
    val wordWrap: String = "off",
    val minimapEnabled: Boolean = true,
    val stickyScrollEnabled: Boolean = true,
    val bracketPairColorization: Boolean = true,
    val autoSave: String = "afterDelay",
    val inputMode: String = "auto",
    val keyboardSuggestions: Boolean = false,
    /** «auto» o el código de un idioma. */
    val displayLanguage: String = "auto",
)

/** Un ajuste de `settings.json` y lo que vale en cada sitio donde puede estar escrito. */
data class CoreSetting(
    val key: String,
    /** Una parte de ValCode, o el nombre de la extensión que lo trae. */
    val group: String,
    val description: String,
    val kind: CoreSettingKind,
    val defaultValue: CoreSettingValue,
    val userValue: CoreSettingValue? = null,
    val workspaceValue: CoreSettingValue? = null,
    /** Apartado dentro de la extensión, si tiene varios. */
    val section: String = "",
    /** `editor.nombre`, o vacío si es de ValCode. */
    val extensionId: String = "",
    /** Por qué ya no conviene usarlo, si es el caso. */
    val deprecation: String = "",
)

/** El primer error de un `settings.json` mal escrito; [line] cuenta desde 1. */
data class CoreSettingsProblem(
    val path: String,
    val inWorkspace: Boolean,
    val line: Int,
    val colUtf16: Int,
    val message: String,
)

/** Un archivo de fragmentos de código, o el que tendría un lenguaje que aún no lo tiene ([path] vacía). */
data class CoreSnippetFile(
    val label: String,
    val detail: String,
    val path: String,
    /** Como lo llama VS Code; vacío si el archivo vale para varios. */
    val languageId: String,
)

sealed interface CoreSettingKind {
    data object Toggle : CoreSettingKind
    data class Number(val min: Double?, val max: Double?, val isInteger: Boolean) : CoreSettingKind
    data object Text : CoreSettingKind
    data class Choice(val options: List<CoreSettingOption>) : CoreSettingKind

    /** Un objeto de globs con `true`, `false` o `{ "when": … }`. Cada archivo se suma a los de abajo. */
    data object Patterns : CoreSettingKind

    /** Solo se edita en `settings.json`. */
    data object Json : CoreSettingKind
}

data class CoreSettingOption(val value: String, val description: String)

/** Al convertirlo en texto queda como en el JSON, salvo las comillas. */
sealed interface CoreSettingValue {
    data class Toggle(val on: Boolean) : CoreSettingValue {
        override fun toString(): String = on.toString()
    }
    data class Number(val value: Double) : CoreSettingValue {
        override fun toString(): String = value.toString().removeSuffix(".0")
    }
    data class Text(val value: String) : CoreSettingValue {
        override fun toString(): String = value
    }

    /** Listas, objetos y `null`, como se escriben. */
    data class Json(val text: String) : CoreSettingValue {
        override fun toString(): String = text
    }
}

/** El control de una barra: quieto, con el ratón encima y al arrastrarlo. */
data class CoreSliderColors(val idle: UInt = 0u, val hovered: UInt = 0u, val dragged: UInt = 0u)

data class CoreTheme(
    val name: String,
    val isDark: Boolean,
    val titleBarBg: UInt,
    val titleBarFg: UInt,
    val titleBarBorder: UInt,
    val activityBarBg: UInt,
    val activityBarFg: UInt,
    val activityBarInactiveFg: UInt,
    val activityBarBorder: UInt,
    val activityBarActiveBorder: UInt,
    val activityBarBadgeBg: UInt,
    val activityBarBadgeFg: UInt,
    val sideBarBg: UInt,
    val sideBarFg: UInt,
    val sideBarBorder: UInt,
    val sideBarTitleFg: UInt,
    val editorBg: UInt,
    val editorFg: UInt,
    val editorLineHighlightBg: UInt,
    val editorSelectionBg: UInt,
    val editorCursorFg: UInt,
    val editorLineNumberFg: UInt,
    val editorLineNumberActiveFg: UInt,
    val editorGutterAddedBg: UInt,
    val editorGutterModifiedBg: UInt,
    val editorGutterDeletedBg: UInt,
    val tabsBg: UInt,
    val tabsBorder: UInt,
    val tabActiveBg: UInt,
    val tabActiveFg: UInt,
    val tabInactiveBg: UInt,
    val tabInactiveFg: UInt,
    val tabBorder: UInt,
    val tabActiveBorderTop: UInt,
    val breadcrumbBg: UInt,
    val breadcrumbFg: UInt,
    val panelBg: UInt,
    val panelBorder: UInt,
    val terminalBg: UInt,
    val terminalFg: UInt,
    val terminalCursorBg: UInt,
    val terminalCursorFg: UInt,
    val terminalAnsi: List<UInt>,
    val panelTitleActiveBorder: UInt,
    val panelTitleActiveFg: UInt,
    val panelTitleInactiveFg: UInt,
    val statusBarBg: UInt,
    val statusBarFg: UInt,
    val statusBarBorder: UInt,
    val statusBarRemoteBg: UInt,
    val statusBarRemoteFg: UInt,
    val listHoverBg: UInt,
    val listActiveSelectionBg: UInt,
    val listActiveSelectionFg: UInt,
    val listInactiveSelectionBg: UInt,
    val treeIndentGuideFg: UInt,
    val inputBg: UInt,
    val inputFg: UInt,
    val inputBorder: UInt,
    val focusBorder: UInt,
    val errorFg: UInt,
    val warningFg: UInt,
    val gitAddedFg: UInt,
    val gitModifiedFg: UInt,
    val gitDeletedFg: UInt,
    val gitUntrackedFg: UInt,
    val gitIgnoredFg: UInt,
    val diffInsertedLineBg: UInt = 0u,
    val diffRemovedLineBg: UInt = 0u,
    val diffInsertedTextBg: UInt = 0u,
    val diffRemovedTextBg: UInt = 0u,
    val diffDiagonalFill: UInt = 0u,
    val quickInputBg: UInt,
    val listHighlightFg: UInt,
    val textLinkFg: UInt,
    val widgetBorder: UInt,
    val snippetStopBg: UInt,
    val symbolFunctionFg: UInt,
    val symbolClassFg: UInt,
    val symbolTypeFg: UInt,
    val buttonBg: UInt,
    val buttonFg: UInt,
    val isHighContrast: Boolean = false,
    /** Los bordes de un tema de alto contraste, o 0: el de cada parte y el de lo elegido. */
    val contrastBorder: UInt = 0u,
    val contrastActiveBorder: UInt = 0u,
    val editorLineHighlightBorder: UInt = 0u,
    /** 0 si lo seleccionado conserva sus colores. */
    val editorSelectionFg: UInt = 0u,
    val buttonBorder: UInt = 0u,
    val progressBarBg: UInt = buttonBg,
    val overviewRulerBorder: UInt = 0u,
    val scrollbarSlider: CoreSliderColors = CoreSliderColors(),
    val minimapSlider: CoreSliderColors = CoreSliderColors(),
)

/**
 * Abstraction layer isolating UniFFI bindings from UI/ViewModel code so `:app` unit
 * tests execute directly on the JVM without loading the ARM64 `.so` library.
 */
/** Un idioma de la interfaz, con su nombre en esa misma lengua. */
data class CoreDisplayLanguage(val id: String, val name: String)

/** El idioma en uso y sus textos; ninguno si es el del código. */
data class CoreDisplayTexts(val id: String, val texts: Map<String, String>)

interface ValCodeCoreClient {
    fun engineInfo(): CoreEngineInfo
    fun loadTheme(name: String): CoreTheme
    fun listThemes(): List<String>
    /** Pinta con otro tema. Para elegirlo hay que guardarlo con [updateSettings]. */
    fun setTheme(name: String): CoreTheme
    fun importVsixFile(vsixPath: String, storageDir: String): CoreInstalledExtension
    fun loadInstalledExtensions(storageDir: String): List<CoreInstalledExtension>
    fun uninstallExtension(storageDir: String, slug: String): List<CoreInstalledExtension>

    /** [strings] son los textos traducidos del `package.json`, el idioma preferido primero. */
    fun describeExtension(manifest: String, strings: List<String>): CoreExtensionDetails
    fun parseMarkdown(text: String): List<CoreMarkdownBlock>

    /**
     * Interpreta el documento [docId], con lo que aún no se guardó, o el archivo [path]. Hay que
     * cerrarla con [closeMarkdownPreview]. Es null si nada cambió desde la vista [known].
     */
    fun openMarkdownPreview(docId: Long?, path: String?, known: Long?): CoreMarkdownPreview?
    fun markdownPreviewBlocks(id: Long, first: Int, count: Int): List<CoreMarkdownBlock>
    fun closeMarkdownPreview(id: Long)

    /** Si el archivo [path] tendría vista previa al abrirlo. */
    fun hasPreview(path: String): Boolean

    /** Un archivo del proyecto que no se abre en el editor, como una imagen. */
    fun readProjectFile(path: String, maxBytes: Long): ByteArray
    fun listLanguages(): List<CoreLanguage>
    fun detectLanguage(filename: String, firstLine: String? = null): String
    fun probeBuffer(sampleText: String): CoreBufferProbe

    fun openFile(path: String): CoreDocumentMeta
    fun openScratch(name: String, content: String, languageHint: String? = null): CoreDocumentMeta
    fun getDocumentMeta(docId: Long): CoreDocumentMeta
    fun saveDocument(docId: Long): CoreDocumentMeta
    fun saveDocumentAs(docId: Long, path: String): CoreDocumentMeta

    /** Guarda aunque el archivo haya cambiado en el disco. */
    fun overwriteDocument(docId: Long): CoreDocumentMeta = saveDocument(docId)

    /**
     * Carga lo que haya cambiado en el disco. Con cambios sin guardar no toca nada y avisa del
     * conflicto, salvo que [discardChanges] pida quedarse con la versión del disco.
     */
    fun refreshDocument(docId: Long, discardChanges: Boolean): CoreDocumentRefresh =
        CoreDocumentRefresh(getDocumentMeta(docId), CoreRefreshOutcome.UNCHANGED)

    /** "Guardar como" dentro de Termux; falla si [remotePath] ya existe. */
    fun termuxSaveDocumentAs(docId: Long, remotePath: String): CoreDocumentMeta =
        throw UnsupportedOperationException(t("Guardar en Termux no disponible"))

    /** Escribe el texto actual en [targetPath] sin marcar el documento como guardado. */
    fun backupDocument(docId: Long, targetPath: String): CoreDocumentBackup =
        throw UnsupportedOperationException(t("Copias de seguridad no disponibles"))

    /** Reabre con los cambios sin guardar de [backupPath]; el documento queda modificado. */
    fun restoreDocument(
        title: String,
        path: String?,
        backupPath: String,
        languageId: String?,
        isRemote: Boolean,
        diskMtimeNs: Long?,
    ): CoreDocumentMeta = throw UnsupportedOperationException(t("Copias de seguridad no disponibles"))

    /** Marca como guardada una revisión escrita por fuera del núcleo. */
    fun markDocumentSaved(docId: Long, textRevision: Long): CoreDocumentMeta = getDocumentMeta(docId)
    fun closeDocument(docId: Long): Boolean

    fun applyAction(docId: Long, action: CoreEditorAction): Long
    fun cutSelectionOrLine(docId: Long, timestampMs: Long): String
    /** El esquema del documento con lo que ya se sabe. */
    fun documentOutline(docId: Long): CoreOutline

    /** El del servidor de lenguaje, esperando a que conteste; null si no lo da. */
    fun outlineFromServer(docId: Long): List<CoreOutlineItem>?
    fun getViewportFrame(query: CoreViewportQuery): CoreViewportFrame

    /** Posición del texto que se ve en una celda de la pantalla (para tocar y arrastrar). */
    fun textPositionAt(docId: Long, row: Int, cell: Int, wrapCols: Int): CoreTextPosition

    /** Fila de la pantalla donde se ve una posición del texto. */
    fun rowOfPosition(docId: Long, line: Int, colUtf16: Int, wrapCols: Int): Int
    fun getSelectedText(docId: Long): String

    /** Lo seleccionado, si es corto y de una sola línea; null si no sirve para buscarlo. */
    fun getSearchSeed(docId: Long): String?
    fun getTextAroundCursor(docId: Long, maxUtf16: Int = 256): CoreTextAroundCursor

    /** Selecciona una coincidencia de [query]. */
    fun findInDocument(docId: Long, query: CoreFindQuery, move: CoreFindMove): CoreFindStatus

    /** Todas, o solo la seleccionada; si no hay ninguna, la muestra y devuelve 0. */
    fun replaceInDocument(
        docId: Long,
        query: CoreFindQuery,
        replacement: String,
        replaceAll: Boolean,
        timestampMs: Long,
    ): Int

    fun listDirectory(path: String, showHidden: Boolean = false): List<CoreDirEntry>
    fun createFile(path: String)
    fun createDir(path: String)
    /** Renombra en disco y devuelve los documentos abiertos que se mudaron con el archivo o carpeta. */
    fun renamePath(from: String, to: String): List<CoreDocumentMeta>
    fun deletePath(path: String)

    /** Lee la lista de archivos del proyecto donde busca [quickOpenSearch]; devuelve cuántos hay. */
    fun quickOpenLoad(workspaceRoot: String, useTermux: Boolean): Int
    fun quickOpenSearch(query: String, maxResults: Int = 40): List<CoreQuickOpenMatch>

    /** Con [inTermux], el `settings.json` del proyecto se lee por el agente. */
    fun loadSettings(globalPath: String?, workspaceRoot: String?, inTermux: Boolean): CoreEditorSettings

    /** Vuelve a leer los `settings.json`, que pudo cambiar otro programa. Null si siguen igual. */
    fun refreshSettings(): CoreEditorSettings?

    /** El sistema pasó al modo oscuro o al claro. Devuelve los ajustes si con eso cambian. */
    fun setSystemDark(isDark: Boolean): CoreEditorSettings?

    /** La ruta del `settings.json` del proyecto, que se crea vacío si no existe. */
    fun createWorkspaceSettings(): String

    /** Guarda lo que cambie, sin tocar lo demás de los `settings.json`, y devuelve lo que queda. */
    fun updateSettings(settings: CoreEditorSettings): CoreEditorSettings
    fun listSettings(): List<CoreSetting>

    /** Cambia un ajuste en el `settings.json` del usuario o del proyecto; sin valor, lo quita. */
    fun changeSetting(key: String, value: CoreSettingValue?, inWorkspace: Boolean): CoreEditorSettings

    /** Si alguno de los `settings.json` que valen ahora está mal escrito, dónde. */
    fun settingsProblem(): CoreSettingsProblem?

    /** Los archivos de fragmentos de código que hay y, detrás, los lenguajes que aún no tienen el suyo. */
    fun listSnippetFiles(): List<CoreSnippetFile>

    /** Lo crea con un ejemplo si no existe y devuelve su ruta: el de [languageId] o, si es vacío, uno llamado [name]. */
    fun createSnippetFile(languageId: String, name: String, inWorkspace: Boolean): String

    /** Busca errores en un JSON si no hay un servidor que lo haga. Devuelve si cambió lo que se sabía de él. */
    fun checkDocument(docId: Long): Boolean

    fun termuxGenerateSessionHex(): String
    fun termuxConnectAgent(port: Int, sessionHex: String): CoreAgentStatus
    fun termuxDisconnectAgent(shutdownRemote: Boolean)
    fun termuxGetStatus(): CoreAgentStatus
    fun termuxPingAgent(): CoreAgentStatus

    /** Ping con plazo corto para detectar un agente congelado sin esperar 15 s. */
    fun termuxPingAgentTimeout(timeoutMs: Int): CoreAgentStatus = termuxPingAgent()

    /** Reconecta al mismo agente (puerto y clave en memoria) y reengancha sus PTYs. */
    fun termuxReconnectAgent(): CoreAgentReconnect =
        throw UnsupportedOperationException(t("Reconexión no disponible"))

    fun termuxHasResumableSession(): Boolean = false
    fun termuxListDirectory(path: String, showHidden: Boolean = false): List<CoreDirEntry>
    fun termuxOpenFile(remotePath: String): CoreDocumentMeta
    fun termuxWhichTools(binaries: List<String>): List<CoreTermuxToolCheck>

    /** Abre la shell de Android dentro de la app, sin Termux. */
    fun terminalOpenLocal(home: String, tmpDir: String, cwd: String?, cols: Int, rows: Int): CorePtySession

    /** Abre una shell en Termux. */
    fun ptySpawnShell(cwd: String? = null, cols: Int = 100, rows: Int = 28): CorePtySession
    fun ptyWrite(channelId: Int, data: ByteArray)
    fun ptyResize(channelId: Int, cols: Int, rows: Int)
    fun ptyClose(channelId: Int)

    /** Procesa la salida pendiente y dice si la terminal cambió o terminó. */
    fun terminalPoll(channelId: Int): CoreTerminalStatus

    /** Lo que cambió en la pantalla desde [seenRevision] (0 para recibirla entera). */
    fun terminalFrame(channelId: Int, seenRevision: Long): CoreTerminalFrame

    /** Escribe un aviso de ValCode en la pantalla, sin pasar por la shell. */
    fun terminalPrint(channelId: Int, text: String)

    /** Borra la pantalla y el historial. */
    fun terminalClear(channelId: Int)

    /** Generación de la señal de salida de PTY; ver [ptyWaitOutput]. */
    fun ptyOutputGeneration(): Long = 0L

    /**
     * Bloquea el hilo llamador hasta que haya salida nueva de algún PTY, un cierre, un cambio de
     * conexión o venza [timeoutMs]. Nunca llamar desde el hilo de UI.
     */
    fun ptyWaitOutput(seenGeneration: Long, timeoutMs: Int): Long {
        Thread.sleep(timeoutMs.toLong().coerceIn(0L, 50L))
        return seenGeneration + 1
    }

    /** Despierta a quien esté esperando en [ptyWaitOutput]. */
    fun ptyWakeWaiters() = Unit

    fun setDocumentLanguage(docId: Long, languageId: String): CoreDocumentMeta
    fun jumpToLocation(docId: Long, line: Int, colUtf16: Int): Long

    /** Dónde está el cursor principal. Null si el documento ya no está abierto. */
    fun cursorPosition(docId: Long): CoreTextPosition?

    fun termuxCreateFile(remotePath: String)
    fun termuxCreateDir(remotePath: String)
    fun termuxRenamePath(from: String, to: String): List<CoreDocumentMeta>
    fun termuxDeletePath(remotePath: String, recursive: Boolean)

    fun workspaceSearch(
        root: String,
        query: String,
        caseSensitive: Boolean,
        maxResults: Int,
        useTermux: Boolean,
    ): List<CoreWorkspaceSearchFile>

    fun gitStatus(workspaceRoot: String): CoreGitStatus
    fun gitBranches(workspaceRoot: String): List<CoreGitBranch>
    /** Lo de la red puede tardar minutos: no va en el hilo de lo demás. */
    fun gitRun(folder: String, action: CoreGitAction): CoreGitOutcome
    fun conflictCount(docId: Long): Int = 0

    /** Cuáles de estos archivos tienen aún conflictos en el disco, que es lo que Git prepara. */
    fun filesWithConflicts(paths: List<String>): List<String> = emptyList()

    /** Hay que cerrarla con [closeComparison]. */
    fun openComparison(workspaceRoot: String, source: CoreCompareSource): CoreComparison
    fun comparedRows(id: Long, firstRow: Int, count: Int, inline: Boolean): CoreComparedRows
    fun closeComparison(id: Long)
    fun gitRefreshFileMarkers(docId: Long, workspaceRoot: String): Int

    /** Las sugerencias tras un cambio, o null si no hay que enseñarlas. */
    fun suggest(docId: Long, trigger: CoreSuggestTrigger): CoreSuggestions?

    /** Las del servidor de lenguaje, esperando a que conteste; null si para entonces la lista ya es otra. */
    fun suggestFromServer(docId: Long): CoreSuggestions?

    /** Escribe la que está en ese puesto. */
    fun acceptSuggestion(docId: Long, index: Int, byEnter: Boolean, timestampMs: Long): CoreSuggestionOutcome

    /** Pone el `import` de la que se acaba de aceptar, esperando al servidor. `true` si cambió algo. */
    fun finishSuggestion(docId: Long): Boolean

    /** Lo que pide hacer la última que se aceptó, una sola vez. */
    fun takeSuggestionCall(docId: Long): CoreExtensionCall? = null
    fun closeSuggestions(docId: Long)
    fun suggestionDetails(docId: Long, index: Int): CoreSuggestionDetails?

    /** Los detalles, preguntando al servidor lo que no contó; null si no hay más. */
    fun resolveSuggestion(docId: Long, index: Int): CoreSuggestionDetails?

    /** Pone al día al servidor de lenguaje, arrancándolo si hace falta; `true` si algo había cambiado. */
    fun lspSyncDocument(docId: Long, workspaceRoot: String): Boolean

    /** Duerme hasta que cambien los errores que dan los servidores y devuelve su revisión. */
    fun lspWaitDiagnostics(seen: Long, timeoutMs: Int): Long = seen
    /** Avisa a los servidores de lenguaje de lo que se ha cerrado. */
    fun lspCloseDocuments()
    fun lspGetDiagnostics(): List<CoreLspDiagnostic>
    fun lspHover(docId: Long, line: Int, colUtf16: Int): CoreLspHover?
    fun lspGotoDefinition(docId: Long, line: Int, colUtf16: Int): CoreLspLocation?
    fun lspFormatDocument(docId: Long): Int

    /** Si al guardar hay que darle formato antes con [formatBeforeSaving], que espera al servidor. */
    fun formatsOnSave(docId: Long): Boolean
    fun formatBeforeSaving(docId: Long): Boolean

    /** Dónde se usa el nombre del cursor. */
    fun lspReferences(docId: Long): List<CoreReference>

    /** El nombre que cambiaría [lspRename]. */
    fun lspRenameTarget(docId: Long): String
    fun lspRename(docId: Long, newName: String): CoreWorkspaceChange

    /** Sin [byHand] solo pregunta si hay un error en la línea. */
    fun lspCodeActions(docId: Long, byHand: Boolean): List<CoreCodeAction>
    fun lspApplyCodeAction(docId: Long, index: Int): CoreWorkspaceChange

    /** Pide los CodeLens que falten y espera a que contesten. Si hay algo nuevo, lo enseña [showCodeLenses]. */
    fun fetchCodeLenses(docId: Long, lines: IntRange): Boolean

    /** `false` si lo que llegó ya no sirve. */
    fun showCodeLenses(docId: Long): Boolean

    /** Busca dónde más está el nombre bajo el cursor y espera a que contesten. Lo enseña [showOccurrences]. */
    fun fetchOccurrences(docId: Long): Boolean

    /** `false` si lo que llegó ya no sirve. */
    fun showOccurrences(docId: Long): Boolean

    /** Pide las pistas de alrededor de esas líneas y espera a que contesten. Las enseña [showInlayHints]. */
    fun fetchInlayHints(docId: Long, lines: IntRange): Boolean

    /** `false` si lo que llegó ya no sirve. */
    fun showInlayHints(docId: Long): Boolean

    /** Busca los colores del documento y espera a que contesten. Los enseña [showColors]. */
    fun fetchColors(docId: Long): Boolean

    /** `false` si lo que llegó ya no sirve. */
    fun showColors(docId: Long): Boolean

    /** Pide de qué clase es cada nombre del documento, y espera. Lo enseña [showSemanticTokens]. */
    fun fetchSemanticTokens(docId: Long): Boolean

    /** `false` si el texto ya es otro. */
    fun showSemanticTokens(docId: Long): Boolean

    /** El color cuya muestra se ve en esa celda. */
    fun colorAt(docId: Long, row: Int, cell: Int, wrapCols: Int): CoreColorSample?

    /** Cómo se puede escribir [argb] en el sitio de [color]. Espera a que contesten. `null` si ya no está ahí. */
    fun colorForms(docId: Long, color: CoreColor, argb: Int): CoreColorForms?

    /** Escribe [text], que es [argb], en el sitio de [color]. Devuelve lo que queda, o `null` si ya no está ahí. */
    fun writeColor(docId: Long, color: CoreColor, text: String, argb: Int): CoreColor?

    /** El documento vuelve a estar a la vista: lo que se contó en otros pudo cambiar. */
    fun documentSeenAgain(docId: Long)
    fun runCodeLens(docId: Long, lens: Long): CoreLensOutcome?

    /** Si lo que se acaba de teclear pide enseñar los parámetros de la llamada. */
    fun signatureOpens(docId: Long, typed: String): Boolean
    fun lspSignatureHelp(docId: Long): CoreSignatureHelp?
    fun lspActiveServers(): List<CoreLspServerStatus>
    fun lspEvictIdle(maxIdleSecs: Long)
    fun lspShutdownAll()

    fun toggleBreakpoint(path: String, line0Based: Int): List<Int>
    fun listAllBreakpoints(): List<CoreDapBreakpoint>
    fun clearBreakpoints(path: String? = null)
    fun dapStartSession(languageId: String, programPath: String, cwd: String, args: List<String>): CoreDapSnapshot
    fun dapSnapshot(): CoreDapSnapshot
    fun dapAction(action: CoreDapAction): CoreDapSnapshot
    fun dapSelectFrame(frameId: Long): CoreDapSnapshot
    fun dapEvaluate(expression: String): String

    fun listIconThemes(): List<String>

    /** Los idiomas en los que se puede ver ValCode. */
    fun displayLanguages(): List<CoreDisplayLanguage>

    /** Pone los textos del núcleo en ese idioma, o en inglés si no lo hay, y devuelve los de la interfaz. */
    fun setDisplayLanguage(tag: String): CoreDisplayTexts

    /** Cómo se dice en inglés cada texto de la interfaz. */
    fun englishTexts(): Map<String, String> = emptyMap()
    fun setIconTheme(name: String): String
    /** Con [languageId] vacío lo deduce del nombre. */
    fun resolveFileIcon(name: String, isDir: Boolean, isExpanded: Boolean, languageId: String): CoreFileIcon?

    fun loadWasmPlugins(storageDir: String): List<CoreWasmPlugin>
    fun installWasmPlugin(wasmPath: String, storageDir: String): CoreWasmPlugin
    fun uninstallWasmPlugin(storageDir: String, pluginId: String): List<CoreWasmPlugin>
    fun runWasmPluginOnDocument(docId: Long, pluginId: String, commandId: String): CoreWasmExecResult
}

class NativeValCodeCoreClient(
    private val engine: ValCodeEngine = ValCodeEngine(),
) : ValCodeCoreClient, CoreExtensionHost {

    override fun trustExtension(storageDir: String, slug: String, isTrusted: Boolean): List<CoreInstalledExtension> =
        engine.trustExtension(storageDir, slug, isTrusted).map { it.toCore() }

    override fun extensionsStart(storageDir: String, project: String?): CoreExtensionHostState = engine.extensionsStart(storageDir, project).toCore()

    override fun extensionsStop() = engine.extensionsStop()

    override fun extensionsWatch(shown: List<Long>, focused: Long?) = engine.extensionsWatch(shown.map { it.toULong() }, focused?.toULong())

    override fun extensionsWait(seen: Long, timeoutMs: Int): Long = engine.extensionsWait(seen.toULong(), timeoutMs.toUInt()).toLong()

    override fun extensionsTake(): List<CoreExtensionErrand> = engine.extensionsTake().map { it.toCore() }

    override fun extensionsBoard(): CoreExtensionBoard = engine.extensionsBoard().toCore()

    override fun extensionOutput(channel: String): String = engine.extensionOutput(channel)

    override fun extensionRun(call: CoreExtensionCall) = engine.extensionRun(call.toDto())

    override fun extensionAnswer(id: Long, answer: CoreExtensionAnswer) = engine.extensionAnswer(id.toULong(), answer.toDto())

    override fun extensionPickEvent(id: Long, event: CoreExtensionPickEvent) = engine.extensionPickEvent(id.toULong(), event.toDto())

    override fun extensionCancel(taskId: Long) = engine.extensionCancel(taskId.toULong())

    override fun extensionTerminalClosed(id: Long) = engine.extensionTerminalClosed(id.toULong())

    override fun extensionMenu(menu: String, place: CoreExtensionPlace): List<CoreExtensionMenuItem> =
        engine.extensionMenu(menu, place.toDto()).map { it.toCore() }

    override fun extensionKeys(): List<String> = engine.extensionKeys()

    override fun extensionKey(keys: String, place: CoreExtensionPlace): CoreExtensionKeyAnswer =
        engine.extensionKey(keys, place.toDto()).toCore()

    override fun extensionViews(): List<CoreViewContainer> = engine.extensionViews().map { it.toCore() }

    override fun extensionTree(view: String, known: Long?): CoreViewTree? = engine.extensionTree(view, known?.toULong())?.toCore()

    override fun extensionWelcome(view: String): List<CoreWelcomeLine> = engine.extensionWelcome(view).map { it.toCore() }

    override fun extensionViewEvent(view: String, event: CoreViewEvent) = engine.extensionViewEvent(view, event.toDto())

    override fun extensionImage(path: String): ByteArray? = engine.extensionImage(path)

    override fun webviewFrame(id: Long): CoreWebviewFrame? = engine.webviewFrame(id.toULong())?.toCore()

    override fun webviewAnswer(id: Long, url: String, key: String): CoreWebviewAnswer? = engine.webviewAnswer(id.toULong(), url, key)?.toCore()

    override fun webviewLookScript(): String = engine.webviewLookScript()

    override fun webviewCommand(id: Long, uri: String): CoreExtensionCall? = engine.webviewCommand(id.toULong(), uri)?.toCore()

    override fun webviewEvent(id: Long, event: CoreWebviewEvent) = engine.webviewEvent(id.toULong(), event.toDto())

    override fun engineInfo(): CoreEngineInfo = engine.engineInfo().toCore()
    override fun loadTheme(name: String): CoreTheme = engine.loadBuiltinTheme(name).toCore()
    override fun listThemes(): List<String> = engine.listThemes()
    override fun setTheme(name: String): CoreTheme = engine.setTheme(name).toCore()

    override fun importVsixFile(vsixPath: String, storageDir: String): CoreInstalledExtension =
        engine.importVsixFile(vsixPath, storageDir).toCore()

    override fun loadInstalledExtensions(storageDir: String): List<CoreInstalledExtension> =
        engine.loadInstalledExtensions(storageDir).map { it.toCore() }

    override fun uninstallExtension(storageDir: String, slug: String): List<CoreInstalledExtension> =
        engine.uninstallExtension(storageDir, slug).map { it.toCore() }

    override fun describeExtension(manifest: String, strings: List<String>): CoreExtensionDetails =
        engine.describeExtension(manifest, strings).run {
            CoreExtensionDetails(
                license = license,
                repository = repository,
                homepage = homepage,
                bugs = bugs,
                categories = categories,
                hasCode = hasCode,
                contributions = contributions.map { group ->
                    val items = group.items.map { CoreContributionItem(it.name, it.description, it.detail) }
                    CoreContribution(group.point, group.works, items)
                },
            )
        }

    override fun parseMarkdown(text: String): List<CoreMarkdownBlock> = engine.parseMarkdown(text).map { it.toCore() }

    override fun openMarkdownPreview(docId: Long?, path: String?, known: Long?): CoreMarkdownPreview? =
        engine.openMarkdownPreview(docId?.toULong(), path, known?.toULong())?.let { preview ->
            CoreMarkdownPreview(
                id = preview.id.toLong(),
                lines = preview.lines.map { it.toInt() },
                // Con dos iguales manda el primero, como en un navegador.
                anchors = preview.anchors.asReversed().associate { it.name to it.block.toInt() },
            )
        }

    override fun markdownPreviewBlocks(id: Long, first: Int, count: Int): List<CoreMarkdownBlock> =
        engine.markdownPreviewBlocks(id.toULong(), first.toUInt(), count.toUInt()).map { it.toCore() }

    override fun closeMarkdownPreview(id: Long) = engine.closeMarkdownPreview(id.toULong())
    override fun hasPreview(path: String): Boolean = engine.hasPreview(path)
    override fun readProjectFile(path: String, maxBytes: Long): ByteArray = engine.readProjectFile(path, maxBytes.toULong())

    override fun listLanguages(): List<CoreLanguage> = engine.listLanguages().map { it.toCore() }
    override fun detectLanguage(filename: String, firstLine: String?): String =
        engine.detectLanguage(filename, firstLine)

    override fun probeBuffer(sampleText: String): CoreBufferProbe =
        engine.probeBuffer(sampleText).toCore()

    override fun openFile(path: String): CoreDocumentMeta = engine.openFile(path).toCore()
    override fun openScratch(name: String, content: String, languageHint: String?): CoreDocumentMeta =
        engine.openScratch(name, content, languageHint).toCore()

    override fun getDocumentMeta(docId: Long): CoreDocumentMeta =
        engine.getDocumentMeta(docId.toULong()).toCore()

    override fun saveDocument(docId: Long): CoreDocumentMeta =
        engine.saveDocument(docId.toULong()).toCore()

    override fun saveDocumentAs(docId: Long, path: String): CoreDocumentMeta =
        engine.saveDocumentAs(docId.toULong(), path).toCore()

    override fun overwriteDocument(docId: Long): CoreDocumentMeta =
        engine.overwriteDocument(docId.toULong()).toCore()

    override fun refreshDocument(docId: Long, discardChanges: Boolean): CoreDocumentRefresh =
        engine.refreshDocument(docId.toULong(), discardChanges).let {
            CoreDocumentRefresh(
                meta = it.meta.toCore(),
                outcome = when (it.outcome) {
                    RefreshOutcome.UNCHANGED -> CoreRefreshOutcome.UNCHANGED
                    RefreshOutcome.RELOADED -> CoreRefreshOutcome.RELOADED
                    RefreshOutcome.CONFLICT -> CoreRefreshOutcome.CONFLICT
                },
            )
        }

    override fun termuxSaveDocumentAs(docId: Long, remotePath: String): CoreDocumentMeta =
        engine.termuxSaveDocumentAs(docId.toULong(), remotePath).toCore()

    override fun backupDocument(docId: Long, targetPath: String): CoreDocumentBackup =
        engine.backupDocument(docId.toULong(), targetPath).let {
            CoreDocumentBackup(
                textRevision = it.textRevision.toLong(),
                isRemote = it.isRemote,
                diskMtimeNs = it.diskMtimeNs?.toLong(),
            )
        }

    override fun restoreDocument(
        title: String,
        path: String?,
        backupPath: String,
        languageId: String?,
        isRemote: Boolean,
        diskMtimeNs: Long?,
    ): CoreDocumentMeta = engine.restoreDocument(
        title,
        path,
        backupPath,
        languageId,
        isRemote,
        diskMtimeNs?.toULong(),
    ).toCore()

    override fun markDocumentSaved(docId: Long, textRevision: Long): CoreDocumentMeta =
        engine.markDocumentSaved(docId.toULong(), textRevision.toULong()).toCore()

    override fun closeDocument(docId: Long): Boolean = engine.closeDocument(docId.toULong())

    override fun applyAction(docId: Long, action: CoreEditorAction): Long =
        engine.applyAction(docId.toULong(), action.toRust()).toLong()

    override fun cutSelectionOrLine(docId: Long, timestampMs: Long): String =
        engine.cutSelectionOrLine(docId.toULong(), timestampMs.toULong())

    override fun documentOutline(docId: Long): CoreOutline =
        engine.documentOutline(docId.toULong()).let { found -> CoreOutline(found.items.map { it.toCore() }, found.needsServer) }

    override fun outlineFromServer(docId: Long): List<CoreOutlineItem>? =
        engine.outlineFromServer(docId.toULong())?.map { it.toCore() }

    override fun getViewportFrame(query: CoreViewportQuery): CoreViewportFrame =
        engine.getViewportFrame(query.toRust()).toCore()

    override fun textPositionAt(docId: Long, row: Int, cell: Int, wrapCols: Int): CoreTextPosition =
        engine.textPositionAt(docId.toULong(), row.toUInt(), cell.toUInt(), wrapCols.toUInt()).toCore()

    override fun rowOfPosition(docId: Long, line: Int, colUtf16: Int, wrapCols: Int): Int =
        engine.rowOfPosition(docId.toULong(), line.toUInt(), colUtf16.toUInt(), wrapCols.toUInt()).toInt()

    override fun getSelectedText(docId: Long): String = engine.getSelectedText(docId.toULong())

    override fun getSearchSeed(docId: Long): String? = engine.getSearchSeed(docId.toULong())

    override fun getTextAroundCursor(docId: Long, maxUtf16: Int): CoreTextAroundCursor =
        engine.getTextAroundCursor(docId.toULong(), maxUtf16.toUInt()).toCore()

    override fun findInDocument(docId: Long, query: CoreFindQuery, move: CoreFindMove): CoreFindStatus =
        engine.findInDocument(docId.toULong(), query.toRust(), move.toRust()).toCore()

    override fun replaceInDocument(
        docId: Long,
        query: CoreFindQuery,
        replacement: String,
        replaceAll: Boolean,
        timestampMs: Long,
    ): Int = engine.replaceInDocument(
        docId.toULong(),
        query.toRust(),
        replacement,
        replaceAll,
        timestampMs.toULong(),
    ).toInt()

    override fun listDirectory(path: String, showHidden: Boolean): List<CoreDirEntry> =
        engine.listDirectory(path, showHidden).map { it.toCore() }

    override fun createFile(path: String) = engine.createFile(path)
    override fun createDir(path: String) = engine.createDir(path)
    override fun renamePath(from: String, to: String): List<CoreDocumentMeta> =
        engine.renamePath(from, to).map { it.toCore() }
    override fun deletePath(path: String) = engine.deletePath(path)

    override fun quickOpenLoad(workspaceRoot: String, useTermux: Boolean): Int =
        engine.quickOpenLoad(workspaceRoot, useTermux).toInt()

    override fun quickOpenSearch(query: String, maxResults: Int): List<CoreQuickOpenMatch> =
        engine.quickOpenSearch(query, maxResults.toUInt()).map { it.toCore() }

    override fun loadSettings(globalPath: String?, workspaceRoot: String?, inTermux: Boolean): CoreEditorSettings =
        engine.loadSettings(globalPath, workspaceRoot, inTermux).toCore()

    override fun refreshSettings(): CoreEditorSettings? = engine.refreshSettings()?.toCore()

    override fun setSystemDark(isDark: Boolean): CoreEditorSettings? = engine.setSystemDark(isDark)?.toCore()

    override fun createWorkspaceSettings(): String = engine.createWorkspaceSettings()

    override fun updateSettings(settings: CoreEditorSettings): CoreEditorSettings =
        engine.updateSettings(settings.toRust()).toCore()

    override fun listSettings(): List<CoreSetting> = engine.listSettings().map { dto ->
        CoreSetting(
            key = dto.key,
            group = dto.group,
            description = dto.description,
            kind = when (val kind = dto.kind) {
                SettingKindDto.Toggle -> CoreSettingKind.Toggle
                is SettingKindDto.Number -> CoreSettingKind.Number(kind.min, kind.max, kind.isInteger)
                SettingKindDto.Text -> CoreSettingKind.Text
                SettingKindDto.Patterns -> CoreSettingKind.Patterns
                SettingKindDto.Json -> CoreSettingKind.Json
                is SettingKindDto.Choice ->
                    CoreSettingKind.Choice(kind.options.map { CoreSettingOption(it.value, it.description) })
            },
            defaultValue = dto.defaultValue.toCore(),
            userValue = dto.userValue?.toCore(),
            workspaceValue = dto.workspaceValue?.toCore(),
            section = dto.section,
            extensionId = dto.extensionId,
            deprecation = dto.deprecation,
        )
    }

    override fun settingsProblem(): CoreSettingsProblem? = engine.settingsProblem()?.let {
        CoreSettingsProblem(it.path, it.inWorkspace, it.line.toInt(), it.colUtf16.toInt(), it.message)
    }

    override fun listSnippetFiles(): List<CoreSnippetFile> =
        engine.listSnippetFiles().map { CoreSnippetFile(it.label, it.detail, it.path, it.languageId) }

    override fun createSnippetFile(languageId: String, name: String, inWorkspace: Boolean): String =
        engine.createSnippetFile(languageId, name, inWorkspace)

    override fun checkDocument(docId: Long): Boolean = engine.checkDocument(docId.toULong())

    override fun changeSetting(key: String, value: CoreSettingValue?, inWorkspace: Boolean): CoreEditorSettings =
        engine.changeSetting(key, value?.toRust(), inWorkspace).toCore()

    override fun termuxGenerateSessionHex(): String = engine.termuxGenerateSessionHex()

    override fun termuxConnectAgent(port: Int, sessionHex: String): CoreAgentStatus =
        engine.termuxConnectAgent(port.toUShort(), sessionHex).toCore()

    override fun termuxDisconnectAgent(shutdownRemote: Boolean) =
        engine.termuxDisconnectAgent(shutdownRemote)

    override fun termuxGetStatus(): CoreAgentStatus = engine.termuxGetStatus().toCore()

    override fun termuxPingAgent(): CoreAgentStatus = engine.termuxPingAgent().toCore()

    override fun termuxPingAgentTimeout(timeoutMs: Int): CoreAgentStatus =
        engine.termuxPingAgentTimeout(timeoutMs.coerceAtLeast(100).toUInt()).toCore()

    override fun termuxReconnectAgent(): CoreAgentReconnect {
        val dto = engine.termuxReconnectAgent()
        return CoreAgentReconnect(
            status = dto.status.toCore(),
            resumedChannels = dto.resumedChannels.map { it.toInt() },
            channelsWithGap = dto.channelsWithGap.map { it.toInt() },
            lostChannels = dto.lostChannels.map { it.toInt() },
        )
    }

    override fun termuxHasResumableSession(): Boolean = engine.termuxHasResumableSession()

    override fun termuxListDirectory(path: String, showHidden: Boolean): List<CoreDirEntry> =
        engine.termuxListDirectory(path, showHidden).map { it.toCore() }

    override fun termuxOpenFile(remotePath: String): CoreDocumentMeta =
        engine.termuxOpenFile(remotePath).toCore()

    override fun termuxWhichTools(binaries: List<String>): List<CoreTermuxToolCheck> =
        engine.termuxWhichTools(binaries).map { it.toCore() }

    override fun terminalOpenLocal(home: String, tmpDir: String, cwd: String?, cols: Int, rows: Int): CorePtySession =
        engine.terminalOpenLocal(home, tmpDir, cwd, cols.toUShort(), rows.toUShort()).toCore()

    override fun ptySpawnShell(cwd: String?, cols: Int, rows: Int): CorePtySession =
        engine.ptySpawnShell(cwd, cols.toUShort(), rows.toUShort()).toCore()

    override fun ptyWrite(channelId: Int, data: ByteArray) =
        engine.ptyWrite(channelId.toUInt(), data)

    override fun ptyResize(channelId: Int, cols: Int, rows: Int) =
        engine.ptyResize(channelId.toUInt(), cols.toUShort(), rows.toUShort())

    override fun ptyClose(channelId: Int) =
        engine.ptyClose(channelId.toUInt())

    override fun terminalPoll(channelId: Int): CoreTerminalStatus =
        engine.terminalPoll(channelId.toUInt()).let { CoreTerminalStatus(it.revision.toLong(), it.closed, it.exitCode, it.hasOutput) }

    override fun terminalFrame(channelId: Int, seenRevision: Long): CoreTerminalFrame =
        engine.terminalFrame(channelId.toUInt(), seenRevision.toULong()).toCore()

    override fun terminalPrint(channelId: Int, text: String) =
        engine.terminalPrint(channelId.toUInt(), text)

    override fun terminalClear(channelId: Int) =
        engine.terminalClear(channelId.toUInt())

    override fun ptyOutputGeneration(): Long = engine.ptyOutputGeneration().toLong()

    override fun ptyWaitOutput(seenGeneration: Long, timeoutMs: Int): Long =
        engine.ptyWaitOutput(seenGeneration.toULong(), timeoutMs.coerceAtLeast(0).toUInt()).toLong()

    override fun ptyWakeWaiters() = engine.ptyWakeWaiters()

    override fun setDocumentLanguage(docId: Long, languageId: String): CoreDocumentMeta =
        engine.setDocumentLanguage(docId.toULong(), languageId).toCore()

    override fun cursorPosition(docId: Long): CoreTextPosition? = engine.cursorPosition(docId.toULong())?.toCore()

    override fun jumpToLocation(docId: Long, line: Int, colUtf16: Int): Long =
        engine.jumpToLocation(docId.toULong(), line.coerceAtLeast(0).toUInt(), colUtf16.coerceAtLeast(0).toUInt()).toLong()

    override fun termuxCreateFile(remotePath: String) = engine.termuxCreateFile(remotePath)
    override fun termuxCreateDir(remotePath: String) = engine.termuxCreateDir(remotePath)
    override fun termuxRenamePath(from: String, to: String): List<CoreDocumentMeta> =
        engine.termuxRenamePath(from, to).map { it.toCore() }
    override fun termuxDeletePath(remotePath: String, recursive: Boolean) =
        engine.termuxDeletePath(remotePath, recursive)

    override fun workspaceSearch(
        root: String,
        query: String,
        caseSensitive: Boolean,
        maxResults: Int,
        useTermux: Boolean,
    ): List<CoreWorkspaceSearchFile> =
        engine.workspaceSearch(root, query, caseSensitive, maxResults.coerceAtLeast(1).toUInt(), useTermux)
            .map { it.toCore() }

    override fun gitStatus(workspaceRoot: String): CoreGitStatus =
        engine.gitStatus(workspaceRoot).toCore()

    override fun gitBranches(workspaceRoot: String): List<CoreGitBranch> =
        engine.gitBranches(workspaceRoot).map {
            CoreGitBranch(it.name, it.isRemote, it.isCurrent, it.lastCommitSeconds, it.subject)
        }

    override fun gitRun(folder: String, action: CoreGitAction): CoreGitOutcome =
        engine.gitRun(folder, action.toDto()).let { CoreGitOutcome(it.kind.toCore(), it.message, it.command, it.folder) }

    override fun conflictCount(docId: Long): Int = engine.conflictCount(docId.toULong()).toInt()

    override fun filesWithConflicts(paths: List<String>): List<String> = engine.filesWithConflicts(paths)

    override fun openComparison(workspaceRoot: String, source: CoreCompareSource): CoreComparison =
        engine.openComparison(workspaceRoot, source.toDto()).toCore()

    override fun comparedRows(id: Long, firstRow: Int, count: Int, inline: Boolean): CoreComparedRows =
        engine.comparedRows(id.toULong(), firstRow.toUInt(), count.toUInt(), inline).let { found ->
            CoreComparedRows(found.rows.map { it.toCore() }, found.isHighlightPending)
        }

    override fun closeComparison(id: Long) = engine.closeComparison(id.toULong())

    override fun gitRefreshFileMarkers(docId: Long, workspaceRoot: String): Int =
        engine.gitRefreshFileMarkers(docId.toULong(), workspaceRoot).toInt()

    override fun suggest(docId: Long, trigger: CoreSuggestTrigger): CoreSuggestions? =
        engine.suggest(docId.toULong(), trigger.toRust())?.toCore()

    override fun suggestFromServer(docId: Long): CoreSuggestions? = engine.suggestFromServer(docId.toULong())?.toCore()

    override fun acceptSuggestion(docId: Long, index: Int, byEnter: Boolean, timestampMs: Long): CoreSuggestionOutcome =
        when (engine.acceptSuggestion(docId.toULong(), index.toUInt(), byEnter, timestampMs.toULong())) {
            SuggestionOutcome.REJECTED -> CoreSuggestionOutcome.REJECTED
            SuggestionOutcome.WRITTEN -> CoreSuggestionOutcome.WRITTEN
            SuggestionOutcome.NEEDS_SERVER -> CoreSuggestionOutcome.NEEDS_SERVER
        }

    override fun finishSuggestion(docId: Long): Boolean = engine.finishSuggestion(docId.toULong())

    override fun takeSuggestionCall(docId: Long): CoreExtensionCall? = engine.takeSuggestionCall(docId.toULong())?.toCore()

    override fun closeSuggestions(docId: Long) = engine.closeSuggestions(docId.toULong())

    override fun suggestionDetails(docId: Long, index: Int): CoreSuggestionDetails? =
        engine.suggestionDetails(docId.toULong(), index.toUInt())?.toCore()

    override fun resolveSuggestion(docId: Long, index: Int): CoreSuggestionDetails? =
        engine.resolveSuggestion(docId.toULong(), index.toUInt())?.toCore()

    override fun lspSyncDocument(docId: Long, workspaceRoot: String): Boolean =
        engine.lspSyncDocument(docId.toULong(), workspaceRoot)

    override fun lspWaitDiagnostics(seen: Long, timeoutMs: Int): Long =
        engine.lspWaitDiagnostics(seen.toULong(), timeoutMs.toUInt()).toLong()

    override fun lspCloseDocuments() = engine.lspCloseDocuments()

    override fun lspGetDiagnostics(): List<CoreLspDiagnostic> =
        engine.lspGetDiagnostics().map { it.toCore() }

    override fun lspHover(docId: Long, line: Int, colUtf16: Int): CoreLspHover? =
        engine.lspHover(docId.toULong(), line.coerceAtLeast(0).toUInt(), colUtf16.coerceAtLeast(0).toUInt())?.toCore()

    override fun lspGotoDefinition(docId: Long, line: Int, colUtf16: Int): CoreLspLocation? =
        engine.lspGotoDefinition(docId.toULong(), line.coerceAtLeast(0).toUInt(), colUtf16.coerceAtLeast(0).toUInt())?.toCore()

    override fun lspFormatDocument(docId: Long): Int =
        engine.lspFormatDocument(docId.toULong()).toInt()

    override fun formatsOnSave(docId: Long): Boolean = engine.formatsOnSave(docId.toULong())

    override fun formatBeforeSaving(docId: Long): Boolean = engine.formatBeforeSaving(docId.toULong())

    override fun lspReferences(docId: Long): List<CoreReference> = engine.lspReferences(docId.toULong()).map { it.toCore() }

    override fun fetchCodeLenses(docId: Long, lines: IntRange): Boolean =
        engine.fetchCodeLenses(docId.toULong(), lines.first.toUInt(), lines.last.toUInt())

    override fun showCodeLenses(docId: Long): Boolean = engine.showCodeLenses(docId.toULong())

    override fun fetchOccurrences(docId: Long): Boolean = engine.fetchOccurrences(docId.toULong())

    override fun showOccurrences(docId: Long): Boolean = engine.showOccurrences(docId.toULong())

    override fun fetchInlayHints(docId: Long, lines: IntRange): Boolean =
        engine.fetchInlayHints(docId.toULong(), lines.first.toUInt(), lines.last.toUInt())

    override fun showInlayHints(docId: Long): Boolean = engine.showInlayHints(docId.toULong())

    override fun fetchColors(docId: Long): Boolean = engine.fetchColors(docId.toULong())

    override fun showColors(docId: Long): Boolean = engine.showColors(docId.toULong())

    override fun fetchSemanticTokens(docId: Long): Boolean = engine.fetchSemanticTokens(docId.toULong())

    override fun showSemanticTokens(docId: Long): Boolean = engine.showSemanticTokens(docId.toULong())

    override fun colorAt(docId: Long, row: Int, cell: Int, wrapCols: Int): CoreColorSample? =
        engine.colorAt(docId.toULong(), row.toUInt(), cell.toUInt(), wrapCols.toUInt())
            ?.let { CoreColorSample(it.color.toCore(), it.row.toInt(), it.cell.toInt()) }

    override fun colorForms(docId: Long, color: CoreColor, argb: Int): CoreColorForms? =
        engine.colorForms(docId.toULong(), color.toDto(), argb.toUInt())
            ?.let { found -> CoreColorForms(found.forms.map { CoreColorForm(it.label, it.text) }, found.current.toInt()) }

    override fun writeColor(docId: Long, color: CoreColor, text: String, argb: Int): CoreColor? =
        engine.writeColor(docId.toULong(), color.toDto(), text, argb.toUInt())?.toCore()

    override fun documentSeenAgain(docId: Long) = engine.documentSeenAgain(docId.toULong())

    override fun runCodeLens(docId: Long, lens: Long): CoreLensOutcome? =
        when (val outcome = engine.runCodeLens(docId.toULong(), lens.toULong())) {
            is LensOutcomeDto.References -> CoreLensOutcome.References(outcome.places.map { it.toCore() })
            is LensOutcomeDto.Terminal -> CoreLensOutcome.Terminal(outcome.command, outcome.folder)
            is LensOutcomeDto.Extension -> CoreLensOutcome.Extension(outcome.call.toCore())
            is LensOutcomeDto.Changed -> CoreLensOutcome.Changed(outcome.change.toCore())
            null -> null
        }

    override fun lspRenameTarget(docId: Long): String = engine.lspRenameTarget(docId.toULong())

    override fun lspRename(docId: Long, newName: String): CoreWorkspaceChange = engine.lspRename(docId.toULong(), newName).toCore()

    override fun lspCodeActions(docId: Long, byHand: Boolean): List<CoreCodeAction> =
        engine.lspCodeActions(docId.toULong(), byHand).map { CoreCodeAction(it.title, it.kind, it.isPreferred) }

    override fun lspApplyCodeAction(docId: Long, index: Int): CoreWorkspaceChange =
        engine.lspApplyCodeAction(docId.toULong(), index.toUInt()).toCore()

    override fun signatureOpens(docId: Long, typed: String): Boolean = engine.signatureOpens(docId.toULong(), typed)

    override fun lspSignatureHelp(docId: Long): CoreSignatureHelp? = engine.lspSignatureHelp(docId.toULong())?.let { help ->
        val signatures = help.signatures.map { signature ->
            CoreSignature(
                label = signature.label,
                activeStart = signature.activeStart.toInt(),
                activeEnd = signature.activeEnd.toInt(),
                parameterDocumentation = signature.parameterDocumentation.map { it.toCore() },
                documentation = signature.documentation.map { it.toCore() },
            )
        }
        CoreSignatureHelp(signatures, help.active.toInt())
    }

    override fun lspActiveServers(): List<CoreLspServerStatus> =
        engine.lspActiveServers().map { it.toCore() }

    override fun lspEvictIdle(maxIdleSecs: Long) =
        engine.lspEvictIdle(maxIdleSecs.coerceAtLeast(0).toULong())

    override fun lspShutdownAll() =
        engine.lspShutdownAll()

    override fun toggleBreakpoint(path: String, line0Based: Int): List<Int> =
        engine.toggleBreakpoint(path, line0Based.coerceAtLeast(0).toUInt()).map { it.toInt() }

    override fun listAllBreakpoints(): List<CoreDapBreakpoint> =
        engine.listAllBreakpoints().map { it.toCore() }

    override fun clearBreakpoints(path: String?) =
        engine.clearBreakpoints(path)

    override fun dapStartSession(
        languageId: String,
        programPath: String,
        cwd: String,
        args: List<String>,
    ): CoreDapSnapshot =
        engine.dapStartSession(languageId, programPath, cwd, args).toCore()

    override fun dapSnapshot(): CoreDapSnapshot =
        engine.dapSnapshot().toCore()

    override fun dapAction(action: CoreDapAction): CoreDapSnapshot =
        engine.dapAction(action.toRust()).toCore()

    override fun dapSelectFrame(frameId: Long): CoreDapSnapshot =
        engine.dapSelectFrame(frameId).toCore()

    override fun dapEvaluate(expression: String): String =
        engine.dapEvaluate(expression)

    override fun listIconThemes(): List<String> = engine.listIconThemes()

    override fun displayLanguages(): List<CoreDisplayLanguage> = engine.displayLanguages().map { CoreDisplayLanguage(it.id, it.name) }

    override fun englishTexts(): Map<String, String> = engine.englishTexts()

    override fun setDisplayLanguage(tag: String): CoreDisplayTexts = engine.setDisplayLanguage(tag).let { CoreDisplayTexts(it.id, it.texts) }

    override fun setIconTheme(name: String): String = engine.setIconTheme(name)

    override fun resolveFileIcon(
        name: String,
        isDir: Boolean,
        isExpanded: Boolean,
        languageId: String,
    ): CoreFileIcon? = when (val icon = engine.resolveFileIcon(name, isDir, isExpanded, languageId)) {
        is FileIconDto.Image -> CoreFileIcon.Image(icon.path)
        is FileIconDto.Seti -> CoreFileIcon.Seti(icon.glyph, icon.argb.toInt())
        null -> null
    }

    override fun loadWasmPlugins(storageDir: String): List<CoreWasmPlugin> =
        engine.loadWasmPlugins(storageDir).map { it.toCore() }

    override fun installWasmPlugin(wasmPath: String, storageDir: String): CoreWasmPlugin =
        engine.installWasmPlugin(wasmPath, storageDir).toCore()

    override fun uninstallWasmPlugin(storageDir: String, pluginId: String): List<CoreWasmPlugin> =
        engine.uninstallWasmPlugin(storageDir, pluginId).map { it.toCore() }

    override fun runWasmPluginOnDocument(
        docId: Long,
        pluginId: String,
        commandId: String,
    ): CoreWasmExecResult =
        engine.runWasmPluginOnDocument(docId.toULong(), pluginId, commandId).toCore()
}

private fun AgentStatusDto.toCore(): CoreAgentStatus = CoreAgentStatus(
    connected = connected,
    port = port.toInt(),
    agentVersion = agentVersion,
    pid = pid.toInt(),
    home = home,
    prefix = prefix,
    shell = shell,
    arch = arch,
    ramMb = ramMb.toLong(),
    lastRttMs = lastRttMs.toLong(),
)

private fun PtySessionDto.toCore(): CorePtySession = CorePtySession(
    channelId = channelId.toInt(),
    pid = pid.toInt(),
    cwd = cwd,
)

private fun TerminalFrameDto.toCore(): CoreTerminalFrame = CoreTerminalFrame(
    revision = revision.toLong(),
    reset = reset,
    firstIndex = firstIndex.toLong(),
    lineCount = lineCount.toInt(),
    lines = lines.map { it.toCore() },
    cursorIndex = cursorIndex.toLong(),
    cursorCol = cursorCol.toInt(),
    cursorVisible = cursorVisible,
    alternateScreen = alternateScreen,
    applicationCursorKeys = applicationCursorKeys,
    bracketedPaste = bracketedPaste,
)

private fun TerminalLineDto.toCore(): CoreTerminalLine = CoreTerminalLine(
    index = index.toLong(),
    spans = spans.map { span ->
        CoreTerminalSpan(
            text = span.text,
            fgArgb = span.fgArgb.toInt(),
            bgArgb = span.bgArgb.toInt(),
            style = span.style.toInt(),
            columns = span.columns.toInt(),
            isCluster = span.isCluster,
        )
    },
)

private fun TermuxToolCheckDto.toCore(): CoreTermuxToolCheck = CoreTermuxToolCheck(
    name = name,
    path = path,
)

private fun EngineInfo.toCore(): CoreEngineInfo = CoreEngineInfo(
    coreVersion = coreVersion,
    targetArch = targetArch,
    builtinLanguagesCount = builtinLanguagesCount.toInt(),
    treeSitterCount = treeSitterCount.toInt(),
    textmateCount = textmateCount.toInt(),
)

private fun LanguageSummary.toCore(): CoreLanguage = CoreLanguage(
    id = id,
    name = name,
    tier = tier,
    primaryExtension = primaryExtension,
    lspCommand = lspCommand,
    termuxInstall = termuxInstall,
    dapCommand = dapCommand,
    dapInstall = dapInstall,
)

private fun BufferProbeResult.toCore(): CoreBufferProbe = CoreBufferProbe(
    lineCount = lineCount.toInt(),
    utf8Bytes = utf8Bytes.toInt(),
    utf16Units = utf16Units.toInt(),
    firstLineVisualCols = firstLineVisualCols.toInt(),
    firstLineGraphemes = firstLineGraphemes.toInt(),
    lineEnding = lineEnding,
)

private fun DocumentMeta.toCore(): CoreDocumentMeta = CoreDocumentMeta(
    docId = docId.toLong(),
    title = title,
    path = path,
    languageId = languageId,
    isDirty = isDirty,
    totalLines = totalLines.toInt(),
    lineEnding = lineEnding,
    tabSize = tabSize.toInt(),
    insertSpaces = insertSpaces,
    wordWrap = wordWrap,
    minimap = minimap,
    stickyScroll = stickyScroll,
    hasPreview = hasPreview,
)

private fun CoreViewportQuery.toRust(): ViewportQuery = ViewportQuery(
    docId = docId.toULong(),
    firstRow = firstRow.coerceAtLeast(0).toUInt(),
    visibleRows = visibleRows.coerceAtLeast(1).toUInt(),
    firstVisualCol = firstVisualCol.coerceAtLeast(0).toUInt(),
    maxVisualCols = maxVisualCols.coerceAtLeast(1).toUInt(),
    wrapCols = wrapCols.coerceAtLeast(0).toUInt(),
    find = find?.toRust(),
    overview = overview?.let { OverviewQuery(it.heightPx.toUInt(), it.lineHeightPx, it.minMarkPx.toUInt(), it.knownMarks.toULong(), it.minimapRowPx) },
)

private fun CoreFindQuery.toRust(): FindQueryDto = FindQueryDto(
    text = text,
    caseSensitive = caseSensitive,
    wholeWord = wholeWord,
    regex = regex,
)

private fun CoreFindMove.toRust(): FindMove = when (this) {
    CoreFindMove.NEAREST -> FindMove.NEAREST
    CoreFindMove.NEXT -> FindMove.NEXT
    CoreFindMove.PREVIOUS -> FindMove.PREVIOUS
}

private fun FindStatusDto.toCore(): CoreFindStatus = CoreFindStatus(
    current = current.toInt(),
    total = total.toInt(),
    invalid = invalid,
)

private fun StyledSpan.toCore(): CoreStyledSpan = CoreStyledSpan(
    startColUtf16 = startColUtf16.toInt(),
    endColUtf16 = endColUtf16.toInt(),
    fgArgb = fgArgb.toInt(),
    bgArgb = bgArgb.toInt(),
    styleFlags = styleFlags.toInt(),
)

private fun RenderedLine.toCore(): CoreRenderedLine = CoreRenderedLine(
    row = row.toInt(),
    lineNumber = lineNumber.toInt(),
    isContinuation = isContinuation,
    text = text,
    startColUtf16 = startColUtf16.toInt(),
    textCell = textCell.toInt(),
    originCell = originCell,
    hasComplexScripts = hasComplexScripts,
    spans = spans.map { it.toCore() },
    gitMarker = gitMarker.toInt(),
    foldState = foldState.toInt(),
    foldMarkerCell = foldMarkerCell?.toInt(),
    hasBreakpoint = hasBreakpoint,
    indentGuidesCols = indentGuidesCols.map { it.toInt() },
)

private fun CursorVisual.toCore(): CoreCursorVisual = CoreCursorVisual(
    row = row.toInt(),
    cell = cell.toInt(),
)

private fun CellRect.toCore(): CoreCellRect = CoreCellRect(
    row = row.toInt(),
    startCell = startCell.toInt(),
    endCell = endCell.toInt(),
)

private fun SelectionEnd.toCore(): CoreSelectionEnd = CoreSelectionEnd(
    line = line.toInt(),
    colUtf16 = colUtf16.toInt(),
    row = row.toInt(),
    cell = cell.toInt(),
)

private fun TextPosition.toCore(): CoreTextPosition = CoreTextPosition(
    line = line.toInt(),
    visualCol = visualCol.toInt(),
    colUtf16 = colUtf16.toInt(),
)

private fun OverviewDto.toCore(): CoreOverview = CoreOverview(
    marksId = marksId.toLong(),
    marks = marks?.map { CoreOverviewMark(it.lanes.toInt(), it.top.toInt(), it.bottom.toInt(), it.argb.toInt()) },
    minimapFirstRow = minimapFirstRow.toInt(),
    minimap = CoreMinimap(minimap),
    isMinimapStale = isMinimapStale,
)

private fun DiagnosticSpanDto.toCore(): CoreDiagnosticSpan = CoreDiagnosticSpan(
    rect = rect.toCore(),
    severity = severity.toInt(),
)

private fun LspDiagnosticDto.toCore(): CoreLspDiagnostic = CoreLspDiagnostic(
    path = path,
    line = line.toInt(),
    startColUtf16 = startColUtf16.toInt(),
    endLine = endLine.toInt(),
    endColUtf16 = endColUtf16.toInt(),
    severity = severity.toInt(),
    message = message,
    source = source,
)

private fun CoreSuggestTrigger.toRust(): SuggestTrigger = when (this) {
    is CoreSuggestTrigger.Typed -> SuggestTrigger.Typed(text)
    CoreSuggestTrigger.Invoked -> SuggestTrigger.Invoked
    CoreSuggestTrigger.Moved -> SuggestTrigger.Moved
    CoreSuggestTrigger.SnippetStop -> SuggestTrigger.SnippetStop
}

private fun SuggestionDetailsDto.toCore(): CoreSuggestionDetails =
    CoreSuggestionDetails(detail, documentation.map { it.toCore() })

private fun SuggestionsDto.toCore(): CoreSuggestions = CoreSuggestions(
    items = items.map {
        CoreSuggestion(it.label, it.icon, it.signature, it.note, it.detail, it.matchesUtf16.map(UInt::toInt), it.isDeprecated, it.hasDetails, it.needsServer)
    },
    selected = selected.toInt(),
    wordCells = wordCells.toInt(),
    needsServer = needsServer,
)

private fun LspHoverDto.toCore(): CoreLspHover = CoreLspHover(markdown = markdown)

internal fun ReferenceDto.toCore() =
    CoreReference(path, relativePath, line.toInt(), colUtf16.toInt(), preview, nameStart.toInt(), nameEnd.toInt())

private fun WorkspaceChangeDto.toCore() = CoreWorkspaceChange(files.toInt(), changes.toInt(), documents.map { it.toLong() }, then?.toCore())

private fun LspLocationDto.toCore(): CoreLspLocation = CoreLspLocation(
    path = path,
    line = line.toInt(),
    colUtf16 = colUtf16.toInt(),
)

private fun LspServerStatusDto.toCore(): CoreLspServerStatus = CoreLspServerStatus(
    languageId = languageId,
    command = command,
    rootPath = rootPath,
    running = running,
    diagnosticCount = diagnosticCount.toInt(),
)

private fun WorkspaceSearchHitDto.toCore(): CoreWorkspaceSearchHit = CoreWorkspaceSearchHit(
    lineNumber = lineNumber.toInt(),
    lineText = lineText,
)

private fun WorkspaceSearchFileDto.toCore(): CoreWorkspaceSearchFile = CoreWorkspaceSearchFile(
    path = path,
    relativePath = relativePath,
    matches = matches.map { it.toCore() },
)

private fun GitFileChangeDto.toCore(): CoreGitFileChange = CoreGitFileChange(
    relPath = relPath,
    fullPath = fullPath,
    statusCode = statusCode,
    originalPath = originalPath,
)

private fun CoreGitFileChange.toDto() = GitFileChangeDto(relPath, fullPath, statusCode, originalPath)

private fun GitAvailabilityDto.toCore(): CoreGitAvailability = when (this) {
    GitAvailabilityDto.READY -> CoreGitAvailability.READY
    GitAvailabilityDto.NO_REPOSITORY -> CoreGitAvailability.NO_REPOSITORY
    GitAvailabilityDto.UNTRUSTED -> CoreGitAvailability.UNTRUSTED
    GitAvailabilityDto.NOT_INSTALLED -> CoreGitAvailability.NOT_INSTALLED
    GitAvailabilityDto.OUT_OF_REACH -> CoreGitAvailability.OUT_OF_REACH
    GitAvailabilityDto.UNREACHABLE -> CoreGitAvailability.UNREACHABLE
}

private fun GitOutcomeKindDto.toCore(): CoreGitOutcomeKind = when (this) {
    GitOutcomeKindDto.DONE -> CoreGitOutcomeKind.DONE
    GitOutcomeKindDto.FAILED -> CoreGitOutcomeKind.FAILED
    GitOutcomeKindDto.NEEDS_LOGIN -> CoreGitOutcomeKind.NEEDS_LOGIN
    GitOutcomeKindDto.NEEDS_IDENTITY -> CoreGitOutcomeKind.NEEDS_IDENTITY
    GitOutcomeKindDto.NEEDS_REMOTE -> CoreGitOutcomeKind.NEEDS_REMOTE
    GitOutcomeKindDto.CONFLICTS -> CoreGitOutcomeKind.CONFLICTS
}

private fun CoreGitAction.toDto(): GitActionDto = when (this) {
    CoreGitAction.Init -> GitActionDto.Init
    CoreGitAction.TrustFolder -> GitActionDto.TrustFolder
    is CoreGitAction.Clone -> GitActionDto.Clone(url)
    is CoreGitAction.Stage -> GitActionDto.Stage(paths)
    CoreGitAction.StageAll -> GitActionDto.StageAll
    is CoreGitAction.Unstage -> GitActionDto.Unstage(paths)
    CoreGitAction.UnstageAll -> GitActionDto.UnstageAll
    is CoreGitAction.Discard -> GitActionDto.Discard(paths)
    is CoreGitAction.DeleteNew -> GitActionDto.DeleteNew(paths)
    is CoreGitAction.Commit -> GitActionDto.Commit(message, everything)
    is CoreGitAction.SetIdentity -> GitActionDto.SetIdentity(name, email)
    is CoreGitAction.AddRemote -> GitActionDto.AddRemote(url)
    CoreGitAction.Fetch -> GitActionDto.Fetch
    CoreGitAction.Pull -> GitActionDto.Pull
    CoreGitAction.Push -> GitActionDto.Push
    CoreGitAction.Sync -> GitActionDto.Sync
    CoreGitAction.Publish -> GitActionDto.Publish
    is CoreGitAction.Switch -> GitActionDto.Switch(branch, isRemote)
    is CoreGitAction.CreateBranch -> GitActionDto.CreateBranch(name)
    is CoreGitAction.Merge -> GitActionDto.Merge(branch)
    CoreGitAction.AbortMerge -> GitActionDto.AbortMerge
}

private fun CoreCompareSource.toDto(): CompareSourceDto = when (this) {
    is CoreCompareSource.Staged -> CompareSourceDto.Staged(change.toDto())
    is CoreCompareSource.Unstaged -> CompareSourceDto.Unstaged(change.toDto())
    is CoreCompareSource.Disk -> CompareSourceDto.Disk(docId.toULong())
    is CoreCompareSource.Conflicts -> CompareSourceDto.Conflicts(docId.toULong())
}

private fun ComparisonDto.toCore(): CoreComparison = CoreComparison(
    id = id.toLong(),
    leftTitle = leftTitle,
    rightTitle = rightTitle,
    splitRows = splitRows.toInt(),
    inlineRows = inlineRows.toInt(),
    splitChanges = splitChanges.map { it.toInt() },
    inlineChanges = inlineChanges.map { it.toInt() },
    added = added.toInt(),
    removed = removed.toInt(),
)

private fun ComparedTextDto.toCore(): CoreComparedText = CoreComparedText(
    text = text,
    spans = spans.map { it.toCore() },
    changed = changed.map { it.startUtf16.toInt() until it.endUtf16.toInt() },
)

private fun ComparedRowDto.toCore(): CoreComparedRow = CoreComparedRow(
    isChanged = isChanged,
    leftLine = leftLine?.toInt(),
    rightLine = rightLine?.toInt(),
    left = left?.toCore(),
    right = right?.toCore(),
)

private fun GitStatusDto.toCore(): CoreGitStatus = CoreGitStatus(
    availability = availability.toCore(),
    branch = branch,
    ahead = ahead.toInt(),
    behind = behind.toInt(),
    staged = staged.map { it.toCore() },
    unstaged = unstaged.map { it.toCore() },
    untracked = untracked.map { it.toCore() },
    ignored = ignored,
    upstream = upstream,
    hasCommits = hasCommits,
    mergeMessage = mergeMessage,
)

private fun StickyLineDto.toCore(): CoreStickyLine = CoreStickyLine(
    lineNumber = lineNumber.toInt(),
    text = text,
    spans = spans.map { it.toCore() },
)

private fun OutlineItemDto.toCore(): CoreOutlineItem = CoreOutlineItem(
    name = name,
    detail = detail,
    icon = icon,
    depth = depth.toInt(),
    startLine = startLine.toInt(),
    endLine = endLine.toInt(),
    line = line.toInt(),
    colUtf16 = colUtf16.toInt(),
    isDeprecated = isDeprecated,
)

private fun ViewportFrame.toCore(): CoreViewportFrame = CoreViewportFrame(
    docVersion = docVersion.toLong(),
    totalLines = totalLines.toInt(),
    totalRows = totalRows.toInt(),
    maxLineCols = maxLineCols.toInt(),
    primaryLine = primaryLine.toInt(),
    primaryVisualCol = primaryVisualCol.toInt(),
    primaryRow = primaryRow.toInt(),
    primaryCell = primaryCell.toInt(),
    breadcrumbSymbol = breadcrumbSymbol,
    lines = lines.map { it.toCore() },
    cursors = cursors.map { it.toCore() },
    selections = selections.map { it.toCore() },
    primarySelection = primarySelection?.let { CoreSelectionEnds(it.start.toCore(), it.end.toCore()) },
    highlights = highlights.map { it.toCore() },
    findStatus = findStatus.toCore(),
    overview = overview?.toCore(),
    isHighlightPending = isHighlightPending,
    diagnostics = diagnostics.map { it.toCore() },
    debugActiveLine = debugActiveLine?.toInt(),
    matchingBrackets = matchingBrackets.map { it.toCore() },
    snippetStops = snippetStops.map { it.toCore() },
    stickyLines = stickyLines.map { it.toCore() },
    decorations = decorations.map { it.toCore() },
    lineNotes = lineNotes.map { CoreLineNote(it.row.toInt(), it.cell.toInt(), it.text, it.fgArgb.toInt(), it.backgroundArgb.toInt(), it.styleFlags.toInt()) },
    gutterIcons = gutterIcons.map { CoreGutterIcon(it.row.toInt(), it.path, it.scale) },
    hasGutterIcons = hasGutterIcons,
    lenses = lenses.map { it.toCore() },
    needsCodeLenses = needsCodeLenses,
    needsOccurrences = needsOccurrences,
    needsInlayHints = needsInlayHints,
    needsColors = needsColors,
    needsSemanticTokens = needsSemanticTokens,
)

private fun DecorationDto.toCore() = CoreDecoration(rect.toCore(), isWholeLine, backgroundArgb.toInt(), borderArgb.toInt(), borderSides.toInt())

private fun CoreMoveDir.toRust(): MoveDir = when (this) {
    CoreMoveDir.LEFT -> MoveDir.LEFT
    CoreMoveDir.RIGHT -> MoveDir.RIGHT
    CoreMoveDir.UP -> MoveDir.UP
    CoreMoveDir.DOWN -> MoveDir.DOWN
    CoreMoveDir.LINE_START -> MoveDir.LINE_START
    CoreMoveDir.LINE_END -> MoveDir.LINE_END
    CoreMoveDir.DOC_START -> MoveDir.DOC_START
    CoreMoveDir.DOC_END -> MoveDir.DOC_END
    CoreMoveDir.PAGE_UP -> MoveDir.PAGE_UP
    CoreMoveDir.PAGE_DOWN -> MoveDir.PAGE_DOWN
}

private fun CoreEditorAction.toRust(): EditorAction = when (this) {
    is CoreEditorAction.InsertText -> EditorAction.InsertText(text, timestampMs.toULong())
    is CoreEditorAction.TypeText -> EditorAction.TypeText(text, timestampMs.toULong())
    is CoreEditorAction.SetComposing -> EditorAction.SetComposing(text)
    CoreEditorAction.FinishComposing -> EditorAction.FinishComposing
    is CoreEditorAction.Backspace -> EditorAction.Backspace(timestampMs.toULong())
    is CoreEditorAction.DeleteForward -> EditorAction.DeleteForward(timestampMs.toULong())
    is CoreEditorAction.DeleteWord -> EditorAction.DeleteWord(forward, timestampMs.toULong())
    is CoreEditorAction.MoveCursor -> EditorAction.MoveCursor(
        dir = dir.toRust(),
        extend = extend,
        byWord = byWord,
        pageLines = pageLines.coerceAtLeast(1).toUInt(),
        wrapCols = wrapCols.coerceAtLeast(0).toUInt(),
    )
    CoreEditorAction.Undo -> EditorAction.Undo
    CoreEditorAction.Redo -> EditorAction.Redo
    CoreEditorAction.SelectAll -> EditorAction.SelectAll
    CoreEditorAction.SelectNextOccurrence -> EditorAction.SelectNextOccurrence
    is CoreEditorAction.ToggleComment -> EditorAction.ToggleComment(timestampMs.toULong())
    is CoreEditorAction.ToggleBlockComment -> EditorAction.ToggleBlockComment(timestampMs.toULong())
    CoreEditorAction.Cancel -> EditorAction.Cancel
    is CoreEditorAction.SetIndentation -> EditorAction.SetIndentation(tabSize.toUInt(), insertSpaces)
    CoreEditorAction.DetectIndentation -> EditorAction.DetectIndentation
    is CoreEditorAction.ConvertIndentation -> EditorAction.ConvertIndentation(insertSpaces, timestampMs.toULong())
    CoreEditorAction.ToggleWordWrap -> EditorAction.ToggleWordWrap
    is CoreEditorAction.MoveLines -> EditorAction.MoveLines(delta, timestampMs.toULong())
    is CoreEditorAction.Indent -> EditorAction.Indent(timestampMs.toULong())
    is CoreEditorAction.Outdent -> EditorAction.Outdent(timestampMs.toULong())
    is CoreEditorAction.ClickAt -> EditorAction.ClickAt(
        line = line.coerceAtLeast(0).toUInt(),
        visualCol = visualCol.coerceAtLeast(0).toUInt(),
        extend = extend,
        addCursor = addCursor,
        clickCount = clickCount.coerceIn(1, 3).toUByte(),
    )
    is CoreEditorAction.ToggleFold -> EditorAction.ToggleFold(line.coerceAtLeast(0).toUInt())
    CoreEditorAction.Fold -> EditorAction.Fold
    CoreEditorAction.Unfold -> EditorAction.Unfold
    CoreEditorAction.FoldAll -> EditorAction.FoldAll
    CoreEditorAction.UnfoldAll -> EditorAction.UnfoldAll
    is CoreEditorAction.SetSelectionRange -> EditorAction.SetSelectionRange(
        anchorLine = anchorLine.coerceAtLeast(0).toUInt(),
        anchorColUtf16 = anchorColUtf16.coerceAtLeast(0).toUInt(),
        activeLine = activeLine.coerceAtLeast(0).toUInt(),
        activeColUtf16 = activeColUtf16.coerceAtLeast(0).toUInt(),
    )
    is CoreEditorAction.DeleteLines -> EditorAction.DeleteLines(timestampMs.toULong())
    is CoreEditorAction.DuplicateLines -> EditorAction.DuplicateLines(up, timestampMs.toULong())
    is CoreEditorAction.InsertLineRelative -> EditorAction.InsertLineRelative(above, timestampMs.toULong())
    is CoreEditorAction.IndentStrict -> EditorAction.IndentStrict(timestampMs.toULong())
    CoreEditorAction.SelectLine -> EditorAction.SelectLine
    CoreEditorAction.SelectAllOccurrences -> EditorAction.SelectAllOccurrences
    is CoreEditorAction.AddCursorVertical -> EditorAction.AddCursorVertical(delta)
    CoreEditorAction.JumpToMatchingBracket -> EditorAction.JumpToMatchingBracket
    is CoreEditorAction.ResolveConflict -> EditorAction.ResolveConflict(line?.toUInt(), side.toDto(), timestampMs.toULong())
    is CoreEditorAction.ResolveAllConflicts -> EditorAction.ResolveAllConflicts(side.toDto(), timestampMs.toULong())
    is CoreEditorAction.JumpToConflict -> EditorAction.JumpToConflict(forward)
}

private fun CoreConflictSide.toDto(): ConflictSideDto = when (this) {
    CoreConflictSide.CURRENT -> ConflictSideDto.CURRENT
    CoreConflictSide.INCOMING -> ConflictSideDto.INCOMING
    CoreConflictSide.BOTH -> ConflictSideDto.BOTH
}

private fun LensRowDto.toCore(): CoreLensRow = CoreLensRow(
    row = row.toInt(),
    line = line.toInt(),
    cell = cell.toInt(),
    fgArgb = fgArgb.toInt(),
    items = items.map { CoreLensItem(it.title, it.shortTitle, it.action.toCore()) },
)

private fun LensActionDto.toCore(): CoreLensAction = when (this) {
    is LensActionDto.ResolveConflict -> CoreLensAction.ResolveConflict(
        when (side) {
            ConflictSideDto.CURRENT -> CoreConflictSide.CURRENT
            ConflictSideDto.INCOMING -> CoreConflictSide.INCOMING
            ConflictSideDto.BOTH -> CoreConflictSide.BOTH
        },
    )
    LensActionDto.CompareConflicts -> CoreLensAction.CompareConflicts
    is LensActionDto.Run -> CoreLensAction.Run(lens.toLong())
    LensActionDto.Nothing -> CoreLensAction.Nothing
}

private fun DirEntry.toCore(): CoreDirEntry = CoreDirEntry(
    name = name,
    path = path,
    isDir = isDir,
    sizeBytes = sizeBytes.toLong(),
    languageId = languageId,
)

private fun QuickOpenMatch.toCore(): CoreQuickOpenMatch = CoreQuickOpenMatch(
    relativePath = relativePath,
    fullPath = fullPath,
    score = score.toInt(),
)

private fun TextAroundCursor.toCore(): CoreTextAroundCursor = CoreTextAroundCursor(
    before = before,
    after = after,
    selected = selected,
)

private fun InstalledExtensionDto.toCore(): CoreInstalledExtension = CoreInstalledExtension(
    slug = slug,
    id = id,
    name = name,
    publisher = publisher,
    version = version,
    description = description,
    filesDir = filesDir,
    icon = icon,
    themes = themes,
    grammars = grammars,
    iconThemes = iconThemes,
    hasSettings = hasSettings,
    hasProgram = hasProgram,
    isTrusted = isTrusted,
)

private fun MarkdownBlockDto.toCore(): CoreMarkdownBlock = CoreMarkdownBlock(
    content = when (val kind = kind) {
        is MarkdownKindDto.Paragraph -> CoreMarkdownContent.Paragraph(kind.spans.map { it.toCore() })
        is MarkdownKindDto.Heading -> CoreMarkdownContent.Heading(kind.level.toInt(), kind.spans.map { it.toCore() })
        is MarkdownKindDto.Code -> CoreMarkdownContent.Code(kind.language, kind.text, kind.colors.map { it.toCore() })
        is MarkdownKindDto.Table -> CoreMarkdownContent.Table(
            rows = kind.rows.map { row -> row.map { cell -> cell.map { it.toCore() } } },
            aligns = kind.aligns.map {
                when (it) {
                    MarkdownAlignDto.START -> CoreMarkdownAlign.Start
                    MarkdownAlignDto.CENTER -> CoreMarkdownAlign.Center
                    MarkdownAlignDto.END -> CoreMarkdownAlign.End
                }
            },
        )
        MarkdownKindDto.Rule -> CoreMarkdownContent.Rule
    },
    indent = indent.toInt(),
    marker = marker,
    isQuoted = quoted,
    isCentered = centered,
)

private fun MarkdownSpanDto.toCore(): CoreMarkdownSpan =
    CoreMarkdownSpan(text, bold, italic, strike, code, link, image, imageWidth?.toInt())

private fun DapBreakpointDto.toCore(): CoreDapBreakpoint = CoreDapBreakpoint(
    path = path,
    line0Based = line0based.toInt(),
)

private fun DapStackFrameDto.toCore(): CoreDapStackFrame = CoreDapStackFrame(
    id = id,
    name = name,
    sourcePath = sourcePath,
    line1Based = line1based.toInt(),
)

private fun DapVariableDto.toCore(): CoreDapVariable = CoreDapVariable(
    name = name,
    value = value,
    varType = varType,
)

private fun DapConsoleLineDto.toCore(): CoreDapConsoleLine = CoreDapConsoleLine(
    category = category,
    text = text,
)

private fun DapSnapshotDto.toCore(): CoreDapSnapshot = CoreDapSnapshot(
    state = state,
    languageId = languageId,
    program = program,
    activePath = activePath,
    activeLine0Based = activeLine0based?.toInt(),
    stopReason = stopReason,
    frames = frames.map { it.toCore() },
    selectedFrameId = selectedFrameId,
    variables = variables.map { it.toCore() },
    console = console.map { it.toCore() },
)

private fun CoreDapAction.toRust(): DapControlAction = when (this) {
    CoreDapAction.CONTINUE -> DapControlAction.CONTINUE
    CoreDapAction.PAUSE -> DapControlAction.PAUSE
    CoreDapAction.STEP_OVER -> DapControlAction.STEP_OVER
    CoreDapAction.STEP_IN -> DapControlAction.STEP_IN
    CoreDapAction.STEP_OUT -> DapControlAction.STEP_OUT
    CoreDapAction.STOP -> DapControlAction.STOP
}

private fun WasmPluginCommandDto.toCore(): CoreWasmPluginCommand = CoreWasmPluginCommand(
    id = id,
    title = title,
    languages = languages,
)

private fun WasmPluginDto.toCore(): CoreWasmPlugin = CoreWasmPlugin(
    id = id,
    name = name,
    version = version,
    description = description,
    isBuiltin = isBuiltin,
    commands = commands.map { it.toCore() },
)

private fun WasmExecResultDto.toCore(): CoreWasmExecResult = CoreWasmExecResult(
    changed = changed,
    fuelConsumed = fuelConsumed.toLong(),
    message = message,
)

internal fun EditorSettingsDto.toCore(): CoreEditorSettings = CoreEditorSettings(
    colorTheme = colorTheme,
    systemIsDark = systemIsDark,
    darkTheme = darkTheme,
    lightTheme = lightTheme,
    iconTheme = iconTheme,
    fontSize = fontSize.toInt(),
    tabSize = tabSize.toInt(),
    insertSpaces = insertSpaces,
    wordWrap = wordWrap,
    minimapEnabled = minimapEnabled,
    stickyScrollEnabled = stickyScrollEnabled,
    bracketPairColorization = bracketPairColorization,
    autoSave = autoSave,
    inputMode = inputMode,
    keyboardSuggestions = keyboardSuggestions,
    displayLanguage = displayLanguage,
)

private fun CoreEditorSettings.toRust(): EditorSettingsDto = EditorSettingsDto(
    colorTheme = colorTheme,
    systemIsDark = systemIsDark,
    darkTheme = darkTheme,
    lightTheme = lightTheme,
    iconTheme = iconTheme,
    fontSize = fontSize.toUInt(),
    tabSize = tabSize.toUInt(),
    insertSpaces = insertSpaces,
    wordWrap = wordWrap,
    minimapEnabled = minimapEnabled,
    stickyScrollEnabled = stickyScrollEnabled,
    bracketPairColorization = bracketPairColorization,
    autoSave = autoSave,
    inputMode = inputMode,
    keyboardSuggestions = keyboardSuggestions,
    displayLanguage = displayLanguage,
)

private fun SliderColors.toCore() = CoreSliderColors(idle, hovered, dragged)

private fun ThemeTokens.toCore(): CoreTheme = CoreTheme(
    name = name,
    isDark = isDark,
    isHighContrast = isHighContrast,
    contrastBorder = contrastBorder,
    contrastActiveBorder = contrastActiveBorder,
    editorLineHighlightBorder = editorLineHighlightBorder,
    editorSelectionFg = editorSelectionFg,
    buttonBorder = buttonBorder,
    progressBarBg = progressBarBg,
    overviewRulerBorder = overviewRulerBorder,
    scrollbarSlider = scrollbarSlider.toCore(),
    minimapSlider = minimapSlider.toCore(),
    titleBarBg = titleBarBg,
    titleBarFg = titleBarFg,
    titleBarBorder = titleBarBorder,
    activityBarBg = activityBarBg,
    activityBarFg = activityBarFg,
    activityBarInactiveFg = activityBarInactiveFg,
    activityBarBorder = activityBarBorder,
    activityBarActiveBorder = activityBarActiveBorder,
    activityBarBadgeBg = activityBarBadgeBg,
    activityBarBadgeFg = activityBarBadgeFg,
    sideBarBg = sideBarBg,
    sideBarFg = sideBarFg,
    sideBarBorder = sideBarBorder,
    sideBarTitleFg = sideBarTitleFg,
    editorBg = editorBg,
    editorFg = editorFg,
    editorLineHighlightBg = editorLineHighlightBg,
    editorSelectionBg = editorSelectionBg,
    editorCursorFg = editorCursorFg,
    editorLineNumberFg = editorLineNumberFg,
    editorLineNumberActiveFg = editorLineNumberActiveFg,
    editorGutterAddedBg = editorGutterAddedBg,
    editorGutterModifiedBg = editorGutterModifiedBg,
    editorGutterDeletedBg = editorGutterDeletedBg,
    tabsBg = tabsBg,
    tabsBorder = tabsBorder,
    tabActiveBg = tabActiveBg,
    tabActiveFg = tabActiveFg,
    tabInactiveBg = tabInactiveBg,
    tabInactiveFg = tabInactiveFg,
    tabBorder = tabBorder,
    tabActiveBorderTop = tabActiveBorderTop,
    breadcrumbBg = breadcrumbBg,
    breadcrumbFg = breadcrumbFg,
    panelBg = panelBg,
    panelBorder = panelBorder,
    terminalBg = terminalBg,
    terminalFg = terminalFg,
    terminalCursorBg = terminalCursorBg,
    terminalCursorFg = terminalCursorFg,
    terminalAnsi = terminalAnsi,
    panelTitleActiveBorder = panelTitleActiveBorder,
    panelTitleActiveFg = panelTitleActiveFg,
    panelTitleInactiveFg = panelTitleInactiveFg,
    statusBarBg = statusBarBg,
    statusBarFg = statusBarFg,
    statusBarBorder = statusBarBorder,
    statusBarRemoteBg = statusBarRemoteBg,
    statusBarRemoteFg = statusBarRemoteFg,
    listHoverBg = listHoverBg,
    listActiveSelectionBg = listActiveSelectionBg,
    listActiveSelectionFg = listActiveSelectionFg,
    listInactiveSelectionBg = listInactiveSelectionBg,
    treeIndentGuideFg = treeIndentGuideFg,
    inputBg = inputBg,
    inputFg = inputFg,
    inputBorder = inputBorder,
    focusBorder = focusBorder,
    errorFg = errorFg,
    warningFg = warningFg,
    gitAddedFg = gitAddedFg,
    gitModifiedFg = gitModifiedFg,
    gitDeletedFg = gitDeletedFg,
    gitUntrackedFg = gitUntrackedFg,
    gitIgnoredFg = gitIgnoredFg,
    diffInsertedLineBg = diffInsertedLineBg,
    diffRemovedLineBg = diffRemovedLineBg,
    diffInsertedTextBg = diffInsertedTextBg,
    diffRemovedTextBg = diffRemovedTextBg,
    diffDiagonalFill = diffDiagonalFill,
    quickInputBg = quickInputBg,
    listHighlightFg = listHighlightFg,
    textLinkFg = textLinkFg,
    widgetBorder = widgetBorder,
    snippetStopBg = snippetStopBg,
    symbolFunctionFg = symbolFunctionFg,
    symbolClassFg = symbolClassFg,
    symbolTypeFg = symbolTypeFg,
    buttonBg = buttonBg,
    buttonFg = buttonFg,
)

private fun SettingValueDto.toCore(): CoreSettingValue = when (this) {
    is SettingValueDto.Toggle -> CoreSettingValue.Toggle(on)
    is SettingValueDto.Number -> CoreSettingValue.Number(value)
    is SettingValueDto.Text -> CoreSettingValue.Text(value)
    is SettingValueDto.Json -> CoreSettingValue.Json(text)
}

private fun CoreSettingValue.toRust(): SettingValueDto = when (this) {
    is CoreSettingValue.Toggle -> SettingValueDto.Toggle(on)
    is CoreSettingValue.Number -> SettingValueDto.Number(value)
    is CoreSettingValue.Text -> SettingValueDto.Text(value)
    is CoreSettingValue.Json -> SettingValueDto.Json(text)
}

private fun ColorDto.toCore() = CoreColor(line.toInt(), colUtf16.toInt(), text, argb.toInt())

private fun CoreColor.toDto() = ColorDto(line.toUInt(), colUtf16.toUInt(), text, argb.toUInt())
