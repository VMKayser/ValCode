package dev.valcode.ide

import dev.valcode.ide.bridge.CoreSetting
import dev.valcode.ide.bridge.CoreSettingKind
import dev.valcode.ide.bridge.CoreSettingOption
import dev.valcode.ide.bridge.CoreSettingValue
import dev.valcode.ide.ui.workbench.matches
import dev.valcode.ide.ui.workbench.settingTitle
import dev.valcode.ide.ui.workbench.valueIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPageTest {
    private val wrap = CoreSetting(
        key = "editor.wordWrap",
        group = "Editor de texto",
        description = "Controla cómo deben ajustarse las líneas.",
        kind = CoreSettingKind.Choice(listOf(CoreSettingOption("off", ""), CoreSettingOption("on", ""))),
        defaultValue = CoreSettingValue.Text("off"),
    )

    @Test
    fun titlesReadLikeVsCode() {
        assertEquals("Editor" to "Word Wrap", settingTitle("editor.wordWrap"))
        assertEquals("Editor › Sticky Scroll" to "Enabled", settingTitle("editor.stickyScroll.enabled"))
    }

    @Test
    fun theWorkspaceOverridesTheUser() {
        val user = wrap.copy(userValue = CoreSettingValue.Text("on"))
        assertEquals("on", user.valueIn(workspace = false).toString())
        assertEquals("heredado del usuario", "on", user.valueIn(workspace = true).toString())
        assertEquals("off", user.copy(workspaceValue = CoreSettingValue.Text("off")).valueIn(workspace = true).toString())
        assertEquals("15", CoreSettingValue.Number(15.0).toString())
        assertEquals("14.5", CoreSettingValue.Number(14.5).toString())
    }

    @Test
    fun searchLooksEverywhereAndFiltersModified() {
        for (query in listOf("", "word", "wordWrap", "lineas", "ajustarse editor")) assertTrue(query, wrap.matches(query, false))
        assertFalse(wrap.matches("minimapa", false))
        assertFalse(wrap.matches("@modified", false))
        val user = wrap.copy(userValue = CoreSettingValue.Text("on"))
        assertTrue(user.matches("@modified word", false))
        assertFalse("en el proyecto no se ha tocado", user.matches("@modified", true))
    }
}
