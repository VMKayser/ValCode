package dev.valcode.ide.ui.icons

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.caverock.androidsvg.SVG
import java.io.File
import java.io.FileInputStream

/**
 * Caché LRU en memoria para rasterizar iconos SVG/PNG importados desde temas `.vsix`
 * sin bloquear recomposiciones de Compose ni saturar RAM.
 */
object SvgIconCache {
    private val cache = LruCache<String, ImageBitmap>(128)
    private const val ICON_SIZE_PX = 36

    fun loadOrNull(iconFilePath: String?): ImageBitmap? {
        if (iconFilePath.isNullOrBlank()) return null
        cache.get(iconFilePath)?.let { return it }

        val bmp = runCatching { rasterizeFile(File(iconFilePath)) }.getOrNull() ?: return null
        val imageBmp = bmp.asImageBitmap()
        cache.put(iconFilePath, imageBmp)
        return imageBmp
    }

    fun clear() {
        cache.evictAll()
    }

    private fun rasterizeFile(file: File): Bitmap? {
        if (!file.isFile || file.length() > 512 * 1024) return null
        val lower = file.name.lowercase()
        if (lower.endsWith(".svg")) {
            val svg = FileInputStream(file).use { SVG.getFromInputStream(it) }
            val out = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            svg.setDocumentWidth(ICON_SIZE_PX.toFloat())
            svg.setDocumentHeight(ICON_SIZE_PX.toFloat())
            svg.renderToCanvas(canvas)
            return out
        }
        if (lower.endsWith(".png")) {
            val raw = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            return if (raw.width == ICON_SIZE_PX && raw.height == ICON_SIZE_PX) {
                raw
            } else {
                val scaled = Bitmap.createScaledBitmap(raw, ICON_SIZE_PX, ICON_SIZE_PX, true)
                if (scaled !== raw) raw.recycle()
                scaled
            }
        }
        return null
    }
}
