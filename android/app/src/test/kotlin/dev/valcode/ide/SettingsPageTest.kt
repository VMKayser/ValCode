package dev.valcode.ide

import dev.valcode.ide.bridge.CoreSetting
import dev.valcode.ide.bridge.CoreSettingKind
import dev.valcode.ide.bridge.CoreSettingOption
import dev.valcode.ide.bridge.CoreSettingValue
import dev.valcode.ide.ui.workbench.matches
import dev.valcode.ide.ui.workbench.numberProblem
import dev.valcode.ide.ui.workbench.patternsIn
import dev.valcode.ide.ui.workbench.settingTitle
import dev.valcode.ide.ui.workbench.valueIn
import dev.valcode.ide.ui.workbench.withPattern
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertEquals("TypeScript › References Code Lens" to "Enabled", settingTitle("typescript.referencesCodeLens.enabled"))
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

    @Test
    fun patternsAddUpFromEachFile() {
        fun json(text: String) = CoreSettingValue.Json(text)
        val exclude = wrap.copy(
            key = "files.exclude",
            kind = CoreSettingKind.Patterns,
            defaultValue = json("""{"**/.git": true}"""),
            userValue = json("""{"**/*.js": {"when": "$(basename).ts"}, "tmp": true}"""),
            workspaceValue = json("""{"tmp": false, "dist": true}"""),
        )
        assertEquals(listOf("**/.git" to null, "**/*.js" to "$(basename).ts", "tmp" to null), exclude.patternsIn(workspace = false))
        assertEquals(listOf("**/.git", "**/*.js", "dist"), exclude.patternsIn(workspace = true).map { it.first })

        fun written(glob: String, isOn: Boolean, workspace: Boolean) =
            exclude.withPattern(glob, isOn, workspace)?.let { JSONObject(it.toString()).toString() }
        fun same(expected: String, actual: String?) = assertEquals(JSONObject(expected).toString(), actual)
        same("""{"**/*.js": {"when": "$(basename).ts"}}""", written("tmp", isOn = false, workspace = false))
        same("""{"**/*.js": {"when": "$(basename).ts"}, "tmp": true, "**/.git": false}""", written("**/.git", isOn = false, workspace = false))
        same("""{"dist": true}""", written("tmp", isOn = true, workspace = true))
        assertNull("nada que decir", wrap.copy(defaultValue = json("""{"a": true}"""), userValue = json("""{"a": false}""")).withPattern("a", true, false))
    }

    @Test
    fun anExtensionShowsOnlyItsOwn() {
        val own = wrap.copy(key = "prettier.tabWidth", group = "Prettier", extensionId = "esbenp.prettier-vscode")
        assertTrue(own.matches("@ext:Esbenp.prettier-vscode ", false))
        assertTrue("y dentro de ella se sigue buscando", own.matches("@ext:esbenp.prettier-vscode width", false))
        assertTrue("se encuentra por el nombre de la extensión", own.matches("prettier", false))
        assertFalse(own.matches("@ext:esbenp.prettier-vscode minimapa", false))
        assertFalse(own.matches("@ext:esbenp.prettier-vscode @modified", false))
        assertFalse(wrap.matches("@ext:esbenp.prettier-vscode", false))
    }

    @Test
    fun numbersSayWhatIsWrong() {
        val size = CoreSettingKind.Number(1.0, 100.0, isInteger = true)
        assertNull(numberProblem(" 14 ", size, canBeEmpty = false))
        assertEquals("Se espera un número", numberProblem("", size, canBeEmpty = false))
        assertNull("sin valor de fábrica, vacío es no ponerlo", numberProblem("", size, canBeEmpty = true))
        assertEquals("Se espera un número entero", numberProblem("1.5", size, canBeEmpty = false))
        assertEquals("El valor debe ser mayor o igual que 1", numberProblem("0", size, canBeEmpty = false))
        assertEquals("El valor debe ser menor o igual que 100", numberProblem("101", size, canBeEmpty = false))
        assertEquals("Se espera un número", numberProblem("1e999", CoreSettingKind.Number(null, null, false), canBeEmpty = false))
        assertNull(numberProblem("-3.25", CoreSettingKind.Number(null, null, false), canBeEmpty = false))
    }
}
