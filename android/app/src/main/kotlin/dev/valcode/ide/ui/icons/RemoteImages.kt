package dev.valcode.ide.ui.icons

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.caverock.androidsvg.SVG
import dev.valcode.ide.marketplace.OpenVsxClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/** Una imagen ya decodificada y el tamaño que pide, en píxeles CSS. */
class RemoteImage(val bitmap: ImageBitmap, val width: Float, val height: Float)

sealed interface RemoteImageState {
    data object Loading : RemoteImageState
    data object Failed : RemoteImageState
    data class Ready(val image: RemoteImage) : RemoteImageState
}

/** Iconos y capturas de extensiones, por HTTPS o desde el disco. La red la cachea el sistema. */
object RemoteImages {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_SVG_SIDE = 1600

    // Una captura larga y estrecha se lee mal si se reduce por su lado mayor: manda la superficie.
    private const val MAX_PIXELS = 6_000_000f
    private const val MAX_SIDE = 8192f
    private val memory = object : LruCache<String, RemoteImage>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: RemoteImage): Int = value.bitmap.width * value.bitmap.height * 4
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(4)

    fun cached(source: String): RemoteImage? = memory.get(source)

    /** Las del disco se vuelven a leer la próxima vez: pudieron cambiar. */
    fun forgetFiles() = memory.snapshot().keys.filter { it.startsWith('/') }.forEach(memory::remove)

    suspend fun load(source: String, readFile: (String) -> ByteArray): RemoteImage? = cached(source) ?: withContext(io) {
        runCatching {
            val bytes = if (source.startsWith('/')) readFile(source) else OpenVsxClient.getBytes(source, MAX_BYTES)
            decode(bytes)
        }.getOrNull()?.also { memory.put(source, it) }
    }

    private fun decode(bytes: ByteArray): RemoteImage {
        val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.UTF_8)
        if ("<svg" in head || head.trimStart().startsWith("<?xml")) return decodeSvg(bytes)
        var width = 0
        var height = 0
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            width = info.size.width
            height = info.size.height
            val excess = max(sqrt(width.toFloat() * height / MAX_PIXELS), max(width, height) / MAX_SIDE)
            decoder.setTargetSampleSize(max(1, ceil(excess).toInt()))
        }
        return RemoteImage(bitmap.asImageBitmap(), width.toFloat(), height.toFloat())
    }

    private fun decodeSvg(bytes: ByteArray): RemoteImage {
        val svg = SVG.getFromInputStream(bytes.inputStream())
        val box = svg.documentViewBox
        val width = svg.documentWidth.takeIf { it > 0 } ?: box?.width() ?: 128f
        val height = svg.documentHeight.takeIf { it > 0 } ?: box?.height() ?: 128f
        // El doble de lo que ocupa, para que no se vea borroso en una pantalla densa.
        val scale = (MAX_SVG_SIDE / max(width, height)).coerceAtMost(2f)
        val bitmap = Bitmap.createBitmap(
            max(1, (width * scale).toInt()),
            max(1, (height * scale).toInt()),
            Bitmap.Config.ARGB_8888,
        )
        // Sin `viewBox` cambiar el tamaño del documento no escala el dibujo.
        if (box == null) svg.setDocumentViewBox(0f, 0f, width, height)
        svg.setDocumentWidth(bitmap.width.toFloat())
        svg.setDocumentHeight(bitmap.height.toFloat())
        svg.renderToCanvas(Canvas(bitmap))
        return RemoteImage(bitmap.asImageBitmap(), width, height)
    }
}

/** Cómo se lee una imagen del disco: la app no alcanza las de Termux. */
val LocalFileReader = staticCompositionLocalOf<(String) -> ByteArray> { { path -> File(path).readBytes() } }

@Composable
fun rememberRemoteImage(source: String?): State<RemoteImageState> {
    val cached = source?.let(RemoteImages::cached)
    val initial = if (cached != null) RemoteImageState.Ready(cached) else RemoteImageState.Loading
    val readFile = LocalFileReader.current
    return produceState(initial, source) {
        val image = source?.let { RemoteImages.load(it, readFile) }
        value = if (image != null) RemoteImageState.Ready(image) else RemoteImageState.Failed
    }
}
