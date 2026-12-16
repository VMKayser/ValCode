package dev.valcode.ide.bridge

import dev.valcode.ide.rust.BufferProbeResult
import dev.valcode.ide.rust.EngineInfo
import dev.valcode.ide.rust.LanguageSummary
import dev.valcode.ide.rust.ThemeTokens
import dev.valcode.ide.rust.ValCodeEngine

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
    fun listLanguages(): List<CoreLanguage>
    fun detectLanguage(filename: String, firstLine: String? = null): String
    fun probeBuffer(sampleText: String): CoreBufferProbe
}

class NativeValCodeCoreClient(
    private val engine: ValCodeEngine = ValCodeEngine(),
) : ValCodeCoreClient {

    override fun engineInfo(): CoreEngineInfo = engine.engineInfo().toCore()

    override fun loadTheme(name: String): CoreTheme = engine.loadBuiltinTheme(name).toCore()

    override fun listLanguages(): List<CoreLanguage> = engine.listLanguages().map { it.toCore() }

    override fun detectLanguage(filename: String, firstLine: String?): String =
        engine.detectLanguage(filename, firstLine)

    override fun probeBuffer(sampleText: String): CoreBufferProbe =
        engine.probeBuffer(sampleText).toCore()
}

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
