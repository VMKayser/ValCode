package dev.valcode.ide

import dev.valcode.ide.bridge.CoreContribution
import dev.valcode.ide.bridge.CoreExtensionBoard
import dev.valcode.ide.bridge.CoreExtensionDetails
import dev.valcode.ide.bridge.CoreRunningExtension
import dev.valcode.ide.ui.workbench.ProgramNote
import dev.valcode.ide.ui.workbench.resolveImage
import dev.valcode.ide.ui.workbench.runningNote
import dev.valcode.ide.ui.workbench.supportNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class ExtensionPageTest {
    private fun details(hasCode: Boolean, vararg points: Pair<String, Boolean>) =
        CoreExtensionDetails("", "", "", "", emptyList(), hasCode, points.map { CoreContribution(it.first, it.second, emptyList()) })

    @Test
    fun `la ficha dice que parte funciona`() {
        assertNull(supportNote(details(false, "themes" to true)))
        assertEquals(
            "ValCode usa temas de color. Todavía no: depuradores, vistas.",
            supportNote(details(false, "themes" to true, "debuggers" to false, "views" to false)),
        )
        assertEquals("ValCode todavía no usa nada de lo que aporta esta extensión.", supportNote(details(false, "views" to false)))
        val program = "Es un programa en JavaScript: se ejecuta en Termux, con Node.js, si confías en ella."
        assertEquals(program, supportNote(details(true, "commands" to true)))
        assertEquals("$program Todavía no: vistas.", supportNote(details(true, "commands" to true, "views" to false)))
    }

    @Test
    fun `la ficha dice como le va al programa`() {
        fun note(extension: CoreRunningExtension?, isConnected: Boolean = true) =
            runningNote("Acme.Cat", CoreExtensionBoard(extensions = listOfNotNull(extension)), isConnected)
        val cat = CoreRunningExtension("acme.cat", isActive = true, tookMs = 12)
        assertEquals("Se pondrá en marcha al conectar Termux.", note(cat, isConnected = false).text)
        assertEquals("Todavía no está en marcha.", note(null).text)
        assertEquals("En marcha: se activó en 12 ms.", note(cat).text)
        assertTrue("window.x" in note(cat.copy(missing = listOf("window.x"))).text)
        assertEquals(ProgramNote("No arrancó: falta algo", isProblem = true), note(cat.copy(isActive = false, error = "falta algo")))
    }

    @Test
    fun `las imagenes del README salen del paquete o por https`() {
        val dir = createTempDirectory("ext").toFile()
        val icon = File(dir, "images/icon.png").apply { parentFile!!.mkdirs(); writeText("x") }
        val outside = File(dir.parentFile, "${dir.name}-fuera.png").apply { writeText("x") }
        val url = "https://open-vsx.org/vscode/unpkg/a/b/1.0.0/extension/"
        assertEquals("https://x.y/a.png", resolveImage("http://x.y/a.png", null, url))
        assertEquals(icon.canonicalPath, resolveImage("./images/icon.png", dir.path, url))
        assertEquals("${url}images/otro.png", resolveImage("images/otro.png", dir.path, url))
        assertNull(resolveImage("../${outside.name}", dir.path, null))
        assertNull(resolveImage("data:image/png;base64,AA", dir.path, url))
        outside.delete()
        dir.deleteRecursively()
    }
}
