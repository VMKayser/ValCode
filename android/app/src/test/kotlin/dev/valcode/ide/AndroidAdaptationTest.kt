package dev.valcode.ide

import dev.valcode.ide.termux.TermuxBridgeManager
import dev.valcode.ide.ui.terminal.softKeyBytes
import dev.valcode.ide.ui.workbench.WorkbenchLayout
import dev.valcode.ide.workspace.SampleWorkspaceSeeder
import dev.valcode.ide.workspace.documentRealPath
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidAdaptationTest {
    @Test
    fun `un telefono en vertical usa cajon y barras resumidas`() {
        val phone = WorkbenchLayout.resolve(411f, 860f, touch = true)
        assertTrue(phone.sidebarAsDrawer && phone.activityBarInDrawer && phone.compactChrome && phone.stackSplitEditors)
        assertTrue(phone.showTitleBar && phone.showStatusBar)
        assertTrue(phone.drawerWidthDp < 411f)
    }

    @Test
    fun `una tablet con teclado conserva las medidas de escritorio`() {
        val tablet = WorkbenchLayout.resolve(1463f, 860f, touch = false)
        assertFalse(tablet.sidebarAsDrawer || tablet.compactChrome || tablet.stackSplitEditors)
        assertEquals(34 to 35, tablet.titleBarHeightDp to tablet.tabHeightDp)
    }

    @Test
    fun `con el teclado abierto en horizontal todo el alto es para el codigo`() {
        val tiny = WorkbenchLayout.resolve(860f, 180f, touch = true)
        assertFalse(tiny.showTitleBar || tiny.showTabs || tiny.showStatusBar || tiny.showBreadcrumbs)
    }

    @Test
    fun `el panel inferior nunca pide mas alto que el disponible`() {
        for (h in listOf(120f, 180f, 260f, 400f, 640f, 900f)) {
            val layout = WorkbenchLayout.resolve(411f, h, touch = true)
            assertTrue("alto $h", layout.maxPanelHeightDp in 1f..h)
        }
    }

    @Test
    fun `el agente se elige segun el procesador del equipo`() {
        val bundled = setOf("arm64-v8a", "armeabi-v7a", "x86_64")
        assertEquals("bin/arm64-v8a/valcode-agent", TermuxBridgeManager.agentAssetPath(listOf("arm64-v8a", "armeabi-v7a"), bundled.toList()))
        assertEquals("bin/x86_64/valcode-agent", TermuxBridgeManager.agentAssetPath(listOf("x86_64", "arm64-v8a"), bundled.toList()))
        assertNull(TermuxBridgeManager.agentAssetPath(listOf("x86"), bundled.toList()))
    }

    @Test
    fun `las carpetas del selector se traducen a rutas reales`() {
        val root = "/storage/emulated/0"
        fun ext(id: String) = documentRealPath("com.android.externalstorage.documents", id, root)
        assertEquals("$root/Proyectos/web", ext("primary:Proyectos/web"))
        assertEquals(root, ext("primary:"))
        assertEquals("$root/Documents/x", ext("home:x"))
        assertEquals("/storage/1A2B-3C4D/src", ext("1A2B-3C4D:src"))
        assertNull(ext("primary:../../data"))
        assertNull(ext("sin-dos-puntos"))
        val termux = "/data/data/com.termux/files/home"
        assertEquals(termux, documentRealPath("com.termux.documents", termux, root))
        assertNull(documentRealPath("com.termux.documents", "/etc/passwd", root))
        assertNull(documentRealPath("com.google.android.apps.docs.storage", "acc=1;doc=2", root))
    }

    @Test
    fun `el teclado en pantalla escribe en la terminal como uno fisico`() {
        assertArrayEquals(byteArrayOf(0x12), softKeyBytes("r", ctrl = true))
        assertArrayEquals(byteArrayOf(0x03), softKeyBytes("C", ctrl = true))
        assertArrayEquals(byteArrayOf('\r'.code.toByte()), softKeyBytes("\n", ctrl = false))
        assertArrayEquals("ñ".toByteArray(), softKeyBytes("ñ", ctrl = false))
        assertArrayEquals("ls".toByteArray(), softKeyBytes("ls", ctrl = true))
    }

    @Test
    fun `la configuracion de la demo solo se corrige si nadie la toco`() {
        val file = File.createTempFile("settings", ".json").apply { deleteOnExit() }
        val seeded = "{\n  \"editor.fontSize\": 14,\n  \"editor.tabSize\": 4,\n" +
            "  \"editor.minimap.enabled\": true,\n  \"valcode.inputMode\": \"desktop\"\n}\n"
        file.writeText(seeded)
        SampleWorkspaceSeeder.refreshUntouchedSettings(file)
        assertEquals(seeded.replace("desktop", "auto"), file.readText())

        val customized = seeded.replace("14", "18")
        file.writeText(customized)
        SampleWorkspaceSeeder.refreshUntouchedSettings(file)
        assertEquals(customized, file.readText())
    }
}
