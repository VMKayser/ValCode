package dev.valcode.ide

import android.text.InputType
import dev.valcode.ide.termux.TermuxBridgeManager
import dev.valcode.ide.ui.editor.EditorScrollMemory
import dev.valcode.ide.ui.editor.EditorScrollPosition
import dev.valcode.ide.ui.editor.editorInputType
import dev.valcode.ide.ui.editor.exactInputType
import dev.valcode.ide.ui.terminal.softKeyBytes
import dev.valcode.ide.ui.workbench.PanelSpace
import dev.valcode.ide.ui.workbench.WorkbenchLayout
import dev.valcode.ide.workspace.SampleWorkspaceSeeder
import dev.valcode.ide.workspace.documentRealPath
import java.io.File
import kotlin.io.path.createTempDirectory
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
    fun `con el teclado abierto el alto es para donde se escribe`() {
        fun resolve(height: Float, keyboard: Boolean, inPanel: Boolean) =
            WorkbenchLayout.resolve(1163f, height, touch = true, keyboardOpen = keyboard, typingInPanel = inPanel)

        // Tablet apaisada con el teclado en pantalla: quedan unos 350 dp.
        val editor = resolve(350f, keyboard = true, inPanel = false)
        assertEquals(PanelSpace.HEADER_ONLY to true, editor.panelSpace to editor.showTabs)
        val terminal = resolve(350f, keyboard = true, inPanel = true)
        assertEquals(PanelSpace.ALL to false, terminal.panelSpace to terminal.showTabs)
        assertEquals(350f - terminal.titleBarHeightDp, terminal.maxPanelHeightDp)
        assertTrue(terminal.showPanelToolbars)

        // Teléfono apaisado: ni las pestañas del panel caben.
        assertEquals(PanelSpace.NONE, resolve(180f, keyboard = true, inPanel = false).panelSpace)
        val tiny = resolve(180f, keyboard = true, inPanel = true)
        assertEquals(Triple(PanelSpace.ALL, 180f, false), Triple(tiny.panelSpace, tiny.maxPanelHeightDp, tiny.showPanelToolbars))

        // Con sitio de sobra, o sin teclado, se reparte como siempre.
        assertEquals(PanelSpace.SHARED, resolve(700f, keyboard = true, inPanel = true).panelSpace)
        assertEquals(PanelSpace.SHARED, resolve(350f, keyboard = false, inPanel = true).panelSpace)
    }

    @Test
    fun `al cerrar la division se conserva por donde iba cada archivo`() {
        fun at(line: Int) = EditorScrollPosition(line, 0, 0f, 0f)
        val memory = EditorScrollMemory()
        memory.save(1, 10L, at(5))
        memory.save(2, 10L, at(80))
        memory.save(2, 20L, at(40))
        memory.mergePane(from = 2, into = 1)
        assertEquals(5 to 40, memory.find(1, 10L)?.line to memory.find(1, 20L)?.line)
        // El panel que se abra después empieza donde está el otro, no donde quedó el que se cerró.
        assertEquals(5, memory.find(2, 10L)?.line)
    }

    @Test
    fun `el teclado en pantalla no corrige el codigo salvo que se pida`() {
        val visible = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        fun variation(type: Int) = type and InputType.TYPE_MASK_VARIATION
        assertEquals(visible, variation(editorInputType(suggestions = false)))
        assertEquals(InputType.TYPE_TEXT_VARIATION_NORMAL, variation(editorInputType(suggestions = true)))

        val text = InputType.TYPE_CLASS_TEXT
        assertEquals(visible, variation(exactInputType(text)))
        // El mensaje del commit es prosa; una contraseña y un número ya tienen su propio teclado.
        for (type in listOf(
            text or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT,
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_NUMBER,
        )) assertEquals(type, exactInputType(type))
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
    fun `la configuracion de la demo solo se quita si nadie la toco`() {
        val dir = createTempDirectory("demo").toFile()
        val file = File(dir, ".vscode/settings.json").apply { parentFile!!.mkdirs() }
        val seeded = "{\n  \"editor.fontSize\": 14,\n  \"editor.tabSize\": 4,\n" +
            "  \"editor.minimap.enabled\": true,\n  \"valcode.inputMode\": \"auto\"\n}\n"

        val customized = seeded.replace("14", "18")
        file.writeText(customized)
        SampleWorkspaceSeeder.removeUntouchedSettings(file)
        assertEquals(customized, file.readText())

        file.writeText(seeded)
        SampleWorkspaceSeeder.removeUntouchedSettings(file)
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        dir.delete()
    }
}
