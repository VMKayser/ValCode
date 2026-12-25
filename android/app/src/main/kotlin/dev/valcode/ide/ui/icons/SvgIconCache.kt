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

    fun loadOrNull(iconFilePath: String?, sizePx: Int = ICON_SIZE_PX): ImageBitmap? {
        if (iconFilePath.isNullOrBlank()) return null
        val key = if (sizePx == ICON_SIZE_PX) iconFilePath else "$iconFilePath@$sizePx"
        cache.get(key)?.let { return it }

        val bmp = runCatching { rasterizeFile(File(iconFilePath), sizePx) }.getOrNull() ?: return null
        val imageBmp = bmp.asImageBitmap()
        cache.put(key, imageBmp)
        return imageBmp
    }

    fun clear() {
        cache.evictAll()
    }

    private fun rasterizeFile(file: File, sizePx: Int): Bitmap? {
        if (!file.isFile || file.length() > 512 * 1024) return null
        val lower = file.name.lowercase()
        if (lower.endsWith(".svg")) return FileInputStream(file).use { rasterizeSvg(it, sizePx) }
        if (lower.endsWith(".png")) return BitmapFactory.decodeFile(file.absolutePath)?.let { scaled(it, sizePx) }
        return null
    }

    /** Un icono que no es un archivo de la app. No se guarda: lo recuerda quien lo enseña. */
    fun decodeOrNull(bytes: ByteArray, sizePx: Int = ICON_SIZE_PX): ImageBitmap? = runCatching {
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (raw != null) scaled(raw, sizePx) else rasterizeSvg(ByteArrayInputStream(bytes), sizePx)
    }.getOrNull()?.asImageBitmap()

    private fun rasterizeSvg(source: InputStream, sizePx: Int = ICON_SIZE_PX): Bitmap {
        val svg = SVG.getFromInputStream(source)
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        svg.setDocumentWidth(sizePx.toFloat())
        svg.setDocumentHeight(sizePx.toFloat())
        svg.renderToCanvas(canvas)
        return out
    }

    private fun scaled(raw: Bitmap, sizePx: Int = ICON_SIZE_PX): Bitmap {
        if (raw.width == sizePx && raw.height == sizePx) return raw
        val scaled = Bitmap.createScaledBitmap(raw, sizePx, sizePx, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }
}
