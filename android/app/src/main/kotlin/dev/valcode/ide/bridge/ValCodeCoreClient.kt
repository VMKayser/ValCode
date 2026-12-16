package dev.valcode.ide.bridge

import dev.valcode.ide.rust.AgentStatusDto
import dev.valcode.ide.rust.BufferProbeResult
import dev.valcode.ide.rust.CursorVisual
import dev.valcode.ide.rust.DirEntry
import dev.valcode.ide.rust.DocumentMeta
import dev.valcode.ide.rust.EditorAction
import dev.valcode.ide.rust.EditorSettingsDto
import dev.valcode.ide.rust.EngineInfo
import dev.valcode.ide.rust.FindMatchRect
import dev.valcode.ide.rust.LanguageSummary
import dev.valcode.ide.rust.MinimapRow
import dev.valcode.ide.rust.MoveDir
import dev.valcode.ide.rust.PtyOutputChunkDto
import dev.valcode.ide.rust.PtySessionDto
import dev.valcode.ide.rust.QuickOpenMatch
import dev.valcode.ide.rust.RenderedLine
import dev.valcode.ide.rust.SelectionRect
import dev.valcode.ide.rust.StyledSpan
import dev.valcode.ide.rust.TermuxToolCheckDto
import dev.valcode.ide.rust.TextAroundCursor
import dev.valcode.ide.rust.ThemeTokens
import dev.valcode.ide.rust.ValCodeEngine
import dev.valcode.ide.rust.ViewportFrame
import dev.valcode.ide.rust.ViewportQuery
import dev.valcode.ide.rust.VsixImportSummary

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
)

data class CoreBufferProbe(
    val lineCount: Int,
    val utf8Bytes: Int,
    val utf16Units: Int,
    val firstLineVisualCols: Int,
    val firstLineGraphemes: Int,
    val lineEnding: String,
)

data class CoreDocumentMeta(
    val docId: Long,
    val title: String,
    val path: String?,
    val languageId: String,
    val isDirty: Boolean,
    val totalLines: Int,
    val lineEnding: String,
)

data class CoreViewportQuery(
    val docId: Long,
    val firstLine: Int,
    val visibleLines: Int,
    val firstVisualCol: Int,
    val maxVisualCols: Int,
    val includeMinimap: Boolean,
)

data class CoreStyledSpan(
    val startColUtf16: Int,
    val endColUtf16: Int,
    val fgArgb: Int,
    val bgArgb: Int,
    val styleFlags: Int,
)

data class CoreRenderedLine(
    val lineNumber: Int,
    val text: String,
    val horizontalOffsetUtf16: Int,
    val hasComplexScripts: Boolean,
    val spans: List<CoreStyledSpan>,
    val gitMarker: Int,
    val foldState: Int,
    val hasBreakpoint: Boolean,
    val indentGuidesCols: List<Int>,
)

data class CoreCursorVisual(
    val line: Int,
    val colUtf16: Int,
    val visualCol: Int,
    val isPrimary: Boolean,
)

data class CoreSelectionRect(
    val line: Int,
    val startColUtf16: Int,
    val endColUtf16: Int,
)

data class CoreFindMatchRect(
    val line: Int,
    val startColUtf16: Int,
    val endColUtf16: Int,
)

data class CoreMinimapRow(
    val lineNumber: Int,
    val densityMask: Long,
    val dominantArgb: Int,
    val marker: Int,
)

data class CoreViewportFrame(
    val docVersion: Long,
    val totalLines: Int,
    val maxLineCols: Int,
    val primaryLine: Int,
    val primaryVisualCol: Int,
    val breadcrumbSymbol: String?,
    val lines: List<CoreRenderedLine>,
    val cursors: List<CoreCursorVisual>,
    val selections: List<CoreSelectionRect>,
    val findMatches: List<CoreFindMatchRect>,
    val minimapRows: List<CoreMinimapRow>,
)

enum class CoreMoveDir {
    LEFT, RIGHT, UP, DOWN, LINE_START, LINE_END, DOC_START, DOC_END, PAGE_UP, PAGE_DOWN,
}

sealed interface CoreEditorAction {
    data class InsertText(val text: String, val timestampMs: Long) : CoreEditorAction
    data class SetComposing(val text: String) : CoreEditorAction
    data object FinishComposing : CoreEditorAction
    data class Backspace(val timestampMs: Long) : CoreEditorAction
    data class DeleteForward(val timestampMs: Long) : CoreEditorAction
    data class MoveCursor(
        val dir: CoreMoveDir,
        val extend: Boolean,
        val byWord: Boolean,
        val pageLines: Int = 20,
    ) : CoreEditorAction
    data object Undo : CoreEditorAction
    data object Redo : CoreEditorAction
    data object SelectAll : CoreEditorAction
    data object SelectNextOccurrence : CoreEditorAction
    data class ToggleComment(val timestampMs: Long) : CoreEditorAction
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
)

data class CoreVsixImportSummary(
    val extensionName: String,
    val importedThemes: List<String>,
    val importedGrammars: List<String>,
    val ignoredScriptsCount: Int,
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

data class CorePtySession(
    val channelId: Int,
    val pid: Int,
    val cwd: String,
)

data class CorePtyOutputChunk(
    val bytes: ByteArray,
    val closed: Boolean,
    val exitCode: Int?,
)

data class CoreTermuxToolCheck(
    val name: String,
    val path: String?,
)

data class CoreEditorSettings(
    val colorTheme: String = "Dark Modern",
    val fontSize: Int = 14,
    val tabSize: Int = 4,
    val insertSpaces: Boolean = true,
    val wordWrap: String = "off",
    val minimapEnabled: Boolean = true,
    val stickyScrollEnabled: Boolean = true,
    val bracketPairColorization: Boolean = true,
    val autoSave: String = "afterDelay",
    val inputMode: String = "desktop",
)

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
    val inputBg: UInt,
    val inputFg: UInt,
    val inputBorder: UInt,
    val focusBorder: UInt,
    val errorFg: UInt,
    val warningFg: UInt,
    val buttonBg: UInt,
    val buttonFg: UInt,
)

/**
 * Abstraction layer isolating UniFFI bindings from UI/ViewModel code so `:app` unit
 * tests execute directly on the JVM without loading the ARM64 `.so` library.
 */
interface ValCodeCoreClient {
    fun engineInfo(): CoreEngineInfo
    fun loadTheme(name: String): CoreTheme
    fun listThemes(): List<String>
    fun setTheme(name: String): CoreTheme
    fun importVsixFile(vsixPath: String, storageDir: String): CoreVsixImportSummary
    fun listLanguages(): List<CoreLanguage>
    fun detectLanguage(filename: String, firstLine: String? = null): String
    fun probeBuffer(sampleText: String): CoreBufferProbe

    fun openFile(path: String): CoreDocumentMeta
    fun openScratch(name: String, content: String, languageHint: String? = null): CoreDocumentMeta
    fun getDocumentMeta(docId: Long): CoreDocumentMeta
    fun saveDocument(docId: Long): CoreDocumentMeta
    fun saveDocumentAs(docId: Long, path: String): CoreDocumentMeta
    fun closeDocument(docId: Long): Boolean

    fun applyAction(docId: Long, action: CoreEditorAction): Long
    fun getViewportFrame(query: CoreViewportQuery): CoreViewportFrame
    fun getSelectedText(docId: Long): String
    fun getTextAroundCursor(docId: Long, maxUtf16: Int = 256): CoreTextAroundCursor

    fun findInDocument(docId: Long, query: String, caseSensitive: Boolean): Int
    fun replaceInDocument(
        docId: Long,
        query: String,
        replacement: String,
        caseSensitive: Boolean,
        replaceAll: Boolean,
        timestampMs: Long,
    ): Int

    fun listDirectory(path: String, showHidden: Boolean = false): List<CoreDirEntry>
    fun createFile(path: String)
    fun createDir(path: String)
    fun renamePath(from: String, to: String)
    fun deletePath(path: String)
    fun quickOpenSearch(workspaceRoot: String, query: String, maxResults: Int = 40): List<CoreQuickOpenMatch>

    fun loadSettings(globalPath: String?, workspaceRoot: String?): CoreEditorSettings
    fun updateSettings(settings: CoreEditorSettings)

    fun termuxGenerateSessionHex(): String
    fun termuxConnectAgent(port: Int, sessionHex: String): CoreAgentStatus
    fun termuxDisconnectAgent(shutdownRemote: Boolean)
    fun termuxGetStatus(): CoreAgentStatus
    fun termuxPingAgent(): CoreAgentStatus
    fun termuxListDirectory(path: String, showHidden: Boolean = false): List<CoreDirEntry>
    fun termuxOpenFile(remotePath: String): CoreDocumentMeta
    fun termuxWhichTools(binaries: List<String>): List<CoreTermuxToolCheck>

    fun ptySpawnShell(cwd: String? = null, cols: Int = 100, rows: Int = 28): CorePtySession
    fun ptyWrite(channelId: Int, data: ByteArray)
    fun ptyResize(channelId: Int, cols: Int, rows: Int)
    fun ptySignal(channelId: Int, signal: Int)
    fun ptyPollOutput(channelId: Int): CorePtyOutputChunk
    fun ptyClose(channelId: Int)
}

class NativeValCodeCoreClient(
    private val engine: ValCodeEngine = ValCodeEngine(),
) : ValCodeCoreClient {

    override fun engineInfo(): CoreEngineInfo = engine.engineInfo().toCore()
    override fun loadTheme(name: String): CoreTheme = engine.loadBuiltinTheme(name).toCore()
    override fun listThemes(): List<String> = engine.listThemes()
    override fun setTheme(name: String): CoreTheme = engine.setTheme(name).toCore()

    override fun importVsixFile(vsixPath: String, storageDir: String): CoreVsixImportSummary =
        engine.importVsixFile(vsixPath, storageDir).toCore()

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

    override fun closeDocument(docId: Long): Boolean = engine.closeDocument(docId.toULong())

    override fun applyAction(docId: Long, action: CoreEditorAction): Long =
        engine.applyAction(docId.toULong(), action.toRust()).toLong()

    override fun getViewportFrame(query: CoreViewportQuery): CoreViewportFrame =
        engine.getViewportFrame(query.toRust()).toCore()

    override fun getSelectedText(docId: Long): String = engine.getSelectedText(docId.toULong())

    override fun getTextAroundCursor(docId: Long, maxUtf16: Int): CoreTextAroundCursor =
        engine.getTextAroundCursor(docId.toULong(), maxUtf16.toUInt()).toCore()

    override fun findInDocument(docId: Long, query: String, caseSensitive: Boolean): Int =
        engine.findInDocument(docId.toULong(), query, caseSensitive).toInt()

    override fun replaceInDocument(
        docId: Long,
        query: String,
        replacement: String,
        caseSensitive: Boolean,
        replaceAll: Boolean,
        timestampMs: Long,
    ): Int = engine.replaceInDocument(
        docId.toULong(),
        query,
        replacement,
        caseSensitive,
        replaceAll,
        timestampMs.toULong(),
    ).toInt()

    override fun listDirectory(path: String, showHidden: Boolean): List<CoreDirEntry> =
        engine.listDirectory(path, showHidden).map { it.toCore() }

    override fun createFile(path: String) = engine.createFile(path)
    override fun createDir(path: String) = engine.createDir(path)
    override fun renamePath(from: String, to: String) = engine.renamePath(from, to)
    override fun deletePath(path: String) = engine.deletePath(path)

    override fun quickOpenSearch(
        workspaceRoot: String,
        query: String,
        maxResults: Int,
    ): List<CoreQuickOpenMatch> =
        engine.quickOpenSearch(workspaceRoot, query, maxResults.toUInt()).map { it.toCore() }

    override fun loadSettings(globalPath: String?, workspaceRoot: String?): CoreEditorSettings =
        engine.loadSettings(globalPath, workspaceRoot).toCore()

    override fun updateSettings(settings: CoreEditorSettings) =
        engine.updateSettings(settings.toRust())

    override fun termuxGenerateSessionHex(): String = engine.termuxGenerateSessionHex()

    override fun termuxConnectAgent(port: Int, sessionHex: String): CoreAgentStatus =
        engine.termuxConnectAgent(port.toUShort(), sessionHex).toCore()

    override fun termuxDisconnectAgent(shutdownRemote: Boolean) =
        engine.termuxDisconnectAgent(shutdownRemote)

    override fun termuxGetStatus(): CoreAgentStatus = engine.termuxGetStatus().toCore()

    override fun termuxPingAgent(): CoreAgentStatus = engine.termuxPingAgent().toCore()

    override fun termuxListDirectory(path: String, showHidden: Boolean): List<CoreDirEntry> =
        engine.termuxListDirectory(path, showHidden).map { it.toCore() }

    override fun termuxOpenFile(remotePath: String): CoreDocumentMeta =
        engine.termuxOpenFile(remotePath).toCore()

    override fun termuxWhichTools(binaries: List<String>): List<CoreTermuxToolCheck> =
        engine.termuxWhichTools(binaries).map { it.toCore() }

    override fun ptySpawnShell(cwd: String?, cols: Int, rows: Int): CorePtySession =
        engine.ptySpawnShell(cwd, cols.toUShort(), rows.toUShort()).toCore()

    override fun ptyWrite(channelId: Int, data: ByteArray) =
        engine.ptyWrite(channelId.toUInt(), data)

    override fun ptyResize(channelId: Int, cols: Int, rows: Int) =
        engine.ptyResize(channelId.toUInt(), cols.toUShort(), rows.toUShort())

    override fun ptySignal(channelId: Int, signal: Int) =
        engine.ptySignal(channelId.toUInt(), signal)

    override fun ptyPollOutput(channelId: Int): CorePtyOutputChunk =
        engine.ptyPollOutput(channelId.toUInt()).toCore()

    override fun ptyClose(channelId: Int) =
        engine.ptyClose(channelId.toUInt())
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

private fun PtyOutputChunkDto.toCore(): CorePtyOutputChunk = CorePtyOutputChunk(
    bytes = bytes,
    closed = closed,
    exitCode = exitCode,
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
)

private fun CoreViewportQuery.toRust(): ViewportQuery = ViewportQuery(
    docId = docId.toULong(),
    firstLine = firstLine.coerceAtLeast(0).toUInt(),
    visibleLines = visibleLines.coerceAtLeast(1).toUInt(),
    firstVisualCol = firstVisualCol.coerceAtLeast(0).toUInt(),
    maxVisualCols = maxVisualCols.coerceAtLeast(1).toUInt(),
    includeMinimap = includeMinimap,
)

private fun StyledSpan.toCore(): CoreStyledSpan = CoreStyledSpan(
    startColUtf16 = startColUtf16.toInt(),
    endColUtf16 = endColUtf16.toInt(),
    fgArgb = fgArgb.toInt(),
    bgArgb = bgArgb.toInt(),
    styleFlags = styleFlags.toInt(),
)

private fun RenderedLine.toCore(): CoreRenderedLine = CoreRenderedLine(
    lineNumber = lineNumber.toInt(),
    text = text,
    horizontalOffsetUtf16 = horizontalOffsetUtf16.toInt(),
    hasComplexScripts = hasComplexScripts,
    spans = spans.map { it.toCore() },
    gitMarker = gitMarker.toInt(),
    foldState = foldState.toInt(),
    hasBreakpoint = hasBreakpoint,
    indentGuidesCols = indentGuidesCols.map { it.toInt() },
)

private fun CursorVisual.toCore(): CoreCursorVisual = CoreCursorVisual(
    line = line.toInt(),
    colUtf16 = colUtf16.toInt(),
    visualCol = visualCol.toInt(),
    isPrimary = isPrimary,
)

private fun SelectionRect.toCore(): CoreSelectionRect = CoreSelectionRect(
    line = line.toInt(),
    startColUtf16 = startColUtf16.toInt(),
    endColUtf16 = endColUtf16.toInt(),
)

private fun FindMatchRect.toCore(): CoreFindMatchRect = CoreFindMatchRect(
    line = line.toInt(),
    startColUtf16 = startColUtf16.toInt(),
    endColUtf16 = endColUtf16.toInt(),
)

private fun MinimapRow.toCore(): CoreMinimapRow = CoreMinimapRow(
    lineNumber = lineNumber.toInt(),
    densityMask = densityMask.toLong(),
    dominantArgb = dominantArgb.toInt(),
    marker = marker.toInt(),
)

private fun ViewportFrame.toCore(): CoreViewportFrame = CoreViewportFrame(
    docVersion = docVersion.toLong(),
    totalLines = totalLines.toInt(),
    maxLineCols = maxLineCols.toInt(),
    primaryLine = primaryLine.toInt(),
    primaryVisualCol = primaryVisualCol.toInt(),
    breadcrumbSymbol = breadcrumbSymbol,
    lines = lines.map { it.toCore() },
    cursors = cursors.map { it.toCore() },
    selections = selections.map { it.toCore() },
    findMatches = findMatches.map { it.toCore() },
    minimapRows = minimapRows.map { it.toCore() },
)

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
    is CoreEditorAction.SetComposing -> EditorAction.SetComposing(text)
    CoreEditorAction.FinishComposing -> EditorAction.FinishComposing
    is CoreEditorAction.Backspace -> EditorAction.Backspace(timestampMs.toULong())
    is CoreEditorAction.DeleteForward -> EditorAction.DeleteForward(timestampMs.toULong())
    is CoreEditorAction.MoveCursor -> EditorAction.MoveCursor(
        dir = dir.toRust(),
        extend = extend,
        byWord = byWord,
        pageLines = pageLines.coerceAtLeast(1).toUInt(),
    )
    CoreEditorAction.Undo -> EditorAction.Undo
    CoreEditorAction.Redo -> EditorAction.Redo
    CoreEditorAction.SelectAll -> EditorAction.SelectAll
    CoreEditorAction.SelectNextOccurrence -> EditorAction.SelectNextOccurrence
    is CoreEditorAction.ToggleComment -> EditorAction.ToggleComment(timestampMs.toULong())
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
)

private fun VsixImportSummary.toCore(): CoreVsixImportSummary = CoreVsixImportSummary(
    extensionName = extensionName,
    importedThemes = importedThemes,
    importedGrammars = importedGrammars,
    ignoredScriptsCount = ignoredScriptsCount.toInt(),
)

private fun EditorSettingsDto.toCore(): CoreEditorSettings = CoreEditorSettings(
    colorTheme = colorTheme,
    fontSize = fontSize.toInt(),
    tabSize = tabSize.toInt(),
    insertSpaces = insertSpaces,
    wordWrap = wordWrap,
    minimapEnabled = minimapEnabled,
    stickyScrollEnabled = stickyScrollEnabled,
    bracketPairColorization = bracketPairColorization,
    autoSave = autoSave,
    inputMode = inputMode,
)

private fun CoreEditorSettings.toRust(): EditorSettingsDto = EditorSettingsDto(
    colorTheme = colorTheme,
    fontSize = fontSize.toUInt(),
    tabSize = tabSize.toUInt(),
    insertSpaces = insertSpaces,
    wordWrap = wordWrap,
    minimapEnabled = minimapEnabled,
    stickyScrollEnabled = stickyScrollEnabled,
    bracketPairColorization = bracketPairColorization,
    autoSave = autoSave,
    inputMode = inputMode,
)

private fun ThemeTokens.toCore(): CoreTheme = CoreTheme(
    name = name,
    isDark = isDark,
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
    inputBg = inputBg,
    inputFg = inputFg,
    inputBorder = inputBorder,
    focusBorder = focusBorder,
    errorFg = errorFg,
    warningFg = warningFg,
    buttonBg = buttonBg,
    buttonFg = buttonFg,
)
