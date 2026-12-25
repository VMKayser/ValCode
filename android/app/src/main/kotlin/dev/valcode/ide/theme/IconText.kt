package dev.valcode.ide.theme

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle

/**
 * Un texto de una extensión con sus iconos: `$(check) Listo`. En [text] cada icono es ya su letra en la
 * fuente de iconos, y [icons] dice cuáles son.
 */
data class IconText(val text: String, val icons: List<IntRange>) {
    /** Con cada icono en su fuente. */
    fun styled(): AnnotatedString = AnnotatedString(text, spans())

    fun spans(): List<AnnotatedString.Range<SpanStyle>> = icons.map { AnnotatedString.Range(ICON_STYLE, it.first, it.last + 1) }

    /** Sin iconos: para leerlo en voz alta. */
    val plain: String get() = text.filterIndexed { at, _ -> icons.none { at in it } }.trim()

    companion object {
        private val ICON_STYLE = SpanStyle(fontFamily = CodiconFontFamily)
        private val ICON = Regex("""\$\(([a-z0-9-]+)(?:~[a-z]+)?\)""", RegexOption.IGNORE_CASE)

        /** Código de cada icono de la fuente por su nombre. */
        private val names: Map<String, Char> by lazy {
            IconText::class.java.getResourceAsStream("/codicon-names.txt")!!.bufferedReader().useLines { lines ->
                lines.filter { it.isNotEmpty() }.associate { line ->
                    val (name, code) = line.split(' ')
                    name to code.toInt(16).toChar()
                }
            }
        }

        fun parse(source: String): IconText {
            if ("$(" !in source) return IconText(source, emptyList())
            val text = StringBuilder()
            val icons = ArrayList<IntRange>()
            var from = 0
            for (match in ICON.findAll(source)) {
                val glyph = names[match.groupValues[1].lowercase()] ?: continue
                text.append(source, from, match.range.first)
                icons += text.length..text.length
                text.append(glyph)
                from = match.range.last + 1
            }
            text.append(source, from, source.length)
            return IconText(text.toString(), icons)
        }
    }
}
