package dev.valcode.ide

import dev.valcode.ide.bridge.CoreContribution
import dev.valcode.ide.bridge.CoreExtensionDetails
import dev.valcode.ide.ui.workbench.resolveImage
import dev.valcode.ide.ui.workbench.supportNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            "ValCode usa temas de color. Todavía no: comandos, vistas.",
            supportNote(details(true, "themes" to true, "commands" to false, "views" to false)),
        )
        assertEquals("ValCode usa temas de color. La parte en JavaScript no se ejecuta.", supportNote(details(true, "themes" to true)))
        assertEquals(
            "Esta extensión es un programa en JavaScript y ValCode todavía no los ejecuta.",
            supportNote(details(true, "commands" to false)),
        )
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
