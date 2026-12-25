package dev.valcode.ide.ui.icons

import android.graphics.Bitmap
import java.io.ByteArrayInputStream
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.caverock.androidsvg.SVG
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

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
        if (lower.endsWith(".svg")) return FileInputStream(file).use { rasterizeSvg(it) }
        if (lower.endsWith(".png")) return BitmapFactory.decodeFile(file.absolutePath)?.let(::scaled)
        return null
    }

    /** Un icono que no es un archivo de la app. No se guarda: lo recuerda quien lo enseña. */
    fun decodeOrNull(bytes: ByteArray): ImageBitmap? = runCatching {
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (raw != null) scaled(raw) else rasterizeSvg(ByteArrayInputStream(bytes))
    }.getOrNull()?.asImageBitmap()

    private fun rasterizeSvg(source: InputStream): Bitmap {
        val svg = SVG.getFromInputStream(source)
        val out = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        svg.setDocumentWidth(ICON_SIZE_PX.toFloat())
        svg.setDocumentHeight(ICON_SIZE_PX.toFloat())
        svg.renderToCanvas(canvas)
        return out
    }

    private fun scaled(raw: Bitmap): Bitmap {
        if (raw.width == ICON_SIZE_PX && raw.height == ICON_SIZE_PX) return raw
        val scaled = Bitmap.createScaledBitmap(raw, ICON_SIZE_PX, ICON_SIZE_PX, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }
}
