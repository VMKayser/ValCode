package dev.valcode.ide

import dev.valcode.ide.l10n.L10n
import dev.valcode.ide.l10n.t
import dev.valcode.ide.ui.overlays.ageText
import dev.valcode.ide.ui.workbench.EditorPage
import dev.valcode.ide.ui.workbench.WorkbenchController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayLanguageTest {
    @After
    fun backToTheSourceLanguage() = L10n.use("es", emptyMap())

    @Test
    fun `texts take their values wherever the translation puts them`() {
        assertEquals("Cambiar «a$1» por «b»", t("Cambiar «{0}» por «{1}»", "a$1", "b"))
        L10n.use("en", mapOf("Cambiar «{0}» por «{1}»" to "'{1}' instead of '{0}'", "Buscar##vista" to "Search"))
        assertEquals("'b' instead of 'a'", t("Cambiar «{0}» por «{1}»", "a", "b"))
        assertEquals("Search", t("Buscar##vista"))
        assertEquals("Sin tabla", t("Sin tabla##uso"))
    }

    @Test
    fun `the interface follows the device until a language is chosen`() {
        var device = "es-BO"
        val controller = WorkbenchController(WorkbenchStateTest.FakeCoreClient()) { device }
        val start = controller.initialState("/w", null)
        assertEquals("es", L10n.language)
        device = "pt-BR"
        controller.useDisplayLanguage(start.settings.displayLanguage)
        assertEquals("en", L10n.language)
        assertEquals("Input mode: touch", controller.cycleInputMode(start.copy(settings = start.settings.copy(inputMode = "desktop"))).statusMessage)

        val chosen = controller.setDisplayLanguage(start, "es")
        assertEquals("es", L10n.language)
        assertEquals("es", chosen.settings.displayLanguage)
        assertEquals("en", controller.setDisplayLanguage(chosen, "auto").let { L10n.language })
    }

    @Test
    fun `a page that is already open changes its name with the language`() {
        val controller = WorkbenchController(WorkbenchStateTest.FakeCoreClient())
        val tab = controller.openPage(controller.initialState("/w", null), EditorPage.Settings).primaryPane.selectedTab()!!
        assertEquals("Configuración", tab.title)
        L10n.use("en", mapOf("Configuración" to "Settings"))
        assertEquals("Settings", tab.title)
    }

    @Test
    fun `an age is told in the largest unit that fits`() {
        val day = 86_400L
        val ages = listOf(20, 600, 3 * 3_600, day, 9 * day, 70 * day, 800 * day).map { ageText(0, it.toLong()) }
        assertEquals(listOf("ahora mismo", "hace 10 min", "hace 3 h", "ayer", "hace 9 días", "hace 2 meses", "hace 2 años"), ages)
    }
}
