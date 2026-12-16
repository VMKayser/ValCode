package dev.valcode.ide

import dev.valcode.ide.bridge.CoreBufferProbe
import dev.valcode.ide.bridge.CoreEngineInfo
import dev.valcode.ide.bridge.CoreLanguage
import dev.valcode.ide.bridge.CoreTheme
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.ui.workbench.ActivitySection
import dev.valcode.ide.ui.workbench.BottomPanelTab
import dev.valcode.ide.ui.workbench.WorkbenchController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkbenchStateTest {

    private class FakeCoreClient : ValCodeCoreClient {
        override fun engineInfo() = CoreEngineInfo(
            coreVersion = "0.1.0",
            targetArch = "aarch64",
            builtinLanguagesCount = 27,
            treeSitterCount = 23,
            textmateCount = 4,
        )

        override fun loadTheme(name: String): CoreTheme {
            val isDark = !name.contains("Light", ignoreCase = true)
            val bg = if (isDark) 0xFF1F1F1Fu else 0xFFFFFFFFu
            val chrome = if (isDark) 0xFF181818u else 0xFFF8F8F8u
            val fg = if (isDark) 0xFFCCCCCCu else 0xFF3B3B3Bu
            val border = if (isDark) 0xFF2B2B2Bu else 0xFFE5E5E5u
            val accent = if (isDark) 0xFF0078D4u else 0xFF005FB8u
            return CoreTheme(
                name = if (isDark) "Dark Modern" else "Light Modern",
                isDark = isDark,
                titleBarBg = chrome,
                titleBarFg = fg,
                titleBarBorder = border,
                activityBarBg = chrome,
                activityBarFg = fg,
                activityBarInactiveFg = 0xFF868686u,
                activityBarBorder = border,
                activityBarActiveBorder = accent,
                activityBarBadgeBg = accent,
                activityBarBadgeFg = 0xFFFFFFFFu,
                sideBarBg = chrome,
                sideBarFg = fg,
                sideBarBorder = border,
                sideBarTitleFg = fg,
                editorBg = bg,
                editorFg = fg,
                editorLineHighlightBg = bg,
                editorSelectionBg = 0xFF264F78u,
                editorCursorFg = fg,
                editorLineNumberFg = 0xFF6E7681u,
                editorLineNumberActiveFg = fg,
                editorGutterAddedBg = 0xFF2EA043u,
                editorGutterModifiedBg = accent,
                editorGutterDeletedBg = 0xFFF85149u,
                tabsBg = chrome,
                tabsBorder = border,
                tabActiveBg = bg,
                tabActiveFg = fg,
                tabInactiveBg = chrome,
                tabInactiveFg = 0xFF9D9D9Du,
                tabBorder = border,
                tabActiveBorderTop = accent,
                breadcrumbBg = bg,
                breadcrumbFg = 0xFFA9A9A9u,
                panelBg = chrome,
                panelBorder = border,
                panelTitleActiveBorder = accent,
                panelTitleActiveFg = fg,
                panelTitleInactiveFg = 0xFF9D9D9Du,
                statusBarBg = chrome,
                statusBarFg = fg,
                statusBarBorder = border,
                statusBarRemoteBg = accent,
                statusBarRemoteFg = 0xFFFFFFFFu,
                listHoverBg = chrome,
                listActiveSelectionBg = accent,
                listActiveSelectionFg = 0xFFFFFFFFu,
                inputBg = chrome,
                inputFg = fg,
                inputBorder = border,
                focusBorder = accent,
                errorFg = 0xFFF85149u,
                warningFg = 0xFFCCA700u,
                buttonBg = accent,
                buttonFg = 0xFFFFFFFFu,
            )
        }

        override fun listLanguages() = listOf(
            CoreLanguage("rust", "Rust", "tree-sitter", "rs", "rust-analyzer"),
            CoreLanguage("python", "Python", "tree-sitter", "py", "pyright-langserver"),
        )

        override fun detectLanguage(filename: String, firstLine: String?): String =
            if (filename.endsWith(".py")) "python" else "rust"

        override fun probeBuffer(sampleText: String) = CoreBufferProbe(
            lineCount = 1,
            utf8Bytes = 20,
            utf16Units = 15,
            firstLineVisualCols = 18,
            firstLineGraphemes = 12,
            lineEnding = "LF",
        )
    }

    @Test
    fun toggles_themes_and_maps_argb_tokens_cleanly() {
        val controller = WorkbenchController(FakeCoreClient())
        val initial = controller.initialState()
        assertTrue(initial.theme.isDark)
        assertEquals("Dark Modern", initial.theme.name)

        val toggled = controller.toggleTheme(initial)
        assertFalse(toggled.theme.isDark)
        assertEquals("Light Modern", toggled.theme.name)
    }

    @Test
    fun toggles_sidebar_panel_and_detects_selected_language() {
        val controller = WorkbenchController(FakeCoreClient())
        val initial = controller.initialState()

        val collapsedSidebar = controller.selectActivity(initial, ActivitySection.LANGUAGES)
        assertFalse(collapsedSidebar.isSidebarVisible)

        val switchedSidebar = controller.selectActivity(collapsedSidebar, ActivitySection.EXPLORER)
        assertTrue(switchedSidebar.isSidebarVisible)
        assertEquals(ActivitySection.EXPLORER, switchedSidebar.activeActivity)

        val panelOff = controller.togglePanel(switchedSidebar)
        assertFalse(panelOff.isPanelVisible)

        val panelTab = controller.selectPanelTab(panelOff, BottomPanelTab.PROBLEMS)
        assertTrue(panelTab.isPanelVisible)
        assertEquals(BottomPanelTab.PROBLEMS, panelTab.activePanelTab)

        val pythonLang = initial.languages[1]
        val langSelected = controller.selectLanguage(panelTab, pythonLang)
        assertEquals("python", langSelected.selectedLanguageId)
        assertEquals("python", langSelected.detectedSampleLanguage)
    }
}
