package dev.valcode.ide.theme

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Los colores de la terminal con un tema, en ARGB. El núcleo manda sin opacidad el número de los que
 * decide el tema (`core_terminal::color`): los 16 básicos, el del texto y el del fondo.
 */
class TerminalPalette(ansi: List<Int>, foreground: Int, private val background: Int) {
    private val ofTheme = ansi + foreground + background
    private val readable = HashMap<Long, Int>()

    override fun equals(other: Any?) = other is TerminalPalette && ofTheme == other.ofTheme
    override fun hashCode() = ofTheme.hashCode()

    private fun argb(color: Int): Int = if (color ushr 24 == 0) ofTheme.getOrElse(color) { background } else color

    /** El fondo de unas celdas, o null si es el de la terminal. */
    fun backgroundOf(color: Int): Int? = if (color == DEFAULT_BG) null else argb(color)

    /** El color de [text], retocado si no se leería sobre su fondo. */
    fun foregroundOf(color: Int, on: Int, isBold: Boolean, isDim: Boolean, text: String): Int {
        // La negrita usa el tono vivo de los ocho primeros.
        val fg = argb(if (isBold && color in 0..7) color + 8 else color)
        if (text.all(::isDrawing)) return fg
        val bg = argb(on)
        val ratio = if (isDim) MIN_CONTRAST / 2 else MIN_CONTRAST
        if (readable.size > MAX_REMEMBERED) readable.clear()
        val pair = (fg.toLong() shl 32 or (bg.toLong() and 0xFFFFFFFFL)) xor (if (isDim) 1L shl 56 else 0L)
        return readable.getOrPut(pair) { withContrast(fg, bg, ratio) }
    }

    companion object {
        const val DEFAULT_BG = 17

        /** `terminal.integrated.minimumContrastRatio` de VS Code. */
        private const val MIN_CONTRAST = 4.5
        private const val MAX_REMEMBERED = 2000

        /** Marcos, bloques y adornos de Powerline: dibujan un fondo, no se leen. */
        private fun isDrawing(char: Char) = char in '\u2500'..'\u259F' || char in '\uE0A4'..'\uE0D6'
    }
}

private fun channels(argb: Int) = intArrayOf(argb shr 16 and 0xFF, argb shr 8 and 0xFF, argb and 0xFF)

private fun luminance(rgb: IntArray): Double {
    val (r, g, b) = rgb.map { value ->
        val part = value / 255.0
        if (part <= 0.03928) part / 12.92 else ((part + 0.055) / 1.055).pow(2.4)
    }
    return r * 0.2126 + g * 0.7152 + b * 0.0722
}

internal fun contrast(one: Int, other: Int): Double = contrast(luminance(channels(one)), luminance(channels(other)))

private fun contrast(one: Double, other: Double) = (max(one, other) + 0.05) / (min(one, other) + 0.05)

/**
 * [fg] más oscuro o más claro, lo justo para llegar a [ratio] sobre [bg]. Con las mismas cuentas que
 * xterm.js: se aleja del fondo y, si por ahí no llega, prueba al otro lado.
 */
internal fun withContrast(fg: Int, bg: Int, ratio: Double): Int {
    val ground = luminance(channels(bg))
    val own = luminance(channels(fg))
    if (contrast(own, ground) >= ratio) return fg

    fun moved(isDarker: Boolean): Int {
        val rgb = channels(fg)
        val end = if (isDarker) 0 else 0xFF
        while (contrast(luminance(rgb), ground) < ratio && rgb.any { it != end }) {
            for (i in rgb.indices) rgb[i] += ceil((end - rgb[i]).let { if (isDarker) -it else it } * 0.1).toInt() * if (isDarker) -1 else 1
        }
        return 0xFF shl 24 or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
    }

    val first = moved(isDarker = own < ground)
    if (contrast(first, bg) >= ratio) return first
    return listOf(first, moved(isDarker = own >= ground)).maxBy { contrast(it, bg) }
}
