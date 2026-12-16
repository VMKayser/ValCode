package dev.valcode.ide.ui.workbench

import dev.valcode.ide.bridge.CoreBufferProbe
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.theme.ValCodeThemeTokens

enum class ActivitySection(val title: String) {
    EXPLORER("EXPLORER"),
    SEARCH("SEARCH"),
    SOURCE_CONTROL("SOURCE CONTROL"),
    RUN_DEBUG("RUN AND DEBUG"),
    LANGUAGES("LANGUAGES"),
}

enum class BottomPanelTab(val label: String) {
    PROBLEMS("PROBLEMS"),
    OUTPUT("OUTPUT"),
    DEBUG_CONSOLE("DEBUG CONSOLE"),
    TERMINAL("TERMINAL"),
}

data class WorkbenchUiState(
    val theme: ValCodeThemeTokens,
    val engineInfo: CoreEngineInfo,
    val languages: List<CoreLanguage>,
    val activeActivity: ActivitySection = ActivitySection.LANGUAGES,
    val isSidebarVisible: Boolean = true,
    val isPanelVisible: Boolean = true,
    val activePanelTab: BottomPanelTab = BottomPanelTab.TERMINAL,
    val selectedLanguageId: String = "rust",
    val sampleText: String = "\tHola ñ 🦀👨‍👩‍👧‍👦 // ValCode Phase 0",
    val bufferProbe: CoreBufferProbe,
    val detectedSampleLanguage: String,
)

class WorkbenchController(private val coreClient: ValCodeCoreClient) {

    fun initialState(): WorkbenchUiState {
        val sample = "\tHola ñ 🦀👨‍👩‍👧‍👦 // ValCode Phase 0"
        val theme = ValCodeThemeTokens.fromCoreTheme(coreClient.loadTheme("Dark Modern"))
        return WorkbenchUiState(
            theme = theme,
            engineInfo = coreClient.engineInfo(),
            languages = coreClient.listLanguages(),
            sampleText = sample,
            bufferProbe = coreClient.probeBuffer(sample),
            detectedSampleLanguage = coreClient.detectLanguage("src/main.rs", null),
        )
    }

    fun toggleTheme(state: WorkbenchUiState): WorkbenchUiState {
        val target = if (state.theme.isDark) "Light Modern" else "Dark Modern"
        val tokens = ValCodeThemeTokens.fromCoreTheme(coreClient.loadTheme(target))
        return state.copy(theme = tokens)
    }

    fun selectActivity(state: WorkbenchUiState, section: ActivitySection): WorkbenchUiState {
        return if (state.activeActivity == section) {
            state.copy(isSidebarVisible = !state.isSidebarVisible)
        } else {
            state.copy(activeActivity = section, isSidebarVisible = true)
        }
    }

    fun toggleSidebar(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(isSidebarVisible = !state.isSidebarVisible)

    fun togglePanel(state: WorkbenchUiState): WorkbenchUiState =
        state.copy(isPanelVisible = !state.isPanelVisible)

    fun selectPanelTab(state: WorkbenchUiState, tab: BottomPanelTab): WorkbenchUiState =
        state.copy(activePanelTab = tab, isPanelVisible = true)

    fun selectLanguage(state: WorkbenchUiState, language: CoreLanguage): WorkbenchUiState {
        val ext = language.primaryExtension.ifEmpty { "txt" }
        val detected = coreClient.detectLanguage("sample.$ext", null)
        return state.copy(
            selectedLanguageId = language.id,
            detectedSampleLanguage = detected,
        )
    }
}
