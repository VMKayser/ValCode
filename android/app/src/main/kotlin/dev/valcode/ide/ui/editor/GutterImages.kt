package dev.valcode.ide.ui.editor

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import dev.valcode.ide.bridge.CoreGutterIcon
import dev.valcode.ide.ui.icons.SvgIconCache
import java.util.concurrent.Executor

/** Los dibujos que las extensiones ponen junto al número de línea. Se traen de Termux aparte, sin frenar el editor. */
class GutterImages(private val read: (path: String) -> ByteArray?, private val worker: Executor, private val main: Executor) {
    /** Hay uno más que pintar. */
    var onLoaded: () -> Unit = {}

    /** Con `null` los que se están trayendo y los que no se pudieron leer. */
    private val images = HashMap<String, Bitmap?>()

    fun find(path: String): Bitmap? = images[path]

    fun fetch(icons: List<CoreGutterIcon>, sizePx: Int) {
        // Sin iconos a la vista se olvidan los fallidos: quizá Termux no estaba.
        if (icons.isEmpty()) return forgetMissing()
        if (images.size > MAX_IMAGES) images.clear()
        for (icon in icons) {
            if (images.containsKey(icon.path)) continue
            images[icon.path] = null
            worker.execute {
                val image = read(icon.path)?.let { SvgIconCache.decodeOrNull(it, sizePx) }?.asAndroidBitmap()
                if (image != null) main.execute {
                    images[icon.path] = image
                    onLoaded()
                }
            }
        }
    }

    private fun forgetMissing() {
        images.values.removeAll { it == null }
    }

    private companion object {
        const val MAX_IMAGES = 200
    }
}
